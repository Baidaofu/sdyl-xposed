package com.sdyl.xposed;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 全部界面长按入口注册：
 *
 * 1) 巡检管理页「待检 / 进行中 / 已检」按钮及整格（XJDoTaskAdapter$XJUpDownTaskViewHolder）
 *    → 长按打开「取消领取任务」面板
 * 2) 任务窗口右上角「开始 / 结束」按钮 + 状态标签（XJUpdateTaskInfoController）
 *    → 长按「开始」打开本地开始时间面板（严禁上传）
 *    → 长按「结束」或「已检」打开本地结束时间面板（可选上传）
 *    → 长按顶部计划时间行打开「整单时间总览 & 一键智能排时间」
 * 3) 任务窗口每个巡检点卡片（XJTaskAreaAdapter$XJTaskAreaViewHolder — taskAreaItem & itemView）
 *    → 长按卡片任意位置打开「巡检点编辑面板」（巡检人 / 六列滚轮时间 / IMEI / 刷卡或手工签到 / 正常异常未检 / 是否上传）
 * 4) 巡检项子页每个巡检项（XJTaskWorkAdapter$XJTaskWorkViewHolder）
 *    → 长按打开「单条巡检项编辑面板」
 */
public final class LongPressHooks {
    private static final String CLS_HOME_ACT = "com.supcon.mes.module_xj.ui.view.XJOfflineHomeActivity";
    private static final String CLS_AREA_ACT = "com.supcon.mes.module_xj.ui.XJTaskAreaActivity";
    private static final String CLS_DO_TASK_VH = "com.supcon.mes.module_xj.ui.adapter.XJDoTaskAdapter$XJUpDownTaskViewHolder";
    private static final String CLS_TASK_INFO_CTRL = "com.supcon.mes.module_xj.controller.XJUpdateTaskInfoController";
    private static final String CLS_TASK_AREA_VH = "com.supcon.mes.module_patrol_common.adapter.XJTaskAreaAdapter$XJTaskAreaViewHolder";
    private static final String CLS_TASK_WORK_VH = "com.supcon.mes.module_patrol_common.adapter.XJTaskWorkAdapter$XJTaskWorkViewHolder";

    private LongPressHooks() {}

    public static void install(ClassLoader cl) {
        hookActivities(cl);
        hookHomeTaskStateButton(cl);
        hookTaskWindowHeader(cl);
        hookTaskAreaCards(cl);
        hookTaskWorkCards(cl);
        XLog.i("longpress", "全部界面长按入口已安装（任务状态 / 开始结束 / 巡检点卡片 / 巡检项）");
    }

