package com.lumen.coacervation.engine.motion

import com.lumen.coacervation.engine.contract.MotionSource
import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.before
import com.lumen.coacervation.engine.interaction.ElasticSpringAxis
import com.lumen.coacervation.engine.interaction.ElasticTransform
import com.lumen.coacervation.engine.interaction.ReturnRecoilState
import com.lumen.coacervation.engine.motion.morph.ContainerMorphSpec
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

class ReturnRecoilPolicyTest {
    private val window = MotionRect(0f, 0f, 1000f, 2000f)
    private val centered = MotionRect(440f, 960f, 560f, 1040f)
    private val nearTopLeft = MotionRect(40f, 100f, 160f, 180f)
    private val freeRoom = ReturnRecoilEdges(1e6f, 1e6f, 1e6f, 1e6f)

    @Test fun centeredControlStillSqueezesAllFourEdgesWithoutDrifting() {
        val velocity = measured(centered)
        assertTrue(velocity.left > 0f && velocity.top > 0f)
        assertEquals(velocity.left, velocity.right, .001f)
        assertEquals(velocity.top, velocity.bottom, .001f)
        val plan = ReturnRecoilPolicy.plan(velocity, 120f, 80f, 1f, freeRoom, LumenSpringSpec.DEFAULT)
        assertEquals(0f, plan.driftX, .01f)
        assertEquals(0f, plan.driftY, .01f)
        val landing = Landing(plan, LumenSpringSpec.DEFAULT, 60)
        repeat(4) { landing.step() }
        val insets = landing.insets()
        assertTrue(insets.left > 0f && insets.top > 0f && insets.right > 0f && insets.bottom > 0f)
        val pose = pose(insets, 0f, 0f, freeRoom)
        assertTrue(pose.scaleX < 1f && pose.scaleY < 1f)
        assertEquals(7f, pose.translationX, .0001f)
        assertEquals(-5f, pose.translationY, .0001f)
    }

    @Test fun landingDriftFollowsTheSurfaceTravelDirectionAndStaysWithinItsBudget() {
        val velocity = measured(nearTopLeft)
        assertTrue(velocity.left < velocity.right && velocity.top < velocity.bottom)
        val plan = ReturnRecoilPolicy.plan(velocity, 120f, 80f, 1f, freeRoom, LumenSpringSpec.DEFAULT)
        assertTrue(plan.driftX < 0f && plan.driftY < 0f)
        assertEquals(velocity.left / velocity.right, plan.squeeze.left / plan.squeeze.right, .0001f)
        val landing = Landing(plan, LumenSpringSpec.DEFAULT, 60)
        var peakX = 0f
        var peakY = 0f
        repeat(240) {
            landing.step()
            peakX = max(peakX, -landing.state.driftX.value)
            peakY = max(peakY, -landing.state.driftY.value)
        }
        val budget = ReturnRecoilPolicy.driftLimit(120f, 80f, 1f)
        assertTrue(peakX > 0f && peakY > 0f)
        assertTrue(peakX <= budget + .001f && peakY <= budget + .001f)
        assertTrue(landing.state.driftX.atRest(0f, .025f))
        assertTrue(landing.state.driftY.atRest(0f, .025f))
    }

