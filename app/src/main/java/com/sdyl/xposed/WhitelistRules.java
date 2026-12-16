package com.sdyl.xposed;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 工号白名单解析、追加、移除与匹配（纯 Java，便于 JUnit 单测）。
 *
 * 规则：
 * 1) 严格白名单（默认拒绝）：未配置任何工号时，所有用户均不命中；
 * 2) 全白名单通配符：白名单中包含 8 个星号（********）时，此客户端全部账号均命中；
 * 3) 支持追加添加多个工号（去重、保序），分隔符兼容英文/中文逗号、分号、顿号、空格、换行；
 * 4) 工号匹配忽略前后空白与大小写；优先比对 AccountInfo.staffCode，缺失时回退 userName。
 */
public final class WhitelistRules {
    public static final String WILDCARD_ALL = "********";

    private WhitelistRules() {}

    public static Set<String> parse(String raw) {
        if (raw == null) return Collections.emptySet();
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return Collections.emptySet();
        String[] parts = trimmed.split("[,，;；、\\s]+");
        Set<String> out = new LinkedHashSet<>();
        for (String part : parts) {
            String code = normalize(part);
            if (!code.isEmpty()) {
                out.add(code);
            }
        }
        return out.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(out);
    }

    /** 将新输入的工号（可单个或多个）追加合并到已有白名单，保留顺序并去重。 */
    public static Set<String> merge(Collection<String> existing, String rawInput) {
        Set<String> merged = new LinkedHashSet<>();
        if (existing != null) {
            for (String s : existing) {
                String c = normalize(s);
                if (!c.isEmpty()) merged.add(c);
            }
        }
        merged.addAll(parse(rawInput));
        return merged.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(merged);
    }

    /** 从已有白名单中移除单个工号。 */
    public static Set<String> remove(Collection<String> existing, String targetCode) {
        if (existing == null || existing.isEmpty()) return Collections.emptySet();
        String target = normalize(targetCode);
        Set<String> out = new LinkedHashSet<>();
        for (String s : existing) {
            String c = normalize(s);
            if (!c.isEmpty() && !c.equals(target)) {
                out.add(c);
            }
        }
        return out.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(out);
    }

    /** 序列化为逗号分隔字符串用于持久化。 */
    public static String serialize(Collection<String> codes) {
        if (codes == null || codes.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String s : codes) {
            String c = normalize(s);
            if (c.isEmpty()) continue;
            if (sb.length() > 0) sb.append(",");
            sb.append(c);
        }
        return sb.toString();
    }

    public static List<String> toList(Collection<String> codes) {
        if (codes == null || codes.isEmpty()) return Collections.emptyList();
        return Collections.unmodifiableList(new ArrayList<>(codes));
    }

    public static boolean isWildcardAll(Collection<String> whitelist) {
        if (whitelist == null || whitelist.isEmpty()) return false;
        return whitelist.contains(WILDCARD_ALL);
    }

    public static boolean isAllowed(Set<String> whitelist, String staffCode, String fallbackUserName) {
        if (whitelist == null || whitelist.isEmpty()) return false;
        if (isWildcardAll(whitelist)) return true;
        String primary = normalize(staffCode);
        if (!primary.isEmpty()) {
            return whitelist.contains(primary);
        }
        String fallback = normalize(fallbackUserName);
        return !fallback.isEmpty() && whitelist.contains(fallback);
    }

    public static boolean isAllowed(String rawWhitelist, String staffCode, String fallbackUserName) {
        return isAllowed(parse(rawWhitelist), staffCode, fallbackUserName);
    }

    public static String normalize(String code) {
        if (code == null) return "";
        String t = code.trim();
        if (t.isEmpty() || "null".equalsIgnoreCase(t)) return "";
        return t.toUpperCase(Locale.ROOT);
    }
}
