// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.compose

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Picture
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.platform.LocalView
import com.lumen.coacervation.engine.host.*
import com.lumen.coacervation.engine.model.LumenPalette
import java.util.IdentityHashMap
import androidx.annotation.MainThread

/** One owner per Compose host. It never creates a View for an individual surface. */
@MainThread
public class LumenComposeState internal constructor(internal val view: View, palette: LumenPalette,
    options: LumenSurfaceSessionOptions
) : AutoCloseable, RememberObserver, ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
    public val session = LumenSurfaceSession(view.context, palette, options)
    internal val source = ComposeBackdropSource(view) { session.notifyContentChanged() }
    private class Registration(val key: Any?, val binding: LumenSurfaceBinding)
    private val targets = IdentityHashMap<LumenSurfaceNode, Registration>()
    private val orderedNodes = ArrayList<LumenSurfaceNode>()
    private var lastMaxSurfaces = options.maxSurfaces
    internal var capacityEpoch = 0L
        private set
    private var observer: ViewTreeObserver? = null
    private var closed = false
    internal val isOpen: Boolean get() = !closed && !session.isClosed
    private var bootstrapPosted = false
    private val bootstrap = Runnable {
        bootstrapPosted = false
        if (!closed) {
            for (i in 0 until orderedNodes.size) orderedNodes[i].invalidate()
        }
    }

    init {
        view.addOnAttachStateChangeListener(this)
        if (view.isAttachedToWindow) observe()
    }

    /** Diagnostic lookup; keys do not determine the identity of the render target. */
    public fun bindingFor(key: Any): LumenSurfaceBinding? {
        for (i in 0 until orderedNodes.size) {
            val reg = targets[orderedNodes[i]]
            if (reg != null && reg.key == key) return reg.binding
        }
        return null
    }

    internal fun syncOptions(options: LumenSurfaceSessionOptions) {
        if (closed || session.isClosed) return
        val raised = options.maxSurfaces > lastMaxSurfaces
        lastMaxSurfaces = options.maxSurfaces
        if (options.maxSurfaces < orderedNodes.size) {
            while (orderedNodes.size > options.maxSurfaces) {
                val evicted = orderedNodes.removeAt(orderedNodes.lastIndex)
                targets.remove(evicted)?.binding?.close()
                evicted.onEvictedByOwner(capacityEpoch)
            }
        }
        session.updateOptions(options)
        if (raised) capacityEpoch++
    }

    internal fun register(node: LumenSurfaceNode, key: Any?, binding: LumenSurfaceBinding) {
        if (!isOpen) { binding.close(); return }
        val previous = targets.put(node, Registration(key, binding))
        if (previous == null) orderedNodes.add(node) else previous.binding.close()
        // A binding first created in draw missed pre-draw and cannot invalidate its in-flight layer.
        if (!bootstrapPosted) { bootstrapPosted = true; view.postOnAnimation(bootstrap) }
    }
    internal fun unregister(node: LumenSurfaceNode) {
        val removed = targets.remove(node) ?: return
        for (i in orderedNodes.size - 1 downTo 0) {
            if (orderedNodes[i] === node) {
                orderedNodes.removeAt(i)
                break
            }
        }
        removed.binding.close()
        capacityEpoch++
    }

    private fun observe() {
        if (closed || !view.isAttachedToWindow) return
        val current = view.viewTreeObserver
        if (observer === current && current.isAlive) return
        unobserve()
        if (!current.isAlive) return
        current.removeOnPreDrawListener(this)
        current.addOnPreDrawListener(this)
        observer = current
    }
    private fun unobserve() {
        val previous = observer
        observer = null
        previous?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
        val current = view.viewTreeObserver
        if (current !== previous && current.isAlive) current.removeOnPreDrawListener(this)
    }
    override fun onPreDraw(): Boolean {
        if (closed) {
            unobserve()
            return true
        }
        if (isOpen && view.isAttachedToWindow && view.isShown) {
            // Layer transforms can change without a layout callback. Refresh before recording/drawing.
            source.refreshGeometry()
            for (i in 0 until orderedNodes.size) orderedNodes[i].refreshGeometry()
        }
        return true
    }
    override fun onViewAttachedToWindow(v: View) { if (!closed) { observe(); session.resume() } }
    override fun onViewDetachedFromWindow(v: View) { unobserve(); if (!closed) session.pause() }
    override fun onRemembered() = Unit
    override fun onForgotten() = close()
    override fun onAbandoned() = close()
    override fun close() {
        if (closed) return
        closed = true
        view.removeCallbacks(bootstrap); bootstrapPosted = false
        unobserve(); view.removeOnAttachStateChangeListener(this)
        for (i in 0 until orderedNodes.size) orderedNodes[i].invalidate()
        orderedNodes.clear(); targets.clear(); session.close(); source.release()
    }
}

