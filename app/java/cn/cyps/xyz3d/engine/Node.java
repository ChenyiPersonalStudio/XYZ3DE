package cn.cyps.xyz3d.engine;

import java.util.ArrayList;
import java.util.List;

/**
 * 场景节点：引擎里"有位置的东西"。
 *
 * 父子关系是引擎和 demo 的分水岭：子节点跟着父节点动，
 * 所以做"地球绕太阳、月亮绕地球"这种效果不用自己算坐标。
 */
public final class Node {
    public String name = "";
    public Vec3 position = Vec3.zero();
    /** 欧拉角，单位弧度 */
    public Vec3 rotation = Vec3.zero();
    public Vec3 scale = Vec3.one();

    /** 这个节点画什么；为 null 表示它只是个"空组节点"，用来做父子挂载 */
    public Mesh mesh;
    public Vec3 color = new Vec3(0.85f, 1f, 0.24f);

    /** 每帧自转速度（弧度/秒），0 表示不自转 */
    public float spinSpeed = 0f;

    private Node parent;
    private final List<Node> children = new ArrayList<Node>();

    public Node() {}

    public Node(String name) { this.name = name; }

    public Node add(Node child) {
        child.parent = this;
        children.add(child);
        return this;
    }

    public List<Node> children() { return children; }

    /** 本地矩阵：先缩放，再旋转，最后平移（T * R * S 顺序，符合直觉） */
    public Mat4 localMatrix() {
        return Mat4.translation(position)
                .mul(Mat4.rotationEuler(rotation))
                .mul(Mat4.scale(scale));
    }

    /** 世界矩阵：父矩阵 * 本地矩阵，递归上去 */
    public Mat4 worldMatrix() {
        Mat4 local = localMatrix();
        if (parent == null) return local;
        return parent.worldMatrix().mul(local);
    }

    /** 每帧动画：只处理自转，够入门用 */
    public void update(float deltaSeconds) {
        if (spinSpeed != 0f) {
            rotation = new Vec3(rotation.x, rotation.y + spinSpeed * deltaSeconds, rotation.z);
        }
        for (int i = 0; i < children.size(); i++) {
            children.get(i).update(deltaSeconds);
        }
    }

    public interface Visitor {
        void visit(Node node, Mat4 world);
    }

    /** 深度优先遍历，同时把世界矩阵下传，省得每个节点重复算父链 */
    public void traverse(Mat4 parentWorld, Visitor visitor) {
        Mat4 world = parentWorld == null ? worldMatrix() : parentWorld.mul(localMatrix());
        visitor.visit(this, world);
        for (int i = 0; i < children.size(); i++) {
            children.get(i).traverse(world, visitor);
        }
    }
}
