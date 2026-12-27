package cn.cyps.xyz3d.editor;

import android.opengl.GLES30;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.HashSet;

import cn.cyps.xyz3d.engine.Mat4;
import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Shader;
import cn.cyps.xyz3d.engine.Vec3;

/**
 * 建模模式的叠加层：线框、顶点圆点、选中面高亮、选中顶点。
 *
 * 单独一个类的原因：这些几何要跟着"当前选中态"每帧变，跟主渲染那种
 * "一个物体一次 draw" 不是一回事；塞进 EditorRenderer 会把主路径也搅乱。
 *
 * 顶点数据都留在物体局部空间，靠着色器的 uModel 变换 —— 相机转动不用重建缓冲区。
 * 深度上做了 bias（往相机方向挪一点点），这样贴在表面上的线和点不会 z-fighting。
 */
final class OverlayRenderer {

    /** 线框三角形超过这个数就不画线框了：不是建模目标，还要保帧率 */
    private static final int MAX_WIRE_TRIS = 8000;

    /* ---- 骨骼叠加层（v0.16）配色/尺寸：选中荧光绿，其余米白/灰 ---- */
    private static final float[] BONE_LINE_COLOR = { 0.62f, 0.64f, 0.72f, 0.92f };
    private static final float[] BONE_DOT_COLOR = { 0.953f, 0.941f, 0.910f, 0.96f };
    private static final float[] BONE_SELECTED_COLOR = { 0.847f, 1f, 0.243f, 1f };
    private static final float BONE_DOT_DP = 8f;
    private static final float BONE_SELECTED_DOT_DP = 14f;

    private static final String VS =
            "#version 300 es\n" +
            "layout(location = 0) in vec3 aPos;\n" +
            "uniform mat4 uViewProj;\n" +
            "uniform mat4 uModel;\n" +
            "uniform float uBias;\n" +
            "uniform float uPointSize;\n" +
            "void main() {\n" +
            "  vec4 p = uViewProj * (uModel * vec4(aPos, 1.0));\n" +
            "  p.z -= uBias * p.w;\n" +
            "  gl_Position = p;\n" +
            "  gl_PointSize = uPointSize;\n" +
            "}\n";

    private static final String FS =
            "#version 300 es\n" +
            "precision mediump float;\n" +
            "uniform vec4 uColor;\n" +
            "out vec4 fragColor;\n" +
            "void main() { fragColor = uColor; }\n";

    /** 一组 GL 缓冲区 + 一份 CPU 侧顶点数组 */
    private static final class Batch {
        int vao, vbo, count;
        float[] data;
        boolean dirty;

