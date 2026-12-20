import cn.cyps.xyz3d.editor.EditMesh;
import cn.cyps.xyz3d.editor.MeshPick;
import cn.cyps.xyz3d.editor.Picking;
import cn.cyps.xyz3d.engine.Mat4;
import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;

import java.util.HashMap;

/**
 * EditMesh / MeshPick 的纯 JVM 测试。
 *
 * 为什么要有它：这两个类是编辑器的数学核心，错一个绕序就是"面是黑的"，
 * 错一个索引就是"点了没反应"。它们不依赖 android，所以可以在桌面上直接跑
 * 断言，不用装 APK 靠肉眼试。跑法见 MESH-EDIT-CONTRACT.md 第三节。
 *
 * 一共 8 组（外加第 9 组 moveVertices 的补充覆盖），逐条打印 PASS/FAIL，
 * 末尾打印合计，有失败就 exit(1)，方便脚本判断。
 */
public final class MeshTest {

    /** 与 Mesh.cube(1f) 完全一致的 24 顶点 / 36 索引数据（每面独立法线）。 */
    private static final float[] CUBE_VERTS = {
            // +X 面（右）
             0.5f, -0.5f,  0.5f,  1f, 0f, 0f,
             0.5f, -0.5f, -0.5f,  1f, 0f, 0f,
             0.5f,  0.5f, -0.5f,  1f, 0f, 0f,
             0.5f,  0.5f,  0.5f,  1f, 0f, 0f,
            // -X 面（左）
            -0.5f, -0.5f, -0.5f, -1f, 0f, 0f,
            -0.5f, -0.5f,  0.5f, -1f, 0f, 0f,
            -0.5f,  0.5f,  0.5f, -1f, 0f, 0f,
            -0.5f,  0.5f, -0.5f, -1f, 0f, 0f,
            // +Y 面（上）
            -0.5f,  0.5f,  0.5f,  0f, 1f, 0f,
             0.5f,  0.5f,  0.5f,  0f, 1f, 0f,
             0.5f,  0.5f, -0.5f,  0f, 1f, 0f,
            -0.5f,  0.5f, -0.5f,  0f, 1f, 0f,
            // -Y 面（下）
            -0.5f, -0.5f, -0.5f,  0f, -1f, 0f,
             0.5f, -0.5f, -0.5f,  0f, -1f, 0f,
             0.5f, -0.5f,  0.5f,  0f, -1f, 0f,
            -0.5f, -0.5f,  0.5f,  0f, -1f, 0f,
            // +Z 面（前）
            -0.5f, -0.5f,  0.5f,  0f, 0f, 1f,
             0.5f, -0.5f,  0.5f,  0f, 0f, 1f,
             0.5f,  0.5f,  0.5f,  0f, 0f, 1f,
            -0.5f,  0.5f,  0.5f,  0f, 0f, 1f,
            // -Z 面（后）
             0.5f, -0.5f, -0.5f,  0f, 0f, -1f,
            -0.5f, -0.5f, -0.5f,  0f, 0f, -1f,
            -0.5f,  0.5f, -0.5f,  0f, 0f, -1f,
             0.5f,  0.5f, -0.5f,  0f, 0f, -1f,
    };

