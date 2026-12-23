// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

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
import com.lumen.coacervation.engine.motion.LumenRecoil
import com.lumen.coacervation.engine.motion.LumenRecoilConfig
import com.lumen.coacervation.engine.motion.ReturnRecoilEdges
import com.lumen.coacervation.engine.motion.ReturnRecoilLanding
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
import kotlin.math.sign

@RunWith(AndroidJUnit4::class)
class ReturnRecoilIntegrationTest {
    @get:Rule val hardwareOutput = HardwareOutputRule()

    @Test fun activityCloseSqueezesTheCenteredEntryWithoutDelayingFinishOrCancellingAlpha() {
        withSource(centered = true) { source ->
            withDetail(source) { visit, host ->
                val trace = main {
                    val expandedTitle = findTitle(host, (source.anchor as TextView).text.toString())
                    assertNotNull("The destination must keep a title with the same text", expandedTitle)
                    Trace(source, inwardTravel(source, host),
                        expectedDrift = titleTravel(source, requireNotNull(expandedTitle)),
                        fading = { host.expansion <= .1f && host.expansion > 0f }) { visit.activity!!.isFinishing }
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

    @Test fun aStackedRowFloatsAndSqueezesWithoutTouchingItsNeighbours() {
        withPanel(ModalAnchorStyle.CONTAINER, stacked = true) { source, panel ->
            val trace = main {
                Trace(source, inwardTravel(source, panel.container),
                    expectedDrift = titleTravel(source, panel.container.getChildAt(0))) { !panel.dialog.isShowing }
            }
            watch {
                trace.sample()
                assertFalse("A row must never float or expand into its neighbour", source.overlapsSibling())
                trace.settled
            }.use { frames ->
                main { panel.dismiss() }
                frames.await("The stacked row did not squeeze and settle")
            }
            main {
                trace.assertSqueeze()
                assertFalse(source.overlapsSibling())
            }
            assertStable(source, source.baseX, source.baseY)
        }
    }

    @Test fun cancelledPredictiveBackRestoresEveryEdgeAndScaleWithoutFinishing() {
        withSource { source ->
            withDetail(source) { visit, host ->
                val trace = main { Trace(source, inwardTravel(source, host)) { false } }
                var cancelled = false
                var expandedFrames = 0
                watch {
                    trace.sample()
                    expandedFrames = if (cancelled && host.expansion >= .999f) expandedFrames + 1 else 0
                    expandedFrames >= QUIET_FRAMES && source.displacement() <= EPSILON &&
                        abs(source.anchor.scaleX - 1f) <= SCALE_EPSILON &&
                        abs(source.anchor.scaleY - 1f) <= SCALE_EPSILON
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
                    frames.await("Cancelled predictive back did not restore the entry and return to expanded")
                }
                main {
                    // 表面随手指溶解时入口提前让位；取消后按当前姿态回浮，不再追加落地冲量。
                    assertTrue("A cancelled gesture must still yield while the surface dissolves: ${trace.describe()}",
                        trace.peak > 0f)
                    assertFalse(visit.activity!!.isFinishing)
                    assertEquals(0, visit.destroyCount)
                    assertEquals("Cancellation must restore every source edge: ${trace.describe()}",
                        0f, source.displacement(), EPSILON)
                    assertEquals(source.baseX, source.anchor.translationX, EPSILON)
                    assertEquals(source.baseY, source.anchor.translationY, EPSILON)
                    assertEquals(1f, source.anchor.scaleX, SCALE_EPSILON)
                    assertEquals(1f, source.anchor.scaleY, SCALE_EPSILON)
                }
            }
        }
    }

    @Test fun disabledRecoilLeavesTheSourceUntouched() {
        LumenRecoilConfig.enabled = false
        try {
            withPanel(ModalAnchorStyle.CONTAINER) { source, panel ->
                var peak = 0f
                var closedFrames = 0
                watch {
                    peak = maxOf(peak, source.displacement())
                    closedFrames = if (!panel.dialog.isShowing && panel.closes == 1) closedFrames + 1 else 0
                    closedFrames >= QUIET_FRAMES
                }.use { frames ->
                    main { panel.dismiss() }
                    frames.await("The panel did not close with recoil disabled")
                }
                main {
                    assertEquals("Disabled recoil must not move the source: peak=$peak", 0f, peak, EPSILON)
                    assertEquals(1, panel.closes)
                    assertEquals(0, source.clicks)
                    Transform(source.baseX, source.baseY, 1f, 1f).assertMatches(
                        "Disabled recoil must leave the source at rest", source.transform())
                }
            }
        } finally {
            LumenRecoilConfig.reset()
        }
    }

    /**
     * 慢帧把收起动画一步送到底时，按压会在一帧里跨过整个窗口：姿态必须仍然分帧长出来，
     * 而且放手时把缺口按冲量补齐，落地深度不能比正常节奏浅。
     */
    @Test fun aPressThatJumpsTheWholeWindowStillBuildsUpFromRest() {
        val jumped = land(steps = 1)
        val gradual = land(steps = 2)
        assertTrue("A one-frame press must still build up: first=${jumped.first} peak=${jumped.peakFrame}",
            jumped.first in 1 until jumped.peakFrame)
        assertTrue("A two-step press must build up too: first=${gradual.first} peak=${gradual.peakFrame}",
            gradual.first in 1 until gradual.peakFrame)
        assertTrue("The jumped landing must not be shallower: jumped=${jumped.peak} gradual=${gradual.peak}",
            jumped.peak >= gradual.peak * .8f)
    }

    private data class LandingRun(val first: Int, val peakFrame: Int, val peak: Float)

    private fun land(steps: Int): LandingRun {
        var run = LandingRun(-1, -1, 0f)
        withSource { source ->
            val landing = ReturnRecoilLanding(ReturnRecoilEdges(bottom = source.dp(160).toFloat()), ReturnRecoilEdges())
            val session = main { requireNotNull(LumenRecoil.start(source.anchor, landing)) }
            var frame = 0
            var stage = 0
            var quiet = 0
            watch {
                frame++
                when {
                    stage == 0 && steps == 1 -> { session.press(1f); session.release(); stage = 3 }
                    stage == 0 -> { session.press(.5f); stage = 1 }
                    stage == 1 -> { session.press(1f); stage = 2 }
                    stage == 2 -> { session.release(); stage = 3 }
                }
                val distance = source.displacement()
                if (distance > source.motionThreshold && run.first < 0) run = run.copy(first = frame)
                if (distance > run.peak) run = run.copy(peak = distance, peakFrame = frame)
                quiet = if (distance <= EPSILON && abs(source.anchor.scaleX - 1f) <= SCALE_EPSILON) quiet + 1 else 0
                quiet >= QUIET_FRAMES
            }.use { frames ->
                frames.await("The landing did not build up and settle (steps=$steps)")
            }
            main {
                assertTrue("The landing must squeeze the control: peak=${run.peak}", run.peak > source.motionThreshold)
                assertEquals("The landing must settle back to rest", 0f, source.displacement(), EPSILON)
            }
        }
        return run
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
                        val deepSqueeze = minOf(current.scaleX, current.scaleY) < .985f
                        if (!panel.dialog.isShowing && source.root.hasWindowFocus() && deepSqueeze) {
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
                val expected = if (style == ModalAnchorStyle.BUBBLE) Travel(travel.left - travel.right, travel.top - travel.bottom)
                    else titleTravel(source, panel.container.getChildAt(0))
                Trace(source, travel, expectedDrift = expected) { !panel.dialog.isShowing }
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
            var settledFrames = 0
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
                    // 位移与回弹并行：别的写入者拿走的位移必须原样保留，弹簧只在收尾时归还自己仍持有的缩放。
                    assertEquals("Old squeeze overwrote the new X owner", foreignX, source.anchor.translationX, EPSILON)
                    assertEquals("Old squeeze overwrote the new Y owner", foreignY, source.anchor.translationY, EPSILON)
                    val scalesRestored = abs(source.anchor.scaleX - 1f) <= SCALE_EPSILON &&
                        abs(source.anchor.scaleY - 1f) <= SCALE_EPSILON
                    settledFrames = if (scalesRestored) settledFrames + 1 else 0
                }
                assertEquals("The foreign translation animator must not be cancelled", 0, translationCancels)
                transferred && settledFrames >= QUIET_FRAMES && panel.closes == 1
            }.use { frames ->
                main { panel.dismiss() }
                frames.await("Squeeze and ownership transfer did not settle (detach=$detach)")
            }
            main {
                if (!detach) assertEquals(1, translationEnds)
                assertEquals(foreignX, source.anchor.translationX, EPSILON)
                assertEquals(foreignY, source.anchor.translationY, EPSILON)
                assertEquals("Settling must restore only the still-owned scaleX", 1f, source.anchor.scaleX, SCALE_EPSILON)
                assertEquals("Settling must restore only the still-owned scaleY", 1f, source.anchor.scaleY, SCALE_EPSILON)
                assertEquals(1, panel.closes)
                assertEquals(0, source.clicks)
            }
        }
    }

    private fun withSource(bubble: Boolean = false, bottomRight: Boolean = false, wrapped: Boolean = false,
                           centered: Boolean = false, stacked: Boolean = false, block: (Source) -> Unit) {
        ActivityScenario.launch(SurfaceSandboxActivity::class.java).use { scenario ->
            lateinit var source: Source
            scenario.onActivity { activity ->
                assertTrue("These motion tests require enabled system animations", ValueAnimator.areAnimatorsEnabled())
                activity.binding.close()
                activity.session.close()
                source = Source(activity, bubble, bottomRight, wrapped, centered, stacked)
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

    private fun withPanel(style: ModalAnchorStyle, wrapped: Boolean = false, stacked: Boolean = false,
                          block: (Source, Panel) -> Unit) {
        withSource(bubble = style == ModalAnchorStyle.BUBBLE, bottomRight = style == ModalAnchorStyle.CONTAINER,
            wrapped = wrapped, stacked = stacked) { source ->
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
                         wrapped: Boolean, centered: Boolean, private val stacked: Boolean) {
        private val density = activity.resources.displayMetrics.density
        // 堆叠行必须和上下相邻行同列对位；基准平移只用于验证外部写入的位移，不能带进邻居间隙。
        val baseX = if (centered || stacked) 0f else 7f * density
        val baseY = if (centered || stacked) 0f else -5f * density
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
            if (stacked) {
                val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                fun neighbour(): TextView = TextView(activity).apply {
                    text = "相邻行"; setTextColor(Color.BLACK); setBackgroundColor(Color.GRAY)
                }
                column.addView(neighbour(), LinearLayout.LayoutParams(-1, dp(64)))
                column.addView(anchor, LinearLayout.LayoutParams(-1, dp(64)).apply { topMargin = dp(4) })
                column.addView(neighbour(), LinearLayout.LayoutParams(-1, dp(64)).apply { topMargin = dp(4) })
                root.addView(column, FrameLayout.LayoutParams(-1, -2).apply {
                    setMargins(dp(24), dp(120), dp(24), 0)
                })
            } else if (wrapped) {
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

        /** Where the control's center moved relative to its rest position: the landing drift. */
        fun centerShift(): Pair<Float, Float> = Pair(
            (anchor.translationX - baseX) + (anchor.width * .5f - anchor.pivotX) * (anchor.scaleX - 1f),
            (anchor.translationY - baseY) + (anchor.height * .5f - anchor.pivotY) * (anchor.scaleY - 1f))

        fun insideParent(): Boolean {
            // 基准位移以页面根为参照；行内父级可能和控件同宽（列布局），不能用它判越界。
            val location = IntArray(2)
            val parentLocation = IntArray(2)
            anchor.getLocationOnScreen(location)
            root.getLocationOnScreen(parentLocation)
            return location[0] >= parentLocation[0] - EPSILON && location[1] >= parentLocation[1] - EPSILON &&
                location[0] + anchor.width * anchor.scaleX <= parentLocation[0] + root.width + EPSILON &&
                location[1] + anchor.height * anchor.scaleY <= parentLocation[1] + root.height + EPSILON
        }

        fun overlapsSibling(): Boolean {
            val location = IntArray(2)
            val siblingLocation = IntArray(2)
            val parent = anchor.parent as ViewGroup
            anchor.getLocationOnScreen(location)
            val left = location[0]
            val top = location[1]
            val right = left + anchor.width * anchor.scaleX
            val bottom = top + anchor.height * anchor.scaleY
            for (index in 0 until parent.childCount) {
                val sibling = parent.getChildAt(index)
                if (sibling === anchor || sibling.visibility != View.VISIBLE) continue
                sibling.getLocationOnScreen(siblingLocation)
                val overlapX = minOf(right, (siblingLocation[0] + sibling.width).toFloat()) -
                    maxOf(left.toFloat(), siblingLocation[0].toFloat())
                val overlapY = minOf(bottom, (siblingLocation[1] + sibling.height).toFloat()) -
                    maxOf(top.toFloat(), siblingLocation[1].toFloat())
                if (overlapX > EPSILON && overlapY > EPSILON) return true
            }
            return false
        }

        /** Center displacement may combine the drift budget with half of the asymmetric squeeze. */
        val centerBudget: Float get() = minOf(12f * density, minOf(anchor.width, anchor.height) * .14f) +
            minOf(18f * density, minOf(anchor.width, anchor.height) * .12f) * .5f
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

    private data class Travel(val x: Float, val y: Float)

    private data class SqueezeFrame(val edges: InwardEdges, val scaleX: Float, val scaleY: Float,
                                   val shiftX: Float, val shiftY: Float)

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
                        private val expectedDrift: Travel = Travel(travel.left - travel.right, travel.top - travel.bottom),
                        private val fading: (() -> Boolean)? = null, private val closed: () -> Boolean) {
        var peak = 0f
            private set
        private var peakFrame = 0
        private var peakSqueeze = 0f
        private var peakDriftX = 0f
        private var peakDriftY = 0f
        private var first: SqueezeFrame? = null
        private var frame = 0
        private var firstClosedFrame: Int? = null
        private var firstMotionFrame: Int? = null
        private var firstFadeFrame: Int? = null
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
            val shift = source.centerShift()
            val distance = edges.maxAbs
            val current = SqueezeFrame(edges, source.anchor.scaleX, source.anchor.scaleY, shift.first, shift.second)
            val isClosed = closed()
            assertTrue("Squeeze edges/scales must remain finite", edges.isFinite &&
                current.scaleX.isFinite() && current.scaleY.isFinite() &&
                shift.first.isFinite() && shift.second.isFinite())
            assertEquals("Squeeze must not change pivotX", pivotX, source.anchor.pivotX, EPSILON)
            assertEquals("Squeeze must not change pivotY", pivotY, source.anchor.pivotY, EPSILON)
            assertTrue("The control must stay inside the page root: ${describe()}", source.insideParent())
            if (isClosed && firstClosedFrame == null) firstClosedFrame = frame
            if (fading?.invoke() == true && firstFadeFrame == null) firstFadeFrame = frame
            val moved = distance > EPSILON || abs(current.scaleX - 1f) > SCALE_EPSILON ||
                abs(current.scaleY - 1f) > SCALE_EPSILON
            if (moved && firstMotionFrame == null) firstMotionFrame = frame
            if (firstClosedFrame != null && firstMotionFrame == null) blankClosedFrames++
            if (distance > peak) {
                peak = distance
                peakFrame = frame
            }
            peakSqueeze = maxOf(peakSqueeze, edges.horizontal, edges.vertical)
            if (abs(shift.first) > abs(peakDriftX)) peakDriftX = shift.first
            if (abs(shift.second) > abs(peakDriftY)) peakDriftY = shift.second
            if (distance > source.motionThreshold) {
                if (first == null) {
                    first = current
                    departures++
                } else if (settled) departures++
                if (isClosed) closedWhileMoving = true
            }
            quietFrames = if (first != null && distance <= EPSILON &&
                abs(current.scaleX - 1f) <= SCALE_EPSILON && abs(current.scaleY - 1f) <= SCALE_EPSILON)
                quietFrames + 1 else 0
        }

        fun describe() = "travel=$travel, first=$first, peak=$peak, squeeze=$peakSqueeze, " +
            "drift=($peakDriftX,$peakDriftY), departures=$departures, closedFrame=$firstClosedFrame, " +
            "motionFrame=$firstMotionFrame, blankClosedFrames=$blankClosedFrames"

        fun assertSqueeze() {
            val start = checkNotNull(first)
            assertTrue("No measurable rebound: ${describe()}", peak > source.motionThreshold)
            assertTrue("The landing must squeeze the control, not only move it: ${describe()}",
                peakSqueeze > source.motionThreshold)
            assertTrue("The control must compress at least one scale axis: ${describe()}",
                start.scaleX < 1f || start.scaleY < 1f)
            if (abs(expectedDrift.x) > 1f) assertEquals("Drift must follow the landing journey: ${describe()}",
                sign(expectedDrift.x), sign(peakDriftX), 0f)
            if (abs(expectedDrift.y) > 1f) assertEquals("Drift must follow the landing journey: ${describe()}",
                sign(expectedDrift.y), sign(peakDriftY), 0f)
            if (firstFadeFrame != null) assertTrue("The control must give way while the surface still dissolves: ${describe()}",
                checkNotNull(firstMotionFrame) <= firstFadeFrame!!)
            assertTrue("The position shift must stay within its budget: ${describe()}",
                abs(peakDriftX) <= source.centerBudget + DRIFT_TOLERANCE &&
                    abs(peakDriftY) <= source.centerBudget + DRIFT_TOLERANCE)
            assertEquals("The rebound must start in the landing frame: ${describe()}", 0, blankClosedFrames)
            assertTrue("The rebound must build up from rest, not jump to its peak: ${describe()}",
                checkNotNull(firstMotionFrame) < peakFrame)
            assertTrue("Closing must not wait for the spring to settle: ${describe()}", closedWhileMoving)
            assertEquals("Duplicate close must not restart the rebound", 1, departures)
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

    private fun findTitle(view: View, text: String): TextView? {
        if (view is TextView && view.text.toString() == text) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) {
            findTitle(view.getChildAt(index), text)?.let { return it }
        }
        return null
    }

    /** Where the title lands: from its expanded position to its place on the control. */
    private fun titleTravel(source: Source, expandedTitle: View): Travel {
        val sourceLocation = IntArray(2)
        val expandedLocation = IntArray(2)
        source.anchor.getLocationOnScreen(sourceLocation)
        expandedTitle.getLocationOnScreen(expandedLocation)
        return Travel(
            sourceLocation[0] + source.anchor.width * .5f - expandedLocation[0] - expandedTitle.width * .5f,
            sourceLocation[1] + source.anchor.height * .5f - expandedLocation[1] - expandedTitle.height * .5f)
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
        const val DRIFT_TOLERANCE = .5f
        const val QUIET_FRAMES = 12
    }
}
