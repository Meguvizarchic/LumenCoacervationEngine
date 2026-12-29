// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.widget

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.View
import androidx.core.graphics.ColorUtils
import com.lumen.coacervation.engine.touch.GlowConfig
import com.lumen.coacervation.engine.touch.GlowFrame
import com.lumen.coacervation.engine.touch.GlowState
import com.lumen.coacervation.engine.touch.TouchGlowRenderer

/**
 * 悬浮底栏（[LumenNavigationBar]）与分段档位条（[LumenSegmentScrubBar]）共用的触点高光与焦点环覆盖层。
 *
 * 几何由 [AdaptiveGlowPolicy] 逐帧算出（连续域规则），绘制由 [TouchGlowRenderer] 完成（shader 只在配色
 * 初始化/变更时创建一次，每帧只更新 localMatrix 与 paint.alpha，零对象分配）。速度取渲染位移的差分估计，
 * 保证拖动、回弹、打断三条路径口径一致；`press <= 0f && !state.shape.visible` 静止帧直接早退，不触发屏位
 * 查询与无效重绘。reset 只发生在 press == 0 的不可见边界。
 */
@SuppressLint("ViewConstructor")
internal class TouchGlowOverlayView(
    context: Context,
    private val radiusPx: Float,
    maximumTravelPx: Float,
    private val baseAlpha: Int,
    private val focusTargets: List<View>,
    private val focusInsetPx: Float,
    private val focusCornerPx: Float,
    private val clipBackgroundProvider: (() -> Drawable?)? = null,
    initialColors: NavigationBarColors? = null
) : View(context) {
    private val density = resources.displayMetrics.density
    private val config = GlowConfig.create(
        density = density,
        maxTravelPx = maximumTravelPx,
        travelEpsPx = GlowConfig.TRAVEL_EPS_DP * density,
        velocityRefPxPerSec = GlowConfig.VELOCITY_REF_DP_PER_SEC * density,
        edgeBandPx = GlowConfig.EDGE_BAND_DP * density,
        continuousEdgePile = true
    )
    private val frame = GlowFrame()
    private val state = GlowState()
    private var renderer: TouchGlowRenderer? = null
    private var lastUpdateNanos = 0L
    private var lastOffsetX = 0f
    private var lastOffsetY = 0f
    private val screenLoc = IntArray(2)
    private val focusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }
    private val outline = Outline()
    private val outlineRect = Rect()
    private val clip = Path()
    private var clipWidth = 0
    private var clipHeight = 0
    private var clipCorner = Float.NaN

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        if (initialColors != null) applyColors(initialColors)
    }

    /** 刷新触点高光与键盘焦点环配色；仅构造期、configure 或主题变更时调用。 */
    fun updateColors(newColors: NavigationBarColors) {
        applyColors(newColors)
        invalidate()
    }

    private fun applyColors(colors: NavigationBarColors) {
        renderer = TouchGlowRenderer(colors.highlight, radiusPx)
        focusPaint.color = ColorUtils.setAlphaComponent(colors.selectedText, 160)
    }

    /** 每个 press/rebound 动画帧与每个 MOVE 调用一次；由宿主 applyVisuals 驱动，不新增时钟。 */
    fun updateGesture(
        press: Float,
        offsetX: Float,
        offsetY: Float,
        centerX: Float,
        centerY: Float,
        barWidth: Int,
        barHeight: Int,
        viewShiftX: Float = 0f,
        viewShiftY: Float = 0f
    ) {
        if (press <= 0f && !state.shape.visible) {
            lastUpdateNanos = 0L
            lastOffsetX = offsetX
            lastOffsetY = offsetY
            return
        }
        if (!press.isFinite() || !offsetX.isFinite() || !offsetY.isFinite() ||
            !centerX.isFinite() || !centerY.isFinite() || !viewShiftX.isFinite() || !viewShiftY.isFinite()
        ) return
        val now = System.nanoTime()
        val dt = if (lastUpdateNanos == 0L) GlowState.DEFAULT_DT_SECONDS
        else ((now - lastUpdateNanos).coerceAtLeast(0L)) / 1_000_000_000f
        lastUpdateNanos = now
        frame.press = press
        frame.offsetX = offsetX
        frame.offsetY = offsetY
        if (dt >= GlowState.MIN_DT_SECONDS * 0.25f) {
            val elapsed = dt.coerceAtLeast(GlowState.MIN_DT_SECONDS)
            frame.velocityX = (offsetX - lastOffsetX) / elapsed
            frame.velocityY = (offsetY - lastOffsetY) / elapsed
        }
        lastOffsetX = offsetX
        lastOffsetY = offsetY
        // 触点换算到当前系：glowX/Y 是按下时刻坐标系，bar 自身已平移 viewShift——
        // 与 TouchHighlight 同一修正，避免视图平移被重复计入越界量与 room。
        val touchX = centerX - viewShiftX
        val touchY = centerY - viewShiftY
        frame.centerX = touchX
        frame.centerY = touchY
        frame.boundsWidth = barWidth.toFloat()
        frame.boundsHeight = barHeight.toFloat()
        val corner = resolveCornerRadius(barWidth, barHeight)
        frame.cornerRadius = corner
        cachedCornerWidth = barWidth
        cachedCornerHeight = barHeight
        cachedCornerRadius = corner
        // 可触达空间：贴近屏幕边缘时触点走不满 pileRefPx——剩余空间交给策略层压缩满额行程，
        // 贴屏方向也能堆出完整"集中"。取数口径与 TouchHighlight 共用 [reachablePileRoomFor]。
        frame.pileRoomPx = reachablePileRoomFor(
            screenLoc, touchX, touchY, barWidth.toFloat(), barHeight.toFloat()
        )
        state.update(frame, dt, radiusPx, baseAlpha, config)
        invalidate()
    }

    private var cachedCornerWidth = -1
    private var cachedCornerHeight = -1
    private var cachedCornerRadius = 0f

    /** 只在不可见边界调用（resetInteraction / dispose）。 */
    fun resetGestureState() {
        lastUpdateNanos = 0L
        lastOffsetX = 0f
        lastOffsetY = 0f
        frame.velocityX = 0f
        frame.velocityY = 0f
        cachedCornerWidth = -1
        cachedCornerHeight = -1
        state.reset()
    }

    /** 轨道背景声明的圆角；未提供背景或未声明（空 outline / RADIUS_UNDEFINED）时按胶囊（h/2）。 */
    private fun resolveCornerRadius(boundsWidth: Int, boundsHeight: Int): Float {
        val track = clipBackgroundProvider?.invoke()
        if (track != null) {
            outline.setEmpty()
            track.getOutline(outline)
            if (outline.getRect(outlineRect) && outline.radius.isFinite() && outline.radius >= 0f) {
                return outline.radius.coerceAtMost(minOf(boundsWidth, boundsHeight) * .5f)
            }
        }
        return boundsHeight * .5f
    }

    private fun clipPath(corner: Float): Path {
        if (clipWidth != width || clipHeight != height || clipCorner != corner) {
            clipWidth = width
            clipHeight = height
            clipCorner = corner
            clip.rewind()
            clip.addRoundRect(0f, 0f, width.toFloat(), height.toFloat(), corner, corner, Path.Direction.CW)
        }
        return clip
    }

    override fun onDraw(canvas: Canvas) {
        val glowRenderer = renderer
        if (glowRenderer != null && state.shape.visible && width > 0 && height > 0) {
            if (clipBackgroundProvider != null) {
                // 越界堆积时光晕钉在轨道边缘，轮廓外的半边由这里裁掉。
                val corner = if (cachedCornerWidth == width && cachedCornerHeight == height) cachedCornerRadius
                else resolveCornerRadius(width, height)
                val save = canvas.save()
                try {
                    canvas.clipPath(clipPath(corner))
                    glowRenderer.draw(canvas, state.shape)
                } finally {
                    canvas.restoreToCount(save)
                }
            } else {
                glowRenderer.draw(canvas, state.shape)
            }
        }
        for (i in 0 until focusTargets.size) {
            val target = focusTargets[i]
            if (target.hasFocus()) {
                canvas.drawRoundRect(
                    target.left + focusInsetPx,
                    target.top + focusInsetPx,
                    target.right - focusInsetPx,
                    target.bottom - focusInsetPx,
                    focusCornerPx,
                    focusCornerPx,
                    focusPaint
                )
            }
        }
    }
}
