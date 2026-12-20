package cn.cyps.xyz3d.engine;

/**
 * 程序生成的几何体。跟 Mesh 分开放，是为了让 Mesh 只负责"上传数据"，
 * 这里负责"造数据"——两者职责不同，混在一起以后加模型导入会很乱。
 */
public final class Primitives {

    private Primitives() {}

    /** 球体：经纬网格。段数越高越圆，20 段在手机上已经够看 */
    public static Mesh sphere(float radius, int segments) {
        int seg = Math.max(6, segments);
        int vertCount = (seg + 1) * (seg + 1);
        float[] v = new float[vertCount * 6];
        int n = 0;
        for (int y = 0; y <= seg; y++) {
            float phi = (float) Math.PI * y / seg;
            for (int x = 0; x <= seg; x++) {
                float theta = (float) (Math.PI * 2) * x / seg;
                float nx = (float) (Math.sin(phi) * Math.cos(theta));
                float ny = (float) Math.cos(phi);
                float nz = (float) (Math.sin(phi) * Math.sin(theta));
                v[n++] = nx * radius; v[n++] = ny * radius; v[n++] = nz * radius;
                v[n++] = nx; v[n++] = ny; v[n++] = nz;
            }
        }
        short[] idx = new short[seg * seg * 6];
        int k = 0;
        for (int y = 0; y < seg; y++) {
            for (int x = 0; x < seg; x++) {
                int a = y * (seg + 1) + x;
                int b = a + seg + 1;
                idx[k++] = (short) a; idx[k++] = (short) b; idx[k++] = (short) (a + 1);
                idx[k++] = (short) (a + 1); idx[k++] = (short) b; idx[k++] = (short) (b + 1);
            }
        }
        return Mesh.create(v, idx);
    }

    /** 圆柱：侧面 + 上下盖（合成一个网格，一次绘制） */
    public static Mesh cylinder(float radius, float height, int segments) {
        int seg = Math.max(6, segments);
        float h = height * 0.5f;

        int sideVerts = (seg + 1) * 2;          // 侧面每段 2 个顶点
        int capVerts = 2 * (seg + 2);           // 上下盖：中心 1 + 边缘 seg+1 各一次
        float[] v = new float[(sideVerts + capVerts) * 6];
        int n = 0;

        // --- 侧面 ---
        for (int i = 0; i <= seg; i++) {
            float ang = (float) (Math.PI * 2) * i / seg;
            float cx = (float) Math.cos(ang);
            float sz = (float) Math.sin(ang);
            v[n++] = cx * radius; v[n++] = -h; v[n++] = sz * radius;
            v[n++] = cx; v[n++] = 0f; v[n++] = sz;
            v[n++] = cx * radius; v[n++] = h; v[n++] = sz * radius;
            v[n++] = cx; v[n++] = 0f; v[n++] = sz;
        }
        int indexCount = seg * 12;              // 侧面 seg*6 + 两个盖 2*seg*3
        short[] idx = new short[indexCount];
        int k = 0;
        for (int i = 0; i < seg; i++) {
            short b = (short) (i * 2);
            idx[k++] = b; idx[k++] = (short) (b + 1); idx[k++] = (short) (b + 2);
            idx[k++] = (short) (b + 2); idx[k++] = (short) (b + 1); idx[k++] = (short) (b + 3);
        }

        // --- 上盖（y = +h，法线 +Y，顺时针绕序保证正面朝上） ---
        short topCenter = (short) sideVerts;
        v[n++] = 0f; v[n++] = h; v[n++] = 0f;
        v[n++] = 0f; v[n++] = 1f; v[n++] = 0f;
        for (int i = 0; i <= seg; i++) {
            float ang = (float) (Math.PI * 2) * i / seg;
            v[n++] = (float) Math.cos(ang) * radius; v[n++] = h; v[n++] = (float) Math.sin(ang) * radius;
            v[n++] = 0f; v[n++] = 1f; v[n++] = 0f;
        }
        for (int i = 0; i < seg; i++) {
            idx[k++] = topCenter;
            idx[k++] = (short) (topCenter + 2 + i);
            idx[k++] = (short) (topCenter + 1 + i);
        }

        // --- 下盖（y = -h，法线 -Y，绕序反向） ---
        short bottomCenter = (short) (topCenter + seg + 2);
        v[n++] = 0f; v[n++] = -h; v[n++] = 0f;
        v[n++] = 0f; v[n++] = -1f; v[n++] = 0f;
        for (int i = 0; i <= seg; i++) {
            float ang = (float) (Math.PI * 2) * i / seg;
            v[n++] = (float) Math.cos(ang) * radius; v[n++] = -h; v[n++] = (float) Math.sin(ang) * radius;
            v[n++] = 0f; v[n++] = -1f; v[n++] = 0f;
        }
        for (int i = 0; i < seg; i++) {
            idx[k++] = bottomCenter;
            idx[k++] = (short) (bottomCenter + 1 + i);
            idx[k++] = (short) (bottomCenter + 2 + i);
        }

        return Mesh.create(v, idx);
    }

