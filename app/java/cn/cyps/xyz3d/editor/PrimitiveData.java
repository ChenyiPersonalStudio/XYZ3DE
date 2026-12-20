package cn.cyps.xyz3d.editor;

import cn.cyps.xyz3d.engine.MeshData;

/**
 * 更多原语的 MeshData 版本（可直接编辑 / 细分的网格，不是只有法线的 GPU 网格）。
 *
 * engine/Primitives 里那些返回 Mesh（已展开、带法线的上传数据），只能看不能编辑；
 * 编辑器里"加一个圆锥"要的是可编辑网格，所以这里按同样的局部坐标约定再造一套：
 *  - y 向上，底面在 y=0（torus 例外，中心在原点）；
 *  - 所有结果都是封闭流形（每条无向边恰好被两个三角形使用），法线朝外；
 *  - 参数越界自己夹到合理范围，不抛异常（界面上的滑杆不应该把 App 弄崩）。
 *
 * 绕序推导统一按"底圈顶点在 (x,z) 平面上按角度递增（二维逆时针）"约定：
 *  - 下盖：(中心, p_j, p_{j+1}) 法线朝 -Y；
 *  - 上盖：(中心, p_{j+1}, p_j) 法线朝 +Y；
 *  - 侧壁：(下_j, 上_j, 下_{j+1}) 和 (下_{j+1}, 上_j, 上_{j+1}) 法线朝外。
 * 改这些顺序之前先画一遍叉积，不然面会黑。
 */
public final class PrimitiveData {

    /** 尺寸参数的下限，避免长成零面积的网格。 */
    private static final float MIN_SIZE = 1e-3f;

    private PrimitiveData() {}

    /**
     * 圆锥：底盖 + 侧面。底面 y=0，锥尖 y=height。
     * segments 夹到 4..48（太少不像圆，太多手机上没必要）。
     */
    public static MeshData cone(float radius, float height, int segments) {
        float r = Math.max(radius, MIN_SIZE);
        float h = Math.max(height, MIN_SIZE);
        int seg = clamp(segments, 4, 48);
        int bottomCenter = 0;
        int ringBase = 1;
        int apex = seg + 1;
        int vc = seg + 2;
        float[] pos = new float[vc * 3];
        pos[0] = 0f;
        pos[1] = 0f;
        pos[2] = 0f;
        writeRing(pos, ringBase, seg, r, 0f);
        pos[apex * 3] = 0f;
        pos[apex * 3 + 1] = h;
        pos[apex * 3 + 2] = 0f;

        short[] tri = new short[seg * 6];
        int k = 0;
        for (int j = 0; j < seg; j++) {
            int j2 = (j + 1) % seg;
            // 底盖朝 -Y
            tri[k++] = (short) bottomCenter;
            tri[k++] = (short) (ringBase + j);
            tri[k++] = (short) (ringBase + j2);
            // 侧面朝外
            tri[k++] = (short) (ringBase + j);
            tri[k++] = (short) apex;
            tri[k++] = (short) (ringBase + j2);
        }
        return new MeshData(pos, tri);
    }

    /**
     * 圆环（甜甜圈）：平躺在 XZ 平面上，中心在原点，管子沿 Y 方向鼓起。
     * 外径 = ringRadius + tubeRadius，上下各鼓出 tubeRadius。
     */
    public static MeshData torus(float ringRadius, float tubeRadius, int ringSeg, int tubeSeg) {
        float big = Math.max(ringRadius, MIN_SIZE);
        float small = Math.max(tubeRadius, MIN_SIZE);
        int rs = clamp(ringSeg, 3, 48);
        int ts = clamp(tubeSeg, 3, 48);
        int vc = rs * ts;
        float[] pos = new float[vc * 3];
        for (int i = 0; i < rs; i++) {
            double theta = 2.0 * Math.PI * i / rs;
            float cosT = (float) Math.cos(theta);
            float sinT = (float) Math.sin(theta);
            for (int j = 0; j < ts; j++) {
                double phi = 2.0 * Math.PI * j / ts;
                float ringR = big + small * (float) Math.cos(phi);
                int o = (i * ts + j) * 3;
                pos[o] = ringR * cosT;
                pos[o + 1] = small * (float) Math.sin(phi);
                pos[o + 2] = ringR * sinT;
            }
        }
        short[] tri = new short[rs * ts * 6];
        int k = 0;
        for (int i = 0; i < rs; i++) {
            int i2 = (i + 1) % rs;
            for (int j = 0; j < ts; j++) {
                int j2 = (j + 1) % ts;
                int a = i * ts + j;
                int b = i * ts + j2;
                int c = i2 * ts + j2;
                int d = i2 * ts + j;
                tri[k++] = (short) a;
                tri[k++] = (short) b;
                tri[k++] = (short) c;
                tri[k++] = (short) a;
                tri[k++] = (short) c;
                tri[k++] = (short) d;
            }
        }
        return new MeshData(pos, tri);
    }

