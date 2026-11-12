// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.localuser;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The local-user business service (US5): registration, login and
/// account administration on top of [LocalUserStore], mirroring the
/// reference implementation's semantics.
///
/// The first registered user becomes the local [LocalUser.Role#ADMIN];
/// later users are regular users. Passwords are verified with
/// [PasswordHasher] and never leave the call in clear form — they are
/// neither stored nor logged. All methods are blocking; call them from
/// an I/O scheduler, never on the JavaFX application thread.
@NotNullByDefault
public final class LocalUserService {

    /// The user name rule: 3-16 letters, digits or underscores.
    public static final Pattern USER_NAME_PATTERN = Pattern.compile("^[A-Za-z0-9_]{3,16}$");

    /// The minimum password length.
    public static final int MIN_PASSWORD_LENGTH = 6;

    /// The maximum password length.
    public static final int MAX_PASSWORD_LENGTH = 128;

    private final LocalUserStore store;

    /// Creates the service on top of the given store.
    public LocalUserService(LocalUserStore store) {
        this.store = store;
    }

    /// Returns whether the user name is valid.
    public static boolean isValidUserName(String userName) {
        return !userName.isBlank() && USER_NAME_PATTERN.matcher(userName).matches();
    }

    /// Returns whether the password length is within the accepted range.
    public static boolean isValidPassword(String password) {
        return !password.isEmpty() && password.length() >= MIN_PASSWORD_LENGTH
                && password.length() <= MAX_PASSWORD_LENGTH;
    }

    /// The outcome of an operation that may produce a user.
    public record Outcome(LocalUserResult result, @Nullable LocalUser user) {
        /// Creates a failed outcome without a user.
        public static Outcome of(LocalUserResult result) {
            return new Outcome(result, null);
        }
    }

    /// Registers a new user; the first registered user becomes the local
    /// administrator.
    ///
    /// @param userName the requested login name
    /// @param password the clear password, never stored or logged
    /// @param displayName the display name, defaults to the login name
    /// @return the outcome with the created user on success
    public Outcome register(String userName, String password, String displayName) {
        if (!isValidUserName(userName)) {
            return Outcome.of(LocalUserResult.INVALID_USERNAME);
        }
        if (!isValidPassword(password)) {
            return Outcome.of(LocalUserResult.INVALID_PASSWORD);
        }
        if (store.userNameExists(userName)) {
            return Outcome.of(LocalUserResult.USERNAME_TAKEN);
        }
        PasswordHasher.Hash hash = PasswordHasher.hash(password);
        LocalUser user = new LocalUser();
        user.setId(UUID.randomUUID().toString().replace("-", ""));
        user.setUserName(userName);
        user.setDisplayName(displayName.isBlank() ? userName : displayName.trim());
        user.setPasswordHash(hash.hash());
        user.setPasswordSalt(hash.salt());
        user.setPasswordIterations(hash.iterations());
        user.setPasswordKeySize(hash.keySize());
        user.setCreatedAt(System.currentTimeMillis());
        user.setRole(store.count() == 0 ? LocalUser.Role.ADMIN : LocalUser.Role.USER);
        user.setStatus(LocalUser.Status.ACTIVE);
        try {
            store.add(user);
        } catch (IllegalStateException nameRace) {
            return Outcome.of(LocalUserResult.USERNAME_TAKEN);
        } catch (IOException | UncheckedIOException io) {
            LOG.warning("[LocalUser] failed to persist new user " + userName, io);
            return Outcome.of(LocalUserResult.USERNAME_TAKEN);
        }
        return new Outcome(LocalUserResult.SUCCESS, user);
    }

    /// Verifies the credentials and stamps the last-login time on success.
    ///
    /// @param userName the login name, matched case-insensitively
    /// @param password the clear password, never stored or logged
    /// @return the outcome with the authenticated user on success
    public Outcome authenticate(String userName, String password) {
        if (userName.isBlank() || password.isEmpty()) {
            return Outcome.of(LocalUserResult.INVALID_USERNAME);
        }
        Optional<LocalUser> found = store.findByUserName(userName);
        if (found.isEmpty()) {
            return Outcome.of(LocalUserResult.USER_NOT_FOUND);
        }
        LocalUser user = found.get();
        if (user.getStatus() == LocalUser.Status.DISABLED) {
            return Outcome.of(LocalUserResult.USER_DISABLED);
        }
        if (!PasswordHasher.verify(password, user.getPasswordHash(), user.getPasswordSalt(),
                user.getPasswordIterations(), user.getPasswordKeySize())) {
            return Outcome.of(LocalUserResult.WRONG_PASSWORD);
        }
        // Stamp the audit field; a failed write is only a warning, the
        // login itself stays valid.
        user.setLastLoginAt(System.currentTimeMillis());
        try {
            store.update(user);
        } catch (IOException | UncheckedIOException io) {
            LOG.warning("[LocalUser] failed to stamp last login for " + userName, io);
        }
        return new Outcome(LocalUserResult.SUCCESS, user);
    }

