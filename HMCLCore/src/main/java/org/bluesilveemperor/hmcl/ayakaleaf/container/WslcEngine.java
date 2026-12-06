// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.container;

import org.bluesilveemperor.hmcl.util.platform.OperatingSystem;
import org.bluesilveemperor.hmcl.util.platform.SystemUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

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

    /// The resolved `wslc.exe` path, or `null` when not installed.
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

    /// The base64 chunk size for the exec-based copy fallbacks, kept
    /// under the host command-line length limits.
    private static final int BASE64_CHUNK_SIZE = 20_000;

    /// The chunk-upload budget for the exec-based copy fallbacks.
    private static final long CHUNK_TIMEOUT_MILLIS = 60_000;

    @Override
    public EngineResult copyFromContainer(String container, String containerPath, String localPath,
                                          long timeoutMillis) {
        // wslc 3.x converges cp into the `container cp` subcommand (the
        // top-level `wslc cp` is unavailable on some builds, e.g. 3.0.1);
        // the semantics match `docker cp`.
        EngineResult result = execute(List.of("container", "cp",
                container + ":" + containerPath, localPath), timeoutMillis);
        if (result.isSuccess()) {
            return result;
        }
        // Fallback for builds with a broken/missing cp subcommand:
        // stream the single file out as base64 and decode on the host.
        return copyFromContainerViaBase64(container, containerPath, localPath, timeoutMillis, result);
    }

    @Override
    public EngineResult copyToContainer(String container, String localPath, String containerPath,
                                        long timeoutMillis) {
        EngineResult result = execute(List.of("container", "cp",
                localPath, container + ":" + containerPath), timeoutMillis);
        if (result.isSuccess()) {
            return result;
        }
        // Fallback for builds with a broken/missing cp subcommand:
        // chunked base64 upload through exec, mirroring the symbol-patch
        // upload channel.
        return copyToContainerViaBase64(container, localPath, containerPath, timeoutMillis, result);
    }

    /// Streams one container file out as base64 and writes the decoded
    /// bytes to the host destination; any failure returns the original
    /// cp failure so callers see the primary error.
    private EngineResult copyFromContainerViaBase64(String container, String containerPath, String localPath,
                                                    long timeoutMillis, EngineResult cpFailure) {
        EngineResult encoded = exec(container, List.of("sh", "-c",
                "base64 '" + containerPath + "'"), timeoutMillis);
        if (!encoded.isSuccess()) {
            return cpFailure;
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(encoded.stdout().replaceAll("\\s+", ""));
            Path destination = Path.of(localPath);
            Path parent = destination.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.write(destination, decoded);
            return new EngineResult(0, "", "");
        } catch (IOException | IllegalArgumentException broken) {
            return cpFailure;
        }
    }

    /// Uploads one host file into the container through chunked base64
    /// exec calls; any failure returns the original cp failure.
    private EngineResult copyToContainerViaBase64(String container, String localPath, String containerPath,
                                                  long timeoutMillis, EngineResult cpFailure) {
        Path source = Path.of(localPath);
        if (!Files.isRegularFile(source)) {
            // The fallback only supports single files; directories need cp.
            return cpFailure;
        }
        String payload;
        try {
            payload = Base64.getEncoder().encodeToString(Files.readAllBytes(source));
        } catch (IOException unreadable) {
            return cpFailure;
        }
        String tempFile = "/tmp/ayaka-cp-" + Integer.toHexString(ThreadLocalRandom.current().nextInt()) + ".b64";
        try {
            int slash = containerPath.lastIndexOf('/');
            String parentDir = slash <= 0 ? null : containerPath.substring(0, slash);
            if (parentDir != null) {
                EngineResult mkdir = exec(container, List.of("sh", "-c",
                        "mkdir -p '" + parentDir + "'"), 15_000);
                if (!mkdir.isSuccess()) {
                    return cpFailure;
                }
            }
            if (payload.isEmpty()) {
                EngineResult truncate = exec(container, List.of("sh", "-c",
                        ": > '" + containerPath + "'"), CHUNK_TIMEOUT_MILLIS);
                return truncate.isSuccess() ? new EngineResult(0, "", "") : cpFailure;
            }
            for (int i = 0; i < payload.length(); i += BASE64_CHUNK_SIZE) {
                String chunk = payload.substring(i, Math.min(BASE64_CHUNK_SIZE, payload.length() - i));
                String redirect = i == 0 ? ">" : ">>";
                // The base64 alphabet contains no quotes, so single-quoting
                // the chunk is safe.
                EngineResult upload = exec(container, List.of("sh", "-c",
                        "printf '%s' '" + chunk + "' " + redirect + " '" + tempFile + "'"), CHUNK_TIMEOUT_MILLIS);
                if (!upload.isSuccess()) {
                    return cpFailure;
                }
            }
            EngineResult decode = exec(container, List.of("sh", "-c",
                    "base64 -d '" + tempFile + "' > '" + containerPath + "'"), timeoutMillis);
            if (!decode.isSuccess()) {
                return cpFailure;
            }
            return new EngineResult(0, "", "");
        } finally {
            // Best-effort cleanup of the staging file.
            exec(container, List.of("sh", "-c", "rm -f '" + tempFile + "'"), 15_000);
        }
    }
}
