package com.sdyl.xposed;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Collections;
import java.util.List;
import java.util.Set;

import de.robv.android.xposed.XposedHelpers;

/**
 * 模块持久化配置（保存在目标 App 私有 SharedPreferences 中，重启不丢失）。
 *
 * 默认策略（安全红线）：
 * - safeMode = true：拦截所有会修改服务端数据的请求，绝不误传
 * - forceOffline = true：巡检录入、任务开始/结束与签到强制走本地离线库
 */
public final class ModuleConfig {
    private static final String PREF_NAME = "sdyl_xposed_v2_prefs";
    private static final String KEY_SAFE_MODE = "safe_mode";
    private static final String KEY_FORCE_OFFLINE = "force_offline";
    private static final String KEY_SHOW_COMPLETED = "show_completed";
    private static final String KEY_SHOW_HIDDEN_APPS = "show_hidden_apps";
    private static final String KEY_NIGHT_MODE = "night_mode";
    private static final String KEY_RANDOM_CAP_NOW = "random_cap_now";
    private static final String KEY_RANDOM_LOCK_SERVER_START = "random_lock_server_start";
    private static final String KEY_RANDOM_AUTO_COMPLETE = "random_auto_complete";
    private static final String KEY_LAST_APPLIED_END_MS = "last_applied_end_ms";
    private static final String KEY_DEFAULT_IMEI = "default_imei";

    /** 夜间模式选项：0=关闭（默认），1=跟随系统，2=始终开启 */
    public static final int NIGHT_MODE_OFF = 0;
    public static final int NIGHT_MODE_AUTO = 1;
    public static final int NIGHT_MODE_ON = 2;
    private static final String KEY_WHITELIST_RAW = "whitelist_staff_codes";
    private static final String PREFIX_AREA_IMEI = "area_imei|";
    private static final String PREFIX_WORK_IMEI = "work_imei|";
    private static final String PREFIX_ROUTE_ORDER = "route_order|";

    public static final String CMD_ACTION = "com.sdyl.xposed.CMD";

    private static volatile Context appContext;
    private static volatile boolean safeMode = true;
    private static volatile boolean forceOffline = true;
    private static volatile boolean showCompleted = true;
    private static volatile boolean showHiddenApps = true;
    private static volatile int nightMode = NIGHT_MODE_OFF;
    private static volatile boolean randomCapNow = true;
    private static volatile boolean randomLockServerStart = true;
    private static volatile boolean randomAutoComplete = false;
    private static volatile long lastAppliedEndMs = 0L;
    private static volatile String defaultImei = "";
    private static volatile String whitelistRaw = "";
    private static volatile Set<String> whitelistSet = Collections.emptySet();

    private ModuleConfig() {}

    public static void init(Context ctx) {
        if (ctx == null) return;
        appContext = ctx.getApplicationContext();
        SharedPreferences sp = prefs();
        if (sp != null) {
            safeMode = sp.getBoolean(KEY_SAFE_MODE, true);
            forceOffline = sp.getBoolean(KEY_FORCE_OFFLINE, true);
            showCompleted = sp.getBoolean(KEY_SHOW_COMPLETED, true);
            showHiddenApps = sp.getBoolean(KEY_SHOW_HIDDEN_APPS, true);
            nightMode = sp.getInt(KEY_NIGHT_MODE, NIGHT_MODE_OFF);
            randomCapNow = sp.getBoolean(KEY_RANDOM_CAP_NOW, true);
            randomLockServerStart = sp.getBoolean(KEY_RANDOM_LOCK_SERVER_START, true);
            randomAutoComplete = sp.getBoolean(KEY_RANDOM_AUTO_COMPLETE, false);
            lastAppliedEndMs = sp.getLong(KEY_LAST_APPLIED_END_MS, 0L);
            defaultImei = sp.getString(KEY_DEFAULT_IMEI, "");
            whitelistRaw = sp.getString(KEY_WHITELIST_RAW, "");
            whitelistSet = WhitelistRules.parse(whitelistRaw);
        }
    }

