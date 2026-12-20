import cn.cyps.xyz3d.editor.AnimHistory;
import cn.cyps.xyz3d.editor.AnimTrack;
import cn.cyps.xyz3d.editor.BoneTrack;
import cn.cyps.xyz3d.editor.CameraTrack;
import cn.cyps.xyz3d.editor.EditMesh;
import cn.cyps.xyz3d.editor.EditState;
import cn.cyps.xyz3d.editor.EditorView;
import cn.cyps.xyz3d.editor.PrimitiveData;
import cn.cyps.xyz3d.editor.RigAnim;
import cn.cyps.xyz3d.editor.RigExamples;
import cn.cyps.xyz3d.editor.SceneModel;
import cn.cyps.xyz3d.editor.SceneObject;
import cn.cyps.xyz3d.editor.Skeleton;
import cn.cyps.xyz3d.engine.Camera;
import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;
import cn.cyps.xyz3d.ui.Strings;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Locale;

import sun.misc.Unsafe;

/**
 * EditorView 骨骼轨道 / 三轨道分发 / 骨架绑定的轻量 JVM 测试（v0.14，W6）。
 *
 * 为什么用反射探针：EditorView 继承 GLSurfaceView，正常构造要 Android Context + GL 线程；
 * 这里用 Unsafe 跳过构造函数实例化，并反射挂一个"未启动的 GLThread"让 requestRender() 只做 notifyAll，
 * 不走原生/GL，就能在桌面上直接驱动 EditorView 的真实方法（打/删/拖/多选/数值/撤销/绑定/蒙皮刷新/姿态拖动）。
 * 纯数学部分（boneDragPose、四元/位姿采样）直接调公开静态方法。
 *
 * 覆盖：
 *  1) boneDragPose 纯数学；
 *  2) 三轨道切换 / 骨骼选择 / 循环 / 清选择 / 剪贴板独立；
 *  3) 骨骼键：打/覆盖/删/批量删/拖/多选批量拖/边界/复制粘贴/缓动/数值 4 项/撤销重做（含 rigAnim）；
 *  4) applyAnimAt 骨骼采样 + skinnedMesh 刷新 + rigPoseVersion；enter/exit/sceneToJsonForSave/onSceneReplaced 姿态处理；
 *  5) rigSelected / unrigSelected / rebindSelectedRig / 网格拓扑重绑与仅位置刷新 / undoMesh+redoMesh 重绑；
 *  6) 骨骼模式姿态拖动（G_BONE：累计位移、0.4 度/dp、不写撤销不自动打键、拖播放头重采样）；
 *  7) RigExamples 骨架示例端到端（3 骨、骨骼轨道键、t=1 扭动、蒙皮变化）；
 *  8) v0.13 物体/相机回归（数值、多选批量拖、批量删/缓动、撤销、轨道循环）；
 *  9) 新增 Strings key 中英齐全。
 *
 * 运行：java -cp "$OUT:$APP_CLASSES:$ANDROID_JAR" RigEditTest
 */
public final class RigEditTest {

    static Unsafe U;
    static EditorView ev;
    static SceneModel model;
    static int pass = 0;
    static int fail = 0;

    public static void main(String[] args) {
        try {
            Field uf = Unsafe.class.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            U = (Unsafe) uf.get(null);
        } catch (Throwable t) {
            System.out.println("FAIL 无法获取 Unsafe: " + t);
            System.exit(1);
        }
        System.out.println("== XYZ 3D ENGINE · rig-edit 测试（EditorView 骨骼轨道探针） ==");
        String[] groups = {
                "testBoneDragPose", "testTrackModes", "testBoneKeyBasic", "testBoneCopyPasteClipboards",
                "testBoneRemoveAndCycle", "testBoneValues", "testBoneDrag", "testApplyAnimAndSkin",
                "testEnterExitRigPose", "testSaveJson", "testOnSceneReplaced", "testRigExampleEndToEnd",
                "testRigSelected", "testUnrigAndRebind", "testMeshEditHooks", "testBoneGesture",
                "testV013Regressions", "testStrings",
        };
        for (int i = 0; i < groups.length; i++) {
            try {
                Method m = RigEditTest.class.getDeclaredMethod(groups[i]);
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

    /* ============================================================ 反射 / Unsafe 基础设施 */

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

    /** 用 Unsafe 跳过构造函数造一个 EditorView，并挂未启动的 GLThread（requestRender 只做 notifyAll） */
    static void newView(SceneModel m) {
        newView(m, true);
    }

    static void newViewBase(SceneModel m) {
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
        putInt("animTrackMode", EditorView.TRACK_OBJECT);
        putInt("selectedBone", 0);
        putInt("animEasing", AnimTrack.EASE_SMOOTH);
        putInt("gesture", 0);
        putInt("axisIndex", -1);
        putInt("boneDragIndex", -1);
        putFloat("animTime", 0f);
        putFloat("downX", 0f);
        putFloat("downY", 0f);
    }

    /** 反射调用 EditorView 私有方法（返回 Object；异常计入 FAIL） */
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

    static void callVoid(String name, Class<?>[] types, Object... args) {
        call(name, types, args);
    }

    static int histCount() {
        return ((AnimHistory) getObj("animHistory")).undoCount();
    }

    /* ============================================================ 模型 / 断言工具 */

    static SceneModel makeModel() {
        SceneModel m = new SceneModel();
        m.animDuration = 5f;
        m.animFps = 30;
        m.animLoop = true;
        SceneObject a = new SceneObject(1, "Rigged", SceneObject.TYPE_CUSTOM);
        a.mesh = PrimitiveData.capsule(0.26f, 1.7f, 10);
        a.meshVersion = 1;
        SceneObject b = new SceneObject(2, "Plain", SceneObject.TYPE_CUSTOM);
        b.mesh = PrimitiveData.capsule(0.20f, 1.0f, 8);
        b.meshVersion = 1;
        m.objects.add(a);
        m.objects.add(b);
        m.selectedId = 1;
        return m;
    }

    /** 物体 1 带 3 骨骨架 + 初始蒙皮（rest）；物体 2 保持无骨架 */
    static SceneModel makeRiggedModel() {
        SceneModel m = makeModel();
        SceneObject a = m.byId(1);
        a.rig = Skeleton.chain(a.mesh, 3);
        a.rigAnim = null;
        a.skinnedMesh = a.rig.deform(a.mesh);
        a.rigPoseVersion = 1;
        return m;
    }

    static void putBone(SceneObject o, int bi, float t, float rx, float ry, float rz, int ease) {
        if (o.rigAnim == null) o.rigAnim = new RigAnim();
        o.rigAnim.putKey(bi, t, new Vec3(rx, ry, rz), ease);
    }

    static void putObjKey(SceneObject o, float t, float x) {
        if (o.anim == null) o.anim = new AnimTrack();
        o.anim.putKey(t, new Vec3(x, 0f, 0f), new Vec3(0f, 0f, 0f), new Vec3(1f, 1f, 1f), AnimTrack.EASE_SMOOTH);
    }

    static void putObjEase(SceneObject o, float t, int ease) {
        if (o.anim == null) o.anim = new AnimTrack();
        o.anim.putKey(t, new Vec3(t, 0f, 0f), new Vec3(0f, 0f, 0f), new Vec3(1f, 1f, 1f), ease);
    }

    static String r2(float v) {
        float r = Math.round(v * 1000f) / 1000f;
        if (Math.abs(r - Math.round(r)) < 1e-4f) return String.valueOf(Math.round(r));
        String s = String.format(Locale.US, "%.3f", r);
        while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return s;
    }

    static String times(AnimTrack tr) {
        if (tr == null) return "null";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < tr.keys.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(r2(tr.keys.get(i).t));
        }
        return sb.toString();
    }

    static String camTimes(CameraTrack tr) {
        if (tr == null) return "null";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < tr.keys.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(r2(tr.keys.get(i).t));
        }
        return sb.toString();
    }

    static String boneTimes(SceneObject o, int bi) {
        if (o == null || o.rigAnim == null) return "null";
        BoneTrack tr = o.rigAnim.get(bi);
        if (tr == null) return "null";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < tr.keys.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(r2(tr.keys.get(i).t));
        }
        return sb.toString();
    }

