// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.upgrade;

import java.io.IOException;

import static org.bluesilveemperor.hmcl.util.i18n.I18n.i18n;

/// Signals that a GitHub Release does not ship the companion SHA-256 checksum
/// file required to install the downloaded update.
///
/// The update *check* deliberately tolerates a missing checksum (an older
/// release may predate the convention); this exception is only raised once the
/// user asked to install, because installing an unverifiable artifact would
/// be unsafe.
public final class Sha256MissingException extends IOException {

    /// Creates the exception for the given remote version.
    public Sha256MissingException(String version) {
        super(i18n("update.sha256_missing", version));
    }
}
