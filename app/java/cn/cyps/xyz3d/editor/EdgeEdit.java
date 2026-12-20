package cn.cyps.xyz3d.editor;

import cn.cyps.xyz3d.engine.MeshData;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;

/**
 * 边选择、删面、焊接的纯几何算法。
 *
 * 和 EditMesh 的分工：EditMesh 负责"从原语/拉伸造出几何"，这里负责"在已有网格上删改"——
 * 边表（边模式点选）、删三角形（删面/删组件）、合并顶点、全局焊接（焊接工具）。
 * 所有方法都返回新的 MeshData 快照，不修改传进来的网格。
 * 纯 Java，不 import android，可以直接在桌面 JVM 上跑 tools/EdgeTest.java。
 */
public final class EdgeEdit {

    /** 全局焊接的判定容差：两个顶点距离小于它就算同一个点（契约要求 1e-4）。 */
    private static final float WELD_EPS = 1e-4f;

    /** 网格顶点索引用 short 存，越界检查按 0..65535 处理；实际有效范围由 vertexCount 决定。 */
    private static final int MAX_INDEX = 0xFFFF;

    private EdgeEdit() {}

    /* ---------------------------------------------------------------- 边表 */

    /**
     * 去重后的无向边表：每 2 个 int 一条边 [a0,b0,a1,b1,...]。
     * 顺序稳定：按三角形顺序、每个三角形内 (a,b)(b,c)(c,a) 的顺序，首次出现才记录。
     * 索引越界或含重复顶点的坏三角形整条跳过（这种三角形本来就没有有效的边）。
     */
    public static int[] edges(MeshData m) {
        if (m == null || m.triangleCount() == 0) return new int[0];
        int vc = m.vertexCount();
        int triCount = m.triangleCount();
        // 一个三角形最多贡献 3 条边，一次分配到位，最后再裁掉多余部分
        int[] out = new int[triCount * 6];
        HashSet<Long> seen = new HashSet<Long>();
        int n = 0;
        for (int t = 0; t < triCount; t++) {
            int o = t * 3;
            int a = m.tri[o] & MAX_INDEX;
            int b = m.tri[o + 1] & MAX_INDEX;
            int c = m.tri[o + 2] & MAX_INDEX;
            if (a >= vc || b >= vc || c >= vc) continue;
            if (a == b || b == c || a == c) continue;
            n = addEdge(out, n, seen, a, b);
            n = addEdge(out, n, seen, b, c);
            n = addEdge(out, n, seen, c, a);
        }
        if (n == out.length) return out;
        int[] trimmed = new int[n];
        System.arraycopy(out, 0, trimmed, 0, n);
        return trimmed;
    }

    /** 边 i 的两个端点；越界（含空网格、负索引）返回 null。 */
    public static int[] edgeVerts(MeshData m, int edgeIndex) {
        if (m == null || edgeIndex < 0) return null;
        int[] e = edges(m);
        if (edgeIndex >= e.length / 2) return null;
        int o = edgeIndex * 2;
        return new int[] { e[o], e[o + 1] };
    }

    /** 记录一条无向边：没见过才写进数组，返回新的写入位置。 */
    private static int addEdge(int[] out, int n, HashSet<Long> seen, int a, int b) {
        if (!seen.add(Long.valueOf(undirectedKey(a, b)))) return n;
        out[n] = a;
        out[n + 1] = b;
        return n + 2;
    }

    /** 无向边的 key：小索引在高 32 位、大索引在低 32 位，端点顺序不影响去重。 */
    private static long undirectedKey(int a, int b) {
        int lo = a < b ? a : b;
        int hi = a < b ? b : a;
        return ((long) lo << 32) | (hi & 0xFFFFFFFFL);
    }

    /* ---------------------------------------------------------------- 删面 */

