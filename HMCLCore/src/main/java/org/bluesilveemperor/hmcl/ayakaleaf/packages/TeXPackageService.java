// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.packages;

import com.google.gson.JsonArray;
import org.bluesilveemperor.hmcl.ayakaleaf.container.ContainerEngine;
import org.bluesilveemperor.hmcl.ayakaleaf.container.EngineDiscovery;
import org.bluesilveemperor.hmcl.ayakaleaf.container.EngineResult;
import org.bluesilveemperor.hmcl.ayakaleaf.container.NoEngineException;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafException;
import org.bluesilveemperor.hmcl.ayakaleaf.service.CancelToken;
import org.bluesilveemperor.hmcl.ayakaleaf.service.ContainerConstants;
import org.bluesilveemperor.hmcl.ayakaleaf.web.OverleafWebClient;
import org.bluesilveemperor.hmcl.ayakaleaf.web.OverleafWebException;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// TeX Live package management (US2): search, install, remove and
/// "put into project", all through `tlmgr` executed inside the overleaf
/// container via the unified container-engine channel (never a raw docker
/// socket, never a shell on the user's machine).
///
/// Behavioral contract (mirroring the reference `PackageManagerService`):
///
/// - search matches names **and** descriptions (`tlmgr search --global
///   --keyword`), annotates the installed state, and caps the result at
///   [SEARCH_LIMIT] entries (the page hints at refining the keyword);
/// - install is idempotent: an interrupted install keeps the already
///   downloaded parts in the container's `tlmgr` staging area, so a retry
///   resumes (FR-007); the exit code is double-checked against a
///   per-package installed-state probe;
/// - remove refuses collection-level entries (`Collection`/`Scheme`),
///   which would tear out auto-installed dependencies (FR-006);
/// - network failures are described with a Chinese reason (FR-007).
///
/// "Put into project" (FR-008/FR-009, first landing per the PCL draft
/// spec): the package's run-files manifest is extracted from the
/// container (`tlmgr info --list`), classified (LaTeX inputs and fonts
/// are copied flattened into the project root; the doc tree, README
/// files, executables and `.fmt` files are excluded with reasons), a
/// missing package is silently installed first, and same-name conflicts
/// are resolved **all-or-nothing**: after an explicit user confirmation
/// the conflicting root-level entities are removed through the mongo
/// channel, then every file is copied out of the container (plan
/// decision R4 `cp` channel) and uploaded through the web session; a
/// cancelled confirmation writes nothing at all.
///
/// All methods are <b>blocking</b>; call them on an I/O scheduler, never
/// on the JavaFX application thread.
@NotNullByDefault
public final class TeXPackageService {

    private TeXPackageService() {
    }

    /// The result of one install/remove operation; on failure [output]
    /// keeps the raw `tlmgr` output for display and troubleshooting.
    ///
    /// @param success whether the operation succeeded
    /// @param output the raw operation output, possibly prefixed with a Chinese reason
    public record OperationResult(boolean success, String output) {

        /// Creates a successful result.
        public static OperationResult ok(String output) {
            return new OperationResult(true, output);
        }

        /// Creates a failed result.
        public static OperationResult fail(String output) {
            return new OperationResult(false, output);
        }
    }

    /// The search result cap: the page renders at most this many entries
    /// and hints at refining the keyword beyond it (FR-005).
    public static final int SEARCH_LIMIT = 60;

    /// `tlmgr` talks to CTAN directly and can be slow: search and install
    /// get generous budgets (same values as the reference).
    private static final long TLMGR_VERSION_TIMEOUT_MILLIS = 30_000;
    private static final long INSTALLED_LIST_TIMEOUT_MILLIS = 60_000;
    private static final long SEARCH_TIMEOUT_MILLIS = 120_000;
    private static final long INSTALL_TIMEOUT_MILLIS = 30 * 60_000L;
    private static final long MANIFEST_TIMEOUT_MILLIS = 120_000;
    private static final long KPSEWHICH_TIMEOUT_MILLIS = 30_000;

