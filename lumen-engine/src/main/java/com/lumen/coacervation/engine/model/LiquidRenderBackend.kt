// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.model

/** Liquid 皮肤当前实际使用的渲染后端，顺序同时表示逐级降级优先级。 */
internal enum class LiquidRenderBackend {
    REFRACTION,
    BLUR,
    TRANSLUCENT
}
