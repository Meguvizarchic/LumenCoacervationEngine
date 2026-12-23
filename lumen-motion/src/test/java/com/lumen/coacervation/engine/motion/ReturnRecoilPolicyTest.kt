// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.motion

import com.lumen.coacervation.engine.contract.MotionSource
import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.assertOrdered
import com.lumen.coacervation.engine.contract.before
import com.lumen.coacervation.engine.interaction.ElasticDepthPose
import com.lumen.coacervation.engine.interaction.ElasticSpringAxis
import com.lumen.coacervation.engine.interaction.ElasticTransform
import com.lumen.coacervation.engine.interaction.ReturnRecoilState
import com.lumen.coacervation.engine.motion.morph.ContainerMorphSpec
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.tanh

class ReturnRecoilPolicyTest {
    private val freeRoom = ReturnRecoilEdges(1e6f, 1e6f, 1e6f, 1e6f)
    private val window = MotionRect(0f, 0f, 1000f, 2000f)
    private val centered = MotionRect(440f, 960f, 560f, 1040f)
    private val nearTopLeft = MotionRect(40f, 100f, 160f, 180f)

    @Test fun aCenteredControlSqueezesSymmetricallyWithoutFloating() {
        val plan = plan(landing(travelOf(centered)))
        assertEquals(plan.squeeze.left, plan.squeeze.right, .001f)
        assertEquals(plan.squeeze.top, plan.squeeze.bottom, .001f)
        assertTrue(plan.squeeze.left > 0f && plan.squeeze.top > 0f)
        assertEquals(0f, plan.driftX, .001f)
        assertEquals(0f, plan.driftY, .001f)
        val landing = Landing(plan, LumenSpringSpec.DEFAULT, 60)
        repeat(4) { landing.step() }
        val pose = pose(landing.insets(), 0f, 0f, freeRoom)
        assertTrue(pose.scaleX < 1f && pose.scaleY < 1f)
        assertEquals(7f, pose.translationX, .0001f)
        assertEquals(-5f, pose.translationY, .0001f)
    }

    @Test fun aTitleThatBarelyMovedDampsTheLandingWhileALongFlightKeepsItStrong() {
        val border = travelOf(nearTopLeft)
        fun total(landing: ReturnRecoilLanding) = plan(landing).let {
            it.squeeze.left + it.squeeze.right + it.squeeze.top + it.squeeze.bottom
        }
        val edgesOnly = total(landing(border))
        val bare = total(landing(border, 6f to 4f))
        val long = total(landing(border, 600f to 900f))
        assertTrue("A title that barely moved must damp the landing", bare < edgesOnly * .7f)
        assertTrue("A title that crossed the control keeps it strong", long > bare * 1.5f)
        val edges = plan(landing(border))
        val titled = plan(landing(border, 600f to 900f))
        assertTrue("The sides facing the incoming title take a larger share",
            titled.squeeze.left / (titled.squeeze.left + titled.squeeze.right) >
                edges.squeeze.left / (edges.squeeze.left + edges.squeeze.right) &&
                titled.squeeze.top / (titled.squeeze.top + titled.squeeze.bottom) >
                    edges.squeeze.top / (edges.squeeze.top + edges.squeeze.bottom))
    }

    @Test fun theLandingAmountIsHalfBorderHalfTitleAndPressedIntoThePage() {
        val rate = rate(squeezeSpring())
        val xBudget = ReturnRecoilPolicy.compressionLimit(120f, 1f) * rate
        val yBudget = ReturnRecoilPolicy.compressionLimit(80f, 1f) * rate
        val saturated = ReturnRecoilEdges(40f, 300f, 800f, 1600f)
        fun planOf(border: ReturnRecoilEdges, title: Pair<Float, Float>?) = plan(landing(border, title))
        fun total(border: ReturnRecoilEdges, title: Pair<Float, Float>?): Float = planOf(border, title).let {
            it.squeeze.left + it.squeeze.right + it.squeeze.top + it.squeeze.bottom
        }
        val full = planOf(saturated, 0f to 260f)
        assertTrue("Neither axis may exceed its compression budget",
            full.squeeze.left + full.squeeze.right <= xBudget + .001f &&
                full.squeeze.top + full.squeeze.bottom <= yBudget + .001f)
        val calm = ReturnRecoilEdges(1f, 20f, 10f, 30f)
        val busy = ReturnRecoilEdges(10f, 200f, 100f, 300f)
        assertTrue("A border that travelled further squeezes more", total(busy, 0f to 260f) > total(calm, 0f to 260f))
        assertTrue("A title that travelled further squeezes more", total(saturated, 0f to 260f) > total(saturated, 0f to 4f))
        val pressed = planOf(ReturnRecoilEdges(30f, 30f, 30f, 30f), null)
        assertTrue("A short landing still presses the control on both axes",
            pressed.squeeze.left > 0f && pressed.squeeze.top > 0f)
        assertEquals("and from both sides", pressed.squeeze.left, pressed.squeeze.right, .001f)
        assertEquals(pressed.squeeze.top, pressed.squeeze.bottom, .001f)
        assertTrue("and the text is pressed in proportion to the landing amount",
            ReturnRecoilPolicy.textDepth(1f) > ReturnRecoilPolicy.textDepth(.2f) &&
                ReturnRecoilPolicy.textDepth(4f) == ReturnRecoilPolicy.textDepth(1f))
    }

    @Test fun aFasterLandingIsStrongerButBounded() {
        val border = ReturnRecoilEdges(10f, 20f, 30f, 40f)
        fun total(rate: Float) = plan(landing(border, null, rate)).let {
            it.squeeze.left + it.squeeze.right + it.squeeze.top + it.squeeze.bottom
        }
        val standard = total(.78f)
        assertTrue("A standard timed close is the reference", abs(total(.8f) - standard) < standard * .05f)
        assertTrue(total(1.56f) > standard)
        assertEquals("A very fast landing is capped", total(1.56f), total(40f), .01f)
        assertTrue(total(.39f) < standard)
        assertTrue("A very slow landing still moves", total(.01f) > 0f)
    }

