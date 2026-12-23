// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.material

/**
 * 透镜批次的并行拆分（纯策略，JVM 单测）：按录制分组，把较轻的一半交给第二条透镜线程。
 *
 * 同一份录制（[secondHalf] 的 `groups` 中引用相同的元素）的作业不拆开：组录制只能在一条线程上回放。
 * 组数不足两组、或处理器少于 [MIN_PROCESSORS] 时不拆分，避免与 UI/RenderThread 争核。
 *
 * **零分配**：每批都调一次，键、权重、排序次序与离载下标全部走可复用缓冲，[secondHalf] 只重写它们，
 * 不新建 ArrayList、不装箱整数、不调用 `sorted*`。结果按下标读（[offloadedCount]/[offloadedIndex]），
 * 在下一次 [secondHalf] 调用前有效——采集批次单线程、不交叠，调用方在本批内消费完。
 *
 * 排序本身不变（最重的组先放第一条线程）：键只有个位数，权重相等的组按首次出现次序保持稳定，
 * 与 `sortedByDescending` 的稳定次序一致，所以离载集合与旧实现逐位相同。
 */
internal object LensBatchSplit {
    const val MIN_PROCESSORS = 4
    private const val INITIAL_CAPACITY = 8

    /**
     * 进程内只查一次：`availableProcessors` 每次都要读 sysfs（2026-10-25 API 35 实测 1.44µs/次，
     * 在 pre-draw 采集里占约 8%），而设备配置的核数在进程生命周期内不变。
     */
    val deviceProcessors: Int by lazy(LazyThreadSafetyMode.PUBLICATION) { Runtime.getRuntime().availableProcessors() }

    /** 键（录制对象）按首次出现次序存放，引用相等即同一组。 */
    private var keys = arrayOfNulls<Any>(INITIAL_CAPACITY)
    /** 上一批填进 [keys] 的键数：清引用时要连同上一批留下的旧槽位一起清。 */
    private var filledKeys = 0
    /** 各键的累计开销。 */
    private var weights = LongArray(INITIAL_CAPACITY)
    /** 作业下标 → 键序号。 */
    private var keyOf = IntArray(INITIAL_CAPACITY)
    /** 按权重降序（稳定）排好的键序号。 */
    private var order = IntArray(INITIAL_CAPACITY)
    /** 交给第二条线程的键。 */
    private var offloadedKeys = BooleanArray(INITIAL_CAPACITY)
    /** 交给第二条线程的作业下标，升序。 */
    private var offloaded = IntArray(INITIAL_CAPACITY)
    /** 列表版成本参数转数组用的复用缓冲。 */
    private var costsScratch = LongArray(INITIAL_CAPACITY)

    /** 最近一次 [secondHalf] 交给第二条线程的作业数；不拆分时为 0。 */
    var offloadedCount = 0
        private set

    /**
     * @param groups 每个作业的录制对象，按引用相等分组
     * @param costs 每个作业的估计开销（采样图像素数），与 [groups] 一一对应
     * @return true 表示要拆分（结果见 [offloadedCount]/[offloadedIndex]，升序）；false 表示不拆分
     */
    fun secondHalf(groups: List<Any>, costs: List<Long>, processors: Int): Boolean {
        require(groups.size == costs.size)
        val count = groups.size
        if (costsScratch.size < count) costsScratch = LongArray(count)
        for (index in 0 until count) costsScratch[index] = costs[index]
        return secondHalf(groups, costsScratch, processors)
    }

    /** 同上，成本取自 [costs] 的前 `groups.size` 项（调用方可复用数组，不装箱）。结果与列表版本相同。 */
    fun secondHalf(groups: List<Any>, costs: LongArray, processors: Int): Boolean {
        offloadedCount = 0
        // 缓冲是单例复用的：先把上一批的键引用清掉，否则早退路径（处理器不足、单组）
        // 会把上一批的 Picture 一直钉在这里，releaseAll() 的 pictures.clear() 也排不掉。
        for (key in 0 until filledKeys) keys[key] = null
        filledKeys = 0
        val count = groups.size
        require(costs.size >= count)
        if (processors < MIN_PROCESSORS) return false
        if (count > keyOf.size) grow(count)
        // 按引用相等归组：键按首次出现次序编号，权重累加。
        var keyCount = 0
        for (index in 0 until count) {
            val group = groups[index]
            var key = 0
            while (key < keyCount && keys[key] !== group) key++
            if (key == keyCount) {
                keys[keyCount] = group
                weights[keyCount] = 0L
                keyCount++
            }
            keyOf[index] = key
            weights[key] += costs[index]
        }
        // 记下本批实际填了多少键：退出路径据此清引用，起始清理也能清掉上一批更大的残留。
        filledKeys = keyCount
        if (keyCount < 2) {
            for (key in 0 until filledKeys) keys[key] = null
            filledKeys = 0
            return false
        }
        for (key in 0 until keyCount) {
            order[key] = key
            offloadedKeys[key] = false
        }
        // 稳定插入排序：权重降序，权重相等的键保持首次出现次序（等同 sortedByDescending 的稳定排序）。
        for (i in 1 until keyCount) {
            val key = order[i]
            val weight = weights[key]
            var j = i - 1
            while (j >= 0 && weights[order[j]] < weight) {
                order[j + 1] = order[j]
                j--
            }
            order[j + 1] = key
        }
        var first = 0L
        var second = 0L
        // 最重的组先放第一条线程，其余依次放进当前较轻的一边。
        for (position in 0 until keyCount) {
            val key = order[position]
            if (first <= second) first += weights[key]
            else {
                second += weights[key]
                offloadedKeys[key] = true
            }
        }
        // 离载下标按下标升序输出（等同收集完再 sorted()，但不排序、不装箱）。
        var next = 0
        for (index in 0 until count) if (offloadedKeys[keyOf[index]]) offloaded[next++] = index
        offloadedCount = next
        // 缓冲是复用的：不清掉本批的键，releaseAll() 的 pictures.clear() 就排不掉它们，
        // 内存压力或挂起时要多等一次 secondHalf 才被覆盖。必须放在 return 之前。
        for (key in 0 until filledKeys) keys[key] = null
        filledKeys = 0
        return true
    }

    /** 交给第二条线程的第 [position] 个作业下标（升序）。 */
    fun offloadedIndex(position: Int): Int = offloaded[position]

    private fun grow(count: Int) {
        keys = arrayOfNulls(count)
        weights = LongArray(count)
        keyOf = IntArray(count)
        order = IntArray(count)
        offloadedKeys = BooleanArray(count)
        offloaded = IntArray(count)
    }
}
