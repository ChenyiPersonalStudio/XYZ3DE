package cn.cyps.xyz3d.editor;

import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;

/**
 * 内置「骨架示例」工程（v0.14）：一根绑了 3 节骨链、会像果冻/鞭子一样扭动的胶囊，4 秒无缝循环。
 *
 * 场景构成：
 *  - id=1 地面：棋盘材质、放大 14 倍（和默认场景 / 动画示例同一风格）；
 *  - id=2「胶囊」（RIG_OBJECT_ID）：PrimitiveData.capsule(0.26, 1.7, 14) → 198 顶点 / 392 三角形（1176 索引），
 *    局部 y ∈ [0, 2.22]（底面在 y=0），position.y=0 让底部贴地；荧光绿；Skeleton.chain(mesh, 3) 沿 Y
 *    等距 3 节（y = 0 / 1.11 / 2.22），自动绑定；3 条骨骼轨道（根骨左右摆 + 中段/尖端错相位前后摆，
 *    形成波浪/鞭梢）；无物体级 anim（整体不动，突出蒙皮形变）；
 *  - id=3「静止小球」：无骨架无动画的普通物体，作对照；奶白；
 *  - 相机轻环绕轨道（3 键闭合：yaw 0.62→0.92→0.62，轻微推近 + 注视点微抬），幅度小、不抢骨骼的戏。
 *
 * 为什么返回 JSON 而不是直接造 SceneModel：上层入口（EditorActivity 的「骨架示例」）走统一的
 * 「读 JSON 进场景」链路，和打开存档一模一样，示例与用户工程共用加载/选中/刷新逻辑；
 * 而 rig / rigAnim 的序列化与恢复（含读取后 deform 填充 skinnedMesh）正好被示例走一遍。
 * 纯数据构造，不碰 GL、不 import android（JSON 序列化由 SceneModel.toJson 负责）。
 */
public final class RigExamples {

    /** 示例里被绑定的胶囊物体 id：Activity 用它来选中物体并切到骨骼轨道 */
    public static final int RIG_OBJECT_ID = 2;

    /** 示例时长（秒）：4 秒闭合循环（t=0 与 t=4 的骨骼姿态 / 相机参数完全相同，循环无跳变） */
    private static final float DURATION = 4f;
    /** 示例帧率：与动画示例一致 */
    private static final int FPS = 30;

    /** 胶囊几何：半径 0.26、圆柱段高 1.7、绕轴 14 段 → 总高 1.7 + 2*0.26 = 2.22 */
    private static final float CAPSULE_RADIUS = 0.26f;
    private static final float CAPSULE_HEIGHT = 1.7f;
    private static final int CAPSULE_SEG = 14;
    /** 骨链节数（根在底部 y=0，中段 y=1.11，尖端 y=2.22） */
    private static final int BONE_COUNT = 3;

    /** 站点色板：荧光绿 / 米白 / 深灰（和编辑器调色板、动画示例一致） */
    private static final int COLOR_NEON = 0xD8FF3E;
    private static final int COLOR_CREAM = 0xF3F0E8;
    private static final int COLOR_GROUND = 0x2A2A31;

    private RigExamples() {}

