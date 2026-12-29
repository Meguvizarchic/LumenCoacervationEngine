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

/**
 * 守住 `lumen-compose` 弹性修饰符动画时长倍率零每帧 Binder IPC 契约：
 * - API 33+ 经独立 `*Api33` 隔离类直读进程内 `ValueAnimator.getDurationScale()`；
 * - API 27–32 在 `applicationContext` 上注册进程级 `ContentObserver` + TTL 缓存，绝不持有 Activity。
 */
class ComposeElasticDurationScaleTest {
    private fun source(name: String): String {
        for (path in listOf(
            "src/main/java/com/lumen/coacervation/engine/compose/$name",
            "lumen-compose/src/main/java/com/lumen/coacervation/engine/compose/$name"
        )) {
            val file = File(path)
            if (file.isFile) return file.readText().replace("\r\n", "\n")
        }
        throw AssertionError("$name not found")
    }

    @Test fun elasticModifierAvoidsPerFrameSettingsIpcAndIsolatesApi33Call() {
        val modifier = source("LumenElasticModifier.kt")
        assertTrue(modifier.contains("ComposeAnimatorDurationScale.current(context)"))
        assertTrue(modifier.contains("if (Build.VERSION.SDK_INT >= 33)"))
        assertTrue(modifier.contains("ComposeAnimatorScaleApi33.current()"))
        assertTrue(modifier.contains("val app = context.applicationContext ?: context"))
        assertTrue(modifier.contains("appContext.contentResolver.registerContentObserver(uri, false, observer)"))
        assertFalse("ValueAnimator.getDurationScale() must stay inside ComposeAnimatorScaleApi33",
            modifier.contains("ValueAnimator.getDurationScale()"))

        val api33 = source("ComposeAnimatorScaleApi33.kt")
        assertTrue(api33.contains("@RequiresApi(33)"))
        assertTrue(api33.contains("ValueAnimator.getDurationScale()"))
    }
}
