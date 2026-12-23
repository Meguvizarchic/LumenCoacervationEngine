// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.motion.pager

import com.lumen.coacervation.engine.contract.MotionSource
import com.lumen.coacervation.engine.contract.SourceContract
import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.assertOrdered
import com.lumen.coacervation.engine.contract.before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 翻页打断：按下不冻结进行中的动画（竖滑/轻点时动画照常走完），只有横向接手那一刻才从动画当前位置
 * 交给手指；文字链式联动只改绘制矩阵，不碰弹性交互与手风琴使用的 translation 属性。
 */
class SettingsPageInterruptionContractTest {
    private val pager = MotionSource.file("LumenPagePager")
    private val chain = MotionSource.file("PageTextChain")

    @Test fun inlinePagerSharesMotionAndOwnsItsTextChainWithoutTakingHostCallbacks() {
        val inline = MotionSource.file("LumenInlinePager")
        assertTrue(inline.contains(": LumenPagePager(context, attrs)"))
        assertFalse(inline.contains("ValueAnimator"))
        assertTrue(pager.contains("protected open val navigationAnchorY: Float get() = Float.NaN"))
        assertTrue(pager.contains("motionAnchorY = navigationAnchorY"))
        assertTrue(inline.contains("override val navigationAnchorY: Float get() = 0f"))
        assertTrue(inline.contains("override fun onPagePositionChanged()"))
        assertFalse(inline.contains("onPositionChanged ="))
        assertTrue(inline.contains("PageTextChain(this, headings)"))
        val detach = MotionSource.functions(inline, "onDetachedFromWindow").single()
        detach.assertOrdered("textChain?.dispose()", "super.onDetachedFromWindow()")
        assertTrue(detach.contains("textChain = null"))
        assertTrue(MotionSource.functions(inline, "onAttachedToWindow").single().contains("resetTextChain()"))
        assertTrue(MotionSource.functions(inline, "onViewRemoved").single().contains("textChain?.onPositionChanged()"))
        val collect = MotionSource.functions(chain, "collect").single()
        assertTrue(collect.contains("if (view is LumenPagePager) return"))
    }

    @Test fun rtlPaddingResolutionCannotReenterThePageReset() {
        val rtl = MotionSource.functions(pager, "onRtlPropertiesChanged").single()
        assertTrue(rtl.contains("if (!isLaidOut || resettingRtl) return"))
        rtl.assertOrdered("resettingRtl = true", "resetToSelection()")
        assertTrue(rtl.after("finally {").contains("resettingRtl = false"))
    }

    /** 外部连续拖动（分段滑块）：与滑块同一落点规则（就近），页面自身不再叠加落位弹动。 */
    @Test fun externalScrubLandsLikeTheSliderAndThePageItselfNeverBounces() {
        val begin = MotionSource.functions(pager, "beginScrub").single()
        assertTrue(begin.contains("stopMotion()") && begin.contains("scrubbing = true"))
        // 接手前先收掉自己的触摸状态，否则两套手势状态会互相卡住。
        begin.assertOrdered("stopMotion()", "clearGesture()")
        // 外部拖动期间整条祖先链的"禁止拦截"归外部控件：先置位再收手势，
        // clearGesture 才知道这条禁令不归自己放行（ViewGroup 每层只有一个布尔，替它放行会让
        // 外层滚动容器在下一个 MOVE 抢走滑块自己的拖动）。
        begin.assertOrdered("scrubbing = true", "clearGesture()")
        val clear = MotionSource.functions(pager, "clearGesture").single()
        assertTrue(clear.contains("if (!scrubbing) parent?.requestDisallowInterceptTouchEvent(false)"))
        val scrub = MotionSource.functions(pager, "scrubTo").single()
        assertTrue(scrub.contains("motion.sample(next, SystemClock.uptimeMillis())") && scrub.contains("applyPosition()"))
        val end = MotionSource.functions(pager, "endScrub").single()
        assertTrue(end.contains("settle(PageMotionPolicy.selected(position.roundToInt(), childCount), speed)"))
        // 外部拖动进行中改用导航切页：必须先把拖动态收掉。
        val select = MotionSource.functions(pager, "selectPage").single()
        select.assertOrdered("scrubbing = false", "settle(")
        assertTrue(select.contains("motionLifecycle.finishUserGesture()"))
        val code = MotionSource.code(pager)
        assertFalse(code.contains("LumenRecoil"))
        assertFalse(code.contains("landBounce"))
    }

    @Test fun downDoesNotFreezeTheRunningAnimation() {
        val begin = pager.after("private fun beginGesture(event: MotionEvent) {").before("private fun protectedChildAt(")
        assertFalse(begin.contains("stopMotion()"))
        assertFalse(pager.contains("resumePausedMotion"))
        assertFalse(pager.contains("motionPaused"))
    }

    @Test fun horizontalTakeoverStartsFromTheCurrentAnimatedPosition() {
        val own = pager.after("private fun tryOwnGesture(event: MotionEvent) {").before("override fun onTouchEvent(")
        val takeover = own.after("gestureOwned = true")
        takeover.assertOrdered("stopMotion()", "dragStart = position")
        assertTrue(takeover.contains("downX = event.getX(pointer)"))
        assertTrue(takeover.contains("motionAnchorY = downY"))
    }

