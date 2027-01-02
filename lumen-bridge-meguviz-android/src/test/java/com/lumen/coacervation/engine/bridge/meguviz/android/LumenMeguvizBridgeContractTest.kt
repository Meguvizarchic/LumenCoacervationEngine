// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.bridge.meguviz.android

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.lumen.coacervation.engine.host.LumenSurfaceSessionOptions
import com.lumen.coacervation.engine.model.LumenPalette
import io.github.jichuo1.meguviz.android.runtime.core.LifecycleScope
import io.github.jichuo1.meguviz.android.runtime.core.OwnerDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.LongConsumer

class LumenMeguvizBridgeContractTest {
    private fun source(name: String): String {
        for (relative in listOf(
            "src/main/java/com/lumen/coacervation/engine/bridge/meguviz/android/$name",
            "lumen-bridge-meguviz-android/src/main/java/com/lumen/coacervation/engine/bridge/meguviz/android/$name"
        )) {
            val file = File(relative)
            if (file.isFile) return file.readText().replace("\r\n", "\n")
        }
        throw AssertionError("$name not found")
    }

    private val dummyOwner = object : LifecycleOwner {
        override val lifecycle: Lifecycle
            get() = throw UnsupportedOperationException("not called by SessionVisibilityCoordinator")
    }

    private fun testDispatcher(ownerThread: Thread, posted: MutableList<Runnable>): OwnerDispatcher =
        object : OwnerDispatcher {
            override fun isOwnerThread(): Boolean = Thread.currentThread() === ownerThread
            override fun post(callback: Runnable): Boolean {
                posted.add(callback)
                return true
            }
            override fun remove(callback: Runnable) {
                posted.remove(callback)
            }
        }

    @Test fun activityBridgeRollsBackThrowableListenersAndAutoDrivesVisibility() {
        val activity = source("LumenMeguvizActivity.kt")
        assertTrue(activity.contains("private const val WINDOW_NAMESPACE = \"lumen\""))
        assertTrue("Activity bridge should reuse MeguvizAndroid isUiInNightMode",
            activity.contains("isUiInNightMode"))
        assertFalse("Activity bridge must not duplicate night-mode bitmask logic",
            activity.contains("private fun isNight("))
        assertTrue("Activity bridge must validate non-null attached Window with clear IllegalStateException",
            activity.contains("val hostWindow = requireAttachedWindow(javaClass.name, window)"))
        assertTrue("Activity bridge must report exact mismatched arguments on idempotent re-entry",
            activity.contains("throw IllegalStateException(describeRequestMismatch(previous, request))"))
        assertTrue("Activity bridge must use lightweight created.isPaused instead of diagnostics().paused",
            activity.contains("isPaused = { created.isPaused }") &&
                !activity.contains("created.diagnostics().paused"))
        assertTrue("Activity bridge must refresh Meguviz configuration unconditionally when provider != null",
            activity.contains("if (provider != null) {") &&
                activity.contains("refreshConfiguration = { meguviz.refreshConfiguration() }") &&
                activity.contains("followNightMode = palette == null"))
        assertTrue("Rollback must catch Throwable (including Error), not only RuntimeException",
            activity.contains("catch (failure: Throwable)"))
        assertTrue("Rollback must remove unowned visibility observer",
            activity.contains("if (!visibilityOwned && visibilityObserver != null)"))
        assertTrue("Rollback must remove unowned OnConfigurationChangedListener",
            activity.contains("if (!configOwned && configListener != null && provider != null)"))
        assertTrue("Activity bridge wires LifecycleEventObserver cleanup into WindowSession.own",
            activity.contains("owner.lifecycle.addObserver(coordinator)") &&
                activity.contains("owner.lifecycle.removeObserver(coordinator)"))
        assertTrue("Config listener closes self-created OBSERVE WindowSession once Lumen session is closed",
            activity.contains("if (created.isClosed) {\n                    if (!meguviz.lifecycle().isClosed) meguviz.close()"))
        assertTrue("Rollback must combine cleanup failures without masking Fatal Error",
            activity.contains("primary = combineBridgeFailure(primary, cleanup)"))
    }

