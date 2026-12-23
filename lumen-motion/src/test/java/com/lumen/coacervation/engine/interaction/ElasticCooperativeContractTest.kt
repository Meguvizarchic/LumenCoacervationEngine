// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.interaction

import com.lumen.coacervation.engine.contract.MotionSource
import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.afterLast
import com.lumen.coacervation.engine.contract.assertOrdered
import com.lumen.coacervation.engine.contract.before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 协作模式（[ElasticInteractionController.COOPERATIVE_TAG]）：自带手势的控件保留完整事件流，
 * 长按拖动时由它外面的卡片下沉、跟手、拉伸、回弹。拦住的是"接管时发 CANCEL / 吞掉后续事件"
 * 这类会把控件自己的拖动掐断的写法，以及把协作控件本身当成形变组的写法。
 */
class ElasticCooperativeContractTest {
    private val controller = MotionSource.file("ElasticInteractionController")

    @Test fun cooperativeOwnersKeepTheirStreamWhileTheCardDeforms() {
        val move = controller.after("if (decision == ElasticGestureDecision.CAPTURE || decision == ElasticGestureDecision.DRAG) {")
            .before("if (!suppressRemainder) {")
        assertTrue(move.contains("if (cooperative) {"))
        assertTrue(move.contains("motion = Motion.DRAG"))
        // 从协作控件的父容器起禁止拦截：控件与卡片之间的中间容器也不能把事件截走。
        assertTrue(move.contains("interceptParent = cooperativeOwner?.parent ?: target?.parent"))
        // 立禁令时另记一份"亲手立过的那一层"：中途 clear() 只收回 interceptParent，终止路径靠它兜底放行。
        move.assertOrdered(
            "cooperativeInterceptParent = interceptParent",
            "interceptParent?.requestDisallowInterceptTouchEvent(true)"
        )
        assertTrue(move.contains("dragTo(event.rawX - downX, event.rawY - downY, event.eventTime)"))
        assertTrue(move.contains("return original(event)"))
        assertFalse(move.contains("ACTION_CANCEL"))
        assertFalse(move.contains("suppressRemainder = true"))

        val up = controller.after("if (event.actionMasked == MotionEvent.ACTION_UP) {").before("if (suppressRemainder) {")
        assertTrue(up.contains("if (cooperative && motion == Motion.DRAG)"))
        assertTrue(up.contains("motion = Motion.RELEASE"))
        assertTrue(up.contains("gate.yield()"))
        assertTrue(up.contains("releaseIntercept()"))
        assertTrue(up.contains("return original(event)"))
        // 协作态的收尾分成两条：手势进行中只收回记录，终止时照常放行。
        val teardown = MotionSource.functions(controller, "clearGesture").single()
        assertTrue(teardown.contains("val cooperativeHeld = cooperative"))
        assertTrue(teardown.contains("cooperative = false"))
        assertTrue(teardown.contains("cooperativeOwner = null"))
        assertTrue(teardown.contains("releaseIntercept(allowCooperativeRelease = streamEnded || !cooperativeHeld)"))
        // 协作标志必须先清空再决定放行与否，顺序反了 releaseIntercept 会拿到旧状态。
        teardown.assertOrdered("cooperative = false", "releaseIntercept(")
    }

