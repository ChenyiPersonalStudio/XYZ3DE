package cn.cyps.xyz3d.editor;

import cn.cyps.xyz3d.engine.MeshData;

import java.util.HashMap;

/**
 * 布尔运算：体素有符号距离场（SDF） + Marching Cubes。
 *
 * 做法：
 * 1) 取 a、b 包围盒的并集，四周留 12.5% 余量，按 resolution 建一个立方体采样网格；
 * 2) 每个采样点算两个网格的有符号距离（最近三角形距离 + 射线奇偶判内外），
 *    再按运算组合：并 = min、交 = max、减 = max(a, -b)；
 * 3) 标准 Marching Cubes（256 表）在网格上抽等值面，顶点按全局网格边焊接，
 *    得到封闭三角网格。
 *
 * 纯 Java，不 import android，可以桌面 JVM 跑 tools/BooleanTest.java。
 * 分辨率夹在 32..96：再高对手机内存/耗时都不划算。
 */
public final class BooleanMesh {

    public static final int UNION = 0;
    public static final int SUBTRACT = 1;
    public static final int INTERSECT = 2;

    /** 每轴最少采样点数 */
    private static final int MIN_RESOLUTION = 32;
    /** 每轴最多采样点数：96³ 约 88 万个点，再大手机内存/耗时都不划算 */
    private static final int MAX_RESOLUTION = 96;
    /** 包围盒每边再留的余量比例：保证等值面不会贴到采样网格边界上，结果才封闭 */
    private static final float PADDING = 0.125f;
    /** MeshData 的三角形索引用 short 存，顶点数超过这个数就没法表示了 */
    private static final int MAX_VERTICES = 65535;

    /** 射线内外判定用的小离轴分量：避免射线正好穿过三角形棱/顶点时奇偶判错 */
    private static final float RAY_DX = 1f;
    private static final float RAY_DY = 1.2345e-4f;
    private static final float RAY_DZ = 2.3456e-4f;

    /** 射线求交的 t 下限：比它小的算射线起点自身，不计数 */
    private static final float RAY_EPS = 1e-6f;

    /** 立方体 8 个角相对格点的偏移（标准 MC 角点顺序：0..3 底层，4..7 顶层） */
    private static final int[] CORNER_DX = { 0, 1, 1, 0, 0, 1, 1, 0 };
    private static final int[] CORNER_DY = { 0, 0, 1, 1, 0, 0, 1, 1 };
    private static final int[] CORNER_DZ = { 0, 0, 0, 0, 1, 1, 1, 1 };

    /** 12 条边两端的角点编号（标准 MC 边顺序） */
    private static final int[] EDGE_CORNER_A = { 0, 1, 2, 3, 4, 5, 6, 7, 0, 1, 2, 3 };
    private static final int[] EDGE_CORNER_B = { 1, 2, 3, 0, 5, 6, 7, 4, 4, 5, 6, 7 };

    private BooleanMesh() {}

    /**
     * 用体素有符号距离场做布尔，再 Marching Cubes 生成三角网格。
     * 两个网格都按世界坐标处理（调用方自己把矩阵乘进顶点）；分辨率最多 96³，
     * 失败抛中文 IllegalArgumentException。空网格参与运算时返回 MeshData.empty()。
     */
    public static MeshData apply(MeshData a, MeshData b, int op, int resolution) {
        if (a == null || b == null) throw new IllegalArgumentException("布尔运算需要两个有效网格");
        if (op != UNION && op != SUBTRACT && op != INTERSECT) {
            throw new IllegalArgumentException("未知的布尔运算类型: " + op);
        }
        if (resolution <= 0) throw new IllegalArgumentException("体素分辨率必须大于 0");
        if (a.triangleCount() == 0 || b.triangleCount() == 0) return MeshData.empty();

        Query qa = new Query(a);
        Query qb = new Query(b);
        float[] ba = qa.bounds;
        float[] bb = qb.bounds;
        float minx = Math.min(ba[0], bb[0]);
        float miny = Math.min(ba[1], bb[1]);
        float minz = Math.min(ba[2], bb[2]);
        float maxx = Math.max(ba[3], bb[3]);
        float maxy = Math.max(ba[4], bb[4]);
        float maxz = Math.max(ba[5], bb[5]);
        float extent = Math.max(maxx - minx, Math.max(maxy - miny, maxz - minz));
        if (extent < 1e-6f) return MeshData.empty();

        // resolution = 每轴采样点数（夹在 32..96，保证不超过 96³ 个采样点）
        int samples = resolution;
        if (samples < MIN_RESOLUTION) samples = MIN_RESOLUTION;
        if (samples > MAX_RESOLUTION) samples = MAX_RESOLUTION;
        int cells = samples - 1;
        float side = extent * (1f + PADDING * 2f);
        float h = side / cells;
        float ox = (minx + maxx) * 0.5f - side * 0.5f;
        float oy = (miny + maxy) * 0.5f - side * 0.5f;
        float oz = (minz + maxz) * 0.5f - side * 0.5f;

        // 1) 采样组合后的有符号距离场（负 = 在结果实体内部）
        float[] field = new float[samples * samples * samples];
        for (int k = 0; k < samples; k++) {
            float z = oz + k * h;
            for (int j = 0; j < samples; j++) {
                float y = oy + j * h;
                int rowBase = (k * samples + j) * samples;
                for (int i = 0; i < samples; i++) {
                    float x = ox + i * h;
                    float da = signedDistance(qa, x, y, z);
                    float db = signedDistance(qb, x, y, z);
                    float v;
                    if (op == UNION) v = da < db ? da : db;
                    else if (op == SUBTRACT) v = da > -db ? da : -db;
                    else v = da > db ? da : db;
                    field[rowBase + i] = v;
                }
            }
        }

        // 2) Marching Cubes 抽等值面
        return extract(field, samples, ox, oy, oz, h);
    }

    /* ------------------------------------------------------------ Marching Cubes */

