# XYZ 3D ENGINE

![XYZ 3D ENGINE](store/feature-1024x500.png)

**纯手写的 Android 3D 引擎与建模 / 动画 App。**  
OpenGL ES 3.0 · Java 8 · 零第三方依赖 · 无网络权限 · 全部在手机上开发编译。

MIT License · Android 7.0+ (API 24) · v0.16.0 · 60 个 Java 文件 / 约 2.76 万行 · 31 个测试类 / 2536 项断言

- 官网：<https://cy-ps.cn/>
- 下载 APK：<https://cy-ps.cn/download/xyz3d.apk>（或 [Releases](https://github.com/ChenyiPersonalStudio/XYZ3DE/releases)）
- 隐私政策：<https://cy-ps.cn/privacy>

## 这是什么

XYZ 3D ENGINE 是一个从零写的 Android 3D 建模与动画工具：没有 Unity/Unreal，没有第三方库，也没有服务端。

- **渲染**：OpenGL ES 3.0 管线、4× MSAA、3 级级联阴影、后处理描边/暗角、程序化三平面材质、图片贴图（UV / 三平面）、视锥剔除
- **建模**：内置原语 → 可编辑网格；面推拉、挤出、拖点、拖边、边环、Loop 细分、删面、焊接、旋转体、多边形挤出、布尔运算；40 步场景快照撤销 / 重做（网格 + 位置/缩放/颜色/材质/贴图 + 增删/复制/导入）
- **骨架蒙皮**：自动 3 / 5 节骨链与权重（每顶点最多 2 骨，线性混合蒙皮）；骨骼线 / 关节可视化与点选、骨骼旋转关键帧、姿态拖动、骨架示例；GLB 骨骼 / 权重 / 旋转动画导入；动态 VBO 蒙皮
- **动画**：物体 / 相机 / 骨骼三条轨道；缓动 / 线性 / 跳变；多选、时间轴缩放、键数值、复制粘贴、撤销重做
- **导出**：MP4（5 种比例 × 540 / 720 / 1080、24 / 30 / 60 fps、起止时间、后处理开关、可取消）、当前帧 PNG、OBJ / GLB（带当前蒙皮姿态）、工程 JSON
- **工程与界面**：多工程管理、旧版单场景自动迁移、中英双语、启动动画、分享 App、崩溃记录

应用包名 `cn.cyps.xyz3d`，APK 约 265 KB。**没有申请任何系统权限（包括网络权限）**，安装后完全离线运行。

## 功能

### 建模

| 能力 | 说明 |
|---|---|
| 原语 | 球、圆柱、平面、圆锥、圆环、四棱锥、六棱柱、胶囊；一键转成可编辑网格（焊接顶点） |
| 面编辑 | 同平面整片选取、沿法线推拉、挤出并自动选中新顶面、删面（开口 / 挖洞） |
| 点 / 边编辑 | 拖顶点、拖边（同时移动两端点）、X/Y/Z 锁轴；边环选整圈并一起拖动 |
| 生成 | 全屏画截面 → 绕 Y 轴旋转体；画任意多边形 → 沿高度挤出（自交会被拦）；Loop 细分一次三角形 ×4；重合顶点焊接 |
| 布尔 | 体素有符号距离场 + Marching Cubes：并集 / 差集 / 交集，精度 48 / 64 / 96；后台线程执行，可一键撤销整个场景 |
| 撤销 | 场景快照式撤销 / 重做，最多 40 步：网格编辑、位置 / 缩放 / 颜色 / 材质 / 贴图、增删 / 复制 / 导入都能回退；「历史」面板可见；模型编辑与对象模式顶栏都有撤销 / 重做按钮 |
| 示例 | 台阶、L 形挤出、花瓶；动画示例、骨架示例（独立工程） |

### 骨架与蒙皮