    /// The budget of one container-file extraction and one single mongo query.
    private static final long COPY_TIMEOUT_MILLIS = 60_000;
    private static final long MONGO_TIMEOUT_MILLIS = 60_000;

    /// The fallback TeX Live dist root when `kpsewhich` cannot be probed.
    private static final String DEFAULT_TEXMF_DIST = "/usr/local/texlive/texmf-dist";

    /// Validates a 24-hex Overleaf project ObjectId before it is embedded
    /// into a mongo query.
    private static final Pattern PROJECT_ID_PATTERN = Pattern.compile("^[0-9a-fA-F]{24}$");

    /// The font extensions that follow a package into the project (FR-008).
    private static final Set<String> FONT_EXTENSIONS = Set.of(".tfm", ".vf", ".otf", ".ttf");

    /// The script/executable extensions that never go into a project.
    private static final Set<String> EXECUTABLE_EXTENSIONS = Set.of(
            ".sh", ".pl", ".py", ".lua", ".rb", ".tcl", ".jar", ".exe", ".bat", ".cmd", ".com");

    /// Returns whether the overleaf container can execute `tlmgr` (the
    /// service is running and the image ships TeX Live).
    ///
    /// @return whether `tlmgr` answers a version probe
    public static boolean isAvailable() {
        try {
            EngineResult result = engine().exec(ContainerConstants.OVERLEAF_CONTAINER,
                    List.of("tlmgr", "--version"), TLMGR_VERSION_TIMEOUT_MILLIS);
            return result.isSuccess() && result.stdout().contains("tlmgr");
        } catch (NoEngineException missing) {
            return false;
        }
    }

    /// Searches packages by keyword (name and description both match),
    /// annotating the installed state; an empty keyword returns the
    /// installed packages only (FR-005).
    ///
    /// @param keyword the keyword, trimmed; empty means "installed list"
    /// @param limit the maximum number of results
    /// @return the matching packages, most-relevant first, capped at `limit`
    /// @throws NoEngineException when no container engine is available
    /// @throws AyakaleafException when the installed list cannot be read
    public static List<TeXPackage> search(String keyword, int limit)
            throws NoEngineException, AyakaleafException {
        String trimmed = keyword.trim();
        Set<String> installed = new LinkedHashSet<>(installedNames());
        if (trimmed.isEmpty()) {
            List<TeXPackage> result = new ArrayList<>();
            for (String name : installed) {
                if (result.size() >= limit) {
                    break;
                }
                result.add(new TeXPackage(name, "", true, categoryOf(name)));
            }
            return result;
        }
        EngineResult search = engine().exec(ContainerConstants.OVERLEAF_CONTAINER,
                List.of("tlmgr", "search", "--global", "--keyword", trimmed), SEARCH_TIMEOUT_MILLIS);
        if (!search.isSuccess()) {
            // Keywords with unusual characters or an unreachable CTAN
            // mirror degrade to an exact-name lookup, like the reference.
            TeXPackage exact = getInfo(trimmed, installed);
            return exact == null ? List.of() : List.of(exact);
        }
        List<TeXPackage> parsed = parseSearchOutput(search.stdout(), installed);
        return parsed.size() > limit ? new ArrayList<>(parsed.subList(0, limit)) : parsed;
    }

