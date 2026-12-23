// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.material

/**
 * 透镜采集的录制分组：采样区两两重叠的表面收进同一组，一组只遍历一次视图树。
 *
 * 分组是"重叠"关系的连通分量（A 叠 B、B 叠 C ⇒ 三者一组）。表面数只有个位数，用并查集即可。
 * 不引用 Android 类型，JVM 可测；实例状态只有下面那组可复用缓冲，不跨批保留任何语义。
 *
 * 输出顺序稳定：组按最小成员下标排序，组内升序——同一批表面每帧得到同一套分组，
 * 录制池里的第 k 个 Picture 总是给同一组用。
 *
 * **零分配**：采集批次每帧都调一次，缓冲全部复用（[group] 只重写它们，不新建数组/集合）。
 * 结果以"组数 + CSR 起始下标 + 成员下标"的形式留在缓冲里，调用方用 [groupSize]/[member] 按下标读；
 * 结果在下一次 [group] 调用前有效——采集批次单线程、不交叠，同一份结果只在本批里消费。
 */
internal object LensCaptureGrouping {
    private const val INITIAL_CAPACITY = 8

    /** 并查集父指针；[group] 每批按 `count` 重新初始化。 */
    private var parent = IntArray(INITIAL_CAPACITY)
    /** 根下标 → 组号（-1 表示这个根还没开组）。 */
    private var rootGroup = IntArray(INITIAL_CAPACITY)
    /** 成员下标 → 组号。 */
    private var groupOf = IntArray(INITIAL_CAPACITY)
    /** 先当组大小计数，再当填充游标。 */
    private var cursor = IntArray(INITIAL_CAPACITY)
    /** 组在 [members] 里的起始下标（CSR）：第 g 组占 `[starts[g], starts[g + 1])`。 */
    private var starts = IntArray(INITIAL_CAPACITY + 1)
    /** 各组成员下标，按组连续存放，组内升序。 */
    private var members = IntArray(INITIAL_CAPACITY)

    /** 最近一次 [group] 的组数；`count <= 0` 时为 0。 */
    var groupCount = 0
        private set

    /**
     * @param count 本批表面数
     * @param overlaps `overlaps(a, b)`：第 a、b 个表面的采样区是否相交
     * @return 组数（同时写进 [groupCount]）；组按最小成员下标排序，组内升序
     */
    fun group(count: Int, overlaps: (Int, Int) -> Boolean): Int {
        groupCount = 0
        if (count <= 0) return 0
        if (count > parent.size) grow(count)
        for (index in 0 until count) {
            parent[index] = index
            rootGroup[index] = -1
        }
        for (a in 0 until count) {
            for (b in a + 1 until count) {
                if (!overlaps(a, b)) continue
                val rootA = find(a)
                val rootB = find(b)
                if (rootA != rootB) parent[maxOf(rootA, rootB)] = minOf(rootA, rootB)
            }
        }
        // 合并时永远把较大的根挂到较小的根下，所以根就是组内最小下标：按下标升序扫一遍，
        // 根第一次出现即开新组，组号顺序就是"按最小成员下标排序"。
        var groups = 0
        for (index in 0 until count) {
            val root = find(index)
            var group = rootGroup[root]
            if (group < 0) {
                group = groups++
                rootGroup[root] = group
                cursor[group] = 0
            }
            groupOf[index] = group
            cursor[group]++
        }
        starts[0] = 0
        for (group in 0 until groups) starts[group + 1] = starts[group] + cursor[group]
        for (group in 0 until groups) cursor[group] = starts[group]
        for (index in 0 until count) members[cursor[groupOf[index]]++] = index
        groupCount = groups
        return groups
    }

    /** 第 [group] 组的成员数。 */
    fun groupSize(group: Int): Int = starts[group + 1] - starts[group]

    /** 第 [group] 组的第 [position] 个成员（组内升序）。 */
    fun member(group: Int, position: Int): Int = members[starts[group] + position]

    private fun find(index: Int): Int {
        var root = index
        while (parent[root] != root) root = parent[root]
        var node = index
        while (parent[node] != root) {
            val next = parent[node]
            parent[node] = root
            node = next
        }
        return root
    }

    private fun grow(count: Int) {
        parent = IntArray(count)
        rootGroup = IntArray(count)
        groupOf = IntArray(count)
        cursor = IntArray(count)
        starts = IntArray(count + 1)
        members = IntArray(count)
    }
}