    @Test fun windowBridgeSupportsMemoryBudgetAndSafeRollback() {
        val window = source("LumenMeguvizWindow.kt")
        assertTrue(window.contains("catch (failure: Throwable)"))
        assertTrue(window.contains("session.close()"))
        assertTrue(window.contains("primary = combineBridgeFailure(primary, cleanup)"))
        assertTrue("Window bridge keeps non-OBSERVE admission check before opening Lumen session",
            window.contains("check(!lifecycle.isClosed && !lifecycle.admissionClosed())"))
        assertFalse("VETO-1: bridge must stay compatible with Central meguviz 1.2.0 and never call observePackage",
            window.contains("observePackage"))
        assertTrue("Memory budget bridge fans out via sharedMemoryBudgetHub and returns null below API 37.2",
            window.contains("sharedMemoryBudgetHub.subscribe(") &&
                window.contains("MemoryBudgetObserver.observeProcess(appContext, looper, listener)") &&
                window.contains(") ?: return null"))
        assertTrue("Memory budget bridge classifies using snapshot.processUsageBytes instead of platform budgetBytes",
            window.contains("val processUsageBytes = snapshot?.processUsageBytes ?: 0L") &&
                window.contains("usageBytes = processUsageBytes"))
        assertTrue("Memory budget bridge dispatches non-owner looper events back to WindowSession owner thread",
            window.contains("if (ownerDispatcher.isOwnerThread()) deliver.run() else ownerDispatcher.post(deliver)"))
        assertTrue("Memory budget bridge caches Handler(looper) and closes observer with post==false direct fallback",
            window.contains("val released = AtomicBoolean(false)") &&
                window.contains("val cachedHandler = Handler(looper)") &&
                window.contains("closeObserverOnLooper(") &&
                window.contains("if (!posted) {"))
        assertTrue("Memory budget bridge owns Registration and closes observer on rollback",
            window.contains("own(registration)") && window.contains("closeObserver.run()"))
        assertTrue("Background callback must check thread-safe admissionClosed() and never call owner-only isClosed before dispatch",
            window.contains("if (released.get() || lifecycle.admissionClosed()) return") &&
                window.contains("if (released.get() || lifecycle.isClosed || lifecycle.admissionClosed()) return@Runnable") &&
                !window.contains("if (released.get() || lifecycle.isClosed || lifecycle.admissionClosed()) return@LongConsumer"))
        assertTrue("Memory budget bridge uses 3-tier escalation (trimCaches -> releaseGraphics -> LumenEngine.releaseGraphics)",
            window.contains("session?.trimCaches()") &&
                window.contains("session?.releaseGraphics()") &&
                window.contains("LumenEngine.releaseGraphics()"))
    }

