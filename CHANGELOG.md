# 更新记录

格式参考 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，版本号遵循 `docs/VERSIONING.md`。

## [1.6.7] - 2026-12-29

### 新增

- **进程级着色器预热**：`LumenEngine.prewarmShaders()`（API 33+ 经 `SurfaceShaderPrewarmApi33` 在启动空闲期预编译并缓存 AGSL 着色程序，消除首帧编译卡顿；API < 33 安全空操作）。
- **无状态静态表面与描边工厂**：`LumenActivityDelegate.staticSurfaceBackground` / `staticSelectionBackgrounds` 与 `LumenFluentControl.staticStrokeDrawable` / `staticBackgroundDrawable`，供 RecyclerView 复用项及无 Activity 上下文视图直接创建静态卡片与描边背景，不再需要构造临时 `View(context)` 或临时 `LumenActivityDelegate`。
- **局部会话缓存修剪、只读暂停状态与动态密度**：`LumenSurfaceSession` 新增公开 `trimCaches()`（仅释放可重建的备忘位图、空闲 `Picture` 池与已暂停或无前台消费者的离屏 GPU 缓冲，不降级运行中的前台活跃玻璃）、零分配只读属性 `isPaused`，以及配置/绘制/恢复期间自动刷新动态 `density` 并重建表面几何与采样参数（`LumenMicaBackdrop` 同步支持动态密度刷新）；公开 `LumenPresetInputPolicy` 并补齐预设 JSON 字段级错误诊断。
- **按需进程级热压力与标准路径降载**：新增进程级按需热压力枢纽 `LumenThermalHub`（API 36+ `ThermalHeadroomBackendApi36` 经 `PowerManager.addThermalHeadroomListener` 零轮询推送，失败回退 API 29–35 `ThermalStatusBackendApi29` `addThermalStatusListener`，API 27–28 保持无压），与 `LumenSurfaceBinding.setQualityPressure(pressure)` 合并为有效压力，平滑调节标准 GPU 捕获倍率（100% → 50%）、软件采样像素上限（100% → 40%）与最小采样间隔（1× → 3×，上限 1000 ms）。
- **Prism 棱镜玻璃内容源与后端监听**：`LumenPrismGlass` 新增接收 `LumenContentSource` 的构造重载以及 `setBackendListener(...)`。
- **单选滑行增强**：`LumenSlidingSelection` 支持可空指示器、`onSelectSettled` 回调及 `refreshHighlights()`，并在附着期间保持 `OnPreDrawListener` 活跃以追踪程序化行变换。
- **MeguvizAndroid 联合托管增强（`lumen-bridge-meguviz-android`）**：`Activity.openLumenSurfaces()` 自动跟随 `ON_STOP`/`ON_START` 执行 pause/resume、随 `OnConfigurationChangedProvider` 持续刷新 `WindowSession` 配置并前置校验非空 `Window`；新增 `WindowSession.bindLumenMemoryBudget()` 对接 API 37.2 进程内存预算观察并按三阶梯冷却机制驱动释放。

### 性能

- **采样矩阵与热路径零分配**：`ViewSamplingMatrix` 重构为内联原始 float 缓冲并扩展 O(1) 同父/祖先快路径；位精确融合 `remapIlluminateUnpremultiplyFade` 与无分支 `ModernBackdropBlur`；消除 `LumenSurfaceLegibilityController` 渐变对象逐帧分配；共享 `LiquidRefractionBackendApi33` 着色程序并隔离跨窗口关闭。
- **软件采样共享有界线程池**：`LiveBackdropSampler` 由逐采样器独立单线程改为进程共享有界 2 线程池（`ThreadPoolExecutor`，队列上限 `64`、核心线程 `30 s` 空闲超时回收），减少多会话场景下的线程创建与销毁开销。
- **分级缓存裁剪覆盖控件阴影与局部采样器**：`LumenSurfaceSession` 与 `ControlShadowTextureCache` 接入 `LumenMemoryPressureListener.onTrimCaches()`，在轻度内存裁剪（trim 10/40/60）时仅释放可重建缓存与阴影纹理，保留当前前台活跃玻璃。
- **API 32+ DisplayList 复用**：`GlowChromeGlassApi31` 在 API 32+ 复用缓存 `RenderNode` DisplayList 并追踪 `recordedHadUnderlay`；`BlurCapabilityProbeApi31` 一次性探测并缓存模糊能力。
- **消除 120Hz 省电状态 Binder IPC**：进程级 `LumenPowerSaveHub` 替代渲染热路径高频系统省电查询，避免每帧跨进程 Binder 调用。

### 修复与加固

- **Meguviz 桥三阶梯内存预算、单观察器扇出与配置校验**：`LumenMeguvizWindow.bindLumenMemoryBudget()` 保持与 Maven Central `meguviz 1.2.0` 的 `MemoryBudgetObserver.observeProcess` 兼容，新增同进程同 `Looper` 单观察器扇出（单次事件只经 `ObserverSlot` 读一次 `snapshot()` 消除初始化竞态，多窗并发升级时至多触发一次全进程 `LumenEngine.releaseGraphics()`；后台 `HandlerThread` 已退出时安全直接关闭监听防泄漏）；轻度超限（`< 115%`）在 60 秒冷却窗口内按 `session.trimCaches()` → `session.releaseGraphics()` → `LumenEngine.releaseGraphics()` 三阶平滑递进，超过冷却期自动复位；`LumenMeguvizActivity.openLumenSurfaces()` 新增空窗前置校验（明确抛出 `IllegalStateException`）、复入参数冲突字段明示，且无论是否传入显式 `palette` 均刷新 `WindowSession` 配置并改用 `created.isPaused`。
- **R8 Full-Mode 隔离、JNI 规则与 DEX 审计门禁**：`lumen-assets-pag/consumer-rules.pro` 补齐 `org.libpag.**`、`org.extra.relinker.**` 与 `org.extra.tools.**` JNI 保留规则；`lumen-engine`（含新增非版本接口 `RenderTargetBackdropHandle` 隔离 `RenderTargetBackdropApi37` 字段）、`lumen-motion`（含 `Lumen*` View XML 构造器保留）、`lumen-effects` 与 `lumen-compose` 全量覆盖 `*Api*` 隔离类消费者规则；`lumen-bridge-meguviz-android` 附带定向 `META-INF/proguard` `-dontwarn` 规则以兼容 `compileSdk 37.0` 宿主；`tools/audit_checkcast.py` 新增 `--fail-on-unexpected`、`--allow-member-class` 与 `--require-method`，CI 同步对 Debug APK 与 R8 Release APK（带 `mapping.txt`）执行严格跨 API 隔离与 `org.libpag.PAGFile.<init>(J)V` 存活校验。
- **边界与生命周期加固**：修复 `RenderTargetBackdropApi37` `hasDisplayList()` 判定、帧绑定逆矩阵失效、`LiveBackdropSampler` 执行器恢复、`ParticlePool` 负 `nanoTime` 回绕、`LumenModalPresenter` 弱引用环与 Fatal `Error` 透传、`LumenMaterialOpacityScope` 重入与环路守卫、`PrismSelectionShaderApi33` 遮罩释放，以及 `alpha == 0` / 裁剪 / 脏区边界；`PanelContentClip` 保持向后兼容契约。
- **工具链、许可与文档体系**：引擎构建工具链对齐 Gradle `9.9.4`、AGP `9.5.3`、Kotlin `2.5.0`（Java/Kotlin 目标保持 `17`，`minSdk 27`，`compileSdk 37`）；新增可选 `Apache 2.0-NC` 双许可与 AGPLNC-3.0-Strict 合规检查；CI 补齐 Python 工具回归单测、Debug/Release R8 DEX 审计与 `-Plumen.meguviz=true` 桥接门禁；全面整理现行文档、历史归档索引 `docs/ARCHIVE.md`、KDoc 与 AI Skill。

## [1.6.6] - 2026-12-14

### 修复

- 实时截屏三缓冲轮转竞态修复（`LiquidActivityRenderer` / `LiquidRealtimeCapturePolicy`）：反复开闭弹窗或透明二级 Activity 触发窗口失焦作废在途 `PixelCopy`（或截屏失败 / 探测恢复失败）时，轮转游标 `realtimeCaptureNextIndex` 此前不会回退且选槽不避让已绑定槽位，连续两次作废后便把下一帧 `PixelCopy` 与后台 `sanitizeRealtimeCapture` 写回当前正绑定给后端（或上一帧仍被 RenderThread 引用）的 `Bitmap`，造成水平截断撕裂、卡片双层叠深、落地回弹文字重影，并因 CPU 端 `sameAs` 判同被静止门控永久锁死。现新增 `LiquidRealtimeCapturePolicy.selectWritableBufferIndex` 严格跳过当前绑定槽、后端持有槽与上一帧实时槽（`previousRealtimeBackdropSource`），仅在拿到单飞票据后推进游标，并在过期作废、探测恢复失败、相同跳过与截屏失败等全部非绑定路径回退未绑定槽位；补齐 JVM 策略单测、源码契约测试（`LiquidTripleBufferSafetyContractTest`）与设备生命周期回归用例。
- 滚动回弹视口重挂后可见子孙恢复 `isLaidOut`（`LiquidStretchViewport.installAround`）：二级页面完成入场形变后把已布局过的滚动容器拆下并包进 `LiquidStretchViewport` 重挂时，Android 会递归清除整棵子树的 `PFLAG3_IS_LAID_OUT`；此前未对可见子孙置 `forceLayout()`，后续同尺寸/同 `MeasureSpec` 重遍历被 `ViewGroup` 布局缓存跳过，导致深层卡片长期停在 `isLaidOut == false`（如首次点击手风琴无展开动画、后续点击才正常）。现于挂回 `viewport` 及异常回滚重挂原 `scrollTarget` 后统一递归标记所有非 `View.GONE` 子孙 `forceLayout()` 再请求重新布局，并补齐 `LiquidStretchOverscrollPolicyTest` 源码契约测试。

## [1.6.5] - 2026-12-10

### 新增

- 排序拖动逐帧通知引擎刷新采样原点：`LumenReorderCallback` 新增可选 `onVisualMovement: ((View) -> Unit)?`（被拖行拖动、回位与还原的每一帧回调，不传则不产生任何逐帧回调），`ReorderDepthMotion` 新增同名属性（拾起/下落弹簧与落地回弹的每一帧）。此前被拖行的位移与缩放只改 RenderNode、不重录显示列表，玻璃采样停在旧原点，放手后才一次性对齐。
- `LumenActivityDelegate.notifySurfaceTransformChanged(changedView)`（`GlowEngine` 同名方法默认转发到 `notifyPositionChanged(changedView)`）：用于「只是这个表面自己被变换、下面的内容没有滑动」的场景。引擎照常按新原点重录，并通过刷新批次的 `TRANSFORM` 标记避免把整窗切到稳定底图并降级着色；内容真的在表面下方滑动时仍用 `notifyPositionChanged` / `notifyScrollPositionChanged`。
- `LumenSegmentScrubBar.onVisualMovement: ((View) -> Unit)?`：本控件与滑块的位移/缩放真的变了的那一帧回调，宿主接 `notifySurfaceTransformChanged`（§4）；不接则不产生任何回调。
- `LumenNavigationBar` 的棱镜帧（`prismFrame()`）现在会在选中框真的移动时触发 `onVisualMovement()`——宿主把引擎表面接到选中框上时采样原点跟着走；已接该回调的宿主会多收棱镜逐帧回调。
- 可选桥 `lumen-bridge-meguviz-android`（默认不进常规构建，见 `docs/MEGUVIZ_BRIDGE.md`）：Activity 上一行接入 `openLumenSurfaces()`，已有窗口会话的宿主用 `WindowSession.openLumenSurfaces()`；仅在 `-Plumen.meguviz=true` 构建时参与，CI、JitPack 与不用 Meguviz 的宿主不受影响。

### 行为变化

- `COOPERATIVE_TAG` 语义收紧：协作控件必须自管禁止/放行父容器拦截，控制器只在终止路径（CANCEL / UP）放行，不再在手势中途替它放行。
- `LumenPagePager.beginScrub()` 期间不再放行分页器自己的禁止拦截（外部拖动接管期间，禁令归控件所有）。
- 局部会话的窗口级布局/滚动监听不再无条件置脏重录、也不再推进 `contentVersion`；依赖「任何窗口布局都重录」的宿主应改用 `notifyScrollPositionChanged(scrollHost)`。

### 修复