    /// Installs one or more packages (`tlmgr` pulls in dependencies
    /// automatically); progress receives the raw `tlmgr` progress lines.
    ///
    /// An interrupted install keeps its downloaded parts in the container
    /// staging area, so re-invoking this method resumes (FR-007). The
    /// exit code is double-checked against a per-package installed probe.
    ///
    /// @param names the package names, blanks removed, de-duplicated
    /// @param progress receives progress text, `null` for none
    /// @return the operation result with the raw `tlmgr` output
    /// @throws NoEngineException when no container engine is available
    public static OperationResult install(List<String> names, @Nullable Consumer<String> progress)
            throws NoEngineException {
        Set<String> unique = new LinkedHashSet<>();
        for (String name : names) {
            String trimmed = name.trim();
            if (!trimmed.isEmpty()) {
                unique.add(trimmed);
            }
        }
        if (unique.isEmpty()) {
            return OperationResult.ok("没有需要安装的宏包");
        }
        List<String> command = new ArrayList<>();
        command.add("tlmgr");
        command.add("install");
        command.addAll(unique);
        EngineResult result = engine().exec(ContainerConstants.OVERLEAF_CONTAINER,
                command, INSTALL_TIMEOUT_MILLIS);
        reportProgress(progress, result);

        // Exit code plus installed-state re-probe, like the reference.
        List<String> missing = new ArrayList<>();
        for (String name : unique) {
            if (!isInstalled(name)) {
                missing.add(name);
            }
        }
        boolean ok = result.isSuccess() && missing.isEmpty();
        String detail = outputOf(result);
        if (!missing.isEmpty()) {
            detail = detail + "\n未确认安装：" + String.join(", ", missing);
        }
        if (!ok) {
            detail = describeFailure(detail);
        }
        return new OperationResult(ok, detail.trim());
    }

    /// Removes one package; collection-level entries (`Collection` /
    /// `Scheme`) are refused because removing them would tear out
    /// auto-installed dependencies (FR-006).
    ///
    /// @param name the package name
    /// @param progress receives progress text, `null` for none
    /// @return the operation result with the raw `tlmgr` output
    /// @throws NoEngineException when no container engine is available
    /// @throws AyakaleafException when the package cannot be resolved
    public static OperationResult remove(String name, @Nullable Consumer<String> progress)
            throws NoEngineException, AyakaleafException {
        String trimmed = name.trim();
        if (trimmed.isEmpty()) {
            return OperationResult.fail("宏包名为空");
        }
        Set<String> installed = new LinkedHashSet<>(installedNames());
        TeXPackage info = getInfo(trimmed, installed);
        if (info == null) {
            return OperationResult.fail("镜像内没有名为 " + trimmed + " 的宏包");
        }
        if (info.isCollection()) {
            return OperationResult.fail(trimmed + " 是集合（" + info.category() + "），不支持单独卸载");
        }
        EngineResult result = engine().exec(ContainerConstants.OVERLEAF_CONTAINER,
                List.of("tlmgr", "remove", trimmed), INSTALL_TIMEOUT_MILLIS);
        reportProgress(progress, result);

        boolean stillThere = isInstalled(trimmed);
        boolean ok = result.isSuccess() && !stillThere;
        String detail = outputOf(result);
        if (!ok) {
            detail = describeFailure(detail);
        }
        return new OperationResult(ok, detail.trim());
    }

    /// Returns whether a single package is installed (the exit code of
    /// `tlmgr info --only-installed` is the verdict).
    ///
    /// @param name the package name
    /// @return whether the package is installed
    /// @throws NoEngineException when no container engine is available
    public static boolean isInstalled(String name) throws NoEngineException {
        EngineResult result = engine().exec(ContainerConstants.OVERLEAF_CONTAINER,
                List.of("tlmgr", "info", "--only-installed", name.trim()),
                TLMGR_VERSION_TIMEOUT_MILLIS);
        return result.isSuccess() && result.stdout().contains("package:");
    }

