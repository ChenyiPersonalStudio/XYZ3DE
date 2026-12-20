package cn.cyps.xyz3d;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.pm.ConfigurationInfo;
import android.content.res.Configuration;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.Log;

/**
 * 启动时检测设备是否达到最低要求，不达标就弹警告。
 *
 * 检测项（数值定义在 DeviceLimits 里）：
 *   硬性：Android 7.0 / OpenGL ES 3.0 —— 不满足时渲染管线根本跑不起来
 *   建议：屏幕宽度 / 堆内存 —— 只写进弹窗，不拦
 *
 * 为什么要做这个：这个 App 是"纯手写 OpenGL ES 3.0"，在只支持 2.0 的设备上
 * 不会优雅降级，而是黑屏或建上下文失败。与其让用户对着黑屏猜，不如启动就说清楚。
 * 检测本身失败（拿不到系统服务）时按"支持"处理，绝不因为检测把 App 拦死。
 */
public final class DeviceCheck {

    private static final String TAG = "xyz3d";

    private DeviceCheck() {}

    /** 一次检测的结果（全部字段都可能是 -1/0/未知，表示系统没告诉我们） */
    public static final class Report {
        public int api;
        public int glEs;
        public int memoryMb;
        public int widthDp;
        public int heightDp;
        public String device = "未知设备";
        public String android = "未知版本";
        public String[] problems = new String[0];
        public String[] suggestions = new String[0];

        public boolean supported() {
            return problems == null || problems.length == 0;
        }
    }

    public static Report check(Context c) {
        Report r = new Report();
        r.api = Build.VERSION.SDK_INT;
        r.android = DeviceLimits.apiName(r.api) + "（API " + r.api + "）";
        try {
            String m = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER;
            String model = Build.MODEL == null ? "" : Build.MODEL;
            String name = (m + " " + model).trim();
            if (name.length() > 0) r.device = name;
        } catch (Throwable ignored) {
            // 个别 ROM 的 Build 字段可能为空，保留"未知设备"
        }

        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ConfigurationInfo ci = am.getDeviceConfigurationInfo();
                if (ci != null) r.glEs = ci.reqGlEsVersion;
                r.memoryMb = am.getMemoryClass();
            }
        } catch (Throwable ignored) {
            // 拿不到就按 0 处理，后面按"满足"放行
        }

        try {
            Configuration cfg = c.getResources().getConfiguration();
            r.widthDp = cfg.screenWidthDp;
            r.heightDp = cfg.screenHeightDp;
            if (r.widthDp <= 0) {
                DisplayMetrics dm = c.getResources().getDisplayMetrics();
                if (dm.density > 0f) r.widthDp = Math.round(dm.widthPixels / dm.density);
                if (r.heightDp <= 0 && dm.density > 0f) r.heightDp = Math.round(dm.heightPixels / dm.density);
            }
        } catch (Throwable ignored) {
            // 同上
        }

        // glEs 拿不到（<=0）时不当作不满足：宁可放行也不要误伤
        int gl = r.glEs > 0 ? r.glEs : DeviceLimits.MIN_GL_ES;
        r.problems = DeviceLimits.problems(r.api, gl);
        r.suggestions = DeviceLimits.suggestions(r.widthDp, r.memoryMb);
        return r;
    }

    public static boolean isSupported(Context c) {
        try {
            return check(c).supported();
        } catch (Throwable t) {
            return true;
        }
    }

    /** 不达标就弹一个不可取消的警告；达标时什么都不做 */
    public static void checkAndWarn(final Activity a) {
        final Report r;
        try {
            r = check(a);
        } catch (Throwable t) {
            return;
        }
        try {
            Log.i(TAG, "设备检测: " + r.device + " / Android " + r.android
                    + " / OpenGL ES " + DeviceLimits.glesName(r.glEs)
                    + " / " + r.widthDp + "dp / 堆 " + r.memoryMb + "MB"
                    + " / 支持=" + r.supported());
        } catch (Throwable ignored) {
            // 日志失败不影响主流程
        }
        if (r.supported()) return;

        try {
            new AlertDialog.Builder(a)
                    .setTitle("设备不满足最低要求")
                    .setMessage(buildMessage(r))
                    .setCancelable(false)
                    .setPositiveButton("退出", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            a.finish();
                        }
                    })
                    .setNegativeButton("仍要打开", null)
                    .show();
        } catch (Throwable t) {
            // 连弹窗都弹不出来就算了，不能因为提示本身把 App 弄崩
            try {
                a.finish();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String buildMessage(Report r) {
        StringBuilder sb = new StringBuilder();
        sb.append("当前设备：").append(r.device).append("\n");
        sb.append("系统：Android ").append(r.android).append("\n");
        sb.append("图形：OpenGL ES ").append(DeviceLimits.glesName(r.glEs)).append("\n");
        sb.append("屏幕：").append(r.widthDp).append(" × ").append(r.heightDp).append(" dp\n");
        sb.append("堆内存：约 ").append(r.memoryMb).append(" MB\n\n");

        sb.append("最低要求：Android 7.0 / OpenGL ES 3.0\n\n");
        sb.append("不满足：\n");
        for (int i = 0; i < r.problems.length; i++) {
            sb.append("· ").append(r.problems[i]).append("\n");
        }
        if (r.suggestions.length > 0) {
            sb.append("\n另外（能跑，但体验会打折）：\n");
            for (int i = 0; i < r.suggestions.length; i++) {
                sb.append("· ").append(r.suggestions[i]).append("\n");
            }
        }
        sb.append("\n这个 App 的 3D 渲染完全依赖 OpenGL ES 3.0，低于要求时大概率黑屏或直接退出。");
        sb.append("选「退出」可以正常关闭；执意继续的话出了问题请把闪退堆栈发回来。");
        return sb.toString();
    }
}
