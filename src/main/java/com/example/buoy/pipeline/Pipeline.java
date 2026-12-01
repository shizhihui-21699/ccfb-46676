package com.example.buoy.pipeline;

import com.example.buoy.client.ModelClient;
import com.example.buoy.json.Json;
import com.example.buoy.ledger.BuoyLedger;
import com.example.buoy.model.Models.AttemptCost;
import com.example.buoy.model.Models.DefectRecord;
import com.example.buoy.model.Models.ReviewTask;
import com.example.buoy.model.Models.Segment;
import com.example.buoy.model.Models.SegmentResult;
import com.example.buoy.parse.StreamParseSession;
import com.example.buoy.repair.Candidate;
import com.example.buoy.repair.Repairer;
import com.example.buoy.text.TextKit;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * 单段落处理流水线：
 * <pre>
 *   口述文本 → 流式请求模型 → 边收边解析/就地修复
 *     → 首轮可用？ 否（断流残片/缺字段/漏航标）→ 携带部分结果重试一次
 *     → 重试花费受每段额度实时约束，超额立即中止 → 转人工
 *   → 多航标拆分 → 台账精确核验 → 同键去重合并 → 入库 / 人工队列
 * </pre>
 * 每段最多两次模型调用；所有花费逐次计量。
 */
public final class Pipeline {

    /** 每段用于“重试调用”的花费额度（计费单位，约等于估算 token）。 */
    public static final int DEFAULT_RETRY_BUDGET = 1200;

    static final String SYSTEM_PROMPT = """
            你是内河航道航标巡检记录的结构化抽取引擎。把巡检员的口述转写文字抽取为缺陷记录 JSON 数组。
            规则：
            1. 输出必须是 JSON 数组，数组里每个对象对应一条缺陷记录；一段话提到多个航标时，每个航标各出一条；同一航标有多个缺陷时可出多条。
            2. 每个对象只能包含四个字段，字段名必须严格写作：航标编号、缺陷类别、严重程度、建议处置。不得使用其他字段名。
            3. 航标编号保持形如 NH-0101 的写法。
            4. 缺陷类别只能从以下词表选择最贴近的一项：灯器故障、标体破损、涂装褪色、标位移位、锚链系泊故障、杂物缠绕、浮体渗漏、供电故障、其他缺陷。
            5. 严重程度只能取：一般、较重、严重。
            6. 只输出 JSON 本身，不要输出任何解释、前后缀或 markdown 代码块。
            """;

    static final String RETRY_INSTRUCTION = """
            上一轮流式输出不完整或字段缺失，下面是已经解析并修复出的部分结果（可能残缺）：
            %s
            请在其基础上补全缺失字段、补出遗漏的航标与缺陷，输出完整的 JSON 数组；
            已经完整正确的记录原样保留，不要重复输出同一航标同一缺陷。仍然只输出 JSON 数组。
            """;

    private final BuoyLedger ledger;
    private final ModelClient client;
    private final Repairer repairer = new Repairer();
    private final int retryBudgetUnits;

    public Pipeline(BuoyLedger ledger, ModelClient client) {
        this(ledger, client, DEFAULT_RETRY_BUDGET);
    }

    public Pipeline(BuoyLedger ledger, ModelClient client, int retryBudgetUnits) {
        this.ledger = ledger;
        this.client = client;
        this.retryBudgetUnits = retryBudgetUnits;
    }

    public int retryBudgetUnits() {
        return retryBudgetUnits;
    }

