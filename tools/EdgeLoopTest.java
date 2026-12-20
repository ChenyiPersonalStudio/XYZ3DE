import cn.cyps.xyz3d.editor.EdgeEdit;
import cn.cyps.xyz3d.editor.EdgeLoop;
import cn.cyps.xyz3d.engine.MeshData;

import java.util.HashSet;

/**
 * EdgeLoop 的纯 JVM 测试。
 *
 * 边环选择是纯数学，不依赖 android，所以能在桌面上直接跑断言。
 * 覆盖 3 组：立方体（契约主用例，选一条棱围出所在面的 4 条边）、
 * 圆管（顺直走法绕一整圈）、边界情况（单个三角形/越界/空网格不抛异常）。
 * 逐条打印 PASS/FAIL，末尾打印合计，有失败就 exit(1)。
 */
public final class EdgeLoopTest {

    /** 8 顶点 / 12 三角形的封闭立方体（边长 1，中心在原点）。 */
    private static final float[] CUBE_POS = {
            -0.5f, -0.5f, -0.5f, // 0
             0.5f, -0.5f, -0.5f, // 1
             0.5f,  0.5f, -0.5f, // 2
            -0.5f,  0.5f, -0.5f, // 3
            -0.5f, -0.5f,  0.5f, // 4
             0.5f, -0.5f,  0.5f, // 5
             0.5f,  0.5f,  0.5f, // 6
            -0.5f,  0.5f,  0.5f, // 7
    };

