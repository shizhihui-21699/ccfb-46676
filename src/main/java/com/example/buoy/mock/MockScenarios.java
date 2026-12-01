package com.example.buoy.mock;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 模拟模型的脚本库：按段落 ID 定义首轮 / 重试两轮的流式输出。
 * 刻意制造真实模型的各类毛病：
 * - S001：干净规范 JSON（基线）；
 * - S002：夹带解释文字 + 字段名写错 + 编号小写无分隔符 + 等级英文/别名；
 * - S003：首轮在 JSON 半截处物理断连，残片可抢救；重试返回完整且更全的结果；
 * - S004：一段话三个航标，其中 NH-0199 不在台账；第二个对象错字段名；
 * - S005：一个字段塞两个编号（需拆分）+ 同航标同缺陷重复（需去重）+ 英文键/英文等级；
 * - S006：首轮只吐出编号就断连；重试极度啰嗦、输出超长，触发额度中止。
 */
public final class MockScenarios {

    private MockScenarios() {
    }

    /** 一段脚本化输出：fragments 是逐片吐出的文本；abrupt=true 时发完片段直接关 socket（无 chunk 结束帧）。 */
    public record Script(List<String> fragments, long delayMs, boolean abrupt) {
        public String fullText() {
            return String.join("", fragments);
        }

        /** 把完整文本按固定字符数切成流式片段（用于正常长输出）。 */
        public static Script streamed(String full, long delayMs, int chunkSize) {
            List<String> parts = new ArrayList<>();
            for (int i = 0; i < full.length(); i += chunkSize) {
                parts.add(full.substring(i, Math.min(full.length(), i + chunkSize)));
            }
            return new Script(List.copyOf(parts), delayMs, false);
        }

        /** 逐片指定内容的正常脚本。 */
        public static Script of(List<String> fragments, long delayMs) {
            return new Script(List.copyOf(fragments), delayMs, false);
        }

        /** 发完这些片段后模拟“半截断开”（TCP 直接关闭，chunked 没有终止帧）。 */
        public static Script cut(List<String> fragments, long delayMs) {
            return new Script(List.copyOf(fragments), delayMs, true);
        }
    }

    /** 一个段落的两轮脚本。 */
    public record Scenario(Script first, Script retry) {
    }

    public static Map<String, Scenario> all() {
        return Map.of(
                "S001", s001(),
                "S002", s002(),
                "S003", s003(),
                "S004", s004(),
                "S005", s005(),
                "S006", s006());
    }

    /** 未知段落（如 process 命令处理任意文件）的兜底脚本：脏字段但完整。 */
    public static Scenario fallback() {
        Script first = Script.streamed("""
                好的，分析完成，抽取结果如下：
                [{"编号":"NH-0101","缺陷类型":"灯器不亮","等级":"严重","处理办法":"更换灯器并检查供电线路"}]
                以上。
                """, 20, 24);
        return new Scenario(first, first);
    }

    // ------------------------------------------------------------------ S001

    private static Scenario s001() {
        Script first = Script.of(List.of(
                "[\n  {\n    \"航标编号\": \"",
                "NH-0101\"",
                ",\n    \"缺陷类别\": \"灯器故障\"",
                ",\n    \"严重程度\": \"严重\"",
                ",\n    \"建议处置\": \"尽快更换灯器并检查太阳能板与供电线路，今日天黑前完成\"",
                "\n  }\n]\n"), 28);
        return new Scenario(first, first);
    }

    // ------------------------------------------------------------------ S002

    private static Scenario s002() {
        Script first = Script.of(List.of(
                "好的，我先把这段口述整理一下，再抽取结构化字段：\n\n",
                "[{\"编号\":\"NH0102\",\"缺陷类型\":\"",
                "标体漆面脱落伴裂纹\",\"等级\":\"较重\"",
                ",\"处理办法\":\"安排养护船现场补漆，并检查标体裂纹与锈蚀情况，必要时更换标体\"}]",
                "\n\n以上是本次抽取结果，仅供参考。\n"), 30);
        return new Scenario(first, first);
    }

    // ------------------------------------------------------------------ S003

    private static Scenario s003() {
        Script first = Script.cut(List.of(
                "正在分析这段记录，请稍候……\n",
                "[{\"航标编号\":\"NH-0103\",\"缺陷类别\":\"标位移位\",",
                "\"严重程度\":\"较重\",\"建议处置\":\"复测标位"), 35);

        Script retry = Script.of(List.of(
                "[\n  {\n    \"航标编号\": \"NH-0103\",\n",
                "    \"缺陷类别\": \"标位移位\",\n",
                "    \"严重程度\": \"较重\",\n",
                "    \"建议处置\": \"复测标位，重新抛锚固定至原标位\"\n  },\n",
                "  {\n    \"航标编号\": \"NH-0103\",\n",
                "    \"缺陷类别\": \"锚链系泊故障\",\n",
                "    \"严重程度\": \"一般\",\n",
                "    \"建议处置\": \"检查锚链磨损与松动情况，必要时更换锚链并重新收紧\"\n  }\n]\n"), 22);
        return new Scenario(first, retry);
    }

