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
import com.lumen.coacervation.engine.contract.normalizedWhitespace
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 悬浮栏不再只认"顶栏一条 + 底栏一条"（适配标准 §15.6）：
 * 不贴滚动边缘的悬浮表面（侧边栏、悬浮按钮）可以登记；同一条边的多条栏按并集溶解。
 */
class ChromeEdgeContractTest {
    private val chrome = SourceContract.read("glow/GlowFloatingChrome.kt")

    @Test fun surfacesMayHaveNoScrollEdge() {
        val normalized = chrome.normalizedWhitespace()
        assertTrue(normalized.contains("val edge: GlowScrollEdge?,"))
        assertTrue(normalized.contains("fun attach(host: View, edge: GlowScrollEdge?,"))
    }

    @Test fun barsSharingAnEdgeDissolveAsOneUnion() {
        val geometry = chrome.after("private fun updateGeometry(): Boolean").before("private fun updateCoverage()")
        // 溶解层按下标遍历（全局布局/滚动每次都会走到这里，不分配 Map 迭代器）；两条边按枚举次序排成平行数组。
        assertTrue(geometry.contains("for (i in edgeViews.indices) {"))
        assertTrue(geometry.contains("val edge = edgeKinds[i]"))
        assertTrue(geometry.contains("val view = edgeViews[i]"))
        assertTrue(geometry.contains("minOf(top, surface.region.top)"))
        assertTrue(geometry.contains("maxOf(bottom, surface.region.bottom)"))
        // 逐条栏直接写溶解层会让最后一条覆盖前面的。
        assertFalse(geometry.contains("edgeViews[surface.edge]?.setCapsule"))
        assertFalse("不得回到 Map 迭代", geometry.contains("in edgeViews)"))
    }
}
