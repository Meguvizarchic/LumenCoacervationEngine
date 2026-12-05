package com.lumen.coacervation.engine.interaction

import android.animation.ValueAnimator
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import com.lumen.coacervation.engine.motion.AnimatorDurationScale
import com.lumen.coacervation.engine.motion.LumenSpringSpec
import com.lumen.coacervation.engine.motion.ReturnRecoilEdges
import com.lumen.coacervation.engine.motion.ReturnRecoilPolicy
import com.lumen.coacervation.engine.motion.ReturnRecoilPose
import java.lang.ref.WeakReference

internal class ReturnRecoilState {
    val left = ElasticSpringAxis()
    val top = ElasticSpringAxis()
    val right = ElasticSpringAxis()
    val bottom = ElasticSpringAxis()
    val driftX = ElasticSpringAxis()
    val driftY = ElasticSpringAxis()
    var pendingLeft = 0f
    var pendingTop = 0f
    var pendingRight = 0f
    var pendingBottom = 0f
    var pendingDriftX = 0f
    var pendingDriftY = 0f

    fun copyFrom(other: ReturnRecoilState) {
        left.value = other.left.value
        left.velocity = other.left.velocity
        top.value = other.top.value
        top.velocity = other.top.velocity
        right.value = other.right.value
        right.velocity = other.right.velocity
        bottom.value = other.bottom.value
        bottom.velocity = other.bottom.velocity
        driftX.value = other.driftX.value
        driftX.velocity = other.driftX.velocity
        driftY.value = other.driftY.value
        driftY.velocity = other.driftY.velocity
        pendingLeft = other.pendingLeft
        pendingTop = other.pendingTop
        pendingRight = other.pendingRight
        pendingBottom = other.pendingBottom
        pendingDriftX = other.pendingDriftX
        pendingDriftY = other.pendingDriftY
    }

    fun settled(tolerance: Float): Boolean =
        left.atRest(0f, tolerance) && top.atRest(0f, tolerance) && right.atRest(0f, tolerance) &&
            bottom.atRest(0f, tolerance) && driftX.atRest(0f, tolerance) && driftY.atRest(0f, tolerance) &&
            kotlin.math.abs(pendingLeft) < 1f && kotlin.math.abs(pendingTop) < 1f &&
            kotlin.math.abs(pendingRight) < 1f && kotlin.math.abs(pendingBottom) < 1f &&
            kotlin.math.abs(pendingDriftX) < 1f && kotlin.math.abs(pendingDriftY) < 1f
}

internal class ElasticViewTransformOwner(
    val relinquish: () -> Unit,
    val cancel: () -> Unit,
    val returnRecoil: Boolean = false
) {
    /** Survives a restart so a second landing continues the same pose and velocity. */
    val state = ReturnRecoilState()
}

internal object ElasticViewTransforms {
    val leases = ElasticTransformLeases<View, ElasticViewTransformOwner>()
}

