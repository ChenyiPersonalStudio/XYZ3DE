package cn.cyps.xyz3d.editor;

import cn.cyps.xyz3d.engine.MeshData;

import java.util.HashMap;
import java.util.HashSet;

/**
 * 边环选择：从一条边出发，沿着网格表面找出"围成一圈"的边。
 *
 * 实现分两步：
 * 1) 顺直走：每个顶点处挑与行进方向最接近直线（偏转角最小）的下一条边，
 *    偏转角超过 60° 就停。圆管/旋转体这类一圈折角很小的网格能自然走回起点。
 * 2) 共面兜底：方块这类网格每个顶点都是 90° 折角，第 1 步第一步就停；
 *    这时改成沿起点边相邻的共面区域边界围一圈——立方体选一条棱，
 *    正好走出它所在面的 4 条边。共面区域边界不足 4 条边（单个三角形）不算环。
 *
 * 失败（空网格、索引越界、走不出闭环）返回只含起点边的长度 1 数组。
 * 纯 Java，不 import android，可以在桌面 JVM 上跑 tools/EdgeLoopTest.java。
 */
public final class EdgeLoop {

    /** 顺直判据：候选边方向与行进方向的夹角超过 60°（cos < 0.5）就不再走。 */
    private static final float MAX_TURN_COS = 0.5f;

    /** 共面判据：两个三角形法线点积大于它算同向。 */
    private static final float SAME_NORMAL_DOT = 1f - 1e-3f;

    /** 共面判据：三角形中心到参考平面的距离小于它算同一平面。 */
    private static final float SAME_PLANE_DIST = 1e-3f;

    /** 共面区域边界至少 4 条边才当成"一圈"；单个三角形自己的 3 条边不算环。 */
    private static final int MIN_REGION_LOOP = 4;

    private EdgeLoop() {}

    /**
     * 从 edgeIndex（EdgeEdit.edges 下标）出发选一整圈边：
     * 在每个顶点处挑"最接近直线"的下一条边，直到回到起点或没有候选。
     * 返回边索引数组（去重、包含起点边）；失败返回长度 1 的数组。
     */
    public static int[] loop(MeshData m, int edgeIndex) {
        if (m == null) return new int[] { edgeIndex };
        int[] edges = EdgeEdit.edges(m);
        int edgeCount = edges.length / 2;
        if (edgeIndex < 0 || edgeIndex >= edgeCount) return new int[] { edgeIndex };

        int[][] incidence = buildIncidence(edges, edgeCount, m.vertexCount());

        // 从起点边的两端各走一遍：真实的一圈从哪一端出发都该走回起点边
        boolean[] closed = new boolean[1];
        int[] forward = walk(m, edges, incidence, edgeIndex, edges[edgeIndex * 2 + 1], closed);
        if (closed[0]) return join(edgeIndex, forward);

        closed[0] = false;
        int[] backward = walk(m, edges, incidence, edgeIndex, edges[edgeIndex * 2], closed);
        if (closed[0]) return join(edgeIndex, backward);

        // 顺直走不通：试共面区域边界（方块类网格靠这一步围出一圈）
        int[] regionLoop = coplanarRegionLoop(m, edges, edgeIndex);
        if (regionLoop != null) return regionLoop;
        return new int[] { edgeIndex };
    }

    /* ------------------------------------------------------------ 顺直走 */

