// SPDX-FileCopyrightText: Copyright (C) 2020 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.upgrade;

import com.google.gson.JsonParseException;
import org.glavo.url.WebURL;
import org.bluesilveemperor.hmcl.Metadata;
import org.bluesilveemperor.hmcl.util.gson.JsonUtils;
import org.bluesilveemperor.hmcl.util.io.NetworkUtils;
import org.bluesilveemperor.hmcl.util.platform.Architecture;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// A launcher version published on GitHub Releases.
///
/// The version identifier is the release tag with the leading `v` stripped.
/// The changelog is the release notes body. Download URLs are ordered
/// candidates: two public acceleration proxies first (for reachability from
/// mainland China), then the direct URL. The SHA-256 checksum is read from the
/// release's companion `<asset>.sha256` attachment and may be `null` when the
/// release does not ship one; installing a version without a checksum is
/// refused by the download phase.
public record RemoteVersion(UpdateChannel channel, String version, String changelog,
                            List<WebURL> downloadUrls, @Nullable String sha256) {

    /// GitHub Releases API endpoint of the launcher repository.
    private static final String API_BASE = "https://api.github.com/repos/BluesilveEmperor/Ayaka-Leaf-HMCL";

    /// Local cache directory for API responses and checksum files.
    private static final Path CACHE_DIRECTORY = Metadata.HMCL_USER_HOME.resolve("cache").resolve("update");

    /// Freshness window of a cached GitHub API response.
    private static final Duration CACHE_LIFETIME = Duration.ofHours(1);

    /// Timeout of a single HTTP request.
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

    /// Attempts of a single HTTP request before giving up.
    private static final int REQUEST_RETRIES = 3;

    /// Browser-like user agent; the GitHub API rejects empty user agents.
    private static final String BROWSER_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko)"
                    + " Chrome/126.0.0.0 Safari/537.36 AyakaLeafLauncher/" + Metadata.VERSION;

    /// Fetches the latest remote version of the given channel from GitHub Releases.
    ///
    /// The stable channel reads `GET /releases/latest`; other channels read
    /// `GET /releases` and pick the first prerelease. Responses are cached for
    /// one hour under `[HMCL_USER_HOME]/cache/update` to stay within the
    /// unauthenticated rate limit.
    public static RemoteVersion fetch(UpdateChannel channel) throws IOException {
        Path cacheFile = CACHE_DIRECTORY.resolve("github-" + channel.channelName + ".json");
        String content = readCache(cacheFile);
        if (content == null) {
            content = request(buildApiUrl(channel));
            writeCache(cacheFile, content);
        }

        GitHubReleaseResponse release = parseResponse(content, channel);

        String tagName = release.tagName.trim();
        if (tagName.isEmpty())
            throw new IOException("GitHub Release response is missing tag_name");

        GitHubReleaseResponse.Asset jarAsset = pickJarAsset(release);
        if (jarAsset == null)
            throw new IOException("GitHub Release " + tagName + " has no launcher jar asset");

        String version = tagName.startsWith("v") || tagName.startsWith("V") ? tagName.substring(1) : tagName;

        String sha256 = null;
        try {
            sha256 = fetchSha256(release, jarAsset, version);
        } catch (IOException e) {
            // A missing companion checksum must not block the update check;
            // the download phase enforces it before installation.
            LOG.warning("Release " + tagName + " does not provide " + jarAsset.name + ".sha256, continuing without checksum", e);
        }

        List<WebURL> downloadUrls = new ArrayList<>();
        for (String url : buildDownloadCandidates(jarAsset.browserDownloadUrl)) {
            downloadUrls.add(WebURL.parse(url));
        }

        return new RemoteVersion(channel, version, release.body, downloadUrls, sha256);
    }

    @Override
    public String toString() {
        return "[" + version + " from GitHub Releases (" + channel.channelName + ")]";
    }

    /// Returns the Releases API URL of the given channel.
    private static String buildApiUrl(UpdateChannel channel) {
        return channel == UpdateChannel.STABLE
                ? API_BASE + "/releases/latest"
                : API_BASE + "/releases";
    }

    /// Parses a raw GitHub Releases API response into a release.
    ///
    /// Package-private so the unit tests can exercise the parsing and the
    /// prerelease selection without network access.
    static GitHubReleaseResponse parseResponse(String content, UpdateChannel channel) throws IOException {
        try {
            GitHubReleaseResponse release;
            if (channel == UpdateChannel.STABLE) {
                release = JsonUtils.fromNonNullJson(content, GitHubReleaseResponse.class);
            } else {
                // /releases returns an array (newest first); take the first prerelease.
                GitHubReleaseResponse[] releases = JsonUtils.fromNonNullJson(content, GitHubReleaseResponse[].class);
                release = null;
                for (GitHubReleaseResponse candidate : releases) {
                    if (candidate.prerelease) {
                        release = candidate;
                        break;
                    }
                }
                if (release == null)
                    throw new IOException("No prerelease found on GitHub for channel " + channel.channelName);
            }
            if (release.tagName == null || release.body == null || release.assets == null)
                throw new IOException("Malformed GitHub Release response");
            return release;
        } catch (JsonParseException e) {
            throw new IOException("Malformed GitHub Release response", e);
        }
    }

    /// Picks the self-update jar asset of a release.
    ///
    /// Checksum sidecar attachments (`.sha256` etc.) never end with `.jar` and
    /// are filtered out implicitly. If a release ships architecture-marked
    /// jars, the marker is matched against the running architecture with the
    /// arm64 check taking priority over the x64 check; otherwise the plain jar
    /// is used. Package-private for unit testing.
    static @Nullable GitHubReleaseResponse.Asset pickJarAsset(GitHubReleaseResponse release) {
        GitHubReleaseResponse.Asset plain = null;
        for (GitHubReleaseResponse.Asset asset : release.assets) {
            String name = asset.name.toLowerCase(Locale.ROOT);
            if (!name.endsWith(".jar"))
                continue;

            boolean arm64 = name.contains("arm64") || name.contains("aarch64");
            boolean x64 = name.contains("x86_64") || name.contains("amd64") || name.contains("x64");

            if (arm64 || x64) {
                if (arm64 == (Architecture.SYSTEM_ARCH == Architecture.ARM64))
                    return asset;
            } else if (plain == null) {
                plain = asset;
            }
        }
        return plain;
    }

    /// Reads the companion `<asset>.sha256` checksum of the release.
    ///
    /// The small checksum file is downloaded through the same accelerated URL
    /// candidates as the jar and cached by version tag.
    private static String fetchSha256(GitHubReleaseResponse release, GitHubReleaseResponse.Asset jarAsset, String version) throws IOException {
        String shaAssetName = jarAsset.name + ".sha256";
        GitHubReleaseResponse.Asset shaAsset = null;
        for (GitHubReleaseResponse.Asset asset : release.assets) {
            if (shaAssetName.equalsIgnoreCase(asset.name)) {
                shaAsset = asset;
                break;
            }
        }
        if (shaAsset == null)
            throw new IOException("Release is missing the companion checksum " + shaAssetName);

        Path cacheFile = CACHE_DIRECTORY.resolve("github-" + version + ".sha256");
        if (Files.isRegularFile(cacheFile)) {
            String cached = Files.readString(cacheFile).trim();
            if (!cached.isEmpty())
                return cached;
        }

        IOException lastFailure = null;
        for (String url : buildDownloadCandidates(shaAsset.browserDownloadUrl)) {
            try {
                String content = request(url);
                if (!content.isBlank()) {
                    writeCache(cacheFile, content);
                    return content.trim();
                }
            } catch (IOException e) {
                lastFailure = e;
                LOG.warning("Failed to download checksum " + shaAssetName + " from " + url, e);
            }
        }
        if (lastFailure != null)
            throw lastFailure;
        throw new IOException("Failed to download checksum " + shaAssetName);
    }

    /// Ordered download candidates for a release asset: two public acceleration
    /// proxies for reachability from mainland China, then the direct URL.
    /// Package-private for unit testing.
    static List<String> buildDownloadCandidates(String browserDownloadUrl) {
        return List.of(
                "https://ghfast.top/" + browserDownloadUrl,
                "https://gh-proxy.com/" + browserDownloadUrl,
                browserDownloadUrl);
    }

    /// Performs a GET request following redirects, with a small number of
    /// retries on I/O failure.
    private static String request(String url) throws IOException {
        IOException lastFailure = null;
        for (int attempt = 0; attempt < REQUEST_RETRIES; attempt++) {
            try {
                HttpURLConnection connection = NetworkUtils.createHttpConnection(url);
                connection.setInstanceFollowRedirects(true);
                connection.setConnectTimeout((int) REQUEST_TIMEOUT.toMillis());
                connection.setReadTimeout((int) REQUEST_TIMEOUT.toMillis());
                connection.setRequestProperty("Accept", "application/vnd.github+json");
                connection.setRequestProperty("User-Agent", BROWSER_USER_AGENT);

                int code = connection.getResponseCode();
                if (code / 100 != 2) {
                    connection.disconnect();
                    throw new IOException("HTTP " + code + " for " + url);
                }
                return NetworkUtils.readFullyAsString(connection);
            } catch (IOException e) {
                lastFailure = e;
            }
        }
        throw lastFailure;
    }

    /// Returns the cached response content, or `null` when missing or stale.
    private static @Nullable String readCache(Path cacheFile) {
        try {
            if (!Files.isRegularFile(cacheFile))
                return null;
            if (System.currentTimeMillis() - Files.getLastModifiedTime(cacheFile).toMillis() >= CACHE_LIFETIME.toMillis())
                return null;
            return Files.readString(cacheFile);
        } catch (IOException e) {
            LOG.warning("Failed to read update cache " + cacheFile, e);
            return null;
        }
    }

    /// Best-effort cache write; a failure only costs one extra API request.
    private static void writeCache(Path cacheFile, String content) {
        try {
            Files.createDirectories(cacheFile.getParent());
            Files.writeString(cacheFile, content);
        } catch (IOException e) {
            LOG.warning("Failed to write update cache " + cacheFile, e);
        }
    }
}
