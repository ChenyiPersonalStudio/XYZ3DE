import cn.cyps.xyz3d.ui.ExportOptions;

/**
 * ExportOptions 的纯 JVM 测试（不依赖 android / GL / MediaCodec）。
 *
 * 为什么值得测：导出选项对话框里用户能填任意起止时间、选分辨率/帧率，帧数算错会直接
 * 导致 MP4 时长不对、首帧时间偏移或空范围也去起编码器；这些在真机上才看得到结果，
 * 先把"全片/中段/贴尾/负值/NaN/越界/浮点边界"这些纯数学钉死。
 *
 * 逐条打印 PASS/FAIL，末尾打印合计，有失败 exit(1)。
 */
public final class ExportOptionsTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · export-options 测试 ==");
        try {
            testConstructorAndFull();
        } catch (Throwable t) {
            failGroup("第 1 组 构造 / full", t);
        }
        try {
            testStartFor();
        } catch (Throwable t) {
            failGroup("第 2 组 startFor", t);
        }
        try {
            testEndFor();
        } catch (Throwable t) {
            failGroup("第 3 组 endFor", t);
        }
        try {
            testValidRange();
        } catch (Throwable t) {
            failGroup("第 4 组 validRange", t);
        }
        try {
            testFrameCount();
        } catch (Throwable t) {
            failGroup("第 5 组 frameCount", t);
        }
        try {
            testTimeAt();
        } catch (Throwable t) {
            failGroup("第 6 组 timeAt", t);
        }
        try {
            testRangeConsistency();
        } catch (Throwable t) {
            failGroup("第 7 组 范围 / 帧时间一致性", t);
        }
        try {
            testRatioAndDimensions();
        } catch (Throwable t) {
            failGroup("第 8 组 比例 / 尺寸", t);
        }

        System.out.println("----------------------------------------");
        System.out.println("合计: PASS " + passed + " / FAIL " + failed);
        if (failed > 0) {
            System.out.println("有失败用例，退出码 1");
            System.exit(1);
        }
        System.out.println("全部通过");
    }

    /* ---------------------------------------------------------------- 1 构造 / full */

    private static void testConstructorAndFull() {
        ExportOptions o = new ExportOptions(720, 1280, 30, 1.5f, 4.25f, true);
        checkEq("第 1 组 width 原样保存", o.width, 720);
        checkEq("第 1 组 height 原样保存", o.height, 1280);
        checkEq("第 1 组 fps 原样保存", o.fps, 30);
        check("第 1 组 startSec 原样保存", near(o.startSec, 1.5f));
        check("第 1 组 endSec 原样保存", near(o.endSec, 4.25f));
        check("第 1 组 postFx 标志可为 true", o.postFx);

        // 宽高原样保存（偶数取整由渲染/编码侧负责）
        ExportOptions odd = new ExportOptions(719, 1279, 30, 0f, 0f, false);
        checkEq("第 1 组 奇数宽原样保存（取偶交给渲染侧）", odd.width, 719);
        checkEq("第 1 组 奇数高原样保存（取偶交给渲染侧）", odd.height, 1279);

        // fps 夹到 1..60
        checkEq("第 1 组 fps=0 → 1", new ExportOptions(2, 2, 0, 0f, 0f, false).fps, 1);
        checkEq("第 1 组 fps=-30 → 1", new ExportOptions(2, 2, -30, 0f, 0f, false).fps, 1);
        checkEq("第 1 组 fps=1 → 1", new ExportOptions(2, 2, 1, 0f, 0f, false).fps, 1);
        checkEq("第 1 组 fps=60 → 60", new ExportOptions(2, 2, 60, 0f, 0f, false).fps, 60);
        checkEq("第 1 组 fps=61 → 60", new ExportOptions(2, 2, 61, 0f, 0f, false).fps, 60);
        checkEq("第 1 组 fps=120 → 60", new ExportOptions(2, 2, 120, 0f, 0f, false).fps, 60);

        ExportOptions f = ExportOptions.full(720, 1280, 30);
        checkEq("第 1 组 full width", f.width, 720);
        checkEq("第 1 组 full height", f.height, 1280);
        checkEq("第 1 组 full fps", f.fps, 30);
        check("第 1 组 full startSec=0", f.startSec == 0f);
        check("第 1 组 full endSec=0（表示到结尾）", f.endSec == 0f);
        check("第 1 组 full 不含后处理", !f.postFx);
        checkEq("第 1 组 full 5s@30 = 150 帧", f.frameCount(5f), 150);
        check("第 1 组 full 首帧 t=0", f.timeAt(0, 5f) == 0f);
        checkEq("第 1 组 full 继承 fps 夹取（100 → 60）", ExportOptions.full(540, 960, 100).fps, 60);
    }

    /* ---------------------------------------------------------------- 2 startFor */

    private static void testStartFor() {
        check("第 2 组 正常值 2.5/5", near(ExportOptions.startFor(2.5f, 5f), 2.5f));
        check("第 2 组 0/5 → 0", ExportOptions.startFor(0f, 5f) == 0f);
        check("第 2 组 负值 -1/5 → 0", ExportOptions.startFor(-1f, 5f) == 0f);
        check("第 2 组 -0.001/5 → 0", ExportOptions.startFor(-0.001f, 5f) == 0f);
        check("第 2 组 NaN → 0", ExportOptions.startFor(Float.NaN, 5f) == 0f);
        check("第 2 组 等于时长 5/5 → 5", ExportOptions.startFor(5f, 5f) == 5f);
        check("第 2 组 越界 6/5 → 5", ExportOptions.startFor(6f, 5f) == 5f);
        check("第 2 组 越界 100/5 → 5", ExportOptions.startFor(100f, 5f) == 5f);
        check("第 2 组 时长 0 → 0", ExportOptions.startFor(2f, 0f) == 0f);
        check("第 2 组 时长 NaN → 0", ExportOptions.startFor(2f, Float.NaN) == 0f);
        check("第 2 组 时长负 → 0", ExportOptions.startFor(2f, -5f) == 0f);
        check("第 2 组 -Inf → 0", ExportOptions.startFor(Float.NEGATIVE_INFINITY, 5f) == 0f);
        check("第 2 组 +Inf → 时长 5", ExportOptions.startFor(Float.POSITIVE_INFINITY, 5f) == 5f);
        check("第 2 组 起点超过时长 → 夹到时长", near(ExportOptions.startFor(1f, 0.5f), 0.5f));
    }

    /* ---------------------------------------------------------------- 3 endFor */

    private static void testEndFor() {
        check("第 3 组 正常值 3.25/5", near(ExportOptions.endFor(3.25f, 5f), 3.25f));
        check("第 3 组 0 → 到结尾 5", ExportOptions.endFor(0f, 5f) == 5f);
        check("第 3 组 负数 -2 → 到结尾 5", ExportOptions.endFor(-2f, 5f) == 5f);
        check("第 3 组 NaN → 到结尾 5", ExportOptions.endFor(Float.NaN, 5f) == 5f);
        check("第 3 组 等于时长 5/5 → 5", ExportOptions.endFor(5f, 5f) == 5f);
        check("第 3 组 越界 8/5 → 5", ExportOptions.endFor(8f, 5f) == 5f);
        check("第 3 组 +Inf → 5", ExportOptions.endFor(Float.POSITIVE_INFINITY, 5f) == 5f);
        check("第 3 组 -Inf → 到结尾 5", ExportOptions.endFor(Float.NEGATIVE_INFINITY, 5f) == 5f);
        check("第 3 组 时长 0 → 0", ExportOptions.endFor(1f, 0f) == 0f);
        check("第 3 组 时长 NaN → 0", ExportOptions.endFor(0f, Float.NaN) == 0f);
        check("第 3 组 正常终点小于起点仍按原值夹取", near(ExportOptions.endFor(2f, 5f), 2f));
    }

    /* ---------------------------------------------------------------- 4 validRange */

    private static void testValidRange() {
        check("第 4 组 全片 (0,0,5) 有效", ExportOptions.validRange(0f, 0f, 5f));
        check("第 4 组 中段 (1,3,5) 有效", ExportOptions.validRange(1f, 3f, 5f));
        check("第 4 组 贴尾 (0,5,5) 有效", ExportOptions.validRange(0f, 5f, 5f));
        check("第 4 组 起点到结尾 (4,0,5) 有效", ExportOptions.validRange(4f, 0f, 5f));
        check("第 4 组 负 endSec 表示到结尾 (0,-1,5) 有效", ExportOptions.validRange(0f, -1f, 5f));
        check("第 4 组 极短范围 (0,0.001,5) 有效", ExportOptions.validRange(0f, 0.001f, 5f));
        check("第 4 组 贴尾 (0,4.999,5) 有效", ExportOptions.validRange(0f, 4.999f, 5f));

        check("第 4 组 起止相等 (2,2,5) 无效", !ExportOptions.validRange(2f, 2f, 5f));
        check("第 4 组 起止倒置 (3,2,5) 无效", !ExportOptions.validRange(3f, 2f, 5f));
        check("第 4 组 起点负数 (-0.1,2,5) 无效", !ExportOptions.validRange(-0.1f, 2f, 5f));
        check("第 4 组 终点越界 (0,5.1,5) 无效", !ExportOptions.validRange(0f, 5.1f, 5f));
        check("第 4 组 起点越界 (5.1,8,5) 无效", !ExportOptions.validRange(5.1f, 8f, 5f));
        check("第 4 组 起点等于时长 (5,0,5) 无效", !ExportOptions.validRange(5f, 0f, 5f));
        check("第 4 组 时长 0 无效", !ExportOptions.validRange(0f, 0f, 0f));
        check("第 4 组 时长负无效", !ExportOptions.validRange(0f, 0f, -1f));
        check("第 4 组 时长 NaN 无效", !ExportOptions.validRange(0f, 0f, Float.NaN));
        check("第 4 组 时长 +Inf 无效", !ExportOptions.validRange(0f, 0f, Float.POSITIVE_INFINITY));
        check("第 4 组 起点 NaN 无效", !ExportOptions.validRange(Float.NaN, 2f, 5f));
        check("第 4 组 终点 NaN 无效", !ExportOptions.validRange(0f, Float.NaN, 5f));
        check("第 4 组 起点 +Inf 无效", !ExportOptions.validRange(Float.POSITIVE_INFINITY, 0f, 5f));
        check("第 4 组 起点 -Inf 无效", !ExportOptions.validRange(Float.NEGATIVE_INFINITY, 0f, 5f));
        check("第 4 组 终点 +Inf 无效", !ExportOptions.validRange(0f, Float.POSITIVE_INFINITY, 5f));
    }

    /* ---------------------------------------------------------------- 5 frameCount */

    private static void testFrameCount() {
        ExportOptions f30 = ExportOptions.full(720, 1280, 30);
        checkEq("第 5 组 full 5s@30 = 150 帧", f30.frameCount(5f), 150);
        checkEq("第 5 组 1.0s@30 = 30 帧", new ExportOptions(720, 1280, 30, 0f, 1.0f, false).frameCount(5f), 30);
        checkEq("第 5 组 full 1.0s@30 = 30 帧", f30.frameCount(1.0f), 30);
        checkEq("第 5 组 full 0.01s@30 = 1 帧", new ExportOptions(720, 1280, 30, 0f, 0.01f, false).frameCount(5f), 1);
        checkEq("第 5 组 full 0.01s@30（时长 0.01） = 1 帧", f30.frameCount(0.01f), 1);
        checkEq("第 5 组 full 0.5s@30 = 15 帧", f30.frameCount(0.5f), 15);
        checkEq("第 5 组 full 4s@24 = 96 帧", ExportOptions.full(720, 1280, 24).frameCount(4f), 96);
        checkEq("第 5 组 full 2.5s@30 = 75 帧", f30.frameCount(2.5f), 75);
        checkEq("第 5 组 full 2.5s@60 = 150 帧", ExportOptions.full(720, 1280, 60).frameCount(2.5f), 150);

        // 中段 / 贴尾 / 起点到结尾
        checkEq("第 5 组 中段 1..3s@30 = 60 帧",
                new ExportOptions(720, 1280, 30, 1f, 3f, false).frameCount(5f), 60);
        checkEq("第 5 组 中段 0.5..2.0s@30 = 45 帧",
                new ExportOptions(720, 1280, 30, 0.5f, 2.0f, false).frameCount(5f), 45);
        checkEq("第 5 组 贴尾 4..5s@30 = 30 帧",
                new ExportOptions(720, 1280, 30, 4f, 5f, false).frameCount(5f), 30);
        checkEq("第 5 组 起点到结尾 4..0@30 = 30 帧",
                new ExportOptions(720, 1280, 30, 4f, 0f, false).frameCount(5f), 30);
        checkEq("第 5 组 起点到结尾 4.5..0@30 = 15 帧",
                new ExportOptions(720, 1280, 30, 4.5f, 0f, false).frameCount(5f), 15);
        checkEq("第 5 组 起点到结尾 4..0@24 = 24 帧",
                new ExportOptions(720, 1280, 24, 4f, 0f, false).frameCount(5f), 24);
        checkEq("第 5 组 中段 0.1..0.4s@30 = 9 帧（浮点容差）",
                new ExportOptions(720, 1280, 30, 0.1f, 0.4f, false).frameCount(5f), 9);
        checkEq("第 5 组 中段 1/3..2/3s@30 = 10 帧",
                new ExportOptions(720, 1280, 30, 1f / 3f, 2f / 3f, false).frameCount(5f), 10);
        checkEq("第 5 组 1/30s@30 = 1 帧",
                new ExportOptions(720, 1280, 30, 0f, 1f / 30f, false).frameCount(1f), 1);

        // 向上取整（不是四舍五入）：0.51s@30 → 15.3 → 16；1.01s@30 → 30.3 → 31；0.33s@30 → 9.9 → 10
        checkEq("第 5 组 ceil 0.51s@30 = 16 帧",
                new ExportOptions(720, 1280, 30, 0f, 0.51f, false).frameCount(5f), 16);
        checkEq("第 5 组 ceil 1.01s@30 = 31 帧",
                new ExportOptions(720, 1280, 30, 0f, 1.01f, false).frameCount(5f), 31);
        checkEq("第 5 组 ceil 0.33s@30 = 10 帧",
                new ExportOptions(720, 1280, 30, 0f, 0.33f, false).frameCount(5f), 10);
        checkEq("第 5 组 0.2s@30 = 6 帧", f30.frameCount(0.2f), 6);
        checkEq("第 5 组 0.2s@60 = 12 帧", ExportOptions.full(720, 1280, 60).frameCount(0.2f), 12);

        // 至少 1 帧
        checkEq("第 5 组 极短范围 0.001s@30 至少 1 帧",
                new ExportOptions(720, 1280, 30, 0f, 0.001f, false).frameCount(5f), 1);
        checkEq("第 5 组 极短范围 0.001s@1 至少 1 帧",
                new ExportOptions(720, 1280, 1, 0f, 0.001f, false).frameCount(5f), 1);
        checkEq("第 5 组 1s@1 = 1 帧",
                new ExportOptions(720, 1280, 1, 0f, 0f, false).frameCount(1f), 1);

        // fps 夹取参与帧数计算
        checkEq("第 5 组 fps=0 夹到 1：full 5s = 5 帧",
                new ExportOptions(720, 1280, 0, 0f, 0f, false).frameCount(5f), 5);
        checkEq("第 5 组 fps=120 夹到 60：full 1s = 60 帧",
                new ExportOptions(720, 1280, 120, 0f, 0f, false).frameCount(1f), 60);

        // 范围非法 → 0
        checkEq("第 5 组 倒置 4..2 → 0", new ExportOptions(720, 1280, 30, 4f, 2f, false).frameCount(5f), 0);
        checkEq("第 5 组 起点负 -1..2 → 0", new ExportOptions(720, 1280, 30, -1f, 2f, false).frameCount(5f), 0);
        checkEq("第 5 组 终点越界 0..6（时长 5）→ 0",
                new ExportOptions(720, 1280, 30, 0f, 6f, false).frameCount(5f), 0);
        checkEq("第 5 组 起止相等 3..3 → 0", new ExportOptions(720, 1280, 30, 3f, 3f, false).frameCount(5f), 0);
        checkEq("第 5 组 起点等于时长 5..0（时长 5）→ 0",
                new ExportOptions(720, 1280, 30, 5f, 0f, false).frameCount(5f), 0);
        checkEq("第 5 组 时长 0 → 0", f30.frameCount(0f), 0);
        checkEq("第 5 组 时长负 → 0", f30.frameCount(-3f), 0);
        checkEq("第 5 组 时长 NaN → 0", f30.frameCount(Float.NaN), 0);
        checkEq("第 5 组 起点 NaN → 0",
                new ExportOptions(720, 1280, 30, Float.NaN, 2f, false).frameCount(5f), 0);
        checkEq("第 5 组 终点 NaN → 0",
                new ExportOptions(720, 1280, 30, 0f, Float.NaN, false).frameCount(5f), 0);
        checkEq("第 5 组 终点越界 0.5..0.7（时长 0.5）→ 0",
                new ExportOptions(720, 1280, 30, 0.5f, 0.7f, false).frameCount(0.5f), 0);

        // 贴尾夹取：end 超过时长但 start 到达时长后无有效范围
        checkEq("第 5 组 0..0.5（时长 0.5）@30 = 15 帧",
                new ExportOptions(720, 1280, 30, 0f, 0.5f, false).frameCount(0.5f), 15);
        checkEq("第 5 组 起点等于时长 0.5..0（时长 0.5）→ 0",
                new ExportOptions(720, 1280, 30, 0.5f, 0f, false).frameCount(0.5f), 0);
    }

    /* ---------------------------------------------------------------- 6 timeAt */

    private static void testTimeAt() {
        ExportOptions f30 = ExportOptions.full(720, 1280, 30);
        check("第 6 组 全片首帧 t=0", f30.timeAt(0, 5f) == 0f);
        check("第 6 组 全片 i=1 → 1/30", near(f30.timeAt(1, 5f), 1f / 30f));
        check("第 6 组 全片 i=29 → 29/30", near(f30.timeAt(29, 5f), 29f / 30f));
        check("第 6 组 全片末帧 i=149 → 149/30 < 5", near(f30.timeAt(149, 5f), 149f / 30f) && f30.timeAt(149, 5f) < 5f);
        check("第 6 组 全片 i=150 → 5（夹到 end）", near(f30.timeAt(150, 5f), 5f));
        check("第 6 组 全片 i=100000 → 5（夹到 end）", near(f30.timeAt(100000, 5f), 5f));

        // 中段：首帧 t = start，不是 0
        ExportOptions mid = new ExportOptions(720, 1280, 30, 1f, 2f, false);
        check("第 6 组 中段首帧 t=start=1", near(mid.timeAt(0, 5f), 1f));
        check("第 6 组 中段 i=1 → 1+1/30", near(mid.timeAt(1, 5f), 1f + 1f / 30f));
        check("第 6 组 中段 i=29 → 1+29/30", near(mid.timeAt(29, 5f), 1f + 29f / 30f));
        check("第 6 组 中段 i=30 → 2（夹到 end）", near(mid.timeAt(30, 5f), 2f));
        check("第 6 组 中段 i=31 → 2（夹到 end）", near(mid.timeAt(31, 5f), 2f));

        // 起点到结尾：endSec<=0 → end=duration
        ExportOptions tail = new ExportOptions(720, 1280, 24, 4f, 0f, false);
        check("第 6 组 4..结尾首帧 t=4", near(tail.timeAt(0, 5f), 4f));
        check("第 6 组 4..结尾 i=23 → 4+23/24", near(tail.timeAt(23, 5f), 4f + 23f / 24f));
        check("第 6 组 4..结尾 i=24 → 5", near(tail.timeAt(24, 5f), 5f));
        check("第 6 组 4..结尾 i=25 → 5", near(tail.timeAt(25, 5f), 5f));

        // 贴较短结束点
        ExportOptions shortEnd = new ExportOptions(720, 1280, 30, 0f, 0.5f, false);
        check("第 6 组 0..0.5 i=0 → 0", shortEnd.timeAt(0, 5f) == 0f);
        check("第 6 组 0..0.5 i=14 → 14/30", near(shortEnd.timeAt(14, 5f), 14f / 30f));
        check("第 6 组 0..0.5 i=15 → 0.5", near(shortEnd.timeAt(15, 5f), 0.5f));
        check("第 6 组 0..0.5 i=16 → 0.5（夹到 end）", near(shortEnd.timeAt(16, 5f), 0.5f));

        // @60
        ExportOptions f60 = ExportOptions.full(720, 1280, 60);
        check("第 6 组 @60 i=59 → 59/60", near(f60.timeAt(59, 1f), 59f / 60f));
        check("第 6 组 @60 i=60 → 1", near(f60.timeAt(60, 1f), 1f));
        check("第 6 组 @60 i=61 → 1（夹到 end）", near(f60.timeAt(61, 1f), 1f));

        // 负下标 → 当第 0 帧
        check("第 6 组 全片负下标 → 0", f30.timeAt(-5, 5f) == 0f);
        check("第 6 组 中段负下标 → start=1", near(mid.timeAt(-1, 5f), 1f));

        // fps 夹取
        ExportOptions clampedFps = new ExportOptions(720, 1280, 0, 0f, 0f, false);
        check("第 6 组 fps=0 夹到 1：i=1 → 1s", near(clampedFps.timeAt(1, 5f), 1f));
        check("第 6 组 fps=0 夹到 1：i=3 → 3s", near(clampedFps.timeAt(3, 5f), 3f));
        check("第 6 组 fps=0 夹到 1：i=6 → 5（夹到 end）", near(clampedFps.timeAt(6, 5f), 5f));
        check("第 6 组 fps=120 夹到 60：i=1 → 1/60",
                near(new ExportOptions(720, 1280, 120, 0f, 0f, false).timeAt(1, 5f), 1f / 60f));

        // 时长非法时不崩
        check("第 6 组 时长 NaN 不崩且为 0", f30.timeAt(0, Float.NaN) == 0f);
        check("第 6 组 时长 0 不崩且为 0", f30.timeAt(0, 0f) == 0f);
    }

    /* ---------------------------------------------------------------- 7 一致性 */

    private static void testRangeConsistency() {
        // 各组：{start, end, fps, duration}
        float[][] cases = {
                {0f, 0f, 30f, 5f},
                {1f, 2f, 30f, 5f},
                {4f, 5f, 24f, 5f},
                {0f, 0.5f, 30f, 5f},
                {4f, 0f, 30f, 5f},
                {0f, 1f, 30f, 1f},
                {0f, 0.01f, 30f, 5f},
                {0.1f, 0.4f, 30f, 5f},
        };
        for (int c = 0; c < cases.length; c++) {
            float start = cases[c][0];
            float end = cases[c][1];
            int fps = (int) cases[c][2];
            float dur = cases[c][3];
            ExportOptions o = new ExportOptions(720, 1280, fps, start, end, false);
            int total = o.frameCount(dur);
            float s = ExportOptions.startFor(start, dur);
            float e = ExportOptions.endFor(end, dur);
            String tag = "case#" + c + "(" + start + ".." + end + "@" + fps + "/" + dur + ")";
            check("第 7 组 " + tag + " 帧数 > 0", total > 0);
            check("第 7 组 " + tag + " 首帧 = startFor", near(o.timeAt(0, dur), s));
            check("第 7 组 " + tag + " i=total 时 = endFor（上限夹取）", near(o.timeAt(total, dur), e));
            check("第 7 组 " + tag + " 末帧在 [start,end] 内",
                    o.timeAt(total - 1, dur) >= s - 1e-5f && o.timeAt(total - 1, dur) <= e + 1e-5f);
            boolean monotonic = true;
            boolean inRange = true;
            float prev = -1f;
            for (int i = 0; i < total; i++) {
                float t = o.timeAt(i, dur);
                if (t + 1e-5f < prev) monotonic = false;
                if (t < s - 1e-5f || t > e + 1e-5f) inRange = false;
                prev = t;
            }
            check("第 7 组 " + tag + " 帧时间单调不减", monotonic);
            check("第 7 组 " + tag + " 帧时间都在 [start,end] 内", inRange);
        }

        // 中段首帧确实是起点：1..3@30 的 0 号帧 = 1，不是 0
        ExportOptions mid = new ExportOptions(720, 1280, 30, 1f, 3f, false);
        check("第 7 组 中段导出首帧 t=start（不是 0）", near(mid.timeAt(0, 5f), 1f));
        check("第 7 组 中段导出第 1 帧 = start+1/fps", near(mid.timeAt(1, 5f), 1f + 1f / 30f));
        checkEq("第 7 组 中段导出总帧数 = 范围内帧数（不是全片帧数）", mid.frameCount(5f), 60);

        // 贴尾：4..5@30 的末帧 4+29/30，再下一帧才到 5
        ExportOptions tail = new ExportOptions(720, 1280, 30, 4f, 5f, false);
        check("第 7 组 贴尾末帧 = 4+29/30", near(tail.timeAt(29, 5f), 4f + 29f / 30f));
        check("第 7 组 贴尾 total 帧时 = 5", near(tail.timeAt(30, 5f), 5f));
    }

    /* ---------------------------------------------------------------- 8 比例 / 尺寸 */

    private static void testRatioAndDimensions() {
        // 5 种比例 × 3 档短边：期望宽高
        int[][][] expect = {
                { { 540, 960 }, { 720, 1280 }, { 1080, 1920 } },   // 9:16 竖屏
                { { 960, 540 }, { 1280, 720 }, { 1920, 1080 } },   // 16:9 横屏
                { { 540, 540 }, { 720, 720 }, { 1080, 1080 } },    // 1:1 方形
                { { 720, 540 }, { 960, 720 }, { 1440, 1080 } },    // 4:3 横屏
                { { 540, 720 }, { 720, 960 }, { 1080, 1440 } },    // 3:4 竖屏
        };
        String[] names = { "9:16", "16:9", "1:1", "4:3", "3:4" };
        for (int r = 0; r < ExportOptions.RATIO_COUNT; r++) {
            for (int si = 0; si < ExportOptions.SHORT_SIDES.length; si++) {
                int s = ExportOptions.SHORT_SIDES[si];
                int[] d = ExportOptions.dimensions(s, r);
                check("第 8 组 " + names[r] + " 短边 " + s + " → " + expect[r][si][0] + "×" + expect[r][si][1],
                        d[0] == expect[r][si][0] && d[1] == expect[r][si][1]);
                check("第 8 组 " + names[r] + " 短边 " + s + " 宽高都是偶数", d[0] % 2 == 0 && d[1] % 2 == 0);
                check("第 8 组 " + names[r] + " 短边 " + s + " 短边确实等于 " + s,
                        Math.min(d[0], d[1]) == s);
                check("第 8 组 " + names[r] + " 短边 " + s + " 结果有限且为正", d[0] > 0 && d[1] > 0);
            }
        }

        // 默认档（迁移前的旧行为：720×1280）
        int[] def = ExportOptions.dimensions(ExportOptions.DEFAULT_SHORT_SIDE, ExportOptions.DEFAULT_RATIO);
        check("第 8 组 默认档 = 720×1280（旧 MP4 默认）", def[0] == 720 && def[1] == 1280);
        int[] pngDef = ExportOptions.dimensions(1080, ExportOptions.DEFAULT_RATIO);
        check("第 8 组 PNG 默认档 = 1080×1920（旧 PNG 默认）", pngDef[0] == 1080 && pngDef[1] == 1920);

        // 横竖屏方向
        int[] land = ExportOptions.dimensions(720, ExportOptions.RATIO_LANDSCAPE);
        check("第 8 组 16:9 横屏宽 > 高", land[0] > land[1]);
        int[] port = ExportOptions.dimensions(720, ExportOptions.RATIO_PORTRAIT);
        check("第 8 组 9:16 竖屏高 > 宽", port[1] > port[0]);
        int[] sq = ExportOptions.dimensions(720, ExportOptions.RATIO_SQUARE);
        check("第 8 组 1:1 方形宽 == 高", sq[0] == sq[1]);
        int[] l43 = ExportOptions.dimensions(720, ExportOptions.RATIO_LAND43);
        check("第 8 组 4:3 横屏宽 > 高", l43[0] > l43[1]);
        int[] p34 = ExportOptions.dimensions(720, ExportOptions.RATIO_PORT34);
        check("第 8 组 3:4 竖屏高 > 宽", p34[1] > p34[0]);

        // 夹取 / 非法输入
        check("第 8 组 比例 -1 → 默认 9:16", ExportOptions.clampRatio(-1) == ExportOptions.RATIO_PORTRAIT);
        check("第 8 组 比例 99 → 默认 9:16", ExportOptions.clampRatio(99) == ExportOptions.RATIO_PORTRAIT);
        check("第 8 组 比例 4 合法", ExportOptions.clampRatio(4) == 4);
        check("第 8 组 短边 <=0 → 默认 720", ExportOptions.clampShortSide(0) == 720
                && ExportOptions.clampShortSide(-5) == 720);
        check("第 8 组 短边太小 → 16", ExportOptions.clampShortSide(3) == 16);
        check("第 8 组 短边太大 → 2160", ExportOptions.clampShortSide(99999) == 2160);
        int[] bad = ExportOptions.dimensions(-1, 77);
        check("第 8 组 非法输入仍返回 720×1280 安全值", bad[0] == 720 && bad[1] == 1280);
        int[] huge = ExportOptions.dimensions(99999, ExportOptions.RATIO_LANDSCAPE);
        check("第 8 组 超大短边夹到 2160：16:9 → 3840×2160（偶数）",
                huge[0] == 3840 && huge[1] == 2160);
        int[] tiny = ExportOptions.dimensions(5, ExportOptions.RATIO_PORTRAIT);
        check("第 8 组 极小短边夹到 16：9:16 → 16×28（取偶）", tiny[0] == 16 && tiny[1] == 28);
        int[] oddSide = ExportOptions.dimensions(721, ExportOptions.RATIO_SQUARE);
        check("第 8 组 奇数短边也取偶：721 → 722×722", oddSide[0] == 722 && oddSide[1] == 722);
        int[] oddLand = ExportOptions.dimensions(721, ExportOptions.RATIO_LANDSCAPE);
        check("第 8 组 奇数短边 16:9：721 → 1284×722（宽高都偶数）",
                oddLand[0] == 1284 && oddLand[1] == 722 && oddLand[0] % 2 == 0 && oddLand[1] % 2 == 0);
    }

    /* ---------------------------------------------------------------- 工具 */

    private static boolean near(float a, float b) {
        return near(a, b, 1.0e-4f);
    }

    private static boolean near(float a, float b, float tol) {
        return Math.abs(a - b) <= tol;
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

    private static void checkEq(String what, int got, int expected) {
        if (got == expected) {
            passed++;
            System.out.println("  PASS " + what);
        } else {
            failed++;
            System.out.println("  FAIL " + what + "（期望 " + expected + "，实际 " + got + "）");
        }
    }

    private static void failGroup(String group, Throwable t) {
        failed++;
        System.out.println("  FAIL " + group + " 抛异常: " + t);
        t.printStackTrace(System.out);
    }
}
