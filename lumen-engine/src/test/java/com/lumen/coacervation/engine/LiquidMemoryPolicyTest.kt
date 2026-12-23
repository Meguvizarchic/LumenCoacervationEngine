// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine

import com.lumen.coacervation.engine.liquid.LiquidMemoryPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidMemoryPolicyTest {

    @Test
    fun `running critical releases graphics`() {
        assertTrue(LiquidMemoryPolicy.shouldReleaseGraphics(15))
    }

    @Test
    fun `ui hidden does not permanently downgrade renderer`() {
        listOf(5, 10, 14, 16, 20, 40, 60, 79).forEach { level ->
            assertFalse(LiquidMemoryPolicy.shouldReleaseGraphics(level))
        }
    }

    @Test
    fun `complete pressure releases graphics`() {
        assertTrue(LiquidMemoryPolicy.shouldReleaseGraphics(80))
        assertTrue(LiquidMemoryPolicy.shouldReleaseGraphics(81))
        assertTrue(LiquidMemoryPolicy.shouldReleaseGraphics(100))
    }
}