    /** 每面两个三角形，索引 (b,b+1,b+2) / (b,b+2,b+3)，和 Mesh.cube 的循环一致。 */
    private static final short[] CUBE_INDICES = {
            0, 1, 2, 0, 2, 3,
            4, 5, 6, 4, 6, 7,
            8, 9, 10, 8, 10, 11,
            12, 13, 14, 12, 14, 15,
            16, 17, 18, 16, 18, 19,
            20, 21, 22, 20, 22, 23,
    };

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · mesh-math 测试 ==");
        try {
            testWeld();
        } catch (Throwable t) {
            failGroup("第 1 组 weld", t);
        }
        try {
            testConnectedCoplanar();
        } catch (Throwable t) {
            failGroup("第 2 组 connectedCoplanar", t);
        }
        try {
            testExtrudeCount();
        } catch (Throwable t) {
            failGroup("第 3 组 extrude 拓扑", t);
        }
        try {
            testExtrudeTop();
        } catch (Throwable t) {
            failGroup("第 4 组 extrude 新顶面", t);
        }
        try {
            testLathe();
        } catch (Throwable t) {
            failGroup("第 5 组 lathe", t);
        }
        try {
            testInterleave();
        } catch (Throwable t) {
            failGroup("第 6 组 interleave", t);
        }
        try {
            testPick();
        } catch (Throwable t) {
            failGroup("第 7 组 pickFace / pickVertex", t);
        }
        try {
            testDegenerate();
        } catch (Throwable t) {
            failGroup("第 8 组 退化输入", t);
        }
        try {
            testMoveVertices();
        } catch (Throwable t) {
            failGroup("第 9 组 moveVertices", t);
        }
        System.out.println();
        System.out.println("PASS " + passed + " / FAIL " + failed);
        if (failed > 0) System.exit(1);
    }

    /* ------------------------------------------------------------ 第 1 组 */

    private static void testWeld() {
        MeshData cube = makeCube();
        check("1 weld 后顶点数 = 8", cube.vertexCount() == 8);
        check("1 weld 后三角形数 = 12", cube.triangleCount() == 12);
        float[] b = cube.bounds();
        near("1 包围盒 minx", b[0], -0.5f, 1e-5f);
        near("1 包围盒 miny", b[1], -0.5f, 1e-5f);
        near("1 包围盒 minz", b[2], -0.5f, 1e-5f);
        near("1 包围盒 maxx", b[3], 0.5f, 1e-5f);
        near("1 包围盒 maxy", b[4], 0.5f, 1e-5f);
        near("1 包围盒 maxz", b[5], 0.5f, 1e-5f);
        // 烘焙系数：乘 2 后包围盒应该翻倍，证明 bakeScale 真的乘在位置上
        MeshData baked = EditMesh.weld(CUBE_VERTS, CUBE_INDICES, new Vec3(2f, 2f, 2f));
        near("1 bakeScale=2 后 maxx = 1", baked.bounds()[3], 1f, 1e-5f);
    }

    /* ------------------------------------------------------------ 第 2 组 */

    private static void testConnectedCoplanar() {
        MeshData cube = makeCube();
        int[] face = EditMesh.connectedCoplanar(cube, 0);
        check("2 点选立方体一个面 = 2 个三角形", face.length == 2);
        check("2 选中集合含三角形 0 和 1", contains(face, 0) && contains(face, 1));
        Vec3 n0 = triNormal(cube, 0);
        check("2 三角形 0 法线朝 +X", n0.x > 0.999f);
        boolean sameNormal = face.length > 0;
        for (int i = 0; i < face.length; i++) {
            Vec3 n = triNormal(cube, face[i]);
            if (n.dot(n0) <= 1f - 1e-3f) sameNormal = false;
        }
        check("2 选中三角形法线都与主三角形同向", sameNormal);
        check("2 相邻的面没有被误选（+Y 面三角形 4、5 不在集合里）", !contains(face, 4) && !contains(face, 5));
    }

    /* ------------------------------------------------------------ 第 3 组 */

    private static void testExtrudeCount() {
        MeshData cube = makeCube();
        int[] top = EditMesh.connectedCoplanar(cube, 4); // 第 3 个面是 +Y（顶面）
        check("3 顶面选区 = 2 个三角形", top.length == 2);
        MeshData ex = EditMesh.extrude(cube, top, 0.5f);
        check("3 挤出后顶点数 = 12", ex.vertexCount() == 12);
        check("3 挤出后三角形数 = 20", ex.triangleCount() == 20);
        check("3 挤出后封闭：每条无向边恰好出现 2 次", allEdgesPaired(ex));

        // 契约要求保留的三角形按原顺序排在前面（跳过顶面 4、5）
        int[] kept = { 0, 1, 2, 3, 6, 7, 8, 9, 10, 11 };
        boolean keptOk = ex.triangleCount() >= kept.length;
        for (int i = 0; keptOk && i < kept.length; i++) {
            for (int k = 0; k < 3; k++) {
                if (ex.tri[i * 3 + k] != cube.tri[kept[i] * 3 + k]) keptOk = false;
            }
        }
        check("3 保留的三角形保持原顺序", keptOk);

        float v0 = volume(cube);
        float v1 = volume(ex);
        near("3 原立方体体积 ≈ 1", v0, 1f, 1e-4f);
        check("3 挤出后体积 > 0（外表面绕序没反）", v1 > 0f);
        near("3 挤出后体积 ≈ 原体积 + 0.5", v1, v0 + 0.5f, 1e-3f);
    }

    /* ------------------------------------------------------------ 第 4 组 */

    private static void testExtrudeTop() {
        MeshData cube = makeCube();
        int[] top = EditMesh.connectedCoplanar(cube, 4);
        MeshData ex = EditMesh.extrude(cube, top, 0.5f);
        // 契约：新顶面索引 = [原三角形数 - 区域长度, 原三角形数) = [12 - 2, 12) = { 10, 11 }
        int firstNew = cube.triangleCount() - top.length;
        check("4 新顶面起始索引 = 12 - 2 = 10", firstNew == 10);
        int[] newTop = { firstNew, firstNew + 1 };
        Vec3 n = EditMesh.faceNormal(ex, newTop);
        near3("4 新顶面法线 ≈ (0,1,0)", n, 0f, 1f, 0f, 1e-4f);

        boolean yOk = true;
        for (int i = 0; i < newTop.length; i++) {
            for (int k = 0; k < 3; k++) {
                Vec3 v = ex.vertex(ex.tri[newTop[i] * 3 + k] & 0xFFFF);
                if (Math.abs(v.y - 1f) > 1e-4f) yOk = false;
            }
        }
        check("4 新顶面顶点 y ≈ 1.0（半高 0.5 + 挤出 0.5）", yOk);

        boolean windingOk = true;
        for (int i = 0; i < newTop.length; i++) {
            Vec3 tn = triNormal(ex, newTop[i]);
            if (tn.y < 0.999f) windingOk = false;
        }
        check("4 新顶面三角形绕序朝 +Y", windingOk);
        check("4 挤出体体积大于原体积", volume(ex) > volume(cube));

        // 侧面（+X）也验一下：绕序公式对任意朝向的面都成立，侧壁不能只有顶面才对
        int[] side = EditMesh.connectedCoplanar(cube, 0);
        MeshData sideEx = EditMesh.extrude(cube, side, 0.5f);
        check("4 侧面挤出后同样封闭", allEdgesPaired(sideEx));
        int sideStart = cube.triangleCount() - side.length;
        Vec3 sideN = EditMesh.faceNormal(sideEx, new int[] { sideStart, sideStart + 1 });
        near3("4 侧面挤出新顶面法线 ≈ (1,0,0)", sideN, 1f, 0f, 0f, 1e-4f);
        near("4 侧面挤出体积 ≈ 1.5", volume(sideEx), 1.5f, 1e-3f);
    }

    /* ------------------------------------------------------------ 第 5 组 */

    private static void testLathe() {
        // 杯子：首尾半径都是 0，轮廓上去再绕回来（空心截面）
        float[] cupR = { 0f, 0.38f, 0.42f, 0.42f, 0.38f, 0.36f, 0.36f, 0f };
        float[] cupH = { 0f, 0f, 0.06f, 0.52f, 0.55f, 0.52f, 0.08f, 0.10f };
        MeshData cup = EditMesh.lathe(cupR, cupH, 24);
        check("5 杯子网格非空", cup.vertexCount() > 0 && cup.triangleCount() > 0);
        check("5 杯子封闭：每条无向边恰好出现 2 次", allEdgesPaired(cup));
        float[] cb = cup.bounds();
        near("5 杯子 minY = 0", cb[1], 0f, 1e-4f);
        near("5 杯子 maxY = 0.55", cb[4], 0.55f, 1e-4f);
        near("5 杯子 maxX = 0.42", cb[3], 0.42f, 1e-4f);
        near("5 杯子 maxZ = 0.42", cb[5], 0.42f, 1e-4f);
        near("5 杯子 minX = -0.42", cb[0], -0.42f, 1e-4f);
        near("5 杯子 minZ = -0.42", cb[2], -0.42f, 1e-4f);
        float cupVol = volume(cup);
        check("5 杯子体积为正（说明绕序朝外）", cupVol > 0f);
        check("5 杯子体积量级合理（0.05 ~ 0.2）", cupVol > 0.05f && cupVol < 0.2f);

        // 圆柱式：首尾半径都 > 0，必须有上下盖且封闭
        MeshData cyl = EditMesh.lathe(new float[] { 0.4f, 0.4f }, new float[] { 0f, 1f }, 16);
        check("5 圆柱封闭：每条无向边恰好出现 2 次", allEdgesPaired(cyl));
        boolean hasDown = false;
        boolean hasUp = false;
        for (int t = 0; t < cyl.triangleCount(); t++) {
            Vec3 n = triNormal(cyl, t);
            if (n.y < -0.99f) hasDown = true;
            if (n.y > 0.99f) hasUp = true;
        }
        check("5 圆柱有朝下的底盖", hasDown);
        check("5 圆柱有朝上的顶盖", hasUp);
        float[] yb = cyl.bounds();
        near("5 圆柱高度范围 minY = 0", yb[1], 0f, 1e-4f);
        near("5 圆柱高度范围 maxY = 1", yb[4], 1f, 1e-4f);
        near("5 圆柱半径 = 0.4", yb[3], 0.4f, 1e-4f);
        // 16 棱柱体积 = n/2 * r^2 * sin(2*pi/n) * h
        float expected = (float) (8.0 * 0.4 * 0.4 * Math.sin(2.0 * Math.PI / 16.0));
        near("5 圆柱体积 ≈ 16 棱柱体积", volume(cyl), expected, 0.002f);
    }

    /* ------------------------------------------------------------ 第 6 组 */

    private static void testInterleave() {
        MeshData cube = makeCube();
        float[] data = EditMesh.interleave(cube);
        check("6 交错数组长度 = 12*3*6", data.length == 12 * 3 * 6);
        boolean posOk = true;
        boolean normalOk = true;
        boolean unitOk = true;
        for (int t = 0; t < cube.triangleCount(); t++) {
            Vec3 faceN = triNormal(cube, t);
            for (int k = 0; k < 3; k++) {
                Vec3 p = cube.vertex(cube.tri[t * 3 + k] & 0xFFFF);
                int o = (t * 3 + k) * 6;
                if (Math.abs(data[o] - p.x) > 1e-6f
                        || Math.abs(data[o + 1] - p.y) > 1e-6f
                        || Math.abs(data[o + 2] - p.z) > 1e-6f) posOk = false;
                float nx = data[o + 3];
                float ny = data[o + 4];
                float nz = data[o + 5];
                if (Math.abs(nx - faceN.x) > 1e-4f
                        || Math.abs(ny - faceN.y) > 1e-4f
                        || Math.abs(nz - faceN.z) > 1e-4f) normalOk = false;
                float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
                if (Math.abs(len - 1f) > 1e-4f) unitOk = false;
            }
        }
        check("6 顶点位置与网格一致", posOk);
        check("6 顶点法线等于所在三角形的面法线", normalOk);
        check("6 法线是单位向量", unitOk);

        // 单个三角形：法线应该就是 cross(b-a, c-a) 的方向
        MeshData one = new MeshData(
                new float[] { 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f },
                new short[] { 0, 1, 2 });
        float[] oneData = EditMesh.interleave(one);
        near3("6 单三角形法线 = (0,0,1)",
                new Vec3(oneData[3], oneData[4], oneData[5]), 0f, 0f, 1f, 1e-5f);

        // 退化三角形：法线兜底 (0,1,0)，不能出现 NaN
        MeshData deg = new MeshData(
                new float[] { 0f, 0f, 0f, 1f, 0f, 0f, 2f, 0f, 0f },
                new short[] { 0, 1, 2 });
        float[] degData = EditMesh.interleave(deg);
        near3("6 退化三角形法线兜底 = (0,1,0)",
                new Vec3(degData[3], degData[4], degData[5]), 0f, 1f, 0f, 1e-5f);
    }

    /* ------------------------------------------------------------ 第 7 组 */

    private static void testPick() {
        MeshData cube = makeCube();
        Mat4 identity = new Mat4();

        // 从正上方往下射，应该命中顶面
        Picking.Ray down = new Picking.Ray(new Vec3(0f, 5f, 0f), new Vec3(0f, -1f, 0f));
        int hit = MeshPick.pickFace(cube, identity, down);
        check("7 从正上方命中立方体", hit >= 0);
        Vec3 hitN = hit >= 0 ? triNormal(cube, hit) : Vec3.zero();
        check("7 命中的三角形法线 y > 0（命中顶面）", hitN.y > 0.99f);

        Picking.Ray miss = new Picking.Ray(new Vec3(10f, 5f, 10f), new Vec3(0f, -1f, 0f));
        check("7 射线打偏返回 -1", MeshPick.pickFace(cube, identity, miss) == -1);

        // 模型矩阵必须参与：物体平移到 y=2，射线也抬高 2 才该命中
        Mat4 lifted = Mat4.translation(new Vec3(0f, 2f, 0f));
        int hitLifted = MeshPick.pickFace(cube, lifted,
                new Picking.Ray(new Vec3(0f, 7f, 0f), new Vec3(0f, -1f, 0f)));
        check("7 平移后的物体也能命中（说明射线做了 invert）", hitLifted >= 0);

        Vec3 w = MeshPick.worldVertex(cube, lifted, 0);
        Vec3 expectedW = cube.vertex(0).add(new Vec3(0f, 2f, 0f));
        check("7 worldVertex = 模型矩阵 * 局部顶点", w.sub(expectedW).length() < 1e-5f);

        // 屏幕顶点拾取：按 EditorView 同一套投影算出像素位置，再点回去
        int vw = 800;
        int vh = 600;
        Mat4 vp = Mat4.perspective(60f, (float) vw / (float) vh, 0.1f, 100f)
                .mul(Mat4.lookAt(new Vec3(0f, 0f, 5f), new Vec3(0f, 0f, 0f), Vec3.up()));
        int vi = 7;
        float[] s = project(vp.mul(identity), MeshPick.worldVertex(cube, identity, vi), vw, vh);
        check("7 目标顶点的屏幕坐标有效", s != null);
        int pickV = s == null ? -1 : MeshPick.pickVertex(cube, vp, identity, vw, vh, s[0], s[1], 20f);
        check("7 屏幕拾取命中 7 号顶点", pickV == vi);
        int pickNear = s == null ? -1 : MeshPick.pickVertex(cube, vp, identity, vw, vh, s[0] + 10f, s[1], 20f);
        check("7 偏 10 像素仍在容差内命中 7 号顶点", pickNear == vi);
        int pickFar = s == null ? -1 : MeshPick.pickVertex(cube, vp, identity, vw, vh, s[0] + 300f, s[1], 12f);
        check("7 偏 300 像素超出容差返回 -1", pickFar == -1);
    }

    /* ------------------------------------------------------------ 第 8 组 */

    private static void testDegenerate() {
        MeshData empty = MeshData.empty();

        try {
            MeshData r = EditMesh.extrude(empty, new int[0], 0.3f);
            check("8 extrude(空网格, 空区域) 不抛异常并返回空网格",
                    r != null && r.vertexCount() == 0 && r.triangleCount() == 0);
        } catch (Throwable t) {
            failGroup("8 extrude(空网格, 空区域)", t);
        }
        try {
            int[] r = EditMesh.connectedCoplanar(empty, 0);
            check("8 connectedCoplanar(空网格, 0) 返回空数组", r != null && r.length == 0);
        } catch (Throwable t) {
            failGroup("8 connectedCoplanar(空网格, 0)", t);
        }
        try {
            MeshData r = EditMesh.lathe(new float[0], new float[0], 12);
            check("8 lathe(空轮廓) 返回空网格",
                    r != null && r.vertexCount() == 0 && r.triangleCount() == 0);
        } catch (Throwable t) {
            failGroup("8 lathe(空轮廓)", t);
        }
        try {
            int r = MeshPick.pickVertex(empty, new Mat4(), new Mat4(), 0, 0, 0f, 0f, 10f);
            check("8 pickVertex(空网格, viewW=0) 返回 -1", r == -1);
        } catch (Throwable t) {
            failGroup("8 pickVertex(空网格, viewW=0)", t);
        }

        // 再补几条同类型的退化输入
        MeshData cube = makeCube();
        int[] top = EditMesh.connectedCoplanar(cube, 4);
        check("8 extrude 距离为 0 时原样返回", EditMesh.extrude(cube, top, 0f) == cube);
        near3("8 faceNormal(空区域) = (0,1,0)",
                EditMesh.faceNormal(cube, new int[0]), 0f, 1f, 0f, 1e-6f);
        check("8 connectedCoplanar(越界编号) 返回空数组",
                EditMesh.connectedCoplanar(cube, 999).length == 0);
        check("8 pickFace(空网格) 返回 -1", MeshPick.pickFace(empty, new Mat4(),
                new Picking.Ray(new Vec3(0f, 5f, 0f), new Vec3(0f, -1f, 0f))) == -1);
        check("8 interleave(空网格) 长度为 0", EditMesh.interleave(empty).length == 0);
        check("8 lathe(只有一个点) 返回空网格", EditMesh.lathe(new float[] { 0.5f }, new float[] { 0f }, 12).vertexCount() == 0);
        check("8 lathe(segments 越界会夹紧) 返回非空网格",
                EditMesh.lathe(new float[] { 0.5f, 0.3f }, new float[] { 0f, 1f }, 1000).triangleCount() > 0);
    }

    /* ------------------------------------------------------------ 第 9 组（补充） */

    private static void testMoveVertices() {
        MeshData cube = makeCube();
        Vec3 before = cube.vertex(0);
        MeshData moved = EditMesh.moveVertices(cube, new int[] { 0 }, new Vec3(0f, 0.25f, 0f));
        near("9 选中顶点被抬高 0.25", moved.vertex(0).y, before.y + 0.25f, 1e-6f);
        near("9 原快照没被改（不可变）", cube.vertex(0).y, before.y, 1e-6f);
        check("9 三角形数不变", moved.triangleCount() == cube.triangleCount());
        check("9 越界索引原样返回", EditMesh.moveVertices(cube, new int[] { 999 }, new Vec3(0f, 1f, 0f)) == cube);
        check("9 空数组原样返回", EditMesh.moveVertices(cube, new int[0], new Vec3(0f, 1f, 0f)) == cube);
        MeshData emptyMoved = EditMesh.moveVertices(MeshData.empty(), new int[] { 0 }, new Vec3(0f, 1f, 0f));
        check("9 空网格原样返回", emptyMoved.vertexCount() == 0);
    }

    /* ------------------------------------------------------------ 测试工具 */

    /** 用与 Mesh.cube(1f) 相同的数据焊出立方体。 */
    private static MeshData makeCube() {
        return EditMesh.weld(CUBE_VERTS, CUBE_INDICES, new Vec3(1f, 1f, 1f));
    }

    private static boolean contains(int[] arr, int v) {
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] == v) return true;
        }
        return false;
    }

    /** 单位面法线：normalize(cross(b-a, c-a))，和契约定义一致。 */
    private static Vec3 triNormal(MeshData m, int t) {
        int o = t * 3;
        Vec3 a = m.vertex(m.tri[o] & 0xFFFF);
        Vec3 b = m.vertex(m.tri[o + 1] & 0xFFFF);
        Vec3 c = m.vertex(m.tri[o + 2] & 0xFFFF);
        return b.sub(a).cross(c.sub(a)).normalize();
    }

    /** 有向体积：sum(dot(a, cross(b,c)))/6，闭合且绕序朝外时为正，且等于实际体积。 */
    private static float volume(MeshData m) {
        double sum = 0.0;
        for (int t = 0; t < m.triangleCount(); t++) {
            int o = t * 3;
            Vec3 a = m.vertex(m.tri[o] & 0xFFFF);
            Vec3 b = m.vertex(m.tri[o + 1] & 0xFFFF);
            Vec3 c = m.vertex(m.tri[o + 2] & 0xFFFF);
            sum += a.dot(b.cross(c)) / 6.0;
        }
        return (float) sum;
    }

    /** 封闭（水密）判据：每条无向边恰好被两个三角形使用。 */
    private static boolean allEdgesPaired(MeshData m) {
        HashMap<Long, Integer> use = new HashMap<Long, Integer>();
        for (int t = 0; t < m.triangleCount(); t++) {
            int o = t * 3;
            int a = m.tri[o] & 0xFFFF;
            int b = m.tri[o + 1] & 0xFFFF;
            int c = m.tri[o + 2] & 0xFFFF;
            addEdge(use, a, b);
            addEdge(use, b, c);
            addEdge(use, c, a);
        }
        if (use.isEmpty()) return false;
        for (Integer count : use.values()) {
            if (count.intValue() != 2) return false;
        }
        return true;
    }

    private static void addEdge(HashMap<Long, Integer> use, int a, int b) {
        int lo = a < b ? a : b;
        int hi = a < b ? b : a;
        Long key = Long.valueOf(((long) lo << 32) | (hi & 0xFFFFFFFFL));
        Integer count = use.get(key);
        use.put(key, Integer.valueOf(count == null ? 1 : count.intValue() + 1));
    }

    /** 与 EditorView.project 同一套投影：clip = mvp * p，再除 w 得 NDC，再翻成屏幕像素。 */
    private static float[] project(Mat4 mvp, Vec3 p, int w, int h) {
        float[] a = mvp.m;
        float cx = a[0] * p.x + a[4] * p.y + a[8] * p.z + a[12];
        float cy = a[1] * p.x + a[5] * p.y + a[9] * p.z + a[13];
        float cw = a[3] * p.x + a[7] * p.y + a[11] * p.z + a[15];
        if (Math.abs(cw) < 1e-6f) return null;
        float ndcX = cx / cw;
        float ndcY = cy / cw;
        return new float[] {
                (ndcX * 0.5f + 0.5f) * w,
                (1f - (ndcY * 0.5f + 0.5f)) * h,
        };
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

    private static void near3(String what, Vec3 v, float ex, float ey, float ez, float tol) {
        boolean ok = Math.abs(v.x - ex) <= tol
                && Math.abs(v.y - ey) <= tol
                && Math.abs(v.z - ez) <= tol;
        if (ok) {
            passed++;
            System.out.println("PASS  " + what);
        } else {
            failed++;
            System.out.println("FAIL  " + what + "（实际 " + v + "，期望 (" + ex + ", " + ey + ", " + ez + ")）");
        }
    }

    private static void failGroup(String what, Throwable t) {
        failed++;
        System.out.println("FAIL  " + what + " 抛异常: " + t);
        t.printStackTrace(System.out);
    }
}
