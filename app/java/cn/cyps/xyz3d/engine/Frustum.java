package cn.cyps.xyz3d.engine;

/**
 * 视锥剔除：从 viewProj 矩阵里提 6 个裁剪平面，判断物体 AABB 是否在视锥外。
 *
 * 用途：主渲染循环里先做一次粗筛，完全在视锥外的物体连 GPU 网格都不用提交，
 * 物体一多（几十个）省下的 draw call 很可观。判定必须保守 —— 宁可多画一个，
 * 绝不能把还看得见的物体剔掉，所以这里只做"整个 AABB 都在某个平面外侧"这种铁定结论。
 *
 * 纯 Java，不 import android，可在桌面 JVM 上跑 tools/FrustumTest.java。
 */
public final class Frustum {

    /** 6 个裁剪平面：左、右、下、上、近、远 */
    private static final int PLANE_COUNT = 6;

    /** 每个平面占 4 个 float：a*x + b*y + c*z + d = 0，法线朝视锥内部 */
    private final float[] planes = new float[PLANE_COUNT * 4];

    private Frustum() {}

    /**
     * 从 viewProj 提 6 个平面（列主序约定，和 Mat4 的存储一致）：
     * 左 = 第 3 行 + 第 0 行，右 = 第 3 行 - 第 0 行，
     * 下 = 第 3 行 + 第 1 行，上 = 第 3 行 - 第 1 行，
     * 近 = 第 3 行 + 第 2 行，远 = 第 3 行 - 第 2 行。
     * 平面法线朝视锥内部（单位化过），点代入 >= 0 表示在平面内侧。
     *
     * 列主序下第 row 行的四个元素是 m[row]、m[row+4]、m[row+8]、m[row+12]，
     * 所以上面每个组合展开后正好是契约写的 (m3+m0, m7+m4, m11+m8, m15+m12) 这套公式。
     */
    public static Frustum fromViewProj(Mat4 viewProj) {
        Frustum f = new Frustum();
        if (viewProj == null || viewProj.m == null || viewProj.m.length < 16) {
            // 没有矩阵就退化成"全部通过"，保证调用方不会因为脏数据把物体全剔掉
            f.makeAlwaysInside();
            return f;
        }
        float[] m = viewProj.m;
        f.setPlane(0, m[3] + m[0], m[7] + m[4], m[11] + m[8], m[15] + m[12]);    // 左
        f.setPlane(4, m[3] - m[0], m[7] - m[4], m[11] - m[8], m[15] - m[12]);    // 右
        f.setPlane(8, m[3] + m[1], m[7] + m[5], m[11] + m[9], m[15] + m[13]);    // 下
        f.setPlane(12, m[3] - m[1], m[7] - m[5], m[11] - m[9], m[15] - m[13]);   // 上
        f.setPlane(16, m[3] + m[2], m[7] + m[6], m[11] + m[10], m[15] + m[14]);  // 近
        f.setPlane(20, m[3] - m[2], m[7] - m[6], m[11] - m[10], m[15] - m[14]);  // 远
        return f;
    }

    /**
     * AABB {minx,miny,minz,maxx,maxy,maxz} 是否与视锥相交（保守判定，宁可多画不可漏画）。
     *
     * 做法是"正顶点"判定：对每个平面，在包围盒 8 个角里取沿平面法线最远的那个角
     * （法线分量为正取 max、为负取 min）。如果连最远角都在平面外侧（代入 < 0），
     * 说明整个盒子都在视锥外，可以安全剔除；否则认为可能相交，继续画。
     *
     * 输入不合法（null / 长度不足 / NaN）时返回 true：判不了就画，绝不错剔。
     */
    public boolean intersectsAabb(float[] aabb) {
        if (aabb == null || aabb.length < 6) return true;
        float minx = aabb[0];
        float miny = aabb[1];
        float minz = aabb[2];
        float maxx = aabb[3];
        float maxy = aabb[4];
        float maxz = aabb[5];
        if (!finite(minx) || !finite(miny) || !finite(minz)
                || !finite(maxx) || !finite(maxy) || !finite(maxz)) {
            return true;
        }
        // 万一是反着给的盒子（min > max），先摆正，别把"正顶点"取反了
        if (maxx < minx) {
            float t = minx;
            minx = maxx;
            maxx = t;
        }
        if (maxy < miny) {
            float t = miny;
            miny = maxy;
            maxy = t;
        }
        if (maxz < minz) {
            float t = minz;
            minz = maxz;
            maxz = t;
        }
        for (int p = 0; p < planes.length; p += 4) {
            float a = planes[p];
            float b = planes[p + 1];
            float c = planes[p + 2];
            float d = planes[p + 3];
            float x = a >= 0f ? maxx : minx;
            float y = b >= 0f ? maxy : miny;
            float z = c >= 0f ? maxz : minz;
            if (a * x + b * y + c * z + d < 0f) return false;
        }
        return true;
    }

    /* ------------------------------------------------------------ 内部工具 */

    /** 写入并单位化一个平面；退化平面（长度 0 / NaN）写成"永远通过"，同样偏保守。 */
    private void setPlane(int offset, float a, float b, float c, float d) {
        float len = (float) Math.sqrt(a * a + b * b + c * c);
        if (!(len > 1e-8f) || !finite(a) || !finite(b) || !finite(c) || !finite(d)) {
            planes[offset] = 0f;
            planes[offset + 1] = 0f;
            planes[offset + 2] = 0f;
            planes[offset + 3] = 1f;
            return;
        }
        float inv = 1f / len;
        planes[offset] = a * inv;
        planes[offset + 1] = b * inv;
        planes[offset + 2] = c * inv;
        planes[offset + 3] = d * inv;
    }

    /** 6 个平面全写成"永远通过"（0*x+0*y+0*z+1 >= 0 恒成立）。 */
    private void makeAlwaysInside() {
        for (int p = 0; p < planes.length; p += 4) {
            planes[p] = 0f;
            planes[p + 1] = 0f;
            planes[p + 2] = 0f;
            planes[p + 3] = 1f;
        }
    }

    private static boolean finite(float v) {
        return !Float.isNaN(v) && !Float.isInfinite(v);
    }
}
