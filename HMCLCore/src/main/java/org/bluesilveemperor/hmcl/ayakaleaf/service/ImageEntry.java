// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.service;

import org.jetbrains.annotations.NotNullByDefault;

/// A container image present on the engine, as reported by the image listing.
///
/// @param repository the image repository, e.g. `mongo`, or `<none>` for dangling images
/// @param tag the image tag, e.g. `8.0`, or `<none>` for dangling images
/// @param imageId the engine-reported image id, e.g. `sha256:...`; may be empty
/// @param size the human-readable image size, e.g. `812MB`; may be empty
/// @param createdSince the engine-reported age text, e.g. `2 weeks ago`; may be empty
@NotNullByDefault
public record ImageEntry(String repository, String tag, String imageId, String size, String createdSince) {

    /// Returns the `repository:tag` reference of the image.
    public String reference() {
        return repository + ":" + tag;
    }

    /// Returns whether the image is dangling (untagged), in which case it can
    /// only be removed by image id.
    public boolean isDangling() {
        return "<none>".equals(repository) || "<none>".equals(tag);
    }
}
