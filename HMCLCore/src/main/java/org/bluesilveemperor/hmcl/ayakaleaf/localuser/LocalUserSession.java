// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.localuser;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The current local-user login session (US5): the authenticated user
/// is restored across launcher restarts from a small JSON file holding
/// only the user identifier — never credentials (plan decision D2).
///
/// A missing, corrupt or stale record (user deleted or disabled) is
/// treated as "not logged in" without throwing, so a broken session
/// file can never lock the user out of the launcher.
///
/// All methods are blocking; call them from an I/O scheduler, never on
/// the JavaFX application thread.
@NotNullByDefault
public final class LocalUserSession {

    /// The local-user service authenticating logins.
    private final LocalUserService service;

    /// The session file location.
    private final Path file;

    /// The registered user-switch listeners; see [addUserSwitchListener].
    private final CopyOnWriteArrayList<UserSwitchListener> userSwitchListeners = new CopyOnWriteArrayList<>();

    /// The authenticated user, `null` while logged out; guarded by `this`.
    private @Nullable LocalUser current;

    /// Notified after the authenticated user transitioned (login,
    /// logout, restore); listeners run outside the session lock and a
    /// listener failure is logged and never propagates.
    @FunctionalInterface
    public interface UserSwitchListener {

        /// Handles the authenticated-user transition.
        ///
        /// @param previous the user authenticated before the transition, `null` when logged out
        /// @param current the user authenticated after the transition, `null` when logged out
        void onUserSwitched(@Nullable LocalUser previous, @Nullable LocalUser current);
    }

    /// Creates the session on top of the given service.
    ///
    /// @param service the local-user service
    /// @param file the `local-user-session.json` location
    public LocalUserSession(LocalUserService service, Path file) {
        this.service = service;
        this.file = file;
    }

    /// Registers a listener notified after every authenticated-user
    /// transition.
    public void addUserSwitchListener(UserSwitchListener listener) {
        userSwitchListeners.add(listener);
    }

    /// Removes a previously registered user-switch listener.
    public void removeUserSwitchListener(UserSwitchListener listener) {
        userSwitchListeners.remove(listener);
    }

    /// Restores the persisted login state: reads the session file and
    /// resolves the stored user identifier. Any failure — missing file,
    /// corrupt JSON, deleted or disabled user — leaves the session
    /// logged out without throwing.
    public void restore() {
        fireUserSwitched(restoreLocked());
    }

    /// Locked part of [restore]; returns the transition to notify.
    private synchronized UserTransition restoreLocked() {
        LocalUser previous = current;
        current = null;
        if (!Files.exists(file)) {
            return new UserTransition(previous, null);
        }
        try {
            JsonObject record = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            String userId = record.get("userId").getAsString();
            if (userId.isBlank()) {
                return new UserTransition(previous, null);
            }
            LocalUser user = service.findById(userId).orElse(null);
            if (user == null || user.getStatus() == LocalUser.Status.DISABLED) {
                return new UserTransition(previous, null);
            }
            current = user;
            return new UserTransition(previous, user);
        } catch (RuntimeException | IOException broken) {
            LOG.warning("[LocalUser] failed to restore the login session, treating as logged out", broken);
            return new UserTransition(previous, null);
        }
    }

    /// Returns the authenticated user, or `null` while logged out.
    public synchronized @Nullable LocalUser current() {
        return current;
    }

    /// Returns whether a user is currently authenticated.
    public synchronized boolean isAuthenticated() {
        return current != null;
    }

    /// Returns whether the authenticated user is the local administrator.
    public synchronized boolean isCurrentAdmin() {
        LocalUser user = current;
        return user != null && user.getRole() == LocalUser.Role.ADMIN;
    }

    /// Authenticates with the given credentials and persists the session
    /// on success.
    ///
    /// @param userName the login name
    /// @param password the clear password, never stored or logged
    /// @return the outcome with the authenticated user on success
    public LocalUserService.Outcome login(String userName, String password) {
        LoginAttempt attempt = loginLocked(userName, password);
        fireUserSwitched(attempt.transition());
        return attempt.outcome();
    }

    /// Locked part of [login]; returns the outcome plus the transition
    /// to notify.
    private synchronized LoginAttempt loginLocked(String userName, String password) {
        LocalUser previous = current;
        LocalUserService.Outcome outcome = service.authenticate(userName, password);
        if (outcome.result() == LocalUserResult.SUCCESS && outcome.user() != null) {
            current = outcome.user();
            persist(outcome.user());
        }
        return new LoginAttempt(outcome, new UserTransition(previous, current));
    }

    /// Logs the current user out, clearing the session state and deleting
    /// the persisted record. Persistence failures do not fail the logout.
    public void logout() {
        fireUserSwitched(logoutLocked());
    }

    /// Locked part of [logout]; returns the transition to notify.
    private synchronized UserTransition logoutLocked() {
        LocalUser previous = current;
        current = null;
        try {
            Files.deleteIfExists(file);
        } catch (IOException io) {
            LOG.warning("[LocalUser] failed to delete the session file on logout", io);
        }
        return new UserTransition(previous, null);
    }

    /// An authenticated-user transition to notify after releasing the
    /// session lock.
    private record UserTransition(@Nullable LocalUser previous, @Nullable LocalUser current) {
    }

    /// The result of a locked login attempt: the service outcome plus
    /// the user transition to notify.
    private record LoginAttempt(LocalUserService.Outcome outcome, UserTransition transition) {
    }

    /// Notifies the user-switch listeners outside the session lock.
    ///
    /// Transitions that keep the same user are skipped, and a listener
    /// failure is logged and never propagates, so one broken consumer
    /// cannot break the login flow.
    private void fireUserSwitched(UserTransition transition) {
        LocalUser previous = transition.previous();
        LocalUser current = transition.current();
        if (previous == current
                || (previous != null && current != null && previous.getId().equals(current.getId()))) {
            return;
        }
        for (UserSwitchListener listener : userSwitchListeners) {
            try {
                listener.onUserSwitched(previous, current);
            } catch (RuntimeException failure) {
                LOG.warning("[LocalUser] a user-switch listener failed", failure);
            }
        }
    }

    /// Persists the session record for the given user, best-effort: a
    /// failed write only downgrades to a warning — the login stays valid
    /// for this run and the user re-authenticates on the next start.
    private void persist(LocalUser user) {
        JsonObject record = new JsonObject();
        record.addProperty("userId", user.getId());
        record.addProperty("issuedAt", System.currentTimeMillis());
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path temp = Files.createTempFile(parent, "local-user-session", ".tmp");
            try {
                Files.writeString(temp, record.toString(), StandardCharsets.UTF_8);
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException io) {
            LOG.warning("[LocalUser] failed to persist the login session; it stays valid for this run", io);
        }
    }
}
