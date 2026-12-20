package cn.cyps.xyz3d.engine;

/**
 * 级联阴影的纯数学部分：视锥分割 + 每级光矩阵。
 *
 * 三级级联的覆盖范围按契约是 3D 世界的 0-6 / 6-16 / 16-40 单位（离相机多远）。
 * 分割用对数/线性混合（混合系数 0.55）：纯对数在近处太密、纯线性在远处太糊，
 * 混合之后近处细、远处粗，正好贴近上面那三段的划分。
 *
 * 这个类不 import android，也不碰任何 GL 调用，所以 tools/CascadeTest 能在桌面 JVM 上直接跑。
 * 真正的 FBO / 深度纹理在 EditorRenderer 里（engine 包要保持可测）。
 */
public final class ShadowCascade {

    /** 级联数量：契约规定 3 级 */
    public static final int COUNT = 3;

    /** 阴影最远覆盖距离（世界单位）：40 之外不再采样阴影，契约规定的第三级远平面 */
    public static final float SHADOW_FAR = 40f;

    /** 对数分割的权重：0 = 纯线性，1 = 纯对数；0.55 时 0.1~40 分成约 6.4 / 15.0 / 40 */
    private static final float LOG_WEIGHT = 0.55f;

    /** 退化半径下限，避免光矩阵出现 0 尺寸的正交盒 */
    private static final float MIN_RADIUS = 0.01f;

    private ShadowCascade() {}

    /**
     * 把 [near, far] 分成 count 段，返回每段的远平面距离（递增，最后一个是 far）。
     * 用对数/线性混合分割：d_i = w * near * (far/near)^(i/count) + (1-w) * (near + (far-near)*i/count)。
     * 参数不合法时兜底成能用的值，不抛异常（调用方是渲染循环，不希望崩）。
     */
    public static float[] splitDepths(float near, float far, int count) {
        if (count <= 0) return new float[0];
        float n = near;
        if (!(n > 0f) || Float.isInfinite(n)) n = 0.1f; // NaN/负数/0 都兜底
        float f = far;
        if (!(f > n) || Float.isInfinite(f)) f = n + 1f;
        float[] out = new float[count];
        if (count == 1) {
            out[0] = f;
            return out;
        }
        for (int i = 1; i <= count; i++) {
            float t = (float) i / (float) count;
            float log = n * (float) Math.pow(f / n, t);
            float lin = n + (f - n) * t;
            out[i - 1] = LOG_WEIGHT * log + (1f - LOG_WEIGHT) * lin;
        }
        // 契约要求最后一级严格覆盖 far：混合公式算出来会略小于 far，这里钉死
        out[count - 1] = f;
        return out;
    }

    /**
     * 每级的光矩阵：直接复用 ShadowMap 的光相机数学（方向光、正交、包围球），
     * 这样级联和 v0.6 的单张阴影用同一套约定，深度 pass 与主 pass 不会错位。
     */
    public static Mat4 lightViewProj(Vec3 lightDir, Vec3 center, float radius) {
        return ShadowMap.computeLightViewProj(lightDir, center, radius);
    }

    /**
     * 视锥切片 [sliceNear, sliceFar] 的 8 个世界空间角点（先近平面 4 个，再远平面 4 个，
     * 每个平面按 (x,y) 的 (-1,-1) (1,-1) (-1,1) (1,1) 顺序）。
     *
     * 做法是把 NDC 的 8 个角用 viewProj 的逆矩阵反投影回世界。相机投影是标准透视
     * （Mat4.perspective：近平面 NDC z=-1、远平面 +1），所以切片深度要先按相机
     * near/far 换算成 NDC z，不能直接把 sliceNear 当成 -1。
     */
    public static Vec3[] frustumSliceCorners(Mat4 invViewProj, float cameraNear, float cameraFar,
                                             float sliceNear, float sliceFar) {
        if (invViewProj == null) return new Vec3[0];
        float n = cameraNear > 0f ? cameraNear : 0.1f;
        float f = cameraFar > n ? cameraFar : n + 1f;
        float zn = ndcZ(n, f, sliceNear);
        float zf = ndcZ(n, f, sliceFar);
        Vec3[] out = new Vec3[8];
        int k = 0;
        float[] zs = new float[] { zn, zf };
        for (int s = 0; s < 2; s++) {
            for (int i = 0; i < 4; i++) {
                float x = (i & 1) == 0 ? -1f : 1f;
                float y = (i & 2) == 0 ? -1f : 1f;
                out[k++] = invViewProj.transformPoint(new Vec3(x, y, zs[s]));
            }
        }
        return out;
    }

    /** 透视投影下"视空间深度 depth"对应的 NDC z（depth 从相机沿视线方向量） */
    private static float ndcZ(float near, float far, float depth) {
        float d = depth > near ? depth : near;
        if (d > far) d = far;
        return (far + near) / (far - near) - (2f * far * near) / ((far - near) * d);
    }

    /**
     * 一组点的包围球：球心 = 点的平均值，半径 = 到球心的最大距离。
     * 返回 {cx, cy, cz, radius}。空数组/全非法点返回半径 0.5 的兜底球，不抛异常。
     *
     * 为什么球心用平均值：视锥切片是凸多面体，到固定点的距离是凸函数，
     * 最大值一定落在角点上，所以"角点到球心的最大距离"就是整个切片的包围半径。
     */
    public static float[] fitBounds(Vec3[] points) {
        if (points == null || points.length == 0) return new float[] { 0f, 0f, 0f, 0.5f };
        float sx = 0f, sy = 0f, sz = 0f;
        int n = 0;
        for (int i = 0; i < points.length; i++) {
            Vec3 p = points[i];
            if (p == null) continue;
            if (Float.isNaN(p.x) || Float.isNaN(p.y) || Float.isNaN(p.z)) continue;
            if (Float.isInfinite(p.x) || Float.isInfinite(p.y) || Float.isInfinite(p.z)) continue;
            sx += p.x;
            sy += p.y;
            sz += p.z;
            n++;
        }
        if (n == 0) return new float[] { 0f, 0f, 0f, 0.5f };
        float cx = sx / n;
        float cy = sy / n;
        float cz = sz / n;
        float r2 = 0f;
        for (int i = 0; i < points.length; i++) {
            Vec3 p = points[i];
            if (p == null) continue;
            float dx = p.x - cx;
            float dy = p.y - cy;
            float dz = p.z - cz;
            float d2 = dx * dx + dy * dy + dz * dz;
            if (d2 > r2) r2 = d2;
        }
        float r = (float) Math.sqrt(r2);
        if (!(r >= MIN_RADIUS)) r = MIN_RADIUS;
        return new float[] { cx, cy, cz, r };
    }
}
