// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.service;

import org.jetbrains.annotations.NotNullByDefault;

/// Thrown when a service-stack operation (deploy, start, stop, backup) fails
/// against the container engine or the file system.
///
/// The message is a user-presentable description of the failing step plus the
/// engine error text; it never contains secrets. Callers are expected to show
/// it as-is or prefixed with their own localized failure heading.
@NotNullByDefault
public class AyakaleafException extends Exception {

    /// Creates the exception with the given user-presentable message.
    public AyakaleafException(String message) {
        super(message);
    }

    /// Creates the exception with a message and cause.
    public AyakaleafException(String message, Throwable cause) {
        super(message, cause);
    }
}
