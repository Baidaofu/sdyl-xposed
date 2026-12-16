package com.sdyl.xposed;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class NightModeRulesTest {

    @Test
    public void detectsMapAndGisUrls() {
        assertTrue(NightModeRules.isMapPageUrl("https://10.0.0.1:8445/msService/SES_GISConfig_PersonPosition/index.html"));
        assertTrue(NightModeRules.isMapPageUrl("https://10.0.0.1:8445/msService/SES_ECDEventPoint/map?clientType=mobile"));
        assertTrue(NightModeRules.isMapPageUrl("https://host/gis/2dmap/view"));
        assertTrue(NightModeRules.isMapPageUrl("https://host/module/openlayers/index.html"));

        assertFalse(NightModeRules.isMapPageUrl("https://60.212.47.60:8445/msService/SESWssER/list?clientType=mobile"));
        assertFalse(NightModeRules.isMapPageUrl("https://60.212.47.60:8445/msService/SESECD/alarm/list"));
        assertFalse(NightModeRules.isMapPageUrl("https://60.212.47.60:8445/msService/drillPlan/list"));
        assertFalse(NightModeRules.isMapPageUrl(null));
        assertFalse(NightModeRules.isMapPageUrl(""));
    }

    @Test
    public void recognizesHeaderAndEmptyIllustrationIds() {
        assertTrue(NightModeRules.isHeaderViewId("leftBtn"));
        assertTrue(NightModeRules.isHeaderViewId("ivSearchBtn"));
        assertTrue(NightModeRules.isHeaderViewId("rightBtn"));
        assertTrue(NightModeRules.isHeaderViewId("searchTitleLayout"));
        assertFalse(NightModeRules.isHeaderViewId("tvStatusPill"));
        assertFalse(NightModeRules.isHeaderViewId(""));

        assertTrue(NightModeRules.isEmptyIllustrationId("emptyIcon"));
        assertTrue(NightModeRules.isEmptyIllustrationId("iv_empty"));
        assertFalse(NightModeRules.isEmptyIllustrationId("ivAvatar"));
        assertFalse(NightModeRules.isEmptyIllustrationId(null));
    }

    @Test
    public void generatedInjectJsUsesSafePureCssWithoutHtmlFilter() {
        String stdJs = NightModeRules.buildInjectJs(false);
        assertTrue(stdJs.contains(NightModeRules.STYLE_ELEMENT_ID));
        assertTrue(stdJs.contains("var forceMap=false;"));
        assertFalse(stdJs.contains("invert("));
        assertFalse(stdJs.contains("MutationObserver"));
        assertTrue(stdJs.contains("#111418"));
        assertTrue(stdJs.contains("#1B1F24"));
        assertTrue(stdJs.contains("#15355E"));

        String mapJs = NightModeRules.buildInjectJs(true);
        assertTrue(mapJs.contains("var forceMap=true;"));
        assertTrue(mapJs.contains("#111418"));
    }
}
