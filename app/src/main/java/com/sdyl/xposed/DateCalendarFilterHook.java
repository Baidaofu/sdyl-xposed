package com.sdyl.xposed;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CalendarView;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.TextView;

import java.lang.reflect.Proxy;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 顶部时间筛选栏长按日历筛选（支持任意历史日期！）：
 * - 覆盖「离线巡检 → 巡检管理（XJOfflineHomeActivity）」与「离线巡检 → 领取任务（XJGetUploadTasksActivity, isGet=true）」；
 * - 长按顶部时间筛选栏任意选项（全部 / 今天 / 本周 / 本月 / 自定义）弹出原生风格月历，可点选昨天、前天或任意过去日期；
 * - 通过原版在线接口 /msService/PATROL/getMyTaskListArea 按毫秒时间窗精确查询指定日期的任务：
 *   * 领取任务页（XJ_GET）：查该日所有未领取（PATROL_taskState/notIssued）任务，找回前一天漏领的任务；
 *   * 巡检管理页（XJ_DOING）：查该日已领取 / 进行中 / 已完成任务，并合并本机离线与归档记录（断网也可看本地历史）。
 * - 短按原版「全部 / 今天 / 本周 / 本月」自动清除日历筛选，恢复原版行为。
 */
public final class DateCalendarFilterHook {
    private static final String CLS_HOME_ACT = "com.supcon.mes.module_xj.ui.view.XJOfflineHomeActivity";
    private static final String CLS_GET_ACT = "com.supcon.mes.module_xj.ui.view.XJGetUploadTasksActivity";
    private static final String CLS_TASK_LIST_CTRL = "com.supcon.mes.module_xj.controller.XJTaskListController";
    private static final String CLS_HOME_DATE_CTRL = "com.supcon.mes.module_xj.controller.XJTaskDateFilterController";
    private static final String CLS_COMMON_DATE_CTRL = "com.supcon.mes.middleware.controller.DateFilterController";
    private static final String CLS_API = "com.supcon.mes.mbap.network.Api";
    private static final String CLS_ONLINE_API = "com.supcon.mes.module_patrol_online.network.ApiService";
    private static final String CLS_ONLINE_BO = "com.supcon.mes.module_patrol_online.bean.bo.XJGetTaskListBO";
    private static final String CLS_RX_SCHED = "com.supcon.common.com_http.util.RxSchedulers";
    private static final String CLS_CONSUMER = "io.reactivex.functions.Consumer";

    private static final String TAG_DATE_BANNER = "sdyl_calendar_filter_banner";
    private static final String TAG_BANNER_LABEL = "sdyl_calendar_filter_label";
    private static final int KEY_OWN_LONG_CLICK = 0x5D710020;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public static final class SelectedDay {
        public final int year;
        public final int month; // 0-based Calendar.MONTH
        public final int day;
        public final long dayStartMs;
        public final long dayEndMs;
        public final String label;

        public SelectedDay(int year, int month, int day) {
            this.year = year;
            this.month = month;
            this.day = day;
            Calendar c = Calendar.getInstance();
            c.set(Calendar.YEAR, year);
            c.set(Calendar.MONTH, month);
            c.set(Calendar.DAY_OF_MONTH, day);
            c.set(Calendar.HOUR_OF_DAY, 0);
            c.set(Calendar.MINUTE, 0);
            c.set(Calendar.SECOND, 0);
            c.set(Calendar.MILLISECOND, 0);
            this.dayStartMs = c.getTimeInMillis();
            c.set(Calendar.HOUR_OF_DAY, 23);
            c.set(Calendar.MINUTE, 59);
            c.set(Calendar.SECOND, 59);
            c.set(Calendar.MILLISECOND, 999);
            this.dayEndMs = c.getTimeInMillis();
            this.label = String.format(Locale.CHINA, "%04d-%02d-%02d", year, month + 1, day);
        }

        public static SelectedDay fromMillis(long ms) {
            Calendar c = Calendar.getInstance();
            c.setTimeInMillis(ms);
            return new SelectedDay(c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH));
        }

