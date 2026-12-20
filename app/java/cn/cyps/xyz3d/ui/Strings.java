package cn.cyps.xyz3d.ui;

import java.util.Arrays;
import java.util.HashMap;

/**
 * 中英文案表：界面上的所有可见文字都从这里取。
 *
 * 为什么单独做一个纯 Java 类：
 *  - 不 import android，所以能用桌面 JVM 跑 tools/StringsTest.java，核对两套表的
 *    key 是否一致、英文里有没有漏翻的中文；
 *  - 文案集中在一个文件里，以后加语言（或者交给翻译）只改这里，不用翻遍各个界面；
 *  - 界面文件只替换成 Strings.get("xxx")，布局和逻辑一行不改。
 *
 * key 用点号分段：editor.shape、toast.select_object、status.lock_axis …
 * 带 %d / %s 的是模板，用 Strings.format(key, 参数…) 代入；
 * 不存在的 key 返回 key 本身（方便边写边补，也让漏配的 key 在界面上直接暴露）。
 */
public final class Strings {

    /** 中文（默认语言） */
    public static final int ZH = 0;
    /** 英文 */
    public static final int EN = 1;

    private static int lang = ZH;

    private static final HashMap<String, String> ZH_TABLE = new HashMap<String, String>();
    private static final HashMap<String, String> EN_TABLE = new HashMap<String, String>();

    private Strings() {}

    /**
     * 同时往两套表里塞同一个 key 的中英文，key 集合天然一致。
     * 英文值不允许出现中文，有测试兜着。
     */
    private static void add(String key, String zh, String en) {
        ZH_TABLE.put(key, zh);
        EN_TABLE.put(key, en);
    }

    /** 切换语言；传入非法值一律退回中文 */
    public static void setLang(int l) {
        lang = (l == EN) ? EN : ZH;
    }

    public static int lang() {
        return lang;
    }

    public static boolean isEn() {
        return lang == EN;
    }

    /**
     * 取当前语言的文案。key 不存在时返回 key 本身。
     * 故意不返回 null：界面层把 null 塞进 TextView 会直接崩。
     */
    public static String get(String key) {
        if (key == null) return "";
        String value = table().get(key);
        return value == null ? key : value;
    }

    /**
     * 取带占位符的文案并代入参数（语法和 String.format 一样，模板里写 %d / %s）。
     * 参数个数和占位符对不上时返回未格式化的模板，不让一个文案问题把界面搞崩。
     */
    public static String format(String key, Object... args) {
        String template = get(key);
        if (args == null || args.length == 0) return template;
        try {
            return String.format(template, args);
        } catch (RuntimeException e) {
            return template;
        }
    }

    /** 当前语言表的全部 key（按字母序）。测试用，也方便排查漏配。 */
    public static String[] keys() {
        HashMap<String, String> table = table();
        String[] out = new String[table.size()];
        table.keySet().toArray(out);
        Arrays.sort(out);
        return out;
    }

    private static HashMap<String, String> table() {
        return lang == EN ? EN_TABLE : ZH_TABLE;
    }

