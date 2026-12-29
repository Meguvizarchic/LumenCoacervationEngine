// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.runtime

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.lumen.coacervation.engine.model.SkinId
import java.util.UUID
import java.util.WeakHashMap

internal fun interface LiquidFallbackListener {
    fun onLiquidValidationFailed(failedOwner: LiquidRenderSessionOwner)
}

/**
 * 进程级皮肤选择入口，只缓存不含 Android 对象的纯状态。
 *
 * “发现 pending 即回滚”只能在新进程第一次读取时执行。同一进程写入 pending 后的 Activity
 * recreate 必须继续看到 pending，等待 renderer 健康确认；否则两阶段激活永远无法完成。
 */
internal object SkinRepository {
    /** UI 调用方不得自行传入 renderer 版本；协议升级只在此处单点递增。 */
    private const val CURRENT_LIQUID_RENDERER_VERSION = 9

    private val stateHolder = SkinProcessStateHolder()
    private val renderSessions = SkinRenderSessionRegistry()
    private val fallbackListeners = WeakHashMap<LiquidFallbackListener, Unit>()
    @Volatile private var mainHandler: Handler? = null

    @Synchronized
    fun addFallbackListener(listener: LiquidFallbackListener) {
        fallbackListeners[listener] = Unit
    }

    @Synchronized
    fun removeFallbackListener(listener: LiquidFallbackListener) {
        fallbackListeners.remove(listener)
    }

    @Synchronized
    fun resolveRequestedSkin(context: Context): SkinId = state(context).selectedSkin

    @Synchronized
    fun currentState(context: Context): SkinPreferenceState = state(context)

    @Synchronized
    fun restoreSelection(
        context: Context,
        previous: SkinPreferenceState
    ): Boolean {
        val restored = stateHolder.restore(previous) { state -> SkinPrefs.write(context, state) }
        if (restored) renderSessions.invalidate()
        return restored
    }

    @Synchronized
    fun beginSelection(
        context: Context,
        target: SkinId
    ): SkinStateMutationResult {
        val result = stateHolder.mutate(
            loader = { loadForProcessStart(context) },
            decide = { current ->
                SkinRecoveryGuard.beginSelection(
                    current = current,
                    target = target,
                    currentLiquidRendererVersion = CURRENT_LIQUID_RENDERER_VERSION,
                    newActivationAttemptId = newOpaqueId()
                )
            },
            persist = { state -> SkinPrefs.write(context, state) }
        )
        if (result.persisted && result.reason != SkinRecoveryReason.READY) {
            renderSessions.invalidate()
        }
        return result
    }

    /** 新 renderer 接管后，旧 Activity 持有的 owner 会立即失效。 */
    @Synchronized
    fun claimLiquidRenderSession(context: Context): LiquidRenderSessionOwner? =
        renderSessions.claim(state(context), newOpaqueId())

    @Synchronized
    fun confirmLiquidHealthy(
        context: Context,
        owner: LiquidRenderSessionOwner
    ): SkinStateMutationResult {
        val current = state(context)
        if (!renderSessions.isActiveFor(owner, current)) {
            return staleResult(current, SkinRecoveryReason.STALE_HEALTH_CONFIRMATION_IGNORED)
        }
        return stateHolder.mutate(
            loader = { current },
            decide = { state ->
                SkinRecoveryGuard.confirmLiquidHealthy(
                    current = state,
                    confirmedRendererVersion = owner.liquidRendererVersion,
                    activationAttemptId = owner.activationAttemptId
                )
            },
            persist = { state -> SkinPrefs.write(context, state) }
        )
    }

    fun reportLiquidValidationFailure(
        context: Context,
        owner: LiquidRenderSessionOwner
    ): SkinStateMutationResult {
        var listenersToNotify: List<LiquidFallbackListener>? = null
        val result = synchronized(this) {
            val current = state(context)
            if (!renderSessions.isActiveFor(owner, current)) {
                return@synchronized staleResult(current, SkinRecoveryReason.STALE_VALIDATION_FAILURE_IGNORED)
            }
            val mutation = stateHolder.mutate(
                loader = { current },
                decide = { state ->
                    SkinRecoveryGuard.onLiquidValidationFailed(
                        current = state,
                        failedRendererVersion = owner.liquidRendererVersion,
                        activationAttemptId = owner.activationAttemptId
                    )
                },
                persist = { state -> SkinPrefs.write(context, state) }
            )
            if (mutation.persisted && mutation.reason == SkinRecoveryReason.LIQUID_VALIDATION_FAILED) {
                renderSessions.invalidate()
                if (fallbackListeners.isNotEmpty()) {
                    listenersToNotify = fallbackListeners.keys.toList()
                }
            }
            mutation
        }
        listenersToNotify?.let { listeners -> notifyFallbackListeners(listeners, owner) }
        return result
    }

    private fun notifyFallbackListeners(
        listeners: List<LiquidFallbackListener>,
        owner: LiquidRenderSessionOwner
    ) {
        val main = try {
            Looper.getMainLooper()
        } catch (_: RuntimeException) {
            null
        }
        // 回退通知一律越过当前 onCreate/draw/onPreDraw 调用栈异步派发（ENGINEERING_RULES §4），
        // 避免在渲染或初始化栈内同步重入其他会话的 close()/bindRoot()。
        if (main != null) {
            val handler = mainHandler ?: synchronized(this) {
                mainHandler ?: Handler(main).also { mainHandler = it }
            }
            if (handler.post { dispatchFallbackListeners(listeners, owner) }) return
        }
        dispatchFallbackListeners(listeners, owner)
    }

    private fun dispatchFallbackListeners(
        listeners: List<LiquidFallbackListener>,
        owner: LiquidRenderSessionOwner
    ) {
        for (i in 0 until listeners.size) {
            isolate { listeners[i].onLiquidValidationFailed(owner) }
        }
    }

    @Synchronized
    fun releaseLiquidRenderSession(owner: LiquidRenderSessionOwner) {
        renderSessions.release(owner)
    }

    private fun state(context: Context): SkinPreferenceState =
        stateHolder.currentIfAvailable {
            SkinPrefs.readForProcessStart(context, CURRENT_LIQUID_RENDERER_VERSION)
        }

    private fun loadForProcessStart(context: Context): SkinPreferenceState =
        SkinPrefs.readForProcessStart(context, CURRENT_LIQUID_RENDERER_VERSION).state

    private fun staleResult(
        state: SkinPreferenceState,
        reason: SkinRecoveryReason
    ) = SkinStateMutationResult(
        state = state,
        persisted = true,
        reason = reason
    )

    private fun newOpaqueId(): String = UUID.randomUUID().toString()
}
