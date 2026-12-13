package com.sdyl.xposed;

import org.junit.Test;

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
}
