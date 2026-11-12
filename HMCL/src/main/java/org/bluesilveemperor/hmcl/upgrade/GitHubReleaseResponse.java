// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.upgrade;

import com.google.gson.annotations.SerializedName;
import org.jetbrains.annotations.NotNullByDefault;

import java.util.ArrayList;
import java.util.List;

/// Gson model of one GitHub Release as returned by the Releases API
/// (`GET /releases/latest`, or one entry of the `GET /releases` array).
///
/// Only the fields consumed by the updater are modeled; unknown JSON fields
/// are ignored by Gson.
@NotNullByDefault
final class GitHubReleaseResponse {

    /// Git tag of the release, e.g. `v0.0.2`.
    @SerializedName("tag_name")
    String tagName = "";

    /// Human readable release title.
    @SerializedName("name")
    String name = "";

    /// Release notes body (Markdown source).
    String body = "";

    /// Whether the release is marked as a prerelease.
    boolean prerelease = false;

    /// Release attachments; never `null` after a successful parse.
    final List<Asset> assets = new ArrayList<>();

    /// One release attachment.
    @NotNullByDefault
    static final class Asset {

        /// Attachment file name, e.g. `AyakaLeafLauncher-0.0.2.jar`.
        String name = "";

        /// Stable download URL of the attachment.
        @SerializedName("browser_download_url")
        String browserDownloadUrl = "";

        /// Attachment size in bytes.
        long size = 0;
    }
}