    /** 四棱锥（正方形底）：底面边长 base、y=0，锥尖在 (0,height,0)。 */
    public static MeshData pyramid(float base, float height) {
        float b = Math.max(base, MIN_SIZE);
        float h = Math.max(height, MIN_SIZE);
        float half = b * 0.5f;
        // 底圈按 (x,z) 二维逆时针，和下面的绕序推导对应
        float[] xs = { -half, half, half, -half };
        float[] zs = { -half, -half, half, half };
        // 复用多边形的三角化（输出 +Y），底面把它翻过来就是 -Y
        short[] cap = ShapeMesh.triangulate(xs, zs);
        float[] pos = new float[5 * 3];
        for (int i = 0; i < 4; i++) {
            pos[i * 3] = xs[i];
            pos[i * 3 + 1] = 0f;
            pos[i * 3 + 2] = zs[i];
        }
        pos[12] = 0f;
        pos[13] = h;
        pos[14] = 0f;
        short[] tri = new short[cap.length + 4 * 3];
        int k = 0;
        for (int i = 0; i < cap.length; i += 3) {
            tri[k++] = cap[i];
            tri[k++] = cap[i + 2];
            tri[k++] = cap[i + 1];
        }
        // 侧面：(p_i, 锥尖, p_{i+1})，底圈是二维逆时针时法线朝外
        for (int i = 0; i < 4; i++) {
            tri[k++] = (short) i;
            tri[k++] = (short) 4;
            tri[k++] = (short) ((i + 1) % 4);
        }
        return new MeshData(pos, tri);
    }

    /** 正 n 棱柱：上下盖 + 侧壁，落在 y=0..height，radius 是外接圆半径。 */
    public static MeshData prism(int sides, float radius, float height) {
        int n = clamp(sides, 3, 16);
        float r = Math.max(radius, MIN_SIZE);
        float h = Math.max(height, MIN_SIZE);
        int bottomCenter = 0;
        int bottomRing = 1;
        int topRing = bottomRing + n;
        int topCenter = topRing + n;
        int vc = n * 2 + 2;
        float[] pos = new float[vc * 3];
        pos[0] = 0f;
        pos[1] = 0f;
        pos[2] = 0f;
        pos[topCenter * 3] = 0f;
        pos[topCenter * 3 + 1] = h;
        pos[topCenter * 3 + 2] = 0f;
        writeRing(pos, bottomRing, n, r, 0f);
        writeRing(pos, topRing, n, r, h);

        short[] tri = new short[n * 12];
        int k = 0;
        for (int j = 0; j < n; j++) {
            int j2 = (j + 1) % n;
            // 底盖朝 -Y
            tri[k++] = (short) bottomCenter;
            tri[k++] = (short) (bottomRing + j);
            tri[k++] = (short) (bottomRing + j2);
            // 侧壁两个三角形，法线朝外
            tri[k++] = (short) (bottomRing + j);
            tri[k++] = (short) (topRing + j);
            tri[k++] = (short) (bottomRing + j2);
            tri[k++] = (short) (bottomRing + j2);
            tri[k++] = (short) (topRing + j);
            tri[k++] = (short) (topRing + j2);
            // 顶盖朝 +Y
            tri[k++] = (short) topCenter;
            tri[k++] = (short) (topRing + j2);
            tri[k++] = (short) (topRing + j);
        }
        return new MeshData(pos, tri);
    }

