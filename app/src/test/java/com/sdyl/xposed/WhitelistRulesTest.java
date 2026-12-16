package com.sdyl.xposed;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class WhitelistRulesTest {

    @Test
    public void emptyWhitelistDeniesEveryone() {
        assertFalse(WhitelistRules.isAllowed("", "10005908", "10005908"));
        assertFalse(WhitelistRules.isAllowed("   , ， ; \n ", "10005908", "10005908"));
        assertFalse(WhitelistRules.isAllowed((String) null, "10005908", null));
    }

    @Test
    public void singleStaffCodeMatchesExactAndCaseInsensitive() {
        assertTrue(WhitelistRules.isAllowed("10005908", "10005908", "other"));
        assertTrue(WhitelistRules.isAllowed("  ab1234  ", "AB1234", null));
        assertFalse(WhitelistRules.isAllowed("10005908", "10005909", "10005908"));
    }

    @Test
    public void multipleDelimitersSupported() {
        Set<String> set = WhitelistRules.parse("10005908, 10005909，10005910;10005911；10005912、10005913\n10005914");
        assertEquals(7, set.size());
        assertTrue(WhitelistRules.isAllowed(set, "10005908", null));
        assertTrue(WhitelistRules.isAllowed(set, "10005910", null));
        assertTrue(WhitelistRules.isAllowed(set, "10005912", null));
        assertTrue(WhitelistRules.isAllowed(set, "10005914", null));
        assertFalse(WhitelistRules.isAllowed(set, "99999999", null));
    }

    @Test
    public void fallsBackToUserNameOnlyWhenStaffCodeMissing() {
        assertTrue(WhitelistRules.isAllowed("10005908", "", "10005908"));
        assertTrue(WhitelistRules.isAllowed("10005908", null, "10005908"));
        assertFalse(WhitelistRules.isAllowed("10005908", "10009999", "10005908"));
    }

    @Test
    public void mergeAppendsWithoutOverwritingAndDeduplicates() {
        Set<String> s1 = WhitelistRules.merge(null, "10001746");
        Set<String> s2 = WhitelistRules.merge(s1, "10005908");
        Set<String> s3 = WhitelistRules.merge(s2, "10001746, 10005909");
        Set<String> s4 = WhitelistRules.merge(s3, "   "); // empty input keeps existing

        List<String> list = WhitelistRules.toList(s4);
        assertEquals(Arrays.asList("10001746", "10005908", "10005909"), list);
        assertEquals("10001746,10005908,10005909", WhitelistRules.serialize(s4));
    }

    @Test
    public void removeDeletesOnlyTargetCode() {
        Set<String> s1 = WhitelistRules.parse("10001746,10005908,10005909");
        Set<String> s2 = WhitelistRules.remove(s1, "10005908");
        assertEquals(Arrays.asList("10001746", "10005909"), WhitelistRules.toList(s2));
        assertTrue(WhitelistRules.isAllowed(s2, "10001746", null));
        assertFalse(WhitelistRules.isAllowed(s2, "10005908", null));
        assertTrue(WhitelistRules.isAllowed(s2, "10005909", null));
    }

    @Test
    public void eightStarsEnablesWildcardForAllAccounts() {
        Set<String> s = WhitelistRules.parse("********");
        assertTrue(WhitelistRules.isWildcardAll(s));
        assertTrue(WhitelistRules.isAllowed(s, "10001746", null));
        assertTrue(WhitelistRules.isAllowed(s, "99999999", null));
        assertTrue(WhitelistRules.isAllowed(s, "", ""));

        // Fewer or more stars must NOT trigger wildcard
        assertFalse(WhitelistRules.isWildcardAll(WhitelistRules.parse("*******")));
        assertFalse(WhitelistRules.isAllowed("*******", "10001746", null));
        assertFalse(WhitelistRules.isWildcardAll(WhitelistRules.parse("*********")));
        assertFalse(WhitelistRules.isAllowed("*********", "10001746", null));

        // Removing ******** restores strict per-code matching
        Set<String> merged = WhitelistRules.merge(WhitelistRules.parse("10001746"), "********");
        assertTrue(WhitelistRules.isAllowed(merged, "88888888", null));
        Set<String> removed = WhitelistRules.remove(merged, "********");
        assertFalse(WhitelistRules.isWildcardAll(removed));
        assertTrue(WhitelistRules.isAllowed(removed, "10001746", null));
        assertFalse(WhitelistRules.isAllowed(removed, "88888888", null));
    }
}
