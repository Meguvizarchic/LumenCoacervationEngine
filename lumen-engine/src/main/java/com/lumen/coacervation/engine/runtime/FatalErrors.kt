// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.runtime

/** 判断是否属于不应被业务隔离静默吞掉的 JVM/ART 致命错误。 */
@Suppress("DEPRECATION")
internal fun isFatalError(
    throwable: Throwable,
    allowOom: Boolean = false,
    allowLinkageError: Boolean = false
): Boolean = when (throwable) {
    is OutOfMemoryError -> !allowOom
    is VirtualMachineError -> true
    is ThreadDeath -> true
    is LinkageError -> !allowLinkageError
    else -> false
}

/**
 * 仅隔离可恢复故障，不静默吞掉 JVM/ART 致命错误。
 *
 * 默认重抛 [VirtualMachineError]、[ThreadDeath] 与 [LinkageError]；
 * 调用点可按语义显式放行 [OutOfMemoryError]（例如图像/缓冲降级）或 [LinkageError]（例如高版本平台 API/驱动降级）。
 */
internal fun rethrowIfFatal(
    throwable: Throwable,
    allowOom: Boolean = false,
    allowLinkageError: Boolean = false
) {
    if (isFatalError(throwable, allowOom = allowOom, allowLinkageError = allowLinkageError)) {
        throw throwable
    }
}

/** 等价于 [runCatching]，但在封装失败结果前先经 [rethrowIfFatal] 放行致命错误。 */
internal inline fun <R> isolate(
    allowOom: Boolean = false,
    allowLinkageError: Boolean = false,
    block: () -> R
): Result<R> = try {
    Result.success(block())
} catch (throwable: Throwable) {
    rethrowIfFatal(throwable, allowOom = allowOom, allowLinkageError = allowLinkageError)
    Result.failure(throwable)
}
