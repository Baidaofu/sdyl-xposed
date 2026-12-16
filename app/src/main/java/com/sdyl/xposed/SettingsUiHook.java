package com.sdyl.xposed;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 在原版「离线巡检 → 巡检设置（XJSettingActivity）」顶部注入与原版风格完全一致的设置项：
 * - 通栏白底行 + 1dp 细分割线 + 原版 SwitchButton，与下方「超高频设置」等原生项无缝融合
 */
public final class SettingsUiHook {
    private static final String CLS_SETTING_ACT = "com.supcon.mes.module_patrol_common.ui.XJSettingActivity";
    private static final String TAG_PANEL = "sdyl_xposed_settings_section";
    private static final String TAG_WL_VALUE = "sdyl_xposed_wl_value";
    private static final String TAG_NIGHT_VALUE = "sdyl_xposed_night_value";

    private SettingsUiHook() {}

    public static void install(final ClassLoader cl) {
        Class<?> cls = XposedHelpers.findClass(CLS_SETTING_ACT, cl);
        XC_MethodHook syncHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    if (p.thisObject instanceof Activity) {
                        syncSection((Activity) p.thisObject, cl);
                    }
                } catch (Throwable t) {
                    XLog.e("settings", "sync settings section failed", t);
                }
            }
        };
        XposedBridge.hookAllMethods(cls, "initView", syncHook);
        XposedBridge.hookAllMethods(cls, "onResume", syncHook);
        XLog.i("settings", "巡检设置页原生风格面板 hook 已安装");
    }

    private static void syncSection(final Activity act, final ClassLoader cl) {
        View decor = act.getWindow() == null ? null : act.getWindow().getDecorView();
        if (decor == null) return;
        ViewGroup container = findContainer(decor);
        if (container == null) return;
        View existing = container.findViewWithTag(TAG_PANEL);
        if (!ModuleConfig.isCurrentUserWhitelisted(cl)) {
            if (existing != null) {
                container.removeView(existing);
            }
            return;
        }
        if (existing != null) {
            View wlTv = existing.findViewWithTag(TAG_WL_VALUE);
            if (wlTv instanceof TextView) {
                ((TextView) wlTv).setText(whitelistRightText());
            }
            View nightTv = existing.findViewWithTag(TAG_NIGHT_VALUE);
            if (nightTv instanceof TextView) {
                ((TextView) nightTv).setText(ModuleConfig.nightModeLabel() + " ›");
            }
            return;
        }
        injectSection(act, cl, container);
    }

    private static void injectSection(final Activity act, final ClassLoader cl, final ViewGroup container) {
        UiKit.syncHostColors(act);

        LinearLayout section = new LinearLayout(act);
        section.setTag(TAG_PANEL);
        NightModeHook.markManagedDark(section);
        section.setOrientation(LinearLayout.VERTICAL);
        section.setBackgroundColor(UiKit.COLOR_SURFACE);
        section.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 浅灰分组标题条（原生分组感）
        TextView header = new TextView(act);
        header.setText("调试增强设置");
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        header.setTextColor(UiKit.COLOR_HINT);
        header.setBackgroundColor(UiKit.COLOR_PAGE_BG);
        header.setPadding(UiKit.dp(act, 16), UiKit.dp(act, 10), UiKit.dp(act, 16), UiKit.dp(act, 6));
        section.addView(header);

        // 1. 显示已完成/已提交任务（增强建议 1）
        section.addView(nativeSwitchRow(
                act,
                "显示已完成/已提交任务",
                "列表回显已提交归档任务，不污染「上传任务」待上传数",
                ModuleConfig.isShowCompleted(),
                checked -> {
                    ModuleConfig.setShowCompleted(checked);
                    PatrolBridge.refreshHomeScreen();
                    UiKit.toast(act, checked ? "已开启：巡检列表将回显已完成任务" : "已关闭：仅显示原版默认任务");
                }));
        section.addView(UiKit.divider(act, 16));

        // 2. 安全模式
        section.addView(nativeSwitchRow(
                act,
                "安全模式（拦截上传）",
                "开启时拦截所有服务端写操作，保证调试零误传",
                ModuleConfig.isSafeMode(),
                checked -> {
                    ModuleConfig.setSafeMode(checked);
                    UiKit.toast(act, checked ? "安全模式已开启：拦截所有上传" : "安全模式已关闭：允许真实上传，请谨慎！");
                }));
        section.addView(UiKit.divider(act, 16));

        // 3. 强制离线模式
        section.addView(nativeSwitchRow(
                act,
                "强制离线录入",
                "开始/签到/巡检项只写入本地库，不触发在线同步",
                ModuleConfig.isForceOffline(),
                checked -> {
                    ModuleConfig.setForceOffline(checked);
                    UiKit.toast(act, checked ? "已开启强制离线录入" : "已关闭强制离线录入");
                }));
        section.addView(UiKit.divider(act, 16));

        // 4. 显示隐藏功能入口（白名单专属）
        section.addView(nativeSwitchRow(
                act,
                "显示隐藏功能入口",
                "在「更多」与「编辑首页」中显示被隐藏菜单及内置模块（如视频监控）",
                ModuleConfig.isShowHiddenApps(),
                checked -> {
                    ModuleConfig.setShowHiddenApps(checked);
                    UiKit.toast(act, checked ? "已开启：重新进入「更多」即可查看隐藏入口" : "已关闭：恢复原版菜单显示");
                }));
        section.addView(UiKit.divider(act, 16));

        // 4. 夜间模式（关闭 / 跟随系统 / 始终开启）
        final TextView[] nightValHolder = new TextView[1];
        View nightRow = nativeDetailRow(act, "夜间模式", ModuleConfig.nightModeLabel() + " ›", nightValHolder);
        if (nightValHolder[0] != null) nightValHolder[0].setTag(TAG_NIGHT_VALUE);
        nightRow.setOnClickListener(v -> showNightModeDialog(act, () -> {
            if (nightValHolder[0] != null) nightValHolder[0].setText(ModuleConfig.nightModeLabel() + " ›");
        }));
        section.addView(nightRow);
        section.addView(UiKit.divider(act, 16));

        // 5. 全局自定义 IMEI（对齐原版「绑定MAC地址  暂未锁定 ›」样式）
        final TextView[] imeiValueHolder = new TextView[1];
        View imeiRow = nativeDetailRow(act, "全局自定义 IMEI", imeiRightText(act, cl), imeiValueHolder);
        imeiRow.setOnClickListener(v -> showDefaultImeiDialog(act, cl, () -> {
            if (imeiValueHolder[0] != null) imeiValueHolder[0].setText(imeiRightText(act, cl));
        }));
        section.addView(imeiRow);
        section.addView(UiKit.divider(act, 16));

        // 5. 预览本地待上传 JSON
        View previewRow = nativeDetailRow(act, "预览本地上传包 JSON", "查看 ›", null);
        previewRow.setOnClickListener(v -> {
            String json = PatrolBridge.buildPreviewJson(cl, null, null, PatrolBridge.UploadMode.FULL_TASK);
            PatrolDialogs.showJsonPreviewDialog(act, "本地全部任务上传载荷预览", json);
        });
        section.addView(previewRow);
        section.addView(UiKit.divider(act, 16));

        // 6. 已归档完成任务数量 & 清理
        final TextView[] archiveValHolder = new TextView[1];
        int arcCount = CompletedArchiveHook.archivedCount(act);
        View archiveRow = nativeDetailRow(act, "已归档完成任务", arcCount + " 条 ›", archiveValHolder);
        archiveRow.setOnClickListener(v -> {
            int n = CompletedArchiveHook.archivedCount(act);
            if (n == 0) {
                UiKit.toast(act, "当前暂无归档任务（任务上传删除或联网拉取已完成任务后会自动归档）");
                return;
            }
            UiKit.showConfirm(
                    act,
                    "管理已归档任务",
                    "当前模块独立归档了 " + n + " 条已完成任务（不影响原版数据库）。是否清空归档？",
                    "清空归档",
                    UiKit.COLOR_DANGER,
                    () -> {
                        CompletedArchiveHook.clearArchive(act);
                        if (archiveValHolder[0] != null) archiveValHolder[0].setText("0 条 ›");
                        PatrolBridge.refreshHomeScreen();
                        UiKit.toast(act, "已清空归档缓存");
                    });
        });
        section.addView(archiveRow);
        section.addView(UiKit.divider(act, 16));

        // 7. 功能白名单查看与管理
        final TextView[] wlValHolder = new TextView[1];
        View wlRow = nativeDetailRow(
                act,
                "功能白名单",
                whitelistRightText(),
                wlValHolder);
        if (wlValHolder[0] != null) wlValHolder[0].setTag(TAG_WL_VALUE);
        wlRow.setOnClickListener(v -> WhitelistEntryHook.showWhitelistViewerDialog(act, cl, () -> {
            if (wlValHolder[0] != null) {
                wlValHolder[0].setText(whitelistRightText());
            }
            syncSection(act, cl);
        }));
        section.addView(wlRow);

        // 底部浅灰分组间隔，自然衔接到「超高频设置」
        View gap = new View(act);
        gap.setBackgroundColor(UiKit.COLOR_PAGE_BG);
        gap.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(act, 10)));
        section.addView(gap);

        container.addView(section, 0);
        XLog.i("settings", "injected native-styled SDYL settings section");
    }

    private static LinearLayout nativeSwitchRow(
            Context ctx,
            String title,
            String subtitle,
            boolean checked,
            UiKit.OnChecked cb
    ) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundColor(UiKit.COLOR_SURFACE);
        row.setMinimumHeight(UiKit.dp(ctx, 54));
        row.setPadding(UiKit.dp(ctx, 16), UiKit.dp(ctx, 10), UiKit.dp(ctx, 16), UiKit.dp(ctx, 10));
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView t1 = new TextView(ctx);
        t1.setText(title);
        t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        t1.setTextColor(UiKit.COLOR_TEXT);
        texts.addView(t1);

        if (!TextUtils.isEmpty(subtitle)) {
            TextView t2 = new TextView(ctx);
            t2.setText(subtitle);
            t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            t2.setTextColor(UiKit.COLOR_HINT);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = UiKit.dp(ctx, 2);
            t2.setLayoutParams(lp);
            texts.addView(t2);
        }

        View sw = UiKit.createNativeSwitch(ctx, checked, cb);
        row.addView(texts);
        row.addView(sw);
        return row;
    }

    private static LinearLayout nativeDetailRow(
            Context ctx,
            String title,
            String rightText,
            TextView[] outRight
    ) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundColor(UiKit.COLOR_SURFACE);
        row.setMinimumHeight(UiKit.dp(ctx, 50));
        row.setPadding(UiKit.dp(ctx, 16), UiKit.dp(ctx, 12), UiKit.dp(ctx, 16), UiKit.dp(ctx, 12));
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView t1 = new TextView(ctx);
        t1.setText(title);
        t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        t1.setTextColor(UiKit.COLOR_TEXT);
        t1.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView t2 = new TextView(ctx);
        t2.setText(rightText);
        t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        t2.setTextColor(UiKit.COLOR_HINT);
        t2.setMaxLines(1);
        t2.setEllipsize(TextUtils.TruncateAt.END);
        if (outRight != null && outRight.length > 0) outRight[0] = t2;

        row.addView(t1);
        row.addView(t2);
        return row;
    }

    private static String whitelistRightText() {
        if (WhitelistRules.isWildcardAll(ModuleConfig.getWhitelistCodes())) {
            return "全部账号 ›";
        }
        return ModuleConfig.getWhitelistCodes().size() + " 人 ›";
    }

    private static String imeiRightText(Context ctx, ClassLoader cl) {
        String custom = ModuleConfig.getDefaultImei();
        if (!TextUtils.isEmpty(custom)) return custom + " ›";
        String orig = PatrolBridge.currentDeviceImei(cl, ctx);
        return (TextUtils.isEmpty(orig) ? "跟随原版" : orig) + " ›";
    }

    private static void showNightModeDialog(final Activity act, final Runnable onUpdated) {
        UiKit.syncHostColors(act);
        LinearLayout body = new LinearLayout(act);
        body.setOrientation(LinearLayout.VERTICAL);

        final int[] picked = {ModuleConfig.getNightMode()};
        body.addView(UiKit.sectionLabel(act, "选择夜间模式策略"));
        body.addView(UiKit.segmentedPills(
                act,
                new String[]{"关闭", "跟随系统", "始终开启"},
                picked[0],
                idx -> picked[0] = idx));
        body.addView(UiKit.helperText(
                act,
                "开启后会将全软件纯白/浅灰背景与深色文字转为低眩光深炭黑护眼配色，保留图片与红/绿/蓝状态胶囊，拍照和签名预览不受影响。",
                UiKit.COLOR_HINT));

        final Dialog[] holder = new Dialog[1];
        holder[0] = UiKit.showCardDialog(
                act,
                "夜间模式",
                "保护夜晚暗光环境视力，切换后立即生效",
                body,
                "应用",
                UiKit.COLOR_PRIMARY,
                v -> {
                    int prev = ModuleConfig.getNightMode();
                    ModuleConfig.setNightMode(picked[0]);
                    if (holder[0] != null) holder[0].dismiss();
                    if (onUpdated != null) onUpdated.run();
                    if (prev != picked[0]) {
                        NightModeHook.onNightModeChanged(act);
                    }
                    UiKit.toast(act, "夜间模式：" + ModuleConfig.nightModeLabel());
                },
                null, null
        );
    }

    private static void showDefaultImeiDialog(Context ctx, ClassLoader cl, Runnable onUpdated) {
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.addView(UiKit.sectionLabel(ctx, "全局默认 IMEI（留空则恢复原版设置）"));
        final EditText et = UiKit.styledInput(ctx, "如 860000000000000", ModuleConfig.getDefaultImei());
        body.addView(et);
        body.addView(UiKit.helperText(
                ctx,
                "单个巡检点或巡检项中单独填写的 IMEI 优先级高于全局默认。",
                UiKit.COLOR_HINT));

        final Dialog[] holder = new Dialog[1];
        holder[0] = UiKit.showCardDialog(
                ctx,
                "设置全局默认 IMEI",
                null,
                body,
                "保存",
                UiKit.COLOR_PRIMARY,
                v -> {
                    ModuleConfig.setDefaultImei(et.getText().toString().trim());
                    if (holder[0] != null) holder[0].dismiss();
                    if (onUpdated != null) onUpdated.run();
                    UiKit.toast(ctx, "全局 IMEI 已更新");
                },
                "清空",
                v -> {
                    ModuleConfig.setDefaultImei("");
                    if (holder[0] != null) holder[0].dismiss();
                    if (onUpdated != null) onUpdated.run();
                    UiKit.toast(ctx, "已清空全局自定义 IMEI");
                }
        );
    }

    private static ViewGroup findContainer(View root) {
        ScrollView sv = findScrollView(root);
        if (sv != null) {
            for (int i = 0; i < sv.getChildCount(); i++) {
                View child = sv.getChildAt(i);
                if (child instanceof ViewGroup) return (ViewGroup) child;
            }
            return sv;
        }
        View content = root.findViewById(android.R.id.content);
        if (content instanceof ViewGroup) return (ViewGroup) content;
        return root instanceof ViewGroup ? (ViewGroup) root : null;
    }

    private static ScrollView findScrollView(View v) {
        if (v instanceof ScrollView) return (ScrollView) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                ScrollView hit = findScrollView(g.getChildAt(i));
                if (hit != null) return hit;
            }
        }
        return null;
    }
}
