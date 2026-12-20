import cn.cyps.xyz3d.engine.Mat4;
import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;
import cn.cyps.xyz3d.io.Json;
import cn.cyps.xyz3d.io.ModelExporter;
import cn.cyps.xyz3d.io.ModelImporter;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/**
 * ModelExporter 的纯 JVM 测试：导出 OBJ / GLB，再用 ModelImporter 回读验证。
 *
 * 为什么这样测：导出最怕"格式看着对、导入后位置或面数不对"，所以除了检查字节内容，
 * 还把产物重新喂给导入器，比顶点数、面数、包围盒，并验证世界矩阵确实烘进了顶点。
 * io 包不依赖 android，桌面 JVM 就能真跑。逐条打印 PASS/FAIL，末尾打合计，失败 exit(1)。
 */
public final class ExporterTest {

    private static final Charset UTF8 = Charset.forName("UTF-8");

    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · 模型导出测试 ==");
        try {
            testObjSingleCube();
        } catch (Throwable t) {
            failGroup("第 1 组 OBJ 单立方体", t);
        }
        try {
            testObjTwoObjects();
        } catch (Throwable t) {
            failGroup("第 2 组 OBJ 两个物体和平移", t);
        }
        try {
            testGlbRoundTrip();
        } catch (Throwable t) {
            failGroup("第 3 组 GLB 回读", t);
        }
        try {
            testEmptyScene();
        } catch (Throwable t) {
            failGroup("第 4 组 空场景", t);
        }
        try {
            testNameSanitize();
        } catch (Throwable t) {
            failGroup("第 5 组 名字带非法字符", t);
        }
        try {
            testArguments();
        } catch (Throwable t) {
            failGroup("第 6 组 参数校验", t);
        }
        try {
            testObjUv();
        } catch (Throwable t) {
            failGroup("第 7 组 OBJ UV 与 vt 往返", t);
        }
        try {
            testGlbUv();
        } catch (Throwable t) {
            failGroup("第 8 组 GLB UV（TEXCOORD_0）往返", t);
        }
        System.out.println();
        System.out.println("PASS " + passed + " / FAIL " + failed);
        if (failed > 0) System.exit(1);
    }

    /* ------------------------------------------------------------ 第 1 组 */

    private static void testObjSingleCube() {
        MeshData cube = cube();
        byte[] obj = ModelExporter.exportObj(names("Cube"), meshes(cube), transforms(new Mat4()));
        check("1 OBJ 非空", obj != null && obj.length > 0);
        if (obj == null) {
            return;
        }
        String text = new String(obj, UTF8);
        check("1 OBJ 里有 o 名字行", text.contains("o Cube"));
        check("1 OBJ 里有 v 行", hasLineStartingWith(text, "v "));
        check("1 OBJ 里有 f 行", hasLineStartingWith(text, "f "));
        check("1 OBJ 顶点行数 = 8", countLinesStartingWith(text, "v ") == 8);
        check("1 OBJ 面行数 = 12", countLinesStartingWith(text, "f ") == 12);

        List<float[]> raw = parseObjVertices(text);
        check("1 解析出 8 个顶点", raw.size() == 8);
        float[] b = boundsOf(raw);
        near("1 导出的 x 最小 = 0", b[0], 0f, 1e-6f);
        near("1 导出的 y 最小 = 0", b[1], 0f, 1e-6f);
        near("1 导出的 z 最小 = 0", b[2], 0f, 1e-6f);
        near("1 导出的 x 最大 = 1", b[3], 1f, 1e-6f);
        near("1 导出的 y 最大 = 1", b[4], 1f, 1e-6f);
        near("1 导出的 z 最大 = 1", b[5], 1f, 1e-6f);

        MeshData back = ModelImporter.importBytes(obj, "cube.obj");
        check("1 回读三角形数 = 12", back.triangleCount() == 12);
        check("1 回读顶点数 = 8", back.vertexCount() == 8);
        check("1 回读后绕序仍朝外（有符号体积为正）", signedVolume(back) > 0f);
    }

    /* ------------------------------------------------------------ 第 2 组 */

    private static void testObjTwoObjects() {
        MeshData cube = cube();
        Mat4 shift = Mat4.translation(new Vec3(3f, 0f, 0f));
        byte[] obj = ModelExporter.exportObj(names("A", "B"),
                meshes(cube, cube), transforms(new Mat4(), shift));
        check("2 两个物体的 OBJ 非空", obj != null && obj.length > 0);
        if (obj == null) {
            return;
        }
        String text = new String(obj, UTF8);
        check("2 OBJ 里有 2 个 o 行", countLinesStartingWith(text, "o ") == 2);
        check("2 OBJ 里有 16 个顶点行", countLinesStartingWith(text, "v ") == 16);

        List<float[]> raw = parseObjVertices(text);
        check("2 解析出 16 个顶点", raw.size() == 16);
        if (raw.size() == 16) {
            boolean shifted = true;
            for (int i = 0; i < 8; i++) {
                float[] a = raw.get(i);
                float[] c = raw.get(i + 8);
                if (Math.abs(c[0] - (a[0] + 3f)) > 1e-6f
                        || Math.abs(c[1] - a[1]) > 1e-6f
                        || Math.abs(c[2] - a[2]) > 1e-6f) {
                    shifted = false;
                }
            }
            check("2 第二个物体的顶点整体 x 平移 +3（世界矩阵烘进顶点）", shifted);
        }

        MeshData back = ModelImporter.importBytes(obj, "two.obj");
        check("2 回读顶点数 = 两者之和 16", back.vertexCount() == 16);
        check("2 回读三角形数 = 24", back.triangleCount() == 24);
        // 世界包围盒 x 0..4、y/z 0..1，导入归一化把最大边缩到 1.5：
        // 于是 x 铺开 1.5，y/z 只剩 0.375 —— 位移在回读结果里也生效了
        float[] b = back.bounds();
        near("2 回读后 x 铺开 = 1.5", b[3] - b[0], 1.5f, 1e-4f);
        near("2 回读后 y 只剩 0.375", b[4] - b[1], 0.375f, 1e-4f);
        near("2 回读后 z 只剩 0.375", b[5] - b[2], 0.375f, 1e-4f);
    }

    /* ------------------------------------------------------------ 第 3 组 */

    private static void testGlbRoundTrip() {
        MeshData cube = cube();
        byte[] glb = ModelExporter.exportGlb(names("Cube"), meshes(cube), transforms(new Mat4()));
        check("3 GLB 非空", glb != null && glb.length > 0);
        if (glb == null) {
            return;
        }
        check("3 GLB 文件头魔数 = glTF", readIntLE(glb, 0) == 0x46546C67);
        check("3 GLB 版本 = 2", readIntLE(glb, 4) == 2);
        check("3 GLB 文件头声明的总长 = 实际字节数", readIntLE(glb, 8) == glb.length);

        String json = glbJson(glb);
        check("3 GLB 里能取出 JSON 块", json != null);
        if (json == null) {
            return;
        }
        Json root = Json.parse(json);
        check("3 JSON 里有 1 个 node", root.get("nodes").length() == 1);
        check("3 JSON 的 node 指向 mesh 0", root.get("nodes").at(0).get("mesh").asInt() == 0);
        check("3 JSON 顶点 accessor 带 min/max",
                root.get("accessors").at(0).get("min") != null
                        && root.get("accessors").at(0).get("max") != null);
        check("3 JSON 索引类型 = u16(5123)",
                root.get("accessors").at(1).get("componentType").asInt() == 5123);
        check("3 JSON primitive 是三角形模式(4)",
                root.get("meshes").at(0).get("primitives").at(0).optInt("mode", -1) == 4);

        MeshData back = ModelImporter.importBytes(glb, "cube.glb");
        check("3 GLB 回读三角形数 = 12", back.triangleCount() == 12);
        check("3 GLB 回读顶点数 = 8", back.vertexCount() == 8);
        near("3 GLB 回读后最大边 = 1.5", maxEdge(back.bounds()), 1.5f, 1e-4f);
        check("3 GLB 回读后绕序仍朝外（有符号体积为正）", signedVolume(back) > 0f);

        // 两个网格 → 两个 node，第二个物体的 z 平移 +3 也烘进顶点
        Mat4 shift = Mat4.translation(new Vec3(0f, 0f, 3f));
        byte[] two = ModelExporter.exportGlb(names("A", "B"),
                meshes(cube, cube), transforms(new Mat4(), shift));
        String json2 = glbJson(two);
        Json root2 = json2 == null ? null : Json.parse(json2);
        check("3 两个网格 → JSON 里 2 个 node", root2 != null && root2.get("nodes").length() == 2);
        check("3 两个网格 → JSON 里 4 个 accessor",
                root2 != null && root2.get("accessors").length() == 4);
        MeshData twoBack = ModelImporter.importBytes(two, "two.glb");
        check("3 两个网格回读三角形数 = 24", twoBack.triangleCount() == 24);
        check("3 两个网格回读顶点数 = 16", twoBack.vertexCount() == 16);
        float[] tb = twoBack.bounds();
        near("3 两个网格回读后 z 铺开 = 1.5", tb[5] - tb[2], 1.5f, 1e-4f);
        near("3 两个网格回读后 x 只剩 0.375", tb[3] - tb[0], 0.375f, 1e-4f);
    }

    /* ------------------------------------------------------------ 第 4 组 */

    private static void testEmptyScene() {
        check("4 exportObj(空列表) 返回 null",
                ModelExporter.exportObj(new ArrayList<String>(), new ArrayList<MeshData>(),
                        new ArrayList<Mat4>()) == null);
        check("4 exportGlb(空列表) 返回 null",
                ModelExporter.exportGlb(new ArrayList<String>(), new ArrayList<MeshData>(),
                        new ArrayList<Mat4>()) == null);
        check("4 exportObj(三个 null) 返回 null", ModelExporter.exportObj(null, null, null) == null);
        check("4 exportGlb(三个 null) 返回 null", ModelExporter.exportGlb(null, null, null) == null);

        MeshData cube = cube();
        byte[] mixed = ModelExporter.exportObj(names("空的", "立方体"),
                meshes(MeshData.empty(), cube), transforms(new Mat4(), new Mat4()));
        check("4 OBJ 跳过空网格、其它物体照常导出",
                mixed != null && ModelImporter.importBytes(mixed, "mixed.obj").triangleCount() == 12);
        byte[] glbMixed = ModelExporter.exportGlb(names("空的", "立方体"),
                meshes(MeshData.empty(), cube), transforms(new Mat4(), new Mat4()));
        check("4 GLB 也跳过空网格",
                glbMixed != null && ModelImporter.importBytes(glbMixed, "mixed.glb").triangleCount() == 12);
    }

    /* ------------------------------------------------------------ 第 5 组 */

    private static void testNameSanitize() {
        MeshData cube = cube();
        String dirty = "第一行\n第二行\t制表";
        byte[] obj = ModelExporter.exportObj(names(dirty), meshes(cube), transforms(new Mat4()));
        check("5 带换行的名字导出不报错", obj != null);
        if (obj == null) {
            return;
        }
        String text = new String(obj, UTF8);
        check("5 名字里的换行/制表被替换成下划线", text.contains("o 第一行_第二行_制表"));
        String broken = firstUnexpectedLine(text);
        check("5 没有裸换行把 OBJ 格式拆坏"
                + (broken == null ? "" : "（坏行：" + broken + "）"), broken == null);
        check("5 带换行名字的 OBJ 回读三角形数 = 12",
                ModelImporter.importBytes(obj, "name.obj").triangleCount() == 12);

        byte[] glb = ModelExporter.exportGlb(names(dirty), meshes(cube), transforms(new Mat4()));
        check("5 GLB 名字走 JSON 转义，回读三角形数 = 12",
                glb != null && ModelImporter.importBytes(glb, "name.glb").triangleCount() == 12);

        // 引号和反斜杠也要能正确进 JSON，否则 JSON 块本身会坏
        byte[] quoted = ModelExporter.exportGlb(names("引号\"和反斜杠\\"),
                meshes(cube), transforms(new Mat4()));
        check("5 名字带引号/反斜杠的 GLB 回读三角形数 = 12",
                quoted != null && ModelImporter.importBytes(quoted, "quoted.glb").triangleCount() == 12);
    }

    /* ------------------------------------------------------------ 第 6 组 */

    private static void testArguments() {
        String msgLength = expectIae("6 三个 List 长度不一致",
                names("a", "b"), meshes(cube()), transforms(new Mat4()));
        check("6 长度不一致的消息带中文", hasChinese(msgLength));

        String msgNull = expectIae("6 只给网格、名字传 null",
                null, meshes(cube()), transforms(new Mat4()));
        check("6 缺参数的消息带中文", hasChinese(msgNull));

        MeshData bad = new MeshData(new float[] { 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f },
                new short[] { 0, 1, 5 });
        String msgIndex = expectIae("6 三角形索引越界",
                names("坏网格"), meshes(bad), transforms(new Mat4()));
        check("6 索引越界的消息带中文", hasChinese(msgIndex));
    }

    /* ------------------------------------------------------------ 第 7 组（v0.13 UV） */

    private static void testObjUv() {
        // 无 UV 的网格：输出格式必须与旧版一致（没有 vt 行、f 行不带 '/'）
        MeshData cube = cube();
        byte[] plainBytes = ModelExporter.exportObj(names("Cube"), meshes(cube), transforms(new Mat4()));
        String plain = new String(plainBytes, UTF8);
        check("7 无 UV 网格不输出 vt 行", countLinesStartingWith(plain, "vt ") == 0);
        check("7 无 UV 网格的 f 行不带 '/'（旧格式）", !plain.contains("/"));
        check("7 无 UV 网格仍按旧格式输出 12 个 f 行", countLinesStartingWith(plain, "f ") == 12);
        check("7 无 UV 网格回读无 UV",
                !ModelImporter.importBytes(plainBytes, "plain.obj").hasUv());

        // 带 UV 的四边形：vt 还原 OBJ 左下约定（1 - v），面用 f v/vt
        MeshData quad = uvQuad();
        byte[] objBytes = ModelExporter.exportObj(names("Quad"), meshes(quad), transforms(new Mat4()));
        check("7 带 UV 网格导出非空", objBytes != null && objBytes.length > 0);
        if (objBytes == null) return;
        String text = new String(objBytes, UTF8);
        check("7 带 UV 网格输出 6 条 vt（每角一条）", countLinesStartingWith(text, "vt ") == 6);
        check("7 vt 行在 v 行之后、f 行之前",
                text.indexOf("\nvt ") > text.indexOf("\nv ") && text.indexOf("\nvt ") < text.indexOf("\nf "));
        check("7 面行写成 f v/vt v/vt v/vt",
                text.contains("f 1/1 2/2 3/3") && text.contains("f 1/4 3/5 4/6"));
        // 左上 (0,0) → 导出 vt (0,1)；左上 (1,1) → vt (1,0)
        check("7 vt 的 v 做了 1-v 还原", text.contains("vt 0.0 1.0\n")
                && text.contains("vt 1.0 0.0\n") && text.contains("vt 0.0 0.0\n"));

        // 往返：重新导入后 UV 逐角一致（导出与导入各翻转一次 v，两次复原）
        MeshData back = ModelImporter.importBytes(objBytes, "quad.obj");
        check("7 带 UV 的 OBJ 回读三角形数 = 2", back.triangleCount() == 2);
        check("7 带 UV 的 OBJ 回读顶点数 = 4", back.vertexCount() == 4);
        check("7 带 UV 的 OBJ 回读有 UV 且长度匹配", back.hasUv() && back.uv != null
                && back.uv.length == back.tri.length * 2);
        if (back.uv != null && back.uv.length == quad.uv.length) {
            boolean same = true;
            for (int i = 0; i < quad.uv.length; i++) {
                if (Math.abs(back.uv[i] - quad.uv[i]) > 1e-5f) same = false;
            }
            check("7 OBJ 往返后 UV 逐角一致", same);
        }

        // 混合场景：带 UV 的网格写 vt，无 UV 的网格保持旧格式；vt 编号跨网格累加不串号
        Mat4 shift = Mat4.translation(new Vec3(4f, 0f, 0f));
        byte[] mixed = ModelExporter.exportObj(names("UV", "Plain"), meshes(quad, cube),
                transforms(new Mat4(), shift));
        check("7 混合场景导出非空", mixed != null);
        if (mixed == null) return;
        String mixedText = new String(mixed, UTF8);
        check("7 混合场景只给带 UV 的网格写 vt（6 条）", countLinesStartingWith(mixedText, "vt ") == 6);
        check("7 混合场景面行数 = 2 + 12", countLinesStartingWith(mixedText, "f ") == 14);
        check("7 混合场景第二个网格保持旧 f 格式（f 9 10 11）",
                mixedText.contains("\nf 9 10 11\n"));
        MeshData mixedBack = ModelImporter.importBytes(mixed, "mixeduv.obj");
        check("7 混合场景回读 14 个三角形且有 UV", mixedBack.triangleCount() == 14
                && mixedBack.hasUv() && mixedBack.uv != null
                && mixedBack.uv.length == mixedBack.tri.length * 2);
    }

    /** 单位四边形（4 顶点 / 2 三角形），每角 UV（左上原点）；四个角 UV 各不相同。 */
    private static MeshData uvQuad() {
        float[] pos = { 0f, 0f, 0f, 1f, 0f, 0f, 1f, 1f, 0f, 0f, 1f, 0f };
        short[] tri = { 0, 1, 2, 0, 2, 3 };
        float[] uv = { 0f, 0f, 1f, 0f, 1f, 1f, 0f, 0f, 1f, 1f, 0f, 1f };
        return new MeshData(pos, tri, uv);
    }

    /* ------------------------------------------------------------ 第 8 组（v0.13 GLB UV） */

    private static void testGlbUv() {
        MeshData quad = uvQuad();
        byte[] glb = ModelExporter.exportGlb(names("Quad"), meshes(quad), transforms(new Mat4()));
        check("8 带 UV 网格 GLB 非空", glb != null && glb.length > 0);
        if (glb == null) return;
        String json = glbJson(glb);
        check("8 GLB 里能取出 JSON 块", json != null);
        if (json == null) return;
        Json root = Json.parse(json);
        Json prim = root.get("meshes").at(0).get("primitives").at(0);
        check("8 带 UV 的 primitive 写了 TEXCOORD_0",
                prim.get("attributes").get("TEXCOORD_0") != null);
        check("8 带 UV 的网格有 3 个 accessor（POSITION/indices/TEXCOORD_0）",
                root.get("accessors").length() == 3);
        check("8 带 UV 的网格有 3 个 bufferView", root.get("bufferViews").length() == 3);
        Json uvAcc = root.get("accessors").at(2);
        check("8 TEXCOORD_0 accessor 是 VEC2 float32、count = 6（每角展开）",
                "VEC2".equals(uvAcc.optString("type", ""))
                        && uvAcc.optInt("componentType", 0) == 5126
                        && uvAcc.optInt("count", 0) == 6);
        check("8 TEXCOORD_0 指向第 3 个 bufferView",
                uvAcc.optInt("bufferView", -1) == 2);

        MeshData back = ModelImporter.importBytes(glb, "quad.glb");
        check("8 GLB 回读三角形数 = 2", back.triangleCount() == 2);
        check("8 GLB 回读顶点数 = 4（按位置重新焊接）", back.vertexCount() == 4);
        check("8 GLB 回读有 UV 且长度 = tri.length * 2", back.hasUv() && back.uv != null
                && back.uv.length == back.tri.length * 2);
        if (back.uv != null && back.uv.length == quad.uv.length) {
            boolean same = true;
            for (int i = 0; i < quad.uv.length; i++) {
                if (Math.abs(back.uv[i] - quad.uv[i]) > 1e-5f) same = false;
            }
            check("8 GLB 往返后 UV 逐角一致（glTF 左上原点不翻转）", same);
        }

        // 混合场景：UV 网格 3 个 accessor、无 UV 网格 2 个；primitives 的编号各自正确
        Mat4 shift = Mat4.translation(new Vec3(4f, 0f, 0f));
        byte[] mixed = ModelExporter.exportGlb(names("UV", "Plain"), meshes(quad, cube()),
                transforms(new Mat4(), shift));
        check("8 混合场景 GLB 非空", mixed != null);
        if (mixed == null) return;
        String mjson = glbJson(mixed);
        Json mroot = mjson == null ? null : Json.parse(mjson);
        check("8 混合场景共 5 个 accessor / 5 个 bufferView", mroot != null
                && mroot.get("accessors").length() == 5
                && mroot.get("bufferViews").length() == 5);
        if (mroot != null) {
            Json mp0 = mroot.get("meshes").at(0).get("primitives").at(0);
            Json mp1 = mroot.get("meshes").at(1).get("primitives").at(0);
            check("8 混合场景第一个 primitive 有 TEXCOORD_0、第二个没有",
                    mp0.get("attributes").get("TEXCOORD_0") != null
                            && mp1.get("attributes").get("TEXCOORD_0") == null);
            check("8 混合场景 accessor 编号正确（UV: 0/1/2；无 UV: 3/4）",
                    mp0.get("attributes").get("POSITION").asInt() == 0
                            && mp0.get("indices").asInt() == 1
                            && mp0.get("attributes").get("TEXCOORD_0").asInt() == 2
                            && mp1.get("attributes").get("POSITION").asInt() == 3
                            && mp1.get("indices").asInt() == 4);
        }
        MeshData mback = ModelImporter.importBytes(mixed, "mixed.glb");
        check("8 混合场景回读三角形数 = 14 且有 UV", mback.triangleCount() == 14
                && mback.hasUv() && mback.uv != null && mback.uv.length == mback.tri.length * 2);
        if (mback.uv != null && mback.uv.length >= 12) {
            boolean firstUvSame = true;
            for (int i = 0; i < 12; i++) {
                if (Math.abs(mback.uv[i] - quad.uv[i]) > 1e-5f) firstUvSame = false;
            }
            check("8 混合场景回读第一个网格的 UV 一致", firstUvSame);
            boolean restZero = true;
            for (int i = 12; i < mback.uv.length; i++) {
                if (Math.abs(mback.uv[i]) > 1e-6f) restZero = false;
            }
            check("8 混合场景回读无 UV 网格的角填 (0,0)", restZero);
        }
    }

    /* ------------------------------------------------------------ 测试数据 */

    /** 单位立方体（0..1），12 个三角形，绕序朝外。 */
    private static MeshData cube() {
        float[] pos = {
                0f, 0f, 0f,
                1f, 0f, 0f,
                1f, 1f, 0f,
                0f, 1f, 0f,
                0f, 0f, 1f,
                1f, 0f, 1f,
                1f, 1f, 1f,
                0f, 1f, 1f
        };
        short[] tri = {
                4, 5, 6, 4, 6, 7,   // 前 z=1
                0, 2, 1, 0, 3, 2,   // 后 z=0
                1, 2, 6, 1, 6, 5,   // 右 x=1
                0, 4, 7, 0, 7, 3,   // 左 x=0
                3, 7, 6, 3, 6, 2,   // 上 y=1
                0, 1, 5, 0, 5, 4    // 下 y=0
        };
        return new MeshData(pos, tri);
    }

    private static List<String> names(String... items) {
        ArrayList<String> out = new ArrayList<String>();
        for (int i = 0; i < items.length; i++) out.add(items[i]);
        return out;
    }

    private static List<MeshData> meshes(MeshData... items) {
        ArrayList<MeshData> out = new ArrayList<MeshData>();
        for (int i = 0; i < items.length; i++) out.add(items[i]);
        return out;
    }

    private static List<Mat4> transforms(Mat4... items) {
        ArrayList<Mat4> out = new ArrayList<Mat4>();
        for (int i = 0; i < items.length; i++) out.add(items[i]);
        return out;
    }

    /* ------------------------------------------------------------ OBJ 解析小工具 */

    /** 取 OBJ 里所有 v 行的坐标（导出格式固定是 "v x y z"），用来验证世界矩阵烘进去了。 */
    private static List<float[]> parseObjVertices(String text) {
        ArrayList<float[]> out = new ArrayList<float[]>();
        int p = 0;
        while (p < text.length()) {
            int e = text.indexOf('\n', p);
            if (e < 0) e = text.length();
            if (e > p + 1 && text.charAt(p) == 'v' && text.charAt(p + 1) == ' ') {
                String[] token = text.substring(p + 2, e).trim().split("\\s+");
                float[] xyz = new float[3];
                for (int i = 0; i < 3; i++) xyz[i] = Float.parseFloat(token[i]);
                out.add(xyz);
            }
            p = e + 1;
        }
        return out;
    }

    private static boolean hasLineStartingWith(String text, String prefix) {
        return countLinesStartingWith(text, prefix) > 0;
    }

    private static int countLinesStartingWith(String text, String prefix) {
        int count = 0;
        int p = 0;
        while (p < text.length()) {
            int e = text.indexOf('\n', p);
            if (e < 0) e = text.length();
            if (text.startsWith(prefix, p)) count++;
            p = e + 1;
        }
        return count;
    }

    /** 找第一行不是 OBJ 已知指令的行；返回 null 说明格式没被名字里的换行拆坏。 */
    private static String firstUnexpectedLine(String text) {
        int p = 0;
        while (p < text.length()) {
            int e = text.indexOf('\n', p);
            if (e < 0) e = text.length();
            String line = text.substring(p, e);
            if (line.length() > 0) {
                boolean ok = line.charAt(0) == '#'
                        || line.startsWith("o ")
                        || line.startsWith("v ")
                        || line.startsWith("f ");
                if (!ok) return line;
            }
            p = e + 1;
        }
        return null;
    }

    /* ------------------------------------------------------------ GLB 解析小工具 */

    /** 从 GLB 字节里取 JSON 块的文本（只认第一个块，测试够用）。 */
    private static String glbJson(byte[] glb) {
        if (glb == null || glb.length < 20) return null;
        if (readIntLE(glb, 0) != 0x46546C67) return null;
        int jsonLength = readIntLE(glb, 12);
        if (jsonLength <= 0 || 20 + jsonLength > glb.length) return null;
        return new String(glb, 20, jsonLength, UTF8);
    }

    private static int readIntLE(byte[] data, int offset) {
        return (data[offset] & 0xFF)
                | ((data[offset + 1] & 0xFF) << 8)
                | ((data[offset + 2] & 0xFF) << 16)
                | ((data[offset + 3] & 0xFF) << 24);
    }

    /* ------------------------------------------------------------ 通用小工具 */

    /** 每 3 个顶点求一次四面体有符号体积之和：绕序朝外的闭合网格结果是正的。 */
    private static float signedVolume(MeshData m) {
        float volume = 0f;
        for (int t = 0; t < m.triangleCount(); t++) {
            int o = t * 3;
            Vec3 a = m.vertex(m.tri[o] & 0xFFFF);
            Vec3 b = m.vertex(m.tri[o + 1] & 0xFFFF);
            Vec3 c = m.vertex(m.tri[o + 2] & 0xFFFF);
            volume += a.dot(b.cross(c)) / 6f;
        }
        return volume;
    }

    private static float[] boundsOf(List<float[]> points) {
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (int i = 0; i < points.size(); i++) {
            float[] p = points.get(i);
            if (p[0] < minX) minX = p[0];
            if (p[1] < minY) minY = p[1];
            if (p[2] < minZ) minZ = p[2];
            if (p[0] > maxX) maxX = p[0];
            if (p[1] > maxY) maxY = p[1];
            if (p[2] > maxZ) maxZ = p[2];
        }
        return new float[] { minX, minY, minZ, maxX, maxY, maxZ };
    }

    private static float maxEdge(float[] bounds) {
        float dx = bounds[3] - bounds[0];
        float dy = bounds[4] - bounds[1];
        float dz = bounds[5] - bounds[2];
        return Math.max(dx, Math.max(dy, dz));
    }

    /** 期望 exportObj 抛 IllegalArgumentException，返回它的 message。 */
    private static String expectIae(String what, List<String> names, List<MeshData> meshes,
                                    List<Mat4> transforms) {
        try {
            ModelExporter.exportObj(names, meshes, transforms);
            check(what + " 应该抛 IllegalArgumentException，但没有抛", false);
            return null;
        } catch (IllegalArgumentException e) {
            String message = e.getMessage();
            check(what + " 抛 IllegalArgumentException（" + message + "）", hasChinese(message));
            return message;
        } catch (Throwable t) {
            check(what + " 应该只抛 IllegalArgumentException，实际抛了 " + t.getClass().getName(), false);
            return null;
        }
    }

    private static boolean hasChinese(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) return true;
        }
        return false;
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
