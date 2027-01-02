# API 与模块速查

本速查覆盖 `LumenCoacervationEngine` 当前版本 **`1.6.7`**（`main`）与历史 Maven Central 基线 `1.6.6`（`lumen-bridge-meguviz-android` Central 历史基线 `1.6.2`；契约版本 `LumenEngine.CONTRACT_VERSION = 1`）。凡标注 **（当前 `main` / 下一版本新增）** 的声明均包含在 **`1.6.7`** 中，尚未包含在已发布的 Central `1.6.6` / 桥接 `1.6.2` 制品中。

## 1. 仓库坐标与工具链基线

- **Maven Central（主分发渠道，不在 `meguviz-bom:1.2.0` 内；不推荐 JitPack）**：
  - 核心与扩展 9 模块：`io.github.jichuo1:<模块>:1.6.7`（Central 历史已发布基线 `1.6.6`）
  - 可选 MeguvizAndroid 桥：`io.github.jichuo1:lumen-bridge-meguviz-android:1.6.7`（Central 历史已发布基线 `1.6.2`，配合 `platform("io.github.jichuo1.meguviz:meguviz-bom:1.2.0")`）
- **本地仓库 / 复合构建**：
  - 本地出版：`com.lumen.coacervation.engine:<模块>:1.6.7`（运行 `publishAllPublicationsToProjectLocalRepository` 输出至 `build/repo`）
- **工具链与 SDK 基线**：
  - `minSdk`: `27`（Android 8.1）
  - `compileSdk`: `37` 及以上（`1.6.0`/`1.6.1` 曾误要求 `37.2`，`1.6.2+` 已改回 `37`；仅库自身编译内部原生 backdrop 时用 `37.2`）
  - `targetSdk`: `37`（示例基线）
  - `Java / Kotlin JVM Target`: **`17`**
  - **当前版本 `1.6.7`（`main`）**：Gradle **`9.9.4`**、AGP **`9.5.3`**、Kotlin **`2.5.0`**（`mv=2.5.0`，消费方需 Kotlin `2.4+`，推荐 `2.5.0`）、JDK `17`
  - **历史 Central `1.6.6` / Meguviz `1.2.0`**：Kotlin `2.4.21`（`mv=2.4.0`，消费方 `2.3+`）
  - 混淆（AGP 9 R8 Full-Mode）：引擎自身不使用反射、AGSL 着色器以字符串常量内联；`1.6.7` 各模块已内置消费者 R8 规则（`lumen-engine` 覆盖全部 `*Api*` 与非版本接口 `RenderTargetBackdropHandle`、`lumen-motion` 覆盖 `*Api*` 与 `Lumen*` View XML 构造器、`lumen-effects`/`lumen-compose` 覆盖 `*Api*`、`lumen-assets-pag` 保留 `org.libpag.**` / `org.extra.relinker.**` / `org.extra.tools.**` JNI 入口、`lumen-bridge-meguviz-android` 附带 `META-INF/proguard` 定向 `-dontwarn` 兼容 `compileSdk 37.0`），宿主无需手工补写规则

## 2. 全部模块矩阵

