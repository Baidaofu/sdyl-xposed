package com.sdyl.xposed;

import android.text.TextUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 白名单专属隐藏功能入口：
 * 1. 在「更多（HomeEditActivity）」与「编辑首页（HomeEditOpenActivity）」中展示两类被隐藏入口：
 *    - 「已隐藏菜单」：服务端已下发到 APP_ENTITY 但标记 IS_HIDDEN=1 且可启动的功能
 *    - 「内置隐藏模块」：客户端 APK 已注册到 RouterManager 但未下发菜单的原生功能（如视频监控 SES_VMonitor）
 * 2. 支持在「编辑首页」中将隐藏入口/内置模块置顶到首页（HomeFragment），并在重进首页时保持显示。
 * 3. 不修改本地 SQLite 数据库 APP_ENTITY，非白名单用户与关闭开关时完全恢复原版行为。
 * 4. 跳过内置合成入口的点击埋点上报（AppClickPresenter.operateRecord），减少无意义请求。
 */
public final class HiddenAppsHook {
    private static final String CLS_HOME_EDIT = "com.supcon.mes.home.ui.HomeEditActivity";
    private static final String CLS_HOME_EDIT_OPEN = "com.supcon.mes.home.ui.HomeEditOpenActivity";
    private static final String CLS_HOME_FRAGMENT = "com.supcon.mes.home.ui.fragment.HomeFragment";
    private static final String CLS_HOME_EDIT_PRESENTER = "com.supcon.mes.home.presenter.HomeEditPresenter";
    private static final String CLS_APP_CLICK_PRESENTER = "com.supcon.mes.home.presenter.AppClickPresenter";
    private static final String CLS_APP_EDIT_HELPER = "com.supcon.mes.home.util.AppEditHelper";
    private static final String CLS_APP_ENTITY = "com.supcon.mes.middleware.model.bean.AppEntity";
    private static final String CLS_SYSTEM_CODE = "com.supcon.mes.middleware.model.bean.SystemCodeEntity";
    private static final String CLS_COMMON_LIST = "com.supcon.mes.middleware.model.bean.CommonBAPListEntity";
    private static final String CLS_ROUTER_MANAGER = "com.supcon.common.com_router.util.RouterManager";

    private static final String APP_TYPE_NORMAL = "base_AppType/02";
    private static final String APP_CODE_MORE = "MORE";
    private static final int MAX_HOME_PINNED = 11;

    private HiddenAppsHook() {}

    public static void install(final ClassLoader cl) {
        hookHomeEditActivity(cl);
        hookHomeEditOpenActivity(cl);
        hookPinnedMyApps(cl);
        hookHomeEditPresenter(cl);
        hookOperateRecord(cl);
        XLog.i("hidden", "隐藏功能入口 hook 已安装");
    }

    private static boolean isActive(ClassLoader cl) {
        return ModuleConfig.isCurrentUserWhitelisted(cl) && ModuleConfig.isShowHiddenApps();
    }

