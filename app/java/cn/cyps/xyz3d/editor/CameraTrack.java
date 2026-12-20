package cn.cyps.xyz3d.editor;

import cn.cyps.xyz3d.engine.Vec3;

/**
 * 相机关键帧轨道：环绕相机的 yaw / pitch（弧度）、距离 distance（世界单位）、目标点 target。
 *
 * 为什么单独一条轨道、字段和 AnimTrack 不一样：相机不是物体，不参与 T*R*S，
 * 而是由环绕参数驱动的；直接存这几个量，播放时把采样结果交给相机最省事。
 *
 * 语义与 AnimTrack 完全对齐：时间升序、|Δt| < 1e-3 算同一时刻并覆盖、负/NaN 时间夹到 0、
 * 首键前取首键、末键后取末键、两键间用前一个键的 ease（直接复用 AnimTrack.applyEase）、
 * 恰好落在某个键上时取该键自身的值。target 和 yaw/pitch/distance 一样按缓动后的 u 线性插值。
 *
 * 纯 Java，只依赖 Vec3（ease 复用同包的 AnimTrack），不 import android，能桌面 JVM 直测。
 */
public final class CameraTrack {

    /** 与 AnimTrack 保持一致：0.001 秒内算同一时刻。 */
    private static final float TIME_EPS = 1e-3f;

    /** 一个相机关键帧。字段公开是给 SceneModel 存取 JSON 用；增删改请走本类方法。 */
    public static final class Key {
        /** 秒，>= 0 */
        public float t;
        /** 水平环绕角（弧度） */
        public float yaw;
        /** 俯仰角（弧度） */
        public float pitch;
        /** 相机到目标点的距离（世界单位） */
        public float distance;
        /** 注视的目标点 */
        public Vec3 target;
        /** 从本键到下一键的插值方式（AnimTrack.EASE_*） */
        public int ease;
    }

    /** 关键帧，始终按 t 升序。公开是方便时间轴/渲染直接遍历；增删请走 putKey / removeKeyAt。 */
    public final java.util.ArrayList<Key> keys = new java.util.ArrayList<Key>();

    public boolean isEmpty() { return keys.isEmpty(); }

    public int size() { return keys.size(); }

    /**
     * 添加或覆盖 t 处的关键帧：|key.t - t| < 1e-3 视为同一时刻，覆盖为新值并返回 true；
     * 否则按时间插到正确位置并返回 false。负时间 / NaN 夹到 0（t 必须 >= 0）。
     * target 会复制一份再存，键不与调用方共享 Vec3。
     */
    public boolean putKey(float t, float yaw, float pitch, float distance, Vec3 target, int ease) {
        if (!(t >= 0f)) t = 0f; // 负数和 NaN 都夹到 0，保证排序与采样有定义
        int n = keys.size();
        // 找插入点：第一个时间不小于 t 的键
        int at = 0;
        while (at < n && keys.get(at).t < t) at++;
        // 同一时刻的旧键可能在插入点右边（键时间略大）或左边（键时间略小），两边都查
        if (at < n && keys.get(at).t - t < TIME_EPS) {
            overwrite(keys.get(at), t, yaw, pitch, distance, target, ease);
            return true;
        }
        if (at > 0 && t - keys.get(at - 1).t < TIME_EPS) {
            overwrite(keys.get(at - 1), t, yaw, pitch, distance, target, ease);
            // 覆盖后 t 仍不会越过相邻键：键间距 >= TIME_EPS，而新 t 离旧 t < TIME_EPS
            return true;
        }
        Key k = new Key();
        overwrite(k, t, yaw, pitch, distance, target, ease);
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
     * 两个键等距时取靠前的那个（和 AnimTrack 一致）；t 为 NaN/无穷时返回 Float.NaN（不崩）。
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
     * 采样：返回 {yaw, pitch, distance, target.x, target.y, target.z}；空轨道返回 null。
     *
     * 规则与 AnimTrack 一致：首键前取首键、末键后取末键；两键之间用前一个键的 ease
     * （AnimTrack.applyEase 把 u 缓动后再线性插值所有通道，target 也走同一个 u）；
     * 恰好落在某个键的时间上时取该键自身的值。
     */
    public float[] sample(float t) {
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
        u = AnimTrack.applyEase(a.ease, u);
        Vec3 ta = orZero(a.target);
        Vec3 tb = orZero(b.target);
        return new float[] {
                a.yaw + (b.yaw - a.yaw) * u,
                a.pitch + (b.pitch - a.pitch) * u,
                a.distance + (b.distance - a.distance) * u,
                ta.x + (tb.x - ta.x) * u,
                ta.y + (tb.y - ta.y) * u,
                ta.z + (tb.z - ta.z) * u,
        };
    }

    /** 深拷贝：Key 与 target Vec3 都是新对象，副本和原轨道互不影响。 */
    public CameraTrack copy() {
        CameraTrack out = new CameraTrack();
        for (int i = 0; i < keys.size(); i++) {
            Key src = keys.get(i);
            Key k = new Key();
            k.t = src.t;
            k.yaw = src.yaw;
            k.pitch = src.pitch;
            k.distance = src.distance;
            k.target = copyOr(src.target, Vec3.zero());
            k.ease = src.ease;
            out.keys.add(k);
        }
        return out;
    }

    public void clear() {
        keys.clear();
    }

    /* ---------------------------------------------------------------- 内部工具 */

    private static void overwrite(Key k, float t, float yaw, float pitch, float distance,
                                  Vec3 target, int ease) {
        k.t = t;
        k.yaw = yaw;
        k.pitch = pitch;
        k.distance = distance;
        k.target = copyOr(target, Vec3.zero());
        k.ease = ease;
    }

    /** 首尾/单键采样：把键的 6 个值摊平成新数组（target 为 null 时按零点兜底）。 */
    private static float[] snapshot(Key k) {
        Vec3 tg = orZero(k.target);
        return new float[] { k.yaw, k.pitch, k.distance, tg.x, tg.y, tg.z };
    }

    private static Vec3 copyOr(Vec3 src, Vec3 fallback) {
        if (src == null) return fallback;
        return new Vec3(src.x, src.y, src.z);
    }

    private static Vec3 orZero(Vec3 v) { return v == null ? Vec3.zero() : v; }
}
