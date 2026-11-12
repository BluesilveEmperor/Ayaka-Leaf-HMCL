// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.container;

import org.bluesilveemperor.hmcl.util.platform.OperatingSystem;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/// Discovers the usable container engine for the current platform.
///
/// Candidate order:
///
/// - Windows: `wslc` (WSL 3.0+ built-in) first, then `docker` (Docker Desktop);
/// - Linux: `docker` first, then `podman`;
/// - macOS: `docker` CLI (Docker Desktop / colima / OrbStack).
///
/// The first candidate passing `isAvailable()` wins; when none is available,
/// callers should surface [NoEngineException#guidanceFor] to the user.
@NotNullByDefault
public final class EngineDiscovery {

    private EngineDiscovery() {
    }

    /// The engine resolved by the last successful discovery, cached for the process lifetime.
    private static @Nullable ContainerEngine cachedEngine;

    /// Returns the platform-ordered candidate engines.
    public static List<ContainerEngine> candidates() {
        List<ContainerEngine> list = new ArrayList<>();
        switch (OperatingSystem.CURRENT_OS) {
            case WINDOWS -> {
                list.add(new WslcEngine());
                list.add(new DockerCliEngine("docker", "Docker Desktop"));
            }
            case LINUX, FREEBSD -> {
                list.add(new DockerCliEngine("docker", "Docker"));
                list.add(new DockerCliEngine("podman", "Podman"));
            }
            case MACOS -> list.add(new DockerCliEngine("docker", "Docker"));
            default -> {
            }
        }
        return list;
    }

    /// Finds the first available engine, probing each candidate once per process.
    ///
    /// @return the available engine
    /// @throws NoEngineException when no candidate engine is available; the message
    ///         contains platform-specific installation guidance
    public static ContainerEngine findEngine() throws NoEngineException {
        ContainerEngine cached = cachedEngine;
        if (cached != null) {
            return cached;
        }

        for (ContainerEngine candidate : candidates()) {
            // Probing can be slow (spawns a process); a candidate that is available wins.
            if (candidate.isAvailable()) {
                cachedEngine = candidate;
                return candidate;
            }
        }

        throw new NoEngineException(NoEngineException.guidanceFor(OperatingSystem.CURRENT_OS));
    }

    /// Attempts to find an engine without throwing.
    ///
    /// @return the available engine, or empty when none is usable on this platform
    public static Optional<ContainerEngine> findEngineIfAvailable() {
        try {
            return Optional.of(findEngine());
        } catch (NoEngineException e) {
            return Optional.empty();
        }
    }
}
