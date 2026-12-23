// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.widget

import android.view.View
import android.view.ViewParent

/** 祖先链遍历上限：与 `ElasticInteractionController.hitTarget` 的深度上限同口径，异常树结构不会死循环。 */
private const val ANCESTOR_INTERCEPT_MAX_DEPTH = 64

/**
 * 沿**整条**祖先链逐层请求（[disallow] = true）或放行（false）"禁止祖先拦截"。
 *
 * `ViewGroup.requestDisallowInterceptTouchEvent` 在本层已经是目标状态时直接 return
 * （源码注释："assume our ancestors are too"），所以**只向直接父节点请求一次不等于整条链都立起来**：
 * 手势途中任何一层被第三方放行（宿主容器复位、全局弹性控制器提前收尾、同级分页器的 `clearGesture`），
 * 更上层的滚动容器就仍然能在下一个事件抢走整段手势——补请求会在"仍是 true"的那一层早退，根本到不了上面。
 * 逐层直接调用才能把被放行的那几层重新立起来；代价是每个 MOVE 一次 O(深度) 的布尔写入（上层已达标则立即早退）。
 *
 * 放行同样必须逐层：某一层已是 false 时向上传播会早退，更上层会一直卡在 true。
 * 残留是**有界**的——每个 ViewGroup 在自己的 ACTION_DOWN 里都会 `resetTouchState()` 清掉
 * `FLAG_DISALLOW_INTERCEPT`，所以下一次手势开始时框架会把整条链复位；但同一次手势内、以及紧接着的
 * 收尾事件里，卡在 true 的高层祖先仍然挡着，控件不能把正确性寄托在框架的兜底上。
 *
 * 收尾前那次"立起来"只覆盖**同一事件内的同步放行**：onScrubStart / onScrub / onVisualMovement 这类回调
 * 就发生在调用它的那个方法里，回调返回后立刻重立，中间不会插入任何一次事件分发。宿主若是在 `post`、
 * 动画帧回调或别的线程里放行，本控件看不到，宿主必须自己保证不破坏这条链（或在自己的回调里重新立起来）。
 *
 * 只有自管整段手势的控件（[LumenSegmentScrubBar] / [LumenNavigationBar]）才调用它；
 * 协作模式下 `ElasticInteractionController` 不再替控件在**手势进行中**放行，这条链由控件自己负责立起来、自己负责放行。
 */
internal fun View.requestAncestorsDisallowIntercept(disallow: Boolean) {
    var node: ViewParent? = parent
    var depth = 0
    while (node != null && depth < ANCESTOR_INTERCEPT_MAX_DEPTH) {
        node.requestDisallowInterceptTouchEvent(disallow)
        node = node.parent
        depth++
    }
}
