// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.material

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import com.lumen.coacervation.engine.runtime.LumenMemoryPressureHub
import com.lumen.coacervation.engine.runtime.LumenMemoryPressureListener
import com.lumen.coacervation.engine.runtime.rethrowIfFatal
import kotlin.math.roundToInt

/**
 * 控件阴影纹理的进程级缓存：键是层、纹理空间圆角、留白与模糊/接触带参数。
 *
 * 纹理按 [ControlShadowPolicy.TEXTURE_SCALE] 降采样、按有符号距离直接烘焙
 * （[ControlShadowPolicy.buildAlphaLut] + 逐像素距离查询），不经过模糊、Canvas 或位图往返。
 * 九宫格在目标侧放大回逻辑尺寸。字节预算 [ControlShadowPolicy.MAX_CACHE_BYTES]，
 * 超出按 LRU 逐出；内存告急时整体清空。
 *
 * 预算按**真实工作集**（同屏并存的全部圆角 × 两层）校验，避免 LRU 在循环访问下退化为每帧重建。
 */
internal object ControlShadowTextureCache {
    private const val FAILURE_COOLDOWN_NANOS = 2_000_000_000L

    private val lock = Any()
    private var totalBytes = 0
    private val entries = LongLruCache<Bitmap>()

    @Volatile private var registered = false

    /**
     * 渲染失败（含内存不足）后进入短暂退避，避免每帧重复 OOM 抖动，退避结束或内存释放清空后自动恢复。
     * 阴影是修饰性能力，失败不得冒泡到宿主的绘制栈（`ENGINEERING_RULES.md` §6）。
     */
    @Volatile private var retryAfterNanos = 0L
    @Volatile private var hasCooldown = false

    /**
     * 必须强引用：`LumenMemoryPressureHub` 以 `WeakHashMap` 保存监听器，内联 lambda 在第一次 GC
     * 后就会被回收，而 [registered] 仍为 true，`releaseGraphics()` 将永远清不到缓存。
     */
    private val memoryListener = object : LumenMemoryPressureListener {
        override fun onReleaseGraphics() = clear()
        override fun onTrimCaches() = clear()
    }

    /**
     * 命中或生成 [metrics] 对应的纹理。环境层模糊为 0（只留接触带）或处于失败退避期时返回 null；
     * 接触带层始终可用，失败时同样返回 null（由调用方跳过该层）。
     */
    fun obtain(metrics: ControlShadowPolicy.TextureMetrics): Bitmap? {
        if (metrics.textureSidePx <= 0) return null
        if (metrics.layer == ControlShadowPolicy.Layer.CAST && metrics.textureBlurPx <= 0) return null
        val id = metrics.key
        synchronized(lock) { entries[id]?.let { return it } }
        if (hasCooldown && (System.nanoTime() - retryAfterNanos) < 0L) return null
        // 锁外烘焙：逐像素距离查询不应阻塞其它表面或主线程上的其它绘制。
        // runCatching 覆盖 createBitmap 的内存不足：修饰性失败只跳过本次绘制并短暂退避，不冒泡到宿主。
        val bitmap = runCatching { render(metrics) }.getOrElse { error ->
            rethrowIfFatal(error, allowOom = true)
            retryAfterNanos = System.nanoTime() + FAILURE_COOLDOWN_NANOS
            hasCooldown = true
            return null
        }
        synchronized(lock) {
            entries[id]?.let { existing ->
                // 并发烘焙落败：这张图从未被绘制引用，可以直接释放。
                bitmap.recycle()
                return existing
            }
            // 先记账再插入，随后按字节预算循环淘汰最久未用条目，防止大纹理替换小纹理时突破上限。
            totalBytes += bitmap.byteCount
            entries[id] = bitmap
            while (totalBytes > ControlShadowPolicy.MAX_CACHE_BYTES && entries.size > 1) {
                val evicted = entries.removeEldest() ?: break
                totalBytes -= evicted.byteCount
            }
            hasCooldown = false
            retryAfterNanos = 0L
        }
        register()
        return bitmap
    }

