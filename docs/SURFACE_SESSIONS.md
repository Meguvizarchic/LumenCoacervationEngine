# 局部视效会话

> 自 1.1.0 起提供；本文描述当前版本的行为，随版本更新。

LumenSurfaceSession 用于已有应用里的顶底栏、局部浮层和独立 Dialog 窗口。不修改根背景、Window、层级、输入或偏好。
完整 Activity 继续使用 LumenActivityDelegate；调用方保留自己的 Activity 基类、授权门和业务回调。

```kotlin
// Activity 内推荐（自 1.6.2 起）：配色默认跟随当前深浅色，Activity 销毁时自动关闭
val session = LumenSurfaceSession.forActivity(this)
// 其他 Context 或需要自己控制关闭时仍用构造：LumenSurfaceSession(context, palette)
val binding = session.bind(bar, LumenSurfacePresets.floating(), content)
session.setListener { id, backend, failure, firstVisible -> /* 绘制栈之外，主线程 */ }
binding.update(LumenSurfaceOptions(opacity = 0.8f))
session.updatePalette(nextPalette)
session.notifyPositionChanged()
// 在滚动容器实际 scrollX/Y 更新后；动画仍用上面的显式位置通知。
session.notifyScrollPositionChanged(scrollHost)
binding.close()
session.close()
```

## 每次刷新都调用 `ensure`（推荐，自 1.6.2 起）

宿主随主题、滚动状态或页面阶段反复刷新表面时，用 `ensure` / `ensureSource` 代替自己维护绑定表：

```kotlin
// 旧写法：宿主自己记绑定与背景归属，并在重绑时保存 padding
val binding = bindings[view]
if (binding?.isBound != true || owned[view] !== view.background) {
    binding?.close()
    val padding = intArrayOf(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom)
    bindings[view] = session.bindSource(view, options, source)
    view.background?.let { owned[view] = it }
    view.setPadding(padding[0], padding[1], padding[2], padding[3])
} else if (changed) binding.update(options)

// 新写法
session.ensureSource(view, options, source)   // View 来源用 session.ensure(view, options, sourceView)
```

- 已绑定、来源相同、背景仍是引擎装上的那块：就地 `update`（选项相同即空操作，不重建、不失效），返回**同一个**绑定对象。
- 从未绑定、绑定已关闭、来源变化，或宿主换掉了背景：重新绑定，包裹宿主的新背景；关闭时还原的也是这块新背景。
- padding 一直由引擎保留，宿主不需要保存与恢复；会话关闭后返回未绑定的空句柄。
- 同一绑定条目始终交回同一个 `LumenSurfaceBinding` 实例（`bind`/`bindSource`/`bindTarget` 同样如此）。

## 可选原生 backdrop

绑定默认保持显式来源采样。对基础 FROSTED 圆角 View 背景，可调用 `binding.setRenderTargetBackdropEnabled(true)` 请求 API 37.2 的原生 backdrop；它处理当前渲染目标中在本节点之前已绘制的像素，宿主需确认其内容及顺序符合场景。`source` 继续用于来源安全校验与回退，不能用它选择原生路径的输入。完整示例及范围见 [NATIVE_BACKDROP.md](NATIVE_BACKDROP.md)。

必须为硬件 Canvas、完整 SDK 版本不低于 37.2、Session `gpuScale=1`，且未启用有效折射、渐隐或改变视觉的增强效果；透明度/材质权重完整，View 及祖先没有缩放、旋转、独立图层或旧式 Animation。仅允许整数像素平移，背景 View 自身不能有 scroll 偏移，祖先滚动仍可用并按既有位置通知协议更新。包含模糊 halo 的矩形必须完整位于 window/decor 边界内；小数平移和边界裁剪主动回退。自定义内容来源、draw-only target 和复合材质保持显式采样。低版本、软件画布、不匹配及失败时回退，来源可用性、同窗口、防反馈、GPU 区域预算、质量执行预算、隐藏/失焦和释放策略继续生效。