    public SegmentResult process(Segment segment, Consumer<String> listener) {
        SegmentResult result = new SegmentResult(segment);
        List<String> events = result.events();
        Consumer<String> emit = msg -> {
            events.add(msg);
            listener.accept(msg);
        };

        emit.accept("════ 段落 " + segment.id() + "（" + segment.text().length() + " 字）════");
        emit.accept("原文：" + segment.text().trim());

        List<BuoyLedger.Entry> mentioned = ledger.mentionsIn(segment.text());
        emit.accept("台账预检：原文命中 " + mentioned.size() + " 个在册航标 → "
                + mentioned.stream().map(e -> e.id() + "(" + e.name() + ")").collect(Collectors.joining("、"))
                + (mentioned.isEmpty() ? "（无）" : ""));

        List<Candidate> candidates = new ArrayList<>();
        String partialJson = null;

        for (int attempt = 1; attempt <= 2; attempt++) {
            final int attemptNo = attempt;
            boolean isRetry = attempt == 2;
            String requestJson = buildRequest(segment, attempt, partialJson);
            int inputUnits = TextKit.estimateUnits(requestJson);

            StringBuilder rawAcc = new StringBuilder();
            StreamParseSession session = new StreamParseSession(obj -> {
                if (obj.json() != null) {
                    Candidate c = repairer.repairObject(obj.json(), attemptNo, "流式完整对象#" + obj.index());
                    candidates.add(c);
                    emitObject(c, obj.index(), emit);
                } else {
                    Candidate c = repairer.repairSalvage(Json.salvagePairs(obj.span()), attemptNo);
                    c.source = "坏括号对象抢救#" + obj.index();
                    candidates.add(c);
                    emit.accept("⚠ 对象 #" + obj.index() + " 括号配平但 JSON 无法解析，改用残片抢救");
                    emitCandidateFixes(c, emit);
                }
            });

            ModelClient.StreamResult sr = client.streamExtract(requestJson, chunk -> {
                rawAcc.append(chunk);
                session.feed(chunk);
                if (isRetry) {
                    int used = inputUnits + TextKit.estimateUnits(rawAcc);
                    if (used > retryBudgetUnits) {
                        throw new ModelClient.BudgetStop();
                    }
                }
            });

            // 流末残片抢救（典型：响应在对象中途被切断）
            StreamParseSession.Tail tail = session.finish();
            if (!tail.salvage().isEmpty()) {
                Candidate c = repairer.repairSalvage(tail.salvage(), attempt);
                candidates.add(c);
                emit.accept("⚠ 流末发现未闭合残对象，正则抢救出字段：" + c.partialSummary());
                emitCandidateFixes(c, emit);
            }

            int outputUnits = TextKit.estimateUnits(sr.rawText());
            result.costs().add(new AttemptCost(attempt, inputUnits, outputUnits, sr.latencyMs(),
                    sr.connectionBroken(), sr.budgetAborted(), sr.error()));

            emit.accept("第 " + attempt + " 次调用：HTTP " + sr.statusCode()
                    + "，流式收到 " + sr.rawText().length() + " 字符 / 输出约 " + outputUnits + " 单位"
                    + "，请求约 " + inputUnits + " 单位，耗时 " + sr.latencyMs() + " ms");
            if (sr.connectionBroken()) {
                emit.accept("✗ 流式连接中途断开（" + sr.error() + "），已保留全部已收片段并就地解析/抢救");
            }
            if (sr.budgetAborted()) {
                int charged = inputUnits + outputUnits;
                result.budgetExceeded(true);
                emit.accept("⛔ 重试花费约 " + charged + " 单位，超过每段重试额度 " + retryBudgetUnits
                        + "，守卫已中止读取，未再继续请求");
            }

            if (attempt == 1) {
                String reason = decideRetry(candidates, mentioned);
                if (reason != null) {
                    emit.accept("↻ 决定重试（仅此一次）：" + reason);
                    partialJson = buildPartialJson(candidates);
                    emit.accept("  随重试请求携带的已得部分：" + partialJson);
                } else {
                    emit.accept("✓ 首轮结果完整且覆盖全部在册航标，无需重试");
                    break;
                }
            }
        }

        finalize(result, candidates, mentioned, emit);
        emit.accept("── 段落 " + segment.id() + " 小结：自动入库 " + result.records().size()
                + " 条，转人工 " + result.reviews().size() + " 条，总花费约 " + result.totalUnits()
                + " 单位（其中重试 " + result.retryUnits() + "）──");
        return result;
    }

    // ------------------------------------------------------------------ 重试决策

    private String decideRetry(List<Candidate> candidates, List<BuoyLedger.Entry> mentioned) {
        if (candidates.isEmpty()) {
            return "首轮没有解析出任何结构化对象（可能流被截断且无残片可抢救）";
        }
        boolean incomplete = candidates.stream().anyMatch(c -> c.truncated || !c.allFieldsPresent());
        if (incomplete) {
            return "存在被截断或缺字段的候选，需要带着已拿到的部分请求补全";
        }
        Set<String> got = candidates.stream()
                .flatMap(c -> c.buoyCompact.stream())
                .collect(Collectors.toSet());
        List<BuoyLedger.Entry> missing = mentioned.stream()
                .filter(e -> !got.contains(e.compactKey()))
                .collect(Collectors.toList());
        if (!missing.isEmpty()) {
            return "原文提到的在册航标 " + missing.stream().map(BuoyLedger.Entry::id)
                    .collect(Collectors.joining("、")) + " 未被抽取，需要补漏";
        }
        return null;
    }

