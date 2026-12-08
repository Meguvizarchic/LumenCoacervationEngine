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
        // 从协作控件的父容器起禁止拦截：控件与卡片之间的中间容器也不能把事件截走。
        assertTrue(move.contains("interceptParent = cooperativeOwner?.parent ?: target?.parent"))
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
        assertTrue(controller.contains("cooperative = false\n        cooperativeOwner = null\n        releaseIntercept()"))
    }

    @Test fun cooperativeOwnersAreHitWholeAndTheCardBecomesTheGroup() {
        val hit = MotionSource.functions(controller, "hitTarget").single()
        assertTrue(hit.contains("val gestureOwner = view.tag == COOPERATIVE_TAG"))
        assertTrue(hit.contains("!gestureOwner && (view is AbsSeekBar"))
        // 协作容器要先下钻：内部被排除或自管的子控件仍然阻断它；没有子控件命中时容器自身才命中。
        assertTrue(hit.indexOf("if (view is ViewGroup) {") < hit.indexOf("if (gestureOwner) return Hit(view, x, y)"))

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