    /**
     * 从起点边的 fromVertex 端出发，一路挑最顺直的候选边；走回起点边时 closed[0]=true。
     * 返回走过的边（不含起点边），已去重，不修改任何输入。
     */
    private static int[] walk(MeshData m, int[] edges, int[][] incidence,
                              int start, int fromVertex, boolean[] closed) {
        int edgeCount = edges.length / 2;
        HashSet<Integer> used = new HashSet<Integer>();
        used.add(Integer.valueOf(start));
        int[] path = new int[edgeCount];
        int n = 0;
        int cur = start;
        int v = fromVertex;
        for (int step = 0; step < edgeCount; step++) {
            float[] bestCos = new float[1];
            int cand = chooseNext(m, edges, incidence, cur, v, bestCos);
            if (cand < 0) return trim(path, n);
            // 转角判据：偏转角不能超过 60°
            if (bestCos[0] < MAX_TURN_COS - 1e-6f) return trim(path, n);
            if (cand == start) {
                closed[0] = true;
                return trim(path, n);
            }
            if (used.contains(Integer.valueOf(cand))) return trim(path, n);
            path[n++] = cand;
            used.add(Integer.valueOf(cand));
            int ca = edges[cand * 2];
            int cb = edges[cand * 2 + 1];
            v = ca == v ? cb : ca;
            cur = cand;
        }
        return trim(path, n);
    }

    /**
     * 在顶点 v 处挑候选边：把每条候选边当成"从 v 出发的方向"，和行进方向
     * （当前边从另一端点指向 v 的方向）比，取夹角最小的那条。
     * 返回 -1 表示没有候选；bestCos[0] 存放该候选的顺直程度（1 是完全直行）。
     */
    private static int chooseNext(MeshData m, int[] edges, int[][] incidence,
                                  int cur, int v, float[] bestCos) {
        bestCos[0] = -2f;
        int curA = edges[cur * 2];
        int curB = edges[cur * 2 + 1];
        int u = curA == v ? curB : curA;
        int[] cands = incidence[v];
        int best = -1;
        for (int k = 0; k < cands.length; k++) {
            int c = cands[k];
            if (c == cur) continue;
            int ca = edges[c * 2];
            int cb = edges[c * 2 + 1];
            int w = ca == v ? cb : ca;
            float cos = straightCos(m, u, v, w);
            if (cos > bestCos[0]) {
                bestCos[0] = cos;
                best = c;
            }
        }
        return best;
    }

    /** 行进方向 u→v 与候选方向 v→w 的夹角余弦：1 = 完全直行，-1 = 原路折回。 */
    private static float straightCos(MeshData m, int u, int v, int w) {
        int uo = u * 3;
        int vo = v * 3;
        int wo = w * 3;
        float tx = m.pos[vo] - m.pos[uo];
        float ty = m.pos[vo + 1] - m.pos[uo + 1];
        float tz = m.pos[vo + 2] - m.pos[uo + 2];
        float cx = m.pos[wo] - m.pos[vo];
        float cy = m.pos[wo + 1] - m.pos[vo + 1];
        float cz = m.pos[wo + 2] - m.pos[vo + 2];
        float lenT = (float) Math.sqrt(tx * tx + ty * ty + tz * tz);
        float lenC = (float) Math.sqrt(cx * cx + cy * cy + cz * cz);
        if (lenT < 1e-9f || lenC < 1e-9f) return -2f;
        return (tx * cx + ty * cy + tz * cz) / (lenT * lenC);
    }

    /** 顶点到边的邻接表：每个顶点的边索引按边表顺序排列，结果稳定可复现。 */
    private static int[][] buildIncidence(int[] edges, int edgeCount, int vertexCount) {
        int[] degree = new int[vertexCount];
        for (int i = 0; i < edgeCount; i++) {
            degree[edges[i * 2]]++;
            degree[edges[i * 2 + 1]]++;
        }
        int[][] incidence = new int[vertexCount][];
        for (int i = 0; i < vertexCount; i++) incidence[i] = new int[degree[i]];
        int[] fill = new int[vertexCount];
        for (int i = 0; i < edgeCount; i++) {
            int a = edges[i * 2];
            int b = edges[i * 2 + 1];
            incidence[a][fill[a]++] = i;
            incidence[b][fill[b]++] = i;
        }
        return incidence;
    }

    /* -------------------------------------------------------- 共面区域兜底 */

