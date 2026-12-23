// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine

import com.lumen.coacervation.engine.liquid.LiquidSurfaceRefreshState
import org.junit.Assert.*
import org.junit.Test
import com.lumen.coacervation.engine.contract.SourceContract

/**
 * 显式位移通知的接线护栏 + 刷新状态机；不是 RenderThread 时序测试。
 * 来源工程里还断言了设置页翻页器"平移与可见性都应用后才通知"——那是宿主义务，见 INTEGRATION_STANDARD.md §4。
 */
class PositionRefreshTest {
    private fun source(relative: String): String = SourceContract.read("$relative.kt")

    private fun function(source: String, signature: String): String {
        val start = source.indexOf(signature)
        check(start >= 0) { "Missing $signature" }
        val body = source.indexOf('{', start)
        var depth = 1
        var end = body + 1
        while (depth > 0 && end < source.length) {
            when (source[end++]) { '{' -> depth++; '}' -> depth-- }
        }
        check(depth == 0) { "Unclosed $signature" }
        return source.substring(body, end)
    }

    @Test fun activityAndSessionKeepMaterialAndClosedLifecyclesOutOfTheRenderer() {
        val delegate = function(source("host/LumenActivityDelegate"), "public fun notifyPositionChanged()")
        assertTrue(delegate.contains("if (!lifecycleEnded) session?.notifyPositionChanged()"))
        // 会话只把位移通知转给**当前在画**的引擎，且关闭后不再转发。
        val sessionSource = source("runtime/ActivitySkinSession")
        val session = function(sessionSource, "fun notifyPositionChanged()")
        assertTrue(session.contains("if (!isClosed) activeEngine.notifyPositionChanged()"))
        assertTrue("Liquid 只在实际生效时接收；失败回落后转给柔光",
            sessionSource.contains("liquidRenderer?.takeIf { effectiveSkin == SkinId.LIQUID } ?: materialRenderer"))
    }

    @Test fun positionBridgeReusesOriginComparisonWithoutRequestingPixelCopyOrRebuildingBackgrounds() {
        val renderer = source("liquid/LiquidActivityRenderer")
        val notify = function(renderer, "fun notifyPositionChanged()")
        assertTrue(notify.contains("queueSurfaceRefresh(contentChanged = false)"))
        // 显式变换回调不得直接抑制采样：按下缩放绕中心进行、表面原点不变，
        // 此刻换底图只是白闪一次（2026-09-21 真机实证：点击也会出现高光重载）。
        // 真实位移由 flushSurfaceRefresh 按原点变化门控后再触发抑制。
        assertFalse(notify.contains("suppressRealtimeSamplingWhileScrolling"))
        assertFalse(notify.contains("PixelCopy"))
        assertFalse(notify.contains("rebuildBackdrop("))
        val moved = function(renderer, "private fun invalidateMovedSurfaces()")
        assertTrue(moved.contains("queueSurfaceRefresh(contentChanged = false)"))
        val flush = function(renderer, "private fun flushSurfaceRefresh(windowRoot: View)")
        assertTrue(flush.contains("if (closed) return"))
        assertTrue(flush.contains("isSurfacePotentiallyVisible(view)"))
        assertTrue(flush.contains("!entry.value.matchesOrigin("))
        assertTrue(flush.contains("suppressRealtimeSamplingWhileScrolling()"))
        // 2026-09-20：回弹边界环移除，flush 不再刷新 stretch viewport 的边界记录。
        assertFalse(flush.contains("stretchViewports"))
        assertFalse(moved.contains("invalidateRegisteredSurfaces("))
        assertFalse(moved.contains("PixelCopy"))
        assertFalse(moved.contains("rebuildBackdrop("))
        // Ordinary scrolling retains the same origin-refresh path.
        assertTrue(renderer.contains("addOnScrollChangedListener(scrollListener)"))
    }

