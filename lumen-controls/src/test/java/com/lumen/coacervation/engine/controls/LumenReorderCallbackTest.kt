// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.controls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LumenReorderCallbackTest {
    /** 落位滑行随距离走：短拖不拖沓、长拖不"撞回去"，有上下限。 */
    @Test fun dropSettleDurationGrowsWithDistanceAndIsBounded() {
        assertEquals(LumenReorderCallback.DROP_SETTLE_MIN_MS, LumenReorderCallback.dropSettleDurationMs(0f))
        assertEquals(LumenReorderCallback.DROP_SETTLE_MIN_MS, LumenReorderCallback.dropSettleDurationMs(-50f))
        assertEquals(LumenReorderCallback.DROP_SETTLE_MIN_MS, LumenReorderCallback.dropSettleDurationMs(Float.NaN))
        assertEquals(LumenReorderCallback.DROP_SETTLE_MIN_MS, LumenReorderCallback.dropSettleDurationMs(Float.POSITIVE_INFINITY))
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

    @Test fun tailWindowRespectsSystemAndMotionDurationScales() {
        assertEquals(0L, LumenReorderCallback.tailWindowMs(220L, 0f, 1f))
        assertEquals(0L, LumenReorderCallback.tailWindowMs(220L, 1f, 0f))
        assertEquals(440L, LumenReorderCallback.tailWindowMs(220L, 2f, 1f))
        assertEquals(1760L, LumenReorderCallback.tailWindowMs(220L, 2f, 4f))
        assertEquals(220L, LumenReorderCallback.tailWindowMs(220L, Float.NaN, -1f))
    }

    /**
     * 跟手拖动与回位只改 translation，不重录显示列表：不逐帧通知宿主的话，带引擎表面的行会停在旧采样原点，
     * 放手后才突然对齐（适配标准 §4 把拖拽排序列为必须逐帧通知的场景）。
     */
    @Test fun everyHeldFrameNotifiesTheHostAndTheLoopStopsWithTheDrag() {
        val source = reorderCallbackSource()
        assertTrue(source.contains("private val onVisualMovement: ((View) -> Unit)? = null"))
        assertTrue("拾起时开始跟帧", source.contains("moved = WeakReference(view)") && source.contains("held = true"))
        assertTrue("松手后由按时长倍率缩放的时间窗兜住回位与还原动画",
            source.contains("held = false") &&
                source.contains("tailWindowMs(") &&
                source.contains("DROP_SETTLE_MAX_MS + DROP_RESTORE_MS"))
        assertTrue("回位结束按变换变更通知并跟到还原动画结束",
            source.contains("maxOf(notifyUntil, SystemClock.uptimeMillis() + windowMs)") &&
                source.contains("if (transformChanged(viewHolder.itemView)) onVisualMovement?.invoke(viewHolder.itemView)"))
        assertTrue("逐帧回调按实际变换变更节流",
            source.contains("if (transformChanged(view)) onVisualMovement?.invoke(view)"))
        assertTrue("没接通知或已释放时不产生逐帧回调",
            source.contains("if (disposed || framesPosted || onVisualMovement == null) return"))
        assertTrue("提供 dispose() 停掉待执行回调",
            source.contains("public fun dispose()"))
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
