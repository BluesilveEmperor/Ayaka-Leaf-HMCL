// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccountException;
import org.bluesilveemperor.hmcl.ayakaleaf.localuser.UserNamespace;
import org.bluesilveemperor.hmcl.ayakaleaf.localuser.UserNamespaceManager;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafConfig;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafService;
import org.bluesilveemperor.hmcl.ayakaleaf.service.CancelToken;
import org.bluesilveemperor.hmcl.ayakaleaf.service.ContainerConstants;
import org.bluesilveemperor.hmcl.ayakaleaf.service.ContainerInfo;
import org.bluesilveemperor.hmcl.ayakaleaf.sync.DocumentChannel;
import org.bluesilveemperor.hmcl.ayakaleaf.sync.FolderSyncService;
import org.bluesilveemperor.hmcl.ayakaleaf.sync.WebDocumentChannel;
import org.bluesilveemperor.hmcl.ayakaleaf.web.OverleafWebClient;
import org.bluesilveemperor.hmcl.ayakaleaf.web.OverleafWebException;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The local MCP tool registry (US6 / FR-025): the five AyakaLeaf
/// service-management tools, the project-discovery tools and the seven
/// project tools (list / context / files / read / write / upload /
/// compile).
///
/// Project content flows through the launcher's own channels: reads go
/// through the per-user [OverleafWebClient] (mongo tree queries and
/// project-zip downloads), text writes of existing documents go through
/// the editor's save channel ([WebDocumentChannel], plan decision R3)
/// so online collaborators observe them in real time, new text files
/// and binary uploads go through the Overleaf upload endpoint, and
/// compiles through the CLSI compile endpoint with the log tail already
/// bounded to 120 lines.
///
/// Cross-cutting rules enforced here (FR-026..FR-028):
///
/// - content tools require the service to be running and answer with
///   the structured startup guidance otherwise, without side effects;
/// - the target project resolves from the explicit `project_id` or the
///   per-user default project persisted in the user namespace, and a
///   missing default yields the guidance error;
/// - every content operation verifies the project belongs to the
///   logged-in local user (owned or collaborated);
/// - there are no delete/rename tools.
@NotNullByDefault
public final class McpToolRegistry {

    /// The user-namespace file holding the per-user default project id
    /// (FR-026); written by the settings page, read by the tools.
    public static final String DEFAULT_PROJECT_FILE = "mcp-default-project";

    /// The 24-hex project ObjectId pattern.
    private static final Pattern PROJECT_ID_PATTERN = Pattern.compile("^[0-9a-fA-F]{24}$");

    /// The containers whose logs `ayakaleaf_logs` may read.
    private static final Set<String> LOG_CONTAINERS = Set.of(
            ContainerConstants.OVERLEAF_CONTAINER,
            ContainerConstants.MONGO_CONTAINER,
            ContainerConstants.REDIS_CONTAINER,
            ContainerConstants.GIT_BRIDGE_CONTAINER);

    /// The unified executable guidance answered when the service is not
    /// running (FR-028).
    private static final String SERVICE_OFFLINE_GUIDANCE =
            "Ayakaleaf 服务未在运行。请先启动服务后再重试：\n"
                    + "1) 在启动器「设置 → Ayakaleaf」点击「启动」按钮，或调用 MCP 工具 ayakaleaf_start；\n"
                    + "2) 等待状态变为「运行中」（可用 ayakaleaf_status 查看进度）；\n"
                    + "3) 返回后重新调用当前操作。";

    /// The guidance answered when no local user is logged in.
    private static final String LOGIN_GUIDANCE =
            "尚未登录本地账户：请先在启动器中登录本地账户，然后重试本操作。";

    /// The maximum number of entries of the context tool's bounded tree
    /// sample; the full tree comes from `overleaf_list_files`.
    private static final int TREE_SAMPLE_LIMIT = 50;

    /// All registered tools, in `tools/list` order.
    private static final @Unmodifiable List<McpToolDefinition> TOOLS = buildTools();

    private McpToolRegistry() {
    }

    /// Returns all registered tool definitions.
    ///
    /// @return the immutable tool list
    public static @Unmodifiable List<McpToolDefinition> all() {
        return TOOLS;
    }

