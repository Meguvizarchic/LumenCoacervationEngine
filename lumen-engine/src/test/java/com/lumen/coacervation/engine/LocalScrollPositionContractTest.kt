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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalScrollPositionContractTest {
    @Test fun localScrollKeepsPauseMemoryRecordingAndWindowOwnershipGates() {
        val session = SourceContract.read("host/LumenSurfaceSession.kt")
        val scroll = session.after("public fun notifyScrollPositionChanged(scrollHost: View)").before("public fun pause()")
        assertTrue(scroll.contains("if (closed) return"))
        assertTrue(scroll.contains("checkMain()"))
        assertTrue(scroll.contains("paused || memoryReleased || !options.enabled"))
        assertTrue(scroll.contains("if (recordingDepth > 0)"))
        assertTrue(scroll.contains("recordingScrolls.defer(scrollHost)"))
        assertTrue(scroll.contains("!scrollHost.isAttachedToWindow || !scrollHost.isShown"))
        assertTrue(scroll.contains("content.rootView !== windowRoot"))
        assertTrue(scroll.contains("!content.hasWindowFocus()"))
        assertTrue(scroll.contains("host.background !== entry.drawable"))
        assertTrue(scroll.contains("failure(host, entry) != LumenSurfaceFailure.NONE"))
        assertFalse(scroll.contains("memoryReleased=false"))
        assertFalse(scroll.contains("recordSource("))
        assertFalse(scroll.contains("createBitmap("))
    }

    @Test fun sourceRecordingReplaysDeferredActualScrollOnlyAfterTheOutermostFinally() {
        val session = SourceContract.read("host/LumenSurfaceSession.kt")
        val recording = session.after("private fun recordSource(").before("private fun registerTrim()")
        assertTrue(recording.contains("recordingScrolls.beginRecord()"))
        val draw = recording.indexOf("source.drawContent(canvas)")
        val restore = recording.indexOf("finally { canvas.restoreToCount(saved) }")
        val finish = recording.indexOf("recordingScrolls.finishRecord(!closed && !paused, applyDeferredScroll)")
        assertTrue(draw >= 0 && restore > draw && finish > restore)
        assertTrue(recording.substring(restore, finish).contains("} finally {"))
        assertTrue(recording.contains("recordingScrolls.finishRecord(!closed && !paused, applyDeferredScroll)"))
        val callback = session.after("private val applyDeferredScroll:").before("private var listener:")
        assertTrue(callback.contains("isolate { notifyScrollPositionChanged(host) }"))
        assertFalse(callback.contains("drawContent("))
        val close = session.after("override fun close()").before("private inner class Group(")
        assertTrue(close.contains("recordingScrolls.clear()"))
        val pause = session.after("public fun pause()").before("public fun resume()")
        assertTrue(pause.contains("recordingScrolls.clear()"))
    }

    @Test fun localScrollComparesAffectedRelativeMapsAndOnlyMarksSourceContentDirty() {
        val session = SourceContract.read("host/LumenSurfaceSession.kt")
        val scroll = session.after("public fun notifyScrollPositionChanged(scrollHost: View)").before("public fun pause()")
        assertTrue(scroll.contains("ScrollSurfaceScope.contains(content, scrollHost)"))
        assertTrue(scroll.contains("content === scrollHost"))
        assertTrue(scroll.contains("ScrollSurfaceScope.contains(scrollHost, content)"))
        assertTrue(scroll.contains("if (contentChanged) group.invalidateScrollContent()"))
        assertTrue(scroll.contains("ScrollSurfaceScope.contains(host, scrollHost)"))
        val scopeFilter = scroll.indexOf("if (!sourceMoved && !ScrollSurfaceScope.contains(host, scrollHost)")
        val feedbackCheck = scroll.indexOf("if (failure(host, entry) != LumenSurfaceFailure.NONE)")
        assertTrue(scopeFilter >= 0 && scopeFilter < feedbackCheck)
        assertTrue(scroll.contains("entry.sourceToTarget(content, scrollSampleMatrix)"))
        assertTrue(scroll.contains("if (entry.scrollGeometry.needsRefresh(scrollMatrixValues))"))
        assertTrue(scroll.contains("entry.invalidateFrame()"))
        assertFalse(scroll.contains("scrollGeometry.record("))
        val dirty = session.after("fun invalidateScrollContent()").before("override fun onGlobalLayout()")
        assertTrue(dirty.contains("if (!dirty)"))
        assertTrue(dirty.contains("source.coordinateView.postInvalidateOnAnimation()"))
        assertTrue(dirty.contains("timeline.contentChanged()"))
        assertTrue(dirty.contains("sampler.invalidate()"))
        assertFalse(dirty.contains("recordSource("))
        assertFalse(dirty.contains("record("))
    }

    @Test fun onlyVisibleDynamicHardwareDrawPublishesPureRelativeGeometry() {
        val session = SourceContract.read("host/LumenSurfaceSession.kt")
        val draw = session.after("override fun draw(canvas: Canvas)").before("private fun configureEnhancedPath(")
        assertTrue(draw.contains("if (recordingDepth > 0 || closed"))
        val saveRelative = draw.indexOf("sampleMatrix.getValues(scrollGeometryValues)")
        val gpuDraw = draw.indexOf("group.capture!!.draw(")
        val publish = draw.indexOf("entry.scrollGeometry.record(scrollGeometryValues)")
        assertTrue(saveRelative >= 0 && saveRelative < gpuDraw && gpuDraw < publish)
        assertTrue(draw.contains("canvas.isHardwareAccelerated && backend != LumenSurfaceBackend.STATIC && visibleEffect"))
        assertTrue(draw.contains("if (!sampleGeometryReady) sampleMatrix.getValues(scrollGeometryValues)"))
        val animation = session.after("public fun notifyPositionChanged()").before("public fun notifyScrollPositionChanged(")
        assertTrue(animation.contains("entries.forEach { it.invalidateFrame() }"))
        assertFalse(animation.contains("scrollGeometry"))
    }

    /**
     * 窗口级布局/滚动监听只做作用域标记：无关子树的布局/滚动不再让整组置脏重录，但内容真的变了
     * （源或它的子树被弄脏、源自身滚动偏移变化）时必须仍走原来那套整组失效，否则玻璃会停在旧内容上。
     * 滚动通知路径的 [invalidateScrollContent] 必须保持无条件置脏（滚动/翻页不能丢）。
     *
     * 源被祖先带着移动（祖先 scrollTo / translation 动画 / 祖先重新布局）时平台只弄脏祖先，源自身既不变脏
     * 也不改 scrollX/Y：必须靠跨帧的源全局矩阵快照补回采样器重采，否则软件采样停在旧的相对矩阵上。
     *
     * 目标侧同理：目标自身重新布局、被祖先带着移动或单纯改尺寸时源既不变脏也不改 scrollX/Y，源侧快照也拦不住，
     * 而软件采样的取样区与输出缓冲由目标几何决定（API 27 上没有 GPU 采集兜底），必须同样补回采样器重采。
     */
    @Test fun windowListenersOnlyInvalidateWhenTheSourceItselfChanged() {
        val session = SourceContract.read("host/LumenSurfaceSession.kt")
        assertTrue("窗口级滚动监听改为作用域标记", session.contains("override fun onScrollChanged() { markSourceContent() }"))
        assertTrue("窗口级布局监听改为作用域标记", session.contains("override fun onGlobalLayout() { markSourceContent() }"))
        assertTrue("监听仍必须注册，否则标记不会发生",
            session.contains("current.addOnScrollChangedListener(this)") && session.contains("current.addOnGlobalLayoutListener(this)"))
        assertTrue("监听仍必须有移除路径",
            session.contains("it.removeOnScrollChangedListener(this)") && session.contains("it.removeOnGlobalLayoutListener(this)"))
        val mark = session.after("private fun markSourceContent() {").before("fun selfFeedback(): Boolean {")
        assertTrue("必须读到源视图自己", mark.contains("val content = source.coordinateView"))
        assertTrue("源自身滚动偏移变化要能捕获（平台只弄脏它的父级）",
            mark.contains("content.scrollX != lastScrollX || content.scrollY != lastScrollY"))
        assertTrue("内容真的变了仍走原来的整组失效",
            mark.contains("dirty = true; timeline.contentChanged(); sampler.invalidate()"))
        assertTrue("偏移快照必须更新，否则每帧都判成变化", mark.contains("lastScrollX = content.scrollX; lastScrollY = content.scrollY"))
        assertFalse("标记不得直接重录内容", mark.contains("recordSource("))
        assertFalse("标记不得直接重录内容", mark.contains(".record(recorder"))
        assertFalse("标记不得直接重录内容", mark.contains("drawContent("))
        // 窗口级监听被收窄后，pre-draw 的 content.isDirty 判定必须原样保留，否则内容变化会漏重录。
        assertTrue(session.contains("if (!dirty && (!observesViewInvalidations || !content.isDirty)) return true"))

        // —— 源被祖先带着移动的兜底 ——
        assertTrue("必须只算一次源全局矩阵并与快照比较",
            mark.contains("matrices.localToScreen(content, sourcePositionValues)"))
        assertTrue("快照必须跨帧保留并参与比较",
            mark.contains("sourcePosition.needsRefresh(sourcePositionValues)"))
        assertTrue("快照必须登记，否则每帧都判成变化",
            mark.contains("sourcePosition.record(sourcePositionValues)"))
        assertTrue("求值失败（未挂窗/非有限矩阵）时必须保守重采",
            mark.contains("val moved = !resolved || sourcePosition.needsRefresh(sourcePositionValues)"))
        assertTrue("内容没变且源与目标都没被移动时必须整体拦下，不回到每帧置脏",
            mark.contains("if (changed) {") && mark.contains("if (!moved && !targetsMoved) return"))
        mark.assertOrdered("if (changed) {", "if (!moved && !targetsMoved) return", "内容真的变了时必须先走整组失效并直接返回")
        val afterGuard = mark.after("if (!moved && !targetsMoved) return")
        assertTrue("纯位移只重采采样器，不得重录内容", afterGuard.contains("sampler.invalidate()"))
        assertFalse("纯位移不得置脏重录内容", afterGuard.contains("dirty = true"))
        assertFalse("纯位移不得推进 contentVersion", afterGuard.contains("timeline.contentChanged()"))
        // 快照必须独立于按帧缓存：不得读写 geometryEpoch，否则会把上一帧的缓存带进比较。
        // 只看"读写"而不看字面出现：切片里还带着下一个函数的 KDoc，它按名字引用了按帧缓存。
        assertFalse("源位置快照不得读写按帧缓存",
            mark.contains("geometryEpoch++") || mark.contains("geometryEpoch =") || mark.contains("geometryEpoch)"))
        assertTrue("快照必须是跨帧状态", session.contains("private val sourcePosition = ScrollSamplingGeometry()") &&
            session.contains("private val sourcePositionValues = FloatArray(9)"))
        // 窗口监听只调一次：多算一次 localToScreen 的代价受这个单点约束。
        assertTrue("窗口监听仍各自只调一次标记",
            session.contains("override fun onScrollChanged() { markSourceContent() }") &&
                session.contains("override fun onGlobalLayout() { markSourceContent() }"))

        // —— 目标侧位移/尺寸变化的兜底（API 27 只有软件后端，漏了它玻璃就停在前一个位置的像素上）——
        assertTrue("窗口监听必须逐条问一遍本组目标是否移动",
            mark.contains("if (entry.group === this && entry.markTargetMoved(sourcePositionValues)) targetsMoved = true"))
        assertTrue("源矩阵求值失败时不得用脏值更新目标快照",
            mark.contains("if (resolved) {") && mark.contains("for (i in 0 until entries.size) {"))
        val targetMark = session.after("fun markTargetMoved(frameSourceGlobal: FloatArray): Boolean {")
            .before("override fun onViewAttachedToWindow(v: View) { group?.dirty = true }")
        assertTrue("只走目标自己那条祖先链（源全局矩阵由调用方算好）",
            targetMark.contains("matrices.sourceToTarget(frameSourceGlobal, view, markMatrix)") &&
                targetMark.contains("matrices.sourceToTarget(frameSourceGlobal, target, markMatrix)"))
        assertTrue("快照必须跨帧保留并参与比较",
            targetMark.contains("markGeometry.needsRefresh(markValues)") &&
                targetMark.contains("markGeometry.record(markValues)"))
        assertTrue("目标尺寸同样决定采样区与输出缓冲，纯改尺寸也要重采",
            targetMark.contains("target.width != markWidth || target.height != markHeight"))
        assertTrue("求值失败（未挂窗/非有限矩阵）时必须保守重采", targetMark.contains("val moved = !resolved ||"))
        assertFalse("目标快照不得读写按帧缓存",
            targetMark.contains("geometryEpoch++") || targetMark.contains("geometryEpoch =") || targetMark.contains("geometryEpoch)"))
        assertFalse("目标快照不得重录内容", targetMark.contains("recordSource(") || targetMark.contains("timeline.contentChanged()"))
    }

    /** 每帧缓存的失效点：pre-draw、滚动通知与条目增删改，缺一条就会把过期判定带进下一帧。 */
    @Test fun perFrameGeometryCachesAreInvalidatedOnEveryNewFrameAndStructuralChange() {
        val session = SourceContract.read("host/LumenSurfaceSession.kt")
        val preDraw = session.after("override fun onPreDraw(): Boolean {").before("val content = source.coordinateView")
        assertTrue("新的一帧必须作废缓存", preDraw.contains("geometryEpoch++"))
        val scroll = session.after("recordingScrolls.defer(scrollHost)").before("val windowRoot = scrollHost.rootView")
        assertTrue("滚动通知可能发生在上一帧 pre-draw 之后", scroll.contains("geometryEpoch++"))
        assertTrue("条目移除后祖先关系可能变化",
            session.contains("entries.remove(entry); geometryEpoch++"))
        assertTrue("配置变化可能改变 enabled 判定", session.after("private fun updateEntry(entry: Entry, value: LumenSurfaceOptions) {")
            .before("if (tintOnly) {").contains("geometryEpoch++"))
    }

    @Test fun successfulCaptureGeometryChangesRefreshOnlyExistingGpuProxies() {
        val session = SourceContract.read("host/LumenSurfaceSession.kt")
        val capture = session.after("if (current.record(recorder, options, available, gpuScale))").before("else { budgetRejected = true")
        assertTrue(capture.contains("captureGeometry.update(content.width, content.height, current.recordedWidth,"))
        assertTrue(capture.contains("current.recordedHeight, current.scaleX, current.scaleY"))
        assertTrue(capture.contains("entry.group === this && entry.gpu != null"))
        assertTrue(capture.contains("entry.stateBackend == LumenSurfaceBackend.GPU"))
        assertTrue(capture.contains("entry.invalidateFrame()"))
        val release = session.after("fun releaseGpu() {").before("fun release() {")
        assertTrue(release.contains("captureGeometry.clear()"))
        val recorder = SourceContract.read("host/SurfaceCaptureApi31.kt")
            .after("fun record(").before("fun draw(")
        recorder.assertOrdered("source.drawContent(canvas)", "recordedWidth = width")
        recorder.assertOrdered("recordedWidth = width", "return true")
    }
}
