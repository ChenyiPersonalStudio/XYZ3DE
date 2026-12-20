import cn.cyps.xyz3d.engine.Mat4;
import cn.cyps.xyz3d.engine.ShadowCascade;
import cn.cyps.xyz3d.engine.ShadowMap;
import cn.cyps.xyz3d.engine.Vec3;

/**
 * 级联阴影的纯 JVM 测试（不依赖 android / GL，桌面直接跑）。
 *
 * 为什么值得测：级联最容易错在两处 —— 分割距离不单调（画面上会有一圈阴影错位），
 * 光矩阵对不上某级视锥（那一段的阴影直接消失或糊成一片）。这些用肉眼很难定位，
 * 但在数学上都能精确断言。跑法见 V0.9 契约任务 A。
 *
 * 一共 4 组，逐条打印 PASS/FAIL，末尾打印合计，有失败 exit(1)。
 */
public final class CascadeTest {

    /** 和编辑器相机默认参数一致 */
    private static final float CAM_NEAR = 0.1f;
    private static final float CAM_FAR = 200f;
    /** 契约规定第三级远平面 40 世界单位 */
    private static final float SHADOW_FAR = ShadowCascade.SHADOW_FAR;
    /** 光矩阵验证的 NDC 容差 */
    private static final float NDC_LIMIT = 1.05f;
    private static final float EPS = 1e-4f;

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · cascade-shadow 测试 ==");

        try {
            testSplits();
        } catch (Throwable t) {
            failGroup("第 1 组 分割", t);
        }
        try {
            testCascadeLightMatrices();
        } catch (Throwable t) {
            failGroup("第 2 组 级联光矩阵", t);
        }
        try {
            testSliceCornersAndBounds();
        } catch (Throwable t) {
            failGroup("第 3 组 切片角点与包围球", t);
        }
        try {
            testReuseAndDegenerate();
        } catch (Throwable t) {
            failGroup("第 4 组 复用与退化", t);
        }

