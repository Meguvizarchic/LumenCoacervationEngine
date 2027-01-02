// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.host

import android.content.ComponentCallbacks2
import android.content.Context
import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.os.Bundle
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import androidx.annotation.MainThread
import androidx.core.graphics.ColorUtils
import com.lumen.coacervation.engine.glow.BlurCapabilityProbeApi31
import com.lumen.coacervation.engine.glow.FilteredLayerRefresh
import com.lumen.coacervation.engine.prism.PrismPolicy
import com.lumen.coacervation.engine.prism.PrismRecipe
import com.lumen.coacervation.engine.geometry.ViewSamplingMatrix
import com.lumen.coacervation.engine.geometry.SamplingMatrixMath
import com.lumen.coacervation.engine.geometry.ScrollSamplingGeometry
import com.lumen.coacervation.engine.geometry.ScrollSurfaceScope
import com.lumen.coacervation.engine.geometry.CaptureSamplingGeometry
import com.lumen.coacervation.engine.geometry.RecordingScrollNotifications
import com.lumen.coacervation.engine.material.LiveBackdropSampler
import com.lumen.coacervation.engine.material.LumenSampleBudget
import com.lumen.coacervation.engine.material.LumenRawSampleProfile
import com.lumen.coacervation.engine.material.LumenSampleEvents
import com.lumen.coacervation.engine.geometry.LumenSurfaceField
import com.lumen.coacervation.engine.model.LumenPalette
import com.lumen.coacervation.engine.runtime.LumenMemoryPressureHub
import com.lumen.coacervation.engine.runtime.LumenMemoryPressureListener
import com.lumen.coacervation.engine.runtime.LumenThermalHub
import com.lumen.coacervation.engine.runtime.LumenThermalListener
import com.lumen.coacervation.engine.runtime.LumenThermalPolicy
import com.lumen.coacervation.engine.runtime.LumenGraphicsCounters
import com.lumen.coacervation.engine.runtime.LumenSourceTimeline
import com.lumen.coacervation.engine.runtime.LumenSourceObservation
import com.lumen.coacervation.engine.runtime.LumenSourceGraph
import com.lumen.coacervation.engine.runtime.MaterialKind
import com.lumen.coacervation.engine.runtime.MaterialOpacityFrame
import com.lumen.coacervation.engine.runtime.MaterialOpacityPolicy
import com.lumen.coacervation.engine.runtime.isolate
import com.lumen.coacervation.engine.runtime.rethrowIfFatal
import java.util.IdentityHashMap
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

/**
 * A reversible local session. It never changes a root background, hierarchy, Window or preferences.
 *
 * Activity 宿主推荐用 [forActivity] 自动随销毁关闭，刷新表面直接调用幂等 [ensure] / [ensureSource]；
 * **请勿**将 [LumenSurfaceBinding] 或引擎背景 `Drawable` 作为 `WeakHashMap<View, *>` 的值缓存（会经会话与回调链形成强引用泄漏环）。
 */
