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
import com.lumen.coacervation.engine.contract.before
import com.lumen.coacervation.engine.material.ControlShadowTextureCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 兵部自适应深层后端回归测试：
 * - `LumenThermalPolicy` / `LumenThermalHub`（API 36 headroom -> API 29 status 隔离与压力映射）
 * - `LumenSurfaceSession` `setQualityPressure()` 在标准 GPU/软件路径与采样间隔真实生效
 * - `ControlShadowTextureCache` & `LumenSurfaceSession` `onTrimCaches()` 释放可重建缓存且不置 `memoryReleased = true`
 * - `LumenSurfaceSession` & `LumenMicaBackdrop` 动态 `density` 变更刷新与 `RenderTargetBackdropHandle` 抹平字段类型
 */
class LumenAdaptiveBackendRegressionTest {

    @Test
    fun thermalPolicyClampsMapsHeadroomStatusAndScalesStandardPathsMonotonically() {
        // clamp & effectivePressure
        assertEquals(0f, LumenThermalPolicy.clampPressure(Float.NaN), 0f)
        assertEquals(0f, LumenThermalPolicy.clampPressure(Float.NEGATIVE_INFINITY), 0f)
        assertEquals(0f, LumenThermalPolicy.clampPressure(-0.5f), 0f)
        assertEquals(1f, LumenThermalPolicy.clampPressure(1.8f), 0f)
        assertEquals(0.75f, LumenThermalPolicy.effectivePressure(0.75f, 0.2f), 0f)
        assertEquals(0.8f, LumenThermalPolicy.effectivePressure(0.2f, 0.8f), 0f)
        assertEquals(0.5f, LumenThermalPolicy.effectivePressure(Float.NaN, 0.5f), 0f)

        // Thermal status mapping (API 29-35)
        assertEquals(0f, LumenThermalPolicy.statusToPressure(-1), 0f)
        assertEquals(0f, LumenThermalPolicy.statusToPressure(0), 0f)
        assertEquals(0.2f, LumenThermalPolicy.statusToPressure(1), 1e-6f)
        assertEquals(0.5f, LumenThermalPolicy.statusToPressure(2), 1e-6f)
        assertEquals(0.75f, LumenThermalPolicy.statusToPressure(3), 1e-6f)
        assertEquals(1f, LumenThermalPolicy.statusToPressure(4), 1e-6f)
        assertEquals(1f, LumenThermalPolicy.statusToPressure(6), 1e-6f)

        // Thermal headroom mapping (API 36+) with explicit device thresholds
        val thresholds = mapOf(1 to 0.70f, 3 to 1.00f, 4 to 1.20f)
        assertEquals(0f, LumenThermalPolicy.headroomToPressure(Float.NaN, Float.NaN, thresholds), 0f)
        assertEquals(0f, LumenThermalPolicy.headroomToPressure(-1f, -0.5f, thresholds), 0f)
        assertEquals(0f, LumenThermalPolicy.headroomToPressure(0.65f, 0.70f, thresholds), 1e-6f)
        // Forecast headroom higher than current headroom drives pressure proactively.
        assertEquals(0.375f, LumenThermalPolicy.headroomToPressure(0.60f, 0.85f, thresholds), 1e-5f)
        assertEquals(0.75f, LumenThermalPolicy.headroomToPressure(1.00f, Float.NaN, thresholds), 1e-6f)
        assertEquals(0.875f, LumenThermalPolicy.headroomToPressure(1.10f, 1.00f, thresholds), 1e-5f)
        assertEquals(1f, LumenThermalPolicy.headroomToPressure(1.25f, 0.90f, thresholds), 1e-6f)
        // Default thresholds when thresholds map is null or invalid.
        assertEquals(0f, LumenThermalPolicy.headroomToPressure(0.79f, Float.NaN, null), 1e-6f)
        assertEquals(0.75f, LumenThermalPolicy.headroomToPressure(1.00f, Float.NaN, null), 1e-6f)
        assertEquals(1f, LumenThermalPolicy.headroomToPressure(1.20f, Float.NaN, null), 1e-6f)

        // Standard GPU / software minIntervalMs widening: 1x at 0f -> 3x at 1f, capped at 1000ms.
        assertEquals(16L, LumenThermalPolicy.adjustedMinIntervalMs(16L, 0f))
        assertEquals(32L, LumenThermalPolicy.adjustedMinIntervalMs(16L, 0.5f))
        assertEquals(40L, LumenThermalPolicy.adjustedMinIntervalMs(16L, 0.75f))
        assertEquals(48L, LumenThermalPolicy.adjustedMinIntervalMs(16L, 1f))
        assertEquals(1_000L, LumenThermalPolicy.adjustedMinIntervalMs(500L, 1f))
        // Zero base interval still gains a positive throttle floor under pressure.
        assertEquals(0L, LumenThermalPolicy.adjustedMinIntervalMs(0L, 0f))
        assertEquals(40L, LumenThermalPolicy.adjustedMinIntervalMs(0L, 0.75f))

        // Standard software pixel cap reduction: 100% at 0f -> 40% at 1f (floor 1024 px).
        assertEquals(100_000, LumenThermalPolicy.adjustedSoftwarePixelBudget(100_000, 0f))
        assertEquals(55_000, LumenThermalPolicy.adjustedSoftwarePixelBudget(100_000, 0.75f))
        assertEquals(40_000, LumenThermalPolicy.adjustedSoftwarePixelBudget(100_000, 1f))
        assertEquals(1_024, LumenThermalPolicy.adjustedSoftwarePixelBudget(1_500, 1f))
        assertEquals(512, LumenThermalPolicy.adjustedSoftwarePixelBudget(512, 1f))

        // Standard GPU capture scale reduction: 100% at 0f -> 50% at 1f (floor 0.25f).
        assertEquals(1f, LumenThermalPolicy.adjustedGpuScale(1f, 0f), 1e-6f)
        assertEquals(0.625f, LumenThermalPolicy.adjustedGpuScale(1f, 0.75f), 1e-6f)
        assertEquals(0.5f, LumenThermalPolicy.adjustedGpuScale(1f, 1f), 1e-6f)
        assertEquals(0.25f, LumenThermalPolicy.adjustedGpuScale(0.3f, 1f), 1e-6f)
        assertEquals(0.2f, LumenThermalPolicy.adjustedGpuScale(0.2f, 1f), 1e-6f)
        assertEquals(0.5f, LumenThermalPolicy.adjustedGpuScale(Float.NaN, 1f), 1e-6f)
    }

