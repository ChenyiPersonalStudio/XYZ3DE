import cn.cyps.xyz3d.ui.Strings;

import java.util.HashSet;

/**
 * Strings 中英文案表的纯 JVM 测试。
 *
 * 为什么值得测：文案表最容易出的错是"英文里漏了一段中文"、"两套表 key 对不上"、
 * "占位符 %d 在英文里丢了"，这些在真机上要点遍所有界面才能发现。表本身不 import
 * android，所以能在桌面上一次性核对。跑法见 V0.10-CONTRACT.md。
 *
 * 逐条打印 PASS/FAIL，末尾打合计，有失败 exit(1)。
 */
public final class StringsTest {

    /** 覆盖度下限：界面文案太少说明表没写全（当前表 200+ 条） */
    private static final int MIN_KEYS = 180;

    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · 中英文案表测试 ==");
        try {
            testKeyParity();
        } catch (Throwable t) {
            failGroup("第 1 组 中英 key 集合", t);
        }
        try {
            testUnknownKey();
        } catch (Throwable t) {
            failGroup("第 2 组 未知 key", t);
        }
        try {
            testEnglishHasNoChinese();
        } catch (Throwable t) {
            failGroup("第 3 组 英文无中文", t);
        }
        try {
            testValuesNotEmpty();
        } catch (Throwable t) {
            failGroup("第 4 组 文案非空", t);
        }
        try {
            testLanguageSwitch();
        } catch (Throwable t) {
            failGroup("第 5 组 语言切换", t);
        }
        try {
            testKeyNaming();
        } catch (Throwable t) {
            failGroup("第 6 组 key 命名", t);
        }
        try {
            testPlaceholderParity();
        } catch (Throwable t) {
            failGroup("第 7 组 占位符一致", t);
        }
        try {
            testFormat();
        } catch (Throwable t) {
            failGroup("第 8 组 format", t);
        }
        try {
            testContractCoverage();
        } catch (Throwable t) {
            failGroup("第 9 组 契约覆盖", t);
        }
        try {
            testTranslated();
        } catch (Throwable t) {
            failGroup("第 10 组 真的翻译了", t);
        }
        try {
            testLanguageKeys();
        } catch (Throwable t) {
            failGroup("第 11 组 语言切换入口", t);
        }
        Strings.setLang(Strings.ZH);
        System.out.println();
        System.out.println("PASS " + passed + " / FAIL " + failed);
        if (failed > 0) System.exit(1);
    }

    /* ------------------------------------------------------------ 第 1 组 */

    private static void testKeyParity() {
        Strings.setLang(Strings.ZH);
        String[] zhKeys = Strings.keys();
        Strings.setLang(Strings.EN);
        String[] enKeys = Strings.keys();

        check("1 key 数量达到覆盖度下限（" + zhKeys.length + " >= " + MIN_KEYS + "）",
                zhKeys.length >= MIN_KEYS);
        check("1 中英 key 数量相同（" + zhKeys.length + " / " + enKeys.length + "）",
                zhKeys.length == enKeys.length);

        String firstDiff = null;
        int n = Math.min(zhKeys.length, enKeys.length);
        for (int i = 0; i < n; i++) {
            if (!zhKeys[i].equals(enKeys[i])) {
                firstDiff = zhKeys[i] + " / " + enKeys[i];
                break;
            }
        }
        check("1 中英 key 集合完全一致" + (firstDiff == null ? "" : "（首个不同：" + firstDiff + "）"),
                firstDiff == null);
        check("1 key 按字母序返回", isSorted(zhKeys));
    }

    /* ------------------------------------------------------------ 第 2 组 */

    private static void testUnknownKey() {
        Strings.setLang(Strings.ZH);
        check("2 未知 key 原样返回", "no.such.key".equals(Strings.get("no.such.key")));
        check("2 空字符串 key 原样返回", "".equals(Strings.get("")));
        check("2 null key 返回空串（不返回 null）", "".equals(Strings.get(null)));
        check("2 未知 key 的 format 也原样返回", "no.such.key".equals(Strings.format("no.such.key")));
    }

    /* ------------------------------------------------------------ 第 3 组 */

    private static void testEnglishHasNoChinese() {
        Strings.setLang(Strings.EN);
        String[] keys = Strings.keys();
        String badKey = null;
        String badValue = null;
        for (int i = 0; i < keys.length; i++) {
            // 语言切换按钮里的 "中文" 是语言名本身，英文界面也要原样显示（让用户知道能切回来），豁免
            if (keys[i].startsWith("lang.")) continue;
            String value = Strings.get(keys[i]);
            if (hasChinese(value)) {
                badKey = keys[i];
                badValue = value;
                break;
            }
        }
        check("3 英文表不含中文字符" + (badKey == null ? "" : "（" + badKey + " = " + badValue + "）"),
                badKey == null);
    }

    /* ------------------------------------------------------------ 第 4 组 */

    private static void testValuesNotEmpty() {
        Strings.setLang(Strings.ZH);
        String[] zhKeys = Strings.keys();
        String emptyZh = firstEmpty(zhKeys);
        Strings.setLang(Strings.EN);
        String[] enKeys = Strings.keys();
        String emptyEn = firstEmpty(enKeys);
        check("4 中文表没有空文案" + (emptyZh == null ? "" : "（" + emptyZh + "）"), emptyZh == null);
        check("4 英文表没有空文案" + (emptyEn == null ? "" : "（" + emptyEn + "）"), emptyEn == null);
    }

    private static String firstEmpty(String[] keys) {
        for (int i = 0; i < keys.length; i++) {
            String value = Strings.get(keys[i]);
            if (value == null || value.length() == 0) return keys[i];
        }
        return null;
    }

    /* ------------------------------------------------------------ 第 5 组 */

    private static void testLanguageSwitch() {
        Strings.setLang(Strings.ZH);
        check("5 默认语言是中文", Strings.lang() == Strings.ZH && !Strings.isEn());
        check("5 中文下取到中文文案", "编辑器".equals(Strings.get("demo.editor")));

        Strings.setLang(Strings.EN);
        check("5 切到英文后 lang() = EN", Strings.lang() == Strings.EN && Strings.isEn());
        check("5 英文下取到英文文案", "Editor".equals(Strings.get("demo.editor")));

        Strings.setLang(Strings.ZH);
        check("5 切回中文生效", "编辑器".equals(Strings.get("demo.editor")));

        Strings.setLang(99);
        check("5 非法语言值退回中文", Strings.lang() == Strings.ZH);
        Strings.setLang(-7);
        check("5 负数语言值退回中文", Strings.lang() == Strings.ZH);
    }

    /* ------------------------------------------------------------ 第 6 组 */

    private static void testKeyNaming() {
        Strings.setLang(Strings.ZH);
        String[] keys = Strings.keys();
        String bad = null;
        for (int i = 0; i < keys.length; i++) {
            if (!isValidKey(keys[i])) {
                bad = keys[i];
                break;
            }
        }
        check("6 key 都是 点号分段的小写命名" + (bad == null ? "" : "（" + bad + "）"), bad == null);

        // 同一组内不能有重复 key（keys() 来自 HashMap，天然不会重；这里顺带核对没有同名）
        HashSet<String> set = new HashSet<String>();
        boolean dup = false;
        for (int i = 0; i < keys.length; i++) {
            if (!set.add(keys[i])) dup = true;
        }
        check("6 key 没有重复", !dup);
    }

    /** 合法 key：小写字母/数字/下划线，至少含一个点，每段不以数字开头。 */
    private static boolean isValidKey(String key) {
        if (key == null || key.length() == 0) return false;
        if (key.indexOf('.') < 0) return false;
        boolean segmentStart = true;
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c == '.') {
                if (segmentStart) return false;
                segmentStart = true;
                continue;
            }
            if (segmentStart) {
                if (!(c >= 'a' && c <= 'z')) return false;
                segmentStart = false;
            } else if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_')) {
                return false;
            }
        }
        return !segmentStart;
    }

    /* ------------------------------------------------------------ 第 7 组 */

    private static void testPlaceholderParity() {
        Strings.setLang(Strings.ZH);
        String[] keys = Strings.keys();
        String bad = null;
        for (int i = 0; i < keys.length; i++) {
            String zh = Strings.get(keys[i]);
            Strings.setLang(Strings.EN);
            String en = Strings.get(keys[i]);
            Strings.setLang(Strings.ZH);
            String zhSpecs = formatSpecs(zh);
            String enSpecs = formatSpecs(en);
            if (!zhSpecs.equals(enSpecs)) {
                bad = keys[i] + "：ZH[" + zhSpecs + "] EN[" + enSpecs + "]";
                break;
            }
        }
        check("7 中英占位符顺序与类型一致" + (bad == null ? "" : "（" + bad + "）"), bad == null);
    }

    /** 提取 %d / %s 这类格式说明的类型字母，拼成一个字符串用于对比。 */
    private static String formatSpecs(String text) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i + 1 < text.length(); i++) {
            if (text.charAt(i) != '%') continue;
            int j = i + 1;
            while (j < text.length()
                    && (Character.isDigit(text.charAt(j)) || text.charAt(j) == '$')) {
                j++;
            }
            if (j < text.length() && Character.isLetter(text.charAt(j))) {
                sb.append(text.charAt(j));
            }
            i = j;
        }
        return sb.toString();
    }

    /* ------------------------------------------------------------ 第 8 组 */

    private static void testFormat() {
        Strings.setLang(Strings.ZH);
        check("8 中文带 %d/%s 的模板能代入（toast.imported）",
                "已导入 cube.obj（12 面）".equals(
                        Strings.format("toast.imported", "cube.obj", Integer.valueOf(12))));
        check("8 中文 fps 模板能代入", "60 FPS".equals(
                Strings.format("demo.fps_value", Integer.valueOf(60))));

        Strings.setLang(Strings.EN);
        check("8 英文带 %d/%s 的模板能代入（toast.imported）",
                "Imported cube.obj (12 faces)".equals(
                        Strings.format("toast.imported", "cube.obj", Integer.valueOf(12))));
        check("8 参数不够时返回模板不崩",
                Strings.format("toast.imported", "only-one-arg").equals(
                        Strings.get("toast.imported")));
        check("8 无参数的模板原样返回",
                "Editor".equals(Strings.format("demo.editor")));
        Strings.setLang(Strings.ZH);
    }

    /* ------------------------------------------------------------ 第 9 组 */

    private static void testContractCoverage() {
        Strings.setLang(Strings.ZH);
        HashSet<String> keys = new HashSet<String>();
        String[] all = Strings.keys();
        for (int i = 0; i < all.length; i++) keys.add(all[i]);

        String[] required = {
                "app.title",
                "demo.editor", "demo.auto_rotate", "demo.grid", "demo.reset_view",
                "editor.shape", "editor.examples", "editor.import", "editor.model",
                "editor.duplicate", "editor.delete", "editor.save", "editor.export",
                "editor.reset", "editor.face", "editor.vertex", "editor.edge",
                "editor.edge_loop", "editor.extrude", "editor.delete_face",
                "editor.subdivide", "editor.weld", "editor.undo", "editor.redo",
                "editor.history",
                "shape.cube", "shape.lathe", "shape.polygon",
                "example.stairs", "example.l_extrude", "example.vase",
                "material.plain", "material.checker", "material.stripe", "material.noise",
                "inspector.position", "inspector.scale", "inspector.color", "inspector.material",
                "status.scene", "status.object_hint", "status.mode_face",
                "toast.select_object", "toast.imported", "toast.exported_download",
                "panel.polygon_title", "panel.lathe_title",
                "device.dialog_title", "crash.title", "export.model_glb", "undo.extrude",
                "lang.toggle", "lang.item_to_en", "lang.item_to_zh", "menu.more", "menu.title",
        };
        String missing = null;
        for (int i = 0; i < required.length; i++) {
            if (!keys.contains(required[i])) {
                missing = required[i];
                break;
            }
        }
        check("9 契约点名的关键 key 都存在" + (missing == null ? "" : "（缺 " + missing + "）"),
                missing == null);

        String[] prefixes = {
                "app.", "demo.", "editor.", "shape.", "example.", "object.", "material.",
                "scene.", "inspector.", "status.", "dialog.", "export.", "toast.",
                "error.", "panel.", "device.", "crash.", "undo.",
        };
        String emptyPrefix = null;
        for (int i = 0; i < prefixes.length; i++) {
            boolean found = false;
            for (int k = 0; k < all.length; k++) {
                if (all[k].startsWith(prefixes[i])) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                emptyPrefix = prefixes[i];
                break;
            }
        }
        check("9 每个界面分区都至少有一条文案"
                + (emptyPrefix == null ? "" : "（" + emptyPrefix + " 为空）"), emptyPrefix == null);
    }

    /* ------------------------------------------------------------ 第 10 组 */

    private static void testTranslated() {
        Strings.setLang(Strings.ZH);
        String[] keys = Strings.keys();
        String untranslated = null;
        for (int i = 0; i < keys.length; i++) {
            // 语言名键（lang.*）中英都是同一个标签，属于有意保留，不算"没翻译"
            if (keys[i].startsWith("lang.")) continue;
            String zh = Strings.get(keys[i]);
            if (!hasChinese(zh)) continue;
            Strings.setLang(Strings.EN);
            String en = Strings.get(keys[i]);
            Strings.setLang(Strings.ZH);
            if (zh.equals(en)) {
                untranslated = keys[i];
                break;
            }
        }
        check("10 中文文案都有对应英文（没有原样复制）"
                + (untranslated == null ? "" : "（" + untranslated + "）"), untranslated == null);
    }

    /* ------------------------------------------------------------ 第 11 组 */

    private static void testLanguageKeys() {
        Strings.setLang(Strings.ZH);
        check("11 中文界面语言按钮 = EN / 中文", "EN / 中文".equals(Strings.get("lang.toggle")));
        check("11 中文界面菜单项指向 English", "English".equals(Strings.get("lang.item_to_en")));
        check("11 菜单标题有中文", "菜单".equals(Strings.get("menu.title")));
        check("11 overflow 按钮文案非空", Strings.get("menu.more").length() > 0);

        Strings.setLang(Strings.EN);
        check("11 英文界面语言按钮仍是 EN / 中文", "EN / 中文".equals(Strings.get("lang.toggle")));
        check("11 英文界面菜单项指向中文", "中文".equals(Strings.get("lang.item_to_zh")));
        check("11 英文菜单标题 = Menu", "Menu".equals(Strings.get("menu.title")));
        Strings.setLang(Strings.ZH);
    }

    /* ------------------------------------------------------------ 测试工具 */

    private static boolean hasChinese(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= 0x4E00 && c <= 0x9FFF)     // 常用汉字
                    || (c >= 0x3400 && c <= 0x4DBF)   // 扩展 A
                    || (c >= 0x3000 && c <= 0x303F)   // 中文标点
                    || (c >= 0xFF00 && c <= 0xFFEF)) { // 全角符号
                return true;
            }
        }
        return false;
    }

    private static boolean isSorted(String[] values) {
        for (int i = 1; i < values.length; i++) {
            if (values[i - 1].compareTo(values[i]) > 0) return false;
        }
        return true;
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

    private static void failGroup(String what, Throwable t) {
        failed++;
        System.out.println("FAIL  " + what + " 抛异常: " + t);
        t.printStackTrace(System.out);
    }
}