- 选中物体 → `⋯ → 骨架…` → 绑定 3 / 5 节骨链：沿包围盒最长轴等距生成，根在最小端；自动权重按顶点到骨骼线段距离反比混合并归一化（每顶点最多 2 骨）
- 支持重新绑定权重、移除骨架；网格拓扑变化（挤出 / 细分 / 焊接 / 删面 / 撤销重做 / 布尔）自动重绑；只拖点 / 边 / 面时保留权重
- 骨骼可视化：选中带骨架物体时画出骨链与关节（x-ray，跟随当前姿态），选中骨骼荧光绿高亮；单指轻点关节（24dp 内）切换选中骨骼；导出视频 / 帧时不画辅助层
- 蒙皮性能：姿态变化时用动态 VBO（`glBufferSubData`）原地更新位置 / 法线，不重建 GPU 网格；rest 网格 / 拓扑变化才重建
- GLB 骨骼与动画导入：读取 `skins`（joints / inverseBindMatrices）、`JOINTS_0` + `WEIGHTS_0`、`animations[0]` 的 rotation 通道（LINEAR / STEP），自动生成骨架、每顶点最多 2 骨权重和骨骼关键帧；无 skin 的模型仍走旧导入路径
- 动画模式「轨道：骨骼」下可切骨；单指竖拖调 X、横拖调 Y（0.4°/dp），松手后打骨骼关键帧
- 播放、拖播放头、MP4 导出、PNG 导出都会实时重新蒙皮；退出动画恢复基础姿态，存盘只写基础姿态 + 骨骼轨道
- 数据写进工程 JSON 的可选字段 `rig` / `rigAnim`；旧工程没有这两个字段照常打开
- OBJ / GLB 导出带出当前蒙皮姿态（按 rig 现场蒙皮）；不导出骨骼 / 动画数据

### 动画

- 关键帧记录物体位置 / 旋转 / 缩放、相机 yaw / pitch / 距离 / 目标点、骨骼旋转；同一时刻重复打键为覆盖
- 时间轴：点选、拖动、多选批量平移、复制 / 粘贴、键缓动、键数值面板（物体 10 项 / 相机 7 项 / 骨骼 4 项）；1×–8× 双指缩放与平移
- 动画撤销 / 重做：覆盖轨道、时长、帧率、循环，最多 30 步，与网格撤销栈独立
- 示例：`动画示例（会转的方块）`（旋转 + 弹跳 + 相机环绕，4 秒循环）、`骨架示例（会扭的胶囊）`（3 节骨链 + 轻环绕相机）

### 渲染与画面

- 方向光 + 环境光 + Blinn-Phong 高光 + 边缘补光；编辑过的网格用平面着色
- 一盏方向光 + 1024² 深度贴图 + 3×3 PCF 软阴影；3 级级联（0.1–6 / 6–15 / 15–40 世界单位），按需降级为单级 / 关闭
- 后处理：1px 深度描边 + 四角暗角；FBO / shader 失败自动退回直接渲染
- 4× MSAA（自定义 EGLConfigChooser + 三级回退）；视锥剔除（6 个裁剪平面 + 保守 AABB）
- 程序化材质：素色 / 棋盘 / 条纹 / 噪点，三平面映射；任意网格可贴图片（≤1024、JPEG、最多缓存 8 张、LRU）
- 有 UV 的 OBJ / GLB 网格按 UV 采样（左上原点）；没 UV 的网格继续三平面投影

### 导入 / 导出 / 工程

- **导入**：`.obj`（`v` / `vt` / `vn`，含负索引）、`.glb`（单文件，POSITION float32 + 可选 TEXCOORD_0 + 内嵌 BIN）；分阶段进度框；上限 6 万顶点 / 4 万面 / 24 MB
- **MP4**：5 种比例（9:16 / 16:9 / 1:1 / 4:3 / 3:4）× 短边 540 / 720 / 1080、24 / 30 / 60 fps、起止时间、可选后处理；MediaCodec H.264 + MediaMuxer，进度可取消；导出时隐藏手柄与辅助层
- **PNG**：当前帧离屏渲染，同样支持 5 种比例 × 3 档尺寸
- **模型**：OBJ / GLB 导出（带 UV 时 GLB 每角展开为独立顶点）
- **工程**：多工程新建 / 切换 / 重命名 / 复制 / 删除 / 导入 JSON / 清理未使用贴图；存 App 私有目录；旧版单场景首次启动自动迁移；导出工程 JSON 到「下载」
- **分享 App**：系统分享下载链接、复制已安装 APK 作为附件分享（Android 10+，免存储权限）、复制链接；官网也有「分享 App」

### App 体验

- 冷启动约 3 秒启动动画（星芒 → 线框立方体 → 标识）；任何异常直接进主界面
- 中英双语（209 条文案，`ui/Strings`）；语言存 SharedPreferences
- 启动设备检测：Android 7.0+、OpenGL ES 3.0 硬性门槛，不达标弹警告；编辑器内再兜一层
- 崩溃记录：下次打开弹窗显示堆栈，可一键复制
- 手机单栏 / 平板与折叠屏（≥600dp）左右分栏；编辑器顶栏实时 FPS + 版本号
- 零权限：`AndroidManifest.xml` 中没有 `uses-permission`

