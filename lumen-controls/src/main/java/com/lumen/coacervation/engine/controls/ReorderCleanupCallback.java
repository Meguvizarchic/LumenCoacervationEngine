// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.controls;

import androidx.annotation.NonNull;
import androidx.annotation.RestrictTo;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.RecyclerView;

/**
 * RecyclerView 1.4.0 can finish a recovery after detach and pass a null RecyclerView,
 * despite its NonNull annotation. Keep this Java boundary ahead of Kotlin's parameter check.
 */
@RestrictTo(RestrictTo.Scope.LIBRARY)
public abstract class ReorderCleanupCallback extends ItemTouchHelper.Callback {
    @Override
    public void clearView(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder holder) {
        if (recyclerView != null) {
            super.clearView(recyclerView, holder);
        } else {
            getDefaultUIUtil().clearView(holder.itemView);
        }
        onCleared(holder);
    }

    protected abstract void onCleared(@NonNull RecyclerView.ViewHolder holder);
}