    static {
        /* ---------------------------------------------------------- 应用 / 启动 */

        add("app.title", "XYZ 3D ENGINE", "XYZ 3D ENGINE");
        add("app.version", "v%s", "v%s");
        add("app.brand", "CY-PS.CN × BETA", "CY-PS.CN × BETA");

        /* ---------------------------------------------------------- 语言切换 / 顶栏 overflow */

        // 语言按钮固定显示 "EN / 中文"：两种语言下都能一眼看出可以切换；
        // "中文" 保留原文（语言名用自身文字显示），所以 lang.* 豁免"英文表不含中文"的断言。
        add("lang.toggle", "EN / 中文", "EN / 中文");
        add("lang.item_to_en", "English", "English");
        add("lang.item_to_zh", "中文", "中文");
        add("menu.more", "⋯", "⋯");
        add("menu.title", "菜单", "Menu");

        /* ---------------------------------------------------------- 演示页 */

        add("demo.hint", "单指旋转 · 双指缩放", "Drag to rotate · Pinch to zoom");
        add("demo.editor", "编辑器", "Editor");
        add("demo.fps_idle", "— FPS", "— FPS");
        add("demo.fps_value", "%d FPS", "%d FPS");
        add("demo.fps_error", "ERR", "ERR");
        add("demo.auto_rotate", "自动旋转", "Auto Rotate");
        add("demo.grid", "网格", "Grid");
        add("demo.reset_view", "重置视角", "Reset View");
        add("demo.share", "分享", "Share");

        /* ---------------------------------------------------------- 编辑器顶栏：对象模式 */

        add("editor.back_demo", "← 演示", "← Demo");
        add("editor.back_object", "← 对象", "← Object");
        add("editor.shape", "+形状", "+Shape");
        add("editor.examples", "示例", "Examples");
        add("editor.import", "导入", "Import");
        add("editor.model", "建模", "Model");
        add("editor.duplicate", "复制", "Duplicate");
        add("editor.delete", "删除", "Delete");
        add("editor.save", "保存", "Save");
        add("editor.export", "导出", "Export");
        add("editor.reset", "重置", "Reset");

        /* ---------------------------------------------------------- 编辑器顶栏：建模模式 */

        add("editor.face", "面", "Face");
        add("editor.vertex", "点", "Vert");
        add("editor.edge", "边", "Edge");
        add("editor.edge_loop", "边环", "Loop");
        add("editor.extrude", "挤出", "Extrude");
        add("editor.delete_face", "删面", "Del Face");
        add("editor.subdivide", "细分", "Subdivide");
        add("editor.weld", "焊接", "Weld");
        add("editor.undo", "撤销", "Undo");
        add("editor.redo", "重做", "Redo");
        add("editor.history", "历史", "History");

        /* ---------------------------------------------------------- 形状 */

        add("shape.cube", "方块", "Cube");
        add("shape.sphere", "球", "Sphere");
        add("shape.plane", "平面", "Plane");
        add("shape.cylinder", "圆柱", "Cylinder");
        add("shape.cone", "圆锥", "Cone");
        add("shape.torus", "圆环", "Torus");
        add("shape.pyramid", "四棱锥", "Pyramid");
        add("shape.prism", "六棱柱", "Hex Prism");
        add("shape.capsule", "胶囊", "Capsule");
        add("shape.lathe", "旋转体（画一条截面）", "Lathe (draw a profile)");
        add("shape.polygon", "多边形挤出（画任意轮廓）", "Polygon Extrude (draw any outline)");

        /* ---------------------------------------------------------- 示例 */

        add("example.stairs", "台阶", "Stairs");
        add("example.l_extrude", "L 形挤出", "L Extrude");
        add("example.vase", "花瓶", "Vase");
        add("example.anim", "动画示例（会转的方块）", "Animated Demo (spinning cube)");
        add("example.rig", "骨架示例（会扭的胶囊）", "Skeleton Demo (wobbling capsule)");
        add("example.fallback", "示例", "Example");

        /* ---------------------------------------------------------- 物体类型 / 材质名 */

        add("object.custom", "模型", "Model");
        add("object.default", "物体", "Object");
        add("material.plain", "素色", "Solid");
        add("material.checker", "棋盘", "Checker");
        add("material.stripe", "条纹", "Stripes");
        add("material.noise", "噪点", "Noise");

        /* ---------------------------------------------------------- 场景默认名字 */

        add("scene.ground", "地面", "Ground");
        add("scene.vase", "花瓶", "Vase");
        add("scene.vase_lathe", "花瓶（旋转体）", "Vase (lathe)");
        add("scene.model_name", "模型-%d", "Model-%d");
        add("scene.copy_name", "%s-副本", "%s-copy");
        add("scene.empty_hint", "场景是空的，点上面 + 添加", "Scene is empty. Tap + above to add");

        /* ---------------------------------------------------------- 属性面板 */

        add("inspector.no_selection", "没选中物体", "No object selected");
        add("inspector.position", "位置", "Pos");
        add("inspector.scale", "缩放", "Scale");
        add("inspector.color", "颜色", "Color");
        add("inspector.material", "材质", "Material");
        add("inspector.mesh_info", "网格 %d 顶点 / %d 面", "Mesh: %d verts / %d faces");
        add("inspector.modeling", " · 正在建模", " · modeling");

        /* ---------------------------------------------------------- 状态栏 */

        add("status.scene", "场景 %d 个物体 · %d 个三角面", "Scene: %d objects · %d tris");
        add("status.selected", " · 选中 %s", " · Selected %s");
        add("status.object_hint", " · 拖手柄/拖物体移动，空白处转视角 · 点「建模」改形状",
                " · Drag gizmo/object to move; drag empty space to orbit · Tap Model to edit shape");
        add("status.mode_face", " · 面模式", " · Face mode");
        add("status.mode_edge", " · 边模式", " · Edge mode");
        add("status.mode_vertex", " · 点模式", " · Vertex mode");
        add("status.lock_axis", " · 锁%s", " · Lock %s");
        add("status.face_normal", " · 面法线 %s,%s,%s", " · Face normal %s,%s,%s");
        add("status.face_drag", " · 拖动推拉，「挤出」长体积",
                " · Drag to push/pull; Extrude adds volume");
        add("status.face_hint", " · 点一个面选中；「挤出」加体积；空白处转视角",
                " · Tap a face to select; Extrude adds volume; drag empty space to orbit");
        add("status.edge_drag", " · 拖动移动这条边的两个端点；X/Y/Z 锁轴",
                " · Drag to move both endpoints of this edge; X/Y/Z locks axis");
        add("status.edge_hint", " · 点一条边选中，拖动改形状；「删面」可以做开口",
                " · Tap an edge to select, drag to reshape; Del Face opens a hole");
        add("status.vertex_pos", " · 顶点 %s,%s,%s", " · Vertex %s,%s,%s");
        add("status.vertex_drag", " · 拖动移动；X/Y/Z 锁轴", " · Drag to move; X/Y/Z locks axis");
        add("status.vertex_hint", " · 点一个顶点选中，拖动改形状；X/Y/Z 锁轴",
                " · Tap a vertex to select, drag to reshape; X/Y/Z locks axis");
        add("status.importing", "正在导入 %s …", "Importing %s …");
        add("status.gl_error", "GL 错误：%s", "GL error: %s");

        /* ---------------------------------------------------------- 对话框 */

        add("dialog.ok", "确定", "OK");
        add("dialog.cancel", "取消", "Cancel");
        add("dialog.close", "关闭", "Close");
        add("dialog.add_shape_title", "加一个形状", "Add Shape");
        add("dialog.examples_title", "加载示例", "Load Example");
        add("dialog.export_title", "导出什么", "Export What?");
        add("dialog.export_options_title", "导出动画参数", "Animation Export Options");
        add("dialog.export_png_options_title", "导出当前帧 PNG", "Export Frame PNG");
        add("dialog.history_title", "改动历史 %s", "Change History %s");
        add("dialog.history_redo_mark", "（有可重做的步骤）", " (redo available)");
        add("dialog.history_latest", "（最近）", " (latest)");
        add("dialog.history_undo_step", "撤销一步", "Undo One");
        add("dialog.history_redo_step", "重做一步", "Redo One");

        /* ---------------------------------------------------------- 导出菜单 */

        add("export.scene_json", "场景存档 JSON", "Scene JSON");
        add("export.model_obj", "模型 OBJ（通用 3D 格式）", "Model OBJ (generic 3D)");
        add("export.model_glb", "模型 GLB（glTF 2.0）", "Model GLB (glTF 2.0)");
        add("export.anim_mp4", "动画 MP4（可设参数）", "Animation MP4 (options)");
        add("export.frame_png", "当前帧 PNG（可设比例/尺寸）", "Current Frame PNG (ratio/size)");
        add("export.opt_ratio", "比例 %s", "Ratio %s");
        add("export.opt_res", "分辨率 %s", "Resolution %s");
        add("ratio.portrait", "9:16 竖屏", "9:16 Portrait");
        add("ratio.landscape", "16:9 横屏", "16:9 Landscape");
        add("ratio.square", "1:1 方形", "1:1 Square");
        add("ratio.land43", "4:3 横屏", "4:3 Landscape");
        add("ratio.port34", "3:4 竖屏", "3:4 Portrait");
        add("export.opt_fps", "帧率 %d", "FPS %d");
        add("export.opt_postfx_off", "后处理:关", "Post FX: Off");
        add("export.opt_postfx_on", "后处理:开", "Post FX: On");
        add("export.opt_start", "起始秒", "Start (s)");
        add("export.opt_end", "结束秒", "End (s)");

        /* ---------------------------------------------------------- toast */

        add("toast.select_object", "先选中一个物体", "Select an object first");
        add("toast.need_face", "先用「面」点中一个面", "Tap a face in Face mode first");
        add("toast.edge_loop_need_edge", "先切到「边」并点中一条边",
                "Switch to Edge and tap an edge first");
        add("toast.subdivide_failed", "这个物体细分不了（面太多或没选中）",
                "Can't subdivide (too many faces or nothing selected)");
        add("toast.no_undo", "没有可撤销的改动", "Nothing to undo");
        add("toast.no_redo", "没有可重做的改动", "Nothing to redo");
        add("toast.no_history", "还没有可撤销的改动", "No changes to undo yet");
        add("toast.undone", "已撤销", "Undone");
        add("toast.redone", "已重做", "Redone");
        add("toast.lathe_created", "已生成旋转体，点「建模」可以继续改它",
                "Lathe created; tap Model to keep editing");
        add("toast.lathe_failed", "生成失败：轮廓太简单，至少画 3 个点",
                "Failed: profile too simple, draw at least 3 points");
        add("toast.polygon_created", "已生成多边形实体，可以进「建模」继续改",
                "Polygon solid created; enter Model to edit");
        add("toast.polygon_failed", "生成失败：轮廓要能围成一圈（别自交）",
                "Failed: outline must close into a loop (no self-intersection)");
        add("toast.example_loaded", "已加载「%s」，进「建模」继续改",
                "Loaded \"%s\"; enter Model to edit");
        add("toast.example_failed", "示例生成失败", "Failed to build example");
        add("toast.example_failed_reason", "示例生成失败：%s", "Failed to build example: %s");
        add("toast.shape_failed", "加形状失败：%s", "Failed to add shape: %s");
        add("toast.lathe_panel_missing", "轮廓面板没初始化成功，用「+方块」再进建模试试",
                "Profile panel failed to init; try +Cube then Model");
        add("toast.polygon_panel_missing", "轮廓面板没初始化成功", "Outline panel failed to init");
        add("toast.export_no_models", "场景里没有可导出的模型",
                "No exportable models in the scene");
        add("toast.export_empty", "导出失败：内容为空", "Export failed: empty content");
        add("toast.export_objects", "已导出 %d 个物体到 下载/%s",
                "Exported %d objects to Download/%s");
        add("toast.export_failed", "导出失败：%s", "Export failed: %s");
        add("toast.export_bad_scene", "导出失败：场景数据异常", "Export failed: bad scene data");
        add("toast.export_create_failed", "导出失败：无法创建文件",
                "Export failed: cannot create file");
        add("toast.exported_download", "已导出到 下载/%s", "Exported to Download/%s");
        add("toast.exported_path", "已导出到 %s", "Exported to %s");
        add("toast.saved", "已保存到本机", "Saved on device");
        add("toast.save_failed", "保存失败：%s", "Save failed: %s");
        add("toast.imported", "已导入 %s（%d 面）", "Imported %s (%d faces)");
        add("toast.import_failed_empty", "导入失败：模型是空的", "Import failed: model is empty");
        add("toast.import_failed", "导入失败：%s", "Import failed: %s");
        // v0.13 导入进度对话框（读取 → 解析 → 焊接）
        add("dialog.import_title", "正在导入模型", "Importing model");
        add("dialog.import_msg", "%s %d%%", "%s %d%%");
        add("import.stage_read", "读取文件", "Reading file");
        add("import.stage_parse", "解析几何", "Parsing geometry");
        add("import.stage_weld", "焊接网格", "Welding mesh");
        add("toast.picker_failed", "打不开文件选择器：%s", "Can't open file picker: %s");
        add("toast.file_read_failed", "读不到这个文件", "Can't read this file");
        add("toast.file_too_large", "文件太大（超过 24MB）", "File too large (over 24MB)");
        add("toast.not_ready", "这个物体还没准备好，稍后再试",
                "Object isn't ready yet; try again later");
        add("toast.gl_too_old", "这台设备的 OpenGL ES 低于 3.0，编辑器无法运行",
                "This device's OpenGL ES is below 3.0; the editor can't run");

        /* ---------------------------------------------------------- 渲染/IO 降级提示（状态栏可见） */

        add("error.create_file", "无法创建文件", "Cannot create file");
        add("error.write_file", "无法写入文件", "Cannot write file");
        add("error.egl_config", "找不到可用的 EGL 配置（设备 OpenGL 支持异常）",
                "No usable EGL config (device OpenGL issue)");
        add("error.shadow_shader", "阴影着色器初始化失败，已退化为无阴影: %s",
                "Shadow shader init failed; shadows disabled: %s");
        add("error.cascade_partial", "级联阴影初始化不全，已退化为单级阴影",
                "Cascaded shadows incomplete; using a single cascade");
        add("error.shadow_fbo", "阴影贴图初始化失败（FBO 不完整），本次不画阴影",
                "Shadow map init failed (incomplete FBO); no shadows this session");
        add("error.postfx_create", "后处理创建失败，已退回直接渲染",
                "Post-processing creation failed; rendering directly");
        add("error.postfx_init", "后处理初始化失败，已退回直接渲染",
                "Post-processing init failed; rendering directly");
        add("error.postfx_exception", "后处理初始化异常，已退回直接渲染",
                "Post-processing init error; rendering directly");
        add("error.postfx_runtime", "后处理运行失败，已退回直接渲染",
                "Post-processing runtime error; rendering directly");
        add("error.postfx_unavailable", "后处理不可用，已退回直接渲染",
                "Post-processing unavailable; rendering directly");
        add("error.postfx_draw", "后处理绘制失败，已退回直接渲染",
                "Post-processing draw failed; rendering directly");
        add("error.cascade_calc", "级联阴影计算出错，已退化为单级阴影",
                "Cascaded shadow math failed; using a single cascade");
        add("error.shadow_calc", "阴影计算失败，已退化为无阴影: %s",
                "Shadow math failed; shadows disabled: %s");
        add("error.shadow_render_cascade", "阴影渲染出错，已退化为单级阴影",
                "Shadow render failed; using a single cascade");
        add("error.shadow_render", "阴影渲染失败，已退化为无阴影: %s",
                "Shadow render failed; shadows disabled: %s");

        /* ---------------------------------------------------------- 轮廓/旋转体面板 */

        add("panel.polygon_title", "多边形 · 画一个截面", "Polygon · Draw a Cross-Section");
        add("panel.polygon_hint", "点出形状轮廓，生成后沿高度挤出成实体；可以画任意多边形",
                "Tap out an outline; it extrudes into a solid. Any polygon works.");
        add("panel.polygon_square", "方形", "Square");
        add("panel.polygon_triangle", "三角", "Triangle");
        add("panel.polygon_hexagon", "六边形", "Hexagon");
        add("panel.polygon_star", "星形", "Star");
        add("panel.polygon_circle", "圆形", "Circle");
        add("panel.lathe_title", "旋转体 · 画一条轮廓线", "Lathe · Draw a Profile");
        add("panel.lathe_hint", "竖轴是旋转轴。点出截面形状：从下往上画，想画空心（杯子、碗）就沿内壁再绕回来",
                "The vertical axis is the spin axis. Tap out the profile from bottom to top; for hollow shapes (cups, bowls), trace back along the inner wall.");
        add("panel.lathe_vase", "花瓶", "Vase");
        add("panel.lathe_cup", "杯子", "Cup");
        add("panel.lathe_bowl", "碗", "Bowl");
        add("panel.undo_point", "撤销一点", "Undo Point");
        add("panel.clear", "清空", "Clear");
        add("panel.generate", "生成", "Generate");
        add("panel.polygon_status_area", "%d 个点 · 面积约 %s", "%d points · area ~%s");
        add("panel.status_need", "%d 个点 · 还差 %d 个才能生成", "%d points · need %d more");
        add("panel.lathe_status_ready", "%d 个点 · 可以生成", "%d points · ready to generate");
        add("panel.max_points", "最多画 %d 个点", "Up to %d points");
        add("panel.no_undo", "还没有点可撤销", "No point to undo");
        add("panel.polygon_too_few", "至少 3 个点才能生成，再点几下",
                "Need at least 3 points; tap a few more");
        add("panel.lathe_too_few", "至少 3 个点才能生成旋转体",
                "Need at least 3 points to generate a lathe");

        /* ---------------------------------------------------------- 设备检测警告 */

        add("device.dialog_title", "设备不满足最低要求", "Device Below Minimum Requirements");
        add("device.exit", "退出", "Exit");
        add("device.continue_anyway", "仍要打开", "Open Anyway");
        add("device.unknown_device", "未知设备", "Unknown device");
        add("device.unknown_version", "未知版本", "Unknown version");
        add("device.unknown", "未知", "Unknown");
        add("device.line_device", "当前设备：%s", "Device: %s");
        add("device.line_system", "系统：Android %s", "System: Android %s");
        add("device.line_graphics", "图形：OpenGL ES %s", "Graphics: OpenGL ES %s");
        add("device.line_screen", "屏幕：%d × %d dp", "Screen: %dx%d dp");
        add("device.line_memory", "堆内存：约 %d MB", "Heap: about %d MB");
        add("device.min_requirement", "最低要求：Android 7.0 / OpenGL ES 3.0",
                "Minimum: Android 7.0 / OpenGL ES 3.0");
        add("device.problems_header", "不满足：", "Not satisfied:");
        add("device.suggestions_header", "另外（能跑，但体验会打折）：",
                "Also (runs, but experience suffers):");
        add("device.conclusion", "这个 App 的 3D 渲染完全依赖 OpenGL ES 3.0，低于要求时大概率黑屏或直接退出。"
                        + "选「退出」可以正常关闭；执意继续的话出了问题请把闪退堆栈发回来。",
                "This app's 3D rendering depends entirely on OpenGL ES 3.0; below that it will "
                        + "likely show a black screen or exit. Choose Exit to close normally, or "
                        + "continue at your own risk and send us the crash stack if something breaks.");
        add("device.problem_api", "系统是 Android %s（API %d），最低要求 Android 7.0（API 24）",
                "System is Android %s (API %d); minimum is Android 7.0 (API 24)");
        add("device.problem_gles", "图形能力只有 OpenGL ES %s，最低要求 OpenGL ES 3.0",
                "Graphics only reports OpenGL ES %s; minimum is OpenGL ES 3.0");
        add("device.suggest_width", "屏幕宽度约 %ddp，建议 320dp 以上，否则界面会比较挤",
                "Screen width ~%ddp; 320dp or wider recommended, otherwise the UI gets cramped");
        add("device.suggest_memory", "可用堆内存约 %dMB，建议 128MB 以上，导入大模型可能失败",
                "Heap ~%dMB; 128MB or more recommended, large model imports may fail");

        /* ---------------------------------------------------------- 闪退提示 */

        add("crash.title", "上次闪退了", "It Crashed Last Time");
        add("crash.message", "下面是崩溃堆栈。点「复制」把它发给开发者，比只说\"闪退了\"有用得多。",
                "Here is the crash stack. Tap Copy and send it to the developer; far more useful "
                        + "than just saying \"it crashed\".");
        add("crash.copy", "复制", "Copy");
        add("crash.copied", "已复制", "Copied");
        add("crash.close", "关掉", "Dismiss");

        /* ---------------------------------------------------------- 图片贴图 */

        add("inspector.texture", "贴图", "Texture");
        add("inspector.pick_texture", "选图", "Pick");
        add("inspector.clear_texture", "清除", "Clear");
        add("menu.pick_texture", "选择图片贴图…", "Choose Image Texture…");
        add("menu.clear_texture", "清除贴图", "Clear Texture");
        add("toast.texture_loading", "正在读图片…", "Reading image…");
        add("toast.texture_applied", "已贴到「%s」", "Applied to %s");
        add("toast.texture_cleared", "已清除贴图", "Texture cleared");
        add("toast.texture_failed", "贴图读取失败（换张图试试）", "Could not read that image; try another");

        /* ---------------------------------------------------------- 布尔运算 */

        add("menu.boolean", "布尔运算…", "Boolean…");
        add("menu.rig", "骨架…", "Skeleton…");
        add("menu.share", "分享 App…", "Share App…");

        /* ---------------------------------------------------------- 分享 App（v0.15） */

        add("share.dialog_title", "分享 XYZ 3D ENGINE", "Share XYZ 3D ENGINE");
        add("share.opt_link", "分享下载链接", "Share download link");
        add("share.opt_apk", "分享安装包（APK）", "Share APK file");
        add("share.opt_copy", "复制下载链接", "Copy download link");
        add("share.chooser_title", "分享 App", "Share App");
        add("share.subject", "XYZ 3D ENGINE", "XYZ 3D ENGINE");
        add("share.text",
                "XYZ 3D ENGINE %s —— 手机上的 3D 建模与动画：建模、骨架蒙皮、关键帧动画、MP4 导出，安卓 7.0+ 免费离线。下载：%s",
                "XYZ 3D ENGINE %s — 3D modeling & animation on your phone: modeling, rigging, keyframes, MP4 export. Free & offline, Android 7.0+. Download: %s");
        add("share.copied", "下载链接已复制", "Download link copied");
        add("share.failed", "分享失败：%s", "Share failed: %s");
        add("share.apk_old", "Android 10 以下不能直接分享安装包，已改为分享下载链接",
                "Sharing the APK needs Android 10+; sharing the download link instead");
        add("share.apk_failed", "分享安装包失败：%s", "Couldn't share the APK: %s");
        add("dialog.boolean_pick", "「%s」和哪个物体运算？", "Combine %s with which object?");
        add("dialog.boolean_op", "「%s」×「%s」：选运算", "%s vs %s: pick an operation");
        add("dialog.boolean_res", "选精度（越高越慢，结果越细）", "Pick precision (higher is slower and finer)");
        add("dialog.boolean_done", "布尔完成", "Boolean Done");
        add("dialog.keep", "保留", "Keep");
        add("dialog.undo", "撤销", "Undo");
        add("boolean.union", "并集（相加）", "Union (add)");
        add("boolean.subtract", "差集（A 减 B）", "Difference (A minus B)");
        add("boolean.intersect", "交集（重叠部分）", "Intersection (overlap)");
        add("boolean.res_low", "低精度 48（快，约 1 秒）", "Low 48 (fast, about 1s)");
        add("boolean.res_mid", "中精度 64（推荐）", "Medium 64 (recommended)");
        add("boolean.res_high", "高精度 96（慢，可能数秒）", "High 96 (slow, may take seconds)");
        add("toast.boolean_running", "布尔运算中…", "Running boolean…");
        add("toast.boolean_done", "布尔完成：%d 个三角面", "Boolean done: %d triangles");
        add("toast.boolean_failed", "布尔失败：%s", "Boolean failed: %s");
        add("toast.boolean_empty", "两个物体都得有网格才能运算", "Both objects need a mesh");
        add("toast.boolean_need_two", "场景里至少要两个物体", "Need at least two objects");

        /* ---------------------------------------------------------- 多工程（v0.11） */

        add("project.default_name", "默认工程", "Default Project");
        add("project.manage", "工程…", "Projects…");
        add("project.summary", "工程 %d 个 · 贴图 %d 张 · 占用 %s MB", "%d projects · %d textures · %s MB used");
        add("project.item", "%s · %d 个物体 · %s", "%s · %d objects · %s");
        add("project.new", "新建工程…", "New Project…");
        add("project.switch", "切换工程…", "Switch Project…");
        add("project.rename", "重命名当前工程…", "Rename Current Project…");
        add("project.duplicate", "复制当前工程", "Duplicate Current Project");
        add("project.delete", "删除当前工程…", "Delete Current Project…");
        add("project.import", "导入工程 JSON…", "Import Project JSON…");
        add("project.cleanup", "清理未使用贴图", "Clean Unused Textures");
        add("project.name_hint", "工程名称", "Project name");
        add("project.copy_suffix", "-副本", "-copy");
        add("project.new_default", "工程 %d", "Project %d");
        add("project.need_one", "至少保留一个工程", "Keep at least one project");
        add("project.deleted", "已删除工程", "Project deleted");
        add("project.renamed", "已重命名", "Renamed");
        add("project.imported", "已导入工程「%s」", "Imported project %s");
        add("project.import_bad", "这个文件不是有效的工程 JSON", "Not a valid project JSON");
        add("project.import_failed", "导入工程失败：%s", "Import project failed: %s");
        add("project.copy_failed", "复制工程失败", "Could not duplicate project");
        add("toast.project_created", "已新建工程「%s」", "Created project %s");
        add("toast.project_switched", "已切到工程「%s」", "Switched to project %s");
        add("toast.project_cleaned", "清理了 %d 张未使用贴图，释放 %s MB", "Removed %d unused textures, freed %s MB");
        add("toast.project_clean_none", "没有未使用的贴图", "No unused textures");
        add("dialog.project_new_title", "新建工程", "New Project");
        add("dialog.project_rename_title", "重命名工程", "Rename Project");
        add("dialog.project_delete_title", "删除工程", "Delete Project");
        add("dialog.project_delete_msg", "删除「%s」？这个工程的场景和关键帧都会没了，导出过的 JSON 不受影响。",
                "Delete %s? Its scene and keyframes will be gone; exported JSON files are unaffected.");
        add("dialog.delete", "删除", "Delete");

        /* ---------------------------------------------------------- 动画模式（v0.11） */

        add("anim.enter", "动画", "Animate");
        add("anim.exit", "退出动画", "Exit Animation");
        add("anim.play", "播放", "Play");
        add("anim.pause", "暂停", "Pause");
        add("anim.add_key", "打关键帧", "Add Key");
        add("anim.remove_key", "删关键帧", "Delete Key");
        add("anim.loop_on", "循环:开", "Loop: On");
        add("anim.loop_off", "循环:关", "Loop: Off");
        add("anim.duration", "时长 %s s", "Length %s s");
        add("anim.easing", "插值:%s", "Ease: %s");
        add("anim.ease_smooth", "缓动", "Smooth");
        add("anim.ease_linear", "线性", "Linear");
        add("anim.ease_step", "跳变", "Step");
        add("anim.time", "%s / %s s", "%s / %s s");
        add("toast.anim_enter", "动画模式：拖播放头、选物体、打关键帧；退出恢复原姿态",
                "Animation mode: scrub, pick an object, add keys; exit restores poses");
        add("toast.key_added", "已打关键帧", "Key added");
        add("toast.key_removed", "已删关键帧", "Key removed");
        add("toast.key_none", "播放头这里没有关键帧", "No key at the playhead");
        add("anim.track_obj", "轨道:物体", "Track: Object");
        add("anim.track_cam", "轨道:相机", "Track: Camera");
        add("anim.copy_key", "复制键", "Copy Key");
        add("anim.paste_key", "粘贴键", "Paste Key");
        add("anim.key_easing", "键缓动:%s", "Key Ease: %s");
        add("anim.key_easing_none", "键缓动:—", "Key Ease: —");
        add("toast.key_copied", "已复制关键帧", "Key copied");
        add("toast.key_pasted", "已粘贴关键帧", "Key pasted");
        add("toast.key_no_clipboard", "还没有复制关键帧", "No key copied yet");
        add("toast.key_paste_mismatch", "剪贴板里的关键帧和当前轨道类型不匹配", "Copied key does not match this track");
        add("toast.key_easing_changed", "关键帧插值已改", "Key easing changed");
        add("toast.anim_need_mode", "先进入动画模式（顶栏「动画」）", "Enter animation mode first (Animate button)");
        add("toast.anim_example_loaded", "已打开动画示例：正在播放，可拖播放头/打关键帧", "Animated demo opened: playing now; scrub or add keys");
        add("toast.export_busy", "正在导出，稍等一下", "Export in progress, please wait");
        add("toast.export_mp4_done", "已导出动画到 下载/%s", "Animation exported to Download/%s");
        add("toast.export_mp4_failed", "导出动画失败：%s", "Animation export failed: %s");
        add("toast.export_cancelled", "已取消导出", "Export cancelled");
        add("toast.export_range_invalid", "时间范围不合法：开始要小于结束，且都在动画时长内",
                "Invalid time range: start must be before end and within the animation length");
        add("toast.export_png_done", "已导出当前帧到 下载/%s", "Frame exported to Download/%s");
        add("toast.export_png_failed", "导出当前帧失败：%s", "Frame export failed: %s");
        add("dialog.export_anim_title", "正在导出动画", "Exporting Animation");
        add("dialog.export_anim_msg", "第 %d / %d 帧", "Frame %d / %d");
        add("dialog.export_cancel", "取消", "Cancel");
        add("dialog.export_cancelling", "正在取消…", "Cancelling…");
        add("dialog.export_frame_title", "正在导出当前帧", "Exporting Frame");
        add("dialog.export_frame_msg", "离屏渲染一帧，稍等…", "Rendering one frame offscreen…");
        add("status.anim_mode", "动画模式 · ", "Animation mode · ");
        add("status.project", "工程「%s」 · ", "Project %s · ");

        /* ---------------------------------------------------------- 动画多选 / 撤销重做 / 键数值 / 时间轴缩放（v0.13） */

        add("anim.multi_on", "多选:开", "Multi: On");
        add("anim.multi_off", "多选:关", "Multi: Off");
        add("anim.undo", "撤销", "Undo");
        add("anim.redo", "重做", "Redo");
        add("anim.key_values", "键数值…", "Key Values…");
        add("anim.zoom_in", "时间轴+", "Timeline +");
        add("anim.zoom_out", "时间轴−", "Timeline −");
        add("dialog.key_values_title", "键数值", "Key Values");
        add("key.f_time", "时间 t（秒）", "Time t (s)");
        add("key.f_px", "位置 X", "Pos X");
        add("key.f_py", "位置 Y", "Pos Y");
        add("key.f_pz", "位置 Z", "Pos Z");
        add("key.f_rx", "旋转 X（度）", "Rot X (deg)");
        add("key.f_ry", "旋转 Y（度）", "Rot Y (deg)");
        add("key.f_rz", "旋转 Z（度）", "Rot Z (deg)");
        add("key.f_sx", "缩放 X", "Scale X");
        add("key.f_sy", "缩放 Y", "Scale Y");
        add("key.f_sz", "缩放 Z", "Scale Z");
        add("key.f_yaw", "偏航 yaw", "Yaw");
        add("key.f_pitch", "俯仰 pitch", "Pitch");
        add("key.f_dist", "距离 dist", "Distance");
        add("key.f_tx", "目标 X", "Target X");
        add("key.f_ty", "目标 Y", "Target Y");
        add("key.f_tz", "目标 Z", "Target Z");
        add("toast.key_values_invalid", "键数值无效：请填有限数字，时间 t 需在 0 到动画时长之间",
                "Invalid key values: use finite numbers and keep time t within the animation length");
        add("toast.key_values_saved", "键数值已更新", "Key values updated");

        /* ---------------------------------------------------------- 骨架 / 骨骼轨道（v0.14） */

        add("anim.track_bone", "轨道:骨骼", "Track: Bone");
        add("anim.bone", "骨骼 %d/%d", "Bone %d/%d");
        add("dialog.rig_title", "骨架", "Skeleton");
        add("rig.bind3", "绑定骨架（3 节）", "Bind Skeleton (3 bones)");
        add("rig.bind5", "绑定骨架（5 节）", "Bind Skeleton (5 bones)");
        add("rig.rebind", "重新绑定权重", "Rebind Weights");
        add("rig.remove", "移除骨架", "Remove Skeleton");
        add("toast.rig_bound", "已绑定骨架（%d 节）", "Skeleton bound (%d bones)");
        add("toast.rig_removed", "已移除骨架", "Skeleton removed");
        add("toast.rig_rebound", "已重新绑定权重", "Weights rebound");
        add("toast.rig_none", "请先选中一个物体", "Select an object first");
        add("toast.rig_no_rig", "当前物体还没有骨架，先绑定骨架", "This object has no skeleton yet; bind one first");
        add("toast.rig_failed", "骨架操作失败：物体需要可编辑网格", "Skeleton operation failed: the object needs an editable mesh");
        add("toast.rig_example_loaded", "骨架示例已打开：正在播放，可拖播放头或在骨骼轨道打关键帧",
                "Skeleton demo opened: playing now; scrub or add keys on the bone track");

        /* ---------------------------------------------------------- 撤销历史里的改动名 */

        add("undo.extrude", "挤出", "Extrude");
        add("undo.subdivide", "细分", "Subdivide");
        add("undo.weld", "焊接", "Weld");
        add("undo.delete_face", "删面", "Delete Face");
        add("undo.move_edge", "拖边", "Drag Edge");
        add("undo.move_face", "拖面", "Drag Face");
        add("undo.move_vertex", "拖点", "Drag Vertex");
        add("undo.edit", "编辑", "Edit");
        add("undo.polygon", "多边形", "Polygon");
    }
}
