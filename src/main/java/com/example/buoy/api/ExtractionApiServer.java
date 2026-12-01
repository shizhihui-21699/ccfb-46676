package com.example.buoy.api;

import com.example.buoy.ledger.BuoyLedger;
import com.example.buoy.model.Models.DefectRecord;
import com.example.buoy.model.Models.ReviewTask;
import com.example.buoy.model.Models.Segment;
import com.example.buoy.model.Models.SegmentResult;
import com.example.buoy.pipeline.Pipeline;
import com.example.buoy.json.Json;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 抽取后端 HTTP 服务（JDK 内置 HttpServer，零依赖）：
 * <ul>
 *   <li>{@code POST /api/extract}：body 为 {"segmentId":"S001","text":"口述转写…"}，
 *       同步跑完流式抽取/修复/重试/额度/台账核验，返回结构化记录、人工任务、花费与事件流；</li>
 *   <li>{@code GET /api/ledger}：返回本地台账；</li>
 *   <li>{@code GET /health}：健康检查。</li>
 * </ul>
 * 生产化时可把 {@link Pipeline} 换成 Spring Bean、把事件流换成 SSE/WebSocket 推送。
 */
public final class ExtractionApiServer implements AutoCloseable {

    private final HttpServer server;
    private final BuoyLedger ledger;
    private final Pipeline pipeline;
    private final AtomicLong segmentSeq = new AtomicLong();

    public ExtractionApiServer(int port, BuoyLedger ledger, Pipeline pipeline) throws IOException {
        this.ledger = ledger;
        this.pipeline = pipeline;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/api/extract", this::handleExtract);
        server.createContext("/api/ledger", this::handleLedger);
        server.createContext("/health", this::handleHealth);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "buoy-api-worker");
            t.setDaemon(true);
            return t;
        }));
    }

    public void start() {
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    // ------------------------------------------------------------------ handlers

    private void handleHealth(HttpExchange ex) throws IOException {
        writeJson(ex, 200, Map.of("status", "ok", "service", "buoy-defect-extractor"));
    }

    private void handleLedger(HttpExchange ex) throws IOException {
        List<Map<String, Object>> list = new ArrayList<>();
        for (BuoyLedger.Entry e : ledger.entries()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("buoyId", e.id());
            m.put("name", e.name());
            m.put("riverSection", e.section());
            m.put("mileage", e.mileage());
            m.put("type", e.type());
            list.add(m);
        }
        writeJson(ex, 200, Map.of("count", list.size(), "ledger", list));
    }

    private void handleExtract(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            writeJson(ex, 405, Map.of("error", "只支持 POST"));
            return;
        }
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Map<String, Object> req;
        try {
            req = Json.parseObject(body);
        } catch (RuntimeException e) {
            writeJson(ex, 400, Map.of("error", "请求体不是合法 JSON: " + e.getMessage()));
            return;
        }
        String text = req.get("text") == null ? null : String.valueOf(req.get("text"));
        if (text == null || text.isBlank()) {
            writeJson(ex, 400, Map.of("error", "缺少 text 字段（口述转写文字）"));
            return;
        }
        String segmentId = req.get("segmentId") == null
                ? "API-" + segmentSeq.incrementAndGet()
                : String.valueOf(req.get("segmentId"));

        List<String> events = new ArrayList<>();
        SegmentResult result;
        try {
            result = pipeline.process(new Segment(segmentId, text), events::add);
        } catch (RuntimeException e) {
            writeJson(ex, 500, Map.of("error", "流水线处理失败: " + e.getMessage()));
            return;
        }

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("segmentId", segmentId);
        resp.put("events", events);
        resp.put("records", toRecordMaps(result.records()));
        resp.put("manualReviews", toReviewMaps(result.reviews()));
        resp.put("costs", toCostMaps(result));
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("totalUnits", result.totalUnits());
        totals.put("retryUnits", result.retryUnits());
        totals.put("budgetExceeded", result.budgetExceeded());
        totals.put("autoRecords", result.records().size());
        totals.put("manualReviews", result.reviews().size());
        resp.put("totals", totals);
        writeJson(ex, 200, resp);
    }

    // ------------------------------------------------------------------ DTO

    private List<Map<String, Object>> toRecordMaps(List<DefectRecord> records) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (DefectRecord r : records) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("recordId", r.recordId());
            m.put("segmentId", r.segmentId());
            m.put("buoyId", r.buoyId());
            m.put("buoyName", r.buoyName());
            m.put("riverSection", r.riverSection());
            m.put("mileage", r.mileage());
            m.put("category", r.category());
            m.put("severity", r.severity());
            m.put("suggestion", r.suggestion());
            m.put("sourceAttempt", r.sourceAttempt());
            m.put("repairNotes", r.repairNotes());
            list.add(m);
        }
        return list;
    }

    private List<Map<String, Object>> toReviewMaps(List<ReviewTask> reviews) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (ReviewTask t : reviews) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("taskId", t.taskId());
            m.put("segmentId", t.segmentId());
            m.put("reasonCode", t.reasonCode());
            m.put("reasonText", t.reasonText());
            m.put("buoyId", t.buoyId());
            m.put("partial", t.partial());
            m.put("transcriptExcerpt", t.transcriptExcerpt());
            list.add(m);
        }
        return list;
    }

    private List<Map<String, Object>> toCostMaps(SegmentResult result) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (var c : result.costs()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("attempt", c.attempt());
            m.put("inputUnits", c.inputUnits());
            m.put("outputUnits", c.outputUnits());
            m.put("totalUnits", c.totalUnits());
            m.put("latencyMs", c.latencyMs());
            m.put("connectionBroken", c.connectionBroken());
            m.put("budgetAborted", c.budgetAborted());
            m.put("error", c.error());
            list.add(m);
        }
        return list;
    }

    private static void writeJson(HttpExchange ex, int status, Object body) throws IOException {
        byte[] data = Json.writeCompact(body).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, data.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(data);
        }
    }
}
