package com.lumen.coacervation.sample

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Dialog
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.BackEventCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.lumen.coacervation.engine.host.LumenActivityDelegate
import com.lumen.coacervation.engine.interaction.ElasticInteractionController
import com.lumen.coacervation.engine.model.LumenPalette
import com.lumen.coacervation.engine.motion.modal.LumenModalPresenter
import com.lumen.coacervation.engine.motion.modal.ModalAnchorStyle
import com.lumen.coacervation.engine.motion.morph.ContainerMorphHost
import com.lumen.coacervation.engine.motion.morph.ContainerMorphLauncher
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class ReturnRecoilIntegrationTest {
    @get:Rule val hardwareOutput = HardwareOutputRule()

    @Test fun activityCloseSqueezesTheCenteredEntryWithoutDelayingFinishOrCancellingAlpha() {
        withSource(centered = true) { source ->
            withDetail(source) { visit, host ->
                val trace = main {
                    Trace(source, inwardTravel(source, host), expectSymmetry = true) { visit.activity!!.isFinishing }
                }
                var alpha: AlphaRun? = null
                watch {
                    trace.sample()
                    trace.settled && alpha?.ends == 1 && visit.destroyed.count == 0L
                }.use { frames ->
                    main {
                        alpha = AlphaRun(source)
                        val dispatcher = visit.activity!!.onBackPressedDispatcher
                        dispatcher.onBackPressed()
                        dispatcher.onBackPressed()
                    }
                    frames.await("Activity close did not finish and return the entry to its baseline")
                }
                main {
                    trace.assertSqueeze()
                    checkNotNull(alpha).assertCompleted()
                    assertEquals(1, visit.destroyCount)
                    assertEquals(0, source.clicks)
                }
                assertStable(source, source.baseX, source.baseY)
            }
        }
    }

    @Test fun ordinaryBottomRightPanelSqueezesOnceAndKeepsTheExistingAlphaAnimator() =
        panelSqueeze(ModalAnchorStyle.CONTAINER)

    @Test fun topBubblePanelSqueezesItsRealImageAnchorAndRunsAlongsideAlpha() =
        panelSqueeze(ModalAnchorStyle.BUBBLE)

    @Test fun cancelledPredictiveBackNeverSqueezesTheActivityEntry() {
        withSource { source ->
            withDetail(source) { visit, host ->
                val trace = main { Trace(source, inwardTravel(source, host)) { false } }
                var cancelled = false
                var expandedFrames = 0
                watch {
                    trace.sample()
                    expandedFrames = if (cancelled && host.expansion >= .999f) expandedFrames + 1 else 0
                    expandedFrames >= QUIET_FRAMES
                }.use { frames ->
                    main {
                        visit.activity!!.onBackPressedDispatcher.apply {
                            dispatchOnBackStarted(BackEventCompat(0f, 100f, 0f, BackEventCompat.EDGE_LEFT))
                            dispatchOnBackProgressed(BackEventCompat(40f, 100f, .3f, BackEventCompat.EDGE_LEFT))
                        }
                        assertTrue("The public dispatcher must reach predictive morph", host.expansion < .99f)
                    }
                    awaitFrameCount(2)
                    main {
                        visit.activity!!.onBackPressedDispatcher.dispatchOnBackProgressed(
                            BackEventCompat(80f, 100f, .65f, BackEventCompat.EDGE_LEFT))
                    }
                    awaitFrameCount(2)
                    main {
                        visit.activity!!.onBackPressedDispatcher.dispatchOnBackCancelled()
                        cancelled = true
                    }
                    frames.await("Cancelled predictive back did not return to expanded")
                }
                main {
                    assertEquals("Cancellation must not deform any source edge: ${trace.describe()}", 0f, trace.peak, EPSILON)
                    assertFalse(visit.activity!!.isFinishing)
                    assertEquals(0, visit.destroyCount)
                    assertEquals(source.baseX, source.anchor.translationX, EPSILON)
                    assertEquals(source.baseY, source.anchor.translationY, EPSILON)
                    assertEquals(1f, source.anchor.scaleX, SCALE_EPSILON)
                    assertEquals(1f, source.anchor.scaleY, SCALE_EPSILON)
                }
            }
        }
    }

    @Test fun pressingASqueezedAnchorInAParentCardContinuouslyTransfersTheOriginalTransformLease() {
        withPanel(ModalAnchorStyle.CONTAINER, wrapped = true) { source, panel ->
            val elastic = main { ElasticInteractionController(source.root) }
            val touch = main { TouchStream(source, elastic) }
            var grabbed: Transform? = null
            var pressedFrames = 0
            var observedPressUpdate = false
            try {
                watch {
                    val before = grabbed
                    if (before == null) {
                        val current = source.transform()
                        val deepSqueeze = minOf(current.scaleX, current.scaleY) < .975f
                        val anisotropic = abs(current.scaleX - current.scaleY) > .002f
                        if (!panel.dialog.isShowing && source.root.hasWindowFocus() && deepSqueeze && anisotropic) {
                            touch.send(MotionEvent.ACTION_DOWN)
                            assertTrue("DOWN must reach the native anchor inside the card", source.anchor.isPressed)
                            current.assertMatches("DOWN must preserve all four squeezed transforms", source.transform())
                            grabbed = current
                        }
                    } else {
                        // A watcher may run before the press animator's first tick.
                        if (pressedFrames == 0 || !observedPressUpdate) {
                            assertNoPressScaleSnap("X", before.scaleX, source.anchor.scaleX)
                            assertNoPressScaleSnap("Y", before.scaleY, source.anchor.scaleY)
                            observedPressUpdate = abs(source.anchor.scaleX - before.scaleX) > SCALE_EPSILON ||
                                abs(source.anchor.scaleY - before.scaleY) > SCALE_EPSILON
                        }
                        pressedFrames++
                    }
                    pressedFrames >= 3 && observedPressUpdate
                }.use { frames ->
                    main { panel.dismiss() }
                    frames.await("The press controller did not continuously acquire a deep anisotropic squeeze")
                }
                main { touch.send(MotionEvent.ACTION_CANCEL) }
                awaitFrames("ACTION_CANCEL did not restore the earliest pre-squeeze transform lease") {
                    source.displacement() <= EPSILON &&
                        abs(source.anchor.scaleX - 1f) <= SCALE_EPSILON &&
                        abs(source.anchor.scaleY - 1f) <= SCALE_EPSILON
                }
                main {
                    assertFalse(source.anchor.isPressed)
                    Transform(source.baseX, source.baseY, 1f, 1f).assertMatches(
                        "CANCEL must restore the original baseline, not the grabbed squeeze", source.transform())
                    assertEquals(0, source.clicks)
                }
                assertStable(source, source.baseX, source.baseY)
                main {
                    elastic.clear()
                    touch.send(MotionEvent.ACTION_DOWN)
                    touch.send(MotionEvent.ACTION_UP)
                }
                awaitFrames("The native click was lost after squeeze lease handoff") { source.clicks == 1 }
                main { elastic.clear(); assertEquals(1, source.clicks) }
            } finally { main { elastic.dispose() } }
        }
    }

    @Test fun pressingDuringSqueezeDoesNotRestoreAForeignScaleAnimationsOldBaseline() {
        withPanel(ModalAnchorStyle.CONTAINER) { source, panel ->
            val elastic = main { ElasticInteractionController(source.root) }
            val touch = main { TouchStream(source, elastic) }
            var scaling = false
            var scaleEnds = 0
            var scaleCancels = 0
            var pressed = false
            var stableFrames = 0
            try {
                watch {
                    if (!scaling && !panel.dialog.isShowing && source.displacement() > source.motionThreshold) {
                        scaling = true
                        source.anchor.animate().scaleX(.9f).scaleY(.9f).setDuration(32L)
                            .setListener(object : AnimatorListenerAdapter() {
                                override fun onAnimationCancel(animation: Animator) { scaleCancels++ }
                                override fun onAnimationEnd(animation: Animator) { scaleEnds++ }
                            }).start()
                    }
                    assertEquals("The squeeze driver must yield to the foreign scale animator", 0, scaleCancels)
                    if (!pressed && scaleEnds == 1 && source.root.hasWindowFocus()) {
                        assertEquals(.9f, source.anchor.scaleX, SCALE_EPSILON)
                        assertEquals(.9f, source.anchor.scaleY, SCALE_EPSILON)
                        // Subsequent native press animations must not reuse the foreign animator's listener.
                        source.anchor.animate().setListener(null)
                        touch.send(MotionEvent.ACTION_DOWN)
                        touch.send(MotionEvent.ACTION_CANCEL)
                        elastic.clear()
                        pressed = true
                    }
                    if (pressed) {
                        assertEquals("Old callbacks must not restore scaleX to 1", .9f, source.anchor.scaleX, SCALE_EPSILON)
                        assertEquals("Old callbacks must not restore scaleY to 1", .9f, source.anchor.scaleY, SCALE_EPSILON)
                        // .9 is intentionally deformed relative to the original baseline; only still-owned
                        // translations should be restored when the driver yields its scales.
                        assertEquals(source.baseX, source.anchor.translationX, EPSILON)
                        assertEquals(source.baseY, source.anchor.translationY, EPSILON)
                        stableFrames++
                    }
                    stableFrames >= QUIET_FRAMES
                }.use { frames ->
                    main { panel.dismiss() }
                    frames.await("A scale-only animator was overwritten during squeeze handoff")
                }
                main { assertTrue(pressed); assertEquals(1, scaleEnds); assertEquals(0, source.clicks) }
            } finally { main { elastic.dispose() } }
        }
    }

    @Test fun externalTranslationAnimatorRestoresOnlyOwnedScalesWithoutRevivingSqueeze() =
        takeover(detach = false)

    @Test fun detachingAndReattachingAnAnchorDoesNotReviveItsOldSqueeze() =
        takeover(detach = true)

    private fun panelSqueeze(style: ModalAnchorStyle) {
        withPanel(style) { source, panel ->
            val trace = main {
                val travel = inwardTravel(source, panel.container)
                if (style == ModalAnchorStyle.CONTAINER) {
                    assertTrue("Bottom-right fixture must have greater left/top inward travel: $travel",
                        travel.left > travel.right && travel.top > travel.bottom)
                } else {
                    assertTrue("Top bubble fixture must exercise the opposite vertical edge share: $travel",
                        travel.bottom > travel.top)
                }
                Trace(source, travel) { !panel.dialog.isShowing }
            }
            var alpha: AlphaRun? = null
            watch {
                trace.sample()
                // The bubble icon proxy owns alpha until its window has gone away.
                if (style == ModalAnchorStyle.BUBBLE && !panel.dialog.isShowing &&
                    source.displacement() > source.motionThreshold && alpha == null) {
                    alpha = AlphaRun(source)
                }
                trace.settled && alpha?.ends == 1
            }.use { frames ->
                main {
                    if (style == ModalAnchorStyle.CONTAINER) alpha = AlphaRun(source)
                    panel.dismiss()
                    panel.presenter.dismiss(panel.dialog, panel.container) { panel.duplicateCloses++ }
                }
                frames.await("$style did not squeeze and settle its real anchor")
            }
            main {
                trace.assertSqueeze()
                checkNotNull(alpha).assertCompleted()
                assertEquals("Only the first close callback may run", 1, panel.closes)
                assertEquals(0, panel.duplicateCloses)
                assertFalse(panel.dialog.isShowing)
                assertEquals(0, source.clicks)
            }
            assertStable(source, source.baseX, source.baseY)
        }
    }

    private fun takeover(detach: Boolean) {
        withPanel(if (detach) ModalAnchorStyle.BUBBLE else ModalAnchorStyle.CONTAINER) { source, panel ->
            val foreignX = source.baseX + source.dp(31)
            val foreignY = source.baseY + source.dp(19)
            var transferred = false
            var translationEnds = 0
            var translationCancels = 0
            var protectedFrames = 0
            watch {
                if (!transferred && !panel.dialog.isShowing && source.displacement() > source.motionThreshold) {
                    if (detach) {
                        val params = source.anchor.layoutParams
                        source.root.removeView(source.anchor)
                        assertFalse(source.anchor.isAttachedToWindow)
                        Transform(source.baseX, source.baseY, 1f, 1f).assertMatches(
                            "Detach must release all four borrowed transforms", source.transform())
                        source.anchor.translationX = foreignX
                        source.anchor.translationY = foreignY
                        source.root.addView(source.anchor, params)
                    } else {
                        source.anchor.animate().translationX(foreignX).translationY(foreignY).setDuration(64L)
                            .setListener(object : AnimatorListenerAdapter() {
                                override fun onAnimationCancel(animation: Animator) { translationCancels++ }
                                override fun onAnimationEnd(animation: Animator) { translationEnds++ }
                            }).start()
                    }
                    transferred = true
                } else if (transferred && (detach || translationEnds == 1)) {
                    assertEquals("Old squeeze overwrote the new X owner", foreignX, source.anchor.translationX, EPSILON)
                    assertEquals("Old squeeze overwrote the new Y owner", foreignY, source.anchor.translationY, EPSILON)
                    assertEquals("Yield must restore only the still-owned scaleX", 1f, source.anchor.scaleX, SCALE_EPSILON)
                    assertEquals("Yield must restore only the still-owned scaleY", 1f, source.anchor.scaleY, SCALE_EPSILON)
                    if (source.anchor.isAttachedToWindow && source.anchor.isLaidOut) protectedFrames++
                }
                assertEquals("The foreign translation animator must not be cancelled", 0, translationCancels)
                protectedFrames >= QUIET_FRAMES
            }.use { frames ->
                main { panel.dismiss() }
                frames.await("No observable squeeze/ownership transfer (detach=$detach)")
            }
            main {
                if (!detach) assertEquals(1, translationEnds)
                assertEquals(1, panel.closes)
                assertEquals(0, source.clicks)
            }
        }
    }

    private fun withSource(bubble: Boolean = false, bottomRight: Boolean = false, wrapped: Boolean = false,
                           centered: Boolean = false, block: (Source) -> Unit) {
        ActivityScenario.launch(SurfaceSandboxActivity::class.java).use { scenario ->
            lateinit var source: Source
            scenario.onActivity { activity ->
                assertTrue("These motion tests require enabled system animations", ValueAnimator.areAnimatorsEnabled())
                activity.binding.close()
                activity.session.close()
                source = Source(activity, bubble, bottomRight, wrapped, centered)
            }
            try {
                awaitFrames("Source did not attach, lay out and gain focus") {
                    source.root.hasWindowFocus() && source.anchor.isAttachedToWindow &&
                        source.anchor.isLaidOut && !source.anchor.isLayoutRequested && source.anchor.isShown
                }
                block(source)
            } finally {
                main {
                    ContainerMorphLauncher.clear(DetailActivity::class.java, source.anchor)
                    source.anchor.animate().setListener(null).setUpdateListener(null).cancel()
                    source.root.removeAllViews()
                }
            }
        }
    }

    private fun withDetail(source: Source, block: (DetailVisit, ContainerMorphHost) -> Unit) {
        val visit = DetailVisit()
        try {
            main {
                source.captureOriginalScreenRect()
                DetailActivity.open(source.activity, source.anchor, source.anchor as TextView)
            }
            await(visit.resumed, "Transparent DetailActivity did not resume")
            val host = main {
                val content = visit.activity!!.findViewById<ViewGroup>(android.R.id.content)
                content.getChildAt(0) as ContainerMorphHost
            }
            var expandedFrames = 0
            awaitFrames("DetailActivity did not finish entering") {
                expandedFrames = if (host.isAttachedToWindow && host.expansion >= .999f) expandedFrames + 1 else 0
                expandedFrames >= 3
            }
            main { assertTrue("The source must remain visible below the transparent Activity", source.anchor.isShown) }
            block(visit, host)
        } finally {
            main {
                ContainerMorphLauncher.clear(DetailActivity::class.java, source.anchor)
                visit.activity?.let { if (!it.isFinishing && !it.isDestroyed) it.finish() }
            }
            try {
                if (main { visit.activity != null }) await(visit.destroyed, "DetailActivity did not destroy during cleanup")
            } finally { visit.close() }
        }
    }

    private fun withPanel(style: ModalAnchorStyle, wrapped: Boolean = false, block: (Source, Panel) -> Unit) {
        withSource(bubble = style == ModalAnchorStyle.BUBBLE, bottomRight = style == ModalAnchorStyle.CONTAINER,
            wrapped = wrapped) { source ->
            val panel = main { Panel(source) }
            try {
                var sourceFrames = 0
                awaitFrames("Material preparation did not leave a stable source layout") {
                    sourceFrames = if (!source.root.isLayoutRequested && !source.anchor.isLayoutRequested)
                        sourceFrames + 1 else 0
                    sourceFrames >= 3
                }
                main {
                    source.captureOriginalScreenRect()
                    panel.presenter.present(panel.dialog, panel.container, anchor = source.anchor,
                        anchorStyle = style, onExpanded = { panel.expanded.countDown() })
                }
                await(panel.expanded, "$style did not finish entering")
                var panelFrames = 0
                awaitFrames("$style did not reach a stable expanded layout") {
                    panelFrames = if (panel.container.isAttachedToWindow && panel.container.isLaidOut &&
                        !panel.container.isLayoutRequested && !source.anchor.isLayoutRequested) panelFrames + 1 else 0
                    panelFrames >= 3
                }
                block(source, panel)
            } finally {
                main {
                    panel.presenter.onDestroy()
                    panel.dialog.dismiss()
                    panel.material.onDestroy()
                }
            }
        }
    }

    private class Source(val activity: SurfaceSandboxActivity, bubble: Boolean, bottomRight: Boolean,
                         wrapped: Boolean, centered: Boolean) {
        private val density = activity.resources.displayMetrics.density
        val baseX = if (centered) 0f else 7f * density
        val baseY = if (centered) 0f else -5f * density
        val motionThreshold = .15f * density
        lateinit var originalScreenRect: RectF
            private set
        var clicks = 0
        val root = FrameLayout(activity).apply {
            tag = ElasticInteractionController.CONTAINER_TAG
            setBackgroundColor(Color.WHITE)
        }
        val anchor: View = if (bubble) ImageView(activity).apply {
            setImageDrawable(ColorDrawable(Color.BLUE))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
        } else TextView(activity).apply {
            text = "全屏页"
            gravity = Gravity.CENTER
            setTextColor(Color.BLACK)
            setBackgroundColor(Color.LTGRAY)
        }

        init {
            anchor.translationX = baseX
            anchor.translationY = baseY
            anchor.alpha = BASE_ALPHA
            anchor.setOnClickListener { clicks++ }
            val placement = FrameLayout.LayoutParams(dp(if (bubble) 48 else 144), dp(64)).apply {
                gravity = when {
                    centered -> Gravity.CENTER
                    bottomRight -> Gravity.BOTTOM or Gravity.RIGHT
                    else -> Gravity.TOP or Gravity.LEFT
                }
                if (!centered) setMargins(dp(24), dp(64), dp(32), dp(64))
            }
            if (wrapped) {
                val card = FrameLayout(activity).apply { setBackgroundColor(Color.DKGRAY) }
                card.addView(anchor, FrameLayout.LayoutParams(dp(144), dp(64)))
                card.addView(View(activity), FrameLayout.LayoutParams(dp(8), dp(8)))
                root.addView(card, placement)
            } else root.addView(anchor, placement)
            activity.setContentView(root)
        }

        fun dp(value: Int): Int = (value * density).roundToInt()
        fun transform() = Transform(anchor.translationX, anchor.translationY, anchor.scaleX, anchor.scaleY)

        fun captureOriginalScreenRect() {
            Transform(baseX, baseY, 1f, 1f).assertMatches("Capture the original unscaled source", transform())
            val location = IntArray(2)
            anchor.getLocationOnScreen(location)
            originalScreenRect = RectF(location[0].toFloat(), location[1].toFloat(),
                location[0] + anchor.width.toFloat(), location[1] + anchor.height.toFloat())
        }

        fun inwardEdges(): InwardEdges {
            val dx = anchor.translationX - baseX
            val dy = anchor.translationY - baseY
            return InwardEdges(
                left = dx + anchor.pivotX * (1f - anchor.scaleX),
                right = -dx + (anchor.width - anchor.pivotX) * (1f - anchor.scaleX),
                top = dy + anchor.pivotY * (1f - anchor.scaleY),
                bottom = -dy + (anchor.height - anchor.pivotY) * (1f - anchor.scaleY))
        }

        fun displacement(): Float = inwardEdges().maxAbs
    }

    private data class Transform(val x: Float, val y: Float, val scaleX: Float, val scaleY: Float) {
        fun assertMatches(message: String, actual: Transform) {
            assertEquals("$message: translationX", x, actual.x, EPSILON)
            assertEquals("$message: translationY", y, actual.y, EPSILON)
            assertEquals("$message: scaleX", scaleX, actual.scaleX, SCALE_EPSILON)
            assertEquals("$message: scaleY", scaleY, actual.scaleY, SCALE_EPSILON)
        }
    }

    private data class InwardEdges(val left: Float, val right: Float, val top: Float, val bottom: Float) {
        val horizontal get() = left + right
        val vertical get() = top + bottom
        val maxAbs get() = maxOf(abs(left), abs(right), abs(top), abs(bottom))
        val isFinite get() = left.isFinite() && right.isFinite() && top.isFinite() && bottom.isFinite()
    }

    private data class SqueezeFrame(val edges: InwardEdges, val scaleX: Float, val scaleY: Float)

    private class Panel(source: Source) {
        val material = LumenActivityDelegate(source.activity, { LumenPalette.neutral(false) })
        val presenter: LumenModalPresenter
        val dialog = Dialog(source.activity)
        val container: LinearLayout
        val expanded = CountDownLatch(1)
        var closes = 0
        var duplicateCloses = 0

        init {
            material.prepare()
            assertTrue(material.bindRoot(source.root))
            material.onStart()
            presenter = LumenModalPresenter(source.activity, material)
            container = presenter.createContainer().apply {
                addView(TextView(source.activity).apply { text = "全屏页"; setTextColor(Color.BLACK) })
                addView(TextView(source.activity).apply { text = "Return recoil"; setTextColor(Color.BLACK) },
                    LinearLayout.LayoutParams(-1, source.dp(88)))
            }
        }

        fun dismiss() { presenter.dismiss(dialog, container) { closes++ } }
    }

    private inner class DetailVisit : AutoCloseable {
        var activity: DetailActivity? = null
        val resumed = CountDownLatch(1)
        val destroyed = CountDownLatch(1)
        var destroyCount = 0
        private val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        private val listener = ActivityLifecycleCallback { candidate, stage ->
            if (candidate is DetailActivity && (activity == null || activity === candidate)) {
                activity = candidate
                if (stage == Stage.RESUMED) resumed.countDown()
                if (stage == Stage.DESTROYED) { destroyCount++; destroyed.countDown() }
            }
        }
        init { main { monitor.addLifecycleCallback(listener) } }
        override fun close() { main { monitor.removeLifecycleCallback(listener) } }
    }

    private class AlphaRun(private val source: Source) {
        var ends = 0
        private var cancels = 0
        private var minMovingAlpha = Float.POSITIVE_INFINITY
        private var maxMovingAlpha = Float.NEGATIVE_INFINITY

        init {
            source.anchor.animate().alpha(FINAL_ALPHA).setDuration(1200L).setInterpolator(LinearInterpolator())
                .setUpdateListener {
                    if (source.displacement() > source.motionThreshold) {
                        minMovingAlpha = minOf(minMovingAlpha, source.anchor.alpha)
                        maxMovingAlpha = maxOf(maxMovingAlpha, source.anchor.alpha)
                    }
                }.setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationCancel(animation: Animator) { cancels++ }
                    override fun onAnimationEnd(animation: Animator) { ends++ }
                }).start()
        }

        fun assertCompleted() {
            assertEquals("Squeeze must not cancel the existing ViewPropertyAnimator", 0, cancels)
            assertEquals(1, ends)
            assertTrue("Alpha must change during nonzero four-edge deformation", maxMovingAlpha - minMovingAlpha > .001f)
            assertEquals(FINAL_ALPHA, source.anchor.alpha, EPSILON)
        }
    }

    private class Trace(private val source: Source, private val travel: InwardEdges,
                        private val expectSymmetry: Boolean = false, private val closed: () -> Boolean) {
        var peak = 0f
            private set
        private var peakFrame: SqueezeFrame? = null
        private var first: SqueezeFrame? = null
        private var frame = 0
        private var firstClosedFrame: Int? = null
        private var firstDeformationFrame: Int? = null
        private var blankClosedFrames = 0
        private var quietFrames = 0
        private var departures = 0
        private var closedWhileMoving = false
        private val pivotX = source.anchor.pivotX
        private val pivotY = source.anchor.pivotY
        val settled get() = first != null && quietFrames >= QUIET_FRAMES

        fun sample() {
            frame++
            val edges = source.inwardEdges()
            val distance = edges.maxAbs
            val current = SqueezeFrame(edges, source.anchor.scaleX, source.anchor.scaleY)
            val isClosed = closed()
            assertTrue("Squeeze edges/scales must remain finite", edges.isFinite &&
                current.scaleX.isFinite() && current.scaleY.isFinite())
            assertEquals("Squeeze must not change pivotX", pivotX, source.anchor.pivotX, EPSILON)
            assertEquals("Squeeze must not change pivotY", pivotY, source.anchor.pivotY, EPSILON)
            if (isClosed && firstClosedFrame == null) firstClosedFrame = frame
            if (distance > peak) { peak = distance; peakFrame = current }
            if (distance > source.motionThreshold) {
                if (first == null) {
                    first = current
                    firstDeformationFrame = frame
                    departures++
                    assertInwardSqueeze("first", current)
                } else if (settled) departures++
                if (isClosed) closedWhileMoving = true
            }
            if (firstClosedFrame != null && firstDeformationFrame == null) {
                blankClosedFrames++
                assertTrue("The spring must immediately join close, not wait for dismiss/source draw: ${describe()}",
                    blankClosedFrames <= MAX_CLOSE_GAP_FRAMES)
            }
            quietFrames = if (first != null && distance <= EPSILON &&
                abs(current.scaleX - 1f) <= SCALE_EPSILON && abs(current.scaleY - 1f) <= SCALE_EPSILON)
                quietFrames + 1 else 0
        }

        fun describe() = "travel=$travel, first=$first, peak=$peakFrame, departures=$departures, " +
            "closedFrame=$firstClosedFrame, deformationFrame=$firstDeformationFrame, blankClosedFrames=$blankClosedFrames"

        private fun assertInwardSqueeze(label: String, sample: SqueezeFrame) {
            val edges = sample.edges
            assertTrue("$label must compress at least one scale axis: ${describe()}",
                sample.scaleX < 1f || sample.scaleY < 1f)
            assertTrue("$label must start inward, not expand or translate the whole source: ${describe()}",
                edges.left >= -EPSILON && edges.right >= -EPSILON &&
                    edges.top >= -EPSILON && edges.bottom >= -EPSILON)
            assertAxisShares("$label left/right", edges.left, edges.right, travel.left, travel.right)
            assertAxisShares("$label top/bottom", edges.top, edges.bottom, travel.top, travel.bottom)
            if (expectSymmetry) {
                assertSymmetricAxis("$label left/right", edges.left, edges.right)
                assertSymmetricAxis("$label top/bottom", edges.top, edges.bottom)
            }
        }

        private fun assertAxisShares(label: String, near: Float, far: Float, nearTravel: Float, farTravel: Float) {
            val totalTravel = nearTravel + farTravel
            val totalSqueeze = near + far
            assertTrue("$label fixture needs inward edge travel: ${describe()}", totalTravel > EPSILON)
            assertTrue("$label must measurably squeeze, even without center translation: ${describe()}",
                totalSqueeze > EPSILON)
            // Compare per-axis shares, not X/Y magnitude: each scale axis can have its own amplitude.
            val tolerance = maxOf(EPSILON, totalSqueeze * EDGE_SHARE_TOLERANCE)
            assertEquals("$label near-edge share must follow its closing travel: ${describe()}",
                totalSqueeze * nearTravel / totalTravel, near, tolerance)
            assertEquals("$label far-edge share must follow its closing travel: ${describe()}",
                totalSqueeze * farTravel / totalTravel, far, tolerance)
        }

        private fun assertSymmetricAxis(label: String, near: Float, far: Float) {
            assertTrue("Centered $label must still squeeze both edges: ${describe()}", near > 0f && far > 0f)
            assertEquals("Centered $label must squeeze symmetrically: ${describe()}", .5f,
                near / (near + far), EDGE_SHARE_TOLERANCE)
        }

        fun assertSqueeze() {
            assertTrue("No measurable squeeze: ${describe()}", peak > source.motionThreshold)
            assertInwardSqueeze("first", checkNotNull(first))
            assertInwardSqueeze("peak", checkNotNull(peakFrame))
            if (expectSymmetry) {
                assertEquals("The Activity fixture must be horizontally centered in the actual expanded rect",
                    .5f, travel.left / travel.horizontal, CENTER_SHARE_TOLERANCE)
                assertEquals("The Activity fixture must be vertically centered in the actual expanded rect",
                    .5f, travel.top / travel.vertical, CENTER_SHARE_TOLERANCE)
            }
            assertNotNull("Close must be observed", firstClosedFrame)
            assertTrue("Close left too many motionless frames: ${describe()}", blankClosedFrames <= MAX_CLOSE_GAP_FRAMES)
            assertTrue("Closing must not wait for the squeeze spring to settle: ${describe()}", closedWhileMoving)
            assertEquals("Duplicate close must not restart squeeze", 1, departures)
            assertTrue("The source did not settle: ${describe()}", settled)
            assertEquals("All four edges must return to their original rectangle", 0f, source.displacement(), EPSILON)
            Transform(source.baseX, source.baseY, 1f, 1f).assertMatches("Settled squeeze", source.transform())
        }
    }

    private class TouchStream(private val source: Source, private val elastic: ElasticInteractionController) {
        private val location = IntArray(2)
        private val rootLocation = IntArray(2)
        private var downTime = 0L
        private var x = 0f
        private var y = 0f

        fun send(action: Int) {
            val now = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN) {
                downTime = now
                source.anchor.getLocationOnScreen(location)
                x = location[0] + source.anchor.width * .5f
                y = location[1] + source.anchor.height * .5f
            }
            val event = MotionEvent.obtain(downTime, now, action, x, y, 0)
            try {
                elastic.dispatch(event) { native ->
                    val local = MotionEvent.obtain(native)
                    source.root.getLocationOnScreen(rootLocation)
                    local.offsetLocation(-rootLocation[0].toFloat(), -rootLocation[1].toFloat())
                    try { source.root.dispatchTouchEvent(local) } finally { local.recycle() }
                }
            } finally { event.recycle() }
        }
    }

    private fun inwardTravel(source: Source, expanded: View): InwardEdges {
        val location = IntArray(2)
        expanded.getLocationOnScreen(location)
        val expandedRect = RectF(location[0].toFloat(), location[1].toFloat(),
            location[0] + expanded.width * expanded.scaleX, location[1] + expanded.height * expanded.scaleY)
        val original = source.originalScreenRect
        return InwardEdges(
            left = (original.left - expandedRect.left).coerceAtLeast(0f),
            right = (expandedRect.right - original.right).coerceAtLeast(0f),
            top = (original.top - expandedRect.top).coerceAtLeast(0f),
            bottom = (expandedRect.bottom - original.bottom).coerceAtLeast(0f))
    }

    private fun assertNoPressScaleSnap(axis: String, grabbed: Float, nextFrame: Float) {
        assertTrue("Pressed $axis scale must remain finite", nextFrame.isFinite())
        if (grabbed < .975f) {
            // A deep residual can continue inward, but cannot be discarded for the nominal .98 press scale.
            val halfwayToPress = grabbed + (.98f - grabbed) * .5f
            assertTrue("First pressed frame snapped $axis from $grabbed to $nextFrame instead of carrying the squeeze",
                nextFrame < halfwayToPress + SCALE_EPSILON)
        }
    }

    private fun assertStable(source: Source, x: Float, y: Float) {
        var frames = 0
        awaitFrames("Old frames changed the settled transform") {
            assertEquals(x, source.anchor.translationX, EPSILON)
            assertEquals(y, source.anchor.translationY, EPSILON)
            assertEquals(1f, source.anchor.scaleX, SCALE_EPSILON)
            assertEquals(1f, source.anchor.scaleY, SCALE_EPSILON)
            assertEquals("Settled source edges changed", 0f, source.displacement(), EPSILON)
            ++frames >= QUIET_FRAMES
        }
    }

    private fun awaitFrameCount(count: Int) {
        var frames = 0
        awaitFrames("No real frames arrived") { ++frames >= count }
    }

    private fun awaitFrames(message: String, condition: () -> Boolean) {
        watch(condition).use { it.await(message) }
    }

    private fun watch(condition: () -> Boolean): FrameWatch = main { FrameWatch(condition) }

    private inner class FrameWatch(private val condition: () -> Boolean) : Choreographer.FrameCallback, AutoCloseable {
        private val choreographer = Choreographer.getInstance()
        private val done = CountDownLatch(1)
        private var failure: Throwable? = null
        private var stopped = false
        init { choreographer.postFrameCallback(this) }

        override fun doFrame(frameTimeNanos: Long) {
            if (stopped) return
            try {
                if (condition()) { stopped = true; done.countDown() }
                else choreographer.postFrameCallback(this)
            } catch (error: Throwable) {
                failure = error
                stopped = true
                done.countDown()
            }
        }

        fun await(message: String) {
            await(done, message)
            failure?.let { throw it }
        }

        override fun close() {
            main { stopped = true; choreographer.removeFrameCallback(this) }
        }
    }

    private fun await(latch: CountDownLatch, message: String) {
        assertTrue(message, latch.await(20, TimeUnit.SECONDS))
    }

    private fun <T> main(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val result = AtomicReference<T>()
        val failure = AtomicReference<Throwable>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            try { result.set(block()) } catch (error: Throwable) { failure.set(error) }
        }
        failure.get()?.let { throw it }
        return result.get()
    }

    private companion object {
        const val BASE_ALPHA = .85f
        const val FINAL_ALPHA = .25f
        const val EPSILON = .02f
        const val SCALE_EPSILON = .0001f
        const val EDGE_SHARE_TOLERANCE = .06f
        const val CENTER_SHARE_TOLERANCE = .02f
        const val MAX_CLOSE_GAP_FRAMES = 2
        const val QUIET_FRAMES = 12
    }
}
