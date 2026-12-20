import cn.cyps.xyz3d.DeviceLimits;

public class DeviceLimitsTest {
    static int pass = 0, fail = 0;

    static void check(String name, boolean ok, String detail) {
        if (ok) { pass++; System.out.println("PASS " + name); }
        else { fail++; System.out.println("FAIL " + name + " [" + detail + "]"); }
    }

    public static void main(String[] args) {
        check("API24 + ES3.0 满足", DeviceLimits.supported(24, 0x30000), "");
        check("API23 不满足", !DeviceLimits.supported(23, 0x30000), "");
        check("ES2.0 不满足", !DeviceLimits.supported(34, 0x20000), "");
        check("ES3.2 满足", DeviceLimits.supported(34, 0x30002), "");
        check("ES3.1 满足", DeviceLimits.supported(30, 0x30001), "");

        String[] p = DeviceLimits.problems(23, 0x20000);
        check("两条不满足", p.length == 2, "len=" + p.length);
        check("第一条提 Android", p.length == 2 && p[0].contains("Android"), p.length > 0 ? p[0] : "");
        check("第二条提 OpenGL ES", p.length == 2 && p[1].contains("OpenGL ES"), p.length > 1 ? p[1] : "");

        check("满足时 problems 为空", DeviceLimits.problems(34, 0x30003).length == 0, "");
        String[] s = DeviceLimits.suggestions(240, 64);
        check("窄屏+低内存两条建议", s.length == 2, "len=" + s.length);
        check("屏幕建议提 dp", s.length == 2 && s[0].contains("dp"), "");
        check("内存建议提 MB", s.length == 2 && s[1].contains("MB"), "");
        check("宽屏大内存无建议", DeviceLimits.suggestions(800, 256).length == 0, "");

        check("glesName(0x30000)=3.0", "3.0".equals(DeviceLimits.glesName(0x30000)), DeviceLimits.glesName(0x30000));
        check("glesName(0x30002)=3.2", "3.2".equals(DeviceLimits.glesName(0x30002)), DeviceLimits.glesName(0x30002));
        check("glesName(0)=未知", "未知".equals(DeviceLimits.glesName(0)), DeviceLimits.glesName(0));
        check("apiName(24)=7.0", "7.0".equals(DeviceLimits.apiName(24)), DeviceLimits.apiName(24));
        check("apiName(34)=14", "14".equals(DeviceLimits.apiName(34)), DeviceLimits.apiName(34));
        check("apiName(99) 带 API 号", DeviceLimits.apiName(99).contains("99"), DeviceLimits.apiName(99));

        check("平板门槛 600dp", DeviceLimits.TABLET_WIDTH_DP == 600, "");
        check("最低 API = 24", DeviceLimits.MIN_API == 24, "");
        check("最低 GLES = 3.0", DeviceLimits.MIN_GL_ES == 0x30000, "");

        System.out.println();
        System.out.println(fail == 0 ? ("全部通过: " + pass + " 项") : ("失败 " + fail + " / 通过 " + pass));
        if (fail > 0) System.exit(1);
    }
}