    @Test fun aBorderThatTravelsFurtherSqueezesMoreWithoutDoubling() {
        fun total(distance: Float) = plan(landing(ReturnRecoilEdges(distance, distance, distance, distance))).let {
            it.squeeze.top + it.squeeze.bottom
        }
        val short = total(20f)
        val doubled = total(40f)
        assertTrue(doubled > short)
        assertTrue(doubled < short * 2f)
        assertEquals(total(4000f), total(40000f), .01f)
    }

    @Test fun theFloatFollowsTheTextTranslationDirectionNotTheSlotSide() {
        val border = ReturnRecoilEdges(40f, 300f, 800f, 1600f)
        val downward = plan(landing(border, 0f to 300f))
        assertEquals("A title that travelled straight down must not push sideways", 0f, downward.driftX, .001f)
        assertTrue(downward.driftY > 0f)
        val rightward = plan(landing(border, 300f to 0f))
        assertTrue("A title that travelled right floats right", rightward.driftX > 0f)
        assertEquals(0f, rightward.driftY, .001f)
        val edgesOnly = plan(landing(border))
        val still = plan(landing(border, .3f to .2f))
        assertEquals("A title that did not travel leaves the direction to the border",
            kotlin.math.sign(edgesOnly.driftX), kotlin.math.sign(still.driftX), 0f)
        assertTrue("but still shares the amount", abs(still.driftX) < abs(edgesOnly.driftX))
    }

    @Test fun aLongVerticalFlightStillLeansTowardWhereTheTitleCameFrom() {
        val border = ReturnRecoilEdges(64f, 1602f, 64f, 1214f)
        // The title sat up and to the right of its slot and crossed the whole page to get there.
        val plan = plan(landing(border, -209f to 1324f))
        assertTrue("The lean must survive the long vertical flight: ${plan.driftX} vs ${plan.driftY}",
            abs(plan.driftX) > abs(plan.driftY) * .2f)
        assertTrue(plan.driftX < 0f && plan.driftY > 0f)
        assertTrue("The side facing the incoming title gives way first",
            plan.squeeze.right > plan.squeeze.left && plan.squeeze.top > plan.squeeze.bottom)
        val landing = Landing(plan, LumenSpringSpec.DEFAULT, 60)
        var peakSqueeze = 0f
        var peakFloat = 0f
        repeat(240) {
            landing.step()
            peakSqueeze = max(peakSqueeze, landing.state.top.value + landing.state.bottom.value +
                landing.state.left.value + landing.state.right.value)
            peakFloat = max(peakFloat, hypot(landing.state.driftX.value, landing.state.driftY.value))
        }
        assertTrue("The deformation must dominate the float: $peakSqueeze vs $peakFloat", peakSqueeze > peakFloat * 3f)
        assertTrue(landing.state.settled(.025f))
    }

    @Test fun theFloatSettlesSlowerThanTheSqueezeReleases() {
        val landing = Landing(plan(landing(travelOf(nearTopLeft), -88f to 1300f)), LumenSpringSpec.DEFAULT, 60)
        var squeezeRest = -1
        var floatRest = -1
        repeat(600) { frame ->
            landing.step()
            if (squeezeRest < 0 && landing.state.left.atRest(0f, .025f) && landing.state.right.atRest(0f, .025f) &&
                landing.state.top.atRest(0f, .025f) && landing.state.bottom.atRest(0f, .025f)) squeezeRest = frame
            if (floatRest < 0 && landing.state.driftX.atRest(0f, .025f) && landing.state.driftY.atRest(0f, .025f)) floatRest = frame
        }
        assertTrue("The squeeze must release first", squeezeRest > 0)
        assertTrue("The float must settle later: squeeze $squeezeRest, float $floatRest", floatRest > squeezeRest + 6)
        assertTrue(ReturnRecoilPolicy.DRIFT_SPRING.stiffness < LumenSpringSpec.DEFAULT.stiffness)
    }

    @Test fun aLargerControlIsHeavierSlowerAndCalmerWhileSmallOnesKeepTheReference() {
        val icon = ReturnRecoilPolicy.springFor(48f, 48f, 1f, LumenSpringSpec.DEFAULT)
        val row = ReturnRecoilPolicy.springFor(360f, 96f, 1f, LumenSpringSpec.DEFAULT)
        val card = ReturnRecoilPolicy.springFor(360f, 300f, 1f, LumenSpringSpec.DEFAULT)
        assertEquals("A typical row is the reference mass", LumenSpringSpec.DEFAULT.stiffness, row.stiffness, .01f)
        assertEquals("A small control is not shortened", row.stiffness, icon.stiffness, .01f)
        assertEquals("nor given a different bounce", row.dampingRatio, icon.dampingRatio, 0f)
        assertTrue("A heavy card is slower", card.stiffness < row.stiffness)
        assertTrue("A heavy control settles with less wobble", card.dampingRatio > row.dampingRatio)
        assertTrue(ReturnRecoilPolicy.rampTau(360f, 300f, 1f) > ReturnRecoilPolicy.rampTau(48f, 48f, 1f))
        assertEquals(ReturnRecoilPolicy.rampTau(48f, 48f, 1f), ReturnRecoilPolicy.rampTau(360f, 96f, 1f), .0001f)
        assertEquals(ReturnRecoilPolicy.mass(360f, 96f, 2f), ReturnRecoilPolicy.mass(720f, 192f, 4f), .0001f)
        assertEquals(ReturnRecoilPolicy.mass(0f, 0f, 1f), 1f, 0f)
        assertEquals(ReturnRecoilPolicy.mass(48f, 48f, 1f), 1f, 0f)
        assertTrue("A larger control stops at a proportionally larger residual",
            ReturnRecoilPolicy.restTolerance(360f, 300f, 1f) > ReturnRecoilPolicy.restTolerance(48f, 48f, 1f))
        assertEquals(ReturnRecoilPolicy.restTolerance(48f, 48f, 1f), .0288f, .0001f)
        assertEquals(ReturnRecoilPolicy.restTolerance(360f, 300f, 1f), .1f, .0001f)
        assertEquals(ReturnRecoilPolicy.restTolerance(0f, 0f, 1f), .025f, .0001f)
        val border = ReturnRecoilEdges(40f, 300f, 800f, 1600f)
        fun relative(width: Float, height: Float): Float {
            val plan = ReturnRecoilPolicy.plan(landing(border), width, height, 1f, freeRoom,
                ReturnRecoilPolicy.springFor(width, height, 1f, LumenSpringSpec.DEFAULT),
                ReturnRecoilPolicy.springFor(width, height, 1f, ReturnRecoilPolicy.DRIFT_SPRING))
            return (plan.squeeze.top + plan.squeeze.bottom) / height
        }
        assertTrue("A heavy control still gives way", relative(360f, 300f) > 0f)
    }

