package cn.cyps.xyz3d.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;

/**
 * 动画时间轴控件：刻度 + 关键帧菱形 + 播放头；空白处点按/拖动 seek，点选/拖动关键帧改时间（v0.12）。
 *
 * 为什么不用子 View（同 ProfileView / PolygonView）：整块就一条轴加几个菱形，自绘最省事；
 * 触摸也在 onTouchEvent 里统一算，按下就 requestDisallowInterceptTouchEvent，外层滚动抢不走拖动。
 *
 * 布局：高度建议 72dp（契约 64–76dp），宽 MATCH_PARENT 或随父布局；左右各留 10dp 内边距，
 * 可见时间窗口 [viewStart, viewStart+viewSpan] 映射到 [left, right]。文字只用数字（秒数），不写界面文案，文案归 Strings 管。
 *
 * 关键帧：对角线 10dp 的菱形（旋转 45° 的正方形）。普通键 #F3F0E8；离当前播放头 |key.t - time| < 0.05
 * 的键用荧光绿填充并描一圈 1px 边；"已选中"键（多选集合，v0.13）用荧光绿描边 + 外圈菱形与普通键区分，
 * 与播放头高亮可以同时存在（两者叠加时再画外圈）。播放头是 1px 竖线 + 顶部小三角；播放中三角实心，暂停时只描边。
 *
 * 触摸状态机（见 onTouchEvent）：
 *   单指：
 *     DOWN 命中关键帧（水平 ±10dp，纵向整条轨道都算）→ 进「候选拖键」记下 dragTime，不 seek；
 *     MOVE 超过 6dp → 进「拖键」：x 换算成新时间，比 dragTime 变了 >0.001s 就 onKeyDragged(from,to,false) 并推进 dragTime；
 *     UP：真拖过（时间变过）→ onKeyDragged(dragTime, dragTime, true)；没拖 / 只竖着抖了一下 → 点键：
 *         多选模式回调 onKeyToggled(keyTime)（不移动播放头），否则 onKeySelected(keyTime)（播放头先跳过去）；
 *     DOWN 在空白 → 老逻辑：MOVE 实时 onSeek，UP 再 onScrubEnd。
 *   双指（v0.13）：
 *     POINTER_DOWN 先收尾单指手势（拖键发 done=true，seek 发 onScrubEnd），再进「双指」：
 *     捏合缩放（以双指中点为焦点，缩放后焦点时间保持在双指中点下方）+ 双指平移（横向拖动窗口，夹在合法范围）；
 *     缩放/平移不触发 seek / 拖键；POINTER_UP 后回到空闲，剩下那根手指不误触单击。
 *   setData 只更新数据、不清拖键状态：拖动期间外部每帧 setData 刷新 keyTimes，dragTime 以视图自己维护的为准。
 *   播放中（setData 的 playing=true）播放头跑出可见窗口时，自动把窗口滚到让播放头居中的位置；暂停/拖动时窗口保持不动。
 *
 * 缩放（v0.13）：1..8；zoom=1 时窗口 = [0,duration]，绘制/命中/拖动行为与 v0.12 完全一致。
 * 所有绘制/命中/拖动都用窗口换算（6 参 timeToX/xToTime）；旧 4 参重载原样保留给旧测试。
 *
 * 静态函数 clampTime / timeToX / xToTime / tickStep / nearestKeyIndex / clampZoom / viewSpan /
 * clampViewStart 是纯数学，不碰 android 对象，桌面 JVM 可以直接测（tools/TimelineMathTest.java）。
 *
 * 与 V0.11 契约的一处偏差：契约写 'int tickStep(float)'，但档位要求 duration <= 3 时返回 0.5 秒；
 * int 装不下 0.5，所以改成 'float tickStep(float)'，返回 0.5 / 1 / 2 / 5。
 */
public final class TimelineView extends View {

    public interface Listener {
        /** 拖动/点按过程中（实时） */
        void onSeek(float time);

        /** 松手 */
        void onScrubEnd(float time);

        /** 点中关键帧（非多选模式）：选中它，并把播放头跳到该键时间（keyTime = 该键当前时间） */
        void onKeySelected(float keyTime);

        /**
         * 拖动关键帧：from = 该键当前时间，to = 新时间；done = true 表示松手收尾。
         * 拖动途中每次时间变化回调一次 done=false；松手时回调 done=true（此时 from == to == 当前时间）。
         * 多选模式下拖键仍走这个回调（上层按 delta = to - from 批量平移选中键）。
         */
        void onKeyDragged(float fromTime, float toTime, boolean done);

        /** 多选模式：点按关键帧 = 切换它是否被选中（不移动播放头）（v0.13） */
        void onKeyToggled(float keyTime);
    }

    /* 配色跟编辑器一致（写死 int 常量，不依赖主题；静态初始化不调 android 方法，桌面 JVM 单测能直接加载） */
    private static final int BASE = 0xFF0B0B0E;     // 底
    private static final int LINE = 0xFF2A2A31;     // 基线/刻度
    private static final int DIM = 0xFF8B8B93;      // 秒数小字
    private static final int FG = 0xFFF3F0E8;       // 普通关键帧
    private static final int NEON = 0xFFD8FF3E;     // 播放头/当前关键帧/选中键

