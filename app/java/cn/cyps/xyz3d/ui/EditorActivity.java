package cn.cyps.xyz3d.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

import org.json.JSONException;
import org.json.JSONObject;

import cn.cyps.xyz3d.CrashLog;
import cn.cyps.xyz3d.DeviceCheck;
import cn.cyps.xyz3d.editor.AnimExamples;
import cn.cyps.xyz3d.editor.BooleanMesh;
import cn.cyps.xyz3d.editor.RigExamples;
import cn.cyps.xyz3d.editor.EditMesh;
import cn.cyps.xyz3d.editor.EditState;
import cn.cyps.xyz3d.editor.EditorView;
import cn.cyps.xyz3d.editor.SceneModel;
import cn.cyps.xyz3d.editor.SceneObject;
import cn.cyps.xyz3d.engine.Mat4;
import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;
import cn.cyps.xyz3d.editor.Examples;
import cn.cyps.xyz3d.editor.PrimitiveData;
import cn.cyps.xyz3d.io.ModelExporter;
import cn.cyps.xyz3d.io.ModelImporter;
import cn.cyps.xyz3d.io.ProjectStore;

/**
 * 场景编辑器界面。
 *
 * 布局：
 *   顶部工具栏   ← 返回 | +方块 +球 +平面 +圆柱 | 复制 删除 | 保存 重置
 *   物体列表     横向滚动的名字条，点一下选中
 *   底部属性     位置 X/Y/Z、缩放 X/Y/Z、三个快捷配色
 *
 * 选中/移动都会自动存盘（防丢），也提供手动保存。
 */
public final class EditorActivity extends Activity implements EditorView.Listener {

    private static final int BG = Color.parseColor("#08080A");
    private static final int PANEL = Color.parseColor("#0B0B0E");
    private static final int FG = Color.parseColor("#F3F0E8");
    private static final int DIMMED = Color.parseColor("#8B8B93");
    private static final int NEON = Color.parseColor("#D8FF3E");
    private static final int BORDER = Color.parseColor("#2A2A31");
    private static final int DANGER = Color.parseColor("#F85149");

    /** v0.5 起存档格式带网格数据，换文件名相当于"升级后从新场景开始"，旧文件不再读取 */
    private static final String SCENE_FILE = "xyz3d-scene-v2.json";
    /** 语言偏好：和 MainActivity 共用同一份 SharedPreferences，键固定 "lang"，0 中文 / 1 英文 */
    private static final String PREFS = "xyz3d";
    private static final String PREF_LANG = "lang";

    /** 导入模型的文件选择 requestCode */
    private static final int REQ_IMPORT = 1001;
    /** 选择图片贴图的 requestCode */
    private static final int REQ_TEXTURE = 1002;
    /** 导入工程 JSON 的 requestCode */
    private static final int REQ_IMPORT_SCENE = 1003;
    /** 动画面板可选的时长档位（秒） */
    private static final float[] ANIM_DURATIONS = { 3f, 5f, 8f, 10f };
    /** 导入文件大小上限 24MB：再大解析太慢，手机内存也吃紧 */
    private static final int MAX_IMPORT_BYTES = 24 * 1024 * 1024;

    private EditorView editorView;
    private SceneModel model;
    private LinearLayout chipRow;
    private LinearLayout inspector;
    private TextView statusView;
    private EditText[] posFields = new EditText[3];
    private EditText[] scaleFields = new EditText[3];
    private boolean updatingUi = false;

    /**
     * v0.16 属性面板输入框的撤销会话：首次有效改动前抓场景快照（不改动模型），
     * 失焦 / 键盘完成 / 点别处 / 其他可撤销操作前再作为一步入栈 —— 连续输入只记一步，不逐字符记录。
     */
    private Object fieldUndoSnapshot;
    private EditText fieldUndoField;
    private boolean fieldUndoChanged;
    private String fieldUndoLabel;

    /** 顶栏是动态的：对象模式一套按钮，建模模式另一套 */
    private LinearLayout topBar;
    private ProfileView profileView;
    private TextView btnFace, btnVertex, btnEdge, btnAxisX, btnAxisY, btnAxisZ;
    private ProjectStore projects;
    /* ---- 动画模式界面 ---- */
    private TextView btnAnim;
    private View animPanel;
    private TimelineView timeline;
    private TextView animTimeView, animPlayBtn, animEaseBtn, animLoopBtn, animDurBtn;
    private TextView animTrackBtn, animCopyBtn, animPasteBtn, animKeyEaseBtn;
    /** v0.14 骨骼选择按钮（仅骨骼轨道显示） */
    private TextView animBoneBtn;
    /** v0.13 动画面板第二/三行：多选 / 撤销 / 重做 / 键数值 / 时间轴缩放 */
    private TextView animMultiBtn, animUndoBtn, animRedoBtn, animKeyValuesBtn, animZoomOutBtn, animZoomInBtn;
    private AlertDialog exportDialog;
    /** 导出进度框里是否已点过"取消"（UI 侧标记：避免 onProgress 把"正在取消…"覆盖回帧进度） */
    private boolean exportCancelling;
    /** 导入进度对话框（不可取消；读文件/解析/焊接阶段共用） */
    private AlertDialog importDialog;
    /** 顶栏右侧固定信息（v0.14.1）：实时帧率 + 版本号 */
    private TextView fpsView, versionView;
    private TextView meshInfoView;
    private PolygonView polygonView;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable autoSave = new Runnable() {
        @Override
        public void run() {
            saveScene(false);
        }
    };

    /** 顶栏 FPS（v0.14.1）：每 400ms 从渲染器取一次；0 显示 — FPS */
    private final Runnable fpsTick = new Runnable() {
        @Override
        public void run() {
            if (fpsView != null && editorView != null) {
                float f = editorView.fps();
                if (f > 0f) {
                    fpsView.setText(Strings.format("demo.fps_value", Integer.valueOf(Math.round(f))));
                } else {
                    fpsView.setText(Strings.get("demo.fps_idle"));
                }
            }
            handler.postDelayed(this, 400);
        }
    };

