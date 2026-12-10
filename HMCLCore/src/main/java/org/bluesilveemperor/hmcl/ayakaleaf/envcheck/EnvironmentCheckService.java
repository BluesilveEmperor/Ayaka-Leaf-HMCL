// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.envcheck;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bluesilveemperor.hmcl.ayakaleaf.container.ContainerEngine;
import org.bluesilveemperor.hmcl.ayakaleaf.container.EngineDiscovery;
import org.bluesilveemperor.hmcl.ayakaleaf.container.EngineResult;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// Environment self-check service (US10, FR-039–FR-041): probes every
/// platform container engine, classifies how a missing engine can be
/// repaired, and persists the passed marker so later launches and
/// deployments fast-pass without re-probing.
///
/// All probing methods are <b>blocking</b> (they spawn engine processes);
/// callers must invoke them on an I/O scheduler (`Schedulers.io()`), never
/// on the JavaFX application thread. The checks are stateless and can be
/// retried at any time.
@NotNullByDefault
public final class EnvironmentCheckService {

    private EnvironmentCheckService() {
    }

    /// The injected passed-marker file (`state/env-check-passed.json`),
    /// wired once by [initialize].
    private static @Nullable Path markerFile;

    /// Extracts the version token from `Version: x.y.z` probe lines.
    private static final Pattern VERSION_LINE = Pattern.compile("Version:\\s*(\\S+)", Pattern.CASE_INSENSITIVE);

    /// The hard timeout of one engine probe.
    private static final long PROBE_TIMEOUT_MILLIS = 15_000;

    /// Wires the persisted passed-marker file (FR-040); idempotent.
    ///
    /// @param markerFile the marker file path, normally `state/env-check-passed.json`
    ///                    under the launcher state directory
    public static void initialize(Path markerFile) {
        if (EnvironmentCheckService.markerFile == null) {
            EnvironmentCheckService.markerFile = markerFile;
        }
    }

    /// Runs every engine check for the current platform (FR-039), blocking.
    ///
    /// @return one check item per candidate engine, in platform preference order
    public static List<CheckItem> checkAll() {
        List<CheckItem> items = new ArrayList<>();
        for (ContainerEngine candidate : EngineDiscovery.candidates()) {
            items.add(checkEngine(candidate));
        }
        return items;
    }

    /// Rechecks the single engine with the given id (FR-039, retryable), blocking.
    ///
    /// @param id the engine machine name, e.g. `docker` or `podman`
    /// @return the fresh check item, or empty when the platform has no such candidate
    public static Optional<CheckItem> check(String id) {
        for (ContainerEngine candidate : EngineDiscovery.candidates()) {
            if (candidate.getName().equals(id)) {
                return Optional.of(checkEngine(candidate));
            }
        }
        return Optional.empty();
    }

    /// Returns whether the given items cover at least one engine and every item is available.
    public static boolean allAvailable(List<CheckItem> items) {
        return !items.isEmpty() && items.stream().allMatch(CheckItem::available);
    }

    /// Persists the passed marker (FR-040): later launches and deployments
    /// fast-pass through [lastCheckPassed] without re-probing.
    public static synchronized void markPassed() {
        MarkerState state = readMarker();
        writeMarker(new MarkerState(System.currentTimeMillis(), state.firstRunGuidedAt()));
    }

    /// Returns whether the previous check persisted a passed marker (FR-040 fast path).
    public static synchronized boolean lastCheckPassed() {
        return readMarker().passedAt() > 0;
    }

    /// Clears the persisted passed marker, e.g. after an engine disappeared.
    public static synchronized void clearPassedMarker() {
        MarkerState state = readMarker();
        writeMarker(new MarkerState(0, state.firstRunGuidedAt()));
    }

    /// Marks the first-run auto guidance as already shown (FR-040: the
    /// automatic jump to the environment page happens at most once).
    public static synchronized void markFirstRunGuided() {
        MarkerState state = readMarker();
        writeMarker(new MarkerState(state.passedAt(), System.currentTimeMillis()));
    }

    /// Returns whether the first-run auto guidance already happened.
    public static synchronized boolean isFirstRunGuided() {
        return readMarker().firstRunGuidedAt() > 0;
    }

    /// Executes the official repair command of an automatically repairable
    /// item (FR-039), blocking. No current check item carries an automatic
    /// repair command on the supported platforms, so the manual guidance
    /// is returned instead of running anything.
    ///
    /// @param item the missing check item to repair
    /// @return the repair outcome; [RepairOutcome#submitted] is `true` only
    ///         when the command finished successfully
    public static RepairOutcome repair(CheckItem item) {
        return new RepairOutcome(false, item.guidance());
    }

