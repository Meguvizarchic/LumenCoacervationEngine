// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.motion

import com.lumen.coacervation.engine.interaction.ElasticTransform
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sqrt
import kotlin.math.tanh

/** 落地四条边各自的行程与速度（px / px·s⁻¹）；也用作策略内部的输出缓冲。 */
public data class ReturnRecoilEdges(
    var left: Float = 0f,
    var top: Float = 0f,
    var right: Float = 0f,
    var bottom: Float = 0f
)

internal class ReturnRecoilPose {
    var translationX = 0f
    var translationY = 0f
    var scaleX = 1f
    var scaleY = 1f
}

/** Landing plan: inward squeeze speeds, a positional float and the room each side may expand into. */
internal class ReturnRecoilPlan(
    val squeeze: ReturnRecoilEdges,
    val driftX: Float,
    val driftY: Float,
    val room: ReturnRecoilEdges
)

/**
 * 落到控件上的东西：四条边各自走了多远、到达时多快，以及标题自己走了多远。
 * 行程决定控件让位多少；到达速度只做缩放，快落更重、慢落也不会变成没有。
 *
 * 这是 [LumenRecoil] 的输入：收回链路用它描述"表面从哪儿收回来"，手风琴用它描述
 * "内容折叠后落在标题行上"。
 */
public class ReturnRecoilLanding(
    val travel: ReturnRecoilEdges,
    val velocity: ReturnRecoilEdges,
    val titleTravelX: Float = 0f,
    val titleTravelY: Float = 0f,
    val hasTitle: Boolean = false,
    /** 幅度倍率：接入方按自己的"质量"（面积）加权，大控件压得更深；[LumenRecoilConfig.strength] 会再乘一次。 */
    val gain: Float = 1f
)

internal class ReturnRecoilMomentum {
    private var lastLeft = 0f
    private var lastTop = 0f
    private var lastRight = 0f
    private var lastBottom = 0f
    private var lastTime = -1L
    private val speed = ReturnRecoilEdges()

    fun reset(left: Float, top: Float, right: Float, bottom: Float, now: Long) {
        lastLeft = left
        lastTop = top
        lastRight = right
        lastBottom = bottom
        lastTime = now
        speed.left = 0f
        speed.top = 0f
        speed.right = 0f
        speed.bottom = 0f
    }

    fun reset(collapsed: MotionRect, expanded: MotionRect, expansion: Float, now: Long) {
        reset(collapsed.left + (expanded.left - collapsed.left) * expansion,
            collapsed.top + (expanded.top - collapsed.top) * expansion,
            collapsed.right + (expanded.right - collapsed.right) * expansion,
            collapsed.bottom + (expanded.bottom - collapsed.bottom) * expansion, now)
    }

    fun sample(left: Float, top: Float, right: Float, bottom: Float, now: Long) {
        val elapsed = now - lastTime
        if (elapsed < 0L) return
        if (lastTime < 0L || elapsed > 100L) {
            reset(left, top, right, bottom, now)
            return
        }
        if (elapsed > 0L) {
            val retained = exp(-elapsed / MEMORY_MILLIS)
            val factor = 1000f / elapsed
            speed.left = filtered(speed.left, (left - lastLeft) * factor, retained)
            speed.top = filtered(speed.top, (top - lastTop) * factor, retained)
            speed.right = filtered(speed.right, (lastRight - right) * factor, retained)
            speed.bottom = filtered(speed.bottom, (lastBottom - bottom) * factor, retained)
        }
        lastLeft = left
        lastTop = top
        lastRight = right
        lastBottom = bottom
        lastTime = now
    }

    fun velocities(now: Long, durationScale: Float = 1f): ReturnRecoilEdges {
        val retained = if (lastTime < 0L || now < lastTime) 0f
            else exp(-(now - lastTime) / MEMORY_MILLIS) * durationScale
        return ReturnRecoilEdges(speed.left * retained, speed.top * retained,
            speed.right * retained, speed.bottom * retained)
    }

    private fun filtered(previous: Float, current: Float, retained: Float): Float =
        if (current < 0f) 0f else previous * retained + current * (1f - retained)

    private companion object {
        const val MEMORY_MILLIS = 50f
    }
}

internal object ReturnRecoilPolicy {
    const val ARRIVAL_SLOPE = .25f

    /**
     * Landing momentum is released over a few frames instead of as an instantaneous kick:
     * the control accelerates from rest, so the collapse flows into the rebound.
     */
    const val RAMP_TAU_SECONDS = .04f

    /** The surface starts dissolving at this expansion; the control already gives way from here. */
    const val PRE_CONTACT_EXPANSION = .1f

