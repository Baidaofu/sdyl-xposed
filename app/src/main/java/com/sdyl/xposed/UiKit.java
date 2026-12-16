package com.sdyl.xposed;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.reflect.Proxy;

import de.robv.android.xposed.XposedHelpers;

/**
 * 融入原版「安全管控平台」视觉体系的原生 UI 工具库：
 * - 动态读取宿主 R.color.themeColor / xjBtnRedColor / xjBtnGreenColor（默认 #2273DA / #FF6059 / #2BA966）
 * - 复用原版 com.supcon.common.view.view.SwitchButton 控件，视觉与原版设置页/弹窗完全统一
 * - 采用原版统一的 8~10dp 圆角、#EAECEF 细分割线、#333333/#666666/#999999 文本层级与底部双按钮风格
 */
public final class UiKit {
    private static final String CLS_SWITCH_BTN = "com.supcon.common.view.view.SwitchButton";
    private static final String CLS_SWITCH_LISTENER =
            "com.supcon.common.view.view.SwitchButton$OnCheckedChangeListener";

    public static volatile int COLOR_PRIMARY = Color.parseColor("#2273DA");
    public static volatile int COLOR_PRIMARY_SOFT = Color.parseColor("#EBF3FE");
    public static volatile int COLOR_DANGER = Color.parseColor("#FF6059");
    public static volatile int COLOR_DANGER_SOFT = Color.parseColor("#FFF1F0");
    public static volatile int COLOR_SUCCESS = Color.parseColor("#2BA966");
    public static volatile int COLOR_SUCCESS_SOFT = Color.parseColor("#ECF8F1");
    public static volatile int COLOR_WARN = Color.parseColor("#D48806");
    public static volatile int COLOR_WARN_SOFT = Color.parseColor("#FFFBE6");

    public static volatile int COLOR_SURFACE = Color.parseColor("#FFFFFF");
    public static volatile int COLOR_CARD_BG = Color.parseColor("#F5F6F8");
    public static volatile int COLOR_PAGE_BG = Color.parseColor("#F2F3F5");
    public static volatile int COLOR_BORDER = Color.parseColor("#DCDFE6");
    public static volatile int COLOR_DIVIDER = Color.parseColor("#ECEEF2");
    public static volatile int COLOR_TEXT = Color.parseColor("#333333");
    public static volatile int COLOR_MUTED = Color.parseColor("#666666");
    public static volatile int COLOR_HINT = Color.parseColor("#999999");

    private static volatile int hostPrimary = Color.parseColor("#2273DA");
    private static volatile int hostDanger = Color.parseColor("#FF6059");
    private static volatile int hostSuccess = Color.parseColor("#2BA966");
    private static volatile boolean hostColorsResolved = false;
    private static volatile boolean lastAppliedNight = false;

    private UiKit() {}

