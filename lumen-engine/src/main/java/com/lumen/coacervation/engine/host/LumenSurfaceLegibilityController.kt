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
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import androidx.annotation.MainThread
import com.lumen.coacervation.engine.geometry.ViewSamplingMatrix
import com.lumen.coacervation.engine.glow.GlowContentProbe
import com.lumen.coacervation.engine.glow.GlowContentSample
import com.lumen.coacervation.engine.glow.GlowLegibilityPolicy
import com.lumen.coacervation.engine.glow.GlowSurfaceOptics
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/** Local dark-glass compensation for hosts whose native foreground must remain unchanged.
 * Samples at most 8 Hz, uses the engine's content statistics and restores base options on close.
 * Close together with the source region's surface session; no Activity or Window is taken over.
 */
@MainThread
public class LumenSurfaceLegibilityController(private val source: View, private val surfaceColor: Int,
    private val foreground: Int, private val ceiling: Float = .92f) : AutoCloseable {
    private class Entry(view: View, val binding: LumenSurfaceBinding, var options: LumenSurfaceOptions, surfaceColor: Int, ceiling: Float) {
        val viewRef = WeakReference(view)
        val region = RectF()
        var from = options.tintOpacity * 255f
        var target = from.roundToInt()
        var started = 0L
        var sample: GlowContentSample? = null
        var sampleDirty = true
        var desired = target
        var base = target
        var optics = buildOptics(options, surfaceColor, ceiling)
        var applied = Float.NaN

        fun refreshOptions(next: LumenSurfaceOptions, surfaceColor: Int, ceiling: Float) {
            options = next
            base = (next.tintOpacity * 255f).roundToInt()
            optics = buildOptics(next, surfaceColor, ceiling)
            sampleDirty = true
            applied = Float.NaN
        }

        private companion object {
            fun buildOptics(options: LumenSurfaceOptions, surfaceColor: Int, ceiling: Float): GlowSurfaceOptics {
                val color = options.color ?: surfaceColor
                val base = (options.tintOpacity * 255f).roundToInt() / 255f
                return GlowSurfaceOptics(color, base, ceiling.coerceAtLeast(base), 1f)
            }
        }
    }

    private val entries = WeakHashMap<View, Entry>()
    private val orderedEntries = ArrayList<Entry>(4)
    private val visibleViews = ArrayList<View>(4)
    private val visibleEntries = ArrayList<Entry>(4)
    private val probeRegions = ArrayList<RectF>(4)
    private val probeSampled = ArrayList<Entry>(4)
    private val pending = ArrayList<Entry>(4)
    private val mapping = ViewSamplingMatrix()
    private val matrix = Matrix()
    private var observer: ViewTreeObserver? = null
    private var lastProbe = 0L
    private var failed = false
    private var closed = false
    private var probe: GlowContentProbe? = null
    private val backgroundPainter: (Canvas, RectF) -> Unit = { canvas, _ -> canvas.drawColor(surfaceColor) }
    private val collectProbeRegions: () -> Unit = {
        for (i in 0 until visibleEntries.size) {
            val view = visibleViews[i]
            val entry = visibleEntries[i]
            if (!mapping.sourceToTarget(view, source, matrix)) continue
            val rect = entry.region
            if (!entry.binding.copyShapeBounds(rect)) {
                rect.set(0f, 0f, view.width.toFloat(), view.height.toFloat())
            }
            matrix.mapRect(rect)
            if (rect.isEmpty || !rect.left.isFinite() || !rect.top.isFinite() ||
                !rect.right.isFinite() || !rect.bottom.isFinite()) continue
            probeRegions.add(rect)
            probeSampled.add(entry)
        }
    }
    private val onSamples: (List<GlowContentSample?>) -> Unit = { samples ->
        for (i in 0 until pending.size) {
            val entry = pending[i]
            entry.sample = if (i < samples.size) samples[i] else null
            entry.sampleDirty = true
        }
        pending.clear()
        for (i in 0 until orderedEntries.size) orderedEntries[i].viewRef.get()?.postInvalidateOnAnimation()
    }
    private val preDraw = ViewTreeObserver.OnPreDrawListener { frame(); true }
    private val attach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { if (!closed) observe() }
        override fun onViewDetachedFromWindow(v: View) { unobserve() }
    }

    init {
        require(ceiling.isFinite() && ceiling in 0f..1f)
        source.addOnAttachStateChangeListener(attach)
        if (source.isAttachedToWindow) observe()
    }

    private fun observe() {
        if (closed || !source.isAttachedToWindow) return
        val current = source.viewTreeObserver
        if (observer === current && current.isAlive) return
        unobserve()
        if (!current.isAlive) return
        current.addOnPreDrawListener(preDraw)
        observer = current
    }

    private fun unobserve() {
        val current = observer
        observer = null
        if (current != null && current.isAlive) current.removeOnPreDrawListener(preDraw)
        val live = source.viewTreeObserver
        if (live !== current && live.isAlive) live.removeOnPreDrawListener(preDraw)
    }

    /**
     * 登记需要可读性加厚补偿的深色表面 [view] 及其 [binding] 与基准 [options]。
     * 若控制器已关闭、未启用采样/着色或表面为浅色，则移除已有登记并返回。
     */
    public fun bind(view: View, binding: LumenSurfaceBinding, options: LumenSurfaceOptions) {
        val color = options.color ?: surfaceColor
        if (closed || !options.sampling.enabled || !options.tintEnabled || GlowLegibilityPolicy.encodedLuma(color) >= .5f) {
            removeEntry(view)
            return
        }
        val previous = entries[view]
        if (previous == null) {
            val created = Entry(view, binding, options, surfaceColor, ceiling)
            entries[view] = created
            orderedEntries.add(created)
            return
        }
        if (previous.binding !== binding || previous.options.tintOpacity != options.tintOpacity || previous.options.color != options.color) {
            val created = Entry(view, binding, options, surfaceColor, ceiling)
            entries[view] = created
            var replaced = false
            for (i in orderedEntries.size - 1 downTo 0) {
                val item = orderedEntries[i]
                if (item === previous || item.viewRef.get() == null) {
                    if (item === previous && !replaced) {
                        orderedEntries[i] = created
                        replaced = true
                    } else {
                        orderedEntries.removeAt(i)
                    }
                }
            }
            if (!replaced) orderedEntries.add(created)
        } else {
            previous.refreshOptions(options, surfaceColor, ceiling)
        }
    }

    private fun removeEntry(view: View) {
        val removed = entries.remove(view)
        for (i in orderedEntries.size - 1 downTo 0) {
            val item = orderedEntries[i]
            val host = item.viewRef.get()
            if (host == null || host === view || item === removed) orderedEntries.removeAt(i)
        }
    }

    private fun frame() {
        if (closed || !source.isAttachedToWindow || !source.isShown || source.windowVisibility != View.VISIBLE) return
        if (orderedEntries.isEmpty()) return
        val now = SystemClock.uptimeMillis()
        visibleViews.clear()
        visibleEntries.clear()
        for (i in orderedEntries.size - 1 downTo 0) {
            val entry = orderedEntries[i]
            val view = entry.viewRef.get()
            if (view == null) {
                orderedEntries.removeAt(i)
                continue
            }
            if (view.isAttachedToWindow && view.isShown && view.alpha > 0f && entry.binding.isBound) {
                visibleViews.add(view)
                visibleEntries.add(entry)
            }
        }
        if (visibleEntries.isEmpty()) return
        val ceilingByte = (ceiling * 255f).toInt()
        for (i in 0 until visibleEntries.size) {
            val view = visibleViews[i]
            val entry = visibleEntries[i]
            val base = entry.base
            val optics = entry.optics
            if (entry.sampleDirty) {
                entry.sampleDirty = false
                val sample = entry.sample
                val boost = if (sample != null) GlowLegibilityPolicy.target(sample, foreground, optics).boost else 0f
                entry.desired = ((optics.baseTintAlpha + (optics.maxTintAlpha - optics.baseTintAlpha) * boost) * 255f).roundToInt()
            }
            val desired = entry.desired
            val elapsed = now - entry.started
            val current = if (elapsed >= 240L) entry.target.toFloat()
                else entry.from + (entry.target - entry.from) * (elapsed / 240f).coerceIn(0f, 1f)
            val hysteresis = (ceiling * 255f - base) * GlowLegibilityPolicy.HYSTERESIS
            if (desired != entry.target && (abs(desired - entry.target) >= hysteresis || desired == base || desired >= ceilingByte)) {
                entry.from = current; entry.target = desired; entry.started = now
            }
            val opacity = current.roundToInt().coerceIn(0, 255) / 255f
            if (entry.applied != opacity) {
                entry.binding.updateTintOpacityFast(opacity, opacity)
                entry.applied = opacity
            }
            if (now - entry.started < 240L) view.postInvalidateOnAnimation()
        }
        if (failed || now - lastProbe < 125L || probe?.inFlight == true) {
            visibleViews.clear()
            visibleEntries.clear()
            return
        }
        probeRegions.clear()
        probeSampled.clear()
        mapping.withAncestorMemo(collectProbeRegions)
        visibleViews.clear()
        visibleEntries.clear()
        if (probeRegions.isEmpty()) return
        val sampler = probe ?: GlowContentProbe(onSamples).also { probe = it }
        pending.clear()
        for (i in 0 until probeSampled.size) pending.add(probeSampled[i])
        lastProbe = now
        try {
            if (!sampler.probe(source, probeRegions, backgroundPainter)) pending.clear()
        } catch (_: RuntimeException) {
            failed = true; probe?.close(); probe = null; pending.clear()
        } finally {
            probeRegions.clear()
            probeSampled.clear()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        source.removeOnAttachStateChangeListener(attach)
        unobserve()
        probe?.close(); probe = null
        pending.clear()
        visibleViews.clear()
        visibleEntries.clear()
        probeRegions.clear()
        probeSampled.clear()
        for (i in 0 until orderedEntries.size) {
            val entry = orderedEntries[i]
            if (entry.binding.isBound) entry.binding.update(entry.options)
        }
        orderedEntries.clear()
        entries.clear()
    }
}
