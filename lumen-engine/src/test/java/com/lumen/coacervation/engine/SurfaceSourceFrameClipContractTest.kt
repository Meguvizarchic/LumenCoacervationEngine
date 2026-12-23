// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine

import com.lumen.coacervation.engine.contract.SourceContract
import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.assertOrdered
import com.lumen.coacervation.engine.contract.before
import org.junit.Assert.*
import org.junit.Test

class SurfaceSourceFrameClipContractTest {
    @Test fun gpuAndSoftwareUseOneFrameClipAndDeferredScrollCleanup() {
        val session = SourceContract.read("host/LumenSurfaceSession.kt")
        val record = session.after("private fun recordSource(").before("private fun contentPixels()")
        record.assertOrdered("canvas.clipRect(0, 0, view.width, view.height)", "source.drawContent(canvas)")
        record.assertOrdered("source.drawContent(canvas)", "canvas.restoreToCount(saved)")
        record.assertOrdered("canvas.restoreToCount(saved)", "recordingScrolls.finishRecord(!closed && !paused, applyDeferredScroll)")
        assertTrue(record.contains("recordingScrolls.beginRecord()"))
        assertTrue(record.contains("finally { canvas.restoreToCount(saved) }"))
        assertTrue(session.contains("override fun drawContent(canvas: Canvas) = recordSource(source, canvas)"))
        assertTrue(session.contains("recordContent = { recordSource(source, it) }"))
    }
}
