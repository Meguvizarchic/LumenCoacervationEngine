package com.lumen.coacervation.engine.motion

import com.lumen.coacervation.engine.interaction.ElasticTransform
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
        val damping = spring.dampingRatio
        val peakGain = exp(-damping * acos(damping) / sqrt(1f - damping * damping))
        val frequency = sqrt(spring.stiffness)
        val xGain = impulseGain(left, right, compressionLimit(width, density) * frequency / peakGain)
        val yGain = impulseGain(top, bottom, compressionLimit(height, density) * frequency / peakGain)
        return ReturnRecoilEdges(left * xGain, top * yGain, right * xGain, bottom * yGain)
    }

    fun compressionLimit(size: Float, density: Float): Float = minOf(18f * density, size * .12f)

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

    fun transform(width: Float, height: Float, pivotX: Float, pivotY: Float,
                  original: ElasticTransform, insets: ReturnRecoilEdges, out: ReturnRecoilPose) {
        val compressionX = (insets.left + insets.right) / width
        val compressionY = (insets.top + insets.bottom) / height
        out.scaleX = original.scaleX * (1f - compressionX)
        out.scaleY = original.scaleY * (1f - compressionY)
        out.translationX = original.translationX + original.scaleX * (insets.left - pivotX * compressionX)
        out.translationY = original.translationY + original.scaleY * (insets.top - pivotY * compressionY)
    }

    private fun impulseGain(first: Float, second: Float, limit: Float): Float {
        val total = first.toDouble() + second
        return if (total <= 0.0) 0f else (limit * tanh(total / limit) / total).toFloat()
    }
}
