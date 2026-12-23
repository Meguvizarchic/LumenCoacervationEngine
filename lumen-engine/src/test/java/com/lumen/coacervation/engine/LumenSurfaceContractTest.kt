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
import com.lumen.coacervation.engine.contract.containsIgnoringWhitespace
import org.junit.Assert.*
import org.junit.Test

class LumenSurfaceContractTest {
    @Test fun frostedLensKeepsPressAndRippleDisplacementWithinTheCombinedBudget() {
        val shader = SourceContract.read("host/DirectSurfaceProgramApi33.kt")
            .after("half4 main(float2 coord){").before("color=saturation(color);")
        assertTrue(shader.containsIgnoringWhitespace("(pressSlope + waves) * sigma"))
        shader.assertOrdered("displacement+=softPoint(p)-p", "float travel=length(displacement)")
        assertTrue(shader.contains("materialBackground(p+displacement)"))
        assertFalse(shader.contains("background(softLens.x>0.5?softPoint(p)"))
    }
    @Test fun allFadeBackendsUseTheConfiguredCurve() {
        assertTrue(session().contains("LumenSurfaceFadeDirection.BOTTOM_TO_TOP, c.sampling.fadeCurve"))
        assertTrue(SourceContract.read("host/SurfaceCaptureApi31.kt").contains("LumenSurfaceFadeDirection.BOTTOM_TO_TOP, sampling.fadeCurve"))
        assertTrue(SourceContract.read("material/LiveBackdropSampler.kt").contains("profile.fadeEnd, reverse, profile.fadeCurve"))
    }
    private fun session()=SourceContract.read("host/LumenSurfaceSession.kt")
    @Test fun localSessionDoesNotTakeOverTheApplication() {
        val s=session()
        listOf("getSharedPreferences(","recreate(","setContentView(","setPreferredRefreshRate(","setOnTouchListener(","addView(").forEach {
            assertFalse("Local session must not $it",s.contains(it))
        }
    }
    @Test fun backgroundsAreRestoredOnlyWhileStillOwned() {
        val s=session()
        assertTrue(s.contains("view.background === entry.drawable"))
        assertTrue(s.contains("replaceBackground(view, entry.original)"))
        assertTrue(s.contains("removeOnAttachStateChangeListener(entry)"))
        assertTrue(s.contains("removeCallbacks(entry.dispatch)"))
    }
    @Test fun windowsAndFeedbackAreCheckedBeforeSampling() {
        val s=session()
        assertTrue(s.contains("host.windowToken != view.windowToken"))
        assertTrue(s.contains("parent === view"))
        assertTrue(s.contains("LumenSurfaceFailure.SELF_FEEDBACK"))
        assertTrue(s.contains("if (failure(host, entry) != LumenSurfaceFailure.NONE) { sampler.unregister(entry.target); entry.releaseGpu(); continue }"))
    }
    /**
     * 自反馈判定（祖先关系）一帧内不变，按帧标记缓存；但判定口径必须仍是「逐条走完整祖先链」。
     * 口径一旦被简化成「只查自己」或缓存跨帧保留，新挂进来源的宿主会被漏判成可采样（反馈鬼影）。
     */
    @Test fun selfFeedbackIsCachedPerFrameButStillWalksEveryEnabledAncestorChain() {
        val s=session()
        val feedback=s.after("fun selfFeedback(): Boolean {").before("fun sourceGlobal(): FloatArray?")
        assertTrue("缓存必须按帧标记失效",feedback.contains("if (feedbackStamp != geometryEpoch)"))
        assertTrue("仍逐条扫描全部条目",feedback.contains("for (i in 0 until entries.size)"))
        assertTrue("仍只统计已启用条目",feedback.contains("if (!candidate.config.enabled) continue"))
        assertTrue("仍走完整祖先链",feedback.contains("parent = parent.parent as? View"))
        assertTrue("命中判定不变",feedback.contains("if (parent === view)"))
        assertTrue("仍然尊重 excludesSurfaces",feedback.contains("if (!source.excludesSurfaces)"))
        val failure=s.after("private fun failure(host: View, entry: Entry)").before("private inner class Entry(")
        failure.assertOrdered("LumenSurfaceFailure.DIFFERENT_WINDOW", "group.selfFeedback()", "窗口归属仍排在自反馈之前")
        failure.assertOrdered("group.selfFeedback()", "LumenSurfaceFailure.INVALID_GEOMETRY", "自反馈仍排在几何判定之前")
        assertTrue("failure 仍按 excludesSurfaces 走缓存判定",
            failure.contains("if (!source.excludesSurfaces && group.selfFeedback()) return LumenSurfaceFailure.SELF_FEEDBACK"))
    }
    /** draw 尾部只复用本帧已有的矩阵：GPU 路径的相对矩阵，或按组按帧只算一次的源全局矩阵。 */
    @Test fun drawTailReusesThisFramesMatricesInsteadOfRecomposingBothChains() {
        val s=session()
        val tail=s.after("if (canvas.isHardwareAccelerated && backend != LumenSurfaceBackend.STATIC && visibleEffect")
            .before("private fun configureEnhancedPath(")
        assertTrue("已有矩阵时不得重算",tail.contains("sampleGeometryReady || entry.sourceToTargetFromGroup(group, sampleMatrix)"))
        assertTrue("复用路径不得再读回矩阵值",tail.contains("if (!sampleGeometryReady) sampleMatrix.getValues(scrollGeometryValues)"))
        assertTrue("相对足迹仍要登记",tail.contains("entry.scrollGeometry.record(scrollGeometryValues)"))
        val reuse=s.after("fun sourceToTargetFromGroup(group: Group, out: Matrix): Boolean {").before("var enhancements=")
        assertTrue("源的全局矩阵按组按帧复用",reuse.contains("val frameSourceGlobal = group.sourceGlobal() ?: return false"))
        assertTrue("安装背景的条目仍走矩阵工具的同公式重载",reuse.contains("matrices.sourceToTarget(frameSourceGlobal, it, out)"))
        assertTrue("自定义 target 仍是同一次序的相对矩阵",
            reuse.contains("SamplingMatrixMath.bitmapToTarget(frameSourceGlobal, targetGlobal, 1f, 1f, relative, inverse)"))
        val cache=s.after("fun sourceGlobal(): FloatArray?").before("override fun onViewAttachedToWindow")
        assertTrue("缓存必须按帧标记失效",cache.contains("if (sourceGlobalStamp != geometryEpoch)"))
        assertTrue("缓存仍用同一套矩阵工具求值",cache.contains("matrices.localToScreen(source.coordinateView, sourceGlobalValues)"))
    }
    /** draw(id) 按 id 二分定位：未命中仍要线性兜底，查找等价性不依赖列表顺序假设。 */
    @Test fun drawOnlyLookupKeepsALinearFallback() {
        val s=session()
        assertTrue(s.contains("val entry = entryOf(id) ?: return"))
        val lookup=s.after("private fun entryOf(id: Long): Entry?").before("internal fun draw(id: Long, canvas: Canvas")
        assertTrue("必须仍有线性兜底",lookup.contains("for (i in 0 until entries.size) if (entries[i].id == id) return entries[i]"))
        assertTrue("二分不得引入装箱查找",lookup.contains("entries[middle].id"))
    }
    @Test fun lateFramesAndMemoryHaveAnExplicitReleasePath() {
        val s=session()
        assertTrue(s.contains("LumenMemoryPressureHub.removeListener(memoryListener)"))
        assertTrue(s.contains("unregisterComponentCallbacks(trim)"))
        assertTrue(s.contains("removeOnPreDrawListener(this)"))
        assertTrue(s.contains("removeOnWindowFocusChangeListener(this)"))
        assertTrue(s.contains("sampler.suspend()"))
        assertTrue(s.contains("main.post(dispatch)"))
    }
    @Test fun softwareUpdatesDropStaleProfilesAndPreserveDisplayListBitmaps() {
        val s=SourceContract.read("material/LiveBackdropSampler.kt")
        assertTrue(s.contains("entry.profile != profile"))
        assertTrue(s.contains("entry.generation != job.generation"))
        assertTrue(s.contains("sharedBudget?.reserve(bytes)"))
        assertFalse(s.contains("texture?.recycle()"))
    }
    @Test fun softwareCaptureFiltersEachSurfaceBeforePreparingOrRecordingIt() {
        val s=SourceContract.read("material/LiveBackdropSampler.kt")
        val collect=s.after("private fun collectJobs(").before("private fun schedulePendingSample(")
        collect.assertOrdered("entry.cadence.remainingMs(", "prepare(view, entry,")
        assertTrue(collect.contains("if (result != null) for (index in plans.indices) plans[index].cadence.sampled(now)"))
        val trailing=s.after("private val trailingSample = Runnable").before("private var inFlight")
        assertFalse(trailing.contains("dirty = true"))
        val done=s.after("private fun onBatchDone(").before("private fun isInside(")
        assertTrue(done.contains("if (isActive) schedulePendingSample(System.nanoTime())"))
    }
}
