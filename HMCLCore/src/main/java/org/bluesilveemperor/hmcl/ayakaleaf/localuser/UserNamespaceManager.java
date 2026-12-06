// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.localuser;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// Tracks the per-user data namespace of the currently logged-in local
/// user (plan decision R10): the namespace follows every authenticated
/// user transition observed on [LocalUserSession], and consumers may
/// register [Listener]s to reload their user-level state on switch.
///
/// The manager is initialized exactly once per process, fail-open by
/// design: before [initialize] — or when the account system is
/// unavailable — [current] returns `null` and consumers fall back to
/// their shared legacy locations instead of failing.
@NotNullByDefault
public final class UserNamespaceManager {

    /// Notified after the active namespace changed with the logged-in
    /// user; a listener failure is logged and never propagates.
    @FunctionalInterface
    public interface Listener {

        /// Handles the namespace transition.
        ///
        /// @param previous the namespace active before the switch, `null` when logged out
        /// @param current the namespace active after the switch, `null` when logged out
        void onNamespaceChanged(@Nullable UserNamespace previous, @Nullable UserNamespace current);
    }

    /// The registered namespace-change listeners.
    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<>();

    /// The users root directory, `null` until [initialize] succeeds.
    private static volatile @Nullable Path usersRoot;

    /// The namespace of the currently logged-in user, `null` while
    /// logged out or uninitialized; updated on every user transition.
    private static volatile @Nullable UserNamespace currentNamespace;

    /// Prevents instantiation.
    private UserNamespaceManager() {
    }

    /// Initializes the manager with the users root directory and binds
    /// it to the session's user transitions; idempotent — later calls
    /// are no-ops.
    ///
    /// @param usersRootDirectory the users root directory (`config/users/`)
    /// @param session the local-user login session
    public static synchronized void initialize(Path usersRootDirectory, LocalUserSession session) {
        if (usersRoot != null) {
            return;
        }
        usersRoot = usersRootDirectory;
        LocalUser current = session.current();
        currentNamespace = current == null ? null : UserNamespace.forUser(usersRootDirectory, current.getUserName());
        session.addUserSwitchListener((previous, next) -> onUserSwitched(usersRootDirectory, next));
    }

    /// Returns whether the manager was initialized.
    public static boolean isInitialized() {
        return usersRoot != null;
    }

    /// Returns the namespace of the currently logged-in user, or `null`
    /// while logged out or before [initialize].
    public static @Nullable UserNamespace current() {
        return currentNamespace;
    }

    /// Returns the namespace for the given user name regardless of the
    /// current login state.
    ///
    /// @param userName a valid local user name
    /// @throws IllegalStateException when the manager is not initialized
    /// @throws IllegalArgumentException when the user name is invalid
    public static UserNamespace forUser(String userName) {
        Path root = usersRoot;
        if (root == null) {
            throw new IllegalStateException("User namespace manager is not initialized");
        }
        return UserNamespace.forUser(root, userName);
    }

    /// Registers a listener notified after every namespace change.
    public static void addListener(Listener listener) {
        LISTENERS.add(listener);
    }

    /// Removes a previously registered listener.
    public static void removeListener(Listener listener) {
        LISTENERS.remove(listener);
    }

    /// Swaps the active namespace on a user transition and notifies the
    /// listeners; a listener failure is logged and never propagates.
    private static void onUserSwitched(Path root, @Nullable LocalUser next) {
        UserNamespace previous = currentNamespace;
        UserNamespace nextNamespace = next == null ? null : UserNamespace.forUser(root, next.getUserName());
        currentNamespace = nextNamespace;
        for (Listener listener : LISTENERS) {
            try {
                listener.onNamespaceChanged(previous, nextNamespace);
            } catch (RuntimeException failure) {
                LOG.warning("[LocalUser] a user-namespace listener failed", failure);
            }
        }
    }
}
