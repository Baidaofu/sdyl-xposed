package com.sdyl.xposed;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 隐藏白名单入口：
 * 在「我的 → 设置 → 辅助信息（diag_assist_info）」弹窗中，连续点击 staffName 行（默认 5 次）
 * 弹出极简窗口——仅包含单个输入框、无任何标题/占位/按钮/Toast 提示，输入工号后按完成/回车/返回/点空白自动保存。
 */
public final class WhitelistEntryHook {
    private static final String CLS_CUSTOM_DIALOG = "com.supcon.mes.mbap.view.CustomDialog";
    private static final int TAP_THRESHOLD = 5;
    private static final long TAP_RESET_MS = 1500L;
    private static final int KEY_BOUND = 0x5D710010;

    private WhitelistEntryHook() {}

    public static void install(final ClassLoader cl) {
        Class<?> dlgCls = XposedHelpers.findClass(CLS_CUSTOM_DIALOG, cl);
        XposedBridge.hookAllMethods(dlgCls, "show", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    attachIfAssistInfoDialog(p.thisObject, cl);
                } catch (Throwable t) {
                    XLog.e("whitelist", "attachIfAssistInfoDialog failed", t);
                }
            }
        });
        XLog.i("whitelist", "辅助信息隐藏入口 hook 已安装");
    }

    private static void attachIfAssistInfoDialog(Object customDialog, final ClassLoader cl) {
        if (customDialog == null) return;
        Object dObj = XposedHelpers.getObjectField(customDialog, "mDialog");
        Object cObj = XposedHelpers.getObjectField(customDialog, "mContext");
        if (!(dObj instanceof Dialog) || !(cObj instanceof Context)) return;
        Dialog dialog = (Dialog) dObj;
        final Context ctx = (Context) cObj;

        String pkg = ctx.getPackageName();
        int idStaffName = ctx.getResources().getIdentifier("staffName", "id", pkg);
        int idStaffCode = ctx.getResources().getIdentifier("staffCode", "id", pkg);
        int idAndroidId = ctx.getResources().getIdentifier("androidID", "id", pkg);
        if (idStaffName == 0 || idStaffCode == 0 || idAndroidId == 0) return;

        View staffNameView = dialog.findViewById(idStaffName);
        View staffCodeView = dialog.findViewById(idStaffCode);
        View androidIdView = dialog.findViewById(idAndroidId);
        if (staffNameView == null || staffCodeView == null || androidIdView == null) return;

        // 整行（包含左侧 "staffName" 标签与右侧姓名值）统一作为点击热区，避免点标签或点值漏触发
        View target = (staffNameView.getParent() instanceof ViewGroup)
                ? (ViewGroup) staffNameView.getParent()
                : staffNameView;
        if (Boolean.TRUE.equals(target.getTag(KEY_BOUND))) return;
        target.setTag(KEY_BOUND, Boolean.TRUE);

        if (target instanceof ViewGroup) {
            ViewGroup row = (ViewGroup) target;
            for (int i = 0; i < row.getChildCount(); i++) {
                View child = row.getChildAt(i);
                child.setClickable(false);
                child.setFocusable(false);
            }
        }

        final int[] count = {0};
        final long[] lastTapAt = {0L};

        target.setClickable(true);
        target.setOnClickListener(v -> {
            long now = System.currentTimeMillis();
            if (now - lastTapAt[0] > TAP_RESET_MS) {
                count[0] = 1;
            } else {
                count[0]++;
            }
            lastTapAt[0] = now;
            if (count[0] >= TAP_THRESHOLD) {
                count[0] = 0;
                lastTapAt[0] = 0L;
                showBareWhitelistDialog(ctx, cl);
            }
        });
    }

    /**
     * 极简无提示白名单弹窗：仅一个输入框，无标题、无 placeholder、无按钮、无提示语、无 Toast。
     */
    private static void showBareWhitelistDialog(final Context ctx, final ClassLoader cl) {
        final Dialog dlg = new Dialog(ctx);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dlg.setCancelable(true);
        dlg.setCanceledOnTouchOutside(true);

        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(UiKit.roundedRect(ctx, Color.WHITE, 10, 0, 0));
        int pad = UiKit.dp(ctx, 14);
        root.setPadding(pad, pad, pad, pad);

        final EditText et = new EditText(ctx);
        et.setHint(null);
        et.setText(ModuleConfig.getWhitelistRaw());
        et.setSelection(et.getText().length());
        et.setTextColor(0xFF222222);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        et.setSingleLine(true);
        et.setImeOptions(EditorInfo.IME_ACTION_DONE);
        et.setBackground(UiKit.roundedRect(ctx, 0xFFF7F8FA, 6, 0xFFD9DCE0, 1));
        et.setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 10), UiKit.dp(ctx, 12), UiKit.dp(ctx, 10));
        et.setMinHeight(UiKit.dp(ctx, 44));
        et.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(et);

        final boolean[] saved = {false};
        final Runnable saveOnce = () -> {
            if (saved[0]) return;
            saved[0] = true;
            ModuleConfig.setWhitelistRaw(et.getText().toString());
            PatrolBridge.refreshHomeScreen();
            PatrolBridge.refreshTaskAreaScreen(cl);
        };

        et.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE
                    || actionId == EditorInfo.IME_ACTION_GO
                    || actionId == EditorInfo.IME_ACTION_SEND
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN)) {
                saveOnce.run();
                dlg.dismiss();
                return true;
            }
            return false;
        });

        et.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_ENTER && event != null && event.getAction() == KeyEvent.ACTION_UP) {
                saveOnce.run();
                dlg.dismiss();
                return true;
            }
            return false;
        });

        dlg.setOnDismissListener(d -> saveOnce.run());

        dlg.setContentView(root);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            WindowManager.LayoutParams lp = w.getAttributes();
            int screenW = ctx.getResources().getDisplayMetrics().widthPixels;
            lp.width = Math.min(screenW - UiKit.dp(ctx, 72), UiKit.dp(ctx, 280));
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.gravity = Gravity.CENTER;
            w.setAttributes(lp);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }

        dlg.show();
        et.requestFocus();
    }
}
