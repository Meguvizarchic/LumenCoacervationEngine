package com.lumen.coacervation.engine.motion

import com.lumen.coacervation.engine.contract.MotionSource
import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.before
import com.lumen.coacervation.engine.interaction.ElasticSpringAxis
import com.lumen.coacervation.engine.interaction.ElasticTransform
import com.lumen.coacervation.engine.motion.morph.ContainerMorphSpec
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class ReturnRecoilPolicyTest {
    private val window = MotionRect(0f, 0f, 1000f, 2000f)
    private val centered = MotionRect(440f, 960f, 560f, 1040f)

    @Test fun centeredControlStillSqueezesAllFourEdgesWithoutRigidTranslation() {
        val velocity = measured(centered)
        assertTrue(velocity.left > 0f && velocity.top > 0f)
        assertEquals(velocity.left, velocity.right, .001f)
        assertEquals(velocity.top, velocity.bottom, .001f)
        val impulse = ReturnRecoilPolicy.impulse(velocity, 120f, 80f, 1f, LumenSpringSpec.DEFAULT)
        val insets = advance(impulse, .064f)
        val pose = pose(insets)
        assertTrue(insets.left > 0f && insets.top > 0f && insets.right > 0f && insets.bottom > 0f)
        assertTrue(pose.scaleX < 1f && pose.scaleY < 1f)
        assertEquals(7f, pose.translationX, .0001f)
        assertEquals(-5f, pose.translationY, .0001f)
    }

    @Test fun sourcePositionWeightsTheOpposingEdgesInsteadOfPickingOneTravelVector() {
        val nearTopLeft = MotionRect(40f, 100f, 160f, 180f)
        val velocity = measured(nearTopLeft)
        assertTrue(velocity.right > velocity.left)
        assertTrue(velocity.bottom > velocity.top)
        assertEquals(40f / 840f, velocity.left / velocity.right, .0001f)
        assertEquals(100f / 1820f, velocity.top / velocity.bottom, .0001f)
        val impulse = ReturnRecoilPolicy.impulse(velocity, 120f, 80f, 1f, LumenSpringSpec.DEFAULT)
        assertEquals(velocity.left / velocity.right, impulse.left / impulse.right, .0001f)
        assertEquals(velocity.top / velocity.bottom, impulse.top / impulse.bottom, .0001f)
        val insets = advance(impulse, .064f)
        assertTrue(insets.left > 0f && insets.top > 0f)
        val pose = pose(insets)
        assertTrue(pose.translationX < 7f && pose.translationY < -5f)
        assertTrue(pose.scaleX < 1f && pose.scaleY < 1f)
    }

    @Test fun aPanelReturningToAnOutsideIconOnlyCompressesItsInwardMovingEdges() {
        val momentum = ReturnRecoilMomentum()
        momentum.reset(100f, 300f, 900f, 1200f, 0L)
        momentum.sample(99f, 290f, 890f, 1170f, 16L)
        val velocity = momentum.velocities(16L)
        assertEquals(0f, velocity.left, 0f)
        assertEquals(0f, velocity.top, 0f)
        assertTrue(velocity.right > 0f && velocity.bottom > 0f)
        val impulse = ReturnRecoilPolicy.impulse(velocity, 48f, 48f, 1f, LumenSpringSpec.DEFAULT)
        assertEquals(0f, impulse.left, 0f)
        assertEquals(0f, impulse.top, 0f)
        assertTrue(impulse.right > 0f && impulse.bottom > 0f)
    }

    @Test fun nonlinearImpulseGrowsWithSpeedWithoutDoublingTheCompression() {
        fun impulse(speed: Float) = ReturnRecoilPolicy.impulse(
            ReturnRecoilEdges(speed, speed, speed, speed), 48f, 48f, 1f, LumenSpringSpec.DEFAULT).left
        val slow = impulse(40f)
        val faster = impulse(80f)
        assertTrue(faster > slow)
        assertTrue(faster < slow * 2f)
        assertEquals(impulse(10000f), impulse(1000000f), .001f)
    }

    @Test fun allSpringTuningsKeepBothAxisCompressionWithinTheRelativeBudget() {
        for (spring in listOf(LumenSpringSpec.DEFAULT, LumenSpringSpec(20f, .05f),
            LumenSpringSpec(5000f, .95f), LumenSpringSpec.ofResponseBounce(.3f, .25f))) {
            val impulse = ReturnRecoilPolicy.impulse(ReturnRecoilEdges(10000f, 6000f, 30000f, 4000f),
                120f, 80f, 1f, spring)
            val left = ElasticSpringAxis(velocity = impulse.left)
            val top = ElasticSpringAxis(velocity = impulse.top)
            val right = ElasticSpringAxis(velocity = impulse.right)
            val bottom = ElasticSpringAxis(velocity = impulse.bottom)
            repeat(12000) {
                for (axis in listOf(left, top, right, bottom)) axis.advance(.001f, 0f, spring.stiffness, spring.dampingRatio)
                assertTrue(left.value + right.value <= ReturnRecoilPolicy.compressionLimit(120f, 1f) + .001f)
                assertTrue(top.value + bottom.value <= ReturnRecoilPolicy.compressionLimit(80f, 1f) + .001f)
            }
        }
    }

    @Test fun aRepeatedKickPreservesTheCurrentPoseWithoutExceedingTheCompressionBudget() {
        for (spring in listOf(LumenSpringSpec.DEFAULT, LumenSpringSpec(20f, .05f), LumenSpringSpec(5000f, .95f))) {
            val impulse = ReturnRecoilPolicy.impulse(ReturnRecoilEdges(10000f, 10000f, 10000f, 10000f),
                120f, 80f, 1f, spring)
            val limitX = ReturnRecoilPolicy.compressionLimit(120f, 1f)
            val limitY = ReturnRecoilPolicy.compressionLimit(80f, 1f)
            for (fraction in listOf(-.05f, .25f, .75f, 1f)) {
                val x = limitX * fraction
                val y = limitY * fraction
                val limited = ReturnRecoilPolicy.retargetImpulse(impulse, x, y, 120f, 80f, 1f, spring)
                val horizontal = ElasticSpringAxis(x, limited.left + limited.right)
                val vertical = ElasticSpringAxis(y, limited.top + limited.bottom)
                assertEquals(x, horizontal.value, 0f)
                assertEquals(y, vertical.value, 0f)
                repeat(12000) {
                    horizontal.advance(.001f, 0f, spring.stiffness, spring.dampingRatio)
                    vertical.advance(.001f, 0f, spring.stiffness, spring.dampingRatio)
                    assertTrue(horizontal.value <= limitX + .001f)
                    assertTrue(vertical.value <= limitY + .001f)
                }
            }
            assertSame(impulse, ReturnRecoilPolicy.retargetImpulse(impulse, 0f, 0f, 120f, 80f, 1f, spring))
        }
    }

    @Test fun aNewKickYieldsToForeignPropertyWritesBeforeTakingOverTheOldLease() {
        val start = MotionSource.file("ElasticReturnRecoil").after("companion object {")
            .after("fun start(").before("fun cancel(view: View)")
        val mismatch = start.after("val current = ElasticViewTransforms.leases.current(view)")
            .before("previous?.relinquish?.invoke()")
        for (property in listOf("translationX != current.writtenX", "translationY != current.writtenY",
            "scaleX != current.writtenScaleX", "scaleY != current.writtenScaleY")) assertTrue(mismatch.contains(property))
        assertTrue(mismatch.contains("previous.cancel()"))
        assertTrue(mismatch.contains("return null"))
    }

    @Test fun noncentralPivotsAndPreexistingTransformsPreserveTheFourRequestedEdges() {
        val original = ElasticTransform(7f, -5f, .9f, 1.1f)
        val insets = ReturnRecoilEdges(2f, 3f, 8f, 5f)
        for (px in listOf(0f, 30f, 60f, 120f)) for (py in listOf(0f, 40f, 80f)) {
            val out = ReturnRecoilPose()
            ReturnRecoilPolicy.transform(120f, 80f, px, py, original, insets, out)
            val oldLeft = original.translationX + px * (1f - original.scaleX)
            val oldTop = original.translationY + py * (1f - original.scaleY)
            val oldRight = oldLeft + 120f * original.scaleX
            val oldBottom = oldTop + 80f * original.scaleY
            val newLeft = out.translationX + px * (1f - out.scaleX)
            val newTop = out.translationY + py * (1f - out.scaleY)
            assertEquals(oldLeft + insets.left * original.scaleX, newLeft, .0001f)
            assertEquals(oldTop + insets.top * original.scaleY, newTop, .0001f)
            assertEquals(oldRight - insets.right * original.scaleX, newLeft + 120f * out.scaleX, .0001f)
            assertEquals(oldBottom - insets.bottom * original.scaleY, newTop + 80f * out.scaleY, .0001f)
        }
    }

    @Test fun momentumTracksEachActualEdgeAndExpiresOnPauseOrReversal() {
        val momentum = ReturnRecoilMomentum()
        momentum.reset(0f, 0f, 1000f, 2000f, 0L)
        momentum.sample(10f, 20f, 970f, 1960f, 16L)
        val velocity = momentum.velocities(16L)
        assertEquals(velocity.left * 2f, velocity.top, .001f)
        assertEquals(velocity.left * 3f, velocity.right, .001f)
        assertEquals(velocity.left * 4f, velocity.bottom, .001f)
        assertTrue(momentum.velocities(1000L).bottom < .0001f)
        momentum.sample(0f, 0f, 1000f, 2000f, 32L)
        assertEquals(ReturnRecoilEdges(), momentum.velocities(32L))
        momentum.sample(10f, 20f, 970f, 1960f, 1000L)
        assertEquals(ReturnRecoilEdges(), momentum.velocities(1000L))
    }

    @Test fun frameRateAndAnimatorTimeDomainDoNotLoseEdgeMomentum() {
        val a = measured(centered, 8L)
        val b = measured(centered, 16L)
        assertEquals(a.left, b.left, .003f)
        assertEquals(a.bottom, b.bottom, .003f)
        val momentum = ReturnRecoilMomentum()
        momentum.reset(0f, 0f, 100f, 100f, 0L)
        momentum.sample(1f, 2f, 97f, 96f, 16L)
        assertEquals(momentum.velocities(16L).bottom * 2f, momentum.velocities(16L, 2f).bottom, .0001f)
    }

    @Test fun closeCurvesAndRetargetingArriveWithSpeedInsteadOfStoppingBeforeTheSpring() {
        assertEquals(ReturnRecoilPolicy.ARRIVAL_SLOPE, (1f - ContainerMorphSpec.CLOSE_EASING_Y2) /
            (1f - ContainerMorphSpec.CLOSE_EASING_X2), .000001f)
        assertEquals(ReturnRecoilPolicy.ARRIVAL_SLOPE, (1f - ContainerMorphSpec.COMMIT_EASING_Y2) /
            (1f - ContainerMorphSpec.COMMIT_EASING_X2), .000001f)
        for (speed in listOf(-8f, -2f, 0f, 1f)) {
            val curve = InterruptibleMotionContinuation(.6f, 0f, speed, 300L)
            assertEquals(.6f, curve.value(0f, ReturnRecoilPolicy.ARRIVAL_SLOPE), 0f)
            assertEquals(0f, curve.value(1f, ReturnRecoilPolicy.ARRIVAL_SLOPE), 0f)
            assertTrue(curve.value(.999f, ReturnRecoilPolicy.ARRIVAL_SLOPE) > .0001f)
            repeat(1001) { assertTrue(curve.value(it / 1000f, ReturnRecoilPolicy.ARRIVAL_SLOPE) in 0f..1f) }
            assertTrue(abs(curve.value(1f) - curve.value(.9999f)) < .00001f)
        }
    }

    @Test fun invalidInputsAndStationaryEdgesDoNotInventCompression() {
        assertEquals(ReturnRecoilEdges(), ReturnRecoilPolicy.impulse(ReturnRecoilEdges(), 48f, 48f, 1f, LumenSpringSpec.DEFAULT))
        assertEquals(ReturnRecoilEdges(), ReturnRecoilPolicy.impulse(ReturnRecoilEdges(1f, 1f, 1f, 1f), 0f, 48f, 1f, LumenSpringSpec.DEFAULT))
        assertEquals(ReturnRecoilEdges(), ReturnRecoilPolicy.impulse(ReturnRecoilEdges(Float.NaN), 48f, 48f, 1f, LumenSpringSpec.DEFAULT))
    }

    @Test fun sourceSqueezeStartsBeforeWindowTeardownAndLeavesIndependentAnimatorsAlone() {
        val driver = MotionSource.file("ElasticReturnRecoil")
        for (forbidden in listOf("view.animate()", "view.alpha =", "setOnTouchListener", "setOnClickListener")) {
            assertFalse(forbidden, driver.contains(forbidden))
        }
        assertTrue(driver.contains("view.scaleX != lease.writtenScaleX || view.scaleY != lease.writtenScaleY"))
        assertTrue(driver.contains("ReturnRecoilPolicy.transform("))
        assertTrue(driver.contains("removeFrameCallback(this)"))
        assertTrue(driver.contains("removeOnAttachStateChangeListener(this)"))
        assertTrue(driver.contains("fun follow(view: View)"))
        val start = driver.after("init {").before("fun follow(view: View)")
        assertTrue(start.contains("view.addOnAttachStateChangeListener(this)"))
        assertTrue(start.contains("choreographer.postFrameCallback(this)"))
        val finish = MotionSource.file("ContainerMorphController")
            .after("private fun finishAfterMotion()").before("private fun resetRecoilMomentum(")
        assertTrue(finish.indexOf("startSourceRecoil()") < finish.indexOf("host.postOnAnimation"))
    }

    private fun measured(collapsed: MotionRect, step: Long = 8L): ReturnRecoilEdges {
        val momentum = ReturnRecoilMomentum()
        momentum.reset(collapsed, window, 1f, 0L)
        for (time in step..400L step step) {
            val p = 1f - time / 400f
            momentum.sample(collapsed.left + (window.left - collapsed.left) * p,
                collapsed.top + (window.top - collapsed.top) * p,
                collapsed.right + (window.right - collapsed.right) * p,
                collapsed.bottom + (window.bottom - collapsed.bottom) * p, time)
        }
        return momentum.velocities(400L)
    }

    private fun advance(impulse: ReturnRecoilEdges, seconds: Float): ReturnRecoilEdges {
        fun value(velocity: Float) = ElasticSpringAxis(velocity = velocity).apply { advance(seconds, 0f) }.value
        return ReturnRecoilEdges(value(impulse.left), value(impulse.top), value(impulse.right), value(impulse.bottom))
    }

    private fun pose(insets: ReturnRecoilEdges): ReturnRecoilPose = ReturnRecoilPose().also {
        ReturnRecoilPolicy.transform(120f, 80f, 60f, 40f, ElasticTransform(7f, -5f, 1f, 1f), insets, it)
    }
}
