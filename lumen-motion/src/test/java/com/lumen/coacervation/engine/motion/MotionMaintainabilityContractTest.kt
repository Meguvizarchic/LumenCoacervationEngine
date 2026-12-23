// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.motion

import com.lumen.coacervation.engine.contract.MotionSource
import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.assertOrdered
import com.lumen.coacervation.engine.contract.before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guards lifecycle cleanup, scale compliance, and hot-path deduplication added in the motion/morph hardening wave. */
class MotionMaintainabilityContractTest {
    private fun assertBefore(source: String, first: String, second: String) {
        source.assertOrdered(first, second)
    }

    @Test fun modalPresenterTracksStackedDialogsAndFadesBlurInPlainDismiss() {
        val presenter = MotionSource.file("LumenModalPresenter")
        assertTrue(presenter.contains("dialogStack"))
        assertTrue(presenter.contains("closingPlainDialogs"))
        assertTrue(presenter.contains("backdropBlurs"))

        val dismiss = MotionSource.functions(presenter, "dismiss").single()
        assertTrue(dismiss.contains("closingPlainDialogs.add(dialog)"))
        assertTrue(dismiss.contains("onAnimationCancel"))
        assertTrue(dismiss.contains("dismissAfterFinalFrame(dialog)"))
        assertTrue(dismiss.contains("blur?.apply(container.alpha)"))
        assertTrue(dismiss.contains("blur?.apply(0f)"))

        val onDestroy = MotionSource.functions(presenter, "onDestroy").single()
        assertBefore(onDestroy, "activeDialog?.dismiss()", "dismissDialogs()")
        assertTrue(onDestroy.contains("animate()?.cancel()"))
    }

    @Test fun bubbleDrawableAndControllerAlignAlphaOutlineAndResizeClose() {
        val drawable = MotionSource.file("BubbleSurfaceDrawable")
        val setAlpha = MotionSource.functions(drawable, "setAlpha").single()
        assertTrue(setAlpha.contains("Color.alpha(fillColor)"))
        assertTrue(setAlpha.contains("Color.alpha(strokeColor)"))
        assertTrue(drawable.contains("override fun getOutline(outline: Outline)"))
        assertTrue(MotionSource.functions(drawable, "setColorFilter").single().contains("strokePaint.colorFilter"))

        val controller = MotionSource.file("BubbleMotionController")
        val resize = MotionSource.functions(controller, "handleWindowSizeChange").single()
        assertBefore(resize, "if (isClosing)", "snapToExpanded()")
        assertTrue(resize.contains("apply(0f)"))
        assertTrue(resize.contains("finish()"))
    }

    @Test fun morphControllerGuardsPerFrameRecoilAndPageTextChainAvoidsListCopies() {
        val morph = MotionSource.file("ContainerMorphController")
        val recoil = MotionSource.functions(morph, "startSourceRecoil").single()
        assertBefore(recoil, "if (sourceRecoilAttempted) return null", "resolveMotionGeometry(")
        assertTrue(recoil.contains("LumenRecoilConfig.enabled"))

        val chain = MotionSource.file("PageTextChain")
        val collect = MotionSource.functions(chain, "collect").single()
        assertFalse(collect.contains("between + view"))
        assertFalse(collect.contains("headings.any"))
        val step = MotionSource.functions(chain, "step").single()
        assertTrue(step.contains("selectedChanged"))
        assertTrue(step.contains("motionTo != motionFrom && target != motionTo"))
    }

    @Test fun revealMorphTileSelectionAndRippleKeepHardeningInvariants() {
        val reveal = MotionSource.file("LumenReveal")
        val relative = reveal.after("private class RelativeScroll(").before("private fun stopFling(")
        assertTrue(relative.contains("wake()"))
        assertTrue(relative.contains("onAnimationEnd"))

        val tile = MotionSource.file("LumenMorphTile")
        val expand = MotionSource.functions(tile, "setExpanded").single()
        assertTrue(expand.contains("abs(targetProgress - target)"))
        assertTrue(expand.contains("AnimatorDurationScale.current(context)"))
        assertTrue(tile.contains("ensureShapePath()"))
        assertTrue(MotionSource.functions(tile, "animateFrame").single().contains("AnimatorDurationScale.current(context)"))

        val selection = MotionSource.file("LumenSlidingSelection")
        assertTrue(selection.contains("onSelectSettled"))
        assertTrue(selection.contains("applyViewTransform"))
        val follow = selection.after("private val followSelectedRow =").before("init {")
        assertTrue(follow.contains("reportGeometry()"))

        val fused = MotionSource.file("LumenFusedSelection")
        assertTrue(fused.contains("selection.options.scrollX"))
        assertTrue(fused.contains("selection.options.scrollY"))

        val ripple = MotionSource.file("CoverableRippleDrawable")
        assertTrue(ripple.contains("alpha != appliedAlpha"))
    }

    @Test fun api29InsetsAndAnimationMatrixStayIsolatedToNamedApiClasses() {
        val insetsIso = MotionSource.file("SystemGestureInsetsApi29")
        assertTrue(insetsIso.contains("@RequiresApi(29)"))
        assertTrue(insetsIso.contains("internal object SystemGestureInsetsApi29"))
        for (caller in listOf("ElasticInteractionController", "LumenPagePager")) {
            val code = MotionSource.code(MotionSource.file(caller))
            assertTrue(caller, code.contains("SystemGestureInsetsApi29.left("))
            assertTrue(caller, code.contains("SystemGestureInsetsApi29.right("))
            assertFalse("$caller must not read systemGestureInsets directly", code.contains("systemGestureInsets"))
        }
        val chain = MotionSource.code(MotionSource.file("PageTextChain"))
        assertTrue(chain.contains("private object AnimationMatrixApi29"))
        assertFalse(chain.contains("private object Api29"))
    }
}
