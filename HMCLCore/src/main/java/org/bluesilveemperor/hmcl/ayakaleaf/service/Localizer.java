// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.service;

import org.jetbrains.annotations.NotNullByDefault;

/// Formats i18n keys with format arguments for user-facing service text.
///
/// The I18n resource bundle lives in the launcher module, so the core service
/// formats its progress and error messages through this seam. The launcher
/// binds it to its `I18n.i18n` implementation while initializing
/// [AyakaleafService]; until then, and in headless tests, the fallback
/// returns the raw key so the flow remains observable.
@FunctionalInterface
@NotNullByDefault
public interface Localizer {

    /// Returns the localized and formatted text for the given key.
    ///
    /// @param key the i18n key
    /// @param args the format arguments, following `String.format` placeholders
    /// @return the localized text; never `null`
    String format(String key, Object... args);
}
