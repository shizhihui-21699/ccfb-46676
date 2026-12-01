package com.example.buoy.report;

import com.example.buoy.model.Models.AttemptCost;
import com.example.buoy.model.Models.DefectRecord;
import com.example.buoy.model.Models.ReviewTask;
import com.example.buoy.model.Models.SegmentResult;
import com.example.buoy.text.ConsoleTable;
import com.example.buoy.text.TextKit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 命令行汇总：自动入库记录、人工复核队列、逐段/逐次花费统计。
 */
public final class ReportPrinter {

    private ReportPrinter() {
    }

    public static void printSummary(List<SegmentResult> results, int retryBudget) {
        printRecords(results);
        printReviews(results);
        printCosts(results, retryBudget);
    }

    private static void printRecords(List<SegmentResult> results) {
        System.out.println();
        System.out.println("━━━━━━━━━━━━━━━━ 一、结构化缺陷记录（自动入库；航标编号均通过本地台账核验） ━━━━━━━━━━━━━━━━");
        List<String[]> rows = new ArrayList<>();
        for (SegmentResult r : results) {
            for (DefectRecord rec : r.records()) {
                rows.add(new String[]{
                        rec.recordId(),
                        rec.segmentId(),
                        rec.buoyId(),
                        rec.buoyName() + " " + rec.mileage(),
                        rec.category(),
                        rec.severity(),
                        rec.suggestion()});
            }
        }
        if (rows.isEmpty()) {
            System.out.println("（没有自动入库记录）");
            return;
        }
        ConsoleTable.print(
                new String[]{"记录号", "段落", "航标编号", "台账名称/里程", "缺陷类别", "等级", "建议处置"},
                rows,
                new int[]{11, 7, 10, 22, 14, 6, 48});
        System.out.println("合计自动入库 " + rows.size() + " 条。");
    }

    private static void printReviews(List<SegmentResult> results) {
        System.out.println();
        System.out.println("━━━━━━━━━━━━━━━━━━━━ 二、人工复核队列（修不了/查不到/超额度，带部分结果） ━━━━━━━━━━━━━━━━━━━━");
        List<String[]> rows = new ArrayList<>();
        for (SegmentResult r : results) {
            for (ReviewTask t : r.reviews()) {
                rows.add(new String[]{
                        t.taskId(),
                        t.segmentId(),
                        t.reasonCode(),
                        t.buoyId() == null ? "-" : t.buoyId(),
                        t.reasonText(),
                        t.partial() == null ? "" : t.partial()});
            }
        }
        if (rows.isEmpty()) {
            System.out.println("（人工复核队列为空）");
            return;
        }
        ConsoleTable.print(
                new String[]{"任务号", "段落", "原因码", "疑似航标", "原因说明", "已拿到的部分"},
                rows,
                new int[]{12, 7, 22, 10, 46, 42});
        Map<String, Integer> byReason = new LinkedHashMap<>();
        for (SegmentResult r : results) {
            for (ReviewTask t : r.reviews()) {
                byReason.merge(t.reasonCode(), 1, Integer::sum);
            }
        }
        System.out.println("合计转人工 " + rows.size() + " 条，原因分布：" + byReason);
    }

    private static void printCosts(List<SegmentResult> results, int retryBudget) {
        System.out.println();
        System.out.println("━━━━━━━━━━━━━━━━━━━━━━━━━━ 三、花费统计（计费单位≈估算 token；额度按每段重试计） ━━━━━━━━━━━━━━━━━━━━━━━━━━━━");

        // 逐次调用明细
        List<String[]> attemptRows = new ArrayList<>();
        int totalCalls = 0;
        int totalInput = 0;
        int totalOutput = 0;
        int broken = 0;
        int aborted = 0;
        for (SegmentResult r : results) {
            for (AttemptCost c : r.costs()) {
                totalCalls++;
                totalInput += c.inputUnits();
                totalOutput += c.outputUnits();
                if (c.connectionBroken()) {
                    broken++;
                }
                if (c.budgetAborted()) {
                    aborted++;
                }
                String status = c.budgetAborted() ? "额度中止"
                        : c.connectionBroken() ? "中途断连后抢救"
                        : "正常完成";
                attemptRows.add(new String[]{
                        r.segment().id(),
                        "第" + c.attempt() + "次",
                        String.valueOf(c.inputUnits()),
                        String.valueOf(c.outputUnits()),
                        String.valueOf(c.totalUnits()),
                        c.latencyMs() + "ms",
                        status});
            }
        }
        ConsoleTable.print(
                new String[]{"段落", "调用", "输入单位", "输出单位", "小计", "耗时", "传输/额度状态"},
                attemptRows,
                new int[]{7, 8, 10, 10, 9, 9, 20});

        // 逐段汇总
        System.out.println();
        List<String[]> segRows = new ArrayList<>();
        int totalRecords = 0;
        int totalReviews = 0;
        int totalRetry = 0;
        for (SegmentResult r : results) {
            totalRecords += r.records().size();
            totalReviews += r.reviews().size();
            totalRetry += r.retryUnits();
            int retryCalls = (int) r.costs().stream().filter(c -> c.attempt() >= 2).count();
            segRows.add(new String[]{
                    r.segment().id(),
                    r.costs().size() + " 次",
                    String.valueOf(r.costs().stream().mapToInt(AttemptCost::inputUnits).sum()),
                    String.valueOf(r.costs().stream().mapToInt(AttemptCost::outputUnits).sum()),
                    String.valueOf(r.totalUnits()),
                    retryCalls == 0 ? "-" : r.retryUnits() + "/" + retryBudget,
                    r.records().size() + " 入 / " + r.reviews().size() + " 人工"});
        }
        ConsoleTable.print(
                new String[]{"段落", "调用数", "输入合计", "输出合计", "总花费", "重试花费/额度", "结果"},
                segRows,
                new int[]{7, 8, 10, 10, 9, 16, 14});

        System.out.println();
        System.out.println("总计：段落 " + results.size() + " 段；模型调用 " + totalCalls
                + " 次（首轮 " + results.size() + " 次 + 重试 " + (totalCalls - results.size()) + " 次）；"
                + "总花费约 " + (totalInput + totalOutput) + " 单位（输入 " + totalInput + " / 输出 " + totalOutput
                + "），其中重试花费 " + totalRetry + " 单位；");
        System.out.println("      传输中断 " + broken + " 次，额度守卫中止 " + aborted
                + " 次；自动入库 " + totalRecords + " 条，转人工 " + totalReviews + " 条。");
        System.out.println("      每段重试额度 = " + retryBudget + " 单位（约 " + retryBudget
                + " token）；超额段落已带部分结果进入人工复核队列。");
    }

    /** 供报告文件复用的简要统计 map。 */
    public static Map<String, Object> totals(List<SegmentResult> results, int retryBudget) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("segments", results.size());
        m.put("modelCalls", results.stream().mapToInt(r -> r.costs().size()).sum());
        m.put("totalUnits", results.stream().mapToInt(SegmentResult::totalUnits).sum());
        m.put("retryUnits", results.stream().mapToInt(SegmentResult::retryUnits).sum());
        m.put("retryBudgetPerSegment", retryBudget);
        m.put("autoRecords", results.stream().mapToInt(r -> r.records().size()).sum());
        m.put("manualReviews", results.stream().mapToInt(r -> r.reviews().size()).sum());
        m.put("budgetAbortedSegments", results.stream().filter(SegmentResult::budgetExceeded).count());
        return m;
    }

    static String clip(String s, int w) {
        return TextKit.truncateWidth(s == null ? "" : s, w);
    }
}
