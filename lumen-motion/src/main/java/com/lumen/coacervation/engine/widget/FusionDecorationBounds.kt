// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.widget

import com.lumen.coacervation.engine.host.LumenSurfaceGeometryOptions

/** Four AA pixels plus the smooth-min expansion and a Gaussian tail below one alpha code at opacity .8. */
internal object FusionDecorationBounds {
    fun haloDp(options:LumenSurfaceGeometryOptions):Float =
        (if(options.fusionEnabled)options.fusionRadiusDp/4f else 0f)+
            (if(options.shadowEnabled)options.shadowRadiusDp*3.5f else 0f)+4f
}
