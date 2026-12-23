// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.host

import android.graphics.Canvas
import android.view.View
import androidx.annotation.MainThread
import com.lumen.coacervation.engine.geometry.LocalViewDrawing

/**
 * Existing content in its coordinate View's local space. Recording never reparents or hides Views.
 * A custom source may declare [excludesSurfaces] only if it genuinely omits the injected surfaces.
 */
public interface LumenContentSource {
    public val coordinateView: View
    public val excludesSurfaces: Boolean get() = false
    @MainThread public fun drawContent(canvas: Canvas)
}

internal class ViewContentSource(override val coordinateView: View) : LumenContentSource {
    override fun drawContent(canvas: Canvas) = LocalViewDrawing.draw(coordinateView, canvas)
}
