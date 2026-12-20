import cn.cyps.xyz3d.editor.Skeleton;
import cn.cyps.xyz3d.engine.Mat4;
import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;

import java.util.Arrays;

/**
 * Skeleton 的纯 JVM 测试（v0.14.0 骨架 + 自动蒙皮内核，v0.13.0 先做数学与边界）。
 *
 * 覆盖：
 * 1) 数据模型默认值；2) chain 最长轴 / 平局 / 等距 / 命名 / 入参不变；
 * 3) 骨数夹取与退化输入（空网格、1/2 顶点、全 NaN、重合点、畸形 pos）；
 * 4) autoBind 距离反比 / 最近 2 根 / 归一化 / 段语义 / 确定性；
 * 5) 骨链端到端自动蒙皮；6) 根骨骼 90° 旋转、关节不动、子骨骼继承；
 * 7) 子骨骼旋转与父子叠加、任意欧拉角关节不动；8) 欧拉角约定（度、Y→X→Z）；
 * 9) 双骨混合权重；10) 非法权重 / 坏下标 / 数组不足 → 保持原位；
 * 11) 坏 parent（前向引用、自引用、越界、成环、null 项、null/NaN 字段）；
 * 12) resetPose；13) deform 与 tri/uv 复用、入参不变、部分绑定；
 * 14) 蒙皮返回数组独立性；15) 1600 顶点 × 8 骨骼大规模冒烟；16) copy() 深拷贝与隔离。
 *
 * 逐条打印 PASS/FAIL，末尾打印合计；有失败就 exit(1)。断言容差默认 1e-4。
 */
