// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.web;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

/// Thrown when a web-flow operation of the unified Overleaf session
/// layer (login, upload, download, compile, mongo queries) fails
/// (plan decision R2).
///
/// The message is a user-presentable description of the failing step;
/// it never contains the account password or the session cookie. The
/// [Kind] lets callers branch on structured failures (e.g. duplicate
/// files) without parsing the message.
@NotNullByDefault
public final class OverleafWebException extends Exception {

    /// The failure category of the web flow.
    public enum Kind {
        /// The service is unreachable: not started, port closed or timed out.
        SERVICE_UNAVAILABLE,
        /// The service responded but is not ready (no CSRF token, 5xx).
        SERVICE_NOT_READY,
        /// The stored credential was rejected by `/login` (or no session
        /// cookie was issued); the account layer should be consulted.
        LOGIN_REJECTED,
        /// The session could not be re-established after one automatic
        /// relogin attempt (session expired server-side and the retry failed).
        SESSION_INVALID,
        /// The container engine needed for a mongo query is unavailable.
        ENGINE_UNAVAILABLE,
        /// The given project id is not a 24-hex ObjectId.
        INVALID_PROJECT_ID,
        /// A file with the same name already exists in the target project.
        DUPLICATE_FILE,
        /// The server rejected an upload for another reason (4xx/5xx).
        UPLOAD_REJECTED,
        /// A mongo-side query (project list, file tree) failed.
        QUERY_FAILED,
        /// The target project was not found or is not accessible.
        PROJECT_NOT_FOUND,
        /// The server rejected an account administration request
        /// (validation failure, missing site-admin permission or a
        /// non-2xx admin answer).
        ADMIN_REJECTED
    }

    /// The failure category of this web-flow error.
    private final Kind kind;

    /// Creates the web-flow exception.
    ///
    /// @param kind the failure category
    /// @param message the user-presentable description; must not contain secrets
    /// @param cause the underlying cause, or `null`
    public OverleafWebException(Kind kind, String message, @Nullable Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    /// Returns the failure category.
    public Kind getKind() {
        return kind;
    }
}
