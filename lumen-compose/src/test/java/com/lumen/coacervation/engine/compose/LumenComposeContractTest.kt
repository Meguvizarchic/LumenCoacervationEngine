// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.compose

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LumenComposeContractTest {
    private fun source(name: String): String {
        for (relative in listOf(
            "src/main/java/com/lumen/coacervation/engine/compose/$name",
            "lumen-compose/src/main/java/com/lumen/coacervation/engine/compose/$name"
        )) {
            val file = File(relative)
            if (file.isFile) return file.readText().replace("\r\n", "\n")
        }
        throw AssertionError("$name not found")
    }

    @Test fun surfaceModifierUsesNonThrowingTryBindTargetAndGuardsRetries() {
        val surface = source("LumenSurfaceModifier.kt")
        assertTrue(surface.contains("owner.session.tryBindTarget(this, surface = options, source = owner.source, enhancements = enhancements)"))
        assertFalse("draw() must not call throwing bindTarget or !!", surface.contains("bindTarget("))
        assertFalse(surface.contains("binding!!"))
        assertTrue(surface.contains("bindRejected = true"))
        assertTrue(surface.contains("rejectedEpoch = owner.capacityEpoch"))
    }

    @Test fun composeStateAvoidsFloatingVtoMergeAndPerFrameIteratorAllocation() {
        val state = source("LumenComposeState.kt")
        assertTrue(state.contains("if (view.isAttachedToWindow) observe()"))
        assertTrue(state.contains("if (closed || !view.isAttachedToWindow) return"))
        assertTrue(state.contains("current.removeOnPreDrawListener(this)"))
        assertTrue(state.contains("if (closed) {\n            unobserve()"))
        assertFalse("onPreDraw must index orderedNodes rather than targets.keys", state.contains("targets.keys"))
        assertFalse(state.contains("targets.values.firstOrNull"))
        assertTrue("refreshGeometry must still advance contentVersion", state.contains("fun refreshGeometry() {\n        val current = coordinates ?: return\n        if (picture == null || !syncGeometry(current)) return\n        contentVersion++; changed()"))
        assertTrue("positionChanged must deduplicate unchanged backdrop geometry", state.contains("fun positionChanged(location: LayoutCoordinates) {\n        coordinates = location\n        if (picture == null || !syncGeometry(location)) return\n        contentVersion++; changed()"))
    }

    @Test fun elasticModifierPreservesClickableDownSpringsOnCancelAndHoistsFrameLambda() {
        val elastic = source("LumenElasticModifier.kt")
        assertTrue(elastic.contains("if (!change.previousPressed && change.pressed)"))
        assertFalse("DOWN must not skip begin(change) when inner clickable already consumed DOWN",
            elastic.contains("if (!change.isConsumed) begin(change)"))
        assertTrue(elastic.contains("if (change.isConsumed) {\n            releaseMotion()"))
        assertTrue(elastic.contains("onCancelPointerInput() = releaseMotion()"))
        assertTrue(elastic.contains("if (withFrameNanos(frameCallback)) break"))
        val loop = elastic.substringAfter("while (isActive && isAttached && enabled && generation == animationGeneration)")
            .substringBefore("finally")
        assertFalse("while loop must not allocate a per-frame lambda", loop.contains("withFrameNanos {"))
        assertTrue(elastic.contains("Settings.Global.ANIMATOR_DURATION_SCALE"))
        assertTrue(elastic.contains("val seconds = rawSeconds / scale"))
    }
}
