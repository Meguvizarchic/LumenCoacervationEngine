// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.liquid

/**
 * 悬浮胶囊清透档的配套参数，两者一起评估，不能只改变模糊而沿用旧的细节估计。
 * 节点合成不透明不等于下方细节不可见；这里的比例用于可读性估计，不是绘制 alpha。
 * 0.6 是当前设计估值，实际文字可读性与 GPU 开销仍须在设备上标定。
 */
internal object LiquidChromeGlassPolicy {
    const val BLUR_RADIUS_DP = 3f
    const val DETAIL_SEE_THROUGH = 0.6f
}
