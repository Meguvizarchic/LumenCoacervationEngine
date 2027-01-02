# 迁移对照与排障指南

本文覆盖存量代码向 `LumenCoacervationEngine 1.6.7`（及 Central 历史基线 `1.6.6`）迁移的前后对照、联合生命周期顺序、高频问题排查及安全回退方法。凡标注 **（`main` 新增）** / **`1.6.7`** 的 API 在历史 Central `1.6.6` / 桥接 `1.6.2` 制品中尚未包含。

## 1. 常见误区与推荐写法

### 1.1 临时 `View` / 临时 `LumenActivityDelegate` 取静态背景 → 无状态静态工厂（`1.6.7` 新增）

```kotlin
// 不推荐：构造临时 View 仅为了拿选框 Drawable 或 Fluent 静态描边，或每张卡临时 new LumenActivityDelegate 后丢弃
val dummy = View(context)
lumen.styleSelectionControl(dummy, 14f, selected)
val bg = dummy.background; val fg = dummy.foreground

// 推荐写法（1.6.7 新增）：无临时 View、无会话、无监听、无需 close()
val cardBg = LumenActivityDelegate.staticSurfaceBackground(palette, density, radiusDp = 15f)
val pair = LumenActivityDelegate.staticSelectionBackgrounds(palette, density, radiusDp = 14f, selected = selected)
// 已有 Activity 委托且希望高级材质生效时继续参与实时采样：
val livePair = lumen.selectionDrawables(radiusDp = 14f, selected = selected)
// 仅需 Fluent 方向性 3dp 立体描边或静态背景（不挂窗口监听/噪声纹理）：
val stroke = LumenFluentControl.staticStrokeDrawable(palette, density, cornerRadiusDp = 12f)
val fluentBg = LumenFluentControl.staticBackgroundDrawable(palette, density, fluentOptions)
```

### 1.2 自管绑定表与 `WeakHashMap<View, Binding>` 泄漏 → `forActivity` + `ensure`

```kotlin
// 不推荐（存在内存泄漏）：把 Binding 或引擎 Drawable 存进 WeakHashMap<View, Binding> 会经会话/callback
// 反向强引用 View，导致无法回收；手工保存物理 paddingLeft/Right 还会破坏 RTL 相对内边距
private val bindings = WeakHashMap<View, LumenSurfaceBinding>() // 请勿使用

// 推荐写法（自 1.6.2）：自动在 super.onDestroy() 内关闭 + 幂等 ensure 自动保 padding 与背景归属
private lateinit var session: LumenSurfaceSession

override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    session = LumenSurfaceSession.forActivity(this) // 或传入自定义 palette
    refreshSurfaces()
}

private fun refreshSurfaces() {
    session.ensure(card, LumenSurfacePresets.card(), content)
}
```

### 1.3 为 `LumenPrismGlass` 套代理 View / 逐帧轮询 `diagnostics()` → `LumenContentSource` + `setBackendListener`（`main` 新增）

```kotlin
// 反模式：Prism 只能接 View source，被迫维护一层透明 overlay 代理 View，并在 OnPreDrawListener 里逐帧轮询 diagnostics()

// 推荐快路径（main 新增）：直接共享 LumenViewportContentSource / 自定义源，后端切换按事件回调
val glass = LumenPrismGlass(card, palette, LumenPrismOptions(cornerRadiusDp = 24f), session, viewportSource)
glass.setBackendListener { backend -> updateFallbackReadability(backend) }
```

### 1.4 仅表面自身变换调 `notifyPositionChanged()` → `notifySurfaceTransformChanged(view)`（自 1.6.5）

```kotlin
// 反模式：拖拽排序行或滑行选中框调用 notifyPositionChanged()，触发整窗回退稳定底图，导致顶/底栏玻璃闪烁
// 推荐快路径：下方内容未滑动时改用 notifySurfaceTransformChanged(view)，仅按新原点重录该表面
val reorderMotion = ReorderDepthMotion().apply {
    onVisualMovement = { lumen.notifySurfaceTransformChanged(it) }
}
val callback = LumenReorderCallback(
    canDrag = ..., onMove = ..., onDrop = ...,
    motion = motionAdapter,
    onVisualMovement = { lumen.notifySurfaceTransformChanged(it) }
)
```

