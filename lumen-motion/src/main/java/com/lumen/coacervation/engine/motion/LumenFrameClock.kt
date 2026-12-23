// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.motion

/** Time is local to effects; deterministic playback never reads MotionEvent timestamps as nanoTime. */
public fun interface LumenFrameClock { public fun nowNanos(): Long }

public class LumenFixedFrameClock @JvmOverloads constructor(initialNanos: Long=0L) : LumenFrameClock {
    private var now=initialNanos
    init {require(initialNanos>=0L)}
    override fun nowNanos(): Long = now
    public fun seekNanos(value: Long) {require(value>=0L);now=value}
    public fun advanceMillis(value: Long) {require(value in 0L..60_000L&&now<=Long.MAX_VALUE-value*1_000_000L);now+=value*1_000_000L}
}