首次成功前保留既有来源录制作为安全回退；同组全部表面已成功使用原生路径后停止该组多余的旧录制和软件采样，混合组继续服务仍需显式来源的表面。切换或回退时重新激活旧路径。原生失败在绑定内锁存，配置更新、暂停/恢复和开关切换不会重试；关闭、暂停、释放和 detach 清理节点资源。内部条目通过非版本接口 `RenderTargetBackdropHandle` 持有 API 37.2 实现，配合模块 R8 消费者规则隔离高版本类型。`binding.renderTargetBackdropState()` 返回独立状态快照；旧的 `GPU` 后端枚举同时覆盖两种 GPU 路径，应结合 `active` 判断。

原生输入受绘制顺序、离屏图层、裁剪和窗口边界影响，不保证与来源 View 的采样像素相同，也不能读取独立视频 Surface。宿主必须避免自定义祖先 saveLayer/RenderEffect 等隐藏离屏语义；View.layerType 门控只能检测显式层。目前尚无 API 37.2 设备像素及性能证据，不承诺更快或零拷贝。

## 来源和窗口

source 应当是表面下面的现有内容，不能包含会话注入的任何表面。引擎检查窗口 token 与祖先关系，拒绝跨窗口和反馈回路。
同一来源的多个表面共享 GPU 录制；软件路径沿用后台单飞、有界的区域透镜采样。自 `1.6.7` 起，`LiveBackdropSampler` 改用进程共享有界 2 线程池（`ThreadPoolExecutor`，队列上限 `64`、核心线程 `30 s` 空闲超时回收），避免多会话场景下反复创建和关闭独立工作线程。
滚动容器应在实际位移回调中同步调用 `session.notifyScrollPositionChanged(scrollHost)`，覆盖拖动、惯性和程序滚动，销毁时解除自己的回调。只比较受该容器影响的 source/target 相对矩阵；两者跟随同一祖先平移且相对矩阵不变时，不重录目标。通知不提前更新几何足迹，足迹只由成功的硬件绘制登记。

跳过重算有两条前提，调用方必须遵守：**传实际发生滚动的那个 View**（传它的祖先会让 source/target 都被判定在容器内，从而漏掉真正滚动的那个容器）；**只对 `installsBackground` 的条目生效**——这类条目的 target 就是 host View，视图链关系成立；自定义 target 的 `coordinateView` 按接口契约只标识窗口（见 `LumenSurfaceTarget`），真实几何不一定跟随它，因此仍走原路径。
来源本身就是滚动容器、或来源包含该容器时，通知只将内容采样标脏；来源按其父级显示列表的方式录制（先施加自身滚动偏移），所以采样跟随实际滚动位置；从干净变脏时最多安排一次来源绘制帧，不在滚动回调中录制来源或新建位图。纯粹移动来源祖先只刷新相对几何，不强制重录来源像素。
来源录制中的 child `computeScroll` 也可能更新位置；这种重入只临时记下滚动容器身份，同一容器去重，最外层同步录制结束后再补做相对几何检查。暂停、关闭或异常退出都会清空暂存，不递归录制来源。
共享 GPU 内容正常重录且尺寸/采样倍率保持不变时，目标继续引用同一个内容节点；录制尺寸或倍率改变后，只失效该来源已有的 GPU 代理，让它们重新登记矩阵中的逆倍率。API 31 例外：该版本 HWUI 缓存滤镜结果，每次重录后都失效该来源的 GPU 代理，让玻璃换用像素等价的滤镜（`ENGINEERING_RULES.md` §13）。
GPU 共享录制按该来源最快表面的间隔更新；软件逐表面的像素处理分别遵守各自间隔，较慢表面在运动结束后仍补采最后的变化。
Dialog/Story 浮层要传入本窗口的来源。来源或目标 detach 后会解绑；重新附着需要重建绑定。
可实现 `LumenContentSource`；`coordinateView` 在绑定期间必须稳定，`drawContent` 在其局部坐标录制。
会话将 GPU 与软件录制统一裁到 `coordinateView` 声明的 `[0, width) × [0, height)` 来源区域；背景或祖先绘制超出该区域的指令不能成为模糊 halo 的输入。裁剪发生在来源自身滚动补偿之前，局部滚动与窗口位置协议不变；需要更大取样范围时由调用方提供具有相应声明区域的来源。目标控件的溢出绘制和旧版非 Session 的 `GlowContentCapture` 路径不受这一裁剪影响。
只有真正排除了全部注入表面时，才能声明 `excludesSurfaces = true`。录制不得改变 View 的可见性/层级，不得分配逐帧绘制对象。
引擎录制时也会抑制自身背景，避免采样反馈循环。不同来源窗口独立监听、校验与释放，不共享纹理坐标。

