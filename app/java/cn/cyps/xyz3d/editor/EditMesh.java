package cn.cyps.xyz3d.editor;

import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;

import java.util.HashMap;

/**
 * 可编辑网格的几何算法：焊接、同平面选区、挤出、拖点、旋转体、展开。
 *
 * 这里只做纯数学，不 import android、不碰 GL，所以能直接在桌面 JVM 上跑
 * tools/MeshTest.java。编辑算出来的 MeshData 再交给 Mesh.createSequential 上传。
 * 这条边界要守住：改公式时跑一遍测试就能验，不用每次装 APK 看效果。
 *
 * 所有方法都返回新的 MeshData（不可变快照），不修改传进来的网格。
 */
public final class EditMesh {

    /** 焊接时位置量化成 1/4096（约 0.00024）：够合并同位置的重复顶点，又不会把挨得近的点误并。 */
    private static final float WELD_QUANT = 4096f;

    /** 半径小于它就算"落在旋转轴上"，旋转之后是一个点而不是一圈。 */
    private static final float AXIS_EPS = 1e-4f;

    /** 顶点索引用 short 存，最多 0 到 65534（-1 留给"没有"），超过就装不下了。 */
    private static final int MAX_VERTICES = 65535;

    private EditMesh() {}

    /* ---------------------------------------------------------------- 焊接 */

    /**
     * 把 GPU 网格（每顶点 6 float：位置 xyz + 法线 xyz）焊接成可编辑网格。
     *
     * 为什么要焊接：内置原语每个面用独立顶点（为了棱角分明的法线），点一个顶点
     * 只会带动一个面。焊接后同一位置只有一个顶点，拖动才会带动相邻的面。
     * 法线不保留 —— 渲染时按面重新算（interleave），保持平面着色。
     *
     * bakeScale 是内置原语的类型放大系数（球 2,2,2；圆柱 2,1,2），先乘进去，
     * 之后所有网格都统一走 T*R*S 渲染，只有一条路径。
     */
    public static MeshData weld(float[] interleaved, short[] indices, Vec3 bakeScale) {
        return weld(interleaved, indices, bakeScale, null);
    }

    /**
     * 4 参重载：额外保留每角 UV，供模型导入用。
     * cornerUv 是"每角 2 个 float"（长度 = indices.length * 2，下标 = indices 数组下标 * 2，左上原点），
     * 与 indices 同序；丢退化三角形时同步丢掉对应的 6 个 uv。
     * cornerUv 为 null 或长度不够按无 UV 处理；返回的 MeshData.uv 长度 = 最终 tri.length * 2。
     */
    public static MeshData weld(float[] interleaved, short[] indices, Vec3 bakeScale, float[] cornerUv) {
        if (interleaved == null || indices == null) return MeshData.empty();
        int srcCount = interleaved.length / 6;
        if (srcCount <= 0) return MeshData.empty();
        Vec3 scale = bakeScale == null ? Vec3.one() : bakeScale;
        float[] uvSrc = (cornerUv != null && cornerUv.length >= indices.length * 2) ? cornerUv : null;

        HashMap<Long, Integer> lookup = new HashMap<Long, Integer>();
        int[] remap = new int[srcCount];
        float[] pos = new float[srcCount * 3];
        int out = 0;
        for (int i = 0; i < srcCount; i++) {
            int o = i * 6;
            float x = interleaved[o] * scale.x;
            float y = interleaved[o + 1] * scale.y;
            float z = interleaved[o + 2] * scale.z;
            Long key = Long.valueOf(positionKey(x, y, z));
            Integer found = lookup.get(key);
            if (found == null) {
                found = Integer.valueOf(out);
                lookup.put(key, found);
                int p = out * 3;
                pos[p] = x;
                pos[p + 1] = y;
                pos[p + 2] = z;
                out++;
            }
            remap[i] = found.intValue();
        }

        // 索引映射到焊接后的编号，顺便丢掉退化三角形（两个及以上顶点相同）
        short[] tri = new short[indices.length];
        int triOut = 0;
        // 每角 uv 与三角形同序推进：只有留下的三角形才拷 6 个 float
        float[] uv = uvSrc == null ? null : new float[indices.length * 2];
        int uvOut = 0;
        for (int i = 0; i + 2 < indices.length; i += 3) {
            int a = indices[i] & 0xFFFF;
            int b = indices[i + 1] & 0xFFFF;
            int c = indices[i + 2] & 0xFFFF;
            if (a >= srcCount || b >= srcCount || c >= srcCount) continue;
            int ia = remap[a];
            int ib = remap[b];
            int ic = remap[c];
            if (ia == ib || ib == ic || ia == ic) continue;
            tri[triOut++] = (short) ia;
            tri[triOut++] = (short) ib;
            tri[triOut++] = (short) ic;
            if (uv != null) {
                int src = i * 2;
                uv[uvOut++] = uvSrc[src];
                uv[uvOut++] = uvSrc[src + 1];
                uv[uvOut++] = uvSrc[src + 2];
                uv[uvOut++] = uvSrc[src + 3];
                uv[uvOut++] = uvSrc[src + 4];
                uv[uvOut++] = uvSrc[src + 5];
            }
        }

        if (triOut != tri.length) {
            short[] trimmedTri = new short[triOut];
            System.arraycopy(tri, 0, trimmedTri, 0, triOut);
            tri = trimmedTri;
        }
        if (out * 3 != pos.length) {
            float[] trimmedPos = new float[out * 3];
            System.arraycopy(pos, 0, trimmedPos, 0, out * 3);
            pos = trimmedPos;
        }
        if (uv != null && uvOut != uv.length) {
            float[] trimmedUv = new float[uvOut];
            System.arraycopy(uv, 0, trimmedUv, 0, uvOut);
            uv = trimmedUv;
        }
        return new MeshData(pos, tri, uv);
    }

