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
 * 悬浮底栏与分段档位条共用同一套手势判定与拦截归属：底栏独占整段手势，"禁止祖先拦截"由它自己立起、自己放行。
 * 与 [LumenSegmentScrubBarContractTest] 同一份契约——只请求直接父节点会卡在"仍是 true"的那一层，
 * 外层滚动容器照样抢走手势。
 */
class LumenNavigationBarContractTest {
    private val bar = MotionSource.file("LumenNavigationBar")

    @Test fun theOwnerKeepsTheAncestorsFromInterceptingForTheWholeStream() {
        val helper = MotionSource.functions(MotionSource.file("AncestorIntercept"), "requestAncestorsDisallowIntercept").single()
        assertTrue(helper.contains("var node: ViewParent? = parent"))
        assertTrue(helper.contains("node.requestDisallowInterceptTouchEvent(disallow)"))
        assertTrue(helper.contains("node = node.parent"))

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
        // 宿主回调（onUserInteraction / onVisualMovement）就发生在同一个 MOVE 里，
        // 而下一个事件的拦截判定在本方法返回之后：收尾前必须再立一次。
        val tail = bar.after("glowY = downLocalY + dy").before("MotionEvent.ACTION_UP -> {")
        tail.assertOrdered("applyVisuals()", "requestAncestorsDisallowIntercept(true)")
        // 收尾照常逐层放行，页面才能在手指离开底栏后重新接管。
        val up = bar.after("MotionEvent.ACTION_UP -> {").before("animatePress(0f)")
        assertTrue(up.contains("requestAncestorsDisallowIntercept(false)"))
        for (name in listOf("cancelTouch", "resetInteraction")) {
            assertTrue(name, MotionSource.functions(bar, name).single().contains("requestAncestorsDisallowIntercept(false)"))
        }
        // dispose 走 resetInteraction，脱离窗口同样收尾；两处都不许只放行直接父节点。
        assertFalse(bar.contains("parent?.requestDisallowInterceptTouchEvent"))
    }

    @Test fun glowSkipsIdleFramesDisableCancelsTouchAndColorsUpdateInPlace() {
        assertTrue(bar.contains("TouchGlowOverlayView("))
        assertTrue(bar.contains("glow.updateGesture("))
        val overlay = MotionSource.file("TouchGlowOverlayView")
        val update = MotionSource.functions(overlay, "updateGesture").single()
        update.assertOrdered("if (press <= 0f && !state.shape.visible)", "reachablePileRoomFor(")
        val setEnabled = MotionSource.functions(bar, "setEnabled").single()
        assertTrue(setEnabled.contains("if (!enabled) cancelTouch()"))
        assertTrue(setEnabled.contains("items[i].isEnabled = enabled"))
        val updateColors = MotionSource.functions(bar, "updateColors").first()
        assertTrue(updateColors.contains("rebuildTintSteps()"))
        assertTrue(updateColors.contains("glow.updateColors(newColors)"))
        assertTrue(updateColors.contains("applyVisuals(notifyPositionChanged = false)"))
    }
}
