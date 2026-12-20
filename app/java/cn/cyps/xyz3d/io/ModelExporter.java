package cn.cyps.xyz3d.io;

import cn.cyps.xyz3d.engine.Mat4;
import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;

import java.nio.charset.Charset;
import java.util.List;

/**
 * 场景导出：把若干网格 + 各自的世界矩阵写成 OBJ 文本或 GLB（glTF 2.0 二进制）。
 *
 * 为什么把世界矩阵烘进顶点：编辑器里每个物体都有自己的 T*R*S，OBJ 没有节点概念；
 * GLB 虽然能写节点矩阵，这里也统一烘进几何、节点只留 identity —— 一条路径，
 * 导出文件换任何软件打开位置都对，导入端（ModelImporter）也不用再处理多级变换。
 *
 * 纯 Java，不 import android.*，桌面 JVM 用 tools/ExporterTest.java 真跑回读验证。
 * 参数不合法、几何坏了一律抛 IllegalArgumentException（中文消息，UI 可直接弹给用户）；
 * 场景里一个可导出的三角形都没有时返回 null，由调用方提示"场景是空的"。
 */
public final class ModelExporter {

    private static final Charset UTF8 = Charset.forName("UTF-8");

    /** 调用方矩阵给 null 时按单位矩阵处理。共享只读，不修改它。 */
    private static final Mat4 IDENTITY = new Mat4();

    /** glTF accessor.componentType：无符号 16 位整数。 */
    private static final int COMPONENT_U16 = 5123;

    /** glTF accessor.componentType：无符号 32 位整数。 */
    private static final int COMPONENT_U32 = 5125;

    /** glTF accessor.componentType：32 位浮点。 */
    private static final int COMPONENT_F32 = 5126;

    /** glTF primitive.mode：三角形列表。 */
    private static final int MODE_TRIANGLES = 4;

    /** 索引值小于它才能装进 u16（65535 是 u16 的最大值）。 */
    private static final int U16_INDEX_LIMIT = 65536;

    /** GLB 文件头魔数 'glTF'。 */
    private static final int GLB_MAGIC = 0x46546C67;

    /** GLB 规范版本号，只支持 glTF 2.0。 */
    private static final int GLB_VERSION = 2;

    /** GLB 块类型：JSON。 */
    private static final int CHUNK_JSON = 0x4E4F534A;

    /** GLB 块类型：BIN（二进制几何）。 */
    private static final int CHUNK_BIN = 0x004E4942;

    private ModelExporter() {}

    /* ---------------------------------------------------------------- OBJ */

