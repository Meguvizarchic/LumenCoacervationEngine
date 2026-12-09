package com.lumen.coacervation.engine.widget

import com.lumen.coacervation.engine.contract.MotionSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "触点光晕可达空间"（`GlowFrame.pileRoomPx`）的三处重复已经收敛到 [reachablePileRoomFor]：
 * 底栏 `LumenNavigationBar.GlowView`、分段条 `LumenSegmentScrubBar.GlowView` 与
 * `ElasticInteractionController.TouchHighlight` 只传各自不同的入参，取数口径只有一份。
 *
 * 护栏锁两件事：口径本身（实时整数屏位 + 视图自身矩形 + 调用方给的 bounds）不被悄悄改写，
 * 以及三处调用点不会各自再把 `getLocationOnScreen` / `displayMetrics` 那一段内联回去。
 */
class GlowPileRoomContractTest {
    private val helper = MotionSource.file("TouchGlowPileRoom")
    private fun flat(text: String) = text.replace(Regex("\\s+"), " ")

    @Test fun theProbeKeepsItsOriginalScreenRectAndOrder() {
        val body = flat(helper)
        // 屏位取实时值（含当前平移），随后才读屏幕尺寸；顺序与改写前逐字相同。
        assertTrue(body.contains("getLocationOnScreen(screenLocation)"))
        assertTrue(body.contains("val metrics = resources.displayMetrics"))
        assertTrue(body.indexOf("getLocationOnScreen(screenLocation)") < body.indexOf("val metrics = resources.displayMetrics"))
        // 视图矩形用视图自己的 width/height，判越界用调用方给的 bounds——两者不可互换。
        assertTrue(body.contains(
            "return reachablePileRoomPx( screenLocation[0], screenLocation[1], " +
                "screenLocation[0] + width, screenLocation[1] + height, " +
                "metrics.widthPixels, metrics.heightPixels, " +
                "touchLocalX, touchLocalY, boundsWidth, boundsHeight )"
        ))
        assertTrue(helper.contains("screenLocation: IntArray"))
        // 绘制路径零分配：屏位缓冲由调用方持有，helper 内不得新建数组或对象。
        assertFalse(MotionSource.code(helper).contains("IntArray("))
        assertFalse(MotionSource.code(helper).contains("FloatArray("))
    }

    @Test fun allThreeGlowSurfacesDelegateToTheSameProbe() {
        val bar = flat(MotionSource.file("LumenNavigationBar"))
        val scrub = flat(MotionSource.file("LumenSegmentScrubBar"))
        val controller = flat(MotionSource.file("ElasticInteractionController"))
        assertTrue(bar.contains(
            "frame.pileRoomPx = reachablePileRoomFor( screenLoc, touchX, touchY, barWidth.toFloat(), barHeight.toFloat() )"
        ))
        assertTrue(scrub.contains(
            "frame.pileRoomPx = reachablePileRoomFor( screenLoc, touchX, touchY, barWidth.toFloat(), barHeight.toFloat() )"
        ))
        // 控制器传的是构造期快照 width/height，不是 view.width.toFloat()——别把它合并成同一个口径。
        assertTrue(controller.contains(
            "frame.pileRoomPx = view.reachablePileRoomFor(screenLoc, touchX, touchY, width, height)"
        ))
        // 三处都不再各自取屏位，也不再直接调用引擎的纯几何函数（只看代码，不看注释）。
        val owners = listOf(
            "LumenNavigationBar" to "updateGesture",
            "LumenSegmentScrubBar" to "updateGesture",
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
