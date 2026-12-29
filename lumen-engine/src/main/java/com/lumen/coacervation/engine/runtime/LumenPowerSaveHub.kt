// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.runtime

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.annotation.MainThread
import androidx.core.content.ContextCompat
import java.util.WeakHashMap

internal fun interface LumenPowerSaveListener {
    fun onPowerSaveChanged(powerSave: Boolean)
}

/**
 * 进程级省电模式广播枢纽：全进程至多向系统注册 1 个 `ACTION_POWER_SAVE_MODE_CHANGED` 接收器，
 * 避免大量 `LumenFluentControl` / `LumenPrismGlass` / `LumenMicaBackdrop` 逐控件触发 AMS Binder IPC。
 * 最后一个监听摘除后自动反注册；弱键防止未关闭的控件永久滞留。
 */
@MainThread
internal object LumenPowerSaveHub {
    private val listeners = WeakHashMap<LumenPowerSaveListener, Unit>()
    private val dispatchScratch = ArrayList<LumenPowerSaveListener>(8)
    private var dispatching = false
    @android.annotation.SuppressLint("StaticFieldLeak")
    private var registeredContext: Context? = null
    private var powerManager: PowerManager? = null
    private var lastKnownPowerSave: Boolean? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val activeContext = registeredContext ?: context
            val powerSave = activeContext?.let(::queryPowerSaveMode) ?: false
            lastKnownPowerSave = powerSave
            if (listeners.isEmpty()) {
                unregisterReceiverLocked()
                return
            }
            val reentrant = dispatching
            val snapshot = if (reentrant) ArrayList<LumenPowerSaveListener>(listeners.size) else dispatchScratch.apply { clear() }
            for (listener in listeners.keys) snapshot.add(listener)
            if (!reentrant) dispatching = true
            try {
                for (i in 0 until snapshot.size) {
                    try {
                        snapshot[i].onPowerSaveChanged(powerSave)
                    } catch (error: Throwable) {
                        rethrowIfFatal(error)
                    }
                }
            } finally {
                snapshot.clear()
                if (!reentrant) dispatching = false
            }
        }
    }

    fun isPowerSaveMode(context: Context): Boolean {
        if (registeredContext != null) {
            lastKnownPowerSave?.let { return it }
        }
        return queryPowerSaveMode(context).also {
            if (registeredContext != null) lastKnownPowerSave = it
        }
    }

    fun addListener(context: Context, listener: LumenPowerSaveListener) {
        listeners[listener] = Unit
        if (registeredContext == null) {
            val appContext = context.applicationContext ?: context
            try {
                ContextCompat.registerReceiver(
                    appContext,
                    receiver,
                    IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                registeredContext = appContext
                lastKnownPowerSave = queryPowerSaveMode(appContext)
            } catch (error: Throwable) {
                rethrowIfFatal(error)
            }
        }
    }

    fun removeListener(listener: LumenPowerSaveListener) {
        listeners.remove(listener)
        if (listeners.isEmpty()) {
            unregisterReceiverLocked()
        }
    }

    private fun unregisterReceiverLocked() {
        val appContext = registeredContext ?: return
        registeredContext = null
        powerManager = null
        lastKnownPowerSave = null
        try {
            appContext.unregisterReceiver(receiver)
        } catch (_: IllegalArgumentException) {
            // Receiver was already unregistered by the host context.
        }
    }

    private fun queryPowerSaveMode(context: Context): Boolean {
        val app = context.applicationContext ?: context
        return try {
            val manager = if (registeredContext === app && powerManager != null) {
                powerManager
            } else {
                (app.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.also {
                    if (registeredContext === app) powerManager = it
                }
            }
            manager?.isPowerSaveMode == true
        } catch (error: Throwable) {
            rethrowIfFatal(error)
            false
        }
    }
}
