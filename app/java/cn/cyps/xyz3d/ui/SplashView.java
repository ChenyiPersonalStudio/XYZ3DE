package cn.cyps.xyz3d.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import java.io.InputStream;

/**
 * 启动动画：星芒展开 → 线框立方体 → 标识浮现 → 整体淡出。
 *
 * 为什么用手绘 Canvas 而不是 Animation 对象：整个过程是一条时间轴（星芒/立方体/标识/底部细线
 * 各自有出现和消失的时机），用一个 onDraw 按 t 算一切最直观，也不会出现几个动画互相抢状态。
 *
 * 体积很小、失败也不影响使用：标识图片读不到就退化成文字，动画逻辑本身不碰网络/存储。
 * 动画期间吃掉所有触摸，避免用户误触到下面的演示场景。
 */
public final class SplashView extends View {

    public interface Done {
        void onSplashDone();
    }

    private static final int BG = Color.parseColor("#08080A");
    private static final int FG = Color.parseColor("#F3F0E8");
    private static final int NEON = Color.parseColor("#D8FF3E");
    private static final int DIMMED = Color.parseColor("#8B8B93");

    /** 星芒展开结束（放慢过：1.9s 总时长在真机上感觉"一下就过去了"，现在 3.0s） */
    private static final long T_RAYS = 1000L;
    /** 标识开始浮现 */
    private static final long T_REVEAL = 1150L;
    /** 开始整体淡出 */
    private static final long T_FADE = 2500L;
    /** 动画结束 */
    private static final long T_END = 3000L;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private Bitmap logo;
    private long startAt = 0L;
    private Done done;
    private boolean finished;

    public SplashView(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        textPaint.setTypeface(Typeface.create("monospace", Typeface.BOLD));
        textPaint.setTextAlign(Paint.Align.CENTER);
        try {
            InputStream in = context.getAssets().open("xyz3d_logo.png");
            try {
                logo = BitmapFactory.decodeStream(in);
            } finally {
                in.close();
            }
        } catch (Throwable ignored) {
            logo = null; // 读不到就画文字，动画照常
        }
        setClickable(true);
    }

    /** 开始播放；done 在淡出结束后回调一次 */
    public void start(Done d) {
        if (startAt != 0L) return;
        done = d;
        startAt = SystemClock.uptimeMillis();
        postInvalidateOnAnimation();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (finished) return;
        long now = SystemClock.uptimeMillis();
        if (startAt == 0L) startAt = now;
        long t = now - startAt;

        canvas.drawColor(BG);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0f || h <= 0f) {
            postInvalidateOnAnimation();
            return;
        }

        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float unit = Math.min(w, h);

        drawRays(canvas, cx, cy, unit, t);
        drawWireCube(canvas, cx, cy, unit, t);
        drawLogo(canvas, cx, cy, w, unit, t);
        drawBottomLine(canvas, cx, cy, w, unit, t);

        // 整体淡出：用 View 的 alpha，下层的演示场景自然露出来
        float fade = 1f - clamp01((t - T_FADE) / (float) (T_END - T_FADE));
        setAlpha(fade);