    /** 在标量场上抽 0 等值面；顶点按全局网格边焊接，三角形去重后输出封闭网格。 */
    private static MeshData extract(float[] field, int samples, float ox, float oy, float oz, float h) {
        float[] verts = new float[3 * 4096];
        int vertexCount = 0;
        short[] tris = new short[3 * 4096];
        int triCount = 0;
        HashMap<Long, Integer> edgeVertex = new HashMap<Long, Integer>();
        int[] cornerIndex = new int[8];
        float[] cornerValue = new float[8];
        int[] edgeVert = new int[12];
        int cellCount = samples - 1;
        for (int k = 0; k < cellCount; k++) {
            for (int j = 0; j < cellCount; j++) {
                for (int i = 0; i < cellCount; i++) {
                    for (int c = 0; c < 8; c++) {
                        int ci = i + CORNER_DX[c];
                        int cj = j + CORNER_DY[c];
                        int ck = k + CORNER_DZ[c];
                        int si = ci + samples * (cj + samples * ck);
                        cornerIndex[c] = si;
                        cornerValue[c] = field[si];
                    }
                    int cubeIndex = 0;
                    for (int c = 0; c < 8; c++) {
                        if (cornerValue[c] < 0f) cubeIndex |= (1 << c);
                    }
                    int edgeMask = EDGE_TABLE[cubeIndex];
                    if (edgeMask == 0) continue;

                    for (int e = 0; e < 12; e++) {
                        if ((edgeMask & (1 << e)) == 0) {
                            edgeVert[e] = -1;
                            continue;
                        }
                        int ca = EDGE_CORNER_A[e];
                        int cb = EDGE_CORNER_B[e];
                        int sa = cornerIndex[ca];
                        int sb = cornerIndex[cb];
                        int lo = sa < sb ? sa : sb;
                        int hi = sa < sb ? sb : sa;
                        Long key = Long.valueOf(((long) lo << 32) | (hi & 0xFFFFFFFFL));
                        Integer cached = edgeVertex.get(key);
                        if (cached != null) {
                            edgeVert[e] = cached.intValue();
                            continue;
                        }
                        if (vertexCount >= MAX_VERTICES) {
                            throw new IllegalArgumentException(
                                    "布尔结果顶点太多（超过 " + MAX_VERTICES + " 个），请降低分辨率");
                        }
                        float va = cornerValue[ca];
                        float vb = cornerValue[cb];
                        float t = (0f - va) / (vb - va);
                        float ax = ox + (i + CORNER_DX[ca]) * h;
                        float ay = oy + (j + CORNER_DY[ca]) * h;
                        float az = oz + (k + CORNER_DZ[ca]) * h;
                        float bx = ox + (i + CORNER_DX[cb]) * h;
                        float by = oy + (j + CORNER_DY[cb]) * h;
                        float bz = oz + (k + CORNER_DZ[cb]) * h;
                        if ((vertexCount + 1) * 3 > verts.length) verts = growFloat(verts);
                        int vo = vertexCount * 3;
                        verts[vo] = ax + (bx - ax) * t;
                        verts[vo + 1] = ay + (by - ay) * t;
                        verts[vo + 2] = az + (bz - az) * t;
                        edgeVertex.put(key, Integer.valueOf(vertexCount));
                        edgeVert[e] = vertexCount;
                        vertexCount++;
                    }

                    int base = cubeIndex * 16;
                    for (int f = 0; f < 15; f += 3) {
                        int e0 = TRI_TABLE[base + f];
                        if (e0 < 0) break;
                        int e1 = TRI_TABLE[base + f + 1];
                        int e2 = TRI_TABLE[base + f + 2];
                        int v0 = edgeVert[e0];
                        int v1 = edgeVert[e1];
                        int v2 = edgeVert[e2];
                        if (v0 < 0 || v1 < 0 || v2 < 0) continue;
                        if (v0 == v1 || v1 == v2 || v0 == v2) continue; // 退化三角形
                        if (triCount * 3 + 3 > tris.length) tris = growShort(tris);
                        tris[triCount * 3] = (short) v0;
                        tris[triCount * 3 + 1] = (short) v1;
                        tris[triCount * 3 + 2] = (short) v2;
                        triCount++;
                    }
                }
            }
        }
        if (triCount == 0) return MeshData.empty();

        if (vertexCount * 3 != verts.length) {
            float[] trimmedVerts = new float[vertexCount * 3];
            System.arraycopy(verts, 0, trimmedVerts, 0, vertexCount * 3);
            verts = trimmedVerts;
        }
        if (triCount * 3 != tris.length) {
            short[] trimmedTris = new short[triCount * 3];
            System.arraycopy(tris, 0, trimmedTris, 0, triCount * 3);
            tris = trimmedTris;
        }
        return orientOutward(new MeshData(verts, tris));
    }