    /**
     * 位置量化 key：三个坐标各占 21 bit 塞进一个 long。
     * 加 (1<<20) 把负坐标平移到非负区间；再与 0x1FFFFF 确保不会串到相邻字段。
     * |坐标| 超过 256 时高位会回绕（只有极大网格才会遇到，编辑器里的物体不会这么大）。
     */
    private static long positionKey(float x, float y, float z) {
        long qx = Math.round(x * WELD_QUANT);
        long qy = Math.round(y * WELD_QUANT);
        long qz = Math.round(z * WELD_QUANT);
        return (((qx + (1L << 20)) & 0x1FFFFFL) << 42)
                | (((qy + (1L << 20)) & 0x1FFFFFL) << 21)
                | ((qz + (1L << 20)) & 0x1FFFFFL);
    }

    /* ------------------------------------------------------------ 同平面选区 */

    /**
     * 与 startTri 同平面且共边连通的三角形集合，用于"点一下选中整个面"。
     *
     * 判据：法线与 startTri 法线点积 > 1 - 1e-3（几乎同向），
     * 且三角形中心到 startTri 平面的距离 < 1e-3（真的在同一个平面上，不是平行面）。
     * 用广度优先从 startTri 出发，只走共享边的邻居，避免选到"共面但隔开"的三角形。
     */
    public static int[] connectedCoplanar(MeshData m, int startTri) {
        if (m == null || m.triangleCount() == 0) return new int[0];
        int triCount = m.triangleCount();
        if (startTri < 0 || startTri >= triCount) return new int[0];
        Vec3 n0 = triNormal(m, startTri);
        if (n0 == null) return new int[] { startTri }; // 退化三角形没有平面，选中它自己就行
        Vec3 c0 = triCenter(m, startTri);

        // 无向边 -> 最多两个相邻三角形。非流形边（超过 2 个面）只记前两个，
        // 点选面用足够了，也不值得为它引入动态 ArrayList。
        HashMap<Long, int[]> edgeTris = new HashMap<Long, int[]>();
        int vc = m.vertexCount();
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

        boolean[] visited = new boolean[triCount];
        int[] queue = new int[triCount];
        int head = 0;
        int tail = 0;
        queue[tail++] = startTri;
        visited[startTri] = true;
        while (head < tail) {
            int t = queue[head++];
            int o = t * 3;
            int a = m.tri[o] & 0xFFFF;
            int b = m.tri[o + 1] & 0xFFFF;
            int c = m.tri[o + 2] & 0xFFFF;
            int[] nb = edgeTris.get(Long.valueOf(edgeKey(a, b)));
            if (nb != null) {
                tail = pushIfCoplanar(m, nb[0], n0, c0, visited, queue, tail);
                tail = pushIfCoplanar(m, nb[1], n0, c0, visited, queue, tail);
            }
            nb = edgeTris.get(Long.valueOf(edgeKey(b, c)));
            if (nb != null) {
                tail = pushIfCoplanar(m, nb[0], n0, c0, visited, queue, tail);
                tail = pushIfCoplanar(m, nb[1], n0, c0, visited, queue, tail);
            }
            nb = edgeTris.get(Long.valueOf(edgeKey(c, a)));
            if (nb != null) {
                tail = pushIfCoplanar(m, nb[0], n0, c0, visited, queue, tail);
                tail = pushIfCoplanar(m, nb[1], n0, c0, visited, queue, tail);
            }
        }
        int[] result = new int[tail];
        System.arraycopy(queue, 0, result, 0, tail);
        return result;
    }