- 协作模式的几何印章把「控件仍可用」写反成 `v.isEnabled`，导致任何可用控件的长按拖拽捕获整体失效；现改回 `!v.isEnabled`，并补了契约断言。
- 快速上下滑动时文字会在控件上下侧若隐若现：删除临时引入的 300ms「表面变换活跃窗口」，真实滚动（窗口滚动监听、`notifyScrollPositionChanged`）恢复无条件抑制，表面自身变换不换源由刷新批次的 `TRANSFORM` 标记承担。
- 分段滑块长按拖动不再被页面纵向滚动抢走：新增 `AncestorIntercept` 沿祖先链逐层重立/放行禁止拦截；翻页器与弹性控制器严格按所有权放行。
- 局部会话的窗口级监听收窄后不再漏掉目标自身的位移或尺寸变化（否则软件采样会停在前一位置采到的纹理上）。
- 渲染引擎全面加固：修复 `LiquidBlurBackendApi31` 共享 RenderNode 透明度串扰、`LiquidActivityRenderer` 静态宿主/失焦/退回半透明的实时取样门控与观察者安全移除、`LiquidStretchViewport` 嵌套滚动轴与未启动停滞释放、`LiquidChoiceDrawable` / `LumenControlOutline` / `LumenFluentControl` / `LumenMicaBackdrop` / `LumenPrismGlass` 材质浓度与边界一致性，以及 `GlowBackdropTarget` 与 `LumenSurfaceLegibilityController` 采样生命周期。
- 动效与控件全面加固：修复 `LumenSegmentScrubBar` 无障碍语义与热路径重排、`LumenSlider` / `LumenNavigationBar` / `LumenMorphTile` 状态与动画时长倍率一致性、`LumenSurfaceInteraction` 浮动 VTO 与重力光源滤波、`ElasticInteractionController` 祖先裁剪去重与逆序归还、API 29 系统手势边距独立封装（`SystemGestureInsetsApi29`），以及 `LumenModalPresenter` 取消/窗口销毁清理。
- 扩展模块加固：`lumen-compose` 改用非抛异常 `tryBindTarget`、修复浮动 VTO 与取消回弹并保持外层 `lumenElastic()` 与内层 `clickable` 协作；`lumen-effects` / `lumen-assets*` / `lumen-controls` / `lumen-bridge-meguviz-android` 补齐生命周期与异常边界守卫。

### 性能

- 局部会话的窗口级布局/滚动监听只在源或目标真的变化时失效采样器；draw 路径的自反馈判定与尾部矩阵按帧缓存，`draw(id)` 改二分查找。
- 采样器、悬浮栏、局部可读性控制器、`LiquidRefreshRateController`、`LumenControlShadow`、`PrismHighlightApi33` 与 `LumenElasticModifier` 消除逐帧集合/着色器/回调分配。
- 触点光晕可达空间的重复实现收敛为 `TouchGlowPileRoom.reachablePileRoomFor`；多处批处理路径共享 `withAncestorMemo` 祖先链缓存。

## [1.6.4] - 2026-12-06

### 修复

- 提前施压此前是纯定位：收起动画在慢帧里一步跨过整个落地窗口时，入口会在一帧内直接被压到峰值（实测在 API 33 模拟器上触发"回弹必须从静止长出来"的断言）。现在每次按压最多推进一半进度，没走完的部分由帧回调补齐，放手先等补帧完成再交棒：姿态在两三帧里长到目标，交棒仍从完整的按压姿态出发，落地深度与正常节奏一致；正常 60/120Hz 的自然步进（约 0.1–0.2）不受影响。

## [1.6.3] - 2026-12-06

### 新增

- `LumenRecoil`：落地回弹的统一后端公开入口。`start(view, landing, onPositionChanged, from)` 返回 `RecoilSession`（`press` / `release` / `calm` / `cancel` / `pressTextsIn` / `follow` / `pose`），`resume(view, session)` 把一段正在弹的姿态与动量换算到新几何上继续，`cancel(view)` 立刻收掉。落地描述 `ReturnRecoilLanding` / `ReturnRecoilEdges` 提升为公开词汇并新增 `gain` 幅度倍率；`RecoilPose` 承载跨控件、跨几何交接所需的挤压比例、浮移与速度。既有四条收回链路（Activity 形变、图标面板、气泡、弹窗来源控件）改走同一入口，行为不变。

- `SectionExpansionController` 新增可选参数 `recoil`（默认 `false`）：手风琴展开与收起接入落地回弹。展开从上沿被拉下、下沿被顶住，整体顺展开方向继续往下再弹回；收起落到下沿，布局生效帧把途中压住的姿态与动量换到收起后的几何上继续。幅度按展开后控件面积加权（0.8–1.8 倍），与弹簧的时间换算同源；不接就完全不影响既有行为。

- `ReorderDepthMotion`（`com.lumen.coacervation.engine.motion.reorder`）：长按排序的"海拔"动效。拾起时整行升向观察者（带过冲的弹簧，透明度压低），放下时落回原尺寸、触底压一下再弹回；升起与落地的参数都按行面积换算质量，落地走统一的 `LumenRecoil`（下沿被顶住、上沿被拉下）。`LumenReorderCallback` 新增可选 `motion: ReorderMotion?`，给了它就不再执行内置的放大/回位动画；Sample 的纵向列表与三列网格都已接入。

- `LumenRecoilConfig`：落地回弹的统一调参入口。`enabled` 总开关、`strength` 幅度倍率（0–2，与质量倍率相乘）、`durationScale` 时长倍率（0.25–4，与系统动画时长缩放相乘），统一覆盖手风琴、弹窗与全屏页收回、长按排序的海拔动效；数值写入时夹回范围。强度作用于之后开始的会话，时长下一帧生效。Sample 设置页新增「回弹动效」卡，可即时开关与调节。

### 修复

- 回弹驱动的终止条件把文字轴（缩放比例）当长度判断，落地首帧即被判定静止，回弹完全不播放；文字轴改用自身量纲的容差，且只在边框与文字都静止后才结束。

- 驱动遇到重排（子树长高、父级重新布局）不再退出并还原，而是按新旧几何换算姿态与速度后原地续跑；位移改为可叠加，分节行折叠与回弹可以同时写同一属性，嵌套分节不再逐帧互相覆盖而抖动或留下永久位移。

- 互动控制器只在按压回弹目标本身时交接姿态；按住它的后代不再掐掉祖先还在弹的回弹。

- `calm()` 不再唤醒已停止的驱动用旧姿态覆盖新写入者；裁剪占用按登记过的视图交还，卡片背景定界不再停在旧高度。

- 展开的预拉与落地合成一段连续施压（进度取完成度、压满即放手），去掉中间的回松。

- 回弹的外扩与浮移此前各自占用同一份邻居/父级间隙，两段峰值叠加时会压进相邻行；现在浮移先占用预算，外扩只用剩余部分，贴边时按超出的部分转为前侧压缩。

- 回弹与外部位移动画并行时，直接写绝对位移的宿主动画（例如 `ViewPropertyAnimator`）若结束在回弹收尾之前，会把回弹残余当成外部位移焊进最终落点（实测差 1–3px）；现在只有登记过的分层位移（分节行折叠）可以叠加，绝对平移动画按接管让位，回弹只归还仍持有的缩放。

### 性能

- 裁剪层的可见下沿变化不到半像素时跳过重定界与描边重算；回弹在动画期间不再与共享帧重复通知位移。

## [1.6.2] - 2026-11-09

- `LumenSurfacePresets.floating` 补上 `@JvmOverloads`：Java 可以写无参的 `LumenSurfacePresets.floating()`，与 `fadingBand()`、`card()`、`staticPanel()` 一致（此前 Java 只能写 `floating(LumenSurfaceMaterial.FROSTED)`，而 `docs/SURFACE_SESSIONS.md` 的第一个示例用的正是无参形式）。只新增一个静态重载，Kotlin 调用点与已有签名不变；JVM 契约 `SurfaceCardPresetTest.everyPresetHasAZeroArgumentStaticFormForJava` 用反射核对四个预设的无参静态方法存在且结果与 Kotlin 默认调用逐字段相等。

- `LumenSurfacePresets.card(radiusDp, material)`：卡片角色采样表面的起点，与手写选项逐字段相等（`SurfaceCardPresetTest`）；Sample 材质浓度沙盒的四块玻璃改用它，`MaterialOpacityRegressionTest` 的逐像素断言照常通过。

- 设备基准 `BindingCallBenchmarkTest`：满载会话（16 个表面）里绑定逐帧调用的主线程耗时，供后续优化对照。曾尝试的按 id 单槽 / 下标缓存在交替访问与设置光源上比线性查找更慢，未并入。

- `LumenSurfaceSession.forActivity(activity, palette, options)`：一行创建随 Activity 销毁自动关闭的局部会话，配色默认取当前深浅色的 `LumenPalette.neutral`。关闭发生在 `super.onDestroy()` 内，宿主在 onDestroy 里先关依赖控件的顺序不变；弱持有 Activity，关闭时注销回调。原构造与行为不变。Sample 的 Fluent / 材质浓度 / Prism 沙盒改用它并删去手动 close。

- `LumenSurfaceOptions.withTint(opacity)`：同时设置 `tintOpacity` 与 `fallbackTintOpacity`（宿主常把两者写成同一个值）。

- 设备用例 `SurfaceShortcutsTest`（登记为 smoke 必测）：`forActivity`（默认配色）+ `withTint` 与显式构造 + 两参数 copy 的窗口像素逐位相同；Activity 销毁后会话关闭、背景还原、回调注销。

- `LumenSurfaceSession.ensure(view, surface, source)` / `ensureSource(view, surface, source, enhancements)`：幂等绑定。宿主刷新主题或状态时每个表面调用一次：已绑定、来源相同且背景仍归引擎时就地 `update`（选项相同即空操作）并交回同一绑定，否则重新绑定并包裹宿主的新背景。取代宿主手写的“isBound + 背景归属 + padding 保存 + update/重绑”对账（BIL 六处同形）。设备用例 `SurfaceEnsureTest`（登记为 smoke 必测），JVM 契约 `SurfaceEnsureContractTest`。

- `LumenViewportContentSource(owner, surface, paddingPx = 8f)`：固定表面集合、无内缩时的简写构造（另有 `LumenContentSource` 版本），与 regions 写法逐项等价；空表面或非法余量立即抛 `IllegalArgumentException`。设备用例 `ViewportContentSourceTest.surfaceListConstructorMatchesTheRegionsForm` 核对裁剪边界、代理尺寸、版本签名与录制像素相同。该用例与 1.6.1 之后新增的 `InputOutlineScrollTest.standalonePublicOutlineKeepsItsPlaceAtSignedScrollOffsets` 一并登记为 smoke 必测项（`verify-smoke-results.py`）。

- `LumenControlOutline.create(context, accentColor, radiusDp, emphasized = false)` 与 `LumenViewportForeground.wrap(drawable)`：不经 `LumenActivityDelegate` 的控件描边与视口前景包装。宿主自有基类与配色此前只能复制 `controlOutline` 与内部的 `ViewportForegroundDrawable`（BIL PR #41 即为此复制了一份）；`LumenActivityDelegate.controlOutline` 现委托给同一实现，像素不变。设备用例 `InputOutlineScrollTest.standalonePublicOutlineKeepsItsPlaceAtSignedScrollOffsets`，JVM 契约 `ControlOutlineContractTest`。

### 变更

- 进程级内存压力自动接管：引擎第一次拿到 Context（`LumenActivityDelegate.prepare()`、`LumenSurfaceSession`、`LumenMicaBackdrop`）时在 Application 上登记一次系统回调，`TRIM_MEMORY_RUNNING_CRITICAL`、`>= TRIM_MEMORY_COMPLETE` 与 onLowMemory 自动调用 `LumenEngine.releaseGraphics()`。宿主不再需要在 `Application.onTrimMemory` 里转发（INTEGRATION_STANDARD §3.3 放宽，已有转发仍有效）；控件阴影纹理、宿主 `LumenPreparedBackdropCache`、Mica 图像与进程级已准备底图此前只在宿主转发时才随系统 trim 释放。Sample 删除了手动转发。

### 修复

- 库的 AAR 元数据不再要求消费者用 compileSdk 37.2 编译：本仓库为原生 backdrop 用 37.2 编译，AGP 默认把 `compileSdkMinor` 写进 AAR 元数据，1.6.0 与 1.6.1 因此迫使每个消费者也用 37.2（`checkAarMetadata` 失败）。原生 backdrop 只在内部隔离类里使用、按完整版本门控，公开签名不含 37.2 类型，现在显式只要求 37。证据：Meguviz 的 `meguviz-drawable-lumen` 与 `meguviz-ui-lumen-bridge`（compileSdk 37.0）在 1.6.1 上编译失败，改动后编译通过，前者设备契约 45/45 与探针观测和 1.5.5 逐行相同（`docs/MEGUVIZ_BRIDGE.md`）。JVM 契约 `ConsumerCompileSdkContractTest`。

