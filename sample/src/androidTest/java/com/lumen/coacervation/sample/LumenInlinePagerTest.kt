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
import android.graphics.Matrix
import android.graphics.Rect
import android.os.SystemClock
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.lumen.coacervation.engine.motion.pager.LumenInlinePager
import com.lumen.coacervation.engine.motion.pager.LumenPagePager
import com.lumen.coacervation.engine.motion.pager.LumenPageScrollView
import com.lumen.coacervation.engine.motion.pager.PageTextChain
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/** Attached public-API Views; only the ordinary outer pager needs a caller-owned text chain. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class LumenInlinePagerTest {
    @get:Rule val hardwareOutput = HardwareOutputRule()

    private class TextPage(private val context: Context) {
        private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
        val original = Matrix().apply { setTranslate(0f, 6f) }
        val page = FrameLayout(context)
        val card = FrameLayout(context)
        val row = FrameLayout(context).apply { clipToPadding = false }
        private fun text(label: String) = TextView(context).apply {
            text = label
            textSize = 16f
            translationX = 3f
            translationY = 4f
            animationMatrix = original
        }
        val heading = text("Title")
        val body = text("Row")
        val texts = listOf(heading, body)

        init {
            card.addView(heading, FrameLayout.LayoutParams(dp(96), dp(48)).apply {
                leftMargin = dp(48); rightMargin = dp(48); topMargin = dp(24)
            })
            row.addView(body, FrameLayout.LayoutParams(dp(96), dp(48)).apply {
                leftMargin = dp(48); rightMargin = dp(48)
            })
            card.addView(row, FrameLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(112) })
            page.addView(card, FrameLayout.LayoutParams(-1, -1))
        }

        fun borrowed() = texts.all { it.animationMatrix != original } && !card.clipChildren && !card.clipToPadding
        fun restored() = texts.all { it.animationMatrix == original } &&
            card.clipChildren && card.clipToPadding && row.clipChildren && !row.clipToPadding

        fun assertTranslations() = texts.forEach {
            assertEquals("Text translationX belongs to the caller", 3f, it.translationX, 0f)
            assertEquals("Text translationY belongs to the caller", 4f, it.translationY, 0f)
        }

        fun assertRestored() {
            texts.forEach { assertEquals("Return the pre-existing matrix", original, it.animationMatrix) }
            assertTrue(card.clipChildren && card.clipToPadding && row.clipChildren)
            assertFalse("Do not enable clipping that was already disabled", row.clipToPadding)
            assertTrue("Page clipping must never be borrowed", page.clipChildren && page.clipToPadding)
            assertTranslations()
        }
    }

    private class Fixture(activity: SurfaceSandboxActivity) {
        fun dp(value: Int) = (value * root.resources.displayMetrics.density).roundToInt()
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val outer = LumenPagePager(activity)
        val scroll = LumenPageScrollView(activity, {}, {})
        val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val outsideText = TextView(activity).apply { text = "Outer title" }
        val pager = LumenInlinePager(activity)
        val pages = List(2) { TextPage(activity) }
        val tabs = List(2) { index -> Button(activity).apply {
            text = "Page $index"
            setOnClickListener { pager.selectPage(index) }
        } }

        init {
            activity.session.close()
            pages.forEach { pager.addView(it.page, FrameLayout.LayoutParams(-1, -1)) }
            pager.headings = pages.map { it.heading }
            val buttons = LinearLayout(activity)
            tabs.forEach { buttons.addView(it, LinearLayout.LayoutParams(0, dp(48), 1f)) }
            root.addView(buttons, LinearLayout.LayoutParams(-1, dp(48)))
            content.addView(outsideText, LinearLayout.LayoutParams(-1, dp(48)))
            content.addView(pager, LinearLayout.LayoutParams(-1, dp(280)))
            content.addView(View(activity), LinearLayout.LayoutParams(-1, dp(2000)))
            scroll.addView(content)
            outer.addView(scroll, FrameLayout.LayoutParams(-1, -1))
            outer.addView(FrameLayout(activity), FrameLayout.LayoutParams(-1, -1))
            root.addView(outer, LinearLayout.LayoutParams(-1, 0, 1f))
            activity.setContentView(root)
        }
    }

    @Test fun clicksAnimateBothWaysWithTopAnchorWhileOrdinaryPagerKeepsNaN() = withFixture { f ->
        lateinit var ordinary: LumenPagePager
        onMain {
            ordinary = LumenPagePager(f.root.context).apply {
                repeat(2) { addView(FrameLayout(context), FrameLayout.LayoutParams(-1, -1)) }
            }
            f.root.addView(ordinary, LinearLayout.LayoutParams(-1, f.dp(80)))
        }
        awaitFrames("Both pagers must be laid out") { ordinary.isLaidOut && !f.root.isLayoutRequested }
        for (target in listOf(1, 0)) {
            var inlineMoved = false
            var ordinaryMoved = false
            awaitFrames("Both click animations must settle at $target", start = {
                assertTrue(f.tabs[target].performClick())
                ordinary.selectPage(target)
                assertEquals(0f, f.pager.motionAnchorY, 0f)
                assertTrue(ordinary.motionAnchorY.isNaN())
            }) {
                inlineMoved = inlineMoved || f.pager.pagePosition in 0.01f..0.99f
                ordinaryMoved = ordinaryMoved || ordinary.pagePosition in 0.01f..0.99f
                assertEquals(0f, f.pager.motionAnchorY, 0f)
                assertTrue("The ordinary pager's navigation anchor must stay unspecified", ordinary.motionAnchorY.isNaN())
                f.pager.isSettled && ordinary.isSettled && f.pages.all { it.restored() }
            }
            assertTrue("Inline navigation must animate, not jump", inlineMoved)
            assertTrue("Ordinary navigation must still animate", ordinaryMoved)
            onMain { assertSelection(f.pager, target); assertSelection(ordinary, target) }
        }
    }

    @Test fun reversingAClickMidFlightKeepsTheRenderedPositionAndOneMotionSession() = withFixture { f ->
        var starts = 0
        val selections = ArrayList<Int>()
        var reversed = false
        var returnedThroughIntermediateFrame = false
        var previous = 0f
        onMain {
            f.pager.onMotionStarted = { starts++ }
            f.pager.onPageSelected = { selections += it }
        }
        awaitFrames("A reversed click must continue and settle back at zero", start = {
            f.tabs[1].performClick()
        }) {
            val position = f.pager.pagePosition
            assertTrue("Continuation must remain finite: $position", position.isFinite())
            if (!reversed && position in 0.15f..0.8f) {
                val rendered = f.pages.map { it.page.translationX }
                f.tabs[0].performClick()
                assertEquals("Retargeting must not jump the logical position", position, f.pager.pagePosition, .00001f)
                f.pages.forEachIndexed { index, page ->
                    assertEquals("Retargeting must not jump the rendered page", rendered[index], page.page.translationX, .001f)
                }
                assertEquals(0f, f.pager.motionAnchorY, 0f)
                reversed = true
            } else if (reversed && position > .001f && position < previous - .0001f) {
                returnedThroughIntermediateFrame = true
            }
            previous = position
            reversed && f.pager.isSettled && f.pages.all { it.restored() }
        }
        assertTrue(returnedThroughIntermediateFrame)
        assertEquals("Retargeting is still the same continuous motion", 1, starts)
        assertEquals(listOf(1, 0), selections)
        onMain { assertSelection(f.pager, 0) }
    }

    @Test fun automaticHeadingAndRowMatricesSurviveAPublicPositionCallback() = withFixture { f ->
        var positions = 0
        var starts = 0
        var userInteractions = 0
        val selections = ArrayList<Int>()
        var headingPeak = 0f
        var rowPeak = 0f
        var borrowed = false
        onMain {
            // Assign AFTER attachment: this must not replace the internal text-chain hook.
            f.pager.onPositionChanged = { positions++ }
            f.pager.onMotionStarted = { starts++ }
            f.pager.onUserInteraction = { userInteractions++ }
            f.pager.onPageSelected = { selections += it }
            assertEquals(f.pages.map { it.heading }, f.pager.headings)
        }
        awaitFrames("Automatic text matrices and clipping must return to baseline", start = {
            f.tabs[1].performClick()
        }) {
            val page = f.pages[1]
            headingPeak = maxOf(headingPeak, matrixX(page.heading))
            rowPeak = maxOf(rowPeak, matrixX(page.body))
            borrowed = borrowed || page.borrowed()
            f.pages.forEach { it.assertTranslations() }
            assertTrue(f.pager.clipChildren && f.pager.clipToPadding)
            assertFalse(page.row.clipToPadding)
            f.pager.isSettled && f.pages.all { it.restored() }
        }
        assertTrue("Rows must get their own drawing transform", rowPeak > 1f)
        assertTrue("The registered title must have a distinct, stronger layer than the row", headingPeak > rowPeak + 1f)
        assertTrue("The chain must temporarily relax card clipping", borrowed)
        assertTrue("The caller's position callback must still run", positions > 1)
        assertEquals(1, starts)
        assertEquals(listOf(1), selections)
        assertEquals("Programmatic selection is not a user-navigation callback", 0, userInteractions)
        onMain { f.pages.forEach { it.assertRestored() } }
    }

    @Test fun detachReturnsMatricesAndClippingAndReattachRebuildsTheAutomaticChain() = withFixture { f ->
        awaitFrames("Detach while text transforms are actually borrowed", start = { f.tabs[1].performClick() }) {
            if (!f.pager.isSettled && f.pages[1].borrowed()) {
                f.content.removeView(f.pager)
                assertFalse(f.pager.isAttachedToWindow)
                f.pages.forEach { it.assertRestored() }
                true
            } else false
        }
        var detachedFrames = 0
        awaitFrames("Disposed callbacks must not rewrite detached text") {
            f.pages.forEach { it.assertRestored() }
            ++detachedFrames >= 3
        }
        onMain { f.content.addView(f.pager, 1) }
        awaitLayout(f)
        animateAndRestore(f, 0)
    }

    @Test fun removingTheAnimatedTailReleasesItsCacheAndTheSamePageCanBeReused() = withFixture { f ->
        val tail = f.pages[1]
        awaitFrames("Remove a page with a live text-matrix loan", start = { f.tabs[1].performClick() }) {
            if (!f.pager.isSettled && tail.borrowed()) {
                // Removing a hidden tail need not move surviving pages, but must release its text ownership.
                f.pager.selectPage(0, false)
                f.pager.removeView(tail.page)
                assertNull(tail.page.parent)
                tail.assertRestored()
                assertSelection(f.pager, 0)
                true
            } else false
        }
        onMain { f.pager.addView(tail.page, FrameLayout.LayoutParams(-1, -1)) }
        awaitLayout(f)
        animateAndRestore(f, 1)
    }

    @Test fun nestedHorizontalDragsStayInlineAndVerticalDragsStillScroll() = withFixture { f ->
        var inlineInteractions = 0
        var outerInteractions = 0
        var switchLookups = 0
        onMain {
            f.pager.onUserInteraction = { inlineInteractions++ }
            f.outer.onUserInteraction = { outerInteractions++ }
            f.pager.switchParts = { switchLookups++; LumenPagePager.frameworkSwitchParts(it) }
        }
        for (target in listOf(1, 0)) {
            awaitFrames("Nested horizontal drag must settle inline at $target", start = {
                swipe(f.outer, f.pager, if (target == 1) .8f else .2f, .5f,
                    if (target == 1) .15f else .85f, .5f)
                assertEquals(target, f.pager.selectedPage)
                assertEquals("Dragging keeps the actual local DOWN y, not the navigation anchor",
                    f.pager.height * .5f, f.pager.motionAnchorY, .01f)
            }) {
                assertSelection(f.outer, 0)
                assertEquals("Horizontal movement must not scroll the page", 0, f.scroll.scrollY)
                f.pager.isSettled && f.pages.all { it.restored() }
            }
            onMain { assertSelection(f.pager, target) }
        }
        onMain {
            // Cancel after the drag to avoid leaving a native fling running during teardown.
            swipe(f.outer, f.pager, .5f, .8f, .5f, .2f, MotionEvent.ACTION_CANCEL)
            assertTrue("A vertical drag beginning inside the inline pager must scroll its parent", f.scroll.scrollY > 0)
            assertSelection(f.pager, 0)
            assertSelection(f.outer, 0)
            assertEquals(2, inlineInteractions)
            assertEquals(0, outerInteractions)
            assertTrue("The inherited switch-parts resolver must remain assignable and used", switchLookups > 0)
        }
    }

    @Test fun rtlAccessibilitySupportsLogicalAndPhysicalDirections() = withFixture { f ->
        var interactions = 0
        val selections = ArrayList<Int>()
        onMain {
            f.pager.layoutDirection = View.LAYOUT_DIRECTION_RTL
            f.pager.onUserInteraction = { interactions++ }
            f.pager.onPageSelected = { selections += it }
        }
        awaitLayout(f)
        val actions = listOf(
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD to 1,
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD to 0,
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id to 1,
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id to 0
        )
        actions.forEachIndexed { index, (action, target) ->
            var textMovedInRtlDirection = false
            awaitFrames("RTL accessibility action $action must animate to $target", start = {
                assertTrue(f.pager.performAccessibilityAction(action, null))
                assertEquals(target, f.pager.selectedPage)
                assertEquals(0f, f.pager.motionAnchorY, 0f)
            }) {
                val x = matrixX(f.pages[target].body)
                if (abs(x) > 1f) {
                    assertTrue("Text lag must mirror in RTL", if (target == 1) x < 0f else x > 0f)
                    textMovedInRtlDirection = true
                }
                if (f.pager.pagePosition in 0.01f..0.99f) {
                    assertTrue("Page translation must mirror in RTL", f.pages[0].page.translationX > 0f)
                }
                f.pager.isSettled && f.pages.all { it.restored() }
            }
            assertTrue(textMovedInRtlDirection)
            onMain {
                assertSelection(f.pager, target)
                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, f.pages[target].page.importantForAccessibility)
                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
                    f.pages[1 - target].page.importantForAccessibility)
                val beyondEdge = if (target == 1) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                assertFalse(f.pager.performAccessibilityAction(beyondEdge, null))
                assertEquals("Only accepted navigation notifies the caller", index + 1, interactions)
            }
        }
        assertEquals(listOf(1, 0, 1, 0), selections)
    }

    @Test fun outerTextChainAnimatesItsOwnTextButNeverBorrowsInlineMatrices() = withFixture { f ->
        lateinit var chain: PageTextChain
        var outerPeak = 0f
        onMain {
            chain = PageTextChain(f.outer, listOf(f.outsideText))
            f.outer.onPositionChanged = chain::onPositionChanged
        }
        try {
            awaitFrames("The outer chain must finish without touching inline text", start = { f.outer.selectPage(1) }) {
                outerPeak = maxOf(outerPeak, matrixX(f.outsideText))
                f.pages.forEach { it.assertRestored() }
                assertSelection(f.pager, 0)
                f.outer.isSettled && f.outsideText.animationMatrix == null
            }
            assertTrue("Positive control: the outer chain really animated visible outer text", outerPeak > 1f)
        } finally {
            onMain { f.outer.onPositionChanged = {}; chain.dispose() }
        }
    }

    private fun withFixture(test: (Fixture) -> Unit) {
        ActivityScenario.launch(SurfaceSandboxActivity::class.java).use { scenario ->
            lateinit var fixture: Fixture
            scenario.onActivity { fixture = Fixture(it) } // Setup only; never waitIdle during motion.
            awaitLayout(fixture)
            onMain {
                assertTrue("These tests require enabled system animators", ValueAnimator.areAnimatorsEnabled())
                assertTrue("Use an attached hardware-rendered fixture", fixture.root.isHardwareAccelerated)
            }
            test(fixture)
        }
    }

    private fun awaitLayout(f: Fixture) = awaitFrames("The inline fixture must attach and lay out") {
        f.pager.isAttachedToWindow && f.pager.isLaidOut && !f.pager.isLayoutRequested &&
            f.pager.width > 0 && f.pages.all { it.body.layout != null }
    }

    private fun animateAndRestore(f: Fixture, target: Int) {
        var borrowed = false
        awaitFrames("The rebuilt chain must animate and restore page $target", start = { f.tabs[target].performClick() }) {
            borrowed = borrowed || f.pages[target].borrowed()
            f.pages.forEach { it.assertTranslations() }
            f.pager.isSettled && f.pages.all { it.restored() }
        }
        assertTrue("Reusing Views must create a fresh automatic text chain", borrowed)
        onMain { assertSelection(f.pager, target); f.pages.forEach { it.assertRestored() } }
    }

    private fun assertSelection(pager: LumenPagePager, target: Int) {
        assertEquals(target, pager.selectedPage)
        assertEquals(target.toFloat(), pager.pagePosition, .0001f)
        assertTrue(pager.isSettled)
    }

    private fun matrixX(view: View): Float {
        val values = FloatArray(9)
        view.animationMatrix?.getValues(values)
        return values[Matrix.MTRANS_X]
    }

    private fun swipe(dispatcher: ViewGroup, target: View, x0: Float, y0: Float, x1: Float, y1: Float,
                      endAction: Int = MotionEvent.ACTION_UP) {
        val bounds = Rect(0, 0, target.width, target.height)
        dispatcher.offsetDescendantRectToMyCoords(target, bounds)
        val down = SystemClock.uptimeMillis()
        fun send(step: Int, action: Int, x: Float, y: Float) {
            val event = MotionEvent.obtain(down, down + step * 16L, action,
                bounds.left + target.width * x, bounds.top + target.height * y, 0)
            try { dispatcher.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        send(0, MotionEvent.ACTION_DOWN, x0, y0)
        for (step in 1..12) send(step, MotionEvent.ACTION_MOVE,
            x0 + (x1 - x0) * step / 12, y0 + (y1 - y0) * step / 12)
        send(13, endAction, x1, y1)
    }

    /** Start and sample on UI turns, without ActivityScenario.onActivity's global-idle wait. */
    private fun awaitFrames(message: String, start: () -> Unit = {}, sample: () -> Boolean) {
        val done = CountDownLatch(1)
        var failure: Throwable? = null
        val frame = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                try {
                    if (sample()) done.countDown() else Choreographer.getInstance().postFrameCallback(this)
                } catch (error: Throwable) {
                    failure = error
                    done.countDown()
                }
            }
        }
        try {
            onMain { Choreographer.getInstance().postFrameCallback(frame); start() }
            assertTrue(message, done.await(8, TimeUnit.SECONDS))
            failure?.let { throw it }
        } finally {
            onMain { Choreographer.getInstance().removeFrameCallback(frame) }
        }
    }

    private fun onMain(action: () -> Unit) {
        var failure: Throwable? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            try { action() } catch (error: Throwable) { failure = error }
        }
        failure?.let { throw it }
    }
}
