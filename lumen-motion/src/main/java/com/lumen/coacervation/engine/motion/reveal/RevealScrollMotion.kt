// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.motion.reveal

import kotlin.math.roundToInt

/** 归请求所有的滚动帧：取消后绝不再写位置，也不影响更新的请求。 */
public class RevealScrollMotion(
    private val currentPosition: () -> Int,
    private val setPosition: (Int) -> Unit
) {
    private var generation = 0L
    private var active = false
    private var from = 0
    private var to = 0

    fun retarget(destination: Int): Long {
        generation++
        from = currentPosition().coerceAtLeast(0)
        to = destination.coerceAtLeast(0)
        active = true
        return generation
    }

    fun frame(token: Long, fraction: Float): Boolean {
        if (!active || token != generation) return false
        val progress = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 1f
        setPosition((from.toDouble() + (to.toDouble() - from) * progress).roundToInt())
        return true
    }

    fun cancel() {
        generation++
        active = false
    }
}
