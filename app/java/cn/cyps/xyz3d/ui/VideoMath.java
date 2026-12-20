package cn.cyps.xyz3d.ui;

/**
 * 视频导出用的纯数学：RGBA → YUV420（BT.601 limited range）、帧数计算、行翻转。
 *
 * 不 import android，桌面 JVM 可直接测（tools/Mp4LogicTest）。
 * 颜色约定：输入 RGBA 每像素 4 字节、行 0 = 画面顶部；输出 YUV 也是顶行优先（和 MediaCodec 输入一致）。
 * BT.601 limited range：Y 在 [16,235]，U/V 在 [16,240]；纯黑 = (16,128,128)，纯白 = (235,128,128)。
 *
 * 换算用整数近似（避免每像素几百次浮点）：
 *   Y = 16 + ( 66R + 129G +  25B + 128) / 256
 *   U = 128 + (-38R -  74G + 112B + 128) / 256
 *   V = 128 + (112R -  94G -  18B + 128) / 256
 * 色度 2x2 下采样：取 4 个像素的平均 RGB 再算（(a+b+c+d+2)/4，带四舍五入）。
 */
public final class VideoMath {

    private VideoMath() {}

    /**
     * RGBA（顶行优先）→ I420：Y 平面 w*h，U 平面 (w/2)*(h/2)，V 平面同尺寸，均行优先连续存放。
     * 奇数宽高：色度平面向下取整（多出的那一行/列不参与色度），输出长度 = w*h + 2*(w/2)*(h/2)，不越界。
     * 输入非法（null / 尺寸 <= 0 / 字节数不够）返回空数组，不抛异常。
     */
    public static byte[] rgbaToI420(byte[] rgba, int w, int h) {
        if (!valid(rgba, w, h)) return new byte[0];
        int ySize = w * h;
        int cw = w / 2;
        int ch = h / 2;
        int cSize = cw * ch;
        byte[] out = new byte[ySize + cSize * 2];
        fillY(rgba, w, h, out);
        int uBase = ySize;
        int vBase = ySize + cSize;
        for (int cy = 0; cy < ch; cy++) {
            int row0 = (cy * 2) * w * 4;
            int row1 = row0 + w * 4;
            for (int cx = 0; cx < cw; cx++) {
                int rgb = blockRgb(rgba, row0, row1, cx);
                int r = (rgb >> 16) & 0xff;
                int g = (rgb >> 8) & 0xff;
                int b = rgb & 0xff;
                int i = cy * cw + cx;
                out[uBase + i] = clampUV(((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128);
                out[vBase + i] = clampUV(((112 * r - 94 * g - 18 * b + 128) >> 8) + 128);
            }
        }
        return out;
    }

    /**
     * RGBA（顶行优先）→ NV12：Y 平面 w*h，后面 UV 交错（U0 V0 U1 V1 ...），长度同 I420。
     * 奇数宽高同样向下取整、不越界；非法输入返回空数组。
     */
    public static byte[] rgbaToNv12(byte[] rgba, int w, int h) {
        if (!valid(rgba, w, h)) return new byte[0];
        int ySize = w * h;
        int cw = w / 2;
        int ch = h / 2;
        byte[] out = new byte[ySize + cw * ch * 2];
        fillY(rgba, w, h, out);
        int uvBase = ySize;
        for (int cy = 0; cy < ch; cy++) {
            int row0 = (cy * 2) * w * 4;
            int row1 = row0 + w * 4;
            for (int cx = 0; cx < cw; cx++) {
                int rgb = blockRgb(rgba, row0, row1, cx);
                int r = (rgb >> 16) & 0xff;
                int g = (rgb >> 8) & 0xff;
                int b = rgb & 0xff;
                int off = uvBase + (cy * cw + cx) * 2;
                out[off] = clampUV(((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128);
                out[off + 1] = clampUV(((112 * r - 94 * g - 18 * b + 128) >> 8) + 128);
            }
        }
        return out;
    }

    /**
     * 帧数 = max(1, round(durationSec * fps))。
     * 非法输入统一给 1：fps <= 0、durationSec <= 0 / NaN / 无穷大；帧数大到 int 装不下时封顶 Integer.MAX_VALUE。
     */
    public static int frameCount(float durationSec, int fps) {
        if (fps <= 0) return 1;
        if (Float.isNaN(durationSec) || Float.isInfinite(durationSec) || durationSec <= 0f) return 1;
        double frames = Math.round((double) durationSec * (double) fps);
        if (frames < 1.0) return 1;
        if (frames > (double) Integer.MAX_VALUE) return Integer.MAX_VALUE;
        return (int) frames;
    }

    /**
     * 上下翻转 RGBA 图像（行 0 ↔ 行 h-1），用于某些拿到的是底行优先数据的路径。
     * 输出固定 w*h*4 字节；输入非法返回空数组。
     */
    public static byte[] flipRows(byte[] rgba, int w, int h) {
        if (!valid(rgba, w, h)) return new byte[0];
        int rowBytes = w * 4;
        byte[] out = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            System.arraycopy(rgba, y * rowBytes, out, (h - 1 - y) * rowBytes, rowBytes);
        }
        return out;
    }

    /** 向下取偶：正数取不大于它的最大偶数；0/负数一律 0（视频宽高不会要负的） */
    public static int evenFloor(int v) {
        if (v <= 0) return 0;
        return v & ~1;
    }

    /* ---------------------------------------------------------------- 内部 */

    /** 输入是否可用：非空、尺寸为正、至少 w*h*4 字节（防溢出） */
    private static boolean valid(byte[] rgba, int w, int h) {
        if (rgba == null || w <= 0 || h <= 0) return false;
        long need = (long) w * (long) h * 4L;
        if (need > Integer.MAX_VALUE) return false;
        return rgba.length >= (int) need;
    }

    /** 填 Y 平面（行优先，输入行 0 就是画面顶部，不翻转） */
    private static void fillY(byte[] rgba, int w, int h, byte[] out) {
        int ySize = w * h;
        for (int i = 0; i < ySize; i++) {
            int p = i * 4;
            int r = rgba[p] & 0xff;
            int g = rgba[p + 1] & 0xff;
            int b = rgba[p + 2] & 0xff;
            out[i] = clampY(((66 * r + 129 * g + 25 * b + 128) >> 8) + 16);
        }
    }

    /** 取 (cx*2, cy*2) 起 2x2 像素的平均 RGB，返回 0xRRGGBB（每通道四舍五入） */
    private static int blockRgb(byte[] rgba, int row0, int row1, int cx) {
        int p0 = row0 + cx * 8;
        int p1 = row1 + cx * 8;
        int r = ((rgba[p0] & 0xff) + (rgba[p0 + 4] & 0xff) + (rgba[p1] & 0xff) + (rgba[p1 + 4] & 0xff) + 2) >> 2;
        int g = ((rgba[p0 + 1] & 0xff) + (rgba[p0 + 5] & 0xff) + (rgba[p1 + 1] & 0xff) + (rgba[p1 + 5] & 0xff) + 2) >> 2;
        int b = ((rgba[p0 + 2] & 0xff) + (rgba[p0 + 6] & 0xff) + (rgba[p1 + 2] & 0xff) + (rgba[p1 + 6] & 0xff) + 2) >> 2;
        return (r << 16) | (g << 8) | b;
    }

    private static byte clampY(int v) {
        return (byte) (v < 16 ? 16 : (v > 235 ? 235 : v));
    }

    private static byte clampUV(int v) {
        return (byte) (v < 16 ? 16 : (v > 240 ? 240 : v));
    }
}
