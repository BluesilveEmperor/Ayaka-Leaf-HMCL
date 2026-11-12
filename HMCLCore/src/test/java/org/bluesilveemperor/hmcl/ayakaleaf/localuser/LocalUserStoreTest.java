// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.localuser;

import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Unit tests of [LocalUserStore]: the atomic JSON persistence of local
/// users, the case-insensitive name uniqueness and the CRUD surface.
@NotNullByDefault
public final class LocalUserStoreTest {

    /// Creates a minimal valid user with the given name.
    private static LocalUser user(String userName) {
        LocalUser user = new LocalUser();
        user.setId("id-" + userName.toLowerCase(java.util.Locale.ROOT));
        user.setUserName(userName);
        user.setDisplayName(userName);
        user.setPasswordHash("hash");
        user.setPasswordSalt("salt");
        user.setCreatedAt(1_000_000_000L);
        return user;
    }

    @Test
    public void testAddFindAndCount(@TempDir Path directory) throws IOException {
        LocalUserStore store = new LocalUserStore(directory.resolve("local-users.json"));
        assertEquals(0, store.count());
        store.add(user("alice"));

        assertEquals(1, store.count());
        assertTrue(store.userNameExists("alice"));
        assertTrue(store.userNameExists("ALICE"));

        Optional<LocalUser> found = store.findByUserName("Alice");
        assertTrue(found.isPresent());
        assertEquals("alice", found.get().getUserName());
        assertEquals(store.findByUserName("alice").get().getId(), store.findById("id-alice").get().getId());
        assertTrue(store.findById("missing").isEmpty());
    }

    @Test
    public void testDuplicateUserNameIsRejectedCaseInsensitively(@TempDir Path directory) throws IOException {
        LocalUserStore store = new LocalUserStore(directory.resolve("local-users.json"));
        store.add(user("alice"));
        assertThrows(IllegalStateException.class, () -> store.add(user("Alice")));
        assertEquals(1, store.count());
    }

    @Test
    public void testUpdateReplacesTheStoredUser(@TempDir Path directory) throws IOException {
        LocalUserStore store = new LocalUserStore(directory.resolve("local-users.json"));
        store.add(user("alice"));

        LocalUser updated = user("alice");
        updated.setDisplayName("Alice Cooper");
        store.update(updated);

        assertEquals("Alice Cooper", store.findByUserName("alice").get().getDisplayName());
        assertThrows(IllegalStateException.class, () -> store.update(user("ghost")));
    }

    @Test
    public void testDeleteRemovesTheUser(@TempDir Path directory) throws IOException {
        LocalUserStore store = new LocalUserStore(directory.resolve("local-users.json"));
        store.add(user("alice"));

        assertTrue(store.delete("id-alice"));
        assertEquals(0, store.count());
        assertFalse(store.delete("id-alice"));
        assertTrue(store.list().isEmpty());
    }

    @Test
    public void testUsersPersistAcrossStoreInstances(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("local-users.json");
        LocalUserStore first = new LocalUserStore(file);
        first.add(user("alice"));

        LocalUserStore second = new LocalUserStore(file);
        assertEquals(1, second.count());
        assertEquals("alice", second.findByUserName("alice").get().getUserName());
    }

    @Test
    public void testMalformedFileIsRejected(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("local-users.json");
        Files.writeString(file, "{ not valid json", StandardCharsets.UTF_8);
        assertThrows(IllegalStateException.class, () -> new LocalUserStore(file));
    }
}
