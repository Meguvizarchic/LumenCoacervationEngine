// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.liquid

/**
 * onTrimMemory 的数值不是简单的“越大越紧急”：20 表示 UI hidden，而 15 才表示前台运行
 * 临界内存。显式分类可避免用户普通切后台后永久丢失 Liquid 图形资源。
 */
internal object LiquidMemoryPolicy {
    private const val RUNNING_LOW = 10
    private const val RUNNING_CRITICAL = 15
    private const val BACKGROUND = 40
    private const val MODERATE = 60
    private const val COMPLETE = 80

    fun shouldReleaseGraphics(level: Int): Boolean =
        level == RUNNING_CRITICAL || level >= COMPLETE

    /** Android 14–17 分层修剪：释放可重建缓存与空闲捕获槽，但不永久降级到 TRANSLUCENT；20（UI_HIDDEN）不触发。 */
    fun shouldTrimCaches(level: Int): Boolean =
        level == RUNNING_LOW || level == BACKGROUND || level == MODERATE
}
