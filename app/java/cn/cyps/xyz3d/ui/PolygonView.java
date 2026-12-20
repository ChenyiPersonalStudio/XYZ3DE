package cn.cyps.xyz3d.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;

/**
 * 多边形截面绘制面板：全屏不透明地盖在 3D 视图上，点出一圈点（XZ 平面），
 * 点「生成」后把世界坐标回调给 EditorActivity 挤出成实体。
 *
 * 为什么不用子 View / XML（同 ProfileView）：
 * 1. 面板要盖在 GLSurfaceView 上，自绘一层不透明 View 不会引出 SurfaceView 的层级/透明合成问题；
 * 2. 网格、折线、按钮要求同一种线宽与圆角，统一在 Canvas 上画最省事，也方便按宽高自适应；
 * 3. 触摸全吞，点空白处不会漏到后面的 3D 视图里。
 *
 * 坐标约定（契约第五节）：世界 X 向右、世界 Z 向下，屏幕中心是原点；
 * 1 世界单位 = min(宽, 高) / 8 像素，所以可视范围正好是 ±4 世界单位。
 * 绘制区就是以屏幕中心为中心、边长 min(宽, 高) 的正方形，网格与十字中心线都画在里面。
 * 点在范围外不丢弃，自动夹到 ±4 的边界上（契约要求"超出自动夹住"）。
 *
 * 回调约定：至少 3 个点才回调 onGenerate，否则只在状态行给红字提示、不回调；
 * 点「取消」回调 onCancel，由上层把面板藏起来。
 */
public final class PolygonView extends View {

    public interface Listener {
        void onCancel();

        /** 多边形顶点（XZ 平面，单位 = 世界单位，中心在原点附近）；至少 3 个点才会回调 */
        void onGenerate(float[] xs, float[] zs);
    }

    /* 配色沿用 MainActivity/EditorActivity，禁止渐变和发光 */
    private static final int BG = Color.parseColor("#08080A");
    private static final int PANEL = Color.parseColor("#0B0B0E");
    private static final int FG = Color.parseColor("#F3F0E8");
    private static final int DIMMED = Color.parseColor("#8B8B93");
    private static final int NEON = Color.parseColor("#D8FF3E");
    private static final int BORDER = Color.parseColor("#2A2A31");
    private static final int DANGER = Color.parseColor("#F85149");

    /** 1 世界单位 = min(宽, 高) / UNIT_DIVISOR 像素，契约固定为 8（于是可视范围 ±4） */
    private static final float UNIT_DIVISOR = 8f;
    /** 世界坐标可见半范围：网格从 -4 画到 +4，点也夹在这个范围 */
    private static final float WORLD_HALF = 4f;
    /** 点太多会拖慢挤出与后续编辑，限一个上限，超了给提示而不是崩 */
    private static final int MAX_POINTS = 64;

    /* 按钮编号就是命中数组下标；前五个是预设，后四个是操作 */
    private static final int BTN_SQUARE = 0;
    private static final int BTN_TRIANGLE = 1;
    private static final int BTN_HEXAGON = 2;
    private static final int BTN_STAR = 3;
    private static final int BTN_CIRCLE = 4;
    private static final int BTN_UNDO = 5;
    private static final int BTN_CLEAR = 6;
    private static final int BTN_CANCEL = 7;
    private static final int BTN_GENERATE = 8;
    private static final int BTN_COUNT = 9;
    private static final int NO_PRESS = -1;

    /* 界面文案：构造时按当前语言取一次；切语言会 recreate()，面板跟着重建 */
    private final String title;
    private final String hint;
    private final String[] row1Labels;
    private final String[] row2Labels;

    /* 预设多边形：每两个 float 一个点 {x, z}，都在 ±1.5 世界单位内，别贴边 */
    private static final float[][] PRESETS = {
            regularPolygon(4, 1.05f, 45f),    // 方形：边长约 1.48，横平竖直
            regularPolygon(3, 1.30f, -90f),   // 三角：尖朝上
            regularPolygon(6, 1.30f, 0f),     // 六边形
            starPolygon(5, 1.40f, 0.56f),     // 五角星：外圈/内圈交替
            regularPolygon(24, 1.30f, 0f)     // 圆形：24 边形已经看不出棱角
    };

    private final Typeface mono = Typeface.create("monospace", Typeface.NORMAL);

