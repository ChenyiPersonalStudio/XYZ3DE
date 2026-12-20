import cn.cyps.xyz3d.engine.Mat4;
import cn.cyps.xyz3d.engine.ShadowMap;
import cn.cyps.xyz3d.engine.Vec3;

/**
 * ShadowMap 光照矩阵 + Mat4.ortho 的纯 JVM 测试（不依赖 android / GL，桌面直接跑）。
 *
 * 为什么值得单独测：阴影错一步的表现是"地面黑一圈 / 影子歪到别处 / 全在黑里"，
 * 在手机上靠肉眼根本对不出是矩阵符号错还是 bias 错。这里把数学先钉死：
 * 光相机视野里的点必须落在 NDC 立方体附近，正交投影的 8 个角必须投到 NDC 的 8 个角。
 *
 * 一共 4 组，逐条打印 PASS/FAIL，末尾打印合计，有失败 exit(1)。
 */
public final class ShadowMathTest {

    /** 契约给的 NDC 容差：光相机视野里的点允许略微出界（采样/浮点误差），但不能离谱 */
    private static final float NDC_LIMIT = 1.05f;
    private static final float EPS = 1e-4f;

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · shadow-math 测试 ==");

        Mat4 defaultMat = null;
        try {
            defaultMat = testLightMatrix(new Vec3(0.42f, 0.86f, 0.32f).normalize(),
                    "第 1 组 默认光方向 (0.42,0.86,0.32)");
        } catch (Throwable t) {
            failGroup("第 1 组 默认光方向", t);
        }

        Mat4 upMat = null;
        try {
            upMat = testLightMatrix(new Vec3(0f, 1f, 0f), "第 2 组 光从正上方 (0,1,0)");
            check("第 2 组 换光方向后矩阵确实不同", defaultMat != null && !sameMatrix(defaultMat, upMat));
        } catch (Throwable t) {
            failGroup("第 2 组 光从正上方", t);
        }

        try {
            testOrtho();
        } catch (Throwable t) {
            failGroup("第 3 组 Mat4.ortho", t);
        }

        try {
            testDegenerateRadius();
        } catch (Throwable t) {
            failGroup("第 4 组 退化半径", t);
        }

        System.out.println("----------------------------------------");
        System.out.println("合计: PASS " + passed + " / FAIL " + failed);
        if (failed > 0) {
            System.out.println("有失败用例，退出码 1");
            System.exit(1);
        }
        System.out.println("全部通过");
    }

    /**
     * 契约第 1/2 条的公共部分：center 和 center ± 坐标轴方向 radius 的点，
     * 经光矩阵变换后 NDC 的 x/y/z 都落在 [-1.05, 1.05]。
     */
    private static Mat4 testLightMatrix(Vec3 lightDir, String group) {
        Vec3 center = Vec3.zero();
        float radius = 5f;
        Mat4 m = ShadowMap.computeLightViewProj(lightDir, center, radius);
        checkNdc(group + " 球心", m, center);

        Vec3[] axes = new Vec3[] {
                new Vec3(1f, 0f, 0f), new Vec3(-1f, 0f, 0f),
                new Vec3(0f, 1f, 0f), new Vec3(0f, -1f, 0f),
                new Vec3(0f, 0f, 1f), new Vec3(0f, 0f, -1f),
        };
        String[] names = new String[] { "+X", "-X", "+Y", "-Y", "+Z", "-Z" };
        for (int i = 0; i < axes.length; i++) {
            checkNdc(group + " 球心" + names[i] + "*radius", m, center.add(axes[i].mul(radius)));
        }
        return m;
    }

    /** 契约第 3 条：正交盒的近-左下角投到 (-1,-1,-1)，远-右上角投到 (1,1,1)，盒中心投到原点 */
    private static void testOrtho() {
        float l = -2f, r = 3f, b = -4f, t = 5f, n = 0.5f, f = 10f;
        Mat4 m = Mat4.ortho(l, r, b, t, n, f);
        checkVec("第 3 组 近-左下角 (l,b,n)", m.transformPoint(new Vec3(l, b, n)), -1f, -1f, -1f);
        checkVec("第 3 组 远-右上角 (r,t,f)", m.transformPoint(new Vec3(r, t, f)), 1f, 1f, 1f);
        checkVec("第 3 组 盒中心", m.transformPoint(new Vec3((l + r) * 0.5f, (b + t) * 0.5f, (n + f) * 0.5f)),
                0f, 0f, 0f);
    }

    /** 契约第 4 条：radius = 0 不抛异常（内部夹到最小 0.5），矩阵不能有 NaN/Inf */
    private static void testDegenerateRadius() {
        Mat4 m = ShadowMap.computeLightViewProj(new Vec3(0f, 1f, 0f), Vec3.zero(), 0f);
        check("第 4 组 radius=0 不抛异常且矩阵有限", finite(m));
        checkNdc("第 4 组 radius=0（夹到 0.5）的球心", m, Vec3.zero());

        Mat4 neg = ShadowMap.computeLightViewProj(new Vec3(0.42f, 0.86f, 0.32f).normalize(),
                new Vec3(1f, 2f, 3f), -4f);
        check("第 4 组 负半径也不抛异常且矩阵有限", finite(neg));
    }

    /* ---------------------------------------------------------------- 断言 */

    private static void checkNdc(String what, Mat4 m, Vec3 p) {
        Vec3 ndc = m.transformPoint(p);
        boolean ok = finite(ndc.x) && finite(ndc.y) && finite(ndc.z)
                && Math.abs(ndc.x) <= NDC_LIMIT
                && Math.abs(ndc.y) <= NDC_LIMIT
                && Math.abs(ndc.z) <= NDC_LIMIT;
        if (ok) {
            passed++;
            System.out.println("  PASS " + what);
        } else {
            failed++;
            System.out.println("  FAIL " + what + " -> ndc=" + ndc
                    + "（要求 |x|,|y|,|z| <= " + NDC_LIMIT + "）");
        }
    }

    private static void checkVec(String what, Vec3 got, float ex, float ey, float ez) {
        boolean ok = Math.abs(got.x - ex) <= EPS
                && Math.abs(got.y - ey) <= EPS
                && Math.abs(got.z - ez) <= EPS;
        if (ok) {
            passed++;
            System.out.println("  PASS " + what + " -> " + got);
        } else {
            failed++;
            System.out.println("  FAIL " + what + " -> " + got
                    + "（期望 (" + ex + ", " + ey + ", " + ez + ")）");
        }
    }

    private static void check(String what, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  PASS " + what);
        } else {
            failed++;
            System.out.println("  FAIL " + what);
        }
    }

    private static void failGroup(String group, Throwable t) {
        failed++;
        System.out.println("  FAIL " + group + " 抛异常: " + t);
        t.printStackTrace(System.out);
    }

    private static boolean sameMatrix(Mat4 a, Mat4 b) {
        if (a == null || b == null) return false;
        for (int i = 0; i < 16; i++) {
            if (Math.abs(a.m[i] - b.m[i]) > 1e-5f) return false;
        }
        return true;
    }

    private static boolean finite(Mat4 m) {
        for (int i = 0; i < 16; i++) {
            if (!finite(m.m[i])) return false;
        }
        return true;
    }

    private static boolean finite(float v) {
        return !Float.isNaN(v) && !Float.isInfinite(v);
    }
}
