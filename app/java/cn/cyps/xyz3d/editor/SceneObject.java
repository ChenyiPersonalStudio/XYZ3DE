package cn.cyps.xyz3d.editor;

import cn.cyps.xyz3d.engine.Mat4;
import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;

/**
 * 编辑器里的一个物体。刻意做成"纯数据 + 少量方法"，
 * 不持有任何 GPU 资源 —— 内置几何按类型共享网格，几十个方块也只有一个网格。
 *
 * v0.5.0 起多一种状态：被编辑过的物体（挤出/拖点/旋转体）带一份 mesh（CPU 网格），
 * 这时渲染与拾取都走"每个物体自己的网格"；mesh == null 表示还是内置原语。
 *
 * v0.14.0 起可再带骨架（rig，仅自定义网格）：蒙皮结果缓存在瞬态的 skinnedMesh，
 * rigPoseVersion 每次姿态/蒙皮变化就 ++ 供渲染端缓存判断；两者都不单独序列化进 JSON
 * （随 rig 保存的静态姿态在读取时重新 deform 一次恢复），旧工程 / 无骨架物体保持 null/0。
 */
public final class SceneObject {
    public static final int TYPE_CUBE = 0;
    public static final int TYPE_SPHERE = 1;
    public static final int TYPE_PLANE = 2;
    public static final int TYPE_CYLINDER = 3;
    /** 自己造出来的模型（旋转体 / 被编辑过的原语） */
    public static final int TYPE_CUSTOM = 4;

    public int id;
    public String name;
    public int type;
    public Vec3 position = new Vec3(0f, 0.5f, 0f);
    /** 欧拉角（度） */
    public Vec3 rotation = new Vec3(0f, 0f, 0f);
    public Vec3 scale = new Vec3(1f, 1f, 1f);
    public Vec3 color = new Vec3(0.847f, 1f, 0.243f);

    /** 可编辑网格（局部坐标，已把原语的类型放大系数烘进去）。null = 用内置原语 */
    public MeshData mesh;
    /** 网格改动计数：渲染器据此重建 GPU 网格 */
    public int meshVersion;
    /** 材质：0 素色 / 1 棋盘 / 2 条纹 / 3 噪点（程序化生成，不需要贴图文件） */
    public int material;
    /** 图片贴图的原始字节（PNG/JPEG，已缩到 ≤1024）；null = 用程序化材质 */
    public byte[] texture;
    /** 贴图文件名（App 私有 files/textures/ 下），JSON 只存名字不存字节 */
    public String textureName;
    /** 动画关键帧轨道（v0.11）；null = 没有动画 */
    public AnimTrack anim;
    /** 骨架 + 蒙皮权重（v0.14）；null = 无骨架。只应绑定在自定义网格（mesh != null）上 */
    public Skeleton rig;
    /** 骨骼动画轨道（v0.14，按骨骼下标对齐）；null = 无骨骼动画 */
    public RigAnim rigAnim;
    /**
     * 最近一次蒙皮结果（网格局部空间）；瞬态：不单独写 JSON（读取时由 rig 的静态 poseRot 重新 deform）。
     * null = 未刷新，渲染端用 rest mesh。只在 rig != null && mesh != null 时由 EditorView 刷新。
     */
    public volatile MeshData skinnedMesh;
    /** 姿态版本：每次姿态 / 蒙皮结果变化就 ++，渲染缓存据此重建；无 rig 的对象保持 0 不动 */
    public volatile int rigPoseVersion;

    public SceneObject(int id, String name, int type) {
        this.id = id;
        this.name = name;
        this.type = type;
    }

    public static String typeName(int type) {
        switch (type) {
            case TYPE_CUBE: return "方块";
            case TYPE_SPHERE: return "球";
            case TYPE_PLANE: return "平面";
            case TYPE_CYLINDER: return "圆柱";
            case TYPE_CUSTOM: return "模型";
            default: return "物体";
        }
    }

    /**
     * 内置原语的类型放大系数。
     *
     * 球和圆柱的原始网格比"单位尺寸"小：球半径 0.5、圆柱半径 0.5，
     * 以前靠渲染时乘 2 补回来。要编辑它们就得先把这 2 倍烘进网格里，
     * 之后所有网格统一用 T*R*S 渲染，逻辑只有一条路径。
     */
    public static Vec3 typeScale(int type) {
        if (type == TYPE_SPHERE) return new Vec3(2f, 2f, 2f);
        if (type == TYPE_CYLINDER) return new Vec3(2f, 1f, 2f);
        return new Vec3(1f, 1f, 1f);
    }

    public static String materialName(int material) {
        switch (material) {
            case 1: return "棋盘";
            case 2: return "条纹";
            case 3: return "噪点";
            default: return "素色";
        }
    }

    /** 渲染/拾取统一矩阵：T * R(度) * S */
    public Mat4 matrix() {
        float d = (float) (Math.PI / 180.0);
        return Mat4.translation(position)
                .mul(Mat4.rotationEuler(new Vec3(rotation.x * d, rotation.y * d, rotation.z * d)))
                .mul(Mat4.scale(scale));
    }

    /** 内置原语的渲染缩放 = 物体缩放 × 类型系数 */
    public Vec3 renderScale() {
        Vec3 t = typeScale(type);
        return new Vec3(scale.x * t.x, scale.y * t.y, scale.z * t.z);
    }

