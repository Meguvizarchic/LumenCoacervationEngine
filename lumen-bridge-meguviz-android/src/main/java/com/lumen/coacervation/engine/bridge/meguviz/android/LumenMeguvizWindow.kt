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
import android.os.SystemClock
import com.lumen.coacervation.engine.LumenEngine
import com.lumen.coacervation.engine.host.LumenSurfaceSession
import com.lumen.coacervation.engine.host.LumenSurfaceSessionOptions
import com.lumen.coacervation.engine.model.LumenPalette
import io.github.jichuo1.meguviz.android.runtime.core.LifecycleScope
import io.github.jichuo1.meguviz.android.runtime.core.OwnerDispatcher
import io.github.jichuo1.meguviz.android.runtime.core.Registration
import io.github.jichuo1.meguviz.android.runtime.platform.MemoryBudgetObserver
import io.github.jichuo1.meguviz.android.window.WindowSession
import java.util.IdentityHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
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

/** 进程内按 [Looper] 复用的单一 [MemoryBudgetObserver.observeProcess] 扇出中心；最后一个订阅者关闭时立即反注册并清空槽位。 */
private val sharedMemoryBudgetHub = MemoryBudgetFanoutHub<Looper, MemoryBudgetObserver>(
    readObserverSnapshot = { observer ->
        observer.snapshot()?.let { snap ->
            MemoryBudgetReading(
                processBudgetBytes = snap.processBudgetBytes,
                processUsageBytes = snap.processUsageBytes,
                packageBudgetBytes = snap.packageBudgetBytes,
                packageUsageBytes = snap.packageUsageBytes
            )
        }
    },
    closeObserver = { observer -> observer.close() }
)

/**
 * 将 API 37.2 的进程内存预算观察器（[MemoryBudgetObserver.observeProcess]）挂到当前 [WindowSession] 上，
 * 随窗口会话关闭自动反注册，也可提前调用返回的 [Registration.close] 解除。
 *
 * - **API < 37.2 或系统无 `MemoryBudgetManager` 时**：安全返回 `null`，零额外分配、零异常；
 * - **同进程同 Looper 单观察器扇出**：同一进程、同一 [looper] 下多个托管窗口共享唯一一个
 *   `MemoryBudgetObserver.observeProcess` 句柄与缓存的 `Handler(looper)`，单次事件只读一次 `snapshot()`，
 *   并在多窗同时升级时至多触发一次全进程 [LumenEngine.releaseGraphics]，避免多窗重复清空全进程图形；
 *   所有窗口解除后自动释放并移除静态映射。
 * - **线程模型与退场兜底（防主线程 ANR 与监听泄漏）**：必须在窗口会话所有者线程（主线程）调用；[looper] 既可保持默认主
 *   [Looper]，也可传入宿主维护的后台 `HandlerThread.looper`（Android 17.2+ 官方推荐，避免内存回收期系统持锁阻塞主线程）。
 *   回调先在 [looper] 线程经就绪槽读取 `snapshot()`（消除瞬时首回调初始化竞态），再切回窗口会话所有者线程执行三阶梯释放与
 *   [onOverBudget] 回调；关闭反注册通过缓存的 `Handler(looper).post` 投递回观察线程执行，若 `post` 返回 `false`
 *   （后台 `HandlerThread` 已退出）则保护性直接调用 `close()` 防止系统监听永久泄漏。
 * - **平滑三阶梯分级释放（带冷却复位窗口）**：
 *   - 平台 `OnOverBudgetListener.onOverBudget(long)` 实传触发上限 `budgetBytes`，本桥从 `snapshot()` 读取真实
 *     `processUsageBytes` / `packageUsageBytes` 与预算分母比对；
 *   - 传入局部 [session] 且轻度超限（进程与包占用均低于预算的 115%）时，在冷却窗口（默认 60 秒）内平滑三级递进：
 *     1. 首阶调用 [LumenSurfaceSession.trimCaches] 仅释放可重建缓存（保留前台活跃玻璃）；
 *     2. 二阶调用 [LumenSurfaceSession.releaseGraphics] 仅释放当前窗口图形资源，避免一窗超限误伤其他窗口；
 *     3. 三阶升级为 [LumenEngine.releaseGraphics] 释放全进程图形资源；
 *   - 距上次超限超过冷却窗口后自动复位阶梯，避免数小时前的一次轻度超限粘滞升级为全进程释放；
 *   - 重度超限（≥ 115%）、缺少真实用量或预算分母，或未指定 [session] 时，直接走 [LumenEngine.releaseGraphics]；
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
    val appContext = host.applicationContext ?: host
    val escalator = MemoryBudgetEscalator(hasScopedSession = session != null)
    val released = AtomicBoolean(false)
    val subscriber = MemoryBudgetSubscriber(
        released = released,
        lifecycle = lifecycle,
        ownerDispatcher = ownerDispatcher,
        escalator = escalator,
        isSessionClosed = { session != null && session.isClosed },
        trimCaches = { session?.trimCaches() },
        releaseScoped = { session?.releaseGraphics() },
        releaseProcess = { LumenEngine.releaseGraphics() },
        onOverBudget = onOverBudget
    )
    val unsubscribe = sharedMemoryBudgetHub.subscribe(
        key = looper,
        subscriber = subscriber,
        isOnObserverLooper = { Looper.myLooper() === looper },
        createPoster = {
            val cachedHandler = Handler(looper)
            val poster: (Runnable) -> Boolean = { task -> cachedHandler.post(task) }
            poster
        },
        openObserver = { listener ->
            MemoryBudgetObserver.observeProcess(appContext, looper, listener)
        }
    ) ?: return null
    val closeObserver = Runnable { unsubscribe() }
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
 * 观察器初始化安全槽：消除 `observeProcess` 注册完成至句柄发布之间的并发窗口，
 * 避免后台 [Looper] 线程瞬时首回调读到 `null` 误判缺少真实用量而直接升级全进程释放。
 * 若回调发生在同一注册线程（同步重入），立即返回 `null` 绝不自锁。
 */
