package com.sdyl.xposed;

import android.app.Application;
import android.content.Context;

import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Xposed 模块入口：同时兼容共存版 com.supcon.supplanu 与原版 com.supcon.supplant。
 */
public class HookEntry implements IXposedHookLoadPackage {
    private static final String PKG_COEXIST = "com.supcon.supplanu";
    private static final String PKG_OFFICIAL = "com.supcon.supplant";
    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);

    @Override
    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null) return;
        String pkg = lpparam.packageName;
        if (!PKG_COEXIST.equals(pkg) && !PKG_OFFICIAL.equals(pkg)) return;

        XLog.i("entry", "loaded into " + pkg + " (process=" + lpparam.processName + ")");

        try {
            XposedHelpers.findAndHookMethod(
                    Application.class, "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.thisObject instanceof Context) {
                                initOnce((Context) param.thisObject, lpparam.classLoader);
                            }
                        }
                    });
        } catch (Throwable t) {
            XLog.e("entry", "hook Application.onCreate failed, installing immediately", t);
            initOnce(null, lpparam.classLoader);
        }
    }

    private static void initOnce(Context ctx, ClassLoader cl) {
        if (!INSTALLED.compareAndSet(false, true)) return;
        if (ctx != null) {
            ModuleConfig.init(ctx);
            XLog.init(ctx);
            CmdReceiver.register(ctx);
        }
        installSafe("WhitelistEntryHook", () -> WhitelistEntryHook.install(cl));
        installSafe("NightModeHook", () -> NightModeHook.install(cl));
        installSafe("HiddenAppsHook", () -> HiddenAppsHook.install(cl));
        installSafe("UploadGateHook", () -> UploadGateHook.install(cl));
        installSafe("OfflineHook", () -> OfflineHook.install(cl));
        installSafe("PayloadHook", () -> PayloadHook.install(cl));
        installSafe("ServerSnapshotStore", () -> ServerSnapshotStore.install(cl));
        installSafe("AccountSignatureStore", () -> AccountSignatureStore.install(cl));
        installSafe("CompletedArchiveHook", () -> CompletedArchiveHook.install(cl));
        installSafe("DateCalendarFilterHook", () -> DateCalendarFilterHook.install(cl));
        installSafe("LongPressHooks", () -> LongPressHooks.install(cl));
        installSafe("SettingsUiHook", () -> SettingsUiHook.install(cl));
        XLog.i("entry", "all hooks ready: WHITELIST_COUNT=" + ModuleConfig.getWhitelistCodes().size()
                + " SAFE_MODE=" + ModuleConfig.isSafeMode()
                + " FORCE_OFFLINE=" + ModuleConfig.isForceOffline());
    }

    private static void installSafe(String name, Runnable task) {
        try {
            task.run();
            XLog.i("install", name + " OK");
        } catch (Throwable t) {
            XLog.e("install", name + " FAILED", t);
        }
    }
}
