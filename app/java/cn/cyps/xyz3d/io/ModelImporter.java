package cn.cyps.xyz3d.io;

import cn.cyps.xyz3d.editor.AnimTrack;
import cn.cyps.xyz3d.editor.BoneTrack;
import cn.cyps.xyz3d.editor.EditMesh;
import cn.cyps.xyz3d.editor.RigAnim;
import cn.cyps.xyz3d.editor.Skeleton;
import cn.cyps.xyz3d.engine.Mat4;
import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;

import java.nio.charset.Charset;
import java.util.ArrayList;

/**
 * 模型导入：把 .obj / .glb 的字节解析成编辑器能用的 MeshData。
 *
 * 只做纯 Java 解析，不 import android.*，所以能在桌面 JVM 上直接跑
 * tools/ImporterTest.java 验证。选文件、读字节、弹 toast 都是 ui/EditorActivity 的事。
 *
 * 两种格式走同一条收口链路：
 *   解析出原始顶点/三角形（+ 可选的每角 UV）→ EditMesh.weld 焊接（顺带丢重复点的退化面）→
 *   再丢零面积面和无用顶点 → 归一化（X/Z 居中、minY=0、最大边 1.5）。
 * 归一化放在焊接之后：否则"同一位置多个顶点"会让包围盒在焊接前后不一致。
 * 三角形绕序按文件原样保留，渲染端不裁剪背面，所以不做翻转。
 *
 * UV（v0.13 起）：OBJ 读 vt、GLB 读 TEXCOORD_0，统一转成"每角 2 float、左上原点"的
 * corner uv 并一路带到 MeshData.uv；没有 UV 的模型 uv = null，行为与旧版完全一致。
 *
 * 骨骼/动画（v0.16 起）：importRigged 在 importBytes 之外解析 GLB 的 skin（joints、
 * inverseBindMatrices、JOINTS_0/WEIGHTS_0）和第 1 段 animations 的 rotation 通道，返回
 * MeshData + Skeleton + RigAnim + warning。importBytes 的路径与结果保持不变：即使 GLB 带
 * skin，importBytes 仍按普通网格（焊接 + 归一化）导入。
 *
 * 失败一律抛 IllegalArgumentException，message 是能直接弹 toast 的中文。
 */
public final class ModelImporter {

    /** 进度阶段：解析文件（OBJ 按字符/行、GLB 按三角形推进） */
    public static final int STAGE_PARSE = 0;
    /**
     * 进度阶段：焊接 + 清理 + 归一化（粗粒度：开始 0/total、结束 total/total）。
     * 有可用 skin 的 GLB 跳过焊接/清理（保留原始顶点以对齐权重），只做归一化，但仍走该阶段。
     */
    public static final int STAGE_WELD = 1;

    /**
     * 导入进度回调。stage 见 STAGE_PARSE / STAGE_WELD；done/total 是当前阶段的进度
     * （total 固定 100，done 是整数百分比）。回调只用于展示：抛异常不会影响导入结果。
     * 回调在调用 importBytes 的线程上同步触发（UI 层自己在回调里 post 到主线程）。
     */
    public interface Progress {
        void onProgress(int stage, int done, int total);
    }

    /**
     * importRigged 的返回结果（v0.16）。普通模型也能用，此时 rig / anim / warning 都是 null。
     * 字段只读，方便 UI / 场景层按需取用：
     * - mesh：最终网格；有可用 skin 时保留原始顶点顺序（不焊接、不丢面、不删无用顶点），
     *   只做与旧导入一致的归一化（X/Z 居中、minY=0、最大边 1.5）；
     * - rig：有可用 skin 时的骨架 + 每顶点权重（boneA / boneB / weightA 与 mesh 顶点一一对应，
     *   满足 Skeleton 的不变量；restPos 已变换到归一化后的网格局部空间）；
     * - anim：第 1 段动画里可用的骨骼旋转轨道（BoneTrack，时间秒、欧拉角度 Y→X→Z）；否则 null；
     * - warning：降级/忽略提示（中文，多条用「；」连接）；null 表示没有任何提示。
     */
    public static final class RiggedImport {
        public final MeshData mesh;
        public final Skeleton rig;
        public final RigAnim anim;
        public final String warning;

        RiggedImport(MeshData mesh, Skeleton rig, RigAnim anim, String warning) {
            this.mesh = mesh;
            this.rig = rig;
            this.anim = anim;
            this.warning = warning;
        }

        /** 是否有可用的骨架（rig 非 null 且至少 1 根骨骼）。 */
        public boolean hasRig() {
            return rig != null && rig.bones != null && !rig.bones.isEmpty();
        }

        /** 是否有可用的骨骼动画（anim 非 null 且至少 1 个关键帧）。 */
        public boolean hasAnim() {
            return anim != null && !anim.isEmpty();
        }
    }

    /**
     * 顶点上限。MeshData 的索引用 short 存（0..65534 可用），60000 留出余量；
     * 再大上传 GPU 和撤销栈都吃不消。
     */
    private static final int MAX_VERTICES = 60000;

    /** 三角形上限。40000 面是编辑流畅度的红线（焊接、拾取都是 O(面数)），也保证内存可控。 */
    private static final int MAX_TRIANGLES = 40000;

    /** 归一化后的最大边长：导入的模型统一占编辑器默认网格那么大，不会一导入就跑到视野外。 */
    private static final float NORMALIZE_EDGE = 1.5f;

    /** GLB 文件头魔数，小端字节序下是 'glTF' 的编码。 */
    private static final int GLB_MAGIC = 0x46546C67;

    /** GLB 块类型：JSON（'JSON'）。 */
    private static final int CHUNK_JSON = 0x4E4F534A;

    /** GLB 块类型：BIN（'BIN\0'）。 */
    private static final int CHUNK_BIN = 0x004E4942;

    /** 顶点下标的分量类型（glTF accessor.componentType）。 */
    private static final int COMPONENT_U8 = 5121;
    private static final int COMPONENT_U16 = 5123;
    private static final int COMPONENT_U32 = 5125;
    private static final int COMPONENT_F32 = 5126;

    /** primitive.mode 的 TRIANGLES；其他模式（点/线/strip）没有编辑意义，跳过。 */
    private static final int MODE_TRIANGLES = 4;

    private static final Charset UTF8 = Charset.forName("UTF-8");

    /** OBJ 面 token 里"没有 vt 分量"的哨兵值（Integer.MIN_VALUE 不可能是合法索引）。 */
    private static final int NO_VT = Integer.MIN_VALUE;

    private ModelImporter() {}

    /* ---------------------------------------------------------------- 入口 */

    /**
     * 把 .obj / .glb 的字节解析成可编辑网格。
     * 失败一律抛 IllegalArgumentException，message 是给用户看的中文原因。
     */
    public static MeshData importBytes(byte[] data, String fileName) {
        return importBytes(data, fileName, null);
    }

    /**
     * 同 importBytes(data, fileName)，额外报告导入进度；progress 可为 null。
     * 进度在每个 stage 内单调不减、按整数百分比节流；成功时 STAGE_PARSE 与 STAGE_WELD
     * 都会走到 total/total；失败时允许中途停止回调。
     * 进度回调只做展示：回调里抛 RuntimeException 会被隔离，既不改变导入结果也不改变错误信息；
     * 真正的解析异常照常抛出。
     */
    public static MeshData importBytes(byte[] data, String fileName, Progress progress) {
        if (data == null || data.length == 0) {
            throw new IllegalArgumentException("文件是空的，读不到模型数据");
        }
        ProgressSink sink = new ProgressSink(progress);
        try {
            return dispatch(data, fileName, sink);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            // 兜底：坏文件触发数组越界之类的意外错误也收成中文，UI 层只处理 IllegalArgumentException
            String detail = e.getMessage();
            throw new IllegalArgumentException("模型解析失败："
                    + (detail == null ? e.getClass().getSimpleName() : detail), e);
        }
    }

    /**
     * 带骨骼/动画的导入（v0.16）：在 importBytes 之外解析 GLB 的 skin（joints、
     * inverseBindMatrices、JOINTS_0/WEIGHTS_0）和第 1 段 animations 的 rotation 通道。
     *
     * 与 importBytes 的关系：
     * - importBytes 的行为/结果完全不变（含焊接、dropZeroArea、归一化、烘焙节点世界矩阵），
     *   即使 GLB 带 skin 也照旧按普通网格导入；
     * - importRigged 在没有可用 skin 时直接走 importBytes 同一套网格路径，结果逐字节一致，
     *   rig / anim 为 null；
     * - importRigged 遇到可用 skin 时保留原始顶点（不焊接、不丢面、不删无用顶点），
     *   因为骨架权重按顶点下标绑定，任何重排都会错位；只做与旧导入相同的归一化，
     *   并把关节 restPos 一起变换到归一化后的网格局部空间。
     *
     * 支持范围：GLB 2.0；每个顶点最多 2 根骨骼（从 JOINTS_0 的 4 个影响里取权重最大的 2 根）；
     * LINEAR / STEP 旋转轨道（四元数转欧拉角，度，Y→X→Z，写入 BoneTrack，时间单位秒）；
     * translation / scale / morph 权重动画、CUBICSPLINE 插值不支持（忽略并给 warning）。
     * 失败一律抛 IllegalArgumentException，message 是能直接弹 toast 的中文。
     */
    public static RiggedImport importRigged(byte[] data, String fileName) {
        return importRigged(data, fileName, null);
    }

    /**
     * 同 importRigged(data, fileName)，额外报告导入进度；progress 可为 null。
     * 进度阶段与 importBytes 一致（STAGE_PARSE / STAGE_WELD）；有 skin 时 STAGE_WELD 只做归一化。
     * 回调只用于展示：抛异常不会影响导入结果；真正的解析异常照常抛出。
     */
    public static RiggedImport importRigged(byte[] data, String fileName, Progress progress) {
        if (data == null || data.length == 0) {
            throw new IllegalArgumentException("文件是空的，读不到模型数据");
        }
        ProgressSink sink = new ProgressSink(progress);
        try {
            return dispatchRigged(data, fileName, sink);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            String detail = e.getMessage();
            throw new IllegalArgumentException("模型解析失败："
                    + (detail == null ? e.getClass().getSimpleName() : detail), e);
        }
    }

    /** 带骨骼的按扩展名分发；规则与 dispatch 一致，OBJ 只返回网格（rig/anim 为 null）。 */
    private static RiggedImport dispatchRigged(byte[] data, String fileName, ProgressSink sink) {
        String name = fileName == null ? "" : fileName.toLowerCase();
        if (name.endsWith(".gltf")) {
            throw new IllegalArgumentException("暂不支持 .gltf（只有 JSON，没有内嵌二进制）");
        }
        if (name.endsWith(".obj")) return new RiggedImport(importObj(data, sink), null, null, null);
        if (name.endsWith(".glb")) return importGlbRigged(data, sink);
        if (data.length >= 12 && readIntLE(data, 0) == GLB_MAGIC) return importGlbRigged(data, sink);
        if (looksLikeObj(data)) return new RiggedImport(importObj(data, sink), null, null, null);
        throw new IllegalArgumentException("认不出模型格式：只支持 .obj 和 .glb 文件");
    }

    /** 按扩展名分发；扩展名不认识时再按内容特征猜。 */
    private static MeshData dispatch(byte[] data, String fileName, ProgressSink sink) {
        String name = fileName == null ? "" : fileName.toLowerCase();
        if (name.endsWith(".gltf")) {
            throw new IllegalArgumentException("暂不支持 .gltf（只有 JSON，没有内嵌二进制）");
        }
        if (name.endsWith(".obj")) return importObj(data, sink);
        if (name.endsWith(".glb")) return importGlb(data, sink);
        // 扩展名不认识：先按 GLB 的固定魔数认，再按 OBJ 的文本特征认，最后才报不支持
        if (data.length >= 12 && readIntLE(data, 0) == GLB_MAGIC) return importGlb(data, sink);
        if (looksLikeObj(data)) return importObj(data, sink);
        throw new IllegalArgumentException("认不出模型格式：只支持 .obj 和 .glb 文件");
    }

    /** 扩展名缺失时按内容猜：GLB 有固定魔数；OBJ 是文本，开头应该是 v / f 指令。 */
    private static boolean looksLikeObj(byte[] data) {
        int n = data.length < 512 ? data.length : 512;
        String head = new String(data, 0, n, UTF8);
        if (head.length() > 0 && head.charAt(0) == '\uFEFF') head = head.substring(1);
        int p = 0;
        while (p < head.length()) {
            int e = head.indexOf('\n', p);
            if (e < 0) e = head.length(); // 文件不足 512 字节时最后一行没有换行
            String line = head.substring(p, e);
            p = e + 1;
            int len = line.length();
            if (len > 0 && line.charAt(len - 1) == '\r') line = line.substring(0, len - 1);
            int start = 0;
            while (start < line.length() && isBlank(line.charAt(start))) start++;
            if (start >= line.length()) continue;
            if (line.charAt(start) == '#') continue;
            return startsWithDirective(line, start, 'v') || startsWithDirective(line, start, 'f')
                    || startsWithWord(line, start, "vt");
        }
        return false;
    }

    /* ---------------------------------------------------------------- OBJ */

    /**
     * 解析 OBJ：认 v（顶点）、vt（纹理坐标）和 f（面）；vn/g/o/usemtl/mtllib/s 等全部忽略。
     * 面支持 1 2 3、1/2 3/4 5/6、1//2 3//4 5//6、1/2/3 四种写法，负数索引相对当前已读数量；
     * 超过 3 个顶点的多边形按扇形三角化。
     * UV：vt 的 v 在这里就转成左上约定（1 - v）；vt 正索引允许引用后面才出现的 vt，解析结束后
     * 统一校验；缺 vt 的角在整个模型有 vt 时填 (0, 0)；一个 vt 都没有时 uv = null（旧行为）。
     */
    private static MeshData importObj(byte[] data, ProgressSink sink) {
        String text = new String(data, UTF8);
        if (text.length() > 0 && text.charAt(0) == '\uFEFF') text = text.substring(1);
        RawMesh raw = new RawMesh();
        boolean sawFace = false;
        int lineNo = 0;
        int p = 0;
        int n = text.length();
        sink.parsePercent(0);
        while (p < n) {
            int e = text.indexOf('\n', p);
            if (e < 0) e = n;
            lineNo++;
            String line = text.substring(p, e);
            p = e + 1;
            int len = line.length();
            if (len > 0 && line.charAt(len - 1) == '\r') line = line.substring(0, len - 1);
            int start = 0;
            while (start < line.length() && isBlank(line.charAt(start))) start++;
            if (start < line.length()) {
                char head = line.charAt(start);
                if (head == '#') {
                    // 注释：跳过
                } else if (startsWithWord(line, start, "vt")) {
                    parseObjVt(raw, line, start + 2, lineNo);
                } else if (head == 'v' && startsWithDirective(line, start, 'v')) {
                    parseObjVertex(raw, line, start + 1, lineNo);
                } else if (head == 'f' && startsWithDirective(line, start, 'f')) {
                    sawFace = true;
                    parseObjFace(raw, line, start + 1, lineNo);
                }
                // 其余指令（vn/g/o/usemtl/mtllib/s 等）直接忽略
            }
            // 进度按已消费字符数推进（封顶 99，100 留给 parseComplete）；内部只在整数百分比变化时回调
            if (n > 0) {
                int consumed = p < n ? p : n;
                sink.parsePercent((int) ((long) consumed * 99L / n));
            }
        }
        if (!sawFace) throw new IllegalArgumentException("OBJ 里没有面数据");
        resolveObjUv(raw);
        sink.parseComplete();
        return finish(raw, sink);
    }

