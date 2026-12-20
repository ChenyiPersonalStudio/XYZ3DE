package cn.cyps.xyz3d.editor;

import cn.cyps.xyz3d.engine.MeshData;

import java.util.HashMap;

/**
 * Loop 细分（三角形网格）：一次细分，三角形数乘 4。
 *
 * 标准 Loop 规则（封闭网格）：
 *  - 每个三角形三条边各生成一个新顶点：内部边 = 3/8(A+B) + 1/8(C+D)，
 *    其中 C、D 是两个相邻三角形里对着这条边的顶点；
 *  - 新网格的三角形 = (a, ab, ca) / (ab, b, bc) / (ca, bc, c) / (ab, bc, ca)，
 *    绕序和原三角形保持一致；
 *  - 原顶点位置：内部点按 beta 权重收缩（beta 和价数 k 有关），
 *    边界点按 1/8-3/4-1/8 规则，避免边界越分越缩、裂开。
 *
 * 边界判定：一条无向边只被 1 个三角形用到就是边界边（边界边的新顶点取两端中点）。
 * 边界顶点 = 恰好有 2 条边界边相邻的顶点，用它的两个边界邻居套 1/8-3/4-1/8。
 *
 * 纯 Java，不 import android，可在桌面 JVM 上跑 tools/ShapeTest.java。
 * 输入按不可变快照对待，返回新 MeshData，不改传进来的数组。
 */
public final class Subdivide {

    /** 顶点索引用 short 存，最多 0 到 65534。 */
    private static final int MAX_VERTICES = 65535;

    private Subdivide() {}

