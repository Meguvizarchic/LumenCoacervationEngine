// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.runtime

import com.lumen.coacervation.engine.contract.SourceContract
import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.assertOrdered
import com.lumen.coacervation.engine.contract.before
import com.lumen.coacervation.engine.glow.GlowContentProbe
import com.lumen.coacervation.engine.glow.GlowContentStatistics
import com.lumen.coacervation.engine.glow.GlowScrollEdgePolicy
import com.lumen.coacervation.engine.liquid.LiquidMemoryPolicy
import com.lumen.coacervation.engine.liquid.LiquidStretchEdge
import com.lumen.coacervation.engine.liquid.LiquidStretchOverscrollPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Wave 2 回归与边界测试：分层内存压力、状态机回滚与防毒化、调度防活锁、数值极值与源码契约。 */
class EngineRuntimeWave2RegressionTest {

    @Test
    fun `tiered memory pressure trims caches on 10 40 60 without touching ui hidden or full release`() {
        assertEquals(
            listOf(10, 40, 60),
            listOf(5, 10, 15, 20, 40, 60, 80).filter(LumenMemoryPressureHub::shouldTrimCaches)
        )
        assertEquals(
            listOf(10, 40, 60),
            listOf(5, 10, 15, 20, 40, 60, 80).filter(LiquidMemoryPolicy::shouldTrimCaches)
        )
        assertFalse(LumenMemoryPressureHub.shouldTrimCaches(20))
        assertFalse(LumenMemoryPressureHub.shouldRelease(20))
        assertFalse(LiquidMemoryPolicy.shouldTrimCaches(20))
        assertFalse(LiquidMemoryPolicy.shouldReleaseGraphics(20))

        var releases = 0
        var trims = 0
        val listener = object : LumenMemoryPressureListener {
            override fun onReleaseGraphics() { releases++ }
            override fun onTrimCaches() { trims++ }
        }
        LumenMemoryPressureHub.addListener(listener)
        try {
            LumenMemoryPressureHub.trimCaches()
            assertEquals(0, releases)
            assertEquals(1, trims)
            LumenMemoryPressureHub.releaseGraphics()
            assertEquals(1, releases)
            assertEquals(1, trims)
        } finally {
            LumenMemoryPressureHub.removeListener(listener)
        }
    }

    @Test
    fun `transient storage unavailability does not poison process skin state and restore rolls back`() {
        val holder = SkinProcessStateHolder()
        var loads = 0
        val unavailable = SkinPrefsReadResult(
            state = SkinPreferenceState.MATERIAL_DEFAULT,
            decodeIssue = SkinPreferenceDecodeIssue.TYPE_MISMATCH,
            recoveryReason = null,
            repairPersisted = false,
            storageAvailable = false
        )
        val confirmed = SkinPreferenceState.confirmedLiquid(9, "attempt-wave2")
        val available = SkinPrefsReadResult(
            state = confirmed,
            decodeIssue = SkinPreferenceDecodeIssue.NONE,
            recoveryReason = SkinRecoveryReason.READY,
            repairPersisted = false,
            storageAvailable = true
        )

        val first = holder.currentIfAvailable { loads++; unavailable }
        val second = holder.currentIfAvailable { loads++; available }
        val third = holder.currentIfAvailable { loads++; error("must reuse cached available state") }

        assertEquals(2, loads)
        assertEquals(SkinPreferenceState.MATERIAL_DEFAULT, first)
        assertEquals(confirmed, second)
        assertEquals(confirmed, third)

        assertFalse(holder.restore(SkinPreferenceState.MATERIAL_DEFAULT) { false })
        assertEquals(confirmed, holder.current { error("unused") })
        assertTrue(holder.restore(SkinPreferenceState.MATERIAL_DEFAULT) { true })
        assertEquals(SkinPreferenceState.MATERIAL_DEFAULT, holder.current { error("unused") })
    }

    @Test
    fun `latest preparation resets scheduled flag when executor throws arbitrary runtime exception`() {
        var shouldThrow = true
        val delivered = mutableListOf<String>()
        val queue = LatestPreparation(
            execute = { task ->
                if (shouldThrow) throw IllegalStateException("executor busy")
                task.run()
            },
            post = { runnable -> runnable.run(); true },
            unavailable = { "unavailable" },
            discard = {}
        )

        queue.submit({ "first" }) { delivered += it }
        assertEquals(listOf("unavailable"), delivered)

        shouldThrow = false
        queue.submit({ "second" }) { delivered += it }
        assertEquals(listOf("unavailable", "second"), delivered)
        queue.close()
    }

    @Test
    fun `material opacity policy and state guard NaN and infinities`() {
        val frame = MaterialOpacityFrame()
        for (kind in MaterialKind.entries) {
            MaterialOpacityPolicy.resolve(kind, Float.NaN, carriesText = true, reduceTransparency = false, out = frame)
            assertTrue(frame.effective.isFinite() && frame.effective in 0f..1f)
            assertTrue(frame.backdrop.isFinite() && frame.fill.isFinite() && frame.blurRadius.isFinite())
        }
        assertEquals(1f, MaterialOpacityPolicy.pow(Float.NaN, 1.5f), 0f)
        assertEquals(1f, MaterialOpacityPolicy.haze(Float.NaN), 0f)
        assertEquals(1f, MaterialOpacityPolicy.clearing(Float.NaN), 0f)
        assertEquals(1f, MaterialOpacityPolicy.gate(Float.NaN, 0f, 1f), 0f)
        assertEquals(1f, MaterialOpacityPolicy.floorMix(Float.NaN, 0.5f), 0f)

        val state = MaterialOpacityState(MaterialKind.FROSTED)
        assertEquals(null, state.frame(Float.NaN))
        assertEquals(null, state.frame(Float.POSITIVE_INFINITY))
    }

