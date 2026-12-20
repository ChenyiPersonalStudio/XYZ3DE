package cn.cyps.xyz3d.editor;

import java.util.ArrayList;
import java.util.HashMap;

/**
 * 动画数据的快照式撤销/重做（v0.13）：只覆盖动画数据，和网格撤销栈（EditorView 的 undoStack）互相独立。
 *
 * 为什么用整份快照而不是"操作 + 反操作"：动画数据量很小（几条轨道、几十个键），
 * 整份深拷贝最简单也最不容易漏字段（时长 / 帧率 / 循环 / 相机轨 / 每物体轨一次全兜住），
 * 而且撤销时"快照之后才加的轨道"能按快照直接清掉（o.anim = null），不用为每种操作反向补逻辑。
 *
 * 约定：
 *  - record(model) 在改动之前调用：把 model 当前动画状态压入撤销栈，并清空重做栈；
 *  - undo/redo 都以传入的 model 为准：当前状态先深拷贝进另一栈，再把目标快照深拷贝回 model；
 *  - 物体轨道按 id 匹配：快照里的物体已不在 model 里就忽略；快照之后才加的物体不归动画撤销管，保持原样；
 *  - 快照里没有轨道的物体（含空轨道）恢复成 null，这样"撤销后加的轨道"能正确清掉；
 *  - 相机轨同理：快照时没有（或为空）恢复成 null；快照时有就整体恢复（含 target 深拷贝）；
 *  - v0.14 起骨骼轨道 rigAnim 也纳入同一份快照：按物体 id 深拷贝（RigAnim.copy()，空/无按 null 存），
 *    恢复时按 id 同步设置 o.rigAnim（快照为 null → 清空）；rig 本体（骨架/权重）属于建模数据，
 *    不归动画撤销管，这里不碰；skinnedMesh / rigPoseVersion 也不在这里改，由 EditorView 恢复后
 *    重新采样姿态并刷新（见 V0.14 契约 §2.2 / §3.1）；
 *  - 上限默认 30 步（构造可改，小于 1 按 1 处理）；两个栈都按上限裁剪，超出丢最旧的；
 *  - 深拷贝：AnimTrack.copy() / CameraTrack.copy() / RigAnim.copy()，快照与 model 之间不共享
 *    Key / Vec3 / BoneTrack 对象，恢复时再拷贝一次，所以连续 undo/redo 或事后继续改 model
 *    都不会污染历史快照。
 *
 * 纯 Java（不 import android），桌面 JVM 可直接测试（tools/AnimHistoryTest.java）。
 */
public final class AnimHistory {

    /** 默认最多保留 30 步 */
    public static final int DEFAULT_LIMIT = 30;

    /**
     * 一份动画数据快照：全局设置 + 相机轨 + 每物体轨 + 每物体骨骼轨
     * （按 id；null 表示当时没有轨道 / 没有骨骼动画）。
     */
    private static final class Snapshot {
        final float duration;
        final int fps;
        final boolean loop;
        final CameraTrack camera;
        final HashMap<Integer, AnimTrack> tracks;
        final HashMap<Integer, RigAnim> rigAnims;

        Snapshot(float duration, int fps, boolean loop, CameraTrack camera,
                 HashMap<Integer, AnimTrack> tracks, HashMap<Integer, RigAnim> rigAnims) {
            this.duration = duration;
            this.fps = fps;
            this.loop = loop;
            this.camera = camera;
            this.tracks = tracks;
            this.rigAnims = rigAnims;
        }

