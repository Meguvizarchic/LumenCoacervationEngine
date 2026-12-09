package com.lumen.coacervation.engine.motion.modal

import com.lumen.coacervation.engine.contract.MotionSource
import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.assertOrdered
import com.lumen.coacervation.engine.contract.before
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleSkinPositionContractTest {
    @Test fun bubblePresenterConnectsRowMotionAndRestorationToTheEngine() {
        val controller = MotionSource.file("BubbleMotionController")
        val frame = controller.after("private fun apply(").before("private fun finish(")
        frame.assertOrdered("layer.applyFrame(clamped, entryShape)", "onContentMoved()")
        val settle = controller.after("private fun settleExpanded()").before("fun beginPredictiveBack(")
        settle.assertOrdered("layer.settleExpanded()", "onContentMoved()")
        val presenter = MotionSource.functions(MotionSource.file("LumenModalPresenter"), "presentBubbleModal").single()
        assertTrue(presenter.contains("onContentMoved = { lumen.notifyPositionChanged() }"))
    }
}
