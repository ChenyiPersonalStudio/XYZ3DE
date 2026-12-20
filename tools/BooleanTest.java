import cn.cyps.xyz3d.editor.BooleanMesh;
import cn.cyps.xyz3d.engine.MeshData;

import java.util.HashMap;

/**
 * BooleanMesh（体素 SDF + Marching Cubes 布尔运算）的纯 JVM 测试。
 *
 * 布尔运算是纯数学，不依赖 android，所以能在桌面上直接跑断言。
 * 覆盖 4 组：并集、差集、交集、边界情况（空网格/分辨率 0/未知运算/null）。
 * 体积用有向体积和 / 6 粗判（体素离散本来就有误差，容差放宽到 ±0.1）。
 * 逐条打印 PASS/FAIL，末尾打印合计，有失败就 exit(1)。
 */
public final class BooleanTest {

    /** 分辨率 40：96³ 以内够快，体积误差也在容差内 */
    private static final int RES = 40;

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · 布尔运算测试 ==");
        try {
            testUnion();
        } catch (Throwable t) {
            failGroup("第 1 组 并集", t);
        }
        try {
            testSubtract();
        } catch (Throwable t) {
            failGroup("第 2 组 差集", t);
        }
        try {
            testIntersect();
        } catch (Throwable t) {
            failGroup("第 3 组 交集", t);
        }
        try {
            testDegenerate();
        } catch (Throwable t) {
            failGroup("第 4 组 边界情况", t);
        }
        System.out.println();
        System.out.println("PASS " + passed + " / FAIL " + failed);
        if (failed > 0) System.exit(1);
    }

    /* ------------------------------------------------------------ 第 1 组 */

    private static void testUnion() {
        MeshData a = makeCube(0f, 0f, 0f);
        MeshData b = makeCube(0.5f, 0f, 0f);
        MeshData r = BooleanMesh.apply(a, b, BooleanMesh.UNION, RES);
        double volume = Math.abs(signedVolume(r));
        check("1 并集非空", r.triangleCount() > 0, "tri=" + r.triangleCount());
        check("1 并集顶点数合理", r.vertexCount() > 0 && r.vertexCount() <= 65535, "vert=" + r.vertexCount());
        check("1 并集封闭（每条边恰好 2 个三角形）", closedManifold(r));
        check("1 并集索引全部有效", indicesValid(r));
        check("1 并集没有退化三角形", noDegenerate(r));
        check("1 并集绕序朝外（有向体积为正）", signedVolume(r) > 0.0, "volume=" + signedVolume(r));
        check("1 并集体积在 1~2 之间", volume > 1.0 && volume < 2.0, "volume=" + volume);
        check("1 并集体积约 1.5", Math.abs(volume - 1.5) < 0.1, "volume=" + volume);
        float[] bounds = r.bounds();
        near("1 并集 x 范围 0~1.5", bounds[0], 0f, 0.1f);
        near("1 并集 x 最大值约 1.5", bounds[3], 1.5f, 0.1f);
        near("1 并集 y 范围 0~1", bounds[1], 0f, 0.1f);
        near("1 并集 y 最大值约 1", bounds[4], 1f, 0.1f);
    }

    /* ------------------------------------------------------------ 第 2 组 */

    private static void testSubtract() {
        MeshData a = makeCube(0f, 0f, 0f);
        MeshData b = makeCube(0.5f, 0f, 0f);
        MeshData r = BooleanMesh.apply(a, b, BooleanMesh.SUBTRACT, RES);
        double volume = Math.abs(signedVolume(r));
        check("2 差集非空", r.triangleCount() > 0, "tri=" + r.triangleCount());
        check("2 差集封闭（每条边恰好 2 个三角形）", closedManifold(r));
        check("2 差集索引全部有效", indicesValid(r));
        check("2 差集没有退化三角形", noDegenerate(r));
        check("2 差集体积约 0.5", Math.abs(volume - 0.5) < 0.1, "volume=" + volume);
        float[] bounds = r.bounds();
        near("2 差集 x 范围 0~0.5", bounds[0], 0f, 0.1f);
        near("2 差集 x 最大值约 0.5", bounds[3], 0.5f, 0.1f);

        // b 完全在 a 内部：a 减 b 应在内部挖出一个空腔（两层封闭壳）
        MeshData inner = makeBox(0.25f, 0.25f, 0.25f, 0.5f); // 边长 0.5，体积 0.125，完全在 a 内
        MeshData cavity = BooleanMesh.apply(a, inner, BooleanMesh.SUBTRACT, 32);
        double cavityVolume = Math.abs(signedVolume(cavity));
        check("2 内部空腔差集封闭", closedManifold(cavity));
        check("2 内部空腔差集体积约 0.875", Math.abs(cavityVolume - 0.875) < 0.1,
                "volume=" + cavityVolume);

        // b 完全在别处：a 减 b 应该约等于 a 本身
        MeshData far = makeCube(2f, 0f, 0f);
        MeshData keep = BooleanMesh.apply(a, far, BooleanMesh.SUBTRACT, 32);
        double keepVolume = Math.abs(signedVolume(keep));
        check("2 不相交的差集封闭", closedManifold(keep));
        check("2 不相交的差集体积约 1", Math.abs(keepVolume - 1.0) < 0.1, "volume=" + keepVolume);
    }

    /* ------------------------------------------------------------ 第 3 组 */

    private static void testIntersect() {
        MeshData a = makeCube(0f, 0f, 0f);
        MeshData b = makeCube(0.5f, 0f, 0f);
        MeshData r = BooleanMesh.apply(a, b, BooleanMesh.INTERSECT, RES);
        double volume = Math.abs(signedVolume(r));
        check("3 交集非空", r.triangleCount() > 0, "tri=" + r.triangleCount());
        check("3 交集封闭（每条边恰好 2 个三角形）", closedManifold(r));
        check("3 交集索引全部有效", indicesValid(r));
        check("3 交集没有退化三角形", noDegenerate(r));
        check("3 交集体积约 0.5", Math.abs(volume - 0.5) < 0.1, "volume=" + volume);
        float[] bounds = r.bounds();
        near("3 交集 x 范围 0.5~1", bounds[0], 0.5f, 0.1f);
        near("3 交集 x 最大值约 1", bounds[3], 1f, 0.1f);

        // 错位更多一点（三轴都错开）的并集也应封闭且体积在 1~2
        MeshData c = makeCube(0.6f, 0.3f, 0.2f);
        MeshData u = BooleanMesh.apply(a, c, BooleanMesh.UNION, 32);
        double uv = Math.abs(signedVolume(u));
        check("3 三轴错位并集封闭", closedManifold(u));
        check("3 三轴错位并集体积在 1~2 之间", uv > 1.0 && uv < 2.0, "volume=" + uv);

        // 两个不相交的立方体求交：结果为空
        MeshData emptyIntersect = BooleanMesh.apply(a, makeCube(3f, 0f, 0f), BooleanMesh.INTERSECT, 32);
        check("3 不相交的交集为空", emptyIntersect.triangleCount() == 0,
                "tri=" + emptyIntersect.triangleCount());
    }

    /* ------------------------------------------------------------ 第 4 组 */

    private static void testDegenerate() {
        MeshData cube = makeCube(0f, 0f, 0f);

        MeshData emptyResult = BooleanMesh.apply(MeshData.empty(), cube, BooleanMesh.UNION, 32);
        check("4 空网格参与运算返回空网格", emptyResult.triangleCount() == 0);
        MeshData emptyBoth = BooleanMesh.apply(MeshData.empty(), MeshData.empty(), BooleanMesh.UNION, 32);
        check("4 两个空网格返回空网格", emptyBoth.triangleCount() == 0);

        String res0 = iaeMessage(cube, cube, BooleanMesh.UNION, 0, false);
        check("4 分辨率 0 抛中文 IAE", res0 != null && res0.length() > 0, "msg=" + res0);
        check("4 分辨率 0 的提示提到分辨率", res0 != null && res0.contains("分辨率"), "msg=" + res0);
        String resNeg = iaeMessage(cube, cube, BooleanMesh.SUBTRACT, -5, false);
        check("4 负分辨率抛中文 IAE", resNeg != null && resNeg.length() > 0, "msg=" + resNeg);

        String badOp = iaeMessage(cube, cube, 99, 32, false);
        check("4 未知运算类型抛中文 IAE", badOp != null && badOp.length() > 0, "msg=" + badOp);
        check("4 未知运算类型的提示带类型名", badOp != null && badOp.contains("99"), "msg=" + badOp);

        String nullA = iaeMessage(null, cube, BooleanMesh.UNION, 32, false);
        check("4 null 网格抛中文 IAE", nullA != null && nullA.length() > 0, "msg=" + nullA);

        // 分辨率太小自动抬到 32（契约：每轴 32~96）
        MeshData low = BooleanMesh.apply(cube, makeCube(0.5f, 0f, 0f), BooleanMesh.UNION, 8);
        check("4 分辨率 8 自动抬到 32 仍能算", low.triangleCount() > 0, "tri=" + low.triangleCount());
        check("4 分辨率 8 的结果封闭", closedManifold(low));

        // 契约允许的最大分辨率 96：依然封闭、体积正确（约 1 秒，验证 96³ 上限可用）
        MeshData high = BooleanMesh.apply(makeCube(0f, 0f, 0f), makeCube(0.5f, 0f, 0f),
                BooleanMesh.UNION, 96);
        double highVolume = Math.abs(signedVolume(high));
        check("4 分辨率 96 的并集封闭", closedManifold(high));
        check("4 分辨率 96 的并集体积约 1.5", Math.abs(highVolume - 1.5) < 0.1,
                "volume=" + highVolume);

        // 两个完全相同的立方体：并集≈1、交集≈1、差集≈空
        MeshData same = makeCube(0f, 0f, 0f);
        double sameUnion = Math.abs(signedVolume(
                BooleanMesh.apply(cube, same, BooleanMesh.UNION, 32)));
        check("4 相同立方体并集体积约 1", Math.abs(sameUnion - 1.0) < 0.1, "volume=" + sameUnion);
        MeshData sameDiff = BooleanMesh.apply(cube, same, BooleanMesh.SUBTRACT, 32);
        check("4 相同立方体差集接近空", Math.abs(signedVolume(sameDiff)) < 0.1,
                "volume=" + Math.abs(signedVolume(sameDiff)));
    }

    /* ------------------------------------------------------------ 测试工具 */

    /** 单位立方体 [0,1]³ 平移 (dx,dy,dz)。 */
    private static MeshData makeCube(float dx, float dy, float dz) {
        return makeBox(dx, dy, dz, 1f);
    }

    /** 边长 size 的立方体，左下后角在 (dx,dy,dz)，8 顶点 12 三角形，绕序朝外。 */
    private static MeshData makeBox(float dx, float dy, float dz, float size) {
        float[] pos = {
                dx + 0f, dy + 0f, dz + 0f, // 0
                dx + size, dy + 0f, dz + 0f, // 1
                dx + size, dy + size, dz + 0f, // 2
                dx + 0f, dy + size, dz + 0f, // 3
                dx + 0f, dy + 0f, dz + size, // 4
                dx + size, dy + 0f, dz + size, // 5
                dx + size, dy + size, dz + size, // 6
                dx + 0f, dy + size, dz + size, // 7
        };
        short[] tri = {
                0, 3, 2, 0, 2, 1, // -Z
                4, 5, 6, 4, 6, 7, // +Z
                0, 4, 7, 0, 7, 3, // -X
                1, 2, 6, 1, 6, 5, // +X
                0, 1, 5, 0, 5, 4, // -Y
                3, 7, 6, 3, 6, 2, // +Y
        };
        return new MeshData(pos, tri);
    }

    /** 有向体积和 / 6：封闭且绕序朝外时等于实际体积。 */
    private static double signedVolume(MeshData m) {
        double sum = 0.0;
        for (int t = 0; t < m.triangleCount(); t++) {
            int o = t * 3;
            int ia = m.tri[o] & 0xFFFF;
            int ib = m.tri[o + 1] & 0xFFFF;
            int ic = m.tri[o + 2] & 0xFFFF;
            double ax = m.pos[ia * 3];
            double ay = m.pos[ia * 3 + 1];
            double az = m.pos[ia * 3 + 2];
            double bx = m.pos[ib * 3];
            double by = m.pos[ib * 3 + 1];
            double bz = m.pos[ib * 3 + 2];
            double cx = m.pos[ic * 3];
            double cy = m.pos[ic * 3 + 1];
            double cz = m.pos[ic * 3 + 2];
            sum += (ax * (by * cz - bz * cy)
                    + ay * (bz * cx - bx * cz)
                    + az * (bx * cy - by * cx)) / 6.0;
        }
        return sum;
    }

    /** 封闭（水密）判据：每条无向边恰好被两个三角形使用。 */
    private static boolean closedManifold(MeshData m) {
        if (m.triangleCount() == 0) return false;
        HashMap<Long, Integer> use = new HashMap<Long, Integer>();
        for (int t = 0; t < m.triangleCount(); t++) {
            int a = m.tri[t * 3] & 0xFFFF;
            int b = m.tri[t * 3 + 1] & 0xFFFF;
            int c = m.tri[t * 3 + 2] & 0xFFFF;
            addEdgeUse(use, a, b);
            addEdgeUse(use, b, c);
            addEdgeUse(use, c, a);
        }
        if (use.isEmpty()) return false;
        for (Integer count : use.values()) {
            if (count.intValue() != 2) return false;
        }
        return true;
    }

    private static void addEdgeUse(HashMap<Long, Integer> use, int a, int b) {
        int lo = a < b ? a : b;
        int hi = a < b ? b : a;
        Long key = Long.valueOf(((long) lo << 32) | (hi & 0xFFFFFFFFL));
        Integer old = use.get(key);
        use.put(key, Integer.valueOf(old == null ? 1 : old.intValue() + 1));
    }

    private static boolean indicesValid(MeshData m) {
        int vc = m.vertexCount();
        for (int t = 0; t < m.triangleCount(); t++) {
            if ((m.tri[t * 3] & 0xFFFF) >= vc) return false;
            if ((m.tri[t * 3 + 1] & 0xFFFF) >= vc) return false;
            if ((m.tri[t * 3 + 2] & 0xFFFF) >= vc) return false;
        }
        return true;
    }

    private static boolean noDegenerate(MeshData m) {
        for (int t = 0; t < m.triangleCount(); t++) {
            int a = m.tri[t * 3] & 0xFFFF;
            int b = m.tri[t * 3 + 1] & 0xFFFF;
            int c = m.tri[t * 3 + 2] & 0xFFFF;
            if (a == b || b == c || a == c) return false;
        }
        return true;
    }

    /** 跑一次 apply，如果抛 IllegalArgumentException 就返回它的 message，否则返回 null。 */
    private static String iaeMessage(MeshData a, MeshData b, int op, int resolution, boolean unused) {
        try {
            BooleanMesh.apply(a, b, op, resolution);
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    private static void check(String what, boolean ok) {
        check(what, ok, "");
    }

    private static void check(String what, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("PASS  " + what);
        } else {
            failed++;
            System.out.println("FAIL  " + what + " [" + detail + "]");
        }
    }

    private static void near(String what, float actual, float expected, float tol) {
        check(what, Math.abs(actual - expected) <= tol, "实际 " + actual + " 期望 " + expected);
    }

    private static void failGroup(String group, Throwable t) {
        failed++;
        System.out.println("FAIL  " + group + " 抛异常: " + t);
        t.printStackTrace();
    }
}