    /** The landing amount weighs the four border edges and the title equally as two groups. */
    private const val BORDER_SHARE = .5f
    private const val TITLE_SHARE = .5f
    /** A border side or a title that travelled this many control lengths is already close to saturated. */
    private const val BORDER_DISTANCE_SCALE = 1.5f
    private const val TITLE_DISTANCE_SCALE = 1.5f
    /** Arrival rate of a standard timed close (0.25 slope over 320ms), in px/s per px. */
    private const val REFERENCE_LANDING_RATE = .78f
    private const val TITLE_TRAVEL_EPSILON = 1f
    /** The title's journey is compressed by this power before it becomes a direction. */
    private const val TITLE_TRAVEL_COMPRESSION = .4f
    /** The control mostly deforms; it only floats a little, or the motion reads as sliding and gets tiring. */
    private const val DRIFT_LIMIT_DP = 3f
    private const val DRIFT_LIMIT_FRACTION = .035f
    /** How one-sided the incoming edges must be before the float reaches most of its budget. */
    private const val DRIFT_SKEW = .3f

    /** The squeeze spring of a landing; a little slower than the long-press spring, so it reads. */
    val LANDING_SPRING: LumenSpringSpec = LumenSpringSpec.ofResponseBounce(.42f, .3f)

    /** The float settles slower and softer than the squeeze, so the two do not end together. */
    val DRIFT_SPRING: LumenSpringSpec = LumenSpringSpec.ofResponseBounce(.72f, .25f)

    /** Text on the control is pressed on its own curve, a little behind the frame around it. */
    val TEXT_SPRING: LumenSpringSpec = LumenSpringSpec.ofResponseBounce(.5f, .2f)
    private const val TEXT_DEPTH_SHARE = .03f

    /** A typical full-width row is the reference mass; icons are light, cards and panels are heavy. */
    private const val REFERENCE_AREA_DP2 = 360f * 96f
    /** A small control keeps the reference timing; only a larger one takes longer. */
    private const val MIN_MASS = 1f
    private const val MAX_MASS = 6f
    private const val FREQUENCY_EXPONENT = .4f
    private const val RAMP_EXPONENT = .25f
    /** The surface lands on the control like something falling onto it: it is pressed into the page. */
    private const val DEPTH_SHARE = .035f
    /** 幅度倍率随质量变化的区间：轻控件 0.8 倍，重控件 1.8 倍。 */
    private const val MIN_GAIN = .8f
    private const val MAX_GAIN = 1.8f
    /** A heavier control settles with less wobble; a light one keeps its bounce. */
    private const val DAMPING_EXPONENT = .1f
    private const val REST_FRACTION = .0006f
    private const val REST_MIN_DP = .025f
    private const val REST_MAX_DP = .1f

    /** Relative mass of the control, from its area: a heavier control has more inertia. */
    fun mass(width: Float, height: Float, density: Float): Float {
        if (!width.isFinite() || !height.isFinite() || !density.isFinite() ||
            width <= 0f || height <= 0f || density <= 0f) return 1f
        return (width * height / (density * density * REFERENCE_AREA_DP2)).coerceIn(MIN_MASS, MAX_MASS)
    }

    /** The same spring on a heavier control is slower and settles with less wobble. */
    fun springFor(width: Float, height: Float, density: Float, base: LumenSpringSpec): LumenSpringSpec {
        val inertia = mass(width, height, density)
        return LumenSpringSpec((base.stiffness / inertia.pow(FREQUENCY_EXPONENT * 2f))
            .coerceIn(LumenSpringSpec.MIN_STIFFNESS, LumenSpringSpec.MAX_STIFFNESS),
            (base.dampingRatio * inertia.pow(DAMPING_EXPONENT))
                .coerceIn(LumenSpringSpec.MIN_DAMPING_RATIO, LumenSpringSpec.MAX_DAMPING_RATIO))
    }

    /**
     * The motion is over once what is left is imperceptible for this control: a larger control
     * stops at a proportionally larger residual instead of creeping for a long time below a pixel.
     */
    fun restTolerance(width: Float, height: Float, density: Float): Float {
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        if (!width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f) return REST_MIN_DP * safeDensity
        return (minOf(width, height) * REST_FRACTION).coerceIn(REST_MIN_DP * safeDensity, REST_MAX_DP * safeDensity)
    }

    fun rampTau(width: Float, height: Float, density: Float): Float =
        RAMP_TAU_SECONDS * mass(width, height, density).pow(RAMP_EXPONENT)

