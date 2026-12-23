// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.liquid

/** Vertical gradients do not depend on horizontal bounds. Mutable key avoids animation-time allocation. */
internal class LiquidControlGradientCache {
    private var initialized = false
    private var top = 0f
    private var bottom = 0f
    private var startColor = 0
    private var endColor = 0

    fun update(top: Float, bottom: Float, startColor: Int, endColor: Int): Boolean {
        if (initialized && this.top == top && this.bottom == bottom &&
            this.startColor == startColor && this.endColor == endColor) return false
        initialized = true
        this.top = top
        this.bottom = bottom
        this.startColor = startColor
        this.endColor = endColor
        return true
    }
}
