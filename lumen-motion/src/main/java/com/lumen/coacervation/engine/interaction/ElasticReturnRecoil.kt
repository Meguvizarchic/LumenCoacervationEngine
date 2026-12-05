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

internal class ElasticViewTransformOwner(
    val relinquish: () -> Unit,
    val cancel: () -> Unit,
    val returnRecoil: Boolean = false
)

internal object ElasticViewTransforms {
    val leases = ElasticTransformLeases<View, ElasticViewTransformOwner>()
}

internal class ElasticReturnRecoil private constructor(
    view: View,
    impulse: ReturnRecoilEdges,
    private val spring: LumenSpringSpec,
    private val onPositionChanged: (View) -> Unit
) : Choreographer.FrameCallback, View.OnAttachStateChangeListener {
    private val reference = WeakReference(view)
    private val choreographer = Choreographer.getInstance()
    private val owner = ElasticViewTransformOwner(
        relinquish = { stop(restore = false, release = false) }, cancel = { stop() }, returnRecoil = true)
    private val lease = ElasticViewTransforms.leases.acquire(view, owner,
        ElasticTransform(view.translationX, view.translationY, view.scaleX, view.scaleY))
    private val parent = WeakReference(view.parent)
    private val layoutLeft = view.left
    private val layoutTop = view.top
    private val width = view.width.toFloat()
    private val height = view.height.toFloat()
    private val pivotX = view.pivotX
    private val pivotY = view.pivotY
    private val initialCompressionX = width * (1f - view.scaleX / lease.original.scaleX)
    private val initialCompressionY = height * (1f - view.scaleY / lease.original.scaleY)
    private val initialLeft = (view.translationX - lease.original.translationX) / lease.original.scaleX +
        pivotX * initialCompressionX / width
    private val initialTop = (view.translationY - lease.original.translationY) / lease.original.scaleY +
        pivotY * initialCompressionY / height
    private val boundedImpulse = ReturnRecoilPolicy.retargetImpulse(impulse,
        initialCompressionX, initialCompressionY, width, height, view.resources.displayMetrics.density, spring)
    private val left = ElasticSpringAxis(initialLeft, boundedImpulse.left)
    private val top = ElasticSpringAxis(initialTop, boundedImpulse.top)
    private val right = ElasticSpringAxis(initialCompressionX - initialLeft, boundedImpulse.right)
    private val bottom = ElasticSpringAxis(initialCompressionY - initialTop, boundedImpulse.bottom)
    private val insets = ReturnRecoilEdges()
    private val pose = ReturnRecoilPose()
    private val followers = ArrayList<Follower>(1)
    private val tolerance = .025f * view.resources.displayMetrics.density
    private val deadlineSeconds = ElasticMotionPolicy.safetySettleMillis(spring) / 1000f
    private var lastFrameNanos = System.nanoTime()
    private var elapsedSeconds = 0f
    private var stopped = false

    init {
        view.addOnAttachStateChangeListener(this)
        choreographer.postFrameCallback(this)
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
        elapsedSeconds += seconds
        left.advance(seconds, 0f, spring.stiffness, spring.dampingRatio)
        top.advance(seconds, 0f, spring.stiffness, spring.dampingRatio)
        right.advance(seconds, 0f, spring.stiffness, spring.dampingRatio)
        bottom.advance(seconds, 0f, spring.stiffness, spring.dampingRatio)
        if ((left.atRest(0f, tolerance) && top.atRest(0f, tolerance) &&
                right.atRest(0f, tolerance) && bottom.atRest(0f, tolerance)) || elapsedSeconds >= deadlineSeconds) {
            stop()
            return
        }
        insets.left = left.value
        insets.top = top.value
        insets.right = right.value
        insets.bottom = bottom.value
        ReturnRecoilPolicy.transform(width, height, pivotX, pivotY, lease.original, insets, pose)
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
        choreographer.postFrameCallback(this)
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
                lease.original.scaleX * insets.left
            written.translationY = original.translationY + original.scaleY * (anchorTop - pivotY) * compressionY +
                lease.original.scaleY * insets.top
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
            previous?.relinquish?.invoke()
            return ElasticReturnRecoil(view, impulse, spring, onPositionChanged)
        }

        fun cancel(view: View) {
            ElasticViewTransforms.leases.owner(view)?.cancel?.invoke()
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
