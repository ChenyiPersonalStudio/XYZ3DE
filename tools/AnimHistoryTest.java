import cn.cyps.xyz3d.editor.AnimHistory;
import cn.cyps.xyz3d.editor.AnimTrack;
import cn.cyps.xyz3d.editor.BoneTrack;
import cn.cyps.xyz3d.editor.CameraTrack;
import cn.cyps.xyz3d.editor.RigAnim;
import cn.cyps.xyz3d.editor.SceneModel;
import cn.cyps.xyz3d.editor.SceneObject;
import cn.cyps.xyz3d.editor.Skeleton;
import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;

/**
 * AnimHistory 动画撤销/重做（v0.13）的纯 JVM 测试。
 *
 * 覆盖：record/undo/redo 往返、上限裁剪（默认 30 + 自定义 + 非法 limit）、record 清空重做栈、
 * 物体按 id 匹配（乱序/删除/新增物体）、快照后才加的轨道被撤销清掉、相机轨 null↔有 的恢复、
 * 空轨道按无轨道处理、时长/帧率/循环恢复、深拷贝隔离（共享 Key 对象会在这里暴露）、clear、null 容错。
 * v0.14 追加：rigAnim 纳入快照后的撤销/重做、快照后新加 rigAnim 清回 null、空 RigAnim 按无处理、
 * 按物体 id 匹配（删除/新增/乱序）、深拷贝原地改脏隔离、且不碰 rig 本体/skinnedMesh/rigPoseVersion。
 *
 * 说明：SceneModel 依赖 android-all 的 org.json / Color，跑测试时 classpath 要带 android-all.jar。
 * 运行：java -cp "$OUT:$DST/android-all.jar" AnimHistoryTest
 */
