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
import org.junit.Assert.assertTrue
import org.junit.Test

/** PMA110/API 37: extended-range ColorMatrix RGB survived until composition and distorted a linear fade. */
class FrostedSdrToneContractTest {
    @Test fun frostedNodeUsesTheClampedShaderEvenWithRefractionDisabled() {
        val glass = SourceContract.read("host/SurfaceCaptureApi31.kt").after("class Glass(")
        val lens = glass.after("private val lensStrength").before("val renderer =")
        assertTrue(lens.contains("if (sampling.refractionEnabled) sampling.refractionStrength else 0f"))
        assertTrue(lens.contains("Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU"))
        assertTrue(lens.contains("options.material == LumenSurfaceMaterial.FROSTED || lensStrength > 0f"))
        assertTrue(lens.contains("cache.lens(options.material, liquidParameters, density, lensStrength, counters)"))
        assertTrue(glass.contains("FrostedChromeLensApi33.effect(lens, effect, width, height, padding, lensStrength)"))
    }

    @Test fun premultipliedSdrClampPrecedesTheFadeStage() {
        val shader = SourceContract.read("material/FrostedChromeGlassApi31.kt")
        assertTrue(shader.contains("half3(0.0), half3(color.a)"))
        val glass = SourceContract.read("host/SurfaceCaptureApi31.kt").after("val renderer =")
        glass.assertOrdered("FrostedChromeLensApi33.effect", "if (sampling.fadeEnabled)")
    }

    @Test fun directShaderAcceptsTheCurveAndKeepsTheHoldBoundary() {
        val direct = SourceContract.read("host/DirectSurfaceProgramApi33.kt")
        assertTrue(direct.containsIgnoringWhitespace("c.sampling.fadeCurve == LumenSurfaceFadeCurve.LINEAR"))
        assertTrue(direct.contains("uniform float fadeLinear;"))
        assertTrue(direct.containsIgnoringWhitespace("if (q <= fade.y) dissolve = 1.0;"))
        assertTrue(direct.containsIgnoringWhitespace("fadeLinear > 0.5 ? t : t * t * (3.0 - 2.0 * t)"))
    }
}
