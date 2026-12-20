package cn.cyps.xyz3d.io;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 多工程存储：一个工程 = projects/<id>/{scene.json, name.txt}，当前工程 id 存在 projects/current.txt。
 *
 * 为什么放在 io 包：只用纯 java.io 实现，不 import android、不依赖 org.json，
 * 所以能在桌面 JVM 上跑 tools/ProjectStoreTest.java。scene JSON 当"不透明字符串"处理，
 * 只有两处做极轻的文本扫描：数物体个数（"id": 出现次数）和收集贴图文件名（"tex" 的值）。
 *
 * 目录布局（rootDir 就是 App 的 filesDir）：
 *   projects/current.txt          当前工程 id（纯文本，-1 行）
 *   projects/<id>/scene.json      场景内容（UTF-8）
 *   projects/<id>/name.txt        工程名（UTF-8，纯文本）
 *
 * 所有公开方法对坏输入（null、不存在的 id、../x 这类路径穿越 id）都不抛异常：
 * id 只允许字母/数字/下划线/连字符，校验不过一律当"不存在"；磁盘读写失败都降级成
 * null / false / 空结果，由界面层决定怎么提示。
 */
public final class ProjectStore {

    /** 工程描述（list/get 每次新建的快照；字段按契约公开） */
    public static final class Project {
        public String id;
        public String name;
        public long updatedAt;   // 毫秒时间戳：scene.json 的 mtime，没有 scene.json 时用目录 mtime
        public long bytes;       // scene.json 字节数（读不到时为 0）
        public int objectCount;  // scene.json 里 "id": 的出现次数（每个物体一个）
    }

    private static final String DIR_PROJECTS = "projects";
    private static final String FILE_SCENE = "scene.json";
    private static final String FILE_NAME = "name.txt";
    private static final String FILE_CURRENT = "current.txt";

    /** 工程名为空时的兜底 */
    private static final String DEFAULT_NAME = "工程";
    /** 工程名最长 40 个字（按 Unicode 码点算，不劈开 emoji 这类代理对） */
    private static final int MAX_NAME_LENGTH = 40;
    /** id 长度上限：正常 id 是 p+13 位时间戳+"-"+序号，远小于它 */
    private static final int MAX_ID_LENGTH = 80;
    private static final String ID_PREFIX = "p";

    /**
     * create/duplicate 生成新 id 时串行化：同一毫秒连续 create 时，
     * "检查目录不存在 → mkdirs" 两步之间不能被另一个线程插进来。
     */
    private static final Object CREATE_LOCK = new Object();

    private final File rootDir;

    public ProjectStore(File rootDir) {
        // rootDir 为 null 也不抛：所有方法按"没有存储"降级
        this.rootDir = rootDir;
    }

    /* ---------------------------------------------------------------- 查询 */

    /**
     * 列出所有工程，按 updatedAt 降序（最新改动的排前面）。
     * 坏目录跳过：不是目录的条目、名字不合 id 规则的目录、读的过程中出异常的目录都不影响其它工程。
     */
    public List<Project> list() {
        List<Project> out = new ArrayList<Project>();
        File base = projectsDir();
        if (base == null || !base.isDirectory()) return out;
        File[] children;
        try {
            children = base.listFiles();
        } catch (Throwable t) {
            return out;   // 列目录失败（权限/ROM 问题）就当没有工程，别把界面弄崩
        }
        if (children == null) return out;
        for (int i = 0; i < children.length; i++) {
            File dir = children[i];
            String id = dir.getName();
            if (!isSafeId(id)) continue;   // 名字带空格/点/斜杠的目录不是工程，跳过
            if (!dir.isDirectory()) continue;
            Project p = readProject(dir, id);
            if (p != null) out.add(p);
        }
        Collections.sort(out, new Comparator<Project>() {
            @Override
            public int compare(Project a, Project b) {
                if (a.updatedAt != b.updatedAt) return a.updatedAt > b.updatedAt ? -1 : 1;
                // 同一毫秒（或时钟回拨）时按 id 倒序：后建的排前面，保证排序结果稳定
                return b.id.compareTo(a.id);
            }
        });
        return out;
    }

    /** 当前工程 id；没有 current.txt、内容不合 id 规则、或指向的目录已不存在时返回 null */
    public String currentId() {
        File base = projectsDir();
        if (base == null) return null;
        String id = readText(new File(base, FILE_CURRENT));
        if (id == null) return null;
        id = id.trim();
        if (!isSafeId(id)) return null;
        if (!new File(base, id).isDirectory()) return null;   // 失效：工程目录已经不在了
        return id;
    }

