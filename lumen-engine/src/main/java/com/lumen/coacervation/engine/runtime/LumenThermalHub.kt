// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.runtime

import android.content.Context
import android.os.Build
import androidx.annotation.MainThread
import java.util.WeakHashMap
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Listener receiving normalized process thermal pressure in `[0f, 1f]`. */
internal fun interface LumenThermalListener {
    fun onThermalPressureChanged(pressure: Float)
}

/** Platform-isolated thermal monitoring backend; zero API 29+/36+ types leak to callers. */
internal interface LumenThermalBackend {
    val currentPressure: Float
    fun start(): Boolean
    fun stop()
}

/**
 * Pure thermal pressure mapping and surface throttling policy.
 * Testable on JVM without Android platform dependencies.
 */
internal object LumenThermalPolicy {
    private const val THERMAL_STATUS_LIGHT = 1
    private const val THERMAL_STATUS_MODERATE = 2
    private const val THERMAL_STATUS_SEVERE = 3
    private const val THERMAL_STATUS_CRITICAL = 4

    private const val PRESSURE_NONE = 0f
    private const val PRESSURE_LIGHT = 0.2f
    private const val PRESSURE_MODERATE = 0.5f
    private const val PRESSURE_SEVERE = 0.75f
    private const val PRESSURE_CRITICAL = 1f

    private const val MAX_INTERVAL_MS = 1_000L
    private const val ZERO_INTERVAL_BASE_MS = 16f
    private const val MIN_SOFTWARE_PIXELS = 1_024
    private const val MIN_GPU_SCALE = 0.25f

    fun clampPressure(pressure: Float): Float =
        if (pressure.isFinite()) pressure.coerceIn(0f, 1f) else 0f

    fun effectivePressure(hubPressure: Float, hintPressure: Float): Float =
        maxOf(clampPressure(hubPressure), clampPressure(hintPressure))

    fun statusToPressure(status: Int): Float = when {
        status >= THERMAL_STATUS_CRITICAL -> PRESSURE_CRITICAL
        status == THERMAL_STATUS_SEVERE -> PRESSURE_SEVERE
        status == THERMAL_STATUS_MODERATE -> PRESSURE_MODERATE
        status == THERMAL_STATUS_LIGHT -> PRESSURE_LIGHT
        else -> PRESSURE_NONE
    }

    /**
     * Maps API 36+ thermal headroom and forecast headroom to normalized pressure `[0f, 1f]`.
     * Uses device-reported thresholds when present, defaulting around severe = `1.0f`.
     */
    fun headroomToPressure(
        headroom: Float,
        forecastHeadroom: Float,
        thresholds: Map<Int, Float>?
    ): Float {
        val current = if (headroom.isFinite() && headroom >= 0f) headroom else Float.NaN
        val forecast = if (forecastHeadroom.isFinite() && forecastHeadroom >= 0f) forecastHeadroom else Float.NaN
        val sample = when {
            current.isNaN() && forecast.isNaN() -> return 0f
            current.isNaN() -> forecast
            forecast.isNaN() -> current
            else -> maxOf(current, forecast)
        }
        val severe = thresholds?.get(THERMAL_STATUS_SEVERE)?.takeIf { it.isFinite() && it > 0f } ?: 1.0f
        val light = thresholds?.get(THERMAL_STATUS_LIGHT)
            ?.takeIf { it.isFinite() && it > 0f && it < severe }
            ?: (severe - 0.20f).coerceAtLeast(0.1f)
        val critical = thresholds?.get(THERMAL_STATUS_CRITICAL)
            ?.takeIf { it.isFinite() && it > severe }
            ?: (severe + 0.15f)
        return when {
            sample <= light -> 0f
            sample >= critical -> 1f
            sample <= severe -> ((sample - light) / (severe - light)) * PRESSURE_SEVERE
            else -> PRESSURE_SEVERE + ((sample - severe) / (critical - severe)) * (1f - PRESSURE_SEVERE)
        }.coerceIn(0f, 1f)
    }

