package cn.cyps.xyz3d.ui;

/**
 * 动画 MP4 导出参数（v0.13.0）：分辨率 / 帧率 / 起止时间 / 后处理开关。
 *
 * 纯 Java、不 import android，桌面 JVM 可直接测（tools/ExportOptionsTest）。
 *
 * 约定：
 *   - 宽高在这里原样保存，渲染 / 编码侧负责按偶数取整（EditorView 取偶、Mp4Exporter 再取偶）；
 *   - fps 构造时夹到 1..60；
 *   - startSec >= 0；endSec <= 0 表示"到动画结尾"；
 *   - 时间点 / 帧数都相对整段动画时长 duration 计算；非法输入一律降级到安全值，不抛异常。
 */
public final class ExportOptions {

    public final int width;
    public final int height;
    public final int fps;
    /** 秒；startSec >= 0；endSec <= 0 表示"到动画结尾" */
    public final float startSec;
    public final float endSec;
    public final boolean postFx;

    /** 帧数封顶，避免非法超大时长 × 帧率把 int 撑爆 */
    private static final double MAX_FRAMES = (double) Integer.MAX_VALUE;

    /**
     * @param fps 夹到 1..60
     */
    public ExportOptions(int width, int height, int fps, float startSec, float endSec, boolean postFx) {
        this.width = width;
        this.height = height;
        this.fps = fps < 1 ? 1 : (fps > 60 ? 60 : fps);
        this.startSec = startSec;
        this.endSec = endSec;
        this.postFx = postFx;
    }

    /** 全片导出、不含后处理 */
    public static ExportOptions full(int width, int height, int fps) {
        return new ExportOptions(width, height, fps, 0f, 0f, false);
    }

    /** 夹取后的起点（0..duration），非法/NaN → 0 */
    public static float startFor(float startSec, float duration) {
        float dur = safeDuration(duration);
        if (Float.isNaN(startSec) || startSec <= 0f) return 0f;
        if (startSec >= dur) return dur;
        return startSec;
    }

    /** 夹取后的终点（0..duration）；endSec<=0/NaN → duration */
    public static float endFor(float endSec, float duration) {
        float dur = safeDuration(duration);
        if (Float.isNaN(endSec) || endSec <= 0f) return dur;
        if (endSec >= dur) return dur;
        return endSec;
    }

    /** 起点 < 终点 且都在 [0,duration] 内才有效 */
    public static boolean validRange(float startSec, float endSec, float duration) {
        if (Float.isNaN(startSec) || Float.isNaN(endSec) || Float.isNaN(duration)) return false;
        if (Float.isInfinite(duration) || duration <= 0f) return false;
        if (Float.isInfinite(startSec)) return false;
        if (startSec < 0f || startSec > duration) return false;
        // endSec <= 0 表示"到动画结尾"
        float end = endSec <= 0f ? duration : endSec;
        if (Float.isInfinite(end)) return false;
        if (end > duration) return false;
        return startSec < end;
    }

    /** 本次导出帧数：ceil((end-start)*fps)，至少 1；范围非法返回 0 */
    public int frameCount(float duration) {
        if (!validRange(startSec, endSec, duration)) return 0;
        float s = startFor(startSec, duration);
        float e = endFor(endSec, duration);
        // 用 double 拆开乘再减一个极小容差：避免 0.1..0.4s@30 这类浮点误差把 9 帧抬成 10 帧
        double frames = Math.ceil((double) e * (double) fps - (double) s * (double) fps - 1.0e-4);
        if (frames < 1.0) return 1;
        if (frames > MAX_FRAMES) return Integer.MAX_VALUE;
        return (int) frames;
    }

    /** 第 i 帧时间：start + i/fps，夹到 end */
    public float timeAt(int i, float duration) {
        float s = startFor(startSec, duration);
        float e = endFor(endSec, duration);
        if (i < 0) i = 0;
        float t = s + i / (float) fps;
        if (t > e) t = e;
        return t;
    }

    /* ---------------------------------------------------------------- 画面比例 / 尺寸（v0.14.1） */

    /** 9:16 竖屏 */
    public static final int RATIO_PORTRAIT = 0;
    /** 16:9 横屏 */
    public static final int RATIO_LANDSCAPE = 1;
    /** 1:1 方形 */
    public static final int RATIO_SQUARE = 2;
    /** 4:3 横屏 */
    public static final int RATIO_LAND43 = 3;
    /** 3:4 竖屏 */
    public static final int RATIO_PORT34 = 4;
    /** 可选比例个数 */
    public static final int RATIO_COUNT = 5;
    /** 尺寸档位 = 短边像素（540p / 720p / 1080p；长边按比例算出来） */
    public static final int[] SHORT_SIDES = { 540, 720, 1080 };
    /** 默认短边（720p）与默认比例（9:16 竖屏） */
    public static final int DEFAULT_SHORT_SIDE = 720;
    public static final int DEFAULT_RATIO = RATIO_PORTRAIT;

    /** 合法短边范围：太小编码器不接受，太大手机会 OOM；非法（<=0）按默认 720 */
    public static int clampShortSide(int shortSide) {
        if (shortSide <= 0) return DEFAULT_SHORT_SIDE;
        if (shortSide < 16) return 16;
        if (shortSide > 2160) return 2160;
        return shortSide;
    }

    /** 比例下标夹取：非法（<0 或 >= RATIO_COUNT）按默认 9:16 */
    public static int clampRatio(int ratio) {
        if (ratio < 0 || ratio >= RATIO_COUNT) return DEFAULT_RATIO;
        return ratio;
    }

    /**
     * 按「短边 + 比例」算输出尺寸 {width, height}（v0.14.1）。
     * 短边即 540/720/1080 那一档；长边 = 短边 × 长宽比，取偶（这里各档本来就整除）。
     * 例：短边 720：9:16 → 720×1280；16:9 → 1280×720；1:1 → 720×720；4:3 → 960×720；3:4 → 720×960。
     * 任何非法输入都落到安全值，不抛异常、不返回 0。
     */
    public static int[] dimensions(int shortSide, int ratio) {
        // 短边本身也取偶：保证方形/横竖屏任何输入下宽高都是偶数（H.264 要求）
        int s = roundEven(clampShortSide(shortSide));
        int r = clampRatio(ratio);
        int w;
        int h;
        if (r == RATIO_LANDSCAPE) {
            w = roundEven(s * 16 / 9);
            h = s;
        } else if (r == RATIO_SQUARE) {
            w = s;
            h = s;
        } else if (r == RATIO_LAND43) {
            w = roundEven(s * 4 / 3);
            h = s;
        } else if (r == RATIO_PORT34) {
            w = s;
            h = roundEven(s * 4 / 3);
        } else {
            // 9:16 竖屏（默认）
            w = s;
            h = roundEven(s * 16 / 9);
        }
        return new int[] { w, h };
    }

    /** 四舍五入到最近的偶数；至少 2（保证编码器宽高偶数） */
    private static int roundEven(int v) {
        int e = ((v + 1) / 2) * 2;
        return e < 2 ? 2 : e;
    }

    /** 时长非法（NaN / 负数 / 0）时按 0 处理；无穷大保留（交由 validRange 拒绝） */
    private static float safeDuration(float duration) {
        if (Float.isNaN(duration) || duration <= 0f) return 0f;
        return duration;
    }
}