        public static SelectedDay offsetDays(int deltaDays) {
            Calendar c = Calendar.getInstance();
            c.add(Calendar.DAY_OF_MONTH, deltaDays);
            return new SelectedDay(c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH));
        }

        public String weekdayText() {
            return new SimpleDateFormat("EEEE", Locale.CHINA).format(new Date(dayStartMs));
        }
    }

    /** 每个 XJTaskListController 当前生效的自定义日历日期 */
    private static final Map<Object, SelectedDay> ACTIVE_DAY_BY_CTRL =
            Collections.synchronizedMap(new WeakHashMap<Object, SelectedDay>());
    /** 每个 Activity 对应的 XJTaskListController，便于短按原版按钮时同步清理 */
    private static final Map<Activity, Object> CTRL_BY_ACT =
            Collections.synchronizedMap(new WeakHashMap<Activity, Object>());

    private DateCalendarFilterHook() {}

    public static boolean hasCustomDay(Object taskListCtrl) {
        return taskListCtrl != null && ACTIVE_DAY_BY_CTRL.get(taskListCtrl) != null;
    }

    public static void install(final ClassLoader cl) {
        hookHomeActivity(cl);
        hookGetTaskActivity(cl);
        hookDateFilterControllers(cl);
        hookTaskListQuery(cl);
        XLog.i("calendar", "巡检管理 & 领取任务顶部时间筛选长按日历 hook 已安装");
    }

    private static void hookHomeActivity(final ClassLoader cl) {
        Class<?> cls = PatrolBridge.cls(cl, CLS_HOME_ACT);
        XC_MethodHook bindHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    if (p.thisObject instanceof Activity) {
                        syncActivityFilterBar((Activity) p.thisObject, cl, false);
                    }
                } catch (Throwable t) {
                    XLog.e("calendar", "bind home date filter failed", t);
                }
            }
        };
        XposedBridge.hookAllMethods(cls, "initListener", bindHook);
        XposedBridge.hookAllMethods(cls, "onResume", bindHook);
    }

    private static void hookGetTaskActivity(final ClassLoader cl) {
        Class<?> cls = PatrolBridge.cls(cl, CLS_GET_ACT);
        XC_MethodHook bindHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    if (!(p.thisObject instanceof Activity)) return;
                    boolean isGet = PatrolBridge.boolField(p.thisObject, "isGet");
                    if (!isGet) return;
                    syncActivityFilterBar((Activity) p.thisObject, cl, true);
                } catch (Throwable t) {
                    XLog.e("calendar", "bind getTask date filter failed", t);
                }
            }
        };
        XposedBridge.hookAllMethods(cls, "initListener", bindHook);
        XposedBridge.hookAllMethods(cls, "onResume", bindHook);
    }

    /** 短按原版「全部/今天/本周/本月」时，自动清除自定义日历日期并隐藏状态条 */
    private static void hookDateFilterControllers(final ClassLoader cl) {
        XC_MethodHook clearOnNormalTap = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    Object ctxObj = XposedHelpers.getObjectField(p.thisObject, "context");
                    if (ctxObj instanceof Activity) {
                        clearCustomDayForActivity((Activity) ctxObj, false);
                    }
                } catch (Throwable ignored) {}
            }
        };
        try {
            XposedBridge.hookAllMethods(PatrolBridge.cls(cl, CLS_HOME_DATE_CTRL), "getDates", clearOnNormalTap);
        } catch (Throwable t) {
            XLog.e("calendar", "hook XJTaskDateFilterController.getDates failed", t);
        }
        try {
            XposedBridge.hookAllMethods(PatrolBridge.cls(cl, CLS_COMMON_DATE_CTRL), "getDates", clearOnNormalTap);
        } catch (Throwable t) {
            XLog.e("calendar", "hook DateFilterController.getDates failed", t);
        }
    }

    private static void syncActivityFilterBar(final Activity act, final ClassLoader cl, final boolean isGetPage) {
        Object ctrl = getTaskListController(act, cl);
        if (ctrl != null) {
            CTRL_BY_ACT.put(act, ctrl);
        }

        String pkg = act.getPackageName();
        int idGroup = act.getResources().getIdentifier("dateFilterGroup", "id", pkg);
        if (idGroup == 0) return;
        View groupView = act.findViewById(idGroup);
        if (!(groupView instanceof ViewGroup)) return;

        boolean allowed = ModuleConfig.isCurrentUserWhitelisted(cl);
        List<View> targets = new ArrayList<>();
        targets.add(groupView);
        ViewGroup vg = (ViewGroup) groupView;
        for (int i = 0; i < vg.getChildCount(); i++) {
            targets.add(vg.getChildAt(i));
        }
        int idCustomDate = act.getResources().getIdentifier("dateFilterCustomDate", "id", pkg);
        if (idCustomDate != 0) {
            View cv = act.findViewById(idCustomDate);
            if (cv != null) targets.add(cv);
        }
        if (groupView.getParent() instanceof View) {
            targets.add((View) groupView.getParent());
        }

        if (!allowed) {
            for (View v : targets) {
                if (Boolean.TRUE.equals(v.getTag(KEY_OWN_LONG_CLICK))) {
                    v.setOnLongClickListener(null);
                    v.setLongClickable(false);
                    v.setTag(KEY_OWN_LONG_CLICK, null);
                }
            }
            if (ctrl != null) ACTIVE_DAY_BY_CTRL.remove(ctrl);
            hideBanner(act);
            return;
        }

        View.OnLongClickListener listener = v -> {
            if (!ModuleConfig.isCurrentUserWhitelisted(cl)) return false;
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            showCalendarPickerDialog(act, cl, isGetPage);
            return true;
        };
        for (View v : targets) {
            v.setTag(KEY_OWN_LONG_CLICK, Boolean.TRUE);
            v.setLongClickable(true);
            v.setOnLongClickListener(listener);
        }

        // 若该页已有选中的历史日期，确保提示条显示正确
        SelectedDay current = ctrl != null ? ACTIVE_DAY_BY_CTRL.get(ctrl) : null;
        if (current != null) {
            showBanner(act, cl, isGetPage, current);
        }
    }

    private static void showCalendarPickerDialog(final Activity act, final ClassLoader cl, final boolean isGetPage) {
        UiKit.syncHostColors(act);
        final Object ctrl = getTaskListController(act, cl);
        SelectedDay existing = ctrl != null ? ACTIVE_DAY_BY_CTRL.get(ctrl) : null;
        final SelectedDay[] picked = {existing != null ? existing : SelectedDay.offsetDays(0)};

        LinearLayout body = new LinearLayout(act);
        body.setOrientation(LinearLayout.VERTICAL);

        final TextView tvSelected = UiKit.banner(
                act,
                formatPickedSummary(picked[0], isGetPage),
                UiKit.COLOR_PRIMARY_SOFT,
                UiKit.COLOR_PRIMARY);
        body.addView(tvSelected);

        // 快捷历史日期按钮：昨天 / 前天 / 3天前 / 今天
        int calTheme = NightModeHook.isNightActive(act)
                ? android.R.style.Theme_DeviceDefault_Dialog
                : android.R.style.Theme_DeviceDefault_Light_Dialog;
        final CalendarView calendarView = new CalendarView(new ContextThemeWrapper(act, calTheme));
        LinearLayout quickRow = new LinearLayout(act);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qlp.topMargin = UiKit.dp(act, 8);
        qlp.bottomMargin = UiKit.dp(act, 4);
        quickRow.setLayoutParams(qlp);

        final String[] labels = {"昨天", "前天", "3天前", "今天"};
        final int[] offsets = {-1, -2, -3, 0};
        for (int i = 0; i < labels.length; i++) {
            final int delta = offsets[i];
            TextView chip = new TextView(act);
            chip.setText(labels[i]);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            chip.setTextColor(UiKit.COLOR_PRIMARY);
            chip.setGravity(Gravity.CENTER);
            chip.setBackground(UiKit.roundedRect(act, UiKit.COLOR_PRIMARY_SOFT, 6, 0, 0));
            chip.setPadding(UiKit.dp(act, 6), UiKit.dp(act, 7), UiKit.dp(act, 6), UiKit.dp(act, 7));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) clp.leftMargin = UiKit.dp(act, 6);
            chip.setLayoutParams(clp);
            chip.setOnClickListener(v -> {
                picked[0] = SelectedDay.offsetDays(delta);
                calendarView.setDate(picked[0].dayStartMs, true, true);
                tvSelected.setText(formatPickedSummary(picked[0], isGetPage));
            });
            quickRow.addView(chip);
        }
        body.addView(quickRow);

        calendarView.setDate(picked[0].dayStartMs, false, true);
        calendarView.setOnDateChangeListener((view, year, month, dayOfMonth) -> {
            picked[0] = new SelectedDay(year, month, dayOfMonth);
            tvSelected.setText(formatPickedSummary(picked[0], isGetPage));
        });
        LinearLayout.LayoutParams cvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cvLp.topMargin = UiKit.dp(act, 4);
        calendarView.setLayoutParams(cvLp);
        body.addView(calendarView);

        final Dialog[] holder = new Dialog[1];
        holder[0] = UiKit.showCardDialog(
                act,
                isGetPage ? "按具体日期查找未领取任务" : "按具体日期筛选巡检任务",
                "支持查看任意过去日期（原版默认仅限当天）",
                body,
                "查询该日",
                UiKit.COLOR_PRIMARY,
                v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    applyCustomDay(act, cl, isGetPage, picked[0]);
                },
                existing != null ? "清除筛选" : null,
                existing != null ? v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    clearCustomDayForActivity(act, true);
                } : null
        );
    }

    private static String formatPickedSummary(SelectedDay d, boolean isGetPage) {
        return "已选日期：" + d.label + "（" + d.weekdayText() + "） · "
                + (isGetPage ? "查询当日未领取任务" : "查询当日全部巡检任务");
    }

    private static void applyCustomDay(Activity act, ClassLoader cl, boolean isGetPage, SelectedDay day) {
        Object ctrl = getTaskListController(act, cl);
        if (ctrl == null) {
            UiKit.toast(act, "未找到任务列表控制器");
            return;
        }
        CTRL_BY_ACT.put(act, ctrl);
        ACTIVE_DAY_BY_CTRL.put(ctrl, day);
        showBanner(act, cl, isGetPage, day);

        // 取消原版单选高亮以免误导当前是「今天/全部」
        try {
            int idGroup = act.getResources().getIdentifier("dateFilterGroup", "id", act.getPackageName());
            View g = idGroup != 0 ? act.findViewById(idGroup) : null;
            if (g instanceof RadioGroup) {
                ((RadioGroup) g).clearCheck();
            }
        } catch (Throwable ignored) {}

        triggerActivityRefresh(act);
    }

    private static void clearCustomDayForActivity(Activity act, boolean triggerRefresh) {
        Object ctrl = CTRL_BY_ACT.get(act);
        if (ctrl != null) {
            ACTIVE_DAY_BY_CTRL.remove(ctrl);
        }
        hideBanner(act);
        if (triggerRefresh) {
            triggerActivityRefresh(act);
        }
    }

    private static void triggerActivityRefresh(Activity act) {
        try {
            Object refreshCtrl = XposedHelpers.getObjectField(act, "refreshListController");
            if (refreshCtrl != null) {
                XposedHelpers.callMethod(refreshCtrl, "refreshBegin");
            }
        } catch (Throwable t) {
            XLog.e("calendar", "triggerActivityRefresh failed", t);
        }
    }

    private static void showBanner(final Activity act, final ClassLoader cl, final boolean isGetPage, SelectedDay day) {
        View decor = act.getWindow() == null ? null : act.getWindow().getDecorView();
        if (decor == null) return;
        View existing = decor.findViewWithTag(TAG_DATE_BANNER);
        if (existing != null) {
            View tv = existing.findViewWithTag(TAG_BANNER_LABEL);
            if (tv instanceof TextView) {
                ((TextView) tv).setText("日期筛选：" + day.label + "（" + day.weekdayText() + "）");
            }
            existing.setVisibility(View.VISIBLE);
            return;
        }

        // 找到顶部时间筛选栏在根垂直 LinearLayout 中的位置，紧贴其下方插入提示条
        int idGroup = act.getResources().getIdentifier("dateFilterGroup", "id", act.getPackageName());
        View groupView = idGroup != 0 ? act.findViewById(idGroup) : null;
        if (groupView == null) return;
        View filterBar = groupView.getParent() instanceof View ? (View) groupView.getParent() : groupView;
        ViewGroup root = filterBar.getParent() instanceof ViewGroup ? (ViewGroup) filterBar.getParent() : null;
        if (!(root instanceof LinearLayout)) return;
        int insertIdx = root.indexOfChild(filterBar) + 1;

        UiKit.syncHostColors(act);
        LinearLayout bar = new LinearLayout(act);
        bar.setTag(TAG_DATE_BANNER);
        NightModeHook.markManagedDark(bar);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(UiKit.COLOR_PRIMARY_SOFT);
        bar.setPadding(UiKit.dp(act, 14), UiKit.dp(act, 7), UiKit.dp(act, 12), UiKit.dp(act, 7));
        bar.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView label = new TextView(act);
        label.setTag(TAG_BANNER_LABEL);
        label.setText("日期筛选：" + day.label + "（" + day.weekdayText() + "）");
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setTextColor(UiKit.COLOR_PRIMARY);
        label.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(label);

        TextView btnChange = new TextView(act);
        btnChange.setText("切换");
        btnChange.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btnChange.setTextColor(UiKit.COLOR_PRIMARY);
        btnChange.setPadding(UiKit.dp(act, 10), UiKit.dp(act, 3), UiKit.dp(act, 10), UiKit.dp(act, 3));
        btnChange.setBackground(UiKit.roundedRect(act, UiKit.COLOR_SURFACE, 5, UiKit.COLOR_PRIMARY, 1));
        btnChange.setOnClickListener(v -> showCalendarPickerDialog(act, cl, isGetPage));
        bar.addView(btnChange);

        TextView btnClear = new TextView(act);
        btnClear.setText("清除");
        btnClear.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btnClear.setTextColor(UiKit.COLOR_DANGER);
        btnClear.setPadding(UiKit.dp(act, 10), UiKit.dp(act, 3), UiKit.dp(act, 10), UiKit.dp(act, 3));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = UiKit.dp(act, 8);
        btnClear.setLayoutParams(clp);
        btnClear.setOnClickListener(v -> clearCustomDayForActivity(act, true));
        bar.addView(btnClear);

        root.addView(bar, insertIdx);
    }

    private static void hideBanner(Activity act) {
        if (act == null || act.getWindow() == null) return;
        View existing = act.getWindow().getDecorView().findViewWithTag(TAG_DATE_BANNER);
        if (existing != null) {
            existing.setVisibility(View.GONE);
        }
    }

    private static Object getTaskListController(Activity act, ClassLoader cl) {
        try {
            return XposedHelpers.callMethod(act, "getController", PatrolBridge.cls(cl, CLS_TASK_LIST_CTRL));
        } catch (Throwable ignored) {
            return null;
        }
    }

    // -------------------------------------------------------------------------
    // 拦截 XJTaskListController.getTaskList：当选择了日历日期时按具体日期查询
    // -------------------------------------------------------------------------

    private static void hookTaskListQuery(final ClassLoader cl) {
        Class<?> ctrlCls = PatrolBridge.cls(cl, CLS_TASK_LIST_CTRL);
        XposedBridge.hookAllMethods(ctrlCls, "getTaskList", new XC_MethodReplacement() {
            @Override
            protected Object replaceHookedMethod(MethodHookParam p) {
                try {
                    if (ModuleConfig.isCurrentUserWhitelisted(cl)
                            && p.args != null && p.args.length >= 2) {
                        Object ctrl = p.thisObject;
                        SelectedDay day = ACTIVE_DAY_BY_CTRL.get(ctrl);
                        String listType = String.valueOf(p.args[1]);
                        if (day != null && ("XJ_GET".equals(listType) || "XJ_DOING".equals(listType))) {
                            int pageNo = p.args[0] instanceof Integer ? (Integer) p.args[0] : 1;
                            if (pageNo <= 1) {
                                queryTasksForSelectedDay(ctrl, cl, listType, day);
                            }
                            return null;
                        }
                    }
                    return XposedBridge.invokeOriginalMethod(p.method, p.thisObject, p.args);
                } catch (Throwable t) {
                    XLog.e("calendar", "getTaskList hook failed", t);
                    try {
                        return XposedBridge.invokeOriginalMethod(p.method, p.thisObject, p.args);
                    } catch (Throwable ignored) {
                        return null;
                    }
                }
            }
        });
    }

    private static void queryTasksForSelectedDay(
            final Object ctrl,
            final ClassLoader cl,
            final String listType,
            final SelectedDay day
    ) {
        try {
            XposedHelpers.setObjectField(ctrl, "listType", listType);
            final boolean isGet = "XJ_GET".equals(listType);
            String states;
            if (isGet) {
                states = PatrolBridge.STATE_NOT_ISSUED;
            } else if (ModuleConfig.isShowCompleted()) {
                states = PatrolBridge.STATE_ISSUED + "," + PatrolBridge.STATE_RUNNING + "," + PatrolBridge.STATE_COMPLETED;
            } else {
                states = PatrolBridge.STATE_ISSUED + "," + PatrolBridge.STATE_RUNNING;
            }

            Object api = XposedHelpers.callStaticMethod(PatrolBridge.cls(cl, CLS_API), "getInstance");
            Object retrofit = XposedHelpers.getObjectField(api, "retrofit");
            Object service = XposedHelpers.callMethod(retrofit, "create", PatrolBridge.cls(cl, CLS_ONLINE_API));

            Object bo = XposedHelpers.newInstance(PatrolBridge.cls(cl, CLS_ONLINE_BO));
            Object account = XposedHelpers.callStaticMethod(PatrolBridge.cls(cl, PatrolBridge.CLS_APP), "getAccountInfo");
            if (account == null) {
                deliverFallback(ctrl, cl, listType, day, "未获取到登录账号信息");
                return;
            }
            XposedHelpers.setObjectField(bo, "staffId", XposedHelpers.callMethod(account, "getStaffId"));
            XposedHelpers.setObjectField(bo, "taskStates", states);
            XposedHelpers.setObjectField(bo, "startTime", String.valueOf(day.dayStartMs));
            XposedHelpers.setObjectField(bo, "endTime", String.valueOf(day.dayEndMs));
            XposedHelpers.setIntField(bo, "pageNo", 1);
            XposedHelpers.setIntField(bo, "pageSize", 500);
            XposedHelpers.setBooleanField(bo, "paging", true);

            XLog.i("calendar", "query " + listType + " day=" + day.label + " states=" + states);
            Object flowable = XposedHelpers.callMethod(service, "getTaskList", bo);
            Object transformer = XposedHelpers.callStaticMethod(PatrolBridge.cls(cl, CLS_RX_SCHED), "io_main");
            flowable = XposedHelpers.callMethod(flowable, "compose", transformer);

            Class<?> consumerCls = PatrolBridge.cls(cl, CLS_CONSUMER);
            Object onNext = Proxy.newProxyInstance(cl, new Class<?>[]{consumerCls}, (proxy, method, args) -> {
                if ("accept".equals(method.getName()) && args != null && args.length >= 1) {
                    handleDayQuerySuccess(ctrl, cl, listType, day, args[0]);
                }
                return null;
            });
            Object onError = Proxy.newProxyInstance(cl, new Class<?>[]{consumerCls}, (proxy, method, args) -> {
                if ("accept".equals(method.getName())) {
                    String err = args != null && args.length > 0 && args[0] != null ? String.valueOf(args[0]) : "网络异常";
                    XLog.i("calendar", "day query failed (" + day.label + "): " + err);
                    deliverFallback(ctrl, cl, listType, day, null);
                }
                return null;
            });
            XposedHelpers.callMethod(flowable, "subscribe", onNext, onError);
        } catch (Throwable t) {
            XLog.e("calendar", "queryTasksForSelectedDay failed", t);
            deliverFallback(ctrl, cl, listType, day, "查询失败：" + t.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private static void handleDayQuerySuccess(
            Object ctrl,
            ClassLoader cl,
            String listType,
            SelectedDay day,
            Object entity
    ) {
        try {
            if (!day.equals(ACTIVE_DAY_BY_CTRL.get(ctrl))) return;
            List<Object> serverTasks = new ArrayList<>();
            boolean ok = entity != null && PatrolBridge.boolField(entity, "success");
            Object data = entity == null ? null : XposedHelpers.getObjectField(entity, "data");
            Object res = data == null ? null : XposedHelpers.callMethod(data, "getResult");
            if (res instanceof List) {
                ServerSnapshotStore.captureServerTasks(cl, (List<?>) res);
                for (Object item : (List<Object>) res) {
                    if (item == null) continue;
                    long st = PatrolBridge.longField(item, "startTime");
                    if (st > 0L && (st < day.dayStartMs || st > day.dayEndMs)) continue;
                    serverTasks.add(item);
                }
            }

            List<Object> finalTasks = new ArrayList<>();
            if ("XJ_GET".equals(listType)) {
                finalTasks.addAll(serverTasks);
            } else {
                // XJ_DOING：优先保留本机已有缓存（含未上传离线修改），再补充服务端拉回的历史任务
                List<Object> localAll = (List<Object>) XposedHelpers.callStaticMethod(
                        PatrolBridge.cls(cl, PatrolBridge.CLS_CACHE), "getAllTasks", (String) null);
                if (localAll != null) {
                    for (Object lt : localAll) {
                        long st = PatrolBridge.longField(lt, "startTime");
                        if (st >= day.dayStartMs && st <= day.dayEndMs) {
                            finalTasks.add(lt);
                        }
                    }
                }
                for (Object st : serverTasks) {
                    CompletedArchiveHook.cacheEphemeralTask(cl, st);
                    if (!CompletedArchiveHook.containsTableNo(finalTasks, st)) {
                        finalTasks.add(st);
                    }
                }
                if (ModuleConfig.isShowCompleted()) {
                    for (Object at : CompletedArchiveHook.loadArchivedTasksInRangeFromMemory(
                            cl, day.dayStartMs, day.dayEndMs)) {
                        if (!CompletedArchiveHook.containsTableNo(finalTasks, at)) {
                            finalTasks.add(at);
                        }
                    }
                }
            }

            postResultToController(ctrl, cl, listType, finalTasks);
            XLog.i("calendar", "delivered " + finalTasks.size() + " task(s) for " + listType + " on " + day.label
                    + " (serverOk=" + ok + ")");
        } catch (Throwable t) {
            XLog.e("calendar", "handleDayQuerySuccess failed", t);
            deliverFallback(ctrl, cl, listType, day, null);
        }
    }

    @SuppressWarnings("unchecked")
    private static void deliverFallback(
            final Object ctrl,
            final ClassLoader cl,
            final String listType,
            final SelectedDay day,
            final String customToast
    ) {
        MAIN.post(() -> {
            try {
                if (!day.equals(ACTIVE_DAY_BY_CTRL.get(ctrl))) return;
                List<Object> fallback = new ArrayList<>();
                if ("XJ_DOING".equals(listType)) {
                    List<Object> localAll = (List<Object>) XposedHelpers.callStaticMethod(
                            PatrolBridge.cls(cl, PatrolBridge.CLS_CACHE), "getAllTasks", (String) null);
                    if (localAll != null) {
                        for (Object lt : localAll) {
                            long st = PatrolBridge.longField(lt, "startTime");
                            if (st >= day.dayStartMs && st <= day.dayEndMs) {
                                fallback.add(lt);
                            }
                        }
                    }
                    if (ModuleConfig.isShowCompleted()) {
                        for (Object at : CompletedArchiveHook.loadArchivedTasksInRangeFromMemory(
                                cl, day.dayStartMs, day.dayEndMs)) {
                            if (!CompletedArchiveHook.containsTableNo(fallback, at)) {
                                fallback.add(at);
                            }
                        }
                    }
                }
                postResultToController(ctrl, cl, listType, fallback);
                Context ctx = ModuleConfig.appContext();
                if (ctx != null) {
                    String msg = !TextUtils.isEmpty(customToast)
                            ? customToast
                            : ("XJ_GET".equals(listType)
                            ? ("查询 " + day.label + " 未领取任务失败（需联网）")
                            : ("当前离线，仅显示本地 " + day.label + " 任务（" + fallback.size() + " 条）"));
                    UiKit.toast(ctx, msg);
                }
            } catch (Throwable t) {
                XLog.e("calendar", "deliverFallback failed", t);
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void postResultToController(Object ctrl, ClassLoader cl, String listType, List<Object> tasks) {
        List<Object> routes = (List<Object>) XposedHelpers.getObjectField(ctrl, "routes");
        List<Object> networkTasks = (List<Object>) XposedHelpers.getObjectField(ctrl, "networkTasks");
        if (routes != null) routes.clear();
        if (networkTasks != null) {
            networkTasks.clear();
            networkTasks.addAll(tasks);
        }
        XposedHelpers.callMethod(ctrl, "reorganizeData");
        Object ev = XposedHelpers.newInstance(
                PatrolBridge.cls(cl, PatrolBridge.CLS_BASE_EVENT), listType, routes);
        Object bus = XposedHelpers.callStaticMethod(PatrolBridge.cls(cl, PatrolBridge.CLS_EVENT_BUS), "getDefault");
        XposedHelpers.callMethod(bus, "post", ev);
    }
}
