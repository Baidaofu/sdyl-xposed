package com.sdyl.xposed;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.OverScroller;
import android.widget.TextView;

import java.util.Calendar;
import java.util.Locale;

/**
 * 六列滚轮日期时间选择器（年 / 月 / 日 / 时 / 分 / 秒）。
 *
 * 采用自绘 Canvas + OverScroller 吸附滚轮（参照 sdyl-patrol 的 WheelDateTimeDialog），
 * 完全免疫宿主 Activity 主题文字颜色（不会出现 NumberPicker 在透明/深色主题下白字白底不可见问题）：
 * - 上下滑动惯性滚动并自动吸附到中心行
 * - 点击上方/下方数字可快速 ±1 微调
 * - 切换年月自动修正当月最大天数（含闰年）
 */
public final class DateTimeWheelDialog {

    public interface OnPicked {
        void onPicked(long millis);
    }

    private DateTimeWheelDialog() {}

    public static void show(Context ctx, long initialMs, final OnPicked cb) {
        final Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(initialMs > 0L ? initialMs : System.currentTimeMillis());

        int nowYear = Calendar.getInstance().get(Calendar.YEAR);
        int initYear = cal.get(Calendar.YEAR);
        int minYear = Math.min(nowYear, initYear) - 5;
        int maxYear = Math.max(nowYear, initYear) + 5;

        UiKit.syncHostColors(ctx);
        final Dialog dialog = new Dialog(ctx);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(ctx);
        NightModeHook.markManagedDark(root);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_SURFACE, 10, 0, 0));
        root.setPadding(UiKit.dp(ctx, 16), UiKit.dp(ctx, 15), UiKit.dp(ctx, 16), UiKit.dp(ctx, 14));

        TextView title = new TextView(ctx);
        title.setText("选择日期时间");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
        title.setTextColor(UiKit.COLOR_TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        final TextView preview = new TextView(ctx);
        preview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        preview.setTextColor(UiKit.COLOR_PRIMARY);
        preview.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        preview.setGravity(Gravity.CENTER);
        preview.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_PRIMARY_SOFT, 6, 0, 0));
        preview.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 8), UiKit.dp(ctx, 10), UiKit.dp(ctx, 8));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = UiKit.dp(ctx, 10);
        plp.bottomMargin = UiKit.dp(ctx, 10);
        preview.setLayoutParams(plp);
        root.addView(preview);

        // 列标题：年 月 日 时 分 秒
        LinearLayout labels = new LinearLayout(ctx);
        labels.setOrientation(LinearLayout.HORIZONTAL);
        String[] heads = {"年", "月", "日", "时", "分", "秒"};
        float[] weights = {1.38f, 0.92f, 0.92f, 0.92f, 0.92f, 0.92f};
        for (int i = 0; i < heads.length; i++) {
            TextView h = new TextView(ctx);
            h.setText(heads[i]);
            h.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            h.setTextColor(UiKit.COLOR_MUTED);
            h.setTypeface(Typeface.DEFAULT_BOLD);
            h.setGravity(Gravity.CENTER);
            h.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weights[i]));
            labels.addView(h);
        }
        root.addView(labels);

        int rowHeightPx = UiKit.dp(ctx, 38);
        int wheelHeightPx = rowHeightPx * 5;

        // 滚轮区：中间选中高亮底衬 + 六列自绘 WheelColumnView
        FrameLayout wheelContainer = new FrameLayout(ctx);
        LinearLayout.LayoutParams wclp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, wheelHeightPx);
        wclp.topMargin = UiKit.dp(ctx, 4);
        wheelContainer.setLayoutParams(wclp);

        View centerBand = new View(ctx);
        centerBand.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_PRIMARY_SOFT, 6, 0, 0));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, rowHeightPx, Gravity.CENTER_VERTICAL);
        centerBand.setLayoutParams(blp);
        wheelContainer.addView(centerBand);

        LinearLayout wheels = new LinearLayout(ctx);
        wheels.setOrientation(LinearLayout.HORIZONTAL);
        wheels.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final WheelColumnView wYear = new WheelColumnView(ctx, minYear, maxYear, initYear, 4, false, rowHeightPx);
        final WheelColumnView wMonth = new WheelColumnView(ctx, 1, 12, cal.get(Calendar.MONTH) + 1, 2, true, rowHeightPx);
        int maxDay = TimeRules.daysInMonth(initYear, cal.get(Calendar.MONTH) + 1);
        final WheelColumnView wDay = new WheelColumnView(ctx, 1, maxDay,
                Math.min(cal.get(Calendar.DAY_OF_MONTH), maxDay), 2, true, rowHeightPx);
        final WheelColumnView wHour = new WheelColumnView(ctx, 0, 23, cal.get(Calendar.HOUR_OF_DAY), 2, true, rowHeightPx);
        final WheelColumnView wMin = new WheelColumnView(ctx, 0, 59, cal.get(Calendar.MINUTE), 2, true, rowHeightPx);
        final WheelColumnView wSec = new WheelColumnView(ctx, 0, 59, cal.get(Calendar.SECOND), 2, true, rowHeightPx);

        WheelColumnView[] cols = {wYear, wMonth, wDay, wHour, wMin, wSec};
        for (int i = 0; i < cols.length; i++) {
            cols[i].setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, weights[i]));
            wheels.addView(cols[i]);
        }
        wheelContainer.addView(wheels);
        root.addView(wheelContainer);

        final Runnable updatePreview = () -> preview.setText(String.format(
                Locale.CHINA, "%04d-%02d-%02d %02d:%02d:%02d",
                wYear.getValue(), wMonth.getValue(), wDay.getValue(),
                wHour.getValue(), wMin.getValue(), wSec.getValue()
        ));

        WheelColumnView.OnValueChange ymListener = v -> {
            int days = TimeRules.daysInMonth(wYear.getValue(), wMonth.getValue());
            wDay.updateRange(1, days, Math.min(wDay.getValue(), days));
            updatePreview.run();
        };
        WheelColumnView.OnValueChange plainListener = v -> updatePreview.run();

        wYear.setOnValueChange(ymListener);
        wMonth.setOnValueChange(ymListener);
        wDay.setOnValueChange(plainListener);
        wHour.setOnValueChange(plainListener);
        wMin.setOnValueChange(plainListener);
        wSec.setOnValueChange(plainListener);
        updatePreview.run();

        // 底部按钮：设为现在 | 取消 | 确定
        LinearLayout footer = new LinearLayout(ctx);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.topMargin = UiKit.dp(ctx, 12);
        footer.setLayoutParams(flp);

        TextView btnNow = new TextView(ctx);
        btnNow.setText("设为现在");
        btnNow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        btnNow.setTextColor(UiKit.COLOR_PRIMARY);
        btnNow.setTypeface(Typeface.DEFAULT_BOLD);
        btnNow.setPadding(UiKit.dp(ctx, 6), UiKit.dp(ctx, 8), UiKit.dp(ctx, 10), UiKit.dp(ctx, 8));
        btnNow.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnNow.setOnClickListener(v -> {
            Calendar now = Calendar.getInstance();
            int y = now.get(Calendar.YEAR);
            int m = now.get(Calendar.MONTH) + 1;
            int d = now.get(Calendar.DAY_OF_MONTH);
            wYear.updateRange(Math.min(minYear, y), Math.max(maxYear, y), y);
            wMonth.setValue(m);
            int maxD = TimeRules.daysInMonth(y, m);
            wDay.updateRange(1, maxD, Math.min(d, maxD));
            wHour.setValue(now.get(Calendar.HOUR_OF_DAY));
            wMin.setValue(now.get(Calendar.MINUTE));
            wSec.setValue(now.get(Calendar.SECOND));
            updatePreview.run();
        });

        TextView btnCancel = new TextView(ctx);
        btnCancel.setText("取消");
        btnCancel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        btnCancel.setTextColor(UiKit.COLOR_MUTED);
        btnCancel.setGravity(Gravity.CENTER);
        btnCancel.setBackground(UiKit.roundedRect(ctx, UiKit.COLOR_CARD_BG, 8, UiKit.COLOR_DIVIDER, 1));
        btnCancel.setPadding(UiKit.dp(ctx, 16), UiKit.dp(ctx, 9), UiKit.dp(ctx, 16), UiKit.dp(ctx, 9));
        btnCancel.setOnClickListener(v -> dialog.dismiss());

        TextView btnOk = UiKit.pillButton(ctx, "确定", true, UiKit.COLOR_PRIMARY);
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.leftMargin = UiKit.dp(ctx, 8);
        btnOk.setLayoutParams(olp);
        btnOk.setOnClickListener(v -> {
            Calendar out = Calendar.getInstance();
            out.set(Calendar.YEAR, wYear.getValue());
            out.set(Calendar.MONTH, wMonth.getValue() - 1);
            out.set(Calendar.DAY_OF_MONTH, wDay.getValue());
            out.set(Calendar.HOUR_OF_DAY, wHour.getValue());
            out.set(Calendar.MINUTE, wMin.getValue());
            out.set(Calendar.SECOND, wSec.getValue());
            out.set(Calendar.MILLISECOND, 0);
            dialog.dismiss();
            if (cb != null) cb.onPicked(out.getTimeInMillis());
        });

        footer.addView(btnNow);
        footer.addView(btnCancel);
        footer.addView(btnOk);
        root.addView(footer);

        dialog.setContentView(root);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            WindowManager.LayoutParams lp = win.getAttributes();
            lp.width = (int) (dm.widthPixels * 0.94f);
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            win.setAttributes(lp);
        }
        dialog.show();
    }

    /**
     * 自绘单列吸附滚轮（纯 Canvas，固定高对比度配色，支持拖拽、惯性滑动吸附与点按微调）。
     */
    private static final class WheelColumnView extends View {
        interface OnValueChange {
            void onChanged(int newValue);
        }

        private int minVal;
        private int maxVal;
        private final int digits;
        private final boolean wrap;
        private final int rowH;
        private float scrollY; // 像素偏移：0 = minVal 在正中
        private int lastReported;
        private OnValueChange listener;

        private final Paint paintActive = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint paintNormal = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final OverScroller scroller;
        private final int touchSlop;
        private final int minFlingVel;
        private final int maxFlingVel;
        private VelocityTracker tracker;
        private float downY;
        private float lastY;
        private boolean dragging;

        WheelColumnView(Context ctx, int min, int max, int initial, int digits, boolean wrap, int rowH) {
            super(ctx);
            this.minVal = min;
            this.maxVal = max;
            this.digits = digits;
            this.wrap = wrap;
            this.rowH = rowH;
            this.scroller = new OverScroller(ctx);
            ViewConfiguration vc = ViewConfiguration.get(ctx);
            this.touchSlop = vc.getScaledTouchSlop();
            this.minFlingVel = vc.getScaledMinimumFlingVelocity();
            this.maxFlingVel = vc.getScaledMaximumFlingVelocity();

            paintActive.setColor(UiKit.COLOR_PRIMARY);
            paintActive.setTextAlign(Paint.Align.CENTER);
            paintActive.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            paintActive.setTextSize(TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_SP, digits == 4 ? 15.5f : 16.5f,
                    ctx.getResources().getDisplayMetrics()));

            paintNormal.setColor(UiKit.COLOR_TEXT);
            paintNormal.setTextAlign(Paint.Align.CENTER);
            paintNormal.setTypeface(Typeface.MONOSPACE);
            paintNormal.setTextSize(TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_SP, digits == 4 ? 14f : 15f,
                    ctx.getResources().getDisplayMetrics()));

            setValueInternal(initial, false);
        }

        void setOnValueChange(OnValueChange l) {
            this.listener = l;
        }

        int getValue() {
            int count = count();
            if (count <= 0) return minVal;
            int idx = Math.round(scrollY / rowH);
            return minVal + normalizeIndex(idx, count);
        }

        void setValue(int v) {
            setValueInternal(v, false);
        }

        void updateRange(int newMin, int newMax, int newVal) {
            scroller.forceFinished(true);
            this.minVal = newMin;
            this.maxVal = Math.max(newMin, newMax);
            setValueInternal(newVal, false);
        }

        private void setValueInternal(int v, boolean notify) {
            int clamped = Math.max(minVal, Math.min(maxVal, v));
            scrollY = (clamped - minVal) * (float) rowH;
            lastReported = clamped;
            invalidate();
            if (notify && listener != null) listener.onChanged(clamped);
        }

        private int count() {
            return maxVal - minVal + 1;
        }

        private int normalizeIndex(int idx, int count) {
            if (wrap) {
                int r = idx % count;
                return r < 0 ? r + count : r;
            }
            return Math.max(0, Math.min(count - 1, idx));
        }

        private float clampScroll(float y) {
            if (wrap) return y;
            float maxScroll = (count() - 1) * (float) rowH;
            return Math.max(0f, Math.min(maxScroll, y));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int count = count();
            if (count <= 0) return;

            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            int centerIdx = Math.round(scrollY / rowH);

            for (int delta = -3; delta <= 3; delta++) {
                int rawIdx = centerIdx + delta;
                if (!wrap && (rawIdx < 0 || rawIdx >= count)) continue;
                int val = minVal + normalizeIndex(rawIdx, count);
                float itemCenterY = cy + (rawIdx * rowH - scrollY);
                float distRows = Math.abs(itemCenterY - cy) / rowH;
                if (distRows > 2.6f) continue;

                boolean isSelected = distRows < 0.45f;
                Paint p = isSelected ? paintActive : paintNormal;
                int alpha = isSelected ? 255 : Math.max(55, (int) (220 - distRows * 75));
                p.setAlpha(alpha);

                String text = digits == 4
                        ? String.format(Locale.CHINA, "%04d", val)
                        : String.format(Locale.CHINA, "%02d", val);
                Paint.FontMetrics fm = p.getFontMetrics();
                float baseline = itemCenterY - (fm.ascent + fm.descent) / 2f;
                canvas.drawText(text, cx, baseline, p);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (tracker == null) tracker = VelocityTracker.obtain();
            tracker.addMovement(event);

            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    scroller.forceFinished(true);
                    downY = event.getY();
                    lastY = downY;
                    dragging = false;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    return true;

                case MotionEvent.ACTION_MOVE:
                    float dy = lastY - event.getY();
                    if (!dragging && Math.abs(event.getY() - downY) > touchSlop) {
                        dragging = true;
                    }
                    if (dragging) {
                        scrollY = clampScroll(scrollY + dy);
                        lastY = event.getY();
                        notifyIfChanged();
                        invalidate();
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                    if (!dragging) {
                        // 点按中心上方减 1，下方加 1
                        float cy = getHeight() / 2f;
                        int step = event.getY() < cy - rowH * 0.4f ? -1
                                : (event.getY() > cy + rowH * 0.4f ? 1 : 0);
                        if (step != 0) {
                            float target = clampScroll((Math.round(scrollY / rowH) + step) * (float) rowH);
                            scroller.startScroll(0, Math.round(scrollY), 0, Math.round(target - scrollY), 160);
                            postInvalidateOnAnimation();
                        }
                    } else {
                        tracker.computeCurrentVelocity(1000, maxFlingVel);
                        int vy = (int) tracker.getYVelocity();
                        if (Math.abs(vy) > minFlingVel) {
                            int minY = wrap ? Integer.MIN_VALUE / 4 : 0;
                            int maxY = wrap ? Integer.MAX_VALUE / 4 : (count() - 1) * rowH;
                            scroller.fling(0, Math.round(scrollY), 0, -vy, 0, 0, minY, maxY);
                            postInvalidateOnAnimation();
                        } else {
                            snapToNearest();
                        }
                    }
                    releaseTracker();
                    return true;

                case MotionEvent.ACTION_CANCEL:
                    snapToNearest();
                    releaseTracker();
                    return true;
            }
            return super.onTouchEvent(event);
        }

        private void snapToNearest() {
            float target = clampScroll(Math.round(scrollY / rowH) * (float) rowH);
            int dy = Math.round(target - scrollY);
            if (dy != 0) {
                scroller.startScroll(0, Math.round(scrollY), 0, dy, 160);
                postInvalidateOnAnimation();
            }
        }

        @Override
        public void computeScroll() {
            if (scroller.computeScrollOffset()) {
                scrollY = clampScroll(scroller.getCurrY());
                notifyIfChanged();
                postInvalidateOnAnimation();
            } else if (!dragging) {
                float target = clampScroll(Math.round(scrollY / rowH) * (float) rowH);
                if (Math.abs(target - scrollY) >= 1f) {
                    snapToNearest();
                }
            }
        }

        private void notifyIfChanged() {
            int cur = getValue();
            if (cur != lastReported) {
                lastReported = cur;
                if (listener != null) listener.onChanged(cur);
            }
        }

        private void releaseTracker() {
            if (tracker != null) {
                tracker.recycle();
                tracker = null;
            }
        }
    }
}
