import cn.cyps.xyz3d.editor.AnimHistory;
import cn.cyps.xyz3d.editor.AnimTrack;
import cn.cyps.xyz3d.editor.EditState;
import cn.cyps.xyz3d.editor.EditorView;
import cn.cyps.xyz3d.editor.PrimitiveData;
import cn.cyps.xyz3d.editor.SceneModel;
import cn.cyps.xyz3d.editor.SceneObject;
import cn.cyps.xyz3d.editor.Skeleton;
import cn.cyps.xyz3d.engine.Camera;
import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;

import sun.misc.Unsafe;

/**
 * 场景撤销（v0.16）JVM 测试：EditorView 的「场景快照式」撤销栈。
 *
 * 为什么用 Unsafe/反射探针：EditorView 继承 GLSurfaceView，正常构造要 Android Context + GL 线程；
 * 这里沿用 RigEditTest 的脚手架：Unsafe 跳过构造函数，并挂一个未启动的 GLThread 让 requestRender()
 * 只做 notifyAll；再用反射调用私有入口（pushUndo / afterMeshTopologyChanged / applyObjectDragMove）。
 *
 * 覆盖：
 *  1) 基础：空栈/计数/标签；属性（position/rotation/scale/color/material/texture/name）撤销重做；
 *     对象引用保持；selectedId 与 editState.objectId 恢复；撤销/重做通知 UI 回调；
 *  2) captureUndoSnapshot / commitUndoSnapshot（属性面板输入框「先抓快照、提交时才入栈」的会话 API）；
 *  3) 添加形状（addShape / addImportedMesh / createLathe / addPolygonShape / addCustomMesh）撤销重做；
 *  4) 删除 / 复制物体：恢复物体内容/顺序/选中/nextId，删除后撤销加回的带骨架物体重新绑定蒙皮；
 *  5) 网格撤销兼容：反射 pushUndo + 换网格 → undoMesh/redoMesh 旧语义（autoBind + 刷新蒙皮 + 对象引用）；
 *     公开入口 subdivideSelected 也进撤销栈；pushUndo 对未转可编辑网格的物体保持旧守卫；
 *  6) 拖动落位 helper：首次真正改变记一步、连续移动不重复记、同值不记、动画模式不记；
 *  7) 选中项与骨架/蒙皮刷新：属性撤销、网格拓扑撤销/重做后 rig/skinnedMesh 刷新与版本递增；
 *  8) 40 步上限裁剪、redo 栈清空与标签沿用；
 *  9) 职责边界：场景撤销不回退 anim/rig/rigAnim；转可编辑网格后不把物体降回内置原语；onSceneReplaced 清栈；
 * 10) 动画模式：快照抓基础姿态（animBase）而不是显示姿态，撤销后退出动画仍正确。
 *
 * 说明：EditorActivity 的界面埋点（数字框提交、按钮、布尔回滚等）依赖真实 Android View/窗口，
 * 本 JVM 测试只驱动 EditorView 新 API 与等价调用序列（recordUndo → 改 model → undoMesh/redoMesh），
 * 不启动 Activity；Activity 侧的刷新（refreshAll / TextureStore.attachAll）由代码路径保证。
 *
 * 运行：java -cp "$OUT:$APP_CLASSES:$ANDROID_JAR" SceneUndoTest
 */
public final class SceneUndoTest {

    static Unsafe U;
    static EditorView ev;
    static SceneModel model;
    static TestListener listener;
    static int pass = 0;
    static int fail = 0;

    /** 记录 EditorView 回调次数：验证撤销/重做会通知界面刷新 */
    static final class TestListener implements EditorView.Listener {
        int selection, moved, mesh, editState, anim, animEdited;

        @Override public void onSelectionChanged() { selection++; }
        @Override public void onObjectMoved() { moved++; }
        @Override public void onMeshEdited() { mesh++; }
        @Override public void onEditStateChanged() { editState++; }
        @Override public void onAnimationChanged() { anim++; }
        @Override public void onAnimationEdited() { animEdited++; }

        void reset() { selection = moved = mesh = editState = anim = animEdited = 0; }
    }

    public static void main(String[] args) {
        try {
            Field uf = Unsafe.class.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            U = (Unsafe) uf.get(null);
        } catch (Throwable t) {
            System.out.println("FAIL 无法获取 Unsafe: " + t);
            System.exit(1);
        }
        System.out.println("== XYZ 3D ENGINE · scene-undo 测试（EditorView 场景快照撤销探针） ==");
        String[] groups = {
                "testBasicsAndPropertyUndo", "testCaptureCommit", "testAddShapes",
                "testDeleteAndDuplicate", "testMeshUndoCompatible", "testSubdivideEntry",
                "testDragRecordingOnce", "testSelectedIdAndRigRefresh",
                "testLimitAndRedoClearing", "testScopeBoundaries", "testAnimModeBasePose",
                "testOnSceneReplaced",
        };
        for (int i = 0; i < groups.length; i++) {
            try {
                Method m = SceneUndoTest.class.getDeclaredMethod(groups[i]);
                m.setAccessible(true);
                m.invoke(null);
            } catch (Throwable t) {
                Throwable cause = t.getCause() != null ? t.getCause() : t;
                fail++;
                System.out.println("  FAIL 组 " + groups[i] + " 异常: " + cause);
                cause.printStackTrace(System.out);
            }
        }
        System.out.println("----------------------------------------");
        System.out.println("合计: PASS " + pass + " / FAIL " + fail);
        if (fail > 0) {
            System.out.println("有失败用例，退出码 1");
            System.exit(1);
        }
        System.out.println("全部通过");
    }

    /* ============================================================ 反射 / Unsafe 基础设施（同 RigEditTest） */

    static long off(String name) {
        try {
            Field f = EditorView.class.getDeclaredField(name);
            return U.objectFieldOffset(f);
        } catch (Exception e) {
            throw new RuntimeException("取字段失败 " + name, e);
        }
    }

    static void putObj(String n, Object v) { U.putObject(ev, off(n), v); }
    static Object getObj(String n) { return U.getObject(ev, off(n)); }
    static void putBool(String n, boolean v) { U.putBoolean(ev, off(n), v); }
    static boolean getBool(String n) { return U.getBoolean(ev, off(n)); }
    static void putInt(String n, int v) { U.putInt(ev, off(n), v); }
    static int getInt(String n) { return U.getInt(ev, off(n)); }
    static void putFloat(String n, float v) { U.putFloat(ev, off(n), v); }
    static float getFloat(String n) { return U.getFloat(ev, off(n)); }

    /** 用 Unsafe 跳过构造函数造一个 EditorView（默认对象模式），并挂未启动的 GLThread */
    static void newView(SceneModel m) {
        newView(m, false);
    }