    /**
     * 立体星芒（stellated icosahedron）：正二十面体核心 + 每个面向外长一个三棱锥。
     *
     * 为什么用这个形状：启动动画的星芒是 2D 的，主页面给它一个 3D 版本，两边视觉能对上；
     * 二十面体每个面长一个尖，正好 20 道星芒，从任何角度看都有轮廓。
     *
     * 平面着色：每个面独立顶点 + 面法线（棱角分明，配荧光绿才有金属感）。
     * 三角形绕序统一按"法线朝原点外侧"修正过，不依赖二十面体表的原始顺序。
     *
     * @param coreRadius 核心外接球半径
     * @param spikeLen   尖刺额外伸出的长度
     */
    public static Mesh starBurst(float coreRadius, float spikeLen) {
        final float phi = (float) ((1.0 + Math.sqrt(5.0)) / 2.0);
        // 二十面体的 12 个顶点：三个互相垂直的黄金矩形
        float[][] raw = {
            { -1, phi, 0 }, { 1, phi, 0 }, { -1, -phi, 0 }, { 1, -phi, 0 },
            { 0, -1, phi }, { 0, 1, phi }, { 0, -1, -phi }, { 0, 1, -phi },
            { phi, 0, -1 }, { phi, 0, 1 }, { -phi, 0, -1 }, { -phi, 0, 1 },
        };
        int[][] faces = {
            { 0, 11, 5 }, { 0, 5, 1 }, { 0, 1, 7 }, { 0, 7, 10 }, { 0, 10, 11 },
            { 1, 5, 9 }, { 5, 11, 4 }, { 11, 10, 2 }, { 10, 7, 6 }, { 7, 1, 8 },
            { 3, 9, 4 }, { 3, 4, 2 }, { 3, 2, 6 }, { 3, 6, 8 }, { 3, 8, 9 },
            { 4, 9, 5 }, { 2, 4, 11 }, { 6, 2, 10 }, { 8, 6, 7 }, { 9, 8, 1 },
        };
        float norm = (float) Math.sqrt(1f + phi * phi);
        Vec3[] p = new Vec3[12];
        for (int i = 0; i < 12; i++) {
            p[i] = new Vec3(raw[i][0] / norm * coreRadius,
                    raw[i][1] / norm * coreRadius,
                    raw[i][2] / norm * coreRadius);
        }

        int triCount = faces.length * 4; // 每个面：核心三角 + 3 个锥面三角
        float[] v = new float[triCount * 3 * 6];
        int o = 0;
        for (int i = 0; i < faces.length; i++) {
            Vec3 a = p[faces[i][0]];
            Vec3 b = p[faces[i][1]];
            Vec3 c = p[faces[i][2]];
            // 核心面
            o = putTri(v, o, a, b, c);
            // 星芒尖：沿该面的外法线方向伸出去
            Vec3 ap = a.add(b).add(c).mul(1f / 3f).normalize()
                    .mul(coreRadius * 0.8f + spikeLen);
            o = putTri(v, o, a, b, ap);
            o = putTri(v, o, b, c, ap);
            o = putTri(v, o, c, a, ap);
        }
        return Mesh.createSequential(v);
    }

    /** 写一个三角形（平面着色：三个顶点共用同一个面法线；法线统一朝原点外侧） */
    private static int putTri(float[] out, int o, Vec3 a, Vec3 b, Vec3 c) {
        Vec3 n = b.sub(a).cross(c.sub(a));
        Vec3 centroid = a.add(b).add(c).mul(1f / 3f);
        if (n.dot(centroid) < 0f) {
            Vec3 tmp = b;
            b = c;
            c = tmp;
            n = b.sub(a).cross(c.sub(a));
        }
        if (n.length() < 1e-6f) n = Vec3.up();
        n = n.normalize();
        o = putVert(out, o, a, n);
        o = putVert(out, o, b, n);
        o = putVert(out, o, c, n);
        return o;
    }

    private static int putVert(float[] out, int o, Vec3 p, Vec3 n) {
        out[o++] = p.x; out[o++] = p.y; out[o++] = p.z;
        out[o++] = n.x; out[o++] = n.y; out[o++] = n.z;
        return o;
    }

    /** 平面（朝上），给地面用 */
    public static Mesh plane(float size) {
        float h = size * 0.5f;
        float[] v = {
                -h, 0f, h, 0f, 1f, 0f,
                h, 0f, h, 0f, 1f, 0f,
                h, 0f, -h, 0f, 1f, 0f,
                -h, 0f, -h, 0f, 1f, 0f,
        };
        short[] idx = { 0, 1, 2, 0, 2, 3 };
        return Mesh.create(v, idx);
    }
}
