package com.example.buoy;

import com.example.buoy.client.ModelClient;
import com.example.buoy.api.ExtractionApiServer;
import com.example.buoy.ledger.BuoyLedger;
import com.example.buoy.mock.MockModelServer;
import com.example.buoy.model.Models.Segment;
import com.example.buoy.model.Models.SegmentResult;
import com.example.buoy.pipeline.Pipeline;
import com.example.buoy.report.ReportPrinter;
import com.example.buoy.report.ReportWriter;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

/**
 * 命令行入口：
 * <ul>
 *   <li>{@code demo}：内嵌本地模拟模型服务，跑完 S001–S006 六个样例并打印结果与花费统计（默认）；</li>
 *   <li>{@code mock-server [port]}：单独启动模拟模型 HTTP 服务；</li>
 *   <li>{@code process < transcript.txt [--url URL] [--budget N]}：处理单个口述文本文件。</li>
 * </ul>
 */
public final class Main {

    private static final List<String> SAMPLE_IDS = List.of("S001", "S002", "S003", "S004", "S005", "S006");

    public static void main(String[] args) throws Exception {
        String command = args.length == 0 ? "demo" : args[0];
        String[] rest = args.length > 1 ? java.util.Arrays.copyOfRange(args, 1, args.length) : new String[0];
        switch (command) {
            case "demo" -> runDemo(rest);
            case "serve" -> runServe(rest);
            case "mock-server", "mock" -> runMockServer(rest);
            case "process", "one" -> runProcess(rest);
            case "help", "-h", "--help" -> usage();
            default -> {
                System.err.println("未知命令: " + command);
                usage();
                System.exit(2);
            }
        }
    }

    // ------------------------------------------------------------------ serve

