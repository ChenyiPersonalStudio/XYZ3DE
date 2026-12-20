package cn.cyps.xyz3d.editor;

import cn.cyps.xyz3d.engine.Mat4;
import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;

import java.util.ArrayList;

/**
 * 骨架 + 线性混合蒙皮（LBS）的纯 Java 内核。
 *
 * 定位：v0.14.0「骨架 + 自动蒙皮 + 骨骼关键帧」的地基；v0.13.0 只提供内核与 JVM 测试，
 * 不接 UI / 场景 / 渲染。不 import android，桌面 JVM 可直接跑（tools/SkeletonTest.java）。
 * 接入细节与设计取舍见 RIG-CORE-NOTES.md。
 *
 * 约定：
 * - 骨骼绑定在网格局部空间：restPos 是绑定姿态下关节位置，poseRot 是相对绑定姿态的
 *   欧拉角增量（度，顺序 Y→X→Z，与 Mat4.rotationEuler 一致）。
 * - 每根骨骼的形变矩阵（绑定空间 → 形变后网格局部空间）：
 *     M_i = M_parent * T(restPos_i) * R(poseRot_i) * T(-restPos_i)
 *   根骨骼（parent 不是合法下标 / 指向自己 / 成环的回边）的 M_parent 取单位阵。
 *   子骨骼自动继承父骨骼的旋转与位移。
 * - 每个顶点最多受 2 根骨骼影响：boneA 主骨骼、boneB 次骨骼（-1 = 无次骨骼），
 *   weightA 是主权重（(0,1]），次权重 = 1 - weightA；boneB < 0 时 weightA 必须为 1。
 * - 蒙皮 = 线性混合：p' = wA * (M_A * p) + (1 - wA) * (M_B * p)，p 始终是绑定姿态的原始顶点。
 * - 边界策略：空网格 / 退化权重 / 坏骨骼下标一律不崩；蒙皮时绑定非法的顶点保持原位。
 */
public final class Skeleton {

    /** chain() 允许的最少骨骼数（更小夹到 2） */
    public static final int MIN_BONES = 2;
    /** chain() 允许的最多骨骼数（更大夹到 8） */
    public static final int MAX_BONES = 8;
    /** chain(mesh) 便利重载的默认骨骼数 */
    public static final int DEFAULT_BONES = 3;

    /**
     * 一根骨骼。字段公开（与 AnimTrack.Key / SceneObject 风格一致），方便 SceneModel 直接读写；
     * 改完 restPos 后要重新 autoBind()，改完姿势后可用 resetPose() 一键归零。
     */
    public static final class Bone {
        /** 骨骼名（UI/序列化用；chain 生成 "root"、"bone1"、"bone2"...）；不强制唯一 */
        public String name;
        /** 父骨骼下标；-1 = 根。越界 / 自引用 / 成环的回边按根处理（不崩溃） */
        public int parent;
        /** 绑定姿态下关节在网格局部空间的位置；非有限分量按 0 处理 */
        public Vec3 restPos;
        /** 相对绑定姿态的欧拉角增量（度），绕关节在绑定空间轴旋转；顺序 Y→X→Z；非有限分量按 0 处理 */
        public Vec3 poseRot;

        /** 默认骨骼：无名、根、关节在原点、无姿态增量。 */
        public Bone() {
            this("", -1, Vec3.zero());
        }

        /** 便捷构造：name 为 null 存 ""，restPos 为 null 存原点，poseRot 初始为 0；restPos 存副本。 */
        public Bone(String name, int parent, Vec3 restPos) {
            this.name = name == null ? "" : name;
            this.parent = parent;
            this.restPos = copyOrZero(restPos);
            this.poseRot = Vec3.zero();
        }

        private static Vec3 copyOrZero(Vec3 v) {
            if (v == null) return Vec3.zero();
            return new Vec3(v.x, v.y, v.z);
        }
    }

    /** 骨骼列表；下标即骨骼编号（boneA / boneB / Bone.parent 都引用它）。 */
    public final ArrayList<Bone> bones = new ArrayList<Bone>();

