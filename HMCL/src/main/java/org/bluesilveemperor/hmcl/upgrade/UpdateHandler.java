// SPDX-FileCopyrightText: Copyright (C) 2020 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.upgrade;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import javafx.application.Platform;
import org.bluesilveemperor.hmcl.EntryPoint;
import org.bluesilveemperor.hmcl.Main;
import org.bluesilveemperor.hmcl.Metadata;
import org.bluesilveemperor.hmcl.util.platform.JavaRuntime;
import org.bluesilveemperor.hmcl.setting.SettingsManager;
import org.bluesilveemperor.hmcl.task.Task;
import org.bluesilveemperor.hmcl.task.Schedulers;
import org.bluesilveemperor.hmcl.ui.Controllers;
import org.bluesilveemperor.hmcl.ui.UpgradeDialog;
import org.bluesilveemperor.hmcl.ui.construct.MessageDialogPane.MessageType;
import org.bluesilveemperor.hmcl.util.FileSaver;
import org.bluesilveemperor.hmcl.util.StringUtils;
import org.bluesilveemperor.hmcl.util.SwingUtils;
import org.bluesilveemperor.hmcl.util.TaskCancellationAction;
import org.bluesilveemperor.hmcl.util.io.JarUtils;
import org.bluesilveemperor.hmcl.util.platform.OperatingSystem;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.bluesilveemperor.hmcl.ui.FXUtils.checkFxUserThread;
import static org.bluesilveemperor.hmcl.util.i18n.I18n.i18n;
import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

public final class UpdateHandler {
    private UpdateHandler() {
    }

    /**
     * @return whether to exit
     */
    public static boolean processArguments(String[] args) {
        breakForceUpdateFeature();

        if (isNestedApplication()) {
            // updated from old versions
            try {
                performMigration();
            } catch (IOException e) {
                LOG.warning("Failed to perform migration", e);
                SwingUtils.showErrorDialog(i18n("fatal.apply_update_failure", Metadata.MANUAL_UPDATE_URL) + "\n" + StringUtils.getStackTrace(e));
            }
            return true;
        }

        if (args.length >= 2 && args[0].equals("--apply-to")) {
            if (OperatingSystem.CURRENT_OS == OperatingSystem.WINDOWS && !OperatingSystem.isWindows7OrLater()) {
                SwingUtils.showErrorDialog(i18n("fatal.apply_update_need_win7", Metadata.PUBLISH_URL));
                return true;
            }

            long parentPid = -1;
            if (args.length >= 4 && args[2].equals("--parent-pid")) {
                try {
                    parentPid = Long.parseLong(args[3]);
                } catch (NumberFormatException e) {
                    LOG.warning("Invalid parent pid: " + args[3], e);
                }
            }

            try {
                applyUpdate(Paths.get(args[1]), parentPid);
            } catch (IOException e) {
                LOG.warning("Failed to apply update", e);
                SwingUtils.showErrorDialog(i18n("fatal.apply_update_failure", Metadata.MANUAL_UPDATE_URL) + "\n" + StringUtils.getStackTrace(e));
            }
            return true;
        }

        if (isFirstLaunchAfterUpgrade()) {
            SwingUtils.showInfoDialog(i18n("fatal.migration_requires_manual_reboot"));
            return true;
        }

        return false;
    }

    /// Prompts for an update, then downloads and hands it off while holding one business-task slot.
    /// Must be invoked on the JavaFX thread; a successful handoff exits this launcher process.
    public static void updateFrom(RemoteVersion version) {
        checkFxUserThread();

        if (OperatingSystem.CURRENT_OS == OperatingSystem.WINDOWS && !OperatingSystem.isWindows7OrLater()) {
            Controllers.dialog(i18n("fatal.apply_update_need_win7", Metadata.PUBLISH_URL), i18n("message.error"), MessageType.ERROR);
            return;
        }

        Controllers.dialog(new UpgradeDialog(version, () -> {
            Path downloaded;
            try {
                downloaded = Files.createTempFile("hmcl-update-", ".jar");
            } catch (IOException e) {
                LOG.warning("Failed to create temp file", e);
                return;
            }

            Task<?> task = new HMCLDownloadTask(version, downloaded)
                    .thenRunAsync(Schedulers.io(), () -> {
                        if (!IntegrityChecker.isSelfVerified() && !IntegrityChecker.DISABLE_SELF_INTEGRITY_CHECK) {
                            throw new IOException("Current JAR is not verified");
                        }

                        var latch = new CountDownLatch(1);
                        Platform.runLater(() -> {
                            try {
                                SettingsManager.savePendingChanges();
                            } finally {
                                latch.countDown();
                            }
                        });

                        try {
                            latch.await();
                        } catch (InterruptedException ignored) {
                            // Ignore
                        }

                        try {
                            FileSaver.waitForAllSaves();
                        } catch (InterruptedException ignored) {
                            // Ignore
                        }

                        requestUpdate(downloaded, getCurrentLocation());
                        EntryPoint.exit(0);
                    })
                    .whenComplete(Schedulers.javafx(), (@Nullable Exception exception) -> {
                        if (exception != null && !(exception instanceof CancellationException)) {
                            LOG.warning("Failed to update to " + version, exception);
                            if (exception instanceof Sha256MissingException) {
                                // The message is already user-readable and localized.
                                Controllers.dialog(exception.getLocalizedMessage(), i18n("update.failed"), MessageType.ERROR);
                            } else {
                                Controllers.dialog(StringUtils.getStackTrace(exception), i18n("update.failed"), MessageType.ERROR);
                            }
                        }
                    });
            Controllers.taskDialog(task, i18n("message.downloading"), TaskCancellationAction.NORMAL);
        }));
    }

