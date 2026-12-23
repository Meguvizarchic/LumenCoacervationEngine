// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.motion.modal

import com.lumen.coacervation.engine.contract.MotionSource
import com.lumen.coacervation.engine.contract.assertOrdered
import org.junit.Assert.*
import org.junit.Test

class ModalTitleDescriptionTest {
    @Test fun descriptionsFadeContinuouslyAndAreAlreadyVisibleBeforeFinalRelease() {
        assertEquals(1f, ModalTitleMotionSpec.descriptionWeight(0f), 0f)
        assertEquals(.5f, ModalTitleMotionSpec.descriptionWeight(.15f), .000001f)
        assertEquals(0f, ModalTitleMotionSpec.descriptionWeight(.3f), 0f)
        assertEquals(0f, ModalTitleMotionSpec.descriptionWeight(1f), 0f)
        var last = 1f
        for (step in 0..1000) {
            val current = ModalTitleMotionSpec.descriptionWeight(step / 1000f)
            assertTrue(current <= last && current in 0f..1f)
            assertTrue(last - current < .006f)
            last = current
        }
        assertTrue(ModalTitleMotionSpec.descriptionWeight(.001f) > .999f)
        assertEquals(1f, ModalTitleMotionSpec.descriptionWeight(Float.NaN), 0f)
    }

    @Test fun descriptionsStayAboveTheMorphAndMergedRowsNeverRedrawTheTitle() {
        val code = MotionSource.file("ModalTitleDescriptions")
        assertFalse(code.contains("source.overlay"))
        assertTrue(code.contains("Block(source, 1,"))
        val titleDraw = MotionSource.functions(MotionSource.file("ModalTitleMotion"), "onDraw").single()
        assertTrue(titleDraw.contains("descriptions.draw(canvas)"))
        val draw = MotionSource.functions(code, "draw").single()
        assertTrue(draw.contains("layout.getLineTop(block.firstLine)"))
        assertTrue(draw.contains("paint.color = borrowedColor"))
        assertTrue(draw.contains("finally"))
        assertEquals(1, Regex("layout\\.draw\\(this\\)").findAll(draw).count())
        for (name in listOf("Bitmap", "StaticLayout", "setText(", "requestLayout")) {
            assertFalse(name, draw.contains(name))
        }
    }

    @Test fun closeRestoresDescriptionsBeforeHandingBackTheNativeText() {
        val source = MotionSource.file("ModalTitleMotion")
        val closed = MotionSource.functions(source, "closed").single()
        closed.assertOrdered("descriptions.apply(0f)", "descriptions.dispose()")
        closed.assertOrdered("descriptions.dispose()", "restoreSourceText()")
        val expanded = MotionSource.functions(source, "expanded").single()
        assertFalse(expanded.contains("descriptions.dispose()"))
        assertFalse(expanded.contains("restoreSourceText()"))
    }

    @Test fun returningTitleWaitsForTheSourceWindowFrameBeforeDialogRemoval() {
        val source = MotionSource.file("ModalTitleMotion")
        val finish = MotionSource.functions(source, "finishAfterSourceDraw").single()
        assertTrue(finish.contains("registerFrameCommitCallback"))
        assertTrue(finish.contains("unregisterFrameCommitCallback"))
        assertTrue(finish.contains("handler.postDelayed(release, 80L)"))
        finish.assertOrdered("descriptions.restoreNative()", "source.invalidate()")
        val controller = MotionSource.functions(MotionSource.file("IconAnchoredMotionController"), "finish").single()
        assertTrue(controller.contains("title.finishAfterSourceDraw(complete)"))
        assertTrue(controller.contains("if (session.owns(token))"))
        controller.assertOrdered("startReturnRecoil()", "title.finishAfterSourceDraw(complete)")
        val start = MotionSource.functions(MotionSource.file("IconAnchoredMotionController"), "startReturnRecoil").single()
        start.assertOrdered("onReturnRecoil?.invoke", "title?.let(driver::follow)", "源帧等待只保护标题交接，不能延迟回弹")
        val descriptions = MotionSource.file("ModalTitleDescriptions")
        assertTrue(descriptions.contains("windowX - rootLocation[0], windowY - rootLocation[1]"))
    }

    @Test fun sourceTextIsNotBorrowedBeforeTheDialogHasItsFirstFrame() {
        val controller = MotionSource.file("IconAnchoredMotionController")
        assertFalse(MotionSource.functions(controller, "prepareFirstFrame").single().contains("titleMotion?.prepare"))
        val entry = MotionSource.functions(controller, "startEntry").single()
        assertTrue(entry.contains("layer.postOnAnimation"))
        entry.assertOrdered("state != MotionState.ENTERING", "titleMotion?.prepare(0f)")
        val title = MotionSource.file("ModalTitleMotion")
        val draw = MotionSource.functions(title, "onDraw").single()
        assertTrue(draw.contains("if (sourceBorrowPending)"))
        assertTrue(draw.contains("descriptions.hideNative()"))
    }

    @Test fun overlappingPanelsCannotRevealADescriptionStillHeldByAnotherPanel() {
        val owners = ModalTitleColorOwners<Any, Float>()
        val view = Any(); val old = Any(); val next = Any()
        owners.acquire(view, old, .72f)
        owners.acquire(view, next, 0f)
        owners.updateWeight(view, old, 0f)
        assertEquals(0f, owners.updateWeight(view, next, .5f), 0f)
        assertNull(owners.release(view, old))
        assertEquals(.5f, owners.weight(view), 0f)
        assertEquals(.72f, owners.release(view, next)!!, 0f)
        assertEquals(1f, owners.weight(view), 0f)
    }
}
