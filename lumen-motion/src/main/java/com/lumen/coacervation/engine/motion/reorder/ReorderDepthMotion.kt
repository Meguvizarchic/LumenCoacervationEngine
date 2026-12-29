// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.motion.reorder

import android.view.Choreographer
import android.view.View
import com.lumen.coacervation.engine.interaction.ElasticSpringAxis
import com.lumen.coacervation.engine.motion.AnimatorDurationScale
import com.lumen.coacervation.engine.motion.LumenRecoil
import com.lumen.coacervation.engine.motion.LumenRecoilConfig
import com.lumen.coacervation.engine.motion.LumenSpringSpec
import com.lumen.coacervation.engine.motion.ReturnRecoilEdges
import com.lumen.coacervation.engine.motion.ReturnRecoilLanding
import com.lumen.coacervation.engine.motion.ReturnRecoilPolicy
import java.lang.ref.WeakReference

/**
 * 长按排序的"海拔"动效：拾起时整行升向观察者（低阻尼、带明显过冲），放下时落回原尺寸、
 * 触底压一下再弹回。
 *
 * 深度模型与收回回弹同源：列表是海拔 0 米的地面，被拖动的行升到地面之上；松手后它落回
 * 自己的格子，"落地"由 [LumenRecoil] 表达（整行被压一下再回弹）。弹簧的时长与落地的幅度
 * 都按行自身的面积换算质量——大行更沉、升落更慢、落地让位更深，小行更轻快。
 *
 * 与 `LumenReorderCallback` 的拾起/放下钩子配对使用：把 [lift] / [drop] 接到宿主自己的
 * `ReorderMotion` 实现里即可；不接的话回调保持它原有的放大与回位。
 *
 * 生命周期约定：[lift] 之后的状态要一直留到 [drop]——升起弹簧静止了不代表可以放下，
 * 行还在手上；[drop] 之后才清掉，并在落回原尺寸的那一刻触发落地。
 */
public class ReorderDepthMotion {

    private val lifter = Lifter()

    /**
     * 每一帧形变（缩放、透明度、落地回弹）之后回调；宿主应接引擎的 `notifySurfaceTransformChanged(view)`
     * （行自己被变换、下方内容没有滑动，避免把整窗切到稳定底图），否则带引擎表面的行只改 `scaleX/Y`、`translationX/Y`
     * 时不重录显示列表，玻璃采样会停在旧原点、落地后才突然对齐。
     */
    public var onVisualMovement: ((View) -> Unit)? = null
        set(value) {
            field = value
            lifter.notify = value
        }

    /**
     * 拾起：从当前尺寸升到 [targetScale]，透明度降到 [alpha]。
     * [targetScale] 由调用方按行尺寸封顶（复用 `LumenReorderCallback.liftScale`）。
     */
    public fun lift(view: View, targetScale: Float, alpha: Float = LIFT_ALPHA) {
        lifter.lift(view, targetScale, alpha)
    }

    /** 放下：落回 1，触底那一帧压一下再弹回。 */
    public fun drop(view: View) {
        lifter.drop(view)
    }

    /** 回收（行被复用或拖拽被取消）：停掉并立刻还原。 */
    public fun cancel(view: View) {
        lifter.cancel(view)
    }

    /** 停掉当前活动中的任意行并立刻还原，宿主无需另存被拖行的 View 引用。 */
    public fun cancel() {
        lifter.cancelActive()
    }

    /** 释放动效状态，等价于 [cancel]。幂等。 */
    public fun dispose() {
        cancel()
    }

    private class Lifter : Choreographer.FrameCallback {
        private var target: WeakReference<View>? = null
        var notify: ((View) -> Unit)? = null
        private val scale = ElasticSpringAxis(1f, 0f)
        private val fade = ElasticSpringAxis(1f, 0f)
        private var scaleTarget = 1f
        private var alphaTarget = 1f
        /** 是否还握着这一行：升起弹簧静止后仍然为 true，直到 [drop] 或 [cancel]。 */
        private var held = false
        private var falling = false
        /** 触底后缩放归落地回弹所有，本循环只剩透明度。 */
        private var handedOver = false
        private var scaleSpring: LumenSpringSpec = LIFT_SPRING
        private var fadeSpring: LumenSpringSpec = LIFT_FADE
        private var lastFrameNanos = 0L
        private var elapsedSeconds = 0f
        private var posted = false

