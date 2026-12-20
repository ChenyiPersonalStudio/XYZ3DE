package cn.cyps.xyz3d.editor;

import cn.cyps.xyz3d.engine.MeshData;

/**
 * 内置示例工程：新用户点一下就能放出来的三个模型。
 *
 * 三个示例各有分工：
 *  - 台阶：复用 ShapeMesh.extrudePolygon，把"阶梯轮廓"挤出成板再立起来，验证挤出链路；
 *  - L 形挤出：最典型的任意截面挤出（6 点 L 形，高 1），验证耳切三角化；
 *  - 花瓶：EditMesh.lathe 的旋转体轮廓（外壁上去 → 口沿 → 内壁下来 → 内底极点），
 *    是封闭的空心实体，验证旋转体链路。
 *
 * 约定：所有示例都是纯 MeshData、局部坐标、底面在 y=0、封闭流形、法线朝外
 * （绕序反了渲染出来会发黑，测试里用有向体积兜住）。这里不 import android，
 * 也不碰 GPU，界面层拿到 MeshData 后自己包成 SceneObject。
 */
public final class Examples {

    /** 示例个数（界面菜单按它循环） */
    public static final int COUNT = 3;

    private Examples() {}

    /**
     * 示例名字（按 build 的下标对应）。越界返回"示例"兜底，绝不返回 null。
     */
    public static String name(int index) {
        switch (index) {
            case 0: return "台阶";
            case 1: return "L 形挤出";
            case 2: return "花瓶";
            default: return "示例";
        }
    }

    /**
     * 按编号造一个示例网格。越界返回 MeshData.empty()，不抛异常。
     * 每次都新造一份，调用方随便改（MeshData 按不可变快照使用）。
     */
    public static MeshData build(int index) {
        switch (index) {
            case 0: return buildStairs();
            case 1: return buildLShape();
            case 2: return buildVase();
            default: return MeshData.empty();
        }
    }

    /* ------------------------------------------------------------ 台阶 */

    /**
     * 台阶：先做一个"阶梯侧影"多边形（x 是水平方向、z 是高度方向），
     * 用 extrudePolygon 挤出成一块板，再绕 X 轴立起来，让阶梯朝上。
     *
     * 参数：3 级、每级宽 0.4、高 0.3，总长 1.2、总高 0.9、板厚 0.8。
     * 立起来之后把 x 居中（z 在挤出时已经居中），底面落在 y=0。
     */
    private static MeshData buildStairs() {
        float stepRun = 0.4f;
        float stepRise = 0.3f;
        int steps = 3;
        float run = stepRun * steps;       // 1.2
        float rise = stepRise * steps;     // 0.9
        float width = 0.8f;                // 挤出方向的厚度（立起来后是进深）

        // 阶梯侧影（(x,z) 平面，二维逆时针）：底边向右，再一级一级沿右侧往上，
        // 然后沿每级台阶的踏面往左、踢面往下，最后回到左下角。
        float[] xs = {
                0f,
                run,
                run,
                run - stepRun,
                run - stepRun,
                run - 2f * stepRun,
                run - 2f * stepRun,
                0f,
        };
        float[] zs = {
                0f,
                0f,
                rise,
                rise,
                rise - stepRise,
                rise - stepRise,
                rise - 2f * stepRise,
                rise - 2f * stepRise,
        };
        MeshData slab = ShapeMesh.extrudePolygon(xs, zs, width);

        // 绕 X 轴 -90°：y 轴上的厚度变成 Z 方向进深，轮廓里的 z（高度）变成世界 Y。
        // 变换 (x,y,z) -> (x, z, width/2 - y) 是纯旋转加平移，绕序（法线）保持不变。
        float[] pos = new float[slab.pos.length];
        for (int i = 0; i < slab.vertexCount(); i++) {
            int o = i * 3;
            float x = slab.pos[o];
            float y = slab.pos[o + 1];
            float z = slab.pos[o + 2];
            pos[o] = x - run * 0.5f;
            pos[o + 1] = z;
            pos[o + 2] = width * 0.5f - y;
        }
        return new MeshData(pos, slab.tri);
    }

    /* ------------------------------------------------------------ L 形挤出 */

    /**
     * L 形挤出：截面是 1×1 的 L（两条臂宽 0.4），沿 +Y 挤 1 个单位。
     * 截面先平移到以原点为中心，放出来不会偏在一边，底面仍是 y=0。
     */
    private static MeshData buildLShape() {
        float arm = 0.4f;
        // L 形 6 点（(x,z) 平面）：从左下角沿底边走到右下角，向上到短臂顶部，
        // 向左缩进，再向上到长臂顶部，最后沿左边回到左下角。
        float[] xs = { 0f, 1f, 1f, arm, arm, 0f };
        float[] zs = { 0f, 0f, arm, arm, 1f, 1f };
        // 居中：整体平移 (-0.5, -0.5)，形状不变
        for (int i = 0; i < xs.length; i++) {
            xs[i] -= 0.5f;
            zs[i] -= 0.5f;
        }
        return ShapeMesh.extrudePolygon(xs, zs, 1f);
    }

    /* ------------------------------------------------------------ 花瓶 */

    /**
     * 花瓶：旋转体轮廓，从底部极点开始，沿外壁上去（肚径最大 0.34、颈部收窄），
     * 到口沿后翻进内壁再下来，最后收在内底极点 —— 这样拉出来是封闭的空心实体。
     * 总高 1.16，壁厚约 0.04，底面在 y=0。
     */
    private static MeshData buildVase() {
        // 轮廓点 (半径, 高度)，顺序就是沿着轮廓走的方向，不能排序（排序会把内壁搞没）
        float[] radii = {
                0.00f, 0.20f, 0.30f, 0.34f, 0.24f, 0.16f, 0.20f,   // 外壁：底极点 -> 肚 -> 颈 -> 口沿
                0.16f, 0.12f, 0.20f, 0.30f, 0.26f, 0.16f, 0.00f,   // 内壁：口沿内侧 -> 颈 -> 肚内侧 -> 内底极点
        };
        float[] heights = {
                0.00f, 0.00f, 0.18f, 0.55f, 0.92f, 1.06f, 1.16f,
                1.16f, 1.06f, 0.90f, 0.55f, 0.18f, 0.12f, 0.12f,
        };
        return EditMesh.lathe(radii, heights, 24);
    }
}
