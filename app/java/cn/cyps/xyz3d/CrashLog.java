package cn.cyps.xyz3d;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 闪退记录器。
 *
 * 为什么需要：这个 App 是"纯手写 + 手机端编译"，开发者没有真机调试通道，
 * 用户看到"应用已停止运行"时拿不到任何堆栈，等于两眼一抹黑。
 * 这里把未捕获异常的堆栈写进 SharedPreferences，下次启动时弹出来，还能一键复制发回来。
 *
 * 只做记录和展示，不吞异常：记完照样交给系统原本的 handler，崩溃行为不变。
 */
public final class CrashLog {

    private static final String PREF = "crash-log";
    private static final String KEY = "last";
    /** 堆栈最多记这么多行，再多就是框架内部循环，没用 */
    private static final int MAX_FRAMES = 25;

    private CrashLog() {}

    /** 在 Activity.onCreate 里调用（重复调用也只是多套一层转发，不会丢信息） */
    public static void install(final Context app) {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    save(app, e);
                } catch (Throwable ignored) {
                    // 记录本身失败也不能影响系统处理崩溃
                }
                if (prev != null) prev.uncaughtException(t, e);
            }
        });
    }

    private static void save(Context app, Throwable e) {
        StringBuilder sb = new StringBuilder();
        sb.append(e.getClass().getName());
        if (e.getMessage() != null) sb.append(": ").append(e.getMessage());
        sb.append('\n');
        StackTraceElement[] st = e.getStackTrace();
        for (int i = 0; i < st.length && i < MAX_FRAMES; i++) {
            sb.append("  at ").append(st[i].toString()).append('\n');
        }
        Throwable cause = e.getCause();
        if (cause != null && cause != e) {
            sb.append("caused by: ").append(cause.getClass().getName());
            if (cause.getMessage() != null) sb.append(": ").append(cause.getMessage());
            sb.append('\n');
        }
        SharedPreferences p = app.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        p.edit().putString(KEY, sb.toString()).commit();
    }

    /** 有记录就弹出来，读完就删（不反复打扰） */
    public static void showIfAny(final Activity a) {
        final String text;
        try {
            SharedPreferences p = a.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            text = p.getString(KEY, null);
            if (text == null) return;
            p.edit().remove(KEY).commit();
        } catch (Throwable t) {
            return;
        }
        try {
            TextView tv = new TextView(a);
            tv.setText(text);
            tv.setTextSize(10.5f);
            tv.setTypeface(Typeface.MONOSPACE);
            tv.setTextIsSelectable(true);
            tv.setPadding(28, 20, 28, 20);
            ScrollView sv = new ScrollView(a);
            sv.addView(tv, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            new AlertDialog.Builder(a)
                    .setTitle("上次闪退了")
                    .setMessage("下面是崩溃堆栈。点「复制」把它发给开发者，比只说\"闪退了\"有用得多。")
                    .setView(sv)
                    .setPositiveButton("复制", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int which) {
                            try {
                                ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
                                if (cm != null) {
                                    cm.setPrimaryClip(ClipData.newPlainText("xyz3d-crash", text));
                                    Toast.makeText(a, "已复制", Toast.LENGTH_SHORT).show();
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    })
                    .setNegativeButton("关掉", null)
                    .show();
        } catch (Throwable ignored) {
            // 连崩溃提示都弹不出来就算了，别让它变成第二次崩溃
        }
    }
}
