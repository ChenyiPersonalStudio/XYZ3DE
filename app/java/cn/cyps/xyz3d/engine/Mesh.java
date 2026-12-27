package cn.cyps.xyz3d.engine;

import android.opengl.GLES30;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;

/**
 * 网格：一组顶点 + 索引，以及它们在 GPU 上的缓冲区（VAO/VBO/EBO）。
 *
 * 顶点格式是交错的：每个顶点 6 个 float = 位置(xyz) + 法线(xyz)。
 * 交错存储对 GPU 更友好（一次读连续内存），也是业界常见做法。
 *
 * v0.13 起可选带一份 UV 缓冲（每顶点 2 float，绑到 attribute location 2）：
 * 只有导入的、带 UV 的网格才建它；没有 UV 的网格不建也不启用 location 2，VAO 行为与旧版完全一致。
 */
public final class Mesh {
    /** 每个顶点的 float 数量：3 位置 + 3 法线 */
    public static final int FLOATS_PER_VERTEX = 6;

    private final int vertexArray;
    private final int vertexBuffer;
    private final int indexBuffer;
    /** 可选 UV 缓冲；0 = 没有 UV（不绑定 attribute 2） */
    private final int uvBuffer;
    private final int indexCount;
    /** CPU 侧原始数据：建模模式要拿它焊接成可编辑网格 */
    private final float[] cpuVertices;
    private final short[] cpuIndices;
    /**
     * 动态更新用的直接缓冲区（v0.16，仅 updateInterleaved 过的网格才分配）：
     * 复用同一块 direct buffer 做 glBufferSubData，避免播放骨骼动画时每帧 new 一块直接内存。
     */
    private FloatBuffer staging;

    private Mesh(int vertexArray, int vertexBuffer, int indexBuffer, int uvBuffer, int indexCount,
                 float[] cpuVertices, short[] cpuIndices) {
        this.vertexArray = vertexArray;
        this.vertexBuffer = vertexBuffer;
        this.indexBuffer = indexBuffer;
        this.uvBuffer = uvBuffer;
        this.indexCount = indexCount;
        this.cpuVertices = cpuVertices;
        this.cpuIndices = cpuIndices;
    }

    /** 交错顶点（每顶点 6 float）；建模入口要用，别改成 null */
    public float[] cpuVertices() { return cpuVertices; }

    /** 三角形索引 */
    public short[] cpuIndices() { return cpuIndices; }

    public int indexCount() { return indexCount; }

    /** 是否有可用的 UV 缓冲（attribute location 2）；没有时着色器走三平面贴图 */
    public boolean hasUv() { return uvBuffer != 0; }

    /**
     * 从交错顶点数组 + 索引创建网格（无 UV，旧签名行为不变）。
     * 注意：必须在 GL 线程（Renderer 回调）里调用，因为要创建 GPU 资源。
     */
    public static Mesh create(float[] vertices, short[] indices) {
        return create(vertices, indices, null);
    }

    /**
     * 同 create，但可选带 UV：uvs 每顶点 2 float（长度 = 顶点数 * 2，左上原点）。
     * uvs 为 null 或长度不合法按无 UV 处理（不创建 UV 缓冲、不启用 attribute 2）。
     */
    public static Mesh create(float[] vertices, short[] indices, float[] uvs) {
        int vertexCount = vertices.length / FLOATS_PER_VERTEX;
        if (uvs != null && (uvs.length == 0 || uvs.length != vertexCount * 2)) uvs = null;

        int[] buffers = new int[1];
        GLES30.glGenBuffers(1, buffers, 0);

        FloatBuffer vb = ByteBuffer.allocateDirect(vertices.length * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer();
        vb.put(vertices).position(0);

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffers[0]);
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, vertices.length * 4, vb, GLES30.GL_STATIC_DRAW);