    static void newView(SceneModel m, boolean animMode) {
        try {
            ev = (EditorView) U.allocateInstance(EditorView.class);
            Class<?> gt = Class.forName("android.opengl.GLSurfaceView$GLThread");
            Constructor<?> ctor = gt.getDeclaredConstructor(java.lang.ref.WeakReference.class);
            ctor.setAccessible(true);
            Object glThread = ctor.newInstance(new java.lang.ref.WeakReference<android.opengl.GLSurfaceView>(ev));
            Field glf = android.opengl.GLSurfaceView.class.getDeclaredField("mGLThread");
            glf.setAccessible(true);
            glf.set(ev, glThread);
        } catch (Throwable t) {
            fail++;
            System.out.println("  FAIL 初始化 EditorView 探针失败: " + t);
            t.printStackTrace(System.out);
            return;
        }
        model = m;
        putObj("model", m);
        putObj("camera", new Camera());
        putObj("editState", new EditState());
        putObj("undoStack", new ArrayList<Object>());
        putObj("redoStack", new ArrayList<Object>());
        putObj("animSelectedKeys", new ArrayList<Float>());
        putObj("animHistory", new AnimHistory());
        putObj("animBase", null);
        putObj("rigBase", null);
        putObj("boneDragStart", null);
        putObj("keyClipboard", null);
        putObj("camClipboard", null);
        putObj("boneClipboardRot", null);
        putBool("animMode", animMode);
        putBool("animPlaying", false);
        putBool("animMultiSelect", false);
        putBool("animKeyDragRecorded", false);
        putBool("camBaseSaved", false);
        putBool("dragActive", false);
        putBool("objectDragRecorded", false);
        putInt("animTrackMode", EditorView.TRACK_OBJECT);
        putInt("selectedBone", 0);
        putInt("animEasing", AnimTrack.EASE_SMOOTH);
        putInt("gesture", 0);
        putInt("axisIndex", -1);
        putInt("boneDragIndex", -1);
        putFloat("animTime", 0f);
        putFloat("downX", 0f);
        putFloat("downY", 0f);
        listener = new TestListener();
        ev.setListener(listener);
    }

    static Object call(String name, Class<?>[] types, Object... args) {
        try {
            Method m = EditorView.class.getDeclaredMethod(name, types);
            m.setAccessible(true);
            return m.invoke(ev, args);
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            fail++;
            System.out.println("  FAIL 反射调用 " + name + " 抛异常: " + cause);
            cause.printStackTrace(System.out);
            return null;
        }
    }

    static boolean callBool(String name, Class<?>[] types, Object... args) {
        Object r = call(name, types, args);
        return r instanceof Boolean && ((Boolean) r).booleanValue();
    }

    static void callVoid(String name, Class<?>[] types, Object... args) {
        call(name, types, args);
    }

    /* ============================================================ 模型 / 断言工具 */

    /** 场景：1 方块（属性齐全）+ 2 带 3 骨骨架的胶囊 + 3 平面；selected=1，nextId=4 */
    static SceneModel makeScene() {
        SceneModel m = new SceneModel();
        SceneObject a = new SceneObject(1, "方块A", SceneObject.TYPE_CUBE);
        a.position = new Vec3(1f, 0.5f, 2f);
        a.rotation = new Vec3(10f, 20f, 30f);
        a.scale = new Vec3(1.5f, 2f, 2.5f);
        a.color = new Vec3(0.1f, 0.2f, 0.3f);
        a.material = 2;
        a.textureName = "tex.png";
        a.texture = new byte[] { 1, 2, 3 };

        SceneObject b = new SceneObject(2, "胶囊", SceneObject.TYPE_CUSTOM);
        b.mesh = PrimitiveData.capsule(0.26f, 1.7f, 10);
        b.meshVersion = 1;
        b.position = new Vec3(-2f, 1f, 0f);
        b.rig = Skeleton.chain(b.mesh, 3);
        b.skinnedMesh = b.rig.deform(b.mesh);
        b.rigPoseVersion = 1;
        b.material = 3;

        SceneObject c = new SceneObject(3, "地面", SceneObject.TYPE_PLANE);
        c.position = new Vec3(0f, 0f, 0f);
        c.scale = new Vec3(14f, 1f, 14f);
        c.material = 1;

        m.objects.add(a);
        m.objects.add(b);
        m.objects.add(c);
        m.selectedId = 1;
        m.setNextId(4);
        return m;
    }

    /** 物体 1 带 3 骨骨架；物体 2 无骨架；selected=1，nextId=3（对齐 RigEditTest） */
    static SceneModel makeRiggedModel() {
        SceneModel m = new SceneModel();
        SceneObject a = new SceneObject(1, "Rigged", SceneObject.TYPE_CUSTOM);
        a.mesh = PrimitiveData.capsule(0.26f, 1.7f, 10);
        a.meshVersion = 1;
        a.rig = Skeleton.chain(a.mesh, 3);
        a.rigAnim = null;
        a.skinnedMesh = a.rig.deform(a.mesh);
        a.rigPoseVersion = 1;
        SceneObject b = new SceneObject(2, "Plain", SceneObject.TYPE_CUSTOM);
        b.mesh = PrimitiveData.capsule(0.20f, 1.0f, 8);
        b.meshVersion = 1;
        m.objects.add(a);
        m.objects.add(b);
        m.selectedId = 1;
        m.setNextId(3);
        return m;
    }

    static boolean near(float a, float b) {
        return !Float.isNaN(a) && !Float.isInfinite(a) && Math.abs(a - b) <= 1e-3f;
    }

    static float maxDiff(float[] a, float[] b) {
        if (a == null || b == null) return Float.MAX_VALUE;
        int n = Math.min(a.length, b.length);
        float m = 0f;
        for (int i = 0; i < n; i++) {
            float d = Math.abs(a[i] - b[i]);
            if (d > m) m = d;
        }
        if (a.length != b.length) m = Float.MAX_VALUE;
        return m;
    }

    static boolean bindingsValid(Skeleton sk, int vertexCount) {
        if (sk == null || sk.boneA == null || sk.boneB == null || sk.weightA == null) return false;
        if (sk.boundVertexCount != vertexCount) return false;
        if (sk.boneA.length != vertexCount || sk.boneB.length != vertexCount || sk.weightA.length != vertexCount) return false;
        int nb = sk.bones.size();
        for (int i = 0; i < vertexCount; i++) {
            int a = sk.boneA[i];
            int b = sk.boneB[i];
            float w = sk.weightA[i];
            if (a < 0 || a >= nb) return false;
            if (b != -1 && (b < 0 || b >= nb || b == a)) return false;
            if (Float.isNaN(w) || Float.isInfinite(w) || w <= 0f || w > 1f) return false;
            if (b < 0 && w != 1f) return false;
        }
        return true;
    }

