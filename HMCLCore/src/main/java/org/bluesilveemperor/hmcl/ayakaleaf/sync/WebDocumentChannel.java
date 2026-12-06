// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.sync;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonParseException;
import com.google.gson.Gson;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// WebView-backed [DocumentChannel] (plan decision R3, primary
/// implementation): text writes run inside the embedded workbench
/// page's editor — the page-side bridge (`sync-bridge.js`, injected
/// through the script registry) replaces the open document in
/// CodeMirror and lets the page's own realtime save propagate the
/// update — so the write takes the exact same channel as an editor
/// keystroke and online collaborators see it within seconds.
///
/// `HMCLCore` has no JavaFX dependency, so the workbench integration is
/// inverted through [Host], implemented by the UI layer
/// (`WorkbenchWindow`). While the workbench page is unavailable, writes
/// are queued ("Workbench 未打开时推送挂起入队，打开后补发") and flushed
/// by [notifyPageReady] once the page shows the bound project.
///
/// All methods are blocking; call them on an I/O scheduler, never on
/// the JavaFX application thread. The page-host callbacks
/// ([notifyPageReady], [onRemoteDocChanged]) may arrive from any thread.
@NotNullByDefault
public final class WebDocumentChannel implements DocumentChannel {

    /// The workbench page host, implemented by the UI layer; every
    /// method may be called from any thread and must hop to the JavaFX
    /// application thread internally when it touches the WebView.
    public interface Host {

        /// Returns whether the workbench window currently exists.
        boolean isWorkbenchOpen();

        /// Returns whether the workbench page currently shows the given
        /// project.
        ///
        /// @param projectId the 24-hex project id
        boolean isProjectShown(String projectId);

        /// Brings up (or brings to front) the workbench window on the
        /// given project; asynchronous — the page load completes later
        /// and is reported through the page-ready callback.
        ///
        /// @param projectId the 24-hex project id
        void openWorkbench(String projectId);

        /// Runs JavaScript in the workbench page and returns the result
        /// value serialized to a string; returns `null` when the page
        /// is unavailable or the script threw.
        ///
        /// @param script the JavaScript expression to evaluate
        /// @return the serialized result, or `null`
        @Nullable String executeScript(String script);

        /// Installs the page-readiness callback: the host invokes it
        /// with the currently shown project id whenever the page
        /// (re)loads with the sync bridge active; `null` reports a page
        /// outside any project.
        ///
        /// @param callback the consumer of the shown project id
        void setPageReadyCallback(@Nullable Consumer<String> callback);
    }

    /// The budget for one in-page document write (open file, replace,
    /// save propagation).
    private static final Duration SET_DOC_TIMEOUT = Duration.ofSeconds(30);

    /// The interval between polling the in-page write state.
    private static final long POLL_INTERVAL_MILLIS = 250;

    /// The process-wide default channel, `null` until
    /// [initializeDefault].
    private static volatile @Nullable WebDocumentChannel defaultChannel;

    /// The JSON serializer for script arguments.
    private static final Gson GSON = new Gson();

    /// The page host.
    private final Host host;

    /// Guards [currentProject] and [pendingWrites].
    private final Object gate = new Object();

    /// The bound project id, `null` while closed; guarded by [gate].
    private @Nullable String currentProject;

    /// The queued writes flushed once the page becomes ready; guarded
    /// by [gate].
    private final ArrayDeque<PendingWrite> pendingWrites = new ArrayDeque<>();

    /// The registered remote-change listeners.
    private final CopyOnWriteArrayList<RemoteChangeListener> listeners = new CopyOnWriteArrayList<>();

