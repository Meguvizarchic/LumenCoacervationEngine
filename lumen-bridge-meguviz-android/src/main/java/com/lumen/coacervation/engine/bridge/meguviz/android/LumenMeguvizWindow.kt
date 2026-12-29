// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

@file:JvmName("LumenMeguvizWindow")

package com.lumen.coacervation.engine.bridge.meguviz.android

import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import com.lumen.coacervation.engine.LumenEngine
import com.lumen.coacervation.engine.host.LumenSurfaceSession
import com.lumen.coacervation.engine.host.LumenSurfaceSessionOptions
import com.lumen.coacervation.engine.model.LumenPalette
import io.github.jichuo1.meguviz.android.runtime.core.Registration
import io.github.jichuo1.meguviz.android.runtime.platform.MemoryBudgetObserver
import io.github.jichuo1.meguviz.android.window.WindowSession
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.function.LongConsumer

/**
 * 在 MeguvizAndroid 的 [WindowSession] 上开一个 Lumen 局部会话，会话随窗口会话一起关闭。
 *
 * - 归属由 Meguviz 的 `LifecycleScope` 决定：窗口会话关闭时，登记在它上面的 [Registration] 在所有者线程上关闭会话。
 *   宿主提前 `close()` 会话也安全（关闭幂等）。
 * - 不另外注册 Activity 生命周期回调：[LumenSurfaceSession.forActivity] 用 Application 回调跟踪销毁，
 *   Meguviz 宿主已有窗口会话负责这件事，再登记一份是重复工作。
 * - [context] 默认是窗口会话的窗口所在的 Context；[palette] 默认按窗口会话资源快照的深浅色取
 *   `LumenPalette.neutral`，与 `forActivity` 读 `Configuration.uiMode` 的规则相同。
 * - 只能在窗口会话的所有者线程（主线程）调用；窗口会话已关闭或不再接受登记时抛 [IllegalStateException]，
 *   不会留下无人关闭的会话。
 *
 * 暂停与恢复仍由宿主决定（`LumenSurfaceSession.pause()` / `resume()`）：基于当前依赖基线（MeguvizAndroid 1.2.0），
 * 本桥不猜测宿主的可见性语义；通过 [Activity.openLumenSurfaces] 打开时会自动跟随 `Lifecycle` 启停。
 */
@JvmOverloads
public fun WindowSession.openLumenSurfaces(
    context: Context? = null,
    palette: LumenPalette? = null,
    options: LumenSurfaceSessionOptions = LumenSurfaceSessionOptions()
): LumenSurfaceSession {
    dispatcher().checkOwner()
    val lifecycle = lifecycle()
    check(!lifecycle.isClosed && !lifecycle.admissionClosed()) { "WindowSession is closed" }
    val host = context ?: checkNotNull(window()) { "WindowSession has no window" }.context
    val session = LumenSurfaceSession(host, palette ?: LumenPalette.neutral(isNight(this)), options)
    try {
        own(Registration(dispatcher(), session::close))
    } catch (failure: Throwable) {
        var primary = failure
        try {
            session.close()
        } catch (cleanup: Throwable) {
            primary = combineBridgeFailure(primary, cleanup)
        }
        throw primary
    }
    return session
}

/**
 * 将 API 37.2 的进程内存预算观察器（[MemoryBudgetObserver.observeProcess]）挂到当前 [WindowSession] 上，
 * 随窗口会话关闭自动反注册，也可提前调用返回的 [Registration.close] 解除。
 *
 * - **API < 37.2 或系统无 `MemoryBudgetManager` 时**：安全返回 `null`，零额外分配、零异常；
 * - **线程模型（防主线程 ANR）**：必须在窗口会话所有者线程（主线程）调用；[looper] 既可保持默认主 [Looper]，
 *   也可传入宿主维护的后台 `HandlerThread.looper`（Android 17.2+ 官方推荐，避免内存回收期系统持锁阻塞主线程）。
 *   回调先在 [looper] 线程读取 `snapshot()`，再切回窗口会话所有者线程执行分级释放与 [onOverBudget] 回调；
 *   关闭反注册亦自动投递回 [looper] 线程执行，确保满足 `MemoryBudgetObserver` 的线程封闭契约。
 * - **分级释放**：
 *   - 平台 `OnOverBudgetListener.onOverBudget(long)` 实传触发上限 `budgetBytes`，本桥从 `snapshot()` 读取真实
 *     `processUsageBytes` / `packageUsageBytes` 与预算分母比对；
 *   - 传入局部 [session] 且首次轻度超限（进程与包占用均低于预算的 115%）时，先调用 `session.releaseGraphics()`
 *     只释放当前窗口图形资源，避免一窗超限误伤其他窗口；
 *   - 重度超限（≥ 115%）、缺少真实用量或预算分母、连续再次超限，或未指定 [session] 时，升级为
 *     [LumenEngine.releaseGraphics] 释放全进程图形资源；
 *   - 释放后在主线程回调可选的 [onOverBudget]（传入平台原始 `budgetBytes`），方便宿主联动释放自身缓存。
 */
