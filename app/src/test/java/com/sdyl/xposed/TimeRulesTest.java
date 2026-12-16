package com.sdyl.xposed;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class TimeRulesTest {
    private static final long MIN = 60_000L;

    @Test
    public void generatedScheduleAlwaysPassesValidation() {
        long planStart = 1_797_080_400_000L; // 2026-12-12 14:00:00
        long planEnd = planStart + 120 * MIN; // 2 hours

        for (int i = 0; i < 30; i++) {
            TimeRules.GeneratedSchedule sched = TimeRules.generateSchedule(planStart, planEnd, 3);
            assertNotNull(sched);
            assertEquals(3, sched.points.size());
            List<TimeRules.NamedPoint> pts = new ArrayList<>();
            for (int k = 0; k < sched.points.size(); k++) {
                pts.add(new TimeRules.NamedPoint(sched.points.get(k), "站" + (k + 1)));
            }
            List<String> issues = TimeRules.check(planStart, planEnd, sched.start, sched.end, pts);
            assertTrue("unexpected issues: " + issues, issues.isEmpty());
        }
    }

    @Test
    public void flagsLessThanTwoMinutesGap() {
        long planStart = 1_797_080_400_000L;
        long planEnd = planStart + 120 * MIN;
        long start = planStart + 5 * MIN;
        long p1 = planStart + 10 * MIN;
        long p2 = p1 + 90_000L; // 1.5 min < 2 min
        long end = planStart + 30 * MIN;

        List<String> issues = TimeRules.check(
                planStart, planEnd, start, end,
                Arrays.asList(new TimeRules.NamedPoint(p1, "第一站"), new TimeRules.NamedPoint(p2, "第二站")));
        assertEquals(1, issues.size());
        assertTrue(issues.get(0).contains("2 分钟"));
    }

    @Test
    public void daysInMonthHandlesLeapYears() {
        assertEquals(29, TimeRules.daysInMonth(2024, 2));
        assertEquals(28, TimeRules.daysInMonth(2026, 2));
        assertEquals(31, TimeRules.daysInMonth(2026, 12));
    }

    @Test
    public void areaWarningsFlagShortGapAndIncomplete() {
        long planStart = 1_797_080_400_000L;
        long planEnd = planStart + 120 * MIN;
        long actualStart = planStart + 5 * MIN;
        TimeRules.AreaSnapshot a1 = new TimeRules.AreaSnapshot(
                "1", "第一站", true, planStart + 10 * MIN, 1, 1, 0);
        TimeRules.AreaSnapshot a2 = new TimeRules.AreaSnapshot(
                "2", "第二站", true, planStart + 11 * MIN, 0, 1, 0);
        List<TimeRules.AreaSnapshot> all = Arrays.asList(a1, a2);

        List<String> w1 = TimeRules.evaluateAreaWarnings(a1, all, planStart, planEnd, actualStart, 0L);
        assertEquals(1, w1.size());
        assertTrue(w1.get(0).contains("2 分钟"));

        List<String> w2 = TimeRules.evaluateAreaWarnings(a2, all, planStart, planEnd, actualStart, 0L);
        assertEquals(2, w2.size());
        assertTrue(w2.get(0).contains("2 分钟"));
        assertTrue(w2.get(1).contains("0/1"));
    }

    @Test
    public void cappedScheduleNeverExceedsNow() {
        long planStart = 1_797_080_400_000L; // 14:00:00
        long planEnd = planStart + 120 * MIN; // 16:00:00
        long now = planStart + 25 * MIN; // 14:25:00 — tight but enough for 4 points (need ~7-8 min)

        for (int i = 0; i < 30; i++) {
            TimeRules.ScheduleResult res = TimeRules.generateScheduleCapped(planStart, planEnd, 4, now, true);
            assertTrue("expected ok: " + res.errorMessage, res.isOk());
            TimeRules.GeneratedSchedule s = res.schedule;
            assertTrue("end must be <= now", s.end <= now);
            assertTrue("start must be > planStart", s.start > planStart);
            List<TimeRules.NamedPoint> pts = new ArrayList<>();
            for (int k = 0; k < s.points.size(); k++) {
                pts.add(new TimeRules.NamedPoint(s.points.get(k), "站" + (k + 1)));
            }
            List<String> issues = TimeRules.check(planStart, planEnd, s.start, s.end, pts);
            assertTrue("unexpected issues: " + issues, issues.isEmpty());
        }
    }

    @Test
    public void cappedScheduleFailsWhenNowTooEarlyForTwoMinGaps() {
        long planStart = 1_797_080_400_000L; // 14:00:00
        long planEnd = planStart + 120 * MIN; // 16:00:00
        long tooEarly = planStart + 5 * MIN; // only 5 min available, 6 points need >= 10+ min

        TimeRules.ScheduleResult res = TimeRules.generateScheduleCapped(planStart, planEnd, 6, tooEarly, true);
        assertFalse(res.isOk());
        assertTrue(res.errorMessage.contains("过早"));
        assertTrue(res.errorMessage.contains("2 分钟"));
    }

    @Test
    public void cappedScheduleFailsWhenNowBeforePlanStart() {
        long planStart = 1_797_080_400_000L;
        long planEnd = planStart + 120 * MIN;
        long beforeStart = planStart - 10 * MIN;

        TimeRules.ScheduleResult res = TimeRules.generateScheduleCapped(planStart, planEnd, 3, beforeStart, true);
        assertFalse(res.isOk());
        assertTrue(res.errorMessage.contains("早于计划开始"));
    }

    @Test
    public void fixedServerStartLocksStartAndPlacesAllPointsAfter() {
        long planStart = 1_797_080_400_000L; // 14:00:00
        long planEnd = planStart + 120 * MIN; // 16:00:00
        long serverStart = planStart + 35 * MIN + 17_000L; // 14:35:17

        for (int i = 0; i < 30; i++) {
            TimeRules.ScheduleResult res = TimeRules.generateScheduleConstrained(
                    planStart, planEnd, 4, 0L, false, serverStart);
            assertTrue("expected ok: " + res.errorMessage, res.isOk());
            TimeRules.GeneratedSchedule s = res.schedule;
            assertEquals("start must equal serverStart", serverStart, s.start);
            assertEquals(4, s.points.size());
            assertTrue("first point must be > serverStart", s.points.get(0) > serverStart);
            assertTrue("end must be <= planEnd", s.end <= planEnd);

            List<TimeRules.NamedPoint> pts = new ArrayList<>();
            for (int k = 0; k < s.points.size(); k++) {
                pts.add(new TimeRules.NamedPoint(s.points.get(k), "站" + (k + 1)));
            }
            List<String> issues = TimeRules.check(planStart, planEnd, s.start, s.end, pts);
            assertTrue("unexpected issues: " + issues, issues.isEmpty());
        }
    }

    @Test
    public void fixedServerStartCoexistsWithCapToNow() {
        long planStart = 1_797_080_400_000L; // 14:00:00
        long planEnd = planStart + 120 * MIN; // 16:00:00
        long serverStart = planStart + 30 * MIN + 12_000L; // 14:30:12
        long now = planStart + 50 * MIN; // 14:50:00 (20 min window for 4 points -> >= ~7 min)

        for (int i = 0; i < 30; i++) {
            TimeRules.ScheduleResult res = TimeRules.generateScheduleConstrained(
                    planStart, planEnd, 4, now, true, serverStart);
            assertTrue("expected ok: " + res.errorMessage, res.isOk());
            TimeRules.GeneratedSchedule s = res.schedule;
            assertEquals("start must equal serverStart", serverStart, s.start);
            assertTrue("first point must be > serverStart", s.points.get(0) > serverStart);
            assertTrue("end must be <= now", s.end <= now);

            List<TimeRules.NamedPoint> pts = new ArrayList<>();
            for (int k = 0; k < s.points.size(); k++) {
                pts.add(new TimeRules.NamedPoint(s.points.get(k), "站" + (k + 1)));
            }
            List<String> issues = TimeRules.check(planStart, planEnd, s.start, s.end, pts);
            assertTrue("unexpected issues: " + issues, issues.isEmpty());
        }
    }

    @Test
    public void fixedServerStartFailsWhenNowTooCloseToServerStart() {
        long planStart = 1_797_080_400_000L;
        long planEnd = planStart + 120 * MIN;
        long serverStart = planStart + 30 * MIN;
        long nowTooClose = serverStart + 4 * MIN; // only 4 min for 5 points (need >= ~9 min)

        TimeRules.ScheduleResult res = TimeRules.generateScheduleConstrained(
                planStart, planEnd, 5, nowTooClose, true, serverStart);
        assertFalse(res.isOk());
        assertTrue(res.errorMessage.contains("服务器开始"));
        assertTrue(res.errorMessage.contains("2 分钟"));
    }

    @Test
    public void fixedServerStartFailsWhenNowBeforeServerStart() {
        long planStart = 1_797_080_400_000L;
        long planEnd = planStart + 120 * MIN;
        long serverStart = planStart + 40 * MIN;
        long nowBefore = serverStart - 5 * MIN;

        TimeRules.ScheduleResult res = TimeRules.generateScheduleConstrained(
                planStart, planEnd, 3, nowBefore, true, serverStart);
        assertFalse(res.isOk());
        assertTrue(res.errorMessage.contains("不晚于服务器开始"));
    }

    @Test
    public void fixedServerStartZeroPointsStillKeepsOrder() {
        long planStart = 1_797_080_400_000L;
        long planEnd = planStart + 120 * MIN;
        long serverStart = planStart + 25 * MIN;
        long now = planStart + 45 * MIN;

        TimeRules.ScheduleResult res = TimeRules.generateScheduleConstrained(
                planStart, planEnd, 0, now, true, serverStart);
        assertTrue("expected ok: " + res.errorMessage, res.isOk());
        assertEquals(serverStart, res.schedule.start);
        assertTrue(res.schedule.points.isEmpty());
        assertTrue(res.schedule.end > serverStart && res.schedule.end <= now);
    }

    @Test
    public void minRandomStartWithoutServerStartPlacesStartAndPointsAfter() {
        long planStart = 1_797_080_400_000L; // 14:00:00
        long planEnd = planStart + 120 * MIN; // 16:00:00
        long minStart = planStart + 90 * MIN; // 15:30:00 (after Task A ended)
        long now = planStart + 110 * MIN; // 15:50:00

        for (int i = 0; i < 30; i++) {
            TimeRules.ScheduleResult res = TimeRules.generateScheduleConstrained(
                    planStart, planEnd, 4, now, true, 0L, minStart);
            assertTrue("expected ok: " + res.errorMessage, res.isOk());
            TimeRules.GeneratedSchedule s = res.schedule;
            assertTrue("start must be > minStart", s.start > minStart);
            assertTrue("first point must be > start", s.points.get(0) > s.start);
            assertTrue("end must be <= now", s.end <= now);

            List<TimeRules.NamedPoint> pts = new ArrayList<>();
            for (int k = 0; k < s.points.size(); k++) {
                pts.add(new TimeRules.NamedPoint(s.points.get(k), "站" + (k + 1)));
            }
            List<String> issues = TimeRules.check(planStart, planEnd, s.start, s.end, pts);
            assertTrue("unexpected issues: " + issues, issues.isEmpty());
        }
    }

    @Test
    public void minRandomStartCoexistsWithServerStartAndCapToNow() {
        long planStart = 1_797_080_400_000L; // 14:00:00
        long planEnd = planStart + 120 * MIN; // 16:00:00
        long serverStart = planStart + 10 * MIN + 5_000L; // 14:10:05 (Task B started earlier on server)
        long minStart = planStart + 90 * MIN; // 15:30:00 (Task A finished at 15:30)
        long now = planStart + 105 * MIN; // 15:45:00 (15 min window for 4 points)

        for (int i = 0; i < 30; i++) {
            TimeRules.ScheduleResult res = TimeRules.generateScheduleConstrained(
                    planStart, planEnd, 4, now, true, serverStart, minStart);
            assertTrue("expected ok: " + res.errorMessage, res.isOk());
            TimeRules.GeneratedSchedule s = res.schedule;
            assertEquals("start must stay equal to serverStart", serverStart, s.start);
            assertTrue("first point must be > minStart", s.points.get(0) > minStart);
            assertTrue("first point must be > serverStart", s.points.get(0) > serverStart);
            assertTrue("end must be <= now", s.end <= now);

            List<TimeRules.NamedPoint> pts = new ArrayList<>();
            for (int k = 0; k < s.points.size(); k++) {
                pts.add(new TimeRules.NamedPoint(s.points.get(k), "站" + (k + 1)));
            }
            List<String> issues = TimeRules.check(planStart, planEnd, s.start, s.end, pts);
            assertTrue("unexpected issues: " + issues, issues.isEmpty());
        }
    }

    @Test
    public void serverStartLaterThanMinRandomStartStillBoundsPointsAfterServerStart() {
        long planStart = 1_797_080_400_000L;
        long planEnd = planStart + 120 * MIN;
        long minStart = planStart + 30 * MIN;
        long serverStart = planStart + 50 * MIN;
        long now = planStart + 90 * MIN;

        for (int i = 0; i < 20; i++) {
            TimeRules.ScheduleResult res = TimeRules.generateScheduleConstrained(
                    planStart, planEnd, 3, now, true, serverStart, minStart);
            assertTrue("expected ok: " + res.errorMessage, res.isOk());
            assertEquals(serverStart, res.schedule.start);
            assertTrue(res.schedule.points.get(0) > serverStart);
            assertTrue(res.schedule.end <= now);
        }
    }

    @Test
    public void minRandomStartFailsWhenTooCloseToNowOrPastPlanEnd() {
        long planStart = 1_797_080_400_000L;
        long planEnd = planStart + 120 * MIN;
        long serverStart = planStart + 10 * MIN;

        // Past plan end
        TimeRules.ScheduleResult r1 = TimeRules.generateScheduleConstrained(
                planStart, planEnd, 3, 0L, false, serverStart, planEnd + MIN);
        assertFalse(r1.isOk());
        assertTrue(r1.errorMessage.contains("计划结束"));

        // Now before minStart
        TimeRules.ScheduleResult r2 = TimeRules.generateScheduleConstrained(
                planStart, planEnd, 3, planStart + 80 * MIN, true, serverStart, planStart + 90 * MIN);
        assertFalse(r2.isOk());
        assertTrue(r2.errorMessage.contains("不晚于设置的随机起始"));

        // Window between minStart and now too short for 5 points (>= 2 min gaps)
        TimeRules.ScheduleResult r3 = TimeRules.generateScheduleConstrained(
                planStart, planEnd, 5, planStart + 94 * MIN, true, serverStart, planStart + 90 * MIN);
        assertFalse(r3.isOk());
        assertTrue(r3.errorMessage.contains("2 分钟"));
    }
}
