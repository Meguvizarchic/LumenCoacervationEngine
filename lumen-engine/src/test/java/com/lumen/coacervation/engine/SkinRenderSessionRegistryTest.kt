// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine

import com.lumen.coacervation.engine.runtime.SkinPreferenceState
import com.lumen.coacervation.engine.runtime.SkinRenderSessionRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkinRenderSessionRegistryTest {

    private val pending = SkinPreferenceState.pendingLiquid(
        rendererVersion = 7,
        activationAttemptId = "activation-a"
    )

    @Test
    fun `main and secondary activity owners remain active together`() {
        val registry = SkinRenderSessionRegistry()
        val oldActivity = requireNotNull(registry.claim(pending, "owner-old"))
        val newActivity = requireNotNull(registry.claim(pending, "owner-new"))

        assertTrue(registry.isActiveFor(oldActivity, pending))
        assertTrue(registry.isActiveFor(newActivity, pending))
    }

    @Test
    fun `one activity close does not release another activity owner`() {
        val registry = SkinRenderSessionRegistry()
        val oldActivity = requireNotNull(registry.claim(pending, "owner-old"))
        val newActivity = requireNotNull(registry.claim(pending, "owner-new"))

        assertTrue(registry.release(oldActivity))
        assertFalse(registry.isActiveFor(oldActivity, pending))
        assertTrue(registry.isActiveFor(newActivity, pending))
    }

    @Test
    fun `closed current owner makes its late failure stale`() {
        val registry = SkinRenderSessionRegistry()
        val owner = requireNotNull(registry.claim(pending, "owner-current"))

        assertTrue(registry.release(owner))
        assertFalse(registry.isActiveFor(owner, pending))
    }

    @Test
    fun `skin selection invalidates every concurrent activity owner`() {
        val registry = SkinRenderSessionRegistry()
        val main = requireNotNull(registry.claim(pending, "owner-main"))
        val secondary = requireNotNull(registry.claim(pending, "owner-secondary"))

        registry.invalidate()

        assertFalse(registry.isActiveFor(main, pending))
        assertFalse(registry.isActiveFor(secondary, pending))
    }

    @Test
    fun `material state never grants liquid renderer ownership`() {
        val registry = SkinRenderSessionRegistry()

        assertNull(
            registry.claim(
                SkinPreferenceState.MATERIAL_DEFAULT,
                "owner-material"
            )
        )
    }
}
