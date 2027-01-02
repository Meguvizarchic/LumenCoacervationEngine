# 文档索引

文档分两层：**现行文档**随当前 `main` 同步维护；**历史快照**保留发布或调研原貌、统一归档在 [ARCHIVE.md](ARCHIVE.md)。

> **发布边界**：当前仓库版本已提升至 **`1.6.7`**（工具链 Gradle `9.9.4` / AGP `9.5.3` / Kotlin `2.5.0` / JDK `17`），包含各文档中标注的 `1.6.7` / `main` 新增公开 API。在 `1.6.7` 上线 Maven Central 前，Central 已发布稳定基线为核心/扩展 9 模块 `io.github.jichuo1:lumen-<模块>:1.6.6` 与可选桥 `lumen-bridge-meguviz-android:1.6.2`（配合 `meguviz-bom:1.2.0`）。

## 按场景快速选型

| 使用场景 | 最小模块 | 首选入口 | 相关文档 |
|---|---|---|---|
| **1. 无采样静态卡片 / 选框 / 描边**（RecyclerView 复用、无 Activity 上下文） | `lumen-engine` | `LumenActivityDelegate.staticSurfaceBackground` / `staticSelectionBackgrounds`、`LumenFluentControl.staticStrokeDrawable` / `staticBackgroundDrawable`（`1.6.7` 新增）；`LumenControlOutline.create` | [INTEGRATION_STANDARD.md](INTEGRATION_STANDARD.md) §5.3 · [FLUENT_MATERIAL.md](FLUENT_MATERIAL.md) |
| **2. 局部顶底栏 / 卡片 / Dialog 实时玻璃**（不接管根背景） | `lumen-engine` | `LumenSurfaceSession.forActivity(this)` + `ensure()` / `ensureSource()` + `LumenSurfacePresets`；`1.6.7` 新增 `trimCaches()`、`isPaused`、动态密度、按需热压力调节与 `LumenEngine.prewarmShaders()` | [SURFACE_SESSIONS.md](SURFACE_SESSIONS.md) · [VIEWPORT_CONTENT_SOURCE.md](VIEWPORT_CONTENT_SOURCE.md) |
| **3. 与 MeguvizAndroid 联合托管** | `lumen-bridge-meguviz-android` + `meguviz-bom:1.2.0` | `Activity.openLumenSurfaces()`（`1.6.7` 自动 `ON_STOP`/`ON_START` pause/resume、配置刷新与空窗校验）+ `WindowSession.bindLumenMemoryBudget()`（`1.6.7` API 37.2 单观察器扇出与三阶梯冷却释放） | [MEGUVIZ_BRIDGE.md](MEGUVIZ_BRIDGE.md) |
| **4. 全页双材质（柔光 / 高级液态）+ 悬浮栏 + 动效与弹窗** | `lumen-engine` + `lumen-motion`（+ `lumen-controls`） | `LumenActivityDelegate` + `GlowFloatingChrome` + `LumenElasticInteraction` + `LumenModalPresenter` + `LumenControls` | [INTEGRATION_STANDARD.md](INTEGRATION_STANDARD.md) · [SKIN_MOTION.md](SKIN_MOTION.md) |
| **5. Fluent 亚克力 / Mica 云母底 / Prism 棱镜玻璃控件** | `lumen-engine`（液态选中框需 `lumen-motion`） | `LumenFluentControl` / `LumenMicaBackdrop`(+`LumenMicaPreparer`) / `LumenPrismGlass`（`1.6.7` 支持 `LumenContentSource` 与 `setBackendListener`） | [FLUENT_MATERIAL.md](FLUENT_MATERIAL.md) · [MICA_MATERIAL.md](MICA_MATERIAL.md) · [PRISM_MATERIAL.md](PRISM_MATERIAL.md) |
| **6. 单选滑行 / 分段条 / 滑块 / 拖拽排序 / 独立粒子与动画资产** | `lumen-motion` / `lumen-controls` / `lumen-effects` / `lumen-assets*` | `LumenSlidingSelection`（`1.6.7` 支持可空指示器、`onSelectSettled`、`refreshHighlights()`）/ `LumenSegmentScrubBar` / `LumenSlider` / `LumenReorderCallback` / `LumenEffectLayer` / `LumenAssetSession` | [INTEGRATION_STANDARD.md](INTEGRATION_STANDARD.md) §12–13 · [P2_EFFECTS_AND_ASSETS.md](P2_EFFECTS_AND_ASSETS.md) |
| **7. 局部 Compose 原型**（单窗口局部材质与长按弹性） | `lumen-compose` | `rememberLumenComposeState` + `LumenComposeHost` + `.lumenElastic().lumenSurface(...)` | [NATIVE_COMPOSE.md](NATIVE_COMPOSE.md) |

## 现行：规范

