// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine

import com.lumen.coacervation.engine.contract.SourceContract
import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.before
import com.lumen.coacervation.engine.material.ControlShadowPolicy
import com.lumen.coacervation.engine.material.LongLruCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 阴影包裹层对 View 必须等价于裸背景：回调、状态、热点、轮廓都要转发，否则柔光采样注册
 * （ModernSurfaceDrawable 读 `callback as? View`）与长按高光裁剪（读 outline 圆角）会静默失效。
 */
class ControlShadowContractTest {

    @Test fun wrapperForwardsCallbackBoundsStateHotspotAndOutlineToContent() {
        val source = SourceContract.read("material/ControlShadowDrawable.kt")
        // setCallback 是 final 不能 override：回调必须在 draw 首帧惰性转发给内容。
        val draw = source.after("override fun draw(canvas: Canvas)")
        assertTrue(draw.contains("content.callback = callback"))
        val bounds = source.after("override fun onBoundsChange(bounds: Rect)")
        assertTrue(bounds.contains("content?.bounds = bounds"))
        val outline = source.after("override fun getOutline(outline: Outline)")
        assertTrue(outline.contains("content.getOutline(outline)"))
        val state = source.after("override fun onStateChange(state: IntArray)")
        assertTrue(state.contains("content.setState(state)"))
        val hotspot = source.after("override fun setHotspot(x: Float, y: Float)")
        assertTrue(hotspot.contains("content?.setHotspot(x, y)"))
    }

    @Test fun delegateSurfaceWrapsOnlyThroughThePublicEntry() {
        val source = SourceContract.read("host/LumenActivityDelegate.kt")
        val surface = source.after("public fun surface(color: Int, radiusDp: Float, role: SurfaceRole): Drawable {")
        assertTrue(surface.contains("LumenControlShadow.wrap(base, radiusDp, density, controlShadow, isDark)"))
    }

    @Test fun drawHasNoClipPathOrVectorRing() {
        val source = SourceContract.read("material/ControlShadowDrawable.kt")
        // 连续剖面取代了"裁剪 + 硬描边"：内侧淡出由纹理承担，绘制路径不得再切轮廓或画环，
        // 否则边缘会重新出现 2026-10-17 实测的 33.7/255 亮度阶跃。
        assertTrue(!source.contains("clipOutPath"))
        assertTrue(!source.contains("drawContactRing"))
        assertTrue(!source.contains("drawRoundRect"))
    }

    @Test fun drawKeepsTheShadowUnderTheContent() {
        val source = SourceContract.read("material/ControlShadowDrawable.kt")
        val draw = source.after("override fun draw(canvas: Canvas)")
        // 内侧不允许再压暗控件：阴影必须先于最后一次内容绘制，且内部不出现内缘裁剪。
        val contentDraw = draw.lastIndexOf("content?.draw(canvas)")
        val firstObtain = draw.indexOf("ControlShadowTextureCache.obtain")
        assertTrue("missing ControlShadowTextureCache.obtain", firstObtain >= 0)
        assertTrue("missing content?.draw(canvas)", contentDraw >= 0)
        assertTrue("shadow must be drawn under the content", contentDraw > firstObtain)
    }

    @Test fun drawPathAllocatesNothingAndReusesCachedMetrics() {
        val source = SourceContract.read("material/ControlShadowDrawable.kt")
        // 两层度量都在构造时算一次：每帧新建 TextureMetrics 会让所有表面产生持续分配（ENGINEERING_RULES.md §5）。
        assertTrue(source.contains("private val castMetrics = ControlShadowPolicy.textureMetrics"))
        assertTrue(source.contains("private val contactMetrics = ControlShadowPolicy.textureMetrics"))
        val draw = source.after("override fun draw(canvas: Canvas)")
        assertTrue("draw must not rebuild metrics per frame",
            !draw.contains("ControlShadowPolicy.textureMetrics("))
        val slice = source.after("private fun drawNineSlice").before("// ---------------- 内容转发")
        assertTrue("drawNineSlice must not allocate stop arrays", !slice.contains("floatArrayOf("))
        assertTrue("drawNineSlice must not allocate stop arrays", !slice.contains("intArrayOf("))
    }

