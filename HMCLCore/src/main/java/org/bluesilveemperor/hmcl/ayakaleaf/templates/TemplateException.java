// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.templates;

import org.jetbrains.annotations.NotNullByDefault;

/// A template-library failure with a user-presentable Chinese message:
/// a missing or broken template resource, an empty content package, or a
/// failed project creation from a template.
@NotNullByDefault
public class TemplateException extends Exception {

    /// Creates the exception with the user-presentable message.
    ///
    /// @param message the Chinese failure description
    public TemplateException(String message) {
        super(message);
    }

    /// Creates the exception with the user-presentable message and cause.
    ///
    /// @param message the Chinese failure description
    /// @param cause the underlying failure
    public TemplateException(String message, Throwable cause) {
        super(message, cause);
    }
}
