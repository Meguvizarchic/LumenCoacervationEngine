// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.model

/**
 * 与具体皮肤无关的表面语义。
 *
 * 业务代码只能声明“它是什么”，不能直接选择 Liquid 或 Material renderer。
 */
public enum class SurfaceRole {
    WINDOW,
    CARD,
    MODAL,
    TOP_BAR,
    CHIP,
    FILLED_BUTTON,
    TEXT_BUTTON,
    SELECTED_ITEM,
    FLOATING,
    MOTION_SURFACE
}