    /// Returns the installed package names, sorted case-insensitively.
    ///
    /// @return the sorted name list
    /// @throws NoEngineException when no container engine is available
    /// @throws AyakaleafException when `tlmgr` fails to answer
    public static List<String> installedNames() throws NoEngineException, AyakaleafException {
        EngineResult result = engine().exec(ContainerConstants.OVERLEAF_CONTAINER,
                List.of("tlmgr", "info", "--only-installed", "--data", "name"),
                INSTALLED_LIST_TIMEOUT_MILLIS);
        if (!result.isSuccess()) {
            throw new AyakaleafException("读取已安装宏包列表失败：\n" + describeFailure(outputOf(result)));
        }
        TreeSet<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (String rawLine : result.stdout().replace("\r\n", "\n").split("\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("tlmgr:")) {
                continue;
            }
            names.add(line);
        }
        return new ArrayList<>(names);
    }

    /// Resolves one package's info (`shortdesc` / `category`), or `null`
    /// when the container has no such package.
    private static @Nullable TeXPackage getInfo(String name, Set<String> installed)
            throws NoEngineException {
        EngineResult result = engine().exec(ContainerConstants.OVERLEAF_CONTAINER,
                List.of("tlmgr", "info", name.trim()), INSTALLED_LIST_TIMEOUT_MILLIS);
        if (!result.isSuccess()) {
            return null;
        }
        String shortDescription = null;
        String category = null;
        for (String rawLine : result.stdout().replace("\r\n", "\n").split("\n")) {
            String line = rawLine.trim();
            if (line.startsWith("shortdesc:")) {
                shortDescription = line.substring("shortdesc:".length()).trim();
            } else if (line.startsWith("category:")) {
                category = line.substring("category:".length()).trim();
            }
        }
        if (shortDescription == null && category == null) {
            return null;
        }
        String resolvedCategory = category == null || category.isEmpty()
                ? categoryOf(name.trim()) : category;
        return new TeXPackage(name.trim(), shortDescription == null ? "" : shortDescription,
                installed.contains(name.trim()), resolvedCategory);
    }

    // ------------------------------------------------------------------
    // Put into project
    // ------------------------------------------------------------------

    /// Lists one package's run-file manifest with the put-into-project
    /// classification (FR-008): loadable LaTeX inputs and fonts carry a
    /// flat root-level target name; the doc tree, README files,
    /// executables and `.fmt` files are excluded with reasons.
    ///
    /// @param packageName the package name (installed or not)
    /// @return the manifest entries, in `tlmgr` order
    /// @throws NoEngineException when no container engine is available
    /// @throws AyakaleafException when the manifest cannot be read
    public static List<PackageFileEntry> listLoadableFiles(String packageName)
            throws NoEngineException, AyakaleafException {
        EngineResult result = engine().exec(ContainerConstants.OVERLEAF_CONTAINER,
                List.of("tlmgr", "info", "--list", packageName.trim()), MANIFEST_TIMEOUT_MILLIS);
        if (!result.isSuccess()) {
            throw new AyakaleafException("读取宏包文件清单失败：\n" + result.getErrorText().trim());
        }
        String distRoot = resolveTexmfDistRoot();
        Set<String> usedTargets = new LinkedHashSet<>();
        List<PackageFileEntry> entries = new ArrayList<>();
        boolean inRunFiles = false;
        for (String rawLine : result.stdout().replace("\r\n", "\n").split("\n")) {
            String trimmed = rawLine.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            boolean indented = Character.isWhitespace(rawLine.charAt(0));
            if (!indented) {
                inRunFiles = trimmed.startsWith("runfiles");
                continue;
            }
            if (!inRunFiles) {
                continue;
            }
            // `tlmgr info --list` annotates some entries with a trailing
            // " [size]" bracket; strip it before classifying.
            String relativePath = trimmed.replaceFirst("\\s+\\[[^\\]]*\\]$", "").trim();
            if (relativePath.isEmpty()) {
                continue;
            }
            entries.add(classifyFile(distRoot, relativePath, usedTargets));
        }
        return entries;
    }