    /**
     * 幅度倍率：和 [springFor] 同源于质量——控件越大惯量越大，同一段落地的让位量也越深；
     * 小控件落在下界附近，保持克制。
     */
    fun amplitudeGain(width: Float, height: Float, density: Float): Float {
        val span = ((mass(width, height, density) - MIN_MASS) / (MAX_MASS - MIN_MASS)).coerceIn(0f, 1f)
        return MIN_GAIN + (MAX_GAIN - MIN_GAIN) * span
    }

    fun compressionLimit(size: Float, density: Float): Float = minOf(18f * density, size * .12f)

    fun driftLimit(width: Float, height: Float, density: Float): Float =
        minOf(DRIFT_LIMIT_DP * density, minOf(width, height) * DRIFT_LIMIT_FRACTION)

    fun rampRelease(seconds: Float, tauSeconds: Float = RAMP_TAU_SECONDS): Float =
        if (seconds <= 0f || !seconds.isFinite() || tauSeconds <= 0f) 0f else 1f - exp(-seconds / tauSeconds)

    /**
     * The surface lands on the control. How far each border side and the title travelled decides
     * how much the control gives way: every side and the title bring their own amount, measured in
     * control lengths, and the landing amount is their weighted sum. The direction comes from the
     * title's own translation (compressed, so a sideways offset survives a long vertical flight):
     * the sides facing the incoming title give way first, so the control squashes toward where the
     * title came from instead of sliding. A title that did not travel leaves the direction to the
     * border. Room that is missing for the float turns into extra squeeze on the leading side.
     * [strength] is the global amplitude multiplier ([LumenRecoilConfig.strength]); it multiplies
     * the caller's mass gain, while the compression and drift budgets still cap the result.
     */
    fun plan(landing: ReturnRecoilLanding, width: Float, height: Float, density: Float,
             room: ReturnRecoilEdges, spring: LumenSpringSpec,
             driftSpring: LumenSpringSpec = DRIFT_SPRING,
             strength: Float = 1f): ReturnRecoilPlan {
        val available = ReturnRecoilEdges(room.left.coerceAtLeast(0f), room.top.coerceAtLeast(0f),
            room.right.coerceAtLeast(0f), room.bottom.coerceAtLeast(0f))
        val travel = landing.travel
        val velocity = landing.velocity
        if (!width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f ||
            !density.isFinite() || density <= 0f ||
            !travel.left.isFinite() || !travel.top.isFinite() ||
            !travel.right.isFinite() || !travel.bottom.isFinite() ||
            !velocity.left.isFinite() || !velocity.top.isFinite() ||
            !velocity.right.isFinite() || !velocity.bottom.isFinite() ||
            !landing.titleTravelX.isFinite() || !landing.titleTravelY.isFinite()) {
            return ReturnRecoilPlan(ReturnRecoilEdges(), 0f, 0f, available)
        }
        val squeezeRate = velocityPerPixel(spring)
        val xBudget = compressionLimit(width, density) * squeezeRate
        val yBudget = compressionLimit(height, density) * squeezeRate
        val left = travel.left.coerceAtLeast(0f)
        val right = travel.right.coerceAtLeast(0f)
        val top = travel.top.coerceAtLeast(0f)
        val bottom = travel.bottom.coerceAtLeast(0f)
        val travelSum = left + right + top + bottom
        val velocitySum = velocity.left.coerceAtLeast(0f) + velocity.right.coerceAtLeast(0f) +
            velocity.top.coerceAtLeast(0f) + velocity.bottom.coerceAtLeast(0f)
        val rate = if (travelSum > 0f) velocitySum / travelSum else 0f
        val speed = if (rate > 0f) (rate / REFERENCE_LANDING_RATE).coerceIn(.6f, 1.6f) else 1f
        val borderAmount = (amount(left, width) + amount(right, width) +
            amount(top, height) + amount(bottom, height)) * .25f
        val borderWeight = if (landing.hasTitle) BORDER_SHARE else 1f
        val titleWeight = if (landing.hasTitle) TITLE_SHARE else 0f
        val titleLength = hypot(landing.titleTravelX, landing.titleTravelY)
        val titleAmount = if (landing.hasTitle) {
            tanh(titleLength / minOf(width, height) / TITLE_DISTANCE_SCALE)
        } else 0f
        val energy = (borderWeight * borderAmount + titleWeight * titleAmount) * speed
        var directionX = 0f
        var directionY = 0f
        if (landing.hasTitle && titleLength > TITLE_TRAVEL_EPSILON) {
            val compressedX = sign(landing.titleTravelX) * compressed(abs(landing.titleTravelX))
            val compressedY = sign(landing.titleTravelY) * compressed(abs(landing.titleTravelY))
            val length = hypot(compressedX, compressedY)
            directionX = compressedX / length
            directionY = compressedY / length
        }
        val horizontalTravel = left + right
        val verticalTravel = top + bottom
        val borderX = amount(horizontalTravel, width)
        val borderY = amount(verticalTravel, height)
        val partLeft = borderWeight * borderX * share(left, horizontalTravel) +
            titleWeight * titleAmount * maxOf(0f, directionX)
        val partRight = borderWeight * borderX * share(right, horizontalTravel) +
            titleWeight * titleAmount * maxOf(0f, -directionX)
        val partTop = borderWeight * borderY * share(top, verticalTravel) +
            titleWeight * titleAmount * maxOf(0f, directionY)
        val partBottom = borderWeight * borderY * share(bottom, verticalTravel) +
            titleWeight * titleAmount * maxOf(0f, -directionY)
        // 接入方的质量倍率 × 全局强度；预算与限幅照旧，强度只改变分配的深度。
        val gain = (if (landing.gain.isFinite()) landing.gain.coerceIn(.1f, 3f) else 1f) *
            (if (strength.isFinite()) strength.coerceIn(0f, 3f) else 1f)
        var squeezeLeft = partLeft * xBudget * speed * gain
        var squeezeRight = partRight * xBudget * speed * gain
        var squeezeTop = partTop * yBudget * speed * gain
        var squeezeBottom = partBottom * yBudget * speed * gain
        // The surface falls onto the control from above: the whole control is pressed into the
        // page by the same share, on top of the directional squeeze.
        val depth = DEPTH_SHARE * energy * squeezeRate * gain
        squeezeLeft += depth * width * .5f
        squeezeRight += depth * width * .5f
        squeezeTop += depth * height * .5f
        squeezeBottom += depth * height * .5f
        val budget = driftLimit(width, height, density)
        val driftRate = velocityPerPixel(driftSpring)
        val floatEnergy = energy * gain
        val horizontal: Drift
        val vertical: Drift
        if (directionX != 0f || directionY != 0f) {
            horizontal = fixed(budget * floatEnergy * abs(directionX), directionX,
                available.left, available.right, driftRate)
            vertical = fixed(budget * floatEnergy * abs(directionY), directionY,
                available.top, available.bottom, driftRate)
        } else {
            horizontal = skewed(squeezeLeft - squeezeRight, squeezeLeft + squeezeRight, floatEnergy, budget,
                available.left, available.right, driftRate)
            vertical = skewed(squeezeTop - squeezeBottom, squeezeTop + squeezeBottom, floatEnergy, budget,
                available.top, available.bottom, driftRate)
        }
        if (horizontal.blocked > 0f) {
            if (horizontal.velocity > 0f) squeezeRight += horizontal.blocked * squeezeRate
            else squeezeLeft += horizontal.blocked * squeezeRate
        }
        if (vertical.blocked > 0f) {
            if (vertical.velocity > 0f) squeezeBottom += vertical.blocked * squeezeRate
            else squeezeTop += vertical.blocked * squeezeRate
        }
        if (squeezeLeft + squeezeRight > xBudget) {
            val scale = xBudget / (squeezeLeft + squeezeRight)
            squeezeLeft *= scale
            squeezeRight *= scale
        }
        if (squeezeTop + squeezeBottom > yBudget) {
            val scale = yBudget / (squeezeTop + squeezeBottom)
            squeezeTop *= scale
            squeezeBottom *= scale
        }
        return ReturnRecoilPlan(ReturnRecoilEdges(squeezeLeft, squeezeTop, squeezeRight, squeezeBottom),
            horizontal.velocity, vertical.velocity, available)
    }

