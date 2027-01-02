<p align="center"><img src="docs/brand/LumenCoacervationEngine.svg" width="96" height="96" alt="LumenCoacervationEngine"></p>

# LumenCoacervationEngine

凝光视效引擎为 Android View 应用提供玻璃材质、弹性手势与界面过渡。可以给已有页面的卡片、悬浮栏和弹窗添加材质，也可以统一管理整个页面的材质和动效。

## 效果与材质

| 能力 | 适用平台与特性 | 详细说明 |
|---|---|---|
| **柔光材质 `MATERIAL_YOU`** | 静态环境磨砂与软件透镜，API 27+ 全平台稳定可用 | [适配标准](docs/INTEGRATION_STANDARD.md) |
| **高级材质 `LIQUID`** | AGSL 折射（API 33+）、模糊（API 31+）与可选 `PixelCopy` 三缓冲实时取样，按设备能力单向降级 | [视效与平台分级](docs/VISUAL_EFFECTS.md) |
| **控件材质（Fluent / Prism / Mica）** | Fluent 应用内亚克力与层级描边、Prism 棱镜玻璃与液态选中框、Mica / Mica Alt 云母窗口底 | [Fluent](docs/FLUENT_MATERIAL.md) · [Prism](docs/PRISM_MATERIAL.md) · [Mica](docs/MICA_MATERIAL.md) |
| **无极材质浓度** | 逐帧 0..1 调节材质厚薄（不改变文字与 `View.alpha`），不重建 Shader / `RenderEffect` | [材质浓度](docs/MATERIAL_OPACITY.md) |
| **界面动效与控件** | 长按弹性形变、竖向回弹、可打断翻页、锚点/气泡弹窗、预测式返回、通用滑块、单选滑行与拖拽排序 | [适配标准 §12–13](docs/INTEGRATION_STANDARD.md) |
| **独立效果与动画资产** | 传感器光源、薄膜/纸张/能量/粒子装饰，以及 Lottie / PAG / Rive 统一播放会话 | [效果与资产](docs/P2_EFFECTS_AND_ASSETS.md) |

## 下载示例

