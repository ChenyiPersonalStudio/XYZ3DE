package cn.cyps.xyz3d.engine;

/**
 * 三维向量。引擎里所有位置、方向、法线、颜色都用它。
 *
 * 设计说明：刻意做成不可变（每个运算返回新对象），避免"改了一个物体，
 * 结果别的物体也跟着动"这类入门期最常见的 bug。
 * 性能上每帧几百次分配对手机毫无压力，等真需要时再改成可变复用。
 */
public final class Vec3 {
    public final float x, y, z;

    public Vec3(float x, float y, float z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public static Vec3 zero() { return new Vec3(0f, 0f, 0f); }
    public static Vec3 one() { return new Vec3(1f, 1f, 1f); }
    public static Vec3 up() { return new Vec3(0f, 1f, 0f); }

    public Vec3 add(Vec3 o) { return new Vec3(x + o.x, y + o.y, z + o.z); }
    public Vec3 sub(Vec3 o) { return new Vec3(x - o.x, y - o.y, z - o.z); }
    public Vec3 mul(float s) { return new Vec3(x * s, y * s, z * s); }
    public Vec3 mul(Vec3 o) { return new Vec3(x * o.x, y * o.y, z * o.z); }

    /** 点积：>0 同向，=0 垂直，<0 反向 */
    public float dot(Vec3 o) { return x * o.x + y * o.y + z * o.z; }

    /** 叉积：得到同时垂直于两者的向量（用来算法线和相机右方向） */
    public Vec3 cross(Vec3 o) {
        return new Vec3(
                y * o.z - z * o.y,
                z * o.x - x * o.z,
                x * o.y - y * o.x);
    }

    public float length() { return (float) Math.sqrt(x * x + y * y + z * z); }

    /** 单位化。零向量原样返回，防止出现 NaN 污染整条渲染链 */
    public Vec3 normalize() {
        float len = length();
        if (len < 1e-6f) return this;
        return new Vec3(x / len, y / len, z / len);
    }

    public static Vec3 lerp(Vec3 a, Vec3 b, float t) {
        return a.mul(1f - t).add(b.mul(t));
    }

    @Override
    public String toString() {
        return "(" + x + ", " + y + ", " + z + ")";
    }
}