    private static final float SIDE_PAD_DP = 10f;   // 左右内边距（也是触摸换算范围 [left, right]）
    private static final float HEIGHT_DP = 72f;     // 建议高度，契约 64–76dp
    private static final float TEXT_SP = 10.5f;     // 秒数文字 10–11sp
    private static final float KEY_HALF_DP = 5f;    // 菱形半对角线 → 对角线 10dp
    private static final float KEY_NEAR = 0.05f;    // 离播放头这么近的关键帧算"当前"
    private static final float KEY_HIT_DP = 10f;    // 关键帧命中半径：水平 ±10dp（纵向整条轨道都算）
    private static final float DRAG_SLOP_DP = 6f;   // 手指移动超过 6dp 才从"候选拖键"进入拖键
    private static final float KEY_MOVE_EPS = 0.001f; // 拖键时时间变化超过 1ms 才回调，原地抖不刷回调
    private static final float SEL_EPS = 0.02f;     // "已选中"匹配容差，和 EditorView 选键容差一致
    private static final float WIN_EPS = 1e-3f;     // 窗口边界容差：恰好贴在窗口边上的键仍算在窗口内
    private static final float ZOOM_MIN = 1f;
    private static final float ZOOM_MAX = 8f;

    private static final int TOUCH_NONE = 0;
    private static final int TOUCH_SCRUB = 1;        // 空白处按下：拖播放头 seek
    private static final int TOUCH_KEY_PENDING = 2;  // 按在关键帧上：还没动过 6dp，算候选
    private static final int TOUCH_KEY_DRAG = 3;     // 已进入拖键
    private static final int TOUCH_PINCH = 4;        // 双指：捏合缩放 + 平移窗口（v0.13）

    private static final float[] EMPTY_KEYS = new float[0];

    private final float density;
    private final float textSizePx;
    private final Typeface mono = Typeface.create("monospace", Typeface.NORMAL);

    private final Paint bgPaint = new Paint();
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint keyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint neonFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint neonStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint playheadPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path keyPath = new Path();
    private final Path headPath = new Path();

    private Listener listener;

    /* 当前数据，全部由 setData 灌进来；setData 里不 new Paint，只更新字段 */
    private float duration = 0f;
    private float time = 0f;
    private float[] keyTimes = EMPTY_KEYS;
    private boolean playing = false;

    /* v0.13：多选 + 缩放窗口 */
    private boolean multiSelect = false;
    private float[] selectedTimes = EMPTY_KEYS;
    private float zoom = 1f;
    private float viewStart = 0f;

    /* 单指触摸状态机；setData 不碰这些字段，拖动期间外部刷新数据不会打断拖键 */
    private int touchMode = TOUCH_NONE;
    private int activePointer = -1;
    private float downX = 0f;
    private float downY = 0f;
    private float keyDownTime = 0f;   // DOWN 命中的键时间（点选回调用它，也是拖动起点）
    private float dragTime = 0f;      // 被拖键的当前时间，自己维护，不依赖外部 keyTimes 的排序
    private boolean keyDragMoved = false; // 本次拖键是否真的改动过时间（没改过就按点选收尾，键不会"点不中"）
    private float preScrubTime = 0f;  // 空白处按下前的播放头：双指手势作废这次 seek 时恢复用（v0.13）

    /* 双指手势状态（v0.13）：手势开始时的窗口快照，按"焦点时间停在双指中点下"求解新窗口 */
    private int pinchIdA = -1;
    private int pinchIdB = -1;
    private float pinchStartZoom = 1f;
    private float pinchStartDist = 1f;
    private float pinchFocusTime = 0f;

    public TimelineView(Context c) {
        super(c);
        float d = c.getResources().getDisplayMetrics().density;
        density = d > 0f ? d : 1f;
        // sp 用 TypedValue 换算（DisplayMetrics.scaledDensity 在 API 34 已废弃，直接读字段会有 deprecation 警告）
        float ts = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, TEXT_SP,
                c.getResources().getDisplayMetrics());
        textSizePx = ts > 0f ? ts : dp(TEXT_SP);
        setBackgroundColor(BASE);
        initPaints();
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /**
     * duration 秒；time 当前播放头；keyTimes 升序（可为空数组，可为 null）；playing 时播放头顶部三角画实心。
     * keyTimes 只存引用不拷贝：调用方每次重建数组或原地改都可以，下次 setData/invalidate 生效。
     * 只更新数据、不清拖键状态：拖动期间外部每帧 setData 刷新 keyTimes，dragTime 仍以视图自己维护的为准。
     * v0.13：播放中（playing=true）若播放头跑出可见窗口，自动滚动窗口让播放头居中（贴边由 clampViewStart 处理）；
     * 暂停/拖动时窗口保持不动。缩放/时长变化后窗口起点会重新夹取到合法范围。
     */
    public void setData(float duration, float time, float[] keyTimes, boolean playing) {
        this.duration = duration > 0f ? duration : 0f;
        this.time = clampTime(time, this.duration);
        this.keyTimes = keyTimes != null ? keyTimes : EMPTY_KEYS;
        this.playing = playing;
        this.zoom = clampZoom(this.zoom);
        this.viewStart = clampViewStart(this.viewStart, this.duration, this.zoom);
        if (playing && this.duration > 0f) {
            float span = viewSpan(this.duration, this.zoom);
            if (span > 0f && (this.time < this.viewStart - 1e-4f
                    || this.time > this.viewStart + span + 1e-4f)) {
                // 播放头跑出可见窗口：滚到居中位置（靠近两端时 clampViewStart 自动贴边）
                this.viewStart = clampViewStart(this.time - span * 0.5f, this.duration, this.zoom);
            }
        }
        invalidate();
    }

    /** 当前播放头时间（秒） */
    public float time() {
        return time;
    }

    /* ------------------------------------------------------------ 多选 / 缩放（v0.13） */