    @Test fun missingRoomTurnsBlockedFloatIntoLeadingSideSqueeze() {
        val border = ReturnRecoilEdges(40f, 100f, 840f, 1820f)
        val open = ReturnRecoilPolicy.plan(landing(border, -600f to 900f), 120f, 80f, 1f, freeRoom, LumenSpringSpec.DEFAULT)
        val boxed = ReturnRecoilPolicy.plan(landing(border, -600f to 900f), 120f, 80f, 1f,
            ReturnRecoilEdges(0f, 0f, 0f, 0f), LumenSpringSpec.DEFAULT)
        assertTrue(open.driftX < 0f && open.driftY > 0f)
        assertEquals(0f, boxed.driftX, 0f)
        assertEquals(0f, boxed.driftY, 0f)
        val xLimit = ReturnRecoilPolicy.compressionLimit(120f, 1f) * rate(LumenSpringSpec.DEFAULT)
        val yLimit = ReturnRecoilPolicy.compressionLimit(80f, 1f) * rate(LumenSpringSpec.DEFAULT)
        assertTrue(boxed.squeeze.left + boxed.squeeze.right <= xLimit + .001f)
        assertTrue(boxed.squeeze.top + boxed.squeeze.bottom <= yLimit + .001f)
        assertTrue("A blocked float must move the leading-side share",
            boxed.squeeze.left / (boxed.squeeze.left + boxed.squeeze.right) >
                open.squeeze.left / (open.squeeze.left + open.squeeze.right))
    }

