// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.sample

import android.os.Build
import androidx.annotation.RequiresApi
import org.junit.rules.ExternalResource

/** ATD disables final buffers by default. Scope hardware output to each test and restore it on failure. */
class HardwareOutputRule:ExternalResource() {
    private var previous=true
    override fun before(){if(Build.VERSION.SDK_INT>=33){previous=HardwareOutputApi33.enabled();HardwareOutputApi33.set(true)}}
    override fun after(){if(Build.VERSION.SDK_INT>=33)HardwareOutputApi33.set(previous)}
}
@RequiresApi(33)
private object HardwareOutputApi33 {
    fun enabled()=android.graphics.HardwareRenderer.isDrawingEnabled()
    fun set(enabled:Boolean)=android.graphics.HardwareRenderer.setDrawingEnabled(enabled)
}
