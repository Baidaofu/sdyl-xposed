package com.sdyl.xposed;

import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 安全上传闸门（SAFE_MODE=true 时拦截全部会修改服务端状态的接口，零外传）。
 * 同时捕获 XJUploadTasksController 实例，并在安全模式拦截时立即关闭其转圈 loader，避免界面卡死。
 */
public final class UploadGateHook {
    private UploadGateHook() {}

    public static void install(ClassLoader cl) {
        hookUploadController(cl);

        blockWhenSafe(cl, "com.supcon.mes.module_xj.presenter.XJUploadTaskPresenter",
                "uploadZipFile", "uploadXJData");
        blockWhenSafe(cl, "com.supcon.mes.module_xj.model.network.XJHttpClient",
                "uploadTaskResult");
        blockWhenSafe(cl, "com.supcon.mes.middleware.model.network.MiddlewareHttpClient",
                "bapUploadFile");
        blockWhenSafe(cl, "com.supcon.mes.module_patrol_common.network.XJCommonHttpClient",
                "finishOne", "finishMergeOne", "finishOrSkipAll", "finishOrSkipMergeAll",
                "updateTasksState", "updateTaskState", "updateMergeTaskState",
                "updateSignInfo", "updateMergeSignInfo", "uploadTempVibData");
        blockWhenSafe(cl, "com.supcon.mes.module_patrol_common.presenter.XJUpdateTaskStatePresenter",
                "updateTaskState");
        blockWhenSafe(cl, "com.supcon.mes.module_patrol_common.presenter.XJSignInPresenter",
                "updateSignInfo");

        XLog.i("gate", "上传安全闸门已安装（SAFE_MODE=" + ModuleConfig.isSafeMode() + "）");
    }

    private static void hookUploadController(ClassLoader cl) {
        Class<?> c = XposedHelpers.findClass(PatrolBridge.CLS_UPLOAD_CTRL, cl);
        XposedBridge.hookAllConstructors(c, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                PatrolBridge.rememberUploadController(p.thisObject);
            }
        });
        XposedBridge.hookAllMethods(c, "uploadTasks", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                PatrolBridge.rememberUploadController(p.thisObject);
            }
        });
    }

    private static void blockWhenSafe(final ClassLoader cl, String className, String... methods) {
        Class<?> c;
        try {
            c = XposedHelpers.findClass(className, cl);
        } catch (Throwable t) {
            XLog.e("gate", "class not found: " + className, t);
            return;
        }
        for (final String m : methods) {
            XposedBridge.hookAllMethods(c, m, new XC_MethodReplacement() {
                @Override
                protected Object replaceHookedMethod(MethodHookParam p) {
                    if (ModuleConfig.isCurrentUserWhitelisted(cl) && ModuleConfig.isSafeMode()) {
                        XLog.i("BLOCK", p.method.getDeclaringClass().getSimpleName() + "." + m
                                + " 已被安全模式拦截（零外传）");
                        if ("uploadZipFile".equals(m) || "uploadXJData".equals(m)) {
                            closeActiveUploadLoader();
                        }
                        return stubReturn((Method) p.method);
                    }
                    try {
                        return XposedBridge.invokeOriginalMethod(p.method, p.thisObject, p.args);
                    } catch (Throwable t) {
                        XLog.e("gate", "invoke original failed: " + className + "." + m, t);
                        return stubReturn((Method) p.method);
                    }
                }
            });
        }
    }

    private static void closeActiveUploadLoader() {
        final Object ctrl = PatrolBridge.getUploadController();
        if (ctrl == null) return;
        new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                try {
                    XposedHelpers.callMethod(ctrl, "closeLoader", "安全模式：已拦截上传（未外传）", true);
                } catch (Throwable ignored) {}
            }
        });
    }

    private static Object stubReturn(Method m) {
        Class<?> rt = m.getReturnType();
        if (rt == boolean.class) return Boolean.TRUE;
        if (rt == int.class) return 0;
        if (rt == long.class) return 0L;
        return null;
    }
}