    /** 读一行 "v x y z"，多余的第四个分量（w 或顶点色）忽略。 */
    private static void parseObjVertex(RawMesh raw, String line, int from, int lineNo) {
        String[] token = splitTokens(line, from);
        if (token.length < 3) {
            throw new IllegalArgumentException("OBJ 第 " + lineNo + " 行的顶点坐标不完整（需要 x y z 三个数）");
        }
        String what = "OBJ 第 " + lineNo + " 行的顶点坐标";
        float x = parseFloatToken(token[0], what);
        float y = parseFloatToken(token[1], what);
        float z = parseFloatToken(token[2], what);
        if (!isFinite(x) || !isFinite(y) || !isFinite(z)) {
            throw new IllegalArgumentException("OBJ 第 " + lineNo + " 行的顶点坐标不是有效数字");
        }
        raw.addVertex(x, y, z);
    }

    /**
     * 读一行 "vt u v [w]"：可选的 w 忽略；v 立刻转成左上约定（1 - v）存进 raw.vt。
     * 采样时直接 texture(uTexture, vec2(u, v))，和 glTF 的左上原点一致。
     */
    private static void parseObjVt(RawMesh raw, String line, int from, int lineNo) {
        String[] token = splitTokens(line, from);
        if (token.length < 2) {
            throw new IllegalArgumentException("OBJ 第 " + lineNo + " 行的纹理坐标不完整（需要 u v 两个数）");
        }
        String what = "OBJ 第 " + lineNo + " 行的纹理坐标";
        float u = parseFloatToken(token[0], what);
        float v = parseFloatToken(token[1], what);
        if (!isFinite(u) || !isFinite(v)) {
            throw new IllegalArgumentException("OBJ 第 " + lineNo + " 行的纹理坐标不是有效数字");
        }
        raw.addVt(u, 1f - v);
    }

    /** 读一行 "f a b c ..."，扇形三角化：以第一个顶点为公共点连成三角形；同时记下每个角的 vt 引用。 */
    private static void parseObjFace(RawMesh raw, String line, int from, int lineNo) {
        String[] token = splitTokens(line, from);
        if (token.length < 3) {
            throw new IllegalArgumentException("OBJ 第 " + lineNo + " 行的面少于 3 个顶点，无法三角化");
        }
        int currentVertices = raw.vertexCount();
        int currentVts = raw.vtCount();
        int count = token.length;
        int[] vertex = new int[count];
        int[] vtRef = new int[count];
        for (int k = 0; k < count; k++) {
            vertex[k] = parseObjIndex(token[k], currentVertices, lineNo);
            vtRef[k] = parseObjVtRef(token[k], lineNo);
        }
        for (int k = 1; k + 1 < count; k++) {
            raw.addTriangleVt(vertex[0], vertex[k], vertex[k + 1],
                    vtRef[0], vtRef[k], vtRef[k + 1], currentVts, lineNo);
        }
    }

    /**
     * 解析面里的一个顶点索引。只取第一个 '/' 之前的部分，纹理/法线索引不在这里管。
     * 正数从 1 开始；负数表示"从当前顶点往回数"（-1 是最后一个已读入的顶点）。
     */
    private static int parseObjIndex(String token, int currentVertices, int lineNo) {
        int slash = token.indexOf('/');
        String number = slash < 0 ? token : token.substring(0, slash);
        if (number.length() == 0) {
            throw new IllegalArgumentException("OBJ 第 " + lineNo + " 行的面索引为空：" + token);
        }
        int value;
        try {
            value = Integer.parseInt(number);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("OBJ 第 " + lineNo + " 行的面索引不是数字：" + token);
        }
        if (value == 0) {
            throw new IllegalArgumentException("OBJ 第 " + lineNo + " 行的顶点索引是 0，OBJ 的索引从 1 开始");
        }
        int index = value > 0 ? value - 1 : currentVertices + value;
        if (index < 0 || index >= currentVertices) {
            throw new IllegalArgumentException("OBJ 第 " + lineNo + " 行的面引用了不存在的顶点 "
                    + value + "（当前只有 " + currentVertices + " 个顶点）");
        }
        return index;
    }

    /**
     * 解析面 token 里的 vt 引用（第一个 '/' 与第二个 '/' 之间）。
     * 没有 vt 分量（如 "f 1 2 3"、"f 1//1"）返回 NO_VT；数值原样返回，范围留到
     * resolveObjUv 里统一处理 —— 正索引允许引用后面才出现的 vt，负索引按"解析该面时已读到的 vt 数"换算。
     */
    private static int parseObjVtRef(String token, int lineNo) {
        int slash = token.indexOf('/');
        if (slash < 0 || slash + 1 >= token.length()) return NO_VT;
        int end = token.indexOf('/', slash + 1);
        String number = end < 0 ? token.substring(slash + 1) : token.substring(slash + 1, end);
        if (number.length() == 0) return NO_VT;
        int value;
        try {
            value = Integer.parseInt(number);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("OBJ 第 " + lineNo + " 行的纹理索引不是数字：" + token);
        }
        // NO_VT 哨兵值不能被合法数字撞上（否则会被当"缺 vt"静默吞掉）
        if (value == NO_VT) {
            throw new IllegalArgumentException("OBJ 第 " + lineNo + " 行的纹理索引超出范围：" + token);
        }
        return value;
    }

    /**
     * 解析完全部行后统一处理 OBJ 的 vt 引用：
     *  - 整个文件一个 vt 都没有：按旧行为完全忽略 vt 分量（uv = null），
     *    兼容旧测试/旧文件里只写 f v/vt/vn 却没有 vt 行的情况；
     *  - 有 vt：逐角取用并校验范围；缺 vt 的角保持 (0, 0)；越界抛带行号的中文错误。
     */
    private static void resolveObjUv(RawMesh raw) {
        int vtCount = raw.vtCount();
        if (vtCount == 0) return;
        raw.hasUv = true;
        for (int c = 0; c < raw.cornerVtCount; c++) {
            int value = raw.cornerVtRaw[c];
            if (value == NO_VT) continue; // 缺 vt 的角保持 (0, 0)
            int line = raw.cornerVtLine[c];
            int index;
            if (value > 0) {
                index = value - 1;
                if (index >= vtCount) {
                    throw new IllegalArgumentException("OBJ 第 " + line + " 行的纹理索引引用了不存在的 vt "
                            + value + "（当前只有 " + vtCount + " 个纹理坐标）");
                }
            } else if (value == 0) {
                throw new IllegalArgumentException("OBJ 第 " + line
                        + " 行的纹理索引是 0，OBJ 的索引从 1 开始");
            } else {
                int avail = raw.cornerVtAvail[c];
                index = avail + value;
                if (index < 0) {
                    throw new IllegalArgumentException("OBJ 第 " + line + " 行的纹理索引引用了不存在的 vt "
                            + value + "（当前只有 " + avail + " 个纹理坐标）");
                }
            }
            raw.cornerUv[c * 2] = raw.vt[index * 2];
            raw.cornerUv[c * 2 + 1] = raw.vt[index * 2 + 1];
        }
    }

    /* ---------------------------------------------------------------- GLB */

    /**
     * 解析 glTF 2.0 的二进制 .glb：文件头 → 块循环取出 JSON 和 BIN → 从场景节点树
     * 递归收集网格。节点自带矩阵或 TRS 都会算进世界矩阵，所以多节点拼起来的模型
     * 位置关系是对的。只解析三角形列表，压缩扩展明确报错。
     */
    private static MeshData importGlb(byte[] data, ProgressSink sink) {
        GlbContainer glb = readGlb(data);
        return buildFromGltf(glb.root, glb.bin, sink);
    }

    /**
     * 读 GLB 容器：校验文件头，拆出 JSON 块与可选的 BIN 块。
     * importBytes（旧路径）与 importRigged（骨骼路径）共用，错误消息与旧实现逐字一致。
     */
    private static GlbContainer readGlb(byte[] data) {
        if (data.length < 12) {
            throw new IllegalArgumentException("GLB 文件太小，连文件头都不完整");
        }
        if (readIntLE(data, 0) != GLB_MAGIC) {
            throw new IllegalArgumentException("这不是 GLB 文件：文件头魔数不对");
        }
        int version = readIntLE(data, 4);
        if (version != 2) {
            throw new IllegalArgumentException("只支持 glTF 2.0 的 .glb，这个文件的版本号是 " + version);
        }
        int declared = readIntLE(data, 8);
        if (declared < 12 || declared > data.length) {
            throw new IllegalArgumentException("GLB 文件不完整：文件头声明 " + declared
                    + " 字节，实际只有 " + data.length + " 字节");
        }

        Json root = null;
        byte[] bin = null;
        int offset = 12;
        while (offset + 8 <= declared) {
            int chunkLength = readIntLE(data, offset);
            int chunkType = readIntLE(data, offset + 4);
            int chunkStart = offset + 8;
            if (chunkLength < 0 || chunkLength > declared - chunkStart) {
                throw new IllegalArgumentException("GLB 数据块长度越界，文件可能已损坏");
            }
            if (chunkType == CHUNK_JSON && root == null) {
                root = Json.parse(new String(data, chunkStart, chunkLength, UTF8));
            } else if (chunkType == CHUNK_BIN && bin == null) {
                bin = new byte[chunkLength];
                System.arraycopy(data, chunkStart, bin, 0, chunkLength);
            }
            offset = chunkStart + chunkLength;
            // 规范要求每个块 4 字节对齐；个别导出器补的字节不对齐时手动对齐，避免死循环
            int aligned = (offset + 3) & 0xFFFFFFFC;
            if (aligned > declared) break;
            offset = aligned;
        }
        if (root == null) throw new IllegalArgumentException("GLB 里没有 JSON 数据块");
        GlbContainer out = new GlbContainer();
        out.root = root;
        out.bin = bin;
        return out;
    }

    /** 从 glTF 的 JSON 树 + BIN 字节构建网格。 */
    private static MeshData buildFromGltf(Json root, byte[] bin, ProgressSink sink) {
        checkCompression(root);

        Json nodes = root.get("nodes");
        if (nodes != null && !nodes.isArray()) {
            throw new IllegalArgumentException("GLB 的 nodes 字段不是数组，文件格式不对");
        }
        if (nodes == null || nodes.length() == 0) {
            throw new IllegalArgumentException("GLB 里没有可解析的三角形");
        }
        RawMesh raw = new RawMesh();
        boolean[] onStack = new boolean[nodes.length()];
        boolean visited = false;
        // 进度：先粗估三角形总量，addPrimitive 每拼一个三角形推进一步（内部按整数百分比节流）
        WorkCounter work = new WorkCounter(glbTotalTriangles(root));
        sink.parsePercent(0);

        Json scenes = root.get("scenes");
        if (scenes != null && scenes.isArray() && scenes.length() > 0) {
            int sceneIndex = root.optInt("scene", 0);
            if (sceneIndex < 0 || sceneIndex >= scenes.length()) {
                throw new IllegalArgumentException("GLB 的 scene 下标越界：" + sceneIndex);
            }
            Json roots = scenes.at(sceneIndex).get("nodes");
            if (roots != null && roots.isArray()) {
                for (int i = 0; i < roots.length(); i++) {
                    visitNode(root, nodes, bin, roots.at(i).asInt(), new Mat4(), onStack, raw, sink, work);
                    visited = true;
                }
            }
        }
        if (!visited) {
            // 有些导出器不写 scenes/scene：那就把每个节点都当根节点，宁可多解析也不漏模型
            for (int i = 0; i < nodes.length(); i++) {
                visitNode(root, nodes, bin, i, new Mat4(), onStack, raw, sink, work);
            }
        }
        if (raw.triangleCount() == 0) {
            throw new IllegalArgumentException("GLB 里没有可解析的三角形");
        }
        sink.parseComplete();
        return finish(raw, sink);
    }

    /**
     * 粗估 GLB 的三角形总量（给解析阶段进度用）：把所有 mesh 里三角形 primitive 的索引数
     * （没索引就按 POSITION 顶点数）加起来。只服务进度条 —— 任何异常都吞掉返回 0，
     * 绝不能因为进度统计把本来能导入的文件判坏，也不能改变解析结果。
     */
    private static int glbTotalTriangles(Json root) {
        try {
            Json meshes = root.get("meshes");
            if (meshes == null || !meshes.isArray()) return 0;
            Json accessors = root.get("accessors");
            if (accessors == null || !accessors.isArray()) return 0;
            long total = 0L;
            for (int m = 0; m < meshes.length(); m++) {
                Json mesh = meshes.at(m);
                if (mesh == null || !mesh.isObject()) continue;
                Json primitives = mesh.get("primitives");
                if (primitives == null || !primitives.isArray()) continue;
                for (int i = 0; i < primitives.length(); i++) {
                    Json primitive = primitives.at(i);
                    if (primitive == null || !primitive.isObject()) continue;
                    if (primitive.optInt("mode", MODE_TRIANGLES) != MODE_TRIANGLES) continue;
                    int count = 0;
                    Json indicesJson = primitive.get("indices");
                    if (indicesJson != null && indicesJson.isNumber()) {
                        count = accessorCount(accessors, indicesJson.asInt());
                    } else {
                        Json attributes = primitive.get("attributes");
                        Json positionJson = attributes == null || !attributes.isObject()
                                ? null : attributes.get("POSITION");
                        if (positionJson != null && positionJson.isNumber()) {
                            count = accessorCount(accessors, positionJson.asInt());
                        }
                    }
                    total += Math.max(0, count / 3);
                    if (total > 100000000L) return 100000000; // 防御：坏文件别把计数撑爆
                }
            }
            return (int) total;
        } catch (RuntimeException ignored) {
            return 0; // 进度统计失败不影响解析
        }
    }

    /** 取某个 accessor 的 count；下标/字段不合法返回 0（只给进度估算用）。 */
    private static int accessorCount(Json accessors, int index) {
        if (index < 0 || index >= accessors.length()) return 0;
        Json accessor = accessors.at(index);
        if (accessor == null || !accessor.isObject()) return 0;
        return Math.max(0, accessor.optInt("count", 0));
    }

    /** 契约要求：extensionsRequired 里有网格压缩扩展就直接报错，别让用户等一个假成功。 */
    private static void checkCompression(Json root) {
        Json required = root.get("extensionsRequired");
        if (required == null || !required.isArray()) return;
        for (int i = 0; i < required.length(); i++) {
            Json item = required.at(i);
            if (item == null || !item.isString()) continue;
            String name = item.asString();
            if ("KHR_draco_mesh_compression".equals(name)) {
                throw new IllegalArgumentException("这个 GLB 用了 Draco 压缩，暂不支持，请导出未压缩的 GLB");
            }
            if ("KHR_meshopt_compression".equals(name)) {
                throw new IllegalArgumentException("这个 GLB 用了 meshopt 压缩，暂不支持，请导出未压缩的 GLB");
            }
        }
    }