    /** Smoothly widens sampling interval under pressure (1× at 0f up to 3× at 1f, capped at 1000ms). */
    fun adjustedMinIntervalMs(baseIntervalMs: Long, pressure: Float): Long {
        val base = baseIntervalMs.coerceAtLeast(0L)
        val p = clampPressure(pressure)
        if (p <= 0f) return base
        val effectiveBase = if (base > 0L) base.toFloat() else ZERO_INTERVAL_BASE_MS
        return (effectiveBase * (1f + 2f * p)).roundToLong().coerceIn(base, MAX_INTERVAL_MS)
    }

    /** Smoothly lowers software sampling pixel cap under pressure (100% at 0f down to 40% at 1f). */
    fun adjustedSoftwarePixelBudget(baseMaxPixels: Int, pressure: Float): Int {
        val base = baseMaxPixels.coerceAtLeast(1)
        val p = clampPressure(pressure)
        if (p <= 0f) return base
        val scale = 1f - 0.60f * p
        return (base * scale).roundToInt().coerceIn(minOf(base, MIN_SOFTWARE_PIXELS), base)
    }

    /** Smoothly lowers GPU capture scale under pressure (100% at 0f down to 50% at 1f). */
    fun adjustedGpuScale(baseGpuScale: Float, pressure: Float): Float {
        val base = if (baseGpuScale.isFinite()) baseGpuScale.coerceIn(0.1f, 1f) else 1f
        val p = clampPressure(pressure)
        if (p <= 0f) return base
        return (base * (1f - 0.50f * p)).coerceIn(minOf(base, MIN_GPU_SCALE), base)
    }
}

/**
 * 进程级按需单点热压力枢纽：
 * - API 36+ 经 `@RequiresApi(36)` 隔离类 [ThermalHeadroomBackendApi36] 接入 `addThermalHeadroomListener`（零轮询推送，失败自动回退 API 29）；
 * - API 29–35 经 `@RequiresApi(29)` 隔离类 [ThermalStatusBackendApi29] 接入 `addThermalStatusListener`；
 * - API 27–28 安全降级为无压 `0f`。
 *
 * 仅在首个活跃监听登记时挂载系统回调，最后一个监听摘除后立即注销并清空 Binder Relay 引用。
 */
@MainThread
internal object LumenThermalHub {
    private val listeners = WeakHashMap<LumenThermalListener, Unit>()
    private val dispatchScratch = ArrayList<LumenThermalListener>(8)
    private var dispatching = false
    private var backend: LumenThermalBackend? = null

    @Volatile
    var currentPressure: Float = 0f
        private set

    fun addListener(context: Context, listener: LumenThermalListener) {
        listeners[listener] = Unit
        if (backend == null) {
            val appContext = context.applicationContext ?: context
            val started = startBackend(appContext)
            if (started != null) {
                backend = started
                updatePressure(started.currentPressure)
            }
        }
    }

    fun removeListener(listener: LumenThermalListener) {
        listeners.remove(listener)
        if (listeners.isEmpty()) {
            stopBackend()
        }
    }

    /** Backend push entry; ignores updates when no listener is registered. */
    fun onPressureSample(pressure: Float) {
        if (listeners.isEmpty()) {
            stopBackend()
            return
        }
        val normalized = LumenThermalPolicy.clampPressure(pressure)
        if (normalized == currentPressure) return
        updatePressure(normalized)
    }

    private fun updatePressure(next: Float) {
        val normalized = LumenThermalPolicy.clampPressure(next)
        currentPressure = normalized
        if (listeners.isEmpty()) return
        val reentrant = dispatching
        val snapshot = if (reentrant) ArrayList(listeners.keys) else dispatchScratch.apply {
            clear()
            for (listener in listeners.keys) add(listener)
        }
        if (!reentrant) dispatching = true
        try {
            for (i in 0 until snapshot.size) {
                isolate { snapshot[i].onThermalPressureChanged(normalized) }
            }
        } finally {
            snapshot.clear()
            if (!reentrant) dispatching = false
        }
    }

    private fun startBackend(appContext: Context): LumenThermalBackend? {
        if (Build.VERSION.SDK_INT >= 36) {
            val headroom = ThermalHeadroomBackendApi36(appContext, ::onPressureSample)
            if (headroom.start()) return headroom
            headroom.stop()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val status = ThermalStatusBackendApi29(appContext, ::onPressureSample)
            if (status.start()) return status
            status.stop()
        }
        return null
    }

    private fun stopBackend() {
        val active = backend ?: return
        backend = null
        currentPressure = 0f
        active.stop()
    }
}
