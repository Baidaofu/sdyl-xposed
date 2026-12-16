package com.sdyl.xposed;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 按巡检路线名称持久化自定义巡检点顺序（纯 Java，可直接跑 JVM 单测）。
 *
 * 设计要点：
 * - 不同时间段、不同日期的同路线任务，其巡检点实例 ID 会变，但巡检点名称（name）稳定不变；
 * - 使用「巡检点名称 + 同名序号（出现多次时加 #2、#3）」作为稳定键，跨时段、跨天精准还原顺序；
 * - 若未来路线新增/删减巡检点：已保存顺序的巡检点按自定义顺序排前，新增点自动顺延追加到末尾。
 */
public final class RouteOrderRules {
    private RouteOrderRules() {}

    public interface NameExtractor<T> {
        String extractName(T item);
    }

    public static String normalizeRouteKey(String routeName) {
        if (routeName == null) return "";
        String t = routeName.trim().replaceAll("\\s+", " ");
        return "null".equalsIgnoreCase(t) ? "" : t;
    }

    /** 为列表中的每个巡检点生成稳定键（同名时自动附加 #2, #3 区分）。 */
    public static <T> List<String> buildAreaKeys(List<T> items, NameExtractor<T> extractor) {
        if (items == null || items.isEmpty()) return Collections.emptyList();
        List<String> keys = new ArrayList<>(items.size());
        Map<String, Integer> counts = new HashMap<>();
        for (int i = 0; i < items.size(); i++) {
            String raw = extractor == null ? "" : extractor.extractName(items.get(i));
            String base = raw == null ? "" : raw.trim();
            if (base.isEmpty()) base = "点" + (i + 1);
            Integer prev = counts.get(base);
            int seq = (prev == null ? 0 : prev) + 1;
            counts.put(base, seq);
            keys.add(seq == 1 ? base : (base + "#" + seq));
        }
        return keys;
    }

    /** 按已保存的顺序键重排巡检点列表，未匹配到的新巡检点按原顺序追加在后。 */
    public static <T> List<T> applySavedOrder(
            List<T> original,
            List<String> savedOrderKeys,
            NameExtractor<T> extractor
    ) {
        if (original == null || original.isEmpty()) return new ArrayList<>();
        if (savedOrderKeys == null || savedOrderKeys.isEmpty()) return new ArrayList<>(original);

        List<String> currentKeys = buildAreaKeys(original, extractor);
        Map<String, T> byKey = new LinkedHashMap<>();
        for (int i = 0; i < original.size(); i++) {
            byKey.put(currentKeys.get(i), original.get(i));
        }

        List<T> ordered = new ArrayList<>(original.size());
        for (String savedKey : savedOrderKeys) {
            if (savedKey == null) continue;
            T item = byKey.remove(savedKey);
            if (item != null) {
                ordered.add(item);
            }
        }
        // 追加未在保存顺序中的新巡检点
        ordered.addAll(byKey.values());
        return ordered;
    }

    /** 判断重排后的顺序是否确实不同于默认顺序。 */
    public static <T> boolean isDifferentOrder(List<T> original, List<T> ordered) {
        if (original == null || ordered == null || original.size() != ordered.size()) return false;
        for (int i = 0; i < original.size(); i++) {
            if (original.get(i) != ordered.get(i)) return true;
        }
        return false;
    }

    /** 简单安全序列化（JSON 字符串数组转义，不依赖 org.json 以便纯 JVM 单测稳定运行）。 */
    public static String serializeKeys(List<String> keys) {
        if (keys == null || keys.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < keys.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append('"').append(escapeJson(keys.get(i))).append('"');
        }
        sb.append("]");
        return sb.toString();
    }

    public static List<String> parseKeys(String raw) {
        if (raw == null) return Collections.emptyList();
        String s = raw.trim();
        if (s.length() < 2 || s.charAt(0) != '[' || s.charAt(s.length() - 1) != ']') {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<>();
        int i = 1;
        int end = s.length() - 1;
        while (i < end) {
            while (i < end && (s.charAt(i) == ',' || Character.isWhitespace(s.charAt(i)))) i++;
            if (i >= end) break;
            if (s.charAt(i) != '"') break;
            i++;
            StringBuilder cur = new StringBuilder();
            while (i < end) {
                char c = s.charAt(i++);
                if (c == '\\' && i < end) {
                    char next = s.charAt(i++);
                    if (next == '"' || next == '\\' || next == '/') cur.append(next);
                    else if (next == 'n') cur.append('\n');
                    else if (next == 'r') cur.append('\r');
                    else if (next == 't') cur.append('\t');
                    else cur.append(next);
                } else if (c == '"') {
                    break;
                } else {
                    cur.append(c);
                }
            }
            String val = cur.toString();
            if (!val.isEmpty()) out.add(val);
        }
        return out;
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 4);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') sb.append("\\\\");
            else if (c == '"') sb.append("\\\"");
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else if (c == '\t') sb.append("\\t");
            else sb.append(c);
        }
        return sb.toString();
    }
}