- 实时取样 Liquid 页面关闭后可能被热状态监听留住：PowerManager 把监听包成 Binder 存根交给系统进程，注销后存根要等系统进程 GC 才释放，此前登记出去的监听经监视器 → 性能协调器 → 渲染器一路捕获到 Activity。现在登记的是只经一个可清空引用回到监视器的中转对象，停止时清空。证据：Demo APK（7e1c3b6）API 31 的 `LifecycleLeakDiagnosticTest` 等满 10 秒后仍有 4 个 `SliderSandboxActivity` 存活，导出的 hprof 引用链为 `PowerManager$3`（JNI 全局引用）→ `LiquidThermalMonitorApi29` → `LiquidPerformanceController` → `LiquidActivityRenderer` → Activity。新增 `ThermalListenerReleaseInstrumentedTest`：停止后继续持有登记出去的监听（模拟远端尚未释放），回调链必须可回收；改动前在 API 34 模拟器与 Xiaomi 2210132C 上失败，改动后通过。

### 性能

- 局部增强的直接着色程序（API 33+ 的 DIRECT_BITMAP 路径，`DirectSurfaceProgramApi33`）在进程内只编译一次：此前每个增强绑定、每次重新绑定各编译一份 AGSL，集中在首帧主线程。`draw` 在 `drawRect` 前写全程序声明的 34 个 uniform 与 3 个输入，`Paint` 取原生实例时对 uniform 拍快照，共享与每绑定一份逐位一致；关闭绑定时把输入换成透明占位，共享程序不再经由输入着色器留住已关闭绑定的采样位图；绘制抛错时丢弃共享程序，下一个绑定重新编译，失败隔离与之前相同。`DirectProgramSharingTest`（8 个参数各不相同的增强表面，关闭后全部重绑一遍；API 35 模拟器 `-gpu host`，基线 2668706 与改动交替两批共 5 轮）：8 个表面的窗口像素哈希在 10 次运行与重绑后逐个相同；着色器构建（首绑/含重绑）8/16 → 1/1 或 0/0（0/0 时程序已由沙盒页编译）；绑定后最慢一帧绘制 4.5–19.6 ms → 0.59–3.43 ms，首批帧绘制合计 7.8–25.6 ms → 3.0–9.6 ms。模拟器数值，未经真机验证；原始输出 `docs/perf/2026-11-08-direct-program-sharing.txt`。JVM 契约 `DirectProgramSharingContractTest`。

- Activity 级悬浮栏的内容节点玻璃（Liquid 与柔光）在进程内共用透镜程序：此前每挂一条栏（演示首页顶栏、底栏、浮动按钮共 3 条）、每次重建页面都重新编译一段 AGSL。透镜对象自己持有共享程序，悬浮栏与局部会话各一份（两类使用方参数不同，交替写同一份程序会让每次效果重建多写一遍光学 uniform），并记下每份程序上次写入的参数，没变就不重写；局部会话的效果重建因此也省掉了重复写入。`ChromeLensSharingBenchmarkTest`（3 条栏，Xiaomi 2210132C API 33，基线与改动交替各 3 轮）：每条栏的窗口像素哈希逐个相同；重新登记一条栏 Liquid 1.11–1.40 ms → 5–6 µs、柔光 159–177 µs → 7–10 µs。`ChromeLensRebuildBenchmarkInstrumentedTest`：参数不变时"先写参数再建效果"与只建效果持平（中位 139–153 µs 对 141–155 µs）。`LensProgramSharingTest` 的 8 个局部表面像素哈希不变。JVM 契约 `SharedLensProgramContractTest`。

- 局部会话的 GPU 透镜程序（LIQUID、FROSTED、Prism 三段 AGSL）在进程内各只编译一次：此前每个绑定、每次重新绑定都重新编译（前台主线程单次约 1.1–1.5 ms，一页 8 个表面约 9 ms，集中在首帧）。每次建效果前写回本表面的强度与光学参数，RuntimeEffect 的 uniform 写时复制保证各效果保留自己的快照。`LensProgramSharingTest`（8 个表面、两种材质各两档强度，Xiaomi 2210132C API 33，基线与改动交替各 2×3 轮）：8 个表面的窗口像素哈希逐个相同；本会话着色器构建 8 → 1；绑定后首帧绘制 7.1–9.6 ms → 3.0–5.6 ms。JVM 契约 `SharedLensProgramContractTest`。

- 软件透镜采样批次的主线程分配：`collectJobs` 复用两张临时列表、批次拆分改用复用的数组成本（`LensBatchSplit.secondHalf(groups, LongArray, processors)`，结果与列表版本相同）、逐表面准备去掉 `Result` 包装。`SamplerBatchAllocationBenchmarkTest`（4 个软件后端表面、内容逐帧变化，Xiaomi 2210132C API 33，基线与改动交替各 2 轮）：每次采样请求主线程分配 2,754–2,756 B → 2,658–2,662 B（含测试夹具与 View 遍历本身的分配），像素回归不变。

- 滚动通知不再重算「源与目标都在同一滚动容器内」的相对采样矩阵：`notifyScrollPositionChanged` 在源随容器移动、目标也在该容器内、且该表面已成功登记过几何时，跳过整条祖先链重算与随后的 `failure()` 复查（`ScrollSamplingGeometry` 新增只读 `isInitialized`，未登记过几何的表面仍走原路径）。容器滚动对两者施加同一平移，相对矩阵数学上不变；旧口径的逐位比较在大平移下可能有浮点抵消噪声，跳过同时避免了该噪声。只对 `installsBackground` 的条目跳过——这类条目的 target 就是 host View，视图链关系成立；自定义 target 的 `coordinateView` 按接口契约只标识窗口，真实几何不一定跟随它。调用方必须传「实际发生滚动」的那个 View，传它的祖先会漏掉真正的滚动容器。`docs/SURFACE_SESSIONS.md` 的位置通知协议本就如此要求。宿主探针 `ScrollRelativeMatrixSkipProbeTest`（纯 JVM，复用真实 `SamplingMatrixMath`/`ScrollSamplingGeometry`/`ScrollSurfaceScope`，50 轮）：16 卡每次通知的重算 16 → 0 次、耗时 1.456 ms → 0（50 轮合计 800 → 0 次）；4 卡每次通知 4 → 0 次、70.3 µs → 0（合计 200 → 0 次）；新旧口径对每个表面的结论逐条一致。新增 `ScrollRelativeMatrixSkipContractTest`。未跑真机桥基准。

- 实时透镜的行列映射表按表面缓存（`LensRemapTables`）：几何与强度不变时（静止、匀速滚动的同一表面）不再每个作业分配三张列表、也不再逐行逐列求 `lens()`；输出与改写前逐位相同（`BitExactKernelsTest` 600 组几何序列覆盖命中、扩容、缩小与改强度）。底栏典型尺寸 2000 次重映射：分配 4,161,536 B → 0；API 34 模拟器 p50 77–84µs → 59–63µs，p90 229–262µs → 97–133µs（`LensRemapTablesBenchmarkInstrumentedTest`）。

- 柔光渲染器的实时透镜缓冲有了总字节预算 `ModernMaterialPolicy.LIVE_SAMPLE_BYTES`（8 MiB，可容纳 17 个最坏尺寸表面，与局部会话默认值相同）；此前没有总量上限。超出时新表面退回静态磨砂。

- 高级材质实时档的自定义背景不再生成光学副本：实时档折射与根绘制读清晰底图，副本从不绘制，此前仍在后台做一次 CPU 软化、分配同尺寸位图并上传纹理。每张自定义背景少一张位图（至多 2 MiB 堆 + 等量 GPU），进程级已准备底图缓存（4 MiB）可多容纳一条。设备用例 `LiquidCustomBackdropMemoryInstrumentedTest` 核对折射输入与底图逐位相同。

- 高级材质实时档的 Activity 退到后台时只留正在显示的那一块实时截图，交还另外两块轮转缓冲、探测原图、抑制底图与区域比较池（默认 100 万像素预算下约 16 MB／Activity，返回栈越深收益越大）；回到前台补齐缓冲、保留绑定，玻璃不会在首次截图前闪回稳定底图。交还的缓冲只断引用、不回收（三缓冲轮转约束），不走会永久降级的挂起或 TRANSLUCENT 路径。设备用例 `LiquidPerformanceLifecycleRegressionTest.stoppingKeepsOnlyTheDisplayedCaptureAndReturningRegrowsWithoutRebinding`（热状态 4 的夹具：5,037,120 B → 1,679,040 B → 回前台 5,037,120 B），JVM 契约 `LiquidStopEvictionContractTest`。

- 每个绑定条目缓存唯一的 `LumenSurfaceBinding` 句柄，`bind`/`bindSource`/`bindTarget`/draw-only 绑定与 `ensure` 不再每次分配；`update` 与 `ensure` 共用同一条就地更新路径。8 个表面的对账（Xiaomi 2210132C API 33，5 轮）：宿主手写 p50 7.4–10.7µs / p90 8.8–12.6µs，`ensure` p50 7.1–9.3µs / p90 7.3–9.5µs，且宿主侧不再需要两张 HashMap 与重绑时的 padding 数组。

- `LumenViewportContentSource.contentVersion` 遍历时，子 View 的全局矩阵直接由父 View 刚算出的全局矩阵乘以自身 step 求得（与祖先备忘同一公式和运算次序，逐位一致），省去逐 View 的 IdentityHashMap 查找/写入与数组拷贝。`ViewportVersionBenchmarkTest`（241 个 View，Xiaomi 2210132C API 33，前后各 5 轮）：p50 111–133µs → 71–88µs。

- `LumenViewportContentSource.contentVersion`：每次会话 pre-draw 遍历可见子树时，目标逆矩阵每次快照只求一次，逐 View 不再经 `Matrix.setValues` / `mapRect` / `getValues` 三次 JNI，可见性裁剪改用与 `SkMatrix::mapRect` 同分支的纯 Kotlin 包围盒（`SamplingMatrixMath.mapBounds`，透视矩阵仍交给 Skia）。签名值逐位不变。设备基准 `ViewportVersionBenchmarkTest`（241 个 View、表面覆盖整个来源，400 次读取，同一设备前后 APK 各 3 轮）：Xiaomi 2210132C（API 33）单次读取 p50 212–223µs → 109–130µs，p90 231–278µs → 125–147µs。

### 测试

- 两个时序敏感的设备用例改为确定性等待（2026-11-06 Demo APK 42218019773 各失败一次，提交只改了图标资源）。`ExpandedAccordionHeaderTest` 的按住拖动先等被按控件真正进入原生按下状态再发 MOVE：滚动容器里的按下状态由 tapTimeout 后的一条主线程消息设置，主线程卡顿时它会排在 MOVE 之后，引擎按设计不接管尚未确认收到事件流的控件（本地 DOWN 后卡住主线程 400 ms：原写法 5/5 失败，新写法 5/5 通过）。`NativeComposeIntegrationTest` 装饰背景后先等录制次数连续 10 个 vsync 不变再计数：装饰会让内容层一次性重录（API 31 强制软件采样实测 12 → 23，此后 3 s 不变，没有自身反馈或持续录制），慢设备上这次重录曾落进计数窗口；另加同一检查的强制软件采样版本，在每个 API 上覆盖 API 27 走的软件路径。断言不变，没有重试或跳过。

- `LifecycleLeakDiagnosticTest`：9 个演示页各开关 8 次（共 72 个实例），GC 后全部可回收，内存压力中心的登记数不随开关次数增长（只有 3 个进程级缓存）。判定前按弱引用轮询回收最多 10 秒（系统滚动条淡出消息会在页面关闭后约 1 秒内持有 Activity）；超时仍存活时导出 `lumen-leak.hprof`，Demo APK 的 smoke 失败时随测试报告上传，用于离线查引用链。

### 构建

- `tools/engine_device_tests.py` 与 ucodex `engine-device` 档：lumen-engine 自带仪器化测试按类逐个运行、每类限时，只认 `OK (n tests)` 与唯一的 `INSTRUMENTATION_CODE: -1`。无 Activity 的库测试进程可能被厂商省电机制挂起，整包运行会无限等待。

## [1.6.1] - 2026-10-30

九个库模块（`lumen-*`）的源码与 1.6.0 相同，本版只修复演示 Sample 与设备测试。1.6.0 的 tag 不可移动，且该版发布时没有走库附件与演示包流水线（Release 没有任何附件），所以修复以 1.6.1 发出。

### 修复