    private fun register() {
        if (registered) return
        registered = true
        LumenMemoryPressureHub.addListener(memoryListener)
    }

    fun clear() = synchronized(lock) {
        entries.clear()
        totalBytes = 0
        hasCooldown = false
        retryAfterNanos = 0L
    }

    /** 测试与诊断用：当前缓存占用字节。 */
    fun bytes(): Int = synchronized(lock) { totalBytes }

    /** 测试与诊断用：当前缓存条目数。 */
    fun count(): Int = synchronized(lock) { entries.size }

    /**
     * 在纹理空间按有符号距离填 alpha：轮廓处达峰，外侧按层剖面衰减，内侧恒为 0。
     * 白色 RGB 由 [android.graphics.PorterDuffColorFilter] 在绘制时替换为阴影颜色。
     */
    private fun render(metrics: ControlShadowPolicy.TextureMetrics): Bitmap {
        val side = metrics.textureSidePx
        val half = side / 2f
        val halfExtent = half - metrics.texturePadPx
        val corner = metrics.textureCornerPx.toFloat()
        val lut = ControlShadowPolicy.buildAlphaLut(metrics)
        val last = lut.size - 1
        val span = metrics.texturePadPx.toFloat().coerceAtLeast(1f)
        val bias = metrics.offsetBias
        val innerTop = metrics.texturePadPx.toFloat()
        val innerHeight = (side - 2 * metrics.texturePadPx).coerceAtLeast(1).toFloat()
        val pixels = IntArray(side * side)
        for (y in 0 until side) {
            val dy = y + 0.5f - half
            val row = y * side
            // 顶光感用竖向增益表达：底部更强、顶部更弱，内边界仍贴着表面轮廓，不产生亮缝。
            val yNorm = ((y + 0.5f - innerTop) / innerHeight).coerceIn(0f, 1f)
            val gain = if (bias == 0f) 1f else ControlShadowPolicy.verticalGain(yNorm, bias)
            for (x in 0 until side) {
                val dx = x + 0.5f - half
                val distance = ControlShadowPolicy.roundedRectDistance(dx, dy, halfExtent, halfExtent, corner)
                var index = (distance / span * last).roundToInt()
                if (index < 0) index = 0 else if (index > last) index = last
                val base = lut[index]
                val alpha = if (gain == 1f) base else (base * gain).roundToInt().coerceIn(0, 255)
                pixels[row + x] = if (alpha == 0) 0 else (alpha shl 24) or 0x00FFFFFF
            }
        }
        val bitmap = createBitmap(side, side, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, side, 0, 0, side, side)
        bitmap.prepareToDraw()
        return bitmap
    }
}

/**
 * 零装箱的原始 `Long` 键 LRU 表（开地址哈希索引 + 数组双链表），纯 Kotlin 实现可在 JVM 上单测。
 * 稳态查询与淘汰均 O(1) 且不产生 `java.lang.Long` 装箱或节点对象分配。
 */
internal class LongLruCache<V : Any>(initialCapacity: Int = 16) {
    private var keys = LongArray(initialCapacity.coerceAtLeast(4))
    private var values = arrayOfNulls<Any>(keys.size)
    private var prev = IntArray(keys.size) { EMPTY }
    private var next = IntArray(keys.size) { EMPTY }
    private var table = IntArray(tableCapacityFor(keys.size)) { EMPTY }
    private var head = EMPTY
    private var tail = EMPTY
    private var freeHead = EMPTY
    private var allocated = 0
    private var tombstones = 0

    var size: Int = 0
        private set

    @Suppress("UNCHECKED_CAST")
    operator fun get(key: Long): V? {
        val tableIndex = findTableIndex(key)
        if (tableIndex < 0) return null
        val slot = table[tableIndex]
        moveToHead(slot)
        return values[slot] as V
    }

