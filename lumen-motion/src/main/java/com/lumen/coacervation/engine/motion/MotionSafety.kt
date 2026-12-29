// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.motion

import android.graphics.Canvas
import android.view.View

/** Clamps [value] into `[0f, 1f]`, mapping NaN and infinities to [fallback]. */
internal fun clamp01Finite(value: Float, fallback: Float = 0f): Float =
    if (value.isFinite()) value.coerceIn(0f, 1f) else fallback

/** Clamps [value] into `[min, max]`, mapping non-finite inputs to [fallback]. */
internal fun clampFinite(value: Float, min: Float, max: Float, fallback: Float = min): Float =
    if (value.isFinite()) value.coerceIn(min, max) else fallback

/** Rethrows fatal JVM/ART errors so local fault isolation never swallows OOM or VM failures. */
@Suppress("DEPRECATION")
internal fun rethrowIfFatalMotionError(throwable: Throwable) {
    if (throwable is VirtualMachineError || throwable is ThreadDeath || throwable is LinkageError) {
        throw throwable
    }
}

/**
 * Draws [view] in its own local coordinate space (matching `View.updateDisplayListIfDirty`
 * scroll translation) without allocating on per-frame paths (ENGINEERING_RULES §12).
 */
internal object LocalViewDrawing {
    fun draw(view: View, canvas: Canvas) {
        val x = view.scrollX
        val y = view.scrollY
        if (x == 0 && y == 0) {
            view.draw(canvas)
            return
        }
        val saved = canvas.save()
        try {
            canvas.translate(-x.toFloat(), -y.toFloat())
            view.draw(canvas)
        } finally {
            canvas.restoreToCount(saved)
        }
    }
}
