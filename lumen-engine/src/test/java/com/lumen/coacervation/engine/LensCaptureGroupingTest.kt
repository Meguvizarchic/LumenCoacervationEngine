// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine

import com.lumen.coacervation.engine.material.LensCaptureGrouping
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.lumen.coacervation.engine.contract.SourceContract
import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.assertOrdered
import com.lumen.coacervation.engine.contract.before

/**
 * 柔光透镜采集的录制分组（2026-09-23）：顶栏胶囊与它上面的三个圆按钮采样区重叠，原来是
 * 4 次完整的视图树遍历，合并后一次；底栏单独一组，走与合并前逐字节相同的路径。
 */
class LensCaptureGroupingTest {

    /** 结果留在可复用缓冲里：读成普通列表再断言，断言强度与旧的 `List<IntArray>` 版本一致。 */
    private fun groups(count: Int, pairs: Set<Pair<Int, Int>>): List<List<Int>> {
        val groupCount = LensCaptureGrouping.group(count) { a, b -> (a to b) in pairs || (b to a) in pairs }
        return List(groupCount) { group ->
            List(LensCaptureGrouping.groupSize(group)) { position -> LensCaptureGrouping.member(group, position) }
        }
    }

    @Test fun overlappingSurfacesShareOneRecordingAndDisjointOnesStayAlone() {
        // 0 = 顶栏，1..3 = 圆按钮（都叠在顶栏上），4 = 底栏。
        val result = groups(5, setOf(0 to 1, 0 to 2, 0 to 3))
        assertEquals(listOf(listOf(0, 1, 2, 3), listOf(4)), result)
    }

    @Test fun overlapIsTransitive() {
        // A 叠 B、B 叠 C，A 与 C 不直接相交：仍是一组，否则 C 的录制区会漏掉与 B 共享的内容。
        assertEquals(listOf(listOf(0, 1, 2)), groups(3, setOf(0 to 1, 1 to 2)))
    }

    @Test fun orderIsStableSoPooledPicturesKeepTheirGroup() {
        val first = groups(4, setOf(2 to 3))
        val second = groups(4, setOf(3 to 2))
        assertEquals(first, second)
        assertEquals(listOf(listOf(0), listOf(1), listOf(2, 3)), first)
    }

    @Test fun degenerateInputs() {
        assertEquals(emptyList<List<Int>>(), groups(0, emptySet()))
        assertEquals(listOf(listOf(0)), groups(1, emptySet()))
    }

    /** 缓冲复用不得带上一批的残留：同一输入连算两批、换一批更大的再算回来，结果都与首次逐位相同。 */
    @Test fun reusedBuffersNeverLeakStateBetweenBatches() {
        val expected = groups(5, setOf(0 to 1, 0 to 2, 0 to 3))
        assertEquals(expected, groups(5, setOf(0 to 1, 0 to 2, 0 to 3)))
        // 先跑一批更大的（触发缓冲扩容），再回到小批次。
        assertEquals(listOf(listOf(0, 1), listOf(2, 3), listOf(4, 5), listOf(6, 7), listOf(8, 9)),
            groups(10, setOf(0 to 1, 2 to 3, 4 to 5, 6 to 7, 8 to 9)))
        assertEquals(expected, groups(5, setOf(0 to 1, 0 to 2, 0 to 3)))
    }

    private fun source(relative: String): String {
        val path = "src/main/java/com/lumen/coacervation/engine/$relative"
        return SourceContract.read(path)
    }

    /**
     * 录制期间的祖先备忘只能包住"视图树静止"的区间：本次 pre-draw 的采集。放到别处（比如跨帧
     * 或包住动画回调）会把移动前的矩阵带进移动后的绘制。
     */
    @Test fun ancestorMemoIsScopedToOneCaptureBatchOnASharedMatrixTool() {
        val sampler = source("material/LiveBackdropSampler.kt")
        assertTrue("采集批次必须包在祖先备忘里",
            sampler.contains("samplingMatrices.withAncestorMemo { collectJobs(content, now) }"))
        assertTrue("采样器必须用渲染器的矩阵工具，录制里的静态磨砂映射才吃得到备忘",
            !sampler.contains("private val samplingMatrices = ViewSamplingMatrix()"))
        val renderer = source("material/FrostedMaterialRenderer.kt")
        assertTrue(renderer.contains("LiveBackdropSampler(density, samplingMatrices, byteBudget = ModernMaterialPolicy.LIVE_SAMPLE_BYTES)"))
        val matrices = source("geometry/ViewSamplingMatrix.kt")
        val scope = matrices.after("fun <T> withAncestorMemo(").before("fun localToScreen(")
        assertTrue("作用域结束必须清空备忘，不跨帧保留任何 View",
            scope.contains("finally") && scope.contains("memo.clear()") && scope.contains("memoActive = false"))
        val grouped = sampler.after("private fun capture(").before("private fun job(")
        assertTrue("单成员组必须保持带完整变换录制（与合并前逐字节相同）",
            grouped.contains("if (memberCount == 1)") && grouped.contains("recording.concat(entry.sourceToTarget)"))
        grouped.assertOrdered(
            "entry.replay.setScale(",
            "entry.replay.preConcat(entry.sourceToTarget)",
            "多成员组的回放变换必须与单成员录制同一次序"
        )
        grouped.assertOrdered(
            "entry.replay.preConcat(entry.sourceToTarget)",
            "entry.replay.preTranslate(originX.toFloat(), originY.toFloat())",
            "多成员组的回放变换最后平移回组原点"
        )
        // 分组结果留在复用缓冲里：按下标读，且重叠判定不得每批新分配闭包。
        assertTrue("分组结果必须按下标读，不每批分配 List<IntArray>",
            grouped.contains("LensCaptureGrouping.groupSize(index)") && grouped.contains("LensCaptureGrouping.member(index, position)"))
        assertFalse("分组不得回到每批 withIndex/map", grouped.contains("withIndex()"))
        assertTrue("重叠判定必须复用同一个闭包", sampler.contains("LensCaptureGrouping.group(plans.size, planOverlaps)"))
        assertTrue(sampler.contains("private val planOverlaps = { a: Int, b: Int ->"))
    }

    /**
     * 采样器不能被自己失效的宿主反复唤醒（2026-09-24：柔光皮肤静止时持续 ~62fps 重绘，
     * 调用栈全部是 onBatchDone → 位于内容层内部的宿主 invalidate → 内容层变脏 → 下一帧再采样）。
     */
    @Test fun samplerIgnoresDirtinessItCausedItself() {
        val sampler = SourceContract.read("material/LiveBackdropSampler.kt")
        val done = sampler.after("private fun onBatchDone(").before("private fun isInside(")
        assertTrue(done.contains("if (!dirty && isInside(job.view, source)) ignoreSelfInflictedDirty = true"))
        val preDraw = sampler.after("private fun onPreDraw()").before("private fun collectJobs(")
        assertTrue(preDraw.contains("val contentChanged = dirty || !selfInflicted && content.isDirty"))
        // 每帧 pre-draw 都要走一遍全部条目：按下标遍历冻结的快照，不许再取 HashMap 的迭代器。
        assertTrue(preDraw.contains("for (index in 0 until count) entries.orderEntry(index).cadence.invalidate()"))
        assertTrue(preDraw.contains("if (entries.orderEntry(index).cadence.pending) { pending = true; break }"))
        assertTrue(preDraw.contains("if (!pending) return"))
        assertFalse("pre-draw 不得再从 HashMap.values 取迭代器", preDraw.contains("entries.values"))
    }
}
