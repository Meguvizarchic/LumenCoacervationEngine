// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.host

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.annotation.MainThread
import com.lumen.coacervation.engine.geometry.LocalViewDrawing
import com.lumen.coacervation.engine.geometry.SamplingMatrixMath
import com.lumen.coacervation.engine.geometry.ViewSamplingMatrix
import com.lumen.coacervation.engine.geometry.ViewportSamplingBounds

/**
 * Records only the union of the supplied surfaces' sampling regions. Each region supplies its View,
 * horizontal/vertical inset and blur padding in that View's pixels; transforms and outward rounding
 * are applied in the source's local coordinates.
 *
 * Call [sync] before the session's pre-draw when regions move. A ViewGroup source receives an invisible
 * overlay coordinate proxy, so capture textures have the cropped size without changing host layout.
 * Other Views retain their original texture size and only clip drawing. A software draw of the proxy
 * samples the owner's native foreground for contrast probes, independently of custom source pixels.
 *
 * The source coordinate View must remain the same for this object's lifetime; recreate the wrapper
 * if the source replaces it. [close] removes the proxy without closing the underlying source. Regions
 * must include every injected surface which could appear in the source; a source which does not
 * exclude surfaces is prohibited if any such surface is inside it.
 */
@MainThread
public class LumenViewportContentSource(
    private val source: LumenContentSource,
    private val regions: (consumer: (View, Float, Float, Float) -> Unit) -> Unit
) : LumenVersionedContentSource, AutoCloseable {
    public constructor(content: View, regions: (consumer: (View, Float, Float, Float) -> Unit) -> Unit) :
        this(ViewContentSource(content), regions)

    /**
     * 最常见的写法：固定的一组表面、无内缩、统一的模糊余量（各表面本地 px）。等价于
     * `LumenViewportContentSource(source) { use -> surfaces.forEach { use(it, 0f, 0f, paddingPx) } }`。
     * 至少传一个表面；表面集合会变化时改用 regions 构造。
     */
    @JvmOverloads
    public constructor(source: LumenContentSource, vararg surfaces: View, paddingPx: Float = 0f) :
        this(source, fixedRegions(surfaces, paddingPx))

    /** 同上，使用引擎的普通 View 内容源（保留 View 自身滚动的录制语义）。 */
    @JvmOverloads
    public constructor(content: View, vararg surfaces: View, paddingPx: Float = 0f) :
        this(ViewContentSource(content), fixedRegions(surfaces, paddingPx))

    private companion object {
        fun fixedRegions(surfaces: Array<out View>, paddingPx: Float): (consumer: (View, Float, Float, Float) -> Unit) -> Unit {
            require(surfaces.isNotEmpty()) { "at least one surface is required" }
            require(paddingPx.isFinite() && paddingPx >= 0f) { "paddingPx must be finite and non-negative" }
            val fixed = surfaces.copyOf()
            return { use -> for (surface in fixed) use(surface, 0f, 0f, paddingPx) }
        }
    }

    private val content = source.coordinateView
    private val versioned = source as? LumenVersionedContentSource
    private val mapping = ViewSamplingMatrix()
    private val proxyMapping = ViewSamplingMatrix()
    private val proxyMatrix = Matrix()
    private val matrix = Matrix()
    private val depthMatrices = ArrayList<FloatArray>()
    private val stepScratch = FloatArray(9)
    private val rootGlobal = FloatArray(9)
    private val targetGlobal = FloatArray(9)
    private val targetInverse = FloatArray(9)
    private val boundsValues = FloatArray(4)
    private val region = RectF()
    private val bounds = ViewportSamplingBounds()
    private var versionSignature = 0L
    private var anyDirtyNode = false
    private var dirtyNodeSignature = 0L
    private var lastDirtyNodeSignature = 0L
    private var groupBgSignature = 17L
    private var hasGroupBgSnapshot = false
    private var lastGroupBgSignature = 0L
    private var dirtyEpoch = 0L
    private val snapshotVersion: () -> Long = {
        val declared = versioned?.contentVersion ?: 0L
        if (declared < 0L) declared else {
            versionSignature = declared
            mixVersion(bounds.left.toLong()); mixVersion(bounds.top.toLong())
            mixVersion(bounds.right.toLong()); mixVersion(bounds.bottom.toLong())
            anyDirtyNode = false
            dirtyNodeSignature = 0L
            groupBgSignature = 17L
            // Isolated background sources remain authoritative: the injected surfaces may dirty
            // their owner without changing the pixels supplied by the custom source.
            if (versioned == null || !source.excludesSurfaces) {
                // 目标（坐标视图）的全局矩阵与逆矩阵每次快照只求一次；根节点乘一次进入目标空间，
                // 逐子 View 直接按 parentInTarget · step(子) 递推，省去每节点第二次 3×3 矩阵乘法。
                val rootInTarget = depthMatrix(0)
                val ready = if (viewport != null && content.isAttachedToWindow && viewport.isAttachedToWindow) {
                    SamplingMatrixMath.identity(rootInTarget)
                    rootInTarget[2] = -viewport.left.toFloat()
                    rootInTarget[5] = -viewport.top.toFloat()
                    true
                } else if (mapping.localToScreen(coordinateView, targetGlobal) &&
                    SamplingMatrixMath.invert(targetGlobal, targetInverse) &&
                    mapping.localToScreen(content, rootGlobal)
                ) {
                    SamplingMatrixMath.multiply(targetInverse, rootGlobal, rootInTarget)
                    SamplingMatrixMath.isFinite(rootInTarget)
                } else false
                if (ready) visitVersion(content, 0, rootInTarget)
            }
            if (anyDirtyNode) {
                val normalized = if (dirtyNodeSignature == 0L) 1L else dirtyNodeSignature
                if (normalized != lastDirtyNodeSignature) {
                    lastDirtyNodeSignature = normalized
                    dirtyEpoch++
                }
            } else {
                lastDirtyNodeSignature = 0L
            }
            if (!hasGroupBgSnapshot) {
                hasGroupBgSnapshot = true
                lastGroupBgSignature = groupBgSignature
            } else if (groupBgSignature != lastGroupBgSignature) {
                lastGroupBgSignature = groupBgSignature
                dirtyEpoch++
            }
            if (dirtyEpoch != 0L) mixVersion(dirtyEpoch)
            versionSignature and Long.MAX_VALUE
        }
    }
    private var unsafe = false
    private var syncFailed = false
    private var drawing = false
    private var closed = false
    private val viewport = (content as? ViewGroup)?.let { owner ->
        object : View(owner.context) {
            // OverlayViewGroup has no normal parent chain; View.isShown() otherwise returns false.
            override fun isShown(): Boolean = !closed && owner.isShown

            override fun getMatrix(): Matrix {
                // The overlay also omits its owner's coordinate ancestry. Bridge that ancestry
                // explicitly, then cancel the proxy's ordinary left/top contribution. Use a
                // separate mapper because the outer sampling mapper is currently reading us.
                val overlay = parent as? View
                if (overlay != null && proxyMapping.sourceToTarget(owner, overlay, proxyMatrix)) {
                    proxyMatrix.preTranslate(left.toFloat(), top.toFloat())
                    proxyMatrix.postTranslate(-left.toFloat(), -top.toFloat())
                } else proxyMatrix.reset()
                return proxyMatrix
            }

            override fun onDraw(canvas: Canvas) {
                // Even alpha=0 overlays may be recorded. Hardware re-entry would record the owner
                // recursively; only the software foreground probe needs actual pixels here.
                if (!canvas.isHardwareAccelerated) draw(canvas, foregroundOnly = true)
            }
        }.apply {
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            owner.overlay.add(this)
        }
    }

    override val coordinateView: View = viewport ?: content
    override val observeCoordinateViewInvalidations: Boolean get() = false
    override val dependencies: List<LumenContentSource> = listOf(source)
    override val sourceEpoch: Long get() = versioned?.sourceEpoch ?: 0L
    override val excludesSurfaces: Boolean get() = source.excludesSurfaces
    override val availability: LumenSourceAvailability
        get() = when {
            closed || unsafe || source.coordinateView !== content -> LumenSourceAvailability.PROHIBITED
            syncFailed -> LumenSourceAvailability.TEMPORARILY_UNAVAILABLE
            else -> versioned?.availability ?: LumenSourceAvailability.READY
        }
    override val contentVersion: Long
        get() = mapping.withAncestorMemo(snapshotVersion)

    private fun mixVersion(value: Long) { versionSignature = versionSignature * 31L + value }

    /**
     * 每次会话 pre-draw 遍历可见子树：矩阵已在目标空间内沿父子直接递推（parentInTarget · step），
     * 纯平移子 View 退化为 2 次浮点加法；脏检测改为单调 [dirtyEpoch]，避免 ViewGroup 被屏外子孙污染
     * 及绘制清脏后触发二次冗余 GPU 录制。
     */
    private fun visitVersion(view: View, depth: Int, localInTarget: FloatArray) {
        if (depth >= 128 || view.visibility != View.VISIBLE || view.alpha <= 0f) return
        if (!SamplingMatrixMath.isFinite(localInTarget)) return
        if (SamplingMatrixMath.mapBounds(localInTarget, view.width.toFloat(), view.height.toFloat(), boundsValues)) {
            region.set(boundsValues[0], boundsValues[1], boundsValues[2], boundsValues[3])
        } else {
            // 透视矩阵：交给 Skia 按原路径求包围盒。
            matrix.setValues(localInTarget)
            region.set(0f, 0f, view.width.toFloat(), view.height.toFloat())
            matrix.mapRect(region)
        }
        val intersects = region.intersects(0f, 0f, coordinateView.width.toFloat(), coordinateView.height.toFloat())
        if (!intersects && (view !is ViewGroup || view.clipChildren)) return
        mixVersion(System.identityHashCode(view).toLong())
        mixVersion(view.width.toLong()); mixVersion(view.height.toLong())
        mixVersion(view.scrollX.toLong()); mixVersion(view.scrollY.toLong()); mixVersion(view.alpha.toBits().toLong())
        if (intersects) {
            if (view !is ViewGroup || view.childCount == 0) {
                if (view.isDirty) {
                    anyDirtyNode = true
                    dirtyNodeSignature = dirtyNodeSignature * 31L + System.identityHashCode(view).toLong()
                    dirtyNodeSignature = dirtyNodeSignature * 31L + view.drawingTime
                }
            } else {
                val background = view.background
                val hasMutableBg = background != null && background !is ColorDrawable
                val hasForeground = view.foreground != null
                val selfDraws = hasMutableBg || hasForeground ||
                    (!view.willNotDraw() && (background == null || drawsOwnContent(view)))
                if (selfDraws && view.isDirty) {
                    anyDirtyNode = true
                    dirtyNodeSignature = dirtyNodeSignature * 31L + System.identityHashCode(view).toLong()
                    dirtyNodeSignature = dirtyNodeSignature * 31L + view.drawingTime
                }
                groupBgSignature = groupBgSignature * 31L + System.identityHashCode(background).toLong()
                if (background != null) {
                    groupBgSignature = groupBgSignature * 31L + background.alpha.toLong()
                    if (background is ColorDrawable) {
                        groupBgSignature = groupBgSignature * 31L + background.color.toLong()
                    }
                }
            }
        }
        for (value in localInTarget) mixVersion(value.toBits().toLong())
        if (view is ViewGroup && depth + 1 < 128) {
            val childInTarget = depthMatrix(depth + 1)
            for (index in 0 until view.childCount) {
                val child = view.getChildAt(index)
                if (child.visibility != View.VISIBLE || child.alpha <= 0f || !child.isAttachedToWindow) continue
                mapping.viewStep(child, stepScratch)
                if (!SamplingMatrixMath.isFinite(stepScratch)) continue
                SamplingMatrixMath.translateAfter(stepScratch,
                    (child.left.toLong() - view.scrollX).toFloat(), (child.top.toLong() - view.scrollY).toFloat())
                SamplingMatrixMath.multiply(localInTarget, stepScratch, childInTarget)
                visitVersion(child, depth + 1, childInTarget)
            }
        }
    }

    /** 每层一块复用的目标空间矩阵缓冲（深度至多 128），只在首次到达该深度时分配。 */
    private fun depthMatrix(depth: Int): FloatArray {
        while (depthMatrices.size <= depth) depthMatrices += FloatArray(9)
        return depthMatrices[depth]
    }

    private val consumeRegion: (View, Float, Float, Float) -> Unit = consume@ { view, insetX, insetY, padding ->
        if (!source.excludesSurfaces && isWithin(view, content)) unsafe = true
        if (!view.isShown || view.width <= 0 || view.height <= 0 ||
            !insetX.isFinite() || !insetY.isFinite() || !padding.isFinite() ||
            !mapping.sourceToTarget(view, content, matrix)) return@consume
        val x = insetX.coerceIn(0f, (view.width - 1f) / 2f)
        val y = insetY.coerceIn(0f, (view.height - 1f) / 2f)
        val margin = padding.coerceAtLeast(0f)
        region.set(x - margin, y - margin, view.width - x + margin, view.height - y + margin)
        matrix.mapRect(region)
        bounds.include(region.left, region.top, region.right, region.bottom)
    }

    init { sync() }

    /** Returns whether the sampling bounds changed. A closed source cannot be reattached. */
    public fun sync(): Boolean {
        if (closed) return false
        bounds.clear()
        unsafe = false
        syncFailed = false
        try {
            regions(consumeRegion)
        } catch (_: Exception) {
            syncFailed = true
            return false
        }
        val oldLeft = bounds.left; val oldTop = bounds.top
        val oldRight = bounds.right; val oldBottom = bounds.bottom
        bounds.resolve(content.width, content.height)
        val changed = oldLeft != bounds.left || oldTop != bounds.top ||
            oldRight != bounds.right || oldBottom != bounds.bottom
        if (changed) viewport?.layout(bounds.left, bounds.top, bounds.right, bounds.bottom)
        return changed
    }

    override fun drawContent(canvas: Canvas) = draw(canvas, foregroundOnly = false)

    private fun draw(canvas: Canvas, foregroundOnly: Boolean) {
        if (drawing || availability != LumenSourceAvailability.READY) return
        if (viewport != null) {
            // viewport 挂在 content.overlay 且 getMatrix() 精确对齐 content 坐标系：
            // 双方均附窗时 sourceToTarget(content, viewport) 恒等于 Translate(-viewport.left, -viewport.top)，
            // 省去 4 次全树爬升至 DecorView + 4 次 getLocationOnScreen JNI + 2 次 3×3 求逆。
            if (content.isAttachedToWindow && viewport.isAttachedToWindow) {
                matrix.setTranslate(-viewport.left.toFloat(), -viewport.top.toFloat())
            } else if (!mapping.sourceToTarget(content, viewport, matrix)) {
                return
            }
        }
        drawing = true
        val saved = canvas.save()
        try {
            if (viewport != null) {
                canvas.clipRect(0, 0, viewport.width, viewport.height)
                canvas.concat(matrix)
            } else {
                canvas.clipRect(bounds.left, bounds.top, bounds.right, bounds.bottom)
            }
            canvas.clipRect(0, 0, content.width, content.height)
            if (foregroundOnly) LocalViewDrawing.draw(content, canvas) else source.drawContent(canvas)
        } finally {
            canvas.restoreToCount(saved)
            drawing = false
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        viewport?.let { (content as ViewGroup).overlay.remove(it) }
    }

    private val onDrawOverrideCache = HashMap<Class<*>, Boolean>()

    private fun drawsOwnContent(view: ViewGroup): Boolean {
        if (view is LinearLayout && view.dividerDrawable != null &&
            view.showDividers != LinearLayout.SHOW_DIVIDER_NONE
        ) {
            return true
        }
        val clazz = view.javaClass
        return onDrawOverrideCache[clazz] ?: ViewportSelfDrawDetector.overridesOnDraw(clazz).also {
            onDrawOverrideCache[clazz] = it
        }
    }

    private fun isWithin(view: View, ancestor: View): Boolean {
        var current: View? = view
        var depth = 0
        while (current != null && depth++ < 128) {
            if (current === ancestor) return true
            current = current.parent as? View
        }
        return current != null
    }
}

internal object ViewportSelfDrawDetector {
    /**
     * 判断 ViewGroup 子类是否覆写了 `View.onDraw(Canvas)`（例如 `RecyclerView` 的 `ItemDecoration`、
     * 自定义装饰容器等），按类结果缓存以零反射热路径开销区分"会自绘的容器"与"仅设静态 `ColorDrawable` 的普通布局"。
     * `LinearLayout` 仅在开启分割线时由调用方单独放行，避免普通 `LinearLayout` 遭受屏外子孙脏位污染。
     */
    fun overridesOnDraw(clazz: Class<*>): Boolean {
        var current: Class<*>? = clazz
        while (current != null && current !== ViewGroup::class.java &&
            current !== View::class.java && current !== Any::class.java
        ) {
            if (current === LinearLayout::class.java) return false
            try {
                current.getDeclaredMethod("onDraw", Canvas::class.java)
                return true
            } catch (_: NoSuchMethodException) {
                current = current.superclass
            } catch (_: SecurityException) {
                return true
            }
        }
        return false
    }
}
