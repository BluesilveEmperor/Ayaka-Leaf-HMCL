// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.envcheck;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

/// One environment self-check item (US10, FR-039): the result of probing a
/// single container engine, plus how a missing engine can be repaired.
///
/// Items are immutable snapshots produced by [EnvironmentCheckService#checkAll];
/// re-running the check produces fresh items, which is what makes the check
/// retryable.
///
/// @param id the engine machine name, e.g. `wslc`, `docker` or `podman`
/// @param name the user-facing engine display name
/// @param available whether the engine executable exists and answers the version probe
/// @param detail the version text when available, otherwise the failure reason
/// @param repairKind how a missing item can be repaired; [RepairKind#NONE] when available
/// @param repairCommand the official repair command for automatically repairable items; `null` otherwise
/// @param guidance the manual repair guidance text; empty when the item is available
@NotNullByDefault
public record CheckItem(
        String id,
        String name,
        boolean available,
        String detail,
        RepairKind repairKind,
        @Nullable String repairCommand,
        String guidance) {

    /// How a missing check item can be repaired (FR-039).
    public enum RepairKind {
        /// Nothing to repair: the check passed.
        NONE,
        /// The official install/update command is executed automatically;
        /// the item can be rechecked immediately afterwards.
        AUTO_COMMAND,
        /// The official command is executed automatically, but the system
        /// must restart before the item can pass a recheck.
        RESTART_REQUIRED,
        /// No automatic repair exists: follow the manual guidance text.
        MANUAL
    }
}
