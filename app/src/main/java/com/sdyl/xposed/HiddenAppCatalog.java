package com.sdyl.xposed;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 纯 Java 隐藏功能入口目录与去重规则（不依赖 Android / Xposed，可直接跑 JVM 单元测试）。
 *
 * 两层隐藏入口：
 * 1. 服务端下发但标记 IS_HIDDEN=1 的菜单（归入 GROUP_SERVER_HIDDEN）
 * 2. 客户端 APK 已内置注册到 RouterManager、但服务端菜单未下发的原生模块（归入 GROUP_BUILTIN，视频监控排第一）
 */
public final class HiddenAppCatalog {
    public static final String GROUP_SERVER_HIDDEN = "已隐藏菜单";
    public static final String GROUP_BUILTIN = "内置隐藏模块";
    public static final long SYNTHETIC_ID_BASE = -90000L;
    public static final int SORT_SERVER_HIDDEN_BASE = 91000;
    public static final int SORT_BUILTIN_BASE = 92000;

    public static final class BuiltinSpec {
        public final String code;
        public final String name;
        public final String[] aliases;
        public final long syntheticId;
        public final int sortOrder;

        BuiltinSpec(String code, String name, String[] aliases, long syntheticId, int sortOrder) {
            this.code = code;
            this.name = name;
            this.aliases = aliases == null ? new String[0] : aliases;
            this.syntheticId = syntheticId;
            this.sortOrder = sortOrder;
        }
    }

    private static final List<BuiltinSpec> BUILTINS;
    private static final Map<String, BuiltinSpec> BY_CODE_LOWER;

    static {
        List<BuiltinSpec> list = new ArrayList<>();
        add(list, "SES_VMonitor", "视频监控");
        add(list, "SES_ProcessMonitor", "工艺流程图", "COM_Flowsheet");
        add(list, "POSITIONING", "人员定位(原生)");
        add(list, "SES_SafetyCheck", "安全检查");
        add(list, "SES_Unsafe", "隐患管理");
        add(list, "WTS_TicketManage", "作业票管理");
        add(list, "WTS_ALARM", "作业票报警");
        add(list, "WAPS_TicketReserve", "作业预约");
        add(list, "SES_EMCommand", "应急指挥");
        add(list, "SES_EMDrill", "应急演练");
        add(list, "EAM_EA", "设备档案");
        add(list, "EAM_Orders", "维修工单");
        add(list, "EAM_OperationRecord", "运行记录");
        add(list, "EAM_RUNNING_STATE_CHANGE", "启停机记录");
        add(list, "EAM_Inventory", "备件盘点");
        add(list, "EAM_LubMonitor", "润滑预警");
        add(list, "EMS_MobileMeterRead", "移动抄表");
        add(list, "ATTENDANCE", "移动考勤");
        add(list, "EAM_PowerCut", "停电申请");
        add(list, "EAM_PowerTrans", "送电申请");
        add(list, "ONLINE_PATROL_MANAGE", "在线巡检");
        add(list, "COM_DataManage", "数据管理");
        BUILTINS = Collections.unmodifiableList(list);

        Map<String, BuiltinSpec> map = new LinkedHashMap<>();
        for (BuiltinSpec s : BUILTINS) {
            map.put(normalize(s.code), s);
        }
        BY_CODE_LOWER = Collections.unmodifiableMap(map);
    }

    private HiddenAppCatalog() {}

    private static void add(List<BuiltinSpec> list, String code, String name, String... aliases) {
        int idx = list.size();
        list.add(new BuiltinSpec(
                code,
                name,
                aliases,
                SYNTHETIC_ID_BASE - idx - 1L,
                SORT_BUILTIN_BASE + idx));
    }

    public static List<BuiltinSpec> allBuiltins() {
        return BUILTINS;
    }

    public static BuiltinSpec findBuiltin(String code) {
        if (code == null) return null;
        return BY_CODE_LOWER.get(normalize(code));
    }

    public static boolean isBuiltinCode(String code) {
        return findBuiltin(code) != null;
    }

    public static String normalize(String code) {
        return code == null ? "" : code.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 过滤出未与已有菜单冲突、且在客户端 RouterManager 已注册的内置隐藏模块列表。
     *
     * @param existingCodes 已有可见菜单 / 服务端隐藏菜单 / 已置顶菜单的 code 与 router 集合
     * @param registeredRoutes 客户端 RouterManager 中可解析的 route 集合（若为 null 则不做路由过滤）
     */
    public static List<BuiltinSpec> selectMissingBuiltins(
            Set<String> existingCodes,
            Set<String> registeredRoutes
    ) {
        Set<String> normExisting = new HashSet<>();
        if (existingCodes != null) {
            for (String c : existingCodes) {
                String n = normalize(c);
                if (!n.isEmpty()) normExisting.add(n);
            }
        }
        Set<String> normRoutes = null;
        if (registeredRoutes != null) {
            normRoutes = new HashSet<>();
            for (String r : registeredRoutes) {
                String n = normalize(r);
                if (!n.isEmpty()) normRoutes.add(n);
            }
        }

        List<BuiltinSpec> out = new ArrayList<>();
        for (BuiltinSpec spec : BUILTINS) {
            String key = normalize(spec.code);
            if (normExisting.contains(key)) continue;
            boolean aliasHit = false;
            for (String alias : spec.aliases) {
                if (normExisting.contains(normalize(alias))) {
                    aliasHit = true;
                    break;
                }
            }
            if (aliasHit) continue;
            if (normRoutes != null && !normRoutes.contains(key)) continue;
            out.add(spec);
            normExisting.add(key);
        }
        return out;
    }

    /**
     * 判断某个 AppEntity 描述是否可启动：
     * - 原生模块（base_AppType/02）：必须具备已注册的 router
     * - H5 / 其他模块：必须有非空 url（且路由到 web）或具备已注册的 router
     */
    public static boolean isLaunchable(
            boolean isNativeAppType,
            boolean hasRegisteredRouter,
            String url
    ) {
        if (isNativeAppType) {
            return hasRegisteredRouter;
        }
        if (url != null && !url.trim().isEmpty()) {
            return true;
        }
        return hasRegisteredRouter;
    }
}