    /**
     * OBJ 文本（UTF-8）：每个网格一段 "o 名字"，顶点 = 世界坐标（transform 已乘进去），
     * 面为 1-based 三角形索引。空网格自动跳过；场景为空返回 null。
     *
     * v0.13：网格带 UV 时，在 v 行后按"每角一条 vt"输出 vt u (1 - v)（还原 OBJ 左下原点约定），
     * 面写成 f v/vt v/vt v/vt；没有 UV 的网格不输出 vt、面仍是旧的 f a b c ——
     * 文本与旧版逐字节一致，旧测试/旧工具不受影响。
     */
    public static byte[] exportObj(List<String> names, List<MeshData> meshes, List<Mat4> transforms) {
        int[] picked = pickExportable(names, meshes, transforms);
        if (picked == null) return null;

        int vertexTotal = 0;
        for (int k = 0; k < picked.length; k++) {
            vertexTotal += meshes.get(picked[k]).vertexCount();
        }
        // 每行顶点大约 40 字节，一次给够能少扩容几次；估少了 StringBuilder 自己会涨
        StringBuilder out = new StringBuilder(64 + vertexTotal * 40);
        out.append("# XYZ 3D ENGINE OBJ，顶点已乘世界矩阵\n");
        int base = 1; // OBJ 的面索引从 1 开始，每个网格的顶点号依次累加
        int vtBase = 1; // vt 索引也从 1 开始，跨网格依次累加（无 UV 的网格不占号）
        for (int k = 0; k < picked.length; k++) {
            int meshIndex = picked[k];
            MeshData mesh = meshes.get(meshIndex);
            Mat4 transform = transformAt(transforms, meshIndex);
            String name = safeName(names.get(meshIndex));
            validateIndices(mesh, name);
            boolean hasUv = mesh.hasUv();

            out.append("o ").append(name).append('\n');
            for (int v = 0; v < mesh.vertexCount(); v++) {
                Vec3 p = transform.transformPoint(mesh.vertex(v));
                requireFinite(p, name);
                out.append("v ").append(Float.toString(p.x)).append(' ')
                        .append(Float.toString(p.y)).append(' ')
                        .append(Float.toString(p.z)).append('\n');
            }
            if (hasUv) {
                // 每角一条 vt，顺序与后面 f 行的角顺序一致：vt 编号 = vtBase + 角序号
                for (int c = 0; c < mesh.tri.length; c++) {
                    float u = mesh.uv[c * 2];
                    float v = 1f - mesh.uv[c * 2 + 1]; // 左上约定 → OBJ 左下约定
                    if (!isFinite(u) || !isFinite(v)) {
                        throw new IllegalArgumentException("网格「" + name
                                + "」的纹理坐标不是有效数字");
                    }
                    out.append("vt ").append(Float.toString(u)).append(' ')
                            .append(Float.toString(v)).append('\n');
                }
            }
            int triangleCount = mesh.triangleCount();
            for (int t = 0; t < triangleCount; t++) {
                int o = t * 3;
                int ia = base + (mesh.tri[o] & 0xFFFF);
                int ib = base + (mesh.tri[o + 1] & 0xFFFF);
                int ic = base + (mesh.tri[o + 2] & 0xFFFF);
                if (hasUv) {
                    out.append("f ").append(ia).append('/').append(vtBase + o)
                            .append(' ').append(ib).append('/').append(vtBase + o + 1)
                            .append(' ').append(ic).append('/').append(vtBase + o + 2)
                            .append('\n');
                } else {
                    // 无 UV：保持旧格式，一个字符都不变
                    out.append("f ").append(ia).append(' ')
                            .append(ib).append(' ').append(ic).append('\n');
                }
            }
            base += mesh.vertexCount();
            if (hasUv) vtBase += mesh.tri.length;
        }
        return out.toString().getBytes(UTF8);
    }

    /* ---------------------------------------------------------------- GLB */