    static boolean sameIds(SceneModel m, int... ids) {
        if (m.objects.size() != ids.length) return false;
        for (int i = 0; i < ids.length; i++) {
            if (m.objects.get(i) == null || m.objects.get(i).id != ids[i]) return false;
        }
        return true;
    }

    static void check(String what, boolean ok) {
        if (ok) {
            pass++;
            System.out.println("  PASS " + what);
        } else {
            fail++;
            System.out.println("  FAIL " + what);
        }
    }

    /* ============================================================ 1) 基础 + 属性撤销/重做 */

    static void testBasicsAndPropertyUndo() {
        SceneModel m = makeScene();
        SceneObject o1 = m.byId(1);
        SceneObject o2 = m.byId(2);
        SceneObject o3 = m.byId(3);
        MeshData mesh2 = o2.mesh;
        Skeleton rig2 = o2.rig;
        newView(m);

        check("初始：不可撤销/不可重做、计数 0、标签空",
                !ev.canUndo() && !ev.canRedo() && ev.undoCount() == 0 && ev.redoCount() == 0
                        && ev.undoLabels().length == 0);
        check("空栈 undoMesh/redoMesh 返回 false", !ev.undoMesh() && !ev.redoMesh());

        // 颜色
        listener.reset();
        ev.recordUndo("颜色");
        o1.color = new Vec3(0.9f, 0.8f, 0.7f);
        check("改色后：undoCount=1、标签=颜色、canUndo", ev.undoCount() == 1 && ev.canUndo() && !ev.canRedo()
                && "颜色".equals(ev.undoLabels()[0]));
        check("undo 成功", ev.undoMesh());
        check("撤销颜色：值恢复、对象引用保持、selectedId=1、可重做",
                near(o1.color.x, 0.1f) && near(o1.color.y, 0.2f) && near(o1.color.z, 0.3f)
                        && m.byId(1) == o1 && m.byId(2) == o2 && m.byId(3) == o3
                        && m.selectedId == 1 && ev.editState.objectId == 1
                        && !ev.canUndo() && ev.canRedo() && ev.redoCount() == 1);
        check("撤销通知 UI：选中/网格/建模态各至少 1 次",
                listener.selection >= 1 && listener.mesh >= 1 && listener.editState >= 1);
        check("redo 成功：颜色回新值、标签沿用、引用保持、可再撤销",
                ev.redoMesh() && near(o1.color.x, 0.9f) && near(o1.color.y, 0.8f) && near(o1.color.z, 0.7f)
                        && ev.undoLabels().length == 1 && "颜色".equals(ev.undoLabels()[0])
                        && m.byId(1) == o1 && m.byId(2) == o2 && ev.canUndo() && !ev.canRedo());

        // 其它属性一次性改
        ev.recordUndo("属性");
        o1.name = "改名方块";
        o1.position = new Vec3(7f, 8f, 9f);
        o1.rotation = new Vec3(45f, 90f, 180f);
        o1.scale = new Vec3(3f, 4f, 5f);
        o1.material = 1;
        o1.textureName = "new.png";
        o1.texture = new byte[] { 9, 8 };
        check("属性改动后 undoCount=2", ev.undoCount() == 2);
        check("撤销属性：name/pos/rot/scale/material/texture/textureName 全恢复",
                ev.undoMesh() && "方块A".equals(o1.name)
                        && near(o1.position.x, 1f) && near(o1.position.y, 0.5f) && near(o1.position.z, 2f)
                        && near(o1.rotation.x, 10f) && near(o1.rotation.y, 20f) && near(o1.rotation.z, 30f)
                        && near(o1.scale.x, 1.5f) && near(o1.scale.y, 2f) && near(o1.scale.z, 2.5f)
                        && o1.material == 2 && "tex.png".equals(o1.textureName)
                        && o1.texture != null && o1.texture.length == 3 && o1.texture[2] == 3
                        && m.byId(1) == o1);
        check("重做属性：新值回来、其它物体挂件未变",
                ev.redoMesh() && "改名方块".equals(o1.name) && near(o1.position.x, 7f)
                        && near(o1.scale.z, 5f) && o1.material == 1 && "new.png".equals(o1.textureName)
                        && o1.texture.length == 2 && o1.texture[0] == 9
                        && m.byId(1) == o1 && m.byId(2) == o2 && m.byId(3) == o3
                        && o2.mesh == mesh2 && o2.rig == rig2);
        check("连续两次撤销回到初始外观（redo 栈 2 步）",
                ev.undoMesh() && ev.undoMesh() && "方块A".equals(o1.name) && near(o1.color.x, 0.1f)
                        && near(o1.position.x, 1f) && ev.redoCount() == 2);

        // 选中项恢复
        ev.recordUndo("移动");
        o1.position = new Vec3(5f, 5f, 5f);
        ev.requestSelect(3);
        check("改选 3 后再撤销移动：选中项回快照的 1、位置恢复、editState.objectId=1",
                m.selectedId == 3 && ev.undoMesh() && m.selectedId == 1 && ev.editState.objectId == 1
                        && near(o1.position.x, 1f) && m.byId(1) == o1 && m.byId(3) == o3);
        check("之后 redo：选中项回撤销时的 3、位置回 5、editState.objectId=3",
                ev.redoMesh() && m.selectedId == 3 && ev.editState.objectId == 3 && near(o1.position.x, 5f));
        // 还原到原场景，避免影响后续断言
        newView(m);
    }

    /* ============================================================ 2) capture / commit 快照会话 */