        void init() {
            int[] a = new int[1];
            GLES30.glGenVertexArrays(1, a, 0);
            vao = a[0];
            int[] b = new int[1];
            GLES30.glGenBuffers(1, b, 0);
            vbo = b[0];
            GLES30.glBindVertexArray(vao);
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo);
            GLES30.glEnableVertexAttribArray(0);
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0);
            GLES30.glBindVertexArray(0);
        }

        void set(float[] d) {
            data = d;
            count = d == null ? 0 : d.length / 3;
            dirty = true;
        }

        void flush() {
            if (!dirty) return;
            dirty = false;
            if (count == 0) return;
            FloatBuffer fb = ByteBuffer.allocateDirect(data.length * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
            fb.put(data).position(0);
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo);
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.length * 4, fb, GLES30.GL_DYNAMIC_DRAW);
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0);
        }

        void draw(int mode) {
            if (count == 0) return;
            GLES30.glBindVertexArray(vao);
            GLES30.glDrawArrays(mode, 0, count);
            GLES30.glBindVertexArray(0);
        }

        void dispose() {
            if (vao != 0) GLES30.glDeleteVertexArrays(1, new int[]{vao}, 0);
            if (vbo != 0) GLES30.glDeleteBuffers(1, new int[]{vbo}, 0);
            vao = 0;
            vbo = 0;
        }
    }

    private Shader shader;
    private final Batch wire = new Batch();
    private final Batch points = new Batch();
    private final Batch face = new Batch();
    private final Batch one = new Batch();
    private final Batch edge = new Batch();
    private final Batch edgeDots = new Batch();
    private final Batch loop = new Batch();
    /* 骨骼叠加层单独用 4 个 Batch：和建模叠加层的缓存互不干扰（两套数据/两种颜色分开画） */
    private final Batch boneLines = new Batch();
    private final Batch boneHiLine = new Batch();
    private final Batch boneDots = new Batch();
    private final Batch boneHiDot = new Batch();

    private static final class CacheKey {
        int meshId = -1;
        int version = -1;
        int extra = -1;
    }

    private CacheKey wireKey = new CacheKey();
    private CacheKey pointKey = new CacheKey();
    private CacheKey faceKey = new CacheKey();
    private CacheKey oneKey = new CacheKey();
    private CacheKey edgeKey = new CacheKey();
    private CacheKey loopKey = new CacheKey();
    private float[] wireBuf;
    private float[] pointBuf;
    private float[] faceBuf;
    private float[] oneBuf;
    private float[] edgeBuf;

    void init() {
        shader = new Shader("overlay", VS, FS);
        wire.init();
        points.init();
        face.init();
        one.init();
        edge.init();
        edgeDots.init();
        loop.init();
        boneLines.init();
        boneHiLine.init();
        boneDots.init();
        boneHiDot.init();
    }

    void dispose() {
        wire.dispose();
        points.dispose();
        face.dispose();
        one.dispose();
        edge.dispose();
        edgeDots.dispose();
        loop.dispose();
        boneLines.dispose();
        boneHiLine.dispose();
        boneDots.dispose();
        boneHiDot.dispose();
    }

    /**
     * @param viewProj 当前 投影×视图
     * @param density  屏幕像素密度（点的大小按 dp 折算）
     */
    void draw(Mat4 viewProj, SceneObject sel, EditState st, float density) {
        if (shader == null || sel == null || sel.mesh == null) return;
        MeshData m = sel.mesh;
        Mat4 model = sel.matrix();

        shader.use();
        shader.setMat4("uViewProj", viewProj);
        shader.setMat4("uModel", model);

        GLES30.glEnable(GLES30.GL_BLEND);
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA);
        GLES30.glDepthMask(false);

        // 1) 选中面：半透明荧光绿，先画（后画的线和点才在上面）
        if (st.hasFace()) {
            if (needs(faceKey, m, st.faceTri)) {
                faceBuf = buildFaces(m, st.faceTris);
                face.set(faceBuf);
                mark(faceKey, m, st.faceTri);
            }
            shader.setVec4("uColor", 0.847f, 1f, 0.243f, 0.30f);
            shader.setFloat("uBias", 0.0016f);
            shader.setFloat("uPointSize", 1f);
            face.flush();
            face.draw(GLES30.GL_TRIANGLES);
        }

        // 2) 线框：暗一点，别抢形状的注意力
        if (m.triangleCount() <= MAX_WIRE_TRIS) {
            if (needs(wireKey, m, 0)) {
                wireBuf = buildWire(m);
                wire.set(wireBuf);
                mark(wireKey, m, 0);
            }
            shader.setVec4("uColor", 0.62f, 0.63f, 0.70f, 0.55f);
            shader.setFloat("uBias", 0.0012f);
            shader.setFloat("uPointSize", 1f);
            wire.flush();
            wire.draw(GLES30.GL_LINES);
        }

        // 3) 顶点：小圆点，方便看到可以拖哪里
        if (needs(pointKey, m, 0)) {
            pointBuf = Arrays.copyOf(m.pos, m.pos.length);
            points.set(pointBuf);
            mark(pointKey, m, 0);
        }
        shader.setVec4("uColor", 0.95f, 0.94f, 0.91f, 0.85f);
        shader.setFloat("uBias", 0.0012f);
        shader.setFloat("uPointSize", 5f * density);
        points.flush();
        points.draw(GLES30.GL_POINTS);

        // 4) 选中的顶点：更大、荧光绿
        if (st.hasVertex() && st.vertIndex < m.vertexCount()) {
            if (needs(oneKey, m, st.vertIndex)) {
                int o = st.vertIndex * 3;
                oneBuf = new float[]{ m.pos[o], m.pos[o + 1], m.pos[o + 2] };
                one.set(oneBuf);
                mark(oneKey, m, st.vertIndex);
            }
            shader.setVec4("uColor", 0.847f, 1f, 0.243f, 1f);
            shader.setFloat("uBias", 0.0016f);
            shader.setFloat("uPointSize", 11f * density);
            one.flush();
            one.draw(GLES30.GL_POINTS);
        }

        // 5) 选中的边：一条荧光线 + 两个端点，盖在最上面
        if (st.hasEdge()) {
            int ea = st.edgeA;
            int eb = st.edgeB;
            if (ea >= 0 && eb >= 0 && ea < m.vertexCount() && eb < m.vertexCount()) {
                int extra = (ea << 8) ^ eb;
                if (needs(edgeKey, m, extra)) {
                    int oa = ea * 3;
                    int ob = eb * 3;
                    edgeBuf = new float[]{
                            m.pos[oa], m.pos[oa + 1], m.pos[oa + 2],
                            m.pos[ob], m.pos[ob + 1], m.pos[ob + 2]};
                    edge.set(edgeBuf);
                    edgeDots.set(new float[]{
                            m.pos[oa], m.pos[oa + 1], m.pos[oa + 2],
                            m.pos[ob], m.pos[ob + 1], m.pos[ob + 2]});
                    mark(edgeKey, m, extra);
                }
                shader.setVec4("uColor", 0.847f, 1f, 0.243f, 1f);
                shader.setFloat("uBias", 0.0022f);
                shader.setFloat("uPointSize", 1f);
                edge.flush();
                edge.draw(GLES30.GL_LINES);
                shader.setFloat("uPointSize", 10f * density);
                edgeDots.flush();
                edgeDots.draw(GLES30.GL_POINTS);
            }
        }

        // 6) 边环：一圈边都点亮（比单条边暗一点，主次分明）
        if (st.edgeLoop != null && st.edgeLoop.length > 0) {
            int extra = st.edgeLoop.length * 131 + st.edgeLoop[0];
            if (needs(loopKey, m, extra)) {
                loop.set(buildEdgeLoop(m, st.edgeLoop));
                mark(loopKey, m, extra);
            }
            shader.setVec4("uColor", 0.847f, 1f, 0.243f, 0.85f);
            shader.setFloat("uBias", 0.0019f);
            shader.setFloat("uPointSize", 1f);
            loop.flush();
            loop.draw(GLES30.GL_LINES);
        }

        GLES30.glDepthMask(true);
        GLES30.glDisable(GLES30.GL_BLEND);
    }

    /* ---------------------------------------------------------------- 骨骼叠加层（v0.16） */

    /**
     * 画选中带骨架物体的骨链：每根有合法父骨骼的骨骼画「父关节 → 关节」的线，每根骨骼画一个关节圆点。
     * 关节位置 = 当前姿态（Skeleton.boneMatrices() 的 M_i 变换绑定空间 restPos，见 boneJointPositions）；
     * 选中骨骼（selectedBone）荧光绿 + 更大的圆点（有父段时该段线也高亮），其余线灰、点米白。
     * 骨骼是辅助层：关掉深度测试直接盖在物体上（x-ray），否则关节在网格内部会被挡住；画完恢复状态。
     * 与建模叠加层互斥调用：建模子模式下调用方会跳过本方法（hideOverlay 时也不调用），不抢建模线框/顶点。
     * 空骨架 / 坏数据只跳过对应骨骼，不抛异常。
     */
    void drawBones(Mat4 viewProj, SceneObject sel, int selectedBone, float density) {
        if (shader == null || viewProj == null || sel == null || sel.rig == null) return;
        Skeleton rig = sel.rig;
        int n = rig.bones.size();
        if (n <= 0) return;
        Vec3[] joints = boneJointPositions(rig);
        if (joints.length != n) return;
        int hi = selectedBone;
        if (hi < 0 || hi >= n || rig.bones.get(hi) == null) hi = -1;

        // 每个骨骼最多贡献 6 float 线 + 3 float 点；按上限一次分配，省得每帧 ArrayList 装箱
        float[] otherLines = new float[n * 6];
        int ol = 0;
        float[] hiLine = new float[6];
        int hl = 0;
        float[] otherDots = new float[n * 3];
        int od = 0;
        float[] hiDot = new float[3];
        int hd = 0;
        for (int i = 0; i < n; i++) {
            Skeleton.Bone b = rig.bones.get(i);
            if (b == null) continue;
            Vec3 p = joints[i];
            if (p == null || !isFinite(p.x) || !isFinite(p.y) || !isFinite(p.z)) continue;
            if (i == hi) {
                hiDot[0] = p.x; hiDot[1] = p.y; hiDot[2] = p.z;
                hd = 3;
            } else {
                otherDots[od++] = p.x; otherDots[od++] = p.y; otherDots[od++] = p.z;
            }
            int par = b.parent;
            // 只有合法父骨骼（非根/非自引用/非越界/父项非 null）才有父→子线段
            if (par >= 0 && par < n && par != i && rig.bones.get(par) != null) {
                Vec3 pp = joints[par];
                if (pp != null && isFinite(pp.x) && isFinite(pp.y) && isFinite(pp.z)) {
                    if (i == hi) {
                        hiLine[0] = pp.x; hiLine[1] = pp.y; hiLine[2] = pp.z;
                        hiLine[3] = p.x; hiLine[4] = p.y; hiLine[5] = p.z;
                        hl = 6;
                    } else {
                        otherLines[ol++] = pp.x; otherLines[ol++] = pp.y; otherLines[ol++] = pp.z;
                        otherLines[ol++] = p.x; otherLines[ol++] = p.y; otherLines[ol++] = p.z;
                    }
                }
            }
        }
        if (ol == 0 && hl == 0 && od == 0 && hd == 0) return;

        float d = (density > 0f && isFinite(density)) ? density : 1f;
        shader.use();
        shader.setMat4("uViewProj", viewProj);
        shader.setMat4("uModel", sel.matrix()); // 骨链在网格局部空间，和物体同一个模型矩阵

        GLES30.glEnable(GLES30.GL_BLEND);
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA);
        GLES30.glDepthMask(false);
        GLES30.glDisable(GLES30.GL_DEPTH_TEST); // x-ray：骨骼辅助层盖在物体上

        // 1) 未选中骨链线：灰
        if (ol > 0) {
            boneLines.set(Arrays.copyOf(otherLines, ol));
            setColor(BONE_LINE_COLOR);
            shader.setFloat("uBias", 0f);
            shader.setFloat("uPointSize", 1f);
            boneLines.flush();
            boneLines.draw(GLES30.GL_LINES);
        }
        // 2) 选中骨骼的骨链线：荧光绿（根骨骼没有父段，只在下面把圆点高亮）
        if (hl > 0) {
            boneHiLine.set(hiLine);
            setColor(BONE_SELECTED_COLOR);
            shader.setFloat("uBias", 0f);
            shader.setFloat("uPointSize", 1f);
            boneHiLine.flush();
            boneHiLine.draw(GLES30.GL_LINES);
        }
        // 3) 未选中关节：米白小圆点
        if (od > 0) {
            boneDots.set(Arrays.copyOf(otherDots, od));
            setColor(BONE_DOT_COLOR);
            shader.setFloat("uBias", 0f);
            shader.setFloat("uPointSize", BONE_DOT_DP * d);
            boneDots.flush();
            boneDots.draw(GLES30.GL_POINTS);
        }
        // 4) 选中关节：更大的荧光绿圆点，压在最上面
        if (hd > 0) {
            boneHiDot.set(hiDot);
            setColor(BONE_SELECTED_COLOR);
            shader.setFloat("uBias", 0f);
            shader.setFloat("uPointSize", BONE_SELECTED_DOT_DP * d);
            boneHiDot.flush();
            boneHiDot.draw(GLES30.GL_POINTS);
        }

        GLES30.glEnable(GLES30.GL_DEPTH_TEST);
        GLES30.glDepthMask(true);
        GLES30.glDisable(GLES30.GL_BLEND);
    }

    private void setColor(float[] c) {
        shader.setVec4("uColor", c[0], c[1], c[2], c[3]);
    }

    /**
     * 当前姿态下每根骨骼关节的网格局部坐标（v0.16，纯数学，不碰 GL）：
     * 绑定空间关节 restPos 经 Skeleton.boneMatrices() 的 M_i 变换（M_i * restPos_i）。
     * 返回数组长度 = bones.size()，下标与骨骼对齐；null/空骨架返回空数组。
     * null 骨骼 / null 或非有限 restPos 按 0 兜底（与 Skeleton 内部 safeVec 一致）；
     * boneMatrices 抛异常（如极深链栈溢出）时退化为绑定姿态 restPos，不拖垮绘制/触摸。
     */
    static Vec3[] boneJointPositions(Skeleton rig) {
        if (rig == null || rig.bones.isEmpty()) return new Vec3[0];
        int n = rig.bones.size();
        Mat4[] mats = null;
        try {
            mats = rig.boneMatrices();
        } catch (Throwable ignored) {
            mats = null; // 极端异常：退化为绑定姿态
        }
        Vec3[] out = new Vec3[n];
        for (int i = 0; i < n; i++) {
            Vec3 rest = safeRestPos(rig.bones.get(i));
            Mat4 m = (mats != null && i < mats.length) ? mats[i] : null;
            out[i] = m == null ? rest : m.transformPoint(rest);
        }
        return out;
    }

    /**
     * 骨骼点选（v0.16，纯数学，不碰 GL）：把 o 当前姿态的关节经 viewProj * o.matrix() 投到屏幕，
     * 返回屏幕距离 (x,y) 最近且在 tolerance 像素内的骨骼下标；无命中/无骨架/坏参数返回 -1。
     * 跳过相机后方（w < 1e-6）、投影非有限与 null 骨骼；只认关节圆点（和画出来的圆点一致），不认骨链线段；
     * 距离相同取下标小者（严格 < 更新），容差按 <= tolerance（与 MeshPick.pickVertex 同约定）。
     */
    static int pickBoneAt(SceneObject o, Mat4 viewProj, int viewW, int viewH,
                          float x, float y, float tolerance) {
        if (o == null || o.rig == null || viewProj == null || viewW <= 0 || viewH <= 0) return -1;
        if (Float.isNaN(x) || Float.isNaN(y) || Float.isNaN(tolerance)) return -1;
        if (tolerance < 0f) tolerance = 0f;
        int n = o.rig.bones.size();
        if (n == 0) return -1;
        Vec3[] joints = boneJointPositions(o.rig);
        if (joints.length != n) return -1;
        Mat4 mvp = viewProj.mul(o.matrix());
        float[] a = mvp.m;
        float tol2 = tolerance * tolerance;
        int best = -1;
        float bestD2 = Float.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            if (o.rig.bones.get(i) == null) continue;
            Vec3 p = joints[i];
            if (p == null || !isFinite(p.x) || !isFinite(p.y) || !isFinite(p.z)) continue;
            // 投影换算与 MeshPick / EditorView.project 完全一致：clip → NDC → 屏幕像素（y 向下）
            float cx = a[0] * p.x + a[4] * p.y + a[8] * p.z + a[12];
            float cy = a[1] * p.x + a[5] * p.y + a[9] * p.z + a[13];
            float cw = a[3] * p.x + a[7] * p.y + a[11] * p.z + a[15];
            if (!(cw > 1e-6f)) continue; // 相机后方 / 相机平面上：投影无意义
            float sx = (cx / cw * 0.5f + 0.5f) * viewW;
            float sy = (1f - (cy / cw * 0.5f + 0.5f)) * viewH;
            if (!isFinite(sx) || !isFinite(sy)) continue;
            float dx = sx - x;
            float dy = sy - y;
            float d2 = dx * dx + dy * dy;
            if (d2 <= tol2 && d2 < bestD2) {
                bestD2 = d2;
                best = i;
            }
        }
        return best;
    }

    /** 骨骼 restPos 的安全取值：null / 非有限分量按 0（与 Skeleton.safeVec 的兜底一致）。 */
    private static Vec3 safeRestPos(Skeleton.Bone b) {
        if (b == null || b.restPos == null) return Vec3.zero();
        Vec3 r = b.restPos;
        if (isFinite(r.x) && isFinite(r.y) && isFinite(r.z)) return r;
        return new Vec3(finiteOrZero(r.x), finiteOrZero(r.y), finiteOrZero(r.z));
    }

    private static boolean isFinite(float v) {
        return !Float.isNaN(v) && !Float.isInfinite(v);
    }

    private static float finiteOrZero(float v) {
        return isFinite(v) ? v : 0f;
    }

    /** 边环（EdgeEdit.edges 的下标数组）→ 线框顶点数组 */
    private static float[] buildEdgeLoop(MeshData m, int[] loopEdges) {
        int[] all = EdgeEdit.edges(m);
        float[] out = new float[loopEdges.length * 6];
        int n = 0;
        for (int i = 0; i < loopEdges.length; i++) {
            int ei = loopEdges[i];
            if (ei < 0 || ei * 2 + 1 >= all.length) continue;
            int va = all[ei * 2];
            int vb = all[ei * 2 + 1];
            if (va < 0 || vb < 0 || va >= m.vertexCount() || vb >= m.vertexCount()) continue;
            int oa = va * 3, ob = vb * 3;
            out[n++] = m.pos[oa];
            out[n++] = m.pos[oa + 1];
            out[n++] = m.pos[oa + 2];
            out[n++] = m.pos[ob];
            out[n++] = m.pos[ob + 1];
            out[n++] = m.pos[ob + 2];
        }
        return Arrays.copyOf(out, n);
    }

    private static boolean needs(CacheKey k, MeshData m, int extra) {
        return k.meshId != System.identityHashCode(m) || k.version != versionOf(m) || k.extra != extra;
    }

    private static int versionOf(MeshData m) {
        return m.pos.length * 31 + m.tri.length;
    }

    private static void mark(CacheKey k, MeshData m, int extra) {
        k.meshId = System.identityHashCode(m);
        k.version = versionOf(m);
        k.extra = extra;
    }

    /**
     * 唯一的边（每对顶点只画一次），局部空间。
     *
     * 容量：每三角形最多贡献 3 条边，每条边 2 个顶点 × 3 个 float = 6 个 float，
     * 所以上限是 三角形数 × 3 × 6。这里必须按上限分配 —— 面数少的网格（平面只有 2 个三角形）
     * 去重后的边占比很高，按"去重后"估算一定会越界（真机踩过：length=12; index=12）。
     */
    private static float[] buildWire(MeshData m) {
        int tris = m.triangleCount();
        float[] out = new float[Math.max(1, tris * 18)];
        int n = 0;
        HashSet<Long> seen = new HashSet<Long>();
        for (int t = 0; t < tris; t++) {
            int a = m.tri[t * 3] & 0xFFFF;
            int b = m.tri[t * 3 + 1] & 0xFFFF;
            int c = m.tri[t * 3 + 2] & 0xFFFF;
            n = addEdge(m, out, n, seen, a, b);
            n = addEdge(m, out, n, seen, b, c);
            n = addEdge(m, out, n, seen, c, a);
        }
        return Arrays.copyOf(out, n);
    }

    private static int addEdge(MeshData m, float[] out, int n, HashSet<Long> seen, int a, int b) {
        int vc = m.vertexCount();
        if (a < 0 || b < 0 || a >= vc || b >= vc) return n; // 坏索引只跳过，不让渲染线程崩
        int lo = a < b ? a : b;
        int hi = a < b ? b : a;
        Long key = Long.valueOf(((long) lo << 32) | (hi & 0xffffffffL));
        if (seen.contains(key)) return n;
        if (n + 6 > out.length) return n; // 理论上到不了，兜底
        seen.add(key);
        int oa = a * 3, ob = b * 3;
        out[n++] = m.pos[oa];
        out[n++] = m.pos[oa + 1];
        out[n++] = m.pos[oa + 2];
        out[n++] = m.pos[ob];
        out[n++] = m.pos[ob + 1];
        out[n++] = m.pos[ob + 2];
        return n;
    }

    private static float[] buildFaces(MeshData m, int[] tris) {
        if (tris == null || tris.length == 0) return new float[0];
        float[] out = new float[tris.length * 9];
        int n = 0;
        for (int i = 0; i < tris.length; i++) {
            int t = tris[i];
            if (t < 0 || t >= m.triangleCount()) continue;
            for (int k = 0; k < 3; k++) {
                int vi = m.tri[t * 3 + k] & 0xFFFF;
                if (vi >= m.vertexCount()) continue; // 坏索引只跳过
                int o = vi * 3;
                out[n++] = m.pos[o];
                out[n++] = m.pos[o + 1];
                out[n++] = m.pos[o + 2];
            }
        }
        return Arrays.copyOf(out, n);
    }
}
