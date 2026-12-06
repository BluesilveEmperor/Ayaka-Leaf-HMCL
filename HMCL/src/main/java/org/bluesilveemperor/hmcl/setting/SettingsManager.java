// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.setting;

import com.google.gson.JsonObject;
import org.bluesilveemperor.hmcl.Metadata;
import org.bluesilveemperor.hmcl.ayaka.LocalAccounts;
import org.bluesilveemperor.hmcl.ayaka.McpHost;
import org.bluesilveemperor.hmcl.ayakaleaf.backup.BackupService;
import org.bluesilveemperor.hmcl.ayakaleaf.collab.CollabCredentials;
import org.bluesilveemperor.hmcl.ayakaleaf.collab.CollabPairingService;
import org.bluesilveemperor.hmcl.ayakaleaf.collab.EasyTierManager;
import org.bluesilveemperor.hmcl.ayakaleaf.crypto.SecretBox;
import org.bluesilveemperor.hmcl.ayakaleaf.envcheck.EnvironmentCheckService;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafService;
import org.bluesilveemperor.hmcl.ayakaleaf.sync.FolderSyncService;
import org.bluesilveemperor.hmcl.util.FileSaver;
import org.bluesilveemperor.hmcl.util.gson.JsonSchema;
import org.bluesilveemperor.hmcl.util.gson.JsonUtils;
import org.bluesilveemperor.hmcl.util.i18n.I18n;
import org.bluesilveemperor.hmcl.util.platform.OperatingSystem;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.UnknownNullability;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// Owns the process-wide configuration and detached workspace settings instances.
@NotNullByDefault
public final class SettingsManager {

    /// Prevents instantiation.
    private SettingsManager() {
    }

    /// Saves deferred launcher state changes and shutdown file saver.
    public static void shutdown() {
        McpHost.stop();
        savePendingChanges();
        FileSaver.shutdown();
    }

    /// Saves deferred launcher state changes.
    public static void savePendingChanges() {
        if (launcherState != null && launcherState.isSavable() && launcherState.isSavePending()) {
            launcherState.setSavePending(false);
            STATE_FILE.save(launcherState);
        }
    }

    /// The local directory storing per-workspace configuration files.
    private static final Path LOCAL_CONFIG_FILES_DIRECTORY = Metadata.HMCL_LOCAL_HOME.resolve("config");

    /// The local directory storing per-workspace state files.
    private static final Path LOCAL_STATE_DIRECTORY = Metadata.HMCL_LOCAL_HOME.resolve("state");

    /// The local directory storing per-workspace private data files.
    private static final Path LOCAL_PRIVATE_DIRECTORY = Metadata.HMCL_LOCAL_HOME.resolve("private");

    /// The user directory storing shared configuration files.
    private static final Path USER_CONFIG_FILES_DIRECTORY = Metadata.HMCL_USER_HOME.resolve("config");

    /// The user directory storing shared state files.
    private static final Path USER_STATE_DIRECTORY = Metadata.HMCL_USER_HOME.resolve("state");

    /// The user directory storing shared private data files.
    private static final Path USER_PRIVATE_DIRECTORY = Metadata.HMCL_USER_HOME.resolve("private");

    /// The user settings path shared by all workspaces.
    public static final Path USER_SETTINGS_LOCATION =
            USER_CONFIG_FILES_DIRECTORY.resolve("user-settings.json");

    /// The user state path shared by all workspaces.
    public static final Path USER_STATE_LOCATION =
            USER_STATE_DIRECTORY.resolve("user-state.json");

    /// The current per-workspace launcher settings path.
    private static final Path SETTINGS_LOCATION =
            LOCAL_CONFIG_FILES_DIRECTORY.resolve("launcher-settings.json");

    /// The current per-workspace launcher state path.
    private static final Path STATE_LOCATION =
            LOCAL_STATE_DIRECTORY.resolve("launcher-state.json");

    /// The current per-workspace AyakaLeaf settings path.
    private static final Path AYAKALEAF_SETTINGS_LOCATION =
            LOCAL_CONFIG_FILES_DIRECTORY.resolve("ayakaleaf-settings.json");

