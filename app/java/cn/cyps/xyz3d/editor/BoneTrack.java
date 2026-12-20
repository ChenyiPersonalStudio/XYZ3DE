package cn.cyps.xyz3d.editor;

import cn.cyps.xyz3d.engine.Vec3;

/**
 * 单根骨骼的旋转关键帧轨道（v0.14.0 骨骼动画内核；纯 Java，桌面 JVM 可直测）。
 *
 * 与 AnimTrack 的分工：AnimTrack 记「物体整体变换（位置 + 旋转 + 缩放）」；
 * BoneTrack 只记「单根骨骼相对绑定姿态的欧拉角增量 poseRot（度）」，按骨骼下标各存一条，
 * 由 RigAnim 统一持有。关键帧语义与 AnimTrack 完全一致（并且直接复用其 EASE_* 常量与
 * applyEase，保证插值逐位一致）：
 * - t 单位秒，>= 0；负数 / NaN 夹到 0；
 * - |key.t - t| < 1e-3 视为同一时刻，只保留一个并覆盖为新值；
 * - sample：首键前取首键、末键后取末键；两键之间用【前一个键】的 ease 插值；
 *   恰好落在某个键的时间上时取该键自身的值（不管前一个键是什么 ease）；
 * - 空轨道 sample 返回 null；nearestKeyTime 空轨道 / NaN / 无穷返回 Float.NaN。
 *
 * Key 字段公开（与 AnimTrack.Key 风格一致），增删改请走 putKey / removeKeyAt。
 */
public final class BoneTrack {

    /**
     * 两个时间差小于它就算同一时刻。与 AnimTrack.TIME_EPS 相同：0.001 秒（约 1/33 帧）内
     * 用户不可能在同一位置再打一帧；同时兜住 float 往返 JSON 的舍入误差。
     */
    private static final float TIME_EPS = 1e-3f;

    /**
     * 一个骨骼关键帧。字段公开是为了 SceneModel 存取 JSON 时少一层 getter，
     * 但增删改请走 BoneTrack 的方法，别直接改 keys。
     */
    public static final class Key {
        /** 秒，>= 0 */
        public float t;
        /** 骨骼姿态增量（欧拉角，度，Y→X→Z），与 Skeleton.Bone.poseRot 同义 */
        public Vec3 rot;
        /** 从本键到下一键的插值方式（AnimTrack.EASE_LINEAR / EASE_SMOOTH / EASE_STEP） */
        public int ease;
    }

    /** 关键帧，始终按 t 升序。公开是方便时间轴/渲染直接遍历；增删请走 putKey / removeKeyAt。 */
    public final java.util.ArrayList<Key> keys = new java.util.ArrayList<Key>();

    public boolean isEmpty() { return keys.isEmpty(); }

    public int size() { return keys.size(); }

    /**
     * 添加或覆盖 t 处的关键帧：|key.t - t| < 1e-3 视为同一时刻，只保留一个并覆盖为新值。
     * 返回 true 表示覆盖了旧键，false 表示新增。负时间 / NaN 夹到 0（t 必须 >= 0）。
     *
     * 传进来的 Vec3 会复制一份再存（与 AnimTrack 一致）：键永远不跟调用方共享对象；
     * rot 为 null 时按零向量存；sample() 返回的也永远是独立副本。
     */
    public boolean putKey(float t, Vec3 rot, int ease) {
        if (!(t >= 0f)) t = 0f; // 负数和 NaN 都夹到 0，保证排序与采样有定义
        int n = keys.size();
        // 找插入点：第一个时间不小于 t 的键
        int at = 0;
        while (at < n && keys.get(at).t < t) at++;
        // 同一时刻的旧键可能在插入点右边（键时间略大）或左边（键时间略小），两边都查
        if (at < n && keys.get(at).t - t < TIME_EPS) {
            overwrite(keys.get(at), t, rot, ease);
            return true;
        }
        if (at > 0 && t - keys.get(at - 1).t < TIME_EPS) {
            overwrite(keys.get(at - 1), t, rot, ease);
            // 覆盖后 t 仍不会越过相邻键：键间距 >= TIME_EPS，而新 t 离旧 t < TIME_EPS
            return true;
        }
        Key k = new Key();
        overwrite(k, t, rot, ease);
        keys.add(at, k);
        return false;
    }

