// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine

import com.lumen.coacervation.engine.model.SkinId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SkinIdTest {

    @Test
    fun `storage values are stable protocol identifiers`() {
        assertEquals("material_you", SkinId.MATERIAL_YOU.storageValue)
        assertEquals("liquid_v1", SkinId.LIQUID.storageValue)
        assertEquals(
            SkinId.entries.size,
            SkinId.entries.map(SkinId::storageValue).distinct().size
        )
    }

    @Test
    fun `storage value parsing is exact and rejects unknown aliases`() {
        SkinId.entries.forEach { skin ->
            assertEquals(skin, SkinId.fromStorageValue(skin.storageValue))
        }
        listOf(null, "", "MATERIAL_YOU", "liquid", "LIQUID_V1").forEach { raw ->
            assertNull("raw=$raw", SkinId.fromStorageValue(raw))
        }
    }
}
