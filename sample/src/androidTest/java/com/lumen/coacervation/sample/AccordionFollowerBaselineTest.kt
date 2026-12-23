// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.sample

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.view.Choreographer
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.lumen.coacervation.engine.motion.LumenRecoil
import com.lumen.coacervation.engine.motion.RecoilSession
import com.lumen.coacervation.engine.motion.ReturnRecoilEdges
import com.lumen.coacervation.engine.motion.ReturnRecoilLanding
import com.lumen.coacervation.engine.motion.expansion.SectionExpansionController
import com.lumen.coacervation.sample.WindowRegressionCapture.main
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 兄弟分节反复开闭后的静止位：跟随位移是瞬时的，不能被回弹租约记成"原值"后永久留下。
 * 真机复现（2026-12-08）：第一级展开时反复开闭两级，第二级 2 的卡片停在"第二级 1 收起时"的位置。
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class AccordionFollowerBaselineTest {
    @get:Rule val hardwareOutput = HardwareOutputRule()

    @Test fun aRecoilStartedWhileASiblingCollapsesCannotFreezeTheFollowerOffset() = withFixture { f ->
        val gap = f.b.card.top - f.a.card.bottom
        var session: RecoilSession? = null
        var released = false
        var deformed = 0f
        f.frames("A collapses while B's recoil starts mid-offset, then A re-expands", { f.a.controller.setExpanded(false) }) {
            if (session == null && f.b.card.translationY < -f.dp(24) && f.a.revealed() < f.a.content.height * .6f) {
                session = startRecoil(f.b.card)
                session?.press(1f)
            } else if (session != null && !released && f.a.content.visibility == View.GONE && !f.root.isLayoutRequested) {
                session?.release()
                released = true
                f.a.controller.setExpanded(true)
            }
            session?.let { deformed = maxOf(deformed, abs(f.b.card.scaleY - 1f)) }
            released && f.quiet()
        }
        main {
            assertTrue("The follower recoil must really have run: $deformed", deformed > .001f)
            assertEquals("The follower must return to its layout position", 0f, f.b.card.translationY, .01f)
            assertEquals("and keep its layout gap under the sibling", gap, f.b.card.top - f.a.card.bottom)
            f.assertRest()
        }
    }

    @Test fun repeatedParentAndChildTogglingKeepsEverySiblingAtItsLayoutPosition() = withFixture { f ->
        val gap = f.b.card.top - f.a.card.bottom
        val toggles = listOf(
            { f.parent.controller.setExpanded(false) }, { f.a.controller.setExpanded(false) },
            { f.parent.controller.setExpanded(true) }, { f.b.controller.setExpanded(false) },
            { f.a.controller.setExpanded(true) }, { f.b.controller.setExpanded(true) },
            { f.a.controller.setExpanded(false) }, { f.b.controller.setExpanded(false) },
            { f.parent.controller.setExpanded(false) }, { f.parent.controller.setExpanded(true) },
            { f.a.controller.setExpanded(true) }, { f.b.controller.setExpanded(true) })
        toggles.forEachIndexed { index, toggle ->
            var frames = 0
            // 每个动作都赶在上一个动作还在运动时发出。
            f.frames("toggle $index must start moving", toggle) { ++frames >= 3 }
        }
        f.frames("Everything must settle expanded") { f.quiet() }
        main {
            assertEquals("The sibling keeps its layout gap", gap, f.b.card.top - f.a.card.bottom)
            f.assertRest()
        }
    }

    private class Section(context: Context, rows: List<View>) {
        val header = TextView(context).apply { text = "Title"; gravity = android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL }
        val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        val card = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; setBackgroundColor(Color.TRANSPARENT) }
        val chevron = View(context)
        val controller = SectionExpansionController(card, content, chevron, context.resources.displayMetrics.density,
            cornerRadiusDp = 0f, notifyPositionChanged = {}, recoil = true)
        init {
            rows.forEach(content::addView)
            card.addView(header, LinearLayout.LayoutParams(-1, (48 * context.resources.displayMetrics.density).roundToInt()))
            card.addView(content, LinearLayout.LayoutParams(-1, -2))
            card.layoutParams = LinearLayout.LayoutParams(-1, -2)
            controller.setExpanded(true, false)
        }
        fun revealed(): Float {
            if (content.visibility == View.GONE) return 0f
            val rect = Rect()
            val outline = Outline()
            card.outlineProvider?.getOutline(card, outline)
            val bottom = if (card.clipToOutline && outline.getRect(rect)) rect.bottom else card.height
            return (bottom - content.top).coerceAtLeast(0).toFloat()
        }
    }

    private class Fixture(val activity: SurfaceSandboxActivity) {
        fun dp(value: Int) = (value * activity.resources.displayMetrics.density).roundToInt()
        private fun row(height: Int) = TextView(activity).apply {
            text = "Row"; textSize = 16f; setTextColor(Color.WHITE); setBackgroundColor(Color.MAGENTA)
            layoutParams = LinearLayout.LayoutParams(-1, dp(height))
        }
        val a = Section(activity, listOf(row(40), row(40)))
        val b = Section(activity, listOf(row(40), row(40))).also {
            it.card.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        }
        val parent = Section(activity, listOf(a.card, b.card))
        val root = FrameLayout(activity).apply { keepScreenOn = true; setBackgroundColor(Color.rgb(24, 36, 48)) }
        init {
            activity.session.close()
            root.addView(parent.card, FrameLayout.LayoutParams(-1, -2).apply { setMargins(dp(16), dp(16), dp(16), 0) })
            activity.setContentView(root)
        }
        /** 全部展开、无待处理布局、没有任何形变残留。 */
        fun quiet(): Boolean = !root.isLayoutRequested && !parent.card.isLayoutRequested &&
            listOf(parent, a, b).all { it.controller.expanded && it.content.visibility == View.VISIBLE && it.chevron.rotation == 180f } &&
            cards().all { it.scaleX == 1f && it.scaleY == 1f }
        private fun cards(): List<View> = listOf(parent.card, a.card, b.card)
        fun assertRest() {
            cards().forEach {
                assertEquals("No accordion offset may remain: ${it.javaClass.simpleName}", 0f, it.translationY, .01f)
                assertEquals(0f, it.translationX, .01f)
                assertNull("No borrowed clip may remain", it.clipBounds)
                assertEquals("No borrowed depth may remain", 0f, it.translationZ, 0f)
                assertEquals("No borrowed opacity may remain", 1f, it.alpha, 0f)
                assertEquals(1f, it.scaleX, .0001f)
                assertEquals(1f, it.scaleY, .0001f)
            }
        }
    }

    private fun startRecoil(view: View): RecoilSession = requireNotNull(LumenRecoil.start(view, ReturnRecoilLanding(
        ReturnRecoilEdges(bottom = view.height.toFloat()), ReturnRecoilEdges(bottom = view.height.toFloat()))))

    private fun withFixture(test: (Fixture) -> Unit) {
        ActivityScenario.launch(SurfaceSandboxActivity::class.java).use { scenario ->
            lateinit var f: Fixture
            scenario.onActivity { f = Fixture(it) }
            f.frames("Attach and lay out the sibling sections") {
                f.root.hasWindowFocus() && f.parent.content.height > 0 && f.b.card.top > f.a.card.bottom && !f.root.isLayoutRequested
            }
            main { assertTrue(ValueAnimator.areAnimatorsEnabled()); assertTrue(f.root.isHardwareAccelerated) }
            test(f)
        }
    }

    private fun Fixture.frames(message: String, start: () -> Unit = {}, sample: () -> Boolean) =
        FrameWatch(root, start, sample).use { it.await(message) }

    /** Sample after traversal, not before the shared preDraw or through global-idle onActivity. */
    private class FrameWatch(private val view: View, start: () -> Unit, sample: () -> Boolean) : AutoCloseable {
        private val done = CountDownLatch(1)
        private var failure: Throwable? = null
        private var closed = false
        private var pending = false
        private lateinit var observer: ViewTreeObserver
        private val sampleDrawnFrame = Runnable {
            pending = false
            if (!closed && done.count > 0L) {
                try {
                    if (sample()) done.countDown() else view.postInvalidateOnAnimation()
                } catch (error: Throwable) { failure = error; done.countDown() }
            }
        }
        private val draw = ViewTreeObserver.OnDrawListener {
            if (!closed && !pending && done.count > 0L) {
                pending = true
                view.post(sampleDrawnFrame)
            }
        }
        init {
            main {
                observer = view.viewTreeObserver
                observer.addOnDrawListener(draw)
                try { start(); view.postInvalidateOnAnimation() }
                catch (error: Throwable) { observer.removeOnDrawListener(draw); throw error }
            }
        }
        fun await(message: String) { assertTrue(message, done.await(8, TimeUnit.SECONDS)); failure?.let { throw it } }
        override fun close() { main { observer.removeOnDrawListener(draw); failure?.let { throw it } } }
    }
}