    /**
     * GLB（glTF 2.0 binary，单文件）：每个网格一个 node（identity，几何写入世界坐标），
     * 每个网格一对 accessor（POSITION float32 + indices，u16 或 u32）；v0.13 起带 UV 的网格
     * 再附加一个 TEXCOORD_0（VEC2 float32）。
     *
     * 为什么带 UV 时顶点要展开成"每角一个"：MeshData 的 UV 是每角的，而 glTF 的 TEXCOORD_0
     * 是每顶点的；同一个焊接顶点在不同面上可能有不同 UV，不展开就会丢信息。不带 UV 的网格
     * 保持旧结构（顶点不展开、不写 TEXCOORD_0），旧测试与旧工具拿到的字节完全不变。
     * 空网格自动跳过；场景为空返回 null。
     */
    public static byte[] exportGlb(List<String> names, List<MeshData> meshes, List<Mat4> transforms) {
        int[] picked = pickExportable(names, meshes, transforms);
        if (picked == null) return null;
        int count = picked.length;

        // 第一遍：校验索引、决定 u16/u32、算每个 bufferView 在 BIN 里的偏移。
        // 用 long 算偏移，防止坏输入把 int 加溢出后当成负数绕过检查。
        int[] posOffset = new int[count];
        int[] uvOffset = new int[count];
        int[] idxOffset = new int[count];
        int[] indexSize = new int[count];
        int[] posCount = new int[count];
        boolean[] hasUv = new boolean[count];
        long cursor = 0L;
        for (int k = 0; k < count; k++) {
            int meshIndex = picked[k];
            MeshData mesh = meshes.get(meshIndex);
            String name = safeName(names.get(meshIndex));
            int maxIndex = validateIndices(mesh, name);
            boolean uv = mesh.hasUv();
            hasUv[k] = uv;
            // 带 UV：展开成每角一个顶点（顶点数 = tri.length，索引 0..n-1）；不带 UV：保持旧结构
            posCount[k] = uv ? mesh.tri.length : mesh.vertexCount();
            if (uv) maxIndex = posCount[k] - 1;
            indexSize[k] = maxIndex < U16_INDEX_LIMIT ? 2 : 4;

            posOffset[k] = (int) cursor;
            cursor += (long) posCount[k] * 12L;
            if (uv) {
                uvOffset[k] = (int) cursor;
                cursor += (long) posCount[k] * 8L;
            } else {
                uvOffset[k] = -1;
            }
            idxOffset[k] = (int) cursor;
            cursor += (long) mesh.triangleCount() * 3L * indexSize[k];
            // 每个 bufferView 都要 4 字节对齐：u32 索引是硬要求，u16 也统一对齐省心
            cursor = (cursor + 3L) & ~3L;
            if (cursor > Integer.MAX_VALUE - 16L) {
                throw new IllegalArgumentException("场景太大：导出的二进制数据超过 2GB 上限");
            }
        }
        int binTotal = (int) cursor;
        byte[] bin = new byte[binTotal];
        // 每个网格的世界坐标包围盒：写进 POSITION accessor 的 min/max（glTF 规范要求）
        float[] bounds = new float[count * 6];

        // 第二遍：把顶点乘世界矩阵写进 BIN，再写索引（带 UV 时同时写展开后的 uv 与顺序索引）
        for (int k = 0; k < count; k++) {
            int meshIndex = picked[k];
            MeshData mesh = meshes.get(meshIndex);
            Mat4 transform = transformAt(transforms, meshIndex);
            String name = safeName(names.get(meshIndex));

            int posBase = posOffset[k];
            float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
            float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
            int size = indexSize[k];
            int idxBase = idxOffset[k];
            int triangleCount = mesh.triangleCount();

            if (hasUv[k]) {
                int corners = mesh.tri.length;
                int uvBase = uvOffset[k];
                for (int c = 0; c < corners; c++) {
                    int vi = mesh.tri[c] & 0xFFFF;
                    Vec3 p = transform.transformPoint(mesh.vertex(vi));
                    requireFinite(p, name);
                    int at = posBase + c * 12;
                    writeFloatLE(bin, at, p.x);
                    writeFloatLE(bin, at + 4, p.y);
                    writeFloatLE(bin, at + 8, p.z);
                    if (p.x < minX) minX = p.x;
                    if (p.y < minY) minY = p.y;
                    if (p.z < minZ) minZ = p.z;
                    if (p.x > maxX) maxX = p.x;
                    if (p.y > maxY) maxY = p.y;
                    if (p.z > maxZ) maxZ = p.z;
                    // UV 是左上原点（与 glTF 一致），原样写，不翻转
                    float u = mesh.uv[c * 2];
                    float v = mesh.uv[c * 2 + 1];
                    if (!isFinite(u) || !isFinite(v)) {
                        throw new IllegalArgumentException("网格「" + name
                                + "」的纹理坐标不是有效数字");
                    }
                    int uat = uvBase + c * 8;
                    writeFloatLE(bin, uat, u);
                    writeFloatLE(bin, uat + 4, v);
                }
                // 展开后索引就是 0,1,2,...；u16/u32 由 maxIndex 决定
                for (int c = 0; c < corners; c++) {
                    int at = idxBase + c * size;
                    if (size == 2) {
                        bin[at] = (byte) (c & 0xFF);
                        bin[at + 1] = (byte) ((c >> 8) & 0xFF);
                    } else {
                        writeIntLE(bin, at, c);
                    }
                }
            } else {
                for (int v = 0; v < mesh.vertexCount(); v++) {
                    Vec3 p = transform.transformPoint(mesh.vertex(v));
                    requireFinite(p, name);
                    int at = posBase + v * 12;
                    writeFloatLE(bin, at, p.x);
                    writeFloatLE(bin, at + 4, p.y);
                    writeFloatLE(bin, at + 8, p.z);
                    if (p.x < minX) minX = p.x;
                    if (p.y < minY) minY = p.y;
                    if (p.z < minZ) minZ = p.z;
                    if (p.x > maxX) maxX = p.x;
                    if (p.y > maxY) maxY = p.y;
                    if (p.z > maxZ) maxZ = p.z;
                }
                for (int t = 0; t < triangleCount; t++) {
                    int triBase = t * 3;
                    for (int n = 0; n < 3; n++) {
                        int index = mesh.tri[triBase + n] & 0xFFFF;
                        int at = idxBase + (triBase + n) * size;
                        if (size == 2) {
                            bin[at] = (byte) (index & 0xFF);
                            bin[at + 1] = (byte) ((index >> 8) & 0xFF);
                        } else {
                            writeIntLE(bin, at, index);
                        }
                    }
                }
            }
            int b = k * 6;
            bounds[b] = minX;
            bounds[b + 1] = minY;
            bounds[b + 2] = minZ;
            bounds[b + 3] = maxX;
            bounds[b + 4] = maxY;
            bounds[b + 5] = maxZ;
        }

        // accessor / bufferView 编号：带 UV 的网格占 3 个（POSITION, indices, TEXCOORD_0），
        // 不带 UV 的仍占 2 个（POSITION, indices），所以编号不能再用 k*2，按顺序累加
        int[] accBase = new int[count];
        int[] viewBase = new int[count];
        int acc = 0;
        int view = 0;
        for (int k = 0; k < count; k++) {
            accBase[k] = acc;
            viewBase[k] = view;
            acc += hasUv[k] ? 3 : 2;
            view += hasUv[k] ? 3 : 2;
        }
        String json = buildGltfJson(names, meshes, picked, hasUv, posCount, indexSize,
                posOffset, uvOffset, idxOffset, accBase, viewBase, bounds, binTotal);
        return assembleGlb(json, bin);
    }