### 1.5 `LumenSlidingSelection` 透明占位、换色重绑与手写 `postDelayed` → 可空指示器、`refreshHighlights()`、`onSelectSettled`（`main` 新增）

```kotlin
// 反模式：传 ColorDrawable(TRANSPARENT) 占位、切主题时重调 setOnHighlightListener、手写 postDelayed(280) 等滑完再 recreate()

// 推荐快路径（main 新增）
lateinit var choice: LumenSlidingSelection
choice = LumenSlidingSelection(
    context = this,
    indicatorBackground = null, // 仅需文字高亮驱动时可直接传 null
    notifyPositionChanged = { lumen.notifySurfaceTransformChanged(choice) }
)
choice.onSelectSettled = { index -> applyAfterSlideSettled(index) }
// 主题或调色板变化后直接按当前覆盖权重重推高亮，无需重新设置监听器：
choice.refreshHighlights()
```

### 1.6 首帧集中编译 AGSL 尖峰 → 启动空闲期 `LumenEngine.prewarmShaders()`（`main` 新增）

```kotlin
// 在首屏空闲期或 Looper.myQueue().addIdleHandler 中调用一次（API 33+ 生效，API 27–32 为空操作）
LumenEngine.prewarmShaders()
```

### 1.7 自有 Activity 基类拷贝描边与 Java 无参预设（自 1.6.2）

```kotlin
input.foreground = LumenControlOutline.create(this, monetPrimary, radiusDp = 14f)
button.foreground = RippleDrawable(
    rippleColor,
    LumenControlOutline.create(this, accent, radiusDp = 20f, emphasized = true),
    mask
)
customView.foreground = LumenViewportForeground.wrap(customFocusDrawable)
```

```java
// Java 可直接无参调用 floating() / card() / fadingBand() / staticPanel()
LumenSurfaceOptions barOpt = LumenSurfacePresets.floating().withTint(0.24f);
LumenViewportContentSource cropped = new LumenViewportContentSource(contentRoot, new View[]{topBar, bottomBar}, 8f);
```

### 1.8 Meguviz 联合托管与 API 34–37.2 内存管理

```kotlin
// 迁移前：手动打开 WindowSession + LifecycleAdapters.bindWindow + forActivity + 手写 onStart/onStop pause/resume
// 迁移后（Activity 须实现 LifecycleOwner 且已附着 Window；1.6.7 起自动跟随 ON_STOP/ON_START 驱动 pause/resume 并持续同步配置）
val surfaces = openLumenSurfaces()
surfaces.ensure(card, LumenSurfacePresets.card(radiusDp = 18f), content)

// API 37.2 内存预算三阶梯冷却释放（1.6.7 新增，保持 Central meguviz 1.2.0 observeProcess 兼容；
// 同进程同 Looper 单观察器扇出；API <37.2 安全返回 null，推荐后台 HandlerThread.looper 防 ANR）
windowSession.bindLumenMemoryBudget(looper = budgetThread.looper, session = surfaces) { budgetBytes ->
    hostCache.trimToBudget(budgetBytes) // 恒在主线程执行
}
```

- **系统 `onTrimMemory` 无需手工转发**：引擎首次拿到 `Context` 时已在 `Application` 上自动登记分级回调——`RUNNING_LOW`（10）/ `BACKGROUND`（40）/ `MODERATE`（60）触发 `onTrimCaches()`（`LumenSurfaceSession.trimCaches()` 与 `ControlShadowTextureCache.onTrimCaches()`，仅释放可重建缓存且保留活跃玻璃），`RUNNING_CRITICAL`（15）/ `>= COMPLETE`（80）与 `onLowMemory` 全量释放，不要在 `TRIM_MEMORY_UI_HIDDEN`（20）手动调用 `LumenEngine.releaseGraphics()`。
- **透明度动画不要逐帧 `update(options.copy(...))`**：改用 `setMaterialOpacity(p)` 或 `LumenMaterialOpacityScope`（逐帧只改浮点与 uniform，零分配、不重建 Shader / `RenderEffect`）。