| 模块 | Maven Central 坐标（`1.6.7`） | 核心传递依赖 | 职责与适用范围 |
|---|---|---|---|
| `lumen-engine` | `io.github.jichuo1:lumen-engine:1.6.7` | `androidx.core:core-ktx` | 柔光与高级材质、局部会话（`trimCaches`/`isPaused`/动态密度/按需热压力）、静态表面工厂、悬浮栏可读性、回弹视口、触摸光晕、Fluent/Mica/Prism、控件软阴影、材质浓度 |
| `lumen-motion` | `io.github.jichuo1:lumen-motion:1.6.7` | `lumen-engine` | 长按弹性、可打断动画、锚点弹窗、全屏形变、翻页/文字链、手风琴、定位高亮、滑块/底栏/单选滑行/液态磁贴、传感器光源 |
| `lumen-controls` | `io.github.jichuo1:lumen-controls:1.6.7` | `lumen-engine`、AppCompat、RecyclerView | `SwitchCompat` / `CheckBox` / `EditText` 换装、`switchParts` 识别、`stopScroll`、长按拖拽排序 |
| `lumen-compose` | `io.github.jichuo1:lumen-compose:1.6.7` | `lumen-engine`、`lumen-motion`、Compose BOM `2026.09.00` | **局部原型**：Compose 局部材质、背景采样、Lazy 生命周期、`RememberObserver` 清理与长按弹性；不含全页托管/Modal/预测返回 |
| `lumen-effects` | `io.github.jichuo1:lumen-effects:1.6.7` | `lumen-motion` | `LumenEffectLayer`（薄膜、纸张、有限能量与粒子，`ViewOverlay` 独立装饰） |
| `lumen-assets` | `io.github.jichuo1:lumen-assets:1.6.7` | `lumen-motion` | `LumenAssetSession` 统一播放会话、预算门控与后台解码线程管理 |
| `lumen-assets-lottie` | `io.github.jichuo1:lumen-assets-lottie:1.6.7` | `lumen-assets`、`com.airbnb.android:lottie:6.7.1` | `LumenLottieFactory`（JSON 与内嵌 Base64 位图，不解析网络/字体） |
| `lumen-assets-pag` | `io.github.jichuo1:lumen-assets-pag:1.6.7` | `lumen-assets`、`com.tencent.tav:libpag:4.5.98-noffavc` | `LumenPagFactory`（自带原生 `.so`，禁用磁盘缓存；`1.6.7` 内置 `org.libpag` JNI R8 规则） |
| `lumen-assets-rive` | `io.github.jichuo1:lumen-assets-rive:1.6.7` | `lumen-assets`、`app.rive:rive-android:11.14.0` | `LumenRiveFactory`（保留 `11.14.0` 以兼容 `minSdk 27`；默认 `CANVAS` 后端） |
| `lumen-bridge-meguviz-android` | `io.github.jichuo1:lumen-bridge-meguviz-android:1.6.7`（Central 历史 `1.6.2`） | `lumen-engine`、`meguviz-bom:1.2.0`、`meguviz-android-window`、`meguviz-android-lifecycle` | 把 `LumenSurfaceSession` 与 API 37.2 内存预算观察绑定到 `MeguvizAndroid` `WindowSession`；源码内需 `-Plumen.meguviz=true` 纳入构建 |

## 3. 关键 API 签名速查

> 除 `LumenMicaImage.prepare`（`@WorkerThread`）、`LiquidBackgroundStore.importFromUri` / `restoreAutomatic` / `decodePreview`（后台线程）及 `bindLumenMemoryBudget` 后台 `HandlerThread` 监听外，所有 UI 与渲染 API 必须在主线程调用。

### 3.1 进程级入口（`com.lumen.coacervation.engine`）

```kotlin
object LumenEngine {
    const val VERSION: String
    const val CONTRACT_VERSION: Int = 1

    @MainThread @JvmStatic fun configure(config: LumenEngineConfig)
    @JvmStatic val config: LumenEngineConfig
    @JvmStatic fun requestedMaterial(context: Context): SkinId
    @MainThread @JvmStatic @JvmOverloads
    fun selectMaterial(context: Context, material: SkinId, realtimeCapture: Boolean? = null): Boolean
    @JvmStatic fun isRealtimeCaptureEnabled(context: Context): Boolean
    @JvmStatic fun setRealtimeCaptureEnabled(context: Context, enabled: Boolean): Boolean
    /** 1.6.7 新增：API 33+ 空闲预热进程共享 AGSL 着色器，避开首帧 1.5–4.5 ms 编译尖峰；低版本空操作。 */
    @MainThread @JvmStatic fun prewarmShaders()
    /** 释放全部会话图形资源；内置 Application 回调已在 1.6.7 升级为 API 34–37.2 分级裁剪（10/40/60 触发 onTrimCaches，15/≥80 全量释放，20/5 忽略）。 */
    @MainThread @JvmStatic fun releaseGraphics()
}
```

### 3.2 局部视效会话与扩展材质（`com.lumen.coacervation.engine.host`）

- **会话构造与工厂**：
  - `LumenSurfaceSession(context: Context, palette: LumenPalette, options: LumenSurfaceSessionOptions = LumenSurfaceSessionOptions())`
  - `LumenSurfaceSession.forActivity(activity: Activity, palette: LumenPalette = LumenPalette.neutral(dark), options: LumenSurfaceSessionOptions = LumenSurfaceSessionOptions()): LumenSurfaceSession`（`@JvmStatic @JvmOverloads`，Activity 销毁时在 `super.onDestroy()` 内自动关闭）