    /** 从宿主 App 资源同步主题色，并按当前夜间模式动态切换深/浅双套配色。 */
    public static void syncHostColors(Context ctx) {
        if (ctx == null) return;
        if (!hostColorsResolved) {
            try {
                hostPrimary = resolveColor(ctx, "themeColor", hostPrimary);
                hostDanger = resolveColor(ctx, "xjBtnRedColor", hostDanger);
                hostSuccess = resolveColor(ctx, "xjBtnGreenColor", hostSuccess);
                hostColorsResolved = true;
            } catch (Throwable ignored) {}
        }
        boolean night = NightModeHook.isNightActive(ctx);
        if (night) {
            COLOR_PRIMARY = Color.parseColor("#4D9BFF");
            COLOR_PRIMARY_SOFT = Color.parseColor("#1B2D44");
            COLOR_DANGER = Color.parseColor("#FF6B6B");
            COLOR_DANGER_SOFT = Color.parseColor("#382024");
            COLOR_SUCCESS = Color.parseColor("#3DDC84");
            COLOR_SUCCESS_SOFT = Color.parseColor("#183327");
            COLOR_WARN = Color.parseColor("#FFB74D");
            COLOR_WARN_SOFT = Color.parseColor("#362A18");

            COLOR_SURFACE = Color.parseColor("#1B1F24");
            COLOR_CARD_BG = Color.parseColor("#232830");
            COLOR_PAGE_BG = Color.parseColor("#111418");
            COLOR_BORDER = Color.parseColor("#313945");
            COLOR_DIVIDER = Color.parseColor("#272D36");
            COLOR_TEXT = Color.parseColor("#E6ECF2");
            COLOR_MUTED = Color.parseColor("#9BA6B4");
            COLOR_HINT = Color.parseColor("#768292");
        } else {
            COLOR_PRIMARY = hostPrimary;
            COLOR_PRIMARY_SOFT = blendWithWhite(hostPrimary, 0.90f);
            COLOR_DANGER = hostDanger;
            COLOR_DANGER_SOFT = blendWithWhite(hostDanger, 0.92f);
            COLOR_SUCCESS = hostSuccess;
            COLOR_SUCCESS_SOFT = blendWithWhite(hostSuccess, 0.90f);
            COLOR_WARN = Color.parseColor("#D48806");
            COLOR_WARN_SOFT = Color.parseColor("#FFFBE6");

            COLOR_SURFACE = Color.parseColor("#FFFFFF");
            COLOR_CARD_BG = Color.parseColor("#F5F6F8");
            COLOR_PAGE_BG = Color.parseColor("#F2F3F5");
            COLOR_BORDER = Color.parseColor("#DCDFE6");
            COLOR_DIVIDER = Color.parseColor("#ECEEF2");
            COLOR_TEXT = Color.parseColor("#333333");
            COLOR_MUTED = Color.parseColor("#666666");
            COLOR_HINT = Color.parseColor("#999999");
        }
        lastAppliedNight = night;
    }

    private static int resolveColor(Context ctx, String name, int fallback) {
        int id = ctx.getResources().getIdentifier(name, "color", ctx.getPackageName());
        if (id == 0) return fallback;
        try {
            return ctx.getResources().getColor(id);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static int blendWithWhite(int color, float whiteRatio) {
        int r = (int) (Color.red(color) * (1f - whiteRatio) + 255f * whiteRatio);
        int g = (int) (Color.green(color) * (1f - whiteRatio) + 255f * whiteRatio);
        int b = (int) (Color.blue(color) * (1f - whiteRatio) + 255f * whiteRatio);
        return Color.rgb(r, g, b);
    }

    public static int dp(Context ctx, int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, ctx.getResources().getDisplayMetrics()));
    }

    public static GradientDrawable roundedRect(Context ctx, int fillColor, int radiusDp, int strokeColor, int strokeDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(fillColor);
        d.setCornerRadius(dp(ctx, radiusDp));
        if (strokeDp > 0) {
            d.setStroke(dp(ctx, strokeDp), strokeColor);
        }
        return d;
    }

