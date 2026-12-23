// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.liquid

import com.lumen.coacervation.engine.geometry.SamplingMatrixMath

/** 窗口级位置门控：监听实际屏幕变换，覆盖 IME 平移，不创建静止帧。 */
internal class LiquidWindowPositionState {
    private val recorded = FloatArray(9)
    private var initialized = false

    fun update(current: FloatArray): Boolean {
        if (current.size < 9 || !SamplingMatrixMath.isFinite(current)) return false
        if (initialized && SamplingMatrixMath.equal(recorded, current)) return false
        current.copyInto(recorded, endIndex = 9)
        initialized = true
        return true
    }
}