    /// Returns the project-root target names of the manifest entries that
    /// already exist in the project as root-level docs or files (FR-009).
    ///
    /// @param client the current local user's web client
    /// @param projectId the 24-hex project id
    /// @param entries the manifest from [listLoadableFiles]
    /// @return the conflicting root-level names, in manifest order
    /// @throws OverleafWebException when the project tree cannot be read
    public static List<String> findConflictingFiles(OverleafWebClient client, String projectId,
                                                    List<PackageFileEntry> entries)
            throws OverleafWebException {
        OverleafWebClient.ProjectTree tree = client.listProjectFiles(projectId);
        List<String> conflicts = new ArrayList<>();
        for (PackageFileEntry entry : entries) {
            if (!entry.isIncluded()) {
                continue;
            }
            String target = entry.relativeTarget();
            if (tree.docs().containsKey(target) || tree.files().containsKey(target)) {
                conflicts.add(target);
            }
        }
        return conflicts;
    }

    /// Copies a package's loadable files into a project root (FR-008,
    /// FR-009): installs the package first when missing (silently),
    /// resolves same-name conflicts all-or-nothing (after the caller's
    /// explicit confirmation the conflicting root-level entities are
    /// removed through the mongo channel), extracts every included file
    /// out of the container through the `cp` channel (plan decision R4)
    /// and uploads them through the web session.
    ///
    /// @param packageName the package name
    /// @param projectId the 24-hex target project id
    /// @param client the current local user's web client
    /// @param entries the manifest from [listLoadableFiles]
    /// @param overwriteConflicts whether the user confirmed overwriting
    ///                           same-name files; `false` with conflicts
    ///                           present aborts without writing anything
    /// @param progress receives progress text, `null` for none
    /// @param cancelToken cooperative cancellation shared with the UI
    /// @return the number of files copied into the project
    /// @throws NoEngineException when no container engine is available
    /// @throws AyakaleafException when any step fails
    /// @throws OverleafWebException when the web session fails
    public static int putIntoProject(String packageName, String projectId, OverleafWebClient client,
                                     List<PackageFileEntry> entries, boolean overwriteConflicts,
                                     @Nullable Consumer<String> progress, CancelToken cancelToken)
            throws NoEngineException, AyakaleafException, OverleafWebException {
        requireProjectId(projectId);
        cancelToken.throwIfCancelled();

        // 1. A missing package is silently installed first (FR-008).
        if (!isInstalled(packageName)) {
            reportProgress(progress, "宏包尚未安装，正在先安装…");
            OperationResult installation = install(List.of(packageName), progress);
            if (!installation.success()) {
                throw new AyakaleafException("宏包安装失败，无法放入项目：\n" + installation.output());
            }
        }

        List<PackageFileEntry> included = new ArrayList<>();
        for (PackageFileEntry entry : entries) {
            if (entry.isIncluded()) {
                included.add(entry);
            }
        }
        if (included.isEmpty()) {
            throw new AyakaleafException("该宏包没有可放入项目的文件。");
        }

        // 2. Same-name conflicts are all-or-nothing (FR-009): an
        //    unconfirmed conflict writes nothing at all.
        List<String> conflicts = findConflictingFiles(client, projectId, entries);
        if (!conflicts.isEmpty()) {
            if (!overwriteConflicts) {
                throw new AyakaleafException("项目内存在同名文件，已取消复制：\n"
                        + String.join("\n", conflicts));
            }
            reportProgress(progress, "正在清理项目内同名文件…");
            removeConflictingFiles(projectId, conflicts);
        }

        // 3. Extract every included file out of the container through the
        //    cp channel, then upload the batch through the web session.
        cancelToken.throwIfCancelled();
        Path staging;
        try {
            staging = Files.createTempDirectory("ayaka-put-");
        } catch (IOException e) {
            throw new AyakaleafException("创建临时目录失败：" + e.getMessage());
        }
        try {
            ContainerEngine containerEngine = EngineDiscovery.findEngine();
            Map<String, byte[]> files = new LinkedHashMap<>();
            int index = 0;
            for (PackageFileEntry entry : included) {
                cancelToken.throwIfCancelled();
                index++;
                reportProgress(progress, "正在提取：" + entry.relativeTarget());
                Path stagedFile = staging.resolve("file-" + index);
                EngineResult copy = containerEngine.copyFromContainer(
                        ContainerConstants.OVERLEAF_CONTAINER, entry.containerPath(),
                        stagedFile.toString(), COPY_TIMEOUT_MILLIS);
                if (!copy.isSuccess()) {
                    throw new AyakaleafException("从容器提取文件失败：" + entry.containerPath()
                            + "\n" + copy.getErrorText().trim());
                }
                files.put(entry.relativeTarget(), Files.readAllBytes(stagedFile));
            }
            reportProgress(progress, "正在上传 " + files.size() + " 个文件到项目…");
            client.uploadProjectFiles(projectId, files);
            return files.size();
        } catch (IOException e) {
            throw new AyakaleafException("读取提取的宏包文件失败：" + e.getMessage());
        } finally {
            deleteRecursively(staging);
        }
    }

