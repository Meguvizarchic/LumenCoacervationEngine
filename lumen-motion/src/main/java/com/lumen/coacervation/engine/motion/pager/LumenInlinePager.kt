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

@MainThread
public class LumenInlinePager @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LumenPagePager(context, attrs) {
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
