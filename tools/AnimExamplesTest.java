import cn.cyps.xyz3d.editor.AnimExamples;
import cn.cyps.xyz3d.editor.AnimTrack;
import cn.cyps.xyz3d.editor.CameraTrack;
import cn.cyps.xyz3d.editor.SceneModel;
import cn.cyps.xyz3d.editor.SceneObject;
import cn.cyps.xyz3d.engine.Vec3;

/**
 * AnimExamples（动画示例工程）的测试：build() 出的 JSON 用 SceneModel.fromJson 回读
 * （桌面 JVM 依赖 android-all 的 org.json，编译/运行方式同 tools/SceneAnimTest.java），
 * 逐项核对物体、关键帧、相机轨道与全局动画设置。
 *
 * 为什么用回读而不是直接检查字符串：示例工程最终是喂给 SceneModel.fromJson 的，
 * 用户看到的动画完全由「JSON 往返后剩下的数据」决定；顺带还能验证「cam」相机轨道真的存得住。
 * 逐条打印 PASS/FAIL，末尾打合计，有失败 exit(1)。
 */
public final class AnimExamplesTest {

    private static final float TOL = 1e-3f;

    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · 动画示例测试 ==");
        try {
            run();
        } catch (Throwable t) {
            failed++;
            System.out.println("FAIL  未捕获异常: " + t);
            t.printStackTrace(System.out);
        }
        System.out.println();
        // 用"合计:"开头，避免 run_tests.sh 的 ^PASS 计数把汇总行也算成一条断言
        System.out.println("合计: PASS " + passed + " / FAIL " + failed);
        if (failed > 0) System.exit(1);
    }

    private static void run() {
        String json = AnimExamples.build();

        /* ---------------------------------------------------- 1. JSON 形态与回读 */
        check("build() 返回非空字符串", json != null && json.length() > 0);
        check("JSON 含 \"objects\" 字段", json != null && json.contains("\"objects\""));
        check("JSON 含 \"anim\" 字段", json != null && json.contains("\"anim\""));
        check("JSON 含 \"cam\" 字段（相机轨道）", json != null && json.contains("\"cam\""));

        SceneModel model = new SceneModel();
        check("fromJson 回读成功", json != null && model.fromJson(json));
        check("物体数 = 4", model.objects.size() == 4);

        SceneObject ground = find(model, "地面");
        SceneObject cube = find(model, "方块");
        SceneObject ball = find(model, "弹跳球");
        SceneObject cylinder = find(model, "圆柱");
        check("能找到「地面」", ground != null);
        check("能找到「方块」", cube != null);
        check("能找到「弹跳球」", ball != null);
        check("能找到「圆柱」", cylinder != null);

        check("地面类型 = PLANE", ground != null && ground.type == SceneObject.TYPE_PLANE);
        check("方块类型 = CUBE", cube != null && cube.type == SceneObject.TYPE_CUBE);
        check("弹跳球类型 = SPHERE", ball != null && ball.type == SceneObject.TYPE_SPHERE);
        check("圆柱类型 = CYLINDER", cylinder != null && cylinder.type == SceneObject.TYPE_CYLINDER);

        check("4 个物体 id 互不相同", ground != null && cube != null && ball != null && cylinder != null
                && ground.id != cube.id && ground.id != ball.id && ground.id != cylinder.id
                && cube.id != ball.id && cube.id != cylinder.id && ball.id != cylinder.id);

        check("方块颜色 = 荧光绿 #D8FF3E", cube != null && vecNear(cube.color, rgb(0xD8FF3E)));
        check("弹跳球颜色 = 青绿 #39C0B9", ball != null && vecNear(ball.color, rgb(0x39C0B9)));
        check("圆柱颜色 = 米白 #F3F0E8", cylinder != null && vecNear(cylinder.color, rgb(0xF3F0E8)));

        /* ---------------------------------------------------- 2. 地面 */
        check("地面材质 = 棋盘(1)", ground != null && ground.material == 1);
        check("地面 scale = 14", ground != null && vecNear(ground.scale, 14f, 1f, 14f));
        check("地面位置在原点", ground != null && vecNear(ground.position, 0f, 0f, 0f));
        check("地面没有动画轨道", ground != null && ground.anim == null);

        /* ---------------------------------------------------- 3. 方块：3 键起跳 + 自转 */
        check("方块基准位置 (0, 0.8, 0)", cube != null && vecNear(cube.position, 0f, 0.8f, 0f));
        check("方块轨道 3 键", cube != null && cube.anim != null && cube.anim.size() == 3);
        if (cube != null && cube.anim != null && cube.anim.size() == 3) {
            AnimTrack t = cube.anim;
            check("方块键时间 = 0 / 2 / 4",
                    close(t.keys.get(0).t, 0f) && close(t.keys.get(1).t, 2f) && close(t.keys.get(2).t, 4f));
            check("方块 3 键全是 EASE_SMOOTH",
                    t.keys.get(0).ease == AnimTrack.EASE_SMOOTH
                            && t.keys.get(1).ease == AnimTrack.EASE_SMOOTH
                            && t.keys.get(2).ease == AnimTrack.EASE_SMOOTH);
            AnimTrack.Key k0 = t.keys.get(0);
            AnimTrack.Key k1 = t.keys.get(1);
            AnimTrack.Key k2 = t.keys.get(2);
            check("方块 t=0 位置 (0, 0.8, 0)、旋转 0、缩放 1",
                    vecNear(k0.pos, 0f, 0.8f, 0f) && vecNear(k0.rot, 0f, 0f, 0f)
                            && vecNear(k0.scale, 1f, 1f, 1f));
            check("方块 t=2 位置 (0, 1.6, 0)、旋转 (0, 180, 0)、缩放 1",
                    vecNear(k1.pos, 0f, 1.6f, 0f) && vecNear(k1.rot, 0f, 180f, 0f)
                            && vecNear(k1.scale, 1f, 1f, 1f));
            check("方块 t=4 位置 (0, 0.8, 0)、旋转 (0, 360, 0)、缩放 1",
                    vecNear(k2.pos, 0f, 0.8f, 0f) && vecNear(k2.rot, 0f, 360f, 0f)
                            && vecNear(k2.scale, 1f, 1f, 1f));

            Vec3[] at2 = t.sample(2f);
            check("方块 t=2 采样 y ≈ 1.6、旋转 y ≈ 180",
                    at2 != null && close(at2[0].y, 1.6f) && close(at2[1].y, 180f));
            Vec3[] at1 = t.sample(1f);
            check("方块 t=1 缓动中点 y ≈ 1.2、旋转 y ≈ 90（确认不是线性插值）",
                    at1 != null && close(at1[0].y, 1.2f) && close(at1[1].y, 90f));
            Vec3[] at3 = t.sample(3f);
            check("方块 t=3 缓动中点 y ≈ 1.2、旋转 y ≈ 270",
                    at3 != null && close(at3[0].y, 1.2f) && close(at3[1].y, 270f));
        }

        /* ---------------------------------------------------- 4. 弹跳球：5 键上下弹 */
        check("弹跳球轨道 5 键", ball != null && ball.anim != null && ball.anim.size() == 5);
        if (ball != null && ball.anim != null && ball.anim.size() == 5) {
            AnimTrack t = ball.anim;
            check("弹跳球键时间 = 0 / 1 / 2 / 3 / 4",
                    close(t.keys.get(0).t, 0f) && close(t.keys.get(1).t, 1f)
                            && close(t.keys.get(2).t, 2f) && close(t.keys.get(3).t, 3f)
                            && close(t.keys.get(4).t, 4f));
            boolean smooth = true;
            boolean xzFixed = true;
            boolean scaleFixed = true;
            boolean yMatch = true;
            float[] expectY = { 1.4f, 0.6f, 1.4f, 0.6f, 1.4f };
            for (int i = 0; i < 5; i++) {
                AnimTrack.Key k = t.keys.get(i);
                if (k.ease != AnimTrack.EASE_SMOOTH) smooth = false;
                if (!close(k.pos.x, 1.8f) || !close(k.pos.z, 0.6f)) xzFixed = false;
                if (!close(k.pos.y, expectY[i])) yMatch = false;
                if (!vecNear(k.scale, 0.6f, 0.6f, 0.6f)) scaleFixed = false;
            }
            check("弹跳球 5 键全是 EASE_SMOOTH", smooth);
            check("弹跳球 5 键 x=1.8、z=0.6 固定不动", xzFixed);
            check("弹跳球 5 键 y 在 1.4 与 0.6 之间来回", yMatch);
            check("弹跳球 5 键缩放固定 0.6（半径 0.6，最低点贴地）", scaleFixed);

            Vec3[] at0 = t.sample(0f);
            Vec3[] at1 = t.sample(1f);
            Vec3[] at2 = t.sample(2f);
            check("弹跳球 t=0 y ≈ 1.4", at0 != null && close(at0[0].y, 1.4f));
            check("弹跳球 t=1 y ≈ 0.6", at1 != null && close(at1[0].y, 0.6f));
            check("弹跳球 t=2 y ≈ 1.4", at2 != null && close(at2[0].y, 1.4f));
            Vec3[] half = t.sample(0.5f);
            check("弹跳球 t=0.5 缓动中点 y ≈ 1.0", half != null && close(half[0].y, 1.0f));
        }
        check("弹跳球基准位置 (1.8, 1.4, 0.6)", ball != null && vecNear(ball.position, 1.8f, 1.4f, 0.6f));

        /* ---------------------------------------------------- 5. 圆柱：静止 */
        check("圆柱没有动画轨道（静态物体混在动画场景里）", cylinder != null && cylinder.anim == null);
        check("圆柱位置 (-1.8, 0.6, -0.5)", cylinder != null && vecNear(cylinder.position, -1.8f, 0.6f, -0.5f));

        /* ---------------------------------------------------- 6. 相机轨道：3 键环绕 */
        CameraTrack cam = model.cameraAnim;
        check("回读后相机轨道存在", cam != null);
        check("相机轨道 3 键", cam != null && cam.size() == 3);
        if (cam != null && cam.size() == 3) {
            CameraTrack.Key c0 = cam.keys.get(0);
            CameraTrack.Key c1 = cam.keys.get(1);
            CameraTrack.Key c2 = cam.keys.get(2);
            check("相机键时间 = 0 / 2 / 4",
                    close(c0.t, 0f) && close(c1.t, 2f) && close(c2.t, 4f));
            check("相机 3 键全是 EASE_SMOOTH",
                    c0.ease == AnimTrack.EASE_SMOOTH && c1.ease == AnimTrack.EASE_SMOOTH
                            && c2.ease == AnimTrack.EASE_SMOOTH);
            check("相机 t=0 yaw 0.7 / pitch 0.42 / distance 10.5 / target (0, 0.8, 0)",
                    close(c0.yaw, 0.7f) && close(c0.pitch, 0.42f) && close(c0.distance, 10.5f)
                            && vecNear(c0.target, 0f, 0.8f, 0f));
            check("相机 t=2 yaw 1.9 / pitch 0.46 / distance 10.0 / target (0, 1.0, 0)",
                    close(c1.yaw, 1.9f) && close(c1.pitch, 0.46f) && close(c1.distance, 10.0f)
                            && vecNear(c1.target, 0f, 1.0f, 0f));
            check("相机 t=4 yaw 3.1 / pitch 0.42 / distance 10.5 / target (0, 0.8, 0)",
                    close(c2.yaw, 3.1f) && close(c2.pitch, 0.42f) && close(c2.distance, 10.5f)
                            && vecNear(c2.target, 0f, 0.8f, 0f));

            float[] at2 = cam.sample(2f);
            check("相机 t=2 采样 yaw ≈ 1.9、target.y ≈ 1.0",
                    at2 != null && close(at2[0], 1.9f) && close(at2[4], 1.0f));
            check("相机 t=2 采样 target.x ≈ 0、target.z ≈ 0",
                    at2 != null && close(at2[3], 0f) && close(at2[5], 0f));
            float[] at0 = cam.sample(0f);
            check("相机 t=0 采样 yaw ≈ 0.7、distance ≈ 10.5、target.y ≈ 0.8",
                    at0 != null && close(at0[0], 0.7f) && close(at0[2], 10.5f) && close(at0[4], 0.8f));
            float[] at4 = cam.sample(4f);
            check("相机 t=4 采样 yaw ≈ 3.1（末键后夹取）",
                    at4 != null && close(at4[0], 3.1f));
            float[] at1 = cam.sample(1f);
            check("相机 t=1 缓动中点 yaw ≈ 1.3、distance ≈ 10.25、target.y ≈ 0.9",
                    at1 != null && close(at1[0], 1.3f) && close(at1[2], 10.25f) && close(at1[4], 0.9f));
        }

        /* ---------------------------------------------------- 7. 全局动画设置 */
        check("时长 = 4 秒", close(model.animDuration, 4f));
        check("帧率 = 30", model.animFps == 30);
        check("循环 = true", model.animLoop);

        /* ---------------------------------------------------- 8. 可重复构造 + 二次往返 */
        String jsonAgain = AnimExamples.build();
        check("再次 build() 的 JSON 与第一次相同（没有静态状态串数据）", json != null && json.equals(jsonAgain));
        SceneModel model2 = new SceneModel();
        check("再次 build() 仍能回读出 4 物体 + 3 相机键",
                jsonAgain != null && model2.fromJson(jsonAgain)
                        && model2.objects.size() == 4
                        && model2.cameraAnim != null && model2.cameraAnim.size() == 3);
        SceneModel model3 = new SceneModel();
        check("回读后再 toJson/fromJson 一次仍成功", model3.fromJson(model.toJson()));
        check("二次往返后相机轨道仍是 3 键、方块仍是 3 键、球仍是 5 键",
                model3.cameraAnim != null && model3.cameraAnim.size() == 3
                        && find(model3, "方块") != null && find(model3, "方块").anim != null
                        && find(model3, "方块").anim.size() == 3
                        && find(model3, "弹跳球") != null && find(model3, "弹跳球").anim != null
                        && find(model3, "弹跳球").anim.size() == 5);
    }

    /* ------------------------------------------------------------ 小工具 */

    private static SceneObject find(SceneModel m, String name) {
        for (int i = 0; i < m.objects.size(); i++) {
            SceneObject o = m.objects.get(i);
            if (o != null && name.equals(o.name)) return o;
        }
        return null;
    }

    private static Vec3 rgb(int rgb) {
        return SceneModel.rgbToVec(rgb);
    }

    private static boolean close(float a, float b) {
        return Math.abs(a - b) <= TOL;
    }

    private static boolean vecNear(Vec3 v, float x, float y, float z) {
        return v != null && close(v.x, x) && close(v.y, y) && close(v.z, z);
    }

    private static boolean vecNear(Vec3 v, Vec3 expected) {
        return expected != null && vecNear(v, expected.x, expected.y, expected.z);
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
}
