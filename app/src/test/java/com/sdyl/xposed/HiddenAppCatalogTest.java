package com.sdyl.xposed;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class HiddenAppCatalogTest {

    @Test
    public void videoMonitorIsFirstBuiltinWithStableNegativeId() {
        List<HiddenAppCatalog.BuiltinSpec> all = HiddenAppCatalog.allBuiltins();
        assertFalse(all.isEmpty());
        HiddenAppCatalog.BuiltinSpec first = all.get(0);
        assertEquals("SES_VMonitor", first.code);
        assertEquals("视频监控", first.name);
        assertTrue(first.syntheticId < 0L);

        // Verify all synthetic IDs are unique and negative
        Set<Long> ids = new HashSet<>();
        for (HiddenAppCatalog.BuiltinSpec s : all) {
            assertTrue(s.syntheticId < 0L);
            assertTrue("duplicate syntheticId for " + s.code, ids.add(s.syntheticId));
        }
    }

    @Test
    public void selectMissingBuiltinsDeduplicatesCaseInsensitiveAndAliases() {
        Set<String> existing = new HashSet<>(Arrays.asList(
                "com_flowsheet", // alias of SES_ProcessMonitor
                "eam_ea"
        ));
        Set<String> registered = new HashSet<>(Arrays.asList(
                "SES_VMonitor",
                "SES_ProcessMonitor",
                "EAM_EA",
                "WTS_TicketManage"
        ));
        List<HiddenAppCatalog.BuiltinSpec> selected =
                HiddenAppCatalog.selectMissingBuiltins(existing, registered);

        assertEquals(2, selected.size());
        assertEquals("SES_VMonitor", selected.get(0).code);
        assertEquals("WTS_TicketManage", selected.get(1).code);
    }

    @Test
    public void selectMissingBuiltinsExcludesUnregisteredRoutes() {
        Set<String> registered = Collections.singleton("SES_VMonitor");
        List<HiddenAppCatalog.BuiltinSpec> selected =
                HiddenAppCatalog.selectMissingBuiltins(Collections.<String>emptySet(), registered);
        assertEquals(1, selected.size());
        assertEquals("SES_VMonitor", selected.get(0).code);
        assertNotNull(HiddenAppCatalog.findBuiltin("ses_vmonitor"));
    }

    @Test
    public void isLaunchableHandlesNativeAndWebProperly() {
        assertTrue(HiddenAppCatalog.isLaunchable(true, true, ""));
        assertFalse(HiddenAppCatalog.isLaunchable(true, false, "/msService/foo"));
        assertTrue(HiddenAppCatalog.isLaunchable(false, false, "/msService/foo"));
        assertFalse(HiddenAppCatalog.isLaunchable(false, false, "   "));
        assertTrue(HiddenAppCatalog.isLaunchable(false, true, ""));
    }
}
