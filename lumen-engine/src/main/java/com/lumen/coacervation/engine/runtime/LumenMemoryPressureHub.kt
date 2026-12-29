// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.runtime

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import java.util.WeakHashMap

/**
 * 宿主进程内、可丢弃图形资源的弱登记表。
 *
 * 进程级内存告急（例如宿主自己的内存协调器发出的 TRIM）不一定经过 Activity.onTrimMemory，所以不能只靠各
 * Activity 自己的回调。这里只释放高级材质的图形资源；不关页面、不清偏好。
 *
 * 引擎第一次拿到 Context（局部会话、Activity 会话或 Mica 背景创建时）就在 Application 上登记一次系统回调
 * （[installSystemCallbacks]）：`TRIM_MEMORY_RUNNING_CRITICAL`、`>= TRIM_MEMORY_COMPLETE` 与 onLowMemory 自动释放，
 * 宿主不必再在 Application.onTrimMemory 里转发。宿主自己的内存协调器仍可调用 LumenEngine.releaseGraphics()。
 */
internal fun interface LumenMemoryPressureListener {
    fun onReleaseGraphics()
    /** 仅释放可重建缓存（预热底图/薄磨砂/空闲离屏缓冲），不降级正在运行的高级材质。 */
    fun onTrimCaches() {}
}

internal object LumenMemoryPressureHub {
    private const val LEVEL_RUNNING_LOW = 10
    private const val LEVEL_RUNNING_CRITICAL = 15
    private const val LEVEL_BACKGROUND = 40
    private const val LEVEL_MODERATE = 60
    private const val LEVEL_COMPLETE = 80

    private val lock = Any()
    private val listeners = WeakHashMap<LumenMemoryPressureListener, Unit>()
    @Volatile private var systemInstalled = false
    @Volatile private var mainHandler: Handler? = null
    private val releaseRunnable = Runnable { dispatchReleaseGraphics() }
    private val trimRunnable = Runnable { dispatchTrimCaches() }

    /** 系统级 Application 回调已安装时，会话层不必再向 Application 重复注册各自的 trim 监听。 */
    val hasSystemCallbacks: Boolean get() = systemInstalled

    /** 与 Activity/局部会话一致的全量释放门槛：20（UI_HIDDEN）只是普通切后台，在那里释放会让每次切后台都丢掉高级材质。 */
    fun shouldRelease(level: Int): Boolean =
        level == LEVEL_RUNNING_CRITICAL || level >= LEVEL_COMPLETE

    /**
     * Android 14–17 (API 34–37.2) 分层缓存修剪门槛：仅在 `RUNNING_LOW`(10)、`BACKGROUND`(40) 或
     * `MODERATE`(60) 时释放可重建缓存；`UI_HIDDEN`(20) 与 `RUNNING_MODERATE`(5) 不触发。
     */
    fun shouldTrimCaches(level: Int): Boolean =
        level == LEVEL_RUNNING_LOW || level == LEVEL_BACKGROUND || level == LEVEL_MODERATE

    private val systemCallbacks = object : ComponentCallbacks2 {
        override fun onConfigurationChanged(newConfig: Configuration) = Unit
        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = releaseGraphics()
        override fun onTrimMemory(level: Int) {
            if (shouldRelease(level)) releaseGraphics()
            else if (shouldTrimCaches(level)) trimCaches()
        }
    }

    /** 进程内只登记一次，之后的调用只读一个 volatile 标志；登记在 Application 上，随进程存在，不持有 Activity。 */
    fun installSystemCallbacks(context: Context) {
        if (systemInstalled) return
        val application = context.applicationContext ?: return
        synchronized(lock) {
            if (systemInstalled) return
            application.registerComponentCallbacks(systemCallbacks)
            systemInstalled = true
        }
    }

    fun addListener(listener: LumenMemoryPressureListener) {
        synchronized(lock) { listeners[listener] = Unit }
    }

    fun removeListener(listener: LumenMemoryPressureListener) {
        synchronized(lock) { listeners.remove(listener) }
    }

    @MainThread
    fun releaseGraphics() {
        val main = mainLooperOrNull()
        if (main != null && Looper.myLooper() !== main) {
            val handler = handlerFor(main)
            handler.post(releaseRunnable)
            return
        }
        dispatchReleaseGraphics()
    }

    private fun dispatchReleaseGraphics() {
        val current = snapshot()
        for (i in 0 until current.size) {
            isolate { current[i].onReleaseGraphics() }
        }
    }

    @MainThread
    fun trimCaches() {
        val main = mainLooperOrNull()
        if (main != null && Looper.myLooper() !== main) {
            val handler = handlerFor(main)
            handler.post(trimRunnable)
            return
        }
        dispatchTrimCaches()
    }

    private fun dispatchTrimCaches() {
        val current = snapshot()
        for (i in 0 until current.size) {
            isolate { current[i].onTrimCaches() }
        }
    }

    private fun handlerFor(main: Looper): Handler {
        val existing = mainHandler
        if (existing != null && existing.looper === main) return existing
        return synchronized(lock) {
            val current = mainHandler
            if (current != null && current.looper === main) current
            else Handler(main).also { mainHandler = it }
        }
    }

    private fun mainLooperOrNull(): Looper? = try {
        Looper.getMainLooper()
    } catch (_: RuntimeException) {
        null
    }

    private fun snapshot(): List<LumenMemoryPressureListener> = synchronized(lock) {
        listeners.keys.toList()
    }
}