    /** 递归遍历节点树：先算世界矩阵，再收集本节点网格，最后递归子节点。 */
    private static void visitNode(Json root, Json nodes, byte[] bin, int nodeIndex,
                                  Mat4 parentWorld, boolean[] onStack, RawMesh raw,
                                  ProgressSink sink, WorkCounter work) {
        if (nodeIndex < 0 || nodeIndex >= nodes.length()) {
            throw new IllegalArgumentException("GLB 的节点下标越界：" + nodeIndex);
        }
        if (onStack[nodeIndex]) {
            throw new IllegalArgumentException("GLB 的节点层级存在循环引用，无法解析");
        }
        Json node = nodes.at(nodeIndex);
        Mat4 world = parentWorld.mul(localMatrix(node));

        Json meshIndex = node.get("mesh");
        if (meshIndex != null) {
            addMesh(root, bin, meshIndex.asInt(), world, raw, sink, work);
        }
        Json children = node.get("children");
        if (children != null && children.isArray() && children.length() > 0) {
            // 只在递归路径上标记，允许同一个节点被多个父节点引用（实例化）
            onStack[nodeIndex] = true;
            for (int i = 0; i < children.length(); i++) {
                visitNode(root, nodes, bin, children.at(i).asInt(), world, onStack, raw, sink, work);
            }
            onStack[nodeIndex] = false;
        }
    }

    /**
     * 节点的局部矩阵：优先 matrix（16 个 float，列主序）；否则按 T * R * S 组合
     * translation / rotation（四元数 xyzw）/ scale，缺省是单位变换。
     * 顺序不能反：glTF 规定先缩放、再旋转、最后平移。
     */
    private static Mat4 localMatrix(Json node) {
        Json matrix = node.get("matrix");
        if (matrix != null) {
            if (!matrix.isArray() || matrix.length() != 16) {
                throw new IllegalArgumentException("GLB 节点的 matrix 必须是 16 个数字");
            }
            Mat4 m = new Mat4();
            for (int i = 0; i < 16; i++) m.m[i] = (float) matrix.at(i).asDouble();
            return m;
        }
        Mat4 local = new Mat4();
        Json translation = node.get("translation");
        if (translation != null) local = local.mul(Mat4.translation(vec3(translation, "translation")));
        Json rotation = node.get("rotation");
        if (rotation != null) local = local.mul(quaternionMatrix(vec4(rotation, "rotation")));
        Json scale = node.get("scale");
        if (scale != null) local = local.mul(Mat4.scale(vec3(scale, "scale")));
        return local;
    }

    /** 四元数 (x,y,z,w) 转旋转矩阵；先单位化，导出数据有微小误差时模型不会被拉伸。 */
    private static Mat4 quaternionMatrix(float[] q) {
        float x = q[0], y = q[1], z = q[2], w = q[3];
        float length = (float) Math.sqrt(x * x + y * y + z * z + w * w);
        if (length < 1e-6f) return new Mat4(); // 坏数据：当没有旋转
        x /= length;
        y /= length;
        z /= length;
        w /= length;
        float xx = x * x, yy = y * y, zz = z * z;
        float xy = x * y, xz = x * z, yz = y * z;
        float wx = w * x, wy = w * y, wz = w * z;
        Mat4 m = new Mat4();
        m.m[0] = 1f - 2f * (yy + zz);
        m.m[1] = 2f * (xy + wz);
        m.m[2] = 2f * (xz - wy);
        m.m[4] = 2f * (xy - wz);
        m.m[5] = 1f - 2f * (xx + zz);
        m.m[6] = 2f * (yz + wx);
        m.m[8] = 2f * (xz + wy);
        m.m[9] = 2f * (yz - wx);
        m.m[10] = 1f - 2f * (xx + yy);
        return m;
    }

    private static Vec3 vec3(Json array, String what) {
        if (!array.isArray() || array.length() != 3) {
            throw new IllegalArgumentException("GLB 节点的 " + what + " 必须是 3 个数字");
        }
        return new Vec3((float) array.at(0).asDouble(),
                (float) array.at(1).asDouble(),
                (float) array.at(2).asDouble());
    }

    private static float[] vec4(Json array, String what) {
        if (!array.isArray() || array.length() != 4) {
            throw new IllegalArgumentException("GLB 节点的 " + what + " 必须是 4 个数字");
        }
        float[] out = new float[4];
        for (int i = 0; i < 4; i++) out[i] = (float) array.at(i).asDouble();
        return out;
    }

    /** 收集一个 mesh 的所有 primitive。空 mesh 直接跳过（glTF 允许没有 primitives）。 */
    private static void addMesh(Json root, byte[] bin, int meshIndex, Mat4 world, RawMesh raw,
                                ProgressSink sink, WorkCounter work) {
        Json meshes = root.get("meshes");
        if (meshes == null || !meshes.isArray()) {
            throw new IllegalArgumentException("GLB 里没有 meshes 数组");
        }
        if (meshIndex < 0 || meshIndex >= meshes.length()) {
            throw new IllegalArgumentException("GLB 的 mesh 下标越界：" + meshIndex);
        }
        Json primitives = meshes.at(meshIndex).get("primitives");
        if (primitives == null || !primitives.isArray()) return;
        for (int i = 0; i < primitives.length(); i++) {
            addPrimitive(root, bin, primitives.at(i), world, raw, sink, work);
        }
    }

    /**
     * 解析一个 primitive：POSITION 顶点先乘世界矩阵再拼进总网格，indices 可选
     * （没有就按 0,1,2... 顺序）。非三角形模式（点/线/strip）在这里跳过。
     * TEXCOORD_0 可选：有就读出来按角挂上（glTF 已是左上原点，原样用）；
     * 同模型里没 TEXCOORD_0 的 primitive 那些角填 (0, 0)，最终 uv 是否保留看整个模型有没有 UV。
     */
    private static void addPrimitive(Json root, byte[] bin, Json primitive, Mat4 world, RawMesh raw,
                                     ProgressSink sink, WorkCounter work) {
        int mode = primitive.optInt("mode", MODE_TRIANGLES);
        if (mode != MODE_TRIANGLES) return;
        Json attributes = primitive.get("attributes");
        if (attributes == null || !attributes.isObject()) {
            throw new IllegalArgumentException("GLB 的 primitive 缺少 attributes");
        }
        Json positionJson = attributes.get("POSITION");
        if (positionJson == null) {
            throw new IllegalArgumentException("GLB 的 primitive 缺少 POSITION 属性，无法确定顶点");
        }
        AccessorView positions = readAccessor(root, bin, positionJson.asInt(),
                "POSITION", 3, COMPONENT_F32);
        if (positions.count > MAX_VERTICES) throw tooManyVertices(positions.count);

        // 每个三角形的三个顶点（本地下标，越界已在读取时校验）
        int[] corners = readTriangleCorners(root, bin, primitive, positions.count);

        // TEXCOORD_0：可选；数量必须和 POSITION 对上（按顶点下标取），类型支持 F32 / normalized U8 / U16
        float[] texcoord = null;
        Json texJson = attributes.get("TEXCOORD_0");
        if (texJson != null) {
            texcoord = readTexcoord(root, bin, texJson, positions.count);
        }

        // 先按总量做上限检查，超了立刻报错，别白解析几十万个顶点
        int totalTriangles = raw.triangleCount() + corners.length / 3;
        if (totalTriangles > MAX_TRIANGLES) throw tooManyTriangles(totalTriangles);
        int totalVertices = raw.vertexCount() + positions.count;
        if (totalVertices > MAX_VERTICES) throw tooManyVertices(totalVertices);

        int base = raw.vertexCount();
        for (int i = 0; i < positions.count; i++) {
            int o = positions.start + i * positions.stride;
            float x = readFloatLE(bin, o);
            float y = readFloatLE(bin, o + 4);
            float z = readFloatLE(bin, o + 8);
            if (!isFinite(x) || !isFinite(y) || !isFinite(z)) {
                throw new IllegalArgumentException("GLB 的顶点坐标不是有效数字");
            }
            Vec3 p = world.transformPoint(new Vec3(x, y, z));
            raw.addVertex(p.x, p.y, p.z);
        }
        for (int t = 0; t < corners.length; t += 3) {
            int a = corners[t];
            int b = corners[t + 1];
            int c = corners[t + 2];
            int ia = base + a;
            int ib = base + b;
            int ic = base + c;
            if (texcoord == null) {
                raw.addTriangle(ia, ib, ic);
            } else {
                raw.addTriangleUv(ia, ib, ic,
                        texcoord[a * 2], texcoord[a * 2 + 1],
                        texcoord[b * 2], texcoord[b * 2 + 1],
                        texcoord[c * 2], texcoord[c * 2 + 1]);
            }
            work.step(sink);
        }
    }

    /**
     * 读取一个 primitive 的三角形角（本地顶点下标，长度 = 索引数或顶点数，按 3 个一组）。
     * 有 indices 按索引 accessor 读（U8/U16/U32），没有按 0,1,2... 顺序；数量不是 3 的倍数、
     * 索引类型不支持、索引越界都抛中文错误。旧 addPrimitive 与 v0.16 addPrimitiveRigged
     * 共用这一套索引语义，保证两条导入路径的三角形顺序/错误消息一致。
     */
    private static int[] readTriangleCorners(Json root, byte[] bin, Json primitive, int positionCount) {
        AccessorView indices = null;
        int indexCount;
        Json indicesJson = primitive.get("indices");
        if (indicesJson != null) {
            int indexAccessor = indicesJson.asInt();
            int componentType = accessorComponentType(root, indexAccessor, "indices");
            if (componentType != COMPONENT_U8 && componentType != COMPONENT_U16
                    && componentType != COMPONENT_U32) {
                throw new IllegalArgumentException("GLB 的索引数据类型不受支持（componentType="
                        + componentType + "）");
            }
            indices = readAccessor(root, bin, indexAccessor, "indices", 1, componentType);
            indexCount = indices.count;
            if (indexCount % 3 != 0) {
                throw new IllegalArgumentException("GLB 的索引数量不是 3 的倍数：" + indexCount);
            }
        } else {
            indexCount = positionCount;
            if (indexCount % 3 != 0) {
                throw new IllegalArgumentException("GLB 的顶点数量不是 3 的倍数，又没给索引，拼不出三角形");
            }
        }
        int[] corners = new int[indexCount];
        if (indices == null) {
            for (int i = 0; i < indexCount; i++) corners[i] = i;
            return corners;
        }
        for (int i = 0; i < indexCount; i++) {
            long value = readIndex(bin, indices.start + i * indices.stride, indices.componentType);
            if (value >= positionCount) {
                throw new IllegalArgumentException("GLB 的三角形索引越界：这个 primitive 只有 "
                        + positionCount + " 个顶点");
            }
            corners[i] = (int) value;
        }
        return corners;
    }

    /**
     * 把 accessor 展开成"BIN 里的起点 + 步长 + 个数"。glTF 的 accessor 可能指向
     * bufferView 的任意偏移，bufferView 又可能交错存放多个属性，所以不能简单顺序读。
     */
    private static AccessorView readAccessor(Json root, byte[] bin, int accessorIndex, String what,
                                             int expectComponents, int componentType) {
        Json accessors = root.get("accessors");
        if (accessors == null || !accessors.isArray()) {
            throw new IllegalArgumentException("GLB 里没有 accessors 数组");
        }
        if (accessorIndex < 0 || accessorIndex >= accessors.length()) {
            throw new IllegalArgumentException("GLB 的 " + what + " accessor 下标越界：" + accessorIndex);
        }
        Json accessor = accessors.at(accessorIndex);
        int component = accessorComponentType(root, accessorIndex, what);
        if (component != componentType) {
            throw new IllegalArgumentException("GLB 的 " + what + " 数据类型不受支持（componentType="
                    + component + "）");
        }
        String type = accessor.optString("type", "");
        int components = componentsOfType(type);
        if (components != expectComponents) {
            throw new IllegalArgumentException("GLB 的 " + what + " accessor 类型不对：需要 "
                    + expectComponents + " 个分量，实际是 " + type);
        }
        int count = accessor.optInt("count", -1);
        if (count <= 0) {
            throw new IllegalArgumentException("GLB 的 " + what + " 数量不合法：" + count);
        }
        Json viewJson = accessor.get("bufferView");
        if (viewJson == null) {
            throw new IllegalArgumentException("GLB 的 " + what + " 缺少 bufferView（暂不支持 sparse accessor）");
        }
        Json views = root.get("bufferViews");
        if (views == null || !views.isArray()) {
            throw new IllegalArgumentException("GLB 里没有 bufferViews 数组");
        }
        int viewIndex = viewJson.asInt();
        if (viewIndex < 0 || viewIndex >= views.length()) {
            throw new IllegalArgumentException("GLB 的 " + what + " bufferView 下标越界：" + viewIndex);
        }
        Json view = views.at(viewIndex);
        int bufferIndex = view.optInt("buffer", 0);
        if (bufferIndex != 0) {
            throw new IllegalArgumentException("GLB 引用了外部 buffer（buffer=" + bufferIndex
                    + "），暂不支持，请导出成单文件 GLB");
        }
        if (bin == null) {
            throw new IllegalArgumentException("GLB 里没有 BIN 数据块，几何数据无处可读");
        }
        int viewOffset = view.optInt("byteOffset", 0);
        Json viewLengthJson = view.get("byteLength");
        if (viewLengthJson == null) {
            throw new IllegalArgumentException("GLB 的 bufferView 缺少 byteLength");
        }
        int viewLength = viewLengthJson.asInt();
        int accessorOffset = accessor.optInt("byteOffset", 0);
        int elementSize = componentSize(component) * expectComponents;
        int stride = view.optInt("byteStride", elementSize);
        if (stride < elementSize) {
            throw new IllegalArgumentException("GLB 的 bufferView byteStride 太小，数据必然越界");
        }
        // 元素读取范围必须落在 bufferView 内，bufferView 又必须落在 BIN 内；
        // 用 long 算，防止坏文件用超大 count 让 int 溢出绕过检查
        long elementEnd = (long) accessorOffset + (long) (count - 1) * stride + elementSize;
        if (accessorOffset < 0 || viewOffset < 0 || viewLength < 0 || elementEnd > (long) viewLength) {
            throw new IllegalArgumentException("GLB 的 " + what + " 数据超出 bufferView 范围，文件可能已损坏");
        }
        if ((long) viewOffset + (long) viewLength > (long) bin.length) {
            throw new IllegalArgumentException("GLB 的几何数据超出 BIN 块范围，文件可能被截断");
        }
        AccessorView out = new AccessorView();
        out.start = viewOffset + accessorOffset;
        out.stride = stride;
        out.count = count;
        out.componentType = component;
        return out;
    }

    private static int accessorComponentType(Json root, int accessorIndex, String what) {
        Json accessors = root.get("accessors");
        if (accessors == null || !accessors.isArray()) {
            throw new IllegalArgumentException("GLB 里没有 accessors 数组");
        }
        if (accessorIndex < 0 || accessorIndex >= accessors.length()) {
            throw new IllegalArgumentException("GLB 的 " + what + " accessor 下标越界：" + accessorIndex);
        }
        Json componentType = accessors.at(accessorIndex).get("componentType");
        if (componentType == null) {
            throw new IllegalArgumentException("GLB 的 " + what + " accessor 缺少 componentType");
        }
        return componentType.asInt();
    }

