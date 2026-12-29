// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.glow

import android.app.ActivityManager
import android.content.Context
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import androidx.annotation.RequiresApi
import com.lumen.coacervation.engine.runtime.rethrowIfFatal

/**
 * API 31+ 设备模糊能力一次性进程级探测：
 * - 低内存设备（Android Go / `ActivityManager.isLowRamDevice`）在 API 31–32 上直接回退，避免低端 GPU 模糊掉帧或 OOM；
 * - 构造期以极小半径探测 `RenderEffect.createBlurEffect` 与 `RenderNode.setRenderEffect`，探测结果进程内缓存，热路径零开销。
 * - 绝不使用 `WindowManager.isCrossWindowBlurEnabled()`（那是跨窗 SurfaceFlinger 模糊开关，不影响应用内 HWUI 模糊）。
 */
@RequiresApi(31)
internal object BlurCapabilityProbeApi31 {
    private const val UNKNOWN = -1
    private const val UNSUPPORTED = 0
    private const val SUPPORTED = 1

    @Volatile private var effectProbeState = UNKNOWN
    @Volatile private var lowRamState = UNKNOWN

    fun isBlurSupported(context: Context? = null, sdkInt: Int = android.os.Build.VERSION.SDK_INT): Boolean {
        if (sdkInt < 31) return false
        if (sdkInt <= 32 && context != null && isLowRamDevice(context)) return false
        val cached = effectProbeState
        if (cached != UNKNOWN) return cached == SUPPORTED
        val supported = runProbe()
        effectProbeState = if (supported) SUPPORTED else UNSUPPORTED
        return supported
    }

    private fun isLowRamDevice(context: Context): Boolean {
        val cached = lowRamState
        if (cached != UNKNOWN) return cached == SUPPORTED
        val lowRam = try {
            val app = context.applicationContext ?: context
            (app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
        } catch (error: Throwable) {
            rethrowIfFatal(error)
            false
        }
        lowRamState = if (lowRam) SUPPORTED else UNSUPPORTED
        return lowRam
    }

    private fun runProbe(): Boolean = try {
        val effect = RenderEffect.createBlurEffect(4f, 4f, Shader.TileMode.CLAMP)
        val node = RenderNode("Lumen-BlurProbe")
        node.setRenderEffect(effect)
        node.setRenderEffect(null)
        node.discardDisplayList()
        true
    } catch (error: Throwable) {
        rethrowIfFatal(error, allowLinkageError = true)
        false
    }
}