- Sample：`SurfaceSandboxActivity` 的原生 backdrop 演示（请求原生、折射关闭、内容持续动画、玻璃边距 32dp）不再无条件写进 `onCreate`，改由演示入口（「局部视效调节实验室」）经 `EXTRA_NATIVE_BACKDROP_DEMO` 显式开启。仪器化测试直接启动该 Activity，1.6.0 的无条件演示让它们拿到的不再是 1.5.6 的静止页面：测试替换 `content` 后动画监听器强转 `PatternView` 抛 `ClassCastException`（API 27 smoke 在 `SurfaceSourceInvalidationTest`、`LocalSurfaceIntegrationTest` 崩溃），「静止页面停止采样」类断言也因持续动画而不成立。直接启动现在与 1.5.6 一致（静止、折射默认开启、边距 16dp），动画监听器对被替换的 `content` 不再强转。新增设备测试 `SurfaceSandboxLaunchModeTest` 固定两种启动方式。

## [1.6.0] - 2026-10-30

### 新增

- 可选原生 backdrop（实验，默认关闭，`docs/NATIVE_BACKDROP.md`）：`LumenSurfaceBinding.setRenderTargetBackdropEnabled(Boolean)` 与 `renderTargetBackdropState()`。在 Android 17 QPR2（API 37.2）上，基础、不透明、无变换的 FROSTED View 背景可改用 `RenderNode.setBackdropRenderEffect` 处理当前渲染目标中已绘制的内容；绑定的来源 View 继续承担 GPU / 软件回退，自定义来源与合成保持显式采样。不在 37.2 的设备、不满足条件的表面行为与 1.5.6 完全相同。

### 性能

- `LumenSurfaceSession`：版本化来源的根 `contentVersion` 在一次 `onPreDraw` 内只读一次。此前预绘制先读它判断内容变化，随后可用性汇总又把追踪列表里每个来源（根必在其中）的版本再读一遍；宿主的 `contentVersion` 常常要遍历可见子树并计算签名，根因此在每次回调里被求值两次。汇总现在复用本次回调已读到的根版本，其它来源仍各读一次；读取顺序、负值 / 抛出即暂时不可用、第一个非 READY 来源决定结果的语义不变。版本只在单次回调内传递，不跨回调、不跨监听器缓存。

## [1.5.6] - 2026-10-26

### 新增

- 材质浓度：所有控件通用的透明度无极调节（`docs/MATERIAL_OPACITY.md`）。`LumenMaterialOpacityTarget` 由局部表面绑定、Fluent、Prism、Mica 与 lumen-motion 的滑块、底栏、档位条实现；`LumenActivityDelegate.setMaterialOpacity(role, value)` 按表面角色调节 Activity 皮肤，`LumenMaterialOpacity.set(drawable, value)` 逐个调节引擎背景；`LumenMaterialOpacityScope` 用一个值和可打断弹簧驱动一组控件。各材质按自己的物理隐喻消退：柔光是雾气散开，液态由磨砂变成保留折射边缘的清玻璃，亚克力先退亮度与色调、低于 0.35 才退模糊，云母只改变壁纸透出度、始终不透明，棱镜按厚度退色调与投影；轮廓最后消失，文字与 `View.alpha` 不受影响。逐帧只写数值与 uniform；背景权重为 0 的表面停止采样与录制。`p = 1` 与原外观逐位相同。
- 材质浓度的性能优化（`docs/MATERIAL_OPACITY.md` §14）：模糊档位改为半八度 8 档并对齐 Skia 降采样，用过浓度的玻璃在空闲时预热各档模糊程序（模拟器首次扫过档位由 10 帧、p90 800ms 提升到 25 帧、p99 200ms）；AGSL 中间档两圈 17 点取样并限幅 12px；停手改半径复用已发布输入在后台重模糊；只重绘变化角色的表面；Fluent 阴影量化更新；停手判定改为时间戳防抖；薄磨砂复用缓冲。
- 材质浓度的模糊半径随浓度变化（`docs/MATERIAL_OPACITY.md` §13）：GPU 节点玻璃按半八度 8 档切换缓存的效果链（同一图层，显存不增加），AGSL 直接路径在清晰、中档与强模糊之间连续插值，软件模糊与柔光静态磨砂在停手后按真实半径重算一次。中低浓度不再透出清晰轮廓。
- Sample：「表面沙盒 → 材质浓度」五种材质、增强（AGSL）与软件后端两块玻璃以及滑块挂在同一个作用域上，可拖动或弹簧过渡，并切换文字表面下限。JVM 新增 `MaterialOpacityPolicyTest`、`MaterialOpacityContractTest`、`MaterialOpacityMotionContractTest`；设备新增 `MaterialOpacityRegressionTest`（各 API smoke 必测）：回到 1 逐像素恢复默认外观、停手后窗口零帧（停手计时与模糊档位预热都会结束）、透明的装饰性表面滚动时不再录制来源。

### 修复

- `LumenFluentControl` 与 `LumenPrismGlass` 的 Drawable alpha 现在也作用于采样背景：此前不透明底随 alpha 变淡，模糊或折射背景却照常满强度绘制，淡出动画中控件始终是一块不透明的玻璃。
- `LumenSurfaceBinding.setMaterialOpacity(value)`（作用域驱动时走的就是它）不再把已声明的 `TEXT` / `DECORATIVE` 重置为 `AUTO`，与 `LumenFluentControl`、`LumenPrismGlass` 一致：保留最近一次声明的可读性。此前装饰性表面挂上作用域后，第一次调值就会被抬回文字下限。
- 局部表面在材质浓度为 1 时的静态回退色调与软件、原始采样层的 alpha 按引入材质浓度之前的求值次序计算，保证与原外观逐位相同（此前浮点结合次序不同，个别取值的取整可能差 1）。

### 性能

- lumen-engine 与 lumen-motion 随 AAR 提供 Baseline Profile（`src/main/baseline-prof.txt`），只覆盖模糊、透镜、实时采样、底图生成与会话入口共 32 个类。宿主经商店或 PackageInstaller 安装时这些方法即被 AOT 编译；API 35 模拟器按真实安装路径实测，底栏透镜作业首批 4.0–6.4ms → 0.38–0.45ms，前 1 秒（36 批）21.8–37.8ms → 9.2–10.1ms，稳态不变。规则由 `BaselineProfileContractTest` / `MotionBaselineProfileContractTest` 守住。
- 透镜与模糊内核在输出逐位不变的前提下提速（模糊约 1.4 倍、重映射约 4 倍）；柔光与高级材质的自动背景进入进程级缓存（竖屏、横屏与输入法压缩高度各一槽，柔光命中时照常淡入）；高级材质自动底图在 `prepare()` 后由后台预热；实时透镜在回放与已发布输入逐像素相同时沿用已发布纹理，并在两组录制时由第二条透镜线程并行处理。
- 主线程采样开销：采样矩阵逐层取 View 矩阵时，单位矩阵直接写常量、不再走 `Matrix.getValues` 的 JNI 拷贝（51.6ns → 4ns，柔光滚动时它占主线程约 5%；`ViewStepInstrumentedTest` 用真实 RenderNode 矩阵逐位核对）；并行拆分查询的处理器数改为进程内缓存；第二半批由第一条透镜线程转交，主线程每批只提交一次。
- 高级材质实时档的静止功耗：静止期每秒的兜底探测在连续两次原始截图逐字节相同、遮罩与底图不变时沿用上一次结论，跳过整窗抑制填充（API 35 模拟器静止期截图线程 1.86 → 0.60–0.63 ms/s；为此保留一张约 3.81 MiB 的原始截图）；截图在途时不再逐帧轮询 vsync，由完成回调重新挂上，下一次截图仍落在同一个 vsync。`LiquidProbeReuseInstrumentedTest` 用设备 Skia 核对复用与恢复逐位一致。
- 高级材质实时档按玻璃区域判定变化（REFRACTION 后端；BLUR 见下一条）：只比较各玻璃会读到的截图区域（`LiquidGlassFootprintPolicy`，设备证明见 `LiquidGlassFootprintInstrumentedTest`）。只在区域外变化的截图照常绑定、玻璃逐像素不变，但不进入逐帧采集、不申请刷新率；窗口绘制唤醒先以探测方式截一张，玻璃区域确认变化才申请刷新率。API 35 模拟器远离玻璃的光标闪烁场景：进程 CPU 101.9 → 42.9 ms/s，主线程唤醒 51.7 → 21.4 次/秒，截图 6.9 → 2.4 次/秒，不再申请最高刷新率。宿主在页面别处的动画不再被引擎顺带提到面板最高刷新率。
- 玻璃区域判定扩展到 BLUR 后端（API 31–32，及 33+ 折射失败后的降级）：BLUR 玻璃只读玻璃自身外扩 ceil(3σ) 模糊核的截图区域（σ = 0.57735·r + 0.5，r 为位图坐标半径；`LiquidGlassFootprintPolicy.blurReachTexels`，设备证明见 `LiquidBlurFootprintInstrumentedTest`，API 31 与 35 实测都不超过推导值）。已由内容节点玻璃画出的悬浮栏输入是内容节点与稳定底图、不读截图，不再计入区域。API 31 模拟器远离玻璃的光标闪烁场景（3 组）：主线程唤醒 42–43 → 18 次/秒，主线程 CPU 11.8–16.6 → 4.5–7.9 ms/s，截图 4.5–5.1 → 2.0–2.2 次/秒，RenderThread 调度 27–36 → 16–25 次/秒（该模拟器 GPU 为软件实现，RenderThread CPU 波动大，中位数 309 → 191 ms/s）。

## [1.5.5] - 2026-10-25

### 新增

- `LumenSlider`（lumen-motion）：通用拖动滑块，连续值或离散刻度（至多 1000 档）。两种形态：亮度条式胶囊（填充即数值、可放图标，越过填充的部分逐像素反色）与细轨 + 滑钮。五种外观：`Skin`（柔光 / Liquid，槽体是窗口材质的 `SELECTED_ITEM` 表面，填充与滑钮沿用引擎开关的软高光）、`Fluent`（WinUI Slider：4dp 轨道、22dp 外圈 + 12dp 强调色内点，内点缩放 0.86 / 1.167 / 0.71 与 167 / 250ms 曲线取自 microsoft-ui-xaml 源码，滑钮描边与阴影来自 `LumenFluentControl`，拖动气泡）、`Mica`（同 Fluent，平面、只留描边，支持高对比度）、`Prism`（细轨上的白胶囊钮，按下变成折射轨道的液态镜片，两轴果冻弹簧与速度挤压；镜片自绘放大轨道、不采样背景也不需要会话，避免引擎玻璃对透明来源采样得到白块；亮边、内阴影、表面色、按压光与外阴影读 `LumenPrismOptions`，默认 `Prism.LENS`；胶囊形态下镜片约 1/4 露在填充之外、跨着边界放大，满值时填充包住镜片；按住放大时镜片中心随缩放向内收，在两端也不伸出槽外）、`Plain`。
- 滑块交互：横向超过 slop 才接管、竖向先动让给父级滚动；轻点跳值；离散刻度拖动磁吸、越档轻触觉、松手弹簧落到准确刻度；拖过两端有理橡皮筋拉伸（≤ 6dp）并回弹。按住时手势处亮起 HDR 高光（柔光/Liquid 与 Plain 默认开启，收在填充之内）：API 34+ 按显示器 HDR/SDR 余量输出扩展范围颜色（`SliderHdrHighlightApi34` 隔离），窗口 `COLOR_MODE_HDR` 由宿主决定，无 HDR 时 SDR 回退；松手淡出，静止时无帧回调。
- 滑块无障碍与键盘：节点类名 `SeekBar`、`RangeInfo`、`SCROLL_FORWARD/BACKWARD` 与 `SET_PROGRESS`，API 30+ `stateDescription`；方向键（RTL 镜像）、`+`/`-`、`PAGE_UP/DOWN`、`MOVE_HOME/END`；键盘焦点环。
- 引擎长按弹性与 `LumenPagePager` 自动排除 `LumenSlider`，宿主无需打 `EXCLUDED_TAG`。
- Sample：「表面沙盒 → 滑块：五种材质与 HDR 高光」并排展示五种外观，可切换深色、RTL、禁用与窗口 HDR；动效页加入亮度条。JVM 新增 `LumenSliderPolicyTest`、`LumenSliderGestureTest`、`LumenSliderContractTest`，设备新增 `LumenSliderIntegrationTest`。

### 修复

- 多级手风琴展开后，长按首级标题拖动不再几乎没有形变、也不再逆着手指走：整卡远高于视口时，被视口或窗口藏起且任何可达姿态都露不出来的那一侧，改按可见段形变（拉伸按可见段封顶、以可见段中心为等效 pivot，经平移补偿实现，不写 View pivot）。按压不再把标题推向屏幕外的整卡中心，横向拖动的交叉收缩也不再让标题下沉。整轴可见的控件与只露出一部分的普通行逐位沿用原有形变和裁剪契约。朝被藏起那一侧的行程不再被视口外的邻居卡片或父容器内缘压短。
- 设备必测新增分页与普通 ScrollView 两种宿主下的首级/次级对照、默认邻居策略与横向拖动；Sample 动效页加入可手动展开的多级手风琴对照区。

