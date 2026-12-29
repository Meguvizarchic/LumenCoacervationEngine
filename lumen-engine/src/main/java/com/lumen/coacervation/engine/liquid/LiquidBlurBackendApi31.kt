// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.liquid

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import androidx.annotation.RequiresApi
import com.lumen.coacervation.engine.glow.FilteredLayerRefresh
import com.lumen.coacervation.engine.model.LiquidRenderBackend
import kotlin.math.roundToInt

/** API 31+ 独立 backdrop 模糊；RenderEffect 只作用于共享背景 RenderNode。 */
@RequiresApi(31)
internal class LiquidBlurBackendApi31(
    blurRadiusPx: Float
) : LiquidBackendDriver {
    private val blurRadiusPx: Float = if (blurRadiusPx.isFinite()) blurRadiusPx else 0.1f
    override val backend = LiquidRenderBackend.BLUR
    override val requiresBackdrop = true

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val backdropToLocal = Matrix()
    private val clipBounds = RectF()
    private val clipPath = Path()
    private var renderNode: RenderNode? = null
    private var blurEffect: RenderEffect? = null
    /** 仅 API 31：与 [blurEffect] 像素等价的另一个滤镜对象（[FilteredLayerRefresh]）。 */
    private var aliasEffect: RenderEffect? = null
    private var aliasActive = false
    private var drawnSinceSwap = false
    private var backdropScaleX = 1f
    private var backdropScaleY = 1f
    private var sampledBlurRadius = Float.NaN
    private var clipLeft = Float.NaN
    private var clipTop = Float.NaN
    private var clipRight = Float.NaN
    private var clipBottom = Float.NaN
    private var clipRadius = Float.NaN

    override fun bindBackdrop(source: LiquidBackdropSource) {
        check(!source.isClosed) { "Cannot bind a closed Liquid backdrop" }
        val node = renderNode ?: RenderNode("Lumen-LiquidBackdrop")
        node.discardDisplayList()
        // setPosition 的返回值是"位置是否变化"，不是"是否成功"：同尺寸重绑（实时取样每次换缓冲）
        // 返回 false。曾经 check 它，第二次绑定就抛异常，BLUR 被永久淘汰，API 31–32 设备
        // 一律退到 TRANSLUCENT（演示包冒烟测试在 API 31 模拟器上发现）。
        node.setPosition(0, 0, source.bitmap.width, source.bitmap.height)
        val recordingCanvas = node.beginRecording(source.bitmap.width, source.bitmap.height)
        try {
            recordingCanvas.drawBitmap(source.bitmap, 0f, 0f, bitmapPaint)
        } finally {
            node.endRecording()
        }
        backdropScaleX = source.fullWidth.toFloat() / source.bitmap.width.toFloat()
        backdropScaleY = source.fullHeight.toFloat() / source.bitmap.height.toFloat()
        val nextBlurRadius = (
            blurRadiusPx / maxOf(backdropScaleX, backdropScaleY)
            ).coerceAtLeast(0.1f)
        if (blurEffect == null || sampledBlurRadius != nextBlurRadius) {
            val effect = RenderEffect.createBlurEffect(
                nextBlurRadius,
                nextBlurRadius,
                Shader.TileMode.CLAMP
            )
            node.setRenderEffect(effect)
            blurEffect = effect
            sampledBlurRadius = nextBlurRadius
            // 整数零偏移是直通：输出与 effect 逐像素相同，只是另一个滤镜对象。
            aliasEffect = if (FilteredLayerRefresh.required()) RenderEffect.createOffsetEffect(0f, 0f, effect) else null
            aliasActive = false
            drawnSinceSwap = false
        } else if (drawnSinceSwap) {
            // API 31 继续合成旧底图的模糊结果，换一个它没缓存过的滤镜；上次切换后还没画过就不必再切。
            val next = if (aliasActive) blurEffect else aliasEffect
            if (next != null) {
                aliasActive = !aliasActive
                drawnSinceSwap = false
                node.setRenderEffect(next)
            }
        }
        renderNode = node
    }

    override fun drawBackdrop(
        canvas: Canvas,
        bounds: Rect,
        radiusPx: Float,
        viewX: Int,
        viewY: Int,
        opticalIntensity: Float,
        stretchDirY: Float,
        contentAlpha: Float,
        motionLite: Boolean,
        localToBackdrop: Matrix?,
        stretchSampling: FloatArray?
    ) {
        val node = checkNotNull(renderNode) { "Liquid blur backdrop is not bound" }
        drawnSinceSwap = true
        // 共享节点恒保持 1f，避免 API 31–32 同帧不同透明度表面互相覆盖 RenderNode.alpha。
        node.alpha = 1f
        val safeAlpha = if (contentAlpha.isFinite()) contentAlpha else 1f
        val alphaInt = (safeAlpha.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        if (alphaInt == 0 || bounds.isEmpty) return
        val safeRadius = if (radiusPx.isFinite()) radiusPx.coerceAtLeast(0f) else 0f
        clipBounds.set(bounds)
        if (clipLeft != clipBounds.left || clipTop != clipBounds.top ||
            clipRight != clipBounds.right || clipBottom != clipBounds.bottom ||
            clipRadius != safeRadius
        ) {
            clipPath.rewind()
            clipPath.addRoundRect(clipBounds, safeRadius, safeRadius, Path.Direction.CW)
            clipLeft = clipBounds.left
            clipTop = clipBounds.top
            clipRight = clipBounds.right
            clipBottom = clipBounds.bottom
            clipRadius = safeRadius
        }
        val saveCount = if (alphaInt < 255) {
            canvas.saveLayerAlpha(clipBounds.left, clipBounds.top, clipBounds.right, clipBounds.bottom, alphaInt)
        } else {
            canvas.save()
        }
        try {
            canvas.clipPath(clipPath)
            if (localToBackdrop != null && localToBackdrop.invert(backdropToLocal)) {
                canvas.concat(backdropToLocal)
            } else {
                canvas.translate(-viewX.toFloat(), -viewY.toFloat())
            }
            canvas.scale(backdropScaleX, backdropScaleY)
            canvas.drawRenderNode(node)
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    override fun close() {
        renderNode?.setRenderEffect(null)
        renderNode?.discardDisplayList()
        renderNode = null
        blurEffect = null
        aliasEffect = null
        sampledBlurRadius = Float.NaN
        clipLeft = Float.NaN
        clipTop = Float.NaN
        clipRight = Float.NaN
        clipBottom = Float.NaN
        clipRadius = Float.NaN
    }
}
