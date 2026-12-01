package com.example.buoy.ledger;

import com.example.buoy.text.TextKit;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 本地航标台账（CSV）。核验规则：编号经 {@link TextKit#compactId} 规范化后精确匹配，
 * 查不到就是查不到，绝不做模糊匹配后硬塞。
 */
public final class BuoyLedger {

    /** 台账中的一条航标。 */
    public record Entry(String id, String compactKey, String name, String section, String mileage, String type) {
        /** 用于在口述原文中定位该航标的宽松正则：字母前缀 + 可选分隔符 + 数字（基于紧凑键构造，
         *  因此 NH-0102 / NH0102 / NH 0102 / nh—0102 都能命中）。 */
        public Pattern mentionPattern() {
            Matcher m = Pattern.compile("([A-Za-z]+)(\\d+)").matcher(compactKey);
            if (m.find()) {
                return Pattern.compile("(?i)" + Pattern.quote(m.group(1))
                        + "[\\s\\-–—_]*" + Pattern.quote(m.group(2)));
            }
            return Pattern.compile(Pattern.quote(id));
        }
    }

    private final Map<String, Entry> byCompactKey = new LinkedHashMap<>();
    private final List<Entry> entries = new ArrayList<>();

    public static BuoyLedger loadClasspath(String resource) throws IOException {
        BuoyLedger ledger = new BuoyLedger();
        try (InputStream in = BuoyLedger.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IOException("找不到台账资源: " + resource);
            }
            try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String header = br.readLine(); // 表头
                if (header == null) {
                    throw new IOException("台账为空: " + resource);
                }
                String line;
                int lineNo = 1;
                while ((line = br.readLine()) != null) {
                    lineNo++;
                    if (line.isBlank()) {
                        continue;
                    }
                    String[] f = line.split(",", -1);
                    if (f.length < 5) {
                        throw new IOException("台账第 " + lineNo + " 行列数不足: " + line);
                    }
                    String id = f[0].trim();
                    Entry e = new Entry(id, TextKit.compactId(id), f[1].trim(), f[2].trim(),
                            f[3].trim(), f[4].trim());
                    ledger.entries.add(e);
                    ledger.byCompactKey.put(e.compactKey(), e);
                }
            }
        }
        return ledger;
    }

    public List<Entry> entries() {
        return entries;
    }

    public int size() {
        return entries.size();
    }

    /** 按原始编号查询（内部做规范化）。 */
    public Optional<Entry> find(String rawId) {
        return findByCompactKey(TextKit.compactId(rawId));
    }

    public Optional<Entry> findByCompactKey(String compactKey) {
        return Optional.ofNullable(byCompactKey.get(compactKey));
    }

    /** 扫描口述原文，返回其中出现过的在册航标（按台账顺序，去重）。 */
    public List<Entry> mentionsIn(String text) {
        List<Entry> hit = new ArrayList<>();
        if (text == null) {
            return hit;
        }
        for (Entry e : entries) {
            if (e.mentionPattern().matcher(text).find()) {
                hit.add(e);
            }
        }
        return hit;
    }
}
