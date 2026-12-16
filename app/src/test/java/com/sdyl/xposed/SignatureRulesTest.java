package com.sdyl.xposed;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

public class SignatureRulesTest {

    @Test
    public void cacheKeyIsolatesAccountsAndHosts() {
        String keyA = SignatureRules.cacheKey("10.0.0.1:8080", "1001");
        String keyB = SignatureRules.cacheKey("10.0.0.1:8080", "1002");
        String keyOtherHost = SignatureRules.cacheKey("10.0.0.2:8080", "1001");

        assertNotEquals(keyA, keyB);
        assertNotEquals(keyA, keyOtherHost);
        assertEquals("", SignatureRules.cacheKey("10.0.0.1:8080", ""));
    }

    @Test
    public void signatureFileNamesArePerAccountAndPerTask() {
        String fA = SignatureRules.accountSignatureFileName("1001", "/files/signA.png");
        String fB = SignatureRules.accountSignatureFileName("1002", "/files/signA.png");
        String fA2 = SignatureRules.accountSignatureFileName("1001", "/files/signA_v2.png");

        assertTrue(fA.startsWith("xjTaskPic_autosign_1001_"));
        assertTrue(fA.endsWith(".png"));
        assertNotEquals(fA, fB);
        assertNotEquals(fA, fA2);

        String taskFile = SignatureRules.taskSignatureFileName("PATROL_2026_001", "1001");
        assertEquals("xjTaskPic_auto_PATROL_2026_001_1001.png", taskFile);
    }

    @Test
    public void stripDataUriPrefixHandlesRawAndDataUrls() {
        assertEquals("iVBORw0KGgo=", SignatureRules.stripDataUriPrefix("data:image/png;base64,iVBORw0K\nGgo="));
        assertEquals("iVBORw0KGgo=", SignatureRules.stripDataUriPrefix("  iVBORw0KGgo=  "));
        assertEquals("", SignatureRules.stripDataUriPrefix("null"));
        assertEquals("", SignatureRules.stripDataUriPrefix("   "));
    }

    @Test
    public void autoCompleteRejectsAccountMismatchOrInvalidFile() {
        assertTrue(SignatureRules.isAutoCompleteAllowed(true, "1001", "1001", "/tmp/a.png", true));
        // Account A verified must NOT allow Account B
        assertFalse(SignatureRules.isAutoCompleteAllowed(true, "1001", "1002", "/tmp/a.png", true));
        // Unverified or missing file must NOT allow
        assertFalse(SignatureRules.isAutoCompleteAllowed(false, "1001", "1001", "/tmp/a.png", true));
        assertFalse(SignatureRules.isAutoCompleteAllowed(true, "1001", "1001", "/tmp/a.png", false));
        assertFalse(SignatureRules.isAutoCompleteAllowed(true, "1001", "1001", "", true));
    }
}
