// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.service;

import org.jetbrains.annotations.NotNullByDefault;

import java.util.concurrent.CancellationException;

/// A cooperative cancellation flag shared between the UI and long-running
/// service operations (deploy, start, stop, backup).
///
/// The UI owns the token: it creates one per operation, hands it to the
/// service and flips it from the cancel button. The service polls
/// [#throwIfCancelled] between blocking steps; an in-flight engine command
/// is never interrupted mid-process, cancellation takes effect at the next
/// step boundary. This mirrors the `CancellationToken` semantics of the
/// reference implementation.
@NotNullByDefault
public final class CancelToken {

    /// The cancellation flag; written by the UI thread, read by the worker thread.
    private volatile boolean cancelled;

    /// Creates a fresh, non-cancelled token.
    public CancelToken() {
    }

    /// Requests cancellation of the operation sharing this token.
    public void cancel() {
        cancelled = true;
    }

    /// Returns whether cancellation has been requested.
    public boolean isCancelled() {
        return cancelled;
    }

    /// Throws [CancellationException] when cancellation has been requested.
    ///
    /// @throws CancellationException when this token has been cancelled
    public void throwIfCancelled() throws CancellationException {
        if (cancelled) {
            throw new CancellationException("Operation cancelled by user");
        }
    }
}