/**
 * 为当前窗口的 [LocalView] 记住一份 [LumenComposeState]，并随重组同步 [palette] 与 [options]。
 * 每个 [LumenComposeHost]（含 Dialog 内）须独立创建一份；离开 Composition 时通过 `DisposableEffect` 与
 * [RememberObserver] 自动关闭。
 */
@Composable
public fun rememberLumenComposeState(palette: LumenPalette,
    options: LumenSurfaceSessionOptions = LumenSurfaceSessionOptions()
): LumenComposeState {
    val view = LocalView.current
    val state = remember(view) { LumenComposeState(view, palette, options) }
    SideEffect { state.session.updatePalette(palette); state.syncOptions(options) }
    DisposableEffect(state) { onDispose { state.close() } }
    return state
}

/** Background and foreground remain siblings in the caller's Composition, including in a Dialog. */
@Composable
public fun LumenComposeHost(state: LumenComposeState, modifier: Modifier = Modifier,
    backdrop: @Composable BoxScope.() -> Unit, content: @Composable BoxScope.() -> Unit
) {
    require(state.view === LocalView.current) { "Create LumenComposeState inside this host's Composition" }
    Box(modifier) {
        Box(Modifier.matchParentSize().graphicsLayer().then(BackdropElement(state.source)), content = backdrop)
        content()
    }
}

internal class ComposeBackdropSource(override val coordinateView: View, private val changed: () -> Unit) : LumenVersionedContentSource {
    var recording = false
    private var owner: Any? = null
    fun attach(token: Any) {
        check(owner == null || owner === token) { "Each LumenComposeHost needs its own LumenComposeState" }
        owner = token
    }
    fun detach(token: Any) { if (owner === token) { owner = null; release() } }
    override val excludesSurfaces = true
    override val observeCoordinateViewInvalidations = false
    override var sourceEpoch = 0L
        private set
    override var contentVersion = 0L
        private set
    private var picture: Picture? = null
    private var coordinates: LayoutCoordinates? = null
    private val composeMatrix = androidx.compose.ui.graphics.Matrix()
    private val androidMatrix = Matrix()
    private val values = FloatArray(9)
    private val last = FloatArray(9)
    private var lastWidth = -1
    private var lastHeight = -1
    private var hasGeometry = false
    override val availability: LumenSourceAvailability
        get() = if (picture != null && coordinates?.isAttached == true && coordinateView.isAttachedToWindow)
            LumenSourceAvailability.READY else LumenSourceAvailability.TEMPORARILY_UNAVAILABLE

    private fun syncGeometry(location: LayoutCoordinates): Boolean {
        if (!location.isAttached) return false
        composeMatrix.reset()
        location.findRootCoordinates().transformFrom(location, composeMatrix)
        composeMatrix.toAndroidValues(values)
        for (i in 0..8) if (!values[i].isFinite()) return false
        val size = location.size
        var moved = !hasGeometry || size.width != lastWidth || size.height != lastHeight
        if (!moved) {
            for (i in 0..8) {
                if (last[i] != values[i]) {
                    moved = true
                    break
                }
            }
        }
        if (moved) {
            values.copyInto(last)
            lastWidth = size.width
            lastHeight = size.height
            hasGeometry = true
        }
        return moved
    }

    fun publish(value: Picture, location: LayoutCoordinates) {
        picture = value; coordinates = location; syncGeometry(location); contentVersion++
        changed()
    }
    fun positionChanged(location: LayoutCoordinates) {
        coordinates = location
        if (picture == null || !syncGeometry(location)) return
        contentVersion++; changed()
    }
    fun refreshGeometry() {
        val current = coordinates ?: return
        if (picture == null || !syncGeometry(current)) return
        contentVersion++; changed()
    }
    override fun drawContent(canvas: Canvas) {
        val current = coordinates ?: return
        val recorded = picture ?: return
        if (!current.isAttached) return
        composeMatrix.reset()
        current.findRootCoordinates().transformFrom(current, composeMatrix)
        composeMatrix.toAndroidValues(values)
        androidMatrix.setValues(values)
        val save = canvas.save()
        try { canvas.concat(androidMatrix); canvas.drawPicture(recorded) }
        finally { canvas.restoreToCount(save) }
    }
    fun release() { picture = null; coordinates = null; lastWidth = -1; lastHeight = -1; hasGeometry = false; sourceEpoch++; contentVersion++ }
}

internal fun androidx.compose.ui.graphics.Matrix.toAndroidValues(out: FloatArray) {
    val v = values
    out[0] = v[0]; out[1] = v[4]; out[2] = v[12]
    out[3] = v[1]; out[4] = v[5]; out[5] = v[13]
    out[6] = v[3]; out[7] = v[7]; out[8] = v[15]
}
