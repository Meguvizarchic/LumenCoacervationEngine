// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

@file:JvmName("LumenMeguvizActivity")

package com.lumen.coacervation.engine.bridge.meguviz.android

import android.app.Activity
import android.content.res.Configuration
import android.os.Looper
import androidx.core.content.OnConfigurationChangedProvider
import androidx.core.util.Consumer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.lumen.coacervation.engine.host.LumenSurfaceSession
import com.lumen.coacervation.engine.host.LumenSurfaceSessionOptions
import com.lumen.coacervation.engine.model.LumenPalette
import io.github.jichuo1.meguviz.android.extensions.isUiInNightMode
import io.github.jichuo1.meguviz.android.lifecycle.LifecycleAdapters
import io.github.jichuo1.meguviz.android.runtime.core.Registration
import io.github.jichuo1.meguviz.android.window.WindowSession
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** 本桥为每个 Activity 打开的会话；窗口会话关闭时移除。值用弱引用：会话持有 Activity，强引用会让弱键永远可达。仅主线程访问。 */
private val opened = WeakHashMap<Activity, WeakReference<LumenSurfaceSession>>()
private val windowSessions = WeakHashMap<Activity, WeakReference<WindowSession>>()

/** 窗口会话的命名空间：只读观察，不占用窗口。 */
private const val WINDOW_NAMESPACE = "lumen"

/**
 * 一行接入：在本 Activity 的窗口上打开 MeguvizAndroid 窗口会话（只观察，`Permission.OBSERVE`），交给 Activity 生命周期，
 * 再在窗口会话上开 Lumen 局部会话。宿主不需要写 `onDestroy`，也不需要自己调用 `LifecycleAdapters.bindWindow`。
 *
 * - **幂等**：同一 Activity 再次调用返回同一个未关闭的会话，在 `onResume` 之类会重复执行的地方调用也不会叠出第二个会话；
 *   参数与第一次不同时抛 [IllegalStateException]，不会悄悄忽略新参数。
 * - **配色**：[palette] 为 null 时取当前深浅色的 `LumenPalette.neutral`，Activity 自己处理 `uiMode` 变化（不重建）时
 *   自动更新配色；显式传入的配色不会被改写。
 * - **生命周期与可见性**：Activity 销毁时 Meguviz 关闭窗口会话，Lumen 会话随之关闭；宿主提前 `close()` 会话也安全。
 *   同时通过 [LifecycleOwner] 自动跟随 `ON_STOP` / `ON_START` 驱动 `session.pause()` / `session.resume()`（已关闭或由宿主手工暂停的会话不会被误恢复）。
 * - **误用直接报错**：非主线程、Activity 已销毁、Activity 不是 [LifecycleOwner]（例如裸 `android.app.Activity`）时抛异常，
 *   不会返回一个没人关闭的会话。
 *
 * 宿主已经自己管理 `WindowSession` 时改用 [WindowSession.openLumenSurfaces]。
 */