    @Test fun settleUsesVelocityMatchedHandoff() {
        val settle = pager.after("private fun settle(").before("private fun stopMotion()")
        assertTrue(settle.contains("val durationScale = AnimatorDurationScale.current(context)"))
        assertTrue(settle.contains("PageMotionPolicy.handoffDuration(base, position, target.toFloat(), velocity, durationScale)"))
        assertTrue(settle.contains("PageMotionContinuation(position, target, velocity, duration, childCount, navigation, durationScale)"))
    }

    @Test fun textChainOnlyTouchesTheDrawMatrixAndSkipsSurfacedControls() {
        assertFalse(chain.contains(".translationX ="))
        assertFalse(chain.contains(".translationY ="))
        assertTrue(chain.contains("view.animationMatrix = matrix"))
        assertTrue(chain.contains("if (view is EditText || (view is TextView && view !is CompoundButton && view.background != null)) return"))
        assertTrue(chain.contains("ElasticInteractionController.EXCLUDED_TAG"))
        val dispose = chain.after("fun dispose() {")
        assertTrue(dispose.contains("removeFrameCallback(frame)"))
        // 宿主在翻页器的 onPositionChanged 里驱动文字链、销毁时 dispose（适配标准 §13.6）。
    }

    /** 文字不被行矩形、内边距或卡片边缘切断：放开中间容器与内边距裁剪，幅度按到卡片边缘的余量收紧，结束后恢复。 */
    @Test fun textNeverGetsClippedByRowsPaddingOrCardEdges() {
        assertTrue(chain.contains("val room = if (direction >= 0f) item.roomRight else item.roomLeft"))
        assertTrue(chain.contains("val goal = direction * minOf(room, limit) * share * bump"))
        assertTrue(chain.contains("private fun isClipBoundary(view: View): Boolean = view.clipToOutline || isScrollContainer(view)"))
        // 横向轮播同样是滚动容器（适配标准 §14.4）：不放开它的裁剪，滚出视口的卡片不参与。
        assertTrue(chain.contains("view is ScrollView || view is NestedScrollView || view is HorizontalScrollView"))
        assertTrue(chain.contains("view.canScrollHorizontally(1) || view.canScrollHorizontally(-1)"))
        assertTrue(chain.contains("if (rect.right <= boundaryRect.left || rect.left >= boundaryRect.right) return"))
        assertTrue(chain.contains("if (isScrollContainer(it)) return@forEach"))
        assertTrue(chain.contains("if (it.clipToPadding) relaxPadding += it"))
        assertTrue(chain.contains("if (boundary !== page && boundary is ViewGroup && boundary.clipToPadding && !isScrollContainer(boundary)) relaxPadding += boundary"))
        assertTrue(chain.contains("relax.remove(page as? ViewGroup)"))
        assertTrue(chain.contains("relaxPadding.remove(page as? ViewGroup)"))
        val restore = chain.after("private fun restore(state: PageState) {").before("private fun isClipBoundary(")
        assertTrue(restore.contains("for (view in state.relaxed) if (!view.clipChildren) view.clipChildren = true"))
        assertTrue(restore.contains("for (view in state.paddingRelaxed) if (!view.clipToPadding) view.clipToPadding = true"))
        assertTrue(restore.contains("AnimationMatrixApi29.matches(item.view, item.writtenMatrix)"))
        assertTrue(restore.contains("AnimationMatrixApi29.set(item.view, item.originalMatrix)"))
        assertTrue(chain.after("fun dispose() {").contains("pages.clear(releasePage)"))
        val apply = MotionSource.functions(chain, "apply").single()
        // View.getAnimationMatrix allocates even when null. Ownership comparison belongs to
        // actual loan return, never to each nonzero animation update.
        assertFalse(apply.contains("AnimationMatrixApi29.matches("))
        assertFalse(apply.contains("AnimationMatrixApi29.snapshot("))
        assertTrue(apply.contains("if (offset == 0f) {\n            restoreMatrix(item)"))
    }

    /**
     * 偏移由本段翻页进度决定：sin² 鼓包起止斜率为 0、到达目标页时归零（与切页同步）；链式顺序用进度相位错开，
     * 远近按离锚点最远的屏幕边缘归一。
     */
    @Test fun chainIsAProgressBumpPhasedByDistanceFromTheGesture() {
        assertTrue(chain.contains("val anchor = pager.motionAnchorY.takeIf { it.isFinite() } ?: height"))
        assertTrue(chain.contains("val span = maxOf(anchor, height - anchor, height * REACH_SPAN_MIN)"))
        assertTrue(chain.contains("val phase = progress.pow(skew)"))
        assertTrue(chain.contains("val bump = sin(PI.toFloat() * phase).let { it * it }"))
        assertTrue(chain.contains("if (!motionFrom.isFinite()) motionFrom = position.roundToInt().toFloat()"))
        assertFalse(chain.contains("velocity"))
        assertTrue(chain.contains("val icon = view is ImageView && view.background == null"))
    }
}
