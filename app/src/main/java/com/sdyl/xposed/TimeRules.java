package com.sdyl.xposed;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * 巡检时间规则与随机排布（完整对齐参考项目 sdyl-patrol 的 TimeRules.kt 与 ScheduleRules.kt）。
 *
 * 业务规则：
 *   计划开始 < 实际开始 < 最早巡检点 < 最晚巡检点 < 实际结束 ≤ 计划结束
 *   任意两个巡检点签到间隔 ≥ 2 分钟（120 秒）
 *
 * 原则：校验结果只做清晰提醒、绝不死锁阻塞本地编辑保存。
 */
public final class TimeRules {
    public static final long MIN_GAP_MILLIS = 2L * 60_000L;
    private static final long GENERATE_EDGE = 60_000L;
    private static final long MIN_BOUNDARY_INSET = 60_000L;
    private static final int SPAN_PERCENT_MIN = 40;
    private static final int SPAN_PERCENT_MAX = 85;
    private static final int ATTEMPTS = 200;

    private TimeRules() {}

    public static final class NamedPoint {
        public final long time;
        public final String name;

        public NamedPoint(long time, String name) {
            this.time = time;
            this.name = name == null ? "巡检点" : name;
        }
    }

    public static final class GeneratedSchedule {
        public final long start;
        public final List<Long> points;
        public final long end;

        public GeneratedSchedule(long start, List<Long> points, long end) {
            this.start = start;
            this.points = points;
            this.end = end;
        }
    }

    public static final class ScheduleResult {
        public final GeneratedSchedule schedule;
        public final String errorMessage;

        private ScheduleResult(GeneratedSchedule schedule, String errorMessage) {
            this.schedule = schedule;
            this.errorMessage = errorMessage == null ? "" : errorMessage;
        }

        public static ScheduleResult ok(GeneratedSchedule schedule) {
            return new ScheduleResult(schedule, "");
        }

        public static ScheduleResult fail(String errorMessage) {
            return new ScheduleResult(null, errorMessage);
        }

        public boolean isOk() {
            return schedule != null;
        }
    }

    public static String formatFull(long millis) {
        if (millis <= 0L) return "--";
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(new Date(millis));
    }

