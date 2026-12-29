// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.glow

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Picture
import android.graphics.PorterDuff
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.annotation.MainThread
import androidx.core.graphics.createBitmap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ceil
import com.lumen.coacervation.engine.geometry.LocalViewDrawing

/**
 * 悬浮表面下方内容的亮度/细节探针。
 *
 * 与柔光透镜（`LiveBackdropSampler`）同一套分工：主线程只把内容层的绘制指令**录**进 [Picture]
 * （遍历视图树，只有这一步必须在 UI 线程），光栅化与统计全部在后台单线程完成。
 * 采样按 1/[SCALE] 缩放——亮度均值与细节强度都是整块统计量，不需要全分辨率。
 *
 * 单飞：同一时刻至多一批在后台；在飞期间的新请求由调用方记脏、批次回来后续采。
 */
@MainThread
internal class GlowContentProbe(
    private val onSamples: (List<GlowContentSample?>) -> Unit
) : AutoCloseable {
    private class Slot {
        val picture = Picture()
        var width = 0
        var height = 0
        // 以下只在后台线程访问。
        var bitmap: Bitmap? = null
        var canvas: Canvas? = null
        var pixels: IntArray? = null
        var rowLuma: FloatArray? = null
    }

    private val slots = ArrayList<Slot>()
    private val results = ArrayList<GlowContentSample?>(4)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var workerStarted = false
    private val worker: ExecutorService by lazy {
        workerStarted = true
        Executors.newSingleThreadExecutor { task -> Thread(task, "Lumen-GlowProbe").apply { isDaemon = true } }
    }
    private var token = 0
    private var batchCount = 0
    private var batchToken = 0
    private var closed = false
    private val deliverTask = Runnable {
        inFlight = false
        if (!closed && batchToken == token) onSamples(results)
    }
    private val workerTask = Runnable {
        results.clear()
        val count = batchCount
        for (i in 0 until count) {
            val sample = try {
                measure(slots[i])
            } catch (_: RuntimeException) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
            results.add(sample)
        }
        mainHandler.post(deliverTask)
    }

    var inFlight = false
        private set

    /**
     * 录制 [regions]（[content] 局部坐标）下方的画面：先画 [background]（窗口底图），再画 [content]。
     *
     * @return false 表示本次没有发出（已关闭或上一批仍在后台）。
     * @throws RuntimeException 录制本身失败（某个 View 不支持软件绘制）；调用方应永久停用探针。
     */
    fun probe(content: View, regions: List<RectF>, background: (Canvas, RectF) -> Unit): Boolean {
        if (closed || inFlight || regions.isEmpty()) return false
        val count = regions.size
        while (slots.size < count) slots += Slot()
        for (index in 0 until count) {
            val region = regions[index]
            val slot = slots[index]
            val rw = region.width()
            val rh = region.height()
            if (!rw.isFinite() || !rh.isFinite() || rw <= 0f || rh <= 0f ||
                !region.left.isFinite() || !region.top.isFinite()
            ) {
                slot.width = 0
                slot.height = 0
                continue
            }
            var rawW = ceil(rw / SCALE).toInt().coerceAtLeast(1)
            var rawH = ceil(rh / SCALE).toInt().coerceAtLeast(1)
            var scale = SCALE
            val maxSide = maxOf(rawW, rawH)
            if (maxSide > MAX_SLOT_SIDE_PX) {
                val factor = maxSide.toFloat() / MAX_SLOT_SIDE_PX
                scale *= factor
                rawW = ceil(rw / scale).toInt().coerceIn(1, MAX_SLOT_SIDE_PX)
                rawH = ceil(rh / scale).toInt().coerceIn(1, MAX_SLOT_SIDE_PX)
            }
            val area = rawW.toLong() * rawH.toLong()
            if (area > MAX_SLOT_PIXELS) {
                val factor = kotlin.math.sqrt(area.toDouble() / MAX_SLOT_PIXELS.toDouble()).toFloat()
                scale *= factor
                rawW = (rw / scale).toInt().coerceIn(1, MAX_SLOT_SIDE_PX)
                rawH = (rh / scale).toInt().coerceIn(1, MAX_SLOT_SIDE_PX)
            }
            slot.width = rawW
            slot.height = rawH
            val recording = slot.picture.beginRecording(slot.width, slot.height)
            try {
                recording.scale(1f / scale, 1f / scale)
                recording.translate(-region.left, -region.top)
                // 软件绘制对 clipChildren 的子 View 做 quickReject：区域外的卡片整棵跳过。
                recording.clipRect(region)
                background(recording, region)
                LocalViewDrawing.draw(content, recording)
            } finally {
                slot.picture.endRecording()
            }
        }
        batchCount = count
        batchToken = token
        inFlight = true
        try {
            worker.execute(workerTask)
        } catch (error: RuntimeException) {
            inFlight = false
            throw error
        }
        return true
    }

    /** 后台：回放到小位图并统计。位图按尺寸复用，只在尺寸变化时重建。 */
    private fun measure(slot: Slot): GlowContentSample? {
        val width = slot.width
        val height = slot.height
        if (width <= 0 || height <= 0 || width.toLong() * height.toLong() > MAX_SLOT_PIXELS) return null
        var bitmap = slot.bitmap
        if (bitmap == null || bitmap.isRecycled || bitmap.width != width || bitmap.height != height) {
            // 先完整分配新缓冲，成功后再回收旧位图：避免 OOM 时把已 recycle 的位图留在 slot 里。
            val created = createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val newPixels: IntArray
            val newRowLuma: FloatArray
            val newCanvas: Canvas
            try {
                newPixels = IntArray(width * height)
                newRowLuma = FloatArray(width)
                newCanvas = Canvas(created)
            } catch (error: Throwable) {
                created.recycle()
                throw error
            }
            val previous = slot.bitmap
            slot.bitmap = created
            slot.canvas = newCanvas
            slot.pixels = newPixels
            slot.rowLuma = newRowLuma
            previous?.recycle()
            bitmap = created
        }
        val canvas = slot.canvas ?: return null
        val pixels = slot.pixels ?: return null
        val above = slot.rowLuma ?: return null
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        canvas.drawPicture(slot.picture)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        return GlowContentStatistics.measure(pixels, width, height, above)
    }

    override fun close() {
        if (closed) return
        closed = true
        token++
        if (workerStarted) {
            // 在飞批次仍持有位图；关停排在它之后，由最后一个任务释放。
            try {
                worker.execute {
                    for (i in 0 until slots.size) {
                        val slot = slots[i]
                        slot.bitmap?.recycle()
                        slot.bitmap = null
                        slot.canvas = null
                    }
                }
            } catch (_: RuntimeException) {
                // Worker already shut down.
            }
            worker.shutdown()
        }
    }

    internal companion object {
        const val SCALE = 4f
        /** 探针单槽最大边长（px）与像素预算（65,536 px = 256 KiB ARGB_8888，ENGINEERING_RULES §5）。 */
        const val MAX_SLOT_SIDE_PX = 512
        const val MAX_SLOT_PIXELS = 65_536
    }
}