## [1.5.4] - 2026-10-24

### 性能

- 程序化 Effect 按实际 seed、颜色及完整薄膜参数复用颗粒与渐变，构造时只配置一次；参数更新仍保持粒子重置、裁剪、尺寸矩阵及主动失效语义。
- Liquid 静止时归还自己持有的刷新率偏好；每秒兜底探测不重新申请高刷新率。真实绘制、触摸或探测发现变化后按当前热状态与吞吐上限恢复，避免属性归还触发的绘制形成申请循环，并使被真实绘制打断的旧探测失效。
- 长按弹性形变保留位移 View 的窗口信息，只让已知窗口入队；无参通知、未知或脱离窗口的 View 保留全窗口保底。表面全矩阵、可见性及同帧刷新判断保持。

### 新增

- 独立的 Liquid / Effect 累计工作量快照，显式查询时创建；既有诊断 data class 的构造与 copy 签名保持。

### 修复

- 长按展开手风琴标题时，整张卡片已有的页面下沿裁切不再把向下形变压到接近零；保留原始可见内容、页面真实裁剪及更内侧的额外边界，普通条目和模态面板沿用原约束。
- 回弹中重新长按同一标题可续接原卡片的形变；其他子控件、外部所有者与无关的缩放祖先仍保留原输入保护。
- 标题四向拖动、收起/展开对照、回弹中回抓、切页释放、外部裁剪所有权与高级材质隐藏内容纳入设备必测，既有防反向补偿和父子展开策略保持。

## [1.5.3] - 2026-10-23

### 修复

- 通用输入框的焦点/按压描边固定在控件视口，长文本横向滚动、多行纵向滚动及 RTL 的有符号滚动不再带偏边框；文本、光标、选区、背景与内边距保持原有行为。
- 长按形变的裁剪适配联合约束缩放与平移，空间不足时收敛额外拉伸，避免向下拖动反向补偿及零输入漂移。
- 展开手风琴条目的局部外溢支持静止的 `LumenPagePager` 当前页，保留原生裁剪、隐藏内容、页面外边界和来源可见区域；页面离开或几何失效时释放临时绘制与变换。
- 普通滑动、开关拖动、接住回弹及 1.5.1 修复的双向切页手势归属保持，新增真实窗口联合回归。

修订版本；公开 API、契约版本 1、持久化协议和 minSdk 27 保持兼容。

## [1.5.2] - 2026-10-23

### 新增

- 可选 `LumenMicaPreparer` 异步预处理接口：惰性获取独占输入，合并最新任务与待交付结果，主线程交付，支持取消、关闭与类型化失败；保留现有同步借用 API、96px 快照和材质配方。Demo 云母页改用此接口。
- `ContainerMorphHost.followScreenCorners` 默认关闭；启用后使用当前窗口的系统圆角数据，逐角对齐形变表面、背景和正文裁剪。API 31 以下或窗口不覆盖该屏幕角时保留原几何。Demo 二级 Activity 开启该能力。
- `LumenBackdropReadiness` 与 `LumenPreparedBackdropCache` 为宿主自有 renderer 提供可选的首帧准备和有界像素交接，不要求宿主复制缓存实现或改变原有图片配方。

### 修复

- 自定义皮肤背景复用有界的已发布像素，避免二级 Activity 首帧和柔光恢复时先露出默认配色；冷背景的形变首帧等待就绪，保留有界失败回退和打断处理。
- 多个面板动画共享来源标题时统一使用所有者权重，旧面板的迟到恢复不会提亮新动画仍在借用的文字；原始状态色和涟漪继续保留。

### 性能

- Motion 源码契约在单次测试进程内复用源码快照、名称索引、词法掩码和已验证声明，避免重复遍历/读取/扫描；保留完整源码输入、缺失/歧义和设备 smoke 检查。

## [1.5.1] - 2026-10-20

### 修复

- 修复顶层回弹视口在按下时提前禁止父级拦截，导致 `LumenPagePager` 无法横向翻页；保留内联竖向滚动及接住回弹时的整段手势保护。
- 新增真实窗口回归，覆盖 sample 双向翻页、竖向滚动、开关点击与拖动，以及接住回弹时不误触内容。
- Demo 云母背景的后台结果改为通过 Activity 主线程交付，不依赖根 View 的挂载状态；保留销毁与过期任务保护，避免快速打开页面时背景未就绪。

修订版本；公开 API、契约版本 1、持久化协议和 minSdk 27 保持兼容。

## [1.5.0] - 2026-10-18

### 新增

- Prism 棱镜玻璃（`LumenPrismGlass` / `LumenPrismOptions`，lumen-engine）：可插拔的控件级液态玻璃，配方取自 Kyant0/AndroidLiquidGlass——饱和度 → 模糊 → 圆角矩形边缘折射（可选色散、纵深）→ 表面色 → 按压光晕 → 内阴影 → 角度分布的边缘高光，外加高斯外阴影；每层可单独开关与调参，深浅色按 `palette.background` 取参考库默认（#FAFAFA / #121212 @ 40%），`updatePalette` 即时生效。背景复用宿主的 `LumenSurfaceSession`（新增内部棱镜效果链，既有材质与 Fluent 的链不变）。API 33+ 完整配方，31–32 无折射，27–30 走软件模糊。不新增 `SkinId`，与高级材质（liquid_v1）命名与持久化互不冲突。
- 底栏液态选中框（`LumenNavigationBar.setPrismSelection` / `LumenPrismSelectionOptions`，lumen-motion）：对应参考库 LiquidBottomTabs 的选中胶囊——框内选中色、框外常规色并以选中框边缘为界；按下膨胀、X/Y 不同阻尼的果冻弹簧、拖动速度挤压拉伸、框内放大与边缘折射/色散（API 33+）、高光、内外阴影。`null` 回到经典选中框且逐帧不变；与栏背景材质独立。
- Demo：「排布 → 局部视效调节实验室 → Prism」全部开关与滑块、深浅色与浅色内容切换；设置页「棱镜选中框（重建）」及按下缩放、内容放大、色散、速度形变滑块。
- 可选控件软阴影（`LumenControlShadowOptions` / `LumenControlShadow`，`LumenActivityDelegate.controlShadowProvider` 与 `LumenActivity.resolveControlShadow()`）：环境层（1.6× 模糊半径的宽幅高斯尾）+ 贴边接触带按到控件轮廓的距离场烘焙成连续剖面，解决浅色主题下浅色表面与白底内容分不清边的问题（色罩与白色描边在浅底失效）。纯软件位图缓存、API 27+ 可用、与高级材质无关；环境层与接触带各一张 0.4× 纹理（单张 ≤ 256×256 px，合计 ≤ 2 MiB），内存告急随 `releaseGraphics()` 清空。阴影**只画在控件边界之外**：内侧不画，边缘保留自己的干净轮廓，多个控件叠加时不会互相压出暗边。宿主需按 `outsetPx` 预留外侧间距或不裁剪子 View。吸收自 ColorOS SystemUI 的内阴影/描边分层思路，实现与参数体系为引擎自有。
- 长按回弹弹簧规格 `LumenSpringSpec`：除直接给刚度/阻尼比外，可用 `ofResponseBounce(周期秒, 弹跳)` 以设计口语换算（与厂商弹簧库的 response/bounce 同语义）；`LumenElasticInteraction` 与 `ElasticInteractionController` 新增可选 `springSpec` 参数，默认引擎原样。
- 跟手位移橡皮筋曲线族 `ElasticRubberCurve { TANH, RATIONAL }`：默认 TANH 不变；RATIONAL 初段更跟手、渐近行程上限更韧，与 TANH 共享同一径向预算与 slop 连续归零。`LumenElasticInteraction` 与 `ElasticInteractionController` 新增可选 `rubberCurve` 参数。
- Demo 设置页新增「控件阴影」与「长按动效」调参卡：软阴影开关与五个参数、深色自适应、橡皮筋曲线与 response/bounce 弹簧换算；宿主侧持久化（引擎不存），改动重建页面生效。视效调参卡新增「表面立体边缘」开关（默认开启，可关闭贴边受光/底部立体边）；外观卡新增「选中遮罩强度」连续滑块；控件阴影卡新增「重叠处减弱阴影」开关与「重叠保留比例」滑块，参数步长细化到 0.1dp / 0.005。
- 底栏选中遮罩的公开 helper `NavigationBarSelectionMask.color(palette, strength)`：保留浅色深遮罩/深色浅遮罩策略，强度 0–1 连续；`softenOverlap` 的衰减比例开放为 `overlapAttenuation`（0.1–1，默认 0.55）。
- 液态形变磁贴 `LumenMorphTile` / `LumenMorphOptions`：外层固定 2 格，内部 1 格 ↔ 2 格；宽度、圆角、内容三条独立 `LumenSpringSpec`，连续曲率路径，宽度/圆角阈值错峰形成液滴挤出感。可开关弹簧/贴边高光/接触线/文字淡入，可调收起比例、圆角/平滑/内容缩放与三条 response/bounce；不改变布局、逐帧零分配。Demo 动效页有专用测试件，设置页有完整调参卡。
- 新增设备像素契约 `ControlShadowPixelTest`：外侧连续衰减、内侧干净、遮罩强度单调、重叠减弱、底栏背景阴影不被自身胶囊裁剪。

### 修复

- 手风琴（`SectionExpansionController`）进度弹簧在低帧率下发散：半隐式欧拉的步长被钳到 0.05s，在该刚度/阻尼下迭代不稳定（特征值约 −1.006），低于约 20fps 的设备上展开/收起越摆越大、持续出帧，最终溢出为 NaN 并在 `roundToInt` 处崩溃（1.4.6 已存在；发布前在 API 31 模拟器上复现）。长帧改为按 1/60s 子步积分；60fps 及以上仍恰好一步，与此前逐位一致。

- 控件软阴影开启后在真实设备上严重掉帧：投射层纹理按圆角各存一张，密度 4.0、模糊 10dp 时同屏 6 种圆角的工作集为 2.52 MiB，超过 2 MiB 的进程级 LRU 后进入循环淘汰，每个表面每帧都重新建图并模糊（材质页 65% 掉帧、P50 42ms）。纹理改为 0.4× 采样生成（单张 ≤ 256×256 px），双层工作集约 1.05 MiB；度量与九宫格停靠点在构造时缓存，绘制路径不再分配。内存压力监听器改为强引用持有，生成失败只关闭阴影。
- 控件软阴影的剖面美化：不再用"模糊 + 裁剪 + 两道硬描边"，改按到轮廓的距离场直出 alpha；环境项改为 1.6× 模糊半径的宽幅高斯尾、接触带权重降低，并移除矢量描边。阴影只画在控件外侧，控件边缘保持干净，多控件叠加不再出现内缘暗边。向下偏移改为"底部加强、顶部减弱"的竖向增益（不再平移纹理），卡片下缘不再露出背景亮缝。材质页掉帧保持 1.4%（关闭阴影为 0.9%）。
- 列表与网格的 `RecyclerView` 放行 `clipChildren` 与 `clipToPadding` 并留出内边距，行阴影不再在容器边界被直线切掉（适配标准 §5.6）。
- 底栏胶囊背景的软阴影被 `LumenNavigationBar` 自身的 `clipToOutline` 裁掉：改为只让触点光晕按胶囊轮廓裁剪，栏背景的阴影完整绘制。
- 长按回弹在 720ms 固定上限处提前 `clear()`：低刚度/高弹跳的设计稿弹簧还没回到原位就被强制归位，动画末尾出现位置跳变。改为以弹簧静止为结束条件，安全阀按 `LumenSpringSpec` 自适应（6 个包络时间常数，720ms–12s）；Compose 版同步。安全阀在控制器构造/协程外只算一次，逐帧路径不再重复 `sqrt`。
- 回弹测试原先按 12s 上限循环，JVM 用时放大约 16 倍；改用默认弹簧的实际安全阀（720ms）后恢复。
- Demo 底栏选中滑块改为随主题反转的对比遮罩（浅色深遮罩、深色浅遮罩），并把这条宿主建议写进适配标准 §12.4。

### 兼容性

