package cn.cyps.xyz3d.editor;

import cn.cyps.xyz3d.engine.MeshData;

/**
 * 任意截面建模：把 2D 简单多边形（XZ 平面）三角化，或沿 Y 轴挤出成封闭实体。
 *
 * 这里全是纯 Java 几何，不 import android、不碰 GL，所以能直接在桌面 JVM 上跑
 * tools/ShapeTest.java。界面层（PolygonView 之类）只负责把屏幕点换算成世界坐标，
 * 真正造网格的活都在这里。
 *
 * 绕序约定（整条链路都靠它，改之前先想清楚）：
 *  - triangulate 输出的三角形，法线一律朝 +Y（也就是从 +Y 往下看是逆时针）；
 *  - 挤出体：底面朝 -Y、顶面朝 +Y、侧壁朝外，整体是封闭流形；
 *  - 输入多边形的顺/逆时针由有向面积自动判断，调用方不用操心。
 *
 * 有向面积在 (x, z) 平面上按普通二维坐标算：>0 是通常的逆时针，<0 是顺时针。
 * 注意 (x,z) 的二维逆时针，在 3D 里对应法线朝 -Y（因为右手系里 +Y 朝上）；
 * 所以要把三角形翻一下才能让法线朝 +Y，下面的实现统一先把环序翻成二维顺时针。
 */
public final class ShapeMesh {

    /** 判定"重合点 / 面积为 0 / 点压在边上"的阈值。 */
    private static final float EPS = 1e-6f;

    /** 顶点索引用 short 存，最多 0 到 65534。 */
    private static final int MAX_VERTICES = 65535;

    private ShapeMesh() {}

    /**
     * 2D 简单多边形（顶点在 XZ 平面，按数组顺序）三角形化。
     * 返回三角形索引（每 3 个一组），绕序统一为"从 +Y 往下看逆时针"（法线朝 +Y）。
     * 自交 / 少于 3 个点 / 退化 → 抛 IllegalArgumentException 中文原因。
     *
     * 算法用耳切法（ear clipping）：每轮找一个凸顶点，它的三角形里不含别的顶点，
     * 就切下来当耳朵。n 个点切到只剩 3 个，正好 n-2 个三角形。O(n^2) 对截面建模够用。
     */
    public static short[] triangulate(float[] xs, float[] zs) {
        int n = checkPolygon(xs, zs);

        // 统一环序：有向面积为正（(x,z) 二维逆时针）时把遍历顺序反过来，
        // 之后所有三角形都直接按 (prev, cur, next) 输出，法线就是 +Y。
        int[] ring = new int[n];
        boolean reversed = signedArea(xs, zs) > 0f;
        for (int i = 0; i < n; i++) {
            ring[i] = reversed ? (n - 1 - i) : i;
        }

        short[] out = new short[(n - 2) * 3];
        int outCount = 0;
        int count = n;
        int guard = 0;
        int maxGuard = n * n + 16;
        while (count > 3) {
            if (guard++ > maxGuard) {
                throw new IllegalArgumentException("多边形三角化失败：找不到可切的耳，可能自交或退化");
            }
            boolean cut = false;
            for (int i = 0; i < count; i++) {
                int ip = ring[(i + count - 1) % count];
                int ic = ring[i];
                int in = ring[(i + 1) % count];
                // 统一成二维顺时针后，凸顶点的叉积必须是负的（共线点直接跳过）
                if (cross2(xs, zs, ip, ic, in) >= -EPS) continue;
                if (triangleHasOther(xs, zs, ring, count, ip, ic, in)) continue;
                out[outCount++] = (short) ip;
                out[outCount++] = (short) ic;
                out[outCount++] = (short) in;
                // 从环里删掉这个顶点（后面的左移一格）
                for (int k = i; k < count - 1; k++) {
                    ring[k] = ring[k + 1];
                }
                count--;
                cut = true;
                break;
            }
            if (!cut) {
                throw new IllegalArgumentException("多边形三角化失败：找不到可切的耳，可能自交或退化");
            }
        }
        out[outCount++] = (short) ring[0];
        out[outCount++] = (short) ring[1];
        out[outCount++] = (short) ring[2];
        return out;
    }

