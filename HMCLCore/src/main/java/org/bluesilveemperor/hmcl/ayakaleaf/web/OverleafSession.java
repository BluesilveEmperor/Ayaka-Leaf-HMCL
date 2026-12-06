// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.web;

import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccount;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

/// The mutable web-session state bound to one auto-provisioned Overleaf
/// account (plan decision R2): the `overleaf.sid` session cookie and the
/// per-session CSRF token, plus the credential used to (re)establish them.
///
/// The session is invalidated automatically by [OverleafWebClient] when a
/// request answers with a login redirect (30x) or 401/403: the next
/// `ensureSession` then logs in again **once** before the operation is
/// retried — matching the reference "relogin once" semantics that also
/// avoids the server-side `/login` rate limit (10 logins / 120s per email).
///
/// Instances are thread-safe: every accessor is synchronized on the
/// instance. The clear password is held in memory only for the process
/// lifetime and never appears in `toString`, logs or exceptions.
///
/// All methods are blocking; call them on an I/O scheduler, never on the
/// JavaFX application thread.
@NotNullByDefault
public final class OverleafSession {

    /// An immutable snapshot of the session state.
    ///
    /// @param email the account email
    /// @param password the clear password, in-memory only
    /// @param sid the `overleaf.sid` cookie value, or `null` while logged out
    /// @param csrf the per-session CSRF token, or `null` when not yet fetched
    public record State(String email, String password, @Nullable String sid, @Nullable String csrf) {
    }

    /// The account credential this session re-establishes.
    private final OverleafAccount account;

    /// The current `overleaf.sid`; `null` while logged out; guarded by `this`.
    private @Nullable String sid;

    /// The current per-session CSRF token; guarded by `this`.
    private @Nullable String csrf;

    /// Creates the session on top of the given credential.
    ///
    /// The account's last known session cookie (if any) seeds [sid] so a
    /// still-valid server session can be reused before any login.
    ///
    /// @param account the credential bound to one local user
    public OverleafSession(OverleafAccount account) {
        this.account = account;
        this.sid = account.sessionCookie();
    }

    /// Returns an immutable snapshot of the current session state.
    public synchronized State currentState() {
        return new State(account.email(), account.password(), sid, csrf);
    }

    /// Returns the current `overleaf.sid` cookie, or `null` while logged out.
    public synchronized @Nullable String sessionCookie() {
        return sid;
    }

    /// Stores a fresh `overleaf.sid` obtained from a successful login.
    ///
    /// @param newSid the fresh session cookie value
    public synchronized void updateSid(String newSid) {
        this.sid = newSid;
    }

    /// Stores the per-session CSRF token fetched with the current session.
    ///
    /// @param newCsrf the CSRF token value
    public synchronized void updateCsrf(String newCsrf) {
        this.csrf = newCsrf;
    }

    /// Drops the session cookie and the CSRF token, forcing the next
    /// [OverleafWebClient#ensureSession] to log in again.
    public synchronized void invalidate() {
        this.sid = null;
        this.csrf = null;
    }

    /// Returns the bound account email (used by mongo queries and logs).
    public String accountEmail() {
        return account.email();
    }
}