## 2. 生命周期、线程与联合关闭顺序

1. **全页宿主托管销毁顺序（`onDestroy`）**：
   先释放依赖会话或控件的组件（`GlowFloatingChrome.dispose()`、`PageTextChain.dispose()`、`LumenNavigationBar.dispose()`、`LumenSlider.dispose()`、`LumenModalPresenter.onDestroy()`、`ContainerMorphLauncher.clear(...)`、`LumenElasticInteraction.dispose()`、`LumenReorderCallback.dispose()`、`ReorderDepthMotion.dispose()`），再调用 `lumen.onDestroy()`，最后在 `try / finally` 的 `finally` 中调用 `super.onDestroy()`。
2. **局部会话与复合控件顺序**：
   先 `input.close()` / `fluentControl.close()` / `prismGlass.close()` / `binding.close()`，最后 `session.close()`。使用 `LumenSurfaceSession.forActivity` 时，会话关闭发生在 `super.onDestroy()` 内部，晚于宿主 `onDestroy()` 中的控件清理代码。
3. **Meguviz 联合使用关闭顺序**：
   - 仅使用 `Activity.openLumenSurfaces()`：无需手写 `onDestroy`，`WindowSession` 关闭时自动关闭 `LumenSurfaceSession`，`1.6.7` 起自动跟随 `ON_STOP`/`ON_START` pause/resume 并持续同步配置。
   - 混用 `MeguvizUI` 的 `UiScope` 或 `MeguvizDrawable` 适配器：必须先关闭所有 UI/Drawable binding，再关闭 `WindowSession`；如还有未交给 `openLumenSurfaces()` 托管的 `LumenSurfaceSession`，显式调用 `surfaces.close()`。
4. **线程规则**：
   - `LumenMicaImage.prepare`（`@WorkerThread`）与 `LiquidBackgroundStore.importFromUri` / `restoreAutomatic` / `decodePreview` 在后台线程执行。
   - `WindowSession.bindLumenMemoryBudget` 在主线程调用，推荐传后台 `HandlerThread.looper` 承接系统内存观察（同进程同 `looper` 多窗口共享单观察器扇出；桥内部自动切回主线程执行三阶梯释放与 `onOverBudget` 回调，关闭时自动投递回该 `looper` 反注册，若后台线程已退出则保护性直接关闭）。
   - 其余渲染、会话、动效与桥接入口必须在主线程调用。

## 3. 高频错误排查表

