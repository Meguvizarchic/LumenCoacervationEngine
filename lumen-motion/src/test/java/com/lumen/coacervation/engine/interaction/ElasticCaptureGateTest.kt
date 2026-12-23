// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.interaction

import com.lumen.coacervation.engine.contract.MotionSource
import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.assertOrdered
import com.lumen.coacervation.engine.contract.before
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 长按拖动弹性手势的两条约定：
 * 1. 捕获门槛看**命中控件**的 pressed 状态——形变组可能是无点击语义的外层包裹
 *    （GitHub 图标的角标 FrameLayout），它永远不 pressed，拿它判会把长按拖动误杀；
 * 2. 普通装饰角标不独占手势：保持不可点击、不消费事件，不设置阻断命中的 `EXCLUDED_TAG`；
 *    需要整枚图标一起形变时由宿主提供共同包装/表面归属，见 docs/INTEGRATION_STANDARD.md §12.1。
 */
class ElasticCaptureGateTest {

    @Test fun captureGateChecksTheHitViewNotThePromotedGroup() {
        val controller = source(
            "src/main/java/com/Bilibili_Innocent_Lab/xposedmodule/ui/interaction/ElasticInteractionController.kt")
        assertTrue(controller.contains("val pressedView = highlightHost ?: target"))
        assertTrue(controller.contains("if (pressedView?.isPressed != true)"))
        assertFalse(controller.contains("if (target?.isPressed != true)"))
    }

    @Test fun hitViewIsAssignedAfterTheVisualTeardown() {
        val controller = source(
            "src/main/java/com/Bilibili_Innocent_Lab/xposedmodule/ui/interaction/ElasticInteractionController.kt")
        val begin = controller.after("private fun begin(event: MotionEvent)")
            .before("private fun activatePreparedPress()")
        // removeVisual 会把 highlightHost 清空；命中控件必须在它之后赋值。
        // 提前赋值时每次新按压 highlightHost 都是 null，捕获门槛退回到形变组
        // （GitHub 图标是外层 FrameLayout，永不 pressed），长按拖动被静默清掉。
        begin.assertOrdered("removeVisual(restore = true, releaseLease = true)", "highlightHost = view")
    }

    @Test fun crossChildRecaptureOnlyHandsOffTheChildVisualWithinTheExistingGroupLease() {
        val controller = MotionSource.file("ElasticInteractionController")
        val begin = MotionSource.functions(controller, "begin").single()
        val continuing = begin.after("if (continuing) {").before("} else {")
        assertTrue(continuing.contains("if (highlightHost !== view)"))
        continuing.assertOrdered("highlight?.forView(view)", "releaseHighlight()")
        assertTrue(continuing.contains("view.addOnAttachStateChangeListener(targetAttachListener)"))
        for (forbidden in listOf("removeVisual(", "leases.acquire(", "pressAxis.reset(",
            "handoffScaleX.reset(", "handoffScaleY.reset(", "recoilHandoff =", "overflowPortal =")) {
            assertFalse(forbidden, continuing.contains(forbidden))
        }
        val release = MotionSource.functions(controller, "releaseHighlight").single()
        assertTrue(release.contains("host?.removeOnAttachStateChangeListener(targetAttachListener)"))
        assertTrue(release.contains("host?.overlay?.remove(it)"))
        assertTrue(controller.contains("if (view === highlightHost) clear()"))
    }

