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
import android.view.View
import android.view.ViewTreeObserver
import androidx.annotation.MainThread
import com.lumen.coacervation.engine.runtime.LumenPowerSaveHub
import com.lumen.coacervation.engine.runtime.LumenPowerSaveListener
import java.lang.ref.WeakReference

/**
 * 复合控件（Fluent 亚克力 / Prism 棱镜玻璃）共享的只绘制采样租约与系统策略观察器。
 *
 * 统一托管：
 * - [LumenSurfaceSession] 只绘制绑定申请、超预算局部降级（[isBindRejected]）与释放；
 * - 材质浓度启用标记（[markMaterialUsed]），确保后续创建的绑定仍会预热模糊档；
 * - 低内存设备与省电模式（经进程级 [LumenPowerSaveHub] 单点广播收口，无源控件零 IPC）；
 * - 仅在视图已挂窗且存在背景源时才注册窗口监听，避免未挂窗时的浮动 `ViewTreeObserver` 合并导致双注册泄漏。
 */
@MainThread
internal class DrawOnlyBackdropLease(
    view: View,
    private val session: LumenSurfaceSession?,
    source: View?,
    observeWindowFocus: Boolean,
    private val onPolicyInvalidated: () -> Unit
) : AutoCloseable {
    private val host = WeakReference(view)
    private val sourceRef: WeakReference<View>? = source?.let(::WeakReference)
    internal var contentSource: LumenContentSource? = null
    private val appContext = view.context.applicationContext ?: view.context

    private val hasBackdropSource: Boolean
        get() = session != null && (sourceRef != null || contentSource != null)

    val lowRamDevice: Boolean =
        (appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
    val isPowerSaveMode: Boolean get() = LumenPowerSaveHub.isPowerSaveMode(appContext)
    val hostView: View? get() = host.get()

    var binding: LumenSurfaceBinding? = null
        private set
    var isBindRejected: Boolean = false
        private set

    private var materialUsed = false
    private var observer: ViewTreeObserver? = null
    private var powerObserved = false
    private var started = false
    private var closed = false

    private val focus: ViewTreeObserver.OnWindowFocusChangeListener? =
        if (observeWindowFocus) ViewTreeObserver.OnWindowFocusChangeListener {
            if (!closed) onPolicyInvalidated()
        } else null

    private val powerListener = LumenPowerSaveListener {
        if (!closed) onPolicyInvalidated()
    }

    private val attach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            if (closed) return
            observe(v)
            onPolicyInvalidated()
        }

        override fun onViewDetachedFromWindow(v: View) {
            unobserve(v)
        }
    }

    /** 在宿主完成参数校验与背景替换后启动挂窗监听，避免构造早退时残留监听器；无采样源时零注册。 */
    fun start(view: View) {
        if (closed || started || !hasBackdropSource) return
        started = true
        view.addOnAttachStateChangeListener(attach)
        if (view.isAttachedToWindow) observe(view)
    }

    fun markMaterialUsed() {
        materialUsed = true
        binding?.requestBlurWarm()
    }

    fun clearRejection() {
        isBindRejected = false
    }

    fun notifyPositionChanged() {
        binding?.notifyPositionChanged()
    }

    fun release() {
        binding?.close()
        binding = null
    }

    internal inline fun ensure(bind: (LumenSurfaceSession, View) -> LumenSurfaceBinding) {
        val owner = prepareEnsure() ?: return
        val content = sourceView() ?: return
        try {
            acceptBinding(bind(owner, content))
        } catch (_: IllegalArgumentException) {
            markRejected()
        }
    }

    internal inline fun ensureContentSource(bind: (LumenSurfaceSession, LumenContentSource) -> LumenSurfaceBinding) {
        val owner = prepareEnsure() ?: return
        val custom = contentSource ?: return
        try {
            acceptBinding(bind(owner, custom))
        } catch (_: IllegalArgumentException) {
            markRejected()
        }
    }

    internal fun prepareEnsure(): LumenSurfaceSession? {
        if (closed) return null
        if (binding?.isBound == true) return null
        binding = null
        val owner = session ?: return null
        if ((sourceRef?.get() == null && contentSource == null) || owner.isClosed || isBindRejected) return null
        if (!owner.hasSurfaceCapacity) {
            isBindRejected = true
            return null
        }
        return owner
    }

    internal fun sourceView(): View? = sourceRef?.get()

    internal fun acceptBinding(bound: LumenSurfaceBinding) {
        binding = bound.takeIf { it.isBound }
        if (materialUsed) binding?.requestBlurWarm()
    }

    internal fun markRejected() {
        // The host's session surface budget is full; the control falls back on its own, the page is unaffected.
        isBindRejected = true
    }

    override fun close() {
        if (closed) return
        closed = true
        release()
        val view = host.get()
        unobserve(view)
        if (started) {
            started = false
            view?.removeOnAttachStateChangeListener(attach)
        }
    }

    private fun observe(view: View) {
        if (closed || !view.isAttachedToWindow || !hasBackdropSource) return
        val focusListener = focus
        if (focusListener != null) {
            val current = view.viewTreeObserver
            if (current.isAlive && (observer !== current || observer?.isAlive != true)) {
                unobserveFocus(view)
                observer = current
                current.removeOnWindowFocusChangeListener(focusListener)
                current.addOnWindowFocusChangeListener(focusListener)
            }
        }
        if (!powerObserved) {
            LumenPowerSaveHub.addListener(appContext, powerListener)
            powerObserved = true
        }
    }

    private fun unobserveFocus(view: View?) {
        val focusListener = focus ?: return
        observer?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(focusListener)
        if (view != null && view.isAttachedToWindow) {
            view.viewTreeObserver.takeIf { it !== observer && it.isAlive }
                ?.removeOnWindowFocusChangeListener(focusListener)
        }
        observer = null
    }

    private fun unobserve(view: View? = host.get()) {
        unobserveFocus(view)
        if (powerObserved) {
            powerObserved = false
            LumenPowerSaveHub.removeListener(powerListener)
        }
    }
}

internal fun replaceBackground(view: View, background: Drawable?) {
    if (view.background === background) return
    val top = view.paddingTop
    val bottom = view.paddingBottom
    if (view.isPaddingRelative) {
        val start = view.paddingStart
        val end = view.paddingEnd
        view.background = background
        view.setPaddingRelative(start, top, end, bottom)
    } else {
        val left = view.paddingLeft
        val right = view.paddingRight
        view.background = background
        view.setPadding(left, top, right, bottom)
    }
}
