// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.motion.modal

import android.graphics.Outline
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.webkit.WebView
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import androidx.core.view.ScrollingView
import com.lumen.coacervation.engine.interaction.ElasticInteractionController
import com.lumen.coacervation.engine.liquid.LiquidStretchViewport

/** Layout-time clipping for embedded pages. Never walks the hierarchy from draw or touch. */
internal class PanelContentClip {
    private val outline = Outline()

    fun applyToHierarchy(view: View) {
        if (view !is ViewGroup) return
        if (view.tag == ElasticInteractionController.CONTAINER_TAG) {
            readBackgroundOutline(view)
            if (outline.radius > 0f) apply(view, outline.radius)
            return
        }
        for (index in 0 until view.childCount) applyToHierarchy(view.getChildAt(index))
    }

    fun apply(panel: ViewGroup, radiusPx: Float) {
        if (!radiusPx.isFinite() || radiusPx <= 0f) return
        for (index in 0 until panel.childCount) visit(panel, panel.getChildAt(index), null, radiusPx)
    }

    private fun visit(panel: ViewGroup, view: View, surface: View?, radiusPx: Float) {
        if (view is ScrollView || view is HorizontalScrollView || view is ScrollingView ||
            view is WebView || view is LiquidStretchViewport) {
            // A decorated inline page (e.g. a log page around a RecyclerView) owns all four corners.
            // Do not round the inner list again: its header/footer already belong to that page.
            clip(panel, surface ?: view, radiusPx)
            return
        }
        if (view !is ViewGroup) return
        val decorated = surface ?: view.takeIf { it.background != null }
        for (index in 0 until view.childCount) visit(panel, view.getChildAt(index), decorated, radiusPx)
    }

    private fun clip(panel: ViewGroup, view: View, radiusPx: Float) {
        val effectiveRadius = resolveEffectiveRadius(panel, view, radiusPx)
        val provider = view.outlineProvider
        if (provider is EmbeddedOutline) {
            if (provider.followsPanel) {
                if (effectiveRadius <= 0f) {
                    view.clipToOutline = false
                    view.outlineProvider = ViewOutlineProvider.BACKGROUND
                } else if (provider.radiusPx != effectiveRadius) {
                    provider.radiusPx = effectiveRadius
                    view.invalidateOutline()
                }
            }
            return
        }
        // Explicit host outlines/clipping remain authoritative.
        if (view.clipToOutline || provider != null && provider !== ViewOutlineProvider.BACKGROUND) return
        readBackgroundOutline(view)
        val declared = outline.radius
        if (declared <= 0f && effectiveRadius <= 0f) return
        val declaredRadius = declared.takeIf { it > 0f } ?: effectiveRadius
        view.outlineProvider = EmbeddedOutline(declaredRadius, declared <= 0f)
        view.clipToOutline = true
    }

    private fun resolveEffectiveRadius(panel: ViewGroup, view: View, radiusPx: Float): Float {
        if (panel.width <= 0 || panel.height <= 0 || view.width <= 0 || view.height <= 0) {
            // Fallback before layout settles: respect explicit horizontal padding on the panel itself.
            val padInset = minOf(panel.paddingLeft, panel.paddingRight).coerceAtLeast(0).toFloat()
            return if (padInset > 0f) (radiusPx - padInset).coerceAtLeast(0f) else radiusPx
        }
        var offsetX = 0f
        var offsetY = 0f
        var current: View? = view
        var depth = 0
        while (current != null && current !== panel && depth++ < 64) {
            offsetX += current.left
            offsetY += current.top
            current = current.parent as? View
        }
        if (current !== panel) return radiusPx
        return effectiveClipRadius(
            panelWidth = panel.width.toFloat(),
            panelHeight = panel.height.toFloat(),
            childLeft = offsetX,
            childTop = offsetY,
            childRight = offsetX + view.width,
            childBottom = offsetY + view.height,
            panelRadiusPx = radiusPx
        )
    }

    private fun readBackgroundOutline(view: View) {
        outline.setEmpty()
        val background = view.background ?: return
        // View updates background bounds during draw, after this first layout pass.
        // Empty bounds make GradientDrawable.getOutline return an empty outline even with a radius.
        if (background.bounds.isEmpty && view.width > 0 && view.height > 0) {
            background.setBounds(0, 0, view.width, view.height)
        }
        background.getOutline(outline)
    }

    private class EmbeddedOutline(var radiusPx: Float, val followsPanel: Boolean) : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height,
                radiusPx.coerceAtMost(minOf(view.width, view.height).coerceAtLeast(0) * 0.5f))
        }
    }

    internal companion object {
        /**
         * 计算嵌入滚动区域需要叠加的面板圆角半径：
         * - 若子矩形四角全部已落在面板圆角矩形之内（如带水平+上下留白的弹窗卡片），无需任何额外圆角裁剪（返回 0f），
         *   避免截断边缘行并触发 `ElasticOverflowPortal/roundedFraction` 冻结拖动；
         * - 若子矩形贴近面板圆角区域，则按水平内缩扣减为同心圆角 `max(0, R - min(insetLeft, insetRight))`；
         * - 贴边无内缩（全幅内嵌页）保持完整 `panelRadiusPx`。
         */
        fun effectiveClipRadius(
            panelWidth: Float,
            panelHeight: Float,
            childLeft: Float,
            childTop: Float,
            childRight: Float,
            childBottom: Float,
            panelRadiusPx: Float
        ): Float {
            if (!panelRadiusPx.isFinite() || panelRadiusPx <= 0f || panelWidth <= 0f || panelHeight <= 0f) return 0f
            val r = panelRadiusPx.coerceAtMost(minOf(panelWidth, panelHeight) * 0.5f)
            val insetLeft = childLeft.coerceAtLeast(0f)
            val insetTop = childTop.coerceAtLeast(0f)
            val insetRight = (panelWidth - childRight).coerceAtLeast(0f)
            val insetBottom = (panelHeight - childBottom).coerceAtLeast(0f)
            if (clearsCorner(insetLeft, insetTop, r) &&
                clearsCorner(insetRight, insetTop, r) &&
                clearsCorner(insetLeft, insetBottom, r) &&
                clearsCorner(insetRight, insetBottom, r)
            ) {
                return 0f
            }
            val horizontalInset = minOf(insetLeft, insetRight)
            return (panelRadiusPx - horizontalInset).coerceAtLeast(0f)
        }

        private fun clearsCorner(dxInset: Float, dyInset: Float, radius: Float): Boolean {
            if (dxInset >= radius || dyInset >= radius) return true
            val dx = radius - dxInset
            val dy = radius - dyInset
            return dx * dx + dy * dy <= radius * radius + 0.5f
        }
    }
}