/**
 * 探针的统计核：亮度均值与细节强度。纯函数，与光栅化分开，便于 JVM 测试。
 */
internal object GlowContentStatistics {
    /**
     * 透明像素（没有底图也没有内容的角落）不计入——它们在屏幕上是窗口根背景，不属于"下方内容"。
     *
     * @param above 长度 ≥ [width] 的暂存行，存上一行亮度；调用方负责复用。
     */
    fun measure(pixels: IntArray, width: Int, height: Int, above: FloatArray): GlowContentSample? {
        require(width > 0 && height > 0 && pixels.size.toLong() >= width.toLong() * height.toLong() && above.size >= width)
        var lumaSum = 0.0
        var lumaCount = 0
        var detailSum = 0.0
        var detailCount = 0
        for (y in 0 until height) {
            var left = Float.NaN
            for (x in 0 until width) {
                val color = pixels[y * width + x]
                val luma = if (color ushr 24 < OPAQUE_ENOUGH) Float.NaN else GlowLegibilityPolicy.encodedLuma(color)
                if (!luma.isNaN()) {
                    lumaSum += luma
                    lumaCount++
                    if (!left.isNaN()) { detailSum += abs(luma - left); detailCount++ }
                    if (y > 0 && !above[x].isNaN()) { detailSum += abs(luma - above[x]); detailCount++ }
                }
                left = luma
                above[x] = luma
            }
        }
        if (lumaCount == 0) return null
        return GlowContentSample(
            luma = (lumaSum / lumaCount).toFloat(),
            busyness = if (detailCount == 0) 0f else (detailSum / detailCount).toFloat()
        )
    }

    private const val OPAQUE_ENOUGH = 128
}
