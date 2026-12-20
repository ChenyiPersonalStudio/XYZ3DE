import cn.cyps.xyz3d.editor.AnimHistory;
import cn.cyps.xyz3d.editor.AnimTrack;
import cn.cyps.xyz3d.editor.BoneTrack;
import cn.cyps.xyz3d.editor.CameraTrack;
import cn.cyps.xyz3d.editor.PrimitiveData;
import cn.cyps.xyz3d.editor.RigAnim;
import cn.cyps.xyz3d.editor.RigExamples;
import cn.cyps.xyz3d.editor.SceneModel;
import cn.cyps.xyz3d.editor.SceneObject;
import cn.cyps.xyz3d.editor.Skeleton;
import cn.cyps.xyz3d.engine.Mat4;
import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;

/**
 * v0.14 骨架数据层 / 渲染数据 / 示例的纯 JVM 测试（依赖 android-all 的 org.json / Color）。
 *
 * 覆盖：
 * 1) RigExamples：骨架示例（地面 + 3 节骨链扭动胶囊 + 静止小球 + 轻环绕相机）的几何、骨链、权重、
 *    3 条骨骼轨道（4 秒闭合）、相机轨、JSON 形状；
 * 2) rig + rigAnim JSON 往返（含非零静态姿态、权重、UV、null 骨骼项、空轨道、超长轨道截断、
 *    读取后 skinnedMesh 立即由静态姿态 deform 填充、二次保存稳定）；
 * 3) 权重校验：任一项不合法 → 保留 bones、清空绑定（多种非法输入 + 合法边界）；写入端非法权重只写空权重；
 * 4) 结构容错：无 mesh / bones 空 / 非数组 / >64 忽略、bones=64 边界、坏 parent、r/q 非法按 0、坏 rigAnim；
 * 5) SceneObject.copy：骨架/轨道深拷贝、skinnedMesh 重算、双向隔离、无 rig / 无 mesh / 只有轨道等组合；
 * 6) aabb 跟随蒙皮（rest / 姿态 / 平移 / 空蒙皮回退 / rig=null 回退）；
 * 7) AnimHistory × 示例：改骨骼轨道撤销/重做、采样 t=1 刷新蒙皮后 aabb 跟随；
 * 8) 旧工程 / 无骨架兼容：不写 rig/rigAnim、旧 JSON 照常读、只有 rigAnim 无 rig 被忽略。
 *
 * 逐条打印 PASS/FAIL，末尾打印合计；有失败就 exit(1)。
 */