    private static void hookActivities(ClassLoader cl) {
        try {
            XposedBridge.hookAllMethods(XposedHelpers.findClass(CLS_HOME_ACT, cl), "onResume", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (p.thisObject instanceof Activity) {
                        PatrolBridge.rememberHomeActivity((Activity) p.thisObject);
                    }
                }
            });
            XposedBridge.hookAllMethods(XposedHelpers.findClass(CLS_AREA_ACT, cl), "onResume", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (p.thisObject instanceof Activity) {
                        PatrolBridge.rememberTaskAreaActivity((Activity) p.thisObject);
                    }
                }
            });
            XposedBridge.hookAllMethods(XposedHelpers.findClass(CLS_AREA_ACT, cl), "initView", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (p.thisObject instanceof Activity) {
                        PatrolBridge.rememberTaskAreaActivity((Activity) p.thisObject);
                    }
                }
            });
        } catch (Throwable t) {
            XLog.e("longpress", "hookActivities failed", t);
        }
    }

    // ---------- 1. 巡检管理：待检 / 进行中 / 已检 长按取消领取 ----------
    private static void hookHomeTaskStateButton(final ClassLoader cl) {
        Class<?> vhCls = XposedHelpers.findClass(CLS_DO_TASK_VH, cl);
        XposedBridge.hookAllMethods(vhCls, "update", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    final Object task = p.args != null && p.args.length > 0 ? p.args[0] : null;
                    if (task == null) return;
                    View tvState = safeViewField(p.thisObject, "tvState");
                    View itemView = safeViewField(p.thisObject, "itemView");
                    Runnable open = () -> {
                        Context ctx = tvState != null ? tvState.getContext() : (itemView != null ? itemView.getContext() : null);
                        PatrolDialogs.showCancelClaimDialog(ctx, cl, task);
                    };
                    bindLongClick(cl, tvState, open);
                    bindLongClick(cl, itemView, open);
                } catch (Throwable t) {
                    XLog.e("longpress", "hookHomeTaskStateButton failed", t);
                }
            }
        });
    }

    // ---------- 2. 任务窗口：开始 / 结束 / 状态 / 计划时间 长按 ----------
    private static void hookTaskWindowHeader(final ClassLoader cl) {
        Class<?> ctrlCls = XposedHelpers.findClass(CLS_TASK_INFO_CTRL, cl);
        XC_MethodHook hook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    final Object ctrl = p.thisObject;
                    final View tvStartEnd = safeViewField(ctrl, "tvStartEnd");
                    final View tvTaskState = safeViewField(ctrl, "tvTaskState");
                    final View tvTime = safeViewField(ctrl, "tvTime");

                    // 进入任务窗口时在后台静默预热服务端只读快照（断网自动静默跳过）
                    if (ModuleConfig.isCurrentUserWhitelisted(cl)) {
                        Object initTask = safeObjectField(ctrl, "taskDTO");
                        if (initTask != null) {
                            ServerSnapshotStore.fetchTaskSnapshotAsync(cl, initTask, null);
                        }
                    }

                    // 右侧按钮：开始 → 本地开始时间；结束 → 本地结束时间
                    bindLongClick(cl, tvStartEnd, () -> {
                        Object task = safeObjectField(ctrl, "taskDTO");
                        if (task == null || tvStartEnd == null) return;
                        String btnText = tvStartEnd instanceof TextView
                                ? ((TextView) tvStartEnd).getText().toString() : "";
                        String stateId = PatrolBridge.idValueId(task, "taskState");
                        boolean isStart = btnText.contains("开始") || PatrolBridge.STATE_ISSUED.equals(stateId);
                        if (isStart) {
                            PatrolDialogs.showStartTimeDialog(tvStartEnd.getContext(), cl, task);
                        } else {
                            PatrolDialogs.showEndTimeDialog(tvStartEnd.getContext(), cl, task);
                        }
                    });

                    // 顶部状态标签：
                    // - 待检 / 进行中 → 打开「设置本地实际开始时间」（进行中也可反复修改开始时间，绝不上传）
                    // - 已检 → 打开「设置本地开始与结束时间」（可同时修改开始与结束时间并校验完整时间链）
                    bindLongClick(cl, tvTaskState, () -> {
                        Object task = safeObjectField(ctrl, "taskDTO");
                        if (task == null || tvTaskState == null) return;
                        String stateId = PatrolBridge.idValueId(task, "taskState");
                        if (PatrolBridge.STATE_COMPLETED.equals(stateId)) {
                            PatrolDialogs.showCompletedStartEndDialog(tvTaskState.getContext(), cl, task);
                        } else {
                            PatrolDialogs.showStartTimeDialog(tvTaskState.getContext(), cl, task);
                        }
                    });

                    // 长按计划时间行：打开整单时间总览 & 一键随机排时间
                    bindLongClick(cl, tvTime, () -> {
                        Object task = safeObjectField(ctrl, "taskDTO");
                        if (task == null || tvTime == null) return;
                        PatrolDialogs.showScheduleOverviewDialog(tvTime.getContext(), cl, task);
                    });
                } catch (Throwable t) {
                    XLog.e("longpress", "hookTaskWindowHeader failed", t);
                }
            }
        };
        XposedBridge.hookAllMethods(ctrlCls, "updateTaskState", hook);
        XposedBridge.hookAllMethods(ctrlCls, "updateTaskInfo", hook);
    }

    // ---------- 3. 任务窗口：每个巡检点卡片长按 + 时间异常红框提示 ----------
    private static final String TAG_CARD_WRAPPER = "sdyl_area_card_wrapper";
    private static final String TAG_CARD_WARN = "sdyl_area_card_warn";
    private static final int KEY_ORIG_BG = 0x5D710001;
    private static final int KEY_OWN_LONG_CLICK = 0x5D710002;

    private static void hookTaskAreaCards(final ClassLoader cl) {
        Class<?> vhCls = XposedHelpers.findClass(CLS_TASK_AREA_VH, cl);
        XposedBridge.hookAllMethods(vhCls, "update", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    final Object area = p.args != null && p.args.length > 0 ? p.args[0] : null;
                    if (area == null) return;
                    final View card = safeViewField(p.thisObject, "taskAreaItem");
                    final View itemView = safeViewField(p.thisObject, "itemView");
                    final View tvUpload = safeViewField(p.thisObject, "tvAreaUpload");
                    final Context ctx = card != null ? card.getContext() : (itemView != null ? itemView.getContext() : null);

                    Runnable openEditor = () -> {
                        String tableNo = PatrolBridge.str(area, "tableNo");
                        Object task = PatrolBridge.getTaskByTableNo(cl, tableNo);
                        XLog.i("longpress", "巡检点长按触发: " + PatrolBridge.str(area, "name")
                                + " (" + tableNo + "/" + PatrolBridge.str(area, "id") + ")");
                        PatrolDialogs.showAreaEditDialog(ctx, cl, task, area);
                    };

                    bindLongClick(cl, card, openEditor);
                    bindLongClick(cl, itemView, openEditor);
                    bindLongClick(cl, tvUpload, openEditor);

                    // 增强建议 3：直接在巡检点卡片上标红时间间隔异常 / 超计划窗口 / 异常项 / 未完成项
                    applyAreaCardWarnings(cl, p.thisObject, area, card, ctx);
                } catch (Throwable t) {
                    XLog.e("longpress", "hookTaskAreaCards failed", t);
                }
            }
        });
    }

    private static void applyAreaCardWarnings(
            ClassLoader cl,
            Object holder,
            Object area,
            View card,
            Context ctx
    ) {
        if (card == null || ctx == null) return;
        if (!ModuleConfig.isCurrentUserWhitelisted(cl)) {
            ViewGroup parent = card.getParent() instanceof ViewGroup ? (ViewGroup) card.getParent() : null;
            if (parent != null && TAG_CARD_WRAPPER.equals(parent.getTag())) {
                if (parent.getTag(KEY_ORIG_BG) instanceof Drawable) {
                    parent.setBackground((Drawable) parent.getTag(KEY_ORIG_BG));
                }
                View warnView = parent.findViewWithTag(TAG_CARD_WARN);
                if (warnView != null) warnView.setVisibility(View.GONE);
            }
            return;
        }
        UiKit.syncHostColors(ctx);

        String tableNo = PatrolBridge.str(area, "tableNo");
        Object task = PatrolBridge.getTaskByTableNo(cl, tableNo);

        List<?> rawAreas = null;
        try {
            Object adapter = XposedHelpers.getObjectField(holder, "this$0");
            if (adapter != null) {
                Object listObj = XposedHelpers.callMethod(adapter, "getList");
                if (listObj instanceof List) rawAreas = (List<?>) listObj;
            }
        } catch (Throwable ignored) {}
        if (rawAreas == null || rawAreas.isEmpty()) {
            rawAreas = PatrolBridge.getTaskAreas(cl, tableNo);
        }

        List<TimeRules.AreaSnapshot> snapshots = new ArrayList<>();
        TimeRules.AreaSnapshot targetSnap = toSnapshot(area);
        for (Object a : rawAreas) {
            if (a != null) snapshots.add(toSnapshot(a));
        }

        List<String> warnings = TimeRules.evaluateAreaWarnings(
                targetSnap,
                snapshots,
                PatrolBridge.longField(task, "startTime"),
                PatrolBridge.longField(task, "endTime"),
                PatrolBridge.longField(task, "actualStartTime"),
                PatrolBridge.longField(task, "actualEndTime")
        );

        // 首次绑定时把 taskAreaItem 包进一个垂直 LinearLayout（保持原有宽高与边距），
        // 卡片背景移到外层容器，警告条插在底部，绝对不与原有文字重叠且回收安全。
        LinearLayout wrapper = ensureCardWrapper(card, ctx);
        View bgTarget = wrapper != null ? wrapper : card;
        TextView warnView = wrapper != null ? (TextView) wrapper.findViewWithTag(TAG_CARD_WARN) : null;

        Object savedBg = bgTarget.getTag(KEY_ORIG_BG);
        if (savedBg == null) {
            Drawable orig = bgTarget.getBackground();
            if (orig != null) bgTarget.setTag(KEY_ORIG_BG, orig);
        }

        if (warnings.isEmpty()) {
            if (bgTarget.getTag(KEY_ORIG_BG) instanceof Drawable) {
                bgTarget.setBackground((Drawable) bgTarget.getTag(KEY_ORIG_BG));
            }
            if (warnView != null) warnView.setVisibility(View.GONE);
            return;
        }

        bgTarget.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_SURFACE, 10, UiKit.COLOR_DANGER, 2));
        if (warnView != null) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < warnings.size(); i++) {
                if (i > 0) sb.append("\n");
                sb.append("⚠ ").append(warnings.get(i));
            }
            warnView.setText(sb.toString());
            warnView.setVisibility(View.VISIBLE);
        }
    }

    private static LinearLayout ensureCardWrapper(View card, Context ctx) {
        ViewGroup parent = card.getParent() instanceof ViewGroup ? (ViewGroup) card.getParent() : null;
        if (parent == null) return null;
        if (TAG_CARD_WRAPPER.equals(parent.getTag()) && parent instanceof LinearLayout) {
            return (LinearLayout) parent;
        }
        if (!(parent instanceof LinearLayout)) {
            return null;
        }
        int idx = parent.indexOfChild(card);
        if (idx < 0) return null;

        ViewGroup.LayoutParams origLp = card.getLayoutParams();
        Drawable origBg = card.getBackground();

        parent.removeViewAt(idx);

        LinearLayout wrapper = new LinearLayout(ctx);
        wrapper.setTag(TAG_CARD_WRAPPER);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        wrapper.setLayoutParams(origLp);
        if (origBg != null) {
            wrapper.setBackground(origBg);
            wrapper.setTag(KEY_ORIG_BG, origBg);
        }

        card.setBackground(null);
        card.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        wrapper.addView(card);

        TextView warn = new TextView(ctx);
        warn.setTag(TAG_CARD_WARN);
        warn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        warn.setTextColor(UiKit.COLOR_DANGER);
        warn.setLineSpacing(UiKit.dp(ctx, 2), 1.0f);
        warn.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_DANGER_SOFT, 6, 0, 0));
        warn.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 6), UiKit.dp(ctx, 10), UiKit.dp(ctx, 6));
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.setMargins(UiKit.dp(ctx, 10), 0, UiKit.dp(ctx, 10), UiKit.dp(ctx, 10));
        warn.setLayoutParams(wlp);
        warn.setVisibility(View.GONE);
        wrapper.addView(warn);

        parent.addView(wrapper, idx);
        return wrapper;
    }

    private static TimeRules.AreaSnapshot toSnapshot(Object area) {
        return new TimeRules.AreaSnapshot(
                PatrolBridge.str(area, "id"),
                PatrolBridge.str(area, "name"),
                PatrolBridge.boolField(area, "isSigned"),
                PatrolBridge.longField(area, "cardTime"),
                PatrolBridge.intField(area, "finishNum"),
                PatrolBridge.intField(area, "totalNum"),
                PatrolBridge.intField(area, "abnormalNum")
        );
    }

    // ---------- 4. 巡检项子页：单条巡检项长按 ----------
    private static void hookTaskWorkCards(final ClassLoader cl) {
        Class<?> vhCls = XposedHelpers.findClass(CLS_TASK_WORK_VH, cl);
        XposedBridge.hookAllMethods(vhCls, "update", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    final Object work = p.args != null && p.args.length > 0 ? p.args[0] : null;
                    if (work == null) return;
                    View itemView = safeViewField(p.thisObject, "itemView");
                    View customValue = null;
                    Object detail = safeObjectField(p.thisObject, "tvDetail");
                    if (detail != null) {
                        customValue = safeViewField(detail, "customValue");
                        if (customValue == null) {
                            try {
                                customValue = (View) XposedHelpers.callMethod(detail, "getCustomValue");
                            } catch (Throwable ignored) {}
                        }
                    }
                    final Context ctx = itemView != null ? itemView.getContext()
                            : (customValue != null ? customValue.getContext() : null);
                    Runnable open = () -> PatrolDialogs.showWorkItemEditDialog(ctx, cl, work);
                    bindLongClick(cl, itemView, open);
                    bindLongClick(cl, customValue, open);
                } catch (Throwable t) {
                    XLog.e("longpress", "hookTaskWorkCards failed", t);
                }
            }
        });
    }

    private static void bindLongClick(final ClassLoader cl, View v, final Runnable action) {
        if (v == null || action == null) return;
        if (!ModuleConfig.isCurrentUserWhitelisted(cl)) {
            if (Boolean.TRUE.equals(v.getTag(KEY_OWN_LONG_CLICK))) {
                v.setOnLongClickListener(null);
                v.setLongClickable(false);
                v.setTag(KEY_OWN_LONG_CLICK, null);
            }
            return;
        }
        v.setTag(KEY_OWN_LONG_CLICK, Boolean.TRUE);
        v.setLongClickable(true);
        v.setOnLongClickListener(view -> {
            if (!ModuleConfig.isCurrentUserWhitelisted(cl)) {
                return false;
            }
            try {
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                action.run();
            } catch (Throwable t) {
                XLog.e("longpress", "longClick action crashed", t);
            }
            return true;
        });
    }

    private static View safeViewField(Object obj, String name) {
        Object v = safeObjectField(obj, name);
        return v instanceof View ? (View) v : null;
    }

    private static Object safeObjectField(Object obj, String name) {
        if (obj == null) return null;
        try {
            return XposedHelpers.getObjectField(obj, name);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