| 现象或异常 | 根因 | 处理方式 |
|---|---|---|
| `checkAarMetadata` 报错要求 `compileSdk 37.2` | 消费方误用了 `1.6.0` 或 `1.6.1` | 升级所有 `lumen-*` Central 坐标到 `1.6.6`（或仓库 `1.6.7`，仅要求 `compileSdk 37`） |
| 消费 Central `1.6.6` / 桥接 `1.6.2` 找不到 `prewarmShaders` / `staticSurfaceBackground` / `bindLumenMemoryBudget` / `trimCaches` | 这些 API 包含于 `1.6.7`，尚未发入已冻结的 Central `1.6.6` / `1.6.2` | 切源码复合构建或待 `1.6.7` 发布到 Maven Central 后使用 |
| Activity 退出后 LeakCanary 报 `LumenSurfaceBinding` 经 `WeakHashMap` 滞留 | 把 `Binding` 或引擎 `Drawable` 存作了 `WeakHashMap<View, *>` 的 value，形成强引用环 | 删除自建 `WeakHashMap`，改用幂等 `session.ensure(...)`；如确需外挂索引须再包 `WeakReference` |
| 同一进程材质开关反复失效或状态错乱 | 通过 shade / relocate 引入了两份引擎，两套单例读写同一偏好文件 | 全进程只保留一份引擎依赖，不要对引擎做包名重定位 |
| `alpha = 0f` 的玻璃面板用 `view.animate().alpha(1f)` 淡入变空白 | 旧版在 `alpha <= 0f` 跳过硬件 RenderNode 录制，属性动画不重录 DisplayList | 升级至 `1.6.7`（硬件画布在 `alpha <= 0f` 录制静态回退，淡入首帧自动升级实时玻璃）；旧版需在 `0 -> >0` 首帧 `invalidate()` |
| `openLumenSurfaces()` 抛 `IllegalArgumentException` | 在裸 `android.app.Activity`（非 `LifecycleOwner`）上调用 | 改用 `AppCompatActivity`/`ComponentActivity`，或自行打开 `WindowSession` 并调用 `windowSession.openLumenSurfaces()` |
| `openLumenSurfaces()` 抛 `IllegalStateException` | 在非主线程、已销毁 Activity、未附着 `Window`（`window == null`）时调用，或同一 Activity 重复调用传入了不同参数 | 在 Activity 创建窗口后的主线程以相同参数调用；需改参数时先 `close()` 原会话（`1.6.7` 异常消息会列出具体不匹配字段） |
| 开启 AGP 9 R8 Full-Mode 后 PAG 播放崩溃或低版本 API 报 `NoClassDefFoundError` | 使用了缺少 `libpag` JNI 或 `*Api*` 消费者规则的旧版本 | 升级至 `1.6.7`（`lumen-assets-pag` 与核心/扩展模块已内置全量消费者 R8 规则并经 Release R8 DEX 门禁校验） |
| `EditText` 文本横向滚动时焦点/按压描边跟着左移 | 自行构造的前景未补偿 `scrollX/scrollY` | 使用 `lumen.controlOutline(...)` 或 `LumenControlOutline.create(...)` / `LumenViewportForeground.wrap(...)` |
| 悬浮栏内容节点玻璃闪烁或递归模糊 | 悬浮栏被放进了 `GlowBackdropTarget` 内部，或 `source` 包含了表面自身 | 把悬浮栏设为 `GlowBackdropTarget` 的兄弟节点，确保 `source` 不包含目标表面 |
| 长按弹性或控件阴影被切出直角边界 | 直接宿主容器未关闭裁剪 | 在直接宿主容器设置 `clipChildren = false`、`clipToPadding = false` 并预留外扩空间 |
| 切换 `SkinId.LIQUID` 或设置 `effectTuning` 后无变化 | 写入偏好后未重建 Activity，或 `LumenEngine.selectMaterial` 返回 `false` | 仅当返回 `true` 时调用 `recreate()`；返回 `false` 时还原界面开关 |
| `RecyclerView` 拖拽排序时条目弹回或顶底栏闪烁 | 拖动中途提交了外部列表更新，或逐帧误调 `notifyPositionChanged()` | 仅在 `LumenReorderCallback.onDrop` 提交数据、关 `supportsChangeAnimations`，逐帧改调 `notifySurfaceTransformChanged(view)` |
| Rive 在 API 27–28 设备加载失败（`UNSUPPORTED_ABI`） | 强行升级 `rive-android` 到含 ELF TLS 的版本 | 使用 `lumen-assets-rive:1.6.6`（`1.6.7` 同）绑定的 `11.14.0`（默认 `CANVAS` 后端） |

## 4. 安全回退方案

1. **单页回退（不影响其他页面）**：
   - 使用 `LumenSurfaceSession` 时，直接调用 `session.close()`（会恢复仍由引擎持有的原背景并保留 `padding`），或将配置设为 `LumenSurfacePresets.staticPanel()` / `enabled = false`。
2. **全页材质紧急关闭或回退**：
   - 将所有可见页通过 `LumenEngine.selectMaterial(context, SkinId.MATERIAL_YOU)` 切回柔光并 `recreate()`；`SkinRepository` 在 `LIQUID` 未确认健康前如进程异常退出也会在下次启动自动回退 `MATERIAL_YOU`。
3. **移除 Meguviz 桥回退独立宿主**：
   - 若消费方暂时不需要联合 `WindowSession`，移除 `lumen-bridge-meguviz-android` 依赖，把 `openLumenSurfaces()` 原位替换为 `LumenSurfaceSession.forActivity(this)` 即可保持相同参数与自动关闭语义。