- `ElasticMotionPolicy.MAX_SETTLE_MILLIS` 更名为 `SAFETY_SETTLE_MILLIS`；旧名保留为 `@Deprecated` 别名，源码兼容。语义由固定 720ms 改为自适应安全阀（默认弹簧仍为 720ms）。
- `LumenControlShadowOptions` 追加 `softenOverlap` 与 `overlapAttenuation` 两个带默认值字段；该 API 在本版首次发布，没有既有二进制需要兼容。
- `LumenActivityDelegate` 构造新增 `controlShadowProvider` 参数，插在 `effectTuningProvider` 之前；两参数构造与既有尾随 lambda 写法不变。
- Prism 不新增 `SkinId`、不改变持久化协议；`LumenSurfaceSession` 只增加内部成员，既有材质与 Fluent 的效果链不变；`LumenNavigationBar` 不调用 `setPrismSelection` 时与此前逐帧一致。
- 新增公开 API，按 `docs/VERSIONING.md` 升为次版本 1.5.0；契约版本仍为 1，minSdk 27。
- `LumenElasticInteraction` / `ElasticInteractionController` 构造新增带默认值的可选参数，既有命名参数与位置参数调用不变。

## [1.4.6] - 2026-10-16

### 新增与修复

- 新增可选 `LumenViewportContentSource`，将同一来源的取样范围收敛到所需区域的并集，并保留模糊余量、真实坐标和来源版本。ViewGroup 使用透明坐标代理，普通 View 保留原锚点；移动时显式同步，关闭时移除代理且不关闭原来源。
- 修正透明 overlay 坐标代理被误判为隐藏、遗漏宿主祖先变换的路径；保留来源自身滚动、原生前景探针、依赖与自采样拒绝规则，异常恢复和关闭不使旧代理复活。
- 新增可选 `LumenDrawableScene`，封装共享 Drawable 的硬件 RenderNode／软件 Picture 录制与释放；硬件节点在尺寸变化时保持身份，可对柔化材质降采样，软件保持完整分辨率。硬件与软件缓存独立，失效、可见性、尺寸、裁剪及预算继续由调用方决定。
- 可读性探针按来源与表面的完整相对矩阵定位，支持偏移、缩放和裁剪来源；无效区域不再占用结果索引，避免后续表面的样本错配。
- 修复浅色亚克力底图被磨砂预提亮后再应用 Fluent 亮度配方，导致淡色壁纸色相与差异被冲淡的问题。GPU 与软件采样只对复合亚克力保留原底图颜色，普通 FROSTED 的默认提亮继续生效；公开 `LumenSurfaceSampling` 构造、默认参数及 copy ABI 保持原样。
- 软件小视口来源同步后代 View 失效与属性移动，避免子内容变化后仍沿用旧纹理；静止状态继续收敛，不安排常驻录制。
- Session 的 GPU 与软件来源录制统一裁剪到 `coordinateView` 声明尺寸，防止祖先背景画出来源边界后进入模糊余量；依赖未声明界外像素的自定义来源须扩展自身声明视口。目标的溢出绘制协议保持原样。
- 新增纯几何、源码契约及设备像素／生命周期回归，并按 API 29 边界登记硬件与旧系统回退必测用例；实际运行结果与验收范围记录在发布审阅及验证附件中。

视口裁剪、共享录制及本轮后续的亚克力保色／软件来源刷新修复吸收 LiJiaHua1024 在来源工程 `next` 分支的贡献，包含 `15a31d8f` 合入的 `e92737b4` 与 `56600c9e`，已获其同意以 Apache-2.0 纳入引擎，归属与来源提交保留在 `NOTICE` 和 `THIRD_PARTY_NOTICES.md`。新增公开 API 通常属于次版本，本次按用户明确指定发布为 1.4.6，作为编号例外；契约版本仍为 1，minSdk 27，既有公开入口、默认材质和持久化协议保持兼容。

## [1.4.5] - 2026-10-15

### GPU 修复

- API 33+ 的局部磨砂节点在关闭折射时也复用零强度磨砂着色器，在淡化混合前显式将 RGB 钳制到预乘 alpha，修正颜色矩阵的扩展范围提亮使饱和色淡化偏亮的问题。API 31–32 保留原有路径，着色器按表面缓存。
- 高级 AGSL 表面遵循 `fadeCurve = LINEAR`，并与纯策略保持 hold／end 边界一致；新增对应设备像素回归，两种 GPU 路径均纳入必测结果校验。
- 扩展采样像素测试将固定 20px 标记场景的折射位移按密度归一化为不超过 16px，修正高密度设备越过标记导致的错误前提；像素阈值和五边界断言保留，增加实际像素分布与区域诊断。

### 优化与审阅修复

- Demo 一次构建并按 revision／SHA-256 分发同一 APK 对到四版本设备任务，发布上传相同字节；CI 合并原有构建、测试、Lint、发布包与 R8 任务图，移除许可证检查前的重复构建。
- 启用严格配置缓存，显式声明源码契约测试的文件输入；设备门禁逐条解析协议与 XML，拒绝截断、重复、数量不符和异常退出，摘要日志保留失败详情。
- 云母审阅：仅修改回退色时不再重建活动位图；Demo 取消过期背景任务，预处理异常局部回退，销毁时取消当前任务。

### 新增

- 可选 `LumenMicaBackdrop` / `LumenMicaImage`：Mica 与 Mica Alt 窗口基础层，后台一次性静态模糊、主题色调、可打断失焦淡化、辅助功能与省电回退；命令层、内容层、卡片填充和描边。云母遵循微软设计语义，合成强度为明确记录的 Android 适配值。
- 单张背景快照上限 36 KiB，每窗口当前快照与着色副本上限 72 KiB；绘制无实时采样、模糊和逐帧分配，内存告急清除图形引用。无新增生产依赖和权限，不改变现有皮肤选择协议。
- Demo 新增“表面沙盒 → Mica 云母与内容分层”，增加纯策略、源码契约和设备像素／生命周期回归；资料来源与宿主规范见 `docs/MICA_MATERIAL.md`。

新增公开 API 通常属于次版本，本次按用户明确指定发布为 1.4.5，作为编号例外；契约版本仍为 1，minSdk 27、现有入口和持久化协议保持兼容。

## [1.4.4] - 2026-10-15

### 修复

- 局部视效会话直接以滚动容器（如 `ScrollView`）为来源时，模糊背景不随滚动更新、始终显示滚动位置 0 的内容。来源录制现在与父级显示列表一致，先施加来源自身的滚动偏移；GPU 与软件采样路径都已修正，未滚动的来源保持原有绘制路径。
- 同一处理也用于整页柔光透镜的内容录制与悬浮栏可读性探针，避免内容容器自身滚动时取样错位。
- 新增 `ScrollSourceSamplingTest`（GPU 与强制软件两条路径的像素回归）与 `LocalViewDrawingContractTest`；Fluent 沙盒恢复直接以滚动容器为来源。
- 长按弹性：文字超出自身高度的可点击 `TextView` / 按钮（大字号、高密度屏）被误判为可滚动控件，不显示按压形变与高光。现在只有能通过触摸滚动的控件保留原生拖动；带 `movementMethod`、可选中文本和输入框的排除不变。
- Android 12（API 31）上，带模糊或颜色滤镜的玻璃节点在内容变化后继续显示第一次的结果：局部视效会话（含 Fluent 亚克力）的 GPU 路径、悬浮栏内容节点玻璃和 Liquid 的 BLUR 后端都受影响。原因是该版本 HWUI 只在滤镜对象或裁剪变化时重算滤镜结果，12L 起才加入层内容的判断。现在只在 API 31 上，内容可能变化时在两个像素等价的预建滤镜之间切换，并让只换了内容的玻璃随之重录；其他版本上新增分支不生效，行为不变。新增 `FilteredLayerRefreshContractTest`，`ScrollSourceSamplingTest` 新增只由内容变化驱动的 GPU 用例。
- `ScrollSourceSamplingTest` 改用既有的 `HardwareOutputRule`，在 ATD 镜像（API 33）上也能用 PixelCopy 读取真实像素。

### 文档

- 新增 `docs/README.md` 文档索引：区分现行规范、功能说明、参考与历史快照，并写明维护规则；发布检查清单引用它。
- `ENGINEERING_RULES.md` 补齐隔离类表（新增 `SurfaceCaptureApi31`、`DirectSurfaceProgramApi33`、`AnimatorDurationScaleApi33`、`ProceduralProgramApi33`）并给出核对命令，新增 §12“录制 View 内容”与 §13“带 RenderEffect 的节点（API 31）”。
- `API.md` 修正重复与跳号的节号并去掉过时的版本标题；`ARCHITECTURE.md` 去掉会过时的文件数并更新包职责；功能文档标题改为“自 x.y 起”的说明。
- `FLUENT_MATERIAL.md` 写明会话默认的失焦暂停会让亚克力按背景不可用回退，以及保持亚克力的配置方式。

本版只含缺陷修复与文档整理，没有新增或改变公开 API，按 `docs/VERSIONING.md` 为修订版本；契约版本仍为 1。

## [1.4.3] - 2026-10-14

### 新增：Fluent 亚克力与层级（lumen-engine）

- 新增 `LumenFluentControl`：按 WinUI `AcrylicBrush` 配方为任意 View 绘制应用内亚克力（不透明回退底、模糊背景、亮度混合、色调混合、2% 噪点、167ms 回退交叉淡化），叠加 Fluent 层级描边、悬停/按下轻填充、键盘焦点双环和平台阴影。配方数值、主题默认值与描边令牌取自 microsoft-ui-xaml 源码，见 `docs/FLUENT_MATERIAL.md`。
- 模糊背景复用宿主的 `LumenSurfaceSession`（新增内部只绘制 View 绑定，同一来源共用录制），不新增采样管线或线程；没有会话时显示 Fluent 回退色。
- 回退覆盖禁用、降低透明度、低内存设备、省电模式、可选的窗口失焦，以及背景不可用（120ms 滞回）；均为修饰性失败，只影响本控件。
- API 29+ 使用平台 `BlendMode.LUMINOSITY` / `COLOR`（隔离在 `AcrylicBlendApi29`），API 27–28 使用源覆盖近似；噪点为进程共享 16 KiB 常量预算位图。
- Sample 新增“表面沙盒 → Fluent 亚克力与层级”页面（全部开关与诊断）和 6 项设备回归测试。
- 真机复核修正：单色描边（禁用态）不再被 `Paint.setAlpha` 覆盖成不透明黑边；沙盒页按系统栏让位，文字颜色随调色板切换。

新增公开 API 通常属于次版本，本次按用户明确指定发布为 1.4.3，作为编号例外（见 `docs/VERSIONING.md`）；旧公开入口、持久化协议与契约版本 1 保持不变。

## [1.4.2] - 2026-10-14

### 稳定性与资源管理

- 高级材质失败回退确认持久化后再通知宿主重建，避免持续写失败时反复重建；启动与恢复立即同步已有热预算，缓冲分配失败统一归还帧调度、热监听、ADPF 和自身刷新率请求。
- 背景快照、修复与内存发布共用短状态锁，导入、回滚持久化与清理串行确认；慢持久化不占用读取锁，未能确认磁盘状态时保留可能被引用的文件，避免新配置指向已删除资产。
- Rive 尚未挂到窗口时关闭、资产包装异常挂载和普通销毁路径归还自身生命周期与资源；保留现有 Canvas 默认后端和供应商引用归还方式。
- 浮动 Chrome 归还自身监听与边缘视图；软件来源采样器从首个实例开始观察自然失效。长按同组回抓归还旧高光，动态页面移除按身份归还绘制矩阵与临时裁剪。
- 排序回位清理后异步交付一次 drop，等待全部交叠拖拽结束，参数保留清理时的位置快照；隐藏时保留的效果重新可见后恢复调度。移除已确认不可达的重置代码。

### 动效一致性

- 公共面板按布局轴向准备回弹；横向及双轴容器保留原生效果，方向尚未知时保持原生行为，待决监听在方向确定或摘除时清理。
- 定位先接管横向平台惯性，重测两轴实际剩余距离；主队列交付回调前再次验收，内容在交付前改变时继续同一请求。新增可选 `LumenReveal.setHorizontalScrollMotionStopper` 与 `LumenControls.stopScroll`，用于第三方横向容器及 RecyclerView 停止适配；既有构造与 Kotlin 默认参数签名保留。
- 气泡、图标锚点、全屏形变与翻页续接统一真实时间速度与系统动画倍率，倍率换算本身保持 1 倍轨迹。长导航另修正切线的 420ms 截断，使用完整合法时长；拖拽仍保留原 420ms 限制，真实速度上限、空间切线和最短名义时长保持。
- 局部按压途中关闭系统动画后，在后续事件或既有/手动帧中清理瞬态状态；修正文档中纯装饰角标的排除建议，自管手势控件继续显式排除。

公共 View 入口与契约版本1保持；新增可选 API 的修订编号按用户明确要求记录于 `docs/VERSIONING.md`。未更换 shader、光学常数、弹簧参数、默认 Rive 后端或构建/依赖钉点。API27–32的设置与进程倍率通知存在短窗口，安全限幅及极小时长也可能限制精确续速；本地 JVM/受控探针、设备包编译与实际设备验收分别记录，不以编译通过替代设备或视觉验证。

