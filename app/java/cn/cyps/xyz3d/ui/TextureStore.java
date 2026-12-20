package cn.cyps.xyz3d.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * 图片贴图的落盘与读取。
 * 场景 JSON 里只存文件名，图片本体在 App 私有目录 files/textures/ 下，
 * 统一缩到 ≤1024 再压成 JPEG 存盘——手机上没必要留 4000px 的原图。
 */
public final class TextureStore {

    /** 存盘与解码统一上限，和 engine/Texture 的 MAX_TEXTURE_SIZE 对齐 */
    public static final int MAX_SIZE = 1024;
    private static final int JPEG_QUALITY = 88;

    private TextureStore() {}

    public static File dir(Context c) {
        File d = new File(c.getFilesDir(), "textures");
        if (!d.isDirectory() && !d.mkdirs()) {
            // 建不出来就算了，返回路径让调用方读失败时自己兜底
        }
        return d;
    }

    /**
     * 从系统选择器给的 Uri 读一张图：按边长缩到 ≤MAX_SIZE，压 JPEG 存盘，返回文件名。
     * 任何一步失败返回 null（调用方提示"贴图读取失败"），绝不抛到界面外。
     */
    public static String importFrom(Context c, Uri uri) {
        if (c == null || uri == null) return null;
        InputStream in = null;
        Bitmap bmp = null;
        Bitmap scaled = null;
        try {
            // 先只解边界算出缩放系数：大图直接进内存容易 OOM
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            in = c.getContentResolver().openInputStream(uri);
            if (in == null) return null;
            BitmapFactory.decodeStream(in, null, bounds);
            closeQuietly(in);
            in = null;
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

            int sample = 1;
            while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIZE) sample *= 2;

            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inSampleSize = sample;
            in = c.getContentResolver().openInputStream(uri);
            if (in == null) return null;
            bmp = BitmapFactory.decodeStream(in, null, opt);
            closeQuietly(in);
            in = null;
            if (bmp == null) return null;

            int w = bmp.getWidth();
            int h = bmp.getHeight();
            int max = Math.max(w, h);
            if (max > MAX_SIZE) {
                float s = MAX_SIZE / (float) max;
                scaled = Bitmap.createScaledBitmap(bmp,
                        Math.max(1, Math.round(w * s)), Math.max(1, Math.round(h * s)), true);
            }
            Bitmap target = scaled != null ? scaled : bmp;

            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            boolean ok = target.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, bos);
            byte[] bytes = ok ? bos.toByteArray() : null;
            if (bytes == null || bytes.length == 0) return null;

            String name = "tex-" + Integer.toHexString(java.util.Arrays.hashCode(bytes))
                    + "-" + (System.currentTimeMillis() % 100000L) + ".jpg";
            File f = new File(dir(c), name);
            FileOutputStream out = new FileOutputStream(f);
            try {
                out.write(bytes);
                out.flush();
            } finally {
                closeQuietly(out);
            }
            return name;
        } catch (Throwable t) {
            return null;
        } finally {
            closeQuietly(in);
            if (scaled != null && scaled != bmp) scaled.recycle();
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
        }
    }

    /** 按文件名读回图片字节；文件名来自 JSON，顺带挡掉带路径分隔符的坏名字 */
    public static byte[] load(Context c, String name) {
        if (c == null || name == null || name.length() == 0) return null;
        if (name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.startsWith(".")) return null;
        File f = new File(dir(c), name);
        if (!f.isFile() || f.length() <= 0 || f.length() > 32L * 1024L * 1024L) return null;
        FileInputStream in = null;
        try {
            byte[] data = new byte[(int) f.length()];
            in = new FileInputStream(f);
            int off = 0;
            while (off < data.length) {
                int n = in.read(data, off, data.length - off);
                if (n < 0) break;
                off += n;
            }
            if (off <= 0) return null;
            if (off < data.length) {
                byte[] cut = new byte[off];
                System.arraycopy(data, 0, cut, 0, off);
                return cut;
            }
            return data;
        } catch (Throwable t) {
            return null;
        } finally {
            closeQuietly(in);
        }
    }

    /** 给场景里所有物体补上贴图字节（读场景后调用；没有贴图名的不管） */
    public static int attachAll(Context c, java.util.List<?> objects) {
        int n = 0;
        if (objects == null) return 0;
        for (int i = 0; i < objects.size(); i++) {
            Object x = objects.get(i);
            if (!(x instanceof cn.cyps.xyz3d.editor.SceneObject)) continue;
            cn.cyps.xyz3d.editor.SceneObject o = (cn.cyps.xyz3d.editor.SceneObject) x;
            if (o.textureName == null || o.textureName.length() == 0) continue;
            byte[] data = load(c, o.textureName);
            if (data != null) {
                o.texture = data;
                n++;
            }
        }
        return n;
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (Throwable ignored) {
            // 关闭失败不影响主流程
        }
    }
}
