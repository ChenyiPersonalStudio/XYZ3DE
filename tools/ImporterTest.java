import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.io.ModelImporter;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;

/**
 * ModelImporter / Json 的纯 JVM 测试。
 *
 * 为什么要有它：导入是最容易被"奇形怪状的真文件"打爆的地方（OBJ 索引写法、
 * glTF 的 accessor 偏移、节点矩阵、压缩扩展……）。io 包不依赖 android，
 * 所以能在桌面上用合成数据真跑，不用每次都装 APK 拿真文件试。
 *
 * 契约要求 8 组，另加第 9 组补充（多节点实例化 / TRS 与 matrix 等价），
 * 逐条打印 PASS/FAIL，末尾打合计，有失败 exit(1)。
 * 合成 GLB 的做法：手工拼文件头 + JSON 块 + BIN 块，和真实导出器的字节布局一致。
 */
public final class ImporterTest {

    private static final Charset UTF8 = Charset.forName("UTF-8");

    /** 第 1 组：8 个 v + 6 个四边形面（绕序朝外）的立方体。 */
    private static final String CUBE_OBJ =
            "# 立方体（8 顶点 / 6 个四边形面，绕序朝外）\n"
          + "v 0 0 0\n"
          + "v 1 0 0\n"
          + "v 1 1 0\n"
          + "v 0 1 0\n"
          + "v 0 0 1\n"
          + "v 1 0 1\n"
          + "v 1 1 1\n"
          + "v 0 1 1\n"
          + "f 5 6 7 8\n"
          + "f 1 4 3 2\n"
          + "f 2 3 7 6\n"
          + "f 1 5 8 4\n"
          + "f 4 8 7 3\n"
          + "f 1 2 6 5\n";

    /** 第 2 组共用的三个顶点。 */
    private static final String TRI_VERTICES = "v 0 0 0\nv 1 0 0\nv 0 1 0\n";

    /** 第 4 组：带 indices 的最小 GLB（POSITION float32 ×3 + indices u16 ×3）。 */
    private static final String TRI_GLTF_INDICES =
            "{\"asset\":{\"version\":\"2.0\"},"
          + "\"scene\":0,"
          + "\"scenes\":[{\"nodes\":[0]}],"
          + "\"nodes\":[{\"mesh\":0}],"
          + "\"meshes\":[{\"primitives\":[{\"attributes\":{\"POSITION\":0},\"indices\":1}]}],"
          + "\"accessors\":["
          + "{\"bufferView\":0,\"componentType\":5126,\"count\":3,\"type\":\"VEC3\"},"
          + "{\"bufferView\":1,\"componentType\":5123,\"count\":3,\"type\":\"SCALAR\"}],"
          + "\"bufferViews\":["
          + "{\"buffer\":0,\"byteOffset\":0,\"byteLength\":36},"
          + "{\"buffer\":0,\"byteOffset\":36,\"byteLength\":6}],"
          + "\"buffers\":[{\"byteLength\":42}]}";

    /** 第 4 组：没有 indices 的 GLB，顶点按 0,1,2 顺序拼三角形。 */
    private static final String TRI_GLTF_NO_INDICES =
            "{\"asset\":{\"version\":\"2.0\"},"
          + "\"scene\":0,"
          + "\"scenes\":[{\"nodes\":[0]}],"
          + "\"nodes\":[{\"mesh\":0}],"
          + "\"meshes\":[{\"primitives\":[{\"attributes\":{\"POSITION\":0}}]}],"
          + "\"accessors\":[{\"bufferView\":0,\"componentType\":5126,\"count\":3,\"type\":\"VEC3\"}],"
          + "\"bufferViews\":[{\"buffer\":0,\"byteOffset\":0,\"byteLength\":36}],"
          + "\"buffers\":[{\"byteLength\":36}]}";

