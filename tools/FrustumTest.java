import cn.cyps.xyz3d.engine.Frustum;
import cn.cyps.xyz3d.engine.Mat4;
import cn.cyps.xyz3d.engine.Vec3;

/**
 * Frustum 的纯 JVM 测试。
 *
 * 视锥剔除出错的后果分两种：剔多了是"物体凭空消失"，剔少了只是白画。
 * 所以这里重点验两件事：该剔的确实剔掉（相机背后、超出远近平面、视野外），
 * 该留的必须留（视锥边缘附近的盒子）。跑法见 V0.8-CONTRACT.md 第四节。
 *
 * 一共 5 组，逐条打印 PASS/FAIL，末尾打印合计，有失败就 exit(1)。
 */
public final class FrustumTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · 视锥剔除测试 ==");
        try {
            testNearOrigin();
        } catch (Throwable t) {
            failGroup("第 1 组 近处盒子", t);
        }
        try {
            testBehindCamera();
        } catch (Throwable t) {
            failGroup("第 2 组 相机背后", t);
        }
        try {
            testTooFar();
        } catch (Throwable t) {
            failGroup("第 3 组 超出远平面", t);
        }
        try {
            testOutsideSide();
        } catch (Throwable t) {
            failGroup("第 4 组 视野外", t);
        }
        try {
            testDegenerate();
        } catch (Throwable t) {
            failGroup("第 5 组 退化输入", t);
        }
        System.out.println();
        System.out.println("PASS " + passed + " / FAIL " + failed);
        if (failed > 0) System.exit(1);
    }

    /** 契约规定的标准透视：fov 50°、aspect 1、near 0.1、far 100。 */
    private static Mat4 standardProj() {
        return Mat4.perspective(50f, 1f, 0.1f, 100f);
    }

    /* ------------------------------------------------------------ 第 1 组 */

    private static void testNearOrigin() {
        Frustum f = Frustum.fromViewProj(standardProj());
        check("1 fromViewProj 返回非 null", f != null);
        // 原点 + 半径 1 的盒子：横跨近平面，保守判定应该算相交
        check("1 原点半径 1 的盒子 → 相交", f.intersectsAabb(new float[] { -1f, -1f, -1f, 1f, 1f, 1f }));
        // 相机正前方 z=-10 的盒子，肯定在视锥里
        check("1 正前方 z=-10 的盒子 → 相交",
                f.intersectsAabb(new float[] { -1f, -1f, -11f, 1f, 1f, -9f }));
        // 完全包住原点的大盒子，也必须算相交
        check("1 包住视锥的大盒子 → 相交",
                f.intersectsAabb(new float[] { -50f, -50f, -50f, 50f, 50f, 50f }));
        // 再补一个完整相机（透视 × lookAt）的场景，防止只测投影矩阵而漏掉视图矩阵
        Mat4 view = Mat4.lookAt(new Vec3(0f, 0f, 5f), new Vec3(0f, 0f, 0f), Vec3.up());
        Frustum camF = Frustum.fromViewProj(standardProj().mul(view));
        check("1 相机前方原点的盒子 → 相交",
                camF.intersectsAabb(new float[] { -1f, -1f, -1f, 1f, 1f, 1f }));
    }

    /* ------------------------------------------------------------ 第 2 组 */

    private static void testBehindCamera() {
        Frustum f = Frustum.fromViewProj(standardProj());
        // 透视矩阵约定相机朝 -Z 看；z=+1000 是相机正后方（view 空间背后）
        check("2 相机背后 z=+1000 的盒子 → 不相交",
                !f.intersectsAabb(new float[] { -1f, -1f, 999f, 1f, 1f, 1001f }));
        // 贴着相机背后的盒子同样要剔掉
        check("2 相机背后 z=+5 的盒子 → 不相交",
                !f.intersectsAabb(new float[] { -1f, -1f, 4f, 1f, 1f, 6f }));
        // 用真实相机的 viewProj 再验一遍：相机在 (0,0,5) 朝 -Z 看，z=20 在背后
        Mat4 view = Mat4.lookAt(new Vec3(0f, 0f, 5f), new Vec3(0f, 0f, 0f), Vec3.up());
        Frustum camF = Frustum.fromViewProj(standardProj().mul(view));
        check("2 真实相机背后（世界 z=20）的盒子 → 不相交",
                !camF.intersectsAabb(new float[] { -1f, -1f, 19f, 1f, 1f, 21f }));
    }

    /* ------------------------------------------------------------ 第 3 组 */

    private static void testTooFar() {
        Frustum f = Frustum.fromViewProj(standardProj());
        // far = 100：z=-500 已经在远平面之外
        check("3 远处 z=-500（超出 far）的盒子 → 不相交",
                !f.intersectsAabb(new float[] { -1f, -1f, -501f, 1f, 1f, -499f }));
        // 刚好远平面外一点点也要剔掉
        check("3 远处 z=-150（超出 far）的盒子 → 不相交",
                !f.intersectsAabb(new float[] { -1f, -1f, -151f, 1f, 1f, -149f }));
        // 远平面内侧的盒子必须留着（保守判定的反向验证）
        check("3 远平面内 z=-90 的盒子 → 相交",
                f.intersectsAabb(new float[] { -1f, -1f, -91f, 1f, 1f, -89f }));
    }

    /* ------------------------------------------------------------ 第 4 组 */

    private static void testOutsideSide() {
        Frustum f = Frustum.fromViewProj(standardProj());
        // 视野右侧很远：x=100 处 50° 视锥在 z=-1 附近半宽不到 1，铁定在视锥外
        check("4 边界外 x=100 的盒子 → 不相交",
                !f.intersectsAabb(new float[] { 99f, -1f, -1f, 101f, 1f, 1f }));
        // 视野上方很远
        check("4 视野上方 y=100 的盒子 → 不相交",
                !f.intersectsAabb(new float[] { -1f, 99f, -10f, 1f, 101f, -9f }));
        // 视野左下方很远
        check("4 视野左下远处的盒子 → 不相交",
                !f.intersectsAabb(new float[] { -101f, -101f, -10f, -99f, -99f, -9f }));
        // 边缘附近但确实压到视锥的盒子不能被误剔（保守性）
        // z=-10 处 50° 视锥半宽约 4.66，盒子 x=4..5 有一部分在里面
        check("4 压住右边缘的盒子 → 相交（不做过度剔除）",
                f.intersectsAabb(new float[] { 4f, -1f, -11f, 5f, 1f, -9f }));
    }

    /* ------------------------------------------------------------ 第 5 组 */

    private static void testDegenerate() {
        Frustum f = Frustum.fromViewProj(standardProj());
        boolean ok = true;
        try {
            f.intersectsAabb(new float[] { 0f, 0f, 0f, 0f, 0f, 0f });
        } catch (Throwable t) {
            ok = false;
        }
        check("5 intersectsAabb({0,0,0,0,0,0}) 不抛异常", ok);

        // 判不了的输入一律保守通过（宁可多画不可漏画），绝不能因为脏数据把物体全剔掉
        check("5 null 包围盒保守通过", f.intersectsAabb(null));
        check("5 长度不足的包围盒保守通过", f.intersectsAabb(new float[] { 0f, 0f, 0f }));
        check("5 NaN 包围盒保守通过",
                f.intersectsAabb(new float[] { Float.NaN, -1f, -1f, 1f, 1f, 1f }));
        check("5 反着给的包围盒也能判（min/max 摆正后不抛异常）",
                !f.intersectsAabb(new float[] { 101f, 1f, 1f, 99f, -1f, -1f }));

        // fromViewProj(null) 退化成"全部通过"，不能 NPE
        Frustum none = Frustum.fromViewProj(null);
        check("5 fromViewProj(null) 不抛异常且全部通过",
                none != null && none.intersectsAabb(new float[] { -1f, -1f, -1f, 1f, 1f, 1f }));

        // 单位矩阵：[-1,1]^3 的标准 NDC 盒，单位立方体应该算相交
        Frustum identity = Frustum.fromViewProj(new Mat4());
        check("5 单位 viewProj 下单位立方体 → 相交",
                identity.intersectsAabb(new float[] { -1f, -1f, -1f, 1f, 1f, 1f }));
        check("5 单位 viewProj 下远处盒子 → 不相交",
                !identity.intersectsAabb(new float[] { 4f, 4f, 4f, 5f, 5f, 5f }));
    }

    /* ------------------------------------------------------------ 测试工具 */

    private static void check(String what, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("PASS  " + what);
        } else {
            failed++;
            System.out.println("FAIL  " + what);
        }
    }

    private static void failGroup(String what, Throwable t) {
        failed++;
        System.out.println("FAIL  " + what + " 抛异常: " + t);
        t.printStackTrace(System.out);
    }
}