@JvmOverloads
public fun WindowSession.bindLumenMemoryBudget(
    context: Context? = null,
    looper: Looper = Looper.getMainLooper(),
    session: LumenSurfaceSession? = null,
    onOverBudget: ((Long) -> Unit)? = null
): Registration? {
    val ownerDispatcher = dispatcher()
    ownerDispatcher.checkOwner()
    val lifecycle = lifecycle()
    check(!lifecycle.isClosed && !lifecycle.admissionClosed()) { "WindowSession is closed" }
    val host = context ?: checkNotNull(window()) { "WindowSession has no window" }.context
    val escalator = MemoryBudgetEscalator(hasScopedSession = session != null)
    val released = AtomicBoolean(false)
    val observerRef = AtomicReference<MemoryBudgetObserver?>(null)
    val observer = MemoryBudgetObserver.observeProcess(host, looper, LongConsumer { budgetBytes ->
        handleOverBudgetEvent(
            budgetBytes = budgetBytes,
            released = released,
            lifecycle = lifecycle,
            ownerDispatcher = ownerDispatcher,
            escalator = escalator,
            readSnapshot = {
                observerRef.get()?.snapshot()?.let { snap ->
                    MemoryBudgetReading(
                        processBudgetBytes = snap.processBudgetBytes,
                        processUsageBytes = snap.processUsageBytes,
                        packageBudgetBytes = snap.packageBudgetBytes,
                        packageUsageBytes = snap.packageUsageBytes
                    )
                }
            },
            releaseScoped = {
                if (session != null && !session.isClosed) session.releaseGraphics()
                else LumenEngine.releaseGraphics()
            },
            releaseProcess = { LumenEngine.releaseGraphics() },
            onOverBudget = onOverBudget
        )
    }) ?: return null
    observerRef.set(observer)
    val closeObserver = Runnable {
        if (!released.compareAndSet(false, true)) return@Runnable
        val active = observerRef.getAndSet(null) ?: return@Runnable
        if (Looper.myLooper() === looper) {
            active.close()
        } else {
            Handler(looper).post {
                try {
                    active.close()
                } catch (error: Throwable) {
                    if (isFatalBridgeError(error)) throw error
                }
            }
        }
    }
    val registration = Registration(ownerDispatcher, closeObserver)
    try {
        own(registration)
    } catch (failure: Throwable) {
        var primary = failure
        try {
            closeObserver.run()
        } catch (cleanup: Throwable) {
            primary = combineBridgeFailure(primary, cleanup)
        }
        throw primary
    }
    return registration
}

internal class MemoryBudgetReading(
    val processBudgetBytes: Long,
    val processUsageBytes: Long,
    val packageBudgetBytes: Long,
    val packageUsageBytes: Long
)

/**
 * 内存超限回调入口（运行在观察器注册时的 [Looper] 线程，可能是后台 `HandlerThread`）：
 * - 在调用方线程仅判线程安全的 [released] 与 `lifecycle.admissionClosed()`，绝不调用要求所有者线程的
 *   `lifecycle.isClosed`；
 * - 在观察器线程读取 [readSnapshot]，再经 [ownerDispatcher] 切回窗口所有者线程做分级判定、图形释放与宿主回调。
 */