    /** The landing speed that produces one pixel of peak compression on this spring. */
    fun landingRate(spring: LumenSpringSpec): Float = velocityPerPixel(spring)

    /** How deep the text is pressed, relative to the landing amount (0..1). */
    fun textDepth(landingAmount: Float): Float =
        if (!landingAmount.isFinite()) 0f else TEXT_DEPTH_SHARE * landingAmount.coerceIn(0f, 1f)

    /** A hand-over velocity may only spend the elastic energy the compression budget still has. */
    fun velocityGain(position: Float, totalVelocity: Float, limit: Float, spring: LumenSpringSpec): Float {
        if (position == 0f || totalVelocity <= 0f) return 1f
        val speedLimit = sqrt(spring.stiffness * (limit * limit - position * position).coerceAtLeast(0f))
        return (speedLimit / totalVelocity).coerceAtMost(1f)
    }

    /** A second landing on an already compressed control may only spend the remaining budget. */
    fun withinBudget(plan: ReturnRecoilPlan, compressionX: Float, compressionY: Float,
                     width: Float, height: Float, density: Float, spring: LumenSpringSpec): ReturnRecoilPlan {
        if (compressionX == 0f && compressionY == 0f) return plan
        val x = velocityGain(compressionX, plan.squeeze.left + plan.squeeze.right,
            compressionLimit(width, density), spring)
        val y = velocityGain(compressionY, plan.squeeze.top + plan.squeeze.bottom,
            compressionLimit(height, density), spring)
        return ReturnRecoilPlan(ReturnRecoilEdges(plan.squeeze.left * x, plan.squeeze.top * y,
            plan.squeeze.right * x, plan.squeeze.bottom * y), plan.driftX, plan.driftY, plan.room)
    }

