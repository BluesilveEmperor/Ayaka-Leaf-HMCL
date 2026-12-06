// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayaka;

import org.bluesilveemperor.hmcl.ayakaleaf.crypto.SecretBox;
import org.bluesilveemperor.hmcl.ayakaleaf.mcp.McpAuth;
import org.bluesilveemperor.hmcl.ayakaleaf.mcp.McpServer;
import org.bluesilveemperor.hmcl.setting.AyakaleafSettings;
import org.bluesilveemperor.hmcl.setting.SettingsManager;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The process-wide lifecycle host of the local MCP service (US6 /
/// FR-024).
///
/// The host owns the single [McpServer] instance and its Bearer token:
/// the token loads lazily from the SecretBox-encrypted envelope on the
/// first start and survives restarts, so re-enabling the service or
/// changing the port keeps every already-configured agent working.
/// [applyConfig] reconciles the running server with the current
/// settings (enabled flag + port) and is safe to call repeatedly; a
/// start failure is recorded in [lastError] and never propagates, so a
/// busy port cannot take the launcher down.
@NotNullByDefault
public final class McpHost {

    /// Prevents instantiation.
    private McpHost() {
    }

    /// The codec used to persist the Bearer token; bound by [initialize].
    private static @Nullable SecretBox secretBox;

    /// The encrypted token envelope location; bound by [initialize].
    private static @Nullable Path tokenFile;

    /// The running MCP server; `null` while the service is stopped.
    private static @Nullable McpServer server;

    /// The clear-text Bearer token; `null` until the service first starts.
    private static @Nullable String token;

    /// The recorded start failure of the most recent [applyConfig]; `null` when healthy.
    private static @Nullable String lastError;

    /// Binds the token store and starts the service when the settings
    /// enable it.
    ///
    /// @param box the codec bound to `.hmcl/private/ayakaleaf.key`
    /// @param file the encrypted token envelope, `private/ayakaleaf-mcp-token`
    public static void initialize(SecretBox box, Path file) {
        synchronized (McpHost.class) {
            secretBox = Objects.requireNonNull(box);
            tokenFile = Objects.requireNonNull(file);
        }
        applyConfig();
    }

    /// Reconciles the running server with the current settings: stops a
    /// running server, then starts a fresh one on the configured port
    /// when the service is enabled, keeping the persisted token.
    public static void applyConfig() {
        synchronized (McpHost.class) {
            stopLocked();
            AyakaleafSettings settings = SettingsManager.ayakaleafSettings();
            if (!settings.isMcpEnabled()) {
                return;
            }
            SecretBox box = secretBox;
            Path file = tokenFile;
            if (box == null || file == null) {
                return;
            }
            try {
                if (token == null) {
                    token = McpAuth.loadOrCreateToken(box, file);
                }
                McpServer started = new McpServer(settings.getMcpPort(), token);
                started.start();
                server = started;
                lastError = null;
                LOG.info("[AyakaLeaf] MCP service listening on " + McpServer.endpointUrl(settings.getMcpPort()));
            } catch (IOException | RuntimeException e) {
                lastError = Objects.requireNonNullElse(e.getMessage(), e.toString());
                server = null;
                LOG.warning("[AyakaLeaf] failed to start the MCP service", e);
            }
        }
    }

    /// Stops the running server, if any; the token stays persisted so
    /// the next start reuses it.
    public static void stop() {
        synchronized (McpHost.class) {
            stopLocked();
        }
    }

    /// Stops the running server without holding the class lock; the
    /// caller must already own the lock.
    private static void stopLocked() {
        McpServer current = server;
        server = null;
        if (current != null) {
            try {
                current.stop();
            } catch (RuntimeException e) {
                LOG.warning("[AyakaLeaf] failed to stop the MCP service", e);
            }
        }
    }

    /// Returns whether the MCP server is currently listening.
    public static boolean isRunning() {
        synchronized (McpHost.class) {
            return server != null;
        }
    }

    /// Returns the clear-text Bearer token, or `null` while the service
    /// has never been enabled.
    public static @Nullable String token() {
        synchronized (McpHost.class) {
            return token;
        }
    }

    /// Returns the recorded start failure of the most recent
    /// [applyConfig], or `null` when the last attempt succeeded.
    public static @Nullable String lastError() {
        synchronized (McpHost.class) {
            return lastError;
        }
    }

    /// Regenerates and persists the Bearer token, then restarts the
    /// service when it is enabled: agents configured with the previous
    /// token stop working until their client configuration is copied
    /// again.
    public static void resetToken() {
        synchronized (McpHost.class) {
            SecretBox box = secretBox;
            Path file = tokenFile;
            if (box == null || file == null) {
                return;
            }
            try {
                token = McpAuth.generateToken();
                McpAuth.saveToken(box, file, token);
            } catch (IOException e) {
                LOG.warning("[AyakaLeaf] failed to persist the regenerated MCP token", e);
                return;
            }
        }
        applyConfig();
    }
}