    static void testCaptureCommit() {
        SceneModel m = makeScene();
        SceneObject o1 = m.byId(1);
        newView(m);

        Object snap = ev.captureUndoSnapshot();
        check("captureUndoSnapshot 返回凭据且不入栈", snap != null && ev.undoCount() == 0 && !ev.canUndo());
        check("无效凭据 commit 返回 false 且不入栈",
                !ev.commitUndoSnapshot("not-a-snapshot", "x") && ev.undoCount() == 0);
        o1.position = new Vec3(11f, 12f, 13f);
        o1.color = new Vec3(0.5f, 0.5f, 0.5f);
        check("commitUndoSnapshot 成功入栈并清重做栈",
                ev.commitUndoSnapshot(snap, "修改位置") && ev.undoCount() == 1
                        && "修改位置".equals(ev.undoLabels()[0]) && !ev.canRedo());
        check("提交后撤销：回抓快照时的位置/颜色、引用保持、selectedId=1",
                ev.undoMesh() && near(o1.position.x, 1f) && near(o1.position.y, 0.5f)
                        && near(o1.position.z, 2f) && near(o1.color.x, 0.1f)
                        && m.byId(1) == o1 && m.selectedId == 1);
        check("重做：回提交前状态（位置 11/12/13、颜色 0.5）",
                ev.redoMesh() && near(o1.position.x, 11f) && near(o1.position.y, 12f)
                        && near(o1.position.z, 13f) && near(o1.color.x, 0.5f));

        // 同一份快照重复提交：两次提交得到两个独立步骤（调用方负责只用一次；这里验证 API 不被消费坏）
        Object snap2 = ev.captureUndoSnapshot();
        o1.name = "中间";
        check("再次 capture→commit 正常", ev.commitUndoSnapshot(snap2, "改名") && "改名".equals(ev.undoLabels()[0])
                && ev.undoMesh() && "方块A".equals(o1.name) && near(o1.position.x, 11f));

        // recordUndo(null) 标签兜底
        SceneModel m2 = makeScene();
        SceneObject p = m2.byId(1);
        newView(m2);
        ev.recordUndo(null);
        p.name = "x";
        check("recordUndo(null) 标签兜底为「编辑」且可撤销",
                ev.undoCount() == 1 && "编辑".equals(ev.undoLabels()[0]) && ev.undoMesh() && "方块A".equals(p.name));
        // 新改动清空重做
        ev.recordUndo("新改动");
        p.name = "y";
        check("新改动清空重做栈", !ev.canRedo() && ev.redoCount() == 0 && ev.undoCount() == 1);
        check("撤销新改动：名字回方块A，重做栈有 1 步", ev.undoMesh() && "方块A".equals(p.name) && ev.redoCount() == 1);
    }

    /* ============================================================ 3) 添加形状/导入/旋转体/多边形 */

    static void testAddShapes() {
        SceneModel m = makeScene();
        SceneObject o1 = m.byId(1);
        SceneObject o2 = m.byId(2);
        SceneObject o3 = m.byId(3);
        newView(m);

        MeshData cone = PrimitiveData.cone(0.5f, 1.2f, 24);
        SceneObject s4 = ev.addShape(cone, "圆锥");
        check("addShape：新物体 id=4、名字=圆锥、自动选中、记一步「添加 圆锥」",
                s4 != null && s4.id == 4 && "圆锥".equals(s4.name) && m.selectedId == 4
                        && ev.undoCount() == 1 && "添加 圆锥".equals(ev.undoLabels()[0])
                        && s4.mesh == cone && near(s4.position.x, 0f));
        MeshData capsule = PrimitiveData.capsule(0.35f, 0.8f, 16);
        check("addImportedMesh 成功、id=5、记「导入模型」", ev.addImportedMesh(capsule) && m.byId(5) != null
                && m.byId(5).mesh == capsule && ev.undoCount() == 2 && "导入模型".equals(ev.undoLabels()[0])
                && m.selectedId == 5);
        check("createLathe 成功、id=6、记「旋转体」",
                ev.createLathe(new float[] { 0f, 0.3f, 0.2f, 0f }, new float[] { 0f, 0.2f, 0.7f, 1f })
                        && m.byId(6) != null && m.byId(6).mesh != null && m.byId(6).mesh.triangleCount() > 0
                        && ev.undoCount() == 3 && "旋转体".equals(ev.undoLabels()[0]) && m.selectedId == 6);
        check("addPolygonShape 成功、id=7、记「添加 多边形」",
                ev.addPolygonShape(new float[] { 0f, 1f, 1f, 0f }, new float[] { 0f, 0f, 1f, 1f }, 0.6f)
                        && m.byId(7) != null && "多边形".equals(m.byId(7).name)
                        && ev.undoCount() == 4 && "添加 多边形".equals(ev.undoLabels()[0]) && m.selectedId == 7);
        MeshData custom = PrimitiveData.torus(0.42f, 0.16f, 16, 8);
        SceneObject s8 = ev.addCustomMesh(custom, "自定义");
        check("addCustomMesh（addShape 别名）：id=8、记「添加 自定义」",
                s8 != null && s8.id == 8 && "自定义".equals(s8.name) && s8.mesh == custom
                        && ev.undoCount() == 5 && "添加 自定义".equals(ev.undoLabels()[0]) && m.selectedId == 8);
        // 失败不记撤销
        check("addShape(空网格) 返回 null 不记撤销",
                ev.addShape(new MeshData(new float[0], new short[0]), "空") == null && ev.undoCount() == 5);
        check("addImportedMesh(空网格) 返回 false 不记撤销",
                !ev.addImportedMesh(new MeshData(new float[0], new short[0])) && ev.undoCount() == 5);
        check("addPolygonShape 失败返回 false 不记撤销",
                !ev.addPolygonShape(null, null, 0.6f) && ev.undoCount() == 5);

        // 连续撤销 5 步回到初始场景
        boolean undoOk = true;
        for (int i = 0; i < 5; i++) undoOk = undoOk && ev.undoMesh();
        check("连续撤销 5 步：回到 3 个物体、顺序 1/2/3、选中 1、nextId=4、对象引用保持",
                undoOk && sameIds(m, 1, 2, 3) && m.selectedId == 1 && m.nextId() == 4
                        && m.byId(1) == o1 && m.byId(2) == o2 && m.byId(3) == o3
                        && !ev.canUndo() && ev.redoCount() == 5);
        // 连续重做 5 步
        boolean redoOk = true;
        for (int i = 0; i < 5; i++) redoOk = redoOk && ev.redoMesh();
        check("连续重做 5 步：id 4..8 按序加回、选中 8、nextId=9",
                redoOk && sameIds(m, 1, 2, 3, 4, 5, 6, 7, 8) && m.selectedId == 8 && m.nextId() == 9
                        && "圆锥".equals(m.byId(4).name) && m.byId(4).mesh == cone
                        && m.byId(5).name != null && m.byId(5).mesh == capsule
                        && "多边形".equals(m.byId(7).name) && m.byId(7).mesh != null
                        && "自定义".equals(m.byId(8).name) && m.byId(8).mesh == custom
                        && m.byId(1) == o1 && m.byId(2) == o2 && m.byId(3) == o3
                        && ev.undoLabels().length == 5 && "添加 自定义".equals(ev.undoLabels()[0]));
        // 撤销一步：只移除最后添加的 id=8，选中回 7
        check("撤销一步：只移除 id=8、选中回 7、nextId 回 8",
                ev.undoMesh() && sameIds(m, 1, 2, 3, 4, 5, 6, 7) && m.selectedId == 7 && m.nextId() == 8
                        && m.byId(1) == o1 && m.byId(3) == o3);
    }

    /* ============================================================ 4) 删除 / 复制 */