    @Test fun activityBridgeRejectsNullWindowExplainsMismatchAndAlwaysRefreshesConfiguration() {
        val error = assertThrows(IllegalStateException::class.java) {
            requireAttachedWindow("com.example.DetachedActivity", null)
        }
        assertTrue(error.message?.contains("com.example.DetachedActivity") == true)
        assertTrue(error.message?.contains("no attached Window") == true)

        val light = LumenPalette.neutral(dark = false)
        val dark = LumenPalette.neutral(dark = true)
        val defaultOpts = LumenSurfaceSessionOptions()
        val altOpts = LumenSurfaceSessionOptions(maxSurfaces = 4)

        val paletteOnly = describeRequestMismatch(Request(light, defaultOpts), Request(dark, defaultOpts))
        assertTrue(paletteOnly.contains("palette"))
        assertFalse(paletteOnly.contains("options"))

        val optionsOnly = describeRequestMismatch(Request(light, defaultOpts), Request(light, altOpts))
        assertTrue(optionsOnly.contains("options"))
        assertFalse(optionsOnly.contains("palette"))

        val both = describeRequestMismatch(Request(light, defaultOpts), Request(dark, altOpts))
        assertTrue(both.contains("palette") && both.contains("options"))

        val missingPrev = describeRequestMismatch(null, Request(light, defaultOpts))
        assertTrue(missingPrev.contains("unavailable"))

        // Explicit palette (followNightMode = false): MUST still call refreshConfiguration() without changing palette.
        var refreshes = 0
        var paletteUpdates = 0
        var windowCloses = 0
        var sessionClosed = false
        var windowClosed = false
        var canRefresh = true
        val explicitPaletteCoord = ActivityConfigurationCoordinator(
            isSessionClosed = { sessionClosed },
            isWindowClosed = { windowClosed },
            canRefreshWindow = { canRefresh },
            closeWindow = { windowClosed = true; windowCloses++ },
            refreshConfiguration = { refreshes++ },
            followNightMode = false,
            initialNight = false,
            updateNightPalette = { paletteUpdates++ }
        )
        explicitPaletteCoord.onConfigurationChanged(isNightNow = true)
        assertEquals(1, refreshes)
        assertEquals(0, paletteUpdates)
        assertEquals(0, windowCloses)

        // When window admission is closed, refreshConfiguration() is skipped safely.
        canRefresh = false
        explicitPaletteCoord.onConfigurationChanged(isNightNow = false)
        assertEquals(1, refreshes)

        // Null palette (followNightMode = true): always refreshes configuration, updates palette only when night flips.
        var nightRefreshes = 0
        val nightUpdates = mutableListOf<Boolean>()
        val autoNightCoord = ActivityConfigurationCoordinator(
            isSessionClosed = { sessionClosed },
            isWindowClosed = { windowClosed },
            canRefreshWindow = { !windowClosed },
            closeWindow = { windowClosed = true; windowCloses++ },
            refreshConfiguration = { nightRefreshes++ },
            followNightMode = true,
            initialNight = false,
            updateNightPalette = { nightUpdates += it }
        )
        autoNightCoord.onConfigurationChanged(isNightNow = false) // DPI/fold change without theme flip
        assertEquals(1, nightRefreshes)
        assertTrue(nightUpdates.isEmpty())
        autoNightCoord.onConfigurationChanged(isNightNow = true) // Night flip
        assertEquals(2, nightRefreshes)
        assertEquals(listOf(true), nightUpdates)

        // Closed Lumen session triggers closing the bridge-owned OBSERVE WindowSession and skips refresh.
        sessionClosed = true
        autoNightCoord.onConfigurationChanged(isNightNow = false)
        assertEquals(2, nightRefreshes)
        assertEquals(1, windowCloses)
        assertTrue(windowClosed)
    }

    @Test fun closeObserverOnLooperHandlesDeadHandlerThreadFallbackAndFatalError() {
        // 1. Already on observer looper: invokes close directly without posting.
        var directCloses = 0
        var posts = 0
        closeObserverOnLooper(
            isOnObserverLooper = true,
            postToObserverLooper = { posts++; true },
            closeObserver = { directCloses++ }
        )
        assertEquals(1, directCloses)
        assertEquals(0, posts)

        // 2. Off looper, post succeeds: runs posted runnable.
        var asyncCloses = 0
        var captured: Runnable? = null
        closeObserverOnLooper(
            isOnObserverLooper = false,
            postToObserverLooper = { r -> captured = r; true },
            closeObserver = { asyncCloses++ }
        )
        assertEquals(0, asyncCloses)
        assertNotNull(captured)
        captured!!.run()
        assertEquals(1, asyncCloses)

        // 3. Off looper, post returns false (dead HandlerThread): falls back to protective direct close.
        var fallbackCloses = 0
        closeObserverOnLooper(
            isOnObserverLooper = false,
            postToObserverLooper = { false },
            closeObserver = { fallbackCloses++ }
        )
        assertEquals(1, fallbackCloses)

        // 4. Off looper, post throws non-fatal exception: falls back to direct close; non-fatal in close swallowed.
        var throwingFallbackCalls = 0
        closeObserverOnLooper(
            isOnObserverLooper = false,
            postToObserverLooper = { throw IllegalStateException("looper dead") },
            closeObserver = { throwingFallbackCalls++; throw IllegalStateException("binder refused") }
        )
        assertEquals(1, throwingFallbackCalls)

        // 5. Fatal Error in fallback close must be rethrown.
        assertThrows(OutOfMemoryError::class.java) {
            closeObserverOnLooper(
                isOnObserverLooper = false,
                postToObserverLooper = { false },
                closeObserver = { throw OutOfMemoryError("fatal") }
            )
        }
    }

