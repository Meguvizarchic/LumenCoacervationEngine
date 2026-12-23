// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.motion.modal

import com.lumen.coacervation.engine.contract.MotionSource
import com.lumen.coacervation.engine.contract.SourceContract
import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.normalizedWhitespace
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 接线回归，不替代设备触摸、动画帧或渲染性能验证。 */
class BubbleMotionIntegrationTest {
    private fun source(name: String): String {
        return MotionSource.file(name)
    }

    @Test
    fun `late entry cannot reopen a closing or dismissed bubble`() {
        val source = source("BubbleMotionController")
        listOf("prepareFirstFrame", "startEntry").forEach { name ->
            assertTrue(source.after("fun $name() {").trimStart()
                .startsWith("if (state != MotionState.PREPARING_ENTRY) return"))
        }
        assertTrue(source("LumenModalPresenter").contains("if (!dialog.isShowing || bubbleController.isClosing) return true"))
    }

    @Test
    fun `retarget duration is scaled exactly once and predictive start is captured`() {
        val source = source("BubbleMotionController")
        assertEquals(1, Regex("InterruptibleMotionPolicy.remainingDuration\\(").findAll(source).count())
        assertTrue(source.contains("predictiveStartExpansion = expansion"))
        assertTrue(source.contains("BubbleMotionSpec.predictiveExpansion(predictiveStartExpansion, mapped)"))
        assertTrue(source.contains("MotionTimeDomain.wallDurationMs(actualDuration, AnimatorDurationScale.current(layer.context))"))
        assertTrue(source.contains("InterruptibleMotionContinuation(start, target, session.velocity(now), wallDuration)"))
    }

    @Test
    fun `dialog placement uses actual root coordinates and keeps first close callback`() {
        val source = source("LumenModalPresenter")
        val bubble = MotionSource.functions(source, "presentBubbleModal").single()
        val flat = bubble.normalizedWhitespace()
        assertTrue(bubble.contains("bubbleSourceLocation[0] - bubbleRootLocation[0]"))
        assertTrue(bubble.contains("bubbleSourceLocation[1] - bubbleRootLocation[1]"))
        assertTrue(bubble.contains("bubbleLayer.setAnchor(localAnchor)"))
        assertTrue(bubble.contains("bubbleLayer.setPlacement(placement)"))
        assertTrue(flat.contains("if (!bubbleController.isClosing) { context.recoilGeneration = presentationGeneration context.pendingAnchoredAfterClose.set(after) }"))
        assertTrue(source.contains("removeOnGlobalLayoutListener(bubbleLayoutListener)"))
        assertTrue(bubble.contains("updateBubbleGeometry() || container.isLayoutRequested"))
    }
}
