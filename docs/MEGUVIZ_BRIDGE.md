# Meguviz 桥（可选，自 1.6.2 起提供）

`lumen-bridge-meguviz-android` 把 Lumen 局部会话的生命周期与 API 37.2 内存预算观察交给 MeguvizAndroid 的 `WindowSession`。它是独立的可选模块：`lumen-engine`、`lumen-motion`、`lumen-assets` 等核心模块不依赖任何 Meguviz 制品；不引入本模块的宿主，行为和体积都不变。

> **版本说明**：当前仓库本模块版本已随引擎提升至 **`1.6.7`**（含 `Activity.openLumenSurfaces` 自动 `ON_STOP`/`ON_START` pause/resume 与 `WindowSession.bindLumenMemoryBudget`）；Maven Central 历史已发布稳定版本为 `io.github.jichuo1:lumen-bridge-meguviz-android:1.6.2`（配合 `io.github.jichuo1.meguviz:meguviz-bom:1.2.0`），不含上述 `1.6.7` 新增能力。

## 为什么只有一座桥

| Meguviz 仓库 | 与 Lumen 的关系 | 本仓库的做法 | 发布与构建状态 |
|---|---|---|---|
| MeguvizUI | 已有 `meguviz-ui-lumen-bridge`（背景属性占用 + 登记） | 不重复建桥；做兼容验证 | 尚未发布到 Maven Central，仅可源码构建 |
| MeguvizDrawable | 已有 `meguviz-drawable-lumen`（绑定所有权、幂等更新、宿主替换检测） | 不重复建桥；做兼容验证 | 尚未发布到 Maven Central，仅可源码构建 |
| MeguvizAndroid | 宿主未自带 Lumen 桥 | 提供 `lumen-bridge-meguviz-android` | Central 历史已发布 `1.6.2`（当前仓库版本 `1.6.7`） |

两边功能相近的部分核对情况：

- **生命周期**：Meguviz 宿主已有 `WindowSession` + `LifecycleAdapters.bindWindow` 跟踪 Activity；`LumenSurfaceSession.forActivity` 会另在 Application 上登记一份 Activity 回调。本桥把会话直接登记在 `WindowSession` 上，不再登记第二份。
- **内存**：MeguvizAndroid 不注册系统 `onTrimMemory` 回调（由 `LumenMemoryPressureHub` 自动分级处理）；针对 Android 17.2（API 37.2）新增的字节级进程预算通知（`MemoryBudgetObserver`），`1.6.7` 提供 `WindowSession.bindLumenMemoryBudget()` 将其直接联动到 Lumen 分级图形释放。
- **帧调度**：静止页面上两套运行时都不出帧（见下文“验证与适用范围”），没有需要合并的重复调度。

## 最小接入

`lumen-bridge-meguviz-android` 与 `io.github.jichuo1.meguviz:meguviz-bom:1.2.0` 均通过 **Maven Central** 分发（`lumen-*` 制品不在 `meguviz-bom` 管理范围内；在 `1.6.7` 上线 Central 前，Central 上已发布的最新桥接版本为 `1.6.2`）。在 Lumen 源码树内本地联调则启用 `-Plumen.meguviz=true` 并使用 `project(":lumen-bridge-meguviz-android")`：

```kotlin
// build.gradle.kts：桥模块已传递引入 meguviz-android-window 与 meguviz-android-lifecycle
dependencies {
    implementation("io.github.jichuo1:lumen-bridge-meguviz-android:1.6.7")
    implementation(platform("io.github.jichuo1.meguviz:meguviz-bom:1.2.0"))
}

// Activity.onCreate（Activity 须是 LifecycleOwner，例如 AppCompatActivity）
val surfaces = openLumenSurfaces()
surfaces.ensure(card, LumenSurfacePresets.card(), content)
```

一行就够：桥在本 Activity 的窗口上打开只读的 Meguviz 窗口会话（`Permission.OBSERVE`），交给 Activity 生命周期，再开 Lumen 会话。不需要写 `onDestroy`，也不需要自己调用 `LifecycleAdapters.bindWindow`。Java 调用方写 `LumenMeguvizActivity.openLumenSurfaces(activity)`。

