package cn.cyps.xyz3d.editor;

import android.opengl.GLES30;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import cn.cyps.xyz3d.engine.Shader;

/**
 * 全屏后处理：场景先渲染进带深度的离屏 FBO，再跑两个全屏 pass ——
 *   1) 深度描边：和上下左右邻像素比深度，深度不连续处压暗 25%（宽度 1px）
 *   2) 暗角：屏幕四角最多压暗 18%，中心不变，平滑过渡
 *
 * 风格约定：只做"压暗"，不加发光、不加新色相，保留近黑 / 米白 / 荧光绿的底子。
 *
 * 失败策略：初始化 / FBO 不完整 / 显存分配失败一律返回 false（不抛），
 * 调用方（EditorRenderer）看到 false 就退回"直接画屏幕"，绝不白屏。
 * 场景 FBO 是单采样：后处理本身要读颜色纹理，用不上窗口的 MSAA 表面。
 */
public final class PostFx {

    /** 场景离屏颜色纹理 + 深度纹理的 FBO */
    private int sceneFbo = 0;
    private int sceneColorTex = 0;
    private int sceneDepthTex = 0;
    /** 描边结果写到这张纹理，再交给暗角 pass 画到屏幕 */
    private int fxFbo = 0;
    private int fxColorTex = 0;

    private int quadVao = 0;
    private int quadVbo = 0;

    private Shader edgeShader;
    private Shader vignetteShader;

    private int width = 0;
    private int height = 0;
    private boolean ready = false;

    /* ---------------------------------------------------------------- 着色器 */

    /** 全屏三角形对的顶点：直接给 NDC 坐标，着色器里再换算成 uv */
    private static final String QUAD_VS =
            "#version 300 es\n" +
            "layout(location = 0) in vec2 aPos;\n" +
            "out vec2 vUv;\n" +
            "void main() {\n" +
            "  vUv = aPos * 0.5 + 0.5;\n" +
            "  gl_Position = vec4(aPos, 0.0, 1.0);\n" +
            "}\n";

    /**
     * 描边 pass（高精度版）。为什么必须 highp：这个场景的相机 near=0.1 / far=200，
     * 正常观察距离 10 左右的内容在深度缓冲里已经压到 0.99 附近，两个物体之间的
     * 深度差只有千分之几；mediump 只有 10 位尾数，量化噪声会把轮廓淹掉。
     * 如果设备片元着色器不支持 highp（ES 3.0 基本都支持），用下面的 PLAIN 版本兜底。
     */
    private static final String EDGE_FS_HIGHP =
            "#version 300 es\n" +
            "precision highp float;\n" +
            "in vec2 vUv;\n" +
            "uniform sampler2D uColor;\n" +
            "uniform sampler2D uDepth;\n" +
            "uniform vec3 uInvSize;\n" +
            "out vec4 fragColor;\n" +
            "void main() {\n" +
            "  vec2 t = uInvSize.xy;\n" +
            "  vec3 c = texture(uColor, vUv).rgb;\n" +
            "  float d0 = texture(uDepth, vUv).r;\n" +
            "  float dl = texture(uDepth, vUv - vec2(t.x, 0.0)).r;\n" +
            "  float dr = texture(uDepth, vUv + vec2(t.x, 0.0)).r;\n" +
            "  float du = texture(uDepth, vUv + vec2(0.0, t.y)).r;\n" +
            "  float dd = texture(uDepth, vUv - vec2(0.0, t.y)).r;\n" +
            "  float diff = max(max(abs(d0 - dl), abs(d0 - dr)), max(abs(d0 - du), abs(d0 - dd)));\n" +
            // 阈值按编辑器默认相机（距离 10 上下）实测的量级定：物体轮廓的深度差在千分之几，
            // 地面斜坡每像素的渐变远小于它；太小的阈值会把整个地面勾出噪点。
            "  float edge = step(0.0012, diff);\n" +
            "  fragColor = vec4(c * (1.0 - 0.25 * edge), 1.0);\n" +
            "}\n";

    /** 描边 pass 的降级版：设备不支持 highp 片元时只做直通，暗角照常工作 */
    private static final String EDGE_FS_PLAIN =
            "#version 300 es\n" +
            "precision mediump float;\n" +
            "in vec2 vUv;\n" +
            "uniform sampler2D uColor;\n" +
            "out vec4 fragColor;\n" +
            "void main() { fragColor = vec4(texture(uColor, vUv).rgb, 1.0); }\n";

