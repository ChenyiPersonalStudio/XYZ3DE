import cn.cyps.xyz3d.editor.AnimTrack;
import cn.cyps.xyz3d.engine.Vec3;

/**
 * AnimTrack 的纯 JVM 测试（关键帧数据模型）。
 *
 * 动画采样的结果直接作用到物体变换上，插值公式错一点就是"动画抖一下"或者
 * "关键帧跳变"，靠肉眼很难发现。AnimTrack 不依赖 android，所以能在桌面上
 * 逐条断言。逐条打印 PASS/FAIL，末尾打印合计，有失败就 exit(1)。
 *
 * 共 13 组：空轨道与顺序、同刻覆盖、删除、nearestKeyTime、空/单键采样、
 * 首尾夹取、线性/未知缓动、smooth、step、每键 ease 独立、负时间/NaN 边界、
 * copy 深拷贝、clear。
 */
public final class AnimationTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · animation-track 测试 ==");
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
            testSampleEmptyAndSingle();
        } catch (Throwable t) {
            failGroup("第 5 组 空轨道/单键采样", t);
        }
        try {
            testSampleClamp();
        } catch (Throwable t) {
            failGroup("第 6 组 首尾夹取与线性中点", t);
        }
        try {
            testEaseLinear();
        } catch (Throwable t) {
            failGroup("第 7 组 线性/未知缓动", t);
        }
        try {
            testEaseSmooth();
        } catch (Throwable t) {
            failGroup("第 8 组 smooth", t);
        }
        try {
            testEaseStep();
        } catch (Throwable t) {
            failGroup("第 9 组 step", t);
        }
        try {
            testPerKeyEase();
        } catch (Throwable t) {
            failGroup("第 10 组 每键 ease 独立", t);
        }
        try {
            testBoundary();
        } catch (Throwable t) {
            failGroup("第 11 组 负时间/NaN 边界", t);
        }
        try {
            testCopy();
        } catch (Throwable t) {
            failGroup("第 12 组 copy 深拷贝", t);
        }
        try {
            testClear();
        } catch (Throwable t) {
            failGroup("第 13 组 clear", t);
        }
        System.out.println();
        // 用"合计:"开头，避免 run_tests.sh 的 ^PASS 计数把汇总行也算成一条断言
        System.out.println("合计: PASS " + passed + " / FAIL " + failed);
        if (failed > 0) System.exit(1);
    }

    /* ------------------------------------------------------------ 第 1 组 */

    private static void testEmptyAndOrder() {
        AnimTrack empty = new AnimTrack();
        check("1 空轨道：isEmpty / size=0 / sample=null / nearest=NaN / remove=false",
                empty.isEmpty() && empty.size() == 0
                        && empty.sample(0f) == null
                        && Float.isNaN(empty.nearestKeyTime(0f))
                        && !empty.removeKeyAt(0f));

        // 乱序添加：内部必须始终按 t 升序
        AnimTrack tr = new AnimTrack();
        check("1 乱序 putKey(2 / 0 / 1) 首次都是新增（返回 false）",
                !put(tr, 2f, 20f, AnimTrack.EASE_LINEAR)
                        && !put(tr, 0f, 0f, AnimTrack.EASE_LINEAR)
                        && !put(tr, 1f, 10f, AnimTrack.EASE_LINEAR));
        check("1 加 3 个后 size=3 且顺序为 0,1,2",
                tr.size() == 3 && order(tr, new float[] { 0f, 1f, 2f }));
        check("1 插入中间的 1.5：返回 false（新增），顺序 0,1,1.5,2",
                !put(tr, 1.5f, 15f, AnimTrack.EASE_LINEAR)
                        && order(tr, new float[] { 0f, 1f, 1.5f, 2f }));

        // 值要原样保存（含 pos/rot/scale 三个量、t、ease）
        Vec3 zero = v(0f, 0f, 0f);
        Vec3 one = v(1f, 1f, 1f);
        AnimTrack full = new AnimTrack();
        full.putKey(0.5f, v(1f, 2f, 3f), v(10f, 20f, 30f), v(2f, 3f, 4f), AnimTrack.EASE_STEP);
        AnimTrack.Key k = full.keys.get(0);
        AnimTrack.Key mid = tr.keys.get(2); // 1.5 那帧，由 put 助手写入：pos=(15,0,0) rot=zero scale=one ease=LINEAR
        check("1 关键帧值完整保存（pos/rot/scale/t/ease）",
                k.t == 0.5f && nearV(k.pos, 1f, 2f, 3f) && nearV(k.rot, 10f, 20f, 30f)
                        && nearV(k.scale, 2f, 3f, 4f) && k.ease == AnimTrack.EASE_STEP
                        && mid.t == 1.5f && nearV(mid.pos, 15f, 0f, 0f) && nearV(mid.rot, zero)
                        && nearV(mid.scale, one) && mid.ease == AnimTrack.EASE_LINEAR);
    }

    /* ------------------------------------------------------------ 第 2 组 */

    private static void testOverwrite() {
        AnimTrack tr = new AnimTrack();
        tr.putKey(0f, v(0f, 0f, 0f), v(0f, 0f, 0f), v(1f, 1f, 1f), AnimTrack.EASE_LINEAR);
        tr.putKey(2f, v(20f, 0f, 0f), v(0f, 0f, 0f), v(1f, 1f, 1f), AnimTrack.EASE_LINEAR);

        // 同一时刻覆盖：返回 true，所有字段换成新值（不是只改一部分）
        boolean covered = tr.putKey(0f, v(5f, 6f, 7f), v(1f, 2f, 3f), v(2f, 2f, 2f), AnimTrack.EASE_STEP);
        check("2 同刻 putKey 返回 true（覆盖），size 仍为 2", covered && tr.size() == 2);
        AnimTrack.Key k0 = tr.keys.get(0);
        check("2 覆盖后 pos/rot/scale 全换成新值，ease 也被替换，t 保持 0",
                nearV(k0.pos, 5f, 6f, 7f) && nearV(k0.rot, 1f, 2f, 3f) && nearV(k0.scale, 2f, 2f, 2f)
                        && k0.ease == AnimTrack.EASE_STEP && k0.t == 0f);

        // 时间差在 1e-3 内也算同一时刻，键时间更新为新时间，顺序不能乱
        boolean nearCover = tr.putKey(2.0005f, v(99f, 0f, 0f), v(0f, 0f, 0f), v(1f, 1f, 1f), AnimTrack.EASE_SMOOTH);
        check("2 |Δt|=0.0005 也算同刻：覆盖返回 true、size 仍 2、值换成新的、时间升序",
                nearCover && tr.size() == 2 && nearV(tr.keys.get(1).pos, 99f, 0f, 0f)
                        && tr.keys.get(0).t <= tr.keys.get(1).t);

        // 时间差明显大于 1e-3 必须新增
        check("2 Δt=0.5 是新增（返回 false），size=3，顺序 0,2.0005,2.5",
                !tr.putKey(2.5f, v(25f, 0f, 0f), v(0f, 0f, 0f), v(1f, 1f, 1f), AnimTrack.EASE_LINEAR)
                        && tr.size() == 3 && order(tr, new float[] { 0f, 2.0005f, 2.5f }));
    }

    /* ------------------------------------------------------------ 第 3 组 */

    private static void testRemove() {
        AnimTrack tr = new AnimTrack();
        put(tr, 0f, 0f, AnimTrack.EASE_LINEAR);
        put(tr, 1f, 10f, AnimTrack.EASE_LINEAR);
        put(tr, 2f, 20f, AnimTrack.EASE_LINEAR);
        put(tr, 3f, 30f, AnimTrack.EASE_LINEAR);
        check("3 removeKeyAt(1.0004) 命中同刻容差：返回 true，剩 0,2,3",
                tr.removeKeyAt(1.0004f) && tr.size() == 3 && order(tr, new float[] { 0f, 2f, 3f }));
        check("3 再删 1.0 返回 false，删 NaN 返回 false，数量不变",
                !tr.removeKeyAt(1f) && !tr.removeKeyAt(Float.NaN) && tr.size() == 3);
        check("3 删末键 3 与首键 0 后只剩 2；再删 2 后 isEmpty",
                tr.removeKeyAt(3f) && tr.removeKeyAt(0f) && order(tr, new float[] { 2f })
                        && tr.removeKeyAt(2f) && tr.isEmpty());
    }

    /* ------------------------------------------------------------ 第 4 组 */

    private static void testNearest() {
        check("4 空轨道 nearestKeyTime = NaN",
                Float.isNaN(new AnimTrack().nearestKeyTime(1f)));
        AnimTrack tr = new AnimTrack();
        put(tr, 0f, 0f, AnimTrack.EASE_LINEAR);
        put(tr, 1f, 10f, AnimTrack.EASE_LINEAR);
        put(tr, 2f, 20f, AnimTrack.EASE_LINEAR);
        check("4 0.4→0、0.6→1、恰在 1.0→1",
                tr.nearestKeyTime(0.4f) == 0f && tr.nearestKeyTime(0.6f) == 1f
                        && tr.nearestKeyTime(1f) == 1f);
        // 注意 1.5 与 1、2 都等距（等距规则见下一条），这里用 1.6 验证"更近的后一个键"
        check("4 1.2→1、1.6→2、100→2、-3→首键 0",
                tr.nearestKeyTime(1.2f) == 1f && tr.nearestKeyTime(1.6f) == 2f
                        && tr.nearestKeyTime(100f) == 2f && tr.nearestKeyTime(-3f) == 0f);
        AnimTrack tie = new AnimTrack();
        put(tie, 0f, 0f, AnimTrack.EASE_LINEAR);
        put(tie, 1f, 10f, AnimTrack.EASE_LINEAR);
        check("4 等距 0.5 取靠前的键 0；NaN 输入返回 NaN 不崩",
                tie.nearestKeyTime(0.5f) == 0f && Float.isNaN(tr.nearestKeyTime(Float.NaN)));
    }

    /* ------------------------------------------------------------ 第 5 组 */

    private static void testSampleEmptyAndSingle() {
        AnimTrack empty = new AnimTrack();
        check("5 空轨道 sample(0) 与 sample(-1) 都返回 null",
                empty.sample(0f) == null && empty.sample(-1f) == null);

        AnimTrack tr = new AnimTrack();
        tr.putKey(1f, v(1f, 2f, 3f), v(10f, 20f, 30f), v(2f, 2f, 2f), AnimTrack.EASE_SMOOTH);
        Vec3[] a = tr.sample(0f);
        check("5 单键：首键前取该键值（三个量都查）",
                a != null && a.length == 3 && nearV(a[0], 1f, 2f, 3f) && nearV(a[1], 10f, 20f, 30f)
                        && nearV(a[2], 2f, 2f, 2f));
        Vec3[] b = tr.sample(1f);
        Vec3[] c = tr.sample(5f);
        Vec3[] d = tr.sample(Float.NaN);
        check("5 单键：恰在键上 / 末键后 / sample(NaN) 都取该键值",
                b != null && c != null && d != null && nearV(b[0], 1f, 2f, 3f)
                        && nearV(c[0], 1f, 2f, 3f) && nearV(d[0], 1f, 2f, 3f));
        Vec3[] e = tr.sample(1f);
        check("5 每次采样都返回新数组、新 Vec3，不与关键帧共享对象",
                e != b && e[0] != b[0] && e[0] != tr.keys.get(0).pos
                        && e[1] != tr.keys.get(0).rot && e[2] != tr.keys.get(0).scale);
    }

    /* ------------------------------------------------------------ 第 6 组 */

    private static void testSampleClamp() {
        AnimTrack tr = new AnimTrack();
        tr.putKey(1f, v(0f, 0f, 0f), v(0f, 0f, 0f), v(1f, 1f, 1f), AnimTrack.EASE_LINEAR);
        tr.putKey(3f, v(10f, 0f, 0f), v(100f, 0f, 0f), v(3f, 3f, 3f), AnimTrack.EASE_LINEAR);
        check("6 首键前（0 / -5 / -Inf）取首键值；恰在首键也取首键值",
                nearV(tr.sample(0f)[0], 0f, 0f, 0f) && nearV(tr.sample(-5f)[0], 0f, 0f, 0f)
                        && nearV(tr.sample(Float.NEGATIVE_INFINITY)[0], 0f, 0f, 0f)
                        && nearV(tr.sample(1f)[0], 0f, 0f, 0f));
        check("6 末键后（5 / +Inf）取末键值；恰在末键也取末键值",
                nearV(tr.sample(5f)[0], 10f, 0f, 0f)
                        && nearV(tr.sample(Float.POSITIVE_INFINITY)[0], 10f, 0f, 0f)
                        && nearV(tr.sample(3f)[0], 10f, 0f, 0f));
        Vec3[] mid = tr.sample(2f);
        check("6 线性中点：位置 (5,0,0)、旋转 (50,0,0)、缩放 (2,2,2)",
                mid != null && mid.length == 3 && nearV(mid[0], 5f, 0f, 0f)
                        && nearV(mid[1], 50f, 0f, 0f) && nearV(mid[2], 2f, 2f, 2f));
        check("6 线性 1/4 处位置 x=2.5；采样结果不与关键帧共享 Vec3",
                nearV(tr.sample(1.5f)[0], 2.5f, 0f, 0f) && mid[0] != tr.keys.get(0).pos
                        && mid[0] != tr.keys.get(1).pos);
    }

    /* ------------------------------------------------------------ 第 7 组 */

    private static void testEaseLinear() {
        check("7 applyEase(LINEAR, 0 / 0.25 / 0.5 / 1) = 0 / 0.25 / 0.5 / 1",
                AnimTrack.applyEase(AnimTrack.EASE_LINEAR, 0f) == 0f
                        && eq(AnimTrack.applyEase(AnimTrack.EASE_LINEAR, 0.25f), 0.25f)
                        && AnimTrack.applyEase(AnimTrack.EASE_LINEAR, 0.5f) == 0.5f
                        && AnimTrack.applyEase(AnimTrack.EASE_LINEAR, 1f) == 1f);
        check("7 applyEase 越界夹取：-1→0、2→1、NaN→0",
                AnimTrack.applyEase(AnimTrack.EASE_LINEAR, -1f) == 0f
                        && AnimTrack.applyEase(AnimTrack.EASE_LINEAR, 2f) == 1f
                        && AnimTrack.applyEase(AnimTrack.EASE_LINEAR, Float.NaN) == 0f);
        check("7 未知 ease 按线性：99@0.3 → 0.3、-5@0.7 → 0.7",
                eq(AnimTrack.applyEase(99, 0.3f), 0.3f) && eq(AnimTrack.applyEase(-5, 0.7f), 0.7f));
        AnimTrack tr = new AnimTrack();
        tr.putKey(0f, v(0f, 0f, 0f), v(0f, 0f, 0f), v(1f, 1f, 1f), 99);
        tr.putKey(2f, v(10f, 0f, 0f), v(0f, 0f, 0f), v(1f, 1f, 1f), 99);
        check("7 轨道里未知 ease 的段也按线性：0.5 处 x=2.5",
                eq(tr.sample(0.5f)[0].x, 2.5f));
    }

    /* ------------------------------------------------------------ 第 8 组 */

    private static void testEaseSmooth() {
        check("8 applyEase(SMOOTH, 0)=0、1=1；越界 -1→0、2→1",
                AnimTrack.applyEase(AnimTrack.EASE_SMOOTH, 0f) == 0f
                        && AnimTrack.applyEase(AnimTrack.EASE_SMOOTH, 1f) == 1f
                        && AnimTrack.applyEase(AnimTrack.EASE_SMOOTH, -1f) == 0f
                        && AnimTrack.applyEase(AnimTrack.EASE_SMOOTH, 2f) == 1f);
        check("8 applyEase(SMOOTH, 0.5)=0.5、0.25=0.15625、0.75=0.84375",
                eq(AnimTrack.applyEase(AnimTrack.EASE_SMOOTH, 0.5f), 0.5f)
                        && eq(AnimTrack.applyEase(AnimTrack.EASE_SMOOTH, 0.25f), 0.15625f)
                        && eq(AnimTrack.applyEase(AnimTrack.EASE_SMOOTH, 0.75f), 0.84375f));
        AnimTrack tr = new AnimTrack();
        tr.putKey(0f, v(0f, 0f, 0f), v(0f, 0f, 0f), v(1f, 1f, 1f), AnimTrack.EASE_SMOOTH);
        tr.putKey(2f, v(10f, 0f, 0f), v(0f, 0f, 0f), v(1f, 1f, 1f), AnimTrack.EASE_SMOOTH);
        check("8 smooth 段采样：0.5→1.5625、1.0→5、1.5→8.4375",
                eqTol(tr.sample(0.5f)[0].x, 1.5625f, 1e-4f)
                        && eqTol(tr.sample(1f)[0].x, 5f, 1e-4f)
                        && eqTol(tr.sample(1.5f)[0].x, 8.4375f, 1e-4f));
        check("8 smooth 段端点：0→0、2→10",
                eqTol(tr.sample(0f)[0].x, 0f, 1e-6f) && eqTol(tr.sample(2f)[0].x, 10f, 1e-6f));
    }

    /* ------------------------------------------------------------ 第 9 组 */

    private static void testEaseStep() {
        check("9 applyEase(STEP, 0 / 0.5 / 0.999)=0、1=1",
                AnimTrack.applyEase(AnimTrack.EASE_STEP, 0f) == 0f
                        && AnimTrack.applyEase(AnimTrack.EASE_STEP, 0.5f) == 0f
                        && AnimTrack.applyEase(AnimTrack.EASE_STEP, 0.999f) == 0f
                        && AnimTrack.applyEase(AnimTrack.EASE_STEP, 1f) == 1f);
        AnimTrack tr = new AnimTrack();
        tr.putKey(0f, v(0f, 0f, 0f), v(0f, 0f, 0f), v(1f, 1f, 1f), AnimTrack.EASE_STEP);
        tr.putKey(2f, v(10f, 0f, 0f), v(0f, 0f, 0f), v(1f, 1f, 1f), AnimTrack.EASE_STEP);
        check("9 step 段：0.5 / 1.0 / 1.999 都取前值 0",
                eqTol(tr.sample(0.5f)[0].x, 0f, 1e-6f) && eqTol(tr.sample(1f)[0].x, 0f, 1e-6f)
                        && eqTol(tr.sample(1.999f)[0].x, 0f, 1e-6f));
        check("9 step 段：恰在下一键 2.0 跳到 10，之后 3.0 仍是 10",
                eqTol(tr.sample(2f)[0].x, 10f, 1e-6f) && eqTol(tr.sample(3f)[0].x, 10f, 1e-6f));
    }

    /* ------------------------------------------------------------ 第 10 组 */

    private static void testPerKeyEase() {
        // 0→1 段用键0的 STEP；1→2 段用键1的 SMOOTH；2→4 段用键2的 LINEAR；末键 ease 不应被用到
        Vec3 zero = v(0f, 0f, 0f);
        Vec3 one = v(1f, 1f, 1f);
        AnimTrack tr = new AnimTrack();
        tr.putKey(0f, v(0f, 0f, 0f), zero, one, AnimTrack.EASE_STEP);
        tr.putKey(1f, v(10f, 0f, 0f), zero, one, AnimTrack.EASE_SMOOTH);
        tr.putKey(2f, v(20f, 0f, 0f), zero, one, AnimTrack.EASE_LINEAR);
        tr.putKey(4f, v(40f, 0f, 0f), zero, one, AnimTrack.EASE_STEP);
        check("10 0→1 段用键0的 STEP：0.5 与 0.9 处 x=0",
                eqTol(tr.sample(0.5f)[0].x, 0f, 1e-6f) && eqTol(tr.sample(0.9f)[0].x, 0f, 1e-6f));
        check("10 1→2 段用键1的 SMOOTH：1.25→11.5625、1.5→15",
                eqTol(tr.sample(1.25f)[0].x, 11.5625f, 1e-4f)
                        && eqTol(tr.sample(1.5f)[0].x, 15f, 1e-4f));
        check("10 2→4 段用键2的 LINEAR：3.0→30；恰在中间键 1.0 取键1值 10",
                eqTol(tr.sample(3f)[0].x, 30f, 1e-4f) && eqTol(tr.sample(1f)[0].x, 10f, 1e-6f));

        // 前一个键 LINEAR、后一个键 STEP：中间段按 LINEAR 走（明确用前一个键的 ease）
        AnimTrack tr2 = new AnimTrack();
        tr2.putKey(0f, v(0f, 0f, 0f), zero, one, AnimTrack.EASE_LINEAR);
        tr2.putKey(2f, v(10f, 0f, 0f), zero, one, AnimTrack.EASE_STEP);
        check("10 段按前一个键的 ease：前 LINEAR 后 STEP，中段 1.0 处 x=5",
                eqTol(tr2.sample(1f)[0].x, 5f, 1e-5f));
    }

    /* ------------------------------------------------------------ 第 11 组 */

    private static void testBoundary() {
        // 负时间夹到 0（保持 t >= 0 的不变量）
        AnimTrack tr = new AnimTrack();
        check("11 putKey(-1) 是新增且夹到 t=0；再 putKey(0) 与它同刻 → 覆盖、size=1、值更新为 7",
                !put(tr, -1f, 5f, AnimTrack.EASE_LINEAR) && tr.size() == 1
                        && tr.keys.get(0).t == 0f
                        && put(tr, 0f, 7f, AnimTrack.EASE_LINEAR) && tr.size() == 1
                        && eq(tr.keys.get(0).pos.x, 7f));
        AnimTrack nan = new AnimTrack();
        check("11 putKey(NaN) 不崩并落到 t=0",
                !nan.putKey(Float.NaN, v(3f, 0f, 0f), v(0f, 0f, 0f), v(1f, 1f, 1f), AnimTrack.EASE_LINEAR)
                        && nan.size() == 1 && nan.keys.get(0).t == 0f);
        AnimTrack keys = new AnimTrack();
        put(keys, 0f, 0f, AnimTrack.EASE_LINEAR);
        put(keys, 1f, 10f, AnimTrack.EASE_LINEAR);
        check("11 sample(-100) 与 sample(NaN) 取首键；sample(±Inf) 取首/末键",
                nearV(keys.sample(-100f)[0], 0f, 0f, 0f)
                        && nearV(keys.sample(Float.NaN)[0], 0f, 0f, 0f)
                        && nearV(keys.sample(Float.POSITIVE_INFINITY)[0], 10f, 0f, 0f)
                        && nearV(keys.sample(Float.NEGATIVE_INFINITY)[0], 0f, 0f, 0f));
        check("11 nearestKeyTime(NaN) 返回 NaN；applyEase 各模式 NaN 都返回 0 不崩",
                Float.isNaN(keys.nearestKeyTime(Float.NaN))
                        && AnimTrack.applyEase(AnimTrack.EASE_LINEAR, Float.NaN) == 0f
                        && AnimTrack.applyEase(AnimTrack.EASE_SMOOTH, Float.NaN) == 0f
                        && AnimTrack.applyEase(AnimTrack.EASE_STEP, Float.NaN) == 0f);
        AnimTrack nully = new AnimTrack();
        boolean nullOk = true;
        try {
            nullOk = !nully.putKey(0f, null, null, null, AnimTrack.EASE_LINEAR)
                    && nully.sample(0f) != null;
        } catch (Throwable t) {
            nullOk = false;
        }
        check("11 putKey 传 null Vec3 不崩且能采样", nullOk);
    }

    /* ------------------------------------------------------------ 第 12 组 */

    private static void testCopy() {
        AnimTrack tr = new AnimTrack();
        tr.putKey(0f, v(1f, 2f, 3f), v(4f, 5f, 6f), v(7f, 8f, 9f), AnimTrack.EASE_SMOOTH);
        tr.putKey(2f, v(10f, 20f, 30f), v(40f, 50f, 60f), v(70f, 80f, 90f), AnimTrack.EASE_STEP);
        AnimTrack cp = tr.copy();
        AnimTrack.Key sk = tr.keys.get(0);
        AnimTrack.Key ck = cp.keys.get(0);
        check("12 copy：size 相同，Key 是新对象，pos/rot/scale 都是新 Vec3",
                cp.size() == 2 && cp.keys.get(0) != tr.keys.get(0) && cp.keys.get(1) != tr.keys.get(1)
                        && ck.pos != sk.pos && ck.rot != sk.rot && ck.scale != sk.scale);
        check("12 copy：值（t/pos/rot/scale/ease）与原来一致",
                ck.t == 0f && nearV(ck.pos, 1f, 2f, 3f) && nearV(ck.rot, 4f, 5f, 6f)
                        && nearV(ck.scale, 7f, 8f, 9f) && ck.ease == AnimTrack.EASE_SMOOTH);

        // 改副本的键不影响原轨道
        ck.pos = v(99f, 99f, 99f);
        ck.ease = AnimTrack.EASE_STEP;
        check("12 改副本的键不影响原轨道的值和 ease",
                nearV(tr.keys.get(0).pos, 1f, 2f, 3f) && tr.keys.get(0).ease == AnimTrack.EASE_SMOOTH);
        cp.putKey(9f, v(9f, 9f, 9f), v(0f, 0f, 0f), v(1f, 1f, 1f), AnimTrack.EASE_LINEAR);
        boolean sizeAfterAdd = cp.size() == 3;
        cp.removeKeyAt(2f);
        check("12 副本增删键不影响原轨道",
                sizeAfterAdd && tr.size() == 2 && cp.size() == 2
                        && order(tr, new float[] { 0f, 2f }));

        // 原轨道改动（clear）不影响之前拷出去的副本；副本采样仍按原值
        AnimTrack cp2 = tr.copy();
        tr.clear();
        Vec3[] s = cp2.sample(1f);
        check("12 原轨道 clear 后副本仍在且采样正常（中点 (5.5,11,16.5)/(22,27.5,33)/(38.5,44,49.5)）",
                tr.isEmpty() && cp2.size() == 2 && s != null
                        && nearV(s[0], 5.5f, 11f, 16.5f) && nearV(s[1], 22f, 27.5f, 33f)
                        && nearV(s[2], 38.5f, 44f, 49.5f));
        AnimTrack ec = new AnimTrack().copy();
        check("12 空轨道 copy 得到空轨道", ec != null && ec.isEmpty() && ec.sample(0f) == null);
    }

    /* ------------------------------------------------------------ 第 13 组 */

    private static void testClear() {
        AnimTrack tr = new AnimTrack();
        put(tr, 0f, 0f, AnimTrack.EASE_LINEAR);
        put(tr, 1f, 10f, AnimTrack.EASE_LINEAR);
        put(tr, 2f, 20f, AnimTrack.EASE_LINEAR);
        tr.clear();
        check("13 clear 后：isEmpty、size=0、sample=null、nearest=NaN",
                tr.isEmpty() && tr.size() == 0 && tr.sample(0.5f) == null
                        && Float.isNaN(tr.nearestKeyTime(0.5f)));
        // clear 之后还能继续用
        boolean reuse = !put(tr, 1f, 5f, AnimTrack.EASE_LINEAR) && tr.size() == 1
                && eq(tr.keys.get(0).pos.x, 5f);
        AnimTrack empty = new AnimTrack();
        empty.clear();
        check("13 clear 后可复用；空轨道 clear 不崩且仍为空", reuse && empty.isEmpty());
    }

    /* ------------------------------------------------------------ 测试工具 */

    private static Vec3 v(float x, float y, float z) {
        return new Vec3(x, y, z);
    }

    /** 只关心时间轴位置和 ease 时用的快捷 putKey：pos=(x,0,0)，rot=0，scale=1。返回 putKey 的返回值。 */
    private static boolean put(AnimTrack tr, float t, float x, int ease) {
        return tr.putKey(t, new Vec3(x, 0f, 0f), new Vec3(0f, 0f, 0f), new Vec3(1f, 1f, 1f), ease);
    }

    /** 关键帧时间序列是否等于期望（按顺序逐个比较，容差 1e-5）。 */
    private static boolean order(AnimTrack tr, float[] expected) {
        if (tr.size() != expected.length) return false;
        for (int i = 0; i < expected.length; i++) {
            if (Math.abs(tr.keys.get(i).t - expected[i]) > 1e-5f) return false;
        }
        return true;
    }

    private static boolean eq(float a, float b) {
        return Math.abs(a - b) <= 1e-6f;
    }

    private static boolean eqTol(float a, float b, float tol) {
        return Math.abs(a - b) <= tol;
    }

    private static boolean nearV(Vec3 v, float x, float y, float z) {
        return v != null && Math.abs(v.x - x) <= 1e-5f
                && Math.abs(v.y - y) <= 1e-5f && Math.abs(v.z - z) <= 1e-5f;
    }

    private static boolean nearV(Vec3 v, Vec3 other) {
        return other != null && nearV(v, other.x, other.y, other.z);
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