    private static boolean accessorNormalized(Json root, int accessorIndex, String what) {
        Json accessors = root.get("accessors");
        if (accessors == null || !accessors.isArray()) {
            throw new IllegalArgumentException("GLB 里没有 accessors 数组");
        }
        if (accessorIndex < 0 || accessorIndex >= accessors.length()) {
            throw new IllegalArgumentException("GLB 的 " + what + " accessor 下标越界：" + accessorIndex);
        }
        Json normalized = accessors.at(accessorIndex).get("normalized");
        return normalized != null && normalized.type() == Json.TYPE_BOOLEAN && normalized.asBoolean();
    }

    /**
     * 读 TEXCOORD_0（VEC2）：F32 直接取；normalized U8/U16 按 1/255、1/65535 归一化。
     * glTF 的 UV 本来就是左上原点（v 向下），原样返回不翻转。
     * 返回长度 = positionCount * 2（按顶点下标取用）；数量与 POSITION 不一致直接报中文错误。
     */
    private static float[] readTexcoord(Json root, byte[] bin, Json texJson, int positionCount) {
        int accessorIndex = texJson.asInt();
        int componentType = accessorComponentType(root, accessorIndex, "TEXCOORD_0");
        if (componentType != COMPONENT_F32 && componentType != COMPONENT_U8
                && componentType != COMPONENT_U16) {
            throw new IllegalArgumentException("GLB 的 TEXCOORD_0 数据类型不受支持（componentType="
                    + componentType + "）");
        }
        if (componentType != COMPONENT_F32 && !accessorNormalized(root, accessorIndex, "TEXCOORD_0")) {
            throw new IllegalArgumentException("GLB 的 TEXCOORD_0 是整数类型但没有标记 normalized，暂不支持");
        }
        AccessorView view = readAccessor(root, bin, accessorIndex, "TEXCOORD_0", 2, componentType);
        if (view.count != positionCount) {
            throw new IllegalArgumentException("GLB 的 TEXCOORD_0 数量（" + view.count
                    + "）与 POSITION（" + positionCount + "）不一致");
        }
        float[] out = new float[positionCount * 2];
        for (int i = 0; i < positionCount; i++) {
            int o = view.start + i * view.stride;
            float u;
            float v;
            if (componentType == COMPONENT_F32) {
                u = readFloatLE(bin, o);
                v = readFloatLE(bin, o + 4);
            } else if (componentType == COMPONENT_U8) {
                u = (bin[o] & 0xFF) / 255f;
                v = (bin[o + 1] & 0xFF) / 255f;
            } else {
                u = readUShortLE(bin, o) / 65535f;
                v = readUShortLE(bin, o + 2) / 65535f;
            }
            if (!isFinite(u) || !isFinite(v)) {
                throw new IllegalArgumentException("GLB 的 TEXCOORD_0 不是有效数字");
            }
            out[i * 2] = u;
            out[i * 2 + 1] = v;
        }
        return out;
    }

    /* ------------------------------------------------- GLB 骨骼 / 动画（v0.16） */

    /**
     * GLB 带骨骼/动画导入入口：先看有没有真正可用的 skin（被网格节点引用、且至少一个
     * 三角形 primitive 带 JOINTS_0 + WEIGHTS_0）。没有就退回旧 importGlb 路径（结果与
     * importBytes 逐字节一致），有才走保留顶点的骨骼管线。
     */
    private static RiggedImport importGlbRigged(byte[] data, ProgressSink sink) {
        GlbContainer glb = readGlb(data);
        return buildRiggedFromGltf(glb.root, glb.bin, sink);
    }

    /**
     * 骨骼管线的总流程：
     * 1) 校验节点层级，算出每个节点的绑定世界矩阵（节点 TRS/matrix 沿父链累乘）；
     * 2) 找被网格节点引用的 skin，解析 joints / inverseBindMatrices，建立骨骼表
     *    （骨骼顺序 = 按 skin 下标升序、skin.joints 顺序去重；父骨骼 = 最近的祖先关节）；
     * 3) 按场景节点顺序收集三角形；带 skin 的 primitive 顶点不烘焙网格节点变换
     *    （glTF 规定 skinned mesh 的节点变换被忽略，顶点与关节同处 skin/世界空间），
     *    未带 skin 的节点照旧烘焙世界矩阵；每顶点把 JOINTS_0 的 4 个影响归并成最多 2 骨；
     * 4) 不焊接/不清理，只归一化（网格与关节 restPos 一起变换）；
     * 5) 解析第 1 段动画的 rotation 通道，写入 RigAnim。
     */
    private static RiggedImport buildRiggedFromGltf(Json root, byte[] bin, ProgressSink sink) {
        checkCompression(root);
        Json nodes = root.get("nodes");
        if (nodes != null && !nodes.isArray()) {
            throw new IllegalArgumentException("GLB 的 nodes 字段不是数组，文件格式不对");
        }
        if (nodes == null || nodes.length() == 0) {
            throw new IllegalArgumentException("GLB 里没有可解析的三角形");
        }
        int nodeCount = nodes.length();
        int[] parentOf = buildParents(nodes, nodeCount);
        Mat4[] world = new Mat4[nodeCount];
        computeNodeWorlds(nodes, parentOf, world);
        int[] roots = sceneRoots(root, nodes, parentOf, nodeCount);
        ArrayList<Integer> order = new ArrayList<Integer>();
        collectVisitOrder(nodes, roots, new boolean[nodeCount], order);

        // 收集被网格节点引用的 skin，并预判是否有任何一个 primitive 带可用的骨骼权重
        Json skins = root.get("skins");
        if (skins != null && !skins.isArray()) {
            throw new IllegalArgumentException("GLB 的 skins 字段不是数组，文件格式不对");
        }
        boolean[] usedSkin = new boolean[skins == null ? 0 : skins.length()];
        boolean anySkinNode = false;
        boolean anySkinnedPrimitive = false;
        for (int k = 0; k < order.size(); k++) {
            int nodeIndex = order.get(k).intValue();
            Json node = nodes.at(nodeIndex);
            Json meshJson = node.get("mesh");
            if (meshJson == null) continue;
            Json skinJson = node.get("skin");
            if (skinJson == null) continue;
            if (skins == null) {
                throw new IllegalArgumentException("GLB 的节点引用了 skin，但文件里没有 skins 数组");
            }
            int skinIndex = skinJson.asInt();
            if (skinIndex < 0 || skinIndex >= skins.length()) {
                throw new IllegalArgumentException("GLB 的 skin 下标越界：" + skinIndex);
            }
            usedSkin[skinIndex] = true;
            anySkinNode = true;
            int meshIndex = meshJson.asInt();
            Json meshes = root.get("meshes");
            if (meshes == null || !meshes.isArray()) {
                throw new IllegalArgumentException("GLB 里没有 meshes 数组");
            }
            if (meshIndex < 0 || meshIndex >= meshes.length()) {
                throw new IllegalArgumentException("GLB 的 mesh 下标越界：" + meshIndex);
            }
            Json primitives = meshes.at(meshIndex).get("primitives");
            if (primitives == null || !primitives.isArray()) continue;
            for (int p = 0; p < primitives.length(); p++) {
                Json primitive = primitives.at(p);
                if (primitive == null || !primitive.isObject()) continue;
                if (primitive.optInt("mode", MODE_TRIANGLES) != MODE_TRIANGLES) continue;
                Json attrs = primitive.get("attributes");
                if (attrs == null || !attrs.isObject()) continue;
                if (attrs.get("JOINTS_0") != null && attrs.get("WEIGHTS_0") != null) {
                    anySkinnedPrimitive = true;
                }
            }
        }

        boolean morphTargets = hasMorphTargets(root);
        if (!anySkinNode || !anySkinnedPrimitive) {
            // 没有可用 skin/权重：走与 importBytes 完全相同的旧网格路径
            Warnings w = new Warnings();
            if (anySkinNode) {
                w.add("模型的 skin 没有可用的 JOINTS_0/WEIGHTS_0 权重，已按普通网格导入");
            } else if (skins != null && skins.length() > 0) {
                w.add("GLB 定义了 skin 但没有网格节点使用，已按普通网格导入");
            }
            if (animationCount(root) > 0) w.add("模型没有可用的骨骼，动画已忽略");
            if (morphTargets) w.add("morph 目标（targets）暂不支持，已忽略");
            MeshData mesh = buildFromGltf(root, bin, sink);
            return new RiggedImport(mesh, null, null, w.text());
        }

        Warnings warnings = new Warnings();
        if (morphTargets) warnings.add("morph 目标（targets）暂不支持，已忽略");
        RigSkeletonData skeleton = buildRigSkeleton(root, bin, nodes, parentOf, world, usedSkin, warnings);

        // 收集几何 + 逐顶点权重。注意：顶点按场景节点 DFS 顺序追加，权重跟在同一个循环里
        // 逐顶点追加，所以 boneA/boneB/weightA 的下标与最终网格顶点严格一一对应。
        RigBuild rb = new RigBuild();
        WorkCounter work = new WorkCounter(glbTotalTriangles(root));
        sink.parsePercent(0);
        Json meshes = root.get("meshes");
        for (int k = 0; k < order.size(); k++) {
            int nodeIndex = order.get(k).intValue();
            Json node = nodes.at(nodeIndex);
            Json meshJson = node.get("mesh");
            if (meshJson == null) continue;
            if (meshes == null || !meshes.isArray()) {
                throw new IllegalArgumentException("GLB 里没有 meshes 数组");
            }
            int meshIndex = meshJson.asInt();
            if (meshIndex < 0 || meshIndex >= meshes.length()) {
                throw new IllegalArgumentException("GLB 的 mesh 下标越界：" + meshIndex);
            }
            Json primitives = meshes.at(meshIndex).get("primitives");
            if (primitives == null || !primitives.isArray()) continue;
            int skinIndex = -1;
            Json skinJson = node.get("skin");
            if (skinJson != null) {
                int si = skinJson.asInt();
                if (si >= 0 && si < skeleton.skinInfos.length && skeleton.skinInfos[si] != null) {
                    skinIndex = si;
                }
            }
            for (int p = 0; p < primitives.length(); p++) {
                addPrimitiveRigged(root, bin, primitives.at(p), world[nodeIndex], skinIndex,
                        rb, skeleton, warnings, sink, work);
            }
        }
        if (rb.raw.triangleCount() == 0) {
            throw new IllegalArgumentException("GLB 里没有可解析的三角形");
        }
        sink.parseComplete();
        Skeleton rig = new Skeleton();
        MeshData mesh = finishRigged(rb, skeleton.bones, rig, sink);
        RigAnim anim = buildRigAnim(root, bin, nodes, parentOf, world,
                skeleton.nodeToBone, skeleton.boneNodes, warnings);
        if (rig.bones.size() > 64) {
            warnings.add("骨骼数 " + rig.bones.size() + " 超过 64，保存工程时骨架可能不会被保留");
        }
        return new RiggedImport(mesh, rig, anim, warnings.text());
    }

    /** 从 children 反推父节点（多个父节点时取先出现的；-1 = 根）。 */
    private static int[] buildParents(Json nodes, int nodeCount) {
        int[] parentOf = new int[nodeCount];
        for (int i = 0; i < nodeCount; i++) parentOf[i] = -1;
        for (int i = 0; i < nodeCount; i++) {
            Json children = nodes.at(i).get("children");
            if (children == null || !children.isArray()) continue;
            for (int c = 0; c < children.length(); c++) {
                int child = children.at(c).asInt();
                if (child < 0 || child >= nodeCount) {
                    throw new IllegalArgumentException("GLB 的节点下标越界：" + child);
                }
                if (parentOf[child] == -1) parentOf[child] = i;
            }
        }
        return parentOf;
    }

    /**
     * 所有节点的绑定世界矩阵：world[i] = world[parentOf[i]] * localMatrix(node i)。
     * 与旧路径一样，节点 matrix 或 TRS 都支持；节点层级有环立即抛中文错误（不会死循环）。
     */
    private static void computeNodeWorlds(Json nodes, int[] parentOf, Mat4[] world) {
        byte[] state = new byte[world.length]; // 0 未算 / 1 递归栈上 / 2 已算
        for (int i = 0; i < world.length; i++) {
            if (world[i] == null) computeNodeWorld(nodes, parentOf, world, state, i);
        }
    }

    private static Mat4 computeNodeWorld(Json nodes, int[] parentOf, Mat4[] world,
                                         byte[] state, int index) {
        if (state[index] == 2) return world[index];
        if (state[index] == 1) {
            throw new IllegalArgumentException("GLB 的节点层级存在循环引用，无法解析");
        }
        state[index] = 1;
        int p = parentOf[index];
        Mat4 parentWorld = p < 0 ? new Mat4() : computeNodeWorld(nodes, parentOf, world, state, p);
        Mat4 result = parentWorld.mul(localMatrix(nodes.at(index)));
        world[index] = result;
        state[index] = 2;
        return result;
    }

    /**
     * 场景根节点：有 scenes/scene 就按它取；没写 scenes 或 scene 没写 nodes 时把没有父节点的
     * 节点当根（这样不会像旧路径那样把子节点又当根重复解析一遍）。下标越界直接报错。
     */
    private static int[] sceneRoots(Json root, Json nodes, int[] parentOf, int nodeCount) {
        Json scenes = root.get("scenes");
        if (scenes != null && scenes.isArray() && scenes.length() > 0) {
            int sceneIndex = root.optInt("scene", 0);
            if (sceneIndex < 0 || sceneIndex >= scenes.length()) {
                throw new IllegalArgumentException("GLB 的 scene 下标越界：" + sceneIndex);
            }
            Json rootsJson = scenes.at(sceneIndex).get("nodes");
            if (rootsJson != null && rootsJson.isArray() && rootsJson.length() > 0) {
                int[] roots = new int[rootsJson.length()];
                for (int i = 0; i < roots.length; i++) {
                    roots[i] = rootsJson.at(i).asInt();
                    if (roots[i] < 0 || roots[i] >= nodeCount) {
                        throw new IllegalArgumentException("GLB 的节点下标越界：" + roots[i]);
                    }
                }
                return roots;
            }
        }
        int count = 0;
        for (int i = 0; i < nodeCount; i++) {
            if (parentOf[i] < 0) count++;
        }
        int[] roots = new int[count];
        int at = 0;
        for (int i = 0; i < nodeCount; i++) {
            if (parentOf[i] < 0) roots[at++] = i;
        }
        return roots;
    }

    /** 场景节点 DFS 前序（每个节点只进一次；先父后子，几何/骨骼顺序确定）。 */
    private static void collectVisitOrder(Json nodes, int[] roots, boolean[] visited,
                                          ArrayList<Integer> order) {
        for (int i = 0; i < roots.length; i++) collectNode(nodes, roots[i], visited, order);
    }

    private static void collectNode(Json nodes, int nodeIndex, boolean[] visited,
                                    ArrayList<Integer> order) {
        if (nodeIndex < 0 || nodeIndex >= nodes.length()) {
            throw new IllegalArgumentException("GLB 的节点下标越界：" + nodeIndex);
        }
        if (visited[nodeIndex]) return;
        visited[nodeIndex] = true;
        order.add(Integer.valueOf(nodeIndex));
        Json children = nodes.at(nodeIndex).get("children");
        if (children == null || !children.isArray()) return;
        for (int i = 0; i < children.length(); i++) {
            collectNode(nodes, children.at(i).asInt(), visited, order);
        }
    }