    /**
     * 删除指定三角形，并删掉不再被任何三角形引用的顶点（重新编号）。
     *
     * 保留下来的三角形保持原顺序，顶点也保持原顺序连续重排；这样删面之后
     * 同一块面的三角形编号和顶点编号都不会乱跳，叠加层用起来稳定。
     * tris 里的越界/重复编号直接忽略；索引越界的坏三角形保不住，顺手丢掉。
     * 全部删光时返回空网格。
     */
    public static MeshData deleteTriangles(MeshData m, int[] tris) {
        if (m == null) return MeshData.empty();
        int triCount = m.triangleCount();
        int vc = m.vertexCount();
        if (triCount == 0 || vc == 0) return MeshData.empty();

        boolean[] removed = new boolean[triCount];
        if (tris != null) {
            for (int i = 0; i < tris.length; i++) {
                int t = tris[i];
                if (t >= 0 && t < triCount) removed[t] = true;
            }
        }

        // 第一遍：挑出保留的三角形，顺便标记还在用的顶点
        int[] kept = new int[triCount * 3];
        int kn = 0;
        boolean[] used = new boolean[vc];
        for (int t = 0; t < triCount; t++) {
            if (removed[t]) continue;
            int o = t * 3;
            int a = m.tri[o] & MAX_INDEX;
            int b = m.tri[o + 1] & MAX_INDEX;
            int c = m.tri[o + 2] & MAX_INDEX;
            if (a >= vc || b >= vc || c >= vc) continue;
            kept[kn++] = a;
            kept[kn++] = b;
            kept[kn++] = c;
            used[a] = true;
            used[b] = true;
            used[c] = true;
        }
        if (kn == 0) return MeshData.empty();

        // 第二遍：顶点按原编号顺序压紧，remap[旧编号] = 新编号
        int[] remap = new int[vc];
        for (int i = 0; i < vc; i++) remap[i] = -1;
        float[] pos = new float[vc * 3];
        int vOut = 0;
        for (int i = 0; i < vc; i++) {
            if (!used[i]) continue;
            remap[i] = vOut;
            int src = i * 3;
            int dst = vOut * 3;
            pos[dst] = m.pos[src];
            pos[dst + 1] = m.pos[src + 1];
            pos[dst + 2] = m.pos[src + 2];
            vOut++;
        }
        // 剩下的三角形如果连 3 个不同顶点都凑不齐，整份网格就不成立了（坏输入才会这样）
        if (vOut < 3) return MeshData.empty();

        short[] tri = new short[kn];
        for (int i = 0; i < kn; i++) tri[i] = (short) remap[kept[i]];

        if (vOut * 3 != pos.length) {
            float[] trimmedPos = new float[vOut * 3];
            System.arraycopy(pos, 0, trimmedPos, 0, vOut * 3);
            pos = trimmedPos;
        }
        return new MeshData(pos, tri);
    }

    /* ------------------------------------------------------------ 合并顶点 */

