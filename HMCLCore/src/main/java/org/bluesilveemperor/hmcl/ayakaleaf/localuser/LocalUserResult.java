// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.localuser;

import org.jetbrains.annotations.NotNullByDefault;

/// The outcome of a local-user operation (registration, login, password
/// change, administration). The UI maps each value to a localized
/// message; the store itself stays locale-free.
@NotNullByDefault
public enum LocalUserResult {
    /// The operation succeeded.
    SUCCESS,
    /// The user name violates `^[A-Za-z0-9_]{3,16}$`.
    INVALID_USERNAME,
    /// The password is empty or outside the 6..128 length range.
    INVALID_PASSWORD,
    /// The user name is already taken.
    USERNAME_TAKEN,
    /// No user matches the given name or identifier.
    USER_NOT_FOUND,
    /// The user exists but is disabled.
    USER_DISABLED,
    /// The presented credentials do not match.
    WRONG_PASSWORD,
    /// The operation requires the local administrator.
    NOT_AUTHORIZED
}
