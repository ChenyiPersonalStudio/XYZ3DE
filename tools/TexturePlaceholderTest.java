import cn.cyps.xyz3d.engine.Texture;

/**
 * Texture 的纯逻辑测试（不建 GL 纹理，桌面 JVM 直接跑）。
 *
 * 贴图这条路上真正容易错的是"看不见的数学"：缩图系数算错会整张糊掉或爆内存，
 * 缓存键算错会拿错图，LRU 顺序算错会把正在用的图释放掉。
 * 这些都在 Texture 里抽成了静态方法，不需要 GL 就能钉死。
 *
 * 一共 5 组，逐条打印 PASS/FAIL，末尾打印合计，有失败 exit(1)。
 */
public final class TexturePlaceholderTest {

    private static final int MAX = Texture.MAX_SIZE;
    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · texture-placeholder 测试 ==");

        try {
            testSampleSize();
        } catch (Throwable t) {
            failGroup("第 1 组 缩图尺寸", t);
        }
        try {
            testStorageBytes();
        } catch (Throwable t) {
            failGroup("第 2 组 显存估算", t);
        }
        try {
            testCacheKey();
        } catch (Throwable t) {
            failGroup("第 3 组 缓存键", t);
        }
        try {
            testTokensAndLru();
        } catch (Throwable t) {
            failGroup("第 4 组 LRU 顺序", t);
        }
        try {
            testEmptyData();
        } catch (Throwable t) {
            failGroup("第 5 组 空数据", t);
        }