    private static int animationCount(Json root) {
        Json animations = root.get("animations");
        if (animations == null || !animations.isArray()) return 0;
        return animations.length();
    }

    /** 是否有 primitive 带 morph targets（不支持，只用于给 warning；统计失败不影响导入）。 */
    private static boolean hasMorphTargets(Json root) {
        try {
            Json meshes = root.get("meshes");
            if (meshes == null || !meshes.isArray()) return false;
            for (int m = 0; m < meshes.length(); m++) {
                Json mesh = meshes.at(m);
                if (mesh == null || !mesh.isObject()) continue;
                Json primitives = mesh.get("primitives");
                if (primitives == null || !primitives.isArray()) continue;
                for (int p = 0; p < primitives.length(); p++) {
                    Json primitive = primitives.at(p);
                    if (primitive == null || !primitive.isObject()) continue;
                    Json targets = primitive.get("targets");
                    if (targets != null && targets.isArray() && targets.length() > 0) return true;
                }
            }
        } catch (RuntimeException ignored) {
            // 只为提示，统计失败不影响导入
        }
        return false;
    }

    /**
     * 解析用到的 skins，建立骨骼表：
     * - 骨骼下标顺序：按 skin 下标升序、每个 skin 的 joints 顺序；同一关节节点在多个 skin 里
     *   只建一根骨骼（权重里的局部关节下标按各 skin 的 jointBones 映射到同一骨骼）；
     * - 父骨骼 = 节点层级里最近的祖先关节（中间可以隔着 armature 等非关节节点）；
     * - restPos = 节点绑定世界矩阵的平移（任务约定按节点层级 TRS/matrix 计算）；
     * - inverseBindMatrices 会被读取并求逆，与节点绑定世界矩阵交叉校验；不一致/缺失只给
     *   warning，仍按节点绑定姿态绑定（引擎的绑定姿态 = 网格 rest 姿态）。
     */
    private static RigSkeletonData buildRigSkeleton(Json root, byte[] bin, Json nodes, int[] parentOf,
                                                    Mat4[] world, boolean[] usedSkin, Warnings warnings) {
        Json skins = root.get("skins");
        int nodeCount = nodes.length();
        RigSkeletonData data = new RigSkeletonData(nodeCount, skins.length());
        ArrayList<Mat4> ibmInv = new ArrayList<Mat4>();
        for (int s = 0; s < skins.length(); s++) {
            if (!usedSkin[s]) continue;
            Json skin = skins.at(s);
            if (skin == null || !skin.isObject()) {
                throw new IllegalArgumentException("GLB 的 skin 数据格式不对（下标 " + s + "）");
            }
            Json jointsJson = skin.get("joints");
            if (jointsJson == null || !jointsJson.isArray() || jointsJson.length() == 0) {
                throw new IllegalArgumentException("GLB 的 skin 缺少 joints（或 joints 为空），无法绑定骨骼");
            }
            int jointCount = jointsJson.length();
            int[] jointNodes = new int[jointCount];
            for (int j = 0; j < jointCount; j++) {
                int nodeIndex = jointsJson.at(j).asInt();
                if (nodeIndex < 0 || nodeIndex >= nodeCount) {
                    throw new IllegalArgumentException("GLB 的 skin.joints 下标越界：" + nodeIndex);
                }
                jointNodes[j] = nodeIndex;
            }
            Mat4[] ibm = null;
            Json ibmJson = skin.get("inverseBindMatrices");
            if (ibmJson != null) {
                AccessorView view = readAccessor(root, bin, ibmJson.asInt(),
                        "inverseBindMatrices", 16, COMPONENT_F32);
                if (view.count != jointCount) {
                    throw new IllegalArgumentException("GLB 的 inverseBindMatrices 数量（" + view.count
                            + "）与 joints（" + jointCount + "）不一致");
                }
                ibm = new Mat4[jointCount];
                for (int j = 0; j < jointCount; j++) {
                    Mat4 m = new Mat4();
                    for (int k = 0; k < 16; k++) {
                        float v = readFloatLE(bin, view.start + j * view.stride + k * 4);
                        if (!isFinite(v)) {
                            throw new IllegalArgumentException("GLB 的 inverseBindMatrices 不是有效数字");
                        }
                        m.m[k] = v;
                    }
                    ibm[j] = m;
                }
            } else {
                warnings.add("skin 缺少 inverseBindMatrices，已按节点绑定姿态处理");
            }
            int[] jointBones = new int[jointCount];
            for (int j = 0; j < jointCount; j++) {
                int nodeIndex = jointNodes[j];
                int bone = data.nodeToBone[nodeIndex];
                if (bone < 0) {
                    bone = data.bones.size();
                    data.nodeToBone[nodeIndex] = bone;
                    data.boneNodes.add(Integer.valueOf(nodeIndex));
                    data.bones.add(new Skeleton.Bone());
                    ibmInv.add(null);
                }
                jointBones[j] = bone;
                if (ibm != null) {
                    Mat4 inv = ibm[j].invert();
                    Mat4 existing = ibmInv.get(bone);
                    if (existing == null) {
                        ibmInv.set(bone, inv);
                    } else if (!bindMatricesConsistent(existing, inv)) {
                        warnings.add("不同 skin 对同一关节的 inverseBindMatrices 不一致，已采用先出现的绑定矩阵");
                    }
                }
            }
            SkinInfo info = new SkinInfo();
            info.jointNodes = jointNodes;
            info.jointBones = jointBones;
            data.skinInfos[s] = info;
        }

        boolean warnedIbm = false;
        for (int b = 0; b < data.bones.size(); b++) {
            int nodeIndex = data.boneNodes.get(b).intValue();
            Json node = nodes.at(nodeIndex);
            int parentBone = -1;
            int p = parentOf[nodeIndex];
            while (p >= 0) {
                int pb = data.nodeToBone[p];
                if (pb >= 0) {
                    parentBone = pb;
                    break;
                }
                p = parentOf[p];
            }
            Vec3 rest = world[nodeIndex].transformPoint(Vec3.zero());
            if (!isFinite(rest.x) || !isFinite(rest.y) || !isFinite(rest.z)) {
                throw new IllegalArgumentException("GLB 的骨骼绑定位置不是有效数字");
            }
            String name = node.optString("name", "");
            if (name.length() == 0) name = "bone" + b;
            data.bones.set(b, new Skeleton.Bone(name, parentBone, rest));
            Mat4 inv = ibmInv.get(b);
            if (inv != null && !warnedIbm && !bindMatricesConsistent(inv, world[nodeIndex])) {
                warnedIbm = true;
                warnings.add("inverseBindMatrices 与节点绑定姿态不一致，已按节点绑定姿态绑定");
            }
        }
        return data;
    }

    /**
     * 骨骼路径的 primitive 解析：POSITION / 三角形索引 / TEXCOORD_0 与旧 addPrimitive 同一套
     * 规则；额外读 JOINTS_0 / WEIGHTS_0，把每顶点的 4 个影响归并（同一骨骼权重相加）后取
     * 权重最大的 2 根（主 + 次），归一化为主权重 weightA ∈ (0,1]：
     * - 只落 1 根骨骼：boneB = -1、weightA = 1；
     * - 2 根骨骼：boneA = 权重较大者、weightA = w1/(w1+w2)（保证 < 1）；
     * - 没有任何有效权重/关节下标全越界：回退绑定到末尾追加的静态骨（不随动画移动）并 warning；
     * - 同一骨骼出现多次（JOINTS_0 重复下标）：权重先相加再参与排序。
     * 带 skin 的节点按 glTF 规则忽略网格节点变换（顶点保持原样）；不带 skin 的节点照旧
     * 烘焙节点世界矩阵，几何绑定到静态骨。JOINTS_1/WEIGHTS_1 忽略并 warning。
     */
    private static void addPrimitiveRigged(Json root, byte[] bin, Json primitive, Mat4 nodeWorld,
                                           int skinIndex, RigBuild rb, RigSkeletonData skeleton,
                                           Warnings warnings, ProgressSink sink, WorkCounter work) {
        int mode = primitive.optInt("mode", MODE_TRIANGLES);
        if (mode != MODE_TRIANGLES) return;
        Json attributes = primitive.get("attributes");
        if (attributes == null || !attributes.isObject()) {
            throw new IllegalArgumentException("GLB 的 primitive 缺少 attributes");
        }
        Json positionJson = attributes.get("POSITION");
        if (positionJson == null) {
            throw new IllegalArgumentException("GLB 的 primitive 缺少 POSITION 属性，无法确定顶点");
        }
        AccessorView positions = readAccessor(root, bin, positionJson.asInt(),
                "POSITION", 3, COMPONENT_F32);
        if (positions.count > MAX_VERTICES) throw tooManyVertices(positions.count);

        int[] corners = readTriangleCorners(root, bin, primitive, positions.count);

        float[] texcoord = null;
        Json texJson = attributes.get("TEXCOORD_0");
        if (texJson != null) {
            texcoord = readTexcoord(root, bin, texJson, positions.count);
        }

        int totalTriangles = rb.raw.triangleCount() + corners.length / 3;
        if (totalTriangles > MAX_TRIANGLES) throw tooManyTriangles(totalTriangles);
        int totalVertices = rb.raw.vertexCount() + positions.count;
        if (totalVertices > MAX_VERTICES) throw tooManyVertices(totalVertices);

        boolean nodeHasSkin = skinIndex >= 0;
        Json jointsJson = attributes.get("JOINTS_0");
        Json weightsJson = attributes.get("WEIGHTS_0");
        boolean useWeights = nodeHasSkin && jointsJson != null && weightsJson != null;
        if (attributes.get("JOINTS_1") != null || attributes.get("WEIGHTS_1") != null) {
            warnings.add("每个顶点超过 4 根骨骼权重，仅保留权重最大的 2 根");
        }
        int[] jointSlots = null;
        float[] weightValues = null;
        if (useWeights) {
            jointSlots = readJoints4(root, bin, jointsJson, positions.count);
            weightValues = readWeights4(root, bin, weightsJson, positions.count);
        } else if (nodeHasSkin) {
            warnings.add("部分 primitive 缺少 JOINTS_0/WEIGHTS_0，已按静态几何处理");
        }
        SkinInfo skin = useWeights ? skeleton.skinInfos[skinIndex] : null;
        int staticBone = -1;
        if (!useWeights) {
            staticBone = ensureStaticBone(rb, skeleton.bones, warnings,
                    nodeHasSkin ? null : "模型含未绑定骨骼的几何，已绑定到静态骨保持原位");
        }

        int base = rb.raw.vertexCount();
        int[] uniqBone = new int[4];
        float[] uniqWeight = new float[4];
        for (int i = 0; i < positions.count; i++) {
            int o = positions.start + i * positions.stride;
            float x = readFloatLE(bin, o);
            float y = readFloatLE(bin, o + 4);
            float z = readFloatLE(bin, o + 8);
            if (!isFinite(x) || !isFinite(y) || !isFinite(z)) {
                throw new IllegalArgumentException("GLB 的顶点坐标不是有效数字");
            }
            if (nodeHasSkin) {
                // glTF 规则：skinned mesh 节点的变换被忽略，顶点与关节同处 skin/世界空间
                rb.raw.addVertex(x, y, z);
            } else {
                Vec3 p = nodeWorld.transformPoint(new Vec3(x, y, z));
                rb.raw.addVertex(p.x, p.y, p.z);
            }
            if (!useWeights) {
                rb.addBinding(staticBone, -1, 1f);
                continue;
            }
            int o4 = i * 4;
            int uniqCount = 0;
            float invalidWeight = 0f;
            for (int k = 0; k < 4; k++) {
                int slot = jointSlots[o4 + k];
                float w = weightValues[o4 + k];
                if (!isFinite(w)) {
                    invalidWeight += 1f;
                    continue;
                }
                if (w < 0f) {
                    invalidWeight += -w;
                    continue;
                }
                if (w == 0f) continue;
                if (slot < 0 || slot >= skin.jointBones.length) {
                    invalidWeight += w;
                    continue;
                }
                int bone = skin.jointBones[slot];
                int at = -1;
                for (int u = 0; u < uniqCount; u++) {
                    if (uniqBone[u] == bone) {
                        at = u;
                        break;
                    }
                }
                if (at >= 0) {
                    uniqWeight[at] += w;
                } else {
                    uniqBone[uniqCount] = bone;
                    uniqWeight[uniqCount] = w;
                    uniqCount++;
                }
            }
            if (invalidWeight > 0f) {
                warnings.add("部分顶点的权重或关节下标无效，已忽略对应骨骼影响");
            }
            if (uniqCount == 0) {
                staticBone = ensureStaticBone(rb, skeleton.bones, warnings,
                        "部分顶点没有有效骨骼权重，已回退到静态骨保持原位");
                rb.addBinding(staticBone, -1, 1f);
                continue;
            }
            // 按权重从大到小排序（权重相同按下标小者优先，结果确定）
            for (int u = 1; u < uniqCount; u++) {
                int b = uniqBone[u];
                float w = uniqWeight[u];
                int v = u - 1;
                while (v >= 0 && (uniqWeight[v] < w
                        || (uniqWeight[v] == w && uniqBone[v] > b))) {
                    uniqBone[v + 1] = uniqBone[v];
                    uniqWeight[v + 1] = uniqWeight[v];
                    v--;
                }
                uniqBone[v + 1] = b;
                uniqWeight[v + 1] = w;
            }
            float dropped = 0f;
            for (int u = 2; u < uniqCount; u++) dropped += uniqWeight[u];
            if (dropped > 0.05f) {
                warnings.add("部分顶点受 3~4 根骨骼影响，仅保留权重最大的 2 根");
            }
            float w1 = uniqWeight[0];
            if (uniqCount >= 2) {
                int b2 = uniqBone[1];
                float w2 = uniqWeight[1];
                float sum = w1 + w2;
                float wa = isFinite(sum) && sum > 0f ? w1 / sum : 1f;
                if (isFinite(wa) && wa > 0f && wa < 1f) {
                    rb.addBinding(uniqBone[0], b2, wa);
                } else {
                    rb.addBinding(uniqBone[0], -1, 1f);
                }
            } else {
                rb.addBinding(uniqBone[0], -1, 1f);
            }
        }

        // 三角形（与旧 addPrimitive 完全相同的绕序 / UV 约定）
        for (int t = 0; t < corners.length; t += 3) {
            int a = corners[t];
            int b = corners[t + 1];
            int c = corners[t + 2];
            int ia = base + a;
            int ib = base + b;
            int ic = base + c;
            if (texcoord == null) {
                rb.raw.addTriangle(ia, ib, ic);
            } else {
                rb.raw.addTriangleUv(ia, ib, ic,
                        texcoord[a * 2], texcoord[a * 2 + 1],
                        texcoord[b * 2], texcoord[b * 2 + 1],
                        texcoord[c * 2], texcoord[c * 2 + 1]);
            }
            work.step(sink);
        }
    }

