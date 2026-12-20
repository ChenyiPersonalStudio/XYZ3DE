package cn.cyps.xyz3d.engine;

import android.opengl.GLES30;

/**
 * 阴影贴图：1024×1024 的深度纹理 + 只挂深度附件的 FBO，外加光照相机的纯数学。
 *
 * 为什么在 engine 包里也 import android.opengl：FBO 和纹理只能在 GL 线程创建与使用，
 * 它和 Mesh / Shader 一样属于渲染基础设施。不过 computeLightViewProj 是纯数学，
 * 不碰任何 GL 调用，所以 tools/ShadowMathTest 能在桌面 JVM 上直接跑。
 *
 * 光矩阵：光相机位置 = center + lightDir * radius * 2.5，看向 center；正交盒 [-radius, radius]²。
 * 视图矩阵把 center 放在 (0, 0, 2.5r)、+Z 朝前，配合 Mat4.ortho 的"z = near 映射到 -1"约定
 * （见 Mat4.ortho 注释）。深度 pass 和主 pass 用的是同一个矩阵，约定一致就不会错位。
 */
public final class ShadowMap {
    public static final int SIZE = 1024;

    /** 光相机退到包围球外的距离（半径倍数）：2.5 倍保证整个球都在相机前方（最近点 1.5r > near） */
    private static final float CAMERA_DISTANCE = 2.5f;
    private static final float NEAR_PLANE = 0.1f;
    private static final float FAR_FACTOR = 5f;
    /** 半径下限：场景里只有一个点时半径会是 0，退化成一个可用的最小视锥 */
    private static final float MIN_RADIUS = 0.5f;

    private int framebuffer = 0;
    private int depthTexture = 0;
    private Mat4 lightViewProj = new Mat4();

