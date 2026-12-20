package cn.cyps.xyz3d.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;

/**
 * 「分享 App」入口（v0.15.0）：分享下载链接 / 分享安装包 APK / 复制链接。
 *
 * 为什么单独做一个类：首页底部按钮与编辑器 overflow 菜单共用同一套逻辑，文案/链接/版本号只有一处。
 *  - 分享链接：系统分享面板（纯文本，含版本号 + 官网直链），任何 Android 版本都能用；
 *  - 分享 APK：把已安装的安装包复制到系统「下载」（Android 10+，同名同版本已存在就复用），
 *    再用 MediaStore 的 content:// URI 连文件一起分享（带临时读权限，不需要存储权限）；
 *    Android 10 以下或复制失败会退回到分享链接，保证「至少能分享出去」；
 *  - 复制链接：直接写进剪贴板。
 * 文案全部走 Strings（中英一致）；本类不 import 任何自定义 GL/编辑器代码，首页和编辑器都能直接用。
 */
public final class ShareApp {

    /** 官网直链下载地址（与 build_worker 的 /download/xyz3d.apk 一致） */
    public static final String DOWNLOAD_URL = "https://cy-ps.cn/download/xyz3d.apk";

    private ShareApp() {}

    /** 当前版本号（manifest versionName）；取不到返回 "?" */
    public static String appVersion(Context ctx) {
        try {
            String v = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
            return v == null || v.length() == 0 ? "?" : v;
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 分享文案：版本号 + 官网下载链接（模板在 Strings 的 share.text） */
    public static String shareText(Context ctx) {
        return Strings.format("share.text", appVersion(ctx), DOWNLOAD_URL);
    }

    /** 入口：弹一个选择框（分享链接 / 分享安装包 / 复制链接） */
    public static void chooser(final Activity a) {
        final String[] items = {
                Strings.get("share.opt_link"),
                Strings.get("share.opt_apk"),
                Strings.get("share.opt_copy"),
        };
        new AlertDialog.Builder(a)
                .setTitle(Strings.get("share.dialog_title"))
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) shareLink(a);
                        else if (which == 1) shareApk(a);
                        else copyLink(a);
                    }
                })
                .setNegativeButton(Strings.get("dialog.cancel"), null)
                .show();
    }

    /** 分享下载链接（系统分享面板，纯文本） */
    public static void shareLink(Activity a) {
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_SUBJECT, Strings.get("share.subject"));
            send.putExtra(Intent.EXTRA_TEXT, shareText(a));
            a.startActivity(Intent.createChooser(send, Strings.get("share.chooser_title")));
        } catch (Throwable t) {
            toast(a, Strings.format("share.failed", detail(t)));
        }
    }

    /**
     * 分享安装包 APK：把已安装的 APK 放到系统「下载」并用 content:// 分享出去。
     * Android 10 以下 / 失败时退回分享下载链接（并提示一句），不静默失败。
     */
    public static void shareApk(Activity a) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            toast(a, Strings.get("share.apk_old"));
            shareLink(a);
            return;
        }
        try {
            Uri uri = apkUri(a);
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("application/vnd.android.package-archive");
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.putExtra(Intent.EXTRA_SUBJECT, Strings.get("share.subject"));
            send.putExtra(Intent.EXTRA_TEXT, shareText(a));
            // 显式给接收方临时读权限：部分分享目标只认 ClipData 里的 URI
            send.setClipData(ClipData.newRawUri("XYZ 3D APK", uri));
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            a.startActivity(Intent.createChooser(send, Strings.get("share.chooser_title")));
        } catch (Throwable t) {
            toast(a, Strings.format("share.apk_failed", detail(t)));
            shareLink(a);   // 安装包分享失败也还能分享链接
        }
    }

    /** 复制官网下载链接到剪贴板 */
    public static void copyLink(Activity a) {
        try {
            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) throw new IllegalStateException("剪贴板不可用");
            cm.setPrimaryClip(ClipData.newPlainText("XYZ 3D ENGINE", DOWNLOAD_URL));
            toast(a, Strings.get("share.copied"));
        } catch (Throwable t) {
            toast(a, Strings.format("share.failed", detail(t)));
        }
    }

    /**
     * 取安装包的分享 URI：优先复用「下载/xyz3d-版本.apk」（之前分享过就不再复制），
     * 否则从已安装包 sourceDir 复制一份过去（MediaStore.Downloads，Android 10+）。
     */
    private static Uri apkUri(Activity a) throws Exception {
        String ver = appVersion(a);
        final String name = "xyz3d-" + ("?".equals(ver) ? "app" : ver) + ".apk";
        final String rel = Environment.DIRECTORY_DOWNLOADS + "/";
        final Uri collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;

        // 1) 下载目录里已有同名文件？复用它的 content URI（避免每次分享都多占一份 ~267KB）
        Cursor c = null;
        try {
            c = a.getContentResolver().query(collection, new String[] { MediaStore.MediaColumns._ID },
                    MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " + MediaStore.MediaColumns.RELATIVE_PATH + "=?",
                    new String[] { name, rel }, null);
            if (c != null && c.moveToFirst()) {
                long id = c.getLong(0);
                if (id > 0) return Uri.withAppendedPath(collection, String.valueOf(id));
            }
        } finally {
            if (c != null) c.close();
        }

        // 2) 从已安装 APK 复制到下载目录
        String src = a.getApplicationInfo().sourceDir;
        if (src == null || src.length() == 0) throw new IllegalStateException("找不到已安装的安装包");
        byte[] bytes = readFile(new File(src));
        if (bytes.length == 0) throw new IllegalStateException("安装包是空的");

        ContentValues cv = new ContentValues();
        cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        cv.put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive");
        cv.put(MediaStore.MediaColumns.RELATIVE_PATH, rel);
        cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = a.getContentResolver().insert(collection, cv);
        if (uri == null) throw new IllegalStateException("无法在下载目录创建文件");
        OutputStream os = a.getContentResolver().openOutputStream(uri);
        if (os == null) throw new IllegalStateException("无法写入下载目录");
        try {
            os.write(bytes);
        } finally {
            os.close();
        }
        cv.clear();
        cv.put(MediaStore.MediaColumns.IS_PENDING, 0);
        a.getContentResolver().update(uri, cv, null, null);
        return uri;
    }

    /** 整个文件读进内存（APK 约几百 KB，直接读没问题；>64MB 视为异常，防手滑） */
    private static byte[] readFile(File f) throws Exception {
        if (f == null || !f.isFile()) throw new IllegalStateException("安装包不存在");
        long len = f.length();
        if (len <= 0 || len > 64L * 1024 * 1024) throw new IllegalStateException("安装包大小异常");
        FileInputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[(int) len];
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n < 0) break;
                off += n;
            }
            if (off == buf.length) return buf;
            byte[] cut = new byte[off];
            System.arraycopy(buf, 0, cut, 0, off);
            return cut;
        } finally {
            try {
                in.close();
            } catch (Exception ignored) {
                // 读完就关
            }
        }
    }

    private static String detail(Throwable t) {
        if (t == null) return "unknown";
        String m = t.getMessage();
        if (m == null || m.length() == 0) m = t.getClass().getSimpleName();
        return m;
    }

    private static void toast(Activity a, String msg) {
        try {
            Toast.makeText(a, msg, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
            // 界面没了就算了
        }
    }
}