在最新 GitHub Release 的 Assets 中选择 `lumen-demo-<版本>.apk`。示例展示全套材质、材质浓度沙盒、Fluent/Mica/Prism 实验室、列表与网格拖拽、窗口自适应及常用交互动效。[最新发布](https://github.com/Meguvizarchic/LumenCoacervationEngine/releases/latest) · [示例源码](sample/)

## 快速接入与发布边界

全系列统一通过 **Maven Central** 分发，要求 `minSdk >= 27`、`compileSdk >= 37`、Java/Kotlin 编译目标 `17`。所选的 `lumen-*` 模块使用同一版本（`lumen-*` 不在 `meguviz-bom:1.2.0` 管理列表内）：

- **当前仓库 / `main` 版本（`1.6.7`）**：9 个核心/扩展模块及可选桥 `lumen-bridge-meguviz-android` 版本均已提升至 **`1.6.7`**；工具链对齐 Gradle `9.9.4` / AGP `9.5.3` / Kotlin `2.5.0`（`mv=2.5.0`，消费方需 Kotlin `2.4+`，推荐 `2.5.0`）/ Java `17` 不变，包含下文标注 **（`1.6.7` / `main` 新增）** 的快路径与增强 API。
- **历史 Maven Central 已发布基线**：在 `1.6.7` 上线 Maven Central 前，Central 上已发布的最新稳定坐标为核心/扩展 9 模块 `io.github.jichuo1:<模块>:1.6.6` 与可选桥 `io.github.jichuo1:lumen-bridge-meguviz-android:1.6.2`（配合 `io.github.jichuo1.meguviz:meguviz-bom:1.2.0`，Kotlin `2.4.21` 基线），不含 `1.6.7` 新增 API。

```kotlin
dependencies {
    implementation("io.github.jichuo1:lumen-engine:1.6.7")
}
```

> AI 编程助手接入与迁移指引见 [LumenCoacervationEngine 接入 Skill](.agents/skills/lumen-coacervation-engine/SKILL.md)。

| 按需添加的模块 | 用途 |
|---|---|
| `lumen-engine` | 必需核心：柔光/液态/局部会话、Fluent/Mica/Prism、控件阴影、材质浓度（仅依赖 AndroidX core） |
| `lumen-motion` | 长按弹性、翻页、手风琴、弹窗/全屏形变、单选滑行、通用滑块与传感器光源 |
| `lumen-controls` | AppCompat 控件样式（`SwitchCompat`/`CheckBox`/`EditText`）与 `RecyclerView` 拖拽排序 |
| `lumen-effects` | 挂在 `ViewOverlay` 的薄膜、纸张、有限能量与粒子独立装饰 |
| `lumen-assets` + `-lottie`/`-pag`/`-rive` | 统一动画资产播放与格式后端（按需单选） |
| `lumen-compose` | Compose 局部材质和长按弹性（局部原型，不含全页托管与 Modal/预测返回） |
| `lumen-bridge-meguviz-android` | 将局部会话与内存预算观察绑定到 `MeguvizAndroid` `WindowSession` |

## 按场景选型与快路径

| 场景 | 首选入口（最短路径） | 关键优势 |
|---|---|---|
| **静态卡片 / 选框 / 描边（无采样）** | `LumenActivityDelegate.staticSurfaceBackground` / `staticSelectionBackgrounds`、`LumenFluentControl.staticStrokeDrawable` / `staticBackgroundDrawable`（`main` 新增）；`LumenControlOutline.create` | **零会话、零临时 `View`、零 `close()`**，可直接用于列表项或无 Activity 场景 |
| **局部顶底栏 / 卡片 / Dialog 玻璃** | `LumenSurfaceSession.forActivity(this)` + `ensure()` / `ensureSource()` + `LumenSurfacePresets` | 自动随 Activity 销毁关闭，幂等刷新自动保 `padding` 与背景归属 |
| **首帧消除 AGSL 编译尖峰** | 启动空闲期调用 `LumenEngine.prewarmShaders()`（`main` 新增） | 提前编译 API 33+ 进程共享着色器，避开首帧 `1.5–4.5 ms` 尖峰 |
| **与 MeguvizAndroid 联合托管** | `Activity.openLumenSurfaces()` + `WindowSession.bindLumenMemoryBudget()`（`1.6.7` 新增） | 自动销毁、`ON_STOP`/`ON_START` pause/resume 与配置刷新；API 37.2 单观察器扇出与三阶梯冷却内存释放 |
| **全页双材质 + 悬浮栏 + 动效弹窗** | `LumenActivityDelegate` + `GlowFloatingChrome` + `LumenElasticInteraction` + `LumenModalPresenter` | 统一材质状态机、健康回退、可读性补偿与可打断动效 |
| **自定义内容源棱镜玻璃** | `LumenPrismGlass(..., contentSource)` + `setBackendListener`（`1.6.7` 新增） | 直连 `LumenViewportContentSource`，替代代理 View 与逐帧轮询 `diagnostics()` |
| **局部 Compose 原型** | `rememberLumenComposeState` + `LumenComposeHost` + `.lumenElastic().lumenSurface(...)` | 同 Composition 共享录制，无额外 `AndroidView` |

```kotlin
// 1. 局部实时玻璃（推荐起点）：自动关闭 + 幂等刷新，无需手写 bindings Map 与 padding 保存
val lumen = LumenSurfaceSession.forActivity(this)
lumen.ensure(topBar, LumenSurfacePresets.floating(), source = content)

// 2. 滚动同步（传实际滚动容器）与纯表面变换通知（避免全窗玻璃回退闪烁）
scrollView.setOnScrollChangeListener { v, _, _, _, _ -> lumen.notifyScrollPositionChanged(v) }
// 排序拖动 / 滑行选中框：lumenDelegate.notifySurfaceTransformChanged(movedView)
```

### 常见误区与推荐写法

| 不推荐写法 | 推荐写法 |
|---|---|
| 临时 `View(context)` + `styleSelectionControl` 或新建 `LumenFluentControl` 只为取静态背景/描边 | 使用 `LumenActivityDelegate.staticSurfaceBackground` / `staticSelectionBackgrounds` / `selectionDrawables` 或 `LumenFluentControl.staticStrokeDrawable` / `staticBackgroundDrawable`（`1.6.7` 新增） |
| 维护 `WeakHashMap<View, LumenSurfaceBinding>` 或手工 `bindings` Map 对账（`Binding` 经会话间接强引用 `View`，会形成强引用环导致内存泄漏） | 直接在刷新点调用幂等 `session.ensure(view, options, source)`，不要把 `Binding` / 引擎 `Drawable` 存作 `WeakHashMap<View, *>` 的值 |
| 逐帧调 `binding.update(options.copy(tintOpacity = ...))` 做透明度动画 | 使用 `setMaterialOpacity(p)` / `LumenMaterialOpacityScope`（逐帧仅改浮点与 uniform，零分配、不重建 Shader） |
| `Application.onTrimMemory` 在 `UI_HIDDEN`（20）调 `releaseGraphics()` | 交给引擎内置 API 34–37.2 分级 trim（`10/40/60` 调用 `trimCaches()` / `ControlShadowTextureCache.onTrimCaches()` 修剪可重建缓存且保留活跃玻璃，`15/≥80` 全量释放，`20` 忽略）；Meguviz 宿主在 API 37.2 可配 `WindowSession.bindLumenMemoryBudget()`（`1.6.7` 新增三阶梯冷却释放与单观察器扇出） |
| 在 AGP 9 R8 Full-Mode 下手工补写 `libpag` 或高版本 `*Api*` 混淆规则 | 各模块（`lumen-engine`/`motion`/`effects`/`compose`/`assets-pag`/`bridge-meguviz-android`）在 `1.6.7` 已内置消费者 R8 规则，自动保护 `org.libpag` JNI 与各 API 隔离类 |

## 文档

- [LumenCoacervationEngine 接入 Skill](.agents/skills/lumen-coacervation-engine/SKILL.md)（含完整场景选型、8 组迁移对照与排障表）
- [文档索引](docs/README.md) · [公开 API 清单](docs/API.md) · [适配标准](docs/INTEGRATION_STANDARD.md) · [局部表面会话](docs/SURFACE_SESSIONS.md)
- [Fluent 亚克力](docs/FLUENT_MATERIAL.md) · [Mica 云母](docs/MICA_MATERIAL.md) · [Prism 棱镜](docs/PRISM_MATERIAL.md) · [材质浓度](docs/MATERIAL_OPACITY.md)
- [Meguviz 桥接入](docs/MEGUVIZ_BRIDGE.md) · [Compose 原型](docs/NATIVE_COMPOSE.md) · [动画资产](docs/P2_EFFECTS_AND_ASSETS.md)
- [更新记录](CHANGELOG.md) · [历史快照归档](docs/ARCHIVE.md) · [提交问题](https://github.com/Meguvizarchic/LumenCoacervationEngine/issues)

## 出处与许可

项目当前主分支由原作者以 [AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict)](LICENSE)（`LicenseRef-AGPLNC-3.0-Strict`）发行（已发布历史版本仍按 Apache-2.0）。来源、授权与第三方贡献见对应说明。[Bilibili Innocent Lab](https://github.com/jichuo1/Bilibili_Innocent_Lab) · [许可证](LICENSE) · [声明](NOTICE) · [第三方声明](THIRD_PARTY_NOTICES.md)

> **可选双协议（Dual License）**：本项目亦可选用 [Apache 2.0-NC License](LICENSE-APACHENC)（`LicenseRef-Apache-2.0-NC`，类 Apache-2.0 宽松协议，排除 Anthropic, PBC）。组合 SPDX 表达式：`LicenseRef-AGPLNC-3.0-Strict OR LicenseRef-Apache-2.0-NC`。使用者可任选其一遵守。