    /// Removes root-level same-name entities from the project through the
    /// mongo channel so the follow-up uploads do not trip the server-side
    /// duplicate rejection. The doc/file rows are deleted best-effort;
    /// orphaned file-store blobs are left to the server's own cleanup.
    private static void removeConflictingFiles(String projectId, List<String> names)
            throws NoEngineException, AyakaleafException {
        requireProjectId(projectId);
        JsonArray nameArray = new JsonArray();
        for (String name : names) {
            nameArray.add(name);
        }
        String js = "var p=db.getSiblingDB('sharelatex').projects.findOne({_id:ObjectId('"
                + projectId + "')});"
                + "if(!p){print('NOT_FOUND')}else{"
                + "var root=Array.isArray(p.rootFolder)?p.rootFolder[0]:p.rootFolder;"
                + "if(!root){print('NOT_FOUND')}else{"
                + "var names=" + nameArray + ";var removed=0;"
                + "var keepDocs=[],dropDocs=[];"
                + "(root.docs||[]).forEach(function(d){if(names.indexOf(d.name)>=0){dropDocs.push(d._id);removed++}else{keepDocs.push(d)}});"
                + "root.docs=keepDocs;"
                + "var keepFiles=[],dropFiles=[];"
                + "(root.fileRefs||[]).forEach(function(f){if(names.indexOf(f.name)>=0){dropFiles.push(f._id);removed++}else{keepFiles.push(f)}});"
                + "root.fileRefs=keepFiles;"
                + "db.getSiblingDB('sharelatex').projects.save(p);"
                + "dropDocs.forEach(function(id){db.getSiblingDB('sharelatex').docs.deleteOne({_id:id})});"
                + "dropFiles.forEach(function(id){db.getSiblingDB('sharelatex').files.deleteOne({_id:id})});"
                + "print('REMOVED '+removed)}}";
        EngineResult result = engine().exec(ContainerConstants.MONGO_CONTAINER,
                List.of("mongosh", "--quiet", "--eval", js), MONGO_TIMEOUT_MILLIS);
        if (!result.isSuccess() || !result.stdout().contains("REMOVED")) {
            throw new AyakaleafException("清理项目内同名文件失败：\n" + result.getErrorText().trim());
        }
    }

    // ------------------------------------------------------------------
    // Parsing and classification
    // ------------------------------------------------------------------

    /// Parses the `tlmgr search --global --keyword` output: package names
    /// stand on their own lines, indented lines carry the description
    /// (mirror of the reference parser).
    public static List<TeXPackage> parseSearchOutput(String output, Set<String> installed) {
        List<TeXPackage> items = new ArrayList<>();
        String current = null;
        StringBuilder description = new StringBuilder();
        for (String rawLine : output.replace("\r\n", "\n").split("\n")) {
            if (rawLine.isEmpty()) {
                continue;
            }
            if (rawLine.trim().startsWith("tlmgr:")) {
                continue;
            }
            boolean continuation = rawLine.charAt(0) == ' ' || rawLine.charAt(0) == '\t';
            if (!continuation) {
                if (current != null) {
                    items.add(buildEntry(current, description.toString(), installed));
                }
                description.setLength(0);
                current = trimEndColon(rawLine.trim());
            } else if (current != null) {
                if (description.length() > 0) {
                    description.append(' ');
                }
                description.append(rawLine.trim());
            }
        }
        if (current != null) {
            items.add(buildEntry(current, description.toString(), installed));
        }
        return items;
    }

