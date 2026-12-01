# 内河航标巡检口述记录 → 结构化缺陷抽取（Java 17 演示）

航标巡检员每天回传几百段口述记录的转写文字。本项目用纯 JDK（**零第三方依赖**）实现一个后端处理流水线：

> 口述文本 → 调用本地模拟模型（流式、会断连、会夹带解释、会写错字段名）→ **边收边解析** → 能修的就地修好 → 修不了的**携带已拿到的部分重试一次** → 重试花费受**每段额度**约束，超额转人工 → 航标编号**必须命中本地台账** → 一段话多个航标**拆成多条、不重不漏** → 命令行演示样例结果与花费统计。

## 快速开始

要求 JDK 17+（脚本会自动探测 `PATH`、`JAVA_HOME`、Homebrew 的 `openjdk@17/21`；本机 `java` 不在 PATH 时也能找到 `/opt/homebrew/opt/openjdk@17`）。

```bash
./run.sh demo                 # 编译 + 跑 S001–S006 六个样例，打印事件流/结果表/花费统计
./run.sh demo --budget 900    # 可调每段重试额度（默认 1200 计费单位）
./run.sh serve                # 启动抽取 HTTP 服务（默认 API :8080 + 内嵌模拟模型 :18080）
./run.sh mock-server 18080    # 只启动模拟模型服务，供 process 或外部调用
./run.sh process samples.txt  # 处理单个口述文件（可 --url 指向任意模型接口）
./run.sh help
```

也可用 Maven：`mvn compile exec:java -Dexec.args="demo"`（`pom.xml` 已提供，无依赖）。

演示结束后还会写出四份报告到 `output/`：

| 文件 | 内容 |
|---|---|
| `defect-records.json` | 自动入库的结构化缺陷记录（含台账信息与修复说明） |
| `manual-review.json` | 人工复核队列（原因码、疑似航标、携带的部分结果、原文摘录） |
| `cost-report.json` | 逐段/逐次调用的输入输出花费、断连/额度中止标记、汇总 |
| `demo-events.log` | 完整处理事件流（每条修复、每次解析、每次决策） |

仓库内附带一份最近一次完整会话留档：`output/demo-session.txt`。

## 六个样例与预期行为

样例原文在 `src/main/resources/samples/S001.txt … S006.txt`，模拟模型脚本在 `mock/MockScenarios.java`，按请求体里的 `segmentId` 切换行为：

| 段落 | 口述要点 | 模拟模型行为 | 系统处理与结果 |
|---|---|---|---|
| **S001** | NH-0101 灯器不亮、紧急 | 规范 JSON、四个标准字段、分 6 片流式吐出 | 直接入库 `R-S001-01`（灯器故障/严重） |
| **S002** | `NH0102` 油漆脱落+裂纹 | 前后夹带解释文字；字段写成 `编号/缺陷类型/等级/处理办法`；编号无连字符；等级给“较重” | 4 个错字段名全部别名映射；`NH0102→NH-0102` 台账命中；类别归一为「涂装褪色」；入库 `R-S002-01` |
| **S003** | NH-0103 移位+锚链松 | 首轮在 `建议处置":"复测标位` 处**物理断连**（无 chunk 结束帧直接关 socket）；残片抢救出 4 个字段但末值残缺 → 携带部分结果重试；重试返回**两条**完整记录（移位 + 锚链故障） | 首轮触发唯一一次重试；残缺的移位记录被重试完整版**合并取代**；入库 `R-S003-01/02` 两条 |
| **S004** | 一段话说 NH-0105、NH-0106、**NH-0199** 三个标 | 返回 3 个对象，其中 NH-0106 用 `标号/缺陷类型/等级/处理建议` 错名；NH-0199 台账没有 | NH-0105、NH-0106 修复后入库；**NH-0199 精确核验查无此号 → `T-S004-01 BUOY_NOT_IN_LEDGER` 转人工，不硬塞** |
| **S005** | `NH0108 和 NH-0109` 供电问题，且重复确认 NH-0108 | 第一个对象用英文键 `buoy_id/category/severity/action`，且一个字段塞 `NH0108、NH-0109` 两个号、等级 `medium`；第二个对象重复描述 NH-0108（`中等`） | 多编号字段**扇出拆分**为两条；英文键/等级归一；NH-0108 的重复同键记录**去重合并**；最终入库 `R-S005-01(NH-0108)`、`R-S005-02(NH-0109)` |
| **S006** | NH-0110 被撞、标体歪斜、反射器脱落、危险 | 首轮只吐出 `[{"航标编号":"NH-0110",` 即断连；重试极度啰嗦（约 1400 字解释，迟迟不输出 JSON） | 首轮抢救到编号 → 重试；额度守卫在流式过程中按累计花费实时计费，**重试花费 1224 > 额度 1200 时立即中止读取**；`T-S006-01 RETRY_BUDGET_EXCEEDED` 带 NH-0110 部分结果转人工 |

