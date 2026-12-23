// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.motion.expansion

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 手风琴展开进度弹簧的性质测试（纯 JVM）。
 *
 * 验收本体：p 收敛到目标、中途反转时位置与速度连续（无极打断）、
 * 行显影函数的几何边界正确——揭示沿扫过行顶开始显现、羽化带内完成。
 */
class ExpansionMotionPolicyTest {

    @Test fun wholeCardsEmergeInOrderWithoutCompressingTheirHeight() {
        val tops = floatArrayOf(12f, 104f, 280f)
        val heights = floatArrayOf(80f, 164f, 96f)
        for (i in tops.indices) {
            assertTrue(AccordionStackPolicy.cardTop(tops[i], heights[i], 0f, 12f) + heights[i] <= .001f)
            assertEquals(tops[i], AccordionStackPolicy.cardTop(tops[i], heights[i], 400f, 12f), 0f)
        }
        assertEquals(12f, AccordionStackPolicy.cardTop(tops[0], heights[0], 104f, 12f), 0f)
        assertTrue(AccordionStackPolicy.cardTop(tops[1], heights[1], 104f, 12f) < tops[1])
        for (i in tops.indices) {
            var previous = -heights[i]
            for (visible in 0..400) {
                val y = AccordionStackPolicy.cardTop(tops[i], heights[i], visible.toFloat(), 12f)
                assertTrue(y >= previous - .001f && y <= tops[i])
                assertTrue(y + heights[i] <= visible + 12f * 4f / 27f + .001f)
                previous = y
            }
        }
    }

    @Test fun cardLandingHasNoVelocityStepAndReversalUsesTheSameGeometry() {
        val top = 100f
        val height = 80f
        val edge = top + height
        fun position(revealed: Float) = AccordionStackPolicy.cardTop(top, height, revealed, 12f)
        val epsilon = .01f
        assertEquals(1f, (position(edge - 12f + epsilon) - position(edge - 12f - epsilon)) / (2f * epsilon), .002f)
        assertEquals(0f, (position(edge + epsilon) - position(edge - epsilon)) / (2f * epsilon), .002f)
        val positions = (0..200).map { position(it.toFloat()) }
        for (i in 200 downTo 0) assertEquals(positions[i], position(i.toFloat()), 0f)
    }

    @Test fun nestedHeightCommitKeepsTheSameCardTop() {
        for (visible in 0..300) {
            val before = AccordionStackPolicy.cardTop(1000f - 800f, 900f - 700f, visible.toFloat(), 12f)
            val after = AccordionStackPolicy.cardTop(200f, 200f, visible.toFloat(), 12f)
            assertEquals(before, after, 0f)
        }
    }

    @Test fun rearCardsAreSmallerAndMoreTransparentUntilTheyAreExtracted() {
        for (count in listOf(1, 4, 30)) for (step in 0..100) {
            var frontScale = 1f
            var frontAlpha = 1f
            for (index in 0 until count) {
                val scale = AccordionStackPolicy.scale(20f, 100f, 20f + step, index, count)
                val alpha = AccordionStackPolicy.opacity(20f, 100f, 20f + step, index, count)
                assertTrue(scale in .8799f..1f && alpha in .7999f..1f)
                assertTrue(scale <= frontScale && alpha <= frontAlpha)
                frontScale = scale
                frontAlpha = alpha
                if (step == 100) {
                    assertEquals(1f, scale, 0f)
                    assertEquals(1f, alpha, 0f)
                }
            }
        }
        assertEquals(1f, AccordionStackPolicy.scale(0f, 0f, 0f, 0, 1), 0f)
        assertEquals(1f, AccordionStackPolicy.opacity(0f, 0f, 0f, 0, 1), 0f)
    }

    @Test fun deckDepthIsBoundedOrderedAndReturnsToTheOriginalPlane() {
        for (count in listOf(1, 4, 30)) for (index in 0 until count) {
            assertEquals(0f, AccordionStackPolicy.lift(0f, index, count, 6f), 0f)
            assertEquals(0f, AccordionStackPolicy.lift(1f, index, count, 6f), 0f)
            assertEquals(0f, AccordionStackPolicy.lift(1.04f, index, count, 6f), 0f)
            for (step in 0..100) {
                val z = AccordionStackPolicy.lift(step / 100f, index, count, 6f)
                assertTrue(z in 0f..6f)
                if (index > 0) assertTrue(z <= AccordionStackPolicy.lift(step / 100f, index - 1, count, 6f))
            }
        }
    }