    static String sel() {
        float[] s = ev.animSelectedKeyTimes();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(r2(s[i]));
        }
        return sb.toString();
    }

    static void play(float t) {
        ev.setAnimTime(t);
    }

    /** 模拟时间轴一次拖键：从 from 逐步到 tos[i]（done=false），最后 done=true（from == to） */
    static void drag(float from, float[] tos) {
        float prev = from;
        for (int i = 0; i < tos.length; i++) {
            ev.moveAnimKey(prev, tos[i], false);
            prev = tos[i];
        }
        ev.moveAnimKey(prev, prev, true);
    }

    static void toggleAll(float... ts) {
        for (int i = 0; i < ts.length; i++) ev.toggleAnimKeySelection(ts[i]);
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

    static void check(String what, boolean ok) {
        if (ok) {
            pass++;
            System.out.println("  PASS " + what);
        } else {
            fail++;
            System.out.println("  FAIL " + what);
        }
    }

    /* ============================================================ 1) boneDragPose 纯数学 */

    static void testBoneDragPose() {
        float[] r = EditorView.boneDragPose(null, 10f, 5f, 2f);
        check("拖姿态纯数学：null 起始 → {1,2,0}（density=2：x=+5/2*0.4, y=+10/2*0.4）",
                near(r[0], 1f) && near(r[1], 2f) && near(r[2], 0f));
        r = EditorView.boneDragPose(new Vec3(10f, 20f, 30f), 10f, 5f, 2f);
        check("拖姿态：竖拖调 x（+1）、横拖调 y（+2）、z 保持 30",
                near(r[0], 11f) && near(r[1], 22f) && near(r[2], 30f));
        r = EditorView.boneDragPose(new Vec3(0f, 0f, 7f), -10f, -20f, 4f);
        check("拖姿态：负向位移（density=4）→ x=-2、y=-1、z 保持 7",
                near(r[0], -2f) && near(r[1], -1f) && near(r[2], 7f));
        r = EditorView.boneDragPose(new Vec3(0f, 0f, 0f), 10f, 5f, 0f);
        check("拖姿态：density=0 按 1 处理 → {2,4,0}",
                near(r[0], 2f) && near(r[1], 4f) && near(r[2], 0f));
        r = EditorView.boneDragPose(new Vec3(0f, 0f, 0f), 10f, 5f, Float.NaN);
        check("拖姿态：density=NaN 按 1 处理 → {2,4,0}",
                near(r[0], 2f) && near(r[1], 4f) && near(r[2], 0f));
        r = EditorView.boneDragPose(new Vec3(0f, 0f, 0f), 10f, 5f, -3f);
        check("拖姿态：density 负数按 1 处理 → {2,4,0}",
                near(r[0], 2f) && near(r[1], 4f) && near(r[2], 0f));
    }

    /* ============================================================ 2) 三轨道切换 / 骨骼选择 */

    static void testTrackModes() {
        SceneModel m = makeRiggedModel();
        SceneObject o = m.byId(1);
        newView(m);
        check("初始轨道=物体、非相机/骨骼、键数值 10",
                ev.animTrackMode() == EditorView.TRACK_OBJECT && !ev.animTrackIsCamera() && !ev.animTrackIsBone()
                        && ev.animKeyValueCount() == 10);
        check("有骨架物体：selectedBoneCount=3、selectedBoneIndex=0", ev.selectedBoneCount() == 3 && ev.selectedBoneIndex() == 0);

        // 切骨骼轨道：清多选集合、骨骼下标复位 0、键数值 4
        ev.setAnimMultiSelect(true);
        toggleAll(1f, 2f);
        check("切轨道前选择 {1,2}", "1,2".equals(sel()));
        check("setAnimTrackMode(TRACK_BONE) 成功", ev.setAnimTrackMode(EditorView.TRACK_BONE));
        check("切骨骼轨道后：isBone、键数值 4、选择清空、骨骼下标 0",
                ev.animTrackIsBone() && ev.animKeyValueCount() == 4 && "".equals(sel()) && ev.selectedBoneIndex() == 0);

        // 骨骼循环
        toggleAll(1f);
        check("cycleAnimBone → 1（并清多选）", ev.cycleAnimBone() && ev.selectedBoneIndex() == 1 && "".equals(sel()));
        check("cycleAnimBone → 2", ev.cycleAnimBone() && ev.selectedBoneIndex() == 2);
        check("cycleAnimBone → 0（循环回第一根）", ev.cycleAnimBone() && ev.selectedBoneIndex() == 0);

        // 直接选中（夹取）
        ev.setSelectedBoneIndex(99);
        check("setSelectedBoneIndex(99) 夹到 2", ev.selectedBoneIndex() == 2);
        ev.setSelectedBoneIndex(-5);
        check("setSelectedBoneIndex(-5) 夹到 0", ev.selectedBoneIndex() == 0);
        ev.setSelectedBoneIndex(1);
        check("setSelectedBoneIndex(1) → 1", ev.selectedBoneIndex() == 1);
        ev.setSelectedBoneIndex(1);
        check("重复选同一根不变", ev.selectedBoneIndex() == 1);

        // 非法模式
        check("setAnimTrackMode(99) 返回 false 且不改", !ev.setAnimTrackMode(99) && ev.animTrackMode() == EditorView.TRACK_BONE);

        // 旧签名兼容
        ev.setAnimTrackCamera(true);
        check("setAnimTrackCamera(true) → 相机、isCamera、骨骼下标复位", ev.animTrackMode() == EditorView.TRACK_CAMERA && ev.animTrackIsCamera() && ev.selectedBoneIndex() == 0);
        ev.setAnimTrackCamera(false);
        check("setAnimTrackCamera(false) → 物体", ev.animTrackMode() == EditorView.TRACK_OBJECT && !ev.animTrackIsCamera());
        ev.setAnimTrackMode(EditorView.TRACK_BONE);
        ev.setSelectedBoneIndex(2);
        ev.setAnimTrackCamera(false);
        check("骨骼轨道下 setAnimTrackCamera(false) → 物体（清骨骼下标）", ev.animTrackMode() == EditorView.TRACK_OBJECT && getInt("selectedBone") == 0);

        // 循环：物体→相机→骨骼→物体
        ev.setAnimTrackMode(EditorView.TRACK_OBJECT);
        ev.cycleAnimTrack();
        check("cycleAnimTrack：物体 → 相机", ev.animTrackMode() == EditorView.TRACK_CAMERA);
        ev.cycleAnimTrack();
        check("cycleAnimTrack：相机 → 骨骼（有骨架）", ev.animTrackMode() == EditorView.TRACK_BONE && ev.animTrackIsBone());
        ev.cycleAnimTrack();
        check("cycleAnimTrack：骨骼 → 物体", ev.animTrackMode() == EditorView.TRACK_OBJECT);

        // 切到无骨架物体：自动落回物体轨道；再切骨骼失败
        ev.setAnimTrackMode(EditorView.TRACK_BONE);
        ev.requestSelect(2);
        check("骨骼轨道下切到无骨架物体：自动回物体轨道、骨骼下标 0、selectedBoneCount=0、index=-1",
                ev.animTrackMode() == EditorView.TRACK_OBJECT && getInt("selectedBone") == 0
                        && ev.selectedBoneCount() == 0 && ev.selectedBoneIndex() == -1);
        check("无骨架物体：setAnimTrackMode(TRACK_BONE) 返回 false 且不改", !ev.setAnimTrackMode(EditorView.TRACK_BONE) && ev.animTrackMode() == EditorView.TRACK_OBJECT);
        check("无骨架物体：cycleAnimBone 返回 false", !ev.cycleAnimBone());
        // 相机轨道下无骨架物体：跳过骨骼直接回物体
        ev.setAnimTrackCamera(true);
        ev.cycleAnimTrack();
        check("无骨架物体：cycleAnimTrack 相机 → 物体（跳过骨骼）", ev.animTrackMode() == EditorView.TRACK_OBJECT);

        // 切回有骨架物体：可再进骨骼轨道
        ev.requestSelect(1);
        check("切回有骨架物体：可切骨骼轨道", ev.setAnimTrackMode(EditorView.TRACK_BONE) && ev.selectedBoneCount() == 3);

        // 有 rig 但 mesh 为 null（防御）：不允许骨骼轨道
        o.mesh = null;
        ev.setAnimTrackMode(EditorView.TRACK_OBJECT);
        check("rig 非空但 mesh=null：不允许切骨骼轨道", !ev.setAnimTrackMode(EditorView.TRACK_BONE) && ev.animTrackMode() == EditorView.TRACK_OBJECT);
    }

    /* ============================================================ 3) 骨骼键基础：打/覆盖/读/撤销 */

    static void testBoneKeyBasic() {
        SceneModel m = makeRiggedModel();
        SceneObject o = m.byId(1);
        newView(m);
        ev.setAnimTrackMode(EditorView.TRACK_BONE);
        play(1f);
        o.rig.bones.get(0).poseRot = new Vec3(10f, 20f, 30f);
        check("骨骼打键成功并记一次撤销", ev.addAnimKey() && o.rigAnim != null && o.rigAnim.get(0) != null
                && o.rigAnim.get(0).size() == 1 && histCount() == 1);
        BoneTrack.Key k = o.rigAnim.get(0).keys.get(0);
        check("键 t=1、rot=(10,20,30)、ease=SMOOTH", near(k.t, 1f) && near(k.rot.x, 10f) && near(k.rot.y, 20f) && near(k.rot.z, 30f)
                && k.ease == AnimTrack.EASE_SMOOTH);
        check("animKeyTimes={1}、数值个数 4", "1".equals(boneTimes(o, 0)) && ev.animKeyValueCount() == 4);
        float[] v = ev.animKeyValuesAtPlayhead();
        check("骨骼键数值读取 {t,rx,ry,rz} 正确",
                v != null && v.length == 4 && near(v[0], 1f) && near(v[1], 10f) && near(v[2], 20f) && near(v[3], 30f));

        // 同刻覆盖
        o.rig.bones.get(0).poseRot = new Vec3(1f, 2f, 3f);
        check("同刻再打键覆盖成功并记撤销", ev.addAnimKey() && histCount() == 2 && o.rigAnim.get(0).size() == 1);
        check("覆盖后 rot=(1,2,3)", near(o.rigAnim.get(0).keys.get(0).rot.x, 1f) && near(o.rigAnim.get(0).keys.get(0).rot.z, 3f));
        check("撤销覆盖：恢复 (10,20,30) 且姿态被重采样",
                ev.undoAnim() && near(o.rigAnim.get(0).keys.get(0).rot.x, 10f)
                        && near(o.rig.bones.get(0).poseRot.x, 10f) && near(o.rig.bones.get(0).poseRot.z, 30f));
        check("重做覆盖：恢复 (1,2,3) 且姿态被重采样",
                ev.redoAnim() && near(o.rigAnim.get(0).keys.get(0).rot.x, 1f) && near(o.rig.bones.get(0).poseRot.x, 1f));

        // 另一根骨骼独立
        ev.setSelectedBoneIndex(1);
        check("切到骨 2：键时间为空、数值个数仍 4", ev.animKeyTimes().length == 0 && ev.animKeyValueCount() == 4 && ev.selectedBoneIndex() == 1);
        o.rig.bones.get(1).poseRot = new Vec3(7f, 8f, 9f);
        play(2f);
        check("骨 2 打键成功（t=2）", ev.addAnimKey() && o.rigAnim.get(1) != null && o.rigAnim.get(1).size() == 1 && "2".equals(boneTimes(o, 1)));
        check("骨 1 轨道不受影响（仍 {1}）", "1".equals(boneTimes(o, 0)));
        ev.setSelectedBoneIndex(0);
        check("切回骨 1：键时间 {1}", "1".equals(boneTimes(o, 0)) && ev.animKeyTimes().length == 1);

        // 无骨架：切骨骼轨道失败；强制骨骼轨道时打键/删键/数值均应安全失败
        newView(makeModel());
        check("无骨架：切骨骼轨道失败且不改轨道", !ev.setAnimTrackMode(EditorView.TRACK_BONE)
                && ev.animTrackMode() == EditorView.TRACK_OBJECT);
        putInt("animTrackMode", EditorView.TRACK_BONE);
        check("无骨架（强制骨骼轨道）：打键/删键/复制/粘贴/循环缓动/写数值全部失败不崩",
                !ev.addAnimKey() && !ev.removeAnimKey() && !ev.copyAnimKeyAtPlayhead()
                        && !ev.pasteAnimKeyAtPlayhead() && !ev.cycleKeyEasingAtPlayhead()
                        && !ev.setAnimKeyValuesAtPlayhead(new float[] { 1f, 1f, 2f, 3f })
                        && ev.animKeyTimes().length == 0 && ev.animKeyValuesAtPlayhead() == null
                        && ev.animKeyValueCount() == 4 && !ev.hasClipboardKey());
        putInt("animTrackMode", EditorView.TRACK_OBJECT);
    }

    /* ============================================================ 4) 复制粘贴 + 三份剪贴板独立 */

    static void testBoneCopyPasteClipboards() {
        SceneModel m = makeRiggedModel();
        SceneObject o = m.byId(1);
        putBone(o, 0, 1f, 10f, 20f, 30f, AnimTrack.EASE_STEP);
        o.anim = new AnimTrack();
        o.anim.putKey(2f, new Vec3(1f, 2f, 3f), new Vec3(4f, 5f, 6f), new Vec3(7f, 8f, 9f), AnimTrack.EASE_LINEAR);
        m.cameraAnim = new CameraTrack();
        m.cameraAnim.putKey(1f, 0.7f, 0.4f, 10f, new Vec3(0f, 0.6f, 0f), AnimTrack.EASE_SMOOTH);
        newView(m);

        ev.setAnimTrackMode(EditorView.TRACK_BONE);
        play(1f);
        check("骨键复制成功且不记撤销", ev.copyAnimKeyAtPlayhead() && histCount() == 0 && ev.hasClipboardKey());
        ev.setAnimTrackMode(EditorView.TRACK_OBJECT);
        play(2f);
        check("物体轨道剪贴板独立：未复制过 → 无剪贴板、粘贴失败", !ev.hasClipboardKey() && !ev.pasteAnimKeyAtPlayhead());
        check("物体复制成功", ev.copyAnimKeyAtPlayhead() && ev.hasClipboardKey());
        ev.setAnimTrackMode(EditorView.TRACK_CAMERA);
        play(1f);
        check("相机轨道剪贴板独立：未复制过", !ev.hasClipboardKey());
        check("相机复制成功", ev.copyAnimKeyAtPlayhead() && ev.hasClipboardKey());

        // 回骨骼：骨键剪贴板仍在 → 粘到 4s
        ev.setAnimTrackMode(EditorView.TRACK_BONE);
        play(4f);
        check("切回骨骼轨道：骨键剪贴板仍在、粘贴成功", ev.hasClipboardKey() && ev.pasteAnimKeyAtPlayhead());
        check("粘贴骨键到 4s：骨轨 {1,4}", "1,4".equals(boneTimes(o, 0)));
        BoneTrack.Key pk = o.rigAnim.get(0).keys.get(1);
        check("粘贴的骨键 rot=(10,20,30)、ease=STEP", near(pk.rot.x, 10f) && near(pk.rot.y, 20f) && near(pk.rot.z, 30f)
                && pk.ease == AnimTrack.EASE_STEP);
        check("粘贴骨键记一次撤销", histCount() == 1);

        // 物体剪贴板未被骨键覆盖
        ev.setAnimTrackMode(EditorView.TRACK_OBJECT);
        play(4f);
        check("物体剪贴板仍在：粘贴物体键到 4s", ev.hasClipboardKey() && ev.pasteAnimKeyAtPlayhead() && "2,4".equals(times(o.anim)));
        check("物体粘贴记撤销（共 2）", histCount() == 2);
        ev.setAnimTrackMode(EditorView.TRACK_CAMERA);
        play(4f);
        check("相机剪贴板仍在：粘贴相机键到 4s", ev.hasClipboardKey() && ev.pasteAnimKeyAtPlayhead() && "1,4".equals(camTimes(m.cameraAnim)));
        check("相机粘贴记撤销（共 3）", histCount() == 3);
        check("撤销相机粘贴 → 相机轨回 {1}", ev.undoAnim() && "1".equals(camTimes(m.cameraAnim)));
        check("撤销物体粘贴 → 物体轨回 {2}", ev.undoAnim() && "2".equals(times(o.anim)));
        check("撤销骨骼粘贴 → 骨轨回 {1}", ev.undoAnim() && "1".equals(boneTimes(o, 0)));
    }

    /* ============================================================ 5) 骨骼批量删 / 单键删 / 缓动 */

    static void testBoneRemoveAndCycle() {
        // 单键删 + 撤销
        SceneModel m = makeRiggedModel();
        SceneObject o = m.byId(1);
        putBone(o, 0, 1f, 1f, 2f, 3f, AnimTrack.EASE_SMOOTH);
        putBone(o, 0, 2f, 4f, 5f, 6f, AnimTrack.EASE_LINEAR);
        newView(m);
        ev.setAnimTrackMode(EditorView.TRACK_BONE);
        play(1f);
        check("骨骼单键删除成功并记撤销", ev.removeAnimKey() && "2".equals(boneTimes(o, 0)) && histCount() == 1);
        check("骨骼单键删除撤销恢复 {1,2}", ev.undoAnim() && "1,2".equals(boneTimes(o, 0)));
        play(4f);
        check("播放头无骨骼键：删键返回 false 不记撤销", !ev.removeAnimKey() && histCount() == 0);

        // 删掉唯一键 → rigAnim null → 撤销恢复
        m = makeRiggedModel();
        o = m.byId(1);
        putBone(o, 0, 1f, 1f, 2f, 3f, AnimTrack.EASE_SMOOTH);
        newView(m);
        ev.setAnimTrackMode(EditorView.TRACK_BONE);
        play(1f);
        check("删掉唯一骨骼键 → rigAnim 置 null", ev.removeAnimKey() && o.rigAnim == null);
        check("撤销恢复 rigAnim 与键 {1}", ev.undoAnim() && o.rigAnim != null && "1".equals(boneTimes(o, 0)));

        // 批量删：骨 1 有 {1,2,3}，骨 2 有 {2}；选 {1,3}
        m = makeRiggedModel();
        o = m.byId(1);
        putBone(o, 0, 1f, 1f, 0f, 0f, AnimTrack.EASE_SMOOTH);
        putBone(o, 0, 2f, 2f, 0f, 0f, AnimTrack.EASE_SMOOTH);
        putBone(o, 0, 3f, 3f, 0f, 0f, AnimTrack.EASE_SMOOTH);
        putBone(o, 1, 2f, 9f, 0f, 0f, AnimTrack.EASE_SMOOTH);
        newView(m);
        ev.setAnimTrackMode(EditorView.TRACK_BONE);
        ev.setAnimMultiSelect(true);
        toggleAll(1f, 3f);
        check("批量删骨骼选中 {1,3} → 骨 1 剩 {2}、清选择", ev.removeAnimKey() && "2".equals(boneTimes(o, 0)) && "".equals(sel()));
        check("批量删不影响骨 2 轨道 {2}", "2".equals(boneTimes(o, 1)));
        check("批量删记一次撤销，撤销恢复 {1,2,3}", histCount() == 1 && ev.undoAnim() && "1,2,3".equals(boneTimes(o, 0)));

        // 批量删光唯一骨轨 → rigAnim 置 null
        m = makeRiggedModel();
        o = m.byId(1);
        putBone(o, 1, 1f, 1f, 0f, 0f, AnimTrack.EASE_SMOOTH);
        putBone(o, 1, 2f, 2f, 0f, 0f, AnimTrack.EASE_SMOOTH);
        newView(m);
        ev.setAnimTrackMode(EditorView.TRACK_BONE);
        ev.setSelectedBoneIndex(1);
        ev.setAnimMultiSelect(true);
        toggleAll(1f, 2f);
        check("批量删光唯一骨轨 → rigAnim=null", ev.removeAnimKey() && o.rigAnim == null);
        check("撤销恢复骨 2 轨 {1,2}", ev.undoAnim() && o.rigAnim != null && "1,2".equals(boneTimes(o, 1)));

        // 单键循环缓动（播放头键）
        m = makeRiggedModel();
        o = m.byId(1);
        putBone(o, 0, 1f, 1f, 0f, 0f, AnimTrack.EASE_SMOOTH);
        putBone(o, 0, 2f, 2f, 0f, 0f, AnimTrack.EASE_LINEAR);
        putBone(o, 0, 3f, 3f, 0f, 0f, AnimTrack.EASE_STEP);
        newView(m);
        ev.setAnimTrackMode(EditorView.TRACK_BONE);
        play(2f);
        check("骨骼单键循环缓动：键 2 LINEAR→SMOOTH、其余不动、记撤销",
                ev.cycleKeyEasingAtPlayhead()
                        && o.rigAnim.get(0).keys.get(0).ease == AnimTrack.EASE_SMOOTH
                        && o.rigAnim.get(0).keys.get(1).ease == AnimTrack.EASE_SMOOTH
                        && o.rigAnim.get(0).keys.get(2).ease == AnimTrack.EASE_STEP
                        && histCount() == 1);
        check("撤销还原缓动 1/0/2", ev.undoAnim()
                && o.rigAnim.get(0).keys.get(0).ease == AnimTrack.EASE_SMOOTH
                && o.rigAnim.get(0).keys.get(1).ease == AnimTrack.EASE_LINEAR
                && o.rigAnim.get(0).keys.get(2).ease == AnimTrack.EASE_STEP);

        // 批量循环缓动：选中 {1,3}；键 1 SMOOTH→STEP、键 2 LINEAR 不动、键 3 STEP→LINEAR
        ev.setAnimMultiSelect(true);
        toggleAll(1f, 3f);
        play(2f);
        // 上一步撤销已把单键缓动记录弹出撤销栈 → 批量缓动记 1 次
        check("骨骼批量循环缓动：选中 {1,3} 各 +1，键 2 不动、记一次撤销",
                ev.cycleKeyEasingAtPlayhead()
                        && o.rigAnim.get(0).keys.get(0).ease == AnimTrack.EASE_STEP
                        && o.rigAnim.get(0).keys.get(1).ease == AnimTrack.EASE_LINEAR
                        && o.rigAnim.get(0).keys.get(2).ease == AnimTrack.EASE_LINEAR
                        && histCount() == 1);

        // 示例 t=0 实际姿态：根骨 z=0、中段绕 X +8°、尖端归零 → 蒙皮已偏离 rest
        // 见下方 RigExamples 检查；此处回到批量缓动撤销
        check("撤销批量缓动还原 1/0/2", ev.undoAnim()
                && o.rigAnim.get(0).keys.get(0).ease == AnimTrack.EASE_SMOOTH
                && o.rigAnim.get(0).keys.get(1).ease == AnimTrack.EASE_LINEAR
                && o.rigAnim.get(0).keys.get(2).ease == AnimTrack.EASE_STEP);
    }

    /* ============================================================ 6) 骨骼键数值面板（4 项） */

    static void testBoneValues() {
        SceneModel m = makeRiggedModel();
        SceneObject o = m.byId(1);
        putBone(o, 0, 2f, 4f, 5f, 6f, AnimTrack.EASE_STEP);
        newView(m);
        ev.setAnimTrackMode(EditorView.TRACK_BONE);
        play(2f);
        check("骨骼键数值个数 4", ev.animKeyValueCount() == 4);
        float[] v = ev.animKeyValuesAtPlayhead();
        check("读取 {t,rx,ry,rz} 正确",
                v != null && v.length == 4 && near(v[0], 2f) && near(v[1], 4f) && near(v[2], 5f) && near(v[3], 6f));

        // 合法写回：t 2→2.5，rot=(11,12,13)，ease 保留 STEP；选中时间跟着走；姿态重采样
        ev.setAnimMultiSelect(true);
        toggleAll(2f);
        check("骨骼数值写回成功", ev.setAnimKeyValuesAtPlayhead(new float[] { 2.5f, 11f, 12f, 13f }));
        BoneTrack.Key k = o.rigAnim.get(0).keys.get(0);
        check("写回后 t=2.5、rot=(11,12,13)、ease 仍 STEP",
                near(k.t, 2.5f) && near(k.rot.x, 11f) && near(k.rot.y, 12f) && near(k.rot.z, 13f) && k.ease == AnimTrack.EASE_STEP);
        check("写回后播放头 2.5、选中时间同步 {2.5}、姿态重采样 (11,12,13)",
                near(ev.animTime(), 2.5f) && "2.5".equals(sel())
                        && near(o.rig.bones.get(0).poseRot.x, 11f) && near(o.rig.bones.get(0).poseRot.z, 13f));
        check("骨骼数值写回记一次撤销", histCount() == 1);
        check("撤销写回：t=2、rot=(4,5,6)、ease STEP 且姿态重采样",
                ev.undoAnim() && near(o.rigAnim.get(0).keys.get(0).t, 2f)
                        && near(o.rigAnim.get(0).keys.get(0).rot.x, 4f) && o.rigAnim.get(0).keys.get(0).ease == AnimTrack.EASE_STEP
                        && near(o.rig.bones.get(0).poseRot.x, 4f));

        // 非法输入全部拒绝、不改数据、不记撤销
        play(2f);
        float[][] bads = {
                { 2f, 1f, 2f },
                { 2f, 1f, 2f, 3f, 4f },
                { 2f, Float.NaN, 2f, 3f },
                { 2f, Float.POSITIVE_INFINITY, 2f, 3f },
                { -1f, 1f, 2f, 3f },
                { 5.01f, 1f, 2f, 3f },
        };
        boolean rejected = true;
        for (int i = 0; i < bads.length; i++) {
            if (ev.setAnimKeyValuesAtPlayhead(bads[i])) rejected = false;
        }
        check("非法数值（长度 3/5、NaN、Inf、负 t、超时长）全部拒绝", rejected);
        check("拒绝后数据不变、不记撤销", near(o.rigAnim.get(0).keys.get(0).t, 2f) && histCount() == 0);
        check("null 值拒绝", !ev.setAnimKeyValuesAtPlayhead(null));

        // 边界 t=0 / t=duration 接受
        check("t=0 边界接受并移动键到 0", ev.setAnimKeyValuesAtPlayhead(new float[] { 0f, 1f, 2f, 3f })
                && near(o.rigAnim.get(0).keys.get(0).t, 0f));
        check("t=duration 边界接受并移动键到 5", ev.setAnimKeyValuesAtPlayhead(new float[] { 5f, 1f, 2f, 3f })
                && near(o.rigAnim.get(0).keys.get(0).t, 5f));
        play(3f);
        check("播放头无骨骼键：读取 null、写回拒绝", ev.animKeyValuesAtPlayhead() == null
                && !ev.setAnimKeyValuesAtPlayhead(new float[] { 3f, 1f, 2f, 3f }));
    }

    /* ============================================================ 7) 骨骼拖键（单键 / 多选批量 / 边界） */

    static void testBoneDrag() {
        // 多选批量拖
        SceneModel m = makeRiggedModel();
        SceneObject o = m.byId(1);
        putBone(o, 0, 1f, 1f, 0f, 0f, AnimTrack.EASE_SMOOTH);
        putBone(o, 0, 2f, 2f, 0f, 0f, AnimTrack.EASE_SMOOTH);
        putBone(o, 0, 3f, 3f, 0f, 0f, AnimTrack.EASE_SMOOTH);
        putBone(o, 1, 2f, 9f, 0f, 0f, AnimTrack.EASE_SMOOTH);
        newView(m);
        ev.setAnimTrackMode(EditorView.TRACK_BONE);
        ev.setAnimMultiSelect(true);
        toggleAll(1f, 2f, 3f);
        drag(2f, new float[] { 2.1f, 2.2f, 2.3f, 2.4f, 2.5f });
        check("骨轨多选批量拖：{1.5,2.5,3.5}", "1.5,2.5,3.5".equals(boneTimes(o, 0)));
        check("骨轨多选批量拖：选择同步 {1.5,2.5,3.5}", "1.5,2.5,3.5".equals(sel()));
        check("骨轨多选批量拖：播放头 2.5、只记一次撤销", near(ev.animTime(), 2.5f) && histCount() == 1);
        check("骨轨多选批量拖：骨 2 轨道不动 {2}", "2".equals(boneTimes(o, 1)));
        check("骨轨多选批量拖：姿态随键保留（新键 2.5 的 rot.x=2）且重采样",
                near(o.rigAnim.get(0).keys.get(1).rot.x, 2f) && near(o.rig.bones.get(0).poseRot.x, 2f));
        // 连续第二次拖动仍批量
        drag(2.5f, new float[] { 2.0f, 1.5f, 1.0f });
        check("骨轨连续第二次拖仍批量 → {0,1,2}、共 2 次撤销", "0,1,2".equals(boneTimes(o, 0)) && histCount() == 2);
        check("骨轨撤销两次：依次回 {1.5,2.5,3.5}、{1,2,3} 并清选择",
                ev.undoAnim() && "1.5,2.5,3.5".equals(boneTimes(o, 0)) && "".equals(sel())
                        && ev.undoAnim() && "1,2,3".equals(boneTimes(o, 0)));

        // 顶右边界：选中 {2,5}，拖 2 向右到 5
        m = makeRiggedModel();
        o = m.byId(1);
        putBone(o, 0, 2f, 2f, 0f, 0f, AnimTrack.EASE_SMOOTH);
        putBone(o, 0, 5f, 5f, 0f, 0f, AnimTrack.EASE_SMOOTH);
        newView(m);
        ev.setAnimTrackMode(EditorView.TRACK_BONE);
        ev.setAnimMultiSelect(true);
        toggleAll(2f, 5f);
        ev.moveAnimKey(2f, 3f, false);
        check("骨轨顶右边界第 1 步：{3,5}、选择 {3,5}", "3,5".equals(boneTimes(o, 0)) && "3,5".equals(sel()));
        ev.moveAnimKey(3f, 4f, false);
        check("骨轨顶右边界第 2 步：{4,5}", "4,5".equals(boneTimes(o, 0)));
        ev.moveAnimKey(4f, 5f, false);
        check("骨轨顶到 5：两键合并为 {5}", "5".equals(boneTimes(o, 0)));
        ev.moveAnimKey(5f, 5f, true);
        check("骨轨边界拖只记一次撤销且撤销还原 {2,5}", histCount() == 1 && ev.undoAnim() && "2,5".equals(boneTimes(o, 0)));

        // 单键拖（多选关）
        m = makeRiggedModel();
        o = m.byId(1);
        putBone(o, 0, 1f, 1f, 0f, 0f, AnimTrack.EASE_SMOOTH);
        putBone(o, 0, 2f, 2f, 0f, 0f, AnimTrack.EASE_SMOOTH);
        putBone(o, 0, 3f, 3f, 0f, 0f, AnimTrack.EASE_SMOOTH);
        newView(m);
        ev.setAnimTrackMode(EditorView.TRACK_BONE);
        play(2f);
        drag(2f, new float[] { 2.25f, 2.5f });
        check("骨轨单键拖 2→2.5：{1,2.5,3}、选择空、一次撤销",
                "1,2.5,3".equals(boneTimes(o, 0)) && "".equals(sel()) && histCount() == 1);
        check("骨轨单键拖撤销还原 {1,2,3}", ev.undoAnim() && "1,2,3".equals(boneTimes(o, 0)));

        // 拖未选中键 + 只选 1 个键
        m = makeRiggedModel();
        o = m.byId(1);
        putBone(o, 0, 1f, 1f, 0f, 0f, AnimTrack.EASE_SMOOTH);
        putBone(o, 0, 2f, 2f, 0f, 0f, AnimTrack.EASE_SMOOTH);
        putBone(o, 0, 3f, 3f, 0f, 0f, AnimTrack.EASE_SMOOTH);
        newView(m);
        ev.setAnimTrackMode(EditorView.TRACK_BONE);
        ev.setAnimMultiSelect(true);
        toggleAll(1f);
        drag(2f, new float[] { 2.5f });
        check("骨轨只选 1 个键：拖别的键只移动该键、选择保持 {1}", "1,2.5,3".equals(boneTimes(o, 0)) && "1".equals(sel()));
    }

    /* ============================================================ 8) applyAnimAt 采样 + skinnedMesh 刷新 */

    static void testApplyAnimAndSkin() {
        SceneModel m = makeRiggedModel();
        SceneObject o = m.byId(1);
        SceneObject plain = m.byId(2);
        putBone(o, 0, 0f, 0f, 0f, 0f, AnimTrack.EASE_SMOOTH);
        putBone(o, 0, 2f, 0f, 0f, 30f, AnimTrack.EASE_SMOOTH);
        newView(m);
        float[] rest = o.mesh.pos.clone();
        int pv0 = o.rigPoseVersion;
        play(0f);
        check("t=0：骨 1 姿态 (0,0,0)、其余骨 0；skinnedMesh 顶点数一致",
                near(o.rig.bones.get(0).poseRot.z, 0f) && near(o.rig.bones.get(1).poseRot.x, 0f)
                        && o.skinnedMesh != null && o.skinnedMesh.vertexCount() == o.mesh.vertexCount());
        check("t=0：蒙皮 = rest（误差 < 1e-4）", maxDiff(o.skinnedMesh.pos, rest) < 1e-4f);
        check("t=0：rigPoseVersion 递增", o.rigPoseVersion > pv0);
        float[] at0 = o.skinnedMesh.pos.clone();
        int pv1 = o.rigPoseVersion;
        play(1f);
        check("t=1：骨 1 样条中点 z≈15（SMOOTH(0.5)=0.5）、x=0",
                near(o.rig.bones.get(0).poseRot.z, 15f) && near(o.rig.bones.get(0).poseRot.x, 0f));
        check("t=1：蒙皮随姿态变化且版本递增", o.rigPoseVersion > pv1 && o.skinnedMesh != null && maxDiff(o.skinnedMesh.pos, at0) > 1e-3f);
        float[] at1 = o.skinnedMesh.pos.clone();
        int pv2 = o.rigPoseVersion;
        play(2f);
        check("t=2：骨 1 姿态 z=30", near(o.rig.bones.get(0).poseRot.z, 30f));
        check("t=2：蒙皮再变且版本递增", o.rigPoseVersion > pv2 && maxDiff(o.skinnedMesh.pos, at1) > 1e-3f);
        check("无骨架物体零副作用：skinnedMesh=null、rigPoseVersion 恒 0",
                plain.skinnedMesh == null && plain.rigPoseVersion == 0);

        // 无 rigAnim：applyAnimAt 归零姿态 → 蒙皮回 rest
        m = makeRiggedModel();
        o = m.byId(1);
        o.rig.bones.get(0).poseRot = new Vec3(9f, 9f, 9f);
        newView(m);
        play(1f);
        check("无 rigAnim：applyAnimAt 归零全部姿态并蒙皮回 rest",
                near(o.rig.bones.get(0).poseRot.x, 0f) && o.skinnedMesh != null && maxDiff(o.skinnedMesh.pos, o.mesh.pos) < 1e-4f);

        // rigAnim 下标超出骨数：忽略不崩
        m = makeRiggedModel();
        o = m.byId(1);
        putBone(o, 0, 0f, 0f, 0f, 10f, AnimTrack.EASE_SMOOTH);
        putBone(o, 5, 0f, 99f, 99f, 99f, AnimTrack.EASE_SMOOTH);
        newView(m);
        play(1f);
        check("rigAnim 下标超出骨数：已有骨照常采样且不崩", near(o.rig.bones.get(0).poseRot.z, 10f) && o.skinnedMesh != null);
    }

    /* ============================================================ 9) enter/exit 骨骼基础姿态保存与还原 */

    static void testEnterExitRigPose() {
        SceneModel m = makeRiggedModel();
        SceneObject o = m.byId(1);
        putBone(o, 0, 0f, 0f, 0f, 20f, AnimTrack.EASE_SMOOTH);
        newViewBase(m);
        o.rig.bones.get(0).poseRot = new Vec3(5f, 6f, 7f);
        o.rig.bones.get(1).poseRot = new Vec3(8f, 9f, 10f);
        MeshData baseExpected = o.rig.deform(o.mesh);
        check("进入动画模式成功", ev.enterAnimMode() && ev.inAnimMode());
        check("进入后：轨道=物体、骨骼下标=0、多选关", ev.animTrackMode() == EditorView.TRACK_OBJECT
                && ev.selectedBoneIndex() == 0 && !ev.isAnimMultiSelect());
        check("进入后 applyAnimAt(0) 采样骨骼轨：骨 1=(0,0,20)、骨 2 归零",
                near(o.rig.bones.get(0).poseRot.z, 20f) && near(o.rig.bones.get(0).poseRot.x, 0f)
                        && near(o.rig.bones.get(1).poseRot.x, 0f));
        check("进入后蒙皮随采样姿态刷新（≠ 基础姿态蒙皮）",
                o.skinnedMesh != null && maxDiff(o.skinnedMesh.pos, baseExpected.pos) > 1e-3f);
        check("进入后可切骨骼轨道", ev.setAnimTrackMode(EditorView.TRACK_BONE));
        play(2f);
        ev.exitAnimMode();
        check("退出动画模式：骨骼基础姿态还原 (5,6,7)/(8,9,10)",
                !ev.inAnimMode() && near(o.rig.bones.get(0).poseRot.x, 5f) && near(o.rig.bones.get(0).poseRot.y, 6f)
                        && near(o.rig.bones.get(0).poseRot.z, 7f) && near(o.rig.bones.get(1).poseRot.x, 8f)
                        && near(o.rig.bones.get(1).poseRot.z, 10f));
        check("退出后：轨道回物体、骨骼下标复位", ev.animTrackMode() == EditorView.TRACK_OBJECT && getInt("selectedBone") == 0);
        check("退出后蒙皮刷新回基础姿态（与 deform(base) 一致）",
                o.skinnedMesh != null && maxDiff(o.skinnedMesh.pos, baseExpected.pos) < 1e-4f);
    }

    /* ============================================================ 10) sceneToJsonForSave 骨骼基础姿态 */

    static void testSaveJson() {
        SceneModel m = makeRiggedModel();
        SceneObject o = m.byId(1);
        putBone(o, 0, 0f, 0f, 0f, 0f, AnimTrack.EASE_SMOOTH);
        putBone(o, 0, 2f, 0f, 0f, 30f, AnimTrack.EASE_SMOOTH);
        newViewBase(m);
        o.rig.bones.get(0).poseRot = new Vec3(5f, 6f, 7f);
        check("进入动画模式", ev.enterAnimMode());
        check("切骨骼轨道", ev.setAnimTrackMode(EditorView.TRACK_BONE));
        play(2f);
        check("显示姿态被采样为 (0,0,30)", near(o.rig.bones.get(0).poseRot.z, 30f) && near(o.rig.bones.get(0).poseRot.x, 0f));
        String json = ev.sceneToJsonForSave();
        check("存盘 JSON 含 rig 与 rigAnim", json.contains("\"rig\"") && json.contains("\"rigAnim\""));
        check("sceneToJsonForSave 后显示姿态不变（仍 (0,0,30)）",
                near(o.rig.bones.get(0).poseRot.z, 30f) && near(o.rig.bones.get(0).poseRot.x, 0f));
        SceneModel r = new SceneModel();
        check("存盘 JSON 可读回", r.fromJson(json));
        SceneObject ro = r.byId(1);
        check("读回后骨架 3 骨、绑定有效", ro != null && ro.rig != null && ro.rig.bones.size() == 3
                && bindingsValid(ro.rig, ro.mesh.vertexCount()));
        check("静态骨骼姿态写入的是基础姿态 (5,6,7)，不是预览姿态 (0,0,30)",
                ro != null && ro.rig != null && near(ro.rig.bones.get(0).poseRot.x, 5f)
                        && near(ro.rig.bones.get(0).poseRot.y, 6f) && near(ro.rig.bones.get(0).poseRot.z, 7f));
        check("读回 rigAnim：骨 1 轨 2 键、t=2 rot.z=30",
                ro != null && ro.rigAnim != null && ro.rigAnim.get(0) != null && ro.rigAnim.get(0).size() == 2
                        && near(ro.rigAnim.get(0).keys.get(1).t, 2f) && near(ro.rigAnim.get(0).keys.get(1).rot.z, 30f));
        check("读回 rigAnim：骨 2 / 骨 3 无轨道（null）",
                ro != null && ro.rigAnim != null && ro.rigAnim.get(1) == null && ro.rigAnim.get(2) == null);
    }

    /* ============================================================ 11) onSceneReplaced */

    static void testOnSceneReplaced() {
        SceneModel m = makeRiggedModel();
        SceneObject o = m.byId(1);
        SceneObject plain = m.byId(2);
        putBone(o, 0, 0f, 0f, 0f, 10f, AnimTrack.EASE_SMOOTH);
        newView(m);
        check("切骨骼轨道", ev.setAnimTrackMode(EditorView.TRACK_BONE));
        play(1f);
        o.rig.bones.get(0).poseRot = new Vec3(0f, 0f, 10f);
        check("骨骼打键造历史", ev.addAnimKey() && histCount() == 1);
        ev.setAnimMultiSelect(true);
        toggleAll(1f);
        check("onSceneReplaced 前有选择与历史、轨道=骨骼", "1".equals(sel()) && histCount() == 1 && ev.animTrackIsBone());
        int pvPlain0 = plain.rigPoseVersion;
        ev.onSceneReplaced();
        check("onSceneReplaced：退出动画、轨道回物体、骨骼下标 0、清选择/多选/历史",
                !ev.inAnimMode() && ev.animTrackMode() == EditorView.TRACK_OBJECT && getInt("selectedBone") == 0
                        && "".equals(sel()) && !ev.isAnimMultiSelect() && histCount() == 0 && !ev.canUndoAnim());
        check("onSceneReplaced：蒙皮按当前静态姿态刷新",
                o.skinnedMesh != null && near(o.rig.bones.get(0).poseRot.z, 10f)
                        && maxDiff(o.skinnedMesh.pos, o.rig.deform(o.mesh).pos) < 1e-4f);
        check("onSceneReplaced：无骨架物体 skinnedMesh=null 且 rigPoseVersion 不动",
                plain.skinnedMesh == null && plain.rigPoseVersion == pvPlain0);
    }

    /* ============================================================ 12) 骨架示例端到端 */

    static void testRigExampleEndToEnd() {
        SceneModel m = new SceneModel();
        String json = RigExamples.build();
        check("RigExamples.build() 可读回", m.fromJson(json) && m.byId(RigExamples.RIG_OBJECT_ID) != null);
        SceneObject cap = m.byId(RigExamples.RIG_OBJECT_ID);
        check("示例胶囊：3 骨骨架、绑定有效、绑定顶点数=网格顶点数",
                cap != null && cap.rig != null && cap.rig.bones.size() == 3
                        && bindingsValid(cap.rig, cap.mesh.vertexCount()));
        check("示例 rigAnim：3 轨各 5 键",
                cap.rigAnim != null && cap.rigAnim.get(0) != null && cap.rigAnim.get(0).size() == 5
                        && cap.rigAnim.get(1) != null && cap.rigAnim.get(1).size() == 5
                        && cap.rigAnim.get(2) != null && cap.rigAnim.get(2).size() == 5);
        newViewBase(m);
        ev.requestSelect(RigExamples.RIG_OBJECT_ID);
        check("示例：进入动画模式后切骨骼轨道", ev.enterAnimMode() && ev.setAnimTrackMode(EditorView.TRACK_BONE));
        check("示例：骨骼数 3、键数值 4、骨 1 键时间 0..4、选中骨 1",
                ev.selectedBoneCount() == 3 && ev.animKeyValueCount() == 4
                        && "0,1,2,3,4".equals(boneTimes(cap, 0)) && ev.selectedBoneIndex() == 0);
        float[] rest = cap.mesh.pos.clone();
        play(0f);
        check("示例 t=0：根骨 z=0、中段绕 X +8°、尖端归零；蒙皮已偏离 rest（中段点头）",
                near(cap.rig.bones.get(0).poseRot.z, 0f) && near(cap.rig.bones.get(1).poseRot.x, 8f)
                        && near(cap.rig.bones.get(2).poseRot.x, 0f)
                        && cap.skinnedMesh != null && maxDiff(cap.skinnedMesh.pos, rest) > 1e-3f);
        float[] at0 = cap.skinnedMesh.pos.clone();
        play(1f);
        check("示例 t=1：根骨绕 Z +10°、中段回 0、尖端反相 -14°/-6°",
                near(cap.rig.bones.get(0).poseRot.z, 10f)
                        && near(cap.rig.bones.get(1).poseRot.x, 0f)
                        && near(cap.rig.bones.get(2).poseRot.x, -14f)
                        && near(cap.rig.bones.get(2).poseRot.z, -6f));
        check("示例 t=1：蒙皮与 t=0 明显不同（扭动生效）", maxDiff(cap.skinnedMesh.pos, at0) > 1e-3f);
        play(2f);
        check("示例 t=2：骨 1 回 0、骨 2 绕 X -8°",
                near(cap.rig.bones.get(0).poseRot.z, 0f) && near(cap.rig.bones.get(1).poseRot.x, -8f));
        play(0.5f);
        check("示例 t=0.5：根骨中点 z≈5", near(cap.rig.bones.get(0).poseRot.z, 5f));
        play(4f);
        check("示例 t=4 与 t=0 闭合一致（姿态与蒙皮）",
                near(cap.rig.bones.get(0).poseRot.z, 0f) && near(cap.rig.bones.get(1).poseRot.x, 8f)
                        && near(cap.rig.bones.get(2).poseRot.x, 0f)
                        && maxDiff(cap.skinnedMesh.pos, at0) < 1e-4f);
        // 骨骼切换 + 键数值
        check("cycleAnimBone → 骨 2", ev.cycleAnimBone() && ev.selectedBoneIndex() == 1);
        check("cycleAnimBone → 骨 3", ev.cycleAnimBone() && ev.selectedBoneIndex() == 2);
        play(1f);
        float[] v2 = ev.animKeyValuesAtPlayhead();
        check("示例 t=1 骨 3 键数值 {1, -14, 0, -6}",
                v2 != null && v2.length == 4 && near(v2[0], 1f) && near(v2[1], -14f)
                        && near(v2[2], 0f) && near(v2[3], -6f));
        check("骨 3 键时间 0..4", "0,1,2,3,4".equals(boneTimes(cap, 2)));
        // 示例上直接批量拖/撤销
        ev.setAnimMultiSelect(true);
        toggleAll(1f, 2f);
        drag(1f, new float[] { 1.25f, 1.5f });
        check("示例骨 3 批量拖 {1,2} → {1.5,2.5}，历史 1", "0,1.5,2.5,3,4".equals(boneTimes(cap, 2)) && histCount() == 1);
        check("示例批量拖撤销还原", ev.undoAnim() && "0,1,2,3,4".equals(boneTimes(cap, 2)));
    }

    /* ============================================================ 13) rigSelected 绑定骨架 */

    static void testRigSelected() {
        SceneModel m = makeModel();
        SceneObject a = m.byId(1);
        newView(m);   // animMode=true
        play(1f);
        check("绑定前：无骨架/无蒙皮/版本 0、先打一个物体键造历史",
                a.rig == null && a.rigAnim == null && a.skinnedMesh == null && a.rigPoseVersion == 0
                        && ev.addAnimKey() && a.anim != null && histCount() == 1);
        check("rigSelected(3) 成功", ev.rigSelected(3));
        check("绑定后：退出动画模式、轨道回物体、骨骼下标 0",
                !ev.inAnimMode() && ev.animTrackMode() == EditorView.TRACK_OBJECT && getInt("selectedBone") == 0);
        check("绑定后：3 骨、rigAnim=null、权重绑定有效",
                a.rig != null && a.rig.bones.size() == 3 && a.rigAnim == null && bindingsValid(a.rig, a.mesh.vertexCount()));
        check("绑定后：skinnedMesh 已刷新且顶点数一致、rigPoseVersion>0",
                a.skinnedMesh != null && a.skinnedMesh.vertexCount() == a.mesh.vertexCount() && a.rigPoseVersion > 0);
        check("绑定后：动画撤销历史清零、多选清空、不可撤销",
                histCount() == 0 && !ev.canUndoAnim() && "".equals(sel()) && !ev.undoAnim());
        check("rigSelected(5) → 5 骨", ev.rigSelected(5) && a.rig.bones.size() == 5 && bindingsValid(a.rig, a.mesh.vertexCount()));
        check("rigSelected(1) 夹到 2 骨", ev.rigSelected(1) && a.rig.bones.size() == 2);
        check("rigSelected(99) 夹到 8 骨", ev.rigSelected(99) && a.rig.bones.size() == 8);
        putBone(a, 0, 1f, 1f, 2f, 3f, AnimTrack.EASE_SMOOTH);
        check("重新绑定会清空旧 rigAnim", ev.rigSelected(3) && a.rigAnim == null);

        // 未选中 / 空网格
        m.selectedId = -1;
        check("未选中物体：rigSelected 返回 false", !ev.rigSelected(3));
        SceneObject empty = new SceneObject(9, "Empty", SceneObject.TYPE_CUSTOM);
        empty.mesh = new MeshData(new float[0], new short[0]);
        m.objects.add(empty);
        m.selectedId = 9;
        check("空网格：rigSelected 返回 false 且不绑定", !ev.rigSelected(3) && empty.rig == null);

        // 有骨架物体再绑：不经过 ensureEditable 改网格
        m.selectedId = 1;
        MeshData beforeMesh = a.mesh;
        check("已有骨架再绑：网格不变、骨架重建", ev.rigSelected(4) && a.mesh == beforeMesh && a.rig.bones.size() == 4);
    }

    /* ============================================================ 14) unrig / rebind */

    static void testUnrigAndRebind() {
        // unrig
        SceneModel m = makeRiggedModel();
        SceneObject o = m.byId(1);
        newView(m);
        check("切骨骼轨道", ev.setAnimTrackMode(EditorView.TRACK_BONE));
        putBone(o, 0, 1f, 1f, 2f, 3f, AnimTrack.EASE_SMOOTH);
        play(1f);
        check("骨骼打键造历史", ev.addAnimKey() && histCount() == 1);
        int pvBefore = o.rigPoseVersion;
        check("unrigSelected 成功", ev.unrigSelected());
        check("移除后：rig/rigAnim=null、skinnedMesh=null、rigPoseVersion 递增",
                o.rig == null && o.rigAnim == null && o.skinnedMesh == null && o.rigPoseVersion > pvBefore);
        check("移除后：退出动画、轨道回物体、骨骼下标 -1、历史清空",
                !ev.inAnimMode() && ev.animTrackMode() == EditorView.TRACK_OBJECT
                        && ev.selectedBoneIndex() == -1 && ev.selectedBoneCount() == 0 && histCount() == 0);
        check("再次 unrigSelected 返回 false", !ev.unrigSelected());
        ev.requestSelect(2);
        check("无骨架物体 unrigSelected 返回 false", !ev.unrigSelected());

        // rebind：模拟"保留 bones 但清空绑定"
        m = makeRiggedModel();
        o = m.byId(1);
        o.rig.boneA = new int[0];
        o.rig.boneB = new int[0];
        o.rig.weightA = new float[0];
        o.rig.boundVertexCount = 0;
        putBone(o, 0, 1f, 1f, 2f, 3f, AnimTrack.EASE_SMOOTH);
        newView(m);
        check("切骨骼轨道", ev.setAnimTrackMode(EditorView.TRACK_BONE));
        play(1f);
        check("rebind 前打骨键造历史", ev.addAnimKey() && histCount() == 1);
        check("rebindSelectedRig 成功", ev.rebindSelectedRig());
        check("重新绑定后：权重有效、绑定顶点数=网格顶点数、蒙皮刷新",
                bindingsValid(o.rig, o.mesh.vertexCount()) && o.skinnedMesh != null
                        && o.skinnedMesh.vertexCount() == o.mesh.vertexCount());
        check("rebind 保留骨骼轨道（骨 1 键仍在）", o.rigAnim != null && o.rigAnim.get(0) != null && o.rigAnim.get(0).size() == 1);
        check("rebind 后退出动画模式（防御）但历史保留", !ev.inAnimMode() && histCount() == 1);
        ev.requestSelect(2);
        check("无骨架物体 rebindSelectedRig 返回 false", !ev.rebindSelectedRig());
        ev.requestSelect(1);
        o.rig.bones.clear();
        check("骨架无骨骼：rebindSelectedRig 返回 false", !ev.rebindSelectedRig());
    }

    /* ============================================================ 15) 网格编辑：拓扑重绑 / 仅位置刷新 / undo+redo */

    static void testMeshEditHooks() {
        // 拓扑变化 → autoBind + refresh
        SceneModel m = makeRiggedModel();
        SceneObject o = m.byId(1);
        o.rig.bones.get(0).poseRot = new Vec3(0f, 0f, 20f);
        newView(m);
        int pv = o.rigPoseVersion;
        MeshData bigger = PrimitiveData.capsule(0.30f, 2.0f, 14);
        check("测试前提：新网格顶点数与旧网格不同", bigger.vertexCount() != o.mesh.vertexCount());
        o.mesh = bigger;
        o.meshVersion++;
        callVoid("afterMeshTopologyChanged", new Class<?>[] { SceneObject.class }, o);
        check("拓扑变化：权重按新网格重新 autoBind（绑定有效）", bindingsValid(o.rig, bigger.vertexCount()));
        check("拓扑变化：skinnedMesh 顶点数=新网格、poseVersion 递增、姿态保留",
                o.skinnedMesh != null && o.skinnedMesh.vertexCount() == bigger.vertexCount()
                        && o.rigPoseVersion > pv && near(o.rig.bones.get(0).poseRot.z, 20f));
        check("拓扑变化：蒙皮确实形变（≠ rest）", maxDiff(o.skinnedMesh.pos, bigger.pos) > 1e-3f);

        // 仅位置变化 → 不重新 autoBind、只 refresh
        m = makeRiggedModel();
        o = m.byId(1);
        newView(m);
        o.rig.bones.get(0).poseRot = new Vec3(0f, 0f, 20f);
        int[] aRef = o.rig.boneA;
        int[] bRef = o.rig.boneB;
        float[] wRef = o.rig.weightA;
        MeshData moved = EditMesh.moveVertices(o.mesh, new int[] { 0, 1, 2 }, new Vec3(0f, 0.5f, 0f));
        o.mesh = moved;
        o.meshVersion++;
        MeshData oldSk = o.skinnedMesh;
        int pv2 = o.rigPoseVersion;
        callVoid("afterMeshMoved", new Class<?>[] { SceneObject.class }, o);
        check("仅位置变化：不重新 autoBind（boneA/boneB/weightA 仍是同一份数组）",
                o.rig.boneA == aRef && o.rig.boneB == bRef && o.rig.weightA == wRef);
        check("仅位置变化：skinnedMesh 重算、poseVersion 递增",
                o.skinnedMesh != null && o.skinnedMesh != oldSk && o.rigPoseVersion > pv2
                        && o.skinnedMesh.vertexCount() == moved.vertexCount());
        check("仅位置变化：蒙皮随顶点移动", maxDiff(o.skinnedMesh.pos, o.mesh.pos) > 1e-3f);

        // undoMesh / redoMesh：拓扑恢复也自动重绑 + 刷新
        m = makeRiggedModel();
        o = m.byId(1);
        int oldVc = o.mesh.vertexCount();
        newView(m);
        callVoid("pushUndo", new Class<?>[] { SceneObject.class, String.class }, o, "测试");
        MeshData other = PrimitiveData.capsule(0.30f, 2.0f, 14);
        o.mesh = other;
        o.meshVersion++;
        int newVc = o.mesh.vertexCount();
        check("测试前提：新旧网格顶点数不同", newVc != oldVc);
        check("undoMesh 成功", ev.undoMesh());
        check("undoMesh 后：网格回旧拓扑并自动重绑 + 刷新蒙皮",
                o.mesh.vertexCount() == oldVc && bindingsValid(o.rig, oldVc)
                        && o.skinnedMesh != null && o.skinnedMesh.vertexCount() == oldVc);
        check("redoMesh 成功：回新拓扑并自动重绑 + 刷新蒙皮",
                ev.redoMesh() && o.mesh.vertexCount() == newVc && bindingsValid(o.rig, newVc)
                        && o.skinnedMesh != null && o.skinnedMesh.vertexCount() == newVc);
    }

    /* ============================================================ 16) 骨骼姿态拖动（G_BONE） */

    static void testBoneGesture() {
        SceneModel m = makeRiggedModel();
        SceneObject o = m.byId(1);
        putBone(o, 0, 0f, 0f, 0f, 0f, AnimTrack.EASE_SMOOTH);
        putBone(o, 0, 2f, 0f, 0f, 30f, AnimTrack.EASE_SMOOTH);
        newView(m);
        check("切骨骼轨道", ev.setAnimTrackMode(EditorView.TRACK_BONE));
        o.rig.bones.get(0).poseRot = new Vec3(5f, 6f, 7f);
        callVoid("refreshRig", new Class<?>[] { SceneObject.class }, o);
        int pv0 = o.rigPoseVersion;
        int hist0 = histCount();
        int keys0 = ev.animKeyTimes().length;
        float time0 = ev.animTime();
        putFloat("downX", 100f);
        putFloat("downY", 200f);
        putInt("gesture", 0);
        callVoid("beginGesture", new Class<?>[] { float.class, float.class }, 100f, 200f);
        Vec3 bs = (Vec3) getObj("boneDragStart");
        check("骨骼轨道按下：进入 G_BONE（gesture=7）、记录骨骼 0、起始姿态 (5,6,7) 且是副本",
                getInt("gesture") == 7 && getInt("boneDragIndex") == 0 && bs != null
                        && near(bs.x, 5f) && near(bs.y, 6f) && near(bs.z, 7f)
                        && bs != o.rig.bones.get(0).poseRot);
        // density 在探针里取不到资源 → 回退 1：dx=+10 → y+4；dy=+20 → x+8
        callVoid("handleMove", new Class<?>[] { float.class, float.class, float.class, float.class }, 110f, 220f, 10f, 20f);
        check("拖动：poseRot = (5+8, 6+4, 7) = (13,10,7)（竖拖调 x、横拖调 y、0.4 度/dp、z 不变）",
                near(o.rig.bones.get(0).poseRot.x, 13f) && near(o.rig.bones.get(0).poseRot.y, 10f)
                        && near(o.rig.bones.get(0).poseRot.z, 7f));
        check("拖动：refreshRig 刷新蒙皮、poseVersion 递增",
                o.rigPoseVersion > pv0 && o.skinnedMesh != null && maxDiff(o.skinnedMesh.pos, o.mesh.pos) > 1e-3f);
        check("拖动：不写撤销、不自动打键、不动播放头",
                histCount() == hist0 && ev.animKeyTimes().length == keys0 && near(ev.animTime(), time0));
        // 反向累计位移：按按下点累计，不是增量叠加
        callVoid("handleMove", new Class<?>[] { float.class, float.class, float.class, float.class }, 90f, 180f, -20f, -20f);
        check("反向累计位移：x=5-8=-3、y=6-4=2、z=7",
                near(o.rig.bones.get(0).poseRot.x, -3f) && near(o.rig.bones.get(0).poseRot.y, 2f)
                        && near(o.rig.bones.get(0).poseRot.z, 7f));
        // 随后拖播放头：applyAnimAt 重采样覆盖拖动姿态
        play(2f);
        check("拖完再拖播放头：applyAnimAt 重采样覆盖为 (0,0,30)",
                near(o.rig.bones.get(0).poseRot.x, 0f) && near(o.rig.bones.get(0).poseRot.y, 0f)
                        && near(o.rig.bones.get(0).poseRot.z, 30f));
        play(0f);
        check("回到 t=0：姿态归轨道值 (0,0,0)", near(o.rig.bones.get(0).poseRot.z, 0f));

        // 只作用于当前选中骨骼
        ev.setSelectedBoneIndex(1);
        o.rig.bones.get(1).poseRot = new Vec3(0f, 0f, 0f);
        putInt("gesture", 0);
        putFloat("downX", 0f);
        putFloat("downY", 0f);
        callVoid("beginGesture", new Class<?>[] { float.class, float.class }, 0f, 0f);
        callVoid("handleMove", new Class<?>[] { float.class, float.class, float.class, float.class }, 5f, 10f, 5f, 10f);
        check("切到骨 2 后拖动只改骨 2（x=+4, y=+2），骨 1 不动",
                near(o.rig.bones.get(1).poseRot.x, 4f) && near(o.rig.bones.get(1).poseRot.y, 2f)
                        && near(o.rig.bones.get(0).poseRot.z, 0f));
    }

    /* ============================================================ 17) v0.13 物体/相机回归 */

    static void testV013Regressions() {
        // 物体：数值面板 10 项读写 + 撤销
        SceneModel m = makeModel();
        SceneObject a = m.byId(1);
        a.anim = new AnimTrack();
        a.anim.putKey(1f, new Vec3(1f, 2f, 3f), new Vec3(4f, 5f, 6f), new Vec3(7f, 8f, 9f), AnimTrack.EASE_STEP);
        a.anim.putKey(2f, new Vec3(10f, 0f, 0f), new Vec3(0f, 0f, 0f), new Vec3(1f, 1f, 1f), AnimTrack.EASE_LINEAR);
        a.anim.putKey(3f, new Vec3(30f, 0f, 0f), new Vec3(0f, 0f, 0f), new Vec3(1f, 1f, 1f), AnimTrack.EASE_SMOOTH);
        newView(m);
        play(1f);
        check("回归·物体：轨道=物体、数值个数 10、键时间 {1,2,3}",
                ev.animTrackMode() == EditorView.TRACK_OBJECT && ev.animKeyValueCount() == 10 && "1,2,3".equals(times(a.anim)));
        float[] v = ev.animKeyValuesAtPlayhead();
        check("回归·物体：读取 10 项正确",
                v != null && v.length == 10 && near(v[0], 1f) && near(v[1], 1f) && near(v[2], 2f) && near(v[3], 3f)
                        && near(v[7], 7f) && near(v[9], 9f));
        check("回归·物体：数值写回 t=1.5、位置 (11,12,13)、ease 保留 STEP、播放头跟到 1.5",
                ev.setAnimKeyValuesAtPlayhead(new float[] { 1.5f, 11f, 12f, 13f, 4f, 5f, 6f, 7f, 8f, 9f })
                        && near(a.anim.keys.get(0).t, 1.5f) && near(a.anim.keys.get(0).pos.x, 11f)
                        && a.anim.keys.get(0).ease == AnimTrack.EASE_STEP && near(ev.animTime(), 1.5f) && histCount() == 1);
        check("回归·物体：撤销写回还原 t=1 / 位置 1", ev.undoAnim() && near(a.anim.keys.get(0).t, 1f) && near(a.anim.keys.get(0).pos.x, 1f));

        // 物体：多选批量拖 + 一次撤销
        m = makeModel();
        a = m.byId(1);
        putObjKey(a, 1f, 10f);
        putObjKey(a, 2f, 20f);
        putObjKey(a, 3f, 30f);
        newView(m);
        ev.setAnimMultiSelect(true);
        toggleAll(1f, 2f, 3f);
        drag(2f, new float[] { 2.1f, 2.2f, 2.3f, 2.4f, 2.5f });
        check("回归·物体：多选批量拖 {1.5,2.5,3.5}、选择同步、一次撤销",
                "1.5,2.5,3.5".equals(times(a.anim)) && "1.5,2.5,3.5".equals(sel())
                        && near(ev.animTime(), 2.5f) && histCount() == 1);
        check("回归·物体：撤销还原 {1,2,3}", ev.undoAnim() && "1,2,3".equals(times(a.anim)));

        // 物体：批量缓动 + 批量删
        m = makeModel();
        a = m.byId(1);
        putObjEase(a, 1f, AnimTrack.EASE_SMOOTH);
        putObjEase(a, 2f, AnimTrack.EASE_LINEAR);
        putObjEase(a, 3f, AnimTrack.EASE_STEP);
        newView(m);
        ev.setAnimMultiSelect(true);
        toggleAll(1f, 3f);
        check("回归·物体：批量循环缓动（选中 {1,3} 各 +1，键 2 不动）",
                ev.cycleKeyEasingAtPlayhead()
                        && a.anim.keys.get(0).ease == AnimTrack.EASE_STEP
                        && a.anim.keys.get(1).ease == AnimTrack.EASE_LINEAR
                        && a.anim.keys.get(2).ease == AnimTrack.EASE_LINEAR);
        check("回归·物体：批量删选中 {1,3} → {2}、清选择", ev.removeAnimKey() && "2".equals(times(a.anim)) && "".equals(sel()));

        // 相机：数值 7 项读写 + 多选批量拖 + 撤销 + 旧开关
        m = makeRiggedModel();
        m.cameraAnim = new CameraTrack();
        m.cameraAnim.putKey(1f, 0.7f, 0.4f, 10f, new Vec3(0f, 0.6f, 0f), AnimTrack.EASE_SMOOTH);
        m.cameraAnim.putKey(2f, 0.8f, 0.4f, 10f, new Vec3(0f, 0.6f, 0f), AnimTrack.EASE_LINEAR);
        m.cameraAnim.putKey(3f, 0.9f, 0.4f, 10f, new Vec3(0f, 0.6f, 0f), AnimTrack.EASE_SMOOTH);
        newView(m);
        ev.setAnimTrackCamera(true);
        check("回归·相机：setAnimTrackCamera(true) → 相机轨道、数值 7 项",
                ev.animTrackIsCamera() && ev.animTrackMode() == EditorView.TRACK_CAMERA && ev.animKeyValueCount() == 7);
        play(1f);
        float[] cv = ev.animKeyValuesAtPlayhead();
        check("回归·相机：读取 7 项 {t,yaw,pitch,dist,tx,ty,tz}",
                cv != null && cv.length == 7 && near(cv[0], 1f) && near(cv[1], 0.7f)
                        && near(cv[3], 10f) && near(cv[5], 0.6f));
        check("回归·相机：数值写回 t=1.5 yaw=0.75 dist=9",
                ev.setAnimKeyValuesAtPlayhead(new float[] { 1.5f, 0.75f, 0.4f, 9f, 0f, 0.5f, 0f })
                        && near(m.cameraAnim.keys.get(0).t, 1.5f) && near(m.cameraAnim.keys.get(0).yaw, 0.75f)
                        && near(m.cameraAnim.keys.get(0).distance, 9f)
                        && m.cameraAnim.keys.get(0).ease == AnimTrack.EASE_SMOOTH);
        check("回归·相机：撤销写回", ev.undoAnim() && near(m.cameraAnim.keys.get(0).t, 1f) && near(m.cameraAnim.keys.get(0).yaw, 0.7f));
        ev.setAnimMultiSelect(true);
        toggleAll(1f, 2f);
        drag(2f, new float[] { 2.25f, 2.5f });
        check("回归·相机：多选批量拖 {1.5,2.5,3}、一次撤销", "1.5,2.5,3".equals(camTimes(m.cameraAnim)) && histCount() == 1);
        check("回归·相机：撤销还原 {1,2,3}", ev.undoAnim() && "1,2,3".equals(camTimes(m.cameraAnim)));
        ev.setAnimTrackCamera(false);
        check("回归·相机：setAnimTrackCamera(false) → 物体",
                ev.animTrackMode() == EditorView.TRACK_OBJECT && !ev.animTrackIsCamera());
        // 轨道循环在有骨架物体上：物体→相机→骨骼→物体
        ev.cycleAnimTrack();
        check("回归·轨道循环：物体→相机", ev.animTrackMode() == EditorView.TRACK_CAMERA);
        ev.cycleAnimTrack();
        check("回归·轨道循环：相机→骨骼", ev.animTrackMode() == EditorView.TRACK_BONE);
        ev.cycleAnimTrack();
        check("回归·轨道循环：骨骼→物体", ev.animTrackMode() == EditorView.TRACK_OBJECT);
    }

    /* ============================================================ 18) Strings 新增 key */

    static void testStrings() {
        String[] required = {
                "menu.rig", "rig.bind3", "rig.bind5", "rig.rebind", "rig.remove",
                "toast.rig_bound", "toast.rig_removed", "toast.rig_rebound", "toast.rig_none",
                "toast.rig_failed", "toast.rig_example_loaded", "anim.track_bone", "anim.bone",
                "example.rig", "dialog.rig_title", "toast.rig_no_rig",
        };
        Strings.setLang(Strings.ZH);
        boolean allZh = true;
        for (int i = 0; i < required.length; i++) {
            String s = Strings.get(required[i]);
            if (s == null || s.length() == 0 || s.equals(required[i])) allZh = false;
        }
        Strings.setLang(Strings.EN);
        boolean allEn = true;
        for (int i = 0; i < required.length; i++) {
            String s = Strings.get(required[i]);
            if (s == null || s.length() == 0 || s.equals(required[i])) allEn = false;
        }
        check("Strings：骨架/骨骼轨道 16 个必需 key 中英齐全", allZh && allEn);

        Strings.setLang(Strings.ZH);
        check("Strings·中文：轨道:骨骼、骨骼 1/3、绑定 3 节、示例文案",
                "轨道:骨骼".equals(Strings.get("anim.track_bone"))
                        && "骨骼 1/3".equals(Strings.format("anim.bone", Integer.valueOf(1), Integer.valueOf(3)))
                        && "已绑定骨架（3 节）".equals(Strings.format("toast.rig_bound", Integer.valueOf(3)))
                        && Strings.get("example.rig").contains("骨架示例")
                        && Strings.get("toast.rig_example_loaded").contains("骨架示例"));
        Strings.setLang(Strings.EN);
        check("Strings·英文：Track: Bone、Bone 2/5、Skeleton bound (3 bones)",
                "Track: Bone".equals(Strings.get("anim.track_bone"))
                        && "Bone 2/5".equals(Strings.format("anim.bone", Integer.valueOf(2), Integer.valueOf(5)))
                        && "Skeleton bound (3 bones)".equals(Strings.format("toast.rig_bound", Integer.valueOf(3)))
                        && Strings.get("example.rig").contains("Skeleton"));
        Strings.setLang(Strings.ZH);
    }
}
