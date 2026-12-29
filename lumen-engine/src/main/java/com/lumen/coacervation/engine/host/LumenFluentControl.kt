// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.host

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Looper
import android.view.View
import androidx.annotation.MainThread
import com.lumen.coacervation.engine.fluent.FluentAcrylicPolicy
import com.lumen.coacervation.engine.fluent.FluentControlDrawable
import com.lumen.coacervation.engine.fluent.FluentElevationPolicy
import com.lumen.coacervation.engine.fluent.luminance
import com.lumen.coacervation.engine.model.LumenPalette
import com.lumen.coacervation.engine.model.SurfaceRole
import com.lumen.coacervation.engine.runtime.MaterialOpacityPolicy
import kotlin.math.max

/**
 * Fluent acrylic and elevation for one View: installs a background, drives the platform elevation shadow,
 * and restores whatever it still owns on [close]. Text, children, clicks and accessibility stay host-owned.
 *
 * The blurred backdrop comes from a host-owned [LumenSurfaceSession] sampling [source], which must not contain
 * [view] (the same rule as [LumenSurfaceSession.bind]). Without a session, the control shows Fluent's solid
 * fallback colour, exactly as WinUI does wherever acrylic is unavailable.
 *
 * 只需要无采样静态立体描边或静态背景时，请直接使用伴生工厂 [staticStrokeDrawable] / [staticBackgroundDrawable]，
 * 无需构造临时 [View] 或托管 [close] 生命周期。
 */