| 情况 | 行为 |
|---|---|
| 同一 Activity 再次调用（例如写在 `onResume`） | 返回同一个未关闭的会话，不会叠出第二个 |
| 再次调用但参数不同 | 抛 `IllegalStateException`，并明确列出不匹配项（`palette` / `options`），不会悄悄忽略新参数 |
| 宿主先 `close()` 了会话 | 下一次调用重新打开；`1.6.7` 下后续生命周期回调会自动关闭关联的只读观察 `WindowSession` |
| 不传 `palette` | 取当前深浅色的 `LumenPalette.neutral`；Activity 实现 `OnConfigurationChangedProvider` 时自动同步 `uiMode` 变化并刷新 `WindowSession` 配置 |
| 传了 `palette` | 配色原样使用、不被改写；`1.6.7` 在 Activity 实现 `OnConfigurationChangedProvider` 时仍会同步调用 `meguviz.refreshConfiguration()`，确保 DPI / 折叠屏 / 方向变更后 `ResourceScope` 保持新鲜 |
| 非主线程、Activity 已销毁、或尚未附着 `Window`（`window == null`） | 抛 `IllegalStateException`（`1.6.7` 新增空窗前置校验，提示在 Activity 窗口创建后再调用） |
| Activity 不是 `LifecycleOwner`（裸 `android.app.Activity`） | 抛 `IllegalArgumentException`，提示改用 ComponentActivity 或下面的窗口会话写法 |
| Activity `ON_STOP` / `ON_START`（`1.6.7` 新增） | `Activity.openLumenSurfaces()` 通过 `SessionVisibilityCoordinator`（读取零分配 `session.isPaused`）自动驱动 `session.pause()` / `session.resume()`；仅恢复由本观察者暂停的会话，不会覆写宿主手工 `pause()` |
| Activity 销毁 | Meguviz 关闭窗口会话，Lumen 会话随之关闭 |

宿主已经自己管理 `WindowSession` 时，在它上面开会话：

```kotlin
val surfaces = window.openLumenSurfaces()   // Java：LumenMeguvizWindow.openLumenSurfaces(window)
```

这条写法的窗口会话由宿主负责关闭（通常用 `LifecycleAdapters.bindWindow`）；窗口会话已关闭或不再接受登记时抛 `IllegalStateException`，不会留下无人关闭的会话。默认配色只在创建时取一次。基于当前依赖基线（MeguvizAndroid `1.2.0`），`WindowSession.openLumenSurfaces()` 不自动暂停/恢复，需要时由宿主自行调用 `pause()` / `resume()`（若改用上面的 `Activity.openLumenSurfaces()` 则在 `1.6.7` 起已自动跟随 `Lifecycle` 启停）。

多窗口：每个窗口各开一个窗口会话与一个 Lumen 会话，一一绑定。

## API 37.2 内存预算联动（`bindLumenMemoryBudget`，`1.6.7` 新增）

在已有的 `WindowSession` 上挂载 Android 17.2（API 37.2）进程内存预算观察器（保持与 Maven Central `meguviz 1.2.0` 的 `MemoryBudgetObserver.observeProcess` 兼容），随窗口会话关闭自动反注册，也可提前调用返回的 `Registration.close()` 解除：

```kotlin
// 推荐传入后台 HandlerThread.looper，避免系统内存回收期持锁回调阻塞主线程引发 ANR
val budgetReg = windowSession.bindLumenMemoryBudget(
    looper = budgetThread.looper, // 可省略，默认为 Looper.getMainLooper()
    session = surfaces            // 传入当前窗口局部会话以启用三阶梯冷却释放
) { budgetBytes ->
    // 恒在窗口所有者主线程回调；budgetBytes 为平台触发上限
    hostCache.trimToBudget(budgetBytes)
}
```

