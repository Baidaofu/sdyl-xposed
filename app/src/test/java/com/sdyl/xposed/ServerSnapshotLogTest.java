package com.sdyl.xposed;

import org.junit.Test;

import static org.junit.Assert.*;

public class ServerSnapshotLogTest {

    @Test
    public void parsesClaimStartAndEndFromNativeLog() {
        String raw = "2026-12-15 08:01:02 仲子良 领取任务；2026-12-15 08:05:10 张三 开始任务；2026-12-15 08:32:18 李四 结束任务";
        TaskLogRules.LogInfo info = TaskLogRules.parseLog(raw);

        assertEquals("2026-12-15 08:01:02", info.claimTime);
        assertEquals("仲子良", info.claimerName);
        assertEquals("2026-12-15 08:05:10", info.startTime);
        assertEquals("张三", info.starterName);
        assertEquals("2026-12-15 08:32:18", info.endTime);
        assertEquals("李四", info.finisherName);
    }

    @Test
    public void upsertReplacesExistingActionWithoutDuplicating() {
        String initial = "2026-12-15 08:01:02 仲子良 领取任务；2026-12-15 08:05:10 张三 开始任务";
        long newStartMs = 1_797_293_700_000L;
        String updated = TaskLogRules.upsertLogEntry(initial, newStartMs, "王五", "开始任务", "开始任务");

        String[] parts = updated.split("；");
        assertEquals(2, parts.length);
        assertTrue(parts[0].contains("仲子良 领取任务"));
        assertTrue(parts[1].contains("王五 开始任务"));

        TaskLogRules.LogInfo parsed = TaskLogRules.parseLog(updated);
        assertEquals("仲子良", parsed.claimerName);
        assertEquals("王五", parsed.starterName);
    }
}