    /**
     * 把若干顶点合并到它们的平均位置，索引取数组里第一个（去重后第一个有效编号）。
     *
     * 其余被合并的顶点从顶点表里删掉，整个顶点表重新编号；合并后同一三角形出现
     * 重复顶点的（退化成线）丢掉。只传 1 个顶点或没有有效编号时原样返回。
     */
    public static MeshData mergeVertices(MeshData m, int[] verts) {
        if (m == null) return MeshData.empty();
        int vc = m.vertexCount();
        int triCount = m.triangleCount();
        if (vc == 0 || verts == null) return m;

        // 过滤越界、去重；first 是合并后保留的编号（"索引取第一个"）
        boolean[] merge = new boolean[vc];
        int first = -1;
        int mergeCount = 0;
        for (int i = 0; i < verts.length; i++) {
            int v = verts[i];
            if (v < 0 || v >= vc || merge[v]) continue;
            merge[v] = true;
            if (first < 0) first = v;
            mergeCount++;
        }
        if (mergeCount < 2) return m;

        // 平均位置
        float ax = 0f;
        float ay = 0f;
        float az = 0f;
        for (int i = 0; i < vc; i++) {
            if (!merge[i]) continue;
            int o = i * 3;
            ax += m.pos[o];
            ay += m.pos[o + 1];
            az += m.pos[o + 2];
        }
        ax /= mergeCount;
        ay /= mergeCount;
        az /= mergeCount;

        // 新顶点表：被合并的顶点只保留 first 那一格（写平均位置），其余删掉
        int[] remap = new int[vc];
        float[] pos = new float[(vc - mergeCount + 1) * 3];
        int vOut = 0;
        int firstNew = -1;
        for (int i = 0; i < vc; i++) {
            if (merge[i] && i != first) {
                remap[i] = -1; // 先占位，等 first 的新编号定下来再回填
                continue;
            }
            remap[i] = vOut;
            int dst = vOut * 3;
            if (i == first) {
                firstNew = vOut;
                pos[dst] = ax;
                pos[dst + 1] = ay;
                pos[dst + 2] = az;
            } else {
                int src = i * 3;
                pos[dst] = m.pos[src];
                pos[dst + 1] = m.pos[src + 1];
                pos[dst + 2] = m.pos[src + 2];
            }
            vOut++;
        }
        // 被合并掉的顶点统一指向 first 的新编号：引用它们的三角形才能接过去
        for (int i = 0; i < vc; i++) {
            if (merge[i] && i != first) remap[i] = firstNew;
        }

        // 三角形重编号；合并后出现重复顶点的三角形退化了，丢掉
        short[] tri = new short[m.tri.length];
        int to = 0;
        for (int t = 0; t < triCount; t++) {
            int o = t * 3;
            int a = m.tri[o] & MAX_INDEX;
            int b = m.tri[o + 1] & MAX_INDEX;
            int c = m.tri[o + 2] & MAX_INDEX;
            if (a >= vc || b >= vc || c >= vc) continue;
            int na = remap[a];
            int nb = remap[b];
            int nc = remap[c];
            if (na == nb || nb == nc || na == nc) continue;
            tri[to++] = (short) na;
            tri[to++] = (short) nb;
            tri[to++] = (short) nc;
        }

        if (vOut * 3 != pos.length) {
            float[] trimmedPos = new float[vOut * 3];
            System.arraycopy(pos, 0, trimmedPos, 0, vOut * 3);
            pos = trimmedPos;
        }
        if (to != tri.length) {
            short[] trimmedTri = new short[to];
            System.arraycopy(tri, 0, trimmedTri, 0, to);
            tri = trimmedTri;
        }
        return new MeshData(pos, tri);
    }

    /* ---------------------------------------------------------------- 焊接 */