    static void testDeleteAndDuplicate() {
        SceneModel m = makeScene();
        SceneObject o1 = m.byId(1);
        SceneObject oldO2 = m.byId(2);
        SceneObject o3 = m.byId(3);
        MeshData mesh2 = oldO2.mesh;
        Skeleton rig2 = oldO2.rig;
        newView(m);

        // 删除物体 2
        ev.requestSelect(2);
        ev.recordUndo("删除物体");
        check("删除成功：只剩 1/3、选中最后物体 3", m.deleteSelected() && sameIds(m, 1, 3) && m.selectedId == 3);
        check("undo 成功", ev.undoMesh());
        SceneObject restored = m.byId(2);
        check("撤销删除：物体顺序回 1/2/3、选中回 2、nextId=4、现存物体引用保持",
                sameIds(m, 1, 2, 3) && m.selectedId == 2 && m.nextId() == 4
                        && m.byId(1) == o1 && m.byId(3) == o3);
        check("撤销删除：被删物体按副本加回、字段/网格/骨架/贴图保持",
                restored != null && restored != oldO2 && "胶囊".equals(restored.name)
                        && restored.type == SceneObject.TYPE_CUSTOM && near(restored.position.x, -2f)
                        && near(restored.position.y, 1f) && restored.material == 3
                        && restored.mesh == mesh2 && restored.rig == rig2 && restored.meshVersion == 1);
        check("撤销删除：加回的带骨架物体重新绑定并刷新蒙皮（权重有效、skinnedMesh 顶点数一致、版本已重置并递增）",
                restored != null && restored.rig != null && bindingsValid(restored.rig, mesh2.vertexCount())
                        && restored.skinnedMesh != null && restored.skinnedMesh.vertexCount() == mesh2.vertexCount()
                        && restored.rigPoseVersion >= 1);
        check("撤销删除通知 UI（选中/网格/建模态）",
                listener.selection >= 1 && listener.mesh >= 1 && listener.editState >= 1);
        check("重做删除：物体 2 再次移除、顺序 1/3、选中 3、nextId=4、现存引用保持",
                ev.redoMesh() && sameIds(m, 1, 3) && m.byId(2) == null && m.selectedId == 3 && m.nextId() == 4
                        && m.byId(1) == o1 && m.byId(3) == o3);
        check("再次撤销删除：物体 2 又回来（顺序/选中正确）",
                ev.undoMesh() && sameIds(m, 1, 2, 3) && m.selectedId == 2 && m.byId(2) != null
                        && m.byId(1) == o1 && m.byId(3) == o3);

        // 复制物体 2（当前选中 2）
        SceneObject cur2 = m.byId(2);
        ev.recordUndo("复制物体");
        SceneObject dup = m.duplicateSelected();
        check("复制成功：副本 id=4、名字=胶囊-副本、位置 +1、自动选中",
                dup != null && dup.id == 4 && "胶囊-副本".equals(dup.name) && m.selectedId == 4
                        && near(dup.position.x, cur2.position.x + 1f) && near(dup.position.z, cur2.position.z + 1f)
                        && ev.undoCount() >= 1 && "复制物体".equals(ev.undoLabels()[0]));
        check("副本骨架深拷贝（与源不同引用）、绑定有效、蒙皮已算",
                dup.rig != null && dup.rig != cur2.rig && bindingsValid(dup.rig, dup.mesh.vertexCount())
                        && dup.skinnedMesh != null && dup.skinnedMesh.vertexCount() == dup.mesh.vertexCount());
        int nextAfterDup = m.nextId();
        check("撤销复制：副本移除、选中回 2、nextId 还原、源/其它物体引用保持",
                ev.undoMesh() && sameIds(m, 1, 2, 3) && m.byId(4) == null && m.selectedId == 2
                        && m.nextId() == 4 && m.byId(1) == o1 && m.byId(2) == cur2
                        && cur2.rig == cur2.rig && cur2.mesh == mesh2);
        SceneObject redone = null;
        check("重做复制：副本按 id=4 加回、选中 4、nextId 回原值",
                ev.redoMesh() && sameIds(m, 1, 2, 3, 4) && m.selectedId == 4 && m.nextId() == nextAfterDup
                        && (redone = m.byId(4)) != null && "胶囊-副本".equals(redone.name)
                        && near(redone.position.x, cur2.position.x + 1f) && redone.mesh == mesh2);
        check("重做复制：副本骨架/蒙皮可用（再次绑定有效）",
                redone != null && redone.rig != null && bindingsValid(redone.rig, redone.mesh.vertexCount())
                        && redone.skinnedMesh != null && redone.skinnedMesh.vertexCount() == redone.mesh.vertexCount());
        check("重做复制后原物体引用仍保持", m.byId(1) == o1 && m.byId(2) == cur2 && m.byId(3) == o3);
    }

    /* ============================================================ 5) 网格撤销兼容（对齐 RigEditTest） */

    static void testMeshUndoCompatible() {
        SceneModel m = makeRiggedModel();
        SceneObject o = m.byId(1);
        MeshData oldMesh = o.mesh;
        int oldVc = oldMesh.vertexCount();
        newView(m);

        // RigEditTest 同款调用：反射 pushUndo(SceneObject, String) → 换网格 → undoMesh/redoMesh
        callVoid("pushUndo", new Class<?>[] { SceneObject.class, String.class }, o, "测试");
        MeshData other = PrimitiveData.capsule(0.30f, 2.0f, 14);
        o.mesh = other;
        o.meshVersion++;
        int newVc = other.vertexCount();
        check("测试前提：新旧网格顶点数不同", newVc != oldVc);
        check("pushUndo 后：undoCount=1、标签=测试、canUndo", ev.undoCount() == 1
                && "测试".equals(ev.undoLabels()[0]) && ev.canUndo());
        check("undoMesh 成功", ev.undoMesh());
        check("undoMesh 后：网格回旧拓扑 + 自动重绑 + 刷新蒙皮 + 对象引用 o 仍有效 + selectedId=1",
                o.mesh == oldMesh && o.mesh.vertexCount() == oldVc && bindingsValid(o.rig, oldVc)
                        && o.skinnedMesh != null && o.skinnedMesh.vertexCount() == oldVc
                        && m.byId(1) == o && m.selectedId == 1 && ev.editState.objectId == 1);
        check("undo 后：撤销栈空、redo 栈 1 步、标签沿用「测试」",
                ev.undoCount() == 0 && ev.redoCount() == 1 && ev.undoLabels().length == 0
                        && ev.canRedo() && !ev.canUndo());
        check("redoMesh 成功：回新拓扑 + 重绑 + 刷新蒙皮 + 引用保持 + 标签沿用",
                ev.redoMesh() && o.mesh == other && o.mesh.vertexCount() == newVc
                        && bindingsValid(o.rig, newVc) && o.skinnedMesh != null
                        && o.skinnedMesh.vertexCount() == newVc && m.byId(1) == o
                        && ev.undoCount() == 1 && "测试".equals(ev.undoLabels()[0]));

        // pushUndo 旧守卫：未转成可编辑网格的物体不压栈
        SceneModel m2 = makeScene();
        newView(m2);
        SceneObject prim = new SceneObject(9, "原始", SceneObject.TYPE_CUBE);
        callVoid("pushUndo", new Class<?>[] { SceneObject.class, String.class }, prim, "不应入栈");
        check("pushUndo 对 mesh==null 的物体保持旧守卫：不压栈",
                ev.undoCount() == 0 && !ev.canUndo() && ev.undoLabels().length == 0);
        callVoid("pushUndo", new Class<?>[] { SceneObject.class, String.class }, null, "不应入栈");
        check("pushUndo(null 物体) 不压栈", ev.undoCount() == 0);

        // null 标签兜底
        SceneModel m3 = makeRiggedModel();
        SceneObject o3 = m3.byId(1);
        newView(m3);
        callVoid("pushUndo", new Class<?>[] { SceneObject.class, String.class }, o3, null);
        o3.mesh = PrimitiveData.capsule(0.30f, 2.0f, 14);
        o3.meshVersion++;
        check("pushUndo(null 标签) → 「编辑」，可撤销回原网格",
                ev.undoCount() == 1 && "编辑".equals(ev.undoLabels()[0])
                        && ev.undoMesh() && o3.mesh != null && bindingsValid(o3.rig, o3.mesh.vertexCount()));
    }

