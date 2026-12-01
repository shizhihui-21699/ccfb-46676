package com.example.buoy.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 领域模型集合：口述段落、结构化缺陷记录、人工复核任务、单次模型调用花费、段落处理结果。
 */
public final class Models {

    private Models() {
    }

    /** 一段巡检口述转写文字。 */
    public record Segment(String id, String text) {
    }

    /** 最终自动入库的结构化缺陷记录（航标编号已通过台账核验）。 */
    public record DefectRecord(
            String recordId,
            String segmentId,
            String buoyId,
            String buoyName,
            String riverSection,
            String mileage,
            String category,
            String severity,
            String suggestion,
            int sourceAttempt,
            List<String> repairNotes) {
    }

    /** 转人工复核的任务；partial 携带已拿到的部分字段，供人工/下一轮使用。 */
    public record ReviewTask(
            String taskId,
            String segmentId,
            String reasonCode,
            String reasonText,
            String buoyId,
            String partial,
            String transcriptExcerpt) {
    }

    /** 一次模型调用的计量与传输情况。 */
    public record AttemptCost(
            int attempt,
            int inputUnits,
            int outputUnits,
            long latencyMs,
            boolean connectionBroken,
            boolean budgetAborted,
            String error) {
        public int totalUnits() {
            return inputUnits + outputUnits;
        }
    }

    /** 一个段落的完整处理结果。 */
    public static final class SegmentResult {
        private final Segment segment;
        private final List<DefectRecord> records = new ArrayList<>();
        private final List<ReviewTask> reviews = new ArrayList<>();
        private final List<AttemptCost> costs = new ArrayList<>();
        private final List<String> events = new ArrayList<>();
        private boolean budgetExceeded;

        public SegmentResult(Segment segment) {
            this.segment = segment;
        }

        public Segment segment() {
            return segment;
        }

        public List<DefectRecord> records() {
            return records;
        }

        public List<ReviewTask> reviews() {
            return reviews;
        }

        public List<AttemptCost> costs() {
            return costs;
        }

        public List<String> events() {
            return events;
        }

        public boolean budgetExceeded() {
            return budgetExceeded;
        }

        public void budgetExceeded(boolean value) {
            this.budgetExceeded = value;
        }

        public int totalUnits() {
            return costs.stream().mapToInt(AttemptCost::totalUnits).sum();
        }

        /** 重试（第 2 次及以后）花费。 */
        public int retryUnits() {
            return costs.stream().filter(c -> c.attempt() >= 2).mapToInt(AttemptCost::totalUnits).sum();
        }
    }
}
