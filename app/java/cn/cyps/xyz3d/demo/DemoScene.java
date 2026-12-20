package cn.cyps.xyz3d.demo;

import cn.cyps.xyz3d.engine.Mesh;
import cn.cyps.xyz3d.engine.Node;
import cn.cyps.xyz3d.engine.Primitives;
import cn.cyps.xyz3d.engine.Scene;
import cn.cyps.xyz3d.engine.Vec3;

/**
 * 演示场景：自转主星芒（立体星影）+ 三颗公转小星芒 + 球 + 圆柱 + 地面。
 *
 * 为什么摆这套：为了让人一眼看出"这是个 3D 引擎而不是一个方块 demo"——
 *   1) 光照：不同几何体的明暗过渡（球的高光最能体现）
 *   2) 自转 + 父子节点：卫星挂在 orbit-group 上，父转子跟着绕，不用自己算圆周
 *   3) 多种几何：方块 / 球 / 圆柱 = 引擎支持任意网格的证明
 *   4) 参考网格：没有网格的 3D 画面会让人失去空间感
 *
 * 配色沿用站点规范：近黑底 #08080a、米白 #f3f0e8、荧光绿 #d8ff3e 作唯一强调色。
 */
public final class DemoScene {

    private static final Vec3 NEON = new Vec3(0.847f, 1f, 0.243f);
    private static final Vec3 OFF_WHITE = new Vec3(0.953f, 0.941f, 0.910f);
    private static final Vec3 GROUND_GRAY = new Vec3(0.16f, 0.17f, 0.19f);
    private static final Vec3 STEEL = new Vec3(0.55f, 0.58f, 0.66f);

    /** 地面高度：让物体正好"站"在上面，不悬空 */
    private static final float GROUND_Y = -1.1f;

    private DemoScene() {}

    /** 必须在 GL 线程里调用（会创建网格 = GPU 资源） */
    public static void build(Scene scene) {
        scene.camera.target = new Vec3(0f, -0.1f, 0f);
        scene.camera.distance = 9.0f;
        scene.camera.pitch = 0.38f;
        scene.camera.yaw = 0.7f;
        scene.gridY = GROUND_Y + 0.002f;

        // 1) 地面
        Node ground = new Node("ground");
        ground.mesh = Primitives.plane(40f);
        ground.position = new Vec3(0f, GROUND_Y, 0f);
        ground.color = GROUND_GRAY;
        scene.root.add(ground);

        // 2) 主星芒：把主页面的"主角"做成 3D 版的星影（立体星芒），自转
        Node star = new Node("main-star");
        star.mesh = Primitives.starBurst(0.95f, 0.75f);
        star.color = NEON;
        star.position = new Vec3(0f, 0.42f, 0f);
        star.spinSpeed = 0.55f;
        star.rotation = new Vec3(0.20f, 0.35f, 0f);
        scene.root.add(star);

        // 3) 球：最能体现光照和高光
        Node sphere = new Node("sphere");
        sphere.mesh = Primitives.sphere(0.62f, 24);
        sphere.color = OFF_WHITE;
        sphere.position = new Vec3(-2.35f, GROUND_Y + 0.62f, 0.55f);
        sphere.spinSpeed = 0.4f;
        scene.root.add(sphere);

        // 4) 圆柱：证明引擎支持任意网格
        Node cylinder = new Node("cylinder");
        cylinder.mesh = Primitives.cylinder(0.42f, 1.5f, 20);
        cylinder.color = STEEL;
        cylinder.position = new Vec3(2.15f, GROUND_Y + 0.75f, -1.25f);
        cylinder.spinSpeed = -0.5f;
        scene.root.add(cylinder);

        // 5) 公转组：空节点自转，三个子立方体自动绕圈（父子变换）
        Node orbit = new Node("orbit-group");
        orbit.spinSpeed = 0.8f;
        scene.root.add(orbit);

        // 卫星也换成小星芒（同一个网格共享，GPU 只占一份）
        Mesh smallStar = Primitives.starBurst(0.26f, 0.20f);

        Node a = new Node("satellite-a");
        a.mesh = smallStar;
        a.color = OFF_WHITE;
        a.position = new Vec3(2.30f, 0.15f, 0f);
        a.spinSpeed = 1.4f;
        orbit.add(a);

        Node b = new Node("satellite-b");
        b.mesh = smallStar;
        b.color = NEON;
        b.position = new Vec3(1.35f, 0.95f, 1.90f);
        b.spinSpeed = -1.1f;
        orbit.add(b);

        Node c = new Node("satellite-c");
        c.mesh = smallStar;
        c.color = OFF_WHITE;
        c.position = new Vec3(-1.20f, -0.55f, -2.10f);
        c.spinSpeed = 1.0f;
        orbit.add(c);
    }
}