    @Test fun observerSlotEliminatesInitRaceWithoutSelfDeadlock() {
        // Same-thread synchronous reentrant callback returns null immediately without deadlocking.
        val reentrantSlot = ObserverSlot<String>()
        assertNull(reentrantSlot.awaitOrNull())
        reentrantSlot.publish("ready")
        assertEquals("ready", reentrantSlot.awaitOrNull())
        assertEquals("ready", reentrantSlot.takeAndClose())
        assertNull(reentrantSlot.awaitOrNull())

        // Cross-thread race: background callback arrives BEFORE publish() completes, waits, and sees published observer.
        val slot = ObserverSlot<String>()
        val started = CountDownLatch(1)
        val observed = AtomicReference<String?>(null)
        val bg = Thread({
            started.countDown()
            observed.set(slot.awaitOrNull())
        }, "test-observer-slot-race")
        bg.start()
        assertTrue(started.await(2, TimeUnit.SECONDS))
        Thread.sleep(25)
        slot.publish("observer-handle")
        bg.join(2_000)
        assertEquals("observer-handle", observed.get())
    }

    @Test fun fanoutHubSharesSingleObserverDeduplicatesProcessReleaseAndClosesOnLastUnsubscribe() {
        val ownerThread = Thread.currentThread()
        val posted = CopyOnWriteArrayList<Runnable>()
        val dispatcher = testDispatcher(ownerThread, posted)
        val scope1 = LifecycleScope(dispatcher) { throw it }
        val scope2 = LifecycleScope(dispatcher) { throw it }

        val openedObservers = AtomicInteger(0)
        val createdPosters = AtomicInteger(0)
        val snapshotReads = AtomicInteger(0)
        val observerCloses = AtomicInteger(0)
        val capturedListener = AtomicReference<LongConsumer?>(null)
        var currentReading = MemoryBudgetReading(100_000_000L, 105_000_000L, 100_000_000L, 105_000_000L)
        var posterAccepts = true

        val hub = MemoryBudgetFanoutHub<Any, String>(
            readObserverSnapshot = {
                snapshotReads.incrementAndGet()
                currentReading
            },
            closeObserver = { observerCloses.incrementAndGet() }
        )

        var trims1 = 0; var scoped1 = 0; var processCalls = 0; var cb1 = 0
        var trims2 = 0; var scoped2 = 0; var cb2 = 0
        var session2Closed = false
        val looperKey = Any()

        val sub1 = MemoryBudgetSubscriber(
            released = AtomicBoolean(false),
            lifecycle = scope1,
            ownerDispatcher = dispatcher,
            escalator = MemoryBudgetEscalator(hasScopedSession = true, cooldownMs = 60_000L) { 1_000L },
            isSessionClosed = { false },
            trimCaches = { trims1++ },
            releaseScoped = { scoped1++ },
            releaseProcess = { processCalls++ },
            onOverBudget = { cb1++ }
        )
        val sub2 = MemoryBudgetSubscriber(
            released = AtomicBoolean(false),
            lifecycle = scope2,
            ownerDispatcher = dispatcher,
            escalator = MemoryBudgetEscalator(hasScopedSession = true, cooldownMs = 60_000L) { 1_000L },
            isSessionClosed = { session2Closed },
            trimCaches = { trims2++ },
            releaseScoped = { scoped2++ },
            releaseProcess = { processCalls++ },
            onOverBudget = { cb2++ }
        )

        // Null openObserver cleans up channel cleanly.
        val unsupported = hub.subscribe(
            key = Any(),
            subscriber = sub1,
            isOnObserverLooper = { false },
            createPoster = { createdPosters.incrementAndGet(); { true } },
            openObserver = { null }
        )
        assertNull(unsupported)
        assertEquals(0, hub.activeChannelCount())
        assertEquals(0, createdPosters.get())

        // Subscribe two windows on the same Looper key -> single observer, single cached poster.
        val unsub1 = hub.subscribe(
            key = looperKey,
            subscriber = sub1,
            isOnObserverLooper = { false },
            createPoster = { createdPosters.incrementAndGet(); { task -> if (posterAccepts) { task.run(); true } else false } },
            openObserver = { listener ->
                openedObservers.incrementAndGet()
                capturedListener.set(listener)
                "shared-observer"
            }
        )!!
        val unsub2 = hub.subscribe(
            key = looperKey,
            subscriber = sub2,
            isOnObserverLooper = { false },
            createPoster = { createdPosters.incrementAndGet(); { true } },
            openObserver = {
                openedObservers.incrementAndGet()
                "unexpected-second-observer"
            }
        )!!
        assertEquals(1, openedObservers.get())
        assertEquals(1, createdPosters.get())
        assertEquals(1, hub.activeChannelCount())

        // Mild event from bg thread: snapshot read ONCE, fans out to both windows (stage 0 -> trimCaches).
        val bg1 = Thread({ capturedListener.get()!!.accept(100_000_000L) }, "bg-budget-1")
        bg1.start(); bg1.join(3_000)
        assertEquals(1, snapshotReads.get())
        assertEquals(2, posted.size)
        while (posted.isNotEmpty()) posted.removeAt(0).run()
        assertEquals(1, trims1)
        assertEquals(1, trims2)
        assertEquals(0, scoped1)
        assertEquals(0, scoped2)
        assertEquals(0, processCalls)
        assertEquals(1, cb1)
        assertEquals(1, cb2)

        // Severe event (>= 115%): snapshot read ONCE, both subscribers escalate to PROCESS_GRAPHICS,
        // but process-wide LumenEngine.releaseGraphics() runs AT MOST ONCE!
        currentReading = MemoryBudgetReading(100_000_000L, 130_000_000L, 100_000_000L, 100_000_000L)
        val bg2 = Thread({ capturedListener.get()!!.accept(100_000_000L) }, "bg-budget-2")
        bg2.start(); bg2.join(3_000)
        assertEquals(2, snapshotReads.get())
        assertEquals(2, posted.size)
        while (posted.isNotEmpty()) posted.removeAt(0).run()
        assertEquals("Shared process release must be deduplicated across windows", 1, processCalls)
        assertEquals(2, cb1)
        assertEquals(2, cb2)

        // Closed session on mild event falls back to releaseProcess.
        currentReading = MemoryBudgetReading(100_000_000L, 105_000_000L, 100_000_000L, 105_000_000L)
        session2Closed = true
        val bg3 = Thread({ capturedListener.get()!!.accept(100_000_000L) }, "bg-budget-3")
        bg3.start(); bg3.join(3_000)
        while (posted.isNotEmpty()) posted.removeAt(0).run()
        assertEquals(2, trims1)
        assertEquals(1, trims2)
        assertEquals(2, processCalls)

        // Unsubscribing first window keeps observer open; unsubscribing last closes it even when post returns false!
        unsub1()
        assertEquals(1, hub.activeChannelCount())
        assertEquals(0, observerCloses.get())

        posterAccepts = false
        unsub2()
        assertEquals(0, hub.activeChannelCount())
        assertEquals(1, observerCloses.get())
        // Idempotent second unsubscribe does not close twice.
        unsub2()
        assertEquals(1, observerCloses.get())

        scope1.close()
        scope2.close()
    }

