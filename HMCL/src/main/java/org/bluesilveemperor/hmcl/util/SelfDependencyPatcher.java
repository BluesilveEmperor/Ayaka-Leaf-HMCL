// SPDX-FileCopyrightText: Copyright (C) 2021 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
/*
 * The MIT License (MIT)
 *
 * Copyright (c) 2017-2021 Matthew Coley
 *
 * Permission is hereby granted, free of charge, to any person obtaining
 * a copy of this software and associated documentation files (the
 * "Software"), to deal in the Software without restriction, including
 * without limitation the rights to use, copy, modify, merge, publish,
 * distribute, sublicense, and/or sell copies of the Software, and to
 * permit persons to whom the Software is furnished to do so, subject to
 * the following conditions:
 *
 * The above copyright notice and this permission notice shall be
 * included in all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
 * EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
 * MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 * NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE
 * LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION
 * OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION
 * WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */
package org.bluesilveemperor.hmcl.util;

import org.bluesilveemperor.hmcl.EntryPoint;
import org.bluesilveemperor.hmcl.Metadata;
import org.bluesilveemperor.hmcl.util.gson.JsonUtils;
import org.bluesilveemperor.hmcl.util.io.ChecksumMismatchException;
import org.bluesilveemperor.hmcl.util.io.IOUtils;
import org.bluesilveemperor.hmcl.util.io.JarUtils;
import org.bluesilveemperor.hmcl.util.platform.JavaRuntime;
import org.bluesilveemperor.hmcl.util.platform.Platform;

import javax.swing.*;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.*;
import java.net.URL;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.List;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.stream.Collectors.toSet;
import static org.bluesilveemperor.hmcl.util.gson.JsonUtils.listTypeOf;
import static org.bluesilveemperor.hmcl.util.gson.JsonUtils.mapTypeOf;
import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;
import static org.bluesilveemperor.hmcl.util.i18n.I18n.i18n;

// From: https://github.com/Col-E/Recaf/blob/7378b397cee664ae81b7963b0355ef8ff013c3a7/src/main/java/me/coley/recaf/util/self/SelfDependencyPatcher.java
public final class SelfDependencyPatcher {
    private final List<DependencyDescriptor> dependencies = DependencyDescriptor.readDependencies();
    private final List<Repository> repositories;
    private final Repository defaultRepository;
    private final byte[] buffer = new byte[IOUtils.DEFAULT_BUFFER_SIZE];
    private final MessageDigest digest = DigestUtils.getDigest("SHA-1");

    private SelfDependencyPatcher() throws PatchException {
        // We can only self-patch JavaFX on specific platform.
        if (dependencies == null) {
            throw new PatchException("Unsupported platform: operating system %s, architecture %s".formatted(
                    System.getProperty("os.name"), System.getProperty("os.arch")));
        }

        final String customUrl = System.getProperty("hmcl.openjfx.repo");
        if (customUrl == null) {
            if (System.getProperty("user.country", "").equalsIgnoreCase("CN")) {
                defaultRepository = Repository.TENCENTCLOUD_MIRROR;
            } else {
                defaultRepository = Repository.MAVEN_CENTRAL;
            }
            repositories = List.of(Repository.MAVEN_CENTRAL, Repository.TENCENTCLOUD_MIRROR);
        } else {
            defaultRepository = new Repository(String.format(i18n("repositories.custom"), customUrl), customUrl);
            repositories = List.of(Repository.MAVEN_CENTRAL, Repository.TENCENTCLOUD_MIRROR, defaultRepository);
        }
    }

    /// Path prefix of the OpenJFX modules embedded in an offline distribution jar.
    ///
    /// The build side (offline jar assembly) and the runtime side (extraction below) share this
    /// single path contract: `assets/openjfx-offline/<platform>/<filename>` where `<platform>`
    /// matches `Platform.CURRENT_PLATFORM.toString()` and `<filename>` equals
    /// [DependencyDescriptor.filename()]. Because the file name carries the artifact version,
    /// modern and classic channel jars never collide, and the platform prefix makes a
    /// cross-platform misuse of an offline jar miss the resources and fall back to the online
    /// download path.
    private static final String EMBEDDED_DEPENDENCIES_PREFIX = "/assets/openjfx-offline/";

