// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.assets

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LumenAssetsContractTest {
    private fun findFile(vararg candidates: String): File {
        for (relative in candidates) {
            val file = File(relative)
            if (file.isFile) return file
        }
        throw AssertionError("File not found in candidates: ${candidates.joinToString()}")
    }

    @Test fun assetSessionGuardsVtoClipHandlesOomAndResetsPausedOnLoad() {
        val session = findFile(
            "src/main/java/com/lumen/coacervation/engine/assets/LumenAssetSession.kt",
            "lumen-assets/src/main/java/com/lumen/coacervation/engine/assets/LumenAssetSession.kt"
        ).readText().replace("\r\n", "\n")
        assertTrue(session.contains("if(container.isAttachedToWindow)observe()"))
        assertTrue(session.contains("if(closed||!container.isAttachedToWindow)return"))
        assertTrue(session.contains("container.getGlobalVisibleRect(visibleRect)"))
        assertTrue(session.contains("releasePlayer();paused=false;wanted=options.autoplay"))
        assertTrue(session.contains("catch(_:OutOfMemoryError){problem=LumenAssetFailure.BUDGET}"))
        assertTrue(session.contains("catch(_:OutOfMemoryError){releasePlayer();report(LumenAssetState.FAILED,LumenAssetFailure.BUDGET)}"))
        assertTrue(session.contains("allowCoreThreadTimeOut(true)"))
    }

    @Test fun lottieDeduplicatesPauseAndRiveReleasesNativeFileOnThrowable() {
        val lottie = findFile(
            "../lumen-assets-lottie/src/main/java/com/lumen/coacervation/engine/assets/lottie/LumenLottieFactory.kt",
            "lumen-assets-lottie/src/main/java/com/lumen/coacervation/engine/assets/lottie/LumenLottieFactory.kt"
        ).readText().replace("\r\n", "\n")
        assertTrue(lottie.contains("if(closed||this.playing==playing)return;this.playing=playing"))

        val rive = findFile(
            "../lumen-assets-rive/src/main/java/com/lumen/coacervation/engine/assets/rive/LumenRiveFactory.kt",
            "lumen-assets-rive/src/main/java/com/lumen/coacervation/engine/assets/rive/LumenRiveFactory.kt"
        ).readText().replace("\r\n", "\n")
        val decode = rive.substringAfter("override fun decode(").substringBefore("override fun attach(")
        assertTrue(decode.contains("catch(error:Throwable){"))
        assertTrue(decode.contains("file.release()"))
    }
}
