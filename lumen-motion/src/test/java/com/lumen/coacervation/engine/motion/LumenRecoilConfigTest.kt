// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.motion

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LumenRecoilConfigTest {

    @After fun restoreDefaults() = LumenRecoilConfig.reset()

    @Test fun freshInitializeIsEnabledWithReferenceStrengthAndTime() {
        LumenRecoilConfig.reset()
        assertTrue(LumenRecoilConfig.enabled)
        assertEquals(1f, LumenRecoilConfig.strength, 0f)
        assertEquals(1f, LumenRecoilConfig.durationScale, 0f)
    }

    @Test fun strengthIsClampedAndNonFiniteFallsBackToTheDefault() {
        LumenRecoilConfig.strength = -1f
        assertEquals(LumenRecoilConfig.MIN_STRENGTH, LumenRecoilConfig.strength, 0f)
        LumenRecoilConfig.strength = 99f
        assertEquals(LumenRecoilConfig.MAX_STRENGTH, LumenRecoilConfig.strength, 0f)
        LumenRecoilConfig.strength = Float.NaN
        assertEquals(1f, LumenRecoilConfig.strength, 0f)
    }

    @Test fun durationIsClampedAndNonFiniteFallsBackToTheDefault() {
        LumenRecoilConfig.durationScale = .01f
        assertEquals(LumenRecoilConfig.MIN_DURATION_SCALE, LumenRecoilConfig.durationScale, 0f)
        LumenRecoilConfig.durationScale = 99f
        assertEquals(LumenRecoilConfig.MAX_DURATION_SCALE, LumenRecoilConfig.durationScale, 0f)
        LumenRecoilConfig.durationScale = Float.POSITIVE_INFINITY
        assertEquals(1f, LumenRecoilConfig.durationScale, 0f)
    }

    @Test fun resetRestoresAllThreeKnobs() {
        LumenRecoilConfig.enabled = false
        LumenRecoilConfig.strength = 1.7f
        LumenRecoilConfig.durationScale = 2.3f
        LumenRecoilConfig.reset()
        assertTrue(LumenRecoilConfig.enabled)
        assertEquals(1f, LumenRecoilConfig.strength, 0f)
        assertEquals(1f, LumenRecoilConfig.durationScale, 0f)
    }
}
