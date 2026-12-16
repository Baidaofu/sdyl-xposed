package com.sdyl.xposed;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 同时间段 + 同巡检人 跨任务时间冲突检测（纯 Java，支持 JVM 单测）。
 */
public final class ConflictRules {
    private ConflictRules() {}

    public static final class Interval {
        public final String tableNo;
        public final String taskName;
        public final long startMs;
        public final long endMs;

        public Interval(String tableNo, String taskName, long startMs, long endMs) {
            this.tableNo = tableNo == null ? "" : tableNo;
            this.taskName = taskName == null ? "" : taskName;
            this.startMs = startMs;
            this.endMs = endMs;
        }

        public String shortName() {
            String n = taskName.trim();
            if (n.isEmpty()) return tableNo;
            return n.length() > 14 ? n.substring(0, 14) + "…" : n;
        }
    }

    /** 判断两个计划时间段是否存在交集（用于限定「同时间段」对比范围）。 */
    public static boolean planSlotsOverlap(long startA, long endA, long startB, long endB) {
        if (startA <= 0L || endA <= startA || startB <= 0L || endB <= startB) return false;
        return startA < endB && endA > startB;
    }

    /** 找出与候选执行区间 [candStart, candEnd] 存在时间重叠的同人其他任务。 */
    public static List<Interval> findOverlaps(long candStart, long candEnd, List<Interval> peers) {
        if (candStart <= 0L || candEnd <= candStart || peers == null || peers.isEmpty()) {
            return Collections.emptyList();
        }
        List<Interval> hits = new ArrayList<>();
        for (Interval p : peers) {
            if (p == null || p.startMs <= 0L || p.endMs <= p.startMs) continue;
            // 严格开区间重叠判定（恰好首尾相接 endA == startB 不算冲突）
            if (candStart < p.endMs && candEnd > p.startMs) {
                hits.add(p);
            }
        }
        Collections.sort(hits, new Comparator<Interval>() {
            @Override
            public int compare(Interval a, Interval b) {
                return Long.compare(a.startMs, b.startMs);
            }
        });
        return hits;
    }

    /** 获取同时段同人已有任务中最晚的结束时间（用于一键设为随机起始下限）。 */
    public static long latestPeerEnd(List<Interval> peers) {
        if (peers == null || peers.isEmpty()) return 0L;
        long max = 0L;
        for (Interval p : peers) {
            if (p != null && p.endMs > max) max = p.endMs;
        }
        return max;
    }

    /**
     * 计算智能排布预览的实际执行冲突窗口：
     * - 若服务器开始时间已固定（fixedStartMs > 0），仅对比巡检点到结束的作业区间 [firstPoint, end]，
     *   避免因 B 任务早于 A 任务点过「开始」而产生误报；
     * - 否则对比完整区间 [start, end]。
     */
    public static long effectiveWorkStart(TimeRules.GeneratedSchedule sched, boolean hasFixedServerStart) {
        if (sched == null) return 0L;
        if (hasFixedServerStart && sched.points != null && !sched.points.isEmpty()) {
            return sched.points.get(0);
        }
        return sched.start;
    }
}
