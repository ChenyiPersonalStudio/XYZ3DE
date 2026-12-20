import cn.cyps.xyz3d.io.ProjectStore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * ProjectStore（多工程存储）的纯 JVM 测试。
 *
 * 为什么要有它：多工程最容易错的是"数据安全"——删除时把当前工程指丢、复制出来还共用目录、
 * 清理未用贴图时把别的工程还要用的图删了、路径穿越 id 把外面的目录删了。
 * ProjectStore 只用 java.io，所以能在桌面上造目录、造坏数据、真删真写来验证。
 *
 * 临时目录：优先环境变量 TMPDIR（Android 上 java.io.tmpdir 往往不可写），
 * 其次 java.io.tmpdir；都不可写就打印 SKIP 并正常退出（exit 0）。
 * 逐条打印 PASS/FAIL，末尾打合计，有失败 exit(1)。
 */
public final class ProjectStoreTest {

    private static final java.nio.charset.Charset UTF8 = StandardCharsets.UTF_8;

    private static int passed = 0;
    private static int failed = 0;
    private static File tmpRoot;

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · 多工程存储测试 ==");
        tmpRoot = makeTempDir();
        if (tmpRoot == null) {
            System.out.println("SKIP: 没有可写的临时目录（TMPDIR 和 java.io.tmpdir 都不可用），跳过多工程存储测试");
            return;
        }
        try {
            testEmptyAndBadInput();
        } catch (Throwable t) {
            failGroup("第 1 组 空状态与坏输入", t);
        }
        try {
            testCreateAndList();
        } catch (Throwable t) {
            failGroup("第 2 组 create / list / get", t);
        }
        try {
            testCurrentAndFallbacks();
        } catch (Throwable t) {
            failGroup("第 3 组 current 与坏目录回退", t);
        }
        try {
            testRename();
        } catch (Throwable t) {
            failGroup("第 4 组 rename", t);
        }
        try {
            testDuplicate();
        } catch (Throwable t) {
            failGroup("第 5 组 duplicate", t);
        }
        try {
            testDelete();
        } catch (Throwable t) {
            failGroup("第 6 组 delete 与 current 回退", t);
        }
        try {
            testMigrateLegacy();
        } catch (Throwable t) {
            failGroup("第 7 组 migrateLegacy", t);
        }
        try {
            testTexturesAndCleanup();
        } catch (Throwable t) {
            failGroup("第 8 组 贴图引用与清理", t);
        }
        try {
            testTotalBytes();
        } catch (Throwable t) {
            failGroup("第 9 组 totalBytes", t);
        }
        System.out.println();
        System.out.println("PASS " + passed + " / FAIL " + failed);
        deleteRecursive(tmpRoot);
        if (failed > 0) System.exit(1);
    }

    /* ------------------------------------------------------------ 第 1 组 */

    private static void testEmptyAndBadInput() {
        File root = new File(tmpRoot, "g1-files");
        ProjectStore store = new ProjectStore(root);
        check("1 空 root：list 为空", store.list().isEmpty());
        check("1 空 root：currentId 为 null", store.currentId() == null);
        check("1 空 root：totalBytes 为 0", store.totalBytes() == 0L);
        check("1 空 root：referencedTextures 为空", store.referencedTextures().isEmpty());

        check("1 get 不存在的 id 返回 null", store.get("p0-0") == null);
        check("1 get(null) 返回 null", store.get(null) == null);
        check("1 get(../x) 返回 null", store.get("../x") == null);
        check("1 get(..) 返回 null", store.get("..") == null);
        check("1 get(空串) 返回 null", store.get("") == null);
        check("1 get(a/b) 返回 null", store.get("a/b") == null);
        check("1 readScene(../x) 返回 null", store.readScene("../x") == null);
        check("1 readScene(null) 返回 null", store.readScene(null) == null);
        check("1 writeScene(../x) 返回 false", !store.writeScene("../x", "{}"));
        check("1 writeScene(null id) 返回 false", !store.writeScene(null, "{}"));
        check("1 rename(../x) 返回 false", !store.rename("../x", "n"));
        check("1 duplicate(../x) 返回 null", store.duplicate("../x", "n") == null);
        check("1 delete(../x) 返回 false", !store.delete("../x"));
        store.setCurrentId("../x");
        check("1 setCurrentId(../x) 不生效：currentId 仍为 null", store.currentId() == null);
        check("1 路径穿越没有在 root 外写出东西",
                !new File(tmpRoot, "x").exists() && !new File(root, "x").exists());
        check("1 空 root 的 get 不会顺手把目录造出来", !root.exists());

        // rootDir 为 null：所有方法降级、不抛
        ProjectStore none = new ProjectStore(null);
        check("1 rootDir=null：list 为空", none.list().isEmpty());
        check("1 rootDir=null：currentId 为 null", none.currentId() == null);
        check("1 rootDir=null：create 返回 null", none.create("a", "{}") == null);
        check("1 rootDir=null：get 返回 null", none.get("p1") == null);
        check("1 rootDir=null：delete 返回 false", !none.delete("p1"));
        check("1 rootDir=null：totalBytes 为 0", none.totalBytes() == 0L);
        check("1 rootDir=null：referencedTextures 为空", none.referencedTextures().isEmpty());
        check("1 rootDir=null：cleanup 返回 {0,0}",
                none.cleanupUnreferenced(new File(tmpRoot, "no-such-dir"))[0] == 0L);
        none.setCurrentId("p1");   // 不抛即可
        check("1 rootDir=null：setCurrentId 不抛、currentId 仍 null", none.currentId() == null);
    }

    /* ------------------------------------------------------------ 第 2 组 */

    private static void testCreateAndList() {
        File root = new File(tmpRoot, "g2-files");
        ProjectStore store = new ProjectStore(root);
        String scene1 = "{\"objects\":[{\"id\":1,\"name\":\"a\"},{\"id\":2,\"name\":\"b\"}],\"version\":2}";
        ProjectStore.Project p1 = store.create("  我的\n工程  ", scene1);
        check("2 create 返回非 null", p1 != null);
        check("2 create 的 id 以 p 开头", p1 != null && p1.id.startsWith("p"));
        check("2 名字清洗：去换行 + 去首尾空白", p1 != null && "我的工程".equals(p1.name));
        check("2 name.txt 按 UTF-8 落盘", p1 != null
                && "我的工程".equals(readText(new File(storeDir(root, p1.id), "name.txt"))));
        check("2 create 落盘了 scene.json", p1 != null && scene1.equals(readText(sceneFile(root, p1.id))));
        check("2 bytes = scene.json 的 UTF-8 字节数",
                p1 != null && p1.bytes == scene1.getBytes(UTF8).length);
        check("2 objectCount = scene 里 \"id\": 的个数（2）", p1 != null && p1.objectCount == 2);
        check("2 updatedAt > 0", p1 != null && p1.updatedAt > 0L);
        check("2 get 读出的字段与 create 返回一致", sameProject(store.get(p1.id), p1));
        check("2 readScene 往返一致", scene1.equals(store.readScene(p1.id)));

        ProjectStore.Project p2 = store.create(null, "{}");
        check("2 name=null 兜底「工程」", p2 != null && "工程".equals(p2.name));
        ProjectStore.Project p3 = store.create("  \n\t ", "{\"id\":1}");
        check("2 只有空白/换行也兜底「工程」", p3 != null && "工程".equals(p3.name));
        check("2 objectCount：只有一个 \"id\": 时是 1", p3 != null && p3.objectCount == 1);
        StringBuilder longName = new StringBuilder();
        for (int i = 0; i < 60; i++) longName.append('名');
        ProjectStore.Project p4 = store.create(longName.toString(), "{}");
        check("2 超长名字截到 40 个字", p4 != null && p4.name.length() == 40);
        check("2 截断后是原名的前 40 个字", p4 != null && longName.toString().startsWith(p4.name));

        // 同一毫秒连续 create：id 不能撞
        HashSet<String> ids = new HashSet<String>();
        boolean allCreated = true;
        for (int i = 0; i < 6; i++) {
            ProjectStore.Project p = store.create("批量" + i, "{}");
            if (p == null) allCreated = false;
            else ids.add(p.id);
        }
        check("2 连续 create 6 次都成功", allCreated);
        check("2 连续 create 的 id 互不相同（同毫秒不撞）", ids.size() == 6);
        boolean allDirs = true;
        for (String id : ids) {
            if (!sceneFile(root, id).isFile()) allDirs = false;
        }
        check("2 每个新工程目录都落盘了 scene.json", allDirs);
        check("2 list 数量 = 4 + 6", store.list().size() == 10);

        // 用 mtime 控制排序：updatedAt 降序
        ProjectStore.Project a = store.create("A", "{}");
        ProjectStore.Project b = store.create("B", "{}");
        ProjectStore.Project c = store.create("C", "{}");
        long base = (System.currentTimeMillis() / 1000L + 500L) * 1000L;   // 对齐到秒，兼容粗粒度文件系统
        setSceneMtime(root, a.id, base + 3000L);
        setSceneMtime(root, b.id, base + 1000L);
        setSceneMtime(root, c.id, base + 2000L);
        List<ProjectStore.Project> sorted = store.list();
        check("2 list 按 updatedAt 降序：a 最前", sorted.size() == 13 && a.id.equals(sorted.get(0).id));
        check("2 list 降序：c 第二、b 第三（B 最小但在最后）",
                sorted.size() == 13 && c.id.equals(sorted.get(1).id) && b.id.equals(sorted.get(2).id));
        check("2 updatedAt 取 scene.json 的 mtime",
                sorted.size() == 13 && sorted.get(0).updatedAt == base + 3000L
                        && sorted.get(1).updatedAt == base + 2000L);
        check("2 不带那三个时其余工程的 updatedAt 也都是正数", allUpdatedAtPositive(sorted));
    }

    /* ------------------------------------------------------------ 第 3 组 */

    private static void testCurrentAndFallbacks() {
        File root = new File(tmpRoot, "g3-files");
        ProjectStore store = new ProjectStore(root);
        ProjectStore.Project p = store.create("工程一", "{\"objects\":[{\"id\":1}]}");
        File projects = new File(root, "projects");

        store.setCurrentId(p.id);
        check("3 setCurrentId 后 currentId 返回该 id", p.id.equals(store.currentId()));
        check("3 current.txt 里存的就是该 id",
                p.id.equals(readText(new File(projects, "current.txt"))));
        store.setCurrentId(null);
        check("3 setCurrentId(null) 清空 current", store.currentId() == null);
        store.setCurrentId(p.id);
        store.setCurrentId("../x");
        check("3 setCurrentId(../x) 被忽略：原 current 不被覆盖", p.id.equals(store.currentId()));
        check("3 current.txt 没有被写成 ../x", p.id.equals(readText(new File(projects, "current.txt"))));
        store.setCurrentId("p-missing-0");
        check("3 current 指向不存在的工程 → currentId 返回 null（失效）", store.currentId() == null);
        store.setCurrentId(p.id);

        // 手动建一个只有目录的"工程"：没有 name.txt / scene.json
        File manual = new File(projects, "pmanual");
        manual.mkdirs();
        ProjectStore.Project mp = store.get("pmanual");
        check("3 缺 name.txt 回退 id", mp != null && "pmanual".equals(mp.name));
        check("3 缺 scene.json：bytes=0、objectCount=0",
                mp != null && mp.bytes == 0L && mp.objectCount == 0);
        check("3 缺 scene.json：readScene 返回 null", store.readScene("pmanual") == null);
        check("3 缺 scene.json 的目录仍出现在 list 里", containsId(store.list(), "pmanual"));
        writeText(new File(manual, "name.txt"), "手动工程");
        check("3 手动写 name.txt 后 get 读到名字", "手动工程".equals(store.get("pmanual").name));
        check("3 手动工程可以 writeScene", store.writeScene("pmanual", "{\"id\":1}"));
        check("3 手动工程写后 objectCount=1", store.get("pmanual").objectCount == 1);

        // scene.json 读失败（被同名目录占位）：仍返回工程，bytes/objectCount=0
        ProjectStore.Project p2 = store.create("坏场景", "{\"id\":1}");
        File badScene = sceneFile(root, p2.id);
        badScene.delete();
        badScene.mkdirs();
        ProjectStore.Project bad = store.get(p2.id);
        check("3 scene.json 读失败仍返回工程", bad != null);
        check("3 scene.json 读失败时 bytes=0、objectCount=0",
                bad != null && bad.bytes == 0L && bad.objectCount == 0);
        check("3 scene.json 读失败时名字仍从 name.txt 读", bad != null && "坏场景".equals(bad.name));
        check("3 scene.json 读失败不影响其它工程", store.get(p.id) != null);

        // 坏条目：projects 下的普通文件、名字带空格的目录都跳过
        writeText(new File(projects, "junk.txt"), "x");
        check("3 projects 下的普通文件不算工程",
                !containsId(store.list(), "junk.txt") && store.get("junk.txt") == null);
        File badNameDir = new File(projects, "bad name");
        badNameDir.mkdirs();
        check("3 名字不合 id 规则的目录跳过",
                !containsId(store.list(), "bad name") && store.get("bad name") == null);

        // 外部把当前工程目录删掉：currentId 失效返回 null
        store.setCurrentId(p.id);
        deleteRecursive(storeDir(root, p.id));
        check("3 当前工程目录被外部删掉后 currentId 返回 null（失效）", store.currentId() == null);
    }

    /* ------------------------------------------------------------ 第 4 组 */

    private static void testRename() {
        File root = new File(tmpRoot, "g4-files");
        ProjectStore store = new ProjectStore(root);
        String scene = "{\"objects\":[{\"id\":1,\"name\":\"原\"}]}";
        ProjectStore.Project p = store.create("原名", scene);
        long bytesBefore = p.bytes;
        int objectsBefore = p.objectCount;

        check("4 rename 成功", store.rename(p.id, "  新\n名字  "));
        check("4 rename 清洗后名字正确", "新名字".equals(store.get(p.id).name));
        check("4 rename 写入 name.txt", "新名字".equals(readText(new File(storeDir(root, p.id), "name.txt"))));
        check("4 rename 空名字兜底「工程」",
                store.rename(p.id, "   ") && "工程".equals(store.get(p.id).name));
        check("4 rename(null 名字) 不抛，兜底「工程」",
                store.rename(p.id, null) && "工程".equals(store.get(p.id).name));
        check("4 rename 不存在的 id 返回 false", !store.rename("p-missing-0", "x"));
        check("4 rename(../x) 返回 false", !store.rename("../x", "x"));
        check("4 rename 不改 scene 与字节数/物体数",
                scene.equals(store.readScene(p.id))
                        && store.get(p.id).bytes == bytesBefore
                        && store.get(p.id).objectCount == objectsBefore);
    }

    /* ------------------------------------------------------------ 第 5 组 */

    private static void testDuplicate() {
        File root = new File(tmpRoot, "g5-files");
        ProjectStore store = new ProjectStore(root);
        String scene = "{\"objects\":[{\"id\":1,\"name\":\"原\"}]}";
        ProjectStore.Project p = store.create("原工程", scene);
        store.setCurrentId(p.id);

        ProjectStore.Project d = store.duplicate(p.id, "  副本\n工程 ");
        check("5 duplicate 返回新工程", d != null);
        check("5 副本 id 与原 id 不同且以 p 开头",
                d != null && !p.id.equals(d.id) && d.id.startsWith("p"));
        check("5 副本名字被清洗", d != null && "副本工程".equals(d.name));
        check("5 副本 scene 与原 scene 相同", d != null && scene.equals(store.readScene(d.id)));
        check("5 副本 bytes/objectCount 与原一致",
                d != null && d.bytes == p.bytes && d.objectCount == p.objectCount);
        check("5 原工程仍在，list 变 2 个", store.get(p.id) != null && store.list().size() == 2);
        check("5 duplicate 不改 current", p.id.equals(store.currentId()));
        check("5 副本有独立目录", !storeDir(root, d.id).equals(storeDir(root, p.id)));

        // 副本独立性：改副本的 scene，原工程不受影响
        check("5 改副本 scene 成功", store.writeScene(d.id, "{\"objects\":[]}"));
        check("5 改副本后原工程 scene 不受影响", scene.equals(store.readScene(p.id)));
        check("5 副本内容变成新值", "{\"objects\":[]}".equals(store.readScene(d.id)));

        ProjectStore.Project d2 = store.duplicate(p.id, null);
        check("5 第二次 duplicate 又得到新 id",
                d2 != null && !d2.id.equals(p.id) && !d2.id.equals(d.id));
        check("5 duplicate 的 newName 为空兜底「工程」", d2 != null && "工程".equals(d2.name));
        check("5 duplicate 不存在的源返回 null", store.duplicate("p-missing-0", "x") == null);
        check("5 duplicate(../x) 返回 null", store.duplicate("../x", "x") == null);
        check("5 duplicate(null) 返回 null", store.duplicate(null, "x") == null);
        check("5 三个工程并存", store.list().size() == 3);
    }

    /* ------------------------------------------------------------ 第 6 组 */

    private static void testDelete() {
        File root = new File(tmpRoot, "g6-files");
        ProjectStore store = new ProjectStore(root);
        ProjectStore.Project a = store.create("A", "{\"id\":1}");
        ProjectStore.Project b = store.create("B", "{\"id\":2}");
        ProjectStore.Project c = store.create("C", "{\"id\":3}");
        long base = (System.currentTimeMillis() / 1000L + 500L) * 1000L;
        setSceneMtime(root, a.id, base + 1000L);
        setSceneMtime(root, b.id, base + 2000L);
        setSceneMtime(root, c.id, base + 3000L);
        store.setCurrentId(b.id);

        check("6 删非当前工程返回 true 且 current 不变",
                store.delete(a.id) && b.id.equals(store.currentId()));
        check("6 已删工程 get/readScene 返回 null",
                store.get(a.id) == null && store.readScene(a.id) == null);
        check("6 已删工程的目录真的没了", !storeDir(root, a.id).exists());
        check("6 list 只剩两个", store.list().size() == 2);
        check("6 再删一次返回 false", !store.delete(a.id));

        // 在 c 目录里塞额外文件/子目录，验证递归删除
        File extraDir = new File(storeDir(root, c.id), "extra");
        extraDir.mkdirs();
        writeText(new File(extraDir, "note.txt"), "extra");
        writeText(new File(storeDir(root, c.id), "tmp.bin"), "12345");
        store.setCurrentId(c.id);
        check("6 删当前工程（带额外文件/子目录）返回 true", store.delete(c.id));
        check("6 当前工程被删后 current 回退到剩余第一个（b）", b.id.equals(store.currentId()));
        check("6 递归删干净（c 目录连同 extra 都没了）", !storeDir(root, c.id).exists());
        check("6 current 指向的 b 还在", store.get(b.id) != null);

        check("6 删最后一个（当前）工程返回 true", store.delete(b.id));
        check("6 全部删完 current 清空", store.currentId() == null);
        check("6 全部删完 list 为空", store.list().isEmpty());
        check("6 current.txt 已清掉", !new File(new File(root, "projects"), "current.txt").exists());
        check("6 删不存在的 id 返回 false", !store.delete("p-missing-0"));
        check("6 delete(null) 返回 false", !store.delete(null));

        // 路径穿越：projects 外的目录不能碰
        File outside = new File(root, "outside");
        outside.mkdirs();
        writeText(new File(outside, "keep.txt"), "keep");
        check("6 delete(../outside) 返回 false", !store.delete("../outside"));
        check("6 projects 外的目录没被删", new File(outside, "keep.txt").isFile());
    }

    /* ------------------------------------------------------------ 第 7 组 */

    private static void testMigrateLegacy() {
        File root = new File(tmpRoot, "g7-files");
        ProjectStore store = new ProjectStore(root);
        File legacyDir = new File(tmpRoot, "g7-legacy-dir");
        legacyDir.mkdirs();
        check("7 legacyFile 是目录 → null", store.migrateLegacy(legacyDir, "x") == null);
        check("7 legacyFile 为 null → null", store.migrateLegacy(null, "x") == null);
        check("7 旧档不存在 → null", store.migrateLegacy(new File(tmpRoot, "g7-missing.json"), "x") == null);
        check("7 没迁移成功不会凭空建工程", store.list().isEmpty());
        check("7 没迁移成功 current 仍为 null", store.currentId() == null);

        String legacyScene = "{\"objects\":[{\"id\":1,\"name\":\"旧场景\"}],\"version\":2}";
        File legacy = new File(tmpRoot, "g7-xyz3d-scene-v2.json");
        writeText(legacy, legacyScene);
        String migrated = store.migrateLegacy(legacy, "默认工程");
        check("7 迁移返回新工程 id", migrated != null && migrated.startsWith("p"));
        check("7 迁移后的工程能读到原场景（UTF-8 往返）", legacyScene.equals(store.readScene(migrated)));
        check("7 迁移的工程名 = 传入名字", migrated != null && "默认工程".equals(store.get(migrated).name));
        check("7 迁移后旧档被删/改名 .migrated",
                !legacy.exists() || new File(legacy.getPath() + ".migrated").exists());
        check("7 迁移后 list 正好 1 个工程", store.list().size() == 1);
        check("7 迁移后 current 指向新工程", migrated != null && migrated.equals(store.currentId()));
        check("7 迁移工程的 objectCount 正确", migrated != null && store.get(migrated).objectCount == 1);

        // 已有工程：不迁移，第二个旧档原样保留
        File legacy2 = new File(tmpRoot, "g7-second-legacy.json");
        writeText(legacy2, "{\"objects\":[]}");
        check("7 已有工程时不迁移（返回 null）", store.migrateLegacy(legacy2, "第二个") == null);
        check("7 已有工程时旧档保留不动", legacy2.isFile());
        check("7 已有工程时工程数不变、current 不变",
                store.list().size() == 1 && migrated.equals(store.currentId()));

        // 迁移时名字也清洗
        ProjectStore store2 = new ProjectStore(new File(tmpRoot, "g7b-files"));
        File legacy3 = new File(tmpRoot, "g7b-legacy.json");
        writeText(legacy3, "{}");
        String id3 = store2.migrateLegacy(legacy3, "  ");
        check("7 迁移名字为空兜底「工程」", id3 != null && "工程".equals(store2.get(id3).name));
    }

    /* ------------------------------------------------------------ 第 8 组 */

    private static void testTexturesAndCleanup() {
        File root = new File(tmpRoot, "g8-files");
        ProjectStore store = new ProjectStore(root);
        String sceneA = "{\"objects\":[{\"id\":1,\"tex\":\"a.png\"},{\"id\":2,\"tex\":\"shared.png\"},{\"id\":3,\"tex\":\"\"}]}";
        String sceneB = "{\"objects\":[{\"id\":4,\"tex\": \"shared.png\"},{\"id\":5,\"tex\":\"sp ace.png\"}],\"anim\":{\"duration\":5}}";
        String sceneC = "{\"objects\":[{\"id\":6}],\"note\":\"no tex here\"}";
        store.create("A", sceneA);
        store.create("B", sceneB);
        store.create("C", sceneC);

        Set<String> refs = store.referencedTextures();
        check("8 跨工程收集贴图引用：3 个（a.png / shared.png / sp ace.png）", refs.size() == 3);
        check("8 引用含 a.png", refs.contains("a.png"));
        check("8 跨工程重复引用 shared.png 去重", refs.contains("shared.png"));
        check("8 冒号后带空格的写法也能认（shared.png）", refs.contains("shared.png"));
        check("8 文件名带空格也能认（sp ace.png）", refs.contains("sp ace.png"));
        check("8 空 tex 值不算引用", !refs.contains(""));
        check("8 没贴图的工程不产生引用", !refs.contains("no tex here"));

        // 转义：JSON 里的 \" 要还原成文件名里的引号
        store.create("E", "{\"tex\":\"q\\\"uote.png\"}");
        Set<String> refs2 = store.referencedTextures();
        check("8 tex 值里的 \\\" 转义能还原", refs2.contains("q\"uote.png"));

        // 坏 JSON / 空 tex：不崩、不算引用
        store.create("坏JSON", "not json { \"tex\": }");
        check("8 坏 JSON 不崩，引用数仍是 4", store.referencedTextures().size() == 4);

        // 清理：先扫引用再删
        File texDir = new File(tmpRoot, "g8-textures");
        texDir.mkdirs();
        makeFile(new File(texDir, "a.png"), 10);
        makeFile(new File(texDir, "shared.png"), 20);
        makeFile(new File(texDir, "sp ace.png"), 5);
        makeFile(new File(texDir, "b.png"), 30);        // 没被任何工程引用
        makeFile(new File(texDir, "unused.bin"), 7);    // 没被引用
        makeFile(new File(texDir, "old.png"), 3);       // 没被引用
        File sub = new File(texDir, "sub");
        sub.mkdirs();
        makeFile(new File(sub, "keep.bin"), 9);         // 子目录里的文件不归 cleanup 管

        long[] r1 = store.cleanupUnreferenced(texDir);
        check("8 cleanup 返回 {释放 40 字节, 删除 3 个}", r1[0] == 40L && r1[1] == 3L);
        check("8 被引用的贴图保留（a / shared / sp ace）",
                new File(texDir, "a.png").isFile()
                        && new File(texDir, "shared.png").isFile()
                        && new File(texDir, "sp ace.png").isFile());
        check("8 未引用的普通文件被删",
                !new File(texDir, "b.png").exists()
                        && !new File(texDir, "unused.bin").exists()
                        && !new File(texDir, "old.png").exists());
        check("8 子目录及其文件不动（只删直接子文件）",
                new File(sub, "keep.bin").isFile() && sub.isDirectory());

        long[] r2 = store.cleanupUnreferenced(texDir);
        check("8 再清一次没有可删的 → {0,0}", r2[0] == 0L && r2[1] == 0L);
        long[] rNo = store.cleanupUnreferenced(new File(tmpRoot, "g8-no-such-dir"));
        check("8 不存在的目录 → {0,0}", rNo[0] == 0L && rNo[1] == 0L);
        long[] rNull = store.cleanupUnreferenced(null);
        check("8 dir=null → {0,0}", rNull[0] == 0L && rNull[1] == 0L);
        long[] rFile = store.cleanupUnreferenced(new File(texDir, "a.png"));
        check("8 dir 传的是普通文件 → {0,0}", rFile[0] == 0L && rFile[1] == 0L && new File(texDir, "a.png").isFile());

        // 没有任何工程时：所有普通文件都算未引用
        File orphanDir = new File(tmpRoot, "g8-orphan");
        orphanDir.mkdirs();
        makeFile(new File(orphanDir, "orphan.png"), 6);
        ProjectStore emptyStore = new ProjectStore(new File(tmpRoot, "g8-empty-root"));
        long[] r3 = emptyStore.cleanupUnreferenced(orphanDir);
        check("8 没有任何工程时全部普通文件都算未引用",
                r3[0] == 6L && r3[1] == 1L && !new File(orphanDir, "orphan.png").exists());
    }

    /* ------------------------------------------------------------ 第 9 组 */

    private static void testTotalBytes() {
        File root = new File(tmpRoot, "g9-files");
        File projects = new File(root, "projects");
        ProjectStore store = new ProjectStore(root);
        check("9 空 root totalBytes=0", store.totalBytes() == 0L);

        String scene = "{\"objects\":[{\"id\":1},{\"id\":2}]}";
        ProjectStore.Project p = store.create("工程", scene);
        long afterCreate = recursiveBytes(projects);
        check("9 create 后 totalBytes = 手工递归统计", store.totalBytes() == afterCreate);
        check("9 totalBytes 覆盖 scene + name.txt",
                store.totalBytes() >= scene.getBytes(UTF8).length + "工程".getBytes(UTF8).length);

        store.setCurrentId(p.id);
        long afterCurrent = recursiveBytes(projects);
        check("9 setCurrentId 后 totalBytes = 手工递归统计（含 current.txt）",
                store.totalBytes() == afterCurrent && afterCurrent > afterCreate);

        File nested = new File(storeDir(root, p.id), "nested");
        nested.mkdirs();
        makeFile(new File(nested, "extra.bin"), 123);
        check("9 工程目录深处多一个文件后 totalBytes 跟着涨（+123）",
                store.totalBytes() == afterCurrent + 123L
                        && store.totalBytes() == recursiveBytes(projects));

        check("9 删掉工程后 totalBytes 回到 0", store.delete(p.id) && store.totalBytes() == 0L);
    }

    /* ------------------------------------------------------------ 临时目录 */

    /**
     * 找一个可写的临时目录：先 TMPDIR（Android 上 java.io.tmpdir 常不可写），
     * 再 java.io.tmpdir；都不行返回 null（调用方打印 SKIP 并正常退出）。
     */
    private static File makeTempDir() {
        String[] candidates = new String[] { System.getenv("TMPDIR"), System.getProperty("java.io.tmpdir") };
        for (int i = 0; i < candidates.length; i++) {
            String base = candidates[i];
            if (base == null || base.length() == 0) continue;
            File dir = new File(base);
            if (!dir.isDirectory()) continue;
            for (int attempt = 0; attempt < 5; attempt++) {
                File candidate = new File(dir, "x3d-projtest-" + System.nanoTime() + "-" + attempt);
                if (!candidate.mkdirs()) continue;
                // 探针：真的能写才算可写（mkdirs 成功不代表后续写文件一定行）
                File probe = new File(candidate, "probe.tmp");
                FileOutputStream out = null;
                try {
                    out = new FileOutputStream(probe);
                    out.write(1);
                    out.close();
                    out = null;
                    probe.delete();
                    return candidate;
                } catch (IOException e) {
                    // 换一个候选目录
                } finally {
                    if (out != null) {
                        try {
                            out.close();
                        } catch (IOException ignored) {
                            // 忽略
                        }
                    }
                }
                deleteRecursive(candidate);
            }
        }
        return null;
    }

    /* ------------------------------------------------------------ 小工具 */

    private static File storeDir(File root, String id) {
        return new File(new File(root, "projects"), id);
    }

    private static File sceneFile(File root, String id) {
        return new File(storeDir(root, id), "scene.json");
    }

    private static void setSceneMtime(File root, String id, long time) {
        File f = sceneFile(root, id);
        f.setLastModified(time);
    }

    private static boolean sameProject(ProjectStore.Project a, ProjectStore.Project b) {
        if (a == null || b == null) return false;
        return a.id.equals(b.id) && a.name.equals(b.name) && a.updatedAt == b.updatedAt
                && a.bytes == b.bytes && a.objectCount == b.objectCount;
    }

    private static boolean containsId(List<ProjectStore.Project> list, String id) {
        for (int i = 0; i < list.size(); i++) {
            if (id.equals(list.get(i).id)) return true;
        }
        return false;
    }

    private static boolean allUpdatedAtPositive(List<ProjectStore.Project> list) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).updatedAt <= 0L) return false;
        }
        return true;
    }

    private static String readText(File file) {
        if (file == null || !file.isFile()) return null;
        FileInputStream in = null;
        try {
            in = new FileInputStream(file);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), UTF8);
        } catch (IOException e) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                    // 忽略
                }
            }
        }
    }

    private static void writeText(File file, String text) {
        FileOutputStream out = null;
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.isDirectory()) parent.mkdirs();
            out = new FileOutputStream(file);
            out.write(text.getBytes(UTF8));
            out.close();
            out = null;
        } catch (IOException e) {
            throw new RuntimeException("测试写文件失败: " + file, e);
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (IOException ignored) {
                    // 忽略
                }
            }
        }
    }

    /** 造一个固定字节数的普通文件（内容为重复的 'a'） */
    private static void makeFile(File file, int size) {
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(file);
            byte[] data = new byte[size];
            for (int i = 0; i < size; i++) data[i] = 'a';
            out.write(data);
            out.close();
            out = null;
        } catch (IOException e) {
            throw new RuntimeException("测试造文件失败: " + file, e);
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (IOException ignored) {
                    // 忽略
                }
            }
        }
    }

    private static long recursiveBytes(File target) {
        if (target == null) return 0L;
        if (target.isFile()) return target.length();
        if (!target.isDirectory()) return 0L;
        File[] children = target.listFiles();
        if (children == null) return 0L;
        long sum = 0L;
        for (int i = 0; i < children.length; i++) sum += recursiveBytes(children[i]);
        return sum;
    }

    private static boolean deleteRecursive(File target) {
        if (target == null || !target.exists()) return true;
        if (target.isDirectory()) {
            File[] children = target.listFiles();
            if (children != null) {
                for (int i = 0; i < children.length; i++) deleteRecursive(children[i]);
            }
        }
        return target.delete();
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
