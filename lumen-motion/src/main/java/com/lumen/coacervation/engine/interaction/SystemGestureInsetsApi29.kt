package com.lumen.coacervation.engine.interaction

import android.view.WindowInsets
import androidx.annotation.RequiresApi

/**
 * API 29 `WindowInsets.systemGestureInsets` 隔离层（`ENGINEERING_RULES.md` §2）：
 * 避免在主路径方法字节码中引入高于 minSdk 的 `android.graphics.Insets` 类型引用，消除 ART 软验证开销。
 */
@RequiresApi(29)
internal object SystemGestureInsetsApi29 {
    @Suppress("DEPRECATION")
    fun left(insets: WindowInsets?): Int = insets?.systemGestureInsets?.left ?: 0

    @Suppress("DEPRECATION")
    fun right(insets: WindowInsets?): Int = insets?.systemGestureInsets?.right ?: 0
}
