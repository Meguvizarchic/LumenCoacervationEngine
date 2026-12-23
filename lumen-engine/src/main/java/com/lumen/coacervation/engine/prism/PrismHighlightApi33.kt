// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.prism

import android.graphics.Paint
import android.graphics.RuntimeShader
import androidx.annotation.RequiresApi

/**
 * 高光的角度分布（API 33）：进程级主线程共享同一段已编译 `RuntimeShader`，避免每个棱镜表面重复编译 AGSL。
 * 调用方在每次绘制前通过 [configure] 写全全部 6 个 uniform，再由 `Paint` 在 `drawRoundRect` 时拍快照，多实例互不串扰。
 */
@RequiresApi(33)
internal class PrismHighlightApi33 {
    private val shader: RuntimeShader = SharedHighlightProgram.program as? RuntimeShader
        ?: RuntimeShader(PrismShaders.HIGHLIGHT).also { SharedHighlightProgram.program = it }

    fun install(paint: Paint) { paint.shader = shader }

    fun configure(left: Float, top: Float, width: Float, height: Float, radius: Float,
        color: Int, lightX: Float, lightY: Float, falloff: Float) {
        shader.setFloatUniform("origin", left, top)
        shader.setFloatUniform("size", width, height)
        shader.setFloatUniform("radius", radius)
        shader.setColorUniform("color", color)
        shader.setFloatUniform("light", lightX, lightY)
        shader.setFloatUniform("falloff", falloff)
    }
}

private object SharedHighlightProgram {
    var program: Any? = null
}