    private fun stepUntilRest(spring: ExpansionMotionPolicy.Spring, maxFrames: Int = 600): Int {
        var frames = 0
        while (frames < maxFrames) {
            if (spring.step(1f / 60f)) break
            frames++
        }
        return frames
    }

    @Test
    fun springSettlesOnTarget() {
        val spring = ExpansionMotionPolicy.Spring(p = 0f, v = 0f, target = 1f)
        val frames = stepUntilRest(spring)
        assertTrue("spring should settle well under the safety bound", frames in 5..120)
        assertEquals(1f, spring.p, 1e-4f)
        assertEquals(0f, spring.v, 1e-4f)
    }

    @Test
    fun springOvershootStaysSmall() {
        // ζ=0.94 允许轻微过冲（空间弹簧质感），但不应超过 ~8%
        val spring = ExpansionMotionPolicy.Spring(p = 0f, v = 0f, target = 1f)
        var peak = 0f
        repeat(600) {
            spring.step(1f / 60f)
            peak = maxOf(peak, spring.p)
        }
        assertTrue("overshoot must stay subtle", peak < 1.08f)
    }

    @Test
    fun reversalContinuesFromCurrentPositionAndVelocity() {
        val spring = ExpansionMotionPolicy.Spring(p = 0f, v = 0f, target = 1f)
        repeat(12) { spring.step(1f / 60f) }
        val midP = spring.p
        val midV = spring.v
        assertTrue("mid-flight p should be partway", midP in 0.05f..0.9f)
        assertTrue("mid-flight should carry upward velocity", midV > 0f)

        spring.target = 0f
        val frames = stepUntilRest(spring)
        assertEquals(0f, spring.p, 1e-4f)
        // 反转后必须先继续上行一段才被拉回（速度连续），而不是瞬间掉头：
        // 积分器本身保证这一点——这里验证反转后确实收敛且没有卡在中间态。
        assertTrue("reversal should settle promptly", frames < 180)
    }

    @Test
    fun collapsedStateIsExactZero() {
        val spring = ExpansionMotionPolicy.Spring(p = 0.8f, v = 0f, target = 0f)
        stepUntilRest(spring)
        assertEquals(0f, spring.p, 0f)
    }

    @Test
    fun dtIsClampedAgainstFrameStall() {
        val spring = ExpansionMotionPolicy.Spring(p = 0f, v = 0f, target = 1f)
        spring.step(10f) // 模拟 10 秒卡顿：应被钳到 MAX_STEP_SECONDS 的一步，而不是爆发
        // 50ms 步长下 v=15、p=0.75 是有界的正常弹簧步；不钳制会得到天文数字。
        assertTrue("p must stay within the target gap", spring.p in 0f..1f)
        assertTrue("v must stay bounded", abs(spring.v) <= 16f)
    }

    @Test
    fun rowRevealFollowsTheClipEdge() {
        val feather = 66f
        assertEquals(0f, ExpansionMotionPolicy.rowReveal(clipY = 100f, drawnTop = 200f, featherPx = feather), 1e-4f)
        assertEquals(0f, ExpansionMotionPolicy.rowReveal(clipY = 200f, drawnTop = 200f, featherPx = feather), 1e-4f)
        assertEquals(0.5f, ExpansionMotionPolicy.rowReveal(clipY = 233f, drawnTop = 200f, featherPx = feather), 1e-3f)
        assertEquals(1f, ExpansionMotionPolicy.rowReveal(clipY = 266f, drawnTop = 200f, featherPx = feather), 1e-4f)
        assertEquals(1f, ExpansionMotionPolicy.rowReveal(clipY = 999f, drawnTop = 200f, featherPx = feather), 1e-4f)
        // 退化输入：feather<=0 时退化为硬切换
        assertEquals(1f, ExpansionMotionPolicy.rowReveal(clipY = 200f, drawnTop = 200f, featherPx = 0f), 1e-4f)
        assertEquals(0f, ExpansionMotionPolicy.rowReveal(clipY = 199f, drawnTop = 200f, featherPx = 0f), 1e-4f)
    }

    @Test
    fun foldedRowsStackAtHeaderAndNeverCross() {
        // p=0 时各行折成等差牌堆；p=1 归位；任意中间态行序严格单调（永不互穿）。
        val tops = floatArrayOf(0f, 210f, 395f, 560f, 760f)
        val peek = 54f
        for (i in tops.indices) {
            assertEquals(
                i * peek,
                ExpansionMotionPolicy.rowFoldedTop(i, tops[i], 0f, peek),
                1e-3f
            )
            assertEquals(
                tops[i],
                ExpansionMotionPolicy.rowFoldedTop(i, tops[i], 1f, peek),
                1e-3f
            )
        }
        var p = 0.13f
        while (p < 1f) {
            var prev = -1f
            for (i in tops.indices) {
                val t = ExpansionMotionPolicy.rowFoldedTop(i, tops[i], p, peek)
                assertTrue("row $i must stay below row ${i - 1} at p=$p", t > prev)
                prev = t
            }
            p += 0.13f
        }
    }