## 小视口来源与共享录制

自 1.4.6 起，可以用 `LumenViewportContentSource(source, regions)` 将大来源的采样范围裁到多个表面所需区域的并集。regions 在每次 `sync()` 中同步提供表面 View、横纵 inset 和模糊 padding，单位均为该表面本地 px。调用方在会话 pre-draw 前同步；原来源的 coordinateView 在 wrapper 生命周期内保持固定。ViewGroup 用透明 overlay 坐标代理提供裁剪后的纹理尺寸，普通 View 只裁剪 Canvas。无有效相交区域时退回完整来源。

完整祖先变换、来源自身滚动、可见性、版本、依赖及反馈拒绝继续生效。原生前景探针读取 owner 的真实内容，不以自定义背景配方代替可读性输入；其区域使用完整 source/target 相对矩阵，非法区域不会改变后续样本对应的绑定。关闭 wrapper 会移除代理，但不关闭调用方的原来源。边界与接入细节见 [VIEWPORT_CONTENT_SOURCE.md](VIEWPORT_CONTENT_SOURCE.md)。

多个卡片需要裁剪同一份已混色材质时，可分别持有硬件和软件 `LumenDrawableScene`；它只封装 Drawable 的录制与回放，不创建新的材质或采样会话：

```kotlin
val hardware = LumenDrawableScene.create(hardware = true, scale = 0.5f)
val software = LumenDrawableScene.create(hardware = false)
// 调用方在素材/尺寸改变时设置 Drawable.bounds，并选择对应实例录制。
hardware.record(materialDrawable, width, height)
// 在原有卡片裁剪和坐标变换中回放；软件 Canvas 使用 software 实例。
hardware.draw(hardwareCanvas)
// 退场时释放两份录制。
hardware.close()
software.close()
```

只有 API 29+ 的硬件场应用 scale，软件保持完整分辨率；硬件实例拒绝软件 Canvas。硬件节点在 resize 后保持身份，scale 创建后固定，右/下边界取整由调用方现有逻辑裁剪吸收。每个实例的 dirty、可见性、每帧最多录制次数、尺寸与预算仍由调用方负责；关闭后迟到的 record/draw 不重新分配资源。不能把 quarter logical pixels 的结果直接当成真实设备帧时或功耗收益。

## 配置与调节

配置显式传入、不自动持久化。宿主保存自己的用户意图，并提交不可变配置。构造器拒绝非有限值和越界参数。

