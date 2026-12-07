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