    /** 多选模式：点键走 onKeyToggled（不移动播放头）；拖键仍走 onKeyDragged */
    public void setMultiSelect(boolean on) {
        if (multiSelect == on) return;
        multiSelect = on;
        invalidate();
    }

    public boolean isMultiSelect() {
        return multiSelect;
    }

    /** 需要高亮的"已选中"键时间（可为 null/空）；与播放头高亮可同时存在。存副本，外部改数组不影响控件 */
    public void setSelectedTimes(float[] times) {
        if (times == null || times.length == 0) {
            selectedTimes = EMPTY_KEYS;
        } else {
            float[] copy = new float[times.length];
            System.arraycopy(times, 0, copy, 0, times.length);
            selectedTimes = copy;
        }
        invalidate();
    }

    /** 设置缩放（1..8，夹取）；尽量让当前播放头留在可见窗口内（原来可见就保持相对位置，不可见就居中） */
    public void setZoom(float zoom) {
        float nz = clampZoom(zoom);
        float oldSpan = viewSpan(duration, this.zoom);
        float oldStart = clampViewStart(viewStart, duration, this.zoom);
        float newSpan = viewSpan(duration, nz);
        float ns;
        if (oldSpan > 0f && newSpan > 0f && time >= oldStart && time <= oldStart + oldSpan) {
            // 播放头在旧窗口里：保持它在窗口内的相对位置，缩放后仍在窗口内
            float rel = (time - oldStart) / oldSpan;
            ns = time - rel * newSpan;
        } else {
            // 播放头不在旧窗口里（暂停时平移走了）：缩放时把它带回窗口中间
            ns = time - newSpan * 0.5f;
        }
        this.zoom = nz;
        this.viewStart = clampViewStart(ns, duration, nz);
        invalidate();
    }

    /** 当前缩放倍率（1..8） */
    public float zoom() {
        return zoom;
    }

    /** 按倍率缩放（夹到 1..8）；非法倍率（NaN/无穷/非正）直接忽略 */
    public void zoomBy(float factor) {
        if (!(factor > 0f) || Float.isInfinite(factor)) return;
        setZoom(zoom * factor);
    }

    /* ------------------------------------------------------------ 静态数学（纯函数，桌面 JVM 可单测） */

    /** 把时间夹到 [0, duration]；时长非法（<=0 或 NaN）时只有 0；时间 NaN 也按 0 处理，不往外传 NaN */
    public static float clampTime(float t, float duration) {
        if (!(duration > 0f)) {
            return 0f;
        }
        if (Float.isNaN(t) || t < 0f) {
            return 0f;
        }
        if (t > duration) {
            return duration;
        }
        return t;
    }

    /** 缩放夹到 [1,8]；NaN / 负无穷 → 1，+无穷 → 8 */
    public static float clampZoom(float zoom) {
        if (Float.isNaN(zoom) || zoom < ZOOM_MIN) {
            return ZOOM_MIN;
        }
        if (zoom > ZOOM_MAX) {
            return ZOOM_MAX;
        }
        return zoom;
    }

    /** 可见窗口跨度 = duration / clampZoom(zoom)；时长非法（<=0 / NaN）返回 0；结果永远有限且非负 */
    public static float viewSpan(float duration, float zoom) {
        if (!(duration > 0f)) {
            return 0f;
        }
        return duration / clampZoom(zoom);
    }

    /** 把窗口起点夹到 [0, max(0, duration - span)]；start NaN/负 → 0；时长非法 → 0 */
    public static float clampViewStart(float start, float duration, float zoom) {
        if (!(duration > 0f)) {
            return 0f;
        }
        float maxStart = duration - viewSpan(duration, zoom);
        if (maxStart < 0f) {
            maxStart = 0f;
        }
        if (Float.isNaN(start) || start < 0f) {
            return 0f;
        }
        if (start > maxStart) {
            return maxStart;
        }
        return start;
    }

    /**
     * 时间 → 横坐标（旧 4 参重载，行为与 v0.12 完全一致）：左端对应 0，右端对应 duration；
     * 时间越界先夹取，duration 非法时贴左端。等价于 viewStart=0、viewSpan=duration 的 6 参版本。
     */
    public static float timeToX(float t, float duration, float left, float right) {
        if (!(duration > 0f)) {
            return left;   // 不除零
        }
        float u = clampTime(t, duration) / duration;
        return left + (right - left) * u;
    }

    /**
     * 时间 → 横坐标（窗口版本，v0.13）：可见窗口 [viewStart, viewStart+viewSpan] 映射到 [left, right]。
     * 时间先夹到 [0,duration]，再落到窗口内（窗口外的时间贴窗口左/右端）；duration 非法 → left。
     * viewSpan 非法（<=0 / NaN）时退回整段 [0,duration]；viewStart 为 NaN/负数按 0、超过 duration 按 duration。
     */
    public static float timeToX(float t, float duration, float left, float right,
                                float viewStart, float viewSpan) {
        if (!(duration > 0f)) {
            return left;   // 不除零
        }
        float start;
        float span;
        if (!(viewSpan > 0f) || Float.isNaN(viewSpan)) {
            // 窗口非法：退回整段，行为与旧 4 参一致
            start = 0f;
            span = duration;
        } else {
            start = viewStart;
            if (Float.isNaN(start) || start < 0f) {
                start = 0f;
            } else if (start > duration) {
                start = duration;
            }
            span = viewSpan;
        }
        float u = (clampTime(t, duration) - start) / span;
        if (u < 0f) {
            u = 0f;
        }
        if (u > 1f) {
            u = 1f;
        }
        return left + (right - left) * u;
    }