| 对象 | 参数 | 默认 / 范围 |
|---|---|---|
| Surface | enabled / material / role | 开启；FROSTED；FLOATING |
| Surface | radiusDp / opacity / color | 24dp，0–128；1，0–1；null=palette.surface |
| Surface | tintEnabled / tintOpacity / fallbackTintOpacity | 开启；0.20 / 0.80，均 0–1 |
| Surface | edgeEnabled / edgeWidthDp / edgeIntensity | 开启；1dp，0–8；1，0–3 |
| Surface | clipBackground | 开启；不裁剪子 View |
| Sampling | enabled / backend / softwareFallback | 开启；AUTO；开启 |
| Sampling | blurEnabled / blurRadiusDp | 开启；10dp，0–48；0 也关闭模糊 |
| Sampling | refractionEnabled / refractionStrength | 开启；1，0–2 |
| Sampling | minIntervalMs / softwareScale | 28ms，0–1000；1/3，0.05–1 |
| Sampling | maxSoftwarePixels | 24000，1024–96000（含外沿） |
| Sampling | fadeEnabled / fadeHold / fadeEnd / fadeDirection | 关闭；0 / 1，0–1且end≥hold；从上到下 |
| Sampling | fadeCurve | `SMOOTH` 保留原缓动；`LINEAR` 在 hold–end 区间等速衰减，所有后端一致 |
| Session | enabled / maxSurfaces | 开启；16，1–32；降低前需解绑多余表面 |
| Session | maxSoftwareBytes | 8 MiB，256 KiB–16 MiB；所有来源活跃软件缓冲合计 |
| Session | maxGpuContentPixels / maxGpuSurfacePixels | 各 4194304，16384–8388608；录制和效果层分别计量 |
| Session | maxGpuDimension / gpuScale | 4096，128–8192；1，0.1–1 |
| Session | autoPauseWhenHidden / pauseWhenWindowUnfocused | 开启 / 开启 |
| Session | restoreBackgroundOnDetach / registerMemoryCallbacks | 开启 / 开启 |
| Session | diagnosticsEnabled | 开启；控制状态通知，仍可显式查询快照 |

旧纹理可能仍被显示列表引用，不主动 recycle；越界降级，不无限扩容。
`fadingBand` 关闭折射和描边、无圆角、启用渐隐与 0ms 间隔；`staticPanel` 关闭采样。预设可用 `copy` 调整。

## 生命周期、失败和诊断

`AUTO` 优先硬件节点（API 31+，并在 API 31–32 经 `BlurCapabilityProbeApi31` 做能力探测）；`LIQUID` 折射需 API 33+。GPU 不可用/失败按开关退到软件柔光，最后是静态。
`binding.diagnostics().effectiveMaterial` 区分请求和真实材质。失败后不逐帧重试；显式重建会话才重新尝试。
`pause` / `resume` 服务宿主生命周期（`1.6.7` 新增零分配只读属性 `session.isPaused`），隐藏/失焦可自动暂停。`releaseGraphics` 不清内容和设置；显式 `resume` 或内容通知恢复资源；`1.6.7` 在窗口先失焦后重新获焦且未手工 `pause` 时也会自动解除后台触发的 `memoryReleased`（前台手动 `releaseGraphics()` 与手工 `pause()` 契约不变）。
内置系统内存回调采用 API 34–37.2 分级策略：`RUNNING_LOW`（10）/ `BACKGROUND`（40）/ `MODERATE`（60）触发 `LumenMemoryPressureListener.onTrimCaches()`（`1.6.7` 驱动 `session.trimCaches()` 与 `ControlShadowTextureCache.onTrimCaches()`，仅释放可重建的备忘位图、空闲 `Picture` 池、控件阴影纹理及已暂停或无前台消费者的 GPU 缓冲，不置 `memoryReleased` 也不降级前台活跃玻璃），`RUNNING_CRITICAL`（15）/ `>= COMPLETE`（80）与 `onLowMemory` 触发 `releaseGraphics()`，Trim 20（`UI_HIDDEN`）与 5（`RUNNING_MODERATE`）不触发。图形预算或采样配置变化释放旧资源并更新代次，迟到软件结果被丢弃。