internal class ElasticReturnRecoil private constructor(
    view: View,
    impulse: ReturnRecoilEdges,
    private val spring: LumenSpringSpec,
    private val driftSpring: LumenSpringSpec,
    private val onPositionChanged: (View) -> Unit,
    previous: ReturnRecoilState?
) : Choreographer.FrameCallback, View.OnAttachStateChangeListener {
    private val reference = WeakReference(view)
    private val choreographer = Choreographer.getInstance()
    private val owner = ElasticViewTransformOwner(
        relinquish = { stop(restore = false, release = false) }, cancel = { stop() }, returnRecoil = true)
    private val lease = ElasticViewTransforms.leases.acquire(view, owner,
        ElasticTransform(view.translationX, view.translationY, view.scaleX, view.scaleY))
    private val state = owner.state.also { if (previous != null) it.copyFrom(previous) }
    private val parent = WeakReference(view.parent)
    private val layoutLeft = view.left
    private val layoutTop = view.top
    private val width = view.width.toFloat()
    private val height = view.height.toFloat()
    private val pivotX = view.pivotX
    private val pivotY = view.pivotY
    private val tolerance = .025f * view.resources.displayMetrics.density
    private val deadlineSeconds = ElasticMotionPolicy.safetySettleMillis(spring) / 1000f
    private val room = ReturnRecoilEdges()
    private val insets = ReturnRecoilEdges()
    private val pose = ReturnRecoilPose()
    private val followers = ArrayList<Follower>(1)
    private var driftX = 0f
    private var driftY = 0f
    private var lastFrameNanos = System.nanoTime()
    private var elapsedSeconds = 0f
    private var stopped = false

    init {
        outwardRoom(view, room)
        val density = view.resources.displayMetrics.density
        val bounded = ReturnRecoilPolicy.retargetImpulse(impulse,
            state.left.value + state.right.value, state.top.value + state.bottom.value,
            width, height, density, spring)
        val plan = ReturnRecoilPolicy.plan(bounded, width, height, density, room, spring, driftSpring)
        state.pendingLeft += plan.squeeze.left
        state.pendingTop += plan.squeeze.top
        state.pendingRight += plan.squeeze.right
        state.pendingBottom += plan.squeeze.bottom
        state.pendingDriftX += plan.driftX
        state.pendingDriftY += plan.driftY
        // The landing frame itself already moves: no dead frame between the collapse and the rebound.
        if (step(1f / (view.display?.refreshRate?.takeIf { it > 30f } ?: 60f))) {
            apply()
            view.addOnAttachStateChangeListener(this)
            choreographer.postFrameCallback(this)
            lastFrameNanos = System.nanoTime()
        } else stop()
    }

    fun follow(view: View) {
        val source = reference.get() ?: return
        if (stopped || !view.isAttachedToWindow || view === source || view.scaleX <= 0f || view.scaleY <= 0f) return
        val sourceLocation = IntArray(2)
        val followerLocation = IntArray(2)
        source.getLocationOnScreen(sourceLocation)
        view.getLocationOnScreen(followerLocation)
        followers.add(Follower(view,
            (sourceLocation[0] - followerLocation[0]) / view.scaleX,
            (sourceLocation[1] - followerLocation[1]) / view.scaleY))
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (stopped) return
        val view = reference.get()
        if (view == null || !view.isAttachedToWindow || !view.isShown ||
            view.parent !== parent.get() || view.left != layoutLeft || view.top != layoutTop ||
            view.width.toFloat() != width || view.height.toFloat() != height ||
            view.pivotX != pivotX || view.pivotY != pivotY ||
            !ElasticViewTransforms.leases.owns(view, lease) ||
            view.translationX != lease.writtenX || view.translationY != lease.writtenY ||
            view.scaleX != lease.writtenScaleX || view.scaleY != lease.writtenScaleY ||
            !ValueAnimator.areAnimatorsEnabled()) {
            stop()
            return
        }
        val durationScale = AnimatorDurationScale.current(view.context)
        if (durationScale <= 0f) {
            stop()
            return
        }
        val seconds = ((frameTimeNanos - lastFrameNanos).coerceAtLeast(0L) / 1_000_000_000f) / durationScale
        lastFrameNanos = frameTimeNanos
        if (!step(seconds)) {
            stop()
            return
        }
        apply()
        choreographer.postFrameCallback(this)
    }

    private fun step(seconds: Float): Boolean {
        val release = ReturnRecoilPolicy.rampRelease(seconds)
        val keep = 1f - release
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
        elapsedSeconds += seconds
        return !state.settled(tolerance) && elapsedSeconds < deadlineSeconds
    }

    private fun apply() {
        val view = reference.get() ?: return
        insets.left = state.left.value
        insets.top = state.top.value
        insets.right = state.right.value
        insets.bottom = state.bottom.value
        driftX = state.driftX.value
        driftY = state.driftY.value
        ReturnRecoilPolicy.transform(width, height, pivotX, pivotY, lease.original, insets, driftX, driftY, room, pose)
        lease.record(pose.translationX, pose.translationY, pose.scaleX, pose.scaleY)
        view.translationX = pose.translationX
        view.translationY = pose.translationY
        view.scaleX = pose.scaleX
        view.scaleY = pose.scaleY
        onPositionChanged(view)
        var index = 0
        while (index < followers.size) {
            if (followers[index].apply()) index++ else followers.removeAt(index).restore()
        }
    }

    private fun stop(restore: Boolean = true, release: Boolean = true) {
        if (stopped) return
        stopped = true
        choreographer.removeFrameCallback(this)
        for (index in followers.indices) followers[index].restore()
        followers.clear()
        val view = reference.get() ?: return
        view.removeOnAttachStateChangeListener(this)
        if (!ElasticViewTransforms.leases.owns(view, lease)) return
        if (restore) {
            if (view.translationX == lease.writtenX) view.translationX = lease.original.translationX
            if (view.translationY == lease.writtenY) view.translationY = lease.original.translationY
            if (view.scaleX == lease.writtenScaleX) view.scaleX = lease.original.scaleX
            if (view.scaleY == lease.writtenScaleY) view.scaleY = lease.original.scaleY
            onPositionChanged(view)
        }
        if (release) ElasticViewTransforms.leases.release(view, lease)
    }

    override fun onViewAttachedToWindow(view: View) = Unit
    override fun onViewDetachedFromWindow(view: View) = stop()

    private inner class Follower(view: View, private val anchorLeft: Float, private val anchorTop: Float) {
        private val reference = WeakReference(view)
        private val original = ElasticTransform(view.translationX, view.translationY, view.scaleX, view.scaleY)
        private val pivotX = view.pivotX
        private val pivotY = view.pivotY
        private val written = ReturnRecoilPose().apply {
            translationX = original.translationX
            translationY = original.translationY
            scaleX = original.scaleX
            scaleY = original.scaleY
        }

        fun apply(): Boolean {
            val view = reference.get() ?: return false
            if (!view.isAttachedToWindow || view.translationX != written.translationX ||
                view.translationY != written.translationY || view.scaleX != written.scaleX ||
                view.scaleY != written.scaleY || view.pivotX != pivotX || view.pivotY != pivotY) return false
            val compressionX = (insets.left + insets.right) / width
            val compressionY = (insets.top + insets.bottom) / height
            written.scaleX = original.scaleX * (1f - compressionX)
            written.scaleY = original.scaleY * (1f - compressionY)
            written.translationX = original.translationX + original.scaleX * (anchorLeft - pivotX) * compressionX +
                lease.original.scaleX * insets.left + driftX
            written.translationY = original.translationY + original.scaleY * (anchorTop - pivotY) * compressionY +
                lease.original.scaleY * insets.top + driftY
            view.translationX = written.translationX
            view.translationY = written.translationY
            view.scaleX = written.scaleX
            view.scaleY = written.scaleY
            view.invalidate()
            return true
        }

        fun restore() {
            val view = reference.get() ?: return
            if (view.translationX == written.translationX) view.translationX = original.translationX
            if (view.translationY == written.translationY) view.translationY = original.translationY
            if (view.scaleX == written.scaleX) view.scaleX = original.scaleX
            if (view.scaleY == written.scaleY) view.scaleY = original.scaleY
            view.invalidate()
        }
    }

    companion object {
        fun start(view: View, impulse: ReturnRecoilEdges, spring: LumenSpringSpec,
                  onPositionChanged: (View) -> Unit = ::invalidateSurfaces): ElasticReturnRecoil? {
            if (!view.isAttachedToWindow || !view.isShown || !ValueAnimator.areAnimatorsEnabled() ||
                view.width <= 0 || view.height <= 0 || view.scaleX <= 0f || view.scaleY <= 0f ||
                !impulse.left.isFinite() || !impulse.top.isFinite() ||
                !impulse.right.isFinite() || !impulse.bottom.isFinite() ||
                (impulse.left == 0f && impulse.top == 0f && impulse.right == 0f && impulse.bottom == 0f)) return null
            val previous = ElasticViewTransforms.leases.owner(view)
            if (previous != null && !previous.returnRecoil) return null
            val current = ElasticViewTransforms.leases.current(view)
            if (previous != null && current != null &&
                (view.translationX != current.writtenX || view.translationY != current.writtenY ||
                    view.scaleX != current.writtenScaleX || view.scaleY != current.writtenScaleY)) {
                previous.cancel()
                return null
            }
            val previousState = previous?.state
            previous?.relinquish?.invoke()
            return ElasticReturnRecoil(view, impulse, spring, ReturnRecoilPolicy.DRIFT_SPRING,
                onPositionChanged, previousState)
        }

        fun cancel(view: View) {
            ElasticViewTransforms.leases.owner(view)?.cancel?.invoke()
        }

        private fun outwardRoom(view: View, out: ReturnRecoilEdges) {
            val location = IntArray(2)
            val bounds = IntArray(2)
            view.getLocationOnScreen(location)
            val root = view.rootView
            root.getLocationOnScreen(bounds)
            var left = (location[0] - bounds[0]).toFloat()
            var top = (location[1] - bounds[1]).toFloat()
            var right = (bounds[0] + root.width - location[0] - view.width).toFloat()
            var bottom = (bounds[1] + root.height - location[1] - view.height).toFloat()
            val parent = view.parent as? ViewGroup
            if (parent != null) {
                parent.getLocationOnScreen(bounds)
                left = minOf(left, (location[0] - bounds[0]).toFloat())
                top = minOf(top, (location[1] - bounds[1]).toFloat())
                right = minOf(right, (bounds[0] + parent.width - location[0] - view.width).toFloat())
                bottom = minOf(bottom, (bounds[1] + parent.height - location[1] - view.height).toFloat())
            }
            out.left = left.coerceAtLeast(0f)
            out.top = top.coerceAtLeast(0f)
            out.right = right.coerceAtLeast(0f)
            out.bottom = bottom.coerceAtLeast(0f)
        }

        // Parent transforms alone do not re-record descendant glass sampling origins.
        private fun invalidateSurfaces(view: View) {
            view.invalidate()
            if (view is ViewGroup) for (index in 0 until view.childCount) {
                val child = view.getChildAt(index)
                if (child.visibility == View.VISIBLE) invalidateSurfaces(child)
            }
        }
    }
}
