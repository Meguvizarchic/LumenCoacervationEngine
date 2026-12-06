# 1.6.3 发布复核

## 版本范围

- 落地回弹的统一后端公开入口：`LumenRecoil` / `RecoilSession` / `RecoilPose`，`ReturnRecoilLanding` 增加 `gain`。四条既有收回链路（Activity 形变、图标面板、气泡、弹窗来源控件）改走同一入口。
- 全局调参 `LumenRecoilConfig`：`enabled` 总开关、`strength` 幅度倍率（0–2，与按控件面积换算的质量倍率相乘）、`durationScale` 时长倍率（0.25–4，与系统动画时长缩放相乘）。覆盖手风琴、弹窗与全屏页收回、长按排序的海拔动效；数值写入时夹回范围，`reset()` 恢复默认。
- 手风琴分节新增可选 `SectionExpansionController.recoil`；长按排序新增 `ReorderDepthMotion` 与 `LumenReorderCallback.motion`。
- 修复：回弹终止条件把文字轴当长度判断导致首帧即停；重排后退出改按新旧几何换算续跑；嵌套位移改为显式分层通道（分节行折叠先登记，回弹只叠这一层）；绝对平移动画按接管让位，不再把回弹残余焊进最终落点；按压交接只认目标本身；裁剪占用按登记视图归还；预测返回取消按当前姿态回浮、不追加落地冲量；外扩与浮移共用邻居/父级间隙预算，贴边时转为前侧压缩。
- 新增公开 API 按版本规则属于次版本，本次按用户明确指定保持 1.6.3，作为编号例外；既有公开入口未删除或改变语义，`GlowEngine`、`SkinId` 与持久化协议、契约版本 1、minSdk 27 保持兼容。可选桥 `lumen-bridge-meguviz-android` 默认不进构建，不随这个版本发布。

## 本地验证

以下记录基于本次发布提交的隔离构建。

- `./gradlew assembleDebug testDebugUnitTest :sample:testReleaseUnitTest lintDebug` 通过，Lint 0 错误。Debug 单测 1,231 项、Release 宿主测试 2 项，无失败、错误或跳过。新增的 `LumenRecoilConfigTest`、`ReturnRecoilPolicyTest` 的强度/间隙预算/分层通道契约断言、`ReturnRecoilIntegrationTest` 的禁用回弹用例均在门禁内。
- 真机 PMA110（Android 17 / API 37）：`ReturnRecoilIntegrationTest` 10 项、`MotionOwnershipRegressionTest` 5 项、`NestedAccordionDragTest` 4 项、`ReorderLifecycleRegressionTest` 2 项全部通过，共 21 项。覆盖：回弹开关关闭后来源完全不动、外部绝对平移动画让位只归还缩放、预测返回取消恢复四边与缩放、堆叠行不压进邻居、嵌套分节并行与打断、排序拾起/落下生命周期。
- 审计中发现一项与本轮无关的既有问题：`ExpandedAccordionHeaderTest.aTighterOuterClipStillConstrainsAnAlreadyPageCroppedCard` 在 API 37 大屏真机上必现失败（"An additional outer crop must not be discarded"）。用 `aa093a4` 的独立 worktree 构建并在同一台设备上复现，确认不是本轮引入；该用例在 CI 的 API 27/31/33/34 冒烟矩阵中历史通过。它约束的是宿主自定义外层裁剪下的长按拖动，与回弹后端独立，未纳入本次修复。
- 未包含：真机功耗与长期 GPU 内存占用；真机性能数据沿用本轮早前对回弹、手风琴与排序拖动的测量（掉帧率 <1%）。

## GitHub 发布门禁

正式标签的 GitHub 附件、四系统演示矩阵与 JitPack 下载可用性以发布流水线生成的 `VERIFICATION_1.6.3.json` 和 `SHA256SUMS.txt` 为准。CI 门禁与 Demo 冒烟必须在该 tag 提交上全部通过后才会发布附件。
