package cn.cyps.xyz3d.editor;

import android.graphics.Color;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;

/**
 * 编辑器的场景数据：一串物体 + 当前选中项。
 * 不碰 GL、不碰 UI —— 只负责"数据怎么变"，这样逻辑能单独看懂和测试。
 */
public final class SceneModel {

    public final List<SceneObject> objects = new ArrayList<>();
    public int selectedId = -1;
    private int nextId = 1;

    /** 动画全局设置（v0.11）：总时长（秒）/ 帧率 / 是否循环；没有关键帧时也存着 */
    public float animDuration = 5f;
    public int animFps = 30;
    public boolean animLoop = true;

    /** 相机动画轨道（v0.12）：yaw/pitch/distance/target 关键帧；null = 没相机动画 */
    public CameraTrack cameraAnim;

    /** 骨架 JSON（v0.14）读取时允许的最大骨骼数；超过就整份忽略（坏文件/恶意文件防卡死） */
    private static final int MAX_RIG_BONES = 64;

    private static final int[] DEFAULT_COLORS = {
            0xD8FF3E, // 荧光绿
            0xF3F0E8, // 米白
            0x7E8896, // 钢灰
    };

    public SceneObject byId(int id) {
        for (int i = 0; i < objects.size(); i++) {
            if (objects.get(i).id == id) return objects.get(i);
        }
        return null;
    }

    public SceneObject selected() {
        return byId(selectedId);
    }

    public int indexOfSelected() {
        for (int i = 0; i < objects.size(); i++) {
            if (objects.get(i).id == selectedId) return i;
        }
        return -1;
    }

    /** 新建内置原语：放在原点略上方，自动选一个默认色，避免所有东西同色看不出来 */
    public SceneObject add(int type) {
        SceneObject o = new SceneObject(nextId++, SceneObject.typeName(type) + "-" + nextId, type);
        o.position = new Vec3(0f, type == SceneObject.TYPE_PLANE ? 0.02f : 0.6f, 0f);
        if (type == SceneObject.TYPE_PLANE) o.material = 1; // 地面默认棋盘
        int rgb = DEFAULT_COLORS[(nextId - 1) % DEFAULT_COLORS.length];
        o.color = rgbToVec(rgb);
        objects.add(o);
        selectedId = o.id;
        return o;
    }

    /** 新建一个"自己造出来的模型"（旋转体 / 挤出过的网格） */
    public SceneObject addCustom(MeshData mesh) {
        SceneObject o = new SceneObject(nextId++, "模型-" + nextId, SceneObject.TYPE_CUSTOM);
        o.mesh = mesh;
        o.meshVersion = 1;
        o.position = new Vec3(0f, 0f, 0f);
        o.color = rgbToVec(DEFAULT_COLORS[(nextId - 1) % DEFAULT_COLORS.length]);
        objects.add(o);
        selectedId = o.id;
        return o;
    }

    public SceneObject duplicateSelected() {
        SceneObject src = selected();
        if (src == null) return null;
        SceneObject o = src.copy();
        o.id = nextId++;
        o.name = src.name + "-副本";
        o.position = new Vec3(src.position.x + 1f, src.position.y, src.position.z + 1f);
        objects.add(o);
        selectedId = o.id;
        return o;
    }

    public boolean deleteSelected() {
        SceneObject src = selected();
        if (src == null) return false;
        objects.remove(src);
        selectedId = objects.isEmpty() ? -1 : objects.get(objects.size() - 1).id;
        return true;
    }

    public void clear() {
        objects.clear();
        selectedId = -1;
        nextId = 1;
        animDuration = 5f;
        animFps = 30;
        animLoop = true;
        cameraAnim = null;
    }

    /* ---------------------------------------------------------------- 撤销快照（v0.16） */

