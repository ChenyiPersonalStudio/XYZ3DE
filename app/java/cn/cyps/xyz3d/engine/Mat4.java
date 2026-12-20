package cn.cyps.xyz3d.engine;

/**
 * 4x4 矩阵，列主序存储（和 OpenGL 的约定一致，可直接传给 glUniformMatrix4fv 且 transpose=false）。
 *
 * 内存布局（m[下标]）：
 *   m0  m4  m8   m12
 *   m1  m5  m9   m13
 *   m2  m6  m10  m14
 *   m3  m7  m11  m15
 *
 * 也就是说 m[col * 4 + row] = 第 col 列第 row 行。
 */
public final class Mat4 {
    public final float[] m = new float[16];

    public Mat4() { identity(); }

    public Mat4 identity() {
        for (int i = 0; i < 16; i++) m[i] = 0f;
        m[0] = m[5] = m[10] = m[15] = 1f;
        return this;
    }

    public Mat4 set(Mat4 o) {
        System.arraycopy(o.m, 0, m, 0, 16);
        return this;
    }

    /** 矩阵乘：返回 this * o（先应用 o，再应用 this，与 OpenGL 的列向量约定一致） */
    public Mat4 mul(Mat4 o) {
        Mat4 r = new Mat4();
        for (int col = 0; col < 4; col++) {
            for (int row = 0; row < 4; row++) {
                float sum = 0f;
                for (int k = 0; k < 4; k++) {
                    sum += m[k * 4 + row] * o.m[col * 4 + k];
                }
                r.m[col * 4 + row] = sum;
            }
        }
        return r;
    }

    public static Mat4 translation(Vec3 t) {
        Mat4 r = new Mat4();
        r.m[12] = t.x;
        r.m[13] = t.y;
        r.m[14] = t.z;
        return r;
    }

    public static Mat4 scale(Vec3 s) {
        Mat4 r = new Mat4();
        r.m[0] = s.x;
        r.m[5] = s.y;
        r.m[10] = s.z;
        return r;
    }

    public static Mat4 rotationX(float radians) {
        float c = (float) Math.cos(radians), s = (float) Math.sin(radians);
        Mat4 r = new Mat4();
        r.m[5] = c;  r.m[9] = -s;
        r.m[6] = s;  r.m[10] = c;
        return r;
    }

    public static Mat4 rotationY(float radians) {
        float c = (float) Math.cos(radians), s = (float) Math.sin(radians);
        Mat4 r = new Mat4();
        r.m[0] = c;   r.m[8] = s;
        r.m[2] = -s;  r.m[10] = c;
        return r;
    }

    public static Mat4 rotationZ(float radians) {
        float c = (float) Math.cos(radians), s = (float) Math.sin(radians);
        Mat4 r = new Mat4();
        r.m[0] = c;  r.m[4] = -s;
        r.m[1] = s;  r.m[5] = c;
        return r;
    }

    /** 欧拉角（弧度）：按 Y → X → Z 顺序组合，够用且直观 */
    public static Mat4 rotationEuler(Vec3 euler) {
        return rotationY(euler.y).mul(rotationX(euler.x)).mul(rotationZ(euler.z));
    }

    /**
     * 透视投影。fovYDegrees 用角度，aspect = 宽/高。
     * 这是"近大远小"的来源，也是 3D 看起来像 3D 的关键。
     */
    public static Mat4 perspective(float fovYDegrees, float aspect, float near, float far) {
        float fovY = (float) Math.toRadians(fovYDegrees);
        float f = 1f / (float) Math.tan(fovY / 2.0);
        Mat4 r = new Mat4();
        for (int i = 0; i < 16; i++) r.m[i] = 0f;
        r.m[0] = f / aspect;
        r.m[5] = f;
        r.m[10] = (far + near) / (near - far);
        r.m[11] = -1f;
        r.m[14] = (2f * far * near) / (near - far);
        return r;
    }

    /**
     * 正交投影（阴影贴图用：没有近大远小，深度在整个盒子里线性分布）。
     *
     * 约定：输入点 z = n 映射到 NDC z = -1，z = f 映射到 +1。
     * 也就是按"光空间朝 +Z 前进"的正交盒设计，和 Mat4.perspective 的"相机朝 -Z 看"相反；
     * ShadowMap 的光相机自己构造了 +Z 朝前的视图矩阵，两者必须配套。
     * 没用教科书里的 -2/(f-n)：契约要求正交盒的近/远平面以正数 n/f 直接参与自洽检查，
     * 而且深度 pass 与主 pass 只要用同一个矩阵，光空间朝哪边都不影响结果。
     */
    public static Mat4 ortho(float l, float r, float b, float t, float n, float f) {
        Mat4 out = new Mat4();
        out.m[0] = 2f / (r - l);
        out.m[5] = 2f / (t - b);
        out.m[10] = 2f / (f - n);
        out.m[12] = -(r + l) / (r - l);
        out.m[13] = -(t + b) / (t - b);
        out.m[14] = -(f + n) / (f - n);
        return out;
    }

