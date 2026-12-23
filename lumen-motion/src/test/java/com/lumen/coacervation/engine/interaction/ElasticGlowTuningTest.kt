// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.interaction

import com.lumen.coacervation.engine.contract.MotionSource
import com.lumen.coacervation.engine.motion.LumenSpringSpec
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ElasticGlowTuningTest {
    @Test fun unitMultipliersReturnTheOriginalValuesBitForBit() {
        for (alpha in 0..255) assertEquals(alpha, ElasticGlowTuning.baseAlpha(alpha, 1f))
        for (radius in listOf(0f, 33.6f, 252f, 1e6f)) assertEquals(radius, ElasticGlowTuning.radius(radius, 1f), 0f)
    }

    @Test fun intensityScalesTheBaseAlphaWithinAByte() {
        assertEquals(0, ElasticGlowTuning.baseAlpha(32, 0f))
        assertEquals(16, ElasticGlowTuning.baseAlpha(32, .5f))
        assertEquals(128, ElasticGlowTuning.baseAlpha(32, 4f))
        assertEquals(255, ElasticGlowTuning.baseAlpha(200, 4f))
        assertEquals(84, ElasticGlowTuning.baseAlpha(56, 1.5f))
    }

    @Test fun unitDeformationReturnsTheOriginalValuesBitForBit() {
        for (limit in listOf(0f, 4.2f, 47.25f)) assertEquals(limit, ElasticDeformationTuning.travelLimit(limit, 1f), 0f)
        for (scale in listOf(.984f, 1f, 1.035f, 1.0123f)) assertEquals(scale, ElasticDeformationTuning.scale(scale, 1f), 0f)
        // 与改造前 `((1 - ratio) / PRESS_DEPTH).coerceIn(0, 1)` 逐位一致。
        for (ratio in listOf(1f, .999f, .992f, .984f, .9f, 1.02f)) {
            assertEquals(((1f - ratio) / ElasticMotionPolicy.PRESS_DEPTH).coerceIn(0f, 1f),
                ElasticDeformationTuning.pressFromScale(ratio, 1f), 0f)
        }
    }

    @Test fun deformationScalesTravelAndTheOffsetFromUnitScale() {
        assertEquals(36f, ElasticDeformationTuning.travelLimit(18f, 2f), 0f)
        assertEquals(0f, ElasticDeformationTuning.travelLimit(18f, 0f), 0f)
        assertEquals(1.07f, ElasticDeformationTuning.scale(1.035f, 2f), 1e-6f)
        assertEquals(.992f, ElasticDeformationTuning.scale(.984f, .5f), 1e-6f)
        for (scale in listOf(.984f, 1.035f)) assertEquals(1f, ElasticDeformationTuning.scale(scale, 0f), 0f)
        // 零行程时既有策略输出零位移，形变关闭后也不会有速度与回弹。
        val out = ElasticVector(1f, 1f)
        ElasticMotionPolicy.drag(40f, 30f, 8f, 0f, out)
        assertEquals(0f, out.x, 0f)
        assertEquals(0f, out.y, 0f)
        assertEquals(0f, ElasticMotionPolicy.releaseVelocity(0f, 5f, 16L, 0f), 0f)
    }

    @Test fun regrabbingMidBounceKeepsTheRenderedScaleContinuous() {
        for (deformation in listOf(.25f, .5f, 1f, 1.5f, 2f)) {
            for (press in listOf(0f, .3f, .7f, 1f)) {
                val rendered = ElasticDeformationTuning.scale(1f - ElasticMotionPolicy.PRESS_DEPTH * press, deformation)
                assertEquals(press, ElasticDeformationTuning.pressFromScale(rendered, deformation), 1e-4f)
            }
        }
        assertEquals(0f, ElasticDeformationTuning.pressFromScale(.984f, 0f), 0f)
        assertEquals(0f, ElasticDeformationTuning.pressFromScale(Float.NaN, 1f), 0f)
    }

    @Test fun recoilResidualsKeepAnisotropicScaleThroughTheFirstPressFrameAndRelease() {
        for (deformation in listOf(0f, .25f, 1f, 2f)) {
            for ((sx, sy) in listOf(.88f to .95f, .95f to .88f)) {
                for (spec in listOf(LumenSpringSpec.DEFAULT, LumenSpringSpec(80f, .45f))) {
                    val leases = ElasticTransformLeases<Any, Any>()
                    val view = Any()
                    val recoilOwner = Any()
                    val touchOwner = Any()
                    val baseline = ElasticTransform(2f, -3f, 1f, 1f)
                    val recoil = leases.acquire(view, recoilOwner, baseline)
                    val observed = ElasticTransform(7f, -8f, sx, sy)
                    recoil.record(observed.translationX, observed.translationY, sx, sy)
                    val owned = leases.acquire(view, touchOwner, observed)
                    assertEquals(baseline, owned.original)
                    assertFalse(leases.release(view, recoil))
                    assertEquals(sx, owned.writtenScaleX, 0f)
                    assertEquals(sy, owned.writtenScaleY, 0f)
                    val press = ElasticSpringAxis()
                    val x = ElasticSpringAxis(observed.translationX - owned.original.translationX)
                    val y = ElasticSpringAxis(observed.translationY - owned.original.translationY)
                    val limit = ElasticDeformationTuning.travelLimit(18f, deformation)
                    val scale = ElasticVector()
                    ElasticMotionPolicy.scale(press.value, x.value, y.value, limit, scale)
                    val residualX = ElasticSpringAxis(sx / owned.original.scaleX -
                        ElasticDeformationTuning.scale(scale.x, deformation))
                    val residualY = ElasticSpringAxis(sy / owned.original.scaleY -
                        ElasticDeformationTuning.scale(scale.y, deformation))
                    fun render() {
                        ElasticMotionPolicy.scale(press.value, x.value, y.value, limit, scale)
                        scale.x = ElasticVisibleExtent.scale(
                            ElasticDeformationTuning.scale(scale.x, deformation) + residualX.value, 200, 200f, 6f)
                        scale.y = ElasticVisibleExtent.scale(
                            ElasticDeformationTuning.scale(scale.y, deformation) + residualY.value, 100, 100f, 6f)
                    }
                    fun advance(target: Float) {
                        press.advance(1f / 120f, target, spec.stiffness, spec.dampingRatio)
                        residualX.advance(1f / 120f, 0f, spec.stiffness, spec.dampingRatio)
                        residualY.advance(1f / 120f, 0f, spec.stiffness, spec.dampingRatio)
                    }
                    render()
                    assertEquals(sx, scale.x, 1e-6f)
                    assertEquals(sy, scale.y, 1e-6f)
                    advance(1f)
                    render()
                    assertTrue(abs(scale.x - sx) < .003f)
                    assertTrue(abs(scale.y - sy) < .003f)
                    assertTrue(abs(scale.x - scale.y) > .06f)
                    assertEquals(5f, x.value, 0f)
                    assertEquals(-5f, y.value, 0f)
                    // 松手时残差尚未静止，仍须随两条位移轴归零。
                    assertFalse(residualX.atRest(0f, .0003f))
                    assertFalse(residualY.atRest(0f, .0003f))
                    repeat(360) {
                        advance(0f)
                        x.advance(1f / 120f, 0f, spec.stiffness, spec.dampingRatio)
                        y.advance(1f / 120f, 0f, spec.stiffness, spec.dampingRatio)
                    }
                    assertTrue(press.atRest(0f, .0003f))
                    assertTrue(residualX.atRest(0f, .0003f))
                    assertTrue(residualY.atRest(0f, .0003f))
                    assertTrue(x.atRest(0f, .025f))
                    assertTrue(y.atRest(0f, .025f))
                    render()
                    assertEquals(1f, scale.x, .0003f)
                    assertEquals(1f, scale.y, .0003f)
                    assertEquals(baseline, owned.original)
                    assertTrue(leases.release(view, owned))
                }
            }
        }
    }

    @Test fun residualSpringUsesTheSameCurveAcrossFrameRatesAndDoesNotAlterOrdinaryPress() {
        val once = ElasticSpringAxis(-.12f)
        val split = ElasticSpringAxis(-.12f)
        once.advance(.1f, 0f)
        repeat(12) { split.advance(.1f / 12f, 0f) }
        assertEquals(once.value, split.value, 1e-6f)
        assertEquals(once.velocity, split.velocity, 1e-5f)
        val zero = ElasticSpringAxis()
        for (rate in listOf(30, 60, 90, 120)) {
            repeat(rate) { zero.advance(1f / rate, 0f) }
            assertEquals(0f, zero.value, 0f)
            assertEquals(0f, zero.velocity, 0f)
        }
    }

    @Test fun radiusScalesLinearly() {
        assertEquals(50f, ElasticGlowTuning.radius(100f, .5f), 0f)
        assertEquals(200f, ElasticGlowTuning.radius(100f, 2f), 0f)
    }

    /**
     * 倍率每次按下时读取（设置页滑块可即时预览），并真正进入光晕的半径与基准 alpha；
     * 两个窗口入口（Activity、弹窗）都把同一个来源传给控制器。空白折叠后比对。
     */
    @Test fun tuningIsReadPerPressAndReachesTheGlow() {
        fun flat(text: String) = text.replace(Regex("\\s+"), " ")
        val controller = flat(MotionSource.file("ElasticInteractionController"))
        assertTrue(controller.contains("val tuning = effectTuning() removeVisual(restore = true, releaseLease = true)"))
        assertTrue(controller.contains("highlight = TouchHighlight(view, density, highlightColor, tuning.dragGlowIntensity, tuning.dragGlowRadius)"))
        assertTrue(controller.contains("ElasticGlowTuning.radius(maxOf(width, height) * .7f, glowRadiusScale)"))
        assertTrue(controller.contains("ElasticGlowTuning.baseAlpha(HIGHLIGHT_BASE_ALPHA, glowIntensity)"))
        assertTrue(controller.contains("state.update(frame, dt, radius, baseAlpha, config)"))
        // 形变倍率进入行程上限（邻居钳制在其后）、按压/拉伸缩放（绝对拉伸上限在其后）与接手时的按压反推。
        assertTrue(controller.contains("deformation = tuning.dragDeformation"))
        assertTrue(controller.contains("limit = ElasticDeformationTuning.travelLimit( ElasticMotionPolicy.positionLimit(group.width, group.height, density), deformation) groupWidth"))
        assertTrue(controller.contains("ElasticVisibleExtent.scale( ElasticDeformationTuning.scale(scale.x, deformation) + handoffScaleX.value, groupWidth, deformExtentX, capPx)"))
        assertTrue(controller.contains("ElasticVisibleExtent.scale( ElasticDeformationTuning.scale(scale.y, deformation) + handoffScaleY.value, groupHeight, deformExtentY, capPx)"))
        assertTrue(controller.contains("ElasticDeformationTuning.pressFromScale( observed.scaleX / owned.original.scaleX, deformation)"))
        // 光晕自己的行程参考不随形变倍率缩放：倍率为 0 时 smoothStep(0, 0, x) 会退化。
        assertTrue(controller.contains("private val limitPx = ElasticMotionPolicy.positionLimit(view.width, view.height, density)"))
        val interaction = flat(MotionSource.file("LumenElasticInteraction"))
        assertTrue(interaction.contains("private val effectTuning: () -> LumenEffectTuning = { lumen.effectTuning }"))
        assertEquals(2, Regex("effectTuning = effectTuning").findAll(interaction).count())
    }
}
