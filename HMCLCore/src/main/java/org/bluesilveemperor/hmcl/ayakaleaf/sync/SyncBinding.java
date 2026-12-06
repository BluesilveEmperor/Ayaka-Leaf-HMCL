// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.sync;

import org.jetbrains.annotations.NotNullByDefault;

/// One local-folder bidirectional sync binding (US4 / FR-015): a single
/// local directory bound to a single Overleaf project.
///
/// The 1:1 constraint — one local directory binds at most one project
/// and one project binds at most one local directory — is enforced by
/// [FolderSyncService] when creating bindings; this model only carries
/// the persisted state.
///
/// The model is mutable on purpose: [FolderSyncService] updates the
/// paused flag and the last-sync timestamp in place and persists the
/// binding list through Gson, which requires a no-args constructor and
/// non-final fields.
@NotNullByDefault
public final class SyncBinding {

    /// The binding identifier (UUID, 36 chars).
    private String bindingId = "";

    /// The local directory (absolute, OS-native separators).
    private String localPath = "";

    /// The Overleaf project id (24-hex ObjectId).
    private String projectId = "";

    /// The project display name (UI and notices only).
    private String projectName = "";

    /// Whether the binding is paused (no watching, no sync while
    /// paused); volatile — updated from UI threads, read by sync cycles.
    private volatile boolean paused;

    /// The last successful sync time (epoch millis, 0 = never synced);
    /// volatile — updated by sync cycles, read by the UI thread.
    private volatile long lastSyncAtUtc;

    /// Creates an empty binding; used by Gson deserialization.
    public SyncBinding() {
    }

    /// Creates a binding with the given identifiers.
    ///
    /// @param bindingId the binding identifier
    /// @param localPath the local directory
    /// @param projectId the 24-hex project id
    /// @param projectName the project display name
    public SyncBinding(String bindingId, String localPath, String projectId, String projectName) {
        this.bindingId = bindingId;
        this.localPath = localPath;
        this.projectId = projectId;
        this.projectName = projectName;
    }

    /// Returns the binding identifier.
    public String bindingId() {
        return bindingId;
    }

    /// Returns the local directory (absolute, OS-native separators).
    public String localPath() {
        return localPath;
    }

    /// Returns the Overleaf project id.
    public String projectId() {
        return projectId;
    }

    /// Returns the project display name.
    public String projectName() {
        return projectName;
    }

    /// Sets the project display name.
    ///
    /// @param projectName the new display name
    public void setProjectName(String projectName) {
        this.projectName = projectName;
    }

    /// Returns whether the binding is paused.
    public boolean isPaused() {
        return paused;
    }

    /// Sets the paused flag; persisted by the service on the next
    /// bindings save.
    ///
    /// @param paused whether the binding is paused
    public void setPaused(boolean paused) {
        this.paused = paused;
    }

    /// Returns the last successful sync time (epoch millis, 0 = never).
    public long lastSyncAtUtc() {
        return lastSyncAtUtc;
    }

    /// Sets the last successful sync time (epoch millis).
    ///
    /// @param lastSyncAtUtc the timestamp
    public void setLastSyncAtUtc(long lastSyncAtUtc) {
        this.lastSyncAtUtc = lastSyncAtUtc;
    }
}
