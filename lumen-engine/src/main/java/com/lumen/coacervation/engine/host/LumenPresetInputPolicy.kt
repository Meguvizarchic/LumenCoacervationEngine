// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.host

/** Bound unknown future fields before the platform JSON parser recursively constructs their values. */
public object LumenPresetInputPolicy {
    public const val MIN_LENGTH: Int = 2
    public const val MAX_LENGTH: Int = 16_384
    public const val MAX_DEPTH: Int = 16

    public fun validate(text: String) {
        require(text.length in MIN_LENGTH..MAX_LENGTH) {
            "Preset JSON length ${text.length} out of bounds [$MIN_LENGTH..$MAX_LENGTH]"
        }
        var depth = 0; var quoted = false; var escaped = false; var started = false; var finished = false
        for (index in 0 until text.length) {
            val character = text[index]
            if (quoted) {
                if (escaped) escaped = false
                else if (character == '\\') escaped = true
                else if (character == '"') quoted = false
                continue
            }
            if (depth == 0) {
                if (character.isWhitespace()) continue
                require(!started && !finished && character == '{') {
                    if (finished) "Preset JSON has unexpected trailing content '$character' at index $index"
                    else "Preset JSON must start with '{', found '$character' at index $index"
                }
                started = true; depth = 1; continue
            }
            when (character) {
                '"' -> quoted = true
                '{', '[' -> {
                    depth++
                    require(depth <= MAX_DEPTH) {
                        "Preset JSON nesting depth $depth exceeds maximum $MAX_DEPTH at index $index"
                    }
                }
                '}', ']' -> {
                    depth--
                    require(depth >= 0) {
                        "Preset JSON has unmatched closing '$character' at index $index"
                    }
                    if (depth == 0) finished = true
                }
            }
        }
        require(started && finished && depth == 0 && !quoted) {
            when {
                quoted -> "Preset JSON has an unterminated string literal"
                !started -> "Preset JSON is empty or missing root object '{'"
                else -> "Preset JSON object is incomplete (unclosed depth=$depth)"
            }
        }
    }
}
