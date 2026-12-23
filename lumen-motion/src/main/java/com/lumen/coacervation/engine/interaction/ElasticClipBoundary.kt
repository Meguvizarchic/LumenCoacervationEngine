// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.interaction

import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import androidx.core.view.ScrollingView
import com.lumen.coacervation.engine.liquid.LiquidStretchViewport

/** A custom viewport whose clipping and ancestor boundaries elastic motion must retain. */
public interface ElasticClipBoundary

internal enum class ElasticClipAction { RELIEVE, PANEL_PADDING, STOP }

internal object ElasticClipPolicy {
    fun action(windowRoot: Boolean, viewport: Boolean, panel: Boolean): ElasticClipAction = when {
        windowRoot || viewport -> ElasticClipAction.STOP
        panel -> ElasticClipAction.PANEL_PADDING
        else -> ElasticClipAction.RELIEVE
    }

    fun isViewport(view: View): Boolean = view is ScrollView || view is HorizontalScrollView ||
        view is ScrollingView || view is LiquidStretchViewport || view is ElasticClipBoundary
}
