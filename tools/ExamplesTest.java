import cn.cyps.xyz3d.editor.Examples;
import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;

import java.util.HashMap;

/**
 * Examples 的纯 JVM 测试。
 *
 * 示例工程是"产品功能"：新用户第一个看到的东西，长歪了/不封闭最伤体验。
 * 这里验三件事：菜单下标和名字对得上、三个网格都非空且封闭（每条无向边 2 次）、
 * 包围盒和法线方向合理（底面在 y=0、有向体积为正说明绕序朝外，不然渲染出来发黑）。
 * 跑法见 V0.9-CONTRACT.md 任务 C。
 *
 * 一共 5 组，逐条打印 PASS/FAIL，末尾打印合计，有失败就 exit(1)。
 */
public final class ExamplesTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · 内置示例测试 ==");
        try {
            testCountAndName();
        } catch (Throwable t) {
            failGroup("第 1 组 COUNT / name", t);
        }
        try {
            testStairs();
        } catch (Throwable t) {
            failGroup("第 2 组 台阶", t);
        }
        try {
            testLShape();
        } catch (Throwable t) {
            failGroup("第 3 组 L 形挤出", t);
        }
        try {
            testVase();
        } catch (Throwable t) {
            failGroup("第 4 组 花瓶", t);
        }
        try {
            testBoundsAndFallback();
        } catch (Throwable t) {
            failGroup("第 5 组 越界与通用检查", t);
        }
        System.out.println();
        System.out.println("PASS " + passed + " / FAIL " + failed);
        if (failed > 0) System.exit(1);
    }

    /* ------------------------------------------------------------ 第 1 组 */

    private static void testCountAndName() {
        check("1 COUNT = 3", Examples.COUNT == 3);
        check("1 name(0) = 台阶", "台阶".equals(Examples.name(0)));
        check("1 name(1) = L 形挤出", "L 形挤出".equals(Examples.name(1)));
        check("1 name(2) = 花瓶", "花瓶".equals(Examples.name(2)));
        // 三个名字不能重复，界面上才好区分
        boolean distinct = true;
        for (int i = 0; i < Examples.COUNT; i++) {
            for (int j = i + 1; j < Examples.COUNT; j++) {
                if (Examples.name(i).equals(Examples.name(j))) distinct = false;
            }
        }
        check("1 三个示例名字互不相同", distinct);
        boolean nonNull = true;
        for (int i = 0; i < Examples.COUNT; i++) {
            if (Examples.name(i) == null || Examples.name(i).length() == 0) nonNull = false;
        }
        check("1 合法下标的名字都非空", nonNull);
    }

    /* ------------------------------------------------------------ 第 2 组 */

    private static void testStairs() {
        MeshData m = Examples.build(0);
        commonChecks("台阶", m);
        float[] b = m.bounds();
        near("2 台阶底面 y = 0", b[1], 0f, 1e-4f);
        near("2 台阶总高 = 0.9", b[4], 0.9f, 1e-4f);
        near("2 台阶总长（x）= 1.2", b[3] - b[0], 1.2f, 1e-4f);
        near("2 台阶进深（z）= 0.8", b[5] - b[2], 0.8f, 1e-4f);
        near("2 台阶在 x 方向居中", b[0] + b[3], 0f, 1e-4f);
        near("2 台阶在 z 方向居中", b[2] + b[5], 0f, 1e-4f);
    }

    /* ------------------------------------------------------------ 第 3 组 */

    private static void testLShape() {
        MeshData m = Examples.build(1);
        commonChecks("L 形挤出", m);
        float[] b = m.bounds();
        near("3 L 形底面 y = 0", b[1], 0f, 1e-5f);
        near("3 L 形高度 = 1", b[4], 1f, 1e-5f);
        near("3 L 形 x 范围 = 1", b[3] - b[0], 1f, 1e-5f);
        near("3 L 形 z 范围 = 1", b[5] - b[2], 1f, 1e-5f);
        // L 形截图：底层是 1×1，少了右上角 0.6×0.6；体积 = 0.64 × 高 1
        near("3 L 形体积 = 0.64", volume(m), 0.64f, 1e-3f);
    }

    /* ------------------------------------------------------------ 第 4 组 */

    private static void testVase() {
        MeshData m = Examples.build(2);
        commonChecks("花瓶", m);
        float[] b = m.bounds();
        near("4 花瓶底面 y = 0", b[1], 0f, 1e-4f);
        near("4 花瓶总高 = 1.16", b[4], 1.16f, 1e-4f);
        near("4 花瓶最大半径 = 0.34（x）", b[3], 0.34f, 1e-4f);
        near("4 花瓶最大半径 = 0.34（z）", b[5], 0.34f, 1e-4f);
        near("4 花瓶左右对称", b[0] + b[3], 0f, 1e-4f);
        // 空心花瓶：有向体积应该明显小于"实心圆柱"（约 π*0.3²*1.16 ≈ 0.33）
        check("4 花瓶是空心的（体积小于 0.2）", volume(m) > 0f && volume(m) < 0.2f);
    }

    /* ------------------------------------------------------------ 第 5 组 */

    private static void testBoundsAndFallback() {
        // 越界：返回空网格，不抛异常
        check("5 build(-1) 返回空网格", isEmpty(Examples.build(-1)));
        check("5 build(COUNT) 返回空网格", isEmpty(Examples.build(Examples.COUNT)));
        check("5 build(999) 返回空网格", isEmpty(Examples.build(999)));
        // name 越界也要有兜底字符串，不能 null（界面直接显示它）
        check("5 name(-1) 有兜底且非 null",
                Examples.name(-1) != null && Examples.name(-1).length() > 0);
        check("5 name(COUNT) 有兜底且非 null",
                Examples.name(Examples.COUNT) != null && Examples.name(Examples.COUNT).length() > 0);

        // 所有示例：非空、封闭、索引合法、坐标有限、体积为正（法线朝外）
        for (int i = 0; i < Examples.COUNT; i++) {
            MeshData m = Examples.build(i);
            String tag = "5 build(" + i + ") ";
            check(tag + "非空", m != null && m.vertexCount() > 0 && m.triangleCount() > 0);
            check(tag + "索引都合法", indicesValid(m));
            check(tag + "坐标都是有限数", allFinite(m));
            check(tag + "封闭流形（每条无向边恰好 2 次）", allEdgesPaired(m));
            check(tag + "体积为正（绕序朝外，渲染不会发黑）", volume(m) > 0f);
            float[] b = m.bounds();
            check(tag + "尺寸在合理范围（0.05~5）", sizeOk(b));
            // 每次 build 都新造一份，不能是同一个共享实例（否则界面改一个动全部）
            check(tag + "每次 build 返回新对象", m != Examples.build(i));
        }
    }

    /* ------------------------------------------------------------ 测试工具 */

    /** 三个示例共用的检查：非空、封闭、索引合法、坐标有限、体积为正、底面 y=0。 */
    private static void commonChecks(String what, MeshData m) {
        check(what + " 非空", m != null && m.vertexCount() > 0 && m.triangleCount() > 0);
        check(what + " 索引都合法", indicesValid(m));
        check(what + " 坐标都是有限数", allFinite(m));
        check(what + " 封闭流形（每条无向边恰好 2 次）", allEdgesPaired(m));
        check(what + " 体积为正（绕序朝外）", volume(m) > 0f);
        check(what + " 三角形数在合理范围（4~5000）",
                m.triangleCount() >= 4 && m.triangleCount() <= 5000);
    }

    private static boolean isEmpty(MeshData m) {
        return m != null && m.vertexCount() == 0 && m.triangleCount() == 0;
    }

    private static boolean sizeOk(float[] b) {
        if (b == null || b.length < 6) return false;
        for (int i = 0; i < 6; i++) {
            if (Float.isNaN(b[i]) || Float.isInfinite(b[i])) return false;
        }
        float sx = b[3] - b[0];
        float sy = b[4] - b[1];
        float sz = b[5] - b[2];
        return sx > 0.05f && sy > 0.05f && sz > 0.05f
                && sx < 5f && sy < 5f && sz < 5f;
    }

    private static boolean indicesValid(MeshData m) {
        for (int i = 0; i < m.tri.length; i++) {
            if ((m.tri[i] & 0xFFFF) >= m.vertexCount()) return false;
        }
        return true;
    }

    private static boolean allFinite(MeshData m) {
        for (int i = 0; i < m.pos.length; i++) {
            if (Float.isNaN(m.pos[i]) || Float.isInfinite(m.pos[i])) return false;
        }
        return true;
    }

    /** 有向体积：sum(dot(a, cross(b,c)))/6。闭合且绕序朝外时为正，数值等于实际体积。 */
    private static float volume(MeshData m) {
        double sum = 0.0;
        for (int t = 0; t < m.triangleCount(); t++) {
            int o = t * 3;
            int ia = m.tri[o] & 0xFFFF;
            int ib = m.tri[o + 1] & 0xFFFF;
            int ic = m.tri[o + 2] & 0xFFFF;
            Vec3 a = m.vertex(ia);
            Vec3 b = m.vertex(ib);
            Vec3 c = m.vertex(ic);
            sum += a.dot(b.cross(c)) / 6.0;
        }
        return (float) sum;
    }

    /** 封闭（水密）判据：每条无向边恰好被 2 个三角形使用。 */
    private static boolean allEdgesPaired(MeshData m) {
        if (m == null || m.triangleCount() == 0) return false;
        HashMap<Long, Integer> use = new HashMap<Long, Integer>();
        for (int t = 0; t < m.triangleCount(); t++) {
            int o = t * 3;
            addEdge(use, m.tri[o] & 0xFFFF, m.tri[o + 1] & 0xFFFF);
            addEdge(use, m.tri[o + 1] & 0xFFFF, m.tri[o + 2] & 0xFFFF);
            addEdge(use, m.tri[o + 2] & 0xFFFF, m.tri[o] & 0xFFFF);
        }
        for (Integer count : use.values()) {
            if (count.intValue() != 2) return false;
        }
        return true;
    }

    private static void addEdge(HashMap<Long, Integer> use, int a, int b) {
        int lo = a < b ? a : b;
        int hi = a < b ? b : a;
        Long key = Long.valueOf(((long) lo << 32) | (hi & 0xFFFFFFFFL));
        Integer count = use.get(key);
        use.put(key, Integer.valueOf(count == null ? 1 : count.intValue() + 1));
    }

    private static void check(String what, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("PASS  " + what);
        } else {
            failed++;
            System.out.println("FAIL  " + what);
        }
    }

    private static void near(String what, float actual, float expected, float tol) {
        if (Math.abs(actual - expected) <= tol) {
            passed++;
            System.out.println("PASS  " + what);
        } else {
            failed++;
            System.out.println("FAIL  " + what + "（实际 " + actual + "，期望 " + expected + " ± " + tol + "）");
        }
    }

    private static void failGroup(String what, Throwable t) {
        failed++;
        System.out.println("FAIL  " + what + " 抛异常: " + t);
        t.printStackTrace(System.out);
    }
}