        System.out.println("----------------------------------------");
        System.out.println("合计: PASS " + passed + " / FAIL " + failed);
        if (failed > 0) {
            System.out.println("有失败用例，退出码 1");
            System.exit(1);
        }
        System.out.println("全部通过");
    }

    /* ---------------------------------------------------------------- 1 分割 */

    private static void testSplits() {
        float[] s = ShadowCascade.splitDepths(CAM_NEAR, SHADOW_FAR, 3);
        check("第 1 组 返回 3 段", s.length == 3);
        check("第 1 组 严格递增", s.length == 3 && s[0] > CAM_NEAR && s[1] > s[0] && s[2] > s[1]);
        check("第 1 组 最后一级覆盖 far", s.length == 3 && Math.abs(s[2] - SHADOW_FAR) < EPS);
        // 契约的三段设计是 0-6 / 6-16 / 16-40，分割公式只要落在附近就算对
        check("第 1 组 第一级约 0-6（实际 " + s[0] + "）", s[0] >= 3f && s[0] <= 9f);
        check("第 1 组 第二级约 6-16（实际 " + s[1] + "）", s[1] >= 10f && s[1] <= 22f);

        float[] one = ShadowCascade.splitDepths(CAM_NEAR, SHADOW_FAR, 1);
        check("第 1 组 1 段时就是 far", one.length == 1 && Math.abs(one[0] - SHADOW_FAR) < EPS);
        float[] two = ShadowCascade.splitDepths(0.5f, 100f, 2);
        check("第 1 组 2 段单调且末段 == far",
                two.length == 2 && two[0] > 0.5f && two[1] > two[0]
                        && Math.abs(two[1] - 100f) < EPS);
        check("第 1 组 count=0 返回空数组", ShadowCascade.splitDepths(0.1f, 40f, 0).length == 0);

        // 非法参数不抛，结果仍然是递增的有限值
        float[] bad = ShadowCascade.splitDepths(-1f, 0f, 3);
        check("第 1 组 非法 near/far 不抛且有限",
                bad.length == 3 && finite(bad[0]) && finite(bad[1]) && finite(bad[2])
                        && bad[2] > bad[0]);
    }

    /* ---------------------------------------------------------------- 2 光矩阵 */

    private static void testCascadeLightMatrices() {
        Mat4 vp = viewProj();
        Mat4 invVP = vp.invert();
        float[] splits = ShadowCascade.splitDepths(CAM_NEAR, SHADOW_FAR, 3);
        Vec3[] dirs = new Vec3[] {
                new Vec3(0.42f, 0.86f, 0.32f).normalize(),
                new Vec3(0f, 1f, 0f),
        };
        String[] dirNames = new String[] { "默认光方向", "正上方光" };

        for (int d = 0; d < dirs.length; d++) {
            for (int i = 0; i < 3; i++) {
                float sliceNear = i == 0 ? CAM_NEAR : splits[i - 1];
                float sliceFar = splits[i];
                Vec3[] corners = ShadowCascade.frustumSliceCorners(invVP, CAM_NEAR, CAM_FAR,
                        sliceNear, sliceFar);
                check("第 2 组 " + dirNames[d] + " 第" + (i + 1) + "级切片有 8 个角点",
                        corners.length == 8);
                boolean allFinite = true;
                for (int k = 0; k < corners.length; k++) {
                    if (corners[k] == null || !finite(corners[k].x) || !finite(corners[k].y)
                            || !finite(corners[k].z)) {
                        allFinite = false;
                    }
                }
                check("第 2 组 " + dirNames[d] + " 第" + (i + 1) + "级角点有限", allFinite);
                float[] b = ShadowCascade.fitBounds(corners);
                // 和渲染器一样放 5% 半径余量
                Mat4 lightVP = ShadowCascade.lightViewProj(dirs[d],
                        new Vec3(b[0], b[1], b[2]), b[3] * 1.05f);
                boolean inRange = true;
                for (int k = 0; k < corners.length; k++) {
                    Vec3 ndc = lightVP.transformPoint(corners[k]);
                    if (!finite(ndc.x) || Math.abs(ndc.x) > NDC_LIMIT
                            || !finite(ndc.y) || Math.abs(ndc.y) > NDC_LIMIT
                            || !finite(ndc.z) || Math.abs(ndc.z) > NDC_LIMIT) {
                        inRange = false;
                    }
                }
                check("第 2 组 " + dirNames[d] + " 第" + (i + 1) + "级 8 角映射进 NDC", inRange);
            }
        }
    }

    /* ---------------------------------------------------------------- 3 切片与包围球 */

    private static void testSliceCornersAndBounds() {
        Mat4 vp = viewProj();
        Mat4 invVP = vp.invert();
        Vec3 eye = new Vec3(0f, 8f, 12f);

        Vec3[] nearCorners = ShadowCascade.frustumSliceCorners(invVP, CAM_NEAR, CAM_FAR,
                CAM_NEAR, 2f);
        Vec3[] farCorners = ShadowCascade.frustumSliceCorners(invVP, CAM_NEAR, CAM_FAR, 30f, SHADOW_FAR);
        float nearMax = 0f;
        float farMin = Float.MAX_VALUE;
        for (int i = 0; i < nearCorners.length; i++) {
            float dn = nearCorners[i].sub(eye).length();
            if (dn > nearMax) nearMax = dn;
            float df = farCorners[i].sub(eye).length();
            if (df < farMin) farMin = df;
        }
        check("第 3 组 近切片角点比远切片角点更靠近相机（近 " + nearMax + " < 远 " + farMin + "）",
                nearMax < farMin);

        float[] b = ShadowCascade.fitBounds(nearCorners);
        boolean contains = true;
        for (int i = 0; i < nearCorners.length; i++) {
            if (nearCorners[i].sub(new Vec3(b[0], b[1], b[2])).length() > b[3] + EPS) {
                contains = false;
            }
        }
        check("第 3 组 包围球包含全部切片角点", contains);
        check("第 3 组 包围球半径为正", b[3] > 0f);

        float[] empty = ShadowCascade.fitBounds(null);
        check("第 3 组 空点集不抛且返回 4 个值", empty.length == 4 && empty[3] > 0f);
        float[] one = ShadowCascade.fitBounds(new Vec3[] { new Vec3(1f, 2f, 3f) });
        check("第 3 组 单点不抛且半径 > 0",
                one.length == 4 && Math.abs(one[0] - 1f) < EPS && one[3] > 0f);
    }

    /* ---------------------------------------------------------------- 4 复用与退化 */

    private static void testReuseAndDegenerate() {
        Vec3 dir = new Vec3(0.42f, 0.86f, 0.32f).normalize();
        Vec3 center = new Vec3(1f, 2f, 3f);
        Mat4 a = ShadowCascade.lightViewProj(dir, center, 5f);
        Mat4 b = ShadowMap.computeLightViewProj(dir, center, 5f);
        check("第 4 组 lightViewProj 与 ShadowMap 的矩阵一致", sameMatrix(a, b));

        Mat4 zeroRadius = ShadowCascade.lightViewProj(new Vec3(0f, 1f, 0f), Vec3.zero(), 0f);
        check("第 4 组 radius=0 不抛且矩阵有限", finite(zeroRadius));
        Mat4 nulls = ShadowCascade.lightViewProj(null, null, -3f);
        check("第 4 组 null 参数/负半径不抛且矩阵有限", finite(nulls));
    }

    /* ---------------------------------------------------------------- 工具 */

    private static Mat4 viewProj() {
        Mat4 proj = Mat4.perspective(50f, 0.6f, CAM_NEAR, CAM_FAR);
        Mat4 view = Mat4.lookAt(new Vec3(0f, 8f, 12f), new Vec3(0f, 0.6f, 0f), Vec3.up());
        return proj.mul(view);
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

    private static boolean sameMatrix(Mat4 x, Mat4 y) {
        if (x == null || y == null) return false;
        for (int i = 0; i < 16; i++) {
            if (Math.abs(x.m[i] - y.m[i]) > 1e-5f) return false;
        }
        return true;
    }

    private static boolean finite(float v) {
        return !Float.isNaN(v) && !Float.isInfinite(v);
    }

    private static boolean finite(Mat4 m) {
        for (int i = 0; i < 16; i++) {
            if (!finite(m.m[i])) return false;
        }
        return true;
    }
}
