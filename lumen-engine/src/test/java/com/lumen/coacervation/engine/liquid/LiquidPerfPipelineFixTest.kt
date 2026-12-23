// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.liquid

import com.lumen.coacervation.engine.contract.SourceContract
import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.assertOrdered
import com.lumen.coacervation.engine.contract.before
import com.lumen.coacervation.engine.contract.normalizedWhitespace
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guards the Round 1/2 Liquid pipeline performance, lifecycle, and touch fixes. */
class LiquidPerfPipelineFixTest {
    @Test fun blurBackendKeepsSharedRenderNodeOpaqueAndIsolatesTranslucentAlpha() {
        val blur = SourceContract.read("liquid/LiquidBlurBackendApi31.kt")
        val draw = blur.after("override fun drawBackdrop(").before("override fun close(").normalizedWhitespace()
        assertFalse(draw.contains("node.alpha = contentAlpha"))
        assertTrue(draw.contains("node.alpha = 1f"))
        assertTrue(draw.contains("if (alphaInt == 0 || bounds.isEmpty) return"))
        assertTrue(draw.contains("canvas.saveLayerAlpha(clipBounds.left, clipBounds.top, clipBounds.right, clipBounds.bottom, alphaInt)"))
        draw.assertOrdered("drawnSinceSwap = true", "node.alpha = 1f")
    }

    @Test fun realtimeCaptureGatesStaticHostsUnfocusedWindowsAndTranslucentFallback() {
        val renderer = SourceContract.read("liquid/LiquidActivityRenderer.kt")
        val gate = renderer.after("private fun canRunRealtimeCapture()").before("private fun startRealtimeCaptureIfReady(")
            .normalizedWhitespace()
        listOf(
            "!staticBackdropHost",
            "!windowObscured",
            "surfaceViews.isNotEmpty()",
            "root.isAttachedToWindow",
            "root.isShown",
            "root.windowVisibility == View.VISIBLE",
            "backendNeedsCapture()"
        ).forEach { clause -> assertTrue("missing gate clause: $clause", gate.contains(clause)) }

        assertTrue(renderer.contains("if (effectProfile == LiquidEffectProfile.REALTIME_CAPTURE && !staticBackdropHost)"))
        assertTrue(renderer.after("private val performanceController =").before("private val refreshRate =")
            .contains("!staticBackdropHost"))

        val focus = renderer.after("private val windowFocusListener =").before("private val realtimeIdleProbe =")
            .normalizedWhitespace()
        assertTrue(focus.contains("pauseRealtimeOnFocusLoss()"))
        assertTrue(focus.contains("resumeRealtimeOnFocusGain()"))

        val pauseFocus = renderer.after("private fun pauseRealtimeOnFocusLoss()").before("private fun resumeRealtimeOnFocusGain()")
        assertTrue(pauseFocus.contains("stopRealtimeOnNoSurfaces()"))

        listOf(
            renderer.after("private val realtimeDrawListener =").before("private fun glassRegionGatingAvailable()"),
            renderer.after("private val realtimeIdleProbe =").before("private val feedback ="),
            renderer.after("private fun onScrollSettleCheck()").before("private fun clearScrollSuppression()"),
            renderer.after("private fun configureRealtimeRefreshRate(").before("private fun backendNeedsCapture()"),
            renderer.after("private fun resetRealtimeIdle()").before("private fun wakeRealtimeRefresh()"),
            renderer.after("private fun onRealtimeFrame(").before("private fun requestRealtimeCapture("),
            renderer.after("private fun postRealtimeFrameCallback()").before("private fun removeRealtimeFrameCallback("),
            renderer.after("private fun requestRealtimeCapture(").before("private fun handleRealtimeCaptureResult(")
        ).forEach { block ->
            assertTrue(block.contains("canRunRealtimeCapture()"))
        }

        val advance = renderer.after("private fun advanceAfterFailure(").before("private fun dispatchFatalFailure()")
        assertTrue(advance.contains("suspendRealtimeCapture(releaseBuffers = true)"))

        val close = renderer.after("override fun close()").before("private fun removeDrawListenerSafely(")
        assertTrue(close.contains("boundRootObserver"))
        assertTrue(close.contains("removeDrawListenerSafely("))
        val removeSafe = renderer.after("private fun removeDrawListenerSafely(")
        assertTrue(removeSafe.contains("mainHandler.post"))
        assertTrue(removeSafe.contains("removeOnDrawListener(listener)"))
    }