    /** 暗角 pass：四角 r=1，压暗最多 18%；中心 0.55 以内不动，中间平滑过渡 */
    private static final String VIGNETTE_FS =
            "#version 300 es\n" +
            "precision mediump float;\n" +
            "in vec2 vUv;\n" +
            "uniform sampler2D uColor;\n" +
            "out vec4 fragColor;\n" +
            "void main() {\n" +
            "  vec2 p = vUv * 2.0 - 1.0;\n" +
            "  float r = length(p) * 0.70710678;\n" + // 归一化到四角 = 1
            "  float v = smoothstep(0.55, 1.0, r);\n" +
            "  vec3 c = texture(uColor, vUv).rgb;\n" +
            "  fragColor = vec4(c * (1.0 - 0.18 * v), 1.0);\n" +
            "}\n";

    /* ---------------------------------------------------------------- 生命周期 */

    /**
     * GL 线程里建 FBO / 纹理 / 着色器。任何一步失败返回 false（不抛），
     * 调用方据此退回直接渲染。window 尺寸变化用 resize()。
     */
    public boolean init(int width, int height) {
        try {
            dispose();
        } catch (Throwable ignored) {
            // 旧资源删不掉不影响重建
        }
        ready = false;
        if (width <= 0 || height <= 0) return false;
        try {
            edgeShader = createEdgeShader();
            vignetteShader = new Shader("postfx-vignette", QUAD_VS, VIGNETTE_FS);
            buildQuad();
            if (!createTargets(width, height)) {
                dispose();
                return false;
            }
            this.width = width;
            this.height = height;
            ready = true;
            return true;
        } catch (Throwable t) {
            // 例如设备不支持深度纹理 / 着色器编译失败：安静降级，不让 App 崩
            dispose();
            return false;
        }
    }

    /** 优先用 highp 描边；编译失败就退到"只直通、保留暗角"的版本 */
    private static Shader createEdgeShader() {
        try {
            return new Shader("postfx-edge", QUAD_VS, EDGE_FS_HIGHP);
        } catch (Throwable highpUnsupported) {
            return new Shader("postfx-edge-plain", QUAD_VS, EDGE_FS_PLAIN);
        }
    }

    private static void checkFloat(float v) {
        if (Float.isNaN(v) || Float.isInfinite(v)) {
            throw new IllegalArgumentException("非法尺寸");
        }
    }