public final class SkeletonTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · skeleton 测试 ==");
        try { testModelDefaults(); } catch (Throwable t) { failGroup("第 1 组 数据模型与默认值", t); }
        try { testChainAxisAndSpacing(); } catch (Throwable t) { failGroup("第 2 组 chain 最长轴/等距", t); }
        try { testChainClampAndDegenerate(); } catch (Throwable t) { failGroup("第 3 组 骨数夹取与退化输入", t); }
        try { testAutoBindInverseDistance(); } catch (Throwable t) { failGroup("第 4 组 autoBind 距离反比", t); }
        try { testChainAutoBindEndToEnd(); } catch (Throwable t) { failGroup("第 5 组 骨链端到端自动蒙皮", t); }
        try { testRootRotation(); } catch (Throwable t) { failGroup("第 6 组 根骨骼旋转", t); }
        try { testJointInvariance(); } catch (Throwable t) { failGroup("第 7 组 关节不动/子骨旋转", t); }
        try { testEulerConvention(); } catch (Throwable t) { failGroup("第 8 组 欧拉角约定", t); }
        try { testBlendWeights(); } catch (Throwable t) { failGroup("第 9 组 双骨混合权重", t); }
        try { testInvalidBindings(); } catch (Throwable t) { failGroup("第 10 组 非法权重/坏下标", t); }
        try { testBadParentsAndNulls(); } catch (Throwable t) { failGroup("第 11 组 坏 parent / null / NaN", t); }
        try { testResetPose(); } catch (Throwable t) { failGroup("第 12 组 resetPose", t); }
        try { testDeformAndUv(); } catch (Throwable t) { failGroup("第 13 组 deform 与 UV/tri 复用", t); }
        try { testReturnArrayIndependence(); } catch (Throwable t) { failGroup("第 14 组 返回数组独立性", t); }
        try { testLargeMesh(); } catch (Throwable t) { failGroup("第 15 组 大规模冒烟", t); }
        try { testCopy(); } catch (Throwable t) { failGroup("第 16 组 copy 深拷贝", t); }
        System.out.println();
        // 用"合计:"开头，避免 run_tests.sh 的 ^PASS 计数把汇总行也算成一条断言
        System.out.println("合计: PASS " + passed + " / FAIL " + failed);
        if (failed > 0) System.exit(1);
    }

    /* ------------------------------------------------------------ 第 1 组 */

    private static void testModelDefaults() {
        Skeleton sk = new Skeleton();
        check("1 新 Skeleton：bones 为空；权重数组非 null 且长度 0；boundVertexCount=0",
                sk.bones != null && sk.bones.isEmpty()
                        && sk.boneA != null && sk.boneA.length == 0
                        && sk.boneB != null && sk.boneB.length == 0
                        && sk.weightA != null && sk.weightA.length == 0
                        && sk.boundVertexCount == 0);

        Skeleton.Bone def = new Skeleton.Bone();
        check("1 Bone 默认构造：parent=-1（根）、name 非 null、restPos/poseRot 非 null 且为零向量",
                def.parent == -1 && def.name != null
                        && def.restPos != null && nearV(def.restPos, 0f, 0f, 0f, 0f)
                        && def.poseRot != null && nearV(def.poseRot, 0f, 0f, 0f, 0f));

        Vec3 src = v(1f, 2f, 3f);
        Skeleton.Bone hip = new Skeleton.Bone("hip", 2, src);
        check("1 便捷构造：name/parent/restPos 正确、poseRot 初始为 0、restPos 是副本不共享",
                "hip".equals(hip.name) && hip.parent == 2
                        && nearV(hip.restPos, 1f, 2f, 3f, 0f)
                        && hip.restPos != src
                        && nearV(hip.poseRot, 0f, 0f, 0f, 0f));

        Skeleton.Bone nully = new Skeleton.Bone(null, -5, null);
        check("1 便捷构造 null 容错：name 存空串、restPos 存原点、poseRot 为 0、parent 原样保留",
                "".equals(nully.name) && nully.restPos != null
                        && nearV(nully.restPos, 0f, 0f, 0f, 0f) && nully.parent == -5
                        && nearV(nully.poseRot, 0f, 0f, 0f, 0f));

        check("1 常量：MIN_BONES=2 / MAX_BONES=8 / DEFAULT_BONES=3",
                Skeleton.MIN_BONES == 2 && Skeleton.MAX_BONES == 8 && Skeleton.DEFAULT_BONES == 3);

        boolean emptyOk = true;
        try {
            Skeleton emptySk = new Skeleton();
            emptySk.resetPose();
            Mat4[] ms = emptySk.boneMatrices();
            float[] sp = emptySk.skinPositions(MeshData.empty());
            emptySk.autoBind(MeshData.empty());
            emptyOk = ms != null && ms.length == 0 && sp != null && sp.length == 0
                    && emptySk.boundVertexCount == 0;
        } catch (Throwable t) {
            emptyOk = false;
        }
        check("1 空骨架：boneMatrices 为空数组、skinPositions 为空、resetPose/autoBind 不崩", emptyOk);
    }

    /* ------------------------------------------------------------ 第 2 组 */

    private static void testChainAxisAndSpacing() {
        // X 最长：bbox X[0,4] Y[0,2] Z[0,1]
        MeshData mx = mesh(0, 0, 0, 4, 2, 1, 2, 1, 0.5f);
        float[] before = copy(mx.pos);
        Skeleton sx = Skeleton.chain(mx, 4);
        check("2 X 最长轴：4 根骨链，名字 root/bone1/bone2/bone3，parent=-1,0,1,2，poseRot 全 0",
                sx.bones.size() == 4
                        && "root".equals(sx.bones.get(0).name) && "bone1".equals(sx.bones.get(1).name)
                        && "bone2".equals(sx.bones.get(2).name) && "bone3".equals(sx.bones.get(3).name)
                        && sx.bones.get(0).parent == -1 && sx.bones.get(1).parent == 0
                        && sx.bones.get(2).parent == 1 && sx.bones.get(3).parent == 2
                        && nearV(sx.bones.get(0).poseRot, 0f, 0f, 0f, 0f)
                        && nearV(sx.bones.get(3).poseRot, 0f, 0f, 0f, 0f));

        boolean posOk = true;
        for (int i = 0; i < 4; i++) {
            posOk &= nearV(sx.bones.get(i).restPos, 4f * i / 3f, 1f, 0.5f, 1e-4f);
        }
        check("2 X 最长轴：关节等距 x=0,4/3,8/3,4，另两轴取包围盒中心 (y=1,z=0.5)，根在 x 最小端、末骨在 x 最大端", posOk);

        float g0 = sx.bones.get(1).restPos.x - sx.bones.get(0).restPos.x;
        float g1 = sx.bones.get(2).restPos.x - sx.bones.get(1).restPos.x;
        float g2 = sx.bones.get(3).restPos.x - sx.bones.get(2).restPos.x;
        check("2 等距：相邻关节间距相等（均为 4/3）",
                near(g0, 4f / 3f, 1e-4f) && near(g1, g0, 1e-4f) && near(g2, g0, 1e-4f));

        Skeleton cube = Skeleton.chain(mesh(0, 0, 0, 6, 6, 6, 3, 3, 3), 3);
        check("2 平局优先 Y（立方体三轴同长）：3 根关节在 x=3,z=3，y=0,3,6",
                cube.bones.size() == 3
                        && nearV(cube.bones.get(0).restPos, 3f, 0f, 3f, 1e-4f)
                        && nearV(cube.bones.get(1).restPos, 3f, 3f, 3f, 1e-4f)
                        && nearV(cube.bones.get(2).restPos, 3f, 6f, 3f, 1e-4f));

        Skeleton xyTie = Skeleton.chain(mesh(0, 0, 0, 4, 4, 1, 1, 1, 0.5f), 2);
        check("2 平局优先 Y（X=Y=4 > Z=1）：选 Y，根 (2,0,0.5)、末骨 (2,4,0.5)",
                nearV(xyTie.bones.get(0).restPos, 2f, 0f, 0.5f, 1e-4f)
                        && nearV(xyTie.bones.get(1).restPos, 2f, 4f, 0.5f, 1e-4f));

        Skeleton xzTie = Skeleton.chain(mesh(0, 0, 0, 4, 1, 4, 2, 0.5f, 2), 2);
        check("2 X/Z 平局（Y 较短）优先 X：根 (0,0.5,2)、末骨 (4,0.5,2)",
                nearV(xzTie.bones.get(0).restPos, 0f, 0.5f, 2f, 1e-4f)
                        && nearV(xzTie.bones.get(1).restPos, 4f, 0.5f, 2f, 1e-4f));

        Skeleton sz = Skeleton.chain(mesh(0, 0, -1, 1, 2, 5, 0.5f, 1, 2), 3);
        check("2 Z 最长轴：关节 z=-1,2,5，x=0.5,y=1 取包围盒中心",
                nearV(sz.bones.get(0).restPos, 0.5f, 1f, -1f, 1e-4f)
                        && nearV(sz.bones.get(1).restPos, 0.5f, 1f, 2f, 1e-4f)
                        && nearV(sz.bones.get(2).restPos, 0.5f, 1f, 5f, 1e-4f));

        Skeleton neg = Skeleton.chain(mesh(-3, 0, 0, 5, 1, 1, 1, 0.5f, 0.5f), 2);
        check("2 负坐标：根在轴最小端 (-3,0.5,0.5)，末骨在最大端 (5,0.5,0.5)",
                nearV(neg.bones.get(0).restPos, -3f, 0.5f, 0.5f, 1e-4f)
                        && nearV(neg.bones.get(1).restPos, 5f, 0.5f, 0.5f, 1e-4f));

        MeshData m3 = mesh(0, 0, 0, 0, 10, 0, 0, 5, 0);
        Skeleton dflt = Skeleton.chain(m3);
        check("2 chain(mesh) 默认 3 根：沿 Y 得 y=0,5,10（x=z=0）",
                dflt.bones.size() == 3
                        && nearV(dflt.bones.get(0).restPos, 0f, 0f, 0f, 1e-4f)
                        && nearV(dflt.bones.get(1).restPos, 0f, 5f, 0f, 1e-4f)
                        && nearV(dflt.bones.get(2).restPos, 0f, 10f, 0f, 1e-4f));

        check("2 chain 不修改入参 mesh（pos 逐值不变）", maxDiff(before, mx.pos) == 0f);
    }

    /* ------------------------------------------------------------ 第 3 组 */

    private static void testChainClampAndDegenerate() {
        MeshData yMesh = mesh(0, 0, 0, 0, 10, 0, 0, 5, 0);
        check("3 clamp：count 0/-5/1/2 → 2 根；8 → 8 根；9/100 → 8 根；clampBoneCount 一致",
                Skeleton.chain(yMesh, 0).bones.size() == 2
                        && Skeleton.chain(yMesh, -5).bones.size() == 2
                        && Skeleton.chain(yMesh, 1).bones.size() == 2
                        && Skeleton.chain(yMesh, 2).bones.size() == 2
                        && Skeleton.chain(yMesh, 8).bones.size() == 8
                        && Skeleton.chain(yMesh, 9).bones.size() == 8
                        && Skeleton.chain(yMesh, 100).bones.size() == 8
                        && Skeleton.clampBoneCount(-1) == 2 && Skeleton.clampBoneCount(3) == 3
                        && Skeleton.clampBoneCount(8) == 8 && Skeleton.clampBoneCount(9) == 8);

        Skeleton two = Skeleton.chain(yMesh, 2);
        check("3 count=2：根在 y=0、末骨在 y=10、parent=0；没有多余关节",
                two.bones.size() == 2 && two.bones.get(0).parent == -1 && two.bones.get(1).parent == 0
                        && nearV(two.bones.get(0).restPos, 0f, 0f, 0f, 1e-4f)
                        && nearV(two.bones.get(1).restPos, 0f, 10f, 0f, 1e-4f));

        Skeleton eight = Skeleton.chain(yMesh, 8);
        boolean eightOk = eight.bones.size() == 8;
        for (int i = 0; i < 8; i++) {
            eightOk &= eight.bones.get(i).parent == i - 1;
            eightOk &= nearV(eight.bones.get(i).restPos, 0f, 10f * i / 7f, 0f, 1e-4f);
        }
        check("3 count=8：8 根都在 Y 轴上等距（y = 10*i/7），parent=i-1", eightOk);

        Skeleton se = Skeleton.chain(MeshData.empty(), 4);
        boolean seOk = se.bones.size() == 4 && se.boundVertexCount == 0
                && se.boneA.length == 0 && se.boneB.length == 0 && se.weightA.length == 0;
        for (int i = 0; i < 4; i++) {
            seOk &= nearV(se.bones.get(i).restPos, 0f, 0f, 0f, 0f);
            seOk &= se.bones.get(i).parent == i - 1;
        }
        boolean seNoCrash = true;
        try {
            float[] sp = se.skinPositions(MeshData.empty());
            MeshData dd = se.deform(MeshData.empty());
            seNoCrash = sp.length == 0 && dd.vertexCount() == 0 && dd.triangleCount() == 0 && dd.uv == null;
        } catch (Throwable t) {
            seNoCrash = false;
        }
        check("3 空网格 chain：仍生成夹取后的 4 根骨骼并退化到原点；boundVertexCount=0/权重空；蒙皮与形变不崩且为空",
                seOk && seNoCrash);

        Skeleton sn = Skeleton.chain(null, 5);
        float[] spNull = sn.skinPositions(null);
        sn.autoBind(null);
        check("3 chain(null, 5)：5 根退化到原点、无绑定；skinPositions(null)=空数组、deform(null)=null、autoBind(null) 清空",
                sn.bones.size() == 5 && sn.boundVertexCount == 0 && spNull.length == 0
                        && sn.deform(null) == null);

        MeshData sameMesh = mesh(2, 3, 4, 2, 3, 4, 2, 3, 4);
        Skeleton same = Skeleton.chain(sameMesh, 3);
        boolean sameOk = same.bones.size() == 3;
        for (int i = 0; i < 3; i++) sameOk &= nearV(same.bones.get(i).restPos, 2f, 3f, 4f, 0f);
        sameOk &= same.boundVertexCount == 3 && validBindings(same, 3);
        for (int i = 0; i < 3; i++) {
            sameOk &= same.boneA[i] == 0 && same.boneB[i] == -1 && same.weightA[i] == 1f;
        }
        sameOk &= maxDiff(same.skinPositions(sameMesh), sameMesh.pos) == 0f;
        check("3 所有顶点重合（包围盒退化）：骨链退化到该点；autoBind 全绑骨 0 单骨骼权重 1；蒙皮等于原位", sameOk);

        float[] weirdPos = {0, 0, 0, 4, 2, 1, 2, 1, 0.5f, 99f};
        MeshData weird = new MeshData(weirdPos, new short[0]);
        Skeleton sw = Skeleton.chain(weird, 2);
        float[] wsk = sw.skinPositions(weird);
        MeshData wd = sw.deform(weird);
        check("3 畸形 pos（长度非 3 的倍数，多 1 个尾数）：只按完整顶点算包围盒/权重，不越界；输出长度=3×顶点数",
                weird.vertexCount() == 3 && sw.bones.size() == 2 && sw.boundVertexCount == 3
                        && nearV(sw.bones.get(0).restPos, 0f, 1f, 0.5f, 1e-4f)
                        && nearV(sw.bones.get(1).restPos, 4f, 1f, 0.5f, 1e-4f)
                        && wsk.length == 9 && wd.vertexCount() == 3 && wd.pos.length == 9
                        && maxDiff(wsk, new float[] {0f, 0f, 0f, 4f, 2f, 1f, 2f, 1f, 0.5f}) < 1e-4f);

        MeshData nanMesh = mesh(Float.NaN, 0, 0, 1, Float.NaN, 0, Float.NaN, Float.NaN, Float.NaN);
        Skeleton snan = Skeleton.chain(nanMesh, 3);
        boolean nanOk = snan.bones.size() == 3 && snan.boundVertexCount == 3 && validBindings(snan, 3);
        for (int i = 0; i < 3; i++) {
            nanOk &= nearV(snan.bones.get(i).restPos, 0f, 0f, 0f, 0f);
            nanOk &= snan.boneA[i] == 0 && snan.boneB[i] == -1 && snan.weightA[i] == 1f;
        }
        float[] nsp = snan.skinPositions(nanMesh);
        nanOk &= nsp.length == 9
                && Float.isNaN(nsp[0]) && nsp[1] == 0f && nsp[2] == 0f
                && nsp[3] == 1f && Float.isNaN(nsp[4]) && nsp[5] == 0f;
        check("3 全 NaN 顶点：包围盒视为空 → 骨链在原点；距离非有限回退绑骨 0 权重 1；含 NaN 的顶点保持原位不扩散",
                nanOk);

        MeshData one = new MeshData(new float[] {1, 2, 3}, new short[0]);
        MeshData twoV = new MeshData(new float[] {1, 2, 3, 4, 5, 6}, new short[0]);
        Skeleton s1 = Skeleton.chain(one, 3);
        Skeleton s2 = Skeleton.chain(twoV, 4);
        check("3 1 顶点 / 2 顶点输入：MeshData 构造器归一化为空网格（<3 顶点），Skeleton 全 API 按空网格处理、不崩",
                one.vertexCount() == 0 && twoV.vertexCount() == 0
                        && s1.bones.size() == 3 && s1.boundVertexCount == 0
                        && s2.bones.size() == 4 && s2.boundVertexCount == 0
                        && s1.skinPositions(one).length == 0
                        && s1.deform(one).vertexCount() == 0
                        && s2.deform(twoV).vertexCount() == 0);
    }

    /* ------------------------------------------------------------ 第 4 组 */

    private static void testAutoBindInverseDistance() {
        // 两个独立根（点骨骼，parent=-1）：(0,0,0) 与 (0,9,0)
        Skeleton sk = new Skeleton();
        sk.bones.add(new Skeleton.Bone("a", -1, v(0f, 0f, 0f)));
        sk.bones.add(new Skeleton.Bone("b", -1, v(0f, 9f, 0f)));
        MeshData mesh = mesh(0, 3, 0, 0, 6, 0, 0, 4.5f, 0, 0, 9, 0, 0, 0, 0, 3, 3, 0);
        sk.autoBind(mesh);
        check("4 两独立根点骨骼：三数组长度=顶点数=6、boundVertexCount=6、bones 不变",
                sk.boneA.length == 6 && sk.boneB.length == 6 && sk.weightA.length == 6
                        && sk.boundVertexCount == 6 && sk.bones.size() == 2);

        check("4 距离反比：(0,3,0) → 骨0 主、骨1 次，wA=6/(3+6)=2/3、wB=1/3",
                sk.boneA[0] == 0 && sk.boneB[0] == 1 && near(sk.weightA[0], 2f / 3f, 1e-5f)
                        && near(1f - sk.weightA[0], 1f / 3f, 1e-5f));
        check("4 距离反比：(0,6,0) → 骨1 主、骨0 次，wA=2/3（更近的骨骼权重更大）",
                sk.boneA[1] == 1 && sk.boneB[1] == 0 && near(sk.weightA[1], 2f / 3f, 1e-5f));
        check("4 等距平局 (0,4.5,0)：取下标小的骨0 为主，wA=wB=0.5",
                sk.boneA[2] == 0 && sk.boneB[2] == 1 && near(sk.weightA[2], 0.5f, 1e-6f));
        check("4 恰好落在骨上 (0,9,0)：单骨骼绑定 boneA=1、boneB=-1、weightA=1",
                sk.boneA[3] == 1 && sk.boneB[3] == -1 && sk.weightA[3] == 1f);
        check("4 恰好落在根点 (0,0,0)：单骨骼绑定 boneA=0、boneB=-1、weightA=1",
                sk.boneA[4] == 0 && sk.boneB[4] == -1 && sk.weightA[4] == 1f);

        float exp5 = (float) (Math.sqrt(45.0) / (Math.sqrt(18.0) + Math.sqrt(45.0)));
        check("4 斜向顶点 (3,3,0)：骨0 主、骨1 次，wA=√45/(√18+√45)≈0.6126（在 [0.5,1)）",
                sk.boneA[5] == 0 && sk.boneB[5] == 1 && near(sk.weightA[5], exp5, 1e-5f));
        check("4 全部绑定合法：boneA∈[0,2)、boneB=-1 或 [0,2) 且≠boneA、weightA∈(0,1] 且无 NaN、wA+wB=1（单骨 wA=1）",
                validBindings(sk, 6));

        // 段语义：root(0,0,0) → child(0,9,0)
        Skeleton seg = new Skeleton();
        seg.bones.add(new Skeleton.Bone("root", -1, v(0f, 0f, 0f)));
        seg.bones.add(new Skeleton.Bone("child", 0, v(0f, 9f, 0f)));
        MeshData sm = mesh(0, 3, 0, 3, 3, 0, 0, 0, 0, 0, 9, 0, 30, 0, 0, 3, 0, 0);
        seg.autoBind(sm);
        check("4 段绑定：顶点在子骨段上 (0,3,0) → 只绑子骨 boneA=1、boneB=-1、w=1（根是点，不参与段）",
                seg.boneA[0] == 1 && seg.boneB[0] == -1 && seg.weightA[0] == 1f);
        float expSeg1 = (float) (Math.sqrt(18.0) / (3.0 + Math.sqrt(18.0)));
        check("4 段绑定：(3,3,0) → 子骨段最近、根点次之，wA=√18/(3+√18)≈0.5858；boneA=1、boneB=0",
                seg.boneA[1] == 1 && seg.boneB[1] == 0 && near(seg.weightA[1], expSeg1, 1e-5f));
        check("4 根关节 (0,0,0)：根点距离 0 与子段距离 0 平局 → 取下标小的根骨，单骨骼权重 1",
                seg.boneA[2] == 0 && seg.boneB[2] == -1 && seg.weightA[2] == 1f);
        check("4 子关节 (0,9,0)：只绑子骨（d=0）",
                seg.boneA[3] == 1 && seg.boneB[3] == -1 && seg.weightA[3] == 1f);
        check("4 远端 (30,0,0) 与 (3,0,0)：根点与子段最近点都是根 → 平局取根骨为主、子骨为次，w=0.5",
                seg.boneA[4] == 0 && seg.boneB[4] == 1 && near(seg.weightA[4], 0.5f, 1e-6f)
                        && seg.boneA[5] == 0 && seg.boneB[5] == 1 && near(seg.weightA[5], 0.5f, 1e-6f));
        check("4 段绑定全部权重合法", validBindings(seg, 6));

        // 确定性：重复 autoBind 结果逐元素相同；poseRot 不影响 autoBind
        int[] a1 = seg.boneA.clone();
        int[] b1 = seg.boneB.clone();
        float[] w1 = seg.weightA.clone();
        seg.bones.get(1).poseRot = v(0f, 90f, 0f);
        seg.autoBind(sm);
        check("4 确定性：重复 autoBind 结果逐元素相同；改 poseRot（不改 restPos）不影响权重",
                Arrays.equals(a1, seg.boneA) && Arrays.equals(b1, seg.boneB) && Arrays.equals(w1, seg.weightA));

        Skeleton seg2 = new Skeleton();
        seg2.bones.add(new Skeleton.Bone("root", -1, v(0f, 0f, 0f)));
        seg2.bones.add(new Skeleton.Bone("child", 0, v(0f, 9f, 0f)));
        seg2.autoBind(sm);
        check("4 确定性：新建同样骨骼的骨架绑定结果逐元素相同",
                Arrays.equals(seg.boneA, seg2.boneA) && Arrays.equals(seg.boneB, seg2.boneB)
                        && Arrays.equals(seg.weightA, seg2.weightA));

        seg2.bones.get(1).restPos = v(0f, 2f, 0f); // 子段缩为 0→2
        seg2.autoBind(sm);
        check("4 改 restPos 后重绑：子段缩短到 0→2，(0,3,0) 变为骨1 主/骨0 次、wA=3/(1+3)=0.75",
                seg2.boneA[0] == 1 && seg2.boneB[0] == 0 && near(seg2.weightA[0], 0.75f, 1e-5f));

        Skeleton noBones = new Skeleton();
        noBones.autoBind(sm);
        float[] nbSkin = noBones.skinPositions(sm);
        check("4 无骨骼 autoBind：清空绑定（数组长度 0、bound=0）；skinPositions 原样返回",
                noBones.boundVertexCount == 0 && noBones.boneA.length == 0 && noBones.boneB.length == 0
                        && noBones.weightA.length == 0 && maxDiff(nbSkin, sm.pos) == 0f);

        seg.autoBind(null);
        check("4 autoBind(null)：清空既有绑定（数组长度 0、boundVertexCount=0），不崩",
                seg.boundVertexCount == 0 && seg.boneA.length == 0 && seg.boneB.length == 0 && seg.weightA.length == 0);
        seg.autoBind(MeshData.empty());
        check("4 autoBind(空网格)：清空绑定，不崩",
                seg.boundVertexCount == 0 && seg.boneA.length == 0 && seg.boneB.length == 0 && seg.weightA.length == 0);
    }

    /* ------------------------------------------------------------ 第 5 组 */

    private static void testChainAutoBindEndToEnd() {
        MeshData mesh = meshAlongY();
        Skeleton sk = Skeleton.chain(mesh, 3);
        check("5 骨链 chain 自动蒙皮：bones=3、boundVertexCount=9、三数组长度 9、全部绑定合法",
                sk.bones.size() == 3 && sk.boundVertexCount == 9
                        && sk.boneA.length == 9 && sk.boneB.length == 9 && sk.weightA.length == 9
                        && validBindings(sk, 9));

        Skeleton manual = new Skeleton();
        manual.bones.add(new Skeleton.Bone("root", -1, v(0f, 0f, 0f)));
        manual.bones.add(new Skeleton.Bone("bone1", 0, v(0f, 3f, 0f)));
        manual.bones.add(new Skeleton.Bone("bone2", 1, v(0f, 6f, 0f)));
        manual.autoBind(mesh);
        check("5 chain 内部 autoBind 与手动搭同样骨骼后 autoBind 结果逐元素一致",
                Arrays.equals(sk.boneA, manual.boneA) && Arrays.equals(sk.boneB, manual.boneB)
                        && Arrays.equals(sk.weightA, manual.weightA));

        check("5 骨链沿 Y：关节 (0,0,0) (0,3,0) (0,6,0)，parent 链 -1,0,1",
                nearV(sk.bones.get(0).restPos, 0f, 0f, 0f, 0f)
                        && nearV(sk.bones.get(1).restPos, 0f, 3f, 0f, 0f)
                        && nearV(sk.bones.get(2).restPos, 0f, 6f, 0f, 0f)
                        && sk.bones.get(0).parent == -1 && sk.bones.get(1).parent == 0 && sk.bones.get(2).parent == 1);

        // 具体绑定：v0 (0,0,0) 根点 d=0 与骨1 段端点 d=0 平局 → 根骨单绑；
        // v4 (0,3,0) 骨1/骨2 段端点平局 → 骨1 单绑；v6 (0,6,0) → 骨2 单绑；v5 (1,3,0) → 骨1/骨2 各 0.5
        check("5 骨链绑定符合段规则：v0→骨0 单绑；v4→骨1 单绑；v6→骨2 单绑；v5→骨1/骨2 各 0.5；v1→骨0/骨1 各 0.5",
                sk.boneA[0] == 0 && sk.boneB[0] == -1 && sk.weightA[0] == 1f
                        && sk.boneA[4] == 1 && sk.boneB[4] == -1 && sk.weightA[4] == 1f
                        && sk.boneA[6] == 2 && sk.boneB[6] == -1 && sk.weightA[6] == 1f
                        && sk.boneA[5] == 1 && sk.boneB[5] == 2 && near(sk.weightA[5], 0.5f, 1e-6f)
                        && sk.boneA[1] == 0 && sk.boneB[1] == 1 && near(sk.weightA[1], 0.5f, 1e-6f));

        float[] id = sk.skinPositions(mesh);
        check("5 绑定姿态（poseRot 全 0）：skinPositions 与原始位置最大误差 < 1e-4", maxDiff(id, mesh.pos) < 1e-4f);

        MeshData d = sk.deform(mesh);
        check("5 绑定姿态 deform：位置与原网格一致（<1e-4）、顶点数不变、无三角形网格的 tri 仍为空、uv 为 null、pos 是新数组",
                d != null && d.vertexCount() == mesh.vertexCount() && maxDiff(d.pos, mesh.pos) < 1e-4f
                        && d.tri.length == 0 && d.uv == null && d.pos != mesh.pos);
    }

    /* ------------------------------------------------------------ 第 6 组 */

    private static void testRootRotation() {
        Skeleton sk = manualChainY();
        MeshData mesh = meshAlongY();
        sk.bones.get(0).poseRot = v(0f, 90f, 0f);
        float[] s = sk.skinPositions(mesh);
        boolean ok = nearPos(s, 0, 0f, 0f, 0f, 1e-4f)
                && nearPos(s, 1, 0f, 0f, -1f, 1e-4f)
                && nearPos(s, 2, 0f, 0f, -2f, 1e-4f)
                && nearPos(s, 3, 0f, 0f, 2f, 1e-4f)
                && nearPos(s, 4, 0f, 3f, 0f, 1e-4f)
                && nearPos(s, 5, 0f, 3f, -1f, 1e-4f)
                && nearPos(s, 6, 0f, 6f, 0f, 1e-4f)
                && nearPos(s, 7, 0f, 6f, -1f, 1e-4f)
                && nearPos(s, 8, 0f, 6f, 2f, 1e-4f);
        check("6 根骨绕 Y 转 90°：根关节顶点 (0,0,0) 不动；所有顶点绕根关节旋转 (x,y,z)→(z,y,-x)；子/孙骨继承父旋转", ok);

        Mat4[] mats = sk.boneMatrices();
        Mat4 ry = Mat4.rotationY((float) (Math.PI / 2.0));
        check("6 根转 90°：M0=M1=M2=R_y(90°)（子骨骼局部单位阵，继承父旋转）",
                mats.length == 3 && nearMat(mats[0], ry, 1e-5f) && nearMat(mats[1], ry, 1e-5f)
                        && nearMat(mats[2], ry, 1e-5f));

        Mat4[] mats2 = sk.boneMatrices();
        mats2[0].m[12] = 99f;
        check("6 boneMatrices 每次返回新数组与新 Mat4：改返回值不影响骨架与后续调用",
                mats2 != mats && mats2[0] != mats[0] && nearMat(mats[0], ry, 1e-5f)
                        && nearMat(sk.boneMatrices()[0], ry, 1e-5f));

        sk.resetPose();
        sk.bones.get(1).poseRot = v(0f, 90f, 0f);
        float[] s2 = sk.skinPositions(mesh);
        boolean ok2 = nearPos(s2, 0, 0f, 0f, 0f, 1e-4f)
                && nearPos(s2, 1, 1f, 0f, 0f, 1e-4f)
                && nearPos(s2, 2, 2f, 0f, 0f, 1e-4f)
                && nearPos(s2, 3, -2f, 0f, 0f, 1e-4f)
                && nearPos(s2, 4, 0f, 3f, 0f, 1e-4f)
                && nearPos(s2, 5, 0f, 3f, -1f, 1e-4f)
                && nearPos(s2, 6, 0f, 6f, 0f, 1e-4f)
                && nearPos(s2, 7, 0f, 6f, -1f, 1e-4f)
                && nearPos(s2, 8, 0f, 6f, 2f, 1e-4f);
        check("6 子骨绕 Y 转 90°（父为绑定姿态）：子关节 (0,3,0) 不动；骨 0 的顶点不动；子骨与孙骨绕 (0,3,0) 旋转", ok2);

        Mat4 local1 = Mat4.translation(v(0f, 3f, 0f)).mul(Mat4.rotationY((float) (Math.PI / 2.0)))
                .mul(Mat4.translation(v(0f, -3f, 0f)));
        Mat4[] m2 = sk.boneMatrices();
        check("6 子骨矩阵：M0=单位阵，M1=T(0,3,0)*R_y(90°)*T(0,-3,0)，M2=M1（第 2 根骨局部单位阵）",
                nearMat(m2[0], new Mat4(), 1e-5f) && nearMat(m2[1], local1, 1e-5f) && nearMat(m2[2], local1, 1e-5f));

        sk.resetPose();
        sk.bones.get(0).poseRot = v(0f, 90f, 0f);
        sk.bones.get(1).poseRot = v(0f, 90f, 0f);
        float[] s3 = sk.skinPositions(mesh);
        Mat4[] m3 = sk.boneMatrices();
        Vec3 p5 = m3[1].transformPoint(v(1f, 3f, 0f));
        boolean ok3 = nearPos(s3, 0, 0f, 0f, 0f, 1e-4f)
                && nearPos(s3, 1, 0f, 0f, -1f, 1e-4f)
                && nearPos(s3, 2, 0f, 0f, -2f, 1e-4f)
                && nearPos(s3, 3, 0f, 0f, 2f, 1e-4f)
                && nearPos(s3, 4, 0f, 3f, 0f, 1e-4f)
                && nearPos(s3, 5, -1f, 3f, 0f, 1e-4f)
                && nearPos(s3, 6, 0f, 6f, 0f, 1e-4f)
                && nearPos(s3, 7, -1f, 6f, 0f, 1e-4f)
                && nearPos(s3, 8, 2f, 6f, 0f, 1e-4f)
                && nearMat(m3[1], ry.mul(local1), 1e-5f)
                && nearV(p5, -1f, 3f, 0f, 1e-4f);
        check("6 父+子同时绕 Y 转 90°：子继承父旋转再叠加自身旋转，M1=R_y(90°)*T(0,3,0)*R_y(90°)*T(0,-3,0)；点 (1,3,0)→(-1,3,0)", ok3);
    }

    /* ------------------------------------------------------------ 第 7 组 */

    private static void testJointInvariance() {
        Skeleton j = new Skeleton();
        j.bones.add(new Skeleton.Bone("root", -1, v(0f, 0f, 0f)));
        j.bones.add(new Skeleton.Bone("child", 0, v(1f, 2f, 3f)));
        j.bones.get(1).poseRot = v(30f, 40f, 50f);
        Mat4[] jm = j.boneMatrices();
        Vec3 jr = jm[0].transformPoint(v(0f, 0f, 0f));
        Vec3 jc = jm[1].transformPoint(v(1f, 2f, 3f));
        check("7 关节不动（任意欧拉角 30/40/50）：根关节 M0*(0,0,0)=(0,0,0)；子骨 M1*restPos=(1,2,3)",
                nearV(jr, 0f, 0f, 0f, 1e-4f) && nearV(jc, 1f, 2f, 3f, 1e-4f));

        j.bones.get(0).poseRot = v(0f, 90f, 0f);
        j.bones.get(1).poseRot = v(0f, 0f, 0f);
        Mat4[] jm2 = j.boneMatrices();
        Vec3 cj = jm2[1].transformPoint(v(1f, 2f, 3f));
        check("7 父转 90° 时子关节随父转动：M1*restPos_child = M_parent*restPos_child = (3,2,-1)",
                nearV(cj, 3f, 2f, -1f, 1e-4f) && nearMat(jm2[1], jm2[0], 1e-5f));

        // 子骨/孙骨局部旋转时，自身关节不动（非轴上关节，用非 90° 欧拉角）
        Skeleton j2 = new Skeleton();
        j2.bones.add(new Skeleton.Bone("root", -1, v(0f, 0f, 0f)));
        j2.bones.add(new Skeleton.Bone("mid", 0, v(0.5f, 1f, -2f)));
        j2.bones.add(new Skeleton.Bone("tip", 1, v(2f, -1f, 3f)));
        j2.bones.get(1).poseRot = v(25f, -35f, 15f);
        j2.bones.get(2).poseRot = v(-10f, 20f, 30f);
        Mat4[] jm3 = j2.boneMatrices();
        Vec3 midJoint = jm3[1].transformPoint(v(0.5f, 1f, -2f));
        Vec3 tipJointParent = jm3[2].transformPoint(v(2f, -1f, 3f));
        Vec3 tipViaParent = jm3[1].transformPoint(v(2f, -1f, 3f));
        check("7 非轴上关节：mid 旋转时自身关节不动；tip 同时受 mid 与自身旋转，其关节位置 = M_mid * restPos_tip",
                nearV(midJoint, 0.5f, 1f, -2f, 1e-4f) && nearV(tipJointParent, tipViaParent.x, tipViaParent.y, tipViaParent.z, 1e-4f));
    }

    /* ------------------------------------------------------------ 第 8 组 */

    private static void testEulerConvention() {
        MeshData em = mesh(1, 0, 0, 0, 1, 0, 0, 0, 1, 2, 0, 0);
        Skeleton sk = new Skeleton();
        sk.bones.add(new Skeleton.Bone("root", -1, v(0f, 0f, 0f)));
        sk.autoBind(em);
        check("8 单骨骼 autoBind：4 顶点全部 boneA=0、boneB=-1、weightA=1、bound=4",
                sk.boundVertexCount == 4 && validBindings(sk, 4)
                        && sk.boneA[0] == 0 && sk.boneB[0] == -1 && sk.weightA[0] == 1f
                        && sk.boneA[3] == 0 && sk.boneB[3] == -1 && sk.weightA[3] == 1f);

        sk.bones.get(0).poseRot = v(90f, 90f, 0f);
        float[] s = sk.skinPositions(em);
        check("8 欧拉角（度，Y→X→Z）：poseRot=(90,90,0) 把 (1,0,0)→(0,0,-1)、(0,1,0)→(1,0,0)、(0,0,1)→(0,-1,0)、(2,0,0)→(0,0,-2)",
                nearPos(s, 0, 0f, 0f, -1f, 1e-4f) && nearPos(s, 1, 1f, 0f, 0f, 1e-4f)
                        && nearPos(s, 2, 0f, -1f, 0f, 1e-4f) && nearPos(s, 3, 0f, 0f, -2f, 1e-4f));

        Mat4 exp = Mat4.rotationEuler(new Vec3((float) Math.toRadians(90.0), (float) Math.toRadians(90.0), 0f));
        check("8 M0 与 Mat4.rotationEuler(radians(90,90,0)) 一致（与场景物体旋转同一套约定）",
                nearMat(sk.boneMatrices()[0], exp, 1e-5f));

        sk.resetPose();
        sk.bones.get(0).poseRot = v(0f, 0f, 90f);
        float[] sz = sk.skinPositions(em);
        check("8 绕 Z 转 90°：(1,0,0)→(0,1,0)、(0,1,0)→(-1,0,0)、(0,0,1) 不动",
                nearPos(sz, 0, 0f, 1f, 0f, 1e-4f) && nearPos(sz, 1, -1f, 0f, 0f, 1e-4f)
                        && nearPos(sz, 2, 0f, 0f, 1f, 1e-4f));

        sk.resetPose();
        sk.bones.get(0).poseRot = v(180f, 0f, 0f);
        float[] sx = sk.skinPositions(em);
        check("8 绕 X 转 180°（按度而非弧度）：(0,1,0)→(0,-1,0)、(0,0,1)→(0,0,-1)、(1,0,0) 不动",
                nearPos(sx, 0, 1f, 0f, 0f, 1e-4f) && nearPos(sx, 1, 0f, -1f, 0f, 1e-4f)
                        && nearPos(sx, 2, 0f, 0f, -1f, 1e-4f));

        sk.resetPose();
        sk.bones.get(0).poseRot = v(0f, 360f, 0f);
        float[] s360 = sk.skinPositions(em);
        check("8 绕 Y 转 360° ≈ 绑定姿态（误差 < 1e-4）", maxDiff(s360, em.pos) < 1e-4f);
    }

    /* ------------------------------------------------------------ 第 9 组 */

    private static void testBlendWeights() {
        // 两根独立根骨：骨0 绕 Y 转 90°（M0=R_y90），骨1 不动（M1=I）；顶点全在 (1,0,0)
        float[] pos = new float[7 * 3];
        for (int i = 0; i < 7; i++) pos[i * 3] = 1f;
        MeshData bm = new MeshData(pos, new short[0]);
        Skeleton sk = twoRootsR();
        sk.boneA = new int[] {0, 1, 0, 0, 0, 0, 0};
        sk.boneB = new int[] {1, 0, 1, 1, -1, 1, 0};
        sk.weightA = new float[] {0.25f, 0.25f, 0.5f, 1f, 1f, 0.9f, 0.5f};
        sk.boundVertexCount = 7;
        float[] s = sk.skinPositions(bm);
        boolean ok = nearPos(s, 0, 0.75f, 0f, -0.25f, 1e-4f)   // A=骨0(R) 0.25 + B=骨1(I) 0.75
                && nearPos(s, 1, 0.25f, 0f, -0.75f, 1e-4f)     // A=骨1(I) 0.25 + B=骨0(R) 0.75
                && nearPos(s, 2, 0.5f, 0f, -0.5f, 1e-4f)       // 0.5 / 0.5
                && nearPos(s, 3, 0f, 0f, -1f, 1e-4f)           // A=骨0, B=骨1, wA=1 → 仅骨0
                && nearPos(s, 4, 0f, 0f, -1f, 1e-4f)           // 单骨骼
                && nearPos(s, 5, 0.1f, 0f, -0.9f, 1e-4f)       // 0.9 / 0.1
                && nearPos(s, 6, 0f, 0f, -1f, 1e-4f);          // A=B=骨0
        check("9 双骨混合 p'=wA*(M_A p)+(1-wA)*(M_B p)：wA=0.25/0.5/0.9/1.0、AB 互换、单骨骼、A=B 全部符合预期", ok);
        check("9 权重和恒为 1：wA + (1 - wA) == 1（浮点精确），且 wA 在 (0,1] 内",
                near(sk.weightA[0] + (1f - sk.weightA[0]), 1f, 0f)
                        && near(sk.weightA[1] + (1f - sk.weightA[1]), 1f, 0f)
                        && near(sk.weightA[5] + (1f - sk.weightA[5]), 1f, 0f));
    }

    /* ------------------------------------------------------------ 第 10 组 */

    private static void testInvalidBindings() {
        // 骨0=R_y90、骨1=I；顶点全在 (1,0,0)，非法绑定必须保持 (1,0,0)
        float[] pos = new float[14 * 3];
        for (int i = 0; i < 14; i++) pos[i * 3] = 1f;
        MeshData m = new MeshData(pos, new short[0]);
        Skeleton sk = twoRootsR();
        sk.boneA = new int[] {0, 0, 0, 0, 0, 0, 0, 0, -1, 5, 0, 0, 0, 0};
        sk.boneB = new int[] {-1, -1, -1, -1, 1, 1, 1, -1, -1, -1, 5, -2, 1, 1};
        sk.weightA = new float[] {1f, 0f, -0.5f, 0.5f, 1.5f, Float.NaN,
                Float.POSITIVE_INFINITY, Float.NaN, 1f, 1f, 0.5f, 1f, 0.75f, Float.NEGATIVE_INFINITY};
        sk.boundVertexCount = 14;
        float[] s = sk.skinPositions(m);
        boolean ok = nearPos(s, 0, 0f, 0f, -1f, 1e-4f)              // 合法单骨骼
                && nearPos(s, 12, 0.25f, 0f, -0.75f, 1e-4f);        // 合法混合 A=骨0 w=0.75
        for (int i = 0; i < 14; i++) {
            if (i == 0 || i == 12) continue;
            ok &= nearPos(s, i, 1f, 0f, 0f, 0f);
        }
        boolean finite = true;
        for (int i = 0; i < s.length; i++) finite &= !Float.isNaN(s[i]) && !Float.isInfinite(s[i]);
        check("10 非法绑定保持原位：weightA=0/-0.5/0.5(单骨)/1.5/NaN/+Inf/-Inf、boneA=-1/5、boneB=5/-2 全保持 (1,0,0)；合法项仍正确蒙皮",
                ok && finite);

        Skeleton p = twoRootsR();
        MeshData m5 = mesh(1, 0, 0, 2, 0, 0, 3, 0, 0, 4, 0, 0, 5, 0, 0);
        p.boneA = new int[] {0, 0};
        p.boneB = new int[] {-1, -1};
        p.weightA = new float[] {1f, 1f};
        p.boundVertexCount = 5;
        float[] ps = p.skinPositions(m5);
        check("10 权重数组比顶点数短：只蒙皮前 2 个（(1,0,0)→(0,0,-1)、(2,0,0)→(0,0,-2)），后 3 个保持原位",
                nearPos(ps, 0, 0f, 0f, -1f, 1e-4f) && nearPos(ps, 1, 0f, 0f, -2f, 1e-4f)
                        && nearPos(ps, 2, 3f, 0f, 0f, 0f) && nearPos(ps, 3, 4f, 0f, 0f, 0f)
                        && nearPos(ps, 4, 5f, 0f, 0f, 0f));

        p.boneA = new int[] {0, 0, 0, 0, 0};
        p.boneB = new int[] {-1, -1, -1, -1, -1};
        p.weightA = new float[] {1f, 1f, 1f, 1f, 1f};
        p.boundVertexCount = 2;
        float[] ps2 = p.skinPositions(m5);
        check("10 boundVertexCount=2 < 顶点数 5：只蒙皮前 2 个，其余保持原位",
                nearPos(ps2, 0, 0f, 0f, -1f, 1e-4f) && nearPos(ps2, 1, 0f, 0f, -2f, 1e-4f)
                        && nearPos(ps2, 2, 3f, 0f, 0f, 0f) && nearPos(ps2, 3, 4f, 0f, 0f, 0f)
                        && nearPos(ps2, 4, 5f, 0f, 0f, 0f));

        p.boundVertexCount = 0;
        float[] ps3 = p.skinPositions(m5);
        p.boundVertexCount = -3;
        float[] ps4 = p.skinPositions(m5);
        check("10 boundVertexCount=0 / -3：全部保持原位（不计算矩阵），不崩",
                maxDiff(ps3, m5.pos) == 0f && maxDiff(ps4, m5.pos) == 0f);

        p.boneA = new int[] {0, 0, 0};
        p.boneB = new int[] {-1, -1};
        p.weightA = new float[] {1f, 1f, 1f};
        p.boundVertexCount = 3;
        MeshData m3 = mesh(1, 0, 0, 2, 0, 0, 3, 0, 0);
        float[] ps5 = p.skinPositions(m3);
        check("10 boneB 数组比 boneA 短：v2 因缺少 boneB 条目保持原位；v0/v1 正常蒙皮",
                nearPos(ps5, 0, 0f, 0f, -1f, 1e-4f) && nearPos(ps5, 1, 0f, 0f, -2f, 1e-4f)
                        && nearPos(ps5, 2, 3f, 0f, 0f, 0f));

        p.boneA = null;
        p.boneB = null;
        p.weightA = null;
        p.boundVertexCount = 3;
        float[] ps6 = p.skinPositions(m3);
        check("10 权重字段被置 null：不崩、全部保持原位", maxDiff(ps6, m3.pos) == 0f);

        p.bones.clear();
        p.boneA = new int[] {0, 0, 0};
        p.boneB = new int[] {-1, -1, -1};
        p.weightA = new float[] {1f, 1f, 1f};
        p.boundVertexCount = 3;
        float[] ps7 = p.skinPositions(m3);
        check("10 无骨骼但有权重数组：所有骨骼下标越界 → 全部保持原位", maxDiff(ps7, m3.pos) == 0f);
    }

    /* ------------------------------------------------------------ 第 11 组 */

    private static void testBadParentsAndNulls() {
        // 前向引用：bone0.parent = 1（父写在后面），bone1 是根并绕 (2,0,0) 转 90°
        Skeleton fwd = new Skeleton();
        fwd.bones.add(new Skeleton.Bone("child", 1, v(0f, 0f, 0f)));
        fwd.bones.add(new Skeleton.Bone("root", -1, v(2f, 0f, 0f)));
        fwd.bones.get(1).poseRot = v(0f, 90f, 0f);
        MeshData fm = mesh(2, 0, 0, 3, 0, 0, 2, 1, 0);
        fwd.boneA = new int[] {0, 0, 0};
        fwd.boneB = new int[] {-1, -1, -1};
        fwd.weightA = new float[] {1f, 1f, 1f};
        fwd.boundVertexCount = 3;
        float[] fs = fwd.skinPositions(fm);
        Mat4 expF = Mat4.translation(v(2f, 0f, 0f)).mul(Mat4.rotationY((float) (Math.PI / 2.0)))
                .mul(Mat4.translation(v(-2f, 0f, 0f)));
        Mat4[] fmat = fwd.boneMatrices();
        check("11 前向引用（bone0.parent=1 父写在后面）：M0=M1=绕 (2,0,0) 转 90°；(2,0,0) 不动、(3,0,0)→(2,0,-1)",
                nearMat(fmat[0], expF, 1e-5f) && nearMat(fmat[1], expF, 1e-5f)
                        && nearPos(fs, 0, 2f, 0f, 0f, 1e-4f) && nearPos(fs, 1, 2f, 0f, -1f, 1e-4f)
                        && nearPos(fs, 2, 2f, 1f, 0f, 1e-4f));
        fwd.autoBind(fm);
        check("11 前向引用在 autoBind 也生效：子骨段取 parent.restPos→restPos，权重合法",
                fwd.boundVertexCount == 3 && validBindings(fwd, 3));

        // 自引用：parent = 自己 → 按根处理
        Skeleton self = new Skeleton();
        Skeleton.Bone sb = new Skeleton.Bone("self", 0, v(1f, 0f, 0f));
        sb.poseRot = v(0f, 90f, 0f);
        self.bones.add(sb);
        MeshData sm = mesh(2, 0, 0, 2, 0, 0, 2, 0, 0);
        self.boneA = new int[] {0, 0, 0};
        self.boneB = new int[] {-1, -1, -1};
        self.weightA = new float[] {1f, 1f, 1f};
        self.boundVertexCount = 3;
        float[] ss = self.skinPositions(sm);
        Mat4 expS = Mat4.translation(v(1f, 0f, 0f)).mul(Mat4.rotationY((float) (Math.PI / 2.0)))
                .mul(Mat4.translation(v(-1f, 0f, 0f)));
        check("11 自引用 parent=0：按根处理（M=绕 (1,0,0) 转 90°），(2,0,0)→(1,0,-1)，不死循环",
                nearMat(self.boneMatrices()[0], expS, 1e-5f)
                        && nearPos(ss, 0, 1f, 0f, -1f, 1e-4f) && nearPos(ss, 2, 1f, 0f, -1f, 1e-4f));

        // 越界 parent：7 与 -2 → 按根处理；子骨继承
        Skeleton oor = new Skeleton();
        Skeleton.Bone o0 = new Skeleton.Bone("a", 7, v(1f, 0f, 0f));
        o0.poseRot = v(0f, 90f, 0f);
        oor.bones.add(o0);
        oor.bones.add(new Skeleton.Bone("b", 0, v(3f, 0f, 0f)));
        MeshData om = mesh(2, 0, 0, 3, 0, 0, 1, 0, 0);
        oor.boneA = new int[] {0, 1, 1};
        oor.boneB = new int[] {-1, -1, -1};
        oor.weightA = new float[] {1f, 1f, 1f};
        oor.boundVertexCount = 3;
        float[] os = oor.skinPositions(om);
        Mat4[] omat = oor.boneMatrices();
        Mat4 expO = Mat4.translation(v(1f, 0f, 0f)).mul(Mat4.rotationY((float) (Math.PI / 2.0)))
                .mul(Mat4.translation(v(-1f, 0f, 0f)));
        boolean oorOk = nearMat(omat[0], expO, 1e-5f) && nearMat(omat[1], expO, 1e-5f)
                && nearPos(os, 0, 1f, 0f, -1f, 1e-4f) && nearPos(os, 1, 1f, 0f, -2f, 1e-4f)
                && nearPos(os, 2, 1f, 0f, 0f, 1e-4f);
        o0.parent = -2;
        Mat4[] omat2 = oor.boneMatrices();
        check("11 parent=7 / -2（越界）按根处理：M0=M1=绕 (1,0,0) 转 90°；(2,0,0)→(1,0,-1)、(3,0,0)→(1,0,-2)",
                oorOk && nearMat(omat2[0], expO, 1e-5f) && nearMat(omat2[1], expO, 1e-5f));

        // 二骨成环：0→1→0
        Skeleton cyc = new Skeleton();
        Skeleton.Bone c0 = new Skeleton.Bone("a", 1, v(1f, 0f, 0f));
        c0.poseRot = v(0f, 90f, 0f);
        cyc.bones.add(c0);
        cyc.bones.add(new Skeleton.Bone("b", 0, v(2f, 0f, 0f)));
        MeshData cm = mesh(2, 0, 0, 2, 0, 0, 2, 0, 0);
        cyc.boneA = new int[] {0, 1, 0};
        cyc.boneB = new int[] {-1, -1, -1};
        cyc.weightA = new float[] {1f, 1f, 1f};
        cyc.boundVertexCount = 3;
        float[] cs = cyc.skinPositions(cm);
        Mat4[] cmat = cyc.boneMatrices();
        Mat4[] cmat2 = cyc.boneMatrices();
        Mat4 expC = Mat4.translation(v(1f, 0f, 0f)).mul(Mat4.rotationY((float) (Math.PI / 2.0)))
                .mul(Mat4.translation(v(-1f, 0f, 0f)));
        check("11 二骨成环（0→1→0）：断环后 bone1 当根（M1=单位阵）、bone0 为子（M0=绕 (1,0,0) 转 90°）；绑 bone0 的→(1,0,-1)、绑 bone1 的保持 (2,0,0)；可重复调用",
                nearMat(cmat[1], new Mat4(), 1e-5f) && nearMat(cmat[0], expC, 1e-5f)
                        && nearPos(cs, 0, 1f, 0f, -1f, 1e-4f) && nearPos(cs, 1, 2f, 0f, 0f, 1e-4f)
                        && nearPos(cs, 2, 1f, 0f, -1f, 1e-4f)
                        && nearMat(cmat2[0], expC, 1e-5f) && nearMat(cmat2[1], new Mat4(), 1e-5f));

        // 三骨成环：0→1→2→0
        Skeleton c3 = new Skeleton();
        c3.bones.add(new Skeleton.Bone("a", 1, v(1f, 0f, 0f)));
        c3.bones.add(new Skeleton.Bone("b", 2, v(1.5f, 0f, 0f)));
        Skeleton.Bone d2 = new Skeleton.Bone("c", 0, v(2f, 0f, 0f));
        d2.poseRot = v(0f, 90f, 0f);
        c3.bones.add(d2);
        MeshData c3m = mesh(3, 0, 0, 3, 0, 0, 3, 0, 0);
        c3.boneA = new int[] {0, 0, 0};
        c3.boneB = new int[] {-1, -1, -1};
        c3.weightA = new float[] {1f, 1f, 1f};
        c3.boundVertexCount = 3;
        float[] c3s = c3.skinPositions(c3m);
        Mat4[] c3mat = c3.boneMatrices();
        Mat4 expC3 = Mat4.translation(v(2f, 0f, 0f)).mul(Mat4.rotationY((float) (Math.PI / 2.0)))
                .mul(Mat4.translation(v(-2f, 0f, 0f)));
        check("11 三骨成环（0→1→2→0）：断环后 bone2 当根，M0=M1=M2=绕 (2,0,0) 转 90°；(3,0,0)→(2,0,-1)，不栈溢出",
                nearMat(c3mat[0], expC3, 1e-5f) && nearMat(c3mat[1], expC3, 1e-5f)
                        && nearMat(c3mat[2], expC3, 1e-5f) && nearPos(c3s, 0, 2f, 0f, -1f, 1e-4f));

        // bones 列表含 null 项：null 当原点根 / 零位移
        Skeleton nl = new Skeleton();
        Skeleton.Bone n0 = new Skeleton.Bone("a", -1, v(0f, 0f, 0f));
        n0.poseRot = v(0f, 90f, 0f);
        nl.bones.add(n0);
        nl.bones.add(null);
        nl.bones.add(new Skeleton.Bone("c", 1, v(2f, 0f, 0f)));
        MeshData nm = mesh(1, 0, 0, 2, 0, 0, 3, 0, 0);
        nl.autoBind(nm);
        Mat4[] nmat = nl.boneMatrices();
        float[] ns = nl.skinPositions(nm);
        boolean nlOk = nmat.length == 3
                && nearMat(nmat[0], Mat4.rotationY((float) (Math.PI / 2.0)), 1e-5f)
                && nearMat(nmat[1], new Mat4(), 1e-5f) && nearMat(nmat[2], new Mat4(), 1e-5f)
                && validBindings(nl, 3) && nl.boundVertexCount == 3
                && nl.boneA[0] == 2 && nl.boneB[0] == -1 && nl.weightA[0] == 1f
                && nl.boneA[1] == 2 && nl.boneB[1] == -1 && nl.weightA[1] == 1f
                && nl.boneA[2] == 2 && nl.boneB[2] == 0 && near(nl.weightA[2], 0.75f, 1e-5f)
                && nearPos(ns, 0, 1f, 0f, 0f, 1e-4f) && nearPos(ns, 1, 2f, 0f, 0f, 1e-4f)
                && nearPos(ns, 2, 2.25f, 0f, -0.75f, 1e-4f);
        check("11 bones 含 null 项：null 当原点根/零位移参与 autoBind 与矩阵；权重/蒙皮全按预期，不崩", nlOk);

        // 骨骼字段为 null
        Skeleton nf = new Skeleton();
        Skeleton.Bone nb = new Skeleton.Bone("x", -1, v(0f, 0f, 0f));
        nb.restPos = null;
        nb.poseRot = null;
        nf.bones.add(nb);
        MeshData nfm = mesh(1, 2, 3, 4, 5, 6, 7, 8, 9);
        nf.autoBind(nfm);
        boolean nfOk = nf.boundVertexCount == 3 && validBindings(nf, 3)
                && nearMat(nf.boneMatrices()[0], new Mat4(), 1e-5f)
                && maxDiff(nf.skinPositions(nfm), nfm.pos) < 1e-4f;
        nf.resetPose();
        nfOk &= nf.bones.get(0).poseRot != null && nearV(nf.bones.get(0).poseRot, 0f, 0f, 0f, 0f);
        check("11 骨骼 restPos/poseRot 为 null：按原点/零姿态处理（矩阵=单位阵、蒙皮=原位、权重合法）；resetPose 后 poseRot 非 null", nfOk);

        // 骨骼字段含 NaN/Inf：逐分量归零
        Skeleton nanf = new Skeleton();
        Skeleton.Bone nanb = new Skeleton.Bone("x", -1, v(0f, 0f, 0f));
        nanb.restPos = v(Float.NaN, 2f, 3f);                           // → (0,2,3)
        nanb.poseRot = v(Float.NaN, 90f, Float.POSITIVE_INFINITY);    // → (0,90,0)
        nanf.bones.add(nanb);
        MeshData nanfm = mesh(1, 2, 3, 0, 2, 3, 1, 3, 3);
        nanf.autoBind(nanfm);
        float[] nfs = nanf.skinPositions(nanfm);
        Mat4[] nfmat = nanf.boneMatrices();
        check("11 骨骼 restPos/poseRot 含 NaN/Inf：逐分量按 0 处理 → rest=(0,2,3)、pose=(0,90,0)；矩阵有限；(1,2,3)→(0,2,2)、关节 (0,2,3) 不动",
                allFinite(nfmat[0]) && nearPos(nfs, 0, 0f, 2f, 2f, 1e-4f)
                        && nearPos(nfs, 1, 0f, 2f, 3f, 1e-4f) && nearPos(nfs, 2, 0f, 3f, 2f, 1e-4f));

        // 骨骼列表只有 null 项
        Skeleton onlyNull = new Skeleton();
        onlyNull.bones.add(null);
        MeshData onm = mesh(1, 1, 1, 2, 2, 2, 3, 3, 3);
        onlyNull.autoBind(onm);
        Mat4[] onMat = onlyNull.boneMatrices();
        boolean onOk = onMat.length == 1 && nearMat(onMat[0], new Mat4(), 1e-5f)
                && onlyNull.boundVertexCount == 3 && validBindings(onlyNull, 3)
                && onlyNull.boneA[0] == 0 && onlyNull.boneB[0] == -1 && onlyNull.weightA[0] == 1f
                && maxDiff(onlyNull.skinPositions(onm), onm.pos) < 1e-4f;
        onlyNull.resetPose();
        check("11 骨骼列表只有 null 项：按原点根骨骼处理（单位阵、全部单绑骨 0、蒙皮=原位）；resetPose 不崩", onOk);
    }

    /* ------------------------------------------------------------ 第 12 组 */

    private static void testResetPose() {
        Skeleton sk = manualChainY();
        MeshData mesh = meshAlongY();
        float[] orig = copy(mesh.pos);
        sk.bones.get(0).poseRot = v(0f, 90f, 0f);
        sk.bones.get(1).poseRot = v(0f, 90f, 0f);
        sk.bones.get(2).poseRot = v(10f, 20f, 30f);
        float[] posed = sk.skinPositions(mesh);
        boolean moved = maxDiff(posed, orig) > 0.1f;

        sk.resetPose();
        boolean zero = true;
        for (int i = 0; i < 3; i++) zero &= nearV(sk.bones.get(i).poseRot, 0f, 0f, 0f, 0f);
        Mat4[] mats = sk.boneMatrices();
        boolean id = mats.length == 3;
        for (int i = 0; i < 3; i++) id &= nearMat(mats[i], new Mat4(), 1e-5f);
        float[] back = sk.skinPositions(mesh);
        check("12 resetPose：poseRot 全归零 → 矩阵全单位阵 → 蒙皮回到原位（与原始误差 < 1e-4）",
                moved && zero && id && maxDiff(back, orig) < 1e-4f);

        check("12 resetPose 不改权重/绑定：boundVertexCount=9、绑定不变（v0→骨0、v4→骨1、v6→骨2）",
                sk.boundVertexCount == 9 && validBindings(sk, 9)
                        && sk.boneA[0] == 0 && sk.boneA[4] == 1 && sk.boneA[6] == 2);

        boolean noCrash = true;
        try {
            Skeleton weird = new Skeleton();
            weird.bones.add(null);
            Skeleton.Bone b = new Skeleton.Bone("x", -1, v(0f, 0f, 0f));
            b.poseRot = v(1f, 2f, 3f);
            weird.bones.add(b);
            weird.resetPose();
            noCrash = weird.bones.get(0) == null && nearV(weird.bones.get(1).poseRot, 0f, 0f, 0f, 0f);
        } catch (Throwable t) {
            noCrash = false;
        }
        check("12 resetPose 遇到 null 骨骼项：跳过 null、正常骨骼归零，不崩", noCrash);
    }

    /* ------------------------------------------------------------ 第 13 组 */

    private static void testDeformAndUv() {
        float[] pos = {0, 0, 0, 0, 3, 0, 1, 1, 0, 1, 4, 0};
        short[] tri = {0, 1, 2, 1, 3, 2};
        float[] uv = {0, 0, 0, 1, 1, 1, 0.5f, 0, 1, 0, 0.5f, 1};
        MeshData mesh = new MeshData(pos, tri, uv);
        float[] posCopy = copy(pos);
        short[] triCopy = tri.clone();
        float[] uvCopy = uv.clone();
        Skeleton sk = Skeleton.chain(mesh, 3);

        check("13 UV 网格 chain：Y 最长，关节 (0.5,0,0) (0.5,2,0) (0.5,4,0)；hasUv 保持 true，入参 pos/tri/uv 未被 chain 修改",
                mesh.hasUv()
                        && nearV(sk.bones.get(0).restPos, 0.5f, 0f, 0f, 1e-4f)
                        && nearV(sk.bones.get(1).restPos, 0.5f, 2f, 0f, 1e-4f)
                        && nearV(sk.bones.get(2).restPos, 0.5f, 4f, 0f, 1e-4f)
                        && maxDiff(posCopy, mesh.pos) == 0f
                        && Arrays.equals(triCopy, mesh.tri)
                        && maxDiff(uvCopy, mesh.uv) == 0f);
        check("13 UV 网格自动蒙皮：boundVertexCount=4、绑定合法",
                sk.boundVertexCount == 4 && validBindings(sk, 4));

        MeshData d0 = sk.deform(mesh);
        check("13 绑定姿态 deform：位置=原位（<1e-4）；tri/uv 复用同一数组引用；pos 是新数组；uv 内容不变",
                d0 != null && maxDiff(d0.pos, mesh.pos) < 1e-4f
                        && d0.pos != mesh.pos && d0.tri == mesh.tri && d0.uv == mesh.uv
                        && d0.hasUv() && Arrays.equals(triCopy, d0.tri) && maxDiff(uvCopy, d0.uv) == 0f
                        && maxDiff(posCopy, mesh.pos) == 0f);

        sk.bones.get(0).poseRot = v(0f, 90f, 0f);
        float[] want = sk.skinPositions(mesh);
        MeshData d1 = sk.deform(mesh);
        MeshData d2 = sk.deform(mesh);
        boolean posedOk = d1 != null && d1.vertexCount() == 4
                && maxDiff(d1.pos, want) < 1e-6f
                && d1.tri == mesh.tri && d1.uv == mesh.uv
                && maxDiff(d1.pos, mesh.pos) > 0.1f
                && maxDiff(posCopy, mesh.pos) == 0f
                && Arrays.equals(triCopy, mesh.tri) && maxDiff(uvCopy, mesh.uv) == 0f;
        check("13 姿态下 deform：位置=skinPositions 结果；tri/uv 原样复用；入参 pos/tri/uv 不被修改", posedOk);

        d1.pos[0] = 999f;
        MeshData d3 = sk.deform(mesh);
        check("13 deform 返回独立 MeshData：每次 pos 新数组、改上次结果不影响后续结果与原网格",
                d1.pos != d2.pos && d2.pos != mesh.pos && d2.pos[0] == d3.pos[0]
                        && maxDiff(d3.pos, want) < 1e-6f && nearPos(mesh.pos, 0, 0f, 0f, 0f, 0f));

        MeshData noUv = new MeshData(pos.clone(), tri.clone());
        Skeleton sk2 = Skeleton.chain(noUv, 2);
        MeshData dn = sk2.deform(noUv);
        check("13 无 UV 网格 deform：uv 保持 null、tri 复用、位置正确",
                !noUv.hasUv() && dn.uv == null && dn.tri == noUv.tri
                        && maxDiff(dn.pos, noUv.pos) < 1e-4f);

        MeshData cloud = mesh(0, 0, 0, 1, 2, 3, 4, 5, 6);
        Skeleton sc = Skeleton.chain(cloud, 3);
        MeshData dc = sc.deform(cloud);
        check("13 无三角形点云网格 deform：positions 正确、tri 长度 0、uv=null",
                dc.vertexCount() == 3 && maxDiff(dc.pos, cloud.pos) < 1e-4f
                        && dc.tri.length == 0 && dc.uv == null);

        Skeleton skE = manualChainY();
        MeshData me = meshAlongY();
        skE.boneA = new int[] {0, 0, 0, 0, 0};
        skE.boneB = new int[] {-1, -1, -1, -1, -1};
        skE.weightA = new float[] {1f, 1f, 1f, 1f, 1f};
        skE.boundVertexCount = 5;
        skE.bones.get(0).poseRot = v(0f, 90f, 0f);
        float[] se = skE.skinPositions(me);
        MeshData de = skE.deform(me);
        boolean extraOk = nearPos(se, 0, 0f, 0f, 0f, 1e-4f) && nearPos(se, 1, 0f, 0f, -1f, 1e-4f)
                && nearPos(se, 2, 0f, 0f, -2f, 1e-4f) && nearPos(se, 3, 0f, 0f, 2f, 1e-4f)
                && nearPos(se, 4, 0f, 3f, 0f, 1e-4f)
                && nearPos(se, 5, 1f, 3f, 0f, 0f) && nearPos(se, 6, 0f, 6f, 0f, 0f)
                && nearPos(se, 7, 1f, 6f, 0f, 0f) && nearPos(se, 8, -2f, 6f, 0f, 0f)
                && maxDiff(de.pos, se) < 1e-6f && de.vertexCount() == 9;
        check("13 网格顶点数(9) > boundVertexCount(5)：前 5 个按骨 0 旋转，后 4 个保持原位；deform 保持 9 顶点", extraOk);

        MeshData badUv = new MeshData(pos.clone(), tri.clone(), new float[] {1, 2, 3});
        Skeleton skB = Skeleton.chain(badUv, 2);
        MeshData db = skB.deform(badUv);
        check("13 非法长度 UV 网格（MeshData 归一化为 null）deform：uv 保持 null、tri 复用",
                badUv.uv == null && db.uv == null && db.tri == badUv.tri);

        Skeleton sk0 = Skeleton.chain(MeshData.empty(), 3);
        MeshData dEmpty = sk0.deform(MeshData.empty());
        check("13 空网格 deform：返回 0 顶点 MeshData（pos/tri 空、uv null），不崩",
                dEmpty != null && dEmpty.vertexCount() == 0 && dEmpty.triangleCount() == 0 && dEmpty.uv == null);
    }

    /* ------------------------------------------------------------ 第 14 组 */

    private static void testReturnArrayIndependence() {
        MeshData m = meshAlongY();
        Skeleton sk = Skeleton.chain(m, 3);
        float[] origCopy = copy(m.pos);

        float[] s0 = sk.skinPositions(m);
        check("14 skinPositions 总是新数组：不共享 mesh.pos；绑定姿态下逐值等于原位",
                s0 != m.pos && maxDiff(s0, origCopy) < 1e-4f);

        s0[0] = 123f;
        s0[4] = 456f;
        float[] s1 = sk.skinPositions(m);
        check("14 改蒙皮结果不影响入参 mesh，也不影响下一次调用",
                maxDiff(m.pos, origCopy) == 0f && maxDiff(s1, origCopy) < 1e-4f);

        sk.bones.get(0).poseRot = v(0f, 90f, 0f);
        float[] s2 = sk.skinPositions(m);
        float[] s3 = sk.skinPositions(m);
        check("14 姿态下两次 skinPositions 结果一致（确定性）、新数组、入参不变",
                s2 != s3 && maxDiff(s2, s3) == 0f && maxDiff(m.pos, origCopy) == 0f);
    }

    /* ------------------------------------------------------------ 第 15 组 */

    private static void testLargeMesh() {
        int n = 40;
        int vc = n * n;
        float[] pos = new float[vc * 3];
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                int o = (j * n + i) * 3;
                pos[o] = (i - 20) * 0.5f;
                pos[o + 1] = j;
                pos[o + 2] = (i % 7) - 3f;
            }
        }
        MeshData big = new MeshData(pos, new short[0]);

        long t0 = System.nanoTime();
        Skeleton sk = Skeleton.chain(big, 8);
        long t1 = System.nanoTime();
        check("15 1600 顶点 × 8 骨链（Y 最长）：关节等距 y=0..39，x/z 取包围盒中心 (-0.25, 0)",
                sk.bones.size() == 8 && sk.boundVertexCount == vc
                        && nearV(sk.bones.get(0).restPos, -0.25f, 0f, 0f, 1e-4f)
                        && nearV(sk.bones.get(7).restPos, -0.25f, 39f, 0f, 1e-4f)
                        && nearV(sk.bones.get(4).restPos, -0.25f, 39f * 4f / 7f, 0f, 1e-4f));

        boolean allValid = validBindings(sk, vc);
        float[] id = sk.skinPositions(big);
        long t2 = System.nanoTime();
        boolean idOk = maxDiff(id, big.pos) < 1e-4f;

        sk.bones.get(0).poseRot = v(0f, 45f, 0f);
        float[] rotated = sk.skinPositions(big);
        long t3 = System.nanoTime();
        boolean rotOk = true;
        for (int i = 0; i < rotated.length; i++) {
            rotOk &= !Float.isNaN(rotated[i]) && !Float.isInfinite(rotated[i]);
        }
        rotOk &= maxDiff(rotated, big.pos) > 1f;
        Mat4[] mats = sk.boneMatrices();
        Vec3 rootJoint = mats[0].transformPoint(sk.bones.get(0).restPos);
        rotOk &= nearV(rootJoint, -0.25f, 0f, 0f, 1e-4f);

        float autoMs = (t1 - t0) / 1e6f;
        float skinMs = (t2 - t1) / 1e6f;
        float rotSkinMs = (t3 - t2) / 1e6f;
        System.out.println("   [perf] 1600 顶点 × 8 骨：chain(含 autoBind) " + autoMs
                + " ms；绑定姿态蒙皮 " + skinMs + " ms；根转 45° 蒙皮 " + rotSkinMs + " ms");
        check("15 1600 顶点 × 8 骨：权重全部合法、绑定姿态蒙皮误差 < 1e-4、根转 45° 后结果有限且移动、根关节不动、耗时远低于宽松上限(5000ms)",
                allValid && idOk && rotOk && autoMs < 5000f && skinMs < 5000f);

        Skeleton skAgain = Skeleton.chain(big, 8);
        sk.autoBind(big);
        check("15 大网格重绑 / 重建结果逐元素一致（确定性）",
                Arrays.equals(sk.boneA, skAgain.boneA)
                        && Arrays.equals(sk.boneB, skAgain.boneB)
                        && Arrays.equals(sk.weightA, skAgain.weightA));
    }

    /* ------------------------------------------------------------ 第 16 组 */

    private static void testCopy() {
        MeshData mesh = meshAlongY();
        Skeleton sk = Skeleton.chain(mesh, 3);
        sk.bones.get(0).poseRot = v(0f, 30f, 0f);
        sk.bones.get(1).poseRot = v(10f, 20f, 30f);
        sk.bones.get(2).restPos = v(0.25f, 6f, -0.5f);

        Skeleton cp = sk.copy();
        check("16 copy 基本：新 Skeleton 实例、bones 列表新对象；骨骼数/name/parent/restPos/poseRot 值一致",
                cp != sk && cp.bones != sk.bones && cp.bones.size() == sk.bones.size()
                        && cp.bones.get(0) != sk.bones.get(0)
                        && cp.bones.get(1) != sk.bones.get(1)
                        && cp.bones.get(2) != sk.bones.get(2)
                        && "root".equals(cp.bones.get(0).name) && "bone1".equals(cp.bones.get(1).name)
                        && "bone2".equals(cp.bones.get(2).name)
                        && cp.bones.get(0).parent == -1 && cp.bones.get(1).parent == 0 && cp.bones.get(2).parent == 1
                        && nearV(cp.bones.get(0).restPos, 0f, 0f, 0f, 0f)
                        && nearV(cp.bones.get(1).restPos, 0f, 3f, 0f, 0f)
                        && nearV(cp.bones.get(2).restPos, 0.25f, 6f, -0.5f, 0f)
                        && nearV(cp.bones.get(0).poseRot, 0f, 30f, 0f, 0f)
                        && nearV(cp.bones.get(1).poseRot, 10f, 20f, 30f, 0f)
                        && nearV(cp.bones.get(2).poseRot, 0f, 0f, 0f, 0f));

        check("16 copy 深拷贝：restPos / poseRot 是新的 Vec3 对象（值相同、不共享）",
                cp.bones.get(0).restPos != sk.bones.get(0).restPos
                        && cp.bones.get(1).restPos != sk.bones.get(1).restPos
                        && cp.bones.get(2).restPos != sk.bones.get(2).restPos
                        && cp.bones.get(0).poseRot != sk.bones.get(0).poseRot
                        && cp.bones.get(1).poseRot != sk.bones.get(1).poseRot
                        && cp.bones.get(2).poseRot != sk.bones.get(2).poseRot);

        check("16 copy 权重深拷贝：三数组 clone（新引用、逐元素相同）、boundVertexCount 一致",
                cp.boneA != sk.boneA && cp.boneB != sk.boneB && cp.weightA != sk.weightA
                        && Arrays.equals(cp.boneA, sk.boneA) && Arrays.equals(cp.boneB, sk.boneB)
                        && Arrays.equals(cp.weightA, sk.weightA)
                        && cp.boundVertexCount == sk.boundVertexCount);

        float[] sOrig = sk.skinPositions(mesh);
        float[] sCopy = cp.skinPositions(mesh);
        check("16 行为等价：copy.skinPositions 与原骨架结果逐值一致（姿态/权重/绑定都带过去），且确实发生了形变",
                maxDiff(sOrig, sCopy) == 0f && maxDiff(sCopy, mesh.pos) > 0.01f);

        // 改副本：姿态、restPos、parent、权重数组、增删骨骼
        cp.bones.get(0).poseRot = v(0f, 90f, 0f);
        cp.bones.get(1).poseRot = v(0f, 0f, 0f);
        cp.bones.get(1).restPos = v(5f, 5f, 5f);
        cp.bones.get(2).parent = 0;
        cp.boneA[0] = 2;
        cp.boneB[0] = 1;
        cp.weightA[0] = 0.25f;
        cp.bones.remove(2);
        cp.bones.add(new Skeleton.Bone("extra", -1, v(9f, 9f, 9f)));
        check("16 改副本不影响原对象：原骨架姿态/restPos/parent/权重/骨骼数保持原样",
                nearV(sk.bones.get(0).poseRot, 0f, 30f, 0f, 0f)
                        && nearV(sk.bones.get(1).poseRot, 10f, 20f, 30f, 0f)
                        && nearV(sk.bones.get(1).restPos, 0f, 3f, 0f, 0f)
                        && sk.bones.get(2).parent == 1 && sk.bones.size() == 3
                        && sk.boneA[0] == 0 && sk.boneB[0] == -1 && sk.weightA[0] == 1f
                        && cp.bones.size() == 3 && "extra".equals(cp.bones.get(2).name));

        // 反向：改原对象不影响副本
        sk.bones.get(0).poseRot = v(0f, -45f, 0f);
        sk.bones.get(1).restPos = v(0f, 1f, 0f);
        sk.bones.get(2).parent = 0;
        sk.boneA[0] = 1;
        sk.weightA[1] = 0.5f;
        sk.bones.add(new Skeleton.Bone("origExtra", -1, v(0f, 0f, 0f)));
        check("16 改原对象不影响副本：副本姿态/restPos/parent/权重/骨骼数保持 copy 时的值",
                nearV(cp.bones.get(0).poseRot, 0f, 90f, 0f, 0f)
                        && nearV(cp.bones.get(1).poseRot, 0f, 0f, 0f, 0f)
                        && nearV(cp.bones.get(1).restPos, 5f, 5f, 5f, 0f)
                        && cp.bones.get(2).parent == -1
                        && cp.boneA[0] == 2 && cp.boneB[0] == 1 && near(cp.weightA[0], 0.25f, 0f)
                        && cp.bones.size() == 3);

        // copy 后各自 autoBind / 摆姿态互不影响
        Skeleton sk2 = Skeleton.chain(meshAlongY(), 3);
        Skeleton cp2 = sk2.copy();
        cp2.autoBind(mesh);
        cp2.bones.get(0).poseRot = v(0f, 90f, 0f);
        float[] cp2Skin = cp2.skinPositions(mesh);
        boolean cp2Ok = maxDiff(cp2Skin, mesh.pos) > 0.01f;
        check("16 copy 后各自 autoBind / 姿态互不影响：原骨架仍为绑定姿态（蒙皮=原位），副本可独立摆姿态并蒙皮",
                cp2Ok && maxDiff(sk2.skinPositions(mesh), mesh.pos) < 1e-4f
                        && maxDiff(sk2.skinPositions(mesh), mesh.pos) < 1e-4f);

        // resetPose(copy) 只清副本
        sk2.bones.get(0).poseRot = v(0f, 45f, 0f);
        Skeleton cp3 = sk2.copy();
        cp3.resetPose();
        check("16 resetPose(copy) 只清副本：原骨架 poseRot 仍为 (0,45,0)，副本归零",
                nearV(sk2.bones.get(0).poseRot, 0f, 45f, 0f, 0f)
                        && nearV(cp3.bones.get(0).poseRot, 0f, 0f, 0f, 0f));

        // 空骨架 copy
        Skeleton empty = new Skeleton();
        Skeleton emptyCp = empty.copy();
        check("16 空骨架 copy：bones 为空、权重数组非 null 且长度 0、boundVertexCount=0，不共享列表",
                emptyCp != empty && emptyCp.bones != empty.bones && emptyCp.bones.isEmpty()
                        && emptyCp.boneA != null && emptyCp.boneA.length == 0
                        && emptyCp.boneB != null && emptyCp.boneB.length == 0
                        && emptyCp.weightA != null && emptyCp.weightA.length == 0
                        && emptyCp.boundVertexCount == 0);

        // 容错：null 骨骼项、null restPos/poseRot、null 权重数组原样保留
        Skeleton weird = new Skeleton();
        weird.bones.add(null);
        Skeleton.Bone nb = new Skeleton.Bone("half", 0, v(0f, 0f, 0f));
        nb.restPos = null;
        nb.poseRot = null;
        weird.bones.add(nb);
        weird.boneA = null;
        weird.boneB = new int[] {-1};
        weird.weightA = new float[] {1f};
        weird.boundVertexCount = 1;
        Skeleton weirdCp = weird.copy();
        check("16 容错：null 骨骼项保留下标 0、null 的 restPos/poseRot 保留 null、null 权重数组保留 null；其余照拷",
                weirdCp.bones.size() == 2 && weirdCp.bones.get(0) == null
                        && weirdCp.bones.get(1) != null && weirdCp.bones.get(1) != nb
                        && "half".equals(weirdCp.bones.get(1).name) && weirdCp.bones.get(1).parent == 0
                        && weirdCp.bones.get(1).restPos == null && weirdCp.bones.get(1).poseRot == null
                        && weirdCp.boneA == null && weirdCp.boneB != null && weirdCp.boneB.length == 1
                        && weirdCp.boneB[0] == -1 && weirdCp.weightA != null && weirdCp.weightA[0] == 1f
                        && weirdCp.boundVertexCount == 1);
    }

    /* ------------------------------------------------------------ 测试工具 */

    private static Vec3 v(float x, float y, float z) {
        return new Vec3(x, y, z);
    }

    /** 只给顶点、不给三角形/UV 的网格（>=3 顶点，否则 MeshData 会归一化为空）。 */
    private static MeshData mesh(float... coords) {
        return new MeshData(coords, new short[0]);
    }

    private static float[] copy(float[] a) {
        return a == null ? null : a.clone();
    }

    private static boolean near(float a, float b, float eps) {
        return Math.abs(a - b) <= eps;
    }

    private static boolean nearV(Vec3 v, float x, float y, float z, float eps) {
        return v != null && near(v.x, x, eps) && near(v.y, y, eps) && near(v.z, z, eps);
    }

    private static boolean nearPos(float[] pos, int i, float x, float y, float z, float eps) {
        int o = i * 3;
        return pos != null && o + 2 < pos.length
                && near(pos[o], x, eps) && near(pos[o + 1], y, eps) && near(pos[o + 2], z, eps);
    }

    private static boolean nearMat(Mat4 a, Mat4 b, float eps) {
        if (a == null || b == null) return false;
        for (int i = 0; i < 16; i++) {
            if (!(Math.abs(a.m[i] - b.m[i]) <= eps)) return false;
        }
        return true;
    }

    /** 两个 float 数组逐元素最大绝对差；长度不同或出现 NaN 返回 +Infinity。 */
    private static float maxDiff(float[] a, float[] b) {
        if (a == null || b == null || a.length != b.length) return Float.POSITIVE_INFINITY;
        float m = 0f;
        for (int i = 0; i < a.length; i++) {
            float d = Math.abs(a[i] - b[i]);
            if (Float.isNaN(d)) return Float.POSITIVE_INFINITY;
            if (d > m) m = d;
        }
        return m;
    }

    /** 校验 Skeleton 的权重不变量：下标合法、权重有限且在 (0,1]、单骨骼 weightA=1、wA+wB=1。 */
    private static boolean validBindings(Skeleton sk, int vc) {
        if (sk.boneA == null || sk.boneB == null || sk.weightA == null) return false;
        int n = Math.min(vc, Math.min(sk.boneA.length, Math.min(sk.boneB.length, sk.weightA.length)));
        int bn = sk.bones.size();
        if (n != vc) return false;
        for (int i = 0; i < n; i++) {
            int a = sk.boneA[i];
            int b = sk.boneB[i];
            float w = sk.weightA[i];
            if (a < 0 || a >= bn) return false;
            if (Float.isNaN(w) || Float.isInfinite(w) || w <= 0f || w > 1f) return false;
            if (b == -1) {
                if (w != 1f) return false;
            } else {
                if (b < 0 || b >= bn || b == a) return false;
                float wb = 1f - w;
                if (wb < 0f || wb > 1f) return false;
                if (Math.abs(w + wb - 1f) > 1e-6f) return false;
            }
        }
        return true;
    }

    private static boolean allFinite(Mat4 m) {
        if (m == null) return false;
        for (int i = 0; i < 16; i++) {
            if (Float.isNaN(m.m[i]) || Float.isInfinite(m.m[i])) return false;
        }
        return true;
    }

    /** 9 顶点网格：bbox X[-2,2](4) Y[0,6](6) Z=0 → 沿 Y 3 根骨链 (0,0,0)(0,3,0)(0,6,0)。 */
    private static MeshData meshAlongY() {
        return mesh(0, 0, 0, 1, 0, 0, 2, 0, 0, -2, 0, 0,
                0, 3, 0, 1, 3, 0, 0, 6, 0, 1, 6, 0, -2, 6, 0);
    }

    /**
     * meshAlongY + 3 根骨链 + 手动单骨骼绑定：
     * v0..v3 → 骨0；v4,v5 → 骨1；v6,v7,v8 → 骨2（避免自动蒙皮混合干扰精确旋转断言）。
     */
    private static Skeleton manualChainY() {
        Skeleton sk = Skeleton.chain(meshAlongY(), 3);
        sk.boneA = new int[] {0, 0, 0, 0, 1, 1, 2, 2, 2};
        sk.boneB = new int[] {-1, -1, -1, -1, -1, -1, -1, -1, -1};
        sk.weightA = new float[] {1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f};
        sk.boundVertexCount = 9;
        return sk;
    }

    /** 两根独立根骨：骨0 绕 Y 转 90°（M0=R_y90），骨1 不动（M1=I）。 */
    private static Skeleton twoRootsR() {
        Skeleton sk = new Skeleton();
        sk.bones.add(new Skeleton.Bone("r", -1, v(0f, 0f, 0f)));
        sk.bones.add(new Skeleton.Bone("i", -1, v(0f, 0f, 0f)));
        sk.bones.get(0).poseRot = v(0f, 90f, 0f);
        return sk;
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

    private static void failGroup(String group, Throwable t) {
        failed++;
        System.out.println("FAIL  " + group + " 抛异常: " + t);
        t.printStackTrace(System.out);
    }
}