    @Test
    fun thermalHubFanoutIsolatesErrorsHandlesReentrancyAndResetsWhenEmpty() {
        val listenersField = LumenThermalHub::class.java.getDeclaredField("listeners").apply { isAccessible = true }
        val backendField = LumenThermalHub::class.java.getDeclaredField("backend").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val listenerMap = listenersField.get(LumenThermalHub) as MutableMap<LumenThermalListener, Unit>

        var backendStops = 0
        val fakeBackend = object : LumenThermalBackend {
            override val currentPressure: Float = 0f
            override fun start(): Boolean = true
            override fun stop() { backendStops++ }
        }

        val receivedA = mutableListOf<Float>()
        val receivedB = mutableListOf<Float>()
        lateinit var listenerC: LumenThermalListener
        val receivedC = mutableListOf<Float>()
        listenerC = LumenThermalListener { p -> receivedC += p }

        val throwingListener = LumenThermalListener {
            throw IllegalStateException("isolated listener failure")
        }
        val reentrantListener = LumenThermalListener { p ->
            receivedA += p
            if (p == 0.5f) {
                listenerMap[listenerC] = Unit
                LumenThermalHub.onPressureSample(0.75f)
            }
        }
        val siblingListener = LumenThermalListener { p -> receivedB += p }

        try {
            // Without listeners, onPressureSample is ignored and currentPressure stays 0f.
            listenerMap.clear()
            backendField.set(LumenThermalHub, fakeBackend)
            LumenThermalHub.onPressureSample(0.8f)
            assertEquals(0f, LumenThermalHub.currentPressure, 0f)
            assertEquals(1, backendStops)

            // With active listeners, errors are isolated and duplicate samples are deduplicated.
            backendField.set(LumenThermalHub, fakeBackend)
            listenerMap[throwingListener] = Unit
            listenerMap[reentrantListener] = Unit
            listenerMap[siblingListener] = Unit

            LumenThermalHub.onPressureSample(0.5f)
            assertEquals(0.75f, LumenThermalHub.currentPressure, 1e-6f)
            assertTrue(receivedA.containsAll(listOf(0.5f, 0.75f)))
            assertTrue(receivedB.containsAll(listOf(0.5f, 0.75f)))
            assertEquals(listOf(0.75f), receivedC)

            // Same value is deduplicated.
            val countBefore = receivedB.size
            LumenThermalHub.onPressureSample(0.75f)
            assertEquals(countBefore, receivedB.size)

            // Removing all listeners stops backend and resets currentPressure to 0f.
            LumenThermalHub.removeListener(throwingListener)
            LumenThermalHub.removeListener(reentrantListener)
            LumenThermalHub.removeListener(siblingListener)
            LumenThermalHub.removeListener(listenerC)
            assertEquals(2, backendStops)
            assertEquals(0f, LumenThermalHub.currentPressure, 0f)
        } finally {
            listenerMap.clear()
            backendField.set(LumenThermalHub, null)
            LumenThermalHub.onPressureSample(0f)
        }
    }

