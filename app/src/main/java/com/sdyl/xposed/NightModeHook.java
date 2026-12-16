package com.sdyl.xposed;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.NinePatchDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.PopupWindow;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 全局夜间模式引擎：
 * - 支持「关闭 / 跟随系统 / 始终开启」三档，仅白名单用户生效；
 * - 智能重映射白底、浅灰底、分割线、深灰字与高亮蓝顶栏为低眩光深炭黑护眼配色，
 *   保留图片、红/绿/蓝状态胶囊与拍照/签字预览原色不失真；
 * - 覆盖全部 Activity、Dialog、RecyclerView 滚动复用项、状态栏/导航栏与 WebView。
 */
public final class NightModeHook {
    public static final int COLOR_BG_PAGE = 0xFF111418;
    public static final int COLOR_BG_SURFACE = 0xFF1B1F24;
    public static final int COLOR_BG_ELEVATED = 0xFF252B34;
    public static final int COLOR_BG_DIVIDER = 0xFF2C333E;
    public static final int COLOR_HEADER_NIGHT = 0xFF15355E;
    public static final int COLOR_SEARCH_BAR_NIGHT = 0xFF234672;
    public static final int COLOR_SEARCH_BAR_STROKE = 0xFF396193;
    public static final int COLOR_TEXT_PRIMARY = 0xFFE6ECF2;
    public static final int COLOR_TEXT_SECONDARY = 0xFF98A4B3;
    public static final int COLOR_TEXT_HINT = 0xFF6E7B8B;
    public static final int COLOR_TEXT_ACCENT = 0xFF5BA3FF;

    public static final int KEY_SKIP_NIGHT = 0x5D710030;
    private static final int KEY_APPLIED_NIGHT = 0x5D710031;
    private static final int KEY_LAYOUT_HOOKED = 0x5D710032;
    private static final int KEY_LAST_PASS_AT = 0x5D710033;
    private static final int KEY_DARKENED_TEXT = 0x5D710034;
    private static final int KEY_DARKENED_BG_HASH = 0x5D710035;
    private static final int KEY_PENDING_PASS = 0x5D710036;
    private static final int KEY_SIGNATURE_FILTERED = 0x5D710037;
    private static final int KEY_WEB_VEIL_TOKEN = 0x5D710038;
    private static final int KEY_WEB_INJECT_BOUND = 0x5D71003A;

    /**
     * 空态大白圆占位插画（emptyIcon 等）护眼暗化矩阵：
     * - 纯白圆底 #FFFFFF -> 低眩光深石板灰 #22272F
     * - 浅灰线条 #888888 -> 柔和浅钢灰 #6A727E
     * 仅作用于 RGB，完整保留透明 Alpha 边缘。
     */
    private static final ColorMatrixColorFilter NIGHT_EMPTY_ICON_FILTER = new ColorMatrixColorFilter(
            new ColorMatrix(new float[]{
                    -0.58f, 0f, 0f, 0f, 182f,
                    0f, -0.58f, 0f, 0f, 187f,
                    0f, 0f, -0.56f, 0f, 190f,
                    0f, 0f, 0f, 1f, 0f
            }));

    /**
     * 签名画布/预览线性反色矩阵：
     * - 白底 #FFFFFF (255,255,255) -> 深炭黑 #1B1F24 (27,31,36)
     * - 黑墨 #000000 (0,0,0)       -> 柔和亮白 #E6ECF2 (230,236,242)
     * 仅作用于屏幕绘制与预览，底层 Bitmap 与导出 PNG 保持原始白底黑字不变。
     */
    private static final ColorMatrixColorFilter NIGHT_SIGNATURE_COLOR_FILTER = new ColorMatrixColorFilter(
            new ColorMatrix(new float[]{
                    -203f / 255f, 0f, 0f, 0f, 230f,
                    0f, -205f / 255f, 0f, 0f, 236f,
                    0f, 0f, -206f / 255f, 0f, 242f,
                    0f, 0f, 0f, 1f, 0f
            }));

    private static final Paint NIGHT_SIGNATURE_BITMAP_PAINT = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private static final Paint NIGHT_SIGNATURE_LIVE_PAINT = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final ThreadLocal<Boolean> BYPASS_SIGNATURE_NIGHT_DRAW = new ThreadLocal<>();

    static {
        NIGHT_SIGNATURE_BITMAP_PAINT.setColorFilter(NIGHT_SIGNATURE_COLOR_FILTER);
        NIGHT_SIGNATURE_LIVE_PAINT.setStyle(Paint.Style.STROKE);
        NIGHT_SIGNATURE_LIVE_PAINT.setColor(COLOR_TEXT_PRIMARY);
    }

    private static volatile ClassLoader hostClassLoader;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<Activity, Boolean> LIVE_ACTIVITIES =
            Collections.synchronizedMap(new WeakHashMap<Activity, Boolean>());

    private NightModeHook() {}

    public static void install(final ClassLoader cl) {
        hostClassLoader = cl;
        hookActivities();
        hookFragments(cl);
        hookDialogs();
        hookPopups();
        hookRecyclerBind(cl);
        hookSignatureWidget(cl);
        hookStatusBarUtils(cl);
        hookWebViews(cl);
        XLog.i("night", "全局夜间模式 hook 已安装（mode=" + ModuleConfig.nightModeLabel() + "）");
    }

    /** 判断当前上下文是否应启用夜间模式（严格受白名单门禁控制）。 */
    public static boolean isNightActive(Context ctx) {
        ClassLoader cl = hostClassLoader;
        if (cl == null && ctx != null) cl = ctx.getClassLoader();
        if (!ModuleConfig.isCurrentUserWhitelisted(cl)) return false;
        int mode = ModuleConfig.getNightMode();
        if (mode == ModuleConfig.NIGHT_MODE_OFF) return false;
        if (mode == ModuleConfig.NIGHT_MODE_ON) return true;
        Context c = ctx != null ? ctx : ModuleConfig.appContext();
        if (c == null || c.getResources() == null) return false;
        int uiMode = c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return uiMode == Configuration.UI_MODE_NIGHT_YES;
    }

    /** 标记模块自绘的已适配深色弹窗根目录，避免重复重映射。 */
    public static void markManagedDark(View root) {
        if (root != null) root.setTag(KEY_SKIP_NIGHT, Boolean.TRUE);
    }