        fun lift(view: View, targetScale: Float, alpha: Float) {
            if (!LumenRecoilConfig.enabled || LumenRecoilConfig.strength <= 0f) {
                if (target?.get() === view) cancel(view)
                return
            }
            val current = target?.get()
            if (current != null && current !== view) cancel(current)
            val density = view.resources.displayMetrics.density
            target = WeakReference(view)
            held = true
            falling = false
            handedOver = false
            elapsedSeconds = 0f
            scaleSpring = ReturnRecoilPolicy.springFor(view.width.toFloat(), view.height.toFloat(),
                density, LIFT_SPRING)
            fadeSpring = ReturnRecoilPolicy.springFor(view.width.toFloat(), view.height.toFloat(),
                density, LIFT_FADE)
            // 全局强度也作用于拾起的"海拔"：0.5 时半程，2 时更夸张；落地由 LumenRecoil 统一加权。
            val strength = LumenRecoilConfig.strength
            val targetScale = if (targetScale.isFinite()) targetScale else 1f
            val safeAlpha = if (alpha.isFinite()) alpha.coerceIn(0f, 1f) else LIFT_ALPHA
            scaleTarget = 1f + (targetScale - 1f) * strength
            alphaTarget = (1f - (1f - safeAlpha) * strength).coerceIn(0f, 1f)
            // 从当前值继续：同一行反复拾起不跳档。
            scale.reset(view.scaleX)
            fade.reset(view.alpha)
            schedule()
        }

        fun drop(view: View) {
            if (target?.get() !== view || !held) {
                // 没接管过这一行（例如行在拾起前就被复用）：兜底还原，别把它留在抬起态。
                view.scaleX = 1f
                view.scaleY = 1f
                view.alpha = 1f
                notify?.invoke(view)
                return
            }
            held = false
            falling = true
            handedOver = false
            elapsedSeconds = 0f
            scaleTarget = 1f
            alphaTarget = 1f
            scaleSpring = ReturnRecoilPolicy.springFor(view.width.toFloat(), view.height.toFloat(),
                view.resources.displayMetrics.density, DROP_SPRING)
            fadeSpring = scaleSpring
            schedule()
        }

        fun cancel(view: View) {
            if (target?.get() !== view) return
            stop()
            view.scaleX = 1f
            view.scaleY = 1f
            view.alpha = 1f
            LumenRecoil.cancel(view)
            notify?.invoke(view)
        }

        fun cancelActive() {
            val active = target?.get()
            if (active != null) cancel(active) else stop()
        }

        private fun schedule() {
            if (posted) return
            posted = true
            Choreographer.getInstance().postFrameCallback(this)
        }

        private fun stop() {
            posted = false
            Choreographer.getInstance().removeFrameCallback(this)
            target = null
            held = false
            falling = false
            lastFrameNanos = 0L
            elapsedSeconds = 0f
        }