    @Test
    fun thermalBackendsAreStrictlyApiIsolatedWithZeroLeakRelayAndStandardPathsUseEffectivePressure() {
        val api36 = SourceContract.read("runtime/ThermalHeadroomBackendApi36.kt")
        assertTrue(api36.contains("@RequiresApi(36)"))
        assertTrue(api36.contains("PowerManager.OnThermalHeadroomChangedListener"))
        assertTrue(api36.contains("addThermalHeadroomListener(context.mainExecutor, next)"))
        assertTrue(api36.contains("current.target = null"))
        assertTrue(api36.contains("removeThermalHeadroomListener(current)"))

        val api29 = SourceContract.read("runtime/ThermalStatusBackendApi29.kt")
        assertTrue(api29.contains("@RequiresApi(29)"))
        assertTrue(api29.contains("PowerManager.OnThermalStatusChangedListener"))
        assertTrue(api29.contains("addThermalStatusListener(context.mainExecutor, next)"))
        assertTrue(api29.contains("current.target = null"))
        assertTrue(api29.contains("removeThermalStatusListener(current)"))

        val hub = SourceContract.read("runtime/LumenThermalHub.kt")
        val startBackend = hub.after("private fun startBackend(").before("private fun stopBackend()")
        assertTrue(startBackend.contains("if (Build.VERSION.SDK_INT >= 36)"))
        assertTrue(startBackend.contains("ThermalHeadroomBackendApi36(appContext, ::onPressureSample)"))
        assertTrue(startBackend.contains("if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)"))
        assertTrue(startBackend.contains("ThermalStatusBackendApi29(appContext, ::onPressureSample)"))

        val session = SourceContract.read("host/LumenSurfaceSession.kt")
        assertTrue(session.contains("LumenThermalPolicy.effectivePressure(LumenThermalHub.currentPressure, entry.pressureHint)"))
        // Standard GPU Group.onPreDraw path scales minIntervalMs and gpuScale from effectivePressure.
        val preDraw = session.after("override fun onPreDraw(): Boolean").before("private var trailingPosted = false")
        assertTrue(preDraw.contains("val pressure = effectivePressure(entry)"))
        assertTrue(preDraw.contains("LumenThermalPolicy.adjustedMinIntervalMs(entry.config.sampling.minIntervalMs, pressure)"))
        assertTrue(preDraw.contains("LumenThermalPolicy.adjustedGpuScale(options.gpuScale, pressure)"))
        assertTrue(preDraw.contains("current.record(recorder, options, available, gpuScale)"))

        // Standard software path pushes effectivePressure on qualityHint, thermalListener, and lazy register.
        val qualityHint = session.after("internal fun qualityHint(").before("internal fun isBound(")
        assertTrue(qualityHint.contains("it.group?.sampler?.setQualityPressure(it.target, effectivePressure(it))"))
        val thermalPush = session.after("private val thermalListener = LumenThermalListener").before("private val memoryListener")
        assertTrue(thermalPush.contains("entry.group?.sampler?.setQualityPressure(entry.target, effectivePressure(entry))"))
        val softwareDraw = session.after("if (backend != LumenSurfaceBackend.GPU && LumenSurfacePolicy.softwareAllowed(c.sampling))")
            .before("val wantedScale = entry.softwareBlurScale()")
        assertTrue(softwareDraw.contains("group.sampler.setQualityPressure(entry.target, effectivePressure(entry))"))

        // LiveBackdropSampler applies pressure to BOTH minIntervalMs and maxSoftwarePixels.
        val sampler = SourceContract.read("material/LiveBackdropSampler.kt")
        assertTrue(sampler.after("private fun effectiveMinIntervalMs(").before("fun setQualityPressure(")
            .contains("LumenThermalPolicy.adjustedMinIntervalMs("))
        assertTrue(sampler.after("private fun prepare(").before("val margin =")
            .contains("LumenThermalPolicy.adjustedSoftwarePixelBudget(profile.maxSoftwarePixels, entry.pressure)"))
    }