    /** 切换夜间模式后立即刷新当前页，并标记其它存活页面在回到前台时同步更新。 */
    public static void onNightModeChanged(final Activity currentAct) {
        if (currentAct == null || currentAct.isFinishing()) return;
        UiKit.syncHostColors(currentAct);
        MAIN.post(() -> {
            try {
                currentAct.recreate();
            } catch (Throwable t) {
                XLog.e("night", "recreate activity failed", t);
            }
        });
    }

    private static void hookActivities() {
        // 1) onCreate 前/后立刻设定暗色窗口底，消除页面打开首帧白屏
        XposedBridge.hookAllMethods(Activity.class, "onCreate", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    if (!(p.thisObject instanceof Activity)) return;
                    Activity act = (Activity) p.thisObject;
                    if (isExcludedActivity(act)) return;
                    if (isNightActive(act)) {
                        Window w = act.getWindow();
                        if (w != null) applyWindowChrome(w);
                    }
                } catch (Throwable ignored) {}
            }

            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    if (!(p.thisObject instanceof Activity)) return;
                    Activity act = (Activity) p.thisObject;
                    if (isExcludedActivity(act)) return;
                    LIVE_ACTIVITIES.put(act, Boolean.TRUE);
                    syncActivityNightState(act);
                } catch (Throwable t) {
                    XLog.e("night", "Activity.onCreate hook failed", t);
                }
            }
        });

        // 2) setContentView 后同步暗化刚 inflate 的视图树，避免首帧白闪
        XposedBridge.hookAllMethods(Activity.class, "setContentView", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    if (!(p.thisObject instanceof Activity)) return;
                    Activity act = (Activity) p.thisObject;
                    if (isExcludedActivity(act)) return;
                    if (!isNightActive(act)) return;
                    Window w = act.getWindow();
                    if (w == null) return;
                    applyWindowChrome(w);
                    View decor = w.getDecorView();
                    if (decor != null) darkenTree(decor);
                } catch (Throwable ignored) {}
            }
        });

        XposedBridge.hookAllMethods(Activity.class, "onStart", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    if (!(p.thisObject instanceof Activity)) return;
                    Activity act = (Activity) p.thisObject;
                    if (isExcludedActivity(act)) return;
                    if (isNightActive(act)) {
                        syncActivityNightState(act);
                    }
                } catch (Throwable ignored) {}
            }
        });

        XposedBridge.hookAllMethods(Activity.class, "onResume", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    if (!(p.thisObject instanceof Activity)) return;
                    final Activity act = (Activity) p.thisObject;
                    if (isExcludedActivity(act)) return;
                    LIVE_ACTIVITIES.put(act, Boolean.TRUE);
                    syncActivityNightState(act);
                } catch (Throwable t) {
                    XLog.e("night", "Activity.onResume hook failed", t);
                }
            }
        });
    }

    /**
     * 同步拦截 Fragment 视图创建与切换（例如 MainActivity 切换到「我的」MineFragment），
     * 在首帧绘制之前完成暗化，彻底根治切换 Tab 偶尔闪白屏的问题。
     */
    private static void hookFragments(ClassLoader cl) {
        try {
            Class<?> fragCls = XposedHelpers.findClass("androidx.fragment.app.Fragment", cl);
            XposedBridge.hookAllMethods(fragCls, "onViewCreated", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (p.args != null && p.args.length > 0 && p.args[0] instanceof View) {
                            View v = (View) p.args[0];
                            if (isNightActive(v.getContext())) {
                                darkenTree(v);
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            });
            XposedBridge.hookAllMethods(fragCls, "onHiddenChanged", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        boolean hidden = p.args != null && p.args.length > 0
                                && Boolean.TRUE.equals(p.args[0]);
                        if (hidden) return;
                        Object viewObj = XposedHelpers.callMethod(p.thisObject, "getView");
                        if (viewObj instanceof View) {
                            View v = (View) viewObj;
                            if (isNightActive(v.getContext())) {
                                darkenTree(v);
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            });
            XposedBridge.hookAllMethods(fragCls, "onResume", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object viewObj = XposedHelpers.callMethod(p.thisObject, "getView");
                        if (viewObj instanceof View) {
                            View v = (View) viewObj;
                            if (isNightActive(v.getContext())) {
                                darkenTree(v);
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable t) {
            XLog.e("night", "hook androidx Fragment failed", t);
        }
    }

    private static void syncActivityNightState(final Activity act) {
        Window w = act.getWindow();
        if (w == null) return;
        final View decor = w.getDecorView();
        if (decor == null) return;

        boolean night = isNightActive(act);
        Boolean prev = (Boolean) decor.getTag(KEY_APPLIED_NIGHT);
        if (!night) {
            if (Boolean.TRUE.equals(prev)) {
                decor.setTag(KEY_APPLIED_NIGHT, Boolean.FALSE);
                MAIN.post(() -> {
                    if (!act.isFinishing()) {
                        try {
                            act.recreate();
                        } catch (Throwable ignored) {}
                    }
                });
            }
            return;
        }

        decor.setTag(KEY_APPLIED_NIGHT, Boolean.TRUE);
        UiKit.syncHostColors(act);
        applyWindowChrome(w);
        darkenTree(decor);

        // 延迟一帧再补扫一次，覆盖 onResume 后动态 post 进来的列表与异步视图
        MAIN.postDelayed(() -> {
            if (!act.isFinishing() && isNightActive(act)) {
                applyWindowChrome(w);
                darkenTree(decor);
            }
        }, 160L);

        if (!Boolean.TRUE.equals(decor.getTag(KEY_LAYOUT_HOOKED))) {
            decor.setTag(KEY_LAYOUT_HOOKED, Boolean.TRUE);
            final WeakReference<Activity> ref = new WeakReference<>(act);
            decor.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
                @Override
                public void onGlobalLayout() {
                    final Activity a = ref.get();
                    if (a == null || a.isFinishing()) return;
                    if (!isNightActive(a)) return;
                    long now = System.currentTimeMillis();
                    Object last = decor.getTag(KEY_LAST_PASS_AT);
                    long elapsed = (last instanceof Long) ? (now - (Long) last) : 9999L;
                    if (elapsed >= 120L) {
                        decor.setTag(KEY_LAST_PASS_AT, now);
                        decor.setTag(KEY_PENDING_PASS, Boolean.FALSE);
                        darkenTree(decor);
                    } else if (!Boolean.TRUE.equals(decor.getTag(KEY_PENDING_PASS))) {
                        // 节流窗口内不直接丢弃，安排尾随补扫确保动态视图绝不漏暗化
                        decor.setTag(KEY_PENDING_PASS, Boolean.TRUE);
                        long delay = Math.max(16L, 120L - elapsed);
                        MAIN.postDelayed(() -> {
                            decor.setTag(KEY_PENDING_PASS, Boolean.FALSE);
                            Activity cur = ref.get();
                            if (cur != null && !cur.isFinishing() && isNightActive(cur)) {
                                decor.setTag(KEY_LAST_PASS_AT, System.currentTimeMillis());
                                darkenTree(decor);
                            }
                        }, delay);
                    }
                }
            });
        }
    }

    private static void hookDialogs() {
        XposedBridge.hookAllMethods(Dialog.class, "show", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    if (!(p.thisObject instanceof Dialog)) return;
                    Dialog d = (Dialog) p.thisObject;
                    if (!isNightActive(d.getContext())) return;
                    Window w = d.getWindow();
                    if (w == null) return;
                    View decor = w.getDecorView();
                    if (decor == null || Boolean.TRUE.equals(decor.getTag(KEY_SKIP_NIGHT))) return;
                    darkenTree(decor);
                } catch (Throwable ignored) {}
            }

            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                try {
                    if (!(p.thisObject instanceof Dialog)) return;
                    final Dialog d = (Dialog) p.thisObject;
                    Context ctx = d.getContext();
                    if (!isNightActive(ctx)) return;
                    Window w = d.getWindow();
                    if (w == null) return;
                    final View decor = w.getDecorView();
                    if (decor == null || Boolean.TRUE.equals(decor.getTag(KEY_SKIP_NIGHT))) return;
                    darkenTree(decor);
                    MAIN.post(() -> {
                        if (d.isShowing() && isNightActive(ctx)) {
                            darkenTree(decor);
                        }
                    });
                } catch (Throwable t) {
                    XLog.e("night", "Dialog.show hook failed", t);
                }
            }
        });
    }

    private static void hookPopups() {
        XC_MethodHook popupHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                darkenPopup(p.thisObject);
            }

            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                darkenPopup(p.thisObject);
            }
        };
        try {
            XposedBridge.hookAllMethods(PopupWindow.class, "showAsDropDown", popupHook);
            XposedBridge.hookAllMethods(PopupWindow.class, "showAtLocation", popupHook);
        } catch (Throwable ignored) {}
    }

    private static void darkenPopup(Object obj) {
        try {
            if (!(obj instanceof PopupWindow)) return;
            PopupWindow pw = (PopupWindow) obj;
            View content = pw.getContentView();
            if (content == null || !isNightActive(content.getContext())) return;
            darkenTree(content);
            Drawable bg = pw.getBackground();
            if (bg != null) {
                Drawable updated = darkenDrawable(content, bg);
                if (updated != null && updated != bg) {
                    pw.setBackgroundDrawable(updated);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void hookRecyclerBind(ClassLoader cl) {
        try {
            Class<?> adapterCls = XposedHelpers.findClass(
                    "androidx.recyclerview.widget.RecyclerView$Adapter", cl);
            XposedBridge.hookAllMethods(adapterCls, "createViewHolder", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object vh = p.getResult();
                        if (vh == null) return;
                        Object iv = XposedHelpers.getObjectField(vh, "itemView");
                        if (iv instanceof View) {
                            View v = (View) iv;
                            if (isNightActive(v.getContext())) {
                                darkenTree(v);
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            });
            XposedBridge.hookAllMethods(adapterCls, "bindViewHolder", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (p.args == null || p.args.length == 0 || p.args[0] == null) return;
                        Object vh = p.args[0];
                        Object iv = XposedHelpers.getObjectField(vh, "itemView");
                        if (iv instanceof View) {
                            View v = (View) iv;
                            if (isNightActive(v.getContext())) {
                                darkenTree(v);
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable t) {
            XLog.e("night", "hook RecyclerView.Adapter failed", t);
        }
    }

    /**
     * 安全适配签字画板 SignatureWidget（同时覆盖「我的-设置-签名设置」和「巡检任务结束签字」）：
     * - 底层 mBitmap / mBgColor(白) / mPaintColor(黑) 完全不改动，save() 导出的 PNG 100% 保持原版白底黑字；
     * - 仅在 onDraw() 屏幕渲染阶段将白底黑字线性映射为深炭黑底(#1B1F24) + 柔和亮白字(#E6ECF2)；
     * - getBitMap() 期间自动临时关闭夜间绘制，确保即使调用方取 DrawingCache 也是白底黑字。
     */
    private static void hookSignatureWidget(ClassLoader cl) {
        try {
            Class<?> sigCls = XposedHelpers.findClass(
                    "com.supcon.mes.middleware.ui.view.SignatureWidget", cl);
            XposedHelpers.findAndHookMethod(sigCls, "getBitMap", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    BYPASS_SIGNATURE_NIGHT_DRAW.set(Boolean.TRUE);
                }

                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    BYPASS_SIGNATURE_NIGHT_DRAW.set(Boolean.FALSE);
                }
            });
            XposedHelpers.findAndHookMethod(sigCls, "onDraw", Canvas.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (Boolean.TRUE.equals(BYPASS_SIGNATURE_NIGHT_DRAW.get())) return;
                        View v = (View) p.thisObject;
                        if (!isNightActive(v.getContext())) return;
                        Canvas canvas = (Canvas) p.args[0];
                        if (canvas == null) return;

                        canvas.drawColor(COLOR_BG_SURFACE);
                        Object bmpObj = XposedHelpers.getObjectField(v, "mBitmap");
                        if (bmpObj instanceof Bitmap) {
                            Bitmap bmp = (Bitmap) bmpObj;
                            if (!bmp.isRecycled()) {
                                canvas.drawBitmap(bmp, 0f, 0f, NIGHT_SIGNATURE_BITMAP_PAINT);
                            }
                        }
                        Object pathObj = XposedHelpers.getObjectField(v, "mPath");
                        if (pathObj instanceof Path) {
                            Object origPaintObj = XposedHelpers.getObjectField(v, "mPaint");
                            if (origPaintObj instanceof Paint) {
                                Paint orig = (Paint) origPaintObj;
                                NIGHT_SIGNATURE_LIVE_PAINT.setStrokeWidth(orig.getStrokeWidth());
                                NIGHT_SIGNATURE_LIVE_PAINT.setStrokeCap(orig.getStrokeCap());
                                NIGHT_SIGNATURE_LIVE_PAINT.setStrokeJoin(orig.getStrokeJoin());
                            } else {
                                NIGHT_SIGNATURE_LIVE_PAINT.setStrokeWidth(20f);
                            }
                            canvas.drawPath((Path) pathObj, NIGHT_SIGNATURE_LIVE_PAINT);
                        }
                        p.setResult(null);
                    } catch (Throwable t) {
                        XLog.e("night", "SignatureWidget.onDraw hook failed", t);
                    }
                }
            });
        } catch (Throwable t) {
            XLog.e("night", "hook SignatureWidget failed", t);
        }
    }

    @SuppressWarnings("deprecation")
    private static void applyWindowChrome(Window w) {
        try {
            w.setBackgroundDrawable(new ColorDrawable(COLOR_BG_PAGE));
            if (Build.VERSION.SDK_INT >= 21) {
                w.setStatusBarColor(COLOR_HEADER_NIGHT);
                w.setNavigationBarColor(COLOR_BG_PAGE);
            }
            View decor = w.getDecorView();
            if (decor != null && Build.VERSION.SDK_INT >= 23) {
                int flags = decor.getSystemUiVisibility();
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= 26) {
                    flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
                decor.setSystemUiVisibility(flags);
            }
        } catch (Throwable ignored) {}
    }

    private static boolean isExcludedActivity(Activity act) {
        String name = act.getClass().getSimpleName();
        return name.contains("Camera")
                || name.contains("Picture")
                || name.contains("ImageView")
                || name.contains("Face")
                || name.contains("Scan")
                || name.contains("Capture");
    }

    public static void darkenTree(View root) {
        if (root == null) return;
        if (Boolean.TRUE.equals(root.getTag(KEY_SKIP_NIGHT))) return;
        if (root instanceof SurfaceView || root instanceof TextureView) return;

        darkenSingleView(root);

        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            int n = g.getChildCount();
            for (int i = 0; i < n; i++) {
                darkenTree(g.getChildAt(i));
            }
        }
    }

    private static void darkenSingleView(View v) {
        if (v instanceof WebView) {
            applyWebViewNight((WebView) v);
        }

        // 0) 签名预览、签名小图标与空态占位大白插画定向护眼适配（不影响原图文件与普通照片）
        if (v instanceof ImageView) {
            adaptSpecialImageView((ImageView) v);
        }

        // 0.5) 首页顶部搜索框定向护眼配色（避免测量前变亮蓝或测量后融入深蓝顶栏）
        if (isHomeSearchBox(v)) {
            Drawable cur = v.getBackground();
            int hash = cur == null ? 0 : System.identityHashCode(cur);
            Object prevHash = v.getTag(KEY_DARKENED_BG_HASH);
            if (!(prevHash instanceof Integer) || (Integer) prevHash != hash) {
                Drawable styled = UiKit.roundedRect(
                        v.getContext(), COLOR_SEARCH_BAR_NIGHT, 4, COLOR_SEARCH_BAR_STROKE, 1);
                v.setBackground(styled);
                v.setTag(KEY_DARKENED_BG_HASH, System.identityHashCode(styled));
            }
            ((TextView) v).setTextColor(0xFFD2E1F0);
            return;
        }

        // 0.6) Material TabLayout / CardView 定向暗化（解决用户切换等页面 TabLayout / CardView 白块）
        adaptMaterialWidget(v);

        // 1) 背景暗化（跳过普通 ImageView 避免误伤图标/照片；但放行顶栏 ImageButton/操作按钮的背景以消除亮蓝块）
        if (!(v instanceof ImageView) || v instanceof ImageButton || isHeaderActionView(v)) {
            Drawable bg = v.getBackground();
            if (bg != null) {
                int hash = System.identityHashCode(bg);
                Object prevHash = v.getTag(KEY_DARKENED_BG_HASH);
                if (!(prevHash instanceof Integer) || (Integer) prevHash != hash) {
                    Drawable updated = darkenDrawable(v, bg);
                    if (updated != bg) {
                        v.setBackground(updated);
                        v.setTag(KEY_DARKENED_BG_HASH, System.identityHashCode(updated));
                    } else {
                        v.setTag(KEY_DARKENED_BG_HASH, hash);
                    }
                }
            }
        }

        // 2) 文本颜色暗化
        if (v instanceof TextView) {
            darkenTextView((TextView) v);
            adaptSignatureActionTextView((TextView) v);
        }
    }

    private static boolean isHomeSearchBox(View v) {
        if (!(v instanceof TextView)) return false;
        if (!"rightBtn".equals(viewIdName(v))) return false;
        CharSequence txt = ((TextView) v).getText();
        return txt != null && txt.toString().contains("搜索");
    }

    private static void adaptMaterialWidget(View v) {
        String clsName = v.getClass().getName();
        if (clsName.endsWith(".TabLayout")) {
            try {
                v.setBackgroundColor(COLOR_BG_SURFACE);
                if (!Boolean.TRUE.equals(v.getTag(KEY_DARKENED_TEXT))) {
                    XposedHelpers.callMethod(v, "setTabTextColors", COLOR_TEXT_SECONDARY, COLOR_TEXT_ACCENT);
                    XposedHelpers.callMethod(v, "setSelectedTabIndicatorColor", COLOR_TEXT_ACCENT);
                    v.setTag(KEY_DARKENED_TEXT, Boolean.TRUE);
                }
                Drawable bg = v.getBackground();
                if (bg != null) v.setTag(KEY_DARKENED_BG_HASH, System.identityHashCode(bg));
                // 适配 TabLayout 内部 SlidingTabIndicator / TabView 的浅灰背景（如视频监控底部栏）
                if (v instanceof ViewGroup) {
                    darkenTabLayoutChildren((ViewGroup) v);
                }
            } catch (Throwable ignored) {}
        } else if (clsName.contains("TabLayout$TabView") || clsName.contains("TabLayout$SlidingTabIndicator")) {
            Drawable bg = v.getBackground();
            if (bg != null && isLightOrGrayDrawable(bg)) {
                v.setBackgroundColor(COLOR_BG_SURFACE);
                Drawable next = v.getBackground();
                if (next != null) v.setTag(KEY_DARKENED_BG_HASH, System.identityHashCode(next));
            }
        } else if (clsName.endsWith(".CardView")) {
            if (!Boolean.TRUE.equals(v.getTag(KEY_DARKENED_TEXT))) {
                try {
                    Object csl = XposedHelpers.callMethod(v, "getCardBackgroundColor");
                    if (csl instanceof ColorStateList) {
                        int orig = ((ColorStateList) csl).getDefaultColor();
                        if (isNeutralLight(orig)) {
                            XposedHelpers.callMethod(v, "setCardBackgroundColor", COLOR_BG_SURFACE);
                        }
                    }
                    v.setTag(KEY_DARKENED_TEXT, Boolean.TRUE);
                } catch (Throwable ignored) {}
            }
        }
    }

    private static String viewIdName(View v) {
        int id = v.getId();
        if (id == View.NO_ID || id <= 0) return "";
        try {
            return v.getResources().getResourceEntryName(id);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static void adaptSpecialImageView(ImageView iv) {
        if (Boolean.TRUE.equals(iv.getTag(KEY_SIGNATURE_FILTERED))) return;
        String idName = viewIdName(iv);
        if ("signature_image".equals(idName) || "iv_sign".equals(idName) || "im_sign".equals(idName)) {
            iv.setColorFilter(NIGHT_SIGNATURE_COLOR_FILTER);
            iv.setTag(KEY_SIGNATURE_FILTERED, Boolean.TRUE);
        } else if ("back_bt".equals(idName)) {
            iv.setColorFilter(new PorterDuffColorFilter(COLOR_TEXT_PRIMARY, PorterDuff.Mode.SRC_IN));
            iv.setTag(KEY_SIGNATURE_FILTERED, Boolean.TRUE);
        } else if (NightModeRules.isEmptyIllustrationId(idName) || isInsideEmptyView(iv)) {
            iv.setColorFilter(NIGHT_EMPTY_ICON_FILTER);
            iv.setTag(KEY_SIGNATURE_FILTERED, Boolean.TRUE);
        }
    }

    private static boolean isInsideEmptyView(View v) {
        android.view.ViewParent p = v.getParent();
        for (int depth = 0; depth < 3 && p instanceof View; depth++) {
            String pid = viewIdName((View) p);
            if ("customEmptyView".equals(pid) || pid.contains("EmptyView") || pid.contains("empty_view")) {
                return true;
            }
            p = p.getParent();
        }
        return false;
    }

    private static boolean isHeaderActionView(View v) {
        if (v instanceof ImageButton) return true;
        String idName = viewIdName(v);
        if (NightModeRules.isHeaderViewId(idName)) return true;
        android.view.ViewParent p = v.getParent();
        for (int depth = 0; depth < 4 && p instanceof View; depth++) {
            View pv = (View) p;
            String pid = viewIdName(pv);
            if (NightModeRules.isHeaderViewId(pid)
                    || pv.getClass().getSimpleName().contains("SearchTitle")) {
                return true;
            }
            p = p.getParent();
        }
        return false;
    }

    private static StateListDrawable createHeaderButtonBg() {
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_pressed}, new ColorDrawable(COLOR_SEARCH_BAR_NIGHT));
        sld.addState(new int[]{}, new ColorDrawable(COLOR_HEADER_NIGHT));
        return sld;
    }

    /** 拦截业务页 initView 主动调用 StatusBarUtils 设回亮蓝状态栏，避免切页瞬间顶栏闪蓝。 */
    private static void hookStatusBarUtils(ClassLoader cl) {
        String[] clsNames = new String[]{
                "com.supcon.mes.mbap.utils.StatusBarUtils",
                "com.supcon.common.view.util.StatusBarUtils"
        };
        for (String name : clsNames) {
            try {
                Class<?> c = XposedHelpers.findClass(name, cl);
                XposedBridge.hookAllMethods(c, "setWindowStatusBarColor", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            if (p.args != null && p.args.length > 0 && p.args[0] instanceof Activity) {
                                Activity act = (Activity) p.args[0];
                                if (!isExcludedActivity(act) && isNightActive(act)) {
                                    Window w = act.getWindow();
                                    if (w != null) applyWindowChrome(w);
                                }
                            }
                        } catch (Throwable ignored) {}
                    }
                });
            } catch (Throwable ignored) {}
        }
    }

    /**
     * WebView / X5WebView 全面夜间适配 + 地图/H5 防白色闪屏引擎：
     * - Activity/WebView 初始化与页面开始加载时立即设为暗底并短暂遮罩（alpha=0，最迟 900ms 自动保底显现），
     *   消除地图与 H5 页面打开瞬间刺眼白屏；
     * - 在 onPageStart / onProgressChanged / onPageCommitVisible / onPageFinished 多节点幂等注入夜间 CSS；
     * - 地图/GIS 类页面自动进入 MapSafe 模式（不反色地图瓦片/画布，仅暗化加载底色与悬浮白控件），
     *   常规业务 H5（应急资源、应急指挥 H5、演练方案等）自动暗化整页白底并保护图片原色。
     */
    private static void hookWebViews(ClassLoader cl) {
        // 1) BaseWebViewActivity 生命周期（覆盖 WebActivity：应急资源/应急指挥(h5)/演练方案/人员定位/应急事件点等）
        //    注意：禁止对 Chromium WebView 调用 setAlpha(0f) 或高频 spam evaluateJavascript，
        //    仅在页面关键节点（initView 设暗底、onPageCommitVisible/onPageFinished 注入 CSS）轻量介入，零卡顿零 ANR。
        try {
            Class<?> baseWebCls = XposedHelpers.findClass(
                    "com.supcon.common.view.base.activity.BaseWebViewActivity", cl);
            XposedBridge.hookAllMethods(baseWebCls, "initView", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (!(p.thisObject instanceof Activity)) return;
                        Activity act = (Activity) p.thisObject;
                        if (!isNightActive(act)) return;
                        Object wvObj = XposedHelpers.getObjectField(act, "webView");
                        if (wvObj instanceof WebView) {
                            prepareWebViewDarkOnce((WebView) wvObj);
                        }
                    } catch (Throwable ignored) {}
                }
            });
            XposedBridge.hookAllMethods(baseWebCls, "onPageFinished", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (p.args != null && p.args.length >= 2 && p.args[0] instanceof WebView) {
                            final WebView wv = (WebView) p.args[0];
                            final String url = p.args[1] instanceof String ? (String) p.args[1] : wv.getUrl();
                            if (!isNightActive(wv.getContext())) return;
                            injectWebViewDarkCss(wv, url);
                            MAIN.postDelayed(() -> injectWebViewDarkCss(wv, url), 700L);
                        }
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable t) {
            XLog.e("night", "hook BaseWebViewActivity failed", t);
        }

        // 2) 兼容腾讯 X5 WebView（若宿主部分页面走 X5WebActivity）
        try {
            Class<?> baseX5Cls = XposedHelpers.findClass(
                    "com.supcon.mes.module_webview.ui.BaseX5WebViewActivity", cl);
            XposedBridge.hookAllMethods(baseX5Cls, "initView", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (!(p.thisObject instanceof Activity)) return;
                        Activity act = (Activity) p.thisObject;
                        if (!isNightActive(act)) return;
                        Object wvObj = XposedHelpers.getObjectField(act, "webView");
                        if (wvObj instanceof View) {
                            ((View) wvObj).setBackgroundColor(COLOR_BG_PAGE);
                        }
                    } catch (Throwable ignored) {}
                }
            });
            XposedBridge.hookAllMethods(baseX5Cls, "onPageFinished", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (p.args != null && p.args.length >= 2 && p.args[0] instanceof View) {
                            final View v = (View) p.args[0];
                            final String url = p.args[1] instanceof String ? (String) p.args[1] : null;
                            if (!isNightActive(v.getContext())) return;
                            injectX5DarkCss(v, url);
                            MAIN.postDelayed(() -> injectX5DarkCss(v, url), 600L);
                        }
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable ignored) {}
    }

    @SuppressWarnings("deprecation")
    private static void prepareWebViewDarkOnce(WebView wv) {
        try {
            if (Boolean.TRUE.equals(wv.getTag(KEY_WEB_INJECT_BOUND))) return;
            wv.setTag(KEY_WEB_INJECT_BOUND, Boolean.TRUE);
            WebSettings s = wv.getSettings();
            if (Build.VERSION.SDK_INT >= 33) {
                s.setAlgorithmicDarkeningAllowed(true);
            } else if (Build.VERSION.SDK_INT >= 29) {
                s.setForceDark(WebSettings.FORCE_DARK_ON);
            }
            wv.setBackgroundColor(COLOR_BG_PAGE);
            android.view.ViewParent parent = wv.getParent();
            if (parent instanceof View) {
                View pv = (View) parent;
                if (pv.getBackground() == null || isLightOrGrayDrawable(pv.getBackground())) {
                    pv.setBackgroundColor(COLOR_BG_PAGE);
                    pv.setTag(KEY_DARKENED_BG_HASH, System.identityHashCode(pv.getBackground()));
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void injectWebViewDarkCss(final WebView wv, String url) {
        try {
            if (wv == null || !isNightActive(wv.getContext())) return;
            long now = System.currentTimeMillis();
            Object lastAt = wv.getTag(KEY_WEB_VEIL_TOKEN);
            if (lastAt instanceof Long && (now - (Long) lastAt) < 180L) {
                return;
            }
            wv.setTag(KEY_WEB_VEIL_TOKEN, now);
            String effectiveUrl = (url != null && !url.isEmpty()) ? url : wv.getUrl();
            boolean forceMap = NightModeRules.isMapPageUrl(effectiveUrl);
            String js = NightModeRules.buildInjectJs(forceMap);
            wv.evaluateJavascript(js, null);
        } catch (Throwable ignored) {}
    }

    private static void injectX5DarkCss(final View x5wv, String url) {
        try {
            if (x5wv == null || !isNightActive(x5wv.getContext())) return;
            String effectiveUrl = url;
            if (effectiveUrl == null || effectiveUrl.isEmpty()) {
                Object u = XposedHelpers.callMethod(x5wv, "getUrl");
                if (u instanceof String) effectiveUrl = (String) u;
            }
            boolean forceMap = NightModeRules.isMapPageUrl(effectiveUrl);
            String js = NightModeRules.buildInjectJs(forceMap);
            XposedHelpers.callMethod(x5wv, "evaluateJavascript", js, null);
        } catch (Throwable ignored) {}
    }

    private static void adaptSignatureActionTextView(TextView tv) {
        if (Boolean.TRUE.equals(tv.getTag(KEY_SIGNATURE_FILTERED))) return;
        String idName = viewIdName(tv);
        if (!"tv_clear".equals(idName) && !"tv_last_path".equals(idName)) return;
        Drawable[] drawables = tv.getCompoundDrawablesRelative();
        boolean changed = false;
        for (int i = 0; i < drawables.length; i++) {
            if (drawables[i] != null) {
                Drawable m = drawables[i].mutate();
                m.setColorFilter(new PorterDuffColorFilter(COLOR_TEXT_PRIMARY, PorterDuff.Mode.SRC_IN));
                drawables[i] = m;
                changed = true;
            }
        }
        if (changed) {
            tv.setCompoundDrawablesRelativeWithIntrinsicBounds(
                    drawables[0], drawables[1], drawables[2], drawables[3]);
        }
        tv.setTag(KEY_SIGNATURE_FILTERED, Boolean.TRUE);
    }

    private static void applyWebViewNight(WebView wv) {
        prepareWebViewDarkOnce(wv);
    }

    private static Drawable darkenDrawable(View v, Drawable d) {
        if (d == null) return null;

        if (d instanceof ColorDrawable) {
            int orig = ((ColorDrawable) d).getColor();
            int mapped = remapBgColor(v, orig, false);
            if (mapped != orig) {
                return new ColorDrawable(mapped);
            }
            return d;
        }

        if (d instanceof GradientDrawable) {
            if (Build.VERSION.SDK_INT >= 24) {
                GradientDrawable gd = (GradientDrawable) d.mutate();
                ColorStateList csl = gd.getColor();
                boolean hasCorners = hasCornerRadius(gd);
                if (csl != null) {
                    int orig = csl.getDefaultColor();
                    int mapped = remapBgColor(v, orig, hasCorners);
                    if (mapped != orig) {
                        gd.setColor(mapped);
                    }
                }
                darkenGradientStroke(gd);
                return gd;
            }
            return d;
        }

        if (d instanceof LayerDrawable) {
            LayerDrawable ld = (LayerDrawable) d.mutate();
            int count = ld.getNumberOfLayers();
            for (int i = 0; i < count; i++) {
                Drawable child = ld.getDrawable(i);
                Drawable next = darkenDrawable(v, child);
                if (next != null && next != child) {
                    ld.setDrawable(i, next);
                }
            }
            return ld;
        }

        if (Build.VERSION.SDK_INT >= 23 && d instanceof DrawableWrapper) {
            DrawableWrapper dw = (DrawableWrapper) d.mutate();
            Drawable inner = dw.getDrawable();
            Drawable next = darkenDrawable(v, inner);
            if (next != null && next != inner) {
                dw.setDrawable(next);
            }
            return dw;
        }

        if (d instanceof StateListDrawable) {
            Drawable cur = d.getCurrent();
            boolean headerAction = isHeaderActionView(v);
            if (cur instanceof GradientDrawable && Build.VERSION.SDK_INT >= 24) {
                ColorStateList csl = ((GradientDrawable) cur).getColor();
                if (csl != null) {
                    int c = csl.getDefaultColor();
                    if (isNeutralLightOrMidGray(c)) {
                        ((GradientDrawable) cur.mutate()).setColor(COLOR_BG_ELEVATED);
                    } else if (isBrandBlue(c) && (headerAction || !isSmallPill(v))) {
                        if (headerAction) {
                            return createHeaderButtonBg();
                        }
                        ((GradientDrawable) cur.mutate()).setColor(COLOR_HEADER_NIGHT);
                    }
                }
            } else if (cur instanceof ColorDrawable) {
                int c = ((ColorDrawable) cur).getColor();
                if (isNeutralLightOrMidGray(c)) {
                    return new ColorDrawable(COLOR_BG_SURFACE);
                }
                if (isBrandBlue(c) && (headerAction || !isSmallPill(v))) {
                    return headerAction ? createHeaderButtonBg() : new ColorDrawable(COLOR_HEADER_NIGHT);
                }
            }
            return d;
        }

        if (d instanceof BitmapDrawable || d instanceof NinePatchDrawable) {
            // 非 ImageView 的装饰性容器背景图（如首页「我的待办」白底装饰条）：用深色正片叠底消除刺眼白块
            if (!isSmallPill(v)) {
                Drawable m = d.mutate();
                m.setColorFilter(new PorterDuffColorFilter(COLOR_BG_SURFACE, PorterDuff.Mode.MULTIPLY));
                return m;
            }
            return d;
        }

        // Material Components 的 MaterialShapeDrawable（TabLayout / MaterialButton / Card 等内部白底）
        if (d.getClass().getName().endsWith(".MaterialShapeDrawable")) {
            try {
                Drawable m = d.mutate();
                Object fill = XposedHelpers.callMethod(m, "getFillColor");
                if (fill instanceof ColorStateList) {
                    int orig = ((ColorStateList) fill).getDefaultColor();
                    int mapped = remapBgColor(v, orig, true);
                    if (mapped != orig) {
                        XposedHelpers.callMethod(m, "setFillColor", ColorStateList.valueOf(mapped));
                    }
                }
                Object stroke = XposedHelpers.callMethod(m, "getStrokeColor");
                if (stroke instanceof ColorStateList) {
                    int sc = ((ColorStateList) stroke).getDefaultColor();
                    if (isNeutralLight(sc)) {
                        XposedHelpers.callMethod(m, "setStrokeColor", ColorStateList.valueOf(COLOR_BG_DIVIDER));
                    }
                }
                return m;
            } catch (Throwable ignored) {}
        }

        return d;
    }

    private static void darkenGradientStroke(GradientDrawable gd) {
        try {
            Object state = gd.getConstantState();
            if (state == null) return;
            Object strokeCsl = XposedHelpers.getObjectField(state, "mStrokeColors");
            int strokeW = XposedHelpers.getIntField(state, "mStrokeWidth");
            if (strokeW > 0 && strokeCsl instanceof ColorStateList) {
                int sc = ((ColorStateList) strokeCsl).getDefaultColor();
                if (isNeutralLight(sc) || (Color.alpha(sc) > 0 && saturation(sc) < 0.16f && luminance(sc) >= 165)) {
                    gd.setStroke(strokeW, COLOR_BG_DIVIDER);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static boolean hasCornerRadius(GradientDrawable gd) {
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                if (gd.getCornerRadius() > 0f) return true;
                float[] radii = gd.getCornerRadii();
                if (radii != null) {
                    for (float r : radii) {
                        if (r > 0f) return true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static int remapBgColor(View v, int color, boolean rounded) {
        int a = Color.alpha(color);
        if (a < 20) return color;

        float sat = saturation(color);
        float lum = luminance(color);

        // 1) 中性白/浅灰/分割线灰
        if (sat < 0.16f) {
            boolean isDivider = isThinDivider(v);
            if (isDivider && lum >= 150) {
                return COLOR_BG_DIVIDER;
            }
            if (lum >= 238) {
                // 纯白：输入框/圆角胶囊用稍浅的 ELEVATED，普通卡片/白底容器用 SURFACE
                if (v instanceof EditText) return COLOR_BG_ELEVATED;
                return COLOR_BG_SURFACE;
            }
            if (lum >= 210) {
                // 浅灰（#F2F3F5 / #F6F6F6 / #EEEEEE）：小胶囊/按钮/输入框用 ELEVATED，大页面底用 PAGE
                if (rounded || v instanceof TextView) return COLOR_BG_ELEVATED;
                return COLOR_BG_PAGE;
            }
            if (lum >= 165) {
                return COLOR_BG_DIVIDER;
            }
            return color;
        }

        // 2) 高亮品牌蓝顶栏、顶栏操作按钮与浅蓝搜索框（降亮顶栏及左右亮蓝块，保留业务区小状态胶囊原色）
        if (isBrandBlue(color) && (isHeaderActionView(v) || !isSmallPill(v))) {
            if (rounded && lum >= 120f && !isHeaderActionView(v)) {
                return COLOR_SEARCH_BAR_NIGHT;
            }
            return COLOR_HEADER_NIGHT;
        }

        return color;
    }

    private static void darkenTextView(TextView tv) {
        int cur = tv.getCurrentTextColor();
        if (Color.alpha(cur) < 20) return;

        // 保护：如果当前按钮/胶囊本身是高饱和深/彩色实底（红/绿/蓝），保留白字
        float lum = luminance(cur);
        float sat = saturation(cur);

        // 处理 RadioButton / CheckBox 等带选中态的 ColorStateList，避免覆盖选中高亮
        ColorStateList csl = tv.getTextColors();
        if (tv instanceof CompoundButton && csl != null && csl.isStateful()) {
            if (!Boolean.TRUE.equals(tv.getTag(KEY_DARKENED_TEXT))) {
                int defColor = csl.getDefaultColor();
                if (saturation(defColor) < 0.18f && luminance(defColor) < 165) {
                    int checkedColor = COLOR_TEXT_ACCENT;
                    int[][] states = new int[][]{
                            new int[]{android.R.attr.state_checked},
                            new int[]{android.R.attr.state_selected},
                            new int[]{}
                    };
                    int[] colors = new int[]{checkedColor, checkedColor, COLOR_TEXT_SECONDARY};
                    tv.setTextColor(new ColorStateList(states, colors));
                    tv.setTag(KEY_DARKENED_TEXT, Boolean.TRUE);
                }
            }
            return;
        }

        int chroma = Math.max(Color.red(cur), Math.max(Color.green(cur), Color.blue(cur)))
                - Math.min(Color.red(cur), Math.min(Color.green(cur), Color.blue(cur)));
        if (sat < 0.18f || (lum < 75f && chroma < 42)) {
            if (lum < 85f) {
                tv.setTextColor(COLOR_TEXT_PRIMARY);
            } else if (lum < 165f) {
                tv.setTextColor(COLOR_TEXT_SECONDARY);
            }
        } else if (isBrandBlue(cur) && lum < 160f) {
            // 深蓝文字在暗底上提亮为柔和亮蓝，避免暗底暗字看不清
            if (!(tv instanceof Button && isColoredBg(tv))) {
                tv.setTextColor(COLOR_TEXT_ACCENT);
            }
        }

        if (tv instanceof EditText) {
            tv.setHintTextColor(COLOR_TEXT_HINT);
        } else {
            int hintColor = tv.getCurrentHintTextColor();
            if (Color.alpha(hintColor) >= 20
                    && saturation(hintColor) < 0.18f
                    && luminance(hintColor) < 155f) {
                tv.setHintTextColor(COLOR_TEXT_HINT);
            }
        }
    }

    private static boolean isColoredBg(View v) {
        Drawable bg = v.getBackground();
        if (bg instanceof ColorDrawable) {
            return saturation(((ColorDrawable) bg).getColor()) >= 0.25f;
        }
        if (bg instanceof GradientDrawable && Build.VERSION.SDK_INT >= 24) {
            ColorStateList c = ((GradientDrawable) bg).getColor();
            return c != null && saturation(c.getDefaultColor()) >= 0.25f;
        }
        return false;
    }

    private static boolean isThinDivider(View v) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp == null) return false;
        int maxThin = UiKit.dp(v.getContext(), 2);
        return (lp.height > 0 && lp.height <= maxThin) || (lp.width > 0 && lp.width <= maxThin);
    }

    private static boolean isSmallPill(View v) {
        int w = v.getWidth();
        int h = v.getHeight();
        int screenW = v.getResources().getDisplayMetrics().widthPixels;
        int screenH = v.getResources().getDisplayMetrics().heightPixels;
        if (w <= 0 || h <= 0) {
            ViewGroup.LayoutParams lp = v.getLayoutParams();
            if (lp != null) {
                if (lp.width == ViewGroup.LayoutParams.MATCH_PARENT
                        || lp.height == ViewGroup.LayoutParams.MATCH_PARENT
                        || (lp.width > 0 && lp.width >= screenW * 0.55f)
                        || (lp.height > 0 && lp.height >= screenH * 0.55f)) {
                    return false;
                }
            }
            return v instanceof TextView && !(v instanceof ViewGroup);
        }
        return w < screenW * 0.55f && h < screenH * 0.55f;
    }

    private static void darkenTabLayoutChildren(ViewGroup vg) {
        for (int i = 0; i < vg.getChildCount(); i++) {
            View child = vg.getChildAt(i);
            Drawable bg = child.getBackground();
            if (bg != null && isLightOrGrayDrawable(bg)) {
                child.setBackgroundColor(COLOR_BG_SURFACE);
                Drawable next = child.getBackground();
                if (next != null) child.setTag(KEY_DARKENED_BG_HASH, System.identityHashCode(next));
            }
            if (child instanceof ViewGroup) {
                darkenTabLayoutChildren((ViewGroup) child);
            }
        }
    }

    private static boolean isLightOrGrayDrawable(Drawable d) {
        if (d == null) return false;
        if (d instanceof ColorDrawable) {
            return isNeutralLightOrMidGray(((ColorDrawable) d).getColor());
        }
        if (d instanceof GradientDrawable && Build.VERSION.SDK_INT >= 24) {
            ColorStateList csl = ((GradientDrawable) d).getColor();
            return csl != null && isNeutralLightOrMidGray(csl.getDefaultColor());
        }
        if (d instanceof StateListDrawable) {
            return isLightOrGrayDrawable(d.getCurrent());
        }
        if (d instanceof LayerDrawable) {
            LayerDrawable ld = (LayerDrawable) d;
            for (int i = 0; i < ld.getNumberOfLayers(); i++) {
                if (isLightOrGrayDrawable(ld.getDrawable(i))) return true;
            }
        }
        if (Build.VERSION.SDK_INT >= 23 && d instanceof DrawableWrapper) {
            return isLightOrGrayDrawable(((DrawableWrapper) d).getDrawable());
        }
        return false;
    }

    private static boolean isNeutralLight(int color) {
        return Color.alpha(color) >= 20 && saturation(color) < 0.16f && luminance(color) >= 200f;
    }

    private static boolean isNeutralLightOrMidGray(int color) {
        return Color.alpha(color) >= 20 && saturation(color) < 0.16f && luminance(color) >= 165f;
    }

    private static boolean isBrandBlue(int color) {
        int r = Color.red(color);
        int g = Color.green(color);
        int b = Color.blue(color);
        return b > r + 45 && b > g + 10 && b >= 140;
    }

    private static float luminance(int color) {
        return 0.299f * Color.red(color) + 0.587f * Color.green(color) + 0.114f * Color.blue(color);
    }

    private static float saturation(int color) {
        int r = Color.red(color);
        int g = Color.green(color);
        int b = Color.blue(color);
        int max = Math.max(r, Math.max(g, b));
        int min = Math.min(r, Math.min(g, b));
        if (max == 0) return 0f;
        return (max - min) / (float) max;
    }
}
