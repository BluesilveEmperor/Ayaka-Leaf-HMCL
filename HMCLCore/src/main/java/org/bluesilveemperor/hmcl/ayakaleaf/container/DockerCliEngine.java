// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.container;

import org.bluesilveemperor.hmcl.util.platform.SystemUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/// Adapter for docker-CLI-compatible engines (docker, podman) on Linux, macOS and Windows.
///
/// The executable is resolved once from the given command name (or absolute path) and
/// verified with a `version` probe. All command executions spawn a fresh process and
/// capture both output streams concurrently to avoid pipe-buffer deadlocks.
@NotNullByDefault
public final class DockerCliEngine implements ContainerEngine {

    private final String executable;
    private final String displayName;
    private final @Nullable Path executablePath;

    /// Creates an adapter for the given docker-compatible CLI command.
    ///
    /// @param command the CLI command name, e.g. `docker` or `podman`
    /// @param displayName the user-facing engine display name
    public DockerCliEngine(String command, String displayName) {
        this.executable = command;
        this.displayName = displayName;
        this.executablePath = SystemUtils.which(command);
    }

    /// Creates a `docker` CLI adapter.
    public DockerCliEngine() {
        this("docker", "Docker");
    }

    @Override
    public String getName() {
        return executable;
    }

    @Override
    public String getDisplayName() {
        return displayName;
    }

    @Override
    public boolean isAvailable() {
        @Nullable Path path = executablePath;
        if (path == null || !Files.isExecutable(path)) {
            return false;
        }
        return execute(List.of("version"), 15_000).isSuccess();
    }

    @Override
    public EngineResult execute(List<String> args, long timeoutMillis) {
        @Nullable Path path = executablePath;
        if (path == null) {
            return EngineResult.failure("未找到容器引擎命令 " + executable);
        }
        return ProcessRunner.run(path, args, timeoutMillis);
    }
}