        int[] ibos = new int[1];
        GLES30.glGenBuffers(1, ibos, 0);
        ShortBuffer ib = ByteBuffer.allocateDirect(indices.length * 2)
                .order(ByteOrder.nativeOrder())
                .asShortBuffer();
        ib.put(indices).position(0);

        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibos[0]);
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, indices.length * 2, ib, GLES30.GL_STATIC_DRAW);

        // 可选 UV 缓冲：只有真的有 UV 才生成，否则连 glGenBuffers 都不调
        int uvBuffer = 0;
        if (uvs != null) {
            int[] uvBuffers = new int[1];
            GLES30.glGenBuffers(1, uvBuffers, 0);
            uvBuffer = uvBuffers[0];
            FloatBuffer ub = ByteBuffer.allocateDirect(uvs.length * 4)
                    .order(ByteOrder.nativeOrder())
                    .asFloatBuffer();
            ub.put(uvs).position(0);
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, uvBuffer);
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, uvs.length * 4, ub, GLES30.GL_STATIC_DRAW);
        }

        // VAO 把"顶点缓冲区 + 属性布局"打包成一个对象，绘制时一次绑定即可
        int[] vaos = new int[1];
        GLES30.glGenVertexArrays(1, vaos, 0);
        GLES30.glBindVertexArray(vaos[0]);
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffers[0]);
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibos[0]);

        int stride = FLOATS_PER_VERTEX * 4;
        // location = 0 -> 位置
        GLES30.glEnableVertexAttribArray(0);
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0);
        // location = 1 -> 法线
        GLES30.glEnableVertexAttribArray(1);
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, stride, 3 * 4);
        if (uvBuffer != 0) {
            // location = 2 -> UV：独立缓冲、紧密排布（每顶点 2 float）。先绑 UV 缓冲再设指针，
            // 指针会把"当时绑定的 ARRAY_BUFFER"记进 VAO；之后恢复原绑定，不影响旧属性
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, uvBuffer);
            GLES30.glEnableVertexAttribArray(2);
            GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, 2 * 4, 0);
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffers[0]);
        }

        GLES30.glBindVertexArray(0);
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0);
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0);

        return new Mesh(vaos[0], buffers[0], ibos[0], uvBuffer, indices.length, vertices, indices);
    }

    /**
     * 从"每三角形 3 个独立顶点"的交错数组创建网格（索引自动生成为 0,1,2,...，无 UV）。
     * 编辑器里被挤出/拖点过的网格都用这个：平面着色，每个面自己的法线，棱角清楚。
     */
    public static Mesh createSequential(float[] interleaved) {
        return createSequential(interleaved, null);
    }

    /**
     * 同 createSequential，但可选带每角 UV（uvs 长度 = 顶点数 * 2，即 EditMesh 的 MeshData.uv）。
     * uvs 为 null 或长度不合法按无 UV 处理。
     */
    public static Mesh createSequential(float[] interleaved, float[] uvs) {
        int verts = interleaved.length / FLOATS_PER_VERTEX;
        if (verts <= 0) throw new IllegalArgumentException("空网格");
        if (verts > 65535) throw new IllegalArgumentException("网格顶点太多: " + verts);
        short[] idx = new short[verts];
        for (int i = 0; i < verts; i++) idx[i] = (short) i;
        return create(interleaved, idx, uvs);
    }

    /**
     * 原地更新交错顶点（v0.16 动态 VBO 蒙皮用）：只替换位置/法线 VBO，不重建 VAO/VBO/EBO，索引与 UV 缓冲不动。
     *
     * vertices 每顶点 6 float（位置 + 法线），长度必须与创建时完全一致（= 现有顶点数 × 6）；
     * 长度不一致（含 null）直接返回 false，VBO 与 cpuVertices 都不动。
     * 成功时用 glBufferSubData 更新 GPU 顶点缓冲，并把新数据拷进 cpuVertices（建模侧读到的也是最新值），返回 true。
     * 必须在 GL 线程调用；只用 glBufferSubData，不改变 create / createSequential / cube / plane 的行为。
     */
    public boolean updateInterleaved(float[] vertices) {
        if (vertices == null || cpuVertices == null || vertices.length != cpuVertices.length) return false;
        // 复用 direct buffer（首次更新时才分配；大小只与顶点数有关，长度已校验一致）
        FloatBuffer fb = staging;
        if (fb == null || fb.capacity() < vertices.length) {
            fb = ByteBuffer.allocateDirect(vertices.length * 4)
                    .order(ByteOrder.nativeOrder())
                    .asFloatBuffer();
            staging = fb;
        }
        fb.clear();
        fb.put(vertices);
        fb.position(0);
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vertexBuffer);
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, vertices.length * 4, fb);
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0);
        // GPU 更新成功后再同步 CPU 副本：中途抛异常时两边仍保持一致（旧数据）
        System.arraycopy(vertices, 0, cpuVertices, 0, vertices.length);
        return true;
    }

    public void draw() {
        GLES30.glBindVertexArray(vertexArray);
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, indexCount, GLES30.GL_UNSIGNED_SHORT, 0);
        GLES30.glBindVertexArray(0);
    }

    /** 释放 GPU 资源（Activity 销毁时调用，防止泄漏） */
    public void dispose() {
        GLES30.glDeleteVertexArrays(1, new int[]{vertexArray}, 0);
        GLES30.glDeleteBuffers(1, new int[]{vertexBuffer}, 0);
        GLES30.glDeleteBuffers(1, new int[]{indexBuffer}, 0);
        if (uvBuffer != 0) GLES30.glDeleteBuffers(1, new int[]{uvBuffer}, 0);
        staging = null; // 动态更新的直接缓冲也一起放掉
    }

    /* ---------------------------------------------------------------- 内置几何体 */

    /**
     * 立方体。用 24 个顶点而不是 8 个，是因为每个面需要自己的法线；
     * 如果共用 8 个顶点，法线会被平均，看起来就像个圆球，棱角全糊掉。
     */
    public static Mesh cube(float size) {
        float h = size * 0.5f;
        // 六个面，每面 4 个顶点：位置 + 法线
        float[] v = {
            // +X 面（右）
             h, -h,  h,  1, 0, 0,
             h, -h, -h,  1, 0, 0,
             h,  h, -h,  1, 0, 0,
             h,  h,  h,  1, 0, 0,
            // -X 面（左）
            -h, -h, -h, -1, 0, 0,
            -h, -h,  h, -1, 0, 0,
            -h,  h,  h, -1, 0, 0,
            -h,  h, -h, -1, 0, 0,
            // +Y 面（上）
            -h,  h,  h,  0, 1, 0,
             h,  h,  h,  0, 1, 0,
             h,  h, -h,  0, 1, 0,
            -h,  h, -h,  0, 1, 0,
            // -Y 面（下）
            -h, -h, -h,  0, -1, 0,
             h, -h, -h,  0, -1, 0,
             h, -h,  h,  0, -1, 0,
            -h, -h,  h,  0, -1, 0,
            // +Z 面（前）
            -h, -h,  h,  0, 0, 1,
             h, -h,  h,  0, 0, 1,
             h,  h,  h,  0, 0, 1,
            -h,  h,  h,  0, 0, 1,
            // -Z 面（后）
             h, -h, -h,  0, 0, -1,
            -h, -h, -h,  0, 0, -1,
            -h,  h, -h,  0, 0, -1,
             h,  h, -h,  0, 0, -1,
        };
        short[] idx = new short[36];
        for (int face = 0; face < 6; face++) {
            int b = face * 4;
            int o = face * 6;
            idx[o] = (short) (b);
            idx[o + 1] = (short) (b + 1);
            idx[o + 2] = (short) (b + 2);
            idx[o + 3] = (short) (b);
            idx[o + 4] = (short) (b + 2);
            idx[o + 5] = (short) (b + 3);
        }
        return create(v, idx);
    }

    /** 水平地面（朝上的大平面），用来给 3D 空间一个参照，否则物体像浮在空中 */
    public static Mesh plane(float size) {
        float h = size * 0.5f;
        float[] v = {
            -h, 0f,  h,  0, 1, 0,
             h, 0f,  h,  0, 1, 0,
             h, 0f, -h,  0, 1, 0,
            -h, 0f, -h,  0, 1, 0,
        };
        short[] idx = { 0, 1, 2, 0, 2, 3 };
        return create(v, idx);
    }
}