    /// The per-workspace AyakaLeaf secret key path (raw AES-256 key for the SecretBox).
    private static final Path AYAKALEAF_SECRET_KEY_LOCATION =
            LOCAL_PRIVATE_DIRECTORY.resolve("ayakaleaf.key");

    /// The per-workspace AyakaLeaf encrypted secrets path.
    private static final Path AYAKALEAF_PRIVATE_LOCATION =
            LOCAL_PRIVATE_DIRECTORY.resolve("ayakaleaf-private.json");

    /// The per-workspace MCP Bearer token path, SecretBox-encrypted (US6):
    /// the `Authorization: Bearer` credential of the local MCP service.
    private static final Path MCP_TOKEN_LOCATION =
            LOCAL_PRIVATE_DIRECTORY.resolve("ayakaleaf-mcp-token");

    /// The per-workspace local-user records path (`local-users.json`): the
    /// public part of the local account database (profile and password
    /// hashes, plan decision D2).
    private static final Path LOCAL_USERS_LOCATION =
            LOCAL_CONFIG_FILES_DIRECTORY.resolve("local-users.json");

    /// The per-workspace local-user login session path: the plain-text
    /// session marker holding the current user identifier only.
    private static final Path LOCAL_USER_SESSION_LOCATION =
            LOCAL_CONFIG_FILES_DIRECTORY.resolve("local-user-session.json");

    /// The per-workspace Overleaf server credentials path, SecretBox-encrypted
    /// (key = local user name, value = email/password/session cookie).
    private static final Path AYAKALEAF_ACCOUNTS_LOCATION =
            LOCAL_PRIVATE_DIRECTORY.resolve("ayakaleaf-accounts.json");

    /// The per-workspace collaboration guest-id path (US7): the plain-text
    /// 4-hex instance id distinguishing guests sharing a display name.
    private static final Path COLLAB_GUEST_ID_LOCATION =
            LOCAL_PRIVATE_DIRECTORY.resolve("collab-guest-id.txt");

    /// The per-workspace collaboration credential directory (US7): one
    /// SecretBox-encrypted credential file per invite code, so rejoining
    /// with the same code reuses the stored account (FR-032).
    private static final Path COLLAB_CREDENTIALS_DIRECTORY =
            LOCAL_PRIVATE_DIRECTORY.resolve("collab-accounts");

    /// The per-workspace backup directory holding the volume archives and
    /// full backup zips (US8).
    private static final Path BACKUP_DIRECTORY = Metadata.HMCL_LOCAL_HOME.resolve("backups");

    /// The detached launcher state file helper.
    private static final JsonSettingFile<LauncherState> STATE_FILE = new JsonSettingFile<>(
            STATE_LOCATION,
            "launcher state",
            LauncherState.class,
            LauncherState.CURRENT_SCHEMA,
            LauncherState::new);

    /// The detached AyakaLeaf settings file helper.
    private static final JsonSettingFile<AyakaleafSettings> AYAKALEAF_SETTINGS_FILE = new JsonSettingFile<>(
            AYAKALEAF_SETTINGS_LOCATION,
            "AyakaLeaf settings",
            AyakaleafSettings.class,
            AyakaleafSettings.CURRENT_SCHEMA,
            AyakaleafSettings::new);

    /// The user settings file helper.
    private static final JsonSettingFile<UserSettings> USER_SETTINGS_FILE = new JsonSettingFile<>(
            USER_SETTINGS_LOCATION,
            "user settings",
            UserSettings.class,
            UserSettings.CURRENT_SCHEMA,
            UserSettings::new);

    /// The user state file helper.
    private static final JsonSettingFile<UserState> USER_STATE_FILE = new JsonSettingFile<>(
            USER_STATE_LOCATION,
            "user state",
            UserState.class,
            UserState.CURRENT_SCHEMA,
            UserState::new);

    /// The loaded per-workspace launcher settings.
    private static @UnknownNullability LauncherSettings launcherSettings;

