// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.effects

import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LumenEffectsContractTest {
    private fun source(name: String): String {
        for (relative in listOf(
            "src/main/java/com/lumen/coacervation/engine/effects/$name",
            "lumen-effects/src/main/java/com/lumen/coacervation/engine/effects/$name"
        )) {
            val file = File(relative)
            if (file.isFile) return file.readText().replace("\r\n", "\n")
        }
        throw AssertionError("$name not found")
    }

    @Test fun effectLayerGuardsVtoAttachClipsViewportAndSkipsDetachInvalidate() {
        val layer = source("LumenEffectLayer.kt")
        assertTrue(layer.contains("if(view.isAttachedToWindow)observe()"))
        assertTrue(layer.contains("if(closed)return;val v=host.get();if(v==null||!v.isAttachedToWindow)return"))
        assertTrue(layer.contains("o.removeOnPreDrawListener(this);o.removeOnWindowFocusChangeListener(this)"))
        assertTrue(layer.contains("v.getGlobalVisibleRect(visibleRect)"))
        val onDetach = layer.substringAfter("override fun onViewDetachedFromWindow(v:View){").substringBefore("}")
        assertTrue(onDetach.contains("resetEffects(invalidateHost=false)"))
        assertFalse(onDetach.contains("clear()"))
        assertFalse(onDetach.contains("invalidate()"))
    }

    @Test fun proceduralShaderIsSharedProcessWideAndEnergyCompatibilityDrawsSoftGlow() {
        val api33 = source("ProceduralProgramApi33.kt")
        assertTrue(api33.contains("private object Shared { var program:Any?=null }"))
        assertTrue(api33.contains("private fun acquire():RuntimeShader=Shared.program as? RuntimeShader?:RuntimeShader(PROGRAM).also{Shared.program=it}"))
        assertTrue(api33.contains("fun discard()"))

        val drawable = source("EffectDrawable.kt")
        assertTrue(drawable.contains("energyShader=RadialGradient("))
        val drawCompat = drawable.substringAfter("private fun drawCompatibility(")
        assertTrue(drawCompat.contains("LumenProceduralKind.ENERGY"))
        assertTrue(drawCompat.contains("paint.shader=aura"))
        assertFalse("drawCompatibility must not allocate Shaders or Paints", drawCompat.contains("RadialGradient(") || drawCompat.contains("Paint("))
    }

    @Test fun effectPresetReusesEngineInputPolicyAndReportsFieldNameWithReason() {
        val presetSource = source("LumenEffectPreset.kt")
        assertTrue("lumen-effects must reuse lumen-engine LumenPresetInputPolicy",
            presetSource.contains("import com.lumen.coacervation.engine.host.LumenPresetInputPolicy") &&
                presetSource.contains("LumenPresetInputPolicy.validate(text)"))
        assertFalse("duplicate private validateEnvelope must stay removed",
            presetSource.contains("private fun validateEnvelope("))

        // Runtime checks: envelope validation runs before JSONObject construction and reports explicit cause.
        val oversize = assertThrows(IllegalArgumentException::class.java) {
            LumenEffectPreset.fromJson(" ".repeat(16_385))
        }
        assertTrue(oversize.message?.contains("length") == true)
        assertTrue(oversize.message?.contains("16384") == true)

        val deep = assertThrows(IllegalArgumentException::class.java) {
            LumenEffectPreset.fromJson("{\"schema\":1,\"x\":" + "[".repeat(16) + "0" + "]".repeat(16) + "}")
        }
        assertTrue(deep.message?.contains("nesting depth") == true)

        val trailing = assertThrows(IllegalArgumentException::class.java) {
            LumenEffectPreset.fromJson("{\"schema\":1} extra")
        }
        assertTrue(trailing.message?.contains("trailing content") == true)

        val unterminated = assertThrows(IllegalArgumentException::class.java) {
            LumenEffectPreset.fromJson("{\"schema\":\"unterminated}")
        }
        assertTrue(unterminated.message?.contains("unterminated string") == true)

        // Field-level JSON validation must include field name and expected type/range/reason (no bare require).
        assertTrue(presetSource.contains("Field 'schema' must be 1, was \$schema"))
        assertTrue(presetSource.contains("Field 'colorAssumption' must be 'SRGB_ARGB8888_PREMULTIPLIED', was '\$assumption'"))
        assertTrue(presetSource.contains("Section '\$key' must be a JSON object, was \${value?.javaClass?.simpleName}"))
        assertTrue(presetSource.contains("Field '\$key' must be Boolean, was \${value?.javaClass?.simpleName} (\$value)"))
        assertTrue(presetSource.contains("Field '\$key' must be a finite Number, was \${value?.javaClass?.simpleName} (\$value)"))
        assertTrue(presetSource.contains("Field '\$key' must be finite, was \$value"))
        assertTrue(presetSource.contains("Field '\$key' must be an integer (Int/Long), was \${value?.javaClass?.simpleName} (\$value)"))
        assertTrue(presetSource.contains("Field '\$key' out of Int range [\${Int.MIN_VALUE}..\${Int.MAX_VALUE}], was \$value"))
        assertTrue(presetSource.contains("Field '\$key' must be String (\${T::class.java.simpleName}), was \${value?.javaClass?.simpleName} (\$value)"))
        assertTrue(presetSource.contains("Field '\$key' has invalid \${T::class.java.simpleName} value '\$value'; expected one of"))
    }
}