    /**
     * 共面兜底：找到起点边相邻的共面三角形区域，沿它的边界按顺序围一圈。
     * 立方体一个面是 2 个共面三角形，边界正好 4 条棱；边界不足 4 条（单个三角形）、
     * 或者起点边在区域内部（比如面内对角线）都返回 null，交给调用方当失败处理。
     */
    private static int[] coplanarRegionLoop(MeshData m, int[] edges, int startEdge) {
        int triCount = m.triangleCount();
        int vc = m.vertexCount();
        if (triCount == 0 || vc == 0) return null;

        // 无向边 key 到边表下标的映射：区域边界扫出来的是端点对，最后要还给调用方边索引
        HashMap<Long, Integer> edgeIndexByKey = new HashMap<Long, Integer>();
        for (int i = 0; i < edges.length / 2; i++) {
            edgeIndexByKey.put(Long.valueOf(undirectedKey(edges[i * 2], edges[i * 2 + 1])),
                    Integer.valueOf(i));
        }

        // 边到相邻三角形的映射（最多两个；非流形边只记前两个，选边环够用了）
        HashMap<Long, int[]> edgeTris = new HashMap<Long, int[]>();
        for (int t = 0; t < triCount; t++) {
            int o = t * 3;
            int a = m.tri[o] & 0xFFFF;
            int b = m.tri[o + 1] & 0xFFFF;
            int c = m.tri[o + 2] & 0xFFFF;
            if (a >= vc || b >= vc || c >= vc) continue;
            addEdgeTri(edgeTris, a, b, t);
            addEdgeTri(edgeTris, b, c, t);
            addEdgeTri(edgeTris, c, a, t);
        }

        int a0 = edges[startEdge * 2];
        int b0 = edges[startEdge * 2 + 1];
        int[] adjacent = edgeTris.get(Long.valueOf(undirectedKey(a0, b0)));
        if (adjacent == null) return null;
        int seed = adjacent[0];
        if (adjacent[1] >= 0 && adjacent[1] < seed) seed = adjacent[1];

        float[] n0 = triNormal(m, seed);
        float[] c0 = triCenter(m, seed);
        if (n0 == null || c0 == null) return null;

        // 广度优先收集与 seed 同一平面的三角形
        boolean[] inRegion = new boolean[triCount];
        int[] queue = new int[triCount];
        int head = 0;
        int tail = 0;
        queue[tail++] = seed;
        inRegion[seed] = true;
        while (head < tail) {
            int t = queue[head++];
            int o = t * 3;
            int a = m.tri[o] & 0xFFFF;
            int b = m.tri[o + 1] & 0xFFFF;
            int c = m.tri[o + 2] & 0xFFFF;
            tail = pushCoplanar(m, edgeTris, inRegion, queue, tail, n0, c0, a, b);
            tail = pushCoplanar(m, edgeTris, inRegion, queue, tail, n0, c0, b, c);
            tail = pushCoplanar(m, edgeTris, inRegion, queue, tail, n0, c0, c, a);
        }

        // 区域内只被一个三角形用到的边就是区域边界
        HashMap<Long, Integer> use = new HashMap<Long, Integer>();
        for (int i = 0; i < tail; i++) {
            int o = queue[i] * 3;
            int a = m.tri[o] & 0xFFFF;
            int b = m.tri[o + 1] & 0xFFFF;
            int c = m.tri[o + 2] & 0xFFFF;
            addEdgeUse(use, a, b);
            addEdgeUse(use, b, c);
            addEdgeUse(use, c, a);
        }
        int[] boundary = new int[triCount * 6]; // 存边表下标
        int bn = 0;
        HashMap<Long, Integer> boundaryIndex = new HashMap<Long, Integer>();
        for (int i = 0; i < tail; i++) {
            int o = queue[i] * 3;
            int a = m.tri[o] & 0xFFFF;
            int b = m.tri[o + 1] & 0xFFFF;
            int c = m.tri[o + 2] & 0xFFFF;
            bn = addBoundary(use, edgeIndexByKey, boundaryIndex, boundary, bn, a, b);
            bn = addBoundary(use, edgeIndexByKey, boundaryIndex, boundary, bn, b, c);
            bn = addBoundary(use, edgeIndexByKey, boundaryIndex, boundary, bn, c, a);
        }
        int boundaryCount = bn;
        if (boundaryCount < MIN_REGION_LOOP) return null;
        Integer startBoundaryObj = boundaryIndex.get(Long.valueOf(undirectedKey(a0, b0)));
        if (startBoundaryObj == null) return null; // 起点边在区域内部，围不出包含它的一圈
        int startBoundary = startBoundaryObj.intValue();

        // 顶点到边界边的映射（流形区域里每个边界顶点恰好连着两条边界边）
        int[] first = new int[vc];
        int[] second = new int[vc];
        for (int i = 0; i < vc; i++) {
            first[i] = -1;
            second[i] = -1;
        }
        for (int i = 0; i < boundaryCount; i++) {
            int a = edges[boundary[i] * 2];
            int b = edges[boundary[i] * 2 + 1];
            if (first[a] < 0) first[a] = i;
            else if (second[a] < 0) second[a] = i;
            else return null;
            if (first[b] < 0) first[b] = i;
            else if (second[b] < 0) second[b] = i;
            else return null;
        }

        // 从起点边出发沿边界绕，绕回起点边才算一圈；slot 里存的是边界序号
        int[] slotPath = new int[boundaryCount];
        boolean[] usedSlot = new boolean[boundaryCount];
        int n = 0;
        slotPath[n++] = startBoundary;
        usedSlot[startBoundary] = true;
        int cur = startBoundary;
        int startA = edges[boundary[cur] * 2];
        int startB = edges[boundary[cur] * 2 + 1];
        int v = startB;
        int guardA = startA;
        for (int step = 0; step <= boundaryCount; step++) {
            int next = first[v] == cur ? second[v] : first[v];
            if (next < 0) return null;
            if (next == startBoundary) {
                // 回来时应该落在起点边的另一个端点上，否则不是同一个圈
                if (v != guardA) return null;
                break;
            }
            if (usedSlot[next]) return null;
            slotPath[n++] = next;
            usedSlot[next] = true;
            int na = edges[boundary[next] * 2];
            int nb = edges[boundary[next] * 2 + 1];
            v = na == v ? nb : na;
            cur = next;
        }
        if (n < MIN_REGION_LOOP) return null;
        int[] loop = new int[n];
        for (int i = 0; i < n; i++) loop[i] = boundary[slotPath[i]];
        return loop;
    }

