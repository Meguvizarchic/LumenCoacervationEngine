// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.liquid

/** Invalidation never releases a bitmap lease: PixelCopy must actually finish before another begins. */
internal class LiquidCaptureRequestState {
    class Ticket internal constructor(internal val epoch: Long)
    enum class Completion { CURRENT, STALE, FOREIGN }
    private var epoch = 0L
    private var pending: Ticket? = null

    fun begin(): Ticket? {
        if (pending != null) return null
        return Ticket(epoch).also { pending = it }
    }

    fun invalidate() { epoch++ }

    fun complete(ticket: Ticket): Completion {
        if (pending !== ticket) return Completion.FOREIGN
        pending = null
        return if (ticket.epoch == epoch) Completion.CURRENT else Completion.STALE
    }
}
