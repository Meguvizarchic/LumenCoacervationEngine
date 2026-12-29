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
import com.lumen.coacervation.engine.host.LumenSurfaceBackend
import com.lumen.coacervation.engine.host.LumenSurfacePolicy
import com.lumen.coacervation.engine.liquid.LiquidCapabilityPolicy
import com.lumen.coacervation.engine.model.LiquidRenderBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 渲染管线、几何快路径、着色器共享预热、进程级省电枢纽与 API 31/32 低端探测的契约与策略护栏。
 */
class EnginePipelineOptimizationContractTest {
    @Test fun blurCapabilityProbeGatesApi31GpuPoliciesCleanly() {
        assertTrue(LumenSurfacePolicy.gpuAllowed(31, LumenSurfaceBackend.AUTO, enabled = true, failed = false, blurCapable = true))
        assertFalse(LumenSurfacePolicy.gpuAllowed(31, LumenSurfaceBackend.AUTO, enabled = true, failed = false, blurCapable = false))
        assertEquals(
            listOf(LiquidRenderBackend.BLUR, LiquidRenderBackend.TRANSLUCENT),
            LiquidCapabilityPolicy.candidateOrder(31, hardwareAccelerated = true, blurCapable = true)
        )
        assertEquals(
            listOf(LiquidRenderBackend.TRANSLUCENT),
            LiquidCapabilityPolicy.candidateOrder(31, hardwareAccelerated = true, blurCapable = false)
        )
        assertEquals(
            listOf(LiquidRenderBackend.REFRACTION, LiquidRenderBackend.TRANSLUCENT),
            LiquidCapabilityPolicy.candidateOrder(33, hardwareAccelerated = true, blurCapable = false)
        )
        val probe = SourceContract.read("glow/BlurCapabilityProbeApi31.kt")
        val body = probe.after("internal object BlurCapabilityProbeApi31")
        assertTrue(probe.contains("@RequiresApi(31)"))
        assertTrue(body.contains("isLowRamDevice"))
        assertTrue(body.contains("RenderEffect.createBlurEffect(4f, 4f, Shader.TileMode.CLAMP)"))
        assertFalse(body.contains("isCrossWindowBlurEnabled"))
    }

    @Test fun api37BackdropRecoversFromDiscardedDisplayListAndGuardsOverflow() {
        val native = SourceContract.read("host/RenderTargetBackdropApi37.kt")
        val draw = native.after("fun draw(").before("override fun close()")
        assertTrue(draw.contains("!current.hasDisplayList()"))
        assertTrue(draw.contains("nextWidth.toLong() + 2L * padding > Int.MAX_VALUE"))
    }

    @Test fun chromeGlassSkipsApi32RerecordAndPureBlurEffectRebuilds() {
        val glass = SourceContract.read("glow/GlowChromeGlassApi31.kt")
        assertTrue(glass.contains("val geometryDependent: Boolean get() = true"))
        assertTrue(glass.contains("!FilteredLayerRefresh.required() && underlay == null && !recordedHadUnderlay &&"))
        assertTrue(glass.contains("recordedHadUnderlay = underlay != null"))
        assertTrue(glass.contains("if (!effects.geometryDependent)"))
        val capture = SourceContract.read("host/SurfaceCaptureApi31.kt")
        assertTrue(capture.contains("override val geometryDependent: Boolean = prismLens != null || lens != null || sampling.fadeEnabled"))
    }

    @Test fun prismFoldsSaturationIntoAgslAndEliminatesOffscreenColorFilterPassOnApi33() {
        val shaders = SourceContract.read("prism/PrismShaders.kt")
        assertTrue(shaders.contains("uniform float saturation;"))
        assertTrue(shaders.contains("half4 prismSaturate(half4 c)"))
        val lens = SourceContract.read("prism/PrismLensApi33.kt")
        assertTrue(lens.contains("shader.setFloatUniform(\"saturation\", recipe.saturation)"))
        val capture = SourceContract.read("host/SurfaceCaptureApi31.kt")
        val prismBranch = capture.after("if (prism != null) {").before("if(options.material==LumenSurfaceMaterial.FROSTED")
        assertTrue(prismBranch.contains("if (prismLens != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)"))
        assertTrue(prismBranch.contains("} else if (prismSaturation != null) {"))
    }

