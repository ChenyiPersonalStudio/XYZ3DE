import cn.cyps.xyz3d.editor.AnimTrack;
import cn.cyps.xyz3d.editor.BoneTrack;
import cn.cyps.xyz3d.editor.RigAnim;
import cn.cyps.xyz3d.editor.Skeleton;
import cn.cyps.xyz3d.engine.Mat4;
import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;
import cn.cyps.xyz3d.io.ModelImporter;
import cn.cyps.xyz3d.io.ModelImporter.RiggedImport;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;

/**
 * GLB 骨骼/动画导入（v0.16 ModelImporter.importRigged）的纯 JVM 测试。
 *
 * 覆盖：
 * 1) 2 三角形 / 2 骨的 GLB：网格（保留原始顶点 + UV + 归一化 + 忽略 skinned 网格节点变换）、
 *    restPos/parent、权重、LINEAR/STEP rotation 动画采样（秒、YC→X→Z 欧拉角）、绑定姿态/半程姿态蒙皮；
 * 2) 绑定旋转 + 父骨骼旋转共轭（动画值 == 绑定值 → poseRot 0；局部 Y 转 60° 的复合结果）；
 * 3) 4 影响归并成最多 2 骨、重复关节权重相加、3~4 骨丢弃 warning、无效权重/关节下标回退静态骨、
 *    JOINTS_1/WEIGHTS_1 忽略；
 * 4) inverseBindMatrices 缺失 / 与节点绑定姿态不一致的 warning（仍按节点层级绑定）；
 * 5) skin.joints 顺序反转（局部关节下标 → 骨骼下标映射）、多 skin 共用关节去重；
 * 6) 无 skin / skin 未被引用 / skin 无权重 → rig=null + warning（网格与 importBytes 逐字节一致）；
 * 7) importBytes 旧行为不变（带 skin 仍走焊接 + 烘焙节点变换；重复位置仍被焊接）；
 * 8) 动画忽略项（translation/scale/CUBICSPLINE/非骨骼目标/morph 权重/未排序/无效四元数/多段动画）与 warning；
 * 9) 坏文件抛 IllegalArgumentException（中文消息）；
 * 10) 进度回调（STAGE_PARSE / STAGE_WELD）、回调抛异常隔离、null 回调；
 * 11) OBJ / 无扩展名 / 空文件 / .gltf 等 API 边界。
 *
 * 手工构造小 GLB：每顶点 4 骨影响、2 个三角形；下面 QuadCfg + quadGlb 负责拼 JSON 与 BIN。
 * 逐条打印 PASS/FAIL，末尾打印合计；有失败 exit(1)。断言容差默认 1e-4（角度 0.05°）。
 */
public final class GlbRigImportTest {

    private static final Charset UTF8 = Charset.forName("UTF-8");

