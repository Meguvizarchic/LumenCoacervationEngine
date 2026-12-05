package com.lumen.coacervation.engine.motion.modal

import com.lumen.coacervation.engine.contract.MotionSource
import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.before
import com.lumen.coacervation.engine.motion.InterruptibleMotionContinuation
import com.lumen.coacervation.engine.motion.LumenSpringSpec
import com.lumen.coacervation.engine.motion.MotionRect
import com.lumen.coacervation.engine.motion.ReturnRecoilEdges
import com.lumen.coacervation.engine.motion.ReturnRecoilMomentum
import com.lumen.coacervation.engine.motion.ReturnRecoilPolicy
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.exp

class ModalReturnRecoilTest {
    @Test fun centeredIconShrinkSamplesAllFourRenderedEdgesWithoutAnyCenterTranslation() {
        val geometry = IconAnchoredMotionGeometry(
            MotionRect(100f, 200f, 140f, 260f), MotionRect(20f, 80f, 220f, 380f), 20f, 28f)
        val frame = IconAnchoredMotionFrameBuffer()
        val momentum = ReturnRecoilMomentum()
        IconAnchoredMotionSpec.fillFrame(frame, .6f, geometry)
        momentum.reset(frame.left, frame.top, frame.right, frame.bottom, 0L)
        IconAnchoredMotionSpec.fillFrame(frame, .5f, geometry)
        momentum.sample(frame.left, frame.top, frame.right, frame.bottom, 16L)
        val velocity = momentum.velocities(16L)
        val gain = (1f - exp(-16f / 50f)) / .016f
        assertEquals(8f * gain, velocity.left, .002f)
        assertEquals(12f * gain, velocity.top, .002f)
        assertEquals(8f * gain, velocity.right, .002f)
        assertEquals(12f * gain, velocity.bottom, .002f)
        val impulse = ReturnRecoilPolicy.impulse(velocity, 40f, 60f, 1f, LumenSpringSpec.DEFAULT)
        assertTrue(impulse.left > 0f && impulse.top > 0f)
        assertEquals(impulse.left, impulse.right, 0f)
        assertEquals(impulse.top, impulse.bottom, 0f)
    }

    @Test fun centeredBubbleUsesItsDifferentRenderedAxisCurvesIncludingInterruptedEntry() {
        val collapsed = MotionRect(100f, 200f, 140f, 260f)
        val expanded = MotionRect(20f, 80f, 220f, 380f)
        for (entering in listOf(true, false)) {
            val before = bubbleBounds(collapsed, expanded, .8f, entering)
            val after = bubbleBounds(collapsed, expanded, .7f, entering)
            val momentum = ReturnRecoilMomentum()
            momentum.reset(before.left, before.top, before.right, before.bottom, 0L)
            momentum.sample(after.left, after.top, after.right, after.bottom, 16L)
            val velocity = momentum.velocities(16L)
            val gain = (1f - exp(-16f / 50f)) / .016f
            val dx = BubbleMotionSpec.scaleX(.8f, entering) - BubbleMotionSpec.scaleX(.7f, entering)
            val dy = BubbleMotionSpec.scaleY(.8f, entering) - BubbleMotionSpec.scaleY(.7f, entering)
            assertEquals(80f * dx * gain, velocity.left, .003f)
            assertEquals(120f * dy * gain, velocity.top, .003f)
            assertEquals(velocity.left, velocity.right, .003f)
            assertEquals(velocity.top, velocity.bottom, .003f)
            assertTrue(velocity.left > 0f && velocity.top > 0f)
            assertTrue(kotlin.math.abs(dx - dy) > .0001f)
        }
    }

    @Test fun offCenterBubbleLandingKeepsIndependentInwardSpeedsAndDurationScale() {
        val collapsed = MotionRect(300f, 20f, 330f, 50f)
        val expanded = MotionRect(40f, 70f, 360f, 470f)
        fun landedVelocity(stepMillis: Long, scale: Float = 1f): ReturnRecoilEdges {
            val momentum = ReturnRecoilMomentum()
            momentum.reset(collapsed, expanded, 1f, 0L)
            for (step in 1..10) {
                val bounds = bubbleBounds(collapsed, expanded, 1f - step / 10f, false)
                momentum.sample(bounds.left, bounds.top, bounds.right, bounds.bottom, step * stepMillis)
            }
            return momentum.velocities(10 * stepMillis, scale)
        }
        val fast = landedVelocity(12L)
        val slow = landedVelocity(48L)
        assertTrue(fast.left > slow.left && fast.right > slow.right && fast.bottom > slow.bottom)
        // The top edge travels outward: never turn it into a center-translation impulse.
        assertEquals(0f, fast.top, 0f)
        assertEquals(260f / 30f, fast.left / fast.right, .0001f)
        val scaled = landedVelocity(12L, 2f)
        assertEquals(fast.left * 2f, scaled.left, .0001f)
        assertEquals(fast.bottom * 2f, scaled.bottom, .0001f)
        val impulse = ReturnRecoilPolicy.impulse(fast, 30f, 30f, 1f, LumenSpringSpec.DEFAULT)
        assertEquals(0f, impulse.top, 0f)
        assertTrue(impulse.left > impulse.right && impulse.right > 0f && impulse.bottom > 0f)
        assertEquals(fast.left / fast.right, impulse.left / impulse.right, .0001f)
    }

