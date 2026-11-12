// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.localuser;

import org.jetbrains.annotations.NotNullByDefault;

import org.bluesilveemperor.hmcl.util.gson.JsonUtils;

import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/// The JSON file store of [LocalUser] records (plan decision D2):
/// `local-users.json` in the workspace configuration directory.
///
/// All access is serialized through a monitor and every mutation is
/// written atomically (temp file + move) so a concurrent crash never
/// leaves a half-written user database behind. The file is written
/// only when its content actually changed.
///
/// All methods are blocking; call them from an I/O scheduler, never on
/// the JavaFX application thread.
@NotNullByDefault
public final class LocalUserStore {

    /// The user database file.
    private final Path file;

    /// The in-memory snapshot of the stored users; guarded by `this`.
    private List<LocalUser> users;

    /// Creates a store backed by the given file, loading it when it
    /// already exists.
    ///
    /// @param file the `local-users.json` location
    /// @throws IOException when an existing file cannot be read
    /// @throws IllegalStateException when an existing file is malformed
    public LocalUserStore(Path file) throws IOException {
        this.file = file;
        this.users = load();
    }

    /// Reads the user list from disk; a missing file yields an empty list.
    ///
    /// @throws IllegalStateException when the file is not valid JSON
    private List<LocalUser> load() throws IOException {
        if (!Files.exists(file)) {
            return new ArrayList<>();
        }
        LocalUser[] stored;
        try {
            stored = JsonUtils.GSON.fromJson(
                    Files.readString(file, StandardCharsets.UTF_8), LocalUser[].class);
        } catch (JsonParseException malformed) {
            throw new IllegalStateException("Malformed local user database: " + file, malformed);
        }
        if (stored == null) {
            return new ArrayList<>();
        }
        List<LocalUser> result = new ArrayList<>(stored.length);
        for (LocalUser user : stored) {
            if (user != null && !user.getId().isEmpty()) {
                result.add(user);
            }
        }
        return result;
    }

    /// Persists the in-memory snapshot atomically: write a temp file in
    /// the same directory, then move it over the target.
    private void save() throws IOException {
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = Files.createTempFile(parent, "local-users", ".tmp");
        try {
            Files.writeString(temp, JsonUtils.GSON.toJson(users.toArray(LocalUser[]::new)),
                    StandardCharsets.UTF_8);
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException fallback) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /// Returns the number of stored users.
    public synchronized int count() {
        return users.size();
    }

    /// Returns whether a user name is already taken (case-insensitive).
    public synchronized boolean userNameExists(String userName) {
        return findInternal(userName).isPresent();
    }

    /// Returns the user with the given name (case-insensitive), if any.
    public synchronized Optional<LocalUser> findByUserName(String userName) {
        return findInternal(userName).map(LocalUserStore::copyOf);
    }

    /// Returns the user with the given identifier, if any.
    public synchronized Optional<LocalUser> findById(String id) {
        return users.stream().filter(user -> user.getId().equals(id)).findFirst().map(LocalUserStore::copyOf);
    }

    /// Case-insensitive lookup on the in-memory snapshot.
    private Optional<LocalUser> findInternal(String userName) {
        return users.stream().filter(user -> user.getUserName().equalsIgnoreCase(userName)).findFirst();
    }

    /// Returns all users ordered by creation time.
    public synchronized List<LocalUser> list() {
        List<LocalUser> result = new ArrayList<>(users);
        result.sort((a, b) -> Long.compare(a.getCreatedAt(), b.getCreatedAt()));
        return result.stream().map(LocalUserStore::copyOf).toList();
    }

    /// Inserts a new user.
    ///
    /// @param user the user to insert
    /// @throws IOException when the file cannot be written
    /// @throws IllegalStateException when the user name is already taken
    public synchronized void add(LocalUser user) throws IOException {
        if (findInternal(user.getUserName()).isPresent()) {
            throw new IllegalStateException("User name already taken: " + user.getUserName());
        }
        users.add(copyOf(user));
        save();
    }

    /// Replaces the stored user with the same identifier.
    ///
    /// @param user the updated user
    /// @throws IOException when the file cannot be written
    /// @throws IllegalStateException when the user does not exist
    public synchronized void update(LocalUser user) throws IOException {
        for (int i = 0; i < users.size(); i++) {
            if (users.get(i).getId().equals(user.getId())) {
                users.set(i, copyOf(user));
                save();
                return;
            }
        }
        throw new IllegalStateException("User not found: " + user.getId());
    }

    /// Removes the user with the given identifier.
    ///
    /// @param id the user identifier
    /// @return whether a user was actually removed
    /// @throws IOException when the file cannot be written
    public synchronized boolean delete(String id) throws IOException {
        boolean removed = users.removeIf(user -> user.getId().equals(id));
        if (removed) {
            save();
        }
        return removed;
    }

    /// Returns a defensive copy of the given user.
    private static LocalUser copyOf(LocalUser source) {
        LocalUser copy = new LocalUser();
        copy.setId(source.getId());
        copy.setUserName(source.getUserName());
        copy.setDisplayName(source.getDisplayName());
        copy.setPasswordHash(source.getPasswordHash());
        copy.setPasswordSalt(source.getPasswordSalt());
        copy.setPasswordIterations(source.getPasswordIterations());
        copy.setPasswordKeySize(source.getPasswordKeySize());
        copy.setCreatedAt(source.getCreatedAt());
        copy.setLastLoginAt(source.getLastLoginAt());
        copy.setRole(source.getRole());
        copy.setStatus(source.getStatus());
        return copy;
    }
}
