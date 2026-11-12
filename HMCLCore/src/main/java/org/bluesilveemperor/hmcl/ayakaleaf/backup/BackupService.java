// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.backup;

import org.bluesilveemperor.hmcl.ayakaleaf.container.ContainerEngine;
import org.bluesilveemperor.hmcl.ayakaleaf.container.EngineDiscovery;
import org.bluesilveemperor.hmcl.ayakaleaf.container.EngineResult;
import org.bluesilveemperor.hmcl.ayakaleaf.container.NoEngineException;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafException;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafService;
import org.bluesilveemperor.hmcl.ayakaleaf.service.CancelToken;
import org.bluesilveemperor.hmcl.ayakaleaf.service.ContainerConstants;
import org.bluesilveemperor.hmcl.ayakaleaf.service.Localizer;
import org.jetbrains.annotations.NotNullByDefault;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// Backs up and restores the AyakaLeaf service stack data through a helper
/// container: the same container engine mounts a data volume and the host
/// archive directory, then `tar` streams the volume content between them
/// (plan decision: helper container + tar, the cross-platform unified
/// approach — no engine-specific volume file access).
///
/// A full backup additionally packs the encrypted credentials export, the
/// launcher settings and the local user database into one timestamped zip.
/// Restores are refused while any service container is still running, and
/// volume names coming out of an archive are validated against a whitelist
/// so a hostile archive cannot overwrite foreign volumes.
///
/// All methods are <b>blocking</b> and must be called from an I/O scheduler
/// (see `Schedulers.io()`), never on the JavaFX application thread.
@NotNullByDefault
public final class BackupService {

    private BackupService() {
    }

    /// The helper image used for the tar export/import runs.
    ///
    /// Deliberately the MongoDB image already required by the deployment:
    /// it is Debian-based (ships `tar`, `gzip` and `find`) and guaranteed
    /// to be present locally, so a backup never triggers an extra image
    /// download. Its entrypoint `exec`s any non-mongo command unchanged.
    private static final String HELPER_IMAGE = ContainerConstants.MONGO_IMAGE;

    /// The hard timeout of a single helper run: tarring a large volume can
    /// legitimately take many minutes on slow disks.
    private static final long ARCHIVE_TIMEOUT_MILLIS = 1_800_000;

    /// The timestamp embedded in generated archive file names.
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    /// The file locations and active volumes of the current workspace, bound
    /// once during launcher initialization.
    private static volatile Locations locations;

    /// The text formatter, bound together with the locations; falls back to
    /// returning the raw key so an uninitialized service stays observable.
    private static volatile Localizer localizer = (key, args) -> key;

    /// The workspace file locations consumed by the backup service.
    ///
    /// Implemented on the launcher side because every path is a per-workspace
    /// setting owned by the settings manager, which the core module cannot
    /// see.
    @NotNullByDefault
    public interface Locations {

        /// Returns the directory holding the generated archives.
        Path backupDirectory();

        /// Returns the data volumes required by the current configuration.
        List<String> activeDataVolumes();

        /// Returns the `ayakaleaf-settings.json` location.
        Path settingsFile();

        /// Returns the `local-users.json` location.
        Path localUsersFile();

        /// Returns the SecretBox key file location (`ayakaleaf.key`).
        Path secretKeyFile();

        /// Returns the encrypted secrets file location (`ayakaleaf-private.json`).
        Path secretsFile();

        /// Returns the encrypted server credentials location (`ayakaleaf-accounts.json`).
        Path accountsFile();
    }

    /// Binds the workspace locations and the text formatter.
    ///
    /// @param binding the per-workspace file locations
    /// @param text the localizer formatting progress and error messages
    public static void initialize(Locations binding, Localizer text) {
        locations = Objects.requireNonNull(binding);
        localizer = Objects.requireNonNull(text);
    }

    /// Formats an i18n key through the bound localizer.
    private static String tr(String key, Object... args) {
        return localizer.format(key, args);
    }

    /// Returns the bound locations.
    private static Locations requireLocations() {
        Locations binding = locations;
        if (binding == null) {
            throw new IllegalStateException("BackupService has not been initialized");
        }
        return binding;
    }