    /** 主骨骼下标（按网格顶点下标）；-1 = 无效绑定。 */
    public int[] boneA = new int[0];
    /** 次骨骼下标；-1 = 无次骨骼（此时 weightA 必须为 1）。 */
    public int[] boneB = new int[0];
    /** 主权重，合法范围 (0,1]；次权重 = 1 - weightA（boneB < 0 时为 0）。 */
    public float[] weightA = new float[0];
    /**
     * 已绑定的顶点数。权重数组通常与之等长；skinPositions 只对下标 < boundVertexCount
     * 且权重/骨骼下标合法的顶点应用蒙皮，其余顶点保持原位。
     * autoBind 后恒等于当时网格的 vertexCount；手动构造权重时务必同步设置。
     */
    public int boundVertexCount = 0;

    /* ============================================================ 骨链生成 */

    /** 沿包围盒最长轴生成默认 3 根等距骨链并自动蒙皮；等价于 chain(mesh, 3)。 */
    public static Skeleton chain(MeshData mesh) {
        return chain(mesh, DEFAULT_BONES);
    }

    /**
     * 沿包围盒最长轴生成一条等距骨链并自动蒙皮。
     *
     * 规则：
     * - 骨骼数夹到 [2, 8]（0/1/负数 → 2，9+ → 8），默认 3。
     * - 最长轴：取包围盒三轴跨度最大者；平局优先 Y，其次 X（即 Y &gt; X &gt; Z）。
     * - 关节等距铺在轴的最小端 → 最大端（含两端点）：第 i 根在 min + (max-min) * i/(count-1)；
     *   另外两轴取包围盒中心，所以骨链在包围盒中轴上而不是角落。
     * - 根（第 0 根）在轴最小端，parent = i-1，名字 "root" / "bone1" / "bone2"...
     * - 空网格 / null / 顶点坐标全非有限：骨链退化到原点（骨骼数仍按夹取后的数量），
     *   权重为空（boundVertexCount = 0），各 API 不崩。
     * - 不修改入参 mesh；生成后立即按新骨架 autoBind(mesh)。
     */
    public static Skeleton chain(MeshData mesh, int boneCount) {
        int count = clampBoneCount(boneCount);
        Skeleton sk = new Skeleton();

        // 自己扫包围盒：只读完整顶点（pos 长度不是 3 的倍数也不越界），并跳过非有限顶点。
        double minX = 0.0, minY = 0.0, minZ = 0.0;
        double maxX = 0.0, maxY = 0.0, maxZ = 0.0;
        boolean any = false;
        if (mesh != null && mesh.pos != null) {
            float[] pos = mesh.pos;
            int vc = mesh.vertexCount();
            for (int v = 0; v < vc; v++) {
                int o = v * 3;
                float x = pos[o], y = pos[o + 1], z = pos[o + 2];
                if (!isFinite(x) || !isFinite(y) || !isFinite(z)) continue;
                if (!any) {
                    minX = maxX = x;
                    minY = maxY = y;
                    minZ = maxZ = z;
                    any = true;
                } else {
                    if (x < minX) minX = x; else if (x > maxX) maxX = x;
                    if (y < minY) minY = y; else if (y > maxY) maxY = y;
                    if (z < minZ) minZ = z; else if (z > maxZ) maxZ = z;
                }
            }
        }

        // 最长轴：平局优先 Y，其次 X（Y > X > Z）。
        double ex = maxX - minX, ey = maxY - minY, ez = maxZ - minZ;
        int axis;
        if (ey >= ex && ey >= ez) axis = 1;
        else if (ex >= ez) axis = 0;
        else axis = 2;

        double cx = minX + (maxX - minX) * 0.5;
        double cy = minY + (maxY - minY) * 0.5;
        double cz = minZ + (maxZ - minZ) * 0.5;
        double lo = axis == 0 ? minX : (axis == 1 ? minY : minZ);
        double hi = axis == 0 ? maxX : (axis == 1 ? maxY : maxZ);

        for (int i = 0; i < count; i++) {
            double u = (double) i / (double) (count - 1);
            float a = (float) (lo + (hi - lo) * u);
            Vec3 rest;
            if (axis == 0) rest = new Vec3(a, (float) cy, (float) cz);
            else if (axis == 1) rest = new Vec3((float) cx, a, (float) cz);
            else rest = new Vec3((float) cx, (float) cy, a);
            String name = i == 0 ? "root" : "bone" + i;
            sk.bones.add(new Bone(name, i - 1, rest));
        }
        sk.autoBind(mesh);
        return sk;
    }

