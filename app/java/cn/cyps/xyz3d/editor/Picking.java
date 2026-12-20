package cn.cyps.xyz3d.editor;

import cn.cyps.xyz3d.engine.Mat4;
import cn.cyps.xyz3d.engine.Vec3;

/**
 * 屏幕坐标 ↔ 3D 空间的换算：射线拾取 + 轴拖拽的最近点。
 *
 * 这是编辑器的数学核心，也是唯一"错了就完全没法用"的部分：
 *   - 点哪儿就该选中哪儿（射线 vs AABB）
 *   - 拖轴时鼠标该贴着轴走（射线与轴的最近点）
 */
public final class Picking {

    private Picking() {}

    /** 一条射线：起点 + 单位方向 */
    public static final class Ray {
        public final Vec3 origin;
        public final Vec3 dir;
        public Ray(Vec3 origin, Vec3 dir) {
            this.origin = origin;
            this.dir = dir;
        }
    }

    /**
     * 屏幕像素 → 世界射线。
     * 做法：把屏幕点反投影到近裁剪面和远裁剪面，两点连线即射线。
     */
    public static Ray screenRay(Mat4 viewProj, int viewW, int viewH, float screenX, float screenY) {
        if (viewW <= 0 || viewH <= 0) return null;
        float ndcX = (screenX / viewW) * 2f - 1f;
        float ndcY = 1f - (screenY / viewH) * 2f;

        Mat4 inv = viewProj.invert();
        float[] a = inv.m;

        Vec3 near = unproject(a, ndcX, ndcY, -1f);
        Vec3 far = unproject(a, ndcX, ndcY, 1f);
        if (near == null || far == null) return null;
        Vec3 dir = far.sub(near).normalize();
        return new Ray(near, dir);
    }

    private static Vec3 unproject(float[] inv, float x, float y, float z) {
        float ox = inv[0] * x + inv[4] * y + inv[8] * z + inv[12];
        float oy = inv[1] * x + inv[5] * y + inv[9] * z + inv[13];
        float oz = inv[2] * x + inv[6] * y + inv[10] * z + inv[14];
        float ow = inv[3] * x + inv[7] * y + inv[11] * z + inv[15];
        if (Math.abs(ow) < 1e-8f) return null;
        return new Vec3(ox / ow, oy / ow, oz / ow);
    }

    /**
     * 射线与轴对齐包围盒求交（slab 法）。
     * 返回最近命中距离；没命中返回 -1。
     */
    public static float rayAABB(Ray ray, float[] box) {
        if (ray == null || box == null || box.length < 6) return -1f;
        float tmin = -Float.MAX_VALUE;
        float tmax = Float.MAX_VALUE;
        float[] o = { ray.origin.x, ray.origin.y, ray.origin.z };
        float[] d = { ray.dir.x, ray.dir.y, ray.dir.z };
        for (int i = 0; i < 3; i++) {
            float min = box[i];
            float max = box[i + 3];
            if (Math.abs(d[i]) < 1e-8f) {
                if (o[i] < min || o[i] > max) return -1f;
            } else {
                float t1 = (min - o[i]) / d[i];
                float t2 = (max - o[i]) / d[i];
                if (t1 > t2) { float tmp = t1; t1 = t2; t2 = tmp; }
                if (t1 > tmin) tmin = t1;
                if (t2 < tmax) tmax = t2;
                if (tmin > tmax) return -1f;
            }
        }
        if (tmin >= 0f) return tmin;
        return tmax >= 0f ? tmax : -1f;
    }

    /** 从场景里挑最近的物体；没挑中返回 null */
    public static SceneObject pick(SceneModel model, Mat4 viewProj, int viewW, int viewH, float x, float y) {
        Ray ray = screenRay(viewProj, viewW, viewH, x, y);
        if (ray == null) return null;
        SceneObject best = null;
        float bestT = Float.MAX_VALUE;
        for (int i = 0; i < model.objects.size(); i++) {
            SceneObject o = model.objects.get(i);
            float t = rayAABB(ray, o.aabb());
            if (t >= 0f && t < bestT) {
                bestT = t;
                best = o;
            }
        }
        return best;
    }

    /**
     * 射线与一条直线（p0 + t*dir）的最近点参数 t。
     * 拖拽轴时用它：t 的变化量就是物体沿轴移动的距离。
     * 两线接近平行时返回 NaN（此时拖拽无意义）。
     */
    public static float closestTOnLine(Ray ray, Vec3 p0, Vec3 dir) {
        if (ray == null) return Float.NaN;
        Vec3 w0 = p0.sub(ray.origin);
        float a = dir.dot(dir);
        float b = dir.dot(ray.dir);
        float c = ray.dir.dot(ray.dir);
        float d = dir.dot(w0);
        float e = ray.dir.dot(w0);
        float denom = a * c - b * b;
        if (Math.abs(denom) < 1e-8f) return Float.NaN;
        return (b * e - c * d) / denom;
    }

    /** 射线与任意平面（过 point，法线 normal）的交点；平行或交点在背后返回 null */
    public static Vec3 rayPlane(Ray ray, Vec3 point, Vec3 normal) {
        if (ray == null || normal == null) return null;
        float denom = normal.dot(ray.dir);
        if (Math.abs(denom) < 1e-6f) return null;
        float t = normal.dot(point.sub(ray.origin)) / denom;
        if (t < 0f) return null;
        return ray.origin.add(ray.dir.mul(t));
    }

    /** 射线与水平面 y = h 的交点；不相交返回 null */
    public static Vec3 rayPlaneY(Ray ray, float h) {
        if (ray == null || Math.abs(ray.dir.y) < 1e-6f) return null;
        float t = (h - ray.origin.y) / ray.dir.y;
        if (t < 0f) return null;
        return new Vec3(ray.origin.x + ray.dir.x * t, h, ray.origin.z + ray.dir.z * t);
    }
}
