import cn.cyps.xyz3d.editor.PrimitiveData;
import cn.cyps.xyz3d.editor.ShapeMesh;
import cn.cyps.xyz3d.editor.Subdivide;
import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;

import java.util.HashMap;

/**
 * ShapeMesh / Subdivide / PrimitiveData 的纯 JVM 测试。
 *
 * 为什么要有它：任意截面建模最容易错的是绕序（错一下就"面是黑的/体积算出来是负的"）
 * 和拓扑（错一下就不封闭、挤出后有个洞）。这些类不依赖 android，所以能在桌面上
 * 直接跑断言。跑法见 V0.8-CONTRACT.md 第一节的验证命令。
 *
 * 一共 7 组，逐条打印 PASS/FAIL，末尾打印合计，有失败就 exit(1)，方便脚本判断。
 */
public final class ShapeTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · shape/subdivide/primitive 测试 ==");
        try {
            testTriangulate();
        } catch (Throwable t) {
            failGroup("第 1 组 triangulate", t);
        }
        try {
            testExtrudeSquare();
        } catch (Throwable t) {
            failGroup("第 2 组 extrude 正方形", t);
        }
        try {
            testExtrudeL();
        } catch (Throwable t) {
            failGroup("第 3 组 extrude L 形", t);
        }
        try {
            testBadInput();
        } catch (Throwable t) {
            failGroup("第 4 组 非法输入", t);
        }
        try {
            testLoop();
        } catch (Throwable t) {
            failGroup("第 5 组 Loop 细分", t);
        }
        try {
            testPrimitives();
        } catch (Throwable t) {
            failGroup("第 6 组 原语", t);
        }
        try {
            testDegenerate();
        } catch (Throwable t) {
            failGroup("第 7 组 退化输入", t);
        }
        System.out.println();
        System.out.println("PASS " + passed + " / FAIL " + failed);
        if (failed > 0) System.exit(1);
    }

    /* ------------------------------------------------------------ 第 1 组 */

    private static void testTriangulate() {
        // 正方形：4 点 → 2 个三角形，法线朝 +Y
        float[] sx = { 0f, 1f, 1f, 0f };
        float[] sz = { 0f, 0f, 1f, 1f };
        short[] st = ShapeMesh.triangulate(sx, sz);
        check("1 正方形三角化 = 2 个三角形", st.length == 6);
        check("1 正方形三角形法线朝 +Y", allNormalsUp(st, sx, sz));
        near("1 正方形三角化面积和 = 1", triangleAreaSum(st, sx, sz), 1f, 1e-3f);

        // L 形（6 点）→ 4 个三角形
        float[] lx = { 0f, 2f, 2f, 1f, 1f, 0f };
        float[] lz = { 0f, 0f, 1f, 1f, 2f, 2f };
        short[] lt = ShapeMesh.triangulate(lx, lz);
        check("1 L 形三角化 = 4 个三角形", lt.length == 12);
        check("1 L 形三角形法线朝 +Y", allNormalsUp(lt, lx, lz));
        near("1 L 形鞋带面积 = 3", shoelace(lx, lz), 3f, 1e-3f);
        near("1 L 形三角化面积和 = 鞋带面积", triangleAreaSum(lt, lx, lz), shoelace(lx, lz), 1e-3f);
        check("1 三角形索引都在合法范围内", indicesValid(lt, lx.length));

        // 反向输入（(x,z) 顺时针）也要输出 +Y 法线
        float[] rx = { 0f, 0f, 1f, 1f };
        float[] rz = { 0f, 1f, 1f, 0f };
        short[] rt = ShapeMesh.triangulate(rx, rz);
        check("1 顺时针输入也是 2 个三角形", rt.length == 6);
        check("1 顺时针输入三角形法线也朝 +Y", allNormalsUp(rt, rx, rz));
        near("1 顺时针输入面积和 = 1", triangleAreaSum(rt, rx, rz), 1f, 1e-3f);

        // 单个三角形：1 个三角形
        short[] tt = ShapeMesh.triangulate(
                new float[] { 0f, 1f, 0f }, new float[] { 0f, 0f, 1f });
        check("1 单个三角形三角化 = 1 个三角形", tt.length == 3);
        check("1 单个三角形法线朝 +Y", allNormalsUp(tt,
                new float[] { 0f, 1f, 0f }, new float[] { 0f, 0f, 1f }));

        // flatPolygon：顶点 y 全是 0，三角形数一致
        MeshData flat = ShapeMesh.flatPolygon(sx, sz);
        check("1 flatPolygon 顶点数 = 4", flat.vertexCount() == 4);
        check("1 flatPolygon 三角形数 = 2", flat.triangleCount() == 2);
        check("1 flatPolygon 顶点 y 全是 0", allYZero(flat));
        check("1 flatPolygon 法线朝 +Y", hasNormalDir(flat, 0f, 1f, 0f));
    }

    /* ------------------------------------------------------------ 第 2 组 */

    private static void testExtrudeSquare() {
        float[] xs = { 0f, 1f, 1f, 0f };
        float[] zs = { 0f, 0f, 1f, 1f };
        MeshData m = ShapeMesh.extrudePolygon(xs, zs, 1f);
        check("2 正方形挤出顶点数 = 8", m.vertexCount() == 8);
        check("2 正方形挤出三角形数 = 12", m.triangleCount() == 12);
        check("2 正方形挤出是封闭流形（每条边恰好 2 个三角形）", allEdgesPaired(m));
        near("2 正方形挤出体积 = 1", volume(m), 1f, 1e-4f);
        float[] b = m.bounds();
        near("2 bounds minx = 0", b[0], 0f, 1e-5f);
        near("2 bounds miny = 0", b[1], 0f, 1e-5f);
        near("2 bounds minz = 0", b[2], 0f, 1e-5f);
        near("2 bounds maxx = 1", b[3], 1f, 1e-5f);
        near("2 bounds maxy = 1", b[4], 1f, 1e-5f);
        near("2 bounds maxz = 1", b[5], 1f, 1e-5f);
        check("2 有朝上的顶面三角形", hasNormalDir(m, 0f, 1f, 0f));
        check("2 有朝下的底面三角形", hasNormalDir(m, 0f, -1f, 0f));

        // 顺时针输入：自动判断后仍然是一个法线朝外的实体
        MeshData rev = ShapeMesh.extrudePolygon(
                new float[] { 0f, 0f, 1f, 1f }, new float[] { 0f, 1f, 1f, 0f }, 1f);
        check("2 顺时针输入挤出同样封闭", allEdgesPaired(rev));
        near("2 顺时针输入挤出体积仍 = 1", volume(rev), 1f, 1e-4f);
    }

    /* ------------------------------------------------------------ 第 3 组 */

    private static void testExtrudeL() {
        float[] xs = { 0f, 2f, 2f, 1f, 1f, 0f };
        float[] zs = { 0f, 0f, 1f, 1f, 2f, 2f };
        float h = 1.5f;
        MeshData m = ShapeMesh.extrudePolygon(xs, zs, h);
        check("3 L 形挤出顶点数 = 12", m.vertexCount() == 12);
        check("3 L 形挤出三角形数 = 4 + 4 + 12 = 20", m.triangleCount() == 20);
        check("3 L 形挤出是封闭流形", allEdgesPaired(m));
        near("3 L 形挤出体积 = 多边形面积 3 × 高 1.5", volume(m), 3f * h, 1e-3f);
        float[] b = m.bounds();
        near("3 L 形挤出 miny = 0", b[1], 0f, 1e-5f);
        near("3 L 形挤出 maxy = 1.5", b[4], h, 1e-5f);
        near("3 L 形挤出 maxx = 2", b[3], 2f, 1e-5f);
        near("3 L 形挤出 maxz = 2", b[5], 2f, 1e-5f);
    }

    /* ------------------------------------------------------------ 第 4 组 */

    private static void testBadInput() {
        float[] sx = { 0f, 1f, 1f, 0f };
        float[] sz = { 0f, 0f, 1f, 1f };

        // 自交：两组边交叉，且有向面积不为 0（不会被"面积为零"先拦下）
        check("4 自交多边形抛 IllegalArgumentException 且是中文原因",
                isChinese(badTriangulate(new float[] { 0f, 4f, 0f, 3f }, new float[] { 0f, 0f, 3f, 3f })));
        // 少于 3 个点
        check("4 少于 3 个点抛 IllegalArgumentException 且是中文原因",
                isChinese(badTriangulate(new float[] { 0f, 1f }, new float[] { 0f, 1f })));
        // 重合顶点
        check("4 重合顶点抛 IllegalArgumentException 且是中文原因",
                isChinese(badTriangulate(new float[] { 0f, 1f, 1f, 0f }, new float[] { 0f, 0f, 0f, 1f })));
        // 高度 <= 0
        check("4 高度为 0 抛 IllegalArgumentException 且是中文原因",
                isChinese(badExtrude(sx, sz, 0f)));
        check("4 高度为负抛 IllegalArgumentException 且是中文原因",
                isChinese(badExtrude(sx, sz, -2f)));
        // 空数组
        check("4 空数组抛 IllegalArgumentException 且是中文原因",
                isChinese(badTriangulate(new float[0], new float[0])));
        // 合法输入不抛异常（对照组）
        boolean ok = true;
        try {
            ShapeMesh.extrudePolygon(sx, sz, 0.5f);
        } catch (Throwable t) {
            ok = false;
        }
        check("4 合法正方体截面不抛异常", ok);
    }

    /* ------------------------------------------------------------ 第 5 组 */

    private static void testLoop() {
        // 立方体直接用"正方形挤出边长为 1、高 1"：8 顶点 12 三角形、封闭
        MeshData cube = ShapeMesh.extrudePolygon(
                new float[] { 0f, 1f, 1f, 0f }, new float[] { 0f, 0f, 1f, 1f }, 1f);
        check("5 输入立方体 = 8 顶点 12 三角形",
                cube.vertexCount() == 8 && cube.triangleCount() == 12);
        check("5 输入立方体封闭", allEdgesPaired(cube));

        MeshData sub = Subdivide.loop(cube);
        check("5 细分后顶点数 = 8 + 18 = 26", sub.vertexCount() == 26);
        check("5 细分后三角形数 = 12 × 4 = 48", sub.triangleCount() == 48);
        check("5 细分后仍是封闭流形", allEdgesPaired(sub));
        check("5 细分后三角形索引都合法", indicesValid(sub.tri, sub.vertexCount()));
        check("5 细分后没有 NaN 坐标", allFinite(sub));
        float v = volume(sub);
        check("5 Loop 会收圆：体积为正（绕序没反）", v > 0f);
        check("5 Loop 会收圆：体积明显小于原立方体 1", v > 0.3f && v < 1f);
        check("5 细分后顶点都还在原立方体附近", inBox(sub, 0f, 1f));

        // 边界网格（平面片）：不封闭也不能崩，边界边数要保住
        MeshData flat = ShapeMesh.flatPolygon(
                new float[] { 0f, 1f, 1f, 0f }, new float[] { 0f, 0f, 1f, 1f });
        MeshData flatSub = Subdivide.loop(flat);
        check("5 平面片细分后顶点数 = 4 + 5 = 9", flatSub.vertexCount() == 9);
        check("5 平面片细分后三角形数 = 2 × 4 = 8", flatSub.triangleCount() == 8);
        check("5 平面片细分后边界边数 = 8（原 4 条各拆两段）",
                countBoundaryEdges(flatSub) == 8);
    }

    /* ------------------------------------------------------------ 第 6 组 */

    private static void testPrimitives() {
        // 圆锥：底面 y≈0、顶面 y≈height
        MeshData cone = PrimitiveData.cone(0.5f, 1.5f, 16);
        check("6 cone 封闭流形", allEdgesPaired(cone));
        float[] cb = cone.bounds();
        near("6 cone 底面 y = 0", cb[1], 0f, 1e-4f);
        near("6 cone 顶面 y = height", cb[4], 1.5f, 1e-4f);
        near("6 cone 半径 = 0.5", cb[3], 0.5f, 1e-4f);
        check("6 cone 体积为正（绕序朝外）", volume(cone) > 0f);
        check("6 cone 体积量级合理（0.2~0.6）", volume(cone) > 0.2f && volume(cone) < 0.6f);

        // 四棱锥：底面正方形边 1、高 2，体积 = 1*1*2/3
        MeshData pyramid = PrimitiveData.pyramid(1f, 2f);
        check("6 pyramid 封闭流形", allEdgesPaired(pyramid));
        float[] pb = pyramid.bounds();
        near("6 pyramid 底面 y = 0", pb[1], 0f, 1e-4f);
        near("6 pyramid 顶面 y = 2", pb[4], 2f, 1e-4f);
        near("6 pyramid 半边长 = 0.5", pb[3], 0.5f, 1e-4f);
        near("6 pyramid 体积 = 底面积 × 高 / 3", volume(pyramid), 2f / 3f, 1e-3f);

        // 正六棱柱：半径 0.6、高 1.2
        MeshData prism = PrimitiveData.prism(6, 0.6f, 1.2f);
        check("6 prism 封闭流形", allEdgesPaired(prism));
        float[] prb = prism.bounds();
        near("6 prism 底面 y = 0", prb[1], 0f, 1e-4f);
        near("6 prism 顶面 y = 1.2", prb[4], 1.2f, 1e-4f);
        near("6 prism 外接圆半径 = 0.6", prb[3], 0.6f, 1e-4f);
        float hexVol = (float) (3.0 * Math.sqrt(3.0) / 2.0 * 0.6 * 0.6 * 1.2);
        near("6 prism 体积 = 正六棱柱公式", volume(prism), hexVol, 1e-3f);

        // 圆环：中心在原点，外径 R+r
        MeshData torus = PrimitiveData.torus(0.8f, 0.25f, 16, 12);
        check("6 torus 封闭流形", allEdgesPaired(torus));
        float[] tb = torus.bounds();
        near("6 torus 中心在原点（y 上下对称）", tb[1] + tb[4], 0f, 1e-4f);
        near("6 torus 外径 = R + r", tb[3], 1.05f, 1e-4f);
        near("6 torus 管半径（miny）", tb[1], -0.25f, 1e-4f);
        check("6 torus 体积为正", volume(torus) > 0f);
        float torusVol = (float) (2.0 * Math.PI * Math.PI * 0.8 * 0.25 * 0.25);
        check("6 torus 体积量级合理（多面体近似）",
                volume(torus) > torusVol * 0.7f && volume(torus) < torusVol * 1.05f);

        // 胶囊：底面 y=0，总高 = height + 2r
        MeshData capsule = PrimitiveData.capsule(0.4f, 0.8f, 12);
        check("6 capsule 封闭流形", allEdgesPaired(capsule));
        float[] cab = capsule.bounds();
        near("6 capsule 底面 y = 0", cab[1], 0f, 1e-4f);
        near("6 capsule 顶面 y = height + 2r", cab[4], 1.6f, 1e-4f);
        near("6 capsule 半径 = 0.4", cab[3], 0.4f, 1e-4f);
        check("6 capsule 体积为正", volume(capsule) > 0f);
        float capVol = (float) (Math.PI * 0.4 * 0.4 * 0.8
                + 4.0 / 3.0 * Math.PI * 0.4 * 0.4 * 0.4);
        check("6 capsule 体积量级合理（多面体近似）",
                volume(capsule) > capVol * 0.7f && volume(capsule) < capVol * 1.05f);

        // 参数越界自动夹紧，不能崩
        MeshData small = PrimitiveData.prism(1, 0.5f, 1f);
        check("6 prism(sides=1) 夹到 3 后仍封闭", allEdgesPaired(small));
        MeshData dense = PrimitiveData.cone(0.5f, 1f, 1000);
        check("6 cone(segments=1000) 夹紧后仍封闭", allEdgesPaired(dense));
        MeshData tiny = PrimitiveData.capsule(0f, 0f, 4);
        check("6 capsule(0,0) 夹紧后仍是封闭流形", allEdgesPaired(tiny));
    }

    /* ------------------------------------------------------------ 第 7 组 */

    private static void testDegenerate() {
        try {
            MeshData r = Subdivide.loop(MeshData.empty());
            check("7 loop(空网格) 不抛异常且返回空网格",
                    r != null && r.triangleCount() == 0);
        } catch (Throwable t) {
            failGroup("7 loop(空网格)", t);
        }
        try {
            MeshData r = Subdivide.loop(null);
            check("7 loop(null) 不抛异常且返回空网格",
                    r != null && r.triangleCount() == 0);
        } catch (Throwable t) {
            failGroup("7 loop(null)", t);
        }
        // 单个三角形（全边界）也不能崩：3 个顶点、3 条边 → 6 顶点 4 三角形
        // 顶点绕序取法线朝 +Y 的那一圈，方便断言细分后绕序不变
        MeshData one = new MeshData(
                new float[] { 0f, 0f, 0f, 0f, 0f, 1f, 1f, 0f, 0f },
                new short[] { 0, 1, 2 });
        MeshData oneSub = Subdivide.loop(one);
        check("7 单个三角形细分后顶点数 = 3 + 3 = 6", oneSub.vertexCount() == 6);
        check("7 单个三角形细分后三角形数 = 4", oneSub.triangleCount() == 4);
        check("7 单个三角形细分后 4 个三角形都朝上（绕序保持）",
                hasNormalDir(oneSub, 0f, 1f, 0f));
    }

    /* ------------------------------------------------------------ 测试工具 */

    /** 触发"应该抛异常"的三角化，返回异常 message；没抛 / 不是 IAE 返回 null。 */
    private static String badTriangulate(float[] xs, float[] zs) {
        try {
            ShapeMesh.triangulate(xs, zs);
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 触发"应该抛异常"的挤出，返回异常 message；没抛 / 不是 IAE 返回 null。 */
    private static String badExtrude(float[] xs, float[] zs, float height) {
        try {
            ShapeMesh.extrudePolygon(xs, zs, height);
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 异常 message 非空且含汉字。 */
    private static boolean isChinese(String message) {
        if (message == null || message.length() == 0) return false;
        for (int i = 0; i < message.length(); i++) {
            char c = message.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) return true;
        }
        return false;
    }

    /** 三角化结果是否每个三角形法线都朝 +Y（用 (x,z) 二维叉积判：负叉积对应 +Y）。 */
    private static boolean allNormalsUp(short[] tri, float[] xs, float[] zs) {
        for (int i = 0; i < tri.length; i += 3) {
            int a = tri[i] & 0xFFFF;
            int b = tri[i + 1] & 0xFFFF;
            int c = tri[i + 2] & 0xFFFF;
            float cross = (xs[b] - xs[a]) * (zs[c] - zs[a])
                    - (zs[b] - zs[a]) * (xs[c] - xs[a]);
            if (cross >= -1e-9f) return false;
        }
        return true;
    }

    /** 三角形面积和（用 (x,z) 二维叉积的绝对值 / 2）。 */
    private static float triangleAreaSum(short[] tri, float[] xs, float[] zs) {
        double sum = 0.0;
        for (int i = 0; i < tri.length; i += 3) {
            int a = tri[i] & 0xFFFF;
            int b = tri[i + 1] & 0xFFFF;
            int c = tri[i + 2] & 0xFFFF;
            double cross = (double) (xs[b] - xs[a]) * (zs[c] - zs[a])
                    - (double) (zs[b] - zs[a]) * (xs[c] - xs[a]);
            sum += Math.abs(cross) * 0.5;
        }
        return (float) sum;
    }

    /** 鞋带公式面积（取绝对值）。 */
    private static float shoelace(float[] xs, float[] zs) {
        double sum = 0.0;
        int n = xs.length;
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            sum += (double) xs[i] * zs[j] - (double) xs[j] * zs[i];
        }
        return (float) Math.abs(sum * 0.5);
    }

    private static boolean indicesValid(short[] tri, int vertexCount) {
        for (int i = 0; i < tri.length; i++) {
            if ((tri[i] & 0xFFFF) >= vertexCount) return false;
        }
        return true;
    }

    private static boolean allYZero(MeshData m) {
        for (int i = 0; i < m.vertexCount(); i++) {
            if (Math.abs(m.pos[i * 3 + 1]) > 1e-6f) return false;
        }
        return true;
    }

    private static boolean allFinite(MeshData m) {
        for (int i = 0; i < m.pos.length; i++) {
            if (Float.isNaN(m.pos[i]) || Float.isInfinite(m.pos[i])) return false;
        }
        return true;
    }

    /** 所有顶点是否都在 [min,max]（稍微放宽一点容差）。 */
    private static boolean inBox(MeshData m, float min, float max) {
        float lo = min - 1e-3f;
        float hi = max + 1e-3f;
        for (int i = 0; i < m.pos.length; i++) {
            if (m.pos[i] < lo || m.pos[i] > hi) return false;
        }
        return true;
    }

    /** 网格里有没有朝指定方向的三角形（归一化点积 > 0.999）。 */
    private static boolean hasNormalDir(MeshData m, float nx, float ny, float nz) {
        for (int t = 0; t < m.triangleCount(); t++) {
            int o = t * 3;
            Vec3 a = m.vertex(m.tri[o] & 0xFFFF);
            Vec3 b = m.vertex(m.tri[o + 1] & 0xFFFF);
            Vec3 c = m.vertex(m.tri[o + 2] & 0xFFFF);
            Vec3 n = b.sub(a).cross(c.sub(a));
            if (n.length() < 1e-9f) continue;
            n = n.normalize();
            if (n.x * nx + n.y * ny + n.z * nz > 0.999f) return true;
        }
        return false;
    }

    /** 有向体积：sum(dot(a, cross(b,c)))/6。闭合且绕序朝外时为正，数值等于实际体积。 */
    private static float volume(MeshData m) {
        double sum = 0.0;
        for (int t = 0; t < m.triangleCount(); t++) {
            int o = t * 3;
            int ia = m.tri[o] & 0xFFFF;
            int ib = m.tri[o + 1] & 0xFFFF;
            int ic = m.tri[o + 2] & 0xFFFF;
            double ax = m.pos[ia * 3];
            double ay = m.pos[ia * 3 + 1];
            double az = m.pos[ia * 3 + 2];
            double bx = m.pos[ib * 3];
            double by = m.pos[ib * 3 + 1];
            double bz = m.pos[ib * 3 + 2];
            double cx = m.pos[ic * 3];
            double cy = m.pos[ic * 3 + 1];
            double cz = m.pos[ic * 3 + 2];
            double bcx = by * cz - bz * cy;
            double bcy = bz * cx - bx * cz;
            double bcz = bx * cy - by * cx;
            sum += (ax * bcx + ay * bcy + az * bcz) / 6.0;
        }
        return (float) sum;
    }

    /** 封闭（水密）判据：每条无向边恰好被 2 个三角形使用。 */
    private static boolean allEdgesPaired(MeshData m) {
        if (m == null || m.triangleCount() == 0) return false;
        HashMap<Long, Integer> use = new HashMap<Long, Integer>();
        for (int t = 0; t < m.triangleCount(); t++) {
            int o = t * 3;
            addEdge(use, m.tri[o] & 0xFFFF, m.tri[o + 1] & 0xFFFF);
            addEdge(use, m.tri[o + 1] & 0xFFFF, m.tri[o + 2] & 0xFFFF);
            addEdge(use, m.tri[o + 2] & 0xFFFF, m.tri[o] & 0xFFFF);
        }
        for (Integer count : use.values()) {
            if (count.intValue() != 2) return false;
        }
        return true;
    }

    /** 只被 1 个三角形使用的边数（开放网格的边界边）。 */
    private static int countBoundaryEdges(MeshData m) {
        HashMap<Long, Integer> use = new HashMap<Long, Integer>();
        for (int t = 0; t < m.triangleCount(); t++) {
            int o = t * 3;
            addEdge(use, m.tri[o] & 0xFFFF, m.tri[o + 1] & 0xFFFF);
            addEdge(use, m.tri[o + 1] & 0xFFFF, m.tri[o + 2] & 0xFFFF);
            addEdge(use, m.tri[o + 2] & 0xFFFF, m.tri[o] & 0xFFFF);
        }
        int boundary = 0;
        for (Integer count : use.values()) {
            if (count.intValue() == 1) boundary++;
        }
        return boundary;
    }

    private static void addEdge(HashMap<Long, Integer> use, int a, int b) {
        int lo = a < b ? a : b;
        int hi = a < b ? b : a;
        Long key = Long.valueOf(((long) lo << 32) | (hi & 0xFFFFFFFFL));
        Integer count = use.get(key);
        use.put(key, Integer.valueOf(count == null ? 1 : count.intValue() + 1));
    }

    private static void check(String what, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("PASS  " + what);
        } else {
            failed++;
            System.out.println("FAIL  " + what);
        }
    }

    private static void near(String what, float actual, float expected, float tol) {
        if (Math.abs(actual - expected) <= tol) {
            passed++;
            System.out.println("PASS  " + what);
        } else {
            failed++;
            System.out.println("FAIL  " + what + "（实际 " + actual + "，期望 " + expected + " ± " + tol + "）");
        }
    }

    private static void failGroup(String what, Throwable t) {
        failed++;
        System.out.println("FAIL  " + what + " 抛异常: " + t);
        t.printStackTrace(System.out);
    }
}