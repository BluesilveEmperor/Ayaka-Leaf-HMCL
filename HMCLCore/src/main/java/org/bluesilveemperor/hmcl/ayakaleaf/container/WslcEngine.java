// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.container;

import org.bluesilveemperor.hmcl.util.platform.OperatingSystem;
import org.bluesilveemperor.hmcl.util.platform.SystemUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/// Adapter for `wslc.exe`, the WSL built-in container CLI (WSL 3.0+) on Windows.
///
/// The command surface is highly docker-compatible. Notable differences handled here:
///
/// - container listing uses `list` instead of `ps`;
/// - data volumes are VHD-backed and created with `-d vhd -o SizeBytes=20GB`
///   (dynamically expanding, no upfront space reservation).
@NotNullByDefault
public final class WslcEngine implements ContainerEngine {

    /// VHD volume capacity ceiling (dynamic expansion; not reserved upfront).
    private static final String VHD_VOLUME_SIZE = "20GB";

    /// The wslc.exe executable file name.
    private static final String EXE_NAME = OperatingSystem.CURRENT_OS == OperatingSystem.WINDOWS ? "wslc.exe" : "wslc";

    /// Resolves the wslc executable: known install locations first, then `PATH`.
    private static @Nullable Path findExecutable() {
        if (OperatingSystem.CURRENT_OS == OperatingSystem.WINDOWS) {
            String programFiles = System.getenv("ProgramFiles");
            if (programFiles != null) {
                Path candidate = Path.of(programFiles, "WSL", EXE_NAME);
                if (Files.isExecutable(candidate)) {
                    return candidate;
                }
            }
            String programFilesX86 = System.getenv("ProgramFiles(x86)");
            if (programFilesX86 != null) {
                Path candidate = Path.of(programFilesX86, "WSL", EXE_NAME);
                if (Files.isExecutable(candidate)) {
                    return candidate;
                }
            }
        }
        return SystemUtils.which(EXE_NAME);
    }

    private final @Nullable Path executablePath;

    /// Creates the wslc adapter, resolving the executable lazily on first use.
    public WslcEngine() {
        this.executablePath = findExecutable();
    }

    @Override
    public String getName() {
        return "wslc";
    }

    @Override
    public String getDisplayName() {
        return "WSL 容器（wslc）";
    }

    @Override
    public boolean isAvailable() {
        @Nullable Path path = executablePath;
        if (path == null || !Files.isExecutable(path)) {
            return false;
        }
        EngineResult probe = execute(List.of("version"), 15_000);
        return probe.isSuccess();
    }

    @Override
    public String containerListCommand() {
        return "list";
    }

    @Override
    public List<String> volumeCreateExtraArgs() {
        List<String> extra = new ArrayList<>();
        extra.add("-d");
        extra.add("vhd");
        extra.add("-o");
        extra.add("SizeBytes=" + VHD_VOLUME_SIZE);
        return extra;
    }

    @Override
    public EngineResult execute(List<String> args, long timeoutMillis) {
        @Nullable Path path = executablePath;
        if (path == null) {
            return EngineResult.failure("未找到 wslc.exe（WSL 容器工具需要 WSL 3.0+）");
        }
        return ProcessRunner.run(path, args, timeoutMillis);
    }
}
