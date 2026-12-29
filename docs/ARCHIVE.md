# 历史快照与归档索引

> 本页收录 `docs/` 下全部 **32 篇历史快照**（22 篇版本发布审阅 + 10 篇阶段性规划/审查/调研记录）。
> 这些文档保留各自版本或调研当天的原貌、不再改写，并**保留原路径不动**以保证 `tools/release_assets.py`、`CHANGELOG.md`、规范交叉引用及历史链接零断链。
> 当前版本接入与开发请统一查阅 [现行文档索引](README.md)。

## 1. 版本发布审阅（`RELEASE_x.y.z_REVIEW.md`，不可变快照）

发布流水线 `tools/release_assets.py` 按 `docs/RELEASE_<tag>_REVIEW.md` 硬引用并核对与对应 tag 逐字节一致，随 GitHub Release 附为 `REVIEW_x.y.z.md`，发布后不得修改或移动。

| 文档 | 版本与快照对象 |
|---|---|
| [RELEASE_1.6.7_REVIEW.md](RELEASE_1.6.7_REVIEW.md) | 采样矩阵内联、融合渲染管线、120Hz Binder IPC/MemoryBudget 修正、静态工厂与工具链/文档升级 |
| [RELEASE_1.6.6_REVIEW.md](RELEASE_1.6.6_REVIEW.md) | 实时截屏三缓冲轮转竞态与 `LiquidStretchViewport` 重挂子孙 relayout 修复 |
| [RELEASE_1.6.5_REVIEW.md](RELEASE_1.6.5_REVIEW.md) | 表面自身变换逐帧通知、协作手势修复、全仓对抗审查加固与四档冒烟回归修复 |
| [RELEASE_1.6.4_REVIEW.md](RELEASE_1.6.4_REVIEW.md) | 按压每帧推进上限与缺口冲量补齐 |
| [RELEASE_1.6.3_REVIEW.md](RELEASE_1.6.3_REVIEW.md) | 落地回弹统一后端 `LumenRecoil` 与全局调参、排序海拔、手风琴回弹与空间预算 |
| [RELEASE_1.6.2_REVIEW.md](RELEASE_1.6.2_REVIEW.md) | 局部会话 `forActivity`/`ensure`、进程内共享着色程序、自动内存压力释放与 `minCompileSdk 37` 修正 |
| [RELEASE_1.6.1_REVIEW.md](RELEASE_1.6.1_REVIEW.md) | 演示沙盒启动方式修复（库模块源码与 1.6.0 一致） |
| [RELEASE_1.5.6_REVIEW.md](RELEASE_1.5.6_REVIEW.md) | 材质浓度无极调节与实时档功耗/玻璃区域判定优化 |
| [RELEASE_1.5.5_REVIEW.md](RELEASE_1.5.5_REVIEW.md) | 通用滑块 `LumenSlider` 与多级手风琴首级标题形变修复 |
| [RELEASE_1.5.4_REVIEW.md](RELEASE_1.5.4_REVIEW.md) | 配置缓存、静止刷新率归还与按窗口位移通知复核 |
| [RELEASE_1.5.3_REVIEW.md](RELEASE_1.5.3_REVIEW.md) | 可滚动输入框描边、手风琴四向形变与静止当前页局部外溢 |
| [RELEASE_1.5.2_REVIEW.md](RELEASE_1.5.2_REVIEW.md) | 屏幕圆角、自定义皮肤动画交接、异步 Mica 预处理与源码契约索引 |
| [RELEASE_1.5.1_REVIEW.md](RELEASE_1.5.1_REVIEW.md) | 顶层回弹视口与横向分页器手势归属修复 |
| [RELEASE_1.5.0_REVIEW.md](RELEASE_1.5.0_REVIEW.md) | Prism 棱镜玻璃、底栏液态选中框、控件软阴影、长按弹簧规格与液态形变磁贴 |
| [RELEASE_1.4.6_REVIEW.md](RELEASE_1.4.6_REVIEW.md) | 小视口来源 `LumenViewportContentSource`、共享录制 `LumenDrawableScene` 与亚克力底图保色 |
| [RELEASE_1.4.5_REVIEW.md](RELEASE_1.4.5_REVIEW.md) | 可选 Mica / Mica Alt 云母背景、GPU 淡化修正与构建门禁优化 |
| [RELEASE_1.4.4_REVIEW.md](RELEASE_1.4.4_REVIEW.md) | 滚动容器采样偏移、文字溢出弹性资格、API 31 模糊刷新与文档整理 |
| [RELEASE_1.4.3_REVIEW.md](RELEASE_1.4.3_REVIEW.md) | Fluent 亚克力与层级控件 `LumenFluentControl` |
| [RELEASE_1.4.2_REVIEW.md](RELEASE_1.4.2_REVIEW.md) | 性能/生命周期/动效一致性修复与横向滚动停止适配器 |
| [RELEASE_1.2.2_REVIEW.md](RELEASE_1.2.2_REVIEW.md) | 滚动采样几何缓存与实际滚动同步通知入口 |
| [RELEASE_1.2.1_REVIEW.md](RELEASE_1.2.1_REVIEW.md) | 传感器光源、`lumen-effects` 与 `lumen-assets*` 扩展模块 |
| [RELEASE_1.2.0_REVIEW.md](RELEASE_1.2.0_REVIEW.md) | 局部视效增强 `LumenSurfaceEnhancements` 最终发布审阅 |

