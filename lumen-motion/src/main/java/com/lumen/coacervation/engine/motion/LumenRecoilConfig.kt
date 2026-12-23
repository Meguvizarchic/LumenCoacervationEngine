// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.motion

/**
 * 落地回弹的全局调参：一个开关、一个强度、一个时长倍率。
 *
 * 作用范围是自 `1.6.2` 之后新增的全部"表面落到控件上"的弹动：收回链路（Activity 形变、
 * 锚定气泡、图标面板、弹窗来源控件）、手风琴展开/收起，以及长按排序的"海拔"动效
 * （[com.lumen.coacervation.engine.motion.reorder.ReorderDepthMotion]）。长按本身的弹性
 * 形变、页面翻动等其它动效不受影响。
 *
 * 三项都是进程级设置，建议在 `Application.onCreate` 里按宿主偏好写入一次：
 *
 * ```
 * LumenRecoilConfig.enabled = true
 * LumenRecoilConfig.strength = 1f      // 0 = 不形变，1 = 默认，2 = 加倍的深度
 * LumenRecoilConfig.durationScale = 1f // 0.5 = 快一倍，2 = 慢一倍
 * ```
 *
 * - [enabled] 只对之后新开始的回弹生效；已经在弹的会话会自然收尾，不会中途消失。
 * - [strength] 是幅度倍率，与按控件面积换算的质量倍率相乘；`0` 等于对新会话关闭回弹。
 *   已经在弹的会话保持开始时的强度。
 * - [durationScale] 是时长倍率，与系统的"动画程序时长缩放"相乘，可随时调整；
 *   正在弹的会话下一帧就会按新倍率推进。手势按下阶段的跟手进度不缩放。
 *
 * 所有回弹入口（[LumenRecoil] 与内部直接创建驱动的地方）都从这里取值，接入方不需要
 * 逐处传参，也不应该再自己乘一遍强度。
 */
public object LumenRecoilConfig {

    public const val MIN_STRENGTH: Float = 0f
    public const val MAX_STRENGTH: Float = 2f
    public const val MIN_DURATION_SCALE: Float = .25f
    public const val MAX_DURATION_SCALE: Float = 4f

    /** 总开关；默认开启。 */
    @JvmStatic
    @Volatile
    public var enabled: Boolean = true

    /** 幅度倍率：0 = 不形变，1 = 引擎默认，越大落地越深。超出范围会被夹回。 */
    @JvmStatic
    @Volatile
    public var strength: Float = 1f
        set(value) {
            field = if (value.isFinite()) value.coerceIn(MIN_STRENGTH, MAX_STRENGTH) else 1f
        }

    /** 时长倍率：1 = 引擎默认，越大越慢；和系统的动画时长缩放相乘。超出范围会被夹回。 */
    @JvmStatic
    @Volatile
    public var durationScale: Float = 1f
        set(value) {
            field = if (value.isFinite()) value.coerceIn(MIN_DURATION_SCALE, MAX_DURATION_SCALE) else 1f
        }

    /** 恢复到默认：开启、强度 1、时长 1。 */
    @JvmStatic
    public fun reset() {
        enabled = true
        strength = 1f
        durationScale = 1f
    }
}
