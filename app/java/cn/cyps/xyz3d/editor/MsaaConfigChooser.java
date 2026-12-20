package cn.cyps.xyz3d.editor;

import android.opengl.GLSurfaceView;

import javax.microedition.khronos.egl.EGL10;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.egl.EGLDisplay;

/**
 * EGL 配置选择：优先要 4x MSAA 的抗锯齿表面，拿不到就退回不带 MSAA 的配置。
 *
 * 为什么自己写：GLSurfaceView 自带的 setEGLConfigChooser(r,g,b,a,depth,stencil) 没有采样参数，
 * 想要 MSAA 只能实现 EGLConfigChooser。低配机（堆内存 < 128MB）直接不申请 MSAA，省带宽省电。
 *
 * 关键点：任何一步失败都要能退回"能用的配置"，否则 GLSurfaceView 起不来就是黑屏 ——
 * 这里最多退到最朴素的 RGBA8888 + 深度 24。
 */
public final class MsaaConfigChooser implements GLSurfaceView.EGLConfigChooser {

    private final boolean wantMsaa;

    public MsaaConfigChooser(boolean wantMsaa) {
        this.wantMsaa = wantMsaa;
    }

    @Override
    public EGLConfig chooseConfig(EGL10 egl, EGLDisplay display) {
        if (wantMsaa) {
            EGLConfig c = pick(egl, display, true);
            if (c != null) return c;
        }
        EGLConfig c = pick(egl, display, false);
        if (c != null) return c;
        // 最后一档：只要颜色和深度，别的都不要
        int[] bare = {
                EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8,
                EGL10.EGL_DEPTH_SIZE, 16, EGL10.EGL_SURFACE_TYPE, EGL10.EGL_WINDOW_BIT,
                EGL10.EGL_RENDERABLE_TYPE, 4 /* EGL_OPENGL_ES2_BIT */,
                EGL10.EGL_NONE,
        };
        EGLConfig[] out = new EGLConfig[1];
        int[] num = new int[1];
        if (egl.eglChooseConfig(display, bare, out, 1, num) && num[0] > 0 && out[0] != null) {
            return out[0];
        }
        // 到这一步说明这台设备连最基本的 RGBA 配置都没有，交给上层报错
        throw new IllegalStateException("找不到可用的 EGL 配置（设备 OpenGL 支持异常）");
    }

    private static EGLConfig pick(EGL10 egl, EGLDisplay display, boolean msaa) {
        int[] attrib = {
                EGL10.EGL_RED_SIZE, 8,
                EGL10.EGL_GREEN_SIZE, 8,
                EGL10.EGL_BLUE_SIZE, 8,
                EGL10.EGL_ALPHA_SIZE, 8,
                EGL10.EGL_DEPTH_SIZE, 24,
                EGL10.EGL_STENCIL_SIZE, 0,
                EGL10.EGL_SAMPLE_BUFFERS, msaa ? 1 : 0,
                EGL10.EGL_SAMPLES, msaa ? 4 : 0,
                EGL10.EGL_SURFACE_TYPE, EGL10.EGL_WINDOW_BIT,
                EGL10.EGL_RENDERABLE_TYPE, 4 /* EGL_OPENGL_ES2_BIT */,
                EGL10.EGL_NONE,
        };
        EGLConfig[] configs = new EGLConfig[32];
        int[] num = new int[1];
        if (!egl.eglChooseConfig(display, attrib, configs, configs.length, num)) return null;
        if (num[0] <= 0) return null;
        for (int i = 0; i < num[0]; i++) {
            if (configs[i] != null) return configs[i];
        }
        return null;
    }
}