    /** 横坐标 → 时间（旧 4 参重载，行为与 v0.12 完全一致）：越界 x 夹到 [0, duration]；时长非法或 [left, right] 退化时返回 0，绝不除零 */
    public static float xToTime(float x, float duration, float left, float right) {
        if (!(duration > 0f)) {
            return 0f;
        }
        if (Float.isNaN(x) || !(right > left)) {
            return 0f;
        }
        float u = (x - left) / (right - left);
        if (u < 0f) {
            u = 0f;
        }
        if (u > 1f) {
            u = 1f;
        }
        return u * duration;
    }

    /**
     * 横坐标 → 时间（窗口版本，v0.13）：[left, right] 映射到可见窗口 [viewStart, viewStart+viewSpan]。
     * x 越界夹到窗口两端；结果再夹到 [0,duration]（保证不越过动画时长）。
     * duration 非法 → 0；x NaN 或 [left, right] 退化 → 停在窗口起点（夹到 [0,duration]）；
     * viewSpan 非法（<=0 / NaN）时退回整段 [0,duration]。
     */
    public static float xToTime(float x, float duration, float left, float right,
                                float viewStart, float viewSpan) {
        if (!(duration > 0f)) {
            return 0f;
        }
        float start;
        float span;
        if (!(viewSpan > 0f) || Float.isNaN(viewSpan)) {
            start = 0f;
            span = duration;
        } else {
            start = viewStart;
            if (Float.isNaN(start) || start < 0f) {
                start = 0f;
            } else if (start > duration) {
                start = duration;
            }
            span = viewSpan;
        }
        if (Float.isNaN(x) || !(right > left)) {
            return start;
        }
        float u = (x - left) / (right - left);
        if (u < 0f) {
            u = 0f;
        }
        if (u > 1f) {
            u = 1f;
        }
        float t = start + u * span;
        if (t < 0f) {
            return 0f;
        }
        if (t > duration) {
            return duration;
        }
        return t;
    }

    /** 刻度间隔（秒）：duration<=3 → 0.5；<=8 → 1；<=20 → 2；否则 5。负数/NaN 按最短档 0.5，不崩 */
    public static float tickStep(float duration) {
        if (!(duration > 3f)) {
            return 0.5f;
        }
        if (duration <= 8f) {
            return 1f;
        }
        if (duration <= 20f) {
            return 2f;
        }
        return 5f;
    }

    /**
     * 找水平方向离 x 最近的关键帧：命中半径 tolPx（像素，含边界），返回下标；没命中返回 -1。
     * 空数组/null、x 或 tolPx 为 NaN、tolPx 为负 → -1；距离相同取下标小的（结果稳定）；NaN 时间的键跳过。
     * 距离 = |关键帧画出来的 x - 传入 x|，关键帧 x 用 timeToX 算（越界键会夹到左右端）。
     * 这是 v0.12 的整段（zoom=1）版本，行为保留；缩放窗口内的命中用内部 nearestKeyIndexInWindow。
     */
    public static int nearestKeyIndex(float x, float[] keyTimes, float duration,
                                      float left, float right, float tolPx) {
        if (keyTimes == null || keyTimes.length == 0) {
            return -1;
        }
        if (Float.isNaN(x) || Float.isNaN(tolPx) || tolPx < 0f) {
            return -1;
        }
        int best = -1;
        float bestDist = Float.MAX_VALUE;
        for (int i = 0; i < keyTimes.length; i++) {
            float kt = keyTimes[i];
            if (Float.isNaN(kt)) {
                continue;   // 坏时间当没有这个键
            }
            float kx = timeToX(kt, duration, left, right);
            float d = Math.abs(kx - x);
            if (d <= tolPx && d < bestDist) {   // 严格小于：等距时保留先遇到的（下标小）
                best = i;
                bestDist = d;
            }
        }
        return best;
    }

    /* ------------------------------------------------------------ 尺寸与初始化 */

    private float dp(float v) {
        return v * density;
    }

    private void initPaints() {
        bgPaint.setStyle(Paint.Style.FILL);
        bgPaint.setColor(BASE);

        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setColor(LINE);
        linePaint.setStrokeWidth(dp(1f));

        tickPaint.setStyle(Paint.Style.STROKE);
        tickPaint.setColor(LINE);
        tickPaint.setStrokeWidth(dp(1f));

        labelPaint.setColor(DIM);
        labelPaint.setTypeface(mono);
        labelPaint.setTextSize(textSizePx);
        labelPaint.setTextAlign(Paint.Align.CENTER);

        keyPaint.setStyle(Paint.Style.FILL);
        keyPaint.setColor(FG);

        neonFillPaint.setStyle(Paint.Style.FILL);
        neonFillPaint.setColor(NEON);

        neonStrokePaint.setStyle(Paint.Style.STROKE);
        neonStrokePaint.setColor(NEON);
        neonStrokePaint.setStrokeWidth(dp(1f));

        playheadPaint.setStyle(Paint.Style.STROKE);
        playheadPaint.setColor(NEON);
        playheadPaint.setStrokeWidth(dp(1f));
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        // 高度按 72dp 建议值（父布局给 AT_MOST 就是 72dp）；宽度听父布局，MATCH_PARENT 时自然撑满
        int desiredW = Math.round(dp(320f));
        int desiredH = Math.round(dp(HEIGHT_DP));
        setMeasuredDimension(resolveSize(desiredW, widthMeasureSpec),
                resolveSize(desiredH, heightMeasureSpec));
    }