- **绑定与更新**：
  - `bind(view, surface = LumenSurfaceOptions(), source: View? = null): LumenSurfaceBinding` / `bind(view, surface, source: View?, enhancements)`
  - `bindSource(view, surface, source: LumenContentSource?, enhancements = DEFAULT)`
  - `ensure(view, surface = LumenSurfaceOptions(), source: View? = null)` / `ensure(view, surface, source: View?, enhancements)` / `ensureSource(view, surface, source: LumenContentSource?, enhancements = DEFAULT)`（幂等绑定）
  - `bindTarget(target, surface = DEFAULT, source = null, enhancements = DEFAULT)` 与非抛异常版 `tryBindTarget(...) : LumenSurfaceBinding?`（满载或关闭时返回 `null`）
  - `notifyScrollPositionChanged(scrollHost: View)`、`notifyPositionChanged()`、`notifyContentChanged()`
  - `updatePalette(value)`、`updateOptions(value)`、`pause()`、`resume()`、`trimCaches()`（`1.6.7` 新增，仅释放可重建缓存且不降级活跃玻璃）、`releaseGraphics()`、`val isPaused: Boolean`（`1.6.7` 新增）、`val isClosed: Boolean`、`diagnostics()`、`performanceDiagnostics()`、`close()`
  - 自适应后端（`1.6.7`）：动态 `density` 自动刷新；`LiveBackdropSampler` 改用进程共享有界 2 线程池（队列上限 `64`、核心线程 `30 s` 超时回收）；进程级按需 `LumenThermalHub`（API 36 `addThermalHeadroomListener` → API 29 `addThermalStatusListener`）与 `LumenSurfaceBinding.setQualityPressure(pressure)` 共同作用于标准 GPU 捕获倍率、软件像素上限与最小采样间隔；`LumenSurfaceSession` 与 `ControlShadowTextureCache` 同步响应 `LumenMemoryPressureListener.onTrimCaches()`
- **预设与选项简写**：
  - `LumenSurfacePresets.floating(material = FROSTED)`、`card(radiusDp = 16f, material = FROSTED)`、`fadingBand(hold = 0.25f, end = 1f, intervalMs = 0L)`、`staticPanel()`（均支持 Java 无参调用）
  - `LumenSurfaceOptions.withTint(opacity: Float): LumenSurfaceOptions`
  - `LumenPresetInputPolicy`（`1.6.7` 公开：`MIN_LENGTH = 2`、`MAX_LENGTH = 16_384`、`MAX_DEPTH = 16`、`validate(text)`）
- **视口裁剪与共享录制**：
  - `LumenViewportContentSource(source/content, regions)` 与简写 `LumenViewportContentSource(source/content, vararg surfaces: View, paddingPx: Float = 0f)`、`sync(): Boolean`、`close()`
  - `LumenDrawableScene.create(hardware: Boolean, scale: Float = 1f)`、`record(drawable, width, height)`、`draw(canvas)`、`close()`
- **独立控件与扩展材质**：
  - `LumenControlOutline.create(context, accentColor, radiusDp, emphasized = false): Drawable`、`LumenViewportForeground.wrap(drawable): Drawable`
  - `LumenControlShadow.wrap(content, cornerRadiusDp, density, options, dark)` / `shadowOnly(...)` / `outsetPx(options, density)`
  - `LumenMaterialOpacity.set(drawable, value, legibility = AUTO)` / `get(drawable)`
  - `LumenFluentControl(view, palette, options = DEFAULT, session = null, source = null)`
    - **`1.6.7` 新增**：`LumenFluentControl.staticStrokeDrawable(palette, density, cornerRadiusDp = 4f, strokeWidthDp = 1f, accentStroke = false, enabled = true): Drawable`、`LumenFluentControl.staticBackgroundDrawable(palette, density, options = DEFAULT): Drawable`（`@JvmStatic @JvmOverloads`，无 View、无生命周期、零监听）
  - `LumenMicaBackdrop(view, palette, options = DEFAULT, image = null)`（`1.6.7` 同步动态刷新 `density`）、`LumenMicaImage.prepare(source)`、`LumenMicaPreparer()`
  - `LumenPrismGlass(view, palette, options = DEFAULT, session = null, source: View? = null)`
    - **`1.6.7` 新增**：次构造 `LumenPrismGlass(view, palette, options = DEFAULT, session: LumenSurfaceSession?, contentSource: LumenContentSource)`（`@JvmOverloads`）与 `setBackendListener(listener: ((LumenSurfaceBackend) -> Unit)?)`
  - `LumenSurfaceBinding.setRenderTargetBackdropEnabled(enabled: Boolean)` / `renderTargetBackdropState(): LumenRenderTargetBackdropState?`（可在 API 27+ 无条件调用，仅 API 37.2+ 满足条件的基础 `FROSTED` 背景启用原生路径，其余自动安全回退；内部经非版本接口 `RenderTargetBackdropHandle` 隔离）

