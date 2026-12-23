// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.motion

import android.view.View
import com.lumen.coacervation.engine.interaction.ElasticReturnRecoil
import com.lumen.coacervation.engine.interaction.ReturnRecoilState

/**
 * 落地回弹的统一后端。
 *
 * 任何"有表面落到自己身上"的控件都可以选择性接入：把到达的行程与速度描述成
 * [ReturnRecoilLanding]，交给 [start]；控件被压下去多少、往哪边压、弹回来多快，
 * 全部由同一套策略按控件自身的大小（质量）换算，接入方不需要自己调曲线。
 *
 * 现有的四条收回链路（Activity 形变、气泡面板、图标面板、弹窗来源控件）与手风琴分节
 * 共用这同一个驱动；区别只在各自怎么描述"落下来的是哪条边、走了多远、多快"。
 * 开关、强度与时长由 [LumenRecoilConfig] 统一调参，接入方不需要逐处传参。
 *
 * 用法：
 * ```
 * val session = LumenRecoil.start(view, landing) { lumen.notifyPositionChanged(it) }
 * session?.press(progress)   // 表面还在路上：可来回拖动的连续形变
 * session?.release()         // 表面落定：交给弹簧回弹
 * ```
 * 不接就完全不影响既有行为：没有 [start] 就没有任何形变。
 */
public object LumenRecoil {

    /**
     * @param onPositionChanged 形变每一帧的回调；位移表面需要它刷新采样原点。为空时只重绘。
     * @param from 另一个控件此刻的姿态；按本控件几何换算后作为起点，交接处不跳。
     * @return null 表示当前不可用（未附加、系统动画被关闭、[LumenRecoilConfig.enabled] 关闭、
     * 强度为 0，或该控件正被别的弹性变换占用）。
     */
    public fun start(
        view: View,
        landing: ReturnRecoilLanding,
        onPositionChanged: ((View) -> Unit)? = null,
        from: RecoilPose? = null
    ): RecoilSession? = ElasticReturnRecoil.start(view, landing, ReturnRecoilPolicy.LANDING_SPRING,
        onPositionChanged ?: ElasticReturnRecoil::invalidateSurfaces,
        from?.let { ElasticReturnRecoil.seedOf(it, view) })

    /**
     * 接手另一段正在弹的回弹：姿态与动量一起换到 [view] 上继续，弹簧不会再补一次冲量。
     * 控件几何变了（重排、收起后变矮）时用它换驱动，形变和速度都不跳。
     */
    public fun resume(
        view: View,
        from: RecoilSession,
        onPositionChanged: ((View) -> Unit)? = null
    ): RecoilSession? = ElasticReturnRecoil.resume(view, from, ReturnRecoilPolicy.LANDING_SPRING,
        onPositionChanged ?: ElasticReturnRecoil::invalidateSurfaces)

    /** 立刻收掉该控件上正在进行的回弹并还原形变。 */
    public fun cancel(view: View) {
        ElasticReturnRecoil.cancel(view)
    }
}

/**
 * 一次落地姿态的可转移描述：挤压按源控件尺寸归一、浮移是像素、速度是"每秒的挤压比例"。
 * 交接时按目标几何换算——压缩比例与浮移/速度都换算成同一套屏幕映射，控件几何变了也不跳。
 */
public class RecoilPose(
    public val squeezeLeft: Float,
    public val squeezeTop: Float,
    public val squeezeRight: Float,
    public val squeezeBottom: Float,
    public val driftX: Float,
    public val driftY: Float,
    public val velocityLeft: Float,
    public val velocityTop: Float,
    public val velocityRight: Float,
    public val velocityBottom: Float,
    public val velocityDriftX: Float,
    public val velocityDriftY: Float,
    public val sourceWidth: Float,
    public val sourceHeight: Float
)

/** 一次落地的会话：先按进度压住，落定后放手交给弹簧。 */
public interface RecoilSession {

    /**
     * 把控件的形变定位到落地的 [progress]（0 = 表面刚起步，1 = 已经落到控件上）。
     * 可来回拖动，预测式手势与收起动画因此共用同一条曲线。
     */
    public fun press(progress: Float)

    /** 落定：把当前姿态与速度交给弹簧，回弹接续同一条曲线。 */
    public fun release()

    /** 放弃还在路上的动量，控件自己飘回静止位。 */
    public fun calm()

    /** 立刻还原并结束。 */
    public fun cancel()

    /** 让 [container] 里的每块文字各自走一条压下曲线（比外框稍晚、稍软）。 */
    public fun pressTextsIn(container: View)

    /** 让 [view] 跟随本控件的同一个仿射变换（飞行中的标题等）。 */
    public fun follow(view: View)

    /** 当前姿态，按控件自身尺寸归一；可交给另一个几何不同的控件接续。 */
    public fun pose(): RecoilPose
}
