// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.compose

import android.animation.ValueAnimator
import androidx.annotation.RequiresApi

/** API 33+ 隔离类：直接读取进程内缓存的动画时长倍率，消除逐帧 `Settings.Global` Binder IPC。 */
@RequiresApi(33)
internal object ComposeAnimatorScaleApi33 {
    fun current(): Float = ValueAnimator.getDurationScale()
}