    @Test
    fun contentAlphaFinishesBeforeTheMotionDoes() {
        assertEquals(0f, ExpansionMotionPolicy.contentAlpha(0f), 1e-4f)
        assertEquals(1f, ExpansionMotionPolicy.contentAlpha(0.55f), 1e-4f)
        assertEquals(1f, ExpansionMotionPolicy.contentAlpha(1f), 1e-4f)
    }

    /**
     * 静止阈值必须按真实像素行程换算：归一化阈值乘上长行程就是可见的一次性位移。
     * 真机实测——视角跟随让 p 同时驱动 1700px 滚动，0.003×1700≈5px 在最后一帧走完，
     * 而此前每帧只走 1px。
     */
    @Test
    fun restThresholdsShrinkOnLongTravelAndStayPutOnShortOnes() {
        val (shortP, shortV) = ExpansionMotionPolicy.restThresholds(200f)
        assertEquals("短行程换算值高于原常量，必须钳回原值（行为逐字不变）",
            ExpansionMotionPolicy.REST_P, shortP, 1e-6f)
        assertEquals(ExpansionMotionPolicy.REST_V, shortV, 1e-6f)

        val (longP, longV) = ExpansionMotionPolicy.restThresholds(1700f)
        assertTrue("长行程必须收紧位置阈值", longP < ExpansionMotionPolicy.REST_P)
        assertTrue("收尾残差不得超过 1px", longP * 1700f <= ExpansionMotionPolicy.REST_TOLERANCE_PX + 1e-3f)
        assertTrue("长行程必须收紧速度阈值", longV < ExpansionMotionPolicy.REST_V)

        val (floorP, floorV) = ExpansionMotionPolicy.restThresholds(1_000_000f)
        assertEquals("阈值有下界，超长行程不能拖成无限爬行",
            ExpansionMotionPolicy.MIN_REST_P, floorP, 1e-9f)
        assertEquals(ExpansionMotionPolicy.MIN_REST_V, floorV, 1e-9f)

        val (zeroP, zeroV) = ExpansionMotionPolicy.restThresholds(0f)
        assertEquals(ExpansionMotionPolicy.REST_P, zeroP, 1e-6f)
        assertEquals(ExpansionMotionPolicy.REST_V, zeroV, 1e-6f)
    }

    /** 内容越长整段越慢，但短分节逐字不变，最长的内容也不会拖到另一个量级。 */
    @Test
    fun longerContentSettlesLaterButStaysBounded() {
        val short = ExpansionMotionPolicy.Spring(p = 0f, target = 1f)
        val shortAdopted = ExpansionMotionPolicy.Spring(p = 0f, target = 1f).apply { adoptTravel(200f, 1f) }
        val medium = ExpansionMotionPolicy.Spring(p = 0f, target = 1f).apply { adoptTravel(1700f, 2.75f) }
        val tall = ExpansionMotionPolicy.Spring(p = 0f, target = 1f).apply { adoptTravel(6000f, 2.75f) }
        val shortFrames = stepUntilRest(short)
        assertEquals("短分节接管行程后刚度与节奏不变", ExpansionMotionPolicy.STIFFNESS, shortAdopted.stiffness, 0f)
        assertEquals("旧式单参调用不带密度：刚度保持原值",
            ExpansionMotionPolicy.STIFFNESS, ExpansionMotionPolicy.Spring().apply { adoptTravel(6000f) }.stiffness, 0f)
        assertEquals(shortFrames, stepUntilRest(shortAdopted))
        val mediumFrames = stepUntilRest(medium)
        val tallFrames = stepUntilRest(tall)
        assertTrue("更长内容必须更慢：$shortFrames/$mediumFrames/$tallFrames", mediumFrames > shortFrames && tallFrames > mediumFrames)
        assertTrue("最长的内容也必须在约一秒内收敛：$tallFrames", tallFrames <= 72)
    }

