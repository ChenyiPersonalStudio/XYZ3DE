package cn.cyps.xyz3d.editor;

import cn.cyps.xyz3d.engine.Vec3;

/**
 * 内置「动画示例」工程：打开就能在动画模式里播放的一段 4 秒循环动画。
 *
 * 场景构成（V0.12 契约任务 4）：
 *  - 地面：棋盘材质、放大 14 倍，给弹跳一个参照；
 *  - 方块：原地起跳并绕 Y 轴转一整圈（t=0 低位 → t=2 高位 180 度 → t=4 回到低位 360 度）；
 *  - 弹跳球：在 y=1.4 与 y=0.6 之间来回弹，x/z 固定；
 *  - 圆柱：静止不动，证明静态物体也能和动画混在同一个场景里；
 *  - 相机轨道：yaw 从 0.7 绕到 3.1（半圈），中途略推近并把注视点抬高，形成环绕运镜。
 *
 * 为什么返回 JSON 而不是直接造 SceneModel：上层入口（EditorActivity 的「动画示例」）走统一的
 * 「读 JSON 进场景」链路，和打开存档一模一样，示例与用户工程共用加载/选中/刷新逻辑。
 * 纯数据构造，不碰 GL、不 import android（JSON 序列化由 SceneModel.toJson 负责）。
 */
public final class AnimExamples {

    /** 示例时长（秒）：4 秒刚好装下「起跳落地 + 相机绕半圈」 */
    private static final float DURATION = 4f;

    /** 示例帧率：30fps 是手机动画的稳妥值，也方便以后导出 MP4 */
    private static final int FPS = 30;

    /** 站点色板：荧光绿 / 米白 / 青绿 / 深灰（和编辑器调色板一致） */
    private static final int COLOR_NEON = 0xD8FF3E;
    private static final int COLOR_CREAM = 0xF3F0E8;
    private static final int COLOR_TEAL = 0x39C0B9;
    private static final int COLOR_GROUND = 0x2A2A31;

    private AnimExamples() {}

    /**
     * 返回完整场景 JSON（SceneModel.toJson()）：地面 + 会转/会跳的方块 + 弹跳球 + 静止圆柱 +
     * 相机环绕轨道；4 秒 / 30fps / 循环。每次调用都新造一份，调用方拿到后随便用。
     */
    public static String build() {
        SceneModel model = new SceneModel();
        model.animDuration = DURATION;
        model.animFps = FPS;
        model.animLoop = true;

        // 1) 地面：和默认场景一样走棋盘材质，颜色压暗，别抢主体的荧光绿
        SceneObject ground = new SceneObject(1, "地面", SceneObject.TYPE_PLANE);
        ground.position = new Vec3(0f, 0f, 0f);
        ground.scale = new Vec3(14f, 1f, 14f);
        ground.color = SceneModel.rgbToVec(COLOR_GROUND);
        ground.material = 1;
        model.objects.add(ground);

        // 2) 方块：低位 0.8 → 高位 1.6 → 低位 0.8，同时绕 Y 轴转满一圈；缩放始终 1
        SceneObject cube = new SceneObject(2, "方块", SceneObject.TYPE_CUBE);
        cube.position = new Vec3(0f, 0.8f, 0f);
        cube.scale = new Vec3(1f, 1f, 1f);
        cube.color = SceneModel.rgbToVec(COLOR_NEON);
        AnimTrack cubeTrack = new AnimTrack();
        cubeTrack.putKey(0f, new Vec3(0f, 0.8f, 0f), new Vec3(0f, 0f, 0f),
                new Vec3(1f, 1f, 1f), AnimTrack.EASE_SMOOTH);
        cubeTrack.putKey(2f, new Vec3(0f, 1.6f, 0f), new Vec3(0f, 180f, 0f),
                new Vec3(1f, 1f, 1f), AnimTrack.EASE_SMOOTH);
        cubeTrack.putKey(4f, new Vec3(0f, 0.8f, 0f), new Vec3(0f, 360f, 0f),
                new Vec3(1f, 1f, 1f), AnimTrack.EASE_SMOOTH);
        cube.anim = cubeTrack;
        model.objects.add(cube);

        // 3) 弹跳球：y 在 1.4 与 0.6 之间来回弹（x=1.8、z=0.6 不动）。
        // 球的世界半径 = 0.5（原语半径）x 2（typeScale）x scale；这里 scale 取 0.6，
        // 于是最低点 y=0.6 时球底正好贴地，不会扎进地面里。
        SceneObject ball = new SceneObject(3, "弹跳球", SceneObject.TYPE_SPHERE);
        ball.position = new Vec3(1.8f, 1.4f, 0.6f);
        ball.scale = new Vec3(0.6f, 0.6f, 0.6f);
        ball.color = SceneModel.rgbToVec(COLOR_TEAL);
        float[] heights = { 1.4f, 0.6f, 1.4f, 0.6f, 1.4f };
        AnimTrack ballTrack = new AnimTrack();
        for (int i = 0; i < heights.length; i++) {
            ballTrack.putKey((float) i,
                    new Vec3(1.8f, heights[i], 0.6f),
                    new Vec3(0f, 0f, 0f),
                    new Vec3(0.6f, 0.6f, 0.6f),
                    AnimTrack.EASE_SMOOTH);
        }
        ball.anim = ballTrack;
        model.objects.add(ball);

        // 4) 圆柱：静止不动，没有 anim；位置和默认场景里的圆柱一致
        SceneObject cylinder = new SceneObject(4, "圆柱", SceneObject.TYPE_CYLINDER);
        cylinder.position = new Vec3(-1.8f, 0.6f, -0.5f);
        cylinder.scale = new Vec3(1f, 1f, 1f);
        cylinder.color = SceneModel.rgbToVec(COLOR_CREAM);
        model.objects.add(cylinder);

        // 5) 相机轨道：3 键环绕。yaw 0.7 → 1.9 → 3.1（绕半圈），
        // 中间略推近（10.5 → 10.0）并把注视点从 0.8 抬到 1.0，镜头跟着方块起跳
        CameraTrack cam = new CameraTrack();
        cam.putKey(0f, 0.7f, 0.42f, 10.5f, new Vec3(0f, 0.8f, 0f), AnimTrack.EASE_SMOOTH);
        cam.putKey(2f, 1.9f, 0.46f, 10.0f, new Vec3(0f, 1.0f, 0f), AnimTrack.EASE_SMOOTH);
        cam.putKey(4f, 3.1f, 0.42f, 10.5f, new Vec3(0f, 0.8f, 0f), AnimTrack.EASE_SMOOTH);
        model.cameraAnim = cam;

        return model.toJson();
    }
}
