// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.sample

import android.app.Activity
import android.graphics.Bitmap
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.lumen.coacervation.engine.LumenEngine
import com.lumen.coacervation.engine.model.LumenEffectTuning
import com.lumen.coacervation.engine.model.LumenPalette
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real renderer lifecycle with deterministic thermal and allocation boundaries. */
@SdkSuppress(minSdkVersion = 31)
@RunWith(AndroidJUnit4::class)
class LiquidPerformanceLifecycleRegressionTest {
    private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }
    private fun read(owner: Any, name: String): Any? = field(owner, name).get(owner)
    private fun call(owner: Any, name: String) = owner.javaClass.getMethod(name).invoke(owner)

    private class Thermal(var status: Int) {
        var starts = 0
        var stops = 0
        var closes = 0
        fun monitor(): Any {
            val type = Class.forName("com.lumen.coacervation.engine.liquid.LiquidThermalMonitor")
            return Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
                when (method.name) {
                    "getCurrentThermalStatus" -> status
                    "start" -> { starts++; null }
                    "stop" -> { stops++; null }
                    "close" -> { closes++; null }
                    else -> error("Unexpected thermal method: ${method.name}")
                }
            }
        }
    }

    private fun withRenderer(allocator: (Int, Int) -> Bitmap, test: (Activity, Any, Any, Thermal) -> Unit) {
        ActivityScenario.launch(SurfaceSandboxActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val preferences = activity.getSharedPreferences(LumenEngine.config.storage.realtimeCapturePreferences, 0)
                val key = "fullscreen_realtime_capture_enabled"
                val hadKey = preferences.contains(key)
                val enabled = preferences.getBoolean(key, false)
                assertTrue(preferences.edit().putBoolean(key, true).commit())
                var renderer: Any? = null
                try {
                    val type = Class.forName("com.lumen.coacervation.engine.liquid.LiquidActivityRenderer")
                    renderer = type.declaredConstructors.single {
                        it.parameterCount == 4 && it.parameterTypes[0] == Activity::class.java
                    }.newInstance(activity, LumenPalette.neutral(false), LumenEffectTuning.DEFAULT, allocator)
                    assertEquals("REALTIME_CAPTURE", read(renderer, "effectProfile").toString())
                    val performance = requireNotNull(read(renderer, "performanceController"))
                    val thermal = Thermal(4)
                    field(performance, "thermalMonitor").set(performance, thermal.monitor())
                    test(activity, renderer, performance, thermal)
                } finally {
                    renderer?.let { call(it, "close") }
                    val editor = preferences.edit()
                    if (hadKey) editor.putBoolean(key, enabled) else editor.remove(key)
                    assertTrue(editor.commit())
                }
            }
        }
    }

    @Test fun startAndResumeApplyCurrentThermalBudgetWithoutAChangeCallbackOrBoundRoot() {
        withRenderer({ w, h -> Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) }) { _, renderer, performance, thermal ->
            call(renderer, "onActivityStarted")
            val criticalBudget = read(renderer, "realtimeSamplePixelBudget") as Long
            assertTrue("Initial thermal status must reduce the 1M pixel budget", criticalBudget in 1 until 600_000)
            val duplicate = performance.javaClass.getDeclaredMethod("handleThermalStatusChanged", Int::class.javaPrimitiveType)
                .apply { isAccessible = true }
            duplicate.invoke(performance, 4)
            assertEquals(criticalBudget, read(renderer, "realtimeSamplePixelBudget"))
            call(renderer, "onActivityStopped")
            thermal.status = 0
            call(renderer, "onActivityStarted")
            assertEquals(1_000_000L, read(renderer, "realtimeSamplePixelBudget"))
            call(renderer, "onActivityStopped")
            thermal.status = 3
            call(renderer, "onActivityStarted")
            val severeBudget = read(renderer, "realtimeSamplePixelBudget") as Long
            assertTrue(severeBudget > criticalBudget && severeBudget < 1_000_000L)
            assertEquals(3, thermal.starts)
            assertEquals(2, thermal.stops)
        }
    }

    @Test fun partialBufferAllocationFailureSuspendsResourcesAndRestoresOwnedWindowRequest() {
        var calls = 0
        var first: Bitmap? = null
        withRenderer({ w, h ->
            if (++calls == 2) throw IllegalStateException("Injected second-buffer allocation failure")
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { first = it }
        }) { activity, renderer, performance, thermal ->
            val originalRate = activity.window.attributes.preferredRefreshRate
            val originalMode = activity.window.attributes.preferredDisplayModeId
            call(renderer, "onActivityStarted")
            val refresh = requireNotNull(read(renderer, "refreshRate"))
            refresh.javaClass.getMethod("configure", View::class.java, Int::class.javaPrimitiveType)
                .invoke(refresh, activity.window.decorView, 4)
            val root = View(activity).apply { layout(0, 0, 400, 300) }
            val allocate = renderer.javaClass.getDeclaredMethod("ensureRealtimeCaptureSources", View::class.java)
                .apply { isAccessible = true }
            assertNull(allocate.invoke(renderer, root))
            assertTrue(requireNotNull(first).isRecycled)
            assertEquals(true, read(renderer, "realtimeCaptureSuspended"))
            assertEquals(false, read(performance, "active"))
            assertNull(read(performance, "hintSession"))
            assertEquals(1, thermal.stops)
            assertEquals(originalRate, activity.window.attributes.preferredRefreshRate, 0f)
            assertEquals(originalMode, activity.window.attributes.preferredDisplayModeId)
            call(renderer, "onActivityStarted")
            assertEquals("A permanently suspended renderer must not reopen thermal resources", 1, thermal.starts)
        }
    }

    /**
     * 退到后台只留正在显示的那一块实时截图；回前台补齐另外两块，绑定不变（不闪回稳定底图），
     * 下一次截图写进新补的缓冲。记录 stop 前后实时缓冲的字节。
     */
    @Test fun stoppingKeepsOnlyTheDisplayedCaptureAndReturningRegrowsWithoutRebinding() {
        val allocated = ArrayList<Bitmap>()
        withRenderer({ w, h -> Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { allocated += it } }) { activity, renderer, _, _ ->
            call(renderer, "onActivityStarted")
            val root = View(activity).apply { layout(0, 0, 1080, 2340) }
            val allocate = renderer.javaClass.getDeclaredMethod("ensureRealtimeCaptureSources", View::class.java)
                .apply { isAccessible = true }
            val sources = requireNotNull(allocate.invoke(renderer, root) as List<*>)
            assertEquals(3, sources.size)
            fun bitmapOf(source: Any?) = read(requireNotNull(source), "bitmap") as Bitmap
            fun liveBytes() = (read(renderer, "realtimeCaptureSources") as List<*>).sumOf { bitmapOf(it).allocationByteCount.toLong() }
            val before = liveBytes()
            // 模拟一次已提交的截图：玻璃正在读第二块缓冲。
            val shown = sources[1]
            field(renderer, "realtimeBackdropSource").set(renderer, shown)
            call(renderer, "onActivityStopped")
            val kept = read(renderer, "realtimeCaptureSources") as List<*>
            assertEquals(1, kept.size)
            assertSame(shown, kept[0])
            assertSame("the displayed capture stays bound while stopped", shown, read(renderer, "realtimeBackdropSource"))
            assertEquals(false, read(shown!!, "closed"))
            assertTrue("released buffers are dropped, never recycled", allocated.none { it.isRecycled })
            val afterStop = liveBytes()
            call(renderer, "onActivityStarted")
            val regrown = requireNotNull(allocate.invoke(renderer, root) as List<*>)
            assertEquals(3, regrown.size)
            assertSame(shown, regrown[0])
            assertSame("returning must not rebind the stable backdrop", shown, read(renderer, "realtimeBackdropSource"))
            assertEquals("the next capture writes a freshly regrown buffer", 1, read(renderer, "realtimeCaptureNextIndex"))
            assertEquals(5, allocated.size)
            assertEquals(before, liveBytes())
            android.util.Log.i("Lumen-Bench", "realtimeBuffers beforeStop=$before afterStop=$afterStop regrown=${liveBytes()}")
            assertTrue(afterStop * 3 == before)
        }
    }

    /**
     * 反复开闭弹窗或透明 Activity 会反复触发窗口失焦作废在途截图：即使游标漂移到任意槽位，
     * 选槽逻辑也绝不能选中当前绑定的实时缓冲或上一帧刚解绑的缓冲，避免与 RenderThread 并发竞态。
     */
    @Test fun driftedCursorAndInvalidationsNeverSelectBoundOrPreviousRealtimeBuffer() {
        withRenderer({ w, h -> Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) }) { activity, renderer, _, _ ->
            call(renderer, "onActivityStarted")
            val root = View(activity).apply { layout(0, 0, 1080, 2340) }
            val allocate = renderer.javaClass.getDeclaredMethod("ensureRealtimeCaptureSources", View::class.java)
                .apply { isAccessible = true }
            val select = renderer.javaClass.getDeclaredMethod("selectWritableCaptureIndex", List::class.java)
                .apply { isAccessible = true }
            val rewind = renderer.javaClass.getDeclaredMethod(
                "rewindUnusedCaptureIndex",
                Class.forName("com.lumen.coacervation.engine.liquid.LiquidBackdropSource")
            ).apply { isAccessible = true }
            val sources = requireNotNull(allocate.invoke(renderer, root) as List<*>)
            assertEquals(3, sources.size)

            field(renderer, "realtimeBackdropSource").set(renderer, sources[0])
            field(renderer, "previousRealtimeBackdropSource").set(renderer, sources[2])

            // 无论游标漂移到哪个槽（0/1/2），都只能选中唯一安全槽 1。
            for (drifted in 0..5) {
                field(renderer, "realtimeCaptureNextIndex").setInt(renderer, drifted)
                assertEquals(1, select.invoke(renderer, sources))
            }

            // 未绑定槽 1 作废回退后游标应回到 1；试图对已绑定槽 0 回退必须被忽略。
            field(renderer, "realtimeCaptureNextIndex").setInt(renderer, 2)
            rewind.invoke(renderer, sources[1])
            assertEquals(1, read(renderer, "realtimeCaptureNextIndex"))
            rewind.invoke(renderer, sources[0])
            assertEquals(1, read(renderer, "realtimeCaptureNextIndex"))
        }
    }
}