    /** 第 6 组：extensionsRequired 里带 Draco 压缩。 */
    private static final String DRACO_GLTF =
            "{\"asset\":{\"version\":\"2.0\"},"
          + "\"extensionsRequired\":[\"KHR_draco_mesh_compression\"]}";

    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · 模型导入测试 ==");
        try {
            testObjCube();
        } catch (Throwable t) {
            failGroup("第 1 组 OBJ 立方体", t);
        }
        try {
            testObjIndexForms();
        } catch (Throwable t) {
            failGroup("第 2 组 OBJ 索引写法", t);
        }
        try {
            testObjErrors();
        } catch (Throwable t) {
            failGroup("第 3 组 OBJ 错误输入", t);
        }
        try {
            testGlbTriangle();
        } catch (Throwable t) {
            failGroup("第 4 组 GLB 单三角形", t);
        }
        try {
            testGlbNodeMatrix();
        } catch (Throwable t) {
            failGroup("第 5 组 GLB 节点矩阵", t);
        }
        try {
            testGlbDraco();
        } catch (Throwable t) {
            failGroup("第 6 组 GLB Draco", t);
        }
        try {
            testLimits();
        } catch (Throwable t) {
            failGroup("第 7 组 超上限", t);
        }
        try {
            testDegenerate();
        } catch (Throwable t) {
            failGroup("第 8 组 退化输入", t);
        }
        try {
            testNodesAndTrs();
        } catch (Throwable t) {
            failGroup("第 9 组 多节点与 TRS", t);
        }
        try {
            testObjUv();
        } catch (Throwable t) {
            failGroup("第 10 组 OBJ UV（vt）", t);
        }
        try {
            testGlbUv();
        } catch (Throwable t) {
            failGroup("第 11 组 GLB TEXCOORD_0", t);
        }
        try {
            testProgress();
        } catch (Throwable t) {
            failGroup("第 12 组 导入进度", t);
        }
        System.out.println();
        System.out.println("PASS " + passed + " / FAIL " + failed);
        if (failed > 0) System.exit(1);
    }

    /* ------------------------------------------------------------ 第 1 组 */

    private static void testObjCube() {
        MeshData cube = importObjText(CUBE_OBJ, "cube.obj");
        check("1 焊接后顶点数 = 8", cube.vertexCount() == 8);
        check("1 四边形三角化后三角形数 = 12", cube.triangleCount() == 12);
        check("1 封闭：每条无向边恰好出现 2 次", allEdgesPaired(cube));

        float[] b = cube.bounds();
        near("1 最大边 = 1.5", maxEdge(b), 1.5f, 1e-4f);
        near("1 minY = 0", b[1], 0f, 1e-5f);
        near("1 X 中心 = 0", (b[0] + b[3]) * 0.5f, 0f, 1e-5f);
        near("1 Z 中心 = 0", (b[2] + b[5]) * 0.5f, 0f, 1e-5f);
        // 立方体三个方向原本等长，归一化后应该都是 1.5
        near("1 X 边长 = 1.5", b[3] - b[0], 1.5f, 1e-4f);
        near("1 Y 边长 = 1.5", b[4] - b[1], 1.5f, 1e-4f);
        near("1 Z 边长 = 1.5", b[5] - b[2], 1.5f, 1e-4f);
    }

    /* ------------------------------------------------------------ 第 2 组 */

    private static void testObjIndexForms() {
        MeshData slash = importObjText(TRI_VERTICES + "f 1/1/1 2/2/2 3/3/3\n", "slash.obj");
        check("2 f 1/1/1 2/2/2 3/3/3 解析出 1 个三角形",
                slash.triangleCount() == 1 && slash.vertexCount() == 3);

        MeshData doubleSlash = importObjText(TRI_VERTICES + "f 1//1 2//2 3//3\n", "dslash.obj");
        check("2 f 1//1 2//2 3//3 解析出 1 个三角形",
                doubleSlash.triangleCount() == 1 && doubleSlash.vertexCount() == 3);

        MeshData negative = importObjText(TRI_VERTICES + "f -3 -2 -1\n", "negative.obj");
        check("2 负数索引 f -3 -2 -1 解析出 1 个三角形",
                negative.triangleCount() == 1 && negative.vertexCount() == 3);
        near("2 负数索引换算正确（最大边 = 1.5）", maxEdge(negative.bounds()), 1.5f, 1e-4f);

        MeshData quad = importObjText(
                "v 0 0 0\nv 1 0 0\nv 1 1 0\nv 0 1 0\nf 1 2 3 4\n", "quad.obj");
        check("2 四边形面三角化成 2 个三角形", quad.triangleCount() == 2);
        check("2 四边形焊接后 4 个顶点", quad.vertexCount() == 4);
    }

    /* ------------------------------------------------------------ 第 3 组 */

    private static void testObjErrors() {
        String msgEmpty = expectIae("3 空字节", new byte[0], "empty.obj");
        check("3 空字节的错误消息带中文原因", hasChinese(msgEmpty));

        String msgNoFace = expectIae("3 没有面数据",
                utf8("v 0 0 0\nv 1 0 0\nv 0 1 0\n"), "noface.obj");
        check("3 没有面数据的消息提到没有面", msgNoFace != null && msgNoFace.contains("没有面"));

        String msgGltf = expectIae("3 .gltf 扩展名", utf8("{\"asset\":{}}"), "a.gltf");
        check("3 .gltf 的消息提到 .gltf", msgGltf != null && msgGltf.contains(".gltf"));

        String msgUnknown = expectIae("3 不认识的格式", utf8("这是随便一段文字，不是模型\n"), "a.txt");
        check("3 不认识的格式消息带中文", hasChinese(msgUnknown));

        String msgBadIndex = expectIae("3 面索引越界",
                utf8("v 0 0 0\nv 1 0 0\nv 0 1 0\nf 1 2 9\n"), "badindex.obj");
        check("3 索引越界的消息带中文", hasChinese(msgBadIndex));
    }

    /* ------------------------------------------------------------ 第 4 组 */

    private static void testGlbTriangle() {
        float[] p = { 0f, 0f, 0f, 2f, 0f, 0f, 0f, 2f, 0f };
        byte[] glb = buildGlb(TRI_GLTF_INDICES, triangleBin(p));
        MeshData m = ModelImporter.importBytes(glb, "tri.glb");
        check("4 GLB 单三角形 → 3 个顶点", m.vertexCount() == 3);
        check("4 GLB 单三角形 → 1 个三角形", m.triangleCount() == 1);

        float[] b = m.bounds();
        near("4 GLB 归一化后最大边 = 1.5", maxEdge(b), 1.5f, 1e-4f);
        near("4 GLB 归一化后 minY = 0", b[1], 0f, 1e-5f);
        near("4 GLB 归一化后 X 中心 = 0", (b[0] + b[3]) * 0.5f, 0f, 1e-5f);
        near("4 GLB 归一化后 Z 中心 = 0", (b[2] + b[5]) * 0.5f, 0f, 1e-5f);

        // indices 是可选字段：没有就按 0,1,2... 顺序拼
        byte[] noIndices = buildGlb(TRI_GLTF_NO_INDICES, positionsBin(p));
        MeshData seq = ModelImporter.importBytes(noIndices, "seq.glb");
        check("4 没有 indices 的 GLB 也能解析出 1 个三角形", seq.triangleCount() == 1);
    }

    /* ------------------------------------------------------------ 第 5 组 */

    private static void testGlbNodeMatrix() {
        float[] p = { 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f };
        MeshData plain = ModelImporter.importBytes(
                buildGlb(triangleGltfJson(""), triangleBin(p)), "plain.glb");

        // 列主序：X 缩放 3 倍 + X 平移 10
        String matrix = "\"matrix\":[3,0,0,0,0,1,0,0,0,0,1,0,10,0,0,1],";
        MeshData moved = ModelImporter.importBytes(
                buildGlb(triangleGltfJson(matrix), triangleBin(p)), "matrix.glb");

        check("5 带矩阵的 GLB 仍解析出 1 个三角形", moved.triangleCount() == 1);
        float[] bp = plain.bounds();
        float[] bm = moved.bounds();
        near("5 不带矩阵时 Y 边长 = 1.5", bp[4] - bp[1], 1.5f, 1e-4f);
        // 归一化会消掉纯平移，但消不掉非均匀缩放：X 放大 3 倍后 Y 只剩 0.5
        near("5 带 matrix（X 缩放 3）时 Y 边长 = 0.5", bm[4] - bm[1], 0.5f, 1e-4f);
        near("5 带 matrix 时 X 边长 = 1.5（最大边归一化）", bm[3] - bm[0], 1.5f, 1e-4f);
        check("5 带矩阵与不带矩阵的顶点坐标确实不同", !samePositions(plain, moved));
    }

    /* ------------------------------------------------------------ 第 6 组 */

    private static void testGlbDraco() {
        String msg = expectIae("6 Draco 压缩", buildGlb(DRACO_GLTF, null), "draco.glb");
        check("6 Draco 的错误消息带中文", hasChinese(msg));
        check("6 Draco 的错误消息提到 Draco", msg != null && msg.contains("Draco"));
    }

    /* ------------------------------------------------------------ 第 7 组 */

    private static void testLimits() {
        // 契约测试 7 要求"构造 50001 个顶点的 OBJ 报错"。顶点上限是 60000，50001 本身没超，
        // 所以同时给足 40001 个面把面数上限压爆 —— 两条上限都覆盖到，消息里带实际数量。
        String msgFaces = expectIae("7 50001 顶点 + 40001 面的 OBJ",
                utf8(bigObj(50001, 40001)), "big.obj");
        check("7 超面数上限的消息带实际面数 40001", msgFaces != null && msgFaces.contains("40001"));
        check("7 超面数上限的消息带中文", hasChinese(msgFaces));

        String msgVertices = expectIae("7 60001 个顶点的 OBJ",
                utf8(bigObj(60001, 1)), "big2.obj");
        check("7 超顶点上限的消息带实际顶点数 60001", msgVertices != null && msgVertices.contains("60001"));
        check("7 超顶点上限的消息带中文", hasChinese(msgVertices));
    }

    /* ------------------------------------------------------------ 第 8 组 */

    private static void testDegenerate() {
        // 三点共线：weld 只合并同位置顶点，这种零面积面得靠导入器自己过滤
        String msgCollinear = expectIae("8 三点共线的三角形",
                utf8("v 0 0 0\nv 1 0 0\nv 2 0 0\nf 1 2 3\n"), "collinear.obj");
        check("8 共线时错误消息 = 模型里没有有效三角形",
                "模型里没有有效三角形".equals(msgCollinear));

        // 面里两个索引相同：weld 会丢，最后同样落到"没有有效三角形"
        String msgDuplicate = expectIae("8 顶点索引重复的三角形",
                utf8("v 0 0 0\nv 1 0 0\nv 0 1 0\nf 1 1 2\n"), "dup.obj");
        check("8 重复索引时错误消息 = 模型里没有有效三角形",
                "模型里没有有效三角形".equals(msgDuplicate));

        // 多余的 v 行不参与归一化（也不能把模型撑得缩成一小点）
        MeshData m = importObjText(
                "v 0 0 0\nv 1 0 0\nv 0 1 0\nv 100 100 100\nf 1 2 3\n", "unused.obj");
        check("8 无用顶点被删掉（只剩 3 个顶点）", m.vertexCount() == 3);
        near("8 无用顶点不影响归一化（最大边 = 1.5）", maxEdge(m.bounds()), 1.5f, 1e-4f);
    }

    /* ------------------------------------------------ 第 9 组（补充覆盖） */

    /**
     * 补充覆盖：多节点（同一个 mesh 实例化两次）的索引偏移，以及 TRS 与 matrix 的等价性。
     * 这两条是真实导出文件最常见的结构，漏了不一定立刻报错，但会悄悄少画或错位。
     */
    private static void testNodesAndTrs() {
        float[] p = { 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f };

        // 两个节点复用同一个 mesh：第二个节点的索引要整体加偏移，否则两个三角形会叠在一起
        String nodeB = "\"matrix\":[1,0,0,0,0,1,0,0,0,0,1,0,5,0,0,1],";
        MeshData instanced = ModelImporter.importBytes(
                buildGlb(twoNodeGltfJson("", nodeB), triangleBin(p)), "instanced.glb");
        check("9 两个节点实例化同一 mesh → 6 个顶点", instanced.vertexCount() == 6);
        check("9 两个节点实例化同一 mesh → 2 个三角形", instanced.triangleCount() == 2);
        float[] bi = instanced.bounds();
        near("9 实例化后 X 方向铺开（最大边 = 1.5）", bi[3] - bi[0], 1.5f, 1e-4f);
        near("9 实例化后 Y 方向被压到 0.25", bi[4] - bi[1], 0.25f, 1e-4f);

        // TRS（translation + scale）应该和等价的 matrix 得到同一个网格
        String trs = "\"translation\":[5,0,0],\"scale\":[2,1,1],";
        String matrix = "\"matrix\":[2,0,0,0,0,1,0,0,0,0,1,0,5,0,0,1],";
        MeshData trsMesh = ModelImporter.importBytes(
                buildGlb(triangleGltfJson(trs), triangleBin(p)), "trs.glb");
        MeshData matrixMesh = ModelImporter.importBytes(
                buildGlb(triangleGltfJson(matrix), triangleBin(p)), "matrix2.glb");
        check("9 TRS 与等价 matrix 的结果一致（误差 < 1e-4）",
                nearPositions(trsMesh, matrixMesh, 1e-4f));

        // 绕 Z 转 90 度：四元数写法应该和旋转矩阵写法一致
        String quaternion = "\"rotation\":[0,0,0.70710678,0.70710678],";
        String rotationMatrix = "\"matrix\":[0,1,0,0,-1,0,0,0,0,0,1,0,0,0,0,1],";
        MeshData quatMesh = ModelImporter.importBytes(
                buildGlb(triangleGltfJson(quaternion), triangleBin(p)), "quat.glb");
        MeshData rotMesh = ModelImporter.importBytes(
                buildGlb(triangleGltfJson(rotationMatrix), triangleBin(p)), "rotmatrix.glb");
        check("9 四元数旋转与旋转矩阵的结果一致（误差 < 1e-4）",
                nearPositions(quatMesh, rotMesh, 1e-4f));
    }

    /* ------------------------------------------------ 第 10 组（v0.13 UV：OBJ vt） */

    private static void testObjUv() {
        // 没有 vt 的旧 OBJ：uv 必须为 null，旧行为完全不变（含只写 vt 索引却没有 vt 行的旧文件）
        MeshData cube = importObjText(CUBE_OBJ, "cube.obj");
        check("10 没有 vt 的 OBJ uv = null（hasUv=false）", !cube.hasUv() && cube.uv == null);
        MeshData slash = importObjText(TRI_VERTICES + "f 1/1/1 2/2/2 3/3/3\n", "slash.obj");
        check("10 没有 vt 行时 f v/vt/vn 仍按旧行为忽略 vt",
                slash.triangleCount() == 1 && !slash.hasUv());

        // 正索引 + v'=1-v 约定 + 可选 w 忽略
        String obj = "v 0 0 0\nv 1 0 0\nv 0 1 0\n"
                + "vt 0.25 0.75\nvt 1 0.5 0.9\nvt 0 1\n"
                + "f 1/1/1 2/2/1 3/3/1\n";
        MeshData m = importObjText(obj, "uv.obj");
        check("10 OBJ vt 解析出 1 个三角形且有 UV", m.triangleCount() == 1 && m.hasUv());
        check("10 uv 长度 = tri.length * 2", m.uv != null && m.uv.length == m.tri.length * 2);
        if (m.uv != null && m.uv.length == 6) {
            near("10 vt1 u=0.25", m.uv[0], 0.25f, 1e-6f);
            near("10 vt1 v'=1-0.75=0.25（左上原点）", m.uv[1], 0.25f, 1e-6f);
            near("10 vt2 u=1（忽略可选 w）", m.uv[2], 1f, 1e-6f);
            near("10 vt2 v'=1-0.5=0.5", m.uv[3], 0.5f, 1e-6f);
            near("10 vt3 u=0", m.uv[4], 0f, 1e-6f);
            near("10 vt3 v'=1-1=0", m.uv[5], 0f, 1e-6f);
        }

        // 负 vt 索引：相对当前已读 vt 数；-1 是最后一个 vt
        String neg = "v 0 0 0\nv 1 0 0\nv 0 1 0\n"
                + "vt 0 0\nvt 1 0\nvt 0 1\n"
                + "f -3/-3 -2/-2 -1/-1\n";
        MeshData nm = importObjText(neg, "negvt.obj");
        check("10 负 vt 索引解析成功且有 UV", nm.triangleCount() == 1 && nm.hasUv()
                && nm.uv != null && nm.uv.length == 6);
        if (nm.uv != null && nm.uv.length == 6) {
            // vt1(0,0)→(0,1)；vt2(1,0)→(1,1)；vt3(0,1)→(0,0)
            near("10 负 vt -3 → vt1 u", nm.uv[0], 0f, 1e-6f);
            near("10 负 vt -3 → vt1 v'", nm.uv[1], 1f, 1e-6f);
            near("10 负 vt -2 → vt2 u", nm.uv[2], 1f, 1e-6f);
            near("10 负 vt -2 → vt2 v'", nm.uv[3], 1f, 1e-6f);
            near("10 负 vt -1 → vt3 u", nm.uv[4], 0f, 1e-6f);
            near("10 负 vt -1 → vt3 v'", nm.uv[5], 0f, 1e-6f);
        }

        // 正 vt 索引允许引用后面才出现的 vt（解析结束后统一校验取用）
        String forward = "v 0 0 0\nv 1 0 0\nv 0 1 0\n"
                + "f 1/1 2/1 3/1\n"
                + "vt 0.5 0.25\n";
        MeshData fm = importObjText(forward, "forward.obj");
        check("10 正 vt 后向引用也能解析", fm.triangleCount() == 1 && fm.hasUv()
                && fm.uv != null && fm.uv.length == 6);
        if (fm.uv != null && fm.uv.length == 6) {
            near("10 后向引用 vt1 u", fm.uv[0], 0.5f, 1e-6f);
            near("10 后向引用 vt1 v'=0.75", fm.uv[1], 0.75f, 1e-6f);
            near("10 后向引用第 3 个角 u", fm.uv[4], 0.5f, 1e-6f);
        }

        // 混合无 vt 的角：模型有 vt 时缺 vt 的角填 (0,0)；f v/vt（无 vn）也支持
        String mixed = "v 0 0 0\nv 1 0 0\nv 0 1 0\n"
                + "vt 0.25 0.5\n"
                + "f 1//1 2 3/1\n";
        MeshData mm = importObjText(mixed, "mixedvt.obj");
        check("10 混合无 vt 角的模型有 UV", mm.triangleCount() == 1 && mm.hasUv()
                && mm.uv != null && mm.uv.length == 6);
        if (mm.uv != null && mm.uv.length == 6) {
            near("10 缺 vt 角 1 填 (0,0) u", mm.uv[0], 0f, 1e-6f);
            near("10 缺 vt 角 1 填 (0,0) v", mm.uv[1], 0f, 1e-6f);
            near("10 缺 vt 角 2 填 (0,0) u", mm.uv[2], 0f, 1e-6f);
            near("10 缺 vt 角 2 填 (0,0) v", mm.uv[3], 0f, 1e-6f);
            near("10 有 vt 的角 3 u", mm.uv[4], 0.25f, 1e-6f);
            near("10 有 vt 的角 3 v'=0.5", mm.uv[5], 0.5f, 1e-6f);
        }

        // weld 合并重复位置 → 丢退化面；dropZeroArea 丢共线零面积面；每角 uv 跟着三角形一起留/丢
        String chain = "v 0 0 0\nv 1 0 0\nv 0 1 0\nv 1 1 0\nv 0 0 0\nv 2 0 0\n"
                + "vt 0 1\nvt 1 1\nvt 0 0\nvt 1 0\nvt 0.5 0.5\n"
                + "f 1/1 2/2 3/3\n"   // 保留：uv (0,0) (1,0) (0,1)
                + "f 2/2 4/4 3/3\n"   // 保留：uv (1,0) (1,1) (0,1)
                + "f 1/1 5/5 2/2\n"   // 位置 1 与 5 相同 → weld 丢
                + "f 1/1 2/2 6/4\n";  // (0,0,0)(1,0,0)(2,0,0) 共线 → dropZeroArea 丢
        MeshData cm = importObjText(chain, "chain.obj");
        check("10 weld 丢重复点退化面、dropZeroArea 丢共线面：剩 2 个三角形",
                cm.triangleCount() == 2);
        check("10 清理后顶点数 = 4（无用顶点一并删掉）", cm.vertexCount() == 4);
        check("10 清理后 uv 长度仍 = tri.length * 2", cm.uv != null && cm.uv.length == cm.tri.length * 2);
        if (cm.uv != null && cm.uv.length == 12) {
            float[] expected = { 0f, 0f, 1f, 0f, 0f, 1f, 1f, 0f, 1f, 1f, 0f, 1f };
            boolean same = true;
            for (int i = 0; i < expected.length; i++) {
                if (Math.abs(cm.uv[i] - expected[i]) > 1e-6f) same = false;
            }
            check("10 清理后每角 uv 与留下的三角形一一对应", same);
        }

        // 错误路径：全部带行号的中文原因
        String msgPos = expectIae("10 无效 vt 正索引",
                utf8("v 0 0 0\nv 1 0 0\nv 0 1 0\nvt 0 0\nf 1/1 2/2 3/1\n"), "badvt.obj");
        check("10 无效 vt 正索引报错带行号与中文原因", msgPos != null
                && msgPos.contains("第 5 行") && msgPos.contains("纹理") && msgPos.contains("不存在"));

        String msgNeg = expectIae("10 无效 vt 负索引",
                utf8("v 0 0 0\nv 1 0 0\nv 0 1 0\nvt 0 0\nf 1/-2 2/-1 3/-1\n"), "badvtneg.obj");
        check("10 无效 vt 负索引报错带行号与中文原因", msgNeg != null
                && msgNeg.contains("第 5 行") && msgNeg.contains("纹理") && msgNeg.contains("不存在"));

        String msgZero = expectIae("10 vt 索引为 0",
                utf8("v 0 0 0\nv 1 0 0\nv 0 1 0\nvt 0 0\nf 1/0 2/1 3/1\n"), "vt0.obj");
        check("10 vt 索引 0 报错带行号", msgZero != null
                && msgZero.contains("第 5 行") && msgZero.contains("纹理"));

        String msgNan = expectIae("10 vt 索引不是数字",
                utf8("v 0 0 0\nv 1 0 0\nv 0 1 0\nvt 0 0\nf 1/x 2/1 3/1\n"), "vtbadnum.obj");
        check("10 vt 索引非数字报错带行号", msgNan != null
                && msgNan.contains("第 5 行") && msgNan.contains("不是数字"));

        String msgShort = expectIae("10 vt 只有 u 没有 v",
                utf8("v 0 0 0\nv 1 0 0\nv 0 1 0\nvt 0.5\nf 1 2 3\n"), "vtshort.obj");
        check("10 vt 不完整报错带行号", msgShort != null
                && msgShort.contains("第 4 行") && msgShort.contains("纹理"));
    }

    /* ------------------------------------------------ 第 11 组（v0.13 UV：GLB TEXCOORD_0） */

    private static void testGlbUv() {
        MeshData plain = ModelImporter.importBytes(
                buildGlb(TRI_GLTF_INDICES, triangleBin(new float[] { 0f, 0f, 0f, 2f, 0f, 0f, 0f, 2f, 0f })),
                "plain.glb");
        check("11 没有 TEXCOORD_0 的 GLB uv = null", !plain.hasUv() && plain.uv == null);

        // F32：glTF 已是左上原点，导入原样用（不再做 1-v 翻转）
        MeshData f32 = ModelImporter.importBytes(buildGlbWithUv(5126, false,
                uvF32(0.1f, 0.9f, 0.2f, 0.8f, 0.3f, 0.7f), new int[] { 0, 1, 2 }), "uvf32.glb");
        check("11 GLB TEXCOORD_0(F32) 导入有 UV", f32.triangleCount() == 1 && f32.hasUv()
                && f32.uv != null && f32.uv.length == 6);
        if (f32.uv != null && f32.uv.length == 6) {
            near("11 F32 u0=0.1 原样", f32.uv[0], 0.1f, 1e-6f);
            near("11 F32 v0=0.9 原样（不翻转）", f32.uv[1], 0.9f, 1e-6f);
            near("11 F32 u1=0.2", f32.uv[2], 0.2f, 1e-6f);
            near("11 F32 v1=0.8", f32.uv[3], 0.8f, 1e-6f);
            near("11 F32 u2=0.3", f32.uv[4], 0.3f, 1e-6f);
            near("11 F32 v2=0.7", f32.uv[5], 0.7f, 1e-6f);
        }

        // 索引乱序：按展开后的顶点取 uv，uv 跟着角走
        MeshData reordered = ModelImporter.importBytes(buildGlbWithUv(5126, false,
                uvF32(0.1f, 0.9f, 0.2f, 0.8f, 0.3f, 0.7f), new int[] { 2, 0, 1 }), "uvorder.glb");
        check("11 索引乱序时 uv 按角重排", reordered.hasUv() && reordered.uv != null
                && reordered.uv.length == 6);
        if (reordered.uv != null && reordered.uv.length == 6) {
            near("11 角 0 取顶点 2 的 u", reordered.uv[0], 0.3f, 1e-6f);
            near("11 角 0 取顶点 2 的 v", reordered.uv[1], 0.7f, 1e-6f);
            near("11 角 1 取顶点 0 的 u", reordered.uv[2], 0.1f, 1e-6f);
            near("11 角 1 取顶点 0 的 v", reordered.uv[3], 0.9f, 1e-6f);
            near("11 角 2 取顶点 1 的 u", reordered.uv[4], 0.2f, 1e-6f);
            near("11 角 2 取顶点 1 的 v", reordered.uv[5], 0.8f, 1e-6f);
        }

        // normalized U8：0..255 → 0..1
        MeshData u8 = ModelImporter.importBytes(buildGlbWithUv(5121, true,
                uvU8(0, 255, 128, 0, 255, 128), new int[] { 0, 1, 2 }), "uvu8.glb");
        check("11 normalized U8 TEXCOORD_0 导入有 UV", u8.hasUv() && u8.uv != null
                && u8.uv.length == 6);
        if (u8.uv != null && u8.uv.length == 6) {
            near("11 U8 (0,255) → u=0", u8.uv[0], 0f, 1e-4f);
            near("11 U8 (0,255) → v=1", u8.uv[1], 1f, 1e-4f);
            near("11 U8 u=128 → 128/255", u8.uv[2], 128f / 255f, 1e-4f);
            near("11 U8 v=0 → 0", u8.uv[3], 0f, 1e-4f);
            near("11 U8 u=255 → 1", u8.uv[4], 1f, 1e-4f);
            near("11 U8 v=128 → 128/255", u8.uv[5], 128f / 255f, 1e-4f);
        }

        // normalized U16：0..65535 → 0..1
        MeshData u16 = ModelImporter.importBytes(buildGlbWithUv(5123, true,
                uvU16(0, 65535, 32768, 0, 65535, 32768), new int[] { 0, 1, 2 }), "uvu16.glb");
        check("11 normalized U16 TEXCOORD_0 导入有 UV", u16.hasUv() && u16.uv != null
                && u16.uv.length == 6);
        if (u16.uv != null && u16.uv.length == 6) {
            near("11 U16 (0,65535) → u=0", u16.uv[0], 0f, 1e-4f);
            near("11 U16 (0,65535) → v=1", u16.uv[1], 1f, 1e-4f);
            near("11 U16 u=32768 → 32768/65535", u16.uv[2], 32768f / 65535f, 1e-4f);
            near("11 U16 u=65535 → 1", u16.uv[4], 1f, 1e-4f);
            near("11 U16 v=32768 → 32768/65535", u16.uv[5], 32768f / 65535f, 1e-4f);
        }

        // U8 没标 normalized：明确报中文错，不静默当 0..255 采出离谱 UV
        String msg = expectIae("11 U8 未标 normalized", buildGlbWithUv(5121, false,
                uvU8(0, 255, 128, 0, 255, 128), new int[] { 0, 1, 2 }), "uvu8bad.glb");
        check("11 未标 normalized 的整数 UV 报中文错", msg != null
                && hasChinese(msg) && msg.contains("normalized"));
    }

    /* ------------------------------------------------ 第 12 组（v0.13 导入进度） */

    private static void testProgress() {
        // ---- OBJ：解析按百分比节流，焊接 0 → 100；每阶段单调不减
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 300; i++) {
            sb.append("v ").append(i).append(" 0 ").append(i % 2).append('\n');
        }
        for (int i = 0; i < 100; i++) {
            sb.append("f 1 2 3\n");
        }
        Recorder rec = new Recorder();
        MeshData m = ModelImporter.importBytes(utf8(sb.toString()), "progress.obj", rec);
        check("12 OBJ 进度回调收到事件", rec.events.size() > 0);
        check("12 OBJ 进度只出现 STAGE_PARSE/STAGE_WELD", onlyKnownStages(rec.events));
        check("12 OBJ 解析阶段进度格式正确且单调不减",
                progressWellFormed(rec.events, ModelImporter.STAGE_PARSE));
        check("12 OBJ 焊接阶段进度格式正确且单调不减",
                progressWellFormed(rec.events, ModelImporter.STAGE_WELD));
        check("12 OBJ 解析进度按整数百分比节流（不重复、最多 101 条）",
                strictlyIncreasingForStage(rec.events, ModelImporter.STAGE_PARSE)
                        && countStage(rec.events, ModelImporter.STAGE_PARSE) <= 101);
        check("12 OBJ 解析进度至少推进了几步（不是只报 0 和 100）",
                countStage(rec.events, ModelImporter.STAGE_PARSE) >= 3);
        int[] firstParse = firstEvent(rec.events, ModelImporter.STAGE_PARSE);
        int[] lastParse = lastEvent(rec.events, ModelImporter.STAGE_PARSE);
        check("12 OBJ 解析进度从 0/100 开始",
                firstParse != null && firstParse[1] == 0 && firstParse[2] == 100);
        check("12 OBJ 解析进度以 100/100 结束",
                lastParse != null && lastParse[1] == 100 && lastParse[2] == 100);
        int[] firstWeld = firstEvent(rec.events, ModelImporter.STAGE_WELD);
        int[] lastWeld = lastEvent(rec.events, ModelImporter.STAGE_WELD);
        check("12 OBJ 焊接进度从 0/100 到 100/100",
                firstWeld != null && firstWeld[1] == 0 && firstWeld[2] == 100
                        && lastWeld != null && lastWeld[1] == 100 && lastWeld[2] == 100);
        check("12 OBJ 导入结果不受进度回调影响（三角形 100）", m.triangleCount() == 100);

        // ---- null 回调：结果与旧签名完全一致、不抛异常
        MeshData plain = ModelImporter.importBytes(utf8(CUBE_OBJ), "cube.obj");
        MeshData withNull = ModelImporter.importBytes(utf8(CUBE_OBJ), "cube.obj", null);
        check("12 null 进度回调不抛异常且结果与旧签名一致", sameMesh(plain, withNull));

        // ---- 抛异常的回调：被隔离，不改变结果
        final int[] calls = new int[] { 0 };
        ModelImporter.Progress boom = new ModelImporter.Progress() {
            @Override
            public void onProgress(int stage, int done, int total) {
                calls[0]++;
                throw new RuntimeException("进度回调故意抛异常");
            }
        };
        MeshData survived = null;
        boolean threw = false;
        try {
            survived = ModelImporter.importBytes(utf8(CUBE_OBJ), "cube.obj", boom);
        } catch (Throwable t) {
            threw = true;
        }
        check("12 进度回调抛异常不会打断导入", !threw && survived != null);
        check("12 回调抛异常时导入结果与无回调完全一致", sameMesh(plain, survived));
        check("12 抛异常的回调确实被调用过", calls[0] > 0);

        // ---- 真正的解析异常不能被进度/回调吞掉：错误信息照旧
        String badObj = "v 0 0 0\nv 1 0 0\nv 0 1 0\nf 1 2 9\n";
        String msg = null;
        try {
            ModelImporter.importBytes(utf8(badObj), "bad.obj", boom);
            check("12 坏 OBJ 仍抛 IllegalArgumentException", false);
        } catch (IllegalArgumentException e) {
            msg = e.getMessage();
        } catch (Throwable t) {
            msg = null;
        }
        check("12 回调抛异常时解析错误照常抛出、消息不变（不吞异常）",
                msg != null && msg.contains("不存在的顶点") && hasChinese(msg));

        // ---- GLB：按三角形推进解析进度，末值 100；焊接 0 → 100
        Recorder grec = new Recorder();
        MeshData gm = ModelImporter.importBytes(repeatedTriangleGlb(10), "progress.glb", grec);
        check("12 GLB 10 个三角形导入成功", gm.triangleCount() == 10);
        check("12 GLB 进度回调收到事件", grec.events.size() > 0);
        check("12 GLB 进度只出现 STAGE_PARSE/STAGE_WELD", onlyKnownStages(grec.events));
        check("12 GLB 解析阶段进度格式正确且单调不减",
                progressWellFormed(grec.events, ModelImporter.STAGE_PARSE));
        check("12 GLB 焊接阶段进度格式正确且单调不减",
                progressWellFormed(grec.events, ModelImporter.STAGE_WELD));
        check("12 GLB 解析进度按三角形推进（不止 0 和 100）",
                countStage(grec.events, ModelImporter.STAGE_PARSE) >= 3);
        int[] gLastParse = lastEvent(grec.events, ModelImporter.STAGE_PARSE);
        int[] gFirstWeld = firstEvent(grec.events, ModelImporter.STAGE_WELD);
        int[] gLastWeld = lastEvent(grec.events, ModelImporter.STAGE_WELD);
        check("12 GLB 解析进度以 100/100 结束",
                gLastParse != null && gLastParse[1] == 100 && gLastParse[2] == 100);
        check("12 GLB 焊接进度从 0/100 到 100/100",
                gFirstWeld != null && gFirstWeld[1] == 0 && gLastWeld != null
                        && gLastWeld[1] == 100 && gLastWeld[2] == 100);
    }

    /* ------------------------------------------------------------ 测试数据构造 */

    /** 用文本拼一个 OBJ：vertexCount 个 v 行 + faceCount 个复用 1/2/3 的三角面。 */
    private static String bigObj(int vertexCount, int faceCount) {
        StringBuilder sb = new StringBuilder(vertexCount * 12 + faceCount * 8);
        for (int i = 0; i < vertexCount; i++) {
            sb.append("v ").append(i).append(" 0 0\n");
        }
        for (int i = 0; i < faceCount; i++) {
            sb.append("f 1 2 3\n");
        }
        return sb.toString();
    }

    /**
     * 拼一个最小 GLB：header + JSON 块 + 可选的 BIN 块。
     * 块长度按 4 字节对齐（JSON 用空格补，BIN 用 0 补），和 glTF 2.0 规范一致。
     */
    private static byte[] buildGlb(String json, byte[] bin) {
        byte[] jsonBytes = utf8(json);
        int jsonLength = align4(jsonBytes.length);
        int binLength = bin == null ? 0 : align4(bin.length);
        int total = 12 + 8 + jsonLength + (bin == null ? 0 : 8 + binLength);
        byte[] out = new byte[total];
        writeIntLE(out, 0, 0x46546C67); // 'glTF'
        writeIntLE(out, 4, 2);          // version 2
        writeIntLE(out, 8, total);      // 文件总长
        int offset = 12;
        writeIntLE(out, offset, jsonLength);
        writeIntLE(out, offset + 4, 0x4E4F534A); // 'JSON'
        offset += 8;
        System.arraycopy(jsonBytes, 0, out, offset, jsonBytes.length);
        for (int i = jsonBytes.length; i < jsonLength; i++) out[offset + i] = 0x20;
        offset += jsonLength;
        if (bin != null) {
            writeIntLE(out, offset, binLength);
            writeIntLE(out, offset + 4, 0x004E4942); // 'BIN\0'
            offset += 8;
            System.arraycopy(bin, 0, out, offset, bin.length);
        }
        return out;
    }

    /** 3 个 float32 顶点（36 字节）+ 3 个 u16 索引（6 字节）。 */
    private static byte[] triangleBin(float[] positions) {
        byte[] bin = new byte[36 + 6];
        writePositions(bin, positions);
        writeShortLE(bin, 36, 0);
        writeShortLE(bin, 38, 1);
        writeShortLE(bin, 40, 2);
        return bin;
    }

    /** 只有 3 个 float32 顶点（36 字节），给"没有 indices"的用例。 */
    private static byte[] positionsBin(float[] positions) {
        byte[] bin = new byte[36];
        writePositions(bin, positions);
        return bin;
    }

    private static void writePositions(byte[] bin, float[] positions) {
        for (int i = 0; i < 3; i++) {
            writeFloatLE(bin, i * 12, positions[i * 3]);
            writeFloatLE(bin, i * 12 + 4, positions[i * 3 + 1]);
            writeFloatLE(bin, i * 12 + 8, positions[i * 3 + 2]);
        }
    }

    /** 两个节点的 GLB JSON，两个节点共用 mesh 0（用来测实例化和索引偏移）。 */
    private static String twoNodeGltfJson(String nodeFieldsA, String nodeFieldsB) {
        return "{\"asset\":{\"version\":\"2.0\"},"
             + "\"scene\":0,"
             + "\"scenes\":[{\"nodes\":[0,1]}],"
             + "\"nodes\":[{" + nodeFieldsA + "\"mesh\":0},{" + nodeFieldsB + "\"mesh\":0}],"
             + "\"meshes\":[{\"primitives\":[{\"attributes\":{\"POSITION\":0},\"indices\":1}]}],"
             + "\"accessors\":["
             + "{\"bufferView\":0,\"componentType\":5126,\"count\":3,\"type\":\"VEC3\"},"
             + "{\"bufferView\":1,\"componentType\":5123,\"count\":3,\"type\":\"SCALAR\"}],"
             + "\"bufferViews\":["
             + "{\"buffer\":0,\"byteOffset\":0,\"byteLength\":36},"
             + "{\"buffer\":0,\"byteOffset\":36,\"byteLength\":6}],"
             + "\"buffers\":[{\"byteLength\":42}]}";
    }

    /** 单个节点的 GLB JSON；nodeFields 为空就是普通节点，否则塞进 matrix 等字段。 */
    private static String triangleGltfJson(String nodeFields) {
        return "{\"asset\":{\"version\":\"2.0\"},"
             + "\"scene\":0,"
             + "\"scenes\":[{\"nodes\":[0]}],"
             + "\"nodes\":[{" + nodeFields + "\"mesh\":0}],"
             + "\"meshes\":[{\"primitives\":[{\"attributes\":{\"POSITION\":0},\"indices\":1}]}],"
             + "\"accessors\":["
             + "{\"bufferView\":0,\"componentType\":5126,\"count\":3,\"type\":\"VEC3\"},"
             + "{\"bufferView\":1,\"componentType\":5123,\"count\":3,\"type\":\"SCALAR\"}],"
             + "\"bufferViews\":["
             + "{\"buffer\":0,\"byteOffset\":0,\"byteLength\":36},"
             + "{\"buffer\":0,\"byteOffset\":36,\"byteLength\":6}],"
             + "\"buffers\":[{\"byteLength\":42}]}";
    }

    /**
     * 最小 GLB：3 个顶点 + 3 个索引 + TEXCOORD_0（VEC2）。
     * componentType：5126(F32) / 5121(U8) / 5123(U16)；normalized 只对整数类型有意义。
     * uvBytes 放在 BIN 偏移 44（位置 36 字节 + 索引 6 字节 + 2 字节对齐填充）。
     */
    private static byte[] buildGlbWithUv(int componentType, boolean normalized,
                                         byte[] uvBytes, int[] indices) {
        int uvOffset = 44;
        byte[] bin = new byte[uvOffset + uvBytes.length];
        writePositions(bin, new float[] { 0f, 0f, 0f, 2f, 0f, 0f, 0f, 2f, 0f });
        for (int i = 0; i < 3; i++) writeShortLE(bin, 36 + i * 2, indices[i]);
        System.arraycopy(uvBytes, 0, bin, uvOffset, uvBytes.length);
        String norm = normalized ? ",\"normalized\":true" : "";
        String json = "{\"asset\":{\"version\":\"2.0\"},"
                + "\"scene\":0,\"scenes\":[{\"nodes\":[0]}],\"nodes\":[{\"mesh\":0}],"
                + "\"meshes\":[{\"primitives\":[{\"attributes\":{\"POSITION\":0,\"TEXCOORD_0\":2},\"indices\":1}]}],"
                + "\"accessors\":["
                + "{\"bufferView\":0,\"componentType\":5126,\"count\":3,\"type\":\"VEC3\"},"
                + "{\"bufferView\":1,\"componentType\":5123,\"count\":3,\"type\":\"SCALAR\"},"
                + "{\"bufferView\":2,\"componentType\":" + componentType + norm
                + ",\"count\":3,\"type\":\"VEC2\"}],"
                + "\"bufferViews\":["
                + "{\"buffer\":0,\"byteOffset\":0,\"byteLength\":36},"
                + "{\"buffer\":0,\"byteOffset\":36,\"byteLength\":6},"
                + "{\"buffer\":0,\"byteOffset\":" + uvOffset + ",\"byteLength\":" + uvBytes.length + "}],"
                + "\"buffers\":[{\"byteLength\":" + bin.length + "}]}";
        return buildGlb(json, bin);
    }

    private static byte[] uvF32(float... values) {
        byte[] out = new byte[values.length * 4];
        for (int i = 0; i < values.length; i++) writeFloatLE(out, i * 4, values[i]);
        return out;
    }

    private static byte[] uvU8(int... values) {
        byte[] out = new byte[values.length];
        for (int i = 0; i < values.length; i++) out[i] = (byte) values[i];
        return out;
    }

    private static byte[] uvU16(int... values) {
        byte[] out = new byte[values.length * 2];
        for (int i = 0; i < values.length; i++) writeShortLE(out, i * 2, values[i]);
        return out;
    }

    /** 最小 GLB：3 个顶点 + 3*triCount 个 u16 索引（0,1,2 循环），给 GLB 进度测试用。 */
    private static byte[] repeatedTriangleGlb(int triCount) {
        int indexCount = triCount * 3;
        int indexBytes = indexCount * 2;
        int binLength = align4(36 + indexBytes);
        byte[] bin = new byte[binLength];
        writePositions(bin, new float[] { 0f, 0f, 0f, 2f, 0f, 0f, 0f, 2f, 0f });
        for (int i = 0; i < indexCount; i++) writeShortLE(bin, 36 + i * 2, i % 3);
        String json = "{\"asset\":{\"version\":\"2.0\"},"
                + "\"scene\":0,\"scenes\":[{\"nodes\":[0]}],\"nodes\":[{\"mesh\":0}],"
                + "\"meshes\":[{\"primitives\":[{\"attributes\":{\"POSITION\":0},\"indices\":1}]}],"
                + "\"accessors\":["
                + "{\"bufferView\":0,\"componentType\":5126,\"count\":3,\"type\":\"VEC3\"},"
                + "{\"bufferView\":1,\"componentType\":5123,\"count\":" + indexCount + ",\"type\":\"SCALAR\"}],"
                + "\"bufferViews\":["
                + "{\"buffer\":0,\"byteOffset\":0,\"byteLength\":36},"
                + "{\"buffer\":0,\"byteOffset\":36,\"byteLength\":" + indexBytes + "}],"
                + "\"buffers\":[{\"byteLength\":" + binLength + "}]}";
        return buildGlb(json, bin);
    }

    /* ------------------------------------------------------------ 进度测试工具 */

    private static final class Recorder implements ModelImporter.Progress {
        final ArrayList<int[]> events = new ArrayList<int[]>();

        @Override
        public void onProgress(int stage, int done, int total) {
            events.add(new int[] { stage, done, total });
        }
    }

    /** 事件里的 stage 只能是 STAGE_PARSE / STAGE_WELD */
    private static boolean onlyKnownStages(ArrayList<int[]> events) {
        for (int i = 0; i < events.size(); i++) {
            int stage = events.get(i)[0];
            if (stage != ModelImporter.STAGE_PARSE && stage != ModelImporter.STAGE_WELD) return false;
        }
        return true;
    }

    /** 某个 stage 的事件：total = 100、done ∈ [0,100] 且单调不减 */
    private static boolean progressWellFormed(ArrayList<int[]> events, int stage) {
        int last = -1;
        for (int i = 0; i < events.size(); i++) {
            int[] e = events.get(i);
            if (e[0] != stage) continue;
            if (e[2] != 100) return false;
            if (e[1] < 0 || e[1] > 100) return false;
            if (e[1] < last) return false;
            last = e[1];
        }
        return true;
    }

    /** 某个 stage 的 done 严格递增（节流：不重复报同一个百分比） */
    private static boolean strictlyIncreasingForStage(ArrayList<int[]> events, int stage) {
        int last = -1;
        for (int i = 0; i < events.size(); i++) {
            int[] e = events.get(i);
            if (e[0] != stage) continue;
            if (e[1] <= last) return false;
            last = e[1];
        }
        return true;
    }

    private static int countStage(ArrayList<int[]> events, int stage) {
        int count = 0;
        for (int i = 0; i < events.size(); i++) {
            if (events.get(i)[0] == stage) count++;
        }
        return count;
    }

    private static int[] firstEvent(ArrayList<int[]> events, int stage) {
        for (int i = 0; i < events.size(); i++) {
            if (events.get(i)[0] == stage) return events.get(i);
        }
        return null;
    }

    private static int[] lastEvent(ArrayList<int[]> events, int stage) {
        for (int i = events.size() - 1; i >= 0; i--) {
            if (events.get(i)[0] == stage) return events.get(i);
        }
        return null;
    }

    /** 两个导入结果是否逐字节一致（位置、索引、UV） */
    private static boolean sameMesh(MeshData a, MeshData b) {
        if (a == null || b == null) return false;
        if (a.pos.length != b.pos.length || a.tri.length != b.tri.length) return false;
        if (a.hasUv() != b.hasUv()) return false;
        for (int i = 0; i < a.pos.length; i++) {
            if (a.pos[i] != b.pos[i]) return false;
        }
        for (int i = 0; i < a.tri.length; i++) {
            if (a.tri[i] != b.tri[i]) return false;
        }
        if (a.hasUv()) {
            if (a.uv.length != b.uv.length) return false;
            for (int i = 0; i < a.uv.length; i++) {
                if (a.uv[i] != b.uv[i]) return false;
            }
        }
        return true;
    }

    /* ------------------------------------------------------------ 测试工具 */

    private static MeshData importObjText(String text, String fileName) {
        return ModelImporter.importBytes(utf8(text), fileName);
    }

    private static byte[] utf8(String text) {
        return text.getBytes(UTF8);
    }

    private static int align4(int n) {
        return (n + 3) & 0xFFFFFFFC;
    }

    private static void writeIntLE(byte[] data, int offset, int value) {
        data[offset] = (byte) (value & 0xFF);
        data[offset + 1] = (byte) ((value >> 8) & 0xFF);
        data[offset + 2] = (byte) ((value >> 16) & 0xFF);
        data[offset + 3] = (byte) ((value >> 24) & 0xFF);
    }

    private static void writeFloatLE(byte[] data, int offset, float value) {
        writeIntLE(data, offset, Float.floatToIntBits(value));
    }

    private static void writeShortLE(byte[] data, int offset, int value) {
        data[offset] = (byte) (value & 0xFF);
        data[offset + 1] = (byte) ((value >> 8) & 0xFF);
    }

    /** 期望抛 IllegalArgumentException，返回它的 message（并检查消息是中文）。 */
    private static String expectIae(String what, byte[] data, String fileName) {
        try {
            ModelImporter.importBytes(data, fileName);
            check(what + " 应该抛 IllegalArgumentException，但没有抛", false);
            return null;
        } catch (IllegalArgumentException e) {
            String message = e.getMessage();
            check(what + " 抛 IllegalArgumentException 且消息是中文（" + message + "）", hasChinese(message));
            return message;
        } catch (Throwable t) {
            check(what + " 应该只抛 IllegalArgumentException，实际抛了 "
                    + t.getClass().getName(), false);
            return null;
        }
    }

    /** 消息里至少有一个汉字，保证是给用户看的可读原因，不是英文堆栈或 null。 */
    private static boolean hasChinese(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) return true;
        }
        return false;
    }

    private static float maxEdge(float[] bounds) {
        float dx = bounds[3] - bounds[0];
        float dy = bounds[4] - bounds[1];
        float dz = bounds[5] - bounds[2];
        return Math.max(dx, Math.max(dy, dz));
    }

    /** 顶点逐分量比较（归一化后的位置），用于验证两条解析路径等价。 */
    private static boolean nearPositions(MeshData a, MeshData b, float tolerance) {
        if (a.pos.length != b.pos.length) return false;
        for (int i = 0; i < a.pos.length; i++) {
            if (Math.abs(a.pos[i] - b.pos[i]) > tolerance) return false;
        }
        return true;
    }

    private static boolean samePositions(MeshData a, MeshData b) {
        if (a.pos.length != b.pos.length) return false;
        for (int i = 0; i < a.pos.length; i++) {
            if (a.pos[i] != b.pos[i]) return false;
        }
        return true;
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

    private static void check(String what, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("PASS  " + what);
        } else {
            failed++;
            System.out.println("FAIL  " + what);
        }
    }

    private static void near(String what, float actual, float expected, float tolerance) {
        if (Math.abs(actual - expected) <= tolerance) {
            passed++;
            System.out.println("PASS  " + what);
        } else {
            failed++;
            System.out.println("FAIL  " + what + "（实际 " + actual + "，期望 " + expected
                    + " ± " + tolerance + "）");
        }
    }

    private static void failGroup(String what, Throwable t) {
        failed++;
        System.out.println("FAIL  " + what + " 抛异常: " + t);
        t.printStackTrace(System.out);
    }
}