    /// Changes the password of the given user after verifying the old one.
    ///
    /// @param userId the user identifier
    /// @param oldPassword the current clear password
    /// @param newPassword the new clear password, never stored or logged
    /// @return the operation outcome
    public LocalUserResult changePassword(String userId, String oldPassword, String newPassword) {
        if (!isValidPassword(newPassword)) {
            return LocalUserResult.INVALID_PASSWORD;
        }
        Optional<LocalUser> found = store.findById(userId);
        if (found.isEmpty()) {
            return LocalUserResult.USER_NOT_FOUND;
        }
        LocalUser user = found.get();
        if (!PasswordHasher.verify(oldPassword, user.getPasswordHash(), user.getPasswordSalt(),
                user.getPasswordIterations(), user.getPasswordKeySize())) {
            return LocalUserResult.WRONG_PASSWORD;
        }
        return applyNewPassword(user, newPassword);
    }

    /// Resets the password of the given user without the old password;
    /// reserved for the local administrator.
    ///
    /// @param userId the user identifier
    /// @param newPassword the new clear password, never stored or logged
    /// @return the operation outcome
    public LocalUserResult resetPassword(String userId, String newPassword) {
        if (!isValidPassword(newPassword)) {
            return LocalUserResult.INVALID_PASSWORD;
        }
        Optional<LocalUser> found = store.findById(userId);
        if (found.isEmpty()) {
            return LocalUserResult.USER_NOT_FOUND;
        }
        return applyNewPassword(found.get(), newPassword);
    }

    /// Applies a freshly derived password hash to the user.
    private LocalUserResult applyNewPassword(LocalUser user, String newPassword) {
        PasswordHasher.Hash hash = PasswordHasher.hash(newPassword);
        user.setPasswordHash(hash.hash());
        user.setPasswordSalt(hash.salt());
        user.setPasswordIterations(hash.iterations());
        user.setPasswordKeySize(hash.keySize());
        try {
            store.update(user);
        } catch (IOException | UncheckedIOException io) {
            LOG.warning("[LocalUser] failed to persist new password for " + user.getUserName(), io);
            return LocalUserResult.USER_NOT_FOUND;
        }
        return LocalUserResult.SUCCESS;
    }

    /// Enables or disables the given user.
    ///
    /// @param userId the user identifier
    /// @param disabled whether the user should be disabled
    /// @return the operation outcome
    public LocalUserResult setDisabled(String userId, boolean disabled) {
        Optional<LocalUser> found = store.findById(userId);
        if (found.isEmpty()) {
            return LocalUserResult.USER_NOT_FOUND;
        }
        LocalUser user = found.get();
        user.setStatus(disabled ? LocalUser.Status.DISABLED : LocalUser.Status.ACTIVE);
        try {
            store.update(user);
        } catch (IOException | UncheckedIOException io) {
            LOG.warning("[LocalUser] failed to persist status for " + user.getUserName(), io);
            return LocalUserResult.USER_NOT_FOUND;
        }
        return LocalUserResult.SUCCESS;
    }

    /// Deletes the given user record.
    ///
    /// @param userId the user identifier
    /// @return the operation outcome
    public LocalUserResult delete(String userId) {
        try {
            return store.delete(userId) ? LocalUserResult.SUCCESS : LocalUserResult.USER_NOT_FOUND;
        } catch (IOException | UncheckedIOException io) {
            LOG.warning("[LocalUser] failed to delete user " + userId, io);
            return LocalUserResult.USER_NOT_FOUND;
        }
    }

    /// Returns all users ordered by creation time.
    public List<LocalUser> list() {
        return store.list();
    }

    /// Returns the user with the given identifier, if any.
    public Optional<LocalUser> findById(String userId) {
        return store.findById(userId);
    }

    /// Returns the user with the given name (case-insensitive), if any.
    public Optional<LocalUser> findByUserName(String userName) {
        return store.findByUserName(userName);
    }
}
