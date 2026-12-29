// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.host

import com.lumen.coacervation.engine.runtime.PreparedBackdropCache

/**
 * Optional bridge for host-owned backdrop renderers. Keep one cache per renderer kind, never per page.
 * Keys must be immutable configuration snapshots; values may contain only already published pixels
 * and independent drawing state, never Views, Activities, Contexts or closures capturing them.
 * Each cache retains one entry, 4 MiB by default. Hosts with an existing higher-resolution recipe may
 * explicitly budget up to 34 MiB (an 8 MP ARGB display image plus a 2 MiB optical image).
 * Account for every pixel buffer in [put]; additional host instances have independent budgets.
 * Eviction/graphics pressure only drops references; it never recycles or closes published pixels.
 */
public class LumenPreparedBackdropCache<K : Any, V : Any> @JvmOverloads constructor(
    maxBytes: Long = PreparedBackdropCache.MAX_BYTES_PER_RENDERER
) : AutoCloseable {
    private val cache = PreparedBackdropCache<K, V>(maxBytes)
    /** 当前缓存持有的已登记字节数；空缓存或已关闭时为 0。 */
    public val retainedBytes: Long get() = cache.retainedBytes
    /** 按不可变配置快照 [key] 查询缓存值；未命中或已关闭时返回 `null`。 */
    public fun get(key: K): V? = cache.get(key)
    /** 写入缓存条目并申报其占用的全部像素字节数 [byteCount]；超出预算或已关闭时返回 `false`。 */
    public fun put(key: K, value: V, byteCount: Long): Boolean = cache.put(key, value, byteCount)
    /** 仅丢弃缓存引用而不回收或关闭已发布的像素；关闭后为空操作。 */
    public fun clear() = cache.clear()
    override fun close() = cache.close()
}