    /// Returns the backup directory of the current workspace.
    public static Path backupDirectory() {
        return requireLocations().backupDirectory();
    }

    /// The volume names a restore may touch: the four base data volumes plus
    /// the Git-Bridge volume.
    private static final List<String> RESTORABLE_VOLUMES = buildRestorableVolumes();

    /// Builds the restorable volume whitelist.
    private static List<String> buildRestorableVolumes() {
        List<String> volumes = new ArrayList<>(ContainerConstants.BASE_DATA_VOLUMES);
        volumes.add(ContainerConstants.VOLUME_GIT_BRIDGE_DATA);
        return List.copyOf(volumes);
    }

    /// Rejects a volume name outside the restore whitelist.
    private static void requireKnownVolume(String volume) throws AyakaleafException {
        if (!RESTORABLE_VOLUMES.contains(volume)) {
            throw new AyakaleafException(tr("ayaka.backup.error.unknown_volume", volume));
        }
    }

    // ------------------------------------------------------------------
    // Single-volume backup and restore
    // ------------------------------------------------------------------

    /// Backs up one data volume into the backup directory through a helper
    /// container (`tar czf` over a read-only volume mount). The service may
    /// be running; stop it first for a consistent snapshot.
    ///
    /// @param volume the volume name, validated against the whitelist
    /// @param progress receives localized step descriptions
    /// @param cancelToken cooperative cancellation shared with the UI
    /// @return the generated `{volume}-{timestamp}.tar.gz` path
    /// @throws NoEngineException when no container engine is available
    /// @throws AyakaleafException when the volume is unknown or the export fails
    public static Path backupVolume(String volume, Consumer<String> progress, CancelToken cancelToken)
            throws NoEngineException, AyakaleafException {
        Locations binding = requireLocations();
        requireKnownVolume(volume);
        cancelToken.throwIfCancelled();
        ContainerEngine engine = EngineDiscovery.findEngine();

        Path backupDir = binding.backupDirectory();
        createDirectories(backupDir);
        String fileName = volume + "-" + TIMESTAMP.format(LocalDateTime.now()) + ".tar.gz";
        progress.accept(tr("ayaka.backup.step.volume", volume));
        return exportVolume(engine, volume, backupDir.resolve(fileName));
    }

    /// Restores one data volume from a `tar.gz` archive through a helper
    /// container (`tar xzf` over a volume mount, cleared first). The service
    /// stack must be stopped; the archive name is not required to encode the
    /// volume name.
    ///
    /// @param volume the target volume name, validated against the whitelist
    /// @param archive the `tar.gz` archive produced by [backupVolume]
    /// @param progress receives localized step descriptions
    /// @param cancelToken cooperative cancellation shared with the UI
    /// @throws NoEngineException when no container engine is available
    /// @throws AyakaleafException when the stack is running, the volume is
    ///         unknown or the import fails
    public static void restoreVolume(String volume, Path archive, Consumer<String> progress, CancelToken cancelToken)
            throws NoEngineException, AyakaleafException {
        requireKnownVolume(volume);
        requireExistingArchive(archive);
        cancelToken.throwIfCancelled();
        ContainerEngine engine = EngineDiscovery.findEngine();
        requireStackStopped(engine);

        progress.accept(tr("ayaka.backup.step.restore_volume", volume));
        ensureVolumeExists(engine, volume);
        importVolume(engine, volume, archive);
    }

    // ------------------------------------------------------------------
    // Full backup and restore
    // ------------------------------------------------------------------

