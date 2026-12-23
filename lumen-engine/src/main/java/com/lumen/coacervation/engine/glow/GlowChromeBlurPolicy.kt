// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.glow

import kotlin.math.sqrt

/** 按物理像素预滤波，先抑制细线相位混叠，再做大半径降采样模糊。 */
internal object GlowChromeBlurPolicy {
    fun prefilterRadius(radiusPx: Float): Float = if (radiusPx >= 8f) 3f else 0f

    /** Android Blur.convertRadiusToSigma；两级高斯方差相加，维持原来的总模糊宽度。 */
    fun mainRadius(radiusPx: Float): Float {
        val pre = prefilterRadius(radiusPx)
        if (pre == 0f) return radiusPx
        val sigma = radiusPx * RADIUS_TO_SIGMA + 0.5f
        val preSigma = pre * RADIUS_TO_SIGMA + 0.5f
        return (sqrt(sigma * sigma - preSigma * preSigma) - 0.5f) / RADIUS_TO_SIGMA
    }

    fun sigma(radiusPx: Float): Float = if (radiusPx > 0f) radiusPx * RADIUS_TO_SIGMA + 0.5f else 0f

    fun radiusForSigma(sigma: Float): Float = if (sigma > 0.5f) (sigma - 0.5f) / RADIUS_TO_SIGMA else 0f

    /**
     * A material-opacity level of a [fullRadiusPx] blur, as (prefilter on, main radius). Total effective Gaussian
     * sigma scales cleanly by [scale] across [PREFILTER_FLOOR_PX] so dropping the 3px prefilter introduces no
     * abrupt blur jump, while half-octave levels still reuse only a few Skia kernel widths.
     * Returns a main radius of 0 when the level is too small to see.
     */
    fun level(fullRadiusPx: Float, scale: Float, out: FloatArray) {
        val clamped = scale.coerceIn(0f, 1f)
        val pre = prefilterRadius(fullRadiusPx)
        val full = pre > 0f
        if (full && clamped >= 1f) {
            val radius = mainRadius(fullRadiusPx)
            out[0] = 1f
            out[1] = if (radius < MIN_VISIBLE_PX) 0f else radius
            return
        }
        val targetSigma = sigma(fullRadiusPx) * clamped
        if (full) {
            val preSigma = sigma(pre)
            if (targetSigma > preSigma) {
                val mainRadius = radiusForSigma(sqrt(targetSigma * targetSigma - preSigma * preSigma))
                if (mainRadius >= PREFILTER_FLOOR_PX) {
                    out[0] = 1f
                    out[1] = mainRadius
                    return
                }
            }
        }
        val singleRadius = radiusForSigma(targetSigma)
        out[0] = 0f
        out[1] = if (singleRadius < MIN_VISIBLE_PX) 0f else singleRadius
    }

    private const val RADIUS_TO_SIGMA = 0.57735f
    /** Below this main radius the prefilter would dominate; the level is a single blur. */
    const val PREFILTER_FLOOR_PX = 8f
    /** A third of a pixel: invisible, the level becomes a pass-through. */
    const val MIN_VISIBLE_PX = 0.35f
}
