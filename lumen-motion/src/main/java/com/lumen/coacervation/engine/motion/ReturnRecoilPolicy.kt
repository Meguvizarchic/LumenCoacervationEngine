package com.lumen.coacervation.engine.motion

import com.lumen.coacervation.engine.interaction.ElasticTransform
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.math.tanh

internal data class ReturnRecoilEdges(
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

/** Landing plan: inward squeeze speeds, a positional drift and the room each side may expand into. */
internal class ReturnRecoilPlan(
    val squeeze: ReturnRecoilEdges,
    val driftX: Float,
    val driftY: Float,
    val room: ReturnRecoilEdges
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
    const val RAMP_TAU_SECONDS = .032f

    private const val DRIFT_TO_SQUEEZE = .35f
    private const val DRIFT_LIMIT_DP = 12f
    private const val DRIFT_LIMIT_FRACTION = .14f
    /** How one-sided the incoming edges must be before the drift reaches most of its budget. */
    private const val DRIFT_SKEW = .3f

    /** The drift floats back on a slower, softer spring than the squeeze. */
    val DRIFT_SPRING: LumenSpringSpec = LumenSpringSpec.ofResponseBounce(.48f, .2f)

    fun impulse(velocity: ReturnRecoilEdges, width: Float, height: Float, density: Float,
                spring: LumenSpringSpec): ReturnRecoilEdges {
        if (!width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f ||
            !density.isFinite() || density <= 0f ||
            !velocity.left.isFinite() || !velocity.top.isFinite() ||
            !velocity.right.isFinite() || !velocity.bottom.isFinite()) return ReturnRecoilEdges()
        val left = velocity.left.coerceAtLeast(0f)
        val top = velocity.top.coerceAtLeast(0f)
        val right = velocity.right.coerceAtLeast(0f)
        val bottom = velocity.bottom.coerceAtLeast(0f)
        val rate = velocityPerPixel(spring)
        val xGain = impulseGain(left, right, compressionLimit(width, density) * rate)
        val yGain = impulseGain(top, bottom, compressionLimit(height, density) * rate)
        return ReturnRecoilEdges(left * xGain, top * yGain, right * xGain, bottom * yGain)
    }

    fun compressionLimit(size: Float, density: Float): Float = minOf(18f * density, size * .12f)

    fun driftLimit(width: Float, height: Float, density: Float): Float =
        minOf(DRIFT_LIMIT_DP * density, minOf(width, height) * DRIFT_LIMIT_FRACTION)

    fun retargetImpulse(impulse: ReturnRecoilEdges, compressionX: Float, compressionY: Float,
                        width: Float, height: Float, density: Float, spring: LumenSpringSpec): ReturnRecoilEdges {
        if (compressionX == 0f && compressionY == 0f) return impulse
        fun gain(position: Float, totalVelocity: Float, limit: Float): Float {
            if (position == 0f || totalVelocity <= 0f) return 1f
            // The remaining elastic-energy budget bounds a kick from an already compressed pose.
            val speedLimit = sqrt(spring.stiffness * (limit * limit - position * position).coerceAtLeast(0f))
            return (speedLimit / totalVelocity).coerceAtMost(1f)
        }
        val x = gain(compressionX, impulse.left + impulse.right, compressionLimit(width, density))
        val y = gain(compressionY, impulse.top + impulse.bottom, compressionLimit(height, density))
        return ReturnRecoilEdges(impulse.left * x, impulse.top * y, impulse.right * x, impulse.bottom * y)
    }

    /**
     * The surface lands on the control moving toward it: how one-sided the incoming edges are
     * becomes a positional drift along the same direction, how fast they are becomes the squeeze.
     * A centered control has balanced edges and only squeezes; a control off to one side drifts
     * toward that side. Room that is missing for the drift (a control near its window or parent
     * edge) turns into extra squeeze on the leading side.
     *
     * [impulse] carries the already nonlinear per-side speeds from [impulse]; this only clamps
     * the axis totals so a converted drift can never exceed the compression budget.
     */
    fun plan(impulse: ReturnRecoilEdges, width: Float, height: Float, density: Float,
             room: ReturnRecoilEdges, spring: LumenSpringSpec,
             driftSpring: LumenSpringSpec = DRIFT_SPRING): ReturnRecoilPlan {
        val available = ReturnRecoilEdges(room.left.coerceAtLeast(0f), room.top.coerceAtLeast(0f),
            room.right.coerceAtLeast(0f), room.bottom.coerceAtLeast(0f))
        if (!width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f ||
            !density.isFinite() || density <= 0f ||
            !impulse.left.isFinite() || !impulse.top.isFinite() ||
            !impulse.right.isFinite() || !impulse.bottom.isFinite()) {
            return ReturnRecoilPlan(ReturnRecoilEdges(), 0f, 0f, available)
        }
        val squeezeRate = velocityPerPixel(spring)
        val xLimit = compressionLimit(width, density) * squeezeRate
        val yLimit = compressionLimit(height, density) * squeezeRate
        var left = impulse.left.coerceAtLeast(0f)
        var right = impulse.right.coerceAtLeast(0f)
        var top = impulse.top.coerceAtLeast(0f)
        var bottom = impulse.bottom.coerceAtLeast(0f)
        val energy = maxOf((left + right) / xLimit, (top + bottom) / yLimit).coerceIn(0f, 1f)
        val budget = driftLimit(width, height, density)
        val driftRate = velocityPerPixel(driftSpring)
        val horizontal = drift(left - right, left + right, energy, budget, available.left, available.right, driftRate)
        val vertical = drift(top - bottom, top + bottom, energy, budget, available.top, available.bottom, driftRate)
        if (horizontal.blocked > 0f) {
            if (horizontal.velocity > 0f) right += horizontal.blocked * squeezeRate else left += horizontal.blocked * squeezeRate
        }
        if (vertical.blocked > 0f) {
            if (vertical.velocity > 0f) bottom += vertical.blocked * squeezeRate else top += vertical.blocked * squeezeRate
        }
        if (left + right > xLimit) {
            val scale = xLimit / (left + right)
            left *= scale
            right *= scale
        }
        if (top + bottom > yLimit) {
            val scale = yLimit / (top + bottom)
            top *= scale
            bottom *= scale
        }
        return ReturnRecoilPlan(ReturnRecoilEdges(left, top, right, bottom),
            horizontal.velocity, vertical.velocity, available)
    }

    fun rampRelease(seconds: Float): Float =
        if (seconds <= 0f || !seconds.isFinite()) 0f else 1f - exp(-seconds / RAMP_TAU_SECONDS)

    fun transform(width: Float, height: Float, pivotX: Float, pivotY: Float,
                  original: ElasticTransform, insets: ReturnRecoilEdges, driftX: Float, driftY: Float,
                  room: ReturnRecoilEdges, out: ReturnRecoilPose) {
        val left = pinned(insets.left, room.left, original.scaleX)
        val top = pinned(insets.top, room.top, original.scaleY)
        val right = pinned(insets.right, room.right, original.scaleX)
        val bottom = pinned(insets.bottom, room.bottom, original.scaleY)
        val compressionX = (left + right) / width
        val compressionY = (top + bottom) / height
        out.scaleX = original.scaleX * (1f - compressionX)
        out.scaleY = original.scaleY * (1f - compressionY)
        out.translationX = original.translationX + driftX + original.scaleX * (left - pivotX * compressionX)
        out.translationY = original.translationY + driftY + original.scaleY * (top - pivotY * compressionY)
    }

    private fun pinned(inset: Float, room: Float, scale: Float): Float =
        if (scale > 0f && room.isFinite()) inset.coerceAtLeast(-room / scale) else inset

    private class Drift(val velocity: Float, val blocked: Float)

    private fun drift(imbalance: Float, total: Float, energy: Float, budget: Float,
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

    private fun impulseGain(first: Float, second: Float, limit: Float): Float {
        val total = first.toDouble() + second
        return if (total <= 0.0) 0f else (limit * tanh(total / limit) / total).toFloat()
    }
}
