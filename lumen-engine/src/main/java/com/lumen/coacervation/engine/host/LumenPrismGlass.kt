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
 * 背景来自宿主持有的 [LumenSurfaceSession] 对 [source] 或自定义 [LumenContentSource]（如 [LumenViewportContentSource]）的采样，
 * 来源不能包含 [view]（与 [LumenSurfaceSession.bind] 同一规则）。没有会话时显示不透明回退色；需要监听采样后端切换时请用
 * [setBackendListener] 替代逐帧轮询 [diagnostics]。与高级材质（`SkinId.LIQUID`）互不依赖：本类不改变窗口材质，也不参与其健康确认。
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
    private val initialDensity = view.resources.displayMetrics.density
    private fun currentDensity(): Float = lease.hostView?.resources?.displayMetrics?.density ?: initialDensity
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
    private val drawable: PrismGlassDrawable = PrismGlassDrawable(initialDensity, object : PrismGlassDrawable.Host {
        override val backdrop: LumenSurfaceBinding? get() = binding
        override fun currentDensity(): Float = this@LumenPrismGlass.currentDensity()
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
        drawable.configure(options, palette, currentDensity())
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

    /** 更新棱镜玻璃配方（圆角、模糊、折射、高光、阴影与回退策略等），并同步检查当前显示密度；关闭后为空操作。 */
    public fun update(value: LumenPrismOptions) {
        if (closed) return
        checkMain()
        val liveDensity = currentDensity()
        val densityChanged = drawable.updateDensity(liveDensity)
        if (value == options && !lease.isBindRejected && !densityChanged) return
        options = value
        lease.clearRejection()
        // One session call: the GPU glass is rebuilt at most once per update.
        binding?.updatePrism(PrismPolicy.recipe(value), surfaceOptions())
        drawable.configure(value, palette, liveDensity)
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
        val liveDensity = currentDensity()
        val densityChanged = drawable.updateDensity(liveDensity)
        if (value == palette && !densityChanged) return
        palette = value
        drawable.configure(options, value, liveDensity)
    }

    /** Forward when the glass moves without a layout pass (animation, manual scroll), as for surface bindings. */
    public fun notifyPositionChanged() {
        if (closed) return
        checkMain()
        lease.notifyPositionChanged()
    }

    /** 返回只读诊断快照（玻璃可见态、回退原因、采样后端、折射链激活态与绘制计数）；不含 View 或内容引用。 */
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
            val previousBinding = binding
            lease.ensureContentSource { owner, custom ->
                owner.bindSourceDrawOnly(view, surfaceOptions(), custom, preserveBackdropColors = true,
                    prism = PrismPolicy.recipe(options))
            }
            val currentBinding = binding
            if (currentBinding !== previousBinding) currentBinding?.setBackendListener(backendListener)
        } else {
            val previousBinding = binding
            lease.ensure { owner, content ->
                owner.bindViewDrawOnly(view, surfaceOptions(), content, preserveBackdropColors = true,
                    prism = PrismPolicy.recipe(options))
            }
            val currentBinding = binding
            if (currentBinding !== previousBinding) currentBinding?.setBackendListener(backendListener)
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
