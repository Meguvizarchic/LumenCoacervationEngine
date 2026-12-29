// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.motion

import com.lumen.coacervation.engine.contract.MotionSource
import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.before
import com.lumen.coacervation.engine.host.LumenMaterialOpacityTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 动效与控件热路径及实景边界加固测试：
 * - `PanelContentClip` 有限半径守卫与宿主显式 `outlineProvider` 权威优先级；
 * - `LumenSlider` Fluent/Mica 离窗重挂恢复；
 * - `PrismSelectionRenderer` API 33 离窗重挂恢复与 `magnification` 防除零；
 * - `LumenMaterialOpacityScope` 单目标重入注册/关闭安全；
 * - `ElasticInteractionController` 非有限命中坐标与致命错误防护、`LumenMorphTile` `rewind()`。
 */
class MotionWaveB2HardeningTest {

    @Test fun panelContentClipGuardsFiniteRadiusAndKeepsHostOutlineAuthoritative() {
        val source = MotionSource.file("PanelContentClip")
        assertTrue(source.contains("if (!radiusPx.isFinite() || radiusPx <= 0f) return"))
        assertTrue(
            source.contains("if (view.clipToOutline || provider != null && provider !== ViewOutlineProvider.BACKGROUND) return")
        )
    }

    @Test fun materialOpacityScopeSingleTargetHandlesReentrantRegisterAndCloseSafely() {
        val scope = LumenMaterialOpacityScope(initial = 1f, mainCheck = {})
        var secondCalls = 0
        val second = object : LumenMaterialOpacityTarget {
            override fun setMaterialOpacity(value: Float) { secondCalls++ }
            override fun materialOpacity(): Float = 1f
            override fun effectiveMaterialOpacity(): Float = 1f
        }
        val first = object : LumenMaterialOpacityTarget {
            var current = 1f
            override fun setMaterialOpacity(value: Float) {
                current = value
                if (value < 0.8f && secondCalls == 0) {
                    scope.register(second)
                }
            }
            override fun materialOpacity(): Float = current
            override fun effectiveMaterialOpacity(): Float = current
        }
        scope.register(first)
        scope.set(0.5f)
        // register(second) applies once immediately; apply()'s snapshotCount=1 must NOT apply second a second time.
        assertEquals(1, secondCalls)

        // Closing during single-target dispatch must not crash or leak.
        val closingScope = LumenMaterialOpacityScope(initial = 1f, mainCheck = {})
        var closedInside = false
        closingScope.register(object : LumenMaterialOpacityTarget {
            override fun setMaterialOpacity(value: Float) {
                if (value < 0.8f) {
                    closingScope.close()
                    closedInside = true
                }
            }
            override fun materialOpacity(): Float = 1f
            override fun effectiveMaterialOpacity(): Float = 1f
        })
        closingScope.set(0.4f)
        assertTrue(closedInside)
    }

    @Test fun sliderPrismElasticAndMorphTileHardeningContractsHold() {
        val slider = MotionSource.file("LumenSlider")
        val attach = slider.after("override fun onAttachedToWindow()").before("override fun onDetachedFromWindow()")
        assertTrue("LumenSlider reattach must restore Fluent thumb controller instead of calling installGroove",
            attach.contains("fluent = LumenFluentControl(thumb, palette, fluentOptions())"))
        assertFalse(attach.contains("installGroove()"))

        val prismRenderer = MotionSource.file("PrismSelectionRenderer")
        val rebuild = prismRenderer.after("private fun rebuildMask(").before("private fun drawCopies(")
        assertTrue("PrismSelectionRenderer.rebuildMask must re-acquire shared API 33 shader after detach release",
            rebuild.contains("shaderApi33 == null && !sharedShaderFailed"))

        val prismShader = MotionSource.file("PrismSelectionShaderApi33")
        assertTrue(prismShader.contains("max(magnification, 0.001)"))

        val elastic = MotionSource.file("ElasticInteractionController")
        assertTrue(elastic.contains("!x.isFinite() || !y.isFinite()"))
        assertTrue(elastic.contains("rethrowIfFatalMotionError(error)"))
        assertTrue(elastic.contains("private var siblingsScratch = FloatArray(0)"))
        assertTrue(elastic.contains("list.sortWith(BY_Z)"))

        val morphTile = MotionSource.file("LumenMorphTile")
        val smoothRect = morphTile.after("private fun buildSmoothRect(")
        assertTrue(smoothRect.contains("path.rewind()"))
        assertFalse(smoothRect.contains("path.reset()"))
    }
}
