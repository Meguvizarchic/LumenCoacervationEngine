// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.widget

import com.lumen.coacervation.engine.contract.MotionSource
import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.assertOrdered
import com.lumen.coacervation.engine.contract.before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分段档位条作为"内联页面滑块"时的约定：连续位置要逐帧报给跟随者（原始类型接口，不装箱），
 * 松手先报结束再报提交；换档时按行进方向给滑块一个落位冲量；对外可程序同步选中项。
 */
class LumenSegmentScrubBarContractTest {
    private val bar = MotionSource.file("LumenSegmentScrubBar")

    @Test fun scrubbingReportsEveryPositionAndEndsBeforeTheCommit() {
        assertTrue(bar.contains("var onScrub: OnScrubListener? = null"))
        assertTrue(bar.contains("fun interface OnScrubListener"))
        assertTrue(bar.contains("var onScrubStart: (() -> Unit)? = null"))
        assertTrue(bar.contains("var onScrubEnd: ((Int, Float) -> Unit)? = null"))
        val move = bar.after("if (gesture.intent == NavigationBarIntent.SCRUB) {").before("val factor = NavigationBarMotion.displacementScale")
        assertTrue(move.contains("onScrubStart?.invoke()"))
        assertTrue(move.contains("onScrub?.onScrub(displayedPosition)"))
        val up = bar.after("val target = gesture.finish(false, displayedPosition, releaseIndex, count)").before("touchActive = false")
        assertTrue(up.contains("onScrubEnd?.invoke(target ?: selected, velocity)"))
        up.assertOrdered("onScrubEnd?.invoke", "onSelect?.invoke(target)")
        // 提交判读以按下那一刻的选中项为准：跟随者在 onScrubEnd 里同步了选中项也不能漏掉提交。
        assertTrue(up.contains("val previous = gestureSelected"))
        assertTrue(up.contains("if (target != null && target != gestureSelected) onSelect?.invoke(target)"))
        val down = bar.after("MotionEvent.ACTION_DOWN -> {").before("MotionEvent.ACTION_MOVE -> {")
        assertTrue(down.contains("gestureSelected = selected"))
        assertTrue(bar.contains("@JvmOverloads\n    fun setSelectedIndex(index: Int, animate: Boolean = true)"))
        // 触摸进行中只同步语义：滑块由松手路径从当前位置连续滑过去，不能直接改到目标。
        val sync = MotionSource.functions(bar, "setSelectedIndex").single()
        sync.assertOrdered("if (touchActive) return", "reboundTo(pagerPosition, previous)")
        // 直接落位也要先停掉在跑的回弹，否则下一帧它会把滑块拉回旧目标。
        assertTrue(sync.contains("stopRebound()"))
    }

    /** 取消、尺寸变化、脱离窗口与重新配置都必须结束进行中的拖动，否则跟随者会永远停在半路。 */
    @Test fun everyInterruptionEndsTheScrubForTheFollower() {
        assertTrue(bar.contains("private fun endScrubIfActive()"))
        val end = MotionSource.functions(bar, "endScrubIfActive").single()
        assertTrue(end.contains("onScrub?.onScrub(selected.toFloat())"))
        assertTrue(end.contains("onScrubEnd?.invoke(selected, 0f)"))
        for (name in listOf("cancelTouch", "resetInteraction", "configure")) {
            assertTrue(name, MotionSource.functions(bar, name).single().contains("endScrubIfActive()"))
        }
    }

