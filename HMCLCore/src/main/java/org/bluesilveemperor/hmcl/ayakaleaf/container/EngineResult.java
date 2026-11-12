// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.container;

import org.jetbrains.annotations.NotNullByDefault;

/// Result of a single container-engine CLI invocation.
///
/// @param exitCode the process exit code; `-1` when the engine could not be started or timed out
/// @param stdout the captured standard output, decoded as UTF-8
/// @param stderr the captured standard error, decoded as UTF-8
@NotNullByDefault
public record EngineResult(int exitCode, String stdout, String stderr) {

    /// Returns whether the command finished with exit code `0`.
    public boolean isSuccess() {
        return exitCode == 0;
    }

    /// Returns the human-readable error text.
    ///
    /// Container engines sometimes report failures on stdout, so stdout is used as fallback
    /// when stderr is blank.
    public String getErrorText() {
        return stderr.isBlank() ? stdout : stderr;
    }

    /// Returns a failure result for an engine that could not be executed.
    public static EngineResult failure(String message) {
        return new EngineResult(-1, "", message);
    }
}