    private final Paint bgPaint = new Paint();
    private final Paint panelPaint = new Paint();
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint axisPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint statusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint btnTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint btnFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint btnStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF[] buttonRects = new RectF[BTN_COUNT];
    private final Path gridPath = new Path();
    private final Path dashPath = new Path();
    private final ArrayList<String> hintLines = new ArrayList<String>();
    private final RectF drawRect = new RectF();

    /* 多边形点：两个并行的可增长数组，顺序 = 用户点击顺序 */
    private float[] xs = new float[16];
    private float[] zs = new float[16];
    private int count = 0;

    private Listener listener;
    private int pressedButton = NO_PRESS;
    private int appliedPreset = -1;
    private String errorMessage = null;   // 非 null 时状态行用红色显示

    private final float density;
    private float uiScale = 1f;

    private int lastW = 0;
    private int lastH = 0;

    private float centerX;
    private float centerY;
    private float pxPerUnit = 1f;
    private float titleBaseline;
    private float hintTop;
    private float hintLineHeight;
    private float statusBaseline;
    private float contentLeft;
    private float contentRight;
    private float btnRadius;

    public PolygonView(Context context) {
        super(context);
        float d = context.getResources().getDisplayMetrics().density;
        density = d > 0f ? d : 1f;
        for (int i = 0; i < buttonRects.length; i++) {
            buttonRects[i] = new RectF();
        }
        setBackgroundColor(BG);   // onDraw 也会铺满，这里保证第一帧之前也是不透明的
        title = Strings.get("panel.polygon_title");
        hint = Strings.get("panel.polygon_hint");
        row1Labels = new String[] {
                Strings.get("panel.polygon_square"),
                Strings.get("panel.polygon_triangle"),
                Strings.get("panel.polygon_hexagon"),
                Strings.get("panel.polygon_star"),
                Strings.get("panel.polygon_circle"),
        };
        row2Labels = new String[] {
                Strings.get("panel.undo_point"),
                Strings.get("panel.clear"),
                Strings.get("dialog.cancel"),
                Strings.get("panel.generate"),
        };
        initPaints();
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /** 清空已画的多边形并复位（每次打开面板时调用） */
    public void reset() {
        count = 0;
        appliedPreset = -1;
        pressedButton = NO_PRESS;
        errorMessage = null;
        invalidate();
    }

    /* ------------------------------------------------------------ 初始化 */

    private void initPaints() {
        bgPaint.setStyle(Paint.Style.FILL);
        bgPaint.setColor(BG);

        panelPaint.setStyle(Paint.Style.FILL);
        panelPaint.setColor(PANEL);

        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setColor(BORDER);
        borderPaint.setStrokeWidth(dp(1f));

        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setColor(BORDER);
        gridPaint.setStrokeWidth(dp(1f));
        gridPaint.setAlpha(0x70);   // 网格压暗一点，别抢折线

        axisPaint.setStyle(Paint.Style.STROKE);
        axisPaint.setColor(DIMMED);
        axisPaint.setStrokeWidth(dp(1f));

        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setColor(NEON);
        linePaint.setStrokeWidth(dp(2f));
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);

        dashPaint.setStyle(Paint.Style.STROKE);
        dashPaint.setColor(NEON);
        dashPaint.setStrokeWidth(dp(1.5f));
        dashPaint.setAlpha(0x90);
        dashPaint.setStrokeCap(Paint.Cap.ROUND);

        dotPaint.setStyle(Paint.Style.FILL);
        dotPaint.setColor(NEON);

        titlePaint.setColor(FG);
        titlePaint.setTypeface(mono);
        titlePaint.setTextSize(dp(15f));

        hintPaint.setColor(DIMMED);
        hintPaint.setTypeface(mono);
        hintPaint.setTextSize(dp(10.5f));

        statusPaint.setColor(DIMMED);
        statusPaint.setTypeface(mono);
        statusPaint.setTextSize(dp(11f));
        statusPaint.setTextAlign(Paint.Align.CENTER);

        btnTextPaint.setColor(FG);
        btnTextPaint.setTypeface(mono);
        btnTextPaint.setTextSize(dp(12f));
        btnTextPaint.setTextAlign(Paint.Align.CENTER);

        btnFillPaint.setStyle(Paint.Style.FILL);

        btnStrokePaint.setStyle(Paint.Style.STROKE);
        btnStrokePaint.setStrokeWidth(dp(1f));
    }

    private float dp(float value) {
        return value * density * uiScale;
    }