    /** 候选三角形如果和起始三角形同平面且没访问过，就入队；返回新的队尾位置。 */
    private static int pushIfCoplanar(MeshData m, int cand, Vec3 n0, Vec3 c0,
                                      boolean[] visited, int[] queue, int tail) {
        if (cand < 0 || visited[cand]) return tail;
        Vec3 n = triNormal(m, cand);
        if (n == null || n.dot(n0) <= 1f - 1e-3f) return tail;
        Vec3 c = triCenter(m, cand);
        if (Math.abs(c.sub(c0).dot(n0)) >= 1e-3f) return tail;
        visited[cand] = true;
        queue[tail] = cand;
        return tail + 1;
    }

    private static void addEdgeTri(HashMap<Long, int[]> edgeTris, int a, int b, int t) {
        Long key = Long.valueOf(edgeKey(a, b));
        int[] pair = edgeTris.get(key);
        if (pair == null) edgeTris.put(key, new int[] { t, -1 });
        else if (pair[1] < 0) pair[1] = t;
    }

    /* ---------------------------------------------------------------- 法线 */

    /**
     * 区域平均法线（单位化）。用叉积之和做面积加权：叉积长度就是两倍三角形面积，
     * 大三角形自然占更大权重，不会被一堆碎面把方向带偏。空区域返回 (0,1,0)。
     */
    public static Vec3 faceNormal(MeshData m, int[] tris) {
        if (m == null || tris == null || tris.length == 0 || m.triangleCount() == 0) return Vec3.up();
        int vc = m.vertexCount();
        Vec3 sum = Vec3.zero();
        for (int i = 0; i < tris.length; i++) {
            int t = tris[i];
            if (t < 0 || t >= m.triangleCount()) continue;
            int o = t * 3;
            int ia = m.tri[o] & 0xFFFF;
            int ib = m.tri[o + 1] & 0xFFFF;
            int ic = m.tri[o + 2] & 0xFFFF;
            if (ia >= vc || ib >= vc || ic >= vc) continue;
            Vec3 a = m.vertex(ia);
            sum = sum.add(m.vertex(ib).sub(a).cross(m.vertex(ic).sub(a)));
        }
        if (sum.length() < 1e-6f) return Vec3.up();
        return sum.normalize();
    }

    /** 单个三角形的单位法线；退化三角形（面积为 0）返回 null。 */
    private static Vec3 triNormal(MeshData m, int t) {
        int o = t * 3;
        Vec3 a = m.vertex(m.tri[o] & 0xFFFF);
        Vec3 b = m.vertex(m.tri[o + 1] & 0xFFFF);
        Vec3 c = m.vertex(m.tri[o + 2] & 0xFFFF);
        Vec3 n = b.sub(a).cross(c.sub(a));
        if (n.length() < 1e-6f) return null;
        return n.normalize();
    }

