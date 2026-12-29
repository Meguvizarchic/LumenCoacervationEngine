// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.motion

import com.lumen.coacervation.engine.contract.MotionSource
import com.lumen.coacervation.engine.interaction.ElasticGlowTuning
import com.lumen.coacervation.engine.interaction.ElasticTransform
import com.lumen.coacervation.engine.motion.expansion.ExpansionMotionPolicy
import com.lumen.coacervation.engine.widget.LumenSliderPolicy
import com.lumen.coacervation.engine.widget.NavigationBarPrismPolicy
import com.lumen.coacervation.engine.host.LumenMaterialOpacityTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-JVM numerical & hardening regressions across lumen-motion. */
class MotionHardeningRegressionTest {

    @Test fun recoilPolicyGuardsNonFiniteDensityZeroDimensionsAndNaNDepth() {
        assertTrue(ReturnRecoilPolicy.restTolerance(100f, 100f, Float.NaN).isFinite())
        assertTrue(ReturnRecoilPolicy.restTolerance(100f, 100f, 0f) > 0f)
        assertTrue(ReturnRecoilPolicy.restTolerance(0f, 100f, -2f) > 0f)
        assertEquals(0f, ReturnRecoilPolicy.textDepth(Float.NaN), 0f)
        val original = ElasticTransform(10f, 20f, 1f, 1f)
        val out = ReturnRecoilPose()
        ReturnRecoilPolicy.transform(
            width = 0f,
            height = 0f,
            pivotX = 0f,
            pivotY = 0f,
            original = original,
            insets = ReturnRecoilEdges(5f, 5f, 5f, 5f),
            driftX = 2f,
            driftY = 3f,
            room = ReturnRecoilEdges(10f, 10f, 10f, 10f),
            out = out
        )
        assertEquals(1f, out.scaleX, 0f)
        assertEquals(1f, out.scaleY, 0f)
        assertEquals(10f, out.translationX, 0f)
        assertEquals(20f, out.translationY, 0f)
    }

    @Test fun expansionSpringGuardsNaNAndInfinityTimeSteps() {
        val spring = ExpansionMotionPolicy.Spring().apply {
            p = 0.25f
            v = 1f
            target = 1f
        }
        spring.step(Float.NaN)
        assertTrue(spring.p.isFinite() && spring.v.isFinite())
        spring.step(Float.POSITIVE_INFINITY)
        assertTrue(spring.p.isFinite() && spring.v.isFinite())
    }

    @Test fun slidingSelectionAndBezierGuardNaNAndNonPositiveDuration() {
        val motion = SlidingSelectionMotion(durationMs = 0L)
        val current = floatArrayOf(0f, 0f, 100f, 40f)
        val vel = floatArrayOf(0f, Float.NaN, 0f, 0f)
        val dest = floatArrayOf(0f, 60f, 100f, 100f)
        motion.start(current, vel, dest)
        assertTrue(motion.progress(Float.NaN).isFinite())
        val out = FloatArray(4)
        motion.edgeVelocity(Float.NaN, out)
        assertTrue(out.all { it.isFinite() })
        assertEquals(0f, SlidingSelectionHighlight.coverage(Float.NaN, 10f, 0f, 10f), 0f)
        assertEquals(0f, SlidingSelectionMotion.EMPHASIZED_DECELERATE.value(Float.NaN), 0f)
    }

    @Test fun prismSquashGlowTuningAndSliderLabelGuardNaN() {
        assertEquals(1f, NavigationBarPrismPolicy.squashX(Float.NaN, 1f), 0f)
        assertEquals(1f, NavigationBarPrismPolicy.squashY(1f, Float.NaN), 0f)
        assertEquals(128, ElasticGlowTuning.baseAlpha(128, Float.NaN))
        assertEquals(40f, ElasticGlowTuning.radius(40f, Float.POSITIVE_INFINITY), 0f)
        assertEquals("0", LumenSliderPolicy.defaultLabel(Float.NaN, 0.1f))
        assertEquals("0.0", LumenSliderPolicy.defaultLabel(0.0001f, 0.01f))
    }

