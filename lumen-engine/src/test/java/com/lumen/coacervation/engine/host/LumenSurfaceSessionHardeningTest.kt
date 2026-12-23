// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.host

import com.lumen.coacervation.engine.contract.SourceContract
import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.assertOrdered
import com.lumen.coacervation.engine.contract.before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 局部视效会话硬化测试：守住浮动 VTO 防双注册、ensure 保留增强配置、非抛错 tryBindTarget、
 * 热路径零迭代查表与单次原始快照、圆角/复合 getOutline 及 MaterialOpacityDrawable 转发。
 */
class LumenSurfaceSessionHardeningTest {
    private val session = SourceContract.read("host/LumenSurfaceSession.kt")

    @Test fun groupObservesOnlyWhenAttachedAndRemovesBeforeAdding() {
        val group = session.after("private inner class Group(").before("private fun isWithin(")
        val initBlock = group.after("init {").before("private fun makeSampler()")
        assertTrue(initBlock.contains("if (source.coordinateView.isAttachedToWindow) observe()"))
        val observe = group.after("private fun observe()").before("private fun unobserve()")
        assertTrue(observe.contains("if (closed) return"))
        assertTrue(observe.contains("if (!view.isAttachedToWindow) return"))
        observe.assertOrdered("current.removeOnPreDrawListener(this)", "current.addOnPreDrawListener(this)")
        val focus = group.after("override fun onWindowFocusChanged(").before("override fun onScrollChanged()")
        assertTrue(focus.contains("if (closed) return"))
        val mark = group.after("private fun markSourceContent()").before("fun selfFeedback()")
        assertTrue(mark.contains("if (closed || paused || memoryReleased || !options.enabled) return"))
        assertTrue(mark.contains("if (!changed && !sampler.hasEntries) return"))
    }

    @Test fun registerTrimSkipsDuplicateApplicationCallbackWhenHubIsInstalled() {
        val registerTrim = session.after("private fun registerTrim()").before("private fun unregisterTrim()")
        assertTrue(registerTrim.contains("!LumenMemoryPressureHub.hasSystemCallbacks"))
    }

    @Test fun ensureThreeArgPreservesExistingEnhancementsAndFourArgUpdatesThem() {
        val ensureBlock = session.after("public fun ensure(").before("public fun ensureSource(")
        assertTrue(ensureBlock.contains("reuse(view, surface, null, source, null)"))
        assertTrue(ensureBlock.contains("enhancements: LumenSurfaceEnhancements): LumenSurfaceBinding"))
        assertTrue(ensureBlock.contains("reuse(view, surface, null, source, enhancements)"))
        val reuse = session.after("private fun reuse(").before("/** A draw target has its own identity")
        assertTrue(reuse.contains("enhancements: LumenSurfaceEnhancements?"))
        assertTrue(reuse.contains("if (enhancements != null) updateEntryEnhancements(entry, enhancements)"))
    }

    @Test fun tryBindTargetReturnsNullWhenClosedOrAtBudgetWithoutThrowing() {
        val tryBind = session.after("public fun tryBindTarget(").before("internal fun bindViewDrawOnly(")
        assertTrue(tryBind.contains("if (closed) return null"))
        assertTrue(tryBind.contains("if (!replacing && entries.size >= options.maxSurfaces) return null"))
        assertTrue(tryBind.contains("return bindTarget(target, surface, source, enhancements)"))
        assertFalse(tryBind.contains("require("))
    }

    @Test fun hotPathsUseEntryOfAndSingleRawLookup() {
        val backend = session.after("internal fun backendOf(").before("internal val isRecordingContent")
        assertTrue(backend.contains("entryOf(id)"))
        assertFalse(backend.contains("for (entry in entries)"))
        val weights = session.after("internal fun setMaterialWeights(").before("internal fun setMaterialOpacity(")
        assertTrue(weights.contains("entryOf(id)"))
        assertFalse(weights.contains("firstOrNull"))
        val draw = session.after("override fun draw(canvas: Canvas) {").before("private fun configureEnhancedPath(")
        assertTrue(draw.contains("group.sampler.readRaw(entry.target,rawSnapshot)"))
        assertFalse(draw.contains("group.sampler.rawShader(entry.target,1)"))
        assertTrue(draw.contains("if (entry.sourceToTargetFromGroup(group, sampleMatrix))"))
    }

    @Test fun surfaceDrawableReportsOutlineImplementsMaterialOpacityAndForwardsOpticalWeights() {
        val drawableDecl = session.after("private inner class SurfaceDrawable(").before("override fun onBoundsChange(")
        assertTrue(drawableDecl.contains("MaterialOpacityDrawable"))
        assertTrue(drawableDecl.contains("override fun setMaterialOpacity(value: Float, legibility: LumenMaterialLegibility)"))
        assertTrue(drawableDecl.contains("override fun effectiveMaterialOpacity(): Float"))
        val outline = session.after("override fun getOutline(outline: Outline)").before("override fun setAlpha(")
        assertTrue(outline.contains("outline.setRoundRect("))
        assertTrue(outline.contains("outline.setPath(shapeA)"))
        assertTrue(outline.contains("outline.setConvexPath(shapeA)"))
        val resolve = session.after("fun resolveMaterialOpacity()").before("val drawable = SurfaceDrawable(this)")
        assertTrue(resolve.contains("f.refraction, f.specular, f.chromatic, f.saturation"))
    }
}
