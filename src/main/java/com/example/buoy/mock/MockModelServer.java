package com.example.buoy.mock;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 本地模拟模型服务：用原生 {@link ServerSocket} 实现最小 HTTP/1.1，
 * 以 chunked 方式逐片吐出 {@link MockScenarios} 中的脚本内容；
 * 对 abrupt 脚本，发完片段后直接关闭 socket（不写 chunk 结束帧），模拟“时常半截断开”。
 *
 * 可作为内嵌服务随 demo 启动，也可用 {@code Main mock-server [port]} 独立运行。
 */
public final class MockModelServer implements AutoCloseable {

    private static final Pattern SEGMENT_ID = Pattern.compile("\"segmentId\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern ATTEMPT = Pattern.compile("\"attempt\"\\s*:\\s*(\\d+)");

    private final ServerSocket serverSocket;
    private final Map<String, MockScenarios.Scenario> scenarios;
    private final Consumer<String> log;
    private final ExecutorService workers;
    private final Thread acceptThread;
    private volatile boolean running;

    private MockModelServer(ServerSocket serverSocket, Consumer<String> log) {
        this.serverSocket = serverSocket;
        this.scenarios = MockScenarios.all();
        this.log = log == null ? s -> {
        } : log;
        AtomicInteger seq = new AtomicInteger();
        ThreadFactory tf = r -> {
            Thread t = new Thread(r, "mock-model-worker-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
        this.workers = Executors.newCachedThreadPool(tf);
        this.running = true;
        this.acceptThread = new Thread(this::acceptLoop, "mock-model-accept");
        this.acceptThread.setDaemon(true);
    }

    /** 在 127.0.0.1:port 启动；port=0 表示随机端口；端口被占时回退随机端口。 */
    public static MockModelServer start(int port, Consumer<String> log) throws IOException {
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        try {
            ss.bind(new InetSocketAddress("127.0.0.1", port), 64);
        } catch (IOException e) {
            if (port == 0) {
                throw e;
            }
            ss.close();
            ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress("127.0.0.1", 0), 64);
        }
        MockModelServer server = new MockModelServer(ss, log);
        server.acceptThread.start();
        return server;
    }

    public int port() {
        return serverSocket.getLocalPort();
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + port() + "/v1/extract";
    }

    @Override
    public void close() {
        running = false;
        try {
            serverSocket.close();
        } catch (IOException ignored) {
        }
        workers.shutdownNow();
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket socket = serverSocket.accept();
                workers.submit(() -> handle(socket));
            } catch (IOException e) {
                if (running) {
                    log.accept("[mock] accept 失败: " + e.getMessage());
                }
                return;
            }
        }
    }

    private void handle(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(15_000);
            BufferedInputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();

            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isBlank()) {
                return;
            }
            String[] parts = requestLine.split(" ");
            String method = parts.length > 0 ? parts[0] : "";
            String path = parts.length > 1 ? parts[1] : "/";

            int contentLength = 0;
            String headerLine;
            while ((headerLine = readLine(in)) != null && !headerLine.isEmpty()) {
                int colon = headerLine.indexOf(':');
                if (colon > 0) {
                    String name = headerLine.substring(0, colon).trim();
                    String value = headerLine.substring(colon + 1).trim();
                    if ("Content-Length".equalsIgnoreCase(name)) {
                        try {
                            contentLength = Integer.parseInt(value);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }

            if ("GET".equalsIgnoreCase(method) && (path.startsWith("/health"))) {
                writeSimple(out, 200, "{\"status\":\"ok\",\"mock\":\"buoy-model\"}");
                log.accept("[mock] GET /health -> 200");
                return;
            }
            if (!"POST".equalsIgnoreCase(method) || !path.startsWith("/v1/extract")) {
                writeSimple(out, 404, "{\"error\":\"not found\"}");
                return;
            }

            byte[] body = in.readNBytes(contentLength);
            String bodyText = new String(body, StandardCharsets.UTF_8);
            String segmentId = extract(SEGMENT_ID, bodyText, "UNKNOWN");
            int attempt = 1;
            Matcher am = ATTEMPT.matcher(bodyText);
            if (am.find()) {
                attempt = Integer.parseInt(am.group(1));
            }

            MockScenarios.Scenario scenario = scenarios.getOrDefault(segmentId, MockScenarios.fallback());
            MockScenarios.Script script = attempt >= 2 && scenario.retry() != null
                    ? scenario.retry() : scenario.first();

            log.accept("[mock] <- POST " + path + " segment=" + segmentId
                    + " attempt=" + attempt + " fragments=" + script.fragments().size()
                    + " abrupt=" + script.abrupt());

            String headers = "HTTP/1.1 200 OK\r\n"
                    + "Content-Type: application/json; charset=utf-8\r\n"
                    + "Transfer-Encoding: chunked\r\n"
                    + "X-Mock-Segment: " + segmentId + "\r\n"
                    + "X-Mock-Attempt: " + attempt + "\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(headers.getBytes(StandardCharsets.US_ASCII));
            out.flush();

            for (String fragment : script.fragments()) {
                byte[] data = fragment.getBytes(StandardCharsets.UTF_8);
                String chunkHead = Integer.toHexString(data.length) + "\r\n";
                out.write(chunkHead.getBytes(StandardCharsets.US_ASCII));
                out.write(data);
                out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
                if (script.delayMs() > 0) {
                    try {
                        Thread.sleep(script.delayMs());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }

            if (script.abrupt()) {
                // 关键：不写 "0\r\n\r\n" 结束帧，直接关闭 socket，客户端看到流中途断开。
                log.accept("[mock] !! 模拟断连 segment=" + segmentId + " attempt=" + attempt);
                return;
            }
            out.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            out.flush();
        } catch (IOException e) {
            // 客户端额度中止时会主动关连接，这里写失败属于预期。
            log.accept("[mock] 连接结束: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private void writeSimple(OutputStream out, int status, String json) throws IOException {
        byte[] data = json.getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + status + " OK\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + data.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        out.write(data);
        out.flush();
    }

    /** 按字节读一行（请求头是 ASCII；保留字节再按 ISO-8859-1 解），遇到 \n 结束。 */
    private static String readLine(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') {
                break;
            }
            if (c != '\r') {
                bos.write(c);
            }
        }
        if (c == -1 && bos.size() == 0) {
            return null;
        }
        return bos.toString(StandardCharsets.ISO_8859_1);
    }

    private static String extract(Pattern p, String text, String fallback) {
        Matcher m = p.matcher(text);
        return m.find() ? m.group(1) : fallback;
    }
}