    /// Finds a tool by name.
    ///
    /// @param name the snake_case tool name
    /// @return the tool definition, or `null` when unknown
    public static @Nullable McpToolDefinition find(String name) {
        for (McpToolDefinition tool : TOOLS) {
            if (tool.name().equals(name)) {
                return tool;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Tool table
    // ------------------------------------------------------------------

    /// Builds the tool table.
    private static List<McpToolDefinition> buildTools() {
        List<McpToolDefinition> tools = new ArrayList<>();
        tools.add(new McpToolDefinition("ayakaleaf_status",
                "查看本机 Ayakaleaf（Overleaf）服务栈状态：是否已部署、探活结果、容器列表、站点/语言端口、"
                        + "已启用功能，以及最近一次后台操作（启动/停止/部署）的进度。",
                emptySchema(),
                arguments -> status()));

        tools.add(new McpToolDefinition("ayakaleaf_start",
                "启动 Ayakaleaf 服务栈（MongoDB → Redis → Overleaf）。异步执行：调用后立即返回，"
                        + "用 ayakaleaf_status 轮询进度。可用 wait_seconds 等待最多 N 秒（默认 0 不等待）。",
                waitSchema(),
                arguments -> startService(arguments)));

        tools.add(new McpToolDefinition("ayakaleaf_stop",
                "停止 Ayakaleaf 服务栈（容器保留，数据卷不受影响；可重新启动）。异步执行，规则同 ayakaleaf_start。",
                waitSchema(),
                arguments -> stopService(arguments)));

        tools.add(new McpToolDefinition("ayakaleaf_deploy",
                "部署内嵌运行时：加载镜像（幂等）、创建数据卷与服务网络。耗时可达数分钟，异步执行，"
                        + "用 ayakaleaf_status 轮询进度。服务已部署时一般无需调用。",
                waitSchema(),
                arguments -> deployService(arguments)));

        tools.add(new McpToolDefinition("ayakaleaf_logs",
                "读取服务容器日志尾部（overleaf / mongo / redis / git-bridge）。用于排查启动失败、编译问题等。",
                logsSchema(),
                arguments -> logs(arguments)));

        tools.add(new McpToolDefinition("overleaf_list_projects",
                "列出当前启动器本地用户可访问的 Overleaf 项目（id、名称、最近更新时间）。"
                        + "如需一步获取服务状态、默认项目与文件树概要，请优先使用 overleaf_context；需要服务栈正在运行。",
                emptySchema(),
                arguments -> withClient(McpToolRegistry::listProjects)));

        tools.add(new McpToolDefinition("overleaf_context",
                "一步获取全量上下文：服务运行状态、站点地址、默认项目、其文件树有界概要、其余项目摘要与快速上手说明。"
                        + "Agent 连接后应首先调用本工具；服务未运行时返回启动指引（非裸错误）。",
                projectIdOptionalSchema("可选：查看指定项目的文件树概要；省略则使用设置页选中的默认项目。"),
                arguments -> context(arguments)));

        tools.add(new McpToolDefinition("overleaf_list_files",
                "列出项目文件树（相对路径 + 类型 doc/file）。project_id 可省略，缺省作用于设置页选中的默认项目。"
                        + "需要服务运行中；所有内容操作都会校验项目归属于当前本地用户。",
                projectIdOnlySchema(),
                arguments -> withClient(client -> listFiles(client, arguments))));

        tools.add(new McpToolDefinition("overleaf_read_file",
                "读取项目中的文本文档全文（如 .tex / .bib / .sty）。二进制文件仅返回元数据与「不回传内容」的说明。"
                        + "project_id 可省略（默认项目）。",
                readFileSchema(),
                arguments -> withClient(client -> readFile(client, arguments))));

        tools.add(new McpToolDefinition("overleaf_write_file",
                "把文本内容写回项目：既有文本文档走编辑器保存同通道、整文件替换（『最后写入者胜』），"
                        + "工作台与在线协作者数秒内实时可见；未知路径将新建文件并自动创建父目录。"
                        + "project_id 可省略（默认项目）。注意：不提供删除工具（删除/重命名请在 Overleaf 工作台操作）；"
                        + "已存在的二进制文件不会被文本覆盖（会被明确拒绝）；图片 / PDF 等二进制文件请用 overleaf_upload_file 上传。",
                writeFileSchema(),
                arguments -> withClient(client -> writeFile(client, arguments))));

        tools.add(new McpToolDefinition("overleaf_upload_file",
                "上传本机文件到 Overleaf 项目（图片 / PDF 等二进制文件的主要写入通道，也可上传其他非文本类型）。"
                        + "从本机绝对路径读取文件并经 Overleaf 上传接口写入项目，父目录自动创建，工作台与在线协作者数秒内可见。"
                        + "目标路径已存在同名文件时会被拒绝（上传接口不支持覆盖：请先在 Overleaf 工作台删除原文件，或更换目标路径）。"
                        + "project_id 可省略（默认项目）；文本类文件（.tex/.bib/.md 等）请改用 overleaf_write_file，保证与编辑器同通道。",
                uploadFileSchema(),
                arguments -> withClient(client -> uploadFile(client, arguments))));

        tools.add(new McpToolDefinition("overleaf_compile",
                "触发项目编译并返回状态与日志尾部（≤120 行，成功失败均返回）。"
                        + "include_pdf=true 且编译成功时，会把 PDF 保存为本机文件并返回其绝对路径；编译失败不产出 PDF。"
                        + "project_id 可省略（默认项目）。编译同步等待，最长约 180 秒。",
                compileSchema(),
                arguments -> withClient(client -> compile(client, arguments))));
        return List.copyOf(tools);
    }

    // ------------------------------------------------------------------
    // Service management tools
    // ------------------------------------------------------------------

    /// `ayakaleaf_status`: the full service-stack snapshot.
    private static McpToolResult status() {
        AyakaleafConfig cfg = AyakaleafService.config();
        if (cfg == null) {
            return McpToolResult.fail("Ayakaleaf 服务尚未初始化，请重启启动器后重试。");
        }
        boolean running = AyakaleafService.probe();

        JsonArray containers = new JsonArray();
        @Nullable String containerError = null;
        try {
            for (ContainerInfo container : AyakaleafService.listContainers()) {
                JsonObject entry = new JsonObject();
                entry.addProperty("name", container.name());
                entry.addProperty("image", container.image());
                entry.addProperty("status", container.status());
                containers.add(entry);
            }
        } catch (Exception e) {
            containerError = e.getMessage();
        }

        JsonArray languagePorts = new JsonArray();
        List<String> languages = AyakaleafService.enabledLanguages();
        for (int i = 0; i < languages.size(); i++) {
            languagePorts.add(cfg.getPort() + i);
        }

        JsonArray features = new JsonArray();
        if (cfg.isGitBridgeEnabled()) {
            features.add("git-bridge");
        }
        if (cfg.isAiEnabled()) {
            features.add("ai");
        }
        if (cfg.isTemplateGalleryEnabled()) {
            features.add("template-gallery");
        }
        if (cfg.isGithubSyncEnabled()) {
            features.add("github-sync");
        }
        if (cfg.isGitlabSyncEnabled()) {
            features.add("gitlab-sync");
        }
        if (cfg.isGiteaSyncEnabled()) {
            features.add("gitea-sync");
        }
        if (cfg.isZoteroEnabled()) {
            features.add("zotero");
        }
        if (cfg.isMendeleyEnabled()) {
            features.add("mendeley");
        }

        McpOperationRunner.Snapshot operation = McpOperationRunner.snapshot();
        JsonObject operationPayload = new JsonObject();
        operationPayload.addProperty("state", operation.state());
        operationPayload.addProperty("title", operation.title());
        operationPayload.addProperty("progress", operation.progress());
        if (operation.error() != null) {
            operationPayload.addProperty("error", operation.error());
        }

        JsonObject payload = new JsonObject();
        payload.addProperty("deployed", cfg.isDeployed());
        payload.addProperty("running", running);
        payload.addProperty("siteUrl", AyakaleafService.baseUrl());
        payload.addProperty("sitePort", cfg.getPort());
        payload.add("languagePorts", languagePorts);
        payload.addProperty("mcpEndpoint", McpServer.endpointUrl(cfg.getMcpPort()));
        payload.addProperty("gitBridgeEnabled", cfg.isGitBridgeEnabled());
        payload.add("features", features);
        payload.add("containers", containers);
        if (containerError != null) {
            payload.addProperty("containerError", containerError);
        }
        payload.add("operation", operationPayload);
        return McpToolResult.ok(payload.toString());
    }

    /// `ayakaleaf_start`: launches the stack in the background.
    private static McpToolResult startService(JsonObject arguments) throws InterruptedException {
        AyakaleafConfig cfg = AyakaleafService.config();
        if (cfg == null) {
            return McpToolResult.fail("Ayakaleaf 服务尚未初始化，请重启启动器后重试。");
        }
        if (!cfg.isDeployed()) {
            return McpToolResult.fail("运行时尚未部署，请先调用 ayakaleaf_deploy 完成部署。");
        }
        if (AyakaleafService.probe()) {
            return McpToolResult.ok("服务已在运行。");
        }
        boolean started = McpOperationRunner.tryStart("启动服务",
                progress -> AyakaleafService.start(progress, new CancelToken()));
        if (!started) {
            return McpToolResult.fail("已有服务操作正在进行中，请先用 ayakaleaf_status 查看进度。");
        }
        return awaitIfRequested(arguments);
    }

    /// `ayakaleaf_stop`: stops the stack in the background.
    private static McpToolResult stopService(JsonObject arguments) throws InterruptedException {
        boolean started = McpOperationRunner.tryStart("停止服务",
                progress -> AyakaleafService.stop(progress));
        if (!started) {
            return McpToolResult.fail("已有服务操作正在进行中，请先用 ayakaleaf_status 查看进度。");
        }
        return awaitIfRequested(arguments);
    }

    /// `ayakaleaf_deploy`: deploys the embedded runtime in the
    /// background.
    private static McpToolResult deployService(JsonObject arguments) throws InterruptedException {
        boolean started = McpOperationRunner.tryStart("部署运行时",
                progress -> AyakaleafService.deploy(progress, new CancelToken()));
        if (!started) {
            return McpToolResult.fail("已有服务操作正在进行中，请先用 ayakaleaf_status 查看进度。");
        }
        return awaitIfRequested(arguments);
    }

    /// Builds the shared progress summary of an asynchronous service
    /// operation, optionally waiting `wait_seconds` for its completion.
    private static McpToolResult awaitIfRequested(JsonObject arguments) throws InterruptedException {
        int waitSeconds = getInt(arguments, "wait_seconds", 0, 0, 600);
        if (waitSeconds > 0) {
            McpOperationRunner.waitForIdle(Duration.ofSeconds(waitSeconds));
        }
        McpOperationRunner.Snapshot operation = McpOperationRunner.snapshot();
        String text = "操作「" + operation.title() + "」当前状态：" + operation.state() + "。";
        if (!operation.progress().isEmpty()) {
            text += "\n进度：" + operation.progress();
        }
        if ("failed".equals(operation.state())) {
            text += "\n错误：" + operation.error();
        }
        text += "\n可用 ayakaleaf_status 继续查询。";
        return McpToolResult.ok(text);
    }

    /// `ayakaleaf_logs`: the container log tail.
    private static McpToolResult logs(JsonObject arguments) {
        String container = getString(arguments, "container");
        if (container == null || container.isEmpty()) {
            container = ContainerConstants.OVERLEAF_CONTAINER;
        }
        if (!LOG_CONTAINERS.contains(container)) {
            return McpToolResult.fail("未知容器：请使用 overleaf / mongo / redis / git-bridge。");
        }
        int tail = getInt(arguments, "tail", 120, 1, 500);
        try {
            String text = AyakaleafService.getLogs(container, tail);
            return McpToolResult.ok("[" + container + " 最近 " + tail + " 行]\n" + text);
        } catch (Exception e) {
            return McpToolResult.fail(e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // Project discovery tools
    // ------------------------------------------------------------------

    /// `overleaf_list_projects`: the logged-in user's projects.
    private static McpToolResult listProjects(OverleafWebClient client) throws OverleafWebException {
        JsonArray projects = new JsonArray();
        for (OverleafWebClient.ProjectSummary project : client.listProjects()) {
            JsonObject entry = new JsonObject();
            entry.addProperty("id", project.id());
            entry.addProperty("name", project.name());
            if (project.lastUpdated() != null) {
                entry.addProperty("lastUpdated", project.lastUpdated());
            }
            projects.add(entry);
        }
        return McpToolResult.ok(projects.toString());
    }

    /// `overleaf_context`: the one-shot full context for agents.
    private static McpToolResult context(JsonObject arguments) {
        if (!AyakaleafService.probe()) {
            JsonObject offline = new JsonObject();
            offline.addProperty("running", false);
            offline.addProperty("siteUrl", AyakaleafService.baseUrl());
            offline.addProperty("guidance", SERVICE_OFFLINE_GUIDANCE);
            return McpToolResult.ok(offline.toString());
        }

        UserNamespace namespace = UserNamespaceManager.current();
        if (namespace == null) {
            return McpToolResult.fail(LOGIN_GUIDANCE);
        }
        OverleafWebClient client;
        try {
            client = OverleafWebClient.forLocalUser(namespace.userName());
        } catch (OverleafAccountException e) {
            return McpToolResult.fail(e.getMessage());
        }
        List<OverleafWebClient.ProjectSummary> projects;
        try {
            projects = client.listProjects();
        } catch (Exception e) {
            return McpToolResult.fail(e.getMessage());
        }

        String requestedId = null;
        String explicit = trimToNull(getString(arguments, "project_id"));
        if (explicit != null && PROJECT_ID_PATTERN.matcher(explicit).matches()) {
            requestedId = explicit;
        }
        String defaultId = defaultProjectId(namespace);

        String targetId = requestedId != null ? requestedId : defaultId;
        OverleafWebClient.ProjectSummary target = null;
        if (targetId != null) {
            for (OverleafWebClient.ProjectSummary project : projects) {
                if (project.id().equalsIgnoreCase(targetId)) {
                    target = project;
                    break;
                }
            }
        }

        JsonObject treeSummary = null;
        @Nullable String treeError = null;
        if (target != null) {
            try {
                treeSummary = buildTreeSummary(client.listProjectFiles(target.id()));
            } catch (Exception e) {
                treeError = e.getMessage();
            }
        }

        JsonArray projectArray = new JsonArray();
        for (OverleafWebClient.ProjectSummary project : projects) {
            JsonObject entry = new JsonObject();
            entry.addProperty("id", project.id());
            entry.addProperty("name", project.name());
            projectArray.add(entry);
        }

        JsonObject payload = new JsonObject();
        payload.addProperty("running", true);
        payload.addProperty("siteUrl", AyakaleafService.baseUrl());
        if (target != null) {
            JsonObject targetPayload = new JsonObject();
            targetPayload.addProperty("id", target.id());
            targetPayload.addProperty("name", target.name());
            if (target.lastUpdated() != null) {
                targetPayload.addProperty("lastUpdated", target.lastUpdated());
            }
            payload.add("defaultProject", targetPayload);
        }
        if (treeSummary != null) {
            payload.add("projectTreeSummary", treeSummary);
        }
        payload.add("projects", projectArray);
        payload.addProperty("quickStart", buildQuickStart(target != null));
        if (treeError != null) {
            payload.addProperty("treeError", treeError);
        }
        return McpToolResult.ok(payload.toString());
    }

    /// Builds the bounded tree summary of the context tool: counts,
    /// top-level folder groups and a ≤ [TREE_SAMPLE_LIMIT] entry sample.
    private static JsonObject buildTreeSummary(OverleafWebClient.ProjectTree tree) {
        List<Map.Entry<String, String>> entries = new ArrayList<>();
        for (Map.Entry<String, String> doc : tree.docs().entrySet()) {
            entries.add(Map.entry(doc.getKey(), "doc"));
        }
        for (Map.Entry<String, String> file : tree.files().entrySet()) {
            entries.add(Map.entry(file.getKey(), "file"));
        }
        entries.sort(Comparator.comparing(Map.Entry::getKey));

        Map<String, int[]> groups = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : entries) {
            String path = entry.getKey();
            int slash = path.indexOf('/');
            String group = slash > 0 ? path.substring(0, slash) : "";
            int[] counts = groups.computeIfAbsent(group, key -> new int[2]);
            if ("doc".equals(entry.getValue())) {
                counts[0]++;
            } else {
                counts[1]++;
            }
        }
        JsonArray topLevelFolders = new JsonArray();
        for (Map.Entry<String, int[]> group : groups.entrySet()) {
            JsonObject folder = new JsonObject();
            folder.addProperty("path", group.getKey().isEmpty() ? "(root)" : group.getKey());
            folder.addProperty("documentCount", group.getValue()[0]);
            folder.addProperty("fileCount", group.getValue()[1]);
            topLevelFolders.add(folder);
        }

        JsonArray sample = new JsonArray();
        for (Map.Entry<String, String> entry : entries) {
            if (sample.size() >= TREE_SAMPLE_LIMIT) {
                break;
            }
            JsonObject item = new JsonObject();
            item.addProperty("path", entry.getKey());
            item.addProperty("kind", entry.getValue());
            sample.add(item);
        }

        JsonObject summary = new JsonObject();
        summary.addProperty("rootFolderId", tree.rootFolderId());
        summary.addProperty("documentCount", tree.docs().size());
        summary.addProperty("fileCount", tree.files().size());
        summary.add("topLevelFolders", topLevelFolders);
        summary.add("sample", sample);
        summary.addProperty("truncated", entries.size() > TREE_SAMPLE_LIMIT);
        return summary;
    }

    /// Builds the agent quick-start text of the context tool.
    private static String buildQuickStart(boolean hasDefault) {
        return "工作流：overleaf_context（本工具）→ overleaf_list_files / overleaf_read_file"
                + " → overleaf_write_file → overleaf_compile。\n"
                + "project_id 可省略，缺省作用于设置页选中的默认项目。\n"
                + (hasDefault ? "" : "当前未确定默认项目：请在启动器「设置 → Ayakaleaf → AI Agent 接入（MCP）」"
                + "选择一个默认项目，或在调用时显式传入 project_id。\n")
                + "写入与编辑器保存同通道，工作台与在线协作者实时可见；语义为整文件替换『最后写入者胜』。\n"
                + "图片 / PDF 等二进制文件用 overleaf_upload_file 从本机绝对路径上传（重名会被拒绝）。\n"
                + "本服务不提供删除工具，删除 / 重命名请在工作台操作。\n"
                + "服务未运行时先调用 ayakaleaf_start，待状态变为运行中后重试。";
    }

    // ------------------------------------------------------------------
    // Project content tools
    // ------------------------------------------------------------------

    /// `overleaf_list_files`: the sorted doc/file tree of the project.
    private static McpToolResult listFiles(OverleafWebClient client, JsonObject arguments)
            throws ToolFailure, OverleafWebException {
        String projectId = resolveProjectId(arguments);
        ensureProjectAccess(client, projectId);
        OverleafWebClient.ProjectTree tree = client.listProjectFiles(projectId);

        List<Map.Entry<String, String>> entries = new ArrayList<>();
        for (Map.Entry<String, String> doc : tree.docs().entrySet()) {
            entries.add(Map.entry(doc.getKey(), "doc"));
        }
        for (Map.Entry<String, String> file : tree.files().entrySet()) {
            entries.add(Map.entry(file.getKey(), "file"));
        }
        entries.sort(Comparator.comparing(Map.Entry::getKey));

        JsonArray payload = new JsonArray();
        for (Map.Entry<String, String> entry : entries) {
            JsonObject item = new JsonObject();
            item.addProperty("path", entry.getKey());
            item.addProperty("kind", entry.getValue());
            payload.add(item);
        }
        return McpToolResult.ok(payload.toString());
    }

    /// `overleaf_read_file`: the full text of a document, or the
    /// metadata of a binary file (content never returned).
    private static McpToolResult readFile(OverleafWebClient client, JsonObject arguments)
            throws ToolFailure, IOException, OverleafWebException {
        String projectId = resolveProjectId(arguments);
        ensureProjectAccess(client, projectId);
        String path = requireProjectPath(arguments);
        OverleafWebClient.ProjectTree tree = client.listProjectFiles(projectId);

        if (tree.docs().containsKey(path)) {
            ZipFileEntry entry = readZipEntry(client.downloadProjectZip(projectId), path);
            if (entry == null) {
                return McpToolResult.fail("读取文档「" + path + "」失败：项目包中未找到该文档，"
                        + "请重试或查看服务日志。");
            }
            return McpToolResult.ok(new String(entry.content(), StandardCharsets.UTF_8));
        }

        if (tree.files().containsKey(path)) {
            Long sizeBytes = null;
            try {
                ZipFileEntry entry = readZipEntry(client.downloadProjectZip(projectId), path);
                if (entry != null) {
                    sizeBytes = entry.size();
                }
            } catch (Exception e) {
                // The metadata stays without a size; the content is never
                // returned for binary files either way.
                LOG.warning("[AyakaLeaf] MCP read_file cannot stat " + path, e);
            }
            JsonObject payload = new JsonObject();
            payload.addProperty("path", path);
            payload.addProperty("kind", "file");
            payload.addProperty("binary", true);
            if (sizeBytes != null) {
                payload.addProperty("sizeBytes", sizeBytes);
            }
            payload.addProperty("note", "这是二进制文件（如图片 / PDF），不通过本工具回传内容；请在工作台查看或下载。");
            return McpToolResult.ok(payload.toString());
        }

        return McpToolResult.fail("项目内不存在文件「" + path + "」。可先调用 overleaf_list_files 查看准确路径。");
    }

    /// `overleaf_write_file`: the whole-file text write of a document
    /// (existing documents through the editor save channel, new text
    /// files through the upload endpoint with auto-created parents).
    private static McpToolResult writeFile(OverleafWebClient client, JsonObject arguments)
            throws ToolFailure, IOException, OverleafWebException {
        String projectId = resolveProjectId(arguments);
        ensureProjectAccess(client, projectId);
        String path = requireProjectPath(arguments);
        String content = getString(arguments, "content");
        if (content == null) {
            return McpToolResult.fail("content 不能为空（整文件替换，请提供完整文件内容）。");
        }
        OverleafWebClient.ProjectTree tree = client.listProjectFiles(projectId);

        if (tree.docs().containsKey(path)) {
            WebDocumentChannel channel = WebDocumentChannel.getDefault();
            if (channel == null) {
                return McpToolResult.fail("文档写入通道未就绪：请先在启动器中打开任意页面后重试。");
            }
            DocumentChannel.SetDocResult result;
            synchronized (channel) {
                channel.open(projectId);
                result = channel.setDoc(path, content);
            }
            if (result == DocumentChannel.SetDocResult.FAILED) {
                return McpToolResult.fail("写入文档「" + path + "」失败：编辑器页面未就绪或写入超时，"
                        + "请稍后重试。");
            }
            String action = result == DocumentChannel.SetDocResult.QUEUED
                    ? "已提交写入（编辑器页面就绪后自动生效，工作台与在线协作者数秒内可见）"
                    : "已写入既有文本文档";
            return McpToolResult.ok(writeConfirmation(path, action));
        }

        if (tree.files().containsKey(path)) {
            return McpToolResult.fail("目标路径「" + path + "」已存在二进制文件，无法以文本方式覆盖。"
                    + "如需替换：请先在 Overleaf 工作台删除该文件，再用 overleaf_upload_file 上传新文件；"
                    + "或直接用 overleaf_upload_file 上传到新路径。");
        }

        if (!FolderSyncService.isDocFile(path)) {
            return McpToolResult.fail("「" + path + "」不是受支持的文本文件类型，无法新建。"
                    + "本工具仅创建文本文档（.tex/.bib/.sty/.md 等）；"
                    + "图片 / PDF 等二进制文件请用 overleaf_upload_file 从本机路径上传。");
        }

        client.uploadProjectFile(projectId, path, content.getBytes(StandardCharsets.UTF_8), false);
        return McpToolResult.ok(writeConfirmation(path, "已新建文件（父目录自动创建）"));
    }

    /// `overleaf_upload_file`: uploads a local file as a new binary
    /// project file, rejecting doc-type targets and same-name conflicts.
    private static McpToolResult uploadFile(OverleafWebClient client, JsonObject arguments)
            throws ToolFailure, IOException, OverleafWebException {
        String projectId = resolveProjectId(arguments);
        ensureProjectAccess(client, projectId);

        String rawLocalPath = getString(arguments, "local_path");
        if (rawLocalPath == null || rawLocalPath.trim().isEmpty()) {
            return McpToolResult.fail("local_path 不能为空：请提供本机文件的绝对路径。");
        }
        Path localPath = Path.of(rawLocalPath.trim().replace("\"", "")).toAbsolutePath().normalize();
        if (!Files.exists(localPath)) {
            return McpToolResult.fail("本机文件不存在：「" + localPath + "」（需为启动器同机可访问的绝对路径）。");
        }
        if (Files.isDirectory(localPath)) {
            return McpToolResult.fail("「" + localPath + "」是目录而非文件，请提供具体文件路径。");
        }

        String explicitPath = trimToNull(getString(arguments, "path"));
        String targetPath = FolderSyncService.normalizeRelativePath(
                explicitPath != null ? explicitPath : localPath.getFileName().toString());
        if (targetPath == null) {
            return McpToolResult.fail("目标路径不合法：必须是项目内相对路径（如 figures/plot.png），"
                    + "不能包含 ..、盘符或非法字符。");
        }
        if (FolderSyncService.isDocFile(targetPath)) {
            return McpToolResult.fail("「" + targetPath + "」是文本类文件。文本请改用 overleaf_write_file 写入"
                    + "（与编辑器同通道、可整文件更新），本工具仅用于图片 / PDF 等二进制文件。");
        }

        OverleafWebClient.ProjectTree tree = client.listProjectFiles(projectId);
        if (tree.docs().containsKey(targetPath)) {
            return McpToolResult.fail("项目内已存在同名文本文档「" + targetPath + "」。"
                    + "请更换目标路径，或先在 Overleaf 工作台删除该文档。");
        }
        if (tree.files().containsKey(targetPath)) {
            return McpToolResult.fail("项目内已存在同名二进制文件「" + targetPath + "」。"
                    + "Overleaf 上传接口不支持覆盖：请先在 Overleaf 工作台删除该文件后重新上传，"
                    + "或在 path 参数中指定其他目标路径。");
        }

        byte[] bytes = Files.readAllBytes(localPath);
        client.uploadProjectFile(projectId, targetPath, bytes, false);

        JsonObject payload = new JsonObject();
        payload.addProperty("path", targetPath);
        payload.addProperty("sizeBytes", bytes.length);
        payload.addProperty("note", "已上传（新建文件，父目录自动创建）；工作台与在线协作者数秒内可见。");
        int dot = targetPath.lastIndexOf('.');
        String extension = dot < 0 ? "" : targetPath.substring(dot).toLowerCase(java.util.Locale.ROOT);
        if (Set.of(".png", ".jpg", ".jpeg", ".pdf", ".eps").contains(extension)) {
            payload.addProperty("latexHint",
                    "\\includegraphics[width=0.8\\linewidth]{" + targetPath.substring(0, dot) + "}");
        }
        return McpToolResult.ok(payload.toString());
    }

    /// `overleaf_compile`: triggers a compile and reports the status,
    /// the ≤120-line log tail and optionally the saved PDF path.
    private static McpToolResult compile(OverleafWebClient client, JsonObject arguments)
            throws ToolFailure, OverleafWebException {
        String projectId = resolveProjectId(arguments);
        ensureProjectAccess(client, projectId);
        boolean includePdf = getBool(arguments, "include_pdf", false);

        OverleafWebClient.CompileResult result;
        try {
            result = client.compile(projectId);
        } catch (Exception e) {
            return McpToolResult.fail("编译失败：" + e.getMessage());
        }

        JsonArray outputs = new JsonArray();
        for (OverleafWebClient.CompileOutputFile file : result.outputFiles()) {
            JsonObject entry = new JsonObject();
            entry.addProperty("path", file.path());
            entry.addProperty("type", file.type());
            entry.addProperty("url", file.url());
            outputs.add(entry);
        }

        @Nullable String pdfPath = null;
        if (includePdf && result.isSuccess()) {
            for (OverleafWebClient.CompileOutputFile file : result.outputFiles()) {
                if ("pdf".equals(file.type())) {
                    try {
                        Path temp = Files.createTempFile("ayaka-mcp-compile-", ".pdf");
                        Files.write(temp, client.downloadCompileOutput(file));
                        pdfPath = temp.toAbsolutePath().toString();
                    } catch (Exception e) {
                        pdfPath = "（PDF 取回失败：" + e.getMessage() + "）";
                    }
                    break;
                }
            }
        }

        JsonObject payload = new JsonObject();
        payload.addProperty("projectId", projectId);
        payload.addProperty("status", result.status().isEmpty()
                ? (result.isSuccess() ? "success" : "unknown") : result.status());
        payload.addProperty("success", result.isSuccess());
        payload.add("outputFiles", outputs);
        if (!result.logTail().isEmpty()) {
            payload.addProperty("logTail", result.logTail());
        }
        if (pdfPath != null) {
            payload.addProperty("pdfPath", pdfPath);
        }
        payload.addProperty("note", result.isSuccess()
                ? (includePdf ? "编译成功；PDF 已保存为本机文件（见 pdfPath），可直接用文件工具读取。"
                : "编译成功；如需 PDF，请以 include_pdf=true 重新调用。")
                : "编译失败：请依据日志尾部定位错误并修改后重试；编译失败不会产出 PDF。");
        return McpToolResult.ok(payload.toString());
    }

    /// Builds the shared confirmation text after a successful write.
    private static String writeConfirmation(String path, String action) {
        return action + "：" + path + "\n"
                + "写入与编辑器保存同通道，工作台与在线协作者数秒内可见；语义为整文件替换『最后写入者胜』。"
                + "如需删除或重命名文件，请在 Overleaf 工作台操作（本服务不提供删除工具）。";
    }

    // ------------------------------------------------------------------
    // Shared content prelude
    // ------------------------------------------------------------------

    /// The body of a content tool running with the logged-in user's
    /// web client.
    @FunctionalInterface
    private interface ContentToolBody {

        /// Runs the tool body.
        ///
        /// @param client the web client of the logged-in local user
        /// @throws Exception when the operation fails
        McpToolResult run(OverleafWebClient client) throws Exception;
    }

    /// Runs a content tool body behind the shared prelude: service
    /// running, logged-in local user, auto-provisioned web client; the
    /// prelude failures map to tool results, body failures to
    /// `isError` results carrying the exception message.
    private static McpToolResult withClient(ContentToolBody body) {
        if (!AyakaleafService.probe()) {
            return McpToolResult.fail(SERVICE_OFFLINE_GUIDANCE);
        }
        UserNamespace namespace = UserNamespaceManager.current();
        if (namespace == null) {
            return McpToolResult.fail(LOGIN_GUIDANCE);
        }
        OverleafWebClient client;
        try {
            client = OverleafWebClient.forLocalUser(namespace.userName());
        } catch (OverleafAccountException e) {
            return McpToolResult.fail(e.getMessage());
        }
        try {
            return body.run(client);
        } catch (Exception e) {
            LOG.warning("[AyakaLeaf] an MCP content tool failed", e);
            return McpToolResult.fail(Objects.requireNonNullElse(e.getMessage(), e.toString()));
        }
    }

    /// An internal control-flow exception carrying a user-facing
    /// failure message (guidance or rejection).
    private static final class ToolFailure extends Exception {

        /// Creates the failure with its user-facing message.
        ///
        /// @param message the message surfaced to the agent
        ToolFailure(String message) {
            super(message);
        }
    }

    /// Resolves the target project: the explicit `project_id` (24-hex
    /// validated) or the per-user default project from the namespace;
    /// a missing default yields the guidance error without side
    /// effects (FR-026).
    private static String resolveProjectId(JsonObject arguments) throws ToolFailure {
        String explicit = trimToNull(getString(arguments, "project_id"));
        if (explicit != null) {
            if (!PROJECT_ID_PATTERN.matcher(explicit).matches()) {
                throw new ToolFailure("project_id 必须是 24 位十六进制项目标识"
                        + "（可从 overleaf_context 或 overleaf_list_projects 获取）。");
            }
            return explicit;
        }
        UserNamespace namespace = UserNamespaceManager.current();
        String defaultId = namespace == null ? null : defaultProjectId(namespace);
        if (defaultId != null) {
            return defaultId;
        }
        throw new ToolFailure("未指定 project_id，且设置页尚未选择默认项目。请二选一：\n"
                + "1) 调用 overleaf_context / overleaf_list_projects 查看项目后，"
                + "在启动器「设置 → Ayakaleaf → AI Agent 接入（MCP）→ 默认项目」选择一个默认项目；\n"
                + "2) 在本次调用中显式传入 project_id（24 位十六进制标识）。");
    }

    /// Reads and validates the per-user default project id, or `null`
    /// when unset or invalid.
    private static @Nullable String defaultProjectId(UserNamespace namespace) {
        String id;
        try {
            id = trimToNull(namespace.readText(DEFAULT_PROJECT_FILE).orElse(null));
        } catch (IOException e) {
            LOG.warning("[AyakaLeaf] cannot read the MCP default project file", e);
            return null;
        }
        return id != null && PROJECT_ID_PATTERN.matcher(id).matches() ? id : null;
    }

    /// Verifies the project belongs to the logged-in local user (owned
    /// or collaborated); anything else is rejected (FR-027).
    private static void ensureProjectAccess(OverleafWebClient client, String projectId)
            throws ToolFailure {
        List<OverleafWebClient.ProjectSummary> projects;
        try {
            projects = client.listProjects();
        } catch (Exception e) {
            throw new ToolFailure(e.getMessage());
        }
        for (OverleafWebClient.ProjectSummary project : projects) {
            if (project.id().equalsIgnoreCase(projectId)) {
                return;
            }
        }
        throw new ToolFailure("项目 " + projectId + " 不属于当前本地用户或不存在，"
                + "已拒绝访问（仅可操作本人拥有或协作的项目）。");
    }

    /// Reads and normalizes the required `path` argument.
    private static String requireProjectPath(JsonObject arguments) throws ToolFailure {
        String raw = trimToNull(getString(arguments, "path"));
        String path = raw == null ? null : FolderSyncService.normalizeRelativePath(raw);
        if (path == null) {
            throw new ToolFailure("path 不能为空，且必须是项目内相对路径（如 main.tex）。");
        }
        return path;
    }

    // ------------------------------------------------------------------
    // Zip helpers
    // ------------------------------------------------------------------

    /// One extracted project-zip entry.
    ///
    /// @param content the entry bytes
    /// @param size the entry size reported by the zip directory
    private record ZipFileEntry(byte[] content, long size) {
    }

    /// Finds and reads one entry of a project zip; entry names are
    /// normalized with the same rules as the sync engine.
    ///
    /// @param zipBytes the project zip content
    /// @param entryPath the project-relative entry path
    /// @return the entry, or `null` when absent
    /// @throws IOException when the zip cannot be read
    private static @Nullable ZipFileEntry readZipEntry(byte[] zipBytes, String entryPath)
            throws IOException {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                String name = FolderSyncService.normalizeRelativePath(entry.getName());
                if (name == null || !name.equals(entryPath)) {
                    continue;
                }
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                zip.transferTo(buffer);
                return new ZipFileEntry(buffer.toByteArray(), entry.getSize());
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Argument readers and schema builders
    // ------------------------------------------------------------------

    /// Reads an optional string argument.
    private static @Nullable String getString(JsonObject arguments, String name) {
        if (!arguments.has(name)) {
            return null;
        }
        var element = arguments.get(name);
        return element.isJsonPrimitive() ? element.getAsString() : null;
    }

    /// Reads an integer argument, clamped into `[min, max]`.
    private static int getInt(JsonObject arguments, String name, int fallback, int min, int max) {
        if (!arguments.has(name)) {
            return fallback;
        }
        var element = arguments.get(name);
        if (!element.isJsonPrimitive()) {
            return fallback;
        }
        try {
            int value = element.getAsInt();
            return Math.max(min, Math.min(max, value));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /// Reads a boolean argument.
    private static boolean getBool(JsonObject arguments, String name, boolean fallback) {
        if (!arguments.has(name)) {
            return fallback;
        }
        var element = arguments.get(name);
        return element.isJsonPrimitive() && element.getAsBoolean();
    }

    /// Trims a string to `null` when blank.
    private static @Nullable String trimToNull(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /// Builds the empty object schema.
    private static JsonObject emptySchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.add("properties", new JsonObject());
        return schema;
    }

    /// Builds the `wait_seconds` schema shared by the async service
    /// operations.
    private static JsonObject waitSchema() {
        JsonObject waitSeconds = new JsonObject();
        waitSeconds.addProperty("type", "integer");
        waitSeconds.addProperty("minimum", 0);
        waitSeconds.addProperty("maximum", 600);
        waitSeconds.addProperty("description", "最多等待操作结束的秒数，0 表示立即返回。");
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.add("properties", new JsonObject());
        schema.getAsJsonObject("properties").add("wait_seconds", waitSeconds);
        return schema;
    }

    /// Builds the `ayakaleaf_logs` schema: the container enum and the
    /// tail line count.
    private static JsonObject logsSchema() {
        JsonArray containerEnum = new JsonArray();
        containerEnum.add(ContainerConstants.OVERLEAF_CONTAINER);
        containerEnum.add(ContainerConstants.MONGO_CONTAINER);
        containerEnum.add(ContainerConstants.REDIS_CONTAINER);
        containerEnum.add(ContainerConstants.GIT_BRIDGE_CONTAINER);
        JsonObject container = new JsonObject();
        container.addProperty("type", "string");
        container.add("enum", containerEnum);
        container.addProperty("description", "容器名，默认 overleaf。");
        JsonObject tail = new JsonObject();
        tail.addProperty("type", "integer");
        tail.addProperty("minimum", 1);
        tail.addProperty("maximum", 500);
        tail.addProperty("description", "返回的末尾行数，默认 120。");
        JsonObject properties = new JsonObject();
        properties.add("container", container);
        properties.add("tail", tail);
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.add("properties", properties);
        return schema;
    }

    /// Builds the `project_id` property with its description.
    private static JsonObject projectIdProperty(String description) {
        JsonObject property = new JsonObject();
        property.addProperty("type", "string");
        property.addProperty("description", description);
        return property;
    }

    /// Builds the schema of tools taking only an optional
    /// `project_id`.
    private static JsonObject projectIdOnlySchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject properties = new JsonObject();
        properties.add("project_id", projectIdProperty("可选：24 位十六进制项目标识；省略则作用于默认项目。"));
        schema.add("properties", properties);
        return schema;
    }

    /// Builds the schema of the context tool (one optional
    /// `project_id` with its own description).
    private static JsonObject projectIdOptionalSchema(String description) {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject properties = new JsonObject();
        properties.add("project_id", projectIdProperty(description));
        schema.add("properties", properties);
        return schema;
    }

    /// Builds the `overleaf_read_file` schema.
    private static JsonObject readFileSchema() {
        JsonObject path = new JsonObject();
        path.addProperty("type", "string");
        path.addProperty("description", "项目内相对路径（如 main.tex 或 sections/intro.tex；可先调用 overleaf_list_files）。");
        JsonObject properties = new JsonObject();
        properties.add("project_id", projectIdProperty("可选：24 位十六进制项目标识；省略则作用于默认项目。"));
        properties.add("path", path);
        JsonArray required = new JsonArray();
        required.add("path");
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.add("properties", properties);
        schema.add("required", required);
        return schema;
    }

    /// Builds the `overleaf_write_file` schema.
    private static JsonObject writeFileSchema() {
        JsonObject path = new JsonObject();
        path.addProperty("type", "string");
        path.addProperty("description", "项目内相对路径（如 main.tex 或 new/chapter.tex）。");
        JsonObject content = new JsonObject();
        content.addProperty("type", "string");
        content.addProperty("description", "完整文件内容（整文件替换，不做增量合并）。");
        JsonObject properties = new JsonObject();
        properties.add("project_id", projectIdProperty("可选：24 位十六进制项目标识；省略则作用于默认项目。"));
        properties.add("path", path);
        properties.add("content", content);
        JsonArray required = new JsonArray();
        required.add("path");
        required.add("content");
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.add("properties", properties);
        schema.add("required", required);
        return schema;
    }

    /// Builds the `overleaf_upload_file` schema.
    private static JsonObject uploadFileSchema() {
        JsonObject localPath = new JsonObject();
        localPath.addProperty("type", "string");
        localPath.addProperty("description", "本机文件的绝对路径（如 C:\\Users\\me\\pictures\\plot.png），文件必须存在。");
        JsonObject path = new JsonObject();
        path.addProperty("type", "string");
        path.addProperty("description", "可选：项目内目标相对路径（含文件名，如 figures/plot.png）；省略则使用本机文件的文件名。");
        JsonObject properties = new JsonObject();
        properties.add("project_id", projectIdProperty("可选：24 位十六进制项目标识；省略则作用于默认项目。"));
        properties.add("local_path", localPath);
        properties.add("path", path);
        JsonArray required = new JsonArray();
        required.add("local_path");
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.add("properties", properties);
        schema.add("required", required);
        return schema;
    }

    /// Builds the `overleaf_compile` schema.
    private static JsonObject compileSchema() {
        JsonObject includePdf = new JsonObject();
        includePdf.addProperty("type", "boolean");
        includePdf.addProperty("description", "为 true 且编译成功时取回 PDF 产物并返回本机绝对路径，默认 false。");
        JsonObject properties = new JsonObject();
        properties.add("project_id", projectIdProperty("可选：24 位十六进制项目标识；省略则作用于默认项目。"));
        properties.add("include_pdf", includePdf);
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.add("properties", properties);
        return schema;
    }
}
