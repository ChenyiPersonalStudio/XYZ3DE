package cn.cyps.xyz3d.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;

/**
 * 旋转体（lathe）的轮廓绘制面板：全屏不透明地盖在 3D 视图上，画布 + 两行按钮全部 onDraw 自绘。
 *
 * 为什么不用子 View / XML：
 * 1. 面板要盖在 GLSurfaceView 上，自绘一层不透明 View 不会引出 SurfaceView 的层级/透明合成问题；
 * 2. 轮廓槽、网格、按钮描边要求同一种线宽与圆角，统一在 Canvas 上画最省事，也方便按宽高自适应；
 * 3. 触摸全吞，点空白处不会漏到后面的 3D 视图里。
 *
 * 坐标约定（与 MESH-EDIT-CONTRACT 第四节一致）：
 * 世界半径 r ∈ [0, 1.2] 映射到轴右侧的横向像素；世界高度 h ∈ [-0.6, 1.4] 映射到纵向像素（向上为正）。
 * 旋转轴固定在宽度 42% 处，左侧留出镜像预览的空间；点画在轴左侧也接受，按 |dx| 折算成半径。
 * 点击顺序就是轮廓顺序，不排序 —— 杯子/碗那种空心截面要靠"画过去再绕回来"。
 */
public final class ProfileView extends View {

    public interface Listener {
        void onCancel();

        /** radii[i] >= 0，heights[i]，按用户点击顺序；至少 3 个点才会回调 */
        void onGenerate(float[] radii, float[] heights);
    }

    /* 配色沿用 MainActivity/EditorActivity，禁止渐变和发光 */
    private static final int BG = Color.parseColor("#08080A");
    private static final int PANEL = Color.parseColor("#0B0B0E");
    private static final int FG = Color.parseColor("#F3F0E8");
    private static final int DIMMED = Color.parseColor("#8B8B93");
    private static final int NEON = Color.parseColor("#D8FF3E");
    private static final int BORDER = Color.parseColor("#2A2A31");
    private static final int DANGER = Color.parseColor("#F85149");

    /* 世界坐标范围：映射比例全按这两个区间算，改这里就能改画面比例 */
    private static final float RADIUS_MAX = 1.2f;
    private static final float HEIGHT_MIN = -0.6f;
    private static final float HEIGHT_MAX = 1.4f;
    private static final float HEIGHT_SPAN = HEIGHT_MAX - HEIGHT_MIN;

    /* 点太多会导致生成网格过重，限一个上限，超了给提示而不是崩 */
    private static final int MAX_POINTS = 64;

    /* 按钮编号就是命中数组下标；前三个是预设，后四个是操作 */
    private static final int BTN_VASE = 0;
    private static final int BTN_CUP = 1;
    private static final int BTN_BOWL = 2;
    private static final int BTN_UNDO = 3;
    private static final int BTN_CLEAR = 4;
    private static final int BTN_CANCEL = 5;
    private static final int BTN_GENERATE = 6;
    private static final int BTN_COUNT = 7;
    private static final int NO_PRESS = -1;

    /* 界面文案：构造时按当前语言取一次；切语言会 recreate()，面板跟着重建 */
    private final String title;
    private final String hint;
    private final String[] row1Labels;
    private final String[] row2Labels;

    /* 预设轮廓：每两个 float 一个点 {半径, 高度}，顺序就是生成时的顺序 */
    private static final float[][] PRESETS = {
            // 花瓶：底和口都收在轴上
            { 0f, 0f, 0.34f, 0f, 0.44f, 0.34f, 0.28f, 0.72f, 0.24f, 0.92f, 0.30f, 1.04f, 0f, 1.04f },
            // 杯子：外壁上去，杯口后沿内壁绕回来
            { 0f, 0f, 0.38f, 0f, 0.42f, 0.06f, 0.42f, 0.52f, 0.38f, 0.55f, 0.36f, 0.52f, 0.36f, 0.08f, 0f, 0.10f },
            // 碗：外壁外扩到 0.56，再沿内壁收回
            { 0f, 0f, 0.30f, 0f, 0.40f, 0.14f, 0.52f, 0.34f, 0.56f, 0.42f, 0.51f, 0.42f, 0.47f, 0.34f, 0.34f, 0.13f, 0f, 0.07f }
    };

    private final Typeface mono = Typeface.create("monospace", Typeface.NORMAL);

    private final Paint bgPaint = new Paint();
    private final Paint panelPaint = new Paint();
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint axisPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mirrorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint statusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint btnTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint btnFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint btnStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF[] buttonRects = new RectF[BTN_COUNT];
    private final Path gridPath = new Path();
    private final ArrayList<String> hintLines = new ArrayList<String>();

    /* 轮廓点：两个并行的可增长数组，顺序 = 用户点击顺序 */
    private float[] radii = new float[16];
    private float[] heights = new float[16];
    private int count = 0;

