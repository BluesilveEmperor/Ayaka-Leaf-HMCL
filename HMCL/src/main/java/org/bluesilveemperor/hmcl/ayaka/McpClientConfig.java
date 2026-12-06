// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayaka;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import org.bluesilveemperor.hmcl.ayakaleaf.mcp.McpServer;
import org.bluesilveemperor.hmcl.setting.SettingsManager;
import org.jetbrains.annotations.NotNullByDefault;

/// Generates the MCP client configuration texts copied by the settings
/// page (US6 / FR-024, mirroring the PCL `AgentClientConfig`).
///
/// Every text contains exactly one server `ayakaleaf` — the launcher's
/// own loopback MCP endpoint — authenticated with the generated Bearer
/// token; Overleaf's native MCP and personal access tokens are not
/// involved. The configuration embeds the token in clear text, so it is
/// only copied into the user's own client configuration and never
/// committed to version control.
@NotNullByDefault
public final class McpClientConfig {

    /// Prevents instantiation.
    private McpClientConfig() {
    }

    /// Returns the launcher's loopback MCP endpoint for the configured port.
    public static String launcherEndpoint() {
        return McpServer.endpointUrl(SettingsManager.ayakaleafSettings().getMcpPort());
    }

    /// Builds the Claude Code configuration: a single
    /// `claude mcp add` command.
    ///
    /// @param token the clear-text Bearer token
    public static String claudeCommand(String token) {
        return "claude mcp add --transport http ayakaleaf \\\n"
                + "  " + launcherEndpoint() + " \\\n"
                + "  --header \"Authorization: Bearer " + token + "\"";
    }

    /// Builds the DevEco Code configuration: the `mcp` node of
    /// `deveco.json`, mergeable into an existing configuration.
    ///
    /// @param token the clear-text Bearer token
    public static String devecoJson(String token) {
        JsonObject root = new JsonObject();
        root.add("mcp", mcpNode(remoteServer(token)));
        return pretty(root);
    }

    /// Builds the ZCode configuration: the runtime configuration of
    /// `~/.zcode/cli/config.json` with the MCP servers under
    /// `mcp.servers` and `features.mcp` enabled, mergeable into an
    /// existing configuration.
    ///
    /// @param token the clear-text Bearer token
    public static String zcodeJson(String token) {
        JsonObject server = new JsonObject();
        server.addProperty("type", "http");
        server.addProperty("url", launcherEndpoint());
        server.add("headers", authorizationHeaders(token));
        server.addProperty("enabled", true);
        server.addProperty("timeoutMs", 120000);

        JsonObject servers = new JsonObject();
        servers.add("ayakaleaf", server);

        JsonObject features = new JsonObject();
        features.addProperty("mcp", true);

        JsonObject mcp = new JsonObject();
        mcp.add("servers", servers);

        JsonObject root = new JsonObject();
        root.add("features", features);
        root.add("mcp", mcp);
        return pretty(root);
    }

    /// Builds the generic `mcpServers` configuration used by WorkBuddy,
    /// Cursor, Cline and compatible clients.
    ///
    /// @param token the clear-text Bearer token
    public static String genericJson(String token) {
        JsonObject server = new JsonObject();
        server.addProperty("url", launcherEndpoint());
        server.add("headers", authorizationHeaders(token));

        JsonObject servers = new JsonObject();
        servers.add("ayakaleaf", server);

        JsonObject root = new JsonObject();
        root.add("mcpServers", servers);
        return pretty(root);
    }

    /// Wraps a server node into DevEco's `mcp` container.
    private static JsonObject mcpNode(JsonObject server) {
        JsonObject mcp = new JsonObject();
        mcp.add("ayakaleaf", server);
        return mcp;
    }

    /// Builds DevEco's remote-server node.
    private static JsonObject remoteServer(String token) {
        JsonObject server = new JsonObject();
        server.addProperty("type", "remote");
        server.addProperty("url", launcherEndpoint());
        server.add("headers", authorizationHeaders(token));
        server.addProperty("timeout", 120000);
        return server;
    }

    /// Builds the `Authorization: Bearer` header object.
    private static JsonObject authorizationHeaders(String token) {
        JsonObject headers = new JsonObject();
        headers.addProperty("Authorization", "Bearer " + token);
        return headers;
    }

    /// Serializes a configuration root with pretty printing.
    private static String pretty(JsonObject root) {
        return new GsonBuilder().setPrettyPrinting().create().toJson(root);
    }
}
