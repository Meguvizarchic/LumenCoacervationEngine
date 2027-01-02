// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.host

import android.graphics.Canvas
import android.graphics.Rect

/**
 * Non-versioned handle implemented by [RenderTargetBackdropApi37] so API 27 entry storage
 * never carries a direct field reference to an API 37.2 platform wrapper class.
 */
internal interface RenderTargetBackdropHandle : AutoCloseable {
    fun draw(canvas: Canvas, bounds: Rect, radiusPx: Float): Boolean
}
