---
name: lumen-coacervation-engine
description: 为 Android View 及局部 Compose 工程接入或迁移凝光视效引擎（LumenCoacervationEngine 1.6.7 / Central 1.6.6 基线）。当工程需要玻璃/磨砂/折射/亚克力/云母/棱镜材质、无状态静态表面工厂、长按弹性形变、锚点弹窗与预测式返回、动画资产会话，或与 MeguvizAndroid WindowSession 联合托管时触发；关键词包括 LumenSurfaceSession、LumenActivityDelegate、LumenElasticInteraction、LumenModalPresenter、openLumenSurfaces、bindLumenMemoryBudget、LumenEngine、prewarmShaders。通用计算与视频帧调度转交 MeguvizCompute / MeguvizMedia，纯 Drawable 适配器转交 MeguvizDrawable，声明式 UiScope 节点管理转交 MeguvizUI。
---

# LumenCoacervationEngine 接入与迁移

LumenCoacervationEngine 为 Android View 应用（`minSdk 27`、`compileSdk 37+`、Java/Kotlin 编译目标 `17`）提供柔光/液态玻璃、Fluent 亚克力、Mica 云母、Prism 棱镜玻璃、长按弹性形变、弹窗与全屏过渡，并支持局部 Compose 原型和 MeguvizAndroid 生命周期/内存预算桥接。

> **版本说明**：
> - **当前版本 `1.6.7`（`main`）**：Gradle `9.9.4` / AGP `9.5.3` / Kotlin `2.5.0`（`mv=2.5.0`，消费方需 Kotlin `2.4+`，推荐 `2.5.0`）/ Java `17` 不变，包含下文标注 **（`main` 新增）** / **`1.6.7`** 的全部快路径与新增公开 API。
> - **历史 Maven Central 已发布基线**：9 个核心/扩展模块为 `io.github.jichuo1:<模块>:1.6.6`；可选桥接 `io.github.jichuo1:lumen-bridge-meguviz-android:1.6.2`（配合 `io.github.jichuo1.meguviz:meguviz-bom:1.2.0`，Kotlin `2.4.21` / `mv=2.4.0` 基线）。在 `1.6.7` 正式上线 Maven Central 前，消费 Central `1.6.6` / 桥接 `1.6.2` 时不可调用标注 **（`main` 新增）** 的 `1.6.7` API。

## 第 1 阶段：盘点工程现状

改代码前先读取目标工程以下文件，并输出一份简短评估（接入模式、SDK/Kotlin 基线、潜在冲突）：

1. **构建与依赖**：读取 `gradle/libs.versions.toml`、`settings.gradle.kts`、模块 `build.gradle.kts` 与 `gradle.properties`，确认 `minSdk >= 27`、`compileSdk >= 37`（`1.6.0`/`1.6.1` 曾误要求 `37.2`，`1.6.2+` 已改回 `37`）、Java/Kotlin 编译目标 `>= 17`；核对消费方引用的是 `1.6.7` 还是历史 Central `1.6.6`。
2. **宿主结构与清单**：检查 `AndroidManifest.xml`（`enableOnBackInvokedCallback="true"`、目标页透明窗口主题）与 Activity 基类（裸 `Activity`、`AppCompatActivity`、`ComponentActivity` 或自有基类）。
3. **现有视效与常见问题盘点**：盘点自绘模糊、`RenderEffect`、`PixelCopy`、临时 `View(context)` / 临时 `LumenActivityDelegate` 取静态背景、`WeakHashMap<View, Binding>` 泄漏环、手工绑定缓存表、旧版 `onTrimMemory(UI_HIDDEN)` 转发以及是否已引入 `MeguvizAndroid`。
4. **单引擎实例限制**：确认工程未通过 shade 或包名重定位（relocate）引入两份引擎。`LumenEngine`、`SkinRepository`、`SkinRenderSessionRegistry`、`LumenMemoryPressureHub`、`LumenPowerSaveHub` 与 `LumenThermalHub` 为进程级单例，共存两份引擎会互相覆盖状态机。

