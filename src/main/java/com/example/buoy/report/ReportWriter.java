package com.example.buoy.report;

import com.example.buoy.json.Json;
import com.example.buoy.model.Models.DefectRecord;
import com.example.buoy.model.Models.ReviewTask;
import com.example.buoy.model.Models.SegmentResult;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把演示结果落盘为 JSON / 事件日志，方便与命令行输出对照。
 */
public final class ReportWriter {

    private ReportWriter() {
    }

    public static List<Path> write(Path outDir, List<SegmentResult> results, int retryBudget) throws IOException {
        Files.createDirectories(outDir);
        List<Path> written = new ArrayList<>();

        List<Map<String, Object>> records = new ArrayList<>();
        for (SegmentResult r : results) {
            for (DefectRecord rec : r.records()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("recordId", rec.recordId());
                m.put("segmentId", rec.segmentId());
                m.put("buoyId", rec.buoyId());
                m.put("buoyName", rec.buoyName());
                m.put("riverSection", rec.riverSection());
                m.put("mileage", rec.mileage());
                m.put("category", rec.category());
                m.put("severity", rec.severity());
                m.put("suggestion", rec.suggestion());
                m.put("sourceAttempt", rec.sourceAttempt());
                m.put("repairNotes", rec.repairNotes());
                records.add(m);
            }
        }
        Path recordsFile = outDir.resolve("defect-records.json");
        Files.writeString(recordsFile, Json.writePretty(records), StandardCharsets.UTF_8);
        written.add(recordsFile);

        List<Map<String, Object>> reviews = new ArrayList<>();
        for (SegmentResult r : results) {
            for (ReviewTask t : r.reviews()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("taskId", t.taskId());
                m.put("segmentId", t.segmentId());
                m.put("reasonCode", t.reasonCode());
                m.put("reasonText", t.reasonText());
                m.put("buoyId", t.buoyId());
                m.put("partial", t.partial());
                m.put("transcriptExcerpt", t.transcriptExcerpt());
                reviews.add(m);
            }
        }
        Path reviewFile = outDir.resolve("manual-review.json");
        Files.writeString(reviewFile, Json.writePretty(reviews), StandardCharsets.UTF_8);
        written.add(reviewFile);

        Map<String, Object> costReport = new LinkedHashMap<>();
        costReport.put("generatedAt", Instant.now().toString());
        costReport.put("costUnit", "estimated tokens (CJK char=1, other chars/4)");
        costReport.put("totals", ReportPrinter.totals(results, retryBudget));
        List<Map<String, Object>> segments = new ArrayList<>();
        for (SegmentResult r : results) {
            Map<String, Object> sm = new LinkedHashMap<>();
            sm.put("segmentId", r.segment().id());
            sm.put("transcript", r.segment().text().trim());
            sm.put("budgetExceeded", r.budgetExceeded());
            sm.put("totalUnits", r.totalUnits());
            sm.put("retryUnits", r.retryUnits());
            sm.put("records", r.records().size());
            sm.put("manualReviews", r.reviews().size());
            List<Map<String, Object>> attemptMaps = new ArrayList<>();
            for (com.example.buoy.model.Models.AttemptCost c : r.costs()) {
                Map<String, Object> am = new LinkedHashMap<>();
                am.put("attempt", c.attempt());
                am.put("inputUnits", c.inputUnits());
                am.put("outputUnits", c.outputUnits());
                am.put("totalUnits", c.totalUnits());
                am.put("latencyMs", c.latencyMs());
                am.put("connectionBroken", c.connectionBroken());
                am.put("budgetAborted", c.budgetAborted());
                am.put("error", c.error());
                attemptMaps.add(am);
            }
            sm.put("attempts", attemptMaps);
            segments.add(sm);
        }
        costReport.put("segments", segments);
        Path costFile = outDir.resolve("cost-report.json");
        Files.writeString(costFile, Json.writePretty(costReport), StandardCharsets.UTF_8);
        written.add(costFile);

        Path logFile = outDir.resolve("demo-events.log");
        StringBuilder log = new StringBuilder();
        for (SegmentResult r : results) {
            for (String e : r.events()) {
                log.append(e).append('\n');
            }
            log.append('\n');
        }
        Files.writeString(logFile, log.toString(), StandardCharsets.UTF_8);
        written.add(logFile);

        return written;
    }
}