    /** 删除 t 附近（|key.t - t| < 1e-3）的关键帧；返回是否删到。NaN / 无穷不会命中。 */
    public boolean removeKeyAt(float t) {
        for (int i = 0; i < keys.size(); i++) {
            if (Math.abs(keys.get(i).t - t) < TIME_EPS) {
                keys.remove(i);
                return true;
            }
        }
        return false;
    }

    /**
     * 离 t 最近的关键帧时间；空轨道返回 Float.NaN。
     * 两个键等距时取靠前的那个（与 AnimTrack 一致，结果确定）。
     * t 为 NaN / 无穷时没法比较距离，返回 Float.NaN（不崩）。
     */
    public float nearestKeyTime(float t) {
        float best = Float.NaN;
        float bestD = Float.MAX_VALUE;
        for (int i = 0; i < keys.size(); i++) {
            float kt = keys.get(i).t;
            float d = Math.abs(kt - t);
            if (d < bestD) {
                bestD = d;
                best = kt;
            }
        }
        return best;
    }

    /**
     * 采样：返回该骨骼在 t 的 poseRot 新 Vec3（度）；空轨道返回 null。
     *
     * 规则与 AnimTrack.sample 的旋转分量完全一致：t 在首键之前取首键值，在末键之后取末键值；
     * 两键之间用前一个键的 ease 插值；恰好落在某个键的时间上时取该键自身的值。
     * t 为负 / NaN 时当 0 处理（首键前本来就取首键值）。
     */
    public Vec3 sample(float t) {
        int n = keys.size();
        if (n == 0) return null;
        if (!(t >= 0f)) t = 0f; // NaN/负时间都当 0
        Key first = keys.get(0);
        if (t <= first.t) return copyOr(first.rot, Vec3.zero());
        Key last = keys.get(n - 1);
        if (t >= last.t) return copyOr(last.rot, Vec3.zero());
        // 找区间 keys[i].t <= t < keys[i+1].t；t 恰好等于某键时由下一段（u=0）取到该键值
        Key a = null;
        Key b = null;
        for (int i = 0; i < n - 1; i++) {
            Key k0 = keys.get(i);
            Key k1 = keys.get(i + 1);
            if (t >= k0.t && t < k1.t) {
                a = k0;
                b = k1;
                break;
            }
        }
        if (a == null || b == null) return copyOr(last.rot, Vec3.zero()); // 键被外部改乱时的兜底
        float span = b.t - a.t;
        float u = span > 1e-9f ? (t - a.t) / span : 0f;
        u = applyEase(a.ease, u);
        return Vec3.lerp(orZero(a.rot), orZero(b.rot), u);
    }

    /** 深拷贝：Key 与 rot Vec3 都是新对象，副本和原轨道互不影响。 */
    public BoneTrack copy() {
        BoneTrack out = new BoneTrack();
        for (int i = 0; i < keys.size(); i++) {
            Key src = keys.get(i);
            Key k = new Key();
            k.t = src.t;
            k.rot = copyOr(src.rot, Vec3.zero());
            k.ease = src.ease;
            out.keys.add(k);
        }
        return out;
    }

    public void clear() {
        keys.clear();
    }

    /**
     * 缓动函数：直接委托 AnimTrack.applyEase，保证与物体轨道逐位一致。
     * u∈[0,1]；越界先夹到 [0,1]（NaN 也当 0）；未知 ease 按线性；STEP 在 u=1 时返回 1。
     */
    public static float applyEase(int ease, float u) {
        return AnimTrack.applyEase(ease, u);
    }

    /* ---------------------------------------------------------------- 内部工具 */

    private static void overwrite(Key k, float t, Vec3 rot, int ease) {
        k.t = t;
        k.rot = copyOr(rot, Vec3.zero());
        k.ease = ease;
    }

    private static Vec3 copyOr(Vec3 src, Vec3 fallback) {
        if (src == null) return fallback;
        return new Vec3(src.x, src.y, src.z);
    }

    private static Vec3 orZero(Vec3 v) { return v == null ? Vec3.zero() : v; }
}