    /**
     * 首次需要时在骨骼表末尾追加一根静态骨（parent=-1、restPos=0、无动画轨道），
     * 用于未绑定骨骼的几何（非 skin 节点/权重无效顶点），让它们保持原位且权重仍然合法
     * （SceneModel 的 JSON 校验要求每顶点 boneA ∈ [0, bones.size())）。
     */
    private static int ensureStaticBone(RigBuild rb, ArrayList<Skeleton.Bone> bones, Warnings warnings,
                                        String message) {
        if (rb.staticBone < 0) {
            rb.staticBone = bones.size();
            bones.add(new Skeleton.Bone("static", -1, Vec3.zero()));
        }
        if (message != null) warnings.add(message);
        return rb.staticBone;
    }

    /** 读 JOINTS_0（VEC4，U8/U16/U32）：返回 length = positionCount*4 的局部关节下标（越界值保留，绑定阶段再判）。 */
    private static int[] readJoints4(Json root, byte[] bin, Json accessorJson, int positionCount) {
        int accessorIndex = accessorJson.asInt();
        int componentType = accessorComponentType(root, accessorIndex, "JOINTS_0");
        if (componentType != COMPONENT_U8 && componentType != COMPONENT_U16
                && componentType != COMPONENT_U32) {
            throw new IllegalArgumentException("GLB 的 JOINTS_0 数据类型不受支持（componentType="
                    + componentType + "）");
        }
        AccessorView view = readAccessor(root, bin, accessorIndex, "JOINTS_0", 4, componentType);
        if (view.count != positionCount) {
            throw new IllegalArgumentException("GLB 的 JOINTS_0 数量（" + view.count
                    + "）与 POSITION（" + positionCount + "）不一致");
        }
        int componentSize = componentSize(componentType);
        int[] out = new int[positionCount * 4];
        for (int i = 0; i < positionCount; i++) {
            for (int k = 0; k < 4; k++) {
                long value = readIndex(bin, view.start + i * view.stride + k * componentSize,
                        componentType);
                out[i * 4 + k] = value > Integer.MAX_VALUE ? -1 : (int) value;
            }
        }
        return out;
    }

    /**
     * 读 WEIGHTS_0（VEC4）：F32 直接取；normalized U8/U16 按 1/255、1/65535 归一化。
     * 非有限/负权重不在这里报错，绑定阶段按无效影响忽略并 warning。
     */
    private static float[] readWeights4(Json root, byte[] bin, Json accessorJson, int positionCount) {
        int accessorIndex = accessorJson.asInt();
        int componentType = accessorComponentType(root, accessorIndex, "WEIGHTS_0");
        if (componentType != COMPONENT_F32 && componentType != COMPONENT_U8
                && componentType != COMPONENT_U16) {
            throw new IllegalArgumentException("GLB 的 WEIGHTS_0 数据类型不受支持（componentType="
                    + componentType + "）");
        }
        if (componentType != COMPONENT_F32
                && !accessorNormalized(root, accessorIndex, "WEIGHTS_0")) {
            throw new IllegalArgumentException("GLB 的 WEIGHTS_0 是整数类型但没有标记 normalized，暂不支持");
        }
        AccessorView view = readAccessor(root, bin, accessorIndex, "WEIGHTS_0", 4, componentType);
        if (view.count != positionCount) {
            throw new IllegalArgumentException("GLB 的 WEIGHTS_0 数量（" + view.count
                    + "）与 POSITION（" + positionCount + "）不一致");
        }
        float[] out = new float[positionCount * 4];
        for (int i = 0; i < positionCount; i++) {
            for (int k = 0; k < 4; k++) {
                int o = view.start + i * view.stride + k * componentSize(componentType);
                float w;
                if (componentType == COMPONENT_F32) {
                    w = readFloatLE(bin, o);
                } else if (componentType == COMPONENT_U8) {
                    w = (bin[o] & 0xFF) / 255f;
                } else {
                    w = readUShortLE(bin, o) / 65535f;
                }
                out[i * 4 + k] = w;
            }
        }
        return out;
    }

    /**
     * 带 skin 的收口：不焊接、不丢零面积面、不删无用顶点（权重按顶点下标绑定，重排会错位），
     * 只做与旧导入一致的归一化（X/Z 居中、minY=0、最大边 1.5），并把关节 restPos 一起
     * 变换到归一化后的网格局部空间。进度仍走 STAGE_WELD（0/100 → 100/100）。
     */
    private static MeshData finishRigged(RigBuild rb, ArrayList<Skeleton.Bone> bones,
                                         Skeleton rig, ProgressSink sink) {
        RawMesh raw = rb.raw;
        int vertexCount = raw.vertexCount();
        int triangleCount = raw.triangleCount();
        if (vertexCount == 0) throw new IllegalArgumentException("模型里没有顶点数据");
        if (vertexCount > MAX_VERTICES) throw tooManyVertices(vertexCount);
        if (triangleCount > MAX_TRIANGLES) throw tooManyTriangles(triangleCount);
        if (triangleCount == 0) throw new IllegalArgumentException("模型里没有有效三角形");
        if (rb.bindCount != vertexCount) {
            throw new IllegalArgumentException("模型解析失败：骨骼权重数量与顶点数量不一致");
        }
        sink.weldStart();
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (int i = 0; i < vertexCount; i++) {
            int o = i * 3;
            float x = raw.positions[o];
            float y = raw.positions[o + 1];
            float z = raw.positions[o + 2];
            if (x < minX) minX = x;
            if (y < minY) minY = y;
            if (z < minZ) minZ = z;
            if (x > maxX) maxX = x;
            if (y > maxY) maxY = y;
            if (z > maxZ) maxZ = z;
        }
        float centerX = (minX + maxX) * 0.5f;
        float centerZ = (minZ + maxZ) * 0.5f;
        float dx = maxX - minX;
        float dy = maxY - minY;
        float dz = maxZ - minZ;
        float maxEdge = Math.max(dx, Math.max(dy, dz));
        if (!(maxEdge > 1e-6f)) {
            throw new IllegalArgumentException("模型所有顶点挤在一起，没法归一化");
        }
        float scale = NORMALIZE_EDGE / maxEdge;
        float[] positions = new float[vertexCount * 3];
        for (int i = 0; i < vertexCount; i++) {
            int o = i * 3;
            positions[o] = (raw.positions[o] - centerX) * scale;
            positions[o + 1] = (raw.positions[o + 1] - minY) * scale;
            positions[o + 2] = (raw.positions[o + 2] - centerZ) * scale;
        }
        short[] indices = new short[triangleCount * 3];
        for (int i = 0; i < indices.length; i++) indices[i] = (short) raw.triangles[i];
        // 每角 UV：RawMesh.cornerUv 是带余量的扩容缓冲，必须截到精确长度再交给 MeshData
        // （MeshData 要求 uv.length == tri.length*2，否则整份 UV 会被当无效丢掉）
        float[] cornerUv = null;
        if (raw.hasUv && raw.cornerUvCount == indices.length * 2) {
            cornerUv = new float[indices.length * 2];
            System.arraycopy(raw.cornerUv, 0, cornerUv, 0, cornerUv.length);
        }
        MeshData mesh = new MeshData(positions, indices, cornerUv);

        rig.bones.clear();
        for (int b = 0; b < bones.size(); b++) {
            Skeleton.Bone src = bones.get(b);
            Vec3 rest = src.restPos == null ? Vec3.zero() : src.restPos;
            Vec3 mapped = new Vec3((rest.x - centerX) * scale,
                    (rest.y - minY) * scale,
                    (rest.z - centerZ) * scale);
            rig.bones.add(new Skeleton.Bone(src.name, src.parent, mapped));
        }
        rig.boneA = new int[vertexCount];
        rig.boneB = new int[vertexCount];
        rig.weightA = new float[vertexCount];
        System.arraycopy(rb.boneA, 0, rig.boneA, 0, vertexCount);
        System.arraycopy(rb.boneB, 0, rig.boneB, 0, vertexCount);
        System.arraycopy(rb.weightA, 0, rig.weightA, 0, vertexCount);
        rig.boundVertexCount = vertexCount;
        sink.weldComplete();
        return mesh;
    }

    /**
     * 解析第 1 段动画的 rotation 通道并写入 RigAnim（tracks 下标 = 骨骼下标）。
     *
     * 关键：Skeleton 的 poseRot 是"相对绑定姿态、绕绑定空间轴"的欧拉角增量（度，Y→X→Z），
     * 而 glTF 的 rotation 通道是关节相对父节点的绝对局部旋转。所以不能直接把四元数转欧拉角：
     *   1) 取关节绑定局部旋转 R_bind（节点 rotation 四元数；matrix 节点从矩阵提取）；
     *   2) deltaLocal = R_anim * R_bind^{-1}（相对绑定姿态、在父节点坐标系里的增量）；
     *   3) 用父节点绑定世界旋转 Qp 共轭到网格空间：R_world = Qp * deltaLocal * Qp^{-1}；
     *   4) 从 R_world 提取 Y→X→Z 欧拉角（与 Mat4.rotationEuler 互逆）。
     * 这样"动画值 == 绑定值"时 poseRot 恰好是 0，父骨骼旋转由 Skeleton 的层级矩阵自动继承。
     *
     * 插值：LINEAR → EASE_LINEAR，STEP → EASE_STEP（在 BoneTrack 里按欧拉角分量线性/阶跃插值；
     * 欧拉角逐分量展开到离上一帧最近的一圈以走短弧，但与 glTF 的球面插值仍是不同算法，
     * 大角度/多轴复合旋转的关键帧之间会有差异，属已知限制）。
     * 只导入 animations[0]；多段动画、非骨骼目标、translation/scale/weights 通道、
     * CUBICSPLINE 曲线都忽略并给 warning，不崩。没有任何可用旋转轨道时返回 null。
     */
    private static RigAnim buildRigAnim(Json root, byte[] bin, Json nodes, int[] parentOf, Mat4[] world,
                                        int[] nodeToBone, ArrayList<Integer> boneNodes, Warnings warnings) {
        Json animations = root.get("animations");
        if (animations == null || !animations.isArray() || animations.length() == 0) return null;
        if (animations.length() > 1) {
            warnings.add("GLB 含 " + animations.length() + " 段动画，只导入第 1 段");
        }
        Json anim = animations.at(0);
        if (anim == null || !anim.isObject()) {
            warnings.add("动画数据格式不对，已忽略动画");
            return null;
        }
        Json channels = anim.get("channels");
        Json samplers = anim.get("samplers");
        if (channels == null || !channels.isArray() || samplers == null || !samplers.isArray()) {
            warnings.add("动画缺少 channels/samplers，已忽略动画");
            return null;
        }
        RigAnim out = new RigAnim();
        boolean anyTrack = false;
        boolean warnedNonJoint = false;
        boolean warnedBadTarget = false;
        boolean warnedTranslation = false;
        boolean warnedScale = false;
        boolean warnedWeights = false;
        boolean warnedCubic = false;
        boolean warnedQuat = false;
        boolean warnedTime = false;
        boolean warnedOrder = false;
        for (int c = 0; c < channels.length(); c++) {
            Json channel = channels.at(c);
            if (channel == null || !channel.isObject()) {
                warnedBadTarget = true;
                continue;
            }
            Json target = channel.get("target");
            if (target == null || !target.isObject()) {
                warnedBadTarget = true;
                continue;
            }
            String path = target.optString("path", "");
            if ("weights".equals(path)) {
                warnedWeights = true;
                continue;
            }
            if (!"rotation".equals(path) && !"translation".equals(path) && !"scale".equals(path)) {
                warnedBadTarget = true;
                continue;
            }
            Json nodeJson = target.get("node");
            if (nodeJson == null || !nodeJson.isNumber()) {
                warnedBadTarget = true;
                continue;
            }
            int nodeIndex = nodeJson.asInt();
            if (nodeIndex < 0 || nodeIndex >= nodeToBone.length) {
                warnedBadTarget = true;
                continue;
            }
            int bone = nodeToBone[nodeIndex];
            if (bone < 0) {
                warnedNonJoint = true;
                continue;
            }
            if ("translation".equals(path)) {
                warnedTranslation = true;
                continue;
            }
            if ("scale".equals(path)) {
                warnedScale = true;
                continue;
            }
            Json samplerJson = channel.get("sampler");
            if (samplerJson == null || !samplerJson.isNumber()) {
                warnedBadTarget = true;
                continue;
            }
            int samplerIndex = samplerJson.asInt();
            if (samplerIndex < 0 || samplerIndex >= samplers.length()) {
                throw new IllegalArgumentException("GLB 的动画 sampler 下标越界：" + samplerIndex);
            }
            Json sampler = samplers.at(samplerIndex);
            if (sampler == null || !sampler.isObject()) {
                warnedBadTarget = true;
                continue;
            }
            String interpolation = sampler.optString("interpolation", "LINEAR");
            int ease;
            if ("LINEAR".equals(interpolation)) {
                ease = AnimTrack.EASE_LINEAR;
            } else if ("STEP".equals(interpolation)) {
                ease = AnimTrack.EASE_STEP;
            } else if ("CUBICSPLINE".equals(interpolation)) {
                warnedCubic = true;
                continue;
            } else {
                warnedBadTarget = true;
                continue;
            }
            Json inputJson = sampler.get("input");
            Json outputJson = sampler.get("output");
            if (inputJson == null || !inputJson.isNumber()
                    || outputJson == null || !outputJson.isNumber()) {
                warnedBadTarget = true;
                continue;
            }
            AccessorView input = readAccessor(root, bin, inputJson.asInt(), "动画 input", 1, COMPONENT_F32);
            AccessorView output = readAccessor(root, bin, outputJson.asInt(), "动画 output", 4, COMPONENT_F32);
            if (input.count != output.count) {
                throw new IllegalArgumentException("GLB 的动画关键帧数量不一致：时间 "
                        + input.count + " 个，旋转 " + output.count + " 个");
            }
            int boneNode = boneNodes.get(bone).intValue();
            Mat4 bindLocal = nodeBindRotation(nodes.at(boneNode));
            Mat4 bindLocalInv = transposeRotation(bindLocal);
            int parentNode = parentOf[boneNode];
            Mat4 parentBind = parentNode >= 0 ? rotationPart(world[parentNode]) : new Mat4();
            Mat4 parentBindInv = transposeRotation(parentBind);

            int n = input.count;
            float[] times = new float[n];
            float[] qx = new float[n];
            float[] qy = new float[n];
            float[] qz = new float[n];
            float[] qw = new float[n];
            boolean[] keep = new boolean[n];
            boolean[] badQuat = new boolean[n];
            int keepCount = 0;
            float prevTime = Float.NEGATIVE_INFINITY;
            boolean unsorted = false;
            for (int k = 0; k < n; k++) {
                float t = readFloatLE(bin, input.start + k * input.stride);
                if (!isFinite(t)) {
                    warnedTime = true;
                    continue;
                }
                if (t < 0f) t = 0f;
                if (t < prevTime) unsorted = true;
                prevTime = t;
                int o = output.start + k * output.stride;
                qx[k] = readFloatLE(bin, o);
                qy[k] = readFloatLE(bin, o + 4);
                qz[k] = readFloatLE(bin, o + 8);
                qw[k] = readFloatLE(bin, o + 12);
                float len2 = qx[k] * qx[k] + qy[k] * qy[k] + qz[k] * qz[k] + qw[k] * qw[k];
                if (!isFinite(qx[k]) || !isFinite(qy[k]) || !isFinite(qz[k]) || !isFinite(qw[k])
                        || !isFinite(len2) || !(len2 > 1e-12f)) {
                    // 无效四元数：按"与绑定姿态相同"处理（poseRot 0），不把 NaN 带进骨架
                    warnedQuat = true;
                    badQuat[k] = true;
                }
                times[k] = t;
                keep[k] = true;
                keepCount++;
            }
            if (unsorted) warnedOrder = true;
            if (keepCount == 0) continue;
            // 按时间稳定排序后写键（BoneTrack 要求升序；同刻键交给 putKey 的 1ms 覆盖规则）
            int[] keyOrder = new int[keepCount];
            int at = 0;
            for (int k = 0; k < n; k++) {
                if (keep[k]) keyOrder[at++] = k;
            }
            for (int i = 1; i < keyOrder.length; i++) {
                int key = keyOrder[i];
                int j = i - 1;
                while (j >= 0 && times[keyOrder[j]] > times[key]) {
                    keyOrder[j + 1] = keyOrder[j];
                    j--;
                }
                keyOrder[j + 1] = key;
            }
            // 按时间顺序算欧拉角，并逐分量展开到离上一帧最近的一圈，让 BoneTrack 的
            // 欧拉角线性插值走短弧（例如 0°→120°→240° 而不是 0°→120°→-120°）。
            BoneTrack track = out.ensure(bone);
            float prevX = Float.NaN;
            float prevY = Float.NaN;
            float prevZ = Float.NaN;
            for (int i = 0; i < keyOrder.length; i++) {
                int k = keyOrder[i];
                Vec3 rot;
                if (badQuat[k]) {
                    rot = Vec3.zero();
                } else {
                    Mat4 rAnim = quaternionMatrix(new float[] { qx[k], qy[k], qz[k], qw[k] });
                    Mat4 deltaLocal = rAnim.mul(bindLocalInv);
                    Mat4 rWorld = parentBind.mul(deltaLocal).mul(parentBindInv);
                    rot = eulerYXZ(rWorld);
                }
                float rx = unwrapNear(rot.x, prevX);
                float ry = unwrapNear(rot.y, prevY);
                float rz = unwrapNear(rot.z, prevZ);
                prevX = rx;
                prevY = ry;
                prevZ = rz;
                track.putKey(times[k], new Vec3(rx, ry, rz), ease);
            }
            anyTrack = true;
        }
        if (warnedNonJoint) warnings.add("动画通道的目标节点不是骨骼，已忽略");
        if (warnedBadTarget) warnings.add("部分动画通道格式不完整或插值方式未知，已忽略");
        if (warnedTranslation) warnings.add("骨骼 translation 动画暂不支持，已忽略");
        if (warnedScale) warnings.add("骨骼 scale 动画暂不支持，已忽略");
        if (warnedWeights) warnings.add("morph 权重动画暂不支持，已忽略");
        if (warnedCubic) warnings.add("CUBICSPLINE 动画曲线暂不支持，已忽略");
        if (warnedQuat) warnings.add("动画旋转四元数无效，已按绑定姿态处理");
        if (warnedTime) warnings.add("动画关键帧时间无效，已忽略该关键帧");
        if (warnedOrder) warnings.add("动画关键帧时间未排序，已按时间排序");
        if (!anyTrack) {
            warnings.add("动画没有可用的骨骼旋转通道，已忽略");
            return null;
        }
        return out;
    }