    @Test fun drawSurfaceIsolatesFallbackLayersAndBatchPathsShareAncestorMemo() {
        val renderer = SourceContract.read("liquid/LiquidActivityRenderer.kt")
        val draw = renderer.after("internal fun drawSurface(").before("private fun drawSurfaceLayers(")
        val hardwareDraw = draw.after("val foreignWindow =")
        hardwareDraw.assertOrdered("drawWithFallback {", "drawSurfaceLayers(")
        val mainBranch = hardwareDraw.after("drawWithFallback {")
        assertFalse("drawSurfaceLayers must stay outside drawWithFallback",
            mainBranch.before("drawSurfaceLayers(").contains("drawOpticalRegion("))
        assertTrue(hardwareDraw.after("if (foreignWindow) {").before("} else {").contains("drawOpticalRegion("))

        assertTrue(renderer.after("internal fun registerSurfaceView(").before("override fun notifyPositionChanged()")
            .contains("surfaceCoordinates.withAncestorMemo"))
        assertTrue(renderer.after("override fun notifyScrollPositionChanged(").before("private fun invalidateMovedSurfaces()")
            .contains("surfaceCoordinates.withAncestorMemo"))
        assertTrue(renderer.after("private fun flushSurfaceRefresh(").before("private fun isSurfacePotentiallyVisible(")
            .contains("surfaceCoordinates.withAncestorMemo"))
        assertTrue(renderer.after("private fun requestRealtimeCapture(").before("private fun handleRealtimeCaptureResult(")
            .contains("surfaceCoordinates.withAncestorMemo { buildGlassRegion("))
    }

    @Test fun stretchViewportPreservesUnrelatedAxesAndReleasesStalledEffects() {
        val viewport = SourceContract.read("liquid/LiquidStretchViewport.kt")
        val start = viewport.after("override fun onStartNestedScroll(").before("override fun onNestedScrollAccepted(")
            .normalizedWhitespace()
        assertTrue(start.contains("if (!isAllowedNow()) { finishStretch() return false }"))
        assertTrue(start.contains("return axes and ViewCompat.SCROLL_AXIS_VERTICAL != 0"))

        val dispatch = viewport.after("override fun dispatchTouchEvent(").before("override fun onInterceptTouchEvent(")
            .normalizedWhitespace()
        assertTrue(dispatch.contains("val wasCatching = catchingStretch"))
        assertTrue(dispatch.contains("if (wasCatching && !touchNestedScrollActive) releaseEffects()"))
        assertTrue(viewport.after("override fun onNestedScrollAccepted(").before("override fun onStopNestedScroll(")
            .contains("if (type == ViewCompat.TYPE_TOUCH) touchNestedScrollActive = true"))
        assertTrue(viewport.after("override fun onStopNestedScroll(").before("override fun onNestedPreScroll(")
            .contains("if (isTouch) touchNestedScrollActive = false"))
    }

    @Test fun refreshRateControllerCachesSupportedModesPerDisplayConfiguration() {
        val refresh = SourceContract.read("liquid/LiquidRefreshRateController.kt")
        assertFalse(refresh.contains(".asSequence()"))
        assertTrue(refresh.contains("private fun resolveSupportedModes("))
        val captureCompleted = refresh.after("fun onCaptureCompleted(").before("fun restore()")
        assertTrue(captureCompleted.contains("resolveSupportedModes(display, currentMode)"))
        assertTrue(captureCompleted.contains("applyConfiguration("))
        assertFalse(captureCompleted.contains("configure(boundRoot)"))
        assertTrue(refresh.after("fun resetSession()").before("fun onCaptureCompleted(")
            .contains("cachedDisplayId = Int.MIN_VALUE"))
    }
}
