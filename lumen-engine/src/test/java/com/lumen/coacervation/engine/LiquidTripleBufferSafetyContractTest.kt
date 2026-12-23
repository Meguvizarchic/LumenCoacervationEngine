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
import com.lumen.coacervation.engine.contract.assertOrdered
import com.lumen.coacervation.engine.contract.before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 实时截屏三缓冲写槽保护契约（1.6.6 修复反复开闭面板/透明 Activity 引发的水平截断撕裂、双层叠深与重影锁死）。
 *
 * 守住四件事：
 * 1. `requestRealtimeCapture` 必须经 `selectWritableCaptureIndex` 避开当前绑定槽、后端持有槽与上一帧槽，且只在
 *    拿到单飞票据之后才推进游标；
 * 2. 所有非绑定提交路径（过期作废、探测恢复失败、相同跳过、截屏失败）都必须回退未绑定槽位的游标；
 * 3. 绑定新实时缓冲或切回稳定底图前记录 `previousRealtimeBackdropSource`，并在停用/释放时清空；
 * 4. 无可用安全槽位时拒绝覆写并延后重试，绝不让 PixelCopy 或反馈抑制与 RenderThread 并发读写同一张位图。
 */
class LiquidTripleBufferSafetyContractTest {
    private val renderer = SourceContract.read("liquid/LiquidActivityRenderer.kt")

    @Test fun captureIssuanceSelectsUnboundWritableSlotAndAdvancesOnlyAfterTicket() {
        val request = renderer.after("private fun requestRealtimeCapture(")
            .before("private fun handleRealtimeCaptureResult(")
        assertTrue(request.contains("val sourceIndex = selectWritableCaptureIndex(captureSources)"))
        assertTrue(request.contains("if (sourceIndex < 0)"))
        assertFalse(
            "requestRealtimeCapture must not blindly pick realtimeCaptureNextIndex without protection",
            request.contains("val sourceIndex = realtimeCaptureNextIndex.mod(")
        )
        request.assertOrdered(
            "val sourceIndex = selectWritableCaptureIndex(captureSources)",
            "val ticket = captureRequests.begin() ?: return",
            "must select safe slot before acquiring single-flight ticket"
        )
        request.assertOrdered(
            "val ticket = captureRequests.begin() ?: return",
            "realtimeCaptureNextIndex = (sourceIndex + 1).mod(captureSources.size)",
            "must advance cursor only after ticket succeeds"
        )
    }

    @Test fun nonBindCompletionPathsRewindUnusedSlotAndBindTracksPreviousRealtimeBuffer() {
        val result = renderer.after("private fun handleRealtimeCaptureResult(")
            .before("private fun applyCaptureThroughputSample(")
        val stale = result.after("if (completion != LiquidCaptureRequestState.Completion.CURRENT").before("val captureSource = request.source")
        assertTrue("stale/invalidated requests must rewind cursor", stale.contains("rewindUnusedCaptureIndex(request.source)"))

        val restoreFailed = result.after("if (!unchanged && request.reusedProbe && !restoreSuppressedFromBaseline(request)) {")
            .before("if (unchanged) {")
        assertTrue("failed probe restore must rewind cursor", restoreFailed.contains("rewindUnusedCaptureIndex(captureSource)"))

        val commit = result.after("runCatching { captureSource.bitmap.prepareToDraw() }")
            .before("// 失败会拉长下一次完成间隔")
        commit.assertOrdered(
            "val previouslyBound = backends.lastBoundBackdrop?.takeIf { it.isRealtime && !it.isClosed }",
            "previousRealtimeBackdropSource = previouslyBound",
            "realtime bind must snapshot the previously bound realtime buffer before rebinding"
        )
        commit.assertOrdered(
            "previousRealtimeBackdropSource = previouslyBound",
            "bindPreparedBackendsToBackdrop(captureSource)",
            "previous buffer must be recorded before rebinding backend"
        )

        val failed = result.after("// 失败会拉长下一次完成间隔").before("} finally {")
        assertTrue("failed captures must rewind cursor", failed.contains("rewindUnusedCaptureIndex(captureSource)"))
    }

    @Test fun slotSelectionAndLifecycleCleanupProtectPreviousBoundBuffer() {
        val selector = renderer.after("private fun selectWritableCaptureIndex(")
            .before("private fun ensureRealtimeCaptureSources(")
        assertTrue(selector.contains("LiquidRealtimeCapturePolicy.selectWritableBufferIndex("))
        assertTrue(selector.contains("boundIndex = indexOfSource(captureSources, realtimeBackdropSource)"))
        assertTrue(selector.contains("backendBoundIndex = indexOfSource(captureSources, backends.lastBoundBackdrop)"))
        assertTrue(selector.contains("previousBoundIndex = indexOfSource(captureSources, previousRealtimeBackdropSource)"))
        assertTrue(selector.contains("!captureSources[index].isClosed"))

        val suppress = renderer.after("private fun suppressRealtimeSamplingWhileScrolling()")
            .before("private var gestureActiveSinceNanos")
        suppress.assertOrdered(
            "previousRealtimeBackdropSource = it",
            "bindPreparedBackendsToBackdrop(stable)",
            "scroll suppression must preserve the retiring realtime buffer before binding stable backdrop"
        )

        val releaseIdle = renderer.after("private fun releaseIdleCaptureBuffers() {")
            .before("override fun surface(")
        assertTrue(releaseIdle.contains("previousRealtimeBackdropSource = null"))

        val releaseAll = renderer.after("private fun releaseRealtimeCaptureSources(")
            .before("private fun bindPreparedBackendsToBackdrop(")
        assertTrue(releaseAll.contains("previousRealtimeBackdropSource = null"))
    }
}