    /** 每面 2 个三角形：-Z/+Z/-X/+X/-Y/+Y。 */
    private static final short[] CUBE_TRI = {
            0, 3, 2, 0, 2, 1, // -Z
            4, 5, 6, 4, 6, 7, // +Z
            0, 4, 7, 0, 7, 3, // -X
            1, 2, 6, 1, 6, 5, // +X
            0, 1, 5, 0, 5, 4, // -Y
            3, 7, 6, 3, 6, 2, // +Y
    };

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · 边环选择测试 ==");
        try {
            testCubeLoop();
        } catch (Throwable t) {
            failGroup("第 1 组 立方体边环", t);
        }
        try {
            testTubeLoop();
        } catch (Throwable t) {
            failGroup("第 2 组 圆管顺直边环", t);
        }
        try {
            testDegenerate();
        } catch (Throwable t) {
            failGroup("第 3 组 边界情况", t);
        }
        System.out.println();
        System.out.println("PASS " + passed + " / FAIL " + failed);
        if (failed > 0) System.exit(1);
    }

    /* ------------------------------------------------------------ 第 1 组 */

    private static void testCubeLoop() {
        MeshData cube = makeCube();
        int[] edges = EdgeEdit.edges(cube);
        check("1 立方体边表 18 条", edges.length / 2 == 18, "edges=" + (edges.length / 2));

        // 不同轴、不同位置的棱，都应该围出 4 条边的一圈（和选中轴无关）
        int[][] picks = new int[][] { { 0, 1 }, { 0, 3 }, { 4, 5 }, { 2, 6 }, { 0, 4 } };
        for (int p = 0; p < picks.length; p++) {
            int ei = edgeIndex(edges, picks[p][0], picks[p][1]);
            check("1 边表里找得到边 (" + picks[p][0] + "," + picks[p][1] + ")", ei >= 0);
            if (ei < 0) continue;
            int[] loop = EdgeLoop.loop(cube, ei);
            check("1 边 (" + picks[p][0] + "," + picks[p][1] + ") 的边环长度 4",
                    loop.length == 4, "len=" + loop.length);
            check("1 边环包含起点边", contains(loop, ei));
            check("1 边环没有重复边", isUnique(loop));
            check("1 边环索引都有效", indicesValid(loop, edges.length / 2));
            check("1 边环连成一圈", isClosedCycle(cube, edges, loop));
            check("1 边环每个端点恰好用两次", verticesUsedTwice(cube, edges, loop));
            check("1 边环围在同一个平面上", sameFacePlane(cube, edges, loop));
        }

        // 12 条棱全扫一遍：每条棱都能围出 4 条边的一圈（不依赖具体是哪条棱）
        int cubeEdgeCount = 0;
        boolean allFour = true;
        boolean allContain = true;
        boolean allClosed = true;
        for (int i = 0; i < edges.length / 2; i++) {
            if (!isCubeEdge(cube, edges, i)) continue;
            cubeEdgeCount++;
            int[] l = EdgeLoop.loop(cube, i);
            if (l.length != 4) allFour = false;
            if (!contains(l, i)) allContain = false;
            if (!isClosedCycle(cube, edges, l)) allClosed = false;
        }
        check("1 立方体 12 条棱都算棱", cubeEdgeCount == 12, "count=" + cubeEdgeCount);
        check("1 每条棱的边环长度都是 4", allFour);
        check("1 每条棱的边环都包含起点边", allContain);
        check("1 每条棱的边环都连成一圈", allClosed);

        // 同一输入调用两次结果一致（返回顺序稳定）
        int ei01 = edgeIndex(edges, 0, 1);
        int[] a = EdgeLoop.loop(cube, ei01);
        int[] b = EdgeLoop.loop(cube, ei01);
        check("1 两次调用结果一致", arraysEqual(a, b));
    }

    /* ------------------------------------------------------------ 第 2 组 */

    private static void testTubeLoop() {
        int segments = 12;
        MeshData tube = makeTube(segments);
        int[] edges = EdgeEdit.edges(tube);
        check("2 圆管边表 48 条", edges.length / 2 == 48, "edges=" + (edges.length / 2));

        // 底圈：0-1 这条边顺直走应该绕回起点，一圈 12 条
        int start = edgeIndex(edges, 0, 1);
        check("2 找得到底圈边 (0,1)", start >= 0);
        int[] loop = EdgeLoop.loop(tube, start);
        check("2 圆管底圈边环长度 12", loop.length == segments, "len=" + loop.length);
        check("2 底圈边环包含起点边", contains(loop, start));
        check("2 底圈边环没有重复边", isUnique(loop));
        check("2 底圈边环连成一圈", isClosedCycle(tube, edges, loop));
        check("2 底圈边环两端 y 都是 0", allOnRing(tube, edges, loop, 0f));
        check("2 底圈边环 = 全部 12 条底圈边",
                sameEdgeSet(loop, ringEdges(edges, segments, 0)));

        // 顶圈同理
        int topStart = edgeIndex(edges, segments, segments + 1);
        int[] topLoop = EdgeLoop.loop(tube, topStart);
        check("2 圆管顶圈边环长度 12", topLoop.length == segments, "len=" + topLoop.length);
        check("2 顶圈边环两端 y 都是 1", allOnRing(tube, edges, topLoop, 1f));
        check("2 顶圈边环 = 全部 12 条顶圈边",
                sameEdgeSet(topLoop, ringEdges(edges, segments, 1)));
    }

    /* ------------------------------------------------------------ 第 3 组 */

    private static void testDegenerate() {
        MeshData cube = makeCube();
        MeshData one = new MeshData(
                new float[] { 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f },
                new short[] { 0, 1, 2 });

        check("3 单个三角形返回长度 1", EdgeLoop.loop(one, 0).length == 1,
                "len=" + EdgeLoop.loop(one, 0).length);
        check("3 单个三角形（另一条边）返回长度 1", EdgeLoop.loop(one, 2).length == 1);
        check("3 索引越界（=边数）返回长度 1", EdgeLoop.loop(cube, 18).length == 1);
        check("3 索引越界（999）返回长度 1", EdgeLoop.loop(cube, 999).length == 1);
        check("3 负索引返回长度 1", EdgeLoop.loop(cube, -1).length == 1);
        check("3 null 网格返回长度 1", EdgeLoop.loop(null, 0).length == 1);
        check("3 空网格返回长度 1", EdgeLoop.loop(MeshData.empty(), 0).length == 1);
        check("3 空网格（越界编号）不抛异常", EdgeLoop.loop(MeshData.empty(), 5).length == 1);
        check("3 返回值不是 null", EdgeLoop.loop(cube, 0) != null);
    }

    /* ------------------------------------------------------------ 测试工具 */

    private static MeshData makeCube() {
        float[] pos = new float[CUBE_POS.length];
        System.arraycopy(CUBE_POS, 0, pos, 0, CUBE_POS.length);
        short[] tri = new short[CUBE_TRI.length];
        System.arraycopy(CUBE_TRI, 0, tri, 0, CUBE_TRI.length);
        return new MeshData(pos, tri);
    }

    /**
     * 开口圆管：segments 段侧面，两圈顶点（y=0 底圈、y=1 顶圈），
     * 每段两个三角形 (i, j, n+j) / (i, n+j, n+i)，j = (i+1)%segments。
     */
    private static MeshData makeTube(int segments) {
        float[] pos = new float[segments * 2 * 3];
        for (int i = 0; i < segments; i++) {
            double angle = 2.0 * Math.PI * i / segments;
            float x = (float) Math.cos(angle);
            float z = (float) Math.sin(angle);
            pos[i * 3] = x;
            pos[i * 3 + 1] = 0f;
            pos[i * 3 + 2] = z;
            int t = segments + i;
            pos[t * 3] = x;
            pos[t * 3 + 1] = 1f;
            pos[t * 3 + 2] = z;
        }
        short[] tri = new short[segments * 2 * 3];
        int o = 0;
        for (int i = 0; i < segments; i++) {
            int j = (i + 1) % segments;
            tri[o++] = (short) i;
            tri[o++] = (short) j;
            tri[o++] = (short) (segments + j);
            tri[o++] = (short) i;
            tri[o++] = (short) (segments + j);
            tri[o++] = (short) (segments + i);
        }
        return new MeshData(pos, tri);
    }

    /** 是不是立方体的棱（棱长 1；面对角线是 √2，用 1.2 区分）。 */
    private static boolean isCubeEdge(MeshData m, int[] edges, int edgeIndex) {
        int a = edges[edgeIndex * 2];
        int b = edges[edgeIndex * 2 + 1];
        float dx = m.pos[a * 3] - m.pos[b * 3];
        float dy = m.pos[a * 3 + 1] - m.pos[b * 3 + 1];
        float dz = m.pos[a * 3 + 2] - m.pos[b * 3 + 2];
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        return len < 1.2f;
    }

    /** 在边表里找端点对 (a,b) 的边索引，找不到返回 -1。 */
    private static int edgeIndex(int[] edges, int a, int b) {
        for (int i = 0; i < edges.length / 2; i++) {
            int u = edges[i * 2];
            int v = edges[i * 2 + 1];
            if ((u == a && v == b) || (u == b && v == a)) return i;
        }
        return -1;
    }

    /** 一圈环边（base 起算的顶点编号）。 */
    private static int[] ringEdges(int[] edges, int segments, int ring) {
        int base = ring == 0 ? 0 : segments;
        int[] out = new int[segments];
        for (int i = 0; i < segments; i++) {
            int j = (i + 1) % segments;
            out[i] = edgeIndex(edges, base + i, base + j);
        }
        return out;
    }

    private static boolean contains(int[] arr, int value) {
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] == value) return true;
        }
        return false;
    }

    private static boolean isUnique(int[] arr) {
        HashSet<Integer> seen = new HashSet<Integer>();
        for (int i = 0; i < arr.length; i++) {
            if (!seen.add(Integer.valueOf(arr[i]))) return false;
        }
        return true;
    }

    private static boolean indicesValid(int[] arr, int edgeCount) {
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] < 0 || arr[i] >= edgeCount) return false;
        }
        return true;
    }

    private static boolean arraysEqual(int[] a, int[] b) {
        if (a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) return false;
        }
        return true;
    }

    /** 相邻两条边（含首尾）是否共用一个顶点。 */
    private static boolean isClosedCycle(MeshData m, int[] edges, int[] loop) {
        if (loop == null || loop.length < 3) return false;
        for (int i = 0; i < loop.length; i++) {
            int e1 = loop[i];
            int e2 = loop[(i + 1) % loop.length];
            int a1 = edges[e1 * 2];
            int b1 = edges[e1 * 2 + 1];
            int a2 = edges[e2 * 2];
            int b2 = edges[e2 * 2 + 1];
            boolean share = a1 == a2 || a1 == b2 || b1 == a2 || b1 == b2;
            if (!share) return false;
        }
        return true;
    }

    /** 环上每个顶点恰好出现在两条边里。 */
    private static boolean verticesUsedTwice(MeshData m, int[] edges, int[] loop) {
        int vc = m.vertexCount();
        int[] count = new int[vc];
        for (int i = 0; i < loop.length; i++) {
            count[edges[loop[i] * 2]]++;
            count[edges[loop[i] * 2 + 1]]++;
        }
        int used = 0;
        for (int i = 0; i < vc; i++) {
            if (count[i] == 0) continue;
            if (count[i] != 2) return false;
            used++;
        }
        return used > 0;
    }

    /** 环上所有端点是否落在一个坐标平面（立方体的一圈棱围在一个面上）。 */
    private static boolean sameFacePlane(MeshData m, int[] edges, int[] loop) {
        float minx = Float.MAX_VALUE, miny = Float.MAX_VALUE, minz = Float.MAX_VALUE;
        float maxx = -Float.MAX_VALUE, maxy = -Float.MAX_VALUE, maxz = -Float.MAX_VALUE;
        for (int i = 0; i < loop.length; i++) {
            for (int k = 0; k < 2; k++) {
                int v = edges[loop[i] * 2 + k];
                float x = m.pos[v * 3];
                float y = m.pos[v * 3 + 1];
                float z = m.pos[v * 3 + 2];
                if (x < minx) minx = x;
                if (y < miny) miny = y;
                if (z < minz) minz = z;
                if (x > maxx) maxx = x;
                if (y > maxy) maxy = y;
                if (z > maxz) maxz = z;
            }
        }
        float eps = 1e-5f;
        return (maxx - minx) < eps || (maxy - miny) < eps || (maxz - minz) < eps;
    }

    /** 环上每条边的两个端点 y 都等于 ringY。 */
    private static boolean allOnRing(MeshData m, int[] edges, int[] loop, float ringY) {
        for (int i = 0; i < loop.length; i++) {
            int a = edges[loop[i] * 2];
            int b = edges[loop[i] * 2 + 1];
            if (Math.abs(m.pos[a * 3 + 1] - ringY) > 1e-5f) return false;
            if (Math.abs(m.pos[b * 3 + 1] - ringY) > 1e-5f) return false;
        }
        return true;
    }

    private static boolean sameEdgeSet(int[] loop, int[] expected) {
        if (loop.length != expected.length) return false;
        HashSet<Integer> set = new HashSet<Integer>();
        for (int i = 0; i < expected.length; i++) set.add(Integer.valueOf(expected[i]));
        for (int i = 0; i < loop.length; i++) {
            if (!set.remove(Integer.valueOf(loop[i]))) return false;
        }
        return set.isEmpty();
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

    private static void failGroup(String group, Throwable t) {
        failed++;
        System.out.println("FAIL  " + group + " 抛异常: " + t);
        t.printStackTrace();
    }
}