## 第 2 阶段：选择模块与接入依赖

统一通过 **Maven Central** 引入（`io.github.jichuo1:<模块>:<版本>`，**不在 `meguviz-bom:1.2.0` 内**；不推荐 JitPack）。按场景只引入必需模块，不要顺手添加未使用的可选桥或播放器运行时：

| 场景 | 坐标（`1.6.7`；Central 历史基线 `1.6.6`） | 边界说明 |
|---|---|---|
| 静态背景工厂、局部表面、Fluent/Mica/Prism、全页委托 | `io.github.jichuo1:lumen-engine:1.6.7` | 必需核心，仅依赖 AndroidX core；内置全部 `*Api*` 与 `RenderTargetBackdropHandle` R8 规则 |
| 长按弹性、锚点弹窗、全屏形变、翻页/单选滑行/滑块 | `io.github.jichuo1:lumen-motion:1.6.7` | 依赖 `lumen-engine`，无 AppCompat 依赖；内置 `*Api*` 与 `Lumen*` View XML 构造器 R8 规则 |
| AppCompat 控件换装、`RecyclerView` 拖拽排序 | `io.github.jichuo1:lumen-controls:1.6.7` | 唯一引入 AppCompat/RecyclerView 的模块 |
| 局部 Compose 材质与长按弹性 | `io.github.jichuo1:lumen-compose:1.6.7` | **仅局部原型**；不含全页托管、Modal/预测返回；内置 `*Api*` R8 规则 |
| 薄膜/纸张/能量/粒子独立装饰 | `io.github.jichuo1:lumen-effects:1.6.7` | 挂在 `ViewOverlay`，不采样背后内容；内置 `*Api*` R8 规则 |
| 统一动画资产播放与格式后端 | `io.github.jichuo1:lumen-assets:1.6.7` + `-lottie`/`-pag`/`-rive` | 按格式单选；PAG/Rive 含原生 `.so`；`lumen-assets-pag` 内置 `org.libpag` JNI R8 规则 |
| 与 `MeguvizAndroid` 窗口会话及内存预算联合托管 | `io.github.jichuo1:lumen-bridge-meguviz-android:1.6.7`（Central 历史基线 `1.6.2`） | 需配合 `platform("io.github.jichuo1.meguviz:meguviz-bom:1.2.0")`；内置定向 R8 `-dontwarn` 兼容 `compileSdk 37.0` |

> **兄弟桥发布状态边界**：`lumen-bridge-meguviz-android` 在 Central 历史已发布 `1.6.2`（本仓已随引擎升至 `1.6.7`）；Meguviz 侧的 `meguviz-ui-lumen-bridge` 与 `meguviz-drawable-lumen` 尚未发布到 Maven Central，仅可源码构建（且两者当前锁定 Central `lumen-engine:1.6.6`，尚未转发 `1.6.7` 新增的 `LumenPrismGlass(LumenContentSource)`）。

## 第 3 阶段：按场景选型与快路径接入

不要混搭重复托管，先按场景选择最轻的入口模式：

### 模式 0：无采样静态背景 / 选框 / Fluent 描边（`1.6.7` 新增，最轻快路径）

适用于列表项、静态卡片或无 Activity 上下文的宿主组件——不要再创建临时 `View(context)` 或临时 `LumenActivityDelegate`：

- 静态卡片/表面背景：`LumenActivityDelegate.staticSurfaceBackground(palette, density, radiusDp = 15f)`（`1.6.7` 新增）
- 静态选框双层 `(background, foreground)`：`LumenActivityDelegate.staticSelectionBackgrounds(palette, density, radiusDp, selected)`（无会话）或 `delegate.selectionDrawables(radiusDp, selected)`（已有委托时参与实时采样）（`1.6.7` 新增）
- 无 View Fluent 静态描边/背景：`LumenFluentControl.staticStrokeDrawable(palette, density, cornerRadiusDp)` / `staticBackgroundDrawable(palette, density, options)`（`1.6.7` 新增）
- 独立控件视口描边：`LumenControlOutline.create(context, accentColor, radiusDp)` + `LumenViewportForeground.wrap(drawable)`（自 `1.6.2`）