    /** 盯 GL 初始化错误：出问题时要能看到原因，而不是一片黑屏 */
    private final Runnable glErrorWatch = new Runnable() {
        @Override
        public void run() {
            if (editorView != null) {
                String err = editorView.getGlError();
                if (err != null && statusView != null) {
                    statusView.setText(Strings.format("status.gl_error", err));
                    statusView.setTextColor(DANGER);
                }
            }
            handler.postDelayed(this, 900);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 先按偏好设语言，再建界面：下面几十处文案都从 Strings 取
        Strings.setLang(loadLang());
        CrashLog.install(getApplicationContext());
        // 低于最低要求时不要进编辑器：这里一旦建 GL 上下文失败，表现就是黑屏/闪退
        if (!DeviceCheck.isSupported(this)) {
            toast(Strings.get("toast.gl_too_old"));
            finish();
            return;
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);

        editorView = new EditorView(this);
        model = editorView.model;
        editorView.setListener(this);

        // 多工程：旧版单场景存档迁成「默认工程」；一个工程都没有就建一个带示例的
        projects = new ProjectStore(getFilesDir());
        projects.migrateLegacy(new File(getFilesDir(), SCENE_FILE), Strings.get("project.default_name"));
        String pid = projects.currentId();
        if (pid == null || projects.get(pid) == null) {
            java.util.List<ProjectStore.Project> existing = projects.list();
            if (existing.size() > 0) {
                projects.setCurrentId(existing.get(0).id);
            } else {
                SceneModel seed = new SceneModel();
                seed.buildDefaultScene();
                ProjectStore.Project created = projects.create(Strings.get("project.default_name"), seed.toJson());
                if (created != null) projects.setCurrentId(created.id);
            }
        }

        // 大屏（平板 / 折叠屏）左右分栏，手机还是原来的上下布局
        if (isWideScreen()) {
            root.addView(buildWideBody(), new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
        } else {
            root.addView(buildCompactBody(), new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
        }

        // 旋转体的轮廓面板：全屏盖在最上面，平时不显示
        try {
            profileView = new ProfileView(this);
        } catch (Throwable t) {
            // 自绘面板出问题时宁可"没有旋转体入口"，也别让整个编辑器闪退
            profileView = null;
        }
        if (profileView != null) profileView.setListener(new ProfileView.Listener() {
            @Override
            public void onCancel() {
                profileView.setVisibility(View.GONE);
            }

            @Override
            public void onGenerate(float[] radii, float[] heights) {
                profileView.setVisibility(View.GONE);
                commitPendingFieldUndo(); // 输入框未提交的编辑先落栈，保证「旋转体」快照在它之后
                if (editorView.createLathe(radii, heights)) {
                    toast(Strings.get("toast.lathe_created"));
                    scheduleSave();
                } else {
                    toast(Strings.get("toast.lathe_failed"));
                }
            }
        });
        if (profileView != null) {
            profileView.setVisibility(View.GONE);
            root.addView(profileView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
        }

        // 多边形面板：画任意截面 → 沿高度挤出成实体（突破"只有几个原语"的限制）
        try {
            polygonView = new PolygonView(this);
        } catch (Throwable t) {
            polygonView = null;
        }
        if (polygonView != null) polygonView.setListener(new PolygonView.Listener() {
            @Override
            public void onCancel() {
                polygonView.setVisibility(View.GONE);
            }

            @Override
            public void onGenerate(float[] xs, float[] zs) {
                polygonView.setVisibility(View.GONE);
                commitPendingFieldUndo(); // 输入框未提交的编辑先落栈，保证「添加 多边形」快照在它之后
                if (editorView.addPolygonShape(xs, zs, 0.6f)) {
                    toast(Strings.get("toast.polygon_created"));
                    refreshAll();
                    scheduleSave();
                } else {
                    toast(Strings.get("toast.polygon_failed"));
                }
            }
        });
        if (polygonView != null) {
            polygonView.setVisibility(View.GONE);
            root.addView(polygonView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
        }

        setContentView(root);

        if (!loadScene()) {
            model.buildDefaultScene();
            saveScene(false);
        }
        // 存档只记贴图文件名，图片本体在这里补回内存（读不到就当没贴图，不影响场景）
        TextureStore.attachAll(this, model.objects);
        refreshAll();
        handler.postDelayed(glErrorWatch, 900);
    }

    /* ---------------------------------------------------------------- 布局 */

    /** 600dp 以上算大屏：平板用左右分栏，手机保持原样 */
    private boolean isWideScreen() {
        return getResources().getConfiguration().smallestScreenWidthDp >= 600;
    }

    /** 手机布局：顶栏 + 名字条 + 全屏视口 + 底部属性面板 */
    private View buildCompactBody() {
        FrameLayout body = new FrameLayout(this);
        body.addView(editorView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        body.addView(buildTopBar(), topParams());
        body.addView(buildChips(), chipsParams());
        body.addView(buildInspector(), bottomParams());
        return body;
    }

    /**
     * 平板布局：顶栏在上一行，下面左边视口、右边固定面板（物体列表 + 属性）。
     *
     * 为什么不再只是"把控件放大"：平板上一列塞下顶栏/属性/视口，视口被吃得只剩一条，
     * 操作区也窄。左右分栏把视口整块留给 3D，属性面板能一直显示。
     */
    private View buildWideBody() {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.addView(buildTopBar(), new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(editorView, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        LinearLayout side = new LinearLayout(this);
        side.setOrientation(LinearLayout.VERTICAL);
        side.setBackgroundColor(PANEL);
        side.addView(buildChips(), new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        View sep = new View(this);
        sep.setBackgroundColor(BORDER);
        side.addView(sep, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dpRaw(1))));

        // 属性面板塞进 ScrollView：平板横屏时高度也可能不够
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(buildInspector(), new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        side.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        row.addView(side, new LinearLayout.LayoutParams(
                dpRaw(360), LinearLayout.LayoutParams.MATCH_PARENT));
        body.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        return body;
    }

    /** 不随大屏系数放大的 dp：面板固定宽度用 */
    private int dpRaw(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /* ---------------------------------------------------------------- 顶栏 */

    private View buildTopBar() {
        // v0.14.1：左边是可横向滚动的按钮条，右边固定显示实时 FPS 与版本号（不随滚动跑掉）
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.HORIZONTAL);
        outer.setGravity(Gravity.CENTER_VERTICAL);
        outer.setBackgroundColor(PANEL);

        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setBackgroundColor(PANEL);

        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(10), dp(8), dp(10), dp(8));
        scroll.addView(topBar);
        fillTopBar();
        outer.addView(scroll, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setGravity(Gravity.CENTER_VERTICAL);
        info.setPadding(dp(6), 0, dp(8), 0);
        fpsView = new TextView(this);
        fpsView.setText(Strings.get("demo.fps_idle"));
        fpsView.setTextColor(NEON);
        fpsView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        fpsView.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
        fpsView.setGravity(Gravity.RIGHT);
        info.addView(fpsView);
        versionView = new TextView(this);
        String ver = appVersion();
        versionView.setText(Strings.format("app.version", ver.length() == 0 ? "?" : ver));
        versionView.setTextColor(DIMMED);
        versionView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        versionView.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
        versionView.setGravity(Gravity.RIGHT);
        info.addView(versionView);
        outer.addView(info, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return outer;
    }

    /** 当前版本号（manifest versionName）；取不到返回空串，不让显示版本把界面搞崩 */
    private String appVersion() {
        try {
            String v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return v == null ? "" : v;
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 顶栏按模式重建：对象模式管摆物体，建模模式管改形状。
     * 两套按钮不混在一起，手机上才不会挤成一团。
     */
    private void fillTopBar() {
        if (topBar == null) return;
        topBar.removeAllViews();
        btnFace = null;
        btnVertex = null;
        btnEdge = null;
        btnAxisX = null;
        btnAxisY = null;
        btnAxisZ = null;
        btnAnim = null;
        if (editorView.editState.inEditMode()) {
            fillEditBar();
        } else {
            fillObjectBar();
        }
    }

    private void fillObjectBar() {
        topBar.addView(makeButton(Strings.get("editor.back_demo"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        }), btnParams());

        topBar.addView(divider());

        topBar.addView(makeButton(Strings.get("editor.shape"), true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openShapeMenu();
            }
        }), btnParams());

        topBar.addView(makeButton(Strings.get("editor.examples"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openExamples();
            }
        }), btnParams());

        topBar.addView(makeButton(Strings.get("editor.import"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openImportPicker();
            }
        }), btnParams());

        topBar.addView(divider());

        topBar.addView(makeButton(Strings.get("editor.model"), true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openEditMode(EditState.SUB_FACE);
            }
        }), btnParams());

        topBar.addView(divider());

        topBar.addView(makeButton(Strings.get("editor.duplicate"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exitAnimIfNeeded();
                commitPendingFieldUndo();
                if (model.selected() == null) {
                    toast(Strings.get("toast.select_object"));
                    return;
                }
                recordUndo("复制物体");
                if (model.duplicateSelected() == null) toast(Strings.get("toast.select_object"));
                else { refreshAll(); scheduleSave(); }
            }
        }), btnParams());

        topBar.addView(makeButton(Strings.get("editor.delete"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exitAnimIfNeeded();
                commitPendingFieldUndo();
                if (model.selected() == null) {
                    toast(Strings.get("toast.select_object"));
                    return;
                }
                recordUndo("删除物体");
                if (!model.deleteSelected()) toast(Strings.get("toast.select_object"));
                else { refreshAll(); scheduleSave(); }
            }
        }), btnParams());

        topBar.addView(divider());

        topBar.addView(makeButton(Strings.get("editor.save"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveScene(true);
            }
        }), btnParams());

        topBar.addView(makeButton(Strings.get("editor.export"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openExportMenu();
            }
        }), btnParams());

        topBar.addView(makeButton(Strings.get("editor.reset"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exitAnimIfNeeded();
                if (editorView.editState.inEditMode()) editorView.exitEdit();
                model.buildDefaultScene();
                // 整场景重置等同替换场景：清撤销/重做与输入框未提交快照（与切工程/新建/导入一致）
                replaceSceneState();
                editorView.resetCamera();
                fillTopBar();
                refreshAll();
                scheduleSave();
            }
        }), btnParams());

        // v0.16：场景撤销（属性/增删/贴图等）在对象模式也要能触发，所以对象顶栏同样挂撤销/重做/历史
        topBar.addView(divider());
        topBar.addView(makeButton(Strings.get("editor.undo"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doSceneUndo(false);
            }
        }), btnParams());
        topBar.addView(makeButton(Strings.get("editor.redo"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doSceneRedo(false);
            }
        }), btnParams());
        topBar.addView(makeButton(Strings.get("editor.history"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openHistory();
            }
        }), btnParams());

        topBar.addView(divider());
        btnAnim = makeButton(editorView.inAnimMode() ? Strings.get("anim.exit") : Strings.get("anim.enter"),
                editorView.inAnimMode(), new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        toggleAnimMode();
                    }
                });
        topBar.addView(btnAnim, btnParams());
        topBar.addView(buildOverflowButton(), btnParams());
    }

    private void fillEditBar() {
        topBar.addView(makeButton(Strings.get("editor.back_object"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeEditMode();
            }
        }), btnParams());

        topBar.addView(divider());

        btnFace = makeButton(Strings.get("editor.face"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchEditSub(EditState.SUB_FACE);
            }
        });
        topBar.addView(btnFace, btnParams());

        btnVertex = makeButton(Strings.get("editor.vertex"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchEditSub(EditState.SUB_VERTEX);
            }
        });
        topBar.addView(btnVertex, btnParams());

        btnEdge = makeButton(Strings.get("editor.edge"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchEditSub(EditState.SUB_EDGE);
            }
        });
        topBar.addView(btnEdge, btnParams());

        topBar.addView(makeButton(Strings.get("editor.edge_loop"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!editorView.selectEdgeLoop()) toast(Strings.get("toast.edge_loop_need_edge"));
            }
        }), btnParams());

        topBar.addView(divider());

        btnAxisX = makeButton("X", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                editorView.toggleLockedAxis(0);
            }
        });
        topBar.addView(btnAxisX, btnParams());
        btnAxisY = makeButton("Y", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                editorView.toggleLockedAxis(1);
            }
        });
        topBar.addView(btnAxisY, btnParams());
        btnAxisZ = makeButton("Z", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                editorView.toggleLockedAxis(2);
            }
        });
        topBar.addView(btnAxisZ, btnParams());

        topBar.addView(divider());

        topBar.addView(makeButton(Strings.get("editor.extrude"), true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!editorView.extrudeSelectedFace()) toast(Strings.get("toast.need_face"));
            }
        }), btnParams());

        topBar.addView(makeButton(Strings.get("editor.delete_face"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!editorView.deleteSelectedFace()) toast(Strings.get("toast.need_face"));
            }
        }), btnParams());

        topBar.addView(makeButton(Strings.get("editor.subdivide"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!editorView.subdivideSelected()) toast(Strings.get("toast.subdivide_failed"));
            }
        }), btnParams());

        topBar.addView(makeButton(Strings.get("editor.weld"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!editorView.weldSelected()) toast(Strings.get("toast.select_object"));
            }
        }), btnParams());

        topBar.addView(makeButton(Strings.get("editor.undo"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doSceneUndo(false);
            }
        }), btnParams());

        topBar.addView(makeButton(Strings.get("editor.redo"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doSceneRedo(false);
            }
        }), btnParams());

        topBar.addView(makeButton(Strings.get("editor.history"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openHistory();
            }
        }), btnParams());

        topBar.addView(divider());
        topBar.addView(buildOverflowButton(), btnParams());
    }

    /** 内置示例工程：不知道怎么开始的时候点一下就有现成的东西可以改 */
    private void openExamples() {
        String[] items = new String[Examples.COUNT + 2];
        for (int i = 0; i < Examples.COUNT; i++) items[i] = exampleLabel(i);
        items[Examples.COUNT] = Strings.get("example.anim");
        items[Examples.COUNT + 1] = Strings.get("example.rig");
        new AlertDialog.Builder(this)
                .setTitle(Strings.get("dialog.examples_title"))
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        exitAnimIfNeeded();
                        if (which == Examples.COUNT) {
                            openAnimExample();
                            return;
                        }
                        if (which == Examples.COUNT + 1) {
                            openRigExample();
                            return;
                        }
                        try {
                            commitPendingFieldUndo(); // 对话框里的点击不走 Activity 触摸分发：先落栈再添加
                            if (editorView.addShape(Examples.build(which), Examples.name(which)) != null) {
                                toast(Strings.format("toast.example_loaded", exampleLabel(which)));
                                refreshAll();
                                scheduleSave();
                            } else {
                                toast(Strings.get("toast.example_failed"));
                            }
                        } catch (Throwable t) {
                            toast(Strings.format("toast.example_failed_reason", t.getMessage()));
                        }
                    }
                })
                .setNegativeButton(Strings.get("dialog.cancel"), null)
                .show();
    }

    /** 历史面板：列出最近的场景改动（属性/增删/网格等），可直接撤销/重做 */
    private void openHistory() {
        commitPendingFieldUndo(); // 正在输入的数字框先落成一步，历史里才看得到
        final String[] labels = editorView.undoLabels();
        final String canRedo = editorView.canRedo() ? Strings.get("dialog.history_redo_mark") : "";
        if (labels.length == 0) {
            toast(Strings.get("toast.no_history"));
            return;
        }
        String[] items = new String[labels.length];
        for (int i = 0; i < labels.length; i++) {
            items[i] = (i + 1) + ". " + labels[i]
                    + (i == 0 ? Strings.get("dialog.history_latest") : "");
        }
        new AlertDialog.Builder(this)
                .setTitle(Strings.format("dialog.history_title", canRedo))
                .setItems(items, null)
                .setPositiveButton(Strings.get("dialog.history_undo_step"),
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                doSceneUndo(true);
                            }
                        })
                .setNeutralButton(Strings.get("dialog.history_redo_step"),
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                doSceneRedo(true);
                            }
                        })
                .setNegativeButton(Strings.get("dialog.close"), null)
                .show();
    }

    private void openEditMode(int sub) {
        exitAnimIfNeeded();
        if (editorView.enterEdit(sub)) {
            fillTopBar();
            syncEditButtons();
            rebuildInspector();
            updateStatus();
        } else if (model.selected() == null) {
            toast(Strings.get("toast.select_object"));
        } else {
            toast(Strings.get("toast.not_ready"));
        }
    }

    private void closeEditMode() {
        editorView.exitEdit();
        fillTopBar();
        rebuildInspector();
        updateStatus();
    }

    private void switchEditSub(int sub) {
        if (!editorView.setEditSub(sub)) {
            toast(Strings.get("toast.select_object"));
            return;
        }
        syncEditButtons();
        updateStatus();
    }

    /** 面/点/锁轴按钮的选中态（只改样式，不重建顶栏，免得点一下闪一下） */
    private void syncEditButtons() {
        EditState st = editorView.editState;
        applyButtonStyle(btnFace, st.sub == EditState.SUB_FACE);
        applyButtonStyle(btnVertex, st.sub == EditState.SUB_VERTEX);
        applyButtonStyle(btnEdge, st.sub == EditState.SUB_EDGE);
        applyButtonStyle(btnAxisX, st.lockedAxis == 0);
        applyButtonStyle(btnAxisY, st.lockedAxis == 1);
        applyButtonStyle(btnAxisZ, st.lockedAxis == 2);
    }

    private void openLathe() {
        exitAnimIfNeeded();
        if (profileView == null) {
            toast(Strings.get("toast.lathe_panel_missing"));
            return;
        }
        profileView.reset();
        profileView.setVisibility(View.VISIBLE);
    }

    /* ---------------------------------------------------------------- 形状 / 导出 */

    private void openShapeMenu() {
        final String[] items = {
                Strings.get("shape.cube"), Strings.get("shape.sphere"),
                Strings.get("shape.plane"), Strings.get("shape.cylinder"),
                Strings.get("shape.cone"), Strings.get("shape.torus"),
                Strings.get("shape.pyramid"), Strings.get("shape.prism"),
                Strings.get("shape.capsule"),
                Strings.get("shape.lathe"), Strings.get("shape.polygon"),
        };
        new AlertDialog.Builder(this)
                .setTitle(Strings.get("dialog.add_shape_title"))
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        addShapeByIndex(which);
                    }
                })
                .setNegativeButton(Strings.get("dialog.cancel"), null)
                .show();
    }

    private void addShapeByIndex(int which) {
        if (which == 9 || which == 10) {
            if (which == 9) openLathe(); else openPolygon();
            return;
        }
        exitAnimIfNeeded();
        commitPendingFieldUndo(); // 输入框未提交的编辑先落栈，保证「添加」快照在它之后
        try {
            switch (which) {
                // 内置原语直接改 model：先记一步场景撤销；4..8 走 addShape，由 EditorView 自己记
                case 0: addPrimitive(SceneObject.TYPE_CUBE); break;
                case 1: addPrimitive(SceneObject.TYPE_SPHERE); break;
                case 2: addPrimitive(SceneObject.TYPE_PLANE); break;
                case 3: addPrimitive(SceneObject.TYPE_CYLINDER); break;
                case 4: editorView.addShape(PrimitiveData.cone(0.5f, 1.2f, 24), "圆锥"); break;
                case 5: editorView.addShape(PrimitiveData.torus(0.42f, 0.16f, 32, 16), "圆环"); break;
                case 6: editorView.addShape(PrimitiveData.pyramid(0.9f, 1.2f), "四棱锥"); break;
                case 7: editorView.addShape(PrimitiveData.prism(6, 0.5f, 1.2f), "六棱柱"); break;
                case 8: editorView.addShape(PrimitiveData.capsule(0.35f, 0.8f, 20), "胶囊"); break;
                default: return;
            }
            refreshAll();
            scheduleSave();
        } catch (Throwable t) {
            toast(Strings.format("toast.shape_failed", t.getMessage()));
        }
    }

    /** 新建内置原语：先记一步场景撤销再加（v0.16）；自动选中语义与 model.add 一致 */
    private void addPrimitive(int type) {
        recordUndo("添加 " + SceneObject.typeName(type));
        model.add(type);
    }

    private void openPolygon() {
        exitAnimIfNeeded();
        if (polygonView == null) {
            toast(Strings.get("toast.polygon_panel_missing"));
            return;
        }
        polygonView.reset();
        polygonView.setVisibility(View.VISIBLE);
    }

    private void openExportMenu() {
        final String[] items = {
                Strings.get("export.scene_json"),
                Strings.get("export.model_obj"),
                Strings.get("export.model_glb"),
                Strings.get("export.anim_mp4"),
                Strings.get("export.frame_png"),
        };
        new AlertDialog.Builder(this)
                .setTitle(Strings.get("dialog.export_title"))
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) exportScene();
                        else if (which == 1) exportModel(false);
                        else if (which == 2) exportModel(true);
                        else if (which == 3) openExportOptionsDialog();
                        else openPngExportOptionsDialog();
                    }
                })
                .setNegativeButton(Strings.get("dialog.cancel"), null)
                .show();
    }

    private void exportModel(final boolean glb) {
        final java.util.ArrayList<String> names = new java.util.ArrayList<String>();
        final java.util.ArrayList<MeshData> meshes = new java.util.ArrayList<MeshData>();
        final java.util.ArrayList<Mat4> mats = new java.util.ArrayList<Mat4>();
        int n = editorView.visitExportMeshes(new EditorView.MeshVisitor() {
            @Override
            public void visit(String name, MeshData mesh, Mat4 world) {
                names.add(name);
                meshes.add(mesh);
                mats.add(world);
            }
        });
        if (n == 0) {
            toast(Strings.get("toast.export_no_models"));
            return;
        }
        try {
            byte[] bytes = glb
                    ? ModelExporter.exportGlb(names, meshes, mats)
                    : ModelExporter.exportObj(names, meshes, mats);
            if (bytes == null || bytes.length == 0) {
                toast(Strings.get("toast.export_empty"));
                return;
            }
            String fileName = glb ? "xyz3d-model.glb" : "xyz3d-model.obj";
            saveToDownloads(fileName, glb ? "model/gltf-binary" : "text/plain", bytes);
            toast(Strings.format("toast.export_objects", Integer.valueOf(n), fileName));
        } catch (Throwable t) {
            toast(Strings.format("toast.export_failed", t.getMessage()));
        }
    }

    private void saveToDownloads(String fileName, String mime, byte[] bytes) throws Exception {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new IllegalStateException("无法创建文件");
            OutputStream os = getContentResolver().openOutputStream(uri);
            if (os == null) throw new IllegalStateException("无法写入文件");
            try {
                os.write(bytes);
            } finally {
                os.close();
            }
            cv.clear();
            cv.put(MediaStore.MediaColumns.IS_PENDING, 0);
            getContentResolver().update(uri, cv, null, null);
        } else {
            java.io.File dir = getExternalFilesDir(null);
            java.io.File f = new java.io.File(dir, fileName);
            FileOutputStream out = new FileOutputStream(f);
            try {
                out.write(bytes);
            } finally {
                out.close();
            }
        }
    }

    private View.OnClickListener addClick(final int type) {
        return new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exitAnimIfNeeded();
                addPrimitive(type);
                refreshAll();
                scheduleSave();
            }
        };
    }

    /* ---------------------------------------------------------------- 物体列表 */

    private View buildChips() {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);

        chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setGravity(Gravity.CENTER_VERTICAL);
        chipRow.setPadding(dp(10), dp(6), dp(10), dp(6));

        scroll.addView(chipRow);
        return scroll;
    }

    private void rebuildChips() {
        chipRow.removeAllViews();
        for (int i = 0; i < model.objects.size(); i++) {
            final SceneObject o = model.objects.get(i);
            boolean sel = o.id == model.selectedId;
            TextView chip = makeButton(o.name, sel, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    editorView.requestSelect(o.id);
                }
            });
            chipRow.addView(chip, btnParams());
        }
        if (model.objects.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(Strings.get("scene.empty_hint"));
            empty.setTextColor(DIMMED);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            empty.setPadding(dp(4), dp(4), dp(4), dp(4));
            chipRow.addView(empty);
        }
    }

    /* ---------------------------------------------------------------- 属性面板 */

    private View buildInspector() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(PANEL);
        wrap.setPadding(dp(10), dp(8), dp(10), dp(12));

        statusView = new TextView(this);
        statusView.setTextColor(DIMMED);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        statusView.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
        statusView.setPadding(0, 0, 0, dp(6));
        wrap.addView(statusView);

        // 动画面板（时间轴 + 按钮）：只有动画模式才显示
        animPanel = buildAnimPanel();
        animPanel.setVisibility(View.GONE);
        wrap.addView(animPanel);

        inspector = new LinearLayout(this);
        inspector.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(inspector);

        rebuildInspector();
        return wrap;
    }

    private void rebuildInspector() {
        commitPendingFieldUndo(); // 面板重建前先把输入框这一轮编辑落成一步撤销，避免快照/顺序丢失
        inspector.removeAllViews();
        meshInfoView = null;
        SceneObject o = model.selected();
        if (o == null) {
            TextView empty = new TextView(this);
            empty.setText(Strings.get("inspector.no_selection"));
            empty.setTextColor(DIMMED);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            inspector.addView(empty);
            return;
        }

        // 位置 X/Y/Z
        LinearLayout posRow = new LinearLayout(this);
        posRow.setOrientation(LinearLayout.HORIZONTAL);
        posRow.setGravity(Gravity.CENTER_VERTICAL);
        posRow.addView(label(Strings.get("inspector.position")));
        for (int i = 0; i < 3; i++) {
            posFields[i] = makeNumberField(i, true);
            posRow.addView(posFields[i], fieldParams());
        }
        inspector.addView(posRow);

        // 缩放 X/Y/Z
        LinearLayout scaleRow = new LinearLayout(this);
        scaleRow.setOrientation(LinearLayout.HORIZONTAL);
        scaleRow.setGravity(Gravity.CENTER_VERTICAL);
        scaleRow.addView(label(Strings.get("inspector.scale")));
        for (int i = 0; i < 3; i++) {
            scaleFields[i] = makeNumberField(i, false);
            scaleRow.addView(scaleFields[i], fieldParams());
        }
        inspector.addView(scaleRow);

        // 快捷配色
        LinearLayout colorRow = new LinearLayout(this);
        colorRow.setOrientation(LinearLayout.HORIZONTAL);
        colorRow.setGravity(Gravity.CENTER_VERTICAL);
        colorRow.addView(label(Strings.get("inspector.color")));
        int[] palette = { 0xD8FF3E, 0xF3F0E8, 0x7E8896, 0x39C0B9, 0xF8703C };
        for (int i = 0; i < palette.length; i++) {
            final int rgb = palette[i];
            TextView sw = new TextView(this);
            sw.setBackground(toSwatch(rgb));
            sw.setContentDescription(Strings.get("inspector.color"));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(30), dp(24));
            lp.rightMargin = dp(8);
            sw.setLayoutParams(lp);
            sw.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    SceneObject sel = model.selected();
                    if (sel == null) return;
                    Vec3 nv = SceneModel.rgbToVec(rgb);
                    if (nv.x == sel.color.x && nv.y == sel.color.y && nv.z == sel.color.z) return;
                    recordUndo("颜色");
                    sel.color = nv;
                    scheduleSave();
                }
            });
            colorRow.addView(sw);
        }
        inspector.addView(colorRow);

        // 材质：程序化生成（不用贴图文件），点一下直接换
        LinearLayout matRow = new LinearLayout(this);
        matRow.setOrientation(LinearLayout.HORIZONTAL);
        matRow.setGravity(Gravity.CENTER_VERTICAL);
        matRow.addView(label(Strings.get("inspector.material")));
        for (int i = 0; i < 4; i++) {
            final int mat = i;
            TextView b = makeButton(materialLabel(mat), o.material == mat, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    SceneObject sel = model.selected();
                    if (sel == null) return;
                    if (sel.material != mat) {
                        recordUndo("材质");
                        sel.material = mat;
                        scheduleSave();
                    }
                    rebuildInspector();
                }
            });
            matRow.addView(b, btnParams());
        }
        inspector.addView(matRow);

        // 图片贴图：三平面投影采样，任何网格都能贴，不需要 UV
        LinearLayout texRow = new LinearLayout(this);
        texRow.setOrientation(LinearLayout.HORIZONTAL);
        texRow.setGravity(Gravity.CENTER_VERTICAL);
        texRow.addView(label(Strings.get("inspector.texture")));
        boolean hasTexture = o.textureName != null && o.textureName.length() > 0;
        texRow.addView(makeButton(Strings.get("inspector.pick_texture"), hasTexture, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickTexture();
            }
        }), btnParams());
        if (hasTexture) {
            texRow.addView(makeButton(Strings.get("inspector.clear_texture"), false, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    clearTexture();
                }
            }), btnParams());
        }
        inspector.addView(texRow);

        // 网格信息：只有被编辑过（挤出/拖点/旋转体）的物体才有
        meshInfoView = new TextView(this);
        meshInfoView.setTextColor(DIMMED);
        meshInfoView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        meshInfoView.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
        meshInfoView.setPadding(0, dp(4), 0, 0);
        inspector.addView(meshInfoView);
        updateMeshInfo();

        syncInspectorValues();
    }

    private void updateMeshInfo() {
        if (meshInfoView == null) return;
        SceneObject o = model.selected();
        if (o == null || o.mesh == null) {
            meshInfoView.setText("");
            return;
        }
        meshInfoView.setText(Strings.format("inspector.mesh_info",
                Integer.valueOf(o.mesh.vertexCount()), Integer.valueOf(o.mesh.triangleCount()))
                + (editorView.editState.inEditMode() ? Strings.get("inspector.modeling") : ""));
    }

    /**
     * 属性面板数字框（v0.16 起接场景撤销）：
     * 输入仍然即时生效（保持旧手感），但撤销不逐字符记 —— 首次有效改动前抓场景快照，
     * 失焦 / 键盘完成 / 点别处（dispatchTouchEvent）/ 其他可撤销操作前才作为一步入栈。
     */
    private EditText makeNumberField(final int axis, final boolean isPosition) {
        final EditText et = new EditText(this);
        et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                | android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        et.setTextColor(FG);
        et.setBackground(toFieldBg());
        et.setPadding(dp(6), dp(4), dp(6), dp(4));
        et.setSingleLine(true);
        et.setImeOptions(EditorInfo.IME_ACTION_DONE);
        // 键盘「完成 / 回车」：提交这一轮编辑并收起焦点（失焦走同一个提交，重复调用无副作用）
        et.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_DONE
                        || actionId == EditorInfo.IME_ACTION_GO
                        || actionId == EditorInfo.IME_ACTION_SEND
                        || actionId == EditorInfo.IME_ACTION_NEXT
                        || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                        && event.getAction() == KeyEvent.ACTION_DOWN)) {
                    commitPendingFieldUndo();
                    if (v != null) v.clearFocus();
                    return true;
                }
                return false;
            }
        });
        // 失焦：这一轮输入结束，落成一步撤销
        et.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                if (!hasFocus) commitPendingFieldUndo();
            }
        });
        et.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (updatingUi) return;
                SceneObject o = model.selected();
                if (o == null) return;
                float v;
                try {
                    v = Float.parseFloat(s.toString());
                } catch (Exception e) {
                    return;
                }
                float old;
                if (isPosition) {
                    old = axis == 0 ? o.position.x : (axis == 1 ? o.position.y : o.position.z);
                } else {
                    old = axis == 0 ? o.scale.x : (axis == 1 ? o.scale.y : o.scale.z);
                }
                if (v == old) return; // 值没变（含清空/半截输入等中间态）：不记撤销、不重复写
                // 本轮输入首次有效改动前抓快照；后续字符继续沿用同一份（连续输入只记一步）
                beginFieldUndo(et, isPosition ? "修改位置" : "修改缩放");
                if (isPosition) {
                    if (axis == 0) o.position = new Vec3(v, o.position.y, o.position.z);
                    if (axis == 1) o.position = new Vec3(o.position.x, v, o.position.z);
                    if (axis == 2) o.position = new Vec3(o.position.x, o.position.y, v);
                } else {
                    if (axis == 0) o.scale = new Vec3(v, o.scale.y, o.scale.z);
                    if (axis == 1) o.scale = new Vec3(o.scale.x, v, o.scale.z);
                    if (axis == 2) o.scale = new Vec3(o.scale.x, o.scale.y, v);
                }
                scheduleSave();
            }
        });
        return et;
    }

    private void syncInspectorValues() {
        SceneObject o = model.selected();
        if (o == null) return;
        updatingUi = true;
        try {
            float[] p = { o.position.x, o.position.y, o.position.z };
            for (int i = 0; i < 3; i++) {
                if (posFields[i] != null && posFields[i].getText().toString().length() == 0
                        || posFields[i] != null && !posFields[i].hasFocus()) {
                    posFields[i].setText(fmt(p[i]));
                }
            }
            float[] s = { o.scale.x, o.scale.y, o.scale.z };
            for (int i = 0; i < 3; i++) {
                if (scaleFields[i] != null && !scaleFields[i].hasFocus()) {
                    scaleFields[i].setText(fmt(s[i]));
                }
            }
        } finally {
            updatingUi = false;
        }
    }

    private static String fmt(float v) {
        return (Math.round(v * 100f) / 100f) + "";
    }

    /* ---------------------------------------------------------------- 回调 */

    @Override
    public void onSelectionChanged() {
        rebuildChips();
        rebuildInspector();
        updateStatus();
        updateAnimUi();
    }

    @Override
    public void onObjectMoved() {
        syncInspectorValues();
        scheduleSave();
    }

    @Override
    public void onMeshEdited() {
        updateMeshInfo();
        updateStatus();
        scheduleSave();
    }

    @Override
    public void onEditStateChanged() {
        // 进入/退出建模模式时顶栏要整套换掉；只改选中态就只更新样式
        boolean editing = editorView.editState.inEditMode();
        if (topBar != null && editing != (btnFace != null)) {
            fillTopBar();
        }
        syncEditButtons();
        updateMeshInfo();
        updateStatus();
    }

    @Override
    public void onAnimationChanged() {
        updateAnimUi();
        updateStatus();
        // 播放/退出动画会改物体显示姿态，属性面板里的位置/缩放数值要跟着变
        syncInspectorValues();
    }

    @Override
    public void onAnimationEdited() {
        updateAnimUi();
        scheduleSave();
    }

    /* ---------------------------------------------------------------- 场景撤销的界面侧（v0.16） */

    /**
     * 记录一步场景撤销（先提交输入框里尚未落栈的编辑，保证撤销顺序与操作顺序一致）。
     * 所有直接改 model / 选中物体字段的地方在改动前调用。
     */
    private void recordUndo(String label) {
        commitPendingFieldUndo();
        if (editorView != null) editorView.recordUndo(label);
    }

    /**
     * 输入框撤销会话入口：本次会话首次有效改动前抓快照（此时模型还没被改）。
     * 换到另一个输入框而上一轮还没提交时，先落栈再开新会话。
     */
    private void beginFieldUndo(EditText field, String label) {
        if (fieldUndoSnapshot != null && fieldUndoField != field) {
            commitPendingFieldUndo();
        }
        if (fieldUndoSnapshot == null) {
            fieldUndoSnapshot = editorView == null ? null : editorView.captureUndoSnapshot();
            fieldUndoField = field;
            fieldUndoChanged = false;
            fieldUndoLabel = label;
        }
        fieldUndoChanged = true;
    }

    /** 把输入框这一轮编辑落成一步撤销（失焦/回车/点别处/其他可撤销操作/重建面板前调用）；没改动不入栈 */
    private void commitPendingFieldUndo() {
        Object snap = fieldUndoSnapshot;
        boolean changed = fieldUndoChanged;
        String label = fieldUndoLabel;
        fieldUndoSnapshot = null;
        fieldUndoField = null;
        fieldUndoChanged = false;
        fieldUndoLabel = null;
        if (snap != null && changed && editorView != null) {
            editorView.commitUndoSnapshot(snap, label == null ? "属性" : label);
        }
    }

    /** 丢弃未提交的输入框快照（整场景被替换时用，避免旧场景快照落进新场景的撤销栈） */
    private void discardPendingFieldUndo() {
        fieldUndoSnapshot = null;
        fieldUndoField = null;
        fieldUndoChanged = false;
        fieldUndoLabel = null;
    }

    /** 整场景被替换：丢弃未提交快照 + 清撤销/重做/动画历史与建模态（EditorView.onSceneReplaced） */
    private void replaceSceneState() {
        discardPendingFieldUndo();
        if (editorView != null) editorView.onSceneReplaced();
    }

    /** 顶栏/历史面板：撤销一步；announceSuccess=true 时成功也 toast（历史面板用） */
    private void doSceneUndo(boolean announceSuccess) {
        commitPendingFieldUndo(); // 正在输入的数字框：先把这轮编辑落成一步，再撤销它
        if (editorView.undoMesh()) {
            onHistoryApplied();
            if (announceSuccess) toast(Strings.get("toast.undone"));
        } else {
            toast(Strings.get("toast.no_undo"));
        }
    }

    /** 顶栏/历史面板：重做一步；announceSuccess=true 时成功也 toast（历史面板用） */
    private void doSceneRedo(boolean announceSuccess) {
        commitPendingFieldUndo();
        if (editorView.redoMesh()) {
            onHistoryApplied();
            if (announceSuccess) toast(Strings.get("toast.redone"));
        } else {
            toast(Strings.get("toast.no_redo"));
        }
    }

    /**
     * 撤销/重做后的统一刷新：贴图按文件名重新挂回内存（撤销贴图/清贴图可能换掉字节），
     * 物体条/属性面板/状态栏重建，再排一次自动存盘；EditorView 已同步通知选中/网格/建模态。
     */
    private void onHistoryApplied() {
        TextureStore.attachAll(this, model.objects);
        refreshAll();
        scheduleSave();
    }

    /**
     * 触摸分发前置（v0.16）：点到正在编辑的数字框之外（3D 视图、按钮、别的输入框…）时，
     * 先把输入框这一轮改动落成一步撤销，再让正常点击/拖拽去记录后续步骤，保证栈顺序正确。
     * 点在同一个数字框内（移动光标/继续输入）不提交，仍算同一轮编辑。
     */
    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev != null && ev.getActionMasked() == MotionEvent.ACTION_DOWN && fieldUndoSnapshot != null) {
            View f = fieldUndoField;
            if (f == null || !touchInsideView(f, ev.getRawX(), ev.getRawY())) {
                commitPendingFieldUndo();
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    private static boolean touchInsideView(View v, float rawX, float rawY) {
        if (v == null) return false;
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        return rawX >= loc[0] && rawX < loc[0] + v.getWidth()
                && rawY >= loc[1] && rawY < loc[1] + v.getHeight();
    }

    private void refreshAll() {
        rebuildChips();
        rebuildInspector();
        updateStatus();
    }

    private void updateStatus() {
        SceneObject o = model.selected();
        EditState st = editorView.editState;
        StringBuilder sb = new StringBuilder();
        if (editorView.inAnimMode()) sb.append(Strings.get("status.anim_mode"));
        sb.append(Strings.format("status.project", currentProjectName()));
        sb.append(Strings.format("status.scene",
                Integer.valueOf(model.objects.size()), Integer.valueOf(sceneTriangleCount())));
        if (o != null) sb.append(Strings.format("status.selected", o.name));

        if (!st.inEditMode()) {
            sb.append(Strings.get("status.object_hint"));
        } else {
            if (st.sub == EditState.SUB_FACE) sb.append(Strings.get("status.mode_face"));
            else if (st.sub == EditState.SUB_EDGE) sb.append(Strings.get("status.mode_edge"));
            else sb.append(Strings.get("status.mode_vertex"));
            if (st.lockedAxis == 0) sb.append(Strings.format("status.lock_axis", "X"));
            if (st.lockedAxis == 1) sb.append(Strings.format("status.lock_axis", "Y"));
            if (st.lockedAxis == 2) sb.append(Strings.format("status.lock_axis", "Z"));
            if (st.sub == EditState.SUB_FACE) {
                if (st.hasFace() && o != null && o.mesh != null) {
                    Vec3 n = EditMesh.faceNormal(o.mesh, st.faceTris);
                    sb.append(Strings.format("status.face_normal",
                            fmt(n.x), fmt(n.y), fmt(n.z)));
                    sb.append(Strings.get("status.face_drag"));
                } else {
                    sb.append(Strings.get("status.face_hint"));
                }
            } else if (st.sub == EditState.SUB_EDGE) {
                if (st.hasEdge()) {
                    sb.append(Strings.get("status.edge_drag"));
                } else {
                    sb.append(Strings.get("status.edge_hint"));
                }
            } else {
                if (st.hasVertex() && o != null && o.mesh != null && st.vertIndex < o.mesh.vertexCount()) {
                    Vec3 v = o.mesh.vertex(st.vertIndex);
                    sb.append(Strings.format("status.vertex_pos",
                            fmt(v.x), fmt(v.y), fmt(v.z)));
                    sb.append(Strings.get("status.vertex_drag"));
                } else {
                    sb.append(Strings.get("status.vertex_hint"));
                }
            }
        }
        statusView.setText(sb.toString());
    }

    /* ---------------------------------------------------------------- 导入模型 */

    private void openImportPicker() {
        try {
            Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
            intent.setType("*/*");
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(intent, REQ_IMPORT);
        } catch (Throwable t) {
            toast(Strings.format("toast.picker_failed", t.getMessage()));
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK) return;
        if (requestCode == REQ_TEXTURE) {
            if (data != null && data.getData() != null) importTextureFromUri(data.getData());
            return;
        }
        if (requestCode == REQ_IMPORT_SCENE) {
            if (data != null && data.getData() != null) importSceneFromUri(data.getData());
            return;
        }
        if (requestCode != REQ_IMPORT) return;
        if (data == null || data.getData() == null) return;
        importFromUri(data.getData());
    }

    /**
     * 读文件 + 解析都放后台线程：几 MB 的 GLB 在 UI 线程解析会把界面卡死。
     * 解析完回 UI 线程再放进场景。
     * v0.13：显示不可取消的导入进度对话框 —— 读取文件（按字节）→ 解析几何 → 焊接网格，
     * 进度回调只更新对话框文字，绝不改变导入结果；任何失败先关框再 toast 原因。
     */
    private void importFromUri(final Uri uri) {
        final String name = displayName(uri);
        if (statusView != null) statusView.setText(Strings.format("status.importing", name));
        final long totalSize = queryFileSize(uri);
        showImportProgress(totalSize > 0
                ? Strings.format("dialog.import_msg", Strings.get("import.stage_read"),
                        Integer.valueOf(0))
                : Strings.get("import.stage_read"));
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    // 读文件进度：按字节百分比，后台线程节流 post 到 UI
                    final long[] lastReadPost = new long[] { 0L };
                    ReadProgress readProgress = new ReadProgress() {
                        @Override
                        public void onRead(final int done, final long total) {
                            long now = android.os.SystemClock.uptimeMillis();
                            if (total > 0 && done < total && now - lastReadPost[0] < 60) return;
                            lastReadPost[0] = now;
                            final int pct = total > 0
                                    ? (int) Math.min(100L, (long) done * 100L / total) : -1;
                            handler.post(new Runnable() {
                                @Override
                                public void run() {
                                    setImportMessage("import.stage_read", pct);
                                }
                            });
                        }
                    };
                    byte[] bytes = readAllBytes(uri, totalSize, readProgress);

                    // 解析/焊接进度：ModelImporter 已按整数百分比节流，这里再按时间合并 post
                    final long[] lastParsePost = new long[] { 0L };
                    final int[] lastStage = new int[] { -1 };
                    ModelImporter.Progress progress = new ModelImporter.Progress() {
                        @Override
                        public void onProgress(final int stage, final int done, final int total) {
                            long now = android.os.SystemClock.uptimeMillis();
                            boolean force = stage != lastStage[0] || done >= total;
                            if (!force && now - lastParsePost[0] < 60) return;
                            lastStage[0] = stage;
                            lastParsePost[0] = now;
                            handler.post(new Runnable() {
                                @Override
                                public void run() {
                                    updateImportProgress(stage, done, total);
                                }
                            });
                        }
                    };
                    // v0.16：统一走 importRigged —— 无 skin 的 OBJ/GLB/无骨架模型结果与旧 importBytes 一致；
                    // 带 skin 的 GLB 会同时带回 Skeleton + RigAnim（权重按顶点下标一一对应），一并挂到新物体上。
                    final ModelImporter.RiggedImport imported = ModelImporter.importRigged(bytes, name, progress);
                    final MeshData mesh = imported.mesh;
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            dismissImportProgress();
                            exitAnimIfNeeded();
                            commitPendingFieldUndo(); // 输入框未提交的编辑先落栈，保证「导入模型」快照在它之后
                            if (editorView.addImportedMesh(mesh, imported.rig, imported.anim)) {
                                toast(Strings.format("toast.imported", name,
                                        Integer.valueOf(mesh.triangleCount())));
                                refreshAll();
                                scheduleSave();
                            } else {
                                toast(Strings.get("toast.import_failed_empty"));
                                updateStatus();
                            }
                        }
                    });
                } catch (final Throwable t) {
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            dismissImportProgress();
                            String msg = t.getMessage();
                            if (msg == null || msg.length() == 0) msg = t.getClass().getSimpleName();
                            toast(Strings.format("toast.import_failed", msg));
                            updateStatus();
                        }
                    });
                }
            }
        }).start();
    }

    /** 读文件字节进度回调：done 已读字节，total 文件总字节（未知时 <= 0，调用方不显示百分比） */
    private interface ReadProgress {
        void onRead(int done, long total);
    }

    /** 读文件大小（字节）；ContentResolver 拿不到就返回 -1（进度只显示阶段名，不算百分比） */
    private long queryFileSize(Uri uri) {
        try {
            Cursor c = getContentResolver().query(uri,
                    new String[] { OpenableColumns.SIZE }, null, null, null);
            if (c != null) {
                try {
                    if (c.moveToFirst()) {
                        int col = c.getColumnIndex(OpenableColumns.SIZE);
                        if (col >= 0 && !c.isNull(col)) return c.getLong(col);
                    }
                } finally {
                    c.close();
                }
            }
        } catch (Throwable ignored) {
            // 拿不到大小不影响导入，只是不显示百分比
        }
        return -1L;
    }

    /** 弹出不可取消的导入进度框；拿不到大小/进度时只显示阶段文案 */
    private void showImportProgress(String message) {
        dismissImportProgress();
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle(Strings.get("dialog.import_title"));
        b.setMessage(message);
        b.setCancelable(false);
        importDialog = b.create();
        try {
            importDialog.show();
        } catch (Throwable ignored) {
            importDialog = null;
        }
    }

    private void dismissImportProgress() {
        if (importDialog != null) {
            try {
                importDialog.dismiss();
            } catch (Throwable ignored) {
                // 已经关了就算了
            }
            importDialog = null;
        }
    }

    /** 更新导入进度框文字：percent < 0 表示只显示阶段名（拿不到总大小时） */
    private void setImportMessage(String stageKey, int percent) {
        if (importDialog == null) return;
        String msg = percent < 0 ? Strings.get(stageKey)
                : Strings.format("dialog.import_msg", Strings.get(stageKey),
                        Integer.valueOf(percent));
        try {
            importDialog.setMessage(msg);
        } catch (Throwable ignored) {
            // 对话框没了就算了
        }
    }

    /** 解析/焊接阶段进度（ModelImporter 的 stage + 百分比）→ 对话框文字 */
    private void updateImportProgress(int stage, int done, int total) {
        String stageKey;
        if (stage == ModelImporter.STAGE_PARSE) {
            stageKey = "import.stage_parse";
        } else if (stage == ModelImporter.STAGE_WELD) {
            stageKey = "import.stage_weld";
        } else {
            return;
        }
        int pct = total > 0
                ? Math.max(0, Math.min(100, (int) ((long) done * 100L / total))) : -1;
        setImportMessage(stageKey, pct);
    }

    /** 旧签名保留给工程 JSON 导入等调用方：不带进度、不限已知大小 */
    private byte[] readAllBytes(Uri uri) throws Exception {
        return readAllBytes(uri, -1L, null);
    }

    /**
     * 读文件字节；totalSize > 0 时按整数百分比回调读取进度（节流、只在变化时回调），
     * 读完后补一次 100%。totalSize <= 0 表示大小未知，不回调进度。
     */
    private byte[] readAllBytes(Uri uri, long totalSize, ReadProgress cb) throws Exception {
        InputStream in = getContentResolver().openInputStream(uri);
        if (in == null) throw new IllegalArgumentException("读不到这个文件");
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int total = 0;
            int lastPct = -1;
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > MAX_IMPORT_BYTES) throw new IllegalArgumentException("文件太大（超过 24MB）");
                out.write(buf, 0, n);
                if (cb != null && totalSize > 0) {
                    int pct = (int) Math.min(99L, (long) total * 100L / totalSize);
                    if (pct != lastPct) {
                        lastPct = pct;
                        notifyRead(cb, total, totalSize);
                    }
                }
            }
            if (cb != null && totalSize > 0) notifyRead(cb, total, totalSize);
            return out.toByteArray();
        } finally {
            try {
                in.close();
            } catch (Exception ignored) {
                // 关不掉也无所谓，读已经结束了
            }
        }
    }

    /** 读取进度回调包一层异常隔离：展示层出问题不能打断读文件 */
    private static void notifyRead(ReadProgress cb, int done, long total) {
        try {
            cb.onRead(done, total);
        } catch (RuntimeException ignored) {
            // 进度回调只做展示
        }
    }

    private String displayName(Uri uri) {
        try {
            Cursor c = getContentResolver().query(uri,
                    new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null);
            if (c != null) {
                try {
                    if (c.moveToFirst()) {
                        String n = c.getString(0);
                        if (n != null && n.length() > 0) return n;
                    }
                } finally {
                    c.close();
                }
            }
        } catch (Throwable ignored) {
            // 拿不到名字就用 URI 末段，不值得为它报错
        }
        String last = uri.getLastPathSegment();
        return last == null ? "model" : last;
    }

    /* ---------------------------------------------------------------- 图片贴图 */

    private void pickTexture() {
        if (model.selected() == null) {
            toast(Strings.get("toast.select_object"));
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("image/*");
            startActivityForResult(intent, REQ_TEXTURE);
        } catch (Throwable t) {
            toast(Strings.get("toast.texture_failed"));
        }
    }

    /** 解码/缩放/存盘都放后台线程：一张大图在 UI 线程解会把界面卡住 */
    private void importTextureFromUri(final Uri uri) {
        final SceneObject target = model.selected();
        if (target == null) return;
        final int targetId = target.id;
        toast(Strings.get("toast.texture_loading"));
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String name = TextureStore.importFrom(EditorActivity.this, uri);
                final byte[] data = name == null ? null : TextureStore.load(EditorActivity.this, name);
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        SceneObject sel = model.byId(targetId);
                        if (name == null || data == null || sel == null) {
                            toast(Strings.get("toast.texture_failed"));
                            return;
                        }
                        recordUndo("贴图");
                        sel.textureName = name;
                        sel.texture = data;
                        // 采样色会乘物体颜色：置白才能看到图片本来的颜色
                        sel.color = new Vec3(1f, 1f, 1f);
                        rebuildInspector();
                        scheduleSave();
                        toast(Strings.format("toast.texture_applied", sel.name));
                    }
                });
            }
        }).start();
    }

    private void clearTexture() {
        SceneObject o = model.selected();
        if (o == null) {
            toast(Strings.get("toast.select_object"));
            return;
        }
        if (o.texture != null || o.textureName != null) {
            recordUndo("清除贴图");
            o.texture = null;
            o.textureName = null;
        }
        rebuildInspector();
        scheduleSave();
        toast(Strings.get("toast.texture_cleared"));
    }

    /* ---------------------------------------------------------------- 布尔运算 */

    /** 把某个物体的网格烘成世界坐标（布尔运算/导出用；内置原语会先转成可编辑网格） */
    private MeshData worldMeshOf(SceneObject o) {
        if (o == null) return null;
        if (o.mesh == null && !editorView.ensureEditable(o)) return null;
        if (o.mesh == null || o.mesh.triangleCount() == 0) return null;
        Mat4 m = o.matrix();
        float[] src = o.mesh.pos;
        float[] pos = new float[src.length];
        for (int i = 0; i + 2 < src.length; i += 3) {
            Vec3 v = m.transformPoint(new Vec3(src[i], src[i + 1], src[i + 2]));
            pos[i] = v.x;
            pos[i + 1] = v.y;
            pos[i + 2] = v.z;
        }
        return new MeshData(pos, o.mesh.tri);
    }

    /** 布尔入口：先用当前选中物体当 A，再挑一个 B，然后选运算和精度 */
    private void openBooleanMenu() {
        exitAnimIfNeeded();
        final SceneObject a = model.selected();
        if (a == null) {
            toast(Strings.get("toast.select_object"));
            return;
        }
        final java.util.ArrayList<SceneObject> others = new java.util.ArrayList<SceneObject>();
        for (int i = 0; i < model.objects.size(); i++) {
            SceneObject o = model.objects.get(i);
            if (o.id != a.id) others.add(o);
        }
        if (others.size() == 0) {
            toast(Strings.get("toast.boolean_need_two"));
            return;
        }
        String[] names = new String[others.size()];
        for (int i = 0; i < others.size(); i++) names[i] = others.get(i).name;
        new AlertDialog.Builder(this)
                .setTitle(Strings.format("dialog.boolean_pick", a.name))
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        openBooleanOp(a, others.get(which));
                    }
                })
                .setNegativeButton(Strings.get("dialog.cancel"), null)
                .show();
    }

    private void openBooleanOp(final SceneObject a, final SceneObject b) {
        final int[] ops = { BooleanMesh.UNION, BooleanMesh.SUBTRACT, BooleanMesh.INTERSECT };
        String[] labels = {
                Strings.get("boolean.union"),
                Strings.get("boolean.subtract"),
                Strings.get("boolean.intersect"),
        };
        new AlertDialog.Builder(this)
                .setTitle(Strings.format("dialog.boolean_op", a.name, b.name))
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        openBooleanResolution(a, b, ops[which]);
                    }
                })
                .setNegativeButton(Strings.get("dialog.cancel"), null)
                .show();
    }

    private void openBooleanResolution(final SceneObject a, final SceneObject b, final int op) {
        // 分辨率是每轴采样点数，夹在 32..96（BooleanMesh 自己也会夹）
        final int[] resolutions = { 48, 64, 96 };
        String[] labels = {
                Strings.get("boolean.res_low"),
                Strings.get("boolean.res_mid"),
                Strings.get("boolean.res_high"),
        };
        new AlertDialog.Builder(this)
                .setTitle(Strings.get("dialog.boolean_res"))
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        runBoolean(a, b, op, resolutions[which]);
                    }
                })
                .setNegativeButton(Strings.get("dialog.cancel"), null)
                .show();
    }

    /**
     * 实际跑布尔：世界坐标网格 → 后台线程算 → 回 UI 线程替换物体。
     * 结果替代 A（保留名字/贴图/颜色），B 被并进去后删除；完成后可以一键后悔。
     */
    private void runBoolean(final SceneObject a, final SceneObject b, final int op, final int resolution) {
        final MeshData meshA = worldMeshOf(a);
        final MeshData meshB = worldMeshOf(b);
        if (meshA == null || meshB == null || meshA.triangleCount() == 0 || meshB.triangleCount() == 0) {
            toast(Strings.get("toast.boolean_empty"));
            return;
        }
        final String before = model.toJson();
        final int selectedBefore = model.selectedId;
        toast(Strings.get("toast.boolean_running"));
        new Thread(new Runnable() {
            @Override
            public void run() {
                final MeshData[] out = new MeshData[1];
                final Throwable[] err = new Throwable[1];
                try {
                    out[0] = BooleanMesh.apply(meshA, meshB, op, resolution);
                } catch (Throwable t) {
                    err[0] = t;
                }
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (err[0] != null) {
                            String msg = err[0].getMessage();
                            if (msg == null || msg.length() == 0) msg = err[0].getClass().getSimpleName();
                            toast(Strings.format("toast.boolean_failed", msg));
                            return;
                        }
                        final MeshData result = out[0];
                        if (result == null || result.triangleCount() == 0) {
                            toast(Strings.get("toast.boolean_empty"));
                            return;
                        }
                        a.mesh = result;
                        a.meshVersion++;
                        a.type = SceneObject.TYPE_CUSTOM;
                        a.position = new Vec3(0f, 0f, 0f);
                        a.rotation = new Vec3(0f, 0f, 0f);
                        a.scale = new Vec3(1f, 1f, 1f);
                        // v0.14：布尔结果换掉了网格拓扑，旧权重失效 → 有骨架就重新 autoBind + 刷新蒙皮
                        if (a.rig != null) {
                            try {
                                a.rig.autoBind(a.mesh);
                            } catch (Throwable ignored) {
                                // 绑定失败不影响布尔结果
                            }
                            try {
                                a.skinnedMesh = a.rig.deform(a.mesh);
                            } catch (Throwable ignored) {
                                a.skinnedMesh = null;
                            }
                            a.rigPoseVersion++;
                        }
                        model.objects.remove(b);
                        model.selectedId = a.id;
                        // 场景结构变了：丢弃未提交输入快照、清撤销栈/动画状态并统一刷新骨架蒙皮
                        replaceSceneState();
                        refreshAll();
                        scheduleSave();
                        new AlertDialog.Builder(EditorActivity.this)
                                .setTitle(Strings.get("dialog.boolean_done"))
                                .setMessage(Strings.format("toast.boolean_done",
                                        Integer.valueOf(result.triangleCount())))
                                .setPositiveButton(Strings.get("dialog.keep"), null)
                                .setNegativeButton(Strings.get("dialog.undo"), new DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(DialogInterface dialog, int which) {
                                        // 布尔会删掉 B，网格级撤销救不回来，这里直接回滚整个场景
                                        if (model.fromJson(before)) {
                                            model.selectedId = selectedBefore;
                                            TextureStore.attachAll(EditorActivity.this, model.objects);
                                            // 整场景回滚：丢弃未提交输入快照、重置动画/撤销状态并刷新骨架蒙皮
                                            replaceSceneState();
                                            refreshAll();
                                            scheduleSave();
                                        }
                                    }
                                })
                                .show();
                    }
                });
            }
        }).start();
    }

    /** 场景总三角面数：自定义网格精确算，内置原语用它的网格常量 */
    private int sceneTriangleCount() {
        int sum = 0;
        for (int i = 0; i < model.objects.size(); i++) {
            sum += trianglesOf(model.objects.get(i));
        }
        return sum;
    }

    private static int trianglesOf(SceneObject o) {
        if (o == null) return 0;
        if (o.mesh != null) return o.mesh.triangleCount();
        switch (o.type) {
            case SceneObject.TYPE_PLANE: return 2;
            case SceneObject.TYPE_SPHERE: return 22 * 22 * 2;   // Primitives.sphere(0.5f, 22)
            case SceneObject.TYPE_CYLINDER: return 20 * 6;      // 侧面 80 + 上下盖 40
            default: return 12;
        }
    }

    /* ---------------------------------------------------------------- 存取 */

    private void scheduleSave() {
        handler.removeCallbacks(autoSave);
        handler.postDelayed(autoSave, 700);
    }

    private void saveScene(boolean tellUser) {
        try {
            if (projects == null) return;
            String id = projects.currentId();
            if (id == null || projects.get(id) == null) {
                ProjectStore.Project p = projects.create(Strings.get("project.default_name"), editorView.sceneToJsonForSave());
                if (p == null) throw new IllegalStateException("无法创建工程");
                projects.setCurrentId(p.id);
                id = p.id;
            }
            String json = editorView.sceneToJsonForSave();
            if (!projects.writeScene(id, json)) throw new IllegalStateException("无法写入工程");
            if (tellUser) toast(Strings.get("toast.saved"));
        } catch (Exception e) {
            toast(Strings.format("toast.save_failed", e.getMessage()));
        }
    }

    /**
     * 导出场景 JSON 到手机「下载」目录，方便拿到外面用（例如发布到网站）。
     *
     * Android 10+ 走 MediaStore，不需要存储权限；更低版本退回到 App 外部目录。
     * 文件名固定，便于脚本/网站按固定路径读取。
     */
    private void exportScene() {
        String json;
        try {
            JSONObject root = new JSONObject(editorView.sceneToJsonForSave());
            JSONObject cam = new JSONObject();
            cam.put("yaw", Math.round(editorView.camera.yaw * 1000) / 1000.0);
            cam.put("pitch", Math.round(editorView.camera.pitch * 1000) / 1000.0);
            cam.put("distance", Math.round(editorView.camera.distance * 100) / 100.0);
            JSONObject target = new JSONObject();
            target.put("x", editorView.camera.target.x);
            target.put("y", editorView.camera.target.y);
            target.put("z", editorView.camera.target.z);
            cam.put("target", target);
            root.put("camera", cam);
            json = root.toString(2);
        } catch (JSONException e) {
            toast(Strings.get("toast.export_bad_scene"));
            return;
        }

        final String fileName = "xyz3d-scene.json";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
                cv.put(MediaStore.MediaColumns.MIME_TYPE, "application/json");
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                cv.put(MediaStore.MediaColumns.IS_PENDING, 1);

                Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) {
                    toast(Strings.get("toast.export_create_failed"));
                    return;
                }
                OutputStream os = getContentResolver().openOutputStream(uri);
                os.write(json.getBytes("UTF-8"));
                os.close();

                cv.clear();
                cv.put(MediaStore.MediaColumns.IS_PENDING, 0);
                getContentResolver().update(uri, cv, null, null);
                toast(Strings.format("toast.exported_download", fileName));
            } catch (Exception e) {
                toast(Strings.format("toast.export_failed", e.getMessage()));
            }
        } else {
            try {
                java.io.File dir = getExternalFilesDir(null);
                java.io.File f = new java.io.File(dir, fileName);
                FileOutputStream out = new FileOutputStream(f);
                out.write(json.getBytes("UTF-8"));
                out.close();
                toast(Strings.format("toast.exported_path", f.getAbsolutePath()));
            } catch (Exception e) {
                toast(Strings.format("toast.export_failed", e.getMessage()));
            }
        }
    }

    private boolean loadScene() {
        try {
            if (projects == null) return false;
            String id = projects.currentId();
            if (id == null) return false;
            String text = projects.readScene(id);
            if (text == null || text.length() == 0) return false;
            return model.fromJson(text);
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(autoSave);
        handler.removeCallbacks(glErrorWatch);
        handler.removeCallbacks(fpsTick);
        commitPendingFieldUndo(); // 离开界面前把输入框这一轮编辑落成一步撤销
        saveScene(false);
        editorView.onPause();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        editorView.onResume();
        updateStatus();
        handler.removeCallbacks(fpsTick);
        handler.postDelayed(fpsTick, 400);
    }

    /* ---------------------------------------------------------------- 语言 / overflow */

    /** 读语言偏好；读不到就按中文，别让启动挂在偏好上 */
    private int loadLang() {
        try {
            return getSharedPreferences(PREFS, MODE_PRIVATE).getInt(PREF_LANG, Strings.ZH);
        } catch (Throwable t) {
            return Strings.ZH;
        }
    }

    /**
     * 顶栏 overflow 菜单：低频入口都收进来（目前只有语言切换，后续贴图/布尔也会放这里）。
     * 对象/建模两套顶栏都挂了同一个按钮，点开都是这个菜单。
     */
    private void openOverflowMenu() {
        final String[] items = {
                Strings.get("project.manage"),
                Strings.isEn() ? Strings.get("lang.item_to_zh") : Strings.get("lang.item_to_en"),
                Strings.get("menu.pick_texture"),
                Strings.get("menu.clear_texture"),
                Strings.get("menu.boolean"),
                Strings.get("menu.rig"),
                Strings.get("menu.share"),
        };
        new AlertDialog.Builder(this)
                .setTitle(Strings.get("menu.title"))
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) openProjectMenu();
                        else if (which == 1) toggleLanguage();
                        else if (which == 2) pickTexture();
                        else if (which == 3) clearTexture();
                        else if (which == 4) openBooleanMenu();
                        else if (which == 5) openRigMenu();
                        else ShareApp.chooser(EditorActivity.this);
                    }
                })
                .setNegativeButton(Strings.get("dialog.cancel"), null)
                .show();
    }

    /* ---------------------------------------------------------------- 骨架操作（v0.14） */

    /** 骨架菜单：绑定 3 / 5 节、重新绑定权重、移除骨架；执行前先退出动画模式 */
    private void openRigMenu() {
        exitAnimIfNeeded();
        final String[] items = {
                Strings.get("rig.bind3"),
                Strings.get("rig.bind5"),
                Strings.get("rig.rebind"),
                Strings.get("rig.remove"),
        };
        new AlertDialog.Builder(this)
                .setTitle(Strings.get("dialog.rig_title"))
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        doRigOp(which);
                    }
                })
                .setNegativeButton(Strings.get("dialog.cancel"), null)
                .show();
    }

    /** 执行骨架操作：0/1=绑定 3/5 节，2=重新绑定权重，3=移除骨架；成功后刷新界面并存盘 */
    private void doRigOp(int which) {
        exitAnimIfNeeded();
        SceneObject sel = model.selected();
        if (sel == null) {
            toast(Strings.get("toast.rig_none"));
            return;
        }
        if (which == 0 || which == 1) {
            int bones = which == 0 ? 3 : 5;
            if (editorView.rigSelected(bones)) {
                int bound = (sel.rig == null) ? bones : sel.rig.bones.size();
                toast(Strings.format("toast.rig_bound", Integer.valueOf(bound)));
                refreshAll();
                scheduleSave();
                updateStatus();
            } else {
                toast(Strings.get("toast.rig_failed"));
            }
            return;
        }
        if (sel.rig == null) {
            toast(Strings.get("toast.rig_no_rig"));
            return;
        }
        if (which == 2) {
            if (editorView.rebindSelectedRig()) {
                toast(Strings.get("toast.rig_rebound"));
                refreshAll();
                scheduleSave();
                updateStatus();
            } else {
                toast(Strings.get("toast.rig_failed"));
            }
            return;
        }
        if (editorView.unrigSelected()) {
            toast(Strings.get("toast.rig_removed"));
            refreshAll();
            scheduleSave();
            updateStatus();
        } else {
            toast(Strings.get("toast.rig_failed"));
        }
    }

    /** overflow 按钮：和顶栏其它按钮同款样式，文案是 "⋯" */
    private View buildOverflowButton() {
        return makeButton(Strings.get("menu.more"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openOverflowMenu();
            }
        });
    }

    /** 切到另一种语言：存偏好 → 更新文案表 → recreate，界面全部重建后就是新语言 */
    private void toggleLanguage() {
        int next = Strings.isEn() ? Strings.ZH : Strings.EN;
        try {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt(PREF_LANG, next).apply();
        } catch (Throwable ignored) {
            // 存不进去只影响下次启动，这次照样切
        }
        Strings.setLang(next);
        recreate();
    }

    /* ---------------------------------------------------------------- 多工程（v0.11） */

    private String currentProjectName() {
        if (projects == null) return "";
        String id = projects.currentId();
        if (id == null) return "";
        ProjectStore.Project p = projects.get(id);
        return p == null ? "" : p.name;
    }

    private File textureDir() {
        return new File(getFilesDir(), "textures");
    }

    /** {贴图文件数, 字节数} */
    private long[] textureStats() {
        File d = textureDir();
        File[] fs = d.listFiles();
        long count = 0;
        long bytes = 0;
        if (fs != null) {
            for (int i = 0; i < fs.length; i++) {
                if (fs[i].isFile()) {
                    count++;
                    bytes += fs[i].length();
                }
            }
        }
        return new long[] { count, bytes };
    }

    private static String formatMb(long bytes) {
        return String.format(Locale.US, "%.1f", bytes / 1048576f);
    }

    private static String stripExt(String name) {
        if (name == null) return "";
        int i = name.lastIndexOf('.');
        return i > 0 ? name.substring(0, i) : name;
    }

    private interface TextCallback {
        void onText(String text);
    }

    /** 弹一个带输入框的对话框（新建/重命名工程共用） */
    private void promptText(String title, String hint, String initial, final TextCallback cb) {
        final EditText input = new EditText(this);
        input.setHint(hint);
        input.setText(initial == null ? "" : initial);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setSelectAllOnFocus(true);
        input.setTextColor(FG);
        input.setHintTextColor(DIMMED);
        input.setBackground(toFieldBg());
        input.setPadding(dp(10), dp(8), dp(10), dp(8));
        FrameLayout wrap = new FrameLayout(this);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(18);
        lp.rightMargin = dp(18);
        lp.topMargin = dp(6);
        wrap.addView(input, lp);
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(wrap)
                .setPositiveButton(Strings.get("dialog.ok"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        cb.onText(input.getText() == null ? "" : input.getText().toString());
                    }
                })
                .setNegativeButton(Strings.get("dialog.cancel"), null)
                .show();
    }

    private void openProjectMenu() {
        exitAnimIfNeeded();
        final long[] tex = textureStats();
        final java.util.List<ProjectStore.Project> all = projects.list();
        long total = projects.totalBytes() + tex[1];
        String summary = Strings.format("project.summary",
                Integer.valueOf(all.size()), Integer.valueOf((int) tex[0]), formatMb(total));
        String[] items = {
                Strings.get("project.new"),
                Strings.get("project.switch"),
                Strings.get("project.rename"),
                Strings.get("project.duplicate"),
                Strings.get("project.delete"),
                Strings.get("project.import"),
                Strings.get("project.cleanup"),
        };
        new AlertDialog.Builder(this)
                .setTitle(Strings.get("project.manage"))
                .setMessage(summary)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) promptNewProject();
                        else if (which == 1) openSwitchProject();
                        else if (which == 2) promptRenameProject();
                        else if (which == 3) doDuplicateProject();
                        else if (which == 4) confirmDeleteProject();
                        else if (which == 5) openImportScenePicker();
                        else doCleanupTextures();
                    }
                })
                .setNegativeButton(Strings.get("dialog.close"), null)
                .show();
    }

    private void promptNewProject() {
        int n = projects.list().size() + 1;
        promptText(Strings.get("dialog.project_new_title"), Strings.get("project.name_hint"),
                Strings.format("project.new_default", Integer.valueOf(n)),
                new TextCallback() {
                    @Override
                    public void onText(String text) {
                        doNewProject(text);
                    }
                });
    }

    private void doNewProject(String rawName) {
        exitAnimIfNeeded();
        saveScene(false);
        String name = rawName == null ? "" : rawName.trim();
        if (name.length() == 0) name = Strings.format("project.new_default", Integer.valueOf(projects.list().size() + 1));
        ProjectStore.Project p = projects.create(name, new SceneModel().toJson());
        if (p == null) {
            toast(Strings.get("project.copy_failed"));
            return;
        }
        projects.setCurrentId(p.id);
        editorView.resetCamera();
        if (loadScene()) {
            replaceSceneState();
            TextureStore.attachAll(EditorActivity.this, model.objects);
            refreshAll();
            toast(Strings.format("toast.project_created", p.name));
        }
    }

    private void openSwitchProject() {
        exitAnimIfNeeded();
        final java.util.List<ProjectStore.Project> all = projects.list();
        if (all.size() == 0) return;
        String cur = projects.currentId();
        String[] items = new String[all.size()];
        for (int i = 0; i < all.size(); i++) {
            ProjectStore.Project p = all.get(i);
            String size = formatMb(p.bytes) + " MB";
            items[i] = Strings.format("project.item", p.name, Integer.valueOf(p.objectCount), size)
                    + (p.id.equals(cur) ? Strings.get("dialog.history_latest") : "");
        }
        new AlertDialog.Builder(this)
                .setTitle(Strings.get("project.switch"))
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        doSwitchProject(all.get(which));
                    }
                })
                .setNegativeButton(Strings.get("dialog.cancel"), null)
                .show();
    }

    private void doSwitchProject(ProjectStore.Project p) {
        if (p == null) return;
        if (p.id.equals(projects.currentId())) return;
        exitAnimIfNeeded();
        saveScene(false);
        projects.setCurrentId(p.id);
        if (loadScene()) {
            replaceSceneState();
            TextureStore.attachAll(this, model.objects);
            refreshAll();
            toast(Strings.format("toast.project_switched", p.name));
        } else {
            toast(Strings.get("project.import_bad"));
        }
    }

    private void promptRenameProject() {
        final String id = projects.currentId();
        if (id == null) return;
        ProjectStore.Project p = projects.get(id);
        promptText(Strings.get("dialog.project_rename_title"), Strings.get("project.name_hint"),
                p == null ? "" : p.name, new TextCallback() {
                    @Override
                    public void onText(String text) {
                        if (projects.rename(id, text)) {
                            updateStatus();
                            toast(Strings.get("project.renamed"));
                        }
                    }
                });
    }

    private void doDuplicateProject() {
        exitAnimIfNeeded();
        saveScene(false);
        String id = projects.currentId();
        if (id == null) return;
        ProjectStore.Project cur = projects.get(id);
        String newName = (cur == null ? Strings.get("project.default_name") : cur.name) + Strings.get("project.copy_suffix");
        ProjectStore.Project p = projects.duplicate(id, newName);
        if (p == null) {
            toast(Strings.get("project.copy_failed"));
            return;
        }
        projects.setCurrentId(p.id);
        if (loadScene()) {
            replaceSceneState();
            TextureStore.attachAll(this, model.objects);
            refreshAll();
            toast(Strings.format("toast.project_created", p.name));
        }
    }

    private void confirmDeleteProject() {
        final String id = projects.currentId();
        if (id == null) return;
        if (projects.list().size() <= 1) {
            toast(Strings.get("project.need_one"));
            return;
        }
        ProjectStore.Project cur = projects.get(id);
        new AlertDialog.Builder(this)
                .setTitle(Strings.get("dialog.project_delete_title"))
                .setMessage(Strings.format("dialog.project_delete_msg", cur == null ? id : cur.name))
                .setPositiveButton(Strings.get("dialog.delete"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        doDeleteProject(id);
                    }
                })
                .setNegativeButton(Strings.get("dialog.cancel"), null)
                .show();
    }

    private void doDeleteProject(String id) {
        exitAnimIfNeeded();
        projects.delete(id);
        String next = projects.currentId();
        if (next == null || projects.get(next) == null) {
            java.util.List<ProjectStore.Project> rest = projects.list();
            if (rest.size() > 0) {
                projects.setCurrentId(rest.get(0).id);
            } else {
                SceneModel seed = new SceneModel();
                seed.buildDefaultScene();
                ProjectStore.Project p = projects.create(Strings.get("project.default_name"), seed.toJson());
                if (p != null) projects.setCurrentId(p.id);
            }
        }
        if (loadScene()) {
            replaceSceneState();
            TextureStore.attachAll(this, model.objects);
        } else {
            model.buildDefaultScene();
            replaceSceneState();
            saveScene(false);
        }
        refreshAll();
        toast(Strings.get("project.deleted"));
    }

    private void openImportScenePicker() {
        exitAnimIfNeeded();
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            startActivityForResult(intent, REQ_IMPORT_SCENE);
        } catch (Throwable t) {
            toast(Strings.format("toast.picker_failed", t.getMessage()));
        }
    }

    /** 导入工程 JSON：读文件 → 校验能解析 → 存成新工程并切过去（当前工程先自动保存） */
    private void importSceneFromUri(final Uri uri) {
        final String name = stripExt(displayName(uri));
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    byte[] bytes = readAllBytes(uri);
                    final String text = new String(bytes, "UTF-8");
                    final SceneModel probe = new SceneModel();
                    if (!probe.fromJson(text)) {
                        handler.post(new Runnable() {
                            @Override
                            public void run() {
                                toast(Strings.get("project.import_bad"));
                            }
                        });
                        return;
                    }
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            exitAnimIfNeeded();
                            saveScene(false);
                            ProjectStore.Project p = projects.create(name, text);
                            if (p == null) {
                                toast(Strings.get("project.copy_failed"));
                                return;
                            }
                            projects.setCurrentId(p.id);
                            if (loadScene()) {
                                replaceSceneState();
                                TextureStore.attachAll(EditorActivity.this, model.objects);
                                refreshAll();
                                toast(Strings.format("project.imported", p.name));
                            } else {
                                toast(Strings.get("project.import_bad"));
                            }
                        }
                    });
                } catch (final Throwable t) {
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            String msg = t.getMessage();
                            if (msg == null || msg.length() == 0) msg = t.getClass().getSimpleName();
                            toast(Strings.format("project.import_failed", msg));
                        }
                    });
                }
            }
        }).start();
    }

    private void doCleanupTextures() {
        exitAnimIfNeeded();
        // 先落盘当前工程：刚贴的图还没写进 scene.json，否则会被当成「未引用」删掉
        saveScene(false);
        long[] freed = projects.cleanupUnreferenced(textureDir());
        if (freed[1] <= 0) {
            toast(Strings.get("toast.project_clean_none"));
        } else {
            toast(Strings.format("toast.project_cleaned",
                    Integer.valueOf((int) freed[1]), formatMb(freed[0])));
        }
    }

    /* ---------------------------------------------------------------- 动画模式界面（v0.11） */

    private void exitAnimIfNeeded() {
        if (editorView != null && editorView.inAnimMode()) editorView.exitAnimMode();
    }

    private View buildAnimPanel() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(2), 0, dp(8));

        timeline = new TimelineView(this);
        timeline.setListener(new TimelineView.Listener() {
            @Override
            public void onSeek(float time) {
                editorView.setAnimTime(time);
            }

            @Override
            public void onScrubEnd(float time) {
                editorView.setAnimTime(time);
            }

            @Override
            public void onKeySelected(float keyTime) {
                editorView.setAnimTime(keyTime);
            }

            @Override
            public void onKeyDragged(float fromTime, float toTime, boolean done) {
                editorView.moveAnimKey(fromTime, toTime, done);
            }

            @Override
            public void onKeyToggled(float keyTime) {
                // 多选模式：点键只切换选中，不移动播放头（v0.13）
                editorView.toggleAnimKeySelection(keyTime);
            }
        });
        box.addView(timeline, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dpRaw(66)));

        animTimeView = new TextView(this);
        animTimeView.setTextColor(FG);
        animTimeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        animTimeView.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
        animTimeView.setPadding(0, dp(2), 0, dp(6));
        box.addView(animTimeView);

        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        animPlayBtn = makeButton(Strings.get("anim.play"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                editorView.toggleAnimPlay();
            }
        });
        row.addView(animPlayBtn, btnParams());

        row.addView(makeButton(Strings.get("anim.add_key"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!editorView.animTrackIsCamera() && model.selected() == null) {
                    toast(Strings.get("toast.select_object"));
                    return;
                }
                if (editorView.addAnimKey()) toast(Strings.get("toast.key_added"));
            }
        }), btnParams());

        row.addView(makeButton(Strings.get("anim.remove_key"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!editorView.animTrackIsCamera() && model.selected() == null) {
                    toast(Strings.get("toast.select_object"));
                    return;
                }
                if (editorView.removeAnimKey()) toast(Strings.get("toast.key_removed"));
                else toast(Strings.get("toast.key_none"));
            }
        }), btnParams());

        animCopyBtn = makeButton(Strings.get("anim.copy_key"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (editorView.copyAnimKeyAtPlayhead()) toast(Strings.get("toast.key_copied"));
                else toast(Strings.get("toast.key_none"));
            }
        });
        row.addView(animCopyBtn, btnParams());

        animPasteBtn = makeButton(Strings.get("anim.paste_key"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (editorView.pasteAnimKeyAtPlayhead()) {
                    toast(Strings.get("toast.key_pasted"));
                } else if (!editorView.hasClipboardKey()) {
                    toast(Strings.get("toast.key_no_clipboard"));
                } else {
                    toast(Strings.get("toast.key_paste_mismatch"));
                }
            }
        });
        row.addView(animPasteBtn, btnParams());

        animKeyEaseBtn = makeButton("", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (editorView.cycleKeyEasingAtPlayhead()) toast(Strings.get("toast.key_easing_changed"));
                else toast(Strings.get("toast.key_none"));
            }
        });
        row.addView(animKeyEaseBtn, btnParams());

        animEaseBtn = makeButton("", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                editorView.setAnimEasing((editorView.animEasing() + 1) % 3);
            }
        });
        row.addView(animEaseBtn, btnParams());

        animLoopBtn = makeButton("", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                editorView.setAnimLoop(!editorView.animLoop());
            }
        });
        row.addView(animLoopBtn, btnParams());

        animDurBtn = makeButton("", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cycleAnimDuration();
            }
        });
        row.addView(animDurBtn, btnParams());

        animTrackBtn = makeButton("", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 三态循环：物体 → 相机 → 骨骼 → 物体（无骨架自动跳过骨骼，v0.14）
                editorView.cycleAnimTrack();
                updateAnimUi();
            }
        });
        row.addView(animTrackBtn, btnParams());

        animBoneBtn = makeButton("", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (editorView.cycleAnimBone()) updateAnimUi();
            }
        });
        animBoneBtn.setVisibility(View.GONE);
        row.addView(animBoneBtn, btnParams());

        hs.addView(row);
        box.addView(hs, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // v0.13 第二行：多选 / 撤销 / 重做 / 键数值；第三行：时间轴缩放。各自横向滚动，窄屏不挤爆
        HorizontalScrollView hs2 = new HorizontalScrollView(this);
        hs2.setHorizontalScrollBarEnabled(false);
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        row2.setPadding(0, dp(6), 0, 0);

        animMultiBtn = makeButton(Strings.get("anim.multi_off"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                editorView.setAnimMultiSelect(!editorView.isAnimMultiSelect());
                updateAnimUi();
            }
        });
        row2.addView(animMultiBtn, btnParams());

        animUndoBtn = makeButton(Strings.get("anim.undo"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 不可用时点击无操作（可用态/样式由 updateAnimUi 设置）
                if (editorView.canUndoAnim()) editorView.undoAnim();
            }
        });
        row2.addView(animUndoBtn, btnParams());

        animRedoBtn = makeButton(Strings.get("anim.redo"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (editorView.canRedoAnim()) editorView.redoAnim();
            }
        });
        row2.addView(animRedoBtn, btnParams());

        animKeyValuesBtn = makeButton(Strings.get("anim.key_values"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openKeyValuesDialog();
            }
        });
        row2.addView(animKeyValuesBtn, btnParams());

        hs2.addView(row2);
        box.addView(hs2, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        HorizontalScrollView hs3 = new HorizontalScrollView(this);
        hs3.setHorizontalScrollBarEnabled(false);
        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        row3.setGravity(Gravity.CENTER_VERTICAL);
        row3.setPadding(0, dp(6), 0, 0);

        animZoomOutBtn = makeButton(Strings.get("anim.zoom_out"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (timeline != null) timeline.zoomBy(0.5f);
            }
        });
        row3.addView(animZoomOutBtn, btnParams());

        animZoomInBtn = makeButton(Strings.get("anim.zoom_in"), false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (timeline != null) timeline.zoomBy(2f);
            }
        });
        row3.addView(animZoomInBtn, btnParams());

        hs3.addView(row3);
        box.addView(hs3, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return box;
    }

    private void cycleAnimDuration() {
        float cur = editorView.animDuration();
        float next = ANIM_DURATIONS[0];
        for (int i = 0; i < ANIM_DURATIONS.length; i++) {
            if (ANIM_DURATIONS[i] > cur + 0.01f) {
                next = ANIM_DURATIONS[i];
                break;
            }
        }
        editorView.setAnimDuration(next);
    }

    private void toggleAnimMode() {
        if (editorView.inAnimMode()) {
            editorView.exitAnimMode();
        } else {
            if (editorView.editState.inEditMode()) editorView.exitEdit();
            editorView.enterAnimMode();
            toast(Strings.get("toast.anim_enter"));
        }
        updateAnimUi();
        updateStatus();
    }

    private static String fmt2(float v) {
        return String.format(Locale.US, "%.2f", v);
    }

    private static String easeLabel(int ease) {
        switch (ease) {
            case 0: return Strings.get("anim.ease_linear");
            case 2: return Strings.get("anim.ease_step");
            default: return Strings.get("anim.ease_smooth");
        }
    }

    /** 刷新动画面板：可见性、播放头、关键帧、按钮文案与选中态（播放中每帧都会调，只改不重建） */
    private void updateAnimUi() {
        if (editorView == null || animPanel == null) return;
        boolean on = editorView.inAnimMode();
        animPanel.setVisibility(on ? View.VISIBLE : View.GONE);
        if (btnAnim != null) {
            btnAnim.setText(on ? Strings.get("anim.exit") : Strings.get("anim.enter"));
            applyButtonStyle(btnAnim, on);
        }
        if (!on || timeline == null) return;
        float dur = editorView.animDuration();
        float t = editorView.animTime();
        timeline.setData(dur, t, editorView.animKeyTimes(), editorView.isAnimPlaying());
        timeline.setSelectedTimes(editorView.animSelectedKeyTimes());
        timeline.setMultiSelect(editorView.isAnimMultiSelect());
        if (animTimeView != null) {
            animTimeView.setText(Strings.format("anim.time", fmt2(t), fmt2(dur)));
        }
        if (animPlayBtn != null) {
            animPlayBtn.setText(editorView.isAnimPlaying() ? Strings.get("anim.pause") : Strings.get("anim.play"));
        }
        if (animEaseBtn != null) {
            animEaseBtn.setText(Strings.format("anim.easing", easeLabel(editorView.animEasing())));
        }
        if (animLoopBtn != null) {
            animLoopBtn.setText(editorView.animLoop() ? Strings.get("anim.loop_on") : Strings.get("anim.loop_off"));
        }
        if (animDurBtn != null) {
            animDurBtn.setText(Strings.format("anim.duration", fmt2(dur)));
        }
        if (animTrackBtn != null) {
            int mode = editorView.animTrackMode();
            String trackText;
            if (mode == EditorView.TRACK_CAMERA) trackText = Strings.get("anim.track_cam");
            else if (mode == EditorView.TRACK_BONE) trackText = Strings.get("anim.track_bone");
            else trackText = Strings.get("anim.track_obj");
            animTrackBtn.setText(trackText);
            applyButtonStyle(animTrackBtn, mode != EditorView.TRACK_OBJECT);
        }
        if (animBoneBtn != null) {
            int boneCount = editorView.selectedBoneCount();
            boolean showBone = editorView.animTrackIsBone() && boneCount > 0;
            animBoneBtn.setVisibility(showBone ? View.VISIBLE : View.GONE);
            if (showBone) {
                int cur = editorView.selectedBoneIndex();
                if (cur < 0) cur = 0;
                animBoneBtn.setText(Strings.format("anim.bone",
                        Integer.valueOf(cur + 1), Integer.valueOf(boneCount)));
            }
        }
        if (animPasteBtn != null) {
            applyButtonStyle(animPasteBtn, editorView.hasClipboardKey());
        }
        if (animKeyEaseBtn != null) {
            int ke = editorView.keyEasingAtPlayhead();
            if (ke < 0) {
                animKeyEaseBtn.setText(Strings.get("anim.key_easing_none"));
                applyButtonStyle(animKeyEaseBtn, false);
            } else {
                animKeyEaseBtn.setText(Strings.format("anim.key_easing", easeLabel(ke)));
                applyButtonStyle(animKeyEaseBtn, true);
            }
        }
        if (animMultiBtn != null) {
            boolean ms = editorView.isAnimMultiSelect();
            animMultiBtn.setText(ms ? Strings.get("anim.multi_on") : Strings.get("anim.multi_off"));
            applyButtonStyle(animMultiBtn, ms);
        }
        if (animUndoBtn != null) {
            animUndoBtn.setText(Strings.get("anim.undo"));
            applyButtonStyle(animUndoBtn, editorView.canUndoAnim());
        }
        if (animRedoBtn != null) {
            animRedoBtn.setText(Strings.get("anim.redo"));
            applyButtonStyle(animRedoBtn, editorView.canRedoAnim());
        }
        if (animKeyValuesBtn != null) {
            animKeyValuesBtn.setText(Strings.get("anim.key_values"));
        }
        if (animZoomOutBtn != null) {
            animZoomOutBtn.setText(Strings.get("anim.zoom_out"));
        }
        if (animZoomInBtn != null) {
            animZoomInBtn.setText(Strings.get("anim.zoom_in"));
        }
    }

    /* ---------------------------------------------------------------- 键数值对话框（v0.13） */

    /** 键数值预填：最多 4 位小数并去掉尾随 0（相机 yaw/pitch 是弧度，fmt2 会丢精度）；-0 归一成 0 */
    private static String fmtKeyValue(float v) {
        String s = String.format(Locale.US, "%.4f", v);
        int dot = s.indexOf('.');
        if (dot >= 0) {
            int end = s.length();
            while (end > dot + 1 && s.charAt(end - 1) == '0') end--;
            if (end > dot + 1 && s.charAt(end - 1) == '.') end--;
            s = s.substring(0, end);
        }
        if ("-0".equals(s)) s = "0";
        return s;
    }

    /**
     * 键数值对话框：播放头处没有键 → toast key_none；否则按当前轨道生成 10（物体）/ 7（相机）/ 4（骨骼）个输入框。
     * 点确定逐个 Float.parseFloat：失败 / 非有限 / setAnimKeyValuesAtPlayhead 拒绝（如 t 越界）→
     * toast key_values_invalid 且不关框；成功才 toast key_values_saved 并关框。
     */
    private void openKeyValuesDialog() {
        final float[] vals = editorView.animKeyValuesAtPlayhead();
        if (vals == null) {
            toast(Strings.get("toast.key_none"));
            return;
        }
        final int count = editorView.animKeyValueCount();
        if (vals.length != count) {
            toast(Strings.get("toast.key_values_invalid"));
            return;
        }
        String[] labels;
        if (count == 4) {
            // 骨骼轨道（v0.14）：{t, rx, ry, rz}
            labels = new String[] {
                    "key.f_time", "key.f_rx", "key.f_ry", "key.f_rz",
            };
        } else if (count == 7) {
            labels = new String[] {
                    "key.f_time", "key.f_yaw", "key.f_pitch", "key.f_dist",
                    "key.f_tx", "key.f_ty", "key.f_tz",
            };
        } else {
            labels = new String[] {
                    "key.f_time", "key.f_px", "key.f_py", "key.f_pz",
                    "key.f_rx", "key.f_ry", "key.f_rz",
                    "key.f_sx", "key.f_sy", "key.f_sz",
            };
        }
        final EditText[] fields = new EditText[count];
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(16), dp(8), dp(16), dp(4));
        for (int i = 0; i < count; i++) {
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(0, dp(3), 0, dp(3));
            TextView label = new TextView(this);
            label.setText(Strings.get(labels[i]));
            label.setTextColor(DIMMED);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            label.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
            line.addView(label, new LinearLayout.LayoutParams(dp(98), LinearLayout.LayoutParams.WRAP_CONTENT));
            EditText et = new EditText(this);
            et.setSingleLine(true);
            et.setInputType(InputType.TYPE_CLASS_NUMBER
                    | InputType.TYPE_NUMBER_FLAG_DECIMAL
                    | InputType.TYPE_NUMBER_FLAG_SIGNED);
            et.setText(fmtKeyValue(vals[i]));
            et.setTextColor(FG);
            et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            et.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
            et.setBackground(toFieldBg());
            et.setPadding(dp(8), dp(6), dp(8), dp(6));
            et.setSelectAllOnFocus(true);
            line.addView(et, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            fields[i] = et;
            form.addView(line);
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(form);
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(Strings.get("dialog.key_values_title"))
                .setView(sv)
                .setPositiveButton(Strings.get("dialog.ok"), null)
                .setNegativeButton(Strings.get("dialog.cancel"), null)
                .create();
        dlg.show();
        // 校验失败不关框：接管"确定"按钮，不走 AlertDialog 默认的点完就 dismiss
        android.widget.Button positive = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
        if (positive != null) {
            positive.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    float[] out = new float[count];
                    for (int i = 0; i < count; i++) {
                        String s = fields[i].getText() == null ? "" : fields[i].getText().toString().trim();
                        float f;
                        try {
                            f = Float.parseFloat(s);
                        } catch (NumberFormatException e) {
                            toast(Strings.get("toast.key_values_invalid"));
                            return;   // 不关框，留在对话框里改
                        }
                        if (Float.isNaN(f) || Float.isInfinite(f)) {
                            toast(Strings.get("toast.key_values_invalid"));
                            return;
                        }
                        out[i] = f;
                    }
                    if (editorView.setAnimKeyValuesAtPlayhead(out)) {
                        toast(Strings.get("toast.key_values_saved"));
                        dlg.dismiss();
                    } else {
                        // 例如时间 t 越界：保持对话框打开，让用户改
                        toast(Strings.get("toast.key_values_invalid"));
                    }
                }
            });
        }
    }

    /* ---------------------------------------------------------------- 动画示例 / 导出动画与帧（v0.12） */

    /** 打开内置动画示例：新建一个「动画示例」工程并直接进入动画模式播放 */
    private void openAnimExample() {
        exitAnimIfNeeded();
        saveScene(false);
        String name = Strings.get("example.anim");
        ProjectStore.Project p = projects.create(name, AnimExamples.build());
        if (p == null) {
            toast(Strings.get("project.copy_failed"));
            return;
        }
        projects.setCurrentId(p.id);
        if (loadScene()) {
            replaceSceneState();
            TextureStore.attachAll(this, model.objects);
            refreshAll();
            editorView.enterAnimMode();
            editorView.playAnim();
            toast(Strings.get("toast.anim_example_loaded"));
        } else {
            toast(Strings.get("toast.example_failed"));
        }
    }

    /** 打开内置骨架示例：新建工程 → 选中胶囊 → 进入动画模式 → 切骨骼轨道 → 播放（v0.14） */
    private void openRigExample() {
        exitAnimIfNeeded();
        saveScene(false);
        String name = Strings.get("example.rig");
        String json;
        try {
            json = RigExamples.build();
        } catch (Throwable t) {
            toast(Strings.get("toast.example_failed"));
            return;
        }
        ProjectStore.Project p = projects.create(name, json);
        if (p == null) {
            toast(Strings.get("project.copy_failed"));
            return;
        }
        projects.setCurrentId(p.id);
        if (loadScene()) {
            replaceSceneState();
            TextureStore.attachAll(this, model.objects);
            refreshAll();
            editorView.requestSelect(RigExamples.RIG_OBJECT_ID);
            // 先进入动画模式（enterAnimMode 会把轨道复位到物体），再切到骨骼轨道并播放
            editorView.enterAnimMode();
            editorView.setAnimTrackMode(EditorView.TRACK_BONE);
            editorView.playAnim();
            updateAnimUi();
            toast(Strings.get("toast.rig_example_loaded"));
        } else {
            toast(Strings.get("toast.example_failed"));
        }
    }

    private static byte[] readFileBytes(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[(int) f.length()];
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n < 0) break;
                off += n;
            }
            if (off == buf.length) return buf;
            byte[] cut = new byte[off];
            System.arraycopy(buf, 0, cut, 0, off);
            return cut;
        } finally {
            try {
                in.close();
            } catch (Exception ignored) {
                // 读完就关，关不掉不影响
            }
        }
    }

    private void showExportProgress(String title, String message) {
        showExportProgress(title, message, false);
    }

    /**
     * 导出进度对话框。cancellable=true 时带「取消」按钮：点击只发取消请求（GL 线程每帧检查），
     * 按钮置不可再点、消息改成"正在取消…"；导出收尾后由 onDone 关闭对话框。
     */
    private void showExportProgress(String title, String message, boolean cancellable) {
        dismissExportProgress();
        exportCancelling = false;
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle(title);
        b.setMessage(message);
        b.setCancelable(false);
        if (cancellable) b.setNegativeButton(Strings.get("dialog.export_cancel"), null);
        exportDialog = b.create();
        try {
            exportDialog.show();
        } catch (Throwable ignored) {
            exportDialog = null;
            return;
        }
        if (cancellable) {
            try {
                final AlertDialog dlg = exportDialog;
                dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        editorView.requestExportCancel();
                        exportCancelling = true;
                        try {
                            // 点击只请求取消，不关框；等 GL 线程收尾后 onDone 再 dismiss
                            dlg.setMessage(Strings.get("dialog.export_cancelling"));
                            dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
                        } catch (Throwable ignored) {
                            // 对话框已经没了就算了
                        }
                    }
                });
            } catch (Throwable ignored) {
                // 拿不到按钮：导出照常进行，用户可等它完成
            }
        }
    }

    private void dismissExportProgress() {
        if (exportDialog != null) {
            try {
                exportDialog.dismiss();
            } catch (Throwable ignored) {
                // 已经关了就算了
            }
            exportDialog = null;
        }
    }

    /**
     * 导出选项对话框（v0.14.1 加比例）：画面比例（9:16 竖屏 / 16:9 横屏 / 1:1 方形 / 4:3 横屏 / 3:4 竖屏）、
     * 尺寸档（短边 540/720/1080，按钮上直接显示换算后的 W×H）、帧率（24 / 30 / 60，默认 30）、
     * 后处理开关（默认关）、起止时间（默认 0 与动画时长）。默认 9:16 / 720×1280 / 30fps。
     * 确定时校验起止；不合法只 toast 并保持对话框可重试。
     */
    private void openExportOptionsDialog() {
        if (!editorView.inAnimMode()) {
            toast(Strings.get("toast.anim_need_mode"));
            return;
        }
        if (editorView.isExporting()) {
            toast(Strings.get("toast.export_busy"));
            return;
        }
        final int[] fpsList = { 24, 30, 60 };
        // 默认与旧版一致：9:16 / 720×1280 @30fps、后处理关
        final int[] shortIdx = { 1 };                      // 短边 720
        final int[] ratioIdx = { ExportOptions.DEFAULT_RATIO };
        final int[] fpsIdx = { 1 };
        final boolean[] postFx = { false };

        final TextView ratioBtn = makeButton("", false, null);
        final TextView sizeBtn = makeButton("", false, null);
        final TextView fpsBtn = makeButton("", false, null);
        final TextView fxBtn = makeButton("", false, null);
        final Runnable refreshLabels = new Runnable() {
            @Override
            public void run() {
                int[] d = ExportOptions.dimensions(ExportOptions.SHORT_SIDES[shortIdx[0]], ratioIdx[0]);
                ratioBtn.setText(Strings.format("export.opt_ratio", ratioLabel(ratioIdx[0])));
                sizeBtn.setText(Strings.format("export.opt_res", d[0] + "×" + d[1]));
                fpsBtn.setText(Strings.format("export.opt_fps", Integer.valueOf(fpsList[fpsIdx[0]])));
                fxBtn.setText(Strings.get(postFx[0] ? "export.opt_postfx_on" : "export.opt_postfx_off"));
                applyButtonStyle(fxBtn, postFx[0]);
            }
        };
        ratioBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ratioIdx[0] = (ratioIdx[0] + 1) % ExportOptions.RATIO_COUNT;
                refreshLabels.run();
            }
        });
        sizeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                shortIdx[0] = (shortIdx[0] + 1) % ExportOptions.SHORT_SIDES.length;
                refreshLabels.run();
            }
        });
        fpsBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                fpsIdx[0] = (fpsIdx[0] + 1) % fpsList.length;
                refreshLabels.run();
            }
        });
        fxBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                postFx[0] = !postFx[0];
                refreshLabels.run();
            }
        });
        refreshLabels.run();

        final EditText startField = makeExportTimeField(fmt2(0f));
        final EditText endField = makeExportTimeField(fmt2(model.animDuration));

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(10), dp(18), dp(2));

        // 选项按钮横排，窄屏 / 英文长文案可横向滑动，避免第三个按钮被挤出对话框
        HorizontalScrollView optScroll = new HorizontalScrollView(this);
        optScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout optRow = new LinearLayout(this);
        optRow.setOrientation(LinearLayout.HORIZONTAL);
        optRow.setGravity(Gravity.CENTER_VERTICAL);
        optRow.addView(ratioBtn, btnParams());
        optRow.addView(sizeBtn, btnParams());
        optRow.addView(fpsBtn, btnParams());
        optRow.addView(fxBtn, btnParams());
        optScroll.addView(optRow, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        box.addView(optScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout timeRow = new LinearLayout(this);
        timeRow.setOrientation(LinearLayout.HORIZONTAL);
        timeRow.setGravity(Gravity.CENTER_VERTICAL);
        timeRow.addView(label(Strings.get("export.opt_start")));
        timeRow.addView(startField, fieldParams());
        timeRow.addView(label(Strings.get("export.opt_end")));
        timeRow.addView(endField, fieldParams());
        LinearLayout.LayoutParams timeLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        timeLp.topMargin = dp(10);
        box.addView(timeRow, timeLp);

        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(Strings.get("dialog.export_options_title"))
                .setView(box)
                .setPositiveButton(Strings.get("dialog.ok"), null)
                .setNegativeButton(Strings.get("dialog.cancel"), null)
                .create();
        dlg.show();
        // 校验失败不关框：接管"确定"按钮，不走 AlertDialog 默认的点完就 dismiss（同键数值对话框）
        android.widget.Button positive = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
        if (positive != null) {
            positive.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    float start = parseExportTime(startField);
                    float end = parseExportTime(endField);
                    float dur = model.animDuration;
                    if (Float.isNaN(start) || Float.isNaN(end)
                            || !ExportOptions.validRange(start, end, dur)) {
                        // 不关框：用户可以改完再点确定
                        toast(Strings.get("toast.export_range_invalid"));
                        return;
                    }
                    dlg.dismiss();
                    int[] d = ExportOptions.dimensions(ExportOptions.SHORT_SIDES[shortIdx[0]], ratioIdx[0]);
                    runExportMp4(new ExportOptions(d[0], d[1], fpsList[fpsIdx[0]], start, end, postFx[0]));
                }
            });
        }
    }

    /** 画面比例的显示名（v0.14.1）；非法按 9:16 竖屏 */
    private static String ratioLabel(int ratio) {
        switch (ratio) {
            case ExportOptions.RATIO_LANDSCAPE: return Strings.get("ratio.landscape");
            case ExportOptions.RATIO_SQUARE: return Strings.get("ratio.square");
            case ExportOptions.RATIO_LAND43: return Strings.get("ratio.land43");
            case ExportOptions.RATIO_PORT34: return Strings.get("ratio.port34");
            default: return Strings.get("ratio.portrait");
        }
    }

    /** 导出时间输入框：数字 + 小数 + 正负号；解析失败 / 越界由 validRange 统一拦下 */
    private EditText makeExportTimeField(String initial) {
        EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER
                | InputType.TYPE_NUMBER_FLAG_DECIMAL
                | InputType.TYPE_NUMBER_FLAG_SIGNED);
        et.setSingleLine(true);
        et.setText(initial == null ? "" : initial);
        et.setSelectAllOnFocus(true);
        et.setTextColor(FG);
        et.setHintTextColor(DIMMED);
        et.setBackground(toFieldBg());
        et.setPadding(dp(8), dp(7), dp(8), dp(7));
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        et.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
        return et;
    }

    /** 解析起止时间输入；空 / 非法数字 → NaN（由调用方统一提示 toast.export_range_invalid） */
    private static float parseExportTime(EditText et) {
        if (et == null) return Float.NaN;
        CharSequence cs = et.getText();
        if (cs == null) return Float.NaN;
        String s = cs.toString().trim();
        if (s.length() == 0) return Float.NaN;
        try {
            return Float.parseFloat(s);
        } catch (NumberFormatException e) {
            return Float.NaN;
        }
    }

    /**
     * 按选项导出动画 MP4（v0.13.0，替代旧的固定 720×1280@30 逻辑）：先写缓存文件再转存系统「下载」。
     * 进度对话框带取消按钮；进度 / 总帧数都相对本次起止范围。
     */
    private void runExportMp4(final ExportOptions opts) {
        if (!editorView.inAnimMode()) {
            toast(Strings.get("toast.anim_need_mode"));
            return;
        }
        if (editorView.isExporting()) {
            toast(Strings.get("toast.export_busy"));
            return;
        }
        final float dur = model.animDuration;
        if (opts == null || !ExportOptions.validRange(opts.startSec, opts.endSec, dur)) {
            toast(Strings.get("toast.export_range_invalid"));
            return;
        }
        final File tmp = new File(getCacheDir(), "xyz3d-anim.mp4");
        if (tmp.exists()) tmp.delete();
        final int total = opts.frameCount(dur);
        showExportProgress(Strings.get("dialog.export_anim_title"),
                Strings.format("dialog.export_anim_msg", Integer.valueOf(0), Integer.valueOf(total)),
                true);
        final long[] lastUi = new long[] { 0L };
        editorView.exportMp4(tmp, opts, new EditorView.ExportCallback() {
            @Override
            public void onProgress(int done, int frames) {
                long now = android.os.SystemClock.uptimeMillis();
                if (now - lastUi[0] < 120 && done < frames) return;
                lastUi[0] = now;
                // 已点取消：别把"正在取消…"覆盖回帧进度（UI 标记 + GL 线程请求标记都查，避免收尾竞态）
                if (exportCancelling || editorView.isExportCancelRequested()) return;
                if (exportDialog != null) {
                    try {
                        exportDialog.setMessage(Strings.format("dialog.export_anim_msg",
                                Integer.valueOf(done), Integer.valueOf(frames)));
                    } catch (Throwable ignored) {
                        // 对话框没了就算了
                    }
                }
            }

            @Override
            public void onDone(boolean ok, String message) {
                dismissExportProgress();
                boolean cancelled = EditorView.EXPORT_CANCELLED.equals(message);
                if (!ok) {
                    // 失败 / 取消：删掉未完成的缓存文件（取消时 GL 线程跳过 finish()，文件不完整）
                    if (tmp.exists()) tmp.delete();
                    if (cancelled) {
                        toast(Strings.get("toast.export_cancelled"));
                    } else {
                        toast(Strings.format("toast.export_mp4_failed", message));
                    }
                    return;
                }
                try {
                    byte[] bytes = readFileBytes(tmp);
                    saveToDownloads("xyz3d-anim.mp4", "video/mp4", bytes);
                    tmp.delete();
                    toast(Strings.format("toast.export_mp4_done", "xyz3d-anim.mp4"));
                } catch (Throwable t) {
                    if (tmp.exists()) tmp.delete();
                    toast(Strings.format("toast.export_mp4_failed", t.getMessage()));
                }
            }
        });
    }

    /** 导出当前帧 PNG：1080×1920，同样写到缓存再转存「下载」 */
    /**
     * 当前帧 PNG 的导出选项（v0.14.1）：画面比例（9:16 / 16:9 / 1:1 / 4:3 / 3:4）+ 尺寸档（短边 540/720/1080）。
     * 只导一帧，不需要帧率 / 时间范围 / 后处理；默认 9:16 / 1080×1920（与旧版一致）。
     */
    private void openPngExportOptionsDialog() {
        if (!editorView.inAnimMode()) {
            toast(Strings.get("toast.anim_need_mode"));
            return;
        }
        if (editorView.isExporting()) {
            toast(Strings.get("toast.export_busy"));
            return;
        }
        final int[] shortIdx = { 2 };   // 1080p
        final int[] ratioIdx = { ExportOptions.DEFAULT_RATIO };
        final TextView ratioBtn = makeButton("", false, null);
        final TextView sizeBtn = makeButton("", false, null);
        final Runnable refreshLabels = new Runnable() {
            @Override
            public void run() {
                int[] d = ExportOptions.dimensions(ExportOptions.SHORT_SIDES[shortIdx[0]], ratioIdx[0]);
                ratioBtn.setText(Strings.format("export.opt_ratio", ratioLabel(ratioIdx[0])));
                sizeBtn.setText(Strings.format("export.opt_res", d[0] + "×" + d[1]));
            }
        };
        ratioBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ratioIdx[0] = (ratioIdx[0] + 1) % ExportOptions.RATIO_COUNT;
                refreshLabels.run();
            }
        });
        sizeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                shortIdx[0] = (shortIdx[0] + 1) % ExportOptions.SHORT_SIDES.length;
                refreshLabels.run();
            }
        });
        refreshLabels.run();

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(10), dp(18), dp(2));
        HorizontalScrollView optScroll = new HorizontalScrollView(this);
        optScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout optRow = new LinearLayout(this);
        optRow.setOrientation(LinearLayout.HORIZONTAL);
        optRow.setGravity(Gravity.CENTER_VERTICAL);
        optRow.addView(ratioBtn, btnParams());
        optRow.addView(sizeBtn, btnParams());
        optScroll.addView(optRow, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        box.addView(optScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(Strings.get("dialog.export_png_options_title"))
                .setView(box)
                .setPositiveButton(Strings.get("dialog.ok"), null)
                .setNegativeButton(Strings.get("dialog.cancel"), null)
                .create();
        dlg.show();
        android.widget.Button positive = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
        if (positive != null) {
            positive.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    int[] d = ExportOptions.dimensions(ExportOptions.SHORT_SIDES[shortIdx[0]], ratioIdx[0]);
                    dlg.dismiss();
                    runExportFramePng(d[0], d[1]);
                }
            });
        }
    }

    /** 按给定宽高导出当前帧 PNG：离屏渲染一帧，写到缓存再转存系统「下载」 */
    private void runExportFramePng(final int w, final int h) {
        if (!editorView.inAnimMode()) {
            toast(Strings.get("toast.anim_need_mode"));
            return;
        }
        if (editorView.isExporting()) {
            toast(Strings.get("toast.export_busy"));
            return;
        }
        final File tmp = new File(getCacheDir(), "xyz3d-frame.png");
        if (tmp.exists()) tmp.delete();
        showExportProgress(Strings.get("dialog.export_frame_title"), Strings.get("dialog.export_frame_msg"));
        editorView.exportFramePng(tmp, w, h, new EditorView.ExportCallback() {
            @Override
            public void onProgress(int done, int total) {
                // 单帧没有进度
            }

            @Override
            public void onDone(boolean ok, String message) {
                dismissExportProgress();
                if (!ok) {
                    toast(Strings.format("toast.export_png_failed", message));
                    return;
                }
                try {
                    byte[] bytes = readFileBytes(tmp);
                    saveToDownloads("xyz3d-frame.png", "image/png", bytes);
                    tmp.delete();
                    toast(Strings.format("toast.export_png_done", "xyz3d-frame.png"));
                } catch (Throwable t) {
                    toast(Strings.format("toast.export_png_failed", t.getMessage()));
                }
            }
        });
    }

    /* ---------------------------------------------------------------- 小工具 */

    private int dp(int v) {
        float widthDp = getResources().getDisplayMetrics().widthPixels
                / getResources().getDisplayMetrics().density;
        float scale = widthDp >= 900f ? 1.5f : (widthDp >= 600f ? 1.25f : 1f);
        return Math.round(v * getResources().getDisplayMetrics().density * scale);
    }

    /** 材质名按当前语言取：SceneObject.materialName 只有中文，英文界面不能直接用 */
    private static String materialLabel(int material) {
        switch (material) {
            case 1: return Strings.get("material.checker");
            case 2: return Strings.get("material.stripe");
            case 3: return Strings.get("material.noise");
            default: return Strings.get("material.plain");
        }
    }

    /** 示例菜单名按当前语言取；创建出来的物体名仍用 Examples.name（存档里保持稳定） */
    private static String exampleLabel(int index) {
        switch (index) {
            case 0: return Strings.get("example.stairs");
            case 1: return Strings.get("example.l_extrude");
            case 2: return Strings.get("example.vase");
            default: return Strings.get("example.fallback");
        }
    }

    private TextView label(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(DIMMED);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
        tv.setPadding(0, 0, dp(8), 0);
        return tv;
    }

    private LinearLayout.LayoutParams fieldParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.rightMargin = dp(6);
        return lp;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(BORDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(1), dp(18));
        lp.leftMargin = dp(4);
        lp.rightMargin = dp(10);
        v.setLayoutParams(lp);
        return v;
    }

    private TextView makeButton(String text, boolean active, View.OnClickListener l) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTypeface(Typeface.create("monospace", Typeface.NORMAL));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(10), dp(7), dp(10), dp(7));
        applyButtonStyle(tv, active);
        tv.setOnClickListener(l);
        tv.setClickable(true);
        return tv;
    }

    private void applyButtonStyle(TextView tv, boolean active) {
        if (tv == null) return;
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(7));
        bg.setColor(active ? NEON : Color.TRANSPARENT);
        bg.setStroke(dp(1), active ? NEON : BORDER);
        tv.setBackground(bg);
        tv.setTextColor(active ? BG : FG);
    }

    private LinearLayout.LayoutParams btnParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(6);
        return lp;
    }

    private GradientDrawable toSwatch(int rgb) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(5));
        bg.setColor(rgb);
        bg.setStroke(dp(1), BORDER);
        return bg;
    }

    private GradientDrawable toFieldBg() {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(6));
        bg.setColor(Color.parseColor("#101014"));
        bg.setStroke(dp(1), BORDER);
        return bg;
    }

    private FrameLayout.LayoutParams topParams() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP;
        return lp;
    }

    private FrameLayout.LayoutParams chipsParams() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP;
        lp.topMargin = dp(46);
        return lp;
    }

    private FrameLayout.LayoutParams bottomParams() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.BOTTOM;
        return lp;
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
