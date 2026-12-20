import cn.cyps.xyz3d.editor.EditMesh;
import cn.cyps.xyz3d.editor.SceneModel;
import cn.cyps.xyz3d.editor.SceneObject;
import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * v0.13 场景 JSON 的 UV 往返测试（桌面 JVM，依赖 android-all 的 org.json）。
 *
 * 覆盖：有 UV 写 "uv" / 旧工程无 uv 照常读 / 长度不符忽略 / 4 位小数精度 /
 * 无 UV 网格不写 uv（旧格式不变）/ 越界 tiling UV 保留 / 编辑操作丢 UV 的可接受行为。
 */
public final class SceneUvTest {
    static int pass = 0, fail = 0;

    static void check(String what, boolean ok) {
        if (ok) { pass++; System.out.println("PASS  " + what); }
        else { fail++; System.out.println("FAIL  " + what); }
    }

    static boolean close(float a, float b, float tol) { return Math.abs(a - b) <= tol; }

    public static void main(String[] args) {
        try { run(); } catch (Throwable t) { fail++; System.out.println("FAIL  exception " + t); t.printStackTrace(System.out); }
        System.out.println("合计: PASS " + pass + " / FAIL " + fail);
        if (fail > 0) System.exit(1);
    }

    static void run() {
        // 1) 有 UV 的网格：toJson 写 "uv"，fromJson 读回后逐角一致
        MeshData quad = uvQuad();
        SceneModel m = new SceneModel();
        SceneObject o = m.addCustom(quad);
        o.name = "UV 四边形";
        String json = m.toJson();
        check("1 toJson 的 mesh 里含 uv 字段", json.contains("\"uv\":["));
        SceneModel r = new SceneModel();
        check("1 有 UV 的场景 fromJson 成功", r.fromJson(json));
        SceneObject ro = r.byId(o.id);
        check("1 找到物体且网格存在", ro != null && ro.mesh != null);
        MeshData rm = ro == null ? null : ro.mesh;
        check("1 回读网格有 UV", rm != null && rm.hasUv() && rm.uv != null);
        check("1 回读 uv 长度 = tri.length * 2", rm != null && rm.uv != null && rm.uv.length == rm.tri.length * 2);
        if (rm != null && rm.uv != null) {
            check("1 回读 uv 长度 = 12", rm.uv.length == 12);
            boolean same = true;
            for (int i = 0; i < quad.uv.length && i < rm.uv.length; i++) {
                if (!close(rm.uv[i], quad.uv[i], 1e-3f)) same = false;
            }
            check("1 uv 逐角往返一致（误差 < 1e-3）", same);
            check("1 回读位置与索引不变（顶点 4 / 三角形 2 / 索引相同）",
                    rm.vertexCount() == 4 && rm.triangleCount() == 2
                            && rm.tri.length == quad.tri.length);
            boolean posSame = rm.pos.length == quad.pos.length;
            if (posSame) {
                for (int i = 0; i < quad.pos.length; i++) {
                    if (!close(rm.pos[i], quad.pos[i], 1e-3f)) posSame = false;
                }
            }
            check("1 回读顶点位置一致", posSame);
        }

        // 2) 4 位小数精度：写出去四舍五入到 4 位，读回误差 < 1e-4
        float[] tricky = { 0.123456f, 0.987654f, -0.5f, 2.25f, 0.00004f, 1.234567f };
        MeshData tri = new MeshData(new float[] { 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f },
                new short[] { 0, 1, 2 }, tricky);
        SceneModel p = new SceneModel();
        p.addCustom(tri).name = "精度";
        String pj = p.toJson();
        // 注意：JSON 里存的是取整后的 float 再转 double，字符串可能带二进制尾数（与 pos 字段同一写法）；
        // 这里验证"原始 6 位小数没被原样写进去"，具体数值精度由下面的回读 near 断言把关
        check("2 JSON 里 uv 已按 4 位小数取整（未写入原始 6 位小数）",
                !pj.contains("0.123456") && !pj.contains("0.987654") && !pj.contains("1.234567"));
        boolean rounded = false;
        try {
            JSONObject root = new JSONObject(pj);
            JSONArray ua = root.getJSONArray("objects").getJSONObject(0)
                    .getJSONObject("mesh").getJSONArray("uv");
            rounded = ua.length() == 6
                    && Math.abs(ua.getDouble(0) - 0.1235) < 1e-4
                    && Math.abs(ua.getDouble(1) - 0.9877) < 1e-4
                    && Math.abs(ua.getDouble(5) - 1.2346) < 1e-4;
        } catch (Throwable t) {
            rounded = false;
        }
        check("2 JSON 里的 uv 数值是 4 位小数取整后的值", rounded);
        SceneModel pr = new SceneModel();
        check("2 精度场景可回读", pr.fromJson(pj));
        MeshData pm = pr.objects.isEmpty() ? null : pr.objects.get(0).mesh;
        check("2 回读有 UV", pm != null && pm.hasUv() && pm.uv != null && pm.uv.length == 6);
        if (pm != null && pm.uv != null && pm.uv.length == 6) {
            near("2 0.123456 → 0.1235", pm.uv[0], 0.1235f, 1e-5f);
            near("2 0.987654 → 0.9877", pm.uv[1], 0.9877f, 1e-5f);
            near("2 负 uv -0.5 保留", pm.uv[2], -0.5f, 1e-5f);
            near("2 tiling uv 2.25 保留", pm.uv[3], 2.25f, 1e-5f);
            near("2 0.00004 → 0.0（4 位小数下舍入）", pm.uv[4], 0f, 1e-5f);
            near("2 1.234567 → 1.2346", pm.uv[5], 1.2346f, 1e-5f);
        }

        // 3) 无 UV 的网格：不写 "uv"（旧格式不变），旧工程照常打开且 hasUv=false
        MeshData plain = new MeshData(new float[] { 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f },
                new short[] { 0, 1, 2 });
        SceneModel n = new SceneModel();
        n.addCustom(plain).name = "无 UV";
        String nj = n.toJson();
        check("3 无 UV 网格的 JSON 不写 uv 字段", !nj.contains("\"uv\""));
        SceneModel nr = new SceneModel();
        check("3 无 UV 场景可回读", nr.fromJson(nj));
        MeshData nm = nr.objects.isEmpty() ? null : nr.objects.get(0).mesh;
        check("3 无 UV 回读 mesh 存在且 hasUv=false", nm != null && !nm.hasUv() && nm.uv == null);
        check("3 无 UV 回读三角形数 = 1", nm != null && nm.triangleCount() == 1 && nm.vertexCount() == 3);

        // 4) 旧工程 JSON（mesh 只有 pos/tri）：照常打开，uv=null
        String oldJson = "{\"version\":2,\"objects\":[{\"id\":1,\"name\":\"旧模型\",\"type\":4,"
                + "\"pos\":[0,0,0],\"rot\":[0,0,0],\"scale\":[1,1,1],\"color\":[1,1,1],\"mat\":0,"
                + "\"mesh\":{\"pos\":[0,0,0,1,0,0,0,1,0],\"tri\":[0,1,2]}}]}";
        SceneModel or = new SceneModel();
        check("4 旧工程 JSON 可读", or.fromJson(oldJson));
        MeshData om = or.objects.isEmpty() ? null : or.objects.get(0).mesh;
        check("4 旧工程网格无 UV（uv=null）", om != null && !om.hasUv() && om.uv == null);
        check("4 旧工程网格 pos/tri 正常", om != null && om.vertexCount() == 3
                && om.triangleCount() == 1 && om.tri[0] == 0 && om.tri[1] == 1 && om.tri[2] == 2);

        // 5) uv 长度不符（太短 / 太长）：忽略 uv 但网格照常加载
        String badShort = "{\"version\":2,\"objects\":[{\"id\":1,\"name\":\"短\",\"type\":4,"
                + "\"pos\":[0,0,0,1,0,0,0,1,0],\"rot\":[0,0,0],\"scale\":[1,1,1],\"color\":[1,1,1],"
                + "\"mesh\":{\"pos\":[0,0,0,1,0,0,0,1,0],\"tri\":[0,1,2],\"uv\":[0.5,0.5]}}]}";
        SceneModel bs = new SceneModel();
        check("5 uv 太短的场景仍可读", bs.fromJson(badShort));
        MeshData bsm = bs.objects.isEmpty() ? null : bs.objects.get(0).mesh;
        check("5 uv 长度不符（2 != 6）被忽略：网格保留、无 UV",
                bsm != null && bsm.triangleCount() == 1 && !bsm.hasUv() && bsm.uv == null);

        String badLong = "{\"version\":2,\"objects\":[{\"id\":1,\"name\":\"长\",\"type\":4,"
                + "\"pos\":[0,0,0,1,0,0,0,1,0],\"rot\":[0,0,0],\"scale\":[1,1,1],\"color\":[1,1,1],"
                + "\"mesh\":{\"pos\":[0,0,0,1,0,0,0,1,0],\"tri\":[0,1,2],\"uv\":[0,0,1,0,0,1,1,1]}}]}";
        SceneModel bl = new SceneModel();
        check("5 uv 太长的场景仍可读", bl.fromJson(badLong));
        MeshData blm = bl.objects.isEmpty() ? null : bl.objects.get(0).mesh;
        check("5 uv 长度不符（8 != 6）被忽略：网格保留、无 UV",
                blm != null && blm.triangleCount() == 1 && !blm.hasUv() && blm.uv == null);

        // 6) uv 字段为 null / 非数组 / 含非数字：不崩、不误用
        String nullUv = "{\"version\":2,\"objects\":[{\"id\":1,\"name\":\"空\",\"type\":4,"
                + "\"pos\":[0,0,0,1,0,0,0,1,0],\"rot\":[0,0,0],\"scale\":[1,1,1],\"color\":[1,1,1],"
                + "\"mesh\":{\"pos\":[0,0,0,1,0,0,0,1,0],\"tri\":[0,1,2],\"uv\":null}}]}";
        SceneModel nu = new SceneModel();
        check("6 uv=null 的场景可读", nu.fromJson(nullUv));
        MeshData num = nu.objects.isEmpty() ? null : nu.objects.get(0).mesh;
        check("6 uv=null 当作无 UV", num != null && !num.hasUv() && num.uv == null);

        String strUv = "{\"version\":2,\"objects\":[{\"id\":1,\"name\":\"坏\",\"type\":4,"
                + "\"pos\":[0,0,0,1,0,0,0,1,0],\"rot\":[0,0,0],\"scale\":[1,1,1],\"color\":[1,1,1],"
                + "\"mesh\":{\"pos\":[0,0,0,1,0,0,0,1,0],\"tri\":[0,1,2],\"uv\":\"oops\"}}]}";
        SceneModel su = new SceneModel();
        check("6 uv 不是数组时场景仍可读", su.fromJson(strUv));
        MeshData sum = su.objects.isEmpty() ? null : su.objects.get(0).mesh;
        check("6 uv 不是数组当作无 UV", sum != null && !sum.hasUv() && sum.uv == null);

        // 7) 多物体：一个带 UV、一个不带 UV，各自往返互不影响
        SceneModel multi = new SceneModel();
        SceneObject uo = multi.addCustom(quad);
        uo.name = "带 UV";
        SceneObject po = multi.addCustom(plain);
        po.name = "不带 UV";
        String mj = multi.toJson();
        SceneModel mr = new SceneModel();
        check("7 多物体场景可回读", mr.fromJson(mj));
        SceneObject mro1 = mr.byId(uo.id);
        SceneObject mro2 = mr.byId(po.id);
        check("7 第一个物体有 UV", mro1 != null && mro1.mesh != null && mro1.mesh.hasUv());
        check("7 第二个物体无 UV", mro2 != null && mro2.mesh != null && !mro2.mesh.hasUv());
        check("7 两个物体数 = 2", mr.objects.size() == 2);

        // 8) 编辑操作丢 UV 是可接受行为（uv=null，保存后不再写 uv；贴图回退三平面）
        MeshData moved = EditMesh.moveVertices(quad, new int[] { 0 }, new Vec3(0.1f, 0f, 0f));
        check("8 编辑（拖点）产生的新网格不保留 UV", moved != null && !moved.hasUv() && moved.uv == null);
        SceneModel em = new SceneModel();
        em.addCustom(moved).name = "拖点后";
        String ej = em.toJson();
        check("8 拖点后的网格保存不写 uv", !ej.contains("\"uv\""));
    }

    /** 单位四边形（4 顶点 / 2 三角形），每角 UV 左上原点。 */
    static MeshData uvQuad() {
        float[] pos = { 0f, 0f, 0f, 1f, 0f, 0f, 1f, 1f, 0f, 0f, 1f, 0f };
        short[] tri = { 0, 1, 2, 0, 2, 3 };
        float[] uv = { 0f, 0f, 1f, 0f, 1f, 1f, 0f, 0f, 1f, 1f, 0f, 1f };
        return new MeshData(pos, tri, uv);
    }

    static void near(String what, float actual, float expected, float tol) {
        if (Math.abs(actual - expected) <= tol) {
            pass++;
            System.out.println("PASS  " + what);
        } else {
            fail++;
            System.out.println("FAIL  " + what + "（实际 " + actual + "，期望 " + expected
                    + " ± " + tol + "）");
        }
    }
}