    /** 拼 glTF 的 JSON 块。节点不带矩阵：世界坐标已经在几何里了。 */
    private static String buildGltfJson(List<String> names, List<MeshData> meshes, int[] picked,
                                        boolean[] hasUv, int[] posCount, int[] indexSize,
                                        int[] posOffset, int[] uvOffset, int[] idxOffset,
                                        int[] accBase, int[] viewBase,
                                        float[] bounds, int binTotal) {
        int count = picked.length;
        StringBuilder json = new StringBuilder(1024 + count * 512);
        json.append("{\"asset\":{\"version\":\"2.0\",\"generator\":\"XYZ 3D ENGINE\"},");
        json.append("\"scene\":0,");
        json.append("\"scenes\":[{\"nodes\":[");
        for (int k = 0; k < count; k++) {
            if (k > 0) json.append(',');
            json.append(k);
        }
        json.append("]}],");
        json.append("\"nodes\":[");
        for (int k = 0; k < count; k++) {
            if (k > 0) json.append(',');
            json.append("{\"mesh\":").append(k).append(",\"name\":");
            appendJsonString(json, safeName(names.get(picked[k])));
            json.append('}');
        }
        json.append("],");
        json.append("\"meshes\":[");
        for (int k = 0; k < count; k++) {
            if (k > 0) json.append(',');
            json.append("{\"name\":");
            appendJsonString(json, safeName(names.get(picked[k])));
            json.append(",\"primitives\":[{\"attributes\":{\"POSITION\":").append(accBase[k]);
            if (hasUv[k]) json.append(",\"TEXCOORD_0\":").append(accBase[k] + 2);
            json.append("},\"indices\":").append(accBase[k] + 1)
                    .append(",\"mode\":").append(MODE_TRIANGLES).append("}]}");
        }
        json.append("],");
        json.append("\"accessors\":[");
        for (int k = 0; k < count; k++) {
            if (k > 0) json.append(',');
            MeshData mesh = meshes.get(picked[k]);
            int b = k * 6;
            json.append("{\"bufferView\":").append(viewBase[k])
                    .append(",\"componentType\":").append(COMPONENT_F32)
                    .append(",\"count\":").append(posCount[k])
                    .append(",\"type\":\"VEC3\",\"min\":[");
            appendJsonFloat(json, bounds[b]);
            json.append(',');
            appendJsonFloat(json, bounds[b + 1]);
            json.append(',');
            appendJsonFloat(json, bounds[b + 2]);
            json.append("],\"max\":[");
            appendJsonFloat(json, bounds[b + 3]);
            json.append(',');
            appendJsonFloat(json, bounds[b + 4]);
            json.append(',');
            appendJsonFloat(json, bounds[b + 5]);
            json.append("]},");
            json.append("{\"bufferView\":").append(viewBase[k] + 1)
                    .append(",\"componentType\":")
                    .append(indexSize[k] == 2 ? COMPONENT_U16 : COMPONENT_U32)
                    .append(",\"count\":").append(mesh.triangleCount() * 3)
                    .append(",\"type\":\"SCALAR\"}");
            if (hasUv[k]) {
                json.append(",{\"bufferView\":").append(viewBase[k] + 2)
                        .append(",\"componentType\":").append(COMPONENT_F32)
                        .append(",\"count\":").append(posCount[k])
                        .append(",\"type\":\"VEC2\"}");
            }
        }
        json.append("],");
        json.append("\"bufferViews\":[");
        for (int k = 0; k < count; k++) {
            if (k > 0) json.append(',');
            MeshData mesh = meshes.get(picked[k]);
            json.append("{\"buffer\":0,\"byteOffset\":").append(posOffset[k])
                    .append(",\"byteLength\":").append(posCount[k] * 12).append('}');
            json.append(",{\"buffer\":0,\"byteOffset\":").append(idxOffset[k])
                    .append(",\"byteLength\":").append(mesh.triangleCount() * 3 * indexSize[k]).append('}');
            if (hasUv[k]) {
                json.append(",{\"buffer\":0,\"byteOffset\":").append(uvOffset[k])
                        .append(",\"byteLength\":").append(posCount[k] * 8).append('}');
            }
        }
        json.append("],");
        json.append("\"buffers\":[{\"byteLength\":").append(binTotal).append("}]}");
        return json.toString();
    }