## 代码结构

`@
app/java/cn/cyps/xyz3d/
├── MainActivity.java        演示页（星芒 + 卫星 + FPS），入口
├── engine/                  Mat4 / Vec3 / Mesh(GPU，可选 UV 缓冲) / MeshData(CPU 快照) / ShadowMap
│                            Primitives / Shader / Camera / Node / Scene / Texture
├── editor/                  SceneObject / SceneModel(JSON + anim / rig) / Picking / MeshPick
│                            EditMesh(焊接/挤出/同平面选区/旋转体/展开) / EditState
│                            AnimTrack / CameraTrack / BoneTrack / RigAnim / AnimHistory
│                            Skeleton(骨链/自动权重/蒙皮) / RigExamples
│                            EditorRenderer(渲染 + 阴影 + 材质 + 蒙皮缓存 + 离屏导出)
│                            OverlayRenderer / EditorView(GL 视图 + 触摸 + 动画/骨架交互)
├── io/                      Json / ModelImporter(OBJ + GLB) / ModelExporter / ProjectStore
└── ui/                      EditorActivity / TimelineView / ExportOptions / Mp4Exporter / VideoMath
                             Strings(中英) / ProfileView / PolygonView / TextureStore / SplashView / ShareApp ...
tools/                       31 个纯 JVM 测试（不用装 APK）
`@

分层原则：`EditMesh` / `ModelImporter` / `ShadowMap` 等只管数学、不 import Android，所以能在桌面 JVM 上测试；`Mesh` 只管上传 GPU；`MeshData` 是不可变快照，撤销栈直接存引用。

## 构建

### 在电脑上（Android SDK）

需要：

- JDK 17 或更高（`java` / `javac` / `keytool` 在 PATH 中）
- Android SDK：`platforms/android-34` 与 `build-tools`（含 `aapt`、`zipalign`、`lib/d8.jar`、`lib/apksigner.jar`）
- `zip`

`@bash
export ANDROID_HOME=/path/to/android-sdk   # 或放进 local.properties: sdk.dir=...
# 缺 SDK 组件时：
# sdkmanager "platforms;android-34" "build-tools;34.0.0"

bash build.sh
# 产物：out/xyz3d-0.15.0.apk
`@

构建链路就是脚本里的 6 步：`javac → d8 → aapt → zip(塞 classes.dex) → zipalign → apksigner`，没有 Gradle 和第三方插件。

- **签名**：仓库不包含签名密钥。首次构建若找不到 `keystore.jks`，会自动生成一个（默认密码 `android`，不入库）。发布更新包时用你自己的密钥：`KEYSTORE=/path/key.jks KS_PASS=... KEY_PASS=... bash build.sh`。已安装的 App 只能被同一把密钥签出的包覆盖升级。
- **可覆盖的环境变量**：`OUT_DIR`、`KEYSTORE`、`KS_PASS` / `KEY_PASS`、`GEN_ICONS=0`（跳过图标重生成；需要 python3 + Pillow，正常会用仓库内已提交的图标）、`ANDROID_HOME` / `ANDROID_SDK_ROOT`。脚本自动取最晚版本的 build-tools 与 platform。
- **在手机上**：这个项目最初就是在一台 Android 手机上用 Termux 风格工具链（JDK 21 + aapt + d8 + apksigner）开发和编译的；`build.sh` 会自动识别那套目录（`/data/data/com.dsharnessmobile.shell/files/apkbuild`），无需改动。其他环境按上面 SDK 路径即可。

## 测试

`@bash
bash run_tests.sh
`@

- 31 个测试类、**2536 项断言**，全部跑在普通 JVM 上，不需要设备或模拟器
- 首次运行会下载测试依赖 Robolectric `android-all`（API 34，约 131 MiB，sha256 校验）到 `build/`；可设 `ANDROID_ALL_JAR=/path/to/android-all.jar` 复用已有文件；在开发手机上会自动使用本地 jar
- 只需要 JDK 17+ 与 `curl`（首次下载）；`run_tests.sh` 会自己编译 app 和 tools，不依赖 `build.sh` 的产物
- 覆盖：网格编辑 / 布尔 / 骨架与蒙皮 / 动画轨道与撤销 / 导出参数与编解码数学 / OBJ+GLB 导入导出 / 工程存储 / 时间轴 / 字符串 / 设备门槛；其中 `RigEditTest` 用 `Unsafe` + 反射驱动 `EditorView` 逻辑
- 持续集成：`.github/workflows/ci.yml` 在每次 push / PR 上跑测试并构建 APK

