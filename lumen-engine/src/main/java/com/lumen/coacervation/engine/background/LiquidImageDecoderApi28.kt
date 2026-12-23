// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.background

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.annotation.DoNotInline
import androidx.annotation.RequiresApi
import java.io.File

/** API 28 解码器及其生成的回调类型仅在版本门禁之后加载，不泄漏进通用存储类。 */
@RequiresApi(28)
internal object LiquidImageDecoderApi28 {
    @DoNotInline
    fun decode(file: File): Bitmap? = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            val orientedSize = LiquidBackgroundSizingPolicy.resolveNormalizedSize(
                info.size.width,
                info.size.height
            )
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_LOW_RAM
            decoder.setTargetSize(orientedSize.width, orientedSize.height)
        }
    } catch (_: Exception) {
        null
    }
}