    /// The loaded user settings instance.
    private static @UnknownNullability UserSettings userSettingsInstance;

    /// The loaded user state instance.
    private static @UnknownNullability UserState userStateInstance;

    /// The loaded per-workspace AyakaLeaf settings.
    private static @UnknownNullability AyakaleafSettings ayakaleafSettings;

    /// The loaded detached launcher state store.
    private static @UnknownNullability LauncherState launcherState;

    /// Whether this run appears to be using a new workspace.
    private static boolean newlyCreated;

    /// Whether root is reading a per-workspace config owned by another user.
    private static boolean ownerChanged = false;

    /// Access status for `config/launcher-settings.json`.
    private static SettingFileAccess launcherSettingsAccess = SettingFileAccess.READ_WRITE;

    /// Access status for `state/launcher-state.json`.
    private static SettingFileAccess launcherStateAccess = SettingFileAccess.READ_WRITE;

    /// Access status for `config/user-settings.json`.
    private static SettingFileAccess userSettingsAccess = SettingFileAccess.READ_WRITE;

    /// Access status for `state/user-state.json`.
    private static SettingFileAccess userStateAccess = SettingFileAccess.READ_WRITE;

    /// Access status for `config/ayakaleaf-settings.json`.
    private static SettingFileAccess ayakaleafSettingsAccess = SettingFileAccess.READ_WRITE;

    /// Returns the loaded per-workspace launcher settings.
    public static LauncherSettings settings() {
        if (launcherSettings == null) {
            throw new IllegalStateException("Configuration hasn't been loaded");
        }
        return launcherSettings;
    }

    /// Returns the loaded user settings.
    public static UserSettings userSettings() {
        if (userSettingsInstance == null) {
            throw new IllegalStateException("Configuration hasn't been loaded");
        }
        return userSettingsInstance;
    }

    /// Returns the loaded user state.
    public static UserState userState() {
        if (userStateInstance == null) {
            throw new IllegalStateException("User state hasn't been loaded");
        }
        return userStateInstance;
    }

    /// Returns the loaded per-workspace launcher state.
    public static LauncherState state() {
        if (launcherState == null) {
            throw new IllegalStateException("Launcher state hasn't been loaded");
        }
        return launcherState;
    }

    /// Returns the loaded per-workspace AyakaLeaf settings.
    public static AyakaleafSettings ayakaleafSettings() {
        if (ayakaleafSettings == null) {
            throw new IllegalStateException("AyakaLeaf settings haven't been loaded");
        }
        return ayakaleafSettings;
    }

    /// Returns the current per-workspace AyakaLeaf settings path.
    public static Path ayakaleafSettingsLocation() {
        return AYAKALEAF_SETTINGS_LOCATION;
    }

    /// Returns the per-workspace AyakaLeaf encrypted secrets path.
    public static Path ayakaleafPrivateLocation() {
        return AYAKALEAF_PRIVATE_LOCATION;
    }

    /// Returns the per-workspace AyakaLeaf secret key path.
    public static Path ayakaleafSecretKeyLocation() {
        return AYAKALEAF_SECRET_KEY_LOCATION;
    }

    /// Returns the per-workspace local-user records path.
    public static Path localUsersLocation() {
        return LOCAL_USERS_LOCATION;
    }

    /// Returns the per-workspace local-user login session path.
    public static Path localUserSessionLocation() {
        return LOCAL_USER_SESSION_LOCATION;
    }

    /// Returns the per-workspace user-namespace root (`config/users/`):
    /// each local user owns one `config/users/<userName>/` data
    /// subdirectory (plan decision R10) holding their Overleaf
    /// credential index, sync bindings, MCP defaults and template
    /// history.
    public static Path usersNamespaceRoot() {
        return LOCAL_CONFIG_FILES_DIRECTORY.resolve("users");
    }

    /// Returns the per-workspace Overleaf server credentials path.
    public static Path ayakaleafAccountsLocation() {
        return AYAKALEAF_ACCOUNTS_LOCATION;
    }