    static final class DependencyDescriptor {
        private static final String DEPENDENCIES_LIST_FILE = "/assets/openjfx-dependencies.json";
        private static final Path DEPENDENCIES_DIR_PATH = Metadata.DEPENDENCIES_DIRECTORY.resolve(Platform.CURRENT_PLATFORM.toString()).resolve("openjfx");

        static List<DependencyDescriptor> readDependencies() {
            //noinspection ConstantConditions
            try (Reader reader = new InputStreamReader(SelfDependencyPatcher.class.getResourceAsStream(DEPENDENCIES_LIST_FILE), UTF_8)) {
                Map<String, Map<String, List<DependencyDescriptor>>> allDependencies =
                        JsonUtils.GSON.fromJson(reader, mapTypeOf(String.class, mapTypeOf(String.class, listTypeOf(DependencyDescriptor.class))));
                Map<String, List<DependencyDescriptor>> platform = allDependencies.get(Platform.CURRENT_PLATFORM.toString());
                if (platform == null)
                    return null;

                if (JavaRuntime.CURRENT_VERSION >= 23) {
                    List<DependencyDescriptor> modernDependencies = platform.get("modern");
                    if (modernDependencies != null)
                        return modernDependencies;
                }
                return platform.get("classic");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        public String module;
        public String groupId;
        public String artifactId;
        public String version;
        public String classifier;
        public String sha1;

        public String filename() {
            return artifactId + "-" + version + "-" + classifier + ".jar";
        }

        public String sha1() {
            return sha1;
        }

        public Path localPath() {
            return DEPENDENCIES_DIR_PATH.resolve(filename());
        }

        /// Classpath location of this dependency inside an offline distribution jar.
        ///
        /// @param platform the distribution platform directory, matching
        ///                 `Platform.CURRENT_PLATFORM.toString()` of the target machine
        /// @return the embedded resource path `assets/openjfx-offline/<platform>/<filename>`
        public String embeddedResourcePath(String platform) {
            return EMBEDDED_DEPENDENCIES_PREFIX + platform + "/" + filename();
        }
    }

    private record Repository(String name, String url) {
        public static final Repository MAVEN_CENTRAL = new Repository(i18n("repositories.maven_central"), "https://repo1.maven.org/maven2");
        public static final Repository TENCENTCLOUD_MIRROR = new Repository(i18n("repositories.tencentcloud_mirror"), "https://mirrors.cloud.tencent.com/nexus/repository/maven-public");

        public String resolveDependencyURL(DependencyDescriptor descriptor) {
            return String.format("%s/%s/%s/%s/%s",
                    url,
                    descriptor.groupId.replace('.', '/'),
                    descriptor.artifactId, descriptor.version,
                    descriptor.filename());
        }
    }

    /**
     * Patch in any missing dependencies, if any.
     */
    public static void patch() throws PatchException, CancellationException {
        // Do nothing if JavaFX is detected
        try {
            Class.forName("javafx.application.Application");
            return;
        } catch (Exception ignored) {
        }

        SelfDependencyPatcher patcher = new SelfDependencyPatcher();

        // Otherwise we're free to download in Java 11+
        LOG.info("Missing JavaFX dependencies, attempting to patch in missing classes");

        // Download missing dependencies
        List<DependencyDescriptor> missingDependencies = patcher.checkMissingDependencies();
        if (!missingDependencies.isEmpty()) {
            // Offline distribution jars embed the OpenJFX modules under
            // assets/openjfx-offline/<platform>/...; satisfy missing or corrupted
            // dependencies from those embedded resources before going online.
            missingDependencies = extractEmbeddedDependencies(missingDependencies);
        }
        if (!missingDependencies.isEmpty()) {
            try {
                patcher.fetchDependencies(missingDependencies);
            } catch (IOException e) {
                throw new PatchException("Failed to download dependencies", e);
            }
        }

        // Add the dependencies
        try {
            patcher.loadFromCache();
        } catch (IOException ex) {
            throw new PatchException("Failed to load JavaFX cache", ex);
        } catch (ReflectiveOperationException | NoClassDefFoundError ex) {
            throw new PatchException("Failed to add dependencies to classpath!", ex);
        }
        LOG.info(" - Done!");
    }

    private Repository showChooseRepositoryDialog() {
        final JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));

        for (String line : i18n("repositories.chooser").split("\n")) {
            panel.add(new JLabel(line));
        }

        final ButtonGroup buttonGroup = new ButtonGroup();