    /**
     * 设置当前工程 id。null = 清空当前工程（删掉 current.txt）；
     * 不合 id 规则的输入忽略（不写 current.txt，挡掉路径穿越）。
     * 合法但暂时不存在的 id 允许写入，之后 currentId() 会按"失效"返回 null。
     */
    public void setCurrentId(String id) {
        File base = projectsDir();
        if (base == null) return;
        if (id == null) {
            try {
                new File(base, FILE_CURRENT).delete();
            } catch (Throwable ignored) {
                // 删不掉也只是 currentId 之后返回失效/null，不影响使用
            }
            return;
        }
        if (!isSafeId(id)) return;
        if (!base.isDirectory() && !base.mkdirs()) return;
        writeText(new File(base, FILE_CURRENT), id);
    }

    /** 取单个工程；id 非法或目录不存在返回 null */
    public Project get(String id) {
        File dir = projectDir(id);
        if (dir == null || !dir.isDirectory()) return null;
        return readProject(dir, id);
    }

    /* ---------------------------------------------------------------- 增删改 */

    /**
     * 新建工程：清洗名字、生成不撞车的 id、落盘 scene.json 与 name.txt。
     * sceneJson 为 null 时写空场景（不抛异常）；任何写盘失败返回 null 并清掉半成品目录。
     */
    public Project create(String name, String sceneJson) {
        File base = projectsDir();
        if (base == null) return null;
        String cleaned = cleanName(name);
        String scene = sceneJson == null ? "" : sceneJson;
        synchronized (CREATE_LOCK) {
            if (!base.isDirectory() && !base.mkdirs()) return null;
            for (int attempt = 0; attempt < 1000; attempt++) {
                String id = nextId(base);
                File dir = new File(base, id);
                if (!dir.mkdirs()) continue;   // 已被占用（或建不出来）→ 换下一个序号
                boolean ok = writeText(new File(dir, FILE_NAME), cleaned);
                ok = writeText(new File(dir, FILE_SCENE), scene) && ok;
                if (!ok) {
                    deleteRecursive(dir);   // 别留半个工程在列表里
                    return null;
                }
                return readProject(dir, id);
            }
            return null;
        }
    }

    /** 改名：名字按同一套规则清洗；工程不存在或写盘失败返回 false */
    public boolean rename(String id, String name) {
        File dir = projectDir(id);
        if (dir == null || !dir.isDirectory()) return false;
        return writeText(new File(dir, FILE_NAME), cleanName(name));
    }

    /**
     * 复制工程：新 id、新目录，只复制 scene.json，名字用 newName（同样清洗）。
     * 源不存在（或 id 非法）返回 null；修改副本的 scene 不影响原工程。
     */
    public Project duplicate(String id, String newName) {
        File base = projectsDir();
        File src = projectDir(id);
        if (base == null || src == null || !src.isDirectory()) return null;
        String cleaned = cleanName(newName);
        File sceneSrc = new File(src, FILE_SCENE);
        synchronized (CREATE_LOCK) {
            if (!base.isDirectory() && !base.mkdirs()) return null;
            for (int attempt = 0; attempt < 1000; attempt++) {
                String newId = nextId(base);
                File dir = new File(base, newId);
                if (!dir.mkdirs()) continue;
                boolean ok = writeText(new File(dir, FILE_NAME), cleaned);
                if (sceneSrc.isFile()) {
                    ok = copyFile(sceneSrc, new File(dir, FILE_SCENE)) && ok;
                }
                if (!ok) {
                    deleteRecursive(dir);
                    return null;
                }
                return readProject(dir, newId);
            }
            return null;
        }
    }

    /**
     * 删除工程（递归删目录）。删的正好是当前工程时，把 current 指向剩余工程里
     * 最新改动的那个（list() 的第一个）；一个都不剩就清空 current。
     * 删除失败（文件被占用等）返回 false，并且不动 current。
     */
    public boolean delete(String id) {
        File dir = projectDir(id);
        if (dir == null || !dir.isDirectory()) return false;
        boolean wasCurrent = id.equals(currentId());
        boolean ok = deleteRecursive(dir);
        if (!ok || dir.exists()) return false;
        if (wasCurrent) {
            List<Project> rest = list();
            if (rest.isEmpty()) setCurrentId(null);
            else setCurrentId(rest.get(0).id);
        }
        return true;
    }

    /* ---------------------------------------------------------------- 场景读写 */

