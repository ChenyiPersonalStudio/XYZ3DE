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
    }

    void dispose() {
        wire.dispose();
        points.dispose();
        face.dispose();
        one.dispose();
        edge.dispose();
        edgeDots.dispose();
        loop.dispose();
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