    fun transform(width: Float, height: Float, pivotX: Float, pivotY: Float,
                  original: ElasticTransform, insets: ReturnRecoilEdges, driftX: Float, driftY: Float,
                  room: ReturnRecoilEdges, out: ReturnRecoilPose) {
        if (!width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f ||
            !driftX.isFinite() || !driftY.isFinite()
        ) {
            out.scaleX = original.scaleX
            out.scaleY = original.scaleY
            out.translationX = original.translationX
            out.translationY = original.translationY
            return
        }
        // 浮移先花掉可用空间，外扩只能用剩下的部分：两段峰值叠加时也不能越过邻居或父级内缘。
        val left = pinned(insets.left, remaining(room.left, -driftX), original.scaleX)
        val top = pinned(insets.top, remaining(room.top, -driftY), original.scaleY)
        val right = pinned(insets.right, remaining(room.right, driftX), original.scaleX)
        val bottom = pinned(insets.bottom, remaining(room.bottom, driftY), original.scaleY)
        val compressionX = (left + right) / width
        val compressionY = (top + bottom) / height
        out.scaleX = original.scaleX * (1f - compressionX)
        out.scaleY = original.scaleY * (1f - compressionY)
        out.translationX = original.translationX + driftX + original.scaleX * (left - pivotX * compressionX)
        out.translationY = original.translationY + driftY + original.scaleY * (top - pivotY * compressionY)
    }

    private fun amount(distance: Float, extent: Float): Float =
        if (extent > 0f) tanh(distance / extent / BORDER_DISTANCE_SCALE) else 0f

    private fun share(part: Float, total: Float): Float = if (total > 0f) part / total else .5f

    private fun compressed(distance: Float): Float =
        distance.toDouble().pow(TITLE_TRAVEL_COMPRESSION.toDouble()).toFloat()

    private fun pinned(inset: Float, room: Float, scale: Float): Float =
        if (scale > 0f && room.isFinite()) inset.coerceAtLeast(-room / scale) else inset

    /** 一侧剩余的外扩空间：浮移朝这一侧移动时先把它用掉。 */
    private fun remaining(room: Float, drift: Float): Float =
        if (!room.isFinite() || !drift.isFinite()) room
        else (room - drift.coerceAtLeast(0f)).coerceAtLeast(0f)

    private class Drift(val velocity: Float, val blocked: Float)

    /** A known amplitude along [direction]; whatever the room cannot take becomes leading-side squeeze. */
    private fun fixed(amplitude: Float, direction: Float, roomNegative: Float, roomPositive: Float, rate: Float): Drift {
        if (amplitude <= 0f || direction == 0f || rate <= 0f) return Drift(0f, 0f)
        val granted = amplitude.coerceAtMost(if (direction > 0f) roomPositive else roomNegative)
        return Drift(if (direction > 0f) granted * rate else -granted * rate, amplitude - granted)
    }

    private fun skewed(imbalance: Float, total: Float, energy: Float, budget: Float,
                       roomNegative: Float, roomPositive: Float, rate: Float): Drift {
        if (total <= 0f || budget <= 0f || rate <= 0f || energy <= 0f) return Drift(0f, 0f)
        val amplitude = budget * energy * tanh(abs(imbalance) / total / DRIFT_SKEW)
        val granted = amplitude.coerceAtMost(if (imbalance > 0f) roomPositive else roomNegative)
        return Drift(if (imbalance > 0f) granted * rate else -granted * rate, amplitude - granted)
    }

    private fun velocityPerPixel(spring: LumenSpringSpec): Float {
        val damping = spring.dampingRatio
        return sqrt(spring.stiffness) / exp(-damping * acos(damping) / sqrt(1f - damping * damping))
    }
}
