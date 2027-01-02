// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.runtime

import android.content.Context
import android.os.PowerManager
import androidx.annotation.RequiresApi

/**
 * API 29–35 thermal status backend for [LumenThermalHub].
 * Uses a static-target [Relay] so Binder stub retention cannot pin listeners or sessions.
 */
@RequiresApi(29)
internal class ThermalStatusBackendApi29(
    private val context: Context,
    private val onPressure: (Float) -> Unit
) : LumenThermalBackend {
    private class Relay(@Volatile var target: ThermalStatusBackendApi29?) :
        PowerManager.OnThermalStatusChangedListener {
        override fun onThermalStatusChanged(status: Int) {
            target?.dispatch(status)
        }
    }

    private val powerManager = context.getSystemService(PowerManager::class.java)
    private var relay: Relay? = null

    @Volatile
    override var currentPressure: Float = 0f
        private set

    private fun dispatch(status: Int) {
        if (relay == null) return
        val pressure = LumenThermalPolicy.statusToPressure(status)
        currentPressure = pressure
        onPressure(pressure)
    }

    override fun start(): Boolean {
        if (relay != null) return true
        val pm = powerManager ?: return false
        currentPressure = try {
            LumenThermalPolicy.statusToPressure(pm.currentThermalStatus)
        } catch (t: Throwable) {
            if (t is VirtualMachineError || t is ThreadDeath) throw t
            0f
        }
        val next = Relay(this)
        val registered = try {
            pm.addThermalStatusListener(context.mainExecutor, next)
            true
        } catch (t: Throwable) {
            if (t is VirtualMachineError || t is ThreadDeath) throw t
            false
        }
        if (registered) {
            relay = next
            return true
        }
        next.target = null
        return false
    }

    override fun stop() {
        val current = relay ?: return
        relay = null
        current.target = null
        try {
            powerManager?.removeThermalStatusListener(current)
        } catch (t: Throwable) {
            if (t is VirtualMachineError || t is ThreadDeath) throw t
        }
    }
}
