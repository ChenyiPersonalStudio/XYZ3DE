package cn.cyps.xyz3d.editor;

import android.opengl.GLES30;
import android.opengl.GLSurfaceView;
import android.os.SystemClock;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

import cn.cyps.xyz3d.engine.Camera;
import cn.cyps.xyz3d.engine.Frustum;
import cn.cyps.xyz3d.engine.Mat4;
import cn.cyps.xyz3d.engine.Mesh;
import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Primitives;
import cn.cyps.xyz3d.engine.Shader;
import cn.cyps.xyz3d.engine.ShadowCascade;
import cn.cyps.xyz3d.engine.Texture;
import cn.cyps.xyz3d.engine.Vec3;

/**
 * 编辑器的渲染器：地面 + 网格 + 场景物体 + 选中物体的三轴手柄 + 建模叠加层。
 *
 * 两条渲染路径：
 *   1) 内置原语：网格按类型共享，物体矩阵是 T*R*类型缩放
 *   2) 被编辑过的物体（mesh != null）：每个物体一份 GPU 网格，矩阵是 T*R*S
 * 第二条路径的网格按 (物体 id, meshVersion) 缓存，改一次重建一次，不是每帧重建。
 *
 * v0.6.0 加了阴影 + 程序化材质；v0.9.0 再升级：
 *   - 阴影从单张 1024² 改成 3 级级联（每级 512² 深度图，按视空间深度选级），
 *     级联初始化不全时退回单级，全失败就退回无阴影；
 *   - 场景先渲染进 PostFx 的离屏纹理（带深度），再跑描边 + 暗角两个全屏 pass；
 *     后处理任何一步失败就退回"直接画屏幕"。
 * v0.10.0 再加图片贴图：不做 UV 展开，按物体缓存一张 GL 纹理，主 shader 用世界坐标
 * 三平面采样（worldPos 三个投影各采一次按法线混合）；纹理创建失败就退回程序化材质，
 * 超过 8 张按最久未用释放。这些效果都是附加的，失败只会变丑一点，绝不让 App 白屏或崩溃。
 *
 * v0.12.0 加离屏渲染（MP4 导出 / 当前帧 PNG 用）：renderOffscreen(w, h) 把当前场景按指定
 * 尺寸画进临时 FBO 并读回顶行优先 RGBA；hideOverlay 为 true 时不画手柄和建模叠加层。
 * 失败一律返回 null 并恢复屏幕状态，不能影响正常 onDrawFrame。
 */
public final class EditorRenderer implements GLSurfaceView.Renderer {

    public static final Vec3 AXIS_X_COLOR = new Vec3(0.847f, 1f, 0.243f);
    public static final Vec3 AXIS_Y_COLOR = new Vec3(0.953f, 0.941f, 0.910f);
    public static final Vec3 AXIS_Z_COLOR = new Vec3(0.55f, 0.58f, 0.66f);

    /** 主光方向（指向光源）：主 shader 的 uLight 与阴影光相机共用同一份，别各写一套 */
    private static final Vec3 LIGHT_DIR = new Vec3(0.42f, 0.86f, 0.32f);

    /** 深度比较的常数 bias：正交投影下深度线性，常数就够；别用超大固定值，会漏光 */
    private static final float SHADOW_DEPTH_BIAS = 0.0015f;

    /** 只用于 uniform 的占位单位阵（阴影关闭时喂给 3 个 uLightVP，避免 0 矩阵让 vShadow 变 NaN） */
    private static final Mat4 IDENTITY = new Mat4();

    /** 契约规定 3 级级联 */
    private static final int CASCADE_COUNT = ShadowCascade.COUNT;

    /** 每级阴影贴图边长：统一 512，3 张深度图合计约 3MB（契约要求 ≤ 8MB） */
    private static final int CASCADE_SIZE = 512;

    public final SceneModel model;
    public final Camera camera;
    public final EditState editState;

    public volatile int viewW = 1;
    public volatile int viewH = 1;
    /** 初始化失败的说明，供界面展示（我在真机上跑不了，必须让故障可见） */
    public volatile String error = null;
    /** 阴影这一路不可用的说明；主渲染照常，界面可展示也可忽略 */
    public volatile String shadowError = null;
    /** 后处理不可用的说明；主渲染照常，界面可展示也可忽略 */
    public volatile String postFxError = null;
    /**
     * 导出视频 / 当前帧时置 true：不画三轴手柄和建模叠加层（地面网格与物体照常画）。
     * volatile：导出循环在别的线程改，GL 线程每帧读。
     */
    public volatile boolean hideOverlay;
    /** 骨骼轨道时隐藏三轴手柄（v0.14）：拖动是旋转骨骼，不是移动物体，别让手柄误导 */
    public volatile boolean hideGizmo;
    /**
     * 当前选中骨骼下标（v0.16）：骨骼叠加层据此把选中的那根画成荧光绿大圆点；
     * EditorView 在选中物体/选骨/切轨道/绑定骨架时通过 setSelectedBoneIndex 同步。
     * 越界或 <0 按"无选中"处理（全部灰白），所以没有骨架时填 -1 也安全。
     */
    public volatile int selectedBoneIndex = 0;
    /** 实时帧率（v0.14.1）：指数滑动平均，编辑器顶栏显示用；只统计屏幕渲染，不含导出离屏帧 */
    private volatile float fps;
    private long lastFrameUptime;

    private final float density;
    private final OverlayRenderer overlay = new OverlayRenderer();
    private final Map<Integer, CustomEntry> customs = new HashMap<Integer, CustomEntry>();

    private Shader meshShader;
    private Shader lineShader;
    private Shader depthShader;
    private Mesh cubeMesh;
    private Mesh sphereMesh;
    private Mesh cylinderMesh;
    private Mesh planeMesh;
    private int gridVao;
    private int gridCount;

    /* ---- 级联阴影 ---- */
    private final CascadeMap[] cascadeMaps = new CascadeMap[CASCADE_COUNT];
    private boolean shadowReady;
    /** 0 = 关闭；1 = 级联失败后的单级回退；CASCADE_COUNT = 正常三级 */
    private int cascadeMode = 0;
    private final Mat4[] cascadeMatrices = new Mat4[] { new Mat4(), new Mat4(), new Mat4() };
    private final float[] cascadeRadii = new float[CASCADE_COUNT];
    private final float[] cascadeSplits = new float[CASCADE_COUNT];
    private final ShadowBounds shadowBounds = new ShadowBounds();

    /* ---- 后处理 ---- */
    private PostFx postFx;

    /* ---- 图片贴图缓存 ---- */
    /** 契约要求最多同时留 8 张，超了按最久未用释放 */
    private static final int MAX_TEXTURES = 8;
    /** 贴图占纹理单元 3：0/1/2 已经被三张级联阴影图占了 */
    private static final int TEXTURE_UNIT = 3;
    private final Map<Long, TexEntry> textures = new HashMap<Long, TexEntry>();

    /**
     * 自定义网格的 GPU 缓存（v0.16 动态 VBO 蒙皮）。
     *
     * 缓存键（rest 侧）= rest 网格身份 + meshVersion + 拓扑/顶点数/UV 布局；
     * 另外记录 GPU 里实际写入的源拓扑与姿态，用来判断"只换顶点位置"还是"必须重建"。
     * 注意：o.skinnedMesh 每次 deform 都是新对象，绝不能用它的引用当缓存键（改用 rigPoseVersion）。
     */
    private static final class CustomEntry {
        /** 建/更新时对应的 rest 网格（o.mesh 身份）与版本 */
        MeshData rest;
        int restVersion;
        /** rest 网格拓扑：顶点数 / 索引数（tri.length）/ UV 数组身份 */
        int restVertexCount;
        int restIndexCount;
        float[] restUv;
        /** 实际写进 GPU 的源拓扑（有蒙皮时是 skinnedMesh 的顶点数/索引数/UV；正常与 rest 相同） */
        int topoVertexCount;
        int topoIndexCount;
        float[] topoUv;
        /** 最近一次上传到 GPU 的 SceneObject.rigPoseVersion（无骨架恒 0） */
        int poseVersion;
        /** 最近一次上传的顶点是否来自蒙皮结果（false = rest 网格） */
        boolean skinned;
        Mesh mesh;
    }

    /** 一张 GPU 贴图 + 来源；字节数组按身份比较（换了数据才重建） */
    private static final class TexEntry {
        byte[] data;
        Texture texture;
        /** 最近一次使用序号，LRU 释放用 */
        int lastUsed;
        /** 创建失败过：数据不变就不每帧重试 */
        boolean failed;
    }

    /** 全部投射体的世界 AABB 汇总（只用来判断"有没有东西可投影"，以及单级回退的包围球） */
    private static final class ShadowBounds {
        Vec3 center = Vec3.zero();
        float radius = 3f;
        boolean valid = false;
    }

