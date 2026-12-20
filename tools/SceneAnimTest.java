import cn.cyps.xyz3d.editor.AnimTrack;
import cn.cyps.xyz3d.editor.SceneModel;
import cn.cyps.xyz3d.editor.SceneObject;
import cn.cyps.xyz3d.engine.Vec3;

/** 场景 JSON 的动画字段往返 + 旧场景兼容（桌面 JVM，依赖 android-all 的 org.json）。 */
public final class SceneAnimTest {
    static int pass = 0, fail = 0;
    static void check(String what, boolean ok) {
        if (ok) { pass++; System.out.println("PASS  " + what); }
        else { fail++; System.out.println("FAIL  " + what); }
    }
    static boolean close(float a, float b) { return Math.abs(a - b) < 1e-3f; }

    public static void main(String[] args) {
        try { run(); } catch (Throwable t) { fail++; System.out.println("FAIL  exception " + t); t.printStackTrace(System.out); }
        System.out.println("合计: PASS " + pass + " / FAIL " + fail);
        if (fail > 0) System.exit(1);
    }

    static void run() {
        // 1) 有动画的场景往返
        SceneModel m = new SceneModel();
        m.buildDefaultScene();
        SceneObject cube = m.selected();
        cube.anim = new AnimTrack();
        cube.anim.putKey(0f, new Vec3(0.5f, 1f, 2f), new Vec3(0f, 0f, 0f), new Vec3(1f, 1f, 1f), AnimTrack.EASE_SMOOTH);
        cube.anim.putKey(2f, new Vec3(3f, 4f, 5f), new Vec3(10f, 20f, 30f), new Vec3(2f, 2f, 2f), AnimTrack.EASE_STEP);
        m.animDuration = 8f; m.animFps = 24; m.animLoop = false;
        // 顶层的旋转/缩放也单独变化，验证 p/r/s 分开存
        cube.rotation = new Vec3(15f, 25f, 35f);
        cube.scale = new Vec3(1.5f, 2.5f, 3.5f);
        String json = m.toJson();
        check("json 含 anim 根字段", json.contains("\"anim\":{"));
        SceneModel r = new SceneModel();
        check("旧场景/新场景都能 fromJson", r.fromJson(json));
        check("物体数一致", r.objects.size() == m.objects.size());
        SceneObject rc = r.byId(cube.id);
        check("找到物体", rc != null);
        check("基础位置往返", rc != null && close(rc.position.x, cube.position.x) && close(rc.position.y, cube.position.y) && close(rc.position.z, cube.position.z));
        check("基础旋转往返", rc != null && close(rc.rotation.x, 15f) && close(rc.rotation.y, 25f) && close(rc.rotation.z, 35f));
        check("基础缩放往返", rc != null && close(rc.scale.x, 1.5f) && close(rc.scale.y, 2.5f) && close(rc.scale.z, 3.5f));
        check("轨道存在", rc != null && rc.anim != null);
        check("关键帧数 2", rc != null && rc.anim != null && rc.anim.size() == 2);
        if (rc != null && rc.anim != null && rc.anim.size() == 2) {
            AnimTrack.Key k0 = rc.anim.keys.get(0);
            AnimTrack.Key k1 = rc.anim.keys.get(1);
            check("k0 时间/缓动", close(k0.t, 0f) && k0.ease == AnimTrack.EASE_SMOOTH);
            check("k1 时间/缓动", close(k1.t, 2f) && k1.ease == AnimTrack.EASE_STEP);
            check("k1 位置", close(k1.pos.x, 3f) && close(k1.pos.y, 4f) && close(k1.pos.z, 5f));
            check("k1 旋转", close(k1.rot.x, 10f) && close(k1.rot.y, 20f) && close(k1.rot.z, 30f));
            check("k1 缩放", close(k1.scale.x, 2f) && close(k1.scale.y, 2f) && close(k1.scale.z, 2f));
            Vec3[] mid = rc.anim.sample(1f);
            check("中点插值位置 x=1.75", mid != null && close(mid[0].x, 1.75f));
        }
        check("animDuration 往返", close(r.animDuration, 8f));
        check("animFps 往返", r.animFps == 24);
        check("animLoop 往返", r.animLoop == false);

        // 2) 没有动画的旧场景：默认值 + 无轨道
        SceneModel old = new SceneModel();
        old.add(SceneObject.TYPE_CUBE);
        String oldJson = old.toJson();
        check("新场景默认 5 秒/30fps/循环", close(old.animDuration, 5f) && old.animFps == 30 && old.animLoop);
        SceneModel r2 = new SceneModel();
        r2.animDuration = 9f; r2.animFps = 60; r2.animLoop = false;
        check("旧场景可读", r2.fromJson(oldJson));
        check("旧场景无轨道时默认值恢复", close(r2.animDuration, 5f) && r2.animFps == 30 && r2.animLoop);
        check("旧场景物体 anim 为 null", r2.objects.size() == 1 && r2.objects.get(0).anim == null);

        // 3) 坏 anim 数据容错：缺字段/非法 t/ease 跳过，不崩
        String bad = "{\"version\":2,\"objects\":[{\"id\":1,\"name\":\"x\",\"type\":0,\"pos\":[0,0,0],\"rot\":[0,0,0],\"scale\":[1,1,1],\"anim\":[{\"t\":-1,\"p\":[0,0,0],\"r\":[0,0,0],\"s\":[1,1,1],\"e\":0},{\"t\":1,\"p\":[1,0,0],\"r\":[0,0,0],\"s\":[1,1,1],\"e\":99},{\"t\":2,\"p\":[1,0]}]}],\"anim\":{\"duration\":-5,\"fps\":-1,\"loop\":false}}";
        SceneModel r3 = new SceneModel();
        check("坏 anim 场景仍可读", r3.fromJson(bad));
        check("非法时长/fps 回默认", close(r3.animDuration, 5f) && r3.animFps == 30 && r3.animLoop == false);
        check("只保留 1 个合法键（负 t 跳过、缺 s 跳过）", r3.objects.size() == 1 && r3.objects.get(0).anim != null && r3.objects.get(0).anim.size() == 1);
        if (r3.objects.size() == 1 && r3.objects.get(0).anim != null && r3.objects.get(0).anim.size() == 1) {
            AnimTrack.Key k = r3.objects.get(0).anim.keys.get(0);
            check("非法 ease 回缓动", k.ease == AnimTrack.EASE_SMOOTH);
            check("合法键位置保留", close(k.pos.x, 1f));
        }

        // 4) copy() 深拷贝动画
        SceneObject c = cube.copy();
        check("copy 带轨道", c.anim != null && c.anim.size() == 2);
        if (c.anim != null) { c.anim.putKey(5f, new Vec3(0, 0, 0), new Vec3(0, 0, 0), new Vec3(1, 1, 1), 0); }
        check("改副本不影响原轨道", cube.anim.size() == 2 && c.anim != null && c.anim.size() == 3);

        // 5) 选中 ID / nextId 不影响（简单确认）
        check("删除选中后再存 JSON 仍合法", r3.fromJson(r3.toJson()) && r3.objects.size() == 1);
    }
}