@JvmOverloads
public fun Activity.openLumenSurfaces(
    palette: LumenPalette? = null,
    options: LumenSurfaceSessionOptions = LumenSurfaceSessionOptions()
): LumenSurfaceSession {
    check(Looper.myLooper() === Looper.getMainLooper()) { "openLumenSurfaces must be called on the main thread" }
    require(this is LifecycleOwner) {
        "${javaClass.name} is not a LifecycleOwner; use a ComponentActivity (e.g. AppCompatActivity), " +
            "or open a WindowSession yourself and call WindowSession.openLumenSurfaces()"
    }
    val owner = this as LifecycleOwner
    check(!isDestroyed && owner.lifecycle.currentState != Lifecycle.State.DESTROYED) { "${javaClass.name} is destroyed" }
    val request = Request(palette, options)
    opened[this]?.get()?.takeIf { !it.isClosed }?.let { existing ->
        check(requests[existing] == request) {
            "Lumen surfaces are already open for this Activity with different arguments; close() them first"
        }
        return existing
    }
    windowSessions.remove(this)?.get()?.let { previous ->
        if (!previous.lifecycle().isClosed) previous.close()
    }
    val meguviz = WindowSession.open(window, this, WINDOW_NAMESPACE, WindowSession.Permission.OBSERVE)
    var session: LumenSurfaceSession? = null
    val provider = this as? OnConfigurationChangedProvider
    var configListener: Consumer<Configuration>? = null
    var configOwned = false
    var visibilityObserver: LifecycleEventObserver? = null
    var visibilityOwned = false
    try {
        LifecycleAdapters.bindWindow(owner, meguviz)
        var night = resources.configuration.isUiInNightMode
        val created = meguviz.openLumenSurfaces(this, palette ?: LumenPalette.neutral(night), options)
        session = created
        val activity = this
        opened[activity] = WeakReference(created)
        windowSessions[activity] = WeakReference(meguviz)
        requests[created] = request
        meguviz.own(Registration(meguviz.dispatcher()) {
            if (opened[activity]?.get() === created) opened.remove(activity)
            if (windowSessions[activity]?.get() === meguviz) windowSessions.remove(activity)
            requests.remove(created)
        })
        val coordinator = SessionVisibilityCoordinator(
            isClosed = { created.isClosed },
            isPaused = { created.diagnostics().paused },
            pause = { created.pause() },
            resume = { created.resume() },
            onClosed = {
                if (!meguviz.lifecycle().isClosed) meguviz.close()
            }
        )
        owner.lifecycle.addObserver(coordinator)
        visibilityObserver = coordinator
        meguviz.own(Registration(meguviz.dispatcher()) { owner.lifecycle.removeObserver(coordinator) })
        visibilityOwned = true
        if (palette == null && provider != null) {
            val follow = Consumer<Configuration> { configuration ->
                if (created.isClosed) {
                    if (!meguviz.lifecycle().isClosed) meguviz.close()
                    return@Consumer
                }
                val now = configuration.isUiInNightMode
                if (now != night) {
                    night = now
                    created.updatePalette(LumenPalette.neutral(now))
                }
            }
            provider.addOnConfigurationChangedListener(follow)
            configListener = follow
            meguviz.own(Registration(meguviz.dispatcher()) { provider.removeOnConfigurationChangedListener(follow) })
            configOwned = true
        }
        return created
    } catch (failure: Throwable) {
        var primary = failure
        if (!visibilityOwned && visibilityObserver != null) {
            try {
                owner.lifecycle.removeObserver(visibilityObserver)
            } catch (cleanup: Throwable) {
                primary = combineBridgeFailure(primary, cleanup)
            }
        }
        if (!configOwned && configListener != null && provider != null) {
            try {
                provider.removeOnConfigurationChangedListener(configListener)
            } catch (cleanup: Throwable) {
                primary = combineBridgeFailure(primary, cleanup)
            }
        }
        session?.let {
            if (opened[this]?.get() === it) opened.remove(this)
            requests.remove(it)
        }
        if (windowSessions[this]?.get() === meguviz) windowSessions.remove(this)
        try {
            if (!meguviz.lifecycle().isClosed) meguviz.close()
        } catch (cleanup: Throwable) {
            primary = combineBridgeFailure(primary, cleanup)
        }
        throw primary
    }
}

/**
 * 跟随宿主 [Lifecycle] 的 `ON_STOP` / `ON_START` 自动暂停与恢复 Lumen 会话：
 * - 仅在会话未关闭且当前未暂停时由本观察者暂停，并仅在由本观察者暂停时恢复，不覆写宿主手工 `pause()`；
 * - 若宿主已手工 `close()` 会话，后续生命周期回调立即收尾并通知宿主关闭关联的只读观察 `WindowSession`。
 */
internal class SessionVisibilityCoordinator(
    private val isClosed: () -> Boolean,
    private val isPaused: () -> Boolean,
    private val pause: () -> Unit,
    private val resume: () -> Unit,
    private val onClosed: () -> Unit
) : LifecycleEventObserver {
    private var pausedByLifecycle = false

    override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
        if (isClosed()) {
            pausedByLifecycle = false
            onClosed()
            return
        }
        when (event) {
            Lifecycle.Event.ON_STOP -> {
                if (!isPaused()) {
                    pausedByLifecycle = true
                    pause()
                }
            }
            Lifecycle.Event.ON_START -> {
                if (pausedByLifecycle) {
                    pausedByLifecycle = false
                    if (!isClosed()) resume()
                }
            }
            else -> Unit
        }
    }
}

private data class Request(val palette: LumenPalette?, val options: LumenSurfaceSessionOptions)
private val requests = WeakHashMap<LumenSurfaceSession, Request>()
