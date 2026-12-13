package com.sdyl.xposed;

import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 强制离线录入 Hook（FORCE_OFFLINE=true 时）：
 * 1) XJDoTaskPresenter.finishOne / finishOrSkipAll：isOnline -> false，只写本地库
 * 2) XJUpdateTaskStateController.updateTaskState：isOnline -> false，只写本地库
 * 3) 关键修复：原版 XJUpdateTaskStateController.requestUpdateTaskState 第 365 行即便 isOnline=false，
 *    在点击「开始」把状态改成 RUNNING 后仍会调 XJUpdateTaskStatePresenter.updateTaskState 上报服务器！
 *    以及 XJSignInController.requestUpdateSignInfo 第 554 行在离线签到后仍会调 XJSignInPresenter.updateSignInfo！
 *    这里一并拦截这两个 Presenter 的网络提交，做到真正的「离线只写本地、绝不偷传开始时间或签到」。
 */
public final class OfflineHook {
    private OfflineHook() {}

    public static void install(ClassLoader cl) {
        Class<?> taskDto = PatrolBridge.cls(cl, "com.supcon.mes.module_patrol_common.bean.dto.XJTaskDTO");
        Class<?> workDto = PatrolBridge.cls(cl, "com.supcon.mes.module_patrol_common.bean.dto.XJTaskWorkDTO");
        Class<?> allBo = PatrolBridge.cls(cl, "com.supcon.mes.module_patrol_common.bean.bo.XJFinishOrSkipAllBO");
        Class<?> listener = PatrolBridge.cls(cl, "com.supcon.mes.middleware.model.listener.OnSuccessListener");

        XposedHelpers.findAndHookMethod(
                "com.supcon.mes.module_patrol_common.presenter.XJDoTaskPresenter", cl,
                "finishOne", boolean.class, boolean.class, int.class, taskDto, workDto,
                flipFirstBool(cl, "XJDoTaskPresenter.finishOne"));

        XposedHelpers.findAndHookMethod(
                "com.supcon.mes.module_patrol_common.presenter.XJDoTaskPresenter", cl,
                "finishOrSkipAll", boolean.class, boolean.class, List.class, allBo,
                flipFirstBool(cl, "XJDoTaskPresenter.finishOrSkipAll"));

        XposedHelpers.findAndHookMethod(
                "com.supcon.mes.module_patrol_common.controller.XJUpdateTaskStateController", cl,
                "updateTaskState", boolean.class, taskDto, listener,
                flipFirstBool(cl, "XJUpdateTaskStateController.updateTaskState"));

        // 强制离线时阻止离线开始/签到顺手向服务端同步
        suppressPresenterWhenOffline(cl,
                "com.supcon.mes.module_patrol_common.presenter.XJUpdateTaskStatePresenter",
                "updateTaskState");
        suppressPresenterWhenOffline(cl,
                "com.supcon.mes.module_patrol_common.presenter.XJSignInPresenter",
                "updateSignInfo");

        XLog.i("offline", "强制离线 hook 已安装（FORCE_OFFLINE=" + ModuleConfig.isForceOffline() + "）");
    }

    private static XC_MethodHook flipFirstBool(final ClassLoader cl, final String tag) {
        return new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                if (!ModuleConfig.isCurrentUserWhitelisted(cl) || !ModuleConfig.isForceOffline()) return;
                if (p.args != null && p.args.length > 0 && Boolean.TRUE.equals(p.args[0])) {
                    p.args[0] = Boolean.FALSE;
                    XLog.i("offline", tag + ": isOnline true -> false");
                }
            }
        };
    }

    private static void suppressPresenterWhenOffline(final ClassLoader cl, String clsName, final String methodName) {
        Class<?> cls = XposedHelpers.findClass(clsName, cl);
        XposedBridge.hookAllMethods(cls, methodName, new XC_MethodReplacement() {
            @Override
            protected Object replaceHookedMethod(MethodHookParam p) {
                if (ModuleConfig.isCurrentUserWhitelisted(cl) && ModuleConfig.isForceOffline()) {
                    XLog.i("offline", cls.getSimpleName() + "." + methodName
                            + " 已由强制离线模式抑制（仅保留本地库写入）");
                    return null;
                }
                try {
                    return XposedBridge.invokeOriginalMethod(p.method, p.thisObject, p.args);
                } catch (Throwable t) {
                    XLog.e("offline", "invoke " + methodName + " failed", t);
                    return null;
                }
            }
        });
    }
}
