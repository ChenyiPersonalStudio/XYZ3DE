import cn.cyps.xyz3d.ui.TimelineView;

/**
 * TimelineView 静态数学函数的纯 JVM 测试（不实例化 View、不依赖 android 运行环境）。
 *
 * 为什么单独测：时间轴最容易错的是边界（负时间、超时长、0 时长、x 越界、刻度档位、关键帧命中），
 * 这些在手机上靠肉眼拖一下根本看不出来，先把映射钉死：
 * clampTime 夹到 [0,duration]；timeToX/xToTime 互为逆映射；duration<=0 不除零；tickStep 四个档位；
 * v0.12 新增 nearestKeyIndex：命中半径（含边界）、多键取最近、等距取小下标、空/null/NaN/负 tol 不崩。
 *
 * 注意：TimelineView 继承 android.view.View，跑测试时 classpath 要带 android-all.jar（只加载类，不实例化）。
 * 运行：java -cp "$OUT:$DST/android-all.jar" TimelineMathTest
 */
public final class TimelineMathTest {

    private static final float EPS = 1e-3f;
    private static final float LEFT = 10f;
    private static final float RIGHT = 110f;
    private static final float DUR = 10f;

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · timeline-math 测试 ==");

        try {
            testClamp();
        } catch (Throwable t) {
            failGroup("clampTime", t);
        }
        try {
            testMapping();
        } catch (Throwable t) {
            failGroup("timeToX / xToTime", t);
        }
        try {
            testDegenerate();
        } catch (Throwable t) {
            failGroup("退化输入", t);
        }
        try {
            testTickStep();
        } catch (Throwable t) {
            failGroup("tickStep", t);
        }
        try {
            testNearestKey();
        } catch (Throwable t) {
            failGroup("nearestKeyIndex", t);
        }
        try {
            testClampZoom();
        } catch (Throwable t) {
            failGroup("clampZoom", t);
        }
        try {
            testViewSpan();
        } catch (Throwable t) {
            failGroup("viewSpan", t);
        }
        try {
            testClampViewStart();
        } catch (Throwable t) {
            failGroup("clampViewStart", t);
        }
        try {
            testWindowMapping();
        } catch (Throwable t) {
            failGroup("6 参 timeToX / xToTime", t);
        }
        try {
            testWindowDegenerate();
        } catch (Throwable t) {
            failGroup("6 参退化输入", t);
        }