    /** 边 (a,b) 登记一个相邻三角形；每对边最多记两个三角形。 */
    private static void addEdgeTri(HashMap<Long, int[]> edgeTris, int a, int b, int t) {
        Long key = Long.valueOf(undirectedKey(a, b));
        int[] pair = edgeTris.get(key);
        if (pair == null) {
            edgeTris.put(key, new int[] { t, -1 });
        } else if (pair[1] < 0) {
            pair[1] = t;
        }
    }

    /** 候选三角形和参考平面同向且同平面就并进区域；返回新的队尾位置。 */
    private static int pushCoplanar(MeshData m, HashMap<Long, int[]> edgeTris,
                                    boolean[] inRegion, int[] queue, int tail,
                                    float[] n0, float[] c0, int a, int b) {
        int[] pair = edgeTris.get(Long.valueOf(undirectedKey(a, b)));
        if (pair == null) return tail;
        for (int k = 0; k < 2; k++) {
            int t = pair[k];
            if (t < 0 || inRegion[t]) continue;
            float[] n = triNormal(m, t);
            if (n == null) continue;
            if (n[0] * n0[0] + n[1] * n0[1] + n[2] * n0[2] <= SAME_NORMAL_DOT) continue;
            float[] c = triCenter(m, t);
            if (c == null) continue;
            float dist = (c[0] - c0[0]) * n0[0] + (c[1] - c0[1]) * n0[1] + (c[2] - c0[2]) * n0[2];
            if (Math.abs(dist) >= SAME_PLANE_DIST) continue;
            inRegion[t] = true;
            queue[tail] = t;
            tail++;
        }
        return tail;
    }

