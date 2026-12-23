// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.widget

import android.view.View
import com.lumen.coacervation.engine.touch.reachablePileRoomPx

/**
 * 触点光晕的"可达堆积空间"（`GlowFrame.pileRoomPx`）：把宿主视图的**实时屏位**与屏幕尺寸喂给
 * [reachablePileRoomPx]。
 *
 * 底栏 `LumenNavigationBar.GlowView`、分段条 `LumenSegmentScrubBar.GlowView` 与
 * `ElasticInteractionController.TouchHighlight` 三处原本逐字重复这一段（同一算法、同一段注释），
 * 现在只有这一份；三处只保留各自不同的入参。
 *
 * 口径（改写时不得改变）：
 * - `getLocationOnScreen` 取**实时**屏位（含当前平移），与"当前系触点"自洽：最大可达越界 =
 *   当前边 → 屏缘的距离。它给的是整数，交给 [reachablePileRoomPx] 的四个 Int 与原先逐字相同。
 * - 视图矩形用**视图自己的** `width`/`height`（GlowView 是宿主条内的整幅子视图），而判越界用的是
 *   调用方给的 `boundsWidth`/`boundsHeight`（底栏/分段条传 bar 的当帧尺寸，控制器传构造期快照）——
 *   两者不可互相替代，签名因此把它们分开。
 *
 * **零分配**：[screenLocation] 由调用方持有（每个表面一个 `IntArray(2)`），本函数每帧不新建任何对象；
 * `resources.displayMetrics`、`width`、`height` 都是字段读取；参数全是基本类型，不装箱。
 *
 * 没有改用引擎里的 `ViewSamplingMatrix.withAncestorMemo`：它给的是**浮点**全局矩阵，而这里要的正是
 * `getLocationOnScreen` 的整数屏位，换过去会改变 `pileRoomPx` 的取值（做不到逐位等价）；而且 memo 只在
 * "一个区间内多条共享祖先链"时才有收益，这三处每帧各自只查一个视图、命中为零，它的 KDoc 还要求区间内
 * 不得有 View 移动——拖动与回弹帧正好相反。
 */
internal fun View.reachablePileRoomFor(
    screenLocation: IntArray,
    touchLocalX: Float,
    touchLocalY: Float,
    boundsWidth: Float,
    boundsHeight: Float
): Float {
    getLocationOnScreen(screenLocation)
    val metrics = resources.displayMetrics
    return reachablePileRoomPx(
        screenLocation[0], screenLocation[1],
        screenLocation[0] + width, screenLocation[1] + height,
        metrics.widthPixels, metrics.heightPixels,
        touchLocalX, touchLocalY, boundsWidth, boundsHeight
    )
}
