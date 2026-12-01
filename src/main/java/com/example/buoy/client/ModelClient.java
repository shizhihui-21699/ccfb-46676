package com.example.buoy.client;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * 模型接口客户端：以流式方式 POST JSON，逐块回调。
 * 连接中途断开会以 {@link StreamResult#connectionBroken()} 返回（已收内容仍在 rawText 中）；
 * 额度守卫可在回调中抛出 {@link BudgetStop}，客户端立即关闭流并以 budgetAborted 返回。
 *
 * 默认指向本地模拟服务 {@code http://127.0.0.1:18080/v1/extract}；
 * 接入真实模型时只需替换 URL 与请求/响应适配（SSE 解析可在 ChunkSink 一侧完成）。
 */
public final class ModelClient {

    public static final String DEFAULT_URL = "http://127.0.0.1:18080/v1/extract";

    /** 额度守卫要求停止读取时抛出的运行时信号。 */
    public static final class BudgetStop extends RuntimeException {
        public BudgetStop() {
            super("重试花费超过额度，停止读取");
        }
    }

    /** 流式读取结果。 */
    public record StreamResult(
            int statusCode,
            String rawText,
            boolean connectionBroken,
            boolean budgetAborted,
            String error,
            long latencyMs) {
    }

    @FunctionalInterface
    public interface ChunkSink {
        void onChunk(String chunk);
    }

    private final HttpClient http;
    private final String url;

    public ModelClient() {
        this(DEFAULT_URL);
    }

    public ModelClient(String url) {
        this.url = url;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    public String url() {
        return url;
    }

    public StreamResult streamExtract(String requestJson, ChunkSink sink) {
        long t0 = System.nanoTime();
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(requestJson, StandardCharsets.UTF_8))
                .build();

        StringBuilder raw = new StringBuilder();
        boolean broken = false;
        boolean aborted = false;
        String error = null;
        int status = -1;

        try {
            HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            status = response.statusCode();
            if (status != 200) {
                String body = readAll(response.body());
                error = "HTTP " + status + ": " + abbreviate(body);
                raw.append(body);
            } else {
                try (InputStream in = response.body();
                     Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                    char[] buf = new char[2048];
                    int n;
                    while ((n = reader.read(buf)) != -1) {
                        String chunk = new String(buf, 0, n);
                        raw.append(chunk);
                        try {
                            sink.onChunk(chunk);
                        } catch (BudgetStop stop) {
                            aborted = true;
                            break;
                        }
                    }
                }
            }
        } catch (BudgetStop stop) {
            aborted = true;
        } catch (IOException e) {
            broken = true;
            error = e.getClass().getSimpleName() + ": " + e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            broken = true;
            error = "InterruptedException: " + e.getMessage();
        }
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        return new StreamResult(status, raw.toString(), broken, aborted, error, ms);
    }

    private static String readAll(InputStream in) throws IOException {
        try (Reader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[2048];
            int n;
            while ((n = r.read(buf)) != -1) {
                sb.append(buf, 0, n);
            }
            return sb.toString();
        }
    }

    private static String abbreviate(String s) {
        if (s == null) {
            return "";
        }
        return s.length() <= 200 ? s : s.substring(0, 200) + "...";
    }
}