    /** 读 scene.json（UTF-8）；工程不存在或读失败返回 null */
    public String readScene(String id) {
        File dir = projectDir(id);
        if (dir == null || !dir.isDirectory()) return null;
        return readText(new File(dir, FILE_SCENE));
    }

    /**
     * 写 scene.json（UTF-8，覆盖）。工程不存在 / sceneJson 为 null / 写盘失败返回 false。
     * 成功后显式刷新 mtime：有的文件系统只精确到秒，连续两次写入看不出变化，列表排序就错了。
     */
    public boolean writeScene(String id, String sceneJson) {
        File dir = projectDir(id);
        if (dir == null || !dir.isDirectory() || sceneJson == null) return false;
        File sceneFile = new File(dir, FILE_SCENE);
        if (!writeText(sceneFile, sceneJson)) return false;
        try {
            sceneFile.setLastModified(System.currentTimeMillis());
        } catch (Throwable ignored) {
            // 刷不了 mtime 也不影响内容已写入
        }
        return true;
    }

    /**
     * 旧单场景存档迁移：legacyFile 存在、当前没有任何工程时，建一个名为 name 的工程写入其内容。
     * 成功返回新工程 id，并把 legacyFile 删掉（删不掉就改名 .migrated；再不行留着，
     * 反正有工程后不会重复迁移）；不满足条件或失败返回 null，绝不动旧文件。
     * 迁移出来的工程同时设为当前工程（老用户升级后直接看到原来的场景）。
     */
    public String migrateLegacy(File legacyFile, String name) {
        if (legacyFile == null || !legacyFile.isFile()) return null;
        if (!list().isEmpty()) return null;            // 已经有工程：不迁移，旧文件不动
        String content = readText(legacyFile);
        if (content == null) return null;              // 读不出旧场景：别删用户数据
        Project created = create(name, content);
        if (created == null) return null;
        // 内容已经安全落进工程目录，才处理旧文件
        boolean removed = false;
        try {
            removed = legacyFile.delete();
        } catch (Throwable ignored) {
            removed = false;
        }
        if (!removed) {
            try {
                File backup = new File(legacyFile.getPath() + ".migrated");
                if (backup.exists()) backup.delete();
                legacyFile.renameTo(backup);
            } catch (Throwable ignored) {
                // 保留旧文件也无害：有工程后 migrateLegacy 直接返回 null，不会再迁移一次
            }
        }
        setCurrentId(created.id);
        return created.id;
    }

    /* ---------------------------------------------------------------- 贴图引用 / 清理 */

    /**
     * 扫描所有工程 scene.json 里 "tex":"文件名" 的引用，返回去重后的文件名集合。
     * scene JSON 当不透明字符串：只找 "tex" 键，再解析它后面的 JSON 字符串值
     * （冒号两边有无空格、常见转义都能认）；解析不出来的片段直接跳过。
     */
    public Set<String> referencedTextures() {
        Set<String> out = new HashSet<String>();
        File base = projectsDir();
        if (base == null || !base.isDirectory()) return out;
        File[] children;
        try {
            children = base.listFiles();
        } catch (Throwable t) {
            return out;
        }
        if (children == null) return out;
        for (int i = 0; i < children.length; i++) {
            File dir = children[i];
            if (!isSafeId(dir.getName()) || !dir.isDirectory()) continue;
            String scene = readText(new File(dir, FILE_SCENE));
            if (scene == null) continue;
            collectTexNames(scene, out);
        }
        return out;
    }

    /**
     * 清理 dir 下没有被任何工程引用的普通文件，返回 {释放字节数, 删除文件数}。
     * 先扫完全部引用再动手删（不能边扫边删，否则先删的可能是后面工程还要用的图）。
     * 只删 dir 的直接子文件，不递归、不碰子目录；dir 不存在/不是目录/为 null 返回 {0,0}。
     */
    public long[] cleanupUnreferenced(File dir) {
        long[] none = new long[] { 0L, 0L };
        if (dir == null || !dir.isDirectory()) return none;
        Set<String> refs = referencedTextures();   // 先扫引用
        File[] files;
        try {
            files = dir.listFiles();
        } catch (Throwable t) {
            return none;
        }
        if (files == null) return none;
        long freed = 0L;
        long count = 0L;
        for (int i = 0; i < files.length; i++) {
            File f = files[i];
            if (!f.isFile()) continue;               // 只删普通文件
            if (refs.contains(f.getName())) continue; // 还有工程在用，留着
            long size = f.length();
            boolean deleted = false;
            try {
                deleted = f.delete();
            } catch (Throwable ignored) {
                deleted = false;
            }
            if (deleted) {
                freed += size;
                count++;
            }
        }
        return new long[] { freed, count };
    }