    @Test fun recoilHandoffCapturesBothScalesAfterTuningWithoutWritingTheDownPose() {
        val controller = MotionSource.file("ElasticInteractionController")
        val begin = MotionSource.functions(controller, "begin").single()
        val capture = "recoilHandoff = previousOwner?.returnRecoil == true"
        begin.assertOrdered(capture, "previousOwner?.relinquish?.invoke()")
        begin.assertOrdered("ElasticViewTransforms.yieldDepth(group)", "val observed = ElasticViewTransforms.capture(group)")
        val handoff = begin.after("if (recoilHandoff) {").before("} else {")
        assertTrue(handoff.contains("pressAxis.reset()"))
        assertTrue(handoff.contains("recoilPose = observed"))
        val residuals = begin.after("if (recoilPose != null) {").before("if (!continuing) {")
        begin.assertOrdered("limit = ElasticDeformationTuning.travelLimit(", "if (recoilPose != null)")
        assertTrue(residuals.contains("ElasticMotionPolicy.scale(pressAxis.value, xAxis.value, yAxis.value, limit, scale)"))
        for (axis in listOf("X", "Y")) {
            val lower = axis.lowercase()
            assertTrue(residuals.contains("handoffScale$axis.reset(recoilPose.scale$axis / original.scale$axis -"))
            assertTrue(residuals.contains("ElasticDeformationTuning.scale(scale.$lower, deformation)"))
            assertTrue(begin.contains("${lower}Axis.reset(observed.translation$axis - owned.original.translation$axis)"))
        }
        val activate = MotionSource.functions(controller, "activatePreparedPress").single()
        for (body in listOf(begin, activate)) {
            assertFalse(body.contains("applyVisual()"))
            assertFalse(Regex("\\.(?:scale[XY]|translation[XY]|pivot[XY])\\s*=(?!=)").containsMatchIn(body))
        }
        assertTrue(activate.contains("scheduleFrame()"))
    }

    @Test fun returningGroupAndItsLocalRegrabKeepPriorityWithoutAcceptingForeignScale() {
        val controller = MotionSource.file("ElasticInteractionController")
        val resolve = MotionSource.functions(controller, "resolveMotionGroup").single()
        val returning = "if (candidate === view && leases.owner(candidate)?.returnRecoil == true) return candidate"
        val regrab = "if (recoilHandoff && candidate === target && leases.owner(candidate) === transformOwner) return candidate"
        for (priority in listOf(returning, regrab)) {
            resolve.assertOrdered(priority, "ElasticMotionGroupPolicy.promotionDepth(")
        }
        val hit = MotionSource.functions(controller, "hitTarget").single()
        assertTrue("后代的按压不能掐掉祖先还在弹的回弹：回弹目标只认自己那一层",
            hit.contains("if (leases.owner(view)?.returnRecoil == true) return childHit"))
        assertTrue(hit.contains("if (!ownGroup || resolveMotionGroup(childHit.view, resultPath) !== view)"))
        val stable = MotionSource.functions(controller, "stableTransformAtDown").single()
        assertTrue(stable.contains("view.scaleX == owned.writtenScaleX && view.scaleY == owned.writtenScaleY"))
    }

    @Test fun handoffResidualsParticipateInSchedulingAndTeardownStillYieldsForeignProperties() {
        val controller = MotionSource.file("ElasticInteractionController")
        val frame = MotionSource.functions(controller, "animateFrame").single()
        val rest = frame.after("val rest =").before("val expired =")
        val settle = frame.after("if (rest || expired) {").before("applyVisual()")
        val drag = MotionSource.functions(controller, "dragTo").single()
        val remove = MotionSource.functions(controller, "removeVisual").single()
        for (axis in listOf("X", "Y")) {
            assertTrue(frame.contains("handoffScale$axis.advance(seconds, 0f, springSpec.stiffness, springSpec.dampingRatio)"))
            assertTrue(rest.contains("handoffScale$axis.atRest(0f, .0003f)"))
            assertTrue(drag.contains("!handoffScale$axis.atRest(0f, .0003f)"))
            assertTrue(settle.contains("handoffScale$axis.reset()"))
            assertTrue(remove.contains("handoffScale$axis.reset()"))
            assertTrue(remove.contains("if (view.scale$axis == owned.writtenScale$axis) view.scale$axis = owned.original.scale$axis"))
            assertTrue(remove.contains("if (view.translation$axis == owned.written$axis) view.translation$axis = owned.original.translation$axis"))
        }
        assertTrue(remove.contains("recoilHandoff = false"))
        assertTrue(frame.contains("if (!rest && !expired) scheduleFrame()"))
        assertTrue(remove.contains("leases.owns(view, owned)"))
        assertTrue(MotionSource.functions(controller, "relinquish").single()
            .contains("removeVisual(restore = false, releaseLease = false)"))
        val geometry = MotionSource.functions(controller, "matches").single()
        assertTrue(geometry.contains("v.scaleX == (owned?.writtenScaleX ?: scaleX)"))
        assertTrue(geometry.contains("v.scaleY == (owned?.writtenScaleY ?: scaleY)"))
    }

    private fun source(relative: String): String =
        MotionSource.file(relative.substringAfterLast('/').removeSuffix(".kt"))
}