    /**
     * 胶囊：中间一段圆柱，上下各接半个球。底面在 y=0，总高 = height + 2 * radius。
     * seg 是绕轴段数，夹到 4..48；半球层数取 seg/2（夹到 2..16），太少会看出棱。
     */
    public static MeshData capsule(float radius, float height, int seg) {
        float r = Math.max(radius, MIN_SIZE);
        float h = Math.max(height, MIN_SIZE);
        int n = clamp(seg, 4, 48);
        int stacks = clamp(n / 2, 2, 16);
        // 环的数量：下半球 stacks 个（最后一个在赤道）+ 顶部赤道环 + 上半球 stacks-1 个
        int ringCount = stacks * 2;
        int vc = 2 + ringCount * n;
        float[] pos = new float[vc * 3];
        int bottomPole = 0;
        pos[0] = 0f;
        pos[1] = 0f;
        pos[2] = 0f;

        int base = 1;
        // 下半球环：k=1..stacks，k=stacks 时正好是 y=r 的赤道
        for (int k = 1; k <= stacks; k++) {
            double alpha = -Math.PI / 2.0 + (Math.PI / 2.0) * k / stacks;
            writeRing(pos, base + (k - 1) * n, n,
                    r * (float) Math.cos(alpha), r + r * (float) Math.sin(alpha));
        }
        // 圆柱顶部的赤道环
        int topEquator = base + stacks * n;
        writeRing(pos, topEquator, n, r, h + r);
        // 上半球环：k=1..stacks-1，越往上越靠近顶尖
        int upperBase = topEquator + n;
        for (int k = 1; k <= stacks - 1; k++) {
            double beta = (Math.PI / 2.0) * k / stacks;
            writeRing(pos, upperBase + (k - 1) * n, n,
                    r * (float) Math.cos(beta), h + r + r * (float) Math.sin(beta));
        }
        int topPole = vc - 1;
        pos[topPole * 3] = 0f;
        pos[topPole * 3 + 1] = h + 2f * r;
        pos[topPole * 3 + 2] = 0f;

        short[] tri = new short[n * 12 * stacks];
        int k2 = 0;
        // 底扇：法线朝下/朝外
        for (int j = 0; j < n; j++) {
            int j2 = (j + 1) % n;
            tri[k2++] = (short) bottomPole;
            tri[k2++] = (short) (base + j);
            tri[k2++] = (short) (base + j2);
        }
        // 环与环之间：下环 A、上环 B，两个三角形一组
        for (int r0 = 0; r0 + 1 < ringCount; r0++) {
            int lower = base + r0 * n;
            int upper = base + (r0 + 1) * n;
            for (int j = 0; j < n; j++) {
                int j2 = (j + 1) % n;
                tri[k2++] = (short) (lower + j);
                tri[k2++] = (short) (upper + j);
                tri[k2++] = (short) (lower + j2);
                tri[k2++] = (short) (lower + j2);
                tri[k2++] = (short) (upper + j);
                tri[k2++] = (short) (upper + j2);
            }
        }
        // 顶扇：法线朝上/朝外
        int lastRing = base + (ringCount - 1) * n;
        for (int j = 0; j < n; j++) {
            int j2 = (j + 1) % n;
            tri[k2++] = (short) topPole;
            tri[k2++] = (short) (lastRing + j2);
            tri[k2++] = (short) (lastRing + j);
        }
        return new MeshData(pos, tri);
    }

    /* ------------------------------------------------------------ 内部工具 */

    /** 在 pos 里写一圈顶点（同一高度、同一半径，按角度递增排列）。 */
    private static void writeRing(float[] pos, int baseVertex, int n, float radius, float y) {
        for (int j = 0; j < n; j++) {
            double angle = 2.0 * Math.PI * j / n;
            int o = (baseVertex + j) * 3;
            pos[o] = (float) (radius * Math.cos(angle));
            pos[o + 1] = y;
            pos[o + 2] = (float) (radius * Math.sin(angle));
        }
    }

    private static int clamp(int value, int min, int max) {
        if (value < min) return min;
        if (value > max) return max;
        return value;
    }
}
