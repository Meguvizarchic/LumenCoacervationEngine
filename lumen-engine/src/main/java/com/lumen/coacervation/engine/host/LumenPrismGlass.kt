// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.host

import android.graphics.drawable.Drawable
import android.os.Looper
import android.view.View
import androidx.annotation.MainThread
import com.lumen.coacervation.engine.model.LumenPalette
import com.lumen.coacervation.engine.model.SurfaceRole
import com.lumen.coacervation.engine.prism.PrismGlassDrawable
import com.lumen.coacervation.engine.prism.PrismPolicy
import com.lumen.coacervation.engine.runtime.MaterialOpacityPolicy

/**
 * 棱镜玻璃（Prism）：给任意 View 装上液态玻璃背景——饱和度增强的模糊背景、圆角矩形边缘折射（可选色散）、
 * 表面色、边缘高光、内阴影、按压光晕与外阴影，每层都可在 [LumenPrismOptions] 里单独开关与调参。
 * 文字、子 View、点击与无障碍仍归宿主；[close] 恢复原背景。
 *
 * 背景来自宿主持有的 [LumenSurfaceSession] 对 [source] 的采样，[source] 不能包含 [view]（与
 * [LumenSurfaceSession.bind] 同一规则）。没有会话时显示不透明回退色。与高级材质（`SkinId.LIQUID`）
 * 互不依赖：本类不改变窗口材质，也不参与其健康确认。
 *
 * 平台分级：API 33+ 完整配方；API 31–32 没有折射（模糊与饱和度仍在）；API 27–30 走会话的软件模糊，
 * 没有饱和度与折射；外阴影需要 API 28；表面色、高光、内阴影与按压光各级一致。
 * 外阴影画在边界之外，祖先需要 `clipChildren = false`。
 */