    /// Probes one candidate engine: existence and version usability (FR-039).
    private static CheckItem checkEngine(ContainerEngine engine) {
        EngineResult probe = engine.execute(List.of("version"), PROBE_TIMEOUT_MILLIS);
        if (probe.isSuccess()) {
            return new CheckItem(engine.getName(), engine.getDisplayName(), true,
                    versionTextOf(probe), CheckItem.RepairKind.NONE, null, "");
        }
        // Exit code -1 means the executable could not be started at all
        // (missing or timed out); any other code means it exists but the
        // probe failed, e.g. the daemon is not running.
        boolean executableMissing = probe.exitCode() == -1;
        return missingItemFor(engine, probe, executableMissing);
    }

    /// Classifies a failed probe into the repair guidance (FR-039).
    private static CheckItem missingItemFor(ContainerEngine engine, EngineResult probe,
                                            boolean executableMissing) {
        String reason = firstLine(probe.getErrorText());
        if (executableMissing) {
            return new CheckItem(engine.getName(), engine.getDisplayName(), false,
                    "未安装 " + engine.getDisplayName(), CheckItem.RepairKind.MANUAL, null,
                    installGuidanceFor(engine.getName()));
        }
        return new CheckItem(engine.getName(), engine.getDisplayName(), false,
                reason.isBlank() ? "未能正常应答" : reason, CheckItem.RepairKind.MANUAL, null,
                engine.getDisplayName() + " 已安装但未能正常应答。请先启动它"
                        + "（Docker Desktop、`systemctl start docker` 或 `colima start`），"
                        + "确认版本命令成功后重测。");
    }

    /// Returns the manual installation guidance for a missing engine.
    private static String installGuidanceFor(String engineName) {
        return switch (engineName) {
            case "podman" -> "请安装 Podman：https://podman.io/getting-started/installation。";
            case "docker" -> "请安装 Docker 并确认 `docker` 命令在终端可用："
                    + "https://docs.docker.com/engine/install/。";
            default -> "请参考对应引擎的官方文档安装 " + engineName + "。";
        };
    }

    /// Extracts the version text from a successful probe, preferring the
    /// `Version:` line printed by docker-compatible CLIs and falling back
    /// to the first output line.
    private static String versionTextOf(EngineResult probe) {
        Matcher matcher = VERSION_LINE.matcher(probe.stdout());
        if (matcher.find()) {
            return matcher.group(1);
        }
        return probe.stdout().lines().map(String::trim)
                .filter(line -> !line.isEmpty())
                .findFirst().orElse("已安装");
    }

    /// Returns the first non-blank line of the text, truncated for display.
    private static String firstLine(String text) {
        String first = text.lines().map(String::trim)
                .filter(line -> !line.isEmpty())
                .findFirst().orElse("");
        return first.length() > 200 ? first.substring(0, 200) + "…" : first;
    }

    /// Reads the persisted marker state; a missing, unreadable or malformed
    /// file counts as never passed and never guided.
    private static MarkerState readMarker() {
        Path file = markerFile;
        if (file == null || !Files.isRegularFile(file)) {
            return MarkerState.EMPTY;
        }
        try {
            JsonObject root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            return new MarkerState(
                    root.has("passedAt") ? root.get("passedAt").getAsLong() : 0,
                    root.has("firstRunGuidedAt") ? root.get("firstRunGuidedAt").getAsLong() : 0);
        } catch (Throwable e) {
            LOG.warning("Failed to read the environment check marker " + file, e);
            return MarkerState.EMPTY;
        }
    }

    /// Persists the marker state; write failures are logged and ignored —
    /// the checks stay usable, only the fast pass is lost.
    private static void writeMarker(MarkerState state) {
        Path file = markerFile;
        if (file == null) {
            return;
        }
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            JsonObject root = new JsonObject();
            root.addProperty("passedAt", state.passedAt());
            root.addProperty("firstRunGuidedAt", state.firstRunGuidedAt());
            Files.writeString(file, root.toString(), StandardCharsets.UTF_8);
        } catch (Throwable e) {
            LOG.warning("Failed to write the environment check marker " + file, e);
        }
    }

    /// The persisted marker state: when the environment last passed every
    /// check and when the first-run guidance last happened; `0` = never.
    private record MarkerState(long passedAt, long firstRunGuidedAt) {

        /// The state of a workspace that never ran a check or guidance.
        private static final MarkerState EMPTY = new MarkerState(0, 0);
    }

    /// The outcome of a repair attempt (FR-039).
    ///
    /// @param submitted whether the official repair command finished successfully
    /// @param message the user-facing result text
    public record RepairOutcome(boolean submitted, String message) {
    }
}