### 3.3 全页宿主托管与无状态静态工厂（`host` 与 `glow`）

- **`LumenActivityDelegate`**：
  - `LumenActivityDelegate(activity, paletteProvider, controlShadowProvider = { DISABLED }, effectTuningProvider = { DEFAULT })`
  - 会话：`prepare()`、`bindRoot(root: View, onFailure: (() -> Unit)? = null): Boolean`、`val engine: GlowEngine?`
  - 回调转发：`onDispatchTouchEvent(event)`、`onStart()`、`onStop()`、`onTrimMemory(level)`、`onLowMemory()`、`onDestroy()`
  - 通知：`notifyPositionChanged()`、`notifyPositionChanged(changedView)`、`notifySurfaceTransformChanged(changedView)`、`notifyScrollPositionChanged(scrollHost)`、`bindContentSource(view)`
  - 表面与控件：`surface(...)`、`cardBackground(...)`、`floatingBackground(...)`、`topBarBackground(...)`、`selectionBackground(...)`、`modalBackground(...)`、`motionSurfaceBackground(...)`、`liquidMotionSurfaceBackgroundOrNull(...)`、`chromeOverlayBackground(...)`、`neutralWindowBackground()`、`styleActionButton(...)`、`styleSelectionControl(...)`、`styleStatusChip(...)`、`controlOutline(...)`、`installStretch(...)`、`finishStretch(...)`、`setMaterialOpacity(...)`、`diagnostics()`、`liquidWorkDiagnostics()`
  - **`1.6.7` 新增（无临时 View 静态/选框快路径）**：
    - `selectionDrawables(radiusDp: Float, selected: Boolean): SelectionDrawables?`（实例方法，已准备会话时参与实时采样）
    - `data class SelectionDrawables(val background: Drawable, val foreground: Drawable)`
    - `companion object.staticSurfaceBackground(palette, density, color = palette.surface, radiusDp = 15f, role = SurfaceRole.CARD, controlShadow = DISABLED, effectTuning = DEFAULT): Drawable`（`@JvmStatic @JvmOverloads`）
    - `companion object.staticSelectionBackgrounds(palette, density, radiusDp, selected, controlShadow = DISABLED, effectTuning = DEFAULT): SelectionDrawables`（`@JvmStatic @JvmOverloads`）
- **`LumenActivity`**：继承 `android.app.Activity`，已绑定六个生命周期/输入转发，覆盖 `resolvePalette()` / `resolveControlShadow()` / `resolveEffectTuning()` 即可。
- **`GlowFloatingChrome`**：`attach(host, edge, foregroundColor, companions, thickenHost, onForeground)`、`onContentMoved()`、`dispose()`；`engine` 参数必须传入 `{ lumen.engine }`。

### 3.4 交互、动效、效果、资产、Compose 与 Meguviz 桥

- **`lumen-motion`**：
  - `LumenElasticInteraction(activity, lumen, isExcluded, effectTuning, springSpec, rubberCurve)`：`dispatch(event, superDispatch)`、`clear()`、`installDialog(dialog)`、`dispose()`、`travelPolicy`
  - `LumenModalPresenter(activity, lumen, style = LumenModalStyle(), elastic = null, styleContent = {})`：`createContainer()`、`present(...)`、`dismiss(...)`、`captureSubPanel(...)`、`presentSubPanel(...)`、`dismissParent(...)`、`onDestroy()`
  - `ContainerMorphLauncher.launch(...)` / `clear(...)`、`ContainerMorphHost`（含 `followScreenCorners`）、`ContainerMorphController`
  - `LumenPagePager`、`LumenInlinePager`、`PageTextChain`、`LumenPageScrollView`、`SectionExpansionController`、`LumenReveal`、`LumenRecoil` / `LumenRecoilConfig`
  - `ReorderDepthMotion`：`lift` / `drop` / `cancel(view)` / `onVisualMovement`；**`1.6.7` 新增**：`cancel()`（无参）、`dispose()`
  - `LumenSlidingSelection(context, indicatorBackground: Drawable? = null, orientation = VERTICAL, notifyPositionChanged = {})`（**`1.6.7` 扩展**：`indicatorBackground` 可空且默认 `null`，新增 `onSelectSettled: ((Int) -> Unit)?` 与 `refreshHighlights()`）
  - `LumenNavigationBar`（含 `setPrismSelection`）、`LumenSegmentScrubBar`（含 `onVisualMovement`）、`LumenSlider`、`LumenMorphTile`、`LumenMaterialOpacityScope`、`LumenSensorLightController`