| 文档 | 内容 | 何时更新 |
|---|---|---|
| [LumenCoacervationEngine 接入 Skill](../.agents/skills/lumen-coacervation-engine/SKILL.md) | 面向 AI 助手与开发者的盘点、选型矩阵、推荐用法、常见问题与迁移工作流 | 新增主流程、推荐用法或版本变化时 |
| [INTEGRATION_STANDARD.md](INTEGRATION_STANDARD.md) | 宿主接入的必须/应当/可以条款；代码和测试按节号引用 | 接入方式或条款变化时；节号只增不改（`VERSIONING.md` §4） |
| [API.md](API.md) | 受兼容承诺保护的全部公开声明（含版本差异与 `lumen-compose`） | 新增或改变公开声明时 |
| [ENGINEERING_RULES.md](ENGINEERING_RULES.md) | 引擎内部写法规则（隔离类清单、零分配、线程、失败隔离、CI/DEX 门禁） | 新的真机教训落成规则或隔离类增删时 |
| [BUILD_WORKFLOW.md](BUILD_WORKFLOW.md) | 工具链、严格配置缓存、CI 全量/桥接/DEX 审计与跨平台本地验证 | 构建、缓存或门禁执行方式变化时 |
| [ARCHITECTURE.md](ARCHITECTURE.md) | 分层、包职责、管线、进程级组件（内存压力/省电）与扩展点 | 新增包、管线或跨模块协作时 |
| [VERSIONING.md](VERSIONING.md) | 版本规则、持久化协议、节号约定与发布检查清单 | 每次发布（编号例外记录在这里） |
| [CENTRAL_PUBLISHING.md](CENTRAL_PUBLISHING.md) | 发布到 Maven Central：CI 产出未签名 bundle、本机签名、Portal 上传与模块边界 | Central 要求、命名空间或 `tools/central_bundle.py` 变化时 |

## 现行：功能说明

| 文档 | 内容 |
|---|---|
| [SURFACE_SESSIONS.md](SURFACE_SESSIONS.md) | 局部视效会话：自动生命周期、幂等 `ensure`、`trimCaches`/`isPaused`、动态密度、热压力自适应、共享采样线程池与预热 |
| [VIEWPORT_CONTENT_SOURCE.md](VIEWPORT_CONTENT_SOURCE.md) | 小视口来源：区域并集、overlay 坐标、精确自绘脏检测、前景探针、反馈拒绝与关闭 |
| [MEGUVIZ_BRIDGE.md](MEGUVIZ_BRIDGE.md) | 可选 Meguviz 桥：`openLumenSurfaces`（`1.6.7` 自动 pause/resume、配置刷新与空窗校验）、API 37.2 `bindLumenMemoryBudget`（单观察器扇出与三阶梯冷却释放）与兼容边界 |
| [MATERIAL_OPACITY.md](MATERIAL_OPACITY.md) | 材质浓度：所有控件通用的透明度无极调节（自 1.5.6），含设计、实现取舍与模糊半径方案 |
| [NATIVE_BACKDROP.md](NATIVE_BACKDROP.md) | 可选原生 backdrop（自 1.6.0）：API 37.2 开关、无条件安全回退语义与适用范围 |
| [VISUAL_EFFECTS.md](VISUAL_EFFECTS.md) | 局部增强：四角轮廓、融合、按压、光源、渐进模糊、质量与平台回退 |
| [P2_EFFECTS_AND_ASSETS.md](P2_EFFECTS_AND_ASSETS.md) | 传感器光源、程序化效果与粒子、Lottie / PAG / Rive 资产 |
| [NATIVE_COMPOSE.md](NATIVE_COMPOSE.md) | 原生 Compose 局部接入原型、`RememberObserver` 生命周期与待验收项 |
| [FLUENT_MATERIAL.md](FLUENT_MATERIAL.md) | Fluent 亚克力与层级：配方、回退规则、静态描边/背景工厂与接入验证 |
| [PRISM_MATERIAL.md](PRISM_MATERIAL.md) | Prism 棱镜玻璃与液态选中框：配方、自定义 `LumenContentSource`、`setBackendListener` 与动态密度 |
| [MICA_MATERIAL.md](MICA_MATERIAL.md) | 可选云母背景：Mica / Mica Alt、静态背景预算、异步预处理、内容分层与省电回退 |
| [SKIN_MOTION.md](SKIN_MOTION.md) | 自定义皮肤动画交接、可选屏幕四角适配与像素保留预算 |

## 参考与历史快照

| 文档 | 内容 |
|---|---|
| [BETTERANDROID_INITIATIVE.md](BETTERANDROID_INITIATIVE.md) | 写法倡议（非标准）；唯一强制项已写入 `ENGINEERING_RULES.md` |
| [../CHANGELOG.md](../CHANGELOG.md) | 各版本变化记录 |
| [ARCHIVE.md](ARCHIVE.md) | **历史快照归档索引**：集中收录全部 21 篇不可变 `RELEASE_x.y.z_REVIEW.md` 与 10 篇阶段性规划/审查/调研快照（原文件路径保留、不再改写） |

## 维护规则

- 行为或公开声明变化时，同一提交里更新对应的现行文档；不要在历史快照里追加新结论，新结论写进现行文档或新的发布审阅。
- 现行文档不写会过时的统计数字（文件数、测试数、隔离类个数等）；需要时给出核对命令。版本号只出现在“自 x.y 起”或发布边界说明里。
- 发布时按 `VERSIONING.md` §5 检查本索引与 [ARCHIVE.md](ARCHIVE.md)：新增现行文档归入上表，新的 `RELEASE_x.y.z_REVIEW.md` 登记到 [ARCHIVE.md](ARCHIVE.md)。