## [1.4.1] - 2026-10-12

### 修复与性能

- 吸收 LiJiaHua1024 的表面连续性补丁：只改变色罩透明度时保留采样帧、GPU 资源与后端状态，并兼容原生 Canvas／Compose 目标；几何、材质或采样选项变化仍正常重建。
- 公共面板准备入口继续接入内联滚动子树，平台 `ScrollView` 复用引擎回弹视口；触摸与惯性碰边沿统一边缘处理，不替换宿主控件。
- 嵌套视口的采样寻找有效回弹祖先；同一窗口内各滚动目标独立发布状态，结束一处回弹不会清空另一处的光学状态。
- 长按拖动的局部溢出绘制扩展到四个方向，支持多层滚动视口与可读圆角裁剪；只补绘当前目标的外部区域，原生内部、其他内容和面板外缘保持。部分可见控件携带原有可见片段，结束时按所有权归还临时裁剪。
- 控件完全回到矩形视口内时直接跳过补绘，避免 Android 8.1 的保守 Canvas 裁剪结果造成空绘制。
- 独立绘制目标关闭时刷新宿主缓存；实时采样器遍历期间延后弱引用队列清理，避免遍历集合被修改。

### 可选原生 Compose 原型

- 纳入独立 `LumenSurfaceTarget`、原生材质节点、同 Composition 背景来源、Lazy 生命周期与长按弹性第一阶段实现，复用原有渲染后端与资源预算。
- `lumen-compose` 单独提供，core/motion 继续不依赖 Compose；原型支持范围、复杂背景、原生回弹、Modal 以及性能对照的待验收项见 `docs/NATIVE_COMPOSE.md`。
- 修正原生手势测试的早期移动事件时间，避免慢速模拟器的输入注入等待改变被测试的手势时序；保留原有位置断言。

原有 View API 与契约版本 1 保持兼容。该修订编号及新增可选 API 的编号例外按用户明确要求记录于 `docs/VERSIONING.md`。

## [1.4.0] - 2026-10-12

### 修复

- Dialog 内的玻璃输入框与其他表面统一使用当前原生回弹坐标，AGSL 与位图回退均接入；位图路径在表面两端匹配原生变换。
- 选择器在指示框移动或跟随长按变换后重录背景，静止时停止刷新；横向溢出条带同时携带独立的选中背景。
- 面板长按横向拖动支持 NestedScrollView、直接包装的回弹视口和引擎生成的内嵌圆角，继续保留纵向裁剪、外层面板圆角及原生裁剪 flags。

### 兼容 API

- 新增可复用的 `LiquidStretchSampling`，让宿主适配器与内置渲染器共用坐标解析和位图近似，契约版本保持 1。
- 既有 JVM、硬件窗口像素与模拟器测试清单覆盖以上路径，验证结果分别记录在发布附件中。

## [1.3.0] - 2026-10-12

### 修复与性能

- 公共面板统一裁剪内嵌页面与滚动视口，圆角跟随面板，独立背景页面整体裁剪；已有自定义 outline 保持优先，真实尺寸变化后更新边界。
- 回弹按最近惯性帧估算碰边剩余速度，保留反向、接管、结束与首帧回退；回弹光学状态按窗口隔离，弹窗不再重录背后 Activity 或延长其截图抑制。
- 限高滚动控件改由引擎提供 typed nested-scroll 路径，公共面板入口一次性安装回弹，保持短内容自然高度、上限、原布局参数及安装幂等；安装失败恢复原生 overscroll。

### 兼容 API

- 新增 `LumenMaxHeightScrollView`、`LumenPanelScroll.prepare` 和 `LiquidStretchWindowRegistry`；原 `GlowEngine.onStretchDistance` 两参数入口保留，新重载带默认转发，契约版本仍为 1。
- 不增加生产依赖、逐帧层级遍历、位图或离屏层；保留已有长按拖动与裁剪保护。

本地 806 项 JVM 测试、构建与 Lint 通过；PMA110/API37 的新旧 19 项专项通过，两次弹窗强度更新的背后绘制计数保持 6 → 6。样例帧数据不作为实际宿主 FPS 改善结论，四档远端模拟器结果独立验收。

## [1.2.6] - 2026-10-11

### 修复

- 恢复有横向留白的局部面板内控件长按拖动：只补画当前控件越出原生竖向视口的左右条带，内部保持原生绘制。纵向滚动裁剪、面板真实圆角及裁剪归还保留，不移动或隐藏来源View、不改透明度、不新增位图或离屏层。
- 补充真实高光、条带不叠色、部分行、松手/取消/销毁/回抓和PixelCopy窗口buffer门禁，旧六项裁剪回归继续强制执行。未知裁剪路径或不可等价绘制的内容保守回退。
- P2测试夹具在高密度设备上限制到原有像素预算内并等待真实布局；生产预算及原断言不放宽。

### 依赖

- 更新已有稳定依赖：AGP 9.4.1、Kotlin 2.4.21、AndroidX Core 1.19.1、Gradle 9.8.1；九模块统一Build Tools 37.0.0，现有Actions升级到已核验版本。Rive 保留最新兼容 API 27 的 11.14.0；11.14.1 的原生 ELF TLS 依赖 API 29，详见依赖核验文档。
- minSdk27、compile/target37及契约版本1保持；其余已有库已核对为最新稳定。Sample增加独立R8验证，精确处理Lottie所带Okio的可选Nullable注解，并核对新版本许可证。

本地793项JVM、九模块Lint零错误、R8和许可证门禁通过；PMA110/API37同一最终包的P2与新旧拖动26项通过，含硬件窗口像素。远端四档模拟器结果独立验收。详见依赖刷新与裁剪审阅文档。

## [1.2.5] - 2026-10-10

### 修复

- 长按拖动填满滚动视口的控件时，位移和拉伸外缘被硬裁剪齐切：在最终变换阶段约束实际保留裁剪的交集，计入内边距、逐层滚动偏移、pivot、显式 clipBounds 和圆角 outline。
- 圆角轮廓内的对角形变按实际轮廓连续收敛；无法读取的复杂可裁剪轮廓保守保持原几何。继续保留 1.2.3/1.2.4 的窗口/视口停止规则、面板稳定圆角、真实布局高度与裁剪归还，不新增逐帧对象或离屏层。
- 将新行裁剪与原面板六项回归列入所有模拟器 API 档的必测门禁。高密度设备的测试夹具使用明确像素字体及远离系统边缘的触点，保留原断言。

本地引擎 793 项单测、BIL 集成 2914 项单测及 Android 37 设备六项专项通过；云端 API 27/31/33/34 结果独立验收。公开 API 与契约版本 1 保持兼容。详见 `docs/ELASTIC_CLIP_FIX_REVIEW.md`。

## [1.2.4] - 2026-10-10

### 修复

- FROSTED 高级 shader 在软透镜分支忽略局部按压、波纹及方向位移的问题：将透镜偏移合入原位移，再对总量统一执行行程预算。保留普通圆角节点复用、材质提亮和 1.2.3 的裁剪修复，不增加逐帧资源创建。
- GPU 线性淡出测试使用均匀的真实底图，并计入 FROSTED 的 1.08 倍亮度与 +10 sRGB 偏置；透明输入的预乘合成参照同步计入该材质处理，继续检查来源 alpha、色罩和下层内容。

1.2.3 已发布标签保持不变。该版本的 API 27 与新增面板裁剪/拖动回归通过，但 API 31/33 暴露上述 shader 与像素参照问题；API 34 模拟器中途失联，不作为完整验收。1.2.4 的完整远端矩阵结果需独立记录，不能从本地门禁推断。

## [1.2.3] - 2026-10-10

### 修复

- 长按拖动只临时放行控件内部包裹层的裁剪，在滚动视口、自定义边界和窗口根停止；标记面板只借用内边距，不解除面板的子内容裁剪。紧包裹提升也遵守同一边界，避免整个展开面板成为形变目标。
- 图标锚点面板落定后继续用真实卡片的圆角路径裁正文，布局增高后更新路径；表面、描边和投影继续独立绘制，不保留动画终点的旧高度。
- 正式吸收宿主已经使用的普通圆角表面节点保留、透明度与预乘 alpha 归一化修复，普通圆角长控件形变时保留采样器，避免重新创建节点后首帧回退或重放旧背景。保留 1.2.2 的滚动、缩放采样几何修复。

### 新增

- 可选的线性边缘淡出、背景透明度、软件模糊半径、ARGB 渐变边缘及 `LumenSurfaceLegibilityController`；未配置时沿用既有默认值。
- 开放已有的低层面板、气泡、标题、翻页、手风琴与原生回弹原语，宿主可保留自己的皮肤、View 树和业务回调，统一使用引擎实现。
- `ContainerMorphController` 增加位置刷新、宿主几何和内部返回回调接入；原 `LumenActivityDelegate` 构造签名继续可用。`LumenAnimator` 统一宿主动画创建入口，`CompactMotionPolicy` 提供高度与透明度同步插值，`BoundedNavigationMotion` 支持宿主声明原有条目上限。

本次按用户指定编号使用 1.2.3，契约版本仍为 1。新增像素裁剪与实际拖动边界 instrumentation 回归；测试包编译、JVM 门禁与静态检查不代表真实设备视觉验收。

## [1.2.2] - 2026-10-09

### 修复

- 玻璃表面在拖动、惯性或程序滚动中仍重放旧采样矩阵的问题：增加实际位置更新后的同步通知，按滚动容器作用域只刷新过期的表面；窗口监听补刷晚于pre-draw的滚动，动画通知继续按帧合并。
- 局部会话的source/target相对位置变化，以及来源录制期间child computeScroll引发的重入；同一祖先平移且相对矩阵不变时不重录目标，录制重入在最外层finally后去重补查，暂停、关闭和异常退出均清空暂存。
- 共享GPU来源录制尺寸或采样倍率变化后，已有代理仍使用旧逆倍率；只在成功录制且几何变化时刷新相应GPU代理，普通内容更新继续共享节点。
- 后台Activity的迟到滚动通知，以及OnDraw分发期间移除监听的异常中断清理问题。

### 新增

- `LumenActivityDelegate.notifyScrollPositionChanged(scrollHost)`与`LumenSurfaceSession.notifyScrollPositionChanged(scrollHost)`；`GlowEngine`提供默认实现。
- `LumenPageScrollView.onScrollPositionChanged`可空属性，在实际scrollX/Y改变后同步回调，构造后绑定、销毁时清空；原三参数构造保持不变。

本轮按用户指定编号发布为1.2.2，契约版本仍为1；版本规则与接入说明已同步。单测、构建和静态审计不等于真实设备视觉验收，发布Demo仍由四版本模拟器门禁控制。

## [1.2.1] - 2026-10-08

### 新增

- D14可选重力光源，默认关闭；方向映射、时间滤波、倾斜和角速度上限、发布间隔与死区、显式生命周期和可注入输入。
- D20独立效果模块：风格化薄膜、纸张、有限时长能量，API33生成器与Canvas回退，完整参数开关和schema1回放。
- D21固定128槽粒子池，确定性种子、时钟、数量/面积/寿命预算，静止停止调度和暂停保留/清空选项。
- D22统一资产会话与独立Lottie6.7.1、PAG4.5.98-noffavc、Rive11.14.0模块，文件/画布/播放预算、后台解析、过期结果回收、主动关闭；核心不依赖播放库。
- Demo提供中文调参、本地动画导入、Rive画板/时间线/状态机及输入选择、固定时钟、诊断。Rive原生时钟不支持任意速度、重复次数或确定性寻帧，也不受提交帧率控制。

本轮未加入Compose接入层、NativeBackdrop或Mesh；模拟器检查不代表真实手机传感器能耗验收。

## [1.2.0] - 2026-10-08

### 新增

- 独立四角、双形状平滑融合与解析梯度、有限池波纹、局部按压及变换驱动光源。API33+直接Paint Shader复用实例，通过原始数值更新连续状态。
- 固定清晰/弱模糊/强模糊输入的渐进混合；软件录制与滤波有像素、字节、条带高度和更新率上限。低版本保留轮廓与固定模糊回退。
- 阅读/通透/不透明易读/装饰意图、角色默认值、宿主覆盖开关、尺寸比例限制及独立细节预算与滞回。
- 来源代次/可用性/依赖环校验、五类采样范围、应用侧录制与效果计数、固定时钟及schema1参数导入导出。
- 真实滑动选择器融合装饰；保留业务选择、无障碍选项和原有可打断动效，关闭只恢复自己持有的资源。
- 第三方固定版本许可附件进入AAR与源码包；Demo提供中文参数面板和固定场景FrameMetrics基准。

### 修复

