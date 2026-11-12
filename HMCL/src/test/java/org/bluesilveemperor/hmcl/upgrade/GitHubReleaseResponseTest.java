// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.upgrade;

import org.bluesilveemperor.hmcl.util.gson.JsonUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Unit tests of the GitHub Releases update source (US15): the Gson field
/// mapping of [GitHubReleaseResponse], the stable/dev response parsing of
/// [RemoteVersion] and the self-update jar asset matching.
@NotNullByDefault
public final class GitHubReleaseResponseTest {

    /// A minimal stable-release API response payload.
    private static final String STABLE_JSON = """
            {
              "tag_name": "v0.0.2",
              "name": "AyakaLeafLauncher 0.0.2",
              "body": "# Changelog\\n- Fix things",
              "prerelease": false,
              "assets": [
                {"name": "AyakaLeafLauncher-0.0.2.jar",
                 "browser_download_url": "https://example.com/AyakaLeafLauncher-0.0.2.jar",
                 "size": 12345678},
                {"name": "AyakaLeafLauncher-0.0.2.jar.sha256",
                 "browser_download_url": "https://example.com/AyakaLeafLauncher-0.0.2.jar.sha256",
                 "size": 88}
              ]
            }""";

    /// Builds a release with the given asset names.
    private static GitHubReleaseResponse releaseOf(String... assetNames) {
        GitHubReleaseResponse release = new GitHubReleaseResponse();
        release.tagName = "v0.0.2";
        release.body = "changelog";
        for (String name : assetNames) {
            GitHubReleaseResponse.Asset asset = new GitHubReleaseResponse.Asset();
            asset.name = name;
            asset.browserDownloadUrl = "https://example.com/" + name;
            asset.size = 100;
            release.assets.add(asset);
        }
        return release;
    }

    @Test
    public void testGsonMapsTheApiFieldNames() {
        GitHubReleaseResponse release = JsonUtils.GSON.fromJson(STABLE_JSON, GitHubReleaseResponse.class);
        assertEquals("v0.0.2", release.tagName);
        assertEquals("AyakaLeafLauncher 0.0.2", release.name);
        assertEquals("# Changelog\n- Fix things", release.body);
        assertEquals(false, release.prerelease);
        assertEquals(2, release.assets.size());
        assertEquals("AyakaLeafLauncher-0.0.2.jar", release.assets.get(0).name);
        assertEquals("https://example.com/AyakaLeafLauncher-0.0.2.jar",
                release.assets.get(0).browserDownloadUrl);
        assertEquals(12345678L, release.assets.get(0).size);
    }

    @Test
    public void testParseResponseHandlesStableObjectAndDevArray() throws IOException {
        GitHubReleaseResponse stable = RemoteVersion.parseResponse(STABLE_JSON, UpdateChannel.STABLE);
        assertEquals("v0.0.2", stable.tagName);

        String devJson = "[" + STABLE_JSON.replace("\"prerelease\": false", "\"prerelease\": true") + "]";
        GitHubReleaseResponse dev = RemoteVersion.parseResponse(devJson, UpdateChannel.DEVELOPMENT);
        assertEquals("v0.0.2", dev.tagName);
    }

    @Test
    public void testParseResponseDevChannelRequiresAPrerelease() {
        String withoutPrerelease = "[" + STABLE_JSON + "]";
        assertThrows(IOException.class,
                () -> RemoteVersion.parseResponse(withoutPrerelease, UpdateChannel.DEVELOPMENT));
        assertThrows(IOException.class,
                () -> RemoteVersion.parseResponse("not json at all", UpdateChannel.STABLE));
    }

    @Test
    public void testPickJarAssetPrefersArchitectureMarkedJar() {
        GitHubReleaseResponse release = releaseOf(
                "AyakaLeafLauncher-0.0.2-arm64.jar",
                "AyakaLeafLauncher-0.0.2-x86_64.jar");
        GitHubReleaseResponse.Asset picked = RemoteVersion.pickJarAsset(release);
        assertNotNull(picked);
        String expectedMarker = "arm64";
        if (!"arm".equals(System.getProperty("os.arch", ""))
                && !System.getProperty("os.arch", "").contains("aarch64")) {
            // The build host runs x86-64; adapt if the suite ever runs on ARM.
            expectedMarker = "x86_64";
        }
        assertTrue(picked.name.contains(expectedMarker), "picked " + picked.name);
    }

    @Test
    public void testPickJarAssetFallsBackToThePlainJar() {
        GitHubReleaseResponse release = releaseOf(
                "AyakaLeafLauncher-0.0.2.jar.sha256",
                "AyakaLeafLauncher-0.0.2.jar");
        GitHubReleaseResponse.Asset picked = RemoteVersion.pickJarAsset(release);
        assertNotNull(picked);
        assertEquals("AyakaLeafLauncher-0.0.2.jar", picked.name);
    }

    @Test
    public void testPickJarAssetReturnsNullWithoutAJar() {
        assertNull(RemoteVersion.pickJarAsset(releaseOf("checksums.sha256", "notes.txt")));
    }

    @Test
    public void testDownloadCandidatesOrderProxiesFirst() {
        List<String> candidates = RemoteVersion.buildDownloadCandidates("https://example.com/x.jar");
        assertEquals(List.of(
                "https://ghfast.top/https://example.com/x.jar",
                "https://gh-proxy.com/https://example.com/x.jar",
                "https://example.com/x.jar"), candidates);
    }
}