    /* ============================================================ 6) 公开网格编辑入口（细分） */

    static void testSubdivideEntry() {
        SceneModel m = makeRiggedModel();
        SceneObject o = m.byId(1);
        MeshData before = o.mesh;
        int beforeVc = before.vertexCount();
        newView(m);

        check("subdivideSelected 成功", ev.subdivideSelected());
        MeshData after = o.mesh;
        check("细分后：网格换了、顶点数变多、标签=细分、权重按新网格重绑、蒙皮刷新",
                after != before && after != null && after.vertexCount() > beforeVc
                        && "细分".equals(ev.undoLabels()[0]) && ev.undoCount() == 1
                        && bindingsValid(o.rig, after.vertexCount()) && o.skinnedMesh != null
                        && o.skinnedMesh.vertexCount() == after.vertexCount());
        check("撤销细分：回原网格引用、按原拓扑重绑、skinnedMesh 顶点数一致、对象引用保持",
                ev.undoMesh() && o.mesh == before && o.mesh.vertexCount() == beforeVc
                        && bindingsValid(o.rig, beforeVc) && o.skinnedMesh != null
                        && o.skinnedMesh.vertexCount() == beforeVc && m.byId(1) == o
                        && m.selectedId == 1);
        check("重做细分：回细分网格、重新绑定、蒙皮刷新",
                ev.redoMesh() && o.mesh == after && bindingsValid(o.rig, after.vertexCount())
                        && o.skinnedMesh != null && o.skinnedMesh.vertexCount() == after.vertexCount()
                        && m.byId(1) == o);
    }

    /* ============================================================ 7) 拖动落位：连续拖动只记一步 */

    static void testDragRecordingOnce() {
        SceneModel m = makeScene();
        SceneObject o1 = m.byId(1);
        newView(m);
        ev.requestSelect(1);

        Class<?>[] sig = new Class<?>[] { SceneObject.class, Vec3.class };
        check("首次拖动：位置改变、记 1 步「移动」",
                callBool("applyObjectDragMove", sig, o1, new Vec3(2f, 0.5f, 2f))
                        && near(o1.position.x, 2f) && ev.undoCount() == 1
                        && "移动".equals(ev.undoLabels()[0]));
        call("applyObjectDragMove", sig, o1, new Vec3(3f, 0.5f, 2f));
        call("applyObjectDragMove", sig, o1, new Vec3(4f, 0.5f, 2f));
        check("连续移动：仍只有 1 步撤销、位置到 4", ev.undoCount() == 1 && near(o1.position.x, 4f));
        check("同值移动返回 false 且不再记步",
                !callBool("applyObjectDragMove", sig, o1, new Vec3(4f, 0.5f, 2f)) && ev.undoCount() == 1);
        check("撤销移动：回拖动前位置、引用/选中保持",
                ev.undoMesh() && near(o1.position.x, 1f) && near(o1.position.y, 0.5f)
                        && near(o1.position.z, 2f) && m.byId(1) == o1 && m.selectedId == 1);
        check("重做移动：回松手位置", ev.redoMesh() && near(o1.position.x, 4f));

        // 新一次拖动（ACTION_DOWN 会把标志复位）：再记一步
        putBool("objectDragRecorded", false);
        call("applyObjectDragMove", sig, o1, new Vec3(5f, 0.5f, 2f));
        check("下一次拖动（复位标志）：再记一步「移动」、位置到 5",
                ev.undoCount() == 2 && "移动".equals(ev.undoLabels()[0]) && near(o1.position.x, 5f));
        check("撤销两步依次回到 4 → 1",
                ev.undoMesh() && near(o1.position.x, 4f) && ev.undoMesh() && near(o1.position.x, 1f));

        // 动画模式：只改显示姿态，不记场景撤销（避免把预览姿态写进撤销栈）
        putBool("animMode", true);
        putBool("objectDragRecorded", false);
        int undoBefore = ev.undoCount();
        call("applyObjectDragMove", sig, o1, new Vec3(9f, 0.5f, 2f));
        check("动画模式下拖动：位置照常改、但不记场景撤销",
                near(o1.position.x, 9f) && ev.undoCount() == undoBefore);
        putBool("animMode", false);
    }

    /* ============================================================ 8) 选中项 + 骨架/蒙皮刷新 */

