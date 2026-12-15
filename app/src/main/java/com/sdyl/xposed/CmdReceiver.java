package com.sdyl.xposed;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;

import java.util.List;

/**
 * 辅助调试广播（可选，平时所有操作直接在手机 UI 完成；保留给自动化校验）。
 */
public final class CmdReceiver extends BroadcastReceiver {

    public static void register(Context ctx) {
        try {
            IntentFilter f = new IntentFilter(ModuleConfig.CMD_ACTION);
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(new CmdReceiver(), f, Context.RECEIVER_EXPORTED);
            } else {
                ctx.registerReceiver(new CmdReceiver(), f);
            }
            XLog.i("cmd", "CmdReceiver registered");
        } catch (Throwable t) {
            XLog.e("cmd", "register failed", t);
        }
    }

    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (intent == null || !ModuleConfig.CMD_ACTION.equals(intent.getAction())) return;
        String cmd = intent.getStringExtra("cmd");
        if (cmd == null) return;
        ClassLoader cl = ctx.getClassLoader();
        String res;
        try {
            switch (cmd.trim()) {
                case "status":
                    res = "WHITELISTED=" + ModuleConfig.isCurrentUserWhitelisted(cl)
                            + " WHITELIST_COUNT=" + ModuleConfig.getWhitelistCodes().size()
                            + " SAFE_MODE=" + ModuleConfig.isSafeMode()
                            + " FORCE_OFFLINE=" + ModuleConfig.isForceOffline()
                            + " SHOW_HIDDEN_APPS=" + ModuleConfig.isShowHiddenApps()
                            + " DEFAULT_IMEI=" + ModuleConfig.getDefaultImei();
                    break;
                case "safe":
                    ModuleConfig.setSafeMode(!"off".equalsIgnoreCase(intent.getStringExtra("value")));
                    res = "SAFE_MODE=" + ModuleConfig.isSafeMode();
                    break;
                case "offline":
                    ModuleConfig.setForceOffline(!"off".equalsIgnoreCase(intent.getStringExtra("value")));
                    res = "FORCE_OFFLINE=" + ModuleConfig.isForceOffline();
                    break;
                case "hidden":
                    ModuleConfig.setShowHiddenApps(!"off".equalsIgnoreCase(intent.getStringExtra("value")));
                    res = "SHOW_HIDDEN_APPS=" + ModuleConfig.isShowHiddenApps();
                    break;
                case "tasks":
                    res = dumpTasks(cl);
                    break;
                case "pack":
                    String tno = intent.getStringExtra("tableNo");
                    Object task = tno != null ? PatrolBridge.getTaskByTableNo(cl, tno) : null;
                    String json = PatrolBridge.buildPreviewJson(
                            cl, task, intent.getStringExtra("areaId"), PatrolBridge.UploadMode.FULL_TASK);
                    res = "preview len=" + json.length();
                    break;
                default:
                    res = "unknown cmd: " + cmd;
            }
        } catch (Throwable t) {
            res = "error: " + t;
            XLog.e("cmd", "cmd failed: " + cmd, t);
        }
        XLog.i("cmd", "$ " + cmd + " => " + res);
    }

    private static String dumpTasks(ClassLoader cl) {
        List<Object> tasks = PatrolBridge.allTasks(cl);
        StringBuilder sb = new StringBuilder("tasks=").append(tasks.size());
        for (Object t : tasks) {
            sb.append("\n  ").append(PatrolBridge.str(t, "tableNo"))
                    .append(" state=").append(PatrolBridge.idValueId(t, "taskState"))
                    .append(" actualStart=").append(TimeRules.formatFull(PatrolBridge.longField(t, "actualStartTime")))
                    .append(" actualEnd=").append(TimeRules.formatFull(PatrolBridge.longField(t, "actualEndTime")));
        }
        return sb.toString();
    }
}
