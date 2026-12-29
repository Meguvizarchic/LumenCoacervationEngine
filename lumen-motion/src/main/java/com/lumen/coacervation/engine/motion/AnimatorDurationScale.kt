// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.motion

import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings

internal object AnimatorDurationScale {
    private const val CACHE_TTL_MS = 1_000L

    @Volatile
    private var cached = Float.NaN

    @Volatile
    private var cachedAtUptimeMs = 0L

    @Volatile
    private var observerRegistered = false
    private val observerLock = Any()

    fun current(context: Context): Float {
        if (Build.VERSION.SDK_INT >= 33) {
            return MotionTimeDomain.durationScale(AnimatorDurationScaleApi33.current())
        }
        val now = SystemClock.uptimeMillis()
        val snapshot = cached
        if (observerRegistered && !snapshot.isNaN() && now - cachedAtUptimeMs < CACHE_TTL_MS) {
            return snapshot
        }
        val app = context.applicationContext ?: context
        if (!observerRegistered) registerObserver(app)
        val raw = try {
            Settings.Global.getFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        } catch (_: SecurityException) {
            1f
        }
        val normalized = MotionTimeDomain.durationScale(raw)
        if (observerRegistered) {
            cached = normalized
            cachedAtUptimeMs = now
        }
        return normalized
    }

    private fun registerObserver(context: Context) {
        synchronized(observerLock) {
            if (observerRegistered) return
            val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE) ?: return
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    cached = Float.NaN
                }
            }
            val registered = try {
                context.contentResolver.registerContentObserver(uri, false, observer)
                true
            } catch (error: Throwable) {
                rethrowIfFatalMotionError(error)
                false
            }
            observerRegistered = registered
        }
    }
}