    /** 右边界：至少比左边界大 1px，防止极窄时映射退化 */
    private float rightEdge(int w) {
        return Math.max(dp(SIDE_PAD_DP) + 1f, w - dp(SIDE_PAD_DP));
    }

    /** 当前可见窗口跨度（秒） */
    private float windowSpan() {
        return viewSpan(duration, zoom);
    }

    /** 当前可见窗口起点（秒，已夹取） */
    private float windowStart() {
        return clampViewStart(viewStart, duration, zoom);
    }

    /**
     * 键是否落在可见窗口内（含边界容差）；NaN 键不算。
     * 键时间先按 [0,duration] 夹取（与 timeToX 一致）：缩短时长后残留的超时长键仍贴在两端，保持 v0.12 行为；
     * 窗口内正常时间范围内、但不在当前缩放窗口里的键照样跳过。
     */
    private boolean inWindow(float kt, float start, float span) {
        if (Float.isNaN(kt)) {
            return false;
        }
        float ct = clampTime(kt, duration);
        return ct >= start - WIN_EPS && ct <= start + span + WIN_EPS;
    }

    /** 当前选中集合里是否有 t 附近的键（容差 SEL_EPS） */
    private boolean isSelectedTime(float t) {
        for (int i = 0; i < selectedTimes.length; i++) {
            float s = selectedTimes[i];
            if (Float.isNaN(s) || Float.isNaN(t)) continue;
            if (Math.abs(t - s) < SEL_EPS) return true;
        }
        return false;
    }

    /** 缩放窗口内的关键帧命中测试：窗口外的键不参与命中；规则同 nearestKeyIndex（含边界、等距取小下标） */
    private int nearestKeyIndexInWindow(float x, float left, float right, float start, float span, float tolPx) {
        float[] times = keyTimes;
        if (times == null || times.length == 0) {
            return -1;
        }
        if (Float.isNaN(x) || Float.isNaN(tolPx) || tolPx < 0f) {
            return -1;
        }
        int best = -1;
        float bestDist = Float.MAX_VALUE;
        for (int i = 0; i < times.length; i++) {
            float kt = times[i];
            if (Float.isNaN(kt)) {
                continue;
            }
            if (!inWindow(kt, start, span)) {
                continue;   // 窗口外的键不画也不可点
            }
            float kx = timeToX(kt, duration, left, right, start, span);
            float d = Math.abs(kx - x);
            if (d <= tolPx && d < bestDist) {
                best = i;
                bestDist = d;
            }
        }
        return best;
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

        // 底：不透明面板色，不画圆角卡片
        canvas.drawRect(0f, 0f, w, h, bgPaint);

        float left = dp(SIDE_PAD_DP);
        float right = rightEdge(w);
        float start = windowStart();
        float span = windowSpan();
        float baselineY = h * 0.56f;                       // 基线位置：上方留给秒数，下方留给播放头轨迹
        float tickHalf = Math.min(dp(6f), h * 0.12f);      // 刻度小竖线半高
        Paint.FontMetrics fm = labelPaint.getFontMetrics();
        float labelBaseline = baselineY - tickHalf - dp(4f) - fm.descent;

        // 水平基线
        canvas.drawLine(left, baselineY, right, baselineY, linePaint);

        // 刻度 + 秒数
        drawTicks(canvas, w, left, right, baselineY, tickHalf, labelBaseline, start, span);

        // 关键帧菱形：普通键 FG；播放头附近的键荧光绿填充 + 1px 描边（原样保留）；
        // 选中键荧光绿描边 + 外圈菱形（与播放头高亮可叠加）；窗口外的键跳过不画。
        float half = dp(KEY_HALF_DP);
        float outerHalf = half + dp(2f);
        for (int i = 0; i < keyTimes.length; i++) {
            float kt = keyTimes[i];
            if (!inWindow(kt, start, span)) {
                continue;
            }
            float x = timeToX(kt, duration, left, right, start, span);
            keyPath.reset();
            keyPath.moveTo(x, baselineY - half);
            keyPath.lineTo(x + half, baselineY);
            keyPath.lineTo(x, baselineY + half);
            keyPath.lineTo(x - half, baselineY);
            keyPath.close();
            boolean near = Math.abs(kt - time) < KEY_NEAR;   // NaN 比较为 false，不命中
            boolean selected = isSelectedTime(kt);
            if (near) {
                canvas.drawPath(keyPath, neonFillPaint);
                canvas.drawPath(keyPath, neonStrokePaint);
            } else if (selected) {
                canvas.drawPath(keyPath, keyPaint);
                canvas.drawPath(keyPath, neonStrokePaint);
            } else {
                canvas.drawPath(keyPath, keyPaint);
            }
            if (selected) {
                // 选中键外圈：即使同时是"当前键"（荧光绿实心）也能一眼区分
                keyPath.reset();
                keyPath.moveTo(x, baselineY - outerHalf);
                keyPath.lineTo(x + outerHalf, baselineY);
                keyPath.lineTo(x, baselineY + outerHalf);
                keyPath.lineTo(x - outerHalf, baselineY);
                keyPath.close();
                canvas.drawPath(keyPath, neonStrokePaint);
            }
        }

        drawPlayhead(canvas, h, left, right, start, span);
    }