    /// Returns the current per-workspace config directory path.
    public static Path localConfigDirectory() {
        return Metadata.HMCL_LOCAL_HOME;
    }

    /// Returns the current per-workspace settings path.
    public static Path settingsLocation() {
        return SETTINGS_LOCATION;
    }

    /// Returns the current per-workspace launcher state path.
    public static Path stateLocation() {
        return STATE_LOCATION;
    }

    /// Returns whether this run created a new per-workspace config.
    public static boolean isNewlyCreated() {
        return newlyCreated;
    }

    /// Returns whether root is reading a config owned by another user.
    public static boolean isOwnerChanged() {
        return ownerChanged;
    }

    /// Returns whether the core launcher settings cannot be safely overwritten.
    public static boolean hasReadOnlyCoreSettings() {
        return launcherSettingsAccess.blocksEditing() || launcherStateAccess.blocksEditing();
    }

    /// Returns whether the user settings store cannot be safely overwritten.
    public static boolean isUserSettingsReadOnly() {
        return userSettingsAccess.blocksEditing();
    }

    /// Loads configs, installs save listeners, and applies process-wide settings.
    public static void init() throws IOException {
        if (launcherSettings != null) {
            throw new IllegalStateException("Configuration is already loaded");
        }

        checkLocalConfigOwner();
        newlyCreated = isNewWorkspace();

        LoadedLauncherSettings loadedLauncherSettings = loadLauncherSettings();
        launcherSettings = loadedLauncherSettings.settings();
        launcherSettingsAccess = loadedLauncherSettings.access();

        userSettingsAccess = loadUserSettings();
        userStateAccess = loadUserState();

        Locale.setDefault(settings().languageProperty().get().getLocale());
        I18n.setLocale(launcherSettings.languageProperty().get());
        LOG.setLogRetention(userSettings().logRetentionProperty().get());

        launcherStateAccess = loadLauncherState();

        ayakaleafSettingsAccess = loadAyakaleafSettings();

        // Bootstrap the local account system (US5) after the AyakaLeaf
        // settings are bound; its own failures degrade to an unavailable
        // account system instead of aborting startup.
        LocalAccounts.init();

        // Start the local-folder sync service (US4): it loads the
        // logged-in user's saved bindings and follows every later user
        // switch through the namespace manager; without bindings (or
        // logged out) it stays idle.
        FolderSyncService.start();

        // Start the local MCP service for AI agents (US6) when enabled
        // in the AyakaLeaf settings; a token-store failure only leaves
        // the MCP service unavailable instead of aborting startup.
        try {
            McpHost.initialize(SecretBox.loadOrCreate(AYAKALEAF_SECRET_KEY_LOCATION), MCP_TOKEN_LOCATION);
        } catch (IOException | IllegalStateException e) {
            LOG.warning("Failed to start the AyakaLeaf MCP service", e);
        }

        if (Files.exists(Metadata.HMCL_LOCAL_HOME)) {
            checkWritable(Metadata.HMCL_LOCAL_HOME);
        }

        if (launcherSettings.isSavable()) {
            launcherSettings.addListener(source -> {
                if (launcherSettings.isBackupOnNextSave()) {
                    launcherSettings.setBackupOnNextSave(false);
                    SettingFileUtils.backupInvalidConfig(SETTINGS_LOCATION);
                }
                FileSaver.save(SETTINGS_LOCATION, launcherSettings.toJson());
            });
        }
    }