    /** 拼 GLB 容器：12 字节文件头 + JSON 块（空格补齐） + BIN 块（0 补齐）。 */
    private static byte[] assembleGlb(String json, byte[] bin) {
        byte[] jsonBytes = json.getBytes(UTF8);
        long jsonPadded = ((long) jsonBytes.length + 3L) & ~3L;
        long total = 12L + 8L + jsonPadded + 8L + bin.length;
        if (jsonPadded > Integer.MAX_VALUE - 64L || total > Integer.MAX_VALUE - 16L) {
            throw new IllegalArgumentException("场景太大：GLB 文件超过 2GB 上限");
        }
        byte[] out = new byte[(int) total];
        writeIntLE(out, 0, GLB_MAGIC);
        writeIntLE(out, 4, GLB_VERSION);
        writeIntLE(out, 8, (int) total);

        int offset = 12;
        writeIntLE(out, offset, (int) jsonPadded);
        writeIntLE(out, offset + 4, CHUNK_JSON);
        offset += 8;
        System.arraycopy(jsonBytes, 0, out, offset, jsonBytes.length);
        // JSON 块规范要求用空格补齐到 4 字节
        for (int i = jsonBytes.length; i < (int) jsonPadded; i++) out[offset + i] = 0x20;
        offset += (int) jsonPadded;

        writeIntLE(out, offset, bin.length);
        writeIntLE(out, offset + 4, CHUNK_BIN);
        offset += 8;
        System.arraycopy(bin, 0, out, offset, bin.length); // BIN 块尾部补 0 已经包含在 byte[] 里
        return out;
    }

    /* ------------------------------------------------------------ 参数与校验 */

    /**
     * 校验三个 List 等长，返回"有三角形可导出"的网格下标；一个都没有时返回 null（空场景）。
     * 三个都传 null 也当空场景；只传了部分 null / 长度不一致是调用方 bug，抛中文错误。
     */
    private static int[] pickExportable(List<String> names, List<MeshData> meshes, List<Mat4> transforms) {
        if (names == null && meshes == null && transforms == null) return null;
        if (names == null || meshes == null || transforms == null) {
            throw new IllegalArgumentException("导出参数不完整：名字、网格、矩阵三个列表都要给（空场景传三个空列表）");
        }
        int total = names.size();
        if (meshes.size() != total || transforms.size() != total) {
            throw new IllegalArgumentException("导出参数长度不一致：名字 " + names.size()
                    + " 个，网格 " + meshes.size() + " 个，矩阵 " + transforms.size() + " 个");
        }
        int[] buffer = new int[total];
        int count = 0;
        for (int i = 0; i < total; i++) {
            MeshData mesh = meshes.get(i);
            if (mesh == null || mesh.vertexCount() == 0 || mesh.triangleCount() == 0) continue;
            buffer[count++] = i;
        }
        if (count == 0) return null;
        int[] picked = new int[count];
        System.arraycopy(buffer, 0, picked, 0, count);
        return picked;
    }