    @Test fun opacityScopeReentrancyAndCycleHardening() {
        val noMainCheck: () -> Unit = {}

        // 1. Re-entrant unregister(t2, restore = 1f) inside t1.setMaterialOpacity must NOT be overwritten by apply().
        val scope = LumenMaterialOpacityScope(1f, noMainCheck)
        var t2Opacity = 1f
        var t2Calls = 0
        val t2 = object : LumenMaterialOpacityTarget {
            override fun setMaterialOpacity(value: Float) { t2Opacity = value; t2Calls++ }
            override fun materialOpacity(): Float = t2Opacity
            override fun effectiveMaterialOpacity(): Float = t2Opacity
        }
        var shouldUnregister = false
        val t1 = object : LumenMaterialOpacityTarget {
            var current = 1f
            override fun setMaterialOpacity(value: Float) {
                current = value
                if (shouldUnregister) {
                    shouldUnregister = false
                    scope.unregister(t2, restore = 1f)
                }
            }
            override fun materialOpacity(): Float = current
            override fun effectiveMaterialOpacity(): Float = current
        }
        scope.register(t1)
        scope.register(t2)
        t2Calls = 0
        shouldUnregister = true
        scope.set(0.4f)
        assertEquals("Restored opacity must not be overwritten after re-entrant unregister", 1f, t2Opacity, 0f)
        assertEquals("t2 should only receive restore(1f), not stale 0.4f", 1, t2Calls)
        // Subsequent updates must not touch unregistered t2.
        scope.set(0.2f)
        assertEquals(1f, t2Opacity, 0f)
        assertEquals(1, t2Calls)

        // 2. Re-entrant unregister(t) followed by register(t) in same apply() must survive flushDeferred().
        val scope2 = LumenMaterialOpacityScope(1f, noMainCheck)
        var revivedOpacity = 1f
        val revived = object : LumenMaterialOpacityTarget {
            override fun setMaterialOpacity(value: Float) { revivedOpacity = value }
            override fun materialOpacity(): Float = revivedOpacity
            override fun effectiveMaterialOpacity(): Float = revivedOpacity
        }
        var doRevive = false
        val driver = object : LumenMaterialOpacityTarget {
            var current = 1f
            override fun setMaterialOpacity(value: Float) {
                current = value
                if (doRevive) {
                    doRevive = false
                    scope2.unregister(revived, restore = 1f)
                    scope2.register(revived, base = 0.5f)
                }
            }
            override fun materialOpacity(): Float = current
            override fun effectiveMaterialOpacity(): Float = current
        }
        scope2.register(driver)
        scope2.register(revived)
        doRevive = true
        scope2.set(0.6f)
        assertEquals(0.3f, revivedOpacity, 1e-6f)
        scope2.set(0.4f)
        assertEquals("Re-registered target must remain registered after flushDeferred()", 0.2f, revivedOpacity, 1e-6f)

        // 3. Re-entrant close() inside t1.setMaterialOpacity must stop iterating t2 immediately.
        val scope3 = LumenMaterialOpacityScope(1f, noMainCheck)
        var afterCloseCalls = 0
        val second = object : LumenMaterialOpacityTarget {
            var v = 1f
            override fun setMaterialOpacity(value: Float) { v = value; afterCloseCalls++ }
            override fun materialOpacity(): Float = v
            override fun effectiveMaterialOpacity(): Float = v
        }
        var closeNow = false
        val first = object : LumenMaterialOpacityTarget {
            var v = 1f
            override fun setMaterialOpacity(value: Float) {
                v = value
                if (closeNow) { closeNow = false; scope3.close() }
            }
            override fun materialOpacity(): Float = v
            override fun effectiveMaterialOpacity(): Float = v
        }
        scope3.register(first)
        scope3.register(second)
        afterCloseCalls = 0
        closeNow = true
        scope3.set(0.5f)
        assertEquals("Closed scope must not dispatch to subsequent targets", 0, afterCloseCalls)

        // 4. Cycle detection rejects mutual scope registration.
        val a = LumenMaterialOpacityScope(1f, noMainCheck)
        val b = LumenMaterialOpacityScope(1f, noMainCheck)
        a.register(b)
        assertThrows(IllegalArgumentException::class.java) { b.register(a) }
    }

    @Test fun hardeningContractsHoldAcrossMotionModules() {
        val opacity = MotionSource.file("LumenMaterialOpacityScope")
        assertTrue(opacity.contains("containsScope("))
        assertTrue(opacity.contains("MAX_SETTLE_SECONDS"))
        assertTrue(opacity.contains("deferredRemovals"))
        assertTrue(opacity.contains("removeDeferred(target)"))
        assertTrue(opacity.contains("if (closed || i >= targets.size) break"))

        val portal = MotionSource.file("ElasticOverflowPortal")
        assertTrue(portal.contains("LocalViewDrawing.draw(source, canvas)"))
        assertTrue(portal.contains("rethrowIfFatalMotionError(error)"))
        assertTrue(portal.contains("host.removeCallbacks(failureReceipt)"))

        val prism = MotionSource.file("PrismSelectionRenderer")
        assertTrue(prism.contains("clearMask()"))
        assertTrue(prism.contains("instanceMaskShaderApi33"))
        assertTrue(prism.contains("val hadBoundMask = mask != null && boundShaderMask === mask"))

        val modal = MotionSource.file("LumenModalPresenter")
        assertTrue(modal.contains("if (activity.isFinishing || activity.isDestroyed) return"))
        assertTrue(modal.contains("if (!tornDown)"))
        assertTrue(modal.contains("Build.VERSION_CODES.VANILLA_ICE_CREAM"))
        assertTrue(modal.contains(".onFailure(::rethrowIfFatalMotionError)"))

        val reorder = MotionSource.file("ReorderDepthMotion")
        assertTrue(reorder.contains("public fun cancel()"))
        assertTrue(reorder.contains("public fun dispose()"))

        val selection = MotionSource.file("LumenSlidingSelection")
        assertTrue(selection.contains("indicatorBackground: Drawable? = null"))
        assertTrue(selection.contains("public fun refreshHighlights()"))
        assertFalse(selection.contains("horizontalOverflowBackdrop"))
    }
}