@MainThread
public class LumenFluentControl @JvmOverloads constructor(
    view: View,
    palette: LumenPalette,
    options: LumenFluentControlOptions = LumenFluentControlOptions(),
    session: LumenSurfaceSession? = null,
    source: View? = null
) : AutoCloseable, LumenMaterialOpacityTarget {
    private val lease = DrawOnlyBackdropLease(view, session, source, observeWindowFocus = true) { refreshPolicy() }
    private val binding: LumenSurfaceBinding? get() = lease.binding
    private val density = view.resources.displayMetrics.density
    private var palette = palette
    private var options = options
    private var pressed = false
    private var materialOpacity = 1f
    private var legibility = LumenMaterialLegibility.AUTO
    private var closed = false
    public val isClosed: Boolean get() = closed

    private val original: Drawable? = view.background
    private val originalElevation = view.elevation
    private var ownedElevation = Float.NaN
    private var originalSpotShadow = 0
    private var originalAmbientShadow = 0
    private var ownedShadowColor: Int? = null

    private val drawable: FluentControlDrawable = FluentControlDrawable(density, object : FluentControlDrawable.Host {
        override val backdrop: LumenSurfaceBinding? get() = binding
        override val keyboardFocusVisible: Boolean get() = lease.hostView?.isInTouchMode == false
        override fun onInteractionChanged(pressed: Boolean) {
            this@LumenFluentControl.pressed = pressed
            applyElevation()
        }
        override fun onMaterialChanged(changed: Int) {
            if (closed) return
            lease.markMaterialUsed()
            materialOpacity = drawable.materialOpacity()
            legibility = drawable.materialLegibility
            if (changed and FluentControlDrawable.ELEVATION_CHANGED != 0) applyElevation()
            if (changed and FluentControlDrawable.OUTLINE_CHANGED != 0) lease.hostView?.invalidateOutline()
        }
    })

    init {
        checkMain()
        require(source !== view) { "The acrylic source must not be the control itself" }
        drawable.configure(options, palette)
        replaceBackground(view, drawable)
        lease.start(view)
        applyShadowColor()
        applyElevation()
        refreshPolicy()
    }

    /** 更新亚克力与层级配置（模糊半径、圆角、阴影、回退策略等）；关闭后为空操作。 */
    public fun update(value: LumenFluentControlOptions) {
        if (closed) return
        checkMain()
        if (value == options && !lease.isBindRejected) return
        val samplingChanged = value.acrylic.blurRadiusDp != options.acrylic.blurRadiusDp ||
            cornerDp(value) != cornerDp(options)
        options = value
        lease.clearRejection()
        if (samplingChanged) binding?.update(surfaceOptions())
        drawable.configure(value, palette)
        resolveMaterial()
        applyShadowColor()
        applyElevation()
        refreshPolicy()
    }

    override fun setMaterialOpacity(value: Float) { setMaterialOpacity(value, legibility) }

    /** As [setMaterialOpacity]; [legibility] declares whether the control carries text (default: it does). */
    public fun setMaterialOpacity(value: Float, legibility: LumenMaterialLegibility) {
        if (closed) return
        checkMain()
        lease.markMaterialUsed()
        val next = MaterialOpacityPolicy.sanitize(value, materialOpacity)
        if (next == materialOpacity && legibility == this.legibility) return
        materialOpacity = next
        this.legibility = legibility
        val changed = resolveMaterial()
        if (changed and FluentControlDrawable.ELEVATION_CHANGED != 0) applyElevation()
        // The outline alpha follows the backdrop weight (no platform shadow under clear acrylic).
        if (changed and FluentControlDrawable.OUTLINE_CHANGED != 0) lease.hostView?.invalidateOutline()
    }

    override fun materialOpacity(): Float = drawable.materialOpacity()

    override fun effectiveMaterialOpacity(): Float = drawable.material.effective

    private fun resolveMaterial(): Int =
        drawable.setMaterialOpacity(materialOpacity, legibility.carriesText(null), options.reduceTransparency)

    /** 实时切换配色；深浅色由 `value.background` 亮度推断，关闭后为空操作。 */
    public fun updatePalette(value: LumenPalette) {
        if (closed) return
        checkMain()
        if (value == palette) return
        palette = value
        drawable.configure(options, value)
        applyShadowColor()
    }

    /** Forward when the control moves without a layout pass (animation, manual scroll), as for surface bindings. */
    public fun notifyPositionChanged() {
        if (closed) return
        checkMain()
        lease.notifyPositionChanged()
    }

    /** 返回只读诊断快照（亚克力可见态、回退原因、后端与混合模式、绘制计数与噪声纹理字节数）；不含 View 或内容引用。 */
    public fun diagnostics(): LumenFluentDiagnostics {
        if (!closed) checkMain()
        return LumenFluentDiagnostics(closed, !closed && drawable.acrylicVisible,
            if (closed) LumenAcrylicFallbackReason.CLOSED else drawable.fallbackReason,
            drawable.lastBackend, drawable.blendMode, drawable.draws, drawable.transitions, drawable.noiseBytes)
    }

    override fun close() {
        if (closed) return
        checkMain()
        closed = true
        lease.close()
        lease.hostView?.let { view ->
            if (view.background === drawable) replaceBackground(view, original)
            if (!ownedElevation.isNaN() && view.elevation == ownedElevation) view.elevation = originalElevation
            restoreShadowColor(view)
        }
        ownedElevation = Float.NaN
        drawable.release()
    }

    private fun refreshPolicy() {
        if (closed) return
        val view = lease.hostView ?: return
        val acrylic = options.acrylic
        val inactive = acrylic.fallbackWhenWindowInactive && view.isAttachedToWindow && !view.hasWindowFocus()
        val powerSave = acrylic.fallbackOnPowerSave && lease.isPowerSaveMode
        val base = FluentAcrylicPolicy.policyFallback(acrylic.enabled, options.reduceTransparency,
            acrylic.fallbackOnLowRamDevice && lease.lowRamDevice, powerSave, inactive, hasBackdrop = true)
        if (FluentAcrylicPolicy.releasesBackdrop(base)) {
            lease.release()
        } else {
            lease.ensure { owner, content ->
                owner.bindViewDrawOnly(view, surfaceOptions(), content, preserveBackdropColors = true)
            }
        }
        val reason = if (base == LumenAcrylicFallbackReason.NONE && binding == null) LumenAcrylicFallbackReason.NO_BACKDROP else base
        drawable.setPolicy(reason)
    }

    private fun surfaceOptions(): LumenSurfaceOptions {
        val blur = options.acrylic.blurRadiusDp
        return LumenSurfaceOptions(material = LumenSurfaceMaterial.FROSTED, role = SurfaceRole.FLOATING,
            radiusDp = cornerDp(options), tintEnabled = false, edgeEnabled = false,
            sampling = LumenSurfaceSampling(blurEnabled = blur > 0f, blurRadiusDp = blur, refractionEnabled = false))
    }

    private fun cornerDp(value: LumenFluentControlOptions): Float =
        value.cornerRadiusDp ?: FluentElevationPolicy.cornerDp(value.elevation.level)

    private fun applyElevation() {
        if (closed) return
        val view = lease.hostView ?: return
        val owned = ownedElevation
        // The host changed elevation after us: it owns the shadow now.
        if (!owned.isNaN() && view.elevation != owned) return
        val elevation = options.elevation
        if (!elevation.shadowEnabled) {
            if (!owned.isNaN()) view.elevation = originalElevation
            ownedElevation = Float.NaN
            return
        }
        val value = FluentElevationPolicy.fluentValue(elevation.level, pressed, elevation.pressedLowersElevation)
        // A thinner material sits lower: the platform shadow follows the elevation multiplier.
        val px = FluentElevationPolicy.androidElevationDp(value) * density * drawable.shadowElevation
        view.elevation = px
        ownedElevation = px
    }

    private fun applyShadowColor() {
        if (Build.VERSION.SDK_INT < 28) return
        val view = lease.hostView ?: return
        val owned = ownedShadowColor
        if (owned != null && (view.outlineSpotShadowColor != owned || view.outlineAmbientShadowColor != owned)) return
        if (!options.elevation.shadowEnabled) {
            restoreShadowColor(view)
            return
        }
        if (owned == null) {
            originalSpotShadow = view.outlineSpotShadowColor
            originalAmbientShadow = view.outlineAmbientShadowColor
        }
        val color = FluentElevationPolicy.shadowColor(dark = isDark())
        view.outlineSpotShadowColor = color
        view.outlineAmbientShadowColor = color
        ownedShadowColor = color
    }

    private fun restoreShadowColor(view: View) {
        if (Build.VERSION.SDK_INT < 28) return
        val owned = ownedShadowColor ?: return
        if (view.outlineSpotShadowColor == owned) view.outlineSpotShadowColor = originalSpotShadow
        if (view.outlineAmbientShadowColor == owned) view.outlineAmbientShadowColor = originalAmbientShadow
        ownedShadowColor = null
    }

    private fun isDark(): Boolean = luminance(palette.background) < 0.5

    private fun checkMain() = check(Looper.myLooper() === Looper.getMainLooper()) { "Fluent control APIs require the main thread" }

    public companion object {
        private val staticHost = object : FluentControlDrawable.Host {
            override val backdrop: LumenSurfaceBinding? = null
            override val keyboardFocusVisible: Boolean = false
            override fun onInteractionChanged(pressed: Boolean) = Unit
        }

        /**
         * 无 [View] 的 Fluent 静态描边 Drawable 工厂：仅绘制 WinUI 3dp 方向性立体高光边线（无底色、无背景采样），
         * 不持任何窗口监听、广播或进程级噪声纹理引用，可直接叠加于宿主卡片并自由回收。
         */
        @JvmStatic
        @JvmOverloads
        public fun staticStrokeDrawable(
            palette: LumenPalette,
            density: Float,
            cornerRadiusDp: Float = FluentElevationPolicy.CONTROL_CORNER_DP,
            strokeWidthDp: Float = 1f,
            accentStroke: Boolean = false,
            enabled: Boolean = true
        ): Drawable {
            require(density.isFinite() && density > 0f) { "density must be finite and positive" }
            val safeCornerDp = if (cornerRadiusDp.isFinite()) cornerRadiusDp.coerceAtLeast(0f) else 0f
            val safeStrokeDp = if (strokeWidthDp.isFinite()) strokeWidthDp.coerceAtLeast(0f) else 0f
            val dark = luminance(palette.background) < 0.5
            return StaticFluentStrokeDrawable(
                density = density,
                radiusPx = safeCornerDp * density,
                strokeWidthPx = safeStrokeDp * density,
                stroke = FluentElevationPolicy.stroke(dark, accentStroke, enabled)
            )
        }

        /**
         * 无 [View] 的 Fluent 静态背景与立体描边 Drawable 工厂：生成与关闭实时亚克力采样及平台阴影的
         * [LumenFluentControl] 等价的静态背景 Drawable，无需构造临时 `View` 或托管关闭生命周期。
         */
        @JvmStatic
        @JvmOverloads
        public fun staticBackgroundDrawable(
            palette: LumenPalette,
            density: Float,
            options: LumenFluentControlOptions = LumenFluentControlOptions()
        ): Drawable {
            require(density.isFinite() && density > 0f) { "density must be finite and positive" }
            val staticOptions = options.copy(
                acrylic = options.acrylic.copy(enabled = false, exactBlend = false),
                elevation = options.elevation.copy(shadowEnabled = false)
            )
            return FluentControlDrawable(density, staticHost).apply {
                configure(staticOptions, palette)
                setPolicy(LumenAcrylicFallbackReason.DISABLED)
            }
        }
    }
}

