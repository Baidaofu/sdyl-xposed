package com.sdyl.xposed;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 纯 Java 任务操作日志（XJTaskDTO.log）解析与更新规则，不依赖 Android/Xposed，便于 JVM 单元测试。
 *
 * 原版格式示例：
 *   "2026-12-15 08:01:02 仲子良 领取任务；2026-12-15 08:05:10 张三 开始任务；2026-12-15 08:32:18 李四 结束任务"
 */
public final class TaskLogRules {
    private static final Pattern LOG_ENTRY_PATTERN = Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2})\\s+(\\S+)\\s+(.+)$");

    private TaskLogRules() {}

    public static final class LogInfo {
        public final String claimTime;
        public final String claimerName;
        public final String startTime;
        public final String starterName;
        public final String endTime;
        public final String finisherName;

        public LogInfo(String claimTime, String claimerName,
                       String startTime, String starterName,
                       String endTime, String finisherName) {
            this.claimTime = safe(claimTime);
            this.claimerName = safe(claimerName);
            this.startTime = safe(startTime);
            this.starterName = safe(starterName);
            this.endTime = safe(endTime);
            this.finisherName = safe(finisherName);
        }
    }

    public static LogInfo parseLog(String rawLog) {
        if (rawLog == null || rawLog.trim().isEmpty()) {
            return new LogInfo("", "", "", "", "", "");
        }
        String claimTime = "", claimer = "";
        String startTime = "", starter = "";
        String endTime = "", finisher = "";

        String[] parts = rawLog.split("[；;\\n]+");
        for (String p : parts) {
            String line = p.trim();
            if (line.isEmpty()) continue;
            Matcher m = LOG_ENTRY_PATTERN.matcher(line);
            if (!m.matches()) continue;
            String ts = m.group(1).trim();
            String who = m.group(2).trim();
            String action = m.group(3).trim();
            if (action.contains("领取")) {
                claimTime = ts;
                claimer = who;
            } else if (action.contains("开始")) {
                startTime = ts;
                starter = who;
            } else if (action.contains("结束") || action.contains("完成")) {
                endTime = ts;
                finisher = who;
            }
        }
        return new LogInfo(claimTime, claimer, startTime, starter, endTime, finisher);
    }

    /**
     * 在原版 "；" 分隔的任务 log 中更新或追加一条记录（如「开始任务」「结束任务」）：
     * 若已有同类动作的记录则就地替换为最新时间与人员，避免重复修改产生多条冗余日志。
     */
    public static String upsertLogEntry(
            String existingLog,
            long timeMs,
            String staffName,
            String actionKeyword,
            String actionLabel
    ) {
        String who = safe(staffName);
        if (who.isEmpty()) who = "巡检员";
        String entry = TimeRules.formatFull(timeMs) + " " + who + " " + actionLabel;
        if (existingLog == null || existingLog.trim().isEmpty()) {
            return entry;
        }
        String[] parts = existingLog.split("[；;]+");
        List<String> kept = new ArrayList<>();
        boolean replaced = false;
        for (String p : parts) {
            String line = p.trim();
            if (line.isEmpty()) continue;
            if (actionKeyword != null && !actionKeyword.isEmpty() && line.contains(actionKeyword)) {
                if (!replaced) {
                    kept.add(entry);
                    replaced = true;
                }
            } else {
                kept.add(line);
            }
        }
        if (!replaced) {
            kept.add(entry);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < kept.size(); i++) {
            if (i > 0) sb.append("；");
            sb.append(kept.get(i));
        }
        return sb.toString();
    }

    private static String safe(String s) {
        if (s == null) return "";
        String t = s.trim();
        return "null".equalsIgnoreCase(t) ? "" : t;
    }
}
