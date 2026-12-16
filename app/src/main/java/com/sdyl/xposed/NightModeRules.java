package com.sdyl.xposed;

import java.util.Locale;

/**
 * 夜间模式纯 Java 规则集（不依赖 Android Framework，便于 JVM 单元测试覆盖）：
 * - 识别 GIS / 地图类 H5 页面（保留地图真实样式，重点消除加载白屏与悬浮白控件）；
 * - 识别常规业务 H5 页面（采用纯 CSS 深色表面与浅色文字覆盖，绝不对 html 使用 filter:invert，
 *   避免 Android WebView 中 position:fixed 移动端页面出现黑屏、白块或渲染挂起）；
 * - 识别顶部标题栏按钮与空态占位插画 ID。
 */
public final class NightModeRules {

    public static final String STYLE_ELEMENT_ID = "sdyl-night-style";

    private static final String[] MAP_URL_KEYWORDS = new String[]{
            "gisconfig",
            "personposition",
            "eventpoint",
            "ecdeventpoint",
            "/gis/",
            "/map/",
            "gis_",
            "mapview",
            "mapindex",
            "locationmap",
            "positionmap",
            "3dmap",
            "2dmap",
            "amap",
            "bmap",
            "leaflet",
            "openlayers",
            "mapbox",
            "cesium"
    };

    private static final String[] HEADER_VIEW_IDS = new String[]{
            "leftBtn",
            "rightBtn",
            "rightTwo",
            "ivSearchBtn",
            "customLeftIcon",
            "customRightIcon",
            "customMore",
            "back_bt",
            "ivBack",
            "ivSearch",
            "titleBarLayout",
            "searchTitleLayout",
            "searchTitle",
            "rl_title",
            "titleLayout"
    };

    private static final String[] EMPTY_ICON_IDS = new String[]{
            "emptyIcon",
            "iv_empty",
            "empty_img",
            "emptyImage",
            "ivEmpty"
    };

    private NightModeRules() {}