@MainThread
public class LumenSurfaceSession @JvmOverloads constructor(
    context: Context,
    palette: LumenPalette,
    options: LumenSurfaceSessionOptions = LumenSurfaceSessionOptions()
) : AutoCloseable {
    private val appContext = context.applicationContext ?: context
    private val densityContext = WeakReference(context)
    private val blurCapable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        BlurCapabilityProbeApi31.isBlurSupported(appContext)
    } else false
    private var density = context.resources.displayMetrics.density
    private val main = Handler(Looper.getMainLooper())
    private var palette = palette
    private var options = options
    private val entries = ArrayList<Entry>()
    private val groups = ArrayList<Group>()
    /**
     * 祖先关系与源全局矩阵的帧标记：每次 pre-draw、滚动通知与条目增删改时递增。
     * 同一帧内布局与滚动都已结束，祖先链与源的位置不再变化，缓存可以安全复用。
     */
    private var geometryEpoch = 0L
    private val matrices = ViewSamplingMatrix()
    private val scrollSampleMatrix = Matrix()
    private val scrollMatrixValues = FloatArray(9)
    private var budget = LumenSampleBudget(options.maxSoftwareBytes.toLong())
    private var nextId = 1L
    private var nextSourceId = 1L
    private val retiredGraphics = LumenGraphicsCounters()
    private var closed = false
    public val isClosed: Boolean get() = closed
    internal val hasSurfaceCapacity: Boolean get() = !closed && entries.size < options.maxSurfaces
    private var paused = false
    /** 低开销只读暂停态，供桥接层在 `ON_STOP` 等生命周期路径避免分配完整 [diagnostics] 快照。 */
    public val isPaused: Boolean get() = paused
    private var memoryReleased = false
    private var paletteGeneration = 0L
    private var gpuDraws = 0L
    private var softwareDraws = 0L
    private var staticDraws = 0L
    private var firstDraws = 0L
    private var lastFailure = LumenSurfaceFailure.NONE
    private var retiredRecordings = 0L
    private val recordingScrolls = RecordingScrollNotifications<View>()
    private val recordingDepth: Int get() = recordingScrolls.depth
    private val applyDeferredScroll: (View) -> Unit = { host ->
        // A failed late geometry comparison must not replace the original source-recording exception.
        isolate { notifyScrollPositionChanged(host) }
    }
    private var listener: LumenSurfaceListener? = null
    private var trimRegistered = false
    private var thermalRegistered = false
    private val thermalListener = LumenThermalListener {
        if (!closed && !paused) {
            for (i in 0 until entries.size) {
                val entry = entries[i]
                entry.group?.sampler?.setQualityPressure(entry.target, effectivePressure(entry))
                entry.invalidateFrame()
            }
        }
    }
    private val memoryListener = object : LumenMemoryPressureListener {
        override fun onReleaseGraphics() = releaseGraphics()
        override fun onTrimCaches() = trimCaches()
    }
    private var trim: ComponentCallbacks2? = null
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    private fun getOrCreateTrim(): ComponentCallbacks2 = trim ?: object : ComponentCallbacks2 {
        override fun onConfigurationChanged(newConfig: Configuration) { refreshDensity() }
        override fun onLowMemory() = releaseGraphics()
        override fun onTrimMemory(level: Int) {
            if (LumenMemoryPressureHub.shouldRelease(level)) releaseGraphics()
            else if (LumenMemoryPressureHub.shouldTrimCaches(level)) trimCaches()
        }
    }.also { trim = it }

    init {
        checkMain()
        LumenMemoryPressureHub.installSystemCallbacks(appContext)
        LumenMemoryPressureHub.addListener(memoryListener)
    }

    /** A direct View source must not contain the injected target. Custom sources must omit it. */
    @JvmOverloads
    public fun bind(view: View, surface: LumenSurfaceOptions = LumenSurfaceOptions(), source: View? = null): LumenSurfaceBinding =
        bindSource(view, surface, source?.let(::ViewContentSource))

    /** 使用自定义 [LumenContentSource]（如 [LumenViewportContentSource]）绑定可逆背景，使用默认增强选项。 */
    public fun bindSource(view: View, surface: LumenSurfaceOptions, source: LumenContentSource?): LumenSurfaceBinding {
        return bindSource(view,surface,source,LumenSurfaceEnhancements.DEFAULT)
    }

    /** [bind] 的局部视效增强重载（四角轮廓、融合、按压、光源、渐进模糊等）；[source] 不得包含 [view]。 */
    public fun bind(view: View,surface: LumenSurfaceOptions,source: View?,enhancements: LumenSurfaceEnhancements): LumenSurfaceBinding =
        bindSource(view,surface,source?.let(::ViewContentSource),enhancements)

    /** [bindSource] 的局部视效增强重载；自定义 [source] 必须排除注入的目标表面。 */
    public fun bindSource(view: View,surface: LumenSurfaceOptions,source: LumenContentSource?,enhancements: LumenSurfaceEnhancements): LumenSurfaceBinding {
        if (closed) return LumenSurfaceBinding(null, -1L)
        checkMain()
        entries.firstOrNull { it.installsBackground && it.host.get() === view }?.let { remove(it) }
        require(entries.size < options.maxSurfaces) { "Surface count exceeds session budget" }
        var createdGroup: Group? = null
        val group = source?.let { supplied ->
            groups.firstOrNull { it.source === supplied || it.source.coordinateView === supplied.coordinateView &&
                it.source is ViewContentSource && supplied is ViewContentSource }
                ?: Group(supplied).also { groups.add(it); createdGroup = it }
        }
        val entry = Entry(nextId++, view, surface, group)
        try {
            entry.enhancements=enhancements
            entry.graphics.enabled=enhancements.debug.countersEnabled
            entry.graphics.timingEnabled=enhancements.debug.timingEnabled
            entries.add(entry)
            geometryEpoch++
            group?.refreshCounterOptions()
            entry.rebuild()
            registerTrim()
            view.addOnAttachStateChangeListener(entry)
            entry.install()
            return entry.binding
        } catch (error: Throwable) {
            try {
                if (entries.contains(entry)) remove(entry)
                else createdGroup?.let { it.close(); groups.remove(it) }
            } catch (cleanup: Throwable) {
                error.addSuppressed(cleanup)
            }
            throw error
        }
    }

    /**
     * 幂等绑定：[view] 已由本会话绑定、来源相同、且背景仍是引擎装上的那块时，只按需 [LumenSurfaceBinding.update]
     * （选项相同即为空操作，不重建、不失效）并返回同一个绑定；否则（从未绑定、绑定已关闭、宿主换掉了背景或来源变了）
     * 重新 [bind]。宿主每次刷新主题或状态时对每个表面调用一次即可，不再需要自己维护绑定表、背景归属与 padding。
     */
    @JvmOverloads
    public fun ensure(view: View, surface: LumenSurfaceOptions = LumenSurfaceOptions(), source: View? = null): LumenSurfaceBinding =
        reuse(view, surface, null, source, null)
            ?: bindSource(view, surface, source?.let(::ViewContentSource), LumenSurfaceEnhancements.DEFAULT)

    /** [ensure] 的增强配置版本，沿用时同步更新增强选项；语义同 [bind]。 */
    public fun ensure(view: View, surface: LumenSurfaceOptions, source: View?, enhancements: LumenSurfaceEnhancements): LumenSurfaceBinding =
        reuse(view, surface, null, source, enhancements)
            ?: bindSource(view, surface, source?.let(::ViewContentSource), enhancements)

    /** [ensure] 的自定义来源版本，语义同 [bindSource]。 */
    @JvmOverloads
    public fun ensureSource(view: View, surface: LumenSurfaceOptions, source: LumenContentSource?,
        enhancements: LumenSurfaceEnhancements = LumenSurfaceEnhancements.DEFAULT): LumenSurfaceBinding =
        reuse(view, surface, source, null, enhancements) ?: bindSource(view, surface, source, enhancements)

    /** 可沿用时就地更新并返回原绑定；返回 null 表示需要重新绑定。来源判定与 [bindSource] 的分组规则一致。 */
    private fun reuse(view: View, surface: LumenSurfaceOptions, source: LumenContentSource?, sourceView: View?,
        enhancements: LumenSurfaceEnhancements?): LumenSurfaceBinding? {
        if (closed) return null
        checkMain()
        val entry = entries.firstOrNull { it.installsBackground && it.host.get() === view } ?: return null
        val group = entry.group
        val sameSource = when {
            group == null -> source == null && sourceView == null
            sourceView != null -> group.source is ViewContentSource && group.source.coordinateView === sourceView
            source != null -> group.source === source || group.source.coordinateView === source.coordinateView &&
                group.source is ViewContentSource && source is ViewContentSource
            else -> false
        }
        // 关闭状态下背景本来就是宿主原有的那块；开启时必须仍是引擎装上的，否则宿主已接管背景，需要重新包裹。
        val installed = entry.config.enabled && options.enabled
        if (!sameSource || installed && view.background !== entry.drawable) return null
        updateEntry(entry, surface)
        if (enhancements != null) updateEntryEnhancements(entry, enhancements)
        return entry.binding
    }

    /** A draw target has its own identity and geometry; its coordinate View is only a Window anchor. */
    @JvmOverloads
    public fun bindTarget(target: LumenSurfaceTarget, surface: LumenSurfaceOptions = LumenSurfaceOptions(),
        source: LumenContentSource? = null, enhancements: LumenSurfaceEnhancements = LumenSurfaceEnhancements.DEFAULT
    ): LumenSurfaceBinding {
        if (closed) return LumenSurfaceBinding(null, -1L)
        checkMain()
        entries.firstOrNull { it.target === target }?.let(::remove)
        require(entries.size < options.maxSurfaces) { "Surface count exceeds session budget" }
        var createdGroup: Group? = null
        val group = source?.let { supplied ->
            groups.firstOrNull { it.source === supplied || it.source.coordinateView === supplied.coordinateView &&
                it.source is ViewContentSource && supplied is ViewContentSource }
                ?: Group(supplied).also { groups.add(it); createdGroup = it }
        }
        val entry = Entry(nextId++, target.coordinateView, surface, group, target, false)
        try {
            entry.enhancements = enhancements
            entry.graphics.enabled = enhancements.debug.countersEnabled
            entry.graphics.timingEnabled = enhancements.debug.timingEnabled
            entries.add(entry)
            geometryEpoch++
            group?.refreshCounterOptions()
            entry.rebuild()
            registerTrim()
            target.coordinateView.addOnAttachStateChangeListener(entry)
            return entry.binding
        } catch (error: Throwable) {
            try {
                if (entries.contains(entry)) remove(entry)
                else createdGroup?.let { it.close(); groups.remove(it) }
            } catch (cleanup: Throwable) {
                error.addSuppressed(cleanup)
            }
            throw error
        }
    }

    /** Non-throwing counterpart of [bindTarget]: returns null when closed or when the session surface budget is full. */
    @JvmOverloads
    public fun tryBindTarget(
        target: LumenSurfaceTarget,
        surface: LumenSurfaceOptions = LumenSurfaceOptions(),
        source: LumenContentSource? = null,
        enhancements: LumenSurfaceEnhancements = LumenSurfaceEnhancements.DEFAULT
    ): LumenSurfaceBinding? {
        if (closed) return null
        checkMain()
        var replacing = false
        for (i in 0 until entries.size) if (entries[i].target === target) { replacing = true; break }
        if (!replacing && entries.size >= options.maxSurfaces) return null
        return bindTarget(target, surface, source, enhancements)
    }

    /**
     * Draw-only View binding for composite materials (Fluent acrylic) that keep their own background.
     * Shares one source group per source View, like [bindSource], so several controls record it once.
     */
    internal fun bindViewDrawOnly(view: View, surface: LumenSurfaceOptions, source: View): LumenSurfaceBinding =
        bindViewDrawOnly(view, surface, source, false)

    internal fun bindViewDrawOnly(view: View, surface: LumenSurfaceOptions, source: View,
        preserveBackdropColors: Boolean): LumenSurfaceBinding = bindViewDrawOnly(view, surface, source, preserveBackdropColors, null)

    /** Prism glass: the GPU node chain is blur → saturation → refraction from [prism] instead of the surface material. */
    internal fun bindViewDrawOnly(view: View, surface: LumenSurfaceOptions, source: View,
        preserveBackdropColors: Boolean, prism: PrismRecipe?): LumenSurfaceBinding {
        if (closed) return LumenSurfaceBinding(null, -1L)
        checkMain()
        require(entries.size < options.maxSurfaces) { "Surface count exceeds session budget" }
        var createdGroup: Group? = null
        val group = groups.firstOrNull { it.source is ViewContentSource && it.source.coordinateView === source }
            ?: Group(ViewContentSource(source)).also { groups.add(it); createdGroup = it }
        val entry = Entry(nextId++, view, surface, group, ViewSurfaceTarget(view, matrices), false).apply {
            this.preserveBackdropColors = preserveBackdropColors
            this.prism = prism
        }
        try {
            entries.add(entry)
            geometryEpoch++
            group.refreshCounterOptions()
            entry.rebuild()
            registerTrim()
            view.addOnAttachStateChangeListener(entry)
            return entry.binding
        } catch (error: Throwable) {
            try {
                if (entries.contains(entry)) remove(entry)
                else createdGroup?.let { it.close(); groups.remove(it) }
            } catch (cleanup: Throwable) {
                error.addSuppressed(cleanup)
            }
            throw error
        }
    }

    /** Custom [LumenContentSource] (including [LumenVersionedContentSource]) draw-only binding for composite glass. */
    internal fun bindSourceDrawOnly(view: View, surface: LumenSurfaceOptions, source: LumenContentSource,
        preserveBackdropColors: Boolean, prism: PrismRecipe?): LumenSurfaceBinding {
        if (closed) return LumenSurfaceBinding(null, -1L)
        checkMain()
        require(entries.size < options.maxSurfaces) { "Surface count exceeds session budget" }
        var createdGroup: Group? = null
        val group = groups.firstOrNull { it.source === source || it.source.coordinateView === source.coordinateView &&
            it.source is ViewContentSource && source is ViewContentSource }
            ?: Group(source).also { groups.add(it); createdGroup = it }
        val entry = Entry(nextId++, view, surface, group, ViewSurfaceTarget(view, matrices), false).apply {
            this.preserveBackdropColors = preserveBackdropColors
            this.prism = prism
        }
        try {
            entries.add(entry)
            geometryEpoch++
            group.refreshCounterOptions()
            entry.rebuild()
            registerTrim()
            view.addOnAttachStateChangeListener(entry)
            return entry.binding
        } catch (error: Throwable) {
            try {
                if (entries.contains(entry)) remove(entry)
                else createdGroup?.let { it.close(); groups.remove(it) }
            } catch (cleanup: Throwable) {
                error.addSuppressed(cleanup)
            }
            throw error
        }
    }

    /**
     * Replaces a draw-only binding's prism recipe and, optionally, its surface options in one step: the GPU glass
     * is rebuilt at most once, on the next draw.
     */
    internal fun updatePrism(id: Long, prism: PrismRecipe?, surface: LumenSurfaceOptions? = null) {
        if (closed) return
        checkMain()
        val entry = entryOf(id) ?: return
        val surfaceChanged = surface != null && entry.config != surface
        if (!surfaceChanged && entry.prism == prism) return
        entry.prism = prism
        if (surface != null && surfaceChanged) { entry.config = surface; geometryEpoch++ }
        entry.rebuild()
    }

    /** True when the binding's current GPU glass carries prism refraction. */
    internal fun prismLensActiveOf(id: Long): Boolean {
        if (closed) return false
        val entry = entryOf(id) ?: return false
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && entry.stateBackend == LumenSurfaceBackend.GPU &&
            entry.gpu?.prismLensActive == true
    }

    internal fun setRenderTargetBackdropEnabled(id: Long, enabled: Boolean) {
        if (closed) return
        checkMain()
        val entry = entryOf(id) ?: return
        if (entry.nativeRequested == enabled) return
        entry.nativeRequested = enabled
        // Rebuild drops both backends and stale software frames. A native failure remains sticky.
        entry.rebuild()
    }

    internal fun renderTargetBackdropState(id: Long): LumenRenderTargetBackdropState? {
        if (closed) return null
        checkMain()
        val entry = entryOf(id) ?: return null
        return LumenRenderTargetBackdropState(entry.nativeRequested, entry.nativeActive, entry.nativeFailed, entry.nativeDraws)
    }

    /** Backend of the binding's latest draw; allocation-free for per-frame reads. */
    internal fun backendOf(id: Long): LumenSurfaceBackend {
        if (closed) return LumenSurfaceBackend.STATIC
        return entryOf(id)?.stateBackend ?: LumenSurfaceBackend.STATIC
    }

    /** True while a source is being recorded; composite drawables must not draw their binding then. */
    internal val isRecordingContent: Boolean get() = recordingDepth > 0

    /**
     * 条目 id 只增不减、列表只按对象移除，恒为升序：二分直接定位，未命中再线性兜底，
     * 与按 id 线性查找等价且不分配（Long 装箱的 Map 查找会分配，故不用）。
     */
    private fun entryOf(id: Long): Entry? {
        var low = 0
        var high = entries.size - 1
        while (low <= high) {
            val middle = (low + high) ushr 1
            val current = entries[middle].id
            if (current < id) low = middle + 1
            else if (current > id) high = middle - 1
            else return entries[middle]
        }
        for (i in 0 until entries.size) if (entries[i].id == id) return entries[i]
        return null
    }

    internal fun draw(id: Long, canvas: Canvas, alpha: Float = 1f) {
        if (closed) return
        checkMain()
        val entry = entryOf(id) ?: return
        if (entry.installsBackground) return
        if (entry.drawable.bounds.width() != entry.target.width || entry.drawable.bounds.height() != entry.target.height)
            entry.drawable.setBounds(0, 0, entry.target.width, entry.target.height)
        // The composite owner's Drawable alpha (a motion fade) applies to its backdrop too, not only to its own layers.
        entry.drawAlpha = if (alpha.isFinite()) alpha.coerceIn(0f, 1f) else 1f
        try { entry.drawable.draw(canvas) } finally { entry.drawAlpha = 1f }
    }

    /**
     * Material weights for one binding (MATERIAL_OPACITY.md §5): backdrop sample, tint, edge and shadow.
     * Stores floats only; a backdrop weight of zero stops this binding's sampling until it rises again.
     */
    internal fun setMaterialWeights(id: Long, backdrop: Float, fill: Float, edge: Float, shadow: Float,
        blur: Float = 1f, radiusBackdrop: Float = backdrop,
        refraction: Float = 1f, specular: Float = 1f, chromatic: Float = 1f, saturation: Float = 1f) {
        if (closed) return
        checkMain()
        val entry = entryOf(id) ?: return
        entry.applyMaterialWeights(backdrop, fill, edge, shadow, blur, radiusBackdrop,
            refraction, specular, chromatic, saturation)
    }

    /**
     * Public binding opacity: resolves the binding's own material (frosted, liquid or static) through the policy.
     * A null [legibility] keeps the one declared last, so a scope driving the value does not reset it.
     */
    internal fun setMaterialOpacity(id: Long, value: Float, legibility: LumenMaterialLegibility?) {
        if (closed) return
        checkMain()
        val entry = entryOf(id) ?: return
        entry.requestWarm()
        val requested = MaterialOpacityPolicy.sanitize(value, entry.materialOpacity)
        val declared = legibility ?: entry.materialLegibility
        if (requested == entry.materialOpacity && declared == entry.materialLegibility) return
        entry.materialOpacity = requested; entry.materialLegibility = declared
        entry.resolveMaterialOpacity()
    }

    /** The host uses material opacity on this binding: compile its blur levels while idle (MATERIAL_OPACITY.md §14). */
    internal fun requestBlurWarm(id: Long) {
        if (closed) return
        entryOf(id)?.requestWarm()
    }

    internal fun materialOpacityOf(id: Long): Float {
        if (closed) return 1f
        return entryOf(id)?.materialOpacity ?: 1f
    }

    internal fun effectiveMaterialOpacityOf(id: Long): Float {
        if (closed) return 1f
        return entryOf(id)?.materialFrame?.effective ?: 1f
    }

    internal fun positionChanged(id: Long) {
        if (closed) return
        checkMain()
        memoryReleased = false
        val entry = entryOf(id) ?: return
        entry.group?.sampler?.invalidate()
        entry.invalidateFrame()
    }

    /** 注册状态回调（异步合并并在 draw/layout 栈外派发，不暴露用户内容、路径或 View）；传 `null` 解除监听。 */
    public fun setListener(value: LumenSurfaceListener?) {
        if (closed) return
        checkMain(); listener = value
    }

    /** 实时切换调色板并推进配色代次，无需重建 Activity；关闭后为空操作。 */
    public fun updatePalette(value: LumenPalette) {
        if (closed) return
        checkMain()
        refreshDensity()
        if (palette == value) return
        palette = value; paletteGeneration++
        entries.forEach { it.rebuild() }
    }

    /** Resource-budget changes release prior buffers before installing the new limits. */
    public fun updateOptions(value: LumenSurfaceSessionOptions) {
        if (closed) return
        checkMain()
        refreshDensity()
        if (options == value) return
        require(value.maxSurfaces >= entries.size) { "Detach surfaces before lowering their count limit" }
        unregisterTrim(); options = value
        groups.forEach { it.release() }
        budget = LumenSampleBudget(value.maxSoftwareBytes.toLong())
        groups.forEach { it.replaceSampler() }
        entries.forEach { it.rebuild(); it.install() }
        registerTrim()
    }

    /** 通知所有采样内容源已发生变化，标记来源脏并失效绑定帧（同时解除内存释放冻结）。 */
    public fun notifyContentChanged() {
        if (closed) return
        checkMain(); memoryReleased = false
        groups.forEach { it.dirty = true; it.timeline.contentChanged(); it.sampler.invalidate() }
        entries.forEach { it.invalidateFrame() }
    }

    /** Recomputes full geometry on the next draw; no Activity or global touch dispatch is required. */
    public fun notifyPositionChanged() {
        if(closed)return
        checkMain();memoryReleased=false
        groups.forEach { it.sampler.invalidate() }
        entries.forEach { it.invalidateFrame() }
    }

    /** Call after the actual scroll offset changes; animated transforms retain notifyPositionChanged. */
    public fun notifyScrollPositionChanged(scrollHost: View) {
        if (closed) return
        checkMain()
        if (paused || memoryReleased || !options.enabled || entries.isEmpty() ||
            !scrollHost.isAttachedToWindow || !scrollHost.isShown) return
        if (recordingDepth > 0) {
            recordingScrolls.defer(scrollHost)
            return
        }
        // 滚动可能发生在上一次 pre-draw 之后：本轮要重新判定祖先关系与源全局矩阵，不复用上一帧的缓存。
        geometryEpoch++
        val windowRoot = scrollHost.rootView
        for (gi in 0 until groups.size) {
            val group = groups[gi]
            val content = group.source.coordinateView
            if (!content.isAttachedToWindow || !content.isShown || content.rootView !== windowRoot ||
                options.pauseWhenWindowUnfocused && !content.hasWindowFocus()) continue
            val sourceMoved = ScrollSurfaceScope.contains(content, scrollHost) { it.parent as? View }
            val contentChanged = content === scrollHost ||
                ScrollSurfaceScope.contains(scrollHost, content) { it.parent as? View }
            if (contentChanged) group.invalidateScrollContent()
            var sampleMoved = false
            for (ei in 0 until entries.size) {
                val entry = entries[ei]
                if (entry.group !== group) continue
                val host = entry.host.get() ?: continue
                val c = entry.appearance
                if (!c.enabled || !c.sampling.enabled || c.material == LumenSurfaceMaterial.STATIC ||
                    c.sampling.backend == LumenSurfaceBackend.STATIC || c.opacity == 0f ||
                    !entry.target.isShown || entry.target.alpha <= 0f || entry.installsBackground && host.background !== entry.drawable) continue
                if (!sourceMoved && !ScrollSurfaceScope.contains(host, scrollHost) { it.parent as? View }) continue
                // 源与目标都在该滚动容器内：容器滚动对两者施加同一平移，相对采样矩阵数学上不变，
                // 跳过整条祖先链重算与 failure 复查。未登记过几何的条目仍走原路径。
                //
                // 只对 installsBackground 的条目跳过：这类条目的 target 就是 host View，视图链关系成立。
                // 自定义 target 的 coordinateView 按接口契约只标识窗口（见 LumenSurfaceTarget），其真实几何
                // 不一定跟随 coordinateView 的滚动容器，跳过会抑制必要的重算。
                //
                // 另外调用方必须传「实际发生滚动」的那个 View：传它的祖先会让 source/target 都被判定在
                // 容器内，从而漏掉真正的滚动容器移动。
                if (sourceMoved && entry.installsBackground && entry.scrollGeometry.isInitialized &&
                    ScrollSurfaceScope.contains(host, scrollHost) { it.parent as? View }) continue
                if (failure(host, entry) != LumenSurfaceFailure.NONE) continue
                if (!entry.sourceToTarget(content, scrollSampleMatrix)) continue
                scrollSampleMatrix.getValues(scrollMatrixValues)
                if (entry.scrollGeometry.needsRefresh(scrollMatrixValues)) {
                    entry.invalidateFrame()
                    sampleMoved = true
                }
            }
            if (sampleMoved) group.sampler.invalidate()
        }
        // Neither source recording nor footprint publication belongs to a scroll callback.
    }

    /** 暂停全部表面采样并释放 GPU 节点（不销毁绑定与配置），适用于页面切后台；幂等。 */
    public fun pause() {
        if (closed || paused) return
        checkMain(); paused = true
        unregisterThermal()
        recordingScrolls.clear()
        groups.forEach { it.sampler.suspend(); it.releaseGpu() }
        entries.forEach { it.releaseGpu(); it.resetState(LumenSurfaceFailure.PAUSED); it.invalidateFrame() }
    }

    /** 恢复采样并解除暂停/内存释放标记，下一帧按需重新录制；关闭后为空操作。 */
    public fun resume() {
        if (closed) return
        checkMain(); paused = false; memoryReleased = false
        refreshDensity()
        registerThermal()
        groups.forEach { it.sampler.resume(); it.dirty = true }
        entries.forEach { it.resetState(); it.invalidateFrame() }
    }

    /**
     * 仅释放非活动或可重建的缓存（备忘位图、已暂停或无前台消费者的离屏缓冲），
     * **绝不**置 `memoryReleased = true`，也不降级正在运行的前台活跃玻璃；关闭后为空操作。
     */
    public fun trimCaches() {
        if (closed) return
        checkMain()
        for (i in 0 until groups.size) {
            val group = groups[i]
            group.sampler.trimCaches()
            if (paused || !group.hasActiveForegroundConsumer()) {
                group.releaseGpu()
            }
        }
    }

    /** Drop graphics only. Explicit resume/content change may restore them; failures stay sticky. */
    public fun releaseGraphics() {
        if (closed) return
        checkMain(); memoryReleased = true
        groups.forEach { it.release() }
        entries.forEach { it.releaseGpu(); it.resetState(LumenSurfaceFailure.MEMORY_PRESSURE); it.invalidateFrame() }
    }

    /** 返回会话级只读诊断快照（关闭/暂停态、绑定数量、各后端绘制计数、最近失败原因与配色代次）。 */
    public fun diagnostics(): LumenSurfaceDiagnostics {
        if (!closed) checkMain()
        return LumenSurfaceDiagnostics(closed, paused, entries.size, gpuDraws, softwareDraws, staticDraws,
            retiredRecordings + groups.sumOf { it.recordings + it.retiredSoftware + it.sampler.recordings }, firstDraws, lastFailure, paletteGeneration)
    }

    /** 返回会话级图形性能计数器快照（录制/效果构建/着色器编译次数、软件预算占用与像素规模）。 */
    public fun performanceDiagnostics(): LumenSurfacePerformance {
        if(!closed)checkMain()
        val total=LumenGraphicsCounters().apply { absorb(retiredGraphics) }
        entries.forEach {total.absorb(it.graphics)};groups.forEach {total.absorb(it.graphics)}
        return LumenSurfacePerformance(total.contentRecordings,total.proxyRecordings,total.effectBuilds,total.shaderCompilations,
            total.softwareRequests,total.softwareCompletions,total.staleCompletions,total.contentRecordingNanos,total.softwareProcessingNanos,
            budget.used,contentPixels(),surfacePixels(),entries.any {it.enhancements.debug.timingEnabled})
    }

    internal fun updateEnhancements(id: Long,value: LumenSurfaceEnhancements) {
        if(closed)return
        checkMain()
        entryOf(id)?.let { updateEntryEnhancements(it, value) }
    }

    private fun updateEntryEnhancements(it: Entry, value: LumenSurfaceEnhancements) {
        if(it.enhancements==value)return
        it.enhancements=value;it.graphics.enabled=value.debug.countersEnabled;it.graphics.timingEnabled=value.debug.timingEnabled
        it.group?.refreshCounterOptions();it.rebuild()
        if (it.materialOpacity < 1f) it.resolveMaterialOpacity()
    }

    internal fun updatePress(id: Long,x: Float,y: Float,pressure: Float) {
        if(closed)return
        checkMain();require(x.isFinite()&&y.isFinite()&&kotlin.math.abs(x)<=8192f&&kotlin.math.abs(y)<=8192f&&pressure.isFinite()&&pressure in 0f..1f)
        entryOf(id)?.let {
            val f = it.frame
            if (f.touchX == x && f.touchY == y && f.pressure == pressure) return
            f.touchX=x;f.touchY=y;f.pressure=pressure;it.invalidateFrame()
        }
    }
    internal fun updateShapes(id: Long,ax: Float,ay: Float,aw: Float,ah: Float,bx: Float,by: Float,bw: Float,bh: Float,second: Boolean) {
        if(closed)return
        checkMain();require(ax.isFinite()&&ay.isFinite()&&bx.isFinite()&&by.isFinite())
        require(aw.isFinite()&&ah.isFinite()&&bw.isFinite()&&bh.isFinite()&&aw>0f&&ah>0f&&bw>=0f&&bh>=0f)
        require(maxOf(aw,ah,bw,bh)<=8192f&&maxOf(kotlin.math.abs(ax),kotlin.math.abs(ay),kotlin.math.abs(bx),kotlin.math.abs(by))<=8192f)
        entryOf(id)?.let {
            val f=it.frame
            if (f.customShape && f.secondShape == second &&
                f.shapeA[0] == ax && f.shapeA[1] == ay && f.shapeA[2] == aw && f.shapeA[3] == ah &&
                (!second || (f.shapeB[0] == bx && f.shapeB[1] == by && f.shapeB[2] == bw && f.shapeB[3] == bh))) return
            val wasNodeCompatible=it.nodeCompatible()
            f.customShape=true;f.secondShape=second
            f.shapeA[0]=ax;f.shapeA[1]=ay;f.shapeA[2]=aw;f.shapeA[3]=ah
            f.shapeB[0]=bx;f.shapeB[1]=by;f.shapeB[2]=bw;f.shapeB[3]=bh
            if(wasNodeCompatible&&!it.nodeCompatible())it.releaseGpu()
            if(it.installsBackground)it.host.get()?.invalidateOutline()
            it.invalidateFrame()
        }
    }
    internal fun updateLight(id: Long,x: Float,y: Float,z: Float) {
        if(closed)return
        checkMain();require(x.isFinite()&&y.isFinite()&&z.isFinite()&&z>=0f)
        val length=kotlin.math.sqrt(x*x+y*y+z*z);require(length.isFinite()&&length>1e-5f)
        val nx=x/length;val ny=y/length;val nz=z/length
        entryOf(id)?.let {
            val f=it.frame
            if (f.lightOverride && f.lightX == nx && f.lightY == ny && f.lightZ == nz) return
            f.lightOverride=true;f.lightX=nx;f.lightY=ny;f.lightZ=nz;it.invalidateFrame()
        }
    }
    internal fun clearShapes(id:Long){
        if(closed)return
        checkMain()
        entryOf(id)?.let {
            if(!it.frame.customShape)return
            val wasNodeCompatible=it.nodeCompatible()
            it.frame.customShape=false;it.frame.secondShape=false
            if(!it.enhanced()&&!wasNodeCompatible){
                it.releaseGpu();it.group?.dirty=true
                it.group?.sampler?.unregister(it.target)
            }
            if(it.installsBackground)it.host.get()?.invalidateOutline()
            it.resetState();it.invalidateFrame()
        }
    }
    internal fun frameTime(id: Long,now: Long,manual: Boolean) {
        if(closed)return
        checkMain();require(now>=0L)
        entryOf(id)?.let {it.frame.frameNanos=now;it.frame.manualClock=manual;it.invalidateFrame()}
    }
    internal fun ripple(id: Long,x: Float,y: Float) {
        if(closed)return
        checkMain();require(x.isFinite()&&y.isFinite()&&kotlin.math.abs(x)<=8192f&&kotlin.math.abs(y)<=8192f)
        entryOf(id)?.let {
            val f=it.frame;val slot=f.rippleCursor;f.rippleCursor=(slot+1)%it.enhancements.press.maxRipples
            f.rippleX[slot]=x;f.rippleY[slot]=y;f.rippleBorn[slot]=if(f.manualClock)f.frameNanos else System.nanoTime();it.invalidateFrame()
        }
    }
    internal fun clearTransient(id: Long) {if(closed)return;checkMain();entryOf(id)?.let {it.frame.clearTransient();it.invalidateFrame()}}
    private fun effectivePressure(entry: Entry): Float =
        LumenThermalPolicy.effectivePressure(LumenThermalHub.currentPressure, entry.pressureHint)

    internal fun qualityHint(id: Long,pressure: Float) {
        if(closed)return
        checkMain();require(pressure.isFinite()&&pressure in 0f..1f) { "qualityHint pressure must be finite in [0..1], was $pressure" }
        entryOf(id)?.let {
            if (it.pressureHint == pressure) return
            it.pressureHint=pressure
            it.group?.sampler?.setQualityPressure(it.target, effectivePressure(it))
            it.invalidateFrame()
        }
    }
    internal fun isBound(id: Long): Boolean {if(closed)return false;checkMain();return entryOf(id)!=null}

    internal fun setBackendListener(id: Long, observer: ((LumenSurfaceBackend) -> Unit)?) {
        if (closed) return
        checkMain()
        entryOf(id)?.let { it.backendListener = observer; it.resetReportedBackend() }
    }

    /** Zero-allocation shape bounds copy for internal legibility probes (avoids 6-object samplingRegions()). */
    internal fun copyShapeBounds(id: Long, out: RectF): Boolean {
        if (closed) return false
        checkMain()
        val entry = entryOf(id) ?: return false
        val w = entry.target.width.toFloat(); val h = entry.target.height.toFloat()
        val f = entry.frame
        out.set(if (f.customShape) f.shapeA[0] else 0f, if (f.customShape) f.shapeA[1] else 0f,
            if (f.customShape) f.shapeA[0] + f.shapeA[2] else w, if (f.customShape) f.shapeA[1] + f.shapeA[3] else h)
        if (entry.enhancements.geometry.fusionEnabled && f.secondShape && !entry.enhancements.material.reduceMotion) {
            out.union(f.shapeB[0], f.shapeB[1], f.shapeB[0] + f.shapeB[2], f.shapeB[1] + f.shapeB[3])
            val fusion = entry.enhancements.geometry.fusionRadiusDp * density / 4f
            out.inset(-fusion, -fusion)
        }
        return true
    }

    /**
     * Zero-allocation tint opacity update for legibility compensation: mutates only the tint override floats
     * without allocating LumenSurfaceOptions.copy() or rebuilding 33-stop LinearGradients.
     */
    internal fun updateTintOpacityFast(id: Long, tintOpacity: Float, fallbackTintOpacity: Float) {
        if (closed) return
        checkMain()
        val entry = entryOf(id) ?: return
        val t = if (tintOpacity.isFinite()) tintOpacity.coerceIn(0f, 1f) else entry.appearance.tintOpacity
        val fb = if (fallbackTintOpacity.isFinite()) fallbackTintOpacity.coerceIn(0f, 1f) else entry.appearance.fallbackTintOpacity
        if (entry.tintOpacityOverride == t && entry.fallbackTintOpacityOverride == fb) return
        entry.tintOpacityOverride = t
        entry.fallbackTintOpacityOverride = fb
        if (entry.installsBackground && entry.host.get()?.background !== entry.drawable) entry.install()
        else entry.invalidateFrame()
    }

    private fun sourceGraph(source: LumenContentSource,tracked: MutableList<LumenVersionedContentSource>): LumenSourceGraph.Result {
        tracked.clear()
        val ids=IdentityHashMap<LumenContentSource,Long>()
        val nodes=LinkedHashMap<Long,LongArray>()
        var exceeded=false
        fun collect(current: LumenContentSource): Long {
            ids[current]?.let {return it}
            if(ids.size>=32){exceeded=true;return -1L}
            val id=ids.size.toLong()+1L;ids[current]=id
            if(current is LumenVersionedContentSource)tracked.add(current)
            val deps=(current as? LumenVersionedContentSource)?.dependencies.orEmpty()
            if(deps.size>32){exceeded=true;nodes[id]=longArrayOf(-1L);return id}
            nodes[id]=LongArray(deps.size) {collect(deps[it])}
            return id
        }
        return try { collect(source);if(exceeded)LumenSourceGraph.Result.BUDGET_EXCEEDED else LumenSourceGraph.validate(nodes) }catch(error:Throwable){rethrowIfFatal(error);LumenSourceGraph.Result.MISSING_DEPENDENCY}
    }

    internal fun regions(id: Long): LumenSurfaceSamplingRegions? {
        if(closed)return null
        checkMain()
        val entry=entryOf(id)?:return null
        val host=entry.host.get()?:return null
        val group=entry.group?:return null
        entry.updateRegions(host)
        fun region(rect: RectF,space: LumenRegionSpace)=LumenSurfaceRegion(rect.left,rect.top,rect.right,rect.bottom,space)
        return LumenSurfaceSamplingRegions(region(entry.shapeBounds,LumenRegionSpace.TARGET_LOCAL),
            region(entry.requiredBounds,LumenRegionSpace.TARGET_LOCAL),region(entry.recordedBounds,LumenRegionSpace.SOURCE_LOCAL),
            region(entry.materializedBounds,LumenRegionSpace.EXECUTION_PIXELS),region(entry.outputBounds,LumenRegionSpace.TARGET_LOCAL),group.id,group.timeline.epoch,
            group.timeline.contentVersion,group.timeline.capturedVersion,group.timeline.estimatedAgeNanos(System.nanoTime()),group.availability)
    }

    internal fun state(id: Long): LumenSurfaceState? {
        if (closed) return null
        checkMain()
        val entry = entryOf(id) ?: return null
        val effective = if (entry.stateBackend == LumenSurfaceBackend.STATIC) LumenSurfaceMaterial.STATIC else
            if (entry.stateBackend == LumenSurfaceBackend.GPU && Build.VERSION.SDK_INT >= 33 &&
                entry.config.material == LumenSurfaceMaterial.LIQUID && entry.config.sampling.refractionEnabled &&
                entry.config.sampling.refractionStrength > 0f) LumenSurfaceMaterial.LIQUID else LumenSurfaceMaterial.FROSTED
        return LumenSurfaceState(id, entry.config.material, effective, entry.stateBackend, entry.stateFailure, entry.first, paletteGeneration)
    }

    private fun recordSource(source: LumenContentSource, canvas: Canvas) {
        recordingScrolls.beginRecord()
        try {
            val saved = canvas.save()
            try {
                val view = source.coordinateView
                // Both capture backends own this declared frame; ancestor/background overflow is not input.
                canvas.clipRect(0, 0, view.width, view.height)
                source.drawContent(canvas)
            } finally { canvas.restoreToCount(saved) }
        } finally {
            recordingScrolls.finishRecord(!closed && !paused, applyDeferredScroll)
        }
    }

    private fun contentPixels(): Long {
        var total = 0L
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) for (i in 0 until groups.size) total += groups[i].capture?.pixels ?: 0L
        return total
    }
    private fun surfacePixels(): Long {
        var total = 0L
        for (i in 0 until entries.size) total += entries[i].gpuPixels
        return total
    }

    internal fun update(id: Long, value: LumenSurfaceOptions) {
        if (closed) return
        checkMain()
        entryOf(id)?.let { updateEntry(it, value) }
    }

    private fun updateEntry(entry: Entry, value: LumenSurfaceOptions) {
        if (entry.config == value && entry.tintOpacityOverride.isNaN() && entry.fallbackTintOpacityOverride.isNaN()) return
        val next = LumenMaterialRecipe.resolve(value, entry.enhancements.material, palette)
        val tintOnly = entry.appearance.copy(tintOpacity = next.tintOpacity,
            fallbackTintOpacity = next.fallbackTintOpacity) == next
        entry.config = value
        entry.tintOpacityOverride = Float.NaN
        entry.fallbackTintOpacityOverride = Float.NaN
        geometryEpoch++
        if (tintOnly) {
            // Legibility changes only the tint; retain the sampled frame and its backend.
            entry.appearance = next
            if (entry.installsBackground && entry.host.get()?.background !== entry.drawable) entry.install()
            else entry.invalidateFrame()
        } else {
            entry.rebuild()
            entry.install()
        }
        // The material or role may have changed; a binding at full opacity has nothing to re-resolve.
        if (entry.materialOpacity < 1f) entry.resolveMaterialOpacity()
    }

    internal fun detach(id: Long) {
        if (closed) return
        checkMain(); entryOf(id)?.let(::remove)
    }

    private fun remove(entry: Entry) {
        if (entry.detached) return
        entry.detached = true
        entry.host.get()?.let { view ->
            view.removeOnAttachStateChangeListener(entry)
            if (entry.installsBackground && options.restoreBackgroundOnDetach && view.background === entry.drawable) replaceBackground(view, entry.original)
        }
        entry.group?.sampler?.unregister(entry.target)
        main.removeCallbacks(entry.dispatch)
        main.removeCallbacks(entry.materialSettle)
        main.removeCallbacks(entry.warmStep)
        retiredGraphics.absorb(entry.graphics)
        entry.releaseGpu(); entry.lenses = null; entries.remove(entry); geometryEpoch++
        if (entries.isEmpty()) unregisterTrim()
        entry.group?.let { group ->
            if (entries.none { it.group === group }) {
                retiredRecordings += group.recordings + group.retiredSoftware + group.sampler.recordings
                group.graphics.retireInto(retiredGraphics)
                group.close(); groups.remove(group)
            } else group.refreshCounterOptions()
        }
        if (!entry.installsBackground) entry.target.invalidate()
    }

    private fun currentDensity(): Float {
        val candidate = (densityContext.get()?.resources ?: appContext.resources).displayMetrics.density
        return if (candidate.isFinite() && candidate > 0f) candidate else density
    }

    internal fun refreshDensity(): Boolean {
        val next = currentDensity()
        if (next == density) return false
        density = next
        geometryEpoch++
        for (i in 0 until groups.size) groups[i].updateDensity(next)
        for (i in 0 until entries.size) {
            val entry = entries[i]
            entry.drawable.configure()
            entry.rebuild()
        }
        return true
    }

    private fun registerThermal() {
        if (!closed && !paused && entries.isNotEmpty() && !thermalRegistered) {
            LumenThermalHub.addListener(appContext, thermalListener)
            thermalRegistered = true
        }
    }

    private fun unregisterThermal() {
        if (thermalRegistered) {
            LumenThermalHub.removeListener(thermalListener)
            thermalRegistered = false
        }
    }

    private fun registerTrim() {
        // LumenMemoryPressureHub 已在 Application 上登记进程级系统 trim 回调时不再重复注册。
        if (options.registerMemoryCallbacks && entries.isNotEmpty() && !trimRegistered &&
            !LumenMemoryPressureHub.hasSystemCallbacks) {
            appContext.registerComponentCallbacks(getOrCreateTrim()); trimRegistered = true
        }
        registerThermal()
    }
    private fun unregisterTrim() {
        if (trimRegistered) {
            val trim = this.trim
            if (trim != null) appContext.unregisterComponentCallbacks(trim)
            trimRegistered = false
        }
        if (entries.isEmpty()) unregisterThermal()
    }
    private fun checkMain() = check(Looper.myLooper() === Looper.getMainLooper()) { "Local surface APIs require the main thread" }

    override fun close() {
        if (closed) return
        checkMain()
        closed = true; listener = null
        while (entries.isNotEmpty()) remove(entries.last())
        recordingScrolls.clear()
        unregisterTrim(); unregisterThermal(); LumenMemoryPressureHub.removeListener(memoryListener)
        activityCloser?.let { (appContext as? Application)?.unregisterActivityLifecycleCallbacks(it) }
        activityCloser = null
    }

    /** [forActivity] 登记的随 Activity 销毁关闭回调；只弱持有 Activity，关闭时注销。 */
    private var activityCloser: Application.ActivityLifecycleCallbacks? = null

    private fun closeWith(activity: Activity) {
        val application = appContext as? Application ?: return
        val owner = WeakReference(activity)
        val closer = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityDestroyed(destroyed: Activity) { if (destroyed === owner.get()) close() }
            override fun onActivityCreated(created: Activity, state: Bundle?) = Unit
            override fun onActivityStarted(started: Activity) = Unit
            override fun onActivityResumed(resumed: Activity) = Unit
            override fun onActivityPaused(paused: Activity) = Unit
            override fun onActivityStopped(stopped: Activity) = Unit
            override fun onActivitySaveInstanceState(saved: Activity, state: Bundle) = Unit
        }
        activityCloser = closer
        application.registerActivityLifecycleCallbacks(closer)
    }

    public companion object {
        /**
         * 一行创建随 [activity] 生命周期管理的局部会话（自 1.6.2）：配色默认取 Activity 当前深浅色下的
         * [LumenPalette.neutral]，Activity 销毁时引擎自动 [close]，宿主不必在 onDestroy 里关闭会话。
         *
         * 自动关闭发生在 `super.onDestroy()` 内部（Application 分发 onActivityDestroyed 时），晚于宿主自己
         * onDestroy 里的代码：宿主先关闭依赖本会话的控件（Fluent、Prism、Mica 等），会话随后关闭，与手写顺序相同。
         * 手动 [close] 照常可用且幂等。行为与 `LumenSurfaceSession(activity, palette, options)` 完全一致，只多了自动关闭。
         */
        @JvmStatic
        @JvmOverloads
        public fun forActivity(
            activity: Activity,
            palette: LumenPalette = LumenPalette.neutral(
                activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES),
            options: LumenSurfaceSessionOptions = LumenSurfaceSessionOptions()
        ): LumenSurfaceSession = LumenSurfaceSession(activity, palette, options).also { session ->
            if (activity.isDestroyed) session.close() else session.closeWith(activity)
        }
    }

    private inner class Group(val source: LumenContentSource) : ViewTreeObserver.OnPreDrawListener,
        ViewTreeObserver.OnScrollChangedListener, ViewTreeObserver.OnGlobalLayoutListener, ViewTreeObserver.OnWindowFocusChangeListener, View.OnAttachStateChangeListener {
        private val recorder = object : LumenContentSource {
            override val coordinateView: View get() = source.coordinateView
            override fun drawContent(canvas: Canvas) = recordSource(source, canvas)
        }
        val id=nextSourceId++
        val graphics=LumenGraphicsCounters()
        val timeline=LumenSourceTimeline()
        private val trackedSources=ArrayList<LumenVersionedContentSource>()
        var graphResult=sourceGraph(source,trackedSources)
        private var trackedEpochs=snapshotEpochs()
        private fun snapshotEpochs()=LongArray(trackedSources.size){isolate {trackedSources[it].sourceEpoch}.getOrDefault(-1L)}
        private fun dependenciesChanged(): Boolean {
            for (i in 0 until trackedSources.size) {
                val epoch = try { trackedSources[i].sourceEpoch } catch (error: Throwable) { rethrowIfFatal(error); -1L }
                if (epoch != trackedEpochs[i]) return true
            }
            return false
        }
        var declaredEpoch=isolate {(source as? LumenVersionedContentSource)?.sourceEpoch?:0L}.getOrDefault(0L)
        private var initialRootVersion=LumenSourceObservation.NO_VERSION
        var declaredVersion=isolate {(source as? LumenVersionedContentSource)?.contentVersion?.also {initialRootVersion=it}?:0L}.getOrDefault(0L)
        var availability=readAvailability(source as? LumenVersionedContentSource,initialRootVersion)
        /** 汇总复用本次已读到的根版本：根的 contentVersion 可能遍历整棵可见子树，同一回调只读一次。 */
        private fun readAvailability(root: LumenVersionedContentSource?=null,rootVersion: Long=LumenSourceObservation.NO_VERSION): LumenSourceAvailability =
            LumenSourceObservation.availability(trackedSources,root,rootVersion)
        private val sampleEvents=object:LumenSampleEvents {
            override val sourceEpoch: Long get()=timeline.epoch
            override val contentVersion: Long get()=timeline.contentVersion
            override fun onCompleted(epoch: Long,version: Long,started: Long,finished: Long,published: Boolean) {
                if(published&&!closed)timeline.completed(epoch,version,started,finished)
            }
        }
        // The first software sampler must see the same observation policy as later replacements.
        private val observesViewInvalidations = (source as? LumenVersionedContentSource)?.observeCoordinateViewInvalidations != false
        var sampler = makeSampler()
        var capture: SurfaceCaptureApi31? = null
        private val captureGeometry = CaptureSamplingGeometry()
        var dirty = true
        var failed = false
        var budgetRejected = false
        var recordings = 0L
        var retiredSoftware = 0L
        private var observer: ViewTreeObserver? = null
        private var lastRecording = 0L
        private var autoSuspended = false
        /** 源自身的滚动偏移快照：源自己滚动时平台只弄脏它的父级，靠它把「内容真的变了」补回来。 */
        private var lastScrollX = source.coordinateView.scrollX
        private var lastScrollY = source.coordinateView.scrollY
        /**
         * 源全局变换的**跨帧**快照（与 [geometryEpoch] 无关，不参与按帧缓存）：
         * 源被祖先带着移动时（祖先 `scrollTo`、祖先 translation 动画、ItemTouchHelper 改 translation、祖先重新布局），
         * 平台只把脏位传给祖先，源自身的 `isDirty` 与 `scrollX/Y` 都不变，收窄后的窗口监听就再也看不到这次位移，
         * 软件采样会停在旧的相对矩阵上。窗口监听触发时只算一次 `localToScreen` 并与快照比较，变了才重采。
         */
        private val sourcePosition = ScrollSamplingGeometry()
        private val sourcePositionValues = FloatArray(9)
        private var feedbackStamp = -1L
        private var feedback = false
        private val sourceGlobalValues = FloatArray(9)
        private var sourceGlobalStamp = -1L
        private var sourceGlobalOk = false
        init {
            source.coordinateView.addOnAttachStateChangeListener(this)
            if (source.coordinateView.isAttachedToWindow) observe()
        }
        private fun makeSampler() = LiveBackdropSampler(density, matrices, recordContent = { recordSource(source, it) }, sharedBudget = budget, counters = graphics,events=sampleEvents,
            observeSourceDirty = observesViewInvalidations).apply { bindSource(source.coordinateView) }
        fun refreshCounterOptions() {
            graphics.enabled=entries.any {it.group===this&&it.enhancements.debug.countersEnabled}
            graphics.timingEnabled=entries.any {it.group===this&&it.enhancements.debug.timingEnabled}
        }
        fun replaceSampler() { retiredSoftware += sampler.recordings; sampler.close(); sampler = makeSampler(); dirty = true }
        fun updateDensity(nextDensity: Float) {
            sampler.updateDensity(nextDensity)
            dirty = true
        }
        fun hasActiveForegroundConsumer(): Boolean {
            val content = source.coordinateView
            if (!options.enabled || !content.isAttachedToWindow) return false
            if (options.autoPauseWhenHidden && !content.isShown) return false
            if (options.pauseWhenWindowUnfocused && !content.hasWindowFocus()) return false
            for (i in 0 until entries.size) {
                val entry = entries[i]
                if (entry.group !== this) continue
                val c = entry.appearance
                if (!c.enabled || !c.sampling.enabled || c.material == LumenSurfaceMaterial.STATIC ||
                    c.sampling.backend == LumenSurfaceBackend.STATIC || c.opacity == 0f || !entry.needsBackdrop()) continue
                if (entry.target.isAttachedToWindow && entry.target.isShown && entry.target.alpha > 0f) return true
            }
            return false
        }
        private fun observe() {
            if (closed) return
            val view = source.coordinateView
            if (!view.isAttachedToWindow) return
            val current = view.viewTreeObserver
            if (observer === current && current.isAlive) return
            unobserve()
            if (!current.isAlive) return
            // 先移除再添加，杜绝浮动 VTO merge 遗留导致的双注册与泄漏。
            current.removeOnPreDrawListener(this); current.removeOnScrollChangedListener(this); current.removeOnGlobalLayoutListener(this); current.removeOnWindowFocusChangeListener(this)
            observer = current
            current.addOnPreDrawListener(this); current.addOnScrollChangedListener(this); current.addOnGlobalLayoutListener(this); current.addOnWindowFocusChangeListener(this)
        }
        private fun unobserve() {
            observer?.takeIf { it.isAlive }?.let {
                it.removeOnPreDrawListener(this); it.removeOnScrollChangedListener(this); it.removeOnGlobalLayoutListener(this); it.removeOnWindowFocusChangeListener(this)
            }
            source.coordinateView.viewTreeObserver.takeIf { it !== observer && it.isAlive }?.let {
                it.removeOnPreDrawListener(this); it.removeOnScrollChangedListener(this); it.removeOnGlobalLayoutListener(this); it.removeOnWindowFocusChangeListener(this)
            }
            observer = null
        }
        private var lostFocus = false
        override fun onWindowFocusChanged(hasFocus: Boolean) {
            if (closed) return
            if (!hasFocus) {
                lostFocus = true
            } else if (lostFocus) {
                lostFocus = false
                if (!paused && memoryReleased) memoryReleased = false
            }
            dirty = true
            for (i in 0 until entries.size) if (entries[i].group === this) entries[i].invalidateFrame()
        }
        override fun onScrollChanged() { markSourceContent() }
        fun invalidateScrollContent() {
            if (!dirty) {
                dirty = true
                source.coordinateView.postInvalidateOnAnimation()
            }
            timeline.contentChanged()
            sampler.invalidate()
        }
        override fun onGlobalLayout() { markSourceContent() }
        /**
         * 窗口级布局/滚动只做作用域标记：只有源视图自己或它的子树真的被弄脏（`View.invalidate` 会把脏位一路
         * 传到祖先，源自身滚动则由偏移快照捕获）时，才走原来那套整组失效（重录 + 时间线 + 采样器）。
         * 无关子树的布局/滚动不再让整组重录。
         *
         * 源被祖先带着移动时平台只弄脏祖先，源自身既不变脏也不改 `scrollX/Y`，上面两条都拦不住它：
         * 内容像素没变（不必重录、不推进 `contentVersion`），但源→目标的相对矩阵变了，软件采样必须重采。
         * 这里只算一次源全局矩阵并与跨帧快照比较，变了才让采样器重采；宿主若自己调了
         * [notifyScrollPositionChanged]，那条作用域路径已经处理过，本方法只是不再漏掉它。
         */
        private fun markSourceContent() {
            if (closed || paused || memoryReleased || !options.enabled) return
            val content = source.coordinateView
            val scrolled = content.scrollX != lastScrollX || content.scrollY != lastScrollY
            val changed = scrolled || content.isDirty
            if (!changed && !sampler.hasEntries) return
            val resolved = matrices.localToScreen(content, sourcePositionValues)
            val moved = !resolved || sourcePosition.needsRefresh(sourcePositionValues)
            if (resolved) sourcePosition.record(sourcePositionValues)
            if (changed) {
                lastScrollX = content.scrollX; lastScrollY = content.scrollY
                dirty = true; timeline.contentChanged(); sampler.invalidate()
                return
            }
            // 源自身没变时仍要看目标：目标重新布局、被祖先带着移动或单纯改尺寸时源既不变脏也不改 scrollX/Y，
            // 源侧快照拦不住，而软件采样的取样区与输出缓冲由目标几何决定，必须补回采样器重采（只重采、不重录）。
            // 放在 changed 早退之后：滚动热路径上不必为每个目标白走一条祖先链。
            var targetsMoved = false
            if (resolved) {
                for (i in 0 until entries.size) {
                    val entry = entries[i]
                    if (entry.group === this && entry.markTargetMoved(sourcePositionValues)) targetsMoved = true
                }
            }
            if (!moved && !targetsMoved) return
            sampler.invalidate()
        }
        /**
         * 自反馈判定（是否有已启用条目的宿主落在本源视图内）只取决于条目集合与视图层级，一帧内不变：
         * 按 [geometryEpoch] 缓存，避免每次 draw 都重扫 n 个条目的整条祖先链（n 个表面即 n²·d）。
         */
        fun selfFeedback(): Boolean {
            if (feedbackStamp != geometryEpoch) {
                val view = source.coordinateView
                var inside = false
                if (!source.excludesSurfaces) {
                    for (i in 0 until entries.size) {
                        val candidate = entries[i]
                        if (!candidate.config.enabled) continue
                        var parent: View? = candidate.host.get()
                        while (parent != null) {
                            if (parent === view) { inside = true; break }
                            parent = parent.parent as? View
                        }
                        if (inside) break
                    }
                }
                feedback = inside; feedbackStamp = geometryEpoch
            }
            return feedback
        }
        /** 源的全局矩阵按帧只算一次：同一帧内多个表面的相对矩阵共用它，每个表面省掉一条祖先链。 */
        fun sourceGlobal(): FloatArray? {
            if (sourceGlobalStamp != geometryEpoch) {
                sourceGlobalOk = matrices.localToScreen(source.coordinateView, sourceGlobalValues)
                sourceGlobalStamp = geometryEpoch
            }
            return if (sourceGlobalOk) sourceGlobalValues else null
        }
        override fun onViewAttachedToWindow(v: View) { if (closed) return; observe(); dirty = true; sampler.resume() }
        override fun onViewDetachedFromWindow(v: View) {
            if (closed) return
            // A source Window disappearing invalidates all its targets, including Story dialog overlays.
            for (i in entries.size - 1 downTo 0) if (entries[i].group === this) remove(entries[i])
        }
        override fun onPreDraw(): Boolean {
            if (closed) return true
            refreshDensity()
            // 新的一帧：祖先关系与源全局矩阵的缓存全部作废（本回调在 layout 与滚动分发之后、draw 之前）。
            geometryEpoch++
            val content = source.coordinateView
            val versioned=source as? LumenVersionedContentSource
            var rootVersion=LumenSourceObservation.NO_VERSION
            if(versioned!=null){
                try {
                    val epoch=versioned.sourceEpoch;val version=versioned.contentVersion
                    rootVersion=version
                    require(epoch>=0L&&version>=0L)
                    if(declaredEpoch!=epoch){
                        declaredEpoch=epoch;timeline.sourceChanged();graphResult=sourceGraph(source,trackedSources);trackedEpochs=snapshotEpochs()
                        sampler.releaseAll();releaseGpu();dirty=true
                        entries.forEach {if(it.group===this){it.releaseGpu();it.resetState()}}
                    }
                    if(declaredVersion!=version){declaredVersion=version;timeline.contentChanged();dirty=true;sampler.invalidate()}
                }catch(error:Throwable){rethrowIfFatal(error);availability=LumenSourceAvailability.TEMPORARILY_UNAVAILABLE}
            }
            if(dependenciesChanged()){
                graphResult=sourceGraph(source,trackedSources);trackedEpochs=snapshotEpochs();timeline.sourceChanged()
                sampler.releaseAll();releaseGpu();dirty=true
                entries.forEach {if(it.group===this){it.releaseGpu();it.resetState()}}
            }
            availability=readAvailability(versioned,rootVersion)
            if(graphResult!=LumenSourceGraph.Result.VALID||availability!=LumenSourceAvailability.READY){
                if(!autoSuspended){
                    timeline.sourceChanged();sampler.suspend();releaseGpu();autoSuspended=true
                    entries.forEach {if(it.group===this){it.releaseGpu();it.resetState(LumenSurfaceFailure.NO_SOURCE)}}
                }
                return true
            }
            if (paused || memoryReleased || !options.enabled || !content.isAttachedToWindow ||
                options.autoPauseWhenHidden && !content.isShown || options.pauseWhenWindowUnfocused && !content.hasWindowFocus()) {
                if (!autoSuspended) { sampler.suspend(); releaseGpu(); for (i in 0 until entries.size) if (entries[i].group === this) entries[i].releaseGpu(); autoSuspended = true }
                return true
            }
            if (autoSuspended) { sampler.resume(); autoSuspended = false; dirty = true }
            if (failed) return true
            var interval = Long.MAX_VALUE
            var gpuScale = options.gpuScale
            var wanted = false
            for (i in 0 until entries.size) {
                val entry = entries[i]
                val host = entry.host.get() ?: continue
                if (entry.group !== this) continue
                if (entry.paintedAtZeroAlpha && entry.target.alpha > 0f) {
                    entry.paintedAtZeroAlpha = false
                    entry.invalidateFrame()
                }
                if (!entry.config.enabled || !entry.config.sampling.enabled ||
                    entry.config.material == LumenSurfaceMaterial.STATIC || entry.config.opacity == 0f) continue
                // A clear surface (zero backdrop weight) needs no content recording.
                if (!entry.needsBackdrop()) continue
                if(entry.enhanced()&&!entry.nodeCompatible())continue
                if (failure(host, entry) != LumenSurfaceFailure.NONE) { sampler.unregister(entry.target); entry.releaseGpu(); continue }
                // Wait for a successful draw on an actual hardware Canvas before retiring explicit capture.
                // Mixed groups still record once for their remaining explicit-source consumers.
                if (entry.nativeActive && entry.nativeEligible(host.isHardwareAccelerated)) {
                    sampler.unregister(entry.target)
                    continue
                }
                if (entry.nativeActive) entry.leaveNative()
                if (LumenSurfacePolicy.gpuAllowed(Build.VERSION.SDK_INT, entry.config.sampling.backend, true, entry.gpuFailed, blurCapable)) {
                    val pressure = effectivePressure(entry)
                    wanted = true
                    interval = minOf(interval, LumenThermalPolicy.adjustedMinIntervalMs(entry.config.sampling.minIntervalMs, pressure))
                    gpuScale = minOf(gpuScale, LumenThermalPolicy.adjustedGpuScale(options.gpuScale, pressure))
                }
            }
            if (!wanted) { releaseGpu(); return true }
            if (!dirty && (!observesViewInvalidations || !content.isDirty)) return true
            val now = System.nanoTime()
            if (lastRecording != 0L && (now - lastRecording) / 1_000_000 < interval) {
                // Reuse one trailing callback, rather than spin while the source is static.
                if (!trailingPosted) { trailingPosted = true; main.postDelayed(trailing, interval - (now - lastRecording) / 1_000_000) }
                return true
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    val current = capture ?: SurfaceCaptureApi31().also { capture = it }
                    val total = contentPixels()
                    val available = (options.maxGpuContentPixels - total + current.pixels).coerceAtLeast(0L).toInt()
                    timeline.requested(now)
                    val measuredStart=if(graphics.timingEnabled)System.nanoTime()else 0L
                    if (current.record(recorder, options, available, gpuScale)) {
                        budgetRejected = false; dirty = false; lastRecording = now; recordings++
                        graphics.contentRecorded(if(measuredStart!=0L)System.nanoTime()-measuredStart else 0L)
                        timeline.completed(timeline.epoch,timeline.contentVersion,now,System.nanoTime())
                        for (i in 0 until entries.size) {
                            val entry = entries[i]
                            if (entry.group === this && !entry.installsBackground &&
                                entry.stateBackend == LumenSurfaceBackend.STATIC && entry.stateFailure == LumenSurfaceFailure.FRAME_PENDING)
                                entry.invalidateFrame()
                        }
                        if (captureGeometry.update(content.width, content.height, current.recordedWidth,
                                current.recordedHeight, current.scaleX, current.scaleY)) {
                            // The proxy baked in inverse recording scale; unchanged content-only records share it.
                            for (i in 0 until entries.size) {
                                val entry = entries[i]
                                if (entry.group === this && entry.gpu != null &&
                                    entry.stateBackend == LumenSurfaceBackend.GPU && (!entry.installsBackground || entry.host.get()?.background === entry.drawable)) {
                                    entry.invalidateFrame()
                                }
                            }
                        } else if (FilteredLayerRefresh.required()) {
                            // API 31 composites the glass from a cached filtered image until the glass is re-recorded.
                            // A target inside the source (a source that excludes its surfaces) already redraws whenever
                            // it dirties the source; redrawing it from here would dirty the source on every record.
                            for (i in 0 until entries.size) {
                                val entry = entries[i]
                                if (entry.group === this && entry.gpu != null && entry.stateBackend == LumenSurfaceBackend.GPU &&
                                    (!entry.installsBackground || entry.host.get()?.background === entry.drawable)) {
                                    if (!isWithin(entry.host.get(), content)) entry.invalidateFrame()
                                    else if (source.excludesSurfaces && !observesViewInvalidations) entry.invalidateFrame()
                                }
                            }
                        }
                    }
                    else { budgetRejected = true; lastFailure = LumenSurfaceFailure.BUDGET_EXCEEDED }
                } catch (error: Throwable) { rethrowIfFatal(error, allowLinkageError = true); failed = true; releaseGpu(); lastFailure = LumenSurfaceFailure.GPU_FAILED }
            }
            return true
        }
        private var trailingPosted = false
        private val trailing = Runnable {
            trailingPosted = false
            if (!closed && !paused && !memoryReleased) {
                dirty = true
                for (i in 0 until entries.size) {
                    val entry = entries[i]
                    if (entry.group === this) entry.invalidateFrame()
                }
            }
        }
        fun releaseGpu() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) capture?.close()
            capture = null; dirty = true; budgetRejected = false
            captureGeometry.clear()
        }
        fun release() {
            main.removeCallbacks(trailing); trailingPosted = false
            timeline.sourceChanged(); releaseGpu(); sampler.suspend(); autoSuspended = true
        }
        fun close() {
            unobserve(); main.removeCallbacks(trailing)
            source.coordinateView.removeOnAttachStateChangeListener(this)
            releaseGpu(); sampler.close()
        }
    }

    private fun isWithin(view: View?, ancestor: View): Boolean {
        var current = view
        while (current != null) {
            if (current === ancestor) return true
            current = current.parent as? View
        }
        return false
    }

    private fun failure(host: View, entry: Entry): LumenSurfaceFailure {
        val group=entry.group?:return LumenSurfaceFailure.NO_SOURCE
        val source = group.source
        if(group.graphResult==LumenSourceGraph.Result.BUDGET_EXCEEDED)return LumenSurfaceFailure.BUDGET_EXCEEDED
        if(group.graphResult==LumenSourceGraph.Result.CYCLE)return LumenSurfaceFailure.SELF_FEEDBACK
        if(group.graphResult!=LumenSourceGraph.Result.VALID||group.availability!=LumenSourceAvailability.READY)return LumenSurfaceFailure.NO_SOURCE
        val view = source.coordinateView
        if (!entry.target.isAttachedToWindow || !view.isAttachedToWindow) return LumenSurfaceFailure.DETACHED
        if (options.autoPauseWhenHidden && (!entry.target.isShown || !view.isShown)) return LumenSurfaceFailure.HIDDEN
        if (host.windowToken == null || host.windowToken != view.windowToken) return LumenSurfaceFailure.DIFFERENT_WINDOW
        // 祖先关系一帧内不变：按组缓存判定，判定口径与逐条扫描完全一致（逐条扫描见 Group.selfFeedback）。
        if (!source.excludesSurfaces && group.selfFeedback()) return LumenSurfaceFailure.SELF_FEEDBACK
        if (entry.target.width <= 0 || entry.target.height <= 0 || view.width <= 0 || view.height <= 0) return LumenSurfaceFailure.INVALID_GEOMETRY
        return LumenSurfaceFailure.NONE
    }

    private inner class Entry(val id: Long, view: View, var config: LumenSurfaceOptions, val group: Group?,
        val target: LumenSurfaceTarget = ViewSurfaceTarget(view, matrices), val installsBackground: Boolean = true
    ) : View.OnAttachStateChangeListener {
        val host = WeakReference(view)
        /** 同一条目始终交回同一个句柄：重复 ensure 不再分配。 */
        val binding = LumenSurfaceBinding(this@LumenSurfaceSession, id)
        var original = if (installsBackground) view.background else null
        private val sourceGlobal = FloatArray(9)
        private val targetGlobal = FloatArray(9)
        private val relative = FloatArray(9)
        private val inverse = FloatArray(9)
        fun sourceToTarget(source: View, out: Matrix): Boolean {
            if (installsBackground) return host.get()?.let { matrices.sourceToTarget(source, it, out) } == true
            if (!matrices.localToScreen(source, sourceGlobal) || !target.localToScreen(targetGlobal) ||
                !SamplingMatrixMath.bitmapToTarget(sourceGlobal, targetGlobal, 1f, 1f, relative, inverse)) return false
            out.setValues(relative)
            return true
        }
        /**
         * 与 [sourceToTarget] 逐位相同的公式，但源的全局矩阵取自 [Group.sourceGlobal]（按组、按帧只算一次）：
         * 同一帧里每个表面只再走自己那条目标祖先链，省掉一条全链与根的 `getLocationOnScreen`。
         */
        fun sourceToTargetFromGroup(group: Group, out: Matrix): Boolean {
            val frameSourceGlobal = group.sourceGlobal() ?: return false
            if (installsBackground) return host.get()?.let { matrices.sourceToTarget(frameSourceGlobal, it, out) } == true
            if (!target.localToScreen(targetGlobal) ||
                !SamplingMatrixMath.bitmapToTarget(frameSourceGlobal, targetGlobal, 1f, 1f, relative, inverse)) return false
            out.setValues(relative)
            return true
        }
        var enhancements=LumenSurfaceEnhancements.DEFAULT
        val graphics=LumenGraphicsCounters()
        val frame=LumenSurfaceRenderState()
        val scrollGeometry = ScrollSamplingGeometry()
        val quality=LumenSurfaceQualityPolicy()
        var pressureHint=0f
        var direct: DirectSurfaceProgramApi33?=null
        // Composite acrylic applies its own luminosity recipe after the sampled backdrop.
        var preserveBackdropColors = false
        var nativeRequested = false
        var nativeActive = false
        var nativeFailed = false
        var nativeDraws = 0L
        var nativeBackdrop: RenderTargetBackdropHandle? = null
        private val nativeWindowPosition = IntArray(2)
        private val nativeRootPosition = IntArray(2)

        private fun nativeUntransformed(): Boolean {
            var current = host.get()
            while (current != null) {
                if (current.alpha != 1f || current.scaleX != 1f || current.scaleY != 1f ||
                    current.rotation != 0f || current.rotationX != 0f || current.rotationY != 0f ||
                    current.translationX % 1f != 0f || current.translationY % 1f != 0f ||
                    current.layerType != View.LAYER_TYPE_NONE || current.animation != null) return false
                current = current.parent as? View
            }
            return true
        }

        private fun nativeWithinWindow(): Boolean {
            val view = host.get() ?: return false
            if (view.scrollX != 0 || view.scrollY != 0) return false
            val root = view.rootView
            view.getLocationInWindow(nativeWindowPosition)
            root.getLocationInWindow(nativeRootPosition)
            val sampling = appearance.sampling
            val pad = (if (sampling.blurEnabled) sampling.blurRadiusDp * density * 2f else 0f).roundToInt() + 2
            return RenderTargetBackdropPolicy.windowContains(
                nativeWindowPosition[0] - nativeRootPosition[0], nativeWindowPosition[1] - nativeRootPosition[1],
                target.width, target.height, root.width, root.height, pad)
        }

        fun nativeEligible(hardwareCanvas: Boolean, alpha: Float = 1f): Boolean {
            if (!nativeRequested || nativeFailed || !hardwareCanvas ||
                Build.VERSION.SDK_INT < 37 || !RenderTargetBackdropApi37.isSupported()) return false
            val c = appearance
            return RenderTargetBackdropPolicy.eligible(
                requested = nativeRequested,
                sdkSupported = Build.VERSION.SDK_INT >= 37 && RenderTargetBackdropApi37.isSupported(),
                hardwareCanvas = hardwareCanvas,
                viewBackground = installsBackground && group?.source is ViewContentSource,
                frosted = c.material == LumenSurfaceMaterial.FROSTED,
                refraction = c.sampling.refractionEnabled && c.sampling.refractionStrength > 0f,
                fade = c.sampling.fadeEnabled,
                enhanced = enhanced(),
                preserveColors = preserveBackdropColors,
                prism = prism != null,
                fullOpacity = alpha == 1f && drawable.alpha == 255 && c.opacity == 1f && c.backdropOpacity == 1f &&
                    materialBackdrop == 1f && materialRadiusBackdrop == 1f && materialBlur == 1f,
                untransformed = nativeUntransformed() && nativeWithinWindow() && c.clipBackground && options.gpuScale == 1f,
                gpuAllowed = LumenSurfacePolicy.gpuAllowed(Build.VERSION.SDK_INT, c.sampling.backend,
                    c.enabled && c.sampling.enabled, gpuFailed, blurCapable),
                failed = nativeFailed
            )
        }

        fun releaseNative() {
            // A vendor cleanup failure must not stop the binding's ordinary fallback or teardown.
            if (Build.VERSION.SDK_INT >= 37) {
                try { nativeBackdrop?.close() } catch (error: Throwable) { rethrowIfFatal(error, allowLinkageError = true); nativeFailed = true }
            }
            nativeBackdrop = null
            nativeActive = false
        }

        fun leaveNative() {
            if (!nativeActive && nativeBackdrop == null) return
            releaseNative()
            gpuPixels = 0L
            group?.dirty = true
            // Restore explicit capture on the following pre-draw, including after a software Canvas draw.
            invalidateFrame()
        }
        /** Prism glass recipe for draw-only bindings; null keeps the surface material's chain. */
        var prism: PrismRecipe? = null
        var rawProfile=LumenRawSampleProfile(1f)
        var rawSampling=config.sampling
        var rawDetail: LumenDetailMode?=null
        fun applyDetail(detail: LumenDetailMode) {
            if(rawDetail==detail)return
            rawDetail=detail
            val q=enhancements.quality;val sampling=appearance.sampling
            val cap=if(q.enabled&&detail==LumenDetailMode.LOW)maxOf(1024,q.maxBitmapPixels/2)else q.maxBitmapPixels
            val interval=if(q.enabled)maxOf(sampling.minIntervalMs,q.bitmapIntervalMs,if(detail==LumenDetailMode.LOW)56L else 0L)else sampling.minIntervalMs
            rawSampling=sampling.copy(maxSoftwarePixels=minOf(sampling.maxSoftwarePixels,cap),minIntervalMs=interval)
        }
        var appearance=config
        /** Owner's Drawable alpha for the current draw-only draw (1 otherwise). */
        var drawAlpha = 1f
        var materialOpacity = 1f
        var materialLegibility = LumenMaterialLegibility.AUTO
        val materialFrame = MaterialOpacityFrame()
        var materialBackdrop = 1f
        var materialFill = 1f
        var materialEdge = 1f
        var materialShadow = 1f
        /** Radius fraction and its backdrop weight, for the GPU glass that switches blur levels (MATERIAL_OPACITY.md §13). */
        var materialBlur = 1f
        var materialRadiusBackdrop = 1f
        /** Optical channel weights forwarded from [MaterialOpacityFrame] for direct/refraction shaders. */
        var materialRefraction = 1f
        var materialSpecular = 1f
        var materialChromatic = 1f
        var materialSaturation = 1f
        fun needsBackdrop(): Boolean = maxOf(materialBackdrop, materialRadiusBackdrop) > MaterialOpacityPolicy.SAMPLING_EPSILON
        /** False while the material opacity is moving; the software sample then keeps its full radius. */
        var materialSettled = true
        /** Uptime of the last weight change; the settle runnable is posted once and re-arms itself (no per-frame post). */
        private var materialChangedAt = 0L
        private var settlePosted = false
        /** True when a live-sampling surface recorded static fallback at target.alpha <= 0f on a hardware Canvas. */
        var paintedAtZeroAlpha = false
        val materialSettle: Runnable = object : Runnable {
            override fun run() {
                settlePosted = false
                if (closed || detached || paused) return
                val wait = materialChangedAt + MaterialOpacityPolicy.SETTLE_MILLIS - SystemClock.uptimeMillis()
                if (wait > 0L) { settlePosted = true; main.postDelayed(this, wait); return }
                if (materialSettled) return
                materialSettled = true
                // Only a software sample (resample at the real radius) or pending warm-up needs a frame now.
                if (stateBackend == LumenSurfaceBackend.SOFTWARE || warmLevel > 0) invalidateFrame()
            }
        }
        fun markMaterialChanged() {
            materialSettled = false
            materialChangedAt = SystemClock.uptimeMillis()
            if (!settlePosted) { settlePosted = true; main.postDelayed(materialSettle, MaterialOpacityPolicy.SETTLE_MILLIS) }
        }
        /** Next blur level to pre-compile, counting down; 0 = nothing (never requested, or done). */
        var warmLevel = 0
        private var warmRequested = false
        val warmStep = Runnable { if (!closed && !detached && !paused) invalidateFrame() }
        fun requestWarm() {
            if (warmRequested) return
            warmRequested = true
            warmLevel = MaterialOpacityPolicy.BLUR_LEVELS - 1
            invalidateFrame()
        }
        /** Blur scale the software sample should carry now. */
        fun softwareBlurScale(): Float =
            if (!materialSettled || !appearance.sampling.blurEnabled) 1f else MaterialOpacityPolicy.settledBlurScale(materialBlur)
        /** Zero-alloc overrides driven by LumenSurfaceLegibilityController (NaN = use appearance defaults). */
        var tintOpacityOverride = Float.NaN
        var fallbackTintOpacityOverride = Float.NaN
        fun effectiveTintOpacity(): Float = if (tintOpacityOverride.isFinite()) tintOpacityOverride else appearance.tintOpacity
        fun effectiveFallbackTintOpacity(): Float = if (fallbackTintOpacityOverride.isFinite()) fallbackTintOpacityOverride else appearance.fallbackTintOpacity

        private fun clampUnit(value: Float): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else 1f
        fun applyMaterialWeights(backdrop: Float, fill: Float, edge: Float, shadow: Float, blur: Float = 1f,
            radiusBackdrop: Float = backdrop, refraction: Float = 1f, specular: Float = 1f,
            chromatic: Float = 1f, saturation: Float = 1f) {
            val b = clampUnit(backdrop); val f = clampUnit(fill); val e = clampUnit(edge); val s = clampUnit(shadow)
            val r = clampUnit(blur); val rb = clampUnit(radiusBackdrop)
            val ref = clampUnit(refraction); val spec = clampUnit(specular)
            val chrom = clampUnit(chromatic); val sat = clampUnit(saturation)
            if (b == materialBackdrop && f == materialFill && e == materialEdge && s == materialShadow &&
                r == materialBlur && rb == materialRadiusBackdrop &&
                ref == materialRefraction && spec == materialSpecular &&
                chrom == materialChromatic && sat == materialSaturation) return
            val wasSampling = needsBackdrop()
            materialBackdrop = b; materialFill = f; materialEdge = e; materialShadow = s
            materialBlur = r; materialRadiusBackdrop = rb
            materialRefraction = ref; materialSpecular = spec
            materialChromatic = chrom; materialSaturation = sat
            markMaterialChanged()
            if (wasSampling && !needsBackdrop()) group?.sampler?.unregister(target)
            else if (!wasSampling && needsBackdrop()) group?.dirty = true
            invalidateFrame()
        }
        fun resolveMaterialOpacity() {
            val kind = when (appearance.material) {
                LumenSurfaceMaterial.FROSTED -> MaterialKind.FROSTED
                LumenSurfaceMaterial.LIQUID -> MaterialKind.LIQUID
                LumenSurfaceMaterial.STATIC -> MaterialKind.PLAIN
            }
            val text = materialLegibility.carriesText(appearance.role)
            MaterialOpacityPolicy.resolve(kind, materialOpacity, text, enhancements.material.reduceTransparency, materialFrame)
            val f = materialFrame
            applyMaterialWeights(f.backdrop, f.fill, f.edge, f.shadow, f.blurRadius, f.radiusBackdrop,
                f.refraction, f.specular, f.chromatic, f.saturation)
        }
        val drawable = SurfaceDrawable(this)
        fun invalidateFrame(){drawable.invalidateSelf();target.invalidate()}
        var gpu: SurfaceCaptureApi31.Glass? = null
        var lenses: SurfaceCaptureApi31.LensCache? = null
        var detached = false
        val visibleRegion = Rect()
        val shapeBounds=RectF();val requiredBounds=RectF();val recordedBounds=RectF();val materializedBounds=RectF();val outputBounds=RectF()
        val regionMatrix=Matrix()
        fun updateRegions(view: View) {
            val w=target.width.toFloat();val h=target.height.toFloat();val f=frame
            shapeBounds.set(if(f.customShape)f.shapeA[0]else 0f,if(f.customShape)f.shapeA[1]else 0f,
                if(f.customShape)f.shapeA[0]+f.shapeA[2]else w,if(f.customShape)f.shapeA[1]+f.shapeA[3]else h)
            if(enhancements.geometry.fusionEnabled&&f.secondShape&&!enhancements.material.reduceMotion){
                shapeBounds.union(f.shapeB[0],f.shapeB[1],f.shapeB[0]+f.shapeB[2],f.shapeB[1]+f.shapeB[3])
                val fusion=enhancements.geometry.fusionRadiusDp*density/4f;shapeBounds.inset(-fusion,-fusion)
            }
            outputBounds.set(0f,0f,w,h)
            val c=appearance
            val pad=if(enhanced()&&!nodeCompatible())rawProfile.haloDp*density else maxOf(if(c.sampling.refractionEnabled)20f*c.sampling.refractionStrength else 0f,
                if(c.sampling.blurEnabled)c.sampling.blurRadiusDp*2f else 0f)*density+2f
            requiredBounds.set(-pad,-pad,w+pad,h+pad)
            recordedBounds.setEmpty();materializedBounds.setEmpty()
            val g=group?:return
            if(g.sampler.samplingBounds(target,recordedBounds,materializedBounds))return
            if(Build.VERSION.SDK_INT>=31&&g.capture?.recorded==true&&stateBackend==LumenSurfaceBackend.GPU){
                val source=g.source.coordinateView;recordedBounds.set(0f,0f,source.width.toFloat(),source.height.toFloat())
                // Legacy RenderNode is materialized at its outline, leaving the padded recording outside this rectangle.
                materializedBounds.set(pad,pad,pad+w,pad+h)
            }
        }
        var gpuPixels = 0L
        var gpuFailed = false
        var first = false
        var stateBackend = LumenSurfaceBackend.STATIC
        var stateFailure = LumenSurfaceFailure.NONE
        var backendListener: ((LumenSurfaceBackend) -> Unit)? = null
        private var reportedBackend: LumenSurfaceBackend? = null
        fun resetReportedBackend() { reportedBackend = null }
        var eventFirst = false
        var pending = false
        val dispatch = Runnable {
            pending = false
            if (!closed && entries.contains(this)) {
                val initial = eventFirst; eventFirst = false
                if (options.diagnosticsEnabled) {
                    try { listener?.onSurfaceState(id, stateBackend, stateFailure, initial) }
                    catch (error: Throwable) { rethrowIfFatal(error); lastFailure = LumenSurfaceFailure.CALLBACK_FAILED }
                }
                val observer = backendListener
                if (observer != null && reportedBackend != stateBackend) {
                    reportedBackend = stateBackend
                    try { observer.invoke(stateBackend) }
                    catch (error: Throwable) { rethrowIfFatal(error); lastFailure = LumenSurfaceFailure.CALLBACK_FAILED }
                }
            }
        }
        fun install() {
            if (!installsBackground) { resetState(); invalidateFrame(); return }
            val view = host.get() ?: return
            if (config.enabled && options.enabled) {
                if (view.background !== drawable) original = view.background
                replaceBackground(view, drawable)
            } else if (view.background === drawable) {
                replaceBackground(view, original); group?.sampler?.unregister(target)
            }
            resetState()
            view.invalidate()
        }
        fun releaseGpu() {
            releaseNative()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) gpu?.close()
            if(Build.VERSION.SDK_INT>=33)direct?.close()
            direct=null
            gpu = null; gpuPixels = 0L
        }
        fun enhanced(): Boolean {
            return frame.customShape||advancedEffects()
        }
        // One rounded rectangle can use the current content node throughout a shape animation.
        // Switching it to an asynchronous bitmap introduces a fallback/stale first frame.
        fun nodeCompatible(): Boolean = !frame.secondShape&&!advancedEffects()
        private fun advancedEffects(): Boolean {
            val e=enhancements
            return e.geometry.cornersEnabled||e.geometry.fusionEnabled||e.geometry.shadowEnabled||e.press.enabled||e.press.rippleEnabled||
                e.light.enabled||e.progressiveBlur.enabled||e.material.intent!=LumenMaterialIntent.UNCHANGED||e.material.reduceTransparency||
                e.material.normalizeBySize||e.material.saturation!=1f
        }
        fun rebuild() {
            appearance=LumenMaterialRecipe.resolve(config,enhancements.material,palette)
            val requirements=LumenSurfaceEffectFactory.requirements(appearance,enhancements)
            val softwareBlur=if(appearance.sampling.blurEnabled)appearance.sampling.softwareBlurRadiusDp else 0f
            rawProfile=LumenRawSampleProfile(requirements.haloDp,requirements.weakBlurDp,
                if(!enhancements.progressiveBlur.enabled&&softwareBlur!=null)softwareBlur else requirements.strongBlurDp)
            rawDetail=null;applyDetail(if(enhancements.quality.enabled)enhancements.quality.mode else LumenDetailMode.HIGH)
            val keep=if(enhanced()&&appearance.sampling.enabled&&appearance.material!=LumenSurfaceMaterial.STATIC)direct else null
            if(keep!=null)direct=null
            releaseGpu();direct=keep;drawable.configure();resetState();group?.dirty=true
            group?.sampler?.unregister(target)
            if (installsBackground) host.get()?.invalidateOutline()
            invalidateFrame()
        }
        fun resetState(reason: LumenSurfaceFailure = LumenSurfaceFailure.FRAME_PENDING) {
            val dynamic = options.enabled && appearance.enabled && appearance.opacity > 0f && appearance.sampling.enabled &&
                appearance.material != LumenSurfaceMaterial.STATIC && appearance.sampling.backend != LumenSurfaceBackend.STATIC
            val failure = if (!dynamic) LumenSurfaceFailure.NONE else when {
                paused -> LumenSurfaceFailure.PAUSED
                memoryReleased -> LumenSurfaceFailure.MEMORY_PRESSURE
                group!=null&&group.graphResult==LumenSourceGraph.Result.CYCLE -> LumenSurfaceFailure.SELF_FEEDBACK
                group!=null&&group.graphResult==LumenSourceGraph.Result.BUDGET_EXCEEDED -> LumenSurfaceFailure.BUDGET_EXCEEDED
                group!=null&&(group.graphResult!=LumenSourceGraph.Result.VALID||group.availability!=LumenSourceAvailability.READY) -> LumenSurfaceFailure.NO_SOURCE
                else -> reason
            }
            report(LumenSurfaceBackend.STATIC, failure, false)
        }
        fun report(backend: LumenSurfaceBackend, reason: LumenSurfaceFailure, visible: Boolean) {
            val initial = visible && !first && target.isShown && target.isAttachedToWindow &&
                host.get()?.getGlobalVisibleRect(visibleRegion) == true
            if (initial) { first = true; firstDraws++; eventFirst = true }
            val backendChanged = backend != stateBackend
            val changed = backendChanged || reason != stateFailure || initial
            stateBackend = backend; stateFailure = reason; lastFailure = reason
            if ((options.diagnosticsEnabled && changed) || (backendListener != null && (backendChanged || reportedBackend == null))) {
                if (!pending) { pending = true; main.post(dispatch) }
            }
        }
        /**
         * 目标侧采样几何的**跨帧**快照（不参与 [Group.sourceGlobal] 那种按帧缓存）：源→目标的相对矩阵加目标
         * 尺寸一起决定软件采样的取样区与输出缓冲（见 LiveBackdropSampler.prepare）。目标自身重新布局、被祖先
         * 带着移动、或单纯改了尺寸时，源既不变脏也不改 scrollX/Y，源侧快照拦不住；这里不补回采样器重采，
         * 软件后端就会继续把旧位置采到的纹理铺到新位置上（API 27 上玻璃停在前一位置的像素）。
         */
        private val markGeometry = ScrollSamplingGeometry()
        private val markMatrix = Matrix()
        private val markValues = FloatArray(9)
        private var markWidth = -1
        private var markHeight = -1
        /**
         * 源全局矩阵由调用方算好（窗口监听里每组只算一次），这里只再走目标自己那条祖先链并登记本轮快照。
         * 公式与 [sourceToTarget] 逐位相同；求值失败（未挂窗/非有限矩阵）时保守判成「变了」。
         */
        fun markTargetMoved(frameSourceGlobal: FloatArray): Boolean {
            val c = appearance
            if (!c.enabled || !c.sampling.enabled || c.material == LumenSurfaceMaterial.STATIC ||
                c.sampling.backend == LumenSurfaceBackend.STATIC || c.opacity == 0f || !needsBackdrop()) return false
            if (!target.isAttachedToWindow) return false
            val view = host.get() ?: return false
            val resolved = if (installsBackground) matrices.sourceToTarget(frameSourceGlobal, view, markMatrix)
                else matrices.sourceToTarget(frameSourceGlobal, target, markMatrix)
            if (resolved) markMatrix.getValues(markValues)
            val moved = !resolved || markGeometry.needsRefresh(markValues) ||
                target.width != markWidth || target.height != markHeight
            if (resolved) { markGeometry.record(markValues); markWidth = target.width; markHeight = target.height }
            return moved
        }
        override fun onViewAttachedToWindow(v: View) { group?.dirty = true }
        override fun onViewDetachedFromWindow(v: View) { if (!closed) remove(this) }
    }

    private inner class SurfaceDrawable(val entry: Entry) : Drawable(), MaterialOpacityDrawable {
        override fun setMaterialOpacity(value: Float, legibility: LumenMaterialLegibility) {
            this@LumenSurfaceSession.setMaterialOpacity(entry.id, value, legibility)
        }
        override fun materialOpacity(): Float = entry.materialOpacity
        override fun effectiveMaterialOpacity(): Float = entry.materialFrame.effective

        private val nodeBounds = Rect()
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val rectangle = RectF()
        private val clip = Path()
        private val sampleMatrix = Matrix()
        private val scrollGeometryValues = FloatArray(9)
        private val gradientMatrix = Matrix()
        private val shapeA=Path();private val shapeB=Path();private val cornerValues=FloatArray(4);private val pathRadii=FloatArray(8)
        private val rawMatrix=Matrix();private val rawPaint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val rawSnapshot = LiveBackdropSampler.RawSampleSnapshot()
        private val boundsPaint=Paint(Paint.ANTI_ALIAS_FLAG).apply {style=Paint.Style.STROKE}
        private var alphaValue = 255
        private var gradient: Shader? = null
        private var edgeGradient: Shader? = null
        private var colorAlpha = 255
        private var edgeAlpha = 70
        private var clipLeft = Int.MIN_VALUE
        private var clipTop = Int.MIN_VALUE
        private var clipRight = Int.MIN_VALUE
        private var clipBottom = Int.MIN_VALUE
        private var clipRadius = Float.NaN
        private var epValid = false
        private var epAx = 0f; private var epAy = 0f; private var epAw = 0f; private var epAh = 0f
        private var epSecond = false
        private var epBx = 0f; private var epBy = 0f; private var epBw = 0f; private var epBh = 0f
        private var epTl = 0f; private var epTr = 0f; private var epBr = 0f; private var epBl = 0f
        init { configure() }
        fun configure() {
            val c = entry.appearance
            val color = c.color ?: palette.surface
            colorAlpha = Color.alpha(color)
            fill.color = ColorUtils.setAlphaComponent(color, 255)
            edgeAlpha = ((c.edgeTopColor?.let(Color::alpha) ?: 70) * c.edgeIntensity).roundToInt().coerceIn(0, 255)
            edge.color = ColorUtils.setAlphaComponent(c.edgeTopColor ?: palette.primary, 255)
            val edgeTop = ColorUtils.setAlphaComponent(edge.color, edgeAlpha)
            val edgeBottom = c.edgeBottomColor?.let {
                ColorUtils.setAlphaComponent(it, (Color.alpha(it) * c.edgeIntensity).roundToInt().coerceIn(0, 255))
            } ?: edgeTop
            edge.strokeWidth = c.edgeWidthDp * density
            gradient = null; edgeGradient = null
            if (c.edgeTopColor != null || c.edgeBottomColor != null)
                edgeGradient = LinearGradient(0f, 0f, 0f, 1f, edgeTop, edgeBottom, Shader.TileMode.CLAMP)
            if (c.sampling.fadeEnabled) {
                fun mask(base: Int, end: Int = base): Shader {
                    val colors = IntArray(33)
                    val stops = FloatArray(33)
                    for (i in colors.indices) {
                        val t = i / 32f; stops[i] = t
                        val weight = LumenSurfacePolicy.fade(t, c.sampling.fadeHold, c.sampling.fadeEnd,
                            c.sampling.fadeDirection == LumenSurfaceFadeDirection.BOTTOM_TO_TOP, c.sampling.fadeCurve)
                        val color = ColorUtils.blendARGB(base, end, t)
                        colors[i] = ColorUtils.setAlphaComponent(color, (Color.alpha(color) * weight).roundToInt())
                    }
                    return LinearGradient(0f, 0f, 0f, 1f, colors, stops, Shader.TileMode.CLAMP)
                }
                // Bake full colorAlpha * fade weight once; live/static/legibility tintOpacity scales via fill.alpha with zero allocations.
                gradient = mask(ColorUtils.setAlphaComponent(color, colorAlpha))
                edgeGradient = mask(edgeTop, edgeBottom)
            }
            fill.shader = gradient; edge.shader = edgeGradient
            epValid = false
            onBoundsChange(bounds)
        }
        override fun onBoundsChange(bounds: Rect) {
            rectangle.set(bounds)
            val r = entry.appearance.radiusDp * density
            if (clipLeft != bounds.left || clipTop != bounds.top || clipRight != bounds.right ||
                clipBottom != bounds.bottom || clipRadius != r
            ) {
                clip.rewind(); clip.addRoundRect(rectangle, r, r, Path.Direction.CW)
                clipLeft = bounds.left; clipTop = bounds.top; clipRight = bounds.right; clipBottom = bounds.bottom; clipRadius = r
            }
            gradientMatrix.setScale(1f, bounds.height().coerceAtLeast(1).toFloat())
            gradientMatrix.postTranslate(bounds.left.toFloat(), bounds.top.toFloat())
            gradient?.setLocalMatrix(gradientMatrix); edgeGradient?.setLocalMatrix(gradientMatrix)
        }
        override fun draw(canvas: Canvas) {
            val host = entry.host.get() ?: return
            val c = entry.appearance
            if (recordingDepth > 0 || closed || entry.detached || !options.enabled || !c.enabled || c.opacity == 0f || alphaValue == 0 || bounds.isEmpty) return
            val hiddenTarget = entry.target.alpha <= 0f
            // Software canvases do not defer View.alpha to RenderNode: skip drawing completely to avoid ghosts.
            // Hardware canvases still record static fallback so subsequent View.animate().alpha(1f) fades in cleanly.
            if (hiddenTarget && !canvas.isHardwareAccelerated) return
            val liveConfigured = c.sampling.enabled && c.material != LumenSurfaceMaterial.STATIC && c.sampling.backend != LumenSurfaceBackend.STATIC
            entry.paintedAtZeroAlpha = hiddenTarget && liveConfigured
            var reason = when { !liveConfigured -> LumenSurfaceFailure.NONE; paused -> LumenSurfaceFailure.PAUSED; memoryReleased -> LumenSurfaceFailure.MEMORY_PRESSURE; else -> failure(host, entry) }
            var backend = LumenSurfaceBackend.STATIC
            val alpha = c.opacity * alphaValue / 255f * entry.drawAlpha
            val backdropAlpha = alpha * c.backdropOpacity * entry.materialBackdrop
            val nativeOk = !hiddenTarget && reason == LumenSurfaceFailure.NONE && entry.nativeEligible(canvas.isHardwareAccelerated, alpha)
            if (!nativeOk) entry.leaveNative()
            var visibleEffect = false
            var enhancedPainted=false
            var enhancedPathReady=false
            var enhancedClipped=false
            var sampleGeometryReady = false
            val save = canvas.save()
            if (c.clipBackground) {
                if(entry.enhanced()&&entry.nodeCompatible()){
                    configureEnhancedPath(c,host);enhancedPathReady=true;canvas.clipPath(shapeA);enhancedClipped=true
                } else if(!entry.enhanced())canvas.clipPath(clip)
            }
            try {
                if (!hiddenTarget && reason == LumenSurfaceFailure.NONE && c.sampling.enabled && c.material != LumenSurfaceMaterial.STATIC &&
                    c.sampling.backend != LumenSurfaceBackend.STATIC && entry.needsBackdrop()) {
                    val group = entry.group!!
                    if (group.failed) reason = LumenSurfaceFailure.GPU_FAILED
                    else if (group.budgetRejected) reason = LumenSurfaceFailure.BUDGET_EXCEEDED
                    val content = group.source.coordinateView
                    if (options.pauseWhenWindowUnfocused && !content.hasWindowFocus()) reason = LumenSurfaceFailure.PAUSED
                    else if(entry.enhanced()&&!entry.nodeCompatible()) {
                        val effectiveP = effectivePressure(entry)
                        val detail=entry.quality.update(effectiveP,if(entry.frame.manualClock)entry.frame.frameNanos else System.nanoTime(),entry.enhancements.quality)
                        entry.applyDetail(detail)
                        val q=entry.enhancements.quality
                        val execution=bounds.width().toLong()*bounds.height()
                        if(execution>q.maxExecutionPixels||execution+surfacePixels()-entry.gpuPixels>options.maxGpuSurfacePixels||
                            maxOf(bounds.width(),bounds.height())>options.maxGpuDimension||entry.enhancements.progressiveBlur.enabled&&bounds.height()/density>entry.enhancements.progressiveBlur.maxBandHeightDp)reason=LumenSurfaceFailure.BUDGET_EXCEEDED
                        else if(LumenSurfacePolicy.softwareAllowed(c.sampling)) {
                            group.sampler.registerRaw(entry.target,entry.rawSampling,entry.rawProfile)
                            group.sampler.setQualityPressure(entry.target, effectiveP)
                            if(group.sampler.readRaw(entry.target,rawSnapshot)){
                                val clear=rawSnapshot.clear!!
                                val weak=rawSnapshot.weak?:clear
                                val strong=rawSnapshot.strong?:clear
                                val rawScale=rawSnapshot.scale;val rawMargin=rawSnapshot.margin
                                val rawWidth=rawSnapshot.width;val rawHeight=rawSnapshot.height
                                rawSnapshot.clear()
                                if(Build.VERSION.SDK_INT>=33&&canvas.isHardwareAccelerated&&!entry.gpuFailed&&LumenSurfaceEffectFactory.plan(Build.VERSION.SDK_INT,c,true)==LumenSurfaceEffectFactory.Plan.DIRECT_BITMAP){
                                    try {
                                        val program=entry.direct?:LumenSurfaceEffectFactory.direct(entry.graphics).also {entry.direct=it}
                                        entry.frame.rtl=entry.target.layoutDirection==View.LAYOUT_DIRECTION_RTL
                                        updateNormalTransform(host)
                                        enhancedPainted=program.draw(canvas,rectangle,c,entry.enhancements,entry.frame,palette,density,clear,
                                            weak,strong,
                                            rawScale,rawMargin,rawWidth,rawHeight,alpha,detail,
                                            // The shader thins the blur itself, so it takes the radius-path weight.
                                            if(entry.appearance.sampling.blurEnabled)entry.materialRadiusBackdrop else entry.materialBackdrop,
                                            entry.materialFill,entry.materialEdge,entry.materialShadow,entry.materialBlur,
                                            entry.effectiveTintOpacity())
                                        if(enhancedPainted){entry.gpuPixels=execution;backend=LumenSurfaceBackend.GPU;gpuDraws++}
                                    }catch(error:Throwable){rethrowIfFatal(error,allowLinkageError=true);entry.gpuFailed=true;entry.direct?.discard();entry.direct=null;reason=LumenSurfaceFailure.GPU_FAILED}
                                }
                                if(!enhancedPainted){
                                    if(!enhancedPathReady){configureEnhancedPath(c,host);enhancedPathReady=true}
                                    if(!enhancedClipped){canvas.clipPath(shapeA);enhancedClipped=true}
                                    rawMatrix.setScale(rawScale,rawScale)
                                    rawMatrix.postTranslate(-rawMargin,-rawMargin)
                                    strong.setLocalMatrix(rawMatrix);rawPaint.shader=strong;rawPaint.alpha=(255*alpha*c.backdropOpacity*entry.materialBackdrop).roundToInt()
                                    canvas.drawRect(rectangle,rawPaint);backend=LumenSurfaceBackend.SOFTWARE;softwareDraws++
                                }
                            } else reason=if(group.sampler.hasFailed)LumenSurfaceFailure.SOFTWARE_FAILED else if(group.sampler.budgetRejected)LumenSurfaceFailure.BUDGET_EXCEEDED else LumenSurfaceFailure.FRAME_PENDING
                        } else reason=LumenSurfaceFailure.GPU_UNAVAILABLE
                    }
                    else {
                        if (reason == LumenSurfaceFailure.NONE && nativeOk &&
                            Build.VERSION.SDK_INT >= 37) {
                            val pad = (if (c.sampling.blurEnabled) c.sampling.blurRadiusDp * density * 2f else 0f).roundToInt() + 2
                            val width = bounds.width().toLong() + 2L * pad
                            val height = bounds.height().toLong() + 2L * pad
                            val pixels = width * height
                            if (pixels + surfacePixels() - entry.gpuPixels <= options.maxGpuSurfacePixels &&
                                (!entry.enhancements.quality.enabled || pixels <= entry.enhancements.quality.maxExecutionPixels) &&
                                width <= options.maxGpuDimension && height <= options.maxGpuDimension) {
                                try {
                                    val native = entry.nativeBackdrop ?: RenderTargetBackdropApi37(density, c.sampling, entry.graphics)
                                        .also { entry.nativeBackdrop = it }
                                    if (native.draw(canvas, bounds, c.radiusDp * density)) {
                                        entry.gpu?.close(); entry.gpu = null
                                        entry.nativeActive = true; entry.nativeDraws++; entry.gpuPixels = pixels
                                        backend = LumenSurfaceBackend.GPU; gpuDraws++
                                        group.sampler.unregister(entry.target)
                                    } else {
                                        entry.nativeFailed = true; entry.leaveNative()
                                    }
                                } catch (error: Throwable) {
                                    rethrowIfFatal(error, allowLinkageError = true)
                                    entry.nativeFailed = true; entry.leaveNative()
                                }
                            }
                        }
                        if (!entry.nativeActive || backend != LumenSurfaceBackend.GPU) entry.leaveNative()
                        if (c.sampling.backend != LumenSurfaceBackend.SOFTWARE &&
                            (!canvas.isHardwareAccelerated || Build.VERSION.SDK_INT < 31)) reason = LumenSurfaceFailure.GPU_UNAVAILABLE
                        if (backend != LumenSurfaceBackend.GPU && canvas.isHardwareAccelerated && LumenSurfacePolicy.gpuAllowed(Build.VERSION.SDK_INT, c.sampling.backend, true, entry.gpuFailed || group.failed, blurCapable) &&
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && group.capture?.recorded == true) {
                            try {
                                if (entry.sourceToTargetFromGroup(group, sampleMatrix)) {
                                    sampleGeometryReady = true
                                    // SurfaceCapture.draw pre-scales sampleMatrix in place; keep the pure relative map.
                                    sampleMatrix.getValues(scrollGeometryValues)
                                    nodeBounds.set(bounds)
                                    if(entry.frame.customShape){
                                        val shape=entry.frame.shapeA
                                        nodeBounds.set(shape[0].roundToInt(),shape[1].roundToInt(),
                                            (shape[0]+shape[2]).roundToInt(),(shape[1]+shape[3]).roundToInt())
                                        if(nodeBounds.width()<1)nodeBounds.right=nodeBounds.left+1
                                        if(nodeBounds.height()<1)nodeBounds.bottom=nodeBounds.top+1
                                    }
                                    val blur=if(c.sampling.blurEnabled)c.sampling.blurRadiusDp else 0f
                                    val pad = entry.prism?.let { PrismPolicy.paddingPx(it, density) }
                                        ?: ((maxOf(20f * c.sampling.refractionStrength, blur * 2f) * density).roundToInt() + 2)
                                    val nodeW = nodeBounds.width().toLong() + 2L * pad
                                    val nodeH = nodeBounds.height().toLong() + 2L * pad
                                    val area = nodeW * nodeH
                                    val pixels = area
                                    val allocated = surfacePixels() - entry.gpuPixels
                                    if (pixels + allocated > options.maxGpuSurfacePixels || entry.enhancements.quality.enabled&&pixels>entry.enhancements.quality.maxExecutionPixels ||
                                        nodeW > options.maxGpuDimension || nodeH > options.maxGpuDimension) {
                                        reason = LumenSurfaceFailure.BUDGET_EXCEEDED
                                    } else {
                                    entry.gpuPixels = pixels
                                    val glass = entry.gpu ?: SurfaceCaptureApi31.Glass(c, density, ColorUtils.calculateLuminance(palette.background) < .5, entry.lenses ?: SurfaceCaptureApi31.LensCache().also { entry.lenses = it },entry.graphics,
                                        preserveBackdropColors = entry.preserveBackdropColors, prism = entry.prism).also { entry.gpu = it }
                                    // The node glass changes its blur radius by level, so its sample stays opaque until the
                                    // last tenth instead of cross-fading a full-radius blur over the content.
                                    val level = MaterialOpacityPolicy.blurLevel(entry.materialBlur)
                                    val gpuAlpha = if (glass.blurControllable) alpha * c.backdropOpacity * entry.materialRadiusBackdrop
                                        else backdropAlpha
                                    group.capture!!.draw(glass, canvas, nodeBounds, c.radiusDp * density, sampleMatrix, gpuAlpha, level)
                                    // Idle and requested: compile one more blur level per frame, then stop for good.
                                    if (entry.warmLevel > 0 && entry.materialSettled && glass.blurControllable) {
                                        sampleMatrix.setValues(scrollGeometryValues)
                                        group.capture!!.drawWarm(glass, canvas, nodeBounds, c.radiusDp * density, sampleMatrix, entry.warmLevel)
                                        entry.warmLevel--
                                        if (entry.warmLevel > 0) main.post(entry.warmStep) else glass.renderer.endWarm()
                                    }
                                    backend = LumenSurfaceBackend.GPU; gpuDraws++; group.sampler.unregister(entry.target)
                                    }
                                } else reason = LumenSurfaceFailure.INVALID_GEOMETRY
                            } catch (error: Throwable) { rethrowIfFatal(error, allowLinkageError = true); entry.gpuFailed = true; entry.releaseGpu(); reason = LumenSurfaceFailure.GPU_FAILED }
                        }
                        if (backend != LumenSurfaceBackend.GPU && LumenSurfacePolicy.softwareAllowed(c.sampling)) {
                            group.sampler.register(entry.target, c.sampling, preserveBackdropColors = entry.preserveBackdropColors)
                            group.sampler.setQualityPressure(entry.target, effectivePressure(entry))
                            // Settled: resample once at the real radius; once that sample is on screen it stays opaque
                            // (radius weight) instead of cross-fading the full-radius blur.
                            val wantedScale = entry.softwareBlurScale()
                            group.sampler.setBlurScale(entry.target, wantedScale)
                            val thinned = wantedScale < 1f && group.sampler.publishedBlurScale(entry.target) == wantedScale
                            // Same evaluation order as before material opacity, so a weight of 1 keeps the exact alpha.
                            val softwareAlpha = (255 * alpha * c.backdropOpacity *
                                (if (thinned) entry.materialRadiusBackdrop else entry.materialBackdrop)).roundToInt()
                            if (group.sampler.draw(canvas, rectangle, c.radiusDp * density, entry.target, softwareAlpha)) {
                                backend = LumenSurfaceBackend.SOFTWARE; softwareDraws++
                            } else if (group.sampler.hasFailed) reason = LumenSurfaceFailure.SOFTWARE_FAILED
                            else if (group.sampler.budgetRejected) reason = LumenSurfaceFailure.BUDGET_EXCEEDED
                            else if (reason == LumenSurfaceFailure.NONE) reason = LumenSurfaceFailure.FRAME_PENDING
                        }
                    }
                }
                // A clear (zero backdrop weight) dynamic surface is intentionally unsampled, not pending.
                val clearGlass = !entry.needsBackdrop() && liveConfigured
                if (!hiddenTarget && backend == LumenSurfaceBackend.STATIC) {
                    staticDraws++
                    if (reason == LumenSurfaceFailure.NONE && c.sampling.enabled && c.material != LumenSurfaceMaterial.STATIC &&
                        c.sampling.backend != LumenSurfaceBackend.STATIC && !clearGlass) reason = LumenSurfaceFailure.FRAME_PENDING
                }
                // The static fallback stands in for the backdrop, so it thins out with the backdrop weight.
                // At full backdrop weight it is exactly the fallback tint (a + (b - a) is not always b in floats).
                val liveTint = entry.effectiveTintOpacity()
                val fallbackTint = entry.effectiveFallbackTintOpacity()
                val tint = (if (!c.tintEnabled) 0f else if (backend == LumenSurfaceBackend.STATIC)
                    (if (entry.materialBackdrop >= 1f) fallbackTint
                        else liveTint + (fallbackTint - liveTint) * entry.materialBackdrop)
                    else liveTint) * entry.materialFill
                visibleEffect = backend != LumenSurfaceBackend.STATIC || c.tintEnabled && tint > 0f && colorAlpha > 0 ||
                    c.edgeEnabled && c.edgeWidthDp > 0f && edgeAlpha > 0
                // Static fallback deliberately remains readable; opacity affects background only.
                if(!enhancedPainted){
                val useRoundRect = !entry.enhanced() || (entry.frame.customShape && !entry.frame.secondShape && !entry.enhancements.geometry.cornersEnabled)
                if(entry.enhanced() && !useRoundRect){
                    if(!enhancedPathReady){configureEnhancedPath(c,host);enhancedPathReady=true}
                    if(c.clipBackground && !enhancedClipped){canvas.clipPath(shapeA);enhancedClipped=true}
                }
                fill.shader = gradient
                fill.alpha = if (fill.shader != null) (if (c.tintEnabled) 255f * tint * alpha else 0f).roundToInt().coerceIn(0, 255) else
                    (colorAlpha * tint * alpha).roundToInt().coerceIn(0, 255)
                if (useRoundRect) {
                    if (entry.frame.customShape) {
                        val s = entry.frame.shapeA
                        rectangle.set(s[0], s[1], s[0] + s[2], s[1] + s[3])
                    }
                    val r = c.radiusDp * density
                    canvas.drawRoundRect(rectangle, r, r, fill)
                    if (c.edgeEnabled && c.edgeWidthDp > 0f) {
                        edge.alpha = ((if (edgeGradient != null) 255 else edgeAlpha) * alpha * entry.materialEdge).roundToInt().coerceIn(0, 255)
                        canvas.drawRoundRect(rectangle, r, r, edge)
                    }
                    if (entry.frame.customShape) rectangle.set(bounds)
                } else {
                    canvas.drawPath(shapeA, fill)
                    if (c.edgeEnabled && c.edgeWidthDp > 0f) {
                        edge.alpha = ((if (edgeGradient != null) 255 else edgeAlpha) * alpha * entry.materialEdge).roundToInt().coerceIn(0, 255)
                        canvas.drawPath(shapeA, edge)
                    }
                }
                }
            } finally { canvas.restoreToCount(save) }
            if(entry.enhancements.debug.drawSamplingBounds){
                entry.updateRegions(host)
                boundsPaint.strokeWidth=entry.enhancements.debug.boundsLineWidthDp*density
                fun drawRegion(rect: RectF,color: Int){boundsPaint.color=color;boundsPaint.alpha=(entry.enhancements.debug.boundsOpacity*255).roundToInt();canvas.drawRect(rect,boundsPaint)}
                drawRegion(entry.shapeBounds,Color.GREEN);drawRegion(entry.requiredBounds,Color.RED)
                val g=entry.group
                if(g!=null&&entry.sourceToTarget(g.source.coordinateView,entry.regionMatrix)){
                    entry.regionMatrix.mapRect(rectangle,entry.recordedBounds);drawRegion(rectangle,Color.MAGENTA)
                }
                rectangle.set(entry.materializedBounds)
                if(entry.enhanced()&&!entry.nodeCompatible()&&g!=null){val scale=g.sampler.rawScale(entry.target);val margin=g.sampler.rawMargin(entry.target);rectangle.set(rectangle.left*scale-margin,rectangle.top*scale-margin,rectangle.right*scale-margin,rectangle.bottom*scale-margin)}
                else if(entry.stateBackend==LumenSurfaceBackend.GPU){val pad=entry.requiredBounds.left;rectangle.offset(pad,pad)}
                drawRegion(rectangle,Color.CYAN);drawRegion(entry.outputBounds,Color.BLUE);rectangle.set(bounds)
            }
            if (!hiddenTarget) {
                entry.report(backend, reason, (canvas.isHardwareAccelerated || !host.isHardwareAccelerated) && visibleEffect && entry.target.isShown && entry.target.isAttachedToWindow && alpha > 0f)
                if (canvas.isHardwareAccelerated && backend != LumenSurfaceBackend.STATIC && visibleEffect &&
                    entry.target.isShown && entry.target.isAttachedToWindow && alpha > 0f) {
                    val group = entry.group
                    if (group != null && (sampleGeometryReady || entry.sourceToTargetFromGroup(group, sampleMatrix))) {
                        if (!sampleGeometryReady) sampleMatrix.getValues(scrollGeometryValues)
                        entry.scrollGeometry.record(scrollGeometryValues)
                    }
                }
            }
        }
        private fun configureEnhancedPath(c: LumenSurfaceOptions,host: View) {
            val f=entry.frame;val e=entry.enhancements.geometry
            val corners=e.corners;val mirror=e.mirrorCornersInRtl&&entry.target.layoutDirection==View.LAYOUT_DIRECTION_RTL
            val tl=if(e.cornersEnabled)if(mirror)corners.topRight else corners.topLeft else c.radiusDp
            val tr=if(e.cornersEnabled)if(mirror)corners.topLeft else corners.topRight else c.radiusDp
            val br=if(e.cornersEnabled)if(mirror)corners.bottomLeft else corners.bottomRight else c.radiusDp
            val bl=if(e.cornersEnabled)if(mirror)corners.bottomRight else corners.bottomLeft else c.radiusDp
            val ax=if(f.customShape)f.shapeA[0]else 0f
            val ay=if(f.customShape)f.shapeA[1]else 0f
            val aw=if(f.customShape)f.shapeA[2]else bounds.width().toFloat()
            val ah=if(f.customShape)f.shapeA[3]else bounds.height().toFloat()
            val hasSecond=e.fusionEnabled&&f.secondShape&&!entry.enhancements.material.reduceMotion
            val bx=if(hasSecond)f.shapeB[0]else 0f;val by=if(hasSecond)f.shapeB[1]else 0f
            val bw=if(hasSecond)f.shapeB[2]else 0f;val bh=if(hasSecond)f.shapeB[3]else 0f
            if (epValid && epAx == ax && epAy == ay && epAw == aw && epAh == ah && epSecond == hasSecond &&
                (!hasSecond || (epBx == bx && epBy == by && epBw == bw && epBh == bh)) &&
                epTl == tl && epTr == tr && epBr == br && epBl == bl) return
            fun add(path: Path,x: Float,y: Float,w: Float,h: Float) {
                LumenSurfaceField.normaliseCorners(w,h,tl*density,tr*density,br*density,bl*density,cornerValues)
                for(i in 0..3){pathRadii[2*i]=cornerValues[i];pathRadii[2*i+1]=cornerValues[i]}
                path.rewind();rectangle.set(x,y,x+w,y+h);path.addRoundRect(rectangle,pathRadii,Path.Direction.CW)
            }
            add(shapeA,ax,ay,aw,ah)
            if(hasSecond){add(shapeB,bx,by,bw,bh);shapeA.op(shapeB,Path.Op.UNION)}
            epValid = true; epAx = ax; epAy = ay; epAw = aw; epAh = ah; epSecond = hasSecond
            epBx = bx; epBy = by; epBw = bw; epBh = bh; epTl = tl; epTr = tr; epBr = br; epBl = bl
            rectangle.set(bounds)
        }
        private fun updateNormalTransform(host: View) {
            val values=entry.frame.matrixValues;val normal=entry.frame.normalTransform
            normal[0]=1f;normal[1]=0f;normal[2]=0f;normal[3]=1f
            if(!entry.target.localToScreen(values)||kotlin.math.abs(values[6])>1e-5f||kotlin.math.abs(values[7])>1e-5f)return
            val determinant=values[0]*values[4]-values[1]*values[3]
            if(!determinant.isFinite()||kotlin.math.abs(determinant)<1e-5f)return
            val inverse=1f/determinant
            if(maxOf(kotlin.math.abs(values[4]*inverse),kotlin.math.abs(values[3]*inverse),kotlin.math.abs(values[1]*inverse),kotlin.math.abs(values[0]*inverse))>1000f)return
            normal[0]=values[4]*inverse;normal[1]=-values[3]*inverse;normal[2]=-values[1]*inverse;normal[3]=values[0]*inverse
        }
        override fun getOutline(outline: Outline) {
            if (bounds.isEmpty) { outline.setEmpty(); return }
            val c = entry.appearance
            val g = entry.enhancements.geometry
            val f = entry.frame
            val fused = g.fusionEnabled && f.secondShape && !entry.enhancements.material.reduceMotion
            val outlineAlpha = (c.opacity * alphaValue / 255f * entry.drawAlpha).coerceIn(0f, 1f)
            if (!g.cornersEnabled && !fused) {
                if (f.customShape) {
                    val left = f.shapeA[0].roundToInt()
                    val top = f.shapeA[1].roundToInt()
                    val right = (f.shapeA[0] + f.shapeA[2]).roundToInt().coerceAtLeast(left + 1)
                    val bottom = (f.shapeA[1] + f.shapeA[3]).roundToInt().coerceAtLeast(top + 1)
                    val radius = (c.radiusDp * density).coerceIn(0f, minOf(right - left, bottom - top) * 0.5f)
                    outline.setRoundRect(left, top, right, bottom, radius)
                } else {
                    val radius = (c.radiusDp * density).coerceIn(0f, minOf(bounds.width(), bounds.height()) * 0.5f)
                    outline.setRoundRect(bounds, radius)
                }
                outline.alpha = outlineAlpha
                return
            }
            if (g.cornersEnabled && !fused && !f.customShape) {
                val corners = g.corners
                if (corners.topLeft == corners.topRight && corners.topRight == corners.bottomRight &&
                    corners.bottomRight == corners.bottomLeft) {
                    val radius = (corners.topLeft * density).coerceIn(0f, minOf(bounds.width(), bounds.height()) * 0.5f)
                    outline.setRoundRect(bounds, radius)
                    outline.alpha = outlineAlpha
                    return
                }
            }
            val host = entry.host.get() ?: run { outline.setEmpty(); return }
            configureEnhancedPath(c, host)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                outline.setPath(shapeA)
                outline.alpha = outlineAlpha
            } else if (!fused) {
                @Suppress("DEPRECATION")
                outline.setConvexPath(shapeA)
                outline.alpha = outlineAlpha
            } else {
                outline.setEmpty()
            }
        }
        override fun setAlpha(alpha: Int) { alphaValue = alpha.coerceIn(0, 255); invalidateSelf() }
        override fun getAlpha(): Int = alphaValue
        override fun setColorFilter(colorFilter: ColorFilter?) { fill.colorFilter = colorFilter; edge.colorFilter = colorFilter; invalidateSelf() }
        @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}

