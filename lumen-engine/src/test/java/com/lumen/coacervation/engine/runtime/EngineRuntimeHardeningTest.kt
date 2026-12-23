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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 进程级运行时与柔光/软件采样器硬化测试：
 * - SkinRepository 失败时全局作废并通知同进程其余活跃会话退回柔光；
 * - LumenMemoryPressureHub 非主线程投递主线程；
 * - LumenEngine.selectMaterial 透传 VirtualMachineError 并尊重实时取样持久化返回值；
 * - FrostedMaterialRenderer 统一内存门槛、避免双次祖先遍历与双重失效；
 * - LiveBackdropSampler 追踪 VTO 换代、停止跨线程清空在飞作业列表。
 */
class EngineRuntimeHardeningTest {
    @Test fun skinRepositoryInvalidatesAllSessionsAndNotifiesActiveSessionsOutsideLock() {
        val repo = SourceContract.read("runtime/SkinRepository.kt")
        val report = repo.after("fun reportLiquidValidationFailure(").before("private fun notifyFallbackListeners(")
        assertTrue(report.contains("renderSessions.invalidate()"))
        assertFalse(report.contains("renderSessions.release(owner)"))
        report.assertOrdered("renderSessions.invalidate()", "listenersToNotify?.let")
        val session = SourceContract.read("runtime/ActivitySkinSession.kt")
        assertTrue(session.contains("SkinRepository.addFallbackListener(session.liquidFallbackListener)"))
        assertTrue(session.contains("SkinRepository.removeFallbackListener(liquidFallbackListener)"))
        assertTrue(session.after("private val liquidFallbackListener =").before("fun bindRoot(").contains("retireStaleSession()"))
    }

    @Test fun memoryPressureHubDispatchesOffMainCallsToMainLooper() {
        val hub = SourceContract.read("runtime/LumenMemoryPressureHub.kt")
        val release = hub.after("fun releaseGraphics()").before("private fun dispatchReleaseGraphics()")
        assertTrue(release.contains("Looper.myLooper() !== main"))
        assertTrue(release.contains("handler.post(releaseRunnable)"))
        assertTrue(hub.contains("val hasSystemCallbacks: Boolean get() = systemInstalled"))
    }

    @Test fun lumenEngineSelectMaterialRethrowsVmErrorsAndChecksRealtimeCaptureResult() {
        val engine = SourceContract.read("LumenEngine.kt")
        val select = engine.after("public fun selectMaterial(").before("public fun isRealtimeCaptureEnabled(")
        assertTrue(select.contains("isolate { SkinRepository.beginSelection(context, material) }"))
        assertTrue(select.contains("!LiquidRealtimeCaptureStore.setEnabled(context, realtimeCapture)"))
    }

    @Test fun fatalErrorHelperRethrowsVmErrorsAndIsolatesRecoverableFailures() {
        assertEquals("ok", isolate { "ok" }.getOrNull())
        assertTrue(isolate { throw IllegalStateException("recoverable") }.isFailure)
        try {
            isolate { throw InternalError("vm") }
            fail("VirtualMachineError must not be swallowed")
        } catch (_: InternalError) {
            // expected
        }
        try {
            isolate { throw OutOfMemoryError("oom") }
            fail("OutOfMemoryError must rethrow by default")
        } catch (_: OutOfMemoryError) {
            // expected
        }
        assertTrue(isolate(allowOom = true) { throw OutOfMemoryError("oom") }.isFailure)
        try {
            isolate { throw LinkageError("link") }
            fail("LinkageError must rethrow by default")
        } catch (_: LinkageError) {
            // expected
        }
        assertTrue(isolate(allowLinkageError = true) { throw LinkageError("link") }.isFailure)
    }

    @Test fun frostedRendererUsesSharedMemoryThresholdSingleTraversalAndSingleInvalidation() {
        val frosted = SourceContract.read("material/FrostedMaterialRenderer.kt")
        val trim = frosted.after("override fun onTrimMemory(level: Int)").before("override fun onLowMemory()")
        assertTrue(trim.contains("LumenMemoryPressureHub.shouldRelease(level)"))
        assertFalse(trim.contains("TRIM_MEMORY_RUNNING_LOW"))
        val drawSample = frosted.after("internal fun drawSample(").before("internal fun drawLiveSample(")
        assertTrue(drawSample.contains("SamplingMatrixMath.bitmapToTarget("))
        val accept = frosted.after("private fun acceptBackdrop(").before("internal fun clearRegisteredForDraw()")
        assertTrue(accept.contains("var invalidated = false"))
        assertTrue(accept.contains("if (!invalidated)"))
        val drawable = frosted.after("private class ModernSurfaceDrawable(").before("internal object FrostedMotionSurfaceAlpha")
        assertTrue(drawable.contains("override fun effectiveMaterialOpacity(): Float"))
    }

    @Test fun liveBackdropSamplerTracksObserverIdentityAndAvoidsCrossThreadScratchClear() {
        val sampler = SourceContract.read("material/LiveBackdropSampler.kt")
        assertTrue(sampler.contains("val observer: WeakReference<ViewTreeObserver>"))
        val register = sampler.after("private fun registerSample(").before("fun unregister(")
        assertTrue(register.contains("existingRoot.observer.get() !== observer || !observer.isAlive"))
        val releaseAll = sampler.after("fun releaseAll()").before("fun suspend()")
        assertFalse("Must not clear scratch job lists concurrently with worker threads", releaseAll.contains("secondJobsScratch.clear()"))
        assertFalse("Must not clear scratch job lists concurrently with worker threads", releaseAll.contains("firstJobsScratch.clear()"))
        assertTrue(releaseAll.contains("mainHandler.removeCallbacks(reblur)"))
        assertTrue(sampler.contains("fun readRaw(view: LumenSurfaceTarget, out: RawSampleSnapshot): Boolean"))
        assertTrue(sampler.contains("val hasEntries: Boolean get() = !entries.isEmpty()"))
    }
}
