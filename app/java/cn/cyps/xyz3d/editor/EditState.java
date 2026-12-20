package cn.cyps.xyz3d.editor;

/**
 * 建模模式（v0.5.0）的选中态：子模式、锁定轴、选中的面/顶点。
 *
 * 单独抽一个类是为了让 EditorView（改数据）和 EditorRenderer（画叠加层）
 * 共享同一份状态，而不必互相持有引用。
 */
public final class EditState {
    /** 不建模，正常摆物体 */
    public static final int SUB_OBJECT = 0;
    /** 面模式：点面选面，拖动推拉 */
    public static final int SUB_FACE = 1;
    /** 点模式：点顶点选中，拖动移动 */
    public static final int SUB_VERTEX = 2;
    /** 边模式：点边选中，拖动移动两端顶点 */
    public static final int SUB_EDGE = 3;

    public int sub = SUB_OBJECT;
    /** 锁定的轴：-1 自由，0/1/2 = X/Y/Z */
    public int lockedAxis = -1;
    /** 主选中的三角形 */
    public int faceTri = -1;
    /** 与 faceTri 同平面连通的三角形（挤出与高亮都用它） */
    public int[] faceTris;
    /** 选中的顶点索引 */
    public int vertIndex = -1;
    /** 选中的边：EdgeEdit.edges() 的下标 + 两个端点顶点 */
    public int edgeIndex = -1;
    public int edgeA = -1;
    public int edgeB = -1;
    /** 边环（EdgeLoop.loop 的结果，EdgeEdit.edges 的下标数组）；null/空表示没有环 */
    public int[] edgeLoop;
    /** 正在建模的物体 id，-1 = 没有 */
    public int objectId = -1;

    public boolean hasFace() { return faceTris != null && faceTris.length > 0; }

    public boolean hasVertex() { return vertIndex >= 0; }

    public boolean hasEdge() { return edgeIndex >= 0 && edgeA >= 0 && edgeB >= 0; }

    public boolean inEditMode() { return sub != SUB_OBJECT; }

    public void clearSelection() {
        faceTri = -1;
        faceTris = null;
        vertIndex = -1;
        edgeIndex = -1;
        edgeA = -1;
        edgeB = -1;
        edgeLoop = null;
    }
}