    /** projects 目录下所有文件的总字节数（递归；含 current.txt 等目录级文件）；目录不存在返回 0 */
    public long totalBytes() {
        File base = projectsDir();
        if (base == null) return 0L;
        return recursiveBytes(base);
    }

    /* ---------------------------------------------------------------- 内部工具 */

    private File projectsDir() {
        return rootDir == null ? null : new File(rootDir, DIR_PROJECTS);
    }

    /** 合法 id 对应的目录路径；id 不合法返回 null（不碰文件系统） */
    private File projectDir(String id) {
        File base = projectsDir();
        if (base == null || !isSafeId(id)) return null;
        return new File(base, id);
    }

    /**
     * id 只允许字母/数字/下划线/连字符：挡掉空串、"."、".."、"../x"、"a/b" 和绝对路径。
     * 生成的 id 是 p + 时间戳 + "-" + 序号，天然满足。
     */
    private static boolean isSafeId(String id) {
        if (id == null) return false;
        int n = id.length();
        if (n == 0 || n > MAX_ID_LENGTH) return false;
        for (int i = 0; i < n; i++) {
            char c = id.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-';
            if (!ok) return false;
        }
        return true;
    }

    /** 生成不撞车的工程 id：p + 毫秒时间戳 + "-" + 序号；目录已存在就换下一个序号 */
    private static String nextId(File base) {
        long now = System.currentTimeMillis();
        for (int seq = 0; seq < 10000; seq++) {
            String id = ID_PREFIX + now + "-" + seq;
            if (!new File(base, id).exists()) return id;
        }
        // 理论上到不了：同一毫秒内 10000 次 create。用纳秒兜底保证不撞
        return ID_PREFIX + now + "-" + System.nanoTime();
    }