- **`lumen-controls`**：`LumenControls.style(root, lumen)`、`switchParts(view)`、`stopScroll(host)`、`LumenReorderCallback`（**`1.6.7` 新增** `dispose()` 与 `ReorderMotion.onCancel(view)`）
- **`lumen-effects` & `lumen-assets*`**：`LumenEffectLayer`（含 `workDiagnostics()`）、`LumenAssetSession`、`LumenLottieFactory`、`LumenPagFactory`、`LumenRiveFactory(context, renderer = CANVAS)`
- **`lumen-compose`**：`rememberLumenComposeState(palette, options)`、`LumenComposeState`（`1.6.7` 实现 `RememberObserver` 自动关闭与 `maxSurfaces` 缩容驱逐）、`LumenComposeHost(state, modifier, backdrop, content)`、`Modifier.lumenSurface(...)`、`Modifier.lumenElastic(enabled)`
- **`lumen-bridge-meguviz-android`**（包 `com.lumen.coacervation.engine.bridge.meguviz.android`）：
  - `Activity.openLumenSurfaces(palette: LumenPalette? = null, options: LumenSurfaceSessionOptions = LumenSurfaceSessionOptions()): LumenSurfaceSession`（`@file:JvmName("LumenMeguvizActivity")`；`1.6.7` 新增非空 `Window` 前置校验、随 `OnConfigurationChangedProvider` 刷新 `WindowSession` 配置（无论是否传入显式 `palette`）、`Lifecycle` 自动 `ON_STOP`/`ON_START` pause/resume 且改读 `session.isPaused`、不覆写宿主手工 `pause()`、参数冲突明示差异字段）
  - `WindowSession.openLumenSurfaces(context: Context? = null, palette: LumenPalette? = null, options: LumenSurfaceSessionOptions = LumenSurfaceSessionOptions()): LumenSurfaceSession`（`@file:JvmName("LumenMeguvizWindow")`）
  - **`1.6.7` 新增**：`WindowSession.bindLumenMemoryBudget(context: Context? = null, looper: Looper = Looper.getMainLooper(), session: LumenSurfaceSession? = null, onOverBudget: ((Long) -> Unit)? = null): Registration?`（保持 Central `meguviz 1.2.0` `MemoryBudgetObserver.observeProcess` 兼容；同进程同 `looper` 单观察器扇出，经 `ObserverSlot` 仅读一次 `snapshot()` 并去重全进程释放；支持后台 `HandlerThread.looper` 防 ANR 且退场线程已退出时安全直接关闭；传局部 `session` 且轻度超限 `< 115%` 时在 60 s 冷却期内按 `trimCaches()` → `session.releaseGraphics()` → `LumenEngine.releaseGraphics()` 三阶递进并超期自动复位；API <37.2 返回 `null`）

## 4. 与 Meguviz 家族其他库的配合边界

- **`MeguvizAndroid` + `lumen-bridge-meguviz-android`**：`lumen-bridge-meguviz-android:1.6.2` 已发布到 Maven Central（当前仓库 `1.6.7` 新增自动 pause/resume、配置刷新、空窗校验与 `bindLumenMemoryBudget`），依赖 `io.github.jichuo1.meguviz:meguviz-bom:1.2.0` 下的 `meguviz-android-window` 与 `meguviz-android-lifecycle`。使用 `openLumenSurfaces()` 时由 `WindowSession` 统一关闭 `LumenSurfaceSession`，不重复注册 Activity 生命周期回调。
- **`MeguvizUI`（`meguviz-ui-lumen-bridge`）与 `MeguvizDrawable`（`meguviz-drawable-lumen`）**：这两座桥属于 Meguviz 侧仓库，**尚未发布到 Maven Central，仅可源码构建**（且当前锁定 Central `lumen-engine:1.6.6`）。联合使用时须遵守关闭顺序：先关闭各 Drawable / UI binding，再关闭 `WindowSession`，若未由 `openLumenSurfaces()` 托管则显式关闭 `LumenSurfaceSession`。
- **`MeguvizCompute` / `MeguvizMedia`**：负责通用计算、离屏调度与视频帧管线，不提供 Android View 材质、弹性手势或 Modal 形变，与 Lumen 职责互不重叠。
