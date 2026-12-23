// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.host

import androidx.annotation.MainThread

/** A background may defer a morph's first visible frame until its custom pixels or stable fallback exist. */
public interface LumenBackdropReadiness {
    /** Prepare a fully skinned first motion frame; ordinary first-load reveals may remain unchanged. */
    @MainThread public fun prepareForMotion() = Unit
    @get:MainThread public val isReadyForMotion: Boolean
}
