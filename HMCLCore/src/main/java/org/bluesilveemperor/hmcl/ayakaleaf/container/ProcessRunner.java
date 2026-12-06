// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.container;

import org.jetbrains.annotations.NotNullByDefault;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// Shared blocking process runner for container engine CLIs and other
/// bundled CLI tools.
///
/// Spawns the executable with the given arguments, captures both output streams on
/// daemon threads (avoiding pipe-buffer deadlocks), enforces a hard timeout by
/// killing the whole process tree, and decodes output as UTF-8.
@NotNullByDefault
public final class ProcessRunner {

    private ProcessRunner() {
    }

    /// Runs the executable and captures the result.
    ///
    /// @param executable the executable path
    /// @param args the arguments following the executable
    /// @param timeoutMillis the hard timeout in milliseconds
    /// @return the captured result; never `null`
    public static EngineResult run(Path executable, List<String> args, long timeoutMillis) {
        List<String> command = new ArrayList<>();
        command.add(executable.toString());
        command.addAll(args);

        Process process;
        try {
            process = new ProcessBuilder(command).start();
        } catch (Throwable e) {
            LOG.warning("Failed to start container engine " + executable, e);
            return EngineResult.failure("无法启动容器引擎 " + executable.getFileName() + "：" + e.getMessage());
        }

        StringBuilder stdout = new StringBuilder();
        StringBuilder stderr = new StringBuilder();
        Thread stdoutThread = pumpStream(process.getInputStream(), stdout);
        Thread stderrThread = pumpStream(process.getErrorStream(), stderr);

        boolean finished;
        try {
            finished = process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            destroyProcessTree(process);
            return new EngineResult(-1, stdout.toString(), stderr.toString());
        }

        if (!finished) {
            LOG.warning("Container engine command timed out: " + command);
            destroyProcessTree(process);
            joinQuietly(stdoutThread, 2_000);
            joinQuietly(stderrThread, 2_000);
            return new EngineResult(-1, stdout.toString(), stderr.toString());
        }

        joinQuietly(stdoutThread, 5_000);
        joinQuietly(stderrThread, 5_000);
        return new EngineResult(process.exitValue(), stdout.toString(), stderr.toString());
    }

    /// Reads the stream fully into the target builder on a daemon thread.
    private static Thread pumpStream(java.io.InputStream stream, StringBuilder target) {
        Thread thread = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                int ch;
                while ((ch = reader.read()) != -1) {
                    target.append((char) ch);
                }
            } catch (Throwable ignored) {
                // The stream ends when the process dies; read errors are not actionable.
            }
        }, "Ayakaleaf-Engine-Stream");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    /// Joins a thread waiting at most the given milliseconds, ignoring interrupts.
    private static void joinQuietly(Thread thread, long millis) {
        try {
            thread.join(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /// Kills the process and all of its descendants.
    private static void destroyProcessTree(Process process) {
        try {
            process.toHandle().descendants().forEach(ProcessHandle::destroyForcibly);
            process.toHandle().destroyForcibly();
        } catch (Throwable ignored) {
            // The process may already be dead.
        }
    }
}
