package cn.cyps.xyz3d.editor;

import cn.cyps.xyz3d.engine.Vec3;

/**
 * 一个物体的骨骼动画轨道集合：tracks 与 Skeleton.bones 下标一一对齐（元素可为 null = 该骨骼无动画）。
 *
 * 设计：每根骨骼一条独立的 BoneTrack（只存 poseRot 增量），而不是把全部骨骼塞进一个关键帧。
 * 好处是给某根骨骼打键/删键/改 ease 不动其它骨骼，时间轴和撤销也能按骨骼粒度处理；
 * 采样时对每根有轨道的骨骼调 BoneTrack.sample(t)，无轨道/空轨道的骨骼保持绑定姿态（poseRot = 0）。
 *
 * 下标对齐约定：
 * - tracks 只增不缩（clear 除外）；ensure(index) 用 null 补齐中间下标，所以 tracks.get(i) 对应 bones.get(i)；
 * - removeKey 把轨道删空后把该下标置 null，但不缩短列表（避免后面的骨骼下标错位）；
 * - 纯 Java，不 import android；桌面 JVM 可直测（tools/RigAnimTest.java）。
 */
public final class RigAnim {

    /** 与骨骼下标对齐；元素可为 null（该骨骼无轨道）。 */
    public final java.util.ArrayList<BoneTrack> tracks = new java.util.ArrayList<BoneTrack>();

    /** 没有任何关键帧（无轨道，或所有轨道都是空的）时返回 true。 */
    public boolean isEmpty() {
        for (int i = 0; i < tracks.size(); i++) {
            BoneTrack tr = tracks.get(i);
            if (tr != null && !tr.isEmpty()) return false;
        }
        return true;
    }

    /**
     * 取骨骼 index 的轨道；越界 / 负下标 / 该骨骼无轨道返回 null。
     * 不创建、不扩展 tracks（只读查询）。
     */
    public BoneTrack get(int index) {
        if (index < 0 || index >= tracks.size()) return null;
        return tracks.get(index);
    }

    /**
     * 确保 tracks 覆盖到 index 并返回可写轨道：必要时用 null 补齐中间下标，index 处没有轨道就新建一个；
     * 已有轨道原样返回（不重置）。
     * index < 0 抛 IllegalArgumentException（骨骼下标不合法，不静默改绑到 0）。
     */
    public BoneTrack ensure(int index) {
        if (index < 0) throw new IllegalArgumentException("bone index < 0: " + index);
        while (tracks.size() <= index) tracks.add(null);
        BoneTrack tr = tracks.get(index);
        if (tr == null) {
            tr = new BoneTrack();
            tracks.set(index, tr);
        }
        return tr;
    }

    /** 便利：在骨骼 boneIndex 的轨道上打键（自动 ensure）；返回 true 表示覆盖了同刻旧键。 */
    public boolean putKey(int boneIndex, float t, Vec3 rot, int ease) {
        return ensure(boneIndex).putKey(t, rot, ease);
    }

    /**
     * 便利：删除骨骼 boneIndex 在 t 附近（|Δt| < 1e-3）的键；返回是否删到。
     * 轨道删空后把该下标置 null（不缩短 tracks，保持下标对齐）。
     * 负下标 / 越界 / 该骨骼无轨道 → false，不崩。
     */
    public boolean removeKey(int boneIndex, float t) {
        if (boneIndex < 0 || boneIndex >= tracks.size()) return false;
        BoneTrack tr = tracks.get(boneIndex);
        if (tr == null) return false;
        boolean removed = tr.removeKeyAt(t);
        if (removed && tr.isEmpty()) tracks.set(boneIndex, null);
        return removed;
    }

    /** 便利：采样骨骼 boneIndex 在 t 的 poseRot（度，新 Vec3）；无轨道 / 空轨道 / 越界 / 负下标返回 null。 */
    public Vec3 sample(int boneIndex, float t) {
        BoneTrack tr = get(boneIndex);
        return tr == null ? null : tr.sample(t);
    }

    /**
     * 深拷贝：tracks 是新列表，非 null 轨道各自 copy()（Key 与 Vec3 都是新对象），
     * null 位置原样保留（下标对齐与列表长度不变）；副本与原对象互不影响。
     */
    public RigAnim copy() {
        RigAnim out = new RigAnim();
        for (int i = 0; i < tracks.size(); i++) {
            BoneTrack tr = tracks.get(i);
            out.tracks.add(tr == null ? null : tr.copy());
        }
        return out;
    }

    /** 清空所有轨道（tracks 变空）；之后可重新 ensure/putKey 复用。 */
    public void clear() {
        tracks.clear();
    }
}