### 模式 A：局部表面装饰（`LumenSurfaceSession`，推荐实时玻璃起点）

适用于只装饰顶栏、底栏、悬浮卡片或独立弹窗，不接管 Activity 根背景的场景：

```kotlin
// 可选空闲预热（1.6.7 新增，API 33+ 提前编译进程共享 AGSL，避开首帧 1.5–4.5 ms 尖峰）
LumenEngine.prewarmShaders()
// Activity 内推荐（自 1.6.2：自动随深浅色取中性配色，并在 super.onDestroy() 内关闭会话）
val session = LumenSurfaceSession.forActivity(this)
// 刷新主题或状态时幂等调用 ensure，取代手写 bindings Map 与 padding 保存
session.ensure(topBar, LumenSurfacePresets.floating(), content)
// 滚动容器在实际位移后传实际滚动的 View
scrollView.setOnScrollChangeListener { v, _, _, _, _ -> session.notifyScrollPositionChanged(v) }
```

- Java 调用方可直接写无参 `LumenSurfacePresets.floating()`、`card()`、`fadingBand()`、`staticPanel()`。
- 大背景裁剪多表面时使用 `LumenViewportContentSource(content, topBar, bottomBar, paddingPx = 8f)`；Prism 棱镜玻璃在 `1.6.7` 可直接传 `LumenPrismGlass(view, palette, options, session, contentSource)` 并用 `setBackendListener` 替代逐帧轮询 `diagnostics()`。
- `1.6.7` 新增 `session.trimCaches()`（仅清可重建缓存，保留前台活跃玻璃）、零分配只读属性 `session.isPaused` 与动态 `density` 自动刷新；`LiveBackdropSampler` 改用进程共享有界 2 线程池；进程级按需 `LumenThermalHub`（API 36 `addThermalHeadroomListener` → API 29 `addThermalStatusListener`）与 `binding.setQualityPressure(pressure)` 共同作用于标准 GPU 捕获倍率、软件采样像素上限与采样最小间隔。
- API 37.2 原生 backdrop 可直接在 API 27+ 无条件调用 `binding.setRenderTargetBackdropEnabled(true)`，低版本或不满足条件时引擎自动回退，无需宿主手写 `@RequiresApi(37)` 门禁。

### 模式 B：全页宿主托管（`LumenActivityDelegate`）

适用于统一管理整页双材质、悬浮栏可读性、弹性手势与锚点弹窗：

1. 在 Activity 基类组合持有 `LumenActivityDelegate`（裸 `android.app.Activity` 可直接继承 `LumenActivity`）。
2. 在授权门与早退分支**之后**调用 `lumen.prepare()`，在 `setContentView` **之后**调用 `lumen.bindRoot(root) { recreate() }`。
3. 严格按时机转发六个回调：`dispatchTouchEvent`（`super` 前）→ `onStart`（`super` 后）→ `onStop`（`super` 前）→ `onTrimMemory`/`onLowMemory`（`super` 前）→ `onDestroy`（`super` 前放入 `try/finally`）。
4. 仅表面自身变换（排序拖动、滑行选中框、滑块）转发 `lumen.notifySurfaceTransformChanged(view)` 而非 `notifyPositionChanged()`，避免触发全窗稳定底图回退闪烁；`LumenSlidingSelection`（`1.6.7` 新增）支持 `indicatorBackground = null`、`refreshHighlights()` 与 `onSelectSettled`。
5. 销毁顺序：先释放业务监听器与 `GlowFloatingChrome`、`PageTextChain`、`LumenNavigationBar`、`LumenSlider`、`LumenModalPresenter`、`ContainerMorphLauncher.clear`、`LumenElasticInteraction.dispose()`、`LumenReorderCallback.dispose()` / `ReorderDepthMotion.dispose()`（`1.6.7` 新增），再调用 `lumen.onDestroy()`，最后 `super.onDestroy()`。

### 模式 C：与 MeguvizAndroid 联合托管（`openLumenSurfaces` + `bindLumenMemoryBudget`）