    @Test fun closeAndCommitArriveWithSpeedButEntryAndCancelStillEndAtRest() {
        for ((x2, y2) in listOf(
            IconAnchoredMotionSpec.CLOSE_EASING_X2 to IconAnchoredMotionSpec.CLOSE_EASING_Y2,
            IconAnchoredMotionSpec.COMMIT_EASING_X2 to IconAnchoredMotionSpec.COMMIT_EASING_Y2,
            BubbleMotionSpec.CLOSE_EASING_X2 to BubbleMotionSpec.CLOSE_EASING_Y2,
            BubbleMotionSpec.COMMIT_EASING_X2 to BubbleMotionSpec.COMMIT_EASING_Y2
        )) {
            assertEquals(.8f, y2, .000001f)
            assertEquals(ReturnRecoilPolicy.ARRIVAL_SLOPE, (1f - y2) / (1f - x2), .000001f)
        }
        val continuation = InterruptibleMotionContinuation(.8f, 0f, -1.5f, 180L)
        assertEquals(0f, continuation.value(1f, ReturnRecoilPolicy.ARRIVAL_SLOPE), 0f)
        val arrivalSpeed = continuation.value(.999f, ReturnRecoilPolicy.ARRIVAL_SLOPE) / .001f
        assertEquals(.8f * ReturnRecoilPolicy.ARRIVAL_SLOPE, arrivalSpeed, .006f)
        val cancel = InterruptibleMotionContinuation(.2f, 1f, 1.5f, 180L)
        assertTrue((1f - cancel.value(.999f, 0f)) / .001f < .01f)
        assertEquals(1f, IconAnchoredMotionSpec.ENTER_EASING_Y2, 0f)
        assertEquals(1f, BubbleMotionSpec.ENTER_EASING_Y2, 0f)
        assertEquals(listOf(400L, 280L, 260L, 200L), listOf(IconAnchoredMotionSpec.ENTER_DURATION_MS,
            IconAnchoredMotionSpec.CLOSE_DURATION_MS, IconAnchoredMotionSpec.CANCEL_DURATION_MS,
            IconAnchoredMotionSpec.COMMIT_DURATION_MS))
        assertEquals(listOf(245L, 280L, 220L, 220L), listOf(BubbleMotionSpec.ENTER_DURATION_MS,
            BubbleMotionSpec.CLOSE_DURATION_MS, BubbleMotionSpec.CANCEL_DURATION_MS, BubbleMotionSpec.COMMIT_DURATION_MS))
    }

    @Test fun controllersKeepGestureMomentumAcrossCommitAndOnlySampleRenderedClosingFrames() {
        for (name in listOf("IconAnchoredMotionController", "BubbleMotionController")) {
            val source = MotionSource.file(name)
            assertTrue(source.contains("internal var onReturnRecoil: ((ReturnRecoilEdges) -> ElasticReturnRecoil?)?"))
            assertFalse(source.after("public class $name(").before(") {").contains("onReturnRecoil"))
            val begin = MotionSource.functions(source, "beginPredictiveBack").single()
            val close = MotionSource.functions(source, "requestClose").single()
            val reset = close.after("if (!hadInteractiveStart) {").before("predictiveActive = false")
            val resetCall = if (name == "IconAnchoredMotionController") "returnMomentum.reset("
                else "layer.sampleReturnMomentum(returnMomentum,"
            assertTrue(begin.contains(resetCall))
            assertTrue(reset.contains(resetCall))
            if (name == "BubbleMotionController") {
                assertTrue(begin.contains("reset = true"))
                assertTrue(reset.contains("reset = true"))
            } else {
                assertTrue(begin.contains("resolved.collapsedBounds, resolved.expandedBounds, expansion, now"))
            }
            val animate = MotionSource.functions(source, "animateTo").single()
            assertFalse(animate.contains("returnMomentum"))
            assertTrue(animate.contains("if (target == 0f) ReturnRecoilPolicy.ARRIVAL_SLOPE else 0f"))
            assertTrue(source.contains("cancelInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)"))
            val apply = MotionSource.functions(source, "apply").single()
            assertTrue(apply.contains("if (state == MotionState.CLOSING || state == MotionState.PREDICTIVE_BACK)"))
            if (name == "IconAnchoredMotionController") {
                assertTrue(apply.contains("returnMomentum.sample(frame.left, frame.top, frame.right, frame.bottom, now)"))
                assertBefore(apply, "IconAnchoredMotionSpec.fillFrame(", "returnMomentum.sample(")
            } else {
                assertBefore(apply, "layer.applyFrame(clamped, entryShape)", "layer.sampleReturnMomentum(returnMomentum, now)")
                assertTrue(apply.contains("if (!layer.sampleReturnMomentum(returnMomentum, now)) returnRecoilArmed = false"))
            }
        }
        val layer = MotionSource.file("BubblePanelLayer")
        val sample = MotionSource.functions(layer, "sampleReturnMomentum").single()
        assertTrue(sample.contains("momentum.reset(frameBounds.left, frameBounds.top, frameBounds.right, frameBounds.bottom, now)"))
        assertTrue(sample.contains("momentum.sample(frameBounds.left, frameBounds.top, frameBounds.right, frameBounds.bottom, now)"))
        assertTrue(sample.contains("!prepared || placement?.isUsable != true || sourceBounds.isEmpty"))
        assertTrue(sample.contains("content.width <= 0 || content.height <= 0 || frameBounds.isEmpty"))
        assertTrue(sample.contains("!frameBounds.bottom.isFinite()) return false"))
        for (name in listOf("BubblePanelLayer", "BubbleLayerMotionSpec", "BubbleMotionController")) {
            assertFalse(MotionSource.file(name).contains("returnRecoilExpansion"))
            assertFalse(MotionSource.file(name).contains("returnRecoilGeometry"))
        }
    }