    /** 三角形中心（三个顶点求平均），同平面判据里的"中心"就是它。 */
    private static Vec3 triCenter(MeshData m, int t) {
        int o = t * 3;
        Vec3 a = m.vertex(m.tri[o] & 0xFFFF);
        Vec3 b = m.vertex(m.tri[o + 1] & 0xFFFF);
        Vec3 c = m.vertex(m.tri[o + 2] & 0xFFFF);
        return new Vec3((a.x + b.x + c.x) / 3f, (a.y + b.y + c.y) / 3f, (a.z + b.z + c.z) / 3f);
    }

    /* ---------------------------------------------------------------- 挤出 */

    /**
     * 把 tris 这块同平面区域沿平均法线推出 distance，长出一圈侧壁和新的顶面。
     *
     * 输出顺序是契约固定的：保留下来的三角形（原顺序）→ 新顶面（与 tris 同顺序）→ 侧壁。
     * 调用方靠"新顶面 = [原三角形数 - tris.length, 原三角形数)"选中刚推出来的面。
     *
     * 侧壁绕序 (u,v,v')、(u,v',u') 是推导过的：法线 = cross(v-u, n) 朝区域外，
     * 正好和原表面接上；别凭感觉改顺序，改了就会看到面反光发黑。
     */
    public static MeshData extrude(MeshData m, int[] tris, float distance) {
        if (m == null) return MeshData.empty();
        int triCount = m.triangleCount();
        if (triCount == 0 || tris == null || tris.length == 0 || distance == 0f) return m;
        int vc = m.vertexCount();

        // 只保留合法三角形：调用方数据有问题时忽略比崩掉好
        int[] region = new int[tris.length];
        int rn = 0;
        for (int i = 0; i < tris.length; i++) {
            int t = tris[i];
            if (t < 0 || t >= triCount) continue;
            int o = t * 3;
            if ((m.tri[o] & 0xFFFF) >= vc
                    || (m.tri[o + 1] & 0xFFFF) >= vc
                    || (m.tri[o + 2] & 0xFFFF) >= vc) continue;
            region[rn++] = t;
        }
        if (rn == 0) return m;
        if (rn != region.length) {
            int[] trimmed = new int[rn];
            System.arraycopy(region, 0, trimmed, 0, rn);
            region = trimmed;
        }

        Vec3 n = faceNormal(m, region);

        // 顶点表 = 原顶点 + 区域顶点的"抬高副本"（old -> old + n*distance）
        float[] pos = new float[(vc + rn * 3) * 3];
        System.arraycopy(m.pos, 0, pos, 0, vc * 3);
        HashMap<Integer, Integer> lifted = new HashMap<Integer, Integer>();
        int vOut = vc;
        for (int i = 0; i < rn; i++) {
            int o = region[i] * 3;
            for (int k = 0; k < 3; k++) {
                Integer old = Integer.valueOf(m.tri[o + k] & 0xFFFF);
                if (lifted.get(old) != null) continue;
                Vec3 p = m.vertex(old.intValue()).add(n.mul(distance));
                int p3 = vOut * 3;
                pos[p3] = p.x;
                pos[p3 + 1] = p.y;
                pos[p3 + 2] = p.z;
                lifted.put(old, Integer.valueOf(vOut));
                vOut++;
            }
        }
        if (vOut > MAX_VERTICES) throw new IllegalArgumentException("网格顶点太多: " + vOut);

        // 统计区域内的无向边：出现 2 次是内部边，只出现 1 次是边界（要长侧壁）
        HashMap<Long, Integer> edgeUse = new HashMap<Long, Integer>();
        for (int i = 0; i < rn; i++) {
            int o = region[i] * 3;
            int a = m.tri[o] & 0xFFFF;
            int b = m.tri[o + 1] & 0xFFFF;
            int c = m.tri[o + 2] & 0xFFFF;
            addEdgeUse(edgeUse, a, b);
            addEdgeUse(edgeUse, b, c);
            addEdgeUse(edgeUse, c, a);
        }
        // 再按区域原始顺序收集边界有向边：顺序固定，结果可复现
        int[] border = new int[rn * 6];
        int bn = 0;
        for (int i = 0; i < rn; i++) {
            int o = region[i] * 3;
            int a = m.tri[o] & 0xFFFF;
            int b = m.tri[o + 1] & 0xFFFF;
            int c = m.tri[o + 2] & 0xFFFF;
            bn = collectBorder(edgeUse, border, bn, a, b);
            bn = collectBorder(edgeUse, border, bn, b, c);
            bn = collectBorder(edgeUse, border, bn, c, a);
        }
        // border 每 2 个 int 是一条边界有向边，每条边生成 2 个侧壁三角形
        short[] tri = new short[(triCount + bn) * 3];

        boolean[] inRegion = new boolean[triCount];
        for (int i = 0; i < rn; i++) inRegion[region[i]] = true;

        int to = 0;
        // 1) 保留下来的三角形：原顺序
        for (int t = 0; t < triCount; t++) {
            if (inRegion[t]) continue;
            int o = t * 3;
            tri[to++] = m.tri[o];
            tri[to++] = m.tri[o + 1];
            tri[to++] = m.tri[o + 2];
        }
        // 2) 新顶面：与区域同顺序、绕序不变，只是顶点换成抬高副本
        for (int i = 0; i < rn; i++) {
            int o = region[i] * 3;
            tri[to++] = (short) lifted.get(Integer.valueOf(m.tri[o] & 0xFFFF)).intValue();
            tri[to++] = (short) lifted.get(Integer.valueOf(m.tri[o + 1] & 0xFFFF)).intValue();
            tri[to++] = (short) lifted.get(Integer.valueOf(m.tri[o + 2] & 0xFFFF)).intValue();
        }
        // 3) 侧壁：u->v 是边界有向边，u'、v' 是抬高副本
        for (int i = 0; i < bn; i += 2) {
            int u = border[i];
            int v = border[i + 1];
            int up = lifted.get(Integer.valueOf(u)).intValue();
            int vp = lifted.get(Integer.valueOf(v)).intValue();
            tri[to++] = (short) u;
            tri[to++] = (short) v;
            tri[to++] = (short) vp;
            tri[to++] = (short) u;
            tri[to++] = (short) vp;
            tri[to++] = (short) up;
        }

        if (vOut * 3 != pos.length) {
            float[] trimmedPos = new float[vOut * 3];
            System.arraycopy(pos, 0, trimmedPos, 0, vOut * 3);
            pos = trimmedPos;
        }
        return new MeshData(pos, tri);
    }

