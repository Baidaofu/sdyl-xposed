package com.sdyl.xposed;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class RouteOrderRulesTest {

    @Test
    public void applySavedOrderReordersAcrossDifferentDaysAndHandlesNewAreas() {
        List<String> todayAreas = Arrays.asList("消防泵房", "蓄水池", "稳压泵", "新增阀门");
        List<String> saved = Arrays.asList("稳压泵", "消防泵房", "已删除旧点", "蓄水池");

        List<String> reordered = RouteOrderRules.applySavedOrder(todayAreas, saved, s -> s);
        assertEquals(Arrays.asList("稳压泵", "消防泵房", "蓄水池", "新增阀门"), reordered);
        assertTrue(RouteOrderRules.isDifferentOrder(todayAreas, reordered));
    }

    @Test
    public void duplicateAreaNamesPreserveDistinctOrder() {
        String a1 = new String("1#泵");
        String a2 = new String("2#泵");
        String a3 = new String("1#泵");
        List<String> orig = Arrays.asList(a1, a2, a3);
        List<String> keys = RouteOrderRules.buildAreaKeys(orig, s -> s);
        assertEquals(Arrays.asList("1#泵", "2#泵", "1#泵#2"), keys);

        List<String> saved = Arrays.asList("1#泵#2", "2#泵", "1#泵");
        List<String> reordered = RouteOrderRules.applySavedOrder(orig, saved, s -> s);
        assertTrue(reordered.get(0) == a3);
        assertTrue(reordered.get(1) == a2);
        assertTrue(reordered.get(2) == a1);
        assertTrue(RouteOrderRules.isDifferentOrder(orig, reordered));
    }

    @Test
    public void serializeAndParseRoundTripsSpecialCharacters() {
        List<String> keys = Arrays.asList("A区,1#泵", "B区\"阀门\"", "C区\\管廊");
        String json = RouteOrderRules.serializeKeys(keys);
        List<String> parsed = RouteOrderRules.parseKeys(json);
        assertEquals(keys, parsed);
        assertFalse(RouteOrderRules.isDifferentOrder(keys, keys));
    }
}
