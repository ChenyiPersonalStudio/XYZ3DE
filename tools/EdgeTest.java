import cn.cyps.xyz3d.editor.EdgeEdit;
import cn.cyps.xyz3d.editor.MeshPick;
import cn.cyps.xyz3d.engine.Mat4;
import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;

import java.util.HashMap;
import java.util.HashSet;

/**
 * EdgeEdit / MeshPick.pickEdge 的纯 JVM 测试。
 *
 * 边表、删面、焊接都是纯数学，不依赖 android，所以能在桌面上直接跑断言，
 * 不用装 APK 靠肉眼试。逐条打印 PASS/FAIL，末尾打印合计，有失败就 exit(1)。
 *
 * 覆盖 5 组：边表、删三角形、合并顶点、全局焊接、屏幕边拾取。
 */
public final class EdgeTest {

    /** 8 顶点 / 12 三角形的封闭立方体（边长 1，中心在原点，绕序朝外）。 */
    private static final float[] CUBE_POS = {
            -0.5f, -0.5f, -0.5f, // 0
             0.5f, -0.5f, -0.5f, // 1
             0.5f,  0.5f, -0.5f, // 2
            -0.5f,  0.5f, -0.5f, // 3
            -0.5f, -0.5f,  0.5f, // 4
             0.5f, -0.5f,  0.5f, // 5
             0.5f,  0.5f,  0.5f, // 6
            -0.5f,  0.5f,  0.5f, // 7
    };