    /**
     * 把欧拉角分量展开到离上一帧最近的一圈（±360° 的整数倍），让关键帧之间线性插值走短弧。
     * 加减 360° 不改变 Mat4.rotationEuler 的旋转结果；prev 为 NaN（首帧）时原样返回。
     */
    private static float unwrapNear(float value, float prev) {
        if (!(prev == prev)) return value;
        float out = value;
        while (out - prev > 180f) out -= 360f;
        while (out - prev < -180f) out += 360f;
        return out;
    }

    /** 节点绑定姿态的局部旋转：matrix 节点从矩阵提旋转；否则 rotation 四元数；都没有 = 单位阵。 */
    private static Mat4 nodeBindRotation(Json node) {
        if (node.get("matrix") != null) return rotationPart(localMatrix(node));
        Json rotation = node.get("rotation");
        if (rotation != null) return quaternionMatrix(vec4(rotation, "rotation"));
        return new Mat4();
    }

    /**
     * 取矩阵的旋转部分（正交化）：列 0 归一化，列 1 去掉列 0 分量后归一化，列 2 = 列 0 × 列 1。
     * 用于从可能带缩放的节点/世界矩阵里提取旋转，供动画增量共轭使用。
     */
    private static Mat4 rotationPart(Mat4 m) {
        float ax = m.m[0], ay = m.m[1], az = m.m[2];
        float alen = (float) Math.sqrt(ax * ax + ay * ay + az * az);
        if (!(alen > 1e-8f) || !isFinite(alen)) {
            ax = 1f;
            ay = 0f;
            az = 0f;
        } else {
            ax /= alen;
            ay /= alen;
            az /= alen;
        }
        float bx = m.m[4], by = m.m[5], bz = m.m[6];
        float dot = ax * bx + ay * by + az * bz;
        bx -= ax * dot;
        by -= ay * dot;
        bz -= az * dot;
        float blen = (float) Math.sqrt(bx * bx + by * by + bz * bz);
        if (!(blen > 1e-8f) || !isFinite(blen)) {
            // 列 0 与列 1 共线：换一个与列 0 垂直的基准方向
            if (Math.abs(ax) < 0.9f) {
                bx = 0f;
                by = 1f;
                bz = 0f;
            } else {
                bx = 1f;
                by = 0f;
                bz = 0f;
            }
            dot = ax * bx + ay * by + az * bz;
            bx -= ax * dot;
            by -= ay * dot;
            bz -= az * dot;
            blen = (float) Math.sqrt(bx * bx + by * by + bz * bz);
        }
        bx /= blen;
        by /= blen;
        bz /= blen;
        Mat4 out = new Mat4();
        out.m[0] = ax;
        out.m[1] = ay;
        out.m[2] = az;
        out.m[4] = bx;
        out.m[5] = by;
        out.m[6] = bz;
        out.m[8] = ay * bz - az * by;
        out.m[9] = az * bx - ax * bz;
        out.m[10] = ax * by - ay * bx;
        return out;
    }

    /** 旋转矩阵的转置（= 逆）；平移/齐次项清零，只保留 3x3 旋转块。 */
    private static Mat4 transposeRotation(Mat4 r) {
        Mat4 out = new Mat4();
        out.m[0] = r.m[0];
        out.m[1] = r.m[4];
        out.m[2] = r.m[8];
        out.m[4] = r.m[1];
        out.m[5] = r.m[5];
        out.m[6] = r.m[9];
        out.m[8] = r.m[2];
        out.m[9] = r.m[6];
        out.m[10] = r.m[10];
        return out;
    }

    /**
     * 从旋转矩阵提取 Y→X→Z 欧拉角（度），与 Mat4.rotationEuler 互逆：
     * R = Ry(y) * Rx(x) * Rz(z)。列主序下 m[col*4+row] = R[row][col]。
     * x 由 R[1][2] 求；万向锁（x = ±90°）时令 z = 0，只保留 y（常规做法，结果确定）。
     */
    private static Vec3 eulerYXZ(Mat4 r) {
        float[] m = r.m;
        float s = -m[9]; // -R[1][2]
        if (s > 1f) s = 1f;
        if (s < -1f) s = -1f;
        float x = (float) Math.asin(s);
        float cx = (float) Math.cos(x);
        float y;
        float z;
        if (Math.abs(cx) > 1e-5f) {
            y = (float) Math.atan2(m[8], m[10]); // R[0][2], R[2][2]
            z = (float) Math.atan2(m[1], m[5]);  // R[1][0], R[1][1]
        } else {
            // 万向锁：x=+90° 时 R00=cos(b-c)、R01=sin(b-c)；x=-90° 时 R00=cos(b+c)、R01=-sin(b+c)。
            // 统一令 z=0（只保留 y），符号随 x 的正负翻转，保证与 R=Ry*Rx*Rz 矩阵等价。
            float sign = s >= 0f ? 1f : -1f;
            y = (float) Math.atan2(sign * m[4], m[0]);
            z = 0f;
        }
        return new Vec3((float) Math.toDegrees(x), (float) Math.toDegrees(y), (float) Math.toDegrees(z));
    }

    /**
     * 判断 inverse(IBM) 与节点绑定世界矩阵是否一致：平移按相对误差 1%，
     * 旋转/缩放/齐次项按 2%。不一致只 warning（以节点绑定姿态为准）。
     */
    private static boolean bindMatricesConsistent(Mat4 a, Mat4 b) {
        float transScale = 1f;
        for (int c = 12; c <= 14; c++) {
            float va = Math.abs(a.m[c]);
            float vb = Math.abs(b.m[c]);
            if (va > transScale) transScale = va;
            if (vb > transScale) transScale = vb;
        }
        for (int c = 12; c <= 14; c++) {
            if (!(Math.abs(a.m[c] - b.m[c]) <= 1e-2f * transScale)) return false;
        }
        int[] upper = { 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 15 };
        float upperScale = 1f;
        for (int k = 0; k < upper.length; k++) {
            float va = Math.abs(a.m[upper[k]]);
            float vb = Math.abs(b.m[upper[k]]);
            if (va > upperScale) upperScale = va;
            if (vb > upperScale) upperScale = vb;
        }
        float tol = 2e-2f * upperScale;
        for (int k = 0; k < upper.length; k++) {
            if (!(Math.abs(a.m[upper[k]] - b.m[upper[k]]) <= tol)) return false;
        }
        return true;
    }

    /** 收集去重后的中文 warning；多条用「；」连接；没有任何提示时 text() 返回 null。 */
    private static final class Warnings {
        private final ArrayList<String> items = new ArrayList<String>();

        void add(String message) {
            if (message == null || message.length() == 0) return;
            if (!items.contains(message)) items.add(message);
        }