    /** 骨链骨骼数夹取：2..8（NaN 无从谈起，int 越界一律夹到边界）。 */
    public static int clampBoneCount(int count) {
        if (count < MIN_BONES) return MIN_BONES;
        if (count > MAX_BONES) return MAX_BONES;
        return count;
    }

    /* ============================================================ 深拷贝 */

    /**
     * 深拷贝：bones 列表与每个 Bone 都是新对象，restPos / poseRot 各自是新的 Vec3（值相同、不共享）；
     * boneA / boneB / weightA 数组 clone；boundVertexCount 一致。副本与原骨架互不影响
     * （改姿态、改 restPos、改权重、增删骨骼、resetPose 都不会串数据）。
     *
     * 容错：原列表里的 null 骨骼项、null 的 restPos/poseRot、null 权重数组都原样保留（下标对齐不变）。
     * 供 SceneObject.copy()（场景复制/示例工程）、撤销重做、动画快照等使用。
     */
    public Skeleton copy() {
        Skeleton out = new Skeleton();
        out.bones.ensureCapacity(bones.size());
        for (int i = 0; i < bones.size(); i++) {
            Bone src = bones.get(i);
            if (src == null) {
                out.bones.add(null);
                continue;
            }
            Bone b = new Bone();
            b.name = src.name;
            b.parent = src.parent;
            b.restPos = copyVec(src.restPos);
            b.poseRot = copyVec(src.poseRot);
            out.bones.add(b);
        }
        out.boneA = boneA == null ? null : boneA.clone();
        out.boneB = boneB == null ? null : boneB.clone();
        out.weightA = weightA == null ? null : weightA.clone();
        out.boundVertexCount = boundVertexCount;
        return out;
    }

    /* ============================================================ 自动蒙皮 */