    @Test fun contentRefreshTriggersTraversalThroughOneVisibleSurfaceNotTheWholeWindow() {
        val renderer = source("liquid/LiquidActivityRenderer")
        val queue = function(renderer, "private fun queueSurfaceRefresh(contentChanged: Boolean, captureOnly: Boolean = false, windowRoot: View? = null")
        val mark = function(renderer, "private fun markWindowRefresh(root: View, state: LiquidWindowRefresh, contentChanged: Boolean, captureOnly: Boolean")
        // 整窗 root.invalidate() 会把每个 View 的 display list 标脏重录；
        // 滚动期 PixelCopy 完成与回弹期强度步进每秒数十次走到这里。
        assertFalse(queue.contains("root.invalidate()"))
        assertTrue(queue.contains("markWindowRefresh(windowRoot, state, contentChanged, captureOnly, transformOnly)"))
        assertTrue(queue.contains("markWindowRefresh(root, state, contentChanged, captureOnly, transformOnly)"))
        assertFalse(mark.contains("root.invalidate()"))
        assertTrue(mark.contains("state.batch.mark(contentChanged, captureOnly, transformOnly) && contentChanged && root.isShown"))
        assertTrue(mark.contains("triggerSurfaceFrame(root, captureOnly)"))
        val trigger = function(renderer, "private fun triggerSurfaceFrame(windowRoot: View, captureOnly: Boolean)")
        assertTrue(trigger.contains("view.isShown"))
        assertTrue(trigger.contains("view.invalidate()"))
        // 损伤域必须收缩到表面矩形：flush 内的逐表面 invalidate 仍是唯一扩散点。
        val flush = function(renderer, "private fun flushSurfaceRefresh(windowRoot: View)")
        assertTrue(flush.contains("view.invalidate()"))
    }

    @Test fun scopedPositionHintsPreserveDefaultFallbackAndCurrentEngineDispatch() {
        val renderer = source("liquid/LiquidActivityRenderer")
        val scoped = function(renderer, "fun notifyPositionChanged(changedView: View)")
        assertTrue(scoped.contains("if (closed) return"))
        assertTrue(scoped.contains("changedView.isAttachedToWindow"))
        assertTrue(scoped.contains("!refreshWindows.containsKey(windowRoot)"))
        assertTrue(scoped.contains("notifyPositionChanged()"))
        assertTrue(scoped.contains("windowRoot === boundRoot?.rootView"))
        assertTrue(scoped.contains("queueSurfaceRefresh(contentChanged = false, windowRoot = windowRoot)"))
        assertFalse(scoped.contains("suppressRealtimeSamplingWhileScrolling"))
        assertFalse(scoped.contains("PixelCopy"))
        assertTrue(source("glow/GlowEngine").contains("fun notifyPositionChanged(changedView: View) = notifyPositionChanged()"))
        assertTrue(function(source("host/LumenActivityDelegate"), "fun notifyPositionChanged(changedView: View)")
            .contains("if (!lifecycleEnded) session?.notifyPositionChanged(changedView)"))
        assertTrue(function(source("runtime/ActivitySkinSession"), "fun notifyPositionChanged(changedView: View)")
            .contains("if (!isClosed) activeEngine.notifyPositionChanged(changedView)"))
    }

    @Test fun originRefreshKeepsStationaryControlsIdleAndRefreshesHiddenPagesOnlyOnReentry() {
        val movingPage = LiquidSurfaceRefreshState()
        val stationaryToolbar = LiquidSurfaceRefreshState()
        val hiddenPage = LiquidSurfaceRefreshState()
        repeat(120) {
            assertTrue(movingPage.shouldRefresh(visible = true, originChanged = true, contentChanged = false))
            assertFalse(stationaryToolbar.shouldRefresh(visible = true, originChanged = false, contentChanged = false))
            assertFalse(hiddenPage.shouldRefresh(visible = false, originChanged = true, contentChanged = false))
        }
        assertTrue(hiddenPage.shouldRefresh(visible = true, originChanged = false, contentChanged = false))
        assertFalse(hiddenPage.shouldRefresh(visible = true, originChanged = false, contentChanged = false))
    }

