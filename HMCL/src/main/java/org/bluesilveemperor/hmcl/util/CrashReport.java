// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.util;

import org.bluesilveemperor.hmcl.Metadata;
import org.bluesilveemperor.hmcl.util.platform.Architecture;
import org.bluesilveemperor.hmcl.util.platform.OperatingSystem;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/// A lightweight, local-only crash report combining the failing thread, throwable, and system details.
///
/// The report is only formatted for display in the crash window and the log file;
/// no data leaves the local machine.
public class CrashReport {

    /// The thread in which the uncaught exception was thrown.
    private final Thread thread;

    /// The uncaught throwable.
    private final Throwable throwable;

    /// The pre-rendered stack trace of the throwable.
    private final String stackTrace;

    /// Creates a crash report for an uncaught throwable.
    ///
    /// @param thread the thread in which the exception was thrown
    /// @param throwable the uncaught throwable
    public CrashReport(Thread thread, Throwable throwable) {
        this.thread = thread;
        this.throwable = throwable;
        this.stackTrace = StringUtils.getStackTrace(throwable);
    }

    /// Returns the uncaught throwable.
    public Throwable getThrowable() {
        return this.throwable;
    }

    /// Returns whether the crash is worth showing to the user.
    ///
    /// Crashes whose stack trace does not involve launcher code, and JVM-level
    /// failures, are treated as not reportable.
    public boolean shouldBeReport() {
        if (!stackTrace.contains("org.bluesilveemperor"))
            return false;

        if (throwable instanceof VirtualMachineError)
            return false;

        return true;
    }

    /// Returns the formatted multi-line crash report text.
    public String getDisplayText() {
        return "---- AyakaLeafLauncher Crash Report ----\n" +
                "  Version: " + Metadata.VERSION + "\n" +
                "  Time: " + DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").format(LocalDateTime.now()) + "\n" +
                "  Thread: " + thread + "\n" +
                "\n  Content: \n    " +
                stackTrace + "\n\n" +
                "-- System Details --\n" +
                "  Operating System: " + OperatingSystem.SYSTEM_NAME + ' ' + OperatingSystem.SYSTEM_VERSION.getVersion() + "\n" +
                "  System Architecture: " + Architecture.SYSTEM_ARCH.getDisplayName() + "\n" +
                "  Java Architecture: " + Architecture.CURRENT_ARCH.getDisplayName() + "\n" +
                "  Java Version: " + System.getProperty("java.version") + ", " + System.getProperty("java.vendor") + "\n" +
                "  Java VM Version: " + System.getProperty("java.vm.name") + " (" + System.getProperty("java.vm.info") + "), " + System.getProperty("java.vm.vendor") + "\n" +
                "  JVM Max Memory: " + Runtime.getRuntime().maxMemory() + "\n" +
                "  JVM Total Memory: " + Runtime.getRuntime().totalMemory() + "\n" +
                "  JVM Free Memory: " + Runtime.getRuntime().freeMemory() + "\n";
    }
}