    /** 4 顶点四边形（2 个三角形，X/Y 平面）：归一化后 (-0.75,0)(0.75,0)(0.75,1.5)(-0.75,1.5)。 */
    private static final float[] QUAD_POS = { -1f, 0f, 0f, 1f, 0f, 0f, 1f, 2f, 0f, -1f, 2f, 0f };
    private static final int[] QUAD_TRI = { 0, 1, 2, 0, 2, 3 };
    private static final float[] QUAD_UV = { 0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f };
    /** 下排顶点绑局部关节 0（根骨），上排绑局部关节 1（子骨）。 */
    private static final int[] QUAD_JOINTS = {
            0, 0, 0, 0, 0, 0, 0, 0,
            1, 0, 0, 0, 1, 0, 0, 0
    };
    private static final float[] QUAD_WEIGHTS = {
            1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f,
            1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f
    };

    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · GLB 骨骼/动画导入测试 ==");
        try { testRiggedBasics(); } catch (Throwable t) { failGroup("第 1 组 基础网格/骨架/动画", t); }
        try { testBindRotationAndConjugation(); } catch (Throwable t) { failGroup("第 2 组 绑定旋转与父级共轭", t); }
        try { testWeightReduction(); } catch (Throwable t) { failGroup("第 3 组 3 骨取 Top2", t); }
        try { testU8WeightTypes(); } catch (Throwable t) { failGroup("第 3 组 U8 关节/权重类型", t); }
        try { testInvalidWeightsAndStaticBone(); } catch (Throwable t) { failGroup("第 3 组 无效权重/静态骨", t); }
        try { testMixedStaticGeometry(); } catch (Throwable t) { failGroup("第 3 组 混合静态几何", t); }
        try { testIbmHandling(); } catch (Throwable t) { failGroup("第 4 组 inverseBindMatrices", t); }
        try { testMultiSkinAndJointOrder(); } catch (Throwable t) { failGroup("第 5 组 多 skin 与关节顺序", t); }
        try { testSceneFallback(); } catch (Throwable t) { failGroup("第 5 组 无 scenes 回退", t); }
        try { testNoSkinFallbacks(); } catch (Throwable t) { failGroup("第 6 组 无 skin 回退", t); }
        try { testImportBytesUnchanged(); } catch (Throwable t) { failGroup("第 7 组 importBytes 旧行为", t); }
        try { testAnimationWarnings(); } catch (Throwable t) { failGroup("第 8 组 动画忽略项", t); }
        try { testEulerContinuity(); } catch (Throwable t) { failGroup("第 8 组 欧拉角展开", t); }
        try { testBadRigFiles(); } catch (Throwable t) { failGroup("第 9 组 坏文件", t); }
        try { testProgressAndCallback(); } catch (Throwable t) { failGroup("第 10 组 进度/回调", t); }
        try { testApiEdges(); } catch (Throwable t) { failGroup("第 11 组 API 边界", t); }
        System.out.println();
        // 用"合计:"开头，避免 run_tests.sh 的 ^PASS 计数把汇总行也算成一条断言
        System.out.println("合计: PASS " + passed + " / FAIL " + failed);
        if (failed > 0) System.exit(1);
    }

    /* ============================================================ 第 1 组 */

    private static QuadCfg basicsCfg() {
        QuadCfg cfg = new QuadCfg();
        // 子骨（node 1）LINEAR：t=0 绑定、t=1 Ry90、t=2 Rx90、
        // t=3 Ry30*Rx20*Rz10（验证 Y→X→Z）、t=4/5 万向锁（x=±90°，矩阵等价的 z=0 解）
        cfg.rot(1, "LINEAR", f(0f, 1f, 2f, 3f, 4f, 5f),
                qKeys(qIdentity(), qY(90f), qX(90f),
                        qmul(qmul(qY(30f), qX(20f)), qZ(10f)),
                        qmul(qmul(qY(30f), qX(90f)), qZ(40f)),
                        qmul(qmul(qY(30f), qX(-90f)), qZ(40f))));
        // 根骨（node 0）STEP：t=0 绑定、t=1 Rz90
        cfg.rot(0, "STEP", f(0f, 1f), qKeys(qIdentity(), qZ(90f)));
        return cfg;
    }

    private static void testRiggedBasics() {
        QuadCfg cfg = basicsCfg();
        byte[] glb = quadGlb(cfg);
        RiggedImport r = ModelImporter.importRigged(glb, "rig.glb");
        check("1 importRigged 返回非 null，干净文件 warning=null", r != null && r.warning == null);
        MeshData m = r.mesh;
        check("1 网格保留 4 个原始顶点 / 2 个三角形（不焊接、不清理）",
                m != null && m.vertexCount() == 4 && m.triangleCount() == 2);
        check("1 网格节点变换（T(5,0,0)+Rz90）被忽略，位置按原始顶点归一化",
                posNear(m, 0, -0.75f, 0f, 0f, 1e-4f)
                        && posNear(m, 1, 0.75f, 0f, 0f, 1e-4f)
                        && posNear(m, 2, 0.75f, 1.5f, 0f, 1e-4f)
                        && posNear(m, 3, -0.75f, 1.5f, 0f, 1e-4f));
        check("1 三角形绕序原样保留 [0,1,2],[0,2,3]",
                (m.tri[0] & 0xFFFF) == 0 && (m.tri[1] & 0xFFFF) == 1 && (m.tri[2] & 0xFFFF) == 2
                        && (m.tri[3] & 0xFFFF) == 0 && (m.tri[4] & 0xFFFF) == 2 && (m.tri[5] & 0xFFFF) == 3);
        float[] uv = { 0f, 0f, 1f, 0f, 1f, 1f, 0f, 0f, 1f, 1f, 0f, 1f };
        check("1 UV 按角保留（长度 = tri.length*2，顺序不变）",
                m.uv != null && m.hasUv() && m.uv.length == 12 && floatsNear(m.uv, uv, 1e-6f));

        Skeleton rig = r.rig;
        check("1 rig 非 null 且 hasRig()=true；2 根骨，无额外静态骨",
                rig != null && r.hasRig() && rig.bones.size() == 2
                        && "BoneRoot".equals(rig.bones.get(0).name)
                        && "BoneTip".equals(rig.bones.get(1).name));
        check("1 父子关系：根 parent=-1、子 parent=0",
                rig.bones.get(0).parent == -1 && rig.bones.get(1).parent == 0);
        check("1 restPos 在归一化后的网格局部空间：根 (0,0,0)、子 (0,0.75,0)",
                nearV(rig.bones.get(0).restPos, 0f, 0f, 0f, 1e-4f)
                        && nearV(rig.bones.get(1).restPos, 0f, 0.75f, 0f, 1e-4f));
        check("1 poseRot 初值全 0",
                nearV(rig.bones.get(0).poseRot, 0f, 0f, 0f, 0f)
                        && nearV(rig.bones.get(1).poseRot, 0f, 0f, 0f, 0f));
        check("1 权重：下排→骨 0、上排→骨 1，全部单骨骼 weight=1",
                rig.boundVertexCount == 4
                        && Arrays.equals(rig.boneA, new int[] { 0, 0, 1, 1 })
                        && Arrays.equals(rig.boneB, new int[] { -1, -1, -1, -1 })
                        && floatsNear(rig.weightA, new float[] { 1f, 1f, 1f, 1f }, 0f));
        check("1 权重满足 Skeleton 全部不变量", validBindings(rig, 4));

        RigAnim anim = r.anim;
        check("1 anim 非 null 且 hasAnim()=true", anim != null && r.hasAnim());
        BoneTrack t0 = anim == null ? null : anim.get(0);
        BoneTrack t1 = anim == null ? null : anim.get(1);
        check("1 tracks 与骨骼下标对齐：根骨 STEP 2 键、子骨 LINEAR 6 键",
                t0 != null && t1 != null && t0.size() == 2 && t1.size() == 6);
        check("1 关键帧时间单位秒：子骨 t=0,1,2,3,4,5；根骨 t=0,1",
                t1 != null && t1.keys.get(0).t == 0f && t1.keys.get(1).t == 1f
                        && t1.keys.get(2).t == 2f && t1.keys.get(3).t == 3f
                        && t1.keys.get(4).t == 4f && t1.keys.get(5).t == 5f
                        && t0 != null && t0.keys.get(0).t == 0f && t0.keys.get(1).t == 1f);
        check("1 ease 映射：STEP → EASE_STEP、LINEAR → EASE_LINEAR",
                t0 != null && t0.keys.get(0).ease == AnimTrack.EASE_STEP
                        && t1 != null && t1.keys.get(0).ease == AnimTrack.EASE_LINEAR
                        && t1.keys.get(1).ease == AnimTrack.EASE_LINEAR);
        check("1 根骨 STEP 恒为 0 直到 t=1（键值：t=1 才是 Rz90）",
                nearV(t0.sample(0.5f), 0f, 0f, 0f, 0.02f)
                        && nearV(t0.sample(0.999f), 0f, 0f, 0f, 0.02f)
                        && nearV(t0.sample(1f), 0f, 0f, 90f, 0.05f));
        check("1 子骨 t=0 动画==绑定 → poseRot 0", nearV(anim.sample(1, 0f), 0f, 0f, 0f, 0.05f));
        check("1 子骨 t=0.5 线性插值 → (0,45,0)", nearV(anim.sample(1, 0.5f), 0f, 45f, 0f, 0.1f));
        check("1 子骨 t=1 Ry90 → (0,90,0)", nearV(anim.sample(1, 1f), 0f, 90f, 0f, 0.05f));
        check("1 子骨 t=1.5 键间欧拉角线性 → (45,45,0)", nearV(anim.sample(1, 1.5f), 45f, 45f, 0f, 0.15f));
        check("1 子骨 t=2 Rx90 → (90,0,0)", nearV(anim.sample(1, 2f), 90f, 0f, 0f, 0.05f));
        check("1 子骨 t=3 Ry30*Rx20*Rz10 → (20,30,10)（Y→X→Z 与 Mat4.rotationEuler 一致）",
                nearV(anim.sample(1, 3f), 20f, 30f, 10f, 0.05f));
        check("1 子骨 t=4 万向锁 x=+90°：Ry30*Rx90*Rz40 → (90,-10,0)（矩阵等价解）",
                nearV(anim.sample(1, 4f), 90f, -10f, 0f, 0.05f));
        check("1 子骨 t=5 万向锁 x=-90°：Ry30*Rx-90*Rz40 → (-90,70,0)（矩阵等价解）",
                nearV(anim.sample(1, 5f), -90f, 70f, 0f, 0.05f));
        check("1 子骨 t=8 末键保持 → (-90,70,0)", nearV(anim.sample(1, 8f), -90f, 70f, 0f, 0.05f));
        check("1 子骨 t=-1 首键保持 → (0,0,0)", nearV(anim.sample(1, -1f), 0f, 0f, 0f, 0.05f));

        // 绑定姿态蒙皮 = rest
        rig.resetPose();
        float[] bind = rig.skinPositions(m);
        check("1 绑定姿态蒙皮结果 = 网格原位置（误差 < 1e-4）", floatsNear(bind, m.pos, 1e-4f));

        // 半程姿态蒙皮：子骨绕 restPos(0,0.75,0) 转 45°，根骨 STEP 仍为 0
        Vec3 half0 = anim.sample(0, 0.5f);
        Vec3 half1 = anim.sample(1, 0.5f);
        rig.bones.get(0).poseRot = half0;
        rig.bones.get(1).poseRot = half1;
        float[] skin = rig.skinPositions(m);
        check("1 蒙皮：每顶点权重与最终顶点一一对应（骨 0 顶点保持不动）",
                floatsNear(skin, 0, 3, new float[] { -0.75f, 0f, 0f, 0.75f, 0f, 0f }, 0, 1e-4f));
        float c = 0.75f * 0.70710678f;
        check("1 蒙皮：骨 1 顶点绕 restPos 转 45°（v2 → (0.53033,1.5,-0.53033)，v3 对称）",
                floatsNear(skin, 6, 6,
                        new float[] { c, 1.5f, -c, -c, 1.5f, c }, 0, 2e-3f));
        MeshData deformed = rig.deform(m);
        check("1 deform 复用 tri/uv，位置 = 蒙皮结果",
                deformed != null && deformed.tri == m.tri && deformed.uv == m.uv
                        && floatsNear(deformed.pos, skin, 1e-6f));
    }

    /* ============================================================ 第 2 组 */

    private static void testBindRotationAndConjugation() {
        QuadCfg cfg = new QuadCfg();
        cfg.rootR = qX(90f);                 // 根骨绑定旋转 Rx90（世界绑定旋转 Qp）
        cfg.childR = qZ(90f);                // 子骨绑定局部旋转 Rz90
        // 根骨动画 == 绑定旋转 → delta 0；子骨：t=0 动画==绑定 → 0；t=1 局部 Y 转 60°
        cfg.rot(0, "LINEAR", f(0f), qKeys(qX(90f)));
        cfg.rot(1, "LINEAR", f(0f, 1f), qKeys(qZ(90f), qmul(qZ(90f), qY(60f))));
        RiggedImport r = ModelImporter.importRigged(quadGlb(cfg), "bindrot.glb");
        check("2 绑定旋转文件 warning=null（IBM 与节点姿态一致）", r.warning == null);
        check("2 restPos 按节点层级：子骨世界 = Rx90*(0,1,0) = (0,0,1) → 归一化 (0,0,0.75)",
                nearV(r.rig.bones.get(0).restPos, 0f, 0f, 0f, 1e-4f)
                        && nearV(r.rig.bones.get(1).restPos, 0f, 0f, 0.75f, 1e-4f));
        check("2 父子关系与权重不变", r.rig.bones.get(1).parent == 0
                && Arrays.equals(r.rig.boneA, new int[] { 0, 0, 1, 1 })
                && validBindings(r.rig, 4));
        Vec3 root0 = r.anim.sample(0, 0f);
        Vec3 child0 = r.anim.sample(1, 0f);
        Vec3 child1 = r.anim.sample(1, 1f);
        check("2 根骨动画值 == 绑定值 → poseRot 0（先乘 R_bind^-1）", nearV(root0, 0f, 0f, 0f, 0.05f));
        check("2 子骨动画值 == 绑定值 → poseRot 0", nearV(child0, 0f, 0f, 0f, 0.05f));
        // deltaLocal = Rz90*Ry60*Rz-90 = Rx(-60)；Qp=Rx90 → R_world = Rx(-60) → 欧拉 (-60,0,0)
        check("2 子骨局部 Y 转 60°（父 Rx90、自身 Rz90）→ poseRot (-60,0,0)",
                nearV(child1, -60f, 0f, 0f, 0.1f));
        // 绑定姿态蒙皮不动
        r.rig.resetPose();
        float[] bind = r.rig.skinPositions(r.mesh);
        check("2 绑定姿态蒙皮 = 原位置", floatsNear(bind, r.mesh.pos, 1e-4f));
        // 子骨按动画 t=1 摆姿后，骨 1 顶点确实绕子骨 restPos(0,0,0.75) 旋转 -60°（绕 X）
        r.rig.bones.get(1).poseRot = child1;
        float[] skin = r.rig.skinPositions(r.mesh);
        // 顶点 v2=(0.75,1.5,0)：restPos=(0,0,0.75) → 相对 (0.75,1.5,-0.75)，绕 X 转 -60°：
        // y' = y*cos(-60) - z*sin(-60) = 0.5*1.5 + 0.8660254*(-0.75) = 0.100481
        // z' = y*sin(-60) + z*cos(-60) = -0.8660254*1.5 + 0.5*(-0.75) = -1.674038
        float ny = 0.5f * 1.5f + 0.8660254f * (-0.75f);
        float nz = -0.8660254f * 1.5f + 0.5f * (-0.75f);
        check("2 动画姿态经骨架蒙皮：v2 绕 restPos 转 -60°（x 不变、y/z 与解析值一致）",
                near(skin[6], 0.75f, 1e-3f) && near(skin[7], ny, 2e-3f)
                        && near(skin[8], 0.75f + nz, 2e-3f));
    }

    /* ============================================================ 第 3 组（Top2 + 静态骨） */

    private static void testU8WeightTypes() {
        // JOINTS_0 用 U8、WEIGHTS_0 用 normalized U8：0.5 → 128/255，两骨等权 → weightA 0.5
        QuadCfg cfg = new QuadCfg();
        cfg.withUv = false;
        cfg.jointsU8 = true;
        cfg.weightsU8Norm = true;
        cfg.joints = new int[] {
                0, 1, 0, 0, 0, 1, 0, 0,
                1, 0, 0, 0, 1, 0, 0, 0
        };
        cfg.weights = new float[] {
                0.5f, 0.5f, 0f, 0f, 0.5f, 0.5f, 0f, 0f,
                1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f
        };
        RiggedImport r = ModelImporter.importRigged(quadGlb(cfg), "u8weights.glb");
        check("3 JOINTS_0(U8) + WEIGHTS_0(normalized U8)：两骨等权 0.5、上排单骨",
                r.rig != null && Arrays.equals(r.rig.boneA, new int[] { 0, 0, 1, 1 })
                        && Arrays.equals(r.rig.boneB, new int[] { 1, 1, -1, -1 })
                        && floatsNear(r.rig.weightA, new float[] { 0.5f, 0.5f, 1f, 1f }, 1e-4f)
                        && validBindings(r.rig, 4));
        check("3 U8 权重文件无降级提示（warning=null）", r.warning == null);
    }

    private static void testWeightReduction() {
        QuadCfg cfg = new QuadCfg();
        cfg.extraJoint = true;
        cfg.withUv = false;
        // 下排：骨0 0.5 + 骨1 0.3 + 骨2 0.2（3 根 → 只留前 2 根，丢弃 0.2 > 0.05 触发 warning）
        // 上排：只绑骨 2
        cfg.joints = new int[] {
                0, 1, 2, 0, 0, 1, 2, 0,
                2, 0, 0, 0, 2, 0, 0, 0
        };
        cfg.weights = new float[] {
                0.5f, 0.3f, 0.2f, 0f, 0.5f, 0.3f, 0.2f, 0f,
                1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f
        };
        RiggedImport r = ModelImporter.importRigged(quadGlb(cfg), "top2.glb");
        check("3 三关节骨链：3 根骨，parent = -1,0,1，名字 BoneRoot/BoneTip/BoneEnd",
                r.rig.bones.size() == 3
                        && r.rig.bones.get(0).parent == -1 && r.rig.bones.get(1).parent == 0
                        && r.rig.bones.get(2).parent == 1
                        && "BoneRoot".equals(r.rig.bones.get(0).name)
                        && "BoneTip".equals(r.rig.bones.get(1).name)
                        && "BoneEnd".equals(r.rig.bones.get(2).name));
        check("3 restPos 归一化 (0,0,0)/(0,0.75,0)/(0,1.5,0)",
                nearV(r.rig.bones.get(0).restPos, 0f, 0f, 0f, 1e-4f)
                        && nearV(r.rig.bones.get(1).restPos, 0f, 0.75f, 0f, 1e-4f)
                        && nearV(r.rig.bones.get(2).restPos, 0f, 1.5f, 0f, 1e-4f));
        check("3 4 个影响归并成 Top2：下排骨0(0.5)+骨1(0.3) → weightA=0.625；上排只绑骨2",
                Arrays.equals(r.rig.boneA, new int[] { 0, 0, 2, 2 })
                        && Arrays.equals(r.rig.boneB, new int[] { 1, 1, -1, -1 })
                        && floatsNear(r.rig.weightA, new float[] { 0.625f, 0.625f, 1f, 1f }, 1e-5f));
        check("3 权重满足 Skeleton 全部不变量", validBindings(r.rig, 4));
        check("3 丢弃权重 0.2 > 0.05 → warning 提示仅保留权重最大的 2 根",
                r.warning != null && r.warning.contains("3~4 根") && r.warning.contains("2 根"));
        check("3 没有追加静态骨，没有动画 → anim=null",
                r.rig.bones.size() == 3 && r.anim == null && !r.hasAnim());
    }

    private static void testInvalidWeightsAndStaticBone() {
        QuadCfg cfg = new QuadCfg();
        cfg.withUv = false;
        cfg.joints1 = true;
        // v0 全零权重 → 静态骨；v1 关节下标 7 越界 → 静态骨；
        // v2 骨0 0.25 + 骨1 0.75 → 主骨 1、weightA 0.75；v3 单骨 0 权重 1
        cfg.joints = new int[] {
                0, 0, 0, 0, 7, 0, 0, 0,
                0, 1, 0, 0, 0, 1, 0, 0
        };
        cfg.weights = new float[] {
                0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f,
                0.25f, 0.75f, 0f, 0f, 1f, 0f, 0f, 0f
        };
        RiggedImport r = ModelImporter.importRigged(quadGlb(cfg), "invalidweights.glb");
        check("3 无效权重回退：末尾追加静态骨，bones = 2 关节 + static（index 2）",
                r.rig.bones.size() == 3
                        && "static".equals(r.rig.bones.get(2).name)
                        && r.rig.bones.get(2).parent == -1);
        check("3 static 骨 restPos = 归一化后的原点 (0,0,0)",
                nearV(r.rig.bones.get(2).restPos, 0f, 0f, 0f, 1e-4f));
        check("3 绑定：v0/v1→静态骨 2；v2 主骨1/次骨0/权重0.75；v3 单骨0 权重1",
                Arrays.equals(r.rig.boneA, new int[] { 2, 2, 1, 0 })
                        && Arrays.equals(r.rig.boneB, new int[] { -1, -1, 0, -1 })
                        && floatsNear(r.rig.weightA, new float[] { 1f, 1f, 0.75f, 1f }, 1e-6f));
        check("3 权重满足 Skeleton 全部不变量（静态骨不破坏持久化校验）", validBindings(r.rig, 4));
        check("3 warning 提示无效权重/关节下标与静态骨回退",
                r.warning != null && r.warning.contains("权重或关节下标无效")
                        && r.warning.contains("没有有效骨骼权重") && r.warning.contains("静态骨"));
        check("3 JOINTS_1/WEIGHTS_1 被忽略并有 warning",
                r.warning != null && r.warning.contains("超过 4 根"));
        check("3 网格仍保留 4 顶点 / 2 三角形", r.mesh.vertexCount() == 4 && r.mesh.triangleCount() == 2);
    }

    private static void testMixedStaticGeometry() {
        // 一个 skinned 节点 + 一个不带 skin 的普通节点共用同一 mesh：
        // skinned 顶点按 2 骨绑定；普通节点按旧规则烘焙世界矩阵并绑定到末尾静态骨。
        QuadCfg cfg = new QuadCfg();
        cfg.withUv = false;
        cfg.unskinnedNode = true;
        cfg.meshT = new float[] { 0f, 0f, 0f };
        cfg.meshR = null; // 两个节点都不改变位置，方便比较归一化结果
        RiggedImport r = ModelImporter.importRigged(quadGlb(cfg), "mixed.glb");
        check("3 混合：skinned 4 顶点 + 未绑定 4 顶点 = 8 顶点 / 4 三角形，静态骨追加在末尾",
                r.mesh.vertexCount() == 8 && r.mesh.triangleCount() == 4
                        && r.rig.bones.size() == 3
                        && "static".equals(r.rig.bones.get(2).name)
                        && r.rig.bones.get(2).parent == -1);
        check("3 混合：前 4 顶点绑骨 0/1，后 4 顶点绑静态骨 2（权重一一对应）",
                Arrays.equals(r.rig.boneA, new int[] { 0, 0, 1, 1, 2, 2, 2, 2 })
                        && Arrays.equals(r.rig.boneB, new int[] { -1, -1, -1, -1, -1, -1, -1, -1 })
                        && floatsNear(r.rig.weightA, new float[] { 1, 1, 1, 1, 1, 1, 1, 1 }, 0f)
                        && validBindings(r.rig, 8));
        check("3 混合：未绑定节点按世界矩阵烘焙（此处为单位变换），两组顶点都归一化到同一位置",
                posNear(r.mesh, 0, -0.75f, 0f, 0f, 1e-4f)
                        && posNear(r.mesh, 2, 0.75f, 1.5f, 0f, 1e-4f)
                        && posNear(r.mesh, 4, -0.75f, 0f, 0f, 1e-4f)
                        && posNear(r.mesh, 6, 0.75f, 1.5f, 0f, 1e-4f));
        check("3 混合：静态骨 restPos = 归一化后的原点 (0,0,0)，warning 提示未绑定几何",
                nearV(r.rig.bones.get(2).restPos, 0f, 0f, 0f, 1e-4f)
                        && r.warning != null && r.warning.contains("未绑定骨骼"));
        // 静态骨不随动画移动：给关节摆姿后，后 4 个顶点保持原位
        r.rig.bones.get(0).poseRot = new Vec3(0f, 0f, 90f);
        r.rig.bones.get(1).poseRot = new Vec3(0f, 90f, 0f);
        float[] skin = r.rig.skinPositions(r.mesh);
        check("3 混合：静态骨顶点不随骨骼姿态移动",
                floatsNear(skin, 12, 12, r.mesh.pos, 12, 1e-6f));
    }

    /* ============================================================ 第 4 组 */

    private static void testIbmHandling() {
        QuadCfg noIbm = new QuadCfg();
        noIbm.withIbm = false;
        noIbm.rot(1, "LINEAR", f(0f, 1f), qKeys(qIdentity(), qY(90f)));
        RiggedImport a = ModelImporter.importRigged(quadGlb(noIbm), "noibm.glb");
        check("4 缺 inverseBindMatrices：仍按节点层级建骨架与 restPos",
                a.rig != null && a.rig.bones.size() == 2
                        && nearV(a.rig.bones.get(1).restPos, 0f, 0.75f, 0f, 1e-4f)
                        && a.rig.bones.get(1).parent == 0);
        check("4 缺 inverseBindMatrices：warning 提到 inverseBindMatrices",
                a.warning != null && a.warning.contains("inverseBindMatrices")
                        && a.warning.contains("缺少"));
        check("4 缺 inverseBindMatrices：动画仍按节点绑定姿态换算 (0,90,0)",
                a.anim != null && nearV(a.anim.sample(1, 1f), 0f, 90f, 0f, 0.05f));

        QuadCfg mismatch = new QuadCfg();
        mismatch.ibmMismatch = true;
        mismatch.rot(1, "LINEAR", f(0f, 1f), qKeys(qIdentity(), qY(90f)));
        RiggedImport b = ModelImporter.importRigged(quadGlb(mismatch), "badibm.glb");
        check("4 IBM 与节点绑定姿态不一致：warning 提示，仍按节点层级绑定",
                b.rig != null && b.warning != null && b.warning.contains("inverseBindMatrices")
                        && b.warning.contains("不一致")
                        && nearV(b.rig.bones.get(1).restPos, 0f, 0.75f, 0f, 1e-4f));
        check("4 IBM 不一致：动画换算不受影响 (0,90,0)",
                b.anim != null && nearV(b.anim.sample(1, 1f), 0f, 90f, 0f, 0.05f));
        check("4 IBM 不一致：权重仍一一对应", validBindings(b.rig, 4)
                && Arrays.equals(b.rig.boneA, new int[] { 0, 0, 1, 1 }));
    }

    /* ============================================================ 第 5 组 */

    private static void testMultiSkinAndJointOrder() {
        // 5.1 skin.joints 顺序反转 [1,0]：局部关节 0 = 子节点 BoneTip，局部关节 1 = 根节点 BoneRoot
        QuadCfg rev = new QuadCfg();
        rev.withUv = false;
        rev.jointNodes = new int[] { 1, 0 };
        rev.joints = new int[] {
                1, 0, 0, 0, 1, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0
        };
        rev.weights = new float[] {
                1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f,
                1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f
        };
        rev.rot(0, "LINEAR", f(0f, 1f), qKeys(qIdentity(), qY(90f))); // 目标 node0 = 骨1（根）
        RiggedImport r = ModelImporter.importRigged(quadGlb(rev), "reversed.glb");
        check("5 关节顺序反转：骨0=子节点 BoneTip、骨1=根节点 BoneRoot；parent 0=1 / 1=-1",
                r.rig != null && r.rig.bones.size() == 2
                        && "BoneTip".equals(r.rig.bones.get(0).name)
                        && "BoneRoot".equals(r.rig.bones.get(1).name)
                        && r.rig.bones.get(0).parent == 1
                        && r.rig.bones.get(1).parent == -1);
        check("5 关节顺序反转：restPos 仍按节点世界位置（骨0 子 (0,0.75,0)、骨1 根 (0,0,0)）",
                nearV(r.rig.bones.get(0).restPos, 0f, 0.75f, 0f, 1e-4f)
                        && nearV(r.rig.bones.get(1).restPos, 0f, 0f, 0f, 1e-4f));
        check("5 局部关节下标映射到骨骼下标：下排局部1→骨1、上排局部0→骨0",
                Arrays.equals(r.rig.boneA, new int[] { 1, 1, 0, 0 })
                        && Arrays.equals(r.rig.boneB, new int[] { -1, -1, -1, -1 })
                        && validBindings(r.rig, 4));
        check("5 动画目标节点→骨骼下标：node0 是骨1，tracks[0]=null、tracks[1] 有轨道",
                r.anim != null && r.anim.get(0) == null && r.anim.get(1) != null
                        && nearV(r.anim.sample(1, 1f), 0f, 90f, 0f, 0.05f));
        check("5 关节顺序反转：warning=null（IBM 按各自关节顺序校验通过）", r.warning == null);

        // 5.2 两个 skinned 节点分别用 skin0 [0,1] 与 skin1 [1,0]，共用同一 mesh 与 accessor
        QuadCfg ms = new QuadCfg();
        ms.withUv = false;
        ms.secondSkinNode = true;
        RiggedImport m = ModelImporter.importRigged(quadGlb(ms), "multiskin.glb");
        check("5 多 skin 共用关节：只建 2 根骨，不重复、不追加静态骨",
                m.rig != null && m.rig.bones.size() == 2
                        && m.rig.bones.get(0).parent == -1 && m.rig.bones.get(1).parent == 0);
        check("5 两个 skinned 节点网格合并：8 顶点 / 4 三角形，节点变换都被忽略",
                m.mesh.vertexCount() == 8 && m.mesh.triangleCount() == 4
                        && posNear(m.mesh, 0, -0.75f, 0f, 0f, 1e-4f)
                        && posNear(m.mesh, 4, -0.75f, 0f, 0f, 1e-4f)
                        && posNear(m.mesh, 6, 0.75f, 1.5f, 0f, 1e-4f));
        check("5 skin0 节点：下排→骨0、上排→骨1；skin1 节点（关节顺序 [1,0]）：下排→骨1、上排→骨0",
                Arrays.equals(m.rig.boneA, new int[] { 0, 0, 1, 1, 1, 1, 0, 0 })
                        && Arrays.equals(m.rig.boneB, new int[] { -1, -1, -1, -1, -1, -1, -1, -1 })
                        && floatsNear(m.rig.weightA, new float[] { 1, 1, 1, 1, 1, 1, 1, 1 }, 0f));
        check("5 多 skin 权重满足不变量（8 顶点全部对齐）", validBindings(m.rig, 8));
        check("5 多 skin 无动画、无降级 → anim=null、warning=null",
                m.anim == null && m.warning == null);
    }

    private static void testSceneFallback() {
        // 不写 scenes/scene：把没有父节点的节点当根（0 与 2），不重复解析子节点
        QuadCfg cfg = basicsCfg();
        cfg.withUv = false;
        cfg.omitScenes = true;
        RiggedImport r = ModelImporter.importRigged(quadGlb(cfg), "noscene.glb");
        check("5 没写 scenes：仍解析出 4 顶点 / 2 三角形 / 2 骨 / 13 键动画（不重复顶点）",
                r.mesh.vertexCount() == 4 && r.mesh.triangleCount() == 2
                        && r.rig.bones.size() == 2 && r.rig.boundVertexCount == 4
                        && r.anim != null && r.anim.get(1) != null && r.anim.get(1).size() == 6);
        check("5 没写 scenes：restPos 与动画采样仍正确",
                nearV(r.rig.bones.get(1).restPos, 0f, 0.75f, 0f, 1e-4f)
                        && nearV(r.anim.sample(1, 1f), 0f, 90f, 0f, 0.05f)
                        && r.warning == null);
    }

    /* ============================================================ 第 6 组 */

    private static void testNoSkinFallbacks() {
        QuadCfg plain = new QuadCfg();
        plain.withSkin = false;
        plain.defineSkins = false;
        byte[] plainGlb = quadGlb(plain);
        RiggedImport pr = ModelImporter.importRigged(plainGlb, "plain.glb");
        check("6 无 skin：rig=null、anim=null、warning=null、hasRig=false",
                pr != null && pr.rig == null && pr.anim == null && pr.warning == null
                        && !pr.hasRig() && !pr.hasAnim());
        check("6 无 skin：网格与 importBytes 逐字节一致",
                sameMesh(pr.mesh, ModelImporter.importBytes(plainGlb, "plain.glb")));

        QuadCfg animPlain = new QuadCfg();
        animPlain.withSkin = false;
        animPlain.defineSkins = false;
        animPlain.rot(1, "LINEAR", f(0f, 1f), qKeys(qIdentity(), qY(90f)));
        byte[] animPlainGlb = quadGlb(animPlain);
        RiggedImport ar = ModelImporter.importRigged(animPlainGlb, "anim.glb");
        check("6 无 skin + 动画：rig=null、anim=null，网格仍与 importBytes 一致",
                ar.rig == null && ar.anim == null
                        && sameMesh(ar.mesh, ModelImporter.importBytes(animPlainGlb, "anim.glb")));
        check("6 无 skin + 动画：warning 提示动画已忽略",
                ar.warning != null && ar.warning.contains("动画已忽略")
                        && ar.warning.contains("没有可用的骨骼"));

        QuadCfg unused = new QuadCfg();
        unused.withSkin = false;
        unused.defineSkins = true;
        byte[] unusedGlb = quadGlb(unused);
        RiggedImport ur = ModelImporter.importRigged(unusedGlb, "unused.glb");
        check("6 skin 定义了但没被节点引用：rig=null、warning 提示、网格与 importBytes 一致",
                ur.rig == null && ur.anim == null
                        && ur.warning != null && ur.warning.contains("skin")
                        && sameMesh(ur.mesh, ModelImporter.importBytes(unusedGlb, "unused.glb")));

        QuadCfg noWeights = new QuadCfg();
        noWeights.withUv = false;
        noWeights.omitJoints = true;
        noWeights.omitWeights = true;
        byte[] noWeightsGlb = quadGlb(noWeights);
        RiggedImport nr = ModelImporter.importRigged(noWeightsGlb, "noweights.glb");
        check("6 节点带 skin 但 primitive 无 JOINTS_0/WEIGHTS_0：rig=null、anim=null、回退旧网格",
                nr.rig == null && nr.anim == null
                        && sameMesh(nr.mesh, ModelImporter.importBytes(noWeightsGlb, "noweights.glb")));
        check("6 无权重回退：warning 提到 JOINTS_0/WEIGHTS_0",
                nr.warning != null && nr.warning.contains("JOINTS_0/WEIGHTS_0"));

        QuadCfg onlyJoints = new QuadCfg();
        onlyJoints.withUv = false;
        onlyJoints.omitWeights = true;
        byte[] onlyJointsGlb = quadGlb(onlyJoints);
        RiggedImport jr = ModelImporter.importRigged(onlyJointsGlb, "onlyjoints.glb");
        check("6 只有 JOINTS_0 没有 WEIGHTS_0：回退普通网格 + warning",
                jr.rig == null && jr.anim == null && jr.warning != null
                        && jr.warning.contains("JOINTS_0/WEIGHTS_0")
                        && sameMesh(jr.mesh, ModelImporter.importBytes(onlyJointsGlb, "onlyjoints.glb")));
    }

    /* ============================================================ 第 7 组 */

    private static void testImportBytesUnchanged() {
        QuadCfg rig = new QuadCfg();
        rig.rot(1, "LINEAR", f(0f, 1f), qKeys(qIdentity(), qY(90f)));
        QuadCfg plain = new QuadCfg();
        plain.withSkin = false;
        plain.defineSkins = false;
        byte[] rigGlb = quadGlb(rig);
        byte[] plainGlb = quadGlb(plain);

        MeshData oldRig = ModelImporter.importBytes(rigGlb, "rig.glb");
        MeshData oldPlain = ModelImporter.importBytes(plainGlb, "plain.glb");
        check("7 带 skin 的 GLB 走 importBytes：结果与同几何无 skin GLB 逐字节一致（skin 被旧路径忽略）",
                sameMesh(oldRig, oldPlain) && oldRig.vertexCount() == 4 && oldRig.triangleCount() == 2);
        check("7 importBytes 旧流程仍烘焙网格节点变换（T(5,0,0)+Rz90 后归一化）",
                posNear(oldRig, 0, 0.75f, 0f, 0f, 1e-4f)
                        && posNear(oldRig, 1, 0.75f, 1.5f, 0f, 1e-4f)
                        && posNear(oldRig, 2, -0.75f, 1.5f, 0f, 1e-4f)
                        && posNear(oldRig, 3, -0.75f, 0f, 0f, 1e-4f));
        float[] expectedUv = { 0f, 0f, 1f, 0f, 1f, 1f, 0f, 0f, 1f, 1f, 0f, 1f };
        check("7 importBytes 旧流程仍保留 UV 且角顺序不变",
                oldRig.hasUv() && oldRig.uv != null && oldRig.uv.length == 12
                        && floatsNear(oldRig.uv, expectedUv, 1e-6f));

        RiggedImport rr = ModelImporter.importRigged(rigGlb, "rig.glb");
        check("7 importRigged 走骨骼路径：skinned 网格节点变换被忽略，位置与旧路径不同",
                !samePositions(oldRig, rr.mesh)
                        && posNear(rr.mesh, 0, -0.75f, 0f, 0f, 1e-4f)
                        && posNear(rr.mesh, 2, 0.75f, 1.5f, 0f, 1e-4f));

        RiggedImport rp = ModelImporter.importRigged(plainGlb, "plain.glb");
        check("7 无 skin 时 importRigged 与 importBytes 结果逐字节一致", sameMesh(rp.mesh, oldPlain));

        // 重复位置的几何：importBytes 仍焊接；importRigged 保留 6 个原始顶点，权重不错位
        QuadCfg dup = new QuadCfg();
        dup.withUv = false;
        dup.positions = new float[] { -1f, 0f, 0f, 1f, 0f, 0f, 1f, 2f, 0f, -1f, 2f, 0f, 1f, 0f, 0f, -1f, 2f, 0f };
        dup.indices = new int[] { 0, 1, 2, 0, 4, 5 };
        dup.joints = new int[] {
                0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0,
                1, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0
        };
        dup.weights = new float[] {
                1, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0,
                1, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0
        };
        QuadCfg dupPlain = new QuadCfg();
        dupPlain.withUv = false;
        dupPlain.withSkin = false;
        dupPlain.defineSkins = false;
        dupPlain.positions = dup.positions;
        dupPlain.indices = dup.indices;
        byte[] dupGlb = quadGlb(dup);
        byte[] dupPlainGlb = quadGlb(dupPlain);
        RiggedImport dr = ModelImporter.importRigged(dupGlb, "dup.glb");
        MeshData oldDup = ModelImporter.importBytes(dupGlb, "dup.glb");
        check("7 重复位置：importRigged 保留 6 个原始顶点，权重数组长度与顶点对齐",
                dr.mesh.vertexCount() == 6 && dr.mesh.triangleCount() == 2
                        && dr.rig.boundVertexCount == 6
                        && dr.rig.boneA.length == 6 && dr.rig.boneB.length == 6 && dr.rig.weightA.length == 6);
        check("7 重复位置：importBytes 仍按旧流程焊接成 4 顶点 / 2 三角形",
                oldDup.vertexCount() == 4 && oldDup.triangleCount() == 2);
        check("7 重复位置：importBytes 结果与同几何无 skin GLB 一致",
                sameMesh(oldDup, ModelImporter.importBytes(dupPlainGlb, "dup.glb")));
        check("7 重复位置：权重与最终顶点一一对应（boneA [0,0,1,1,0,1]）",
                Arrays.equals(dr.rig.boneA, new int[] { 0, 0, 1, 1, 0, 1 })
                        && validBindings(dr.rig, 6));
        check("7 重复位置：rigged 顶点顺序不变、归一化位置正确",
                posNear(dr.mesh, 0, -0.75f, 0f, 0f, 1e-4f)
                        && posNear(dr.mesh, 2, 0.75f, 1.5f, 0f, 1e-4f)
                        && posNear(dr.mesh, 4, 0.75f, 0f, 0f, 1e-4f)
                        && posNear(dr.mesh, 5, -0.75f, 1.5f, 0f, 1e-4f));
    }

    /* ============================================================ 第 8 组 */

    private static void testAnimationWarnings() {
        QuadCfg cfg = new QuadCfg();
        cfg.withUv = false;
        // 子骨正常 LINEAR：t=0 绑定、t=0.5 Ry90、t=1 Ry180
        cfg.rot(1, "LINEAR", f(0f, 0.5f, 1f), qKeys(qIdentity(), qY(90f), qY(180f)));
        // 根骨：时间乱序 + 零四元数（t=2 的 (0,0,0,0) 按绑定姿态处理）
        cfg.rot(0, "LINEAR", f(1f, 0f, 2f), qKeys(qZ(90f), qIdentity(), new float[] { 0f, 0f, 0f, 0f }));
        cfg.vec(1, "translation", "LINEAR", f(0f, 1f), vKeys(v(0f, 0f, 0f), v(0f, 1f, 0f)));
        cfg.vec(1, "scale", "LINEAR", f(0f, 1f), vKeys(v(1f, 1f, 1f), v(2f, 2f, 2f)));
        cfg.cubic(0, f(0f, 1f));
        cfg.rot(2, "LINEAR", f(0f), qKeys(qIdentity())); // node2 是网格节点，不是骨骼
        cfg.weightsChannel();
        cfg.secondAnimation = true;
        RiggedImport r = ModelImporter.importRigged(quadGlb(cfg), "animwarn.glb");
        check("8 有可用 rotation 通道：mesh/rig/anim 仍正常返回", r.mesh != null && r.rig != null && r.anim != null);
        check("8 多段动画：warning 提示只导入第 1 段（2 段）",
                r.warning != null && r.warning.contains("2 段动画") && r.warning.contains("只导入第 1 段"));
        check("8 translation 通道被忽略并有 warning",
                r.warning != null && r.warning.contains("translation"));
        check("8 scale 通道被忽略并有 warning", r.warning != null && r.warning.contains("scale"));
        check("8 CUBICSPLINE 通道被忽略并有 warning",
                r.warning != null && r.warning.contains("CUBICSPLINE"));
        check("8 非骨骼目标通道被忽略并有 warning",
                r.warning != null && r.warning.contains("不是骨骼"));
        check("8 morph 权重通道被忽略并有 warning",
                r.warning != null && r.warning.contains("morph"));
        check("8 时间未排序被排序并有 warning", r.warning != null && r.warning.contains("未排序"));
        check("8 零四元数按绑定姿态处理并有 warning",
                r.warning != null && r.warning.contains("四元数无效"));
        check("8 tracks 仍按骨骼下标对齐（根骨、子骨各一条）",
                r.anim.get(0) != null && r.anim.get(1) != null
                        && r.anim.tracks.size() == 2);
        check("8 子骨 LINEAR 采样：t=0.25 → (0,45,0)；t=0.75 → (0,135,0)；t=1 → (0,180,0)",
                nearV(r.anim.sample(1, 0.25f), 0f, 45f, 0f, 0.1f)
                        && nearV(r.anim.sample(1, 0.75f), 0f, 135f, 0f, 0.1f)
                        && nearV(r.anim.sample(1, 1f), 0f, 180f, 0f, 0.1f));
        check("8 根骨乱序键排序后：t=0 为 0、t=0.5 为 (0,0,45)、t=1 为 (0,0,90)、t=2 为 0",
                nearV(r.anim.sample(0, 0f), 0f, 0f, 0f, 0.05f)
                        && nearV(r.anim.sample(0, 0.5f), 0f, 0f, 45f, 0.1f)
                        && nearV(r.anim.sample(0, 1f), 0f, 0f, 90f, 0.05f)
                        && nearV(r.anim.sample(0, 2f), 0f, 0f, 0f, 0.05f));
        check("8 动画采样结果仍满足权重合法（不影响骨架）", validBindings(r.rig, 4));

        // 只有 translation 通道 → 没有可用旋转轨道，anim=null 但骨架/网格仍在
        QuadCfg onlyTrans = new QuadCfg();
        onlyTrans.withUv = false;
        onlyTrans.vec(1, "translation", "LINEAR", f(0f, 1f), vKeys(v(0f, 0f, 0f), v(0f, 1f, 0f)));
        RiggedImport ot = ModelImporter.importRigged(quadGlb(onlyTrans), "onlytrans.glb");
        check("8 只有 translation 通道：anim=null、网格/骨架仍返回、warning 说明",
                ot.mesh != null && ot.rig != null && ot.anim == null && !ot.hasAnim()
                        && ot.warning != null && ot.warning.contains("translation")
                        && ot.warning.contains("没有可用的骨骼旋转通道"));

        // 只有 CUBICSPLINE → 同样 anim=null
        QuadCfg onlyCubic = new QuadCfg();
        onlyCubic.withUv = false;
        onlyCubic.cubic(1, f(0f, 1f));
        RiggedImport oc = ModelImporter.importRigged(quadGlb(onlyCubic), "onlycubic.glb");
        check("8 只有 CUBICSPLINE：anim=null、warning 说明",
                oc.mesh != null && oc.rig != null && oc.anim == null
                        && oc.warning != null && oc.warning.contains("CUBICSPLINE"));

        // morph targets：不支持但网格/骨架照常导入，只给 warning
        QuadCfg morph = new QuadCfg();
        morph.withUv = false;
        morph.morphTargets = true;
        RiggedImport mr = ModelImporter.importRigged(quadGlb(morph), "morph.glb");
        check("8 morph 目标（targets）被忽略：网格/骨架照常返回，warning 提到 morph 目标",
                mr.mesh != null && mr.mesh.vertexCount() == 4 && mr.rig != null
                        && mr.warning != null && mr.warning.contains("morph 目标"));
    }

    private static void testEulerContinuity() {
        QuadCfg cfg = new QuadCfg();
        cfg.withUv = false;
        // 连续绕 Y 转 0° → 120° → 240°：原始欧拉角为 0,120,-120；展开后应为 0,120,240，
        // 这样 BoneTrack 的欧拉角线性插值才会走短弧（120→240），而不是倒转回 0°。
        cfg.rot(1, "LINEAR", f(0f, 1f, 2f), qKeys(qIdentity(), qY(120f), qY(240f)));
        RiggedImport r = ModelImporter.importRigged(quadGlb(cfg), "eulerwrap.glb");
        BoneTrack tr = r.anim == null ? null : r.anim.get(1);
        check("8 欧拉角展开：键值 0/120/240（跨 180° 连续，旋转不变）",
                tr != null && tr.size() == 3
                        && nearV(tr.keys.get(0).rot, 0f, 0f, 0f, 0.05f)
                        && nearV(tr.keys.get(1).rot, 0f, 120f, 0f, 0.05f)
                        && nearV(tr.keys.get(2).rot, 0f, 240f, 0f, 0.05f));
        check("8 欧拉角展开：t=1.5 线性插值走短弧 → (0,180,0)（未展开会回到 0°）",
                r.anim != null && nearV(r.anim.sample(1, 1.5f), 0f, 180f, 0f, 0.1f));
        Vec3 sampled = r.anim == null ? null : r.anim.sample(1, 2f);
        Mat4 a = sampled == null ? new Mat4() : Mat4.rotationEuler(new Vec3(
                (float) Math.toRadians(sampled.x), (float) Math.toRadians(sampled.y),
                (float) Math.toRadians(sampled.z)));
        Mat4 b = Mat4.rotationY((float) Math.toRadians(240f));
        boolean sameMatrix = true;
        for (int i = 0; i < 16; i++) if (!(Math.abs(a.m[i] - b.m[i]) <= 1e-4f)) sameMatrix = false;
        check("8 欧拉角展开：展开后的 240° 与 Ry(240°) 旋转矩阵一致（等价旋转不变）", sameMatrix);
    }

    /* ============================================================ 第 9 组 */

    private static void testBadRigFiles() {
        QuadCfg c = new QuadCfg();
        c.badJointIndex = true;
        expectRigIae("9 skin.joints 下标越界", quadGlb(c), "bad.glb", "joints");

        c = new QuadCfg();
        c.badSkinRef = true;
        expectRigIae("9 节点 skin 下标越界", quadGlb(c), "bad.glb", "skin 下标越界");

        c = new QuadCfg();
        c.badIbmCount = true;
        expectRigIae("9 inverseBindMatrices 数量与 joints 不一致", quadGlb(c), "bad.glb", "inverseBindMatrices");

        c = new QuadCfg();
        c.badJointsCount = true;
        expectRigIae("9 JOINTS_0 数量与 POSITION 不一致", quadGlb(c), "bad.glb", "JOINTS_0");

        c = new QuadCfg();
        c.jointsF32 = true;
        expectRigIae("9 JOINTS_0 用 F32（不支持的分量类型）", quadGlb(c), "bad.glb", "JOINTS_0");

        c = new QuadCfg();
        c.weightsU8Raw = true;
        expectRigIae("9 WEIGHTS_0 用未标 normalized 的 U8", quadGlb(c), "bad.glb", "normalized");

        c = new QuadCfg();
        c.rot(1, "LINEAR", f(0f, 1f), qKeys(qIdentity(), qY(90f)));
        c.badAnimCount = true;
        expectRigIae("9 动画关键帧 input/output 数量不一致", quadGlb(c), "bad.glb", "关键帧数量不一致");

        c = new QuadCfg();
        c.childExtra = "\"children\":[0]";
        expectRigIae("9 节点层级循环引用", quadGlb(c), "bad.glb", "循环引用");

        c = new QuadCfg();
        c.badSceneRoot = true;
        expectRigIae("9 场景根节点下标越界", quadGlb(c), "bad.glb", "节点下标越界");

        expectRigIae("9 文件头魔数不对", utf8("not a glb at all!"), "bad.glb", "GLB");
        expectRigIae("9 文件太小", utf8("glTF"), "small.glb", "太小");
        expectRigIae("9 .gltf 文件名", quadGlb(new QuadCfg()), "rig.gltf", ".gltf");
        expectRigIae("9 空字节", new byte[0], "empty.glb", "空的");
        expectRigIae("9 认不出的格式", utf8("hello world, not a model"), "x.bin", "认不出");
    }

    /* ============================================================ 第 10 组 */

    private static void testProgressAndCallback() {
        byte[] glb = quadGlb(basicsCfg());
        Recorder rec = new Recorder();
        RiggedImport r = ModelImporter.importRigged(glb, "rig.glb", rec);
        check("10 导入成功且收到进度事件", r != null && r.warning == null && rec.events.size() > 0);
        check("10 进度只出现 STAGE_PARSE/STAGE_WELD", onlyKnownStages(rec.events));
        check("10 PARSE 进度格式正确、单调不减、从 0 到 100",
                progressWellFormed(rec.events, ModelImporter.STAGE_PARSE)
                        && firstEvent(rec.events, ModelImporter.STAGE_PARSE) != null
                        && firstEvent(rec.events, ModelImporter.STAGE_PARSE)[1] == 0
                        && lastEvent(rec.events, ModelImporter.STAGE_PARSE) != null
                        && lastEvent(rec.events, ModelImporter.STAGE_PARSE)[1] == 100);
        check("10 WELD 进度 0/100 → 100/100（有 skin 时只做归一化也走该阶段）",
                progressWellFormed(rec.events, ModelImporter.STAGE_WELD)
                        && firstEvent(rec.events, ModelImporter.STAGE_WELD) != null
                        && firstEvent(rec.events, ModelImporter.STAGE_WELD)[1] == 0
                        && lastEvent(rec.events, ModelImporter.STAGE_WELD) != null
                        && lastEvent(rec.events, ModelImporter.STAGE_WELD)[1] == 100);

        final int[] calls = { 0 };
        ModelImporter.Progress throwing = new ModelImporter.Progress() {
            @Override
            public void onProgress(int stage, int done, int total) {
                calls[0]++;
                throw new RuntimeException("ui boom");
            }
        };
        boolean survived = true;
        RiggedImport rt = null;
        try {
            rt = ModelImporter.importRigged(glb, "rig.glb", throwing);
        } catch (Throwable t) {
            survived = false;
        }
        check("10 进度回调抛异常不会打断导入", survived && rt != null && calls[0] > 0);
        check("10 回调抛异常时结果与无回调完全一致（网格/骨架/动画采样）", sameImport(rt, r));

        RiggedImport rn = ModelImporter.importRigged(glb, "rig.glb", null);
        check("10 null 进度回调结果一致", sameImport(rn, r));
    }

    /* ============================================================ 第 11 组 */

    private static void testApiEdges() {
        // OBJ 走 importRigged：只有网格
        String obj = "v 0 0 0\nv 1 0 0\nv 0 1 0\nf 1 2 3\n";
        byte[] objBytes = utf8(obj);
        RiggedImport o = ModelImporter.importRigged(objBytes, "tri.obj");
        check("11 OBJ：rig=null、anim=null、warning=null，网格与 importBytes 一致",
                o.rig == null && o.anim == null && o.warning == null
                        && sameMesh(o.mesh, ModelImporter.importBytes(objBytes, "tri.obj")));

        // 无扩展名：按内容猜
        byte[] glb = quadGlb(basicsCfg());
        RiggedImport byMagic = ModelImporter.importRigged(glb, "model");
        RiggedImport byName = ModelImporter.importRigged(glb, "rig.glb");
        check("11 无扩展名但内容为 GLB：与 .glb 结果一致（rig/anim 都解析）",
                byMagic.rig != null && byMagic.anim != null && sameImport(byMagic, byName));
        RiggedImport objByMagic = ModelImporter.importRigged(objBytes, "model");
        check("11 无扩展名但内容是 OBJ：按 OBJ 导入，rig=null",
                objByMagic.mesh != null && objByMagic.rig == null
                        && sameMesh(objByMagic.mesh, ModelImporter.importBytes(objBytes, "tri.obj")));

        // .glb 扩展名 + OBJ 内容：与 importBytes 一样报魔数错误
        expectRigIae("11 .glb 扩展名但内容不是 GLB", objBytes, "fake.glb", "GLB");
    }

    /* ============================================================ QuadCfg / quadGlb */

    private static final class AnimCh {
        int node;
        String path = "rotation";
        String interpolation = "LINEAR";
        String type = "VEC4";
        float[] times;
        float[] values;
    }

    /** 标准 4 顶点 / 2 三角形 / 2 关节（可选 3 关节 / 第二 skin）小 GLB 的配置。 */
    private static final class QuadCfg {
        boolean withSkin = true;
        boolean defineSkins = true;
        boolean withIbm = true;
        boolean ibmMismatch = false;
        boolean withUv = true;
        boolean omitJoints = false;
        boolean omitWeights = false;
        boolean joints1 = false;
        boolean secondSkinNode = false;
        boolean unskinnedNode = false;
        boolean omitScenes = false;
        boolean extraJoint = false;
        boolean badJointIndex = false;
        boolean badSkinRef = false;
        boolean badIbmCount = false;
        boolean badJointsCount = false;
        boolean jointsF32 = false;
        boolean jointsU8 = false;
        boolean weightsU8Raw = false;
        boolean weightsU8Norm = false;
        boolean badSceneRoot = false;
        boolean badAnimCount = false;
        boolean secondAnimation = false;
        boolean morphTargets = false;
        float[] positions = QUAD_POS;
        int[] indices = QUAD_TRI;
        int[] joints = QUAD_JOINTS;
        float[] weights = QUAD_WEIGHTS;
        int[] jointNodes = null; // 默认 [0,1]（extraJoint 时 [0,1,2]）
        float[] rootT = { 0f, 0f, 0f };
        float[] rootR = null;
        float[] childT = { 0f, 1f, 0f };
        float[] childR = null;
        float[] endT = { 0f, 1f, 0f };
        float[] endR = null;
        float[] meshT = { 5f, 0f, 0f };
        float[] meshR = { 0f, 0f, 0.7071068f, 0.7071068f }; // 绕 Z 90°（skinned 节点应被忽略）
        String rootExtra = "";
        String childExtra = "";
        String endExtra = "";
        final ArrayList<AnimCh> channels = new ArrayList<AnimCh>();

        void rot(int node, String interpolation, float[] times, float[] quats) {
            AnimCh ch = new AnimCh();
            ch.node = node;
            ch.path = "rotation";
            ch.type = "VEC4";
            ch.interpolation = interpolation;
            ch.times = times;
            ch.values = quats;
            channels.add(ch);
        }

        void vec(int node, String path, String interpolation, float[] times, float[] values) {
            AnimCh ch = new AnimCh();
            ch.node = node;
            ch.path = path;
            ch.type = "VEC3";
            ch.interpolation = interpolation;
            ch.times = times;
            ch.values = values;
            channels.add(ch);
        }

        void cubic(int node, float[] times) {
            float[] vals = new float[times.length * 4];
            for (int i = 0; i < times.length; i++) vals[i * 4 + 3] = 1f;
            AnimCh ch = new AnimCh();
            ch.node = node;
            ch.path = "rotation";
            ch.type = "VEC4";
            ch.interpolation = "CUBICSPLINE";
            ch.times = times;
            ch.values = vals;
            channels.add(ch);
        }

        void weightsChannel() {
            AnimCh ch = new AnimCh();
            ch.node = -1;
            ch.path = "weights";
            ch.type = "SCALAR";
            ch.interpolation = "LINEAR";
            ch.times = new float[] { 0f };
            ch.values = new float[] { 0f };
            channels.add(ch);
        }
    }

    /**
     * 把 QuadCfg 拼成 GLB：
     * nodes = [0 BoneRoot, 1 BoneTip, (2 BoneEnd 可选), meshNode(s)]；
     * 默认 mesh node（index 2）带 T(5,0,0)+Rz90（skinned 导入应忽略）。
     */
    private static byte[] quadGlb(QuadCfg cfg) {
        boolean extra = cfg.extraJoint;
        int meshNodeIndex = extra ? 3 : 2;
        int[] jointNodes = cfg.jointNodes != null ? cfg.jointNodes
                : (extra ? new int[] { 0, 1, 2 } : new int[] { 0, 1 });
        int vertexCount = cfg.positions.length / 3;
        Mat4 rootWorld = nodeWorld(cfg.rootT, cfg.rootR);
        Mat4 childWorld = rootWorld.mul(nodeWorld(cfg.childT, cfg.childR));
        Mat4 endWorld = childWorld.mul(nodeWorld(cfg.endT, cfg.endR));
        Mat4[] jointWorld = new Mat4[] { rootWorld, childWorld, endWorld };

        GlbBuilder b = new GlbBuilder();
        int posAcc = b.addF32("VEC3", cfg.positions);
        int idxAcc = b.addU16("SCALAR", false, cfg.indices);
        int uvAcc = -1;
        if (cfg.withUv) {
            if (cfg.positions.length != 12) throw new IllegalStateException("自定义顶点数时请关闭 UV");
            uvAcc = b.addF32("VEC2", QUAD_UV);
        }

        int jointsAcc = -1;
        int weightsAcc = -1;
        if (cfg.withSkin && !cfg.omitJoints) {
            int[] jv = cfg.joints;
            if (cfg.badJointsCount) {
                // 少一个顶点的 JOINTS_0（accessor.count = vertexCount - 1）
                int[] smaller = new int[(vertexCount - 1) * 4];
                System.arraycopy(jv, 0, smaller, 0, smaller.length);
                jv = smaller;
            }
            if (cfg.jointsF32) {
                float[] fv = new float[jv.length];
                for (int i = 0; i < jv.length; i++) fv[i] = jv[i];
                jointsAcc = b.addF32("VEC4", fv);
            } else if (cfg.jointsU8) {
                jointsAcc = b.addU8("VEC4", false, jv);
            } else {
                jointsAcc = b.addU16("VEC4", false, jv);
            }
        }
        if (cfg.withSkin && !cfg.omitWeights) {
            if (cfg.weightsU8Raw || cfg.weightsU8Norm) {
                int[] wv = new int[cfg.weights.length];
                for (int i = 0; i < wv.length; i++) wv[i] = Math.round(cfg.weights[i] * 255f);
                weightsAcc = b.addU8("VEC4", cfg.weightsU8Norm, wv);
            } else {
                weightsAcc = b.addF32("VEC4", cfg.weights);
            }
        }
        int j1Acc = -1;
        int w1Acc = -1;
        if (cfg.joints1) {
            int[] j1 = new int[vertexCount * 4];
            float[] w1 = new float[vertexCount * 4];
            j1Acc = b.addU16("VEC4", false, j1);
            w1Acc = b.addF32("VEC4", w1);
        }

        int ibmAcc = -1;
        int ibmAcc2 = -1;
        if (cfg.defineSkins && cfg.withIbm) {
            if (cfg.ibmMismatch) {
                // 故意写单位阵（与子骨真实绑定姿态 (0,1,0) 不一致）
                float[] vals = new float[jointNodes.length * 16];
                for (int j = 0; j < jointNodes.length; j++) {
                    Mat4 id = new Mat4();
                    System.arraycopy(id.m, 0, vals, j * 16, 16);
                }
                if (cfg.badIbmCount) {
                    float[] smaller = new float[16];
                    System.arraycopy(vals, 0, smaller, 0, 16);
                    vals = smaller;
                }
                ibmAcc = b.addF32("MAT4", vals);
            } else {
                float[] vals = new float[jointNodes.length * 16];
                for (int j = 0; j < jointNodes.length; j++) {
                    Mat4 inv = jointWorld[jointNodes[j]].invert();
                    System.arraycopy(inv.m, 0, vals, j * 16, 16);
                }
                if (cfg.badIbmCount) {
                    float[] smaller = new float[16];
                    System.arraycopy(vals, 0, smaller, 0, 16);
                    vals = smaller;
                }
                ibmAcc = b.addF32("MAT4", vals);
            }
            if (cfg.secondSkinNode) {
                int[] revJoints = new int[] { 1, 0 };
                float[] vals = new float[revJoints.length * 16];
                for (int j = 0; j < revJoints.length; j++) {
                    Mat4 inv = jointWorld[revJoints[j]].invert();
                    System.arraycopy(inv.m, 0, vals, j * 16, 16);
                }
                ibmAcc2 = b.addF32("MAT4", vals);
            }
        }

        String attrs = "{"
                + "\"POSITION\":" + posAcc
                + (cfg.withUv ? ",\"TEXCOORD_0\":" + uvAcc : "")
                + (jointsAcc >= 0 ? ",\"JOINTS_0\":" + jointsAcc : "")
                + (weightsAcc >= 0 ? ",\"WEIGHTS_0\":" + weightsAcc : "")
                + (j1Acc >= 0 ? ",\"JOINTS_1\":" + j1Acc + ",\"WEIGHTS_1\":" + w1Acc : "")
                + "}";

        // 动画
        String animationsJson = "";
        if (!cfg.channels.isEmpty()) {
            StringBuilder chs = new StringBuilder("[");
            StringBuilder samps = new StringBuilder("[");
            for (int ci = 0; ci < cfg.channels.size(); ci++) {
                AnimCh ch = cfg.channels.get(ci);
                int comps = typeComponents(ch.type);
                int inAcc = b.addF32("SCALAR", ch.times);
                int outCount = ch.times.length;
                if (cfg.badAnimCount && ci == 0) outCount = Math.max(1, ch.times.length - 1);
                float[] outVals = ch.values;
                if (outCount * comps != outVals.length) {
                    float[] trimmed = new float[outCount * comps];
                    System.arraycopy(outVals, 0, trimmed, 0, Math.min(trimmed.length, outVals.length));
                    outVals = trimmed;
                }
                int outAcc = b.addF32(ch.type, outVals);
                if (ci > 0) {
                    chs.append(',');
                    samps.append(',');
                }
                chs.append("{\"sampler\":").append(ci).append(",\"target\":");
                if (ch.node < 0) {
                    chs.append("{\"path\":\"").append(ch.path).append("\"}");
                } else {
                    chs.append("{\"node\":").append(ch.node).append(",\"path\":\"").append(ch.path).append("\"}");
                }
                chs.append('}');
                samps.append("{\"input\":").append(inAcc).append(",\"output\":").append(outAcc)
                        .append(",\"interpolation\":\"").append(ch.interpolation).append("\"}");
            }
            chs.append(']');
            samps.append(']');
            String one = "{\"channels\":" + chs + ",\"samplers\":" + samps + "}";
            animationsJson = "[" + one + (cfg.secondAnimation ? "," + one : "") + "]";
        }

        // 节点
        String meshFields = fields(trFields(cfg.meshT, cfg.meshR));
        String meshNode = node("QuadMesh",
                "\"mesh\":0",
                cfg.withSkin ? "\"skin\":" + (cfg.badSkinRef ? 5 : 0) : "",
                meshFields);
        StringBuilder nodesJson = new StringBuilder("[");
        nodesJson.append(node("BoneRoot", trFields(cfg.rootT, cfg.rootR), "\"children\":[1]", cfg.rootExtra));
        nodesJson.append(',');
        nodesJson.append(node("BoneTip", trFields(cfg.childT, cfg.childR),
                extra ? "\"children\":[2]" : "", cfg.childExtra));
        nodesJson.append(',');
        if (extra) {
            nodesJson.append(node("BoneEnd", trFields(cfg.endT, cfg.endR), cfg.endExtra));
            nodesJson.append(',');
        }
        nodesJson.append(meshNode);
        if (cfg.secondSkinNode) {
            nodesJson.append(',');
            nodesJson.append(node("QuadMesh2", "\"mesh\":0", "\"skin\":1", meshFields));
        }
        if (cfg.unskinnedNode) {
            nodesJson.append(',');
            nodesJson.append(node("Prop", "\"mesh\":0", meshFields));
        }
        nodesJson.append(']');

        // skin
        String skinsJson = "";
        if (cfg.defineSkins) {
            StringBuilder s = new StringBuilder("[");
            s.append("{\"joints\":[");
            for (int j = 0; j < jointNodes.length; j++) {
                if (j > 0) s.append(',');
                if (cfg.badJointIndex && j == 0) s.append(9); // 不存在的节点
                else s.append(jointNodes[j]);
            }
            s.append(']');
            if (cfg.withIbm) s.append(",\"inverseBindMatrices\":").append(ibmAcc);
            s.append('}');
            if (cfg.secondSkinNode) {
                s.append(",{\"joints\":[1,0]");
                if (cfg.withIbm) s.append(",\"inverseBindMatrices\":").append(ibmAcc2);
                s.append('}');
            }
            s.append(']');
            skinsJson = s.toString();
        }

        String sceneRoots = cfg.badSceneRoot
                ? "[0," + meshNodeIndex + ",9]"
                : ((cfg.secondSkinNode || cfg.unskinnedNode) ? "[0,2,3]" : "[0," + meshNodeIndex + "]");
        String json = "{\"asset\":{\"version\":\"2.0\"}," + fields(
                cfg.omitScenes ? "" : "\"scene\":0",
                cfg.omitScenes ? "" : "\"scenes\":[{\"nodes\":" + sceneRoots + "}]",
                "\"nodes\":" + nodesJson,
                "\"meshes\":[{\"primitives\":[{\"attributes\":" + attrs + ",\"indices\":" + idxAcc
                        + (cfg.morphTargets ? ",\"targets\":[{\"POSITION\":" + posAcc + "}]" : "") + "}]}]",
                cfg.defineSkins ? "\"skins\":" + skinsJson : "",
                animationsJson.length() > 0 ? "\"animations\":" + animationsJson : "",
                "\"accessors\":[" + b.accessors + "]",
                "\"bufferViews\":[" + b.views + "]",
                "\"buffers\":[{\"byteLength\":" + align4(b.binLength) + "}]"
        ) + "}";
        return buildGlb(json, b.buffer());
    }

    /* ============================================================ GLB / BIN 构造工具 */

    /** 测试用二进制 + accessor/bufferView 构造器：每个 accessor 独占一个 bufferView，数据 4 字节对齐。 */
    private static final class GlbBuilder {
        final StringBuilder accessors = new StringBuilder();
        final StringBuilder views = new StringBuilder();
        byte[] bin = new byte[256];
        int binLength;
        int viewCount;

        int addF32(String type, float[] values) {
            int comps = typeComponents(type);
            int count = values.length / comps;
            int offset = align4(binLength);
            int byteLength = values.length * 4;
            ensure(offset + byteLength);
            for (int i = 0; i < values.length; i++) writeFloatLE(bin, offset + i * 4, values[i]);
            binLength = offset + byteLength;
            return addAccessor(type, 5126, false, count, offset, byteLength);
        }

        int addU16(String type, boolean normalized, int[] values) {
            int comps = typeComponents(type);
            int count = values.length / comps;
            int offset = align4(binLength);
            int byteLength = values.length * 2;
            ensure(offset + byteLength);
            for (int i = 0; i < values.length; i++) writeShortLE(bin, offset + i * 2, values[i]);
            binLength = offset + byteLength;
            return addAccessor(type, 5123, normalized, count, offset, byteLength);
        }

        int addU8(String type, boolean normalized, int[] values) {
            int comps = typeComponents(type);
            int count = values.length / comps;
            int offset = align4(binLength);
            int byteLength = values.length;
            ensure(offset + byteLength);
            for (int i = 0; i < values.length; i++) bin[offset + i] = (byte) values[i];
            binLength = offset + byteLength;
            return addAccessor(type, 5121, normalized, count, offset, byteLength);
        }

        private int addAccessor(String type, int componentType, boolean normalized,
                                int count, int offset, int byteLength) {
            if (viewCount > 0) {
                views.append(',');
                accessors.append(',');
            }
            views.append("{\"buffer\":0,\"byteOffset\":").append(offset)
                    .append(",\"byteLength\":").append(byteLength).append('}');
            accessors.append("{\"bufferView\":").append(viewCount)
                    .append(",\"componentType\":").append(componentType)
                    .append(normalized ? ",\"normalized\":true" : "")
                    .append(",\"count\":").append(count)
                    .append(",\"type\":\"").append(type).append("\"}");
            viewCount++;
            return viewCount - 1;
        }

        private void ensure(int size) {
            if (size <= bin.length) return;
            int cap = bin.length;
            while (cap < size) cap *= 2;
            byte[] bigger = new byte[cap];
            System.arraycopy(bin, 0, bigger, 0, binLength);
            bin = bigger;
        }

        byte[] buffer() {
            byte[] out = new byte[binLength];
            System.arraycopy(bin, 0, out, 0, binLength);
            return out;
        }
    }

    private static byte[] buildGlb(String json, byte[] bin) {
        byte[] jsonBytes = utf8(json);
        int jsonLength = align4(jsonBytes.length);
        int binLength = bin == null ? 0 : align4(bin.length);
        int total = 12 + 8 + jsonLength + (bin == null ? 0 : 8 + binLength);
        byte[] out = new byte[total];
        writeIntLE(out, 0, 0x46546C67); // 'glTF'
        writeIntLE(out, 4, 2);
        writeIntLE(out, 8, total);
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

    /* ============================================================ 节点/矩阵/四元数小工具 */

    private static Mat4 nodeWorld(float[] t, float[] r) {
        Mat4 m = new Mat4();
        if (t != null) m = m.mul(Mat4.translation(new Vec3(t[0], t[1], t[2])));
        if (r != null) m = m.mul(quatMat(r));
        return m;
    }

    /** 四元数 (x,y,z,w) → 旋转矩阵（与 ModelImporter 内部 quaternionMatrix 同一约定）。 */
    private static Mat4 quatMat(float[] q) {
        float x = q[0], y = q[1], z = q[2], w = q[3];
        float len = (float) Math.sqrt(x * x + y * y + z * z + w * w);
        if (len < 1e-6f) return new Mat4();
        x /= len;
        y /= len;
        z /= len;
        w /= len;
        Mat4 m = new Mat4();
        m.m[0] = 1f - 2f * (y * y + z * z);
        m.m[1] = 2f * (x * y + w * z);
        m.m[2] = 2f * (x * z - w * y);
        m.m[4] = 2f * (x * y - w * z);
        m.m[5] = 1f - 2f * (x * x + z * z);
        m.m[6] = 2f * (y * z + w * x);
        m.m[8] = 2f * (x * z + w * y);
        m.m[9] = 2f * (y * z - w * x);
        m.m[10] = 1f - 2f * (x * x + y * y);
        return m;
    }

    private static float[] qAxis(float ax, float ay, float az, float deg) {
        double half = Math.toRadians(deg) * 0.5;
        float s = (float) Math.sin(half);
        return new float[] { ax * s, ay * s, az * s, (float) Math.cos(half) };
    }

    private static float[] qX(float deg) { return qAxis(1f, 0f, 0f, deg); }
    private static float[] qY(float deg) { return qAxis(0f, 1f, 0f, deg); }
    private static float[] qZ(float deg) { return qAxis(0f, 0f, 1f, deg); }
    private static float[] qIdentity() { return new float[] { 0f, 0f, 0f, 1f }; }

    /** 四元数乘法（Hamilton；R(a*b) = R(a)R(b)，与 Mat4 列向量约定一致）。 */
    private static float[] qmul(float[] a, float[] b) {
        float ax = a[0], ay = a[1], az = a[2], aw = a[3];
        float bx = b[0], by = b[1], bz = b[2], bw = b[3];
        return new float[] {
                aw * bx + bw * ax + ay * bz - az * by,
                aw * by + bw * ay + az * bx - ax * bz,
                aw * bz + bw * az + ax * by - ay * bx,
                aw * bw - ax * bx - ay * by - az * bz
        };
    }

    private static float[] qKeys(float[]... qs) {
        float[] out = new float[qs.length * 4];
        for (int i = 0; i < qs.length; i++) System.arraycopy(qs[i], 0, out, i * 4, 4);
        return out;
    }

    private static float[] v(float x, float y, float z) { return new float[] { x, y, z }; }

    private static float[] vKeys(float[]... vs) {
        float[] out = new float[vs.length * 3];
        for (int i = 0; i < vs.length; i++) System.arraycopy(vs[i], 0, out, i * 3, 3);
        return out;
    }

    private static float[] f(float... values) { return values; }

    private static int typeComponents(String type) {
        if ("SCALAR".equals(type)) return 1;
        if ("VEC2".equals(type)) return 2;
        if ("VEC3".equals(type)) return 3;
        if ("VEC4".equals(type)) return 4;
        if ("MAT4".equals(type)) return 16;
        throw new IllegalArgumentException("unknown type " + type);
    }

    /* ============================================================ JSON 文本小工具 */

    private static String trFields(float[] t, float[] r) {
        StringBuilder sb = new StringBuilder();
        if (t != null) {
            sb.append("\"translation\":[").append(t[0]).append(',').append(t[1]).append(',')
                    .append(t[2]).append(']');
        }
        if (r != null) {
            if (sb.length() > 0) sb.append(',');
            sb.append("\"rotation\":[").append(r[0]).append(',').append(r[1]).append(',')
                    .append(r[2]).append(',').append(r[3]).append(']');
        }
        return sb.toString();
    }

    private static String fields(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (parts[i] == null || parts[i].length() == 0) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(parts[i]);
        }
        return sb.toString();
    }

    private static String node(String name, String... parts) {
        StringBuilder sb = new StringBuilder("{\"name\":\"").append(name).append('"');
        for (int i = 0; i < parts.length; i++) {
            if (parts[i] == null || parts[i].length() == 0) continue;
            sb.append(',').append(parts[i]);
        }
        sb.append('}');
        return sb.toString();
    }

    /* ============================================================ 断言/比较工具 */

    private static boolean posNear(MeshData m, int vertex, float x, float y, float z, float tol) {
        if (m == null || vertex < 0 || vertex >= m.vertexCount()) return false;
        int o = vertex * 3;
        return Math.abs(m.pos[o] - x) <= tol && Math.abs(m.pos[o + 1] - y) <= tol
                && Math.abs(m.pos[o + 2] - z) <= tol;
    }

    private static boolean nearV(Vec3 v, float x, float y, float z, float tol) {
        if (v == null) return false;
        return Math.abs(v.x - x) <= tol && Math.abs(v.y - y) <= tol && Math.abs(v.z - z) <= tol;
    }

    private static boolean near(float actual, float expected, float tol) {
        return Math.abs(actual - expected) <= tol;
    }

    private static boolean floatsNear(float[] a, float[] b, float tol) {
        if (a == null || b == null || a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (!(Math.abs(a[i] - b[i]) <= tol)) return false;
        }
        return true;
    }

    private static boolean floatsNear(float[] a, int offA, int offB, float[] b, int offBStart, float tol) {
        if (a == null || b == null) return false;
        if (offA < 0 || offA + offB > a.length || offBStart < 0 || offBStart + offB > b.length) return false;
        for (int i = 0; i < offB; i++) {
            if (!(Math.abs(a[offA + i] - b[offBStart + i]) <= tol)) return false;
        }
        return true;
    }

    /** 顶点逐分量比较（同一顶点数、同一顺序）。 */
    private static boolean samePositions(MeshData a, MeshData b) {
        if (a == null || b == null || a.pos.length != b.pos.length) return false;
        return floatsNear(a.pos, b.pos, 0f);
    }

    /** 网格逐字节一致（位置、索引、UV）。 */
    private static boolean sameMesh(MeshData a, MeshData b) {
        if (a == null || b == null) return false;
        if (a.pos.length != b.pos.length || a.tri.length != b.tri.length) return false;
        if (a.hasUv() != b.hasUv()) return false;
        if (!floatsNear(a.pos, b.pos, 0f)) return false;
        for (int i = 0; i < a.tri.length; i++) if (a.tri[i] != b.tri[i]) return false;
        if (a.hasUv() && !floatsNear(a.uv, b.uv, 0f)) return false;
        return true;
    }

    /** 两次导入结果是否一致（网格逐字节 + 骨架 + 权重 + 动画采样）。 */
    private static boolean sameImport(RiggedImport a, RiggedImport b) {
        if (a == null || b == null) return false;
        if (!sameMesh(a.mesh, b.mesh)) return false;
        if ((a.rig == null) != (b.rig == null)) return false;
        if ((a.anim == null) != (b.anim == null)) return false;
        if ((a.warning == null) != (b.warning == null)) return false;
        if (a.warning != null && !a.warning.equals(b.warning)) return false;
        if (a.rig != null) {
            if (a.rig.bones.size() != b.rig.bones.size()) return false;
            for (int i = 0; i < a.rig.bones.size(); i++) {
                Skeleton.Bone x = a.rig.bones.get(i);
                Skeleton.Bone y = b.rig.bones.get(i);
                if (x.parent != y.parent) return false;
                if (!x.name.equals(y.name)) return false;
                if (!nearV(x.restPos, y.restPos.x, y.restPos.y, y.restPos.z, 1e-6f)) return false;
                if (!nearV(x.poseRot, y.poseRot.x, y.poseRot.y, y.poseRot.z, 1e-6f)) return false;
            }
            if (a.rig.boundVertexCount != b.rig.boundVertexCount) return false;
            if (!Arrays.equals(a.rig.boneA, b.rig.boneA)) return false;
            if (!Arrays.equals(a.rig.boneB, b.rig.boneB)) return false;
            if (!floatsNear(a.rig.weightA, b.rig.weightA, 0f)) return false;
            if (a.anim != null) {
                for (int i = 0; i < a.rig.bones.size(); i++) {
                    Vec3 x = a.anim.sample(i, 0.375f);
                    Vec3 y = b.anim.sample(i, 0.375f);
                    if ((x == null) != (y == null)) return false;
                    if (x != null && !nearV(x, y.x, y.y, y.z, 1e-6f)) return false;
                }
            }
        }
        return true;
    }

    /** 校验 Skeleton 权重不变量（与 SceneModel 持久化校验同口径）。 */
    private static boolean validBindings(Skeleton rig, int vertexCount) {
        if (rig == null || rig.boneA == null || rig.boneB == null || rig.weightA == null) return false;
        int bn = rig.bones.size();
        if (bn <= 0 || rig.boundVertexCount != vertexCount) return false;
        if (rig.boneA.length != vertexCount || rig.boneB.length != vertexCount
                || rig.weightA.length != vertexCount) return false;
        for (int i = 0; i < vertexCount; i++) {
            int a = rig.boneA[i];
            int b = rig.boneB[i];
            float w = rig.weightA[i];
            if (a < 0 || a >= bn) return false;
            if (b != -1 && (b < 0 || b >= bn || b == a)) return false;
            if (Float.isNaN(w) || Float.isInfinite(w) || w <= 0f || w > 1f) return false;
            if (b < 0 && w != 1f) return false;
        }
        return true;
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

    private static void failGroup(String what, Throwable t) {
        failed++;
        System.out.println("FAIL  " + what + " 抛异常: " + t);
        t.printStackTrace(System.out);
    }

    private static String expectRigIae(String what, byte[] data, String fileName, String mustContain) {
        try {
            RiggedImport r = ModelImporter.importRigged(data, fileName);
            check(what + " 应该抛 IllegalArgumentException，但没有抛（rig="
                    + (r == null ? "null" : String.valueOf(r.rig != null)) + "）", false);
            return null;
        } catch (IllegalArgumentException e) {
            String message = e.getMessage();
            check(what + "：抛 IllegalArgumentException 且消息是中文（" + message + "）", hasChinese(message));
            if (mustContain != null) {
                check(what + "：消息包含「" + mustContain + "」", message != null && message.contains(mustContain));
            }
            return message;
        } catch (Throwable t) {
            check(what + " 应该只抛 IllegalArgumentException，实际抛了 "
                    + t.getClass().getName() + ": " + t.getMessage(), false);
            return null;
        }
    }

    /* ============================================================ 进度记录器 */

    private static final class Recorder implements ModelImporter.Progress {
        final ArrayList<int[]> events = new ArrayList<int[]>();

        @Override
        public void onProgress(int stage, int done, int total) {
            events.add(new int[] { stage, done, total });
        }
    }

    private static boolean onlyKnownStages(ArrayList<int[]> events) {
        for (int i = 0; i < events.size(); i++) {
            int stage = events.get(i)[0];
            if (stage != ModelImporter.STAGE_PARSE && stage != ModelImporter.STAGE_WELD) return false;
        }
        return true;
    }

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

    /* ============================================================ 字节小工具 */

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
}