    /**
     * 全局焊接：位置距离 < 1e-4 的顶点合并成一个（位置取组内平均），丢退化三角形。
     *
     * 做法：用边长 = 容差的空间格子分桶，每个顶点只和周围 27 个格子里已处理过的
     * 顶点比距离，近似 O(n) 而不是两两 O(n²)；距离比较用平方，省一次开方。
     * 并查集把连成一片的顶点归组（A 挨着 B、B 挨着 C 时三个并成一个，和常见焊接工具一致）。
     * 新编号按组内最小原编号升序分配，三角形顺序不变，结果稳定可复现。
     */
    public static MeshData weldAll(MeshData m) {
        if (m == null) return MeshData.empty();
        int vc = m.vertexCount();
        if (vc == 0) return MeshData.empty();
        float[] srcPos = m.pos;

        int[] parent = new int[vc];
        for (int i = 0; i < vc; i++) parent[i] = i;

        HashMap<Long, ArrayList<Integer>> grid = new HashMap<Long, ArrayList<Integer>>();
        float eps2 = WELD_EPS * WELD_EPS;
        for (int i = 0; i < vc; i++) {
            int o = i * 3;
            float x = srcPos[o];
            float y = srcPos[o + 1];
            float z = srcPos[o + 2];
            int cx = cellIndex(x);
            int cy = cellIndex(y);
            int cz = cellIndex(z);
            // 只查已处理过的顶点，所以每个顶点对最多比一次
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        ArrayList<Integer> bucket = grid.get(Long.valueOf(
                                cellKey(cx + dx, cy + dy, cz + dz)));
                        if (bucket == null) continue;
                        for (int k = 0; k < bucket.size(); k++) {
                            int j = bucket.get(k).intValue();
                            int jo = j * 3;
                            float ddx = x - srcPos[jo];
                            float ddy = y - srcPos[jo + 1];
                            float ddz = z - srcPos[jo + 2];
                            if (ddx * ddx + ddy * ddy + ddz * ddz < eps2) {
                                union(parent, i, j);
                            }
                        }
                    }
                }
            }
            Long selfKey = Long.valueOf(cellKey(cx, cy, cz));
            ArrayList<Integer> selfBucket = grid.get(selfKey);
            if (selfBucket == null) {
                selfBucket = new ArrayList<Integer>();
                grid.put(selfKey, selfBucket);
            }
            selfBucket.add(Integer.valueOf(i));
        }

        // 每组累加位置取平均；并查集保证根 = 组内最小原编号
        float[] sum = new float[vc * 3];
        int[] count = new int[vc];
        for (int i = 0; i < vc; i++) {
            int r = find(parent, i);
            int o = i * 3;
            int ro = r * 3;
            sum[ro] += srcPos[o];
            sum[ro + 1] += srcPos[o + 1];
            sum[ro + 2] += srcPos[o + 2];
            count[r]++;
        }
        int[] groupToNew = new int[vc];
        for (int i = 0; i < vc; i++) groupToNew[i] = -1;
        float[] pos = new float[vc * 3];
        int vOut = 0;
        for (int i = 0; i < vc; i++) {
            if (find(parent, i) != i) continue; // 只给根分配新编号
            groupToNew[i] = vOut;
            int ro = i * 3;
            int dst = vOut * 3;
            float inv = 1f / count[i];
            pos[dst] = sum[ro] * inv;
            pos[dst + 1] = sum[ro + 1] * inv;
            pos[dst + 2] = sum[ro + 2] * inv;
            vOut++;
        }

        // 三角形重编号；焊完两个顶点落在一起的三角形退化了，丢掉
        short[] tri = new short[m.tri.length];
        int to = 0;
        for (int t = 0; t < m.triangleCount(); t++) {
            int o = t * 3;
            int a = m.tri[o] & MAX_INDEX;
            int b = m.tri[o + 1] & MAX_INDEX;
            int c = m.tri[o + 2] & MAX_INDEX;
            if (a >= vc || b >= vc || c >= vc) continue;
            int na = groupToNew[find(parent, a)];
            int nb = groupToNew[find(parent, b)];
            int nc = groupToNew[find(parent, c)];
            if (na == nb || nb == nc || na == nc) continue;
            tri[to++] = (short) na;
            tri[to++] = (short) nb;
            tri[to++] = (short) nc;
        }

        if (vOut * 3 != pos.length) {
            float[] trimmedPos = new float[vOut * 3];
            System.arraycopy(pos, 0, trimmedPos, 0, vOut * 3);
            pos = trimmedPos;
        }
        if (to != tri.length) {
            short[] trimmedTri = new short[to];
            System.arraycopy(tri, 0, trimmedTri, 0, to);
            tri = trimmedTri;
        }
        return new MeshData(pos, tri);
    }

    /** 坐标落在边长 1e-4 的格子里的格号；向下取整保证负坐标也落到正确的格。 */
    private static int cellIndex(float v) {
        return (int) Math.floor((double) v / (double) WELD_EPS);
    }

    /**
     * 三个格号拼成一个 long 当 HashMap key：每轴 21 bit。
     * 格号超出 ±(2^20-1) 时会回绕，对应坐标约 ±104 米，编辑器里的模型远到不了这个尺度。
     */
    private static long cellKey(int x, int y, int z) {
        return (((long) (x + (1 << 20)) & 0x1FFFFFL) << 42)
                | (((long) (y + (1 << 20)) & 0x1FFFFFL) << 21)
                | ((long) (z + (1 << 20)) & 0x1FFFFFL);
    }

    /** 并查集查找，带路径压缩。 */
    private static int find(int[] parent, int i) {
        while (parent[i] != i) {
            parent[i] = parent[parent[i]];
            i = parent[i];
        }
        return i;
    }

    /** 并查集合并：小索引当根，保证组的代表是组内最早出现的顶点。 */
    private static void union(int[] parent, int a, int b) {
        int ra = find(parent, a);
        int rb = find(parent, b);
        if (ra == rb) return;
        if (ra < rb) parent[rb] = ra;
        else parent[ra] = rb;
    }
}
