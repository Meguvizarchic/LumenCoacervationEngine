// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.runtime

import com.lumen.coacervation.engine.model.SkinId

/** 本会话已成功保存高级材质失败的回退，宿主才可收到可能触发 recreate 的通知。 */
internal object LiquidFailureNotificationPolicy {
    fun canNotify(result: SkinStateMutationResult?): Boolean =
        result != null &&
            result.persisted &&
            result.reason == SkinRecoveryReason.LIQUID_VALIDATION_FAILED &&
            result.state.selectedSkin == SkinId.MATERIAL_YOU
}