    private Listener listener;
    private int pressedButton = NO_PRESS;
    private int appliedPreset = -1;
    private String errorMessage = null;   // 非 null 时状态行用红色显示

    private final float density;
    private float uiScale = 1f;

    private int lastW = 0;
    private int lastH = 0;

    private final RectF contentRect = new RectF();
    private float titleBaseline;
    private float hintTop;
    private float hintLineHeight;
    private float statusBaseline;
    private float contentLeft;
    private float contentRight;
    private float contentTop;
    private float axisX;
    private float rScale = 1f;
    private float hScale = 1f;
    private float mappingTop;
    private float mappingBottom;
    private float btnRadius;

    public ProfileView(Context context) {
        super(context);
        float d = context.getResources().getDisplayMetrics().density;
        density = d > 0f ? d : 1f;
        for (int i = 0; i < buttonRects.length; i++) {
            buttonRects[i] = new RectF();
        }
        setBackgroundColor(BG);   // onDraw 也会铺满，这里保证第一帧之前也是不透明的
        title = Strings.get("panel.lathe_title");
        hint = Strings.get("panel.lathe_hint");
        row1Labels = new String[] {
                Strings.get("panel.lathe_vase"),
                Strings.get("panel.lathe_cup"),
                Strings.get("panel.lathe_bowl"),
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

    /** 清空已画轮廓并复位（每次打开面板时调用） */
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
        gridPaint.setAlpha(0x70);   // 网格压暗一点，别抢轮廓线

        axisPaint.setStyle(Paint.Style.STROKE);
        axisPaint.setColor(DIMMED);
        axisPaint.setStrokeWidth(dp(1f));

        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setColor(NEON);
        linePaint.setStrokeWidth(dp(2f));
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);

        mirrorPaint.setStyle(Paint.Style.STROKE);
        mirrorPaint.setColor(BORDER);
        mirrorPaint.setStrokeWidth(dp(1f));
        mirrorPaint.setStrokeCap(Paint.Cap.ROUND);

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
     * 720dp 以上把 dp 放大一档，屏幕太矮时压按钮高度，保证轮廓区至少还有一块可画的面积。
     */
    private void rebuildLayout(int w, int h) {
        lastW = w;
        lastH = h;
        if (w <= 0 || h <= 0) {
            return;
        }

        // 平板/大屏放大控件：和 MainActivity 的档位保持一致
        float widthDp = w / density;
        uiScale = widthDp >= 900f ? 1.6f : (widthDp >= 600f ? 1.35f : 1f);

        titlePaint.setTextSize(dp(15f));
        hintPaint.setTextSize(dp(10.5f));
        statusPaint.setTextSize(dp(11f));
        btnTextPaint.setTextSize(dp(12f));

        float pad = dp(14f);
        btnRadius = dp(7f);
        borderPaint.setStrokeWidth(dp(1f));
        gridPaint.setStrokeWidth(dp(1f));
        axisPaint.setStrokeWidth(dp(1f));
        linePaint.setStrokeWidth(dp(2f));
        mirrorPaint.setStrokeWidth(dp(1f));
        btnStrokePaint.setStrokeWidth(dp(1f));

        // 顶部：标题 + 提示。提示按可用宽度折行，窄手机不会把字裁掉
        titleBaseline = pad - titlePaint.getFontMetrics().ascent;
        hintTop = titleBaseline + titlePaint.getFontMetrics().descent + dp(4f);
        wrapText(hint, hintPaint, Math.max(dp(80f), w - 2f * pad), hintLines);
        hintLineHeight = lineHeight(hintPaint) + dp(1f);
        float hintBottom = hintTop + hintLines.size() * hintLineHeight;
        contentTop = hintBottom + dp(8f);

        // 底部：两行按钮 + 一行状态提示，从下往上排
        float rowH = dp(34f);
        float rowGap = dp(8f);
        float statusH = dp(16f);
        float contentBottom = contentTop;
        float row1Top = 0f;
        float row2Top = 0f;
        while (true) {
            float row2Bottom = h - pad;
            row2Top = row2Bottom - rowH;
            row1Top = row2Top - rowGap - rowH;
            float statusTop = row1Top - dp(4f) - statusH;
            statusBaseline = statusTop - statusPaint.getFontMetrics().ascent
                    + (statusH - lineHeight(statusPaint)) * 0.5f;
            contentBottom = statusTop - dp(4f);
            if (contentBottom - contentTop >= dp(110f) || rowH <= dp(24f)) {
                break;
            }
            rowH -= dp(2f);   // 屏幕太矮：先压按钮，再压轮廓区，别让按钮掉出屏幕
        }
        if (contentBottom > h - dp(8f)) {
            contentBottom = h - dp(8f);
        }
        if (contentBottom < contentTop + dp(40f)) {
            contentBottom = contentTop + dp(40f);
        }

        contentLeft = pad;
        contentRight = w - pad;
        contentRect.set(contentLeft, contentTop, contentRight, contentBottom);

        // 旋转轴在 42% 处；左右两侧用同一个比例，镜像预览才不会越界
        axisX = contentLeft + (contentRight - contentLeft) * 0.42f;
        float mapLeft = contentLeft + dp(6f);
        mappingTop = contentTop + dp(10f);
        mappingBottom = Math.max(mappingTop + dp(20f), contentBottom - dp(10f));
        rScale = (axisX - mapLeft) / RADIUS_MAX;
        if (rScale <= 0f) {
            rScale = 1f;
        }
        hScale = (mappingBottom - mappingTop) / HEIGHT_SPAN;
        if (hScale <= 0f) {
            hScale = 1f;
        }

        buildGrid();

        // 按钮行：平板上限制总宽并居中，避免按钮被拉得又长又扁
        float availW = contentRight - contentLeft;
        float rowW = Math.min(availW, dp(560f));
        float rowLeft = contentLeft + (availW - rowW) * 0.5f;
        float gap = dp(8f);
        float w1 = (rowW - gap * 2f) / 3f;
        for (int i = 0; i < 3; i++) {
            float x = rowLeft + i * (w1 + gap);
            buttonRects[i].set(x, row1Top, x + w1, row1Top + rowH);
        }
        float w2 = (rowW - gap * 3f) / 4f;
        for (int i = 0; i < 4; i++) {
            float x = rowLeft + i * (w2 + gap);
            buttonRects[BTN_UNDO + i].set(x, row2Top, x + w2, row2Top + rowH);
        }

        // 按钮文字按最窄按钮的可用宽度收字号，"撤销一点"必须放得下
        float inner = w2 - dp(10f);
        float size = dp(12f);
        btnTextPaint.setTextSize(size);
        while (size > dp(8f) && btnTextPaint.measureText(row2Labels[0]) > inner) {
            size *= 0.92f;
            btnTextPaint.setTextSize(size);
        }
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

    /** 网格按世界坐标画：横向每 0.2 高度一条，竖向每 0.2 半径一条，方便估尺寸 */
    private void buildGrid() {
        gridPath.reset();
        for (float hh = HEIGHT_MIN; hh <= HEIGHT_MAX + 0.001f; hh += 0.2f) {
            float y = yFor(hh);
            gridPath.moveTo(contentLeft, y);
            gridPath.lineTo(contentRight, y);
        }
        for (int k = 1; k <= 9; k++) {
            float rr = k * 0.2f;
            float xr = axisX + rr * rScale;
            if (xr < contentRight) {
                gridPath.moveTo(xr, contentTop);
                gridPath.lineTo(xr, contentRect.bottom);
            }
            float xl = axisX - rr * rScale;
            if (xl > contentLeft) {
                gridPath.moveTo(xl, contentTop);
                gridPath.lineTo(xl, contentRect.bottom);
            }
        }
    }

    /* ------------------------------------------------------------ 坐标换算 */

    /** 世界高度 → 像素 y（向上为正，h = HEIGHT_MAX 在轮廓槽顶部） */
    private float yFor(float height) {
        return mappingBottom - (height - HEIGHT_MIN) * hScale;
    }

    /** 世界半径 → 像素 x（轴右侧是实际轮廓） */
    private float xForRadius(float radius) {
        return axisX + radius * rScale;
    }

    /** 世界半径 → 镜像像素 x（轴左侧是暗色镜像预览） */
    private float xForMirror(float radius) {
        return axisX - radius * rScale;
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

        // 轮廓槽：面板底色 + 一圈描边
        canvas.drawRect(contentRect, panelPaint);
        canvas.drawRect(contentRect, borderPaint);

        // 网格、旋转轴、轮廓都裁在槽内，线不会跑出边框
        canvas.save();
        canvas.clipRect(contentRect);
        canvas.drawPath(gridPath, gridPaint);
        canvas.drawLine(axisX, contentTop, axisX, contentRect.bottom, axisPaint);
        drawProfile(canvas);
        canvas.restore();

        drawHeaderAndStatus(canvas, w);
        drawButtons(canvas);
    }

    private void drawProfile(Canvas canvas) {
        if (count <= 0) {
            return;
        }

        // 先画暗色镜像：轮廓线绕轴左右对称，看起来就像已经转起来了
        for (int i = 1; i < count; i++) {
            canvas.drawLine(
                    xForMirror(radii[i - 1]), yFor(heights[i - 1]),
                    xForMirror(radii[i]), yFor(heights[i]),
                    mirrorPaint);
        }

        // 实际轮廓：荧光绿 2dp
        for (int i = 1; i < count; i++) {
            canvas.drawLine(
                    xForRadius(radii[i - 1]), yFor(heights[i - 1]),
                    xForRadius(radii[i]), yFor(heights[i]),
                    linePaint);
        }

        // 每个点一个小圆点；先用面板色掏一圈，点压在折线上也看得清
        float dot = dp(4f);
        for (int i = 0; i < count; i++) {
            float x = xForRadius(radii[i]);
            float y = yFor(heights[i]);
            canvas.drawCircle(x, y, dot + dp(1.5f), panelPaint);
            canvas.drawCircle(x, y, dot, dotPaint);
        }
    }

    private void drawHeaderAndStatus(Canvas canvas, int w) {
        canvas.drawText(title, contentLeft, titleBaseline, titlePaint);
        float y = hintTop - hintPaint.getFontMetrics().ascent;
        for (int i = 0; i < hintLines.size(); i++) {
            canvas.drawText(hintLines.get(i), contentLeft, y, hintPaint);
            y += hintLineHeight;
        }

        // 状态行：平时报点数，出错时用红字提示，不改按钮状态也不弹 Toast
        String text;
        int color;
        if (errorMessage != null) {
            text = errorMessage;
            color = DANGER;
        } else if (count >= 3) {
            text = Strings.format("panel.lathe_status_ready", Integer.valueOf(count));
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
            String label;
            if (i <= BTN_BOWL) {
                label = row1Labels[i];
            } else {
                label = row2Labels[i - BTN_UNDO];
            }

            boolean primary = i == BTN_GENERATE;
            boolean active = i <= BTN_BOWL && appliedPreset == i;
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
            if (contentRect.contains(x, y)) {
                addPoint(x, y);
                return true;
            }
            pressedButton = NO_PRESS;
            return true;   // 空白处也吞掉，别让点击漏到后面的 3D 视图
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
        return true;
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

    private void addPoint(float x, float y) {
        if (count >= MAX_POINTS) {
            errorMessage = Strings.format("panel.max_points", Integer.valueOf(MAX_POINTS));
            invalidate();
            return;
        }

        // 轴左侧也接受：半径取 |dx|，所以左右点都能画出同一条轮廓
        float radius = Math.abs(x - axisX) / rScale;
        if (radius < 0f) {
            radius = 0f;
        }
        if (radius > RADIUS_MAX) {
            radius = RADIUS_MAX;
        }
        float height = HEIGHT_MIN + (mappingBottom - y) / hScale;
        if (height < HEIGHT_MIN) {
            height = HEIGHT_MIN;
        }
        if (height > HEIGHT_MAX) {
            height = HEIGHT_MAX;
        }

        if (count == radii.length) {
            growPoints();
        }
        radii[count] = radius;
        heights[count] = height;
        count++;
        appliedPreset = -1;   // 手动改过轮廓，预设高亮取消
        errorMessage = null;
        invalidate();
    }

    private void growPoints() {
        int size = radii.length * 2;
        if (size < 8) {
            size = 8;
        }
        float[] nr = new float[size];
        float[] nh = new float[size];
        System.arraycopy(radii, 0, nr, 0, count);
        System.arraycopy(heights, 0, nh, 0, count);
        radii = nr;
        heights = nh;
    }

    private void removeLastPoint() {
        if (count == 0) {
            errorMessage = Strings.get("panel.no_undo");
            return;
        }
        count--;
        appliedPreset = -1;
        errorMessage = null;
    }

    private void clearPoints() {
        count = 0;
        appliedPreset = -1;
        errorMessage = null;
    }

    /* ------------------------------------------------------------ 按钮动作 */

    private void performButton(int id) {
        if (id == BTN_VASE || id == BTN_CUP || id == BTN_BOWL) {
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
        int size = points > 16 ? points : 16;
        radii = new float[size];
        heights = new float[size];
        count = points;
        for (int i = 0; i < points; i++) {
            radii[i] = data[i * 2];
            heights[i] = data[i * 2 + 1];
        }
        appliedPreset = presetIndex;   // 高亮到用户手动改点为止
        errorMessage = null;
        invalidate();
    }

    private void generate() {
        if (count < 3) {
            // 少于 3 个点转不出体积，给一行红字提示，不崩也不回调
            errorMessage = Strings.get("panel.lathe_too_few");
            invalidate();
            return;
        }

        float[] outR = new float[count];
        float[] outH = new float[count];
        System.arraycopy(radii, 0, outR, 0, count);
        System.arraycopy(heights, 0, outH, 0, count);

        // 先把面板清干净再回调：面板通常会被上层直接隐藏，留着旧点没意义
        count = 0;
        appliedPreset = -1;
        errorMessage = null;
        invalidate();

        if (listener != null) {
            listener.onGenerate(outR, outH);
        }
    }
}