        System.out.println("----------------------------------------");
        System.out.println("合计: PASS " + passed + " / FAIL " + failed);
        if (failed > 0) {
            System.out.println("有失败用例，退出码 1");
            System.exit(1);
        }
        System.out.println("全部通过");
    }

    /* ---------------------------------------------------------------- 1 缩图尺寸 */

    private static void testSampleSize() {
        check("第 1 组 MAX_SIZE == 1024", MAX == 1024);
        checkEq("第 1 组 1024 不缩", Texture.inSampleSizeFor(1024, 1024, MAX), 1);
        checkEq("第 1 组 800 不缩", Texture.inSampleSizeFor(800, 600, MAX), 1);
        checkEq("第 1 组 2048 缩 2 倍", Texture.inSampleSizeFor(2048, 1024, MAX), 2);
        checkEq("第 1 组 3000 缩 4 倍", Texture.inSampleSizeFor(3000, 2000, MAX), 4);
        checkEq("第 1 组 4096 缩 4 倍", Texture.inSampleSizeFor(4096, 4096, MAX), 4);
        checkEq("第 1 组 非法宽高兜底 1", Texture.inSampleSizeFor(0, 0, MAX), 1);
        checkEq("第 1 组 负宽兜底 1", Texture.inSampleSizeFor(-5, 100, MAX), 1);
        checkEq("第 1 组 非法 maxSize 兜底 1", Texture.inSampleSizeFor(4000, 4000, 0), 1);

        // 对一批常见尺寸验证：缩完最长边一定 <= MAX_SIZE，而且系数是 2 的幂
        int[] sizes = new int[] { 1, 100, 1023, 1024, 1025, 1600, 2000, 3000, 4096, 8000 };
        boolean ok = true;
        boolean powerOfTwo = true;
        for (int i = 0; i < sizes.length; i++) {
            int sample = Texture.inSampleSizeFor(sizes[i], sizes[i] / 2 + 1, MAX);
            if (sizes[i] / sample > MAX) ok = false;
            if ((sample & (sample - 1)) != 0) powerOfTwo = false;
        }
        check("第 1 组 各种尺寸缩完都 <= MAX_SIZE", ok);
        check("第 1 组 缩图系数都是 2 的幂", powerOfTwo);
    }

    /* ---------------------------------------------------------------- 2 显存估算 */

    private static void testStorageBytes() {
        checkEq("第 2 组 1024x1024 = 4MB", Texture.storageBytesFor(1024, 1024), 4 * 1024 * 1024);
        checkEq("第 2 组 10x20 = 800B", Texture.storageBytesFor(10, 20), 800);
        checkEq("第 2 组 宽 0 返回 0", Texture.storageBytesFor(0, 100), 0);
        checkEq("第 2 组 高 0 返回 0", Texture.storageBytesFor(100, 0), 0);
        checkEq("第 2 组 负数返回 0", Texture.storageBytesFor(-1, -1), 0);
        checkEq("第 2 组 8192x8192 = 256MB 不溢出",
                Texture.storageBytesFor(8192, 8192), 8192 * 8192 * 4);
        checkEq("第 2 组 超大尺寸封顶 Integer.MAX_VALUE",
                Texture.storageBytesFor(65535, 65535), Integer.MAX_VALUE);
    }

    /* ---------------------------------------------------------------- 3 缓存键 */

    private static void testCacheKey() {
        byte[] a = new byte[] { 1, 2, 3 };
        byte[] b = new byte[] { 1, 2, 3 }; // 内容相同但是另一个对象
        check("第 3 组 同物体同一字节数组键相同",
                Texture.cacheKey(7, a) == Texture.cacheKey(7, a));
        check("第 3 组 同物体换了数组键不同",
                Texture.cacheKey(7, a) != Texture.cacheKey(7, b));
        check("第 3 组 不同物体同一数组键不同",
                Texture.cacheKey(7, a) != Texture.cacheKey(8, a));
        check("第 3 组 空数据键 = id 左移 32",
                Texture.cacheKey(7, null) == (7L << 32));
        check("第 3 组 不同 id 的空数据键不同",
                Texture.cacheKey(7, null) != Texture.cacheKey(8, null));
    }

    /* ---------------------------------------------------------------- 4 LRU */

    private static void testTokensAndLru() {
        int t1 = Texture.nextToken();
        int t2 = Texture.nextToken();
        int t3 = Texture.nextToken();
        check("第 4 组 nextToken 单调递增",
                t1 > 0 && t2 > t1 && t3 > t2);

        checkEq("第 4 组 最久未用下标 [5,2,9] -> 1",
                Texture.oldestTokenIndex(new int[] { 5, 2, 9 }, 3), 1);
        checkEq("第 4 组 只有一个元素",
                Texture.oldestTokenIndex(new int[] { 7 }, 1), 0);
        checkEq("第 4 组 平局取更早下标",
                Texture.oldestTokenIndex(new int[] { 3, 3 }, 2), 0);
        checkEq("第 4 组 中间并列最小取更早下标",
                Texture.oldestTokenIndex(new int[] { 9, 4, 4, 8 }, 4), 1);
        checkEq("第 4 组 null 返回 -1",
                Texture.oldestTokenIndex(null, 3), -1);
        checkEq("第 4 组 空数组返回 -1",
                Texture.oldestTokenIndex(new int[0], 0), -1);
        checkEq("第 4 组 count <= 0 返回 -1",
                Texture.oldestTokenIndex(new int[] { 1, 2 }, 0), -1);
        checkEq("第 4 组 count 超过数组长度按长度算",
                Texture.oldestTokenIndex(new int[] { 9, 1 }, 5), 1);

        // 模拟真实使用顺序：t1 最旧，t3 最新，应该释放下标 0
        int old = Texture.oldestTokenIndex(new int[] { t1, t3, t2 }, 3);
        checkEq("第 4 组 真实使用序号里最旧的是第一个", old, 0);
    }

    /* ---------------------------------------------------------------- 5 空数据 */

    private static void testEmptyData() {
        check("第 5 组 null 算空", Texture.isEmptyData(null));
        check("第 5 组 零长数组算空", Texture.isEmptyData(new byte[0]));
        check("第 5 组 有内容的字节不算空", !Texture.isEmptyData(new byte[] { 1 }));
        // 空数据不碰 GL / Bitmap，直接返回 null（这条在桌面 JVM 上也能跑）
        check("第 5 组 fromBytes(null) 返回 null", Texture.fromBytes(null) == null);
        check("第 5 组 fromBytes(空字节) 返回 null", Texture.fromBytes(new byte[0]) == null);
    }

    /* ---------------------------------------------------------------- 工具 */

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
