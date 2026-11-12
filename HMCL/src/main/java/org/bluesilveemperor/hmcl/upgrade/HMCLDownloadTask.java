// SPDX-FileCopyrightText: Copyright (C) 2020 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.upgrade;

import org.bluesilveemperor.hmcl.task.FileDownloadTask;
import org.bluesilveemperor.hmcl.task.FileDownloadTask.IntegrityCheck;

import java.nio.file.Files;
import java.nio.file.Path;

/// Downloads the self-update jar of a [RemoteVersion].
///
/// The task tries the release's download candidates in order (acceleration
/// proxies first, direct URL last) and verifies the downloaded jar against the
/// release's companion SHA-256 checksum. A release without a checksum is
/// rejected before any byte is written.
final class HMCLDownloadTask extends FileDownloadTask {

    private final RemoteVersion version;

    HMCLDownloadTask(RemoteVersion version, Path target) {
        super(version.downloadUrls(), target,
                version.sha256() == null ? null : new IntegrityCheck("SHA-256", version.sha256()));
        this.version = version;
    }

    @Override
    public void execute() throws Exception {
        // The update check tolerates a missing checksum; installing does not.
        if (version.sha256() == null)
            throw new Sha256MissingException(version.version());

        try {
            super.execute();
        } catch (Throwable e) {
            try {
                Files.deleteIfExists(getPath());
            } catch (Throwable e2) {
                e.addSuppressed(e2);
            }
            throw e;
        }
    }
}
