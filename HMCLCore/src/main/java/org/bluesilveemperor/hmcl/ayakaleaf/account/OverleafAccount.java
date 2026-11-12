// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.account;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

/// An auto-provisioned Overleaf server credential bound to a local user
/// (US5, plan decision D13).
///
/// The email follows `{localUserName}.{directoryId}@ayaka.local` and the
/// password is generated from a 58-character confusion-free alphabet,
/// so the credential is deterministic in name but unpredictable in
/// secret. Instances are short-lived: they exist while a flow needs the
/// clear password and are never logged, cached globally or embedded in
/// exception messages.
///
/// @param email the account email, e.g. `alice.1a2b3c4d@ayaka.local`
/// @param password the clear password
/// @param sessionCookie the last known `overleaf.sid` cookie, or `null`
///         when the account has not logged in yet in this installation
@NotNullByDefault
public record OverleafAccount(String email, String password, @Nullable String sessionCookie) {

    /// Creates the credential with a known session cookie.
    public static OverleafAccount of(String email, String password, @Nullable String sessionCookie) {
        return new OverleafAccount(email, password, sessionCookie);
    }

    /// Returns a copy of this credential with the given session cookie.
    ///
    /// @param sessionCookie the fresh `overleaf.sid` value, or `null`
    /// @return the updated credential
    public OverleafAccount withSessionCookie(@Nullable String sessionCookie) {
        return new OverleafAccount(email, password, sessionCookie);
    }
}