    @Test fun liquidRefractionSharesRuntimeShaderAndClearsContentOnClose() {
        val refraction = SourceContract.read("liquid/LiquidRefractionBackendApi33.kt")
        assertTrue(refraction.contains("private object SharedLiquidRefractionProgram"))
        assertTrue(refraction.contains("SharedLiquidRefractionProgram.activeOwner"))
        val sync = refraction.after("private fun syncSharedOwnership()").before("override fun bindBackdrop(")
        assertTrue(sync.contains("current.setInputShader(\"content\", SharedLiquidRefractionProgram.emptyInput)"))
        val draw = refraction.after("override fun drawBackdrop(").before("override fun close()")
        assertTrue(draw.contains("check(!bound.isClosed)"))
        assertTrue(refraction.after("override fun close()").before("companion object")
            .contains("current.setInputShader(\"content\", SharedLiquidRefractionProgram.emptyInput)"))
        assertTrue(refraction.contains("if (abs(amount - 1.0) < 0.001) return color;"))
        val set = SourceContract.read("liquid/LiquidBackendSet.kt")
        val toTranslucent = set.after("fun advanceToTranslucent()").before("fun foreignRefractionDriver(")
        assertTrue(toTranslucent.contains("releaseForeignDriver()"))
        assertTrue(toTranslucent.contains("boundSources.clear()"))
        assertTrue(toTranslucent.contains("lastBoundBackdrop = null"))
        val close = set.after("override fun close()").before("private companion object")
        assertTrue(close.contains("boundSources.clear()"))
        assertTrue(close.contains("lastBoundBackdrop = null"))
    }

    @Test fun surfaceShaderPrewarmCompilesAllSharedAgslProgramsSafely() {
        val prewarm = SourceContract.read("host/SurfaceShaderPrewarmApi33.kt")
        assertTrue(prewarm.contains("@RequiresApi(33)"))
        for (target in listOf(
            "FrostedChromeLensApi33.shared",
            "LiquidChromeLensApi33.shared",
            "prewarmPrism()",
            "PrismHighlightApi33()",
            "DirectSurfaceProgramApi33(",
            "LiquidRefractionBackendApi33.prewarm()"
        )) {
            assertTrue("Missing prewarm target: $target", prewarm.contains(target))
        }
        assertTrue(prewarm.contains("rethrowIfFatal(error, allowLinkageError = true)"))
    }

    @Test fun sessionShortCircuitsApi37CheckClosesBeforeTeardownAndSupportsZeroAllocLegibility() {
        val session = SourceContract.read("host/LumenSurfaceSession.kt")
        val nativeEligible = session.after("fun nativeEligible(").before("fun releaseNative()")
        assertTrue(nativeEligible.contains("Build.VERSION.SDK_INT < 37 || !RenderTargetBackdropApi37.isSupported()) return false"))
        val close = session.after("override fun close()").before("private var activityCloser")
        close.assertOrdered("closed = true; listener = null", "while (entries.isNotEmpty()) remove(entries.last())")
        assertTrue(session.contains("internal fun copyShapeBounds(id: Long, out: RectF): Boolean"))
        assertTrue(session.contains("internal fun updateTintOpacityFast(id: Long, tintOpacity: Float, fallbackTintOpacity: Float)"))
        assertTrue(session.contains("internal fun bindSourceDrawOnly("))
        assertTrue(session.contains("entry.prism?.let { PrismPolicy.paddingPx(it, density) }"))

        val legibility = SourceContract.read("host/LumenSurfaceLegibilityController.kt")
        assertTrue(legibility.contains("entry.binding.copyShapeBounds(rect)"))
        assertTrue(legibility.contains("entry.binding.updateTintOpacityFast(opacity, opacity)"))
        assertFalse(legibility.contains("samplingRegions()"))

        val lease = SourceContract.read("host/DrawOnlyBackdropLease.kt")
        assertTrue(lease.after("internal fun replaceBackground(").contains("view.isPaddingRelative"))
        assertTrue(lease.after("internal fun replaceBackground(").contains("view.setPaddingRelative(start, top, end, bottom)"))
    }

    @Test fun prismSupportsContentSourceAndBackendListenerAndSuppressorUsesZeroBitmapRowCompare() {
        val prism = SourceContract.read("host/LumenPrismGlass.kt")
        assertTrue(prism.contains("contentSource: LumenContentSource"))
        assertTrue(prism.contains("public fun setBackendListener(listener: ((LumenSurfaceBackend) -> Unit)?)"))
        assertTrue(prism.contains("owner.bindSourceDrawOnly("))
        val prismInit = prism.after("init {").before("public fun setBackendListener(")
        prismInit.assertOrdered("contentSource.coordinateView !== view", "replaceBackground(view, drawable)")

        val delegate = SourceContract.read("host/LumenActivityDelegate.kt")
        val delegateSurface = delegate.after("public fun surface(").before("public fun cardBackground(")
        assertTrue(delegateSurface.contains("val radiusDp = safeRadiusDp"))
        assertTrue(delegateSurface.contains("LumenControlShadow.wrap(base, radiusDp, density, controlShadow, isDark)"))

        val suppressor = SourceContract.read("liquid/LiquidFeedbackSuppressor.kt")
        assertFalse(suppressor.contains("suppressionUnderlayShader"))
        assertFalse(suppressor.contains("regionBitmap("))
        assertTrue(suppressor.after("fun regionsEqual(").contains("capture.getPixels(bufA, 0, width, left, y, width, rows)"))

        val sampler = SourceContract.read("material/LiveBackdropSampler.kt")
        assertTrue(sampler.after("private val reblur = Runnable {").before("private fun canReblur(")
            .contains("catch (_: RejectedExecutionException)"))
        assertTrue(sampler.after("fun close()").contains("mainHandler.removeCallbacksAndMessages(null)"))
    }
}
