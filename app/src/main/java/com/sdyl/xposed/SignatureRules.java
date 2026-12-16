package com.sdyl.xposed;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * 纯 Java 签名校验与文件命名规则（无 Android/Xposed 依赖，支持 JVM 单测）。
 *
 * 严格按 (hostIp, staffId) 隔离，确保绝不会把 A 账户的签名误认成 B 账户。
 */
public final class SignatureRules {
    private SignatureRules() {}

    public static String cacheKey(String hostIp, String staffId) {
        String h = sanitizeToken(hostIp);
        String s = sanitizeToken(staffId);
        if (s.isEmpty()) return "";
        return "sig|" + h + "|" + s;
    }

    public static String accountSignatureFileName(String staffId, String signPicUrl) {
        String s = sanitizeToken(staffId);
        String hash = shortHash(signPicUrl);
        return "xjTaskPic_autosign_" + (s.isEmpty() ? "unknown" : s) + "_" + hash + ".png";
    }

    public static String taskSignatureFileName(String tableNo, String staffId) {
        String t = sanitizeToken(tableNo);
        String s = sanitizeToken(staffId);
        return "xjTaskPic_auto_" + (t.isEmpty() ? "task" : t) + "_" + (s.isEmpty() ? "staff" : s) + ".png";
    }

    /** 去掉可选的 data:image/...;base64, 前缀并清理空白。 */
    public static String stripDataUriPrefix(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty() || "null".equalsIgnoreCase(s)) return "";
        int comma = s.indexOf(',');
        if (comma >= 0 && s.substring(0, comma).toLowerCase(Locale.ROOT).contains("base64")) {
            s = s.substring(comma + 1);
        }
        return s.replaceAll("\\s+", "");
    }

    /**
     * 严格判定是否允许开启/执行「自动置为已检并附带签名」：
     * 必须已核验、核验对应的 staffId 与当前选中人完全一致，且签名文件有效存在。
     */
    public static boolean isAutoCompleteAllowed(
            boolean verified,
            String verifiedStaffId,
            String selectedStaffId,
            String localPath,
            boolean fileValid
    ) {
        if (!verified || !fileValid) return false;
        String vs = sanitizeToken(verifiedStaffId);
        String ss = sanitizeToken(selectedStaffId);
        if (vs.isEmpty() || !vs.equals(ss)) return false;
        return localPath != null && !localPath.trim().isEmpty();
    }

    public static String sanitizeToken(String s) {
        if (s == null) return "";
        String t = s.trim();
        if (t.isEmpty() || "null".equalsIgnoreCase(t)) return "";
        return t.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    public static String shortHash(String input) {
        if (input == null || input.isEmpty()) return "00000000";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(12);
            for (int i = 0; i < 6 && i < digest.length; i++) {
                sb.append(String.format(Locale.ROOT, "%02x", digest[i] & 0xFF));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return Integer.toHexString(input.hashCode());
        }
    }
}