    /**
     * 按现有骨骼的 restPos 重新计算每个顶点的权重（不看 poseRot，绑定只取决于绑定姿态）。
     *
     * 算法（每顶点 O(骨骼数)，总 O(顶点数 × 骨骼数)）：
     * 1. 每根骨骼有一段"影响区域"：parent 合法（0..bones.size()-1 且不是自己）时是线段
     *    parent.restPos → restPos；根或 parent 非法时是点 restPos。
     * 2. 顶点到每段的距离取欧氏距离（线段上最近点）；取最近的 2 根骨骼（距离相同取下标小者）。
     * 3. 距离反比归一化：wA = dB / (dA + dB)，wB = dA / (dA + dB) = 1 - wA
     *    （所以最近的主骨骼权重总在 [0.5, 1) 内）。
     * 4. 退化：顶点恰在最近骨骼的影响区域上（dA = 0）→ 只绑主骨骼、weightA = 1、boneB = -1；
     *    只有 1 根骨骼 → 全部绑它、weightA = 1；距离非有限（如顶点坐标 NaN）→ 回退绑骨骼 0、
     *    weightA = 1（保证权重永远合法、有限、确定）。
     *
     * 结果：boneA/boneB/weightA 长度 = 网格顶点数，boundVertexCount = 顶点数；
     * 无骨骼 / 空网格 / null → 清空绑定（长度 0、boundVertexCount = 0）。
     */
    public void autoBind(MeshData mesh) {
        int boneCount = bones.size();
        int vc = mesh == null ? 0 : mesh.vertexCount();
        if (boneCount <= 0 || vc <= 0) {
            clearBindings();
            return;
        }

        // 预取每根骨骼的线段（绑定空间，double 计算避免大坐标平方溢出）。
        double[] ax = new double[boneCount], ay = new double[boneCount], az = new double[boneCount];
        double[] bx = new double[boneCount], by = new double[boneCount], bz = new double[boneCount];
        for (int k = 0; k < boneCount; k++) {
            Bone b = bones.get(k);
            Vec3 rest = safeVec(b == null ? null : b.restPos);
            int p = b == null ? -1 : b.parent;
            Vec3 start = rest;
            if (p >= 0 && p < boneCount && p != k) {
                Bone pb = bones.get(p);
                start = safeVec(pb == null ? null : pb.restPos);
            }
            ax[k] = start.x; ay[k] = start.y; az[k] = start.z;
            bx[k] = rest.x; by[k] = rest.y; bz[k] = rest.z;
        }

        float[] pos = mesh.pos;
        int[] aOut = new int[vc];
        int[] bOut = new int[vc];
        float[] wOut = new float[vc];
        for (int v = 0; v < vc; v++) {
            int o = v * 3;
            double px = pos[o], py = pos[o + 1], pz = pos[o + 2];
            int best = -1, second = -1;
            double dBest = Double.POSITIVE_INFINITY, dSecond = Double.POSITIVE_INFINITY;
            for (int k = 0; k < boneCount; k++) {
                double d = distanceToSegment(px, py, pz,
                        ax[k], ay[k], az[k], bx[k], by[k], bz[k]);
                if (Double.isNaN(d)) d = Double.POSITIVE_INFINITY;
                if (d < dBest) {
                    second = best;
                    dSecond = dBest;
                    best = k;
                    dBest = d;
                } else if (d < dSecond) {
                    second = k;
                    dSecond = d;
                }
            }
            if (best < 0) {
                // 所有骨骼距离都非有限（例如顶点坐标是 NaN）：确定性地回退绑骨骼 0。
                aOut[v] = 0;
                bOut[v] = -1;
                wOut[v] = 1f;
                continue;
            }
            if (second < 0 || !isFinite(dSecond) || dBest <= 0.0) {
                // 只有一根有效骨骼 / 顶点恰好落在主骨骼影响区域上：单骨骼、权重 1。
                aOut[v] = best;
                bOut[v] = -1;
                wOut[v] = 1f;
                continue;
            }
            float w = (float) (dSecond / (dBest + dSecond));
            if (!(w > 0f) || w >= 1f) {
                // 舍入到 1 或异常（理论不会 <=0，因为主骨骼更近所以 w >= 0.5）：退化为单骨骼。
                aOut[v] = best;
                bOut[v] = -1;
                wOut[v] = 1f;
                continue;
            }
            aOut[v] = best;
            bOut[v] = second;
            wOut[v] = w;
        }
        boneA = aOut;
        boneB = bOut;
        weightA = wOut;
        boundVertexCount = vc;
    }

    /* ============================================================ 姿态与矩阵 */

    /** 所有骨骼 poseRot 归零（回到绑定姿态）。空骨骼 / null 项跳过，不崩。 */
    public void resetPose() {
        for (int i = 0; i < bones.size(); i++) {
            Bone b = bones.get(i);
            if (b != null) b.poseRot = Vec3.zero();
        }
    }

    /**
     * 每根骨骼的形变矩阵（绑定空间 → 形变后网格局部空间），下标与 bones 一致。
     * M_i = M_parent * T(restPos_i) * R(poseRot_i) * T(-restPos_i)；
     * 根骨骼以及 parent 非法 / 自引用 / 成环的回边：M_parent 取单位阵（把回边当根，不会死循环）。
     * 绑定姿态（poseRot 全 0）下所有矩阵都是单位阵。每次返回新数组、新 Mat4，改返回值不影响骨架。
     * 实现用递归求父矩阵：递归深度 = 祖先链长度（链式骨骼 = 骨骼数），骨骼数建议 ≤ 64。
     */
    public Mat4[] boneMatrices() {
        int n = bones.size();
        Mat4[] out = new Mat4[n];
        if (n == 0) return out;
        byte[] state = new byte[n]; // 0 = 未算, 1 = 当前递归栈上（用于断环）, 2 = 已算
        for (int i = 0; i < n; i++) {
            if (out[i] == null) computeBoneMatrix(i, out, state);
        }
        return out;
    }

