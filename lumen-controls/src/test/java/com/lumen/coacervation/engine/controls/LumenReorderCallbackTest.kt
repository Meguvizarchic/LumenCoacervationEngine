package com.lumen.coacervation.engine.controls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LumenReorderCallbackTest {
    /** 落位滑行随距离走：短拖不拖沓、长拖不"撞回去"，有上下限。 */
    @Test fun dropSettleDurationGrowsWithDistanceAndIsBounded() {
        assertEquals(LumenReorderCallback.DROP_SETTLE_MIN_MS, LumenReorderCallback.dropSettleDurationMs(0f))
        assertEquals(LumenReorderCallback.DROP_SETTLE_MIN_MS, LumenReorderCallback.dropSettleDurationMs(-50f))
        assertEquals(236L, LumenReorderCallback.dropSettleDurationMs(100f))
        assertEquals(LumenReorderCallback.DROP_SETTLE_MAX_MS, LumenReorderCallback.dropSettleDurationMs(10_000f))
        var previous = 0L
        for (px in 0..3000 step 10) {
            val duration = LumenReorderCallback.dropSettleDurationMs(px.toFloat())
            assertTrue(duration >= previous)
            assertTrue(duration in LumenReorderCallback.DROP_SETTLE_MIN_MS..LumenReorderCallback.DROP_SETTLE_MAX_MS)
            previous = duration
        }
    }

    /** 拾起放大按卡片尺寸封顶（适配标准 §14.5）：一般行 1.03，大卡片最多长大 8dp。 */
    @Test fun liftScaleIsCappedForLargeCards() {
        val density = 3f
        assertEquals(LumenReorderCallback.LIFT_SCALE, LumenReorderCallback.liftScale((200 * density).toInt(), density), 0f)
        val large = LumenReorderCallback.liftScale((360 * density).toInt(), density)
        assertEquals(1f + 8f * density / (360 * density), large, 1e-6f)
        assertTrue(large < LumenReorderCallback.LIFT_SCALE)
        assertEquals(LumenReorderCallback.LIFT_SCALE, LumenReorderCallback.liftScale(0, density), 0f)
        assertEquals(LumenReorderCallback.LIFT_SCALE, LumenReorderCallback.liftScale(1000, Float.NaN), 0f)
    }

    @Test fun injectedMotionTakesOverTheLiftAndDropVisuals() {
        val source = reorderCallbackSource()
        assertTrue(source.contains("private val motion: ReorderMotion? = null"))
        assertTrue("给了接管实现就不再执行内置放大", source.contains("if (motion != null) {"))
        assertTrue(source.contains("motion.onLift(view, lift)"))
        assertTrue(source.contains("motion.onDrop(viewHolder.itemView)"))
        assertTrue("放大量仍按尺寸封顶后再交给接管实现",
            source.contains("liftScale(maxOf(view.width, view.height), view.resources.displayMetrics.density)"))
    }

    /**
     * 跟手拖动与回位只改 translation，不重录显示列表：不逐帧通知宿主的话，带引擎表面的行会停在旧采样原点，
     * 放手后才突然对齐（适配标准 §4 把拖拽排序列为必须逐帧通知的场景）。
     */
    @Test fun everyHeldFrameNotifiesTheHostAndTheLoopStopsWithTheDrag() {
        val source = reorderCallbackSource()
        assertTrue(source.contains("private val onVisualMovement: ((View) -> Unit)? = null"))
        assertTrue("拾起时开始跟帧", source.contains("moved = WeakReference(view)") && source.contains("held = true"))
        assertTrue("松手后由时间窗兜住回位与还原动画",
            source.contains("held = false") &&
                source.contains("SystemClock.uptimeMillis() + DROP_SETTLE_MAX_MS + DROP_RESTORE_MS"))
        assertTrue("回位结束也要通知一次，并跟到还原动画结束",
            source.contains("maxOf(notifyUntil, SystemClock.uptimeMillis() + DROP_RESTORE_MS)") &&
                source.contains("onVisualMovement?.invoke(viewHolder.itemView)"))
        assertTrue("没接通知的宿主不产生任何逐帧回调",
            source.contains("if (framesPosted || onVisualMovement == null) return"))
        assertTrue("循环只认「还在手上」与时间窗：clearView 不来也一定会停",
            source.contains("if (view == null || !view.isAttachedToWindow || (!held && SystemClock.uptimeMillis() >= notifyUntil))"))
    }

    private fun reorderCallbackSource(): String {
        for (relative in listOf(
            "src/main/java/com/lumen/coacervation/engine/controls/LumenReorderCallback.kt",
            "lumen-controls/src/main/java/com/lumen/coacervation/engine/controls/LumenReorderCallback.kt"
        )) {
            val file = java.io.File(relative)
            if (file.isFile) return file.readText()
        }
        throw AssertionError("LumenReorderCallback.kt not found")
    }
}