    /**
     * 场景快照：物体顺序 + 选中项 + 下一个物体 id。
     * 物体是轻量副本（SceneObject.snapshotCopy：mesh/texture/anim/rig/rigAnim 共享引用），
     * 不含动画全局设置与相机轨道（它们归 AnimHistory 管，不随场景撤销回退）。
     */
    public static final class Snapshot {
        /** 快照时刻的场景物体（顺序即列表顺序）；每项都是 snapshotCopy 的轻量副本 */
        public final ArrayList<SceneObject> objects;
        /** 快照时刻的选中物体 id（-1 = 无选中） */
        public final int selectedId;
        /** 快照时刻的下一个可用 id，恢复时一并还原，避免撤销后新增物体 id 撞车 */
        public final int nextId;

        Snapshot(ArrayList<SceneObject> objects, int selectedId, int nextId) {
            this.objects = objects;
            this.selectedId = selectedId;
            this.nextId = nextId;
        }
    }

    /** 当前场景的轻量快照（v0.16 撤销/重做）；不修改场景，也不碰动画全局设置 */
    public Snapshot snapshot() {
        ArrayList<SceneObject> list = new ArrayList<>(objects.size());
        for (int i = 0; i < objects.size(); i++) {
            SceneObject o = objects.get(i);
            if (o != null) list.add(o.snapshotCopy());
        }
        return new Snapshot(list, selectedId, nextId);
    }

    /** 下一个将分配的物体 id（撤销/重做快照用） */
    public int nextId() {
        return nextId;
    }

    /** 恢复下一个物体 id（下限 1）；恢复场景快照时用，避免 id 复用撞车 */
    public void setNextId(int value) {
        nextId = Math.max(1, value);
    }

    /** 初始示例场景：让人一打开就有东西可看，而不是空白不知从哪开始 */
    public void buildDefaultScene() {
        clear();
        SceneObject ground = new SceneObject(nextId++, "地面", SceneObject.TYPE_PLANE);
        ground.position = new Vec3(0f, 0f, 0f);
        ground.scale = new Vec3(14f, 1f, 14f);
        ground.color = new Vec3(0.16f, 0.17f, 0.19f);
        ground.material = 1; // 地面用棋盘：有点纹理，空间感立刻不一样
        objects.add(ground);

        // 一个「自己造出来的」旋转体：一打开就能看到建模能做什么，不是只有方块和球
        MeshData vase = EditMesh.lathe(
                new float[] { 0f, 0.34f, 0.44f, 0.28f, 0.24f, 0.30f, 0f },
                new float[] { 0f, 0f, 0.34f, 0.72f, 0.92f, 1.04f, 1.04f }, 28);
        SceneObject vaseObj = null;
        if (vase.triangleCount() > 0) {
            vaseObj = addCustom(vase);
            vaseObj.name = "花瓶";
            vaseObj.color = rgbToVec(0x39C0B9);
        }

        SceneObject cube = add(SceneObject.TYPE_CUBE);
        cube.position = new Vec3(1.9f, 0.6f, 0.5f);

        SceneObject cyl = add(SceneObject.TYPE_CYLINDER);
        cyl.position = new Vec3(-1.9f, 0.6f, -0.5f);

        // 默认选中方块：一个面正好 2 个三角形，第一次进建模模式就能看到「整片选面 + 挤出」
        selectedId = cube.id;
        if (vaseObj != null) vaseObj.name = "花瓶（旋转体）";
    }

    /* ---------------------------------------------------------------- JSON */