    /** 区域内某条边被用了几次。 */
    private static void addEdgeUse(HashMap<Long, Integer> use, int a, int b) {
        Long key = Long.valueOf(undirectedKey(a, b));
        Integer old = use.get(key);
        use.put(key, Integer.valueOf(old == null ? 1 : old.intValue() + 1));
    }

    /** 只被区域用一个三角形的边是边界边，按首次出现顺序登记（存边表下标），返回新的写入位置。 */
    private static int addBoundary(HashMap<Long, Integer> use,
                                   HashMap<Long, Integer> edgeIndexByKey,
                                   HashMap<Long, Integer> boundaryIndex,
                                   int[] boundary, int bn, int a, int b) {
        Long key = Long.valueOf(undirectedKey(a, b));
        Integer count = use.get(key);
        if (count == null || count.intValue() != 1) return bn;
        if (boundaryIndex.containsKey(key)) return bn;
        Integer edgeIndex = edgeIndexByKey.get(key);
        if (edgeIndex == null) return bn; // 防御：区域边界边一定来自边表
        boundary[bn] = edgeIndex.intValue();
        boundaryIndex.put(key, Integer.valueOf(bn));
        return bn + 1;
    }

    /** 三角形单位法线；退化三角形返回 null。 */
    private static float[] triNormal(MeshData m, int t) {
        int o = t * 3;
        int ia = m.tri[o] & 0xFFFF;
        int ib = m.tri[o + 1] & 0xFFFF;
        int ic = m.tri[o + 2] & 0xFFFF;
        int ao = ia * 3;
        int bo = ib * 3;
        int co = ic * 3;
        float ux = m.pos[bo] - m.pos[ao];
        float uy = m.pos[bo + 1] - m.pos[ao + 1];
        float uz = m.pos[bo + 2] - m.pos[ao + 2];
        float vx = m.pos[co] - m.pos[ao];
        float vy = m.pos[co + 1] - m.pos[ao + 1];
        float vz = m.pos[co + 2] - m.pos[ao + 2];
        float nx = uy * vz - uz * vy;
        float ny = uz * vx - ux * vz;
        float nz = ux * vy - uy * vx;
        float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len < 1e-6f) return null;
        return new float[] { nx / len, ny / len, nz / len };
    }

    /** 三角形中心。 */
    private static float[] triCenter(MeshData m, int t) {
        int o = t * 3;
        int ia = m.tri[o] & 0xFFFF;
        int ib = m.tri[o + 1] & 0xFFFF;
        int ic = m.tri[o + 2] & 0xFFFF;
        int ao = ia * 3;
        int bo = ib * 3;
        int co = ic * 3;
        return new float[] {
                (m.pos[ao] + m.pos[bo] + m.pos[co]) / 3f,
                (m.pos[ao + 1] + m.pos[bo + 1] + m.pos[co + 1]) / 3f,
                (m.pos[ao + 2] + m.pos[bo + 2] + m.pos[co + 2]) / 3f,
        };
    }

    /* ------------------------------------------------------------ 小工具 */

    /** 无向边 key：小索引在高 32 位，和 EdgeEdit 的去重口径一致。 */
    private static long undirectedKey(int a, int b) {
        int lo = a < b ? a : b;
        int hi = a < b ? b : a;
        return ((long) lo << 32) | (hi & 0xFFFFFFFFL);
    }

    /** 结果 = 起点边 + 走到的一圈。 */
    private static int[] join(int first, int[] rest) {
        int[] out = new int[rest.length + 1];
        out[0] = first;
        System.arraycopy(rest, 0, out, 1, rest.length);
        return out;
    }

    private static int[] trim(int[] arr, int n) {
        if (n == arr.length) return arr;
        int[] out = new int[n];
        System.arraycopy(arr, 0, out, 0, n);
        return out;
    }
}