        override fun doFrame(frameTimeNanos: Long) {
            posted = false
            val view = target?.get() ?: return
            if (!view.isAttachedToWindow) {
                stop()
                return
            }
            val last = lastFrameNanos
            lastFrameNanos = frameTimeNanos
            val durationScale = AnimatorDurationScale.current(view.context) * LumenRecoilConfig.durationScale
            if (!durationScale.isFinite() || durationScale <= 0f) {
                // 系统关闭动画时直接落位，不把无穷大的时间步喂给弹簧。
                if (!handedOver) {
                    view.scaleX = scaleTarget
                    view.scaleY = scaleTarget
                }
                view.alpha = alphaTarget.coerceIn(0f, 1f)
                notify?.invoke(view)
                stop()
                return
            }
            val rawSeconds = if (last == 0L) 1f / 120f
            else ((frameTimeNanos - last).coerceAtLeast(0L) / 1_000_000_000f).coerceAtMost(.05f)
            val seconds = rawSeconds / durationScale
            elapsedSeconds += seconds
            var scaleRest = scale.advanceAndAtRest(seconds, scaleTarget,
                scaleSpring.stiffness, scaleSpring.dampingRatio)
            var fadeRest = fade.advanceAndAtRest(seconds, alphaTarget,
                fadeSpring.stiffness, fadeSpring.dampingRatio)
            if (elapsedSeconds >= MAX_PHASE_SECONDS) {
                scale.reset(scaleTarget)
                fade.reset(alphaTarget)
                scaleRest = true
                fadeRest = true
            }
            if (!handedOver) {
                view.scaleX = scale.value
                view.scaleY = scale.value
            }
            view.alpha = fade.value.coerceIn(0f, 1f)
            notify?.invoke(view)
            if (falling && !handedOver && scale.value <= scaleTarget) {
                // 触底那一帧先把视图还原至目标尺寸，再把缩放交给落地回弹，避免过冲压缩被固化为 original.scale。
                handedOver = true
                falling = false
                view.scaleX = scaleTarget
                view.scaleY = scaleTarget
                scale.reset(scaleTarget)
                land(view)
            } else if (falling && !handedOver && scaleRest && fadeRest) {
                // 非过冲收敛（例如极小幅度松手）同样必须触发落地并收尾，不能滞留状态。
                handedOver = true
                falling = false
                view.scaleX = scaleTarget
                view.scaleY = scaleTarget
                scale.reset(scaleTarget)
                land(view)
            }
            if (!scaleRest || !fadeRest) {
                schedule()
                return
            }
            lastFrameNanos = 0L
            // 只有真正落下（已交棒给落地回弹）才收尾；升起弹簧静止时状态继续留着，
            // 行还在手上，drop 还要靠它找到这一行。
            if (handedOver) stop()
        }

        /** 落回原尺寸的那一帧才触底：整行被列表压一下再弹回，幅度按行质量加权。 */
        private fun land(view: View) {
            val width = view.width.toFloat()
            val height = view.height.toFloat()
            if (width <= 0f || height <= 0f) return
            val density = view.resources.displayMetrics.density
            val landing = ReturnRecoilLanding(
                ReturnRecoilEdges(bottom = height), ReturnRecoilEdges(),
                titleTravelX = 0f, titleTravelY = height, hasTitle = true,
                gain = ReturnRecoilPolicy.amplitudeGain(width, height, density))
            val host = notify
            // 宿主回调已负责逐帧刷新采样原点；host == null 时后端自动回退默认子树失效，不再无条件遍历子 View。
            LumenRecoil.start(view, landing, host, null)?.release()
        }

        private fun ElasticSpringAxis.advanceAndAtRest(
            seconds: Float, target: Float, stiffness: Float, dampingRatio: Float
        ): Boolean {
            advance(seconds, target, stiffness, dampingRatio)
            return atRest(target, RANGE_TOLERANCE)
        }
    }

    public companion object {
        /** 拾起时最多压低到的透明度。 */
        public const val LIFT_ALPHA: Float = .9f

        /** 升起：低阻尼，落定时明显过冲一下，读作"被拿起来"。 */
        public val LIFT_SPRING: LumenSpringSpec = LumenSpringSpec.ofResponseBounce(.34f, .68f)

        /** 透明度只做单调淡出，不跟着过冲。 */
        public val LIFT_FADE: LumenSpringSpec = LumenSpringSpec.ofResponseBounce(.24f, .1f)

        /** 落下：比升起更快、更收，落地紧接着由回弹接走。 */
        public val DROP_SPRING: LumenSpringSpec = LumenSpringSpec.ofResponseBounce(.2f, .5f)

        /** 尺寸/透明度的收敛阈值（比例）。 */
        private const val RANGE_TOLERANCE = .0005f

        /** 单阶段物理时间上限（秒），防止极端缩放参数下无限续帧。 */
        private const val MAX_PHASE_SECONDS = 4f
    }
}