    private Mat4 computeBoneMatrix(int i, Mat4[] out, byte[] state) {
        if (state[i] == 2) return out[i];
        Bone b = bones.get(i);
        state[i] = 1;
        Mat4 parentM = null;
        int p = b == null ? -1 : b.parent;
        // 合法父骨骼且不在当前递归栈上（环的回边）→ 先算父矩阵；否则当根（M_parent = 单位阵）。
        if (p >= 0 && p < state.length && p != i && state[p] != 1) {
            parentM = computeBoneMatrix(p, out, state);
        }
        Mat4 local = localMatrix(i);
        Mat4 m = parentM == null ? local : parentM.mul(local);
        state[i] = 2;
        out[i] = m;
        return m;
    }

    /** 单根骨骼的局部形变：T(restPos) * R(poseRot) * T(-restPos)；绑定姿态下是单位阵。 */
    private Mat4 localMatrix(int i) {
        Bone b = bones.get(i);
        Vec3 rest = safeVec(b == null ? null : b.restPos);
        Vec3 rot = safeVec(b == null ? null : b.poseRot);
        Mat4 r = Mat4.rotationEuler(new Vec3(
                (float) Math.toRadians(rot.x),
                (float) Math.toRadians(rot.y),
                (float) Math.toRadians(rot.z)));
        return Mat4.translation(rest)
                .mul(r)
                .mul(Mat4.translation(new Vec3(-rest.x, -rest.y, -rest.z)));
    }

    /* ============================================================ 蒙皮与形变 */

    /**
     * 蒙皮后的局部顶点位置（长度 = 3 × 顶点数，新数组，不修改入参）。
     *
     * 每个顶点：p' = wA * (M_A * p) + (1 - wA) * (M_B * p)；boneB = -1 时 p' = M_A * p。
     * 以下情况该顶点保持原位（复制原坐标）：
     * - 下标 >= boundVertexCount，或权重数组长度不够（网格比绑定时大 / 未绑定）；
     * - boneA 不在 [0, bones.size())；boneB 既不是 -1 也不在 [0, bones.size())；
     * - weightA 非有限、<= 0、> 1；或 boneB = -1 但 weightA != 1（单骨骼权重必须为 1）；
     * - 顶点原坐标含 NaN/Inf（保持原位，避免矩阵乘把 NaN 扩散到其它分量）。
     * 绑定姿态（poseRot 全 0、权重合法）下结果与原位置误差 < 1e-4。
     * 复杂度 O(顶点数 × 2)，每个顶点最多 1~2 次矩阵变换；逐顶点不分配对象
     * （只分配结果数组、1 个 float[3] 暂存与每根骨骼的 Mat4）。
     */
    public float[] skinPositions(MeshData mesh) {
        if (mesh == null || mesh.pos == null) return new float[0];
        int vc = mesh.vertexCount();
        int total = vc * 3;
        float[] out = new float[total];
        if (total == 0) return out;
        float[] pos = mesh.pos;
        System.arraycopy(pos, 0, out, 0, total);

        int bound = boundVertexCount;
        int boneCount = bones.size();
        int[] a = boneA;
        int[] b = boneB;
        float[] w = weightA;
        if (bound <= 0 || boneCount <= 0
                || a == null || b == null || w == null
                || a.length == 0 || b.length == 0 || w.length == 0) {
            return out;
        }

        Mat4[] mats = null; // 只有遇到第一个合法绑定时才算矩阵
        float[] tmp = new float[3];
        for (int v = 0; v < vc; v++) {
            if (v >= bound || v >= a.length || v >= b.length || v >= w.length) continue;
            int ia = a[v];
            int ib = b[v];
            float wa = w[v];
            if (ia < 0 || ia >= boneCount) continue;
            if (ib < -1 || ib >= boneCount) continue;
            if (Float.isNaN(wa) || wa <= 0f || wa > 1f) continue;
            if (ib == -1 && wa != 1f) continue; // 单骨骼必须权重 1
            if (mats == null) mats = boneMatrices();
            Mat4 ma = mats[ia];
            if (ma == null) continue;
            int o = v * 3;
            float x = pos[o], y = pos[o + 1], z = pos[o + 2];
            if (!isFinite(x) || !isFinite(y) || !isFinite(z)) continue; // 非有限顶点保持原位
            if (ib < 0 || wa >= 1f) {
                // 单骨骼（或次权重为 0）：直接 M_A * p
                transformPoint(ma, x, y, z, tmp);
                out[o] = tmp[0];
                out[o + 1] = tmp[1];
                out[o + 2] = tmp[2];
            } else {
                Mat4 mb = mats[ib];
                if (mb == null) continue;
                transformPoint(ma, x, y, z, tmp);
                float pax = tmp[0], pay = tmp[1], paz = tmp[2];
                transformPoint(mb, x, y, z, tmp);
                float wb = 1f - wa;
                out[o] = pax * wa + tmp[0] * wb;
                out[o + 1] = pay * wa + tmp[1] * wb;
                out[o + 2] = paz * wa + tmp[2] * wb;
            }
        }
        return out;
    }

