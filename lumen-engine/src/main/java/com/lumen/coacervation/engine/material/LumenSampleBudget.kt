// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.material

/** Main-thread accounting shared across all content sources of a local session. */
internal class LumenSampleBudget(private val limit: Long) {
    var used: Long = 0L
        private set
    fun reserve(bytes: Long): Boolean {
        if (bytes < 0L || bytes > limit - used) return false
        used += bytes
        return true
    }
    fun release(bytes: Long) { used = (used - bytes).coerceAtLeast(0L) }
}