@MainThread
public class LumenPrismGlass private constructor(
    view: View,
    palette: LumenPalette,
    options: LumenPrismOptions,
    session: LumenSurfaceSession?,
    source: View?,
    contentSource: LumenContentSource?
) : AutoCloseable, LumenMaterialOpacityTarget {
    private val lease = DrawOnlyBackdropLease(view, session, source, observeWindowFocus = false) { refreshPolicy() }
    private val binding: LumenSurfaceBinding? get() = lease.binding
    private val density = view.resources.displayMetrics.density
    private var palette = palette
    private var options = options
    private var materialOpacity = 1f
    private var legibility = LumenMaterialLegibility.AUTO
    private var backendListener: ((LumenSurfaceBackend) -> Unit)? = null
    private var closed = false
    public val isClosed: Boolean get() = closed

    @JvmOverloads
    public constructor(
        view: View,
        palette: LumenPalette,
        options: LumenPrismOptions = LumenPrismOptions(),
        session: LumenSurfaceSession? = null,
        source: View? = null
    ) : this(view, palette, options, session, source, contentSource = null)

    /**
     * 使用自定义 [LumenContentSource]（含 [LumenVersionedContentSource] / [LumenViewportContentSource]）的棱镜玻璃，
     * 无需宿主再维护 overlay 代理视图即可直接共享版本化内容源。
     */
    @JvmOverloads
    public constructor(
        view: View,
        palette: LumenPalette,
        options: LumenPrismOptions = LumenPrismOptions(),
        session: LumenSurfaceSession?,
        contentSource: LumenContentSource
    ) : this(view, palette, options, session, source = null, contentSource = contentSource)

    private val original: Drawable? = view.background
    /** Installed directly as the background (no wrapper), so its invalidations always reach the View. */
    private val drawable: PrismGlassDrawable = PrismGlassDrawable(density, object : PrismGlassDrawable.Host {
        override val backdrop: LumenSurfaceBinding? get() = binding
        override fun onMaterialChanged() {
            if (closed) return
            lease.markMaterialUsed()
            materialOpacity = drawable.materialOpacity()
            legibility = drawable.materialLegibility
        }
    })

    init {
        checkMain()
        require(source !== view) { "The prism source must not be the glass view itself" }
        require(contentSource == null || contentSource.coordinateView !== view) {
            "The prism source must not be the glass view itself"
        }
        lease.contentSource = contentSource
        drawable.configure(options, palette)
        replaceBackground(view, drawable)
        lease.start(view)
        refreshPolicy()
    }

    /** 监听采样后端切换（仅在后端变化时异步派发至主线程，替代逐帧轮询 [diagnostics]）。 */
    public fun setBackendListener(listener: ((LumenSurfaceBackend) -> Unit)?) {
        if (closed) return
        checkMain()
        backendListener = listener
        binding?.setBackendListener(listener)
    }

    public fun update(value: LumenPrismOptions) {
        if (closed) return
        checkMain()
        if (value == options && !lease.isBindRejected) return
        options = value
        lease.clearRejection()
        // One session call: the GPU glass is rebuilt at most once per update.
        binding?.updatePrism(PrismPolicy.recipe(value), surfaceOptions())
        drawable.configure(value, palette)
        resolveMaterial()
        refreshPolicy()
    }

    override fun setMaterialOpacity(value: Float) { setMaterialOpacity(value, legibility) }

    /**
     * As [setMaterialOpacity]; [legibility] declares whether the glass carries text (default: it does).
     * Tint, blur, inner and outer shadow and the highlight follow continuously; the GPU refraction and
     * saturation stay as configured (they are part of the platform effect chain, rebuilt only by [update]).
     */
    public fun setMaterialOpacity(value: Float, legibility: LumenMaterialLegibility) {
        if (closed) return
        checkMain()
        lease.markMaterialUsed()
        val next = MaterialOpacityPolicy.sanitize(value, materialOpacity)
        if (next == materialOpacity && legibility == this.legibility) return
        materialOpacity = next
        this.legibility = legibility
        resolveMaterial()
    }

    override fun materialOpacity(): Float = drawable.materialOpacity()

    override fun effectiveMaterialOpacity(): Float = drawable.material.effective

    private fun resolveMaterial() {
        drawable.setMaterialOpacity(materialOpacity, legibility.carriesText(null), options.reduceTransparency)
    }

    /** Live theme switch: the tint and fallback defaults follow `palette.background` luminance. */
    public fun updatePalette(value: LumenPalette) {
        if (closed) return
        checkMain()
        if (value == palette) return
        palette = value
        drawable.configure(options, value)
    }

    /** Forward when the glass moves without a layout pass (animation, manual scroll), as for surface bindings. */
    public fun notifyPositionChanged() {
        if (closed) return
        checkMain()
        lease.notifyPositionChanged()
    }

    public fun diagnostics(): LumenPrismDiagnostics {
        if (!closed) checkMain()
        return LumenPrismDiagnostics(
            closed = closed,
            glassVisible = !closed && drawable.glassVisible,
            fallbackReason = when {
                closed -> LumenPrismFallbackReason.CLOSED
                lease.isBindRejected && drawable.fallbackReason == LumenPrismFallbackReason.NO_BACKDROP -> LumenPrismFallbackReason.BUDGET_EXCEEDED
                else -> drawable.fallbackReason
            },
            backdropBackend = drawable.lastBackend,
            lensActive = !closed && binding?.prismLensActive() == true,
            dark = drawable.dark,
            draws = drawable.draws
        )
    }

    override fun close() {
        if (closed) return
        checkMain()
        closed = true
        backendListener = null
        lease.close()
        lease.hostView?.let { view ->
            if (view.background === drawable) replaceBackground(view, original)
        }
        drawable.release()
    }

    private fun refreshPolicy() {
        if (closed) return
        val view = lease.hostView ?: return
        val base = PrismPolicy.policyFallback(options, lease.lowRamDevice, lease.isPowerSaveMode)
        if (PrismPolicy.releasesBackdrop(base)) {
            lease.release()
        } else if (lease.contentSource != null) {
            lease.ensureContentSource { owner, custom ->
                owner.bindSourceDrawOnly(view, surfaceOptions(), custom, preserveBackdropColors = true,
                    prism = PrismPolicy.recipe(options))
            }
            binding?.setBackendListener(backendListener)
        } else {
            lease.ensure { owner, content ->
                owner.bindViewDrawOnly(view, surfaceOptions(), content, preserveBackdropColors = true,
                    prism = PrismPolicy.recipe(options))
            }
            binding?.setBackendListener(backendListener)
        }
        val reason = if (base == LumenPrismFallbackReason.NONE && binding == null) LumenPrismFallbackReason.NO_BACKDROP else base
        drawable.setPolicy(reason)
    }

    private fun surfaceOptions(): LumenSurfaceOptions {
        val blur = if (options.blur.enabled) options.blur.radiusDp else 0f
        return LumenSurfaceOptions(material = LumenSurfaceMaterial.FROSTED, role = SurfaceRole.FLOATING,
            radiusDp = PrismPolicy.cornerRadiusDp(options), tintEnabled = false, edgeEnabled = false,
            // refractionStrength 0: the session's budget padding then matches the prism node (blur only).
            sampling = LumenSurfaceSampling(blurEnabled = blur > 0f, blurRadiusDp = blur, refractionEnabled = false,
                refractionStrength = 0f))
    }

    private fun checkMain() = check(Looper.myLooper() === Looper.getMainLooper()) { "Prism glass APIs require the main thread" }
}
