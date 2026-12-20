package cn.cyps.xyz3d.engine;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.opengl.GLES30;
import android.opengl.GLUtils;

/**
 * 图片纹理：把 PNG/JPEG 的内存字节解码成位图，再上传成 GL 纹理。
 *
 * 只服务三平面贴图：渲染时不做 UV 展开，用世界坐标往三个轴投影各采一次再按法线混合。
 * 所以这里不需要知道网格长什么样，任何内置原语 / 导入模型都能直接贴。
 *
 * fromBytes / id / dispose 必须在 GL 线程调用。
 * 失败策略：解码失败、显存不足、GL 报错一律返回 null 或保持句柄 0，
 * 渲染器看到 null 就退回程序化材质 —— 贴图只是锦上添花，不能让 App 白屏或崩。
 *
 * 纯逻辑（尺寸缩放、显存估算、缓存键、LRU 顺序）都做成静态方法、不碰 GL，
 * tools/TexturePlaceholderTest 可以在桌面 JVM 上直接测。
 */
public final class Texture {

    /** 上传到 GPU 的最大边长：再大的图手机上也看不出差别，白占显存 */
    public static final int MAX_SIZE = 1024;

    private int textureId;
    private int width;
    private int height;

    private Texture(int textureId, int width, int height) {
        this.textureId = textureId;
        this.width = width;
        this.height = height;
    }