<details>
<summary>31 个测试类一览（2536 项断言）</summary>

| 测试 | 断言 | 覆盖面 |
|---|---|---|
| `RigEditTest` | 222 | EditorView 动画/骨骼轨道（Unsafe + 反射）：多选/批量/数值/撤销/轨道切换/绑定/姿态拖动/重采样 |
| `GlbRigImportTest` | 153 | GLB skin/权重/旋转动画导入：骨链 rest/权重不变量/动画采样/降级 warning/坏文件容错 |
| `SceneUndoTest` | 100 | 场景快照撤销：属性/增删/复制/导入/移动一步/对象引用保持/骨架重绑/栈上限/动画不回退 |
| `ExportSkinnedTest` | 9 | 模型导出当前蒙皮姿态：与 rig.deform 一致、不依赖缓存、无骨架输出 rest |
| `ExportOptionsTest` | 272 | 导出参数：范围夹取/帧数/时间映射/合法性/全片默认/5 种比例 × 3 档尺寸换算 |
| `ProjectStoreTest` | 155 | 多工程存储：建删改查/迁移/贴图引用/清理（真磁盘） |
| `ImporterTest` | 155 | OBJ/GLB 导入：顶点/面/UV（`vt` / TEXCOORD_0）/进度回调/错误 |
| `SkeletonTest` | 114 | 骨链/自动蒙皮/矩阵/权重不变量/边界/大规模冒烟 |
| `AnimHistoryTest` | 106 | 动画撤销快照：物体/相机/骨骼轨道、时长/循环、物体 id、深拷贝、上限 |
| `ExporterTest` | 101 | OBJ/GLB 导出（含 UV）+ 导入器回读校验 |
| `ShapeTest` | 96 | 多边形三角化/挤出/五种原语/Loop 细分 |
| `EdgeTest` | 96 | 边表/删面/合并顶点/焊接/pickEdge |
| `RigSceneTest` | 89 | 骨架 JSON 往返/权重校验/结构容错/复制/包围盒跟随蒙皮/骨架示例 |
| `MeshTest` | 80 | 焊接/挤出/同平面选区/旋转体/拾取 |
| `Mp4LogicTest` | 76 | RGBA→I420/NV12 转换、帧数、翻转行（纯数学） |
| `ExamplesTest` | 68 | 三个内置示例工程（封闭/体积/包围盒） |
| `EdgeLoopTest` | 67 | 边环遍历（立方体棱/圆柱圈/退化输入） |
| `TimelineMathTest` | 66 | 时间轴坐标/缩放窗口/夹取/刻度步长/关键帧命中 |
| `RigAnimTest` | 64 | BoneTrack/RigAnim：采样与 AnimTrack 对拍/覆盖/删除/深拷贝/骨架集成 |
| `AnimExamplesTest` | 64 | 动画示例工程 JSON（物体/相机轨道/弹跳/往返） |
| `AnimationTest` | 52 | 关键帧轨道：增删/覆盖/采样/缓动/边界/深拷贝 |
| `BooleanTest` | 48 | 体素 SDF 布尔：体积/封闭性/退化输入 |
| `SceneUvTest` | 40 | 场景 JSON 的 UV 存取/旧工程兼容/编辑丢 UV |
| `TexturePlaceholderTest` | 38 | 贴图缩图系数/显存估算/缓存键/LRU |
| `StringsTest` | 37 | 中英 key 一致/占位符顺序/未知 key |
| `CameraTrackTest` | 36 | 相机轨道：yaw/pitch/距离/目标点插值/缓动/边界 |
| `CascadeTest` | 35 | 级联分割/视锥切片包围球/光矩阵 |
| `SceneAnimTest` | 30 | 场景 JSON 的 anim/cam 字段往返 + 旧场景兼容 + 坏数据容错 |
| `FrustumTest` | 24 | 视锥平面提取与保守 AABB 判定 |
| `DeviceLimitsTest` | 22 | 设备门槛/建议项 |
| `ShadowMathTest` | 21 | 阴影光矩阵/正交投影 |

</details>

测试覆盖的是逻辑与数学；GL 渲染、弹窗手感和设备相关编码器仍需真机验证。

## 设备要求