    public SceneObject copy() {
        SceneObject o = new SceneObject(id, name, type);
        o.position = new Vec3(position.x, position.y, position.z);
        o.rotation = new Vec3(rotation.x, rotation.y, rotation.z);
        o.scale = new Vec3(scale.x, scale.y, scale.z);
        o.color = new Vec3(color.x, color.y, color.z);
        // MeshData 是不可变快照，副本可以直接共享同一份
        o.mesh = mesh;
        o.meshVersion = meshVersion;
        o.material = material;
        o.texture = texture;
        o.textureName = textureName;
        o.anim = anim == null ? null : anim.copy();
        // v0.14：骨架与骨骼轨道都深拷贝（副本可与原对象分别摆姿态）；复制后按当前静态姿态重算蒙皮结果
        o.rig = rig == null ? null : rig.copy();
        o.rigAnim = rigAnim == null ? null : rigAnim.copy();
        if (o.rig != null && o.mesh != null) {
            o.skinnedMesh = o.rig.deform(o.mesh);
            o.rigPoseVersion = 1;
        } else {
            o.skinnedMesh = null;
            o.rigPoseVersion = 0;
        }
        return o;
    }

    /**
     * 撤销快照用的轻量副本（v0.16）：数值字段照抄（Vec3 / String 不可变，可直接共享引用），
     * mesh / texture / anim / rig / rigAnim 也共享引用，不深拷贝。
     *
     * 与 copy() 的分工：copy() 用于「复制物体」，副本必须能独立摆姿态，所以深拷贝骨架/轨道；
     * 快照只描述「当时场景长什么样」，共享引用既省内存（40 步 × 多骨架物体不会把堆吃爆），
     * 也避免把骨架/动画状态回退到旧副本（它们分别由骨架操作与 AnimHistory 负责）。
     * 瞬态字段 skinnedMesh / rigPoseVersion 不复制，恢复时由 EditorView 按当前骨架重新刷新。
     */
    public SceneObject snapshotCopy() {
        SceneObject o = new SceneObject(id, name, type);
        o.position = position;
        o.rotation = rotation;
        o.scale = scale;
        o.color = color;
        o.mesh = mesh;
        o.meshVersion = meshVersion;
        o.material = material;
        o.texture = texture;
        o.textureName = textureName;
        o.anim = anim;
        o.rig = rig;
        o.rigAnim = rigAnim;
        return o;
    }

    /** 世界空间 AABB（用于射线拾取） */
    public float[] aabb() {
        if (mesh != null) return meshAabb();
        float sx = Math.abs(scale.x), sy = Math.abs(scale.y), sz = Math.abs(scale.z);
        float hx, hy, hz;
        if (type == TYPE_SPHERE) {
            hx = sx; hy = sy; hz = sz;
        } else if (type == TYPE_CYLINDER) {
            hx = sx; hz = sz; hy = 0.5f * sy;
        } else if (type == TYPE_PLANE) {
            hx = 0.5f * sx; hz = 0.5f * sz; hy = 0.02f;
        } else {
            hx = 0.5f * sx; hy = 0.5f * sy; hz = 0.5f * sz;
        }
        // 有旋转时轴对齐盒子不够，用外接球做盒子（宁可多画，也不能被视锥剔除误杀）
        if (rotation.x != 0f || rotation.y != 0f || rotation.z != 0f) {
            float r = (float) Math.sqrt(hx * hx + hy * hy + hz * hz);
            return new float[] {
                    position.x - r, position.y - r, position.z - r,
                    position.x + r, position.y + r, position.z + r,
            };
        }
        return new float[] {
                position.x - hx, position.y - hy, position.z - hz,
                position.x + hx, position.y + hy, position.z + hz,
        };
    }

    /** 自定义网格的 AABB：把局部包围盒 8 个角变换到世界再取包围盒（旋转也兜得住） */
    private float[] meshAabb() {
        // v0.14：有骨架且蒙皮结果已刷新时用蒙皮后的局部包围盒（视锥剔除/阴影范围跟随形变）；否则用 rest 网格。
        // 拾取（Picking/MeshPick）仍按 rest mesh，不在这里改。
        MeshData src = (rig != null && skinnedMesh != null && skinnedMesh.vertexCount() > 0) ? skinnedMesh : mesh;
        float[] b = src.bounds();
        if (b[3] < b[0] && b[4] < b[1] && b[5] < b[2]) {
            return new float[] { position.x, position.y, position.z, position.x, position.y, position.z };
        }
        Mat4 m = matrix();
        float minx = Float.MAX_VALUE, miny = Float.MAX_VALUE, minz = Float.MAX_VALUE;
        float maxx = -Float.MAX_VALUE, maxy = -Float.MAX_VALUE, maxz = -Float.MAX_VALUE;
        for (int i = 0; i < 8; i++) {
            Vec3 w = m.transformPoint(new Vec3(
                    (i & 1) == 0 ? b[0] : b[3],
                    (i & 2) == 0 ? b[1] : b[4],
                    (i & 4) == 0 ? b[2] : b[5]));
            if (w.x < minx) minx = w.x;
            if (w.y < miny) miny = w.y;
            if (w.z < minz) minz = w.z;
            if (w.x > maxx) maxx = w.x;
            if (w.y > maxy) maxy = w.y;
            if (w.z > maxz) maxz = w.z;
        }
        return new float[] { minx, miny, minz, maxx, maxy, maxz };
    }
}
