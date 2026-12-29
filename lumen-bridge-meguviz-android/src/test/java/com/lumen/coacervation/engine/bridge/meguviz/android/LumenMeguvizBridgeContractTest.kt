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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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

    @Test fun activityBridgeRollsBackThrowableListenersAndAutoDrivesVisibility() {
        val activity = source("LumenMeguvizActivity.kt")
        assertTrue(activity.contains("private const val WINDOW_NAMESPACE = \"lumen\""))
        assertTrue("Activity bridge should reuse MeguvizAndroid isUiInNightMode",
            activity.contains("isUiInNightMode"))
        assertFalse("Activity bridge must not duplicate night-mode bitmask logic",
            activity.contains("private fun isNight("))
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
        assertTrue("Memory budget bridge gracefully returns null below API 37.2",
            window.contains("MemoryBudgetObserver.observeProcess(host, looper, LongConsumer {") &&
                window.contains("}) ?: return null"))
        assertTrue("Memory budget bridge enforces main Looper matching WindowSession owner thread",
            window.contains("require(looper === Looper.getMainLooper())"))
        assertTrue("Memory budget bridge owns Registration and closes observer on rollback",
            window.contains("own(registration)") && window.contains("closeObserver.run()"))
        assertTrue("Memory budget bridge ignores callbacks once lifecycle admission is closed",
            window.contains("if (released || lifecycle.isClosed || lifecycle.admissionClosed()) return@LongConsumer"))
        assertTrue("Memory budget bridge escalates to LumenEngine.releaseGraphics()",
            window.contains("LumenEngine.releaseGraphics()"))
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

    @Test fun memoryBudgetEscalatorAppliesTieredReleaseAndPreventsOverflow() {
        // Without a scoped session, always release process-wide graphics.
        val processOnly = MemoryBudgetEscalator(hasScopedSession = false)
        assertEquals(
            MemoryBudgetAction.PROCESS_GRAPHICS,
            processOnly.classify(usageBytes = 105L, processBudgetBytes = 100L, packageUsageBytes = 100L, packageBudgetBytes = 100L)
        )

        // With a scoped session, mild first over-budget releases scoped session first, then escalates on repeat.
        val scoped = MemoryBudgetEscalator(hasScopedSession = true)
        assertEquals(
            MemoryBudgetAction.SESSION_GRAPHICS,
            scoped.classify(usageBytes = 105_000_000L, processBudgetBytes = 100_000_000L, packageUsageBytes = 105_000_000L, packageBudgetBytes = 100_000_000L)
        )
        assertEquals(
            MemoryBudgetAction.PROCESS_GRAPHICS,
            scoped.classify(usageBytes = 105_000_000L, processBudgetBytes = 100_000_000L, packageUsageBytes = 105_000_000L, packageBudgetBytes = 100_000_000L)
        )

        // Severe process over-budget (>= 115%) escalates immediately even on first event.
        val severeProcess = MemoryBudgetEscalator(hasScopedSession = true)
        assertEquals(
            MemoryBudgetAction.PROCESS_GRAPHICS,
            severeProcess.classify(usageBytes = 115_000_000L, processBudgetBytes = 100_000_000L, packageUsageBytes = 90_000_000L, packageBudgetBytes = 100_000_000L)
        )

        // Severe package over-budget (>= 115%) escalates immediately.
        val severePackage = MemoryBudgetEscalator(hasScopedSession = true)
        assertEquals(
            MemoryBudgetAction.PROCESS_GRAPHICS,
            severePackage.classify(usageBytes = 102_000_000L, processBudgetBytes = 100_000_000L, packageUsageBytes = 120_000_000L, packageBudgetBytes = 100_000_000L)
        )

        // Missing/zero budget denominator escalates safely.
        val unknownBudget = MemoryBudgetEscalator(hasScopedSession = true)
        assertEquals(
            MemoryBudgetAction.PROCESS_GRAPHICS,
            unknownBudget.classify(usageBytes = 50_000_000L, processBudgetBytes = 0L, packageUsageBytes = 0L, packageBudgetBytes = 0L)
        )

        // Huge Long values near Long.MAX_VALUE / 2 must not overflow.
        val huge = MemoryBudgetEscalator(hasScopedSession = true)
        val halfMax = Long.MAX_VALUE / 2L
        assertEquals(
            MemoryBudgetAction.SESSION_GRAPHICS,
            huge.classify(usageBytes = halfMax + halfMax / 20L, processBudgetBytes = halfMax, packageUsageBytes = halfMax, packageBudgetBytes = halfMax)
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
