package com.example.buoy.repair;

import java.util.ArrayList;
import java.util.List;

/**
 * 一条从模型输出中得到的候选缺陷（可能来自完整对象，也可能来自残片抢救）。
 * 字段保留原始值与归一化值，{@link #fixes} 记录所有“就地修好”的动作，便于演示与审计。
 */
public final class Candidate {

    public int attempt;
    public String source;
    public boolean structureComplete = true;
    public boolean truncated;

    public final List<String> rawKeys = new ArrayList<>();
    public final List<String> fixes = new ArrayList<>();

    public String buoyRaw;
    public final List<String> buoyCompact = new ArrayList<>();

    public String categoryRaw;
    public String category;

    public String severityRaw;
    public String severity;

    public String suggestionRaw;
    public String suggestion;

    /** 四个必备信息是否都拿到了（注意：残片里凑齐字段也可能被标记 truncated，需重试）。 */
    public boolean allFieldsPresent() {
        return !buoyCompact.isEmpty()
                && category != null && !category.isBlank()
                && severity != null && !severity.isBlank()
                && suggestion != null && !suggestion.isBlank();
    }

    /** 供重试载荷使用的简要描述。 */
    public String partialSummary() {
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"航标编号\":\"").append(buoyRaw == null ? "" : buoyRaw).append('"');
        sb.append(",\"缺陷类别\":\"").append(category == null ? (categoryRaw == null ? "" : categoryRaw) : category).append('"');
        sb.append(",\"严重程度\":\"").append(severity == null ? (severityRaw == null ? "" : severityRaw) : severity).append('"');
        sb.append(",\"建议处置\":\"").append(suggestion == null ? (suggestionRaw == null ? "" : suggestionRaw) : suggestion).append('"');
        if (truncated) {
            sb.append(",\"_残缺\":true");
        }
        sb.append('}');
        return sb.toString();
    }
}