    @Test fun backgroundOverBudgetCallbackNeverTouchesOwnerOnlyIsClosedAndDispatchesToOwner() {
        val ownerThread = Thread.currentThread()
        val posted = CopyOnWriteArrayList<Runnable>()
        val dispatcher = testDispatcher(ownerThread, posted)
        val scope = LifecycleScope(dispatcher) { throw it }
        val escalator = MemoryBudgetEscalator(hasScopedSession = true)
        val released = AtomicBoolean(false)
        var snapshotThread: Thread? = null
        var releaseThread: Thread? = null
        var trims = 0
        var scopedReleases = 0
        var processReleases = 0
        val receivedBudgets = mutableListOf<Long>()
        val bgError = AtomicReference<Throwable?>(null)

        // 1. Severe over-budget on a background thread (real processUsageBytes = 130 MB vs budget = 100 MB):
        //    must NOT throw IllegalStateException from LifecycleScope.isClosed(), must read snapshot on bg thread,
        //    must post delivery to ownerDispatcher, and must escalate to process release instead of mild trim/scoped release.
        val worker = Thread({
            try {
                handleOverBudgetEvent(
                    budgetBytes = 100_000_000L,
                    released = released,
                    lifecycle = scope,
                    ownerDispatcher = dispatcher,
                    escalator = escalator,
                    readSnapshot = {
                        snapshotThread = Thread.currentThread()
                        MemoryBudgetReading(100_000_000L, 130_000_000L, 100_000_000L, 90_000_000L)
                    },
                    trimCaches = {
                        releaseThread = Thread.currentThread()
                        trims++
                    },
                    releaseScoped = {
                        releaseThread = Thread.currentThread()
                        scopedReleases++
                    },
                    releaseProcess = {
                        releaseThread = Thread.currentThread()
                        processReleases++
                    },
                    onOverBudget = { receivedBudgets += it }
                )
            } catch (t: Throwable) {
                bgError.set(t)
            }
        }, "test-budget-looper")
        worker.start()
        worker.join(5_000L)
        assertNull("Background callback must not throw", bgError.get())
        assertSame("snapshot() must run on the observer's background thread", worker, snapshotThread)
        assertEquals("Graphics release must wait for owner thread", 0, processReleases)
        assertEquals("Delivery runnable must be posted to OwnerDispatcher", 1, posted.size)

        // Execute posted callback on the owner thread.
        posted.removeAt(0).run()
        assertSame(ownerThread, releaseThread)
        assertEquals(0, trims)
        assertEquals(0, scopedReleases)
        assertEquals(1, processReleases)
        assertEquals(listOf(100_000_000L), receivedBudgets)

        // 2. Once admissionClosed() becomes true (requestClose from any thread), background callback short-circuits cleanly.
        scope.requestClose()
        var snapshotCalledAfterClose = false
        val workerAfterClose = Thread({
            try {
                handleOverBudgetEvent(
                    budgetBytes = 100_000_000L,
                    released = released,
                    lifecycle = scope,
                    ownerDispatcher = dispatcher,
                    escalator = escalator,
                    readSnapshot = {
                        snapshotCalledAfterClose = true
                        MemoryBudgetReading(100_000_000L, 105_000_000L, 100_000_000L, 105_000_000L)
                    },
                    trimCaches = { trims++ },
                    releaseScoped = { scopedReleases++ },
                    releaseProcess = { processReleases++ },
                    onOverBudget = { receivedBudgets += it }
                )
            } catch (t: Throwable) {
                bgError.set(t)
            }
        }, "test-budget-looper-closed")
        workerAfterClose.start()
        workerAfterClose.join(5_000L)
        assertNull(bgError.get())
        assertFalse(snapshotCalledAfterClose)
        assertTrue(posted.isEmpty())
        scope.close()
    }