    private static void addEdgeUse(HashMap<Long, Integer> use, int a, int b) {
        Long key = Long.valueOf(edgeKey(a, b));
        Integer c = use.get(key);
        use.put(key, Integer.valueOf(c == null ? 1 : c.intValue() + 1));
    }

    private static int collectBorder(HashMap<Long, Integer> use, int[] border, int n, int u, int v) {
        Integer c = use.get(Long.valueOf(edgeKey(u, v)));
        if (c != null && c.intValue() == 1) {
            border[n] = u;
            border[n + 1] = v;
            return n + 2;
        }
        return n;
    }

    /* ---------------------------------------------------------------- 拖点 */

    /** 顶点按增量移动，返回新快照。空数组或越界索引都原样返回（调用方数据不对时不要乱改网格）。 */
    public static MeshData moveVertices(MeshData m, int[] verts, Vec3 delta) {
        if (m == null || m.vertexCount() == 0 || verts == null || verts.length == 0 || delta == null) return m;
        int vc = m.vertexCount();
        for (int i = 0; i < verts.length; i++) {
            if (verts[i] < 0 || verts[i] >= vc) return m;
        }
        float[] pos = new float[m.pos.length];
        System.arraycopy(m.pos, 0, pos, 0, m.pos.length);
        for (int i = 0; i < verts.length; i++) {
            int o = verts[i] * 3;
            pos[o] += delta.x;
            pos[o + 1] += delta.y;
            pos[o + 2] += delta.z;
        }
        // 三角索引没变，快照之间直接共用这份只读数组
        return new MeshData(pos, m.tri);
    }

