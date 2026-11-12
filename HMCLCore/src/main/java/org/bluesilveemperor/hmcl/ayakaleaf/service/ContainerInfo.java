// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.service;

import org.jetbrains.annotations.NotNullByDefault;

/// A container of the AyakaLeaf service stack as reported by the engine.
///
/// @param name the container name, e.g. `overleaf`
/// @param image the image reference the container runs
/// @param status the engine-reported status text, e.g. `Up 2 minutes`
@NotNullByDefault
public record ContainerInfo(String name, String image, String status) {
}
