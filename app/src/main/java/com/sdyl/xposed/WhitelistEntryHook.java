package com.sdyl.xposed;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.text.TextUtils;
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
import android.widget.TextView;

import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 隐藏白名单双入口（均位于「我的 → 设置 → 辅助信息（diag_assist_info）」弹窗）：
 * 1) 连续点击 staffName 行 5 次：弹出极简无提示单输入框（无标题/无占位/无按钮/无 Toast），
 *    输入一个或多个工号后自动「追加」进白名单（去重保序），留空关闭不覆盖现有名单。
 * 2) 连续点击 staffCode 行 5 次：弹出白名单查看与管理弹窗，展示全部已添加的工号及离线通讯录反查出的姓名/部门，
 *    支持单个移除或清空全部（即使当前账号不在白名单内也可随时查看）。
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
        XLog.i("whitelist", "辅助信息隐藏入口 hook 已安装（staffName 追加 / staffCode 查看）");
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

        bindMultiTapRow(staffNameView, () -> showBareAddDialog(ctx, cl));
        bindMultiTapRow(staffCodeView, () -> showWhitelistViewerDialog(ctx, cl, null));
    }

    private static void bindMultiTapRow(View anchorView, final Runnable onTrigger) {
        View target = (anchorView.getParent() instanceof ViewGroup)
                ? (ViewGroup) anchorView.getParent()
                : anchorView;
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
                onTrigger.run();
            }
        });
    }

    /**
     * 极简无提示追加输入框：仅一个空白输入框，无标题、无 placeholder、无按钮、无提示语、无 Toast。
     * 输入一个或多个工号后按完成/回车/返回/点空白静默追加到白名单；留空关闭不改动已有白名单。
     */
    private static void showBareAddDialog(final Context ctx, final ClassLoader cl) {
        final Dialog dlg = new Dialog(ctx);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dlg.setCancelable(true);
        dlg.setCanceledOnTouchOutside(true);

        UiKit.syncHostColors(ctx);
        LinearLayout root = new LinearLayout(ctx);
        NightModeHook.markManagedDark(root);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_SURFACE, 10, 0, 0));
        int pad = UiKit.dp(ctx, 14);
        root.setPadding(pad, pad, pad, pad);

        final EditText et = new EditText(ctx);
        et.setHint(null);
        et.setText("");
        et.setTextColor(UiKit.COLOR_TEXT);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        et.setSingleLine(true);
        et.setImeOptions(EditorInfo.IME_ACTION_DONE);
        et.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_CARD_BG, 6, UiKit.COLOR_BORDER, 1));
        et.setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 10), UiKit.dp(ctx, 12), UiKit.dp(ctx, 10));
        et.setMinHeight(UiKit.dp(ctx, 44));
        et.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(et);

        final boolean[] committed = {false};
        final Runnable commitOnce = () -> {
            if (committed[0]) return;
            committed[0] = true;
            String input = et.getText().toString().trim();
            if (!input.isEmpty()) {
                ModuleConfig.addWhitelistEntries(input);
                PatrolBridge.refreshHomeScreen();
                PatrolBridge.refreshTaskAreaScreen(cl);
            }
        };

        et.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE
                    || actionId == EditorInfo.IME_ACTION_GO
                    || actionId == EditorInfo.IME_ACTION_SEND
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN)) {
                commitOnce.run();
                dlg.dismiss();
                return true;
            }
            return false;
        });

        et.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_ENTER && event != null && event.getAction() == KeyEvent.ACTION_UP) {
                commitOnce.run();
                dlg.dismiss();
                return true;
            }
            return false;
        });

        dlg.setOnDismissListener(d -> commitOnce.run());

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

    /**
     * 白名单查看与管理弹窗：
     * 可通过「辅助信息 → 连点 staffCode 5 次」或「巡检设置 → 功能白名单」打开。
     * 展示全部已添加工号，并从本地通讯录反查姓名与部门，支持单个移除与清空全部。
     */
    public static void showWhitelistViewerDialog(
            final Context ctx,
            final ClassLoader cl,
            final Runnable onChanged
    ) {
        UiKit.syncHostColors(ctx);
        final LinearLayout listContainer = new LinearLayout(ctx);
        listContainer.setOrientation(LinearLayout.VERTICAL);

        final TextView countSummary = new TextView(ctx);
        countSummary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        countSummary.setTextColor(UiKit.COLOR_HINT);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.bottomMargin = UiKit.dp(ctx, 8);
        countSummary.setLayoutParams(slp);

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.addView(countSummary);
        body.addView(listContainer);

        final Dialog[] holder = new Dialog[1];
        final Runnable[] renderRef = new Runnable[1];

        final StaffDirectory.StaffInfo currentUser = StaffDirectory.currentAccount(cl);
        final String currentCodeNorm = WhitelistRules.normalize(currentUser.code);

        renderRef[0] = () -> {
            listContainer.removeAllViews();
            List<String> codes = ModuleConfig.getWhitelistList();
            if (WhitelistRules.isWildcardAll(codes)) {
                countSummary.setText("已开启全白名单模式（********，此客户端全部账号均生效）");
            } else {
                countSummary.setText("已添加 " + codes.size() + " 个工号（仅名单内用户显示功能界面并生效）");
            }

            if (codes.isEmpty()) {
                TextView empty = new TextView(ctx);
                empty.setText("当前白名单为空（所有账号均不工作）");
                empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
                empty.setTextColor(UiKit.COLOR_HINT);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 22), UiKit.dp(ctx, 12), UiKit.dp(ctx, 22));
                empty.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_PAGE_BG, 6, UiKit.COLOR_BORDER, 1));
                listContainer.addView(empty);
                return;
            }

            for (int i = 0; i < codes.size(); i++) {
                final String code = codes.get(i);
                boolean isWildcard = WhitelistRules.WILDCARD_ALL.equals(code);
                StaffDirectory.StaffInfo info = isWildcard ? null : StaffDirectory.findByCode(cl, code);
                boolean isCurrent = !isWildcard && !currentCodeNorm.isEmpty() && currentCodeNorm.equals(code);

                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_SURFACE, 6, UiKit.COLOR_BORDER, 1));
                row.setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 10), UiKit.dp(ctx, 10), UiKit.dp(ctx, 10));
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) rlp.topMargin = UiKit.dp(ctx, 8);
                row.setLayoutParams(rlp);

                LinearLayout left = new LinearLayout(ctx);
                left.setOrientation(LinearLayout.VERTICAL);
                left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                String primary;
                if (isWildcard) {
                    primary = "全白名单模式（********）";
                } else if (info != null && !TextUtils.isEmpty(info.name)) {
                    primary = info.name + "（" + code + "）";
                } else {
                    primary = code;
                }
                if (isCurrent) {
                    primary += " · 当前账号";
                }
                TextView tvName = new TextView(ctx);
                tvName.setText(primary);
                tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
                tvName.setTypeface(Typeface.DEFAULT_BOLD);
                tvName.setTextColor((isCurrent || isWildcard) ? UiKit.COLOR_PRIMARY : UiKit.COLOR_TEXT);
                left.addView(tvName);

                StringBuilder sub = new StringBuilder();
                if (isWildcard) {
                    sub.append("此客户端所有登录账号均启用模块功能");
                } else {
                    if (info != null) {
                        if (!TextUtils.isEmpty(info.department)) sub.append(info.department);
                        if (!TextUtils.isEmpty(info.position)) {
                            if (sub.length() > 0) sub.append(" / ");
                            sub.append(info.position);
                        }
                    }
                    if (sub.length() == 0) {
                        sub.append(info != null ? ("工号 " + code) : "工号 " + code + "（本地通讯录未匹配姓名）");
                    }
                }
                TextView tvSub = new TextView(ctx);
                tvSub.setText(sub.toString());
                tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                tvSub.setTextColor(UiKit.COLOR_HINT);
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tlp.topMargin = UiKit.dp(ctx, 2);
                tvSub.setLayoutParams(tlp);
                left.addView(tvSub);

                TextView btnRemove = new TextView(ctx);
                btnRemove.setText("移除");
                btnRemove.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
                btnRemove.setTextColor(UiKit.COLOR_DANGER);
                btnRemove.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 6), UiKit.dp(ctx, 10), UiKit.dp(ctx, 6));
                btnRemove.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_DANGER_SOFT, 6, 0, 0));
                btnRemove.setOnClickListener(v -> {
                    ModuleConfig.removeWhitelistCode(code);
                    PatrolBridge.refreshHomeScreen();
                    PatrolBridge.refreshTaskAreaScreen(cl);
                    if (onChanged != null) onChanged.run();
                    renderRef[0].run();
                });

                row.addView(left);
                row.addView(btnRemove);
                listContainer.addView(row);
            }
        };

        renderRef[0].run();

        holder[0] = UiKit.showCardDialog(
                ctx,
                "功能白名单",
                null,
                body,
                "关闭",
                UiKit.COLOR_PRIMARY,
                v -> {
                    if (holder[0] != null) holder[0].dismiss();
                },
                "清空全部",
                v -> {
                    if (ModuleConfig.getWhitelistCodes().isEmpty()) {
                        if (holder[0] != null) holder[0].dismiss();
                        return;
                    }
                    UiKit.showConfirm(
                            ctx,
                            "清空功能白名单",
                            "清空后所有账号都将停止显示功能界面并恢复原版行为，确认继续？",
                            "确认清空",
                            UiKit.COLOR_DANGER,
                            () -> {
                                ModuleConfig.clearWhitelist();
                                PatrolBridge.refreshHomeScreen();
                                PatrolBridge.refreshTaskAreaScreen(cl);
                                if (onChanged != null) onChanged.run();
                                renderRef[0].run();
                            });
                }
        );
    }
}