    /**
     * 画刻度线 + 秒数。
     * 刻度按 tickStep(viewSpan) 在窗口内取绝对秒数的整数倍（如 1.5）；时长特别长时按像素间距抽稀。
     * 窗口内一个整刻度都没有时（极短时长 + 高缩放才会遇到），改为窗口内均匀 4 等分，避免整条轴没有刻度。
     * 秒数小字按像素宽度贪心放置：放不下就跳过这个刻度，保证文字不重叠。
     */
    private void drawTicks(Canvas canvas, int w, float left, float right, float baselineY,
                           float tickHalf, float labelBaseline, float start, float span) {
        float step = tickStep(span);
        float end = start + span;
        float spanPx = Math.max(1f, right - left);
        int maxTicks = Math.max(2, (int) (spanPx / dp(4f)));
        float gap = dp(6f);
        float edgePad = dp(1f);
        float prevLabelRight = -1e9f;

        int i0 = 0;
        int i1 = -1;
        if (duration > 0f && span > 0f) {
            double raw0 = Math.ceil((double) start / step - 1e-4);
            double raw1 = Math.floor((double) end / step + 1e-4);
            if (raw1 - raw0 > 100000.0) {
                raw1 = raw0 + 100000.0;   // 防御异常时长，最多按 10 万个刻度估
            }
            i0 = (int) Math.max(0.0, raw0);
            i1 = (int) raw1;
        }

        if (i1 < i0) {
            // 窗口内没有整刻度：按窗口均匀分 4 段，标签显示窗口内的绝对秒数
            int parts = Math.max(1, Math.min(4, maxTicks - 1));
            for (int k = 0; k <= parts; k++) {
                float t = start + span * k / parts;
                float x = timeToX(t, duration, left, right, start, span);
                canvas.drawLine(x, baselineY - tickHalf, x, baselineY + tickHalf, tickPaint);
                String label = formatTick(t);
                float halfW = labelPaint.measureText(label) * 0.5f;
                float cx = x;
                if (cx - halfW < edgePad) {
                    cx = edgePad + halfW;
                }
                if (cx + halfW > w - edgePad) {
                    cx = w - edgePad - halfW;
                }
                if (cx - halfW > prevLabelRight + gap) {
                    canvas.drawText(label, cx, labelBaseline, labelPaint);
                    prevLabelRight = cx + halfW;
                }
            }
            return;
        }

        int count = i1 - i0 + 1;
        int stride = 1;
        while (count / stride + 1 > maxTicks) {
            stride *= 2;
        }

        for (int i = i0; i <= i1; i += stride) {
            float t = i * step;
            if (t > duration + 1e-4f) {
                break;   // 最多画到 duration，不画到时长之外
            }
            if (t < start - 1e-4f) {
                continue;
            }
            float x = timeToX(t, duration, left, right, start, span);
            canvas.drawLine(x, baselineY - tickHalf, x, baselineY + tickHalf, tickPaint);

            String label = formatTick(t);
            float halfW = labelPaint.measureText(label) * 0.5f;
            float cx = x;
            if (cx - halfW < edgePad) {
                cx = edgePad + halfW;
            }
            if (cx + halfW > w - edgePad) {
                cx = w - edgePad - halfW;
            }
            if (cx - halfW > prevLabelRight + gap) {
                canvas.drawText(label, cx, labelBaseline, labelPaint);
                prevLabelRight = cx + halfW;
            }
        }
    }

    /** 刻度数字：整数不带小数点（"0"、"2"），十分位带一位小数（"0.5"、"1.5"），更细的档带两位（"0.25"） */
    private static String formatTick(float t) {
        int whole = Math.round(t);
        if (Math.abs(t - whole) < 1e-3f) {
            return String.valueOf(whole);
        }
        float oneD = Math.round(t * 10f) / 10f;
        if (Math.abs(t - oneD) < 1e-3f) {
            return String.valueOf(oneD);
        }
        return String.valueOf(Math.round(t * 100f) / 100f);
    }

    /** 播放头：竖线 + 顶部小三角；播放中实心，暂停时只描边（都是荧光绿）；按窗口换算落点 */
    private void drawPlayhead(Canvas canvas, int h, float left, float right, float start, float span) {
        float x = timeToX(time, duration, left, right, start, span);
        float headTop = dp(2f);
        float headH = dp(7f);
        float headHalf = dp(4f);
        float headBottom = headTop + headH;

        headPath.reset();
        headPath.moveTo(x - headHalf, headTop);
        headPath.lineTo(x + headHalf, headTop);
        headPath.lineTo(x, headBottom);
        headPath.close();

        canvas.drawLine(x, headBottom - dp(1f), x, h - dp(7f), playheadPaint);

        if (playing) {
            canvas.drawPath(headPath, neonFillPaint);
            canvas.drawPath(headPath, neonStrokePaint);
        } else {
            canvas.drawPath(headPath, neonStrokePaint);
        }
    }

    /* ------------------------------------------------------------ 触摸（单指 seek/拖键；双指缩放/平移） */

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        float left = dp(SIDE_PAD_DP);
        float right = rightEdge(getWidth());
        float start = windowStart();
        float span = windowSpan();
        float hitTol = dp(KEY_HIT_DP);
        float slop = dp(DRAG_SLOP_DP);

