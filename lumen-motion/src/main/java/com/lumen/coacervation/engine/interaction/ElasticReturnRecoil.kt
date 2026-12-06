package com.lumen.coacervation.engine.interaction

import android.animation.ValueAnimator
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.lumen.coacervation.engine.motion.AnimatorDurationScale
import com.lumen.coacervation.engine.motion.LumenRecoilConfig
import com.lumen.coacervation.engine.motion.LumenSpringSpec
import com.lumen.coacervation.engine.motion.RecoilPose
import com.lumen.coacervation.engine.motion.RecoilSession
import com.lumen.coacervation.engine.motion.ReturnRecoilEdges
import com.lumen.coacervation.engine.motion.ReturnRecoilLanding
import com.lumen.coacervation.engine.motion.ReturnRecoilPlan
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

    fun settleVelocities() {
        left.velocity = 0f
        top.velocity = 0f
        right.velocity = 0f
        bottom.velocity = 0f
        driftX.velocity = 0f
        driftY.velocity = 0f
    }

    fun clearPending() {
        pendingLeft = 0f
        pendingTop = 0f
        pendingRight = 0f
        pendingBottom = 0f
        pendingDriftX = 0f
        pendingDriftY = 0f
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
    private val landing: ReturnRecoilLanding,
    private val baseSpring: LumenSpringSpec,
    private val baseDriftSpring: LumenSpringSpec,
    private val onPositionChanged: (View) -> Unit,
    previous: ReturnRecoilState?
) : Choreographer.FrameCallback, View.OnAttachStateChangeListener, RecoilSession {
    private val reference = WeakReference(view)
    private val choreographer = Choreographer.getInstance()
    private val owner = ElasticViewTransformOwner(
        relinquish = { stop(restore = false, release = false) }, cancel = { stop() }, returnRecoil = true)
    private val lease = ElasticViewTransforms.leases.acquire(view, owner,
        ElasticTransform(view.translationX, view.translationY, view.scaleX, view.scaleY))
    private val state = owner.state.also { if (previous != null) it.copyFrom(previous) }
    /** 接手时已经带着的姿态（上一段落地的余势、预拉的残余）。 */
    private val base = ReturnRecoilState().also { it.copyFrom(state) }
    private val parent = WeakReference(view.parent)
    // 几何在控件重排（子树长高、父级重新布局）时会变：跟随新几何换算姿态继续，而不是退出。
    private var layoutLeft = view.left
    private var layoutTop = view.top
    private var width = view.width.toFloat()
    private var height = view.height.toFloat()
    private var pivotX = view.pivotX
    private var pivotY = view.pivotY
    private var density = view.resources.displayMetrics.density
    private var tolerance = ReturnRecoilPolicy.restTolerance(width, height, density)
    private var spring = ReturnRecoilPolicy.springFor(width, height, density, baseSpring)
    private var driftSpring = ReturnRecoilPolicy.springFor(width, height, density, baseDriftSpring)
    private var textSpring = ReturnRecoilPolicy.springFor(width, height, density, ReturnRecoilPolicy.TEXT_SPRING)
    private var rampTau = ReturnRecoilPolicy.rampTau(width, height, density)
    private var deadlineSeconds = maxOf(ElasticMotionPolicy.safetySettleMillis(spring),
        ElasticMotionPolicy.safetySettleMillis(driftSpring),
        ElasticMotionPolicy.safetySettleMillis(textSpring)) / 1000f
    private val room = ReturnRecoilEdges()
    private val insets = ReturnRecoilEdges()
    private val pose = ReturnRecoilPose()
    private val followers = ArrayList<Follower>(1)
    private val textPressers = ArrayList<TextPresser>(2)
    private val textAxis = ElasticSpringAxis()
    private var textPending = 0f
    private lateinit var plan: ReturnRecoilPlan
    private val peak = ReturnRecoilEdges()
    private var peakDriftX = 0f
    private var peakDriftY = 0f
    private var pressed = false
    private var released = false
    /** 已经施加到姿态上的按压进度；[pressTarget] 是调用方最后要求的进度。 */
    private var pressApplied = 0f
    private var pressTarget = 0f
    private var lastPressNanos = 0L
    /** 按压补帧已排入帧回调；放手请求在补帧完成前先挂起。 */
    private var pressRampPosted = false
    private var releasePending = false
    private var driftX = 0f
    private var driftY = 0f
    private var lastFrameNanos = System.nanoTime()
    private var elapsedSeconds = 0f
    private var stopped = false

    init {
        outwardRoom(view, room)
        planLanding()
        view.addOnAttachStateChangeListener(this)
    }

    /**
     * Seek the control's deformation to [progress] of the landing: 0 while the surface has only
     * started to dissolve, 1 once it has arrived. Dragging back reverses it, so a predictive
     * gesture and the collapse share one continuous curve.
     */
    override fun press(progress: Float) {
        if (stopped || released) return
        val view = reference.get()
        if (view == null || !alive(view)) {
            stop()
            return
        }
        // 直接写绝对平移的外部动画拿走了位移：让位，只归还自己仍持有的缩放。
        if (!translationHolds(view)) {
            stop()
            return
        }
        // 重排了就先把姿态换算到新几何上，按新几何继续压，不能因为几何变了就退出。
        if (!geometryHolds(view)) rebase(view)
        if (stopped) return
        pressTarget = progress.coerceIn(0f, 1f)
        applyPressStep()
        if (pressApplied != pressTarget) schedulePressRamp()
    }

    /**
     * 把按压推进到 [pressTarget]，每次最多 [PRESS_STEP_LIMIT]：一次跨过整个窗口的按压（慢帧把
     * 收起动画一步送到底）因此至少分两帧长出来；没走完时由帧回调补齐，放手前一定到位。
     */
    private fun applyPressStep() {
        val clamped = pressApplied + (pressTarget - pressApplied).coerceIn(-PRESS_STEP_LIMIT, PRESS_STEP_LIMIT)
        val now = System.nanoTime()
        val seconds = if (lastPressNanos == 0L) 0f else ((now - lastPressNanos).coerceAtLeast(0L) / 1_000_000_000f)
        // Two presses inside one frame must not turn a short interval into an explosive slope.
        val rate = if (seconds > 0f) {
            ((clamped - pressApplied) / seconds).coerceIn(-PRESS_RATE_LIMIT, PRESS_RATE_LIMIT)
        } else 0f
        pressApplied = clamped
        lastPressNanos = now
        pressed = true
        state.clearPending()
        val shape = clamped * clamped
        val slope = 2f * clamped * rate
        // 从接手的姿态过渡到本段落地的姿态：直接覆盖的话，落地窗口一开就会先归零再重新长。
        val fade = 1f - shape
        state.left.value = base.left.value * fade + peak.left * shape
        state.left.velocity = base.left.velocity * fade + peak.left * slope
        state.top.value = base.top.value * fade + peak.top * shape
        state.top.velocity = base.top.velocity * fade + peak.top * slope
        state.right.value = base.right.value * fade + peak.right * shape
        state.right.velocity = base.right.velocity * fade + peak.right * slope
        state.bottom.value = base.bottom.value * fade + peak.bottom * shape
        state.bottom.velocity = base.bottom.velocity * fade + peak.bottom * slope
        state.driftX.value = base.driftX.value * fade + peakDriftX * shape
        state.driftX.velocity = base.driftX.velocity * fade + peakDriftX * slope
        state.driftY.value = base.driftY.value * fade + peakDriftY * shape
        state.driftY.velocity = base.driftY.velocity * fade + peakDriftY * slope
        apply()
    }

    private fun schedulePressRamp() {
        if (stopped || pressRampPosted) return
        pressRampPosted = true
        choreographer.postFrameCallback(this)
    }

    /**
     * Hand over to the spring. After a press phase the matched velocity carries on, so the
     * rebound continues the same curve; without one the landing ramps in from rest.
     * A press that is still catching up finishes its remaining frames first, so the hand-over
     * always starts from the full pressed pose.
     */
    override fun release() {
        if (stopped || released) return
        if (pressed && pressApplied != pressTarget) {
            releasePending = true
            schedulePressRamp()
            return
        }
        released = true
        if (!pressed) {
            state.pendingLeft += plan.squeeze.left
            state.pendingTop += plan.squeeze.top
            state.pendingRight += plan.squeeze.right
            state.pendingBottom += plan.squeeze.bottom
            state.pendingDriftX += plan.driftX
            state.pendingDriftY += plan.driftY
        }
        // A hand-over may only spend the elastic energy the compression budget still has, whether
        // the pose was pressed into place or the impulse is still being ramped in.
        val x = ReturnRecoilPolicy.velocityGain(state.left.value + state.right.value,
            state.left.velocity + state.right.velocity,
            ReturnRecoilPolicy.compressionLimit(width, density), spring)
        val y = ReturnRecoilPolicy.velocityGain(state.top.value + state.bottom.value,
            state.top.velocity + state.bottom.velocity,
            ReturnRecoilPolicy.compressionLimit(height, density), spring)
        val floatLimit = ReturnRecoilPolicy.driftLimit(width, height, density)
        val fx = ReturnRecoilPolicy.velocityGain(state.driftX.value, state.driftX.velocity, floatLimit, driftSpring)
        val fy = ReturnRecoilPolicy.velocityGain(state.driftY.value, state.driftY.velocity, floatLimit, driftSpring)
        state.left.velocity *= x
        state.right.velocity *= x
        state.top.velocity *= y
        state.bottom.velocity *= y
        state.driftX.velocity *= fx
        state.driftY.velocity *= fy
        if (textPressers.isNotEmpty()) {
            // The landing amount is how much of the compression budget the landing actually spends.
            val rate = ReturnRecoilPolicy.landingRate(spring)
            val amount = ((plan.squeeze.left + plan.squeeze.right) / rate /
                ReturnRecoilPolicy.compressionLimit(width, density) +
                (plan.squeeze.top + plan.squeeze.bottom) / rate /
                ReturnRecoilPolicy.compressionLimit(height, density)) * .5f
            textPending = ReturnRecoilPolicy.textDepth(amount) * ReturnRecoilPolicy.landingRate(textSpring)
        }
        start()
    }

    /** Drop the momentum that is still being released; the control simply floats back to rest. */
    override fun calm() {
        // 已经被接管（relinquish）或已收尾的驱动不能再往前走：它会拿旧姿态覆盖新写入者。
        if (stopped) return
        state.clearPending()
        state.settleVelocities()
        textPending = 0f
        textAxis.velocity = 0f
        // 放弃还在路上的按压：不再等补帧，从当前姿态直接飘回去。
        releasePending = false
        if (pressed && !released) {
            released = true
            start()
        } else if (!released) stop()
    }

    override fun cancel() {
        stop()
    }

    override fun pose(): RecoilPose = RecoilPose(
        squeezeLeft = state.left.value / width,
        squeezeTop = state.top.value / height,
        squeezeRight = state.right.value / width,
        squeezeBottom = state.bottom.value / height,
        driftX = state.driftX.value,
        driftY = state.driftY.value,
        velocityLeft = state.left.velocity / width,
        velocityTop = state.top.velocity / height,
        velocityRight = state.right.velocity / width,
        velocityBottom = state.bottom.velocity / height,
        velocityDriftX = state.driftX.velocity,
        velocityDriftY = state.driftY.velocity,
        sourceWidth = width,
        sourceHeight = height
    )

    /** Let every text block inside [container] be pressed on its own curve when the surface lands. */
    override fun pressTextsIn(container: View) {
        if (stopped) return
        fun add(view: View, depth: Int) {
            if (textPressers.size >= 4) return
            if (view is TextView && view !== reference.get() && view.isAttachedToWindow &&
                view.width > 0 && view.height > 0 && view.scaleX == 1f && view.scaleY == 1f) {
                textPressers.add(TextPresser(view))
                return
            }
            if (view is ViewGroup && depth < 2) {
                for (index in 0 until view.childCount) add(view.getChildAt(index), depth + 1)
            }
        }
        add(container, 0)
    }

    override fun follow(view: View) {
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
        pressRampPosted = false
        if (stopped) return
        val view = reference.get()
        if (view == null || !alive(view)) {
            stop()
            return
        }
        // 绝对平移动画一写进来就让位：不能让回弹残余被当成外部位移焊进最终落点。
        if (!translationHolds(view)) {
            stop()
            return
        }
        // 子树长高、父级重排都会改这里的几何：换算后原地续跑，弹簧和姿态都不重来。
        if (!geometryHolds(view)) rebase(view)
        if (stopped) return
        if (!released) {
            // 按压补帧：把被单帧上限卡住的那一段补完，放手请求随后交棒给弹簧。
            applyPressStep()
            if (pressApplied != pressTarget) {
                schedulePressRamp()
                return
            }
            if (releasePending) {
                releasePending = false
                release()
            }
            return
        }
        val seconds = ((frameTimeNanos - lastFrameNanos).coerceAtLeast(0L) / 1_000_000_000f) /
            (AnimatorDurationScale.current(view.context) * LumenRecoilConfig.durationScale)
        lastFrameNanos = frameTimeNanos
        if (!step(seconds)) {
            stop()
            return
        }
        apply()
        choreographer.postFrameCallback(this)
    }

    /**
     * 控件本身还在、还是我们在写：任何一条不成立才退出。重排不算退出理由；
     * 位移被别的层（分节行折叠）写过也不算——那份位移按增量叠在我们的姿态上。
     */
    private fun alive(view: View): Boolean =
        view.isAttachedToWindow && view.isShown &&
            view.parent === parent.get() &&
            ElasticViewTransforms.leases.owns(view, lease) &&
            view.scaleX == lease.writtenScaleX && view.scaleY == lease.writtenScaleY &&
            ValueAnimator.areAnimatorsEnabled() && AnimatorDurationScale.current(view.context) > 0f

    /** 平移是否仍是"我们的姿态 + 登记过的分层位移"；绝对平移动画会让它不成立。 */
    private fun translationHolds(view: View): Boolean =
        kotlin.math.abs(view.translationX - (lease.writtenX + lease.layeredX)) <= TRANSLATION_EPSILON &&
            kotlin.math.abs(view.translationY - (lease.writtenY + lease.layeredY)) <= TRANSLATION_EPSILON

    /** 身份之外的几何是否还是驱动创建时那一份。 */
    private fun geometryHolds(view: View): Boolean =
        view.left == layoutLeft && view.top == layoutTop &&
            view.width.toFloat() == width && view.height.toFloat() == height &&
            view.pivotX == pivotX && view.pivotY == pivotY

    /**
     * 重排：把姿态按新旧几何换算后原地续跑。压缩比例不变（缩放连续），浮移与速度补偿成
     * 局部到屏幕的映射连续——控件变高或变矮，边框和子控件都停在原来的屏幕位置。
     */
    private fun rebase(view: View) {
        val oldWidth = width
        val oldHeight = height
        val newWidth = view.width.toFloat()
        val newHeight = view.height.toFloat()
        if (newWidth <= 0f || newHeight <= 0f) {
            stop()
            return
        }
        val sx = if (oldWidth > 0f) newWidth / oldWidth else 1f
        val sy = if (oldHeight > 0f) newHeight / oldHeight else 1f
        rescale(state, sx, sy)
        rescale(base, sx, sy)
        width = newWidth
        height = newHeight
        layoutLeft = view.left
        layoutTop = view.top
        pivotX = view.pivotX
        pivotY = view.pivotY
        density = view.resources.displayMetrics.density
        tolerance = ReturnRecoilPolicy.restTolerance(width, height, density)
        spring = ReturnRecoilPolicy.springFor(width, height, density, baseSpring)
        driftSpring = ReturnRecoilPolicy.springFor(width, height, density, baseDriftSpring)
        textSpring = ReturnRecoilPolicy.springFor(width, height, density, ReturnRecoilPolicy.TEXT_SPRING)
        rampTau = ReturnRecoilPolicy.rampTau(width, height, density)
        deadlineSeconds = maxOf(ElasticMotionPolicy.safetySettleMillis(spring),
            ElasticMotionPolicy.safetySettleMillis(driftSpring),
            ElasticMotionPolicy.safetySettleMillis(textSpring)) / 1000f
        outwardRoom(view, room)
        planLanding()
        apply()
    }

    private fun rescale(target: ReturnRecoilState, sx: Float, sy: Float) {
        val leftOld = target.left.value
        val topOld = target.top.value
        target.left.value = leftOld * sx
        target.right.value *= sx
        target.top.value = topOld * sy
        target.bottom.value *= sy
        target.driftX.value += leftOld - target.left.value
        target.driftY.value += topOld - target.top.value
        val velocityLeftOld = target.left.velocity
        val velocityTopOld = target.top.velocity
        target.left.velocity = velocityLeftOld * sx
        target.right.velocity *= sx
        target.top.velocity = velocityTopOld * sy
        target.bottom.velocity *= sy
        target.driftX.velocity += velocityLeftOld - target.left.velocity
        target.driftY.velocity += velocityTopOld - target.top.velocity
        target.pendingLeft *= sx
        target.pendingRight *= sx
        target.pendingTop *= sy
        target.pendingBottom *= sy
    }

    private fun planLanding() {
        val planned = ReturnRecoilPolicy.plan(landing, width, height, density, room, spring, driftSpring,
            LumenRecoilConfig.strength)
        plan = ReturnRecoilPolicy.withinBudget(planned,
            state.left.value + state.right.value, state.top.value + state.bottom.value,
            width, height, density, spring)
        val rate = ReturnRecoilPolicy.landingRate(spring)
        val floatRate = ReturnRecoilPolicy.landingRate(driftSpring)
        peak.left = plan.squeeze.left / rate * PRESS_SHARE
        peak.top = plan.squeeze.top / rate * PRESS_SHARE
        peak.right = plan.squeeze.right / rate * PRESS_SHARE
        peak.bottom = plan.squeeze.bottom / rate * PRESS_SHARE
        peakDriftX = plan.driftX / floatRate * PRESS_SHARE
        peakDriftY = plan.driftY / floatRate * PRESS_SHARE
    }

    private fun start() {
        val view = reference.get() ?: return
        if (!translationHolds(view)) {
            stop()
            return
        }
        val frame = 1f / (view.display?.refreshRate?.takeIf { it > 30f } ?: 60f) /
            (AnimatorDurationScale.current(view.context) * LumenRecoilConfig.durationScale).coerceAtLeast(.01f)
        if (!step(frame)) {
            stop()
            return
        }
        apply()
        choreographer.postFrameCallback(this)
        lastFrameNanos = System.nanoTime()
    }

    private fun step(seconds: Float): Boolean {
        val release = ReturnRecoilPolicy.rampRelease(seconds, rampTau)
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
        val textRelease = ReturnRecoilPolicy.rampRelease(seconds, rampTau)
        textAxis.velocity += textPending * textRelease
        textPending *= 1f - textRelease
        textAxis.advance(seconds, 0f, textSpring.stiffness, textSpring.dampingRatio)
        elapsedSeconds += seconds
        // The text axis is a scale, not a length: it needs its own rest tolerance, and the landing
        // is over only once the frame and the text have both come to rest.
        val textSettled = textAxis.atRest(0f, TEXT_REST_TOLERANCE) &&
            kotlin.math.abs(textPending) < TEXT_REST_PENDING
        return !(state.settled(tolerance) && textSettled) && elapsedSeconds < deadlineSeconds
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
        // 只有登记过的分层位移（分节行折叠）可叠加；直接写绝对平移的外部动画已经让位。
        val externalX = lease.layeredX
        val externalY = lease.layeredY
        lease.record(pose.translationX, pose.translationY, pose.scaleX, pose.scaleY)
        view.translationX = pose.translationX + externalX
        view.translationY = pose.translationY + externalY
        view.scaleX = pose.scaleX
        view.scaleY = pose.scaleY
        onPositionChanged(view)
        var index = 0
        while (index < followers.size) {
            if (followers[index].apply()) index++ else followers.removeAt(index).restore()
        }
        val depth = textAxis.value.coerceIn(0f, TEXT_DEPTH_MAX)
        index = 0
        while (index < textPressers.size) {
            if (textPressers[index].apply(depth)) index++ else textPressers.removeAt(index).restore()
        }
    }

    private fun stop(restore: Boolean = true, release: Boolean = true) {
        if (stopped) return
        stopped = true
        pressRampPosted = false
        releasePending = false
        choreographer.removeFrameCallback(this)
        for (index in followers.indices) followers[index].restore()
        followers.clear()
        for (index in textPressers.indices) textPressers[index].restore()
        textPressers.clear()
        val view = reference.get() ?: return
        view.removeOnAttachStateChangeListener(this)
        if (!ElasticViewTransforms.leases.owns(view, lease)) return
        if (restore) {
            // 只撤掉仍由我们写着的姿态；被外部动画接走的平移原样保留，交接处不跳。
            if (translationHolds(view)) {
                view.translationX -= lease.writtenX - lease.original.translationX
                view.translationY -= lease.writtenY - lease.original.translationY
            }
            if (view.scaleX == lease.writtenScaleX) view.scaleX = lease.original.scaleX
            if (view.scaleY == lease.writtenScaleY) view.scaleY = lease.original.scaleY
            onPositionChanged(view)
        }
        if (release) ElasticViewTransforms.leases.release(view, lease)
    }

    override fun onViewAttachedToWindow(view: View) = Unit
    override fun onViewDetachedFromWindow(view: View) = stop()

    private inner class TextPresser(view: View) {
        private val reference = WeakReference(view)
        private val pivotX = view.pivotX
        private val pivotY = view.pivotY
        private var writtenScaleX = view.scaleX
        private var writtenScaleY = view.scaleY

        fun apply(depth: Float): Boolean {
            val view = reference.get() ?: return false
            if (!view.isAttachedToWindow || view.scaleX != writtenScaleX || view.scaleY != writtenScaleY ||
                view.pivotX != pivotX || view.pivotY != pivotY) return false
            writtenScaleX = 1f - depth
            writtenScaleY = 1f - depth
            view.scaleX = writtenScaleX
            view.scaleY = writtenScaleY
            view.invalidate()
            return true
        }

        fun restore() {
            val view = reference.get() ?: return
            if (view.scaleX == writtenScaleX) view.scaleX = 1f
            if (view.scaleY == writtenScaleY) view.scaleY = 1f
            view.invalidate()
        }
    }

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
        /** The pressed pose stops short of the peak; the spring's matched velocity carries the rest. */
        private const val PRESS_SHARE = .6f
        private const val TEXT_DEPTH_MAX = .08f
        /** The text axis is a scale fraction, so its rest tolerance is a share of the text size. */
        private const val TEXT_REST_TOLERANCE = .0005f
        private const val TEXT_REST_PENDING = .01f
        /** Fastest press the hand-over velocity is derived from, in landing progress per second. */
        private const val PRESS_RATE_LIMIT = 60f
        /** 一次按压最多推进的进度：慢帧把整个窗口一步跨完时，姿态也至少分两帧长出来。 */
        private const val PRESS_STEP_LIMIT = .5f
        /** 平移归属判断的容差（px）：分层写入者的浮点重组可能差最后一位。 */
        private const val TRANSLATION_EPSILON = .01f

        fun start(view: View, landing: ReturnRecoilLanding,
                  spring: LumenSpringSpec = ReturnRecoilPolicy.LANDING_SPRING,
                  onPositionChanged: (View) -> Unit = ::invalidateSurfaces,
                  seed: ReturnRecoilState? = null): ElasticReturnRecoil? {
            if (!LumenRecoilConfig.enabled || LumenRecoilConfig.strength <= 0f) return null
            if (!view.isAttachedToWindow || !view.isShown || !ValueAnimator.areAnimatorsEnabled() ||
                view.width <= 0 || view.height <= 0 || view.scaleX <= 0f || view.scaleY <= 0f ||
                !landing.travel.left.isFinite() || !landing.travel.top.isFinite() ||
                !landing.travel.right.isFinite() || !landing.travel.bottom.isFinite() ||
                (landing.travel.left == 0f && landing.travel.top == 0f &&
                    landing.travel.right == 0f && landing.travel.bottom == 0f && !landing.hasTitle)) return null
            val previous = ElasticViewTransforms.leases.owner(view)
            if (previous != null && !previous.returnRecoil) return null
            val current = ElasticViewTransforms.leases.current(view)
            // 位移被别的层写过不算被顶掉（它是可叠加的）；缩放被改过才是真被别人接管了。
            if (previous != null && current != null &&
                (view.scaleX != current.writtenScaleX || view.scaleY != current.writtenScaleY)) {
                previous.cancel()
                return null
            }
            // 显式带来的姿态优先：它是按本控件几何换算过的，不能再被上一位占用者的原值覆盖。
            val previousState = seed ?: previous?.state
            previous?.relinquish?.invoke()
            return ElasticReturnRecoil(view, landing, spring, ReturnRecoilPolicy.DRIFT_SPRING,
                onPositionChanged, previousState)
        }

        fun cancel(view: View) {
            ElasticViewTransforms.leases.owner(view)?.cancel?.invoke()
        }

        /**
         * 接手另一段正在弹的回弹：姿态与动量一起换算到 [view] 的几何上，弹簧从交接处继续，
         * 不再补一次冲量。控件几何变了（收起后变矮）时用它换驱动，形变与速度都不跳。
         */
        internal fun resume(view: View, from: RecoilSession, spring: LumenSpringSpec,
                            onPositionChanged: (View) -> Unit): ElasticReturnRecoil? {
            val driver = start(view, RESUME_LANDING, spring, onPositionChanged,
                seedOf(from.pose(), view)) ?: return null
            driver.pressed = true
            // 接手时姿态已经到位：按压进度记为走完，放手不再补冲量。
            driver.pressApplied = 1f
            driver.pressTarget = 1f
            driver.release()
            return driver
        }

        /** 姿态按目标几何换算：压缩比例不变，浮移与速度补偿成局部到屏幕的映射连续。 */
        internal fun seedOf(pose: RecoilPose, view: View): ReturnRecoilState = ReturnRecoilState().apply {
            left.value = pose.squeezeLeft * view.width
            top.value = pose.squeezeTop * view.height
            right.value = pose.squeezeRight * view.width
            bottom.value = pose.squeezeBottom * view.height
            left.velocity = pose.velocityLeft * view.width
            top.velocity = pose.velocityTop * view.height
            right.velocity = pose.velocityRight * view.width
            bottom.velocity = pose.velocityBottom * view.height
            // 挤压比例换算后上/左沿会挪位，用浮移（连同它的速度）补回去，映射整体不变。
            driftX.value = pose.driftX + pose.squeezeLeft * pose.sourceWidth - left.value
            driftY.value = pose.driftY + pose.squeezeTop * pose.sourceHeight - top.value
            driftX.velocity = pose.velocityDriftX + pose.velocityLeft * pose.sourceWidth - left.velocity
            driftY.velocity = pose.velocityDriftY + pose.velocityTop * pose.sourceHeight - top.velocity
        }

        /** 只承载姿态的空落地：接手时不再产生新的挤压量。 */
        private val RESUME_LANDING = ReturnRecoilLanding(ReturnRecoilEdges(), ReturnRecoilEdges(), hasTitle = true)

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
                // A row must not float or expand into the neighbour it is stacked against.
                val siblings = FloatArray(parent.childCount * 4) { Float.NaN }
                for (index in 0 until parent.childCount) {
                    val sibling = parent.getChildAt(index)
                    if (sibling === view || sibling.visibility != View.VISIBLE ||
                        sibling.width <= 0 || sibling.height <= 0) continue
                    sibling.getLocationOnScreen(bounds)
                    siblings[index * 4] = bounds[0].toFloat()
                    siblings[index * 4 + 1] = bounds[1].toFloat()
                    siblings[index * 4 + 2] = (bounds[0] + sibling.width).toFloat()
                    siblings[index * 4 + 3] = (bounds[1] + sibling.height).toFloat()
                }
                val gaps = FloatArray(4)
                ElasticMotionGroupPolicy.neighborGaps(location[0].toFloat(), location[1].toFloat(),
                    (location[0] + view.width).toFloat(), (location[1] + view.height).toFloat(), siblings, gaps)
                if (gaps[0].isFinite()) left = minOf(left, gaps[0].coerceAtLeast(0f))
                if (gaps[1].isFinite()) top = minOf(top, gaps[1].coerceAtLeast(0f))
                if (gaps[2].isFinite()) right = minOf(right, gaps[2].coerceAtLeast(0f))
                if (gaps[3].isFinite()) bottom = minOf(bottom, gaps[3].coerceAtLeast(0f))
            }
            out.left = left.coerceAtLeast(0f)
            out.top = top.coerceAtLeast(0f)
            out.right = right.coerceAtLeast(0f)
            out.bottom = bottom.coerceAtLeast(0f)
        }

        // Parent transforms alone do not re-record descendant glass sampling origins.
        internal fun invalidateSurfaces(view: View) {
            view.invalidate()
            if (view is ViewGroup) for (index in 0 until view.childCount) {
                val child = view.getChildAt(index)
                if (child.visibility == View.VISIBLE) invalidateSurfaces(child)
            }
        }
    }
}