`LifecycleOwner` Activity 引入 `lumen-bridge-meguviz-android` 后，一行绑定到只读 `WindowSession`：

```kotlin
// Activity.openLumenSurfaces()：销毁自动关闭；1.6.7 起前置校验非空 Window、
// 随 OnConfigurationChangedProvider 持续刷新 WindowSession 配置，并自动跟随 ON_STOP/ON_START 驱动 pause/resume（不覆写宿主手工 pause）
val surfaces = openLumenSurfaces() // 已有 WindowSession 时改为 windowSession.openLumenSurfaces()
surfaces.ensure(card, LumenSurfacePresets.card(radiusDp = 18f), content)

// API 37.2 内存预算三阶梯冷却释放（1.6.7 新增，保持 Central meguviz 1.2.0 observeProcess 兼容；
// 同进程同 Looper 单观察器扇出；API <37.2 安全返回 null，推荐传入后台 HandlerThread.looper 防 ANR）
windowSession.bindLumenMemoryBudget(looper = budgetThread.looper, session = surfaces) { budgetBytes ->
    // 恒在主线程回调，budgetBytes 为平台触发上限；
    // 轻度超限（<115%）在 60s 冷却期内按 trimCaches() -> session.releaseGraphics() -> LumenEngine.releaseGraphics() 三阶递进
}
```

若同时使用 `MeguvizUI` 的 `UiScope` 或 `MeguvizDrawable` 适配器，销毁时必须先关 binding，再关 `WindowSession`；未使用 `openLumenSurfaces()` 托管的会话须显式 `surfaces.close()`。

### 模式 D：局部 Compose 原型（`lumen-compose`）

仅用于单个窗口内的局部材质和长按弹性（不支持全页托管、Modal 形变、预测返回或原生回弹反采样）：

- 每个 `LumenComposeHost` 在同层创建独立的 `rememberLumenComposeState(palette)`，Dialog 内需单独创建（`1.6.7` 起 `LumenComposeState` 实现 `RememberObserver` 在离场时自动关闭，并在缩容 `maxSurfaces` 时驱逐多余表面）。
- Modifier 顺序固定为 `.lumenElastic().lumenSurface(state, options, enhancements, key)`；输入框、滑块与业务长按控件设 `lumenElastic(enabled = false)`。

### 核心约束与注意事项

- **避免使用 `WeakHashMap<View, LumenSurfaceBinding>`**：`LumenSurfaceBinding` / 引擎 `Drawable` 经会话、`Group` 与 `Drawable.callback` 链路间接强引用 `View`。将它们作为 `WeakHashMap<View, *>` 的 value 会形成强引用环导致 Activity/View 内存泄漏。刷新直接调用幂等 `session.ensure(...)` 即可，若确需外挂索引应将 value 包在 `WeakReference` 中并在退场清理。
- **线程与对象归属**：除 `LumenMicaImage.prepare`（`@WorkerThread`）、`LiquidBackgroundStore` 写入/预览解码及 `bindLumenMemoryBudget` 后台 `HandlerThread` 监听外，其余公开 API 必须在主线程调用；表面 `Drawable` 只能作为单个 `View.background`；`source` 不得包含表面自身。
- **材质互斥与逐帧零分配**：`LumenFluentControl`、`LumenPrismGlass` 与 `LumenControlShadow` 不叠加在同一 View 上；`LumenMicaBackdrop` 仅装在窗口底层，不与 `bindRoot()` 共管同一 View；透明度动画用 `setMaterialOpacity` / `LumenMaterialOpacityScope`，不要逐帧 `update(options.copy(...))`。
- **不缓存实时引擎与契约断言**：使用 `GlowFloatingChrome` 时传 `{ lumen.engine }`；`LumenEngine.CONTRACT_VERSION` 当前为 `1`。
- **API 34–37.2 分级内存裁剪与省电/热压力枢纽**：引擎在首次拿到 `Context` 时自动在 `Application` 注册分级回调——`TRIM_MEMORY_RUNNING_LOW`（10）/ `BACKGROUND`（40）/ `MODERATE`（60）触发 `onTrimCaches()`（`LumenSurfaceSession.trimCaches()` 与 `ControlShadowTextureCache.onTrimCaches()`，仅修剪可重建缓存且保留活跃玻璃），`RUNNING_CRITICAL`（15）/ `>= COMPLETE`（80）与 `onLowMemory` 全量释放，`UI_HIDDEN`（20）与 `RUNNING_MODERATE`（5）忽略。宿主不要在 `UI_HIDDEN`（20）手动调 `releaseGraphics()`。全进程省电广播与热压力推送分别由 `LumenPowerSaveHub`、`LumenThermalHub` 按需合并管理。
- **AGP 9 R8 Full-Mode 开箱即用**：`lumen-engine`（含 `RenderTargetBackdropHandle`）、`lumen-motion`、`lumen-effects`、`lumen-compose`、`lumen-assets-pag`（`org.libpag` JNI）与 `lumen-bridge-meguviz-android` 在 `1.6.7` 均自带消费者 R8 规则，宿主无需手工补写高版本隔离或 libpag keep 规则。