    /// Serializes the asynchronous queue flushes off the caller thread.
    private final ExecutorService flushExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "ayaka-doc-channel-flush");
        thread.setDaemon(true);
        return thread;
    });

    /// A queued write, flushed when the page becomes ready.
    private record PendingWrite(String projectId, String path, String content) {
    }

    /// Creates the channel on top of the page host.
    ///
    /// @param host the workbench page host
    public WebDocumentChannel(Host host) {
        this.host = host;
        host.setPageReadyCallback(this::notifyPageReady);
    }

    /// Initializes the process-wide default channel (idempotent); the
    /// first host wins.
    ///
    /// @param host the workbench page host
    public static synchronized void initializeDefault(Host host) {
        if (defaultChannel == null) {
            defaultChannel = new WebDocumentChannel(host);
            LOG.info("[AyakaLeaf] document channel initialized on the workbench page host");
        }
    }

    /// Returns the process-wide default channel, or `null` before
    /// [initializeDefault].
    public static @Nullable WebDocumentChannel getDefault() {
        return defaultChannel;
    }

    @Override
    public boolean isReady() {
        String project;
        synchronized (gate) {
            project = currentProject;
        }
        return project != null && host.isWorkbenchOpen() && host.isProjectShown(project);
    }

    @Override
    public boolean isPageShowing(String projectId) {
        return host.isWorkbenchOpen() && host.isProjectShown(projectId);
    }

    @Override
    public void open(String projectId) {
        synchronized (gate) {
            currentProject = projectId;
        }
        if (!host.isWorkbenchOpen() || !host.isProjectShown(projectId)) {
            host.openWorkbench(projectId);
        }
    }

    @Override
    public SetDocResult setDoc(String path, String content) {
        String project;
        boolean pageReady;
        synchronized (gate) {
            project = currentProject;
            if (project == null) {
                LOG.warning("[AyakaLeaf] document channel setDoc rejected: no project bound");
                return SetDocResult.FAILED;
            }
            pageReady = host.isWorkbenchOpen() && host.isProjectShown(project);
            if (!pageReady) {
                // The page is unavailable: keep the write and flush it
                // once the workbench shows the project again.
                pendingWrites.addLast(new PendingWrite(project, path, content));
                LOG.info("[AyakaLeaf] document channel queued a write for " + path
                        + " (workbench not showing project " + project + ")");
                return SetDocResult.QUEUED;
            }
        }
        return applySetDoc(project, path, content);
    }

    @Override
    public List<DocEntry> listDocs() {
        String result = host.executeScript(
                "window.__ayakaDocBridge ? window.__ayakaDocBridge.listDocs() : null");
        if (result == null || "null".equals(result) || result.isBlank()) {
            return List.of();
        }
        try {
            JsonElement root = JsonParser.parseString(result);
            if (!root.isJsonArray()) {
                return List.of();
            }
            List<DocEntry> entries = new ArrayList<>();
            for (JsonElement item : root.getAsJsonArray()) {
                if (!item.isJsonObject()) {
                    continue;
                }
                JsonObject object = item.getAsJsonObject();
                JsonElement path = object.get("path");
                if (path == null || !path.isJsonPrimitive() || path.getAsString().isBlank()) {
                    continue;
                }
                JsonElement binary = object.get("binary");
                entries.add(new DocEntry(path.getAsString(),
                        binary != null && binary.isJsonPrimitive() && binary.getAsBoolean()));
            }
            return List.copyOf(entries);
        } catch (JsonParseException | IllegalStateException broken) {
            LOG.warning("[AyakaLeaf] document channel listDocs parse failure", broken);
            return List.of();
        }
    }

    @Override
    public void close() {
        synchronized (gate) {
            currentProject = null;
            pendingWrites.clear();
        }
    }

    @Override
    public void addRemoteChangeListener(RemoteChangeListener listener) {
        listeners.add(listener);
    }

    @Override
    public void removeRemoteChangeListener(RemoteChangeListener listener) {
        listeners.remove(listener);
    }

    /// Called by the host (from any thread) when the workbench page
    /// (re)loaded with the bridge active; flushes queued writes of the
    /// shown project off the caller thread.
    ///
    /// @param projectId the shown project id, or `null` outside a project
    public void notifyPageReady(@Nullable String projectId) {
        if (projectId == null) {
            return;
        }
        flushExecutor.execute(() -> flushPendingWrites(projectId));
    }

    /// Called by the host (from any thread) when the page-side bridge
    /// reported a remote document change; notifies the registered
    /// listeners, isolating their failures.
    ///
    /// @param path the project-relative document path
    public void onRemoteDocChanged(String path) {
        for (RemoteChangeListener listener : listeners) {
            try {
                listener.onRemoteDocChanged(path);
            } catch (RuntimeException failure) {
                LOG.warning("[AyakaLeaf] a document-channel listener failed", failure);
            }
        }
    }

    /// Applies one write against the currently shown project page.
    private SetDocResult applySetDoc(String projectId, String path, String content) {
        try {
            String token = host.executeScript("window.__ayakaDocBridge"
                    + " ? window.__ayakaDocBridge.beginSetDoc(" + GSON.toJson(path) + ", "
                    + GSON.toJson(content) + ") : null");
            if (token == null || "null".equals(token) || token.isBlank()) {
                LOG.warning("[AyakaLeaf] document channel setDoc failed for " + path
                        + ": the page-side bridge is missing");
                return SetDocResult.FAILED;
            }
            long deadline = System.nanoTime() + SET_DOC_TIMEOUT.toNanos();
            while (System.nanoTime() < deadline) {
                Thread.sleep(POLL_INTERVAL_MILLIS);
                String result = host.executeScript("window.__ayakaDocBridge"
                        + " ? window.__ayakaDocBridge.pollSetDoc(" + GSON.toJson(token) + ") : null");
                if (result == null || "null".equals(result)) {
                    // Still running; keep polling until the budget ends.
                    continue;
                }
                if ("unknown-token".equals(result)) {
                    LOG.warning("[AyakaLeaf] document channel setDoc failed for " + path
                            + ": the page lost the write token");
                    return SetDocResult.FAILED;
                }
                return parseSetDocResult(path, result);
            }
            LOG.warning("[AyakaLeaf] document channel setDoc timed out for " + path);
            return SetDocResult.FAILED;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return SetDocResult.FAILED;
        }
    }

    /// Parses the page-side write result (`{"status":...}`).
    private SetDocResult parseSetDocResult(String path, String result) {
        try {
            JsonObject root = JsonParser.parseString(result).getAsJsonObject();
            String status = root.has("status") && root.get("status").isJsonPrimitive()
                    ? root.get("status").getAsString() : "";
            if ("applied".equals(status)) {
                return SetDocResult.APPLIED;
            }
            JsonElement message = root.get("message");
            LOG.warning("[AyakaLeaf] document channel setDoc rejected for " + path + ": "
                    + (message != null && message.isJsonPrimitive() ? message.getAsString() : status));
            return SetDocResult.FAILED;
        } catch (JsonParseException | IllegalStateException broken) {
            LOG.warning("[AyakaLeaf] document channel setDoc result parse failure for " + path, broken);
            return SetDocResult.FAILED;
        }
    }

    /// Flushes the queued writes of the given project; a write that
    /// lands while the page moved on is re-queued.
    private void flushPendingWrites(String projectId) {
        List<PendingWrite> toFlush = new ArrayList<>();
        synchronized (gate) {
            if (!projectId.equals(currentProject)) {
                return;
            }
            while (!pendingWrites.isEmpty()) {
                toFlush.add(pendingWrites.removeFirst());
            }
        }
        boolean pageReady = host.isWorkbenchOpen() && host.isProjectShown(projectId);
        for (PendingWrite write : toFlush) {
            if (!pageReady) {
                synchronized (gate) {
                    pendingWrites.addLast(write);
                }
                return;
            }
            SetDocResult result = applySetDoc(projectId, write.path(), write.content());
            if (result != SetDocResult.APPLIED) {
                // Keep the write queued; the next page-ready event retries.
                synchronized (gate) {
                    pendingWrites.addLast(write);
                }
                return;
            }
            LOG.info("[AyakaLeaf] document channel flushed a queued write for " + write.path());
        }
    }
}
