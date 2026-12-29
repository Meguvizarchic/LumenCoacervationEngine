// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.host

import com.lumen.coacervation.engine.model.SurfaceRole

/** Starting points, not persisted choices. Every field can still be changed with copy(). */
public object LumenSurfacePresets {
    /** 悬浮栏/胶囊角色的采样表面起点；Java 亦支持无参调用 `LumenSurfacePresets.floating()`（自 1.6.2）。 */
    @JvmStatic @JvmOverloads
    public fun floating(material: LumenSurfaceMaterial = LumenSurfaceMaterial.FROSTED): LumenSurfaceOptions =
        LumenSurfaceOptions(material = material)

    /** 顶栏渐隐带起点：直角、无描边、关闭折射并启用由上至下渐隐（`fadeHold..fadeEnd`）。 */
    @JvmStatic @JvmOverloads
    public fun fadingBand(hold: Float = 0.25f, end: Float = 1f, intervalMs: Long = 0L): LumenSurfaceOptions =
        LumenSurfaceOptions(role = SurfaceRole.TOP_BAR, radiusDp = 0f, edgeEnabled = false,
            sampling = LumenSurfaceSampling(refractionEnabled = false, minIntervalMs = intervalMs,
                fadeEnabled = true, fadeHold = hold, fadeEnd = end))

    /** 卡片角色的采样表面（自 1.6.2）：等价于 `LumenSurfaceOptions(material = material, role = SurfaceRole.CARD, radiusDp = radiusDp)`。 */
    @JvmStatic @JvmOverloads
    public fun card(radiusDp: Float = 16f, material: LumenSurfaceMaterial = LumenSurfaceMaterial.FROSTED): LumenSurfaceOptions =
        LumenSurfaceOptions(material = material, role = SurfaceRole.CARD, radiusDp = radiusDp)

    /** 纯静态弹窗/面板表面起点：关闭背景采样，不分配离屏缓冲。 */
    @JvmStatic public fun staticPanel(): LumenSurfaceOptions =
        LumenSurfaceOptions(material = LumenSurfaceMaterial.STATIC, role = SurfaceRole.MODAL,
            radiusDp = 16f, sampling = LumenSurfaceSampling(enabled = false))
}
