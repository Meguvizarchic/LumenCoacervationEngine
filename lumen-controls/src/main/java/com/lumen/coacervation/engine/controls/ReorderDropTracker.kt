// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.controls

import java.util.ArrayDeque
import java.util.IdentityHashMap

/** A recovery may finish while another holder is already being dragged. */
internal class ReorderDropTracker<T : Any> {
    private val unsettled = IdentityHashMap<T, Boolean>()
    private val completed = ArrayDeque<Int>()

    val isDragging: Boolean get() = unsettled.isNotEmpty()
    val hasCompletedDrops: Boolean get() = completed.isNotEmpty()

    fun begin(holder: T) {
        // Regrabbing the same recovering holder continues its original drop.
        unsettled[holder] = true
    }

    fun finish(holder: T, position: Int): Boolean {
        if (unsettled.remove(holder) == null) return false
        completed.addLast(position)
        return true
    }

    fun poll(): Int? = if (isDragging) null else completed.pollFirst()

    fun clear() {
        unsettled.clear()
        completed.clear()
    }
}
