// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.sample

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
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
import com.lumen.coacervation.engine.motion.pager.LumenPageScrollView
import com.lumen.coacervation.engine.widget.LumenSegmentScrubBar
import com.lumen.coacervation.engine.widget.NavigationBarColors
import com.lumen.coacervation.sample.WindowRegressionCapture.main
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean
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
        f.framesDuring("The scrub must settle on the nearest segment", { arm -> f.drag(from = 0f, to = 1.45f * slot, hold = 0L, onDown = arm) }) {
            maxPage = maxOf(maxPage, f.pager.pagePosition)
            f.pager.isSettled && f.sliderQuiet()
        }
        main {
            assertEquals("Exactly one scrub", 1, f.scrubStarts)
            assertEquals(1, f.scrubEnds)
            assertTrue("The slider must report intermediate positions: ${f.scrubPositions}", f.scrubPositions.any { it in 0.1f..0.9f })
            // 拖到 1.45 段：页面必须跟着走（>0.5），又不能一路滑到下一页（<1.9）。
            // 上限留出余量：滑块内部按自己的 slotWidth 换算，与用例里的 width/3 有细微差别，实测峰值约 1.54。
            // 收到 1.7：既容忍映射差异，又仍然拦得住"一路滑到下一页"（2）。
            assertTrue("The page must follow the thumb, not jump at release: $maxPage", maxPage in 0.5f..1.7f)
            assertEquals(1, f.sliderSelected())
            assertEquals(1, f.pager.selectedPage)
            assertEquals(1f, f.pager.pagePosition, .0001f)
        }
    }

    @Test fun draggingAcrossTwoSegmentsKeepsSliderAndPageOnTheSameSegment() = withFixture { f ->
        val slot = f.slider.width / 3f
        f.framesDuring("A two-segment scrub must settle on the far segment",
            { arm -> f.drag(from = 0f, to = 2.3f * slot, hold = 0L, onDown = arm) }) {
            f.pager.isSettled && f.sliderQuiet()
        }
        main {
            assertEquals("The slider commits the nearest segment", 2, f.sliderSelected())
            assertEquals("and the page must land on the same one", 2, f.pager.selectedPage)
            assertEquals(2f, f.pager.pagePosition, .0001f)
        }
    }

    @Test fun aTapRightAfterAScrubStillSwitchesThePage() = withFixture { f ->
        val slot = f.slider.width / 3f
        f.framesDuring("The scrub must settle on the next segment", { arm -> f.drag(from = 0f, to = 1.4f * slot, hold = 240L, onDown = arm) }) {
            f.pager.isSettled && f.sliderQuiet()
        }
        main { assertEquals(1, f.pager.selectedPage) }
        f.framesDuring("A tap right after a page-switching scrub must switch again", { arm -> f.tap(2, onDown = arm) }) {
            f.pager.isSettled && f.sliderQuiet()
        }
        main {
            assertEquals("The tap must commit", 2, f.sliderSelected())
            assertEquals("and the page must follow", 2, f.pager.selectedPage)
        }
        // 拖回原段（没有提交回调）后点按，同样不能被吞掉。
        f.framesDuring("The scrub back to the same segment must settle", { arm -> f.drag(from = 0f, to = -slot * .3f, hold = 0L, onDown = arm) }) {
            f.pager.isSettled && f.sliderQuiet()
        }
        main { assertEquals(2, f.pager.selectedPage) }
        f.framesDuring("A tap after a same-segment scrub must switch", { arm -> f.tap(0, onDown = arm) }) {
            f.pager.isSettled && f.sliderQuiet()
        }
        main {
            assertEquals(0, f.sliderSelected())
            assertEquals(0, f.pager.selectedPage)
        }
    }

    @Test fun longPressDragOnACooperativeSliderDeformsTheCardWithoutCancellingTheScrub() = withFixture(cooperative = true) { f ->
        val slot = f.slider.width / 3f
        var deformed = 0f
        f.framesDuring("The cooperative drag must settle", { arm -> f.drag(from = 0f, to = 1.3f * slot, hold = 240L, onDown = arm) }) {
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
        f.framesDuring("The excluded drag must settle", { arm -> f.drag(from = 0f, to = 1.3f * slot, hold = 240L, onDown = arm) }) {
            deformed = maxOf(deformed, abs(f.card.scaleX - 1f) + abs(f.card.scaleY - 1f) + abs(f.card.translationX) / f.dp(1))
            f.pager.isSettled && f.sliderQuiet()
        }
        main {
            assertEquals("An excluded owner keeps the old behaviour: no card deformation", 0f, deformed, .0001f)
            assertEquals(1, f.sliderSelected())
        }
    }

    /**
     * 滑块嵌在滚动容器里：整段手势期间"禁止祖先拦截"必须真的成立，页面纵向滚动不得被触发。
     *
     * 缺陷形态：DOWN 只向直接父卡片请求禁止拦截；手势途中同级分页器 `beginScrub` → `clearGesture`
     * 放掉了卡片之上的整条链（滚动容器重新可拦截），而卡片仍是 true——补请求在卡片处早退，
     * 外层滚动容器在下一个 MOVE 抢走整段手势、页面开始纵向滚动。
     *
     * 夹具在 `onScrub` 里**显式**对滚动容器放行一次（见 Fixture），所以这条用例单独守住"逐层重立"：
     * 退化成只请求直接父节点时，外层滚动容器保持可拦截，在带纵向漂移的那个 MOVE 抢走手势，
     * 滑块只收到 CANCEL（`sliderSelected()` 回到 0、`scrubEnds` 由 cancelTouch 收尾）。
     */
    @Test fun aScrubInsideAScrollContainerNeverScrollsThePage() = withFixture(scrollable = true) { f ->
        val slot = f.slider.width / 3f
        // 横向先过 slop（滑块锁定为拖动），临近松手才带一点纵向漂移：滚动容器只有越过自己的纵向 slop 才会抢手势。
        f.framesDuring("The scrub inside a scroll container must settle",
            { arm -> f.drag(from = 0f, to = 1.3f * slot, hold = 240L, onDown = arm,
                drop = f.dp(12).toFloat(), dropFromStep = 9) }) {
            f.pager.isSettled && f.sliderQuiet()
        }
        main {
            assertEquals("The page must not scroll while the slider owns the gesture", 0, checkNotNull(f.scrollView).scrollY)
            assertEquals("Exactly one scrub", 1, f.scrubStarts)
            assertEquals("The scrub must end exactly once: a mid-gesture CANCEL would end it early", 1, f.scrubEnds)
            assertEquals("The slider must keep its own gesture", 1, f.sliderSelected())
            assertEquals(1, f.pager.selectedPage)
        }
    }

    @Test fun tappingASegmentSlidesTheThumbContinuouslyAndBouncesOnlyOnTheSlider() = withFixture { f ->
        val slot = f.slider.width / 3f
        val thumb = f.slider.getChildAt(0)
        fun tapAndWatch(index: Int): Triple<Float, Float, Boolean> {
            var minScale = 1f
            var pageSquash = 1f
            var intermediate = false
            val start = thumb.translationX
            val target = index * slot
            f.framesDuring("Tap on segment $index must land", { arm -> f.tap(index, onDown = arm) }) {
                val x = thumb.translationX
                minScale = minOf(minScale, thumb.scaleX)
                pageSquash = minOf(pageSquash, f.pager.scaleX)
                if (x > minOf(start, target) + f.dp(2) && x < maxOf(start, target) - f.dp(2)) intermediate = true
                f.pager.isSettled && f.sliderQuiet() && f.pager.scaleX == 1f && f.pager.scaleY == 1f
            }
            return Triple(minScale, pageSquash, intermediate)
        }
        val (rightScale, rightPage, rightContinuous) = tapAndWatch(2)
        val (leftScale, leftPage, leftContinuous) = tapAndWatch(0)
        assertTrue("The thumb must slide through intermediate positions when moving right", rightContinuous)
        assertTrue("and when moving left", leftContinuous)
        // 轻点没有按压缩放：横向压扁只可能来自落位弹动（方向由契约测试守住）。
        assertTrue("Landing must squash the thumb when moving right: $rightScale", rightScale < .99f)
        assertTrue("and when moving left: $leftScale", leftScale < .99f)
        assertEquals("The page itself must not bounce", 1f, rightPage, 1e-6f)
        assertEquals("The page itself must not bounce", 1f, leftPage, 1e-6f)
    }

    private class Fixture(val activity: SurfaceSandboxActivity, cooperative: Boolean, scrollable: Boolean = false) {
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
        /** 滚动祖先：缺这一层时"只请求直接父节点"的缺陷不显形（分页器放行的链上没有可拦截的滚动容器）。 */
        val scrollView: LumenPageScrollView? = if (scrollable) LumenPageScrollView(activity, {}, {}) else null
        private val original = checkNotNull(activity.window.callback)
        private val controller = ElasticInteractionController(activity.window.decorView)
        var scrubStarts = 0
        var scrubEnds = 0
        val scrubPositions = ArrayList<Float>()
        val commits = ArrayList<Int>()
        private var settledByScrub = false
        /** onScrub 里放行过一次高层祖先（只放行一次，避免每帧都扰动同一条链）。只在主线程读写。 */
        private var releasedAncestor = false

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
            slider.onScrub = LumenSegmentScrubBar.OnScrubListener { position ->
                scrubPositions += position
                pager.scrubTo(position)
                // 夹具**显式**放行一次高层祖先（滚动容器），让用例单独守住"逐层重立"这一条：
                // 只向直接父卡片补请求的写法会卡在"仍是 true"的卡片上早退，滚动容器保持可拦截，
                // 在下一个 MOVE 越过纵向 slop 时抢走整段手势、页面开始纵向滚动。
                // 放行与滑块收尾前那次逐层重立发生在**同一个事件、同一个主线程调用栈**里，
                // 没有任何 post / 帧回调夹在中间，因此不存在时序脆弱性。
                val scroll = scrollView
                if (scroll != null && !releasedAncestor) {
                    releasedAncestor = true
                    scroll.requestDisallowInterceptTouchEvent(false)
                }
            }
            slider.onScrubEnd = { _, velocity ->
                scrubEnds++
                settledByScrub = true
                pager.endScrub(velocity)
                slider.post { settledByScrub = false }
            }
            pager.onPageSelected = { slider.setSelectedIndex(it) }
            card.addView(slider, LinearLayout.LayoutParams(-1, dp(56)))
            repeat(3) { index ->
                pager.addView(TextView(activity).apply { text = "Page $index"; setBackgroundColor(Color.GREEN) },
                    FrameLayout.LayoutParams(-1, -1))
            }
            val scroll = scrollView
            if (scroll != null) {
                // root → 滚动容器 → 卡片（滑块）与分页器同级：分页器 beginScrub 放行的正是滚动容器这一层。
                val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                column.addView(card, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(16), dp(16), dp(16), 0) })
                column.addView(pager, LinearLayout.LayoutParams(-1, dp(200)).apply { topMargin = dp(16) })
                // 内容必须高过视口，滚动容器才真的滚得动；否则 scrollY 恒为 0，断言会假通过。
                column.addView(TextView(activity).apply { text = "Filler"; setBackgroundColor(Color.GRAY) },
                    LinearLayout.LayoutParams(-1, dp(900)))
                scroll.isFillViewport = true
                scroll.addView(column, ViewGroup.LayoutParams(-1, -2))
                root.addView(scroll, FrameLayout.LayoutParams(-1, -1))
            } else {
                root.addView(card, FrameLayout.LayoutParams(-1, -2).apply { setMargins(dp(16), dp(16), dp(16), 0) })
                root.addView(pager, FrameLayout.LayoutParams(-1, dp(200)).apply { topMargin = dp(180) })
            }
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

        /**
         * Press on the currently selected thumb, optionally hold, then drag horizontally.
         *
         * [drop] adds a vertical drift (px) per step, starting at [dropFromStep]: the slider locks its own
         * intent on the first slop-crossing MOVE (horizontal), while an ancestor scroll container only
         * steals the stream once its own vertical slop is crossed.
         */
        fun drag(from: Float, to: Float, hold: Long, onDown: () -> Unit = {}, drop: Float = 0f, dropFromStep: Int = 11) {
            val thumb = slider.getChildAt(0)
            val start = point(thumb.translationX + thumb.width / 2f + from, slider.height / 2f)
            val down = SystemClock.uptimeMillis()
            send(down, 0, MotionEvent.ACTION_DOWN, start[0], start[1])
            onDown()
            if (hold > 0L) SystemClock.sleep(hold)
            for (step in 1..10) {
                val dropped = (step - dropFromStep + 1).coerceAtLeast(0)
                send(down, step, MotionEvent.ACTION_MOVE, start[0] + (to - from) * step / 10f, start[1] + drop * dropped)
                SystemClock.sleep(16)
            }
            send(down, 11, MotionEvent.ACTION_UP, start[0] + (to - from),
                start[1] + drop * (11 - dropFromStep).coerceAtLeast(0))
        }

        fun tap(index: Int, onDown: () -> Unit = {}) {
            val slot = slider.width / 3f
            val center = point(slot * (index + .5f), slider.height / 2f)
            val down = SystemClock.uptimeMillis()
            send(down, 0, MotionEvent.ACTION_DOWN, center[0], center[1])
            onDown()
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

    private fun withFixture(cooperative: Boolean = true, scrollable: Boolean = false, test: (Fixture) -> Unit) {
        ActivityScenario.launch(SurfaceSandboxActivity::class.java).use { scenario ->
            var created: Fixture? = null
            scenario.onActivity { created = Fixture(it, cooperative, scrollable) }
            // 夹具没建成就在这里失败：finally 只会清理已经建好的那一个，不会用未初始化的字段盖住真实原因。
            val f = requireNotNull(created)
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

    /**
     * 帧采样在主线程；手势必须由测试线程注入（sendPointerSync 不能在主线程调用）。
     *
     * 采样从首个事件发出后开始，但**手势注入期间只采样、不收尾**：DOWN 之后、滑块还没动的那一帧，
     * 静止谓词同样为真，若此时就收尾，拖动过程中的峰值（页面跟随、卡片形变、落位压扁）一个都采不到，
     * 断言会在手势还没走完时提前执行。
     */
    private fun Fixture.framesDuring(message: String, gesture: (() -> Unit) -> Unit, sample: () -> Boolean) {
        val started = AtomicBoolean(false)
        val finished = AtomicBoolean(false)
        val watch = FrameWatch(root, {}, {
            when {
                !started.get() -> false
                !finished.get() -> { sample(); false }
                else -> sample()
            }
        })
        try {
            gesture { started.set(true) }
            finished.set(true)
            watch.await(message)
        } finally {
            watch.close()
        }
    }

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
        override fun close() {
            main {
                closed = true
                view.removeCallbacks(sampleDrawnFrame)
                if (observer.isAlive) observer.removeOnDrawListener(draw)
                failure?.let { throw it }
            }
        }
    }
}
