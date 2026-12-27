package cn.cyps.xyz3d.editor;

import android.content.Context;
import android.graphics.Bitmap;
import android.opengl.GLSurfaceView;
import android.os.SystemClock;
import android.view.MotionEvent;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;

import cn.cyps.xyz3d.ui.ExportOptions;
import cn.cyps.xyz3d.ui.Mp4Exporter;

import cn.cyps.xyz3d.engine.Camera;
import cn.cyps.xyz3d.engine.Mat4;
import cn.cyps.xyz3d.engine.Mesh;
import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;

/**
 * 编辑器的 3D 视图：渲染 + 触摸。
 *
 * 对象模式（默认）的触摸意图靠"按下那一刻"决定，避免拖到一半又改主意：
 *   1) 按在三轴手柄附近 → 沿轴移动选中物体
 *   2) 按在物体上        → 选中它，并沿地面拖动
 *   3) 按在空白处        → 转视角
 * 双指始终是缩放。
 *
 * 建模模式（v0.5.0）：
 *   面模式：点中面 → 选中整片同平面面；拖动 → 沿法线推拉（或锁轴方向）；「挤出」长出体积
 *   点模式：点中顶点 → 拖动（默认在屏幕平面内自由移动，锁轴后只走一条轴）
 * 所有改网格的操作都进撤销栈。
 */
public final class EditorView extends GLSurfaceView {

    public interface Listener {
        void onSelectionChanged();
        void onObjectMoved();
        /** 网格被改过（挤出 / 拖面 / 拖点 / 撤销 / 新建旋转体） */
        void onMeshEdited();
        /** 建模子模式、选中面/顶点、锁轴变化 */
        void onEditStateChanged();
        /** 动画模式：播放头/播放状态/关键帧变化，界面要刷新时间轴和按钮 */
        void onAnimationChanged();
        /** 动画数据被改（关键帧/时长/缓动/循环/进出动画模式），需要存盘 */
        void onAnimationEdited();
    }

    /** 一次「挤出」推出的距离（网格局部单位）。相对网格本身，所以物体缩放不影响比例 */
    public static final float EXTRUDE_STEP = 0.3f;
    /** 动画编辑轨道（v0.14）：物体整体变换 / 相机 / 骨骼 */
    public static final int TRACK_OBJECT = 0;
    public static final int TRACK_CAMERA = 1;
    public static final int TRACK_BONE = 2;
    private static final int UNDO_LIMIT = 40;
    /** 拖动前手要移动多少 dp 才算拖动（防止点一下手抖就改了模型） */
    private static final float DRAG_SLOP_DP = 6f;
    /** 骨骼点选半径（dp，v0.16）：单指轻点在关节屏幕投影这个范围内选中最近骨骼 */
    public static final float BONE_PICK_RADIUS_DP = 24f;

    public final SceneModel model = new SceneModel();
    public final Camera camera = new Camera();
    public final EditState editState = new EditState();
    private final EditorRenderer renderer;
    private Listener listener;

    private static final int G_NONE = 0;
    private static final int G_ORBIT = 1;
    private static final int G_AXIS = 2;
    private static final int G_GROUND = 3;
    private static final int G_FACE = 4;
    private static final int G_VERTEX = 5;
    private static final int G_EDGE = 6;
    private static final int G_BONE = 7;

    private int gesture = G_NONE;
    private int axisIndex = -1;
    private float lastX, lastY, downX, downY;
    private float axisT0;
    private Vec3 axisOrigin;
    private Vec3 groundStart;
    private Vec3 moveOrigin;
    private float pinchLast;

    /* ---- 建模拖拽的临时状态 ---- */
    private boolean dragActive;
    /** v0.16：本次对象拖动（G_AXIS / G_GROUND）是否已记过撤销；连续拖动只记一步，松手/下次按下复位 */
    private boolean objectDragRecorded;
    private MeshData dragBase;
    private int[] dragVerts;
    private Vec3 dragDir;
    private Vec3 dragAnchor;
    private float dragT0;
    private Vec3 dragPlanePoint;
    private Vec3 dragPlaneNormal;
    private Vec3 dragStartHit;
    private int dragVertexIndex = -1;

    /* ---- 骨骼姿态拖动（v0.14） ---- */
    private int boneDragIndex = -1;
    private Vec3 boneDragStart;

    /**
     * 一步撤销（v0.16 起为「场景快照式」）：整场景轻量快照 + 历史面板标签；网格/属性/增删共用同一套栈。
     * 旧版只存 (objectId, mesh)；现在快照按 id 就地回填现有对象，旧测试的 undoMesh/redoMesh 语义保持。
     */
    private static final class UndoEntry {
        final SceneModel.Snapshot state;
        final String label;
        UndoEntry(SceneModel.Snapshot state, String label) {
            this.state = state;
            this.label = label;
        }
    }

    private final ArrayList<UndoEntry> undoStack = new ArrayList<UndoEntry>();
    private final ArrayList<UndoEntry> redoStack = new ArrayList<UndoEntry>();

    /* ---- 动画模式（v0.11） ---- */
    private boolean animMode;
    private boolean animPlaying;
    private float animTime;
    /** 进入动画模式时各物体的基础姿态：id -> [pos3, rot3, scale3]；退出时还原 */
    private HashMap<Integer, float[]> animBase;
    private int animEasing = AnimTrack.EASE_SMOOTH;
    private float animPlayStartTime;
    private long animPlayStartUptime;
    /** 当前编辑的关键帧轨道（v0.14 三态）：TRACK_OBJECT / TRACK_CAMERA / TRACK_BONE */
    private int animTrackMode = TRACK_OBJECT;
    private boolean camBaseSaved;
    private float camBaseYaw, camBasePitch, camBaseDist;
    private Vec3 camBaseTarget;
    /** 进入动画模式时各物体的骨骼基础姿态：id -> 逐骨 poseRot 副本；退出/存盘时还原（v0.14） */
    private HashMap<Integer, Vec3[]> rigBase;
    /** 骨骼轨道当前选中的骨骼下标（0..count-1）；切换物体/轨道/移除骨架时重置 */
    private int selectedBone = 0;
    /** 关键帧剪贴板：物体键 / 相机键 / 骨骼键各自独立，不可混贴（v0.14 起三份互不清空） */
    private AnimTrack.Key keyClipboard;
    private float[] camClipboard;
    private Vec3 boneClipboardRot;
    private int boneClipboardEase = AnimTrack.EASE_SMOOTH;
    /** v0.13 动画编辑：多选开关 / 选中键时间集合（升序维护，容差 0.02s）/ 动画撤销栈 / 本次拖键手势是否已 record */
    private boolean animMultiSelect;
    private final ArrayList<Float> animSelectedKeys = new ArrayList<Float>();
    private final AnimHistory animHistory = new AnimHistory();
    private boolean animKeyDragRecorded;
    private volatile boolean exporting;
    /** 导出取消请求：UI 线程置位，GL 线程每帧顶部检查（volatile 保证跨线程可见） */
    private volatile boolean exportCancel;

    /** 导出被用户取消时 onDone 的 message；调用方据此删除未完成的缓存文件并提示"已取消" */
    public static final String EXPORT_CANCELLED = "cancelled";

    public EditorView(Context context) {
        super(context);
        setEGLContextClientVersion(3);
        // 4x MSAA 抗锯齿；低配机（堆内存 < 128MB）自动不申请
        int memoryMb = 256;
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    context.getSystemService(android.content.Context.ACTIVITY_SERVICE);
            if (am != null) memoryMb = am.getMemoryClass();
        } catch (Throwable ignored) {
            // 拿不到就按"够用"处理
        }
        setEGLConfigChooser(new MsaaConfigChooser(memoryMb >= 128));
        renderer = new EditorRenderer(model, camera, editState,
                context.getResources().getDisplayMetrics().density);
        setRenderer(renderer);
        setRenderMode(RENDERMODE_CONTINUOUSLY);
        setFocusable(true);
        resetCamera();
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    public String getGlError() {
        return renderer == null ? null : renderer.error;
    }

    /** 实时帧率（0 = 还没测到 / 无 GL 线程）；编辑器顶栏 FPS 显示用（v0.14.1） */
    public float fps() {
        return renderer == null ? 0f : renderer.getFps();
    }

    public void resetCamera() {
        camera.target = new Vec3(0f, 0.6f, 0f);
        camera.distance = 10f;
        camera.pitch = 0.40f;
        camera.yaw = 0.7f;
    }

    public void requestSelect(int id) {
        boolean changed = model.selectedId != id;
        model.selectedId = id;
        // 切换选中物体：多选集合属于旧物体轨道，清空（v0.13）；骨骼下标/骨骼轨道合法性重置（v0.14）
        clearAnimSelection();
        animKeyDragRecorded = false;
        if (changed) {
            selectedBone = 0;
            if (animTrackMode == TRACK_BONE && !canUseBoneTrack()) {
                animTrackMode = TRACK_OBJECT;
            }
        }
        if (editState.inEditMode()) {
            SceneObject sel = model.selected();
            if (sel != null) {
                ensureEditable(sel);
                editState.objectId = sel.id;
            }
            editState.clearSelection();
        }
        notifySelection();
        notifyEditState();
    }

    /* ---------------------------------------------------------------- 建模模式入口 */

    public boolean canUndo() {
        return !undoStack.isEmpty();
    }

    /** 切到建模模式（SUB_FACE / SUB_VERTEX）。失败说明当前选中的东西没法编辑 */
    public boolean enterEdit(int sub) {
        if (animMode) exitAnimMode();
        SceneObject sel = model.selected();
        if (sel == null) return false;
        if (!ensureEditable(sel)) return false;
        editState.sub = sub;
        editState.objectId = sel.id;
        editState.clearSelection();
        notifyEditState();
        return true;
    }

    public void exitEdit() {
        editState.sub = EditState.SUB_OBJECT;
        editState.objectId = -1;
        editState.clearSelection();
        notifyEditState();
    }

    /** 只能在已进入建模模式后切换子模式 */
    public boolean setEditSub(int sub) {
        if (!editState.inEditMode()) return false;
        SceneObject sel = model.selected();
        if (sel == null) return false;
        if (!ensureEditable(sel)) return false;
        editState.sub = sub;
        editState.objectId = sel.id;
        editState.clearSelection();
        notifyEditState();
        return true;
    }

    /** 同一个轴再点一次就取消锁定（自由拖动） */
    public void toggleLockedAxis(int axis) {
        editState.lockedAxis = (editState.lockedAxis == axis) ? -1 : axis;
        notifyEditState();
    }

    /**
     * 把内置原语转成可编辑网格（只在第一次进建模模式时做一次）。
     * 内置网格的 CPU 数据在 Mesh 里存着，这里拿出来焊接、把类型放大系数烘进去。
     */
    public boolean ensureEditable(SceneObject o) {
        if (o == null) return false;
        // 有骨架的物体必然已有 mesh（null 时 ensureEditable 返回 true，不会在这里改网格）
        if (o.mesh != null) return true;
        Mesh gpu = renderer.meshForType(o.type);
        if (gpu == null || gpu.cpuVertices() == null || gpu.cpuIndices() == null) return false;
        MeshData md = EditMesh.weld(gpu.cpuVertices(), gpu.cpuIndices(), SceneObject.typeScale(o.type));
        if (md.triangleCount() == 0) return false;
        o.mesh = md;
        o.meshVersion++;
        o.type = SceneObject.TYPE_CUSTOM;
        return true;
    }

    /** 挤出当前选中的面。成功后选中新的顶面，可以连续按 */
    public boolean extrudeSelectedFace() {
        SceneObject sel = model.selected();
        if (sel == null || !editState.inEditMode() || !editState.hasFace()) return false;
        if (!ensureEditable(sel)) return false;
        int regionCount = editState.faceTris.length;
        MeshData out = EditMesh.extrude(sel.mesh, editState.faceTris, EXTRUDE_STEP);
        if (out.triangleCount() <= sel.mesh.triangleCount()) return false;
        int oldTris = sel.mesh.triangleCount();
        pushUndo(sel, "挤出");
        sel.mesh = out;
        sel.meshVersion++;
        afterMeshTopologyChanged(sel);   // 顶点数/拓扑变了：有骨架就重新 autoBind + 刷新蒙皮（v0.14）
        // 约定：新顶面紧跟在"剩下的三角形"后面，长度与区域相同
        int newStart = oldTris - regionCount;
        int[] newTris = new int[regionCount];
        for (int i = 0; i < regionCount; i++) newTris[i] = newStart + i;
        editState.faceTri = newTris[0];
        editState.faceTris = newTris;
        editState.vertIndex = -1;
        notifyMeshEdited();
        notifyEditState();
        return true;
    }

    /* ---------------------------------------------------------------- 场景撤销（v0.16） */

    /**
     * 撤销上一步场景改动（进 redo 栈，可以重做）：恢复物体增删/顺序、position/rotation/scale、
     * color/material/texture/name、rest 网格与选中项；有骨架的物体自动重绑/刷新蒙皮。
     * 方法名保留 undoMesh() 以兼容旧调用方与历史按钮；实际撤销的是「场景快照」。
     */
    public boolean undoMesh() {
        if (undoStack.isEmpty()) return false;
        UndoEntry e = undoStack.remove(undoStack.size() - 1);
        // 先把当前状态存进 redo 栈（标签沿用被撤销那一步的改动名），再恢复旧快照
        redoStack.add(new UndoEntry(snapshotScene(), e.label));
        restoreScene(e.state);
        afterHistoryRestore();
        return true;
    }

    /** 重做被撤销的一步（标签沿用原改动名） */
    public boolean redoMesh() {
        if (redoStack.isEmpty()) return false;
        UndoEntry e = redoStack.remove(redoStack.size() - 1);
        undoStack.add(new UndoEntry(snapshotScene(), e.label));
        restoreScene(e.state);
        afterHistoryRestore();
        return true;
    }

    public boolean canRedo() {
        return !redoStack.isEmpty();
    }

    /** 历史面板用：最近一步在前 */
    public String[] undoLabels() {
        int n = undoStack.size();
        String[] out = new String[n];
        for (int i = 0; i < n; i++) out[i] = undoStack.get(n - 1 - i).label;
        return out;
    }

    /** 当前可撤销步数（v0.16，历史面板/测试用；上限 UNDO_LIMIT=40） */
    public int undoCount() {
        return undoStack.size();
    }

    /** 当前可重做步数（v0.16，历史面板/测试用） */
    public int redoCount() {
        return redoStack.size();
    }

    /**
     * 记录一步场景撤销（v0.16）：在直接改 model / SceneObject 之前调用，把当前场景
     * （物体增删与顺序、position/rotation/scale/color/material/texture/name、rest 网格、
     * 选中项、nextId）整体入栈；label 显示在历史面板，null 按「编辑」。新改动清空重做栈。
     * 动画模式下抓的是基础姿态（animBase），不会把播放/预览姿态写成正式姿态。
     */
    public void recordUndo(String label) {
        pushSceneUndo(label);
    }

    /**
     * 捕获当前场景快照但不入栈（v0.16）：给「编辑会话」用（如属性面板输入框：首次有效改动前
     * 抓快照，失焦/回车/点别处/其他可撤销操作前再 commitUndoSnapshot 入栈，连续输入只记一步）。
     * 返回的凭据是内部快照对象，只应原样交给 commitUndoSnapshot。
     */
    public Object captureUndoSnapshot() {
        return snapshotScene();
    }

    /** 把 captureUndoSnapshot() 得到的快照作为一步撤销入栈；凭据不是本类快照时返回 false */
    public boolean commitUndoSnapshot(Object token, String label) {
        if (!(token instanceof SceneModel.Snapshot)) return false;
        pushUndoEntry(new UndoEntry((SceneModel.Snapshot) token, undoLabel(label)));
        return true;
    }

    /**
     * 当前场景快照：物体/选中项/nextId。动画模式下 position/rotation/scale 记的是「基础姿态」
     * （animBase），不是播放/预览的显示姿态 —— 否则退出动画后再撤销会把显示姿态写成正式姿态。
     * rig/anim/rigAnim 共享引用：它们由 AnimHistory 与骨架操作负责，场景撤销不回退。
     */
    private SceneModel.Snapshot snapshotScene() {
        SceneModel.Snapshot snap = model.snapshot();
        if (animMode && animBase != null) {
            for (int i = 0; i < snap.objects.size(); i++) {
                SceneObject s = snap.objects.get(i);
                float[] b = animBase.get(Integer.valueOf(s.id));
                if (b != null && b.length >= 9) {
                    s.position = new Vec3(b[0], b[1], b[2]);
                    s.rotation = new Vec3(b[3], b[4], b[5]);
                    s.scale = new Vec3(b[6], b[7], b[8]);
                }
            }
        }
        return snap;
    }

