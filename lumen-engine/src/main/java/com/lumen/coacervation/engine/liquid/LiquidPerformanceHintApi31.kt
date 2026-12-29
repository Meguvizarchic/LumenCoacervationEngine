// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.liquid

import android.content.Context
import android.os.PerformanceHintManager
import android.os.Process
import androidx.annotation.RequiresApi
import com.lumen.coacervation.engine.runtime.rethrowIfFatal

/** API 31+ ADPF 会话；仅登记创建它的模块进程主线程。 */
@RequiresApi(31)
internal class LiquidPerformanceHintApi31 private constructor(
    private var session: PerformanceHintManager.Session?,
    initialTargetDurationNanos: Long
) : LiquidPerformanceHintSession {
    private var targetDurationNanos = initialTargetDurationNanos

    override val isActive: Boolean
        get() = session != null

    override fun updateTargetWorkDuration(targetDurationNanos: Long) {
        val next = targetDurationNanos.coerceAtLeast(1L)
        if (next == this.targetDurationNanos) return
        val current = session ?: return
        try {
            current.updateTargetWorkDuration(next)
        } catch (error: Throwable) {
            rethrowIfFatal(error)
            close()
            return
        }
        this.targetDurationNanos = next
    }

    override fun reportActualWorkDuration(actualDurationNanos: Long) {
        val current = session ?: return
        try {
            current.reportActualWorkDuration(actualDurationNanos.coerceAtLeast(1L))
        } catch (error: Throwable) {
            rethrowIfFatal(error)
            close()
        }
    }

    override fun close() {
        val current = session ?: return
        session = null
        try {
            current.close()
        } catch (error: Throwable) {
            rethrowIfFatal(error)
        }
    }

    companion object {
        fun create(
            context: Context,
            initialTargetDurationNanos: Long
        ): LiquidPerformanceHintApi31? {
            val target = initialTargetDurationNanos.coerceAtLeast(1L)
            val manager = context.getSystemService(PerformanceHintManager::class.java)
                ?: return null
            val session = try {
                manager.createHintSession(intArrayOf(Process.myTid()), target)
            } catch (error: Throwable) {
                rethrowIfFatal(error)
                null
            } ?: return null
            return LiquidPerformanceHintApi31(session, target)
        }
    }
}