最近一次完整演示的汇总数字（确定性脚本，时延除外）：**6 段、8 次模型调用（6 首轮 + 2 重试）、总花费约 4798 计费单位（输入 3597 / 输出 1201），其中重试 1929；断连 2 次、额度中止 1 次；自动入库 8 条、转人工 2 条**。

## 架构与处理流程

```
src/main/java/com/example/buoy/
├── Main.java                     # CLI：demo / serve / mock-server / process / help
├── text/
│   ├── TextKit.java              # 花费估算、编号紧凑规范化、终端宽度对齐/截断
│   └── ConsoleTable.java         # 中文等宽表格
├── json/Json.java                # 零依赖递归下降 JSON 解析/写入 + 残片正则抢救
├── ledger/BuoyLedger.java         # CSV 台账加载、compact 精确核验、原文提及扫描
├── mock/
│   ├── MockModelServer.java       # 原生 Socket HTTP/1.1 + chunked 流式模拟服务
│   └── MockScenarios.java        # S001–S006 两轮脚本（片段、时延、是否 abrupt 断连）
├── client/ModelClient.java        # java.net.http 流式客户端；BudgetStop 额度中止信号
├── parse/StreamParseSession.java  # 增量括号扫描：完整对象即时回调，流末残片交抢救
├── repair/
│   ├── Candidate.java             # 候选（原值/归一值/修复审计）
│   └── Repairer.java              # 别名映射、编号拆分、类别/等级受控词归一
├── pipeline/Pipeline.java         # 编排：请求→流式解析→修复→重试决策→额度→拆分/合并/核验
├── api/ExtractionApiServer.java   # JDK HttpServer 暴露 POST /api/extract 等
└── report/
    ├── ReportPrinter.java         # 命令行三张表 + 花费总计
    └── ReportWriter.java         # output/*.json 与事件日志
src/main/resources/
├── ledger/buoy-ledger.csv        # 12 个在管航标（编号/名称/区段/里程/类型）
└── samples/S001.txt … S006.txt    # 6 段口述样例
```

### 关键机制

**1. 边收边解析（不是等整段返回）**
`ModelClient` 用 `BodyHandlers.ofInputStream()` 逐块读取；每块喂给 `StreamParseSession`。扫描器在**字符串/转义感知**的括号深度归零时立刻切出完整 JSON 对象并回调修复——样例日志里可以看到对象在流未结束时就已解析、修复、打印。流结束后缓冲区尾部若有永不闭合的残对象，用正则 `"(key)"\s*:\s*"((?:\\.|[^"\\])*)"` 抢救键值（末个字符串允许没有闭合引号）。

**2. 就地修复（全部留痕）**
- 字段别名表覆盖中英文错名：`编号/标号/航标号/buoy_id/buoyNo/id… → 航标编号`，`缺陷类型/问题类别/category/defect_type… → 缺陷类别`，`等级/严重级别/severity/level/medium… → 严重程度`，`处理办法/处置建议/action/suggestion… → 建议处置`；未识别字段忽略并记录。
- 编号规范化：全角转半角、大写、去 `- _ — 空格` 得紧凑键（`nh－0102 ` → `NH0102`），台账与抽取结果都用紧凑键**精确**匹配；展示时还原为 `NH-0102`。
- 一个编号字段里用 `[A-Za-z]{1,6}[\s\-–—_]*\d{2,5}` 找出全部编号（`NH-0105、NH-0106、NH-0199`），逐个扇出。
- 类别按关键词优先级归到 9 个受控词（灯器故障/标体破损/涂装褪色/标位移位/锚链系泊故障/杂物缠绕/浮体渗漏/供电故障/其他缺陷）；严重程度支持中文、英文（high/medium/low）、罗马/阿拉伯数字等级，归一到 `严重/较重/一般`。
- 每一条修复都写入 `Candidate.fixes` 并打印/进报告 `repairNotes`，可审计。

