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
import com.lumen.coacervation.engine.contract.before
import com.lumen.coacervation.engine.host.LumenActivityDelegate
import com.lumen.coacervation.engine.host.LumenFluentControl
import com.lumen.coacervation.engine.model.LumenPalette
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 3 无状态静态工厂护栏：`LumenActivityDelegate` 与 `LumenFluentControl` 的无 View / 无 Activity
 * 纯工厂必须保持零会话、零窗口监听、零噪声纹理泄漏与 draw 路径零分配。
 */
class StaticSurfaceFactoriesContractTest {
    private val lightPalette = LumenPalette.neutral(false)

    @Test fun staticFactoriesRejectInvalidDensity() {
        for (bad in floatArrayOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) {
                LumenActivityDelegate.staticSurfaceBackground(lightPalette, bad)
            }
            assertThrows(IllegalArgumentException::class.java) {
                LumenActivityDelegate.staticSelectionBackgrounds(lightPalette, bad, 14f, true)
            }
            assertThrows(IllegalArgumentException::class.java) {
                LumenFluentControl.staticStrokeDrawable(lightPalette, bad)
            }
            assertThrows(IllegalArgumentException::class.java) {
                LumenFluentControl.staticBackgroundDrawable(lightPalette, bad)
            }
        }
    }

    @Test fun delegateStaticFactoriesAvoidActivitySessionAndDummyViews() {
        val delegate = SourceContract.read("host/LumenActivityDelegate.kt")
        val instanceSelection = delegate.after("public fun selectionDrawables(").before("/** 小语义标签")
        assertTrue(instanceSelection.contains("if (!isPrepared) return null"))
        assertTrue(instanceSelection.contains("SelectionDrawables("))
        assertFalse(instanceSelection.contains("View("))

        val companion = delegate.after("public companion object {")
        assertTrue(companion.contains("public fun staticSurfaceBackground("))
        assertTrue(companion.contains("public fun staticSelectionBackgrounds("))
        assertTrue(companion.contains("ModernMaterialDrawables.fallback("))
        assertTrue(companion.contains("LumenControlShadow.wrap("))
        assertTrue(companion.contains("LumenControlOutline.create(density, palette.primary, safeRadiusDp, selected)"))
        for (forbidden in listOf(": Activity", "activity.", "View(", "ActivitySkinSession", "LumenSurfaceSession", "Handler(")) {
            assertFalse("Static delegate factories must not touch $forbidden", companion.contains(forbidden))
        }
    }

    @Test fun fluentStaticFactoriesAvoidViewLeaseNoiseAndDrawAllocations() {
        val fluent = SourceContract.read("host/LumenFluentControl.kt")
        val companion = fluent.after("public companion object {").before("private class StaticFluentStrokeDrawable")
        assertTrue(companion.contains("public fun staticStrokeDrawable("))
        assertTrue(companion.contains("public fun staticBackgroundDrawable("))
        assertTrue(companion.contains("acrylic = options.acrylic.copy(enabled = false, exactBlend = false)"))
        assertTrue(companion.contains("elevation = options.elevation.copy(shadowEnabled = false)"))
        assertTrue(companion.contains("setPolicy(LumenAcrylicFallbackReason.DISABLED)"))
        for (forbidden in listOf("DrawOnlyBackdropLease", "LumenPowerSaveHub", "FluentNoiseTexture", "View(", "addOnAttachStateChangeListener")) {
            assertFalse("Static fluent factories must not touch $forbidden", companion.contains(forbidden))
        }

        val strokeDrawable = fluent.after("private class StaticFluentStrokeDrawable")
        val draw = strokeDrawable.after("override fun draw(canvas: Canvas)").before("override fun getOutline")
        for (forbidden in listOf("Paint(", "LinearGradient(", "Path()", "RectF(", "Matrix(", "listOf(", "arrayOf(")) {
            assertFalse("StaticFluentStrokeDrawable.draw allocates $forbidden", draw.contains(forbidden))
        }
        assertTrue(draw.contains("val baseAlpha = stroke.body ushr 24"))
        assertTrue(strokeDrawable.after("override fun getOutline").contains("outline.setEmpty()"))
    }
}