/** 仅绘制 Fluent 方向性 3dp 立体轮廓线的无状态轻量 Drawable；draw 路径零分配且不持有任何外部资源。 */
private class StaticFluentStrokeDrawable(
    density: Float,
    private val radiusPx: Float,
    private val strokeWidthPx: Float,
    private val stroke: FluentElevationPolicy.Stroke
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
    }
    private val rect = RectF()
    private val strokeRect = RectF()
    private val matrix = Matrix()
    private val shader: LinearGradient?
    private var alphaValue = 255

    init {
        if (stroke.band == stroke.body || strokeWidthPx <= 0f) {
            shader = null
            paint.color = stroke.body
        } else {
            val band = FluentElevationPolicy.STROKE_BAND_DP * density
            shader = LinearGradient(
                0f, 0f, 0f, band,
                intArrayOf(stroke.band, stroke.band, stroke.body),
                floatArrayOf(0f, FluentElevationPolicy.STROKE_BAND_STOP, 1f),
                Shader.TileMode.CLAMP
            )
            paint.shader = shader
        }
    }

    override fun onBoundsChange(bounds: Rect) {
        rect.set(bounds)
        val half = strokeWidthPx / 2f
        strokeRect.set(rect)
        strokeRect.inset(half, half)
        val localShader = shader ?: return
        if (stroke.bandAtBottom) {
            matrix.setScale(1f, -1f)
            matrix.postTranslate(0f, rect.bottom)
        } else {
            matrix.setTranslate(0f, rect.top)
        }
        localShader.setLocalMatrix(matrix)
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty || strokeWidthPx <= 0f || alphaValue == 0 ||
            strokeRect.width() <= 0f || strokeRect.height() <= 0f
        ) return
        val localShader = shader
        if (localShader == null) {
            val baseAlpha = stroke.body ushr 24
            paint.color = (stroke.body and 0x00FFFFFF) or (((baseAlpha * alphaValue) / 255) shl 24)
        } else {
            paint.alpha = alphaValue
        }
        val r = max(0f, radiusPx - strokeWidthPx / 2f)
        canvas.drawRoundRect(strokeRect, r, r, paint)
    }

    override fun getOutline(outline: Outline) {
        if (bounds.isEmpty) {
            outline.setEmpty()
            return
        }
        val r = radiusPx.coerceIn(0f, minOf(bounds.width(), bounds.height()) * 0.5f)
        outline.setRoundRect(bounds, r)
        outline.alpha = alphaValue / 255f
    }

    override fun setAlpha(alpha: Int) {
        val next = alpha.coerceIn(0, 255)
        if (next == alphaValue) return
        alphaValue = next
        invalidateSelf()
    }

    override fun getAlpha(): Int = alphaValue

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