- 静止来源在首次注册或参数重新配置后补发一次取样帧，避免无限停在FRAME_PENDING。
- 参数回放严格拒绝已知字段的错误类型、非有限值、未知schema及不支持的颜色契约；不部分应用错误配置。
- 保护来源在首次捕获前被拒绝，依赖来源换代会重新检查拓扑，旧结果不能复活。
- 模拟器崩溃日志读取设15秒上限，保留设备必测门禁。

不包含传感器、粒子、Compose适配或NativeBackdrop/Mesh。新路径使用sRGB ARGB8888输入，不宣称HDR视觉或真实手机性能验收。

### 前轮修复（原1.1.1候选，合并于1.2.0发布）

- 软件表面的处理间隔各自生效，共享来源中的高频表面不会加速低频表面；低频表面的最后一次变化仍补采，静止后停止工作。
- 关闭表面、切换配置、暂停或释放图形资源后立即更新诊断，不再保留上一帧后端状态；首次可见帧仍是历史计数。
- 软件批次在释放/恢复之间过期时，重新唤醒待采样表面，避免恢复后的首帧停在静态回退。
- API34设备检查采用标准镜像、固定36.5.11模拟器及Skia OpenGL/SwiftShader，关闭存在原生断言的模拟器Vulkan路径；保留真实像素断言，失败输出完整crash buffer。
- 手动发布工作流按指定标签检出源码，确保Demo附件来自该发布版本。
- 设备报告校验拒绝零测试、缺少必测项、跳过必测项及runner错误，防止APK安装失败却被Gradle报告成功时误发布。

## [1.1.0] - 2026-10-07

新增公开 API，按 `docs/VERSIONING.md` 属次版本（1.1.0）。

### 新增

- 局部视效会话 LumenSurfaceSession：可逆背景绑定、任意现有内容源、窗口/反馈校验、GPU共享录制与软件回退。
- 逐表面模糊/折射/渐隐/着色/描边与采样预算、动态配色、局部暂停/降级及异步诊断；配置不读取宿主偏好。
- 局部视效调节实验室和跨窗口示例，新增参数/预算/所有权契约及六项设备集成测试。

- **来源交互效果的显式保留**：新增 `ElasticTravelPolicy.PARENT_BOUNDS` 与 `MorphCornerMode.CAPSULE`，供宿主保持原列表交叠行程和胶囊形变起点。默认仍避让兄弟/使用来源声明圆角；规则按手势或面板固定，构造签名及三参数圆角方法保留。
- **尺寸受限的背景预览**：新增后台 API `LiquidBackgroundStore.decodePreview(...)`，接收宿主的控件像素尺寸与配色，单张位图限于 2 MiB。Demo 设置页展示布局后解码、代次校验和 Activity 所有的任务清理。
- **视效调参 `LumenEffectTuning`**（适配标准 §2.5）：五个相对默认值的倍率，默认 1 即引擎原样。
  - `edgeHighlightWidth`（0.25～4）/ `edgeHighlightIntensity`（0～3）：表面边缘高光的厚度与亮度。柔光缩放边框描边；高级材质缩放折射 rim 带、轮廓描边与廉价路径的高光带，镜面、菲涅尔强度同比缩放；rim 加厚时采样 padding 同步撑大。
  - `dragDeformation`（0～2）：长按拖动时控件的形变程度，跟手位移行程、按压收缩与拉伸一起缩放，0 关闭形变；位移仍不越过相邻卡片，拉伸仍受绝对上限约束。每次按下时读取；回弹中重新抓住控件时按本次倍率反推按压进度，尺寸不跳变。
  - `dragGlowIntensity`（0～4）/ `dragGlowRadius`（0.5～2）：长按拖动时触点光晕的亮度与半径，每次按下时读取，可即时生效。
  - 接入：`LumenActivityDelegate` 第三个参数 `effectTuningProvider`（`@JvmOverloads`，旧写法不变）、`LumenActivity.resolveEffectTuning()`、`LumenElasticInteraction` / `ElasticInteractionController` 的 `effectTuning` 参数（带默认值，源码兼容）。
  - `LumenEffectTuning.clamped(...)` 把滑块等连续输入收进范围。
- **演示包**：`sample` 扩成可下载的完整演示（README「下载 Demo」），发布在 Release 页的 `lumen-demo-<版本>.apk`。
  - 新增「自适应」页：网格列数随窗口宽度变化、宽屏双栏列表-详情、窗口信息。
  - 新增「设置」页：材质与实时取样、深浅色、强调色、弹窗背景模糊、自定义背景、五项视效调参（含「恢复默认」）、诊断信息。
  - 材质页新增全部表面角色一览与控件样式（状态标签、可选中条目、悬浮栏叠层）。
  - 改设置、切材质、旋转、分屏重建后停留在原页与原滚动位置。
  - `.github/workflows/demo.yml`：构建 release 包，在 API 27 / 31 / 33 / 34 模拟器上跑冒烟测试（每页、面板与形变、长按拖动的各档调参、全部设置项、自定义背景、旋转），全部通过后才附到 Release。
- **持续集成**：`.github/workflows/ci.yml` 在推送与 PR 上跑构建门禁（`ENGINEERING_RULES.md` §11）。
- **仓库规范**：`.editorconfig`（UTF-8、LF、4 空格缩进）与 PR 模板（对照发布检查与工程规则的自查清单）。

- **选中框连贯滑动 `LumenSlidingSelection`**（适配标准 §13.11，移植自来源工程 JEV 灵敏度面板）：单选组的选中框从旧选项连续滑到新选项，位置与尺寸一起插值，曲线与时长同来源。相对来源的改进：
  - 选中框逐帧用 `layout()` 直接摆放，不再逐帧 `requestLayout`；
  - 中途改选从当前位置**与速度**续接（来源从零速度重新起步），反向时不甩过目标；
  - 支持横向分段与竖向列表；逐帧通知引擎，高级材质采样跟得上；
  - 标题高亮按选中框覆盖比例连续计算，修复来源连点三项时第一项停在半高亮、改向时颜色跳变；
  - 选中行被长按拖动时选中框跟随形变。
  - 演示包：动效页新增竖向示例，设置页的三排互斥选项改为分段控件（滑到位后再应用）。

### 修复

- **实时玻璃的稳定采样源清晰度**：移植来源工程 `9113803`；实时截图缺席时使用未预模糊的稳定底图，抑制缓存与回退同源，AGSL 比例跟随实际绑定位图。截图填充、窗口直采与溶解的绘制状态分离，静态背景与三缓冲预算保持原值。
- **默认氛围背景的颗粒放大与重复分配**：移植来源工程 `cd48a75`；两种材质默认背景不再叠逐像素噪声，Liquid 自动底图复用显示/光学位图，原配色、暗角与自定义图片模糊链保持。
- **API 31–32 的高级材质模糊后端（BLUR）第二次绑定就被淘汰**：`LiquidBlurBackendApi31` 把 `RenderNode.setPosition()` 的返回值当成成功标志去 `check`，而它表示的是"位置是否变化"。同尺寸重绑（实时取样每次换缓冲都会发生）返回 false、抛异常，BLUR 被永久淘汰，这些设备一律退到最朴素的 TRANSLUCENT。已去掉该判断，并加契约测试禁止把 `setPosition` 当条件用（演示包冒烟测试在 API 31 模拟器上发现）。
- **高级材质降级原因缺失**：后端绑定底图失败、内存压力降到 TRANSLUCENT 这两条路径淘汰后端时没有记录原因，诊断里只看到后端变成 TRANSLUCENT、「降级原因」却为空。现在分别记录异常类型与 `memory-pressure`（演示包在 API 31 模拟器上发现）。

## [1.0.0] - 2026-09-27

首个独立版本，从 Bilibili Innocent Lab 模块中抽离，详见 `docs/PORTABILITY_AUDIT.md`。契约版本 1。

### 新增

- **两套材质**：
  - 柔光（`MATERIAL_YOU`）：静态环境磨砂，加上悬浮表面的软件透镜；
  - 高级材质（`LIQUID`）：RuntimeShader 折射与 PixelCopy 实时取样，后端按 REFRACTION → BLUR → TRANSLUCENT 单向降级。
- **材质两阶段激活**：新会话首帧绘制成功才确认健康；确认前进程死亡或渲染器失败，都会自动回退到柔光。
- **宿主接入层**：
  - `LumenActivityDelegate`：组合式，任意 Activity 基类都能用；
  - `LumenActivity`：继承式。
- **进程级入口**：`LumenEngine`，负责配置、材质选择、实时取样开关和内存压力释放。
- **`LumenPalette`**：由宿主提供配色，引擎不取壁纸色。
- **`LumenStorageNames`**：存储文件名可配置，便于从旧版本无损迁移。
- **悬浮栏可读性**（`GlowFloatingChrome`、`GlowBackdropTarget`）：滚动边缘溶解、按下方内容自适应补偿、API 31+ 的内容节点玻璃。
- **回弹视口**与手势归属声明（`ElasticGestureClaim`、`LiquidStretchGestureObserver`）。
- **触摸光晕**（`GlowState`、`TouchGlowRenderer`）：纯几何状态机，零分配绘制。
- **自定义背景图**（`LiquidBackgroundStore`）：有尺寸和字节预算，带 schema 校验。
- **可选模块 `lumen-motion`**（交互与动效）：
  - 长按弹性形变与触点高光（`LumenElasticInteraction`）；
  - 可打断动画内核；
  - 弹窗呈现器（`LumenModalPresenter`）：条目/图标锚点形变、锚定气泡、标题迁移与描述分层、覆盖式子面板（二级面板上再开三级面板）、背板压暗、背景模糊、预测式返回；
  - 条目形变成全屏 Activity（`ContainerMorphLauncher` / `ContainerMorphHost` / `ContainerMorphController`）；
  - 可打断翻页与文字链（`LumenPagePager`、`PageTextChain`）；
  - 手风琴（`SectionExpansionController`）；
  - 定位并高亮（`LumenReveal`）；
  - 微动效与命名曲线（`MicroMotion`、`LumenEasing`）；
  - 胶囊底栏（`LumenNavigationBar`）与分段档位条（`LumenSegmentScrubBar`）；
  - 去掉排布上的硬编码：翻页器不限页数；底栏最多 6 项、档位条最多 8 段且超出时报错（原来静默丢段）；定位支持 `RecyclerView` 等任意竖向滚动容器；气泡按 Activity 窗口定位（分屏、自由窗口）；弹窗可指定标题 View、未给宽度时最宽 560dp；全屏形变的飞行标题沿用目标页字形，两端按文字本身定位（标题带内边距时不再在结尾横跳）；角标轴心按布局方向；悬浮栏支持不贴边的悬浮表面与同边多条栏；
  - 多种卡片尺寸与排布的适配：长按弹性按相邻卡片限制行程；两类形变从来源自己的圆角开始；手风琴支持网格与横排的行高换算；文字链不放开横向轮播的裁剪；定位先横向滚到轮播里的目标；排序在网格与横向列表里自动放开方向，大卡片拾起放大封顶。
- **可选模块 `lumen-controls`**：`SwitchCompat`、`CheckBox`、`EditText` 换装；翻页器的 `SwitchCompat` 识别（`switchParts`）；长按拖拽排序（`LumenReorderCallback`）。
- **示例应用 `sample`**：按适配标准逐条对照的最小接入。
- **Maven 发布配置**：坐标 `com.lumen.coacervation.engine:lumen-engine` / `lumen-motion` / `lumen-controls`。
- **文档**：适配标准、架构、公开 API、工程规则、版本规则、BetterAndroid 倡议、可移植性审查报告。
- **工具**：DEX `check-cast` 审计脚本 `tools/audit_checkcast.py`；来源工程迁移脚本（引擎、测试、交互与动效各一份，保留供追溯）。

### 相对来源工程的变化

- 弹窗、全屏形变、弹性交互的编排从来源工程的 Activity 里抽成通用组件；覆盖式子面板从调用点约定升格为正式 API。
- 长按弹性对开关的排除从 `SwitchCompat` / `Switch` 泛化为"除复选框、单选框以外的 `CompoundButton`"，动效层因此不依赖 AppCompat。
- 来源工程中按窗口开关预测式返回的反射实现没有纳入（零反射），改由 manifest 声明。
- 长按弹性朝相邻卡片的方向不再越过邻居（来源工程在竖向列表里允许重叠几 dp）；锚点形变的起点圆角从"一律短边一半"改为"来源声明的圆角优先"。
- 去除对 BetterAndroid、KavaRef 与 AppCompat 的依赖，AppCompat 只留在可选模块里。
- 删除从未被读取的 `materialOutline` 参数。
- 两个版本判断属性补上 `@ChecksSdkIntAtLeast`，并删除随之变成冗余的判断。
- 线程、RenderNode、日志前缀统一为 `Lumen-`。
- 默认存储文件名改为 `lumen_*`。
