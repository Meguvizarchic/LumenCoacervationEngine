// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine

import android.content.Context
import android.graphics.Canvas
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.lumen.coacervation.engine.contract.SourceContract
import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.before
import com.lumen.coacervation.engine.host.ViewportSelfDrawDetector
import com.lumen.coacervation.engine.material.LensRefractionPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 引擎热路径与实景边界加固测试：
 * - `LumenViewportContentSource` 双边自绘判定（自定义 `onDraw` 容器不漏脏 + 普通 `FrameLayout`/`LinearLayout` 防屏外脏污染）；
 * - `LumenSurfaceSession` 硬件画布 `alpha <= 0f` 淡入兜底与 `onPreDraw` 升级（软件画布保持零残影）、失焦回前台恢复 `memoryReleased`、消除 `c.copy` 与 `Long` 装箱；
 * - `ViewSamplingMatrix` `inline withAncestorMemo` + `poolCursor` 零分配复用；
 * - `LensRefractionPolicy` 预乘乘移与 256 项提亮查表逐位精确性；
 * - `LiquidFeedbackSuppressor` 16 行条带批读、`LiquidRefractionBackendApi33` 透视除零与 uniform 去重；
 * - `FluentControlDrawable` / `MicaBackdropDrawable` / `LumenPrismGlass` / `LiveBackdropSampler` / `TouchGlowRenderer` 防护。
 */
class EngineWaveB2HardeningTest {

    private class PlainContainerSubclass(context: Context) : FrameLayout(context)