    /** 让三角形绕序朝外：有向体积为负就把所有三角形翻过来（表的方向约定不依赖记忆）。 */
    private static MeshData orientOutward(MeshData m) {
        double volume = 0.0;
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
            double crossX = by * cz - bz * cy;
            double crossY = bz * cx - bx * cz;
            double crossZ = bx * cy - by * cx;
            volume += (ax * crossX + ay * crossY + az * crossZ) / 6.0;
        }
        if (volume >= 0.0) return m;
        short[] tri = new short[m.tri.length];
        for (int t = 0; t < m.triangleCount(); t++) {
            int o = t * 3;
            tri[o] = m.tri[o];
            tri[o + 1] = m.tri[o + 2];
            tri[o + 2] = m.tri[o + 1];
        }
        return new MeshData(m.pos, tri);
    }

    private static float[] growFloat(float[] arr) {
        float[] out = new float[arr.length * 2];
        System.arraycopy(arr, 0, out, 0, arr.length);
        return out;
    }

    private static short[] growShort(short[] arr) {
        short[] out = new short[arr.length * 2];
        System.arraycopy(arr, 0, out, 0, arr.length);
        return out;
    }

    /* ------------------------------------------------------------ 有符号距离 */

    /**
     * 包围盒外直接返回到包围盒的（正）距离，省掉逐三角形计算；
     * 盒内用"最近三角形距离 + 射线奇偶判内外"。
     */
    private static float signedDistance(Query q, float x, float y, float z) {
        float[] b = q.bounds;
        if (x < b[0] || x > b[3] || y < b[1] || y > b[4] || z < b[2] || z > b[5]) {
            return boxDistance(b, x, y, z);
        }
        float dist = nearestDistance(q, x, y, z);
        return rayInside(q, x, y, z) ? -dist : dist;
    }

    /** 点到轴对齐包围盒的距离（盒内为 0）。 */
    private static float boxDistance(float[] b, float x, float y, float z) {
        float dx = x < b[0] ? b[0] - x : (x > b[3] ? x - b[3] : 0f);
        float dy = y < b[1] ? b[1] - y : (y > b[4] ? y - b[4] : 0f);
        float dz = z < b[2] ? b[2] - z : (z > b[5] ? z - b[5] : 0f);
        return (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** 到网格所有三角形的最短距离；三角形包围盒到点距离是下界，先拿它剪枝。 */
    private static float nearestDistance(Query q, float x, float y, float z) {
        float best = Float.MAX_VALUE;
        int triCount = q.mesh.triangleCount();
        for (int t = 0; t < triCount; t++) {
            int tb = t * 6;
            if (q.triBounds[tb] > q.triBounds[tb + 3]) continue; // 坏三角形
            float dx = axisGap(x, q.triBounds[tb], q.triBounds[tb + 3]);
            float dy = axisGap(y, q.triBounds[tb + 1], q.triBounds[tb + 4]);
            float dz = axisGap(z, q.triBounds[tb + 2], q.triBounds[tb + 5]);
            if (dx * dx + dy * dy + dz * dz >= best) continue;
            float d = pointTriangleDistanceSq(q.mesh, t, x, y, z);
            if (d < best) best = d;
        }
        if (best == Float.MAX_VALUE) return 0f;
        return (float) Math.sqrt(best);
    }

    private static float axisGap(float v, float min, float max) {
        if (v < min) return min - v;
        if (v > max) return v - max;
        return 0f;
    }

    /** 点到三角形最近点距离的平方（Ericson 的区域判定算法）。 */
    private static float pointTriangleDistanceSq(MeshData m, int tri, float px, float py, float pz) {
        int o = tri * 3;
        int ia = m.tri[o] & 0xFFFF;
        int ib = m.tri[o + 1] & 0xFFFF;
        int ic = m.tri[o + 2] & 0xFFFF;
        int ao = ia * 3;
        int bo = ib * 3;
        int co = ic * 3;
        float ax = m.pos[ao];
        float ay = m.pos[ao + 1];
        float az = m.pos[ao + 2];
        float abx = m.pos[bo] - ax;
        float aby = m.pos[bo + 1] - ay;
        float abz = m.pos[bo + 2] - az;
        float acx = m.pos[co] - ax;
        float acy = m.pos[co + 1] - ay;
        float acz = m.pos[co + 2] - az;
        float apx = px - ax;
        float apy = py - ay;
        float apz = pz - az;
        float d1 = abx * apx + aby * apy + abz * apz;
        float d2 = acx * apx + acy * apy + acz * apz;
        if (d1 <= 0f && d2 <= 0f) return apx * apx + apy * apy + apz * apz;

        float bpx = px - m.pos[bo];
        float bpy = py - m.pos[bo + 1];
        float bpz = pz - m.pos[bo + 2];
        float d3 = abx * bpx + aby * bpy + abz * bpz;
        float d4 = acx * bpx + acy * bpy + acz * bpz;
        if (d3 >= 0f && d4 <= d3) return bpx * bpx + bpy * bpy + bpz * bpz;

        float vc = d1 * d4 - d3 * d2;
        if (vc <= 0f && d1 >= 0f && d3 <= 0f) {
            float v = d1 / (d1 - d3);
            float qx = apx - v * abx;
            float qy = apy - v * aby;
            float qz = apz - v * abz;
            return qx * qx + qy * qy + qz * qz;
        }

        float cpx = px - m.pos[co];
        float cpy = py - m.pos[co + 1];
        float cpz = pz - m.pos[co + 2];
        float d5 = abx * cpx + aby * cpy + abz * cpz;
        float d6 = acx * cpx + acy * cpy + acz * cpz;
        if (d6 >= 0f && d5 <= d6) return cpx * cpx + cpy * cpy + cpz * cpz;

        float vb = d5 * d2 - d1 * d6;
        if (vb <= 0f && d2 >= 0f && d6 <= 0f) {
            float w = d2 / (d2 - d6);
            float qx = apx - w * acx;
            float qy = apy - w * acy;
            float qz = apz - w * acz;
            return qx * qx + qy * qy + qz * qz;
        }

        float va = d3 * d6 - d5 * d4;
        if (va <= 0f && (d4 - d3) >= 0f && (d5 - d6) >= 0f) {
            float w = (d4 - d3) / ((d4 - d3) + (d5 - d6));
            float qx = bpx - w * (m.pos[co] - m.pos[bo]);
            float qy = bpy - w * (m.pos[co + 1] - m.pos[bo + 1]);
            float qz = bpz - w * (m.pos[co + 2] - m.pos[bo + 2]);
            return qx * qx + qy * qy + qz * qz;
        }

        float denom = va + vb + vc;
        if (denom < 1e-12f) {
            // 退化三角形：退化成三条线段，取最近距离
            float best = segmentDistanceSq(px, py, pz, ax, ay, az, m.pos[bo], m.pos[bo + 1], m.pos[bo + 2]);
            float d = segmentDistanceSq(px, py, pz, m.pos[bo], m.pos[bo + 1], m.pos[bo + 2],
                    m.pos[co], m.pos[co + 1], m.pos[co + 2]);
            if (d < best) best = d;
            d = segmentDistanceSq(px, py, pz, m.pos[co], m.pos[co + 1], m.pos[co + 2], ax, ay, az);
            if (d < best) best = d;
            return best;
        }
        float inv = 1f / denom;
        float v = vb * inv;
        float w = vc * inv;
        float qx = apx - (v * abx + w * acx);
        float qy = apy - (v * aby + w * acy);
        float qz = apz - (v * abz + w * acz);
        return qx * qx + qy * qy + qz * qz;
    }

    private static float segmentDistanceSq(float px, float py, float pz,
                                           float ax, float ay, float az,
                                           float bx, float by, float bz) {
        float abx = bx - ax;
        float aby = by - ay;
        float abz = bz - az;
        float len2 = abx * abx + aby * aby + abz * abz;
        float t = 0f;
        if (len2 > 1e-12f) {
            t = ((px - ax) * abx + (py - ay) * aby + (pz - az) * abz) / len2;
            if (t < 0f) t = 0f;
            else if (t > 1f) t = 1f;
        }
        float qx = px - (ax + t * abx);
        float qy = py - (ay + t * aby);
        float qz = pz - (az + t * abz);
        return qx * qx + qy * qy + qz * qz;
    }

    /** 射线奇偶判点在不在网格内部：命中次数是奇数就算内部。 */
    private static boolean rayInside(Query q, float ox, float oy, float oz) {
        MeshData m = q.mesh;
        int triCount = m.triangleCount();
        int hits = 0;
        for (int t = 0; t < triCount; t++) {
            int o = t * 3;
            int ia = m.tri[o] & 0xFFFF;
            int ib = m.tri[o + 1] & 0xFFFF;
            int ic = m.tri[o + 2] & 0xFFFF;
            int ao = ia * 3;
            int bo = ib * 3;
            int co = ic * 3;
            float ax = m.pos[ao];
            float ay = m.pos[ao + 1];
            float az = m.pos[ao + 2];
            float e1x = m.pos[bo] - ax;
            float e1y = m.pos[bo + 1] - ay;
            float e1z = m.pos[bo + 2] - az;
            float e2x = m.pos[co] - ax;
            float e2y = m.pos[co + 1] - ay;
            float e2z = m.pos[co + 2] - az;
            // Möller–Trumbore：射线起点 = 采样点，方向固定（双面求交，不做背面剔除）
            float px = RAY_DY * e2z - RAY_DZ * e2y;
            float py = RAY_DZ * e2x - RAY_DX * e2z;
            float pz = RAY_DX * e2y - RAY_DY * e2x;
            float det = e1x * px + e1y * py + e1z * pz;
            if (det > -1e-12f && det < 1e-12f) continue;
            float invDet = 1f / det;
            float tvx = ox - ax;
            float tvy = oy - ay;
            float tvz = oz - az;
            float u = (tvx * px + tvy * py + tvz * pz) * invDet;
            if (u < 0f || u > 1f) continue;
            float qx = tvy * e1z - tvz * e1y;
            float qy = tvz * e1x - tvx * e1z;
            float qz = tvx * e1y - tvy * e1x;
            float v = (RAY_DX * qx + RAY_DY * qy + RAY_DZ * qz) * invDet;
            if (v < 0f || u + v > 1f) continue;
            float tHit = (e2x * qx + e2y * qy + e2z * qz) * invDet;
            if (tHit > RAY_EPS) hits++;
        }
        return (hits & 1) == 1;
    }

    /* ------------------------------------------------------------ 网格查询缓存 */

    /** 一个输入网格的查询缓存：包围盒 + 每个三角形的包围盒（距离剪枝用）。 */
    private static final class Query {
        final MeshData mesh;
        final float[] bounds;
        final float[] triBounds;

        Query(MeshData mesh) {
            this.mesh = mesh;
            this.bounds = mesh.bounds();
            int triCount = mesh.triangleCount();
            int vc = mesh.vertexCount();
            this.triBounds = new float[triCount * 6];
            for (int t = 0; t < triCount; t++) {
                int o = t * 3;
                int ia = mesh.tri[o] & 0xFFFF;
                int ib = mesh.tri[o + 1] & 0xFFFF;
                int ic = mesh.tri[o + 2] & 0xFFFF;
                int tb = t * 6;
                if (ia >= vc || ib >= vc || ic >= vc) {
                    // 坏三角形：包围盒反向，距离搜索时跳过
                    triBounds[tb] = 1f;
                    triBounds[tb + 1] = 1f;
                    triBounds[tb + 2] = 1f;
                    triBounds[tb + 3] = -1f;
                    triBounds[tb + 4] = -1f;
                    triBounds[tb + 5] = -1f;
                    continue;
                }
                int ao = ia * 3;
                int bo = ib * 3;
                int co = ic * 3;
                triBounds[tb] = Math.min(mesh.pos[ao], Math.min(mesh.pos[bo], mesh.pos[co]));
                triBounds[tb + 1] = Math.min(mesh.pos[ao + 1], Math.min(mesh.pos[bo + 1], mesh.pos[co + 1]));
                triBounds[tb + 2] = Math.min(mesh.pos[ao + 2], Math.min(mesh.pos[bo + 2], mesh.pos[co + 2]));
                triBounds[tb + 3] = Math.max(mesh.pos[ao], Math.max(mesh.pos[bo], mesh.pos[co]));
                triBounds[tb + 4] = Math.max(mesh.pos[ao + 1], Math.max(mesh.pos[bo + 1], mesh.pos[co + 1]));
                triBounds[tb + 5] = Math.max(mesh.pos[ao + 2], Math.max(mesh.pos[bo + 2], mesh.pos[co + 2]));
            }
        }
    }

    /* ------------------------------------------------------------ 经典 MC 表 */

    /** 256 个 case 的边掩码：第 bit 位表示第 bit 条边有等值面穿过。 */
    private static final int[] EDGE_TABLE = {
            0x000, 0x109, 0x203, 0x30a, 0x406, 0x50f, 0x605, 0x70c,
            0x80c, 0x905, 0xa0f, 0xb06, 0xc0a, 0xd03, 0xe09, 0xf00,
            0x190, 0x099, 0x393, 0x29a, 0x596, 0x49f, 0x795, 0x69c,
            0x99c, 0x895, 0xb9f, 0xa96, 0xd9a, 0xc93, 0xf99, 0xe90,
            0x230, 0x339, 0x033, 0x13a, 0x636, 0x73f, 0x435, 0x53c,
            0xa3c, 0xb35, 0x83f, 0x936, 0xe3a, 0xf33, 0xc39, 0xd30,
            0x3a0, 0x2a9, 0x1a3, 0x0aa, 0x7a6, 0x6af, 0x5a5, 0x4ac,
            0xbac, 0xaa5, 0x9af, 0x8a6, 0xfaa, 0xea3, 0xda9, 0xca0,
            0x460, 0x569, 0x663, 0x76a, 0x066, 0x16f, 0x265, 0x36c,
            0xc6c, 0xd65, 0xe6f, 0xf66, 0x86a, 0x963, 0xa69, 0xb60,
            0x5f0, 0x4f9, 0x7f3, 0x6fa, 0x1f6, 0x0ff, 0x3f5, 0x2fc,
            0xdfc, 0xcf5, 0xfff, 0xef6, 0x9fa, 0x8f3, 0xbf9, 0xaf0,
            0x650, 0x759, 0x453, 0x55a, 0x256, 0x35f, 0x055, 0x15c,
            0xe5c, 0xf55, 0xc5f, 0xd56, 0xa5a, 0xb53, 0x859, 0x950,
            0x7c0, 0x6c9, 0x5c3, 0x4ca, 0x3c6, 0x2cf, 0x1c5, 0x0cc,
            0xfcc, 0xec5, 0xdcf, 0xcc6, 0xbca, 0xac3, 0x9c9, 0x8c0,
            0x8c0, 0x9c9, 0xac3, 0xbca, 0xcc6, 0xdcf, 0xec5, 0xfcc,
            0x0cc, 0x1c5, 0x2cf, 0x3c6, 0x4ca, 0x5c3, 0x6c9, 0x7c0,
            0x950, 0x859, 0xb53, 0xa5a, 0xd56, 0xc5f, 0xf55, 0xe5c,
            0x15c, 0x055, 0x35f, 0x256, 0x55a, 0x453, 0x759, 0x650,
            0xaf0, 0xbf9, 0x8f3, 0x9fa, 0xef6, 0xfff, 0xcf5, 0xdfc,
            0x2fc, 0x3f5, 0x0ff, 0x1f6, 0x6fa, 0x7f3, 0x4f9, 0x5f0,
            0xb60, 0xa69, 0x963, 0x86a, 0xf66, 0xe6f, 0xd65, 0xc6c,
            0x36c, 0x265, 0x16f, 0x066, 0x76a, 0x663, 0x569, 0x460,
            0xca0, 0xda9, 0xea3, 0xfaa, 0x8a6, 0x9af, 0xaa5, 0xbac,
            0x4ac, 0x5a5, 0x6af, 0x7a6, 0x0aa, 0x1a3, 0x2a9, 0x3a0,
            0xd30, 0xc39, 0xf33, 0xe3a, 0x936, 0x83f, 0xb35, 0xa3c,
            0x53c, 0x435, 0x73f, 0x636, 0x13a, 0x033, 0x339, 0x230,
            0xe90, 0xf99, 0xc93, 0xd9a, 0xa96, 0xb9f, 0x895, 0x99c,
            0x69c, 0x795, 0x49f, 0x596, 0x29a, 0x393, 0x099, 0x190,
            0xf00, 0xe09, 0xd03, 0xc0a, 0xb06, 0xa0f, 0x905, 0x80c,
            0x70c, 0x605, 0x50f, 0x406, 0x30a, 0x203, 0x109, 0x000,
    };

    /**
     * 经典 Marching Cubes 三角表：256 个 case × 16 个边号，每 3 个一组构成一个三角形，
     * -1 表示该 case 的三角形到此结束。数据和上面的边顺序约定配套（Paul Bourke 标准表）。
     */
    private static final int[] TRI_TABLE = {
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 0
            0, 8, 3, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 1
            0, 1, 9, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 2
            1, 8, 3, 9, 8, 1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 3
            1, 2, 10, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 4
            0, 8, 3, 1, 2, 10, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 5
            9, 2, 10, 0, 2, 9, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 6
            2, 8, 3, 2, 10, 8, 10, 9, 8, -1, -1, -1, -1, -1, -1, -1, // 7
            3, 11, 2, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 8
            0, 11, 2, 8, 11, 0, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 9
            1, 9, 0, 2, 3, 11, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 10
            1, 11, 2, 1, 9, 11, 9, 8, 11, -1, -1, -1, -1, -1, -1, -1, // 11
            3, 10, 1, 11, 10, 3, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 12
            0, 10, 1, 0, 8, 10, 8, 11, 10, -1, -1, -1, -1, -1, -1, -1, // 13
            3, 9, 0, 3, 11, 9, 11, 10, 9, -1, -1, -1, -1, -1, -1, -1, // 14
            9, 8, 10, 10, 8, 11, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 15
            4, 7, 8, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 16
            4, 3, 0, 7, 3, 4, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 17
            0, 1, 9, 8, 4, 7, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 18
            4, 1, 9, 4, 7, 1, 7, 3, 1, -1, -1, -1, -1, -1, -1, -1, // 19
            1, 2, 10, 8, 4, 7, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 20
            3, 4, 7, 3, 0, 4, 1, 2, 10, -1, -1, -1, -1, -1, -1, -1, // 21
            9, 2, 10, 9, 0, 2, 8, 4, 7, -1, -1, -1, -1, -1, -1, -1, // 22
            2, 10, 9, 2, 9, 7, 2, 7, 3, 7, 9, 4, -1, -1, -1, -1, // 23
            8, 4, 7, 3, 11, 2, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 24
            11, 4, 7, 11, 2, 4, 2, 0, 4, -1, -1, -1, -1, -1, -1, -1, // 25
            9, 0, 1, 8, 4, 7, 2, 3, 11, -1, -1, -1, -1, -1, -1, -1, // 26
            4, 7, 11, 9, 4, 11, 9, 11, 2, 9, 2, 1, -1, -1, -1, -1, // 27
            3, 10, 1, 3, 11, 10, 7, 8, 4, -1, -1, -1, -1, -1, -1, -1, // 28
            1, 11, 10, 1, 4, 11, 1, 0, 4, 7, 11, 4, -1, -1, -1, -1, // 29
            4, 7, 8, 9, 0, 11, 9, 11, 10, 11, 0, 3, -1, -1, -1, -1, // 30
            4, 7, 11, 4, 11, 9, 9, 11, 10, -1, -1, -1, -1, -1, -1, -1, // 31
            9, 5, 4, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 32
            9, 5, 4, 0, 8, 3, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 33
            0, 5, 4, 1, 5, 0, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 34
            8, 5, 4, 8, 3, 5, 3, 1, 5, -1, -1, -1, -1, -1, -1, -1, // 35
            1, 2, 10, 9, 5, 4, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 36
            3, 0, 8, 1, 2, 10, 4, 9, 5, -1, -1, -1, -1, -1, -1, -1, // 37
            5, 2, 10, 5, 4, 2, 4, 0, 2, -1, -1, -1, -1, -1, -1, -1, // 38
            2, 10, 5, 3, 2, 5, 3, 5, 4, 3, 4, 8, -1, -1, -1, -1, // 39
            9, 5, 4, 2, 3, 11, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 40
            0, 11, 2, 0, 8, 11, 4, 9, 5, -1, -1, -1, -1, -1, -1, -1, // 41
            0, 5, 4, 0, 1, 5, 2, 3, 11, -1, -1, -1, -1, -1, -1, -1, // 42
            2, 1, 5, 2, 5, 8, 2, 8, 11, 4, 8, 5, -1, -1, -1, -1, // 43
            10, 3, 11, 10, 1, 3, 9, 5, 4, -1, -1, -1, -1, -1, -1, -1, // 44
            4, 9, 5, 0, 8, 1, 8, 10, 1, 8, 11, 10, -1, -1, -1, -1, // 45
            5, 4, 0, 5, 0, 11, 5, 11, 10, 11, 0, 3, -1, -1, -1, -1, // 46
            5, 4, 8, 5, 8, 10, 10, 8, 11, -1, -1, -1, -1, -1, -1, -1, // 47
            9, 7, 8, 5, 7, 9, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 48
            9, 3, 0, 9, 5, 3, 5, 7, 3, -1, -1, -1, -1, -1, -1, -1, // 49
            0, 7, 8, 0, 1, 7, 1, 5, 7, -1, -1, -1, -1, -1, -1, -1, // 50
            1, 5, 3, 3, 5, 7, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 51
            9, 7, 8, 9, 5, 7, 10, 1, 2, -1, -1, -1, -1, -1, -1, -1, // 52
            10, 1, 2, 9, 5, 0, 5, 3, 0, 5, 7, 3, -1, -1, -1, -1, // 53
            8, 0, 2, 8, 2, 5, 8, 5, 7, 10, 5, 2, -1, -1, -1, -1, // 54
            2, 10, 5, 2, 5, 3, 3, 5, 7, -1, -1, -1, -1, -1, -1, -1, // 55
            7, 9, 5, 7, 8, 9, 3, 11, 2, -1, -1, -1, -1, -1, -1, -1, // 56
            9, 5, 7, 9, 7, 2, 9, 2, 0, 2, 7, 11, -1, -1, -1, -1, // 57
            2, 3, 11, 0, 1, 8, 1, 7, 8, 1, 5, 7, -1, -1, -1, -1, // 58
            11, 2, 1, 11, 1, 7, 7, 1, 5, -1, -1, -1, -1, -1, -1, -1, // 59
            9, 5, 8, 8, 5, 7, 10, 1, 3, 10, 3, 11, -1, -1, -1, -1, // 60
            5, 7, 0, 5, 0, 9, 7, 11, 0, 1, 0, 10, 11, 10, 0, -1, // 61
            11, 10, 0, 11, 0, 3, 10, 5, 0, 8, 0, 7, 5, 7, 0, -1, // 62
            11, 10, 5, 7, 11, 5, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 63
            10, 6, 5, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 64
            0, 8, 3, 5, 10, 6, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 65
            9, 0, 1, 5, 10, 6, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 66
            1, 8, 3, 1, 9, 8, 5, 10, 6, -1, -1, -1, -1, -1, -1, -1, // 67
            1, 6, 5, 2, 6, 1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 68
            1, 6, 5, 1, 2, 6, 3, 0, 8, -1, -1, -1, -1, -1, -1, -1, // 69
            9, 6, 5, 9, 0, 6, 0, 2, 6, -1, -1, -1, -1, -1, -1, -1, // 70
            5, 9, 8, 5, 8, 2, 5, 2, 6, 3, 2, 8, -1, -1, -1, -1, // 71
            2, 3, 11, 10, 6, 5, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 72
            11, 0, 8, 11, 2, 0, 10, 6, 5, -1, -1, -1, -1, -1, -1, -1, // 73
            0, 1, 9, 2, 3, 11, 5, 10, 6, -1, -1, -1, -1, -1, -1, -1, // 74
            5, 10, 6, 1, 9, 2, 9, 11, 2, 9, 8, 11, -1, -1, -1, -1, // 75
            6, 3, 11, 6, 5, 3, 5, 1, 3, -1, -1, -1, -1, -1, -1, -1, // 76
            0, 8, 11, 0, 11, 5, 0, 5, 1, 5, 11, 6, -1, -1, -1, -1, // 77
            3, 11, 6, 0, 3, 6, 0, 6, 5, 0, 5, 9, -1, -1, -1, -1, // 78
            6, 5, 9, 6, 9, 11, 11, 9, 8, -1, -1, -1, -1, -1, -1, -1, // 79
            5, 10, 6, 4, 7, 8, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 80
            4, 3, 0, 4, 7, 3, 6, 5, 10, -1, -1, -1, -1, -1, -1, -1, // 81
            1, 9, 0, 5, 10, 6, 8, 4, 7, -1, -1, -1, -1, -1, -1, -1, // 82
            10, 6, 5, 1, 9, 7, 1, 7, 3, 7, 9, 4, -1, -1, -1, -1, // 83
            6, 1, 2, 6, 5, 1, 4, 7, 8, -1, -1, -1, -1, -1, -1, -1, // 84
            1, 2, 5, 5, 2, 6, 3, 0, 4, 3, 4, 7, -1, -1, -1, -1, // 85
            8, 4, 7, 9, 0, 5, 0, 6, 5, 0, 2, 6, -1, -1, -1, -1, // 86
            7, 3, 9, 7, 9, 4, 3, 2, 9, 5, 9, 6, 2, 6, 9, -1, // 87
            3, 11, 2, 7, 8, 4, 10, 6, 5, -1, -1, -1, -1, -1, -1, -1, // 88
            5, 10, 6, 4, 7, 2, 4, 2, 0, 2, 7, 11, -1, -1, -1, -1, // 89
            0, 1, 9, 4, 7, 8, 2, 3, 11, 5, 10, 6, -1, -1, -1, -1, // 90
            9, 2, 1, 9, 11, 2, 9, 4, 11, 7, 11, 4, 5, 10, 6, -1, // 91
            8, 4, 7, 3, 11, 5, 3, 5, 1, 5, 11, 6, -1, -1, -1, -1, // 92
            5, 1, 11, 5, 11, 6, 1, 0, 11, 7, 11, 4, 0, 4, 11, -1, // 93
            0, 5, 9, 0, 6, 5, 0, 3, 6, 11, 6, 3, 8, 4, 7, -1, // 94
            6, 5, 9, 6, 9, 11, 4, 7, 9, 7, 11, 9, -1, -1, -1, -1, // 95
            10, 4, 9, 6, 4, 10, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 96
            4, 10, 6, 4, 9, 10, 0, 8, 3, -1, -1, -1, -1, -1, -1, -1, // 97
            10, 0, 1, 10, 6, 0, 6, 4, 0, -1, -1, -1, -1, -1, -1, -1, // 98
            8, 3, 1, 8, 1, 6, 8, 6, 4, 6, 1, 10, -1, -1, -1, -1, // 99
            1, 4, 9, 1, 2, 4, 2, 6, 4, -1, -1, -1, -1, -1, -1, -1, // 100
            3, 0, 8, 1, 2, 9, 2, 4, 9, 2, 6, 4, -1, -1, -1, -1, // 101
            0, 2, 4, 4, 2, 6, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 102
            8, 3, 2, 8, 2, 4, 4, 2, 6, -1, -1, -1, -1, -1, -1, -1, // 103
            10, 4, 9, 10, 6, 4, 11, 2, 3, -1, -1, -1, -1, -1, -1, -1, // 104
            0, 8, 2, 2, 8, 11, 4, 9, 10, 4, 10, 6, -1, -1, -1, -1, // 105
            3, 11, 2, 0, 1, 6, 0, 6, 4, 6, 1, 10, -1, -1, -1, -1, // 106
            6, 4, 1, 6, 1, 10, 4, 8, 1, 2, 1, 11, 8, 11, 1, -1, // 107
            9, 6, 4, 9, 3, 6, 9, 1, 3, 11, 6, 3, -1, -1, -1, -1, // 108
            8, 11, 1, 8, 1, 0, 11, 6, 1, 9, 1, 4, 6, 4, 1, -1, // 109
            3, 11, 6, 3, 6, 0, 0, 6, 4, -1, -1, -1, -1, -1, -1, -1, // 110
            6, 4, 8, 11, 6, 8, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 111
            7, 10, 6, 7, 8, 10, 8, 9, 10, -1, -1, -1, -1, -1, -1, -1, // 112
            0, 7, 3, 0, 10, 7, 0, 9, 10, 6, 7, 10, -1, -1, -1, -1, // 113
            10, 6, 7, 1, 10, 7, 1, 7, 8, 1, 8, 0, -1, -1, -1, -1, // 114
            10, 6, 7, 10, 7, 1, 1, 7, 3, -1, -1, -1, -1, -1, -1, -1, // 115
            1, 2, 6, 1, 6, 8, 1, 8, 9, 8, 6, 7, -1, -1, -1, -1, // 116
            2, 6, 9, 2, 9, 1, 6, 7, 9, 0, 9, 3, 7, 3, 9, -1, // 117
            7, 8, 0, 7, 0, 6, 6, 0, 2, -1, -1, -1, -1, -1, -1, -1, // 118
            7, 3, 2, 6, 7, 2, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 119
            2, 3, 11, 10, 6, 8, 10, 8, 9, 8, 6, 7, -1, -1, -1, -1, // 120
            2, 0, 7, 2, 7, 11, 0, 9, 7, 6, 7, 10, 9, 10, 7, -1, // 121
            1, 8, 0, 1, 7, 8, 1, 10, 7, 6, 7, 10, 2, 3, 11, -1, // 122
            11, 2, 1, 11, 1, 7, 10, 6, 1, 6, 7, 1, -1, -1, -1, -1, // 123
            8, 9, 6, 8, 6, 7, 9, 1, 6, 11, 6, 3, 1, 3, 6, -1, // 124
            0, 9, 1, 11, 6, 7, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 125
            7, 8, 0, 7, 0, 6, 3, 11, 0, 11, 6, 0, -1, -1, -1, -1, // 126
            7, 11, 6, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 127
            7, 6, 11, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 128
            3, 0, 8, 11, 7, 6, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 129
            0, 1, 9, 11, 7, 6, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 130
            8, 1, 9, 8, 3, 1, 11, 7, 6, -1, -1, -1, -1, -1, -1, -1, // 131
            10, 1, 2, 6, 11, 7, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 132
            1, 2, 10, 3, 0, 8, 6, 11, 7, -1, -1, -1, -1, -1, -1, -1, // 133
            2, 9, 0, 2, 10, 9, 6, 11, 7, -1, -1, -1, -1, -1, -1, -1, // 134
            6, 11, 7, 2, 10, 3, 10, 8, 3, 10, 9, 8, -1, -1, -1, -1, // 135
            7, 2, 3, 6, 2, 7, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 136
            7, 0, 8, 7, 6, 0, 6, 2, 0, -1, -1, -1, -1, -1, -1, -1, // 137
            2, 7, 6, 2, 3, 7, 0, 1, 9, -1, -1, -1, -1, -1, -1, -1, // 138
            1, 6, 2, 1, 8, 6, 1, 9, 8, 8, 7, 6, -1, -1, -1, -1, // 139
            10, 7, 6, 10, 1, 7, 1, 3, 7, -1, -1, -1, -1, -1, -1, -1, // 140
            10, 7, 6, 1, 7, 10, 1, 8, 7, 1, 0, 8, -1, -1, -1, -1, // 141
            0, 3, 7, 0, 7, 10, 0, 10, 9, 6, 10, 7, -1, -1, -1, -1, // 142
            7, 6, 10, 7, 10, 8, 8, 10, 9, -1, -1, -1, -1, -1, -1, -1, // 143
            6, 8, 4, 11, 8, 6, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 144
            3, 6, 11, 3, 0, 6, 0, 4, 6, -1, -1, -1, -1, -1, -1, -1, // 145
            8, 6, 11, 8, 4, 6, 9, 0, 1, -1, -1, -1, -1, -1, -1, -1, // 146
            9, 4, 6, 9, 6, 3, 9, 3, 1, 11, 3, 6, -1, -1, -1, -1, // 147
            6, 8, 4, 6, 11, 8, 2, 10, 1, -1, -1, -1, -1, -1, -1, -1, // 148
            1, 2, 10, 3, 0, 11, 0, 6, 11, 0, 4, 6, -1, -1, -1, -1, // 149
            4, 11, 8, 4, 6, 11, 0, 2, 9, 2, 10, 9, -1, -1, -1, -1, // 150
            10, 9, 3, 10, 3, 2, 9, 4, 3, 11, 3, 6, 4, 6, 3, -1, // 151
            8, 2, 3, 8, 4, 2, 4, 6, 2, -1, -1, -1, -1, -1, -1, -1, // 152
            0, 4, 2, 4, 6, 2, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 153
            1, 9, 0, 2, 3, 4, 2, 4, 6, 4, 3, 8, -1, -1, -1, -1, // 154
            1, 9, 4, 1, 4, 2, 2, 4, 6, -1, -1, -1, -1, -1, -1, -1, // 155
            8, 1, 3, 8, 6, 1, 8, 4, 6, 6, 10, 1, -1, -1, -1, -1, // 156
            10, 1, 0, 10, 0, 6, 6, 0, 4, -1, -1, -1, -1, -1, -1, -1, // 157
            4, 6, 3, 4, 3, 8, 6, 10, 3, 0, 3, 9, 10, 9, 3, -1, // 158
            10, 9, 4, 6, 10, 4, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 159
            4, 9, 5, 7, 6, 11, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 160
            0, 8, 3, 4, 9, 5, 11, 7, 6, -1, -1, -1, -1, -1, -1, -1, // 161
            5, 0, 1, 5, 4, 0, 7, 6, 11, -1, -1, -1, -1, -1, -1, -1, // 162
            11, 7, 6, 8, 3, 4, 3, 5, 4, 3, 1, 5, -1, -1, -1, -1, // 163
            9, 5, 4, 10, 1, 2, 7, 6, 11, -1, -1, -1, -1, -1, -1, -1, // 164
            6, 11, 7, 1, 2, 10, 0, 8, 3, 4, 9, 5, -1, -1, -1, -1, // 165
            7, 6, 11, 5, 4, 10, 4, 2, 10, 4, 0, 2, -1, -1, -1, -1, // 166
            3, 4, 8, 3, 5, 4, 3, 2, 5, 10, 5, 2, 11, 7, 6, -1, // 167
            7, 2, 3, 7, 6, 2, 5, 4, 9, -1, -1, -1, -1, -1, -1, -1, // 168
            9, 5, 4, 0, 8, 6, 0, 6, 2, 6, 8, 7, -1, -1, -1, -1, // 169
            3, 6, 2, 3, 7, 6, 1, 5, 0, 5, 4, 0, -1, -1, -1, -1, // 170
            6, 2, 8, 6, 8, 7, 2, 1, 8, 4, 8, 5, 1, 5, 8, -1, // 171
            9, 5, 4, 10, 1, 6, 1, 7, 6, 1, 3, 7, -1, -1, -1, -1, // 172
            1, 6, 10, 1, 7, 6, 1, 0, 7, 8, 7, 0, 9, 5, 4, -1, // 173
            4, 0, 10, 4, 10, 5, 0, 3, 10, 6, 10, 7, 3, 7, 10, -1, // 174
            7, 6, 10, 7, 10, 8, 5, 4, 10, 4, 8, 10, -1, -1, -1, -1, // 175
            6, 9, 5, 6, 11, 9, 11, 8, 9, -1, -1, -1, -1, -1, -1, -1, // 176
            3, 6, 11, 0, 6, 3, 0, 5, 6, 0, 9, 5, -1, -1, -1, -1, // 177
            0, 11, 8, 0, 5, 11, 0, 1, 5, 5, 6, 11, -1, -1, -1, -1, // 178
            6, 11, 3, 6, 3, 5, 5, 3, 1, -1, -1, -1, -1, -1, -1, -1, // 179
            1, 2, 10, 9, 5, 11, 9, 11, 8, 11, 5, 6, -1, -1, -1, -1, // 180
            0, 11, 3, 0, 6, 11, 0, 9, 6, 5, 6, 9, 1, 2, 10, -1, // 181
            11, 8, 5, 11, 5, 6, 8, 0, 5, 10, 5, 2, 0, 2, 5, -1, // 182
            6, 11, 3, 6, 3, 5, 2, 10, 3, 10, 5, 3, -1, -1, -1, -1, // 183
            5, 8, 9, 5, 2, 8, 5, 6, 2, 3, 8, 2, -1, -1, -1, -1, // 184
            9, 5, 6, 9, 6, 0, 0, 6, 2, -1, -1, -1, -1, -1, -1, -1, // 185
            1, 5, 8, 1, 8, 0, 5, 6, 8, 3, 8, 2, 6, 2, 8, -1, // 186
            1, 5, 6, 2, 1, 6, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 187
            1, 3, 6, 1, 6, 10, 3, 8, 6, 5, 6, 9, 8, 9, 6, -1, // 188
            10, 1, 0, 10, 0, 6, 9, 5, 0, 5, 6, 0, -1, -1, -1, -1, // 189
            0, 3, 8, 5, 6, 10, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 190
            10, 5, 6, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 191
            11, 5, 10, 7, 5, 11, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 192
            11, 5, 10, 11, 7, 5, 8, 3, 0, -1, -1, -1, -1, -1, -1, -1, // 193
            5, 11, 7, 5, 10, 11, 1, 9, 0, -1, -1, -1, -1, -1, -1, -1, // 194
            10, 7, 5, 10, 11, 7, 9, 8, 1, 8, 3, 1, -1, -1, -1, -1, // 195
            11, 1, 2, 11, 7, 1, 7, 5, 1, -1, -1, -1, -1, -1, -1, -1, // 196
            0, 8, 3, 1, 2, 7, 1, 7, 5, 7, 2, 11, -1, -1, -1, -1, // 197
            9, 7, 5, 9, 2, 7, 9, 0, 2, 2, 11, 7, -1, -1, -1, -1, // 198
            7, 5, 2, 7, 2, 11, 5, 9, 2, 3, 2, 8, 9, 8, 2, -1, // 199
            2, 5, 10, 2, 3, 5, 3, 7, 5, -1, -1, -1, -1, -1, -1, -1, // 200
            8, 2, 0, 8, 5, 2, 8, 7, 5, 10, 2, 5, -1, -1, -1, -1, // 201
            9, 0, 1, 5, 10, 3, 5, 3, 7, 3, 10, 2, -1, -1, -1, -1, // 202
            9, 8, 2, 9, 2, 1, 8, 7, 2, 10, 2, 5, 7, 5, 2, -1, // 203
            1, 3, 5, 3, 7, 5, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 204
            0, 8, 7, 0, 7, 1, 1, 7, 5, -1, -1, -1, -1, -1, -1, -1, // 205
            9, 0, 3, 9, 3, 5, 5, 3, 7, -1, -1, -1, -1, -1, -1, -1, // 206
            9, 8, 7, 5, 9, 7, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 207
            5, 8, 4, 5, 10, 8, 10, 11, 8, -1, -1, -1, -1, -1, -1, -1, // 208
            5, 0, 4, 5, 11, 0, 5, 10, 11, 11, 3, 0, -1, -1, -1, -1, // 209
            0, 1, 9, 8, 4, 10, 8, 10, 11, 10, 4, 5, -1, -1, -1, -1, // 210
            10, 11, 4, 10, 4, 5, 11, 3, 4, 9, 4, 1, 3, 1, 4, -1, // 211
            2, 5, 1, 2, 8, 5, 2, 11, 8, 4, 5, 8, -1, -1, -1, -1, // 212
            0, 4, 11, 0, 11, 3, 4, 5, 11, 2, 11, 1, 5, 1, 11, -1, // 213
            0, 2, 5, 0, 5, 9, 2, 11, 5, 4, 5, 8, 11, 8, 5, -1, // 214
            9, 4, 5, 2, 11, 3, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 215
            2, 5, 10, 3, 5, 2, 3, 4, 5, 3, 8, 4, -1, -1, -1, -1, // 216
            5, 10, 2, 5, 2, 4, 4, 2, 0, -1, -1, -1, -1, -1, -1, -1, // 217
            3, 10, 2, 3, 5, 10, 3, 8, 5, 4, 5, 8, 0, 1, 9, -1, // 218
            5, 10, 2, 5, 2, 4, 1, 9, 2, 9, 4, 2, -1, -1, -1, -1, // 219
            8, 4, 5, 8, 5, 3, 3, 5, 1, -1, -1, -1, -1, -1, -1, -1, // 220
            0, 4, 5, 1, 0, 5, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 221
            8, 4, 5, 8, 5, 3, 9, 0, 5, 0, 3, 5, -1, -1, -1, -1, // 222
            9, 4, 5, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 223
            4, 11, 7, 4, 9, 11, 9, 10, 11, -1, -1, -1, -1, -1, -1, -1, // 224
            0, 8, 3, 4, 9, 7, 9, 11, 7, 9, 10, 11, -1, -1, -1, -1, // 225
            1, 10, 11, 1, 11, 4, 1, 4, 0, 7, 4, 11, -1, -1, -1, -1, // 226
            3, 1, 4, 3, 4, 8, 1, 10, 4, 7, 4, 11, 10, 11, 4, -1, // 227
            4, 11, 7, 9, 11, 4, 9, 2, 11, 9, 1, 2, -1, -1, -1, -1, // 228
            9, 7, 4, 9, 11, 7, 9, 1, 11, 2, 11, 1, 0, 8, 3, -1, // 229
            11, 7, 4, 11, 4, 2, 2, 4, 0, -1, -1, -1, -1, -1, -1, -1, // 230
            11, 7, 4, 11, 4, 2, 8, 3, 4, 3, 2, 4, -1, -1, -1, -1, // 231
            2, 9, 10, 2, 7, 9, 2, 3, 7, 7, 4, 9, -1, -1, -1, -1, // 232
            9, 10, 7, 9, 7, 4, 10, 2, 7, 8, 7, 0, 2, 0, 7, -1, // 233
            3, 7, 10, 3, 10, 2, 7, 4, 10, 1, 10, 0, 4, 0, 10, -1, // 234
            1, 10, 2, 8, 7, 4, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 235
            4, 9, 1, 4, 1, 7, 7, 1, 3, -1, -1, -1, -1, -1, -1, -1, // 236
            4, 9, 1, 4, 1, 7, 0, 8, 1, 8, 7, 1, -1, -1, -1, -1, // 237
            4, 0, 3, 7, 4, 3, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 238
            4, 8, 7, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 239
            9, 10, 8, 10, 11, 8, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 240
            3, 0, 9, 3, 9, 11, 11, 9, 10, -1, -1, -1, -1, -1, -1, -1, // 241
            0, 1, 10, 0, 10, 8, 8, 10, 11, -1, -1, -1, -1, -1, -1, -1, // 242
            3, 1, 10, 11, 3, 10, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 243
            1, 2, 11, 1, 11, 9, 9, 11, 8, -1, -1, -1, -1, -1, -1, -1, // 244
            3, 0, 9, 3, 9, 11, 1, 2, 9, 2, 11, 9, -1, -1, -1, -1, // 245
            0, 2, 11, 8, 0, 11, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 246
            3, 2, 11, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 247
            2, 3, 8, 2, 8, 10, 10, 8, 9, -1, -1, -1, -1, -1, -1, -1, // 248
            9, 10, 2, 0, 9, 2, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 249
            2, 3, 8, 2, 8, 10, 0, 1, 8, 1, 10, 8, -1, -1, -1, -1, // 250
            1, 10, 2, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 251
            1, 3, 8, 9, 1, 8, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 252
            0, 9, 1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 253
            0, 3, 8, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 254
            -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, // 255
    };
}