    @Test
    fun durationGrowsSublinearlyWithContentLengthAndStaysCapped() {
        assertEquals(1f, ExpansionMotionPolicy.durationScale(0f), 0f)
        assertEquals(1f, ExpansionMotionPolicy.durationScale(ExpansionMotionPolicy.REFERENCE_TRAVEL_DP), 0f)
        assertEquals(1f, ExpansionMotionPolicy.durationScale(Float.NaN), 0f)
        assertEquals(ExpansionMotionPolicy.STIFFNESS, ExpansionMotionPolicy.stiffnessFor(100f), 0f)
        var previous = 1f
        for (dp in listOf(600f, 1000f, 2000f, 4000f, 10_000f, 100_000f)) {
            val scale = ExpansionMotionPolicy.durationScale(dp)
            assertTrue("时长倍率必须单调且有上限：$dp -> $scale", scale >= previous && scale <= ExpansionMotionPolicy.MAX_DURATION_SCALE)
            assertEquals(ExpansionMotionPolicy.STIFFNESS / (scale * scale), ExpansionMotionPolicy.stiffnessFor(dp), 1e-3f)
            previous = scale
        }
        assertEquals(ExpansionMotionPolicy.MAX_DURATION_SCALE, ExpansionMotionPolicy.durationScale(100_000f), 0f)
        assertTrue("长度翻四倍，时长不到翻倍",
            ExpansionMotionPolicy.durationScale(1920f) < 2f * ExpansionMotionPolicy.durationScale(480f))
    }

    /** 放慢只改刚度：阻尼比不变，所以过冲与形状和短分节一致；长度按 dp 判读。 */
    @Test
    fun aLongSectionKeepsItsShapeAndReadsLengthInDp() {
        val tall = ExpansionMotionPolicy.Spring(p = 0f, target = 1f).apply { adoptTravel(6000f, 3f) }
        val samePixelsLowDensity = ExpansionMotionPolicy.Spring(p = 0f, target = 1f).apply { adoptTravel(6000f, 1f) }
        assertTrue("同样像素在低密度屏上更长、必须更慢", tall.stiffness > samePixelsLowDensity.stiffness)
        var peak = 0f
        while (!tall.step(1f / 60f)) peak = maxOf(peak, tall.p)
        assertTrue("放慢后过冲仍然克制：$peak", peak < 1.08f)
        assertEquals(1f, tall.p, 0f)
    }

    /**
     * 设备教训（1.5.0 发布前，API 31 模拟器约 20fps）：dt 被钳到 0.05s 时半隐式欧拉发散，
     * 手风琴越摆越大、持续出帧，约 35 分钟后溢出为 NaN 并在 roundToInt 处崩溃。长帧拆成子步后必须收敛。
     */
    @Test
    fun longFramesStillConvergeWithoutOverflow() {
        for (dt in floatArrayOf(0.05f, 0.03f, 0.1f)) {
            val spring = ExpansionMotionPolicy.Spring(p = 0f, target = 1f)
            var frames = 0
            while (!spring.step(if (frames == 0) 0f else dt) && frames < 2000) {
                assertTrue("dt=$dt diverged at frame $frames: p=${spring.p}", spring.p.isFinite() && abs(spring.p) < 2f)
                frames++
            }
            assertTrue("dt=$dt never settled", frames < 2000)
            assertEquals(1f, spring.p, 0f)
        }
        // 放软后的长内容弹簧在同样卡顿下也必须收敛。
        val tall = ExpansionMotionPolicy.Spring(p = 0f, target = 1f).apply { adoptTravel(8000f, 2.75f) }
        var frames = 0
        while (!tall.step(if (frames == 0) 0f else 0.05f) && frames < 4000) {
            assertTrue("tall diverged at frame $frames: p=${tall.p}", tall.p.isFinite() && abs(tall.p) < 2f)
            frames++
        }
        assertTrue("tall never settled", frames < 4000)
        assertEquals(1f, tall.p, 0f)
    }

    /** dt ≤ 1/60 时恰好一步：与修正前的单步积分逐位一致，正常帧率下的观感不变。 */
    @Test
    fun normalFramesKeepTheSingleStepIntegration() {
        val damping = 2f * ExpansionMotionPolicy.DAMPING_RATIO * kotlin.math.sqrt(ExpansionMotionPolicy.STIFFNESS)
        for (dt in floatArrayOf(1f / 60f, 1f / 90f, 1f / 120f)) {
            val spring = ExpansionMotionPolicy.Spring(p = 0f, target = 1f)
            var p = 0f
            var v = 0f
            repeat(20) {
                v += (-ExpansionMotionPolicy.STIFFNESS * (p - 1f) - damping * v) * dt
                p += v * dt
                spring.step(dt)
                if (spring.p == 1f && spring.v == 0f) return@repeat
                assertEquals("dt=$dt", p, spring.p, 0f)
                assertEquals("dt=$dt", v, spring.v, 0f)
            }
        }
    }
}
