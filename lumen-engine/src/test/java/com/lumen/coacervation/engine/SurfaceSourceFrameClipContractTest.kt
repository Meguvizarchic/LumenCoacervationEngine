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