    /**
     * Loop 细分一次：三角形数 ×4。封闭网格用标准 Loop 权重；
     * 边界（只被 1 个三角形用的边）按 1/8-3/4-1/8 规则，避免收缩裂开。
     * 输出顶点数 = 原顶点数 + 原边数。退化为空的输入原样返回。
     */
    public static MeshData loop(MeshData m) {
        if (m == null) return MeshData.empty();
        int vc = m.vertexCount();
        int tc = m.triangleCount();
        if (vc == 0 || tc == 0) return m;

        // 1) 只留下索引合法且不退化的三角形，脏数据宁可少分一组也不要越界崩
        int[] tri = new int[tc * 3];
        int validTris = 0;
        for (int t = 0; t < tc; t++) {
            int o = t * 3;
            int a = m.tri[o] & 0xFFFF;
            int b = m.tri[o + 1] & 0xFFFF;
            int c = m.tri[o + 2] & 0xFFFF;
            if (a >= vc || b >= vc || c >= vc) continue;
            if (a == b || b == c || a == c) continue;
            tri[validTris * 3] = a;
            tri[validTris * 3 + 1] = b;
            tri[validTris * 3 + 2] = c;
            validTris++;
        }
        if (validTris == 0) return MeshData.empty();

        // 2) 建无向边表：边号 + 两个端点 + 被几个三角形使用 + 两个对角顶点
        int maxEdges = validTris * 3;
        HashMap<Long, Integer> edgeMap = new HashMap<Long, Integer>(maxEdges * 2 + 1);
        int[] edgeA = new int[maxEdges];
        int[] edgeB = new int[maxEdges];
        int[] edgeUse = new int[maxEdges];
        int[] edgeOppA = new int[maxEdges];
        int[] edgeOppB = new int[maxEdges];
        int[] triEdge = new int[validTris * 3];
        int edgeCount = 0;
        for (int t = 0; t < validTris; t++) {
            int a = tri[t * 3];
            int b = tri[t * 3 + 1];
            int c = tri[t * 3 + 2];
            int e0 = addEdge(edgeMap, edgeA, edgeB, edgeUse, edgeOppA, edgeOppB, edgeCount, a, b, c);
            if (e0 >= edgeCount) edgeCount = e0 + 1;
            int e1 = addEdge(edgeMap, edgeA, edgeB, edgeUse, edgeOppA, edgeOppB, edgeCount, b, c, a);
            if (e1 >= edgeCount) edgeCount = e1 + 1;
            int e2 = addEdge(edgeMap, edgeA, edgeB, edgeUse, edgeOppA, edgeOppB, edgeCount, c, a, b);
            if (e2 >= edgeCount) edgeCount = e2 + 1;
            triEdge[t * 3] = e0;
            triEdge[t * 3 + 1] = e1;
            triEdge[t * 3 + 2] = e2;
        }

        // 3) 每个顶点的邻接表（邻居顶点 + 边号），用来算价数和边界邻居
        int[] deg = new int[vc];
        for (int e = 0; e < edgeCount; e++) {
            deg[edgeA[e]]++;
            deg[edgeB[e]]++;
        }
        int[] off = new int[vc + 1];
        for (int v = 0; v < vc; v++) off[v + 1] = off[v] + deg[v];
        int[] nbrVert = new int[off[vc]];
        int[] nbrEdge = new int[off[vc]];
        int[] fill = new int[vc];
        System.arraycopy(off, 0, fill, 0, vc);
        for (int e = 0; e < edgeCount; e++) {
            int a = edgeA[e];
            int b = edgeB[e];
            nbrVert[fill[a]] = b;
            nbrEdge[fill[a]] = e;
            fill[a]++;
            nbrVert[fill[b]] = a;
            nbrEdge[fill[b]] = e;
            fill[b]++;
        }

        int newCount = vc + edgeCount;
        if (newCount > MAX_VERTICES) {
            throw new IllegalArgumentException("细分后顶点太多: " + newCount);
        }
        float[] pos = new float[newCount * 3];

        // 4) 原顶点的新位置
        for (int v = 0; v < vc; v++) {
            int start = off[v];
            int end = off[v + 1];
            float px = m.pos[v * 3];
            float py = m.pos[v * 3 + 1];
            float pz = m.pos[v * 3 + 2];
            int boundaryEdges = 0;
            float bx = 0f;
            float by = 0f;
            float bz = 0f;
            for (int i = start; i < end; i++) {
                if (edgeUse[nbrEdge[i]] != 1) continue;
                boundaryEdges++;
                int u = nbrVert[i];
                bx += m.pos[u * 3];
                by += m.pos[u * 3 + 1];
                bz += m.pos[u * 3 + 2];
            }
            int o = v * 3;
            if (boundaryEdges == 2) {
                // 边界顶点：3/4 * P + 1/8 * (两个边界邻居)
                pos[o] = 0.75f * px + 0.125f * bx;
                pos[o + 1] = 0.75f * py + 0.125f * by;
                pos[o + 2] = 0.75f * pz + 0.125f * bz;
            } else if (end - start >= 3) {
                // 内部顶点：标准 Loop 权重
                int k = end - start;
                float beta = loopBeta(k);
                float sx = 0f;
                float sy = 0f;
                float sz = 0f;
                for (int i = start; i < end; i++) {
                    int u = nbrVert[i];
                    sx += m.pos[u * 3];
                    sy += m.pos[u * 3 + 1];
                    sz += m.pos[u * 3 + 2];
                }
                float own = 1f - k * beta;
                pos[o] = own * px + beta * sx;
                pos[o + 1] = own * py + beta * sy;
                pos[o + 2] = own * pz + beta * sz;
            } else {
                // 价数不足 3 的孤点（比如一条悬空边），位置不动
                pos[o] = px;
                pos[o + 1] = py;
                pos[o + 2] = pz;
            }
        }

        // 5) 每条边生成一个新顶点
        for (int e = 0; e < edgeCount; e++) {
            int a = edgeA[e];
            int b = edgeB[e];
            int o = (vc + e) * 3;
            float ax = m.pos[a * 3];
            float ay = m.pos[a * 3 + 1];
            float az = m.pos[a * 3 + 2];
            float bx = m.pos[b * 3];
            float by = m.pos[b * 3 + 1];
            float bz = m.pos[b * 3 + 2];
            if (edgeUse[e] == 2 && edgeOppA[e] >= 0 && edgeOppB[e] >= 0) {
                // 内部边：3/8 * (A+B) + 1/8 * (C+D)
                int c = edgeOppA[e];
                int d = edgeOppB[e];
                pos[o] = 0.375f * (ax + bx) + 0.125f * (m.pos[c * 3] + m.pos[d * 3]);
                pos[o + 1] = 0.375f * (ay + by) + 0.125f * (m.pos[c * 3 + 1] + m.pos[d * 3 + 1]);
                pos[o + 2] = 0.375f * (az + bz) + 0.125f * (m.pos[c * 3 + 2] + m.pos[d * 3 + 2]);
            } else {
                // 边界边：取中点，边界保持直线，不会越分越缩
                pos[o] = 0.5f * (ax + bx);
                pos[o + 1] = 0.5f * (ay + by);
                pos[o + 2] = 0.5f * (az + bz);
            }
        }

        // 6) 每个三角形拆成 4 个，绕序与原三角形一致
        short[] out = new short[validTris * 4 * 3];
        int k = 0;
        for (int t = 0; t < validTris; t++) {
            int a = tri[t * 3];
            int b = tri[t * 3 + 1];
            int c = tri[t * 3 + 2];
            int ab = vc + triEdge[t * 3];
            int bc = vc + triEdge[t * 3 + 1];
            int ca = vc + triEdge[t * 3 + 2];
            out[k++] = (short) a;
            out[k++] = (short) ab;
            out[k++] = (short) ca;
            out[k++] = (short) ab;
            out[k++] = (short) b;
            out[k++] = (short) bc;
            out[k++] = (short) ca;
            out[k++] = (short) bc;
            out[k++] = (short) c;
            out[k++] = (short) ab;
            out[k++] = (short) bc;
            out[k++] = (short) ca;
        }
        return new MeshData(pos, out);
    }

