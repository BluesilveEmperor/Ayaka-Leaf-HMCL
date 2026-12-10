// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.sync;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The per-binding sync manifest `.ayaka-sync.json` (US4 / FR-017): the
/// record of every file's last-synced SHA-256, stored at the root of the
/// bound local directory and used as the "base" side of the three-way
/// comparison — local hash vs. remote hash vs. manifest hash — that
/// decides whether a file is pulled, pushed, left alone or conflicted.
///
/// Text documents are hashed with LF-normalized content (see
/// [FolderSyncService]), so a local Windows CRLF save never registers
/// as a change against the LF-stored remote document.
///
/// Writes are atomic (temp file + replace) so an interrupted sync never
/// leaves a half-written manifest behind.
@NotNullByDefault
public final class SyncManifest {

    /// The manifest file name, stored at the root of the bound directory.
    public static final String FILE_NAME = ".ayaka-sync.json";

    /// The Gson instance with pretty printing for persisted manifests.
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /// The `List<Entry>` type token for Gson deserialization.
    private static final Type ENTRY_LIST_TYPE = new TypeToken<List<Entry>>() {
    }.getType();

    /// The manifest format version.
    private int version = 1;

    /// The bound project id the manifest was synced against.
    private String projectId = "";

    /// The last sync completion time (epoch millis).
    private long lastSyncAtUtc;

    /// The per-file entries, keyed by the project-relative path.
    private List<Entry> files = new ArrayList<>();

    /// Whether the manifest content changed since it was loaded (not
    /// serialized); the cycle only saves when dirty, so a no-op round
    /// never rewrites the file — the manifest write is precisely the
    /// source of the watcher self-excitation loop (see
    /// [FolderSyncService]).
    private transient boolean dirty;

    /// One file entry: the last-synced hash of a project-relative file.
    public static final class Entry {

        /// The project-relative path, `/`-separated.
        private String path = "";

        /// The LF-normalized (text) or raw (binary) SHA-256 hex digest.
        private String sha256 = "";

        /// The file size in bytes at the last sync.
        private long size;

        /// The entry kind: `"doc"` (text document) or `"file"` (binary).
        private String kind = "doc";

        /// Creates an empty entry; used by Gson deserialization.
        public Entry() {
        }

        /// Creates an entry.
        ///
        /// @param path the project-relative path
        /// @param sha256 the last-synced SHA-256 hex digest
        /// @param size the file size in bytes
        /// @param kind the entry kind (`"doc"` or `"file"`)
        public Entry(String path, String sha256, long size, String kind) {
            this.path = path;
            this.sha256 = sha256;
            this.size = size;
            this.kind = kind;
        }

        /// Returns the project-relative path.
        public String path() {
            return path;
        }

        /// Returns the last-synced SHA-256 hex digest.
        public String sha256() {
            return sha256;
        }

        /// Returns the file size in bytes at the last sync.
        public long size() {
            return size;
        }

        /// Returns the entry kind (`"doc"` or `"file"`).
        public String kind() {
            return kind;
        }
    }

    /// Returns the manifest format version.
    public int version() {
        return version;
    }

    /// Returns the bound project id.
    public String projectId() {
        return projectId;
    }

    /// Sets the bound project id.
    ///
    /// @param projectId the 24-hex project id
    public void setProjectId(String projectId) {
        this.projectId = projectId;
    }

    /// Returns the last sync completion time (epoch millis).
    public long lastSyncAtUtc() {
        return lastSyncAtUtc;
    }

    /// Sets the last sync completion time.
    ///
    /// @param lastSyncAtUtc the timestamp (epoch millis)
    public void setLastSyncAtUtc(long lastSyncAtUtc) {
        this.lastSyncAtUtc = lastSyncAtUtc;
    }

    /// Returns the per-file entries; the returned list is the live
    /// internal list — only [FolderSyncService] mutates it.
    public List<Entry> files() {
        return files;
    }

    /// Returns the entry of the given path, or `null` when the file has
    /// not been synced yet.
    ///
    /// @param path the project-relative path
    public @Nullable Entry find(String path) {
        for (Entry entry : files) {
            if (entry.path.equals(path)) {
                return entry;
            }
        }
        return null;
    }

    /// Returns whether the manifest has an entry for the given path.
    ///
    /// @param path the project-relative path
    public boolean has(String path) {
        return find(path) != null;
    }

    /// Inserts or updates the entry of the given path with the given
    /// hash and kind; marks the manifest dirty only when the stored
    /// values actually change (an identical upsert keeps a clean round
    /// from rewriting the file).
    ///
    /// @param path the project-relative path
    /// @param sha256 the synced SHA-256 hex digest
    /// @param size the file size in bytes
    /// @param kind the entry kind (`"doc"` or `"file"`)
    public void upsert(String path, String sha256, long size, String kind) {
        Entry entry = find(path);
        if (entry == null) {
            files.add(new Entry(path, sha256, size, kind));
            dirty = true;
            return;
        }
        if (entry.sha256.equals(sha256) && entry.size == size && entry.kind.equals(kind)) {
            return;
        }
        files.remove(entry);
        files.add(new Entry(path, sha256, size, kind));
        dirty = true;
    }

    /// Returns whether the manifest content changed since it was
    /// loaded; only then does the cycle persist it.
    public boolean isDirty() {
        return dirty;
    }

    /// Loads the manifest of the bound directory; a missing, unreadable
    /// or malformed manifest yields a fresh empty one for the given
    /// project (logged, never thrown — the next sync rebuilds it).
    ///
    /// @param localDir the bound local directory
    /// @param projectId the bound project id
    /// @return the manifest, empty when none could be read
    public static SyncManifest load(Path localDir, String projectId) {
        Path file = localDir.resolve(FILE_NAME);
        try {
            if (!Files.isRegularFile(file)) {
                return empty(projectId);
            }
            String json = Files.readString(file, StandardCharsets.UTF_8);
            SyncManifest manifest = GSON.fromJson(json, SyncManifest.class);
            if (manifest != null && manifest.files != null) {
                if (manifest.projectId.isEmpty()) {
                    manifest.projectId = projectId;
                }
                return manifest;
            }
            return empty(projectId);
        } catch (IOException | JsonParseException | IllegalStateException broken) {
            LOG.warning("[Ayakaleaf][Sync] 同步清单读取失败，按空清单处理：" + localDir, broken);
            return empty(projectId);
        }
    }

    /// Atomically saves the manifest into the bound directory.
    ///
    /// @param localDir the bound local directory
    /// @return whether the write succeeded; failures are logged
    public boolean save(Path localDir) {
        try {
            Path target = localDir.resolve(FILE_NAME);
            // The temp name starts with the manifest file name, so the
            // watcher's exclusion prefix covers both the atomic-replace
            // intermediate and the final file.
            Path temp = Files.createTempFile(localDir, FILE_NAME, ".tmp");
            try {
                Files.writeString(temp, GSON.toJson(this), StandardCharsets.UTF_8);
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
            return true;
        } catch (IOException failure) {
            LOG.warning("[Ayakaleaf][Sync] 同步清单写入失败：" + localDir, failure);
            return false;
        }
    }

    /// Returns a fresh empty manifest for the given project.
    ///
    /// @param projectId the bound project id
    public static SyncManifest empty(String projectId) {
        SyncManifest manifest = new SyncManifest();
        manifest.projectId = projectId;
        manifest.files = new ArrayList<>();
        return manifest;
    }
}