    private static SharedPreferences prefs() {
        Context c = appContext;
        return c == null ? null : c.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public static Context appContext() {
        return appContext;
    }

    public static boolean isSafeMode() {
        return safeMode;
    }

    public static void setSafeMode(boolean enabled) {
        safeMode = enabled;
        SharedPreferences sp = prefs();
        if (sp != null) sp.edit().putBoolean(KEY_SAFE_MODE, enabled).apply();
        XLog.i("cfg", "SAFE_MODE -> " + enabled);
    }

    public static boolean isForceOffline() {
        return forceOffline;
    }

    public static void setForceOffline(boolean enabled) {
        forceOffline = enabled;
        SharedPreferences sp = prefs();
        if (sp != null) sp.edit().putBoolean(KEY_FORCE_OFFLINE, enabled).apply();
        XLog.i("cfg", "FORCE_OFFLINE -> " + enabled);
    }

    public static boolean isShowCompleted() {
        return showCompleted;
    }

    public static void setShowCompleted(boolean enabled) {
        showCompleted = enabled;
        SharedPreferences sp = prefs();
        if (sp != null) sp.edit().putBoolean(KEY_SHOW_COMPLETED, enabled).apply();
        XLog.i("cfg", "SHOW_COMPLETED -> " + enabled);
    }

    public static boolean isShowHiddenApps() {
        return showHiddenApps;
    }

    public static void setShowHiddenApps(boolean enabled) {
        showHiddenApps = enabled;
        SharedPreferences sp = prefs();
        if (sp != null) sp.edit().putBoolean(KEY_SHOW_HIDDEN_APPS, enabled).apply();
        XLog.i("cfg", "SHOW_HIDDEN_APPS -> " + enabled);
    }

    public static int getNightMode() {
        return nightMode;
    }

    public static void setNightMode(int mode) {
        int clamped = (mode == NIGHT_MODE_AUTO || mode == NIGHT_MODE_ON) ? mode : NIGHT_MODE_OFF;
        nightMode = clamped;
        SharedPreferences sp = prefs();
        if (sp != null) sp.edit().putInt(KEY_NIGHT_MODE, clamped).apply();
        XLog.i("cfg", "NIGHT_MODE -> " + clamped);
    }

    public static String nightModeLabel() {
        if (nightMode == NIGHT_MODE_ON) return "始终开启";
        if (nightMode == NIGHT_MODE_AUTO) return "跟随系统";
        return "关闭";
    }

    public static boolean isRandomCapNow() {
        return randomCapNow;
    }

    public static void setRandomCapNow(boolean enabled) {
        randomCapNow = enabled;
        SharedPreferences sp = prefs();
        if (sp != null) sp.edit().putBoolean(KEY_RANDOM_CAP_NOW, enabled).apply();
        XLog.i("cfg", "RANDOM_CAP_NOW -> " + enabled);
    }

    public static boolean isRandomLockServerStart() {
        return randomLockServerStart;
    }

    public static void setRandomLockServerStart(boolean enabled) {
        randomLockServerStart = enabled;
        SharedPreferences sp = prefs();
        if (sp != null) sp.edit().putBoolean(KEY_RANDOM_LOCK_SERVER_START, enabled).apply();
        XLog.i("cfg", "RANDOM_LOCK_SERVER_START -> " + enabled);
    }

    public static boolean isRandomAutoComplete() {
        return randomAutoComplete;
    }

    public static void setRandomAutoComplete(boolean enabled) {
        randomAutoComplete = enabled;
        SharedPreferences sp = prefs();
        if (sp != null) sp.edit().putBoolean(KEY_RANDOM_AUTO_COMPLETE, enabled).apply();
        XLog.i("cfg", "RANDOM_AUTO_COMPLETE -> " + enabled);
    }

    public static long getLastAppliedEndMs() {
        return lastAppliedEndMs;
    }

    public static void setLastAppliedEndMs(long millis) {
        if (millis <= 0L) return;
        lastAppliedEndMs = millis;
        SharedPreferences sp = prefs();
        if (sp != null) sp.edit().putLong(KEY_LAST_APPLIED_END_MS, millis).apply();
    }

    public static String getDefaultImei() {
        return defaultImei == null ? "" : defaultImei;
    }

    public static void setDefaultImei(String imei) {
        String clean = imei == null ? "" : imei.trim();
        defaultImei = clean;
        SharedPreferences sp = prefs();
        if (sp != null) sp.edit().putString(KEY_DEFAULT_IMEI, clean).apply();
    }

    public static String getAreaImei(String tableNo, String areaId) {
        if (tableNo == null || areaId == null) return "";
        SharedPreferences sp = prefs();
        if (sp == null) return "";
        return sp.getString(PREFIX_AREA_IMEI + tableNo + "|" + areaId, "");
    }

    public static void setAreaImei(String tableNo, String areaId, String imei) {
        if (tableNo == null || areaId == null) return;
        SharedPreferences sp = prefs();
        if (sp == null) return;
        String key = PREFIX_AREA_IMEI + tableNo + "|" + areaId;
        String clean = imei == null ? "" : imei.trim();
        if (clean.isEmpty()) {
            sp.edit().remove(key).apply();
        } else {
            sp.edit().putString(key, clean).apply();
        }
    }

    public static String getWorkImei(String tableNo, String workId) {
        if (tableNo == null || workId == null) return "";
        SharedPreferences sp = prefs();
        if (sp == null) return "";
        return sp.getString(PREFIX_WORK_IMEI + tableNo + "|" + workId, "");
    }

    public static void setWorkImei(String tableNo, String workId, String imei) {
        if (tableNo == null || workId == null) return;
        SharedPreferences sp = prefs();
        if (sp == null) return;
        String key = PREFIX_WORK_IMEI + tableNo + "|" + workId;
        String clean = imei == null ? "" : imei.trim();
        if (clean.isEmpty()) {
            sp.edit().remove(key).apply();
        } else {
            sp.edit().putString(key, clean).apply();
        }
    }

    public static String getWhitelistRaw() {
        return whitelistRaw == null ? "" : whitelistRaw;
    }

    public static Set<String> getWhitelistCodes() {
        return whitelistSet == null ? Collections.emptySet() : whitelistSet;
    }

    public static List<String> getWhitelistList() {
        return WhitelistRules.toList(whitelistSet);
    }

    public static synchronized void setWhitelistRaw(String raw) {
        Set<String> next = WhitelistRules.parse(raw);
        persistWhitelist(next);
    }

    /** 追加添加一个或多个工号到白名单（去重保序，留空输入不改动现有名单）。 */
    public static synchronized int addWhitelistEntries(String rawInput) {
        Set<String> incoming = WhitelistRules.parse(rawInput);
        if (incoming.isEmpty()) return 0;
        int before = whitelistSet == null ? 0 : whitelistSet.size();
        Set<String> merged = WhitelistRules.merge(whitelistSet, rawInput);
        persistWhitelist(merged);
        return Math.max(0, merged.size() - before);
    }

    /** 从白名单中移除单个工号。 */
    public static synchronized boolean removeWhitelistCode(String code) {
        if (whitelistSet == null || whitelistSet.isEmpty()) return false;
        int before = whitelistSet.size();
        Set<String> next = WhitelistRules.remove(whitelistSet, code);
        if (next.size() == before) return false;
        persistWhitelist(next);
        return true;
    }

    /** 清空全部白名单。 */
    public static synchronized void clearWhitelist() {
        persistWhitelist(Collections.<String>emptySet());
    }

    private static void persistWhitelist(Set<String> next) {
        whitelistSet = next == null ? Collections.<String>emptySet() : next;
        whitelistRaw = WhitelistRules.serialize(whitelistSet);
        SharedPreferences sp = prefs();
        if (sp != null) sp.edit().putString(KEY_WHITELIST_RAW, whitelistRaw).apply();
        XLog.i("cfg", "WHITELIST updated, count=" + whitelistSet.size());
    }

    /**
     * 动态判断当前登录用户工号是否在功能白名单中。
     * 严格白名单模式：未配置任何工号或账号未命中时返回 false，所有模块功能与界面均不生效。
     */
    public static boolean isCurrentUserWhitelisted(ClassLoader cl) {
        Set<String> allowed = whitelistSet;
        if (allowed == null || allowed.isEmpty()) return false;
        if (WhitelistRules.isWildcardAll(allowed)) return true;
        ClassLoader loader = cl;
        if (loader == null) {
            Context c = appContext;
            loader = c == null ? null : c.getClassLoader();
        }
        if (loader == null) return false;
        try {
            Class<?> appCls = XposedHelpers.findClass(PatrolBridge.CLS_APP, loader);
            Object acc = XposedHelpers.callStaticMethod(appCls, "getAccountInfo");
            if (acc == null) return false;
            String staffCode = readAccountString(acc, "getStaffCode", "staffCode");
            String userName = readAccountString(acc, "getUserName", "userName");
            return WhitelistRules.isAllowed(allowed, staffCode, userName);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String readAccountString(Object acc, String getter, String field) {
        try {
            Object v = XposedHelpers.callMethod(acc, getter);
            if (v != null) return String.valueOf(v);
        } catch (Throwable ignored) {}
        try {
            Object v = XposedHelpers.getObjectField(acc, field);
            if (v != null) return String.valueOf(v);
        } catch (Throwable ignored) {}
        return "";
    }

    /**
     * 按优先级解析最终上传 IMEI：巡检项单独设置 > 巡检点设置 > 全局默认设置 > 空串（走原版逻辑）。
     */
    public static String resolveImei(String tableNo, String areaId, String workId) {
        String w = getWorkImei(tableNo, workId);
        if (!w.isEmpty()) return w;
        String a = getAreaImei(tableNo, areaId);
        if (!a.isEmpty()) return a;
        return getDefaultImei();
    }

    /** 读取指定巡检路线持久化保存的巡检点顺序键列表。 */
    public static List<String> getRouteAreaOrder(String routeName) {
        String key = RouteOrderRules.normalizeRouteKey(routeName);
        if (key.isEmpty()) return Collections.emptyList();
        SharedPreferences sp = prefs();
        if (sp == null) return Collections.emptyList();
        String raw = sp.getString(PREFIX_ROUTE_ORDER + key, "");
        return RouteOrderRules.parseKeys(raw);
    }

    /** 保存或清除指定巡检路线的持久化巡检点顺序（传入 null/空列表表示恢复默认顺序）。 */
    public static void setRouteAreaOrder(String routeName, List<String> orderedKeys) {
        String key = RouteOrderRules.normalizeRouteKey(routeName);
        if (key.isEmpty()) return;
        SharedPreferences sp = prefs();
        if (sp == null) return;
        String prefKey = PREFIX_ROUTE_ORDER + key;
        if (orderedKeys == null || orderedKeys.isEmpty()) {
            sp.edit().remove(prefKey).apply();
            XLog.i("cfg", "ROUTE_ORDER cleared for " + key);
        } else {
            sp.edit().putString(prefKey, RouteOrderRules.serializeKeys(orderedKeys)).apply();
            XLog.i("cfg", "ROUTE_ORDER saved for " + key + " (" + orderedKeys.size() + " pts)");
        }
    }
}
