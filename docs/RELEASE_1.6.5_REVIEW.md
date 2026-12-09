# 1.6.5 发布复核

## 版本范围

- 表面自身变换与逐帧通知：新增 `LumenActivityDelegate.notifySurfaceTransformChanged(changedView)`（`GlowEngine` 默认转发至 `notifyPositionChanged(changedView)`）、`LumenReorderCallback.onVisualMovement`、`ReorderDepthMotion.onVisualMovement`、`LumenSegmentScrubBar.onVisualMovement`，以及 `LumenNavigationBar` 棱镜帧触发 `onVisualMovement()`。通过刷新批次 `TRANSFORM` 标记区分「仅表面自身变换」与「底层内容滚动」，删除临时 300ms 活跃时间窗，使真实滚动恢复无条件抑制。
- 协作手势与分段滑块修复：修复协作几何印章可用性判断写反回归（`!v.isEnabled`）；收紧 `COOPERATIVE_TAG` 所有权并通过 `AncestorIntercept` 防止分段滑块长按拖动被纵向滚动抢走；收敛触点光晕可达空间共享 helper。
- 全仓库多维对抗审查与三波次加固：覆盖性能（局部会话/采样器/悬浮栏/可读性控制器/刷新率/阴影与棱镜着色器零逐帧分配与祖先链缓存）、可维护性与生命周期（API 31 节点透明度隔离、实时取样静止与失焦门控、弹窗编排拆分与清理、API 29 系统手势边距独立封装、Compose 非抛异常 `tryBindTarget` 与取消回弹）、控件效果统一性（Fluent/Mica/Prism/滑块/底栏/分段条/磁贴与动画时长倍率对齐）及契约测试加固。
- 新增公开 API 按 `VERSIONING.md` 属于次版本，本次按用户明确指定使用 `1.6.5` 作为编号例外；既有公开入口未删除或改变语义，契约版本仍为 `1`，`SkinId` 与持久化协议、`minSdk 27` 保持兼容。可选桥 `lumen-bridge-meguviz-android` 默认不进常规构建。

## 本地验证

以下记录基于 `1.6.5` 最终候选提交的隔离构建：

- 全量门禁（`assembleDebug testDebugUnitTest :sample:testReleaseUnitTest lintDebug`）、设备包编译（`:sample:assembleRelease :sample:assembleReleaseAndroidTest`）与 Python 工具单测全部通过，Lint 0 错误。
- DEX `check-cast` / 高版本类型引用审计（`tools/audit_checkcast.py` 对照 `android-37.2/data/api-versions.xml`）0 非 `ApiNN` 类泄漏。
- 未包含：本轮最终补丁未重新做真机复测，以远端四档模拟器全套冒烟为准。

## 远端设备回归与修复记录

- 首轮推送后远端 CI 通过，四档模拟器冒烟（API 27/31/33/34）暴露 4 类共 6 项确定性回归：
  1. `ElasticInteractionController.hitTarget` 误将 `LumenSlidingSelection` 加入自动排除，导致 `HeldRowOverflowPortalTest` 两条选中框外溢传送门用例失败；已移除 `LumenSlidingSelection` 排除并保留 `LumenSlider` / `LumenNavigationBar` / `LumenSegmentScrubBar` / `LumenMorphTile`。
  2. `LumenElasticModifier` 在 `DOWN` 检查 `!change.isConsumed`，但 Compose 内层 `clickable` 会在 Main pass 先消费 `DOWN`，导致 `NativeComposeIntegrationTest.heldHorizontalDragMovesMaterialAndContentAndReleasesWithoutClicking` 捕获失效；已恢复 `DOWN` 无条件 `begin(change)`，继续由 `MOVE` 与 `Final` pass 裁决拖动让位。
  3. `LiquidActivityRenderer.onActivityStarted()` 将 `performanceController.start()` 挪进需要 `boundRoot != null` 的分支，导致未绑定根视图时未同步初始热预算与停用计数（`LiquidPerformanceLifecycleRegressionTest` 2 项失败）；已在 `onActivityStarted()` 恢复无根视图时的热监控启停同步，同时保持静态宿主/永久挂起/实时取样门控不变。
  4. `LumenSurfaceLegibilityController` 将 `entries` 字段由 `Map` 改为 `ArrayList` 且以 `hasWindowFocus()` 门控同步帧调用，导致 `SurfaceLegibilityViewportTest` 反射读取失败；已恢复 `WeakHashMap<View, Entry>` 并配平行 `orderedEntries` 保持逐帧零分配，门控改为 `windowVisibility != View.VISIBLE`。
- 修复后推送主分支，待远端 CI 与四档模拟器冒烟全部绿灯后方打不可变 `1.6.5` 标签。

## 已知未处理

- 采样器在条目临时失效（未 attach、不可见、几何为 0、矩阵失败、采样尺寸变化）时会清掉已发布纹理，下一帧画静态磨砂回退色，仍可能造成一帧闪烁。改它要动采样核心且只能靠真机与远端设备验证，本轮未动。

## GitHub 发布门禁

正式标签的 GitHub 附件、四系统演示矩阵与 JitPack 下载可用性以发布流水线生成的 `VERIFICATION_1.6.5.json` 和 `SHA256SUMS.txt` 为准。CI 门禁与 Demo 冒烟必须在该 tag 提交上全部通过后才会发布附件。
