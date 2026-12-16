package com.sdyl.xposed;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ConflictRulesTest {
    private static final long MIN = 60_000L;

    @Test
    public void detectsOverlapsAndIgnoresBackToBackIntervals() {
        long t0 = 1_797_080_400_000L; // 20:00
        ConflictRules.Interval taskA = new ConflictRules.Interval("T1", "消防泵站", t0 + 10 * MIN, t0 + 30 * MIN);
        ConflictRules.Interval taskC = new ConflictRules.Interval("T2", "循环水场", t0 + 50 * MIN, t0 + 70 * MIN);
        List<ConflictRules.Interval> peers = Arrays.asList(taskA, taskC);

        // Overlaps with taskA
        List<ConflictRules.Interval> ov1 = ConflictRules.findOverlaps(t0 + 25 * MIN, t0 + 45 * MIN, peers);
        assertEquals(1, ov1.size());
        assertEquals("T1", ov1.get(0).tableNo);

        // Starts right at taskA's end -> back-to-back, NO overlap
        List<ConflictRules.Interval> ov2 = ConflictRules.findOverlaps(t0 + 30 * MIN, t0 + 48 * MIN, peers);
        assertTrue(ov2.isEmpty());

        assertEquals(t0 + 70 * MIN, ConflictRules.latestPeerEnd(peers));
    }

    @Test
    public void effectiveWorkStartUsesFirstPointWhenServerStartIsFixed() {
        long t0 = 1_797_080_400_000L;
        TimeRules.GeneratedSchedule sched = new TimeRules.GeneratedSchedule(
                t0 + 5 * MIN,
                Arrays.asList(t0 + 35 * MIN, t0 + 40 * MIN),
                t0 + 45 * MIN);

        assertEquals(t0 + 35 * MIN, ConflictRules.effectiveWorkStart(sched, true));
        assertEquals(t0 + 5 * MIN, ConflictRules.effectiveWorkStart(sched, false));
        assertTrue(ConflictRules.planSlotsOverlap(t0, t0 + 120 * MIN, t0 + 60 * MIN, t0 + 180 * MIN));
        assertFalse(ConflictRules.planSlotsOverlap(t0, t0 + 120 * MIN, t0 + 120 * MIN, t0 + 240 * MIN));
        assertEquals(0L, ConflictRules.latestPeerEnd(Collections.<ConflictRules.Interval>emptyList()));
    }
}
