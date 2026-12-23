// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine

import com.lumen.coacervation.engine.motion.LumenFixedFrameClock
import org.junit.Assert.*
import org.junit.Test

class LumenFrameClockTest {
    @Test fun replaySupportsPauseSeekAndDeterministicSteps(){val c=LumenFixedFrameClock();c.advanceMillis(16);assertEquals(16_000_000L,c.nowNanos());c.seekNanos(0);c.advanceMillis(16);assertEquals(16_000_000L,c.nowNanos())}
    @Test fun negativeAndOverflowingStepsAreRejected(){assertThrows(IllegalArgumentException::class.java){LumenFixedFrameClock(-1)};val c=LumenFixedFrameClock(Long.MAX_VALUE);assertThrows(IllegalArgumentException::class.java){c.advanceMillis(1)}}
}