    /// Loads the per-workspace AyakaLeaf settings and binds the encrypted secret store.
    ///
    /// Secret-loading failures are logged and degrade to an unbound secret store rather
    /// than aborting startup, so the rest of the launcher remains usable.
    ///
    /// @return the AyakaLeaf settings file access status
    private static SettingFileAccess loadAyakaleafSettings() throws IOException {
        if (ayakaleafSettings != null) {
            throw new IllegalStateException("AyakaLeaf settings are already loaded");
        }

        JsonSettingFile.LoadResult<AyakaleafSettings> result = AYAKALEAF_SETTINGS_FILE.load(null);
        ayakaleafSettings = result.value();

        try {
            SecretBox secretBox = SecretBox.loadOrCreate(AYAKALEAF_SECRET_KEY_LOCATION);
            ayakaleafSettings.attachSecrets(secretBox, AYAKALEAF_PRIVATE_LOCATION);
        } catch (IOException | IllegalStateException e) {
            LOG.warning("Failed to load AyakaLeaf secrets from " + AYAKALEAF_PRIVATE_LOCATION, e);
        }

        if (ayakaleafSettings.isSavable()) {
            AYAKALEAF_SETTINGS_FILE.installAutoSave(ayakaleafSettings);
        }

        // Bind the live settings store and the I18n formatter to the core
        // service seam so deployment and later service operations observe
        // property changes immediately and emit localized text.
        AyakaleafService.initialize(ayakaleafSettings, I18n::i18n);

        // Bind the generated symbol panel patch script (US12) read from the
        // launcher resource; an unreadable script only leaves the panel native.
        AyakaleafService.bindSymbolPatchScript(readSymbolPatchScript());

        // Bind the backup service to the workspace file locations (US8) so
        // volume and full backups package every per-workspace store.
        BackupService.initialize(new BackupLocationsBinding(), I18n::i18n);

        // Bind the EasyTier collaboration manager (US13) to its component
        // installation directory and the localized-text seam.
        EasyTierManager.initialize(Metadata.HMCL_LOCAL_HOME.resolve("collab").resolve("easytier"), I18n::i18n);

        // Bind the collaboration guest-account store and pairing service
        // (US7) to the encrypted secret box and the collab storage
        // locations; a secret-loading failure only disables the guest
        // pairing, not the launcher.
        try {
            CollabCredentials.initialize(SecretBox.loadOrCreate(AYAKALEAF_SECRET_KEY_LOCATION),
                    COLLAB_GUEST_ID_LOCATION, COLLAB_CREDENTIALS_DIRECTORY, I18n::i18n);
        } catch (IOException | IllegalStateException e) {
            LOG.warning("Failed to load the AyakaLeaf collab secret key from "
                    + AYAKALEAF_SECRET_KEY_LOCATION, e);
        }
        CollabPairingService.initialize(I18n::i18n);

        // Wire the environment self-check service (US10) to the persisted
        // passed marker: after a previous all-green check, first launches
        // and deployments fast-pass without re-probing the engines (FR-040).
        EnvironmentCheckService.initialize(LOCAL_STATE_DIRECTORY.resolve("env-check-passed.json"));

        return result.access();
    }

    /// Reads the generated symbol panel patch script from the launcher
    /// resources; returns an empty string — leaving the symbol panel in its
    /// native state — when the resource is missing or unreadable.
    private static String readSymbolPatchScript() {
        try (InputStream input = SettingsManager.class.getResourceAsStream("/assets/ayaka/symbol-patch.js")) {
            if (input == null) {
                LOG.warning("Symbol panel patch script resource not found; the symbol panel stays native");
                return "";
            }
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOG.warning("Failed to read the symbol panel patch script", e);
            return "";
        }
    }