**3. 重试与额度**
每段最多两次调用。首轮结束后只要满足任一条件就携带 `previousPartial`（已修复的部分结果 JSON）重试一次：
- 有候选被截断（残片抢救）或缺四个必备字段；
- 零解析结果；
- 原文扫描命中的在册航标没有被任何候选覆盖（漏抽补漏）。

花费单位是透明估算：CJK 字符每个 1 单位、其余非空白字符每 4 个 1 单位（约等于 token 量级；接真实模型时改用服务商 `usage`）。**重试额度 `--budget`（默认 1200）在流式接收过程中逐块累计 `请求输入 + 已收输出`，一旦超限立即抛出 `BudgetStop` 关闭流**，该段未完成项带部分结果进入人工队列（原因码 `RETRY_BUDGET_EXCEEDED`）。S003 重试花费 705 < 1200 成功；S006 重试 1224 > 1200 被中止。

**4. 台账核验：查不到绝不硬塞**
最终每条展开后的航标都用紧凑键查 `buoy-ledger.csv`：命中才生成 `DefectRecord`（附带台账名称/区段/里程）；不命中生成 `BUOY_NOT_IN_LEDGER` 人工任务，模型给的类别/等级/处置作为部分信息随单保留。台账预检同时用宽松正则（字母前缀+可选分隔符+数字）扫描原文，用于**覆盖检查**：原文提到的在册航标若两轮都没产出候选，生成 `MISSED_BUOY` 人工补录——保证“不漏”。

**5. 拆条与去重**
- 多航标：模型返回数组天然多条；模型把多个号塞进一个字段时由编号提取扇出；
- 去重/合并键为 `(航标紧凑键, 归一类别, 归一等级)`：跨轮、跨对象的同键候选合并为一条，优先选结构完整、内容更全（建议更长、轮次更新）的代表，修复说明取并集。S003 首轮残缺记录被重试完整版取代但仍参与合并审计；S005 的 NH-0108 两条重复合一。

**6. 人工复核队列**
原因码：`BUOY_NOT_IN_LEDGER`（台账查无）、`INCOMPLETE_RECORD`（重试后仍残缺）、`RETRY_BUDGET_EXCEEDED`（额度耗尽中止）、`MISSED_BUOY`（漏抽）、`PIPELINE_FAILURE`（服务不可用等兜底）。每个任务带任务号、段落、疑似航标、原因说明、已拿到的部分 JSON、原文摘录。

## HTTP 服务模式

```bash
./run.sh serve --port 8080            # API + 内嵌模拟模型
# 或对接独立/真实模型：
./run.sh serve --port 8080 --model-url http://127.0.0.1:18080/v1/extract
```

```bash
curl -s http://127.0.0.1:8080/health
curl -s http://127.0.0.1:8080/api/ledger
curl -s -X POST http://127.0.0.1:8080/api/extract \
  -H 'Content-Type: application/json' \
  -d '{"segmentId":"demo-1","text":"NH-0107标体有裂纹和变形，情况较重，建议安排养护船现场评估并抢修。"}' | python3 -m json.tool
```

响应包含 `records / manualReviews / costs / totals / events`，即命令行演示里的同一套结果。

## 对接真实模型 / 生产化说明

- `ModelClient` 的 URL 可直接换成真实兼容端点；若真实服务返回 SSE（`data: {...}`），在 `ChunkSink` 一侧把 SSE 帧还原成模型文本增量即可，下游解析/修复/额度逻辑不变。
- 花费计量可把 `TextKit.estimateUnits` 替换为响应里的 `usage`（注意流式末帧或用量字段），额度守卫的位置不变。
- `Pipeline` 是纯 Java 类、无框架依赖，可直接包成 Spring `@Service`；人工队列与报告落盘可替换为数据库/工单系统；`ExtractionApiServer` 可换成 Spring MVC/WebFlux 并把事件流升级为 SSE 实时推送。
- 批量场景（每天几百段）可对 `Segment` 做线程池并发，`BuoyLedger` 与 `Pipeline` 无状态、线程安全（`Repairer` 无共享可变状态）。

## 已验证

- `./build.sh`（`javac --release 17 -encoding UTF-8`）零警告通过；
- `./run.sh demo` 端到端退出码 0，6 段全部按脚本预期产出（8 入库 / 2 人工），三份 JSON 均通过解析校验；
- `mock-server` + `process` 单文件链路、`serve` HTTP API（含 S004 拆分/查无、S006 额度中止、400/405 错误）、模型端口不可达时两轮失败并转人工兜底，均已实测。
