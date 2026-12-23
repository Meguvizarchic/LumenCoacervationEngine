// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.widget

import android.annotation.SuppressLint
import android.content.Context
import androidx.core.widget.NestedScrollView

/** Natural content height capped at [maxHeightPx], with typed nested fling dispatch for engine stretch. */
@SuppressLint("ViewConstructor")
public class LumenMaxHeightScrollView(context: Context, private val maxHeightPx: Int) : NestedScrollView(context) {
    init { isFillViewport = false }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (maxHeightPx <= 0) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        } else {
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST))
        }
    }
}
