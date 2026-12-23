// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.interaction

import com.lumen.coacervation.engine.contract.MotionSource
import com.lumen.coacervation.engine.contract.assertOrdered
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 手势仲裁、物理回弹时间域与门户边界的源码与行为回归护栏。
 */
class GesturePhysicsHardeningContractTest {

    private fun assertBefore(body: String, first: String, second: String) {
        body.assertOrdered(first, second)
    }

    @Test fun elasticControllerDeduplicatesClipReliefAndRestoresInReverseOrder() {
        val controller = MotionSource.code(MotionSource.file("ElasticInteractionController"))
        val relieve = MotionSource.functions(controller, "relieveAncestorClipping").single()
        val restore = MotionSource.functions(controller, "restoreAncestorClipping").single()
        assertTrue(relieve.contains("clipReliefs[index].view === group") && relieve.contains("if (!alreadyRelieved)"))
        assertTrue(restore.contains("for (index in clipReliefs.lastIndex downTo 0)"))
    }

    @Test fun elasticControllerTracksClampedDeltaDurationScaleAndNativeControls() {
        val controller = MotionSource.code(MotionSource.file("ElasticInteractionController"))
        val apply = MotionSource.functions(controller, "applyVisual").single()
        assertTrue(apply.contains("(tx - original.translationX) - grabbedAppliedX"))
        assertTrue(apply.contains("(ty - original.translationY) - grabbedAppliedY"))
        assertTrue(apply.contains("overflowPortal?.invalidateIfOverflowing()"))
        assertBefore(apply, "if (moved) {", "overflowPortal?.invalidateIfOverflowing()")

        val frame = MotionSource.functions(controller, "animateFrame").single()
        assertTrue(frame.contains("val durationScale = AnimatorDurationScale.current(root.context)"))
        assertTrue(frame.contains("rawSeconds.coerceAtMost(.05f) / durationScale.coerceAtLeast(.01f)"))
        assertTrue(frame.contains("MotionTimeDomain.wallDurationMs(settleDeadlineMillis, durationScale)"))

        val hit = MotionSource.functions(controller, "hitTarget").single()
        for (control in listOf("LumenSlider", "LumenNavigationBar", "LumenSegmentScrubBar", "LumenMorphTile")) {
            assertTrue("missing auto-exclusion for $control", hit.contains("view is $control"))
        }
        assertFalse("LumenSlidingSelection options must remain eligible for elastic drag/portal",
            hit.contains("view is LumenSlidingSelection"))
    }

    @Test fun overflowPortalShortCircuitsContainedClipBeforeValidGeometryCheck() {
        val portal = MotionSource.code(MotionSource.file("ElasticOverflowPortal"))
        val draw = MotionSource.functions(portal, "draw").single()
        assertBefore(draw, "if (isContainedInNativeClip()) {", "if (!geometryValid())")
        val invalidate = MotionSource.functions(portal, "invalidateIfOverflowing").single()
        assertTrue(invalidate.contains("if (drewOverflow || !isContainedInNativeClip()) invalidateSelf()"))
    }

    @Test fun elasticReturnRecoilCapsRawDtReadsScaleOnceAndPreservesPhysicalDeadline() {
        val recoil = MotionSource.code(MotionSource.file("ElasticReturnRecoil"))
        val doFrame = MotionSource.functions(recoil, "doFrame").single()
        assertEquals("doFrame must read AnimatorDurationScale once per frame",
            1, Regex("AnimatorDurationScale\\.current\\(").findAll(doFrame).count())
        assertTrue(doFrame.contains("if (!alive(view, durationScale))"))
        assertTrue(doFrame.contains(".coerceAtMost(MAX_FRAME_STEP_SECONDS)"))
        assertTrue(doFrame.contains("(durationScale * LumenRecoilConfig.durationScale).coerceAtLeast(.01f)"))
        assertBefore(doFrame, "val rawDt =", "val seconds = rawDt / scaledDuration")

        val step = MotionSource.functions(recoil, "step").single()
        assertTrue("deadlineSeconds must remain in scaled physical time",
            step.contains("elapsedSeconds += seconds") && step.contains("elapsedSeconds < deadlineSeconds"))
    }

    @Test fun surfaceInteractionFixesFloatingVtoRippleExpiryPointerUpAndScale() {
        val surface = MotionSource.code(MotionSource.file("LumenSurfaceInteraction"))
        assertTrue(surface.contains("if(view.isAttachedToWindow)observe()"))
        val observe = MotionSource.functions(surface, "observe").single()
        assertTrue(observe.contains("isAttachedToWindow"))
        assertBefore(observe, "current.removeOnWindowFocusChangeListener(this)", "current.addOnWindowFocusChangeListener(this)")
        assertTrue(MotionSource.functions(surface, "onWindowFocusChanged").single().contains("!closed"))

        val touch = MotionSource.functions(surface, "observeTouch").single()
        assertTrue(touch.contains("if(pointer<0)return"))
        val pointerUp = touch.substringAfter("MotionEvent.ACTION_POINTER_UP->")
        assertFalse("active pointer lift should release cleanly instead of hard cancel()", pointerUp.contains("cancel()"))

        val advance = MotionSource.functions(surface, "advanceFrame").single()
        assertTrue(advance.contains("AnimatorDurationScale.current(view.context)"))
        assertTrue(advance.contains("lastRipple=Long.MIN_VALUE"))
    }

    @Test fun elasticWrapperAvoidsPerDialogTouchClosureAndDurationScaleCachesApi27To32() {
        val wrapper = MotionSource.code(MotionSource.file("LumenElasticInteraction"))
        assertTrue(wrapper.contains("private class DialogDispatchCallback("))
        assertFalse(wrapper.contains("controller.dispatch(event) { forwarded ->"))

        val scale = MotionSource.code(MotionSource.file("AnimatorDurationScale"))
        assertTrue(scale.contains("registerContentObserver") && scale.contains("CACHE_TTL_MS"))
    }
}
