package com.example.buoy.parse;

import com.example.buoy.json.Json;

import java.util.Map;
import java.util.function.Consumer;

/**
 * 增量解析会话：喂入模型流式片段，每出现一个括号配平的完整 JSON 对象就立即回调
 * （真正的“边收边解析”）；流结束后 {@link #finish()} 返回缓冲区尾部，
 * 其中可能是被半截切断、永远等不到右花括号的残对象，交由正则抢救。
 *
 * 只做语法切分，不做业务修复——修复在 {@code Repairer} 中完成。
 */
public final class StreamParseSession {

    /** 一个切分出来的完整对象；json 为 null 表示括号配平但 JSON 解析失败。 */
    public record ParsedObject(int index, Map<String, Object> json, String span) {
    }

    /** 流末残余：tail 为原始残片文本，salvage 为正则抢救出的键值对。 */
    public record Tail(String tail, Map<String, String> salvage) {
    }

    private final StringBuilder buffer = new StringBuilder();
    private final Consumer<ParsedObject> onObject;
    private int objectIndex;

    public StreamParseSession(Consumer<ParsedObject> onObject) {
        this.onObject = onObject;
    }

    public void feed(String chunk) {
        if (chunk == null || chunk.isEmpty()) {
            return;
        }
        buffer.append(chunk);
        while (true) {
            int start = buffer.indexOf("{");
            if (start < 0) {
                return; // 还没有对象起始
            }
            int end = findMatchingBrace(buffer, start);
            if (end < 0) {
                return; // 对象尚未闭合，等后续片段
            }
            String span = buffer.substring(start, end + 1);
            buffer.delete(0, end + 1);
            objectIndex++;
            Map<String, Object> data = null;
            try {
                data = Json.parseObject(span);
            } catch (RuntimeException ignored) {
                // 完整括号但内容不合法（如模型夹带的伪 JSON），交给上层用残片方式再抢救
            }
            onObject.accept(new ParsedObject(objectIndex, data, span));
        }
    }

    public Tail finish() {
        String tail = buffer.toString();
        return new Tail(tail, Json.salvagePairs(tail));
    }

    /** 从 start 处的 '{' 起，按字符串/转义感知的括号深度找匹配 '}' 的位置；未闭合返回 -1。 */
    static int findMatchingBrace(CharSequence s, int start) {
        boolean inString = false;
        boolean escaped = false;
        int depth = 0;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
            } else if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }
}
