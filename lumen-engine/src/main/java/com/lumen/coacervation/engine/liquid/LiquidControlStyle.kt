// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.liquid

/** Small controls use inexpensive translucent optics, never additional capture/shader sessions. */
internal object LiquidControlStyle {
    data class State(val enabled: Boolean, val selected: Boolean, val emphasized: Boolean)

    fun resolve(enabled: Boolean, checked: Boolean, pressed: Boolean, focused: Boolean) =
        State(enabled, checked, enabled && (pressed || focused))

    fun opacity(state: State): Int = if (state.enabled) 255 else 100
    fun fillAlpha(state: State): Int = when {
        state.selected -> 190
        state.emphasized -> 160
        else -> 116
    }
}