    static void testSelectedIdAndRigRefresh() {
        SceneModel m = makeRiggedModel();
        SceneObject o = m.byId(1);
        SceneObject plain = m.byId(2);
        o.rig.bones.get(0).poseRot = new Vec3(0f, 0f, 20f);
        newView(m);
        callVoid("refreshRig", new Class<?>[] { SceneObject.class }, o);
        MeshData expected = o.rig.deform(o.mesh);
        int pv0 = o.rigPoseVersion;
        int pvPlain0 = plain.rigPoseVersion;
        check("准备：有骨架蒙皮已刷新、无骨架版本 0",
                o.skinnedMesh != null && maxDiff(o.skinnedMesh.pos, expected.pos) < 1e-4f
                        && plain.skinnedMesh == null && plain.rigPoseVersion == pvPlain0);

        ev.recordUndo("颜色");
        o.color = new Vec3(1f, 1f, 1f);
        check("撤销属性后：蒙皮按当前骨架姿态重算（poseRot 保留、skinnedMesh=deform、版本递增）",
                ev.undoMesh() && o.rig != null && near(o.rig.bones.get(0).poseRot.z, 20f)
                        && o.skinnedMesh != null && maxDiff(o.skinnedMesh.pos, expected.pos) < 1e-4f
                        && o.rigPoseVersion > pv0 && bindingsValid(o.rig, o.mesh.vertexCount())
                        && m.byId(1) == o && m.selectedId == 1);
        check("无骨架物体零副作用：skinnedMesh 仍 null、rigPoseVersion 不变",
                plain.skinnedMesh == null && plain.rigPoseVersion == pvPlain0);
        int pv1 = o.rigPoseVersion;
        check("重做属性也刷新蒙皮（版本再递增）",
                ev.redoMesh() && o.skinnedMesh != null && maxDiff(o.skinnedMesh.pos, expected.pos) < 1e-4f
                        && o.rigPoseVersion > pv1);

        // 选中项：快照选中 1；改选 2 并改 2 的颜色后撤销 → 回选中 1 且颜色恢复；redo → 回选中 2 且新颜色
        ev.requestSelect(1);
        ev.recordUndo("颜色");
        ev.requestSelect(2);
        plain.color = new Vec3(0.3f, 0.4f, 0.5f);
        check("撤销：selectedId 回 1、plain 颜色恢复、o 引用保持",
                ev.undoMesh() && m.selectedId == 1 && ev.editState.objectId == 1
                        && near(plain.color.x, 0.847f) && m.byId(1) == o && m.byId(2) == plain
                        && ev.selectedBoneIndex() == 0);
        check("重做：selectedId 回 2、plain 颜色回新值",
                ev.redoMesh() && m.selectedId == 2 && ev.editState.objectId == 2
                        && near(plain.color.x, 0.3f) && near(plain.color.y, 0.4f) && near(plain.color.z, 0.5f));

        // 网格拓扑变化 + 撤销/重做：autoBind + 蒙皮刷新
        ev.requestSelect(1);
        MeshData oldMesh = o.mesh;
        int oldVc = oldMesh.vertexCount();
        MeshData other = PrimitiveData.capsule(0.30f, 2.0f, 14);
        int newVc = other.vertexCount();
        ev.recordUndo("网格");
        o.mesh = other;
        o.meshVersion++;
        callVoid("afterMeshTopologyChanged", new Class<?>[] { SceneObject.class }, o);
        int pvBeforeUndo = o.rigPoseVersion;
        check("撤销网格拓扑变化：回旧网格、autoBind 旧拓扑、skinnedMesh 刷新、版本递增、引用保持",
                ev.undoMesh() && o.mesh == oldMesh && o.mesh.vertexCount() == oldVc
                        && bindingsValid(o.rig, oldVc) && o.skinnedMesh != null
                        && o.skinnedMesh.vertexCount() == oldVc && o.rigPoseVersion > pvBeforeUndo
                        && m.byId(1) == o && m.selectedId == 1);
        check("重做网格拓扑变化：回新网格、autoBind 新拓扑、skinnedMesh 顶点数一致",
                ev.redoMesh() && o.mesh == other && o.mesh.vertexCount() == newVc
                        && bindingsValid(o.rig, newVc) && o.skinnedMesh != null
                        && o.skinnedMesh.vertexCount() == newVc && m.byId(1) == o);
    }

    /* ============================================================ 9) 40 步上限 / redo 栈 */

    static void testLimitAndRedoClearing() {
        SceneModel m = makeScene();
        SceneObject o1 = m.byId(1);
        newView(m);
        for (int i = 0; i < 45; i++) {
            ev.recordUndo("步" + i);
            o1.position = new Vec3(i, 0f, 0f);
        }
        check("上限 40：undoCount=40、最旧 5 步被丢弃、最新标签在前",
                ev.undoCount() == 40 && "步44".equals(ev.undoLabels()[0])
                        && "步5".equals(ev.undoLabels()[39]) && ev.undoLabels().length == 40);
        boolean undoOk = true;
        for (int i = 0; i < 40; i++) undoOk = undoOk && ev.undoMesh();
        check("连续 40 次撤销都成功；停在第 5 步之前（x=4）；不可再撤销、可重做 40",
                undoOk && near(o1.position.x, 4f) && !ev.canUndo() && !ev.undoMesh()
                        && ev.redoCount() == 40 && ev.canRedo());
        boolean redoOk = true;
        for (int i = 0; i < 40; i++) redoOk = redoOk && ev.redoMesh();
        check("连续 40 次重做都成功；回到 x=44；不可再重做、可撤销 40",
                redoOk && near(o1.position.x, 44f) && !ev.canRedo() && !ev.redoMesh()
                        && ev.undoCount() == 40);
        check("撤销 2 步：x=42、redo 栈 2 步", ev.undoMesh() && ev.undoMesh()
                && near(o1.position.x, 42f) && ev.redoCount() == 2);
        ev.recordUndo("新改动");
        o1.position = new Vec3(100f, 0f, 0f);
        check("新改动清空重做栈、标签在前（撤销 2 步后 38 + 1 = 39 步）", ev.redoCount() == 0 && !ev.canRedo()
                && ev.undoCount() == 39 && "新改动".equals(ev.undoLabels()[0]));
        check("撤销新改动回到 x=42，且可重做 1 步", ev.undoMesh() && near(o1.position.x, 42f) && ev.redoCount() == 1);
    }

    /* ============================================================ 10) 职责边界 */

