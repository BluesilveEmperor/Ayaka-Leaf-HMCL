// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import fi.iki.elonen.NanoHTTPD;
import org.bluesilveemperor.hmcl.util.io.HttpServer;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The local MCP service (MCP Streamable HTTP, JSON response mode,
/// stateless) for AI agent access (US6 / FR-024).
///
/// Binds loopback only and requires `Authorization: Bearer <token>` (or
/// `?token=`); exposes the AyakaLeaf service-management tools, the
/// project-discovery tools, and the project file list / read / write /
/// compile tools registered in [McpToolRegistry]. Project content is
/// read and written through the launcher's own single connection (see
/// [org.bluesilveemperor.hmcl.ayakaleaf.web.OverleafWebClient] and
/// [org.bluesilveemperor.hmcl.ayakaleaf.sync.WebDocumentChannel]);
/// Overleaf's own MCP and personal access tokens are not involved.
///
/// Responses are stateless JSON documents: notifications return `202`
/// without a body, everything else a single `200` JSON(-RPC) payload.
@NotNullByDefault
public final class McpServer extends HttpServer {

    /// The MCP endpoint path.
    public static final String ENDPOINT_PATH = "/mcp";

    /// The server name reported by `initialize`.
    private static final String SERVER_NAME = "ayakaleaf";

    /// The server version reported by `initialize`.
    private static final String SERVER_VERSION = "1.0.0";

    /// The protocol version answered when the client requests an
    /// unknown or absent one.
    private static final String DEFAULT_PROTOCOL_VERSION = "2024-11-05";

    /// The protocol versions echoable to the client, newest first.
    private static final List<String> SUPPORTED_PROTOCOL_VERSIONS =
            List.of("2025-06-18", "2025-03-26", "2024-11-05");

    /// The Bearer token every request must present.
    private final String token;

    /// Creates the loopback MCP server.
    ///
    /// @param port the port to listen on, loopback only
    /// @param token the Bearer access token
    public McpServer(int port, String token) {
        super("127.0.0.1", validatePort(port));
        this.token = Objects.requireNonNull(token);
        addRoute(Method.POST, Pattern.compile("^/mcp/?$"), this::handlePost);
        addRoute(Method.POST, Pattern.compile("^/$"), this::handlePost);
        addRoute(Method.GET, Pattern.compile("^/mcp/?$"), request -> methodNotAllowed());
        addRoute(Method.GET, Pattern.compile("^/health$"), request -> health());
    }

    /// Returns the endpoint URL of a server bound to the given port.
    ///
    /// @param port the MCP port
    /// @return `http://127.0.0.1:<port>/mcp`
    public static String endpointUrl(int port) {
        return "http://127.0.0.1:" + port + ENDPOINT_PATH;
    }

    /// Rejects out-of-range ports early with a clear message.
    private static int validatePort(int port) {
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("MCP 端口必须在 1–65535 之间。");
        }
        return port;
    }

    // ------------------------------------------------------------------
    // HTTP entry points
    // ------------------------------------------------------------------

    /// Handles one authenticated `POST /mcp`: parses the JSON-RPC
    /// payload (single or batch), dispatches it and shapes the JSON or
    /// `202` response.
    private Response handlePost(Request request) {
        if (!isLoopback(request.getSession())) {
            return plain("Only local requests are allowed.", Response.Status.FORBIDDEN);
        }
        String provided = readToken(request);
        if (!McpAuth.tokenMatches(token, provided)) {
            return plain("Unauthorized", Response.Status.UNAUTHORIZED);
        }

        String body;
        try {
            Map<String, String> files = new HashMap<>();
            request.getSession().parseBody(files);
            body = files.get("postData");
        } catch (IOException | NanoHTTPD.ResponseException e) {
            return jsonRpcResponse(jsonRpcError(null, -32700, "Parse error: " + e.getMessage()));
        }
        if (body == null) {
            body = "";
        }

        JsonElement node;
        try {
            node = JsonParser.parseString(body);
        } catch (JsonParseException e) {
            return jsonRpcResponse(jsonRpcError(null, -32700, "Parse error"));
        }
        if (!node.isJsonObject() && !node.isJsonArray()) {
            return jsonRpcResponse(jsonRpcError(null, -32600, "Invalid Request"));
        }

        try {
            // Batch requests are processed item by item; notifications do
            // not contribute a response entry.
            if (node.isJsonArray()) {
                JsonArray results = new JsonArray();
                for (JsonElement item : node.getAsJsonArray()) {
                    if (!item.isJsonObject()) {
                        continue;
                    }
                    JsonObject result = process(item.getAsJsonObject());
                    if (result != null) {
                        results.add(result);
                    }
                }
                return results.isEmpty() ? accepted() : jsonRpcResponse(results);
            }
            JsonObject result = process(node.getAsJsonObject());
            return result == null ? accepted() : jsonRpcResponse(result);
        } catch (Exception e) {
            LOG.warning("[AyakaLeaf] MCP request handling failed", e);
            return jsonRpcResponse(jsonRpcError(null, -32603, "Internal error"));
        }
    }

    /// Answers the unauthenticated health probe.
    private Response health() {
        JsonObject payload = new JsonObject();
        payload.addProperty("ok", true);
        payload.addProperty("name", SERVER_NAME);
        payload.addProperty("version", SERVER_VERSION);
        return jsonResponse(payload);
    }

    // ------------------------------------------------------------------
    // JSON-RPC processing
    // ------------------------------------------------------------------

    /// Processes one JSON-RPC request object; notification messages
    /// return `null` (no response entry).
    private static @Nullable JsonObject process(JsonObject request) {
        JsonElement id = request.get("id");
        String method = optionalString(request, "method");
        if (method == null || method.isEmpty()) {
            return jsonRpcError(id, -32600, "Invalid Request");
        }
        if (method.startsWith("notifications/")) {
            return null;
        }
        switch (method) {
            case "initialize":
                return jsonRpcResult(id, buildInitialize(optionalObject(request, "params")));
            case "ping":
                return jsonRpcResult(id, new JsonObject());
            case "tools/list":
                return jsonRpcResult(id, buildToolsList());
            case "tools/call":
                return callTool(id, optionalObject(request, "params"));
            default:
                return jsonRpcError(id, -32601, "Method not found: " + method);
        }
    }

    /// Builds the `initialize` result: negotiated protocol version,
    /// capabilities, server info and the agent-facing instructions.
    private static JsonObject buildInitialize(@Nullable JsonObject parameters) {
        String requested = parameters == null ? null : optionalString(parameters, "protocolVersion");
        String version = DEFAULT_PROTOCOL_VERSION;
        for (String supported : SUPPORTED_PROTOCOL_VERSIONS) {
            if (supported.equals(requested)) {
                version = supported;
                break;
            }
        }

        JsonObject capabilities = new JsonObject();
        JsonObject toolsCapability = new JsonObject();
        toolsCapability.addProperty("listChanged", false);
        capabilities.add("tools", toolsCapability);

        JsonObject serverInfo = new JsonObject();
        serverInfo.addProperty("name", SERVER_NAME);
        serverInfo.addProperty("version", SERVER_VERSION);

        JsonObject result = new JsonObject();
        result.addProperty("protocolVersion", version);
        result.add("capabilities", capabilities);
        result.add("serverInfo", serverInfo);
        result.addProperty("instructions",
                "本服务管理本机 Ayakaleaf（Overleaf）服务栈，并让 Agent 仅经这一个连接即可在工作台内"
                        + "直接列出 / 读取 / 写入项目文件并触发编译（无需 git 或本地克隆）。\n"
                        + "① 首先调用 overleaf_context：一次获得服务状态、默认项目、文件树概要与快速上手说明。\n"
                        + "② 项目工具的 project_id 可省略，缺省作用于设置页选中的默认项目；未设置默认项目时，"
                        + "请在设置页选择默认项目或在调用时显式传入 project_id。\n"
                        + "③ 编辑闭环：overleaf_read_file → overleaf_write_file → overleaf_compile"
                        + "（编译返回日志尾部，可选返回 PDF 本机路径）。\n"
                        + "④ 图片 / PDF 等二进制文件用 overleaf_upload_file 从本机绝对路径上传"
                        + "（父目录自动创建；重名会被拒绝，覆盖需先在工作台删除原文件）。\n"
                        + "⑤ 写入与编辑器保存同通道，工作台与在线协作者实时可见；语义为整文件替换『最后写入者胜』。\n"
                        + "⑥ 服务未运行时先调用 ayakaleaf_start，待状态变为运行中后重试；本服务不提供文件删除工具"
                        + "（删除 / 重命名请在 Overleaf 工作台操作）。");
        return result;
    }

    /// Builds the `tools/list` result from the registry.
    private static JsonObject buildToolsList() {
        JsonArray tools = new JsonArray();
        for (McpToolDefinition tool : McpToolRegistry.all()) {
            JsonObject entry = new JsonObject();
            entry.addProperty("name", tool.name());
            entry.addProperty("description", tool.description());
            entry.add("inputSchema", tool.inputSchema());
            tools.add(entry);
        }
        JsonObject result = new JsonObject();
        result.add("tools", tools);
        return result;
    }

    /// Executes one `tools/call`; handler failures become tool results
    /// with `isError: true`, not JSON-RPC errors.
    private static JsonObject callTool(JsonElement id, @Nullable JsonObject parameters) {
        String name = parameters == null ? null : optionalString(parameters, "name");
        if (name == null || name.isEmpty()) {
            return jsonRpcError(id, -32602, "Invalid params: tool name is required");
        }
        McpToolDefinition tool = McpToolRegistry.find(name);
        if (tool == null) {
            return jsonRpcError(id, -32602, "Unknown tool: " + name);
        }

        JsonObject arguments = parameters == null ? new JsonObject() : optionalObject(parameters, "arguments");
        McpToolResult result;
        try {
            result = tool.handler().handle(arguments == null ? new JsonObject() : arguments);
        } catch (Exception e) {
            LOG.warning("[AyakaLeaf] MCP tool " + name + " failed", e);
            result = McpToolResult.fail("工具执行失败：" + e.getMessage());
        }

        JsonObject contentItem = new JsonObject();
        contentItem.addProperty("type", "text");
        contentItem.addProperty("text", result.text());
        JsonArray content = new JsonArray();
        content.add(contentItem);

        JsonObject payload = new JsonObject();
        payload.add("content", content);
        if (result.error()) {
            payload.addProperty("isError", true);
        }
        return jsonRpcResult(id, payload);
    }

    // ------------------------------------------------------------------
    // Response shaping
    // ------------------------------------------------------------------

    /// Wraps a result payload into a JSON-RPC success response.
    private static JsonObject jsonRpcResult(@Nullable JsonElement id, JsonObject result) {
        JsonObject response = new JsonObject();
        response.addProperty("jsonrpc", "2.0");
        if (id != null) {
            response.add("id", id);
        }
        response.add("result", result);
        return response;
    }

    /// Wraps a code/message pair into a JSON-RPC error response.
    private static JsonObject jsonRpcError(@Nullable JsonElement id, int code, String message) {
        JsonObject error = new JsonObject();
        error.addProperty("code", code);
        error.addProperty("message", message);
        JsonObject response = new JsonObject();
        response.addProperty("jsonrpc", "2.0");
        if (id != null) {
            response.add("id", id);
        }
        response.add("error", error);
        return response;
    }

    /// Serializes a JSON payload into an `200 application/json` response.
    private static Response jsonRpcResponse(JsonElement payload) {
        return newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8",
                payload.toString());
    }

    /// Builds a plain-text response with the given status.
    private static Response plain(String text, Response.Status status) {
        return newFixedLengthResponse(status, "text/plain; charset=utf-8", text);
    }

    /// Builds the empty `202` response for notifications.
    private static Response accepted() {
        return newFixedLengthResponse(Response.Status.ACCEPTED, "text/plain; charset=utf-8", "");
    }

    /// Builds the `405` response for `GET /mcp`.
    private static Response methodNotAllowed() {
        return plain("Method Not Allowed", Response.Status.METHOD_NOT_ALLOWED);
    }

    /// Serializes the health payload into a JSON response.
    private static Response jsonResponse(JsonObject payload) {
        return newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8",
                payload.toString());
    }

    // ------------------------------------------------------------------
    // Authentication helpers
    // ------------------------------------------------------------------

    /// Returns whether the session originates from the loopback
    /// interface; the server socket binds `127.0.0.1` already, this is
    /// defense in depth.
    private static boolean isLoopback(NanoHTTPD.IHTTPSession session) {
        String remote = session.getRemoteIpAddress();
        return remote == null || "127.0.0.1".equals(remote) || "::1".equals(remote);
    }

    /// Reads the candidate token from the `Authorization: Bearer …`
    /// header or the `?token=` query parameter.
    private static @Nullable String readToken(Request request) {
        String header = request.getSession().getHeaders().get("authorization");
        if (header != null && header.length() > 7
                && header.substring(0, 7).equalsIgnoreCase("Bearer ")) {
            return header.substring(7).trim();
        }
        return request.getQuery().get("token");
    }

    /// Reads an optional string member of a JSON object.
    private static @Nullable String optionalString(JsonObject object, String member) {
        JsonElement element = object.get(member);
        return element != null && element.isJsonPrimitive() ? element.getAsString() : null;
    }

    /// Reads an optional object member of a JSON object.
    private static @Nullable JsonObject optionalObject(JsonObject object, String member) {
        JsonElement element = object.get(member);
        return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
    }
}
