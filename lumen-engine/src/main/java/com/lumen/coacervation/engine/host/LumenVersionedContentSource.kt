// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.host

public enum class LumenSourceAvailability { READY, TEMPORARILY_UNAVAILABLE, PROHIBITED, INDEPENDENT_SURFACE }

/** Optional source contract. Getters are pure main-thread snapshots; identities/dependencies remain stable until epoch changes. */
public interface LumenVersionedContentSource : LumenContentSource {
    /** False for an isolated source sharing its View anchor with unrelated drawing targets. */
    public val observeCoordinateViewInvalidations: Boolean get() = true
    public val sourceEpoch: Long
    public val contentVersion: Long
    public val availability: LumenSourceAvailability
    public val dependencies: List<LumenContentSource> get() = emptyList()
}
