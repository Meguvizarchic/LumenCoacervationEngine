// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.motion

import android.animation.ValueAnimator
import android.view.View
import android.view.ViewPropertyAnimator

/** Android animator entry points for host-owned business callbacks and existing timing profiles. */
public object LumenAnimator {
    @JvmStatic public fun ofFloat(vararg values: Float): ValueAnimator = ValueAnimator.ofFloat(*values)
    @JvmStatic public fun ofInt(vararg values: Int): ValueAnimator = ValueAnimator.ofInt(*values)
    @JvmStatic public fun property(view: View): ViewPropertyAnimator = view.animate()
}