    /** 一级级联的阴影贴图：CASCADE_SIZE² 深度纹理 + 只挂深度附件的 FBO */
    private static final class CascadeMap {
        private int framebuffer = 0;
        private int depthTexture = 0;

        /**
         * 为什么没有直接复用 engine/ShadowMap：它的 SIZE 固定 1024（v0.6 契约写死的），
         * 3 级就是约 12MB，超过本批"≤ 8MB"的要求，1024 的深度 pass 也更费带宽。
         * 这里统一 512，正好是契约给的"统一 512"方案，3 级合计约 3MB。
         */
        boolean init() {
            dispose();
            try {
                int[] tex = new int[1];
                GLES30.glGenTextures(1, tex, 0);
                if (tex[0] == 0) return false;
                depthTexture = tex[0];
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthTexture);
                GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH_COMPONENT24,
                        CASCADE_SIZE, CASCADE_SIZE, 0,
                        GLES30.GL_DEPTH_COMPONENT, GLES30.GL_UNSIGNED_INT, null);
                // PCF 自己按 texel 采 9 次，硬件过滤反而让深度比较失去意义
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST);
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST);
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0);

                int[] fbo = new int[1];
                GLES30.glGenFramebuffers(1, fbo, 0);
                if (fbo[0] == 0) {
                    dispose();
                    return false;
                }
                framebuffer = fbo[0];
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer);
                GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT,
                        GLES30.GL_TEXTURE_2D, depthTexture, 0);
                // 深度专用 FBO 显式关颜色读写（部分驱动默认 draw buffer 是 COLOR_ATTACHMENT0）
                GLES30.glDrawBuffers(1, new int[] { GLES30.GL_NONE }, 0);
                GLES30.glReadBuffer(GLES30.GL_NONE);
                int status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER);
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0);
                if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                    dispose();
                    return false;
                }
                return true;
            } catch (Throwable t) {
                dispose();
                return false;
            }
        }

        boolean isReady() {
            return framebuffer != 0 && depthTexture != 0;
        }

        /** 绑定本级的 FBO、设 512 视口、清深度；调用前保证 init 成功 */
        void begin() {
            if (!isReady()) return;
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer);
            GLES30.glViewport(0, 0, CASCADE_SIZE, CASCADE_SIZE);
            GLES30.glEnable(GLES30.GL_DEPTH_TEST);
            GLES30.glDepthMask(true);
            GLES30.glDisable(GLES30.GL_BLEND);
            GLES30.glClearDepthf(1f);
            GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT);
        }

        void end() {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0);
        }

        int texture() {
            return depthTexture;
        }

        void dispose() {
            try {
                if (framebuffer != 0) GLES30.glDeleteFramebuffers(1, new int[] { framebuffer }, 0);
                if (depthTexture != 0) GLES30.glDeleteTextures(1, new int[] { depthTexture }, 0);
            } catch (Throwable ignored) {
                // 上下文销毁后删旧句柄可能失败，句柄反正已经无效
            }
            framebuffer = 0;
            depthTexture = 0;
        }
    }

    public EditorRenderer(SceneModel model, Camera camera, EditState editState, float density) {
        this.model = model;
        this.camera = camera;
        this.editState = editState;
        this.density = density <= 0f ? 1f : density;
    }

    /* ---------------------------------------------------------------- 着色器源码 */

    private static final String VS =
            "#version 300 es\n" +
            "layout(location = 0) in vec3 aPos;\n" +
            "layout(location = 1) in vec3 aNormal;\n" +
            // location = 2 -> 可选 UV：只有带 UV 缓冲的网格（导入的带 UV 模型）才启用；
            // 没启用的 VAO 读到默认值 (0,0)，此时片元走三平面，不会用 vUv
            "layout(location = 2) in vec2 aUv;\n" +
            "uniform mat4 uModel;\n" +
            "uniform mat4 uViewProj;\n" +
            "uniform mat4 uLightVP0;\n" +
            "uniform mat4 uLightVP1;\n" +
            "uniform mat4 uLightVP2;\n" +
            "uniform vec3 uNormalOffset;\n" +
            "out vec3 vN; out vec3 vW; out vec2 vUv;\n" +
            "out vec3 vShadow0; out vec3 vShadow1; out vec3 vShadow2;\n" +
            "void main() {\n" +
            "  vec4 w = uModel * vec4(aPos, 1.0);\n" +
            "  vW = w.xyz;\n" +
            "  vUv = aUv;\n" +
            "  vec3 n = mat3(uModel) * aNormal;\n" +
            "  vN = n;\n" +
            // 阴影坐标在顶点阶段算：顶点着色器默认高精度，比在 mediump 片元阶段折一次稳
            "  float nl = length(n);\n" +
            "  vec3 nd = nl > 0.00001 ? n / nl : vec3(0.0);\n" +
            // 法线偏移：接收面沿法线挪一点点再投影，压掉自阴影的条纹（acne）
            "  vec4 lp0 = uLightVP0 * vec4(w.xyz + nd * uNormalOffset.x, 1.0);\n" +
            "  vShadow0 = lp0.xyz / lp0.w * 0.5 + 0.5;\n" +
            "  vec4 lp1 = uLightVP1 * vec4(w.xyz + nd * uNormalOffset.y, 1.0);\n" +
            "  vShadow1 = lp1.xyz / lp1.w * 0.5 + 0.5;\n" +
            "  vec4 lp2 = uLightVP2 * vec4(w.xyz + nd * uNormalOffset.z, 1.0);\n" +
            "  vShadow2 = lp2.xyz / lp2.w * 0.5 + 0.5;\n" +
            "  gl_Position = uViewProj * w;\n" +
            "}\n";

    private static final String FS =
            "#version 300 es\n" +
            "precision mediump float;\n" +
            "in vec3 vN; in vec3 vW; in vec2 vUv;\n" +
            "in vec3 vShadow0; in vec3 vShadow1; in vec3 vShadow2;\n" +
            "uniform vec3 uColor;\n" +
            "uniform vec3 uLight;\n" +
            "uniform vec3 uEye;\n" +
            "uniform vec3 uViewFwd;\n" +
            "uniform float uAmb;\n" +
            "uniform sampler2D uShadowMap0;\n" +
            "uniform sampler2D uShadowMap1;\n" +
            "uniform sampler2D uShadowMap2;\n" +
            "uniform vec3 uShadowTexel;\n" +
            "uniform float uShadowBias;\n" +
            "uniform int uShadowOn;\n" +
            "uniform vec3 uCascadeSplit;\n" +
            "uniform int uPattern;\n" +
            "uniform sampler2D uTexture;\n" +
            "uniform int uUseTexture;\n" +
            // 1 = 网格带 UV 且已绑贴图：直接 texture(uTexture, vUv)；0 = 原三平面投影
            "uniform int uUseUv;\n" +
            "uniform float uTextureScale;\n" +
            "out vec4 fragColor;\n" +
            "\n" +
            // 三个 sampler 分开声明、分支里用常量下标采样：GLSL ES 3.0 里 sampler 数组不能动态下标
            "float sampleDepth(int c, vec2 uv) {\n" +
            "  if (c == 0) return texture(uShadowMap0, uv).r;\n" +
            "  if (c == 1) return texture(uShadowMap1, uv).r;\n" +
            "  return texture(uShadowMap2, uv).r;\n" +
            "}\n" +
            "\n" +
            // 3x3 PCF：每像素和周围 9 个深度比一次。投影坐标落在 [0,1] 之外一律算受光，
            // 否则光相机没照到的地方（地面边缘、级联交界外侧）会黑一圈。
            "float shadowFactor(int c, vec3 sc) {\n" +
            "  if (uShadowOn == 0) return 1.0;\n" +
            "  if (sc.x < 0.0 || sc.x > 1.0 || sc.y < 0.0 || sc.y > 1.0 || sc.z < 0.0 || sc.z > 1.0) return 1.0;\n" +
            "  float texel = c == 0 ? uShadowTexel.x : (c == 1 ? uShadowTexel.y : uShadowTexel.z);\n" +
            "  float d = sc.z - uShadowBias;\n" +
            "  float sum = 0.0;\n" +
            "  for (int y = -1; y <= 1; y++) {\n" +
            "    for (int x = -1; x <= 1; x++) {\n" +
            "      float depth = sampleDepth(c, sc.xy + vec2(float(x), float(y)) * texel);\n" +
            "      sum += (d > depth) ? 0.0 : 1.0;\n" +
            "    }\n" +
            "  }\n" +
            "  return sum / 9.0;\n" +
            "}\n" +
            "\n" +
            // 程序化材质用的小 hash：Dave Hoskins 版，中间值都很小，mediump 精度下也不会糊。
            "float hash13(vec3 p) {\n" +
            "  p = fract(p * 0.1031);\n" +
            "  p += dot(p, p.yzx + 33.33);\n" +
            "  return fract((p.x + p.y) * p.z);\n" +
            "}\n" +
            "\n" +
            // 棋盘：uv 已经是格子单位，返回 0.72 / 1.0 两种亮度系数
            "float checker2(vec2 uv) {\n" +
            "  vec2 c = floor(uv);\n" +
            "  return mod(c.x + c.y, 2.0) < 0.5 ? 0.72 : 1.0;\n" +
            "}\n" +
            "\n" +
            // 二维值噪声：四角 hash + 平滑插值
            "float valueNoise2(vec2 uv) {\n" +
            "  vec2 i = floor(uv);\n" +
            "  vec2 f = uv - i;\n" +
            "  f = f * f * (3.0 - 2.0 * f);\n" +
            "  float a = hash13(vec3(i.x, i.y, 0.0));\n" +
            "  float b = hash13(vec3(i.x + 1.0, i.y, 0.0));\n" +
            "  float c = hash13(vec3(i.x, i.y + 1.0, 0.0));\n" +
            "  float d = hash13(vec3(i.x + 1.0, i.y + 1.0, 0.0));\n" +
            "  return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);\n" +
            "}\n" +
            "\n" +
            // 三平面权重：法线越贴某个轴，该轴的投影越占主导；立方是为了让面与面之间过渡利落
            "vec3 triplanarWeights(vec3 n) {\n" +
            "  vec3 w = abs(n);\n" +
            "  w = w * w * w;\n" +
            "  float s = w.x + w.y + w.z;\n" +
            "  if (s < 1e-5) return vec3(0.0, 1.0, 0.0);\n" +
            "  return w / s;\n" +
            "}\n" +
            "\n" +
            // 材质系数：只改漫反射基色，不引入新色相（0 素色 / 1 棋盘 / 2 条纹 / 3 噪点）
            "float patternFactor(vec3 n, vec3 p) {\n" +
            "  if (uPattern == 0) return 1.0;\n" +
            "  vec3 w = triplanarWeights(n);\n" +
            "  if (uPattern == 1) {\n" +
            "    float px = checker2(p.zy * 4.0);\n" +
            "    float py = checker2(p.xz * 4.0);\n" +
            "    float pz = checker2(p.xy * 4.0);\n" +
            "    return px * w.x + py * w.y + pz * w.z;\n" +
            "  }\n" +
            "  if (uPattern == 2) {\n" +
            // 沿世界 Y 的条带，周期 0.25，三角波从 0.78 到 1.08
            "    float t = abs(fract(p.y * 4.0) * 2.0 - 1.0);\n" +
            "    return 0.78 + 0.30 * t;\n" +
            "  }\n" +
            "  float nx = valueNoise2(p.zy * 8.0);\n" +
            "  float ny = valueNoise2(p.xz * 8.0);\n" +
            "  float nz = valueNoise2(p.xy * 8.0);\n" +
            "  return 0.78 + 0.28 * (nx * w.x + ny * w.y + nz * w.z);\n" +
            "}\n" +
            "\n" +
            // 三平面贴图：不做 UV 展开，世界坐标往三个轴各投影采一次图，按法线权重混合。
            // uTextureScale 让一张图大致铺满物体一次（渲染器按物体包围盒算）。
            "vec3 triplanarColor(vec3 p, vec3 n) {\n" +
            "  vec3 w = triplanarWeights(n);\n" +
            "  vec3 cx = texture(uTexture, p.zy * uTextureScale).rgb;\n" +
            "  vec3 cy = texture(uTexture, p.xz * uTextureScale).rgb;\n" +
            "  vec3 cz = texture(uTexture, p.xy * uTextureScale).rgb;\n" +
            "  return cx * w.x + cy * w.y + cz * w.z;\n" +
            "}\n" +
            "\n" +
            "void main() {\n" +
            "  vec3 N = normalize(vN);\n" +
            "  vec3 L = normalize(uLight);\n" +
            "  vec3 V = normalize(uEye - vW);\n" +
            "  vec3 H = normalize(L + V);\n" +
            "  float d = max(dot(N, L), 0.0);\n" +
            // 按视空间深度（沿相机视线方向的距离）选级，和 CPU 端切分视锥的口径一致
            "  float viewDepth = dot(vW - uEye, uViewFwd);\n" +
            "  int c = 0;\n" +
            "  vec3 sc = vShadow0;\n" +
            "  if (viewDepth >= uCascadeSplit.x) { c = 1; sc = vShadow1; }\n" +
            "  if (viewDepth >= uCascadeSplit.y) { c = 2; sc = vShadow2; }\n" +
            "  float shadow = shadowFactor(c, sc);\n" +
            "  float pattern = patternFactor(N, vW);\n" +
            "  float s = pow(max(dot(N, H), 0.0), 32.0) * 0.3;\n" +
            "  float rim = pow(1.0 - max(dot(N, V), 0.0), 2.0) * 0.12;\n" +
            // 有贴图时：网格带 UV 就按 vUv 直接采样（左上原点，和 glTF 一致），
            // 没带 UV（内置网格/手柄/地面/无 UV 的导入模型）仍走三平面；没有贴图保留原 uPattern 逻辑
            "  vec3 base = uColor * pattern;\n" +
            "  if (uUseTexture == 1) {\n" +
            "    if (uUseUv == 1) base = uColor * texture(uTexture, vUv).rgb;\n" +
            "    else base = uColor * triplanarColor(vW, N);\n" +
            "  }\n" +
            // 阴影只压直射光（环境光保留，影子不会死黑）；材质只乘漫反射基色
            "  vec3 diffuse = base * (uAmb + d * 0.82 * shadow);\n" +
            "  fragColor = vec4(diffuse + vec3(s) + uColor * rim, 1.0);\n" +
            "}\n";

    /** 阴影深度 pass：只算位置，片元什么都不写（深度由光栅化写进深度附件） */
    private static final String DEPTH_VS =
            "#version 300 es\n" +
            "layout(location = 0) in vec3 aPos;\n" +
            "uniform mat4 uLightVP;\n" +
            "uniform mat4 uModel;\n" +
            "void main() { gl_Position = uLightVP * (uModel * vec4(aPos, 1.0)); }\n";

    private static final String DEPTH_FS =
            "#version 300 es\n" +
            "precision mediump float;\n" +
            "void main() { }\n";

    private static final String LINE_VS =
            "#version 300 es\n" +
            "layout(location = 0) in vec3 aPos;\n" +
            "uniform mat4 uViewProj;\n" +
            "void main() { gl_Position = uViewProj * vec4(aPos, 1.0); }\n";

    private static final String LINE_FS =
            "#version 300 es\nprecision mediump float;\n" +
            "uniform vec3 uColor;\nout vec4 fragColor;\n" +
            "void main() { fragColor = vec4(uColor, 1.0); }\n";

    /* ---------------------------------------------------------------- 生命周期 */

    @Override
    public void onSurfaceCreated(GL10 unused, EGLConfig config) {
        fps = 0f;
        lastFrameUptime = 0;
        GLES30.glEnable(GLES30.GL_DEPTH_TEST);
        GLES30.glClearColor(0.027f, 0.027f, 0.035f, 1f);
        // 上下文重建后旧句柄全失效：先清阴影/后处理/贴图资源，再建新的（顺序反了可能误删新对象）
        releaseShadow();
        releasePostFx();
        releaseTextures();
        try {
            meshShader = new Shader("editor-mesh", VS, FS);
            lineShader = new Shader("editor-line", LINE_VS, LINE_FS);
            cubeMesh = Mesh.cube(1f);
            sphereMesh = Primitives.sphere(0.5f, 22);
            cylinderMesh = Primitives.cylinder(0.5f, 1f, 20);
            planeMesh = Primitives.plane(1f);
            buildGrid();
            overlay.init();
            // GL 上下文重建后旧的 GPU 资源全失效，缓存直接清掉
            customs.clear();
            error = null;
        } catch (Throwable t) {
            error = t.getClass().getSimpleName() + ": " + t.getMessage();
            return;
        }
        initShadow();
        createPostFx();
    }

    /**
     * 阴影单独初始化：先尝试 3 级；级联建不全就退回单级；一张都建不出来就没有阴影。
     * 任何失败都只写 shadowError，主渲染继续。
     */
    private void initShadow() {
        shadowReady = false;
        cascadeMode = 0;
        shadowError = null;
        try {
            depthShader = new Shader("editor-shadow-depth", DEPTH_VS, DEPTH_FS);
        } catch (Throwable t) {
            depthShader = null;
            shadowError = "阴影着色器初始化失败，已退化为无阴影: " + t.getClass().getSimpleName();
            return;
        }
        int ok = 0;
        for (int i = 0; i < CASCADE_COUNT; i++) {
            CascadeMap map = new CascadeMap();
            if (map.init()) {
                cascadeMaps[i] = map;
                ok++;
            } else {
                map.dispose();
                cascadeMaps[i] = null;
            }
        }
        if (ok >= CASCADE_COUNT) {
            shadowReady = true;
            cascadeMode = CASCADE_COUNT;
            return;
        }
        if (ok >= 1) {
            // 级联建不全：留一张够用的，退回单级（契约要求级联失败至少退回单级，而不是没阴影）
            int keepIndex = -1;
            for (int i = 0; i < CASCADE_COUNT; i++) {
                if (cascadeMaps[i] != null) {
                    keepIndex = i;
                    break;
                }
            }
            for (int i = 0; i < CASCADE_COUNT; i++) {
                if (i != keepIndex && cascadeMaps[i] != null) {
                    cascadeMaps[i].dispose();
                    cascadeMaps[i] = null;
                }
            }
            CascadeMap keep = cascadeMaps[keepIndex];
            if (keepIndex != 0) {
                cascadeMaps[keepIndex] = null;
                cascadeMaps[0] = keep;
            }
            shadowReady = true;
            cascadeMode = 1;
            shadowError = "级联阴影初始化不全，已退化为单级阴影";
            return;
        }
        shadowReady = false;
        cascadeMode = 0;
        shadowError = "阴影贴图初始化失败（FBO 不完整），本次不画阴影";
    }

    /** 放掉阴影资源；上下文重建和运行期失败都会调，本身不抛异常 */
    private void releaseShadow() {
        shadowReady = false;
        cascadeMode = 0;
        depthShader = null;
        for (int i = 0; i < CASCADE_COUNT; i++) {
            if (cascadeMaps[i] != null) {
                try {
                    cascadeMaps[i].dispose();
                } catch (Throwable ignored) {
                    // 上下文已销毁时忽略
                }
                cascadeMaps[i] = null;
            }
        }
    }

    /** 只创建对象，真正的 GL 资源等 onSurfaceChanged 拿到窗口尺寸再建（见 initOrResizePostFx） */
    private void createPostFx() {
        postFxError = null;
        try {
            postFx = new PostFx();
        } catch (Throwable t) {
            postFx = null;
            postFxError = "后处理创建失败，已退回直接渲染";
        }
    }

    private void releasePostFx() {
        if (postFx != null) {
            try {
                postFx.dispose();
            } catch (Throwable ignored) {
                // 上下文已销毁时忽略
            }
            postFx = null;
        }
    }

    @Override
    public void onSurfaceChanged(GL10 unused, int width, int height) {
        viewW = Math.max(1, width);
        viewH = Math.max(1, height);
        GLES30.glViewport(0, 0, viewW, viewH);
        initOrResizePostFx();
    }

    /** 后处理尺寸只在这里改：第一次 init，之后 resize；失败只写 postFxError */
    private void initOrResizePostFx() {
        if (postFx == null) return;
        try {
            if (!postFx.isReady()) {
                if (!postFx.init(viewW, viewH)) {
                    postFxError = "后处理初始化失败，已退回直接渲染";
                }
            } else {
                postFx.resize(viewW, viewH);
            }
        } catch (Throwable t) {
            postFxError = "后处理初始化异常，已退回直接渲染";
            releasePostFx();
        }
    }

    private void buildGrid() {
        final int half = 12;
        float[] pts = new float[(half * 2 + 1) * 4 * 3];
        int n = 0;
        for (int i = -half; i <= half; i++) {
            pts[n++] = i; pts[n++] = 0f; pts[n++] = -half;
            pts[n++] = i; pts[n++] = 0f; pts[n++] = half;
            pts[n++] = -half; pts[n++] = 0f; pts[n++] = i;
            pts[n++] = half; pts[n++] = 0f; pts[n++] = i;
        }
        gridCount = pts.length / 3;
        FloatBuffer buf = ByteBuffer.allocateDirect(pts.length * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        buf.put(pts).position(0);

        int[] vao = new int[1];
        GLES30.glGenVertexArrays(1, vao, 0);
        gridVao = vao[0];
        GLES30.glBindVertexArray(gridVao);
        int[] vbo = new int[1];
        GLES30.glGenBuffers(1, vbo, 0);
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0]);
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, pts.length * 4, buf, GLES30.GL_STATIC_DRAW);
        GLES30.glEnableVertexAttribArray(0);
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0);
        GLES30.glBindVertexArray(0);
    }

    /* ---------------------------------------------------------------- 渲染 */

    /** 当前相机与视口的投影矩阵，拾取时也要用同一份 */
    public Mat4 viewProj() {
        float aspect = viewH == 0 ? 1f : (float) viewW / (float) viewH;
        return camera.projectionMatrix(aspect).mul(camera.viewMatrix(aspect));
    }

    public float gizmoLength() {
        return Math.max(0.9f, camera.distanceForAspect(viewH == 0 ? 1f : (float) viewW / (float) viewH) * 0.16f);
    }

    /** 隐藏 / 恢复辅助层（手柄 + 骨骼/建模叠加层）。导出视频/当前帧前置 true，导出完置回 false */
    public void setOverlayHidden(boolean hide) {
        hideOverlay = hide;
    }

    /** 同步当前选中骨骼下标（v0.16）；EditorView 在选中变化时调用，叠加层越界按无选中处理 */
    public void setSelectedBoneIndex(int index) {
        selectedBoneIndex = index;
    }

    /** 当前实时帧率（0 = 还没测到）；编辑器顶栏 FPS 显示用 */
    public float getFps() {
        return fps;
    }

    @Override
    public void onDrawFrame(GL10 unused) {
        // FPS 统计（v0.14.1）：和演示页 EngineView 同一套指数滑动平均；间隔异常（暂停/切后台）不计
        long nowUptime = SystemClock.uptimeMillis();
        if (lastFrameUptime != 0 && nowUptime > lastFrameUptime) {
            long dtMs = nowUptime - lastFrameUptime;
            if (dtMs < 1000) {
                float inst = 1000f / dtMs;
                float old = fps;
                fps = old <= 0f ? inst : (old * 0.9f + inst * 0.1f);
            }
        }
        lastFrameUptime = nowUptime;
        if (error != null) {
            // 主资源坏了：至少把屏幕清成底色，别留上一帧的脏画面
            bindDefaultTarget();
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT | GLES30.GL_DEPTH_BUFFER_BIT);
            return;
        }

        float aspect = viewH == 0 ? 1f : (float) viewW / (float) viewH;
        Mat4 vp = camera.projectionMatrix(aspect).mul(camera.viewMatrix(aspect));
        Vec3 eye = camera.position(aspect);
        Vec3 viewForward = camera.target.sub(eye).normalize();
        if (viewForward.length() < 1e-4f) viewForward = new Vec3(0f, 0f, -1f);
        // 视锥剔除：只给主 pass 的物体绘制用（阴影 pass / 手柄 / 叠加层保持原样）
        Frustum frustum = Frustum.fromViewProj(vp);

        // 1) 级联阴影：先把三张深度图画好，framebuffer / 视口会切回屏幕
        boolean shadowOn = prepareShadows(vp);

        // 2) 后处理：场景画进离屏纹理；任何失败就退回直接画屏幕
        boolean fx;
        try {
            fx = postFx != null && postFx.isReady() && postFx.beginScene();
        } catch (Throwable t) {
            fx = false;
            postFxError = "后处理运行失败，已退回直接渲染";
            releasePostFx();
        }
        if (!fx) {
            if (postFx != null && !postFx.isReady() && postFxError == null) {
                postFxError = "后处理不可用，已退回直接渲染";
            }
            bindDefaultTarget();
            GLES30.glEnable(GLES30.GL_DEPTH_TEST);
            GLES30.glDepthMask(true);
            GLES30.glDisable(GLES30.GL_BLEND);
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT | GLES30.GL_DEPTH_BUFFER_BIT);
        }

        // 3) 场景内容（网格 + 物体 + 手柄 + 叠加层）：与离屏导出共用同一段，后处理只走屏幕路径
        drawSceneContents(vp, eye, viewForward, frustum, shadowOn);

        // 4) 后处理收尾：描边 + 暗角画到屏幕
        if (fx) finishPostFx();

        purgeCustoms();
        purgeTextures();
    }

    /**
     * 离屏渲染一帧（MP4 导出 / 当前帧 PNG 用）。等价于 renderOffscreen(w, h, false)（非后处理）。
     * 只能在 GL 线程调用（EditorView 用 GLSurfaceView.queueEvent 调进来）。
     */
    public byte[] renderOffscreen(int w, int h) {
        return renderOffscreen(w, h, false);
    }

    /**
     * 离屏渲染一帧（MP4 导出 / 当前帧 PNG 用）。只能在 GL 线程调用（EditorView 用 GLSurfaceView.queueEvent 调进来）。
     *
     * 把当前场景/相机按 w×h 画进临时 FBO（RGBA8 颜色纹理 + 24 位深度 renderbuffer）。
     * withPostFx=false：直接走"非后处理"那条绘制路径：阴影、贴图、程序化材质、地面网格、物体都在，
     *   只是不做描边/暗角后处理（导出视频不要暗角）。
     * withPostFx=true（v0.13.0）：用临时 PostFx（init(w,h)）把场景画进它自己的离屏纹理，顺序是
     *   beginScene → drawSceneContents → endSceneAndDrawTo(w,h,临时导出 FBO)，再从导出 FBO 读回；
     *   临时 PostFx 在 finally 里 dispose。任何后处理失败（init 失败 / beginScene 返回 false /
     *   绘制异常 / PostFx 绘制后 ready 变 false）都自动退回非后处理路径重画，仍然返回图像；
     *   只有整体失败才返回 null。
     *
     * 顺序上阴影 pass（prepareShadows）先画，再绑场景 FBO / beginScene，避免阴影深度 pass 污染导出 FBO。
     * 读回后上下翻成顶行优先 RGBA：返回 byte[w*h*4]（行 0 = 画面顶部，不透明）。
     * 任何失败（error 非空、尺寸非法、FBO 不完整、GL 异常、内存不够）返回 null，并恢复 viewW/viewH、
     * framebuffer 绑定、viewport、清屏色和 GL 状态，不影响正常 onDrawFrame 的屏幕渲染。
     */
    public byte[] renderOffscreen(int w, int h, boolean withPostFx) {
        if (error != null) return null;
        if (w <= 0 || h <= 0) return null;
        if ((long) w * (long) h > 16000000L) return null; // 防手滑传巨尺寸：4K 以内都够用，再大直接拒绝
        int oldW = viewW;
        int oldH = viewH;
        // 导出取景一致性（v0.14.1）：旋转比例（横屏/方形）时保持和屏幕一样的"竖直取景"，只让横向视野变化；
        // 竖屏导出（9:16 等）仍按原竖屏距离，和屏幕预览一致。
        float screenAspect = viewH == 0 ? 1f : (float) viewW / (float) viewH;
        int[] oldFbo = new int[1];
        int[] oldViewport = new int[4];
        float[] oldClear = new float[4];
        int[] tex = new int[1];
        int[] rbo = new int[1];
        int[] fbo = new int[1];
        byte[] result = null;
        PostFx tempFx = null;
        try {
            GLES30.glGetIntegerv(GLES30.GL_FRAMEBUFFER_BINDING, oldFbo, 0);
            GLES30.glGetIntegerv(GLES30.GL_VIEWPORT, oldViewport, 0);
            GLES30.glGetFloatv(GLES30.GL_COLOR_CLEAR_VALUE, oldClear, 0);
            // 相机投影 / 取景都跟 viewW/viewH 有关，临时换成导出尺寸，结束时恢复
            viewW = w;
            viewH = h;

            if (!createOffscreenTarget(w, h, tex, rbo, fbo)) {
                return null; // 已建的句柄由 finally 清理
            }

            float aspect = (float) w / (float) h;
            // 投影用导出比例；相机距离用 min(导出比例, 屏幕比例)，让不同比例导出保持同一竖直取景
            float fitAspect = aspect < screenAspect ? aspect : screenAspect;
            Mat4 vp = camera.projectionMatrix(aspect).mul(camera.viewMatrix(fitAspect));
            Vec3 eye = camera.position(fitAspect);
            Vec3 viewForward = camera.target.sub(eye).normalize();
            if (viewForward.length() < 1e-4f) viewForward = new Vec3(0f, 0f, -1f);
            Frustum frustum = Frustum.fromViewProj(vp);

            // 阴影先画：它会切 FBO、用 bindDefaultTarget（读的正是我们临时设好的 viewW/viewH）。
            // 必须在使用临时 PostFx 之前完成，阴影深度 pass 才不会污染导出 FBO。
            boolean shadowOn = prepareShadows(vp);

            boolean drawn = false;
            if (withPostFx) {
                // 临时后处理：任何失败只影响本帧的"带后处理"尝试，下面会自动退回非后处理路径重画
                try {
                    tempFx = new PostFx();
                    if (tempFx.init(w, h)) {
                        // beginScene 用当前清屏色清场景 FBO（与屏幕路径 / 非后处理路径同一底色）
                        GLES30.glClearColor(0.027f, 0.027f, 0.035f, 1f);
                        if (tempFx.beginScene()) {
                            drawSceneContents(vp, eye, viewForward, frustum, shadowOn);
                            tempFx.endSceneAndDrawTo(w, h, fbo[0]);
                            // endSceneAndDrawTo 失败时内部会把 ready 置 false（见 PostFx），据此判断成功与否
                            drawn = tempFx.isReady();
                        }
                    }
                } catch (Throwable ignored) {
                    drawn = false;
                }
                if (!drawn) {
                    // 先把绑定切回导出 FBO 再放临时后处理资源，避免删掉"正在绑定"的 framebuffer
                    try {
                        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0]);
                        GLES30.glViewport(0, 0, w, h);
                    } catch (Throwable ignored) {
                        // 上下文异常时，下面非后处理路径会再绑一次
                    }
                    try {
                        if (tempFx != null) tempFx.dispose();
                    } catch (Throwable ignored) {
                        // 资源删不掉不影响重画
                    }
                    tempFx = null;
                }
            }

            if (!drawn) {
                // 非后处理（或后处理失败后的回退）：再绑回离屏 FBO 清屏；不透明底色（导出结果不靠 alpha）
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0]);
                GLES30.glViewport(0, 0, w, h);
                GLES30.glEnable(GLES30.GL_DEPTH_TEST);
                GLES30.glDepthMask(true);
                GLES30.glDisable(GLES30.GL_BLEND);
                GLES30.glClearColor(0.027f, 0.027f, 0.035f, 1f);
                GLES30.glClearDepthf(1f);
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT | GLES30.GL_DEPTH_BUFFER_BIT);

                // 与屏幕路径共用同一段场景绘制（hideOverlay 为 true 时不含手柄/叠加层）
                drawSceneContents(vp, eye, viewForward, frustum, shadowOn);
            }

            // 显式绑回导出 FBO 再读：后处理 pass 2 与回退路径的绑定 / 视口可能不同，统一收口
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0]);
            GLES30.glViewport(0, 0, w, h);

            // glReadPixels 第 0 行是画面底部 → 翻成第 0 行 = 画面顶部
            int rowBytes = w * 4;
            ByteBuffer buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder());
            buf.position(0);
            GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf);
            byte[] out = new byte[w * h * 4];
            for (int y = 0; y < h; y++) {
                buf.position(y * rowBytes);
                buf.get(out, (h - 1 - y) * rowBytes, rowBytes);
            }
            result = out;
        } catch (Throwable t) {
            // GL 上下文异常 / OOM / 任何意外：当这次导出失败，绝不往上抛
            result = null;
        } finally {
            // 先把屏幕渲染状态原样放回（哪怕上面失败了）——顺序上先解绑旧 FBO 再删临时资源，
            // 避免删掉"正在绑定"的 framebuffer 时驱动行为不一致
            try {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, oldFbo[0]);
                GLES30.glViewport(oldViewport[0], oldViewport[1],
                        Math.max(1, oldViewport[2]), Math.max(1, oldViewport[3]));
                GLES30.glClearColor(oldClear[0], oldClear[1], oldClear[2], oldClear[3]);
                GLES30.glEnable(GLES30.GL_DEPTH_TEST);
                GLES30.glDepthMask(true);
                GLES30.glDisable(GLES30.GL_BLEND);
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
            } catch (Throwable ignored) {
                // 同上
            }
            // 临时后处理资源无论如何都放掉（成功时 tempFx 还留着；失败回退分支里已置 null）
            try {
                if (tempFx != null) tempFx.dispose();
            } catch (Throwable ignored) {
                // 上下文异常时忽略
            }
            // 临时离屏资源无论如何都删掉
            try {
                if (tex[0] != 0) GLES30.glDeleteTextures(1, tex, 0);
                if (rbo[0] != 0) GLES30.glDeleteRenderbuffers(1, rbo, 0);
                if (fbo[0] != 0) GLES30.glDeleteFramebuffers(1, fbo, 0);
            } catch (Throwable ignored) {
                // 上下文异常时忽略
            }
            viewW = oldW;
            viewH = oldH;
        }
        return result;
    }

    /**
     * 建临时离屏目标：RGBA8 颜色纹理 + 24 位深度 renderbuffer + FBO，并检查完整性。
     * 已创建的句柄留在数组里，成功返回 true；失败返回 false（由调用方的 finally 统一删）。
     */
    private static boolean createOffscreenTarget(int w, int h, int[] tex, int[] rbo, int[] fbo) {
        GLES30.glGenTextures(1, tex, 0);
        if (tex[0] == 0) return false;
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0]);
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0);

        GLES30.glGenRenderbuffers(1, rbo, 0);
        if (rbo[0] == 0) return false;
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, rbo[0]);
        GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_DEPTH_COMPONENT24, w, h);
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, 0);

        GLES30.glGenFramebuffers(1, fbo, 0);
        if (fbo[0] == 0) return false;
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0]);
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D, tex[0], 0);
        GLES30.glFramebufferRenderbuffer(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT,
                GLES30.GL_RENDERBUFFER, rbo[0]);
        GLES30.glDrawBuffers(1, new int[] { GLES30.GL_COLOR_ATTACHMENT0 }, 0);
        int status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER);
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0);
        return status == GLES30.GL_FRAMEBUFFER_COMPLETE;
    }

    /**
     * 画一帧场景内容：地面网格、物体（阴影 + 贴图 + 程序化材质）、选中手柄、骨骼叠加层、建模叠加层。
     * 屏幕路径与离屏导出共用；调用前必须已绑定目标 framebuffer、设好视口并清过屏。
     * hideOverlay 为 true 时跳过手柄和叠加层（导出视频/当前帧不要辅助线，骨骼也不画）。
     * 骨骼叠加层（v0.16）与建模叠加层互斥：建模子模式下只画建模叠加层；其余模式选中带骨架物体时画骨链。
     */
    private void drawSceneContents(Mat4 vp, Vec3 eye, Vec3 viewForward, Frustum frustum, boolean shadowOn) {
        // 网格
        lineShader.use();
        lineShader.setMat4("uViewProj", vp);
        lineShader.setVec3("uColor", new Vec3(0.14f, 0.14f, 0.17f));
        GLES30.glBindVertexArray(gridVao);
        GLES30.glDrawArrays(GLES30.GL_LINES, 0, gridCount);
        GLES30.glBindVertexArray(0);

        // 物体（主 pass：光照 + 3x3 PCF 级联阴影 + 程序化材质 / 贴图）
        meshShader.use();
        meshShader.setMat4("uViewProj", vp);
        meshShader.setVec3("uLight", LIGHT_DIR);
        meshShader.setVec3("uEye", eye);
        meshShader.setVec3("uViewFwd", viewForward);
        meshShader.setFloat("uAmb", 0.36f);
        meshShader.setInt("uTexture", TEXTURE_UNIT);
        bindShadowState(shadowOn);

        for (int i = 0; i < model.objects.size(); i++) {
            SceneObject o = model.objects.get(i);
            if (o == null) continue;
            // 视锥剔除：完全在视锥外就跳过绘制（保守判定，aabb 判不了时 intersectsAabb 返回 true）
            if (!frustum.intersectsAabb(o.aabb())) continue;
            Mesh mesh;
            if (o.mesh != null) {
                mesh = customMesh(o);
                if (mesh == null) continue;
            } else {
                mesh = meshFor(o.type);
            }
            Texture tex = textureFor(o);
            drawMesh(mesh, objectMatrix(o), o.color, materialOf(o),
                    tex == null ? 0 : tex.id(),
                    tex == null ? 1f : textureScaleFor(o));
        }

        // 选中物体的三轴手柄（只在"对象"模式画；hideOverlay 时不画）
        SceneObject sel = model.selected();
        if (!hideOverlay && !hideGizmo && sel != null && editState.sub == EditState.SUB_OBJECT) {
            float len = gizmoLength();
            float thick = Math.max(0.014f, len * 0.02f);
            Vec3 p = sel.position;
            meshShader.setInt("uShadowOn", 0); // 手柄是辅助几何，不参与光影
            drawMesh(cubeMesh, Mat4.translation(new Vec3(p.x + len * 0.5f, p.y, p.z))
                    .mul(Mat4.scale(new Vec3(len, thick, thick))), AXIS_X_COLOR, 0, 0, 1f);
            drawMesh(cubeMesh, Mat4.translation(new Vec3(p.x, p.y + len * 0.5f, p.z))
                    .mul(Mat4.scale(new Vec3(thick, len, thick))), AXIS_Y_COLOR, 0, 0, 1f);
            drawMesh(cubeMesh, Mat4.translation(new Vec3(p.x, p.y, p.z + len * 0.5f))
                    .mul(Mat4.scale(new Vec3(thick, thick, len))), AXIS_Z_COLOR, 0, 0, 1f);
        }

        // 骨骼叠加层（v0.16）：只在非建模子模式、选中带骨架（且可编辑网格）物体时画；hideOverlay 时不画（导出不带）。
        // 独立于建模叠加层调用：编辑网格时让位给建模线框/顶点，互不干扰；画在最后（建模叠加层仍是最后）。
        if (!hideOverlay && !editState.inEditMode() && sel != null && sel.mesh != null
                && sel.rig != null && !sel.rig.bones.isEmpty()) {
            overlay.drawBones(vp, sel, selectedBoneIndex, density);
        }

        // 建模叠加层（hideOverlay 时不画；契约要求永远最后画）
        if (!hideOverlay && editState.inEditMode()) {
            overlay.draw(vp, sel, editState, density);
        }
    }

    /** 后处理不抛异常；失败就释放并退回直接渲染 */
    private void finishPostFx() {
        if (postFx == null) return;
        try {
            postFx.endSceneAndDraw(viewW, viewH);
        } catch (Throwable t) {
            postFxError = "后处理绘制失败，已退回直接渲染";
            releasePostFx();
            bindDefaultTarget();
        }
    }

    /** 把 framebuffer / 视口切回默认屏幕（阴影深度 pass 每帧都会抢走它们） */
    private void bindDefaultTarget() {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0);
        GLES30.glViewport(0, 0, viewW, viewH);
    }

    /**
     * 每帧准备级联阴影：算分割、每级包围球和光矩阵，然后画三遍深度。
     * 返回 false 表示这一帧没有阴影；计算/绘制出错就永久关阴影（写 shadowError）。
     */
    private boolean prepareShadows(Mat4 vp) {
        if (!shadowReady || depthShader == null || cascadeMode <= 0) return false;
        try {
            computeShadowBounds();
            if (!shadowBounds.valid) return false; // 场景里没有可投影物体

            float camNear = camera.near > 0.01f ? camera.near : 0.01f;
            float camFar = camera.far > camNear + 0.1f ? camera.far : camNear + 100f;

            if (cascadeMode >= CASCADE_COUNT) {
                float shadowFar = ShadowCascade.SHADOW_FAR;
                if (shadowFar > camFar) shadowFar = camFar;
                float[] splits = ShadowCascade.splitDepths(camNear, shadowFar, CASCADE_COUNT);
                Mat4 invVP = vp.invert();
                for (int i = 0; i < CASCADE_COUNT; i++) {
                    float sliceNear = i == 0 ? camNear : splits[i - 1];
                    Vec3[] corners = ShadowCascade.frustumSliceCorners(invVP, camNear, camFar,
                            sliceNear, splits[i]);
                    float[] bounds = ShadowCascade.fitBounds(corners);
                    // 半径放 5% 余量：法线偏移 / PCF 采样会轻微出界，留点边就不至于漏影子
                    float radius = Math.max(1f, bounds[3] * 1.05f);
                    cascadeRadii[i] = radius;
                    cascadeMatrices[i] = ShadowCascade.lightViewProj(LIGHT_DIR,
                            new Vec3(bounds[0], bounds[1], bounds[2]), radius);
                }
                cascadeSplits[0] = splits[0];
                cascadeSplits[1] = splits[1];
                cascadeSplits[2] = splits[2];
                return renderShadowPasses(CASCADE_COUNT);
            }

            // 单级回退：用所有投射体的一个包围球（v0.6 的老做法）
            cascadeRadii[0] = shadowBounds.radius;
            cascadeMatrices[0] = ShadowCascade.lightViewProj(LIGHT_DIR, shadowBounds.center,
                    shadowBounds.radius);
            cascadeSplits[0] = 1.0e9f;
            cascadeSplits[1] = 1.0e9f;
            cascadeSplits[2] = ShadowCascade.SHADOW_FAR;
            return renderShadowPasses(1);
        } catch (Throwable t) {
            bindDefaultTarget(); // 先解绑，再删贴图，避免删掉正在绑定的 FBO
            // 契约要求级联出错至少退回单级：先尝试只要第 0 级，实在不行才彻底关阴影
            if (!fallbackToSingleShadow("级联阴影计算出错，已退化为单级阴影")) {
                shadowError = "阴影计算失败，已退化为无阴影: " + t.getClass().getSimpleName();
            }
            return false;
        }
    }

    /**
     * 级联这一路运行期出错时退回单级：只留第 0 级阴影贴图，其余放掉。
     * 返回 true 表示单级还能用（shadowReady 已保持），false 表示彻底没阴影了。
     */
    private boolean fallbackToSingleShadow(String reason) {
        if (cascadeMode <= 1) {
            // 单级还出错：说明阴影这一路运行期不可靠，彻底停用，别每帧重试
            cascadeMode = 0;
            shadowReady = false;
            return false;
        }
        for (int i = 1; i < CASCADE_COUNT; i++) {
            if (cascadeMaps[i] != null) {
                try {
                    cascadeMaps[i].dispose();
                } catch (Throwable ignored) {
                    // 上下文异常时忽略
                }
                cascadeMaps[i] = null;
            }
        }
        if (cascadeMaps[0] != null && cascadeMaps[0].isReady()) {
            cascadeMode = 1;
            shadowReady = true;
            shadowError = reason;
            return true;
        }
        cascadeMode = 0;
        shadowReady = false;
        return false;
    }

    /** 逐级画深度 pass：每级都把全部投射体（非地面）从该级光相机视角画一遍 */
    private boolean renderShadowPasses(int count) {
        try {
            for (int i = 0; i < count; i++) {
                CascadeMap map = cascadeMaps[i];
                if (map == null || !map.isReady()) return false;
                map.begin();
                depthShader.use();
                depthShader.setMat4("uLightVP", cascadeMatrices[i]);
                for (int k = 0; k < model.objects.size(); k++) {
                    SceneObject o = model.objects.get(k);
                    if (o == null || o.type == SceneObject.TYPE_PLANE) continue; // 地面只接收，不投射
                    Mesh mesh = o.mesh != null ? customMesh(o) : meshFor(o.type);
                    if (mesh == null) continue;
                    depthShader.setMat4("uModel", objectMatrix(o));
                    mesh.draw();
                }
                map.end();
            }
            return true;
        } catch (Throwable t) {
            bindDefaultTarget(); // 先解绑，再删贴图
            if (!fallbackToSingleShadow("阴影渲染出错，已退化为单级阴影")) {
                shadowError = "阴影渲染失败，已退化为无阴影: " + t.getClass().getSimpleName();
            }
            return false;
        } finally {
            // 深度 pass 把 framebuffer / 视口改成了 512 的阴影贴图，无论如何都要设回来
            bindDefaultTarget();
        }
    }

    /** 按"有没有阴影 / 用几级"给主 shader 灌级联相关的 uniform 和纹理 */
    private void bindShadowState(boolean shadowOn) {
        float texel = 1f / CASCADE_SIZE;
        meshShader.setVec3("uShadowTexel", new Vec3(texel, texel, texel));
        meshShader.setFloat("uShadowBias", SHADOW_DEPTH_BIAS);
        meshShader.setInt("uShadowMap0", 0);
        meshShader.setInt("uShadowMap1", 1);
        meshShader.setInt("uShadowMap2", 2);
        int t0 = 0;
        int t1 = 0;
        int t2 = 0;
        if (shadowOn) {
            meshShader.setMat4("uLightVP0", cascadeMatrices[0]);
            meshShader.setMat4("uLightVP1", cascadeMatrices[1]);
            meshShader.setMat4("uLightVP2", cascadeMatrices[2]);
            // 每级的法线偏移按该级贴图的世界 texel 大小给（约 1 个 texel），fi 紧了不 acne
            float o0 = Math.max(0.01f, cascadeRadii[0] * 0.004f);
            float o1 = cascadeMode >= CASCADE_COUNT ? Math.max(0.01f, cascadeRadii[1] * 0.004f) : o0;
            float o2 = cascadeMode >= CASCADE_COUNT ? Math.max(0.01f, cascadeRadii[2] * 0.004f) : o0;
            meshShader.setVec3("uNormalOffset", new Vec3(o0, o1, o2));
            meshShader.setVec3("uCascadeSplit",
                    new Vec3(cascadeSplits[0], cascadeSplits[1], cascadeSplits[2]));
            meshShader.setInt("uShadowOn", 1);
            t0 = cascadeMaps[0].texture();
            t1 = cascadeMode >= CASCADE_COUNT ? cascadeMaps[1].texture() : t0;
            t2 = cascadeMode >= CASCADE_COUNT ? cascadeMaps[2].texture() : t0;
        } else {
            meshShader.setMat4("uLightVP0", IDENTITY);
            meshShader.setMat4("uLightVP1", IDENTITY);
            meshShader.setMat4("uLightVP2", IDENTITY);
            meshShader.setVec3("uNormalOffset", new Vec3(0.01f, 0.01f, 0.01f));
            meshShader.setVec3("uCascadeSplit", new Vec3(1.0e9f, 1.0e9f, 1.0e9f));
            meshShader.setInt("uShadowOn", 0);
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t0);
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t1);
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t2);
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
    }

    /**
     * 全部投射体的世界 AABB 汇总：只用来判断"有没有东西可投影"，
     * 以及级联建不全时单级回退的包围球。地面（TYPE_PLANE）不参与。
     */
    private void computeShadowBounds() {
        shadowBounds.valid = false;
        if (model == null) return;
        float minx = Float.MAX_VALUE, miny = Float.MAX_VALUE, minz = Float.MAX_VALUE;
        float maxx = -Float.MAX_VALUE, maxy = -Float.MAX_VALUE, maxz = -Float.MAX_VALUE;
        boolean any = false;
        for (int i = 0; i < model.objects.size(); i++) {
            SceneObject o = model.objects.get(i);
            if (o == null || o.type == SceneObject.TYPE_PLANE) continue;
            float[] a = o.aabb();
            if (a == null || a.length < 6) continue;
            if (!isFinite(a[0]) || !isFinite(a[1]) || !isFinite(a[2])
                    || !isFinite(a[3]) || !isFinite(a[4]) || !isFinite(a[5])) continue;
            if (a[0] < minx) minx = a[0];
            if (a[1] < miny) miny = a[1];
            if (a[2] < minz) minz = a[2];
            if (a[3] > maxx) maxx = a[3];
            if (a[4] > maxy) maxy = a[4];
            if (a[5] > maxz) maxz = a[5];
            any = true;
        }
        if (!any) return;
        float ex = (maxx - minx) * 0.5f;
        float ey = (maxy - miny) * 0.5f;
        float ez = (maxz - minz) * 0.5f;
        float sphere = (float) Math.sqrt(ex * ex + ey * ey + ez * ez);
        shadowBounds.center = new Vec3((minx + maxx) * 0.5f, (miny + maxy) * 0.5f, (minz + maxz) * 0.5f);
        shadowBounds.radius = Math.max(3f, sphere * 1.2f);
        shadowBounds.valid = true;
    }

    /** 物体渲染矩阵：自定义网格用 T*R*S；内置原语再乘类型放大系数（与原实现一致） */
    private Mat4 objectMatrix(SceneObject o) {
        if (o.mesh != null) return o.matrix();
        return Mat4.translation(o.position)
                .mul(Mat4.rotationEuler(new Vec3(
                        (float) Math.toRadians(o.rotation.x),
                        (float) Math.toRadians(o.rotation.y),
                        (float) Math.toRadians(o.rotation.z))))
                .mul(Mat4.scale(o.renderScale()));
    }

    private static int materialOf(SceneObject o) {
        int m = o.material;
        return (m < 0 || m > 3) ? 0 : m;
    }

    private static boolean isFinite(float v) {
        return !Float.isNaN(v) && !Float.isInfinite(v);
    }

    private Mesh meshFor(int type) {
        switch (type) {
            case SceneObject.TYPE_SPHERE: return sphereMesh;
            case SceneObject.TYPE_PLANE: return planeMesh;
            case SceneObject.TYPE_CYLINDER: return cylinderMesh;
            default: return cubeMesh;
        }
    }

    /** 建模要从内置原语转成可编辑网格，需要拿到它的 CPU 数据 */
    public Mesh meshForType(int type) {
        return meshFor(type);
    }

    /**
     * 每物体一份的 GPU 网格缓存（v0.16 动态 VBO 蒙皮）。
     *
     * 缓存键 = rest 网格身份(o.mesh) + meshVersion + 拓扑/顶点数/UV 布局（rest 三样 + 实际写入的源拓扑）。
     *  - rest 网格身份 / meshVersion / 拓扑 / UV 变了：重建；重建前先 dispose 旧 GPU 网格，不泄漏。
     *  - 有骨架（o.rig != null）且蒙皮结果已刷新（o.skinnedMesh 非空且顶点数 > 0）：源 = o.skinnedMesh
     *    （位置 = 当前姿态；tri/uv 由 Skeleton.deform 复用 rest，拓扑不变）。只有 rigPoseVersion 变化时
     *    走 updateInterleaved(EditMesh.interleave(o.skinnedMesh)) 原地更新 VBO：不重建、不 dispose、不泄漏，
     *    法线随蒙皮后的位置在 interleave 里重算（平面着色）。o.skinnedMesh 每次 deform 都是新对象，
     *    所以不能拿它的引用当缓存键，改用 rigPoseVersion。
     *  - 无骨架物体：源 = rest 网格，缓存命中直接返回，不重传 VBO，行为与旧版一致。
     *  - 骨架刚移除 / 蒙皮结果暂时为空 / 姿态版本对不上但拓扑没变：同样用 updateInterleaved 换成当前源
     *    （如 rest 位置），仍不重建；只有拓扑对不上或更新失败才落到重建。
     *  - 建/更新失败（网格异常/GL 异常）返回 null，不往外抛；同一状态建失败后不每帧重试。
     */
    private Mesh customMesh(SceneObject o) {
        if (o == null) return null;
        MeshData rest = o.mesh;
        Integer key = Integer.valueOf(o.id);
        CustomEntry e = customs.get(key);

        // 没有 rest 网格（调用方本应先判 o.mesh != null）：释放旧缓存兜底
        if (rest == null) {
            if (e != null) {
                if (e.mesh != null) {
                    try {
                        e.mesh.dispose();
                    } catch (Throwable ignored) {
                        // 上下文异常时忽略
                    }
                }
                customs.remove(key);
            }
            return null;
        }

        // 当前应显示的源：有骨架且蒙皮结果已刷新 → 蒙皮网格；否则 rest（与 v0.14 数据源规则一致）
        boolean skinned = o.rig != null && o.skinnedMesh != null && o.skinnedMesh.vertexCount() > 0;
        MeshData src = skinned ? o.skinnedMesh : rest;

        // 1) rest 缓存键：rest 身份 + meshVersion + 拓扑/顶点数/UV 布局
        boolean restKeySame = e != null
                && e.rest == rest
                && e.restVersion == o.meshVersion
                && e.restVertexCount == rest.vertexCount()
                && e.restIndexCount == rest.tri.length
                && e.restUv == rest.uv;

        if (restKeySame) {
            boolean topoSame = e.topoVertexCount == src.vertexCount()
                    && e.topoIndexCount == src.tri.length
                    && e.topoUv == src.uv;
            // 状态没变：直接返回（上次建失败 e.mesh == null 时也直接返回 null，不每帧重试）
            if (topoSame && e.skinned == skinned && e.poseVersion == o.rigPoseVersion) {
                return e.mesh;
            }
            // 仅姿态/蒙皮可用性变化、拓扑没变：原地更新 VBO，不重建不 dispose
            if (topoSame && e.mesh != null) {
                try {
                    float[] verts = EditMesh.interleave(src);
                    if (e.mesh.updateInterleaved(verts)) {
                        e.skinned = skinned;
                        e.poseVersion = o.rigPoseVersion;
                        return e.mesh;
                    }
                } catch (Throwable ignored) {
                    // 更新失败（长度对不上 / GL 异常）→ 落到重建；旧网格在重建前释放
                }
            }
            // 拓扑变了 / 更新失败 / 之前建失败：重建
        }

        // 2) 重建（rest 键变了，或拓扑对不上 / 更新失败）
        if (e == null) {
            e = new CustomEntry();
            customs.put(key, e);
        }
        if (e.mesh != null) {
            try {
                e.mesh.dispose();
            } catch (Throwable ignored) {
                // 忽略释放异常；下面会新建一份
            }
        }
        e.mesh = null;
        e.rest = rest;
        e.restVersion = o.meshVersion;
        e.restVertexCount = rest.vertexCount();
        e.restIndexCount = rest.tri.length;
        e.restUv = rest.uv;
        e.topoVertexCount = src.vertexCount();
        e.topoIndexCount = src.tri.length;
        e.topoUv = src.uv;
        e.skinned = skinned;
        e.poseVersion = o.rigPoseVersion;
        try {
            // 带 UV 的导入网格把每角 uv 一起传上去（attribute 2）；uv 为 null 时等价旧行为。
            // 蒙皮只改位置，法线由 interleave 按蒙皮后的位置重算（平面着色，棱角正确）
            e.mesh = Mesh.createSequential(EditMesh.interleave(src), src.uv);
        } catch (Throwable t) {
            // 网格异常（太大/索引坏了）：状态已记录，同样的键/姿态下不再每帧重试刷日志
            e.mesh = null;
        }
        return e.mesh;
    }

    /** 物体删掉后把它的 GPU 网格也放掉，不然反复增删会一直漏 */
    private void purgeCustoms() {
        if (customs.size() <= model.objects.size()) return;
        Iterator<Map.Entry<Integer, CustomEntry>> it = customs.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, CustomEntry> en = it.next();
            if (model.byId(en.getKey().intValue()) == null) {
                CustomEntry e = en.getValue();
                if (e.mesh != null) e.mesh.dispose();
                it.remove();
            }
        }
    }

    /**
     * 按"物体 id + 字节数组身份"取（或创建）这张贴图。
     * 创建失败会记住失败状态，不会每帧重试；数据变了 / 物体删了才重建或释放。
     * 任何异常都返回 null，调用方据此退回程序化材质（uUseTexture=0）。
     */
    private Texture textureFor(SceneObject o) {
        if (o == null || Texture.isEmptyData(o.texture)) return null;
        Long key = Long.valueOf(Texture.cacheKey(o.id, o.texture));
        TexEntry e = textures.get(key);
        if (e != null && e.data != o.texture) {
            // 同一个物体换了图：旧纹理作废，按新数据重建
            if (e.texture != null) e.texture.dispose();
            e.texture = null;
            e.failed = false;
            e.data = o.texture;
        }
        if (e == null) {
            e = new TexEntry();
            e.data = o.texture;
            textures.put(key, e);
        }
        if (e.texture == null && !e.failed) {
            try {
                e.texture = Texture.fromBytes(o.texture);
            } catch (Throwable t) {
                e.texture = null;
            }
            if (e.texture == null) e.failed = true; // 解码/GL 失败：数据不变就不再重试
        }
        e.lastUsed = Texture.nextToken();
        return e.texture;
    }

    /**
     * 三平面贴图的缩放：让一张图大致铺满物体一次。
     * 用世界 AABB 的最长边算，方块 / 球 / 导入模型的观感就不会差太多。
     */
    private static float textureScaleFor(SceneObject o) {
        float[] a = o.aabb();
        if (a == null || a.length < 6) return 1f;
        float ex = a[3] - a[0];
        float ey = a[4] - a[1];
        float ez = a[5] - a[2];
        float max = Math.max(ex, Math.max(ey, ez));
        if (!(max > 0.05f)) max = 0.05f; // 退化网格兜底，别除出巨大缩放
        return 1f / max;
    }

    /** 物体删了释放它的贴图；超过 MAX_TEXTURES 张按最久未用释放（契约要求） */
    private void purgeTextures() {
        if (textures.isEmpty()) return;
        Iterator<Map.Entry<Long, TexEntry>> it = textures.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, TexEntry> en = it.next();
            int objectId = (int) (en.getKey().longValue() >>> 32);
            if (model.byId(objectId) == null) {
                TexEntry e = en.getValue();
                if (e.texture != null) e.texture.dispose();
                it.remove();
            }
        }
        while (textures.size() > MAX_TEXTURES) {
            int n = textures.size();
            long[] keys = new long[n];
            int[] tokens = new int[n];
            int i = 0;
            for (Map.Entry<Long, TexEntry> en : textures.entrySet()) {
                keys[i] = en.getKey().longValue();
                tokens[i] = en.getValue().lastUsed;
                i++;
            }
            int oldest = Texture.oldestTokenIndex(tokens, n);
            if (oldest < 0 || oldest >= n) break;
            TexEntry e = textures.remove(Long.valueOf(keys[oldest]));
            if (e != null && e.texture != null) e.texture.dispose();
        }
    }

    /** GL 上下文重建 / 关闭时释放所有贴图；本方法保证不抛 */
    private void releaseTextures() {
        for (TexEntry e : textures.values()) {
            if (e != null && e.texture != null) {
                try {
                    e.texture.dispose();
                } catch (Throwable ignored) {
                    // 上下文已销毁时忽略
                }
            }
        }
        textures.clear();
    }

    private void drawMesh(Mesh mesh, Mat4 modelMatrix, Vec3 color, int pattern,
                          int textureId, float textureScale) {
        if (mesh == null) return;
        meshShader.use();
        meshShader.setMat4("uModel", modelMatrix);
        meshShader.setVec3("uColor", color);
        meshShader.setInt("uPattern", pattern);
        boolean useTexture = textureId != 0;
        meshShader.setInt("uUseTexture", useTexture ? 1 : 0);
        // 只有"有贴图且这个网格带 UV 缓冲"才按 UV 采样；内置网格/手柄/地面没有 UV，保持三平面
        meshShader.setInt("uUseUv", (useTexture && mesh.hasUv()) ? 1 : 0);
        meshShader.setFloat("uTextureScale", textureScale);
        if (useTexture) {
            // 贴图固定占纹理单元 3（0/1/2 是级联阴影图）
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + TEXTURE_UNIT);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId);
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
        }
        mesh.draw();
    }
}
