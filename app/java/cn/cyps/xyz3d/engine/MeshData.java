package cn.cyps.xyz3d.engine;

/**
 * CPU 端的可编辑网格：焊接过的顶点位置 + 三角形索引 + 可选的每角 UV。
 *
 * 与 Mesh 的分工：Mesh 只负责上传到 GPU（含法线，创建后不可改）；
 * MeshData 是编辑用的数据 —— 挤出、拖点都基于它算，算完再展开成新的 Mesh。
 *
 * 顶点是"焊接"过的（同一位置只有一个顶点），这样拖一个顶点才会真正带动相邻的面。
 * 实例本身当作不可变快照：任何编辑都返回新的 MeshData，数组不要再改。
 *
 * UV（v0.13 起）：uv 是"每三角形角 2 个 float"（长度 = tri.length * 2，下标 = 角序号 * 2），
 * 不是每顶点一份 —— 同一个焊接顶点在不同面上可以有不同的 UV。null = 无 UV（贴图回退三平面）。
 * 坐标约定是左上原点（u 向右、v 向下，同 glTF），采样时直接 texture(uTexture, vUv)。
 * 挤出/拖点/细分等编辑操作产生的新 MeshData 不保留 UV（uv = null）。
 */
public final class MeshData {
    public final float[] pos;   // 每顶点 3 个 float
    public final short[] tri;   // 每 3 个 short 一个三角形
    /** 每三角形角 2 个 float（长度 = tri.length * 2）；null = 无 UV。左上原点（v 向下） */
    public final float[] uv;

    public MeshData(float[] pos, short[] tri) {
        this(pos, tri, null);
    }

    public MeshData(float[] pos, short[] tri, float[] uv) {
        if (pos == null || pos.length < 9) pos = new float[0];
        if (tri == null || tri.length < 3) tri = new short[0];
        this.pos = pos;
        this.tri = tri;
        // uv 长度不对（或空网格）一律当无 UV：调用方不用先校验，坏数据也不会越界读
        if (uv == null || uv.length == 0 || uv.length != this.tri.length * 2) uv = null;
        this.uv = uv;
    }

    /** 是否有可用的每角 UV；false 时渲染端贴图回退三平面采样 */
    public boolean hasUv() { return uv != null; }

    public int vertexCount() { return pos.length / 3; }

    public int triangleCount() { return tri.length / 3; }

    public Vec3 vertex(int i) {
        int o = i * 3;
        return new Vec3(pos[o], pos[o + 1], pos[o + 2]);
    }

    public static MeshData empty() { return new MeshData(new float[0], new short[0]); }

    /** 包围盒缓存：视锥剔除每帧都要问，别每次都 O(顶点数) 扫一遍 */
    private float[] boundsCache;

    /** 局部空间包围盒：{minx,miny,minz,maxx,maxy,maxz}；空网格返回全 0 */
    public float[] bounds() {
        float[] cached = boundsCache;
        if (cached != null) return cached;
        if (vertexCount() == 0) {
            boundsCache = new float[] { 0f, 0f, 0f, 0f, 0f, 0f };
            return boundsCache;
        }
        float minx = Float.MAX_VALUE, miny = Float.MAX_VALUE, minz = Float.MAX_VALUE;
        float maxx = -Float.MAX_VALUE, maxy = -Float.MAX_VALUE, maxz = -Float.MAX_VALUE;
        for (int i = 0; i < pos.length; i += 3) {
            float x = pos[i], y = pos[i + 1], z = pos[i + 2];
            if (x < minx) minx = x;
            if (y < miny) miny = y;
            if (z < minz) minz = z;
            if (x > maxx) maxx = x;
            if (y > maxy) maxy = y;
            if (z > maxz) maxz = z;
        }
        boundsCache = new float[] { minx, miny, minz, maxx, maxy, maxz };
        return boundsCache;
    }
}
