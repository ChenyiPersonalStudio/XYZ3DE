import cn.cyps.xyz3d.ui.VideoMath;

/**
 * VideoMath 的纯 JVM 测试（不依赖 android / MediaCodec，桌面直接跑）。
 *
 * 为什么值得单独测：MP4 导出在真机上才看得到结果，YUV 换算一旦错（范围、方向、行序），
 * 视频要么发绿发紫，要么上下颠倒，而且没有真机很难发现。
 * 这里把 BT.601 的数值、平面长度、奇数尺寸、翻转、帧数这些纯数学先钉死。
 *
 * 一共 7 组，逐条打印 PASS/FAIL，末尾打印合计，有失败 exit(1)。
 */
public final class Mp4LogicTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · mp4-logic 测试 ==");
        try {
            testColorConstants();
        } catch (Throwable t) {
            failGroup("第 1 组 BT.601 颜色", t);
        }
        try {
            testLengthsAndOddSizes();
        } catch (Throwable t) {
            failGroup("第 2 组 平面长度 / 奇数尺寸", t);
        }
        try {
            testChromaAndNv12();
        } catch (Throwable t) {
            failGroup("第 3 组 色度下采样 / NV12", t);
        }
        try {
            testRowOrder();
        } catch (Throwable t) {
            failGroup("第 4 组 顶行优先", t);
        }
        try {
            testFlipRows();
        } catch (Throwable t) {
            failGroup("第 5 组 flipRows", t);
        }
        try {
            testFrameCount();
        } catch (Throwable t) {
            failGroup("第 6 组 frameCount", t);
        }
        try {
            testEvenFloorAndInvalid();
        } catch (Throwable t) {
            failGroup("第 7 组 evenFloor / 非法输入", t);
        }

        System.out.println("----------------------------------------");
        System.out.println("合计: PASS " + passed + " / FAIL " + failed);
        if (failed > 0) {
            System.out.println("有失败用例，退出码 1");
            System.exit(1);
        }
        System.out.println("全部通过");
    }

    /* ---------------------------------------------------------------- 1 BT.601 颜色 */

    private static void testColorConstants() {
        // 2x2 纯色 → I420：Y 在 [16,235]、U/V 在 [16,240]
        byte[] white = VideoMath.rgbaToI420(solid(2, 2, 255, 255, 255), 2, 2);
        check("第 1 组 纯白 Y≈235", range(u8(white[0]), 234, 236));
        check("第 1 组 纯白 U=128", u8(white[4]) == 128);
        check("第 1 组 纯白 V=128", u8(white[5]) == 128);

        byte[] black = VideoMath.rgbaToI420(solid(2, 2, 0, 0, 0), 2, 2);
        check("第 1 组 纯黑 Y=16", u8(black[0]) == 16);
        check("第 1 组 纯黑 U=128", u8(black[4]) == 128);
        check("第 1 组 纯黑 V=128", u8(black[5]) == 128);

        byte[] red = VideoMath.rgbaToI420(solid(4, 4, 255, 0, 0), 4, 4);
        int redY = u8(red[0]);
        int redU = u8(red[4 * 4]);
        int redV = u8(red[4 * 4 + 4]);
        check("第 1 组 纯红 Y≈82（实际 " + redY + "）", range(redY, 81, 83));
        check("第 1 组 纯红 U<128（实际 " + redU + "）", redU < 128 && range(redU, 88, 92));
        check("第 1 组 纯红 V>128（实际 " + redV + "）", redV > 128 && range(redV, 238, 240));

        byte[] green = VideoMath.rgbaToI420(solid(4, 4, 0, 255, 0), 4, 4);
        int greenY = u8(green[0]);
        int greenU = u8(green[16]);
        int greenV = u8(green[20]);
        check("第 1 组 纯绿 Y≈144（实际 " + greenY + "）", range(greenY, 143, 146));
        check("第 1 组 纯绿 U<128（实际 " + greenU + "）", greenU < 128 && range(greenU, 52, 56));
        check("第 1 组 纯绿 V<128（实际 " + greenV + "）", greenV < 128 && range(greenV, 32, 36));

        byte[] blue = VideoMath.rgbaToI420(solid(4, 4, 0, 0, 255), 4, 4);
        int blueY = u8(blue[0]);
        int blueU = u8(blue[16]);
        int blueV = u8(blue[20]);
        check("第 1 组 纯蓝 Y≈41（实际 " + blueY + "）", range(blueY, 40, 42));
        check("第 1 组 纯蓝 U>128（实际 " + blueU + "）", blueU > 128 && range(blueU, 238, 240));
        check("第 1 组 纯蓝 V<128（实际 " + blueV + "）", blueV < 128 && range(blueV, 108, 112));

        byte[] gray = VideoMath.rgbaToI420(solid(4, 4, 128, 128, 128), 4, 4);
        check("第 1 组 中灰 Y≈126（实际 " + u8(gray[0]) + "）", range(u8(gray[0]), 125, 127));
        check("第 1 组 中灰 U=V=128", u8(gray[16]) == 128 && u8(gray[20]) == 128);
    }

    /* ---------------------------------------------------------------- 2 长度 / 奇数尺寸 */

    private static void testLengthsAndOddSizes() {
        checkEq("第 2 组 4x4 I420 长度 = 24", VideoMath.rgbaToI420(solid(4, 4, 10, 20, 30), 4, 4).length, 24);
        checkEq("第 2 组 4x4 NV12 长度 = 24", VideoMath.rgbaToNv12(solid(4, 4, 10, 20, 30), 4, 4).length, 24);
        checkEq("第 2 组 6x4 I420 长度 = 36", VideoMath.rgbaToI420(solid(6, 4, 10, 20, 30), 6, 4).length, 36);
        // 5x3：Y=15，U/V 各 (5/2)*(3/2)=2 → 19
        checkEq("第 2 组 5x3 I420 长度 = 19（实际 " + VideoMath.rgbaToI420(solid(5, 3, 1, 2, 3), 5, 3).length + "）",
                VideoMath.rgbaToI420(solid(5, 3, 1, 2, 3), 5, 3).length, 19);
        checkEq("第 2 组 5x3 NV12 长度 = 19", VideoMath.rgbaToNv12(solid(5, 3, 1, 2, 3), 5, 3).length, 19);
        checkEq("第 2 组 7x1 I420 长度 = 7", VideoMath.rgbaToI420(solid(7, 1, 1, 2, 3), 7, 1).length, 7);
        checkEq("第 2 组 7x1 NV12 长度 = 7", VideoMath.rgbaToNv12(solid(7, 1, 1, 2, 3), 7, 1).length, 7);
        checkEq("第 2 组 1x1 I420 长度 = 1", VideoMath.rgbaToI420(solid(1, 1, 1, 2, 3), 1, 1).length, 1);
        checkEq("第 2 组 3x5 I420 长度 = 19", VideoMath.rgbaToI420(solid(3, 5, 1, 2, 3), 3, 5).length, 19);

        // 奇数尺寸给一张带花纹的图跑一遍：不越界 / 不抛异常，且 I420 与 NV12 的 Y 平面完全一致
        byte[] odd = pattern(5, 3);
        byte[] i420 = VideoMath.rgbaToI420(odd, 5, 3);
        byte[] nv12 = VideoMath.rgbaToNv12(odd, 5, 3);
        boolean ySame = i420.length == 19 && nv12.length == 19;
        for (int i = 0; i < 15 && ySame; i++) {
            if (i420[i] != nv12[i]) ySame = false;
        }
        check("第 2 组 5x3 花纹图 Y 平面两者一致且不越界", ySame);
        check("第 2 组 4x4 I420/NV12 长度相同", i420Len(4, 4) == nv12Len(4, 4));
    }

    /* ---------------------------------------------------------------- 3 色度 / NV12 */

    private static void testChromaAndNv12() {
        // 2x2：左上红、其余黑 → 平均 R=(255+2)/4=64, G=0, B=0
        // U = 128 + ((-38*64 + 128) >> 8) = 128 + (-2304>>8) = 119
        // V = 128 + ((112*64 + 128) >> 8) = 128 + 28 = 156
        byte[] rgba = new byte[16];
        putPixel(rgba, 0, 255, 0, 0);
        putPixel(rgba, 4, 0, 0, 0);
        putPixel(rgba, 8, 0, 0, 0);
        putPixel(rgba, 12, 0, 0, 0);
        byte[] i420 = VideoMath.rgbaToI420(rgba, 2, 2);
        byte[] nv12 = VideoMath.rgbaToNv12(rgba, 2, 2);
        checkEq("第 3 组 2x2 平均红 U=119（实际 " + u8(i420[4]) + "）", u8(i420[4]), 119);
        checkEq("第 3 组 2x2 平均红 V=156（实际 " + u8(i420[5]) + "）", u8(i420[5]), 156);
        checkEq("第 3 组 NV12 的 U 在 Y 平面之后", u8(nv12[4]), 119);
        checkEq("第 3 组 NV12 的 V 紧挨 U 交错", u8(nv12[5]), 156);

        // 2x2 全白 → U/V 都 128；再验证 NV12 的 UV 交错顺序（2x2 只有一组 UV）
        byte[] w = VideoMath.rgbaToNv12(solid(2, 2, 255, 255, 255), 2, 2);
        check("第 3 组 全白 NV12 U=128,V=128", u8(w[4]) == 128 && u8(w[5]) == 128);
        // 4x2 左右两块不同颜色 → NV12 中 UV 交错出现两组
        byte[] two = new byte[4 * 2 * 4];
        putPixel(two, 0, 255, 0, 0);
        putPixel(two, 4, 255, 0, 0);
        putPixel(two, 8, 0, 0, 255);
        putPixel(two, 12, 0, 0, 255);
        putPixel(two, 16, 255, 0, 0);
        putPixel(two, 20, 255, 0, 0);
        putPixel(two, 24, 0, 0, 255);
        putPixel(two, 28, 0, 0, 255);
        byte[] nv = VideoMath.rgbaToNv12(two, 4, 2);
        byte[] i4 = VideoMath.rgbaToI420(two, 4, 2);
        // 4x2：Y=8 字节；色度 2 块 → U 在 i4[8..9]，V 在 i4[10..11]；NV12 的 UV 从 nv[8] 开始交错
        // 第一块纯红（U≈90, V≈240），第二块纯蓝（U≈240, V≈110）
        check("第 3 组 NV12 第一组 UV = 红的 UV（U 后 V）", u8(nv[8]) == u8(i4[8]) && u8(nv[9]) == u8(i4[10]));
        check("第 3 组 NV12 第二组 UV = 蓝的 UV（U 后 V）", u8(nv[10]) == u8(i4[9]) && u8(nv[11]) == u8(i4[11]));
        check("第 3 组 第一块 U<V（红），第二块 U>V（蓝）", u8(i4[8]) < u8(i4[10]) && u8(i4[9]) > u8(i4[11]));
    }

    /* ---------------------------------------------------------------- 4 顶行优先 */

    private static void testRowOrder() {
        // 2x2：顶行白、底行黑 → Y 前两个必须是 235（顶行），后两个 16
        byte[] rgba = new byte[16];
        putPixel(rgba, 0, 255, 255, 255);
        putPixel(rgba, 4, 255, 255, 255);
        putPixel(rgba, 8, 0, 0, 0);
        putPixel(rgba, 12, 0, 0, 0);
        byte[] i420 = VideoMath.rgbaToI420(rgba, 2, 2);
        check("第 4 组 顶行（白）先出现：Y0=235", u8(i420[0]) == 235 && u8(i420[1]) == 235);
        check("第 4 组 底行（黑）后出现：Y2=16", u8(i420[2]) == 16 && u8(i420[3]) == 16);
        check("第 4 组 上下平均后色度中性 U=V=128", u8(i420[4]) == 128 && u8(i420[5]) == 128);
        byte[] nv = VideoMath.rgbaToNv12(rgba, 2, 2);
        check("第 4 组 NV12 同样顶行优先", u8(nv[0]) == 235 && u8(nv[2]) == 16);
    }

    /* ---------------------------------------------------------------- 5 flipRows */

    private static void testFlipRows() {
        // 2x3：每行一个灰度值（R=row*10）
        int w = 2, h = 3;
        byte[] src = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                putPixel(src, (y * w + x) * 4, y * 10, 0, 0);
            }
        }
        byte[] flipped = VideoMath.flipRows(src, w, h);
        checkEq("第 5 组 翻转后长度不变", flipped.length, src.length);
        checkEq("第 5 组 第 0 行变成原来的第 2 行", u8(flipped[0]), 20);
        checkEq("第 5 组 第 2 行变成原来的第 0 行", u8(flipped[(2 * w) * 4]), 0);
        check("第 5 组 第 1 行保持原地", u8(flipped[(1 * w) * 4]) == 10 && u8(flipped[(1 * w + 1) * 4]) == 10);
        byte[] twice = VideoMath.flipRows(flipped, w, h);
        check("第 5 组 翻转两次还原", sameBytes(src, twice));
        // 奇数行/单行
        byte[] odd = pattern(3, 5);
        check("第 5 组 3x5 翻两次还原", sameBytes(odd, VideoMath.flipRows(VideoMath.flipRows(odd, 3, 5), 3, 5)));
        byte[] oneRow = pattern(4, 1);
        check("第 5 组 单行翻转后不变", sameBytes(oneRow, VideoMath.flipRows(oneRow, 4, 1)));
    }

    /* ---------------------------------------------------------------- 6 frameCount */

    private static void testFrameCount() {
        checkEq("第 6 组 5s@30 = 150", VideoMath.frameCount(5f, 30), 150);
        checkEq("第 6 组 0.5s@30 = 15", VideoMath.frameCount(0.5f, 30), 15);
        checkEq("第 6 组 4s@24 = 96", VideoMath.frameCount(4f, 24), 96);
        checkEq("第 6 组 2.5s@30 = 75", VideoMath.frameCount(2.5f, 30), 75);
        checkEq("第 6 组 0s → 1", VideoMath.frameCount(0f, 30), 1);
        checkEq("第 6 组 负时长 → 1", VideoMath.frameCount(-2f, 30), 1);
        checkEq("第 6 组 NaN 时长 → 1", VideoMath.frameCount(Float.NaN, 30), 1);
        checkEq("第 6 组 无穷时长 → 1", VideoMath.frameCount(Float.POSITIVE_INFINITY, 30), 1);
        checkEq("第 6 组 fps=0 → 1", VideoMath.frameCount(5f, 0), 1);
        checkEq("第 6 组 fps 负数 → 1", VideoMath.frameCount(5f, -30), 1);
        checkEq("第 6 组 极短 0.01s@30 → 1（round 到 0 也取 1）", VideoMath.frameCount(0.01f, 30), 1);
        checkEq("第 6 组 1.01s@30 = 30", VideoMath.frameCount(1.01f, 30), 30);
        checkEq("第 6 组 1/30s@30 = 1", VideoMath.frameCount(1f / 30f, 30), 1);
        checkEq("第 6 组 超大时长不崩（封顶 MAX_VALUE）",
                VideoMath.frameCount(Float.MAX_VALUE, 30), Integer.MAX_VALUE);
    }

    /* ---------------------------------------------------------------- 7 evenFloor / 非法 */

    private static void testEvenFloorAndInvalid() {
        checkEq("第 7 组 evenFloor(5)=4", VideoMath.evenFloor(5), 4);
        checkEq("第 7 组 evenFloor(4)=4", VideoMath.evenFloor(4), 4);
        checkEq("第 7 组 evenFloor(1)=0", VideoMath.evenFloor(1), 0);
        checkEq("第 7 组 evenFloor(0)=0", VideoMath.evenFloor(0), 0);
        checkEq("第 7 组 evenFloor(2)=2", VideoMath.evenFloor(2), 2);
        checkEq("第 7 组 evenFloor(1279)=1278", VideoMath.evenFloor(1279), 1278);
        checkEq("第 7 组 evenFloor(1080)=1080", VideoMath.evenFloor(1080), 1080);
        checkEq("第 7 组 evenFloor(负数)=0", VideoMath.evenFloor(-3), 0);

        checkEq("第 7 组 I420 null → 空数组", VideoMath.rgbaToI420(null, 4, 4).length, 0);
        checkEq("第 7 组 I420 字节不够 → 空数组", VideoMath.rgbaToI420(new byte[10], 4, 4).length, 0);
        checkEq("第 7 组 I420 尺寸非法 → 空数组", VideoMath.rgbaToI420(new byte[64], 0, 4).length, 0);
        checkEq("第 7 组 NV12 null → 空数组", VideoMath.rgbaToNv12(null, 4, 4).length, 0);
        checkEq("第 7 组 NV12 字节不够 → 空数组", VideoMath.rgbaToNv12(new byte[15], 4, 4).length, 0);
        checkEq("第 7 组 flipRows null → 空数组", VideoMath.flipRows(null, 4, 4).length, 0);
        checkEq("第 7 组 flipRows 字节不够 → 空数组", VideoMath.flipRows(new byte[10], 4, 4).length, 0);
    }

    /* ---------------------------------------------------------------- 工具 */

    private static byte[] solid(int w, int h, int r, int g, int b) {
        byte[] d = new byte[w * h * 4];
        for (int i = 0; i < w * h; i++) {
            putPixel(d, i * 4, r, g, b);
        }
        return d;
    }

    private static byte[] pattern(int w, int h) {
        byte[] d = new byte[w * h * 4];
        for (int i = 0; i < w * h; i++) {
            d[i * 4] = (byte) ((i * 37) & 0xff);
            d[i * 4 + 1] = (byte) ((i * 61 + 17) & 0xff);
            d[i * 4 + 2] = (byte) ((i * 97 + 43) & 0xff);
            d[i * 4 + 3] = (byte) 255;
        }
        return d;
    }

    private static void putPixel(byte[] d, int off, int r, int g, int b) {
        d[off] = (byte) r;
        d[off + 1] = (byte) g;
        d[off + 2] = (byte) b;
        d[off + 3] = (byte) 255;
    }

    private static int i420Len(int w, int h) {
        return w * h + 2 * (w / 2) * (h / 2);
    }

    private static int nv12Len(int w, int h) {
        return w * h + 2 * (w / 2) * (h / 2);
    }

    private static int u8(byte v) {
        return v & 0xff;
    }

    private static boolean range(int v, int lo, int hi) {
        return v >= lo && v <= hi;
    }

    private static boolean sameBytes(byte[] a, byte[] b) {
        if (a == null || b == null || a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) return false;
        }
        return true;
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