    /// Creates a full backup: every active data volume exported through the
    /// helper container, the encrypted credentials export (SecretBox key,
    /// encrypted secrets, encrypted server accounts), the
    /// `ayakaleaf-settings.json` launcher settings and the `local-users.json`
    /// local user database, packed into one
    /// `ayakaleaf-full-backup-{timestamp}.zip` in the backup directory.
    ///
    /// @param progress receives localized step descriptions
    /// @param cancelToken cooperative cancellation shared with the UI
    /// @return the generated zip path
    /// @throws NoEngineException when no container engine is available
    /// @throws AyakaleafException when any export or the packaging fails
    public static Path createFullBackup(Consumer<String> progress, CancelToken cancelToken)
            throws NoEngineException, AyakaleafException {
        Locations binding = requireLocations();
        ContainerEngine engine = EngineDiscovery.findEngine();

        Path destFile = binding.backupDirectory().resolve(
                "ayakaleaf-full-backup-" + TIMESTAMP.format(LocalDateTime.now()) + ".zip");
        createDirectories(binding.backupDirectory());
        Path staging;
        try {
            staging = Files.createTempDirectory("ayakaleaf-full-backup-");
        } catch (IOException e) {
            throw new AyakaleafException(tr("ayaka.backup.error.staging") + "\n" + e.getMessage());
        }
        try {
            Path volumesDir = staging.resolve("volumes");
            Path configDir = staging.resolve("config");
            Path privateDir = staging.resolve("private");
            createDirectories(volumesDir);
            createDirectories(configDir);
            createDirectories(privateDir);

            // 1. Data volumes (consistent snapshot best served by a stopped stack).
            for (String volume : binding.activeDataVolumes()) {
                cancelToken.throwIfCancelled();
                progress.accept(tr("ayaka.backup.step.volume", volume));
                exportVolume(engine, volume, volumesDir.resolve(volume + ".tar.gz"));
            }

            // 2. Encrypted credentials export: the SecretBox key makes the
            //    encrypted files restorable on a fresh installation.
            cancelToken.throwIfCancelled();
            progress.accept(tr("ayaka.backup.step.credentials"));
            copyIfExists(binding.secretKeyFile(), privateDir.resolve("ayakaleaf.key"));
            copyIfExists(binding.secretsFile(), privateDir.resolve("ayakaleaf-private.json"));
            copyIfExists(binding.accountsFile(), privateDir.resolve("ayakaleaf-accounts.json"));

            // 3. Local user database and launcher settings.
            progress.accept(tr("ayaka.backup.step.users"));
            copyIfExists(binding.localUsersFile(), configDir.resolve("local-users.json"));
            progress.accept(tr("ayaka.backup.step.settings"));
            copyIfExists(binding.settingsFile(), configDir.resolve("ayakaleaf-settings.json"));

            // 4. Pack everything into the timestamped zip.
            progress.accept(tr("ayaka.backup.step.pack"));
            zipDirectory(staging, destFile);
            return destFile;
        } finally {
            deleteRecursively(staging);
        }
    }

    /// Restores a full backup produced by [createFullBackup]: unpacks the
    /// zip to a staging directory, restores every listed data volume through
    /// the helper container (volume names validated against the whitelist)
    /// and copies the settings, user database and encrypted credentials back
    /// to their workspace locations.
    ///
    /// The service stack must be stopped. The restored settings and users
    /// take effect after a launcher restart, mirroring the reference
    /// behavior.
    ///
    /// @param zipPath the full backup zip
    /// @param progress receives localized step descriptions
    /// @param cancelToken cooperative cancellation shared with the UI
    /// @throws NoEngineException when no container engine is available
    /// @throws AyakaleafException when the stack is running, the archive is
    ///         unsafe or any restore step fails
    public static void restoreFullBackup(Path zipPath, Consumer<String> progress, CancelToken cancelToken)
            throws NoEngineException, AyakaleafException {
        Locations binding = requireLocations();
        requireExistingArchive(zipPath);
        ContainerEngine engine = EngineDiscovery.findEngine();
        requireStackStopped(engine);

        Path staging;
        try {
            staging = Files.createTempDirectory("ayakaleaf-full-restore-");
        } catch (IOException e) {
            throw new AyakaleafException(tr("ayaka.backup.error.staging") + "\n" + e.getMessage());
        }
        try {
            progress.accept(tr("ayaka.backup.step.extract"));
            unzipArchive(zipPath, staging);

            // 1. Data volumes, names validated against the whitelist so a
            //    hostile archive cannot overwrite foreign volumes.
            Path volumesDir = staging.resolve("volumes");
            if (Files.isDirectory(volumesDir)) {
                for (Path archive : listTarArchives(volumesDir)) {
                    cancelToken.throwIfCancelled();
                    String fileName = archive.getFileName().toString();
                    String volume = fileName.substring(0, fileName.length() - ".tar.gz".length());
                    requireKnownVolume(volume);
                    progress.accept(tr("ayaka.backup.step.restore_volume", volume));
                    ensureVolumeExists(engine, volume);
                    importVolume(engine, volume, archive);
                }
            }

            // 2. Launcher settings and local user database.
            cancelToken.throwIfCancelled();
            progress.accept(tr("ayaka.backup.step.restore_files"));
            Path configDir = staging.resolve("config");
            Path privateDir = staging.resolve("private");
            copyIfExists(configDir.resolve("ayakaleaf-settings.json"), binding.settingsFile());
            copyIfExists(configDir.resolve("local-users.json"), binding.localUsersFile());

            // 3. Encrypted credentials export.
            copyIfExists(privateDir.resolve("ayakaleaf.key"), binding.secretKeyFile());
            copyIfExists(privateDir.resolve("ayakaleaf-private.json"), binding.secretsFile());
            copyIfExists(privateDir.resolve("ayakaleaf-accounts.json"), binding.accountsFile());
        } finally {
            deleteRecursively(staging);
        }
    }