    /**
     * 把多边形沿 +Y 挤出成实体：底面（y=0，朝 -Y）+ 顶面（y=height，朝 +Y）+ 侧壁。
     * 输入自动判断顺/逆时针，保证法线朝外。失败抛 IllegalArgumentException。
     *
     * 顶点布局：0..n-1 是底面一圈，n..2n-1 是同位置的顶面一圈（y=height）。
     * 三角形布局：底面（三角化结果的倒序）→ 顶面 → 侧壁（按环顺序每边两个三角形）。
     * 侧壁顺序 (b_i, b_j, t_i) / (b_j, t_j, t_i) 是按"环序在 (x,z) 上顺时针"推导的，
     * 改环序方向时这里必须一起改，否则会看到面反光发黑。
     */
    public static MeshData extrudePolygon(float[] xs, float[] zs, float height) {
        if (Float.isNaN(height) || height <= 0f) {
            throw new IllegalArgumentException("挤出高度必须大于 0（当前 " + height + "）");
        }
        short[] cap = triangulate(xs, zs);
        int n = xs.length;
        if (n * 2 > MAX_VERTICES) {
            throw new IllegalArgumentException("挤出体顶点太多: " + (n * 2));
        }

        float[] pos = new float[n * 2 * 3];
        for (int i = 0; i < n; i++) {
            int b = i * 3;
            pos[b] = xs[i];
            pos[b + 1] = 0f;
            pos[b + 2] = zs[i];
            int t = (n + i) * 3;
            pos[t] = xs[i];
            pos[t + 1] = height;
            pos[t + 2] = zs[i];
        }

        short[] tri = new short[cap.length * 2 + n * 6];
        int k = 0;
        // 1) 底面：三角化结果法是 +Y，把每个三角形反过来就朝 -Y
        for (int i = 0; i < cap.length; i += 3) {
            tri[k++] = cap[i];
            tri[k++] = cap[i + 2];
            tri[k++] = cap[i + 1];
        }
        // 2) 顶面：抬到 y=height，绕序保持 +Y
        for (int i = 0; i < cap.length; i += 3) {
            tri[k++] = (short) ((cap[i] & 0xFFFF) + n);
            tri[k++] = (short) ((cap[i + 1] & 0xFFFF) + n);
            tri[k++] = (short) ((cap[i + 2] & 0xFFFF) + n);
        }
        // 3) 侧壁：环序统一成 (x,z) 二维顺时针，公式见类注释
        int[] ring = new int[n];
        boolean clockwise = signedArea(xs, zs) < 0f;
        for (int i = 0; i < n; i++) {
            ring[i] = clockwise ? i : (n - 1 - i);
        }
        for (int i = 0; i < n; i++) {
            int i0 = ring[i];
            int i1 = ring[(i + 1) % n];
            int b0 = i0;
            int b1 = i1;
            int t0 = n + i0;
            int t1 = n + i1;
            tri[k++] = (short) b0;
            tri[k++] = (short) b1;
            tri[k++] = (short) t0;
            tri[k++] = (short) b1;
            tri[k++] = (short) t1;
            tri[k++] = (short) t0;
        }
        return new MeshData(pos, tri);
    }

    /** 只生成一个平面片（y=0，法线朝 +Y）。 */
    public static MeshData flatPolygon(float[] xs, float[] zs) {
        short[] tri = triangulate(xs, zs);
        int n = xs.length;
        float[] pos = new float[n * 3];
        for (int i = 0; i < n; i++) {
            int o = i * 3;
            pos[o] = xs[i];
            pos[o + 1] = 0f;
            pos[o + 2] = zs[i];
        }
        return new MeshData(pos, tri);
    }

    /* ------------------------------------------------------------ 内部工具 */

