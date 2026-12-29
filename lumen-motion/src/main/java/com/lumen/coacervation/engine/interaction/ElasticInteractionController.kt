// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.interaction

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.SystemClock
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewParent
import android.view.ViewTreeObserver
import android.widget.AbsSeekBar
import android.widget.CheckBox
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.RadioButton
import android.widget.TextView
import androidx.annotation.MainThread
import com.lumen.coacervation.engine.model.LumenEffectTuning
import com.lumen.coacervation.engine.morph.LumenMorphTile
import com.lumen.coacervation.engine.motion.AnimatorDurationScale
import com.lumen.coacervation.engine.motion.LumenSpringSpec
import com.lumen.coacervation.engine.motion.MotionTimeDomain
import com.lumen.coacervation.engine.motion.rethrowIfFatalMotionError
import com.lumen.coacervation.engine.touch.GlowConfig
import com.lumen.coacervation.engine.touch.GlowFrame
import com.lumen.coacervation.engine.touch.GlowState
import com.lumen.coacervation.engine.touch.TouchGlowRenderer
import com.lumen.coacervation.engine.widget.LumenNavigationBar
import com.lumen.coacervation.engine.widget.LumenSegmentScrubBar
import com.lumen.coacervation.engine.widget.LumenSlider
import com.lumen.coacervation.engine.widget.reachablePileRoomFor
import java.lang.ref.WeakReference

/**
 * One controller per module Activity/Dialog window, wrapping the original dispatch entry point.
 *
 * [dispatch] accepts window MotionEvents (raw coordinates are used for hit testing). Pass the real
 * original dispatcher exactly once through its lambda; do not also install this as an OnTouchListener.
 * Ordinary DOWN/MOVE/UP retain their original stream. A held drag sends one CANCEL through that same
 * dispatcher, then consumes the remainder. Plain UP restores geometry BEFORE dispatch so a click can
 * capture its anchor for ModalTitleMotion. No click, checked state, alpha or ViewPropertyAnimator is
 * owned here. [clear] restores immediately; [dispose] also removes root listeners.
 *
 * The tree is inspected only on DOWN. Later frames validate that cached path and update four View
 * properties plus one overlay; they never capture a bitmap or run an idle polling clock.
 */
