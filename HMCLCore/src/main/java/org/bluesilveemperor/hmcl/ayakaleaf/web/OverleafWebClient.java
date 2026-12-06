// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.web;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonParseException;
import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccount;
import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccountException;
import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccountService;
import org.bluesilveemperor.hmcl.ayakaleaf.container.ContainerEngine;
import org.bluesilveemperor.hmcl.ayakaleaf.container.EngineDiscovery;
import org.bluesilveemperor.hmcl.ayakaleaf.container.EngineResult;
import org.bluesilveemperor.hmcl.ayakaleaf.container.NoEngineException;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafService;
import org.bluesilveemperor.hmcl.ayakaleaf.service.ContainerConstants;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The unified Overleaf web client (plan decision R2): the single
/// session-preserving HTTP facade shared by template upload, package
/// import, folder sync, MCP, account administration and Pandoc probing.
///
/// Session semantics (mirroring the reference implementation):
///
/// - the `overleaf.sid` cookie and the per-session CSRF token are held in
///   an [OverleafSession] and reused across operations — the server rate
///   limits `/login` (10 logins / 120s per email), so logging in per
///   operation would fail with 429;
/// - every operation runs through [callWithSession]: when a request
///   answers with a login redirect (30x) or 401/403 the session is
///   invalidated and the operation is retried **once** after a fresh
///   login; a second failure surfaces as `SESSION_INVALID`;
/// - a failed CSRF fetch also invalidates and retries once.
///
/// Project discovery and file trees are read through the mongo container
/// with single-line `mongosh` queries (same channel as the reference
/// implementation), using the line-protocol output markers
/// `AYAKA_PROJECTS:` / `ROOT|DOC|FILE`.
///
/// All methods are blocking; call them on an I/O scheduler, never on the
/// JavaFX application thread. Failures surface as [OverleafWebException]
/// with a user-presentable message that never contains the password or
/// the session cookie.
@NotNullByDefault
public final class OverleafWebClient {

    /// A project summary of the current local user's Overleaf dashboard.
    ///
    /// @param id the 24-hex project ObjectId
    /// @param name the display name
    /// @param lastUpdated the last-updated timestamp (ISO 8601), or `null`
    public record ProjectSummary(String id, String name, @Nullable String lastUpdated) {
    }

    /// A project file tree read through the mongo container.
    ///
    /// Paths are `/`-separated relative paths with the root-folder name
    /// prefix stripped, matching the project-zip entry paths.
    ///
    /// @param rootFolderId the root folder id (the `folder_id` for new uploads)
    /// @param docs relative text-document path → document id (updatable)
    /// @param files relative binary-file path → file id (upload-new only)
    public record ProjectTree(String rootFolderId,
                              @Unmodifiable Map<String, String> docs,
                              @Unmodifiable Map<String, String> files) {
    }

    /// One entry of a compile response's `outputFiles` array.
    ///
    /// @param path the artifact path inside the site
    /// @param url the artifact download URL (site-relative or absolute)
    /// @param type the artifact type (`pdf`, `log`, …)
    public record CompileOutputFile(String path, String url, String type) {
    }

    /// The strong-typed result of one compile invocation.
    ///
    /// @param status the compile status (`success` / `failure` / …)
    /// @param logTail the tail (≤ 120 lines) of the compile log, empty when unavailable
    /// @param outputFiles the artifact list (`output.pdf` / `output.log` on success)
    /// @param clsiServerId the CLSI compile server id, or `null`
    public record CompileResult(String status, String logTail,
                                @Unmodifiable List<CompileOutputFile> outputFiles,
                                @Nullable String clsiServerId) {

        /// Returns whether the compile succeeded (status is `success`).
        public boolean isSuccess() {
            return "success".equalsIgnoreCase(status);
        }
    }

    /// One authenticated JSON `POST` answer for callers that interpret
    /// non-200 statuses themselves (e.g. the admin API's 403 permission
    /// rejection).
    ///
    /// @param status the HTTP status code
    /// @param body the response body, possibly empty
    public record JsonResponse(int status, String body) {
    }