public final class AnimHistoryTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · anim-history 测试 ==");
        runGroup("初始状态与空栈", new Case() { public void run() { testEmpty(); } });
        runGroup("record / undo / redo 往返", new Case() { public void run() { testRecordUndoRedo(); } });
        runGroup("record 不改变 model", new Case() { public void run() { testRecordNoMutation(); } });
        runGroup("record 清空重做栈", new Case() { public void run() { testRecordClearsRedo(); } });
        runGroup("物体按 id 匹配", new Case() { public void run() { testObjectIdMatching(); } });
        runGroup("相机轨 null ↔ 有", new Case() { public void run() { testCameraTransitions(); } });
        runGroup("空轨道按无轨道处理", new Case() { public void run() { testEmptyTrackAsNull(); } });
        runGroup("深拷贝隔离", new Case() { public void run() { testDeepCopyIsolation(); } });
        runGroup("上限裁剪", new Case() { public void run() { testLimitTrimming(); } });
        runGroup("默认上限 30", new Case() { public void run() { testDefaultLimit30(); } });
        runGroup("clear 与 null 容错", new Case() { public void run() { testClearAndNull(); } });
        runGroup("rigAnim 撤销/重做（v0.14）", new Case() { public void run() { testRigAnimUndoRedo(); } });
        runGroup("rigAnim 深拷贝隔离 / id 匹配 / 不动 rig（v0.14）", new Case() { public void run() { testRigAnimIsolationAndIds(); } });

        System.out.println("----------------------------------------");
        System.out.println("合计: PASS " + passed + " / FAIL " + failed);
        if (failed > 0) {
            System.out.println("有失败用例，退出码 1");
            System.exit(1);
        }
        System.out.println("全部通过");
    }

    private interface Case {
        void run();
    }

    private static void runGroup(String name, Case c) {
        try {
            c.run();
        } catch (Throwable t) {
            failed++;
            System.out.println("  FAIL " + name + " 抛异常: " + t);
            t.printStackTrace(System.out);
        }
    }

    /* ---------------------------------------------------------------- 分组 */

    private static void testEmpty() {
        SceneModel m = baseModel();
        AnimHistory h = new AnimHistory();
        check("初始 canUndo=false canRedo=false",
                !h.canUndo() && !h.canRedo());
        check("初始计数 0 / 0", h.undoCount() == 0 && h.redoCount() == 0);
        check("空栈 undo / redo 返回 false 且不改动 model",
                !h.undo(m) && !h.redo(m)
                        && near(m.animDuration, 5f) && m.animFps == 30 && m.animLoop);
        check("空栈 undo 后仍不可 redo", !h.canRedo() && h.redoCount() == 0);
    }

    private static void testRecordUndoRedo() {
        SceneModel m = baseModel();
        m.animDuration = 5f;
        m.animFps = 30;
        m.animLoop = true;
        SceneObject a = m.byId(1);
        putObj(a, 0f, 1f, 2f, 3f, 10f, 20f, 30f, 1f, 1f, 1f, AnimTrack.EASE_SMOOTH);
        putObj(a, 2f, 4f, 5f, 6f, 0f, 0f, 0f, 2f, 2f, 2f, AnimTrack.EASE_LINEAR);
        putCam(m, 1f, 0.7f, 0.4f, 10f, 0f, 0.6f, 0f, AnimTrack.EASE_SMOOTH);
        m.selectedId = 2;

        AnimHistory h = new AnimHistory();
        h.record(m);
        check("record 后 canUndo=true canRedo=false 且计数 1 / 0",
                h.canUndo() && !h.canRedo() && h.undoCount() == 1 && h.redoCount() == 0);

        // 改动画数据：时长/帧率/循环、物体轨改值加键、原本没轨道的物体加轨道、相机轨改值加键
        m.animDuration = 8f;
        m.animFps = 24;
        m.animLoop = false;
        SceneObject b = m.byId(2);
        SceneObject c = m.byId(3);
        AnimTrack.Key a0 = a.anim.keys.get(0);
        a0.pos = new Vec3(9f, 9f, 9f);
        a0.ease = AnimTrack.EASE_STEP;
        putObj(a, 4f, 7f, 7f, 7f, 1f, 1f, 1f, 1f, 1f, 1f, AnimTrack.EASE_SMOOTH);
        putObj(b, 0.5f, 1f, 1f, 1f, 0f, 0f, 0f, 1f, 1f, 1f, AnimTrack.EASE_SMOOTH);
        putObj(c, 1.5f, 2f, 2f, 2f, 0f, 0f, 0f, 1f, 1f, 1f, AnimTrack.EASE_SMOOTH);
        putCam(m, 3f, 1.2f, 0.2f, 6f, 1f, 2f, 3f, AnimTrack.EASE_LINEAR);

        check("undo 返回 true", h.undo(m));
        check("undo 后 canUndo=false canRedo=true 计数 0 / 1",
                !h.canUndo() && h.canRedo() && h.undoCount() == 0 && h.redoCount() == 1);
        check("undo 恢复时长 5 / fps 30 / 循环 true",
                near(m.animDuration, 5f) && m.animFps == 30 && m.animLoop);
        check("undo 恢复物体 1 轨道：2 个键", a.anim != null && a.anim.size() == 2);
        if (a.anim != null && a.anim.size() == 2) {
            AnimTrack.Key k0 = a.anim.keys.get(0);
            AnimTrack.Key k1 = a.anim.keys.get(1);
            check("undo 恢复键 0：t=0 / 位置 1,2,3 / 缓动 SMOOTH",
                    near(k0.t, 0f) && near(k0.pos.x, 1f) && near(k0.pos.y, 2f) && near(k0.pos.z, 3f)
                            && k0.ease == AnimTrack.EASE_SMOOTH);
            check("undo 恢复键 1：t=2 / 位置 4,5,6 / 旋转 0,0,0 / 缩放 2,2,2 / 缓动 LINEAR",
                    near(k1.t, 2f) && near(k1.pos.x, 4f) && near(k1.pos.z, 6f)
                            && near(k1.rot.x, 0f) && near(k1.scale.x, 2f)
                            && k1.ease == AnimTrack.EASE_LINEAR);
        }
        check("undo 清掉快照后新加的物体 2 轨道（null）", b.anim == null);
        check("undo 清掉快照后新加的物体 3 轨道（null）", c.anim == null);
        check("undo 恢复相机轨：1 个键 t=1 / yaw=0.7 / dist=10 / target=(0,0.6,0)",
                m.cameraAnim != null && m.cameraAnim.size() == 1
                        && near(m.cameraAnim.keys.get(0).t, 1f)
                        && near(m.cameraAnim.keys.get(0).yaw, 0.7f)
                        && near(m.cameraAnim.keys.get(0).pitch, 0.4f)
                        && near(m.cameraAnim.keys.get(0).distance, 10f)
                        && near(m.cameraAnim.keys.get(0).target.x, 0f)
                        && near(m.cameraAnim.keys.get(0).target.y, 0.6f)
                        && near(m.cameraAnim.keys.get(0).target.z, 0f));
        check("undo 不动选中项 selectedId=2", m.selectedId == 2);

        check("redo 返回 true", h.redo(m));
        check("redo 后 canUndo=true canRedo=false 计数 1 / 0",
                h.canUndo() && !h.canRedo() && h.undoCount() == 1 && h.redoCount() == 0);
        check("redo 恢复时长 8 / fps 24 / 循环 false",
                near(m.animDuration, 8f) && m.animFps == 24 && !m.animLoop);
        check("redo 恢复物体 1 轨道：3 个键，键 0 位置 9,9,9 缓动 STEP",
                a.anim != null && a.anim.size() == 3
                        && near(a.anim.keys.get(0).pos.x, 9f) && near(a.anim.keys.get(0).pos.y, 9f)
                        && a.anim.keys.get(0).ease == AnimTrack.EASE_STEP);
        check("redo 恢复物体 2 / 3 的轨道",
                b.anim != null && b.anim.size() == 1 && c.anim != null && c.anim.size() == 1);
        check("redo 恢复相机轨：2 个键，t=3 yaw=1.2 target=(1,2,3)",
                m.cameraAnim != null && m.cameraAnim.size() == 2
                        && near(m.cameraAnim.keys.get(1).t, 3f)
                        && near(m.cameraAnim.keys.get(1).yaw, 1.2f)
                        && near(m.cameraAnim.keys.get(1).target.x, 1f)
                        && near(m.cameraAnim.keys.get(1).target.z, 3f));

        // 再撤销一次：验证 redo 没有污染撤销快照
        check("redo 后再 undo 仍恢复原值",
                h.undo(m) && near(m.animDuration, 5f) && a.anim != null && a.anim.size() == 2
                        && near(a.anim.keys.get(0).pos.x, 1f)
                        && near(a.anim.keys.get(0).ease, AnimTrack.EASE_SMOOTH)
                        && b.anim == null && c.anim == null
                        && m.cameraAnim != null && m.cameraAnim.size() == 1);

        // 无改动直接 record + undo + redo：状态保持不变
        AnimHistory h2 = new AnimHistory();
        h2.record(m);
        check("无改动 record→undo 返回 true 且状态不变",
                h2.undo(m) && near(m.animDuration, 5f) && a.anim != null && a.anim.size() == 2);
        check("无改动 undo→redo 返回 true 且状态不变",
                h2.redo(m) && near(m.animDuration, 5f) && a.anim != null && a.anim.size() == 2);
    }

    private static void testRecordNoMutation() {
        SceneModel m = baseModel();
        m.animDuration = 6.5f;
        m.animFps = 60;
        m.animLoop = false;
        SceneObject a = m.byId(1);
        putObj(a, 0f, 1f, 2f, 3f, 0f, 0f, 0f, 1f, 1f, 1f, AnimTrack.EASE_SMOOTH);
        putCam(m, 1f, 0.5f, 0.3f, 8f, 0f, 0.6f, 0f, AnimTrack.EASE_SMOOTH);
        AnimTrack trackRef = a.anim;
        CameraTrack camRef = m.cameraAnim;
        AnimTrack.Key keyRef = a.anim.keys.get(0);
        AnimHistory h = new AnimHistory();
        h.record(m);
        h.record(m);
        check("record 不改时长/帧率/循环",
                near(m.animDuration, 6.5f) && m.animFps == 60 && !m.animLoop);
        check("record 不替换轨道对象与 Key 对象",
                a.anim == trackRef && m.cameraAnim == camRef && a.anim.keys.get(0) == keyRef);
        check("两次 record 后 undoCount=2", h.undoCount() == 2);
        check("连续两次 undo 都成功",
                h.undo(m) && h.undo(m) && h.undoCount() == 0 && h.redoCount() == 2);
        check("连续 undo 后数据仍正确",
                near(m.animDuration, 6.5f) && a.anim != null && a.anim.size() == 1
                        && near(a.anim.keys.get(0).pos.x, 1f)
                        && m.cameraAnim != null && m.cameraAnim.size() == 1);
    }

    private static void testRecordClearsRedo() {
        SceneModel m = baseModel();
        m.animDuration = 5f;
        AnimHistory h = new AnimHistory();
        h.record(m);
        m.animDuration = 7f;
        check("undo 后可以 redo", h.undo(m) && h.canRedo() && h.redoCount() == 1 && near(m.animDuration, 5f));
        h.record(m);
        check("record 清空重做栈", !h.canRedo() && h.redoCount() == 0);
        check("被清空后 redo 返回 false 且不改 model",
                !h.redo(m) && near(m.animDuration, 5f));
        // 之前那次 undo 已经把撤销栈弹空；这次 record 只压入当前（dur=5）这一份
        check("record 清空重做后撤销栈保留当前快照：undoCount=1", h.undoCount() == 1);
        check("清空后 undo 仍可用", h.undo(m) && near(m.animDuration, 5f));
        check("清空后 undo 完不可再撤销", !h.canUndo() && !h.undo(m));
    }

    private static void testObjectIdMatching() {
        SceneModel m = baseModel();
        SceneObject a = m.byId(1);
        SceneObject b = m.byId(2);
        putObj(a, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 1f, 1f, AnimTrack.EASE_SMOOTH);
        putObj(b, 0f, 2f, 0f, 0f, 0f, 0f, 0f, 1f, 1f, 1f, AnimTrack.EASE_SMOOTH);
        AnimHistory h = new AnimHistory();
        h.record(m);

        // 快照之后：删掉物体 2、新增物体 9（不在快照里）、把列表顺序打乱、给物体 3 加轨道
        m.objects.remove(b);
        SceneObject extra = new SceneObject(9, "X", SceneObject.TYPE_CUBE);
        putObj(extra, 0f, 5f, 5f, 5f, 0f, 0f, 0f, 1f, 1f, 1f, AnimTrack.EASE_SMOOTH);
        m.objects.add(0, extra);
        SceneObject c = m.byId(3);
        putObj(c, 1f, 3f, 3f, 3f, 0f, 0f, 0f, 1f, 1f, 1f, AnimTrack.EASE_SMOOTH);
        // 乱序：extra, a, c；并把物体 1 的键改掉
        a.anim.keys.get(0).pos = new Vec3(9f, 0f, 0f);

        check("undo 成功（快照里已删除的物体 id 被忽略）", h.undo(m));
        check("按 id 恢复物体 1（不因列表顺序变化错位）",
                a.anim != null && a.anim.size() == 1 && near(a.anim.keys.get(0).pos.x, 1f));
        check("快照后新增的物体 9 不在快照里：轨道保持原样",
                extra.anim != null && extra.anim.size() == 1 && near(extra.anim.keys.get(0).pos.x, 5f));
        check("快照时没有轨道的物体 3：undo 清成 null", c.anim == null);
        check("已删除的物体 2 不在列表里也不崩", m.byId(2) == null);

        check("redo 成功", h.redo(m));
        check("redo 后物体 1 是改后的值", a.anim != null && near(a.anim.keys.get(0).pos.x, 9f));
        check("redo 后物体 3 轨道回来", c.anim != null && c.anim.size() == 1);
        check("redo 后物体 9 仍在且轨道未受影响",
                extra.anim != null && near(extra.anim.keys.get(0).pos.x, 5f));
    }

    private static void testCameraTransitions() {
        // 情况 A：快照时没有相机轨 → 之后新建 → undo 清回 null → redo 恢复
        SceneModel m = baseModel();
        m.cameraAnim = null;
        AnimHistory h = new AnimHistory();
        h.record(m);
        putCam(m, 1f, 0.8f, 0.5f, 12f, 0f, 1f, 0f, AnimTrack.EASE_SMOOTH);
        check("A: 新建相机轨后 undo 清成 null", h.undo(m) && m.cameraAnim == null);
        check("A: redo 恢复相机轨 1 键",
                h.redo(m) && m.cameraAnim != null && m.cameraAnim.size() == 1
                        && near(m.cameraAnim.keys.get(0).yaw, 0.8f)
                        && near(m.cameraAnim.keys.get(0).distance, 12f));

        // 情况 B：快照时有相机轨 → 之后置 null → undo 恢复 → redo 又变 null
        SceneModel m2 = baseModel();
        putCam(m2, 0f, 0.3f, 0.2f, 6f, 0f, 0.5f, 0f, AnimTrack.EASE_SMOOTH);
        putCam(m2, 2f, 0.9f, 0.5f, 14f, 1f, 0.5f, 2f, AnimTrack.EASE_STEP);
        AnimHistory h2 = new AnimHistory();
        h2.record(m2);
        m2.cameraAnim = null;
        check("B: 删除相机轨后 undo 恢复 2 个键与 target",
                h2.undo(m2) && m2.cameraAnim != null && m2.cameraAnim.size() == 2
                        && near(m2.cameraAnim.keys.get(0).yaw, 0.3f)
                        && near(m2.cameraAnim.keys.get(1).distance, 14f)
                        && near(m2.cameraAnim.keys.get(1).target.x, 1f)
                        && near(m2.cameraAnim.keys.get(1).target.z, 2f)
                        && m2.cameraAnim.keys.get(1).ease == AnimTrack.EASE_STEP);
        check("B: redo 又变回 null", h2.redo(m2) && m2.cameraAnim == null);
        check("B: 再 undo 仍能恢复（快照未被 redo 破坏）",
                h2.undo(m2) && m2.cameraAnim != null && m2.cameraAnim.size() == 2
                        && near(m2.cameraAnim.keys.get(0).yaw, 0.3f));
    }

    private static void testEmptyTrackAsNull() {
        SceneModel m = baseModel();
        SceneObject a = m.byId(1);
        a.anim = new AnimTrack();          // 空轨道 = 没有轨道
        m.cameraAnim = new CameraTrack();  // 空相机轨 = 没有相机动画
        AnimHistory h = new AnimHistory();
        h.record(m);
        putObj(a, 1f, 2f, 3f, 4f, 0f, 0f, 0f, 1f, 1f, 1f, AnimTrack.EASE_SMOOTH);
        putCam(m, 1f, 0.7f, 0.4f, 10f, 0f, 0.6f, 0f, AnimTrack.EASE_SMOOTH);
        check("空轨道快照：undo 后物体 anim 恢复为 null", h.undo(m) && a.anim == null);
        check("空相机轨快照：undo 后 cameraAnim 恢复为 null", m.cameraAnim == null);
        check("redo 把键恢复回来",
                h.redo(m) && a.anim != null && a.anim.size() == 1
                        && m.cameraAnim != null && m.cameraAnim.size() == 1);
    }

    private static void testDeepCopyIsolation() {
        SceneModel m = baseModel();
        SceneObject a = m.byId(1);
        Vec3 pos0 = new Vec3(1f, 2f, 3f);
        Vec3 target0 = new Vec3(0f, 0.6f, 0f);
        a.anim = new AnimTrack();
        a.anim.putKey(0f, pos0, new Vec3(0f, 0f, 0f), new Vec3(1f, 1f, 1f), AnimTrack.EASE_SMOOTH);
        m.cameraAnim = new CameraTrack();
        m.cameraAnim.putKey(0f, 0.7f, 0.4f, 10f, target0, AnimTrack.EASE_SMOOTH);
        AnimTrack oldTrack = a.anim;
        AnimTrack.Key oldKey = a.anim.keys.get(0);
        CameraTrack oldCam = m.cameraAnim;
        CameraTrack.Key oldCamKey = m.cameraAnim.keys.get(0);

        AnimHistory h = new AnimHistory();
        h.record(m);

        // 记下快照后直接改 model 里的 Key / Vec3 字段（不换对象）——如果快照共享对象就会被一起改脏
        oldKey.pos = new Vec3(7f, 7f, 7f);
        oldKey.ease = AnimTrack.EASE_STEP;
        oldCamKey.yaw = 9f;
        oldCamKey.target = new Vec3(5f, 5f, 5f);

        check("undo 恢复被原地改脏的键值与缓动",
                h.undo(m) && a.anim != null && a.anim.size() == 1
                        && near(a.anim.keys.get(0).pos.x, 1f)
                        && near(a.anim.keys.get(0).pos.y, 2f)
                        && near(a.anim.keys.get(0).pos.z, 3f)
                        && a.anim.keys.get(0).ease == AnimTrack.EASE_SMOOTH);
        check("undo 恢复被原地改脏的相机键与 target",
                m.cameraAnim != null && m.cameraAnim.size() == 1
                        && near(m.cameraAnim.keys.get(0).yaw, 0.7f)
                        && near(m.cameraAnim.keys.get(0).target.x, 0f)
                        && near(m.cameraAnim.keys.get(0).target.y, 0.6f)
                        && near(m.cameraAnim.keys.get(0).target.z, 0f));

        // 恢复回来的对象必须是新副本，不跟旧对象/快照共享
        AnimTrack.Key restoredKey = a.anim.keys.get(0);
        CameraTrack.Key restoredCamKey = m.cameraAnim.keys.get(0);
        check("undo 后轨道/Key/Vec3 都是新对象（不共享旧 Key）",
                a.anim != oldTrack
                        && restoredKey != oldKey
                        && restoredKey.pos != oldKey.pos
                        && m.cameraAnim != oldCam
                        && restoredCamKey != oldCamKey
                        && restoredCamKey.target != oldCamKey.target);

        // 改当前 model 的键，再做 redo：应拿到"record 之后、undo 之前"被改脏的 7,7,7 / 9f / 5,5,5
        restoredKey.pos = new Vec3(8f, 8f, 8f);
        restoredCamKey.yaw = 8f;
        check("改当前 model 后 redo 得到改动后的状态（快照未被污染）",
                h.redo(m) && a.anim != null
                        && near(a.anim.keys.get(0).pos.x, 7f)
                        && near(a.anim.keys.get(0).pos.y, 7f)
                        && a.anim.keys.get(0).ease == AnimTrack.EASE_STEP
                        && m.cameraAnim != null
                        && near(m.cameraAnim.keys.get(0).yaw, 9f)
                        && near(m.cameraAnim.keys.get(0).target.x, 5f)
                        && near(m.cameraAnim.keys.get(0).target.y, 5f));
        // 再 undo：回到 redo 之前那一步（刚才改的 8,8,8 / yaw 8），说明 undo 捕获的是独立副本
        check("再 undo 回到 redo 前状态（pos 8,8,8 / yaw 8，原缓动仍为 SMOOTH）",
                h.undo(m) && a.anim != null
                        && near(a.anim.keys.get(0).pos.x, 8f)
                        && near(a.anim.keys.get(0).pos.y, 8f)
                        && near(a.anim.keys.get(0).pos.z, 8f)
                        && a.anim.keys.get(0).ease == AnimTrack.EASE_SMOOTH
                        && m.cameraAnim != null
                        && near(m.cameraAnim.keys.get(0).yaw, 8f)
                        && near(m.cameraAnim.keys.get(0).target.y, 0.6f));
        // 连续 undo/redo 交替：每次都能拿回 7,7,7/9 与 8,8,8/8，快照互不污染
        check("连续 redo→undo→redo 交替：值始终在 7,7,7/9 与 8,8,8/8 之间正确切换",
                h.redo(m) && a.anim != null && near(a.anim.keys.get(0).pos.x, 7f)
                        && near(m.cameraAnim.keys.get(0).yaw, 9f)
                        && near(m.cameraAnim.keys.get(0).target.x, 5f)
                        && h.undo(m) && near(a.anim.keys.get(0).pos.x, 8f)
                        && near(m.cameraAnim.keys.get(0).yaw, 8f)
                        && h.redo(m) && near(a.anim.keys.get(0).pos.x, 7f)
                        && near(m.cameraAnim.keys.get(0).yaw, 9f));
    }

    private static void testLimitTrimming() {
        SceneModel m = baseModel();
        m.animDuration = 1f;
        AnimHistory h = new AnimHistory(3);
        for (int k = 0; k < 5; k++) {
            h.record(m);
            m.animDuration = 2f + k;
        }
        // 5 次 record 捕获的是 1,2,3,4,5；上限 3 只留 3,4,5；当前 dur=6
        check("limit=3：5 次 record 后 undoCount=3", h.undoCount() == 3);
        check("limit=3：redoCount=0", h.redoCount() == 0);
        check("limit=3：当前时长 6", near(m.animDuration, 6f));
        check("limit=3：undo #1 回到 5", h.undo(m) && near(m.animDuration, 5f));
        check("limit=3：undo #2 回到 4", h.undo(m) && near(m.animDuration, 4f));
        check("limit=3：undo #3 回到 3（最旧保留快照）", h.undo(m) && near(m.animDuration, 3f));
        check("limit=3：丢掉的 1、2 不可再撤销", !h.canUndo() && !h.undo(m) && near(m.animDuration, 3f));
        check("limit=3：redoCount=3", h.redoCount() == 3);
        check("limit=3：redo 三次依次 4、5、6",
                h.redo(m) && near(m.animDuration, 4f)
                        && h.redo(m) && near(m.animDuration, 5f)
                        && h.redo(m) && near(m.animDuration, 6f)
                        && !h.canRedo() && !h.redo(m) && near(m.animDuration, 6f));

        // 非法 limit（0 / 负数）按 1 处理：至少保留最近一步
        SceneModel m2 = baseModel();
        m2.animDuration = 1f;
        AnimHistory h0 = new AnimHistory(0);
        h0.record(m2);
        m2.animDuration = 2f;
        h0.record(m2);
        m2.animDuration = 3f;
        check("limit=0 按 1 处理：undoCount=1", h0.undoCount() == 1);
        check("limit=0 按 1 处理：undo 回到最近快照 2", h0.undo(m2) && near(m2.animDuration, 2f));
        check("limit=0 按 1 处理：再 undo 返回 false", !h0.undo(m2) && near(m2.animDuration, 2f));

        SceneModel m3 = baseModel();
        m3.animDuration = 1f;
        AnimHistory hNeg = new AnimHistory(-5);
        hNeg.record(m3);
        m3.animDuration = 4f;
        check("limit=-5 按 1 处理：可撤销一步", hNeg.undoCount() == 1 && hNeg.undo(m3) && near(m3.animDuration, 1f));
    }

    private static void testDefaultLimit30() {
        SceneModel m = baseModel();
        m.animDuration = 1f;
        AnimHistory h = new AnimHistory();
        for (int k = 0; k < 35; k++) {
            h.record(m);
            m.animDuration = 2f + k;
        }
        // 每次先 record 再改 dur：捕获时长 1..35；默认只留最近 30 个（6..35）；当前 dur=36
        check("默认上限：35 次 record 后 undoCount=30", h.undoCount() == 30);
        check("默认上限：当前时长 36", near(m.animDuration, 36f));
        boolean seqOk = true;
        for (int k = 35; k >= 6; k--) {
            if (!h.undo(m) || !near(m.animDuration, (float) k)) {
                seqOk = false;
                break;
            }
        }
        check("默认上限：连续 30 次 undo 依次回到 35..6", seqOk);
        check("默认上限：最旧的 1..5 已被裁掉，第 31 次 undo 返回 false",
                !h.canUndo() && !h.undo(m) && near(m.animDuration, 6f));
        check("默认上限：redoCount=30", h.redoCount() == 30);
        boolean redoOk = true;
        for (int k = 7; k <= 36; k++) {
            if (!h.redo(m) || !near(m.animDuration, (float) k)) {
                redoOk = false;
                break;
            }
        }
        check("默认上限：连续 30 次 redo 依次回到 7..36", redoOk && !h.canRedo() && !h.redo(m));
    }

    private static void testClearAndNull() {
        SceneModel m = baseModel();
        m.animDuration = 1f;
        AnimHistory h = new AnimHistory();
        h.record(m);
        m.animDuration = 2f;
        h.undo(m);
        check("clear 前有可重做", h.canRedo() && h.redoCount() == 1 && h.undoCount() == 0);
        check("clear 后两栈都空且不对 model 生效",
                clearAndCheck(h) && near(m.animDuration, 1f));
        check("clear 后 undo / redo 返回 false", !h.undo(m) && !h.redo(m) && near(m.animDuration, 1f));

        // null 容错
        AnimHistory hn = new AnimHistory();
        hn.record(null);
        check("record(null) 不崩且不入栈", hn.undoCount() == 0 && !hn.canUndo());
        check("undo(null) / redo(null) 返回 false", !hn.undo(null) && !hn.redo(null));
        hn.record(m);
        check("undo(null) 不消耗栈", hn.undoCount() == 1 && !hn.undo(null) && hn.undoCount() == 1);
        check("redo(null) 不消耗栈", !hn.redo(null) && hn.redoCount() == 0);
        check("正常 undo 仍可用", hn.undo(m));
    }

    /* ---------------------------------------------------------------- rigAnim（v0.14） */

    private static void testRigAnimUndoRedo() {
        SceneModel m = baseModel();
        m.animDuration = 5f;
        m.animFps = 30;
        m.animLoop = true;
        SceneObject a = m.byId(1);
        SceneObject b = m.byId(2);
        SceneObject c = m.byId(3);
        attachRig(a, 2);
        attachRig(b, 2);
        attachRig(c, 2);
        RigAnim ra = new RigAnim();
        putBone(ra, 0, 0f, 0f, 0f, 0f, AnimTrack.EASE_LINEAR);
        putBone(ra, 0, 2f, 0f, 30f, 0f, AnimTrack.EASE_SMOOTH);
        putBone(ra, 1, 1f, 5f, 0f, 0f, AnimTrack.EASE_STEP);
        a.rigAnim = ra;
        putCam(m, 1f, 0.7f, 0.4f, 10f, 0f, 0.6f, 0f, AnimTrack.EASE_SMOOTH);

        AnimHistory h = new AnimHistory();
        h.record(m);

        // 改动：原地改键 rot/ease + 同轨加键 + 新加骨骼轨 + 给 b 新建 rigAnim + 给 c 新建 rigAnim + 时长/相机
        a.rigAnim.get(0).keys.get(0).rot = new Vec3(9f, 9f, 9f);
        a.rigAnim.get(0).keys.get(0).ease = AnimTrack.EASE_STEP;
        putBone(a.rigAnim, 0, 4f, 0f, 60f, 0f, AnimTrack.EASE_SMOOTH);
        putBone(a.rigAnim, 2, 0f, 1f, 2f, 3f, AnimTrack.EASE_LINEAR);
        RigAnim rb = new RigAnim();
        putBone(rb, 0, 0f, 0f, 0f, 10f, AnimTrack.EASE_LINEAR);
        b.rigAnim = rb;
        c.rigAnim = new RigAnim();
        putBone(c.rigAnim, 0, 0f, 7f, 7f, 7f, AnimTrack.EASE_LINEAR);
        m.animDuration = 8f;
        m.cameraAnim.putKey(3f, 1.2f, 0.2f, 6f, new Vec3(1f, 2f, 3f), AnimTrack.EASE_LINEAR);

        check("rigAnim：undo 返回 true", h.undo(m));
        check("rigAnim：undo 恢复 a.rigAnim 快照（轨道0 两键、轨道1 一键、轨道2 清回 null、tracks.size=2）",
                a.rigAnim != null && a.rigAnim.tracks.size() == 2
                        && a.rigAnim.get(0) != null && a.rigAnim.get(0).size() == 2
                        && a.rigAnim.get(1) != null && a.rigAnim.get(1).size() == 1
                        && a.rigAnim.get(2) == null);
        check("rigAnim：undo 恢复被原地改脏的键 rot/ease 与各轨值（key0 (0,0,0) LINEAR、key1 (0,30,0)、骨1 (5,0,0)）",
                near(a.rigAnim.get(0).keys.get(0).rot.x, 0f)
                        && near(a.rigAnim.get(0).keys.get(0).rot.y, 0f)
                        && near(a.rigAnim.get(0).keys.get(0).rot.z, 0f)
                        && a.rigAnim.get(0).keys.get(0).ease == AnimTrack.EASE_LINEAR
                        && near(a.rigAnim.get(0).keys.get(1).rot.y, 30f)
                        && near(a.rigAnim.get(1).keys.get(0).rot.x, 5f)
                        && a.rigAnim.get(1).keys.get(0).ease == AnimTrack.EASE_STEP);
        check("rigAnim：undo 清掉快照后给 b、c 新加的 rigAnim（均 null）",
                b.rigAnim == null && c.rigAnim == null);
        check("rigAnim：undo 同时恢复时长 5 / 相机轨 1 键（v0.13 能力不回归）",
                near(m.animDuration, 5f) && m.cameraAnim != null && m.cameraAnim.size() == 1
                        && near(m.cameraAnim.keys.get(0).yaw, 0.7f));

        check("rigAnim：redo 返回 true", h.redo(m));
        check("rigAnim：redo 恢复改动后 a.rigAnim（轨道0 三键 + 轨道2 一键；key0 (9,9,9) STEP；骨2 (1,2,3)）",
                a.rigAnim != null && a.rigAnim.tracks.size() == 3
                        && a.rigAnim.get(0) != null && a.rigAnim.get(0).size() == 3
                        && near(a.rigAnim.get(0).keys.get(0).rot.x, 9f)
                        && a.rigAnim.get(0).keys.get(0).ease == AnimTrack.EASE_STEP
                        && a.rigAnim.get(2) != null && a.rigAnim.get(2).size() == 1
                        && near(a.rigAnim.get(2).keys.get(0).rot.x, 1f)
                        && near(a.rigAnim.get(2).keys.get(0).rot.y, 2f)
                        && near(a.rigAnim.get(2).keys.get(0).rot.z, 3f));
        check("rigAnim：redo 恢复 b.rigAnim（骨0 rot.z=10）与 c.rigAnim（(7,7,7)）",
                b.rigAnim != null && b.rigAnim.get(0) != null
                        && near(b.rigAnim.get(0).keys.get(0).rot.z, 10f)
                        && c.rigAnim != null && c.rigAnim.get(0) != null
                        && near(c.rigAnim.get(0).keys.get(0).rot.x, 7f));
        check("rigAnim：redo 恢复时长 8 / 相机轨 2 键",
                near(m.animDuration, 8f) && m.cameraAnim != null && m.cameraAnim.size() == 2);
        check("rigAnim：再 undo 仍恢复原快照（a 两键、b/c null、时长 5），redo 不污染撤销快照",
                h.undo(m) && a.rigAnim != null && a.rigAnim.tracks.size() == 2
                        && near(a.rigAnim.get(0).keys.get(0).rot.x, 0f)
                        && near(a.rigAnim.get(0).keys.get(1).rot.y, 30f)
                        && b.rigAnim == null && c.rigAnim == null && near(m.animDuration, 5f));
    }

    private static void testRigAnimIsolationAndIds() {
        // A) 深拷贝隔离：快照后原地改键（不换对象）→ undo 拿回原值；恢复的是新对象；redo 拿回改脏值
        SceneModel m = baseModel();
        SceneObject a = m.byId(1);
        attachRig(a, 2);
        RigAnim ra = new RigAnim();
        putBone(ra, 0, 0f, 1f, 2f, 3f, AnimTrack.EASE_SMOOTH);
        putBone(ra, 0, 2f, 4f, 5f, 6f, AnimTrack.EASE_STEP);
        putBone(ra, 1, 1f, 7f, 8f, 9f, AnimTrack.EASE_LINEAR);
        a.rigAnim = ra;
        BoneTrack oldTrack = a.rigAnim.get(0);
        BoneTrack.Key oldKey = oldTrack.keys.get(0);
        AnimHistory h = new AnimHistory();
        h.record(m);

        oldKey.rot = new Vec3(90f, 90f, 90f);
        oldKey.ease = AnimTrack.EASE_LINEAR;
        oldTrack.keys.get(1).rot = new Vec3(40f, 50f, 60f);
        a.rigAnim.get(1).keys.get(0).rot = new Vec3(70f, 80f, 90f);
        putBone(a.rigAnim, 0, 3f, 11f, 12f, 13f, AnimTrack.EASE_SMOOTH); // 新增键

        check("隔离A：undo 恢复被原地改脏的 rot/ease 并去掉新增键（3 键 → 2 键）",
                h.undo(m) && a.rigAnim != null && a.rigAnim.get(0).size() == 2
                        && near(a.rigAnim.get(0).keys.get(0).rot.x, 1f)
                        && near(a.rigAnim.get(0).keys.get(0).rot.y, 2f)
                        && near(a.rigAnim.get(0).keys.get(0).rot.z, 3f)
                        && a.rigAnim.get(0).keys.get(0).ease == AnimTrack.EASE_SMOOTH
                        && near(a.rigAnim.get(0).keys.get(1).rot.x, 4f)
                        && near(a.rigAnim.get(1).keys.get(0).rot.x, 7f));
        BoneTrack restoredTrack = a.rigAnim.get(0);
        BoneTrack.Key restoredKey = restoredTrack.keys.get(0);
        check("隔离A：undo 后轨道/Key/Vec3 都是新对象（不与旧对象或快照共享）",
                restoredTrack != oldTrack && restoredKey != oldKey
                        && restoredKey.rot != oldKey.rot
                        && a.rigAnim.get(1).keys.get(0).rot != oldTrack.keys.get(1).rot
                        && a.rigAnim.get(1) != ra.get(1));

        restoredKey.rot = new Vec3(55f, 55f, 55f);
        restoredKey.ease = AnimTrack.EASE_STEP;
        check("隔离A：改当前 model 后 redo 得到改动后的状态（3 键、key0 (90,90,90) LINEAR、key1 (40,50,60)、骨1 (70,80,90)）",
                h.redo(m) && a.rigAnim.get(0).size() == 3
                        && near(a.rigAnim.get(0).keys.get(0).rot.x, 90f)
                        && a.rigAnim.get(0).keys.get(0).ease == AnimTrack.EASE_LINEAR
                        && near(a.rigAnim.get(0).keys.get(1).rot.x, 40f)
                        && near(a.rigAnim.get(0).keys.get(1).rot.z, 60f)
                        && near(a.rigAnim.get(1).keys.get(0).rot.x, 70f));
        check("隔离A：再 undo 回到 redo 前（2 键、key0 (55,55,55) STEP）",
                h.undo(m) && a.rigAnim.get(0).size() == 2
                        && near(a.rigAnim.get(0).keys.get(0).rot.x, 55f)
                        && a.rigAnim.get(0).keys.get(0).ease == AnimTrack.EASE_STEP);
        check("隔离A：redo→undo→redo 交替稳定（(90,90,90) → (55,55,55) → (90,90,90)）",
                h.redo(m) && near(a.rigAnim.get(0).keys.get(0).rot.x, 90f)
                        && h.undo(m) && near(a.rigAnim.get(0).keys.get(0).rot.x, 55f)
                        && h.redo(m) && near(a.rigAnim.get(0).keys.get(0).rot.x, 90f));

        // B) 空 RigAnim（含只有空轨道）按无轨道处理：快照后新加的撤销清回 null
        SceneModel m2 = baseModel();
        SceneObject a2 = m2.byId(1);
        a2.rigAnim = new RigAnim();
        a2.rigAnim.tracks.add(new BoneTrack()); // 只有空轨道 = 还没有关键帧
        AnimHistory h2 = new AnimHistory();
        h2.record(m2);
        putBone(a2.rigAnim, 0, 0f, 1f, 1f, 1f, AnimTrack.EASE_LINEAR);
        check("隔离B：空 RigAnim 快照按无处理：undo 后 a2.rigAnim 清回 null",
                h2.undo(m2) && a2.rigAnim == null);
        check("隔离B：redo 恢复新加的轨道（1 键 (1,1,1)）",
                h2.redo(m2) && a2.rigAnim != null && a2.rigAnim.get(0) != null
                        && a2.rigAnim.get(0).size() == 1
                        && near(a2.rigAnim.get(0).keys.get(0).rot.y, 1f));

        // C) 按物体 id 匹配：快照后删物体 / 新增物体 / 加 rigAnim
        SceneModel m3 = baseModel();
        SceneObject o1 = m3.byId(1);
        SceneObject o2 = m3.byId(2);
        SceneObject o3 = m3.byId(3);
        attachRig(o1, 2);
        attachRig(o2, 2);
        attachRig(o3, 2);
        RigAnim r1 = new RigAnim();
        putBone(r1, 0, 0f, 1f, 0f, 0f, AnimTrack.EASE_LINEAR);
        o1.rigAnim = r1;
        RigAnim r2 = new RigAnim();
        putBone(r2, 0, 0f, 2f, 0f, 0f, AnimTrack.EASE_LINEAR);
        o2.rigAnim = r2;
        AnimHistory h3 = new AnimHistory();
        h3.record(m3);
        m3.objects.remove(o2);
        SceneObject extra = new SceneObject(9, "X", SceneObject.TYPE_CUBE);
        RigAnim r9 = new RigAnim();
        putBone(r9, 0, 0f, 5f, 5f, 5f, AnimTrack.EASE_LINEAR);
        extra.rigAnim = r9;
        m3.objects.add(0, extra);
        o3.rigAnim = new RigAnim();
        putBone(o3.rigAnim, 0, 1f, 3f, 3f, 3f, AnimTrack.EASE_LINEAR); // 快照后新加
        o1.rigAnim.get(0).keys.get(0).rot = new Vec3(9f, 0f, 0f);
        check("隔离C：undo 成功（快照里已删物体忽略、快照后新加物体不动）", h3.undo(m3));
        check("隔离C：按 id 恢复物体 1 的 rigAnim (1,0,0)；物体 3 清回 null；物体 9 的 rigAnim 保持 (5,5,5)",
                o1.rigAnim != null && o1.rigAnim.get(0) != null
                        && near(o1.rigAnim.get(0).keys.get(0).rot.x, 1f)
                        && o3.rigAnim == null
                        && extra.rigAnim != null && near(extra.rigAnim.get(0).keys.get(0).rot.x, 5f));
        check("隔离C：redo 后物体 1 为改后值 (9,0,0)、物体 3 轨道回来 (3,3,3)、物体 9 不受影响",
                h3.redo(m3)
                        && o1.rigAnim != null && near(o1.rigAnim.get(0).keys.get(0).rot.x, 9f)
                        && o3.rigAnim != null && near(o3.rigAnim.get(0).keys.get(0).rot.x, 3f)
                        && extra.rigAnim != null && near(extra.rigAnim.get(0).keys.get(0).rot.x, 5f));

        // D) AnimHistory 只动动画数据：不碰 rig 本体 / skinnedMesh / rigPoseVersion / 选中项
        SceneModel m4 = baseModel();
        SceneObject a4 = m4.byId(1);
        attachRig(a4, 2);
        a4.skinnedMesh = a4.rig.deform(a4.mesh);
        a4.rigPoseVersion = 7;
        a4.rigAnim = new RigAnim();
        putBone(a4.rigAnim, 0, 0f, 0f, 0f, 0f, AnimTrack.EASE_LINEAR);
        RigAnim rigAnimRef = a4.rigAnim;
        MeshData skinnedRef = a4.skinnedMesh;
        Skeleton rigRef = a4.rig;
        AnimHistory h4 = new AnimHistory();
        h4.record(m4);
        putBone(a4.rigAnim, 0, 1f, 0f, 45f, 0f, AnimTrack.EASE_SMOOTH);
        a4.rigPoseVersion = 8;
        check("隔离D：undo 只恢复 rigAnim（换成新副本、1 键），不动 rig 本体 / skinnedMesh / rigPoseVersion / selectedId",
                h4.undo(m4) && a4.rigAnim != null && a4.rigAnim != rigAnimRef
                        && a4.rigAnim.get(0) != null && a4.rigAnim.get(0).size() == 1
                        && a4.rig == rigRef && a4.skinnedMesh == skinnedRef
                        && a4.rigPoseVersion == 8 && m4.selectedId == 1);
    }

    /** 给测试物体挂一份最小网格 + 骨链（rigAnim 测试用；只关心动画数据，不关心网格形状） */
    private static void attachRig(SceneObject o, int boneCount) {
        if (o.mesh == null) {
            o.mesh = new MeshData(new float[] { 0f, 0f, 0f, 0f, 2f, 0f, 1f, 1f, 0f }, new short[] { 0, 1, 2 });
            o.meshVersion = 1;
        }
        o.rig = Skeleton.chain(o.mesh, boneCount);
    }

    private static void putBone(RigAnim ra, int bone, float t, float rx, float ry, float rz, int ease) {
        ra.putKey(bone, t, new Vec3(rx, ry, rz), ease);
    }

    private static boolean clearAndCheck(AnimHistory h) {
        h.clear();
        return !h.canUndo() && !h.canRedo() && h.undoCount() == 0 && h.redoCount() == 0;
    }

    /* ---------------------------------------------------------------- 工具 */

    private static SceneModel baseModel() {
        SceneModel m = new SceneModel();
        m.animDuration = 5f;
        m.animFps = 30;
        m.animLoop = true;
        m.objects.add(new SceneObject(1, "A", SceneObject.TYPE_CUBE));
        m.objects.add(new SceneObject(2, "B", SceneObject.TYPE_SPHERE));
        m.objects.add(new SceneObject(3, "C", SceneObject.TYPE_CUBE));
        m.selectedId = 1;
        return m;
    }

    private static void putObj(SceneObject o, float t,
                               float px, float py, float pz,
                               float rx, float ry, float rz,
                               float sx, float sy, float sz, int ease) {
        if (o.anim == null) o.anim = new AnimTrack();
        o.anim.putKey(t, new Vec3(px, py, pz), new Vec3(rx, ry, rz), new Vec3(sx, sy, sz), ease);
    }

    private static void putCam(SceneModel m, float t, float yaw, float pitch, float dist,
                               float tx, float ty, float tz, int ease) {
        if (m.cameraAnim == null) m.cameraAnim = new CameraTrack();
        m.cameraAnim.putKey(t, yaw, pitch, dist, new Vec3(tx, ty, tz), ease);
    }

    private static void check(String what, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  PASS " + what);
        } else {
            failed++;
            System.out.println("  FAIL " + what);
        }
    }

    private static boolean near(float a, float b) {
        return !Float.isNaN(a) && !Float.isInfinite(a) && Math.abs(a - b) <= 1e-4f;
    }
}
