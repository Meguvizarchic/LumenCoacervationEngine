// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.widget

import com.lumen.coacervation.engine.contract.MotionSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rules the slider can only keep by how it is written (ENGINEERING_RULES §2, §3, §5; 适配标准 §12.1). */
class LumenSliderContractTest {
    private val slider = MotionSource.code(MotionSource.file("LumenSlider"))
    private val policy = MotionSource.code(MotionSource.file("LumenSliderPolicy"))
    private val hdr = MotionSource.code(MotionSource.file("SliderHdrHighlightApi34"))

    private val allocations = listOf("Paint(", "RectF(", "Path(", "Matrix(", "LinearGradient(", "RadialGradient(",
        "PorterDuffColorFilter(", "GradientDrawable(", "LiquidChoiceDrawable(", "intArrayOf(", "floatArrayOf(",
        "String.format", "toString()", "BlurMaskFilter(", "RenderEffect", "saveLayer")

    private fun assertNoAllocation(name: String, body: String) {
        // Word-start match: `clipPath(` is a call on an existing Path, not `Path(`.
        for (token in allocations) {
            assertFalse("$name allocates via $token", Regex("(?<![A-Za-z.])" + Regex.escape(token)).containsMatchIn(body))
        }
    }

    @Test fun drawAndFramePathsAllocateNothing() {
        val perFrame = listOf("dispatchDraw", "onDraw", "drawCapsule", "drawClassic", "drawTicks", "drawFluentTicks",
            "drawHighlight", "drawIcon", "applyVisuals", "onFrame", "setFill", "setPress", "updateDrag")
        for (name in perFrame) {
            val bodies = MotionSource.functions(slider, name)
            assertTrue("$name not found", bodies.isNotEmpty())
            bodies.forEach { assertNoAllocation(name, it) }
        }
        // The frame callback is one long-lived field, not a lambda per post.
        assertEquals(1, Regex("FrameCallback \\{").findAll(slider).count())
        assertTrue(slider.contains("postFrameCallback(frameCallback)"))
    }

    @Test fun hdrTypesStayInTheApi34IsolationClass() {
        for (token in listOf("Color.pack", "ColorSpace", "hdrSdrRatio", "isHdrSdrRatioAvailable", "longArrayOf")) {
            assertFalse("$token outside the isolation class", slider.contains(token) || policy.contains(token))
            assertTrue(hdr.contains(token))
        }
        assertTrue(hdr.contains("@RequiresApi(34)"))
        assertTrue("HDR gain is a linear luminance ratio and must pack in LINEAR_EXTENDED_SRGB",
            hdr.contains("ColorSpace.Named.LINEAR_EXTENDED_SRGB"))
        assertFalse("sRGB gamma EXTENDED_SRGB over-exposes linear HDR gain",
            hdr.contains("ColorSpace.Named.EXTENDED_SRGB"))
        // Every use is behind a lint-visible SDK check.
        Regex("SliderHdrHighlightApi34\\.").findAll(slider).forEach { match ->
            val before = slider.substring(maxOf(0, match.range.first - 200), match.range.first)
            assertTrue("unguarded HDR call", before.contains("Build.VERSION.SDK_INT >= 34"))
        }
    }

    @Test fun noReflectionAndPolicyHasNoAndroidGraphics() {
        val raw = MotionSource.file("LumenSlider") + MotionSource.file("LumenSliderPolicy") + MotionSource.file("LumenSliderOptions")
        for (token in listOf("Class.forName", "getDeclaredField", "getDeclaredMethod", "java.lang.reflect")) {
            assertFalse(token, raw.contains(token))
        }
        assertFalse(MotionSource.file("LumenSliderPolicy").contains("import android."))
    }

    @Test fun engineExcludesTheSliderFromElasticAndPaging() {
        val elastic = MotionSource.code(MotionSource.file("ElasticInteractionController"))
        assertTrue(elastic.contains("view is AbsSeekBar ||\n            view is LumenSlider ||") ||
            Regex("view is AbsSeekBar \\|\\|\\s+view is LumenSlider").containsMatchIn(elastic))
        val pager = MotionSource.code(MotionSource.file("LumenPagePager"))
        assertTrue(pager.contains("view is SeekBar || view is LumenSlider"))
    }

    @Test fun gestureYieldsToScrollingParentsUntilHorizontal() {
        // DOWN must not lock the parent: only a decided horizontal drag disallows interception along the ancestor chain.
        val down = slider.substringAfter("MotionEvent.ACTION_DOWN ->").substringBefore("MotionEvent.ACTION_MOVE ->")
        assertFalse(down.contains("requestDisallowInterceptTouchEvent(true)"))
        assertFalse(down.contains("requestAncestorsDisallowIntercept(true)"))
        assertTrue(MotionSource.functions(slider, "startDrag").single().contains("requestAncestorsDisallowIntercept(true)"))
        assertTrue(MotionSource.functions(slider, "finishDrag").single().contains("requestAncestorsDisallowIntercept(false)"))
        assertTrue(MotionSource.functions(slider, "cancelInteraction").single().contains("requestAncestorsDisallowIntercept(false)"))
        assertFalse(slider.contains("parent?.requestDisallowInterceptTouchEvent"))
        assertTrue(slider.contains("shouldDelayChildPressedState()"))
    }

    @Test fun frameScalingDisableParityAndCancelSettlementArePreserved() {
        val onFrame = MotionSource.functions(slider, "onFrame").single()
        assertTrue(onFrame.contains("AnimatorDurationScale.current(context)"))
        assertTrue(onFrame.contains("Policy.scaledFrameDt("))
        val cancel = MotionSource.functions(slider, "cancelInteraction").single()
        assertTrue(cancel.contains("stretch.atRest"))
        assertTrue(cancel.contains("retargetInner()"))
        assertTrue(cancel.contains("scheduleFrame()"))
        val setEnabled = MotionSource.functions(slider, "setEnabled").single()
        assertTrue(setEnabled.contains("syncThumbEnabled()"))
        assertTrue(setEnabled.contains("cancelInteraction()"))
        val syncThumb = MotionSource.functions(slider, "syncThumbEnabled").single()
        assertTrue(syncThumb.contains("kind == SliderKind.FLUENT || kind == SliderKind.MICA"))
        val capsule = MotionSource.functions(slider, "drawCapsule").single()
        assertTrue(capsule.contains("FluentSliderTokens.accent("))
    }

    @Test fun prismLensNeverSamplesTheBackgroundAndControllersAreClosed() {
        // A sampled glass needs an opaque source; the slider's track is mostly transparent, so sampling it shows
        // the glass's opaque fallback (a white block in light theme). The lens draws the track itself instead.
        assertFalse(slider.contains("LumenPrismGlass") || slider.contains("LumenSurfaceSession"))
        assertTrue(MotionSource.functions(slider, "drawPrism").single().contains("trackLayer.drawLens(this)"))
        val release = MotionSource.functions(slider, "releaseMaterials").single()
        assertTrue(release.contains("fluent?.close()"))
        assertTrue(MotionSource.functions(slider, "dispose").single().contains("releaseMaterials()"))
        assertTrue(MotionSource.functions(slider, "dispose").single().contains("removeFrame()"))
        // A host session is never closed by the slider.
        assertFalse(slider.contains("session?.close()") || slider.contains("session.close()"))
    }
}
