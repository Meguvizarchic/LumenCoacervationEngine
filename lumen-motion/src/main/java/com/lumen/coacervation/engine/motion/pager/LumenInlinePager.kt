// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.motion.pager

import android.content.Context
import android.util.AttributeSet
import android.view.View
import androidx.annotation.MainThread

/**
 * 页面内联横向分页器（适配标准 §13.6.1）：继承 [LumenPagePager] 的全部手势、连续进度与回调，
 * 并自动托管关联 [PageTextChain] 的挂载与离窗销毁；导航文字波从顶部（`navigationAnchorY = 0f`）展开。
 */
@MainThread
public class LumenInlinePager @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LumenPagePager(context, attrs) {
    /** 随翻页做分层位移的标题视图列表；赋值时会重新绑定内部 [PageTextChain]。 */
    public var headings: List<View> = emptyList()
        set(value) {
            field = value.toList()
            resetTextChain()
        }

    private var textChain: PageTextChain? = null

    override val navigationAnchorY: Float get() = 0f

    override fun onPagePositionChanged() {
        textChain?.onPositionChanged()
    }

    override fun onViewRemoved(child: View) {
        super.onViewRemoved(child)
        textChain?.onPositionChanged()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        resetTextChain()
    }

    override fun onDetachedFromWindow() {
        textChain?.dispose()
        textChain = null
        super.onDetachedFromWindow()
    }

    private fun resetTextChain() {
        textChain?.dispose()
        textChain = if (isAttachedToWindow) PageTextChain(this, headings) else null
        textChain?.onPositionChanged()
    }
}