    /**
     * 协作控件自己握着"禁止祖先拦截"（LumenSegmentScrubBar / LumenNavigationBar 在 DOWN 请求、UP 放行），
     * 控制器只是加码。ViewGroup 每层只有一个布尔：控制器在流还没结束时替它放行，就等于把控件的保护清掉，
     * 外层 LumenPageScrollView 立刻在下一个 MOVE 抢走整段手势、页面纵向滚动（用户报告的误触发）。
     */
    @Test fun anEarlyTeardownNeverReleasesTheOwnersOwnDisallow() {
        val release = MotionSource.functions(controller, "releaseIntercept").single()
        assertTrue(release.contains("allowCooperativeRelease: Boolean = true"))
        assertTrue(release.contains("if (!allowCooperativeRelease) return"))
        assertTrue(release.contains("parent?.requestDisallowInterceptTouchEvent(false)"))
        // 终止一定放得掉：interceptParent 被中途收尾清空后，用"亲手立过禁令的那一层"兜底。
        assertTrue(release.contains("val parent = interceptParent ?: cooperativeInterceptParent"))
        // 兜底记录只能在真正放行之后清空；写在早退之前，中途收尾就把它一起清掉了。
        release.assertOrdered("if (!allowCooperativeRelease) return", "cooperativeInterceptParent = null")
        release.assertOrdered("cooperativeInterceptParent = null", "parent?.requestDisallowInterceptTouchEvent(false)")
        // 手势进行中的收尾（几何失效、gate YIELD、多指、失焦、portal 失败、动画被关）一律不放行。
        val clear = MotionSource.functions(controller, "clear").single()
        assertTrue(clear.contains("clearGesture(streamEnded = false)"))
        // 真正的终止（ACTION_UP / ACTION_CANCEL）照常放行：公开契约不要求宿主控件自管这条禁令。
        val end = MotionSource.functions(controller, "endStream").single()
        assertTrue(end.contains("clearGesture(streamEnded = true)"))
        val dispatch = MotionSource.functions(controller, "dispatchActive").single()
        val cancel = dispatch.after("if (event.actionMasked == MotionEvent.ACTION_CANCEL) {")
            .before("if (event.pointerCount != 1")
        assertTrue(cancel.contains("endStream()"))
        assertFalse(cancel.contains("clear()"))
        val multiPointer = dispatch.after("if (event.pointerCount != 1")
            .before("if (event.actionMasked == MotionEvent.ACTION_UP) {")
        assertTrue(multiPointer.contains("clear()"))
        assertFalse(multiPointer.contains("endStream()"))
        // 正常点击的抬手也走终止路径；`} else clear()` 之后那一段只能是 endStream。
        val upClick = dispatch.after("} else clear()")
            .before("if (event.actionMasked == MotionEvent.ACTION_MOVE && target != null) {")
        assertTrue(upClick.contains("endStream()"))
        assertFalse(upClick.contains("clear()"))
        // 手势进行中的 MOVE 分支（几何失效 / gate YIELD / 未 pressed）不能走终止路径。
        val midGesture = dispatch.after("if (event.actionMasked == MotionEvent.ACTION_MOVE && target != null) {")
        assertTrue(midGesture.contains("clear()"))
        assertFalse(midGesture.contains("endStream()"))
        // 另两个真正的收尾：下一次按下的 begin、relinquish。
        val begin = MotionSource.functions(controller, "begin").single()
        assertTrue(begin.contains("releaseIntercept()"))
        val relinquish = MotionSource.functions(controller, "relinquish").single()
        // 让位同样是**中途**收尾：协作态只收回记录、不替控件放行（终止路径靠兜底那份放掉）；
        // 非协作态仍是原样的无条件放行。
        assertTrue(relinquish.contains("releaseIntercept(allowCooperativeRelease = !cooperative)"))
        assertTrue(relinquish.contains("removeVisual(restore = false, releaseLease = false)"))
        // 契约写在 COOPERATIVE_TAG 的 KDoc 里：自管义务、中途不放行、终止放行与 resetTouchState 兜底。
        val tagDoc = controller.before("const val COOPERATIVE_TAG = ")
            .afterLast("Set on a control that owns its own gesture")
        assertTrue(tagDoc.contains("必须自管"))
        assertTrue(tagDoc.contains("不替它在中途放行"))
        assertTrue(tagDoc.contains("resetTouchState"))
    }