    /* ---------------------------------------------------------------- 旋转体 */

    /**
     * 旋转体：把 (半径, 高度) 轮廓绕 Y 轴旋转 segments 段。
     *
     * 轮廓点按用户给的顺序用，不排序 —— 杯子/碗那种空心截面是"上去再绕回来"的，
     * 一排序就毁了。半径 < 1e-4 视为轴上的极点：只生成 1 个顶点；
     * 其余径向点生成 segments 个环顶点，接缝不重复，索引用 j%segments 回绕。
     *
     * 绕序是按契约推导过的，别改：
     *  - 环-环：(a,b,c) 与 (a,c,d)，a=(i,j) b=(i+1,j) c=(i+1,j+1) d=(i,j+1)
     *  - 极点在下：(pole, ring_j, ring_{j+1})
     *  - 极点在上：(ring_j, pole, ring_{j+1})
     *  - 底盖 (center, ring_j, ring_{j+1}) 朝 -Y；顶盖 (center, ring_{j+1}, ring_j) 朝 +Y
     * 上升的轮廓段按这些顺序正好得到朝外法线；往回走的段（杯子内壁）绕序自动翻转，
     * 法线指向杯腔内部，也正是外表面该有的方向。
     */
    public static MeshData lathe(float[] radii, float[] heights, int segments) {
        if (radii == null || heights == null) return MeshData.empty();
        int n = Math.min(radii.length, heights.length);
        if (n < 2) return MeshData.empty();
        if (segments < 3) segments = 3;
        if (segments > 64) segments = 64;

        // 第一遍：每个轮廓点占 1 个还是 segments 个顶点；首尾是环时还要各加一个封盖中心
        boolean[] pole = new boolean[n];
        int totalVerts = 0;
        for (int i = 0; i < n; i++) {
            pole[i] = Math.abs(radii[i]) < AXIS_EPS;
            totalVerts += pole[i] ? 1 : segments;
        }
        boolean bottomCap = !pole[0];
        boolean topCap = !pole[n - 1];
        if (bottomCap) totalVerts++;
        if (topCap) totalVerts++;
        if (totalVerts > MAX_VERTICES) throw new IllegalArgumentException("旋转体顶点太多: " + totalVerts);

        float[] pos = new float[totalVerts * 3];
        int[] base = new int[n];
        int vOut = 0;
        for (int i = 0; i < n; i++) {
            base[i] = vOut;
            if (pole[i]) {
                int o = vOut * 3;
                pos[o] = 0f;
                pos[o + 1] = heights[i];
                pos[o + 2] = 0f;
                vOut++;
            } else {
                for (int j = 0; j < segments; j++) {
                    double angle = 2.0 * Math.PI * j / segments;
                    int o = vOut * 3;
                    pos[o] = (float) (radii[i] * Math.cos(angle));
                    pos[o + 1] = heights[i];
                    pos[o + 2] = (float) (radii[i] * Math.sin(angle));
                    vOut++;
                }
            }
        }
        int bottomCenter = -1;
        int topCenter = -1;
        if (bottomCap) {
            bottomCenter = vOut;
            int o = vOut * 3;
            pos[o] = 0f;
            pos[o + 1] = heights[0];
            pos[o + 2] = 0f;
            vOut++;
        }
        if (topCap) {
            topCenter = vOut;
            int o = vOut * 3;
            pos[o] = 0f;
            pos[o + 1] = heights[n - 1];
            pos[o + 2] = 0f;
            vOut++;
        }

        // 第二遍：算三角形数量，一次分配到位
        int triCount = 0;
        for (int i = 0; i + 1 < n; i++) {
            if (pole[i] && pole[i + 1]) continue; // 两个极点之间没有面
            triCount += (pole[i] || pole[i + 1]) ? segments : segments * 2;
        }
        if (bottomCap) triCount += segments;
        if (topCap) triCount += segments;

        short[] tri = new short[triCount * 3];
        int tOut = 0;
        for (int i = 0; i + 1 < n; i++) {
            boolean ringA = !pole[i];
            boolean ringB = !pole[i + 1];
            if (!ringA && !ringB) continue;
            int bA = base[i];
            int bB = base[i + 1];
            for (int j = 0; j < segments; j++) {
                int jn = (j + 1) % segments;
                if (ringA && ringB) {
                    int a = bA + j;
                    int b = bB + j;
                    int c = bB + jn;
                    int d = bA + jn;
                    tri[tOut++] = (short) a;
                    tri[tOut++] = (short) b;
                    tri[tOut++] = (short) c;
                    tri[tOut++] = (short) a;
                    tri[tOut++] = (short) c;
                    tri[tOut++] = (short) d;
                } else if (!ringA) {
                    // 下尖上环：极点在下
                    tri[tOut++] = (short) bA;
                    tri[tOut++] = (short) (bB + j);
                    tri[tOut++] = (short) (bB + jn);
                } else {
                    // 下环上尖：极点在上
                    tri[tOut++] = (short) (bA + j);
                    tri[tOut++] = (short) bB;
                    tri[tOut++] = (short) (bA + jn);
                }
            }
        }
        if (bottomCap) {
            for (int j = 0; j < segments; j++) {
                int jn = (j + 1) % segments;
                tri[tOut++] = (short) bottomCenter;
                tri[tOut++] = (short) (base[0] + j);
                tri[tOut++] = (short) (base[0] + jn);
            }
        }
        if (topCap) {
            for (int j = 0; j < segments; j++) {
                int jn = (j + 1) % segments;
                tri[tOut++] = (short) topCenter;
                tri[tOut++] = (short) (base[n - 1] + jn);
                tri[tOut++] = (short) (base[n - 1] + j);
            }
        }
        return new MeshData(pos, tri);
    }