    /**
     * 恢复场景快照（v0.16）：
     *  - 按 id 就地回填现有 SceneObject 字段（保留对象引用：RigEditTest 持有的 o 仍有效）；
     *  - 快照里有、当前没有的物体按轻量副本加回；当前有、快照里没有的移除；顺序按快照恢复；
     *  - 恢复 selectedId 与 nextId；rest 网格变了就按现有逻辑 autoBind + 刷新蒙皮，
     *    网格没变但有骨架也重算一次 skinnedMesh，保证撤销/重做后蒙皮是最新的；
     *  - 动画模式下把变换写回 animBase（基础姿态），需要时重采样显示姿态；
     *  - 现有对象的 rig/anim/rigAnim 不回填（由 AnimHistory / 骨架操作负责）；加回的物体
     *    直接带快照里共享的骨架/轨道引用并刷新蒙皮；
     *  - 恢复后选中项变了：清空建模面/点/边选择与旧轨道的动画键选择（与 requestSelect 对齐）。
     */
    private void restoreScene(SceneModel.Snapshot snap) {
        if (snap == null) return;
        boolean animActive = animMode && animBase != null;
        int prevSelected = model.selectedId;
        HashMap<Integer, SceneObject> current = new HashMap<Integer, SceneObject>();
        for (int i = 0; i < model.objects.size(); i++) {
            SceneObject o = model.objects.get(i);
            if (o != null) current.put(Integer.valueOf(o.id), o);
        }
        ArrayList<SceneObject> next = new ArrayList<SceneObject>(snap.objects.size());
        ArrayList<SceneObject> readded = new ArrayList<SceneObject>();
        boolean animResample = false;
        for (int i = 0; i < snap.objects.size(); i++) {
            SceneObject s = snap.objects.get(i);
            if (s == null) continue;
            SceneObject o = current.remove(Integer.valueOf(s.id));
            if (o == null) {
                // 快照里缺失的物体：按轻量副本加回（mesh/texture/anim/rig 引用共享，蒙皮下面重算）
                o = s.snapshotCopy();
                o.skinnedMesh = null;
                o.rigPoseVersion = 0;
                readded.add(o);
                next.add(o);
                if (animActive) {
                    putAnimBase(animBase, o, s);
                    if (hasAnimTrack(o) || hasRigAnim(o)) animResample = true;
                }
            } else {
                // 按 id 就地回填，保留对象引用
                boolean meshChanged = applySnapshotFields(o, s);
                next.add(o);
                if (animActive) {
                    float[] base = animBase.get(Integer.valueOf(o.id));
                    if (base == null || base.length < 9) {
                        // 进入动画模式后才出现的物体：补一份基础姿态，退出动画时也能还原
                        putAnimBase(animBase, o, s);
                        if (hasAnimTrack(o) || hasRigAnim(o)) animResample = true;
                    } else if (!sameTransform(base, s)) {
                        writeTransform(base, s);
                        if (hasAnimTrack(o) || hasRigAnim(o)) animResample = true;
                    }
                    // 无动画轨的物体直接跟基础姿态走；有动画轨的留给 applyAnimAt 重采样，显示姿态不跳
                    if (!hasAnimTrack(o)) {
                        o.position = s.position;
                        o.rotation = s.rotation;
                        o.scale = s.scale;
                    }
                } else {
                    o.position = s.position;
                    o.rotation = s.rotation;
                    o.scale = s.scale;
                }
                if (meshChanged) afterMeshTopologyChanged(o);
                else if (o.rig != null && o.mesh != null) refreshRig(o);
            }
        }
        // 当前有、快照里没有的物体（快照之后新增/复制/导入的）不再出现。
        // 动画模式下顺手清掉它们的基础姿态记录：id 之后被新物体复用时不会串用旧基础姿态。
        for (Integer removedId : current.keySet()) {
            if (animActive) {
                animBase.remove(removedId);
                if (rigBase != null) rigBase.remove(removedId);
            }
        }
        // 原地替换列表内容而不是 clear 成空表：GL 线程按索引遍历 model.objects，避免中间出现空洞/越界。
        int oldSize = model.objects.size();
        int newSize = next.size();
        int common = Math.min(oldSize, newSize);
        for (int i = 0; i < common; i++) model.objects.set(i, next.get(i));
        if (newSize > oldSize) {
            for (int i = oldSize; i < newSize; i++) model.objects.add(next.get(i));
        } else if (newSize < oldSize) {
            model.objects.subList(newSize, oldSize).clear();
        }
        model.setNextId(snap.nextId);
        model.selectedId = snap.selectedId;
        // 加回的物体：有骨架就按快照网格重新 autoBind + 刷新蒙皮（共享骨架可能已按别的拓扑绑定过）
        for (int i = 0; i < readded.size(); i++) {
            SceneObject o = readded.get(i);
            if (o.rig != null && o.mesh != null) afterMeshTopologyChanged(o);
        }
        // 建模选中态跟着恢复后的选中物体走（与旧 undoMesh 一致：清面/点/边选择并指向选中项）
        editState.objectId = model.selectedId;
        editState.clearSelection();
        // 选中物体变了：清掉属于旧轨道的动画键选择/骨骼下标（与 requestSelect 对齐）
        if (prevSelected != model.selectedId) {
            clearAnimSelection();
            animKeyDragRecorded = false;
            selectedBone = 0;
            if (animTrackMode == TRACK_BONE && !canUseBoneTrack()) {
                animTrackMode = TRACK_OBJECT;
            }
        }
        if (animActive && animResample) applyAnimAt(animTime);
    }

    /**
     * 把快照字段就地回填到现有对象；返回 rest 网格是否被替换（决定要不要 autoBind）。
     * 不动 anim/rig/rigAnim。快照里 mesh==null 但当前已转成可编辑网格（ensureEditable 不在撤销栈里）时，
     * 保留当前网格/类型，不把物体降回内置原语。
     */
    private boolean applySnapshotFields(SceneObject o, SceneObject s) {
        o.name = s.name;
        o.color = s.color;
        o.material = s.material;
        o.texture = s.texture;
        o.textureName = s.textureName;
        boolean meshChanged = false;
        if (s.mesh != null) {
            meshChanged = o.mesh != s.mesh;
            o.mesh = s.mesh;
            o.meshVersion = s.meshVersion;
            o.type = s.type;
        } else if (o.mesh == null) {
            o.type = s.type;
        }
        return meshChanged;
    }

    /** 撤销/重做后统一收尾：请求重绘 + 通知界面（选中/网格/建模态）；测试里 listener/renderer 可能为空 */
    private void afterHistoryRestore() {
        requestRender();
        notifySelection();
        notifyMeshEdited();
        notifyEditState();
    }

    private static boolean hasAnimTrack(SceneObject o) {
        return o != null && o.anim != null && !o.anim.isEmpty();
    }

    private static boolean hasRigAnim(SceneObject o) {
        return o != null && o.rig != null && o.mesh != null && o.rigAnim != null && !o.rigAnim.isEmpty();
    }

    /** 把快照 s 的变换写进 animBase 里该物体的 9 项基础姿态（没有就补一条） */
    private static void putAnimBase(HashMap<Integer, float[]> base, SceneObject o, SceneObject s) {
        float[] b = base.get(Integer.valueOf(o.id));
        if (b == null || b.length < 9) {
            b = new float[9];
            base.put(Integer.valueOf(o.id), b);
        }
        writeTransform(b, s);
    }

    private static void writeTransform(float[] b, SceneObject s) {
        b[0] = s.position.x;
        b[1] = s.position.y;
        b[2] = s.position.z;
        b[3] = s.rotation.x;
        b[4] = s.rotation.y;
        b[5] = s.rotation.z;
        b[6] = s.scale.x;
        b[7] = s.scale.y;
        b[8] = s.scale.z;
    }

    private static boolean sameTransform(float[] b, SceneObject s) {
        return b != null && b.length >= 9
                && b[0] == s.position.x && b[1] == s.position.y && b[2] == s.position.z
                && b[3] == s.rotation.x && b[4] == s.rotation.y && b[5] == s.rotation.z
                && b[6] == s.scale.x && b[7] == s.scale.y && b[8] == s.scale.z;
    }

    /** 用画好的轮廓生成旋转体，落到地面上并选中 */
    public boolean createLathe(float[] radii, float[] heights) {
        if (radii == null || heights == null) return false;
        if (radii.length != heights.length || radii.length < 2) return false;
        MeshData md = EditMesh.lathe(radii, heights, 28);
        if (md.triangleCount() == 0) return false;
        pushSceneUndo("旋转体");
        SceneObject o = model.addCustom(md);
        float[] b = md.bounds();
        o.position = new Vec3(0f, b[4] > b[1] ? -b[1] : 0f, 0f);
        editState.objectId = o.id;
        editState.clearSelection();
        notifySelection();
        notifyMeshEdited();
        notifyEditState();
        return true;
    }

    /** 导入的模型：落到原点并选中（解析在 io.ModelImporter 里做，这里只管放进场景） */
    public boolean addImportedMesh(MeshData mesh) {
        if (mesh == null || mesh.triangleCount() == 0) return false;
        pushSceneUndo("导入模型");
        SceneObject o = model.addCustom(mesh);
        float[] b = mesh.bounds();
        o.position = new Vec3(0f, b[4] > b[1] ? -b[1] : 0f, 0f);
        editState.objectId = o.id;
        editState.clearSelection();
        notifySelection();
        notifyMeshEdited();
        notifyEditState();
        return true;
    }

    /**
     * 导入带骨架的模型（v0.16，配合 ModelImporter.importRigged）：
     * 普通网格导入成功后挂上 rig / rigAnim 并刷新蒙皮缓存；rig 为空时与旧 addImportedMesh(mesh) 等价。
     * 权重/绑定由导入器生成（与 mesh 顶点一一对应，绑定姿态=rest），这里不再 autoBind，只刷新 skinnedMesh。
     * 撤销快照在 pushSceneUndo("导入模型") 时抓的是导入前的场景，含 rig 的物体随撤销/重做整体恢复。
     */
    public boolean addImportedMesh(MeshData mesh, Skeleton rig, RigAnim anim) {
        if (!addImportedMesh(mesh)) return false;
        if (rig == null || rig.bones == null || rig.bones.isEmpty()) return true;
        SceneObject o = model.selected();
        if (o == null) return true;
        o.rig = rig;
        o.rigAnim = (anim != null && !anim.isEmpty()) ? anim : null;
        o.rigPoseVersion = 0; // 新物体：从 0 开始，refreshRig 会递增到 1
        refreshRig(o);
        syncOverlayHints();
        notifySelection();
        notifyAnim();
        requestRender();
        return true;
    }

    /* ---------------------------------------------------------------- 建模工具 */

    /** 把当前选中的边扩展成整圈边环（立方体一条棱 → 围一圈 4 条） */
    public boolean selectEdgeLoop() {
        SceneObject sel = model.selected();
        if (sel == null || !ensureEditable(sel)) return false;
        if (editState.sub != EditState.SUB_EDGE || !editState.hasEdge()) return false;
        int[] loop = EdgeLoop.loop(sel.mesh, editState.edgeIndex);
        if (loop == null || loop.length == 0) return false;
        editState.edgeLoop = loop;
        notifyEditState();
        return true;
    }

    /** Loop 细分一次：方块这类低模可以越分越圆 */
    public boolean subdivideSelected() {
        SceneObject sel = model.selected();
        if (sel == null || !ensureEditable(sel)) return false;
        if (sel.mesh.triangleCount() <= 0 || sel.mesh.triangleCount() > 20000) return false;
        pushUndo(sel, "细分");
        try {
            sel.mesh = Subdivide.loop(sel.mesh);
        } catch (Throwable t) {
            return false; // 细分后顶点超 short 索引上限之类，宁可不动
        }
        sel.meshVersion++;
        afterMeshTopologyChanged(sel);   // 顶点数变了：重新 autoBind + 刷新蒙皮（v0.14）
        editState.clearSelection();
        notifySelection();
        notifyMeshEdited();
        notifyEditState();
        return true;
    }

    /** 全局焊接：把重合的顶点并掉（挤出、拖点之后常用） */
    public boolean weldSelected() {
        SceneObject sel = model.selected();
        if (sel == null || !ensureEditable(sel)) return false;
        pushUndo(sel, "焊接");
        sel.mesh = EdgeEdit.weldAll(sel.mesh);
        sel.meshVersion++;
        afterMeshTopologyChanged(sel);   // 顶点数变了：重新 autoBind + 刷新蒙皮（v0.14）
        editState.clearSelection();
        notifySelection();
        notifyMeshEdited();
        notifyEditState();
        return true;
    }

    /** 删除选中的面：做开口、挖洞用 */
    public boolean deleteSelectedFace() {
        SceneObject sel = model.selected();
        if (sel == null || !ensureEditable(sel)) return false;
        if (!editState.hasFace()) return false;
        pushUndo(sel, "删面");
        sel.mesh = EdgeEdit.deleteTriangles(sel.mesh, editState.faceTris);
        sel.meshVersion++;
        afterMeshTopologyChanged(sel);   // 删面后顶点数可能变：重新 autoBind + 刷新蒙皮（v0.14）
        editState.clearSelection();
        notifySelection();
        notifyMeshEdited();
        notifyEditState();
        return true;
    }