    // ------------------------------------------------------------------ S004

    private static Scenario s004() {
        Script first = Script.of(List.of(
                "[\n",
                "  {\"航标编号\":\"NH-0105\",\"缺陷类别\":\"杂物缠绕\",\"严重程度\":\"一般\",\"建议处置\":\"现场清除标体缠绕的渔网和杂物\"},\n",
                "  {\"标号\":\"NH-0106\",\"缺陷类型\":\"灯器故障\",\"等级\":\"较重\",\"处理建议\":\"更换闪光灯泡并校正灯质，检查灯器电路\"},\n",
                "  {\"航标编号\":\"NH-0199\",\"缺陷类别\":\"浮体渗漏\",\"严重程度\":\"严重\",\"建议处置\":\"立即拖回养护基地检查渗漏点并抽水堵漏\"}\n",
                "]\n"), 26);
        return new Scenario(first, first);
    }

    // ------------------------------------------------------------------ S005

    private static Scenario s005() {
        Script first = Script.of(List.of(
                "[{\"buoy_id\":\"NH0108、NH-0109\",\"category\":\"供电故障\",\"severity\":\"medium\",\"action\":\"清理太阳能板遮挡物，检查并修复充电线路\"},\n",
                " {\"航标编号\":\"NH-0108\",\"缺陷类别\":\"太阳能供电故障\",\"严重程度\":\"中等\",\"建议处置\":\"清理8号标太阳能板遮挡物并检查充电线路\"}]\n"), 30);
        return new Scenario(first, first);
    }

    // ------------------------------------------------------------------ S006

    private static Scenario s006() {
        Script first = Script.cut(List.of(
                "收到，这段记录情况紧急，我先抽取……\n",
                "[{\"航标编号\":\"NH-0110\","), 40);

        // 重试时模型“话痨”：大量解释性文字，输出体积远超每段重试额度，
        // 服务端额度守卫会在流式过程中中止读取并转人工。
        String verbose = """
                好的好的，上一轮的结果我收到了，现在让我非常仔细、非常完整地重新分析一遍这段关于 NH-0110 号航标的巡检口述。
                首先梳理背景信息：这段口述来自内河航道处的航标巡检员，描述的是清溪河下段、里程 K19+900 附近的清溪河 10 号侧面标，也就是台账里的 NH-0110。巡检员说这个标在前天夜里疑似被一艘过往船舶碰撞，碰撞之后标体歪得厉害，顶部的雷达反射器好像也掉了，目前随时可能继续移位，现场情况很危险，必须马上处理。
                接下来我按照规定的四个字段逐项抽取，并且说明我的判断依据。第一个字段是航标编号，口述中明确提到的编号是 NH-0110，对应的是清溪河 10 号灯标，这个编号必须到本地台账里核验，不能凭口述直接入库。第二个字段是缺陷类别，碰撞造成标体明显倾斜，这属于标体破损；雷达反射器脱落属于标体附属设施损坏；同时标体歪斜意味着标位可能已经变化，还伴随标位移位的风险，所以严格来说可能需要拆成两条缺陷记录，一条是标体破损，一条是标位移位。
                第三个字段是严重程度。原文里出现了“很危险”“必须马上安排”“随时可能继续移位”等表述，按照严重程度分级，带有立即危及通航安全的情形应当判定为“严重”。第四个字段是建议处置，应当包括：第一时间安排现场核查并在航标上下游设置临时警示标志；评估标体结构稳定性和移位范围；组织养护船舶抢修标体、恢复雷达反射器；必要时先临时撤除或更换航标，避免误导船舶。
                我再补充一些分析过程中的注意事项。第一，口述记录是语音转写的，可能存在同音字和断句误差，比如“歪得厉害”就是指标体倾斜角度明显偏大，“雷达反射器好像也掉了”说明反射器大概率缺失，这些细节虽然不一定都进入结构化字段，但应当在处置建议里体现。第二，巡检员提到“前天夜里”，说明缺陷存在已有一两天，期间可能已有船舶受影响，处置优先级应当提高。第三，K19+900 这个里程信息可以和台账里程交叉核对，用来确认是不是同一个标。
                嗯，为了确保不漏，我再把整段话从头读一遍：“NH-0110 这个10号标，前天夜里可能被过往船撞了一下，现在标体歪得厉害，顶上的雷达反射器好像也掉了，随时可能继续移位，位置在K19+900附近，这个很危险，必须马上安排现场核查和抢修。”好，信息已经完整，我现在准备输出最终的 JSON 数组，结构大致是 [{""航标编号"":""NH-0110"",""缺陷类别"":""标体破损"",
                ""严重程度"":""严重"",""建议处置"":""立即现场核查、设置临时警示、抢修标体并恢复雷达反射器""}]，不过在正式输出之前，我还想再确认一下分级口径……
                """;
        Script retry = Script.streamed(verbose, 8, 36);
        return new Scenario(first, retry);
    }
}