    private static void runServe(String[] args) throws Exception {
        int apiPort = optionInt(args, "--port", 8080);
        int mockPort = optionInt(args, "--mock-port", 18080);
        int budget = optionInt(args, "--budget", Pipeline.DEFAULT_RETRY_BUDGET);
        String modelUrl = option(args, "--model-url", null);

        BuoyLedger ledger = BuoyLedger.loadClasspath("/ledger/buoy-ledger.csv");

        MockModelServer mock = null;
        if (modelUrl == null) {
            mock = MockModelServer.start(mockPort, msg -> System.out.println("[mock] " + msg));
            modelUrl = mock.baseUrl();
            System.out.println("已内嵌本地模拟模型服务：" + modelUrl);
        } else {
            System.out.println("使用外部模型接口：" + modelUrl);
        }

        ModelClient client = new ModelClient(modelUrl);
        Pipeline pipeline = new Pipeline(ledger, client, budget);
        ExtractionApiServer api = new ExtractionApiServer(apiPort, ledger, pipeline);
        api.start();

        System.out.println("抽取后端服务已启动：http://127.0.0.1:" + api.port());
        System.out.println("  POST /api/extract  示例：");
        System.out.println("    curl -s -X POST http://127.0.0.1:" + api.port() + "/api/extract \\");
        System.out.println("      -H 'Content-Type: application/json' \\");
        System.out.println("      -d '{\"segmentId\":\"S001\",\"text\":\"NH-0101灯器不亮，情况紧急，建议立即更换\"}'");
        System.out.println("  GET  /api/ledger  本地台账；GET /health 健康检查；Ctrl+C 退出。");

        final MockModelServer mockToClose = mock;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            api.close();
            if (mockToClose != null) {
                mockToClose.close();
            }
        }, "serve-shutdown"));
        new CountDownLatch(1).await();
    }

    // ------------------------------------------------------------------ demo

    private static void runDemo(String[] args) throws Exception {
        int port = optionInt(args, "--port", 18080);
        int budget = optionInt(args, "--budget", Pipeline.DEFAULT_RETRY_BUDGET);
        String outDir = option(args, "--out", "output");

        printBanner();
        System.out.println("样例覆盖：S001 规范基线 | S002 解释夹带+错字段名 | S003 半截断连+带部分重试成功");
        System.out.println("          S004 三段多航标+台账查无 | S005 一号多拆+重复去重 | S006 重试超长超额度转人工");
        System.out.println();

        BuoyLedger ledger = BuoyLedger.loadClasspath("/ledger/buoy-ledger.csv");
        System.out.println("本地台账已加载：" + ledger.size() + " 个航标（/ledger/buoy-ledger.csv）");

        try (MockModelServer server = MockModelServer.start(port, null)) {
            System.out.println("本地模拟模型服务已启动：" + server.baseUrl()
                    + "（端口 " + server.port() + "，流式 chunked，含断连/错名/啰嗦脚本）");
            System.out.println();

            ModelClient client = new ModelClient(server.baseUrl());
            Pipeline pipeline = new Pipeline(ledger, client, budget);

            List<SegmentResult> results = new ArrayList<>();
            for (String id : SAMPLE_IDS) {
                String text = readClasspathResource("/samples/" + id + ".txt");
                Segment segment = new Segment(id, text);
                SegmentResult result = pipeline.process(segment, msg -> System.out.println("  " + msg));
                results.add(result);
                System.out.println();
            }

            ReportPrinter.printSummary(results, budget);

            List<Path> files = ReportWriter.write(Paths.get(outDir), results, budget);
            System.out.println();
            System.out.println("报告文件已写出（可与上面的命令行输出对照）：");
            for (Path f : files) {
                System.out.println("  " + f.toAbsolutePath());
            }
        }
    }

    // ------------------------------------------------------------------ mock-server

    private static void runMockServer(String[] args) throws Exception {
        int port = args.length > 0 && !args[0].startsWith("--") ? Integer.parseInt(args[0]) : 18080;
        MockModelServer server = MockModelServer.start(port, msg -> System.out.println(msg));
        Runtime.getRuntime().addShutdownHook(new Thread(server::close, "mock-shutdown"));
        System.out.println("模拟模型服务已启动：" + server.baseUrl());
        System.out.println("健康检查：http://127.0.0.1:" + server.port() + "/health");
        System.out.println("脚本段落 ID：S001..S006（请求体里带 \"segmentId\" 即可触发对应行为）；Ctrl+C 退出。");
        new CountDownLatch(1).await();
    }

    // ------------------------------------------------------------------ process

    private static void runProcess(String[] args) throws Exception {
        String file = null;
        String url = ModelClient.DEFAULT_URL;
        int budget = Pipeline.DEFAULT_RETRY_BUDGET;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--url" -> url = args[++i];
                case "--budget" -> budget = Integer.parseInt(args[++i]);
                default -> {
                    if (!args[i].startsWith("--")) {
                        file = args[i];
                    } else {
                        System.err.println("未知选项: " + args[i]);
                        usage();
                        System.exit(2);
                    }
                }
            }
        }
        if (file == null) {
            System.err.println("用法: Main process <口述文本文件> [--url URL] [--budget N]");
            System.exit(2);
        }
        Path path = Paths.get(file);
        String text = Files.readString(path, StandardCharsets.UTF_8);
        String id = path.getFileName().toString().replaceAll("\\.[^.]+$", "");

        BuoyLedger ledger = BuoyLedger.loadClasspath("/ledger/buoy-ledger.csv");
        Pipeline pipeline = new Pipeline(ledger, new ModelClient(url), budget);
        System.out.println("处理文件：" + path.toAbsolutePath() + "（段落 ID=" + id + "，模型 " + url + "）");
        SegmentResult result = pipeline.process(new Segment(id, text), msg -> System.out.println("  " + msg));
        ReportPrinter.printSummary(List.of(result), budget);
    }

    // ------------------------------------------------------------------ helpers

    private static void printBanner() {
        System.out.println("╔══════════════════════════════════════════════════════════════════════════╗");
        System.out.println("║  内河航道航标巡检口述记录 → 结构化缺陷抽取演示（Java 17，零第三方依赖）      ║");
        System.out.println("║  流式解析 · 就地修复 · 部分结果重试 · 额度守卫 · 台账核验 · 拆条/去重/人工   ║");
        System.out.println("╚══════════════════════════════════════════════════════════════════════════╝");
    }

    private static void usage() {
        System.out.println("""
                用法:
                  ./run.sh demo [--port 18080] [--budget 1200] [--out output]
                      跑内置 6 个样例的完整演示（自动启动本地模拟模型服务）
                  ./run.sh serve [--port 8080] [--mock-port 18080] [--budget 1200] [--model-url URL]
                      启动抽取后端 HTTP 服务（默认同时内嵌模拟模型服务）
                  ./run.sh mock-server [port]
                      单独启动模拟模型 HTTP 服务（默认 18080）
                  ./run.sh process <transcript.txt> [--url http://127.0.0.1:18080/v1/extract] [--budget 1200]
                      处理单个口述文本文件
                  ./run.sh help
                """);
    }

    private static String option(String[] args, String name, String def) {
        for (int i = 0; i < args.length - 1; i++) {
            if (args[i].equals(name)) {
                return args[i + 1];
            }
        }
        return def;
    }

    private static int optionInt(String[] args, String name, int def) {
        String v = option(args, name, null);
        return v == null ? def : Integer.parseInt(v);
    }

    private static String readClasspathResource(String resource) throws IOException {
        try (InputStream in = Main.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IOException("classpath 资源不存在: " + resource
                        + "（请先用 build.sh 编译并复制 resources）");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
