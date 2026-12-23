// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.widget

import com.lumen.coacervation.engine.contract.MotionSource
import com.lumen.coacervation.engine.contract.assertOrdered
import com.lumen.coacervation.engine.contract.normalizedWhitespace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "触点光晕可达空间"（`GlowFrame.pileRoomPx`）的重复已收敛到 [reachablePileRoomFor]，
 * 底栏（[LumenNavigationBar]）与分段条（[LumenSegmentScrubBar]）共用 [TouchGlowOverlayView]，
 * 与 `ElasticInteractionController.TouchHighlight` 共享同一取数口径。
 *
 * 护栏锁两件事：口径本身（实时整数屏位 + 视图自身矩形 + 调用方给的 bounds）不被悄悄改写，
 * 以及光晕宿主不再各自内联 `getLocationOnScreen` / `displayMetrics` 或复制私有 `GlowView`。
 */
class GlowPileRoomContractTest {
    private val helper = MotionSource.file("TouchGlowPileRoom")

    @Test fun theProbeKeepsItsOriginalScreenRectAndOrder() {
        val body = helper.normalizedWhitespace()
        // 屏位取实时值（含当前平移），随后才读屏幕尺寸；顺序与改写前逐字相同。
        body.assertOrdered("getLocationOnScreen(screenLocation)", "val metrics = resources.displayMetrics")
        // 视图矩形用视图自己的 width/height，判越界用调用方给的 bounds——两者不可互换。
        assertTrue(body.contains(
            "return reachablePileRoomPx(screenLocation[0], screenLocation[1], " +
                "screenLocation[0] + width, screenLocation[1] + height, " +
                "metrics.widthPixels, metrics.heightPixels, " +
                "touchLocalX, touchLocalY, boundsWidth, boundsHeight)"
        ))
        assertTrue(helper.contains("screenLocation: IntArray"))
        // 绘制路径零分配：屏位缓冲由调用方持有，helper 内不得新建数组或对象。
        assertFalse(MotionSource.code(helper).contains("IntArray("))
        assertFalse(MotionSource.code(helper).contains("FloatArray("))
    }

    @Test fun allGlowSurfacesShareTheOverlayAndDelegateToTheSameProbe() {
        val overlay = MotionSource.file("TouchGlowOverlayView").normalizedWhitespace()
        val controller = MotionSource.file("ElasticInteractionController").normalizedWhitespace()
        assertTrue(overlay.contains(
            "frame.pileRoomPx = reachablePileRoomFor(screenLoc, touchX, touchY, barWidth.toFloat(), barHeight.toFloat())"
        ))
        // 控制器传的是构造期快照 width/height，不是 view.width.toFloat()——别把它合并成同一个口径。
        assertTrue(controller.contains(
            "frame.pileRoomPx = view.reachablePileRoomFor(screenLoc, touchX, touchY, width, height)"
        ))
        // 底栏与分段条都共用 TouchGlowOverlayView，不再各自复制私有 GlowView 或直接调探针。
        for (host in listOf("LumenNavigationBar", "LumenSegmentScrubBar")) {
            val source = MotionSource.code(MotionSource.file(host))
            assertTrue(host, source.contains("TouchGlowOverlayView("))
            assertFalse(host, source.contains("class GlowView"))
            assertFalse(host, source.contains("reachablePileRoomFor("))
            assertFalse(host, source.contains("reachablePileRoomPx"))
        }
        // 共享覆盖层与弹性控制器都不再各自取屏位，也不再直接调用引擎的纯几何函数（只看代码，不看注释）。
        val owners = listOf(
            "TouchGlowOverlayView" to "updateGesture",
            "ElasticInteractionController" to "update"
        )
        for ((file, function) in owners) {
            val source = MotionSource.file(file)
            assertEquals(file, 1, Regex("reachablePileRoomFor\\(").findAll(source).count())
            assertFalse(file, source.contains("reachablePileRoomPx"))
            val glow = MotionSource.code(MotionSource.functions(source, function).single())
            assertTrue(file, glow.contains("frame.pileRoomPx = "))
            assertFalse(file, glow.contains("getLocationOnScreen"))
            assertFalse(file, glow.contains("displayMetrics"))
        }
    }
}