## 2. 阶段性规划、审查与调研快照

| 文档 | 快照对象 | 当前状态 / 对应现行文档 |
|---|---|---|
| [PORTABILITY_AUDIT.md](PORTABILITY_AUDIT.md) | 1.0.0 从来源工程抽离时的可移植性审查与 `lumen-motion` 迁移记录 | 已落为独立引擎（被 `INTEGRATION_STANDARD.md` §3.1 与 `tools/migrate_tests_from_module.py` 引用） |
| [DEPENDENCY_REFRESH_2026_10_11.md](DEPENDENCY_REFRESH_2026_10_11.md) | 2026-10-11 依赖稳定版核验（含 Rive 11.14.0 minSdk 27 ELF TLS 实证） | 历史核验记录（被 `INTEGRATION_STANDARD.md` §16.1 引用；最新工具链见 `gradle/libs.versions.toml`） |
| [VISUAL_ENHANCEMENT_PLAN.md](VISUAL_ENHANCEMENT_PLAN.md) | 1.2.0 局部视效增强执行记录 | 已被 [VISUAL_EFFECTS.md](VISUAL_EFFECTS.md) 与 [RELEASE_1.2.0_REVIEW.md](RELEASE_1.2.0_REVIEW.md) 取代 |
| [VISUAL_EFFECTS_REVIEW.md](VISUAL_EFFECTS_REVIEW.md) | 1.2.0 本地候选阶段 Review 与证据 | 已被 [RELEASE_1.2.0_REVIEW.md](RELEASE_1.2.0_REVIEW.md) 取代 |
| [P2_ENHANCEMENT_PLAN.md](P2_ENHANCEMENT_PLAN.md) | 1.2.1 传感器、效果与资产执行计划 | 已被 [P2_EFFECTS_AND_ASSETS.md](P2_EFFECTS_AND_ASSETS.md) 与 [RELEASE_1.2.1_REVIEW.md](RELEASE_1.2.1_REVIEW.md) 取代 |
| [P2_REVIEW.md](P2_REVIEW.md) | 1.2.1 传感器、效果与资产验证记录 | 历史取证记录（被 [P2_EFFECTS_AND_ASSETS.md](P2_EFFECTS_AND_ASSETS.md) 引用） |
| [ELASTIC_CLIP_FIX_REVIEW.md](ELASTIC_CLIP_FIX_REVIEW.md) | 1.2.4 之后的长按形变裁剪修复复核 | 历史取证记录（被 `CHANGELOG.md` 引用） |
| [MICA_BUILD_REVIEW_2026_10_15.md](MICA_BUILD_REVIEW_2026_10_15.md) | 1.4.5 前夕云母审阅修复与构建基准 | 已被 [MICA_MATERIAL.md](MICA_MATERIAL.md) 与 [BUILD_WORKFLOW.md](BUILD_WORKFLOW.md) 吸收 |
| [ASYNC_PREPARATION_REVIEW_2026_10_23.md](ASYNC_PREPARATION_REVIEW_2026_10_23.md) | 1.5.2 前夕异步 Mica 预处理与契约索引审阅 | 已被 [MICA_MATERIAL.md](MICA_MATERIAL.md) §3.1 与 [RELEASE_1.5.2_REVIEW.md](RELEASE_1.5.2_REVIEW.md) 吸收 |
| [PERFORMANCE_RESEARCH_2026_11_07.md](PERFORMANCE_RESEARCH_2026_11_07.md) | 2026-11-07 渲染性能调研（原始基准见 `docs/perf/2026-11-08-direct-program-sharing.txt`） | 前 4 项核心缺口已陆续落地至 1.6.2 与当前 `main`（共享 `DirectSurfaceProgramApi33`、`LumenEngine.prewarmShaders()`、`BlurCapabilityProbeApi31`、API 32+ DisplayList 复用） |