    @Test fun landingEmitsOnceBeforeAnySourceFrameWaitOrClosedCallback() {
        for (name in listOf("IconAnchoredMotionController", "BubbleMotionController")) {
            val finish = MotionSource.functions(MotionSource.file(name), "finish").single()
            assertTrue(finish.contains("if (state != MotionState.CLOSING) return"))
            assertTrue(finish.contains("returnRecoilArmed && expansion == 0f"))
            assertTrue(finish.contains("ValueAnimator.areAnimatorsEnabled()"))
            assertTrue(finish.contains("returnMomentum.velocities("))
            assertTrue(finish.contains("SystemClock.uptimeMillis(), AnimatorDurationScale.current(layer.context)"))
            assertBefore(finish, "state = MotionState.FINISHED", "onReturnRecoil?.invoke")
            assertBefore(finish, "returnRecoilArmed = false", "onReturnRecoil?.invoke")
            assertBefore(finish, "onReturnRecoil?.invoke", "onClosed()")
            assertEquals(1, Regex("onReturnRecoil\\?\\.invoke").findAll(finish).count())
            assertEquals(1, Regex("onClosed\\(\\)").findAll(finish).count())
        }
        val finish = MotionSource.functions(MotionSource.file("IconAnchoredMotionController"), "finish").single()
        assertTrue(finish.contains("geometry?.isUsable == true"))
        assertBefore(finish, "val token = session.generation", "onReturnRecoil?.invoke")
        assertBefore(finish, "onReturnRecoil?.invoke", "driver?.follow(title)")
        assertBefore(finish, "driver?.follow(title)", "title.finishAfterSourceDraw(complete)")
        val complete = finish.after("val complete = {").before("title.finishAfterSourceDraw(complete)")
        assertFalse(complete.contains("onReturnRecoil"))
        assertTrue(complete.contains("if (session.owns(token))"))
        assertBefore(complete, "session.invalidate()", "onClosed()")
    }

    @Test fun cancellationHardCloseAndGeometryInvalidationCannotCreateALandingRecoil() {
        for (name in listOf("IconAnchoredMotionController", "BubbleMotionController")) {
            val source = MotionSource.file(name)
            for (method in listOf("cancelPredictiveBack", "cancelMotion", "handleWindowSizeChange", "invalidateReturnRecoil")) {
                val body = MotionSource.functions(source, method).single()
                assertTrue("$name.$method", body.contains("returnRecoilArmed = false"))
                assertFalse(body.contains("onReturnRecoil?.invoke"))
            }
            val animate = MotionSource.functions(source, "animateTo").single()
            assertTrue(animate.contains("session.owns(token) && animator === created"))
            assertTrue(animate.contains("if (current && !cancelled) onEnd()"))
        }
        val cancel = MotionSource.functions(MotionSource.file("IconAnchoredMotionController"), "cancelMotion").single()
        assertBefore(cancel, "session.invalidate()", "titleMotion?.dispose()")
        assertBefore(cancel, "state = MotionState.FINISHED", "titleMotion?.dispose()")
    }

