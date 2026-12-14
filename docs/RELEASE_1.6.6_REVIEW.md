# 1.6.6 发布复核

## 版本范围

- 实时截屏三缓冲轮转竞态修复（`lumen-engine`）：
  - **根因**：`LiquidActivityRenderer.requestRealtimeCapture()` 此前按 `realtimeCaptureNextIndex.mod(captureSources.size)` 盲选槽位并在发起时无条件自增，而在请求被作废（反复开闭弹窗或透明二级 Activity 引发窗口失焦调用 `pauseRealtimeOnFocusLoss()` → `captureRequests.invalidate()`，或探测被打断）、探测恢复失败及 `PixelCopy` 失败路径上均未回退游标。连续两次非绑定作废/失败后，游标绕回到当前正绑定给后端（或上一帧仍被 GPU/RenderThread 引用）的 `LiquidBackdropSource`，`PixelCopy` 与后台 `Lumen-LiquidCapture` 线程的 `LiquidFeedbackSuppressor.sanitizeRealtimeCapture()` 就地覆写正在被 `RenderThread` 采样的 `Bitmap`，在落地回弹等高频重绘期间触发并发撕裂（上半干净、下半未抑制导致水平硬截断、控件背景双层叠深与回弹文字重影），随后下一次截屏因 CPU 内存 `sameAs` 判同进入静止门控，把损坏的 GPU 纹理锁死在屏幕上。
  - **修复**：
    1. 在 `LiquidRealtimeCapturePolicy` 新增纯策略 `selectWritableBufferIndex(bufferCount, preferredIndex, boundIndex, backendBoundIndex, previousBoundIndex)`：优先避开当前绑定槽、后端持有槽与上一帧实时槽（守住两帧安全间距）；退化缓冲数下至少绝不覆写当前绑定槽/后端持有槽，无安全槽位时返回 `-1`。
    2. 在 `LiquidActivityRenderer` 新增 `previousRealtimeBackdropSource` 追踪上一帧绑定给后端（以及切回稳定底图前刚撤下）的实时缓冲，并在 `releaseIdleCaptureBuffers()` / `releaseRealtimeCaptureSources()` 中清空；`requestRealtimeCapture()` 改经 `selectWritableCaptureIndex()` 选槽，且仅在拿到单飞票据后推进游标；无安全槽位时延后重试绝不覆写；所有非绑定完成路径（过期作废、探测恢复失败、相同跳过、截屏失败）统一经 `rewindUnusedCaptureIndex()` 回退未绑定槽位游标。
    3. 补齐 `LiquidRealtimeCapturePolicyTest` 三缓冲选槽单测、`LiquidTripleBufferSafetyContractTest` 源码契约测试，以及 `LiquidPerformanceLifecycleRegressionTest.driftedCursorAndInvalidationsNeverSelectBoundOrPreviousRealtimeBuffer` 设备生命周期回归用例。
- 滚动回弹视口重挂子孙布局状态修复（`lumen-engine`）：
  - **根因**：`LiquidStretchViewport.installAround()` 将已布局过的 `scrollTarget` 经 `removeViewAt()` 拆下再套壳 `addView()` 挂回时，Android 沿子树递归清掉 `PFLAG3_IS_LAID_OUT`；后续遍历因 `MeasureSpec` 与 frame 未变被 `ViewGroup` 缓存跳过，深层子孙卡在 `isLaidOut == false`，导致 `SectionExpansionController` 首次点击退化为无动画直达。
  - **修复**：在 `LiquidStretchViewport.installAround()` 成功挂回及异常回滚重挂后新增 `forceLayoutVisibleSubtree(scrollTarget)` 递归标记非 `View.GONE` 子孙 `forceLayout()` 并 `requestLayout()`，同时在 `LiquidStretchOverscrollPolicyTest` 补齐源码契约护栏（远端 CI `49295940856` 全绿）。
- 兼容性：本版本为标准修订版本（`1.6.6`），未新增、删除或改变任何公开 API，契约版本仍为 `1`，`SkinId` 与持久化协议、`minSdk 27`、`compileSdk 37` 均保持兼容。

## 本地验证

以下记录基于 `1.6.6` 当前工作树：

- 全量构建门禁（`gate`：`assembleDebug testDebugUnitTest :sample:testReleaseUnitTest lintDebug`，`run_id=20261213T170143-b5d66085bb`）全部通过，全模块 Lint 0 错误。
- 设备测试包编译（`device-apk`：`:sample:assembleRelease :sample:assembleReleaseAndroidTest`，`run_id=20261213T170631-9d411d8323`）全部通过。
- Python 工具回归测试（`python -m unittest discover -s tools -p "test_*.py"`）：77 项通过（2 项跳过），0 失败。
- DEX `check-cast` / 高版本类型引用审计（`tools/audit_checkcast.py` 对照 `android-37.2/data/api-versions.xml` 与 `build-tools/37.0.0/dexdump.exe`，`minSdk=27`）：致命形态与高版本类型引用 0 非 `*ApiNN` 泄漏。
- 未包含：本机未接真机或本地模拟器执行 instrumented 用例，远端四档模拟器冒烟以推送后 CI 为准。

## GitHub 发布门禁

正式标签的 GitHub 附件、四系统演示矩阵与 JitPack / Maven Central 下载可用性以发布流水线生成的 `VERIFICATION_1.6.6.json` 和 `SHA256SUMS.txt` 为准。CI 门禁与 Demo 冒烟必须在该 tag 提交上全部通过后才会发布附件。
