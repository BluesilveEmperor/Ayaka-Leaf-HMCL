// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.util.platform;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/// Describes the currently running Java virtual machine.
///
/// This class exposes only launcher-self inspection helpers: the running JVM's
/// major version, whether its JIT compiler is enabled, and the path of its
/// `java` executable. It does not manage or discover other Java installations.
public final class JavaRuntime {

    /// The major version of the running JVM, parsed from the `java.version` system property.
    public static final int CURRENT_VERSION;

    /// Whether the running JVM reports a just-in-time compiler as enabled.
    public static final boolean CURRENT_JIT_ENABLED;

    /// The real path of the running JVM's `java` executable, or `null` when it cannot be located.
    private static final @Nullable Path CURRENT_BINARY;

    static {
        CURRENT_VERSION = parseMajorVersion(System.getProperty("java.version", ""));

        String vmInfo = System.getProperty("java.vm.info", "");
        CURRENT_JIT_ENABLED = !vmInfo.contains("interpreted mode") // HotSpot
                && !vmInfo.contains("JIT disabled"); // J9

        String javaHome = System.getProperty("java.home");
        Path executable = null;
        if (javaHome != null) {
            executable = Paths.get(javaHome, "bin", OperatingSystem.CURRENT_OS.getJavaExecutable());
            try {
                executable = executable.toRealPath();
            } catch (IOException ignored) {
            }

            if (!Files.isRegularFile(executable)) {
                executable = null;
            }
        }
        CURRENT_BINARY = executable;
    }

    /// Prevents instantiation of this utility class.
    private JavaRuntime() {
    }

    /// Returns the real path of the running JVM's `java` executable.
    ///
    /// @return the executable path, or `null` when `java.home` is unset or the binary is missing
    public static @Nullable Path getCurrentBinary() {
        return CURRENT_BINARY;
    }

    /// Parses a Java major version from a `java.version`-style string.
    ///
    /// Pre-Java-9 version strings such as `1.8.0_302` yield `8`; modern strings
    /// such as `17.0.2` yield `17`. Unparseable input yields `-1`.
    ///
    /// @param version the version string to parse
    /// @return the major version, or `-1` when the string does not start with a recognizable version
    public static int parseMajorVersion(String version) {
        String s = version.trim();
        if (s.startsWith("1.")) {
            s = s.substring(2);
        }

        int end = 0;
        while (end < s.length() && Character.isDigit(s.charAt(end))) {
            end++;
        }

        if (end == 0) {
            return -1;
        }

        try {
            return Integer.parseInt(s.substring(0, end));
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