    static void testScopeBoundaries() {
        // 场景撤销不回退动画轨道/骨架姿态/骨架引用
        SceneModel m = makeScene();
        SceneObject a = m.byId(1);
        SceneObject b = m.byId(2);
        a.anim = new AnimTrack();
        a.anim.putKey(1f, new Vec3(1f, 1f, 1f), Vec3.zero(), Vec3.one(), AnimTrack.EASE_LINEAR);
        b.rig.bones.get(0).poseRot = new Vec3(3f, 4f, 5f);
        newView(m);
        Skeleton rigRef = b.rig;
        ev.recordUndo("颜色");
        a.anim.putKey(2f, new Vec3(2f, 2f, 2f), Vec3.zero(), Vec3.one(), AnimTrack.EASE_LINEAR);
        b.rig.bones.get(0).poseRot = new Vec3(9f, 9f, 9f);
        a.color = new Vec3(1f, 1f, 1f);
        check("场景撤销只恢复外观/几何：动画轨道、骨架姿态、骨架引用保留（归 AnimHistory/骨架操作管）",
                ev.undoMesh() && near(a.color.x, 0.1f) && a.anim != null && a.anim.keys.size() == 2
                        && near(b.rig.bones.get(0).poseRot.x, 9f) && b.rig == rigRef
                        && m.byId(1) == a && m.byId(2) == b);

        // 转可编辑网格（ensureEditable 不进撤销栈）后撤销更早的移动：不把物体降回内置原语
        SceneModel m3 = new SceneModel();
        SceneObject cube = new SceneObject(1, "方块", SceneObject.TYPE_CUBE);
        cube.position = new Vec3(0f, 0.6f, 0f);
        m3.objects.add(cube);
        m3.selectedId = 1;
        m3.setNextId(2);
        newView(m3);
        ev.recordUndo("移动");
        MeshData converted = PrimitiveData.capsule(0.26f, 1.7f, 10);
        cube.mesh = converted;
        cube.meshVersion = 1;
        cube.type = SceneObject.TYPE_CUSTOM;
        cube.position = new Vec3(3f, 0.6f, 0f);
        check("转可编辑网格后撤销更早的移动：保留当前 mesh/type（不降回内置原语）、位置回退",
                ev.undoMesh() && cube.mesh == converted && cube.type == SceneObject.TYPE_CUSTOM
                        && near(cube.position.x, 0f) && m3.byId(1) == cube);
        check("重做：位置回 3、mesh/type 保持", ev.redoMesh() && near(cube.position.x, 3f)
                && cube.mesh == converted && cube.type == SceneObject.TYPE_CUSTOM);
    }

    /* ============================================================ 11) 动画模式：快照抓基础姿态 */

    static void testAnimModeBasePose() {
        // 1) 动画模式里改色：撤销不把显示姿态写成基础姿态，退出动画仍回基础姿态
        SceneModel m = makeScene();
        SceneObject o1 = m.byId(1);
        newView(m, false);
        check("进入动画模式", ev.enterAnimMode() && ev.inAnimMode());
        float[] base1 = ev.animBaseOf(1);
        check("基础姿态已记录：物体 1 = (1,0.5,2)", base1 != null && near(base1[0], 1f)
                && near(base1[1], 0.5f) && near(base1[2], 2f));
        o1.position = new Vec3(6f, 0.5f, 2f); // 模拟动画模式里的拖动/预览显示姿态
        ev.recordUndo("颜色");
        o1.color = new Vec3(0.9f, 0.9f, 0.9f);
        check("动画模式改色后撤销：颜色恢复、基础姿态仍 (1,0.5,2)、显示姿态跟基础姿态（无动画轨）",
                ev.undoMesh() && near(o1.color.x, 0.1f) && near(o1.position.x, 1f)
                        && ev.animBaseOf(1) != null && near(ev.animBaseOf(1)[0], 1f));
        check("动画模式重做改色：颜色回新值、基础姿态不被写成显示姿态",
                ev.redoMesh() && near(o1.color.x, 0.9f) && near(ev.animBaseOf(1)[0], 1f)
                        && near(o1.position.x, 1f));
        ev.exitAnimMode();
        check("退出动画：物体 1 回基础姿态 (1,0.5,2)", near(o1.position.x, 1f) && near(o1.position.z, 2f));

        // 2) 动画外移动 → 进动画 → 撤销：基础姿态跟着回退，退出动画后位置正确
        ev.recordUndo("移动");
        o1.position = new Vec3(2f, 0.5f, 2f);
        check("动画外移动：位置 2、可撤销", near(o1.position.x, 2f) && ev.canUndo());
        check("再次进入动画模式：基础姿态 = 2", ev.enterAnimMode() && near(ev.animBaseOf(1)[0], 2f)
                && near(o1.position.x, 2f));
        check("动画模式里撤销那步移动：基础姿态回 1、显示跟基础姿态走",
                ev.undoMesh() && near(ev.animBaseOf(1)[0], 1f) && near(o1.position.x, 1f));
        ev.exitAnimMode();
        check("退出动画：物体 1 位置 = 撤销后的基础姿态 1", near(o1.position.x, 1f));

        // 3) 有动画轨的物体：动画模式里撤销颜色不动显示姿态/基础姿态
        SceneModel m2 = makeScene();
        SceneObject a = m2.byId(1);
        SceneObject b = m2.byId(2);
        b.anim = new AnimTrack();
        b.anim.putKey(0f, new Vec3(0f, 0f, 0f), Vec3.zero(), Vec3.one(), AnimTrack.EASE_LINEAR);
        b.anim.putKey(2f, new Vec3(4f, 0f, 0f), Vec3.zero(), Vec3.one(), AnimTrack.EASE_LINEAR);
        newView(m2, false);
        ev.enterAnimMode();
        ev.setAnimTime(2f);
        check("动画 t=2：物体 2 显示在采样位置 (4,0,0)，基础姿态仍是 (-2,1,0)",
                near(b.position.x, 4f) && ev.animBaseOf(2) != null && near(ev.animBaseOf(2)[0], -2f));
        ev.recordUndo("颜色");
        b.color = new Vec3(0.9f, 0.9f, 0.9f);
        check("动画模式撤销颜色：颜色恢复、显示姿态仍为采样 (4,0,0)、基础姿态不变 (-2)",
                ev.undoMesh() && near(b.color.x, 0.847f) && near(b.position.x, 4f)
                        && near(ev.animBaseOf(2)[0], -2f));
        check("动画模式下场景撤销不影响物体 1 的显示/基础姿态", near(a.position.x, 1f) && near(ev.animBaseOf(1)[0], 1f));
        ev.exitAnimMode();
        check("退出动画：物体 2 回基础姿态 (-2,1,0)", near(b.position.x, -2f) && near(b.position.y, 1f));
    }

    /* ============================================================ 12) onSceneReplaced 清栈 */

    static void testOnSceneReplaced() {
        SceneModel m = makeScene();
        SceneObject o1 = m.byId(1);
        newView(m);
        ev.recordUndo("a");
        o1.color = new Vec3(1f, 0f, 0f);
        ev.recordUndo("b");
        o1.color = new Vec3(0f, 1f, 0f);
        ev.undoMesh();
        check("onSceneReplaced 前：可撤销、可重做、标签 1 步",
                ev.canUndo() && ev.canRedo() && ev.undoCount() == 1 && ev.redoCount() == 1
                        && "a".equals(ev.undoLabels()[0]));
        ev.onSceneReplaced();
        check("onSceneReplaced 后：撤销/重做栈清空、不可撤销/重做",
                !ev.canUndo() && !ev.canRedo() && ev.undoCount() == 0 && ev.redoCount() == 0
                        && ev.undoLabels().length == 0 && !ev.undoMesh() && !ev.redoMesh());
    }
}
