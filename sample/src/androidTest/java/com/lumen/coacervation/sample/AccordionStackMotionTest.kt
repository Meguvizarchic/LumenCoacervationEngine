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
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.view.Gravity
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
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Real window frames and public View geometry; no private progress or animator-scale overrides. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class AccordionStackMotionTest {
    @get:Rule val hardwareOutput = HardwareOutputRule()

    @Test fun unequalCardsRevealInOrderWithProportionalDepthAndContinuousOpacity() = fixture(originals = true) { f ->
        main { f.outer.controller.setExpanded(false, false) }
        f.frames("Collapsed layout") { f.settled(false) }
        val peaks = FloatArray(3)
        val minimum = FloatArray(3) { 1f }
        val minimumAlpha = FloatArray(3) { 1f }
        var staggered = false
        for (opening in listOf(true, false)) {
            var previous: FloatArray? = null
            var previousExposure: FloatArray? = null
            f.frames("Whole cards must settle at $opening", { f.outer.controller.setExpanded(opening) }) {
                f.assertUnborrowedShape()
                assertEquals("Content must not float upwards", f.base(f.outer.content).y, f.outer.content.translationY, .001f)
                if (f.outer.content.visibility == View.VISIBLE) {
                    f.assertDepth(f.outer)
                    f.assertClipping(f.outer)
                    val factors = f.outer.rows.map { it.scaleX / f.base(it).sx }.toFloatArray()
                    val exposure = f.outer.rows.map { row -> f.revealedFraction(row) }.toFloatArray()
                    f.outer.rows.forEachIndexed { index, row ->
                        val base = f.base(row)
                        assertEquals("A projected card keeps its full layout height", base.height, row.height)
                        peaks[index] = maxOf(peaks[index], row.translationZ - base.z)
                        minimum[index] = minOf(minimum[index], factors[index])
                        minimumAlpha[index] = minOf(minimumAlpha[index], row.alpha / base.alpha)
                        previous?.let {
                            assertTrue("Depth must recover on opening and shrink on closing",
                                if (opening) factors[index] >= it[index] - .002f else factors[index] <= it[index] + .002f)
                        }
                        if (index > 0) assertTrue("A rear card is never revealed further than the card in front of it: " +
                            "${exposure.toList()} clips=${f.outer.rows.map { it.clipBounds }} reveal=${f.outer.revealed()}",
                            exposure[index] <= exposure[index - 1] + .02f)
                        previousExposure?.let {
                            assertTrue("Revealed area only grows while opening and only shrinks while closing: " +
                                "${exposure.toList()} after ${it.toList()}",
                                if (opening) exposure[index] >= it[index] - .02f else exposure[index] <= it[index] + .02f)
                        }
                    }
                    staggered = staggered || exposure[0] > exposure[2] + .05f
                    previous = factors
                    previousExposure = exposure
                }
                f.settled(opening)
            }
            main { f.assertRestored() }
        }
        assertTrue("All three cards must actually acquire Z depth", peaks.all { it > .1f })
        minimum.forEachIndexed { index, scale ->
            assertEquals("Nearest depth bottoms at .965, farthest at .88", 1f - (.035f + .085f * index / 2f), scale, .006f)
        }
        minimumAlpha.forEachIndexed { index, alpha ->
            assertEquals("Rear layers dim progressively rather than disappearing", 1f - (.06f + .14f * index / 2f), alpha, .01f)
        }
        assertTrue("Cards must be drawn out one after another, not as one block", staggered)
    }

    @Test fun windowPixelsHideRearInkBehindTransparentFrontCardAndTitle() = fixture { f ->
        lateinit var title: Rect
        lateinit var front: Rect
        lateinit var rear: Rect
        main { title = f.bounds(f.outer.header); front = f.bounds(f.outer.rows[0]); rear = f.bounds(f.outer.rows[1]) }
        WindowRegressionCapture.copy(f.activity, f.root) { image ->
            val ink = colors(image, rear, f.dp(8))
            assertTrue("Positive control: the rear card really paints its color", Color.MAGENTA in ink)
            assertTrue("Positive control: the rear card really paints text", Color.WHITE in ink)
        }
        val ready = CountDownLatch(1)
        var reversals = 0
        // Public retargeting keeps the overlapping cards in flight across PixelCopy's frame fences.
        // The reversal thresholds stay inside the window where the rear card really crosses the
        // title and the transparent front card; the overlap itself is awaited, never asserted on
        // one arbitrary frame (a fast renderer can leave that window between two samples).
        FrameWatch(f.root, { f.outer.controller.setExpanded(false) }) {
            f.assertDepth(f.outer)
            f.assertClipping(f.outer)
            val reveal = f.outer.revealed()
            val controller = f.outer.controller
            if (!controller.expanded && reveal < f.dp(56)) { controller.setExpanded(true); reversals++ }
            else if (controller.expanded && reveal > f.dp(96)) { controller.setExpanded(false); reversals++ }
            if (reversals >= 2) {
                val back = f.outer.rows[1]
                if (reveal > f.dp(40) && visualY(back) < -f.dp(16) && visualY(back, back.height.toFloat()) > f.dp(40)) {
                    ready.countDown()
                }
            }
            false
        }.use {
            assertTrue("Reach sustained visible overlap", ready.await(8, TimeUnit.SECONDS))
            WindowRegressionCapture.copy(f.activity, f.root) { image ->
                for (area in listOf(title, front)) {
                    // The left third is intentionally transparent, including the title band.
                    val patch = Rect(area.left + f.dp(8), area.top + f.dp(8),
                        area.left + area.width() / 3, area.top + f.dp(32))
                    assertTrue("Rear color/text must not leak through transparent foreground pixels",
                        colors(image, patch, 0).all { color ->
                            abs(Color.red(color) - Color.red(BACKGROUND)) <= 2 &&
                                abs(Color.green(color) - Color.green(BACKGROUND)) <= 2 &&
                                abs(Color.blue(color) - Color.blue(BACKGROUND)) <= 2
                        })
                }
            }
        }
    }

    @Test fun rapidReversalsStayContinuousAndGoneRestoresCallerPropertiesAndSibling() = fixture(originals = true) { f ->
        var reversals = 0
        var previous = 0f
        main { previous = visualY(f.follower) }
        var gone = false
        f.frames("Repeated reversals must finally collapse cleanly", { f.outer.controller.setExpanded(false) }) {
            f.assertUnborrowedShape()
            if (f.outer.content.visibility == View.VISIBLE) { f.assertDepth(f.outer); f.assertClipping(f.outer) }
            val reveal = f.outer.revealed()
            if (reversals < 4 && reveal in f.dp(90).toFloat()..f.dp(220).toFloat()) {
                val views = f.outer.rows + f.follower
                val before = views.map(::renderedPose)
                f.outer.controller.setExpanded(!f.outer.controller.expanded)
                views.forEachIndexed { i, view ->
                    assertArrayEquals("Retargeting preserves projected edges and scales", before[i], renderedPose(view), .01f)
                }
                reversals++
            }
            if (!gone && f.outer.content.visibility == View.GONE && !f.root.isLayoutRequested) {
                assertEquals("GONE layout must not jump the following sibling", previous, visualY(f.follower), f.dp(3).toFloat())
                gone = true
            }
            previous = visualY(f.follower)
            reversals == 4 && f.settled(false)
        }
        assertTrue(gone)
        main {
            assertEquals(f.outer.card.bottom, f.follower.top)
            assertEquals(0f, f.follower.translationY, 0f)
            f.assertRestored()
        }
    }

    @Test fun nestedConcurrentMotionUsesEffectiveHeightsAcrossChildGoneAndReopensUnclipped() = fixture(nested = true) { f ->
        val child = requireNotNull(f.child)
        repeat(2) {
            f.frames("Start child collapse", { child.controller.setExpanded(false) }) {
                f.assertDepth(child); f.assertClipping(child)
                child.revealed() < child.content.height * .55f
            }
            var previous = 0f
            main { previous = visualY(f.follower) }
            var lastStep = 0f
            var gone = false
            var overlapped = false
            f.frames("Nested collapse must survive child GONE", { f.outer.controller.setExpanded(false) }) {
                f.assertUnborrowedShape()
                if (f.outer.content.visibility == View.VISIBLE) {
                    // Recompute natural tops/effective heights after layout. A child's old local clip
                    // and layout top are not a screen-space continuity snapshot when its height changes.
                    f.assertDepth(f.outer); f.assertClipping(f.outer)
                    if (child.content.visibility == View.VISIBLE) { f.assertDepth(child); f.assertClipping(child) }
                }
                overlapped = overlapped || (child.rows.any { it.scaleX < f.base(it).sx - .001f } &&
                    child.card.scaleX < f.base(child.card).sx - .001f)
                val position = visualY(f.follower)
                assertEquals("Sibling follows the composed effective height, not stale child layout height",
                    f.outer.card.top + f.outer.content.top + f.outer.revealed(), position, 2f)
                if (!gone && child.content.visibility == View.GONE && !f.root.isLayoutRequested) {
                    assertTrue("Child GONE must not introduce a layout-height jump",
                        abs(position - previous) <= lastStep * 2.5f + f.dp(4))
                    gone = true
                }
                lastStep = abs(position - previous)
                previous = position
                f.settled(false) && child.content.visibility == View.GONE
            }
            assertTrue("Both controllers must actually overlap", overlapped)
            assertTrue("Exercise the child's GONE handoff", gone)
            f.frames("Both levels must reopen without stale clipping", {
                f.outer.controller.setExpanded(true); child.controller.setExpanded(true)
            }) {
                f.assertUnborrowedShape()
                f.assertDepth(f.outer); f.assertClipping(f.outer)
                f.assertDepth(child); f.assertClipping(child)
                f.settled(true) && child.chevron.rotation == 180f && child.content.visibility == View.VISIBLE
            }
            main { f.assertRestored(); assertEquals(f.outer.card.bottom, f.follower.top) }
        }
        lateinit var tail: Rect
        main { tail = f.bounds(child.rows.last()) }
        WindowRegressionCapture.copy(f.activity, f.root) { image ->
            assertTrue("The child tail must really be drawn, not permanently outline-clipped", Color.MAGENTA in colors(image, tail, f.dp(8)))
        }
    }

    @Test fun childRecoilKeepsItsScaleLeaseWhileParentDepthAndLandingRun() = fixture(nested = true, originals = true, recoil = true) { f ->
        val card = requireNotNull(f.child).card
        val base = f.base(card)
        main { f.outer.controller.setExpanded(false, false) }
        f.frames("Collapsed recoil fixture") { f.settled(false) }
        var session: RecoilSession? = null
        var held = 0
        var released = false
        var pressedFrames = 0
        var parentMoved = false
        var depthAtStart = 1f
        var releasedFrames = 0
        var springFrames = 0
        var lastRaw = Float.NaN
        f.frames("Depth and both recoils must return every borrowed property", { f.outer.controller.setExpanded(true) }) {
            f.assertUnborrowedShape()
            f.assertClipping(f.outer)
            parentMoved = parentMoved || abs(f.outer.card.scaleY / f.base(f.outer.card).sy - 1f) > .0001f
            val factor = f.factor(f.outer, card)
            val raw = card.scaleY / (base.sy * factor)
            session?.let {
                assertRecoilProjection(base, factor, it)
                if (!released) {
                    if (abs(raw - 1f) > .0005f) pressedFrames++
                } else {
                    if (abs(raw - 1f) > .0005f) releasedFrames++
                    if (lastRaw.isFinite() && abs(raw - lastRaw) > .00001f) springFrames++
                }
            }
            lastRaw = raw
            if (session == null && factor < .999f && card.translationZ > base.z + .1f) {
                depthAtStart = factor
                session = startRecoil(card)
                session?.press(1f)
            } else if (session != null && !released && ++held >= 2) {
                session?.release(); released = true
            }
            released && f.settled(true)
        }
        assertTrue("The existing parent prepress/landing must still run", parentMoved)
        assertTrue("The session must start while the card is really inside the depth stack", depthAtStart < .999f)
        assertTrue("Child press must survive multiple depth writes", pressedFrames >= 1)
        assertTrue("Depth must not cancel the child's released spring", releasedFrames >= 2 && springFrames >= 2)
        main { f.assertRestored() }
    }

    @Test fun recoilStartedAtPartialDepthOutlivesDepthAndReturnsToCallerScale() = fixture(originals = true) { f ->
        val card = f.outer.rows.last()
        val base = f.base(card)
        main { f.outer.controller.setExpanded(false, false) }
        f.frames("Collapsed late-recoil fixture") { f.settled(false) }
        var session: RecoilSession? = null
        var held = 0
        var pressedAtDepth = 0
        var released = false
        var afterDepthFrames = 0
        var afterDepthChange = 0f
        var lastRawY: Float? = null
        var quiet = 0
        f.frames("A lease acquired at partial depth must survive projection removal", { f.outer.controller.setExpanded(true) }) {
            f.assertUnborrowedShape()
            f.assertClipping(f.outer)
            val factor = f.factor(f.outer, card)
            val rawY = card.scaleY / factor
            session?.let {
                assertRecoilProjection(base, factor, it)
                if (!released && factor < .999f && abs(rawY / base.sy - 1f) > .0005f) pressedAtDepth++
                val deckReturned = f.outer.chevron.rotation == 180f && card.translationZ == base.z &&
                    f.outer.content.clipBounds == f.base(f.outer.content).clip
                if (released && deckReturned && abs(rawY / base.sy - 1f) > .0002f) {
                    afterDepthFrames++
                    lastRawY?.let { previous -> afterDepthChange += abs(rawY - previous) }
                    lastRawY = rawY
                    assertEquals("Depth is gone while recoil remains", 1f, factor, .0001f)
                }
            }
            if (session == null && factor in .895f.. .98f) {
                // Start only after this card has genuinely begun its .88 -> 1 recovery.
                assertEquals(base.sx * factor, card.scaleX, .002f)
                assertEquals(base.sy * factor, card.scaleY, .002f)
                val before = renderedPose(card)
                session = startRecoil(card)
                assertArrayEquals("Acquiring a raw lease must not re-project or reset the visible pose", before, renderedPose(card), .01f)
                session?.press(1f)
            } else if (session != null && !released && ++held >= 3 && f.outer.chevron.rotation >= 179f) {
                // Release near the natural endpoint so the spring, not just a held press, outlives it.
                session?.release(); released = true
            }
            quiet = if (released && f.settled(true)) quiet + 1 else 0
            quiet >= 4
        }
        assertTrue("The late-start press really ran under depth", pressedAtDepth >= 2)
        assertTrue("Removing depth must not cancel a running recoil", afterDepthFrames >= 2)
        assertTrue("Recoil must keep evolving, not freeze its last pose", afterDepthChange > .0001f)
        main { f.assertRestored() }
    }

    @Test fun externalClipDepthAndAlphaTakeoversSurviveSubsequentFramesAndCancellation() = fixture { f ->
        val row = f.outer.rows.last()
        f.frames("Acquire the stack before a caller takes its properties", { f.outer.controller.setExpanded(false) }) {
            row.clipBounds != null && row.translationZ > .1f && row.alpha < .99f
        }
        lateinit var clip: Rect
        val z = f.dp(25).toFloat()
        main {
            clip = Rect(f.dp(3), f.dp(4), row.width - f.dp(3), row.height - f.dp(4))
            row.clipBounds = clip
            row.translationZ = z
            row.alpha = .37f
        }
        var count = 0
        f.frames("Another writer's values must survive moving stack frames") {
            assertEquals(clip, row.clipBounds)
            assertEquals(z, row.translationZ, 0f)
            assertEquals(.37f, row.alpha, 0f)
            ++count >= 3
        }
        main { f.outer.controller.setExpanded(true, false) }
        f.frames("Cancellation must not restore stale caller properties") {
            assertEquals(clip, row.clipBounds)
            assertEquals(z, row.translationZ, 0f)
            assertEquals(.37f, row.alpha, 0f)
            abs(row.scaleX - 1f) < .0001f && abs(row.scaleY - 1f) < .0001f
        }
    }

    @Test fun cancelDetachAndImmediateTargetsReturnNonDefaultZAndClips() = fixture(originals = true) { f ->
        for (exit in listOf("cancel", "detach", "snapClosed", "snapOpen")) {
            f.frames("Acquire real clip, scale and Z loans before $exit", { f.outer.controller.setExpanded(false) }) {
                f.outer.rows.all { row ->
                    val base = f.saved.first { it.view === row }
                    row.translationZ != base.z && row.clipBounds != base.clip && row.scaleX / base.sx < .999f
                }
            }
            main {
                when (exit) {
                    "cancel" -> f.outer.controller.cancel()
                    "detach" -> f.column.removeView(f.outer.card)
                    else -> f.outer.controller.setExpanded(exit == "snapOpen", false)
                }
            }
            var quiet = 0
            f.frames("$exit must release only its loans and stop rewriting them") {
                if (f.saved.all { it.restored() }) quiet++ else quiet = 0
                quiet >= 4
            }
            main {
                f.assertRestored()
                if (f.outer.card.parent == null) f.column.addView(f.outer.card, 0)
                f.outer.controller.setExpanded(true, false)
            }
            f.frames("Reused card must lay out after $exit") { f.settled(true) }
        }
    }

    private class Section(private val context: Context, val rows: List<View>, recoil: Boolean = false) {
        val header = TextView(context).apply { text = "Title"; gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        val card = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; setBackgroundColor(Color.TRANSPARENT) }
        val chevron = View(context)
        val controller = SectionExpansionController(card, content, chevron, context.resources.displayMetrics.density,
            cornerRadiusDp = 0f, notifyPositionChanged = {}, recoil = recoil)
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

    private class Fixture(val activity: SurfaceSandboxActivity, nested: Boolean, recoil: Boolean) {
        fun dp(value: Int) = (value * activity.resources.displayMetrics.density).roundToInt()
        private fun row(height: Int, transparent: Boolean = false) = TextView(activity).apply {
            text = if (transparent) "Front" else "BACK TEXT\nBACK TEXT\nBACK TEXT\nBACK TEXT"
            textSize = 18f; setTextColor(Color.WHITE); setBackgroundColor(if (transparent) Color.TRANSPARENT else Color.MAGENTA)
            gravity = if (transparent) Gravity.END else Gravity.START
            outlineProvider = null // Do not confuse Z shadows with leaked background/text pixels.
            layoutParams = LinearLayout.LayoutParams(-1, dp(height))
        }
        val child = if (nested) Section(activity, listOf(row(40), row(56))) else null
        val outer = Section(activity, listOf(row(64, true), child?.card ?: row(144), row(88)), recoil)
        val follower = View(activity)
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val root = FrameLayout(activity).apply { keepScreenOn = true; setBackgroundColor(BACKGROUND) }
        var saved: List<Saved> = emptyList()
        init {
            activity.session.close()
            column.addView(outer.card)
            column.addView(follower, LinearLayout.LayoutParams(-1, dp(24)))
            root.addView(column, FrameLayout.LayoutParams(-1, -2).apply { setMargins(dp(16), dp(16), dp(16), 0) })
            activity.setContentView(root)
        }
        fun remember(originals: Boolean) {
            val views = (listOf(outer.card, outer.content, outer.header, follower) + outer.rows +
                (child?.let { listOf(it.content, it.header) + it.rows } ?: emptyList())).distinct()
            views.forEachIndexed { index, view ->
                view.pivotX = dp(11).toFloat(); view.pivotY = dp(9).toFloat()
                if (originals) {
                    view.translationZ = dp(2) + index.toFloat()
                    view.clipBounds = Rect(dp(2), dp(1), view.width - dp(2), view.height - dp(1))
                    view.alpha = .87f; view.scaleX = .97f; view.scaleY = .98f
                }
            }
            saved = views.map(::Saved)
        }
        fun base(view: View) = saved.first { it.view === view }
        /** Share of the card the engine currently exposes, relative to what the caller allows it to draw. */
        fun revealedFraction(row: View): Float {
            val allowed = base(row).clip?.height()?.toFloat() ?: row.height.toFloat()
            // null is legal once the whole card is visible: it means the caller's full clip.
            return (row.clipBounds?.height()?.toFloat() ?: row.height.toFloat()) / allowed
        }
        fun assertUnborrowedShape() = saved.forEach {
            val section = when {
                it.view in outer.rows -> outer
                child?.rows?.contains(it.view) == true -> child
                else -> null
            }
            val opacity = if (section == null || section.content.visibility == View.GONE) 1f else {
                val height = effectiveHeight(it.view).coerceAtLeast(1f)
                val u = ((section.revealed() - naturalTop(section, it.view)) / height).coerceIn(0f, 1f)
                val rank = section.rows.indexOf(it.view).toFloat() / (section.rows.size - 1).coerceAtLeast(1)
                1f - (.06f + .14f * rank) * (1f - u * u * (3f - 2f * u))
            }
            assertEquals("Opacity follows the same continuous depth exposure", it.alpha * opacity, it.view.alpha, .006f)
            assertEquals("Projection must not move pivotX", it.px, it.view.pivotX, 0f)
            assertEquals("Projection must not move pivotY", it.py, it.view.pivotY, 0f)
        }
        private fun effectiveHeight(row: View): Float = if (row === child?.card)
            requireNotNull(child).let { it.content.top + it.revealed() } else row.height.toFloat()
        private fun naturalTop(section: Section, row: View): Float = row.top - section.rows.takeWhile { it !== row }
            .sumOf { (it.height - effectiveHeight(it)).toDouble() }.toFloat()
        fun factor(section: Section, row: View): Float {
            if (section.content.visibility == View.GONE) return 1f
            val height = effectiveHeight(row).coerceAtLeast(1f)
            val u = ((section.revealed() - naturalTop(section, row)) / height).coerceIn(0f, 1f)
            val rank = section.rows.indexOf(row).toFloat() / (section.rows.size - 1).coerceAtLeast(1)
            return 1f - (.035f + .085f * rank) * (1f - u * u * (3f - 2f * u))
        }
        fun assertDepth(section: Section) {
            if (section.content.visibility == View.GONE) return
            var previousFactor = Float.POSITIVE_INFINITY
            var previousZ = Float.POSITIVE_INFINITY
            section.rows.forEach { row ->
                val base = base(row)
                val expected = factor(section, row)
                val fx = row.scaleX / base.sx
                val fy = row.scaleY / base.sy
                // Two public outlines can each round by half a pixel in a nested stack.
                assertEquals("Depth factor follows reveal/effective height", expected, fx, .0025f)
                assertEquals("Depth multiplies both axes equally, preserving the host aspect ratio", fx, fy, .0001f)
                assertTrue("Nearer cards stay larger than farther cards", fx <= previousFactor + .0001f)
                previousFactor = fx
                val z = row.translationZ - base.z
                assertTrue("Additional Z remains within 6dp", z in -.01f..(6f * row.resources.displayMetrics.density + .1f))
                assertTrue("Nearer cards have the higher additional Z", z <= previousZ + .01f)
                previousZ = z
                val expectedTop = minOf(naturalTop(section, row), section.revealed() - effectiveHeight(row) * expected)
                assertEquals("Whole-card extraction uses depth-scaled effective height (12dp settling band)",
                    expectedTop + base.y + base.py * (1f - base.sy), visualY(row), dp(12) + 2f)
                assertEquals("Depth is anchored at the raw horizontal center without changing pivotX",
                    row.left + base.x + base.px + (row.width / 2f - base.px) * base.sx,
                    visualX(row, row.width / 2f), .05f)
            }
        }
        fun assertClipping(section: Section) {
            if (section.content.visibility == View.GONE) return
            // An inactive ancestor may be shortened by its child's outline alone; do not demand
            // that it retain a depth clip after its own lease has already been returned.
            if (section.rows.none { it.translationZ != base(it).z || it.clipBounds != base(it).clip }) return
            val reveal = section.revealed()
            assertClip(section.content, 0f, reveal)
            var frontBottom = 0f
            section.rows.forEach { row ->
                val top = visualY(row)
                val height = effectiveHeight(row)
                assertTrue("Projected height must remain positive", row.scaleY > 0f)
                assertClip(row, (frontBottom - top) / row.scaleY, minOf(height, (reveal - top) / row.scaleY))
                val clip = row.clipBounds ?: Rect(0, 0, row.width, row.height)
                if (!clip.isEmpty) {
                    assertTrue("Final projected clip cannot expose ink above the title/front card",
                        visualY(row, clip.top.toFloat()) >= maxOf(0f, frontBottom) - 1.5f)
                    assertTrue("Final projected clip cannot expose ink below reveal",
                        visualY(row, clip.bottom.toFloat()) <= reveal + 1.5f)
                    base(row).clip?.let { assertTrue("Intersect, never replace, the caller clip", it.contains(clip)) }
                }
                frontBottom = maxOf(frontBottom, visualY(row, height))
            }
        }
        private fun assertClip(view: View, top: Float, bottom: Float) {
            val first = ceil(top).toInt().coerceIn(0, view.height)
            val last = ceil(bottom).toInt().coerceIn(first, view.height)
            val expected = Rect(0, first, view.width, last)
            base(view).clip?.let { if (!expected.intersect(it)) expected.setEmpty() }
            // A null clip is the whole *current* layout, not the height captured before nested GONE.
            val actual = view.clipBounds ?: Rect(0, 0, view.width, view.height)
            if (expected.isEmpty || actual.isEmpty) {
                assertTrue("Clipping must not hide/expose a whole card", expected.height() <= 2 && actual.height() <= 2)
            } else {
                assertEquals("Clip left", expected.left, actual.left)
                assertEquals("Clip right", expected.right, actual.right)
                assertEquals("Inverse-projected clip top", expected.top.toFloat(), actual.top.toFloat(), 2f)
                assertEquals("Inverse-projected clip bottom", expected.bottom.toFloat(), actual.bottom.toFloat(), 2f)
            }
        }
        fun settled(expanded: Boolean) = outer.controller.expanded == expanded &&
            outer.content.visibility == (if (expanded) View.VISIBLE else View.GONE) &&
            outer.chevron.rotation == (if (expanded) 180f else 0f) && !root.isLayoutRequested &&
            !outer.card.isLayoutRequested && saved.all { it.restored() }
        fun assertRestored() = saved.forEach { assertTrue("Restore caller properties: ${it.view}", it.restored()) }
        fun bounds(view: View): Rect {
            val origin = IntArray(2); val location = IntArray(2)
            root.getLocationInWindow(origin); view.getLocationInWindow(location)
            return Rect(location[0] - origin[0], location[1] - origin[1],
                location[0] - origin[0] + view.width, location[1] - origin[1] + view.height)
        }
    }

    private class Saved(val view: View) {
        val z = view.translationZ
        val clip = view.clipBounds?.let(::Rect)
        val height = view.height
        val x = view.translationX; val y = view.translationY
        val alpha = view.alpha; val sx = view.scaleX; val sy = view.scaleY
        val px = view.pivotX; val py = view.pivotY
        private val outline = view.outlineProvider; private val outlined = view.clipToOutline
        fun sameShape() = view.alpha == alpha && abs(view.scaleX - sx) <= .0001f && abs(view.scaleY - sy) <= .0001f &&
            view.pivotX == px && view.pivotY == py
        fun restored() = sameShape() && view.translationZ == z && view.clipBounds == clip &&
            abs(view.translationX - x) <= .001f && abs(view.translationY - y) <= .001f &&
            view.outlineProvider === outline && view.clipToOutline == outlined
    }

    private fun fixture(nested: Boolean = false, originals: Boolean = false, recoil: Boolean = false, test: (Fixture) -> Unit) {
        ActivityScenario.launch(SurfaceSandboxActivity::class.java).use { scenario ->
            lateinit var f: Fixture
            scenario.onActivity { f = Fixture(it, nested, recoil) } // Setup only: never wait for global idle during motion.
            try {
                f.frames("Attach and lay out hardware fixture") { f.root.hasWindowFocus() && f.outer.content.height > 0 && !f.root.isLayoutRequested }
                main {
                    assertTrue(ValueAnimator.areAnimatorsEnabled()); assertTrue(f.root.isHardwareAccelerated)
                    f.remember(originals)
                }
                test(f)
            } finally {
                main { f.outer.controller.cancel(); f.child?.controller?.cancel(); f.saved.forEach { LumenRecoil.cancel(it.view) } }
            }
        }
    }

    private fun colors(image: Bitmap, area: Rect, inset: Int): Set<Int> = buildSet {
        for (y in area.top + inset until area.bottom - inset)
            for (x in area.left + inset until area.right - inset) add(image.getPixel(x, y))
        assertTrue("Pixel probe must not be empty", isNotEmpty())
    }

    private fun startRecoil(view: View): RecoilSession = requireNotNull(LumenRecoil.start(view, ReturnRecoilLanding(
        ReturnRecoilEdges(bottom = view.height.toFloat()), ReturnRecoilEdges(bottom = view.height.toFloat()))))

    private fun assertRecoilProjection(base: Saved, factor: Float, session: RecoilSession) {
        val pose = session.pose() // Public raw, normalized squeeze; never inspect the private lease/progress.
        fun axis(original: Float, actual: Float, first: Float, last: Float) {
            // Positive squeezes are exact. Negative spring overshoot may be pinned at the available
            // outward room; it can lose expansion, but cannot invent additional compression.
            val low = original * factor * (1f - maxOf(first, 0f) - maxOf(last, 0f))
            val high = original * factor * (1f - first - last)
            assertTrue("Depth must multiply the raw recoil scale, not become its new baseline: $actual not in $low..$high",
                actual >= low - .002f && actual <= high + .002f)
        }
        axis(base.sx, base.view.scaleX, pose.squeezeLeft, pose.squeezeRight)
        axis(base.sy, base.view.scaleY, pose.squeezeTop, pose.squeezeBottom)
    }

    private fun Fixture.frames(message: String, start: () -> Unit = {}, sample: () -> Boolean) =
        FrameWatch(root, start, sample).use { it.await(message) }

    /** Sample after traversal, not before MotionFrame's onPreDraw or through global-idle onActivity. */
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
                // Posting also keeps retarget/detach and listener removal out of draw dispatch.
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

    private companion object {
        val BACKGROUND = Color.rgb(24, 36, 48)
        fun visualY(view: View, local: Float = 0f) = view.top + view.translationY + view.pivotY + (local - view.pivotY) * view.scaleY
        fun visualX(view: View, local: Float = 0f) = view.left + view.translationX + view.pivotX + (local - view.pivotX) * view.scaleX
        fun renderedPose(view: View) = floatArrayOf(visualX(view), visualX(view, view.width.toFloat()),
            visualY(view), visualY(view, view.height.toFloat()), view.scaleX, view.scaleY)
    }
}
