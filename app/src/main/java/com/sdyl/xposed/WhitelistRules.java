package com.sdyl.xposed;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 工号白名单解析与匹配（纯 Java，便于 JUnit 单测）。
 *
 * 规则：
 * 1) 严格白名单（默认拒绝）：未配置任何工号时，所有用户均不命中；
 * 2) 支持单个或多个工号，分隔符兼容英文/中文逗号、分号、顿号、空格、换行；
 * 3) 工号匹配忽略前后空白与大小写；优先比对 AccountInfo.staffCode，缺失时回退 userName。
 */
public final class WhitelistRules {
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

    public static boolean isAllowed(Set<String> whitelist, String staffCode, String fallbackUserName) {
        if (whitelist == null || whitelist.isEmpty()) return false;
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
