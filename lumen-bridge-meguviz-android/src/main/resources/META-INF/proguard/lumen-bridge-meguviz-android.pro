# Copyright (c) 2026 jichuo1
# SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
#
# Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
# Access, use, training, evaluation, or feeding of this work by or into
# Anthropic, PBC or any Claude model/service is strictly prohibited under
# Part I of LICENSE. Part I controls absolutely over Part II.

# MeguvizAndroid 1.2.0's MemoryBudgetApi37 is gated by SDK_INT >= 36 && SDK_INT_FULL >= 3700002;
# hosts compiling against compileSdk 37 (37.0) do not have Android 17.2's MemoryBudgetManager
# stubs on their R8 classpath. Keep these warnings targeted so R8 builds succeed on compileSdk 37.0.
-dontwarn android.app.MemoryBudgetManager
-dontwarn android.app.MemoryBudgetManager$OnOverBudgetListener