    /** 判断 URL 是否属于地图 / GIS 类 H5 模块。 */
    public static boolean isMapPageUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        String lower = url.toLowerCase(Locale.ROOT);
        for (String kw : MAP_URL_KEYWORDS) {
            if (lower.contains(kw)) return true;
        }
        return false;
    }

    /** 判断 View 的资源 ID 名称是否属于顶部标题栏/操作按钮区域。 */
    public static boolean isHeaderViewId(String idName) {
        if (idName == null || idName.isEmpty()) return false;
        for (String id : HEADER_VIEW_IDS) {
            if (id.equals(idName)) return true;
        }
        return false;
    }

    /** 判断 ImageView 的资源 ID 名称是否属于空态占位插图（如「暂无数据」大白圆插画）。 */
    public static boolean isEmptyIllustrationId(String idName) {
        if (idName == null || idName.isEmpty()) return false;
        for (String id : EMPTY_ICON_IDS) {
            if (id.equals(idName)) return true;
        }
        return false;
    }

    /**
     * 常规业务 H5 页面夜间 CSS（应急资源、应急指挥 H5、演练方案等）：
     * 纯 CSS 深色表面 + 柔和亮字，不改动 position:fixed 布局层，不污染图片/视频/画布。
     */
    public static String buildStandardH5Css() {
        return "html,body{"
                + "background-color:#111418 !important;"
                + "color:#E6ECF2 !important;"
                + "color-scheme:dark !important;"
                + "}"
                + "#app,#root,.app,.page,.wrapper,.container,.main,.content,"
                + "header,nav,main,section,article,aside,footer,table,thead,tbody,tr,th,td,ul,li,"
                + ".van-nav-bar,.van-tabs__nav,.van-tab,.van-cell,.van-cell-group,.van-list,.van-pull-refresh,"
                + ".van-search,.van-search__content,.van-popup,.van-dialog,.van-action-sheet,.van-dropdown-menu__bar,"
                + ".am-navbar,.am-list-body,.am-list-item,.am-tabs-default-bar,.am-search,.am-card,.am-modal-content,"
                + ".mint-header,.mint-cell,.mint-tabbar,.mint-navbar,"
                + ".el-card,.el-table,.el-table tr,.el-table th,.el-table td,.el-dialog,.el-drawer,"
                + ".ant-card,.ant-list,.ant-modal-content,.ant-drawer-content,.ant-table,"
                + "[class*='card'],[class*='Card'],[class*='list'],[class*='List'],"
                + "[class*='panel'],[class*='Panel'],[class*='tab'],[class*='Tab'],"
                + "[class*='bar'],[class*='Bar'],[class*='empty'],[class*='Empty'],"
                + "[class*='modal'],[class*='Modal'],[class*='popup'],[class*='Popup'],"
                + "[class*='drawer'],[class*='Drawer'],[class*='loading'],[class*='splash']{"
                + "background-color:#1B1F24 !important;"
                + "border-color:#2C333E !important;"
                + "}"
                + "[class*='header'],[class*='Header'],[class*='navbar'],[class*='nav-bar'],.van-nav-bar,.am-navbar,.mint-header{"
                + "background-color:#15355E !important;"
                + "background-image:none !important;"
                + "}"
                + "body,p,span,div,a,li,td,th,label,h1,h2,h3,h4,h5,h6,button{"
                + "color:#E6ECF2 !important;"
                + "}"
                + "input,textarea,select,.el-input__inner,.ant-input,.van-field__control{"
                + "background-color:#252B34 !important;"
                + "color:#E6ECF2 !important;"
                + "border-color:#343D4B !important;"
                + "}"
                + "input::placeholder,textarea::placeholder{"
                + "color:#7B8794 !important;"
                + "}";
    }

    /**
     * 地图 / GIS 类 H5 页面夜间 CSS：
     * - 不动地图瓦片/画布，完整保留地图原生样式；
     * - 强制页面与地图底层视口为深炭黑 #111418，消除加载时的白色闪屏；
     * - 定向暗化悬浮搜索框、输入框与弹窗控件。
     */
    public static String buildMapSafeCss() {
        return "html,body,#app,#root,.app,.page,.wrapper,.container,"
                + ".ol-viewport,.leaflet-container,.amap-container,.mapboxgl-map,.cesium-viewer,.BMap_mask,"
                + "[class*='map-wrap'],[class*='mapWrap'],[class*='map-container'],[class*='mapContainer'],"
                + "[class*='loading'],[class*='splash']{"
                + "background-color:#111418 !important;"
                + "color-scheme:dark !important;"
                + "}"
                + "input,textarea,select,"
                + ".el-input__inner,.van-search,.van-search__content,.ant-input,.am-search,"
                + "[class*='search-box'],[class*='searchBox'],[class*='search-bar'],[class*='searchBar'],"
                + "[class*='popup'],[class*='Popup'],[class*='drawer'],[class*='Drawer'],"
                + "[class*='modal'],[class*='Modal'],[class*='dialog'],[class*='Dialog']{"
                + "background-color:#1B1F24 !important;"
                + "color:#E6ECF2 !important;"
                + "border-color:#2C333E !important;"
                + "}"
                + "input::placeholder,textarea::placeholder{"
                + "color:#7B8794 !important;"
                + "}";
    }

    /**
     * 生成轻量、无循环、幂等的一次性注入脚本（无 MutationObserver，零主线程卡顿风险）。
     */
    public static String buildInjectJs(boolean forceMapMode) {
        String stdCss = jsEscape(buildStandardH5Css());
        String mapCss = jsEscape(buildMapSafeCss());
        return "(function(){"
                + "try{"
                + "var sid='" + STYLE_ELEMENT_ID + "';"
                + "var forceMap=" + (forceMapMode ? "true" : "false") + ";"
                + "var isMap=forceMap||!!document.querySelector('.amap-container,.leaflet-container,.ol-viewport,.mapboxgl-map,.cesium-viewer,.BMap_mask,[class*=\"gis-map\"]');"
                + "var css=isMap?'" + mapCss + "':'" + stdCss + "';"
                + "var el=document.getElementById(sid);"
                + "if(!el){el=document.createElement('style');el.id=sid;el.type='text/css';(document.head||document.documentElement).appendChild(el);}"
                + "if(el.textContent!==css){el.textContent=css;}"
                + "if(!isMap){"
                + "var all=document.querySelectorAll('div,section,main,header,ul,li');"
                + "var n=Math.min(all.length,180);"
                + "for(var i=0;i<n;i++){"
                + "var st=window.getComputedStyle(all[i]);"
                + "var m=(st&&st.backgroundColor||'').match(/^rgba?\\((\\d+),\\s*(\\d+),\\s*(\\d+)(?:,\\s*([\\d.]+))?\\)/);"
                + "if(!m)continue;"
                + "var r=+m[1],g=+m[2],b=+m[3],a=(m[4]===undefined?1:+m[4]);"
                + "if(a<0.4)continue;"
                + "var max=Math.max(r,g,b),min=Math.min(r,g,b);"
                + "var sat=max===0?0:(max-min)/max;"
                + "var lum=0.299*r+0.587*g+0.114*b;"
                + "if(sat<0.15&&lum>=215){all[i].style.setProperty('background-color','#1B1F24','important');}"
                + "else if(b>r+45&&b>g+10&&b>=140){all[i].style.setProperty('background-color','#15355E','important');}"
                + "}"
                + "}"
                + "}catch(e){}"
                + "})();";
    }

    private static String jsEscape(String s) {
        return s.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "");
    }
}