    /**
     * 公开契约的另一半：手势终止（ACTION_UP / ACTION_CANCEL）时控制器**一定**把禁令放掉——即使中途收尾
     * （失焦、几何失效、gate YIELD、多指、portal 失败、动画被关、让位）已经把记录清空。
     * 拦住的是"中途 clear() 收回 interceptParent 之后，终止路径拿到 null 就再也不发
     * requestDisallowInterceptTouchEvent(false)"这种退化：禁令会悬到下一次 ACTION_DOWN 的 resetTouchState()。
     */
    @Test fun aTerminalEventAlwaysReleasesEvenAfterAnEarlyTeardownRetractedTheRecord() {
        assertTrue(controller.contains("private var cooperativeInterceptParent: ViewParent? = null"))

        // 1. 协作态立禁令时把那一层另记一份——放行入口的兜底来源。
        val dispatch = MotionSource.functions(controller, "dispatchActive").single()
        val cooperativeDrag = dispatch.after(
            "if (decision == ElasticGestureDecision.CAPTURE || decision == ElasticGestureDecision.DRAG) {")
            .before("if (!suppressRemainder) {")
        assertTrue(cooperativeDrag.contains("cooperativeInterceptParent = interceptParent"))

        // 2. 中途收尾绝不能碰这份兜底记录，否则终止路径又放不掉了（注释里提到不算）。
        val teardown = MotionSource.code(MotionSource.functions(controller, "clearGesture").single())
        assertFalse(teardown.contains("cooperativeInterceptParent"))
        assertTrue(teardown.contains("releaseIntercept(allowCooperativeRelease = streamEnded || !cooperativeHeld)"))

        // 3. 放行入口：记录已空时用兜底那层，且兜底只在真正放行时才清空。
        val release = MotionSource.code(MotionSource.functions(controller, "releaseIntercept").single())
        assertTrue(release.contains("val parent = interceptParent ?: cooperativeInterceptParent"))
        release.assertOrdered("if (!allowCooperativeRelease) return", "cooperativeInterceptParent = null")
        release.assertOrdered("cooperativeInterceptParent = null", "parent?.requestDisallowInterceptTouchEvent(false)")

        // 4. 非协作路径逐字等价：不写兜底字段，仍只认 interceptParent。
        val nonCooperative = dispatch.after("if (!suppressRemainder) {")
            .before("dragTo(event.rawX - downX, event.rawY - downY, event.eventTime)")
        assertTrue(nonCooperative.contains("interceptParent = target?.parent"))
        assertFalse(nonCooperative.contains("cooperativeInterceptParent"))

        // 5. 两条终止路径都走 endStream（streamEnded = true），不经过中途的 clear()。
        assertTrue(MotionSource.functions(controller, "endStream").single()
            .contains("clearGesture(streamEnded = true)"))
    }

    @Test fun cooperativeOwnersAreHitWholeAndTheCardBecomesTheGroup() {
        val hit = MotionSource.functions(controller, "hitTarget").single()
        assertTrue(hit.contains("val gestureOwner = view.tag == COOPERATIVE_TAG"))
        assertTrue(hit.contains("!gestureOwner && (view is AbsSeekBar"))
        // 协作容器要先下钻：内部被排除或自管的子控件仍然阻断它；没有子控件命中时容器自身才命中。
        hit.assertOrdered("if (view is ViewGroup) {", "if (gestureOwner) return Hit(view, x, y)")

        val group = MotionSource.functions(controller, "resolveCooperativeGroup").single()
        assertTrue(group.contains("var node = owner.parent as? View"))
        assertTrue(group.contains("node.background?.alpha ?: 0 > 0"))
        assertTrue(group.contains("node.tag != CONTAINER_TAG && !ElasticClipPolicy.isViewport(node)"))
        // 找不到可形变的卡片（只剩窗口根或整屏容器）就不参与弹性，绝不能把整窗当成形变组。
        assertTrue(group.contains("return null"))

        val begin = MotionSource.functions(controller, "begin").single()
        assertTrue(begin.contains("val owner = hitPath.lastOrNull { it.tag == COOPERATIVE_TAG }"))
        assertTrue(begin.contains("cooperative = true"))
        assertTrue(begin.contains("resolveCooperativeGroup(owner)"))
        assertTrue(begin.contains("if (group == null) {"))
        assertTrue(begin.contains("GeometryStamp(ancestor, relaxed = cooperative && ancestor === owner)"))

        assertTrue(controller.contains("const val COOPERATIVE_TAG = \"lumen.elastic.cooperative\""))
        assertTrue(controller.contains("private class GeometryStamp(source: View, private val relaxed: Boolean = false)"))
        // 协作控件自管几何：布局位置、滚动与变换都不参与"还是不是按下那一刻"的判读。
        assertTrue(controller.contains("if (!relaxed && (v.width != width || v.height != height || v.left != left || v.top != top ||"))
        // 仍可用的控件必须继续算"没变"：写成 v.isEnabled 会让每一次长按都判失效，捕获整体失灵。
        val stamp = MotionSource.functions(controller, "matches").single()
        assertTrue(stamp.contains("v.visibility != View.VISIBLE || !v.isEnabled ||"))
    }
}
