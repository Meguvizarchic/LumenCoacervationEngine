// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.runtime

/** 皮肤状态写入结果；失败时调用方不得重建 Activity 或安装新 renderer。 */
internal data class SkinStateMutationResult(
    val state: SkinPreferenceState,
    val persisted: Boolean,
    val reason: SkinRecoveryReason
)

/**
 * 只保存纯偏好状态的进程级协调器。
 *
 * loader 在一个进程生命周期内最多调用一次，因此“遗留 pending 回滚”不会被 Activity 重建误触发。
 */
internal class SkinProcessStateHolder {
    private val lock = Any()
    private var processState: SkinPreferenceState? = null

    fun current(loader: () -> SkinPreferenceState): SkinPreferenceState = synchronized(lock) {
        stateLocked(loader)
    }

    /** 仅当存储确实可用时才固化到进程缓存；Direct Boot 等瞬态读失败不永久锁定默认材质。 */
    fun currentIfAvailable(loader: () -> SkinPrefsReadResult): SkinPreferenceState = synchronized(lock) {
        processState ?: loader().let { read ->
            if (read.storageAvailable) processState = read.state
            read.state
        }
    }

    /** 回滚一次组合切换中的皮肤写入，仅在持久化成功时同步恢复进程缓存。 */
    fun restore(
        target: SkinPreferenceState,
        persist: (SkinPreferenceState) -> Boolean
    ): Boolean = synchronized(lock) {
        if (!persist(target)) return@synchronized false
        processState = target
        true
    }

    fun mutate(
        loader: () -> SkinPreferenceState,
        decide: (SkinPreferenceState) -> SkinRecoveryDecision,
        persist: (SkinPreferenceState) -> Boolean
    ): SkinStateMutationResult = synchronized(lock) {
        val current = stateLocked(loader)
        val decision = decide(current)
        if (!decision.shouldPersist) {
            processState = decision.state
            return@synchronized SkinStateMutationResult(
                state = decision.state,
                persisted = true,
                reason = decision.reason
            )
        }
        if (!persist(decision.state)) {
            return@synchronized SkinStateMutationResult(
                state = current,
                persisted = false,
                reason = decision.reason
            )
        }
        processState = decision.state
        SkinStateMutationResult(
            state = decision.state,
            persisted = true,
            reason = decision.reason
        )
    }

    private fun stateLocked(loader: () -> SkinPreferenceState): SkinPreferenceState =
        processState ?: loader().also { processState = it }
}