    @Test fun presenterStartsImmediatelyWhileDialogIsAliveAndRejectsStaleOrDetachedSources() {
        val present = MotionSource.function("present")
        assertBefore(present, "++presentationGeneration", "activeDialog?.dismiss()")
        assertTrue(present.contains("returnRecoilAnchor?.get()?.let { ElasticReturnRecoil.cancel(it) }"))
        assertEquals(2, Regex(Regex.escape("recoilGeneration = presentationGeneration")).findAll(present).count())
        val start = MotionSource.functions(present, "startReturnRecoil").single()
        assertTrue(start.contains("val source = returnRecoilAnchor?.get() ?: return null"))
        assertTrue(start.contains("presentationGeneration != recoilGeneration"))
        assertTrue(start.contains("activity.isFinishing || activity.isDestroyed"))
        assertTrue(start.contains("!dialog.isShowing || dialog.window?.decorView?.isAttachedToWindow != true"))
        assertTrue(start.contains("!source.isAttachedToWindow || !source.isShown"))
        assertTrue(start.contains("LumenSpringSpec.DEFAULT"))
        assertTrue(start.contains("ReturnRecoilPolicy.impulse(velocities, source.width.toFloat(), source.height.toFloat(),"))
        assertTrue(start.contains("source.resources.displayMetrics.density, spring"))
        assertTrue(start.contains("return ElasticReturnRecoil.start(source, impulse, spring)"))
        assertTrue(start.contains("lumen.notifyPositionChanged(view)"))
        assertFalse(start.contains("post"))
        assertFalse(start.contains("dismiss"))
        assertFalse(present.contains("pendingReturnRecoil"))
        assertFalse(present.contains("queueReturnRecoil"))
        assertEquals(2, Regex(Regex.escape("it.onReturnRecoil = ::startReturnRecoil")).findAll(present).count())
        assertEquals(2, Regex(Regex.escape("dismissAfterFinalFrame(dialog) {\n" +
            "                        (pendingAnchoredAfterClose.getAndSet(null) ?: onBackDismiss).invoke()"))
            .findAll(present).count())
        assertTrue(present.contains("bubbleController?.invalidateReturnRecoil()"))
        assertTrue(present.contains("morphController?.invalidateReturnRecoil()"))
        assertTrue(present.contains("root.addOnLayoutChangeListener(recoilLayoutListener)"))
        assertTrue(present.contains("container.addOnLayoutChangeListener(recoilLayoutListener)"))
        val dismiss = present.after("dialog.setOnDismissListener {").before("activeDialog = dialog")
        assertTrue(dismiss.contains("morphController?.cancelMotion()"))
        assertTrue(dismiss.contains("bubbleController?.cancelMotion()"))
        assertFalse(dismiss.contains("startReturnRecoil"))
    }

    @Test fun subPanelKeepsItsWeakRealSourceWithoutChangingCapturedGeometryOrTitleHandoff() {
        val source = MotionSource.file("LumenModalPresenter")
        assertTrue(source.contains("it.returnRecoilAnchor = WeakReference(source)"))
        val subPanel = MotionSource.functions(source, "presentSubPanel").single()
        assertTrue(subPanel.contains("subPanelRecoilAnchors[dialog] = it"))
        assertTrue(subPanel.contains("anchorBounds = origin.anchorBounds, coverBounds = origin.coverBounds"))
        assertFalse(subPanel.contains("anchor ="))
        val present = MotionSource.functions(source, "present").single()
        assertTrue(present.contains("val capturedRecoilAnchor = subPanelRecoilAnchors.remove(dialog)"))
        assertTrue(present.contains("val returnRecoilAnchor = anchor?.let { WeakReference(it) } ?: capturedRecoilAnchor"))
        assertTrue(present.contains("ModalTitleMotion.create(anchor,"))
        assertFalse(present.contains("ModalTitleMotion.create(returnRecoilAnchor,"))
        for (lightTheme in listOf(false, true)) {
            assertEquals(1f, BubbleLayerMotionSpec.sourceIconWeight(0f, lightTheme), 0f)
            assertEquals(0f, BubbleLayerMotionSpec.proxyIconOpacity(0f, lightTheme), 0f)
        }
    }

    private fun bubbleBounds(collapsed: MotionRect, expanded: MotionRect, progress: Float, entering: Boolean): MotionRect {
        val x = BubbleMotionSpec.scaleX(progress, entering)
        val y = BubbleMotionSpec.scaleY(progress, entering)
        return MotionRect(collapsed.left + (expanded.left - collapsed.left) * x,
            collapsed.top + (expanded.top - collapsed.top) * y,
            collapsed.right + (expanded.right - collapsed.right) * x,
            collapsed.bottom + (expanded.bottom - collapsed.bottom) * y)
    }

    private fun assertBefore(source: String, first: String, second: String) {
        assertTrue("Missing $first", source.contains(first))
        assertTrue("Missing $second", source.contains(second))
        assertTrue("$first must precede $second", source.indexOf(first) < source.indexOf(second))
    }
}