    /* ---------------------------------------------------------------- 展开 */

    /**
     * 展开成 Mesh.create 需要的交错数组：每三角形 3 个顶点，每顶点 6 float
     * （位置 + 面法线）。平面着色：一个面一个法线，棱角清楚；不共享顶点，
     * 所以长度固定是 triangleCount() * 3 * 6。
     */
    public static float[] interleave(MeshData m) {
        if (m == null || m.triangleCount() == 0) return new float[0];
        int triCount = m.triangleCount();
        int vc = m.vertexCount();
        float[] out = new float[triCount * 3 * 6];
        int o = 0;
        for (int t = 0; t < triCount; t++) {
            int to = t * 3;
            int ia = m.tri[to] & 0xFFFF;
            int ib = m.tri[to + 1] & 0xFFFF;
            int ic = m.tri[to + 2] & 0xFFFF;
            Vec3 a = ia < vc ? m.vertex(ia) : Vec3.zero();
            Vec3 b = ib < vc ? m.vertex(ib) : Vec3.zero();
            Vec3 c = ic < vc ? m.vertex(ic) : Vec3.zero();
            Vec3 n = b.sub(a).cross(c.sub(a));
            // 退化三角形没有法线，给个朝上的兜底，省得 NaN 进渲染管线
            if (n.length() < 1e-6f) {
                n = Vec3.up();
            } else {
                n = n.normalize();
            }
            o = writeVertex(out, o, a, n);
            o = writeVertex(out, o, b, n);
            o = writeVertex(out, o, c, n);
        }
        return out;
    }

    private static int writeVertex(float[] out, int o, Vec3 p, Vec3 n) {
        out[o] = p.x;
        out[o + 1] = p.y;
        out[o + 2] = p.z;
        out[o + 3] = n.x;
        out[o + 4] = n.y;
        out[o + 5] = n.z;
        return o + 6;
    }

    /* ---------------------------------------------------------------- 小工具 */

    /**
     * 无向边的 key：小索引放高位、大索引放低位。
     * 顶点索引 16 bit 就够，用 long 拼起来可以当 HashMap 的 key 用。
     */
    private static long edgeKey(int a, int b) {
        int lo = a < b ? a : b;
        int hi = a < b ? b : a;
        return ((long) lo << 32) | (hi & 0xFFFFFFFFL);
    }
}