| 类型 | 要求 |
|---|---|
| 系统 | Android 7.0（API 24）以上 |
| 图形 | OpenGL ES 3.0 以上（ES2 设备无法创建渲染上下文） |
| 建议 | 堆内存 ≥ 128 MB；屏幕宽 ≥ 320 dp；≥600 dp 才启用左右分栏 |
| 软件上限 | 导入 ≤ 6 万顶点 / 4 万面 / 24 MB；阴影需要深度纹理，不支持时自动关闭 |

## 已知限制

- **GLB 导入**只支持单文件 POSITION（float32）+ 可选 TEXCOORD_0 + 内嵌 BIN；新版支持 skin（`JOINTS_0`/`WEIGHTS_0`、`skins`）与 `animations[0]` 的旋转通道（LINEAR/STEP）；不支持 Draco / meshopt、`.gltf`（外部 bin）、材质、骨骼 translation/scale/morph、CUBICSPLINE、多段动画（会 warning 并忽略）；每顶点超过 2 骨影响只取权重最大的 2 根；旋转为欧拉角线性插值而非 slerp；带 skin 的网格不做焊接 / 丢零面积面（保持权重下标）
- **模型导出**（OBJ / GLB）导出当前蒙皮姿态，但不含骨骼 / 动画数据；GLB 导出带 UV 时每角展开为独立顶点
- **贴图**：对网格做挤出 / 细分 / 布尔等编辑会丢 UV，退回三平面投影；最多缓存 8 张
- **布尔**：体素近似，贴面 / 共面接触有薄壳粘连与约 1–3% 体积误差；带骨架物体布尔后关节位置可能不匹配，需要重新绑定权重
- **骨架**：每顶点最多 2 骨、只有旋转关键帧、无 IK / 骨骼位移缩放键、欧拉角无四元数；骨链只沿包围盒最长轴生成；有骨骼线 / 关节可视化与点选（只认关节圆点、只对当前选中物体）；动态 VBO 蒙皮会在每个蒙皮网格保留一份顶点 direct buffer
- **动画**：不做灯光 / 材质关键帧；MP4 无音轨；带后处理导出会逐帧重建离屏资源，1080p 较慢；拖关键帧经过另一个键极近处（<1 ms）会覆盖；动画撤销不覆盖骨架绑定、网格编辑与物体增删
- **渲染**：只有一盏固定方向光与一张 1024² 阴影贴图；旋转体只能绕 Y 轴
- **界面**：英文模式下少量动态文案仍是中文（物体名、异常详情、撤销内置标签、骨骼名等）
- **分发**：不发布到应用商店，仅官网与 GitHub Releases 分发

计划中 / 未做：IK 与骨骼位移/缩放键、GLB 骨骼/动画导出、场景撤销覆盖骨架绑定与动画（骨架 / 动画各有独立撤销）。

## 隐私

- 不申请任何系统权限，也没有 `INTERNET` 权限：技术上无法上传数据
- 无账号、无统计 / 广告 / 崩溃上报 SDK、无设备标识符采集
- 场景与贴图保存在应用私有目录，卸载即删除；导出仅在用户主动操作时写入「下载」
- 详见 [PRIVACY.md](PRIVACY.md) 与 <https://cy-ps.cn/privacy>

## 版本

当前 **v0.16.0**（versionCode 21，2026-12-27）。完整历史见 [CHANGELOG.md](CHANGELOG.md)。

## License

[MIT](LICENSE) © 2026 CHENYI

App 本身不包含任何第三方代码或资源。测试用的 Robolectric `android-all`（Apache-2.0）只在跑测试时下载，不随 App 分发；构建使用 Android SDK 的 `aapt` / `d8` / `apksigner`。

---

## English overview

**XYZ 3D ENGINE** is a hand-written Android 3D engine, modeler and animation tool — no game engine, no third-party libraries, no server. OpenGL ES 3.0 rendering, mesh editing, boolean operations, skeletal skinning, keyframe animation (object / camera / bones), MP4 and PNG export, OBJ/GLB import-export and multi-project management are all implemented in this repository (~25k lines of Java in 60 files). The app declares no permissions at all (not even INTERNET) and runs fully offline.

- Website / APK: <https://cy-ps.cn/> · Privacy: <https://cy-ps.cn/privacy>
- Build with JDK 17+ and the Android SDK (platform 34, build-tools 34+): `bash build.sh`
- Tests: `bash run_tests.sh` (31 JVM test classes, 2536 assertions; downloads Robolectric android-all once)
- License: MIT