@MainThread
public class ElasticInteractionController(
    private val root: View,
    private val notifyPositionChanged: (View) -> Unit = {},
    private val isExcluded: (View) -> Boolean = { it.tag == EXCLUDED_TAG },
    private val highlightColor: Int = Color.WHITE,
    /**
     * 每次按下新控件时读取一次：形变程度与触点光晕的倍率（[LumenEffectTuning.dragDeformation]、
     * [LumenEffectTuning.dragGlowIntensity]、[LumenEffectTuning.dragGlowRadius]）。
     */
    private val effectTuning: () -> LumenEffectTuning = { LumenEffectTuning.DEFAULT },
    /**
     * 按压/拖动/回弹三条弹簧轴共用的规格，默认 [LumenSpringSpec.DEFAULT]（引擎原样）。
     * 设计稿以"周期+弹跳"给参数时用 [LumenSpringSpec.ofResponseBounce] 换算。
     */
    private val springSpec: LumenSpringSpec = LumenSpringSpec.DEFAULT,
    /** 跟手位移的橡皮筋曲线，默认 [ElasticRubberCurve.TANH]（引擎原样）。 */
    private val rubberCurve: ElasticRubberCurve = ElasticRubberCurve.TANH
) {
    /** 下次按下时使用的行程规则；修改不影响已经开始的拖动和回弹。 */
    public var travelPolicy: ElasticTravelPolicy = ElasticTravelPolicy.AVOID_NEIGHBORS

    private enum class Motion { NONE, PRESS, DRAG, RELEASE }

    private val density = root.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(root.context).scaledTouchSlop.toFloat()
    private val gate = ElasticGestureGate()
    private val xAxis = ElasticSpringAxis()
    private val yAxis = ElasticSpringAxis()
    private val pressAxis = ElasticSpringAxis()
    private val handoffScaleX = ElasticSpringAxis()
    private val handoffScaleY = ElasticSpringAxis()
    private var recoilHandoff = false
    private val drag = ElasticVector()
    private val scale = ElasticVector(1f, 1f)
    private val rootLocation = IntArray(2)
    private val currentRootLocation = IntArray(2)
    private val choreographer by lazy(LazyThreadSafetyMode.NONE) { Choreographer.getInstance() }
    private val hitPoint = FloatArray(2)
    private val hitInverse = Matrix()
    private val path = ArrayList<GeometryStamp>()
    private var target: View? = null
    private var highlightHost: View? = null
    private var groupWidth = 0
    private var groupHeight = 0
    private var gapLeft = 0f
    private var gapTop = 0f
    private var gapRight = 0f
    private var gapBottom = 0f
    private val neighborGaps = FloatArray(4)
    private val retainedClipGaps = FloatArray(4)
    /** 同一侧尚未被越过（间隙 ≥ 0）的保留裁剪里最紧的那道；见 [ElasticVisibleExtent.retainedGap]。 */
    private val openClipGaps = FloatArray(4)
    private val fittedAxis = ElasticVector()
    private val roundedClipBounds = FloatArray(64 * 5)
    private var roundedClipCount = 0
    private var freezeForOutline = false
    private val retainedOutline = Outline()
    private val retainedOutlineRect = Rect()
    private val visibleCrop = Rect()
    /** 按下时形变组在视口与窗口内的可见段（组坐标）；见 [ElasticVisibleExtent]。 */
    private val visibleSpan = FloatArray(4)
    private var deformExtentX = 0f
    private var deformExtentY = 0f
    /** 等效 pivot（组坐标）；NaN 表示整轴可见，沿用 View 自身的 pivot。 */
    private var deformPivotX = Float.NaN
    private var deformPivotY = Float.NaN
    private var lease: ElasticTransformLeases.Lease<ElasticViewTransformOwner>? = null
    private var highlight: TouchHighlight? = null
    private var highlightAttached = false
    private var overflowPortal: ElasticOverflowPortal? = null
    private var motion = Motion.NONE
    private var pointerId = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var downY = 0f
    private var downLocalX = 0f
    private var downLocalY = 0f
    private var grabbedX = 0f
    private var grabbedY = 0f
    private var grabbedAppliedX = 0f
    private var grabbedAppliedY = 0f
    private var windowContentWidth = 0
    private var windowContentHeight = 0
    private var limit = 0f
    /** 本次按压的形变倍率，按下新控件时取自 [effectTuning]；回弹中重新抓住同一控件时沿用。 */
    private var deformation = 1f
    private var lastMoveTime = 0L
    private var motionStartedAt = 0L
    private var lastFrameNanos = 0L
    private var framePosted = false
    private var suppressRemainder = false
    /** 本次按下命中了协作控件（[COOPERATIVE_TAG]）：卡片形变，控件自己的事件流原样放行。 */
    private var cooperative = false
    private var cooperativeOwner: View? = null
    private var interceptParent: ViewParent? = null
    /**
     * 本次协作手势里控制器**亲手立过**"禁止拦截"的那一层。
     *
     * 中途 [clear]（失焦、几何失效、gate YIELD、多指、portal 失败、动画被关）按契约只收回
     * [interceptParent] 记录、**不放行**；可记录一旦清空，终止路径的 [endStream] 就再也放不掉那条禁令。
     * 这份字段替它兜底：只有真正放行时才清空，中途收尾一律留着（见 [releaseIntercept]）。
     * 非协作路径从不写它，取值与放行时机逐字不变。
     */
    private var cooperativeInterceptParent: ViewParent? = null
    private val clipReliefs = ArrayList<ClipRelief>()
    private var focusObserver: ViewTreeObserver? = null
    private var disposed = false
    /** 回弹安全阀按构造时的弹簧规格算一次，逐帧只做一次比较（§5 逐帧路径不重复计算）。 */
    private val settleDeadlineMillis = ElasticMotionPolicy.safetySettleMillis(springSpec)

    private val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
        if (!focused) clear()
    }
    private val targetAttachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) {
            if (view === highlightHost) clear()
        }
    }
    private val rootAttachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) { observeFocus() }
        override fun onViewDetachedFromWindow(view: View) {
            clear()
            stopObservingFocus()
        }
    }
    private val frame = Choreographer.FrameCallback { time -> animateFrame(time) }
    private val transformOwner = ElasticViewTransformOwner(
        relinquish = { target?.let(::relinquish) }, cancel = ::clear)

    init {
        root.addOnAttachStateChangeListener(rootAttachListener)
        if (root.isAttachedToWindow) observeFocus()
    }

    fun dispatch(event: MotionEvent, dispatchOriginal: (MotionEvent) -> Boolean): Boolean {
        if (disposed) return dispatchOriginal(event)
        try {
            return dispatchActive(event, dispatchOriginal)
        } catch (failure: Throwable) {
            clear()
            throw failure
        }
    }

    private fun dispatchActive(event: MotionEvent, original: (MotionEvent) -> Boolean): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            suppressRemainder = false
            begin(event)
            val preparedTarget = target
            val preparedLease = lease
            val handled = original(event)
            // Native ancestors must classify DOWN before adding an overlay makes the source dirty.
            // The original dispatcher may synchronously clear this controller, detach the source,
            // or start a transition; never install visuals into a superseded preparation.
            if (target !== preparedTarget || lease !== preparedLease) return handled
            // 祖先容器已把整段手势接管（回弹视口接住回弹）：内容没收到按下，不点亮高光。
            val claimed = preparedTarget != null && ElasticGestureClaim.claimedAbove(preparedTarget)
            if (!handled || !validGeometry() || claimed) clear() else activatePreparedPress()
            return handled
        }

        if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            val consumed = suppressRemainder
            // 手势流已终止（CANCEL）：即使按在协作控件上也照常放行祖先拦截，
            // 不要求宿主读懂引擎内部那个布尔（见 [endStream]）。
            endStream()
            suppressRemainder = false
            return if (consumed) true else original(event)
        }
        if (event.pointerCount != 1 || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN ||
            (pointerId != MotionEvent.INVALID_POINTER_ID && event.getPointerId(0) != pointerId)
        ) {
            clear()
            return if (suppressRemainder) true else original(event)
        }

        if (event.actionMasked == MotionEvent.ACTION_UP) {
            if (cooperative && motion == Motion.DRAG) {
                // 控件自己处理这次抬手（提交选中项）；卡片从当前姿态弹簧回位，事件照常放行。
                if (event.eventTime - lastMoveTime > 80L) {
                    xAxis.velocity = 0f
                    yAxis.velocity = 0f
                }
                gate.yield()
                pointerId = MotionEvent.INVALID_POINTER_ID
                releaseIntercept()
                motion = Motion.RELEASE
                motionStartedAt = SystemClock.uptimeMillis()
                lastFrameNanos = 0L
                scheduleFrame()
                return original(event)
            }
            if (suppressRemainder) {
                suppressRemainder = false
                releaseIntercept()
                gate.yield()
                pointerId = MotionEvent.INVALID_POINTER_ID
                if (motion == Motion.DRAG && validGeometry()) {
                    if (event.eventTime - lastMoveTime > 80L) {
                        xAxis.velocity = 0f
                        yAxis.velocity = 0f
                    }
                    motion = Motion.RELEASE
                    motionStartedAt = SystemClock.uptimeMillis()
                    lastFrameNanos = 0L
                    scheduleFrame()
                } else clear()
                return true
            }
            // A normal click may synchronously open a morphing modal from this exact View.
            // 手势流已终止（UP）：照常放行祖先拦截，协作控件也包括在内。
            endStream()
            return original(event)
        }

        if (event.actionMasked == MotionEvent.ACTION_MOVE && target != null) {
            if (!validGeometry() || !ValueAnimator.areAnimatorsEnabled() ||
                AnimatorDurationScale.current(root.context) <= 0f
            ) {
                clear()
                return if (suppressRemainder) true else original(event)
            }
            var decision = ElasticGestureDecision.OBSERVE
            val rawOffsetX = event.rawX - event.x
            val rawOffsetY = event.rawY - event.y
            // Batched MOVE history can contain a fast scroll before the hold deadline.
            for (index in 0 until event.historySize) {
                decision = gate.move(event.getHistoricalEventTime(index),
                    event.getHistoricalX(0, index) + rawOffsetX - downX,
                    event.getHistoricalY(0, index) + rawOffsetY - downY, touchSlop)
                if (decision == ElasticGestureDecision.YIELD) break
            }
            if (decision != ElasticGestureDecision.YIELD) {
                decision = gate.move(event.eventTime, event.rawX - downX, event.rawY - downY, touchSlop)
            }
            if (decision == ElasticGestureDecision.YIELD) {
                clear()
                return if (suppressRemainder) true else original(event)
            }
            if (decision == ElasticGestureDecision.CAPTURE || decision == ElasticGestureDecision.DRAG) {
                if (cooperative) {
                    // 协作控件保留完整事件流：不发 CANCEL、不吞后续事件，只把形变叠在它外面的卡片上。
                    if (motion != Motion.DRAG) {
                        // 从协作控件的父容器起禁止拦截：控件与卡片之间的中间容器也不能把事件截走。
                        interceptParent = cooperativeOwner?.parent ?: target?.parent
                        // 另记一份"本次协作手势亲手立过禁令的那一层"：中途 clear() 只收回 interceptParent，
                        // 终止路径靠它兜底放行（见 [releaseIntercept]）。
                        cooperativeInterceptParent = interceptParent
                        interceptParent?.requestDisallowInterceptTouchEvent(true)
                        motion = Motion.DRAG
                        relieveAncestorClipping()
                        overflowPortal?.attach()
                    }
                    dragTo(event.rawX - downX, event.rawY - downY, event.eventTime)
                    return original(event)
                }
                if (!suppressRemainder) {
                    // A parent may have intercepted DOWN despite a clickable descendant hit.
                    // The native pressed state confirms that this candidate received the stream;
                    // custom touch owners that do not set it retain their complete original input.
                    // 检查命中控件而非形变组：组可能是外层无点击语义的包裹层
                    // （GitHub 图标的角标 FrameLayout），它永远不会进入 pressed 状态，
                    // 而真正拿到事件流的里面那枚 ImageView 会。拿组来判会把长按拖动直接误杀。
                    val pressedView = highlightHost ?: target
                    if (pressedView?.isPressed != true) {
                        clear()
                        return original(event)
                    }
                    suppressRemainder = true
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    try { original(cancel) } finally { cancel.recycle() }
                    // Dispatching CANCEL may cause the application to replace/detach the target.
                    if (!validGeometry()) {
                        clear()
                        return true
                    }
                    interceptParent = target?.parent
                    interceptParent?.requestDisallowInterceptTouchEvent(true)
                    motion = Motion.DRAG
                    relieveAncestorClipping()
                    overflowPortal?.attach()
                }
                dragTo(event.rawX - downX, event.rawY - downY, event.eventTime)
                return true
            }
        }
        return if (suppressRemainder) true else original(event)
    }

    /** End local visuals synchronously. An already cancelled business stream stays cancelled to UP. */
    fun clear() {
        clearGesture(streamEnded = false)
    }

    /**
     * 手势流**已终止**（[MotionEvent.ACTION_UP] / [MotionEvent.ACTION_CANCEL]）时的收尾。
     *
     * [COOPERATIVE_TAG] 是公开契约、适用于引擎或宿主的任何控件，其中可能有人并不自管"禁止祖先拦截"。
     * 终止时若也不替它放行，就只能等下一次 ACTION_DOWN 的 `resetTouchState()` 复位——公开契约不该
     * 把这件事寄托在框架的兜底上，所以终止路径照常放行（[clearGesture] 的 `streamEnded = true`）。
     */
    private fun endStream() {
        clearGesture(streamEnded = true)
    }

    private fun clearGesture(streamEnded: Boolean) {
        gate.yield()
        pointerId = MotionEvent.INVALID_POINTER_ID
        // 协作控件自己握着这条"禁止拦截"（LumenSegmentScrubBar / LumenNavigationBar 在 DOWN 就向整条祖先链请求了），
        // 控制器只是加码。ViewGroup 每层只有一个布尔：手势**进行中**替它放行会把控件自己的保护一起清掉，
        // 页面滚动容器立刻在下一个 MOVE 抢走整段手势、页面开始纵向滚动，控件只收到一个 CANCEL。
        // 手势已终止时照常放行：残留有界（每个 ViewGroup 的 ACTION_DOWN 都会 resetTouchState 清标志），
        // 而宿主可能根本不自管这条禁令，不能让它悬着。
        // 中途收尾只收回 interceptParent；cooperativeInterceptParent 留着，终止路径靠它兜底放行，
        // 所以这里**不得**顺手清掉那份兜底记录。
        val cooperativeHeld = cooperative
        cooperative = false
        cooperativeOwner = null
        releaseIntercept(allowCooperativeRelease = streamEnded || !cooperativeHeld)
        removeVisual(restore = true, releaseLease = true)
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        endStream()
        root.removeOnAttachStateChangeListener(rootAttachListener)
        stopObservingFocus()
    }

    private fun begin(event: MotionEvent) {
        gate.yield()
        releaseIntercept()
        pointerId = MotionEvent.INVALID_POINTER_ID
        if (event.pointerCount != 1 || !root.isAttachedToWindow || !root.hasWindowFocus() ||
            !ValueAnimator.areAnimatorsEnabled() || AnimatorDurationScale.current(root.context) <= 0f ||
            !event.rawX.isFinite() || !event.rawY.isFinite()
        ) {
            clear()
            return
        }
        root.getLocationOnScreen(rootLocation)
        // A full-content dismiss scrim may exclude status/navigation bars but still fill its window.
        @Suppress("DEPRECATION")
        val systemInsets = root.rootWindowInsets
        @Suppress("DEPRECATION")
        val horizontalInsets = (systemInsets?.systemWindowInsetLeft ?: 0) +
            (systemInsets?.systemWindowInsetRight ?: 0)
        @Suppress("DEPRECATION")
        val verticalInsets = (systemInsets?.systemWindowInsetTop ?: 0) +
            (systemInsets?.systemWindowInsetBottom ?: 0)
        windowContentWidth = (root.width - horizontalInsets).coerceAtLeast(1)
        windowContentHeight = (root.height - verticalInsets).coerceAtLeast(1)
        val localX = event.rawX - rootLocation[0]
        val localY = event.rawY - rootLocation[1]
        var leftEdge = 24f * density
        var rightEdge = leftEdge
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rootInsets = root.rootWindowInsets
            if (rootInsets != null) {
                leftEdge = maxOf(leftEdge, SystemGestureInsetsApi29.left(rootInsets).toFloat())
                rightEdge = maxOf(rightEdge, SystemGestureInsetsApi29.right(rootInsets).toFloat())
            }
        }
        if (localX <= leftEdge || localX >= root.width - rightEdge) {
            clear()
            return
        }
        val hitPath = ArrayList<View>()
        val hit = hitTarget(root, localX, localY, hitPath, 0)
        val view = hit?.view
        if (view == null) {
            clear()
            return
        }
        // 协作控件保留自己的手势；形变交给包着它的卡片（它自己有轨道表面也不当形变组）。
        cooperative = false
        cooperativeOwner = null
        val owner = hitPath.lastOrNull { it.tag == COOPERATIVE_TAG }
        val group = if (owner == null) resolveMotionGroup(view, hitPath) else {
            cooperative = true
            cooperativeOwner = owner
            resolveCooperativeGroup(owner)
        }
        if (group == null) {
            // 协作控件外面没有可形变的卡片（只剩窗口根或整屏容器）：不参与弹性，事件原样放行。
            clear()
            return
        }
        // highlightHost 必须在 removeVisual 之后赋值：removeVisual 会把它清空，
        // 而 continuing 分支之外每次新按压都会先清一次旧视觉。提前赋值会让本次
        // 命中的控件丢失，捕获门槛（看命中控件的 pressed 状态）随之失效——
        // GitHub 图标的形变组是外层角标 FrameLayout，永远不 pressed。
        val continuing = target === group && lease?.let { leases.owns(group, it) } == true
        var recoilPose: ElasticTransform? = null
        if (continuing) {
            stopFrames()
            path.clear()
            if (highlightHost !== view) {
                // The group keeps its transform lease, springs and overflow portal. Only the
                // hit child's local highlight and detach listener move to the new child.
                val nextHighlight = highlight?.forView(view)
                releaseHighlight()
                highlight = nextHighlight
                view.addOnAttachStateChangeListener(targetAttachListener)
            }
        } else {
            // 先取调参：宿主 lambda 抛异常时还没有动过任何视觉与租约。
            val tuning = effectTuning()
            removeVisual(restore = true, releaseLease = true)
            val previousOwner = leases.owner(group)
            recoilHandoff = previousOwner?.returnRecoil == true
            previousOwner?.relinquish?.invoke()
            ElasticViewTransforms.yieldDepth(group)
            val observed = ElasticViewTransforms.capture(group)
            val owned = leases.acquire(group, transformOwner, observed)
            lease = owned
            target = group
            xAxis.reset(observed.translationX - owned.original.translationX)
            yAxis.reset(observed.translationY - owned.original.translationY)
            deformation = tuning.dragDeformation
            if (recoilHandoff) {
                pressAxis.reset()
                recoilPose = observed
            } else {
                pressAxis.reset(ElasticDeformationTuning.pressFromScale(
                    observed.scaleX / owned.original.scaleX, deformation))
            }
            highlight = TouchHighlight(view, density, highlightColor, tuning.dragGlowIntensity, tuning.dragGlowRadius)
            view.addOnAttachStateChangeListener(targetAttachListener)
        }
        highlightHost = view
        for (ancestor in hitPath) path.add(GeometryStamp(ancestor, relaxed = cooperative && ancestor === owner))
        downX = event.rawX
        downY = event.rawY
        downLocalX = hit.x
        downLocalY = hit.y
        pointerId = event.getPointerId(0)
        grabbedX = xAxis.value
        grabbedY = yAxis.value
        val activeOriginal = lease?.original
        grabbedAppliedX = if (activeOriginal != null) group.translationX - activeOriginal.translationX else 0f
        grabbedAppliedY = if (activeOriginal != null) group.translationY - activeOriginal.translationY else 0f
        xAxis.velocity = 0f
        yAxis.velocity = 0f
        lastMoveTime = event.eventTime
        limit = ElasticDeformationTuning.travelLimit(
            ElasticMotionPolicy.positionLimit(group.width, group.height, density), deformation)
        groupWidth = group.width
        groupHeight = group.height
        if (recoilPose != null) {
            val original = lease?.original ?: return
            ElasticMotionPolicy.scale(pressAxis.value, xAxis.value, yAxis.value, limit, scale)
            handoffScaleX.reset(recoilPose.scaleX / original.scaleX -
                ElasticDeformationTuning.scale(scale.x, deformation))
            handoffScaleY.reset(recoilPose.scaleY / original.scaleY -
                ElasticDeformationTuning.scale(scale.y, deformation))
        }
        if (!continuing) {
            var prepared: ElasticOverflowPortal? = null
            prepared = ElasticOverflowPortal.prepare(group, root, ::validGeometry) {
                if (overflowPortal === prepared) clear()
            }
            overflowPortal = prepared
        }
        captureGroupGaps(group)
        captureRetainedClipGaps(group)
        captureDeformExtent()
        gate.begin(event.eventTime)
        motion = Motion.PRESS
        motionStartedAt = SystemClock.uptimeMillis()
    }

    private fun activatePreparedPress() {
        val view = highlightHost ?: target ?: return
        val visual = highlight ?: return
        if (!highlightAttached) {
            view.overlay.add(visual)
            highlightAttached = true
        }
        highlight?.moveTo(downLocalX, downLocalY)
        scheduleFrame()
    }

    private fun dragTo(dx: Float, dy: Float, eventTime: Long) {
        ElasticMotionPolicy.dragFrom(grabbedX, grabbedY, dx, dy, touchSlop, limit, drag, rubberCurve)
        // 全向可拖：把行程上限同时作为每个方向的最低预算传给钳制——否则 WRAP_CONTENT
        // 父容器里最后一个子元素的尾边间隙为 0，该方向（典型如向下）被整体钳死。
        // 朝相邻卡片的方向不越过邻居（网格、瀑布流、横向轮播），见 captureGroupGaps。
        ElasticMotionGroupPolicy.clampToParent(
            drag.x, drag.y, gapLeft, gapTop, gapRight, gapBottom, drag)
        val elapsed = eventTime - lastMoveTime
        xAxis.velocity = ElasticMotionPolicy.releaseVelocity(xAxis.value, drag.x, elapsed, limit)
        yAxis.velocity = ElasticMotionPolicy.releaseVelocity(yAxis.value, drag.y, elapsed, limit)
        xAxis.value = drag.x
        yAxis.value = drag.y
        lastMoveTime = eventTime
        highlight?.moveTo(downLocalX + dx, downLocalY + dy)
        applyVisual()
        if (!pressAxis.atRest(1f, .0003f) || !handoffScaleX.atRest(0f, .0003f) ||
            !handoffScaleY.atRest(0f, .0003f)) scheduleFrame()
    }

    private fun animateFrame(timeNanos: Long) {
        framePosted = false
        val durationScale = AnimatorDurationScale.current(root.context)
        if (!validGeometry() || !ValueAnimator.areAnimatorsEnabled() || durationScale <= 0f) {
            clear()
            return
        }
        val rawSeconds = if (lastFrameNanos == 0L) 1f / 120f
        else ((timeNanos - lastFrameNanos).coerceAtLeast(0L) / 1_000_000_000.0).toFloat()
        val seconds = rawSeconds.coerceAtMost(.05f) / durationScale.coerceAtLeast(.01f)
        lastFrameNanos = timeNanos
        val pressed = if (motion == Motion.RELEASE) 0f else 1f
        pressAxis.advance(seconds, pressed, springSpec.stiffness, springSpec.dampingRatio)
        if (recoilHandoff) {
            handoffScaleX.advance(seconds, 0f, springSpec.stiffness, springSpec.dampingRatio)
            handoffScaleY.advance(seconds, 0f, springSpec.stiffness, springSpec.dampingRatio)
        }
        if (motion == Motion.RELEASE) {
            xAxis.advance(seconds, 0f, springSpec.stiffness, springSpec.dampingRatio)
            yAxis.advance(seconds, 0f, springSpec.stiffness, springSpec.dampingRatio)
        }
        val rest = pressAxis.atRest(pressed, .0003f) &&
            handoffScaleX.atRest(0f, .0003f) && handoffScaleY.atRest(0f, .0003f) &&
            (motion != Motion.RELEASE || (xAxis.atRest(0f, .025f * density) &&
                yAxis.atRest(0f, .025f * density)))
        // 回弹以弹簧静止为准；安全阀按当前弹簧与系统动画倍率自适应，不因慢放提前截断。
        val expired = motion != Motion.DRAG &&
            SystemClock.uptimeMillis() - motionStartedAt >=
                MotionTimeDomain.wallDurationMs(settleDeadlineMillis, durationScale).coerceAtLeast(1L)
        if ((rest || expired) && motion == Motion.RELEASE) {
            clear()
            return
        }
        if (rest || expired) {
            pressAxis.reset(pressed)
            handoffScaleX.reset()
            handoffScaleY.reset()
        }
        applyVisual()
        if (!rest && !expired) scheduleFrame() else lastFrameNanos = 0L
    }

    private fun applyVisual() {
        val view = target ?: return
        val owned = lease ?: return
        if (!leases.owns(view, owned)) return
        val original = owned.original
        ElasticMotionPolicy.scale(pressAxis.value, xAxis.value, yAxis.value, limit, scale)
        val capPx = ElasticMotionGroupPolicy.STRETCH_CAP_DP * density
        var tx = original.translationX + xAxis.value
        var ty = original.translationY + yAxis.value
        var sx = original.scaleX * ElasticVisibleExtent.scale(
            ElasticDeformationTuning.scale(scale.x, deformation) + handoffScaleX.value, groupWidth, deformExtentX, capPx)
        var sy = original.scaleY * ElasticVisibleExtent.scale(
            ElasticDeformationTuning.scale(scale.y, deformation) + handoffScaleY.value, groupHeight, deformExtentY, capPx)
        // 裁剪拟合与方向保护都以等效 pivot 为准：拟合出的平移是"可见段中心"的位移，
        // 写回 View 前再换算回真实 pivot。整轴可见时等效 pivot 就是 View 的 pivot，结果逐位不变。
        val pivotX = if (deformPivotX.isNaN()) view.pivotX else deformPivotX
        val pivotY = if (deformPivotY.isNaN()) view.pivotY else deformPivotY
        ElasticClipGeometry.fitAxis(xAxis.value, sx, visibleCrop.width().toFloat(), pivotX - visibleCrop.left,
            retainedClipGaps[0], retainedClipGaps[2], fittedAxis)
        tx = original.translationX + fittedAxis.x + ElasticVisibleExtent.pivotShift(pivotX, view.pivotX, fittedAxis.y)
        sx = fittedAxis.y
        ElasticClipGeometry.fitAxis(yAxis.value, sy, visibleCrop.height().toFloat(), pivotY - visibleCrop.top,
            retainedClipGaps[1], retainedClipGaps[3], fittedAxis)
        ty = original.translationY + fittedAxis.x + ElasticVisibleExtent.pivotShift(pivotY, view.pivotY, fittedAxis.y)
        sy = fittedAxis.y
        val fraction = if (freezeForOutline) 0f else ElasticClipGeometry.roundedFraction(
            tx - original.translationX, ty - original.translationY, sx, sy,
            visibleCrop.width().toFloat(), visibleCrop.height().toFloat(), view.pivotX - visibleCrop.left, view.pivotY - visibleCrop.top,
            roundedClipBounds, roundedClipCount)
        if (fraction < 1f) {
            tx = original.translationX + (tx - original.translationX) * fraction
            ty = original.translationY + (ty - original.translationY) * fraction
            sx = 1f + (sx - 1f) * fraction
            sy = 1f + (sy - 1f) * fraction
        }
        // 只有形变真的变了才通知宿主：按住不动时不该产生 transform-only 批次，免得把"只有表面自己在动"
        // 的标记混进无关帧；真正的滚动仍按窗口滚动监听与 notifyScrollPositionChanged 照常抑制。
        val moved = view.translationX != tx || view.translationY != ty || view.scaleX != sx || view.scaleY != sy
        owned.record(tx, ty, sx, sy)
        view.translationX = tx
        view.translationY = ty
        view.scaleX = sx
        view.scaleY = sy
        highlight?.update(pressAxis.value, xAxis.value, yAxis.value, xAxis.velocity, yAxis.velocity,
            (tx - original.translationX) - grabbedAppliedX, (ty - original.translationY) - grabbedAppliedY)
        if (moved) {
            notifyPositionChanged(view)
            overflowPortal?.invalidateIfOverflowing()
        }
    }

    /**
     * 协作控件自己不做形变组：往上找第一层有表面的卡片。窗口根、整屏容器、只承载的容器与滚动视口
     * 都不当形变组；一路找不到就返回 null，让这次按下不参与弹性。
     */
    private fun resolveCooperativeGroup(owner: View): View? {
        var node = owner.parent as? View
        while (node != null && node !== root) {
            val surface = node.background?.alpha ?: 0 > 0
            val fillsWindow = node.width >= windowContentWidth * .9f && node.height >= windowContentHeight * .9f
            if (surface && !fillsWindow && node.tag != CONTAINER_TAG && !ElasticClipPolicy.isViewport(node)) return node
            node = node.parent as? View
        }
        return null
    }

    /** The visual unit that must bounce: the hit view promoted to its surface owner. */
    private fun resolveMotionGroup(view: View, hitPath: List<View>): View {
        val chain = ArrayList<View>(hitPath.size)
        var node: View? = view
        while (node != null) {
            chain.add(node)
            if (node === root) break
            node = node.parent as? View ?: break
        }
        if (chain.size < 2) return view
        // 按在回弹目标本身上：接过它的姿态继续拖。按在它的后代上：各走各的运动组，
        // 子控件的按压/点击不能把祖先还在弹的那段动画掐掉（并行动画，互不影响）。
        for (candidate in chain) {
            if (candidate === view && leases.owner(candidate)?.returnRecoil == true) return candidate
            if (recoilHandoff && candidate === target && leases.owner(candidate) === transformOwner) return candidate
        }
        val nodes = ArrayList<ElasticGroupNode>(chain.size)
        for (v in chain) nodes.add(ElasticGroupNode(
            hasSurface = v.background?.alpha ?: 0 > 0,
            fillsWindow = v.width >= windowContentWidth * .9f && v.height >= windowContentHeight * .9f,
            containerOnly = v.tag == CONTAINER_TAG || ElasticClipPolicy.isViewport(v),
            childCount = (v as? ViewGroup)?.childCount ?: 0))
        var depth = ElasticMotionGroupPolicy.promotionDepth(nodes).coerceAtMost(chain.lastIndex)
        // A tight wrapper (the badge frame around the GitHub icon) leaves the promoted node
        // zero travel room once clampToParent runs; climb until some parent adds slack.
        // Window-fillers and the root never become the drag unit.
        val slack = 4f * density
        while (depth < chain.lastIndex) {
            val parent = chain[depth + 1]
            if (parent === root || parent !is ViewGroup || parent.tag == CONTAINER_TAG ||
                ElasticClipPolicy.isViewport(parent)) break
            if (parent.width >= windowContentWidth * .9f && parent.height >= windowContentHeight * .9f) break
            val current = chain[depth]
            if (!ElasticMotionGroupPolicy.isTightWrap(
                    (current.left - parent.paddingLeft).coerceAtLeast(0).toFloat(),
                    (current.top - parent.paddingTop).coerceAtLeast(0).toFloat(),
                    (parent.width - parent.paddingRight - current.right).coerceAtLeast(0).toFloat(),
                    (parent.height - parent.paddingBottom - current.bottom).coerceAtLeast(0).toFloat(),
                    slack)
            ) break
            depth++
        }
        return chain[depth]
    }

    /**
     * 每个方向的行程上限（px），只在按下时算一次：
     * 父容器内缘按 max(间隙, limit) 放行；朝同层兄弟时不越过兄弟（留出拉伸余量）。
     * 竖向列表里只有上下有邻居；网格、瀑布流、横向轮播里四个方向都可能有。
     */
    private fun captureGroupGaps(group: View) {
        val parent = group.parent as? ViewGroup ?: run {
            gapLeft = limit; gapTop = limit; gapRight = limit; gapBottom = limit; return
        }
        val policy = travelPolicy
        if (policy == ElasticTravelPolicy.PARENT_BOUNDS) {
            gapLeft = ElasticMotionGroupPolicy.travelBound((group.left - parent.paddingLeft).toFloat(),
                Float.POSITIVE_INFINITY, limit, 0f, policy)
            gapTop = ElasticMotionGroupPolicy.travelBound((group.top - parent.paddingTop).toFloat(),
                Float.POSITIVE_INFINITY, limit, 0f, policy)
            gapRight = ElasticMotionGroupPolicy.travelBound((parent.width - parent.paddingRight - group.right).toFloat(),
                Float.POSITIVE_INFINITY, limit, 0f, policy)
            gapBottom = ElasticMotionGroupPolicy.travelBound((parent.height - parent.paddingBottom - group.bottom).toFloat(),
                Float.POSITIVE_INFINITY, limit, 0f, policy)
            return
        }
        val count = parent.childCount
        val needed = count * 4
        if (siblingsScratch.size < needed) siblingsScratch = FloatArray(needed)
        val siblings = siblingsScratch
        siblings.fill(Float.NaN, 0, needed)
        for (index in 0 until count) {
            val sibling = parent.getChildAt(index)
            if (sibling === group || sibling.visibility != View.VISIBLE || sibling.width <= 0 || sibling.height <= 0) continue
            siblings[index * 4] = sibling.left + sibling.translationX
            siblings[index * 4 + 1] = sibling.top + sibling.translationY
            siblings[index * 4 + 2] = sibling.right + sibling.translationX
            siblings[index * 4 + 3] = sibling.bottom + sibling.translationY
        }
        ElasticMotionGroupPolicy.neighborGaps(group.left.toFloat(), group.top.toFloat(),
            group.right.toFloat(), group.bottom.toFloat(), siblings, neighborGaps, needed)
        val margin = ElasticMotionGroupPolicy.STRETCH_CAP_DP * density
        fun bound(parentGap: Int, neighbor: Float) =
            ElasticMotionGroupPolicy.travelBound(parentGap.coerceAtLeast(0).toFloat(), neighbor, limit, margin)
        gapLeft = bound(group.left - parent.paddingLeft, neighborGaps[0])
        gapTop = bound(group.top - parent.paddingTop, neighborGaps[1])
        gapRight = bound(parent.width - parent.paddingRight - group.right, neighborGaps[2])
        gapBottom = bound(parent.height - parent.paddingBottom - group.bottom, neighborGaps[3])
    }

    private var siblingsScratch = FloatArray(0)

    private fun validGeometry(): Boolean {
        val view = target ?: return false
        val owned = lease ?: return false
        if (disposed || !root.hasWindowFocus() || !leases.owns(view, owned)) return false
        if (overflowPortal?.ownedClipsValid() == false) return false
        root.getLocationOnScreen(currentRootLocation)
        if (currentRootLocation[0] != rootLocation[0] || currentRootLocation[1] != rootLocation[1]) return false
        for (index in path.indices) {
            val stamp = path[index]
            if (!stamp.matches(if (stamp.view.get() === view) owned else null)) return false
        }
        return true
    }

    /** Capture once per press, in each ancestor's visible (scrolled) coordinates. */
    private fun captureRetainedClipGaps(group: View) {
        visibleCrop.set(0, 0, groupWidth, groupHeight)
        overflowPortal?.copyVisibleBounds(visibleCrop)
        retainedClipGaps.fill(Float.POSITIVE_INFINITY)
        openClipGaps.fill(Float.POSITIVE_INFINITY)
        val pageCropEdges = overflowPortal?.pageCropEdges ?: 0
        fun retain(index: Int, edge: Int, gap: Float) {
            val retained = ElasticClipGeometry.retainedGap(gap, pageCropEdges and edge != 0)
            retainedClipGaps[index] = minOf(retainedClipGaps[index], retained)
            if (retained >= 0f) openClipGaps[index] = minOf(openClipGaps[index], retained)
        }
        roundedClipCount = 0
        freezeForOutline = false
        visibleSpan[0] = visibleCrop.left.toFloat()
        visibleSpan[1] = visibleCrop.top.toFloat()
        visibleSpan[2] = visibleCrop.right.toFloat()
        visibleSpan[3] = visibleCrop.bottom.toFloat()
        val original = lease?.original ?: return
        var parent = group.parent as? View ?: return
        var x = group.left + original.translationX - parent.scrollX
        var y = group.top + original.translationY - parent.scrollY
        var borrowing = true
        var reliefCount = 0
        var depth = 0
        while (depth++ < 64) {
            val action = ElasticClipPolicy.action(parent === root,
                ElasticClipPolicy.isViewport(parent), parent.tag == CONTAINER_TAG)
            val container = parent as? ViewGroup
            // A release regrab can still own the previous clip reliefs.
            val saved = clipReliefs.firstOrNull { it.view === parent }
            var children = saved?.clipChildren ?: container?.clipChildren ?: false
            var padding = saved?.clipToPadding ?: container?.clipToPadding ?: false
            if (action == ElasticClipAction.STOP) {
                // 视口与窗口决定用户实际看到哪一段；它们的裁剪从不放行。
                val inset = padding && container != null
                visibleSpan[0] = maxOf(visibleSpan[0], (if (inset) parent.paddingLeft else 0) - x)
                visibleSpan[1] = maxOf(visibleSpan[1], (if (inset) parent.paddingTop else 0) - y)
                visibleSpan[2] = minOf(visibleSpan[2], parent.width - (if (inset) parent.paddingRight else 0) - x)
                visibleSpan[3] = minOf(visibleSpan[3], parent.height - (if (inset) parent.paddingBottom else 0) - y)
            }
            if (borrowing && action != ElasticClipAction.STOP && reliefCount < 32) {
                if (children || padding) reliefCount++
                if (action == ElasticClipAction.RELIEVE) children = false
                padding = false
            }
            fun constrain(left: Float, top: Float, right: Float, bottom: Float,
                          horizontal: Boolean = true, vertical: Boolean = true) {
                if (horizontal) retain(0, ElasticClipGeometry.CROP_LEFT, x + visibleCrop.left - left)
                if (vertical) retain(1, ElasticClipGeometry.CROP_TOP, y + visibleCrop.top - top)
                if (horizontal) retain(2, ElasticClipGeometry.CROP_RIGHT, right - x - visibleCrop.right)
                if (vertical) retain(3, ElasticClipGeometry.CROP_BOTTOM, bottom - y - visibleCrop.bottom)
            }
            if (children || parent === root || parent is ElasticClipBoundary) {
                constrain(0f, 0f, parent.width.toFloat(), parent.height.toFloat(),
                    horizontal = overflowPortal?.bridgesClip(parent) != true,
                    vertical = overflowPortal?.bridgesClip(parent) != true)
            }
            if (padding && (parent.paddingLeft != 0 || parent.paddingTop != 0 ||
                    parent.paddingRight != 0 || parent.paddingBottom != 0)) {
                constrain(parent.paddingLeft.toFloat(), parent.paddingTop.toFloat(),
                    (parent.width - parent.paddingRight).toFloat(),
                    (parent.height - parent.paddingBottom).toFloat(),
                    horizontal = overflowPortal?.bridgesClip(parent) != true &&
                        overflowPortal?.bridgesPanelPadding(parent) != true,
                    vertical = overflowPortal?.bridgesClip(parent) != true &&
                        overflowPortal?.bridgesPanelPadding(parent) != true)
            }
            parent.clipBounds?.let {
                constrain(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat())
            }
            if (parent.clipToOutline) {
                retainedOutline.setEmpty()
                val read = try {
                    parent.outlineProvider?.getOutline(parent, retainedOutline)
                    true
                } catch (error: Throwable) {
                    rethrowIfFatalMotionError(error)
                    false
                }
                if (!read) freezeForOutline = true
                else if (retainedOutline.canClip()) {
                    if (retainedOutline.getRect(retainedOutlineRect)) {
                        val rect = retainedOutlineRect
                        val bridged = overflowPortal?.bridgesClip(parent) == true
                        constrain(rect.left.toFloat(), rect.top.toFloat(), rect.right.toFloat(), rect.bottom.toFloat(),
                            horizontal = !bridged, vertical = !bridged)
                        if (!bridged && retainedOutline.radius > 0f && roundedClipCount < 64) {
                            val offset = roundedClipCount++ * 5
                            roundedClipBounds[offset] = rect.left - x - visibleCrop.left
                            roundedClipBounds[offset + 1] = rect.top - y - visibleCrop.top
                            roundedClipBounds[offset + 2] = rect.right - x - visibleCrop.left
                            roundedClipBounds[offset + 3] = rect.bottom - y - visibleCrop.top
                            roundedClipBounds[offset + 4] = retainedOutline.radius
                        }
                    } else freezeForOutline = true // path outlines have no public readable geometry
                }
            }
            if (action != ElasticClipAction.RELIEVE || reliefCount >= 32) borrowing = false
            if (parent === root) break
            val outer = parent.parent as? View ?: break
            x += parent.left + parent.translationX - outer.scrollX
            y += parent.top + parent.translationY - outer.scrollY
            parent = outer
        }
    }

    /**
     * 形变组某一侧被视口或窗口藏起、且那条边在任何可达姿态下都回不到屏幕上（展开后高过视口的
     * 首级手风琴）时，这一轴改按可见段形变，见 [ElasticVisibleExtent]。整轴可见、或只是部分露出的
     * 普通行，保持原有的整组形变与裁剪契约。
     */
    private fun captureDeformExtent() {
        deformExtentX = groupWidth.toFloat()
        deformExtentY = groupHeight.toFloat()
        deformPivotX = Float.NaN
        deformPivotY = Float.NaN
        val left = visibleSpan[0]
        val top = visibleSpan[1]
        val right = visibleSpan[2]
        val bottom = visibleSpan[3]
        val width = right - left
        val height = bottom - top
        val hiddenLeft = ElasticVisibleExtent.unreachable(left, width, limit, deformation)
        val hiddenRight = ElasticVisibleExtent.unreachable(groupWidth - right, width, limit, deformation)
        val hiddenTop = ElasticVisibleExtent.unreachable(top, height, limit, deformation)
        val hiddenBottom = ElasticVisibleExtent.unreachable(groupHeight - bottom, height, limit, deformation)
        if (hiddenLeft || hiddenRight) {
            deformExtentX = width
            deformPivotX = (left + right) / 2
        }
        if (hiddenTop || hiddenBottom) {
            deformExtentY = height
            deformPivotY = (top + bottom) / 2
        }
        // 被藏起那一侧的邻居与父容器内缘同样在视口之外：避让它们只会白白压短行程。
        gapLeft = ElasticVisibleExtent.travelBound(gapLeft, hiddenLeft, limit)
        gapTop = ElasticVisibleExtent.travelBound(gapTop, hiddenTop, limit)
        gapRight = ElasticVisibleExtent.travelBound(gapRight, hiddenRight, limit)
        gapBottom = ElasticVisibleExtent.travelBound(gapBottom, hiddenBottom, limit)
        // 补画条带会把源像素画到原生裁剪之外，由它自己的页面裁剪规则决定；这里只放行原生视口藏起的边。
        if (overflowPortal != null) return
        retainedClipGaps[0] = ElasticVisibleExtent.retainedGap(retainedClipGaps[0], openClipGaps[0], hiddenLeft)
        retainedClipGaps[1] = ElasticVisibleExtent.retainedGap(retainedClipGaps[1], openClipGaps[1], hiddenTop)
        retainedClipGaps[2] = ElasticVisibleExtent.retainedGap(retainedClipGaps[2], openClipGaps[2], hiddenRight)
        retainedClipGaps[3] = ElasticVisibleExtent.retainedGap(retainedClipGaps[3], openClipGaps[3], hiddenBottom)
    }

    private fun scheduleFrame() {
        if (framePosted || disposed || motion == Motion.NONE) return
        framePosted = true
        choreographer.postFrameCallback(frame)
    }

    private fun stopFrames() {
        if (framePosted) choreographer.removeFrameCallback(frame)
        framePosted = false
        lastFrameNanos = 0L
    }

    private fun removeVisual(restore: Boolean, releaseLease: Boolean) {
        stopFrames()
        handoffScaleX.reset()
        handoffScaleY.reset()
        recoilHandoff = false
        overflowPortal?.detach()
        overflowPortal = null
        val view = target
        val owned = lease
        motion = Motion.NONE
        target = null
        lease = null
        path.clear()
        restoreAncestorClipping()
        releaseHighlight()
        if (view != null) {
            if (owned != null && leases.owns(view, owned)) {
                if (restore) {
                    // An external animator can take a property while pressed. Never overwrite it.
                    if (view.translationX == owned.writtenX) view.translationX = owned.original.translationX
                    if (view.translationY == owned.writtenY) view.translationY = owned.original.translationY
                    if (view.scaleX == owned.writtenScaleX) view.scaleX = owned.original.scaleX
                    if (view.scaleY == owned.writtenScaleY) view.scaleY = owned.original.scaleY
                }
                if (releaseLease) leases.release(view, owned)
                if (restore) notifyPositionChanged(view)
            }
        }
    }

    private fun releaseHighlight() {
        val host = highlightHost
        host?.removeOnAttachStateChangeListener(targetAttachListener)
        if (highlightAttached) highlight?.let { host?.overlay?.remove(it) }
        highlight = null
        highlightHost = null
        highlightAttached = false
    }

    /** Preserve the first baseline when another window/controller acquires this same View. */
    private fun relinquish(view: View) {
        if (target !== view) return
        gate.yield()
        pointerId = MotionEvent.INVALID_POINTER_ID
        // 让位是**中途**收尾（手势流还在跑）：协作控件的禁令同样只收回记录、不替它放行，
        // 终止路径靠 cooperativeInterceptParent 兜底放行。非协作态仍是原样的无条件放行。
        releaseIntercept(allowCooperativeRelease = !cooperative)
        removeVisual(restore = false, releaseLease = false)
    }

    /**
     * 放行祖先拦截。协作控件（[COOPERATIVE_TAG]）自己已经在 DOWN 请求过禁止拦截，
     * [allowCooperativeRelease] 为 false 时**只收回记录、不放行**：中途替它放行会让页面滚动容器抢走整段手势。
     *
     * 记录被中途收回之后 [cooperativeInterceptParent] 仍然留着"亲手立过禁令的那一层"，终止路径
     * （[endStream]）在 [interceptParent] 已空时用它兜底放行——否则中途清空过的那次手势到 UP / CANCEL
     * 就再也放不掉，禁令会悬到下一次 ACTION_DOWN 的 `resetTouchState()`。
     * 非协作路径从不写 [cooperativeInterceptParent]，兜底取值恒为 null，行为逐字不变。
     */
    private fun releaseIntercept(allowCooperativeRelease: Boolean = true) {
        val parent = interceptParent ?: cooperativeInterceptParent
        interceptParent = null
        if (!allowCooperativeRelease) return
        cooperativeInterceptParent = null
        parent?.requestDisallowInterceptTouchEvent(false)
    }

    /**
     * 拖动期临时放行祖先链的裁剪：拉伸与位移让形变组溢出自身布局边界，而祖先
     * 的 clipChildren/clipToPadding 默认 true，会把溢出部分裁成一条矩形断边。
     * 只在 DRAG 期间关闭（常态裁剪语义不变），收尾由 removeVisual 统一恢复。
     * clipToOutline 不动——IconAnchoredMotionLayer 之类的容器靠它做形变边界，
     * 且展开后自行恢复，不属于"矩形断框"的来源。
     */
    private fun relieveAncestorClipping() {
        if (overflowPortal != null) return // The portal preserves the exact native clips for all other content.
        val view = target ?: return
        var node = view.parent
        while (node != null && clipReliefs.size < 32) {
            val boundary = node as? View
            val action = ElasticClipPolicy.action(node === root,
                boundary != null && ElasticClipPolicy.isViewport(boundary), boundary?.tag == CONTAINER_TAG)
            if (action == ElasticClipAction.STOP) break
            val group = node as? ViewGroup
            if (group != null && (group.clipChildren || group.clipToPadding)) {
                var alreadyRelieved = false
                for (index in clipReliefs.indices) {
                    if (clipReliefs[index].view === group) {
                        alreadyRelieved = true
                        break
                    }
                }
                if (!alreadyRelieved) {
                    clipReliefs += ClipRelief(group, group.clipChildren, group.clipToPadding)
                }
                // Panel padding is travel room; its child bounds and outer ancestors stay protected.
                if (action == ElasticClipAction.RELIEVE) group.clipChildren = false
                group.clipToPadding = false
            }
            if (action == ElasticClipAction.PANEL_PADDING) break
            node = if (node === root) null else node.parent
        }
    }

    private fun restoreAncestorClipping() {
        for (index in clipReliefs.lastIndex downTo 0) {
            val relief = clipReliefs[index]
            relief.view.clipChildren = relief.clipChildren
            relief.view.clipToPadding = relief.clipToPadding
        }
        clipReliefs.clear()
    }

    /** 一次拖动放行的祖先裁剪原值；view 是强引用，存活期不超过一条手势流。 */
    private class ClipRelief(
        val view: ViewGroup,
        val clipChildren: Boolean,
        val clipToPadding: Boolean
    )

    private fun observeFocus() {
        stopObservingFocus()
        if (disposed || !root.isAttachedToWindow) return
        val current = root.viewTreeObserver
        if (!current.isAlive) return
        focusObserver = current
        current.addOnWindowFocusChangeListener(focusListener)
    }

    private fun stopObservingFocus() {
        val previous = focusObserver
        focusObserver = null
        previous?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(focusListener)
        val current = root.viewTreeObserver
        if (current !== previous && current.isAlive) current.removeOnWindowFocusChangeListener(focusListener)
    }

    private data class Hit(val view: View?, val x: Float = 0f, val y: Float = 0f)

    /** A blocked child blocks its clickable ancestor too; it cannot fall through as empty space. */
    private fun hitTarget(view: View, x: Float, y: Float, resultPath: MutableList<View>, depth: Int): Hit? {
        if (view.visibility != View.VISIBLE || !x.isFinite() || !y.isFinite() ||
            x < 0f || y < 0f || x >= view.width || y >= view.height) return null
        // 协作控件自管手势：它和它的后代整体命中，不再按"自管控件一律排除"处理。
        val gestureOwner = view.tag == COOPERATIVE_TAG
        if (depth >= 64 || !view.isEnabled || isExcluded(view) || view.isLongClickable ||
            view.isContextClickable || view is EditText ||
            (!gestureOwner && (view is AbsSeekBar ||
                // 引擎自带的滑块、分节导航与形变磁贴等自管按住拖动控件不参与长按弹性，宿主无需打 EXCLUDED_TAG。
                // LumenSlidingSelection 的子选项需要允许长按弹性与溢出传送门（选中框跟随行位移缩放），不列入排除。
                view is LumenSlider ||
                view is LumenNavigationBar ||
                view is LumenSegmentScrubBar ||
                view is LumenMorphTile ||
                // Switch rows keep their native press/toggle semantics; the whole row
                // (track and text alike) opts out of the elastic hold-and-drag gesture.
                // 来源工程判的是 SwitchCompat / Switch；引擎不依赖 AppCompat，改判"开关类 CompoundButton"
                // （CheckBox、RadioButton 以外的，含 Switch、SwitchCompat、SwitchMaterial、ToggleButton）。
                isSwitchLike(view))) ||
            !stableTransformAtDown(view) ||
            (view is TextView && (view.isTextSelectable || view.movementMethod != null))
        ) return Hit(null)
        val role = ElasticEligibilityPolicy.nodeRole(
            view.alpha, view.hasTransientState(), view.animation?.hasEnded() == false,
            view.isClickable, view === root, view.width, view.height, windowContentWidth, windowContentHeight,
            containerOnly = view.tag == CONTAINER_TAG || ElasticClipPolicy.isViewport(view)
        )
        if (role == ElasticNodeRole.BLOCKED) return Hit(null)
        resultPath.add(view)
        if (view is ViewGroup) {
            val childCount = view.childCount
            var sortedChildren: ArrayList<View>? = null
            if (childCount > 1) {
                val baseZ = view.getChildAt(0).z
                var needsSort = false
                for (index in 1 until childCount) {
                    if (view.getChildAt(index).z != baseZ) {
                        needsSort = true
                        break
                    }
                }
                if (needsSort) {
                    val list = ArrayList<View>(childCount)
                    for (index in 0 until childCount) list.add(view.getChildAt(index))
                    // Stable sorting keeps the normal child order when Z is equal; reverse is front to back.
                    list.sortWith(BY_Z)
                    sortedChildren = list
                }
            }
            val limit = sortedChildren?.size ?: childCount
            for (index in limit - 1 downTo 0) {
                val child = sortedChildren?.get(index) ?: view.getChildAt(index)
                if (child.visibility != View.VISIBLE) continue
                var childX = x + view.scrollX - child.left
                var childY = y + view.scrollY - child.top
                if (!child.matrix.isIdentity) {
                    if (!child.matrix.invert(hitInverse)) continue
                    hitPoint[0] = childX
                    hitPoint[1] = childY
                    hitInverse.mapPoints(hitPoint)
                    childX = hitPoint[0]
                    childY = hitPoint[1]
                }
                val childHit = hitTarget(child, childX, childY, resultPath, depth + 1)
                if (childHit != null) {
                    // Only the resolved group may hand off a return recoil or regrab its own scale.
                    if (childHit.view != null && (view.scaleX != 1f || view.scaleY != 1f)) {
                        // 这一层的形变来自回弹：子控件照常各自响应，回弹那份姿态继续弹。
                        if (leases.owner(view)?.returnRecoil == true) return childHit
                        val owned = lease
                        val ownGroup = view === target && owned != null && leases.owns(view, owned)
                        if (!ownGroup || resolveMotionGroup(childHit.view, resultPath) !== view) {
                            return Hit(null)
                        }
                    }
                    return childHit
                }
            }
        }
        if (role == ElasticNodeRole.TARGET) {
            // Interactive scrolling widgets retain their drag even after a stationary hold.
            // A TextView here has no movement method and no selection (rejected above), so it cannot scroll by
            // touch; canScroll* still reports overflowing text (large font scale, dense screens) as scrollable.
            if (view !is TextView && (view.canScrollHorizontally(-1) || view.canScrollHorizontally(1) ||
                view.canScrollVertically(-1) || view.canScrollVertically(1))
            ) return Hit(null)
            return Hit(view, x, y)
        }
        // 协作控件自身也可命中（滑块、留白处）：它内部被排除或自管的子控件仍会阻断它。
        if (gestureOwner) return Hit(view, x, y)
        resultPath.removeAt(resultPath.lastIndex)
        return null
    }

    private fun isSwitchLike(view: View): Boolean =
        view is CompoundButton && view !is CheckBox && view !is RadioButton

    private fun stableTransformAtDown(view: View): Boolean {
        if (!view.isAttachedToWindow || !view.isLaidOut || view.isLayoutRequested ||
            view.rotation != 0f || view.rotationX != 0f || view.rotationY != 0f ||
            !view.translationX.isFinite() || !view.translationY.isFinite()
        ) return false
        val owned = leases.current(view)
        return if (owned != null) {
            view.translationX == owned.writtenX && view.translationY == owned.writtenY &&
                view.scaleX == owned.writtenScaleX && view.scaleY == owned.writtenScaleY &&
                owned.original.scaleX == 1f && owned.original.scaleY == 1f
        } else view.scaleX == 1f && view.scaleY == 1f
    }

    private class GeometryStamp(source: View, private val relaxed: Boolean = false) {
        val view = WeakReference(source)
        private val parent = WeakReference(source.parent)
        private val width = source.width
        private val height = source.height
        private val left = source.left
        private val top = source.top
        private val scrollX = source.scrollX
        private val scrollY = source.scrollY
        private val x = source.translationX
        private val y = source.translationY
        private val scaleX = source.scaleX
        private val scaleY = source.scaleY
        private val alpha = source.alpha
        private val pivotX = source.pivotX
        private val pivotY = source.pivotY

        fun matches(owned: ElasticTransformLeases.Lease<ElasticViewTransformOwner>?): Boolean {
            val v = view.get() ?: return false
            if (!v.isAttachedToWindow || v.visibility != View.VISIBLE || !v.isEnabled || v.parent !== parent.get()) return false
            // 协作控件自管几何：布局位置、滚动与变换都不参与"还是不是按下那一刻"的判读。
            if (!relaxed && (v.width != width || v.height != height || v.left != left || v.top != top ||
                    v.scrollX != scrollX || v.scrollY != scrollY)) return false
            if (!ElasticEligibilityPolicy.unchangedOpacity(alpha, v.alpha, v.hasTransientState(),
                    v.animation?.hasEnded() == false)) return false
            if (v.rotation != 0f || v.rotationX != 0f || v.rotationY != 0f ||
                v.pivotX != pivotX || v.pivotY != pivotY) return false
            return relaxed || (v.translationX == (owned?.writtenX ?: x) && v.translationY == (owned?.writtenY ?: y) &&
                v.scaleX == (owned?.writtenScaleX ?: scaleX) && v.scaleY == (owned?.writtenScaleY ?: scaleY))
        }
    }

    /**
     * Cached vector highlight; no bitmap, background replacement or View alpha changes.
     *
     * 几何与底栏/scrub 条共用 [GlowState]/[GlowConfig]（见 AdaptiveGlowPolicy 的连续域规则），
     * 但三处按表面语义分流：这里 `axialBoost = 0`（亮度均匀，方向性增亮只属于 scrub 表面）、
     * `edgeBandPx = 0`（clipPath 本就把高亮裁在控件圆角内，不需要第二道边缘衰减）、
     * `travelEpsPx = 0`（位移输入已减掉 touchSlop）。裁剪路径 [clip] 保持不变。
     */
    private class TouchHighlight(
        private val view: View,
        private val density: Float,
        private val color: Int,
        private val glowIntensity: Float,
        private val glowRadiusScale: Float
    ) : Drawable() {
        private val width = view.width.toFloat()
        private val height = view.height.toFloat()
        private val radius = ElasticGlowTuning.radius(maxOf(width, height) * .7f, glowRadiusScale)
        private val baseAlpha = ElasticGlowTuning.baseAlpha(HIGHLIGHT_BASE_ALPHA, glowIntensity)
        private val renderer = TouchGlowRenderer(color, radius)
        private val state = GlowState()
        private val frame = GlowFrame()
        private val limitPx = ElasticMotionPolicy.positionLimit(view.width, view.height, density)
        // 长按高亮走**流动模型**（oriented = false）：等向胀缩 + 光心流动滞后，
        // 不随手势方向转向。这个场景下手指会连续改变方向，任何"朝向手势的长条"
        // 都会被迫反复转轴——实测单帧亮核横甩 6.6px、亮度脉冲 34%。没有取向轴之后，
        // 反向只是位置量摆回，天然平滑（用户 2026-09-21 指定的方向）。
        private val config = GlowConfig.create(
            density = density,
            maxTravelPx = limitPx,
            travelEpsPx = 0f,
            velocityRefPxPerSec = limitPx * VELOCITY_REF_FACTOR,
            edgeBandPx = 0f,
            axialBoost = 0f,
            oriented = false,
            // 基准 alpha 只有 32（底栏/scrub 是 72）：越界堆积的增亮增益加大，
            // 否则钉在边缘的光团在小控件上亮度不足以读出"集中"——顶栏/弹窗行同款诉求。
            pileGain = 2.0f
        )
        private var centerX = width * .5f
        private var centerY = height * .5f
        private var lastUpdateNanos = 0L
        private var corner = Float.NaN
        private val clip = Path()
        private val screenLoc = IntArray(2)

        init {
            // 高光必须沿控件的显示边缘裁剪。半径依次取背景、前景的 outline；
            // **空 outline 与 RADIUS_UNDEFINED（负无穷）** 视为"该层没有声明圆角"，
            // 绝不能当成 0 让圆角矩形退化成直角——圆形图标的透明四角便会显出方形高光。
            // 而 **0.0f 是"确实声明了直角"**：RippleDrawable.getOutline() 只报第一个非
            // mask 层，自绘涟漪的 content 与 mask 同圆角（`CoverableRippleDrawable.rounded`），
            // 这里拿到的才是设计圆角；content 若漏了
            // 圆角，报出的 0 会让高光按方角裁剪、与涟漪边缘割裂。
            val outline = Outline()
            val rect = Rect()
            view.background?.getOutline(outline)
            if (outline.getRect(rect) && outline.radius.isFinite()) corner = outline.radius
            if (corner.isNaN()) {
                view.foreground?.getOutline(outline)
                if (outline.getRect(rect) && outline.radius.isFinite()) corner = outline.radius
            }
            if (corner.isNaN()) corner = minOf(16f * density, height / 2f)
            // 半径等于短边一半的圆角矩形恰是正圆/正椭圆，圆形按钮由此得到圆形高光。
            corner = corner.coerceIn(0f, minOf(width, height) * .5f)
            clip.addRoundRect(0f, 0f, width, height, corner, corner, Path.Direction.CW)
            setBounds(0, 0, view.width, view.height)
        }

        fun forView(next: View): TouchHighlight =
            TouchHighlight(next, density, color, glowIntensity, glowRadiusScale)

        /** 只记录触点（glow 中心，不钳制——越界量由策略层换成贴边堆积）；每帧形状由 [update] 统一计算。 */
        fun moveTo(x: Float, y: Float) {
            centerX = x
            centerY = y
        }

        /**
         * 每个动画帧与每次拖动调用一次。速度直接用弹性轴自身的速度（拖动与回弹
         * 两条路径都在更新它），不需要第二套差分估计。
         */
        fun update(press: Float, offsetX: Float, offsetY: Float, velocityX: Float, velocityY: Float,
                   viewShiftX: Float, viewShiftY: Float) {
            val now = System.nanoTime()
            val dt = if (lastUpdateNanos == 0L) GlowState.DEFAULT_DT_SECONDS
            else ((now - lastUpdateNanos).coerceAtLeast(0L)) / 1_000_000_000f
            lastUpdateNanos = now
            frame.press = press
            frame.offsetX = offsetX
            frame.offsetY = offsetY
            frame.velocityX = velocityX
            frame.velocityY = velocityY
            // 触点坐标换算到当前系：centerX/Y 记录的是"按下时刻坐标系"（downLocal + 原始
            // delta），而宿主视图随平移组移动了 viewShift——不换算会把视图平移重复计入
            // 越界量（+|t|），同时 room（实时屏位）收缩 |t|：堆积量被双向放大成弹簧的
            // 函数，回弹瞬间强度骤降（用户 2026-09-21 抓帧实证）。
            val touchX = centerX - viewShiftX
            val touchY = centerY - viewShiftY
            frame.centerX = touchX
            frame.centerY = touchY
            frame.boundsWidth = width
            frame.boundsHeight = height
            frame.cornerRadius = corner
            // 可触达空间：控件贴屏幕边缘时触点走不满 pileRefPx——把剩余空间交给策略层
            // 压缩满额行程，贴边控件也能堆出完整"集中"。getLocationOnScreen 取实时屏位
            // （含当前平移），与当前系触点自洽：最大可达越界 = 当前边→屏缘距离。
            // 取数口径与底栏/scrub 条的光晕共用 [reachablePileRoomFor]。
            frame.pileRoomPx = view.reachablePileRoomFor(screenLoc, touchX, touchY, width, height)
            state.update(frame, dt, radius, baseAlpha, config)
            invalidateSelf()
        }

        override fun draw(canvas: Canvas) {
            if (!state.shape.visible) return
            val save = canvas.save()
            canvas.clipPath(clip)
            renderer.draw(canvas, state.shape)
            canvas.restoreToCount(save)
        }

        // 高亮的 alpha 完全由手势状态经连续域映射给出；Drawable 的这两个入口不参与。
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    companion object {
        /** Set on a custom interaction owner such as LumenNavigationBar, or supply [isExcluded]. */
        const val EXCLUDED_TAG = "lumen.elastic.excluded"
        /**
         * Set on a control that owns its own gesture but still wants the card around it to deform:
         * long-press + drag sinks, follows and stretches the card while the control keeps its whole
         * event stream (no CANCEL, no swallowed remainder). Applies to any control, engine or host.
         *
         * **"禁止祖先拦截"归协作控件所有**：协作控件必须自管这条禁令——DOWN 起逐层立起整条祖先链、
         * 手势期间每个 MOVE 复立、手势结束（UP / CANCEL / 复位 / 脱离窗口）逐层放行。
         * 控制器在协作态下只在**手势进行中**的收尾（几何失效、gate YIELD、多指、失焦、portal 失败、
         * 动画被关）里收回记录、**不替它在中途放行**——ViewGroup 每层只有一个布尔，中途替控件放行
         * 等于把控件自己的保护一起清掉，外层滚动容器会在下一个 MOVE 抢走整段手势。
         * 手势终止（ACTION_UP / ACTION_CANCEL）时控制器照常放行；即便中途收尾已经把记录清空，
         * 控制器也另记着本次亲手立过禁令的那一层，终止时一定放得掉。即便仍有残留，框架也会在下一个
         * ACTION_DOWN 的 `resetTouchState()` 里复位。
         */
        const val COOPERATIVE_TAG = "lumen.elastic.cooperative"
        /** A modal/container can host elastic controls but must not itself deform on blank-space taps. */
        const val CONTAINER_TAG = "lumen.elastic.container"
        /** 触点高光的基础 alpha；与改造前 `32 * progress` 的峰值逐字一致。 */
        private const val HIGHLIGHT_BASE_ALPHA = 32
        /** 速度归一化参考 = limit × 20，与 releaseVelocity 的 clamp 同口径。 */
        private const val VELOCITY_REF_FACTOR = 20f
        private val BY_Z = Comparator<View> { a, b -> a.z.compareTo(b.z) }
        private val leases = ElasticViewTransforms.leases
    }
}