    /// Applies a downloaded update: waits for the old launcher process to exit,
    /// overwrites the old file with the new launcher (retrying on failure),
    /// then restarts the launcher from the updated file.
    private static void applyUpdate(Path target, long parentPid) throws IOException {
        LOG.info("Applying update to " + target);

        // Wait for the old launcher process to release the file before replacing it.
        waitForOldProcess(parentPid);

        Path self = getCurrentLocation();
        if (!IntegrityChecker.DISABLE_SELF_INTEGRITY_CHECK && !IntegrityChecker.isSelfVerified()) {
            throw new SelfVerificationException();
        }

        replaceWithRetries(self, target);

        Optional<Path> newFilename = tryRename(target, Metadata.VERSION);
        if (newFilename.isPresent()) {
            LOG.info("Move " + target + " to " + newFilename.get());
            try {
                Files.move(target, newFilename.get());
                target = newFilename.get();
            } catch (IOException e) {
                LOG.warning("Failed to move target", e);
            }
        }

        startJava(target);
    }

    /// Waits up to 10 seconds for the old launcher process (identified by its
    /// pid) to exit so the replaced file is no longer locked; a timeout only
    /// logs a warning and lets the replacement attempts proceed.
    private static void waitForOldProcess(long parentPid) {
        if (parentPid <= 0)
            return;

        Optional<ProcessHandle> parent = ProcessHandle.of(parentPid);
        if (parent.isEmpty()) {
            LOG.info("Old launcher process " + parentPid + " has already exited");
            return;
        }

        try {
            parent.get().onExit().get(10, TimeUnit.SECONDS);
            LOG.info("Old launcher process " + parentPid + " has exited");
        } catch (TimeoutException e) {
            LOG.warning("Old launcher process " + parentPid + " did not exit within 10 seconds, trying to replace anyway");
        } catch (InterruptedException | ExecutionException e) {
            LOG.warning("Failed to wait for old launcher process " + parentPid, e);
        }
    }

