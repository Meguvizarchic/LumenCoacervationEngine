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
import com.lumen.coacervation.engine.contract.normalizedWhitespace
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidBackgroundPreviewApiTest {
    @Test fun publicPreviewDecodingUsesEngineBudgetAndExplicitPalette() {
        val store = SourceContract.read("background/LiquidBackgroundStore.kt")
        val preview = store.after("fun decodePreview(").before("internal fun decodeBackdrop(")
        assertTrue(store.normalizedWhitespace().contains("@WorkerThread fun decodePreview("))
        assertTrue(preview.contains("Looper.myLooper() !== Looper.getMainLooper()"))
        assertTrue(preview.contains("viewWidth <= 0 || viewHeight <= 0"))
        assertTrue(preview.contains("resolvePreview(viewWidth, viewHeight)"))
        assertTrue(preview.contains("decodeBackdrop(context, config, target.width, target.height, palette.background"))
        assertTrue(preview.contains("ColorUtils.calculateLuminance(palette.surface)"))
        assertTrue(preview.contains("}.getOrNull()"))
        assertFalse(preview.contains("getSharedPreferences"))
        assertFalse(preview.contains("Executors"))
        assertFalse(preview.contains("resources"))
    }
}
