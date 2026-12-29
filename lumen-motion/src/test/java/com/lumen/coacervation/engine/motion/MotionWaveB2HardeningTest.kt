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
import com.lumen.coacervation.engine.motion.modal.PanelContentClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 动效与控件热路径及实景边界加固测试：
 * - `PanelContentClip` 水平内缩与圆角净空（带留白弹窗不误裁、全幅内嵌页保原圆角）；
 * - `LumenSlider` Fluent/Mica 离窗重挂恢复；
 * - `PrismSelectionRenderer` API 33 离窗重挂恢复与 `magnification` 防除零；
 * - `LumenMaterialOpacityScope` 单目标重入注册/关闭安全；
 * - `ElasticInteractionController` 非有限命中坐标与致命错误防护、`LumenMorphTile` `rewind()`。
 */
class MotionWaveB2HardeningTest {

    @Test fun panelContentClipSkipsInsetModalScrollsAndKeepsFlushEmbeddedPagesRounded() {
        // Typical padded modal: 320x480dp, 28dp corners, 24dp horizontal padding, 26dp top, 18dp bottom.
        // Scroll child starts below title (80dp) and ends at bottom padding (462dp).
        assertEquals(
            0f,
            PanelContentClip.effectiveClipRadius(
                panelWidth = 320f,
                panelHeight = 480f,
                childLeft = 24f,
                childTop = 80f,
                childRight = 296f,
                childBottom = 462f,
                panelRadiusPx = 28f
            ),
            1e-4f
        )

        // Flush full-bleed embedded page: touches all edges -> retains full panel corner radius.
        assertEquals(
            28f,
            PanelContentClip.effectiveClipRadius(
                panelWidth = 320f,
                panelHeight = 480f,
                childLeft = 0f,
                childTop = 0f,
                childRight = 320f,
                childBottom = 480f,
                panelRadiusPx = 28f
            ),
            1e-4f
        )

        // Flush at bottom with 10dp horizontal inset -> concentric inner radius 28 - 10 = 18dp.
        assertEquals(
            18f,
            PanelContentClip.effectiveClipRadius(
                panelWidth = 320f,
                panelHeight = 480f,
                childLeft = 10f,
                childTop = 40f,
                childRight = 310f,
                childBottom = 480f,
                panelRadiusPx = 28f
            ),
            1e-4f
        )

        // Horizontal inset >= radius -> always clears corners.
        assertEquals(
            0f,
            PanelContentClip.effectiveClipRadius(
                panelWidth = 320f,
                panelHeight = 480f,
                childLeft = 30f,
                childTop = 0f,
                childRight = 290f,
                childBottom = 480f,
                panelRadiusPx = 28f
            ),
            1e-4f
        )

        // Degenerate/non-finite inputs fail closed to 0f.
        assertEquals(0f, PanelContentClip.effectiveClipRadius(0f, 100f, 0f, 0f, 0f, 100f, 28f), 1e-4f)
        assertEquals(0f, PanelContentClip.effectiveClipRadius(320f, 480f, 0f, 0f, 320f, 480f, Float.NaN), 1e-4f)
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