> **按需深入阅读**：完整模块坐标、全部 API 签名（含版本标记）与参数范围见 [API 与模块速查](references/api-and-modules.md)；存量代码 8 组常见问题迁移对照、联合关闭顺序、高频排障与安全回退见 [迁移对照与排障](references/migration-patterns.md)。

## 第 4 阶段：验证与交付清单

1. **消费方验证**：
   - 执行 `./gradlew :app:assembleDebug :app:testDebugUnitTest` 验证 `checkAarMetadata` 与编译通过。
   - 若修改了宿主调用点，在目标设备/模拟器核对静态与滚动画面、横竖屏/折叠屏 DPI 与深浅色切换、淡入动画与开发者选项“不保留活动”进出无会话泄漏。
2. **本库源码自检**（修改本仓库或复合构建联调时执行）：
   - 全量构建、单元/契约与 Lint：
     - Linux/macOS：`./gradlew assembleDebug testDebugUnitTest :sample:testReleaseUnitTest lintDebug --console=plain --no-daemon`
     - Windows：`.\gradlew.bat assembleDebug testDebugUnitTest :sample:testReleaseUnitTest lintDebug --console=plain --no-daemon`
   - 完整 CI 任务图（含 AAR/源码包/Sample R8 Release APK）：附加 `bundleReleaseAar sourceReleaseJar :sample:assembleRelease -Plumen.verifySampleR8=true`
   - Meguviz 桥源码联调：`./gradlew -Plumen.meguviz=true :lumen-bridge-meguviz-android:assembleDebug :lumen-bridge-meguviz-android:testDebugUnitTest :lumen-bridge-meguviz-android:lintDebug :sample:assembleDebug --console=plain --no-daemon`
   - 工具单测与 Debug/R8 Release DEX 审计：`python3 -m unittest discover -s tools -p 'test_*.py' -v`、对 Debug APK 及 R8 Release APK（带 `--mapping`）运行 `python3 tools/audit_checkcast.py <apk> "$ANDROID_HOME/platforms/android-37.2/data/api-versions.xml" "$ANDROID_HOME/build-tools/37.0.0/dexdump" 27 --fail-on-unexpected --require-method 'org.libpag.PAGFile.<init>(J)V'`
3. **失败与回退核对**：
   - `LumenEngine.selectMaterial` 返回 `false` 时，确认界面开关已还原且提示失败；`true` 时已触发 `recreate()`。
   - `bindRoot` 的 `onFailure` 只在整套高级材质不可用且回退持久化后触发；`LumenSurfaceSession` 在预算或平台受限时自动降级为 `SOFTWARE` / `STATIC`。
4. **交付摘要**：总结变更文件、采用的托管模式（无状态静态 / 局部 / 全页 / Meguviz 桥 / Compose）、依赖基线（Central `1.6.6` vs `1.6.7`）、实际执行的验证命令与通过情况，并标明尚未实机覆盖的环境。
