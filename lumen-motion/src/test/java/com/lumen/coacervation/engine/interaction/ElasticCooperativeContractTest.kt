package com.lumen.coacervation.engine.interaction

import com.lumen.coacervation.engine.contract.MotionSource
import com.lumen.coacervation.engine.contract.after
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
        assertTrue(move.contains("dragTo(event.rawX - downX, event.rawY - downY, event.eventTime)"))
        assertTrue(move.contains("return original(event)"))
        assertFalse(move.contains("ACTION_CANCEL"))
        assertFalse(move.contains("suppressRemainder = true"))

        val up = controller.after("if (event.actionMasked == MotionEvent.ACTION_UP) {").before("if (suppressRemainder) {")
        assertTrue(up.contains("if (cooperative && motion == Motion.DRAG)"))
        assertTrue(up.contains("motion = Motion.RELEASE"))
        assertTrue(up.contains("return original(event)"))
    }

    @Test fun cooperativeOwnersAreHitWholeAndTheCardBecomesTheGroup() {
        val hit = MotionSource.functions(controller, "hitTarget").single()
        assertTrue(hit.contains("val gestureOwner = view.tag == COOPERATIVE_TAG"))
        assertTrue(hit.contains("!gestureOwner && (view is AbsSeekBar"))
        assertTrue(hit.contains("if (gestureOwner) return Hit(view, x, y)"))

        val group = MotionSource.functions(controller, "resolveCooperativeGroup").single()
        assertTrue(group.contains("var node = owner.parent as? View"))
        assertTrue(group.contains("node.background?.alpha ?: 0 > 0"))

        val begin = MotionSource.functions(controller, "begin").single()
        assertTrue(begin.contains("val owner = hitPath.lastOrNull { it.tag == COOPERATIVE_TAG }"))
        assertTrue(begin.contains("cooperative = true"))
        assertTrue(begin.contains("resolveCooperativeGroup(owner)"))
        assertTrue(begin.contains("GeometryStamp(ancestor, relaxed = cooperative && ancestor === owner)"))

        assertTrue(controller.contains("const val COOPERATIVE_TAG = \"lumen.elastic.cooperative\""))
        assertTrue(controller.contains("private class GeometryStamp(source: View, private val relaxed: Boolean = false)"))
        assertTrue(controller.contains("(relaxed || (v.translationX == (owned?.writtenX ?: x)"))
    }
}
