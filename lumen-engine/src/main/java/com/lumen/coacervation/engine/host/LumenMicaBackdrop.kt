// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.host

import android.app.ActivityManager
import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.View
import android.view.ViewTreeObserver
import androidx.annotation.MainThread
import com.lumen.coacervation.engine.fluent.MicaBackdropDrawable
import com.lumen.coacervation.engine.fluent.MicaPolicy
import com.lumen.coacervation.engine.fluent.luminance
import com.lumen.coacervation.engine.fluent.opaque
import com.lumen.coacervation.engine.model.LumenPalette
import com.lumen.coacervation.engine.runtime.LumenMemoryPressureHub
import com.lumen.coacervation.engine.runtime.LumenMemoryPressureListener
import com.lumen.coacervation.engine.runtime.LumenPowerSaveHub
import com.lumen.coacervation.engine.runtime.LumenPowerSaveListener
import com.lumen.coacervation.engine.runtime.MaterialOpacityPolicy
import java.lang.ref.WeakReference

/**
 * Optional Mica foundation for a host-owned window root. Install once per window; child surfaces use
 * [layerBackground] instead of another Mica backdrop. The host supplies a prepared wallpaper/background
 * snapshot, palette and accessibility choices. No live content is captured and no persisted skin is changed.
 * Close on destruction; late calls after close are harmless. Root padding is preserved.
 */
