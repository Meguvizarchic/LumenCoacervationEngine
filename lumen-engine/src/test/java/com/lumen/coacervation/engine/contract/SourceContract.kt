// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.contract

import java.io.File

/**
 * 源码契约（"护栏"）测试的共享底座。
 *
 * 契约测试读取生产源码文本，断言某个真机教训对应的写法仍在：注册顺序、门控条件、不许复活的旧实现等。
 * 它们记录的是"为什么这里必须这样写"，比注释更难被无意删掉。
 *
 * 锚点缺失时 [after]/[before] 直接失败并把锚点写进失败信息：`substringAfter/Before` 在锚点找不到时返回原串，
 * 窗口悄悄扩大成整份文件、`contains` 照样通过——代码一搬家护栏就静默失效。
 *
 * 读入的源码统一把 CRLF 换成 LF：Windows 工作副本与 Linux CI 的换行不同，多行锚点在两边必须同样成立。
 */
object SourceContract {
    const val JAVA_ROOT = "src/main/java/com/lumen/coacervation/engine"

    /**
     * [path] 可以是以 `src/` 开头的模块内路径，也可以是相对 [JAVA_ROOT] 的路径（如 `liquid/LiquidActivityRenderer.kt`）。
     * Gradle 的测试工作目录是模块目录（见 lumen-engine/build.gradle.kts），IDE 可能是工程根，两种都能找到。
     */
    fun file(path: String): File {
        val relative = if (path.startsWith("src/")) path else "$JAVA_ROOT/$path"
        return listOf(relative, "lumen-engine/$relative").map(::File).firstOrNull(File::isFile)
            ?: throw AssertionError("contract source not found: $path (cwd ${File(".").absolutePath})")
    }

    fun read(path: String): String = normalize(file(path).readText())

    fun normalize(text: String): String = text.replace("\r\n", "\n")

    /** 将任意连续空白折叠为单个空格并去除紧邻 `(`/`[` 后与 `)`/`]`/`,`/`;` 前的换行缩进空格。 */
    fun normalizedWhitespace(text: String): String = text.normalizedWhitespace()

    /** 校验 [first] 与 [second] 均存在且 [first] 严格早于 [second]；杜绝 `-1 < N` 静默通过。 */
    fun assertOrdered(source: String, first: String, second: String, message: String = "") {
        source.assertOrdered(first, second, message)
    }
}

private val WHITESPACE_RUN = Regex("""\s+""")
private val SPACE_AFTER_OPEN = Regex("""([(\[]) """)
private val SPACE_BEFORE_CLOSE = Regex(""" ([)\],;])""")

private fun contractAssertionError(message: String, detail: String): AssertionError =
    AssertionError(if (message.isBlank()) detail else "$message ($detail)")

/**
 * 归一化空白视图：将连续空白（含换行与缩进）折叠为单个空格，并清理 `(`/`[` 后与 `)`/`]`/`,`/`;` 前
 * 因折行产生的多余空格。适合配合单行语义锚点使用，避免无害的换行/缩进调整炸测。
 */
fun String.normalizedWhitespace(): String =
    WHITESPACE_RUN.replace(this, " ")
        .let { SPACE_AFTER_OPEN.replace(it) { match -> match.groupValues[1] } }
        .let { SPACE_BEFORE_CLOSE.replace(it) { match -> match.groupValues[1] } }
        .trim()

/** 忽略全部空白字符的子串匹配，用于兼容当前紧凑无空格写法与未来格式化后的等价表达式。 */
fun String.containsIgnoringWhitespace(snippet: String): Boolean {
    require(snippet.isNotBlank()) { "contract snippet must not be blank" }
    return WHITESPACE_RUN.replace(this, "").contains(WHITESPACE_RUN.replace(snippet, ""))
}

/**
 * 断言 [first] 与 [second] **同时存在**于当前源码片段中，且 [first] 首次出现严格早于 [second]。
 *
 * 绝不能直接写 `source.indexOf(a) < source.indexOf(b)`：当 [first] 被误删时 `indexOf(first)` 返回 `-1`，
 * `-1 < indexOf(second)` 恒为 `true`，护栏会静默失效。
 */
fun String.assertOrdered(first: String, second: String, message: String = "") {
    require(first.isNotEmpty()) { "contract anchor (first) must not be empty" }
    require(second.isNotEmpty()) { "contract anchor (second) must not be empty" }
    val firstIndex = indexOf(first)
    if (firstIndex < 0) {
        throw contractAssertionError(message, "contract anchor not found (first): \"$first\"")
    }
    val secondIndex = indexOf(second)
    if (secondIndex < 0) {
        throw contractAssertionError(message, "contract anchor not found (second): \"$second\"")
    }
    if (firstIndex >= secondIndex) {
        throw contractAssertionError(
            message,
            "contract order violated: expected \"$first\" (at $firstIndex) before \"$second\" (at $secondIndex)"
        )
    }
}

/** 同 [String.substringAfter]，但锚点缺失时失败而不是返回原串。 */
fun String.after(anchor: String): String {
    val index = indexOf(anchor)
    if (index < 0) throw AssertionError("contract anchor not found (after): \"$anchor\"")
    return substring(index + anchor.length)
}

/** 同 [String.substringBefore]，但锚点缺失时失败而不是返回原串。 */
fun String.before(anchor: String): String {
    val index = indexOf(anchor)
    if (index < 0) throw AssertionError("contract anchor not found (before): \"$anchor\"")
    return substring(0, index)
}

/** **有意**截到末尾：锚点存在时同 [before]，不存在时返回全部。只用于最后一段后面本来就没有分隔符的场景。 */
fun String.beforeOrRest(anchor: String): String {
    val index = indexOf(anchor)
    return if (index < 0) this else substring(0, index)
}

/** 同 [String.substringAfterLast]，但锚点缺失时失败。 */
fun String.afterLast(anchor: String): String {
    val index = lastIndexOf(anchor)
    if (index < 0) throw AssertionError("contract anchor not found (afterLast): \"$anchor\"")
    return substring(index + anchor.length)
}

/** 同 [String.substringBeforeLast]，但锚点缺失时失败。 */
fun String.beforeLast(anchor: String): String {
    val index = lastIndexOf(anchor)
    if (index < 0) throw AssertionError("contract anchor not found (beforeLast): \"$anchor\"")
    return substring(0, index)
}
