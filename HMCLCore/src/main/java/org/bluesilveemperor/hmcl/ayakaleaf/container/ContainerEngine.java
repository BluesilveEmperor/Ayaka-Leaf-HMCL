// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.container;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/// Abstract container engine with a docker-CLI-compatible command surface.
///
/// Implementations adapt concrete engines (docker/podman CLI, wslc.exe) to the unified
/// command contract used by the Ayakaleaf service stack. All methods are
/// <b>blocking</b>; callers must invoke them on an I/O scheduler
/// (see `Schedulers.io()`), never on the JavaFX application thread.
@NotNullByDefault
public interface ContainerEngine {

    /// Returns the short machine name of this engine, e.g. `docker`, `podman` or `wslc`.
    String getName();

    /// Returns the user-facing display name of this engine.
    String getDisplayName();

    /// Returns whether the engine executable exists and answers a version probe.
    boolean isAvailable();

    /// Executes a raw engine command.
    ///
    /// @param args the arguments following the engine executable, e.g. `["ps", "-a"]`
    /// @param timeoutMillis the hard timeout in milliseconds; the process tree is killed on expiry
    /// @return the captured result, never `null`
    EngineResult execute(List<String> args, long timeoutMillis);

    /// Returns the command verb used to list containers, e.g. `ps` (docker) or `list` (wslc).
    default String containerListCommand() {
        return "ps";
    }

    /// Returns extra arguments appended to `volume create` for this engine.
    ///
    /// The default returns an empty list (plain named volumes).
    default List<String> volumeCreateExtraArgs() {
        return List.of();
    }

    /// Returns whether a container with the given name exists (any state).
    default boolean containerExists(String name) {
        return execute(List.of("inspect", name), 30_000).isSuccess();
    }

    /// Inspects a container and returns the raw JSON stdout, or `null` when the container is missing.
    default @Nullable String inspectContainer(String name) {
        EngineResult result = execute(List.of("inspect", name), 30_000);
        return result.isSuccess() ? result.stdout() : null;
    }

    /// Pulls an image from its registry.
    default EngineResult pull(String image) {
        return execute(List.of("pull", image), 1_800_000);
    }

    /// Loads an image tarball (docker-save archive format).
    default EngineResult load(String tarPath) {
        return execute(List.of("load", "-i", tarPath), 1_800_000);
    }

    /// Returns whether an image with the given reference (`repository:tag`) exists locally.
    ///
    /// Covers both pulled and tar-imported images; used by deployment to skip
    /// re-pulling images that are already present on the engine.
    default boolean imageExists(String reference) {
        return execute(List.of("inspect", reference), 30_000).isSuccess();
    }

    /// Removes an image by `repository:tag`.
    default EngineResult removeImage(String repository, String tag) {
        return execute(List.of("rmi", repository + ":" + tag), 120_000);
    }

    /// Runs a new container with the given raw `run` arguments (excluding the verb itself).
    default EngineResult run(List<String> runArgs) {
        List<String> args = new ArrayList<>();
        args.add("run");
        args.addAll(runArgs);
        return execute(args, 300_000);
    }

    /// Starts an existing stopped container.
    default EngineResult start(String name) {
        return execute(List.of("start", name), 120_000);
    }

    /// Stops a running container.
    default EngineResult stop(String name) {
        return execute(List.of("stop", name), 120_000);
    }

    /// Removes a container.
    default EngineResult rm(String name) {
        return execute(List.of("rm", name), 120_000);
    }

    /// Executes a command inside a running container.
    default EngineResult exec(String container, List<String> command, long timeoutMillis) {
        List<String> args = new ArrayList<>();
        args.add("exec");
        args.add(container);
        args.addAll(command);
        return execute(args, timeoutMillis);
    }

    /// Copies a file or directory from inside a container to the host
    /// (plan decision R4).
    ///
    /// The default implementation follows the `docker cp` CLI semantics:
    /// `containerPath` is resolved inside the container, `localPath` is
    /// the host destination (the parent directory must exist), and an
    /// existing destination is overwritten. Engines with a deviating cp
    /// surface override this.
    ///
    /// @param container the container name
    /// @param containerPath the container-internal source path
    /// @param localPath the host destination path
    /// @param timeoutMillis the hard timeout in milliseconds
    /// @return the captured result; success means the copy completed
    default EngineResult copyFromContainer(String container, String containerPath, String localPath,
                                           long timeoutMillis) {
        return execute(List.of("cp", container + ":" + containerPath, localPath), timeoutMillis);
    }

    /// Copies a host file or directory into a container (plan decision
    /// R4).
    ///
    /// The default implementation follows the `docker cp` CLI semantics:
    /// `localPath` is the host source, `containerPath` is the
    /// container-internal destination (the parent directory must exist),
    /// and an existing destination is overwritten. Engines with a
    /// deviating cp surface override this.
    ///
    /// @param container the container name
    /// @param localPath the host source path
    /// @param containerPath the container-internal destination path
    /// @param timeoutMillis the hard timeout in milliseconds
    /// @return the captured result; success means the copy completed
    default EngineResult copyToContainer(String container, String localPath, String containerPath,
                                         long timeoutMillis) {
        return execute(List.of("cp", localPath, container + ":" + containerPath), timeoutMillis);
    }

    /// Returns the tail of a container log.
    default EngineResult logs(String container, int tail) {
        return execute(List.of("logs", "--tail", String.valueOf(tail), container), 30_000);
    }

    /// Returns the raw `--format json` stdout of the container listing (all states).
    default @Nullable String psJson() {
        EngineResult result = execute(List.of(containerListCommand(), "-a", "--format", "json"), 30_000);
        return result.isSuccess() ? result.stdout() : null;
    }

    /// Returns the raw `--format json` stdout of the image listing.
    default @Nullable String imagesJson() {
        EngineResult result = execute(List.of("images", "--format", "json"), 30_000);
        return result.isSuccess() ? result.stdout() : null;
    }

    /// Creates a named data volume.
    default EngineResult createVolume(String name) {
        List<String> args = new ArrayList<>();
        args.add("volume");
        args.add("create");
        args.add(name);
        args.addAll(volumeCreateExtraArgs());
        return execute(args, 120_000);
    }

    /// Returns whether a named data volume exists.
    default boolean volumeExists(String name) {
        return execute(List.of("volume", "inspect", name), 30_000).isSuccess();
    }

    /// Creates a service network; an existing network is treated as success.
    default EngineResult createNetwork(String name) {
        return execute(List.of("network", "create", name), 120_000);
    }

    /// Returns whether a network exists.
    default boolean networkExists(String name) {
        return execute(List.of("network", "inspect", name), 30_000).isSuccess();
    }
}