        System.out.println("----------------------------------------");
        System.out.println("合计: PASS " + passed + " / FAIL " + failed);
        if (failed > 0) {
            System.out.println("有失败用例，退出码 1");
            System.exit(1);
        }
        System.out.println("全部通过");
    }

    /* ---------------------------------------------------------------- 分组 */

    /** clampTime：负值/0、正常、超时长、NaN、非法 duration 都要稳 */
    private static void testClamp() {
        check("clampTime 负值与 0 夹到 0（含 -Infinity）",
                near(TimelineView.clampTime(-1f, 5f), 0f)
                        && near(TimelineView.clampTime(-0.001f, 5f), 0f)
                        && near(TimelineView.clampTime(0f, 5f), 0f)
                        && near(TimelineView.clampTime(Float.NEGATIVE_INFINITY, 5f), 0f));
        check("clampTime 区间内原样返回（2.5 / 恰好等于 duration）",
                near(TimelineView.clampTime(2.5f, 5f), 2.5f)
                        && near(TimelineView.clampTime(5f, 5f), 5f));
        check("clampTime 超时长夹到 duration（含 +Infinity）",
                near(TimelineView.clampTime(7f, 5f), 5f)
                        && near(TimelineView.clampTime(Float.POSITIVE_INFINITY, 5f), 5f));
        check("clampTime 时间 NaN → 0 且结果有限",
                near(TimelineView.clampTime(Float.NaN, 5f), 0f)
                        && finite(TimelineView.clampTime(Float.NaN, 5f)));
        check("clampTime duration <= 0 / NaN → 0（不返回 NaN）",
                near(TimelineView.clampTime(1f, 0f), 0f)
                        && near(TimelineView.clampTime(1f, -3f), 0f)
                        && near(TimelineView.clampTime(2f, Float.NaN), 0f)
                        && near(TimelineView.clampTime(Float.NaN, Float.NaN), 0f));
    }

    /** timeToX / xToTime：端点、中点、越界夹取、双向往返、NaN */
    private static void testMapping() {
        check("timeToX 0 → left，5 → 60，duration → right",
                near(TimelineView.timeToX(0f, DUR, LEFT, RIGHT), LEFT)
                        && near(TimelineView.timeToX(5f, DUR, LEFT, RIGHT), 60f)
                        && near(TimelineView.timeToX(DUR, DUR, LEFT, RIGHT), RIGHT));
        check("timeToX 时间越界夹到两端",
                near(TimelineView.timeToX(-2f, DUR, LEFT, RIGHT), LEFT)
                        && near(TimelineView.timeToX(99f, DUR, LEFT, RIGHT), RIGHT));
        check("xToTime left → 0，中点 60 → 5，right → duration",
                near(TimelineView.xToTime(LEFT, DUR, LEFT, RIGHT), 0f)
                        && near(TimelineView.xToTime(60f, DUR, LEFT, RIGHT), 5f)
                        && near(TimelineView.xToTime(RIGHT, DUR, LEFT, RIGHT), DUR));
        check("xToTime 的 x 越界夹到 0..duration",
                near(TimelineView.xToTime(-50f, DUR, LEFT, RIGHT), 0f)
                        && near(TimelineView.xToTime(999f, DUR, LEFT, RIGHT), DUR));
        float[] samples = { 0f, 0.5f, 1.25f, 3.3f, 7.5f, 10f };
        boolean rt = true;
        for (int i = 0; i < samples.length; i++) {
            float x = TimelineView.timeToX(samples[i], DUR, LEFT, RIGHT);
            if (!near(TimelineView.xToTime(x, DUR, LEFT, RIGHT), samples[i])) {
                rt = false;
            }
        }
        check("timeToX → xToTime 往返 6 个采样点（含 0 与 duration）", rt);
        float[] xs = { 10f, 35f, 60f, 85f, 110f };
        boolean rt2 = true;
        for (int i = 0; i < xs.length; i++) {
            float t = TimelineView.xToTime(xs[i], DUR, LEFT, RIGHT);
            if (!near(TimelineView.timeToX(t, DUR, LEFT, RIGHT), xs[i])) {
                rt2 = false;
            }
        }
        check("xToTime → timeToX 往返 5 个 x 采样点", rt2);
        check("xToTime(NaN x) → 0 且有限（不产生 NaN）",
                near(TimelineView.xToTime(Float.NaN, DUR, LEFT, RIGHT), 0f)
                        && finite(TimelineView.xToTime(Float.NaN, DUR, LEFT, RIGHT)));
    }

    /** 退化：duration=0 / 负数 / NaN / left==right 都不能除零、不能出 NaN */
    private static void testDegenerate() {
        check("duration = 0：timeToX → left，xToTime → 0（不除零）",
                near(TimelineView.timeToX(2f, 0f, LEFT, RIGHT), LEFT)
                        && near(TimelineView.xToTime(60f, 0f, LEFT, RIGHT), 0f));
        check("duration 负数 / NaN：timeToX → left，xToTime → 0（不除零）",
                near(TimelineView.timeToX(2f, -5f, LEFT, RIGHT), LEFT)
                        && near(TimelineView.xToTime(60f, -5f, LEFT, RIGHT), 0f)
                        && near(TimelineView.timeToX(2f, Float.NaN, LEFT, RIGHT), LEFT)
                        && near(TimelineView.xToTime(60f, Float.NaN, LEFT, RIGHT), 0f));
        check("left == right 退化：timeToX → left，xToTime → 0，不出 NaN",
                near(TimelineView.timeToX(2f, DUR, 50f, 50f), 50f)
                        && near(TimelineView.xToTime(50f, DUR, 50f, 50f), 0f)
                        && finite(TimelineView.xToTime(80f, DUR, 50f, 50f)));
    }

    /** tickStep：四个档位 + 边界 + 负数/NaN */
    private static void testTickStep() {
        check("tickStep：duration <= 3 → 0.5（0 / 0.5 / 3）",
                same(TimelineView.tickStep(0f), 0.5f)
                        && same(TimelineView.tickStep(0.5f), 0.5f)
                        && same(TimelineView.tickStep(3f), 0.5f));
        check("tickStep：(3, 8] → 1（3.01 / 8）",
                same(TimelineView.tickStep(3.01f), 1f)
                        && same(TimelineView.tickStep(8f), 1f));
        check("tickStep：(8, 20] → 2（8.01 / 20）",
                same(TimelineView.tickStep(8.01f), 2f)
                        && same(TimelineView.tickStep(20f), 2f));
        check("tickStep：> 20 → 5（20.01 / 120）",
                same(TimelineView.tickStep(20.01f), 5f)
                        && same(TimelineView.tickStep(120f), 5f));
        check("tickStep：负数 / NaN → 0.5（不崩，结果有限）",
                same(TimelineView.tickStep(-3f), 0.5f)
                        && same(TimelineView.tickStep(Float.NaN), 0.5f));
    }

    /**
     * nearestKeyIndex（v0.12）：命中 / 边界 / 空 / 多键取最近 / 等距 / 坏输入。
     * 下面统一用 duration=4、left=10、right=110：1 秒 = 25px，2 秒在 x=60。
     */
    private static void testNearestKey() {
        float[] one = { 2f };
        check("nearestKeyIndex 命中单键：x 正好在键上 → 0",
                TimelineView.nearestKeyIndex(60f, one, 4f, LEFT, RIGHT, 10f) == 0);
        check("nearestKeyIndex 命中边界：±tol 含等号，超出 0.01px 不命中",
                TimelineView.nearestKeyIndex(70f, one, 4f, LEFT, RIGHT, 10f) == 0
                        && TimelineView.nearestKeyIndex(50f, one, 4f, LEFT, RIGHT, 10f) == 0
                        && TimelineView.nearestKeyIndex(70.01f, one, 4f, LEFT, RIGHT, 10f) == -1
                        && TimelineView.nearestKeyIndex(49.99f, one, 4f, LEFT, RIGHT, 10f) == -1);
        check("nearestKeyIndex null / 空数组 → -1",
                TimelineView.nearestKeyIndex(60f, null, 4f, LEFT, RIGHT, 10f) == -1
                        && TimelineView.nearestKeyIndex(60f, new float[0], 4f, LEFT, RIGHT, 10f) == -1);
        float[] three = { 0.5f, 2f, 3.5f };
        check("nearestKeyIndex 多键取最近（x=23 / 58 / 98 → 0 / 1 / 2）",
                TimelineView.nearestKeyIndex(23f, three, 4f, LEFT, RIGHT, 10f) == 0
                        && TimelineView.nearestKeyIndex(58f, three, 4f, LEFT, RIGHT, 10f) == 1
                        && TimelineView.nearestKeyIndex(98f, three, 4f, LEFT, RIGHT, 10f) == 2);
        float[] close = { 2f, 2.5f };
        check("nearestKeyIndex 两个键都在范围内时取更近的（x=61→0，x=70→1）",
                TimelineView.nearestKeyIndex(61f, close, 4f, LEFT, RIGHT, 10f) == 0
                        && TimelineView.nearestKeyIndex(70f, close, 4f, LEFT, RIGHT, 10f) == 1);
        float[] tie = { 1f, 3f };
        check("nearestKeyIndex 等距时取下标小的（x=60 到 1s 与 3s 都是 25px → 0）",
                TimelineView.nearestKeyIndex(60f, tie, 4f, LEFT, RIGHT, 30f) == 0);
        check("nearestKeyIndex 离所有键都超过 tol → -1",
                TimelineView.nearestKeyIndex(60f, new float[] { 0f, 4f }, 4f, LEFT, RIGHT, 10f) == -1);
        check("nearestKeyIndex NaN 键跳过，只命中好键",
                TimelineView.nearestKeyIndex(60f, new float[] { Float.NaN, 2f }, 4f, LEFT, RIGHT, 10f) == 1
                        && TimelineView.nearestKeyIndex(60f, new float[] { Float.NaN }, 4f, LEFT, RIGHT, 10f) == -1);
        check("nearestKeyIndex x 为 NaN → -1（不崩）",
                TimelineView.nearestKeyIndex(Float.NaN, one, 4f, LEFT, RIGHT, 10f) == -1);
        check("nearestKeyIndex tol 负数 → -1；tol=0 只认像素精确相等",
                TimelineView.nearestKeyIndex(60f, one, 4f, LEFT, RIGHT, -1f) == -1
                        && TimelineView.nearestKeyIndex(60f, one, 4f, LEFT, RIGHT, 0f) == 0
                        && TimelineView.nearestKeyIndex(60.5f, one, 4f, LEFT, RIGHT, 0f) == -1);
        check("nearestKeyIndex duration<=0 不除零：键都贴在 left，x=left 命中 0，远处 -1",
                TimelineView.nearestKeyIndex(LEFT, new float[] { 0f, 1f }, 0f, LEFT, RIGHT, 10f) == 0
                        && TimelineView.nearestKeyIndex(LEFT + 50f, new float[] { 0f, 1f }, 0f, LEFT, RIGHT, 10f) == -1);
        check("nearestKeyIndex 越界键按 timeToX 夹到 right 后仍可命中",
                TimelineView.nearestKeyIndex(RIGHT, new float[] { 12f }, 10f, LEFT, RIGHT, 10f) == 0
                        && TimelineView.nearestKeyIndex(RIGHT - 9f, new float[] { 12f }, 10f, LEFT, RIGHT, 10f) == 0);
    }

    /* ---------------------------------------------------------------- v0.13 缩放窗口 */

    /** clampZoom：[1,8]，NaN → 1，越界夹取，±Infinity 有定义 */
    private static void testClampZoom() {
        check("clampZoom 区间内原样返回（1 / 2.5 / 4 / 8）",
                same(TimelineView.clampZoom(1f), 1f)
                        && same(TimelineView.clampZoom(2.5f), 2.5f)
                        && same(TimelineView.clampZoom(4f), 4f)
                        && same(TimelineView.clampZoom(8f), 8f));
        check("clampZoom 小于 1 夹到 1（0.2 / 0 / -3）",
                same(TimelineView.clampZoom(0.2f), 1f)
                        && same(TimelineView.clampZoom(0f), 1f)
                        && same(TimelineView.clampZoom(-3f), 1f));
        check("clampZoom 大于 8 夹到 8（8.01 / 20）",
                same(TimelineView.clampZoom(8.01f), 8f)
                        && same(TimelineView.clampZoom(20f), 8f));
        check("clampZoom NaN → 1", same(TimelineView.clampZoom(Float.NaN), 1f));
        check("clampZoom ±Infinity → 1 / 8",
                same(TimelineView.clampZoom(Float.NEGATIVE_INFINITY), 1f)
                        && same(TimelineView.clampZoom(Float.POSITIVE_INFINITY), 8f));
    }

    /** viewSpan = duration / clampZoom(zoom)；时长非法/NaN → 0；结果有限非负 */
    private static void testViewSpan() {
        check("viewSpan：10s / zoom=1 → 10",
                near(TimelineView.viewSpan(10f, 1f), 10f));
        check("viewSpan：10s / zoom=2 → 5，zoom=4 → 2.5，zoom=8 → 1.25",
                near(TimelineView.viewSpan(10f, 2f), 5f)
                        && near(TimelineView.viewSpan(10f, 4f),2.5f)
                        && near(TimelineView.viewSpan(10f, 8f), 1.25f));
        check("viewSpan 非法 zoom 先夹取：0.2 → 10，20 → 1.25，NaN → 10",
                near(TimelineView.viewSpan(10f, 0.2f), 10f)
                        && near(TimelineView.viewSpan(10f, 20f), 1.25f)
                        && near(TimelineView.viewSpan(10f, Float.NaN), 10f));
        check("viewSpan duration <= 0 / NaN → 0（不返回 NaN/负数）",
                same(TimelineView.viewSpan(0f, 2f), 0f)
                        && same(TimelineView.viewSpan(-5f, 2f), 0f)
                        && same(TimelineView.viewSpan(Float.NaN, 2f), 0f)
                        && same(TimelineView.viewSpan(0f, Float.NaN), 0f));
        check("viewSpan 结果有限且非负（各种坏输入）",
                finite(TimelineView.viewSpan(10f, Float.POSITIVE_INFINITY))
                        && finite(TimelineView.viewSpan(10f, Float.NEGATIVE_INFINITY))
                        && TimelineView.viewSpan(10f, 8f) > 0f
                        && TimelineView.viewSpan(-1f, 8f) == 0f);
    }

    /** clampViewStart：[0, max(0, duration - span)]；NaN/负 → 0；时长非法 → 0 */
    private static void testClampViewStart() {
        check("clampViewStart zoom=1：起点只能是 0（0 / 2 / -1 / 9 都 → 0）",
                same(TimelineView.clampViewStart(0f, 10f, 1f), 0f)
                        && same(TimelineView.clampViewStart(2f, 10f, 1f), 0f)
                        && same(TimelineView.clampViewStart(-1f, 10f, 1f), 0f)
                        && same(TimelineView.clampViewStart(9f, 10f, 1f), 0f));
        check("clampViewStart zoom=2（span=5，max=5）：2 原样、5 贴右、7 夹 5、-1 夹 0",
                near(TimelineView.clampViewStart(2f, 10f, 2f), 2f)
                        && near(TimelineView.clampViewStart(5f, 10f, 2f), 5f)
                        && near(TimelineView.clampViewStart(7f, 10f, 2f), 5f)
                        && near(TimelineView.clampViewStart(-1f, 10f, 2f), 0f));
        check("clampViewStart zoom=8（span=1.25，max=8.75）：8.7 原样、9 夹 8.75、100 夹 8.75",
                near(TimelineView.clampViewStart(8.7f, 10f, 8f), 8.7f)
                        && near(TimelineView.clampViewStart(9f, 10f, 8f), 8.75f)
                        && near(TimelineView.clampViewStart(100f, 10f, 8f), 8.75f));
        check("clampViewStart NaN start → 0",
                same(TimelineView.clampViewStart(Float.NaN, 10f, 2f), 0f));
        check("clampViewStart 非法 duration → 0（0 / -3 / NaN）",
                same(TimelineView.clampViewStart(3f, 0f, 2f), 0f)
                        && same(TimelineView.clampViewStart(3f, -3f, 2f), 0f)
                        && same(TimelineView.clampViewStart(3f, Float.NaN, 2f), 0f));
        check("clampViewStart 非法 zoom 先夹取：zoom=0.1 → 起点 0；zoom=99 → 8.75 上界",
                same(TimelineView.clampViewStart(3f, 10f, 0.1f), 0f)
                        && near(TimelineView.clampViewStart(100f, 10f, 99f), 8.75f));
        check("clampViewStart 结果永远落在 [0, duration]",
                TimelineView.clampViewStart(-5f, 10f, 4f) >= 0f
                        && TimelineView.clampViewStart(999f, 10f, 4f) <= 10f
                        && finite(TimelineView.clampViewStart(Float.POSITIVE_INFINITY, 10f, 4f)));
    }

    /** 6 参 timeToX / xToTime：窗口 [2,6]（span=4）映射到 [10,110]，即 1 秒 = 25px */
    private static void testWindowMapping() {
        float winStart = 2f;
        float winSpan = 4f;
        check("窗口映射：timeToX 2→left，4→60，6→right",
                near(TimelineView.timeToX(2f, DUR, LEFT, RIGHT, winStart, winSpan), LEFT)
                        && near(TimelineView.timeToX(4f, DUR, LEFT, RIGHT, winStart, winSpan), 60f)
                        && near(TimelineView.timeToX(6f, DUR, LEFT, RIGHT, winStart, winSpan), RIGHT));
        check("窗口映射：xToTime left→2，60→4，right→6",
                near(TimelineView.xToTime(LEFT, DUR, LEFT, RIGHT, winStart, winSpan), 2f)
                        && near(TimelineView.xToTime(60f, DUR, LEFT, RIGHT, winStart, winSpan), 4f)
                        && near(TimelineView.xToTime(RIGHT, DUR, LEFT, RIGHT, winStart, winSpan), 6f));
        check("窗口外时间夹到窗口两端（0 → left，8 → right）",
                near(TimelineView.timeToX(0f, DUR, LEFT, RIGHT, winStart, winSpan), LEFT)
                        && near(TimelineView.timeToX(8f, DUR, LEFT, RIGHT, winStart, winSpan), RIGHT)
                        && near(TimelineView.timeToX(-3f, DUR, LEFT, RIGHT, winStart, winSpan), LEFT)
                        && near(TimelineView.timeToX(99f, DUR, LEFT, RIGHT, winStart, winSpan), RIGHT));
        check("窗口外 x 夹到窗口起点/终点时间（x=-50 → 2，x=999 → 6）",
                near(TimelineView.xToTime(-50f, DUR, LEFT, RIGHT, winStart, winSpan), 2f)
                        && near(TimelineView.xToTime(999f, DUR, LEFT, RIGHT, winStart, winSpan), 6f));
        float[] ts = { 2f, 2.5f, 3.3f, 4.7f, 5.99f, 6f };
        boolean rt = true;
        for (int i = 0; i < ts.length; i++) {
            float x = TimelineView.timeToX(ts[i], DUR, LEFT, RIGHT, winStart, winSpan);
            if (!near(TimelineView.xToTime(x, DUR, LEFT, RIGHT, winStart, winSpan), ts[i])) {
                rt = false;
            }
        }
        check("窗口内 timeToX → xToTime 往返 6 个采样点", rt);
        float[] xs = { 10f, 30f, 60f, 90f, 110f };
        boolean rt2 = true;
        for (int i = 0; i < xs.length; i++) {
            float t = TimelineView.xToTime(xs[i], DUR, LEFT, RIGHT, winStart, winSpan);
            if (!near(TimelineView.timeToX(t, DUR, LEFT, RIGHT, winStart, winSpan), xs[i])) {
                rt2 = false;
            }
        }
        check("窗口内 xToTime → timeToX 往返 5 个 x 采样点", rt2);

        // 整段窗口（viewStart=0, viewSpan=duration）应与旧 4 参完全一致
        float[] eqT = { 0f, 1.25f, 5f, 9.99f, 10f };
        boolean eq = true;
        for (int i = 0; i < eqT.length; i++) {
            float a = TimelineView.timeToX(eqT[i], DUR, LEFT, RIGHT);
            float b = TimelineView.timeToX(eqT[i], DUR, LEFT, RIGHT, 0f, DUR);
            if (!near(a, b)) eq = false;
        }
        float[] eqX = { 10f, 35f, 60f, 85f, 110f };
        for (int i = 0; i < eqX.length; i++) {
            float a = TimelineView.xToTime(eqX[i], DUR, LEFT, RIGHT);
            float b = TimelineView.xToTime(eqX[i], DUR, LEFT, RIGHT, 0f, DUR);
            if (!near(a, b)) eq = false;
        }
        check("zoom=1（viewStart=0, viewSpan=duration）6 参与旧 4 参结果完全一致", eq);

        // 另一窗口：zoom=4 → span=2.5，起点 7.5（窗口 [7.5,10]）
        check("zoom=4 窗口 [7.5,10] 映射：7.5→left，8.75→60，10→right",
                near(TimelineView.timeToX(7.5f, DUR, LEFT, RIGHT, 7.5f, 2.5f), LEFT)
                        && near(TimelineView.timeToX(8.75f, DUR, LEFT, RIGHT, 7.5f, 2.5f), 60f)
                        && near(TimelineView.timeToX(10f, DUR, LEFT, RIGHT, 7.5f, 2.5f), RIGHT));
        check("zoom=4 窗口：xToTime(60) → 8.75",
                near(TimelineView.xToTime(60f, DUR, LEFT, RIGHT, 7.5f, 2.5f), 8.75f));

        // 结果永不越过 [0, duration]
        check("6 参 xToTime 结果始终落在 [0, duration]",
                TimelineView.xToTime(LEFT, DUR, LEFT, RIGHT, 8.75f, 1.25f) <= DUR
                        && TimelineView.xToTime(RIGHT, DUR, LEFT, RIGHT, 8.75f, 1.25f) <= DUR
                        && TimelineView.xToTime(LEFT, DUR, LEFT, RIGHT, 8.75f, 1.25f) >= 0f);
    }

    /** 6 参退化输入：duration 非法、viewSpan 非法、NaN viewStart / x、left==right */
    private static void testWindowDegenerate() {
        check("6 参 duration<=0 / NaN：timeToX → left，xToTime → 0",
                near(TimelineView.timeToX(5f, 0f, LEFT, RIGHT, 2f, 4f), LEFT)
                        && near(TimelineView.xToTime(60f, 0f, LEFT, RIGHT, 2f, 4f), 0f)
                        && near(TimelineView.timeToX(5f, Float.NaN, LEFT, RIGHT, 2f, 4f), LEFT)
                        && near(TimelineView.xToTime(60f, Float.NaN, LEFT, RIGHT, 2f, 4f), 0f));
        check("viewSpan 非法（0 / -1 / NaN）退回整段 [0,duration]",
                near(TimelineView.timeToX(5f, DUR, LEFT, RIGHT, 3f, 0f), 60f)
                        && near(TimelineView.timeToX(5f, DUR, LEFT, RIGHT, 3f, -1f), 60f)
                        && near(TimelineView.timeToX(5f, DUR, LEFT, RIGHT, 3f, Float.NaN), 60f)
                        && near(TimelineView.xToTime(60f, DUR, LEFT, RIGHT, 3f, 0f), 5f)
                        && near(TimelineView.xToTime(60f, DUR, LEFT, RIGHT, 3f, -1f), 5f)
                        && near(TimelineView.xToTime(60f, DUR, LEFT, RIGHT, 3f, Float.NaN), 5f)
                        && near(TimelineView.xToTime(LEFT, DUR, LEFT, RIGHT, 3f, 0f), 0f));
        check("viewStart NaN 按 0 处理（窗口 [0,4]）：timeToX(5) 贴 right，xToTime(left)=0",
                near(TimelineView.timeToX(5f, DUR, LEFT, RIGHT, Float.NaN, 4f), RIGHT)
                        && near(TimelineView.xToTime(LEFT, DUR, LEFT, RIGHT, Float.NaN, 4f), 0f));
        check("viewStart 超过 duration 时按 duration 收（不返回 NaN/越界）",
                finite(TimelineView.timeToX(9f, DUR, LEFT, RIGHT, 12f, 4f))
                        && finite(TimelineView.xToTime(60f, DUR, LEFT, RIGHT, 12f, 4f))
                        && TimelineView.xToTime(60f, DUR, LEFT, RIGHT, 12f, 4f) <= DUR
                        && near(TimelineView.timeToX(9f, DUR, LEFT, RIGHT, 12f, 4f), LEFT));
        check("6 参 xToTime(NaN x) 停在窗口起点且有限",
                near(TimelineView.xToTime(Float.NaN, DUR, LEFT, RIGHT, 2f, 4f), 2f)
                        && finite(TimelineView.xToTime(Float.NaN, DUR, LEFT, RIGHT, 2f, 4f)));
        check("6 参 left == right 退化：timeToX → left，xToTime → 窗口起点（zoom=1 时仍是 0）",
                near(TimelineView.timeToX(4f, DUR, 50f, 50f, 2f, 4f), 50f)
                        && near(TimelineView.xToTime(50f, DUR, 50f, 50f, 2f, 4f), 2f)
                        && near(TimelineView.xToTime(50f, DUR, 50f, 50f, 0f, DUR), 0f)
                        && finite(TimelineView.xToTime(80f, DUR, 50f, 50f, 2f, 4f)));
        check("6 参 right < left 退化：xToTime 停在窗口起点，不出 NaN",
                near(TimelineView.xToTime(60f, DUR, RIGHT, LEFT, 2f, 4f), 2f)
                        && finite(TimelineView.timeToX(4f, DUR, RIGHT, LEFT, 2f, 4f)));
    }

    /* ---------------------------------------------------------------- 断言 */

    private static void check(String what, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  PASS " + what);
        } else {
            failed++;
            System.out.println("  FAIL " + what);
        }
    }

    private static void failGroup(String group, Throwable t) {
        failed++;
        System.out.println("  FAIL " + group + " 抛异常: " + t);
        t.printStackTrace(System.out);
    }

    private static boolean near(float a, float b) {
        return finite(a) && Math.abs(a - b) <= EPS;
    }

    private static boolean same(float a, float b) {
        return finite(a) && Math.abs(a - b) <= 1e-6f;
    }

    private static boolean finite(float v) {
        return !Float.isNaN(v) && !Float.isInfinite(v);
    }
}