    public static View divider(Context ctx, int horizontalMarginDp) {
        View v = new View(ctx);
        v.setBackgroundColor(COLOR_DIVIDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(ctx, 1)));
        if (horizontalMarginDp > 0) {
            int m = dp(ctx, horizontalMarginDp);
            lp.leftMargin = m;
            lp.rightMargin = m;
        }
        v.setLayoutParams(lp);
        return v;
    }

    public static void toast(Context ctx, String msg) {
        if (ctx == null || msg == null) return;
        try {
            Toast.makeText(ctx.getApplicationContext(), msg, Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {
            XLog.i("ui", "toast: " + msg);
        }
    }

    public static TextView sectionLabel(Context ctx, String text) {
        syncHostColors(ctx);
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setTextColor(COLOR_MUTED);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 12);
        lp.bottomMargin = dp(ctx, 6);
        tv.setLayoutParams(lp);
        return tv;
    }

    public static TextView helperText(Context ctx, String text, int color) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTextColor(color);
        tv.setLineSpacing(dp(ctx, 2), 1.0f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 4);
        tv.setLayoutParams(lp);
        return tv;
    }

    public static TextView banner(Context ctx, String text, int bgColor, int textColor) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTextColor(textColor);
        tv.setLineSpacing(dp(ctx, 2), 1.0f);
        tv.setBackground(roundedRect(ctx, bgColor, 6, blendWithWhite(textColor, 0.72f), 1));
        tv.setPadding(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 8);
        tv.setLayoutParams(lp);
        return tv;
    }

    public static EditText styledInput(Context ctx, String hint, String initial) {
        syncHostColors(ctx);
        EditText et = new EditText(ctx);
        et.setHint(hint);
        et.setHintTextColor(COLOR_HINT);
        et.setTextColor(COLOR_TEXT);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        et.setSingleLine(true);
        et.setBackground(roundedRect(ctx, COLOR_SURFACE, 6, COLOR_BORDER, 1));
        et.setPadding(dp(ctx, 11), dp(ctx, 10), dp(ctx, 11), dp(ctx, 10));
        if (!TextUtils.isEmpty(initial)) {
            et.setText(initial);
            et.setSelection(initial.length());
        }
        et.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return et;
    }

    /** 原版圆角矩形按钮（8dp 圆角，对齐 bg_themecolor_corners_10dp / bg_red_ff6059_corners_10dp） */
    public static TextView pillButton(Context ctx, String text, boolean filled, int accentColor) {
        syncHostColors(ctx);
        TextView btn = new TextView(ctx);
        btn.setText(text);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(dp(ctx, 16), dp(ctx, 9), dp(ctx, 16), dp(ctx, 9));
        if (filled) {
            btn.setTextColor(Color.WHITE);
            btn.setBackground(roundedRect(ctx, accentColor, 8, 0, 0));
        } else {
            btn.setTextColor(accentColor);
            btn.setBackground(roundedRect(ctx, COLOR_SURFACE, 8, accentColor, 1));
        }
        return btn;
    }

    /** 原版描边状态徽章（对齐 sh_xj_green_stroke / sh_xj_red_stroke / sh_xj_blue_stroke） */
    public static TextView strokeTag(Context ctx, String text, int color) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTextColor(color);
        tv.setBackground(roundedRect(ctx, COLOR_SURFACE, 12, color, 1));
        tv.setPadding(dp(ctx, 9), dp(ctx, 2), dp(ctx, 9), dp(ctx, 2));
        return tv;
    }

    public interface OnIndexSelected {
        void onSelect(int index);
    }

    /**
     * 对齐原版巡检项「是 | 否」控件的分段选择器（6dp 细边框白底 + 主题蓝选中态）。
     */
    public static LinearLayout segmentedPills(
            final Context ctx,
            final String[] options,
            int initialIndex,
            final OnIndexSelected cb
    ) {
        syncHostColors(ctx);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBackground(roundedRect(ctx, COLOR_SURFACE, 6, COLOR_BORDER, 1));
        row.setPadding(dp(ctx, 2), dp(ctx, 2), dp(ctx, 2), dp(ctx, 2));
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final TextView[] tabs = new TextView[options.length];
        final int[] cur = {Math.max(0, Math.min(options.length - 1, initialIndex))};

        final Runnable paint = () -> {
            for (int i = 0; i < tabs.length; i++) {
                boolean active = (i == cur[0]);
                tabs[i].setTextColor(active ? Color.WHITE : COLOR_TEXT);
                tabs[i].setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                tabs[i].setBackground(active
                        ? roundedRect(ctx, COLOR_PRIMARY, 5, 0, 0)
                        : null);
            }
        };

        for (int i = 0; i < options.length; i++) {
            final int idx = i;
            if (i > 0) {
                View sep = new View(ctx);
                sep.setBackgroundColor(COLOR_DIVIDER);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                        Math.max(1, dp(ctx, 1)), ViewGroup.LayoutParams.MATCH_PARENT);
                slp.topMargin = dp(ctx, 4);
                slp.bottomMargin = dp(ctx, 4);
                sep.setLayoutParams(slp);
                row.addView(sep);
            }
            TextView tv = new TextView(ctx);
            tv.setText(options[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(dp(ctx, 6), dp(ctx, 9), dp(ctx, 6), dp(ctx, 9));
            tv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tv.setOnClickListener(v -> {
                if (cur[0] != idx) {
                    cur[0] = idx;
                    paint.run();
                    if (cb != null) cb.onSelect(idx);
                }
            });
            tabs[i] = tv;
            row.addView(tv);
        }
        paint.run();
        return row;
    }

    public interface OnChecked {
        void onChanged(boolean checked);
    }

    /**
     * 优先实例化原版 com.supcon.common.view.view.SwitchButton，让开关外观与原版设置页完全一致。
     */
    public static View createNativeSwitch(Context ctx, boolean initialChecked, final OnChecked onChecked) {
        try {
            ClassLoader cl = ctx.getClassLoader();
            Class<?> switchCls = XposedHelpers.findClass(CLS_SWITCH_BTN, cl);
            final Object sb = XposedHelpers.newInstance(switchCls, ctx);
            XposedHelpers.callMethod(sb, "setChecked", initialChecked);
            Class<?> listenerCls = XposedHelpers.findClass(CLS_SWITCH_LISTENER, cl);
            Object listener = Proxy.newProxyInstance(cl, new Class<?>[]{listenerCls}, (proxy, method, args) -> {
                String name = method.getName();
                if ("onCheckedChanged".equals(name) && args != null && args.length >= 2 && args[1] instanceof Boolean) {
                    if (onChecked != null) onChecked.onChanged((Boolean) args[1]);
                    return null;
                }
                if ("hashCode".equals(name)) return System.identityHashCode(proxy);
                if ("equals".equals(name)) return proxy == (args == null ? null : args[0]);
                if ("toString".equals(name)) return "SdylSwitchListener";
                return null;
            });
            XposedHelpers.callMethod(sb, "setOnCheckedChangeListener", listener);
            View v = (View) sb;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(ctx, 48), dp(ctx, 28));
            lp.leftMargin = dp(ctx, 8);
            v.setLayoutParams(lp);
            return v;
        } catch (Throwable t) {
            Switch fallback = new Switch(ctx);
            fallback.setChecked(initialChecked);
            fallback.setOnCheckedChangeListener((buttonView, isChecked) -> {
                if (onChecked != null) onChecked.onChanged(isChecked);
            });
            return fallback;
        }
    }

    private static void toggleSwitchView(View swView) {
        if (swView instanceof Switch) {
            ((Switch) swView).toggle();
            return;
        }
        try {
            XposedHelpers.callMethod(swView, "toggle");
        } catch (Throwable ignored) {
            try {
                boolean cur = Boolean.TRUE.equals(XposedHelpers.callMethod(swView, "isChecked"));
                XposedHelpers.callMethod(swView, "setChecked", !cur);
            } catch (Throwable ignored2) {}
        }
    }

    /** 弹窗内开关行（原版平铺白底 + 细分割线 + 原版 SwitchButton） */
    public static LinearLayout switchCard(
            Context ctx,
            String title,
            String subtitle,
            boolean initialChecked,
            final OnChecked onChecked
    ) {
        syncHostColors(ctx);
        LinearLayout container = new LinearLayout(ctx);
        container.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(ctx, 8);
        container.setLayoutParams(clp);

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(roundedRect(ctx, COLOR_CARD_BG, 6, COLOR_DIVIDER, 1));
        row.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvTitle = new TextView(ctx);
        tvTitle.setText(title);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tvTitle.setTextColor(COLOR_TEXT);
        texts.addView(tvTitle);

        if (!TextUtils.isEmpty(subtitle)) {
            TextView tvSub = new TextView(ctx);
            tvSub.setText(subtitle);
            tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            tvSub.setTextColor(COLOR_HINT);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = dp(ctx, 2);
            tvSub.setLayoutParams(slp);
            texts.addView(tvSub);
        }

        final View sw = createNativeSwitch(ctx, initialChecked, onChecked);
        row.setOnClickListener(v -> toggleSwitchView(sw));

        row.addView(texts);
        row.addView(sw);
        container.addView(row);
        return container;
    }

    /**
     * 可动态启禁、更新文案与选中状态的原版风格开关卡片。
     */
    public static final class SwitchCardHandle {
        public final LinearLayout root;
        private final LinearLayout row;
        private final TextView subtitleView;
        private final View switchView;
        private final boolean[] enabledHolder = {true};
        private final boolean[] programmaticHolder = {false};
        private final String[] disabledHintHolder = {""};

        SwitchCardHandle(LinearLayout root, LinearLayout row, TextView subtitleView, View switchView) {
            this.root = root;
            this.row = row;
            this.subtitleView = subtitleView;
            this.switchView = switchView;
        }

        public void setSubtitle(String text, int color) {
            if (subtitleView != null) {
                subtitleView.setText(text == null ? "" : text);
                subtitleView.setTextColor(color);
            }
        }

        public void setChecked(boolean checked) {
            programmaticHolder[0] = true;
            try {
                if (switchView instanceof Switch) {
                    ((Switch) switchView).setChecked(checked);
                } else {
                    XposedHelpers.callMethod(switchView, "setChecked", checked);
                }
            } catch (Throwable ignored) {
            } finally {
                programmaticHolder[0] = false;
            }
        }

        public void setEnabled(boolean enabled, String disabledHint) {
            enabledHolder[0] = enabled;
            disabledHintHolder[0] = disabledHint == null ? "" : disabledHint;
            row.setAlpha(enabled ? 1.0f : 0.55f);
            switchView.setEnabled(enabled);
            switchView.setClickable(enabled);
            switchView.setFocusable(enabled);
            try {
                XposedHelpers.callMethod(switchView, "setEnableEffect", enabled);
            } catch (Throwable ignored) {}
        }
    }

    public static SwitchCardHandle switchCardControllable(
            final Context ctx,
            String title,
            String subtitle,
            boolean initialChecked,
            final OnChecked onChecked
    ) {
        syncHostColors(ctx);
        LinearLayout container = new LinearLayout(ctx);
        container.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(ctx, 8);
        container.setLayoutParams(clp);
        container.setBackground(roundedRect(ctx, COLOR_SURFACE, 6, COLOR_BORDER, 1));

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView t1 = new TextView(ctx);
        t1.setText(title);
        t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        t1.setTextColor(COLOR_TEXT);
        texts.addView(t1);

        TextView t2 = new TextView(ctx);
        t2.setText(subtitle == null ? "" : subtitle);
        t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        t2.setTextColor(COLOR_HINT);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 2);
        t2.setLayoutParams(lp);
        texts.addView(t2);

        final SwitchCardHandle[] handleRef = new SwitchCardHandle[1];
        final View sw = createNativeSwitch(ctx, initialChecked, checked -> {
            SwitchCardHandle h = handleRef[0];
            if (h == null || h.programmaticHolder[0]) return;
            if (!h.enabledHolder[0]) {
                h.setChecked(false);
                if (!TextUtils.isEmpty(h.disabledHintHolder[0])) {
                    toast(ctx, h.disabledHintHolder[0]);
                }
                return;
            }
            if (onChecked != null) onChecked.onChanged(checked);
        });
        SwitchCardHandle handle = new SwitchCardHandle(container, row, t2, sw);
        handleRef[0] = handle;

        row.setOnClickListener(v -> {
            if (!handle.enabledHolder[0]) {
                if (!TextUtils.isEmpty(handle.disabledHintHolder[0])) {
                    toast(ctx, handle.disabledHintHolder[0]);
                }
                return;
            }
            toggleSwitchView(sw);
        });

        row.addView(texts);
        row.addView(sw);
        container.addView(row);
        return handle;
    }

    /**
     * 可点击的时间选择控件：单行显示 yyyy-MM-dd HH:mm:ss + 「选择」「现在」按钮，点整行弹六列滚轮。
     */
    public static final class DateTimeControl {
        public final LinearLayout root;
        private final TextView valueView;
        private long valueMs;

        public DateTimeControl(
                final Context ctx,
                long initialMs,
                final DateTimeWheelDialog.OnPicked onPicked
        ) {
            syncHostColors(ctx);
            this.valueMs = initialMs > 0L ? initialMs : System.currentTimeMillis();

            root = new LinearLayout(ctx);
            root.setOrientation(LinearLayout.HORIZONTAL);
            root.setGravity(Gravity.CENTER_VERTICAL);
            root.setBackground(roundedRect(ctx, COLOR_SURFACE, 6, COLOR_BORDER, 1));
            root.setPadding(dp(ctx, 11), dp(ctx, 9), dp(ctx, 8), dp(ctx, 9));
            root.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            valueView = new TextView(ctx);
            valueView.setText(TimeRules.formatFull(this.valueMs));
            valueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            valueView.setTextColor(COLOR_TEXT);
            valueView.setSingleLine(true);
            valueView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            valueView.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView pickTag = new TextView(ctx);
            pickTag.setText("选择");
            pickTag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            pickTag.setTextColor(COLOR_PRIMARY);
            pickTag.setBackground(roundedRect(ctx, COLOR_PRIMARY_SOFT, 5, 0, 0));
            pickTag.setPadding(dp(ctx, 9), dp(ctx, 5), dp(ctx, 9), dp(ctx, 5));

            TextView nowBtn = new TextView(ctx);
            nowBtn.setText("现在");
            nowBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            nowBtn.setTextColor(COLOR_MUTED);
            nowBtn.setBackground(roundedRect(ctx, COLOR_CARD_BG, 5, COLOR_BORDER, 1));
            nowBtn.setPadding(dp(ctx, 9), dp(ctx, 5), dp(ctx, 9), dp(ctx, 5));
            LinearLayout.LayoutParams nowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nowLp.leftMargin = dp(ctx, 6);
            nowBtn.setLayoutParams(nowLp);

            View.OnClickListener openWheel = v -> DateTimeWheelDialog.show(ctx, valueMs, pickedMs -> {
                setMillis(pickedMs);
                if (onPicked != null) onPicked.onPicked(pickedMs);
            });
            root.setOnClickListener(openWheel);
            pickTag.setOnClickListener(openWheel);
            nowBtn.setOnClickListener(v -> {
                long now = System.currentTimeMillis();
                setMillis(now);
                if (onPicked != null) onPicked.onPicked(now);
            });

            root.addView(valueView);
            root.addView(pickTag);
            root.addView(nowBtn);
        }

        public void setMillis(long ms) {
            this.valueMs = ms;
            this.valueView.setText(TimeRules.formatFull(ms));
        }

        public long getMillis() {
            return valueMs;
        }
    }

    /**
     * 融入原版 CustomDialog 风格的卡片对话框（10dp 圆角 + 顶部细分割线 + 底部灰/主题色双按钮）。
     */
    public static Dialog showCardDialog(
            Context ctx,
            String title,
            String subtitle,
            View body,
            String positiveText,
            int positiveColor,
            final View.OnClickListener onPositive,
            String neutralText,
            final View.OnClickListener onNeutral
    ) {
        syncHostColors(ctx);
        final Dialog dialog = new Dialog(ctx);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(ctx);
        NightModeHook.markManagedDark(root);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(roundedRect(ctx, COLOR_SURFACE, 10, 0, 0));

        // 顶部标题栏
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(ctx, 18), dp(ctx, 15), dp(ctx, 18), dp(ctx, 12));

        LinearLayout titleRow = new LinearLayout(ctx);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvTitle = new TextView(ctx);
        tvTitle.setText(title);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
        tvTitle.setTextColor(COLOR_TEXT);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        titleRow.addView(tvTitle);

        boolean safe = ModuleConfig.isSafeMode();
        TextView modeTag = strokeTag(ctx, safe ? "安全模式" : "实传模式", safe ? COLOR_SUCCESS : COLOR_DANGER);
        LinearLayout.LayoutParams mtlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mtlp.leftMargin = dp(ctx, 8);
        modeTag.setLayoutParams(mtlp);
        titleRow.addView(modeTag);
        header.addView(titleRow);

        if (!TextUtils.isEmpty(subtitle)) {
            TextView tvSub = new TextView(ctx);
            tvSub.setText(subtitle);
            tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            tvSub.setTextColor(COLOR_HINT);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = dp(ctx, 4);
            tvSub.setLayoutParams(slp);
            header.addView(tvSub);
        }
        root.addView(header);
        root.addView(divider(ctx, 0));

        // 中部可滚动内容区
        ScrollView scroll = new ScrollView(ctx);
        scroll.setFillViewport(true);
        LinearLayout scrollWrap = new LinearLayout(ctx);
        scrollWrap.setOrientation(LinearLayout.VERTICAL);
        scrollWrap.setPadding(dp(ctx, 18), dp(ctx, 8), dp(ctx, 18), dp(ctx, 14));
        scrollWrap.addView(body);
        scroll.addView(scrollWrap);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(scroll);

        root.addView(divider(ctx, 0));

        // 底部操作栏（原版风格）
        LinearLayout footer = new LinearLayout(ctx);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        footer.setPadding(dp(ctx, 16), dp(ctx, 11), dp(ctx, 16), dp(ctx, 12));

        if (!TextUtils.isEmpty(neutralText) && onNeutral != null) {
            TextView btnNeutral = new TextView(ctx);
            btnNeutral.setText(neutralText);
            btnNeutral.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            btnNeutral.setTextColor(COLOR_PRIMARY);
            btnNeutral.setPadding(dp(ctx, 4), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8));
            btnNeutral.setOnClickListener(onNeutral);
            btnNeutral.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            footer.addView(btnNeutral);
        }

        TextView btnCancel = new TextView(ctx);
        btnCancel.setText("取消");
        btnCancel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        btnCancel.setTextColor(COLOR_MUTED);
        btnCancel.setGravity(Gravity.CENTER);
        btnCancel.setBackground(roundedRect(ctx, COLOR_CARD_BG, 8, COLOR_DIVIDER, 1));
        btnCancel.setPadding(dp(ctx, 16), dp(ctx, 9), dp(ctx, 16), dp(ctx, 9));
        btnCancel.setOnClickListener(v -> dialog.dismiss());
        footer.addView(btnCancel);

        if (!TextUtils.isEmpty(positiveText) && onPositive != null) {
            TextView btnOk = pillButton(ctx, positiveText, true, positiveColor);
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            olp.leftMargin = dp(ctx, 10);
            btnOk.setLayoutParams(olp);
            btnOk.setOnClickListener(onPositive);
            footer.addView(btnOk);
        }

        root.addView(footer);
        dialog.setContentView(root);

        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            WindowManager.LayoutParams lp = win.getAttributes();
            lp.width = (int) (dm.widthPixels * 0.90f);
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            scroll.post(() -> {
                int maxH = (int) (dm.heightPixels * 0.62f);
                if (scroll.getHeight() > maxH) {
                    ViewGroup.LayoutParams slp = scroll.getLayoutParams();
                    slp.height = maxH;
                    scroll.setLayoutParams(slp);
                }
            });
            win.setAttributes(lp);
        }
        dialog.show();
        return dialog;
    }

    /** 简洁的二次确认对话框 */
    public static void showConfirm(
            Context ctx,
            String title,
            String message,
            String positiveText,
            int positiveColor,
            final Runnable onConfirm
    ) {
        syncHostColors(ctx);
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView tv = new TextView(ctx);
        tv.setText(message);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setTextColor(COLOR_TEXT);
        tv.setLineSpacing(dp(ctx, 3), 1.0f);
        box.addView(tv);

        final Dialog[] holder = new Dialog[1];
        holder[0] = showCardDialog(
                ctx, title, null, box,
                positiveText, positiveColor,
                v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    if (onConfirm != null) onConfirm.run();
                },
                null, null
        );
    }
}
