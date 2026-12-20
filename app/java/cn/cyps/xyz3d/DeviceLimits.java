package cn.cyps.xyz3d;

import java.util.ArrayList;
import java.util.List;

/**
 * 设备最低要求。纯 Java、不依赖 android —— 这样能用桌面 JVM 单元测试，
 * 也不至于把"到底要求什么"散落在各个 Activity 里。
 *
 * 为什么是这两条硬性：
 *   - 渲染管线从头到尾是 OpenGL ES 3.0 写的（VAO、300 es 着色器、阴影 FBO），
 *     2.0 设备连上下文都建不起来，不是"慢一点"而是"根本用不了"；
 *   - Android 7.0 以下安装时就被 minSdk 拦掉了，这里只是兜底（旁路安装的情况）。
 * 内存和屏幕宽度只影响体验（界面挤、导入大模型容易 OOM），所以只作建议，不拦。
 */
public final class DeviceLimits {
    /** 最低系统版本：Android 7.0（API 24），和 AndroidManifest 的 minSdkVersion 一致 */
    public static final int MIN_API = 24;
    /** 最低图形能力：OpenGL ES 3.0（0x30000 是 3.0，3.1/3.2 依次 +1/+2） */
    public static final int MIN_GL_ES = 0x30000;
    /** 建议的最小堆内存（MB）：低于这个值导入大模型容易 OOM */
    public static final int SUGGEST_MEMORY_MB = 128;
    /** 建议的最小屏幕宽度（dp）：窄于此界面会挤，但功能不缺 */
    public static final int SUGGEST_WIDTH_DP = 320;
    /** 平板分栏的门槛（和 EditorActivity.isWideScreen 保持一致） */
    public static final int TABLET_WIDTH_DP = 600;

    private DeviceLimits() {}

    /** 硬性条件是否满足 */
    public static boolean supported(int api, int glEsVersion) {
        return api >= MIN_API && glEsVersion >= MIN_GL_ES;
    }

    /** 硬性不满足项；空数组表示满足 */
    public static String[] problems(int api, int glEsVersion) {
        List<String> list = new ArrayList<String>();
        if (api < MIN_API) {
            list.add("系统是 Android " + apiName(api) + "（API " + api + "），最低要求 Android 7.0（API 24）");
        }
        if (glEsVersion < MIN_GL_ES) {
            list.add("图形能力只有 OpenGL ES " + glesName(glEsVersion) + "，最低要求 OpenGL ES 3.0");
        }
        return list.toArray(new String[list.size()]);
    }

    /** 建议项：能跑，但体验会打折。空数组表示没有建议 */
    public static String[] suggestions(int widthDp, int memoryClassMb) {
        List<String> list = new ArrayList<String>();
        if (widthDp > 0 && widthDp < SUGGEST_WIDTH_DP) {
            list.add("屏幕宽度约 " + widthDp + "dp，建议 320dp 以上，否则界面会比较挤");
        }
        if (memoryClassMb > 0 && memoryClassMb < SUGGEST_MEMORY_MB) {
            list.add("可用堆内存约 " + memoryClassMb + "MB，建议 128MB 以上，导入大模型可能失败");
        }
        return list.toArray(new String[list.size()]);
    }

    /** 0x30002 -> "3.2"；拿不到（<=0）返回"未知" */
    public static String glesName(int version) {
        if (version <= 0) return "未知";
        return (version >> 16) + "." + (version & 0xFFFF);
    }

    /** 常见 API 等级 -> Android 版本名，认不出来的直接给 API 号 */
    public static String apiName(int api) {
        switch (api) {
            case 21: return "5.0";
            case 22: return "5.1";
            case 23: return "6.0";
            case 24: return "7.0";
            case 25: return "7.1";
            case 26: return "8.0";
            case 27: return "8.1";
            case 28: return "9";
            case 29: return "10";
            case 30: return "11";
            case 31: return "12";
            case 32: return "12L";
            case 33: return "13";
            case 34: return "14";
            case 35: return "15";
            default: return "API " + api;
        }
    }
}