    /// A [ProxySelector] that always answers `Proxy.NO_PROXY`: the web
    /// flows talk to the local service and must not leak into a system
    /// proxy (its loopback bypass list is not trustworthy).
    private static final ProxySelector NO_PROXY_SELECTOR = new ProxySelector() {
        @Override
        public List<Proxy> select(URI uri) {
            return List.of(Proxy.NO_PROXY);
        }

        @Override
        public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
            // Nothing to do: the request itself reports the failure.
        }
    };

    /// The shared HTTP client: never follows redirects (a login redirect
    /// means the session expired and triggers the relogin-once path),
    /// 10s connect timeout, no proxy.
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(10))
            .proxy(NO_PROXY_SELECTOR)
            .build();

    /// The per-request timeout for ordinary flows (login, CSRF, file tree).
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

    /// The timeout for zip uploads: server-side unzip/import can take
    /// seconds (aligns with the reference `projectUploadTimeout`).
    private static final Duration UPLOAD_TIMEOUT = Duration.ofSeconds(120);

    /// The timeout for compile requests (queued compiles, large projects).
    private static final Duration COMPILE_TIMEOUT = Duration.ofSeconds(180);

    /// The timeout for single mongo queries (project list, file tree).
    private static final long MONGO_TIMEOUT_MILLIS = 60_000;

    /// The maximum number of log lines kept in the compile result tail.
    private static final int LOG_TAIL_MAX_LINES = 120;

    /// The mongosh output marker for the project-list query (skips any
    /// mongosh startup banner lines).
    private static final String PROJECTS_MARKER = "AYAKA_PROJECTS:";

    /// Extracts the CSRF token embedded in the login/settings pages.
    private static final Pattern CSRF_TOKEN_PATTERN =
            Pattern.compile("ol-csrfToken\" content=\"([^\"]+)\"");

    /// Validates a 24-hex Overleaf project ObjectId.
    private static final Pattern PROJECT_ID_PATTERN =
            Pattern.compile("^[0-9a-fA-F]{24}$");

    /// The boundary randomness for multipart uploads.
    private static final SecureRandom RANDOM = new SecureRandom();

    /// The session state this client keeps alive.
    private final OverleafSession session;

    /// The lock serializing session (re)establishment, preventing
    /// concurrent double logins that would trip the `/login` rate limit.
    private final Object sessionGate = new Object();

    /// Creates the web client on top of an already-resolved credential.
    ///
    /// @param account the credential bound to one local user; its cached
    ///                session cookie seeds the session
    public OverleafWebClient(OverleafAccount account) {
        this.session = new OverleafSession(account);
    }

    /// Creates the web client for the local user's auto-provisioned
    /// account, creating the server account when this installation has
    /// none yet.
    ///
    /// @param localUserName the local user name, e.g. `alice`
    /// @return the web client bound to the user's credential
    /// @throws OverleafAccountException when the credential cannot be resolved
    public static OverleafWebClient forLocalUser(String localUserName) throws OverleafAccountException {
        return new OverleafWebClient(OverleafAccountService.getOrCreateAccount(localUserName));
    }

    /// Returns the bound account email (safe for logs and mongo queries).
    public String getAccountEmail() {
        return session.accountEmail();
    }

    /// Returns the current `overleaf.sid` cookie, or `null` while logged out.
    public @Nullable String getSessionCookie() {
        return session.sessionCookie();
    }

    /// Drops the cached session; the next operation logs in again.
    public void invalidateSession() {
        session.invalidate();
    }

    /// Establishes the session when needed: logs in when the session
    /// cookie is missing, then fetches the per-session CSRF token. A
    /// failed CSRF fetch invalidates the session and retries once.
    ///
    /// @throws OverleafWebException when the session cannot be established
    public void ensureSession() throws OverleafWebException {
        ensureSession(true);
    }

    /// Uploads a project zip under `projectName` through the server's
    /// import entry point and returns the created project id.
    ///
    /// Flow (mirror of the reference `POST /project/new/upload`):
    /// multipart with the display name in the `name` form field
    /// (`projectName.zip`) and the zip bytes in the `qqfile` file field;
    /// the response carries `{ success, project_id }`.
    ///
    /// @param projectName the project display name; the server appends a
    ///                    sequence number on duplicates
    /// @param zipBytes the project zip content (relative entry paths)
    /// @return the created project id
    /// @throws OverleafWebException on any failure
    public String uploadProjectZip(String projectName, byte[] zipBytes) throws OverleafWebException {
        return callWithSession(true, (sid, csrf) -> {
            String boundary = newBoundary();
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("name", projectName.trim() + ".zip");
            byte[] body = multipart(boundary, fields,
                    "qqfile", "template.zip", "application/zip", zipBytes);
            HttpRequest request = baseRequest("/project/new/upload", UPLOAD_TIMEOUT)
                    .header("Cookie", "overleaf.sid=" + sid)
                    .header("X-CSRF-TOKEN", requireCsrf(csrf))
                    .header("Accept", "application/json")
                    .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                    .build();
            HttpResponse<String> response = send(request);
            requireNotSessionLost(response.statusCode());
            if (response.statusCode() != 200) {
                throw new OverleafWebException(OverleafWebException.Kind.UPLOAD_REJECTED,
                        "服务端拒绝创建项目（HTTP " + response.statusCode() + "），请稍后重试。", null);
            }
            try {
                JsonObject root = JsonParser.parseString(response.body()).getAsJsonObject();
                JsonElement projectId = root.get("project_id");
                if (projectId == null || !projectId.isJsonPrimitive() || projectId.getAsString().isBlank()) {
                    throw new OverleafWebException(OverleafWebException.Kind.SERVICE_NOT_READY,
                            "服务端响应缺少项目标识，创建未完成。", null);
                }
                return projectId.getAsString();
            } catch (JsonParseException | IllegalStateException broken) {
                throw new OverleafWebException(OverleafWebException.Kind.SERVICE_NOT_READY,
                        "服务端响应解析失败，创建结果未知。", broken);
            }
        });
    }

    /// Lists the current local user's Overleaf projects (owned or
    /// collaborated), most-recently-updated first, at most 200.
    ///
    /// Read through the mongo container with a single-line `mongosh`
    /// query filtered by the bound account email.
    ///
    /// @return the project summaries
    /// @throws OverleafWebException when the query or parsing fails
    public List<ProjectSummary> listProjects() throws OverleafWebException {
        String email = session.accountEmail();
        String safeEmail = email.replace("\\", "\\\\").replace("'", "\\'");
        String js =
                "var u=db.getSiblingDB('sharelatex').users.findOne({email:'" + safeEmail + "'},{_id:1});" +
                "if(!u){print('" + PROJECTS_MARKER + "[]')}else{" +
                "print('" + PROJECTS_MARKER + "'+JSON.stringify(db.getSiblingDB('sharelatex').projects.find(" +
                "{$or:[{owner_ref:u._id},{collaberator_refs:u._id}]},{name:1,lastUpdated:1})" +
                ".sort({lastUpdated:-1}).limit(200).toArray().map(function(p){" +
                "return {id:p._id.toString(),name:p.name,lastUpdated:p.lastUpdated?p.lastUpdated.toISOString():null}})))}";
        EngineResult result = engine().exec(ContainerConstants.MONGO_CONTAINER,
                List.of("mongosh", "--quiet", "--eval", js), MONGO_TIMEOUT_MILLIS);
        if (!result.isSuccess()) {
            throw new OverleafWebException(OverleafWebException.Kind.QUERY_FAILED,
                    "查询项目列表失败：" + result.getErrorText().trim(), null);
        }
        for (String rawLine : result.stdout().replace("\r\n", "\n").split("\n")) {
            String line = rawLine.trim();
            if (line.startsWith(PROJECTS_MARKER)) {
                return parseProjects(line.substring(PROJECTS_MARKER.length()));
            }
        }
        throw new OverleafWebException(OverleafWebException.Kind.QUERY_FAILED,
                "查询项目列表失败：mongo 未返回预期结果。", null);
    }

    /// Reads the project file tree through the mongo container.
    ///
    /// @param projectId the 24-hex project id
    /// @return the tree (root folder id, docs, binary files)
    /// @throws OverleafWebException on invalid id, query failure or parse failure
    public ProjectTree listProjectFiles(String projectId) throws OverleafWebException {
        requireProjectId(projectId);
        String walkJs =
                "var p=db.getSiblingDB('sharelatex').projects.findOne({_id:ObjectId('" + projectId + "')},{rootFolder:1});" +
                "if(!p){print('ERR_NOT_FOUND')}else{" +
                "var root=Array.isArray(p.rootFolder)?p.rootFolder[0]:p.rootFolder;" +
                "if(!root){print('ERR_NOT_FOUND')}else{" +
                "print('ROOT\\t'+root._id.toString());" +
                "(function walk(f,pre){" +
                "(f.docs||[]).forEach(function(d){print('DOC\\t'+pre+'\\t'+(d.name||'')+'\\t'+d._id.toString())});" +
                "(f.fileRefs||[]).forEach(function(x){print('FILE\\t'+pre+'\\t'+(x.name||'')+'\\t'+x._id.toString())});" +
                "(f.folders||[]).forEach(function(g){walk(g,pre+(g.name||'')+'/')});" +
                "})(root,'')}}";
        EngineResult result = engine().exec(ContainerConstants.MONGO_CONTAINER,
                List.of("mongosh", "--quiet", "--eval", walkJs), MONGO_TIMEOUT_MILLIS);
        if (!result.isSuccess()) {
            throw new OverleafWebException(OverleafWebException.Kind.QUERY_FAILED,
                    "查询项目文件树失败：" + result.getErrorText().trim(), null);
        }

        String rootFolderId = null;
        Map<String, String> docs = new LinkedHashMap<>();
        Map<String, String> files = new LinkedHashMap<>();
        for (String rawLine : result.stdout().replace("\r\n", "\n").split("\n")) {
            String line = rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] parts = line.split("\t");
            switch (parts[0]) {
                case "ERR_NOT_FOUND" -> throw new OverleafWebException(OverleafWebException.Kind.PROJECT_NOT_FOUND,
                        "项目 " + projectId + " 不存在。", null);
                case "ROOT" -> {
                    if (parts.length >= 2) {
                        rootFolderId = parts[1];
                    }
                }
                case "DOC" -> {
                    if (parts.length >= 4) {
                        putTreePath(docs, parts[1], parts[2], parts[3]);
                    }
                }
                case "FILE" -> {
                    if (parts.length >= 4) {
                        putTreePath(files, parts[1], parts[2], parts[3]);
                    }
                }
                default -> {
                    // Unknown protocol lines (mongosh banners) are skipped.
                }
            }
        }
        if (rootFolderId == null) {
            throw new OverleafWebException(OverleafWebException.Kind.QUERY_FAILED,
                    "项目文件树解析失败（缺少根目录）。", null);
        }
        return new ProjectTree(rootFolderId, java.util.Collections.unmodifiableMap(docs),
                java.util.Collections.unmodifiableMap(files));
    }

    /// Uploads a binary file into the project as a new file entity.
    ///
    /// Flow (mirror of the reference `POST /Project/:id/upload`):
    /// multipart with the real entity name in the `name` form field, the
    /// bytes in the `qqfile` file field (ASCII part name), and the
    /// relative path in `relativePath`; the server creates parent folders
    /// automatically. The `folder_id` query parameter targets the project
    /// root folder, resolved through [listProjectFiles].
    ///
    /// @param projectId the 24-hex project id
    /// @param relativePath the `/`-separated project-relative target path
    /// @param content the file bytes
    /// @param rejectDuplicate when `true`, the target path is pre-checked
    ///                        against the file tree and a duplicate is
    ///                        rejected before the request; the server-side
    ///                        422 duplicate rejection applies either way
    /// @throws OverleafWebException `DUPLICATE_FILE` on name conflicts,
    ///                              `UPLOAD_REJECTED` on other rejections
    public void uploadProjectFile(String projectId, String relativePath, byte[] content,
                                  boolean rejectDuplicate) throws OverleafWebException {
        requireProjectId(projectId);
        String normalized = requireRelativePath(relativePath);
        ProjectTree tree = listProjectFiles(projectId);
        if (rejectDuplicate && (tree.docs().containsKey(normalized) || tree.files().containsKey(normalized))) {
            throw new OverleafWebException(OverleafWebException.Kind.DUPLICATE_FILE,
                    "项目里已存在同名文件 " + normalized + "，上传被拒绝。", null);
        }
        uploadFileToFolder(tree.rootFolderId(), projectId, normalized, content);
    }

    /// Uploads a batch of binary files into the project, resolving the
    /// file tree **once** instead of per file (used by the package
    /// "put into project" flow, which uploads tens of files per run).
    ///
    /// Each file is created as a new file entity through the same upload
    /// endpoint as [uploadProjectFile]; the server-side 422 duplicate
    /// rejection applies, so callers resolve same-name conflicts before
    /// invoking this method.
    ///
    /// @param projectId the 24-hex project id
    /// @param files the project-relative target path → file bytes, in
    ///              upload order
    /// @throws OverleafWebException on transport, tree or upload failures
    public void uploadProjectFiles(String projectId, Map<String, byte[]> files) throws OverleafWebException {
        requireProjectId(projectId);
        if (files.isEmpty()) {
            return;
        }
        ProjectTree tree = listProjectFiles(projectId);
        for (Map.Entry<String, byte[]> file : files.entrySet()) {
            uploadFileToFolder(tree.rootFolderId(), projectId, requireRelativePath(file.getKey()),
                    file.getValue());
        }
    }

    /// Downloads the project zip raw bytes through the session channel.
    ///
    /// @param projectId the 24-hex project id
    /// @return the zip content
    /// @throws OverleafWebException on transport or server failures
    public byte[] downloadProjectZip(String projectId) throws OverleafWebException {
        requireProjectId(projectId);
        return callWithSession(false, (sid, csrf) -> {
            HttpRequest request = baseRequest("/Project/" + projectId + "/download/zip", REQUEST_TIMEOUT)
                    .header("Cookie", "overleaf.sid=" + sid)
                    .header("Accept", "application/zip")
                    .GET().build();
            HttpResponse<byte[]> response = HTTP.send(request, HttpResponse.BodyHandlers.ofByteArray());
            requireNotSessionLost(response.statusCode());
            if (response.statusCode() != 200) {
                throw new OverleafWebException(OverleafWebException.Kind.SERVICE_NOT_READY,
                        "下载项目内容失败：服务端返回 HTTP " + response.statusCode() + "。", null);
            }
            return response.body();
        });
    }

    /// Triggers a synchronous compile of the project and returns the
    /// strong-typed result with the log tail (≤ 120 lines).
    ///
    /// Flow (mirror of the reference `POST /project/:id/compile`): an
    /// empty JSON body with the session cookie and `X-CSRF-TOKEN`, a
    /// 180-second budget, then the log artifact is fetched for its tail.
    /// A failed log fetch only degrades `logTail` to empty.
    ///
    /// @param projectId the 24-hex project id
    /// @return the compile result
    /// @throws OverleafWebException on transport or server failures
    public CompileResult compile(String projectId) throws OverleafWebException {
        requireProjectId(projectId);
        record RawCompile(String status, List<CompileOutputFile> outputFiles, @Nullable String clsiServerId) {
        }
        RawCompile raw = callWithSession(true, (sid, csrf) -> {
            HttpRequest request = baseRequest("/project/" + projectId + "/compile", COMPILE_TIMEOUT)
                    .header("Cookie", "overleaf.sid=" + sid)
                    .header("X-CSRF-TOKEN", requireCsrf(csrf))
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{}", StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = send(request);
            requireNotSessionLost(response.statusCode());
            if (response.statusCode() != 200) {
                throw new OverleafWebException(OverleafWebException.Kind.SERVICE_NOT_READY,
                        "编译请求失败：服务端返回 HTTP " + response.statusCode() + "。", null);
            }
            try {
                JsonObject root = JsonParser.parseString(response.body()).getAsJsonObject();
                String status = stringMember(root, "status");
                List<CompileOutputFile> outputs = new ArrayList<>();
                JsonElement outputFiles = root.get("outputFiles");
                if (outputFiles != null && outputFiles.isJsonArray()) {
                    for (JsonElement item : outputFiles.getAsJsonArray()) {
                        if (item.isJsonObject()) {
                            JsonObject file = item.getAsJsonObject();
                            outputs.add(new CompileOutputFile(
                                    stringMember(file, "path"), stringMember(file, "url"),
                                    stringMember(file, "type")));
                        }
                    }
                }
                JsonElement clsi = root.get("clsiServerId");
                return new RawCompile(status, List.copyOf(outputs),
                        clsi != null && clsi.isJsonPrimitive() ? clsi.getAsString() : null);
            } catch (JsonParseException | IllegalStateException broken) {
                throw new OverleafWebException(OverleafWebException.Kind.SERVICE_NOT_READY,
                        "编译响应解析失败：服务端返回内容无法识别。", broken);
            }
        });

        String logTail = "";
        for (CompileOutputFile output : raw.outputFiles()) {
            if ("log".equalsIgnoreCase(output.type())) {
                logTail = readLogTail(output);
                break;
            }
        }
        return new CompileResult(raw.status(), logTail, raw.outputFiles(), raw.clsiServerId());
    }

    /// Downloads one compile artifact (e.g. the PDF output) as raw bytes.
    ///
    /// @param file the artifact entry of a [CompileResult]
    /// @return the artifact bytes
    /// @throws OverleafWebException on transport or server failures
    public byte[] downloadCompileOutput(CompileOutputFile file) throws OverleafWebException {
        return callWithSession(false, (sid, csrf) -> {
            HttpRequest request = HttpRequest.newBuilder(URI.create(absoluteUrl(file.url())))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Cookie", "overleaf.sid=" + sid)
                    .GET().build();
            HttpResponse<byte[]> response = HTTP.send(request, HttpResponse.BodyHandlers.ofByteArray());
            requireNotSessionLost(response.statusCode());
            if (response.statusCode() != 200) {
                throw new OverleafWebException(OverleafWebException.Kind.SERVICE_NOT_READY,
                        "下载编译产物失败：服务端返回 HTTP " + response.statusCode() + "。", null);
            }
            return response.body();
        });
    }

    /// Performs an authenticated JSON `POST` against the local service
    /// with the session cookie and the per-session CSRF token, retrying
    /// exactly once with a fresh login on a lost session.
    ///
    /// Unlike the typed flows, non-2xx statuses other than
    /// `301/302/303/307/401` (session lost) are returned to the caller
    /// for interpretation — e.g. the admin endpoints answer 403
    /// "forbidden" while the session itself stays valid.
    ///
    /// @param path the site-relative path
    /// @param jsonBody the JSON request body
    /// @return the raw status/body answer
    /// @throws OverleafWebException on transport failures or when the
    ///         session cannot be re-established
    public JsonResponse postJson(String path, String jsonBody) throws OverleafWebException {
        return callWithSession(true, (sid, csrf) -> {
            HttpRequest request = baseRequest(path, REQUEST_TIMEOUT)
                    .header("Cookie", "overleaf.sid=" + sid)
                    .header("X-CSRF-TOKEN", requireCsrf(csrf))
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = send(request);
            int status = response.statusCode();
            if (status == 301 || status == 302 || status == 303 || status == 307 || status == 401) {
                throw new SessionLostException();
            }
            return new JsonResponse(status, response.body());
        });
    }

    /// Probes the in-container Pandoc installation: `pandoc --version`
    /// inside the Overleaf container, 15-second budget.
    ///
    /// @return the first version line (e.g. `pandoc 3.x`), or `null` when
    ///         Pandoc is absent or the engine is unavailable
    public @Nullable String probePandoc() {
        try {
            EngineResult result = engine().exec(ContainerConstants.OVERLEAF_CONTAINER,
                    List.of("pandoc", "--version"), 15_000);
            if (!result.isSuccess() || result.stdout().isBlank()) {
                return null;
            }
            String firstLine = result.stdout().split("\n", 2)[0].trim();
            return firstLine.isEmpty() ? null : firstLine;
        } catch (OverleafWebException unavailable) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Session handling
    // ------------------------------------------------------------------

    /// An operation executed with an established session; `csrf` is
    /// `null` for session-only operations.
    @FunctionalInterface
    private interface SessionOperation<T> {
        T apply(String sid, @Nullable String csrf)
                throws OverleafWebException, SessionLostException, IOException, InterruptedException;
    }

    /// Internal control-flow signal: the request saw a login redirect
    /// (30x) or 401/403, so the session is stale.
    private static final class SessionLostException extends Exception {
    }

    /// Runs `operation` with an established session, retrying exactly
    /// once with a fresh login when the operation signals a lost session.
    private <T> T callWithSession(boolean needCsrf, SessionOperation<T> operation)
            throws OverleafWebException {
        for (int attempt = 0; ; attempt++) {
            OverleafSession.State state = ensureSession(needCsrf);
            try {
                return operation.apply(state.sid(), state.csrf());
            } catch (SessionLostException lost) {
                if (attempt > 0) {
                    throw new OverleafWebException(OverleafWebException.Kind.SESSION_INVALID,
                            "会话失效且自动重登后仍失败，请重启服务后重试。", null);
                }
                session.invalidate();
            } catch (IOException transport) {
                throw new OverleafWebException(OverleafWebException.Kind.SERVICE_UNAVAILABLE,
                        "无法连接 Ayakaleaf 服务：" + transport.getMessage(), transport);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new OverleafWebException(OverleafWebException.Kind.SERVICE_UNAVAILABLE,
                        "请求被中断。", interrupted);
            }
        }
    }

    /// Establishes the session: logs in when the cookie is missing, then
    /// (optionally) fetches the per-session CSRF token; a failed CSRF
    /// fetch invalidates the session and retries once.
    private OverleafSession.State ensureSession(boolean needCsrf) throws OverleafWebException {
        synchronized (sessionGate) {
            for (int attempt = 0; ; attempt++) {
                OverleafSession.State state = session.currentState();
                if (state.sid() == null) {
                    session.updateSid(login(state.email(), state.password()));
                    state = session.currentState();
                }
                if (!needCsrf) {
                    return state;
                }
                if (state.csrf() != null) {
                    return state;
                }
                String csrf = fetchSessionCsrf(state.sid());
                if (csrf != null) {
                    session.updateCsrf(csrf);
                    return session.currentState();
                }
                if (attempt > 0) {
                    throw new OverleafWebException(OverleafWebException.Kind.SESSION_INVALID,
                            "获取会话令牌失败：服务未就绪或会话已失效，请重启服务后重试。", null);
                }
                session.invalidate();
            }
        }
    }

    /// Logs the credential in and returns the fresh `overleaf.sid` value.
    private String login(String email, String password) throws OverleafWebException {
        String loginCsrf = fetchLoginCsrfToken();
        HttpRequest request = baseRequest("/login", REQUEST_TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Cookie", "ol-csrfToken=" + loginCsrf)
                .POST(HttpRequest.BodyPublishers.ofString(formEncode(Map.of(
                        "email", email,
                        "password", password)), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = send(request);
        if (response.statusCode() != 200 && response.statusCode() != 302) {
            throw new OverleafWebException(OverleafWebException.Kind.LOGIN_REJECTED,
                    "登录 Overleaf 账号失败（HTTP " + response.statusCode() + "）。", null);
        }
        for (String cookie : response.headers().allValues("Set-Cookie")) {
            if (cookie.startsWith("overleaf.sid=")) {
                return cookie.substring("overleaf.sid=".length()).split(";", 2)[0].trim();
            }
        }
        throw new OverleafWebException(OverleafWebException.Kind.LOGIN_REJECTED,
                "登录 Overleaf 账号失败：服务端未颁发会话。", null);
    }

    /// Fetches `/login` and extracts the login-page CSRF token.
    private String fetchLoginCsrfToken() throws OverleafWebException {
        HttpRequest request = baseRequest("/login", REQUEST_TIMEOUT).GET().build();
        HttpResponse<String> response = send(request);
        if (response.statusCode() != 200) {
            throw new OverleafWebException(OverleafWebException.Kind.SERVICE_NOT_READY,
                    "Ayakaleaf 服务尚未就绪（HTTP " + response.statusCode() + "）。", null);
        }
        return extractCsrfToken(response.body());
    }

    /// Fetches `/user/settings` with the session cookie and extracts the
    /// per-session CSRF token; a non-200 answer returns `null` (the
    /// caller invalidates and retries once).
    private @Nullable String fetchSessionCsrf(String sid) throws OverleafWebException {
        HttpRequest request = baseRequest("/user/settings", REQUEST_TIMEOUT)
                .header("Cookie", "overleaf.sid=" + sid)
                .header("Accept", "text/html")
                .GET().build();
        HttpResponse<String> response = send(request);
        if (response.statusCode() != 200) {
            return null;
        }
        return extractCsrfToken(response.body());
    }

    /// Extracts the CSRF token from a page body.
    private String extractCsrfToken(String body) throws OverleafWebException {
        Matcher matcher = CSRF_TOKEN_PATTERN.matcher(body);
        if (!matcher.find()) {
            throw new OverleafWebException(OverleafWebException.Kind.SERVICE_NOT_READY,
                    "Ayakaleaf 服务尚未就绪（页面缺少会话令牌）。", null);
        }
        return matcher.group(1);
    }

    // ------------------------------------------------------------------
    // Upload helpers
    // ------------------------------------------------------------------

    /// Performs the multipart file upload against the project's upload
    /// endpoint; maps the server-side duplicate rejection to a typed error.
    private void uploadFileToFolder(String rootFolderId, String projectId, String relativePath,
                                    byte[] content) throws OverleafWebException {
        String fileName = fileNameOf(relativePath);
        String directory = directoryOf(relativePath);
        callWithSession(true, (sid, csrf) -> {
            String boundary = newBoundary();
            Map<String, String> fields = new LinkedHashMap<>();
            // The server takes the entity name from the form field, not
            // the multipart part name; the ASCII part name avoids
            // Content-Disposition encoding pitfalls for non-ASCII names.
            fields.put("name", fileName);
            if (!directory.isEmpty()) {
                fields.put("relativePath", directory + "/" + fileName);
            }
            byte[] body = multipart(boundary, fields,
                    "qqfile", "file" + extensionOf(fileName), "application/octet-stream", content);
            HttpRequest request = baseRequest("/Project/" + projectId + "/upload?folder_id=" + rootFolderId,
                            UPLOAD_TIMEOUT)
                    .header("Cookie", "overleaf.sid=" + sid)
                    .header("X-CSRF-TOKEN", requireCsrf(csrf))
                    .header("Accept", "application/json")
                    .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                    .build();
            HttpResponse<String> response = send(request);
            requireNotSessionLost(response.statusCode());
            int status = response.statusCode();
            if (status == 422 && response.body().toLowerCase(Locale.ROOT).contains("duplicate")) {
                throw new OverleafWebException(OverleafWebException.Kind.DUPLICATE_FILE,
                        "项目里已存在同名文件，上传被拒绝（可能已被其他协作者创建）。", null);
            }
            if (status != 200) {
                throw new OverleafWebException(OverleafWebException.Kind.UPLOAD_REJECTED,
                        "上传文件失败：服务端返回 HTTP " + status + "。", null);
            }
            return null;
        });
    }

    /// Builds a `multipart/form-data` body with plain form fields and one
    /// file part.
    private static byte[] multipart(String boundary, Map<String, String> fields,
                                    String fileFieldName, String filePartName,
                                    String fileContentType, byte[] fileBytes) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Map.Entry<String, String> field : fields.entrySet()) {
            out.writeBytes(("--" + boundary + "\r\n"
                    + "Content-Disposition: form-data; name=\"" + field.getKey() + "\"\r\n\r\n"
                    + field.getValue() + "\r\n").getBytes(StandardCharsets.UTF_8));
        }
        out.writeBytes(("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"" + fileFieldName
                + "\"; filename=\"" + filePartName + "\"\r\n"
                + "Content-Type: " + fileContentType + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.writeBytes(fileBytes);
        out.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return out.toByteArray();
    }

    /// Generates a random multipart boundary.
    private static String newBoundary() {
        StringBuilder boundary = new StringBuilder("----AyakaBoundary");
        for (int i = 0; i < 16; i++) {
            boundary.append(String.format("%02x", RANDOM.nextInt(256)));
        }
        return boundary.toString();
    }

    // ------------------------------------------------------------------
    // Compile output helpers
    // ------------------------------------------------------------------

    /// Downloads the log artifact and keeps at most [LOG_TAIL_MAX_LINES]
    /// lines; failures degrade to an empty tail.
    private String readLogTail(CompileOutputFile logFile) {
        try {
            byte[] bytes = downloadCompileOutput(logFile);
            String text = new String(bytes, StandardCharsets.UTF_8).replace("\r\n", "\n");
            String[] lines = text.split("\n", -1);
            if (lines.length > LOG_TAIL_MAX_LINES) {
                return String.join("\n", java.util.Arrays.asList(lines)
                        .subList(lines.length - LOG_TAIL_MAX_LINES, lines.length));
            }
            return text;
        } catch (OverleafWebException failure) {
            LOG.warning("[AyakaLeaf] failed to read the compile log tail; continuing without it", failure);
            return "";
        }
    }

    /// Resolves a compile-artifact URL against the service base URL.
    private static String absoluteUrl(String relativeUrl) {
        if (relativeUrl.startsWith("http://") || relativeUrl.startsWith("https://")) {
            return relativeUrl;
        }
        return AyakaleafService.baseUrl()
                + (relativeUrl.startsWith("/") ? relativeUrl : "/" + relativeUrl);
    }

    // ------------------------------------------------------------------
    // Mongo helpers
    // ------------------------------------------------------------------

    /// Parses the project-list JSON payload.
    private static List<ProjectSummary> parseProjects(String json) throws OverleafWebException {
        List<ProjectSummary> list = new ArrayList<>();
        try {
            JsonElement root = JsonParser.parseString(json);
            if (!root.isJsonArray()) {
                return list;
            }
            for (JsonElement item : root.getAsJsonArray()) {
                if (!item.isJsonObject()) {
                    continue;
                }
                JsonObject object = item.getAsJsonObject();
                JsonElement id = object.get("id");
                if (id == null || !id.isJsonPrimitive() || id.getAsString().isBlank()) {
                    continue;
                }
                JsonElement name = object.get("name");
                JsonElement updated = object.get("lastUpdated");
                list.add(new ProjectSummary(id.getAsString(),
                        name != null && name.isJsonPrimitive() ? name.getAsString() : "(未命名项目)",
                        updated != null && updated.isJsonPrimitive() ? updated.getAsString() : null));
            }
            return list;
        } catch (JsonParseException | IllegalStateException broken) {
            throw new OverleafWebException(OverleafWebException.Kind.QUERY_FAILED,
                    "查询项目列表失败：解析结果失败。", broken);
        }
    }

    /// Inserts one tree-protocol entry into `target` after path building
    /// and normalization; malformed entries are skipped.
    private static void putTreePath(Map<String, String> target, String directory, String name, String entityId) {
        if (name.isEmpty()) {
            return;
        }
        String combined = directory.isEmpty() ? name : directory + "/" + name;
        String normalized = normalizeRelativePath(combined);
        if (normalized != null) {
            target.put(normalized, entityId);
        }
    }

    /// Resolves the container engine, mapping the discovery failure to a
    /// typed error.
    private static ContainerEngine engine() throws OverleafWebException {
        try {
            return EngineDiscovery.findEngine();
        } catch (NoEngineException missing) {
            throw new OverleafWebException(OverleafWebException.Kind.ENGINE_UNAVAILABLE,
                    "未找到可用的容器引擎：" + missing.getMessage(), missing);
        }
    }

    // ------------------------------------------------------------------
    // HTTP helpers
    // ------------------------------------------------------------------

    /// Builds a request builder against the local service base URL.
    private static HttpRequest.Builder baseRequest(String path, Duration timeout) {
        return HttpRequest.newBuilder(URI.create(AyakaleafService.baseUrl() + path))
                .timeout(timeout)
                .header("User-Agent", "AyakaLeafLauncher");
    }

    /// Sends the request and returns the string body response, translating
    /// connect/read failures into `SERVICE_UNAVAILABLE`.
    private static HttpResponse<String> send(HttpRequest request) throws OverleafWebException {
        try {
            return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException transport) {
            throw new OverleafWebException(OverleafWebException.Kind.SERVICE_UNAVAILABLE,
                    "无法连接 Ayakaleaf 服务：" + transport.getMessage(), transport);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new OverleafWebException(OverleafWebException.Kind.SERVICE_UNAVAILABLE,
                    "请求被中断。", interrupted);
        }
    }

    /// Throws [SessionLostException] when the status means "not logged in".
    private static void requireNotSessionLost(int status) throws SessionLostException {
        if (status == 301 || status == 302 || status == 303 || status == 307
                || status == 401 || status == 403) {
            throw new SessionLostException();
        }
    }

    /// Encodes a form body from the given fields.
    private static String formEncode(Map<String, String> fields) {
        StringBuilder body = new StringBuilder();
        for (Map.Entry<String, String> entry : fields.entrySet()) {
            if (body.length() > 0) {
                body.append('&');
            }
            body.append(java.net.URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                    .append('=')
                    .append(java.net.URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
        }
        return body.toString();
    }

    /// Reads a string member of a JSON object, defaulting to empty.
    private static String stringMember(JsonObject object, String member) {
        JsonElement value = object.get(member);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }

    // ------------------------------------------------------------------
    // Path helpers
    // ------------------------------------------------------------------

    /// Validates a 24-hex project id.
    private static void requireProjectId(String projectId) throws OverleafWebException {
        if (!PROJECT_ID_PATTERN.matcher(projectId).matches()) {
            throw new OverleafWebException(OverleafWebException.Kind.INVALID_PROJECT_ID,
                    "project_id 必须是 24 位十六进制项目标识。", null);
        }
    }

    /// Requires a normalizable `/`-separated relative path.
    private static String requireRelativePath(String raw) throws OverleafWebException {
        String normalized = normalizeRelativePath(raw);
        if (normalized == null) {
            throw new OverleafWebException(OverleafWebException.Kind.UPLOAD_REJECTED,
                    "非法的项目相对路径：" + raw, null);
        }
        return normalized;
    }

    /// Normalizes a project-relative path: `/` separators, trimmed
    /// segments; `.`/`..` segments or empty results are rejected.
    private static @Nullable String normalizeRelativePath(String raw) {
        if (raw.isBlank()) {
            return null;
        }
        List<String> segments = new ArrayList<>();
        for (String segment : raw.replace('\\', '/').split("/")) {
            String trimmed = segment.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.equals(".") || trimmed.equals("..")) {
                return null;
            }
            segments.add(trimmed);
        }
        return segments.isEmpty() ? null : String.join("/", segments);
    }

    /// Returns the file name of a normalized relative path.
    private static String fileNameOf(String relativePath) {
        int slash = relativePath.lastIndexOf('/');
        return slash < 0 ? relativePath : relativePath.substring(slash + 1);
    }

    /// Returns the directory prefix of a normalized relative path, empty
    /// for root-level files.
    private static String directoryOf(String relativePath) {
        int slash = relativePath.lastIndexOf('/');
        return slash < 0 ? "" : relativePath.substring(0, slash);
    }

    /// Returns the extension (with dot) of a file name, empty when none.
    private static String extensionOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot < 0 ? "" : fileName.substring(dot);
    }

    /// Returns the non-null CSRF token for authenticated mutating calls.
    private static String requireCsrf(@Nullable String csrf) throws OverleafWebException {
        if (csrf == null) {
            throw new OverleafWebException(OverleafWebException.Kind.SESSION_INVALID,
                    "会话令牌缺失，请重试。", null);
        }
        return csrf;
    }
}
