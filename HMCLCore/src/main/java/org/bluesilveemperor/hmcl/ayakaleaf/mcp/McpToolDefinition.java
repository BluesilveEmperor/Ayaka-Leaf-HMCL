// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.mcp;

import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;

/// One MCP tool definition exposed through `tools/list` and dispatched
/// by `tools/call` (US6 / FR-025).
///
/// @param name the snake_case tool name
/// @param description the tool description for the model, spelling out
///                    side effects and preconditions
/// @param inputSchema the JSON Schema of the `arguments` object
/// @param handler the execution body; receives the (possibly empty)
///                `arguments` object of `tools/call`
@NotNullByDefault
public record McpToolDefinition(String name, String description,
                                JsonObject inputSchema, Handler handler) {

    /// The execution body of a tool.
    ///
    /// Handlers run on the MCP server's request threads and may block;
    /// they must never touch the JavaFX application thread.
    @FunctionalInterface
    public interface Handler {

        /// Executes the tool.
        ///
        /// @param arguments the `tools/call` arguments; never `null`,
        ///                  possibly empty
        /// @return the tool result (text and error flag)
        /// @throws Exception when the execution fails; the server wraps
        ///                   the message into an error result
        McpToolResult handle(JsonObject arguments) throws Exception;
    }
}
