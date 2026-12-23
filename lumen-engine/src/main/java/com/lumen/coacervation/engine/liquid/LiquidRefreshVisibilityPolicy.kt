// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.liquid

/** Only reject definitely off-window surfaces; uncertain geometry fails open. */
internal object LiquidRefreshVisibilityPolicy {
    /** Perspective, rotation and scaling stay conservative. Translation does not change AABB extent. */
    fun isTranslationOnly(matrix: FloatArray): Boolean {
        if (matrix.size < 9) return false
        for (index in 0..8) if (!matrix[index].isFinite()) return false
        return matrix[0] == 1f && matrix[1] == 0f && matrix[3] == 0f && matrix[4] == 1f &&
            matrix[6] == 0f && matrix[7] == 0f && matrix[8] == 1f
    }

    fun intersectsWindow(left: Float, top: Float, right: Float, bottom: Float,
        windowLeft: Float, windowTop: Float, windowRight: Float, windowBottom: Float,
        padding: Float): Boolean {
        if (!left.isFinite() || !top.isFinite() || !right.isFinite() || !bottom.isFinite() ||
            !windowLeft.isFinite() || !windowTop.isFinite() || !windowRight.isFinite() ||
            !windowBottom.isFinite() || !padding.isFinite() || padding < 0f ||
            right <= left || bottom <= top || windowRight <= windowLeft || windowBottom <= windowTop) return true
        return right + padding >= windowLeft && bottom + padding >= windowTop &&
            left - padding <= windowRight && top - padding <= windowBottom
    }
}

/** Changed properties are already scheduled by their owners; this never posts an idle frame. */
internal class LiquidRefreshBatch {
    private var pending = 0
    private var preDrawPassed = false
    val isAfterPreDraw: Boolean get() = preDrawPassed

    /** Phase only: pending content and animation flags still belong to the normal flush. */
    fun beforeDraw() { preDrawPassed = true }
    fun drawn() { preDrawPassed = false }
    /**
     * [captureOnly]：这次内容变化只是实时截图换了一张（2026-09-23）。不读截图的表面
     * （内容节点玻璃栏）不必为它重录；其余内容变化（底图、后端、回弹强度）照常算 [CONTENT]。
     * [transformOnly]：位移只来自表面自己被变换（长按拖动排序、抬起缩放），下面的内容没滑动。
     */
    fun mark(contentChanged: Boolean, captureOnly: Boolean = false, transformOnly: Boolean = false): Boolean {
        val flag = when {
            !contentChanged && transformOnly -> TRANSFORM
            !contentChanged -> POSITION
            captureOnly -> CAPTURE
            else -> CONTENT
        }
        val added = pending and flag == 0
        pending = pending or flag
        return added
    }
    fun take(): Int = pending.also { pending = 0 }
    companion object {
        const val POSITION = 1
        const val CONTENT = 2
        const val CAPTURE = 4
        const val TRANSFORM = 8

        /** 批次里是否有任何内容变化（截图换代也算）。 */
        fun anyContent(flags: Int): Boolean = flags and (CONTENT or CAPTURE) != 0

        /**
         * 批次里只有"表面自己被变换"的位移通知。真实滚动一旦参与，就必须照常抑制。
         */
        fun transformOnly(flags: Int): Boolean =
            flags and TRANSFORM != 0 && flags and (POSITION or CONTENT or CAPTURE) == 0

        /** 某个表面是否要因内容变化重录：不读实时截图的表面只认 [CONTENT]。 */
        fun surfaceContentChanged(flags: Int, captureIndependent: Boolean): Boolean =
            flags and CONTENT != 0 || (!captureIndependent && flags and CAPTURE != 0)
    }
}

/** Off-window surfaces stay registered, and re-entry refreshes even at the original recording origin. */
internal class LiquidSurfaceRefreshState {
    private var skipped = false

    fun shouldRefresh(visible: Boolean, originChanged: Boolean, contentChanged: Boolean): Boolean {
        if (!visible) {
            skipped = true
            return false
        }
        val refresh = skipped || originChanged || contentChanged
        skipped = false
        return refresh
    }
}