    // ------------------------------------------------------------------ 收尾：拆分/合并/核验

    private record Draft(String compact, BuoyLedger.Entry ledger, Candidate candidate) {
    }

    private void finalize(SegmentResult result, List<Candidate> candidates,
                         List<BuoyLedger.Entry> mentioned, Consumer<String> emit) {
        // 1) 多航标字段展开：一个候选 × 每个编号 → 一条 Draft
        List<Draft> drafts = new ArrayList<>();
        for (Candidate c : candidates) {
            if (c.buoyCompact.isEmpty()) {
                addReview(result, emit, "INCOMPLETE_RECORD",
                        "候选记录缺少可识别的航标编号，无法核验台账", null, c.partialSummary(),
                        result.segment().text());
                continue;
            }
            for (String compact : c.buoyCompact) {
                BuoyLedger.Entry entry = ledger.findByCompactKey(compact).orElse(null);
                drafts.add(new Draft(compact, entry, c));
            }
        }

        // 2) 按 (航标, 类别, 等级) 自然键分组：跨轮重复合并、残缺被完整版本取代
        Map<String, List<Draft>> groups = new LinkedHashMap<>();
        for (Draft d : drafts) {
            String key = d.compact() + "|" + nz(d.candidate().category) + "|" + nz(d.candidate().severity);
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(d);
        }

        int recordSeq = 0;
        for (Map.Entry<String, List<Draft>> g : groups.entrySet()) {
            List<Draft> ds = g.getValue();
            Draft best = ds.stream().max(Comparator.comparingInt(this::draftRank)).orElseThrow();
            Candidate rep = best.candidate();
            String compact = best.compact();
            String buoyDisplay = best.ledger() != null ? best.ledger().id() : TextKit.displayId(compact);

            List<String> notes = new ArrayList<>();
            for (Draft d : ds) {
                for (String f : d.candidate().fixes) {
                    if (!notes.contains(f)) {
                        notes.add(f);
                    }
                }
            }
            if (ds.size() > 1) {
                Set<Integer> attempts = ds.stream().map(d -> d.candidate().attempt)
                        .collect(Collectors.toCollection(LinkedHashSet::new));
                emit.accept("⧉ 去重合并：" + buoyDisplay + " 的同一缺陷键（" + nz(rep.category)
                        + " / " + nz(rep.severity) + "）在 " + ds.size() + " 个候选中重复出现（尝试轮次 "
                        + attempts + "），合并为一条，修复说明合并保留");
            }

            boolean complete = rep.structureComplete && !rep.truncated && rep.allFieldsPresent();

            if (best.ledger() == null) {
                addReview(result, emit, "BUOY_NOT_IN_LEDGER",
                        "航标编号 " + buoyDisplay + " 在本地台账 " + ledger.size()
                                + " 条记录中查无此号，不能硬塞，转人工核验",
                        buoyDisplay, rep.partialSummary(), result.segment().text());
                continue;
            }
            if (!complete) {
                String code = result.budgetExceeded() ? "RETRY_BUDGET_EXCEEDED" : "INCOMPLETE_RECORD";
                String reason = result.budgetExceeded()
                        ? "重试在额度内未能取得完整记录（额度已耗尽/流被中止），带部分结果转人工"
                        : "记录字段残缺（疑似流截断），重试后仍不完整，带部分结果转人工";
                addReview(result, emit, code, reason, best.ledger().id(),
                        rep.partialSummary(), result.segment().text());
                continue;
            }

            recordSeq++;
            String rid = "R-" + result.segment().id() + "-" + String.format("%02d", recordSeq);
            DefectRecord rec = new DefectRecord(rid, result.segment().id(), best.ledger().id(),
                    best.ledger().name(), best.ledger().section(), best.ledger().mileage(),
                    rep.category, rep.severity, rep.suggestion, rep.attempt, notes);
            result.records().add(rec);
            emit.accept("✔ 入库 " + rid + "：" + rec.buoyId() + " " + rec.buoyName()
                    + "（" + rec.riverSection() + " " + rec.mileage() + "）｜"
                    + rec.category() + "｜" + rec.severity() + "｜" + rec.suggestion());
        }

        // 3) 覆盖检查：原文明确提到的在册航标，若连一个候选都没有，升级人工（不漏）
        Set<String> draftedCompacts = drafts.stream().map(Draft::compact).collect(Collectors.toSet());
        for (BuoyLedger.Entry e : mentioned) {
            if (!draftedCompacts.contains(e.compactKey())) {
                addReview(result, emit, "MISSED_BUOY",
                        "原文提到在册航标 " + e.id() + " " + e.name() + "，但两轮抽取均未产出任何记录，转人工补录",
                        e.id(), "{\"航标编号\":\"" + e.id() + "\"}", result.segment().text());
            }
        }

        // 4) 兜底：两轮下来什么都没拿到（如模型服务不可达），也必须进人工队列，不能静默丢弃
        if (result.records().isEmpty() && result.reviews().isEmpty()) {
            String lastError = result.costs().isEmpty() ? "无调用"
                    : result.costs().get(result.costs().size() - 1).error();
            addReview(result, emit, "PIPELINE_FAILURE",
                    "两轮模型调用后未取得任何可解析结果（最后错误：" + lastError + "），整段转人工复核",
                    null, "{}", result.segment().text());
        }
    }