    /** 取世界矩阵；null 当单位矩阵。 */
    private static Mat4 transformAt(List<Mat4> transforms, int index) {
        Mat4 transform = transforms.get(index);
        return transform == null ? IDENTITY : transform;
    }

    /** 校验三角形索引都落在顶点范围内，返回最大索引（决定 GLB 用 u16 还是 u32）。 */
    private static int validateIndices(MeshData mesh, String name) {
        int vertexCount = mesh.vertexCount();
        int maxIndex = 0;
        int triangleCount = mesh.triangleCount();
        for (int t = 0; t < triangleCount; t++) {
            int o = t * 3;
            for (int n = 0; n < 3; n++) {
                int index = mesh.tri[o + n] & 0xFFFF;
                if (index >= vertexCount) {
                    throw new IllegalArgumentException("网格「" + name + "」的三角形索引越界："
                            + index + "（这个网格只有 " + vertexCount + " 个顶点）");
                }
                if (index > maxIndex) maxIndex = index;
            }
        }
        return maxIndex;
    }

    /** 世界坐标必须是有限数，否则写出去就是一坨 NaN，渲染端会整片消失。 */
    private static void requireFinite(Vec3 p, String name) {
        if (!isFinite(p.x) || !isFinite(p.y) || !isFinite(p.z)) {
            throw new IllegalArgumentException("网格「" + name
                    + "」的顶点坐标不是有效数字（世界矩阵里可能有 NaN 或无穷大）");
        }
    }

    private static boolean isFinite(float value) {
        return value == value
                && value != Float.POSITIVE_INFINITY
                && value != Float.NEGATIVE_INFINITY;
    }

    /**
     * 名字里的换行/制表/控制字符统一换成下划线：
     * OBJ 的 "o 名字" 写在一行里，名字带换行会把文件格式拆坏；报错消息也不能多行。
     * 没名字给个"未命名"。
     */
    private static String safeName(String name) {
        if (name == null || name.length() == 0) return "未命名";
        StringBuilder out = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 0x20 || c == 0x7F) out.append('_');
            else out.append(c);
        }
        return out.toString();
    }

    /* ------------------------------------------------------------ JSON 小工具 */

    /** 按 JSON 规则转义字符串（引号、反斜杠、换行、制表、其它控制字符）。 */
    private static void appendJsonString(StringBuilder out, String text) {
        out.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"') {
                out.append("\\\"");
            } else if (c == '\\') {
                out.append("\\\\");
            } else if (c == '\n') {
                out.append("\\n");
            } else if (c == '\r') {
                out.append("\\r");
            } else if (c == '\t') {
                out.append("\\t");
            } else if (c < 0x20) {
                out.append("\\u");
                String hex = Integer.toHexString(c);
                for (int pad = hex.length(); pad < 4; pad++) out.append('0');
                out.append(hex);
            } else {
                out.append(c);
            }
        }
        out.append('"');
    }

    /** JSON 数字：直接用 Float.toString，输出是合法的 JSON 数字（含指数写法）。 */
    private static void appendJsonFloat(StringBuilder out, float value) {
        out.append(Float.toString(value));
    }

    /* ------------------------------------------------------------ 字节小工具 */

    private static void writeIntLE(byte[] data, int offset, int value) {
        data[offset] = (byte) (value & 0xFF);
        data[offset + 1] = (byte) ((value >> 8) & 0xFF);
        data[offset + 2] = (byte) ((value >> 16) & 0xFF);
        data[offset + 3] = (byte) ((value >> 24) & 0xFF);
    }

    private static void writeFloatLE(byte[] data, int offset, float value) {
        writeIntLE(data, offset, Float.floatToIntBits(value));
    }
}
