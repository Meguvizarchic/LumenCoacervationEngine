# 1.6.4 发布复核

## 版本范围

- 修订版本：提前施压由纯定位改为每帧最多推进一半进度（`PRESS_STEP_LIMIT`），被卡住的那一段在 `release()` 时按冲量补齐。慢帧把收起动画一步送到底时，入口不再在一帧内被压到峰值；落地深度与正常节奏一致。
- 正常 60/120Hz 的自然步进约 0.1–0.2，不触及上限，行为与 1.6.3 相同；预测返回来回拖动按对称上限平滑。
- 没有新增或改变公开 API；`GlowEngine`、`SkinId` 与持久化协议、契约版本 1、minSdk 27 保持兼容。
- 起因：1.6.3 的 tag 冒烟在 API 33 模拟器上偶发失败（`ReturnRecoilIntegrationTest.activityCloseSqueezesTheCenteredEntry…` 的"回弹必须从静止长出来"断言）。1.6.3 的 tag 与附件已按原样发布，修复以补丁版本发出，不改动 1.6.3。

## 本地验证

以下记录基于本次发布提交的隔离构建。

- `./gradlew assembleDebug testDebugUnitTest :sample:testReleaseUnitTest lintDebug` 通过，Lint 0 错误。契约测试同步更新：按压读取 `PRESS_STEP_LIMIT`、放手按 `plan.squeeze × PRESS_SHARE × missing` 补齐缺口、接手时按压进度记为走完。
- 新增设备用例 `aPressThatJumpsTheWholeWindowStillBuildsUpFromRest`：同一条落地分别用"一帧按到底"与"两步按压"驱动，断言两者都分帧长出（首个运动帧早于峰值帧），且一帧按压的峰值不浅于两步按压的 80%。该用例在 CI 的四系统冒烟矩阵中执行。
- 未包含：真机复测（执行时目标设备未连接）；1.6.3 记录过的 API 37 大屏裁剪用例差异仍未处理，与本次修复无关。

## GitHub 发布门禁

正式标签的 GitHub 附件、四系统演示矩阵与 JitPack 下载可用性以发布流水线生成的 `VERIFICATION_1.6.4.json` 和 `SHA256SUMS.txt` 为准。CI 门禁与 Demo 冒烟必须在该 tag 提交上全部通过后才会发布附件。