@MainThread
public class LumenMicaBackdrop @JvmOverloads constructor(
    view: View,
    palette: LumenPalette,
    options: LumenMicaOptions = LumenMicaOptions(),
    image: LumenMicaImage? = null
) : AutoCloseable, LumenMaterialOpacityTarget {
    private val host = WeakReference(view)
    private val context = view.context.applicationContext ?: view.context
    private var density = view.resources.displayMetrics.density
    private fun refreshDensity(): Float {
        val candidate = (host.get()?.resources ?: context.resources).displayMetrics.density
        if (candidate.isFinite() && candidate > 0f) density = candidate
        return density
    }
    private val lowRam = (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
    private val original = view.background
    private val drawable = MicaBackdropDrawable()
    private var palette = palette
    private var options = options
    private var image = image
    private var memoryReleased = false
    private var observer: ViewTreeObserver? = null
    private var powerObserved = false
    private var reason = LumenMicaFallbackReason.NO_BACKGROUND
    private var closed = false
    public val isClosed: Boolean get() = closed

    private val focus = ViewTreeObserver.OnWindowFocusChangeListener { if (!closed) refreshPolicy() }
    private val powerListener = LumenPowerSaveListener { if (!closed) refreshPolicy() }
    private val memory = LumenMemoryPressureListener {
        if (!closed) {
            this@LumenMicaBackdrop.image = null
            memoryReleased = true
            drawable.releaseImage()
            refreshPolicy()
        }
    }
    private val attach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { if (closed) return; observe(v); refreshPolicy() }
        override fun onViewDetachedFromWindow(v: View) { unobserve() }
    }

    init {
        checkMain()
        require(view.background !is MicaBackdropDrawable) { "Close the existing Mica backdrop before replacing it" }
        drawable.configure(options, palette, image)
        replaceBackground(view, drawable)
        view.addOnAttachStateChangeListener(attach)
        LumenMemoryPressureHub.installSystemCallbacks(view.context)
        LumenMemoryPressureHub.addListener(memory)
        if (view.isAttachedToWindow) observe(view)
        refreshPolicy()
    }

    /**
     * Mica stays opaque: 0 shows the solid base colour, 1 the configured Mica (or Mica Alt) material.
     * Nothing behind the window ever shows through.
     */
    override fun setMaterialOpacity(value: Float) {
        if (closed) return
        checkMain()
        val current = drawable.materialOpacity()
        val next = MaterialOpacityPolicy.sanitize(value, current)
        if (next == current) return
        drawable.setMaterialOpacity(next, LumenMaterialLegibility.AUTO)
    }

    override fun materialOpacity(): Float = drawable.materialOpacity()

    override fun effectiveMaterialOpacity(): Float = drawable.effectiveMaterialOpacity()

    /** 更新云母配置（材质种类、无障碍开关、回退策略等）；关闭后为空操作。 */
    public fun update(value: LumenMicaOptions) {
        if (closed) return
        checkMain()
        if (value == options) return
        options = value
        drawable.configure(value, palette, image)
        refreshPolicy()
    }

    /** 实时切换配色；深浅色由 `value.background` 亮度推断，关闭后为空操作。 */
    public fun updatePalette(value: LumenPalette) {
        if (closed) return
        checkMain()
        if (value == palette) return
        drawable.configure(options, value, image)
        palette = value
        refreshPolicy()
    }

    /** Apply only current background results on the main thread; null selects the solid fallback. */
    public fun setImage(value: LumenMicaImage?) {
        if (closed) return
        checkMain()
        if (value === image && !memoryReleased) return
        drawable.configure(options, palette, value)
        image = value
        memoryReleased = false
        refreshPolicy()
    }

    /** Re-read focus and power policy, e.g. after host settings change. No polling is used. */
    public fun refreshPolicy() {
        if (closed) return
        checkMain()
        refreshDensity()
        val view = host.get() ?: return
        reason = MicaPolicy.fallback(options, lowRam, LumenPowerSaveHub.isPowerSaveMode(context),
            view.isAttachedToWindow && !view.hasWindowFocus(), image != null, memoryReleased)
        if (reason == LumenMicaFallbackReason.NONE && !drawable.hasMaterial)
            reason = LumenMicaFallbackReason.RENDER_UNAVAILABLE
        drawable.setPolicy(reason)
    }

    /**
     * A low-opacity Fluent fill with an optional 1dp card contour; no additional wallpaper sampling.
     * Recreate and assign after changing kind, theme or accessibility settings. The host owns the Drawable.
     */
    public fun layerBackground(layer: LumenMicaLayer = LumenMicaLayer.CONTENT, radiusDp: Float = 8f): Drawable {
        checkMain()
        require(radiusDp.isFinite() && radiusDp in 0f..128f) { "radiusDp must be finite in [0..128], was $radiusDp" }
        val currentDensity = refreshDensity()
        val dark = luminance(palette.background) < 0.5
        val solid = options.highContrast || options.reduceTransparency
        val color = if (solid) opaque(palette.background) else MicaPolicy.layerColor(layer, options.kind, dark)
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * currentDensity
            setColor(color)
            if (layer == LumenMicaLayer.CARD && !solid) setStroke(maxOf(1, currentDensity.toInt()),
                if (dark) 0x12FFFFFF else 0x0F000000)
        }
    }

    /** 返回只读诊断快照（云母可见态、回退原因、快照字节数与绘制计数）；不含像素与 View 引用。 */
    public fun diagnostics(): LumenMicaDiagnostics {
        if (!closed) checkMain()
        return LumenMicaDiagnostics(closed, options.kind, if (closed) LumenMicaFallbackReason.CLOSED else reason,
            !closed && drawable.micaVisible, drawable.snapshotBytes, drawable.draws, drawable.transitions)
    }

    override fun close() {
        if (closed) return
        checkMain()
        closed = true
        unobserve()
        LumenMemoryPressureHub.removeListener(memory)
        host.get()?.let { view ->
            view.removeOnAttachStateChangeListener(attach)
            if (view.background === drawable) replaceBackground(view, original)
        }
        image = null
        drawable.release()
    }

    private fun observe(view: View) {
        if (closed || !view.isAttachedToWindow) return
        val current = view.viewTreeObserver
        if (current.isAlive && (observer !== current || observer?.isAlive != true)) {
            unobserveFocus(view)
            observer = current
            current.removeOnWindowFocusChangeListener(focus)
            current.addOnWindowFocusChangeListener(focus)
        }
        if (!powerObserved) {
            LumenPowerSaveHub.addListener(context, powerListener)
            powerObserved = true
        }
    }

    private fun unobserveFocus(view: View? = host.get()) {
        observer?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(focus)
        if (view != null && view.isAttachedToWindow) {
            view.viewTreeObserver.takeIf { it !== observer && it.isAlive }?.removeOnWindowFocusChangeListener(focus)
        }
        observer = null
    }

    private fun unobserve() {
        unobserveFocus()
        if (powerObserved) {
            powerObserved = false
            LumenPowerSaveHub.removeListener(powerListener)
        }
    }

    private fun checkMain() = check(Looper.myLooper() === Looper.getMainLooper()) { "Mica backdrop APIs require the main thread" }
}
