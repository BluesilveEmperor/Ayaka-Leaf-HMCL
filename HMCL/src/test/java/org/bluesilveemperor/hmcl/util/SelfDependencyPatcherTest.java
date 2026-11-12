// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.util;

import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/// Tests the embedded OpenJFX resource extraction of the offline distribution jars.
///
/// Uses the fixture resource `assets/openjfx-offline/test-platform/javafx-base-25-test.jar`
/// (deterministic 64 KiB payload) and a temporary directory as the local dependency cache,
/// so the tests never touch the real `.hmcl/dependencies` cache of the working directory.
@NotNullByDefault
final class SelfDependencyPatcherTest {
    /// Fixture platform directory under `src/test/resources/assets/openjfx-offline/`.
    private static final String TEST_PLATFORM = "test-platform";

    @TempDir
    Path cacheDir;

    /// Derives the embedded resource path (contract C-1) and looks it up on the classpath.
    @Test
    void derivesAndLooksUpEmbeddedResourcePath() throws IOException {
        SelfDependencyPatcher.DependencyDescriptor dependency = dependency("25", fixtureSha1());

        assertEquals("/assets/openjfx-offline/" + TEST_PLATFORM + "/javafx-base-25-test.jar",
                dependency.embeddedResourcePath(TEST_PLATFORM));

        // The fixture resource must be resolvable on the test classpath...
        try (InputStream stream = SelfDependencyPatcher.class.getResourceAsStream(dependency.embeddedResourcePath(TEST_PLATFORM))) {
            assertNotNull(stream);
        }

        // ...while a file name that is not embedded must miss and lead to the online fallback.
        SelfDependencyPatcher.DependencyDescriptor unknown = dependency("1.2.3", fixtureSha1());
        assertNull(SelfDependencyPatcher.class.getResourceAsStream(unknown.embeddedResourcePath(TEST_PLATFORM)));
    }

    /// Extracts the embedded fixture into the cache and passes the SHA-1 checksum.
    @Test
    void extractsEmbeddedResourceAndPassesChecksum() throws IOException {
        SelfDependencyPatcher.DependencyDescriptor dependency = dependency("25", fixtureSha1());
        Path target = cacheDir.resolve(dependency.filename());

        assertTrue(SelfDependencyPatcher.extractEmbeddedDependency(dependency, target, TEST_PLATFORM));

        assertArrayEquals(fixtureBytes(), Files.readAllBytes(target));
        // The temporary extraction file must not leak next to the cache entry.
        try (Stream<Path> entries = Files.list(cacheDir)) {
            assertEquals(List.of(target), entries.toList());
        }
    }

    /// A cache entry that already holds the verified bytes is reported intact, so the
    /// launcher neither extracts nor downloads anything on the next start (FR-004).
    @Test
    void skipsExtractionWhenCacheIsIntact() throws IOException {
        SelfDependencyPatcher.DependencyDescriptor dependency = dependency("25", fixtureSha1());
        Path target = cacheDir.resolve(dependency.filename());
        Files.write(target, fixtureBytes());

        assertTrue(SelfDependencyPatcher.isCacheFileIntact(target, dependency.filename(), dependency.sha1()));
        assertArrayEquals(fixtureBytes(), Files.readAllBytes(target));
    }

    /// A corrupted cache entry is reported missing and gets repaired from the embedded
    /// resource (FR-003).
    @Test
    void repairsCorruptedCacheFromEmbeddedResource() throws IOException {
        SelfDependencyPatcher.DependencyDescriptor dependency = dependency("25", fixtureSha1());
        Path target = cacheDir.resolve(dependency.filename());
        Files.write(target, "corrupted".getBytes(UTF_8));

        assertFalse(SelfDependencyPatcher.isCacheFileIntact(target, dependency.filename(), dependency.sha1()));

        assertTrue(SelfDependencyPatcher.extractEmbeddedDependency(dependency, target, TEST_PLATFORM));
        assertArrayEquals(fixtureBytes(), Files.readAllBytes(target));
        assertTrue(SelfDependencyPatcher.isCacheFileIntact(target, dependency.filename(), dependency.sha1()));
    }

    /// A dependency without an embedded resource stays missing so a regular jar falls
    /// back to the online download (FR-007).
    @Test
    void fallsBackToDownloadWithoutEmbeddedResource() throws IOException {
        SelfDependencyPatcher.DependencyDescriptor dependency = dependency("1.2.3", fixtureSha1());
        Path target = cacheDir.resolve(dependency.filename());

        assertFalse(SelfDependencyPatcher.extractEmbeddedDependency(dependency, target, TEST_PLATFORM));
        assertFalse(Files.exists(target));
    }

    /// An extraction whose bytes do not match the expected SHA-1 is discarded instead of
    /// poisoning the cache; the dependency falls back to the download.
    @Test
    void discardsExtractionOnChecksumMismatch() throws IOException {
        SelfDependencyPatcher.DependencyDescriptor dependency = dependency("25", "0000000000000000000000000000000000000000");
        Path target = cacheDir.resolve(dependency.filename());

        assertFalse(SelfDependencyPatcher.extractEmbeddedDependency(dependency, target, TEST_PLATFORM));

        assertFalse(Files.exists(target));
        // Neither the discarded file nor a temporary extraction file may remain.
        try (Stream<Path> entries = Files.list(cacheDir)) {
            assertTrue(entries.toList().isEmpty());
        }
    }

    /// Builds a JavaFX base descriptor whose file name maps to the embedded fixture
    /// resource when `version` is `25`.
    private static SelfDependencyPatcher.DependencyDescriptor dependency(String version, String sha1) {
        SelfDependencyPatcher.DependencyDescriptor dependency = new SelfDependencyPatcher.DependencyDescriptor();
        dependency.module = "javafx.base";
        dependency.groupId = "org.openjfx";
        dependency.artifactId = "javafx-base";
        dependency.version = version;
        dependency.classifier = "test";
        dependency.sha1 = sha1;
        return dependency;
    }

    /// The deterministic fixture resource bytes embedded for [TEST_PLATFORM].
    private static byte[] fixtureBytes() throws IOException {
        try (InputStream stream = SelfDependencyPatcher.class.getResourceAsStream(
                "/assets/openjfx-offline/" + TEST_PLATFORM + "/javafx-base-25-test.jar")) {
            assertNotNull(stream);
            return stream.readAllBytes();
        }
    }

    /// SHA-1 hex digest of the fixture resource.
    private static String fixtureSha1() throws IOException {
        MessageDigest digest = DigestUtils.getDigest("SHA-1");
        digest.update(fixtureBytes());
        return HexFormat.of().formatHex(digest.digest());
    }
}