    /**
     * GL 线程里建 FBO + 深度纹理。失败返回 false，不抛异常 —— 阴影是附加效果，
     * 设备不支持深度纹理时主渲染要能继续。
     */
    public boolean init() {
        try {
            dispose();
            int[] tex = new int[1];
            GLES30.glGenTextures(1, tex, 0);
            if (tex[0] == 0) return false;
            depthTexture = tex[0];
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthTexture);
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH_COMPONENT24,
                    SIZE, SIZE, 0, GLES30.GL_DEPTH_COMPONENT, GLES30.GL_UNSIGNED_INT, null);
            // NEAREST：PCF 自己按 texel 偏移采 9 次，硬件过滤反而会让深度比较失去意义
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0);

            int[] fbo = new int[1];
            GLES30.glGenFramebuffers(1, fbo, 0);
            if (fbo[0] == 0) {
                dispose();
                return false;
            }
            framebuffer = fbo[0];
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer);
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT,
                    GLES30.GL_TEXTURE_2D, depthTexture, 0);
            // 深度专用 FBO 必须显式关掉颜色读写：部分驱动的默认 draw buffer 是
            // COLOR_ATTACHMENT0，没有颜色附件时会被判成 FRAMEBUFFER_INCOMPLETE_DRAW_BUFFER。
            // 这两句不改附件，只改 buffer 状态，仍然符合"只挂深度附件"。
            GLES30.glDrawBuffers(1, new int[] { GLES30.GL_NONE }, 0);
            GLES30.glReadBuffer(GLES30.GL_NONE);
            int status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER);
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0);
            if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                dispose();
                return false;
            }
            lightViewProj = new Mat4();
            return true;
        } catch (Throwable t) {
            // 驱动/上下文异常也不往上抛：调用方只看返回值
            dispose();
            return false;
        }
    }

    /** 绑定阴影 FBO、设成 SIZE×SIZE 视口并清深度；调用前应保证 init() 成功过 */
    public void begin(Vec3 lightDir, Vec3 center, float radius) {
        lightViewProj = computeLightViewProj(lightDir, center, radius);
        if (framebuffer == 0) return;
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer);
        GLES30.glViewport(0, 0, SIZE, SIZE);
        // 深度 pass 只写深度：叠层可能留下 blend / depthMask 状态，这里统一复位
        GLES30.glEnable(GLES30.GL_DEPTH_TEST);
        GLES30.glDepthMask(true);
        GLES30.glDisable(GLES30.GL_BLEND);
        GLES30.glClearDepthf(1f);
        GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT);
    }

    /** 解绑 FBO；视口由调用方按自己窗口尺寸设回去 */
    public void end() {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0);
    }

    /** 最近一次 begin() 算出的 投影×视图 矩阵（深度 pass 与主 pass 必须用同一份） */
    public Mat4 lightViewProj() {
        return lightViewProj;
    }

    /** GL_DEPTH_COMPONENT24 纹理句柄；未初始化时是 0 */
    public int texture() {
        return depthTexture;
    }

    public void dispose() {
        // 本方法保证不抛：GL 上下文销毁后删旧句柄可能失败，但句柄已经无效，兜住就行
        try {
            if (framebuffer != 0) {
                GLES30.glDeleteFramebuffers(1, new int[] { framebuffer }, 0);
            }
            if (depthTexture != 0) {
                GLES30.glDeleteTextures(1, new int[] { depthTexture }, 0);
            }
        } catch (Throwable ignored) {
            // 见上：删不掉也不影响后面重建
        }
        framebuffer = 0;
        depthTexture = 0;
        lightViewProj = new Mat4();
    }

    /* ---------------------------------------------------------------- 纯数学 */

    /**
     * 光照相机矩阵（纯数学，不碰 GL，桌面 JVM 可测）。
     *
     * @param lightDir 指向光源的方向；内部会归一化，零向量/null 兜底成"正上方"
     * @param center   阴影覆盖球的球心（世界坐标）
     * @param radius   覆盖球半径；小于 0.5 一律夹到 0.5，避免退化视锥
     */
    public static Mat4 computeLightViewProj(Vec3 lightDir, Vec3 center, float radius) {
        float r = radius;
        if (!(r >= MIN_RADIUS)) r = MIN_RADIUS; // NaN 也会走到这里，不能让矩阵变 NaN
        Vec3 dir = lightDir == null ? new Vec3(0f, 1f, 0f) : lightDir.normalize();
        if (dir.length() < 1e-4f) dir = new Vec3(0f, 1f, 0f);
        Vec3 c = center == null ? Vec3.zero() : center;
        Vec3 eye = c.add(dir.mul(r * CAMERA_DISTANCE));

        Vec3 up = new Vec3(0f, 1f, 0f);
        if (Math.abs(dir.dot(up)) > 0.999f) up = new Vec3(0f, 0f, 1f); // 视线和 up 平行时换参考轴
        Mat4 view = lightView(eye, c, up);
        Mat4 proj = Mat4.ortho(-r, r, -r, r, NEAR_PLANE, r * FAR_FACTOR);
        return proj.mul(view);
    }

    /**
     * 光相机视图：把 center 搬到 (0, 0, 2.5r)，并让 +Z 指着 center（距离取正值）。
     * 手写而不直接用 Mat4.lookAt，是因为 lookAt 约定"朝 -Z 看"，和 Mat4.ortho 的正 z 约定配套不上。
     */
    private static Mat4 lightView(Vec3 eye, Vec3 center, Vec3 up) {
        Vec3 f = center.sub(eye).normalize();   // 前方向：光看向场景
        Vec3 s = f.cross(up).normalize();       // 右方向
        if (s.length() < 1e-4f) s = new Vec3(1f, 0f, 0f);
        Vec3 u = f.cross(s).normalize();        // 修正后的上方向，保证 s/u/f 是右手系
        Mat4 m = new Mat4();
        m.m[0] = s.x; m.m[4] = s.y; m.m[8] = s.z;  m.m[12] = -s.dot(eye);
        m.m[1] = u.x; m.m[5] = u.y; m.m[9] = u.z;  m.m[13] = -u.dot(eye);
        m.m[2] = f.x; m.m[6] = f.y; m.m[10] = f.z; m.m[14] = -f.dot(eye);
        return m;
    }
}