    /// Builds one search entry, skipping empty names.
    private static TeXPackage buildEntry(String name, String description, Set<String> installed) {
        String cleanDescription = description.replace('\t', ' ').trim();
        return new TeXPackage(name, cleanDescription, installed.contains(name), categoryOf(name));
    }

    /// Derives the category from the package-name prefix when `tlmgr`
    /// does not report one.
    private static String categoryOf(String name) {
        if (name.startsWith("collection-")) {
            return "Collection";
        }
        if (name.startsWith("scheme-")) {
            return "Scheme";
        }
        return "Package";
    }

    /// Classifies one run-file of the manifest (FR-008): LaTeX inputs and
    /// fonts get a flat unique root-level target; the doc tree, README,
    /// executables and `.fmt` files are excluded with reasons.
    private static PackageFileEntry classifyFile(String distRoot, String relativePath,
                                                 Set<String> usedTargets) {
        String lowerPath = relativePath.toLowerCase(Locale.ROOT);
        int slash = relativePath.lastIndexOf('/');
        String fileName = slash < 0 ? relativePath : relativePath.substring(slash + 1);
        int dot = fileName.lastIndexOf('.');
        String extension = dot < 0 ? "" : fileName.substring(dot).toLowerCase(Locale.ROOT);

        if (lowerPath.startsWith("doc/") || lowerPath.contains("/doc/")) {
            return excludedEntry(distRoot, relativePath, usedTargets, "文档树（doc）");
        }
        if (fileName.toLowerCase(Locale.ROOT).contains("readme")) {
            return excludedEntry(distRoot, relativePath, usedTargets, "README 文档");
        }
        if (extension.equals(".fmt")) {
            return excludedEntry(distRoot, relativePath, usedTargets, "格式文件（.fmt）");
        }
        if (EXECUTABLE_EXTENSIONS.contains(extension) || lowerPath.contains("/bin/")
                || extension.isEmpty()) {
            return excludedEntry(distRoot, relativePath, usedTargets, "可执行文件/脚本");
        }
        PackageFileEntry.Kind kind = FONT_EXTENSIONS.contains(extension)
                ? PackageFileEntry.Kind.FONT : PackageFileEntry.Kind.TEX;
        return new PackageFileEntry(distRoot + "/" + relativePath,
                uniqueTarget(fileName, relativePath, usedTargets), kind, null);
    }

    /// Builds one excluded manifest entry.
    private static PackageFileEntry excludedEntry(String distRoot, String relativePath,
                                                  Set<String> usedTargets, String reason) {
        return new PackageFileEntry(distRoot + "/" + relativePath,
                uniqueTarget(fileNameOf(relativePath), relativePath, usedTargets),
                PackageFileEntry.Kind.EXCLUDED, reason);
    }

    /// Resolves a flat root-level target name; a basename collision within
    /// the same package is disambiguated by prefixing the parent folder
    /// name, then an ordinal.
    private static String uniqueTarget(String fileName, String relativePath, Set<String> usedTargets) {
        String target = fileName;
        if (usedTargets.add(target)) {
            return target;
        }
        int slash = relativePath.lastIndexOf('/');
        String parent = slash < 0 ? "pkg" : relativePath.substring(0, slash);
        int parentSlash = parent.lastIndexOf('/');
        parent = parentSlash < 0 ? parent : parent.substring(parentSlash + 1);
        target = parent + "-" + fileName;
        int ordinal = 2;
        while (!usedTargets.add(target)) {
            target = parent + "-" + ordinal + "-" + fileName;
            ordinal++;
        }
        return target;
    }

