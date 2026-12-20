package cn.cyps.xyz3d;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import cn.cyps.xyz3d.ui.ShareApp;
import cn.cyps.xyz3d.ui.SplashView;
import cn.cyps.xyz3d.ui.Strings;

/**
 * XYZ 3D ENGINE 主界面。
 *
 * 布局（全部代码构建，不用 XML —— 改起来比 XML 直观）：
 *   顶层 FrameLayout
 *     ├── EngineView（3D 渲染，铺满）
 *     ├── 顶栏：应用名 + FPS
 *     └── 底栏：自动旋转 / 网格 / 重置视角
 *
 * 平板适配：按屏幕宽度（dp）放大控件尺寸与间距，避免平板上按钮小得点不中。
 */
public final class MainActivity extends Activity {

    /** 语言偏好：和 EditorActivity 共用同一份 SharedPreferences，键固定 "lang"，0 中文 / 1 英文 */
    private static final String PREFS = "xyz3d";
    private static final String PREF_LANG = "lang";

    private static final int BG = Color.parseColor("#08080A");
    private static final int FG = Color.parseColor("#F3F0E8");
    private static final int DIMMED = Color.parseColor("#8B8B93");
    private static final int NEON = Color.parseColor("#D8FF3E");
    private static final int BORDER = Color.parseColor("#2A2A31");

    private EngineView engineView;
    private TextView fpsView;
    private boolean autoRotate = true;
    private boolean gridOn = true;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable fpsTick = new Runnable() {
        @Override
        public void run() {
            if (fpsView != null && engineView != null) {
                String err = engineView.getError();
                if (err != null) {
                    fpsView.setText(Strings.get("demo.fps_error"));
                    fpsView.setTextColor(Color.parseColor("#F85149"));
                } else {
                    fpsView.setText(Strings.format("demo.fps_value",
                            Integer.valueOf(Math.round(engineView.getFps()))));
                    fpsView.setTextColor(NEON);
                }
            }
            handler.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 先按偏好设语言，再建界面：下面顶栏/底栏的文案都从 Strings 取
        Strings.setLang(loadLang());
        CrashLog.install(getApplicationContext());
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);

        engineView = new EngineView(this);
        root.addView(engineView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        root.addView(buildTopBar(), new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP));

        root.addView(buildBottomBar(), new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM));

        setContentView(root);

        // 启动动画：星芒展开 → 线框立方体 → 标识浮现 → 淡出。
        // 任何一步失败都只是"没有动画"，绝不能拦着进主界面。
        try {
            final SplashView splash = new SplashView(this);
            root.addView(splash, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
            final FrameLayout rootView = root;
            splash.start(new SplashView.Done() {
                @Override
                public void onSplashDone() {
                    try {
                        rootView.removeView(splash);
                    } catch (Throwable ignored) {
                        // 已经移除或父容器没了都无所谓
                    }
                }
            });
        } catch (Throwable ignored) {
            // 动画起不来就直接进主界面
        }

        // 上次如果闪退过，把堆栈弹出来（没有真机调试通道，只能让故障可见、可复制）
        CrashLog.showIfAny(this);

        // 设备低于最低要求（Android 7.0 / OpenGL ES 3.0）就弹警告，别让用户对着黑屏猜
        DeviceCheck.checkAndWarn(this);
    }

    /* ---------------------------------------------------------------- 顶栏 */

    /** 当前版本号（manifest versionName）；取不到返回空串 */
    private String appVersion() {
        try {
            String v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return v == null ? "" : v;
        } catch (Throwable t) {
            return "";
        }
    }

    private View buildTopBar() {
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(16), dp(14), dp(16), dp(10));

