// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.motion.reorder

import com.lumen.coacervation.engine.contract.MotionSource
import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.assertOrdered
import com.lumen.coacervation.engine.contract.before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 长按排序"海拔"动效的护栏（源码断言，与 SectionExpansionWiringTest 同款思路）。
 *
 * 拦的是会静默退化的写法：升起没有过冲（读不出"被拿起来"）、拾起状态在升起静止时就被丢掉
 * （松手时行放不下去）、落地不在落回原尺寸那一帧才触发（会在缩小的同时被压，像抽筋）、
 * 或者质量换算被绕过（大行小行一个手感）。
 */
class ReorderDepthMotionTest {

    private val motion = MotionSource.file("ReorderDepthMotion")

    @Test fun liftOvershootsAndSettlesThroughTheMassSpring() {
        assertTrue("升起必须走质量换算的弹簧，大行更沉",
            motion.contains("ReturnRecoilPolicy.springFor(view.width.toFloat(), view.height.toFloat(),") &&
                motion.contains("density, LIFT_SPRING)"))
        assertTrue("升起要带明显过冲：低阻尼弹簧",
            motion.contains("LumenSpringSpec.ofResponseBounce(.34f, .68f)"))
        assertTrue("透明度只做单调淡出，不跟着过冲",
            motion.contains("LumenSpringSpec.ofResponseBounce(.24f, .1f)"))
        assertTrue("缩放和透明度从当前值继续，反复拾起不跳档",
            motion.contains("scale.reset(view.scaleX)") &&
                motion.contains("fade.reset(view.alpha)"))
    }

    @Test fun theLiftStateSurvivesUntilTheRowIsActuallyDropped() {
        val frame = MotionSource.functions(motion, "doFrame").single()
        assertFalse("升起弹簧静止的帧不能收掉拾起状态：行还在手上",
            frame.contains("held = false"))
        assertTrue("收尾只发生在真正落下（已触底交棒）之后",
            frame.contains("if (handedOver) stop()"))
        val lift = MotionSource.functions(motion, "lift").first { it.contains("held = true") }
        assertTrue("拾起时握住这一行", lift.contains("held = true") && lift.contains("falling = false"))
        val drop = MotionSource.functions(motion, "drop").first { it.contains("held = false") }
        assertTrue("放下时才松开", drop.contains("held = false") && drop.contains("falling = true"))
        assertTrue("放下必须把目标收回 1 并继续跑帧",
            drop.contains("scaleTarget = 1f") && drop.contains("schedule()"))
        assertTrue("不认识的行也要兜底还原，不能留在抬起态",
            drop.contains("view.scaleX = 1f") && drop.contains("view.scaleY = 1f") &&
                drop.contains("view.alpha = 1f"))
    }

    @Test fun landingOnlyFiresOnceTheRowIsBackAtItsOwnSize() {
        val frame = MotionSource.functions(motion, "doFrame").single()
        assertTrue("落地必须在触底那一帧触发，不等缩放弹簧收敛：下落与压弹要连成一段",
            frame.contains("if (falling && !handedOver && scale.value <= scaleTarget) {"))
        frame.assertOrdered("land(view)", "if (!scaleRest || !fadeRest) {", "落地必须在触底那一帧触发，不等缩放弹簧收敛")
        assertTrue("触底后本循环不再写缩放，交给落地回弹",
            frame.contains("if (!handedOver) {") && frame.contains("handedOver = true"))
        val land = MotionSource.functions(motion, "land").single()
        assertTrue("落地幅度按行的面积加权",
            land.contains("ReturnRecoilPolicy.amplitudeGain(width, height, density)"))
        val drop = MotionSource.functions(motion, "drop").first { it.contains("held = false") }
        assertTrue("放下时重置交棒标志，确保这次下落会触底", drop.contains("handedOver = false"))
        assertTrue("落地走统一后端，不在排序回调里自写形变",
            land.contains("LumenRecoil.start(view, landing,") && land.contains("null)?.release()"))
        assertTrue("落地回弹通过宿主通知刷新采样原点，无宿主时走默认后端刷新，不再无条件遍历整行子 View",
            land.contains("LumenRecoil.start(view, landing, host, null)?.release()") &&
                !land.contains("ElasticReturnRecoil.invalidateSurfaces"))
        assertTrue("落地的边取行的下沿、上沿被拉下：与收回回弹同一套深度隐喻",
            land.contains("ReturnRecoilEdges(bottom = height), ReturnRecoilEdges(),") &&
                land.contains("titleTravelX = 0f, titleTravelY = height, hasTitle = true,"))
    }

    /** 形变只改 scale/alpha，不重录显示列表：不逐帧通知的话，玻璃采样停在旧原点、落地后才突然对齐。 */
    @Test fun everyDeformingFrameNotifiesTheHostSoSurfacesFollowTheRow() {
        val frame = MotionSource.functions(motion, "doFrame").single()
        assertTrue("写完缩放与透明度之后必须通知宿主",
            frame.after("view.alpha = fade.value.coerceIn(0f, 1f)").contains("notify?.invoke(view)"))
        frame.assertOrdered("view.alpha = alphaTarget.coerceIn(0f, 1f)", "notify?.invoke(view)", "系统关闭动画时直接落位的那一帧也要通知")
        assertTrue("拾起/下落弹簧与落地回弹共用同一个通知入口",
            motion.contains("public var onVisualMovement: ((View) -> Unit)? = null") &&
                motion.contains("lifter.notify = value"))
        // 一次性归位的三条路径（不认识的行、回收、动画被关）同样改变了几何，不能漏通知。
        val fallback = MotionSource.functions(motion, "drop").first { it.contains("notify?.invoke(view)") }
        fallback.assertOrdered("view.alpha = 1f", "notify?.invoke(view)", "没接管过的行兜底还原后也要通知")
        val cancel = MotionSource.functions(motion, "cancel").first { it.contains("LumenRecoil.cancel(view)") }
        cancel.assertOrdered("view.alpha = 1f", "notify?.invoke(view)", "回收还原后也要通知")
    }

    @Test fun cancellationRestoresScaleAlphaAndClearsAnyRecoil() {
        val cancel = MotionSource.functions(motion, "cancel")
            .first { it.contains("LumenRecoil.cancel(view)") }
        assertTrue(cancel.contains("view.scaleX = 1f") && cancel.contains("view.scaleY = 1f") &&
            cancel.contains("view.alpha = 1f"))
        assertTrue("回收时同时收掉落地回弹", cancel.contains("LumenRecoil.cancel(view)"))
        assertFalse("排序动效不能碰位移：跟手拖动归 ItemTouchHelper",
            Regex("\\.translation[XY]\\s*=(?!=)").containsMatchIn(motion))
    }

    @Test fun handoverResetsOvershotScaleBeforeLandingAndStopsNonOvershotConvergence() {
        val frame = MotionSource.code(MotionSource.functions(motion, "doFrame").single())
        frame.assertOrdered("view.scaleX = scaleTarget", "land(view)", "触底交棒给回弹前必须先复位目标缩放，防止过冲值写进 original.scale")
        frame.assertOrdered("scale.reset(scaleTarget)", "land(view)", "触底交棒给回弹前必须先复位弹簧状态")
        assertTrue("非过冲收敛（falling && !handedOver && scaleRest && fadeRest）必须补齐交棒并停帧",
            frame.contains("else if (falling && !handedOver && scaleRest && fadeRest)"))
        frame.assertOrdered(".coerceAtMost(.05f)", "val seconds = rawSeconds / durationScale", "帧间隔必须在除以 durationScale 前限幅，防止单帧卡顿放大物理步长")
    }
}
