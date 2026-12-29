// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.controls

import android.view.View

/**
 * 拾起/放下时的外观接管。
 *
 * 默认（不传）时 [LumenReorderCallback] 自己做"放大 + 降低透明度 + 松手回位"；
 * 传了就完全交给实现方——例如引擎的 `ReorderDepthMotion` 会把这一对动作扩展成
 * "升向观察者 / 落回地面并压一下再弹回"的深度动效。
 *
 * 实现方要保证：拾起后行的位移（跟手拖动）仍归 `ItemTouchHelper`，这里只碰缩放与透明度。
 */
public interface ReorderMotion {
    /**
     * 行被拾起。[targetScale] 已按行尺寸封顶（见 `LumenReorderCallback.liftScale`）。
     */
    public fun onLift(view: View, targetScale: Float)

    /** 行松手落位。调用后行应回到缩放 1、透明度 1。 */
    public fun onDrop(view: View)

    /** 收尾缩放/落地动画相对默认 [LumenReorderCallback.DROP_RESTORE_MS] 的时长倍率；默认 1。 */
    public fun durationScale(): Float = 1f

    /** 拖拽被中断或回调销毁时立即终止外观接管并复原。 */
    public fun onCancel(view: View) {
        onDrop(view)
    }
}