        String text() {
            if (items.isEmpty()) return null;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < items.size(); i++) {
                if (i > 0) sb.append('；');
                sb.append(items.get(i));
            }
            return sb.toString();
        }
    }

    /** readGlb 拆出的 JSON 根与（可选的）BIN 字节。 */
    private static final class GlbContainer {
        Json root;
        byte[] bin;
    }

    /** 一个被使用到的 skin：joints 节点列表 + 每个局部关节下标对应的骨骼下标。 */
    private static final class SkinInfo {
        int[] jointNodes;
        int[] jointBones;
    }

    /** 骨骼构建中间数据：bones 先占位，几何收集前填好；之后可能追加静态骨。 */
    private static final class RigSkeletonData {
        final ArrayList<Skeleton.Bone> bones = new ArrayList<Skeleton.Bone>();
        final ArrayList<Integer> boneNodes = new ArrayList<Integer>();
        final int[] nodeToBone;
        final SkinInfo[] skinInfos;

        RigSkeletonData(int nodeCount, int skinCount) {
            nodeToBone = new int[nodeCount];
            for (int i = 0; i < nodeCount; i++) nodeToBone[i] = -1;
            skinInfos = new SkinInfo[skinCount];
        }
    }

    /** 骨骼路径的临时网格 + 逐顶点绑定数组（下标与 raw.positions 的顶点一一对应）。 */
    private static final class RigBuild {
        final RawMesh raw = new RawMesh();
        int[] boneA = new int[64];
        int[] boneB = new int[64];
        float[] weightA = new float[64];
        int bindCount;
        int staticBone = -1;

        void addBinding(int a, int b, float w) {
            if (bindCount >= boneA.length) {
                boneA = growInts(boneA, bindCount + 1);
                boneB = growInts(boneB, bindCount + 1);
                weightA = growFloats(weightA, bindCount + 1);
            }
            boneA[bindCount] = a;
            boneB[bindCount] = b;
            weightA[bindCount] = w;
            bindCount++;
        }
    }

    /* ------------------------------------------------------------ 收口处理 */

    /**
     * 解析结果统一收口：上限检查 → 焊接 → 丢零面积面/无用顶点 → 归一化。
     * 所有格式最后都走这里，保证导入的网格质量一致；有 UV 时每角 uv 一路跟着
     * weld（丢退化面）→ dropZeroArea（丢零面积面）→ normalize（只改位置）保留下来。
     */
    private static MeshData finish(RawMesh raw, ProgressSink sink) {
        int vertexCount = raw.vertexCount();
        int triangleCount = raw.triangleCount();
        if (vertexCount == 0) throw new IllegalArgumentException("模型里没有顶点数据");
        if (vertexCount > MAX_VERTICES) throw tooManyVertices(vertexCount);
        if (triangleCount > MAX_TRIANGLES) throw tooManyTriangles(triangleCount);
        if (triangleCount == 0) throw new IllegalArgumentException("模型里没有有效三角形");

        // 转成 EditMesh.weld 需要的格式：每顶点 6 float（位置 + 法线）。
        // weld 只看位置，法线留 0 即可；注意必须按顶点交错放，不能把位置整段拷贝到前面。
        float[] interleaved = new float[vertexCount * 6];
        for (int i = 0; i < vertexCount; i++) {
            interleaved[i * 6] = raw.positions[i * 3];
            interleaved[i * 6 + 1] = raw.positions[i * 3 + 1];
            interleaved[i * 6 + 2] = raw.positions[i * 3 + 2];
        }
        short[] indices = new short[triangleCount * 3];
        for (int i = 0; i < indices.length; i++) indices[i] = (short) raw.triangles[i];
        // 每角 uv 与 indices 同序（下标 = 角序号 * 2）：长度必须严格等于 indices.length * 2 才带上
        float[] cornerUv = null;
        if (raw.hasUv && raw.cornerUvCount == indices.length * 2) {
            cornerUv = raw.cornerUv;
        }

        // 进度：解析已到 100%，接下来是焊接 + 清理 + 归一化（粗粒度 0/100 → 100/100）
        sink.weldStart();
        MeshData welded = EditMesh.weld(interleaved, indices, Vec3.one(), cornerUv);
        MeshData cleaned = dropZeroArea(welded);
        if (cleaned.triangleCount() == 0) {
            throw new IllegalArgumentException("模型里没有有效三角形");
        }
        MeshData result = normalize(cleaned);
        sink.weldComplete();
        return result;
    }

    /**
     * 过滤零面积三角形，并删掉没被任何三角形引用的顶点。
     *
     * weld 只丢"两个顶点索引相同"的退化面，三点共线（面积 0）它不判，这里补一刀，
     * 否则渲染算法线会得到 (0,0,0) 甚至 NaN。阈值按模型自身尺寸取相对值，
     * 毫米级和公里级的模型都不会被误杀。顺手删无用顶点：OBJ 里常有多余的 v 行，
     * 它们会把归一化用的包围盒撑大，导致模型缩得看不见。
     */
    private static MeshData dropZeroArea(MeshData m) {
        int vertexCount = m.vertexCount();
        int triangleCount = m.triangleCount();
        if (triangleCount == 0) return m;

        float[] bounds = m.bounds();
        float dx = bounds[3] - bounds[0];
        float dy = bounds[4] - bounds[1];
        float dz = bounds[5] - bounds[2];
        float edge = Math.max(dx, Math.max(dy, dz));
        float minArea = 1e-8f * edge * edge;

        int[] kept = new int[triangleCount * 3];
        // 每角 uv 与三角形同序：只有留下的三角形才拷 6 个 float（角顺序不变，所以不用重排）
        float[] keptUv = m.uv == null ? null : new float[triangleCount * 6];
        int keptCount = 0;
        for (int t = 0; t < triangleCount; t++) {
            int o = t * 3;
            int ia = m.tri[o] & 0xFFFF;
            int ib = m.tri[o + 1] & 0xFFFF;
            int ic = m.tri[o + 2] & 0xFFFF;
            if (ia >= vertexCount || ib >= vertexCount || ic >= vertexCount) continue;
            Vec3 a = m.vertex(ia);
            Vec3 b = m.vertex(ib);
            Vec3 c = m.vertex(ic);
            float area = 0.5f * b.sub(a).cross(c.sub(a)).length();
            if (!(area > minArea)) continue; // 面积为 0 或 NaN 的都不要
            kept[keptCount] = ia;
            kept[keptCount + 1] = ib;
            kept[keptCount + 2] = ic;
            if (keptUv != null) {
                int src = o * 2;
                int dst = keptCount * 2;
                keptUv[dst] = m.uv[src];
                keptUv[dst + 1] = m.uv[src + 1];
                keptUv[dst + 2] = m.uv[src + 2];
                keptUv[dst + 3] = m.uv[src + 3];
                keptUv[dst + 4] = m.uv[src + 4];
                keptUv[dst + 5] = m.uv[src + 5];
            }
            keptCount += 3;
        }

        int[] remap = new int[vertexCount];
        for (int i = 0; i < vertexCount; i++) remap[i] = -1;
        int newVertexCount = 0;
        for (int i = 0; i < keptCount; i++) {
            int old = kept[i];
            if (remap[old] < 0) {
                remap[old] = newVertexCount;
                newVertexCount++;
            }
        }
        if (keptCount == triangleCount * 3 && newVertexCount == vertexCount) return m;

        float[] positions = new float[newVertexCount * 3];
        for (int i = 0; i < vertexCount; i++) {
            if (remap[i] < 0) continue;
            int o = remap[i] * 3;
            positions[o] = m.pos[i * 3];
            positions[o + 1] = m.pos[i * 3 + 1];
            positions[o + 2] = m.pos[i * 3 + 2];
        }
        short[] triangles = new short[keptCount];
        for (int i = 0; i < keptCount; i++) triangles[i] = (short) remap[kept[i]];
        if (keptUv != null && keptCount * 2 != keptUv.length) {
            float[] trimmedUv = new float[keptCount * 2];
            System.arraycopy(keptUv, 0, trimmedUv, 0, keptCount * 2);
            keptUv = trimmedUv;
        }
        return new MeshData(positions, triangles, keptUv);
    }

    /**
     * 归一化：X/Z 中心移到 0，最低点 y = 0，最大边缩放到 1.5。
     * 这样不管原始模型是几厘米还是几公里，导入后都正好约占一个默认网格的尺寸，
     * 相机不用调，用户也不用先缩放才能看见。
     */
    private static MeshData normalize(MeshData m) {
        float[] bounds = m.bounds();
        float centerX = (bounds[0] + bounds[3]) * 0.5f;
        float centerZ = (bounds[2] + bounds[5]) * 0.5f;
        float minY = bounds[1];
        float dx = bounds[3] - bounds[0];
        float dy = bounds[4] - bounds[1];
        float dz = bounds[5] - bounds[2];
        float maxEdge = Math.max(dx, Math.max(dy, dz));
        if (!(maxEdge > 1e-6f)) {
            throw new IllegalArgumentException("模型所有顶点挤在一起，没法归一化");
        }
        float scale = NORMALIZE_EDGE / maxEdge;
        float[] positions = new float[m.pos.length];
        for (int i = 0; i < positions.length; i += 3) {
            positions[i] = (m.pos[i] - centerX) * scale;
            positions[i + 1] = (m.pos[i + 1] - minY) * scale;
            positions[i + 2] = (m.pos[i + 2] - centerZ) * scale;
        }
        // 归一化只改位置：三角形与每角 uv 原样复用（uv 与位置无关，不用缩放）
        return new MeshData(positions, m.tri, m.uv);
    }

    private static IllegalArgumentException tooManyVertices(int count) {
        return new IllegalArgumentException("模型太大：" + count + " 个顶点，编辑器上限 " + MAX_VERTICES);
    }

    private static IllegalArgumentException tooManyTriangles(int count) {
        return new IllegalArgumentException("模型太大：" + count + " 个面，编辑器上限 " + MAX_TRIANGLES);
    }

    /* ---------------------------------------------------------------- 小工具 */

    /**
     * 按空白切分一行（从 start 开始），返回的数组里没有空串。
     * 不用 String.split 是因为它有正则开销，且大模型要切几万行。
     */
    private static String[] splitTokens(String line, int start) {
        String[] buffer = new String[16]; // 普通面 3~4 个顶点，16 够绝大多数多边形
        int count = 0;
        int i = start;
        int length = line.length();
        while (i < length) {
            while (i < length && isBlank(line.charAt(i))) i++;
            if (i >= length) break;
            int begin = i;
            while (i < length && !isBlank(line.charAt(i))) i++;
            if (count == buffer.length) {
                String[] bigger = new String[buffer.length * 2];
                System.arraycopy(buffer, 0, bigger, 0, count);
                buffer = bigger;
            }
            buffer[count++] = line.substring(begin, i);
        }
        String[] out = new String[count];
        System.arraycopy(buffer, 0, out, 0, count);
        return out;
    }

    /** 行首是指令词（v / f）且后面一定是空白或行尾，避免把 "veryLongName" 当成 v 指令。 */
    private static boolean startsWithDirective(String line, int at, char directive) {
        if (line.charAt(at) != directive) return false;
        return at + 1 >= line.length() || isBlank(line.charAt(at + 1));
    }

    /** 行首是指令词（如 "vt"）且后面一定是空白或行尾，避免把 "vtexture" 当成 vt 指令。 */
    private static boolean startsWithWord(String line, int at, String word) {
        int n = word.length();
        if (at < 0 || at + n > line.length()) return false;
        for (int i = 0; i < n; i++) {
            if (line.charAt(at + i) != word.charAt(i)) return false;
        }
        return at + n >= line.length() || isBlank(line.charAt(at + n));
    }

    private static boolean isBlank(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n';
    }

    private static boolean isFinite(float value) {
        return value == value
                && value != Float.POSITIVE_INFINITY
                && value != Float.NEGATIVE_INFINITY;
    }

    private static float parseFloatToken(String token, String what) {
        try {
            return Float.parseFloat(token);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(what + " 不是数字：" + token);
        }
    }

    private static int componentsOfType(String type) {
        if ("SCALAR".equals(type)) return 1;
        if ("VEC2".equals(type)) return 2;
        if ("VEC3".equals(type)) return 3;
        if ("VEC4".equals(type)) return 4;
        if ("MAT4".equals(type)) return 16;
        return 0;
    }

    private static int componentSize(int componentType) {
        if (componentType == COMPONENT_U8) return 1;
        if (componentType == COMPONENT_U16) return 2;
        if (componentType == COMPONENT_U32 || componentType == COMPONENT_F32) return 4;
        return 0;
    }

    private static int readIntLE(byte[] data, int offset) {
        if (offset < 0 || offset + 4 > data.length) {
            throw new IllegalArgumentException("读取模型数据越界：文件可能已损坏");
        }
        return (data[offset] & 0xFF)
                | ((data[offset + 1] & 0xFF) << 8)
                | ((data[offset + 2] & 0xFF) << 16)
                | ((data[offset + 3] & 0xFF) << 24);
    }

    private static float readFloatLE(byte[] data, int offset) {
        return Float.intBitsToFloat(readIntLE(data, offset));
    }

    private static long readIndex(byte[] data, int offset, int componentType) {
        if (componentType == COMPONENT_U8) {
            if (offset < 0 || offset >= data.length) {
                throw new IllegalArgumentException("读取模型索引越界：文件可能已损坏");
            }
            return data[offset] & 0xFFL;
        }
        if (componentType == COMPONENT_U16) {
            if (offset < 0 || offset + 2 > data.length) {
                throw new IllegalArgumentException("读取模型索引越界：文件可能已损坏");
            }
            return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8);
        }
        return readIntLE(data, offset) & 0xFFFFFFFFL;
    }

    private static int readUShortLE(byte[] data, int offset) {
        return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8);
    }

    /* ------------------------------------------------------------ 临时结构 */

    /**
     * 进度上报的收口：null 安全、按整数百分比节流、每阶段单调不减、回调异常隔离。
     * 所有进度回调都只走这里 —— 展示层出问题不能打断导入，也不能改变结果或错误信息。
     */
    private static final class ProgressSink {
        private final Progress progress;
        private int lastParse = -1;

        ProgressSink(Progress progress) {
            this.progress = progress;
        }

        /** 解析阶段进度（0..99 为过程，100 由 parseComplete 发）；只在整数百分比变化时回调。 */
        void parsePercent(int pct) {
            if (pct < 0) pct = 0;
            if (pct > 100) pct = 100;
            if (pct <= lastParse) return;
            lastParse = pct;
            emit(STAGE_PARSE, pct, 100);
        }

        /** 解析完成：确保 STAGE_PARSE 收到 100/100。 */
        void parseComplete() {
            parsePercent(100);
        }

        /** 焊接阶段开始：0/100。 */
        void weldStart() {
            emit(STAGE_WELD, 0, 100);
        }

        /** 焊接阶段结束：100/100。 */
        void weldComplete() {
            emit(STAGE_WELD, 100, 100);
        }

        private void emit(int stage, int done, int total) {
            if (progress == null) return;
            try {
                progress.onProgress(stage, done, total);
            } catch (RuntimeException ignored) {
                // 进度回调只用于展示：它抛异常不能打断导入，也不能改变结果/错误信息
            }
        }
    }

    /** GLB 解析进度的"已完成 / 估算总量"计数器；总量为 0（估算失败）时只计数不上报。 */
    private static final class WorkCounter {
        private final int total;
        private int done;

        WorkCounter(int total) {
            this.total = total;
        }

        void step(ProgressSink sink) {
            done++;
            if (total <= 0) return;
            long pct = (long) done * 99L / total;
            if (pct > 99L) pct = 99L; // 节点实例化会让 done 超过估算总量；100 留给 parseComplete
            sink.parsePercent((int) pct);
        }
    }

    /**
     * 解析阶段的临时网格：float 连续存顶点、int 存三角形索引（焊接时再收成 short）。
     * 顺带维护每角 uv（长度 = 角数 * 2，默认 0）以及 OBJ 的 vt 表 / 每角 vt 引用。
     */
    private static final class RawMesh {
        private float[] positions = new float[3 * 64];
        private int positionCount;
        private int[] triangles = new int[3 * 64];
        private int triangleCount;
        /** 每角 2 float（下标 = 角序号 * 2）；cornerUvCount 是已写入的 float 数 */
        private float[] cornerUv = new float[6 * 64];
        private int cornerUvCount;
        /** 整个模型是否有 UV（OBJ 有 vt / GLB 有 TEXCOORD_0 才置 true） */
        boolean hasUv;
        /** OBJ 的 vt 列表：[u, 1 - v] 成对存放（v 已转成左上约定） */
        private float[] vt = new float[2 * 64];
        private int vtCount;
        /** OBJ 面角的 vt 原始引用（NO_VT = 该角没写 vt）；avail = 解析该面时已读到的 vt 数 */
        private int[] cornerVtRaw = new int[3 * 64];
        private int[] cornerVtAvail = new int[3 * 64];
        private int[] cornerVtLine = new int[3 * 64];
        private int cornerVtCount;

        void addVertex(float x, float y, float z) {
            if (positionCount + 3 > positions.length) positions = growFloats(positions, positionCount + 3);
            positions[positionCount++] = x;
            positions[positionCount++] = y;
            positions[positionCount++] = z;
        }

        void addVt(float u, float v) {
            if (vtCount * 2 + 2 > vt.length) vt = growFloats(vt, vtCount * 2 + 2);
            vt[vtCount * 2] = u;
            vt[vtCount * 2 + 1] = v;
            vtCount++;
        }

        void addTriangle(int a, int b, int c) {
            if (triangleCount + 3 > triangles.length) triangles = growInts(triangles, triangleCount + 3);
            triangles[triangleCount++] = a;
            triangles[triangleCount++] = b;
            triangles[triangleCount++] = c;
            if (cornerUvCount + 6 > cornerUv.length) cornerUv = growFloats(cornerUv, cornerUvCount + 6);
            // 新槽位默认 0：没写 UV 的角自然填 (0, 0)
            cornerUvCount += 6;
        }

        /** 带每角 UV 的三角形（GLB）：uv 已是左上原点。 */
        void addTriangleUv(int a, int b, int c,
                           float ua, float va, float ub, float vb, float uc, float vc) {
            addTriangle(a, b, c);
            int o = cornerUvCount - 6;
            cornerUv[o] = ua;
            cornerUv[o + 1] = va;
            cornerUv[o + 2] = ub;
            cornerUv[o + 3] = vb;
            cornerUv[o + 4] = uc;
            cornerUv[o + 5] = vc;
            hasUv = true;
        }

        /** 带 vt 引用的三角形（OBJ）：范围/负索引换算留到 resolveObjUv 里统一校验。 */
        void addTriangleVt(int a, int b, int c, int ra, int rb, int rc, int vtAvailable, int lineNo) {
            addTriangle(a, b, c);
            if (cornerVtCount + 3 > cornerVtRaw.length) {
                cornerVtRaw = growInts(cornerVtRaw, cornerVtCount + 3);
                cornerVtAvail = growInts(cornerVtAvail, cornerVtCount + 3);
                cornerVtLine = growInts(cornerVtLine, cornerVtCount + 3);
            }
            cornerVtRaw[cornerVtCount] = ra;
            cornerVtAvail[cornerVtCount] = vtAvailable;
            cornerVtLine[cornerVtCount] = lineNo;
            cornerVtCount++;
            cornerVtRaw[cornerVtCount] = rb;
            cornerVtAvail[cornerVtCount] = vtAvailable;
            cornerVtLine[cornerVtCount] = lineNo;
            cornerVtCount++;
            cornerVtRaw[cornerVtCount] = rc;
            cornerVtAvail[cornerVtCount] = vtAvailable;
            cornerVtLine[cornerVtCount] = lineNo;
            cornerVtCount++;
        }

        int vertexCount() { return positionCount / 3; }

        int triangleCount() { return triangleCount / 3; }

        int vtCount() { return vtCount; }
    }

    /** accessor 展开后的读取参数。 */
    private static final class AccessorView {
        int start;           // BIN 里的起始字节（已含 bufferView.byteOffset）
        int stride;          // 元素步长（字节）
        int count;           // 元素个数
        int componentType;   // 每个分量的类型
    }

    private static float[] growFloats(float[] old, int min) {
        int capacity = old.length * 2;
        if (capacity < min) capacity = min;
        float[] bigger = new float[capacity];
        System.arraycopy(old, 0, bigger, 0, old.length);
        return bigger;
    }

    private static int[] growInts(int[] old, int min) {
        int capacity = old.length * 2;
        if (capacity < min) capacity = min;
        int[] bigger = new int[capacity];
        System.arraycopy(old, 0, bigger, 0, old.length);
        return bigger;
    }
}
