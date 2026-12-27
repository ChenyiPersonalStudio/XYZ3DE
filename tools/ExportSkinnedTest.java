import cn.cyps.xyz3d.editor.EditorView;
import cn.cyps.xyz3d.editor.PrimitiveData;
import cn.cyps.xyz3d.editor.SceneModel;
import cn.cyps.xyz3d.editor.SceneObject;
import cn.cyps.xyz3d.editor.Skeleton;
import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import sun.misc.Unsafe;

/**
 * v0.16：模型导出的网格遍历必须带出「当前蒙皮姿态」。
 * 用 Unsafe 跳过 EditorView 构造（不启动 GL），直接驱动 visitExportMeshes。
 * 运行：java -cp "$OUT:$APP_CLASSES:$ANDROID_JAR" ExportSkinnedTest
 */
public final class ExportSkinnedTest {
    static Unsafe U;
    static int pass = 0, fail = 0;

    static void check(String name, boolean ok) {
        if (ok) { pass++; System.out.println("  PASS " + name); }
        else { fail++; System.out.println("  FAIL " + name); }
    }

    static EditorView newView(SceneModel m) throws Exception {
        EditorView ev = (EditorView) U.allocateInstance(EditorView.class);
        Field f = EditorView.class.getDeclaredField("model");
        f.setAccessible(true);
        f.set(ev, m);
        return ev;
    }

    static MeshData makeMesh() {
        return PrimitiveData.capsule(0.26f, 1.7f, 10);
    }

    static boolean samePos(MeshData a, MeshData b, float eps) {
        if (a == null || b == null) return false;
        if (a.pos == null || b.pos == null) return false;
        if (a.pos.length != b.pos.length) return false;
        for (int i = 0; i < a.pos.length; i++) {
            if (Math.abs(a.pos[i] - b.pos[i]) > eps) return false;
        }
        return true;
    }

    static boolean differsPos(MeshData a, MeshData b, float eps) {
        if (a == null || b == null || a.pos == null || b.pos == null) return false;
        if (a.pos.length != b.pos.length) return true;
        for (int i = 0; i < a.pos.length; i++) {
            if (Math.abs(a.pos[i] - b.pos[i]) > eps) return true;
        }
        return false;
    }

    public static void main(String[] args) throws Exception {
        Field uf = Unsafe.class.getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        U = (Unsafe) uf.get(null);

        // 1) 带骨架 + 非零姿态：导出的是当前姿态；与 rig.deform(rest) 一致
        SceneModel m = new SceneModel();
        SceneObject rigged = new SceneObject(1, "Rigged", SceneObject.TYPE_CUSTOM);
        rigged.mesh = makeMesh();
        rigged.meshVersion = 1;
        rigged.rig = Skeleton.chain(rigged.mesh, 3);
        rigged.rig.bones.get(1).poseRot = new Vec3(35f, 10f, 0f);
        rigged.rig.bones.get(2).poseRot = new Vec3(-20f, 15f, 5f);
        rigged.skinnedMesh = rigged.rig.deform(rigged.mesh);
        rigged.rigPoseVersion = 1;
        m.objects.add(rigged);
        // poseRot 变了但缓存故意不刷新：导出也不该依赖缓存
        rigged.rig.bones.get(1).poseRot = new Vec3(55f, 20f, 0f);
        MeshData expected = rigged.rig.deform(rigged.mesh);

        SceneObject plain = new SceneObject(2, "Plain", SceneObject.TYPE_CUSTOM);
        plain.mesh = PrimitiveData.capsule(0.20f, 1.0f, 8);
        plain.meshVersion = 1;
        m.objects.add(plain);

        final List<String> names = new ArrayList<String>();
        final List<MeshData> meshOut = new ArrayList<MeshData>();
        EditorView ev = newView(m);
        int n = ev.visitExportMeshes(new EditorView.MeshVisitor() {
            @Override public void visit(String name, MeshData mesh, cn.cyps.xyz3d.engine.Mat4 world) {
                names.add(name); meshOut.add(mesh);
            }
        });
        check("遍历两个物体", n == 2 && names.size() == 2);
        check("有骨架物体名字", names.get(0).equals("Rigged"));
        check("有骨架物体导出当前姿态 = rig.deform(rest)", samePos(meshOut.get(0), expected, 1e-4f));
        check("有骨架物体姿态确实改变了几何", differsPos(meshOut.get(0), rigged.mesh, 1e-3f));
        check("有骨架物体不依赖过期的 skinnedMesh 缓存",
                differsPos(meshOut.get(0), rigged.skinnedMesh, 1e-3f));
        check("无骨架物体输出 rest 网格（同一份数据）", meshOut.get(1) == plain.mesh);
        check("拓扑（三角形数）不变", meshOut.get(0).triangleCount() == rigged.mesh.triangleCount());
        check("UV 保留", (meshOut.get(0).uv == null) == (rigged.mesh.uv == null));

        // 2) 绑定姿态（poseRot 全 0）：导出与 rest 一致
        SceneModel m2 = new SceneModel();
        SceneObject a = new SceneObject(1, "Rest", SceneObject.TYPE_CUSTOM);
        a.mesh = makeMesh();
        a.meshVersion = 1;
        a.rig = Skeleton.chain(a.mesh, 2);
        m2.objects.add(a);
        final List<MeshData> out2 = new ArrayList<MeshData>();
        EditorView ev2 = newView(m2);
        ev2.visitExportMeshes(new EditorView.MeshVisitor() {
            @Override public void visit(String name, MeshData mesh, cn.cyps.xyz3d.engine.Mat4 world) {
                out2.add(mesh);
            }
        });
        check("绑定姿态导出与 rest 一致", samePos(out2.get(0), a.mesh, 1e-4f));

        System.out.println("----------------------------------------");
        System.out.println("合计: PASS " + pass + " / FAIL " + fail);
        if (fail > 0) System.exit(1);
        System.out.println("全部通过");
    }
}
