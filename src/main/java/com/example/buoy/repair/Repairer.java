package com.example.buoy.repair;

import com.example.buoy.text.TextKit;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 就地修复器：
 * 1. 字段名别名/错名映射到四个标准字段（模型常把“航标编号”写成“编号/标号/buoy_id”等）；
 * 2. 航标编号格式规范化，并从一个字段值中拆出多个编号（一段话多航标、一个字段塞多个号）；
 * 3. 缺陷类别、严重程度归一到受控词表；
 * 4. 建议处置做空白整理。
 * 所有修复动作写入 {@link Candidate#fixes}，修不了的（缺字段、查无台账由上层判定）保留原样上交。
 */
public final class Repairer {

    public static final String F_BUOY = "航标编号";
    public static final String F_CATEGORY = "缺陷类别";
    public static final String F_SEVERITY = "严重程度";
    public static final String F_SUGGESTION = "建议处置";

    /** 受控缺陷类别。 */
    public static final String CAT_LIGHT = "灯器故障";
    public static final String CAT_HULL = "标体破损";
    public static final String CAT_PAINT = "涂装褪色";
    public static final String CAT_SHIFT = "标位移位";
    public static final String CAT_MOORING = "锚链系泊故障";
    public static final String CAT_ENTANGLE = "杂物缠绕";
    public static final String CAT_LEAK = "浮体渗漏";
    public static final String CAT_POWER = "供电故障";
    public static final String CAT_OTHER = "其他缺陷";

    public static final String SEV_HIGH = "严重";
    public static final String SEV_MID = "较重";
    public static final String SEV_LOW = "一般";

    private static final Pattern ID_TOKEN = Pattern.compile("[A-Za-z]{1,6}[\\s\\-–—_]*\\d{2,5}");

    /** 规范化键 -> 标准字段。键在注册时统一做 normKey。 */
    private static final Map<String, String> ALIASES = new LinkedHashMap<>();

    static {
        // 航标编号
        for (String k : new String[]{"航标编号", "航标号", "航标", "浮标编号", "编号", "标号", "标识编号",
                "buoyid", "buoy_id", "buoyno", "buoy_no", "buoycode", "buoy_code", "buoy", "id",
                "markerid", "markid", "beaconid"}) {
            ALIASES.put(normKey(k), F_BUOY);
        }
        // 缺陷类别
        for (String k : new String[]{"缺陷类别", "缺陷类型", "缺陷分类", "问题类别", "问题类型",
                "缺陷", "类别", "类型", "故障类别", "故障类型", "category", "defecttype",
                "defect_type", "defectcategory", "faulttype", "fault_type", "type", "kind"}) {
            ALIASES.put(normKey(k), F_CATEGORY);
        }
        // 严重程度
        for (String k : new String[]{"严重程度", "严重等级", "严重级别", "严重度", "等级", "级别",
                "程度", "风险等级", "severity", "level", "priority", "risk", "grade", "criticality"}) {
            ALIASES.put(normKey(k), F_SEVERITY);
        }
        // 建议处置
        for (String k : new String[]{"建议处置", "处置建议", "处理建议", "建议措施", "处置措施",
                "处理办法", "处理意见", "处置意见", "处理措施", "建议", "处置", "action",
                "suggestion", "recommendation", "handling", "advice", "solution"}) {
            ALIASES.put(normKey(k), F_SUGGESTION);
        }
    }

    /** 修复一个完整 JSON 对象。 */
    public Candidate repairObject(Map<String, Object> json, int attempt, String source) {
        Candidate c = new Candidate();
        c.attempt = attempt;
        c.source = source;
        c.structureComplete = true;
        c.truncated = false;

        String[] values = new String[4]; // buoy, category, severity, suggestion
        String[] usedKeys = new String[4];
        for (Map.Entry<String, Object> e : json.entrySet()) {
            String key = e.getKey();
            c.rawKeys.add(key);
            String field = ALIASES.get(normKey(key));
            if (field == null) {
                c.fixes.add("未识别字段名「" + key + "」，已忽略（不在四个标准字段内）");
                continue;
            }
            int idx = fieldIndex(field);
            if (values[idx] != null) {
                c.fixes.add("字段「" + key + "」与已取字段「" + usedKeys[idx] + "」同属 " + field + "，保留首个值");
                continue;
            }
            values[idx] = asString(e.getValue());
            usedKeys[idx] = key;
            if (!key.equals(field)) {
                c.fixes.add("字段名写错/别名「" + key + "」→ 标准字段「" + field + "」");
            }
        }

        applyBuoy(c, values[0], usedKeys[0]);
        applyCategory(c, values[1], usedKeys[1]);
        applySeverity(c, values[2], usedKeys[2]);
        applySuggestion(c, values[3], usedKeys[3]);
        return c;
    }

    /** 修复残片抢救出的键值对（对象未闭合）。 */
    public Candidate repairSalvage(Map<String, String> pairs, int attempt) {
        Candidate c = new Candidate();
        c.attempt = attempt;
        c.source = "残片抢救";
        c.structureComplete = false;
        c.truncated = true;
        c.fixes.add("模型流在 JSON 对象闭合前中断，从残片正则抢救字段，末字段可能不完整");
        c.rawKeys.addAll(pairs.keySet());

        String[] values = new String[4];
        String[] usedKeys = new String[4];
        for (Map.Entry<String, String> e : pairs.entrySet()) {
            String field = ALIASES.get(normKey(e.getKey()));
            if (field == null) {
                c.fixes.add("残片中未识别字段名「" + e.getKey() + "」，已忽略");
                continue;
            }
            int idx = fieldIndex(field);
            if (values[idx] == null) {
                values[idx] = e.getValue();
                usedKeys[idx] = e.getKey();
                if (!e.getKey().equals(field)) {
                    c.fixes.add("残片字段名「" + e.getKey() + "」→ 标准字段「" + field + "」");
                }
            }
        }
        applyBuoy(c, values[0], usedKeys[0]);
        applyCategory(c, values[1], usedKeys[1]);
        applySeverity(c, values[2], usedKeys[2]);
        applySuggestion(c, values[3], usedKeys[3]);
        return c;
    }

    // ------------------------------------------------------------------ 字段归一

    private void applyBuoy(Candidate c, String raw, String rawKey) {
        c.buoyRaw = raw;
        if (raw == null || raw.isBlank()) {
            return;
        }
        Matcher m = ID_TOKEN.matcher(raw);
        while (m.find()) {
            String token = m.group();
            String compact = TextKit.compactId(token);
            if (!c.buoyCompact.contains(compact)) {
                c.buoyCompact.add(compact);
                String canonical = TextKit.displayId(compact);
                if (!token.equalsIgnoreCase(canonical) && !token.equals(canonical)) {
                    c.fixes.add("航标编号格式规范化：「" + token.trim() + "」→「" + canonical + "」");
                }
            }
        }
        if (c.buoyCompact.isEmpty()) {
            // 值里没有“字母+数字”形态的编号，仍保留规范化结果，交给台账精确核验，不臆造编号
            String compact = TextKit.compactId(raw);
            if (!compact.isEmpty()) {
                c.buoyCompact.add(compact);
                c.fixes.add("航标编号值「" + raw.trim() + "」不符合常见编号形态，保留规范化结果待台账核验");
            }
        }
        if (c.buoyCompact.size() > 1) {
            c.fixes.add("一个航标字段中出现 " + c.buoyCompact.size() + " 个编号，将拆分为多条记录："
                    + c.buoyCompact.stream().map(TextKit::displayId).reduce((a, b) -> a + "、" + b).orElse(""));
        }
    }

    private void applyCategory(Candidate c, String raw, String rawKey) {
        c.categoryRaw = raw;
        if (raw == null || raw.isBlank()) {
            return;
        }
        String r = raw.trim();
        String canon = normalizeCategory(r);
        c.category = canon;
        if (!canon.equals(r)) {
            c.fixes.add("缺陷类别归一：「" + r + "」→ 受控词表「" + canon + "」");
        } else if (!isControlledCategory(r)) {
            c.fixes.add("缺陷类别「" + r + "」不在受控词表，保留模型原文");
        }
    }

    private void applySeverity(Candidate c, String raw, String rawKey) {
        c.severityRaw = raw;
        if (raw == null || raw.isBlank()) {
            return;
        }
        String r = raw.trim();
        String canon = normalizeSeverity(r);
        c.severity = canon;
        if (!canon.equals(r)) {
            c.fixes.add("严重程度归一：「" + r + "」→「" + canon + "」");
        }
    }

    private void applySuggestion(Candidate c, String raw, String rawKey) {
        c.suggestionRaw = raw;
        if (raw == null || raw.isBlank()) {
            return;
        }
        String normalized = raw.replaceAll("\\s+", " ").trim();
        c.suggestion = normalized;
        if (!normalized.equals(raw.trim())) {
            c.fixes.add("建议处置空白字符已整理");
        }
    }

    static int fieldIndex(String field) {
        return switch (field) {
            case F_BUOY -> 0;
            case F_CATEGORY -> 1;
            case F_SEVERITY -> 2;
            default -> 3;
        };
    }

    private static String asString(Object o) {
        if (o == null) {
            return null;
        }
        if (o instanceof String s) {
            return s.trim();
        }
        return String.valueOf(o).trim();
    }

    static String normKey(String key) {
        if (key == null) {
            return "";
        }
        return key.trim().toLowerCase().replaceAll("[\\s_\\-–—]+", "");
    }

    static boolean isControlledCategory(String c) {
        return CAT_LIGHT.equals(c) || CAT_HULL.equals(c) || CAT_PAINT.equals(c)
                || CAT_SHIFT.equals(c) || CAT_MOORING.equals(c) || CAT_ENTANGLE.equals(c)
                || CAT_LEAK.equals(c) || CAT_POWER.equals(c) || CAT_OTHER.equals(c);
    }

    /** 关键词规则归一到受控类别；顺序即优先级（先识别专门故障，再识别通用破损）。 */
    static String normalizeCategory(String raw) {
        String r = raw;
        if (containsAny(r, "灯器", "灯具", "灯泡", "灯头", "灯光", "灯质", "闪光灯", "不亮", "闪个", "一直闪", "光源")) {
            return CAT_LIGHT;
        }
        if (containsAny(r, "渗漏", "漏水", "进水", "渗水", "浮体", "浮筒", "舱")) {
            return CAT_LEAK;
        }
        if (containsAny(r, "太阳能", "电池", "供电", "电源", "充电", "电力", "线路")) {
            return CAT_POWER;
        }
        if (containsAny(r, "锚链", "系泊", "走锚", "锚", "沉石", "缆绳")) {
            return CAT_MOORING;
        }
        if (containsAny(r, "缠绕", "杂物", "渔网", "水草", "垃圾", "漂浮物", "挂")) {
            return CAT_ENTANGLE;
        }
        if (containsAny(r, "移位", "位移", "偏移", "偏离", "走标", "标位", "漂")) {
            return CAT_SHIFT;
        }
        if (containsAny(r, "褪色", "掉色", "油漆", "涂装", "漆面", "颜色脱落", "掉漆")) {
            return CAT_PAINT;
        }
        if (containsAny(r, "破损", "损坏", "破坏", "裂纹", "裂缝", "断裂", "变形", "撞", "脱落", "朽", "腐蚀", "歪")) {
            return CAT_HULL;
        }
        return r;
    }

    /** 严重程度归一：支持中文等级、英文、罗马数字/阿拉伯数字等级。 */
    static String normalizeSeverity(String raw) {
        String r = raw.trim();
        String low = r.toLowerCase();
        if (containsAny(low, "紧急", "危急", "危险", "立即", "马上", "严重", "重大", "高危",
                "high", "critical", "urgent", "severe")
                || r.matches(".*[3Ⅲ].*") || r.contains("III")) {
            return SEV_HIGH;
        }
        if (containsAny(r, "较重", "中等", "中度", "明显", "偏大", "中级",
                "medium", "moderate", "mid") || r.contains("Ⅱ") || r.contains("II")) {
            return SEV_MID;
        }
        if (containsAny(r, "轻微", "一般", "轻度", "较小", "轻微", "普通", "低",
                "low", "minor", "normal") || r.contains("Ⅰ") || r.contains("I")) {
            return SEV_LOW;
        }
        if (r.matches("^[1-3]$")) {
            return switch (r) {
                case "3" -> SEV_HIGH;
                case "2" -> SEV_MID;
                default -> SEV_LOW;
            };
        }
        return r;
    }

    private static boolean containsAny(String text, String... keywords) {
        for (String k : keywords) {
            if (text.contains(k)) {
                return true;
            }
        }
        return false;
    }
}