    public String toJson() {
        try {
            JSONObject root = new JSONObject();
            root.put("version", 2);
            JSONArray arr = new JSONArray();
            for (int i = 0; i < objects.size(); i++) {
                SceneObject o = objects.get(i);
                JSONObject j = new JSONObject();
                j.put("id", o.id);
                j.put("name", o.name);
                j.put("type", o.type);
                j.put("pos", toArray(o.position));
                j.put("rot", toArray(o.rotation));
                j.put("scale", toArray(o.scale));
                j.put("color", toArray(o.color));
                j.put("mat", o.material);
                // 贴图只存文件名：图片本体在 App 私有 files/textures/ 下，JSON 不塞二进制
                if (o.textureName != null && o.textureName.length() > 0) j.put("tex", o.textureName);
                if (o.anim != null && !o.anim.isEmpty()) j.put("anim", animToJson(o.anim));
                if (o.mesh != null) {
                    j.put("mesh", meshToJson(o.mesh));
                    // v0.14：骨架随 mesh 才写（无 mesh 写 rig 没意义，读取端也会忽略）。
                    // 权重不合法/不完整时只写空权重 + n=0，读取端会保留 bones、清空绑定。
                    if (o.rig != null && !o.rig.bones.isEmpty() && o.rig.bones.size() <= MAX_RIG_BONES) {
                        j.put("rig", rigToJson(o.rig, o.mesh.vertexCount()));
                        if (o.rigAnim != null && !o.rigAnim.isEmpty()) {
                            JSONArray ra = rigAnimToJson(o.rigAnim, o.rig.bones.size());
                            if (ra != null) j.put("rigAnim", ra);
                        }
                    }
                }
                arr.put(j);
            }
            root.put("objects", arr);
            JSONObject anim = new JSONObject();
            anim.put("duration", (double) animDuration);
            anim.put("fps", animFps);
            anim.put("loop", animLoop);
            if (cameraAnim != null && !cameraAnim.isEmpty()) anim.put("cam", camToJson(cameraAnim));
            root.put("anim", anim);
            return root.toString();
        } catch (JSONException e) {
            return "{}";
        }
    }

