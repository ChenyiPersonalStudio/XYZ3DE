package cn.cyps.xyz3d;

import android.content.Context;
import android.opengl.GLES30;
import android.opengl.GLSurfaceView;
import android.view.MotionEvent;

import cn.cyps.xyz3d.demo.DemoScene;
import cn.cyps.xyz3d.engine.Camera;
import cn.cyps.xyz3d.engine.Scene;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * 渲染视图：GLSurfaceView 负责创建 GL 上下文和渲染线程，
 * 这里只处理三件事 —— EGL 配置、逐帧渲染、触摸交互。
 */
public final class EngineView extends GLSurfaceView {

    private final Scene scene = new Scene();
    private final TouchController touch = new TouchController();
    /** 渲染线程写、UI 线程读，用 volatile 保证可见性 */
    private volatile float fps = 0f;
    /** 初始化失败时的原因；为 null 表示一切正常。显示到界面上，避免闪退后无声无息 */
    private volatile String error = null;

    public String getError() {
        return error;
    }

    /** 暂停/恢复自动旋转（UI 线程调用，实际值在 GL 线程读） */
    public void setAutoRotate(boolean on) {
        scene.autoRotateScale = on ? 1f : 0f;
    }

    public boolean isAutoRotating() {
        return scene.autoRotateScale > 0f;
    }

    /** 网格开关 */
    public void setGridVisible(boolean on) {
        scene.setGridVisible(on);
    }

    public boolean isGridVisible() {
        return scene.isGridVisible();
    }

    /** 把相机恢复到初始取景 */
    public void resetCamera() {
        scene.camera.target = new cn.cyps.xyz3d.engine.Vec3(0f, -0.1f, 0f);
        scene.camera.yaw = 0.7f;
        scene.camera.pitch = 0.42f;
        scene.camera.distance = 7.5f;
    }

    public float getFps() {
        return fps;
    }

    public EngineView(Context context) {
        super(context);
        // 使用 OpenGL ES 3.0（本机支持 3.2，取 3.0 兼容性最好）
        setEGLContextClientVersion(3);
        setEGLConfigChooser(8, 8, 8, 8, 24, 0); // RGBA 8888 + 24 位深度缓冲
        setRenderer(new SceneRenderer());
        setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);
        setFocusable(true);
    }

    /** 渲染线程回调 */
    private final class SceneRenderer implements GLSurfaceView.Renderer {
        private int width = 1;
        private int height = 1;
        private long lastFrameNanos = 0;

        @Override
        public void onSurfaceCreated(GL10 unused, EGLConfig config) {
            // 深度测试：让近的物体挡住远的（3D 必需，2D 不用）
            GLES30.glEnable(GLES30.GL_DEPTH_TEST);

            // 初始化整体兜住：任何一步失败都要显示原因，而不是直接闪退
            try {
                scene.init();
                DemoScene.build(scene);
                error = null;
            } catch (Throwable t) {
                error = t.getClass().getSimpleName() + ": " + t.getMessage();
            }
            lastFrameNanos = 0;
        }

        @Override
        public void onSurfaceChanged(GL10 unused, int w, int h) {
            width = Math.max(1, w);
            height = Math.max(1, h);
            GLES30.glViewport(0, 0, width, height);
        }

        @Override
        public void onDrawFrame(GL10 unused) {
            long now = System.nanoTime();
            if (lastFrameNanos == 0) lastFrameNanos = now;
            float dt = (now - lastFrameNanos) / 1e9f;
            lastFrameNanos = now;
            // 防止切后台回来时 dt 巨大导致动画瞬移
            if (dt > 0.1f) dt = 0.1f;

            if (error != null) {
                // 初始化失败：只清屏，不渲染半成品
                GLES30.glClearColor(0.031f, 0.031f, 0.039f, 1f);
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT | GLES30.GL_DEPTH_BUFFER_BIT);
                return;
            }
            try {
                scene.update(dt);
                scene.render(width, height);
            } catch (Throwable t) {
                error = t.getClass().getSimpleName() + ": " + t.getMessage();
                return;
            }

            // FPS 平滑：单帧倒数抖得厉害，用指数滑动平均
            if (dt > 0.0001f) {
                float inst = 1f / dt;
                fps = fps <= 0f ? inst : (fps * 0.9f + inst * 0.1f);
            }
        }
    }

    /* ---------------------------------------------------------------- 触摸 */

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        Camera camera = scene.camera;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                touch.onDown(e);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (e.getPointerCount() >= 2) {
                    float factor = touch.pinchFactor(e);
                    if (factor != 1f) camera.zoom(factor);
                } else {
                    float dx = touch.deltaX(e);
                    float dy = touch.deltaY(e);
                    camera.orbit(dx, dy);
                }
                touch.onMove(e);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_CANCEL:
                touch.onUp(e);
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }

    /**
     * 触摸状态机：单指拖拽旋转，双指捏合缩放。
     * 单独拆一个类，是因为"按下一个手指再抬第二个手指"这种状态很容易写错。
     */
    private static final class TouchController {
        private float lastX, lastY;
        private float lastPinchDistance = 0f;

        void onDown(MotionEvent e) {
            lastX = e.getX(0);
            lastY = e.getY(0);
            if (e.getPointerCount() >= 2) {
                lastPinchDistance = distance(e);
            }
        }

        void onMove(MotionEvent e) {
            lastX = e.getX(0);
            lastY = e.getY(0);
            if (e.getPointerCount() >= 2) {
                lastPinchDistance = distance(e);
            }
        }

        void onUp(MotionEvent e) {
            if (e.getPointerCount() < 2) lastPinchDistance = 0f;
        }

        float deltaX(MotionEvent e) {
            return e.getX(0) - lastX;
        }

        float deltaY(MotionEvent e) {
            return e.getY(0) - lastY;
        }

        /** 返回缩放因子：>1 说明手指分开了（要拉远） */
        float pinchFactor(MotionEvent e) {
            float d = distance(e);
            if (lastPinchDistance <= 0f || d <= 0f) {
                lastPinchDistance = d;
                return 1f;
            }
            float factor = lastPinchDistance / d;
            lastPinchDistance = d;
            return factor;
        }

        private static float distance(MotionEvent e) {
            if (e.getPointerCount() < 2) return 0f;
            float dx = e.getX(0) - e.getX(1);
            float dy = e.getY(0) - e.getY(1);
            return (float) Math.sqrt(dx * dx + dy * dy);
        }
    }
}