    /// Lists the `*.tar.gz` volume archives of an unpacked backup's volumes
    /// directory.
    private static List<Path> listTarArchives(Path volumesDir) throws AyakaleafException {
        try (Stream<Path> paths = Files.list(volumesDir)) {
            return paths.filter(path -> path.getFileName().toString().endsWith(".tar.gz")).toList();
        } catch (IOException e) {
            throw new AyakaleafException(tr("ayaka.backup.error.extract_failed") + "\n" + e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // Helper container plumbing
    // ------------------------------------------------------------------

    /// Exports a volume to `targetFile` with one helper run: the volume is
    /// mounted read-only, the target's parent directory is mounted at
    /// `/backup`, and `tar czf` streams the content across.
    private static Path exportVolume(ContainerEngine engine, String volume, Path targetFile)
            throws AyakaleafException {
        Path parent = targetFile.getParent();
        EngineResult result = engine.execute(List.of(
                "run", "--rm",
                "-v", volume + ":/volume:ro",
                "-v", parent.toString() + ":/backup",
                HELPER_IMAGE,
                "tar", "czf", "/backup/" + targetFile.getFileName(), "-C", "/volume", "."),
                ARCHIVE_TIMEOUT_MILLIS);
        if (!result.isSuccess()) {
            throw new AyakaleafException(tr("ayaka.backup.error.volume_failed", volume)
                    + "\n" + result.getErrorText());
        }
        return targetFile;
    }

    /// Imports a `tar.gz` archive into a volume with two helper runs: the
    /// volume is cleared first (`find -delete`, so dotfiles go too), then
    /// `tar xzf` unpacks the archive over the volume mount.
    private static void importVolume(ContainerEngine engine, String volume, Path archive)
            throws AyakaleafException {
        EngineResult clear = engine.execute(List.of(
                "run", "--rm",
                "-v", volume + ":/volume",
                HELPER_IMAGE,
                "find", "/volume", "-mindepth", "1", "-delete"),
                ARCHIVE_TIMEOUT_MILLIS);
        if (!clear.isSuccess()) {
            throw new AyakaleafException(tr("ayaka.backup.error.restore_failed", volume)
                    + "\n" + clear.getErrorText());
        }
        Path parent = archive.getParent();
        EngineResult extract = engine.execute(List.of(
                "run", "--rm",
                "-v", volume + ":/volume",
                "-v", parent.toString() + ":/backup",
                HELPER_IMAGE,
                "tar", "xzf", "/backup/" + archive.getFileName(), "-C", "/volume"),
                ARCHIVE_TIMEOUT_MILLIS);
        if (!extract.isSuccess()) {
            throw new AyakaleafException(tr("ayaka.backup.error.restore_failed", volume)
                    + "\n" + extract.getErrorText());
        }
    }

    /// Creates the volume when it does not exist yet (a restore may target a
    /// workspace that never deployed the stack).
    private static void ensureVolumeExists(ContainerEngine engine, String volume) throws AyakaleafException {
        if (engine.volumeExists(volume)) {
            return;
        }
        EngineResult result = engine.createVolume(volume);
        if (!result.isSuccess()) {
            throw new AyakaleafException(tr("ayaka.backup.error.volume_create", volume)
                    + "\n" + result.getErrorText());
        }
    }

    /// Refuses the operation while any service container is still running:
    /// restoring into a volume the stack is writing to would corrupt data.
    private static void requireStackStopped(ContainerEngine engine) throws AyakaleafException {
        for (String name : List.of(ContainerConstants.MONGO_CONTAINER, ContainerConstants.REDIS_CONTAINER,
                ContainerConstants.OVERLEAF_CONTAINER, ContainerConstants.GIT_BRIDGE_CONTAINER)) {
            if (AyakaleafService.isContainerRunning(engine, name)) {
                throw new AyakaleafException(tr("ayaka.backup.error.not_stopped", name));
            }
        }
    }

    /// Rejects a missing archive path.
    private static void requireExistingArchive(Path archive) throws AyakaleafException {
        if (!Files.exists(archive)) {
            throw new AyakaleafException(tr("ayaka.backup.error.missing_archive", archive));
        }
    }

    // ------------------------------------------------------------------
    // File plumbing
    // ------------------------------------------------------------------

    /// Creates a directory (and parents), mapping failures to the localized
    /// backup error.
    private static void createDirectories(Path dir) throws AyakaleafException {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new AyakaleafException(tr("ayaka.backup.error.directory") + "\n" + e.getMessage());
        }
    }

    /// Copies a file when it exists; a missing source is silently skipped so
    /// optional parts (accounts, users) never fail a backup.
    private static void copyIfExists(Path source, Path target) throws AyakaleafException {
        if (!Files.exists(source)) {
            return;
        }
        try {
            Files.createDirectories(target.getParent());
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new AyakaleafException(tr("ayaka.backup.error.file_copy", source) + "\n" + e.getMessage());
        }
    }

    /// Zips a directory tree into `zipFile`; entry names are the relative
    /// paths with `/` separators.
    private static void zipDirectory(Path sourceDir, Path zipFile) throws AyakaleafException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(zipFile), StandardCharsets.UTF_8);
             Stream<Path> paths = Files.walk(sourceDir)) {
            for (Path file : paths.filter(Files::isRegularFile).toList()) {
                String entryName = sourceDir.relativize(file).toString().replace('\\', '/');
                zip.putNextEntry(new ZipEntry(entryName));
                Files.copy(file, zip);
                zip.closeEntry();
            }
        } catch (IOException e) {
            throw new AyakaleafException(tr("ayaka.backup.error.pack_failed") + "\n" + e.getMessage());
        }
    }

    /// Unzips an archive into `targetDir`, rejecting entries that escape the
    /// target directory (zip-slip guard).
    private static void unzipArchive(Path zipFile, Path targetDir) throws AyakaleafException {
        Path normalizedRoot = targetDir.toAbsolutePath().normalize();
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(zipFile), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.getName().isEmpty()) {
                    continue;
                }
                Path target = normalizedRoot.resolve(entry.getName()).normalize();
                if (!target.startsWith(normalizedRoot)) {
                    throw new AyakaleafException(tr("ayaka.backup.error.zip_slip", entry.getName()));
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(zip, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        } catch (IOException e) {
            throw new AyakaleafException(tr("ayaka.backup.error.extract_failed") + "\n" + e.getMessage());
        }
    }

    /// Deletes a directory tree best-effort; failures only warn because a
    /// leftover temporary directory never breaks a finished backup.
    private static void deleteRecursively(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    LOG.warning("[AyakaLeaf] failed to clean up " + path, e);
                }
            });
        } catch (IOException e) {
            LOG.warning("[AyakaLeaf] failed to clean up " + dir, e);
        }
    }
}
