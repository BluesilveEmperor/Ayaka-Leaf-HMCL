// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ui.ayaka;

import org.jetbrains.annotations.NotNullByDefault;

/// One injectable workbench script registered in [AyakaScriptRegistry].
///
/// @param id the stable script identifier, e.g. `editor-synctex`
/// @param source the full JavaScript source; must be self-contained
/// @param guardExpression a JavaScript expression evaluating to `true`
///                        once the script is active, e.g.
///                        `window.__ayakaTexSyncSelection`; used as the
///                        idempotency guard against double activation
@NotNullByDefault
public record AyakaScript(String id, String source, String guardExpression) {
}