    @Test fun visibilityCoordinatorDrivesPauseResumeWithoutClobberingManualState() {
        var closed = false
        var paused = false
        var pauseCalls = 0
        var resumeCalls = 0
        var closeNotifications = 0
        val coordinator = SessionVisibilityCoordinator(
            isClosed = { closed },
            isPaused = { paused },
            pause = { paused = true; pauseCalls++ },
            resume = { paused = false; resumeCalls++ },
            onClosed = { closeNotifications++ }
        )

        // Initial ON_START does not trigger a redundant resume.
        coordinator.onStateChanged(dummyOwner, Lifecycle.Event.ON_START)
        assertEquals(0, pauseCalls)
        assertEquals(0, resumeCalls)

        // Backgrounding pauses; foregrounding resumes.
        coordinator.onStateChanged(dummyOwner, Lifecycle.Event.ON_STOP)
        assertTrue(paused)
        assertEquals(1, pauseCalls)
        assertEquals(0, resumeCalls)

        coordinator.onStateChanged(dummyOwner, Lifecycle.Event.ON_START)
        assertFalse(paused)
        assertEquals(1, pauseCalls)
        assertEquals(1, resumeCalls)

        // Manual pause before ON_STOP is never overridden by a later ON_START.
        paused = true
        coordinator.onStateChanged(dummyOwner, Lifecycle.Event.ON_STOP)
        coordinator.onStateChanged(dummyOwner, Lifecycle.Event.ON_START)
        assertTrue(paused)
        assertEquals(1, pauseCalls)
        assertEquals(1, resumeCalls)

        // Once closed manually, lifecycle callbacks notify teardown and never pause/resume.
        closed = true
        paused = false
        coordinator.onStateChanged(dummyOwner, Lifecycle.Event.ON_STOP)
        coordinator.onStateChanged(dummyOwner, Lifecycle.Event.ON_START)
        assertEquals(1, pauseCalls)
        assertEquals(1, resumeCalls)
        assertEquals(2, closeNotifications)
    }