    /**
     * 清洗工程名：去换行（\r、\n）、去首尾空白、空则「工程」、最长 40 个字。
     * 截断按 Unicode 码点做，不会把 emoji 之类的代理对劈成半个字符。
     */
    private static String cleanName(String raw) {
        String text = raw == null ? "" : raw;
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\r' || c == '\n') continue;
            sb.append(c);
        }
        String cleaned = sb.toString().trim();
        int codePoints = cleaned.codePointCount(0, cleaned.length());
        if (codePoints > MAX_NAME_LENGTH) {
            int end = cleaned.offsetByCodePoints(0, MAX_NAME_LENGTH);
            cleaned = cleaned.substring(0, end).trim();
        }
        if (cleaned.length() == 0) return DEFAULT_NAME;
        return cleaned;
    }

    /** 把工程目录读成 Project；name.txt 缺失/为空回退 id，scene.json 读失败给 0 但工程照常返回 */
    private Project readProject(File dir, String id) {
        try {
            Project p = new Project();
            p.id = id;
            String name = readText(new File(dir, FILE_NAME));
            if (name == null) name = "";
            name = name.trim();
            p.name = name.length() == 0 ? id : name;
            File scene = new File(dir, FILE_SCENE);
            if (scene.isFile()) {
                p.updatedAt = scene.lastModified();
                String text = readText(scene);
                if (text != null) {
                    p.bytes = scene.length();
                    p.objectCount = countObjects(text);
                } else {
                    p.bytes = 0;
                    p.objectCount = 0;
                }
            } else {
                p.updatedAt = dir.lastModified();
            }
            if (p.updatedAt <= 0L) p.updatedAt = dir.lastModified();
            return p;
        } catch (Throwable t) {
            return null;   // 读这个目录时出意外（权限等）：当坏目录跳过
        }
    }

    /** 数 scene.json 里 "id": 的出现次数（每个物体一个）。scene 当不透明字符串，只做这个计数 */
    private static int countObjects(String sceneJson) {
        if (sceneJson == null) return 0;
        int count = 0;
        int from = 0;
        while (true) {
            int at = sceneJson.indexOf("\"id\":", from);
            if (at < 0) break;
            count++;
            from = at + 5;
        }
        return count;
    }

    /**
     * 从一段 scene JSON 里收集 "tex":"文件名" 的值。找 "tex" 键 → 冒号 → JSON 字符串值，
     * 支持冒号两边有空白和常见转义（引号、反斜杠、斜杠，以及 u 开头的四位十六进制转义）。
     */
    private static void collectTexNames(String json, Set<String> out) {
        int from = 0;
        while (true) {
            int at = json.indexOf("\"tex\"", from);
            if (at < 0) break;
            from = at + 5;
            int i = at + 5;
            while (i < json.length() && isJsonSpace(json.charAt(i))) i++;
            if (i >= json.length() || json.charAt(i) != ':') continue;
            i++;
            while (i < json.length() && isJsonSpace(json.charAt(i))) i++;
            if (i >= json.length() || json.charAt(i) != '"') continue;
            i++;
            StringBuilder sb = new StringBuilder();
            boolean closed = false;
            while (i < json.length()) {
                char c = json.charAt(i++);
                if (c == '"') {
                    closed = true;
                    break;
                }
                if (c != '\\') {
                    sb.append(c);
                    continue;
                }
                if (i >= json.length()) break;
                char esc = json.charAt(i++);
                if (esc == '"') sb.append('"');
                else if (esc == '\\') sb.append('\\');
                else if (esc == '/') sb.append('/');
                else if (esc == 'b') sb.append('\b');
                else if (esc == 'f') sb.append('\f');
                else if (esc == 'n') sb.append('\n');
                else if (esc == 'r') sb.append('\r');
                else if (esc == 't') sb.append('\t');
                else if (esc == 'u' && i + 4 <= json.length()) {
                    int value = 0;
                    boolean ok = true;
                    for (int k = 0; k < 4; k++) {
                        int digit = hexValue(json.charAt(i + k));
                        if (digit < 0) {
                            ok = false;
                            break;
                        }
                        value = (value << 4) | digit;
                    }
                    if (ok) {
                        sb.append((char) value);
                        i += 4;
                    } else {
                        sb.append(esc);
                    }
                } else {
                    sb.append(esc);
                }
            }
            if (closed) {
                from = i;
                if (sb.length() > 0) out.add(sb.toString());
            }
        }
    }

    private static boolean isJsonSpace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }

    private static int hexValue(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }

    /* ---------------------------------------------------------------- IO 小工具 */

    /** 读 UTF-8 文本；文件不存在/不是普通文件/读失败返回 null */
    private static String readText(File file) {
        if (file == null || !file.isFile()) return null;
        FileInputStream in = null;
        try {
            in = new FileInputStream(file);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                    // 读已经结束，关不掉无所谓
                }
            }
        }
    }

    /** 写 UTF-8 文本（覆盖）；父目录不存在先建。失败返回 false */
    private static boolean writeText(File file, String text) {
        if (file == null || text == null) return false;
        FileOutputStream out = null;
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) return false;
            out = new FileOutputStream(file);
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.flush();
            return true;
        } catch (IOException e) {
            return false;
        } catch (Throwable t) {
            return false;
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (IOException ignored) {
                    // 写已经结束，关不掉无所谓
                }
            }
        }
    }

    /** 复制普通文件（按字节，scene.json 原样复制）；失败返回 false */
    private static boolean copyFile(File from, File to) {
        if (from == null || to == null || !from.isFile()) return false;
        FileInputStream in = null;
        FileOutputStream out = null;
        try {
            in = new FileInputStream(from);
            out = new FileOutputStream(to);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
            return true;
        } catch (IOException e) {
            return false;
        } catch (Throwable t) {
            return false;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                    // 忽略
                }
            }
            if (out != null) {
                try {
                    out.close();
                } catch (IOException ignored) {
                    // 忽略
                }
            }
        }
    }

    /** 递归删目录/文件；不存在算成功，任何一步删不掉返回 false */
    private static boolean deleteRecursive(File target) {
        if (target == null) return false;
        if (!target.exists()) return true;
        try {
            if (target.isDirectory()) {
                File[] children = target.listFiles();
                if (children == null) return false;
                for (int i = 0; i < children.length; i++) {
                    if (!deleteRecursive(children[i])) return false;
                }
            }
            return target.delete();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 递归累加目录下所有普通文件的长度；读不了的条目按 0 算 */
    private static long recursiveBytes(File target) {
        if (target == null) return 0L;
        try {
            if (target.isFile()) return target.length();
            if (!target.isDirectory()) return 0L;
            File[] children = target.listFiles();
            if (children == null) return 0L;
            long sum = 0L;
            for (int i = 0; i < children.length; i++) sum += recursiveBytes(children[i]);
            return sum;
        } catch (Throwable t) {
            return 0L;
        }
    }
}
