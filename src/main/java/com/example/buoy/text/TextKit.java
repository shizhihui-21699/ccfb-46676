package com.example.buoy.text;

/**
 * 文本工具：模型花费估算、航标编号规范化、终端表格宽度对齐。
 */
public final class TextKit {

    private TextKit() {
    }

    /**
     * 估算模型计费单位（演示用，透明可解释）：
     * 中日韩等宽字符每个计 1 单位；其余非空白字符每 4 个计 1 单位（向上取整按累计串计算）。
     * 真实接入时可替换为模型服务商的 tokenizer / usage 字段。
     */
    public static int estimateUnits(CharSequence s) {
        if (s == null) {
            return 0;
        }
        int cjk = 0;
        int other = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = Character.codePointAt(s, i);
            if (isWideCodePoint(cp)) {
                cjk++;
            } else if (!Character.isWhitespace(cp)) {
                other++;
            }
            i += Character.charCount(cp);
        }
        return cjk + (other + 3) / 4;
    }

    public static boolean isWideCodePoint(int cp) {
        return (cp >= 0x4E00 && cp <= 0x9FFF)        // CJK 统一表意文字
                || (cp >= 0x3400 && cp <= 0x4DBF)   // 扩展 A
                || (cp >= 0xF900 && cp <= 0xFAFF)   // 兼容表意文字
                || (cp >= 0x3000 && cp <= 0x303F)   // CJK 标点
                || (cp >= 0xFF00 && cp <= 0xFFEF);  // 全角 ASCII / 符号
    }

    /**
     * 航标编号紧凑键：全角转半角、大写、删除空格与 - _ — – 等分隔符。
     * 例如 "nh－0102 " -> "NH0102"。台账与抽取结果都用它做精确核验，不做模糊猜测。
     */
    public static String compactId(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); ) {
            int cp = Character.codePointAt(raw, i);
            i += Character.charCount(cp);
            int c = cp;
            if (c >= 0xFF01 && c <= 0xFF5E) {
                c -= 0xFEE0; // 全角 ASCII -> 半角
            }
            if (c == '—' || c == '–') {
                c = '-';
            }
            if (c == '-' || c == '_' || c == ' ' || c == '\t' || c == '　') {
                continue; // 分隔符不参与键
            }
            sb.appendCodePoint(Character.toUpperCase(c));
        }
        return sb.toString();
    }

    /** 紧凑键转回展示形式：NH0101 -> NH-0101；不符合“字母+数字”结构时原样返回。 */
    public static String displayId(String compact) {
        if (compact == null || compact.isEmpty()) {
            return "";
        }
        int split = 0;
        while (split < compact.length() && Character.isLetter(compact.charAt(split))) {
            split++;
        }
        if (split > 0 && split < compact.length()) {
            return compact.substring(0, split) + "-" + compact.substring(split);
        }
        return compact;
    }

    /** 终端显示宽度：CJK/全角字符按 2 列，其余按 1 列。 */
    public static int displayWidth(String s) {
        if (s == null) {
            return 0;
        }
        int w = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = Character.codePointAt(s, i);
            w += isWideCodePoint(cp) ? 2 : 1;
            i += Character.charCount(cp);
        }
        return w;
    }

    public static String padRight(String s, int width) {
        int gap = width - displayWidth(s);
        if (gap <= 0) {
            return s;
        }
        return s + " ".repeat(gap);
    }

    /** 按显示宽度截断，超长加省略号。 */
    public static String truncateWidth(String s, int maxWidth) {
        if (s == null) {
            return "";
        }
        if (displayWidth(s) <= maxWidth) {
            return s;
        }
        StringBuilder sb = new StringBuilder();
        int w = 0;
        int limit = maxWidth - 1; // 预留省略号
        for (int i = 0; i < s.length(); ) {
            int cp = Character.codePointAt(s, i);
            int cw = isWideCodePoint(cp) ? 2 : 1;
            if (w + cw > limit) {
                break;
            }
            sb.appendCodePoint(cp);
            w += cw;
            i += Character.charCount(cp);
        }
        return sb + "…";
    }
}
