// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine

import com.lumen.coacervation.engine.host.LumenSurfaceGeometryOptions
import com.lumen.coacervation.engine.widget.FusionDecorationBounds
import org.junit.Assert.assertEquals
import org.junit.Test

class FusionDecorationBoundsTest {
    @Test fun onlyEnabledStagesExpandAndShadowTailHasEnoughSpace(){
        assertEquals(4f,FusionDecorationBounds.haloDp(LumenSurfaceGeometryOptions()),0f)
        assertEquals(8f,FusionDecorationBounds.haloDp(LumenSurfaceGeometryOptions(fusionEnabled=true)),0f)
        assertEquals(92f,FusionDecorationBounds.haloDp(LumenSurfaceGeometryOptions(fusionEnabled=true,shadowEnabled=true,shadowRadiusDp=24f)),0f)
    }
}
