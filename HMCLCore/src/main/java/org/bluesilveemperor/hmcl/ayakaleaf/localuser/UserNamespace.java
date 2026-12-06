// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.localuser;

import org.jetbrains.annotations.NotNullByDefault;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;

/// A per-user data namespace (plan decision R10): user-level data files
/// live under `config/users/<userName>/`, so every local user owns an
/// isolated directory for Overleaf credential indexes, sync bindings,
/// MCP defaults and template history — switching the logged-in user
/// switches the namespace (see [UserNamespaceManager]).
///
/// The namespace is a pure path scope: the directory is derived from a
/// validated user name (`^[A-Za-z0-9_]{3,16}$`, no path separators), and
/// [resolve] rejects any relative path that would escape the directory,
/// so a namespace can never address another user's data.
///
/// All methods are blocking; call them from an I/O scheduler, never on
/// the JavaFX application thread.
@NotNullByDefault
public final class UserNamespace {

    /// The owner's login name.
    private final String userName;

    /// The namespace directory `config/users/<userName>/`, normalized.
    private final Path directory;

    /// Creates the namespace for the given user under the users root.
    ///
    /// @param usersRoot the users root directory (`config/users/`)
    /// @param userName a valid local user name
    /// @throws IllegalArgumentException when the user name is not a valid local user name
    public static UserNamespace forUser(Path usersRoot, String userName) {
        if (!LocalUserService.isValidUserName(userName)) {
            throw new IllegalArgumentException("Not a valid local user name: " + userName);
        }
        return new UserNamespace(userName, usersRoot.resolve(userName).normalize());
    }

    private UserNamespace(String userName, Path directory) {
        this.userName = userName;
        this.directory = directory;
    }

    /// Returns the owner's login name.
    public String userName() {
        return userName;
    }

    /// Returns the namespace directory; it may not exist on disk yet
    /// until the first [writeText].
    public Path directory() {
        return directory;
    }

    /// Resolves a relative file path inside the namespace.
    ///
    /// @param relativeFile a relative path such as `mcp.json` or
    ///         `sync/bindings.json`
    /// @return the normalized path inside the namespace directory
    /// @throws IllegalArgumentException when the path is absolute,
    ///         empty, or normalizes outside the namespace directory
    public Path resolve(String relativeFile) {
        Path resolved = directory.resolve(relativeFile).normalize();
        if (resolved.equals(directory) || !resolved.startsWith(directory)) {
            throw new IllegalArgumentException("Path escapes the user namespace: " + relativeFile);
        }
        return resolved;
    }

    /// Returns whether a file exists inside the namespace.
    public boolean exists(String relativeFile) {
        return Files.exists(resolve(relativeFile));
    }

    /// Reads a UTF-8 text file inside the namespace.
    ///
    /// @param relativeFile a relative path accepted by [resolve]
    /// @return the file content, or `Optional.empty()` when absent
    /// @throws IOException when the file exists but cannot be read
    public Optional<String> readText(String relativeFile) throws IOException {
        try {
            return Optional.of(Files.readString(resolve(relativeFile), StandardCharsets.UTF_8));
        } catch (NoSuchFileException missing) {
            return Optional.empty();
        }
    }

    /// Atomically writes a UTF-8 text file inside the namespace,
    /// creating missing parent directories: the payload first lands in a
    /// sibling temporary file and then replaces the target, so a failed
    /// write never truncates an existing file.
    ///
    /// @param relativeFile a relative path accepted by [resolve]
    /// @param content the file content
    /// @throws IOException when the write fails
    public void writeText(String relativeFile, String content) throws IOException {
        Path target = resolve(relativeFile);
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = Files.createTempFile(parent, "user-namespace", ".tmp");
        try {
            Files.writeString(temp, content, StandardCharsets.UTF_8);
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
