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
import com.lumen.coacervation.engine.contract.normalizedWhitespace
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrostedCustomBackgroundContractTest {
    @Test fun ordinarySessionPassesApplicationContextAndWorkerUsesTheExistingAssetDecoder() {
        val session = SourceContract.read("runtime/ActivitySkinSession.kt")
        assertTrue(session.contains("backgroundContext = activity.applicationContext"))
        val renderer = SourceContract.read("material/FrostedMaterialRenderer.kt")
        val request = renderer.after("private fun requestBackdrop").before("private fun acceptBackdrop")
        val worker = request.after("work = worker.submit")
        assertTrue(worker.contains("LiquidBackgroundStore.decodeBackdrop(context, config"))
        assertFalse(worker.contains("SkinRepository"))
        val factory = renderer.after("private object ModernBackdropFactory").before("private class ModernSurfaceDrawable")
        assertTrue(factory.contains("ModernMaterialPolicy.sampleSize(width, height)"))
        factory.assertOrdered("customBackground?.invoke(w, h)", "AmbientBackdropScene.paint")
        assertFalse(renderer.contains("PixelCopy"))
    }

    @Test fun foregroundMemoryReleaseKeepsTheDisplayUnderlayUntilStopOrClose() {
        val renderer = SourceContract.read("material/FrostedMaterialRenderer.kt")
        val root = renderer.after("fun bindRoot(view: View)").before("override fun surface")
        assertTrue(root.contains("val current = rootBackdrop"))
        val release = renderer.after("fun releaseMemory()").before("fun stop()")
        assertTrue(release.normalizedWhitespace().contains("if (!lifecycle.canWork) { rootBackdrop = null"))
        assertTrue(release.contains("frame = null; sampleShader = null; samplePaint.shader = null"))
    }

}
