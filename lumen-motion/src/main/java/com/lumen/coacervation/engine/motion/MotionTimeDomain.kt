// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.motion

/** Converts nominal animator time to the real time used by sampled and touch velocities. */
internal object MotionTimeDomain {
    fun durationScale(value: Float): Float = if (value.isFinite() && value >= 0f) value else 1f

    fun wallDurationMs(nominalDurationMs: Long, durationScale: Float): Long {
        val nominal = nominalDurationMs.coerceAtLeast(0L)
        val scale = this.durationScale(durationScale)
        if (scale == 1f) return nominal
        // ValueAnimator also multiplies by a Float scale, then truncates to whole milliseconds.
        return (nominal * scale).toLong()
    }
}
