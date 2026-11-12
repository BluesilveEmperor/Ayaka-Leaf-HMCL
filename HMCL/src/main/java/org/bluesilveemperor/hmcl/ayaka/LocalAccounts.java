// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayaka;

import org.bluesilveemperor.hmcl.Metadata;
import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccountService;
import org.bluesilveemperor.hmcl.ayakaleaf.crypto.SecretBox;
import org.bluesilveemperor.hmcl.ayakaleaf.localuser.LocalUser;
import org.bluesilveemperor.hmcl.ayakaleaf.localuser.LocalUserService;
import org.bluesilveemperor.hmcl.ayakaleaf.localuser.LocalUserSession;
import org.bluesilveemperor.hmcl.ayakaleaf.localuser.LocalUserStore;
import org.bluesilveemperor.hmcl.setting.SettingsManager;
import org.bluesilveemperor.hmcl.ui.ayaka.WorkbenchWindow;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The launcher-side bootstrap and accessor for the local account system
/// (US5): the [LocalUserStore]/[LocalUserService]/[LocalUserSession]
/// trio plus the [OverleafAccountService] seams, wired once while the
/// settings load.
///
/// The bootstrap is fail-open by design: any initialization failure is
/// logged and leaves the account system unavailable — the login gate is
/// then skipped and the launcher stays usable instead of locking the
/// user out (plan: "用户服务异常时放行避免锁死").
@NotNullByDefault
public final class LocalAccounts {

    /// The local user store, `null` until [init] succeeds.
    private static volatile @Nullable LocalUserStore userStore;

    /// The local user service, `null` until [init] succeeds.
    private static volatile @Nullable LocalUserService userService;

    /// The local login session, `null` until [init] succeeds.
    private static volatile @Nullable LocalUserSession userSession;

    /// The installation directory id (8 hex chars), `""` until [init].
    private static volatile String directoryId = "";

    /// Prevents instantiation.
    private LocalAccounts() {
    }

    /// Bootstraps the local account system once, binding all seams:
    /// the encrypted credential store, the user database, the session
    /// file, the admin-name bridge and the workbench cookie provider.
    ///
    /// Failures are logged and leave the system uninitialized; callers
    /// observe that through [isInitialized].
    public static synchronized void init() {
        if (userService != null) {
            return;
        }
        try {
            String id = computeDirectoryId();
            SecretBox secretBox = SecretBox.loadOrCreate(SettingsManager.ayakaleafSecretKeyLocation());
            LocalUserStore store = new LocalUserStore(SettingsManager.localUsersLocation());
            LocalUserService service = new LocalUserService(store);
            LocalUserSession session = new LocalUserSession(service, SettingsManager.localUserSessionLocation());

            OverleafAccountService.initialize(secretBox,
                    SettingsManager.ayakaleafAccountsLocation(),
                    id,
                    new AdminNameBridge(),
                    org.bluesilveemperor.hmcl.util.i18n.I18n::i18n);

            // The workbench consumes the cached session cookie of the
            // logged-in local user; the supplier performs no HTTP calls,
            // a stale cookie is refreshed by an explicit account login.
            WorkbenchWindow.setSessionCookieProvider(() -> {
                LocalUser user = currentUser();
                return user == null ? null
                        : OverleafAccountService.currentSessionCookie(user.getUserName());
            });

            userStore = store;
            userService = service;
            userSession = session;
            directoryId = id;
            LOG.info("[AyakaLeaf] local account system initialized (directoryId=" + id + ")");
        } catch (Throwable failure) {
            LOG.warning("[AyakaLeaf] local account system unavailable; the login gate will be skipped", failure);
        }
    }

    /// Returns whether the account system was initialized successfully.
    public static boolean isInitialized() {
        return userService != null;
    }

    /// Returns the local user service.
    ///
    /// @throws IllegalStateException when the system is not initialized
    public static LocalUserService userService() {
        LocalUserService service = userService;
        if (service == null) {
            throw new IllegalStateException("Local account system is not initialized");
        }
        return service;
    }

    /// Returns the local login session.
    ///
    /// @throws IllegalStateException when the system is not initialized
    public static LocalUserSession session() {
        LocalUserSession current = userSession;
        if (current == null) {
            throw new IllegalStateException("Local account system is not initialized");
        }
        return current;
    }

    /// Returns the installation directory id: the first 8 hex characters
    /// of the SHA-256 digest over the lowercased workspace home path,
    /// making server account emails unique per installation directory.
    public static String directoryId() {
        return directoryId;
    }

    /// Returns the currently logged-in local user, or `null` when the
    /// system is uninitialized or nobody has logged in yet.
    public static @Nullable LocalUser currentUser() {
        LocalUserSession current = userSession;
        return current == null ? null : current.current();
    }

    /// Computes the installation directory id from the workspace home.
    private static String computeDirectoryId() {
        String path = Metadata.HMCL_LOCAL_HOME.toAbsolutePath().toString().toLowerCase(Locale.ROOT);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(path.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 8);
        } catch (NoSuchAlgorithmException impossible) {
            // Every JDK ships SHA-256; keep a stable fallback anyway.
            return String.format(Locale.ROOT, "%08x", path.hashCode() & 0xFFFFFFFFL);
        }
    }

    /// Bridges the `adminLocalUserName` settings property into the core
    /// admin-name seam.
    private static final class AdminNameBridge implements OverleafAccountService.AdminNameAccess {

        @Override
        public String get() {
            return SettingsManager.ayakaleafSettings().adminLocalUserNameProperty().get();
        }

        @Override
        public void set(String name) {
            SettingsManager.ayakaleafSettings().adminLocalUserNameProperty().set(name);
        }
    }
}
