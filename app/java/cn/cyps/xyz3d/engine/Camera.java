package cn.cyps.xyz3d.engine;

/**
 * 环绕式相机：围绕一个目标点转，靠"水平角/俯仰角/距离"三个参数控制。
 * 这是 3D 查看器最常用的相机模型，触摸拖拽映射起来也最自然。
 */
public final class Camera {
    public Vec3 target = Vec3.zero();
    /** 水平环绕角（弧度） */
    public float yaw = 0.7f;
    /** 俯仰角（弧度），限制在 ±(89°) 防止万向锁和翻转 */
    public float pitch = 0.5f;
    /** 到目标点的距离 */
    public float distance = 6f;
    public float fovY = 50f;
    public float near = 0.1f;
    public float far = 200f;

    /**
     * 竖屏自适应距离。
     *
     * 为什么需要：透视投影的水平视角 = 2*atan(tan(fovY/2) * aspect)。
     * 手机竖屏 aspect ≈ 0.46，水平视角只有 24°，同一个物体在竖屏里会显得比横屏大得多，
     * 直接把构图撑爆。这里按 1/sqrt(aspect) 把相机往后拉，让横竖屏的取景大致一致。
     */
    public float distanceForAspect(float aspect) {
        if (aspect <= 0f || aspect >= 1f) return distance;
        float factor = 1.0f / aspect;
        if (factor > 1.7f) factor = 1.7f;
        return distance * factor;
    }

    public Vec3 position(float aspect) {
        float d = distanceForAspect(aspect);
        float cp = (float) Math.cos(pitch);
        float sp = (float) Math.sin(pitch);
        float cy = (float) Math.cos(yaw);
        float sy = (float) Math.sin(yaw);
        return new Vec3(
                target.x + d * cp * sy,
                target.y + d * sp,
                target.z + d * cp * cy);
    }

    public Vec3 position() {
        return position(1f);
    }

    public Mat4 viewMatrix(float aspect) {
        return Mat4.lookAt(position(aspect), target, Vec3.up());
    }

    public Mat4 viewMatrix() {
        return viewMatrix(1f);
    }

    public Mat4 projectionMatrix(float aspect) {
        return Mat4.perspective(fovY, aspect <= 0f ? 1f : aspect, near, far);
    }

    /** 拖拽：像素位移换算成角度 */
    public void orbit(float dxPixels, float dyPixels) {
        yaw -= dxPixels * 0.005f;
        pitch += dyPixels * 0.005f;
        float limit = (float) Math.toRadians(89.0);
        if (pitch > limit) pitch = limit;
        if (pitch < -limit) pitch = -limit;
    }

    /** 双指捏合：按比例缩放距离 */
    public void zoom(float scaleFactor) {
        distance *= scaleFactor;
        if (distance < 1.5f) distance = 1.5f;
        if (distance > 40f) distance = 40f;
    }
}
