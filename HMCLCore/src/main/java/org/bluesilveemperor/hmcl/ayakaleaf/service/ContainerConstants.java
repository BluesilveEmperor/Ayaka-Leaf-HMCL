// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.service;

import org.jetbrains.annotations.NotNullByDefault;

import java.util.List;

/// Names, images and probe parameters shared by the AyakaLeaf service stack.
///
/// The values mirror the reference implementation (`AyakaleafService`), using
/// the image channel of the pclce runtime distribution (plan decision D2,
/// revised): the user-customized `sharelatex/sharelatex:server-pro` image,
/// the ayaka-notes git-bridge sidecar at `latest`, and the stock mongo/redis
/// images — matching the runtime bundles shipped with the pclce project.
/// Container names double as the service identity on the
/// engine, so they must stay stable across releases.
@NotNullByDefault
public final class ContainerConstants {

    private ContainerConstants() {
    }

    /// The MongoDB container name.
    public static final String MONGO_CONTAINER = "mongo";

    /// The Redis container name.
    public static final String REDIS_CONTAINER = "redis";

    /// The Overleaf server container name.
    public static final String OVERLEAF_CONTAINER = "overleaf";

    /// The Git-Bridge sidecar container name.
    public static final String GIT_BRIDGE_CONTAINER = "git-bridge";

    /// The service network shared by all containers.
    public static final String NETWORK_NAME = "ol-net";

    /// The MongoDB data volume.
    public static final String VOLUME_MONGO_DATA = "mongo_data";

    /// The Redis data volume.
    public static final String VOLUME_REDIS_DATA = "redis_data";

    /// The Overleaf project data volume.
    public static final String VOLUME_OVERLEAF_DATA = "overleaf_data";

    /// The Overleaf log volume.
    public static final String VOLUME_OVERLEAF_LOGS = "overleaf_logs";

    /// The Git-Bridge data volume, created only when Git-Bridge is enabled.
    public static final String VOLUME_GIT_BRIDGE_DATA = "git_bridge_data";

    /// The base data volumes always required by the service stack.
    public static final List<String> BASE_DATA_VOLUMES =
            List.of(VOLUME_MONGO_DATA, VOLUME_REDIS_DATA, VOLUME_OVERLEAF_DATA, VOLUME_OVERLEAF_LOGS);

    /// The default Overleaf server image: the user-customized Server Pro
    /// build shipped in the pclce runtime image bundles.
    public static final String DEFAULT_OVERLEAF_IMAGE = "sharelatex/sharelatex:server-pro";

    /// The default Git-Bridge sidecar image (the pclce runtime bundle tag).
    public static final String DEFAULT_GIT_BRIDGE_IMAGE = "ghcr.io/ayaka-notes/overleaf-pro/git-bridge:latest";

    /// The MongoDB image.
    public static final String MONGO_IMAGE = "mongo:8.0";

    /// The Redis image.
    public static final String REDIS_IMAGE = "redis:7";

    /// The HTTP path probed to decide whether the web service is answering.
    public static final String PROBE_PATH = "/login";

    /// The delay between two probe attempts.
    public static final long PROBE_INTERVAL_MILLIS = 2_000;

    /// The total time budget before a starting service is reported as failed.
    public static final long PROBE_TOTAL_TIMEOUT_MILLIS = 180_000;

    /// The per-request HTTP timeout used by the probe.
    public static final long PROBE_REQUEST_TIMEOUT_MILLIS = 3_000;
}
