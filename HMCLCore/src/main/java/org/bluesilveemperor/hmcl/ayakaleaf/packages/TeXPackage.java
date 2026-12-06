// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.packages;

import org.jetbrains.annotations.NotNullByDefault;

/// One TeX Live package entry of the package-management page (US2).
///
/// Mirrors the reference `TexPackageInfo`: the name is the `tlmgr` package
/// id (e.g. `mhchem`), the category comes from `tlmgr` (`Package` /
/// `Collection` / `Scheme`, empty when unknown), and collection-level
/// entries cannot be removed on their own (their removal button stays
/// grayed, see FR-006).
///
/// @param name the `tlmgr` package name, e.g. `mhchem`
/// @param shortDescription the one-line description from `tlmgr search`/`info`
/// @param installed whether the package is currently installed in the image
/// @param category the `tlmgr` category (`Package` / `Collection` / `Scheme`), empty when unknown
@NotNullByDefault
public record TeXPackage(String name, String shortDescription, boolean installed, String category) {

    /// Returns whether this entry is a collection-level package
    /// (`Collection` or `Scheme`) that must not be removed on its own.
    public boolean isCollection() {
        return "Collection".equals(category) || "Scheme".equals(category);
    }
}