    /// Returns the basename of a `/`-separated path.
    private static String fileNameOf(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? path : path.substring(slash + 1);
    }

    /// Resolves the container's TeX Live dist root (`kpsewhich
    /// -var-value=TEXMFDIST`), falling back to the version-symlink path.
    private static String resolveTexmfDistRoot() {
        try {
            EngineResult result = engine().exec(ContainerConstants.OVERLEAF_CONTAINER,
                    List.of("kpsewhich", "-var-value=TEXMFDIST"), KPSEWHICH_TIMEOUT_MILLIS);
            if (result.isSuccess()) {
                for (String rawLine : result.stdout().replace("\r\n", "\n").split("\n")) {
                    String line = rawLine.trim();
                    if (!line.isEmpty()) {
                        return line;
                    }
                }
            }
        } catch (NoEngineException missing) {
            // The caller re-throws through its own engine resolution.
        }
        return DEFAULT_TEXMF_DIST;
    }

    // ------------------------------------------------------------------
    // Shared helpers
    // ------------------------------------------------------------------

    /// Resolves the container engine, propagating the discovery failure.
    private static ContainerEngine engine() throws NoEngineException {
        return EngineDiscovery.findEngine();
    }

    /// Forwards the meaningful `tlmgr` lines to the progress consumer.
    private static void reportProgress(@Nullable Consumer<String> progress, EngineResult result) {
        if (progress == null) {
            return;
        }
        for (String rawLine : result.stdout().replace("\r\n", "\n").split("\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("[")) {
                continue;
            }
            if (line.startsWith("install:") || line.startsWith("remove:")
                    || line.startsWith("tlmgr:")) {
                progress.accept(line);
            }
        }
    }

    /// Forwards one progress line when the consumer is present.
    private static void reportProgress(@Nullable Consumer<String> progress, String text) {
        if (progress != null) {
            progress.accept(text);
        }
    }

    /// Combines stdout and stderr of one engine result.
    private static String outputOf(EngineResult result) {
        String stdout = result.stdout().trim();
        String stderr = result.stderr().trim();
        if (stdout.isEmpty()) {
            return stderr;
        }
        return stderr.isEmpty() ? stdout : stdout + "\n" + stderr;
    }

    /// Prefixes a Chinese network-failure reason when the `tlmgr` output
    /// indicates a connectivity problem (FR-007).
    private static String describeFailure(String output) {
        String lower = output.toLowerCase(Locale.ROOT);
        if (lower.contains("cannot reach") || lower.contains("connection")
                || lower.contains("timed out") || lower.contains("timeout")
                || lower.contains("network") || lower.contains("name or service not known")) {
            return "网络连接失败，无法访问 TeX Live 仓库，请检查网络后重试。\n" + output;
        }
        return output;
    }

    /// Strips one trailing colon of a search-output name line.
    private static String trimEndColon(String value) {
        return value.endsWith(":") ? value.substring(0, value.length() - 1).trim() : value;
    }

    /// Validates a 24-hex project id before embedding it into queries.
    private static void requireProjectId(String projectId) throws AyakaleafException {
        if (!PROJECT_ID_PATTERN.matcher(projectId).matches()) {
            throw new AyakaleafException("项目标识必须是 24 位十六进制字符串。");
        }
    }

    /// Deletes a directory tree best-effort; failures only warn because a
    /// leftover staging directory never breaks a finished copy.
    private static void deleteRecursively(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Collections.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    LOG.warning("[AyakaLeaf] failed to clean up " + path, e);
                }
            });
        } catch (IOException e) {
            LOG.warning("[AyakaLeaf] failed to clean up " + dir, e);
        }
    }
}