    /**
     * 绑场景 FBO 并清屏。返回 true 表示后面所有场景绘制都会进离屏纹理；
     * 返回 false 表示后处理不可用，调用方应直接画到默认 framebuffer。
     */
    public boolean beginScene() {
        if (!ready || sceneFbo == 0) return false;
        try {
            checkFloat(width);
            checkFloat(height);
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sceneFbo);
            GLES30.glViewport(0, 0, width, height);
            GLES30.glEnable(GLES30.GL_DEPTH_TEST);
            GLES30.glDepthMask(true);
            GLES30.glDisable(GLES30.GL_BLEND);
            // 清屏颜色沿用调用方（EditorRenderer）用 glClearColor 设好的值
            GLES30.glClearDepthf(1f);
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT | GLES30.GL_DEPTH_BUFFER_BIT);
            return true;
        } catch (Throwable t) {
            ready = false;
            bindDefault(width, height);
            return false;
        }
    }

    /**
     * 场景画完调用：解析离屏内容 → 描边 → 暗角 → 屏幕（默认 framebuffer）。
     * 等价于 endSceneAndDrawTo(viewW, viewH, 0)；viewW/viewH 是当前窗口尺寸。
     */
    public void endSceneAndDraw(int viewW, int viewH) {
        endSceneAndDrawTo(viewW, viewH, 0);
    }

    /**
     * 场景画完调用：解析离屏内容 → 描边 → 暗角 → targetFbo。
     * viewW/viewH 是目标尺寸（可能和离屏场景尺寸不同，最终 pass 按目标画）。
     * targetFbo = 0 即屏幕；离屏导出（EditorRenderer.renderOffscreen withPostFx）传临时导出 FBO。
     *
     * 失败策略与旧行为一致：不抛异常，置 ready=false 并把绑定退回默认目标；
     * 调用方（离屏导出）看到 isReady()==false 就退回非后处理路径重画，仍能出图。
     */
    public void endSceneAndDrawTo(int viewW, int viewH, int targetFbo) {
        if (!ready || fxFbo == 0) {
            bindDefault(viewW, viewH);
            return;
        }
        try {
            // pass 1：深度描边 → fx 纹理（与目标无关，始终整张写满）
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fxFbo);
            GLES30.glViewport(0, 0, width, height);
            GLES30.glDisable(GLES30.GL_DEPTH_TEST);
            GLES30.glDepthMask(false);
            GLES30.glDisable(GLES30.GL_BLEND);
            edgeShader.use();
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sceneColorTex);
            edgeShader.setInt("uColor", 0);
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sceneDepthTex);
            edgeShader.setInt("uDepth", 1);
            edgeShader.setVec3("uInvSize", 1f / width, 1f / height, 0f);
            drawQuad();

            // pass 2：暗角 → targetFbo（0 = 屏幕；离屏导出 = 临时导出 FBO）
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo);
            GLES30.glViewport(0, 0, Math.max(1, viewW), Math.max(1, viewH));
            vignetteShader.use();
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fxColorTex);
            vignetteShader.setInt("uColor", 0);
            drawQuad();

            // 复位状态：下一帧可能走"直接画屏幕"的降级路径
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0);
            GLES30.glBindVertexArray(0);
            GLES30.glDepthMask(true);
            GLES30.glEnable(GLES30.GL_DEPTH_TEST);
        } catch (Throwable t) {
            ready = false;
            bindDefault(viewW, viewH);
        }
    }

    /** 窗口尺寸变了：重建离屏纹理。失败就整体降级（ready=false） */
    public void resize(int width, int height) {
        if (!ready) return;
        if (width <= 0 || height <= 0) return;
        if (width == this.width && height == this.height) return;
        try {
            if (!createTargets(width, height)) {
                ready = false;
                return;
            }
            this.width = width;
            this.height = height;
        } catch (Throwable t) {
            ready = false;
        }
    }

    public boolean isReady() {
        return ready && sceneFbo != 0 && fxFbo != 0;
    }

    /** 放掉全部 GL 资源；本方法保证不抛（上下文销毁时删旧句柄可能失败） */
    public void dispose() {
        ready = false;
        try {
            if (sceneFbo != 0) GLES30.glDeleteFramebuffers(1, new int[] { sceneFbo }, 0);
            if (fxFbo != 0) GLES30.glDeleteFramebuffers(1, new int[] { fxFbo }, 0);
            if (sceneColorTex != 0) GLES30.glDeleteTextures(1, new int[] { sceneColorTex }, 0);
            if (sceneDepthTex != 0) GLES30.glDeleteTextures(1, new int[] { sceneDepthTex }, 0);
            if (fxColorTex != 0) GLES30.glDeleteTextures(1, new int[] { fxColorTex }, 0);
            if (quadVbo != 0) GLES30.glDeleteBuffers(1, new int[] { quadVbo }, 0);
            if (quadVao != 0) GLES30.glDeleteVertexArrays(1, new int[] { quadVao }, 0);
        } catch (Throwable ignored) {
            // 见上
        }
        sceneFbo = 0;
        fxFbo = 0;
        sceneColorTex = 0;
        sceneDepthTex = 0;
        fxColorTex = 0;
        quadVbo = 0;
        quadVao = 0;
        edgeShader = null;
        vignetteShader = null;
        width = 0;
        height = 0;
    }

    /* ---------------------------------------------------------------- 内部 */

    /** 建两张颜色纹理 + 一张深度纹理和两个 FBO，并检查完整性。失败清干净返回 false */
    private boolean createTargets(int w, int h) {
        checkFloat(w);
        checkFloat(h);
        disposeTargets();
        sceneColorTex = createTexture(w, h, GLES30.GL_RGBA8, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, true);
        sceneDepthTex = createTexture(w, h, GLES30.GL_DEPTH_COMPONENT24,
                GLES30.GL_DEPTH_COMPONENT, GLES30.GL_UNSIGNED_INT, false);
        fxColorTex = createTexture(w, h, GLES30.GL_RGBA8, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, true);
        if (sceneColorTex == 0 || sceneDepthTex == 0 || fxColorTex == 0) {
            disposeTargets(); // 建到一半失败也要清干净，别漏纹理
            return false;
        }
        sceneFbo = createFbo(sceneColorTex, sceneDepthTex);
        fxFbo = createFbo(fxColorTex, 0);
        if (sceneFbo == 0 || fxFbo == 0) {
            disposeTargets();
            return false;
        }
        return true;
    }

    private void disposeTargets() {
        try {
            if (sceneFbo != 0) GLES30.glDeleteFramebuffers(1, new int[] { sceneFbo }, 0);
            if (fxFbo != 0) GLES30.glDeleteFramebuffers(1, new int[] { fxFbo }, 0);
            if (sceneColorTex != 0) GLES30.glDeleteTextures(1, new int[] { sceneColorTex }, 0);
            if (sceneDepthTex != 0) GLES30.glDeleteTextures(1, new int[] { sceneDepthTex }, 0);
            if (fxColorTex != 0) GLES30.glDeleteTextures(1, new int[] { fxColorTex }, 0);
        } catch (Throwable ignored) {
            // 上下文已销毁时忽略
        }
        sceneFbo = 0;
        fxFbo = 0;
        sceneColorTex = 0;
        sceneDepthTex = 0;
        fxColorTex = 0;
    }

    /** 建一张 2D 纹理；颜色用 LINEAR，深度必须 NEAREST（深度比较不能被硬件过滤） */
    private static int createTexture(int w, int h, int internalFormat, int format, int type, boolean linear) {
        int[] t = new int[1];
        GLES30.glGenTextures(1, t, 0);
        if (t[0] == 0) return 0;
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0]);
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, internalFormat, w, h, 0, format, type, null);
        int filter = linear ? GLES30.GL_LINEAR : GLES30.GL_NEAREST;
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, filter);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, filter);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0);
        return t[0];
    }

    /** 建 FBO：colorTex 可空（只挂深度时用不到，本类两个 FBO 都有颜色附件）；失败返回 0 */
    private static int createFbo(int colorTex, int depthTex) {
        int[] f = new int[1];
        GLES30.glGenFramebuffers(1, f, 0);
        if (f[0] == 0) return 0;
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, f[0]);
        if (colorTex != 0) {
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                    GLES30.GL_TEXTURE_2D, colorTex, 0);
            GLES30.glDrawBuffers(1, new int[] { GLES30.GL_COLOR_ATTACHMENT0 }, 0);
        }
        if (depthTex != 0) {
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT,
                    GLES30.GL_TEXTURE_2D, depthTex, 0);
        }
        int status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER);
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0);
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            GLES30.glDeleteFramebuffers(1, f, 0);
            return 0;
        }
        return f[0];
    }

    private void buildQuad() {
        // 两个三角形拼满 NDC 的 [-1,1] 正方形（用 6 个顶点而不是 STRIP，省得管图元状态）
        float[] pts = new float[] {
                -1f, -1f, 1f, -1f, -1f, 1f,
                -1f, 1f, 1f, -1f, 1f, 1f,
        };
        FloatBuffer buf = ByteBuffer.allocateDirect(pts.length * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        buf.put(pts).position(0);

        int[] vao = new int[1];
        GLES30.glGenVertexArrays(1, vao, 0);
        quadVao = vao[0];
        GLES30.glBindVertexArray(quadVao);
        int[] vbo = new int[1];
        GLES30.glGenBuffers(1, vbo, 0);
        quadVbo = vbo[0];
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo);
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, pts.length * 4, buf, GLES30.GL_STATIC_DRAW);
        GLES30.glEnableVertexAttribArray(0);
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0);
        GLES30.glBindVertexArray(0);
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0);
    }

    private void drawQuad() {
        if (quadVao == 0) return;
        GLES30.glBindVertexArray(quadVao);
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6);
        GLES30.glBindVertexArray(0);
    }

    private static void bindDefault(int w, int h) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0);
        GLES30.glViewport(0, 0, Math.max(1, w), Math.max(1, h));
    }
}