    @Test
    fun `glow scroll edge and stretch overscroll policies handle NaN infinities and Int MIN_VALUE`() {
        assertEquals(0f, GlowScrollEdgePolicy.topCoverage(100, Float.NaN), 0f)
        assertEquals(0f, GlowScrollEdgePolicy.bottomCoverage(10, 100, Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, GlowScrollEdgePolicy.quantize(Float.NaN), 0f)
        assertEquals(0f, GlowScrollEdgePolicy.pagerCoverage(Float.NaN, 3) { 0.5f }, 0f)
        assertEquals(0f, GlowScrollEdgePolicy.pagerCoverage(0.5f, 2) { Float.NaN }, 0f)
        val (positions, _) = GlowScrollEdgePolicy.profile(Float.NaN, Float.NaN, 100f)
        assertTrue(positions[0] < positions[1] && positions[1] < positions[2] && positions[2] < positions[3])

        assertEquals(1f, LiquidStretchOverscrollPolicy.normalizedDistance(Int.MIN_VALUE, 1000), 0f)
        assertEquals(0.5f, LiquidStretchOverscrollPolicy.displacement(Float.NaN, 1000, LiquidStretchEdge.TOP), 0f)
        assertEquals(0, LiquidStretchOverscrollPolicy.consumedPixels(LiquidStretchEdge.TOP, Float.NaN, 1000))
        assertEquals(0, LiquidStretchOverscrollPolicy.releaseConsumedPixels(LiquidStretchEdge.BOTTOM, Float.POSITIVE_INFINITY, 1000))
        assertEquals(1, LiquidStretchOverscrollPolicy.absorbVelocity(Float.NaN))
        assertEquals(100_000, LiquidStretchOverscrollPolicy.absorbVelocity(Float.POSITIVE_INFINITY))
        assertEquals(100_000, LiquidStretchOverscrollPolicy.absorbVelocity(Float.NEGATIVE_INFINITY))
    }

    @Test
    fun `glow content probe defines explicit pixel budget and statistics rejects overflow`() {
        assertTrue(GlowContentProbe.MAX_SLOT_SIDE_PX in 1..512)
        assertTrue(GlowContentProbe.MAX_SLOT_PIXELS.toLong() * 4L <= 256L * 1024L)
        try {
            GlowContentStatistics.measure(IntArray(4), 0, 2, FloatArray(4))
            fail("zero width must be rejected")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        try {
            GlowContentStatistics.measure(IntArray(4), 65_536, 65_536, FloatArray(65_536))
            fail("32-bit area overflow must be rejected")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun `wave 2 runtime and liquid hardening contracts remain in place`() {
        val repo = SourceContract.read("runtime/SkinRepository.kt")
        val notify = repo.after("private fun notifyFallbackListeners(").before("private fun dispatchFallbackListeners(")
        assertTrue(notify.contains("if (handler.post { dispatchFallbackListeners(listeners, owner) }) return"))
        assertFalse(notify.contains("Looper.myLooper() !== main"))

        val engine = SourceContract.read("LumenEngine.kt")
        val prewarm = engine.after("public fun prewarmShaders()").before("public fun releaseGraphics()")
        assertTrue(prewarm.contains("Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU"))
        assertTrue(prewarm.contains("SurfaceShaderPrewarmApi33.prewarm()"))

        val backdrop = SourceContract.read("liquid/LiquidBackdropSource.kt")
        assertTrue(backdrop.contains("@Volatile private var closed = false"))
        assertTrue(backdrop.contains("composedMaskA") && backdrop.contains("composedMaskB"))

        val renderer = SourceContract.read("liquid/LiquidActivityRenderer.kt")
        val capture = renderer.after("private fun requestRealtimeCapture(").before("private fun handleRealtimeCaptureResult(")
        capture.assertOrdered("val ticket = captureRequests.begin() ?: return", "feedback.buildSuppressionMask(")
        val worker = renderer.after("private fun onCaptureWorker(").before("private fun releaseSuppressionUnderlay(")
        assertTrue(worker.contains("captureThread?.isAlive == true"))
        val fatal = renderer.after("private fun dispatchFatalFailure()").before("private fun scheduleHealthConfirmationAfterDraw()")
        assertTrue(fatal.contains("mainHandler.post(deliver)"))
        assertTrue(renderer.contains("chromeUnderlayDrawer"))
        val resolve = renderer.after("private fun resolveSamplingMatrix(").before("internal fun drawRoot(")
        assertTrue(resolve.contains("val drawingTime = root.drawingTime"))
        assertTrue(resolve.contains("drawingTime != 0L && rootInverseValid && rootInverseView === root && rootInverseDrawingTime == drawingTime"))
        val notifyPos = renderer.after("override fun notifyPositionChanged()").before("override fun notifyScrollPositionChanged(")
        assertTrue(notifyPos.contains("invalidateRootInverse()"))

        val hub = SourceContract.read("runtime/LumenMemoryPressureHub.kt")
        assertTrue(hub.contains("existing.looper === main"))
    }
}