    private static void hookHomeEditActivity(final ClassLoader cl) {
        Class<?> cls = XposedHelpers.findClass(CLS_HOME_EDIT, cl);
        XposedBridge.hookAllMethods(cls, "getAllAppsSuccess", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    if (!isActive(cl)) return;
                    if (p.args == null || p.args.length == 0 || p.args[0] == null) return;
                    List<Object> list = getResultList(p.args[0]);
                    if (list == null) {
                        list = new ArrayList<>();
                        XposedHelpers.setObjectField(p.args[0], "result", list);
                    }
                    int added = appendHiddenEntries(cl, list, null);
                    if (added > 0) {
                        XLog.i("hidden", "HomeEditActivity 注入隐藏入口 " + added + " 项");
                    }
                } catch (Throwable t) {
                    XLog.e("hidden", "HomeEditActivity.getAllAppsSuccess hook failed", t);
                }
            }
        });

        XposedBridge.hookAllMethods(cls, "getAllAppsFailed", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    if (!isActive(cl)) return;
                    List<Object> extra = new ArrayList<>();
                    int added = appendHiddenEntries(cl, extra, null);
                    if (added > 0) {
                        Object entity = newCommonListEntity(cl, extra);
                        if (entity != null) {
                            XposedHelpers.callMethod(p.thisObject, "getAllAppsSuccess", entity);
                            p.setResult(null);
                        }
                    }
                } catch (Throwable t) {
                    XLog.e("hidden", "HomeEditActivity.getAllAppsFailed hook failed", t);
                }
            }
        });
    }

    private static void hookHomeEditOpenActivity(final ClassLoader cl) {
        Class<?> cls = XposedHelpers.findClass(CLS_HOME_EDIT_OPEN, cl);
        XposedBridge.hookAllMethods(cls, "getAllOtherAppsSuccess", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    if (!isActive(cl)) return;
                    if (p.args == null || p.args.length == 0 || p.args[0] == null) return;
                    List<Object> list = getResultList(p.args[0]);
                    if (list == null) {
                        list = new ArrayList<>();
                        XposedHelpers.setObjectField(p.args[0], "result", list);
                    }
                    Set<String> pinned = collectPinnedCodes(cl, p.thisObject);
                    int added = appendHiddenEntries(cl, list, pinned);
                    if (added > 0) {
                        XLog.i("hidden", "HomeEditOpenActivity(success) 注入隐藏入口 " + added + " 项");
                    }
                } catch (Throwable t) {
                    XLog.e("hidden", "HomeEditOpenActivity.getAllOtherAppsSuccess hook failed", t);
                }
            }
        });

        XposedBridge.hookAllMethods(cls, "getAllOtherAppsFailed", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    if (!isActive(cl)) return;
                    Set<String> pinned = collectPinnedCodes(cl, p.thisObject);
                    List<Object> extra = new ArrayList<>();
                    int added = appendHiddenEntries(cl, extra, pinned);
                    if (added > 0) {
                        Object entity = newCommonListEntity(cl, extra);
                        if (entity != null) {
                            XLog.i("hidden", "HomeEditOpenActivity(empty->injected) 注入隐藏入口 " + added + " 项");
                            XposedHelpers.callMethod(p.thisObject, "getAllOtherAppsSuccess", entity);
                            p.setResult(null);
                        }
                    }
                } catch (Throwable t) {
                    XLog.e("hidden", "HomeEditOpenActivity.getAllOtherAppsFailed hook failed", t);
                }
            }
        });
    }

    /**
     * 恢复用户在「编辑首页」中置顶的隐藏/内置入口（原版 getMyApps 仅查 IsHidden=false 的数据库行）。
     */
    private static void hookPinnedMyApps(final ClassLoader cl) {
        String[] targets = {CLS_HOME_FRAGMENT, CLS_HOME_EDIT, CLS_HOME_EDIT_OPEN};
        for (String name : targets) {
            try {
                Class<?> cls = XposedHelpers.findClass(name, cl);
                final boolean keepMore = CLS_HOME_FRAGMENT.equals(name);
                XposedBridge.hookAllMethods(cls, "getMyAppsSuccess", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        try {
                            if (!isActive(cl)) return;
                            if (p.args == null || p.args.length == 0 || p.args[0] == null) return;
                            mergePinnedFromPreference(cl, p.args[0], keepMore);
                        } catch (Throwable t) {
                            XLog.e("hidden", "mergePinnedFromPreference failed in " + name, t);
                        }
                    }
                });
            } catch (Throwable t) {
                XLog.e("hidden", "hook getMyAppsSuccess failed for " + name, t);
            }
        }
    }

    /**
     * 确保保存置顶列表时每个 AppEntity 的 appType.ip 与当前服务端 IP 一致，
     * 避免将隐藏/内置模块拖到第 1 位后 AppEditHelper.hasEdit() 误判为 false。
     */
    private static void hookHomeEditPresenter(final ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClass(CLS_HOME_EDIT_PRESENTER, cl);
            XposedBridge.hookAllMethods(cls, "updateMymodule", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (!isActive(cl)) return;
                        if (p.args == null || p.args.length == 0 || !(p.args[0] instanceof List)) return;
                        String ip = currentHostIp(cl);
                        @SuppressWarnings("unchecked")
                        List<Object> list = (List<Object>) p.args[0];
                        for (Object app : list) {
                            if (app == null) continue;
                            ensureAppTypeIp(cl, app, ip);
                        }
                    } catch (Throwable t) {
                        XLog.e("hidden", "updateMymodule ip sync failed", t);
                    }
                }
            });
        } catch (Throwable t) {
            XLog.e("hidden", "hook HomeEditPresenter failed", t);
        }
    }

    /**
     * 对合成的客户端内置模块（非服务端下发菜单）跳过点击统计上报，避免发送无效埋点。
     */
    private static void hookOperateRecord(final ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClass(CLS_APP_CLICK_PRESENTER, cl);
            XposedBridge.hookAllMethods(cls, "operateRecord", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (!isActive(cl)) return;
                        if (p.args == null || p.args.length == 0 || !(p.args[0] instanceof Map)) return;
                        @SuppressWarnings("unchecked")
                        Map<String, Object> map = (Map<String, Object>) p.args[0];
                        Object codeObj = map.get("menuCode");
                        String code = codeObj == null ? "" : String.valueOf(codeObj);
                        if (HiddenAppCatalog.isBuiltinCode(code) && !existsInDb(cl, code)) {
                            p.setResult(null);
                        }
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable t) {
            XLog.e("hidden", "hook AppClickPresenter failed", t);
        }
    }

    private static void mergePinnedFromPreference(ClassLoader cl, Object commonListEntity, boolean keepMore) {
        Class<?> helperCls = XposedHelpers.findClass(CLS_APP_EDIT_HELPER, cl);
        boolean hasEdit = Boolean.TRUE.equals(XposedHelpers.callStaticMethod(helperCls, "hasEdit"));
        if (!hasEdit) return;
        @SuppressWarnings("unchecked")
        List<Object> prefList = (List<Object>) XposedHelpers.callStaticMethod(helperCls, "getListFromPreference");
        if (prefList == null || prefList.isEmpty()) return;

        List<Object> current = getResultList(commonListEntity);
        if (current == null) return;

        Object moreItem = null;
        Map<String, Object> visibleByKey = new HashMap<>();
        Map<String, Object> visibleByCode = new HashMap<>();
        for (Object item : current) {
            if (item == null) continue;
            String code = safeStr(XposedHelpers.callMethod(item, "getCode"));
            if (isMoreCode(code)) {
                moreItem = item;
            } else if (!code.isEmpty()) {
                visibleByKey.put(itemIdentityKey(item), item);
                String normCode = HiddenAppCatalog.normalize(code);
                if (!visibleByCode.containsKey(normCode)) {
                    visibleByCode.put(normCode, item);
                }
            }
        }

        // 检查偏好中是否包含隐藏/内置项；若全部在可见列表中则不动原结果
        boolean needsMerge = false;
        for (Object pref : prefList) {
            if (pref == null) continue;
            String code = safeStr(XposedHelpers.callMethod(pref, "getCode"));
            String normCode = HiddenAppCatalog.normalize(code);
            if (!normCode.isEmpty() && !isMoreCode(normCode)
                    && !visibleByKey.containsKey(itemIdentityKey(pref))
                    && !visibleByCode.containsKey(normCode)) {
                needsMerge = true;
                break;
            }
        }
        if (!needsMerge) return;

        Map<String, Object> hiddenPoolByKey = new HashMap<>();
        Map<String, Object> hiddenPoolByCode = new HashMap<>();
        for (Object dbRow : loadAllDbApps(cl)) {
            if (dbRow == null) continue;
            if (!Boolean.TRUE.equals(XposedHelpers.callMethod(dbRow, "getIsHidden"))) {
                hiddenPoolByKey.put(itemIdentityKey(dbRow), dbRow);
            }
        }
        List<Object> allHidden = new ArrayList<>();
        appendHiddenEntries(cl, allHidden, null);
        for (Object item : allHidden) {
            if (item == null) continue;
            hiddenPoolByKey.put(itemIdentityKey(item), item);
            String normCode = HiddenAppCatalog.normalize(safeStr(XposedHelpers.callMethod(item, "getCode")));
            if (!normCode.isEmpty() && !hiddenPoolByCode.containsKey(normCode)) {
                hiddenPoolByCode.put(normCode, item);
            }
        }

        List<Object> merged = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Object pref : prefList) {
            if (pref == null || merged.size() >= MAX_HOME_PINNED) break;
            String code = safeStr(XposedHelpers.callMethod(pref, "getCode"));
            String normCode = HiddenAppCatalog.normalize(code);
            if (normCode.isEmpty() || isMoreCode(normCode)) continue;
            String idKey = itemIdentityKey(pref);
            if (!seen.add(idKey)) continue;

            Object resolved = visibleByKey.get(idKey);
            if (resolved == null) resolved = hiddenPoolByKey.get(idKey);
            if (resolved == null) resolved = visibleByCode.get(normCode);
            if (resolved == null) resolved = hiddenPoolByCode.get(normCode);
            if (resolved != null) {
                merged.add(resolved);
            }
        }
        if (merged.isEmpty()) return;
        if (keepMore && moreItem != null) {
            merged.add(moreItem);
        }
        current.clear();
        current.addAll(merged);
    }

    private static String itemIdentityKey(Object appEntity) {
        try {
            Object id = XposedHelpers.callMethod(appEntity, "getId");
            if (id != null) return "id:" + id;
        } catch (Throwable ignored) {}
        String code = HiddenAppCatalog.normalize(safeStr(XposedHelpers.callMethod(appEntity, "getCode")));
        String name = safeStr(XposedHelpers.callMethod(appEntity, "getName"));
        return "cn:" + code + "|" + name;
    }

    private static Set<String> collectPinnedCodes(ClassLoader cl, Object editOpenActivity) {
        Set<String> pinned = new HashSet<>();
        try {
            Object myListObj = XposedHelpers.getObjectField(editOpenActivity, "myModuleList");
            if (myListObj instanceof List) {
                for (Object item : (List<?>) myListObj) {
                    addCodeAndRouter(pinned, item);
                }
            }
        } catch (Throwable ignored) {}

        try {
            Class<?> helperCls = XposedHelpers.findClass(CLS_APP_EDIT_HELPER, cl);
            boolean hasEdit = Boolean.TRUE.equals(XposedHelpers.callStaticMethod(helperCls, "hasEdit"));
            if (hasEdit) {
                @SuppressWarnings("unchecked")
                List<Object> prefList = (List<Object>) XposedHelpers.callStaticMethod(helperCls, "getListFromPreference");
                if (prefList != null) {
                    for (Object item : prefList) {
                        addCodeAndRouter(pinned, item);
                    }
                }
            }
        } catch (Throwable ignored) {}
        return pinned;
    }

    private static int appendHiddenEntries(ClassLoader cl, List<Object> targetList, Set<String> excludeCodes) {
        Set<String> existing = new HashSet<>();
        if (excludeCodes != null) {
            for (String c : excludeCodes) {
                String n = HiddenAppCatalog.normalize(c);
                if (!n.isEmpty()) existing.add(n);
            }
        }
        for (Object item : targetList) {
            addCodeAndRouter(existing, item);
        }

        List<Object> dbAll = loadAllDbApps(cl);
        // 也要避开数据库里已可见但可能在其他分组/置顶的 code
        if (excludeCodes != null) {
            for (Object row : dbAll) {
                if (row == null) continue;
                Object isHid = XposedHelpers.callMethod(row, "getIsHidden");
                if (!Boolean.TRUE.equals(isHid)) {
                    addCodeAndRouter(existing, row);
                }
            }
        }

        int added = 0;
        String ip = currentHostIp(cl);

        // Layer 1: 服务端下发但 IS_HIDDEN=1 的菜单（创建游离副本，不污染数据库）
        List<Object> serverHidden = new ArrayList<>();
        int hiddenIdx = 0;
        for (Object row : dbAll) {
            if (row == null) continue;
            Object isHid = XposedHelpers.callMethod(row, "getIsHidden");
            if (!Boolean.TRUE.equals(isHid)) continue;

            String code = safeStr(XposedHelpers.callMethod(row, "getCode"));
            String normCode = HiddenAppCatalog.normalize(code);
            if (normCode.isEmpty() || isMoreCode(normCode) || existing.contains(normCode)) continue;

            Object clone = cloneAppEntity(cl, row, HiddenAppCatalog.GROUP_SERVER_HIDDEN,
                    HiddenAppCatalog.SORT_SERVER_HIDDEN_BASE + hiddenIdx, ip);
            if (clone == null) continue;

            // 先由原版 moduleCorresponding 补全缺失的 router/appType/iconResId
            applyModuleCorresponding(cl, clone);
            // 恢复可能被原版覆盖的分组与隐藏标记
            XposedHelpers.callMethod(clone, "setIsHidden", Boolean.FALSE);
            XposedHelpers.callMethod(clone, "setPowerFlag", Boolean.TRUE);
            XposedHelpers.callMethod(clone, "setModule", HiddenAppCatalog.GROUP_SERVER_HIDDEN);
            XposedHelpers.callMethod(clone, "setModuleCategory", HiddenAppCatalog.GROUP_SERVER_HIDDEN);
            ensureAppTypeIp(cl, clone, ip);

            String router = safeStr(XposedHelpers.callMethod(clone, "getRouter"));
            String url = safeStr(XposedHelpers.callMethod(clone, "getUrl"));
            boolean isNative = isNativeAppType(clone);
            boolean hasRoute = isRouteRegistered(cl, router);
            if (!HiddenAppCatalog.isLaunchable(isNative, hasRoute, url)) {
                XLog.i("hidden", "skip unlaunchable hidden app: " + code + " (router=" + router + ")");
                continue;
            }

            serverHidden.add(clone);
            existing.add(normCode);
            if (!router.isEmpty() && !"web".equalsIgnoreCase(router)) {
                existing.add(HiddenAppCatalog.normalize(router));
            }
            hiddenIdx++;
        }

        targetList.addAll(serverHidden);
        added += serverHidden.size();

        // Layer 2: 客户端 APK 已注册到 RouterManager 的内置隐藏原生模块（视频监控排首位）
        Set<String> registered = new HashSet<>();
        for (HiddenAppCatalog.BuiltinSpec spec : HiddenAppCatalog.allBuiltins()) {
            if (isRouteRegistered(cl, spec.code)) {
                registered.add(spec.code);
            }
        }
        List<HiddenAppCatalog.BuiltinSpec> missingBuiltins =
                HiddenAppCatalog.selectMissingBuiltins(existing, registered);

        List<Object> builtInEntities = new ArrayList<>();
        for (HiddenAppCatalog.BuiltinSpec spec : missingBuiltins) {
            Object entity = createBuiltinAppEntity(cl, spec, ip);
            if (entity != null) {
                builtInEntities.add(entity);
            }
        }
        if (!builtInEntities.isEmpty()) {
            applyModuleCorrespondingList(cl, builtInEntities);
            for (int i = 0; i < builtInEntities.size(); i++) {
                Object entity = builtInEntities.get(i);
                HiddenAppCatalog.BuiltinSpec spec = missingBuiltins.get(i);
                XposedHelpers.callMethod(entity, "setIsHidden", Boolean.FALSE);
                XposedHelpers.callMethod(entity, "setPowerFlag", Boolean.TRUE);
                XposedHelpers.callMethod(entity, "setModule", HiddenAppCatalog.GROUP_BUILTIN);
                XposedHelpers.callMethod(entity, "setModuleCategory", HiddenAppCatalog.GROUP_BUILTIN);
                XposedHelpers.callMethod(entity, "setSort", spec.sortOrder);
                ensureAppTypeIp(cl, entity, ip);
            }
            targetList.addAll(builtInEntities);
            added += builtInEntities.size();
        }
        return added;
    }

    private static Object cloneAppEntity(ClassLoader cl, Object src, String groupName, int sortOrder, String ip) {
        try {
            Class<?> appCls = XposedHelpers.findClass(CLS_APP_ENTITY, cl);
            Object dst = appCls.newInstance();
            XposedHelpers.callMethod(dst, "setId", XposedHelpers.callMethod(src, "getId"));
            XposedHelpers.callMethod(dst, "setCode", XposedHelpers.callMethod(src, "getCode"));
            XposedHelpers.callMethod(dst, "setName", XposedHelpers.callMethod(src, "getName"));
            XposedHelpers.callMethod(dst, "setAppIcon", XposedHelpers.callMethod(src, "getAppIcon"));
            XposedHelpers.callMethod(dst, "setAppTypeKey", XposedHelpers.callMethod(src, "getAppTypeKey"));
            XposedHelpers.callMethod(dst, "setClassX", XposedHelpers.callMethod(src, "getClassX"));
            XposedHelpers.callMethod(dst, "setDescription", XposedHelpers.callMethod(src, "getDescription"));
            XposedHelpers.callMethod(dst, "setMenuName", XposedHelpers.callMethod(src, "getMenuName"));
            XposedHelpers.callMethod(dst, "setMenuCode", XposedHelpers.callMethod(src, "getMenuCode"));
            XposedHelpers.callMethod(dst, "setUrl", XposedHelpers.callMethod(src, "getUrl"));
            XposedHelpers.callMethod(dst, "setIconResId", XposedHelpers.callMethod(src, "getIconResId"));
            XposedHelpers.callMethod(dst, "setIconUrl", XposedHelpers.callMethod(src, "getIconUrl"));
            XposedHelpers.callMethod(dst, "setRouter", XposedHelpers.callMethod(src, "getRouter"));
            XposedHelpers.callMethod(dst, "setScreenTypeKey", XposedHelpers.callMethod(src, "getScreenTypeKey"));
            XposedHelpers.callMethod(dst, "setScreenType", XposedHelpers.callMethod(src, "getScreenType"));
            XposedHelpers.callMethod(dst, "setIsCustom", XposedHelpers.callMethod(src, "getIsCustom"));
            XposedHelpers.callMethod(dst, "setShowDevice", XposedHelpers.callMethod(src, "getShowDevice"));
            XposedHelpers.callMethod(dst, "setIsOpen", Boolean.TRUE);
            XposedHelpers.callMethod(dst, "setValid", Boolean.TRUE);
            XposedHelpers.callMethod(dst, "setIsHidden", Boolean.FALSE);
            XposedHelpers.callMethod(dst, "setPowerFlag", Boolean.TRUE);
            XposedHelpers.callMethod(dst, "setMySort", 0);
            XposedHelpers.callMethod(dst, "setSort", sortOrder);
            XposedHelpers.callMethod(dst, "setModule", groupName);
            XposedHelpers.callMethod(dst, "setModuleCategory", groupName);

            Object srcType = XposedHelpers.callMethod(src, "getAppType");
            String typeKey = safeStr(XposedHelpers.callMethod(src, "getAppTypeKey"));
            Object dstType = cloneOrCreateSystemCode(cl, srcType, typeKey, ip);
            if (dstType != null) {
                XposedHelpers.callMethod(dst, "setAppType", dstType);
            }
            return dst;
        } catch (Throwable t) {
            XLog.e("hidden", "cloneAppEntity failed", t);
            return null;
        }
    }

    private static Object createBuiltinAppEntity(ClassLoader cl, HiddenAppCatalog.BuiltinSpec spec, String ip) {
        try {
            Class<?> appCls = XposedHelpers.findClass(CLS_APP_ENTITY, cl);
            Object app = appCls.newInstance();
            XposedHelpers.callMethod(app, "setId", Long.valueOf(spec.syntheticId));
            XposedHelpers.callMethod(app, "setCode", spec.code);
            XposedHelpers.callMethod(app, "setName", spec.name);
            XposedHelpers.callMethod(app, "setRouter", spec.code);
            XposedHelpers.callMethod(app, "setUrl", "");
            XposedHelpers.callMethod(app, "setAppTypeKey", APP_TYPE_NORMAL);
            Object type = cloneOrCreateSystemCode(cl, null, APP_TYPE_NORMAL, ip);
            if (type != null) {
                XposedHelpers.callMethod(app, "setAppType", type);
            }
            XposedHelpers.callMethod(app, "setIsHidden", Boolean.FALSE);
            XposedHelpers.callMethod(app, "setPowerFlag", Boolean.TRUE);
            XposedHelpers.callMethod(app, "setIsOpen", Boolean.TRUE);
            XposedHelpers.callMethod(app, "setValid", Boolean.TRUE);
            XposedHelpers.callMethod(app, "setMySort", 0);
            XposedHelpers.callMethod(app, "setSort", spec.sortOrder);
            XposedHelpers.callMethod(app, "setModule", HiddenAppCatalog.GROUP_BUILTIN);
            XposedHelpers.callMethod(app, "setModuleCategory", HiddenAppCatalog.GROUP_BUILTIN);
            return app;
        } catch (Throwable t) {
            XLog.e("hidden", "createBuiltinAppEntity failed for " + spec.code, t);
            return null;
        }
    }

    private static Object cloneOrCreateSystemCode(ClassLoader cl, Object src, String fallbackKey, String ip) {
        try {
            Class<?> scCls = XposedHelpers.findClass(CLS_SYSTEM_CODE, cl);
            Object sc = scCls.newInstance();
            String id = null;
            String key = null;
            if (src != null) {
                try { id = safeStr(XposedHelpers.getObjectField(src, "id")); } catch (Throwable ignored) {}
                try { key = safeStr(XposedHelpers.getObjectField(src, "key")); } catch (Throwable ignored) {}
            }
            if (TextUtils.isEmpty(id)) id = fallbackKey;
            if (TextUtils.isEmpty(key)) key = id;
            if (!TextUtils.isEmpty(id)) XposedHelpers.setObjectField(sc, "id", id);
            if (!TextUtils.isEmpty(key)) XposedHelpers.setObjectField(sc, "key", key);
            if (!TextUtils.isEmpty(ip)) {
                try { XposedHelpers.setObjectField(sc, "ip", ip); } catch (Throwable ignored) {}
            }
            return sc;
        } catch (Throwable t) {
            return src;
        }
    }

    private static void ensureAppTypeIp(ClassLoader cl, Object appEntity, String ip) {
        if (appEntity == null || TextUtils.isEmpty(ip)) return;
        try {
            Object type = XposedHelpers.callMethod(appEntity, "getAppType");
            if (type == null) {
                String typeKey = safeStr(XposedHelpers.callMethod(appEntity, "getAppTypeKey"));
                if (typeKey.isEmpty()) typeKey = APP_TYPE_NORMAL;
                type = cloneOrCreateSystemCode(cl, null, typeKey, ip);
                if (type != null) XposedHelpers.callMethod(appEntity, "setAppType", type);
            } else {
                XposedHelpers.setObjectField(type, "ip", ip);
            }
        } catch (Throwable ignored) {}
    }

    private static void applyModuleCorresponding(ClassLoader cl, Object appEntity) {
        List<Object> one = new ArrayList<>(1);
        one.add(appEntity);
        applyModuleCorrespondingList(cl, one);
    }

    private static void applyModuleCorrespondingList(ClassLoader cl, List<Object> list) {
        try {
            Class<?> helperCls = XposedHelpers.findClass(CLS_APP_EDIT_HELPER, cl);
            XposedHelpers.callStaticMethod(helperCls, "moduleCorresponding", list);
        } catch (Throwable t) {
            XLog.e("hidden", "AppEditHelper.moduleCorresponding failed", t);
        }
    }

    private static boolean isNativeAppType(Object appEntity) {
        try {
            Object type = XposedHelpers.callMethod(appEntity, "getAppType");
            if (type != null) {
                String id = safeStr(XposedHelpers.callMethod(type, "getId"));
                if (APP_TYPE_NORMAL.equalsIgnoreCase(id)) return true;
                String key = safeStr(XposedHelpers.callMethod(type, "getKey"));
                if (APP_TYPE_NORMAL.equalsIgnoreCase(key)) return true;
            }
            String typeKey = safeStr(XposedHelpers.callMethod(appEntity, "getAppTypeKey"));
            return APP_TYPE_NORMAL.equalsIgnoreCase(typeKey);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isRouteRegistered(ClassLoader cl, String router) {
        if (TextUtils.isEmpty(router)) return false;
        try {
            Class<?> rmCls = XposedHelpers.findClass(CLS_ROUTER_MANAGER, cl);
            Object rm = XposedHelpers.callStaticMethod(rmCls, "getInstance");
            if (rm == null) return false;
            return XposedHelpers.callMethod(rm, "getDestination", router) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean existsInDb(ClassLoader cl, String code) {
        String norm = HiddenAppCatalog.normalize(code);
        if (norm.isEmpty()) return false;
        for (Object row : loadAllDbApps(cl)) {
            if (row == null) continue;
            String c = HiddenAppCatalog.normalize(safeStr(XposedHelpers.callMethod(row, "getCode")));
            if (norm.equals(c)) return true;
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> loadAllDbApps(ClassLoader cl) {
        try {
            Class<?> appCls = XposedHelpers.findClass(PatrolBridge.CLS_APP, cl);
            Object dao = XposedHelpers.callStaticMethod(appCls, "dao");
            if (dao == null) return new ArrayList<>();
            Object appDao = XposedHelpers.callMethod(dao, "getAppEntityDao");
            if (appDao == null) return new ArrayList<>();
            List<Object> rows = (List<Object>) XposedHelpers.callMethod(appDao, "loadAll");
            return rows == null ? new ArrayList<Object>() : rows;
        } catch (Throwable t) {
            XLog.e("hidden", "loadAllDbApps failed", t);
            return new ArrayList<>();
        }
    }

    private static String currentHostIp(ClassLoader cl) {
        try {
            Class<?> appCls = XposedHelpers.findClass(PatrolBridge.CLS_APP, cl);
            return safeStr(XposedHelpers.callStaticMethod(appCls, "getIp"));
        } catch (Throwable ignored) {
            return "";
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Object> getResultList(Object commonListEntity) {
        try {
            Object r = XposedHelpers.getObjectField(commonListEntity, "result");
            if (r instanceof List) return (List<Object>) r;
        } catch (Throwable ignored) {}
        return null;
    }

    private static Object newCommonListEntity(ClassLoader cl, List<Object> items) {
        try {
            Class<?> cls = XposedHelpers.findClass(CLS_COMMON_LIST, cl);
            Object entity = cls.newInstance();
            XposedHelpers.setObjectField(entity, "result", items);
            return entity;
        } catch (Throwable t) {
            XLog.e("hidden", "newCommonListEntity failed", t);
            return null;
        }
    }

    private static void addCodeAndRouter(Set<String> out, Object appEntity) {
        if (appEntity == null) return;
        try {
            String code = HiddenAppCatalog.normalize(safeStr(XposedHelpers.callMethod(appEntity, "getCode")));
            if (!code.isEmpty()) out.add(code);
        } catch (Throwable ignored) {}
        try {
            String router = HiddenAppCatalog.normalize(safeStr(XposedHelpers.callMethod(appEntity, "getRouter")));
            if (!router.isEmpty() && !"web".equals(router)) out.add(router);
        } catch (Throwable ignored) {}
    }

    private static boolean isMoreCode(String code) {
        return APP_CODE_MORE.equalsIgnoreCase(code);
    }

    private static String safeStr(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }
}