        TextView title = new TextView(this);
        title.setText(Strings.get("app.title"));
        title.setTextColor(FG);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, uiScale() >= 1.35f ? 15 : 13);
        title.setTypeface(Typeface.create("monospace", Typeface.BOLD));
        top.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // v0.14.1：标题右侧显示版本号（manifest versionName）
        TextView versionView = new TextView(this);
        String ver = appVersion();
        versionView.setText(Strings.format("app.version", ver.length() == 0 ? "?" : ver));
        versionView.setTextColor(DIMMED);
        versionView.setTextSize(TypedValue.COMPLEX_UNIT_SP, uiScale() >= 1.35f ? 11 : 10);
        versionView.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
        LinearLayout.LayoutParams verLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        verLp.rightMargin = dp(8);
        top.addView(versionView, verLp);

        TextView editorBtn = new TextView(this);
        editorBtn.setText(Strings.get("demo.editor"));
        editorBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, uiScale() >= 1.35f ? 13 : 12);
        editorBtn.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
        editorBtn.setGravity(Gravity.CENTER);
        editorBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        GradientDrawable editorBg = new GradientDrawable();
        editorBg.setCornerRadius(dp(7));
        editorBg.setColor(NEON);
        editorBg.setStroke(dp(1), NEON);
        editorBtn.setBackground(editorBg);
        editorBtn.setTextColor(BG);
        editorBtn.setClickable(true);
        editorBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, cn.cyps.xyz3d.ui.EditorActivity.class));
            }
        });
        LinearLayout.LayoutParams editorLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        editorLp.rightMargin = dp(10);
        top.addView(editorBtn, editorLp);

        fpsView = new TextView(this);
        fpsView.setText(Strings.get("demo.fps_idle"));
        fpsView.setTextColor(NEON);
        fpsView.setTextSize(TypedValue.COMPLEX_UNIT_SP, uiScale() >= 1.35f ? 12 : 11);
        fpsView.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
        top.addView(fpsView);

        TextView langBtn = buildLangButton();
        LinearLayout.LayoutParams langLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        langLp.leftMargin = dp(10);
        top.addView(langBtn, langLp);

        return top;
    }

    /* ---------------------------------------------------------------- 底栏 */

    private View buildBottomBar() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);

        TextView hint = new TextView(this);
        hint.setText(Strings.get("demo.hint"));
        hint.setTextColor(DIMMED);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        hint.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
        hint.setPadding(dp(18), 0, dp(18), dp(2));
        wrap.addView(hint);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(14), dp(6), dp(14), dp(18));

        TextView rotateBtn = makeButton(Strings.get("demo.auto_rotate"), autoRotate);
        rotateBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                autoRotate = !autoRotate;
                engineView.setAutoRotate(autoRotate);
                styleToggle((TextView) v, autoRotate);
            }
        });
        bar.addView(rotateBtn, buttonParams());

        TextView gridBtn = makeButton(Strings.get("demo.grid"), gridOn);
        gridBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                gridOn = !gridOn;
                engineView.setGridVisible(gridOn);
                styleToggle((TextView) v, gridOn);
            }
        });
        bar.addView(gridBtn, buttonParams());

        TextView resetBtn = makeButton(Strings.get("demo.reset_view"), false);
        resetBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                engineView.resetCamera();
            }
        });
        bar.addView(resetBtn, buttonParams());

        // v0.15：分享 App —— 分享下载链接 / 安装包 APK / 复制链接
        TextView shareBtn = makeButton(Strings.get("demo.share"), false);
        shareBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ShareApp.chooser(MainActivity.this);
            }
        });
        bar.addView(shareBtn, buttonParams());

        // 窄屏（320dp）四颗按钮排不下时让按钮条横向滑动，不挤掉「分享」
        HorizontalScrollView barScroll = new HorizontalScrollView(this);
        barScroll.setHorizontalScrollBarEnabled(false);
        barScroll.addView(bar);
        wrap.addView(barScroll);
        return wrap;
    }

    /* ---------------------------------------------------------------- 尺寸与样式 */

    /** 平板/大屏放大控件：600dp 以上 1.35 倍，900dp 以上 1.6 倍 */
    private float uiScale() {
        float widthDp = getResources().getDisplayMetrics().widthPixels
                / getResources().getDisplayMetrics().density;
        if (widthDp >= 900f) return 1.6f;
        if (widthDp >= 600f) return 1.35f;
        return 1f;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density * uiScale());
    }

    private LinearLayout.LayoutParams buttonParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(8);
        return lp;
    }

    private TextView makeButton(String label, boolean on) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, uiScale() >= 1.35f ? 13 : 12);
        tv.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(14), dp(9), dp(14), dp(9));
        styleToggle(tv, on);
        tv.setClickable(true);
        tv.setFocusable(true);
        return tv;
    }

    /** 选中 = 荧光绿底黑字；未选中 = 透明底带描边 */
    private void styleToggle(TextView tv, boolean on) {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dp(8));
        bg.setColor(on ? NEON : Color.TRANSPARENT);
        bg.setStroke(dp(1), on ? NEON : BORDER);
        tv.setBackground(bg);
        tv.setTextColor(on ? BG : FG);
    }

    /* ---------------------------------------------------------------- 语言 */

    /** 读语言偏好；读不到就按中文，别让启动挂在偏好上 */
    private int loadLang() {
        try {
            return getSharedPreferences(PREFS, MODE_PRIVATE).getInt(PREF_LANG, Strings.ZH);
        } catch (Throwable t) {
            return Strings.ZH;
        }
    }

    /** 演示页右上角的语言切换小按钮：显示 "EN / 中文"，点了切换并重建界面 */
    private TextView buildLangButton() {
        TextView langBtn = new TextView(this);
        langBtn.setText(Strings.get("lang.toggle"));
        langBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, uiScale() >= 1.35f ? 11 : 10);
        langBtn.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
        langBtn.setGravity(Gravity.CENTER);
        langBtn.setPadding(dp(8), dp(4), dp(8), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(6));
        bg.setColor(Color.TRANSPARENT);
        bg.setStroke(dp(1), BORDER);
        langBtn.setBackground(bg);
        langBtn.setTextColor(FG);
        langBtn.setClickable(true);
        langBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleLanguage();
            }
        });
        return langBtn;
    }

    /** 切到另一种语言：存偏好 → 更新文案表 → recreate，界面全部重建后就是新语言 */
    private void toggleLanguage() {
        int next = Strings.isEn() ? Strings.ZH : Strings.EN;
        try {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt(PREF_LANG, next).apply();
        } catch (Throwable ignored) {
            // 存不进去只影响下次启动，这次照样切
        }
        Strings.setLang(next);
        recreate();
    }

    /* ---------------------------------------------------------------- 生命周期 */

    @Override
    protected void onResume() {
        super.onResume();
        engineView.onResume();
        handler.postDelayed(fpsTick, 400);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(fpsTick);
        engineView.onPause();
        super.onPause();
    }
}