    operator fun set(key: Long, value: V) {
        val existingIndex = findTableIndex(key)
        if (existingIndex >= 0) {
            val slot = table[existingIndex]
            values[slot] = value
            moveToHead(slot)
            return
        }
        if ((size + tombstones + 1) * 2 >= table.size) rehash()
        val slot = acquireSlot()
        keys[slot] = key
        values[slot] = value
        insertIntoTable(key, slot)
        size++
        linkHead(slot)
    }

    @Suppress("UNCHECKED_CAST")
    fun removeEldest(): V? {
        val slot = tail
        if (slot == EMPTY) return null
        val key = keys[slot]
        val removed = values[slot] as V
        val tableIndex = findTableIndex(key)
        if (tableIndex >= 0) {
            table[tableIndex] = TOMBSTONE
            tombstones++
        }
        unlink(slot)
        values[slot] = null
        size--
        next[slot] = freeHead
        freeHead = slot
        return removed
    }

    fun clear() {
        table.fill(EMPTY)
        values.fill(null)
        head = EMPTY
        tail = EMPTY
        freeHead = EMPTY
        allocated = 0
        tombstones = 0
        size = 0
    }

    private fun acquireSlot(): Int {
        if (freeHead != EMPTY) {
            val slot = freeHead
            freeHead = next[slot]
            next[slot] = EMPTY
            prev[slot] = EMPTY
            return slot
        }
        if (allocated == keys.size) {
            val nextCap = keys.size * 2
            keys = keys.copyOf(nextCap)
            values = values.copyOf(nextCap)
            prev = prev.copyOf(nextCap)
            next = next.copyOf(nextCap)
        }
        val slot = allocated++
        prev[slot] = EMPTY
        next[slot] = EMPTY
        return slot
    }

    private fun findTableIndex(key: Long): Int {
        val mask = table.size - 1
        var index = mix(key) and mask
        while (true) {
            val slot = table[index]
            if (slot == EMPTY) return -1
            if (slot >= 0 && keys[slot] == key) return index
            index = (index + 1) and mask
        }
    }

    private fun insertIntoTable(key: Long, slot: Int) {
        val mask = table.size - 1
        var index = mix(key) and mask
        while (true) {
            val current = table[index]
            if (current == EMPTY) {
                table[index] = slot
                return
            }
            if (current == TOMBSTONE) {
                table[index] = slot
                tombstones--
                return
            }
            index = (index + 1) and mask
        }
    }

    private fun rehash() {
        val nextSize = if (size * 4 >= table.size && table.size < MAX_TABLE_CAPACITY) table.size * 2 else table.size
        table = IntArray(nextSize) { EMPTY }
        tombstones = 0
        var slot = head
        while (slot != EMPTY) {
            insertIntoTable(keys[slot], slot)
            slot = next[slot]
        }
    }

    private fun linkHead(slot: Int) {
        prev[slot] = EMPTY
        next[slot] = head
        if (head != EMPTY) prev[head] = slot else tail = slot
        head = slot
    }

    private fun unlink(slot: Int) {
        val p = prev[slot]
        val n = next[slot]
        if (p != EMPTY) next[p] = n else head = n
        if (n != EMPTY) prev[n] = p else tail = p
        prev[slot] = EMPTY
        next[slot] = EMPTY
    }

    private fun moveToHead(slot: Int) {
        if (slot == head) return
        unlink(slot)
        linkHead(slot)
    }

    private companion object {
        const val EMPTY = -1
        const val TOMBSTONE = -2
        const val MAX_TABLE_CAPACITY = 1 shl 30

        fun mix(key: Long): Int {
            val folded = (key xor (key ushr 32)).toInt()
            return folded xor (folded ushr 16)
        }

        fun tableCapacityFor(entries: Int): Int {
            val min = (entries.toLong() * 2L).coerceAtMost(MAX_TABLE_CAPACITY.toLong())
            var cap = 16
            while (cap < min && cap < MAX_TABLE_CAPACITY) cap = cap shl 1
            return cap
        }
    }
}