    /**
     * 视图矩阵：把世界坐标变换到"相机在原点、朝 -Z 看"的坐标系。
     * 用 lookAt 构造，比手搓旋转矩阵可靠得多。
     */
    public static Mat4 lookAt(Vec3 eye, Vec3 center, Vec3 up) {
        Vec3 f = center.sub(eye).normalize();      // 前方向
        Vec3 s = f.cross(up).normalize();          // 右方向
        Vec3 u = s.cross(f);                       // 修正后的上方向

        Mat4 r = new Mat4();
        r.m[0] = s.x;   r.m[4] = s.y;   r.m[8] = s.z;    r.m[12] = -s.dot(eye);
        r.m[1] = u.x;   r.m[5] = u.y;   r.m[9] = u.z;    r.m[13] = -u.dot(eye);
        r.m[2] = -f.x;  r.m[6] = -f.y;  r.m[10] = -f.z;  r.m[14] = f.dot(eye);
        r.m[3] = 0f;    r.m[7] = 0f;    r.m[11] = 0f;    r.m[15] = 1f;
        return r;
    }

    /** 用矩阵变换一个点（w=1，会受平移影响） */
    public Vec3 transformPoint(Vec3 p) {
        float x = m[0] * p.x + m[4] * p.y + m[8] * p.z + m[12];
        float y = m[1] * p.x + m[5] * p.y + m[9] * p.z + m[13];
        float z = m[2] * p.x + m[6] * p.y + m[10] * p.z + m[14];
        float w = m[3] * p.x + m[7] * p.y + m[11] * p.z + m[15];
        if (Math.abs(w) > 1e-6f && w != 1f) return new Vec3(x / w, y / w, z / w);
        return new Vec3(x, y, z);
    }

    /**
     * 求逆矩阵。编辑器用它把屏幕坐标反投影成射线（"我点的是哪个物体"）。
     * 实现是标准的 4x4 代数余子式求逆，列主序与构造时一致。
     */
    public Mat4 invert() {
        float[] a = m;
        float a00=a[0], a01=a[1], a02=a[2], a03=a[3];
        float a10=a[4], a11=a[5], a12=a[6], a13=a[7];
        float a20=a[8], a21=a[9], a22=a[10], a23=a[11];
        float a30=a[12], a31=a[13], a32=a[14], a33=a[15];

        float b00 = a00*a11 - a01*a10, b01 = a00*a12 - a02*a10;
        float b02 = a00*a13 - a03*a10, b03 = a01*a12 - a02*a11;
        float b04 = a01*a13 - a03*a11, b05 = a02*a13 - a03*a12;
        float b06 = a20*a31 - a21*a30, b07 = a20*a32 - a22*a30;
        float b08 = a20*a33 - a23*a30, b09 = a21*a32 - a22*a31;
        float b10 = a21*a33 - a23*a31, b11 = a22*a33 - a23*a32;

        float det = b00*b11 - b01*b10 + b02*b09 + b03*b08 - b04*b07 + b05*b06;
        Mat4 out = new Mat4();
        if (Math.abs(det) < 1e-12f) return out; // 退化矩阵返回单位阵，保证调用方不会拿到 NaN
        float inv = 1f / det;
        float[] r = out.m;
        r[0]  = (a11*b11 - a12*b10 + a13*b09) * inv;
        r[1]  = (a02*b10 - a01*b11 - a03*b09) * inv;
        r[2]  = (a31*b05 - a32*b04 + a33*b03) * inv;
        r[3]  = (a22*b04 - a21*b05 - a23*b03) * inv;
        r[4]  = (a12*b08 - a10*b11 - a13*b07) * inv;
        r[5]  = (a00*b11 - a02*b08 + a03*b07) * inv;
        r[6]  = (a32*b02 - a30*b05 - a33*b01) * inv;
        r[7]  = (a20*b05 - a22*b02 + a23*b01) * inv;
        r[8]  = (a10*b10 - a11*b08 + a13*b06) * inv;
        r[9]  = (a01*b08 - a00*b10 - a03*b06) * inv;
        r[10] = (a30*b04 - a31*b02 + a33*b00) * inv;
        r[11] = (a21*b02 - a20*b04 - a23*b00) * inv;
        r[12] = (a11*b07 - a10*b09 - a12*b06) * inv;
        r[13] = (a00*b09 - a01*b07 + a02*b06) * inv;
        r[14] = (a31*b01 - a30*b03 - a32*b00) * inv;
        r[15] = (a20*b03 - a21*b01 + a22*b00) * inv;
        return out;
    }

    /** 用矩阵变换一个方向（w=0，忽略平移） */
    public Vec3 transformDirection(Vec3 d) {
        return new Vec3(
                m[0] * d.x + m[4] * d.y + m[8] * d.z,
                m[1] * d.x + m[5] * d.y + m[9] * d.z,
                m[2] * d.x + m[6] * d.y + m[10] * d.z);
    }
}
