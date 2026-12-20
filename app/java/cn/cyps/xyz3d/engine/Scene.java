package cn.cyps.xyz3d.engine;

import android.opengl.GLES30;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * 场景：一棵节点树 + 一个相机 + 一个方向光 + 一片参考网格。
 * render() 负责把整棵树画出来。
 */
public final class Scene {
    public final Node root = new Node("root");
    public final Camera camera = new Camera();
    /** 方向光：只关心方向，不关心位置（像太阳） */
    public Vec3 lightDirection = new Vec3(0.45f, 0.9f, 0.35f);
    public float ambient = 0.34f;
    public Vec3 background = new Vec3(0.031f, 0.031f, 0.039f);

    /** 参考网格：给用户空间感，没有网格的 3D 画面会让人怀疑"东西在哪" */
    private volatile boolean gridVisible = true;
    /** 网格高度（默认跟地面齐平，由 DemoScene 设置） */
    public volatile float gridY = -1.1f;
    /** 自动旋转速度倍率：0 = 暂停，1 = 正常 */
    public volatile float autoRotateScale = 1f;

    private Shader shader;
    private Shader lineShader;
    private int gridVertexArray;
    private int gridVertexCount;
    private double startTime = -1;

    private static final String VERTEX_SRC =
            "#version 300 es\n" +
            "layout(location = 0) in vec3 aPos;\n" +
            "layout(location = 1) in vec3 aNormal;\n" +
            "uniform mat4 uModel;\n" +
            "uniform mat4 uViewProj;\n" +
            "out vec3 vNormal;\n" +
            "out vec3 vWorldPos;\n" +
            "void main() {\n" +
            "  vec4 world = uModel * vec4(aPos, 1.0);\n" +
            "  vWorldPos = world.xyz;\n" +
            "  vNormal = mat3(uModel) * aNormal;\n" +
            "  gl_Position = uViewProj * world;\n" +
            "}\n";

    private static final String FRAGMENT_SRC =
            "#version 300 es\n" +
            "precision mediump float;\n" +
            "in vec3 vNormal;\n" +
            "in vec3 vWorldPos;\n" +
            "uniform vec3 uColor;\n" +
            "uniform vec3 uLightDir;\n" +
            "uniform vec3 uCameraPos;\n" +
            "uniform float uAmbient;\n" +
            "out vec4 fragColor;\n" +
            "void main() {\n" +
            "  vec3 N = normalize(vNormal);\n" +
            "  vec3 L = normalize(uLightDir);\n" +
            "  vec3 V = normalize(uCameraPos - vWorldPos);\n" +
            "  vec3 H = normalize(L + V);\n" +
            "  float diff = max(dot(N, L), 0.0);\n" +
            "  float spec = pow(max(dot(N, H), 0.0), 32.0) * 0.35;\n" +
            "  float rim = pow(1.0 - max(dot(N, V), 0.0), 2.0) * 0.10;\n" +
            "  vec3 color = uColor * (uAmbient + diff * 0.85) + vec3(spec) + uColor * rim;\n" +
            "  fragColor = vec4(color, 1.0);\n" +
            "}\n";

    /* 网格用的极简着色器：只要位置和纯色 */
    private static final String LINE_VS =
            "#version 300 es\n" +
            "layout(location = 0) in vec3 aPos;\n" +
            "uniform mat4 uViewProj;\n" +
            "void main() { gl_Position = uViewProj * vec4(aPos, 1.0); }\n";

    private static final String LINE_FS =
            "#version 300 es\n" +
            "precision mediump float;\n" +
            "uniform vec3 uColor;\n" +
            "out vec4 fragColor;\n" +
            "void main() { fragColor = vec4(uColor, 1.0); }\n";

    /** 必须在 GL 线程里调用（会创建着色器程序与缓冲区） */
    public void init() {
        shader = new Shader("default", VERTEX_SRC, FRAGMENT_SRC);
        lineShader = new Shader("grid", LINE_VS, LINE_FS);
        buildGrid();
        startTime = -1;
    }

    private void buildGrid() {
        final int half = 12;
        float[] pts = new float[(half * 2 + 1) * 4 * 3];
        int n = 0;
        for (int i = -half; i <= half; i++) {
            // 沿 Z 的线
            pts[n++] = i; pts[n++] = 0f; pts[n++] = -half;
            pts[n++] = i; pts[n++] = 0f; pts[n++] = half;
            // 沿 X 的线
            pts[n++] = -half; pts[n++] = 0f; pts[n++] = i;
            pts[n++] = half; pts[n++] = 0f; pts[n++] = i;
        }
        gridVertexCount = pts.length / 3;

        FloatBuffer buf = ByteBuffer.allocateDirect(pts.length * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer();
        buf.put(pts).position(0);

        int[] vao = new int[1];
        GLES30.glGenVertexArrays(1, vao, 0);
        gridVertexArray = vao[0];
        GLES30.glBindVertexArray(gridVertexArray);

        int[] vbo = new int[1];
        GLES30.glGenBuffers(1, vbo, 0);
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0]);
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, pts.length * 4, buf, GLES30.GL_STATIC_DRAW);
        GLES30.glEnableVertexAttribArray(0);
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0);

        GLES30.glBindVertexArray(0);
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0);
    }

    public void setGridVisible(boolean visible) { gridVisible = visible; }
    public boolean isGridVisible() { return gridVisible; }

    public void render(int width, int height) {
        float aspect = height == 0 ? 1f : (float) width / (float) height;

        GLES30.glClearColor(background.x, background.y, background.z, 1f);
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT | GLES30.GL_DEPTH_BUFFER_BIT);

        Mat4 viewProj = camera.projectionMatrix(aspect).mul(camera.viewMatrix(aspect));
        Vec3 camPos = camera.position(aspect);

        // 1) 参考网格（先画，物体盖在上面）
        if (gridVisible) {
            Mat4 gridModel = Mat4.translation(new Vec3(0f, gridY, 0f));
            lineShader.use();
            lineShader.setMat4("uViewProj", viewProj);
            lineShader.setMat4("uModel", gridModel);
            lineShader.setVec3("uColor", new Vec3(0.13f, 0.13f, 0.16f));
            GLES30.glBindVertexArray(gridVertexArray);
            GLES30.glDrawArrays(GLES30.GL_LINES, 0, gridVertexCount);
            GLES30.glBindVertexArray(0);
        }

        // 2) 场景树
        shader.use();
        shader.setMat4("uViewProj", viewProj);
        shader.setVec3("uLightDir", lightDirection.normalize());
        shader.setVec3("uCameraPos", camPos);
        shader.setFloat("uAmbient", ambient);

        root.traverse(null, new Node.Visitor() {
            @Override
            public void visit(Node node, Mat4 world) {
                if (node.mesh == null) return;
                shader.setMat4("uModel", world);
                shader.setVec3("uColor", node.color);
                node.mesh.draw();
            }
        });
    }

    /** 动画：把累计时间交给节点树 */
    public void update(float deltaSeconds) {
        if (startTime < 0) startTime = System.nanoTime() / 1e9;
        float scale = autoRotateScale;
        if (scale <= 0f) return;
        root.update(deltaSeconds * scale);
    }

    public float elapsedSeconds() {
        if (startTime < 0) return 0f;
        return (float) (System.nanoTime() / 1e9 - startTime);
    }
}
