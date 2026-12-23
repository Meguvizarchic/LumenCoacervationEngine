// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.material

/**
 * 位移通知只记录一次待刷新；pre-draw 之后才发生的变换必须立即补刷，不能等下一帧。
 * draw 只复位阶段标记，不修改 View，也不安排空闲轮询。
 */
internal class FrostedRefreshBatch {
    private var pending = false
    private var preDrawPassed = false

    /** true 表示本帧的 pre-draw 已经过了，调用方必须立刻刷新。 */
    fun request(): Boolean {
        if (preDrawPassed) return true
        pending = true
        return false
    }

    fun beforeDraw(): Boolean {
        preDrawPassed = true
        val refresh = pending
        pending = false
        return refresh
    }

    fun drawn() { preDrawPassed = false }

    fun clear() {
        pending = false
        preDrawPassed = false
    }
}