    @Test fun aPanelReturningToAnOutsideIconOnlyCompressesItsInwardMovingEdges() {
        val momentum = ReturnRecoilMomentum()
        momentum.reset(100f, 300f, 900f, 1200f, 0L)
        momentum.sample(99f, 290f, 890f, 1170f, 16L)
        val velocity = momentum.velocities(16L)
        assertEquals(0f, velocity.left, 0f)
        assertEquals(0f, velocity.top, 0f)
        assertTrue(velocity.right > 0f && velocity.bottom > 0f)
        val plan = ReturnRecoilPolicy.plan(velocity, 48f, 48f, 1f, freeRoom, LumenSpringSpec.DEFAULT)
        assertEquals(0f, plan.squeeze.left, 0f)
        assertEquals(0f, plan.squeeze.top, 0f)
        assertTrue(plan.squeeze.right > 0f && plan.squeeze.bottom > 0f)
        assertTrue(plan.driftX < 0f && plan.driftY < 0f)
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

    @Test fun rampedLandingAcceleratesFromRestAndStaysWithinTheCompressionBudget() {
        for (spring in listOf(LumenSpringSpec.DEFAULT, LumenSpringSpec(20f, .05f),
            LumenSpringSpec(5000f, .95f), LumenSpringSpec.ofResponseBounce(.3f, .25f))) {
            for (hz in listOf(30, 60, 120)) {
                val plan = ReturnRecoilPolicy.plan(ReturnRecoilEdges(10000f, 6000f, 30000f, 4000f),
                    120f, 80f, 1f, freeRoom, spring)
                val landing = Landing(plan, spring, hz)
                val kick = ElasticSpringAxis(velocity = plan.squeeze.left + plan.squeeze.right)
                    .also { it.advance(1f / hz, 0f, spring.stiffness, spring.dampingRatio) }
                var peakX = 0f
                var peakY = 0f
                var first = 0f
                var firstVelocity = 0f
                var delivered = 0f
                repeat(hz * 60) { frame ->
                    landing.step()
                    val x = landing.state.left.value + landing.state.right.value
                    val y = landing.state.top.value + landing.state.bottom.value
                    if (frame == 0) {
                        first = x
                        firstVelocity = landing.state.left.velocity + landing.state.right.velocity
                    }
                    peakX = max(peakX, x)
                    peakY = max(peakY, y)
                    delivered += landing.lastRelease
                }
                assertTrue(peakX <= ReturnRecoilPolicy.compressionLimit(120f, 1f) + .001f)
                assertTrue(peakY <= ReturnRecoilPolicy.compressionLimit(80f, 1f) + .001f)
                assertTrue("Landing must ease in from rest", first < kick.value)
                assertTrue("The whole impulse must not arrive in one frame",
                    firstVelocity < (plan.squeeze.left + plan.squeeze.right) * .7f)
                assertEquals("The whole impulse must be delivered", plan.squeeze.left + plan.squeeze.right, delivered, .01f)
                assertTrue(landing.state.settled(.025f))
            }
        }
        val saturated = ReturnRecoilPolicy.plan(ReturnRecoilEdges(10000f), 120f, 80f, 1f, freeRoom, LumenSpringSpec.DEFAULT)
        val landing = Landing(saturated, LumenSpringSpec.DEFAULT, 60)
        var peak = 0f
        repeat(240) { landing.step(); peak = max(peak, landing.state.left.value + landing.state.right.value) }
        assertTrue("A fast landing must stay clearly visible", peak > ReturnRecoilPolicy.compressionLimit(120f, 1f) * .6f)
    }

    @Test fun missingRoomTurnsBlockedDriftIntoLeadingSideSqueeze() {
        val velocity = measured(nearTopLeft)
        val open = ReturnRecoilPolicy.plan(velocity, 120f, 80f, 1f, freeRoom, LumenSpringSpec.DEFAULT)
        val boxed = ReturnRecoilPolicy.plan(velocity, 120f, 80f, 1f, ReturnRecoilEdges(0f, 0f, 0f, 0f), LumenSpringSpec.DEFAULT)
        assertTrue(open.driftX < 0f && open.driftY < 0f)
        assertEquals(0f, boxed.driftX, 0f)
        assertEquals(0f, boxed.driftY, 0f)
        val limit = ReturnRecoilPolicy.compressionLimit(120f, 1f) * rate(LumenSpringSpec.DEFAULT)
        assertTrue(boxed.squeeze.left + boxed.squeeze.right <= limit + .001f)
        assertTrue(boxed.squeeze.top + boxed.squeeze.bottom <=
            ReturnRecoilPolicy.compressionLimit(80f, 1f) * rate(LumenSpringSpec.DEFAULT) + .001f)
        assertTrue("A blocked drift must move the leading-side share",
            boxed.squeeze.left / (boxed.squeeze.left + boxed.squeeze.right) >
                open.squeeze.left / (open.squeeze.left + open.squeeze.right))
        val slow = ReturnRecoilEdges(velocity.left * .0005f, velocity.top * .0005f, velocity.right * .0005f, velocity.bottom * .0005f)
        val slowOpen = ReturnRecoilPolicy.plan(slow, 120f, 80f, 1f, freeRoom, LumenSpringSpec.DEFAULT)
        val slowBoxed = ReturnRecoilPolicy.plan(slow, 120f, 80f, 1f, ReturnRecoilEdges(0f, 0f, 0f, 0f), LumenSpringSpec.DEFAULT)
        assertTrue(slowBoxed.squeeze.left > slowOpen.squeeze.left)
        assertTrue(slowBoxed.squeeze.top > slowOpen.squeeze.top)
        assertTrue(slowBoxed.squeeze.left + slowBoxed.squeeze.right <= limit + .001f)
        val half = ReturnRecoilPolicy.plan(velocity, 120f, 80f, 1f, ReturnRecoilEdges(1f, 0f, 0f, 0f), LumenSpringSpec.DEFAULT)
        assertTrue(half.driftX < 0f && half.driftX > open.driftX)
        assertEquals(0f, half.driftY, 0f)
    }

    @Test fun pinnedSidesNeverExpandBeyondTheirRoom() {
        val original = ElasticTransform(0f, 0f, 1f, 1f)
        val room = ReturnRecoilEdges(3f, 0f, 2f, 5f)
        val out = pose(ReturnRecoilEdges(-10f, -4f, 1f, -2f), 0f, 0f, room, original)
        assertEquals(-3f, leftShift(original, out, 60f), .0001f)
        assertEquals(0f, topShift(original, out, 40f), .0001f)
        assertTrue(rightShift(original, out, 60f, 120f) <= room.right + .0001f)
        assertTrue(bottomShift(original, out, 40f, 80f) <= room.bottom + .0001f)
        assertTrue(leftShift(original, out, 60f) >= -room.left - .0001f)
        assertTrue(topShift(original, out, 40f) >= -room.top - .0001f)
        val open = pose(ReturnRecoilEdges(-10f, -4f, 1f, -2f), 0f, 0f, freeRoom, original)
        assertEquals(-10f, leftShift(original, open, 60f), .0001f)
        assertEquals(-4f, topShift(original, open, 40f), .0001f)
        assertEquals(-1f, rightShift(original, open, 60f, 120f), .0001f)
        assertEquals(2f, bottomShift(original, open, 40f, 80f), .0001f)
    }

    @Test fun noncentralPivotsAndPreexistingTransformsPreserveTheFourRequestedEdges() {
        val original = ElasticTransform(7f, -5f, .9f, 1.1f)
        val insets = ReturnRecoilEdges(2f, 3f, 8f, 5f)
        for (px in listOf(0f, 30f, 60f, 120f)) for (py in listOf(0f, 40f, 80f)) {
            val out = ReturnRecoilPose()
            ReturnRecoilPolicy.transform(120f, 80f, px, py, original, insets, 0f, 0f, freeRoom, out)
            assertEquals(insets.left * original.scaleX, leftShift(original, out, px), .0001f)
            assertEquals(insets.top * original.scaleY, topShift(original, out, py), .0001f)
            assertEquals(-insets.right * original.scaleX, rightShift(original, out, px, 120f), .0001f)
            assertEquals(-insets.bottom * original.scaleY, bottomShift(original, out, py, 80f), .0001f)
        }
    }

    @Test fun aRestartContinuesTheSamePoseVelocityAndPendingImpulse() {
        val running = ReturnRecoilState()
        running.left.value = 3f
        running.left.velocity = -40f
        running.driftY.value = -2f
        running.driftY.velocity = 12f
        running.pendingRight = 90f
        running.pendingDriftX = -30f
        val restarted = ReturnRecoilState().also { it.copyFrom(running) }
        assertEquals(3f, restarted.left.value, 0f)
        assertEquals(-40f, restarted.left.velocity, 0f)
        assertEquals(-2f, restarted.driftY.value, 0f)
        assertEquals(12f, restarted.driftY.velocity, 0f)
        assertEquals(90f, restarted.pendingRight, 0f)
        assertEquals(-30f, restarted.pendingDriftX, 0f)
        assertTrue(restarted.settled(.025f).not())
        val driver = MotionSource.file("ElasticReturnRecoil")
        assertTrue(driver.contains("it.copyFrom(previous)"))
        assertTrue(driver.contains("state.pendingLeft += plan.squeeze.left"))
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
        val idle = ReturnRecoilPolicy.plan(ReturnRecoilEdges(), 48f, 48f, 1f, freeRoom, LumenSpringSpec.DEFAULT)
        assertEquals(0f, idle.driftX, 0f)
        assertEquals(0f, idle.driftY, 0f)
        assertEquals(ReturnRecoilEdges(), idle.squeeze)
        assertEquals(0f, ReturnRecoilPolicy.rampRelease(0f), 0f)
        assertEquals(0f, ReturnRecoilPolicy.rampRelease(-1f), 0f)
        assertEquals(0f, ReturnRecoilPolicy.rampRelease(Float.NaN), 0f)
        var released = 0f
        for (hz in listOf(30, 60, 120)) {
            var pending = 1f
            repeat(hz) { val release = ReturnRecoilPolicy.rampRelease(1f / hz); pending -= pending * release }
            assertTrue("Whole impulse must be delivered at $hz Hz", pending < 1e-4f)
            released = max(released, pending)
        }
        assertTrue(released < 1e-4f)    }

    @Test fun sourceSqueezeStartsBeforeWindowTeardownAndLeavesIndependentAnimatorsAlone() {
        val driver = MotionSource.file("ElasticReturnRecoil")
        for (forbidden in listOf("view.animate()", "view.alpha =", "setOnTouchListener", "setOnClickListener")) {
            assertFalse(forbidden, driver.contains(forbidden))
        }
        assertTrue(driver.contains("view.scaleX != lease.writtenScaleX || view.scaleY != lease.writtenScaleY"))
        assertTrue(driver.contains("ReturnRecoilPolicy.plan("))
        assertTrue(driver.contains("ReturnRecoilPolicy.rampRelease(seconds)"))
        assertTrue(driver.contains("outwardRoom(view, room)"))
        assertTrue(driver.contains("removeFrameCallback(this)"))
        assertTrue(driver.contains("removeOnAttachStateChangeListener(this)"))
        assertTrue(driver.contains("fun follow(view: View)"))
        val start = driver.after("init {").before("fun follow(view: View)")
        assertTrue("The landing frame must already show motion", start.contains("if (step(1f /"))
        assertTrue(start.contains("apply()"))
        assertTrue(start.contains("view.addOnAttachStateChangeListener(this)"))
        assertTrue(start.contains("choreographer.postFrameCallback(this)"))
        val kick = driver.after("fun start(").before("fun cancel(view: View)")
            .after("val current = ElasticViewTransforms.leases.current(view)")
            .before("previous?.relinquish?.invoke()")
        for (property in listOf("translationX != current.writtenX", "translationY != current.writtenY",
            "scaleX != current.writtenScaleX", "scaleY != current.writtenScaleY")) assertTrue(kick.contains(property))
        assertTrue(kick.contains("previous.cancel()"))
        assertTrue(kick.contains("return null"))
        val finish = MotionSource.file("ContainerMorphController")
            .after("private fun finishAfterMotion()").before("private fun resetRecoilMomentum(")
        assertTrue(finish.indexOf("startSourceRecoil()") < finish.indexOf("host.postOnAnimation"))
    }

    private class Landing(plan: ReturnRecoilPlan, private val spring: LumenSpringSpec, private val hz: Int) {
        val state = ReturnRecoilState().apply {
            pendingLeft = plan.squeeze.left
            pendingTop = plan.squeeze.top
            pendingRight = plan.squeeze.right
            pendingBottom = plan.squeeze.bottom
            pendingDriftX = plan.driftX
            pendingDriftY = plan.driftY
        }
        private val seconds = 1f / hz
        private val driftSpring = ReturnRecoilPolicy.DRIFT_SPRING
        var lastRelease = 0f
            private set

        fun step() {
            val release = ReturnRecoilPolicy.rampRelease(seconds)
            val keep = 1f - release
            lastRelease = (state.pendingLeft + state.pendingRight) * release
            state.left.velocity += state.pendingLeft * release
            state.pendingLeft *= keep
            state.top.velocity += state.pendingTop * release
            state.pendingTop *= keep
            state.right.velocity += state.pendingRight * release
            state.pendingRight *= keep
            state.bottom.velocity += state.pendingBottom * release
            state.pendingBottom *= keep
            state.driftX.velocity += state.pendingDriftX * release
            state.pendingDriftX *= keep
            state.driftY.velocity += state.pendingDriftY * release
            state.pendingDriftY *= keep
            state.left.advance(seconds, 0f, spring.stiffness, spring.dampingRatio)
            state.top.advance(seconds, 0f, spring.stiffness, spring.dampingRatio)
            state.right.advance(seconds, 0f, spring.stiffness, spring.dampingRatio)
            state.bottom.advance(seconds, 0f, spring.stiffness, spring.dampingRatio)
            state.driftX.advance(seconds, 0f, driftSpring.stiffness, driftSpring.dampingRatio)
            state.driftY.advance(seconds, 0f, driftSpring.stiffness, driftSpring.dampingRatio)
        }

        fun insets() = ReturnRecoilEdges(state.left.value, state.top.value, state.right.value, state.bottom.value)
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

    private fun rate(spring: LumenSpringSpec): Float {
        val damping = spring.dampingRatio
        return kotlin.math.sqrt(spring.stiffness) /
            kotlin.math.exp(-damping * kotlin.math.acos(damping) / kotlin.math.sqrt(1f - damping * damping))
    }

    private fun pose(insets: ReturnRecoilEdges, driftX: Float, driftY: Float, room: ReturnRecoilEdges,
                     original: ElasticTransform = ElasticTransform(7f, -5f, 1f, 1f)): ReturnRecoilPose =
        ReturnRecoilPose().also {
            ReturnRecoilPolicy.transform(120f, 80f, 60f, 40f, original, insets, driftX, driftY, room, it)
        }

    private fun leftShift(original: ElasticTransform, out: ReturnRecoilPose, pivotX: Float) =
        (out.translationX - original.translationX) + pivotX * (original.scaleX - out.scaleX)

    private fun topShift(original: ElasticTransform, out: ReturnRecoilPose, pivotY: Float) =
        (out.translationY - original.translationY) + pivotY * (original.scaleY - out.scaleY)

    private fun rightShift(original: ElasticTransform, out: ReturnRecoilPose, pivotX: Float, width: Float) =
        leftShift(original, out, pivotX) + width * (out.scaleX - original.scaleX)

    private fun bottomShift(original: ElasticTransform, out: ReturnRecoilPose, pivotY: Float, height: Float) =
        topShift(original, out, pivotY) + height * (out.scaleY - original.scaleY)
}
