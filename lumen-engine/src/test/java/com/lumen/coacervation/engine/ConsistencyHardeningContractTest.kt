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

/**
 * Guards for cross-component visual/opacity/highlight consistency and hot-path allocation fixes
 * across Fluent, Prism, Mica, LiquidChoice, ActivityDelegate shadow syncing, and legibility probes.
 */
class ConsistencyHardeningContractTest {

    @Test fun compositeAndChoiceDrawablesExposeMaterialOpacityAndOutlines() {
        val choice = SourceContract.read("liquid/LiquidChoiceDrawable.kt")
        assertTrue(choice.contains(") : Drawable(), LumenMaterialOpacityTarget {"))
        assertTrue(choice.contains("override fun getOutline(outline: Outline)"))
        assertTrue(choice.contains("override fun effectiveMaterialOpacity(): Float = material.effective"))

        val fluent = SourceContract.read("fluent/FluentControlDrawable.kt")
        assertTrue(fluent.contains("Drawable(), MaterialOpacityDrawable"))
        assertTrue(fluent.contains("override fun effectiveMaterialOpacity(): Float = material.effective"))
        assertTrue(fluent.contains("if (material.radiusBackdrop > material.backdrop) material.radiusBackdrop = material.backdrop"))

        val prism = SourceContract.read("prism/PrismGlassDrawable.kt")
        assertTrue(prism.contains("Drawable(), MaterialOpacityDrawable"))
        assertTrue(prism.contains("override fun effectiveMaterialOpacity(): Float = material.effective"))

        val mica = SourceContract.read("fluent/MicaBackdropDrawable.kt")
        assertTrue(mica.contains("Drawable(), MaterialOpacityDrawable"))
        assertTrue(mica.contains("override fun effectiveMaterialOpacity(): Float = materialFrame.effective"))

        val micaHost = SourceContract.read("host/LumenMicaBackdrop.kt")
        val micaUpdate = micaHost.after("public fun update(value: LumenMicaOptions)").before("public fun updatePalette")
        assertTrue(micaUpdate.contains("drawable.configure(value, palette, image)"))
        assertTrue(mica.contains("reduceTransparency = value.reduceTransparency || value.highContrast"))
    }

    @Test fun delegateSyncsRoleMaterialOpacityToWrappedControlShadowsWithoutChangingConstructorOrder() {
        val delegate = SourceContract.read("host/LumenActivityDelegate.kt")
        val ctor = delegate.after("public class LumenActivityDelegate @JvmOverloads constructor(").before(") {")
        ctor.assertOrdered("controlShadowProvider", "effectTuningProvider")
        val surface = delegate.after("public fun surface(color: Int, radiusDp: Float, role: SurfaceRole): Drawable {")
            .before("public fun cardBackground")
        assertTrue(surface.contains("if (wrapped is ControlShadowDrawable)"))
        assertTrue(surface.contains("wrapped.setRoleMaterialOpacity(roleOpacity)"))
        val sync = delegate.after("private fun syncShadowMaterialOpacity(").before("/** 最近一次为 [role]")
        assertTrue(sync.contains("shadow.setRoleMaterialOpacity(value)"))
    }

    @Test fun fluentAvoidsDoubleFallbackAndBothCompositeControlsObservePowerSaveBroadcast() {
        val fluentDrawable = SourceContract.read("fluent/FluentControlDrawable.kt")
        val draw = fluentDrawable.after("override fun draw(canvas: Canvas)").before("private fun drawAcrylic")
        assertTrue(draw.contains("if (willSample)"))
        assertTrue(draw.contains("if (!(willSample && weight == 0f && lastBackend == LumenSurfaceBackend.STATIC))"))

        val lease = SourceContract.read("host/DrawOnlyBackdropLease.kt")
        assertTrue(lease.contains("LumenPowerSaveHub.addListener(appContext, powerListener)"))
        assertTrue(lease.contains("LumenPowerSaveHub.removeListener(powerListener)"))
        assertTrue(lease.contains("if (closed || started || !hasBackdropSource) return"))
        val hub = SourceContract.read("runtime/LumenPowerSaveHub.kt")
        assertTrue(hub.contains("PowerManager.ACTION_POWER_SAVE_MODE_CHANGED"))
        assertTrue(hub.contains("appContext.unregisterReceiver(receiver)"))

        val fluentHost = SourceContract.read("host/LumenFluentControl.kt")
        assertTrue(fluentHost.contains("DrawOnlyBackdropLease(view, session, source, observeWindowFocus = true)"))
        assertTrue(fluentHost.contains("lease.isPowerSaveMode"))

        val prismHost = SourceContract.read("host/LumenPrismGlass.kt")
        assertTrue(prismHost.contains("DrawOnlyBackdropLease(view, session, source, observeWindowFocus = false)"))
        assertTrue(prismHost.contains("lease.isPowerSaveMode"))
        assertFalse(prismHost.contains("OnWindowFocusChangeListener"))
    }

    @Test fun prismHighlightSharesProcessProgramAndUsesDirectionalGradientBelowApi33() {
        val api33 = SourceContract.read("prism/PrismHighlightApi33.kt")
        assertTrue(api33.contains("private object SharedHighlightProgram"))
        assertTrue(api33.contains("SharedHighlightProgram.program as? RuntimeShader"))
        assertFalse(api33.after("private object SharedHighlightProgram").contains("RuntimeShader"))

        val prism = SourceContract.read("prism/PrismGlassDrawable.kt")
        val draw = prism.after("override fun draw(canvas: Canvas) {").before("override fun onBoundsChange(")
        assertTrue(draw.contains("api33.configure("))
        assertTrue(draw.contains("api33.install(highlight)"))
        val bounds = prism.after("override fun onBoundsChange(bounds: Rect)").before("override fun setVisible")
        assertTrue(bounds.contains("LinearGradient("))
    }

    @Test fun legibilityControllersRespectWindowVisibilityAndAvoidPerFrameCollectionAllocations() {
        val controller = SourceContract.read("host/LumenSurfaceLegibilityController.kt")
        assertTrue(controller.contains("WeakHashMap<View, Entry>()"))
        assertTrue(controller.contains("orderedEntries = ArrayList<Entry>"))
        val frame = controller.after("private fun frame()").before("override fun close()")
        assertTrue(frame.contains("source.windowVisibility != View.VISIBLE"))
        assertTrue(frame.contains("mapping.withAncestorMemo"))
        assertFalse(frame.contains(".filter"))
        assertFalse(frame.contains("ArrayList<"))
        assertFalse(frame.contains("RectF("))

        val chrome = SourceContract.read("glow/GlowFloatingChrome.kt")
        val runProbe = chrome.after("private fun runProbe()").before("private fun onSamples(")
        assertTrue(runProbe.contains("!target.hasWindowFocus()"))
        assertFalse(runProbe.contains(".filter"))
        assertFalse(runProbe.contains(".map"))

        val probe = SourceContract.read("glow/GlowContentProbe.kt")
        val probeFn = probe.after("fun probe(").before("private fun measure(")
        assertFalse(probeFn.contains(".subList("))
        assertFalse(probeFn.contains(".toList()"))
        assertFalse(probeFn.contains(".withIndex()"))
        assertFalse(probe.contains(".map {"))
    }
}
