package cn.cyps.xyz3d.editor;

import cn.cyps.xyz3d.engine.Mat4;
import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;

/**
 * 编辑模式下的精确拾取：世界射线 → 命中三角形（点面），屏幕像素 → 最近顶点（点模式）。
 *
 * 和 Picking 的分工：Picking 用 AABB 粗略挑物体，这里在选中物体的网格上做精确定位。
 * 一律把射线、顶点变换到物体局部空间算 —— 网格顶点坐标是局部的，素材最少也最不容易错。
 *
 * 纯数学，不 import android，可以在桌面 JVM 上跑单元测试。
 */
public final class MeshPick {

    /** 命中距离小于它就当没命中：避免把射线起点所在的面算成"命中" */
    private static final float MIN_T = 1e-6f;

    /** Möller–Trumbore 里判断射线与三角形平行的阈值 */
    private static final float PARALLEL_EPS = 1e-9f;

    private MeshPick() {}

    /**
     * 世界射线与网格求交，返回最近命中的三角形索引；没命中返回 -1。
     *
     * 做法：先用 model.invert() 把射线变回局部空间，再在局部空间做 Möller–Trumbore。
     * 局部空间里网格是"单位尺度"的，逐三角形计算最便宜；方向不归一化也没关系 ——
     * 仿射变换下 t 参数与变换前一致，归一化只是多一次开方。
     *
     * 不做背面剔除：编辑时从内壁看过去也要能选中，两面都算命中。
     */
    public static int pickFace(MeshData m, Mat4 model, Picking.Ray worldRay) {
        if (m == null || model == null || worldRay == null) return -1;
        int triCount = m.triangleCount();
        if (triCount == 0) return -1;
        Mat4 inv = model.invert();
        Vec3 o = inv.transformPoint(worldRay.origin);
        Vec3 d = inv.transformDirection(worldRay.dir);
        int vc = m.vertexCount();
        int best = -1;
        float bestT = Float.MAX_VALUE;
        for (int t = 0; t < triCount; t++) {
            int o3 = t * 3;
            int ia = m.tri[o3] & 0xFFFF;
            int ib = m.tri[o3 + 1] & 0xFFFF;
            int ic = m.tri[o3 + 2] & 0xFFFF;
            if (ia >= vc || ib >= vc || ic >= vc) continue;
            Vec3 a = m.vertex(ia);
            Vec3 e1 = m.vertex(ib).sub(a);
            Vec3 e2 = m.vertex(ic).sub(a);
            // 解 o + t*d = a + u*e1 + v*e2，u、v 落在三角形内就是命中
            Vec3 p = d.cross(e2);
            float det = e1.dot(p);
            if (det > -PARALLEL_EPS && det < PARALLEL_EPS) continue;
            float invDet = 1f / det;
            Vec3 tv = o.sub(a);
            float u = tv.dot(p) * invDet;
            if (u < 0f || u > 1f) continue;
            Vec3 q = tv.cross(e1);
            float v = d.dot(q) * invDet;
            if (v < 0f || u + v > 1f) continue;
            float tHit = e2.dot(q) * invDet;
            if (tHit > MIN_T && tHit < bestT) {
                bestT = tHit;
                best = t;
            }
        }
        return best;
    }

    /**
     * 屏幕点附近最近的顶点：所有顶点先按 viewProj * model 投到屏幕像素，
     * 取像素距离 <= tolPx 里最近的那个；没有返回 -1。
     *
     * 投影规则和 EditorView.project 保持一致（同一套 viewProj、同一套 NDC→像素换算），
     * 否则点选会和叠加层画出来的点差几个像素，看着就不跟手。
     */
    public static int pickVertex(MeshData m, Mat4 viewProj, Mat4 model,
                                 int viewW, int viewH, float screenX, float screenY, float tolPx) {
        if (m == null || viewProj == null || model == null) return -1;
        if (viewW <= 0 || viewH <= 0 || m.vertexCount() == 0) return -1;
        if (tolPx < 0f) tolPx = 0f;
        Mat4 mvp = viewProj.mul(model);
        float[] a = mvp.m;
        float tol2 = tolPx * tolPx;
        int best = -1;
        float bestD2 = Float.MAX_VALUE;
        for (int i = 0; i < m.vertexCount(); i++) {
            int o = i * 3;
            float x = m.pos[o];
            float y = m.pos[o + 1];
            float z = m.pos[o + 2];
            // clip = viewProj * model * local（列主序：m[0]*x + m[4]*y + m[8]*z + m[12]）
            float cx = a[0] * x + a[4] * y + a[8] * z + a[12];
            float cy = a[1] * x + a[5] * y + a[9] * z + a[13];
            float cw = a[3] * x + a[7] * y + a[11] * z + a[15];
            if (Math.abs(cw) < 1e-6f) continue; // 点在相机平面上，投影无意义
            float ndcX = cx / cw;
            float ndcY = cy / cw;
            float sx = (ndcX * 0.5f + 0.5f) * viewW;
            float sy = (1f - (ndcY * 0.5f + 0.5f)) * viewH;
            float dx = sx - screenX;
            float dy = sy - screenY;
            float d2 = dx * dx + dy * dy;
            if (d2 <= tol2 && d2 < bestD2) {
                bestD2 = d2;
                best = i;
            }
        }
        return best;
    }

