// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.account;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

/// Thrown when an Overleaf server account flow (auto-provisioning,
/// login, password reset, admin deletion) fails (US5, plan decision
/// D13/D14).
///
/// The message is a user-presentable description produced through the
/// bound [org.bluesilveemperor.hmcl.ayakaleaf.service.Localizer] seam; it never
/// contains the account password in clear or encrypted form. Callers
/// are expected to show it as-is.
@NotNullByDefault
public final class OverleafAccountException extends Exception {

    /// The failure category of the account flow.
    public enum Kind {
        /// The service is unreachable: not started, port closed or timed out.
        SERVICE_UNAVAILABLE,
        /// The service responded but is not ready (no CSRF token, 5xx).
        SERVICE_NOT_READY,
        /// The email already exists server-side while this machine holds no credential for it.
        ACCOUNT_CONFLICT,
        /// The server rejected the registration for another reason.
        REGISTRATION_REJECTED,
        /// The stored credential failed to log in (password mismatch or account deleted).
        CREDENTIAL_INVALID,
        /// The launcher has no logged-in local user.
        LOCAL_USER_MISSING,
        /// The encrypted credential store could not be read or written.
        CREDENTIAL_STORAGE_FAILED,
        /// The server rejected the password change (old password, policy or rate limit).
        PASSWORD_RESET_REJECTED,
        /// The server rejected the admin-side account deletion.
        ACCOUNT_DELETE_REJECTED,
        /// The server rejected an admin-side management operation
        /// (account listing, suspension, password reset or role change).
        ADMIN_OPERATION_REJECTED
    }

    private final Kind kind;

    /// The account email involved in the failed flow, when known.
    private final @Nullable String email;

    /// The local user name involved in the failed flow, when known.
    private final @Nullable String localUserName;

    /// Creates the account-flow exception.
    ///
    /// @param kind the failure category
    /// @param message the user-presentable, localized description
    /// @param email the involved account email, or `null`
    /// @param localUserName the involved local user name, or `null`
    /// @param cause the underlying cause; must not contain the password
    public OverleafAccountException(Kind kind, String message, @Nullable String email,
                                    @Nullable String localUserName, @Nullable Throwable cause) {
        super(message, cause);
        this.kind = kind;
        this.email = email;
        this.localUserName = localUserName;
    }

    /// Returns the failure category.
    public Kind getKind() {
        return kind;
    }

    /// Returns the involved account email, or `null` when unknown.
    public @Nullable String getEmail() {
        return email;
    }

    /// Returns the involved local user name, or `null` when unknown.
    public @Nullable String getLocalUserName() {
        return localUserName;
    }
}