    @Test fun rampedLandingAcceleratesFromRestAndStaysWithinTheCompressionBudget() {
        for (spring in listOf(LumenSpringSpec.DEFAULT, LumenSpringSpec(20f, .05f),
            LumenSpringSpec(5000f, .95f), LumenSpringSpec.ofResponseBounce(.3f, .25f))) {
            for (hz in listOf(30, 60, 120)) {
                val plan = ReturnRecoilPolicy.plan(
                    landing(ReturnRecoilEdges(1000f, 6000f, 30000f, 4000f), -900f to 4000f, 3f),
                    120f, 80f, 1f, freeRoom, ReturnRecoilPolicy.springFor(120f, 80f, 1f, spring),
                    ReturnRecoilPolicy.springFor(120f, 80f, 1f, ReturnRecoilPolicy.DRIFT_SPRING))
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
                    firstVelocity < (plan.squeeze.left + plan.squeeze.right) * .85f)
                assertEquals("The whole impulse must be delivered",
                    plan.squeeze.left + plan.squeeze.right, delivered, .01f)
                assertTrue(landing.state.settled(.025f))
            }
        }
        val visible = Landing(plan(landing(ReturnRecoilEdges(1000f, 1000f, 1000f, 1000f))), LumenSpringSpec.DEFAULT, 60)
        var peak = 0f
        repeat(240) { visible.step(); peak = max(peak, visible.state.top.value + visible.state.bottom.value) }
        assertTrue("A long landing must stay clearly visible",
            peak > ReturnRecoilPolicy.compressionLimit(80f, 1f) * .5f)
    }

    @Test fun pinnedSidesNeverExpandBeyondTheirRoom() {
        val original = ElasticTransform(0f, 0f, 1f, 1f)
        val room = ReturnRecoilEdges(3f, 0f, 2f, 5f)
        val out = pose(ReturnRecoilEdges(-10f, -4f, 1f, -2f), 0f, 0f, room, original)
        assertEquals(-3f, leftShift(original, out, 60f), .0001f)
        assertEquals(0f, topShift(original, out, 40f), .0001f)
        assertTrue(rightShift(original, out, 60f, 120f) <= room.right + .0001f)
        assertTrue(bottomShift(original, out, 40f, 80f) <= room.bottom + .0001f)
        val open = pose(ReturnRecoilEdges(-10f, -4f, 1f, -2f), 0f, 0f, freeRoom, original)
        assertEquals(-10f, leftShift(original, open, 60f), .0001f)
        assertEquals(-4f, topShift(original, open, 40f), .0001f)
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
        val compressed = ReturnRecoilPolicy.withinBudget(
            ReturnRecoilPlan(ReturnRecoilEdges(900f, 0f, 900f, 0f), 0f, 0f, freeRoom),
            10f, 0f, 120f, 80f, 1f, LumenSpringSpec.DEFAULT)
        assertTrue("A second landing may only spend the remaining budget",
            compressed.squeeze.left + compressed.squeeze.right <
                ReturnRecoilPolicy.compressionLimit(120f, 1f) * rate(LumenSpringSpec.DEFAULT))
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

    @Test fun invalidInputsAndAStationaryLandingDoNotInventCompression() {
        val idle = plan(landing(ReturnRecoilEdges()))
        assertEquals(ReturnRecoilEdges(), idle.squeeze)
        assertEquals(0f, idle.driftX, 0f)
        assertEquals(0f, idle.driftY, 0f)
        val broken = plan(landing(ReturnRecoilEdges(Float.NaN, 1f, 1f, 1f)))
        assertEquals(ReturnRecoilEdges(), broken.squeeze)
        assertEquals(0f, ReturnRecoilPolicy.plan(landing(ReturnRecoilEdges(1f, 1f, 1f, 1f)), 0f, 80f, 1f,
            freeRoom, LumenSpringSpec.DEFAULT).squeeze.top, 0f)
        assertEquals(0f, ReturnRecoilPolicy.rampRelease(0f), 0f)
        assertEquals(0f, ReturnRecoilPolicy.rampRelease(-1f), 0f)
        assertEquals(0f, ReturnRecoilPolicy.rampRelease(Float.NaN), 0f)
        for (hz in listOf(30, 60, 120)) {
            var pending = 1f
            repeat(hz) { val release = ReturnRecoilPolicy.rampRelease(1f / hz); pending -= pending * release }
            assertTrue("Whole impulse must be delivered at $hz Hz", pending < 1e-4f)
        }
    }

    @Test fun aFoldingSectionLandsOnItsHeaderFromBelow() {
        // 手风琴收起：内容底边向上收到标题行下沿，四条边里只有这一条在动。
        val landing = ReturnRecoilLanding(ReturnRecoilEdges(bottom = 320f), ReturnRecoilEdges(bottom = 240f))
        val plan = ReturnRecoilPolicy.plan(landing, 360f, 56f, 1f, freeRoom, squeezeSpring(), floatSpring())
        assertTrue("落点在下沿：下边必须比上边压得多", plan.squeeze.bottom > plan.squeeze.top)
        assertTrue("没有落地的边也仍被整体压进页面", plan.squeeze.top > 0f && plan.squeeze.left > 0f)
        val budget = ReturnRecoilPolicy.compressionLimit(56f, 1f) * ReturnRecoilPolicy.landingRate(squeezeSpring())
        assertTrue("同一轴的压缩合计不得超过预算", plan.squeeze.top + plan.squeeze.bottom <= budget + 1e-3f)
        val floatLimit = ReturnRecoilPolicy.driftLimit(360f, 56f, 1f) * ReturnRecoilPolicy.landingRate(floatSpring())
        assertTrue("浮移必须背离落下来的那条边，且受行程上限约束",
            plan.driftY < 0f && abs(plan.driftY) <= floatLimit + 1e-3f)
    }

    @Test fun anExpandingSectionKeepsGoingDown() {
        // 手风琴展开：卡片整体向下冲，落点在上沿，控件被带着继续往下再弹回。
        val landing = ReturnRecoilLanding(ReturnRecoilEdges(top = 320f), ReturnRecoilEdges(top = 240f))
        val plan = ReturnRecoilPolicy.plan(landing, 360f, 56f, 1f, freeRoom, squeezeSpring(), floatSpring())
        assertTrue("落点在上沿：上边必须比下边压得多", plan.squeeze.top > plan.squeeze.bottom)
        assertTrue("浮移必须顺着展开方向向下", plan.driftY > 0f)
    }

    @Test fun heavierControlsGiveWayMoreAndSmallOnesStayReserved() {
        val small = ReturnRecoilPolicy.amplitudeGain(120f, 56f, 1f)
        val large = ReturnRecoilPolicy.amplitudeGain(120f, 400f, 1f)
        assertTrue("幅度倍率随质量单调递增", large > small)
        assertEquals(.8f, ReturnRecoilPolicy.amplitudeGain(10f, 10f, 1f), 1e-4f)
        assertEquals(1.8f, ReturnRecoilPolicy.amplitudeGain(500f, 500f, 1f), 1e-4f)
        val landing = landing(ReturnRecoilEdges(bottom = 240f))
        val plain = ReturnRecoilPolicy.plan(ReturnRecoilLanding(landing.travel, landing.velocity),
            120f, 400f, 1f, freeRoom, squeezeSpring(), floatSpring())
        val heavy = ReturnRecoilPolicy.plan(ReturnRecoilLanding(landing.travel, landing.velocity,
            hasTitle = false, gain = 1.6f), 120f, 400f, 1f, freeRoom, squeezeSpring(), floatSpring())
        assertTrue("同一段落地在更重的控件上压得更深", heavy.squeeze.bottom > plain.squeeze.bottom)
    }

    @Test fun globalStrengthScalesTheLandingAndZeroSuppressesIt() {
        val landing = landing(ReturnRecoilEdges(6f, 4f, 6f, 4f), 30f to 200f)
        fun total(strength: Float) = ReturnRecoilPolicy.plan(landing, 120f, 80f, 1f, freeRoom,
            squeezeSpring(), floatSpring(), strength).let {
            it.squeeze.left + it.squeeze.right + it.squeeze.top + it.squeeze.bottom +
                abs(it.driftX) + abs(it.driftY)
        }
        val normal = total(1f)
        val strong = total(1.5f)
        assertEquals("Zero strength must not deform", 0f, total(0f), .001f)
        assertTrue("Stronger tuning must land deeper: normal=$normal strong=$strong", strong > normal * 1.1f)
    }

    @Test fun aFloatSpendsTheGapBeforeOutwardExpansion() {
        val room = ReturnRecoilEdges(10f, 10f, 10f, 10f)
        val original = ElasticTransform(0f, 0f, 1f, 1f)
        val dragged = pose(ReturnRecoilEdges(0f, 0f, 0f, -30f), 0f, 6f, room, original)
        assertEquals("Drift plus outward expansion may not exceed the neighbour gap",
            10f, bottomShift(original, dragged, 40f, 80f), .001f)
        val sideways = pose(ReturnRecoilEdges(-30f, 0f, 0f, 0f), -6f, 0f, room, original)
        assertEquals("The same budget applies on the left edge",
            -10f, leftShift(original, sideways, 60f), .001f)
    }

    @Test fun depthProjectsIsotropicallyAroundTopCenterWithoutChangingTheRecoilPose() {
        val raw = ElasticTransform(13f, -7f, .91f, 1.08f)
        val depth = ElasticDepthPose(raw)
        val width = 240f
        for (pivotX in listOf(0f, 37f, 120f, 300f)) for (pivotY in listOf(0f, 53f, 180f)) {
            var previousScale = Float.POSITIVE_INFINITY
            repeat(8) { index ->
                val factor = Math.pow(.92, index.toDouble()).toFloat()
                depth.project(width, pivotX, pivotY, factor)
                assertEquals(factor, depth.writtenScaleX / raw.scaleX, .00001f)
                assertEquals(factor, depth.writtenScaleY / raw.scaleY, .00001f)
                assertTrue(depth.writtenScaleX <= previousScale)
                previousScale = depth.writtenScaleX
                // The projected top and horizontal center stay at their original screen positions.
                assertEquals(raw.translationY + pivotY * (1f - raw.scaleY),
                    depth.writtenY + pivotY * (1f - depth.writtenScaleY), .0001f)
                assertEquals(raw.translationX + pivotX + (width / 2f - pivotX) * raw.scaleX,
                    depth.writtenX + pivotX + (width / 2f - pivotX) * depth.writtenScaleX, .0001f)
                assertEquals(raw.translationX, depth.rawX, 0f)
                assertEquals(raw.translationY, depth.rawY, 0f)
                assertEquals(raw.scaleX, depth.rawScaleX, 0f)
                assertEquals(raw.scaleY, depth.rawScaleY, 0f)
            }
        }
    }

    @Test fun depthUpdatesAndRemovalUseTheCurrentRawPoseNotTheInitialRestPose() {
        val depth = ElasticDepthPose(ElasticTransform(0f, 0f, 1f, 1f))
        depth.project(200f, 40f, 70f, .75f)
        depth.record(12f, 38f, .9f, 1.04f) // includes the currently registered layered Y
        depth.project(200f, 40f, 70f)
        assertEquals(.675f, depth.writtenScaleX, .0001f)
        assertEquals(.78f, depth.writtenScaleY, .0001f)
        assertEquals(25.5f, depth.writtenX, .0001f)
        assertEquals(19.8f, depth.writtenY, .0001f)
        repeat(30) { depth.project(200f, 40f, 70f, .75f) }
        assertEquals("Repeated depth writes must not accumulate scale", .675f, depth.writtenScaleX, .0001f)
        depth.project(260f, 130f, 100f, 1f)
        assertEquals(12f, depth.writtenX, 0f)
        assertEquals(38f, depth.writtenY, 0f)
        assertEquals(.9f, depth.writtenScaleX, 0f)
        assertEquals(1.04f, depth.writtenScaleY, 0f)
    }

    @Test fun depthOwnershipUsesTheLastWrittenSnapshotAndTracksEachTakenProperty() {
        val depth = ElasticDepthPose(ElasticTransform(8f, 9f, .9f, 1.1f))
        depth.project(200f, 20f, 60f, .8f)
        val x = depth.writtenX
        val y = depth.writtenY
        val sx = depth.writtenScaleX
        val sy = depth.writtenScaleY
        // A pending geometry/raw update cannot rewrite ownership history before the View write.
        depth.record(10f, 20f, .95f, 1.05f)
        assertEquals(ElasticDepthPose.ALL, depth.ownedProperties(x, y, sx, sy))
        assertEquals(ElasticDepthPose.ALL xor ElasticDepthPose.X, depth.ownedProperties(x + 1f, y, sx, sy))
        assertEquals(ElasticDepthPose.ALL xor ElasticDepthPose.Y, depth.ownedProperties(x, y + 1f, sx, sy))
        assertEquals(ElasticDepthPose.ALL xor ElasticDepthPose.SCALE_X,
            depth.ownedProperties(x, y, depth.rawScaleX, sy))
        assertEquals(ElasticDepthPose.ALL xor ElasticDepthPose.SCALE_Y,
            depth.ownedProperties(x, y, sx, depth.rawScaleY))
        depth.project(320f, 90f, 150f)
        assertEquals(0, depth.ownedProperties(x, y, sx, sy))
        assertEquals(ElasticDepthPose.ALL, depth.ownedProperties(
            depth.writtenX, depth.writtenY, depth.writtenScaleX, depth.writtenScaleY))
    }

    @Test fun invalidDepthCannotExpandInvertOrPoisonTheView() {
        val depth = ElasticDepthPose(ElasticTransform(3f, 4f, .9f, 1.1f))
        for (factor in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, 2f)) {
            depth.project(200f, 40f, 70f, factor)
            assertEquals(1f, depth.factor, 0f)
            assertEquals(depth.rawX, depth.writtenX, 0f)
            assertEquals(depth.rawY, depth.writtenY, 0f)
            assertEquals(depth.rawScaleX, depth.writtenScaleX, 0f)
            assertEquals(depth.rawScaleY, depth.writtenScaleY, 0f)
        }
    }

    @Test fun depthWiringPreservesRawHandoffsAndYieldsWithoutCallbacksOrStrongViewKeys() {
        val source = MotionSource.code(MotionSource.file("ElasticReturnRecoil"))
        val transforms = source.after("internal object ElasticViewTransforms").before("internal class ElasticViewTransformLeases")
        val leases = source.after("internal class ElasticViewTransformLeases").before("internal class ElasticDepthPose")
        val layer = source.after("internal class ElasticDepthLayer").before("internal class ElasticReturnRecoil")
        val driver = source.after("internal class ElasticReturnRecoil private constructor")
        assertTrue(transforms.contains("fun acquireDepth(view: View): ElasticDepthLayer = depths[view]?.takeIf { it.active }"))
        assertFalse(layer.contains("val view: View"))
        for (forbidden in listOf("postFrameCallback", "OnPreDrawListener", "ValueAnimator", "Matrix(", "FloatArray(", "IntArray(")) {
            assertFalse(forbidden, transforms.contains(forbidden) || layer.contains(forbidden))
        }
        assertTrue(driver.contains("leases.acquire(view, owner, ElasticViewTransforms.capture(view))"))
        val acquire = MotionSource.functions(leases, "acquire").single()
        assertTrue(acquire.contains("raw.translationX - it.layeredX, raw.translationY - it.layeredY"))
        val takeover = acquire.after("if (owner.returnRecoil) observed else {").before("return entries.acquire")
        takeover.assertOrdered("yieldDepth(view)", "capture(view)")
        val setFactor = MotionSource.functions(layer, "setFactor").single()
        assertTrue(setFactor.contains("ownsDepth(view, this)") && setFactor.contains("prepare(view) !== this"))
        val withdraw = MotionSource.functions(layer, "withdraw").single()
        assertTrue(withdraw.contains("if (!active) return") && withdraw.contains("active = false"))
        assertFalse(layer.after("fun setFactor").contains("active = true"))
        assertTrue(withdraw.contains("owner.depthTakenProperties or (owned xor ElasticDepthPose.ALL)"))
        assertTrue(withdraw.contains("ElasticViewTransforms.noteDepthTakeover(view, owned xor ElasticDepthPose.ALL)"))
        for (writer in listOf("TextPresser", "Follower")) {
            val body = driver.after("private inner class $writer(").before(if (writer == "TextPresser") "private inner class Follower(" else "companion object")
            assertTrue(body.contains("ElasticViewTransforms.trackDepthOwnership(view)"))
            assertTrue(body.contains("ElasticViewTransforms.untrackDepthOwnership(view, ownership)"))
            assertTrue(body.contains(", ownership)"))
        }
        assertFalse("Auxiliary writers must not hold the View strongly", transforms.contains("WeakReference(view)"))
        for ((property, bit) in listOf("translationX" to "X", "translationY" to "Y", "scaleX" to "SCALE_X", "scaleY" to "SCALE_Y")) {
            assertTrue(withdraw.contains("if (owned and ElasticDepthPose.$bit != 0) view.$property = pose.raw"))
        }
        val restore = MotionSource.functions(transforms, "restore").single()
        assertTrue(restore.contains("leases.owner(view)?.depthTakenProperties"))
        for (property in listOf("X", "Y", "ScaleX", "ScaleY")) assertTrue(restore.contains("if (owns$property)"))
        val releaseDepth = MotionSource.functions(transforms, "releaseDepth").single()
        assertTrue(releaseDepth.contains("if (!ownsDepth(view, layer)) return"))
        assertTrue(releaseDepth.contains("layer.withdraw(view)") && releaseDepth.contains("depths.remove(view)"))
        assertFalse("Depth release removes projection only, not recoil", releaseDepth.contains("cancel"))
        val stop = MotionSource.functions(driver, "stop").single()
        assertTrue(stop.contains("ElasticViewTransforms.restore(view, lease.writtenX + lease.layeredX"))
        assertTrue(stop.contains("lease.original.translationX + lease.layeredX, lease.original.translationY + lease.layeredY"))
        assertFalse(stop.contains("yieldDepth") || stop.contains("releaseDepth"))
        stop.assertOrdered("leases.release(view, lease)", "onPositionChanged(view)")
        val start = MotionSource.functions(driver, "start").single { it.startsWith("fun start()") }
        assertTrue(start.contains("!alive(view) || !translationHolds(view)"))
        start.assertOrdered("!alive(view)", "rebase(view)")
    }

    @Test fun recoilTuningIsGovernedByOneConfigAtEveryEntry() {
        val driver = MotionSource.file("ElasticReturnRecoil")
        val config = MotionSource.file("LumenRecoilConfig")
        val reorder = MotionSource.file("ReorderDepthMotion")
        assertTrue("Every driver creation checks the switch and a zero strength",
            driver.contains("if (!LumenRecoilConfig.enabled || LumenRecoilConfig.strength <= 0f) return null"))
        assertTrue("The landing amplitude comes from the same strength",
            driver.contains("LumenRecoilConfig.strength"))
        assertTrue("Frame stepping comes from the same duration scale",
            driver.contains("LumenRecoilConfig.durationScale"))
        assertTrue("The reorder altitude obeys the same switch, strength and time",
            reorder.contains("if (!LumenRecoilConfig.enabled || LumenRecoilConfig.strength <= 0f)") &&
                reorder.contains("LumenRecoilConfig.durationScale") &&
                reorder.contains("(targetScale - 1f) * strength"))
        assertTrue("Strength and duration clamp on write, NaN falls back to defaults",
            config.contains("value.coerceIn(MIN_STRENGTH, MAX_STRENGTH)") &&
                config.contains("value.coerceIn(MIN_DURATION_SCALE, MAX_DURATION_SCALE)") &&
                config.contains("if (value.isFinite())"))
        assertTrue("Reset restores all three knobs",
            config.contains("fun reset()") && config.contains("durationScale = 1f"))
        assertTrue("换驱动接手时分层位移要带过去，不能掉一帧",
            MotionSource.file("ElasticMotionPolicy").contains("it.layeredX = previous.layeredX") &&
                MotionSource.file("ElasticMotionPolicy").contains("it.layeredY = previous.layeredY"))
        assertTrue("系统关闭动画时排序动效直接落位，不把无穷时间步喂给弹簧",
            reorder.contains("durationScale <= 0f"))
    }

    @Test fun theUnifiedBackendIsTheSingleEntryPoint() {
        val facade = MotionSource.file("LumenRecoil")
        val driver = MotionSource.file("ElasticReturnRecoil")
        assertTrue("公开入口必须落到同一个驱动上", facade.contains("ElasticReturnRecoil.start(view, landing"))
        assertTrue("没有形变时也要能立刻收掉", facade.contains("ElasticReturnRecoil.cancel(view)"))
        assertTrue("姿态交接要保住压缩比例（缩放连续），并用浮移与速度补偿保住局部到屏幕的映射",
            facade.contains("public class RecoilPose(") &&
                driver.contains("pose.driftY + pose.squeezeTop * pose.sourceHeight - top.value") &&
                driver.contains("pose.velocityDriftY + pose.velocityTop * pose.sourceHeight - top.velocity"))
        assertTrue("必须能把一段正在弹的回弹连姿态带动量换到新几何上继续",
            facade.contains("public fun resume(") && facade.contains("ElasticReturnRecoil.resume(") &&
                driver.contains("driver.pressed = true") && driver.contains("driver.release()"))
        assertTrue("预压必须从接手的姿态过渡过去，直接覆盖会让落地窗口一开就归零",
            driver.contains("private val base = ReturnRecoilState().also { it.copyFrom(state) }") &&
                driver.contains("base.left.value * fade + peak.left * shape"))
        assertTrue("驱动必须实现公开会话，外部只认接口",
            driver.contains("View.OnAttachStateChangeListener, RecoilSession"))
        assertTrue("位移只叠加登记过的分层通道，姿态叠在它上面",
            driver.contains("val externalX = lease.layeredX") &&
                driver.contains("val externalY = lease.layeredY") &&
                driver.contains("ElasticViewTransforms.write(view, pose.translationX + externalX, pose.translationY + externalY,") &&
                MotionSource.file("SectionExpansionController").contains("lease.recordLayeredY("))
        assertTrue("绝对平移动画一写进来就让位，只归还仍持有的缩放",
            driver.contains("private fun translationHolds") &&
                driver.contains("if (!translationHolds(view))") &&
                driver.contains("ElasticViewTransforms.restore(view, lease.writtenX + lease.layeredX, lease.writtenY + lease.layeredY,") &&
                MotionSource.file("ElasticMotionPolicy").contains("internal fun recordLayeredY("))
        assertTrue("重排不算退出理由：几何变了先把姿态换算到新几何再续跑（并行、可打断）",
            driver.contains("if (!geometryHolds(view)) rebase(view)") &&
                driver.contains("private fun rebase(view: View)") &&
                driver.contains("target.driftY.value += topOld - target.top.value") &&
                driver.contains("target.driftY.velocity += velocityTopOld - target.top.velocity"))
        assertTrue("显式带来的姿态优先于上一位占用者的原值",
            driver.contains("val previousState = seed ?: previous?.state"))
        assertTrue("落地描述是公开词汇，接入方自己就能构造",
            MotionSource.file("ReturnRecoilPolicy").contains("public class ReturnRecoilLanding(") &&
                MotionSource.file("ReturnRecoilPolicy").contains("public data class ReturnRecoilEdges("))
    }

    @Test fun sourceSqueezeStartsBeforeWindowTeardownAndLeavesIndependentAnimatorsAlone() {
        val driver = MotionSource.file("ElasticReturnRecoil").after("internal class ElasticReturnRecoil private constructor")
        for (forbidden in listOf("view.animate()", "view.alpha =", "setOnTouchListener", "setOnClickListener")) {
            assertFalse(forbidden, driver.contains(forbidden))
        }
        assertTrue(driver.contains("ElasticViewTransforms.scalesMatch(view, lease.writtenScaleX, lease.writtenScaleY)"))
        assertTrue(driver.contains("ReturnRecoilPolicy.plan(landing, width, height, density, room, spring, driftSpring,") &&
            driver.contains("LumenRecoilConfig.strength"))
        assertTrue(driver.contains("ReturnRecoilPolicy.withinBudget(planned,"))
        assertTrue(driver.contains("ReturnRecoilPolicy.rampRelease(seconds, rampTau)"))
        assertTrue(driver.contains("outwardRoom(view, room)"))
        assertTrue(driver.contains("ElasticMotionGroupPolicy.neighborGaps("))
        assertTrue(driver.contains("safetySettleMillis(driftSpring)"))
        assertTrue(driver.contains("removeFrameCallback(this)"))
        assertTrue(driver.contains("removeOnAttachStateChangeListener(this)"))
        assertTrue(driver.contains("fun follow(view: View)"))
        assertTrue(driver.contains("landing: ReturnRecoilLanding"))
        assertTrue(driver.contains("ReturnRecoilPolicy.springFor(width, height, density, baseSpring)"))
        assertTrue(driver.contains("ReturnRecoilPolicy.rampTau(width, height, density)"))
        assertTrue(driver.contains("ReturnRecoilPolicy.restTolerance(width, height, density)"))
        assertTrue(driver.contains("spring: LumenSpringSpec = ReturnRecoilPolicy.LANDING_SPRING"))
        assertTrue(driver.contains("fun pressTextsIn(container: View)"))
        assertTrue(driver.contains("textPressers[index].apply(depth)"))
        assertTrue(driver.contains("textPressers[index].restore()"))
        val press = MotionSource.functions(driver, "press").single()
        assertTrue("A pressed control must be seekable in both directions", press.contains("if (stopped || released) return"))
        assertTrue("按压每次最多推进一半，没走完由帧回调补齐",
            press.contains("pressTarget = progress.coerceIn(0f, 1f)") &&
                press.contains("applyPressStep()") && press.contains("if (pressApplied != pressTarget) schedulePressRamp()"))
        val pressStep = MotionSource.functions(driver, "applyPressStep").single()
        assertTrue(pressStep.contains("val shape = clamped * clamped"))
        assertTrue("预压从接手的姿态过渡到本段落地的姿态，不覆盖",
            pressStep.contains("val fade = 1f - shape") &&
                pressStep.contains("state.left.value = base.left.value * fade + peak.left * shape"))
        assertTrue(pressStep.contains("state.left.velocity = base.left.velocity * fade + peak.left * slope"))
        assertTrue(pressStep.contains("state.clearPending()"))
        assertTrue("Two presses inside one frame must not explode the slope", pressStep.contains("PRESS_RATE_LIMIT"))
        assertTrue("一次跨过整个窗口的按压必须分帧长出来，不能单帧到位",
            pressStep.contains("PRESS_STEP_LIMIT") && pressStep.contains("pressApplied + (pressTarget - pressApplied)"))
        val release = MotionSource.functions(driver, "release").single()
        assertTrue("Without a press phase the landing ramps in", release.contains("if (!pressed)"))
        assertTrue("按压还没走完时放手先等补帧完成，交棒仍从完整的按压姿态出发",
            release.contains("if (pressed && pressApplied != pressTarget)") &&
                release.contains("releasePending = true") && release.contains("schedulePressRamp()"))
        assertTrue("接手时按压进度记为走完，不再补冲量", driver.contains("driver.pressApplied = 1f"))
        assertTrue(release.contains("state.pendingLeft += plan.squeeze.left"))
        assertTrue("A pressed hand-over may only spend the remaining budget",
            release.contains("ReturnRecoilPolicy.velocityGain("))
        assertTrue("The text depth follows the compression the landing spends, not its velocity",
            release.contains("/ rate /"))
        assertTrue(release.contains("start()"))
        val frame = MotionSource.functions(driver, "doFrame").single()
        assertTrue("帧回调在放手前只补按压，补完才交棒",
            frame.contains("if (!released) {") && frame.contains("applyPressStep()") &&
                frame.contains("if (releasePending) {") && frame.contains("release()"))
        val step = MotionSource.functions(driver, "step").single()
        assertTrue("The landing is over only once the frame and the text have both come to rest",
            step.contains("!(state.settled(tolerance) && textSettled)"))
        assertTrue("The text axis is a scale, so it needs its own rest tolerance",
            step.contains("textAxis.atRest(0f, TEXT_REST_TOLERANCE)"))
        val handOver = driver.after("private fun start() {").before("private fun step(")
        assertTrue("The hand-over frame must already show motion", handOver.contains("if (!step(frame))"))
        assertTrue("The first step obeys the same global time scale as the loop",
            handOver.contains("LumenRecoilConfig.durationScale"))
        assertTrue(handOver.contains("apply()"))
        assertTrue(driver.contains("fun calm()"))
        assertTrue("被接管或已收尾的驱动不能再被 calm 唤醒去覆盖新写入者",
            driver.contains("override fun calm() {") &&
                driver.contains("if (stopped) return"))
        assertTrue("裁剪占用必须按登记过的视图交还：layers 列表被清空后仍要能释放，否则定界永久停在旧高度",
            MotionSource.file("SectionExpansionController").contains("private val clipOwned = ArrayList<View>") &&
                MotionSource.file("SectionExpansionController").contains("if (clipOwned.isNotEmpty())") &&
                MotionSource.file("SectionExpansionController").contains("if (clipActive) clearClip()"))
        val controller = MotionSource.file("ContainerMorphController")
        assertTrue(controller.contains("driver.pressTextsIn(entry)"))
        val finish = controller.after("private fun finishAfterMotion()").before("private fun resetRecoilMomentum(")
        finish.assertOrdered("startSourceRecoil()?.release()", "host.postOnAnimation")
        val apply = controller.after("private fun applyMotionExpansion(").before("private fun completeExpandedMotion(")
        assertTrue(apply.contains("startSourceRecoil()?.press("))
        assertEquals(.1f, ReturnRecoilPolicy.PRE_CONTACT_EXPANSION, 0f)
        assertTrue(controller.contains("ReturnRecoilLanding(travel, velocities,"))
        assertTrue(controller.contains("driver.follow(host.flyingTitle)"))
        assertTrue(controller.contains("sourceRecoil?.calm()"))
        val close = MotionSource.functions(controller, "requestClose").single()
        assertTrue("A released gesture carries its own speed into the close",
            close.contains("val retarget = InterruptibleMotionPolicy.preserveFrame(motionState)"))
        assertFalse(close.contains("&& !interactiveCommit"))
        val title = MotionSource.functions(MotionSource.file("ModalTitleMotion"), "landingTravel").single()
        assertTrue("The closing journey runs from the page title back to the source row",
            title.contains("out[0] = startX - endX") && title.contains("out[1] = startBaseline - endBaseline"))
    }

    private fun travelOf(collapsed: MotionRect): ReturnRecoilEdges = ReturnRecoilEdges(
        collapsed.left - window.left, collapsed.top - window.top,
        window.right - collapsed.right, window.bottom - collapsed.bottom)

    private fun landing(travel: ReturnRecoilEdges, title: Pair<Float, Float>? = null, rate: Float = .78f) =
        ReturnRecoilLanding(travel, ReturnRecoilEdges(travel.left * rate, travel.top * rate,
            travel.right * rate, travel.bottom * rate), title?.first ?: 0f, title?.second ?: 0f, title != null)

    private fun squeezeSpring() = ReturnRecoilPolicy.springFor(120f, 80f, 1f, ReturnRecoilPolicy.LANDING_SPRING)

    private fun floatSpring() = ReturnRecoilPolicy.springFor(120f, 80f, 1f, ReturnRecoilPolicy.DRIFT_SPRING)

    private fun plan(landing: ReturnRecoilLanding) =
        ReturnRecoilPolicy.plan(landing, 120f, 80f, 1f, freeRoom, squeezeSpring(), floatSpring())

    private class Landing(plan: ReturnRecoilPlan, private val spring: LumenSpringSpec, private val hz: Int,
                          width: Float = 120f, height: Float = 80f, density: Float = 1f) {
        private val effective = ReturnRecoilPolicy.springFor(width, height, density, spring)
        private val effectiveFloat = ReturnRecoilPolicy.springFor(width, height, density, ReturnRecoilPolicy.DRIFT_SPRING)
        private val tau = ReturnRecoilPolicy.rampTau(width, height, density)
        val state = ReturnRecoilState().apply {
            pendingLeft = plan.squeeze.left
            pendingTop = plan.squeeze.top
            pendingRight = plan.squeeze.right
            pendingBottom = plan.squeeze.bottom
            pendingDriftX = plan.driftX
            pendingDriftY = plan.driftY
        }
        private val seconds = 1f / hz
        var lastRelease = 0f
            private set

        fun step() {
            val release = ReturnRecoilPolicy.rampRelease(seconds, tau)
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
            state.left.advance(seconds, 0f, effective.stiffness, effective.dampingRatio)
            state.top.advance(seconds, 0f, effective.stiffness, effective.dampingRatio)
            state.right.advance(seconds, 0f, effective.stiffness, effective.dampingRatio)
            state.bottom.advance(seconds, 0f, effective.stiffness, effective.dampingRatio)
            state.driftX.advance(seconds, 0f, effectiveFloat.stiffness, effectiveFloat.dampingRatio)
            state.driftY.advance(seconds, 0f, effectiveFloat.stiffness, effectiveFloat.dampingRatio)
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