    /**
     * 校验多边形输入，返回点数：
     * 数组为空 / 长度不一致 / 少于 3 点 / 坐标非有限数 / 有重合点 / 面积为零 / 自交
     * 都抛中文 IllegalArgumentException。
     */
    private static int checkPolygon(float[] xs, float[] zs) {
        if (xs == null || zs == null) {
            throw new IllegalArgumentException("多边形顶点数组为空");
        }
        if (xs.length != zs.length) {
            throw new IllegalArgumentException("多边形 x/z 数组长度不一致（" + xs.length + " vs " + zs.length + "）");
        }
        int n = xs.length;
        if (n < 3) {
            throw new IllegalArgumentException("多边形至少需要 3 个点（当前 " + n + " 个）");
        }
        if (n > MAX_VERTICES) {
            throw new IllegalArgumentException("多边形点数太多: " + n);
        }
        for (int i = 0; i < n; i++) {
            if (Float.isNaN(xs[i]) || Float.isNaN(zs[i])
                    || Float.isInfinite(xs[i]) || Float.isInfinite(zs[i])) {
                throw new IllegalArgumentException("多边形顶点坐标不是有限数");
            }
        }
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                float dx = xs[i] - xs[j];
                float dz = zs[i] - zs[j];
                if (dx * dx + dz * dz < EPS * EPS) {
                    throw new IllegalArgumentException("多边形存在重合顶点（第 " + i + " 和第 " + j + " 个）");
                }
            }
        }
        if (Math.abs(signedArea(xs, zs)) < EPS) {
            throw new IllegalArgumentException("多边形面积为零（顶点共线或退化）");
        }
        // 自交检测：任意两条不相邻的边都不能相交（相邻边共端点，跳过）
        for (int i = 0; i < n; i++) {
            int i2 = (i + 1) % n;
            for (int j = i + 1; j < n; j++) {
                int j2 = (j + 1) % n;
                if (j == i2 || j2 == i) continue;
                if (segmentsCross(xs, zs, i, i2, j, j2)) {
                    throw new IllegalArgumentException("多边形自交（第 " + i + " 条边和第 " + j + " 条边交叉）");
                }
            }
        }
        return n;
    }

    /** 二维叉积（把 (x,z) 当普通二维平面）：(b-a) × (c-a)，大于 0 表示逆时针。 */
    private static float cross2(float[] xs, float[] zs, int a, int b, int c) {
        return (xs[b] - xs[a]) * (zs[c] - zs[a]) - (zs[b] - zs[a]) * (xs[c] - xs[a]);
    }

    /** 三角形 (a,b,c) 里除了三个顶点以外，还有没有环上的点（有就不能当耳朵）。 */
    private static boolean triangleHasOther(float[] xs, float[] zs, int[] ring, int count,
                                           int a, int b, int c) {
        for (int j = 0; j < count; j++) {
            int p = ring[j];
            if (p == a || p == b || p == c) continue;
            // 环序已统一成二维顺时针：内部点对三条有向边都在右侧（叉积 <= 0）
            if (cross2(xs, zs, a, b, p) > EPS) continue;
            if (cross2(xs, zs, b, c, p) > EPS) continue;
            if (cross2(xs, zs, c, a, p) > EPS) continue;
            return true;
        }
        return false;
    }

    /** 两条线段是否相交（含共线重叠）；调用方已排除相邻边和重合顶点。 */
    private static boolean segmentsCross(float[] xs, float[] zs, int a, int b, int c, int d) {
        float d1 = cross2(xs, zs, a, b, c);
        float d2 = cross2(xs, zs, a, b, d);
        float d3 = cross2(xs, zs, c, d, a);
        float d4 = cross2(xs, zs, c, d, b);
        boolean straddle1 = (d1 > EPS && d2 < -EPS) || (d1 < -EPS && d2 > EPS);
        boolean straddle2 = (d3 > EPS && d4 < -EPS) || (d3 < -EPS && d4 > EPS);
        if (straddle1 && straddle2) return true;
        // 共线且有重叠：两条边压在同一条线上，也算退化自交
        if (Math.abs(d1) <= EPS && onSegment(xs, zs, a, b, c)) return true;
        if (Math.abs(d2) <= EPS && onSegment(xs, zs, a, b, d)) return true;
        if (Math.abs(d3) <= EPS && onSegment(xs, zs, c, d, a)) return true;
        if (Math.abs(d4) <= EPS && onSegment(xs, zs, c, d, b)) return true;
        return false;
    }

    /** 点 p 是否落在线段 ab 的包围盒里（配合共线判据用）。 */
    private static boolean onSegment(float[] xs, float[] zs, int a, int b, int p) {
        float minx = Math.min(xs[a], xs[b]) - EPS;
        float maxx = Math.max(xs[a], xs[b]) + EPS;
        float minz = Math.min(zs[a], zs[b]) - EPS;
        float maxz = Math.max(zs[a], zs[b]) + EPS;
        return xs[p] >= minx && xs[p] <= maxx && zs[p] >= minz && zs[p] <= maxz;
    }

    /** 鞋带公式有向面积：>0 二维逆时针，<0 二维顺时针。 */
    private static float signedArea(float[] xs, float[] zs) {
        int n = xs.length;
        double sum = 0.0;
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            sum += (double) xs[i] * (double) zs[j] - (double) xs[j] * (double) zs[i];
        }
        return (float) (sum * 0.5);
    }
}