    /** 用画好的多边形沿高度挤出成一个实体（任意截面） */
    public boolean addPolygonShape(float[] xs, float[] zs, float height) {
        try {
            MeshData md = ShapeMesh.extrudePolygon(xs, zs, height);
            return addShape(md, "多边形") != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 把一份网格加进场景（更多原语、细分结果都走这里），自动选中并落地；改动前记一步场景撤销 */
    public SceneObject addShape(MeshData mesh, String name) {
        if (mesh == null || mesh.triangleCount() == 0) return null;
        pushSceneUndo(name != null && name.length() > 0 ? "添加 " + name : "添加物体");
        SceneObject o = model.addCustom(mesh);
        if (name != null && name.length() > 0) o.name = name;
        float[] b = mesh.bounds();
        o.position = new Vec3(0f, b[4] > b[1] ? -b[1] : 0f, 0f);
        editState.objectId = o.id;
        editState.clearSelection();
        notifySelection();
        notifyMeshEdited();
        notifyEditState();
        return o;
    }

    /** addShape 的别名（v0.16）：把一份自定义网格加进场景并记一步场景撤销；name 可为空 */
    public SceneObject addCustomMesh(MeshData mesh, String name) {
        return addShape(mesh, name);
    }

    /** 导出用的遍历接口 */
    public interface MeshVisitor {
        void visit(String name, MeshData mesh, Mat4 world);
    }

    /**
     * 遍历场景里每个物体的可导出网格。内置原语会先转成可编辑网格 ——
     * 反正导出之后用户也可能继续编辑它，转换不会丢东西。
     * v0.16：带骨架的物体导出**当前姿态**（按 rig 现场蒙皮，不依赖缓存是否最新）；
     * 没有骨架的物体照旧导出 rest 网格。坐标系不变（骨骼绑定在网格局部空间）。
     */
    public int visitExportMeshes(MeshVisitor visitor) {
        if (visitor == null) return 0;
        int n = 0;
        for (int i = 0; i < model.objects.size(); i++) {
            SceneObject o = model.objects.get(i);
            if (o == null) continue;
            if (o.mesh == null && !ensureEditable(o)) continue;
            if (o.mesh == null || o.mesh.triangleCount() == 0) continue;
            MeshData out = o.mesh;
            if (o.rig != null && o.rig.bones.size() > 0) {
                try {
                    out = o.rig.deform(o.mesh);
                } catch (Throwable ignored) {
                    out = o.mesh; // 蒙皮失败退回 rest，不让导出整体失败
                }
            }
            visitor.visit(o.name, out == null ? o.mesh : out, o.matrix());
            n++;
        }
        return n;
    }

    /**
     * 网格编辑入口用（保持旧签名与旧守卫）：改动前把场景快照入栈；
     * o 为空或还没转成可编辑网格时不动撤销栈（调用方都先 ensureEditable 再 pushUndo）。
     */
    private void pushUndo(SceneObject o, String label) {
        if (o == null || o.mesh == null) return;
        pushSceneUndo(label);
    }

    /** 把当前场景快照作为一步撤销入栈；新改动清空重做栈，超过 UNDO_LIMIT 丢最旧的 */
    private void pushSceneUndo(String label) {
        pushUndoEntry(new UndoEntry(snapshotScene(), undoLabel(label)));
    }

    private void pushUndoEntry(UndoEntry entry) {
        if (entry == null) return;
        undoStack.add(entry);
        while (undoStack.size() > UNDO_LIMIT) undoStack.remove(0);
        redoStack.clear(); // 新的改动会让"重做"失效
    }

    private static String undoLabel(String label) {
        return label == null || label.length() == 0 ? "编辑" : label;
    }

    /* ---------------------------------------------------------------- 边拖动 */

    private void moveEdge(float x, float y) {
        SceneObject sel = model.selected();
        if (sel == null || sel.mesh == null || !editState.hasEdge()) return;
        Picking.Ray ray = screenRay(x, y);
        if (ray == null) return;
        if (!dragActive) {
            if (!passedDragSlop(x, y)) return;
            if (!initEdgeDrag(sel, ray)) return;
        }
        Vec3 hit = Picking.rayPlane(ray, dragPlanePoint, dragPlaneNormal);
        if (hit == null) return;
        Vec3 worldDelta = hit.sub(dragStartHit);
        if (editState.lockedAxis >= 0) {
            Vec3 axis = axisDir(editState.lockedAxis);
            worldDelta = axis.mul(worldDelta.dot(axis));
        }
        Vec3 localDelta = sel.matrix().invert().transformDirection(worldDelta);
        sel.mesh = EditMesh.moveVertices(dragBase, dragVerts, localDelta);
        sel.meshVersion++;
        afterMeshMoved(sel);   // 仅位置变化：权重仍有效，只重算蒙皮（v0.14）
        if (listener != null) listener.onMeshEdited();
    }

    private boolean initEdgeDrag(SceneObject sel, Picking.Ray ray) {
        int va = editState.edgeA;
        int vb = editState.edgeB;
        if (va < 0 || vb < 0 || va >= sel.mesh.vertexCount() || vb >= sel.mesh.vertexCount()) return false;
        float aspect = renderer.viewH == 0 ? 1f : (float) renderer.viewW / (float) renderer.viewH;
        Vec3 eye = camera.position(aspect);
        dragPlaneNormal = camera.target.sub(eye).normalize();
        // 有边环就拖整圈，没有就拖这一条边的两个端点
        if (editState.edgeLoop != null && editState.edgeLoop.length > 0) {
            dragVerts = uniqueVerts(sel.mesh, edgeLoopTriangles(sel.mesh, editState.edgeLoop));
            if (dragVerts.length == 0) dragVerts = new int[] { va, vb };
        } else {
            dragVerts = new int[] { va, vb };
        }
        Mat4 m = sel.matrix();
        dragPlanePoint = m.transformPoint(
                sel.mesh.vertex(va).add(sel.mesh.vertex(vb)).mul(0.5f));
        Vec3 start = Picking.rayPlane(ray, dragPlanePoint, dragPlaneNormal);
        if (start == null) return false;
        dragStartHit = start;
        dragBase = sel.mesh;
        pushUndo(sel, "拖边");
        dragActive = true;
        return true;
    }

    /* ---------------------------------------------------------------- 触摸 */

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        // 动画播放中不接受触摸：避免一边播一边拖乱姿态（先暂停再操作）
        if (animMode && animPlaying) return true;
        int action = e.getActionMasked();

        if (action == MotionEvent.ACTION_POINTER_DOWN && e.getPointerCount() >= 2) {
            pinchLast = distance(e);
            gesture = G_NONE;
            boneDragIndex = -1;
            boneDragStart = null;
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_UP) {
            pinchLast = 0f;
            return true;
        }

        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                lastX = e.getX();
                lastY = e.getY();
                downX = lastX;
                downY = lastY;
                dragActive = false;
                objectDragRecorded = false;
                beginGesture(lastX, lastY);
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (e.getPointerCount() >= 2) {
                    float d = distance(e);
                    if (pinchLast > 1f && d > 1f) {
                        camera.zoom(pinchLast / d);
                    }
                    pinchLast = d;
                    return true;
                }
                float mx = e.getX();
                float my = e.getY();
                float dx = mx - lastX;
                float dy = my - lastY;
                lastX = mx;
                lastY = my;
                handleMove(mx, my, dx, dy);
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                // 单指轻点（非拖动）收尾：先按当前手势判断是否点中关节，再统一清手势状态
                if (action == MotionEvent.ACTION_UP) handleTap(e.getX(), e.getY());
                gesture = G_NONE;
                axisIndex = -1;
                dragActive = false;
                objectDragRecorded = false;
                boneDragIndex = -1;
                boneDragStart = null;
                return true;
            }
            default:
                return true;
        }
    }

    private void beginGesture(float x, float y) {
        // 骨骼轨道（v0.14）：单指拖动 = 旋转当前选中骨骼的姿态，不做手柄/拾取/转视角
        if (animMode && animTrackMode == TRACK_BONE) {
            SceneObject sel = model.selected();
            int bi = selectedBoneIndex();
            if (sel != null && sel.rig != null && bi >= 0 && bi < sel.rig.bones.size()) {
                Skeleton.Bone bone = sel.rig.bones.get(bi);
                if (bone != null) {
                    gesture = G_BONE;
                    boneDragIndex = bi;
                    Vec3 sr = bone.poseRot == null ? Vec3.zero() : bone.poseRot;
                    boneDragStart = new Vec3(sr.x, sr.y, sr.z);
                    return;
                }
            }
            gesture = G_NONE;   // 骨骼轨道但当前没有可用骨骼：这次触摸不做任何拖拽
            return;
        }
        if (editState.inEditMode()) {
            if (beginEditGesture(x, y)) return;
            // 建模模式下空白处只转视角，不切换物体（免得手滑改错对象）
            gesture = G_ORBIT;
            return;
        }

        // 1) 先看有没有抓住手柄
        if (model.selected() != null) {
            int axis = hitAxis(x, y);
            if (axis >= 0) {
                axisIndex = axis;
                gesture = G_AXIS;
                axisOrigin = model.selected().position;
                // 拖手柄时也要有起始位置：以前只在"拖物体"分支赋值，先拖手柄会 NPE
                moveOrigin = model.selected().position;
                Picking.Ray ray = screenRay(x, y);
                Vec3 dir = axisDir(axis);
                axisT0 = ray == null ? Float.NaN : Picking.closestTOnLine(ray, axisOrigin, dir);
                return;
            }
        }

        // 2) 再试拾取物体
        SceneObject hit = pickAt(x, y);
        if (hit != null) {
            if (hit.id != model.selectedId) {
                // 点 3D 视图切换选中物体：同样清空多选集合（v0.13）；骨骼下标/骨骼轨道合法性重置（v0.14）
                clearAnimSelection();
                animKeyDragRecorded = false;
                selectedBone = 0;
                if (animTrackMode == TRACK_BONE && !hasRig(hit)) {
                    animTrackMode = TRACK_OBJECT;
                }
            }
            model.selectedId = hit.id;
            gesture = G_GROUND;
            moveOrigin = hit.position;
            Picking.Ray ray = screenRay(x, y);
            groundStart = ray == null ? null : Picking.rayPlaneY(ray, hit.position.y);
            notifySelection();
            return;
        }

        // 3) 空白处转视角
        gesture = G_ORBIT;
    }

    /** 建模模式的按下处理；返回 false 表示这次触摸不是"操作网格"，交给转视角 */
    private boolean beginEditGesture(float x, float y) {
        SceneObject sel = model.selected();
        if (sel == null || !ensureEditable(sel)) return false;
        Picking.Ray ray = screenRay(x, y);
        if (ray == null) return false;

        if (editState.sub == EditState.SUB_FACE) {
            int tri = MeshPick.pickFace(sel.mesh, sel.matrix(), ray);
            if (tri < 0) return false;
            int[] region = EditMesh.connectedCoplanar(sel.mesh, tri);
            editState.faceTri = tri;
            editState.faceTris = region != null && region.length > 0 ? region : new int[] { tri };
            editState.vertIndex = -1;
            editState.edgeIndex = -1;
            editState.edgeA = -1;
            editState.edgeB = -1;
            editState.objectId = sel.id;
            gesture = G_FACE;
            notifyEditState();
            return true;
        }

        if (editState.sub == EditState.SUB_VERTEX) {
            float tol = 26f * density();
            int v = MeshPick.pickVertex(sel.mesh, viewProj(), sel.matrix(),
                    renderer.viewW, renderer.viewH, x, y, tol);
            if (v < 0) return false;
            editState.vertIndex = v;
            editState.faceTri = -1;
            editState.faceTris = null;
            editState.edgeIndex = -1;
            editState.edgeA = -1;
            editState.edgeB = -1;
            editState.objectId = sel.id;
            gesture = G_VERTEX;
            notifyEditState();
            return true;
        }

        if (editState.sub == EditState.SUB_EDGE) {
            float tol = 22f * density();
            int ei = MeshPick.pickEdge(sel.mesh, viewProj(), sel.matrix(),
                    renderer.viewW, renderer.viewH, x, y, tol);
            if (ei < 0) return false;
            int[] ev = EdgeEdit.edgeVerts(sel.mesh, ei);
            if (ev == null || ev.length < 2) return false;
            editState.edgeIndex = ei;
            editState.edgeA = ev[0];
            editState.edgeB = ev[1];
            editState.faceTri = -1;
            editState.faceTris = null;
            editState.vertIndex = -1;
            editState.objectId = sel.id;
            gesture = G_EDGE;
            notifyEditState();
            return true;
        }
        return false;
    }

    /**
     * 单指轻点收尾（v0.16）：对象模式（非建模子模式）下，若点在当前选中带骨架物体的关节屏幕投影
     * BONE_PICK_RADIUS_DP（24dp）内，选中最近骨骼（setSelectedBoneIndex）。
     * 累计位移超过 DRAG_SLOP_DP 的拖动、双指缩放（ACTION_POINTER_DOWN 已把 gesture 置 G_NONE）、
     * 建模子模式（点选/拖拽归顶点/面/边）都不触发；只认当前选中物体的关节，不误选别的物体。
     * 命中后 setSelectedBoneIndex 走既有 onAnimationChanged 通知，再补一次 onSelectionChanged 刷新 UI。
     */
    private void handleTap(float x, float y) {
        if (editState.inEditMode()) return; // 建模子模式：不抢网格点选/拖拽
        // 只有单指对象手势收尾才可能点骨：转视角/拖物体/拖手柄/骨骼轨道拖骨；双指缩放收尾是 G_NONE
        if (gesture != G_ORBIT && gesture != G_GROUND && gesture != G_AXIS && gesture != G_BONE) return;
        float slop = DRAG_SLOP_DP * density();
        float dx = x - downX;
        float dy = y - downY;
        if (dx * dx + dy * dy > slop * slop) return; // 拖动，不是 tap
        if (renderer == null) return; // 未初始化 GL（测试/异常）兜底
        SceneObject sel = model.selected();
        if (!hasRig(sel)) return;     // 只对"有骨架物体"启用
        int bi = pickBone(x, y);
        if (bi < 0 || bi == selectedBone) return; // 没点中 / 已经是这根（含越界时按字段纠正）
        setSelectedBoneIndex(bi);     // 夹取 + 清多选 + notifyAnim（onAnimationChanged）
        notifySelection();            // 选中变化通知：状态栏/检查器/动画 UI 一起刷新
        requestRender();
    }

    private void handleMove(float x, float y, float dx, float dy) {
        if (gesture == G_BONE) {
            moveBone(x, y);
            return;
        }
        if (gesture == G_ORBIT) {
            camera.orbit(-dx, -dy);
            return;
        }
        if (gesture == G_FACE) {
            moveFace(x, y);
            return;
        }
        if (gesture == G_VERTEX) {
            moveVertex(x, y);
            return;
        }
        if (gesture == G_EDGE) {
            moveEdge(x, y);
            return;
        }

        SceneObject sel = model.selected();
        if (sel == null) return;
        Picking.Ray ray = screenRay(x, y);
        if (ray == null) return;

        if (gesture == G_AXIS && axisIndex >= 0 && !Float.isNaN(axisT0)
                && axisOrigin != null && moveOrigin != null) {
            float t = Picking.closestTOnLine(ray, axisOrigin, axisDir(axisIndex));
            if (Float.isNaN(t)) return;
            float delta = t - axisT0;
            Vec3 next;
            if (axisIndex == 0) {
                next = new Vec3(round2(moveOrigin.x + delta), sel.position.y, sel.position.z);
            } else if (axisIndex == 1) {
                next = new Vec3(sel.position.x, round2(moveOrigin.y + delta), sel.position.z);
            } else {
                next = new Vec3(sel.position.x, sel.position.y, round2(moveOrigin.z + delta));
            }
            applyObjectDragMove(sel, next);
            if (listener != null) listener.onObjectMoved();
        } else if (gesture == G_GROUND && groundStart != null && moveOrigin != null) {
            Vec3 p = Picking.rayPlaneY(ray, moveOrigin.y);
            if (p == null) return;
            Vec3 next = new Vec3(
                    round2(moveOrigin.x + (p.x - groundStart.x)),
                    moveOrigin.y,
                    round2(moveOrigin.z + (p.z - groundStart.z)));
            applyObjectDragMove(sel, next);
            if (listener != null) listener.onObjectMoved();
        }
    }

    /**
     * 对象拖动落位（v0.16，G_AXIS / G_GROUND 共用）：真正改变位置前，若本次拖动还没记过撤销，
     * 先把拖动前的场景快照入栈（连续拖动只记一步；在 ACTION_DOWN/UP 复位标志）。
     * 动画模式下拖动只改显示姿态、退出动画会被还原，不记场景撤销（避免把预览姿态存进正式状态）。
     * 返回是否真的改了位置。
     */
    private boolean applyObjectDragMove(SceneObject sel, Vec3 next) {
        if (sel == null || next == null) return false;
        Vec3 cur = sel.position;
        if (cur.x == next.x && cur.y == next.y && cur.z == next.z) return false;
        if (!animMode && !objectDragRecorded) {
            pushSceneUndo("移动");
            objectDragRecorded = true;
        }
        sel.position = next;
        return true;
    }

    /**
     * 骨骼姿态拖动（v0.14）：按按下后的累计位移（像素 → dp）改当前骨骼 poseRot：
     * 竖拖调 x、横拖调 y（0.4 度/dp），z 保持起始值；即时 refreshRig 刷新蒙皮。
     * 不写 AnimHistory、不自动打键（与物体/相机轨道"拖完再点打关键帧"的语义一致）。
     */
    private void moveBone(float x, float y) {
        SceneObject sel = model.selected();
        if (sel == null || sel.rig == null || boneDragStart == null) return;
        int bi = boneDragIndex;
        if (bi < 0 || bi >= sel.rig.bones.size()) return;
        Skeleton.Bone bone = sel.rig.bones.get(bi);
        if (bone == null) return;
        float[] rot = boneDragPose(boneDragStart, x - downX, y - downY, density());
        bone.poseRot = new Vec3(rot[0], rot[1], rot[2]);
        refreshRig(sel);
        requestRender();
    }

    /**
     * 骨骼姿态拖动的纯数学（v0.14，公开静态便于 JVM 测试）：按拖动位移（像素）与屏幕密度换算成 dp，
     * 竖拖调 poseRot.x、横拖调 poseRot.y（0.4 度/dp），z 保持起始值；密度非法按 1。
     * 返回新数组 {x, y, z}（度）；startRot 为 null 按零姿态。
     */
    public static float[] boneDragPose(Vec3 startRot, float dxPx, float dyPx, float density) {
        float sx = startRot == null ? 0f : startRot.x;
        float sy = startRot == null ? 0f : startRot.y;
        float sz = startRot == null ? 0f : startRot.z;
        float d = (density > 0f && !Float.isNaN(density)) ? density : 1f;
        float dpx = dxPx / d;
        float dpy = dyPx / d;
        return new float[] { sx + dpy * 0.4f, sy + dpx * 0.4f, sz };
    }

    /* ---------------------------------------------------------------- 建模拖拽 */

    private boolean passedDragSlop(float x, float y) {
        float ddx = x - downX;
        float ddy = y - downY;
        float slop = DRAG_SLOP_DP * density();
        return ddx * ddx + ddy * ddy > slop * slop;
    }

    private void moveFace(float x, float y) {
        SceneObject sel = model.selected();
        if (sel == null || sel.mesh == null) return;
        Picking.Ray ray = screenRay(x, y);
        if (ray == null) return;

        if (!dragActive) {
            if (!passedDragSlop(x, y)) return;
            if (!initFaceDrag(sel, ray)) return;
        }

        float t = Picking.closestTOnLine(ray, dragAnchor, dragDir);
        if (Float.isNaN(t)) return;
        Vec3 worldDelta = dragDir.mul(t - dragT0);
        Vec3 localDelta = sel.matrix().invert().transformDirection(worldDelta);
        sel.mesh = EditMesh.moveVertices(dragBase, dragVerts, localDelta);
        sel.meshVersion++;
        afterMeshMoved(sel);   // 仅位置变化：权重仍有效，只重算蒙皮（v0.14）
        if (listener != null) listener.onMeshEdited();
    }

    private boolean initFaceDrag(SceneObject sel, Picking.Ray ray) {
        if (!editState.hasFace()) return false;
        int[] verts = uniqueVerts(sel.mesh, editState.faceTris);
        if (verts.length == 0) return false;

        Mat4 model = sel.matrix();
        Vec3 localNormal = EditMesh.faceNormal(sel.mesh, editState.faceTris);
        if (editState.lockedAxis >= 0) {
            dragDir = axisDir(editState.lockedAxis);
        } else {
            dragDir = model.transformDirection(localNormal).normalize();
        }

        Vec3 c = Vec3.zero();
        for (int i = 0; i < verts.length; i++) c = c.add(sel.mesh.vertex(verts[i]));
        c = c.mul(1f / verts.length);
        dragAnchor = model.transformPoint(c);
        float t0 = Picking.closestTOnLine(ray, dragAnchor, dragDir);
        if (Float.isNaN(t0)) return false;

        dragVerts = verts;
        dragBase = sel.mesh;
        dragT0 = t0;
        pushUndo(sel, "拖面");
        dragActive = true;
        return true;
    }

    private void moveVertex(float x, float y) {
        SceneObject sel = model.selected();
        if (sel == null || sel.mesh == null || editState.vertIndex < 0) return;
        Picking.Ray ray = screenRay(x, y);
        if (ray == null) return;

        if (!dragActive) {
            if (!passedDragSlop(x, y)) return;
            if (!initVertexDrag(sel, ray)) return;
        }

        Vec3 hit = Picking.rayPlane(ray, dragPlanePoint, dragPlaneNormal);
        if (hit == null) return;
        Vec3 worldDelta = hit.sub(dragStartHit);
        if (editState.lockedAxis >= 0) {
            Vec3 axis = axisDir(editState.lockedAxis);
            worldDelta = axis.mul(worldDelta.dot(axis));
        }
        Vec3 localDelta = sel.matrix().invert().transformDirection(worldDelta);
        sel.mesh = EditMesh.moveVertices(dragBase, new int[] { dragVertexIndex }, localDelta);
        sel.meshVersion++;
        afterMeshMoved(sel);   // 仅位置变化：权重仍有效，只重算蒙皮（v0.14）
        if (listener != null) listener.onMeshEdited();
    }

    private boolean initVertexDrag(SceneObject sel, Picking.Ray ray) {
        float aspect = renderer.viewH == 0 ? 1f : (float) renderer.viewW / (float) renderer.viewH;
        Vec3 eye = camera.position(aspect);
        dragPlaneNormal = camera.target.sub(eye).normalize();
        dragVertexIndex = editState.vertIndex;
        dragPlanePoint = sel.matrix().transformPoint(sel.mesh.vertex(dragVertexIndex));
        Vec3 start = Picking.rayPlane(ray, dragPlanePoint, dragPlaneNormal);
        if (start == null) return false;
        dragStartHit = start;
        dragBase = sel.mesh;
        pushUndo(sel, "拖点");
        dragActive = true;
        return true;
    }

    /** 边环涉及的所有三角形（用边表反查，供 uniqueVerts 收顶点用） */
    private static int[] edgeLoopTriangles(MeshData m, int[] edgeIndices) {
        int[] allEdges = EdgeEdit.edges(m);
        java.util.HashSet<Integer> want = new java.util.HashSet<Integer>();
        for (int i = 0; i < edgeIndices.length; i++) {
            int ei = edgeIndices[i];
            if (ei < 0 || ei * 2 + 1 >= allEdges.length) continue;
            want.add(Integer.valueOf(allEdges[ei * 2]));
            want.add(Integer.valueOf(allEdges[ei * 2 + 1]));
        }
        // 把包含这些顶点的三角形都算进来
        java.util.HashSet<Integer> tris = new java.util.HashSet<Integer>();
        for (int t = 0; t < m.triangleCount(); t++) {
            int a = m.tri[t * 3] & 0xFFFF;
            int b = m.tri[t * 3 + 1] & 0xFFFF;
            int c = m.tri[t * 3 + 2] & 0xFFFF;
            if (want.contains(Integer.valueOf(a)) || want.contains(Integer.valueOf(b))
                    || want.contains(Integer.valueOf(c))) {
                tris.add(Integer.valueOf(t));
            }
        }
        int[] out = new int[tris.size()];
        int n = 0;
        for (Integer t : tris) out[n++] = t.intValue();
        return out;
    }

    private static int[] uniqueVerts(MeshData m, int[] tris) {
        if (tris == null || tris.length == 0) return new int[0];
        java.util.HashSet<Integer> set = new java.util.HashSet<Integer>();
        for (int i = 0; i < tris.length; i++) {
            int t = tris[i];
            if (t < 0 || t >= m.triangleCount()) continue;
            set.add(Integer.valueOf((int) m.tri[t * 3]));
            set.add(Integer.valueOf((int) m.tri[t * 3 + 1]));
            set.add(Integer.valueOf((int) m.tri[t * 3 + 2]));
        }
        int[] out = new int[set.size()];
        int n = 0;
        for (Integer v : set) out[n++] = v.intValue();
        return out;
    }

    /* ---------------------------------------------------------------- 动画模式（v0.11） */

    /** 进入动画模式：存下所有物体的基础姿态，播放/拖动播放头只改显示姿态，退出时还原 */
    public boolean enterAnimMode() {
        if (animMode) return true;
        if (editState.inEditMode()) exitEdit();
        animBase = new HashMap<Integer, float[]>();
        rigBase = new HashMap<Integer, Vec3[]>();
        for (int i = 0; i < model.objects.size(); i++) {
            SceneObject o = model.objects.get(i);
            animBase.put(Integer.valueOf(o.id), new float[] {
                    o.position.x, o.position.y, o.position.z,
                    o.rotation.x, o.rotation.y, o.rotation.z,
                    o.scale.x, o.scale.y, o.scale.z,
            });
            // 有骨架的物体：另存每根骨骼的 poseRot 基础副本（v0.14），退出/存盘时还原
            if (o.rig != null) {
                rigBase.put(Integer.valueOf(o.id), snapshotBonePose(o));
            }
        }
        // 相机基础姿态也存一份：退出动画时还原
        camBaseYaw = camera.yaw;
        camBasePitch = camera.pitch;
        camBaseDist = camera.distance;
        camBaseTarget = new Vec3(camera.target.x, camera.target.y, camera.target.z);
        camBaseSaved = true;
        animMode = true;
        animPlaying = false;
        animTime = 0f;
        animMultiSelect = false;
        animTrackMode = TRACK_OBJECT;
        selectedBone = 0;
        clearAnimSelection();
        animKeyDragRecorded = false;
        applyAnimAt(0f);
        notifyAnimEdited();
        return true;
    }

    public void exitAnimMode() {
        if (!animMode) return;
        animPlaying = false;
        removeCallbacks(animTick);
        animMultiSelect = false;
        clearAnimSelection();
        animKeyDragRecorded = false;
        if (animBase != null) {
            for (int i = 0; i < model.objects.size(); i++) {
                SceneObject o = model.objects.get(i);
                float[] b = animBase.get(Integer.valueOf(o.id));
                if (b == null) continue;
                o.position = new Vec3(b[0], b[1], b[2]);
                o.rotation = new Vec3(b[3], b[4], b[5]);
                o.scale = new Vec3(b[6], b[7], b[8]);
            }
        }
        if (camBaseSaved) {
            camera.yaw = camBaseYaw;
            camera.pitch = camBasePitch;
            camera.distance = camBaseDist;
            camera.target = new Vec3(camBaseTarget.x, camBaseTarget.y, camBaseTarget.z);
            camBaseSaved = false;
        }
        // 骨骼基础姿态还原（v0.14）：进入动画模式时记下的 poseRot，再统一刷新蒙皮
        if (rigBase != null) {
            for (int i = 0; i < model.objects.size(); i++) {
                SceneObject o = model.objects.get(i);
                Vec3[] bp = rigBase.get(Integer.valueOf(o.id));
                if (bp == null) continue;
                restoreBonePose(o, bp);
            }
        }
        animBase = null;
        rigBase = null;
        animTrackMode = TRACK_OBJECT;
        selectedBone = 0;
        animMode = false;
        animTime = 0f;
        refreshAllRigs();
        requestRender();
        notifyAnimEdited();
    }

    public boolean inAnimMode() { return animMode; }
    public boolean isAnimPlaying() { return animPlaying; }
    public float animTime() { return animTime; }
    public float animDuration() { return model.animDuration; }
    public int animEasing() { return animEasing; }
    public boolean animLoop() { return model.animLoop; }

    /** 播/停切换；返回切换后是否在播 */
    public boolean toggleAnimPlay() {
        if (!animMode) return false;
        if (animPlaying) {
            pauseAnim();
            return false;
        }
        playAnim();
        return true;
    }

    public void playAnim() {
        if (!animMode || animPlaying) return;
        animPlaying = true;
        float dur = Math.max(0.2f, model.animDuration);
        if (animTime >= dur - 0.001f) animTime = 0f;
        animPlayStartTime = animTime;
        animPlayStartUptime = SystemClock.uptimeMillis();
        removeCallbacks(animTick);
        postDelayed(animTick, 16);
        notifyAnim();
    }

    public void pauseAnim() {
        if (!animPlaying) return;
        animPlaying = false;
        removeCallbacks(animTick);
        notifyAnim();
    }

    /** 拖动/点击时间轴：暂停并跳到 t 秒 */
    public void setAnimTime(float t) {
        if (!animMode) return;
        if (animPlaying) {
            animPlaying = false;
            removeCallbacks(animTick);
        }
        float dur = Math.max(0.2f, model.animDuration);
        if (!(t >= 0f)) t = 0f;
        if (t > dur) t = dur;
        animTime = t;
        applyAnimAt(t);
        notifyAnim();
    }

    /**
     * 在播放头位置给当前轨道打关键帧（同一时刻已有键就覆盖）。
     * 物体：记录当前整体变换；相机：记录当前环绕参数；骨骼：记录当前选中骨骼的 poseRot（v0.14）。
     * v0.13：数据改动前先记动画撤销；增键后清空多选集合。
     */
    public boolean addAnimKey() {
        if (!animMode) return false;
        if (animTrackMode == TRACK_CAMERA) {
            animHistory.record(model);
            if (model.cameraAnim == null) model.cameraAnim = new CameraTrack();
            model.cameraAnim.putKey(animTime, camera.yaw, camera.pitch, camera.distance,
                    new Vec3(camera.target.x, camera.target.y, camera.target.z), animEasing);
            clearAnimSelection();
            animKeyDragRecorded = false;
            requestRender();
            notifyAnimEdited();
            return true;
        }
        if (animTrackMode == TRACK_BONE) {
            SceneObject sel = model.selected();
            int bi = selectedBoneIndex();
            if (sel == null || sel.rig == null || bi < 0 || bi >= sel.rig.bones.size()) return false;
            Skeleton.Bone bone = sel.rig.bones.get(bi);
            if (bone == null) return false;
            Vec3 pr = bone.poseRot == null ? Vec3.zero() : bone.poseRot;
            animHistory.record(model);
            if (sel.rigAnim == null) sel.rigAnim = new RigAnim();
            sel.rigAnim.putKey(bi, animTime, new Vec3(pr.x, pr.y, pr.z), animEasing);
            clearAnimSelection();
            animKeyDragRecorded = false;
            requestRender();
            notifyAnimEdited();
            return true;
        }
        SceneObject sel = model.selected();
        if (sel == null) return false;
        animHistory.record(model);
        if (sel.anim == null) sel.anim = new AnimTrack();
        sel.anim.putKey(animTime,
                new Vec3(sel.position.x, sel.position.y, sel.position.z),
                new Vec3(sel.rotation.x, sel.rotation.y, sel.rotation.z),
                new Vec3(sel.scale.x, sel.scale.y, sel.scale.z),
                animEasing);
        clearAnimSelection();
        animKeyDragRecorded = false;
        requestRender();
        notifyAnimEdited();
        return true;
    }

    /**
     * 删除关键帧：多选模式且选中集合非空 → 删除所有选中键（删空则轨道置 null）并清空选择；
     * 否则删当前轨道在播放头附近的关键帧（v0.12 原行为）。骨骼轨道按当前选中骨骼的 BoneTrack 处理（v0.14）。
     */
    public boolean removeAnimKey() {
        if (!animMode) return false;
        if (animMultiSelect && !animSelectedKeys.isEmpty()) {
            return removeSelectedAnimKeys();
        }
        boolean removed = false;
        if (animTrackMode == TRACK_CAMERA) {
            if (model.cameraAnim == null) return false;
            if (!camKeyAt(model.cameraAnim, animTime)) return false;
            animHistory.record(model);
            removed = model.cameraAnim.removeKeyAt(animTime);
            if (model.cameraAnim.isEmpty()) model.cameraAnim = null;
        } else if (animTrackMode == TRACK_BONE) {
            SceneObject sel = model.selected();
            int bi = selectedBoneIndex();
            BoneTrack tr = currentBoneTrack();
            if (sel == null || sel.rigAnim == null || bi < 0 || tr == null) return false;
            if (!boneKeyAt(tr, animTime)) return false;
            animHistory.record(model);
            removed = sel.rigAnim.removeKey(bi, animTime);
            if (sel.rigAnim.isEmpty()) sel.rigAnim = null;
        } else {
            SceneObject sel = model.selected();
            if (sel == null || sel.anim == null) return false;
            if (!objKeyAt(sel.anim, animTime)) return false;
            animHistory.record(model);
            removed = sel.anim.removeKeyAt(animTime);
            if (sel.anim.isEmpty()) sel.anim = null;
        }
        if (removed) {
            requestRender();
            notifyAnimEdited();
        }
        return removed;
    }

    /** 新键的默认插值方式（只影响之后打的键，不改已有数据，不记动画撤销） */
    public void setAnimEasing(int ease) {
        if (ease < 0 || ease > 2) ease = AnimTrack.EASE_SMOOTH;
        animEasing = ease;
        notifyAnimEdited();
    }

    public void setAnimDuration(float seconds) {
        if (!(seconds > 0f)) return;
        if (seconds < 0.5f) seconds = 0.5f;
        if (seconds > 60f) seconds = 60f;
        if (seconds != model.animDuration) animHistory.record(model);
        model.animDuration = seconds;
        if (animTime > seconds) {
            animTime = seconds;
            applyAnimAt(animTime);
        }
        notifyAnimEdited();
    }

    public void setAnimLoop(boolean loop) {
        if (model.animLoop != loop) animHistory.record(model);
        model.animLoop = loop;
        notifyAnimEdited();
    }

    /** 当前轨道（选中物体 / 相机 / 当前选中骨骼）的关键帧时间（升序）；无动画返回空数组 */
    public float[] animKeyTimes() {
        if (animTrackMode == TRACK_CAMERA) {
            if (model.cameraAnim == null || model.cameraAnim.isEmpty()) return new float[0];
            float[] out = new float[model.cameraAnim.size()];
            for (int i = 0; i < out.length; i++) out[i] = model.cameraAnim.keys.get(i).t;
            return out;
        }
        if (animTrackMode == TRACK_BONE) {
            BoneTrack tr = currentBoneTrack();
            if (tr == null || tr.isEmpty()) return new float[0];
            float[] out = new float[tr.size()];
            for (int i = 0; i < out.length; i++) out[i] = tr.keys.get(i).t;
            return out;
        }
        SceneObject sel = model.selected();
        if (sel == null || sel.anim == null || sel.anim.isEmpty()) return new float[0];
        float[] out = new float[sel.anim.size()];
        for (int i = 0; i < out.length; i++) out[i] = sel.anim.keys.get(i).t;
        return out;
    }

    /* ---------------- 关键帧编辑：轨道切换（物体/相机/骨骼）/ 逐键缓动 / 拖动 / 复制粘贴 ---------------- */

    /** 当前编辑轨道：TRACK_OBJECT / TRACK_CAMERA / TRACK_BONE（v0.14） */
    public int animTrackMode() { return animTrackMode; }

    public boolean animTrackIsCamera() { return animTrackMode == TRACK_CAMERA; }

    public boolean animTrackIsBone() { return animTrackMode == TRACK_BONE; }

    /**
     * 切换当前编辑轨道（v0.14）：
     *  - 0 = 物体、1 = 相机：总可切；
     *  - 2 = 骨骼：需要当前选中物体有骨架与网格（mesh != null && rig != null），否则返回 false 且不改。
     * 切轨道会清空多选集合、骨骼下标复位 0、复位拖键标记；只影响打/删/拖/复制粘贴键，不影响播放。
     */
    public boolean setAnimTrackMode(int mode) {
        if (mode != TRACK_OBJECT && mode != TRACK_CAMERA && mode != TRACK_BONE) return false;
        if (mode == TRACK_BONE && !canUseBoneTrack()) return false;
        if (animTrackMode == mode) {
            if (mode == TRACK_BONE && (selectedBone < 0 || selectedBone >= selectedBoneCount())) selectedBone = 0;
            syncOverlayHints(); // 下标被夹回 0 时同步给骨骼叠加层（v0.16）
            return true;
        }
        animTrackMode = mode;
        selectedBone = 0;
        clearAnimSelection();
        animKeyDragRecorded = false;
        notifyAnim();
        return true;
    }

    /** 旧签名兼容：true → 相机轨道；false → 物体轨道（骨骼轨道用 setAnimTrackMode / cycleAnimTrack） */
    public void setAnimTrackCamera(boolean camera) {
        setAnimTrackMode(camera ? TRACK_CAMERA : TRACK_OBJECT);
    }

    /** 循环切换 物体→相机→骨骼→物体；骨骼不可用时跳过（相机→骨骼不行就直接回物体）；切轨道清空键选择 */
    public void cycleAnimTrack() {
        int next;
        if (animTrackMode == TRACK_OBJECT) {
            next = TRACK_CAMERA;
        } else if (animTrackMode == TRACK_CAMERA) {
            next = canUseBoneTrack() ? TRACK_BONE : TRACK_OBJECT;
        } else {
            next = TRACK_OBJECT;
        }
        setAnimTrackMode(next);
    }

    /** 当前轨道的剪贴板是否可用；物体键 / 相机键 / 骨骼键三份剪贴板互相独立，不可混贴（v0.14） */
    public boolean hasClipboardKey() {
        if (animTrackMode == TRACK_CAMERA) return camClipboard != null;
        if (animTrackMode == TRACK_BONE) return boneClipboardRot != null;
        return keyClipboard != null;
    }

    /** 当前轨道在播放头附近（<0.05s）的关键帧下标；没有返回 -1 */
    private int keyIndexAtPlayhead() {
        if (animTrackMode == TRACK_CAMERA) {
            if (model.cameraAnim == null) return -1;
            for (int i = 0; i < model.cameraAnim.keys.size(); i++) {
                if (Math.abs(model.cameraAnim.keys.get(i).t - animTime) < 0.05f) return i;
            }
            return -1;
        }
        if (animTrackMode == TRACK_BONE) {
            BoneTrack tr = currentBoneTrack();
            if (tr == null) return -1;
            for (int i = 0; i < tr.keys.size(); i++) {
                if (Math.abs(tr.keys.get(i).t - animTime) < 0.05f) return i;
            }
            return -1;
        }
        SceneObject sel = model.selected();
        if (sel == null || sel.anim == null) return -1;
        for (int i = 0; i < sel.anim.keys.size(); i++) {
            if (Math.abs(sel.anim.keys.get(i).t - animTime) < 0.05f) return i;
        }
        return -1;
    }

    public boolean animKeyAtPlayhead() { return keyIndexAtPlayhead() >= 0; }

    /** 播放头处关键帧的插值方式；没有键返回 -1 */
    public int keyEasingAtPlayhead() {
        int idx = keyIndexAtPlayhead();
        if (idx < 0) return -1;
        if (animTrackMode == TRACK_CAMERA) {
            if (model.cameraAnim == null || idx >= model.cameraAnim.keys.size()) return -1;
            return model.cameraAnim.keys.get(idx).ease;
        }
        if (animTrackMode == TRACK_BONE) {
            BoneTrack tr = currentBoneTrack();
            if (tr == null || idx >= tr.keys.size()) return -1;
            return tr.keys.get(idx).ease;
        }
        SceneObject sel = model.selected();
        if (sel == null || sel.anim == null || idx >= sel.anim.keys.size()) return -1;
        return sel.anim.keys.get(idx).ease;
    }

    /**
     * 改关键帧的插值方式（缓动→线性→跳变循环）：
     * 多选模式且有选中键时对选中集合里每个键各循环一次；否则只改播放头处关键帧（v0.12 原行为）。
     * 没有可改的键返回 false；改之前先记一次动画撤销。
     */
    public boolean cycleKeyEasingAtPlayhead() {
        if (!animMode) return false;
        if (animMultiSelect && !animSelectedKeys.isEmpty()) {
            return cycleSelectedKeyEasing();
        }
        int idx = keyIndexAtPlayhead();
        if (idx < 0) return false;
        if (animTrackMode == TRACK_CAMERA) {
            if (model.cameraAnim == null || idx >= model.cameraAnim.keys.size()) return false;
            CameraTrack.Key k = model.cameraAnim.keys.get(idx);
            animHistory.record(model);
            k.ease = (k.ease + 1) % 3;
        } else if (animTrackMode == TRACK_BONE) {
            BoneTrack tr = currentBoneTrack();
            if (tr == null || idx >= tr.keys.size()) return false;
            BoneTrack.Key k = tr.keys.get(idx);
            animHistory.record(model);
            k.ease = (k.ease + 1) % 3;
        } else {
            SceneObject sel = model.selected();
            if (sel == null || sel.anim == null) return false;
            AnimTrack.Key k = sel.anim.keys.get(idx);
            animHistory.record(model);
            k.ease = (k.ease + 1) % 3;
        }
        applyAnimAt(animTime);
        notifyAnimEdited();
        return true;
    }

    private static AnimTrack.Key findObjKey(AnimTrack tr, float t) {
        if (tr == null) return null;
        for (int i = 0; i < tr.keys.size(); i++) {
            AnimTrack.Key k = tr.keys.get(i);
            if (Math.abs(k.t - t) < 0.02f) return k;
        }
        return null;
    }

    private static CameraTrack.Key findCamKey(CameraTrack tr, float t) {
        if (tr == null) return null;
        for (int i = 0; i < tr.keys.size(); i++) {
            CameraTrack.Key k = tr.keys.get(i);
            if (Math.abs(k.t - t) < 0.02f) return k;
        }
        return null;
    }

    private static BoneTrack.Key findBoneKey(BoneTrack tr, float t) {
        if (tr == null) return null;
        for (int i = 0; i < tr.keys.size(); i++) {
            BoneTrack.Key k = tr.keys.get(i);
            if (Math.abs(k.t - t) < 0.02f) return k;
        }
        return null;
    }

    /**
     * 拖动关键帧（v0.12 起；v0.13 支持多选批量；v0.14 支持骨骼轨道）：
     *  - 时间轴拖键回调语义：拖动途中每次变化 fromTime = 上一帧的 toTime、toTime = 新时间、done = false；
     *    松手时 fromTime == toTime == 当前时间、done = true。这里按增量处理：fromTime 处的键移到 toTime（保留姿态与缓动）。
     *  - 多选模式且 fromTime 在选中集合里、实际选中键 ≥ 2：整个选中集合按 delta = to - from 平移；
     *    delta 统一夹住让其余选中键落在 [0,duration]；被拖的键贴手指（新时间 = to 夹取后）。
     *    移动后同步选中集合时间，所以下一帧的 fromTime（= 上一帧 toTime）仍等于被拖键当前时间，批量拖动不会断。
     *  - 其余情况只移动 fromTime 那个键（原行为）。
     *  - 撤销：每次拖动手势只在第一次真正移动前 record 一次；done = true 时复位标记（松手收尾不重复 record）。
     *  - 播放头跟到被拖键的新时间。
     */
    public boolean moveAnimKey(float fromTime, float toTime, boolean done) {
        if (!animMode) {
            if (done) animKeyDragRecorded = false;
            return false;
        }
        float dur = Math.max(0.2f, model.animDuration);
        float nt = toTime;
        if (!(nt >= 0f)) nt = 0f;
        if (nt > dur) nt = dur;

        // 松手收尾：from == to == 当前时间，数据已在之前的 done=false 里落位；这里只复位撤销标记
        if (done && Math.abs(nt - fromTime) < 1e-3f) {
            animKeyDragRecorded = false;
            return true;
        }

        boolean batch = animMultiSelect && animSelectedKeys.size() >= 2 && animTimeSelected(fromTime);
        boolean moved;
        if (batch) {
            moved = moveSelectedKeys(fromTime, nt, dur);
        } else {
            moved = moveSingleKey(fromTime, nt);
        }
        if (done) animKeyDragRecorded = false;
        if (!moved) return false;
        animTime = nt;
        applyAnimAt(animTime);
        notifyAnimEdited();
        return true;
    }

    /** 复制播放头处的关键帧到当前轨道的剪贴板（物体键 / 相机键 / 骨骼键各自独立，v0.14） */
    public boolean copyAnimKeyAtPlayhead() {
        if (!animMode) return false;
        int idx = keyIndexAtPlayhead();
        if (idx < 0) return false;
        if (animTrackMode == TRACK_CAMERA) {
            if (model.cameraAnim == null || idx >= model.cameraAnim.keys.size()) return false;
            CameraTrack.Key k = model.cameraAnim.keys.get(idx);
            Vec3 tg = k.target == null ? Vec3.zero() : k.target;
            camClipboard = new float[] { k.yaw, k.pitch, k.distance,
                    tg.x, tg.y, tg.z, (float) k.ease };
        } else if (animTrackMode == TRACK_BONE) {
            BoneTrack tr = currentBoneTrack();
            if (tr == null || idx >= tr.keys.size()) return false;
            BoneTrack.Key k = tr.keys.get(idx);
            Vec3 rr = k.rot == null ? Vec3.zero() : k.rot;
            boneClipboardRot = new Vec3(rr.x, rr.y, rr.z);
            boneClipboardEase = k.ease;
        } else {
            SceneObject sel = model.selected();
            if (sel == null || sel.anim == null || idx >= sel.anim.keys.size()) return false;
            AnimTrack.Key k = sel.anim.keys.get(idx);
            Vec3 kp = k.pos == null ? Vec3.zero() : k.pos;
            Vec3 kr = k.rot == null ? Vec3.zero() : k.rot;
            Vec3 ks = k.scale == null ? Vec3.one() : k.scale;
            AnimTrack.Key c = new AnimTrack.Key();
            c.t = k.t;
            c.pos = new Vec3(kp.x, kp.y, kp.z);
            c.rot = new Vec3(kr.x, kr.y, kr.z);
            c.scale = new Vec3(ks.x, ks.y, ks.z);
            c.ease = k.ease;
            keyClipboard = c;
        }
        return true;
    }

    /** 把当前轨道剪贴板里的关键帧贴到播放头；类型不匹配返回 false；先记动画撤销，粘贴后清空多选集合 */
    public boolean pasteAnimKeyAtPlayhead() {
        if (!animMode) return false;
        if (animTrackMode == TRACK_CAMERA) {
            if (camClipboard == null) return false;
            animHistory.record(model);
            if (model.cameraAnim == null) model.cameraAnim = new CameraTrack();
            model.cameraAnim.putKey(animTime, camClipboard[0], camClipboard[1], camClipboard[2],
                    new Vec3(camClipboard[3], camClipboard[4], camClipboard[5]), (int) camClipboard[6]);
        } else if (animTrackMode == TRACK_BONE) {
            if (boneClipboardRot == null) return false;
            SceneObject sel = model.selected();
            int bi = selectedBoneIndex();
            if (sel == null || sel.rig == null || bi < 0 || bi >= sel.rig.bones.size()) return false;
            animHistory.record(model);
            if (sel.rigAnim == null) sel.rigAnim = new RigAnim();
            sel.rigAnim.putKey(bi, animTime,
                    new Vec3(boneClipboardRot.x, boneClipboardRot.y, boneClipboardRot.z),
                    boneClipboardEase);
        } else {
            if (keyClipboard == null) return false;
            SceneObject sel = model.selected();
            if (sel == null) return false;
            animHistory.record(model);
            if (sel.anim == null) sel.anim = new AnimTrack();
            AnimTrack.Key c = keyClipboard;
            Vec3 cp = c.pos == null ? Vec3.zero() : c.pos;
            Vec3 cr = c.rot == null ? Vec3.zero() : c.rot;
            Vec3 cs = c.scale == null ? Vec3.one() : c.scale;
            sel.anim.putKey(animTime,
                    new Vec3(cp.x, cp.y, cp.z),
                    new Vec3(cr.x, cr.y, cr.z),
                    new Vec3(cs.x, cs.y, cs.z),
                    c.ease);
        }
        clearAnimSelection();
        animKeyDragRecorded = false;
        applyAnimAt(animTime);
        notifyAnimEdited();
        return true;
    }

    /* ---------------- 动画编辑增强（v0.13）：多选 / 撤销重做 / 逐键数值 ---------------- */

    /** 选中键匹配容差（秒），与 findObjKey / findCamKey / findBoneKey 一致 */
    private static final float SEL_EPS = 0.02f;

    /** 多选模式开关：打开后点时间轴上的键 = 切换选中（不移动播放头），可批量拖动 / 批量删除 / 批量改缓动 */
    public void setAnimMultiSelect(boolean on) {
        if (animMultiSelect == on) return;
        animMultiSelect = on;
        if (!on) clearAnimSelection();   // 退出多选时清空批量选择，避免"高亮着却按单键操作"
        animKeyDragRecorded = false;
        notifyAnim();
    }

    public boolean isAnimMultiSelect() {
        return animMultiSelect;
    }

    /** 多选模式点键：在选中集合里增/删（容差 0.02s），不移动播放头；集合按时间升序维护 */
    public void toggleAnimKeySelection(float keyTime) {
        if (!animMode || Float.isNaN(keyTime)) return;
        boolean removed = false;
        for (int i = animSelectedKeys.size() - 1; i >= 0; i--) {
            if (Math.abs(animSelectedKeys.get(i).floatValue() - keyTime) < SEL_EPS) {
                animSelectedKeys.remove(i);
                removed = true;
                break;
            }
        }
        if (!removed) animSelectedKeys.add(Float.valueOf(keyTime));
        sortSelection();
        notifyAnim();
    }

    /** 当前选中键的时间（升序）；没有选中返回空数组（不返回 null） */
    public float[] animSelectedKeyTimes() {
        if (animSelectedKeys.isEmpty()) return new float[0];
        float[] out = new float[animSelectedKeys.size()];
        for (int i = 0; i < out.length; i++) out[i] = animSelectedKeys.get(i).floatValue();
        return out;
    }

    public boolean canUndoAnim() {
        return animHistory.canUndo();
    }

    public boolean canRedoAnim() {
        return animHistory.canRedo();
    }

    /** 撤销一步动画改动：恢复后播放头处重新采样（含骨骼姿态与蒙皮）、清空多选集合、通知刷新与存盘 */
    public boolean undoAnim() {
        if (!animMode || !animHistory.undo(model)) return false;
        afterAnimHistoryRestore();
        return true;
    }

    /** 重做一步动画改动（被撤销的那步） */
    public boolean redoAnim() {
        if (!animMode || !animHistory.redo(model)) return false;
        afterAnimHistoryRestore();
        return true;
    }

    /**
     * 当前轨道键的数值个数：
     * 物体 10（t + pos3 + rot3 + scale3）/ 相机 7（t + yaw/pitch/dist + target3）/ 骨骼 4（t + rx/ry/rz）；
     * 无键时也按轨道返回（Activity 用来建表单）。
     */
    public int animKeyValueCount() {
        if (animTrackMode == TRACK_CAMERA) return 7;
        if (animTrackMode == TRACK_BONE) return 4;
        return 10;
    }

    /**
     * 播放头处键的数值（当前轨道）：
     * 物体 = {t, px, py, pz, rx, ry, rz, sx, sy, sz}（10 个）；相机 = {t, yaw, pitch, dist, tx, ty, tz}（7 个）；
     * 骨骼 = {t, rx, ry, rz}（4 个，poseRot 增量）；播放头附近（<0.05s）没有键返回 null。
     */
    public float[] animKeyValuesAtPlayhead() {
        int idx = keyIndexAtPlayhead();
        if (idx < 0) return null;
        if (animTrackMode == TRACK_CAMERA) {
            if (model.cameraAnim == null || idx >= model.cameraAnim.keys.size()) return null;
            CameraTrack.Key k = model.cameraAnim.keys.get(idx);
            Vec3 tg = k.target == null ? Vec3.zero() : k.target;
            return new float[] {
                    k.t, k.yaw, k.pitch, k.distance,
                    tg.x, tg.y, tg.z,
            };
        }
        if (animTrackMode == TRACK_BONE) {
            BoneTrack tr = currentBoneTrack();
            if (tr == null || idx >= tr.keys.size()) return null;
            BoneTrack.Key k = tr.keys.get(idx);
            Vec3 r = k.rot == null ? Vec3.zero() : k.rot;
            return new float[] { k.t, r.x, r.y, r.z };
        }
        SceneObject sel = model.selected();
        if (sel == null || sel.anim == null || idx >= sel.anim.keys.size()) return null;
        AnimTrack.Key k = sel.anim.keys.get(idx);
        Vec3 p = k.pos == null ? Vec3.zero() : k.pos;
        Vec3 r = k.rot == null ? Vec3.zero() : k.rot;
        Vec3 s = k.scale == null ? Vec3.one() : k.scale;
        return new float[] {
                k.t,
                p.x, p.y, p.z,
                r.x, r.y, r.z,
                s.x, s.y, s.z,
        };
    }

    /**
     * 用数值面板的新值覆盖播放头处的键（当前轨道）：
     * 长度必须等于 animKeyValueCount()；所有值必须有限；t 必须落在 [0, duration]（越界拒绝，不夹取）；
     * 保留原键的 ease；播放头跟到新 t；若该键原先在选中集合里，选中时间同步到新 t。
     * 成功返回 true，并在改动前记一次动画撤销。
     */
    public boolean setAnimKeyValuesAtPlayhead(float[] values) {
        if (!animMode || values == null) return false;
        int count = animKeyValueCount();
        if (values.length != count) return false;
        for (int i = 0; i < values.length; i++) {
            if (Float.isNaN(values[i]) || Float.isInfinite(values[i])) return false;
        }
        float dur = Math.max(0.2f, model.animDuration);
        float nt = values[0];
        if (nt < 0f || nt > dur) return false;   // 时间越界拒绝
        int idx = keyIndexAtPlayhead();
        if (idx < 0) return false;
        if (animTrackMode == TRACK_CAMERA) {
            if (model.cameraAnim == null || idx >= model.cameraAnim.keys.size()) return false;
            CameraTrack.Key src = model.cameraAnim.keys.get(idx);
            float oldT = src.t;
            int ease = src.ease;
            animHistory.record(model);
            model.cameraAnim.removeKeyAt(oldT);
            model.cameraAnim.putKey(nt, values[1], values[2], values[3],
                    new Vec3(values[4], values[5], values[6]), ease);
            updateSelectionAfterMove(oldT, nt);
        } else if (animTrackMode == TRACK_BONE) {
            SceneObject sel = model.selected();
            int bi = selectedBoneIndex();
            BoneTrack tr = currentBoneTrack();
            if (sel == null || sel.rigAnim == null || bi < 0 || tr == null || idx >= tr.keys.size()) return false;
            BoneTrack.Key src = tr.keys.get(idx);
            float oldT = src.t;
            int ease = src.ease;
            animHistory.record(model);
            sel.rigAnim.removeKey(bi, oldT);
            sel.rigAnim.putKey(bi, nt, new Vec3(values[1], values[2], values[3]), ease);
            updateSelectionAfterMove(oldT, nt);
        } else {
            SceneObject sel = model.selected();
            if (sel == null || sel.anim == null || idx >= sel.anim.keys.size()) return false;
            AnimTrack.Key src = sel.anim.keys.get(idx);
            float oldT = src.t;
            int ease = src.ease;
            animHistory.record(model);
            sel.anim.removeKeyAt(oldT);
            sel.anim.putKey(nt,
                    new Vec3(values[1], values[2], values[3]),
                    new Vec3(values[4], values[5], values[6]),
                    new Vec3(values[7], values[8], values[9]),
                    ease);
            updateSelectionAfterMove(oldT, nt);
        }
        animTime = nt;
        applyAnimAt(animTime);
        requestRender();
        notifyAnimEdited();
        return true;
    }

    /* ---- 多选集合 / 动画撤销 / 单键与批量移动 / 批量删与缓动内部工具 ---- */

    /** t 是否在选中集合里（容差 SEL_EPS） */
    private boolean animTimeSelected(float t) {
        if (Float.isNaN(t)) return false;
        for (int i = 0; i < animSelectedKeys.size(); i++) {
            if (Math.abs(t - animSelectedKeys.get(i).floatValue()) < SEL_EPS) return true;
        }
        return false;
    }

    private void clearAnimSelection() {
        if (!animSelectedKeys.isEmpty()) animSelectedKeys.clear();
    }

    /** 插入排序维护选中时间升序（集合很小，不引入额外依赖） */
    private void sortSelection() {
        for (int i = 1; i < animSelectedKeys.size(); i++) {
            Float v = animSelectedKeys.get(i);
            int j = i - 1;
            while (j >= 0 && animSelectedKeys.get(j).floatValue() > v.floatValue()) {
                animSelectedKeys.set(j + 1, animSelectedKeys.get(j));
                j--;
            }
            animSelectedKeys.set(j + 1, v);
        }
    }

    /** 单键被移动后：选中集合里若跟着它，时间同步改到 to（其余选中键不动） */
    private void updateSelectionAfterMove(float from, float to) {
        boolean found = false;
        for (int i = animSelectedKeys.size() - 1; i >= 0; i--) {
            if (Math.abs(animSelectedKeys.get(i).floatValue() - from) < SEL_EPS) {
                if (!found) {
                    animSelectedKeys.set(i, Float.valueOf(to));
                    found = true;
                } else {
                    animSelectedKeys.remove(i);
                }
            }
        }
        if (found) sortSelection();
    }

    /**
     * 批量移动后：用新时间整体替换选中集合（排序）。
     * 不按容差去重：相邻键可能只差 0.03s，批量拖动中途仍要保持全部选中、让拖动连续；
     * 若两键最终合并成一个，下次单键移动/删除时再自然收敛。
     */
    private void updateSelectionTimes(ArrayList<Float> newTimes) {
        animSelectedKeys.clear();
        for (int i = 0; i < newTimes.size(); i++) {
            animSelectedKeys.add(Float.valueOf(newTimes.get(i).floatValue()));
        }
        sortSelection();
    }

    /** 撤销/重做成功后：清选择、复位拖键标记、播放头夹回新时长、重新采样（含骨骼/蒙皮）并通知 */
    private void afterAnimHistoryRestore() {
        clearAnimSelection();
        animKeyDragRecorded = false;
        float dur = Math.max(0.2f, model.animDuration);
        if (!(animTime >= 0f)) animTime = 0f;
        if (animTime > dur) animTime = dur;
        applyAnimAt(animTime);
        requestRender();
        notifyAnimEdited();
    }

    private static boolean camKeyAt(CameraTrack tr, float t) {
        if (tr == null) return false;
        for (int i = 0; i < tr.keys.size(); i++) {
            if (Math.abs(tr.keys.get(i).t - t) < 1e-3f) return true;
        }
        return false;
    }

    private static boolean objKeyAt(AnimTrack tr, float t) {
        if (tr == null) return false;
        for (int i = 0; i < tr.keys.size(); i++) {
            if (Math.abs(tr.keys.get(i).t - t) < 1e-3f) return true;
        }
        return false;
    }

    private static boolean boneKeyAt(BoneTrack tr, float t) {
        if (tr == null) return false;
        for (int i = 0; i < tr.keys.size(); i++) {
            if (Math.abs(tr.keys.get(i).t - t) < 1e-3f) return true;
        }
        return false;
    }

    /** 在相机轨里找离 t 最近且在容差内的键下标；找不到返回 -1 */
    private static int nearestCamKeyIndex(CameraTrack tr, float t) {
        if (tr == null) return -1;
        int best = -1;
        float bestD = Float.MAX_VALUE;
        for (int i = 0; i < tr.keys.size(); i++) {
            float d = Math.abs(tr.keys.get(i).t - t);
            if (d < SEL_EPS && d < bestD) {
                best = i;
                bestD = d;
            }
        }
        return best;
    }

    /** 在物体轨里找离 t 最近且在容差内的键下标；找不到返回 -1 */
    private static int nearestObjKeyIndex(AnimTrack tr, float t) {
        if (tr == null) return -1;
        int best = -1;
        float bestD = Float.MAX_VALUE;
        for (int i = 0; i < tr.keys.size(); i++) {
            float d = Math.abs(tr.keys.get(i).t - t);
            if (d < SEL_EPS && d < bestD) {
                best = i;
                bestD = d;
            }
        }
        return best;
    }

    /** 在骨骼轨里找离 t 最近且在容差内的键下标；找不到返回 -1 */
    private static int nearestBoneKeyIndex(BoneTrack tr, float t) {
        if (tr == null) return -1;
        int best = -1;
        float bestD = Float.MAX_VALUE;
        for (int i = 0; i < tr.keys.size(); i++) {
            float d = Math.abs(tr.keys.get(i).t - t);
            if (d < SEL_EPS && d < bestD) {
                best = i;
                bestD = d;
            }
        }
        return best;
    }

    /**
     * 单键移动（v0.12 原行为）：把 fromTime 处的键移到 nt（保留姿态与缓动），选中集合若包含它则同步时间。
     * 拖动手势只在第一次真正移动前 record 一次（animKeyDragRecorded）。骨骼轨道用 BoneTrack（v0.14）。
     */
    private boolean moveSingleKey(float fromTime, float nt) {
        if (animTrackMode == TRACK_CAMERA) {
            if (model.cameraAnim == null) return false;
            CameraTrack.Key src = findCamKey(model.cameraAnim, fromTime);
            if (src == null) return false;
            if (Math.abs(src.t - nt) < 1e-3f) return false;
            if (!animKeyDragRecorded) {
                animHistory.record(model);
                animKeyDragRecorded = true;
            }
            float yaw = src.yaw, pitch = src.pitch, dist = src.distance;
            int ease = src.ease;
            Vec3 tg = src.target == null ? Vec3.zero() : new Vec3(src.target.x, src.target.y, src.target.z);
            model.cameraAnim.removeKeyAt(fromTime);
            model.cameraAnim.putKey(nt, yaw, pitch, dist, tg, ease);
            updateSelectionAfterMove(fromTime, nt);
            return true;
        }
        if (animTrackMode == TRACK_BONE) {
            SceneObject sel = model.selected();
            int bi = selectedBoneIndex();
            BoneTrack tr = currentBoneTrack();
            if (sel == null || sel.rigAnim == null || bi < 0 || tr == null) return false;
            BoneTrack.Key src = findBoneKey(tr, fromTime);
            if (src == null) return false;
            if (Math.abs(src.t - nt) < 1e-3f) return false;
            if (!animKeyDragRecorded) {
                animHistory.record(model);
                animKeyDragRecorded = true;
            }
            Vec3 r = src.rot == null ? Vec3.zero() : new Vec3(src.rot.x, src.rot.y, src.rot.z);
            int ease = src.ease;
            sel.rigAnim.removeKey(bi, fromTime);
            sel.rigAnim.putKey(bi, nt, r, ease);
            updateSelectionAfterMove(fromTime, nt);
            return true;
        }
        SceneObject sel = model.selected();
        if (sel == null || sel.anim == null) return false;
        AnimTrack.Key src = findObjKey(sel.anim, fromTime);
        if (src == null) return false;
        if (Math.abs(src.t - nt) < 1e-3f) return false;
        if (!animKeyDragRecorded) {
            animHistory.record(model);
            animKeyDragRecorded = true;
        }
        Vec3 p = src.pos == null ? Vec3.zero() : new Vec3(src.pos.x, src.pos.y, src.pos.z);
        Vec3 r = src.rot == null ? Vec3.zero() : new Vec3(src.rot.x, src.rot.y, src.rot.z);
        Vec3 s = src.scale == null ? Vec3.one() : new Vec3(src.scale.x, src.scale.y, src.scale.z);
        int ease = src.ease;
        sel.anim.removeKeyAt(fromTime);
        sel.anim.putKey(nt, p, r, s, ease);
        updateSelectionAfterMove(fromTime, nt);
        return true;
    }

    /**
     * 多选批量移动（物体 / 相机 / 骨骼三轨道同规则，v0.14）：fromTime 是被拖键当前时间（在选中集合里），
     * nt 是它的新时间。delta = nt - fromTime；其余选中键平移同一 delta，delta 夹住使它们落在 [0,dur]；
     * 被拖键贴手指，新时间 = nt（已夹到 [0,dur]）。选中键先整体取出、删除再按新时间重插，避免移动途中互相覆盖；
     * 非选中键不动。实际选中键不足 2 个时退回单键移动。
     */
    private boolean moveSelectedKeys(float fromTime, float nt, float dur) {
        float delta = nt - fromTime;
        if (animTrackMode == TRACK_CAMERA) {
            CameraTrack tr = model.cameraAnim;
            int dragIdx = nearestCamKeyIndex(tr, fromTime);
            if (dragIdx < 0) return false;
            float minOther = Float.MAX_VALUE;
            float maxOther = -Float.MAX_VALUE;
            int selectedCount = 0;
            int otherCount = 0;
            for (int i = 0; i < tr.keys.size(); i++) {
                float kt = tr.keys.get(i).t;
                if (!animTimeSelected(kt)) continue;
                selectedCount++;
                if (i == dragIdx) continue;
                otherCount++;
                if (kt < minOther) minOther = kt;
                if (kt > maxOther) maxOther = kt;
            }
            if (selectedCount < 2 || otherCount == 0) {
                return moveSingleKey(fromTime, nt);
            }
            float d = delta;
            if (d < -minOther) d = -minOther;
            if (d > dur - maxOther) d = dur - maxOther;
            ArrayList<CameraTrack.Key> picked = new ArrayList<CameraTrack.Key>();
            ArrayList<Float> newSel = new ArrayList<Float>();
            for (int i = 0; i < tr.keys.size(); i++) {
                CameraTrack.Key k = tr.keys.get(i);
                if (!animTimeSelected(k.t)) continue;
                float nk = i == dragIdx ? nt : k.t + d;
                if (nk < 0f) nk = 0f;
                if (nk > dur) nk = dur;
                CameraTrack.Key c = new CameraTrack.Key();
                c.t = nk;
                c.yaw = k.yaw;
                c.pitch = k.pitch;
                c.distance = k.distance;
                Vec3 tg = k.target == null ? Vec3.zero() : k.target;
                c.target = new Vec3(tg.x, tg.y, tg.z);
                c.ease = k.ease;
                picked.add(c);
                newSel.add(Float.valueOf(nk));
            }
            if (picked.isEmpty()) return false;
            if (!animKeyDragRecorded) {
                animHistory.record(model);
                animKeyDragRecorded = true;
            }
            for (int i = tr.keys.size() - 1; i >= 0; i--) {
                if (animTimeSelected(tr.keys.get(i).t)) tr.keys.remove(i);
            }
            for (int i = 0; i < picked.size(); i++) {
                CameraTrack.Key c = picked.get(i);
                tr.putKey(c.t, c.yaw, c.pitch, c.distance, c.target, c.ease);
            }
            updateSelectionTimes(newSel);
            return true;
        }
        if (animTrackMode == TRACK_BONE) {
            SceneObject sel = model.selected();
            int bi = selectedBoneIndex();
            BoneTrack tr = currentBoneTrack();
            if (sel == null || sel.rigAnim == null || bi < 0 || tr == null) return false;
            int dragIdx = nearestBoneKeyIndex(tr, fromTime);
            if (dragIdx < 0) return false;
            float minOther = Float.MAX_VALUE;
            float maxOther = -Float.MAX_VALUE;
            int selectedCount = 0;
            int otherCount = 0;
            for (int i = 0; i < tr.keys.size(); i++) {
                float kt = tr.keys.get(i).t;
                if (!animTimeSelected(kt)) continue;
                selectedCount++;
                if (i == dragIdx) continue;
                otherCount++;
                if (kt < minOther) minOther = kt;
                if (kt > maxOther) maxOther = kt;
            }
            if (selectedCount < 2 || otherCount == 0) {
                return moveSingleKey(fromTime, nt);
            }
            float d = delta;
            if (d < -minOther) d = -minOther;
            if (d > dur - maxOther) d = dur - maxOther;
            ArrayList<BoneTrack.Key> picked = new ArrayList<BoneTrack.Key>();
            ArrayList<Float> newSel = new ArrayList<Float>();
            for (int i = 0; i < tr.keys.size(); i++) {
                BoneTrack.Key k = tr.keys.get(i);
                if (!animTimeSelected(k.t)) continue;
                float nk = i == dragIdx ? nt : k.t + d;
                if (nk < 0f) nk = 0f;
                if (nk > dur) nk = dur;
                BoneTrack.Key c = new BoneTrack.Key();
                c.t = nk;
                Vec3 r = k.rot == null ? Vec3.zero() : k.rot;
                c.rot = new Vec3(r.x, r.y, r.z);
                c.ease = k.ease;
                picked.add(c);
                newSel.add(Float.valueOf(nk));
            }
            if (picked.isEmpty()) return false;
            if (!animKeyDragRecorded) {
                animHistory.record(model);
                animKeyDragRecorded = true;
            }
            for (int i = tr.keys.size() - 1; i >= 0; i--) {
                if (animTimeSelected(tr.keys.get(i).t)) tr.keys.remove(i);
            }
            for (int i = 0; i < picked.size(); i++) {
                BoneTrack.Key c = picked.get(i);
                tr.putKey(c.t, c.rot, c.ease);
            }
            if (tr.isEmpty()) {
                // 重插后正常不会空；防御：空了就把该骨骼轨道置 null，rigAnim 也空就整体置 null
                if (bi < sel.rigAnim.tracks.size()) sel.rigAnim.tracks.set(bi, null);
                if (sel.rigAnim.isEmpty()) sel.rigAnim = null;
            }
            updateSelectionTimes(newSel);
            return true;
        }
        SceneObject sel = model.selected();
        if (sel == null || sel.anim == null) return false;
        AnimTrack tr = sel.anim;
        int dragIdx = nearestObjKeyIndex(tr, fromTime);
        if (dragIdx < 0) return false;
        float minOther = Float.MAX_VALUE;
        float maxOther = -Float.MAX_VALUE;
        int selectedCount = 0;
        int otherCount = 0;
        for (int i = 0; i < tr.keys.size(); i++) {
            float kt = tr.keys.get(i).t;
            if (!animTimeSelected(kt)) continue;
            selectedCount++;
            if (i == dragIdx) continue;
            otherCount++;
            if (kt < minOther) minOther = kt;
            if (kt > maxOther) maxOther = kt;
        }
        if (selectedCount < 2 || otherCount == 0) {
            return moveSingleKey(fromTime, nt);
        }
        float d = delta;
        if (d < -minOther) d = -minOther;
        if (d > dur - maxOther) d = dur - maxOther;
        ArrayList<AnimTrack.Key> picked = new ArrayList<AnimTrack.Key>();
        ArrayList<Float> newSel = new ArrayList<Float>();
        for (int i = 0; i < tr.keys.size(); i++) {
            AnimTrack.Key k = tr.keys.get(i);
            if (!animTimeSelected(k.t)) continue;
            float nk = i == dragIdx ? nt : k.t + d;
            if (nk < 0f) nk = 0f;
            if (nk > dur) nk = dur;
            AnimTrack.Key c = new AnimTrack.Key();
            c.t = nk;
            Vec3 p = k.pos == null ? Vec3.zero() : k.pos;
            Vec3 r = k.rot == null ? Vec3.zero() : k.rot;
            Vec3 s = k.scale == null ? Vec3.one() : k.scale;
            c.pos = new Vec3(p.x, p.y, p.z);
            c.rot = new Vec3(r.x, r.y, r.z);
            c.scale = new Vec3(s.x, s.y, s.z);
            c.ease = k.ease;
            picked.add(c);
            newSel.add(Float.valueOf(nk));
        }
        if (picked.isEmpty()) return false;
        if (!animKeyDragRecorded) {
            animHistory.record(model);
            animKeyDragRecorded = true;
        }
        for (int i = tr.keys.size() - 1; i >= 0; i--) {
            if (animTimeSelected(tr.keys.get(i).t)) tr.keys.remove(i);
        }
        for (int i = 0; i < picked.size(); i++) {
            AnimTrack.Key c = picked.get(i);
            tr.putKey(c.t, c.pos, c.rot, c.scale, c.ease);
        }
        updateSelectionTimes(newSel);
        return true;
    }

    private int selectedKeyCountCamera(CameraTrack tr) {
        int n = 0;
        for (int i = 0; i < tr.keys.size(); i++) {
            if (animTimeSelected(tr.keys.get(i).t)) n++;
        }
        return n;
    }

    private int selectedKeyCountObject(AnimTrack tr) {
        int n = 0;
        for (int i = 0; i < tr.keys.size(); i++) {
            if (animTimeSelected(tr.keys.get(i).t)) n++;
        }
        return n;
    }

    private int selectedKeyCountBone(BoneTrack tr) {
        int n = 0;
        for (int i = 0; i < tr.keys.size(); i++) {
            if (animTimeSelected(tr.keys.get(i).t)) n++;
        }
        return n;
    }

    private boolean removeSelectedKeysCamera(CameraTrack tr) {
        boolean removed = false;
        for (int i = tr.keys.size() - 1; i >= 0; i--) {
            if (animTimeSelected(tr.keys.get(i).t)) {
                tr.keys.remove(i);
                removed = true;
            }
        }
        return removed;
    }

    private boolean removeSelectedKeysObject(AnimTrack tr) {
        boolean removed = false;
        for (int i = tr.keys.size() - 1; i >= 0; i--) {
            if (animTimeSelected(tr.keys.get(i).t)) {
                tr.keys.remove(i);
                removed = true;
            }
        }
        return removed;
    }

    private boolean removeSelectedKeysBone(BoneTrack tr) {
        boolean removed = false;
        for (int i = tr.keys.size() - 1; i >= 0; i--) {
            if (animTimeSelected(tr.keys.get(i).t)) {
                tr.keys.remove(i);
                removed = true;
            }
        }
        return removed;
    }

    /** 批量删除选中键（多选模式）：删空则轨道置 null（骨骼轨删空后 rigAnim.isEmpty() 时整体置 null）；无论删没删到都清空选择 */
    private boolean removeSelectedAnimKeys() {
        boolean removed = false;
        if (animTrackMode == TRACK_CAMERA) {
            if (model.cameraAnim != null && selectedKeyCountCamera(model.cameraAnim) > 0) {
                animHistory.record(model);
                removed = removeSelectedKeysCamera(model.cameraAnim);
                if (model.cameraAnim.isEmpty()) model.cameraAnim = null;
            }
        } else if (animTrackMode == TRACK_BONE) {
            SceneObject sel = model.selected();
            int bi = selectedBoneIndex();
            BoneTrack tr = currentBoneTrack();
            if (sel != null && sel.rigAnim != null && bi >= 0 && tr != null && selectedKeyCountBone(tr) > 0) {
                animHistory.record(model);
                removed = removeSelectedKeysBone(tr);
                if (tr.isEmpty()) {
                    if (bi < sel.rigAnim.tracks.size()) sel.rigAnim.tracks.set(bi, null);
                }
                if (sel.rigAnim.isEmpty()) sel.rigAnim = null;
            }
        } else {
            SceneObject sel = model.selected();
            if (sel != null && sel.anim != null && selectedKeyCountObject(sel.anim) > 0) {
                animHistory.record(model);
                removed = removeSelectedKeysObject(sel.anim);
                if (sel.anim.isEmpty()) sel.anim = null;
            }
        }
        clearAnimSelection();
        animKeyDragRecorded = false;
        if (removed) {
            applyAnimAt(animTime);
            requestRender();
            notifyAnimEdited();
        } else {
            notifyAnim();
        }
        return removed;
    }

    /** 批量循环选中键的缓动（每个键各自 +1 mod 3）；一个选中键都没匹配到返回 false（不记撤销） */
    private boolean cycleSelectedKeyEasing() {
        boolean changed = false;
        if (animTrackMode == TRACK_CAMERA) {
            if (model.cameraAnim != null) {
                for (int i = 0; i < model.cameraAnim.keys.size(); i++) {
                    CameraTrack.Key k = model.cameraAnim.keys.get(i);
                    if (animTimeSelected(k.t)) {
                        if (!changed) animHistory.record(model);
                        k.ease = (k.ease + 1) % 3;
                        changed = true;
                    }
                }
            }
        } else if (animTrackMode == TRACK_BONE) {
            BoneTrack tr = currentBoneTrack();
            if (tr != null) {
                for (int i = 0; i < tr.keys.size(); i++) {
                    BoneTrack.Key k = tr.keys.get(i);
                    if (animTimeSelected(k.t)) {
                        if (!changed) animHistory.record(model);
                        k.ease = (k.ease + 1) % 3;
                        changed = true;
                    }
                }
            }
        } else {
            SceneObject sel = model.selected();
            if (sel != null && sel.anim != null) {
                for (int i = 0; i < sel.anim.keys.size(); i++) {
                    AnimTrack.Key k = sel.anim.keys.get(i);
                    if (animTimeSelected(k.t)) {
                        if (!changed) animHistory.record(model);
                        k.ease = (k.ease + 1) % 3;
                        changed = true;
                    }
                }
            }
        }
        if (changed) {
            applyAnimAt(animTime);
            notifyAnimEdited();
        }
        return changed;
    }

    /* ---------------- 骨架 / 骨骼姿态 / 蒙皮刷新（v0.14） ---------------- */

    /** 当前物体是否有可用骨架（rig + mesh + 至少 1 根骨骼） */
    private static boolean hasRig(SceneObject o) {
        return o != null && o.rig != null && o.mesh != null && !o.rig.bones.isEmpty();
    }

    /** 当前选中物体能否切到骨骼轨道（有骨架且至少有 1 根骨骼） */
    private boolean canUseBoneTrack() {
        return hasRig(model.selected());
    }

    /** 当前选中物体的骨骼数；无骨架/无网格返回 0 */
    public int selectedBoneCount() {
        SceneObject sel = model.selected();
        return hasRig(sel) ? sel.rig.bones.size() : 0;
    }

    /** 骨骼轨道当前选中的骨骼下标（0..count-1）；无骨架/无骨骼返回 -1 */
    public int selectedBoneIndex() {
        int n = selectedBoneCount();
        if (n <= 0) return -1;
        if (selectedBone < 0 || selectedBone >= n) return 0;
        return selectedBone;
    }

    /** 直接选中某根骨骼（夹到 [0, count-1]；无骨架忽略）；切换后清空多选集合与拖键标记并通知刷新 */
    public void setSelectedBoneIndex(int index) {
        int n = selectedBoneCount();
        if (n <= 0) return;
        int idx = index;
        if (idx < 0) idx = 0;
        if (idx >= n) idx = n - 1;
        if (idx == selectedBone) return;
        selectedBone = idx;
        clearAnimSelection();
        animKeyDragRecorded = false;
        notifyAnim();
    }

    /** 切到下一根骨骼（循环）；无骨架返回 false。切骨骼清空多选集合与拖键标记并通知刷新（v0.14） */
    public boolean cycleAnimBone() {
        int n = selectedBoneCount();
        if (n <= 0) return false;
        int cur = selectedBoneIndex();
        selectedBone = (cur + 1) % n;
        clearAnimSelection();
        animKeyDragRecorded = false;
        notifyAnim();
        return true;
    }

    /* ---------------- 骨骼可视化 / 点选（v0.16，纯数学 helper 公开静态便于 JVM 测试） ---------------- */

    /**
     * 当前姿态下每根骨骼关节的网格局部坐标（公开静态，纯数学，供 JVM 测试与点选共用）：
     * 绑定空间 restPos 经 Skeleton.boneMatrices() 的 M_i 变换（M_i * restPos_i）；下标与 bones 对齐。
     * null/空骨架返回空数组；null 骨骼 / 非有限 restPos 按 0 兜底；boneMatrices 异常时退化为绑定姿态。
     * 绘制端 OverlayRenderer.drawBones 用的是同一套数学，画出来的关节/骨链与点选严格一致。
     */
    public static Vec3[] boneJointPositions(Skeleton rig) {
        return OverlayRenderer.boneJointPositions(rig);
    }

    /**
     * 骨骼点选（公开静态，纯数学，供 JVM 测试与触摸共用）：把物体 o 当前姿态的关节经
     * viewProj * o.matrix() 投到屏幕，返回屏幕距离 (x,y) 最近且在 tolerance 像素内的骨骼下标。
     * 无命中 / 无骨架 / 参数非法返回 -1；跳过相机后方（w < 1e-6）、投影非有限与 null 骨骼；
     * 只认关节圆点（与画出来的圆点一致），不认骨链线段；距离相同取下标小者；容差按 <= tolerance。
     */
    public static int pickBoneAt(SceneObject o, Mat4 viewProj, int viewW, int viewH,
                                 float x, float y, float tolerance) {
        return OverlayRenderer.pickBoneAt(o, viewProj, viewW, viewH, x, y, tolerance);
    }

    /** 当前骨骼轨道对应的 BoneTrack（按选中物体 + selectedBoneIndex）；没有返回 null（不创建） */
    private BoneTrack currentBoneTrack() {
        SceneObject sel = model.selected();
        int bi = selectedBoneIndex();
        if (sel == null || sel.rig == null || sel.rigAnim == null || bi < 0) return null;
        return sel.rigAnim.get(bi);
    }

    /**
     * 刷新单个物体的蒙皮结果（网格局部空间）：skinnedMesh = rig.deform(mesh)，rigPoseVersion++。
     * 无骨架/无网格：skinnedMesh 置 null；只有此前有过骨架（skinnedMesh 非空或 poseVersion 非 0）才 ++ 版本 ——
     * 这样"无 rig 的物体 rigPoseVersion 不动"（v0.14 契约 §1），移除骨架时又能让渲染缓存失效。
     * deform 抛异常不往外传，按未刷新处理（skinnedMesh = null）。
     */
    private void refreshRig(SceneObject o) {
        if (o == null) return;
        if (o.rig == null || o.mesh == null) {
            boolean had = o.skinnedMesh != null || o.rigPoseVersion != 0;
            o.skinnedMesh = null;
            if (had) o.rigPoseVersion++;
            return;
        }
        MeshData sk = null;
        try {
            sk = o.rig.deform(o.mesh);
        } catch (Throwable t) {
            sk = null;
        }
        o.skinnedMesh = sk;
        o.rigPoseVersion++;
    }

    /** 刷新场景里所有物体的蒙皮（退出动画 / 加载工程后让保存的静态姿态立即生效） */
    private void refreshAllRigs() {
        for (int i = 0; i < model.objects.size(); i++) {
            refreshRig(model.objects.get(i));
        }
    }

    /** 网格拓扑/顶点数变了（换新 MeshData）：旧权重失效 → 有骨架就按新网格 autoBind 再刷新蒙皮 */
    private void afterMeshTopologyChanged(SceneObject o) {
        if (o == null) return;
        if (o.rig != null && o.mesh != null) {
            try {
                o.rig.autoBind(o.mesh);
            } catch (Throwable ignored) {
                // 绑定失败不拖垮网格编辑；refreshRig 仍会把 skinnedMesh 刷成当前可算的结果
            }
        }
        refreshRig(o);
    }

    /** 仅顶点位置变了（拖点/拖边/拖面）：权重仍有效，只重算蒙皮，不重新 autoBind */
    private void afterMeshMoved(SceneObject o) {
        refreshRig(o);
    }

    /** 当前某物体所有骨骼的 poseRot 副本（无骨架返回 null；bones 里的 null 项按零向量占位） */
    private static Vec3[] snapshotBonePose(SceneObject o) {
        if (o == null || o.rig == null) return null;
        int n = o.rig.bones.size();
        Vec3[] out = new Vec3[n];
        for (int i = 0; i < n; i++) {
            Skeleton.Bone b = o.rig.bones.get(i);
            Vec3 p = b == null ? null : b.poseRot;
            out[i] = p == null ? Vec3.zero() : new Vec3(p.x, p.y, p.z);
        }
        return out;
    }

    /** 把骨骼姿态恢复成给定副本（逐骨复制；越界忽略；null 项按零向量） */
    private static void restoreBonePose(SceneObject o, Vec3[] pose) {
        if (o == null || o.rig == null || pose == null) return;
        int n = Math.min(o.rig.bones.size(), pose.length);
        for (int i = 0; i < n; i++) {
            Skeleton.Bone b = o.rig.bones.get(i);
            if (b == null) continue;
            Vec3 p = pose[i];
            b.poseRot = p == null ? Vec3.zero() : new Vec3(p.x, p.y, p.z);
        }
    }

    /**
     * 给当前选中物体绑定骨架（v0.14）：先 ensureEditable（内置原语转成可编辑网格），
     * rig = Skeleton.chain(mesh, boneCount)；rigAnim 清空；refreshRig；清键选择与骨骼下标。
     * 动画模式下会先退出动画模式；骨架/轨道变了，旧的动画撤销快照（含 rigAnim）清空。成功返回 true。
     */
    public boolean rigSelected(int boneCount) {
        if (animMode) exitAnimMode();
        SceneObject sel = model.selected();
        if (sel == null) return false;
        if (!ensureEditable(sel)) return false;
        if (sel.mesh == null || sel.mesh.triangleCount() <= 0) return false;
        Skeleton sk;
        try {
            sk = Skeleton.chain(sel.mesh, boneCount);
        } catch (Throwable t) {
            return false;
        }
        if (sk == null || sk.bones.isEmpty()) return false;
        sel.rig = sk;
        sel.rigAnim = null;
        selectedBone = 0;
        clearAnimSelection();
        animKeyDragRecorded = false;
        animHistory.clear();
        refreshRig(sel);
        syncOverlayHints(); // 新骨架默认选中骨 0，立即同步给骨骼叠加层（rigSelected 不走 notify*）
        requestRender();
        return true;
    }

    /**
     * 移除当前选中物体的骨架：rig/rigAnim 置 null；refreshRig（skinnedMesh=null，渲染回 rest mesh）；
     * 当前在骨骼轨道则回物体轨道；清键选择/骨骼下标/动画撤销历史。成功返回 true。
     */
    public boolean unrigSelected() {
        if (animMode) exitAnimMode();
        SceneObject sel = model.selected();
        if (sel == null || sel.rig == null) return false;
        sel.rig = null;
        sel.rigAnim = null;
        selectedBone = 0;
        if (animTrackMode == TRACK_BONE) animTrackMode = TRACK_OBJECT;
        clearAnimSelection();
        animKeyDragRecorded = false;
        animHistory.clear();
        refreshRig(sel);
        requestRender();
        notifyAnim();
        return true;
    }

    /** 按当前网格重新计算权重（autoBind）+ refreshRig；无骨架/无网格返回 false */
    public boolean rebindSelectedRig() {
        if (animMode) exitAnimMode();
        SceneObject sel = model.selected();
        if (sel == null || sel.rig == null || sel.mesh == null || sel.rig.bones.isEmpty()) return false;
        try {
            sel.rig.autoBind(sel.mesh);
        } catch (Throwable t) {
            return false;
        }
        refreshRig(sel);
        requestRender();
        return true;
    }

    /* ---------------- 导出：MP4 / 当前帧 PNG（v0.12，GL 线程逐帧离屏渲染） ---------------- */

    public interface ExportCallback {
        /** 在 UI 线程回调 */
        void onProgress(int done, int total);
        /** 在 UI 线程回调；ok=false 时 message 是失败原因 */
        void onDone(boolean ok, String message);
    }

    public boolean isExporting() { return exporting; }

    /**
     * 请求取消正在进行的导出（v0.13.0）。只在 exporting 时生效：GL 线程每帧顶部检查 volatile 标记，
     * 置位后不再渲染/编码剩余帧，跳过 finish()，onDone(false, EXPORT_CANCELLED)；未导出时调用无效果。
     */
    public void requestExportCancel() {
        if (exporting) exportCancel = true;
    }

    /** 是否已请求取消当前导出（进度对话框据此不再把"正在取消…"覆盖回帧进度） */
    public boolean isExportCancelRequested() { return exportCancel; }

    private void deliverProgress(final ExportCallback cb, final int done, final int total) {
        if (cb == null) return;
        post(new Runnable() {
            @Override
            public void run() {
                cb.onProgress(done, total);
            }
        });
    }

    private void deliverDone(final ExportCallback cb, final boolean ok, final String message) {
        if (cb == null) return;
        post(new Runnable() {
            @Override
            public void run() {
                cb.onDone(ok, message);
            }
        });
    }

    /**
     * 把当前动画按指定参数导出成 MP4（v0.13.0）：GL 线程上逐帧（t = opts.timeAt(i, dur)）应用动画 +
     * 离屏渲染（opts.postFx 时带描边/暗角后处理）+ H.264 编码。首帧时间 = 起止范围的起点；
     * 总帧数 = opts.frameCount(dur)（范围内的帧数，进度 1..total 也相对本次范围）。
     * 导出期间会隐藏辅助层（手柄/建模线框），结束后恢复。
     * 取消：每帧顶部检查 exportCancel，置位即中止剩余帧并跳过 enc.finish()，
     * onDone(false, EXPORT_CANCELLED)；未完成的缓存文件由调用方删除。
     * 失败通过 onDone(false, 原因) 返回。
     */
    public void exportMp4(final File outFile, final ExportOptions opts, final ExportCallback cb) {
        if (!animMode) {
            deliverDone(cb, false, "not in animation mode");
            return;
        }
        if (exporting) {
            deliverDone(cb, false, "busy");
            return;
        }
        if (opts == null) {
            deliverDone(cb, false, "export options missing");
            return;
        }
        final float dur = model.animDuration;
        if (!ExportOptions.validRange(opts.startSec, opts.endSec, dur)) {
            deliverDone(cb, false, "时间范围不合法");
            return;
        }
        exporting = true;
        exportCancel = false;
        if (animPlaying) pauseAnim();
        final int w = Math.max(2, (opts.width / 2) * 2);
        final int h = Math.max(2, (opts.height / 2) * 2);
        final int useFps = opts.fps;
        final int total = opts.frameCount(dur);
        final boolean withPostFx = opts.postFx;
        queueEvent(new Runnable() {
            @Override
            public void run() {
                boolean wasHidden = renderer.hideOverlay;
                Mp4Exporter enc = null;
                String err = null;
                boolean cancelled = false;
                float savedTime = animTime;
                try {
                    renderer.setOverlayHidden(true);
                    enc = new Mp4Exporter(outFile, w, h, useFps);
                    for (int i = 0; i < total; i++) {
                        if (exportCancel) { // 每帧顶部检查：取消在一帧内生效
                            cancelled = true;
                            break;
                        }
                        float t = opts.timeAt(i, dur);
                        animTime = t;
                        applyAnimAt(t);
                        byte[] rgba = renderer.renderOffscreen(w, h, withPostFx);
                        if (rgba == null) throw new IllegalStateException("离屏渲染失败");
                        // 渲染这一帧期间用户点了取消：这一帧都不编码，直接中止
                        if (exportCancel) {
                            cancelled = true;
                            break;
                        }
                        enc.encodeFrame(rgba);
                        if (i % 3 == 0 || i == total - 1) deliverProgress(cb, i + 1, total);
                    }
                    if (cancelled || exportCancel) {
                        cancelled = true;
                        err = EXPORT_CANCELLED;
                        // 取消时跳过 enc.finish()：不写 MP4 收尾，由调用方删除缓存文件
                    } else {
                        enc.finish();
                    }
                } catch (Throwable t) {
                    if (exportCancel) {
                        err = EXPORT_CANCELLED;
                    } else {
                        err = t.getMessage();
                        if (err == null || err.length() == 0) err = t.getClass().getSimpleName();
                    }
                } finally {
                    if (enc != null) enc.close();
                    renderer.setOverlayHidden(wasHidden);
                    animTime = savedTime;
                    applyAnimAt(savedTime);
                    requestRender();
                    exporting = false;
                    exportCancel = false;
                }
                deliverDone(cb, err == null, err == null ? outFile.getAbsolutePath() : err);
            }
        });
    }

    /**
     * 旧 5 参重载（v0.12 调用方兼容）：全片导出、不含后处理；
     * 等价于 exportMp4(outFile, ExportOptions.full(width, height, fps), cb)。
     */
    public void exportMp4(final File outFile, final int width, final int height, final int fps, final ExportCallback cb) {
        exportMp4(outFile, ExportOptions.full(width, height, fps), cb);
    }

    /** 导出当前帧（播放头姿态）为 PNG：GL 线程离屏渲染一次，UI 线程写文件 */
    public void exportFramePng(final File outFile, final int width, final int height, final ExportCallback cb) {
        if (exporting) {
            deliverDone(cb, false, "busy");
            return;
        }
        exporting = true;
        if (animPlaying) pauseAnim();
        final int w = Math.max(2, width);
        final int h = Math.max(2, height);
        queueEvent(new Runnable() {
            @Override
            public void run() {
                boolean wasHidden = renderer.hideOverlay;
                String err = null;
                try {
                    renderer.setOverlayHidden(true);
                    byte[] rgba = renderer.renderOffscreen(w, h);
                    if (rgba == null) throw new IllegalStateException("离屏渲染失败");
                    int[] px = new int[w * h];
                    for (int i = 0, n = w * h; i < n; i++) {
                        int r = rgba[i * 4] & 0xff;
                        int g = rgba[i * 4 + 1] & 0xff;
                        int b = rgba[i * 4 + 2] & 0xff;
                        int a = rgba[i * 4 + 3] & 0xff;
                        px[i] = (a << 24) | (r << 16) | (g << 8) | b;
                    }
                    Bitmap bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
                    FileOutputStream fos = new FileOutputStream(outFile);
                    try {
                        if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)) {
                            throw new IllegalStateException("PNG 编码失败");
                        }
                    } finally {
                        fos.close();
                        bmp.recycle();
                    }
                } catch (Throwable t) {
                    err = t.getMessage();
                    if (err == null || err.length() == 0) err = t.getClass().getSimpleName();
                } finally {
                    renderer.setOverlayHidden(wasHidden);
                    requestRender();
                    exporting = false;
                }
                deliverDone(cb, err == null, err == null ? outFile.getAbsolutePath() : err);
            }
        });
    }

    /**
     * 存盘用 JSON：动画模式下物体当前姿态可能只是播放/预览姿态，
     * 这里临时换回基础姿态再序列化（关键帧轨道照常写入），写完恢复显示姿态。
     */
    public String sceneToJsonForSave() {
        if (!animMode || animBase == null) return model.toJson();
        HashMap<Integer, float[]> display = new HashMap<Integer, float[]>();
        HashMap<Integer, Vec3[]> rigDisplay = new HashMap<Integer, Vec3[]>();
        for (int i = 0; i < model.objects.size(); i++) {
            SceneObject o = model.objects.get(i);
            display.put(Integer.valueOf(o.id), new float[] {
                    o.position.x, o.position.y, o.position.z,
                    o.rotation.x, o.rotation.y, o.rotation.z,
                    o.scale.x, o.scale.y, o.scale.z,
            });
            Vec3[] rp = snapshotBonePose(o);
            if (rp != null) rigDisplay.put(Integer.valueOf(o.id), rp);
        }
        for (int i = 0; i < model.objects.size(); i++) {
            SceneObject o = model.objects.get(i);
            float[] b = animBase.get(Integer.valueOf(o.id));
            if (b == null) continue;
            o.position = new Vec3(b[0], b[1], b[2]);
            o.rotation = new Vec3(b[3], b[4], b[5]);
            o.scale = new Vec3(b[6], b[7], b[8]);
        }
        // 骨骼静态姿态同样换回进入动画模式时的基础姿态（v0.14）：不要把播放/预览姿态写进 rig 的 poseRot
        if (rigBase != null) {
            for (int i = 0; i < model.objects.size(); i++) {
                SceneObject o = model.objects.get(i);
                Vec3[] bp = rigBase.get(Integer.valueOf(o.id));
                if (bp == null) continue;
                restoreBonePose(o, bp);
            }
        }
        String json = model.toJson();
        for (int i = 0; i < model.objects.size(); i++) {
            SceneObject o = model.objects.get(i);
            float[] b = display.get(Integer.valueOf(o.id));
            if (b == null) continue;
            o.position = new Vec3(b[0], b[1], b[2]);
            o.rotation = new Vec3(b[3], b[4], b[5]);
            o.scale = new Vec3(b[6], b[7], b[8]);
        }
        // 恢复显示用骨骼姿态
        for (int i = 0; i < model.objects.size(); i++) {
            SceneObject o = model.objects.get(i);
            Vec3[] cur = rigDisplay.get(Integer.valueOf(o.id));
            if (cur == null) continue;
            restoreBonePose(o, cur);
        }
        return json;
    }

    /** 整个场景被替换（切工程/新建/导入/删除工程）后调用：清掉撤销栈与建模/动画状态，避免旧快照套到新物体上 */
    public void onSceneReplaced() {
        if (animMode) exitAnimMode();
        animMultiSelect = false;
        animTrackMode = TRACK_OBJECT;
        selectedBone = 0;
        clearAnimSelection();
        animKeyDragRecorded = false;
        rigBase = null;
        animHistory.clear();
        undoStack.clear();
        redoStack.clear();
        if (editState.inEditMode()) exitEdit();
        editState.clearSelection();
        boneDragIndex = -1;
        boneDragStart = null;
        gesture = G_NONE;
        objectDragRecorded = false;
        // 加载工程后按保存的静态姿态/骨架重算蒙皮，骨架示例与旧工程都立刻生效（v0.14）
        refreshAllRigs();
        requestRender();
        notifySelection();
        notifyEditState();
    }

    /** 进入动画模式时记下的基础姿态（没有则 null） */
    public float[] animBaseOf(int objectId) {
        return animBase == null ? null : animBase.get(Integer.valueOf(objectId));
    }

    private void applyAnimAt(float t) {
        for (int i = 0; i < model.objects.size(); i++) {
            SceneObject o = model.objects.get(i);
            if (o.anim != null && !o.anim.isEmpty()) {
                Vec3[] v = o.anim.sample(t);
                if (v != null) {
                    o.position = v[0];
                    o.rotation = v[1];
                    o.scale = v[2];
                }
            }
            // 骨架（v0.14）：姿态先归零 → 逐骨采样 rigAnim → 刷新蒙皮；无 rig 的物体零额外开销
            if (o.rig != null && o.mesh != null) {
                o.rig.resetPose();
                if (o.rigAnim != null) {
                    int nb = o.rig.bones.size();
                    for (int b = 0; b < nb; b++) {
                        Vec3 br = o.rigAnim.sample(b, t);
                        if (br != null) {
                            Skeleton.Bone bone = o.rig.bones.get(b);
                            if (bone != null) bone.poseRot = br;
                        }
                    }
                }
                refreshRig(o);
            }
        }
        if (model.cameraAnim != null && !model.cameraAnim.isEmpty()) {
            float[] cs = model.cameraAnim.sample(t);
            if (cs != null) {
                camera.yaw = cs[0];
                camera.pitch = cs[1];
                camera.distance = cs[2];
                camera.target = new Vec3(cs[3], cs[4], cs[5]);
            }
        }
        requestRender();
    }

    private final Runnable animTick = new Runnable() {
        @Override
        public void run() {
            if (!animMode || !animPlaying) return;
            long now = SystemClock.uptimeMillis();
            float dur = Math.max(0.2f, model.animDuration);
            float t = animPlayStartTime + (now - animPlayStartUptime) / 1000f;
            if (t >= dur) {
                if (model.animLoop) {
                    t = t % dur;
                    animPlayStartTime = t;
                    animPlayStartUptime = now;
                } else {
                    t = dur;
                    animTime = t;
                    animPlaying = false;
                    applyAnimAt(t);
                    notifyAnim();
                    return;
                }
            }
            animTime = t;
            applyAnimAt(t);
            notifyAnim();
            postDelayed(this, 16);
        }
    };

    /* ---------------------------------------------------------------- 通知 */

    /**
     * 同步渲染端辅助层状态：骨骼轨道时隐藏三轴手柄；把当前选中骨下标给骨骼叠加层（v0.16）。
     * 只在有 listener 通知时同步，测试里 renderer 可能为 null。
     */
    private void syncOverlayHints() {
        if (renderer == null) return;
        renderer.hideGizmo = animMode && animTrackMode == TRACK_BONE;
        renderer.setSelectedBoneIndex(selectedBoneIndex());
    }

    private void notifySelection() {
        syncOverlayHints();
        if (listener != null) listener.onSelectionChanged();
    }

    private void notifyAnim() {
        syncOverlayHints();
        if (listener != null) listener.onAnimationChanged();
    }

    private void notifyAnimEdited() {
        syncOverlayHints();
        if (listener != null) listener.onAnimationChanged();
        if (listener != null) listener.onAnimationEdited();
    }

    private void notifyMeshEdited() {
        if (listener != null) listener.onMeshEdited();
    }

    private void notifyEditState() {
        if (listener != null) listener.onEditStateChanged();
    }

    /* ---------------------------------------------------------------- 命中测试 */

    private static float round2(float v) {
        return Math.round(v * 100f) / 100f;
    }

    private float density() {
        try {
            float d = getResources().getDisplayMetrics().density;
            return d > 0f ? d : 1f;
        } catch (Throwable t) {
            return 1f;   // 极端情况（未附着/测试环境）按 1 处理，不拖垮手势
        }
    }

    private Mat4 viewProj() {
        return renderer.viewProj();
    }

    private float[] project(Vec3 world) {
        Mat4 vp = renderer.viewProj();
        float[] m = vp.m;
        float x = m[0] * world.x + m[4] * world.y + m[8] * world.z + m[12];
        float y = m[1] * world.x + m[5] * world.y + m[9] * world.z + m[13];
        float w = m[3] * world.x + m[7] * world.y + m[11] * world.z + m[15];
        if (Math.abs(w) < 1e-6f) return null;
        float nx = x / w;
        float ny = y / w;
        return new float[] {
                (nx * 0.5f + 0.5f) * renderer.viewW,
                (1f - (ny * 0.5f + 0.5f)) * renderer.viewH
        };
    }

    /** 返回命中的轴序号：0=X 1=Y 2=Z，未命中 -1 */
    private int hitAxis(float x, float y) {
        SceneObject sel = model.selected();
        if (sel == null) return -1;
        float tolerance = 26f * density();
        float len = renderer.gizmoLength();
        int best = -1;
        float bestDist = tolerance;
        for (int i = 0; i < 3; i++) {
            Vec3 dir = axisDir(i);
            Vec3 end = new Vec3(
                    sel.position.x + dir.x * len,
                    sel.position.y + dir.y * len,
                    sel.position.z + dir.z * len);
            float[] a = project(sel.position);
            float[] b = project(end);
            if (a == null || b == null) continue;
            float d = pointSegmentDistance(x, y, a[0], a[1], b[0], b[1]);
            if (d < bestDist) {
                bestDist = d;
                best = i;
            }
        }
        return best;
    }

    private static float pointSegmentDistance(float px, float py, float ax, float ay, float bx, float by) {
        float dx = bx - ax;
        float dy = by - ay;
        float len2 = dx * dx + dy * dy;
        if (len2 < 1e-4f) {
            float ddx = px - ax;
            float ddy = py - ay;
            return (float) Math.sqrt(ddx * ddx + ddy * ddy);
        }
        float t = ((px - ax) * dx + (py - ay) * dy) / len2;
        t = Math.max(0f, Math.min(1f, t));
        float cx = ax + dx * t;
        float cy = ay + dy * t;
        float ex = px - cx;
        float ey = py - cy;
        return (float) Math.sqrt(ex * ex + ey * ey);
    }

    private static Vec3 axisDir(int axis) {
        if (axis == 0) return new Vec3(1f, 0f, 0f);
        if (axis == 1) return new Vec3(0f, 1f, 0f);
        return new Vec3(0f, 0f, 1f);
    }

    private Picking.Ray screenRay(float x, float y) {
        return Picking.screenRay(renderer.viewProj(), renderer.viewW, renderer.viewH, x, y);
    }

    private SceneObject pickAt(float x, float y) {
        return Picking.pick(model, renderer.viewProj(), renderer.viewW, renderer.viewH, x, y);
    }

    /** 当前选中物体在屏幕 (x,y) 附近（BONE_PICK_RADIUS_DP × density 像素内）的最近骨骼；没有/未就绪返回 -1 */
    private int pickBone(float x, float y) {
        if (renderer == null) return -1;
        return pickBoneAt(model.selected(), renderer.viewProj(), renderer.viewW, renderer.viewH,
                x, y, BONE_PICK_RADIUS_DP * density());
    }

    private static float distance(MotionEvent e) {
        if (e.getPointerCount() < 2) return 0f;
        float dx = e.getX(0) - e.getX(1);
        float dy = e.getY(0) - e.getY(1);
        return (float) Math.sqrt(dx * dx + dy * dy);
    }
}