- **全版本安全与 R8 兼容**：API `< 37.2` 或系统无 `MemoryBudgetManager` 时直接返回 `null`（零额外分配、零异常），宿主无需手写 `@RequiresApi(37)` 门禁。模块内置 `META-INF/proguard/lumen-bridge-meguviz-android.pro`，定向配置 `android.app.MemoryBudgetManager` 与 `MemoryBudgetManager$OnOverBudgetListener` 的 `-dontwarn`，使 `compileSdk 37`（`37.0`）消费工程开启 R8 时无需额外规则即可通过。
- **同进程同 `Looper` 单观察器扇出**：同一进程、同一 `looper` 下的多个托管窗口共享唯一一个 `MemoryBudgetObserver.observeProcess` 句柄与缓存的 `Handler(looper)`。单次超限事件经 `ObserverSlot`（消除注册到发布窗口间的首回调竞态，并在同步重入时避免自锁）仅读取一次 `snapshot()` 后向各活跃窗口扇出；多窗同时升级时全进程 `LumenEngine.releaseGraphics()` 至多触发一次；全部窗口解除后自动关闭并清空共享映射。
- **线程封闭与退场保护**：入口必须在窗口所有者主线程调用；若传入后台 `HandlerThread.looper`，回调先在该 `looper` 线程读取 `snapshot()`，再经窗口 `dispatcher().post(...)` 切回主线程执行分级释放与 `onOverBudget(budgetBytes)` 回调；关闭时通过缓存的 `Handler(looper).post` 投递回观察线程反注册，若 `post` 返回 `false`（后台 `HandlerThread` 已退出）则保护性直接调用 `close()`，避免系统监听滞留泄漏。
- **三阶梯分级释放与 60 秒冷却复位**：平台 `OnOverBudgetListener.onOverBudget(long)` 传入触发阈值 `budgetBytes`，本桥从 `snapshot()` 读取真实 `processUsageBytes` / `packageUsageBytes` 与预算分母比对：
  - 传入局部 `session` 且**轻度超限**（进程与包占用均 `< 预算 × 1.15`）时，在 **60 秒冷却窗口**内平滑三级递进：
    1. 一阶：调用 `session.trimCaches()`，仅修剪可重建缓存（备忘位图、空闲 `Picture` 池与非活跃 GPU 缓冲），保留前台活跃玻璃；
    2. 二阶：调用 `session.releaseGraphics()`，仅释放当前窗口局部会话图形资源，避免一窗超限影响其他窗口；
    3. 三阶：升级为 `LumenEngine.releaseGraphics()`，释放全进程图形资源。
  - 距上次超限超过 60 秒冷却窗口后自动复位回一阶，避免早先偶发轻度超限长期粘滞升级；
  - **重度超限（`≥ 115%`）**、缺少有效用量或预算分母、局部会话已关闭或未传 `session` 时，直接走 `LumenEngine.releaseGraphics()`。

## 源码构建与本地联调

在 `LumenCoacervationEngine` 源码仓库内，为保持默认构建与不用 Meguviz 的宿主互不干扰，`settings.gradle.kts` 只在传入 `-Plumen.meguviz=true` 时才 include `:lumen-bridge-meguviz-android`。CI 已设立独立的 `meguviz-bridge` 任务自动验证该模块（含 Debug/Release 构建、单测、Lint 与含桥 APK 的 DEX 字节码审计）。本地构建直接从 Maven Central 解析 `io.github.jichuo1.meguviz:meguviz-bom:1.2.0`；若需与本地尚未发布的 Meguviz 改动联调，可在各成员库执行 `publishToMavenLocal`，并通过 Gradle init 脚本注入 `mavenLocal()`：

```kotlin
// meguviz-local.init.gradle.kts
settingsEvaluated { dependencyResolutionManagement.repositories.mavenLocal() }
```

```bash
./gradlew -Plumen.meguviz=true \
    :lumen-bridge-meguviz-android:assembleDebug \
    :lumen-bridge-meguviz-android:testDebugUnitTest \
    :lumen-bridge-meguviz-android:lintDebug \
    :sample:assembleDebug --console=plain --no-daemon
```