        for (Repository repository : repositories) {
            final JRadioButton button = new JRadioButton(repository.name);
            button.putClientProperty("repository", repository);
            buttonGroup.add(button);
            panel.add(button);
            if (repository == defaultRepository) {
                button.setSelected(true);
            }
        }

        int res = JOptionPane.showConfirmDialog(null, panel, i18n("repositories.chooser.title"), JOptionPane.OK_CANCEL_OPTION);

        if (res == JOptionPane.OK_OPTION) {
            final Enumeration<AbstractButton> buttons = buttonGroup.getElements();
            while (buttons.hasMoreElements()) {
                final AbstractButton button = buttons.nextElement();
                if (button.isSelected()) {
                    return (Repository) button.getClientProperty("repository");
                }
            }
        } else {
            LOG.info("User choose not to download JavaFX");
            EntryPoint.exit(0);
        }
        throw new AssertionError();
    }

    /**
     * Inject them into the current classpath.
     *
     * @throws IOException                  When the locally cached dependency urls cannot be resolved.
     * @throws ReflectiveOperationException When the call to add these urls to the system classpath failed.
     */
    private void loadFromCache() throws IOException, ReflectiveOperationException {
        LOG.info(" - Loading dependencies...");

        Set<String> modules = dependencies.stream()
                .map(it -> it.module)
                .collect(toSet());

        Path[] jars = dependencies.stream()
                .map(DependencyDescriptor::localPath)
                .toArray(Path[]::new);

        String addOpens = JarUtils.getAttribute("hmcl.add-opens", null);
        JavaFXPatcher.patch(modules, jars, addOpens != null ? addOpens.split(" ") : new String[0]);
    }

    /**
     * Download dependencies.
     *
     * @throws IOException When the files cannot be fetched or saved.
     */
    private void fetchDependencies(List<DependencyDescriptor> dependencies) throws IOException {
        SwingUtils.initLookAndFeel();

        boolean isFirstTime = true;

        Repository repository = defaultRepository;

        int count = 0;
        while (true) {
            AtomicBoolean isCancelled = new AtomicBoolean();
            AtomicBoolean showDetails = new AtomicBoolean();

            ProgressFrame dialog;
            try {
                dialog = new SwingProgressFrame(i18n("download.javafx"));
            } catch (HeadlessException e) {
                LOG.warning("Failed to open dialog", e);
                dialog = new FakeProgressFrame();
            }

            dialog.setProgressMaximum(dependencies.size() + 1);
            dialog.setProgress(count);
            dialog.setOnCancel(() -> isCancelled.set(true));
            dialog.setOnChangeSource(() -> {
                isCancelled.set(true);
                showDetails.set(true);
            });
            dialog.setVisible(true);
            try {
                if (isFirstTime) {
                    isFirstTime = false;
                    try {
                        //noinspection BusyWait
                        Thread.sleep(1000);
                    } catch (InterruptedException ignored) {
                    }
                }
                Files.createDirectories(DependencyDescriptor.DEPENDENCIES_DIR_PATH);
                for (int i = count; i < dependencies.size(); i++) {
                    if (isCancelled.get()) {
                        throw new CancellationException();
                    }

                    DependencyDescriptor dependency = dependencies.get(i);

                    final String url = repository.resolveDependencyURL(dependency);
                    ProgressFrame finalDialog = dialog;
                    SwingUtilities.invokeLater(() -> {
                        finalDialog.setCurrent(dependency.module);
                        finalDialog.incrementProgress();
                    });

                    LOG.info("Downloading " + url);

                    try (InputStream is = new URL(url).openStream();
                         OutputStream os = Files.newOutputStream(dependency.localPath())) {

                        int read;
                        while ((read = is.read(buffer, 0, IOUtils.DEFAULT_BUFFER_SIZE)) >= 0) {
                            if (isCancelled.get()) {
                                try {
                                    os.close();
                                } finally {
                                    Files.deleteIfExists(dependency.localPath());
                                }
                                throw new CancellationException();
                            }
                            os.write(buffer, 0, read);
                        }
                    }
                    verifyChecksum(dependency);
                    count++;
                }
            } catch (CancellationException e) {
                dialog.dispose();
                if (showDetails.get()) {
                    repository = showChooseRepositoryDialog();
                    continue;
                } else {
                    throw e;
                }
            }
            dialog.dispose();
            return;
        }
    }

