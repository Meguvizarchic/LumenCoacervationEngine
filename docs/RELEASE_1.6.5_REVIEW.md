# 1.6.5 发布复核

## 版本范围

- 排序拖动逐帧通知引擎刷新采样原点：被拖行的位移由 `ItemTouchHelper` 逐帧写 `translationX/Y`、`ReorderDepthMotion` 逐帧写 `scaleX/Y` 与透明度，都只改 RenderNode、不重录显示列表；玻璃表面只在 `draw` 时登记几何，采样原点因此停在旧位置，放手后那次布局才一次性对齐，条目背景与光影会跳一下。`LumenReorderCallback` 新增可选 `onVisualMovement`（拾起到松手由"还在手上"驱动，松手后由时间窗兜住回位与还原动画，`clearView` 不来也一定会停），`ReorderDepthMotion` 新增同名属性（拾起/下落弹簧、落地回弹与三条一次性归位路径都走同一入口）。
- 新增 `LumenActivityDelegate.notifySurfaceTransformChanged(changedView)`（`GlowEngine` 同名方法默认转发到 `notifyPositionChanged(changedView)`）：用于"只是这个表面自己被变换、下面的内容没有滑动"的场景。引擎照常按新原点重录，但不因此把整窗切到稳定底图并降级着色——否则顶/底栏的玻璃会在一次行拖动里整组换源闪一下。行拖动期间 `RecyclerView` 的自动滚动与窗口滚动监听原本会绕过门控直接整窗抑制，现在由"表面变换活跃窗口"（每次通知续期 300ms）一并豁免；真实滚动照常抑制。
- 修复回归：协作模式重写 `GeometryStamp.matches` 时把可用性判断写反成 `v.isEnabled`，任何可用控件的每一次长按都被判成已变化，长按拖拽捕获整体失效。
- 新增公开 API 按 `VERSIONING.md` 属于次版本，本次按用户明确指定使用 1.6.5，作为编号例外；既有公开入口未删除或改变语义，契约版本仍为 1，`SkinId` 与持久化协议、minSdk 27 保持兼容。

## 本地验证

以下记录基于本次发布提交的隔离构建。

- 门禁（`assembleDebug testDebugUnitTest :sample:testReleaseUnitTest lintDebug`）通过，Lint 0 错误；设备测试包编译（`:sample:assembleRelease :sample:assembleReleaseAndroidTest`）通过。
- 改动源码时同步更新了引用它的契约断言：`PositionRefreshTest` 的精确签名切片、`LiquidRefreshBatchTest` 的批次标志与抑制门控、`LumenReorderCallbackTest` 与 `ReorderDepthMotionTest` 的逐帧通知与停止口、`ElasticCooperativeContractTest` 的可用性判断。
- 两轮独立评审：第一步评审要求回归修复与排序改动拆成独立提交、逐帧循环要有可靠停止口；第二步评审指出自动滚动与窗口滚动会绕过门控、窗口未知时回落方向反了，两条都已修并补了能拦住它们的契约测试。
- 未包含：真机复测未做。

## 远端设备回归

- CI 通过。
- 上一轮冒烟：API 27 通过；API 31 / 33 / 34 各有 1 个用例失败——`InlineSliderScrubTest.draggingTheThumbScrubsTheInlinePagerAndCommitsTheNearestSegment`，断言"页面必须跟随滑块、不能在放手时才跳"读到 0.0。
- 原因是用例的帧采样器抢跑：它在 `ACTION_DOWN` 之后立刻允许收尾，而那一帧滑块还没动、静止谓词已为真，采样随即停止，拖动过程中的页面峰值一个都采不到。产品侧行为是对的——同文件的跨两段用例断言页面最终落在第 2 页并通过，而 `endScrub` 用的是 `position.roundToInt()`。已改为手势注入期间只采样、不收尾；本次推送的冒烟结果决定是否具备打 tag 的条件。

## 已知未处理

- 采样器在条目临时失效（未 attach、不可见、几何为 0、矩阵失败、采样尺寸变化）时会清掉已发布纹理，下一帧画静态磨砂回退色，仍可能造成一帧闪烁。改它要动采样核心且只能靠远端设备验证，本轮未动。

## GitHub 发布门禁

正式标签的 GitHub 附件、四系统演示矩阵与 JitPack 下载可用性以发布流水线生成的 `VERIFICATION_1.6.5.json` 和 `SHA256SUMS.txt` 为准。CI 门禁与 Demo 冒烟必须在该 tag 提交上全部通过后才会发布附件。