    private int draftRank(Draft d) {
        Candidate c = d.candidate();
        boolean complete = c.structureComplete && !c.truncated && c.allFieldsPresent();
        int suggestionLen = c.suggestion == null ? 0 : c.suggestion.length();
        return (complete ? 1000 : 0) + c.attempt * 100 + Math.min(suggestionLen, 80);
    }

    private void addReview(SegmentResult result, Consumer<String> emit, String code, String text,
                           String buoyId, String partial, String transcript) {
        String tid = "T-" + result.segment().id() + "-" + String.format("%02d", result.reviews().size() + 1);
        String excerpt = TextKit.truncateWidth(transcript == null ? "" : transcript.trim(), 90);
        ReviewTask task = new ReviewTask(tid, result.segment().id(), code, text, buoyId, partial, excerpt);
        result.reviews().add(task);
        emit.accept("⛔ 转人工 " + tid + "［" + code + "］" + text);
        if (partial != null && !partial.isBlank() && !"{}".equals(partial)) {
            emit.accept("   随单附带已拿到的部分：" + partial);
        }
    }

    // ------------------------------------------------------------------ 请求构造 / 事件

    private String buildRequest(Segment segment, int attempt, String partialJson) {
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("model", "mock-buoy-extractor-v1");
        req.put("stream", true);
        req.put("segmentId", segment.id());
        req.put("attempt", attempt);
        req.put("system", SYSTEM_PROMPT);
        req.put("transcript", segment.text().trim());
        if (attempt >= 2) {
            req.put("previousPartial", partialJson == null ? "[]" : partialJson);
            req.put("instruction", String.format(RETRY_INSTRUCTION,
                    partialJson == null ? "[]" : partialJson));
        }
        return Json.writeCompact(req);
    }

    private String buildPartialJson(List<Candidate> candidates) {
        List<String> parts = new ArrayList<>();
        for (Candidate c : candidates) {
            parts.add(c.partialSummary());
        }
        return "[" + String.join(",", parts) + "]";
    }

    private void emitObject(Candidate c, int index, Consumer<String> emit) {
        emit.accept("⟡ 边收边解析：完整对象 #" + index + "（原始键：" + String.join(", ", c.rawKeys) + "）");
        emitCandidateFixes(c, emit);
        emit.accept("   解析结果：编号=" + c.buoyCompact.stream().map(TextKit::displayId).collect(Collectors.joining("/"))
                + "，类别=" + c.category + "，等级=" + c.severity + "，处置=" + c.suggestion);
    }

    private void emitCandidateFixes(Candidate c, Consumer<String> emit) {
        if (c.fixes.isEmpty()) {
            emit.accept("   字段全部规范，无需修复");
        } else {
            for (String f : c.fixes) {
                emit.accept("   🔧 就地修复：" + f);
            }
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