开关打开时 sample 多一个桌面入口“Lumen × Meguviz”（`MeguvizBridgeActivity`，可滚动的条纹内容上四张玻璃卡片），以及设备测试 `MeguvizBridgeTest`（生命周期与一行接入契约）和 `MeguvizBridgeBenchmarkTest`（三种写法的实测对照）。

## 验证与适用范围（2026-11-07）

Xiaomi 2210132C（API 33）；`MeguvizBridgeBenchmarkTest`，三种写法交替各 4 轮：只用 Lumen（`forActivity`，不引入 Meguviz）、Meguviz 与 Lumen 各自管理生命周期、桥接（一行接入）。

| 指标 | 只用 Lumen | 各自管理 | 桥接 |
|---|---|---|---|
| 4 张卡片的窗口像素哈希（含退到后台再回来） | 逐个相同 | 逐个相同 | 逐个相同 |
| 首帧（onCreate 到首帧提交，去掉首轮预热） | 30.7–70.5 ms | 29.0–41.6 ms | 38.8–56.2 ms |
| 滚动帧 TOTAL p50 | 8.53–11.15 ms | 10.64–11.75 ms | 10.56–11.49 ms |
| 滚动帧 TOTAL p90 | 10.43–17.46 ms | 16.95–25.68 ms | 17.33–25.44 ms |
| 静止 5 s 主线程唤醒 / 出帧 | 56–61 / 0 | 35–63 / 0 | 38–68 / 0 |
| 后台 5 s 主线程唤醒 | 0 | 0 | 0 |
| 前台 PSS / 后台 PSS | 156.3–159.2 / 81.3–82.6 MB | 156.0–158.2 / 80.9–83.6 MB | 156.0–157.0 / 80.6–82.0 MB |
| 一次接入的平均分配（40 次取均值） | 25.4 KB | 31.9–32.4 KB | 31.9–32.4 KB |
| 冷启动 `am start -W -S`（8 次） | 334–423 ms | 342–392 ms | 336–400 ms |

结论：

- `FrameScheduler` 与 `Choreographer` 没有重复调度：静止时三种写法都不出帧，主线程唤醒在同一量级（来自系统与测试本身）；后台都是 0。Meguviz 的帧调度器只在有人申请帧通道时才挂 `Choreographer` 回调，本页面没有。
- 引入 Meguviz 的固定开销是每个窗口约 7 KB 分配（窗口会话自己的调度器、资源作用域等），桥接与各自管理相同；这部分属于 Meguviz。
- 三种写法在帧耗时、内存、冷启动上没有可分辨的差别；桥的收益是接入更短、不容易用错，不提供额外的性能加速。

Activity 销毁后窗口会话与 Lumen 会话都已关闭；已关闭的窗口会话拒绝再开会话；一行接入的幂等、参数冲突、深浅色跟随与非主线程报错由 `MeguvizBridgeTest` 覆盖。

Meguviz 侧两座既有 Lumen 桥（仅源码构建，尚未发布到 Maven Central）兼容构建情况如下：

| 桥 | LCE 1.5.5 | LCE 1.6.1 | LCE 1.6.2（含 `minCompileSdk 37` 修正） |
|---|---|---|---|
| `meguviz-drawable-lumen` | 编译通过；设备契约 45/45（API 34 模拟器） | 编译失败：要求 compileSdk 37.2 | 编译与单测通过；设备契约 45/45；探针 17 行观测与 1.5.5 逐行相同 |
| `meguviz-ui-lumen-bridge` | 编译通过 | 编译失败：要求 compileSdk 37.2 | 编译通过 |

**适用范围与限制**：

- 上述基准和设备验证仅覆盖 API 33 真机与 API 34 模拟器，未覆盖 API 27–32。
- **关闭顺序**：`openLumenSurfaces()` 交给 Activity 生命周期托管，不需要手写 `onDestroy()`；若宿主直接使用 Meguviz 的 `UiScope` / `WindowSession` 或 `meguviz-drawable-lumen`，必须先关 binding、再关窗口会话，并显式 `surfaces.close()` 释放未托管的 Lumen 会话。两种入口不要混用。