    @Test fun memoryBudgetEscalatorAppliesThreeTierReleaseCooldownResetAndPreventsOverflow() {
        assertThrows(IllegalArgumentException::class.java) {
            MemoryBudgetEscalator(hasScopedSession = true, cooldownMs = -1L)
        }

        // Without a scoped session, always release process-wide graphics.
        val processOnly = MemoryBudgetEscalator(hasScopedSession = false, cooldownMs = 60_000L)
        assertEquals(
            MemoryBudgetAction.PROCESS_GRAPHICS,
            processOnly.classify(105L, 100L, 100L, 100L, nowMs = 1_000L)
        )

        // With a scoped session, mild over-budget escalates smoothly across 3 tiers within cooldown window:
        // TRIM_CACHES -> SESSION_GRAPHICS -> PROCESS_GRAPHICS -> wraps back to TRIM_CACHES.
        var clock = 10_000L
        val scoped = MemoryBudgetEscalator(hasScopedSession = true, cooldownMs = 60_000L) { clock }
        assertEquals(
            MemoryBudgetAction.TRIM_CACHES,
            scoped.classify(105_000_000L, 100_000_000L, 105_000_000L, 100_000_000L)
        )
        clock += 59_999L // still inside cooldown
        assertEquals(
            MemoryBudgetAction.SESSION_GRAPHICS,
            scoped.classify(105_000_000L, 100_000_000L, 105_000_000L, 100_000_000L)
        )
        clock += 1_000L
        assertEquals(
            MemoryBudgetAction.PROCESS_GRAPHICS,
            scoped.classify(105_000_000L, 100_000_000L, 105_000_000L, 100_000_000L)
        )

        // After cooldown (>= 60_000ms), stage resets cleanly back to TRIM_CACHES (never sticky hours later).
        clock += 10_000L
        assertEquals(
            MemoryBudgetAction.TRIM_CACHES,
            scoped.classify(105_000_000L, 100_000_000L, 105_000_000L, 100_000_000L)
        )
        clock += 60_000L // exact boundary resets stage to 0
        assertEquals(
            MemoryBudgetAction.TRIM_CACHES,
            scoped.classify(105_000_000L, 100_000_000L, 105_000_000L, 100_000_000L)
        )
        // Clock rollback / 64-bit wraparound resets stage safely instead of locking.
        assertEquals(
            MemoryBudgetAction.TRIM_CACHES,
            scoped.classify(105_000_000L, 100_000_000L, 105_000_000L, 100_000_000L, nowMs = Long.MAX_VALUE - 5L)
        )
        assertEquals(
            MemoryBudgetAction.TRIM_CACHES,
            scoped.classify(105_000_000L, 100_000_000L, 105_000_000L, 100_000_000L, nowMs = Long.MIN_VALUE + 5L)
        )

        // Severe process over-budget (>= 115%) escalates immediately even on first event and resets stage.
        val severeProcess = MemoryBudgetEscalator(hasScopedSession = true, cooldownMs = 60_000L)
        assertEquals(
            MemoryBudgetAction.PROCESS_GRAPHICS,
            severeProcess.classify(115_000_000L, 100_000_000L, 90_000_000L, 100_000_000L, nowMs = 1_000L)
        )
        assertEquals(
            MemoryBudgetAction.TRIM_CACHES,
            severeProcess.classify(105_000_000L, 100_000_000L, 90_000_000L, 100_000_000L, nowMs = 2_000L)
        )

        // Severe package over-budget (>= 115%) escalates immediately.
        val severePackage = MemoryBudgetEscalator(hasScopedSession = true, cooldownMs = 60_000L)
        assertEquals(
            MemoryBudgetAction.PROCESS_GRAPHICS,
            severePackage.classify(102_000_000L, 100_000_000L, 120_000_000L, 100_000_000L, nowMs = 1_000L)
        )

        // Missing/zero budget denominator escalates safely.
        val unknownBudget = MemoryBudgetEscalator(hasScopedSession = true, cooldownMs = 60_000L)
        assertEquals(
            MemoryBudgetAction.PROCESS_GRAPHICS,
            unknownBudget.classify(50_000_000L, 0L, 0L, 0L, nowMs = 1_000L)
        )

        // Huge Long values near Long.MAX_VALUE / 2 must not overflow.
        val huge = MemoryBudgetEscalator(hasScopedSession = true, cooldownMs = 60_000L)
        val halfMax = Long.MAX_VALUE / 2L
        assertEquals(
            MemoryBudgetAction.TRIM_CACHES,
            huge.classify(halfMax + halfMax / 20L, halfMax, halfMax, halfMax, nowMs = 1_000L)
        )
    }

    @Test fun combineBridgeFailurePromotesFatalErrorAndPreventsSelfSuppression() {
        val runtime = IllegalStateException("primary")
        val secondary = IllegalArgumentException("cleanup")
        val combined = combineBridgeFailure(runtime, secondary)
        assertSame(runtime, combined)
        assertEquals(1, combined.suppressed.size)
        assertSame(secondary, combined.suppressed[0])

        val primaryRuntime = IllegalStateException("open failed")
        val oom = OutOfMemoryError("cleanup oom")
        val promoted = combineBridgeFailure(primaryRuntime, oom)
        assertSame(oom, promoted)
        assertEquals(1, promoted.suppressed.size)
        assertSame(primaryRuntime, promoted.suppressed[0])

        val same = IllegalStateException("same")
        assertSame(same, combineBridgeFailure(same, same))
        assertEquals(0, same.suppressed.size)
    }
}
