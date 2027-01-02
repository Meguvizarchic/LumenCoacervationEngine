# 1.6.7 发布复核

## 版本范围

- **核心性能、自适应后端与资源管理（`lumen-engine`）**：
  - `ViewSamplingMatrix` 内联原始 float 缓冲并扩展 O(1) 同父/祖先快路径，消除帧级矩阵与坐标分配；
  - 融合 `remapIlluminateUnpremultiplyFade` 与无分支 `ModernBackdropBlur` 保持位精确等价，消除 `LumenSurfaceLegibilityController` 渐变逐帧分配；
  - 新增 `LumenEngine.prewarmShaders()`（API 33+ `SurfaceShaderPrewarmApi33`）支持启动空闲期预编译着色程序，`GlowChromeGlassApi31` 在 API 32+ 复用缓存 DisplayList，`LiquidRefractionBackendApi33` 进程内共享程序并隔离跨窗口关闭；
  - 进程级 `LumenPowerSaveHub` 替代热路径高频省电状态查询，消除 120Hz 渲染期间重复 Binder IPC；
  - 新增进程级按需热压力枢纽 `LumenThermalHub`（API 36+ `addThermalHeadroomListener` → API 29–35 `addThermalStatusListener`，API 27–28 保持无压），与 `LumenSurfaceBinding.setQualityPressure(pressure)` 共同作用于标准 GPU 捕获倍率、软件采样像素上限与采样最小间隔；
  - `LiveBackdropSampler` 改用进程共享有界 2 线程池（队列上限 `64`、核心线程 `30 s` 空闲超时回收）；`LumenSurfaceSession` 新增 `trimCaches()`、`isPaused` 与动态 `density` 刷新，并与 `ControlShadowTextureCache` 同步接入 `LumenMemoryPressureListener.onTrimCaches()`。
- **消费者工程体验与新增可选公开 API（`lumen-engine` / `lumen-motion` / `lumen-bridge-meguviz-android`）**：
  - 新增无状态静态背景与描边工厂：`LumenActivityDelegate.staticSurfaceBackground` / `staticSelectionBackgrounds`、`LumenFluentControl.staticStrokeDrawable` / `staticBackgroundDrawable`；公开 `LumenPresetInputPolicy` 并补齐预设 JSON 字段级错误诊断；
  - `LumenPrismGlass` 新增 `LumenContentSource` 重载与 `setBackendListener`；
  - `LumenSlidingSelection` 支持可空指示器、`onSelectSettled` 与 `refreshHighlights()`，附着期间保持 `OnPreDrawListener` 追踪程序化行变换；
  - 可选桥 `lumen-bridge-meguviz-android`：`Activity.openLumenSurfaces()` 自动联动 `ON_STOP`/`ON_START` pause/resume、前置校验非空 `Window`、无论是否传入显式 `palette` 均随 `OnConfigurationChangedProvider` 刷新 `WindowSession` 配置并改读 `created.isPaused`；新增 `WindowSession.bindLumenMemoryBudget()`（保持 Central `meguviz 1.2.0` `MemoryBudgetObserver.observeProcess` 兼容）支持同进程同 `Looper` 单观察器扇出与三阶梯（`trimCaches()` → `session.releaseGraphics()` → `LumenEngine.releaseGraphics()`）60 秒冷却复位释放。
- **R8 隔离加固、边界修复与工具链对齐**：
  - `lumen-assets-pag/consumer-rules.pro` 补齐 `org.libpag.**`、`org.extra.relinker.**` 与 `org.extra.tools.**` JNI 规则；`lumen-engine`（含非版本接口 `RenderTargetBackdropHandle` 隔离 `RenderTargetBackdropApi37`）、`lumen-motion`（含 `Lumen*` View XML 构造器保留）、`lumen-effects` 与 `lumen-compose` 全量加固 `*Api*` 消费者规则；`lumen-bridge-meguviz-android` 附带定向 `META-INF/proguard` `-dontwarn` 规则适配 `compileSdk 37.0` 宿主；
  - 修复 API 34–37.2 分级内存压力（`LumenMemoryPressureHub`）、`RenderTargetBackdropApi37` `hasDisplayList()` 判定、帧绑定逆矩阵失效、`LiveBackdropSampler` 执行器恢复、`ParticlePool` 负 `nanoTime` 回绕、`LumenModalPresenter` 弱引用环与 Fatal `Error` 透传、`LumenMaterialOpacityScope` 重入/环路守卫、`PrismSelectionShaderApi33` 遮罩释放与 `alpha == 0` / 裁剪 / 脏区边界；`PanelContentClip` 保持向后兼容契约；
  - 构建工具链对齐 Gradle `9.9.4`、AGP `9.5.3`、Kotlin `2.5.0`（Java/Kotlin 字节码目标维持 `17`，`minSdk 27`，`compileSdk 37`）；新增可选 `Apache 2.0-NC` 双许可并全面整理文档、历史归档索引 `docs/ARCHIVE.md`、KDoc 与 AI Skill。
- **兼容性**：本版本按用户明确指示编号为 `1.6.7`（作为新增可选公开 API 的编号例外，详见 `docs/VERSIONING.md`），未删除或破坏性改变任何公开 API，契约版本仍为 `1`，`SkinId` 与持久化协议、`minSdk 27`、`compileSdk 37` 均保持兼容。

## 本地与远端验证

以下记录基于 `1.6.7` 当前工作树：

- 全量构建门禁（`assembleDebug testDebugUnitTest :sample:testReleaseUnitTest lintDebug` 与 `:sample:assembleRelease -Plumen.verifySampleR8=true`）全部通过，全模块 Lint 0 错误。
- 可选桥验证（`-Plumen.meguviz=true :lumen-bridge-meguviz-android:testDebugUnitTest :lumen-bridge-meguviz-android:lintDebug`）全部通过。
- 第三方许可与合规校验（`python3 tools/check_third_party_notices.py`）、Python 工具回归测试（`env -i PATH=/usr/bin:/bin python3 -m unittest discover -s tools -p 'test_*.py'`）以及 `tools/audit_checkcast.py --fail-on-unexpected --require-method 'org.libpag.PAGFile.<init>(J)V'` 对 Debug 与 R8 Release APK（带 `mapping.txt`）的 DEX 审计均纳入 CI 门禁。
- 未包含：本机未接真机或本地模拟器执行 instrumented 用例，远端四档模拟器（API 27/31/33/34）冒烟与完整发布产物校验以推送后 GitHub Actions CI 为准。

## GitHub 发布门禁

正式标签的 GitHub 附件、四系统演示矩阵与 Maven Central 下载可用性以发布流水线生成的 `VERIFICATION_1.6.7.json` 和 `SHA256SUMS.txt` 为准。CI 门禁与 Demo 冒烟必须在该 tag 提交上全部通过后才会发布附件。
