// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine

import com.lumen.coacervation.engine.contract.SourceContract
import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.before
import com.lumen.coacervation.engine.material.LensBatchSplit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LensBatchSplitTest {
    private val top = Any()
    private val bottom = Any()

    /** 结果留在可复用缓冲里：读成普通列表再断言，断言强度与旧的 `List<Int>?` 版本一致。 */
    private fun offloaded(groups: List<Any>, costs: List<Long>, processors: Int): List<Int>? {
        if (!LensBatchSplit.secondHalf(groups, costs, processors)) return null
        return List(LensBatchSplit.offloadedCount) { LensBatchSplit.offloadedIndex(it) }
    }

    /** 顶栏胶囊与三个圆按钮共用一份录制，底栏单独一份：底栏整组交给第二条线程，组内不拆。 */
    @Test fun sharedRecordingsStayTogetherAndTheLighterGroupIsOffloaded() {
        val groups = listOf(top, top, top, top, bottom)
        val costs = listOf(18_104L, 7_056L, 7_056L, 7_056L, 18_104L)
        assertEquals(listOf(4), offloaded(groups, costs, processors = 8))
    }

    @Test fun singleGroupsAndSmallMachinesStaySerial() {
        assertNull(offloaded(listOf(top, top), listOf(1L, 1L), processors = 8))
        assertNull(offloaded(listOf(top, bottom), listOf(1L, 1L), processors = 3))
        assertNull(offloaded(emptyList(), emptyList(), processors = 8))
    }

    @Test fun everyJobRunsExactlyOnceAndGroupsAreNeverSplit() {
        val pictures = List(6) { Any() }
        val groups = listOf(0, 1, 1, 2, 3, 3, 3, 4, 5).map(pictures::get)
        val costs = listOf(5L, 9L, 1L, 7L, 2L, 2L, 2L, 8L, 3L)
        val second = offloaded(groups, costs, processors = 4)!!
        assertTrue(second.isNotEmpty() && second.size < groups.size)
        assertEquals(second.sorted(), second)
        for (picture in pictures) {
            val indices = groups.indices.filter { groups[it] === picture }
            assertTrue(indices.all { it in second } || indices.none { it in second })
        }
    }

    /** 两半都完成才发布一次；第二条线程随采样器关闭，且名字以 Lumen- 开头（ENGINEERING_RULES §4、§9）。 */
    @Test fun theBatchPublishesOnceAfterBothHalvesAndTheSecondWorkerIsClosed() {
        val sampler = SourceContract.read("material/LiveBackdropSampler.kt")
        val dispatch = sampler.after("val split = LensBatchSplit.secondHalf(").before("repeat(jobs.size)")
        assertTrue(dispatch.contains("if (remaining.decrementAndGet() == 0) mainHandler.post { onBatchDone(token, jobs, !failed.get()) }"))
        assertTrue(dispatch.contains("if (!offloaded) remaining.set(1)"))
        // 主线程只提交一次：第二半由第一条透镜线程转交；线程对象仍在主线程取得，close() 才看得到启动标志。
        assertEquals(1, Regex("""\bworker\.execute\b""").findAll(dispatch.after("} else {")).count())
        assertTrue(dispatch.contains("val secondExecutor = secondWorker"))
        assertTrue(dispatch.after("worker.execute {").contains("secondExecutor.execute { half(secondJobs) }"))
        // 进程级共享有界 2 线程池：开启核心超时与 AbortPolicy，命名以 Lumen-LiveLens 开头；单采样器 close() 不关闭共享池。
        assertTrue(sampler.contains("const val SHARED_POOL_THREADS = 2"))
        assertTrue(sampler.contains("LinkedBlockingQueue(SHARED_POOL_QUEUE_CAPACITY)"))
        assertTrue(sampler.contains("allowCoreThreadTimeOut(true)"))
        assertTrue(sampler.contains("ThreadPoolExecutor.AbortPolicy()"))
        assertTrue(sampler.contains("\"Lumen-LiveLens\""))
        assertTrue(sampler.contains("\"Lumen-LiveLens-\$id\""))
        assertTrue(sampler.contains("private val worker: ExecutorService get() = sharedPool"))
        assertTrue(sampler.contains("private val secondWorker: ExecutorService get() = sharedPool"))
        val closeBody = sampler.after("    fun close() {")
        assertTrue(closeBody.contains("releaseAll()"))
        assertFalse(closeBody.contains("shutdownNow()"))
        // 核数只查一次，不得回到每批调用 availableProcessors。
        assertTrue(dispatch.contains("LensBatchSplit.deviceProcessors"))
        assertFalse(sampler.contains("availableProcessors"))
        assertEquals(Runtime.getRuntime().availableProcessors(), LensBatchSplit.deviceProcessors)
        // 两半按下标从同一份 jobs 里取，不再为每批分配列表/装箱下标。
        assertTrue(dispatch.contains("val secondJobs = secondJobsScratch.apply { clear() }"))
        assertTrue(dispatch.contains("LensBatchSplit.offloadedIndex(next)"))
        assertFalse(dispatch.contains("filterIndexed"))
        assertFalse(dispatch.contains("second.map("))
    }

    /** 数组版本与列表版本对同一输入给出同一结果；数组可以比作业数长（调用方复用）。 */
    @Test fun arrayCostsMatchTheListVersion() {
        val a = Any(); val b = Any(); val c = Any()
        val cases = listOf(
            listOf<Any>(a, b) to listOf(10L, 20L),
            listOf<Any>(a, a, b, c) to listOf(5L, 7L, 30L, 2L),
            listOf<Any>(a, b, c, b, a) to listOf(1L, 9L, 4L, 4L, 8L),
            listOf<Any>(a, a) to listOf(3L, 3L))
        for ((groups, costs) in cases) for (processors in intArrayOf(2, 4, 8)) {
            val padded = LongArray(costs.size + 3) { if (it < costs.size) costs[it] else 999L }
            org.junit.Assert.assertEquals(offloaded(groups, costs, processors),
                if (LensBatchSplit.secondHalf(groups, padded, processors))
                    List(LensBatchSplit.offloadedCount) { LensBatchSplit.offloadedIndex(it) } else null)
        }
    }

    /** 复用缓冲不得带上一批的残留：同一输入连算两批、换一批更大的再算回来，结果都与首次逐位相同。 */
    @Test fun reusedBuffersNeverLeakStateBetweenBatches() {
        val groups = listOf(top, top, top, top, bottom)
        val costs = listOf(18_104L, 7_056L, 7_056L, 7_056L, 18_104L)
        val expected = offloaded(groups, costs, processors = 8)
        assertEquals(expected, offloaded(groups, costs, processors = 8))
        // 先跑一批更大的（触发缓冲扩容），再回到小批次。
        val big = List(12) { Any() }
        val bigGroups = listOf(0, 0, 1, 2, 3, 3, 4, 5, 6, 7, 7, 7).map(big::get)
        val bigCosts = List(12) { (it + 1) * 1_000L }
        assertTrue(offloaded(bigGroups, bigCosts, processors = 8)!!.isNotEmpty())
        assertEquals(expected, offloaded(groups, costs, processors = 8))
    }
}