    public boolean fromJson(String text) {
        try {
            JSONObject root = new JSONObject(text);
            JSONArray arr = root.optJSONArray("objects");
            if (arr == null) return false;
            // 动画全局设置：旧场景没有 anim 字段就按默认（5 秒 / 30fps / 循环）
            JSONObject animRoot = root.optJSONObject("anim");
            float dur = 5f;
            int fps = 30;
            boolean loop = true;
            if (animRoot != null) {
                dur = (float) animRoot.optDouble("duration", 5.0);
                fps = animRoot.optInt("fps", 30);
                loop = animRoot.optBoolean("loop", true);
            }
            if (!(dur > 0f) || dur > 600f) dur = 5f;
            if (fps < 1 || fps > 120) fps = 30;
            CameraTrack camTrack = camFromJson(animRoot == null ? null : animRoot.optJSONArray("cam"));
            List<SceneObject> parsed = new ArrayList<>();
            int maxId = 0;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject j = arr.getJSONObject(i);
                SceneObject o = new SceneObject(j.optInt("id", i + 1), j.optString("name", "物体"), j.optInt("type", 0));
                o.position = toVec(j.optJSONArray("pos"), o.position);
                o.rotation = toVec(j.optJSONArray("rot"), o.rotation);
                o.scale = toVec(j.optJSONArray("scale"), o.scale);
                o.color = toVec(j.optJSONArray("color"), o.color);
                // v0.5 及更早的存档没有 mat：地面自动补棋盘，其它默认素色
                o.material = j.has("mat") ? j.optInt("mat", 0)
                        : (o.type == SceneObject.TYPE_PLANE ? 1 : 0);
                // v0.10 起有 tex：只存名字，图片由界面层按名字去 files/textures/ 读
                String texName = j.optString("tex", null);
                if (texName != null && texName.length() > 0) o.textureName = texName;
                AnimTrack track = animFromJson(j.optJSONArray("anim"));
                if (track != null && !track.isEmpty()) o.anim = track;
                MeshData mesh = meshFromJson(j.optJSONObject("mesh"));
                if (mesh != null) {
                    o.mesh = mesh;
                    o.meshVersion = 1;
                    // v0.14：可选骨架。无 mesh / bones 空 / bones > 64 / 结构非法 → 忽略 rig（rig/rigAnim 保持 null）。
                    Skeleton rig = rigFromJson(j.optJSONObject("rig"), mesh);
                    if (rig != null) {
                        o.rig = rig;
                        RigAnim ra = rigAnimFromJson(j.optJSONArray("rigAnim"), rig.bones.size());
                        if (ra != null && !ra.isEmpty()) o.rigAnim = ra;
                        // 保存的静态姿态立刻生效：deform 一次填好瞬态蒙皮结果（旧工程不走这里，零额外开销）
                        o.skinnedMesh = rig.deform(mesh);
                        o.rigPoseVersion = 1;
                    }
                }
                parsed.add(o);
                maxId = Math.max(maxId, o.id);
            }
            objects.clear();
            objects.addAll(parsed);
            animDuration = dur;
            animFps = fps;
            animLoop = loop;
            cameraAnim = camTrack;
            nextId = maxId + 1;
            selectedId = objects.isEmpty() ? -1 : objects.get(0).id;
            return true;
        } catch (JSONException e) {
            return false;
        }
    }

    private static JSONArray animToJson(AnimTrack track) {
        JSONArray arr = new JSONArray();
        for (int i = 0; i < track.keys.size(); i++) {
            AnimTrack.Key k = track.keys.get(i);
            JSONObject j = new JSONObject();
            try {
                j.put("t", (double) (Math.round(k.t * 1000f) / 1000f));
                j.put("p", toArray(k.pos));
                j.put("r", toArray(k.rot));
                j.put("s", toArray(k.scale));
                j.put("e", k.ease);
            } catch (JSONException ignored) {
                // put 实际不会失败，兜住受检异常
            }
            arr.put(j);
        }
        return arr;
    }

    private static AnimTrack animFromJson(JSONArray arr) {
        if (arr == null || arr.length() == 0) return null;
        AnimTrack track = new AnimTrack();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject j = arr.optJSONObject(i);
            if (j == null) continue;
            float t = (float) j.optDouble("t", -1.0);
            if (!(t >= 0f) || t > 600f) continue;
            Vec3 p = vecOrNull(j.optJSONArray("p"));
            Vec3 r = vecOrNull(j.optJSONArray("r"));
            Vec3 s = vecOrNull(j.optJSONArray("s"));
            if (p == null || r == null || s == null) continue;
            int ease = j.optInt("e", AnimTrack.EASE_SMOOTH);
            if (ease < 0 || ease > 2) ease = AnimTrack.EASE_SMOOTH;
            track.putKey(t, p, r, s, ease);
        }
        return track;
    }

    private static JSONArray camToJson(CameraTrack track) {
        JSONArray arr = new JSONArray();
        for (int i = 0; i < track.keys.size(); i++) {
            CameraTrack.Key k = track.keys.get(i);
            JSONObject j = new JSONObject();
            try {
                j.put("t", (double) (Math.round(k.t * 1000f) / 1000f));
                j.put("y", (double) k.yaw);
                j.put("p", (double) k.pitch);
                j.put("d", (double) k.distance);
                j.put("g", toArray(k.target));
                j.put("e", k.ease);
            } catch (JSONException ignored) {
                // put 实际不会失败，兜住受检异常
            }
            arr.put(j);
        }
        return arr;
    }

    private static CameraTrack camFromJson(JSONArray arr) {
        if (arr == null || arr.length() == 0) return null;
        CameraTrack track = new CameraTrack();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject j = arr.optJSONObject(i);
            if (j == null) continue;
            float t = (float) j.optDouble("t", -1.0);
            if (!(t >= 0f) || t > 600f) continue;
            float yaw = (float) j.optDouble("y", 0.7);
            float pitch = (float) j.optDouble("p", 0.42);
            float dist = (float) j.optDouble("d", 10.0);
            if (!(dist > 0.05f) || dist > 500f) dist = 10.0f;
            Vec3 target = vecOrNull(j.optJSONArray("g"));
            if (target == null) continue;
            int ease = j.optInt("e", AnimTrack.EASE_SMOOTH);
            if (ease < 0 || ease > 2) ease = AnimTrack.EASE_SMOOTH;
            track.putKey(t, yaw, pitch, dist, target, ease);
        }
        return track;
    }

    private static JSONObject meshToJson(MeshData mesh) {
        JSONObject j = new JSONObject();
        JSONArray pos = new JSONArray();
        JSONArray tri = new JSONArray();
        // v0.13：有 UV 才写 "uv" 字段（每角 2 个 float，左上原点），旧工程/无 UV 网格照旧不写
        JSONArray uv = mesh.hasUv() ? new JSONArray() : null;
        try {
            for (int i = 0; i < mesh.pos.length; i++) {
                // 焊接精度是 1/4096，这里保留 4 位小数足够，还能让 JSON 小很多
                pos.put((double) (Math.round(mesh.pos[i] * 10000f) / 10000f));
            }
            for (int i = 0; i < mesh.tri.length; i++) tri.put((int) mesh.tri[i]);
            if (uv != null) {
                for (int i = 0; i < mesh.uv.length; i++) {
                    uv.put((double) (Math.round(mesh.uv[i] * 10000f) / 10000f));
                }
            }
        } catch (JSONException ignored) {
            // put(double)/put(int) 实际不会失败，编译器要求捕获而已
        }
        try {
            j.put("pos", pos);
            j.put("tri", tri);
            if (uv != null) j.put("uv", uv);
        } catch (JSONException ignored) {
            // 同上
        }
        return j;
    }

    private static MeshData meshFromJson(JSONObject j) {
        if (j == null) return null;
        JSONArray pa = j.optJSONArray("pos");
        JSONArray ta = j.optJSONArray("tri");
        if (pa == null || ta == null) return null;
        if (pa.length() < 9 || ta.length() < 3) return null;
        if (pa.length() % 3 != 0 || ta.length() % 3 != 0) return null;
        float[] pos = new float[pa.length()];
        for (int i = 0; i < pos.length; i++) pos[i] = (float) pa.optDouble(i, 0);
        short[] tri = new short[ta.length()];
        int maxIndex = -1;
        for (int i = 0; i < tri.length; i++) {
            int v = ta.optInt(i, 0);
            if (v < 0 || v > 65535) return null;
            tri[i] = (short) v;
            if (v > maxIndex) maxIndex = v;
        }
        if (maxIndex >= pos.length / 3) return null; // 索引越界，说明文件坏了
        // v0.13：可选 uv（每角 2 个 float）。长度必须正好等于 tri.length * 2 才用；
        // 旧工程没有该字段、或长度不符的坏数据一律忽略（MeshData.uv = null，贴图回退三平面）
        JSONArray ua = j.optJSONArray("uv");
        float[] uv = null;
        if (ua != null && ua.length() == tri.length * 2) {
            uv = new float[ua.length()];
            for (int i = 0; i < uv.length; i++) uv[i] = (float) ua.optDouble(i, 0);
        }
        return new MeshData(pos, tri, uv);
    }

    /* ---------------------------------------------------------------- 骨架 JSON（v0.14） */

    /**
     * 写 rig（v0.14）：bones = [{"n":名字,"p":父下标,"r":[x,y,z],"q":[x,y,z]}, ...]，权重 = a/b/w/n。
     * 数值保留 4~5 位小数；内存里的 null 骨骼项写成原点根骨骼（行为等价，下标不错位）。
     * 权重不满足读取端不变量（或与网格顶点数不一致）时写空数组 + n=0：读取端保留 bones、清空绑定。
     */
    private static JSONObject rigToJson(Skeleton rig, int vertexCount) throws JSONException {
        JSONObject j = new JSONObject();
        JSONArray bones = new JSONArray();
        for (int i = 0; i < rig.bones.size(); i++) {
            Skeleton.Bone b = rig.bones.get(i);
            JSONObject bj = new JSONObject();
            if (b == null) {
                bj.put("n", "");
                bj.put("p", -1);
                bj.put("r", vecJson(Vec3.zero(), 10000f));
                bj.put("q", vecJson(Vec3.zero(), 10000f));
            } else {
                bj.put("n", b.name == null ? "" : b.name);
                bj.put("p", b.parent);
                bj.put("r", vecJson(b.restPos, 10000f));
                bj.put("q", vecJson(b.poseRot, 10000f));
            }
            bones.put(bj);
        }
        j.put("bones", bones);
        JSONArray a = new JSONArray();
        JSONArray bb = new JSONArray();
        JSONArray w = new JSONArray();
        int n = 0;
        if (bindingsSavable(rig, vertexCount)) {
            for (int i = 0; i < vertexCount; i++) {
                a.put(rig.boneA[i]);
                bb.put(rig.boneB[i]);
                w.put(weightForJson(rig.weightA[i]));
            }
            n = vertexCount;
        }
        j.put("a", a);
        j.put("b", bb);
        j.put("w", w);
        j.put("n", n);
        return j;
    }

    /** 权重是否能原样写进 JSON（读取端会按同一套不变量重新校验）。 */
    private static boolean bindingsSavable(Skeleton rig, int vertexCount) {
        int[] a = rig.boneA;
        int[] b = rig.boneB;
        float[] w = rig.weightA;
        if (a == null || b == null || w == null) return false;
        int bn = rig.bones.size();
        if (vertexCount <= 0 || rig.boundVertexCount != vertexCount
                || a.length != vertexCount || b.length != vertexCount || w.length != vertexCount) {
            return false;
        }
        for (int i = 0; i < vertexCount; i++) {
            int ai = a[i];
            int bi = b[i];
            float wi = w[i];
            if (ai < 0 || ai >= bn) return false;
            if (bi != -1 && (bi < 0 || bi >= bn || bi == ai)) return false;
            if (!isFinite(wi) || wi <= 0f || wi > 1f) return false;
            if (bi < 0 && wi != 1f) return false;
        }
        return true;
    }

    /**
     * 读 rig（v0.14）：无 mesh / bones 缺失、为空或超过 64 → 返回 null（整份忽略）。
     * bones 逐项读：n 缺失 → ""，p 缺失 → -1（越界/自引用留给 Skeleton 运行时按根处理），r/q 非法/缺失 → 零向量；
     * 数组里的非对象项保留为 null 骨骼（下标对齐不变）。
     * 权重按契约逐条校验：a/b/w 长度都 == 网格顶点数、n == 顶点数、a∈[0,bones)、
     * b==-1 或 (b∈[0,bones) 且 != a)、w 有限且在 (0,1]、b<0 ⇒ w==1；
     * 任一不满足 → 保留 bones、清空绑定（boneA/boneB/weightA 空数组、boundVertexCount=0；渲染等同 rest）。
     */
    private static Skeleton rigFromJson(JSONObject j, MeshData mesh) {
        if (j == null || mesh == null) return null;
        JSONArray ba = j.optJSONArray("bones");
        if (ba == null || ba.length() == 0 || ba.length() > MAX_RIG_BONES) return null;
        Skeleton rig = new Skeleton();
        for (int i = 0; i < ba.length(); i++) {
            JSONObject bj = ba.optJSONObject(i);
            if (bj == null) {
                rig.bones.add(null);
                continue;
            }
            Skeleton.Bone bone = new Skeleton.Bone();
            bone.name = bj.optString("n", "");
            bone.parent = bj.optInt("p", -1);
            bone.restPos = vecOrZero(bj.optJSONArray("r"));
            bone.poseRot = vecOrZero(bj.optJSONArray("q"));
            rig.bones.add(bone);
        }
        int bn = rig.bones.size();
        int vc = mesh.vertexCount();
        JSONArray aa = j.optJSONArray("a");
        JSONArray bb = j.optJSONArray("b");
        JSONArray wa = j.optJSONArray("w");
        double nd = j.optDouble("n", Double.NaN);
        boolean valid = aa != null && bb != null && wa != null
                && aa.length() == vc && bb.length() == vc && wa.length() == vc
                && isFinite(nd) && nd == (double) vc;
        int[] a = null;
        int[] b = null;
        float[] w = null;
        if (valid) {
            a = new int[vc];
            b = new int[vc];
            w = new float[vc];
            for (int i = 0; i < vc; i++) {
                double ad = aa.optDouble(i, Double.NaN);
                double bd = bb.optDouble(i, Double.NaN);
                double wd = wa.optDouble(i, Double.NaN);
                if (!isFinite(ad) || !isFinite(bd) || !isFinite(wd)) {
                    valid = false;
                    break;
                }
                int ai = (int) ad;
                int bi = (int) bd;
                if (ad != ai || bd != bi) { // 非整数下标/权重 → 非法
                    valid = false;
                    break;
                }
                if (ai < 0 || ai >= bn) {
                    valid = false;
                    break;
                }
                if (bi != -1 && (bi < 0 || bi >= bn || bi == ai)) {
                    valid = false;
                    break;
                }
                float wf = (float) wd;
                if (!isFinite(wf) || wf <= 0f || wf > 1f) {
                    valid = false;
                    break;
                }
                if (bi < 0 && wf != 1f) { // 无次骨骼时主权重必须为 1
                    valid = false;
                    break;
                }
                a[i] = ai;
                b[i] = bi;
                w[i] = wf;
            }
        }
        if (valid) {
            rig.boneA = a;
            rig.boneB = b;
            rig.weightA = w;
            rig.boundVertexCount = vc;
        }
        // valid == false：保留 bones、权重留在默认空数组 / boundVertexCount=0（渲染等同 rest，用户可重新绑定）
        return rig;
    }

    /**
     * 写 rigAnim（v0.14）：与骨骼下标对齐的数组，元素为 null（该骨无轨）或键数组 [{"t","r","e"}, ...]；
     * 截到 bones 数、去掉尾部 null；t/r 保留 4 位小数。没有任何轨道有键时返回 null（调用方不写该键）。
     */
    private static JSONArray rigAnimToJson(RigAnim anim, int boneCount) throws JSONException {
        int n = Math.min(anim.tracks.size(), boneCount);
        int last = -1;
        for (int i = 0; i < n; i++) {
            BoneTrack tr = anim.tracks.get(i);
            if (tr != null && !tr.isEmpty()) last = i;
        }
        if (last < 0) return null;
        JSONArray out = new JSONArray();
        for (int i = 0; i <= last; i++) {
            BoneTrack tr = anim.tracks.get(i);
            if (tr == null || tr.isEmpty()) {
                out.put(JSONObject.NULL);
                continue;
            }
            JSONArray keys = new JSONArray();
            for (int k = 0; k < tr.keys.size(); k++) {
                BoneTrack.Key key = tr.keys.get(k);
                JSONObject kj = new JSONObject();
                kj.put("t", roundDec(key.t, 10000f));
                kj.put("r", vecJson(key.rot, 10000f));
                kj.put("e", key.ease);
                keys.put(kj);
            }
            out.put(keys);
        }
        return out;
    }

    /**
     * 读 rigAnim（v0.14）：长度截到 bones.size()（数组可短）；元素 null / 非数组 → 该骨无轨；
     * 逐键跳过非法项（t 缺失/非有限/<0/>600，r 不完整或非有限）；e 缺失或不在 0..2 → 0（线性，未知 ease 按线性）；
     * 键数 0 的轨道视为 null；全部轨道都没有键 → 返回 null。
     */
    private static RigAnim rigAnimFromJson(JSONArray arr, int boneCount) {
        if (arr == null || arr.length() == 0 || boneCount <= 0) return null;
        RigAnim out = new RigAnim();
        int n = Math.min(arr.length(), boneCount);
        for (int i = 0; i < n; i++) {
            JSONArray ka = arr.optJSONArray(i);
            BoneTrack tr = null;
            if (ka != null && ka.length() > 0) {
                BoneTrack cand = new BoneTrack();
                for (int k = 0; k < ka.length(); k++) {
                    JSONObject kj = ka.optJSONObject(k);
                    if (kj == null) continue;
                    double td = kj.optDouble("t", Double.NaN);
                    if (!isFinite(td) || td < 0.0 || td > 600.0) continue;
                    Vec3 rot = finiteVecOrNull(kj.optJSONArray("r"));
                    if (rot == null) continue;
                    int ease = kj.optInt("e", -1);
                    if (ease < 0 || ease > 2) ease = AnimTrack.EASE_LINEAR;
                    cand.putKey((float) td, rot, ease);
                }
                if (!cand.isEmpty()) tr = cand;
            }
            out.tracks.add(tr);
        }
        return out.isEmpty() ? null : out;
    }

    /** 写 [x,y,z]：null → 零向量；非有限分量按 0；按 scale 取整（10000 → 4 位小数）。 */
    private static JSONArray vecJson(Vec3 v, float scale) throws JSONException {
        JSONArray a = new JSONArray();
        if (v == null) v = Vec3.zero();
        a.put(roundDec(v.x, scale));
        a.put(roundDec(v.y, scale));
        a.put(roundDec(v.z, scale));
        return a;
    }

    /** 取整到 1/scale 精度（4~5 位小数）；NaN/Inf → 0；极大值原样写（避免乘 scale 溢出）。 */
    private static double roundDec(float v, float scale) {
        if (!isFinite(v)) return 0.0;
        if (Math.abs(v) > 1e6f) return (double) v;
        return (double) (Math.round(v * scale) / scale);
    }

    /** 写权重：5 位小数；四舍五入到 0 时夹到 0.00001（保持 (0,1] 合法，读取端能通过校验）。 */
    private static double weightForJson(float w) {
        double r = roundDec(w, 100000f);
        if (r <= 0.0) r = 0.00001;
        if (r > 1.0) r = 1.0;
        return r;
    }

    /** 读 [x,y,z]：长度不足 / 任一非数字或非有限（含转 float 溢出）→ null。 */
    private static Vec3 finiteVecOrNull(JSONArray a) {
        if (a == null || a.length() < 3) return null;
        double x = a.optDouble(0, Double.NaN);
        double y = a.optDouble(1, Double.NaN);
        double z = a.optDouble(2, Double.NaN);
        if (!isFinite(x) || !isFinite(y) || !isFinite(z)) return null;
        float fx = (float) x;
        float fy = (float) y;
        float fz = (float) z;
        if (!isFinite(fx) || !isFinite(fy) || !isFinite(fz)) return null;
        return new Vec3(fx, fy, fz);
    }

    /** 读骨骼 r/q：非法 / 缺失 / 非有限一律按零向量（契约：r/q 非法按 0）。 */
    private static Vec3 vecOrZero(JSONArray a) {
        Vec3 v = finiteVecOrNull(a);
        return v == null ? Vec3.zero() : v;
    }

    private static boolean isFinite(float f) {
        return !Float.isNaN(f) && !Float.isInfinite(f);
    }

    private static boolean isFinite(double d) {
        return !Double.isNaN(d) && !Double.isInfinite(d);
    }

    private static JSONArray toArray(Vec3 v) {
        JSONArray a = new JSONArray();
        // put(double) 声明了受检异常，但写 double 实际不会失败；
        // 编译器要求必须捕获，这里兜住即可
        try {
            a.put((double) v.x);
            a.put((double) v.y);
            a.put((double) v.z);
        } catch (JSONException ignored) {
            // 不可能发生；真发生了也只会丢一个坐标，不该让整个保存失败
        }
        return a;
    }

    private static Vec3 vecOrNull(JSONArray a) {
        if (a == null || a.length() < 3) return null;
        return new Vec3((float) a.optDouble(0, 0), (float) a.optDouble(1, 0), (float) a.optDouble(2, 0));
    }

    private static Vec3 toVec(JSONArray a, Vec3 fallback) {
        if (a == null || a.length() < 3) return fallback;
        return new Vec3((float) a.optDouble(0, fallback.x),
                (float) a.optDouble(1, fallback.y),
                (float) a.optDouble(2, fallback.z));
    }

    public static Vec3 rgbToVec(int rgb) {
        return new Vec3(Color.red(rgb) / 255f, Color.green(rgb) / 255f, Color.blue(rgb) / 255f);
    }
}
