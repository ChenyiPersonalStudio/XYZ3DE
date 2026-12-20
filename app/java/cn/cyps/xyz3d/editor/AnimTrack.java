package cn.cyps.xyz3d.editor;

import cn.cyps.xyz3d.engine.Vec3;

/**
 * 一个物体的关键帧轨道：位置 / 旋转 / 缩放三个量一起记，按时间升序排列。
 *
 * 为什么三个量共用一条轨道：动画模式里打关键帧是一次把物体的整套变换记下来
 * （位置 + 旋转 + 缩放），拆成三条轨道反而要求三边时间对齐。
 *
 * 纯 Java，只依赖 Vec3，不 import android：能桌面 JVM 直测（tools/AnimationTest.java）。
 * 时间单位是秒；旋转用度，和 SceneObject.rotation 一致。
 */
public final class AnimTrack {

    /** 匀速：u' = u */
    public static final int EASE_LINEAR = 0;
    /** 缓入缓出：u' = u*u*(3-2u) */
    public static final int EASE_SMOOTH = 1;
    /** 阶跃：保持前一个关键帧的值，到下一帧才跳过去 */
    public static final int EASE_STEP = 2;

    /**
     * 两个时间差小于它就算同一时刻。0.001 秒（约 1/33 帧）内用户不可能
     * 在同一个位置再打一帧；同时能兜住 float 往返 JSON 时的舍入误差。
     */
    private static final float TIME_EPS = 1e-3f;

    /**
     * 一个关键帧。字段公开是为了 SceneModel 存取 JSON 时少一层 getter，
     * 但增删改请走 AnimTrack 的方法，别直接改 keys。
     */
    public static final class Key {
        /** 秒，>= 0 */
        public float t;
        /** 位置 */
        public Vec3 pos;
        /** 旋转（度） */
        public Vec3 rot;
        /** 缩放 */
        public Vec3 scale;
        /** 从本键到下一键的插值方式（EASE_*） */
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
     * 传进来的 Vec3 会复制一份再存：Vec3 本身不可变，但这样键永远不跟调用方共享对象，
     * 以后就算 Vec3 改成可变的也不会串数据；sample() 返回的也永远是独立副本。
     */
    public boolean putKey(float t, Vec3 pos, Vec3 rot, Vec3 scale, int ease) {
        if (!(t >= 0f)) t = 0f; // 负数和 NaN 都夹到 0，保证排序与采样有定义
        int n = keys.size();
        // 找插入点：第一个时间不小于 t 的键
        int at = 0;
        while (at < n && keys.get(at).t < t) at++;
        // 同一时刻的旧键可能在插入点右边（键时间略大）或左边（键时间略小），两边都查
        if (at < n && keys.get(at).t - t < TIME_EPS) {
            overwrite(keys.get(at), t, pos, rot, scale, ease);
            return true;
        }
        if (at > 0 && t - keys.get(at - 1).t < TIME_EPS) {
            overwrite(keys.get(at - 1), t, pos, rot, scale, ease);
            // 覆盖后 t 仍不会越过相邻键：键间距 >= TIME_EPS，而新 t 离旧 t < TIME_EPS
            return true;
        }
        Key k = new Key();
        overwrite(k, t, pos, rot, scale, ease);
        keys.add(at, k);
        return false;
    }

    /** 删除 t 附近（|key.t - t| < 1e-3）的关键帧；返回是否删到。 */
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
     * 两个键等距时取靠前的那个（时间轴上更符合直觉，也让结果确定）。
     * t 为 NaN/无穷时没法比较距离，返回 Float.NaN（不崩）。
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
     * 采样：返回 {position, rotation, scale} 三个新 Vec3；空轨道返回 null。
     *
     * 规则：t 在首键之前取首键值，在末键之后取末键值；两键之间用前一个键的 ease 插值。
     * 恰好落在某个键的时间上时取该键自身的值（不管前一个键是什么 ease）。
     */
    public Vec3[] sample(float t) {
        int n = keys.size();
        if (n == 0) return null;
        if (!(t >= 0f)) t = 0f; // NaN/负时间都当 0：首键前本来就取首键值
        Key first = keys.get(0);
        if (t <= first.t) return snapshot(first);
        Key last = keys.get(n - 1);
        if (t >= last.t) return snapshot(last);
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
        if (a == null || b == null) return snapshot(last); // 键被外部改乱时的兜底
        float span = b.t - a.t;
        float u = span > 1e-9f ? (t - a.t) / span : 0f;
        u = applyEase(a.ease, u);
        return new Vec3[] {
                Vec3.lerp(orZero(a.pos), orZero(b.pos), u),
                Vec3.lerp(orZero(a.rot), orZero(b.rot), u),
                Vec3.lerp(orOne(a.scale), orOne(b.scale), u),
        };
    }

    /** 深拷贝：Key 与三个 Vec3 都是新对象，副本和原轨道互不影响。 */
    public AnimTrack copy() {
        AnimTrack out = new AnimTrack();
        for (int i = 0; i < keys.size(); i++) {
            Key src = keys.get(i);
            Key k = new Key();
            k.t = src.t;
            k.pos = copyOr(src.pos, Vec3.zero());
            k.rot = copyOr(src.rot, Vec3.zero());
            k.scale = copyOr(src.scale, Vec3.one());
            k.ease = src.ease;
            out.keys.add(k);
        }
        return out;
    }

    public void clear() {
        keys.clear();
    }

    /**
     * 缓动函数：入参 u∈[0,1]，返回缓动后的 u。
     * 越界值先夹到 [0,1]（NaN 也当 0）；未知 ease 按线性处理。
     * STEP 在 u=1 时返回 1，和"恰好到下一键就取下一键的值"的采样规则对齐。
     */
    public static float applyEase(int ease, float u) {
        if (!(u > 0f)) return 0f; // NaN 和 <= 0 都落到 0
        if (u >= 1f) return 1f;
        if (ease == EASE_SMOOTH) return u * u * (3f - 2f * u);
        if (ease == EASE_STEP) return 0f;
        // EASE_LINEAR 以及未知 ease 都按线性
        return u;
    }

    /* ---------------------------------------------------------------- 内部工具 */

    private static void overwrite(Key k, float t, Vec3 pos, Vec3 rot, Vec3 scale, int ease) {
        k.t = t;
        k.pos = copyOr(pos, Vec3.zero());
        k.rot = copyOr(rot, Vec3.zero());
        k.scale = copyOr(scale, Vec3.one());
        k.ease = ease;
    }

    /** 采样首尾/单键时的完整快照，三个 Vec3 都是新对象。 */
    private static Vec3[] snapshot(Key k) {
        return new Vec3[] {
                copyOr(k.pos, Vec3.zero()),
                copyOr(k.rot, Vec3.zero()),
                copyOr(k.scale, Vec3.one()),
        };
    }

    private static Vec3 copyOr(Vec3 src, Vec3 fallback) {
        if (src == null) return fallback;
        return new Vec3(src.x, src.y, src.z);
    }

    private static Vec3 orZero(Vec3 v) { return v == null ? Vec3.zero() : v; }

    private static Vec3 orOne(Vec3 v) { return v == null ? Vec3.one() : v; }
}