    private class CustomOnDrawContainer(context: Context) : FrameLayout(context) {
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
        }
    }

    private class CustomOnDrawLinearLayout(context: Context) : LinearLayout(context) {
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
        }
    }

    @Test fun viewportSelfDrawDetectionCoversCustomOnDrawWithoutPollutingPlainContainers() {
        // Plain containers with static ColorDrawable must NOT be treated as self-drawing,
        // preventing offscreen descendant invalidations from triggering redundant GPU captures.
        assertFalse(ViewportSelfDrawDetector.overridesOnDraw(ViewGroup::class.java))
        assertFalse(ViewportSelfDrawDetector.overridesOnDraw(FrameLayout::class.java))
        assertFalse(ViewportSelfDrawDetector.overridesOnDraw(PlainContainerSubclass::class.java))
        assertFalse(ViewportSelfDrawDetector.overridesOnDraw(LinearLayout::class.java))

        // Containers overriding onDraw(Canvas) (like RecyclerView with ItemDecoration or custom containers)
        // MUST be detected as self-drawing even when carrying a ColorDrawable background.
        assertTrue(ViewportSelfDrawDetector.overridesOnDraw(CustomOnDrawContainer::class.java))
        assertTrue(ViewportSelfDrawDetector.overridesOnDraw(CustomOnDrawLinearLayout::class.java))

        val source = SourceContract.read("host/LumenViewportContentSource.kt")
        assertTrue(source.contains("(!view.willNotDraw() && (background == null || drawsOwnContent(view)))"))
        assertTrue(source.contains("view is LinearLayout && view.dividerDrawable != null"))
        assertTrue(source.contains("LinearLayout.SHOW_DIVIDER_NONE"))
        assertTrue(source.contains("private val onDrawOverrideCache = HashMap<Class<*>, Boolean>()"))
    }

    @Test fun premultiplyMultiplyShiftAndOpaqueIlluminateLutAreBitExactForAllInputs() {
        val pixels = IntArray(256)
        for (a in 0..255) {
            for (c in 0..255) {
                pixels[c] = (a shl 24) or (c shl 16) or (((255 - c) and 0xFF) shl 8) or ((c * 7) and 0xFF)
            }
            val allOpaque = LensRefractionPolicy.premultiply(pixels)
            assertEquals(a == 255, allOpaque)
            for (c in 0..255) {
                val out = pixels[c]
                if (a == 0) {
                    assertEquals(0, out)
                } else {
                    val expectedR = c * a / 255
                    val expectedG = ((255 - c) and 0xFF) * a / 255
                    val expectedB = ((c * 7) and 0xFF) * a / 255
                    assertEquals("a=$a c=$c", (a shl 24) or (expectedR shl 16) or (expectedG shl 8) or expectedB, out)
                }
            }
        }

        val opaque = IntArray(256) { v -> (0xFF shl 24) or (v shl 16) or (v shl 8) or v }
        LensRefractionPolicy.illuminate(opaque)
        for (v in 0..255) {
            val expected = (v * LensRefractionPolicy.LUMINANCE_GAIN + LensRefractionPolicy.LUMINANCE_BIAS)
                .toInt().coerceAtMost(255)
            assertEquals("v=$v", (0xFF shl 24) or (expected shl 16) or (expected shl 8) or expected, opaque[v])
        }
    }

    @Test fun surfaceSessionZeroAlphaHardwareFadeInAndZeroAllocationPathsArePreserved() {
        val session = SourceContract.read("host/LumenSurfaceSession.kt")
        val draw = session.after("override fun draw(canvas: Canvas)").before("private fun configureEnhancedPath(")
        assertTrue(draw.contains("val hiddenTarget = entry.target.alpha <= 0f"))
        assertTrue("Software canvas must still skip zero-alpha drawing to avoid ghost frames",
            draw.contains("if (hiddenTarget && !canvas.isHardwareAccelerated) return"))
        assertTrue(draw.contains("c.opacity == 0f || alphaValue == 0 || bounds.isEmpty"))
        assertTrue(draw.contains("entry.paintedAtZeroAlpha = hiddenTarget && liveConfigured"))
        assertFalse("DIRECT_BITMAP draw must not allocate LumenSurfaceOptions.copy per frame",
            draw.contains("c.copy("))

        val preDraw = session.after("override fun onPreDraw(): Boolean").before("private var trailingPosted")
        assertTrue(preDraw.contains("if (entry.paintedAtZeroAlpha && entry.target.alpha > 0f)"))

        val focus = session.after("override fun onWindowFocusChanged(").before("override fun onScrollChanged()")
        assertTrue(focus.contains("lostFocus"))
        assertTrue(focus.contains("if (!paused && memoryReleased) memoryReleased = false"))

        val deps = session.after("private fun dependenciesChanged()").before("var declaredEpoch")
        assertFalse("dependenciesChanged must not box Result<Long> via isolate on every onPreDraw",
            deps.contains("isolate {"))
    }

    @Test fun ancestorMemoIsInlineAndPoolCursorAvoidsCollectionToArray() {
        val matrices = SourceContract.read("geometry/ViewSamplingMatrix.kt")
        assertTrue(matrices.contains("inline fun <T> withAncestorMemo("))
        assertTrue(matrices.contains("private var poolCursor = 0"))
        assertFalse("Must not call memoPool.addAll(memo.values) which allocates Object[]",
            matrices.contains("memoPool.addAll("))
    }

    @Test fun liquidFluentMicaPrismAndSamplerGuardsAreInPlace() {
        val suppressor = SourceContract.read("liquid/LiquidFeedbackSuppressor.kt")
        assertTrue(suppressor.contains("COMPARE_STRIP_MAX_ROWS = 16"))
        assertTrue(suppressor.contains("capture.getPixels(bufA, 0, width, left, y, width, rows)"))

        val refraction = SourceContract.read("liquid/LiquidRefractionBackendApi33.kt")
        assertTrue(refraction.contains("if (bounds.isEmpty) return"))
        assertTrue(refraction.contains("float safeW = abs(w) > 0.00001"))

        val fluent = SourceContract.read("fluent/FluentControlDrawable.kt")
        assertTrue(fluent.contains("lastWeightsBinding !== binding"))
        assertTrue(fluent.contains("override fun setVisible("))
        assertTrue(fluent.contains("clip.rewind()"))
        assertFalse(fluent.contains("clip.reset()"))

        val mica = SourceContract.read("fluent/MicaBackdropDrawable.kt")
        assertTrue(mica.contains("if (!value.isFinite()) return"))
        assertTrue(mica.contains("if (!micaVisible || imageAlpha < 255)"))

        val prismHost = SourceContract.read("host/LumenPrismGlass.kt")
        assertTrue(prismHost.contains("override fun currentDensity(): Float"))
        assertTrue(prismHost.contains("if (currentBinding !== previousBinding)"))

        val sampler = SourceContract.read("material/LiveBackdropSampler.kt")
        assertTrue(sampler.contains("rethrowIfFatal(error, allowOom = true)"))
        assertTrue(sampler.contains("!entry.contentBounds.left.isFinite()"))

        val glow = SourceContract.read("touch/TouchGlowRenderer.kt")
        assertTrue(glow.contains("if (radiusPx.isFinite()) radiusPx.coerceAtLeast(1f) else 1f"))
    }
}