    @Test
    fun trimCachesReleasesRebuildableCachesWithoutSettingMemoryReleased() {
        // Runtime check: ControlShadowTextureCache's memoryListener invokes clear() on LumenMemoryPressureHub.trimCaches().
        val listenerField = ControlShadowTextureCache::class.java
            .getDeclaredField("memoryListener").apply { isAccessible = true }
        val totalBytesField = ControlShadowTextureCache::class.java
            .getDeclaredField("totalBytes").apply { isAccessible = true }
        val listener = listenerField.get(ControlShadowTextureCache) as LumenMemoryPressureListener
        LumenMemoryPressureHub.addListener(listener)
        try {
            totalBytesField.setInt(ControlShadowTextureCache, 4096)
            assertEquals(4096, ControlShadowTextureCache.bytes())
            LumenMemoryPressureHub.trimCaches()
            assertEquals(0, ControlShadowTextureCache.bytes())
            assertEquals(0, ControlShadowTextureCache.count())
        } finally {
            LumenMemoryPressureHub.removeListener(listener)
            ControlShadowTextureCache.clear()
        }

        // LumenSurfaceSession onTrimCaches/trimCaches: releases rebuildable sampler memos + inactive/paused group GPU,
        // NEVER sets memoryReleased = true, and lazy-initializes fallback ComponentCallbacks2.
        val session = SourceContract.read("host/LumenSurfaceSession.kt")
        val memoryBlock = session.after("private val memoryListener =").before("private var trim:")
        assertTrue(memoryBlock.contains("override fun onReleaseGraphics() = releaseGraphics()"))
        assertTrue(memoryBlock.contains("override fun onTrimCaches() = trimCaches()"))

        val lazyTrim = session.after("private fun getOrCreateTrim(): ComponentCallbacks2").before("init {")
        assertTrue(lazyTrim.contains("trim ?: object : ComponentCallbacks2"))
        assertTrue(lazyTrim.contains("override fun onConfigurationChanged(newConfig: Configuration) { refreshDensity() }"))
        assertTrue(lazyTrim.contains("else if (LumenMemoryPressureHub.shouldTrimCaches(level)) trimCaches()"))

        val trimCaches = session.after("public fun trimCaches()").before("public fun releaseGraphics()")
        assertTrue(trimCaches.contains("group.sampler.trimCaches()"))
        assertTrue(trimCaches.contains("if (paused || !group.hasActiveForegroundConsumer())"))
        assertTrue(trimCaches.contains("group.releaseGpu()"))
        assertFalse("trimCaches() must NEVER set memoryReleased = true", trimCaches.contains("memoryReleased"))
        assertFalse("trimCaches() must NEVER downgrade foreground entries to MEMORY_PRESSURE",
            trimCaches.contains("MEMORY_PRESSURE"))

        val sampler = SourceContract.read("material/LiveBackdropSampler.kt")
        val samplerTrim = sampler.after("fun trimCaches()").before("private fun schedulePendingSample(")
        assertTrue(samplerTrim.contains("entry.reference = null"))
        assertTrue(samplerTrim.contains("entry.referenceCanvas = null"))
        assertTrue(samplerTrim.contains("entry.memoBytes = 0L"))
        assertTrue(samplerTrim.contains("entry.hasPublishedInput = false"))
        assertTrue(samplerTrim.contains("if (!inFlight) pictures.clear()"))
        assertFalse("sampler.trimCaches() must preserve live output textures", samplerTrim.contains("entry.release()"))
    }

