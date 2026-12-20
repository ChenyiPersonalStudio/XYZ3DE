import cn.cyps.xyz3d.editor.AnimTrack;
import cn.cyps.xyz3d.editor.CameraTrack;
import cn.cyps.xyz3d.engine.Vec3;

/**
 * CameraTrack 的纯 JVM 测试（相机关键帧数据模型）。
 *
 * 相机采样的结果直接驱动环绕相机，插值/夹取/缓动错一点就是"镜头跳一下"或
 * "播放到一半画面飞了"，靠肉眼很难稳定复现。CameraTrack 不依赖 android，
 * 所以能在桌面上逐条断言。逐条打印 PASS/FAIL，末尾打印合计，有失败就 exit(1)。
 *
 * 共 12 组：空轨道与顺序、同刻覆盖、删除、nearestKeyTime、单键采样、首尾夹取与线性中点、
 * smooth、step、每键 ease 独立、负时间/NaN 边界、copy 深拷贝、clear。
 * 语义对齐 AnimTrack（同一套规则，测试也按同一套期望写）。
 */
public final class CameraTrackTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · camera-track 测试 ==");
        try {
            testEmptyAndOrder();
        } catch (Throwable t) {
            failGroup("第 1 组 空轨道与增删顺序", t);
        }
        try {
            testOverwrite();
        } catch (Throwable t) {
            failGroup("第 2 组 同刻覆盖", t);
        }
        try {
            testRemove();
        } catch (Throwable t) {
            failGroup("第 3 组 删除", t);
        }
        try {
            testNearest();
        } catch (Throwable t) {
            failGroup("第 4 组 nearestKeyTime", t);
        }
        try {
            testSingleKey();
        } catch (Throwable t) {
            failGroup("第 5 组 单键采样", t);
        }
        try {
            testClampAndLinear();
        } catch (Throwable t) {
            failGroup("第 6 组 首尾夹取与线性中点", t);
        }
        try {
            testSmooth();
        } catch (Throwable t) {
            failGroup("第 7 组 smooth", t);
        }
        try {
            testStep();
        } catch (Throwable t) {
            failGroup("第 8 组 step", t);
        }
        try {
            testPerKeyEase();
        } catch (Throwable t) {
            failGroup("第 9 组 每键 ease 独立", t);
        }
        try {
            testBoundary();
        } catch (Throwable t) {
            failGroup("第 10 组 负时间/NaN 边界", t);
        }
        try {
            testCopy();
        } catch (Throwable t) {
            failGroup("第 11 组 copy 深拷贝", t);
        }
        try {
            testClear();
        } catch (Throwable t) {
            failGroup("第 12 组 clear", t);
        }
        System.out.println();
        // 用"合计:"开头，避免 run_tests.sh 的 ^PASS 计数把汇总行也算成一条断言
        System.out.println("合计: PASS " + passed + " / FAIL " + failed);
        if (failed > 0) System.exit(1);
    }

    /* ------------------------------------------------------------ 第 1 组 */

    private static void testEmptyAndOrder() {
        CameraTrack empty = new CameraTrack();
        check("1 空轨道：isEmpty / size=0 / sample=null / nearest=NaN / remove=false",
                empty.isEmpty() && empty.size() == 0
                        && empty.sample(0f) == null && empty.sample(-1f) == null
                        && Float.isNaN(empty.nearestKeyTime(0f))
                        && !empty.removeKeyAt(0f));

        // 乱序添加：内部必须始终按 t 升序
        CameraTrack tr = new CameraTrack();
        check("1 乱序 putKey(2 / 0 / 1) 首次都是新增（false），size=3 且顺序 0,1,2",
                !putCam(tr, 2f, 20f, AnimTrack.EASE_LINEAR)
                        && !putCam(tr, 0f, 0f, AnimTrack.EASE_LINEAR)
                        && !putCam(tr, 1f, 10f, AnimTrack.EASE_LINEAR)
                        && tr.size() == 3 && order(tr, new float[] { 0f, 1f, 2f }));
        check("1 插入中间的 1.5：新增 false，顺序 0,1,1.5,2",
                !putCam(tr, 1.5f, 15f, AnimTrack.EASE_LINEAR)
                        && order(tr, new float[] { 0f, 1f, 1.5f, 2f }));
        CameraTrack.Key mid = tr.keys.get(2); // 1.5 那帧由 putCam 写入：yaw=15 pitch=0 distance=10 target=(0,0,0)
        check("1 值完整保存（yaw/pitch/distance/target/ease/t）；target 存的是副本",
                mid.t == 1.5f && mid.yaw == 15f && mid.pitch == 0f && mid.distance == 10f
                        && mid.ease == AnimTrack.EASE_LINEAR
                        && mid.target != null && nearV(mid.target, 0f, 0f, 0f));

        CameraTrack full = new CameraTrack();
        Vec3 target = v(1f, 2f, 3f);
        full.putKey(0.5f, 0.7f, 0.3f, 8.5f, target, AnimTrack.EASE_SMOOTH);
        CameraTrack.Key k = full.keys.get(0);
        check("1 自定义值完整保存，且 target 不与传入的 Vec3 共享对象",
                k.t == 0.5f && k.yaw == 0.7f && k.pitch == 0.3f && k.distance == 8.5f
                        && k.target != target && nearV(k.target, 1f, 2f, 3f)
                        && k.ease == AnimTrack.EASE_SMOOTH);
    }

    /* ------------------------------------------------------------ 第 2 组 */

    private static void testOverwrite() {
        CameraTrack tr = new CameraTrack();
        tr.putKey(0f, 0f, 0f, 5f, v(0f, 0f, 0f), AnimTrack.EASE_LINEAR);
        tr.putKey(2f, 2f, 0.2f, 6f, v(2f, 0f, 0f), AnimTrack.EASE_LINEAR);

        // 同一时刻覆盖：返回 true，六个字段全部换成新值
        boolean covered = tr.putKey(0f, 1.5f, 0.6f, 9f, v(3f, 4f, 5f), AnimTrack.EASE_STEP);
        CameraTrack.Key k0 = tr.keys.get(0);
        check("2 同刻 putKey 返回 true（覆盖），size 仍 2，yaw/pitch/distance/target/ease 全换成新值",
                covered && tr.size() == 2 && k0.t == 0f && k0.yaw == 1.5f && k0.pitch == 0.6f
                        && k0.distance == 9f && nearV(k0.target, 3f, 4f, 5f)
                        && k0.ease == AnimTrack.EASE_STEP);

        // 时间差在 1e-3 内也算同一时刻：键时间更新为新时间，顺序不能乱
        boolean nearCover = tr.putKey(2.0005f, 7f, 0.8f, 4f, v(7f, 8f, 9f), AnimTrack.EASE_SMOOTH);
        check("2 |Δt|=0.0005 也算同刻：覆盖 true、size 仍 2、值新、时间升序",
                nearCover && tr.size() == 2 && tr.keys.get(1).yaw == 7f
                        && nearV(tr.keys.get(1).target, 7f, 8f, 9f)
                        && tr.keys.get(0).t <= tr.keys.get(1).t);

        // 时间差明显大于 1e-3 必须新增
        check("2 Δt=0.5 是新增（false），size=3，顺序 0,2.0005,2.5",
                !tr.putKey(2.5f, 2.5f, 0f, 5f, v(0f, 0f, 0f), AnimTrack.EASE_LINEAR)
                        && tr.size() == 3 && order(tr, new float[] { 0f, 2.0005f, 2.5f }));
    }

    /* ------------------------------------------------------------ 第 3 组 */

    private static void testRemove() {
        CameraTrack tr = new CameraTrack();
        putCam(tr, 0f, 0f, AnimTrack.EASE_LINEAR);
        putCam(tr, 1f, 10f, AnimTrack.EASE_LINEAR);
        putCam(tr, 2f, 20f, AnimTrack.EASE_LINEAR);
        putCam(tr, 3f, 30f, AnimTrack.EASE_LINEAR);
        check("3 removeKeyAt(1.0004) 命中同刻容差 true，剩 0,2,3；再删 1.0 与 NaN 都 false，size 仍 3",
                tr.removeKeyAt(1.0004f) && tr.size() == 3
                        && order(tr, new float[] { 0f, 2f, 3f })
                        && !tr.removeKeyAt(1f) && !tr.removeKeyAt(Float.NaN) && tr.size() == 3);
        check("3 删末键 3 与首键 0 后只剩 2；再删 2 后 isEmpty",
                tr.removeKeyAt(3f) && tr.removeKeyAt(0f) && order(tr, new float[] { 2f })
                        && tr.removeKeyAt(2f) && tr.isEmpty());
    }

    /* ------------------------------------------------------------ 第 4 组 */

    private static void testNearest() {
        CameraTrack tr = new CameraTrack();
        putCam(tr, 0f, 0f, AnimTrack.EASE_LINEAR);
        putCam(tr, 1f, 10f, AnimTrack.EASE_LINEAR);
        putCam(tr, 2f, 20f, AnimTrack.EASE_LINEAR);
        check("4 0.4→0、0.6→1、恰在 1.0→1",
                tr.nearestKeyTime(0.4f) == 0f && tr.nearestKeyTime(0.6f) == 1f
                        && tr.nearestKeyTime(1f) == 1f);
        // 1.5 与 1、2 都等距（等距规则见下一条），这里用 1.6 验证"更近的后一个键"
        check("4 1.2→1、1.6→2、100→2、-3→首键 0",
                tr.nearestKeyTime(1.2f) == 1f && tr.nearestKeyTime(1.6f) == 2f
                        && tr.nearestKeyTime(100f) == 2f && tr.nearestKeyTime(-3f) == 0f);
        CameraTrack tie = new CameraTrack();
        putCam(tie, 0f, 0f, AnimTrack.EASE_LINEAR);
        putCam(tie, 1f, 10f, AnimTrack.EASE_LINEAR);
        check("4 空轨道 nearest = NaN；等距 0.5 取靠前的键 0；NaN 输入返回 NaN",
                Float.isNaN(new CameraTrack().nearestKeyTime(0f))
                        && tie.nearestKeyTime(0.5f) == 0f
                        && Float.isNaN(tr.nearestKeyTime(Float.NaN)));
    }

    /* ------------------------------------------------------------ 第 5 组 */

    private static void testSingleKey() {
        CameraTrack tr = new CameraTrack();
        tr.putKey(1f, 0.4f, 0.3f, 8f, v(1f, 2f, 3f), AnimTrack.EASE_SMOOTH);
        check("5 单键：首键前 / 恰在键上 / 末键后 / sample(NaN) 都取该键的 6 个值",
                is6(tr.sample(0f), 0.4f, 0.3f, 8f, 1f, 2f, 3f)
                        && is6(tr.sample(1f), 0.4f, 0.3f, 8f, 1f, 2f, 3f)
                        && is6(tr.sample(5f), 0.4f, 0.3f, 8f, 1f, 2f, 3f)
                        && is6(tr.sample(Float.NaN), 0.4f, 0.3f, 8f, 1f, 2f, 3f));
        float[] a = tr.sample(1f);
        float[] b = tr.sample(1f);
        boolean fresh = a != null && b != null && a != b && a.length == 6;
        if (fresh) a[0] = 99f; // 改采样结果不该影响轨道
        check("5 每次采样返回新数组（长度 6），改返回值不影响轨道",
                fresh && tr.keys.get(0).yaw == 0.4f && is6(tr.sample(1f), 0.4f, 0.3f, 8f, 1f, 2f, 3f));
    }

    /* ------------------------------------------------------------ 第 6 组 */

    private static void testClampAndLinear() {
        CameraTrack tr = new CameraTrack();
        tr.putKey(1f, 0f, 0.2f, 5f, v(0f, 0f, 0f), AnimTrack.EASE_LINEAR);
        tr.putKey(3f, 2f, 0.8f, 9f, v(4f, 2f, -6f), AnimTrack.EASE_LINEAR);
        check("6 首键前（0 / -5 / -Inf）与恰在首键取首键值；末键后（5 / +Inf）与恰在末键取末键值",
                is6(tr.sample(0f), 0f, 0.2f, 5f, 0f, 0f, 0f)
                        && is6(tr.sample(-5f), 0f, 0.2f, 5f, 0f, 0f, 0f)
                        && is6(tr.sample(Float.NEGATIVE_INFINITY), 0f, 0.2f, 5f, 0f, 0f, 0f)
                        && is6(tr.sample(1f), 0f, 0.2f, 5f, 0f, 0f, 0f)
                        && is6(tr.sample(5f), 2f, 0.8f, 9f, 4f, 2f, -6f)
                        && is6(tr.sample(Float.POSITIVE_INFINITY), 2f, 0.8f, 9f, 4f, 2f, -6f)
                        && is6(tr.sample(3f), 2f, 0.8f, 9f, 4f, 2f, -6f));
        check("6 线性中点：yaw=1、pitch=0.5、distance=7、target=(2,1,-3)",
                is6(tr.sample(2f), 1f, 0.5f, 7f, 2f, 1f, -3f));
        check("6 线性 1/4 处：yaw=0.5、pitch=0.35、distance=6、target=(1,0.5,-1.5)",
                is6(tr.sample(1.5f), 0.5f, 0.35f, 6f, 1f, 0.5f, -1.5f));
    }

    /* ------------------------------------------------------------ 第 7 组 */

    private static void testSmooth() {
        CameraTrack tr = new CameraTrack();
        tr.putKey(0f, 0f, 0.4f, 10f, v(0f, 0f, 0f), AnimTrack.EASE_SMOOTH);
        tr.putKey(2f, 2f, 0f, 6f, v(2f, 4f, -2f), AnimTrack.EASE_SMOOTH);
        // u=0.25 → u'=u*u*(3-2u)=0.15625
        check("7 smooth 0.5（u'=0.15625）：yaw=0.3125、pitch=0.3375、distance=9.375、target=(0.3125,0.625,-0.3125)",
                is6(tr.sample(0.5f), 0.3125f, 0.3375f, 9.375f, 0.3125f, 0.625f, -0.3125f));
        check("7 smooth 中点 1.0（u'=0.5）：yaw=1、pitch=0.2、distance=8、target=(1,2,-1)",
                is6(tr.sample(1f), 1f, 0.2f, 8f, 1f, 2f, -1f));
        // u=0.75 → u'=0.84375
        check("7 smooth 1.5（u'=0.84375）：yaw=1.6875、pitch=0.0625、distance=6.625、target=(1.6875,3.375,-1.6875)；端点 0→首键、2→末键",
                is6(tr.sample(1.5f), 1.6875f, 0.0625f, 6.625f, 1.6875f, 3.375f, -1.6875f)
                        && is6(tr.sample(0f), 0f, 0.4f, 10f, 0f, 0f, 0f)
                        && is6(tr.sample(2f), 2f, 0f, 6f, 2f, 4f, -2f));
    }

    /* ------------------------------------------------------------ 第 8 组 */

    private static void testStep() {
        CameraTrack tr = new CameraTrack();
        tr.putKey(0f, 0.5f, 0.1f, 5f, v(1f, 1f, 1f), AnimTrack.EASE_STEP);
        tr.putKey(2f, 2.5f, 0.9f, 9f, v(5f, 3f, 7f), AnimTrack.EASE_STEP);
        check("8 step 段：0.5 / 1.0 / 1.999 都取前一键的值（含 target）",
                is6(tr.sample(0.5f), 0.5f, 0.1f, 5f, 1f, 1f, 1f)
                        && is6(tr.sample(1f), 0.5f, 0.1f, 5f, 1f, 1f, 1f)
                        && is6(tr.sample(1.999f), 0.5f, 0.1f, 5f, 1f, 1f, 1f));
        check("8 step 段：恰在下一键 2.0 跳到新值；之后 3.0 仍是末键值",
                is6(tr.sample(2f), 2.5f, 0.9f, 9f, 5f, 3f, 7f)
                        && is6(tr.sample(3f), 2.5f, 0.9f, 9f, 5f, 3f, 7f));
    }

    /* ------------------------------------------------------------ 第 9 组 */

    private static void testPerKeyEase() {
        // 0→1 段用键0的 STEP；1→2 段用键1的 SMOOTH；2→4 段用键2的 LINEAR；末键 ease 不该被用到。
        // target.x 取 yaw/10 的规律，顺带验证 target 也走同一个缓动后的 u。
        CameraTrack tr = new CameraTrack();
        tr.putKey(0f, 0f, 0f, 10f, v(0f, 0f, 0f), AnimTrack.EASE_STEP);
        tr.putKey(1f, 10f, 0f, 10f, v(1f, 0f, 0f), AnimTrack.EASE_SMOOTH);
        tr.putKey(2f, 20f, 0f, 10f, v(2f, 0f, 0f), AnimTrack.EASE_LINEAR);
        tr.putKey(4f, 40f, 0f, 10f, v(4f, 0f, 0f), AnimTrack.EASE_STEP);
        check("9 0→1 段用键0的 STEP：0.5 与 0.9 处 yaw=0、target=(0,0,0)",
                is6(tr.sample(0.5f), 0f, 0f, 10f, 0f, 0f, 0f)
                        && is6(tr.sample(0.9f), 0f, 0f, 10f, 0f, 0f, 0f));
        check("9 1→2 段用键1的 SMOOTH：1.25→yaw 11.5625、1.5→yaw 15；target.x 同步缓动",
                is6(tr.sample(1.25f), 11.5625f, 0f, 10f, 1.15625f, 0f, 0f)
                        && is6(tr.sample(1.5f), 15f, 0f, 10f, 1.5f, 0f, 0f));
        check("9 2→4 段用键2的 LINEAR：3.0→yaw 30、target.x 3；恰在中间键 1.0 取键1值 10",
                is6(tr.sample(3f), 30f, 0f, 10f, 3f, 0f, 0f)
                        && is6(tr.sample(1f), 10f, 0f, 10f, 1f, 0f, 0f));

        // 前一个键 LINEAR、后一个键 STEP：中间段按 LINEAR 走（明确用前一个键的 ease）
        CameraTrack tr2 = new CameraTrack();
        tr2.putKey(0f, 0f, 0f, 10f, v(0f, 0f, 0f), AnimTrack.EASE_LINEAR);
        tr2.putKey(2f, 10f, 0f, 10f, v(1f, 0f, 0f), AnimTrack.EASE_STEP);
        check("9 段按前一个键的 ease：前 LINEAR 后 STEP，中段 1.0 处 yaw=5、target.x=0.5",
                is6(tr2.sample(1f), 5f, 0f, 10f, 0.5f, 0f, 0f));
    }

    /* ------------------------------------------------------------ 第 10 组 */

    private static void testBoundary() {
        // 负时间夹到 0（保持 t >= 0 的不变量）
        CameraTrack tr = new CameraTrack();
        boolean negOk = !putCam(tr, -1f, 5f, AnimTrack.EASE_LINEAR) && tr.size() == 1
                && tr.keys.get(0).t == 0f
                && putCam(tr, 0f, 7f, AnimTrack.EASE_LINEAR) && tr.size() == 1
                && tr.keys.get(0).yaw == 7f;
        CameraTrack nanT = new CameraTrack();
        nanT.putKey(Float.NaN, 1f, 2f, 3f, v(4f, 5f, 6f), AnimTrack.EASE_LINEAR);
        check("10 putKey(-1) 新增并夹到 t=0，再 putKey(0) 同刻覆盖返回 true、size 仍 1；putKey(NaN) 也夹到 t=0",
                negOk && nanT.size() == 1 && nanT.keys.get(0).t == 0f);

        CameraTrack b = new CameraTrack();
        putCam(b, 0f, 0f, AnimTrack.EASE_LINEAR);
        putCam(b, 1f, 10f, AnimTrack.EASE_LINEAR);
        check("10 sample(-100)/(NaN) 取首键；sample(±Inf) 取首/末键；nearestKeyTime(NaN)=NaN",
                is6(b.sample(-100f), 0f, 0f, 10f, 0f, 0f, 0f)
                        && is6(b.sample(Float.NaN), 0f, 0f, 10f, 0f, 0f, 0f)
                        && is6(b.sample(Float.POSITIVE_INFINITY), 10f, 0f, 10f, 0f, 0f, 0f)
                        && is6(b.sample(Float.NEGATIVE_INFINITY), 0f, 0f, 10f, 0f, 0f, 0f)
                        && Float.isNaN(b.nearestKeyTime(Float.NaN)));

        CameraTrack nully = new CameraTrack();
        boolean nullOk = true;
        try {
            nullOk = !nully.putKey(0f, 0.1f, 0.2f, 3f, null, AnimTrack.EASE_LINEAR)
                    && is6(nully.sample(0f), 0.1f, 0.2f, 3f, 0f, 0f, 0f);
        } catch (Throwable t) {
            nullOk = false;
        }
        check("10 putKey 传 null target 不崩，采样时 target=(0,0,0)", nullOk);
    }

    /* ------------------------------------------------------------ 第 11 组 */

    private static void testCopy() {
        CameraTrack tr = new CameraTrack();
        tr.putKey(0f, 0.5f, 0.25f, 8f, v(1f, 2f, 3f), AnimTrack.EASE_SMOOTH);
        tr.putKey(2f, 1.5f, 0.75f, 6f, v(4f, 5f, 6f), AnimTrack.EASE_STEP);
        CameraTrack cp = tr.copy();
        CameraTrack.Key sk = tr.keys.get(0);
        CameraTrack.Key ck = cp.keys.get(0);
        check("11 copy：size 相同、Key 是新对象、target 是新 Vec3、值一致",
                cp.size() == 2 && cp.keys.get(0) != tr.keys.get(0) && cp.keys.get(1) != tr.keys.get(1)
                        && ck.target != sk.target && ck.t == 0f && ck.yaw == 0.5f
                        && ck.pitch == 0.25f && ck.distance == 8f
                        && nearV(ck.target, 1f, 2f, 3f) && ck.ease == AnimTrack.EASE_SMOOTH);

        // 改副本的键不影响原轨道
        ck.yaw = 99f;
        ck.target = v(9f, 9f, 9f);
        check("11 改副本的键不影响原轨道",
                tr.keys.get(0).yaw == 0.5f && nearV(tr.keys.get(0).target, 1f, 2f, 3f));
        cp.putKey(9f, 1f, 1f, 1f, v(0f, 0f, 0f), AnimTrack.EASE_LINEAR);
        boolean copyGrew = cp.size() == 3;
        cp.removeKeyAt(2f);
        check("11 副本增删键不影响原轨道",
                copyGrew && cp.size() == 2 && tr.size() == 2 && order(tr, new float[] { 0f, 2f }));

        // 原轨道改动（clear）不影响之前拷出去的副本；副本采样仍按原值
        CameraTrack cp2 = tr.copy();
        tr.clear();
        check("11 原轨道 clear 后副本仍在且采样正常（中点 yaw=1、pitch=0.5、distance=7、target=(2.5,3.5,4.5)）；空轨道 copy 为空",
                tr.isEmpty() && cp2.size() == 2
                        && is6(cp2.sample(1f), 1f, 0.5f, 7f, 2.5f, 3.5f, 4.5f)
                        && nearV(cp2.keys.get(0).target, 1f, 2f, 3f)
                        && new CameraTrack().copy().isEmpty());
    }

    /* ------------------------------------------------------------ 第 12 组 */

    private static void testClear() {
        CameraTrack tr = new CameraTrack();
        putCam(tr, 0f, 0f, AnimTrack.EASE_LINEAR);
        putCam(tr, 1f, 10f, AnimTrack.EASE_LINEAR);
        tr.clear();
        check("12 clear 后：isEmpty、size=0、sample=null、nearest=NaN",
                tr.isEmpty() && tr.size() == 0 && tr.sample(0.5f) == null
                        && Float.isNaN(tr.nearestKeyTime(0.5f)));
        boolean reuse = !putCam(tr, 1f, 5f, AnimTrack.EASE_LINEAR) && tr.size() == 1
                && tr.keys.get(0).yaw == 5f;
        CameraTrack empty = new CameraTrack();
        empty.clear();
        check("12 clear 后可复用；空轨道 clear 不崩且仍为空", reuse && empty.isEmpty());
    }

    /* ------------------------------------------------------------ 测试工具 */

    private static Vec3 v(float x, float y, float z) {
        return new Vec3(x, y, z);
    }

    /** 只关心时间/ease 时用的快捷 putKey：yaw=x，pitch=0，distance=10，target=(0,0,0)。返回 putKey 的返回值。 */
    private static boolean putCam(CameraTrack tr, float t, float yaw, int ease) {
        return tr.putKey(t, yaw, 0f, 10f, new Vec3(0f, 0f, 0f), ease);
    }

    /** 采样结果是否等于期望的 6 个值（yaw, pitch, distance, target.xyz），容差 1e-4。 */
    private static boolean is6(float[] s, float yaw, float pitch, float dist,
                               float tx, float ty, float tz) {
        return s != null && s.length == 6
                && Math.abs(s[0] - yaw) <= 1e-4f
                && Math.abs(s[1] - pitch) <= 1e-4f
                && Math.abs(s[2] - dist) <= 1e-4f
                && Math.abs(s[3] - tx) <= 1e-4f
                && Math.abs(s[4] - ty) <= 1e-4f
                && Math.abs(s[5] - tz) <= 1e-4f;
    }

    /** 关键帧时间序列是否等于期望（按顺序逐个比较，容差 1e-5）。 */
    private static boolean order(CameraTrack tr, float[] expected) {
        if (tr.size() != expected.length) return false;
        for (int i = 0; i < expected.length; i++) {
            if (Math.abs(tr.keys.get(i).t - expected[i]) > 1e-5f) return false;
        }
        return true;
    }

    private static boolean nearV(Vec3 v, float x, float y, float z) {
        return v != null && Math.abs(v.x - x) <= 1e-5f
                && Math.abs(v.y - y) <= 1e-5f && Math.abs(v.z - z) <= 1e-5f;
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

    private static void failGroup(String group, Throwable t) {
        failed++;
        System.out.println("FAIL  " + group + " 抛异常: " + t);
        t.printStackTrace(System.out);
    }
}