    /// Loads the current per-workspace launcher settings, creating fresh defaults when absent or unreadable.
    private static LoadedLauncherSettings loadLauncherSettings() throws IOException {
        if (!Files.exists(SETTINGS_LOCATION)) {
            return new LoadedLauncherSettings(new LauncherSettings(), SettingFileAccess.READ_WRITE);
        }

        JsonObject jsonObject;
        try {
            jsonObject = JsonUtils.fromJsonFile(SETTINGS_LOCATION, JsonObject.class);
        } catch (Exception e) {
            LOG.warning("Failed to read launcher settings file: " + SETTINGS_LOCATION, e);

            LauncherSettings settings = new LauncherSettings();
            settings.setBackupOnNextSave(true);
            return new LoadedLauncherSettings(settings, SettingFileAccess.READ_WRITE);
        }

        if (jsonObject == null) {
            LOG.warning("Launcher settings file is empty: " + SETTINGS_LOCATION);

            return new LoadedLauncherSettings(new LauncherSettings(), SettingFileAccess.READ_WRITE);
        }

        JsonSchema.CompatibilityResult schemaResult =
                JsonSchema.check(jsonObject, LauncherSettings.CURRENT_SCHEMA);
        switch (schemaResult.status()) {
            case MISSING -> LOG.warning("Missing schema in launcher settings file: " + SETTINGS_LOCATION);
            case INVALID -> LOG.warning("Invalid schema in launcher settings file: "
                    + SETTINGS_LOCATION + ", Actual: " + schemaResult.invalidValue());
            case UNPARSEABLE -> LOG.warning("Unparseable schema in launcher settings file: "
                    + SETTINGS_LOCATION + ", Actual: " + schemaResult.actual());
            case UNEXPECTED_ID -> LOG.warning("Unexpected launcher settings file schema. Expected: "
                    + LauncherSettings.CURRENT_SCHEMA + ", Actual: " + schemaResult.actual());
            case UNSUPPORTED_MAJOR, READ_ONLY_PRESERVE_SCHEMA -> LOG.warning("Unsupported launcher settings file schema. Expected: "
                    + LauncherSettings.CURRENT_SCHEMA + ", Actual: " + schemaResult.actual());
            case READ_WRITE, READ_WRITE_PRESERVE_SCHEMA -> {
            }
        }
        if (!schemaResult.readable()) {
            LauncherSettings settings = new LauncherSettings();
            settings.setSavable(false);
            return new LoadedLauncherSettings(settings, SettingFileAccess.UNREADABLE);
        }

        try {
            LauncherSettings settings = LauncherSettings.fromJson(jsonObject);
            if (settings == null) {
                settings = new LauncherSettings();
                settings.setSavable(false);
                return new LoadedLauncherSettings(settings, SettingFileAccess.UNREADABLE);
            }

            if (!schemaResult.preserveSchema() && !LauncherSettings.CURRENT_SCHEMA.equals(settings.schemaProperty().get())) {
                settings.schemaProperty().set(LauncherSettings.CURRENT_SCHEMA);
            }

            settings.setSavable(schemaResult.allowSave());
            return new LoadedLauncherSettings(settings, schemaResult.allowSave()
                    ? SettingFileAccess.READ_WRITE
                    : SettingFileAccess.READ_ONLY);
        } catch (Exception e) {
            LOG.warning("Failed to parse launcher settings file: " + SETTINGS_LOCATION, e);
            LauncherSettings settings = new LauncherSettings();
            settings.setBackupOnNextSave(true);
            return new LoadedLauncherSettings(settings, SettingFileAccess.READ_WRITE);
        }
    }

    /// Returns whether the current workspace already has any local configuration footprint.
    private static boolean isNewWorkspace() {
        return !(Files.exists(SETTINGS_LOCATION)
                || Files.exists(STATE_LOCATION)
                || Files.exists(AYAKALEAF_SETTINGS_LOCATION));
    }

    /// Loads launcher state and installs the save listener.
    ///
    /// @return the launcher state file access status
    private static SettingFileAccess loadLauncherState() throws IOException {
        if (launcherState != null) {
            throw new IllegalStateException("Launcher state is already loaded");
        }

        boolean newlyCreated = !Files.exists(STATE_LOCATION);
        JsonSettingFile.LoadResult<LauncherState> result =
                STATE_FILE.load(null);
        launcherState = result.value();
        if (launcherState.isSavable()) {
            STATE_FILE.installAutoSave(launcherState);
        }

        if (newlyCreated && launcherState.isSavable()) {
            STATE_FILE.saveSync(launcherState);
        }

        return result.access();
    }

    /// Checks whether root is reading per-workspace config data owned by another user.
    private static void checkLocalConfigOwner() {
        checkOwner(Metadata.HMCL_LOCAL_HOME);
        checkOwner(SETTINGS_LOCATION);
        checkOwner(STATE_LOCATION);
        checkOwner(AYAKALEAF_SETTINGS_LOCATION);
    }