    @Test
    fun dynamicDensityRefreshAndFlattenedNativeBackdropAndLightweightIsPausedAreWired() {
        val session = SourceContract.read("host/LumenSurfaceSession.kt")
        assertTrue(session.contains("private val densityContext = WeakReference(context)"))
        assertTrue(session.contains("public val isPaused: Boolean get() = paused"))

        val refreshDensity = session.after("internal fun refreshDensity(): Boolean").before("private fun registerThermal()")
        assertTrue(refreshDensity.contains("if (next == density) return false"))
        assertTrue(refreshDensity.contains("density = next"))
        assertTrue(refreshDensity.contains("geometryEpoch++"))
        assertTrue(refreshDensity.contains("groups[i].updateDensity(next)"))
        assertTrue(refreshDensity.contains("entry.drawable.configure()"))
        assertTrue(refreshDensity.contains("entry.rebuild()"))

        // Triggered on configuration change, resume, palette/options update, and pre-draw.
        assertTrue(session.after("public fun resume()").before("public fun trimCaches()").contains("refreshDensity()"))
        assertTrue(session.after("override fun onPreDraw(): Boolean").before("geometryEpoch++").contains("refreshDensity()"))

        // LiveBackdropSampler.updateDensity updates density, releases stale scale buffers, and marks dirty.
        val sampler = SourceContract.read("material/LiveBackdropSampler.kt")
        val updateDensity = sampler.after("fun updateDensity(nextDensity: Float)").before("fun trimCaches()")
        assertTrue(updateDensity.contains("if (!nextDensity.isFinite() || nextDensity <= 0f || nextDensity == density) return"))
        assertTrue(updateDensity.contains("density = nextDensity"))
        assertTrue(updateDensity.contains("entries.orderEntry(index).release()"))
        assertTrue(updateDensity.contains("dirty = true"))

        // LumenMicaBackdrop refreshes density dynamically on refreshPolicy & layerBackground.
        val mica = SourceContract.read("host/LumenMicaBackdrop.kt")
        assertTrue(mica.contains("private fun refreshDensity(): Float"))
        assertTrue(mica.after("public fun layerBackground(").before("public fun diagnostics(").contains("refreshDensity()"))

        // P0-2: Entry.nativeBackdrop field is flattened to non-versioned RenderTargetBackdropHandle (no API 37 field type).
        assertTrue(session.contains("var nativeBackdrop: RenderTargetBackdropHandle? = null"))
        assertFalse(session.contains("var nativeBackdrop: RenderTargetBackdropApi37?"))
        val handle = SourceContract.read("host/RenderTargetBackdropHandle.kt")
        assertFalse(handle.contains("android.graphics.RenderNode"))
        assertFalse(handle.contains("android.graphics.RenderEffect"))
        assertFalse(handle.contains("RequiresApi"))
    }
}
