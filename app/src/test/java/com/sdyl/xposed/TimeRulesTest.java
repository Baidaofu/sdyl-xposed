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
}