    /**
     * 表面自己被变换（长按拖动排序的行、抬起缩放）不得把整窗切到稳定底图——但豁免只能来自**本批次**
     * 的 TRANSFORM 标记，绝不能来自任何时间窗。
     *
     * 2026-12 用户实测回归：全局长按弹性在每一次按下（按压缩放逐帧回调）与每一次让位（滑动越过
     * touchSlop 时 clear() 还原姿态）都会通知 notifySurfaceTransformChanged，300ms 的"表面变换活跃
     * 窗口"因此在一整段滑动手势里被反复续期，真实滚动整段落进豁免——滞后一帧的实时截屏继续被折射进
     * 玻璃，文字在控件上下侧若隐若现。真实滚动必须始终抑制。
     */
    @Test fun surfaceTransformChangesRefreshOriginsWithoutFlippingTheWindowSource() {
        val renderer = source("liquid/LiquidActivityRenderer")
        val transform = function(renderer, "override fun notifySurfaceTransformChanged(changedView: View)")
        assertTrue("窗口未知时也只按表面变换处理",
            transform.contains("queueSurfaceRefresh(contentChanged = false, transformOnly = true)"))
        assertTrue("带窗口的显式变换同样只按表面变换处理",
            transform.contains("queueSurfaceRefresh(contentChanged = false, windowRoot = windowRoot, transformOnly = true)"))
        assertFalse("不得回落到会整窗抑制的无参位移通知", transform.contains("notifyPositionChanged()"))
        assertFalse("不得再续期任何表面变换时间窗", transform.contains("surfaceTransformUntilNanos"))
        assertFalse("时间窗整体不得复活：真实滚动没有豁免",
            renderer.contains("surfaceTransformActive") || renderer.contains("surfaceTransformUntilNanos") ||
                renderer.contains("SURFACE_TRANSFORM_WINDOW_MS"))

        // —— 三条真实滚动旁路一律抑制 ——
        val moved = function(renderer, "private fun invalidateMovedSurfaces()")
        assertTrue("窗口滚动必须立即抑制", moved.contains("suppressRealtimeSamplingWhileScrolling()"))
        assertTrue("窗口滚动仍按位移排队", moved.contains("queueSurfaceRefresh(contentChanged = false)"))
        assertFalse("窗口滚动不得再改写成表面变换批次", moved.contains("transformOnly"))
        val scroll = function(renderer, "override fun notifyScrollPositionChanged(scrollHost: View)")
        assertTrue(scroll.contains("if (windowRoot === root.rootView) {"))
        assertTrue(scroll.contains("suppressRealtimeSamplingWhileScrolling()"))
        assertFalse(scroll.contains("surfaceTransformActive"))
        val window = function(renderer, "private fun registerRefreshWindow(windowRoot: View)")
        assertTrue("窗口滚动监听一律按位移标记", window.contains("state.batch.mark(contentChanged = false)"))
        assertFalse("窗口滚动监听不得借时间窗改成 transformOnly",
            window.contains("transformOnly = surfaceTransformActive()"))

        // —— 显式变换的批次门控仍然有效：纯变换批次不换源，混入真实滚动就照常抑制 ——
        val flush = function(renderer, "private fun flushSurfaceRefresh(windowRoot: View)")
        assertTrue(flush.contains("val transformOnly = LiquidRefreshBatch.transformOnly(changes)"))
        assertTrue(flush.contains("if (surfaceMoved && !contentChanged && !transformOnly) suppressRealtimeSamplingWhileScrolling()"))

        assertTrue(source("glow/GlowEngine")
            .contains("fun notifySurfaceTransformChanged(changedView: View) = notifyPositionChanged(changedView)"))
        assertTrue(function(source("host/LumenActivityDelegate"), "fun notifySurfaceTransformChanged(changedView: View)")
            .contains("if (!lifecycleEnded) session?.notifySurfaceTransformChanged(changedView)"))
        assertTrue(function(source("runtime/ActivitySkinSession"), "fun notifySurfaceTransformChanged(changedView: View)")
            .contains("if (!isClosed) activeEngine.notifySurfaceTransformChanged(changedView)"))
    }
}
