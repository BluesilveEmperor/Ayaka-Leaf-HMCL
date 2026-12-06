// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.packages;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

/// One entry of a package's "put into project" file manifest (FR-008,
/// FR-009).
///
/// Each entry is one file of the package's `tlmgr` run-files list,
/// classified for the copy into a project root: loadable LaTeX inputs and
/// fonts are copied (flattened to the project root), while the doc tree,
/// README files, executables and `.fmt` files are excluded with a
/// user-presentable reason.
///
/// @param containerPath the absolute path inside the overleaf container
/// @param relativeTarget the flat project-root target name
/// @param kind the classification: `TEX`, `FONT` or `EXCLUDED`
/// @param excludeReason the exclusion reason, `null` unless the kind is `EXCLUDED`
@NotNullByDefault
public record PackageFileEntry(String containerPath, String relativeTarget, Kind kind,
                               @Nullable String excludeReason) {

    /// The classification of one manifest entry.
    public enum Kind {
        /// A loadable LaTeX input file (`.sty`, `.cls`, `.tex`, …).
        TEX,
        /// A font file shipped with the package (`.tfm`, `.vf`, `.otf`, `.ttf`).
        FONT,
        /// An entry that is not copied into the project (doc tree, README,
        /// executable or `.fmt`), carrying the exclusion reason.
        EXCLUDED
    }

    /// Returns whether this entry is copied into the project.
    public boolean isIncluded() {
        return kind != Kind.EXCLUDED;
    }
}
