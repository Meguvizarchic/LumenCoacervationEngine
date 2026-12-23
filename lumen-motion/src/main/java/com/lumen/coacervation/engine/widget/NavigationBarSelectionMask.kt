// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.widget

import com.lumen.coacervation.engine.model.LumenPalette
import kotlin.math.roundToInt

/**
 * 底栏选中滑块的对比遮罩（适配标准 §12.4）。
 *
 * 策略保持不变：浅色主题用深色（[LumenPalette.textPrimary]）、深色主题用浅色；
 * [strength] 0..1 无极调节遮罩 alpha，0 = 不显示选中底，1 = 最重。
 * 返回值直接交给 `LumenActivityDelegate.chromeOverlayBackground(color, radius, selected = true)`。
 */
public object NavigationBarSelectionMask {
    @JvmStatic
    public fun color(palette: LumenPalette, strength: Float): Int {
        val alpha = (strength.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        return (palette.textPrimary and 0x00FFFFFF) or (alpha shl 24)
    }
}
