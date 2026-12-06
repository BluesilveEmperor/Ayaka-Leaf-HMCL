// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.mcp;

import org.jetbrains.annotations.NotNullByDefault;

/// The result of one MCP `tools/call` execution (US6 / FR-025).
///
/// @param text the text returned to the agent (usually JSON or guidance)
/// @param error whether the tool execution failed (MCP `isError`)
@NotNullByDefault
public record McpToolResult(String text, boolean error) {

    /// Builds a successful result.
    ///
    /// @param text the text returned to the agent
    /// @return the success result
    public static McpToolResult ok(String text) {
        return new McpToolResult(text, false);
    }

    /// Builds a failed result (MCP `isError: true`).
    ///
    /// @param text the failure explanation, usually with actionable guidance
    /// @return the error result
    public static McpToolResult fail(String text) {
        return new McpToolResult(text, true);
    }
}
