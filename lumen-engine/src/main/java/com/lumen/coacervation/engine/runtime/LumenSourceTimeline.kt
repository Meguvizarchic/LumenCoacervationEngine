// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.runtime

/** Capture timestamps describe our request/recording, not the compositor's pixel production time. */
internal class LumenSourceTimeline {
    var epoch=1L
        private set
    var contentVersion=0L
        private set
    var capturedVersion=-1L
        private set
    var requestNanos=Long.MIN_VALUE
        private set
    var completionNanos=Long.MIN_VALUE
        private set
    fun contentChanged() { contentVersion++ }
    fun sourceChanged() { epoch++;contentVersion++;capturedVersion=-1;requestNanos=Long.MIN_VALUE;completionNanos=Long.MIN_VALUE }
    fun requested(now: Long) { requestNanos=now }
    fun completed(token: Long,version: Long,started: Long,finished: Long): Boolean {
        if(token!=epoch)return false
        capturedVersion=version;requestNanos=started;completionNanos=finished;return true
    }
    fun estimatedAgeNanos(now: Long): Long? =
        if(capturedVersion<0L)null else (now-requestNanos).coerceAtLeast(0L)
}