/**
 * A binding owns only the background it installed. Closing it cannot undo an unrelated host change.
 *
 * **请勿**将本绑定作为 `WeakHashMap<View, *>` 的值缓存（会经所属会话与背景回调链反向强引用目标 View 形成泄漏环）；
 * 重复刷新请直接使用 [LumenSurfaceSession.ensure] / [LumenSurfaceSession.ensureSource]。
 */
@MainThread
public class LumenSurfaceBinding internal constructor(session: LumenSurfaceSession?, public val id: Long) : AutoCloseable,
    LumenMaterialOpacityTarget {
    private val session = WeakReference(session)
    /** 本绑定是否仍在所属会话中处于活动状态；解绑或会话关闭后为 `false`。 */
    public val isBound: Boolean get()=session.get()?.isBound(id)==true
    /** Draw-only bindings share the View renderer without installing a background. */
    public fun draw(canvas: Canvas) { session.get()?.draw(id, canvas) }
    /** 仅通知本绑定对应的表面位置变化，触发下次绘制重算几何。 */
    public fun notifyPositionChanged() { session.get()?.positionChanged(id) }
    /** 就地更新表面外观与采样选项；选项逐字段相等时为空操作。 */
    public fun update(options: LumenSurfaceOptions) { session.get()?.update(id, options) }
    /** 就地更新局部视效增强选项（四角轮廓、融合、按压、光源、渐进模糊等）。 */
    public fun updateEnhancements(options: LumenSurfaceEnhancements) { session.get()?.updateEnhancements(id, options) }
    /** 返回本绑定当前的采样/输出边界调试快照；未绑定或关闭时返回 `null`。 */
    public fun samplingRegions(): LumenSurfaceSamplingRegions? = session.get()?.regions(id)
    /** 更新局部按压光晕的触点像素坐标 `(x, y)` 与压力值 `pressure`（`0..1`）。 */
    public fun setPressPixels(x: Float,y: Float,pressure: Float) {session.get()?.updatePress(id,x,y,pressure)}
    /** 更新单/双自定义圆角矩形形状的像素坐标（供融合背景等动态几何驱动）。 */
    public fun setShapesPixels(ax: Float,ay: Float,aw: Float,ah: Float,bx: Float,by: Float,bw: Float,bh: Float,secondShape: Boolean) {session.get()?.updateShapes(id,ax,ay,aw,ah,bx,by,bw,bh,secondShape)}
    /** 清除自定义形状，恢复跟随宿主 View 完整边界。 */
    public fun clearCustomShapes(){session.get()?.clearShapes(id)}
    /** 覆盖局部光源方向向量 `(x, y, z)`（`z >= 0`，内部自动归一化）。 */
    public fun setLightDirection(x: Float,y: Float,z: Float) {session.get()?.updateLight(id,x,y,z)}
    /** 设置增强效果的帧时钟（纳秒）；`manual = true` 供固定步进测试与确定性回放使用。 */
    public fun setFrameTimeNanos(now: Long,manual: Boolean) {session.get()?.frameTime(id,now,manual)}
    /** 在表面本地像素坐标 `(x, y)` 处发射一次按压涟漪。 */
    public fun emitRipplePixels(x: Float,y: Float) {session.get()?.ripple(id,x,y)}
    /** 立即清除进行中的按压与涟漪等瞬态增强效果。 */
    public fun clearTransientEffects() {session.get()?.clearTransient(id)}
    /** 传入外部质量/温控压力提示（`0..1`，值越大越倾向降低开销）。 */
    public fun setQualityPressure(pressure: Float) {session.get()?.qualityHint(id,pressure)}
    /** 返回本绑定的只读状态诊断快照（请求/实际材质、后端、失败原因、可见帧标记）；已解绑或关闭时为 `null`。 */
    public fun diagnostics(): LumenSurfaceState? = session.get()?.state(id)
    /**
     * Opt in to the CURRENT render target's already drawn pixels on Android 37.2+, rather than a
     * selectable content source. Only basic, opaque, untransformed FROSTED View backgrounds qualify.
     * The bound View source remains the explicit GPU/software fallback. Custom sources and composites
     * retain explicit sampling. The caller owns drawing order and render-target/layer semantics.
     *
     * 可在 API 27+ 无条件直接调用，低版本或不满足条件时引擎自动安全回退，无需宿主手写 `@RequiresApi(37)` 门禁。
     */
    public fun setRenderTargetBackdropEnabled(enabled: Boolean) { session.get()?.setRenderTargetBackdropEnabled(id, enabled) }
    /** 返回 API 37.2 原生 render-target backdrop 状态快照；已解绑或关闭时为 `null`。 */
    public fun renderTargetBackdropState(): LumenRenderTargetBackdropState? = session.get()?.renderTargetBackdropState(id)
    /** Keeps the legibility declared last (AUTO until one is declared), like the Fluent and Prism controls. */
    override fun setMaterialOpacity(value: Float) { session.get()?.setMaterialOpacity(id, value, null) }
    /** As [setMaterialOpacity], declaring whether this surface carries text (legibility floor, MATERIAL_OPACITY.md §6). */
    public fun setMaterialOpacity(value: Float, legibility: LumenMaterialLegibility) { session.get()?.setMaterialOpacity(id, value, legibility) }
    override fun materialOpacity(): Float = session.get()?.materialOpacityOf(id) ?: 1f
    override fun effectiveMaterialOpacity(): Float = session.get()?.effectiveMaterialOpacityOf(id) ?: 1f
    internal fun draw(canvas: Canvas, alpha: Float) { session.get()?.draw(id, canvas, alpha) }
    internal fun setMaterialWeights(backdrop: Float, fill: Float, edge: Float, shadow: Float, blur: Float = 1f,
        radiusBackdrop: Float = backdrop, refraction: Float = 1f, specular: Float = 1f,
        chromatic: Float = 1f, saturation: Float = 1f) {
        session.get()?.setMaterialWeights(id, backdrop, fill, edge, shadow, blur, radiusBackdrop,
            refraction, specular, chromatic, saturation)
    }
    internal fun requestBlurWarm() { session.get()?.requestBlurWarm(id) }
    internal fun lastBackend(): LumenSurfaceBackend = session.get()?.backendOf(id) ?: LumenSurfaceBackend.STATIC
    internal val isRecordingContent: Boolean get() = session.get()?.isRecordingContent == true
    internal fun updatePrism(prism: PrismRecipe?, surface: LumenSurfaceOptions? = null) { session.get()?.updatePrism(id, prism, surface) }
    internal fun prismLensActive(): Boolean = session.get()?.prismLensActiveOf(id) == true
    internal fun copyShapeBounds(out: RectF): Boolean = session.get()?.copyShapeBounds(id, out) == true
    internal fun updateTintOpacityFast(tintOpacity: Float, fallbackTintOpacity: Float) {
        session.get()?.updateTintOpacityFast(id, tintOpacity, fallbackTintOpacity)
    }
    internal fun setBackendListener(observer: ((LumenSurfaceBackend) -> Unit)?) {
        session.get()?.setBackendListener(id, observer)
    }
    override fun close() { session.get()?.detach(id) }
}