    /** 每面 2 个三角形：-Z/+Z/-X/+X/-Y/+Y 各占 2 个，共 12 个。 */
    private static final short[] CUBE_TRI = {
            0, 3, 2, 0, 2, 1, // -Z
            4, 5, 6, 4, 6, 7, // +Z
            0, 4, 7, 0, 7, 3, // -X
            1, 2, 6, 1, 6, 5, // +X
            0, 1, 5, 0, 5, 4, // -Y
            3, 7, 6, 3, 6, 2, // +Y
    };

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · edge-tools 测试 ==");
        try {
            testEdges();
        } catch (Throwable t) {
            failGroup("第 1 组 边表", t);
        }
        try {
            testDeleteTriangles();
        } catch (Throwable t) {
            failGroup("第 2 组 deleteTriangles", t);
        }
        try {
            testMergeVertices();
        } catch (Throwable t) {
            failGroup("第 3 组 mergeVertices", t);
        }
        try {
            testWeldAll();
        } catch (Throwable t) {
            failGroup("第 4 组 weldAll", t);
        }
        try {
            testPickEdge();
        } catch (Throwable t) {
            failGroup("第 5 组 pickEdge", t);
        }
        System.out.println();
        System.out.println("PASS " + passed + " / FAIL " + failed);
        if (failed > 0) System.exit(1);
    }

    /* ------------------------------------------------------------ 第 1 组 */

    private static void testEdges() {
        MeshData cube = makeCube();
        int[] e = EdgeEdit.edges(cube);
        check("1 立方体边表 18 条", e.length / 2 == 18, "len=" + (e.length / 2));
        check("1 边表长度为偶数", e.length % 2 == 0);

        boolean endpointsOk = true;
        HashSet<String> distinct = new HashSet<String>();
        HashSet<Integer> distinctInts = new HashSet<Integer>();
        for (int i = 0; i < e.length / 2; i++) {
            int a = e[i * 2];
            int b = e[i * 2 + 1];
            if (a < 0 || a >= cube.vertexCount() || b < 0 || b >= cube.vertexCount()) endpointsOk = false;
            if (a == b) endpointsOk = false;
            int lo = a < b ? a : b;
            int hi = a < b ? b : a;
            distinct.add(lo + "-" + hi);
            distinctInts.add(Integer.valueOf(lo * 100 + hi));
        }
        check("1 每条边两个端点不同且在范围内", endpointsOk);
        check("1 没有重复边", distinct.size() == 18, "distinct=" + distinct.size());

        int[] e2 = EdgeEdit.edges(cube);
        check("1 两次调用边表顺序一致", arraysEqual(e, e2));

        int[] v0 = EdgeEdit.edgeVerts(cube, 0);
        check("1 edgeVerts(0) 与边表一致", v0 != null && v0.length == 2 && v0[0] == e[0] && v0[1] == e[1]);
        int[] v17 = EdgeEdit.edgeVerts(cube, 17);
        check("1 edgeVerts(17) 与边表一致", v17 != null && v17[0] == e[34] && v17[1] == e[35]);
        check("1 edgeVerts(-1) 返回 null", EdgeEdit.edgeVerts(cube, -1) == null);
        check("1 edgeVerts(18) 返回 null", EdgeEdit.edgeVerts(cube, 18) == null);
        check("1 edgeVerts(null 网格) 返回 null", EdgeEdit.edgeVerts(null, 0) == null);

        check("1 空网格边表为空", EdgeEdit.edges(MeshData.empty()).length == 0);
        check("1 null 网格边表为空", EdgeEdit.edges(null).length == 0);

        MeshData one = new MeshData(
                new float[] { 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f },
                new short[] { 0, 1, 2 });
        check("1 单个三角形 3 条边", EdgeEdit.edges(one).length / 2 == 3);

        MeshData bad = new MeshData(
                new float[] { 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f },
                new short[] { 0, 1, 5 });
        check("1 索引越界的坏三角形不产生边", EdgeEdit.edges(bad).length == 0);
    }

    /* ------------------------------------------------------------ 第 2 组 */

    private static void testDeleteTriangles() {
        MeshData cube = makeCube();
        MeshData cut = EdgeEdit.deleteTriangles(cube, new int[] { 0, 1 });

        check("2 删一个面（2 个三角形）后 10 个三角形", cut.triangleCount() == 10,
                "tri=" + cut.triangleCount());
        check("2 删一个面后仍 8 个顶点（没有孤立顶点）", cut.vertexCount() == 8,
                "vert=" + cut.vertexCount());
        check("2 删面不改原网格", cube.triangleCount() == 12 && cube.vertexCount() == 8);
        check("2 删面后索引全部有效", indicesValid(cut));
        check("2 删面后没有退化三角形", noDegenerate(cut));
        check("2 删面后边数 17（该面的对角线消失）", EdgeEdit.edges(cut).length / 2 == 17,
                "edges=" + (EdgeEdit.edges(cut).length / 2));

        MeshData one = EdgeEdit.deleteTriangles(cube, new int[] { 5 });
        check("2 删 1 个三角形后 11 个三角形", one.triangleCount() == 11);
        check("2 删 1 个三角形后仍 8 个顶点", one.vertexCount() == 8);

        int[] all = new int[12];
        for (int i = 0; i < 12; i++) all[i] = i;
        MeshData gone = EdgeEdit.deleteTriangles(cube, all);
        check("2 全删后是空网格", gone.triangleCount() == 0 && gone.vertexCount() == 0);

        MeshData noop = EdgeEdit.deleteTriangles(cube, new int[] { -1, 12, 999 });
        check("2 越界编号被忽略（三角形数不变）", noop.triangleCount() == 12);
        check("2 越界编号被忽略（顶点数不变）", noop.vertexCount() == 8);
        check("2 越界编号被忽略（三角形内容不变）", arraysEqual(noop.tri, cube.tri));

        MeshData nullTris = EdgeEdit.deleteTriangles(cube, null);
        check("2 tris=null 时只做顶点压紧", nullTris.triangleCount() == 12 && nullTris.vertexCount() == 8);

        // 多挂一个没人用的顶点：删面之后它应该跟着没
        float[] pos9 = new float[27];
        System.arraycopy(CUBE_POS, 0, pos9, 0, CUBE_POS.length);
        pos9[24] = 0f;
        pos9[25] = 2f;
        pos9[26] = 0f;
        MeshData cube9 = new MeshData(pos9, CUBE_TRI);
        check("2 带孤立顶点的网格 9 个顶点", cube9.vertexCount() == 9);
        MeshData cut9 = EdgeEdit.deleteTriangles(cube9, new int[] { 0, 1 });
        check("2 删面后孤立顶点被清掉", cut9.vertexCount() == 8, "vert=" + cut9.vertexCount());
        check("2 删面后三角形数 10", cut9.triangleCount() == 10);

        check("2 deleteTriangles(null) 返回空网格",
                EdgeEdit.deleteTriangles(null, new int[] { 0 }).triangleCount() == 0);
        check("2 deleteTriangles(空网格) 返回空网格",
                EdgeEdit.deleteTriangles(MeshData.empty(), new int[] { 0 }).triangleCount() == 0);
    }

    /* ------------------------------------------------------------ 第 3 组 */

    private static void testMergeVertices() {
        MeshData cube = makeCube();

        // 0 和 6 是空间对角，不共享三角形：合并后三角形数不变
        MeshData m = EdgeEdit.mergeVertices(cube, new int[] { 0, 6 });
        check("3 合并两个顶点后顶点数 -1", m.vertexCount() == 7, "vert=" + m.vertexCount());
        check("3 合并对角顶点三角形数不变", m.triangleCount() == 12);
        check("3 合并后索引全部有效", indicesValid(m));
        check("3 合并后没有退化三角形", noDegenerate(m));
        near3("3 合并位置 = 两顶点平均", m.vertex(0), 0f, 0f, 0f, 1e-5f);

        // "索引取第一个"：先给 6 再给 0 时保留的是 6 号槽位（压紧后新编号 5）
        MeshData rev = EdgeEdit.mergeVertices(cube, new int[] { 6, 0 });
        check("3 反过来合并顶点数也是 7", rev.vertexCount() == 7);
        check("3 反过来合并三角形数不变", rev.triangleCount() == 12);
        check("3 反过来合并后索引有效", indicesValid(rev));
        check("3 反过来合并后无退化三角形", noDegenerate(rev));
        near3("3 合并保留数组第一个编号的槽位", rev.vertex(5), 0f, 0f, 0f, 1e-5f);

        // 相邻顶点共享三角形，合并后那些三角形退化成线，应该被丢掉
        MeshData adj = EdgeEdit.mergeVertices(cube, new int[] { 0, 1 });
        int expected = 12 - trisContainingBoth(cube, 0, 1);
        check("3 合并相邻顶点后顶点数 -1", adj.vertexCount() == 7, "vert=" + adj.vertexCount());
        check("3 合并相邻顶点后退化三角形被丢", adj.triangleCount() == expected,
                "tri=" + adj.triangleCount() + " 期望 " + expected);
        check("3 合并相邻顶点后索引有效", indicesValid(adj));
        check("3 合并相邻顶点后无退化三角形", noDegenerate(adj));

        check("3 只给 1 个顶点时不变", EdgeEdit.mergeVertices(cube, new int[] { 2 }).vertexCount() == 8);
        check("3 重复编号去重后仍合并",
                EdgeEdit.mergeVertices(cube, new int[] { 0, 6, 0, 6 }).vertexCount() == 7);
        check("3 空编号数组时不变", EdgeEdit.mergeVertices(cube, new int[0]).vertexCount() == 8);
        check("3 null 编号数组时不变", EdgeEdit.mergeVertices(cube, null).vertexCount() == 8);
        check("3 越界编号过滤后不变",
                EdgeEdit.mergeVertices(cube, new int[] { -1, 999 }).vertexCount() == 8);
        check("3 合并不改原网格", cube.vertexCount() == 8 && cube.triangleCount() == 12);
        check("3 空网格不抛异常", EdgeEdit.mergeVertices(MeshData.empty(), new int[] { 0, 1 }).vertexCount() == 0);
        check("3 null 网格返回空网格", EdgeEdit.mergeVertices(null, new int[] { 0, 1 }).vertexCount() == 0);
    }

    /* ------------------------------------------------------------ 第 4 组 */

    private static void testWeldAll() {
        MeshData cube = makeCube();
        MeshData w = EdgeEdit.weldAll(cube);
        check("4 焊接闭合立方体顶点数不变", w.vertexCount() == 8, "vert=" + w.vertexCount());
        check("4 焊接闭合立方体三角形数不变", w.triangleCount() == 12);
        check("4 焊接后仍封闭流形", allEdgesPaired(w));
        check("4 焊接不改原网格", cube.vertexCount() == 8 && cube.triangleCount() == 12);

        // 展开成"每个三角形独立顶点"的立方体（36 顶点 / 12 三角形），焊完应回到 8/12 且封闭
        MeshData unwelded = makeUnweldedCube();
        check("4 未焊接立方体 36 个顶点", unwelded.vertexCount() == 36, "vert=" + unwelded.vertexCount());
        check("4 未焊接立方体 12 个三角形", unwelded.triangleCount() == 12);
        MeshData wu = EdgeEdit.weldAll(unwelded);
        check("4 未焊接立方体焊回 8 个顶点", wu.vertexCount() == 8, "vert=" + wu.vertexCount());
        check("4 未焊接立方体焊回 12 个三角形", wu.triangleCount() == 12, "tri=" + wu.triangleCount());
        check("4 未焊接立方体焊接后封闭流形", allEdgesPaired(wu));

        // 两套完全重合的面：顶点焊成 8 个，面还是两套（共 24 个）
        MeshData dup = makeDuplicatedCube(0f);
        check("4 顶点翻倍的立方体是 16 个顶点", dup.vertexCount() == 16);
        check("4 顶点翻倍的立方体是 24 个三角形", dup.triangleCount() == 24);
        MeshData wd = EdgeEdit.weldAll(dup);
        check("4 重合的两套面焊成 8 个顶点", wd.vertexCount() == 8, "vert=" + wd.vertexCount());
        check("4 重合的两套面保留 24 个三角形", wd.triangleCount() == 24,
                "tri=" + wd.triangleCount());

        MeshData nearDup = makeDuplicatedCube(5e-5f);
        check("4 偏移 5e-5（< 1e-4）也焊成 8 个", EdgeEdit.weldAll(nearDup).vertexCount() == 8,
                "vert=" + EdgeEdit.weldAll(nearDup).vertexCount());

        MeshData farDup = makeDuplicatedCube(2e-4f);
        check("4 偏移 2e-4（> 1e-4）不焊接", EdgeEdit.weldAll(farDup).vertexCount() == 16,
                "vert=" + EdgeEdit.weldAll(farDup).vertexCount());

        // 两个近点合成一个：位置取平均
        MeshData pair = new MeshData(
                new float[] { 0f, 0f, 0f, 4e-5f, 0f, 0f, 0f, 1f, 0f, 1f, 0f, 0f },
                new short[] { 0, 2, 3, 1, 2, 3 });
        MeshData wp = EdgeEdit.weldAll(pair);
        check("4 两个近点焊成一个（3 个顶点）", wp.vertexCount() == 3, "vert=" + wp.vertexCount());
        check("4 焊接位置取组内平均", Math.abs(wp.pos[0] - 2e-5f) < 1e-7f,
                "x=" + wp.pos[0]);

        // 退化三角形（两个编号相同）在焊接时被丢掉
        short[] tri13 = new short[CUBE_TRI.length + 3];
        System.arraycopy(CUBE_TRI, 0, tri13, 0, CUBE_TRI.length);
        tri13[CUBE_TRI.length] = 0;
        tri13[CUBE_TRI.length + 1] = 0;
        tri13[CUBE_TRI.length + 2] = 1;
        MeshData withDeg = new MeshData(CUBE_POS, tri13);
        check("4 退化三角形焊后丢掉", EdgeEdit.weldAll(withDeg).triangleCount() == 12,
                "tri=" + EdgeEdit.weldAll(withDeg).triangleCount());

        check("4 weldAll(null) 不抛异常", EdgeEdit.weldAll(null).vertexCount() == 0);
        check("4 weldAll(空网格) 不抛异常", EdgeEdit.weldAll(MeshData.empty()).vertexCount() == 0);
    }

    /* ------------------------------------------------------------ 第 5 组 */

    private static void testPickEdge() {
        MeshData cube = makeCube();
        int vw = 800;
        int vh = 600;
        // 故意用偏一点的相机：正对着看时有些边的投影会几乎重合成一条线，测不出"最近边"
        Mat4 vp = Mat4.perspective(60f, (float) vw / (float) vh, 0.1f, 100f)
                .mul(Mat4.lookAt(new Vec3(3f, 2f, 4.5f), new Vec3(0f, 0f, 0f), Vec3.up()));
        Mat4 identity = new Mat4();
        int[] e = EdgeEdit.edges(cube);

        int[][] pairs = new int[][] { { 0, 1 }, { 4, 5 }, { 0, 4 }, { 2, 6 } };
        for (int p = 0; p < pairs.length; p++) {
            int ei = edgeIndex(e, pairs[p][0], pairs[p][1]);
            check("5 边表里找得到边 (" + pairs[p][0] + "," + pairs[p][1] + ")", ei >= 0);
            float[] mid = ei >= 0 ? projectedMid(cube, vp, identity, e, ei, vw, vh) : null;
            check("5 边 (" + pairs[p][0] + "," + pairs[p][1] + ") 中点屏幕坐标有效", mid != null);
            int hit = mid == null ? -1
                    : MeshPick.pickEdge(cube, vp, identity, vw, vh, mid[0], mid[1], 4f);
            check("5 点该边中点像素命中该边", hit == ei, "hit=" + hit + " 期望 " + ei);
        }

        // 带模型矩阵（平移）也要命中
        Mat4 model = Mat4.translation(new Vec3(0.25f, 0f, 0f));
        int ei01 = edgeIndex(e, 0, 1);
        float[] mid01 = projectedMidModel(cube, vp, model, 0, 1, vw, vh);
        int hitModel = mid01 == null ? -1
                : MeshPick.pickEdge(cube, vp, model, vw, vh, mid01[0], mid01[1], 4f);
        check("5 带平移模型矩阵仍命中该边", hitModel == ei01, "hit=" + hitModel + " 期望 " + ei01);

        // 容差边界：沿边的垂直方向偏 10 像素，容差 4 不中、容差 12 中
        float[] off10 = perpendicularOffset(cube, vp, identity, 0, 1, vw, vh, 10f);
        int offFar = off10 == null ? -2
                : MeshPick.pickEdge(cube, vp, identity, vw, vh, off10[0], off10[1], 4f);
        check("5 垂直偏 10 像素超出 4 像素容差返回 -1", offFar == -1, "hit=" + offFar);
        float[] off8 = perpendicularOffset(cube, vp, identity, 0, 1, vw, vh, 8f);
        int offNear = off8 == null ? -2
                : MeshPick.pickEdge(cube, vp, identity, vw, vh, off8[0], off8[1], 12f);
        check("5 垂直偏 8 像素在 12 像素容差内命中", offNear == ei01, "hit=" + offNear + " 期望 " + ei01);

        // 离所有边都很远的地方返回 -1
        check("5 屏幕角落返回 -1",
                MeshPick.pickEdge(cube, vp, identity, vw, vh, 5f, 5f, 10f) == -1);
        check("5 屏幕另一角返回 -1",
                MeshPick.pickEdge(cube, vp, identity, vw, vh, 795f, 595f, 10f) == -1);

        check("5 空网格返回 -1",
                MeshPick.pickEdge(MeshData.empty(), vp, identity, vw, vh, 400f, 300f, 10f) == -1);
        check("5 viewW=0 返回 -1",
                MeshPick.pickEdge(cube, vp, identity, 0, 0, 400f, 300f, 10f) == -1);
        check("5 viewProj=null 返回 -1",
                MeshPick.pickEdge(cube, null, identity, vw, vh, 400f, 300f, 10f) == -1);
        check("5 model=null 返回 -1",
                MeshPick.pickEdge(cube, vp, null, vw, vh, 400f, 300f, 10f) == -1);
    }

    /* ------------------------------------------------------------ 测试工具 */

    /** 8 顶点 / 12 三角形的封闭立方体快照。 */
    private static MeshData makeCube() {
        float[] pos = new float[CUBE_POS.length];
        System.arraycopy(CUBE_POS, 0, pos, 0, CUBE_POS.length);
        short[] tri = new short[CUBE_TRI.length];
        System.arraycopy(CUBE_TRI, 0, tri, 0, CUBE_TRI.length);
        return new MeshData(pos, tri);
    }

    /** 每个顶点复制一份（可带 X 偏移）的立方体：16 顶点 / 24 三角形，用来测全局焊接。 */
    private static MeshData makeDuplicatedCube(float offsetX) {
        float[] pos = new float[16 * 3];
        for (int i = 0; i < 8; i++) {
            pos[i * 3] = CUBE_POS[i * 3];
            pos[i * 3 + 1] = CUBE_POS[i * 3 + 1];
            pos[i * 3 + 2] = CUBE_POS[i * 3 + 2];
            pos[(8 + i) * 3] = CUBE_POS[i * 3] + offsetX;
            pos[(8 + i) * 3 + 1] = CUBE_POS[i * 3 + 1];
            pos[(8 + i) * 3 + 2] = CUBE_POS[i * 3 + 2];
        }
        short[] tri = new short[72];
        for (int t = 0; t < 12; t++) {
            for (int k = 0; k < 3; k++) {
                tri[t * 3 + k] = CUBE_TRI[t * 3 + k];
                tri[36 + t * 3 + k] = (short) (CUBE_TRI[t * 3 + k] + 8);
            }
        }
        return new MeshData(pos, tri);
    }

    /** 每个三角形用自己的 3 个独立顶点（36 顶点 / 12 三角形），模拟从 GPU 网格焊接回来的场景。 */
    private static MeshData makeUnweldedCube() {
        float[] pos = new float[36 * 3];
        short[] tri = new short[36];
        for (int i = 0; i < 36; i++) {
            int corner = CUBE_TRI[i] & 0xFFFF;
            pos[i * 3] = CUBE_POS[corner * 3];
            pos[i * 3 + 1] = CUBE_POS[corner * 3 + 1];
            pos[i * 3 + 2] = CUBE_POS[corner * 3 + 2];
            tri[i] = (short) i;
        }
        return new MeshData(pos, tri);
    }

    /** 与 EditorView.project 同一套投影：clip = mvp * p，除 w 得 NDC，再翻成屏幕像素。 */
    private static float[] project(Mat4 mvp, Vec3 p, int w, int h) {
        float[] a = mvp.m;
        float cx = a[0] * p.x + a[4] * p.y + a[8] * p.z + a[12];
        float cy = a[1] * p.x + a[5] * p.y + a[9] * p.z + a[13];
        float cw = a[3] * p.x + a[7] * p.y + a[11] * p.z + a[15];
        if (cw < 1e-6f) return null;
        float ndcX = cx / cw;
        float ndcY = cy / cw;
        return new float[] {
                (ndcX * 0.5f + 0.5f) * w,
                (1f - (ndcY * 0.5f + 0.5f)) * h,
        };
    }

    /** 边两端的屏幕中点像素；任一端点投影失败返回 null。 */
    private static float[] projectedMid(MeshData m, Mat4 viewProj, Mat4 model, int[] e,
                                        int edgeIndex, int vw, int vh) {
        Mat4 mvp = viewProj.mul(model);
        int ia = e[edgeIndex * 2];
        int ib = e[edgeIndex * 2 + 1];
        float[] pa = project(mvp, m.vertex(ia), vw, vh);
        float[] pb = project(mvp, m.vertex(ib), vw, vh);
        if (pa == null || pb == null) return null;
        return new float[] { (pa[0] + pb[0]) * 0.5f, (pa[1] + pb[1]) * 0.5f };
    }

    /** 边中点沿它的垂直方向偏移 dist 像素后的屏幕点（dist 正负决定往哪边偏）。 */
    private static float[] perpendicularOffset(MeshData m, Mat4 viewProj, Mat4 model,
                                               int a, int b, int vw, int vh, float dist) {
        Mat4 mvp = viewProj.mul(model);
        float[] pa = project(mvp, m.vertex(a), vw, vh);
        float[] pb = project(mvp, m.vertex(b), vw, vh);
        if (pa == null || pb == null) return null;
        float mx = (pa[0] + pb[0]) * 0.5f;
        float my = (pa[1] + pb[1]) * 0.5f;
        float dx = pb[0] - pa[0];
        float dy = pb[1] - pa[1];
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len < 1e-6f) return null;
        // 屏幕上的垂直方向是 (-dy, dx)，单位化后偏移
        return new float[] { mx - dy / len * dist, my + dx / len * dist };
    }

    /** 指定两个顶点之间那条边的屏幕中点像素（按顶点编号投影，不查边表）。 */
    private static float[] projectedMidModel(MeshData m, Mat4 viewProj, Mat4 model,
                                             int a, int b, int vw, int vh) {
        Mat4 mvp = viewProj.mul(model);
        float[] pa = project(mvp, m.vertex(a), vw, vh);
        float[] pb = project(mvp, m.vertex(b), vw, vh);
        if (pa == null || pb == null) return null;
        return new float[] { (pa[0] + pb[0]) * 0.5f, (pa[1] + pb[1]) * 0.5f };
    }

    /** 在边表里找端点对 (a,b) 的边索引，找不到返回 -1。 */
    private static int edgeIndex(int[] e, int a, int b) {
        for (int i = 0; i < e.length / 2; i++) {
            int u = e[i * 2];
            int v = e[i * 2 + 1];
            if ((u == a && v == b) || (u == b && v == a)) return i;
        }
        return -1;
    }

    /** 三角形索引是否全部在范围内且三个顶点互不相同。 */
    private static boolean indicesValid(MeshData m) {
        int vc = m.vertexCount();
        for (int t = 0; t < m.triangleCount(); t++) {
            int a = m.tri[t * 3] & 0xFFFF;
            int b = m.tri[t * 3 + 1] & 0xFFFF;
            int c = m.tri[t * 3 + 2] & 0xFFFF;
            if (a >= vc || b >= vc || c >= vc) return false;
        }
        return true;
    }

    /** 是否存在某个三角形三个顶点里有重复编号（退化）。 */
    private static boolean noDegenerate(MeshData m) {
        for (int t = 0; t < m.triangleCount(); t++) {
            int a = m.tri[t * 3] & 0xFFFF;
            int b = m.tri[t * 3 + 1] & 0xFFFF;
            int c = m.tri[t * 3 + 2] & 0xFFFF;
            if (a == b || b == c || a == c) return false;
        }
        return true;
    }

    /** 同时用了 a、b 两个顶点的三角形个数。 */
    private static int trisContainingBoth(MeshData m, int a, int b) {
        int n = 0;
        for (int t = 0; t < m.triangleCount(); t++) {
            boolean hasA = false;
            boolean hasB = false;
            for (int k = 0; k < 3; k++) {
                int v = m.tri[t * 3 + k] & 0xFFFF;
                if (v == a) hasA = true;
                if (v == b) hasB = true;
            }
            if (hasA && hasB) n++;
        }
        return n;
    }

    /** 封闭（水密）判据：每条无向边恰好被两个三角形使用。 */
    private static boolean allEdgesPaired(MeshData m) {
        HashMap<Long, Integer> use = new HashMap<Long, Integer>();
        for (int t = 0; t < m.triangleCount(); t++) {
            int a = m.tri[t * 3] & 0xFFFF;
            int b = m.tri[t * 3 + 1] & 0xFFFF;
            int c = m.tri[t * 3 + 2] & 0xFFFF;
            addEdgeUse(use, a, b);
            addEdgeUse(use, b, c);
            addEdgeUse(use, c, a);
        }
        if (use.isEmpty()) return false;
        for (Integer count : use.values()) {
            if (count.intValue() != 2) return false;
        }
        return true;
    }

    private static void addEdgeUse(HashMap<Long, Integer> use, int a, int b) {
        int lo = a < b ? a : b;
        int hi = a < b ? b : a;
        Long key = Long.valueOf(((long) lo << 32) | (hi & 0xFFFFFFFFL));
        Integer old = use.get(key);
        use.put(key, Integer.valueOf(old == null ? 1 : old.intValue() + 1));
    }

    private static boolean arraysEqual(int[] a, int[] b) {
        if (a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) return false;
        }
        return true;
    }

    private static boolean arraysEqual(short[] a, short[] b) {
        if (a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) return false;
        }
        return true;
    }

    private static void check(String what, boolean ok) {
        check(what, ok, "");
    }

    private static void check(String what, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("PASS  " + what);
        } else {
            failed++;
            System.out.println("FAIL  " + what + " [" + detail + "]");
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
            System.out.println("FAIL  " + what + "（实际 " + v + "）");
        }
    }

    private static void failGroup(String group, Throwable t) {
        failed++;
        System.out.println("FAIL  " + group + " 抛异常: " + t);
        t.printStackTrace();
    }
}
