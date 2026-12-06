// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.mcp;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// Single-flight background runner for the blocking service operations
/// (start / stop / deploy) triggered through MCP tools (US6).
///
/// The MCP tools return immediately after submitting the operation; the
/// agent polls `ayakaleaf_status` for progress, so the call is not cut
/// short by the client's default MCP timeout. Only one operation may run
/// at a time — a second `tryStart` while one is running is rejected
/// instead of queued, mirroring the reference implementation's
/// `AgentOperationRunner`.
@NotNullByDefault
public final class McpOperationRunner {

    /// One state snapshot of the tracked operation, safe to read from
    /// any thread.
    ///
    /// @param state `idle`, `running`, `succeeded` or `failed`
    /// @param title the operation title, e.g. `启动服务`
    /// @param progress the latest progress line, empty before the first
    ///                 update
    /// @param error the failure message, `null` unless failed
    public record Snapshot(String state, String title, String progress, @Nullable String error) {

        /// The snapshot reported before any operation ran.
        public static final Snapshot IDLE = new Snapshot("idle", "", "", null);
    }

    /// One blocking operation body: receives the progress consumer and
    /// may throw; the runner records the failure message.
    @FunctionalInterface
    public interface Operation {

        /// Runs the operation.
        ///
        /// @param progress the progress consumer, thread-safe
        /// @throws Exception when the operation fails
        void run(Consumer<String> progress) throws Exception;
    }

    /// Admits at most one concurrent operation.
    private static final Semaphore GATE = new Semaphore(1);

    /// Guards the mutable snapshot fields.
    private static final ReentrantLock SYNC = new ReentrantLock();

    /// The current operation state; guarded by [SYNC].
    private static Snapshot snapshot = Snapshot.IDLE;

    private McpOperationRunner() {
    }

    /// Returns the current operation snapshot (thread-safe).
    ///
    /// @return the state, title, progress and error of the last/running
    ///         operation
    public static Snapshot snapshot() {
        SYNC.lock();
        try {
            return snapshot;
        } finally {
            SYNC.unlock();
        }
    }

    /// Attempts to start a background operation; returns `false` when
    /// another operation is still running (nothing is queued).
    ///
    /// @param title the operation title shown by `ayakaleaf_status`
    /// @param operation the blocking operation body
    /// @return whether the operation was started
    public static boolean tryStart(String title, Operation operation) {
        if (!GATE.tryAcquire()) {
            return false;
        }
        SYNC.lock();
        try {
            snapshot = new Snapshot("running", title, "", null);
        } finally {
            SYNC.unlock();
        }
        Thread worker = new Thread(() -> runOperation(title, operation), "ayaka-mcp-operation");
        worker.setDaemon(true);
        worker.start();
        return true;
    }

    /// Runs one operation on the worker thread, tracking its outcome.
    private static void runOperation(String title, Operation operation) {
        try {
            operation.run(progress -> {
                SYNC.lock();
                try {
                    snapshot = new Snapshot("running", title, progress,
                            snapshot().error());
                } finally {
                    SYNC.unlock();
                }
            });
            SYNC.lock();
            try {
                snapshot = new Snapshot("succeeded", title, snapshot().progress(), null);
            } finally {
                SYNC.unlock();
            }
        } catch (Throwable failure) {
            SYNC.lock();
            try {
                snapshot = new Snapshot("failed", title, snapshot().progress(),
                        String.valueOf(failure.getMessage()));
            } finally {
                SYNC.unlock();
            }
            LOG.warning("[AyakaLeaf] MCP background operation failed: " + title, failure);
        } finally {
            GATE.release();
        }
    }

    /// Waits until no operation is running any more, at most `timeout`.
    ///
    /// @param timeout the maximum wait duration
    /// @throws InterruptedException when the waiting thread is interrupted
    public static void waitForIdle(Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (!"running".equals(snapshot().state())) {
                return;
            }
            Thread.sleep(500);
        }
    }
}