    @Test fun cacheBakesThePolicyProfileWithoutBlur() {
        val source = SourceContract.read("material/ControlShadowTextureCache.kt")
        // hub 以 WeakHashMap 保存监听器：内联 lambda 会在第一次 GC 后消失，而 registered 仍为 true，
        // 此后 releaseGraphics()/trimCaches() 永远清不到缓存，"内存告急释放"的文档承诺失效。
        assertTrue(source.contains("private val memoryListener = object : LumenMemoryPressureListener"))
        assertTrue(source.contains("override fun onReleaseGraphics() = clear()"))
        assertTrue(source.contains("override fun onTrimCaches() = clear()"))
        assertTrue(source.after("private fun register()").contains("addListener(memoryListener)"))
        // 建图失败（含内存不足）只关闭投射层，不得冒泡到宿主 draw。
        assertTrue(source.after("fun obtain(metrics:")
            .contains("runCatching { render(metrics) }"))
        // 剖面由策略层按有符号距离烘焙；不得退回模糊位图。
        assertTrue(source.contains("ControlShadowPolicy.buildAlphaLut"))
        assertTrue(!source.contains("ModernBackdropBlur"))
        // 记账必须发生在插入之前，随后循环淘汰最久未用条目守住 2 MiB 预算。
        assertTrue(source.after("totalBytes += bitmap.byteCount")
            .trimStart().startsWith("entries[id] = bitmap"))
        assertTrue(source.contains("while (totalBytes > ControlShadowPolicy.MAX_CACHE_BYTES"))
        assertTrue(source.contains("LongLruCache<Bitmap>()"))
        assertTrue(!source.contains("LinkedHashMap<Long, Bitmap>"))
        assertTrue(!source.contains("private var failed = false"))
    }

    @Test fun shadowDrawableSkipsCenterCellScalesAlphaAndReportsShadowOnlyOutline() {
        val source = SourceContract.read("material/ControlShadowDrawable.kt")
        val slice = source.after("private fun drawNineSlice").before("// ---------------- 内容转发")
        assertTrue(slice.contains("if (row == 1 && col == 1) continue"))
        assertTrue(source.contains("private val dstRect = RectF()"))
        assertTrue(source.contains("internal fun setRoleMaterialOpacity(value: Float)"))
        assertTrue(source.contains("drawableAlpha"))
        val outline = source.after("override fun getOutline(outline: Outline)").before("override fun setVisible")
        assertTrue(outline.contains("outline.setRoundRect(bounds, r)"))
        assertTrue(outline.contains("outline.alpha = 0f"))
    }

    @Test fun primitiveLongLruCacheEnforcesByteBudgetAcrossMixedSizes() {
        val cache = LongLruCache<Int>()
        var totalBytes = 0
        val budget = ControlShadowPolicy.MAX_CACHE_BYTES
        fun insert(key: Long, bytes: Int) {
            assertNull(cache[key])
            totalBytes += bytes
            cache[key] = bytes
            while (totalBytes > budget && cache.size > 1) {
                val evicted = cache.removeEldest() ?: break
                totalBytes -= evicted
            }
            assertTrue("Cache exceeded budget: $totalBytes > $budget", totalBytes <= budget)
        }
        // Populate with 0L, Long.MIN_VALUE and small CONTACT-sized entries (~10 KiB).
        insert(0L, 10_000)
        insert(Long.MIN_VALUE, 10_000)
        for (i in 1L..40L) insert(i, 10_816)
        // Touch 0L so it becomes MRU and survives initial evictions.
        assertEquals(10_000, cache[0L])
        // Insert 15 max-sized CAST entries (256 KiB each): must evict multiple small entries per insert.
        for (i in 100L..114L) insert(i, ControlShadowPolicy.MAX_TEXTURE_BYTES)
        assertTrue(cache.size <= budget / ControlShadowPolicy.MAX_TEXTURE_BYTES)
        // Churn 200 entries to exercise tombstone reuse and rehashing.
        for (i in 1_000L..1_199L) insert(i, 64 * 1024)
        assertTrue(totalBytes <= budget)
        cache.clear()
        assertEquals(0, cache.size)
        assertNull(cache[1_199L])
    }
}