    /**
     * 返回完整场景 JSON（SceneModel.toJson()）：地面 + 3 节骨链的扭动胶囊 + 静止小球 + 轻环绕相机；
     * 4 秒 / 30fps / 循环。每次调用都新造一份，调用方拿到后随便用。
     */
    public static String build() {
        SceneModel model = new SceneModel();
        model.animDuration = DURATION;
        model.animFps = FPS;
        model.animLoop = true;

        // 1) 地面：棋盘材质、放大 14 倍，颜色压暗，别抢主体的荧光绿
        SceneObject ground = new SceneObject(1, "地面", SceneObject.TYPE_PLANE);
        ground.position = new Vec3(0f, 0f, 0f);
        ground.scale = new Vec3(14f, 1f, 14f);
        ground.color = SceneModel.rgbToVec(COLOR_GROUND);
        ground.material = 1;
        model.objects.add(ground);

        // 2) 主角胶囊：底面在局部 y=0，position.y=0 → 底部贴地。
        //    Skeleton.chain 沿最长轴 Y 生成 3 节等距骨链：根 (0,0,0)、中段 (0,1.11,0)、尖端 (0,2.22,0)。
        MeshData capMesh = PrimitiveData.capsule(CAPSULE_RADIUS, CAPSULE_HEIGHT, CAPSULE_SEG);
        SceneObject capsule = new SceneObject(RIG_OBJECT_ID, "胶囊", SceneObject.TYPE_CUSTOM);
        capsule.mesh = capMesh;
        capsule.meshVersion = 1;
        capsule.position = new Vec3(0f, 0f, 0f);
        capsule.scale = new Vec3(1f, 1f, 1f);
        capsule.color = SceneModel.rgbToVec(COLOR_NEON);
        capsule.rig = Skeleton.chain(capMesh, BONE_COUNT);
        capsule.rigAnim = buildRigAnim();
        model.objects.add(capsule);

        // 3) 静止小球：无骨架、无动画，作为对照（和会扭的胶囊同框，证明普通物体零影响）
        //    球原语半径 0.5 × typeScale 2 × scale 0.6 = 世界半径 0.6 → position.y=0.6 时底部贴地
        SceneObject ball = new SceneObject(3, "静止小球", SceneObject.TYPE_SPHERE);
        ball.position = new Vec3(1.7f, 0.6f, 0.5f);
        ball.scale = new Vec3(0.6f, 0.6f, 0.6f);
        ball.color = SceneModel.rgbToVec(COLOR_CREAM);
        model.objects.add(ball);

        // 4) 相机轻环绕：4 秒闭合（t=0 与 t=4 同参数）；幅度小，不抢骨骼扭动的戏
        CameraTrack cam = new CameraTrack();
        cam.putKey(0f, 0.62f, 0.34f, 9.8f, new Vec3(0f, 1.15f, 0f), AnimTrack.EASE_SMOOTH);
        cam.putKey(2f, 0.92f, 0.38f, 9.2f, new Vec3(0f, 1.20f, 0f), AnimTrack.EASE_SMOOTH);
        cam.putKey(4f, 0.62f, 0.34f, 9.8f, new Vec3(0f, 1.15f, 0f), AnimTrack.EASE_SMOOTH);
        model.cameraAnim = cam;

        return model.toJson();
    }

    /**
     * 3 条骨骼轨道（每骨 5 键，t=0/1/2/3/4，EASE_SMOOTH；t=0 与 t=4 值相同 → 4 秒无缝循环）：
     *  - 根骨（bone 0，y=0）：绕 Z 左右摆 0 → +10 → 0 → -10 → 0（sway）；
     *  - 中段（bone 1，y=1.11）：绕 X 前后点头 +8 → 0 → -8 → 0 → +8（相位比根骨错开 1 秒）；
     *  - 尖端（bone 2，y=2.22）：绕 X 反相放大 0 → -14 → 0 → +14 → 0，并叠一点绕 Z 反相 -6/+6，
     *    配合父骨继承形成鞭梢/波浪。
     */
    private static RigAnim buildRigAnim() {
        RigAnim anim = new RigAnim();

        // 根骨：左右摆（绕 Z）
        anim.putKey(0, 0f, new Vec3(0f, 0f, 0f), AnimTrack.EASE_SMOOTH);
        anim.putKey(0, 1f, new Vec3(0f, 0f, 10f), AnimTrack.EASE_SMOOTH);
        anim.putKey(0, 2f, new Vec3(0f, 0f, 0f), AnimTrack.EASE_SMOOTH);
        anim.putKey(0, 3f, new Vec3(0f, 0f, -10f), AnimTrack.EASE_SMOOTH);
        anim.putKey(0, 4f, new Vec3(0f, 0f, 0f), AnimTrack.EASE_SMOOTH);

        // 中段：前后点头（绕 X），相位错开 1 秒
        anim.putKey(1, 0f, new Vec3(8f, 0f, 0f), AnimTrack.EASE_SMOOTH);
        anim.putKey(1, 1f, new Vec3(0f, 0f, 0f), AnimTrack.EASE_SMOOTH);
        anim.putKey(1, 2f, new Vec3(-8f, 0f, 0f), AnimTrack.EASE_SMOOTH);
        anim.putKey(1, 3f, new Vec3(0f, 0f, 0f), AnimTrack.EASE_SMOOTH);
        anim.putKey(1, 4f, new Vec3(8f, 0f, 0f), AnimTrack.EASE_SMOOTH);

        // 尖端：反相、加大摆幅（绕 X 反相 + 绕 Z 反相，形成鞭梢）
        anim.putKey(2, 0f, new Vec3(0f, 0f, 0f), AnimTrack.EASE_SMOOTH);
        anim.putKey(2, 1f, new Vec3(-14f, 0f, -6f), AnimTrack.EASE_SMOOTH);
        anim.putKey(2, 2f, new Vec3(0f, 0f, 0f), AnimTrack.EASE_SMOOTH);
        anim.putKey(2, 3f, new Vec3(14f, 0f, 6f), AnimTrack.EASE_SMOOTH);
        anim.putKey(2, 4f, new Vec3(0f, 0f, 0f), AnimTrack.EASE_SMOOTH);

        return anim;
    }
}
