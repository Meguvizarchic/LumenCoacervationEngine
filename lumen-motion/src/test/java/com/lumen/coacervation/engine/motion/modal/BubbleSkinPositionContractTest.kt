// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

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