    private List<DependencyDescriptor> checkMissingDependencies() {
        List<DependencyDescriptor> missing = new ArrayList<>();

        for (DependencyDescriptor dependency : dependencies) {
            if (!isCacheFileIntact(dependency.localPath(), dependency.filename(), dependency.sha1())) {
                missing.add(dependency);
            }
        }

        return missing;
    }

    /// Reports whether the cached dependency file exists and matches its expected SHA-1.
    ///
    /// A checksum mismatch logs a warning and counts as missing so the file can be repaired
    /// from the embedded resources or re-downloaded; an unreadable file fails loudly.
    ///
    /// @param file        the cached jar location, usually [DependencyDescriptor.localPath]
    /// @param filename    the dependency file name, used for logging
    /// @param expectedSha1 the expected SHA-1 hex digest
    /// @return whether the cache entry is present and intact
    /// @throws UncheckedIOException when the cache file cannot be read
    static boolean isCacheFileIntact(Path file, String filename, String expectedSha1) {
        if (!Files.exists(file))
            return false;

        try {
            verifyChecksum(file, expectedSha1, DigestUtils.getDigest("SHA-1"), new byte[IOUtils.DEFAULT_BUFFER_SIZE]);
            return true;
        } catch (ChecksumMismatchException e) {
            LOG.warning("Corrupted dependency " + filename + ": " + e.getMessage());
            return false;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /// Satisfies missing dependencies from the embedded resources of an offline distribution jar.
    ///
    /// Runs for the current platform only; dependencies that cannot be satisfied from the
    /// embedded resources (regular jar, cross-platform misuse, extraction failure) stay in the
    /// returned list and fall back to the online download.
    ///
    /// @param missing dependencies reported by [checkMissingDependencies]
    /// @return the dependencies that still need to be downloaded
    private static List<DependencyDescriptor> extractEmbeddedDependencies(List<DependencyDescriptor> missing) {
        String platform = Platform.CURRENT_PLATFORM.toString();
        List<DependencyDescriptor> remaining = new ArrayList<>();
        for (DependencyDescriptor dependency : missing) {
            if (!extractEmbeddedDependency(dependency, dependency.localPath(), platform))
                remaining.add(dependency);
        }
        return remaining;
    }

    /// Extracts a single dependency from the embedded resources into `target`, if available.
    ///
    /// The resource stream is copied to a temporary file in the target directory and moved into
    /// place atomically, so a half-written file can never be mistaken for a valid cache entry.
    /// The extracted file must pass the SHA-1 checksum of [DependencyDescriptor.sha1] before it
    /// is accepted; a mismatching extraction is discarded again. Any failure returns `false`
    /// without throwing, leaving the dependency to the online download fallback.
    ///
    /// @param dependency the dependency to extract
    /// @param target     the local cache location to write, usually [DependencyDescriptor.localPath]
    /// @param platform   the embedded platform directory, `Platform.CURRENT_PLATFORM.toString()`
    /// @return whether the file was extracted and passed the SHA-1 checksum
    static boolean extractEmbeddedDependency(DependencyDescriptor dependency, Path target, String platform) {
        final String resourcePath = dependency.embeddedResourcePath(platform);

        try (InputStream resource = SelfDependencyPatcher.class.getResourceAsStream(resourcePath)) {
            if (resource == null)
                return false;

            Files.createDirectories(target.getParent());
            Path tempFile = Files.createTempFile(target.getParent(), "hmcl-offline-", ".tmp");
            try {
                try (OutputStream os = Files.newOutputStream(tempFile)) {
                    byte[] buffer = new byte[IOUtils.DEFAULT_BUFFER_SIZE];
                    int read;
                    while ((read = resource.read(buffer, 0, buffer.length)) >= 0) {
                        os.write(buffer, 0, read);
                    }
                }
                try {
                    Files.move(tempFile, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(tempFile, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tempFile);
            }
        } catch (IOException e) {
            LOG.warning("Failed to extract embedded OpenJFX resource " + resourcePath, e);
            return false;
        }

        try {
            verifyChecksum(target, dependency.sha1(), DigestUtils.getDigest("SHA-1"), new byte[IOUtils.DEFAULT_BUFFER_SIZE]);
        } catch (ChecksumMismatchException e) {
            LOG.warning("Discarding corrupted extraction of " + resourcePath + ": " + e.getMessage());
            try {
                Files.deleteIfExists(target);
            } catch (IOException ioException) {
                LOG.warning("Failed to discard corrupted extraction " + target, ioException);
            }
            return false;
        } catch (IOException e) {
            LOG.warning("Failed to verify extracted OpenJFX resource " + resourcePath, e);
            return false;
        }

        LOG.info("Extracted " + dependency.filename() + " from embedded resource " + resourcePath);
        return true;
    }

    private void verifyChecksum(DependencyDescriptor dependency) throws IOException, ChecksumMismatchException {
        verifyChecksum(dependency.localPath(), dependency.sha1(), digest, buffer);
    }

    /// Streams `file` through `digest` and compares the hex SHA-1 against `expectedSha1`.
    ///
    /// @throws ChecksumMismatchException when the digest does not match
    /// @throws IOException               when the file cannot be read
    private static void verifyChecksum(Path file, String expectedSha1, MessageDigest digest, byte[] buffer) throws IOException, ChecksumMismatchException {
        digest.reset();
        try (InputStream is = Files.newInputStream(file)) {
            int read;
            while ((read = is.read(buffer, 0, buffer.length)) > -1) {
                digest.update(buffer, 0, read);
            }
        }

        String sha1 = HexFormat.of().formatHex(digest.digest());
        if (!expectedSha1.equalsIgnoreCase(sha1))
            throw new ChecksumMismatchException("SHA-1", expectedSha1, sha1);
    }

    public static class PatchException extends Exception {
        PatchException(String message) {
            super(message);
        }

        PatchException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public sealed interface ProgressFrame {
        void setCurrent(String component);

        void setProgressMaximum(int total);

        void setProgress(int n);

        void incrementProgress();

        void setOnCancel(Runnable action);

        void setOnChangeSource(Runnable action);

        void setVisible(boolean visible);

        void dispose();
    }

    public static final class SwingProgressFrame extends JDialog implements ProgressFrame {

        private final JProgressBar progressBar;
        private final JLabel progressText;
        private final JButton btnChangeSource;
        private final JButton btnCancel;

        public SwingProgressFrame(String title) {
            JPanel panel = new JPanel();

            setResizable(false);
            setTitle(title);
            setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            setBounds(100, 100, 500, 200);
            setContentPane(panel);
            setLocationRelativeTo(null);

            JPanel content = new JPanel();
            content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));

            for (String note : i18n("download.javafx.notes").split("\n")) {
                content.add(new JLabel(note));
            }
            content.add(new JLabel("<html><br/></html>"));
            progressText = new JLabel(i18n("download.javafx.prepare"));
            content.add(progressText);
            progressBar = new JProgressBar();
            content.add(progressBar);

            final JPanel buttonBar = new JPanel();
            btnChangeSource = new JButton(i18n("button.change_source"));
            btnCancel = new JButton(i18n("button.cancel"));
            buttonBar.add(btnChangeSource);
            buttonBar.add(btnCancel);

            panel.setLayout(new BorderLayout());
            panel.setBorder(BorderFactory.createEmptyBorder(10, 5, 0, 5));
            panel.add(content, BorderLayout.CENTER);
            panel.add(buttonBar, BorderLayout.SOUTH);
        }

        public void setCurrent(String component) {
            progressText.setText(i18n("download.javafx.component", component));
        }

        public void setProgressMaximum(int total) {
            progressBar.setMaximum(total);
        }

        public void setProgress(int n) {
            progressBar.setValue(n);
        }

        public void incrementProgress() {
            progressBar.setValue(progressBar.getValue() + 1);
        }

        public void setOnCancel(Runnable action) {
            btnCancel.addActionListener(e -> action.run());
            addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosing(WindowEvent e) {
                    action.run();
                }
            });
        }

        public void setOnChangeSource(Runnable action) {
            btnChangeSource.addActionListener(e -> action.run());
        }
    }

    public static final class FakeProgressFrame implements ProgressFrame {

        @Override
        public void setCurrent(String component) {
        }

        @Override
        public void setProgressMaximum(int total) {
        }

        @Override
        public void setProgress(int n) {
        }

        @Override
        public void incrementProgress() {
        }

        @Override
        public void setOnCancel(Runnable action) {
        }

        @Override
        public void setOnChangeSource(Runnable action) {
        }

        @Override
        public void setVisible(boolean visible) {
        }

        @Override
        public void dispose() {
        }
    }
}