        /** 把 model 当前动画状态深拷贝成快照（物体轨 / 骨骼轨 / 相机轨 / 时长帧率循环） */
        static Snapshot capture(SceneModel model) {
            HashMap<Integer, AnimTrack> map = new HashMap<Integer, AnimTrack>();
            HashMap<Integer, RigAnim> rigMap = new HashMap<Integer, RigAnim>();
            for (int i = 0; i < model.objects.size(); i++) {
                SceneObject o = model.objects.get(i);
                Integer key = Integer.valueOf(o.id);
                AnimTrack tr = null;
                if (o.anim != null && !o.anim.isEmpty()) {
                    tr = o.anim.copy();
                }
                map.put(key, tr);
                // 骨骼轨：空轨道 / 没有按"无"存（与物体轨同一规则），恢复时才能把"撤销后新加的"清回 null
                RigAnim ra = null;
                if (o.rigAnim != null && !o.rigAnim.isEmpty()) {
                    ra = o.rigAnim.copy();
                }
                rigMap.put(key, ra);
            }
            CameraTrack cam = null;
            if (model.cameraAnim != null && !model.cameraAnim.isEmpty()) {
                cam = model.cameraAnim.copy();
            }
            return new Snapshot(model.animDuration, model.animFps, model.animLoop, cam, map, rigMap);
        }

        /** 把快照深拷贝回 model（快照本身保持不变，可被后续 redo/undo 复用） */
        void restore(SceneModel model) {
            model.animDuration = duration;
            model.animFps = fps;
            model.animLoop = loop;
            model.cameraAnim = camera == null ? null : camera.copy();
            for (int i = 0; i < model.objects.size(); i++) {
                SceneObject o = model.objects.get(i);
                Integer key = Integer.valueOf(o.id);
                if (!tracks.containsKey(key)) {
                    continue;   // 快照之后才加的物体（或快照里没有的 id）：忽略，不改它的动画
                }
                AnimTrack tr = tracks.get(key);
                o.anim = tr == null ? null : tr.copy();
                // v0.14：骨骼轨道按同一规则同步恢复（快照为 null → 清空 / o.rigAnim=null）
                RigAnim ra = rigAnims.get(key);
                o.rigAnim = ra == null ? null : ra.copy();
            }
        }
    }

    private final int limit;
    private final ArrayList<Snapshot> undoStack = new ArrayList<Snapshot>();
    private final ArrayList<Snapshot> redoStack = new ArrayList<Snapshot>();

    /** 默认上限 30 步 */
    public AnimHistory() {
        this(DEFAULT_LIMIT);
    }

    /** 自定义上限（步）；小于 1 按 1 处理（至少能撤销一步） */
    public AnimHistory(int limit) {
        this.limit = limit < 1 ? 1 : limit;
    }

    /**
     * 在改动之前调用：把 model 当前动画状态压入撤销栈，并清空重做栈。
     * model 为 null 时忽略（不崩）。
     */
    public void record(SceneModel model) {
        if (model == null) return;
        undoStack.add(Snapshot.capture(model));
        trim(undoStack);
        redoStack.clear();
    }

    /**
     * 撤销一步：当前状态进重做栈，恢复撤销栈顶快照。
     * 没得撤销（或 model 为 null）返回 false，model 不变。
     */
    public boolean undo(SceneModel model) {
        if (model == null || undoStack.isEmpty()) return false;
        redoStack.add(Snapshot.capture(model));
        trim(redoStack);
        Snapshot s = undoStack.remove(undoStack.size() - 1);
        s.restore(model);
        return true;
    }

    /**
     * 重做一步：当前状态进撤销栈，恢复重做栈顶快照。
     * 没得重做（或 model 为 null）返回 false，model 不变。
     */
    public boolean redo(SceneModel model) {
        if (model == null || redoStack.isEmpty()) return false;
        undoStack.add(Snapshot.capture(model));
        trim(undoStack);
        Snapshot s = redoStack.remove(redoStack.size() - 1);
        s.restore(model);
        return true;
    }

    public boolean canUndo() {
        return !undoStack.isEmpty();
    }

    public boolean canRedo() {
        return !redoStack.isEmpty();
    }

    /** 清空撤销与重做历史（不动 model） */
    public void clear() {
        undoStack.clear();
        redoStack.clear();
    }

    public int undoCount() {
        return undoStack.size();
    }

    public int redoCount() {
        return redoStack.size();
    }

    /** 超出上限时丢最旧的快照 */
    private void trim(ArrayList<Snapshot> stack) {
        while (stack.size() > limit) {
            stack.remove(0);
        }
    }
}