    /**
     * 屏幕点附近的最近边：把 edges() 每条边的两端投影到屏幕，取点到线段距离最近
     * 且 <= tolPx 的边；返回边索引，没有返回 -1。
     *
     * 投影换算和 pickVertex 完全一致（同一套 viewProj * model、同一套 NDC→像素公式），
     * 边模式和顶点模式点选的手感才对得上，不会一个准一个偏。
     * 端点在相机背后（w < 1e-6）的边直接跳过：那种投影是翻折的，算出来的"距离"没有意义。
     */
    public static int pickEdge(MeshData m, Mat4 viewProj, Mat4 model,
                               int viewW, int viewH, float screenX, float screenY, float tolPx) {
        if (m == null || viewProj == null || model == null) return -1;
        if (viewW <= 0 || viewH <= 0 || m.vertexCount() == 0) return -1;
        if (tolPx < 0f) tolPx = 0f;
        int[] e = EdgeEdit.edges(m);
        int edgeCount = e.length / 2;
        if (edgeCount == 0) return -1;

        // 顶点只投影一次，所有边共用；每条边再算屏幕上的点到线段距离
        Mat4 mvp = viewProj.mul(model);
        float[] a = mvp.m;
        int vc = m.vertexCount();
        float[] sx = new float[vc];
        float[] sy = new float[vc];
        boolean[] projected = new boolean[vc];
        for (int i = 0; i < vc; i++) {
            int o = i * 3;
            float x = m.pos[o];
            float y = m.pos[o + 1];
            float z = m.pos[o + 2];
            float cx = a[0] * x + a[4] * y + a[8] * z + a[12];
            float cy = a[1] * x + a[5] * y + a[9] * z + a[13];
            float cw = a[3] * x + a[7] * y + a[11] * z + a[15];
            if (cw < 1e-6f) continue;
            sx[i] = (cx / cw * 0.5f + 0.5f) * viewW;
            sy[i] = (1f - (cy / cw * 0.5f + 0.5f)) * viewH;
            projected[i] = true;
        }

        float tol2 = tolPx * tolPx;
        int best = -1;
        float bestD2 = Float.MAX_VALUE;
        for (int i = 0; i < edgeCount; i++) {
            int ia = e[i * 2];
            int ib = e[i * 2 + 1];
            if (!projected[ia] || !projected[ib]) continue;
            float ax = sx[ia];
            float ay = sy[ia];
            float bx = sx[ib];
            float by = sy[ib];
            // 点到线段距离的平方：把投影参数 t 夹到 [0,1]，线段退化成点时 t 取 0
            float dx = bx - ax;
            float dy = by - ay;
            float len2 = dx * dx + dy * dy;
            float t = 0f;
            if (len2 > 1e-12f) {
                t = ((screenX - ax) * dx + (screenY - ay) * dy) / len2;
                if (t < 0f) t = 0f;
                else if (t > 1f) t = 1f;
            }
            float qx = ax + t * dx;
            float qy = ay + t * dy;
            float ddx = screenX - qx;
            float ddy = screenY - qy;
            float d2 = ddx * ddx + ddy * ddy;
            if (d2 <= tol2 && d2 < bestD2) {
                bestD2 = d2;
                best = i;
            }
        }
        return best;
    }

    /** 顶点世界坐标：模型矩阵变换局部顶点。索引越界返回零向量，调用方从选中态拿到的索引本来就不会越界。 */
    public static Vec3 worldVertex(MeshData m, Mat4 model, int index) {
        if (m == null || model == null || index < 0 || index >= m.vertexCount()) return Vec3.zero();
        return model.transformPoint(m.vertex(index));
    }
}
