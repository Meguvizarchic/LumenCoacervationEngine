// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine

import com.lumen.coacervation.engine.contract.SourceContract
import com.lumen.coacervation.engine.host.LumenPresetInputPolicy
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LumenPresetInputPolicyTest {
    @Test fun validUnknownFieldsAndQuotedBracketsAreAllowed(){
        LumenPresetInputPolicy.validate(""" {"schema":1,"future":{"text":"escaped \" ] { ","list":[{},1]}} """)
    }
    @Test fun recursiveUnknownFieldsAreBoundedBeforeParsing(){
        val err = assertThrows(IllegalArgumentException::class.java) {
            LumenPresetInputPolicy.validate("{\"schema\":1,\"future\":" + "[".repeat(16) + "0" + "]".repeat(16) + "}")
        }
        assertTrue(err.message?.contains("nesting depth") == true)
        assertTrue(err.message?.contains("${LumenPresetInputPolicy.MAX_DEPTH}") == true)
    }
    @Test fun oversizeIncompleteAndMultipleRootDocumentsAreRejectedWithClearDiagnostics(){
        val oversize = assertThrows(IllegalArgumentException::class.java) {
            LumenPresetInputPolicy.validate(" ".repeat(LumenPresetInputPolicy.MAX_LENGTH + 1))
        }
        assertTrue(oversize.message?.contains("length") == true)
        assertTrue(oversize.message?.contains("${LumenPresetInputPolicy.MAX_LENGTH}") == true)

        val tooShort = assertThrows(IllegalArgumentException::class.java) {
            LumenPresetInputPolicy.validate("{")
        }
        assertTrue(tooShort.message?.contains("length") == true)

        val unterminated = assertThrows(IllegalArgumentException::class.java) {
            LumenPresetInputPolicy.validate("{\"value\":\"unterminated}")
        }
        assertTrue(unterminated.message?.contains("unterminated string") == true)

        val secondRoot = assertThrows(IllegalArgumentException::class.java) {
            LumenPresetInputPolicy.validate("{\"schema\":1}{}")
        }
        assertTrue(secondRoot.message?.contains("trailing content") == true)

        val trailing = assertThrows(IllegalArgumentException::class.java) {
            LumenPresetInputPolicy.validate("{\"schema\":1} trailing")
        }
        assertTrue(trailing.message?.contains("trailing content") == true)

        val wrongStart = assertThrows(IllegalArgumentException::class.java) {
            LumenPresetInputPolicy.validate("[]")
        }
        assertTrue(wrongStart.message?.contains("must start with '{'") == true)

        val unclosed = assertThrows(IllegalArgumentException::class.java) {
            LumenPresetInputPolicy.validate("{\"a\":{}")
        }
        assertTrue(unclosed.message?.contains("incomplete") == true)
    }

    @Test fun engineEffectPresetDiagnosticsIdentifyFieldNameAndReason() {
        val source = SourceContract.read("host/LumenEffectPreset.kt")
        assertTrue(source.contains("LumenPresetInputPolicy.validate(text)"))
        assertTrue(source.contains("Field 'schema' must be 1"))
        assertTrue(source.contains("Field 'colorAssumption' must be 'SRGB_ARGB8888_PREMULTIPLIED'"))
        assertTrue(source.contains("Field 'geometry.corners' must be a JSONArray of 4 numbers"))
        assertTrue(source.contains("Field 'geometry.corners' must have length 4"))
        assertTrue(source.contains("Field 'geometry.corners[\$index]' must be a finite Number"))
        assertTrue(source.contains("Field 'geometry.corners[\$index]' must be finite"))
        assertTrue(source.contains("Section '\$key' must be a JSON object"))
        assertTrue(source.contains("Field '\$key' must be Boolean"))
        assertTrue(source.contains("Field '\$key' must be a finite Number"))
        assertTrue(source.contains("Field '\$key' must be finite"))
        assertTrue(source.contains("Field '\$key' must be an integer (Int/Long)"))
        assertTrue(source.contains("Field '\$key' out of Int range"))
        assertTrue(source.contains("Field '\$key' has invalid \${T::class.java.simpleName} value"))
    }
}