- **按需热压力与质量压力调节（`1.6.7`）**：进程级按需枢纽 `LumenThermalHub` 在首个活跃表面登记时挂载系统热回调、在全部表面注销或会话暂停/关闭时立即注销并释放 Binder 中转引用——API 36+ 经 `ThermalHeadroomBackendApi36` 使用 `PowerManager.addThermalHeadroomListener`（零轮询推送，失败自动回退 API 29），API 29–35 经 `ThermalStatusBackendApi29` 使用 `PowerManager.addThermalStatusListener`，API 27–28 保持无压 `0f`。系统热压力与 `binding.setQualityPressure(pressure)` 取较大值作为有效压力，平滑作用于标准 GPU 捕获倍率（100% → 50%）、软件采样像素上限（100% → 40%）与最小采样间隔（1× → 3×，上限 `1000 ms`），同时也传入增强质量控制器。
- **动态 `density` 刷新（`1.6.7`）**：会话弱持有原始 `Context`，在 `onConfigurationChanged`、`onPreDraw`、`updatePalette`、`updateOptions` 与 `resume()` 时检测显示密度变化；若密度改变（如折叠屏展开、多屏切换或系统显示大小调整），自动递增 `geometryEpoch`、同步更新各组 `LiveBackdropSampler` 密度并重建表面圆角、描边与阴影几何。
- **首帧预热（`1.6.7` 新增）**：可在启动空闲期主线程调用 `LumenEngine.prewarmShaders()`，提前编译 API 33+ 进程共享 AGSL 着色器，避开首帧 1.5–4.5 ms 编译尖峰。
- **硬件淡入处理（`1.6.7`）**：当绑定目标 `alpha <= 0f` 且运行在硬件加速画布时，引擎跳过实时采集但仍把静态表面录进硬件 RenderNode，并在 `alpha` 从 `<= 0` 升至 `> 0` 的首帧自动失效升级为实时玻璃，避免 `view.animate().alpha(1f)` 淡入空白；软件画布继续短路不留残影。
- **避免使用 `WeakHashMap<View, LumenSurfaceBinding>`**：`LumenSurfaceBinding` 经会话、分组及背景 `Drawable.callback` 链路间接持有 `View`，把它存作 `WeakHashMap<View, *>` 的 value 会形成强引用环导致内存泄漏。刷新场景直接调用幂等 `session.ensure(...)` / `ensureSource(...)` 即可，无需自行维护绑定表。

调节采样/效果参数建议滑块松手提交，不把模糊或 Shader 配置变化作为逐帧动画；透明度连续动画改用 `setMaterialOpacity` / `LumenMaterialOpacityScope`（逐帧零分配），普通位移用 View transform 和位置通知。
AGSL 透镜在配置变化时复用，不反复编译。动态配色不 recreate Activity，文字和点击仍由调用方管理。
解绑只在背景仍由引擎持有时恢复原背景，保留当前 padding，不覆盖别人的后续背景修改。

`firstVisibleDraw` 表示绑定首次实际可见绘制，也可能是静态回退；判断 `APPLIED` 必须结合 `backend` / `failure`。
配置、暂停和资源释放会立即把当前后端更新为 `STATIC`，并给出 `NONE` / `FRAME_PENDING` / `PAUSED` / `MEMORY_PRESSURE` 等原因；`hasVisibleFrame` 保留曾经可见的历史事实。
软件截图不冒充硬件窗口可见帧。通知合并后在 draw/layout 栈外投递，关闭后丢弃；客户端异常记录 `CALLBACK_FAILED`。
诊断仅含绑定 ID、计数、后端、失败枚举和配色代次，不含用户内容、路径、Uri 或 View 引用。

## 示例、验证与适用范围

“排布”页进入“局部视效调节实验室”，包含开关、数值调节、暂停/恢复、资源释放、诊断和独立 Dialog 演示。示例不保存参数，不修改完整 Activity 的材质选择。

JVM 覆盖非有限值、渐隐、极端几何预算、失败路由、共享预算和无折射像素；源码契约守住非侵入、所有权、反馈与注销。`LocalSurfaceIntegrationTest` 随 sample 设备测试执行，验证背景/层级/padding、软件帧、动态主题、无来源静态后端、跨窗口拒绝和关闭；API 31+ 还用 `PixelCopy` 检查 GPU 渐隐的实际像素（ATD 镜像在 API 33+ 临时启用输出并在 `finally` 恢复，生产引擎不控制该开关）。

- **适用范围与验证说明**：表内预算仅约束活跃软件缓冲与逻辑节点像素，不包含驱动总显存或 GC 尚未释放的旧显示列表；示例与实验室验证未覆盖第三方应用的 Hook、Compose 或灰度发布路径。

自 1.2 起新增独立配置与重载，四角/融合/按压/光源/渐进模糊/质量和参数回放见 [VISUAL_EFFECTS.md](VISUAL_EFFECTS.md)。旧构造和默认外观保留；增强效果的位图输入仍受 `softwareFallback` 开关限制。
