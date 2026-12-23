// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.geometry

/** A scroll offset moves descendants, never the scroll host itself or a neighbouring page. */
internal object ScrollSurfaceScope {
    inline fun <T : Any> contains(surface: T, scrollHost: T, parentOf: (T) -> T?): Boolean {
        if (surface === scrollHost) return false
        var ancestor = parentOf(surface)
        while (ancestor != null) {
            if (ancestor === scrollHost) return true
            ancestor = parentOf(ancestor)
        }
        return false
    }
}
