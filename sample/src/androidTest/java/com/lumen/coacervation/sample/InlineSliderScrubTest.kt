package com.lumen.coacervation.sample

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.lumen.coacervation.engine.interaction.ElasticInteractionController
import com.lumen.coacervation.engine.motion.pager.LumenInlinePager
import com.lumen.coacervation.engine.widget.LumenSegmentScrubBar
import com.lumen.coacervation.engine.widget.NavigationBarColors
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
 * 内联页面滑块：按住滑块左右拖动时页面跟手连续切换；滑块声明协作后，长按拖动时外层卡片
 * 照常形变而滑块自己的手势不被打断；换档落位时滑块与页面都按行进方向弹一下。
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class InlineSliderScrubTest {
    @get:Rule val hardwareOutput = HardwareOutputRule()

    @Test fun draggingTheThumbScrubsTheInlinePagerAndCommitsTheNearestSegment() = withFixture { f ->
        val slot = f.slider.width / 3f
        var maxPage = 0f
        f.frames("The scrub must settle on the nearest segment", { f.drag(from = 0f, to = 1.45f * slot, hold = 0L) }) {
            maxPage = maxOf(maxPage, f.pager.pagePosition)
            f.pager.isSettled && f.sliderQuiet()
        }
        main {
            assertEquals("Exactly one scrub", 1, f.scrubStarts)
            assertEquals(1, f.scrubEnds)
            assertTrue("The slider must report intermediate positions: ${f.scrubPositions}", f.scrubPositions.any { it in 0.1f..0.9f })
            assertTrue("The page must follow the thumb, not jump at release: $maxPage", maxPage in 0.5f..1.5f)
            assertEquals(1, f.sliderSelected())
            assertEquals(1, f.pager.selectedPage)
            assertEquals(1f, f.pager.pagePosition, .0001f)
        }
    }

    @Test fun longPressDragOnACooperativeSliderDeformsTheCardWithoutCancellingTheScrub() = withFixture(cooperative = true) { f ->
        val slot = f.slider.width / 3f
        var deformed = 0f
        f.frames("The cooperative drag must settle", { f.drag(from = 0f, to = 1.3f * slot, hold = 240L) }) {
            deformed = maxOf(deformed, abs(f.card.scaleX - 1f) + abs(f.card.scaleY - 1f) + abs(f.card.translationX) / f.dp(1))
            f.pager.isSettled && f.sliderQuiet() && f.card.scaleX == 1f && f.card.scaleY == 1f && f.card.translationX == 0f
        }
        main {
            assertTrue("The card must sink/follow while the slider scrubs: $deformed", deformed > .005f)
            assertEquals("The slider must keep its own gesture", 1, f.scrubStarts)
            assertEquals(1, f.sliderSelected())
            assertEquals(1, f.pager.selectedPage)
        }
    }

    @Test fun anExcludedSliderScrubsWithoutDeformingTheCard() = withFixture(cooperative = false) { f ->
        val slot = f.slider.width / 3f
        var deformed = 0f
        f.frames("The excluded drag must settle", { f.drag(from = 0f, to = 1.3f * slot, hold = 240L) }) {
            deformed = maxOf(deformed, abs(f.card.scaleX - 1f) + abs(f.card.scaleY - 1f) + abs(f.card.translationX) / f.dp(1))
            f.pager.isSettled && f.sliderQuiet()
        }
        main {
            assertEquals("An excluded owner keeps the old behaviour: no card deformation", 0f, deformed, .0001f)
            assertEquals(1, f.sliderSelected())
        }
    }

    @Test fun landingBouncesFollowTheTravelDirectionOnSliderAndPage() = withFixture { f ->
        val slot = f.slider.width / 3f
        val thumb = f.slider.getChildAt(0)
        fun tapAndWatch(index: Int, direction: Float): Pair<Float, Float> {
            var overshoot = 0f
            var pageSquash = 0f
            val target = index * slot
            f.frames("Tap on segment $index must land", { f.tap(index) }) {
                overshoot = if (direction > 0f) maxOf(overshoot, thumb.translationX - target)
                else minOf(overshoot, thumb.translationX - target)
                pageSquash = minOf(pageSquash, f.pager.scaleX)
                f.pager.isSettled && f.sliderQuiet() && f.pager.scaleX == 1f && f.pager.scaleY == 1f
            }
            return overshoot to pageSquash
        }
        val (rightThumb, rightPage) = tapAndWatch(2, 1f)
        val (leftThumb, leftPage) = tapAndWatch(0, -1f)
        assertTrue("The thumb must overshoot to the right when moving right: $rightThumb", rightThumb > f.dp(1))
        assertTrue("and to the left when moving left: $leftThumb", leftThumb < -f.dp(1))
        assertTrue("The page must take a directional landing squeeze: $rightPage", rightPage < .999f && leftPage < .999f)
    }

    private class Fixture(val activity: SurfaceSandboxActivity, cooperative: Boolean) {
        fun dp(value: Int) = (value * activity.resources.displayMetrics.density).roundToInt()
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            setBackgroundColor(Color.WHITE)
            clipChildren = false
            clipToPadding = false
        }
        val slider = LumenSegmentScrubBar(activity, null)
        val pager = LumenInlinePager(activity)
        val root = FrameLayout(activity).apply { keepScreenOn = true; setBackgroundColor(Color.DKGRAY) }
        private val original = checkNotNull(activity.window.callback)
        private val controller = ElasticInteractionController(activity.window.decorView)
        var scrubStarts = 0
        var scrubEnds = 0
        val scrubPositions = ArrayList<Float>()
        val commits = ArrayList<Int>()
        private var settledByScrub = false

        init {
            activity.session.close()
            slider.tag = if (cooperative) ElasticInteractionController.COOPERATIVE_TAG
            else ElasticInteractionController.EXCLUDED_TAG
            slider.configure(
                labels = listOf("A", "B", "C"),
                colors = NavigationBarColors(text = Color.GRAY, selectedText = Color.BLUE, highlight = Color.BLUE),
                thumbBackground = ColorDrawable(Color.LTGRAY),
                trackBackground = ColorDrawable(Color.WHITE),
                selectedIndex = 0
            ) { index ->
                commits += index
                if (settledByScrub) settledByScrub = false else pager.selectPage(index)
            }
            slider.onScrubStart = { scrubStarts++; pager.beginScrub() }
            slider.onScrub = LumenSegmentScrubBar.OnScrubListener { scrubPositions += it; pager.scrubTo(it) }
            slider.onScrubEnd = { _, velocity -> scrubEnds++; settledByScrub = true; pager.endScrub(velocity) }
            pager.onPageSelected = { slider.setSelectedIndex(it) }
            card.addView(slider, LinearLayout.LayoutParams(-1, dp(56)))
            repeat(3) { index ->
                pager.addView(TextView(activity).apply { text = "Page $index"; setBackgroundColor(Color.GREEN) },
                    FrameLayout.LayoutParams(-1, -1))
            }
            root.addView(card, FrameLayout.LayoutParams(-1, -2).apply { setMargins(dp(16), dp(16), dp(16), 0) })
            root.addView(pager, FrameLayout.LayoutParams(-1, dp(200)).apply { topMargin = dp(180) })
            activity.setContentView(root)
            activity.window.callback = object : Window.Callback by original {
                override fun dispatchTouchEvent(event: MotionEvent): Boolean =
                    controller.dispatch(event) { original.dispatchTouchEvent(it) }
            }
        }

        fun sliderSelected(): Int = commits.lastOrNull() ?: 0

        fun sliderQuiet(): Boolean {
            val thumb = slider.getChildAt(0)
            return slider.translationX == 0f && slider.translationY == 0f && thumb.scaleX == 1f && thumb.scaleY == 1f
        }

        private fun point(x: Float, y: Float): FloatArray {
            val location = IntArray(2)
            slider.getLocationOnScreen(location)
            return floatArrayOf(location[0] + x, location[1] + y)
        }

        private fun send(down: Long, step: Int, action: Int, x: Float, y: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { InstrumentationRegistry.getInstrumentation().sendPointerSync(event) } finally { event.recycle() }
        }

        /** Press on the selected thumb, optionally hold, then drag horizontally. */
        fun drag(from: Float, to: Float, hold: Long) {
            val start = point(slider.width / 6f + from, slider.height / 2f)
            val down = SystemClock.uptimeMillis()
            send(down, 0, MotionEvent.ACTION_DOWN, start[0], start[1])
            if (hold > 0L) SystemClock.sleep(hold)
            for (step in 1..10) {
                send(down, step, MotionEvent.ACTION_MOVE, start[0] + (to - from) * step / 10f, start[1])
                SystemClock.sleep(16)
            }
            send(down, 11, MotionEvent.ACTION_UP, start[0] + (to - from), start[1])
        }

        fun tap(index: Int) {
            val slot = slider.width / 3f
            val center = point(slot * (index + .5f), slider.height / 2f)
            val down = SystemClock.uptimeMillis()
            send(down, 0, MotionEvent.ACTION_DOWN, center[0], center[1])
            send(down, 1, MotionEvent.ACTION_UP, center[0], center[1])
        }

        fun close() {
            activity.window.callback = original
            controller.dispose()
            slider.onScrub = null
            slider.onScrubStart = null
            slider.onScrubEnd = null
        }
    }

    private fun withFixture(cooperative: Boolean = true, test: (Fixture) -> Unit) {
        ActivityScenario.launch(SurfaceSandboxActivity::class.java).use { scenario ->
            lateinit var f: Fixture
            scenario.onActivity { f = Fixture(it, cooperative) }
            try {
                f.frames("Attach and lay out the slider") {
                    f.root.hasWindowFocus() && f.slider.width > 0 && f.pager.width > 0 && !f.root.isLayoutRequested
                }
                test(f)
            } finally { main { f.close() } }
        }
    }

    private fun Fixture.frames(message: String, start: () -> Unit = {}, sample: () -> Boolean) =
        FrameWatch(root, start, sample).use { it.await(message) }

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