    /**
     * 返回新的 MeshData：位置 = 蒙皮结果，tri 与 uv 原样复用（同一数组引用，不修改入参）。
     * deform(null) 返回 null；绑定姿态下结果与原网格位置一致（误差 < 1e-4），tri/uv 不变。
     * 网格顶点数多于 boundVertexCount 时，多出来的顶点保持原位（tri/uv 仍原样保留）。
     */
    public MeshData deform(MeshData mesh) {
        if (mesh == null) return null;
        float[] skinned = skinPositions(mesh);
        // tri、uv 直接交给 MeshData 复用；uv 为 null 或长度不合法时 MeshData 会归一化为 null。
        return new MeshData(skinned, mesh.tri, mesh.uv);
    }

    /* ============================================================ 内部工具 */

    private void clearBindings() {
        boneA = new int[0];
        boneB = new int[0];
        weightA = new float[0];
        boundVertexCount = 0;
    }

    /** 点到线段（a→b）的距离；a == b（根 / 零长度段）时退化为点到点。double 计算防溢出。 */
    private static double distanceToSegment(double px, double py, double pz,
                                            double ax, double ay, double az,
                                            double bx, double by, double bz) {
        double abx = bx - ax, aby = by - ay, abz = bz - az;
        double len2 = abx * abx + aby * aby + abz * abz;
        double t = 0.0;
        if (len2 > 1e-24) {
            t = ((px - ax) * abx + (py - ay) * aby + (pz - az) * abz) / len2;
            if (t < 0.0) t = 0.0;
            else if (t > 1.0) t = 1.0;
        }
        double dx = px - (ax + abx * t);
        double dy = py - (ay + aby * t);
        double dz = pz - (az + abz * t);
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** 用仿射矩阵变换一个点写进 out[0..2]（避免每顶点分配 Vec3；矩阵恒为仿射，w = 1）。 */
    private static void transformPoint(Mat4 m, float x, float y, float z, float[] out) {
        float[] e = m.m;
        out[0] = e[0] * x + e[4] * y + e[8] * z + e[12];
        out[1] = e[1] * x + e[5] * y + e[9] * z + e[13];
        out[2] = e[2] * x + e[6] * y + e[10] * z + e[14];
    }

    /** 深拷贝 Vec3：null 保留 null，否则新建同值对象（与入参不共享）。 */
    private static Vec3 copyVec(Vec3 v) {
        return v == null ? null : new Vec3(v.x, v.y, v.z);
    }

    /** 非 null 且三个分量都有限才原样用；null / 含 NaN/Inf 时逐分量归零（避免 NaN 污染矩阵与权重）。 */
    private static Vec3 safeVec(Vec3 v) {
        if (v == null) return Vec3.zero();
        if (isFinite(v.x) && isFinite(v.y) && isFinite(v.z)) return v;
        return new Vec3(finiteOrZero(v.x), finiteOrZero(v.y), finiteOrZero(v.z));
    }

    private static boolean isFinite(float f) {
        return !Float.isNaN(f) && !Float.isInfinite(f);
    }

    private static boolean isFinite(double d) {
        return !Double.isNaN(d) && !Double.isInfinite(d);
    }

    private static float finiteOrZero(float f) {
        return isFinite(f) ? f : 0f;
    }
}
