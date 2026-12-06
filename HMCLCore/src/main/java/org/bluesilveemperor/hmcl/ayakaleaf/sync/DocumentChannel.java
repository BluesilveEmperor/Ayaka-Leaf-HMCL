// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.sync;

import org.jetbrains.annotations.NotNullByDefault;

import java.util.List;

/// The document write channel (plan decision R3): the abstraction for
/// text-document writes that go through the **editor's own save
/// channel** — the same path a typing collaborator's keystrokes take —
/// so online collaborators observe the change in real time and no
/// side-channel write can desynchronize the editor.
///
/// Implementations:
///
/// - [WebDocumentChannel] (primary): drives the embedded workbench
///   WebView's editor in-page, letting the page's own realtime save
///   propagate the update;
/// - binary files are explicitly out of scope here: existing binary
///   files are never written through the doc channel (the spec forbids
///   silent overwrites); new binary files go through the web upload
///   endpoint instead (FR-018).
///
/// All methods are blocking; call them on an I/O scheduler, never on
/// the JavaFX application thread.
@NotNullByDefault
public interface DocumentChannel {

    /// The outcome of a [setDoc] attempt.
    enum SetDocResult {
        /// The content was written through the editor's save channel.
        APPLIED,
        /// The editor page is not (yet) available on the target
        /// project; the write was queued and will be flushed once the
        /// page becomes ready.
        QUEUED,
        /// The write was rejected: no project is bound, the page-side
        /// bridge is missing, or the write timed out.
        FAILED
    }

    /// One document entry of the open project, as seen by the editor
    /// page.
    ///
    /// @param path the project-relative document path
    /// @param binary whether the entry is a binary file (never
    ///                writable through the doc channel)
    record DocEntry(String path, boolean binary) {
    }

    /// Notified when a remote change — a collaborator or the web editor
    /// itself — touched a document of the open project.
    @FunctionalInterface
    interface RemoteChangeListener {

        /// Handles the remote change notification.
        ///
        /// @param path the project-relative document path
        void onRemoteDocChanged(String path);
    }

    /// Returns whether the channel's editor page is currently ready to
    /// accept writes for the bound project.
    boolean isReady();

    /// Returns whether the workbench page is currently showing the given
    /// project, regardless of the channel's binding: folder sync uses
    /// this to decide whether a text push can go through the editor's
    /// save channel now or must stay queued until the user opens the
    /// workbench on the project (plan decision R3).
    ///
    /// @param projectId the 24-hex Overleaf project id
    boolean isPageShowing(String projectId);

    /// Binds the channel to the given project and brings up the editor
    /// page on it when it is not showing yet; queued writes flush once
    /// the page is ready.
    ///
    /// @param projectId the 24-hex Overleaf project id
    void open(String projectId);

    /// Writes a text document through the editor's save channel,
    /// replacing the whole file content (last-writer-wins).
    ///
    /// @param path the project-relative document path
    /// @param content the full new document content
    /// @return the outcome; `QUEUED` writes flush automatically once
    ///         the page becomes ready
    SetDocResult setDoc(String path, String content);

    /// Lists the documents of the bound project as seen by the editor
    /// page; an unavailable page yields an empty list (the authoritative
    /// tree lives in the web client's mongo view).
    ///
    /// @return the document entries
    List<DocEntry> listDocs();

    /// Closes the channel, dropping any queued writes.
    void close();

    /// Registers a remote-change listener.
    ///
    /// @param listener the listener
    void addRemoteChangeListener(RemoteChangeListener listener);

    /// Removes a previously registered remote-change listener.
    ///
    /// @param listener the listener
    void removeRemoteChangeListener(RemoteChangeListener listener);
}
