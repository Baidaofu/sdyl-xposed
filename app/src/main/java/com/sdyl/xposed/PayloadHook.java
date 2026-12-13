package com.sdyl.xposed;

import android.text.TextUtils;

import java.util.Collections;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 上传载荷增强 Hook：
 * 1) 自定义 IMEI 真正写入 XJUploadWorkBO.imei（按 巡检项 > 巡检点 > 全局默认 优先级）
 * 2) 若设置了全局默认 IMEI，同步覆盖 DeviceInfoUtil.getImeiWithManual
 * 3) 按上传模式裁剪载荷时间与范围（对齐 sdyl-patrol 的 TimeScope 规则）：
 *    - AREA_ONLY（单巡检点上传）：不带 actualStartTime/actualEndTime，避免误盖任务级时间
 *    - END_ONLY（仅上传结束时间）：不带 actualStartTime，不带 workAreas/workItems，可选清空 delayedEndReason
 *    - FULL_TASK（整单上传）：保留完整本地数据
 */
public final class PayloadHook {
    private static final String CLS_UPLOAD_BO = "com.supcon.mes.module_patrol_common.bean.bo.XJUploadDataBO";
    private static final String CLS_UPLOAD_BOS = "com.supcon.mes.module_patrol_common.bean.bo.XJUploadDataBOS";
    private static final String CLS_DEVICE_INFO = "com.supcon.mes.middleware.util.DeviceInfoUtil";

    private static final class PendingScope {
        final String tableNo;
        final PatrolBridge.UploadMode mode;
        final boolean clearDelayEnd;
        final long createdAt;

        PendingScope(String tableNo, PatrolBridge.UploadMode mode, boolean clearDelayEnd) {
            this.tableNo = tableNo;
            this.mode = mode;
            this.clearDelayEnd = clearDelayEnd;
            this.createdAt = System.currentTimeMillis();
        }
    }

    private static volatile PendingScope pendingScope;

    private PayloadHook() {}

    public static void armNextUploadScope(String tableNo, PatrolBridge.UploadMode mode, boolean clearDelayEnd) {
        pendingScope = new PendingScope(tableNo, mode, clearDelayEnd);
    }

    public static void install(ClassLoader cl) {
        hookWorkItemsImei(cl);
        hookDeviceImei(cl);
        hookUploadBosScope(cl);
        XLog.i("payload", "IMEI 与上传载荷裁剪 hook 已安装");
    }

    private static void hookWorkItemsImei(final ClassLoader cl) {
        Class<?> boCls = XposedHelpers.findClass(CLS_UPLOAD_BO, cl);
        XposedBridge.hookAllMethods(boCls, "getWorkItems", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                if (!ModuleConfig.isCurrentUserWhitelisted(cl)) return;
                applyImeiToUploadWorks(p.args.length >= 2 ? p.args[1] : null, p.getResult());
            }
        });
        XposedBridge.hookAllMethods(boCls, "getOnlineSpotWorkItems", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                if (!ModuleConfig.isCurrentUserWhitelisted(cl)) return;
                applyImeiToUploadWorks(p.args.length >= 1 ? p.args[0] : null, p.getResult());
            }
        });
    }

    private static void applyImeiToUploadWorks(Object srcObj, Object outObj) {
        if (!(srcObj instanceof List) || !(outObj instanceof List)) return;
        List<?> src = (List<?>) srcObj;
        List<?> out = (List<?>) outObj;
        int n = Math.min(src.size(), out.size());
        for (int i = 0; i < n; i++) {
            try {
                Object dto = src.get(i);
                Object bo = out.get(i);
                if (dto == null || bo == null) continue;
                String tableNo = PatrolBridge.str(dto, "tableNo");
                String areaId = PatrolBridge.str(dto, "areaId");
                String workId = PatrolBridge.str(dto, "id");
                String custom = ModuleConfig.resolveImei(tableNo, areaId, workId);
                if (!TextUtils.isEmpty(custom)) {
                    XposedHelpers.setObjectField(bo, "imei", custom);
                }
            } catch (Throwable ignored) {}
        }
    }

    private static void hookDeviceImei(final ClassLoader cl) {
        Class<?> devCls = XposedHelpers.findClass(CLS_DEVICE_INFO, cl);
        XposedBridge.hookAllMethods(devCls, "getImeiWithManual", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                if (!ModuleConfig.isCurrentUserWhitelisted(cl)) return;
                String def = ModuleConfig.getDefaultImei();
                if (!TextUtils.isEmpty(def)) {
                    p.setResult(def);
                }
            }
        });
    }

    private static void hookUploadBosScope(final ClassLoader cl) {
        Class<?> bosCls = XposedHelpers.findClass(CLS_UPLOAD_BOS, cl);
        XposedBridge.hookAllConstructors(bosCls, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                if (!ModuleConfig.isCurrentUserWhitelisted(cl)) return;
                PendingScope scope = pendingScope;
                if (scope == null) return;
                if (System.currentTimeMillis() - scope.createdAt > 15_000L) {
                    pendingScope = null;
                    return;
                }
                pendingScope = null;
                try {
                    Object listObj = XposedHelpers.getObjectField(p.thisObject, "uploadTaskResultDTOs");
                    if (!(listObj instanceof List)) return;
                    for (Object dataBo : (List<?>) listObj) {
                        Object potrolTask = XposedHelpers.getObjectField(dataBo, "potrolTask");
                        String tno = PatrolBridge.str(potrolTask, "tableNo");
                        if (!TextUtils.isEmpty(scope.tableNo) && !scope.tableNo.equals(tno)) continue;

                        if (scope.mode == PatrolBridge.UploadMode.AREA_ONLY) {
                            // 仅上传单巡检点：不带任务级开始/结束时间（防止污染服务端 actualStartTime）
                            XposedHelpers.setObjectField(dataBo, "actualStartTime", null);
                            XposedHelpers.setObjectField(dataBo, "actualEndTime", null);
                            XLog.i("payload", "scoped AREA_ONLY: stripped task start/end times for " + tno);
                        } else if (scope.mode == PatrolBridge.UploadMode.END_ONLY) {
                            // 仅上传结束时间：不带 actualStartTime，不覆盖各巡检点
                            XposedHelpers.setObjectField(dataBo, "actualStartTime", null);
                            XposedHelpers.setObjectField(dataBo, "workAreas", Collections.emptyList());
                            XposedHelpers.setObjectField(dataBo, "workItems", Collections.emptyList());
                            if (scope.clearDelayEnd && potrolTask != null) {
                                XposedHelpers.setObjectField(potrolTask, "delayedEndReason", "");
                            }
                            XLog.i("payload", "scoped END_ONLY: stripped startTime & areas for " + tno);
                        }
                    }
                } catch (Throwable t) {
                    XLog.e("payload", "apply upload scope failed", t);
                }
            }
        });
    }
}