        if (action == MotionEvent.ACTION_DOWN) {
            if (e.getPointerCount() > 1) {
                return true;   // 多指忽略
            }
            activePointer = e.getPointerId(0);
            downX = e.getX();
            downY = e.getY();
            keyDragMoved = false;
            // 按下就抢手势：不管拖播放头还是拖关键帧，外层滚动/面板都不能截走
            if (getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(true);
            }
            int keyIndex = nearestKeyIndexInWindow(downX, left, right, start, span, hitTol);
            if (keyIndex >= 0) {
                // 命中关键帧：先当"候选拖键"，不 seek；等 MOVE 超过 6dp 或 UP 再决定拖动还是点选
                touchMode = TOUCH_KEY_PENDING;
                keyDownTime = keyTimes[keyIndex];
                dragTime = keyDownTime;
            } else {
                // 空白处：原有 seek 逻辑不变（在可见窗口内换算）；记下按下前时间，双指手势时恢复
                touchMode = TOUCH_SCRUB;
                preScrubTime = time;
                seekTo(downX, left, right, start, span);
            }
            return true;
        }

        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            // 第二根手指：结束单指手势，进入双指缩放/平移；不触发 seek / 拖键
            beginPinch(e);
            return true;
        }

        if (action == MotionEvent.ACTION_MOVE) {
            if (touchMode == TOUCH_PINCH) {
                updatePinch(e);
                return true;
            }
            if (touchMode == TOUCH_NONE) {
                return true;
            }
            if (e.getPointerCount() != 1) {
                abortTouch();   // 多指忽略
                return true;
            }
            int idx = e.findPointerIndex(activePointer);
            if (idx < 0) {
                idx = 0;
            }
            float x = e.getX(idx);
            float y = e.getY(idx);
            if (touchMode == TOUCH_SCRUB) {
                seekTo(x, left, right, start, span);
            } else if (touchMode == TOUCH_KEY_PENDING) {
                float dx = x - downX;
                float dy = y - downY;
                if (dx * dx + dy * dy > slop * slop) {
                    touchMode = TOUCH_KEY_DRAG;
                    dragKeyTo(x, left, right, start, span);
                }
            } else if (touchMode == TOUCH_KEY_DRAG) {
                dragKeyTo(x, left, right, start, span);
            }
            return true;
        }

        if (action == MotionEvent.ACTION_POINTER_UP) {
            // 双指松开一根：回到空闲，剩下那根手指不误触单击
            if (touchMode == TOUCH_PINCH) {
                endPinch();
            }
            return true;
        }

        if (action == MotionEvent.ACTION_UP) {
            if (touchMode == TOUCH_NONE || touchMode == TOUCH_PINCH) {
                if (touchMode == TOUCH_PINCH) endPinch();
                return true;
            }
            if (e.getPointerCount() != 1) {
                abortTouch();
                return true;
            }
            int idx = e.findPointerIndex(activePointer);
            if (idx < 0) {
                idx = 0;
            }
            float x = e.getX(idx);
            if (touchMode == TOUCH_SCRUB) {
                seekTo(x, left, right, start, span);   // UP 也换算一次再回调 onSeek
                endScrub();               // UP 额外 onScrubEnd
            } else if (touchMode == TOUCH_KEY_PENDING) {
                // 没拖动 = 点选关键帧（多选模式下是切换选中，不动播放头）
                tapKey();
            } else if (touchMode == TOUCH_KEY_DRAG) {
                // 松手位置可能比最后一个 MOVE 更远：先按 UP 的 x 收一次尾
                dragKeyTo(x, left, right, start, span);
                if (!keyDragMoved) {
                    // 进了拖键区但时间从没变过（手指只是竖着抖了一下）→ 当点选处理，别让键点不中
                    tapKey();
                } else {
                    float t = dragTime;
                    touchMode = TOUCH_NONE;
                    activePointer = -1;
                    releaseParent();
                    invalidate();
                    if (listener != null) {
                        listener.onKeyDragged(t, t, true);
                    }
                }
            }
            return true;
        }

        if (action == MotionEvent.ACTION_CANCEL) {
            abortTouch();
            return true;
        }

        // 其余直接吞掉，别漏给后面的视图
        return true;
    }

    /** 进入双指手势：先收尾单指手势（拖键 done=true / seek onScrubEnd），再记录窗口快照与焦点时间 */
    private void beginPinch(MotionEvent e) {
        if (e.getPointerCount() < 2 || touchMode == TOUCH_PINCH) {
            return;
        }
        int oldActive = activePointer;
        int oldMode = touchMode;
        int newId = e.getPointerId(e.getActionIndex());
        if (oldMode == TOUCH_SCRUB) {
            // 双指手势不触发 seek：把按下空白时的那次 seek 恢复回按下前的播放头，再进入缩放/平移
            touchMode = TOUCH_NONE;
            activePointer = -1;
            time = clampTime(preScrubTime, duration);
            releaseParent();
            invalidate();
            if (listener != null) {
                listener.onScrubEnd(time);   // 上层 setAnimTime 恢复播放头（若之前是播放中，DOWN 时已暂停，保持暂停）
            }
        } else {
            abortTouch();   // 拖键按当前时间收尾；候选态什么都不发；会清 activePointer 并释放父拦截
        }
        if (getParent() != null) {
            getParent().requestDisallowInterceptTouchEvent(true);
        }
        int idxA = oldActive >= 0 ? e.findPointerIndex(oldActive) : -1;
        int idxB = e.findPointerIndex(newId);
        if (idxA < 0 || idxA == idxB) {
            idxA = e.getActionIndex() == 0 ? 1 : 0;
        }
        if (idxB < 0 || idxB == idxA) {
            idxB = idxA == 0 ? 1 : 0;
        }
        if (idxA < 0 || idxB < 0 || idxA >= e.getPointerCount() || idxB >= e.getPointerCount()) {
            return;
        }
        pinchIdA = e.getPointerId(idxA);
        pinchIdB = e.getPointerId(idxB);
        float xA = e.getX(idxA);
        float xB = e.getX(idxB);
        float midX = (xA + xB) * 0.5f;
        float dist = Math.abs(xB - xA);
        pinchStartDist = dist > 1f ? dist : 1f;
        pinchStartZoom = zoom;
        float left = dp(SIDE_PAD_DP);
        float right = rightEdge(getWidth());
        float span = windowSpan();
        float start = windowStart();
        pinchFocusTime = xToTime(midX, duration, left, right, start, span);
        touchMode = TOUCH_PINCH;
        activePointer = -1;
        keyDragMoved = false;
    }

    /**
     * 双指移动：ratio 决定新缩放（夹 1..8）；以"手势开始时双指中点下的时间"为焦点，
     * 用当前双指中点位置反解窗口起点 —— 捏合时焦点时间保持在中点下方，双指同向平移即拖动窗口；
     * 窗口起点最后由 clampViewStart 夹在合法范围。不触发 seek / 拖键。
     */
    private void updatePinch(MotionEvent e) {
        if (pinchIdA < 0 || pinchIdB < 0) {
            return;
        }
        int iA = e.findPointerIndex(pinchIdA);
        int iB = e.findPointerIndex(pinchIdB);
        if (iA < 0 || iB < 0 || iA == iB) {
            return;
        }
        float left = dp(SIDE_PAD_DP);
        float right = rightEdge(getWidth());
        float width = right - left;
        if (!(width > 0f) || !(duration > 0f)) {
            return;
        }
        float xA = e.getX(iA);
        float xB = e.getX(iB);
        float midX = (xA + xB) * 0.5f;
        float dist = Math.abs(xB - xA);
        float ratio = dist / pinchStartDist;
        if (Float.isNaN(ratio) || Float.isInfinite(ratio) || ratio <= 0f) {
            ratio = 1f;
        }
        float newZoom = clampZoom(pinchStartZoom * ratio);
        float newSpan = viewSpan(duration, newZoom);
        float frac = (midX - left) / width;
        if (Float.isNaN(frac) || frac < 0f) {
            frac = 0f;
        }
        if (frac > 1f) {
            frac = 1f;
        }
        float ns = pinchFocusTime - frac * newSpan;
        zoom = newZoom;
        viewStart = clampViewStart(ns, duration, newZoom);
        invalidate();
    }

    /** 双指结束（松开一根或取消）：回到空闲，不回调单击/seek */
    private void endPinch() {
        touchMode = TOUCH_NONE;
        activePointer = -1;
        pinchIdA = -1;
        pinchIdB = -1;
        releaseParent();
        invalidate();
    }

    /** 空白处 seek：窗口内换算 + clamp，更新播放头，回调 onSeek */
    private void seekTo(float x, float left, float right, float start, float span) {
        time = clampTime(xToTime(x, duration, left, right, start, span), duration);
        invalidate();
        if (listener != null) {
            listener.onSeek(time);
        }
    }

    /**
     * 拖键：x 按当前窗口换算成新时间并 clamp；相对 dragTime 变化超过 0.001s 才回调 onKeyDragged(from, to, false)。
     * dragTime 以视图自己维护的为准：外部收到回调后 setData 刷新 keyTimes 不会打乱它。
     */
    private void dragKeyTo(float x, float left, float right, float start, float span) {
        float newTime = clampTime(xToTime(x, duration, left, right, start, span), duration);
        if (Math.abs(newTime - dragTime) > KEY_MOVE_EPS) {
            float from = dragTime;
            keyDragMoved = true;
            if (listener != null) {
                listener.onKeyDragged(from, newTime, false);
            }
            dragTime = newTime;
            invalidate();
        }
    }

    /** 结束 seek：清状态、放手势锁、回调 onScrubEnd */
    private void endScrub() {
        touchMode = TOUCH_NONE;
        activePointer = -1;
        releaseParent();
        if (listener != null) {
            listener.onScrubEnd(time);
        }
    }

    /**
     * 非正常结束（第二根手指 / 系统取消）：按当前状态收尾。
     * 拖播放头 → onScrubEnd；拖键 → onKeyDragged(dragTime, dragTime, true) 让上层结束拖动；
     * 候选态（还没动过 6dp）→ 什么都不发，不算点选也不算拖动；双指态 → 直接清状态。
     */
    private void abortTouch() {
        int mode = touchMode;
        if (mode == TOUCH_NONE) {
            return;
        }
        if (mode == TOUCH_PINCH) {
            endPinch();
            return;
        }
        if (mode == TOUCH_SCRUB) {
            endScrub();
            return;
        }
        touchMode = TOUCH_NONE;
        activePointer = -1;
        releaseParent();
        if (mode == TOUCH_KEY_DRAG && keyDragMoved) {
            invalidate();
            if (listener != null) {
                listener.onKeyDragged(dragTime, dragTime, true);
            }
        }
    }

    /**
     * 点键的 UP 收尾：
     * 多选模式 → 不动播放头，回调 onKeyToggled(keyTime) 让上层增/删选中集合；
     * 普通模式 → 播放头先跳到该键，再回调 onKeySelected（上层也会同步时间，这里保证高亮立刻跟上）。
     */
    private void tapKey() {
        float t = keyDownTime;
        touchMode = TOUCH_NONE;
        activePointer = -1;
        releaseParent();
        if (multiSelect) {
            invalidate();
            if (listener != null) {
                listener.onKeyToggled(t);
            }
            return;
        }
        time = clampTime(t, duration);
        invalidate();
        if (listener != null) {
            listener.onKeySelected(t);
        }
    }

    private void releaseParent() {
        if (getParent() != null) {
            getParent().requestDisallowInterceptTouchEvent(false);
        }
    }
}