internal fun handleOverBudgetEvent(
    budgetBytes: Long,
    released: AtomicBoolean,
    lifecycle: io.github.jichuo1.meguviz.android.runtime.core.LifecycleScope,
    ownerDispatcher: io.github.jichuo1.meguviz.android.runtime.core.OwnerDispatcher,
    escalator: MemoryBudgetEscalator,
    readSnapshot: () -> MemoryBudgetReading?,
    releaseScoped: () -> Unit,
    releaseProcess: () -> Unit,
    onOverBudget: ((Long) -> Unit)?
) {
    if (released.get() || lifecycle.admissionClosed()) return
    val snapshot = try {
        readSnapshot()
    } catch (error: Throwable) {
        if (isFatalBridgeError(error)) throw error
        null
    }
    val processUsageBytes = snapshot?.processUsageBytes ?: 0L
    val processBudgetBytes = snapshot?.processBudgetBytes?.takeIf { it > 0L } ?: budgetBytes
    val packageUsageBytes = snapshot?.packageUsageBytes ?: 0L
    val packageBudgetBytes = snapshot?.packageBudgetBytes ?: 0L
    val deliver = Runnable {
        if (released.get() || lifecycle.isClosed || lifecycle.admissionClosed()) return@Runnable
        val action = escalator.classify(
            usageBytes = processUsageBytes,
            processBudgetBytes = processBudgetBytes,
            packageUsageBytes = packageUsageBytes,
            packageBudgetBytes = packageBudgetBytes
        )
        when (action) {
            MemoryBudgetAction.SESSION_GRAPHICS -> releaseScoped()
            MemoryBudgetAction.PROCESS_GRAPHICS -> releaseProcess()
        }
        onOverBudget?.invoke(budgetBytes)
    }
    if (ownerDispatcher.isOwnerThread()) deliver.run() else ownerDispatcher.post(deliver)
}

internal enum class MemoryBudgetAction {
    /** 仅释放当前窗口局部会话的图形资源。 */
    SESSION_GRAPHICS,
    /** 升级为全进程图形资源释放。 */
    PROCESS_GRAPHICS
}

/**
 * 内存超限分级判定（纯 JVM 可测）：无局部会话、无有效预算分母、超限 ≥ 115% 或连续超限时均走全进程释放；
 * 仅在有局部会话且首次轻度超限时先局部释放。
 */
internal class MemoryBudgetEscalator(private val hasScopedSession: Boolean) {
    private var scopedReleased = false

    fun classify(
        usageBytes: Long,
        processBudgetBytes: Long,
        packageUsageBytes: Long,
        packageBudgetBytes: Long
    ): MemoryBudgetAction {
        if (!hasScopedSession || scopedReleased) {
            scopedReleased = false
            return MemoryBudgetAction.PROCESS_GRAPHICS
        }
        val processMild = usageBytes > 0L && processBudgetBytes > 0L &&
            usageBytes.toDouble() < processBudgetBytes.toDouble() * SEVERE_OVERRUN_RATIO
        val packageSevere = packageBudgetBytes > 0L &&
            packageUsageBytes.toDouble() >= packageBudgetBytes.toDouble() * SEVERE_OVERRUN_RATIO
        if (processMild && !packageSevere) {
            scopedReleased = true
            return MemoryBudgetAction.SESSION_GRAPHICS
        }
        scopedReleased = false
        return MemoryBudgetAction.PROCESS_GRAPHICS
    }

    private companion object {
        const val SEVERE_OVERRUN_RATIO = 1.15
    }
}

internal fun isNight(window: WindowSession): Boolean =
    window.resources().state().snapshot().uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

@Suppress("DEPRECATION")
internal fun isFatalBridgeError(error: Throwable): Boolean =
    error is VirtualMachineError || error is ThreadDeath || error is LinkageError

internal fun combineBridgeFailure(failure: Throwable, cleanup: Throwable): Throwable {
    if (cleanup === failure) return failure
    return if (isFatalBridgeError(cleanup) && !isFatalBridgeError(failure)) {
        cleanup.addSuppressed(failure)
        cleanup
    } else {
        failure.addSuppressed(cleanup)
        failure
    }
}