    public static String formatShort(long millis) {
        if (millis <= 0L) return "--";
        return new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA).format(new Date(millis));
    }

    public static String formatClock(long millis) {
        if (millis <= 0L) return "--";
        return new SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(new Date(millis));
    }

    public static int daysInMonth(int year, int month1Based) {
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.YEAR, year);
        cal.set(Calendar.MONTH, Math.max(0, Math.min(11, month1Based - 1)));
        cal.set(Calendar.DAY_OF_MONTH, 1);
        return cal.getActualMaximum(Calendar.DAY_OF_MONTH);
    }

    /**
     * 校验整条时间链；传 0 的项表示本次不参与校验。
     */
    public static List<String> check(
            long planStart,
            long planEnd,
            long start,
            long end,
            List<NamedPoint> points
    ) {
        List<String> issues = new ArrayList<>();

        if (start > 0L) {
            if (planStart > 0L && start <= planStart) {
                issues.add("实际开始时间（" + formatShort(start) + "）应晚于计划开始（" + formatShort(planStart) + "）");
            }
            if (planEnd > 0L && start >= planEnd) {
                issues.add("实际开始时间（" + formatShort(start) + "）应早于计划结束（" + formatShort(planEnd) + "）");
            }
            if (end > 0L && end <= start) {
                issues.add("实际结束时间（" + formatShort(end) + "）应晚于实际开始（" + formatShort(start) + "）");
            }
        }

        if (end > 0L) {
            if (planStart > 0L && end <= planStart) {
                issues.add("实际结束时间（" + formatShort(end) + "）应晚于计划开始（" + formatShort(planStart) + "）");
            }
            if (planEnd > 0L && end > planEnd) {
                issues.add("实际结束时间（" + formatShort(end) + "）不能晚于计划结束（" + formatShort(planEnd) + "）");
            }
        }

        List<NamedPoint> valid = new ArrayList<>();
        if (points != null) {
            for (NamedPoint p : points) {
                if (p != null && p.time > 0L) valid.add(p);
            }
        }
        Collections.sort(valid, new Comparator<NamedPoint>() {
            @Override
            public int compare(NamedPoint a, NamedPoint b) {
                return Long.compare(a.time, b.time);
            }
        });

        if (!valid.isEmpty()) {
            NamedPoint earliest = valid.get(0);
            NamedPoint latest = valid.get(valid.size() - 1);

            if (planStart > 0L && earliest.time <= planStart) {
                issues.add("巡检点「" + earliest.name + "」（" + formatShort(earliest.time)
                        + "）应晚于计划开始（" + formatShort(planStart) + "）");
            }
            if (planEnd > 0L && latest.time >= planEnd) {
                issues.add("巡检点「" + latest.name + "」（" + formatShort(latest.time)
                        + "）应早于计划结束（" + formatShort(planEnd) + "）");
            }
            if (start > 0L && earliest.time <= start) {
                issues.add("巡检点「" + earliest.name + "」（" + formatShort(earliest.time)
                        + "）应晚于实际开始（" + formatShort(start) + "）");
            }
            if (end > 0L && latest.time >= end) {
                issues.add("巡检点「" + latest.name + "」（" + formatShort(latest.time)
                        + "）应早于实际结束（" + formatShort(end) + "）");
            }

            for (int i = 0; i + 1 < valid.size(); i++) {
                NamedPoint a = valid.get(i);
                NamedPoint b = valid.get(i + 1);
                if (b.time - a.time < MIN_GAP_MILLIS) {
                    issues.add("巡检点间隔不足 2 分钟：" + a.name + " " + formatClock(a.time)
                            + " → " + b.name + " " + formatClock(b.time));
                }
            }
        }

        return issues;
    }

    public static final class AreaSnapshot {
        public final String id;
        public final String name;
        public final boolean signed;
        public final long cardTime;
        public final int finishNum;
        public final int totalNum;
        public final int abnormalNum;

        public AreaSnapshot(String id, String name, boolean signed, long cardTime,
                            int finishNum, int totalNum, int abnormalNum) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "巡检点" : name;
            this.signed = signed;
            this.cardTime = cardTime;
            this.finishNum = finishNum;
            this.totalNum = totalNum;
            this.abnormalNum = abnormalNum;
        }
    }

    /**
     * 计算任务窗口中某张巡检点卡片需要标红提示的问题列表（对齐 sdyl-patrol 的 AreaCard warnings）。
     */
    public static List<String> evaluateAreaWarnings(
            AreaSnapshot target,
            List<AreaSnapshot> allAreas,
            long planStart,
            long planEnd,
            long actualStart,
            long actualEnd
    ) {
        List<String> warnings = new ArrayList<>();
        if (target == null) return warnings;

        if (target.signed && target.cardTime > 0L) {
            if (planStart > 0L && target.cardTime <= planStart) {
                warnings.add("签到时间早于计划开始（" + formatClock(planStart) + "）");
            }
            if (planEnd > 0L && target.cardTime >= planEnd) {
                warnings.add("签到时间晚于计划结束（" + formatClock(planEnd) + "）");
            }
            if (actualStart > 0L && target.cardTime <= actualStart) {
                warnings.add("签到时间早于实际开始（" + formatClock(actualStart) + "）");
            }
            if (actualEnd > 0L && target.cardTime >= actualEnd) {
                warnings.add("签到时间晚于实际结束（" + formatClock(actualEnd) + "）");
            }

            // 检查相邻已签到巡检点间隔 < 2 分钟（两端均标红）
            if (allAreas != null && allAreas.size() >= 2) {
                List<AreaSnapshot> signedList = new ArrayList<>();
                for (AreaSnapshot a : allAreas) {
                    if (a != null && a.signed && a.cardTime > 0L) signedList.add(a);
                }
                Collections.sort(signedList, new Comparator<AreaSnapshot>() {
                    @Override
                    public int compare(AreaSnapshot a, AreaSnapshot b) {
                        return Long.compare(a.cardTime, b.cardTime);
                    }
                });
                boolean tooClose = false;
                for (int i = 0; i + 1 < signedList.size(); i++) {
                    AreaSnapshot a = signedList.get(i);
                    AreaSnapshot b = signedList.get(i + 1);
                    if (b.cardTime - a.cardTime < MIN_GAP_MILLIS) {
                        if (target.id.equals(a.id) || target.id.equals(b.id)) {
                            tooClose = true;
                            break;
                        }
                    }
                }
                if (tooClose) {
                    warnings.add("与相邻巡检点间隔不足 2 分钟");
                }
            }
        }

        if (target.abnormalNum > 0) {
            warnings.add("存在 " + target.abnormalNum + " 项异常巡检项");
        }
        if (target.signed && target.totalNum > 0 && target.finishNum < target.totalNum) {
            warnings.add("巡检项未全部完成（" + target.finishNum + "/" + target.totalNum + "）");
        }
        return warnings;
    }

    /**
     * 结束时间默认推荐值：落在计划窗口内，避免默认当下时间直接越界。
     */
    public static long suggestEndTime(long existingEnd, long planStart, long planEnd, long now) {
        if (existingEnd > 0L) return existingEnd;
        if (planEnd > 0L && now >= planEnd) return planEnd - 60_000L;
        if (planStart > 0L && now <= planStart) return planStart + 60_000L;
        return now;
    }

    /**
     * 开始时间默认推荐值：若无已有值则落在计划窗口内合理位置。
     */
    public static long suggestStartTime(long existingStart, long planStart, long planEnd, long now) {
        if (existingStart > 0L) return existingStart;
        if (planStart > 0L && planEnd > planStart) {
            if (now > planStart && now < planEnd) return now;
            long inset = Math.min(5L * 60_000L, (planEnd - planStart) / 6);
            return planStart + Math.max(60_000L, inset);
        }
        return now;
    }

    /**
     * 巡检点签到时间默认推荐值：若无已有值则落在计划窗口内（优先在已有最晚巡检点之后 3~5 分钟）。
     */
    public static long suggestPointTime(
            long existingCardTime,
            long planStart,
            long planEnd,
            long actualStart,
            long latestOtherPoint,
            long now
    ) {
        if (existingCardTime > 0L) return existingCardTime;
        if (latestOtherPoint > 0L) {
            long candidate = latestOtherPoint + 3L * 60_000L;
            if (planEnd <= 0L || candidate < planEnd - 60_000L) return candidate;
        }
        if (actualStart > 0L) {
            long candidate = actualStart + 2L * 60_000L;
            if (planEnd <= 0L || candidate < planEnd - 60_000L) return candidate;
        }
        if (planStart > 0L && planEnd > planStart) {
            if (now > planStart && now < planEnd) return now;
            return planStart + (planEnd - planStart) / 3;
        }
        return now;
    }

    /**
     * 一键生成合理随机时间（不贴计划边界，跨度 40%~85%，巡检点之间 ≥ 2 分钟）。
     */
    public static GeneratedSchedule generateSchedule(long planStart, long planEnd, int count) {
        ScheduleResult res = generateScheduleCapped(planStart, planEnd, count, 0L, false);
        return res.schedule;
    }

    /**
     * 支持「随机结束时间 ≤ 当前系统时间」约束的智能排布。
     */
    public static ScheduleResult generateScheduleCapped(
            long planStart,
            long planEnd,
            int count,
            long nowMs,
            boolean capToNow
    ) {
        return generateScheduleConstrained(planStart, planEnd, count, nowMs, capToNow, 0L);
    }

    /**
     * 支持双约束共存的智能排布（兼容旧签名）。
     */
    public static ScheduleResult generateScheduleConstrained(
            long planStart,
            long planEnd,
            int count,
            long nowMs,
            boolean capToNow,
            long fixedStartMs
    ) {
        return generateScheduleConstrained(planStart, planEnd, count, nowMs, capToNow, fixedStartMs, 0L);
    }

    /**
     * 支持三约束共存的智能排布：
     * 1) fixedStartMs > 0 时，实际开始时间固定等于 fixedStartMs（服务器已有开始时间不可覆盖）；
     * 2) minRandomStartMs > 0 时：
     *    - 若 fixedStartMs > 0：开始时间保持 fixedStartMs，所有巡检点与结束时间严格晚于 max(fixedStartMs, minRandomStartMs, planStart)；
     *    - 若 fixedStartMs <= 0：随机开始时间、巡检点与结束时间均严格晚于 max(planStart, minRandomStartMs)；
     * 3) capToNow=true 时，实际结束上限截断为 min(planEnd, nowMs)，自适应压缩边界留白；
     * 若可用时间不足以按每点间隔 ≥ 2 分钟排布，返回带具体原因的失败结果供预览框标红。
     */
    public static ScheduleResult generateScheduleConstrained(
            long planStart,
            long planEnd,
            int count,
            long nowMs,
            boolean capToNow,
            long fixedStartMs,
            long minRandomStartMs
    ) {
        if (planStart <= 0L || planEnd <= planStart || count < 0) {
            return ScheduleResult.fail("任务计划时间无效，无法随机排布");
        }

        boolean hasFixedStart = fixedStartMs > 0L;
        boolean hasMinStart = minRandomStartMs > 0L;
        boolean cappedByNow = capToNow && nowMs > 0L && nowMs < planEnd;
        long effectiveEnd = cappedByNow ? nowMs : planEnd;

        if (hasMinStart && minRandomStartMs >= planEnd) {
            return ScheduleResult.fail(
                    "设置的随机起始时间（" + formatShort(minRandomStartMs) + "）已晚于或等于计划结束（"
                            + formatShort(planEnd) + "），无法在其之后排布");
        }
        if (hasMinStart && cappedByNow && effectiveEnd <= minRandomStartMs) {
            return ScheduleResult.fail(
                    "当前系统时间（" + formatShort(nowMs) + "）不晚于设置的随机起始时间（"
                            + formatShort(minRandomStartMs) + "），无法在两者之间排布");
        }

        if (hasFixedStart) {
            if (fixedStartMs >= planEnd) {
                return ScheduleResult.fail(
                        "服务器开始时间（" + formatShort(fixedStartMs) + "）已晚于或等于计划结束（"
                                + formatShort(planEnd) + "），无法在其之后排布");
            }
            if (cappedByNow && effectiveEnd <= fixedStartMs) {
                return ScheduleResult.fail(
                        "当前系统时间（" + formatShort(nowMs) + "）不晚于服务器开始时间（"
                                + formatShort(fixedStartMs) + "），无法在两者之间排布");
            }
        } else if (cappedByNow && effectiveEnd <= planStart) {
            return ScheduleResult.fail(
                    "当前系统时间（" + formatShort(nowMs) + "）早于计划开始（" + formatShort(planStart)
                            + "），无法生成不超过当前时间的巡检记录");
        }

        Random random = new Random();
        if (hasFixedStart) {
            return generateWithFixedStart(
                    planStart, planEnd, count, nowMs, cappedByNow, effectiveEnd,
                    fixedStartMs, minRandomStartMs, random);
        }

        boolean floorByMinStart = hasMinStart && minRandomStartMs > planStart;
        long effectiveStart = floorByMinStart ? minRandomStartMs : planStart;
        boolean tightMode = cappedByNow || floorByMinStart;
        long window = effectiveEnd - effectiveStart;

        if (count == 0) {
            long startInset = Math.min(MIN_BOUNDARY_INSET, Math.max(15_000L, window / 10));
            long endInset = tightMode ? Math.min(30_000L, window / 10) : Math.max(MIN_BOUNDARY_INSET, window / 10);
            if (window <= startInset + endInset + 30_000L && tightMode) {
                startInset = Math.min(10_000L, Math.max(5_000L, window / 6));
                endInset = Math.min(5_000L, Math.max(2_000L, window / 8));
            }
            if (window <= startInset + endInset + 10_000L) {
                return ScheduleResult.fail("可用时间过短，无法排布合理的开始与结束时间");
            }
            long start = effectiveStart + startInset;
            long end = Math.min(effectiveEnd - endInset, effectiveStart + window * SPAN_PERCENT_MAX / 100);
            if (end <= start) end = effectiveEnd - endInset;
            if (end <= start) return ScheduleResult.fail("可用时间过短，无法排布合理的开始与结束时间");
            return ScheduleResult.ok(new GeneratedSchedule(start, Collections.<Long>emptyList(), end));
        }

        // 先尝试宽松留白（1 分钟起止边距），若受当前时间或起始下限收紧，再自适应收缩到 20 秒边距
        long fullEdge = GENERATE_EDGE;
        long tightEdge = 20_000L;
        long startInset = tightMode
                ? Math.min(Math.max(30_000L, window / 12), Math.max(MIN_BOUNDARY_INSET, (planEnd - planStart) / 10))
                : Math.max(MIN_BOUNDARY_INSET, window / 10);
        long endInset = tightMode
                ? Math.min(30_000L, Math.max(10_000L, window / 20))
                : Math.max(MIN_BOUNDARY_INSET, window / 10);

        long edge = fullEdge;
        long need = edge * 2 + MIN_GAP_MILLIS * (count - 1);
        long usableStart = effectiveStart + startInset;
        long usableEnd = effectiveEnd - endInset;

        if (usableEnd - usableStart < need && tightMode) {
            // 紧缩边距但仍严格保证：effectiveStart < start < p1 < ... < pn < end <= effectiveEnd 且点间隔 >= 2 分钟
            edge = tightEdge;
            startInset = 15_000L;
            endInset = 5_000L;
            need = edge * 2 + MIN_GAP_MILLIS * (count - 1);
            usableStart = effectiveStart + startInset;
            usableEnd = effectiveEnd - endInset;
        }

        if (usableEnd - usableStart < need) {
            long availMin = Math.max(0L, window / 60_000L);
            long reqMin = (long) Math.ceil((need + startInset + endInset) / 60_000.0);
            if (floorByMinStart && cappedByNow) {
                return ScheduleResult.fail(
                        "设置的随机起始（" + formatClock(minRandomStartMs) + "）距当前时间（" + formatClock(nowMs)
                                + "）仅 " + availMin + " 分钟，无法按 ≥ 2 分钟间隔排布 " + count
                                + " 个巡检点（至少需要约 " + reqMin + " 分钟）");
            }
            if (floorByMinStart) {
                return ScheduleResult.fail(
                        "设置的随机起始（" + formatClock(minRandomStartMs) + "）距计划结束（" + formatClock(planEnd)
                                + "）仅 " + availMin + " 分钟，无法按 ≥ 2 分钟间隔排布 " + count
                                + " 个巡检点（至少需要约 " + reqMin + " 分钟）");
            }
            if (cappedByNow) {
                return ScheduleResult.fail(
                        "当前时间过早（" + formatClock(nowMs) + "），距计划开始仅 " + availMin
                                + " 分钟，无法按 ≥ 2 分钟间隔排布 " + count
                                + " 个巡检点（至少需要约 " + reqMin + " 分钟）");
            }
            return ScheduleResult.fail(
                    "计划窗口太窄（仅 " + availMin + " 分钟），无法排下 " + count
                            + " 个巡检点（每点间隔需 ≥ 2 分钟，至少约 " + reqMin + " 分钟）");
        }

        long usableSpan = usableEnd - usableStart;
        long minSpan = Math.max(need, usableSpan * SPAN_PERCENT_MIN / 100);
        long maxSpan = Math.min(usableSpan, Math.max(need, usableSpan * SPAN_PERCENT_MAX / 100));
        if (tightMode && usableSpan < need * 2) {
            minSpan = need;
            maxSpan = usableSpan;
        }
        if (maxSpan < minSpan) {
            minSpan = need;
            maxSpan = usableSpan;
        }

        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            long span = randomBetween(random, minSpan, maxSpan);
            long latestStart = usableEnd - span;
            if (latestStart < usableStart) continue;
            long start = randomBetween(random, usableStart, latestStart);
            long end = start + span;
            List<Long> pts = placePoints(start, end, count, edge, random);
            if (pts != null) {
                return ScheduleResult.ok(new GeneratedSchedule(start, pts, end));
            }
        }
        return ScheduleResult.fail("未能生成满足间隔规则的随机时间，请重试或放宽约束");
    }

    private static ScheduleResult generateWithFixedStart(
            long planStart,
            long planEnd,
            int count,
            long nowMs,
            boolean cappedByNow,
            long effectiveEnd,
            long fixedStartMs,
            long minRandomStartMs,
            Random random
    ) {
        // 开始时间固定等于 fixedStartMs；后续巡检点与结束时间严格晚于服务器开始、计划开始、以及设置的随机起始时间
        long baseFloor = Math.max(fixedStartMs, planStart);
        boolean floorByMinStart = minRandomStartMs > baseFloor;
        long floor = floorByMinStart ? minRandomStartMs : baseFloor;
        if (effectiveEnd <= floor) {
            return ScheduleResult.fail(
                    "当前系统时间（" + formatShort(nowMs) + "）不晚于可用起始时间（" + formatShort(floor)
                            + "），无法在其之后排布");
        }
        long window = effectiveEnd - floor;

        if (count == 0) {
            long endInset = cappedByNow ? Math.min(30_000L, window / 10) : Math.max(MIN_BOUNDARY_INSET, window / 10);
            if (window <= endInset + 20_000L) {
                endInset = Math.min(5_000L, window / 4);
            }
            long maxEnd = effectiveEnd - endInset;
            long minEnd = floor + Math.min(Math.max(15_000L, window * SPAN_PERCENT_MIN / 100), Math.max(15_000L, maxEnd - floor));
            if (maxEnd <= floor + 5_000L) {
                return ScheduleResult.fail("可用起始时间之后剩余时间过短，无法排布结束时间");
            }
            if (minEnd > maxEnd) minEnd = floor + 5_000L;
            long end = randomBetween(random, minEnd, maxEnd);
            return ScheduleResult.ok(new GeneratedSchedule(fixedStartMs, Collections.<Long>emptyList(), end));
        }

        long fullEdge = GENERATE_EDGE;
        long tightEdge = 20_000L;
        long endInset = (cappedByNow || floorByMinStart)
                ? Math.min(30_000L, Math.max(10_000L, window / 20))
                : Math.max(MIN_BOUNDARY_INSET, window / 10);

        long edge = fullEdge;
        long need = edge * 2 + MIN_GAP_MILLIS * (count - 1);
        long usableEnd = effectiveEnd - endInset;

        if (usableEnd - floor < need) {
            edge = tightEdge;
            endInset = 5_000L;
            need = edge * 2 + MIN_GAP_MILLIS * (count - 1);
            usableEnd = effectiveEnd - endInset;
        }

        if (usableEnd - floor < need) {
            long availMin = Math.max(0L, window / 60_000L);
            long reqMin = (long) Math.ceil((need + endInset) / 60_000.0);
            String startLabel = floorByMinStart
                    ? "设置的随机起始（" + formatClock(minRandomStartMs) + "）"
                    : "服务器开始（" + formatClock(fixedStartMs) + "）";
            if (cappedByNow) {
                return ScheduleResult.fail(
                        startLabel + "距当前时间（" + formatClock(nowMs)
                                + "）仅 " + availMin + " 分钟，无法按 ≥ 2 分钟间隔排布 " + count
                                + " 个巡检点（至少需要约 " + reqMin + " 分钟）");
            }
            return ScheduleResult.fail(
                    startLabel + "距计划结束（" + formatClock(planEnd)
                            + "）仅 " + availMin + " 分钟，无法按 ≥ 2 分钟间隔排布 " + count
                            + " 个巡检点（至少需要约 " + reqMin + " 分钟）");
        }

        long usableSpan = usableEnd - floor;
        long minSpan = Math.max(need, usableSpan * SPAN_PERCENT_MIN / 100);
        long maxSpan = Math.min(usableSpan, Math.max(need, usableSpan * SPAN_PERCENT_MAX / 100));
        if (usableSpan < need * 2 || maxSpan < minSpan) {
            minSpan = need;
            maxSpan = usableSpan;
        }

        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            long span = randomBetween(random, minSpan, maxSpan);
            long end = floor + span;
            List<Long> pts = placePoints(floor, end, count, edge, random);
            if (pts != null) {
                return ScheduleResult.ok(new GeneratedSchedule(fixedStartMs, pts, end));
            }
        }
        return ScheduleResult.fail("未能生成满足间隔规则的随机时间，请重试或放宽约束");
    }

    private static List<Long> placePoints(long start, long end, int count, long edge, Random random) {
        long earliest = start + edge;
        long latest = end - edge;
        List<Long> out = new ArrayList<>(count);
        long cursor = earliest;
        for (int i = 0; i < count; i++) {
            int remaining = count - 1 - i;
            long cap = latest - MIN_GAP_MILLIS * remaining;
            if (cap < cursor) return null;
            long t = randomBetween(random, cursor, cap);
            out.add(t);
            cursor = t + MIN_GAP_MILLIS;
        }
        return out;
    }

    private static long randomBetween(Random r, long lo, long hi) {
        if (hi <= lo) return lo;
        long bound = hi - lo + 1L;
        long bits = Math.abs(r.nextLong());
        return lo + (bits % bound);
    }
}