internal class ObserverSlot<T> {
    private val lock = ReentrantLock()
    private val readyCondition = lock.newCondition()
    private val registeringThread: Thread = Thread.currentThread()
    @Volatile private var value: T? = null
    @Volatile private var ready = false
    @Volatile private var closed = false

    fun publish(observer: T?) {
        lock.lock()
        try {
            if (!closed) {
                value = observer
            }
            ready = true
            readyCondition.signalAll()
        } finally {
            lock.unlock()
        }
    }

    fun awaitOrNull(): T? {
        if (ready) return if (closed) null else value
        if (Thread.currentThread() === registeringThread) return null
        lock.lock()
        try {
            var interrupted = false
            val deadlineNs = System.nanoTime() + INIT_AWAIT_TIMEOUT_NS
            while (!ready && !closed) {
                val remainingNs = deadlineNs - System.nanoTime()
                if (remainingNs <= 0L) break
                try {
                    readyCondition.awaitNanos(remainingNs)
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
            if (interrupted) Thread.currentThread().interrupt()
            return if (closed) null else value
        } finally {
            lock.unlock()
        }
    }

    fun takeAndClose(): T? {
        lock.lock()
        try {
            closed = true
            ready = true
            val current = value
            value = null
            readyCondition.signalAll()
            return current
        } finally {
            lock.unlock()
        }
    }

    private companion object {
        const val INIT_AWAIT_TIMEOUT_NS = 200_000_000L
    }
}

/**
 * 在观察器所属 [Looper] 线程安全关闭观察器：
 * - 已在观察线程时直接调用 [closeObserver]；
 * - 否则经缓存的 [postToObserverLooper] 投递执行；
 * - 若 `post` 返回 `false`（后台 `HandlerThread` 已退出）或投递抛非致命异常，保护性直接调用 [closeObserver]
 *   （捕获非致命异常、重抛致命 [Error]），防止系统监听永久泄漏。
 */
internal fun closeObserverOnLooper(
    isOnObserverLooper: Boolean,
    postToObserverLooper: (Runnable) -> Boolean,
    closeObserver: () -> Unit
) {
    if (isOnObserverLooper) {
        closeObserver()
        return
    }
    val posted = try {
        postToObserverLooper(Runnable {
            try {
                closeObserver()
            } catch (error: Throwable) {
                if (isFatalBridgeError(error)) throw error
            }
        })
    } catch (error: Throwable) {
        if (isFatalBridgeError(error)) throw error
        false
    }
    if (!posted) {
        try {
            closeObserver()
        } catch (error: Throwable) {
            if (isFatalBridgeError(error)) throw error
        }
    }
}

internal class MemoryBudgetSubscriber(
    val released: AtomicBoolean,
    val lifecycle: LifecycleScope,
    val ownerDispatcher: OwnerDispatcher,
    val escalator: MemoryBudgetEscalator,
    val isSessionClosed: () -> Boolean = { false },
    val trimCaches: () -> Unit,
    val releaseScoped: () -> Unit,
    val releaseProcess: () -> Unit,
    val onOverBudget: ((Long) -> Unit)?
)

/**
 * 同进程同键（[Looper]）单观察器扇出中心（纯 JVM 可测）：
 * - 多个窗口订阅同一 [K] 时复用单一底层观察器 [O] 与缓存投递器；
 * - 单次超限回调只读一次 `snapshot()`，并将同一事件的 `PROCESS_GRAPHICS` 释放去重为至多执行一次；
 * - 最后一个订阅者取消时立即移除映射并经 [closeObserverOnLooper] 关闭底层观察器。
 */
internal class MemoryBudgetFanoutHub<K : Any, O : Any>(
    private val readObserverSnapshot: (O) -> MemoryBudgetReading?,
    private val closeObserver: (O) -> Unit
) {
    private class Channel<O : Any>(
        val slot: ObserverSlot<O>,
        val isOnObserverLooper: () -> Boolean
    ) {
        val subscribers = CopyOnWriteArrayList<MemoryBudgetSubscriber>()
        @Volatile var postToObserverLooper: ((Runnable) -> Boolean)? = null
        @Volatile var closed = false
    }

    private val lock = Any()
    private val channels = IdentityHashMap<K, Channel<O>>()

    fun subscribe(
        key: K,
        subscriber: MemoryBudgetSubscriber,
        isOnObserverLooper: () -> Boolean,
        createPoster: () -> (Runnable) -> Boolean,
        openObserver: (LongConsumer) -> O?
    ): (() -> Unit)? {
        val channel: Channel<O> = synchronized(lock) {
            val existing = channels[key]
            if (existing != null && !existing.closed) {
                existing.subscribers.add(subscriber)
                existing
            } else {
                val created = Channel<O>(
                    slot = ObserverSlot(),
                    isOnObserverLooper = isOnObserverLooper
                )
                created.subscribers.add(subscriber)
                val observer = try {
                    openObserver(LongConsumer { budgetBytes ->
                        dispatchChannelOverBudget(created, budgetBytes)
                    })
                } catch (failure: Throwable) {
                    created.closed = true
                    created.subscribers.remove(subscriber)
                    created.slot.publish(null)
                    throw failure
                }
                if (observer == null) {
                    created.closed = true
                    created.subscribers.remove(subscriber)
                    created.slot.publish(null)
                    return null
                }
                created.postToObserverLooper = try {
                    createPoster()
                } catch (failure: Throwable) {
                    created.closed = true
                    created.subscribers.remove(subscriber)
                    created.slot.publish(null)
                    var primary = failure
                    try {
                        closeObserver(observer)
                    } catch (cleanup: Throwable) {
                        primary = combineBridgeFailure(primary, cleanup)
                    }
                    throw primary
                }
                created.slot.publish(observer)
                channels[key] = created
                created
            }
        }
        return {
            if (subscriber.released.compareAndSet(false, true)) {
                var toClose: O? = null
                synchronized(lock) {
                    channel.subscribers.remove(subscriber)
                    if (channel.subscribers.isEmpty() && !channel.closed) {
                        channel.closed = true
                        if (channels[key] === channel) {
                            channels.remove(key)
                        }
                        toClose = channel.slot.takeAndClose()
                    }
                }
                val active = toClose
                if (active != null) {
                    val poster = channel.postToObserverLooper ?: { false }
                    closeObserverOnLooper(
                        isOnObserverLooper = channel.isOnObserverLooper(),
                        postToObserverLooper = poster,
                        closeObserver = { closeObserver(active) }
                    )
                }
            }
        }
    }

    internal fun activeChannelCount(): Int = synchronized(lock) { channels.size }

    private fun dispatchChannelOverBudget(channel: Channel<O>, budgetBytes: Long) {
        if (channel.closed) return
        val activeSubscribers = channel.subscribers
        if (activeSubscribers.isEmpty()) return
        var hasLiveSubscriber = false
        for (subscriber in activeSubscribers) {
            if (!subscriber.released.get() && !subscriber.lifecycle.admissionClosed()) {
                hasLiveSubscriber = true
                break
            }
        }
        if (!hasLiveSubscriber) return
        val snapshot = try {
            channel.slot.awaitOrNull()?.let(readObserverSnapshot)
        } catch (error: Throwable) {
            if (isFatalBridgeError(error)) throw error
            null
        }
        val processReleased = AtomicBoolean(false)
        for (subscriber in activeSubscribers) {
            handleOverBudgetEvent(
                budgetBytes = budgetBytes,
                released = subscriber.released,
                lifecycle = subscriber.lifecycle,
                ownerDispatcher = subscriber.ownerDispatcher,
                escalator = subscriber.escalator,
                readSnapshot = { snapshot },
                isSessionClosed = subscriber.isSessionClosed,
                trimCaches = subscriber.trimCaches,
                releaseScoped = subscriber.releaseScoped,
                releaseProcess = {
                    if (processReleased.compareAndSet(false, true)) {
                        subscriber.releaseProcess()
                    }
                },
                onOverBudget = subscriber.onOverBudget
            )
        }
    }
}

/**
 * 内存超限回调入口（运行在观察器注册时的 [Looper] 线程，可能是后台 `HandlerThread`）：
 * - 在调用方线程仅判线程安全的 [released] 与 `lifecycle.admissionClosed()`，绝不调用要求所有者线程的
 *   `lifecycle.isClosed`；
 * - 在观察器线程读取 [readSnapshot]，再经 [ownerDispatcher] 切回窗口所有者线程做三阶梯分级判定、图形释放与宿主回调。
 */
internal fun handleOverBudgetEvent(
    budgetBytes: Long,
    released: AtomicBoolean,
    lifecycle: LifecycleScope,
    ownerDispatcher: OwnerDispatcher,
    escalator: MemoryBudgetEscalator,
    readSnapshot: () -> MemoryBudgetReading?,
    isSessionClosed: () -> Boolean = { false },
    trimCaches: () -> Unit = {},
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
            MemoryBudgetAction.TRIM_CACHES -> {
                if (isSessionClosed()) releaseProcess() else trimCaches()
            }
            MemoryBudgetAction.SESSION_GRAPHICS -> {
                if (isSessionClosed()) releaseProcess() else releaseScoped()
            }
            MemoryBudgetAction.PROCESS_GRAPHICS -> releaseProcess()
        }
        onOverBudget?.invoke(budgetBytes)
    }
    if (ownerDispatcher.isOwnerThread()) deliver.run() else ownerDispatcher.post(deliver)
}