    /* ------------------------------------------------------------ 布局 */

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        rebuildLayout(w, h);
    }

    /**
     * 按当前宽高重新算所有坐标。竖屏手机到平板都走这一套：
     * 宽 720dp 以上把 dp 放大一档，和 MainActivity 的档位保持一致。
     */
    private void rebuildLayout(int w, int h) {
        lastW = w;
        lastH = h;
        if (w <= 0 || h <= 0) {
            return;
        }

        float widthDp = w / density;
        uiScale = widthDp >= 900f ? 1.6f : (widthDp >= 600f ? 1.35f : 1f);

        // 字号和线宽按新档位重设（uiScale 变了 dp 的值也变了）
        titlePaint.setTextSize(dp(15f));
        hintPaint.setTextSize(dp(10.5f));
        statusPaint.setTextSize(dp(11f));
        btnTextPaint.setTextSize(dp(12f));
        borderPaint.setStrokeWidth(dp(1f));
        gridPaint.setStrokeWidth(dp(1f));
        axisPaint.setStrokeWidth(dp(1f));
        linePaint.setStrokeWidth(dp(2f));
        btnStrokePaint.setStrokeWidth(dp(1f));
        dashPaint.setStrokeWidth(dp(1.5f));
        // 虚线间距也要跟着 dp 走，大屏上才不会被拉成实线
        dashPaint.setPathEffect(new DashPathEffect(new float[] { dp(7f), dp(5f) }, 0f));

        float pad = dp(14f);
        btnRadius = dp(7f);

        // 顶部：标题 + 提示。提示按可用宽度逐字折行，窄手机不会把字裁掉
        titleBaseline = pad - titlePaint.getFontMetrics().ascent;
        hintTop = titleBaseline + titlePaint.getFontMetrics().descent + dp(4f);
        wrapText(hint, hintPaint, Math.max(dp(80f), w - 2f * pad), hintLines);
        hintLineHeight = lineHeight(hintPaint) + dp(1f);

        // 绘制区：屏幕中心为原点、边长 min(宽, 高) 的正方形
        float side = Math.min((float) w, (float) h);
        float half = side * 0.5f;
        centerX = w * 0.5f;
        centerY = h * 0.5f;
        pxPerUnit = side / UNIT_DIVISOR;
        drawRect.set(centerX - half, centerY - half, centerX + half, centerY + half);

        // 底部：两行按钮 + 一行状态，从下往上排
        float rowH = dp(34f);
        float rowGap = dp(8f);
        float statusH = dp(16f);
        float row2Bottom = h - pad;
        float row2Top = row2Bottom - rowH;
        float row1Top = row2Top - rowGap - rowH;
        float statusTop = row1Top - dp(4f) - statusH;
        statusBaseline = statusTop - statusPaint.getFontMetrics().ascent
                + (statusH - lineHeight(statusPaint)) * 0.5f;

        // 按钮行：平板上限制总宽并居中，避免按钮被拉得又长又扁
        contentLeft = pad;
        contentRight = w - pad;
        float availW = contentRight - contentLeft;
        float rowW = Math.min(availW, dp(620f));
        float rowLeft = contentLeft + (availW - rowW) * 0.5f;
        float gap1 = dp(6f);
        float w1 = (rowW - gap1 * 4f) / 5f;
        for (int i = 0; i < 5; i++) {
            float x = rowLeft + i * (w1 + gap1);
            buttonRects[i].set(x, row1Top, x + w1, row1Top + rowH);
        }
        float gap2 = dp(8f);
        float w2 = (rowW - gap2 * 3f) / 4f;
        for (int i = 0; i < 4; i++) {
            float x = rowLeft + i * (w2 + gap2);
            buttonRects[BTN_UNDO + i].set(x, row2Top, x + w2, row2Top + rowH);
        }

        // 按钮文字按最挤的那个按钮收字号："撤销一点"必须放得下
        float size = dp(12f);
        btnTextPaint.setTextSize(size);
        while (size > dp(8f)
                && (btnTextPaint.measureText(row2Labels[0]) > w2 - dp(10f)
                || btnTextPaint.measureText(row1Labels[2]) > w1 - dp(8f))) {
            size *= 0.92f;
            btnTextPaint.setTextSize(size);
        }

        rebuildGrid();
    }

    private static float lineHeight(Paint paint) {
        Paint.FontMetrics fm = paint.getFontMetrics();
        return fm.descent - fm.ascent;
    }

    /** 按字折行：中文没有空格可断，逐字量宽度，放不下就换行 */
    private void wrapText(String text, Paint paint, float maxWidth, ArrayList<String> out) {
        out.clear();
        if (text == null || text.length() == 0 || maxWidth <= 0f) {
            return;
        }
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            line.append(c);
            if (line.length() > 1 && paint.measureText(line.toString()) > maxWidth) {
                line.setLength(line.length() - 1);
                out.add(line.toString());
                line.setLength(0);
                line.append(c);
            }
        }
        if (line.length() > 0) {
            out.add(line.toString());
        }
    }

    /** 网格按世界坐标画：每 1 世界单位一条，横竖各 9 条（-4..+4） */
    private void rebuildGrid() {
        gridPath.reset();
        for (int i = -4; i <= 4; i++) {
            float sx = screenXOf(i);
            gridPath.moveTo(sx, drawRect.top);
            gridPath.lineTo(sx, drawRect.bottom);
            float sy = screenYOf(i);
            gridPath.moveTo(drawRect.left, sy);
            gridPath.lineTo(drawRect.right, sy);
        }
    }

    /* ------------------------------------------------------------ 坐标换算 */

    /** 世界 X → 像素 x（X 向右） */
    private float screenXOf(float worldX) {
        return centerX + worldX * pxPerUnit;
    }

    /** 世界 Z → 像素 y（Z 向下） */
    private float screenYOf(float worldZ) {
        return centerY + worldZ * pxPerUnit;
    }

    /** 像素 x → 世界 X */
    private float worldXOf(float px) {
        return (px - centerX) / pxPerUnit;
    }

    /** 像素 y → 世界 Z */
    private float worldZOf(float py) {
        return (py - centerY) / pxPerUnit;
    }

    /* ------------------------------------------------------------ 绘制 */

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        if (w != lastW || h != lastH) {
            rebuildLayout(w, h);
        }

        canvas.drawRect(0f, 0f, w, h, bgPaint);

        // 绘制区：面板底色，网格/十字/多边形都裁在里面
        canvas.drawRect(drawRect, panelPaint);
        canvas.save();
        canvas.clipRect(drawRect);
        canvas.drawPath(gridPath, gridPaint);
        canvas.drawLine(drawRect.left, centerY, drawRect.right, centerY, axisPaint);
        canvas.drawLine(centerX, drawRect.top, centerX, drawRect.bottom, axisPaint);
        drawPolygon(canvas);
        canvas.restore();
        canvas.drawRect(drawRect, borderPaint);

        drawHeaderAndStatus(canvas, w);
        drawButtons(canvas);
    }

    private void drawPolygon(Canvas canvas) {
        if (count <= 0) {
            return;
        }

        // 折线：相邻点连线，荧光绿 2dp
        for (int i = 1; i < count; i++) {
            canvas.drawLine(
                    screenXOf(xs[i - 1]), screenYOf(zs[i - 1]),
                    screenXOf(xs[i]), screenYOf(zs[i]),
                    linePaint);
        }

        // 首尾虚线：3 个点以上才围成多边形，提示这一条是闭合边
        if (count >= 3) {
            dashPath.reset();
            dashPath.moveTo(screenXOf(xs[count - 1]), screenYOf(zs[count - 1]));
            dashPath.lineTo(screenXOf(xs[0]), screenYOf(zs[0]));
            canvas.drawPath(dashPath, dashPaint);
        }

        // 每个点一个小圆点；先用面板色掏一圈，点压在折线上也看得清
        float dot = dp(4f);
        for (int i = 0; i < count; i++) {
            float px = screenXOf(xs[i]);
            float py = screenYOf(zs[i]);
            canvas.drawCircle(px, py, dot + dp(1.5f), panelPaint);
            canvas.drawCircle(px, py, dot, dotPaint);
        }
    }

    private void drawHeaderAndStatus(Canvas canvas, int w) {
        canvas.drawText(title, contentLeft, titleBaseline, titlePaint);
        float y = hintTop - hintPaint.getFontMetrics().ascent;
        for (int i = 0; i < hintLines.size(); i++) {
            canvas.drawText(hintLines.get(i), contentLeft, y, hintPaint);
            y += hintLineHeight;
        }

        // 状态行：平时报点数和面积，出错时用红字提示，不改按钮状态也不弹 Toast
        String text;
        int color;
        if (errorMessage != null) {
            text = errorMessage;
            color = DANGER;
        } else if (count >= 3) {
            text = Strings.format("panel.polygon_status_area",
                    Integer.valueOf(count), formatArea(polygonArea()));
            color = NEON;
        } else {
            text = Strings.format("panel.status_need",
                    Integer.valueOf(count), Integer.valueOf(3 - count));
            color = DIMMED;
        }
        statusPaint.setColor(color);
        canvas.drawText(text, w * 0.5f, statusBaseline, statusPaint);
    }

    private void drawButtons(Canvas canvas) {
        for (int i = 0; i < BTN_COUNT; i++) {
            String label = i <= BTN_CIRCLE ? row1Labels[i] : row2Labels[i - BTN_UNDO];

            boolean primary = i == BTN_GENERATE;
            boolean active = i <= BTN_CIRCLE && appliedPreset == i;
            boolean down = pressedButton == i;

            int fill;
            int stroke;
            int textColor;
            if (primary || active) {
                // 主按钮和当前选中的预设：荧光绿填充 + 深色字
                fill = NEON;
                stroke = NEON;
                textColor = BG;
            } else if (down) {
                // 按下反馈用深色填充，不抢"选中"的荧光绿
                fill = BORDER;
                stroke = DIMMED;
                textColor = FG;
            } else {
                fill = PANEL;
                stroke = BORDER;
                textColor = FG;
            }

            btnFillPaint.setColor(fill);
            canvas.drawRoundRect(buttonRects[i], btnRadius, btnRadius, btnFillPaint);
            btnStrokePaint.setColor(stroke);
            canvas.drawRoundRect(buttonRects[i], btnRadius, btnRadius, btnStrokePaint);

            btnTextPaint.setColor(textColor);
            Paint.FontMetrics fm = btnTextPaint.getFontMetrics();
            float baseline = buttonRects[i].centerY() - (fm.ascent + fm.descent) * 0.5f;
            canvas.drawText(label, buttonRects[i].centerX(), baseline, btnTextPaint);
        }
    }

    /* ------------------------------------------------------------ 触摸 */

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        float x = event.getX();
        float y = event.getY();

        if (action == MotionEvent.ACTION_DOWN) {
            if (lastW <= 0 || lastH <= 0) {
                rebuildLayout(getWidth(), getHeight());
            }
            int hit = findButton(x, y);
            if (hit != NO_PRESS) {
                pressedButton = hit;
                invalidate();
                return true;
            }
            // 按钮以外都是画布：点一下加一个点，超出范围自动夹住
            addPoint(x, y);
            return true;
        }

        if (action == MotionEvent.ACTION_MOVE) {
            if (pressedButton != NO_PRESS && findButton(x, y) != pressedButton) {
                pressedButton = NO_PRESS;   // 手指滑出按钮 = 放弃这次点击
                invalidate();
            }
            return true;
        }

        if (action == MotionEvent.ACTION_UP) {
            int hit = findButton(x, y);
            int pressed = pressedButton;
            pressedButton = NO_PRESS;
            if (pressed != NO_PRESS && hit == pressed) {
                performButton(hit);
            }
            invalidate();
            return true;
        }

        if (action == MotionEvent.ACTION_CANCEL) {
            pressedButton = NO_PRESS;
            invalidate();
        }
        return true;   // 全部吞掉，别让触摸漏到后面的 3D 视图
    }

    private int findButton(float x, float y) {
        for (int i = 0; i < BTN_COUNT; i++) {
            if (buttonRects[i].contains(x, y)) {
                return i;
            }
        }
        return NO_PRESS;
    }

    /* ------------------------------------------------------------ 点的增删 */

    private void addPoint(float screenX, float screenY) {
        if (count >= MAX_POINTS) {
            errorMessage = Strings.format("panel.max_points", Integer.valueOf(MAX_POINTS));
            invalidate();
            return;
        }

        float worldX = worldXOf(screenX);
        float worldZ = worldZOf(screenY);
        if (worldX < -WORLD_HALF) worldX = -WORLD_HALF;
        if (worldX > WORLD_HALF) worldX = WORLD_HALF;
        if (worldZ < -WORLD_HALF) worldZ = -WORLD_HALF;
        if (worldZ > WORLD_HALF) worldZ = WORLD_HALF;

        ensureCapacity(count + 1);
        xs[count] = worldX;
        zs[count] = worldZ;
        count++;
        appliedPreset = -1;   // 手动改过多边形，预设高亮取消
        errorMessage = null;
        invalidate();
    }

    private void removeLastPoint() {
        if (count == 0) {
            errorMessage = Strings.get("panel.no_undo");
            invalidate();
            return;
        }
        count--;
        appliedPreset = -1;
        errorMessage = null;
        invalidate();
    }

    private void clearPoints() {
        count = 0;
        appliedPreset = -1;
        errorMessage = null;
        invalidate();
    }

    private void ensureCapacity(int min) {
        if (min <= xs.length) {
            return;
        }
        int size = xs.length * 2;
        if (size < min) {
            size = min;
        }
        float[] nx = new float[size];
        float[] nz = new float[size];
        System.arraycopy(xs, 0, nx, 0, count);
        System.arraycopy(zs, 0, nz, 0, count);
        xs = nx;
        zs = nz;
    }

    /** 鞋带公式算面积：自交时这个数只是"大致面积"，只做提示用 */
    private float polygonArea() {
        if (count < 3) {
            return 0f;
        }
        float sum = 0f;
        for (int i = 0; i < count; i++) {
            int j = (i + 1) % count;
            sum += xs[i] * zs[j] - xs[j] * zs[i];
        }
        return Math.abs(sum) * 0.5f;
    }

    /** 面积显示成两位小数（不依赖 Locale，避免有的系统把点显示成逗号） */
    private static String formatArea(float area) {
        int hundredths = Math.round(area * 100f);
        int whole = hundredths / 100;
        int frac = hundredths % 100;
        if (frac < 10) {
            return whole + ".0" + frac;
        }
        return whole + "." + frac;
    }

    /* ------------------------------------------------------------ 按钮动作 */

    private void performButton(int id) {
        if (id == BTN_SQUARE || id == BTN_TRIANGLE || id == BTN_HEXAGON
                || id == BTN_STAR || id == BTN_CIRCLE) {
            applyPreset(id);
        } else if (id == BTN_UNDO) {
            removeLastPoint();
        } else if (id == BTN_CLEAR) {
            clearPoints();
        } else if (id == BTN_CANCEL) {
            errorMessage = null;
            invalidate();
            if (listener != null) {
                listener.onCancel();
            }
        } else if (id == BTN_GENERATE) {
            generate();
        }
        invalidate();
    }

    private void applyPreset(int presetIndex) {
        float[] data = PRESETS[presetIndex];
        int points = data.length / 2;
        ensureCapacity(points);
        for (int i = 0; i < points; i++) {
            xs[i] = data[i * 2];
            zs[i] = data[i * 2 + 1];
        }
        count = points;
        appliedPreset = presetIndex;   // 高亮到用户手动改点为止
        errorMessage = null;
        invalidate();
    }

    private void generate() {
        if (count < 3) {
            // 少于 3 个点围不出多边形，给一行红字提示，不崩也不回调
            errorMessage = Strings.get("panel.polygon_too_few");
            invalidate();
            return;
        }

        float[] outX = new float[count];
        float[] outZ = new float[count];
        System.arraycopy(xs, 0, outX, 0, count);
        System.arraycopy(zs, 0, outZ, 0, count);

        // 先把面板清干净再回调：面板通常会被上层直接隐藏，留着旧点没意义
        count = 0;
        appliedPreset = -1;
        errorMessage = null;
        invalidate();

        if (listener != null) {
            listener.onGenerate(outX, outZ);
        }
    }

    /* ------------------------------------------------------------ 预设形状 */

    /** 正 n 边形顶点（XZ 平面），startDeg 是第一个点的角度；每两个 float 一个点 */
    private static float[] regularPolygon(int sides, float radius, float startDeg) {
        float[] out = new float[sides * 2];
        for (int i = 0; i < sides; i++) {
            double angle = Math.toRadians(startDeg + 360.0 * i / sides);
            out[i * 2] = (float) (Math.cos(angle) * radius);
            out[i * 2 + 1] = (float) (Math.sin(angle) * radius);
        }
        return out;
    }

    /** 星形：外圈/内圈交替，顶点数 = points * 2，第一个尖朝上（-Z 方向） */
    private static float[] starPolygon(int points, float outer, float inner) {
        int total = points * 2;
        float[] out = new float[total * 2];
        for (int i = 0; i < total; i++) {
            double angle = Math.toRadians(-90.0 + 360.0 * i / total);
            float radius = (i % 2 == 0) ? outer : inner;
            out[i * 2] = (float) (Math.cos(angle) * radius);
            out[i * 2 + 1] = (float) (Math.sin(angle) * radius);
        }
        return out;
    }
}