public final class RigSceneTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · rig-scene 测试 ==");
        try { testExamples(); } catch (Throwable t) { failGroup("第 1 组 骨架示例", t); }
        try { testRoundtrip(); } catch (Throwable t) { failGroup("第 2 组 rig/rigAnim JSON 往返", t); }
        try { testWeightValidation(); } catch (Throwable t) { failGroup("第 3 组 权重校验与写入", t); }
        try { testStructureTolerance(); } catch (Throwable t) { failGroup("第 4 组 结构容错", t); }
        try { testObjectCopy(); } catch (Throwable t) { failGroup("第 5 组 SceneObject.copy", t); }
        try { testAabbFollowsSkin(); } catch (Throwable t) { failGroup("第 6 组 aabb 跟随蒙皮", t); }
        try { testHistoryIntegration(); } catch (Throwable t) { failGroup("第 7 组 AnimHistory 集成", t); }
        try { testOldProjectCompat(); } catch (Throwable t) { failGroup("第 8 组 旧工程兼容", t); }
        System.out.println();
        // 用"合计:"开头，避免 run_tests.sh 的 ^PASS 计数把汇总行也算成一条断言
        System.out.println("合计: PASS " + passed + " / FAIL " + failed);
        if (failed > 0) System.exit(1);
    }

    /* ------------------------------------------------------------ 第 1 组 */

    private static void testExamples() throws Exception {
        String json = RigExamples.build();
        SceneModel m = new SceneModel();
        check("1 RigExamples.build() 可被 SceneModel.fromJson 读回", m.fromJson(json));
        check("1 示例物体 id=1/2/3（地面/胶囊/静止小球）；RIG_OBJECT_ID=2 指向胶囊",
                RigExamples.RIG_OBJECT_ID == 2 && m.objects.size() == 3
                        && m.byId(1) != null && m.byId(2) != null && m.byId(3) != null
                        && "胶囊".equals(m.byId(2).name));
        check("1 全局设置：4 秒 / 30fps / 循环",
                near(m.animDuration, 4f, 1e-4f) && m.animFps == 30 && m.animLoop);

        SceneObject ground = m.byId(1);
        check("1 地面：PLANE、棋盘材质、放大 14、无骨架/轨道/蒙皮",
                ground != null && ground.type == SceneObject.TYPE_PLANE && ground.material == 1
                        && near(ground.scale.x, 14f, 1e-4f) && near(ground.scale.z, 14f, 1e-4f)
                        && ground.rig == null && ground.rigAnim == null
                        && ground.skinnedMesh == null && ground.rigPoseVersion == 0);

        SceneObject caps = m.byId(RigExamples.RIG_OBJECT_ID);
        check("1 胶囊：TYPE_CUSTOM、有网格与骨架（3 骨）、有 3 条骨骼轨道、无物体级 anim",
                caps != null && caps.type == SceneObject.TYPE_CUSTOM && caps.mesh != null
                        && caps.rig != null && caps.rig.bones.size() == 3
                        && caps.rigAnim != null && caps.rigAnim.tracks.size() == 3
                        && caps.anim == null);
        if (caps == null || caps.mesh == null || caps.rig == null || caps.rigAnim == null) return;

        float[] b = caps.mesh.bounds();
        check("1 胶囊几何：198 顶点 / 392 三角形（1176 索引；PrimitiveData.capsule(0.26, 1.7, 14)）",
                caps.mesh.vertexCount() == 198 && caps.mesh.triangleCount() == 392
                        && caps.mesh.tri.length == 1176);
        check("1 胶囊站在地面：局部 y∈[0, 2.22]（底面 y=0）、x∈[-0.26, 0.26]、position.y=0",
                near(b[1], 0f, 1e-4f) && near(b[4], 2.22f, 2e-3f)
                        && near(b[0], -0.26f, 2e-3f) && near(b[3], 0.26f, 2e-3f)
                        && near(caps.position.y, 0f, 1e-4f));
        check("1 骨链沿 Y 等距：root=(0,0,0) / bone1=(0,1.11,0) / bone2=(0,2.22,0)；parent=-1,0,1；名字 root/bone1/bone2",
                nearV(caps.rig.bones.get(0).restPos, 0f, 0f, 0f, 1e-4f)
                        && nearV(caps.rig.bones.get(1).restPos, 0f, 1.11f, 0f, 2e-3f)
                        && nearV(caps.rig.bones.get(2).restPos, 0f, 2.22f, 0f, 2e-3f)
                        && caps.rig.bones.get(0).parent == -1 && caps.rig.bones.get(1).parent == 0
                        && caps.rig.bones.get(2).parent == 1
                        && "root".equals(caps.rig.bones.get(0).name)
                        && "bone1".equals(caps.rig.bones.get(1).name)
                        && "bone2".equals(caps.rig.bones.get(2).name));
        check("1 自动权重：boundVertexCount=198、a/b/w 长度 198、全部满足不变量（下标合法、权重和 1、无 NaN）",
                caps.rig.boundVertexCount == 198
                        && caps.rig.boneA.length == 198 && caps.rig.boneB.length == 198 && caps.rig.weightA.length == 198
                        && weightsValid(caps.rig, 198));
        check("1 读取后已填充瞬态蒙皮：skinnedMesh 非空（198 顶点）、rigPoseVersion=1；示例静态姿态为 0 → 蒙皮=rest",
                caps.skinnedMesh != null && caps.skinnedMesh.vertexCount() == 198
                        && caps.rigPoseVersion == 1
                        && maxDiff(caps.skinnedMesh.pos, caps.mesh.pos) < 1e-4f
                        && nearV(caps.rig.bones.get(0).poseRot, 0f, 0f, 0f, 0f)
                        && nearV(caps.rig.bones.get(1).poseRot, 0f, 0f, 0f, 0f)
                        && nearV(caps.rig.bones.get(2).poseRot, 0f, 0f, 0f, 0f));

        RigAnim ra = caps.rigAnim;
        check("1 rigAnim：3 条轨道与 3 骨对齐（无 null），每条 5 键",
                ra.tracks.size() == 3
                        && ra.get(0) != null && ra.get(1) != null && ra.get(2) != null
                        && ra.get(0).size() == 5 && ra.get(1).size() == 5 && ra.get(2).size() == 5);
        boolean keysOk = true;
        for (int i = 0; i < 3; i++) {
            BoneTrack tr = ra.get(i);
            for (int k = 0; k < tr.size(); k++) {
                BoneTrack.Key key = tr.keys.get(k);
                keysOk &= near(key.t, (float) k, 1e-4f) && key.ease == AnimTrack.EASE_SMOOTH;
            }
            keysOk &= sameV(tr.keys.get(0).rot, tr.keys.get(4).rot, 1e-5f);
        }
        check("1 rigAnim：键时间 t=0,1,2,3,4、全部 EASE_SMOOTH；每轨 t=0 与 t=4 姿态相同（4 秒无缝闭合循环）", keysOk);
        check("1 根骨 sway（绕 Z）：t=1→(0,0,+10)、t=2→(0,0,0)、t=3→(0,0,-10)、t=4→(0,0,0)",
                nearV(ra.sample(0, 1f), 0f, 0f, 10f, 1e-3f)
                        && nearV(ra.sample(0, 2f), 0f, 0f, 0f, 1e-3f)
                        && nearV(ra.sample(0, 3f), 0f, 0f, -10f, 1e-3f)
                        && nearV(ra.sample(0, 4f), 0f, 0f, 0f, 1e-3f));
        check("1 中段（绕 X，相位错开 1 秒）：t=0→+8、t=1→0、t=2→-8、t=3→0、t=4→+8",
                nearV(ra.sample(1, 0f), 8f, 0f, 0f, 1e-3f) && nearV(ra.sample(1, 1f), 0f, 0f, 0f, 1e-3f)
                        && nearV(ra.sample(1, 2f), -8f, 0f, 0f, 1e-3f) && nearV(ra.sample(1, 3f), 0f, 0f, 0f, 1e-3f)
                        && nearV(ra.sample(1, 4f), 8f, 0f, 0f, 1e-3f));
        check("1 尖端（绕 X 反相放大 + 绕 Z 反相）：t=1→(-14,0,-6)、t=2→0、t=3→(+14,0,+6)、t=4→0",
                nearV(ra.sample(2, 1f), -14f, 0f, -6f, 1e-3f)
                        && nearV(ra.sample(2, 2f), 0f, 0f, 0f, 1e-3f)
                        && nearV(ra.sample(2, 3f), 14f, 0f, 6f, 1e-3f)
                        && nearV(ra.sample(2, 4f), 0f, 0f, 0f, 1e-3f));

        CameraTrack cam = m.cameraAnim;
        check("1 相机轻环绕：3 键（t=0/2/4）闭合；yaw 0.62→0.92→0.62、dist 9.8→9.2→9.8、target.y 1.15→1.20→1.15",
                cam != null && cam.size() == 3
                        && near(cam.keys.get(0).t, 0f, 1e-4f) && near(cam.keys.get(1).t, 2f, 1e-4f)
                        && near(cam.keys.get(2).t, 4f, 1e-4f)
                        && near(cam.keys.get(0).yaw, 0.62f, 1e-3f) && near(cam.keys.get(1).yaw, 0.92f, 1e-3f)
                        && near(cam.keys.get(2).yaw, 0.62f, 1e-3f)
                        && near(cam.keys.get(0).distance, 9.8f, 1e-3f) && near(cam.keys.get(1).distance, 9.2f, 1e-3f)
                        && near(cam.keys.get(2).distance, 9.8f, 1e-3f)
                        && near(cam.keys.get(0).target.y, 1.15f, 1e-3f)
                        && near(cam.keys.get(1).target.y, 1.20f, 1e-3f)
                        && near(cam.keys.get(2).target.y, 1.15f, 1e-3f));

        SceneObject ball = m.byId(3);
        check("1 静止小球：SPHERE、无 rig/rigAnim/skinnedMesh/anim、rigPoseVersion=0；位置 (1.7,0.6,0.5)、scale 0.6（世界半径 0.6 贴地）",
                ball != null && ball.type == SceneObject.TYPE_SPHERE
                        && ball.rig == null && ball.rigAnim == null && ball.skinnedMesh == null
                        && ball.rigPoseVersion == 0 && ball.anim == null
                        && nearV(ball.position, 1.7f, 0.6f, 0.5f, 1e-4f)
                        && near(ball.scale.x, 0.6f, 1e-4f));

        check("1 JSON 形状：含 \"rig\"（bones/a/b/w/n）与 \"rigAnim\"；不含 skinnedMesh/rigPoseVersion；version 仍 2",
                json.contains("\"rig\":{") && json.contains("\"rigAnim\":[")
                        && json.contains("\"bones\":[") && json.contains("\"a\":[")
                        && json.contains("\"b\":[") && json.contains("\"w\":[")
                        && !json.contains("skinnedMesh") && !json.contains("rigPoseVersion")
                        && json.contains("\"version\":2"));
    }

    /* ------------------------------------------------------------ 第 2 组 */

    private static void testRoundtrip() throws Exception {
        MeshData mesh = triMesh();
        SceneModel m = new SceneModel();
        SceneObject o = m.addCustom(mesh);
        o.name = "带骨架三角形";
        o.rig = Skeleton.chain(mesh, 3);
        o.rig.bones.get(0).poseRot = new Vec3(0f, 15f, 0f);
        o.rig.bones.get(1).poseRot = new Vec3(10f, 20f, 30f);
        o.rig.bones.get(2).poseRot = new Vec3(-5f, 15f, 40f);
        RigAnim anim = new RigAnim();
        putBone(anim, 0, 0f, 0f, 0f, 0f, AnimTrack.EASE_LINEAR);
        putBone(anim, 0, 2f, 0f, 40f, 0f, AnimTrack.EASE_SMOOTH);
        putBone(anim, 0, 3.5f, 0f, 0f, 0f, AnimTrack.EASE_LINEAR);
        anim.ensure(1); // 空轨道 → JSON null
        putBone(anim, 2, 0.5f, 5f, 0f, -5f, AnimTrack.EASE_STEP);
        putBone(anim, 2, 1.5f, 0f, 0f, 0f, AnimTrack.EASE_SMOOTH);
        putBone(anim, 3, 1f, 1f, 1f, 1f, AnimTrack.EASE_LINEAR); // 超出 3 骨 → 写入时截掉
        o.rigAnim = anim;
        o.skinnedMesh = o.rig.deform(mesh);
        o.rigPoseVersion = 5;
        float[] origSkin = o.skinnedMesh.pos.clone();

        check("2 准备：3 骨链绑定 3 顶点、权重非平凡（v0 0.5/0.5、v1 约 0.871、v2 0.5/0.5）",
                o.rig.boundVertexCount == 3 && weightsValid(o.rig, 3)
                        && o.rig.boneA[0] == 0 && o.rig.boneB[0] == 1 && near(o.rig.weightA[0], 0.5f, 1e-5f)
                        && o.rig.boneA[1] == 2 && o.rig.boneB[1] == 1
                        && near(o.rig.weightA[1], 0.8708f, 2e-3f)
                        && o.rig.boneA[2] == 1 && o.rig.boneB[2] == 2 && near(o.rig.weightA[2], 0.5f, 1e-5f));

        String json = m.toJson();
        JSONObject root = new JSONObject(json);
        JSONObject objJ = root.getJSONArray("objects").getJSONObject(0);
        JSONObject rigJ = objJ.getJSONObject("rig");
        JSONArray bonesJ = rigJ.getJSONArray("bones");
        check("2 JSON 结构：rig.bones[3] 含 n/p/r/q；rig.a/b/w 长度 3、n=3；rigAnim 长度 3（骨3 截掉、骨1 为 null）",
                bonesJ.length() == 3
                        && bonesJ.getJSONObject(0).getString("n").equals("root")
                        && bonesJ.getJSONObject(0).getInt("p") == -1
                        && bonesJ.getJSONObject(0).getJSONArray("r").length() == 3
                        && bonesJ.getJSONObject(0).getJSONArray("q").length() == 3
                        && rigJ.getJSONArray("a").length() == 3
                        && rigJ.getJSONArray("b").length() == 3
                        && rigJ.getJSONArray("w").length() == 3
                        && rigJ.getInt("n") == 3
                        && objJ.getJSONArray("rigAnim").length() == 3
                        && objJ.getJSONArray("rigAnim").isNull(1));

        SceneModel r = new SceneModel();
        check("2 带 rig/rigAnim 的场景可回读", r.fromJson(json));
        SceneObject ro = r.byId(o.id);
        check("2 回读物体：网格/骨架/轨道/瞬态蒙皮都在", ro != null && ro.mesh != null
                && ro.rig != null && ro.rigAnim != null && ro.skinnedMesh != null);
        if (ro == null || ro.rig == null || ro.rigAnim == null) return;

        check("2 bones 往返：3 骨、name/parent 一致、restPos 误差 < 1e-3",
                ro.rig.bones.size() == 3
                        && "root".equals(ro.rig.bones.get(0).name) && ro.rig.bones.get(0).parent == -1
                        && "bone1".equals(ro.rig.bones.get(1).name) && ro.rig.bones.get(1).parent == 0
                        && "bone2".equals(ro.rig.bones.get(2).name) && ro.rig.bones.get(2).parent == 1
                        && nearV(ro.rig.bones.get(0).restPos, 0.15f, 0f, 0f, 1e-3f)
                        && nearV(ro.rig.bones.get(1).restPos, 0.15f, 1f, 0f, 1e-3f)
                        && nearV(ro.rig.bones.get(2).restPos, 0.15f, 2f, 0f, 1e-3f));
        check("2 poseRot（静态姿态）往返：骨0 (0,15,0)、骨1 (10,20,30)、骨2 (-5,15,40)，误差 < 1e-3",
                nearV(ro.rig.bones.get(0).poseRot, 0f, 15f, 0f, 1e-3f)
                        && nearV(ro.rig.bones.get(1).poseRot, 10f, 20f, 30f, 1e-3f)
                        && nearV(ro.rig.bones.get(2).poseRot, -5f, 15f, 40f, 1e-3f));
        check("2 权重往返：a/b 逐元素一致、w 误差 < 1e-4、bound=3、不变量成立",
                Arrays.equals(ro.rig.boneA, o.rig.boneA) && Arrays.equals(ro.rig.boneB, o.rig.boneB)
                        && ro.rig.weightA.length == 3
                        && near(ro.rig.weightA[0], o.rig.weightA[0], 1e-4f)
                        && near(ro.rig.weightA[1], o.rig.weightA[1], 1e-4f)
                        && near(ro.rig.weightA[2], o.rig.weightA[2], 1e-4f)
                        && ro.rig.boundVertexCount == 3 && weightsValid(ro.rig, 3));

        check("2 rigAnim 往返：tracks=3（骨3 截掉）；骨0 3 键（t=0/2/3.5）；骨1=null；骨2 2 键（t=0.5/1.5）；ease 保留",
                ro.rigAnim.tracks.size() == 3
                        && ro.rigAnim.get(0) != null && ro.rigAnim.get(0).size() == 3
                        && ro.rigAnim.get(1) == null
                        && ro.rigAnim.get(2) != null && ro.rigAnim.get(2).size() == 2
                        && near(ro.rigAnim.get(0).keys.get(0).t, 0f, 1e-4f)
                        && ro.rigAnim.get(0).keys.get(0).ease == AnimTrack.EASE_LINEAR
                        && near(ro.rigAnim.get(0).keys.get(1).t, 2f, 1e-4f)
                        && nearV(ro.rigAnim.get(0).keys.get(1).rot, 0f, 40f, 0f, 1e-3f)
                        && ro.rigAnim.get(0).keys.get(1).ease == AnimTrack.EASE_SMOOTH
                        && near(ro.rigAnim.get(0).keys.get(2).t, 3.5f, 1e-4f)
                        && near(ro.rigAnim.get(2).keys.get(0).t, 0.5f, 1e-4f)
                        && nearV(ro.rigAnim.get(2).keys.get(0).rot, 5f, 0f, -5f, 1e-3f)
                        && ro.rigAnim.get(2).keys.get(0).ease == AnimTrack.EASE_STEP);
        boolean sampleOk = true;
        float[] probeT = {-1f, 0f, 0.25f, 0.5f, 1f, 1.5f, 2f, 2.5f, 3f, 3.5f, 4f, 100f};
        for (int i = 0; i < 3; i++) {
            for (int k = 0; k < probeT.length; k++) {
                Vec3 a = anim.sample(i, probeT[k]);
                Vec3 b2 = ro.rigAnim.sample(i, probeT[k]);
                if (a == null || b2 == null) {
                    if (a != b2) sampleOk = false;
                } else if (!nearV(b2, a.x, a.y, a.z, 2e-3f)) {
                    sampleOk = false;
                }
            }
        }
        check("2 rigAnim 采样往返一致（12 个探测点 × 3 骨，含首尾夹取/段中/键上，误差 < 2e-3）", sampleOk);

        check("2 读取后瞬态字段：skinnedMesh 非空且 3 顶点、rigPoseVersion=1（原对象是 5 → 不序列化）、tri/uv 复用 rest 网格",
                ro.skinnedMesh != null && ro.skinnedMesh.vertexCount() == 3
                        && ro.rigPoseVersion == 1
                        && ro.skinnedMesh.tri == ro.mesh.tri && ro.skinnedMesh.uv == ro.mesh.uv);
        check("2 保存的静态姿态立即生效：回读 skinnedMesh = rig.deform(mesh)（逐值 0 误差）、≠ rest、与原骨架蒙皮误差 < 1e-3",
                maxDiff(ro.skinnedMesh.pos, ro.rig.deform(ro.mesh).pos) == 0f
                        && maxDiff(ro.skinnedMesh.pos, ro.mesh.pos) > 0.05f
                        && maxDiff(ro.skinnedMesh.pos, origSkin) < 1e-3f);

        // 二次保存 / 读取稳定
        String json2 = r.toJson();
        SceneModel r2 = new SceneModel();
        boolean again = r2.fromJson(json2);
        SceneObject ro2 = again ? r2.byId(o.id) : null;
        check("2 二次保存/读取稳定：bones/poseRot/权重/轨道键数/采样与原回读一致",
                again && ro2 != null && ro2.rig != null && ro2.rigAnim != null
                        && ro2.rig.bones.size() == 3 && ro2.rig.boundVertexCount == 3
                        && nearV(ro2.rig.bones.get(1).poseRot, 10f, 20f, 30f, 1e-3f)
                        && Arrays.equals(ro2.rig.boneA, ro.rig.boneA)
                        && ro2.rigAnim.tracks.size() == 3
                        && ro2.rigAnim.get(0).size() == 3 && ro2.rigAnim.get(1) == null
                        && nearV(ro2.rigAnim.sample(2, 1f), 5f, 0f, -5f, 1e-3f)   // 骨2 键0 (STEP) 保持到 1.5
                        && nearV(ro2.rigAnim.sample(2, 1.75f), 0f, 0f, 0f, 1e-3f));

        // null 骨骼项：内存里 null 写成原点根骨骼（行为等价），下标不错位
        MeshData m3 = triMesh();
        SceneModel mn = new SceneModel();
        SceneObject on = mn.addCustom(m3);
        on.rig = new Skeleton();
        on.rig.bones.add(new Skeleton.Bone("root", -1, new Vec3(0f, 0f, 0f)));
        on.rig.bones.add(null);
        on.rig.bones.add(new Skeleton.Bone("child", 0, new Vec3(0f, 2f, 0f)));
        on.rig.boneA = new int[] {0, 2, 2};
        on.rig.boneB = new int[] {-1, -1, -1};
        on.rig.weightA = new float[] {1f, 1f, 1f};
        on.rig.boundVertexCount = 3;
        String nj = mn.toJson();
        SceneModel rn = new SceneModel();
        boolean nOk = rn.fromJson(nj);
        SceneObject rno = nOk ? rn.byId(on.id) : null;
        check("2 内存 null 骨骼项：写成原点根骨骼（非 null），回读 bones=3、下标对齐、权重绑定保持、不崩",
                nOk && rno != null && rno.rig != null && rno.rig.bones.size() == 3
                        && rno.rig.bones.get(0) != null && rno.rig.bones.get(1) != null && rno.rig.bones.get(2) != null
                        && rno.rig.bones.get(1).parent == -1
                        && nearV(rno.rig.bones.get(1).restPos, 0f, 0f, 0f, 1e-5f)
                        && "child".equals(rno.rig.bones.get(2).name) && rno.rig.bones.get(2).parent == 0
                        && Arrays.equals(rno.rig.boneA, new int[] {0, 2, 2})
                        && rno.rig.boundVertexCount == 3 && weightsValid(rno.rig, 3));
    }

    /* ------------------------------------------------------------ 第 3 组 */

    private static void testWeightValidation() throws Exception {
        // 基础合法 JSON：3 骨、3 顶点、权重 v0:(0,1,0.5) v1:(2,1,~0.87) v2:(1,2,0.5)
        JSONObject root;
        SceneObject o;

        // --- a 长度不符（少 1）
        root = baseRoot(false);
        JSONArray ja = rigOf(root).getJSONArray("a");
        ja.remove(ja.length() - 1);
        o = parseFirst(root.toString());
        check("3 a 长度 ≠ 顶点数（少 1）：保留 bones(3)、清空绑定、skinnedMesh=rest、rigPoseVersion=1", clearedBindings(o, 3));

        // --- b 长度不符
        root = baseRoot(false);
        JSONArray jb = rigOf(root).getJSONArray("b");
        jb.remove(0);
        o = parseFirst(root.toString());
        check("3 b 长度 ≠ 顶点数（少 1）：保留 bones、清空绑定", clearedBindings(o, 3));

        // --- w 长度不符（多 1）
        root = baseRoot(false);
        rigOf(root).getJSONArray("w").put(0.5);
        o = parseFirst(root.toString());
        check("3 w 长度 ≠ 顶点数（多 1）：保留 bones、清空绑定", clearedBindings(o, 3));

        // --- n != 顶点数 / n 缺失
        root = baseRoot(false);
        rigOf(root).put("n", 2);
        o = parseFirst(root.toString());
        boolean nBad = clearedBindings(o, 3);
        root = baseRoot(false);
        rigOf(root).remove("n");
        o = parseFirst(root.toString());
        nBad &= clearedBindings(o, 3);
        check("3 n ≠ 顶点数（2）/ n 缺失：保留 bones、清空绑定", nBad);

        // --- 数组缺失 / 类型错误
        root = baseRoot(false);
        rigOf(root).remove("w");
        o = parseFirst(root.toString());
        boolean missingBad = clearedBindings(o, 3);
        root = baseRoot(false);
        rigOf(root).put("a", "oops");
        o = parseFirst(root.toString());
        missingBad &= clearedBindings(o, 3);
        check("3 w 缺失 / a 不是数组：保留 bones、清空绑定", missingBad);

        // --- a 下标越界 / 负数 / 非整数
        root = baseRoot(false);
        rigOf(root).getJSONArray("a").put(0, 3);
        o = parseFirst(root.toString());
        boolean aBad = clearedBindings(o, 3);
        root = baseRoot(false);
        rigOf(root).getJSONArray("a").put(1, -1);
        o = parseFirst(root.toString());
        aBad &= clearedBindings(o, 3);
        root = baseRoot(false);
        rigOf(root).getJSONArray("a").put(2, 0.5);
        o = parseFirst(root.toString());
        aBad &= clearedBindings(o, 3);
        check("3 a 非法（3 越界 / -1 / 0.5 非整数）：保留 bones、清空绑定", aBad);

        // --- b 下标越界 / b == a / b = -2
        root = baseRoot(false);
        rigOf(root).getJSONArray("b").put(0, 3);
        o = parseFirst(root.toString());
        boolean bBad = clearedBindings(o, 3);
        root = baseRoot(false);
        rigOf(root).getJSONArray("b").put(0, 0); // v0: a=0, b=0
        o = parseFirst(root.toString());
        bBad &= clearedBindings(o, 3);
        root = baseRoot(false);
        rigOf(root).getJSONArray("b").put(1, -2);
        o = parseFirst(root.toString());
        bBad &= clearedBindings(o, 3);
        check("3 b 非法（3 越界 / b==a / -2）：保留 bones、清空绑定", bBad);

        // --- w 非法：0 / -0.5 / 1.5 / NaN 字符串 / Infinity 字符串
        root = baseRoot(false);
        rigOf(root).getJSONArray("w").put(0, 0.0);
        o = parseFirst(root.toString());
        boolean wBad = clearedBindings(o, 3);
        root = baseRoot(false);
        rigOf(root).getJSONArray("w").put(1, -0.5);
        o = parseFirst(root.toString());
        wBad &= clearedBindings(o, 3);
        root = baseRoot(false);
        rigOf(root).getJSONArray("w").put(2, 1.5);
        o = parseFirst(root.toString());
        wBad &= clearedBindings(o, 3);
        root = baseRoot(false);
        rigOf(root).getJSONArray("w").put(1, "NaN");
        o = parseFirst(root.toString());
        wBad &= clearedBindings(o, 3);
        root = baseRoot(false);
        rigOf(root).getJSONArray("w").put(1, "Infinity");
        o = parseFirst(root.toString());
        wBad &= clearedBindings(o, 3);
        check("3 w 非法（0 / -0.5 / 1.5 / NaN / Infinity）：保留 bones、清空绑定", wBad);

        // --- 单骨骼（b=-1）但 w != 1
        root = baseRoot(false);
        rigOf(root).getJSONArray("b").put(0, -1);
        rigOf(root).getJSONArray("w").put(0, 0.5);
        o = parseFirst(root.toString());
        check("3 b=-1 但 w=0.5（单骨骼权重必须为 1）：保留 bones、清空绑定", clearedBindings(o, 3));

        // --- bones 截短导致 a 越界
        root = baseRoot(false);
        rigOf(root).getJSONArray("bones").remove(2);
        o = parseFirst(root.toString());
        check("3 bones 只剩 2 根、a[1]=2 越界：保留 2 根 bones、清空绑定", clearedBindings(o, 2));

        // --- 合法边界：单骨骼 w=1；b>=0 且 w=1；极小权重
        root = baseRoot(false);
        rigOf(root).getJSONArray("b").put(0, -1);
        rigOf(root).getJSONArray("w").put(0, 1.0);
        o = parseFirst(root.toString());
        check("3 合法边界：v0 单骨骼 (a=0,b=-1,w=1) → 接受，绑定保留",
                o != null && o.rig != null && o.rig.boundVertexCount == 3 && weightsValid(o.rig, 3)
                        && o.rig.boneA[0] == 0 && o.rig.boneB[0] == -1 && o.rig.weightA[0] == 1f);

        root = baseRoot(false);
        rigOf(root).getJSONArray("b").put(0, 2);
        rigOf(root).getJSONArray("w").put(0, 1.0);
        o = parseFirst(root.toString());
        check("3 合法边界：v0 有次骨骼但 wA=1（次权重 0）→ 接受",
                o != null && o.rig != null && o.rig.boundVertexCount == 3 && weightsValid(o.rig, 3)
                        && o.rig.boneA[0] == 0 && o.rig.boneB[0] == 2 && o.rig.weightA[0] == 1f);

        root = baseRoot(false);
        rigOf(root).getJSONArray("w").put(0, 0.00001);
        o = parseFirst(root.toString());
        check("3 合法边界：极小权重 0.00001（>0）→ 接受，绑定保留",
                o != null && o.rig != null && o.rig.boundVertexCount == 3 && weightsValid(o.rig, 3)
                        && near(o.rig.weightA[0], 0.00001f, 1e-7f));

        // --- 写入端：内存权重非法 → 只写空权重 + n=0（JSON 无 NaN/Inf），回读保留 bones 清空绑定
        SceneModel m = new SceneModel();
        MeshData mesh = triMesh();
        SceneObject bad = m.addCustom(mesh);
        bad.rig = Skeleton.chain(mesh, 3);
        bad.rig.weightA[0] = Float.NaN;
        String j1 = m.toJson();
        JSONObject rj1 = new JSONObject(j1).getJSONArray("objects").getJSONObject(0).getJSONObject("rig");
        o = parseFirst(j1);
        check("3 写入端：内存 weightA[0]=NaN → toJson 不抛异常、JSON 无 NaN、写空权重 + n=0；回读保留 bones 清空绑定",
                !j1.contains("NaN") && rj1.getJSONArray("a").length() == 0
                        && rj1.getInt("n") == 0 && clearedBindings(o, 3));

        SceneModel m2 = new SceneModel();
        MeshData mesh2 = triMesh();
        SceneObject bad2 = m2.addCustom(mesh2);
        bad2.rig = Skeleton.chain(mesh2, 3);
        bad2.rig.weightA[0] = 0f; // 越界权重
        bad2.rig.boneA = new int[] {0, 0}; // 长度不完整
        String j2 = m2.toJson();
        o = parseFirst(j2);
        check("3 写入端：权重 0 + 数组长度不完整 → 只写空权重；回读保留 bones、清空绑定", clearedBindings(o, 3));

        SceneModel m3 = new SceneModel();
        MeshData mesh3 = triMesh();
        SceneObject tiny = m3.addCustom(mesh3);
        tiny.rig = Skeleton.chain(mesh3, 3);
        tiny.rig.weightA[0] = 1e-7f; // 合法但极小
        String j3 = m3.toJson();
        o = parseFirst(j3);
        check("3 写入端：极小合法权重 1e-7 按 5 位小数夹到 0.00001 → 回读仍合法（绑定保留、wA≈1e-5、不因四舍五入成 0 而被清空）",
                o != null && o.rig != null && o.rig.boundVertexCount == 3 && weightsValid(o.rig, 3)
                        && near(o.rig.weightA[0], 0.00001f, 1e-6f)
                        && o.rig.boneA[0] == 0 && o.rig.boneB[0] == 1);

        // 内存里 bones > 64：写入时跳过 rig
        SceneModel m4 = new SceneModel();
        SceneObject many = m4.addCustom(triMesh());
        Skeleton sk65 = new Skeleton();
        for (int i = 0; i < 65; i++) sk65.bones.add(new Skeleton.Bone("b" + i, i == 0 ? -1 : i - 1, new Vec3(0f, i * 0.05f, 0f)));
        many.rig = sk65;
        String j4 = m4.toJson();
        SceneModel r4 = new SceneModel();
        boolean ok4 = r4.fromJson(j4);
        check("3 写入端：内存 bones=65（>64）→ toJson 跳过 rig（JSON 无 \"rig\"），回读 rig=null",
                !j4.contains("\"rig\"") && ok4 && r4.objects.size() == 1 && r4.objects.get(0).rig == null);
    }

    /* ------------------------------------------------------------ 第 4 组 */

    private static void testStructureTolerance() throws Exception {
        JSONObject root;
        SceneObject o;

        // 无 mesh：rig/rigAnim 都忽略
        root = baseRoot(true);
        obj0(root).remove("mesh");
        o = parseFirst(root.toString());
        check("4 无 mesh：rig 与 rigAnim 都忽略（rig=null、rigAnim=null、skinnedMesh=null、rigPoseVersion=0）",
                o != null && o.mesh == null && o.rig == null && o.rigAnim == null
                        && o.skinnedMesh == null && o.rigPoseVersion == 0);

        // rig 非对象
        root = baseRoot(true);
        obj0(root).put("rig", "oops");
        o = parseFirst(root.toString());
        check("4 rig 不是对象（字符串）：忽略、不崩；rigAnim 一并忽略",
                o != null && o.rig == null && o.rigAnim == null && o.skinnedMesh == null && o.rigPoseVersion == 0);

        // bones 空 / 非数组
        root = baseRoot(true);
        rigOf(root).put("bones", new JSONArray());
        o = parseFirst(root.toString());
        boolean emptyOk = o != null && o.rig == null && o.rigAnim == null && o.skinnedMesh == null;
        root = baseRoot(true);
        rigOf(root).put("bones", "oops");
        o = parseFirst(root.toString());
        emptyOk &= o != null && o.rig == null && o.rigAnim == null;
        check("4 bones 为空数组 / 非数组：整份忽略（rig/rigAnim=null）", emptyOk);

        // bones = 65 忽略；bones = 64 接受
        root = baseRoot(true);
        rigOf(root).put("bones", manyBones(65));
        rigOf(root).put("a", intArray(0, 0, 0));
        rigOf(root).put("b", intArray(-1, -1, -1));
        rigOf(root).put("w", doubleArray(1, 1, 1));
        rigOf(root).put("n", 3);
        o = parseFirst(root.toString());
        check("4 bones=65（>64）：整份忽略 → rig=null、rigAnim=null、skinnedMesh=null",
                o != null && o.rig == null && o.rigAnim == null && o.skinnedMesh == null && o.rigPoseVersion == 0);

        root = baseRoot(true);
        rigOf(root).put("bones", manyBones(64));
        rigOf(root).put("a", intArray(0, 0, 0));
        rigOf(root).put("b", intArray(-1, -1, -1));
        rigOf(root).put("w", doubleArray(1, 1, 1));
        rigOf(root).put("n", 3);
        o = parseFirst(root.toString());
        check("4 bones=64（边界值）：接受 → 64 骨、全绑骨0 单骨骼权重1、bound=3、skinnedMesh 已填充",
                o != null && o.rig != null && o.rig.bones.size() == 64
                        && o.rig.boundVertexCount == 3 && weightsValid(o.rig, 3)
                        && o.rig.boneA[0] == 0 && o.rig.boneB[0] == -1 && o.rig.weightA[0] == 1f
                        && o.skinnedMesh != null && o.rigPoseVersion == 1);

        // 单骨骼
        root = baseRoot(false);
        rigOf(root).put("bones", manyBones(1));
        rigOf(root).put("a", intArray(0, 0, 0));
        rigOf(root).put("b", intArray(-1, -1, -1));
        rigOf(root).put("w", doubleArray(1, 1, 1));
        rigOf(root).put("n", 3);
        o = parseFirst(root.toString());
        check("4 单骨骼（bones=1）合法：接受，3 顶点全绑骨0 权重1；skinnedMesh=rest",
                o != null && o.rig != null && o.rig.bones.size() == 1
                        && o.rig.boundVertexCount == 3 && weightsValid(o.rig, 3)
                        && o.skinnedMesh != null && maxDiff(o.skinnedMesh.pos, o.mesh.pos) < 1e-6f);

        // bones 数组含非对象项
        root = baseRoot(false);
        JSONArray bs = new JSONArray();
        bs.put(manyBones(1).getJSONObject(0));
        bs.put("oops");
        bs.put(JSONObject.NULL);
        rigOf(root).put("bones", bs);
        rigOf(root).put("a", intArray(0, 0, 0));
        rigOf(root).put("b", intArray(-1, -1, -1));
        rigOf(root).put("w", doubleArray(1, 1, 1));
        rigOf(root).put("n", 3);
        o = parseFirst(root.toString());
        boolean arrOk = o != null && o.rig != null && o.rig.bones.size() == 3
                && o.rig.bones.get(0) != null && o.rig.bones.get(1) == null && o.rig.bones.get(2) == null
                && o.rig.boundVertexCount == 3 && weightsValid(o.rig, 3);
        boolean arrNoCrash = false;
        if (arrOk) {
            try {
                arrNoCrash = o.rig.boneMatrices().length == 3 && o.rig.skinPositions(o.mesh).length == 9;
            } catch (Throwable t) {
                arrNoCrash = false;
            }
        }
        check("4 bones 含非对象项（\"oops\" / null）：对应位置保留为 null 骨骼、下标不错位、权重仍合法；矩阵/蒙皮不崩",
                arrOk && arrNoCrash);

        // 坏 parent：越界 / 自引用 / 子骨 + 静态姿态生效
        root = baseRoot(false);
        JSONObject rj = rigOf(root);
        JSONArray bj = rj.getJSONArray("bones");
        bj.getJSONObject(0).put("p", 99);
        bj.getJSONObject(0).put("q", vec(0.0, 90.0, 0.0));
        bj.getJSONObject(1).put("p", 1); // 自引用
        bj.getJSONObject(2).put("p", 0);
        o = parseFirst(root.toString());
        boolean parentOk = false;
        boolean poseApplied = false;
        if (o != null && o.rig != null && o.rig.bones.size() == 3 && o.skinnedMesh != null) {
            poseApplied = nearV(o.rig.bones.get(0).poseRot, 0f, 90f, 0f, 1e-3f)
                    && maxDiff(o.skinnedMesh.pos, o.mesh.pos) > 0.05f
                    && o.rigPoseVersion == 1;
            Mat4[] mats = o.rig.boneMatrices();
            Mat4 exp = Mat4.translation(new Vec3(0.15f, 0f, 0f))
                    .mul(Mat4.rotationY((float) (Math.PI / 2.0)))
                    .mul(Mat4.translation(new Vec3(-0.15f, 0f, 0f)));
            parentOk = o.rig.bones.get(0).parent == 99 && o.rig.bones.get(1).parent == 1
                    && o.rig.bones.get(2).parent == 0
                    && nearMat(mats[0], exp, 1e-4f)
                    && nearMat(mats[1], new Mat4(), 1e-4f)  // 自引用 → 按根、零姿态 → 单位阵
                    && nearMat(mats[2], exp, 1e-4f);        // 父 = 骨0 → 继承
        }
        check("4 坏 parent：99 越界按根、自引用按根、子骨继承骨0；parent 原值保留；保存的静态姿态 q=(0,90,0) 已生效（skinnedMesh≠rest）",
                parentOk && poseApplied);

        // r/q 非法按 0
        root = baseRoot(false);
        rj = rigOf(root);
        bj = rj.getJSONArray("bones");
        bj.getJSONObject(0).put("q", vec(10.0, 20.0, 30.0));
        bj.getJSONObject(0).remove("r"); // 缺 r → 0
        bj.getJSONObject(1).put("r", new JSONArray().put(1.0).put(2.0)); // 短 r → 0
        bj.getJSONObject(1).put("q", "oops");                             // 非数组 q → 0
        bj.getJSONObject(2).put("r", new JSONArray().put("NaN").put(0.0).put(0.0)); // 非有限 r → 整向量 0
        bj.getJSONObject(2).put("q", new JSONArray().put(1.0).put("Infinity").put(3.0)); // 非有限分量 q → 整向量 0
        o = parseFirst(root.toString());
        check("4 r/q 非法/缺失按 0：缺 r→0、短 r→0、非数组 q→0、含 NaN/Infinity 的 r/q→整向量 0；合法 q=(10,20,30) 保留",
                o != null && o.rig != null && o.rig.bones.size() == 3
                        && nearV(o.rig.bones.get(0).restPos, 0f, 0f, 0f, 0f)
                        && nearV(o.rig.bones.get(0).poseRot, 10f, 20f, 30f, 1e-3f)
                        && nearV(o.rig.bones.get(1).restPos, 0f, 0f, 0f, 0f)
                        && nearV(o.rig.bones.get(1).poseRot, 0f, 0f, 0f, 0f)
                        && nearV(o.rig.bones.get(2).restPos, 0f, 0f, 0f, 0f)
                        && nearV(o.rig.bones.get(2).poseRot, 0f, 0f, 0f, 0f));

        // rigAnim 非数组 / 空 / 全 null → 忽略
        root = baseRoot(true);
        obj0(root).put("rigAnim", "oops");
        o = parseFirst(root.toString());
        boolean raIgnore = o != null && o.rig != null && o.rigAnim == null;
        root = baseRoot(true);
        obj0(root).put("rigAnim", new JSONArray());
        o = parseFirst(root.toString());
        raIgnore &= o != null && o.rig != null && o.rigAnim == null;
        root = baseRoot(true);
        JSONArray allNull = new JSONArray();
        allNull.put(JSONObject.NULL);
        allNull.put(JSONObject.NULL);
        allNull.put(JSONObject.NULL);
        obj0(root).put("rigAnim", allNull);
        o = parseFirst(root.toString());
        raIgnore &= o != null && o.rig != null && o.rigAnim == null;
        check("4 rigAnim 非数组 / 空数组 / 全 null：视为无骨骼动画（rigAnim=null），rig 正常加载", raIgnore);

        // rigAnim 短于骨骼数
        root = baseRoot(true);
        JSONArray raJ = obj0(root).getJSONArray("rigAnim");
        JSONArray trimmed = new JSONArray();
        trimmed.put(raJ.getJSONArray(0));
        obj0(root).put("rigAnim", trimmed);
        o = parseFirst(root.toString());
        check("4 rigAnim 短于骨骼数（只给骨0）：tracks.size=1、get(0) 2 键、get(1)/get(2)=null、sample(2,t)=null",
                o != null && o.rigAnim != null && o.rigAnim.tracks.size() == 1
                        && o.rigAnim.get(0) != null && o.rigAnim.get(0).size() == 2
                        && o.rigAnim.get(1) == null && o.rigAnim.get(2) == null
                        && o.rigAnim.sample(2, 1f) == null);

        // rigAnim 长于骨骼数 → 截断
        root = baseRoot(true);
        raJ = obj0(root).getJSONArray("rigAnim");
        JSONArray longer = new JSONArray();
        for (int i = 0; i < raJ.length(); i++) longer.put(raJ.get(i));
        longer.put(new JSONArray().put(key(1.0, 1.0, 1.0, 1.0, 0)));
        longer.put(new JSONArray().put(key(0.0, 2.0, 2.0, 2.0, 0)));
        obj0(root).put("rigAnim", longer);
        o = parseFirst(root.toString());
        check("4 rigAnim 长于骨骼数（5 项）：截到 3 → tracks.size=3、骨3/骨4 轨道忽略（get(3)=null）",
                o != null && o.rigAnim != null && o.rigAnim.tracks.size() == 3
                        && o.rigAnim.get(0) != null && o.rigAnim.get(2) != null
                        && o.rigAnim.get(3) == null && o.rigAnim.sample(3, 1f) == null);

        // 坏键容错
        root = baseRoot(true);
        JSONArray badKeys = new JSONArray();
        badKeys.put("x"); // 非对象
        badKeys.put(key(1.0, 1.0, 2.0, 3.0, 1)); // 合法 t=1 SMOOTH
        JSONObject badT = key(2.0, 5.0, 5.0, 5.0, 0);
        badT.put("t", "NaN");
        badKeys.put(badT); // t NaN
        badKeys.put(key(-1.0, 9.0, 9.0, 9.0, 0)); // t<0
        badKeys.put(key(700.0, 9.0, 9.0, 9.0, 0)); // t>600
        JSONObject shortR = new JSONObject();
        shortR.put("t", 2.0);
        shortR.put("r", new JSONArray().put(1.0).put(2.0));
        shortR.put("e", 0);
        badKeys.put(shortR); // r 不完整
        JSONObject badR = new JSONObject();
        badR.put("t", 3.0);
        badR.put("r", new JSONArray().put("bad").put(0.0).put(0.0));
        badR.put("e", 0);
        badKeys.put(badR); // r 非数字
        JSONObject infR = new JSONObject();
        infR.put("t", 4.0);
        infR.put("r", new JSONArray().put(1.0).put("Infinity").put(3.0));
        infR.put("e", 0);
        badKeys.put(infR); // r 非有限
        JSONObject noR = new JSONObject();
        noR.put("t", 5.0);
        noR.put("e", 0);
        badKeys.put(noR); // 缺 r
        badKeys.put(key(5.0, 5.0, 0.0, 0.0, 9)); // e=9 → 线性
        badKeys.put(key(6.0, 6.0, 0.0, 0.0, -1)); // e=-1 → 线性
        badKeys.put(key(7.0, 7.0, 0.0, 0.0, -999)); // e 非法 → 线性
        JSONObject noE = new JSONObject();
        noE.put("t", 8.0);
        noE.put("r", vec(8.0, 0.0, 0.0));
        badKeys.put(noE); // 缺 e → 线性
        badKeys.put(key(0.5, 0.0, 0.0, 0.0, 0)); // 合法 t=0.5（乱序）
        JSONArray raAll = new JSONArray();
        raAll.put(badKeys);
        raAll.put(JSONObject.NULL);
        raAll.put("oops");
        obj0(root).put("rigAnim", raAll);
        o = parseFirst(root.toString());
        BoneTrack btr = o == null || o.rigAnim == null ? null : o.rigAnim.get(0);
        boolean keysOk = btr != null && btr.size() == 6;
        if (keysOk) {
            float[] ts = {0.5f, 1f, 5f, 6f, 7f, 8f};
            int[] es = {0, 1, 0, 0, 0, 0};
            for (int i = 0; i < 6; i++) {
                keysOk &= near(btr.keys.get(i).t, ts[i], 1e-4f) && btr.keys.get(i).ease == es[i];
            }
            // t=1 (SMOOTH) → t=5：t=3 时 u=0.5 → smooth 0.5 → (3,1,1.5)
            keysOk &= nearV(btr.sample(3f), 3f, 1f, 1.5f, 1e-3f);
            // t=5 (e 非法→线性) → t=6：t=5.5 → (5.5,0,0)
            keysOk &= nearV(btr.sample(5.5f), 5.5f, 0f, 0f, 1e-3f);
        }
        boolean raTracksOk = o != null && o.rigAnim != null && o.rigAnim.tracks.size() == 3
                && o.rigAnim.get(1) == null && o.rigAnim.get(2) == null;
        check("4 rigAnim 坏键容错：跳过非对象/t NaN/t<0/t>600/r 缺失或非有限；e 缺失或非法→0（线性）；乱序键按 t 排序；null/非数组元素→null 轨",
                raTracksOk && keysOk);

        // e 非法/缺省 → 线性（直接可观测）
        root = baseRoot(false);
        JSONArray linearKeys = new JSONArray();
        JSONObject k0 = new JSONObject();
        k0.put("t", 0.0);
        k0.put("r", vec(0.0, 0.0, 0.0));
        k0.put("e", 9);
        JSONObject k1 = new JSONObject();
        k1.put("t", 2.0);
        k1.put("r", vec(10.0, 0.0, 0.0));
        linearKeys.put(k0);
        linearKeys.put(k1);
        JSONArray la = new JSONArray();
        la.put(linearKeys);
        obj0(root).put("rigAnim", la);
        o = parseFirst(root.toString());
        check("4 e 非法（9）或缺省按线性：[0,2] 段 t=0.5 → (2.5,0,0)（若按 SMOOTH 会是 1.5625）；两键 ease 均存 0",
                o != null && o.rigAnim != null && o.rigAnim.get(0) != null
                        && o.rigAnim.get(0).size() == 2
                        && o.rigAnim.get(0).keys.get(0).ease == AnimTrack.EASE_LINEAR
                        && o.rigAnim.get(0).keys.get(1).ease == AnimTrack.EASE_LINEAR
                        && nearV(o.rigAnim.sample(0, 0.5f), 2.5f, 0f, 0f, 1e-3f));

        // 所有轨道都没有合法键 → null
        root = baseRoot(true);
        JSONArray onlyBadKeys = new JSONArray();
        onlyBadKeys.put(key(-1.0, 1.0, 1.0, 1.0, 0));
        JSONObject badR2 = new JSONObject();
        badR2.put("t", 1.0);
        badR2.put("r", new JSONArray().put(1.0).put(2.0));
        onlyBadKeys.put(badR2);
        JSONArray badOnly = new JSONArray();
        badOnly.put(onlyBadKeys);
        obj0(root).put("rigAnim", badOnly);
        o = parseFirst(root.toString());
        check("4 rigAnim 所有轨道都没有合法键：视为无骨骼动画（rigAnim=null），rig 仍在",
                o != null && o.rig != null && o.rigAnim == null);

        // 坏 mesh 导致 mesh 读不出 → rig 也被忽略
        root = baseRoot(true);
        obj0(root).getJSONObject("mesh").getJSONArray("tri").put(0, 99);
        o = parseFirst(root.toString());
        check("4 mesh 坏（索引越界 → mesh=null）：rig/rigAnim 一并忽略、不崩",
                o != null && o.mesh == null && o.rig == null && o.rigAnim == null && o.skinnedMesh == null);
    }

    /* ------------------------------------------------------------ 第 5 组 */

    private static void testObjectCopy() {
        MeshData mesh = triMesh();
        SceneObject o = new SceneObject(11, "带骨架", SceneObject.TYPE_CUSTOM);
        o.mesh = mesh;
        o.meshVersion = 1;
        o.position = new Vec3(0.5f, 0.25f, -1f);
        o.rig = Skeleton.chain(mesh, 3);
        o.rig.bones.get(0).poseRot = new Vec3(0f, 25f, 0f);
        o.rig.bones.get(1).poseRot = new Vec3(10f, 0f, -5f);
        RigAnim ra = new RigAnim();
        putBone(ra, 0, 0f, 0f, 0f, 0f, AnimTrack.EASE_LINEAR);
        putBone(ra, 0, 2f, 0f, 30f, 0f, AnimTrack.EASE_SMOOTH);
        putBone(ra, 2, 1f, 5f, 0f, 0f, AnimTrack.EASE_STEP);
        o.rigAnim = ra;
        o.skinnedMesh = o.rig.deform(mesh);
        o.rigPoseVersion = 5;
        float[] origSkin = o.skinnedMesh.pos.clone();
        int origA0 = o.rig.boneA[0];
        int origB0 = o.rig.boneB[0];
        float origW0 = o.rig.weightA[0];

        SceneObject cp = o.copy();
        check("5 copy：rig 深拷贝（新 Skeleton/bones/Bone/Vec3；权重数组 clone；bound 一致；值一致）",
                cp.rig != null && cp.rig != o.rig && cp.rig.bones != o.rig.bones && cp.rig.bones.size() == 3
                        && cp.rig.bones.get(0) != o.rig.bones.get(0)
                        && cp.rig.bones.get(1) != o.rig.bones.get(1)
                        && cp.rig.bones.get(2) != o.rig.bones.get(2)
                        && cp.rig.bones.get(1).restPos != o.rig.bones.get(1).restPos
                        && cp.rig.bones.get(1).poseRot != o.rig.bones.get(1).poseRot
                        && nearV(cp.rig.bones.get(1).restPos, 0.15f, 1f, 0f, 1e-5f)
                        && nearV(cp.rig.bones.get(1).poseRot, 10f, 0f, -5f, 1e-5f)
                        && cp.rig.bones.get(1).parent == 0 && "bone1".equals(cp.rig.bones.get(1).name)
                        && cp.rig.boneA != o.rig.boneA && cp.rig.boneB != o.rig.boneB && cp.rig.weightA != o.rig.weightA
                        && Arrays.equals(cp.rig.boneA, o.rig.boneA)
                        && Arrays.equals(cp.rig.boneB, o.rig.boneB)
                        && Arrays.equals(cp.rig.weightA, o.rig.weightA)
                        && cp.rig.boundVertexCount == o.rig.boundVertexCount);
        check("5 copy：rigAnim 深拷贝（新 RigAnim/tracks/BoneTrack/Key/Vec3；值一致；null 轨保留）",
                cp.rigAnim != null && cp.rigAnim != o.rigAnim && cp.rigAnim.tracks != o.rigAnim.tracks
                        && cp.rigAnim.tracks.size() == 3
                        && cp.rigAnim.get(0) != o.rigAnim.get(0) && cp.rigAnim.get(0).size() == 2
                        && cp.rigAnim.get(0).keys.get(0) != o.rigAnim.get(0).keys.get(0)
                        && cp.rigAnim.get(0).keys.get(1).rot != o.rigAnim.get(0).keys.get(1).rot
                        && nearV(cp.rigAnim.get(0).keys.get(1).rot, 0f, 30f, 0f, 1e-5f)
                        && cp.rigAnim.get(0).keys.get(1).ease == AnimTrack.EASE_SMOOTH
                        && cp.rigAnim.get(1) == null && cp.rigAnim.get(2) != null
                        && cp.rigAnim.get(2) != o.rigAnim.get(2));
        check("5 copy：skinnedMesh 按副本骨架重算（新对象、rigPoseVersion=1、与副本 deform 逐值一致、与原蒙皮一致）",
                cp.skinnedMesh != null && cp.skinnedMesh != o.skinnedMesh && cp.skinnedMesh != mesh
                        && cp.rigPoseVersion == 1 && cp.skinnedMesh.vertexCount() == 3
                        && maxDiff(cp.skinnedMesh.pos, cp.rig.deform(cp.mesh).pos) == 0f
                        && maxDiff(cp.skinnedMesh.pos, origSkin) < 1e-6f
                        && maxDiff(o.skinnedMesh.pos, origSkin) == 0f);

        // 改副本 → 不影响原对象
        cp.rig.bones.get(0).poseRot = new Vec3(0f, 90f, 0f);
        cp.rig.bones.get(1).restPos = new Vec3(9f, 9f, 9f);
        cp.rig.boneA[0] = 2;
        cp.rig.boneB[0] = 1;
        cp.rig.weightA[0] = 0.25f;
        cp.rigAnim.putKey(0, 3f, new Vec3(0f, 0f, 45f), AnimTrack.EASE_LINEAR);
        cp.rigAnim.get(0).keys.get(0).rot = new Vec3(7f, 7f, 7f);
        cp.rigAnim.removeKey(2, 1f);
        check("5 改副本骨架/姿态/权重/轨道：原对象完全不受影响",
                nearV(o.rig.bones.get(0).poseRot, 0f, 25f, 0f, 0f)
                        && nearV(o.rig.bones.get(1).restPos, 0.15f, 1f, 0f, 0f)
                        && o.rig.boneA[0] == origA0 && o.rig.boneB[0] == origB0 && o.rig.weightA[0] == origW0
                        && o.rigAnim.get(0).size() == 2
                        && nearV(o.rigAnim.get(0).keys.get(0).rot, 0f, 0f, 0f, 0f)
                        && o.rigAnim.get(2) != null && o.rigAnim.get(2).size() == 1);

        // 反向：改原对象不影响副本
        o.rig.bones.get(0).poseRot = new Vec3(0f, -30f, 0f);
        o.rigAnim.putKey(0, 5f, new Vec3(0f, 0f, 0f), AnimTrack.EASE_LINEAR);
        o.mesh = triMesh();
        check("5 改原对象（姿态/轨道/网格）不影响副本：副本姿态/轨道/蒙皮保持 copy 时状态",
                nearV(cp.rig.bones.get(0).poseRot, 0f, 90f, 0f, 0f)
                        && cp.rigAnim.get(0).size() == 3
                        && nearV(cp.rigAnim.get(0).keys.get(0).rot, 7f, 7f, 7f, 0f)
                        && cp.skinnedMesh != null && cp.rigPoseVersion == 1);

        // 有 rig 但 mesh=null
        SceneObject noMesh = new SceneObject(12, "无网格", SceneObject.TYPE_CUBE);
        noMesh.rig = Skeleton.chain(triMesh(), 2);
        noMesh.rigAnim = new RigAnim();
        putBone(noMesh.rigAnim, 0, 0f, 1f, 2f, 3f, 0);
        SceneObject nmCp = noMesh.copy();
        check("5 copy（有 rig 但 mesh=null）：rig/rigAnim 照拷；skinnedMesh=null、rigPoseVersion=0",
                nmCp.rig != null && nmCp.rig != noMesh.rig
                        && nmCp.rigAnim != null && nmCp.rigAnim != noMesh.rigAnim
                        && nmCp.mesh == null && nmCp.skinnedMesh == null && nmCp.rigPoseVersion == 0);

        // 无 rig（即使原对象残留瞬态值）
        SceneObject plain = new SceneObject(13, "无骨架", SceneObject.TYPE_CUSTOM);
        plain.mesh = triMesh();
        plain.skinnedMesh = plain.mesh;
        plain.rigPoseVersion = 3;
        SceneObject plainCp = plain.copy();
        check("5 无骨架物体 copy：rig/rigAnim/skinnedMesh=null、rigPoseVersion=0（不复制残留瞬态值）",
                plainCp.rig == null && plainCp.rigAnim == null && plainCp.skinnedMesh == null
                        && plainCp.rigPoseVersion == 0 && plainCp.mesh == plain.mesh);

        // 只有 rigAnim 没有 rig
        SceneObject onlyAnim = new SceneObject(14, "只有轨道", SceneObject.TYPE_CUBE);
        onlyAnim.rigAnim = new RigAnim();
        putBone(onlyAnim.rigAnim, 0, 0f, 1f, 2f, 3f, 0);
        SceneObject oaCp = onlyAnim.copy();
        check("5 只有 rigAnim 没有 rig 的对象 copy：rigAnim 深拷贝、rig=null、skinnedMesh=null、rigPoseVersion=0",
                oaCp.rig == null && oaCp.rigAnim != null && oaCp.rigAnim != onlyAnim.rigAnim
                        && oaCp.rigAnim.get(0) != null && oaCp.rigAnim.get(0).size() == 1
                        && oaCp.skinnedMesh == null && oaCp.rigPoseVersion == 0);

        // 绑定姿态物体 copy
        MeshData m2 = triMesh();
        SceneObject restObj = new SceneObject(15, "绑定姿态", SceneObject.TYPE_CUSTOM);
        restObj.mesh = m2;
        restObj.rig = Skeleton.chain(m2, 3);
        SceneObject restCp = restObj.copy();
        check("5 绑定姿态物体 copy：skinnedMesh 非空且等于原网格位置（<1e-4）、rigPoseVersion=1",
                restCp.skinnedMesh != null && restCp.rigPoseVersion == 1
                        && restCp.skinnedMesh.vertexCount() == 3
                        && maxDiff(restCp.skinnedMesh.pos, m2.pos) < 1e-4f);
    }

    /* ------------------------------------------------------------ 第 6 组 */

    private static void testAabbFollowsSkin() {
        MeshData capMesh = PrimitiveData.capsule(0.26f, 1.7f, 14);
        SceneObject o = new SceneObject(7, "胶囊", SceneObject.TYPE_CUSTOM);
        o.mesh = capMesh;
        o.meshVersion = 1;
        o.position = new Vec3(0f, 0f, 0f);
        o.rig = Skeleton.chain(capMesh, 3);

        float[] rest = o.aabb();
        check("6 skinnedMesh=null 时 aabb 用 rest mesh：x∈[-0.26,0.26]、y∈[0,2.22]",
                near(rest[0], -0.26f, 2e-3f) && near(rest[3], 0.26f, 2e-3f)
                        && near(rest[1], 0f, 1e-4f) && near(rest[4], 2.22f, 2e-3f));

        // 根骨绕 Z 转 90°（绕根关节 (0,0,0)）→ 胶囊倒向 -X
        o.rig.bones.get(0).poseRot = new Vec3(0f, 0f, 90f);
        o.skinnedMesh = o.rig.deform(o.mesh);
        o.rigPoseVersion++;
        float[] bent = o.aabb();
        check("6 姿态变化后 aabb 跟随蒙皮：根骨绕 Z 转 90° → x∈[-2.22,0]、y∈[-0.26,0.26]（与 rest 明显不同）",
                near(bent[0], -2.22f, 3e-3f) && near(bent[3], 0f, 3e-3f)
                        && near(bent[1], -0.26f, 2e-3f) && near(bent[4], 0.26f, 2e-3f)
                        && bent[0] < rest[0] - 1f && bent[4] < rest[4] - 1f);

        // 平移物体：世界 AABB = 蒙皮局部 AABB + position
        o.position = new Vec3(1f, 0.5f, -2f);
        float[] moved = o.aabb();
        check("6 aabb 含物体世界变换：position=(1,0.5,-2) → x∈[-1.22,1]、y∈[0.24,0.76]、z≈-2±0.254",
                near(moved[0], -1.22f, 3e-3f) && near(moved[3], 1f, 3e-3f)
                        && near(moved[1], 0.24f, 3e-3f) && near(moved[4], 0.76f, 3e-3f)
                        && near(moved[2], -2f - 0.254f, 3e-3f) && near(moved[5], -2f + 0.254f, 3e-3f));

        // skinnedMesh 为空（0 顶点）→ 回退 rest mesh
        o.position = new Vec3(0f, 0f, 0f);
        o.skinnedMesh = MeshData.empty();
        float[] fallback = o.aabb();
        check("6 skinnedMesh 顶点数为 0 时回退 rest mesh（与初始 rest aabb 一致）",
                near(fallback[0], rest[0], 1e-4f) && near(fallback[3], rest[3], 1e-4f)
                        && near(fallback[4], rest[4], 1e-4f) && near(fallback[1], rest[1], 1e-4f));

        // rig=null 但残留 skinnedMesh → 回退 rest mesh
        o.skinnedMesh = capMesh;
        o.rig = null;
        float[] noRig = o.aabb();
        check("6 rig=null（即使 skinnedMesh 非空）→ 回退 rest mesh",
                near(noRig[0], rest[0], 1e-4f) && near(noRig[3], rest[3], 1e-4f)
                        && near(noRig[4], rest[4], 1e-4f));
    }

    /* ------------------------------------------------------------ 第 7 组 */

    private static void testHistoryIntegration() {
        SceneModel m = new SceneModel();
        boolean loaded = m.fromJson(RigExamples.build());
        SceneObject caps = loaded ? m.byId(RigExamples.RIG_OBJECT_ID) : null;
        if (caps == null || caps.rig == null || caps.rigAnim == null) {
            check("7 加载骨架示例（含骨架/轨道）", false);
            return;
        }
        AnimHistory h = new AnimHistory();
        h.record(m);

        // 改根骨 t=1 的 z 10→30，并加一个键；时长改 6
        BoneTrack rootTrack = caps.rigAnim.get(0);
        rootTrack.keys.get(1).rot = new Vec3(0f, 0f, 30f);
        caps.rigAnim.putKey(0, 0.5f, new Vec3(0f, 0f, 5f), AnimTrack.EASE_SMOOTH);
        m.animDuration = 6f;
        check("7 改 rigAnim 后 undo：根骨恢复 5 键、t=1 z 恢复 10；时长恢复 4；相机轨恢复 3 键",
                h.undo(m) && caps.rigAnim != null && caps.rigAnim.get(0) != null
                        && caps.rigAnim.get(0).size() == 5
                        && near(caps.rigAnim.get(0).keys.get(1).t, 1f, 1e-4f)
                        && near(caps.rigAnim.get(0).keys.get(1).rot.z, 10f, 1e-3f)
                        && near(m.animDuration, 4f, 1e-4f)
                        && m.cameraAnim != null && m.cameraAnim.size() == 3);
        check("7 undo 不动 rig 本体（同一 Skeleton 引用、3 骨、权重合法）",
                caps.rig != null && caps.rig.bones.size() == 3 && caps.rig.boundVertexCount == 198
                        && weightsValid(caps.rig, 198));
        check("7 redo 恢复改动：根骨 6 键（插入 t=0.5 → 排序后 t=0/0.5/1/2/3/4）、t=0.5 z=5、t=1 z=30、时长 6",
                h.redo(m) && caps.rigAnim != null && caps.rigAnim.get(0) != null
                        && caps.rigAnim.get(0).size() == 6
                        && near(caps.rigAnim.get(0).keys.get(1).t, 0.5f, 1e-4f)
                        && near(caps.rigAnim.get(0).keys.get(1).rot.z, 5f, 1e-3f)
                        && near(caps.rigAnim.get(0).keys.get(2).t, 1f, 1e-4f)
                        && near(caps.rigAnim.get(0).keys.get(2).rot.z, 30f, 1e-3f)
                        && near(m.animDuration, 6f, 1e-4f));

        // 回到示例原状，模拟 EditorView.applyAnimAt(1)：采样骨骼轨道 → resetPose → deform → 刷新版本 → aabb 跟随
        h.undo(m);
        float[] restAabb = caps.aabb();
        int v0 = caps.rigPoseVersion;
        caps.rig.resetPose();
        for (int i = 0; i < caps.rig.bones.size(); i++) {
            Vec3 r = caps.rigAnim.sample(i, 1f);
            if (r != null) caps.rig.bones.get(i).poseRot = r;
        }
        caps.skinnedMesh = caps.rig.deform(caps.mesh);
        caps.rigPoseVersion++;
        float[] posedAabb = caps.aabb();
        check("7 采样 t=1 姿态并蒙皮：骨0 (0,0,10)、骨1 (0,0,0)、骨2 (-14,0,-6)；skinnedMesh≠rest、rigPoseVersion++",
                nearV(caps.rig.bones.get(0).poseRot, 0f, 0f, 10f, 1e-3f)
                        && nearV(caps.rig.bones.get(1).poseRot, 0f, 0f, 0f, 1e-3f)
                        && nearV(caps.rig.bones.get(2).poseRot, -14f, 0f, -6f, 1e-3f)
                        && caps.skinnedMesh != null
                        && maxDiff(caps.skinnedMesh.pos, caps.mesh.pos) > 0.05f
                        && caps.rigPoseVersion == v0 + 1);
        check("7 蒙皮后 aabb 与 rest 不同（包围盒跟随形变，供剔除/阴影范围使用）",
                maxDiff(posedAabb, restAabb) > 0.05f);
    }

    /* ------------------------------------------------------------ 第 8 组 */

    private static void testOldProjectCompat() throws Exception {
        // 无骨架场景：toJson 不写 rig/rigAnim
        SceneModel old = new SceneModel();
        old.addCustom(triMesh());
        String oj = old.toJson();
        check("8 无骨架物体 toJson 不写 rig / rigAnim（旧格式不变）",
                !oj.contains("\"rig\"") && !oj.contains("\"rigAnim\""));
        SceneModel or = new SceneModel();
        check("8 无骨架场景可读", or.fromJson(oj));
        SceneObject oo = or.objects.isEmpty() ? null : or.objects.get(0);
        check("8 无骨架物体：rig=null、rigAnim=null、skinnedMesh=null、rigPoseVersion=0",
                oo != null && oo.rig == null && oo.rigAnim == null
                        && oo.skinnedMesh == null && oo.rigPoseVersion == 0);

        // v0.13 风格旧 JSON（无 rig/rigAnim 字段）
        String oldJson = "{\"version\":2,\"objects\":[{\"id\":1,\"name\":\"旧\",\"type\":4,"
                + "\"pos\":[0,0,0],\"rot\":[0,0,0],\"scale\":[1,1,1],\"color\":[1,1,1],\"mat\":0,"
                + "\"mesh\":{\"pos\":[0,0,0,1,0,0,0,1,0],\"tri\":[0,1,2]}}],"
                + "\"anim\":{\"duration\":5,\"fps\":30,\"loop\":true}}";
        SceneModel or2 = new SceneModel();
        check("8 v0.13 风格旧 JSON 照常读；rig/rigAnim/skinnedMesh=null、rigPoseVersion=0",
                or2.fromJson(oldJson) && or2.byId(1) != null && or2.byId(1).mesh != null
                        && or2.byId(1).rig == null && or2.byId(1).rigAnim == null
                        && or2.byId(1).skinnedMesh == null && or2.byId(1).rigPoseVersion == 0
                        && near(or2.animDuration, 5f, 1e-4f) && or2.animFps == 30 && or2.animLoop);

        // 只有 rigAnim 没有 rig：写入端不写；读取端忽略
        SceneModel onlyAnim = new SceneModel();
        SceneObject oa = onlyAnim.addCustom(triMesh());
        oa.rigAnim = new RigAnim();
        putBone(oa.rigAnim, 0, 0f, 1f, 2f, 3f, 0);
        String oaj = onlyAnim.toJson();
        check("8 只有 rigAnim 没有 rig：toJson 不写 rigAnim（无骨架的骨骼轨道无意义）",
                !oaj.contains("\"rigAnim\"") && !oaj.contains("\"rig\""));
        // 手工 JSON：有 rigAnim 无 rig → 忽略
        JSONObject root = baseRoot(false);
        JSONArray ra = new JSONArray();
        ra.put(new JSONArray().put(key(0.0, 1.0, 2.0, 3.0, 0)));
        obj0(root).remove("rig"); // 去掉 rig，只留 rigAnim
        obj0(root).put("rigAnim", ra);
        SceneObject hand = parseFirst(root.toString());
        check("8 JSON 只有 rigAnim 没有 rig：rigAnim 被忽略（=null），不崩",
                hand != null && hand.rig == null && hand.rigAnim == null && hand.skinnedMesh == null);
    }

    /* ------------------------------------------------------------ 测试工具 */

    private static void putBone(RigAnim ra, int bone, float t, float rx, float ry, float rz, int ease) {
        ra.putKey(bone, t, new Vec3(rx, ry, rz), ease);
    }

    private static MeshData triMesh() {
        float[] pos = { 0f, 0f, 0f, 0f, 2f, 0f, 0.3f, 1f, 0f };
        short[] tri = { 0, 1, 2 };
        float[] uv = { 0f, 0f, 1f, 0f, 0.5f, 1f };
        return new MeshData(pos, tri, uv);
    }

    /** 基础 rig JSON：3 顶点三角网格 + 3 骨链（沿 Y，x 中心 0.15）+ 合法权重；可选带 rigAnim。 */
    private static JSONObject baseRoot(boolean withAnim) throws Exception {
        SceneModel m = new SceneModel();
        MeshData mesh = triMesh();
        SceneObject o = m.addCustom(mesh);
        o.name = "测试";
        o.rig = Skeleton.chain(mesh, 3);
        if (withAnim) {
            RigAnim ra = new RigAnim();
            putBone(ra, 0, 0f, 0f, 0f, 0f, AnimTrack.EASE_LINEAR);
            putBone(ra, 0, 2f, 0f, 30f, 0f, AnimTrack.EASE_SMOOTH);
            putBone(ra, 2, 1f, 5f, 0f, 0f, AnimTrack.EASE_STEP);
            o.rigAnim = ra;
        }
        return new JSONObject(m.toJson());
    }

    private static JSONObject obj0(JSONObject root) throws Exception {
        return root.getJSONArray("objects").getJSONObject(0);
    }

    private static JSONObject rigOf(JSONObject root) throws Exception {
        return obj0(root).getJSONObject("rig");
    }

    private static SceneObject parseFirst(String json) {
        SceneModel m = new SceneModel();
        if (!m.fromJson(json)) return null;
        return m.objects.isEmpty() ? null : m.objects.get(0);
    }

    /** 读取后"保留 bones + 清空绑定"的完整期望：3 数组空、bound=0、骨架数正确、skinnedMesh=rest（静态姿态为 0 时）、version=1。 */
    private static boolean clearedBindings(SceneObject o, int boneCount) {
        return o != null && o.mesh != null && o.rig != null && o.rig.bones.size() == boneCount
                && o.rig.boneA != null && o.rig.boneA.length == 0
                && o.rig.boneB != null && o.rig.boneB.length == 0
                && o.rig.weightA != null && o.rig.weightA.length == 0
                && o.rig.boundVertexCount == 0
                && o.skinnedMesh != null && o.skinnedMesh.vertexCount() == o.mesh.vertexCount()
                && maxDiff(o.skinnedMesh.pos, o.mesh.pos) < 1e-6f
                && o.rigPoseVersion == 1;
    }

    /**
     * 权重不变量：a/b/w 长度 == vc、boundVertexCount == vc、a∈[0,bones)、
     * b==-1 或 (b∈[0,bones) 且 != a)、w 有限且∈(0,1]、b<0 ⇒ w==1、w+(1-w)==1。
     */
    private static boolean weightsValid(Skeleton rig, int vc) {
        if (rig == null || rig.boneA == null || rig.boneB == null || rig.weightA == null) return false;
        if (rig.boundVertexCount != vc || rig.boneA.length != vc || rig.boneB.length != vc || rig.weightA.length != vc) {
            return false;
        }
        int bn = rig.bones.size();
        for (int i = 0; i < vc; i++) {
            int a = rig.boneA[i];
            int b = rig.boneB[i];
            float w = rig.weightA[i];
            if (a < 0 || a >= bn) return false;
            if (Float.isNaN(w) || Float.isInfinite(w) || w <= 0f || w > 1f) return false;
            if (b == -1) {
                if (w != 1f) return false;
            } else {
                if (b < 0 || b >= bn || b == a) return false;
                if (Math.abs(w + (1f - w) - 1f) > 1e-6f) return false;
            }
        }
        return true;
    }

    private static JSONArray vec(double x, double y, double z) throws Exception {
        JSONArray a = new JSONArray();
        a.put(x);
        a.put(y);
        a.put(z);
        return a;
    }

    private static JSONArray intArray(int... vals) throws Exception {
        JSONArray a = new JSONArray();
        for (int i = 0; i < vals.length; i++) a.put(vals[i]);
        return a;
    }

    private static JSONArray doubleArray(double... vals) throws Exception {
        JSONArray a = new JSONArray();
        for (int i = 0; i < vals.length; i++) a.put(vals[i]);
        return a;
    }

    private static JSONObject key(double t, double rx, double ry, double rz, int e) throws Exception {
        JSONObject j = new JSONObject();
        j.put("t", t);
        j.put("r", vec(rx, ry, rz));
        j.put("e", e);
        return j;
    }

    private static JSONArray manyBones(int n) throws Exception {
        JSONArray arr = new JSONArray();
        for (int i = 0; i < n; i++) {
            JSONObject b = new JSONObject();
            b.put("n", "b" + i);
            b.put("p", i == 0 ? -1 : i - 1);
            b.put("r", vec(0.0, i * 0.05, 0.0));
            b.put("q", vec(0.0, 0.0, 0.0));
            arr.put(b);
        }
        return arr;
    }

    private static boolean near(float a, float b, float eps) {
        return Math.abs(a - b) <= eps;
    }

    private static boolean nearV(Vec3 v, float x, float y, float z, float eps) {
        return v != null && near(v.x, x, eps) && near(v.y, y, eps) && near(v.z, z, eps);
    }

    private static boolean sameV(Vec3 a, Vec3 b, float eps) {
        return a != null && b != null && near(a.x, b.x, eps) && near(a.y, b.y, eps) && near(a.z, b.z, eps);
    }

    private static boolean nearMat(Mat4 a, Mat4 b, float eps) {
        if (a == null || b == null) return false;
        for (int i = 0; i < 16; i++) {
            if (!(Math.abs(a.m[i] - b.m[i]) <= eps)) return false;
        }
        return true;
    }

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