internal enum class MemoryBudgetAction {
    /** 一阶轻度超限：仅修剪当前窗口会话的可重建缓存（保留前台活跃玻璃）。 */
    TRIM_CACHES,
    /** 二阶持续轻度超限：仅释放当前窗口局部会话的图形资源。 */
    SESSION_GRAPHICS,
    /** 三阶重度超限、冷却期内连续升级或无局部会话：升级为全进程图形资源释放。 */
    PROCESS_GRAPHICS
}

/**
 * 内存超限平滑三阶梯分级判定（纯 JVM 可测）：
 * - 无局部会话、无有效预算分母或进程/包超限 ≥ 115% 时直接走 [MemoryBudgetAction.PROCESS_GRAPHICS]；
 * - 有局部会话且轻度超限（< 115%）时，在冷却窗口 [cooldownMs] 内按
 *   `TRIM_CACHES` → `SESSION_GRAPHICS` → `PROCESS_GRAPHICS` 三阶平滑升级；
 * - 超过 [cooldownMs]（默认 60 秒）后自动冷却复位回首阶，消除数小时前轻度超限粘滞升级的问题。
 */
internal class MemoryBudgetEscalator(
    private val hasScopedSession: Boolean,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val clockMs: () -> Long = ::defaultElapsedRealtimeMs
) {
    init {
        require(cooldownMs >= 0L) { "cooldownMs must be >= 0, got $cooldownMs" }
    }

    private var stage = 0
    private var lastEventAtMs = Long.MIN_VALUE

    fun classify(
        usageBytes: Long,
        processBudgetBytes: Long,
        packageUsageBytes: Long,
        packageBudgetBytes: Long,
        nowMs: Long = clockMs()
    ): MemoryBudgetAction {
        if (!hasScopedSession) {
            stage = 0
            lastEventAtMs = nowMs
            return MemoryBudgetAction.PROCESS_GRAPHICS
        }
        val cooledDown = if (lastEventAtMs == Long.MIN_VALUE || nowMs < lastEventAtMs) {
            true
        } else {
            val delta = nowMs - lastEventAtMs
            delta < 0L || delta >= cooldownMs
        }
        if (cooledDown) {
            stage = 0
        }
        lastEventAtMs = nowMs
        val processMild = usageBytes > 0L && processBudgetBytes > 0L &&
            usageBytes.toDouble() < processBudgetBytes.toDouble() * SEVERE_OVERRUN_RATIO
        val packageSevere = packageBudgetBytes > 0L &&
            packageUsageBytes.toDouble() >= packageBudgetBytes.toDouble() * SEVERE_OVERRUN_RATIO
        if (!processMild || packageSevere) {
            stage = 0
            return MemoryBudgetAction.PROCESS_GRAPHICS
        }
        return when (stage) {
            0 -> {
                stage = 1
                MemoryBudgetAction.TRIM_CACHES
            }
            1 -> {
                stage = 2
                MemoryBudgetAction.SESSION_GRAPHICS
            }
            else -> {
                stage = 0
                MemoryBudgetAction.PROCESS_GRAPHICS
            }
        }
    }

    internal companion object {
        const val SEVERE_OVERRUN_RATIO = 1.15
        const val DEFAULT_COOLDOWN_MS = 60_000L
    }
}

private fun defaultElapsedRealtimeMs(): Long = try {
    SystemClock.elapsedRealtime()
} catch (_: RuntimeException) {
    System.nanoTime() / 1_000_000L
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
