package com.sdyl.xposed;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import de.robv.android.xposed.XposedBridge;

/**
 * 双通道日志：XposedBridge + App 外部目录 hook.log，便于排查。
 */
public final class XLog {
    private static final String PREFIX = "[SDYL-XPOSED] ";
    private static volatile File logFile;

    private XLog() {}

    public static void init(Context ctx) {
        if (ctx == null) return;
        try {
            File ext = ctx.getExternalFilesDir(null);
            if (ext == null) return;
            File dir = new File(ext, "sdyl_xposed");
            if (!dir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
            }
            logFile = new File(dir, "hook.log");
            i("init", "log file ready: " + logFile.getAbsolutePath());
        } catch (Throwable t) {
            XposedBridge.log(PREFIX + "init log failed: " + t);
        }
    }

    public static void i(String tag, String msg) {
        String ts = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.CHINA).format(new Date());
        String line = ts + " [" + tag + "] " + msg;
        XposedBridge.log(PREFIX + line);
        appendLine(line);
    }

    public static void e(String tag, String msg, Throwable t) {
        String detail = t == null ? "" : ("\n" + Log.getStackTraceString(t));
        i(tag, "ERROR " + msg + detail);
    }

    private static synchronized void appendLine(String line) {
        File f = logFile;
        if (f == null) return;
        try (FileOutputStream out = new FileOutputStream(f, true)) {
            out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        }
    }
}