        if (t >= T_END) {
            finish();
            return;
        }
        postInvalidateOnAnimation();
    }

    /** 星芒：18 条线从中心炸开，三条里有一条荧光绿作为重音 */
    private void drawRays(Canvas canvas, float cx, float cy, float unit, long t) {
        float rp = clamp01(t / (float) T_RAYS);
        float re = easeOut(rp);
        float alpha = 255f * (1f - clamp01((t - 560f) / 700f));
        if (alpha <= 2f) return;
        final int rays = 18;
        for (int i = 0; i < rays; i++) {
            double a = i * Math.PI * 2.0 / rays + 0.25 * (t / 1000.0);
            float inner = unit * (0.05f + 0.09f * re);
            float mul = (i % 3 == 0) ? 1.18f : 0.92f;
            float outer = unit * (0.15f + 0.25f * re) * mul;
            float x1 = cx + (float) Math.cos(a) * inner;
            float y1 = cy + (float) Math.sin(a) * inner;
            float x2 = cx + (float) Math.cos(a) * outer;
            float y2 = cy + (float) Math.sin(a) * outer;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.2f * density);
            paint.setColor((i % 3 == 0) ? NEON : FG);
            paint.setAlpha((int) alpha);
            canvas.drawLine(x1, y1, x2, y2, paint);
            if (i % 3 == 0) {
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(x2, y2, 1.6f * density, paint);
            }
        }
    }

    /** 线框立方体：跟着星芒出现、随标识浮现淡出，过程中慢慢转一点角度 */
    private void drawWireCube(Canvas canvas, float cx, float cy, float unit, long t) {
        float cubeIn = clamp01((t - 80f) / 850f);
        float cubeOut = clamp01((t - (T_REVEAL - 320f)) / 650f);
        float alpha = 235f * easeOut(cubeIn) * (1f - cubeOut);
        if (alpha <= 2f) return;

        float s = unit * 0.105f * (0.35f + 0.65f * easeOut(cubeIn)) * (1f - 0.35f * cubeOut);
        float rot = 0.6f * easeOut(cubeIn) - 0.5f * cubeOut;
        float cosr = (float) Math.cos(rot);
        float sinr = (float) Math.sin(rot);
        float ca = (float) Math.cos(Math.toRadians(30));
        float sa = (float) Math.sin(Math.toRadians(30));

        float[][] pts = new float[8][2];
        for (int i = 0; i < 8; i++) {
            float x = ((i & 1) == 0) ? -1f : 1f;
            float y = ((i & 2) == 0) ? -1f : 1f;
            float z = ((i & 4) == 0) ? -1f : 1f;
            float xr = x * cosr + z * sinr;
            float zr = -x * sinr + z * cosr;
            pts[i][0] = cx + (xr - zr) * ca * s;
            pts[i][1] = cy - y * s + (xr + zr) * sa * s;
        }
        int[][] edges = { {0,1},{1,3},{3,2},{2,0},{4,5},{5,7},{7,6},{6,4},{0,4},{1,5},{2,6},{3,7} };
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.6f * density);
        paint.setColor(NEON);
        paint.setAlpha((int) alpha);
        for (int i = 0; i < edges.length; i++) {
            canvas.drawLine(pts[edges[i][0]][0], pts[edges[i][0]][1],
                    pts[edges[i][1]][0], pts[edges[i][1]][1], paint);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(FG);
        paint.setAlpha((int) alpha);
        for (int i = 0; i < 8; i++) {
            canvas.drawCircle(pts[i][0], pts[i][1], 1.8f * density, paint);
        }
    }

    /** 定稿标识：从 0.94 倍放大到 1.0，轻微上浮并淡入 */
    private void drawLogo(Canvas canvas, float cx, float cy, float w, float unit, long t) {
        float lp = clamp01((t - T_REVEAL) / 700f);
        if (lp <= 0.001f) return;
        float le = easeOut(lp);
        int alpha = (int) (255f * clamp01(lp * 1.2f));

        if (logo != null && logo.getWidth() > 0) {
            float drawW = Math.min(w * 0.76f, unit);
            float drawH = drawW * logo.getHeight() / (float) logo.getWidth();
            float scale = 0.94f + 0.06f * le;
            float lw = drawW * scale;
            float lh = drawH * scale;
            float left = cx - lw * 0.5f;
            float top = cy - lh * 0.5f - (1f - le) * 8f * density;
            paint.setStyle(Paint.Style.FILL);
            paint.setAlpha(alpha);
            canvas.drawBitmap(logo, null, new RectF(left, top, left + lw, top + lh), paint);
            return;
        }

        // 兜底：资源丢了也把名字显示出来
        textPaint.setColor(FG);
        textPaint.setAlpha(alpha);
        textPaint.setTextSize(Math.min(w * 0.085f, unit * 0.11f));
        canvas.drawText("XYZ 3D ENGINE", cx, cy + textPaint.getTextSize() * 0.35f, textPaint);
        textPaint.setColor(DIMMED);
        textPaint.setAlpha(alpha);
        textPaint.setTextSize(Math.min(w * 0.032f, unit * 0.042f));
        canvas.drawText("CY-PS.CN × BETA", cx, cy + textPaint.getTextSize() * 2.6f, textPaint);
    }

    /** 底部一条细线：给"正在启动"一点进度感，到标识出现后收尾 */
    private void drawBottomLine(Canvas canvas, float cx, float cy, float w, float unit, long t) {
        float p = clamp01((t - 500f) / (float) (T_FADE - 500L));
        if (p <= 0f || p >= 1f) return;
        float lineW = w * 0.38f * easeOut(p);
        float y = cy + unit * 0.115f;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(NEON);
        paint.setAlpha(170);
        canvas.drawRect(cx - lineW * 0.5f, y, cx + lineW * 0.5f, y + Math.max(1f, 1.2f * density), paint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        return true; // 动画期间吃掉触摸
    }

    private void finish() {
        if (finished) return;
        finished = true;
        setAlpha(0f);
        setVisibility(GONE);
        if (done != null) {
            try {
                done.onSplashDone();
            } catch (Throwable ignored) {
                // 回调失败不影响进入主界面
            }
        }
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    private static float easeOut(float p) {
        float q = 1f - p;
        return 1f - q * q * q;
    }
}