    /**
     * 手势从滑块开始时页面纵向滚动不得被触发：DOWN 起就要立起整条祖先链，每个 MOVE 都要复立。
     * ViewGroup.requestDisallowInterceptTouchEvent 在本层已是该状态时直接 return（"assume our ancestors are too"），
     * 因此**只请求直接父节点不够**：手势途中任何一层被别处放掉（全局弹性控制器提前收尾、宿主容器复位、
     * 同级分页器 beginScrub → clearGesture），补请求会卡在"仍是 true"的那一层，外层 LumenPageScrollView
     * 照样在下一个 MOVE 抢走整段手势（用户报告的误触发）。
     */
    @Test fun theOwnerKeepsTheAncestorsFromInterceptingForTheWholeStream() {
        val helper = MotionSource.functions(MotionSource.file("AncestorIntercept"), "requestAncestorsDisallowIntercept").single()
        // 必须逐层走完整条祖先链，而不是只请求直接父节点。
        assertTrue(helper.contains("var node: ViewParent? = parent"))
        assertTrue(helper.contains("node.requestDisallowInterceptTouchEvent(disallow)"))
        assertTrue(helper.contains("node = node.parent"))
        assertFalse(helper.contains("parent?.requestDisallowInterceptTouchEvent"))

        val down = bar.after("MotionEvent.ACTION_DOWN -> {").before("MotionEvent.ACTION_MOVE -> {")
        assertTrue(down.contains("requestAncestorsDisallowIntercept(true)"))
        val move = bar.after("MotionEvent.ACTION_MOVE -> {").before("val factor = NavigationBarMotion.displacementScale")
        assertTrue(move.contains("requestAncestorsDisallowIntercept(true)"))
        // 补请求必须发生在 touchActive 判据之后：指针不匹配时走 cancelTouch，不能再把保护续上。
        move.assertOrdered(
            "if (!touchActive || event.getPointerId(0) != pointerId)",
            "requestAncestorsDisallowIntercept(true)"
        )
        // 多指/指针已作废的分支必须原样早退，不能吞掉页面滚动。
        val ignored = bar.after("if (ignorePointers && event.actionMasked != MotionEvent.ACTION_DOWN) {")
            .before("when (event.actionMasked) {")
        assertFalse(ignored.contains("requestAncestorsDisallowIntercept"))
        // 回调（onScrubStart → 宿主分页器 clearGesture）就发生在同一个 MOVE 里，而**下一个**事件的拦截判定
        // 在本方法返回之后：收尾前必须再立一次，否则禁令被放掉的那一帧外层滚动容器当场抢走手势。
        val tail = bar.after("glowY = downLocalY + dy").before("MotionEvent.ACTION_UP -> {")
        tail.assertOrdered("applyVisuals()", "requestAncestorsDisallowIntercept(true)")
        // 收尾照常放行（同样逐层），页面才能在手指离开滑块后重新接管。
        val up = bar.after("MotionEvent.ACTION_UP -> {").before("animatePress(0f)")
        assertTrue(up.contains("requestAncestorsDisallowIntercept(false)"))
        for (name in listOf("cancelTouch", "resetInteraction")) {
            assertTrue(name, MotionSource.functions(bar, name).single().contains("requestAncestorsDisallowIntercept(false)"))
        }
    }

    @Test fun landingBounceFollowsTheTravelDirection() {
        val rebound = MotionSource.functions(bar, "reboundTo").single()
        assertTrue(rebound.contains("if (target.roundToInt() != previous)"))
        assertTrue(rebound.contains("landingVelocity = physical.coerceIn(-1f, 1f) * dp(LANDING_KICK_DP_PER_SECOND)"))
        assertTrue(rebound.contains("val bounce = LumenSpring(landing, 0f, landingVelocity,"))
        assertTrue(bar.contains("private const val LANDING_KICK_DP_PER_SECOND"))
        assertTrue(bar.contains("val thumbX = lensX + landing"))
        assertTrue("形变真的变了才通知宿主刷新采样原点",
            bar.contains("if (thumb.translationX != thumbX) { thumb.translationX = thumbX; moved = true }") &&
                bar.contains("if (moved) onVisualMovement?.invoke(this)"))
        assertTrue(bar.contains("val squash = (abs(landing) / dp(LANDING_TRAVEL_DP))"))
        // 弹动中途被打断时，残留的冲过头偏移与压扁必须一起清掉。
        assertTrue(MotionSource.functions(bar, "stopRebound").single().contains("landing = 0f"))
    }

    @Test fun pillsAreAccessibleMeetMinTouchHeightAndBoldWithoutLayoutThrash() {
        val configure = MotionSource.functions(bar, "configure").single()
        val pillBlock = configure.after("val pill = PillView(context, index).apply {").before("pills += pill")
        assertTrue(pillBlock.contains("importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES"))
        assertFalse(pillBlock.contains("IMPORTANT_FOR_ACCESSIBILITY_NO"))
        val sync = MotionSource.functions(bar, "syncSelectionAccessibility").single()
        assertTrue(sync.contains("Build.VERSION_CODES.R"))
        assertTrue(sync.contains("stateDescription ="))
        assertTrue(sync.contains("AccessibilityEvent.TYPE_VIEW_SELECTED"))
        assertTrue(bar.contains("private const val MIN_TOUCH_HEIGHT_DP = 48f"))
        assertTrue(MotionSource.functions(bar, "onMeasure").single().contains("dp(MIN_TOUCH_HEIGHT_DP)"))
        val visuals = MotionSource.functions(bar, "applyVisuals").single()
        assertTrue(visuals.contains("pill.paint.isFakeBoldText"))
        assertFalse(visuals.contains("typeface ="))
        assertFalse(bar.contains("boldTypeface"))
    }

    @Test fun glowSkipsIdleFramesMatchesEdgePileAndDisableCancelsTouch() {
        assertTrue(bar.contains("TouchGlowOverlayView("))
        assertTrue(bar.contains("glow.updateGesture("))
        val overlay = MotionSource.file("TouchGlowOverlayView")
        assertTrue(overlay.contains("continuousEdgePile = true"))
        val update = MotionSource.functions(overlay, "updateGesture").single()
        update.assertOrdered("if (press <= 0f && !state.shape.visible)", "reachablePileRoomFor(")
        val setEnabled = MotionSource.functions(bar, "setEnabled").single()
        assertTrue(setEnabled.contains("if (!enabled) cancelTouch()"))
        assertTrue(setEnabled.contains("pills[i].isEnabled = enabled"))
    }
}