    /// Overwrites the target with the downloaded launcher, retrying up to 3
    /// times with 500 ms between attempts; the last failure is rethrown.
    private static void replaceWithRetries(Path self, Path target) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try {
                ExecutableHeaderHelper.copyWithHeader(self, target);
                LOG.info("Replaced " + target + " (attempt " + attempt + ")");
                return;
            } catch (IOException e) {
                LOG.warning("Failed to replace " + target + " (attempt " + attempt + "/3)", e);
                if (attempt >= 3)
                    throw e;
                try {
                    Thread.sleep(500);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private static void requestUpdate(Path updateTo, Path self) throws IOException {
        if (!IntegrityChecker.DISABLE_SELF_INTEGRITY_CHECK) {
            IntegrityChecker.verifyJar(updateTo);
        }
        startJava(updateTo, "--apply-to", self.toString(), "--parent-pid", Long.toString(ProcessHandle.current().pid()));
    }

    public static void startJava(Path jar, String... appArgs) throws IOException {
        Path javaBinary = JavaRuntime.getCurrentBinary();
        if (javaBinary == null) {
            throw new IOException("Failed to locate the current java executable");
        }

        List<String> commandline = new ArrayList<>();
        commandline.add(javaBinary.toString());

        try {
            for (String inputArgument : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
                if (inputArgument.startsWith("-D") || inputArgument.startsWith("-X")) {
                    commandline.add(inputArgument);
                }
            }
        } catch (Throwable ignored) {
            // ManagementFactory not available
            for (Map.Entry<Object, Object> entry : System.getProperties().entrySet()) {
                if (entry.getKey() instanceof String key && key.startsWith("hmcl.")) {
                    commandline.add("-D" + key + "=" + entry.getValue());
                }
            }
        }

        commandline.add("-jar");
        commandline.add(jar.toAbsolutePath().toString());
        commandline.addAll(Arrays.asList(appArgs));
        LOG.info("Starting process: " + maskCommandline(commandline));
        new ProcessBuilder(commandline)
                .directory(Paths.get("").toAbsolutePath().toFile())
                .inheritIO()
                .start();
    }

    private static String maskCommandline(List<String> commandline) {
        return commandline.stream().map(str -> {
            if (str.startsWith("-D")) {
                int eqIdx = str.indexOf('=');
                if (eqIdx != -1) {
                    String key = str.substring(2, eqIdx);
                    String value = str.substring(eqIdx + 1);
                    if (key.contains("http.proxy") ||
                            key.startsWith("https.proxy") ||
                            key.startsWith("socksProxy") ||
                            key.equals("hmcl.microsoft.auth.id") ||
                            key.equals("hmcl.curseforge.apikey")
                    ) {
                        return "-D" + key + "=" + (value.isEmpty() ? "" : value.charAt(0) + "*".repeat(value.length() - 1));
                    }
                }
            }

            return str;
        }).collect(Collectors.joining(" "));
    }

    private static Optional<Path> tryRename(Path path, String newVersion) {
        String filename = path.getFileName().toString();
        Matcher matcher = Pattern.compile("^(?<prefix>[hH][mM][cC][lL][.-])(?<version>\\d+(?:\\.\\d+)*)(?<suffix>\\.[^.]+)$").matcher(filename);
        if (matcher.find()) {
            String newFilename = matcher.group("prefix") + newVersion + matcher.group("suffix");
            if (!newFilename.equals(filename)) {
                return Optional.of(path.resolveSibling(newFilename));
            }
        }
        return Optional.empty();
    }

    private static Path getCurrentLocation() throws IOException {
        Path path = JarUtils.thisJarPath();
        if (path == null) {
            throw new IOException("Failed to find current HMCL location");
        }
        return path;
    }

    // ==== support for old versions ===
    private static void performMigration() throws IOException {
        LOG.info("Migrating from old versions");

        Path location = getParentApplicationLocation()
                .orElseThrow(() -> new IOException("Failed to get parent application location"));

        requestUpdate(getCurrentLocation(), location);
    }

    /**
     * This method must be called from the main thread.
     */
    private static boolean isNestedApplication() {
        StackTraceElement[] stacktrace = Thread.currentThread().getStackTrace();
        for (int i = 0; i < stacktrace.length; i++) {
            StackTraceElement element = stacktrace[i];
            if (Main.class.getName().equals(element.getClassName()) && "main".equals(element.getMethodName())) {
                // we've reached the main method
                return i + 1 != stacktrace.length;
            }
        }
        return false;
    }

    private static Optional<Path> getParentApplicationLocation() {
        String command = System.getProperty("sun.java.command");
        if (command != null) {
            Path path = Paths.get(command);
            if (Files.isRegularFile(path)) {
                return Optional.of(path.toAbsolutePath());
            }
        }
        return Optional.empty();
    }

    private static boolean isFirstLaunchAfterUpgrade() {
        Path currentPath = JarUtils.thisJarPath();
        if (currentPath != null) {
            Path updated = Metadata.HMCL_USER_HOME.resolve("HMCL-" + Metadata.VERSION + ".jar");
            if (currentPath.equals(updated.toAbsolutePath())) {
                return true;
            }
        }
        return false;
    }

    private static void breakForceUpdateFeature() {
        Path hmclVersionJson = Metadata.HMCL_USER_HOME.resolve("hmclver.json");
        if (Files.isRegularFile(hmclVersionJson)) {
            try {
                Map<?, ?> content = new Gson().fromJson(Files.readString(hmclVersionJson), Map.class);
                Object ver = content.get("ver");
                if (ver instanceof String && ((String) ver).startsWith("3.")) {
                    Files.delete(hmclVersionJson);
                    LOG.info("Successfully broke the force update feature");
                }
            } catch (IOException e) {
                LOG.warning("Failed to break the force update feature", e);
            } catch (JsonParseException e) {
                hmclVersionJson.toFile().delete();
            }
        }
    }
}
