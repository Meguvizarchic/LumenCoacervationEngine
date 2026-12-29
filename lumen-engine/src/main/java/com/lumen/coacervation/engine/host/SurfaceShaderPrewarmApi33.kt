// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.host

import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import com.lumen.coacervation.engine.liquid.LiquidChromeLensApi33
import com.lumen.coacervation.engine.liquid.LiquidRefractionBackendApi33
import com.lumen.coacervation.engine.material.FrostedChromeLensApi33
import com.lumen.coacervation.engine.prism.PrismHighlightApi33
import com.lumen.coacervation.engine.runtime.LumenGraphicsCounters
import com.lumen.coacervation.engine.runtime.rethrowIfFatal

/**
 * 进程级 AGSL `RuntimeShader` 显式空闲预热（API 33+）：
 * 把首帧主线程 1.5–4.5 ms 的多段 AGSL 编译提前到宿主空闲窗口执行，各着色器独立隔离异常。
 */
@MainThread
@RequiresApi(33)
internal object SurfaceShaderPrewarmApi33 {
    fun prewarm() {
        runStep { FrostedChromeLensApi33.shared(FrostedChromeLensApi33.SURFACES) }
        runStep { LiquidChromeLensApi33.shared(LiquidChromeLensApi33.SURFACES) }
        runStep { SurfaceCaptureApi31.LensCache().prewarmPrism() }
        runStep { PrismHighlightApi33() }
        runStep { DirectSurfaceProgramApi33(LumenGraphicsCounters()).close() }
        runStep { LiquidRefractionBackendApi33.prewarm() }
    }

    private inline fun runStep(block: () -> Unit) {
        try {
            block()
        } catch (error: Throwable) {
            rethrowIfFatal(error, allowLinkageError = true)
        }
    }
}