    /**
     * 从内存字节解码并上传纹理。GL 线程调用。失败返回 null（调用方退回无贴图）。
     * 大图先用 BitmapFactory.inSampleSize 缩到最长边 ≤ MAX_SIZE。
     */
    public static Texture fromBytes(byte[] data) {
        if (isEmptyData(data)) return null;
        Bitmap bitmap = null;
        int[] ids = new int[1];
        try {
            // 第一遍只读尺寸，不解码像素：大图直接按原尺寸解码会瞬间爆内存
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

            int sample = inSampleSizeFor(bounds.outWidth, bounds.outHeight, MAX_SIZE);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            bitmap = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
            if (bitmap == null) return null;

            // inSampleSize 只保证 2 的幂，某些尺寸下还会略超 MAX_SIZE，这里再兜一次
            int bw = bitmap.getWidth();
            int bh = bitmap.getHeight();
            if (bw <= 0 || bh <= 0) return null;
            if (bw > MAX_SIZE || bh > MAX_SIZE) {
                float k = (float) MAX_SIZE / (float) Math.max(bw, bh);
                int nw = Math.max(1, Math.round(bw * k));
                int nh = Math.max(1, Math.round(bh * k));
                Bitmap scaled = Bitmap.createScaledBitmap(bitmap, nw, nh, true);
                if (scaled != bitmap) {
                    bitmap.recycle();
                    bitmap = scaled;
                }
            }
            int texWidth = bitmap.getWidth();
            int texHeight = bitmap.getHeight();
            if (texWidth <= 0 || texHeight <= 0) return null;

            GLES30.glGenTextures(1, ids, 0);
            if (ids[0] == 0) return null;

            // 上传全程用 0 号纹理单元，并保存/恢复"当前单元"和"0 号单元的绑定"：
            // 主渲染循环里单元 0/1/2 正绑着三张级联阴影图，不能被这张新贴图挤掉。
            int[] prevUnit = new int[1];
            GLES30.glGetIntegerv(GLES30.GL_ACTIVE_TEXTURE, prevUnit, 0);
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
            int[] prevBinding = new int[1];
            GLES30.glGetIntegerv(GLES30.GL_TEXTURE_BINDING_2D, prevBinding, 0);
            boolean uploadOk = false;
            try {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0]);
                GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0);
                // REPEAT：三平面世界坐标采样会超出 [0,1]，要平铺而不是拉边
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR);
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR);
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT);
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT);
                // 驱动吃不下这张图（格式/显存问题）就当失败，上层退回无贴图
                uploadOk = (GLES30.glGetError() == GLES30.GL_NO_ERROR);
            } finally {
                // 无论成功还是抛异常，都恢复 0 号单元的绑定和当前纹理单元
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, prevBinding[0]);
                GLES30.glActiveTexture(prevUnit[0]);
            }
            if (!uploadOk) {
                try {
                    GLES30.glDeleteTextures(1, ids, 0);
                } catch (Throwable ignored) {
                    // 上下文异常时忽略
                }
                ids[0] = 0;
                return null;
            }
            Texture tex = new Texture(ids[0], texWidth, texHeight);
            bitmap.recycle();
            bitmap = null;
            return tex;
        } catch (Throwable t) {
            // 解码失败 / OOM / 驱动异常：都退回"没有贴图"，不让上层崩
            if (ids[0] != 0) {
                try {
                    GLES30.glDeleteTextures(1, ids, 0);
                } catch (Throwable ignored) {
                    // 上下文异常时忽略
                }
            }
            return null;
        } finally {
            if (bitmap != null) {
                try {
                    bitmap.recycle();
                } catch (Throwable ignored) {
                    // 回收失败不影响主流程
                }
            }
        }
    }

    /** GL 纹理句柄；未初始化/已释放时是 0 */
    public int id() {
        return textureId;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    /** 估算这张图占的显存（字节），给调试/上限统计用 */
    public int storageBytes() {
        return storageBytesFor(width, height);
    }

    /** 释放 GL 纹理；本方法保证不抛（上下文销毁时删旧句柄可能失败） */
    public void dispose() {
        if (textureId != 0) {
            try {
                GLES30.glDeleteTextures(1, new int[] { textureId }, 0);
            } catch (Throwable ignored) {
                // 上下文已销毁时忽略
            }
            textureId = 0;
        }
        width = 0;
        height = 0;
    }

    /* ---------------------------------------------------------------- 纯逻辑（桌面 JVM 可测） */

    /** 数据是否为空：空字节数组不可能是有效图片，直接当无贴图 */
    public static boolean isEmptyData(byte[] data) {
        return data == null || data.length == 0;
    }

    /** 上传后显存估算：ARGB_8888 = 每像素 4 字节；非法尺寸返回 0，超大尺寸封顶 Integer.MAX_VALUE */
    public static int storageBytesFor(int width, int height) {
        if (width <= 0 || height <= 0) return 0;
        long bytes = (long) width * (long) height * 4L;
        if (bytes > Integer.MAX_VALUE) return Integer.MAX_VALUE;
        return (int) bytes;
    }

    /**
     * BitmapFactory.inSampleSize 的计算：取最小的 2 的幂，让缩放后最长边 ≤ maxSize。
     * 参数非法兜底返回 1（不缩放），不抛异常。
     */
    public static int inSampleSizeFor(int width, int height, int maxSize) {
        if (width <= 0 || height <= 0 || maxSize <= 0) return 1;
        int max = Math.max(width, height);
        int sample = 1;
        while (max / sample > maxSize) {
            sample *= 2;
            if (sample <= 0) return 1; // 溢出兜底，正常到不了
        }
        return sample;
    }

    /**
     * 纹理缓存键：物体 id + 字节数组身份（不比较内容）。
     * 同一个物体的图换了字节数组就算新键；不同物体即使共用同一份字节也各有一张纹理。
     * 用 identityHashCode 而不是内容哈希：每帧算几十 KB 的哈希不值得，缓存只认"还是不是同一份数据"。
     */
    public static long cacheKey(int objectId, byte[] data) {
        long body = (data == null) ? 0L : (System.identityHashCode(data) & 0xffffffffL);
        return ((long) objectId << 32) ^ body;
    }

    /** 单调递增的使用序号：纹理缓存按它做 LRU，值越大越新 */
    public static int nextToken() {
        tokenSeq++;
        if (tokenSeq <= 0) tokenSeq = 1; // 溢出兜底
        return tokenSeq;
    }

    /**
     * 最久未用（token 最小）的下标；count <= 0 或数组不够返回 -1。
     * 渲染器纹理缓存超过 8 张时用它挑要释放的那张。
     */
    public static int oldestTokenIndex(int[] tokens, int count) {
        if (tokens == null || count <= 0) return -1;
        int n = Math.min(count, tokens.length);
        if (n <= 0) return -1;
        int best = 0;
        for (int i = 1; i < n; i++) {
            if (tokens[i] < tokens[best]) best = i;
        }
        return best;
    }

    /** nextToken 的计数器；纯 int，类加载不会碰 android */
    private static int tokenSeq = 0;
}
