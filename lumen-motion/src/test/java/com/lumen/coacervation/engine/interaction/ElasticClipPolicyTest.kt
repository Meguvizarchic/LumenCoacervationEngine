// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.interaction

import org.junit.Assert.assertEquals
import org.junit.Test

class ElasticClipPolicyTest {
    @Test fun `window and viewport remain hard boundaries even when also tagged as panels`() {
        assertEquals(ElasticClipAction.STOP, ElasticClipPolicy.action(true, false, false))
        assertEquals(ElasticClipAction.STOP, ElasticClipPolicy.action(false, true, true))
    }
    @Test fun `panel padding can carry motion without opening child or outer clipping`() {
        assertEquals(ElasticClipAction.PANEL_PADDING, ElasticClipPolicy.action(false, false, true))
        assertEquals(ElasticClipAction.RELIEVE, ElasticClipPolicy.action(false, false, false))
    }
}