    /**
     * 内部顶点权重的 beta：beta = (5/8 - (3/8 + 1/4 * cos(2π/k))^2) / k。
     * 价数 3 时约 0.1875，价数 6 时约 0.0625，价数越大越贴近原位置。
     */
    private static float loopBeta(int valence) {
        float x = 0.375f + 0.25f * (float) Math.cos(2.0 * Math.PI / valence);
        return (0.625f - x * x) / valence;
    }

    /**
     * 把无向边 (a,b) 记进边表；如果已存在就把使用次数加 1、补上对角顶点 c。
     * 返回边号（新边就是调用时传进来的 count）。
     */
    private static int addEdge(HashMap<Long, Integer> map, int[] edgeA, int[] edgeB,
                               int[] edgeUse, int[] edgeOppA, int[] edgeOppB,
                               int count, int a, int b, int c) {
        long key = edgeKey(a, b);
        Integer found = map.get(Long.valueOf(key));
        if (found == null) {
            map.put(Long.valueOf(key), Integer.valueOf(count));
            edgeA[count] = a;
            edgeB[count] = b;
            edgeUse[count] = 1;
            edgeOppA[count] = c;
            edgeOppB[count] = -1;
            return count;
        }
        int id = found.intValue();
        if (edgeUse[id] < 2) {
            edgeUse[id] = edgeUse[id] + 1;
            if (edgeOppA[id] < 0) edgeOppA[id] = c;
            else if (edgeOppB[id] < 0) edgeOppB[id] = c;
        }
        return id;
    }

    /** 无向边 key：小索引放高位、大索引放低位。 */
    private static long edgeKey(int a, int b) {
        int lo = a < b ? a : b;
        int hi = a < b ? b : a;
        return ((long) lo << 32) | (hi & 0xFFFFFFFFL);
    }
}