    /// Checks whether root is reading a config path owned by another user.
    private static void checkOwner(Path location) {
        if (!Files.exists(location)) {
            return;
        }

        try {
            if (OperatingSystem.CURRENT_OS != OperatingSystem.WINDOWS
                    && "root".equals(System.getProperty("user.name"))
                    && !"root".equals(Files.getOwner(location).getName())) {
                ownerChanged = true;
            }
        } catch (IOException e) {
            LOG.warning("Failed to get owner");
        }
    }

    /// Checks that the given config path is writable.
    private static void checkWritable(Path location) throws IOException {
        if (!Files.isWritable(location)) {
            if (OperatingSystem.CURRENT_OS == OperatingSystem.WINDOWS
                    && location.getFileSystem() == FileSystems.getDefault()
                    && location.toFile().canWrite()) {
                LOG.warning("Launcher config path " + location
                        + " is not writable, but it seems to be a Samba share or OpenJDK bug");
                // There are some serious problems with the implementation of Samba or OpenJDK
                throw new IOException("Launcher config path " + location + " is not writable (Samba share?)");
            } else {
                // the config cannot be saved
                // throw up the error now to prevent further data loss
                throw new IOException("Launcher config path " + location + " is not writable");
            }
        }
    }

    /// Loads user settings and installs the save listener.
    ///
    /// @return the user settings file access status
    private static SettingFileAccess loadUserSettings() throws IOException {
        if (userSettingsInstance != null) {
            throw new IllegalStateException("User settings are already loaded");
        }

        JsonSettingFile.LoadResult<UserSettings> result = USER_SETTINGS_FILE.load(null);
        userSettingsInstance = result.value();
        if (userSettingsInstance.isSavable()) {
            USER_SETTINGS_FILE.installAutoSave(userSettingsInstance);
        }

        if (!Files.exists(USER_SETTINGS_LOCATION) && userSettingsInstance.isSavable()) {
            USER_SETTINGS_FILE.saveSync(userSettingsInstance);
        }

        return result.access();
    }

    /// Loads user state and installs the save listener.
    ///
    /// @return the user state file access status
    private static SettingFileAccess loadUserState() throws IOException {
        if (userStateInstance != null) {
            throw new IllegalStateException("User state is already loaded");
        }

        JsonSettingFile.LoadResult<UserState> result = USER_STATE_FILE.load(null);
        userStateInstance = result.value();
        if (userStateInstance.isSavable()) {
            USER_STATE_FILE.installAutoSave(userStateInstance);
        }

        if (!Files.exists(USER_STATE_LOCATION) && userStateInstance.isSavable()) {
            USER_STATE_FILE.saveSync(userStateInstance);
        }

        return result.access();
    }

    /// Result of loading per-workspace launcher settings.
    ///
    /// @param settings the loaded launcher settings
    /// @param access the launcher settings file access status
    private record LoadedLauncherSettings(
            LauncherSettings settings,
            SettingFileAccess access) {
    }

    /// Bridges the per-workspace file locations into the backup service
    /// seam (US8): every archive, settings, user and credential file a full
    /// backup packages, plus the active volume list observed live from the
    /// service configuration.
    private static final class BackupLocationsBinding implements BackupService.Locations {

        @Override
        public Path backupDirectory() {
            return BACKUP_DIRECTORY;
        }

        @Override
        public List<String> activeDataVolumes() {
            return AyakaleafService.activeDataVolumes();
        }

        @Override
        public Path settingsFile() {
            return AYAKALEAF_SETTINGS_LOCATION;
        }

        @Override
        public Path localUsersFile() {
            return LOCAL_USERS_LOCATION;
        }

        @Override
        public Path secretKeyFile() {
            return AYAKALEAF_SECRET_KEY_LOCATION;
        }

        @Override
        public Path secretsFile() {
            return AYAKALEAF_PRIVATE_LOCATION;
        }

        @Override
        public Path accountsFile() {
            return AYAKALEAF_ACCOUNTS_LOCATION;
        }
    }

}
