// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.sync;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccountException;
import org.bluesilveemperor.hmcl.ayakaleaf.localuser.UserNamespace;
import org.bluesilveemperor.hmcl.ayakaleaf.localuser.UserNamespaceManager;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafStatus;
import org.bluesilveemperor.hmcl.ayakaleaf.web.OverleafWebClient;
import org.bluesilveemperor.hmcl.ayakaleaf.web.OverleafWebException;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The local-folder bidirectional sync service (US4, FR-015 … FR-019):
/// every [SyncBinding] pairs one local directory with one Overleaf
/// project and keeps both ends aligned without ever silently
/// overwriting either side's changes.
///
/// Architecture (mirroring the reference implementation):
///
/// - **Pull (remote → local)**: the session channel downloads the
///   project zip (`GET /Project/:id/download/zip`, which flushes the
///   doc cache before packing) and applies it through a three-way
///   comparison — remote hash vs. local hash vs. manifest hash
///   (`.ayaka-sync.json`, LF-normalized SHA-256 for text documents).
///   Remote polling runs every 30 seconds.
/// - **Push (local → remote)**: local changes are debounced for 1.5
///   seconds (a `WatchService` tree watcher, degrading to signature
///   polling on filesystems without a reliable watcher). Modified text
///   documents go through the [DocumentChannel] — the editor's own
///   save channel, so online collaborators see the update in real time
///   (FR-018); new files upload through the web endpoint. While the
///   workbench is not showing the bound project, text pushes stay
///   queued and complete once it does (plan decision R3: "Workbench
///   未打开时推送挂起入队，打开后补发").
/// - **Conflicts (FR-017)**: a file changed on both ends with different
///   content resolves to the remote version on disk plus a local
///   `名称.conflict-YYYYMMDD-HHMMSS.扩展名` copy — both versions are
///   kept and the user is explicitly notified.
/// - **Throttling (FR-019)**: identical error (and info) notices are
///   throttled to one per 10 minutes per binding; server rate limiting
///   (HTTP 429) backs the binding off progressively (3 → 6 → 12
///   minutes, reset after a cycle passes the download stage).
/// - **v1 limits** (parity with the reference): deletes/renames never
///   propagate; modifications of existing binary files are never pushed
///   (the user is told to replace them in the workbench), new binary
///   files upload normally.
///
/// Bindings persist per local user at `sync/bindings.json` inside the
/// user namespace (plan decision R10): switching the logged-in user
/// stops every runtime and loads the new user's bindings; while logged
/// out no binding runs.
///
/// All service methods are blocking; UI callers must dispatch them on
/// an I/O scheduler and marshal notices back onto the JavaFX
/// application thread themselves.
@NotNullByDefault
public final class FolderSyncService {

    /// The bindings file inside the user namespace.
    private static final String BINDINGS_FILE = "sync/bindings.json";

    /// The remote polling interval (FR-016: ~30 s).
    private static final long POLL_INTERVAL_MILLIS = 30_000;

    /// The local-change debounce window (FR-016: ~1.5 s).
    private static final long WATCHER_DEBOUNCE_MILLIS = 1500;

    /// The signature-polling fallback interval for filesystems without
    /// a usable `WatchService`.
    private static final long WATCH_POLL_FALLBACK_MILLIS = 5_000;

    /// Identical notice throttle per binding (FR-019: 10 minutes).
    private static final long NOTICE_THROTTLE_MILLIS = 10 * 60_000;

    /// The base rate-limit backoff applied on HTTP 429; consecutive
    /// hits double it up to a cap (3 → 6 → 12 minutes) so a fixed
    /// short retry interval never keeps hammering the server limit.
    private static final long RATE_LIMIT_BACKOFF_MILLIS = 3 * 60_000;

    /// The rate-limit backoff cap (4× the base = 12 minutes).
    private static final long RATE_LIMIT_BACKOFF_CAP_MILLIS = 4 * RATE_LIMIT_BACKOFF_MILLIS;

    /// The 24-hex project ObjectId pattern.
    private static final Pattern PROJECT_ID_PATTERN = Pattern.compile("^[0-9a-fA-F]{24}$");

    /// The conflict-copy name pattern (`名称.conflict-YYYYMMDD-HHMMSS.扩展名`).
    private static final Pattern CONFLICT_COPY_PATTERN =
            Pattern.compile("\\.conflict-\\d{8}-\\d{6}(\\.[^.]*)?$");

    /// The text-document extensions written through the editor save
    /// channel (same set as the reference implementation).
    private static final Set<String> DOC_EXTENSIONS = Set.of(
            ".tex", ".sty", ".cls", ".bib", ".bst",
            ".md", ".markdown", ".txt", ".csv",
            ".json", ".yaml", ".yml", ".toml", ".xml",
            ".html", ".htm", ".js", ".ts", ".css",
            ".py", ".r", ".lua", ".sh", ".bat", ".ps1", ".texi", ".ltx");

    /// The local files excluded from sync: compile artifacts, sync
    /// bookkeeping, lock files and system noise.
    private static final Set<String> EXCLUDED_EXTENSIONS = Set.of(
            ".aux", ".bbl", ".blg", ".fdb_latexmk", ".fls", ".lof", ".log", ".lot",
            ".nav", ".out", ".snm", ".toc", ".vrb", ".xdv");

    /// The Gson instance for the bindings file.
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /// Guards [RUNTIMES], [BINDINGS] and binding persistence.
    private static final Object GATE = new Object();

    /// Serializes text pushes through the shared workbench channel:
    /// the channel binds one project at a time, so concurrent pushes
    /// of different bindings must not interleave their writes.
    private static final Object CHANNEL_LOCK = new Object();

    /// The debounce/poll scheduler (trigger dispatch only; cycles run
    /// on [CYCLES]).
    private static final ScheduledExecutorService SCHEDULER =
            Executors.newScheduledThreadPool(2, runnable -> {
                Thread thread = new Thread(runnable, "ayaka-folder-sync");
                thread.setDaemon(true);
                return thread;
            });

    /// The cycle executor: one sync cycle per binding at a time, cycles
    /// of different bindings in parallel.
    private static final ExecutorService CYCLES =
            Executors.newCachedThreadPool(runnable -> {
                Thread thread = new Thread(runnable, "ayaka-folder-sync-cycle");
                thread.setDaemon(true);
                return thread;
            });

    /// The signature-polling scheduler of the watcher fallback.
    private static final ScheduledExecutorService WATCH_POLLER =
            Executors.newScheduledThreadPool(1, runnable -> {
                Thread thread = new Thread(runnable, "ayaka-folder-sync-watch");
                thread.setDaemon(true);
                return thread;
            });

    /// The active binding runtimes by binding id; guarded by [GATE].
    private static final Map<String, BindingRuntime> RUNTIMES = new ConcurrentHashMap<>();

    /// The current user's bindings; guarded by [GATE].
    private static final List<SyncBinding> BINDINGS = new ArrayList<>();

    /// The registered sync-notice listeners.
    private static final CopyOnWriteArrayList<Consumer<SyncNotice>> NOTICE_LISTENERS = new CopyOnWriteArrayList<>();

    /// The registered bindings-changed listeners.
    private static final CopyOnWriteArrayList<Runnable> BINDINGS_LISTENERS = new CopyOnWriteArrayList<>();

    /// Whether [start] has run; once started the service follows the
    /// namespace automatically.
    private static volatile boolean started;

    /// The cached web client of the logged-in user, `null` while
    /// logged out or after a namespace switch.
    private static volatile @Nullable OverleafWebClient cachedWebClient;

    /// Guards [cachedWebClient] creation.
    private static final Object WEB_CLIENT_LOCK = new Object();

    private FolderSyncService() {
    }

    // ---------------- Models ----------------

    /// The sync notice category (UI renders each kind differently).
    public enum SyncNoticeKind {

        /// A sync conflict resolved by keeping both versions (FR-017).
        CONFLICT,

        /// A sync failure; the next cycle retries automatically.
        ERROR,

        /// A routine explanation (e.g. binary replacements belong in
        /// the workbench, pushes queued until the workbench opens).
        INFO
    }

    /// One sync notice (conflict / error / info) fired from a cycle
    /// thread; listeners must marshal to the UI thread themselves.
    ///
    /// @param kind the notice category
    /// @param bindingId the source binding id
    /// @param projectName the source project display name
    /// @param message the user-presentable Chinese message
    public record SyncNotice(SyncNoticeKind kind, String bindingId, String projectName, String message) {
    }

    /// The statistics of one completed sync cycle.
    ///
    /// @param pulled the files applied from the remote zip
    /// @param pushed the files written through the editor channel or
    ///               uploaded
    /// @param conflicts the conflicts resolved with a kept-both copy
    /// @param errors the failed or skipped files
    /// @param error the summary message when errors occurred, `null`
    ///              otherwise
    public record SyncCycleStats(int pulled, int pushed, int conflicts, int errors,
                                 @Nullable String error) {

        /// The empty result of a skipped cycle (paused, service down,
        /// logged out).
        public static final SyncCycleStats EMPTY = new SyncCycleStats(0, 0, 0, 0, null);
    }

    /// The outcome of one text-document push through the editor channel.
    private enum DocPushOutcome {

        /// The write went through the editor's save channel.
        APPLIED,

        /// The write was queued inside the channel; the manifest stays
        /// behind, so the next cycle retries.
        QUEUED,

        /// The workbench is not showing the bound project; the push
        /// stays pending until it does (plan decision R3).
        DEFERRED,

        /// The write was rejected; the next cycle retries.
        FAILED
    }

    // ---------------- Lifecycle ----------------

    /// The per-binding runtime: the poll and watcher handles plus the
    /// cycle lock and the notice-throttle bookkeeping.
    private static final class BindingRuntime {

        /// The bound binding; mutated fields (paused, lastSyncAt) are
        /// volatile inside [SyncBinding].
        final SyncBinding binding;

        /// Serializes cycles of this binding: scheduled cycles skip
        /// when one is running, [syncNow] waits for its turn.
        final ReentrantLock cycleLock = new ReentrantLock();

        /// The pending debounce trigger; guarded by this runtime.
        volatile @Nullable ScheduledFuture<?> debounceFuture;

        /// The 30-second remote poll handle.
        volatile @Nullable ScheduledFuture<?> pollFuture;

        /// The local tree watcher (or the polling fallback).
        volatile @Nullable DirectoryWatcher watcher;

        /// The rate-limit backoff deadline (epoch millis).
        volatile long backoffUntilMillis;

        /// The consecutive rate-limit backoff count (progressive
        /// 3 → 6 → 12 minutes; reset once a cycle passes the download
        /// stage).
        volatile int backoffStreak;

        /// The last error-notice time for throttling.
        volatile long lastErrorNoticeMillis;

        /// The last throttled error message.
        volatile @Nullable String lastErrorMessage;

        /// The last info-notice time for throttling.
        volatile long lastInfoNoticeMillis;

        /// The last throttled info message.
        volatile @Nullable String lastInfoMessage;

        BindingRuntime(SyncBinding binding) {
            this.binding = binding;
        }
    }

    /// Starts the service (idempotent): subscribes to namespace
    /// changes and starts the current user's saved bindings. Called
    /// once during launcher startup after the account system is up.
    public static synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        UserNamespaceManager.addListener(FolderSyncService::onNamespaceChanged);
        reloadForNamespace(UserNamespaceManager.current());
    }

    /// Handles a namespace transition: stop every runtime, drop the
    /// cached web client, and load the new user's bindings (nothing
    /// runs while logged out).
    private static void onNamespaceChanged(@Nullable UserNamespace previous, @Nullable UserNamespace current) {
        reloadForNamespace(current);
    }

    /// Swaps the active bindings for the given namespace; call with
    /// `null` to stop everything (logout / uninitialized).
    private static void reloadForNamespace(@Nullable UserNamespace namespace) {
        synchronized (GATE) {
            for (BindingRuntime runtime : RUNTIMES.values()) {
                disposeRuntime(runtime);
            }
            RUNTIMES.clear();
            BINDINGS.clear();
            cachedWebClient = null;
            if (namespace != null) {
                BINDINGS.addAll(loadBindings(namespace));
                for (SyncBinding binding : BINDINGS) {
                    startRuntime(binding);
                }
            }
        }
        fireBindingsChanged();
    }

    /// Starts one binding's runtime: the 30-second poll plus the local
    /// watcher. The caller holds [GATE].
    private static void startRuntime(SyncBinding binding) {
        BindingRuntime runtime = new BindingRuntime(binding);
        RUNTIMES.put(binding.bindingId(), runtime);
        runtime.pollFuture = SCHEDULER.scheduleAtFixedRate(
                () -> scheduleCycle(runtime),
                POLL_INTERVAL_MILLIS, POLL_INTERVAL_MILLIS, TimeUnit.MILLISECONDS);
        runtime.watcher = createWatcher(binding, () -> triggerDebouncedCycle(runtime));
        LOG.info("[Ayakaleaf] 本地同步已启动：" + binding.localPath() + " ↔ " + binding.projectName()
                + "（" + binding.projectId() + "）");
    }

    /// Stops one binding's runtime (poll, debounce, watcher). The
    /// caller holds [GATE] (or is shutting the runtime set down).
    private static void disposeRuntime(BindingRuntime runtime) {
        synchronized (runtime) {
            ScheduledFuture<?> debounce = runtime.debounceFuture;
            if (debounce != null) {
                debounce.cancel(false);
                runtime.debounceFuture = null;
            }
        }
        ScheduledFuture<?> poll = runtime.pollFuture;
        if (poll != null) {
            poll.cancel(false);
            runtime.pollFuture = null;
        }
        DirectoryWatcher watcher = runtime.watcher;
        if (watcher != null) {
            watcher.close();
            runtime.watcher = null;
        }
    }

    // ---------------- Binding management ----------------

    /// Returns a snapshot of the current user's bindings.
    public static List<SyncBinding> bindings() {
        synchronized (GATE) {
            return List.copyOf(BINDINGS);
        }
    }

    /// Returns the binding with the given id, or `null`.
    ///
    /// @param bindingId the binding id
    public static @Nullable SyncBinding findBinding(String bindingId) {
        synchronized (GATE) {
            for (SyncBinding binding : BINDINGS) {
                if (binding.bindingId().equals(bindingId)) {
                    return binding;
                }
            }
        }
        return null;
    }

    /// Returns the binding of the given project, or `null` when the
    /// project is not bound (FR-015: one project binds at most one
    /// directory).
    ///
    /// @param projectId the 24-hex project id
    public static @Nullable SyncBinding findBindingByProject(String projectId) {
        synchronized (GATE) {
            for (SyncBinding binding : BINDINGS) {
                if (binding.projectId().equalsIgnoreCase(projectId)) {
                    return binding;
                }
            }
        }
        return null;
    }

    /// Creates a binding: validates (directory exists, 24-hex project
    /// id, service running, 1:1 and no-nesting constraints, project
    /// reachable), persists it, starts its runtime and runs the first
    /// cycle — pulling the project content into the local directory
    /// (colliding files resolve by keeping both versions).
    ///
    /// @param localPath the local directory to bind
    /// @param projectId the 24-hex Overleaf project id
    /// @param projectName the project display name
    /// @return the created binding
    /// @throws IllegalStateException on validation failure (Chinese reason)
    public static SyncBinding bind(String localPath, String projectId, String projectName) {
        if (localPath == null || localPath.isBlank() || !Files.isDirectory(Path.of(localPath))) {
            throw new IllegalStateException("绑定目录不存在，请先创建本地文件夹。");
        }
        if (projectId == null || !PROJECT_ID_PATTERN.matcher(projectId).matches()) {
            throw new IllegalStateException("项目标识格式非法，无法绑定。");
        }
        if (AyakaleafStatus.current() != AyakaleafStatus.RUNNING) {
            throw new IllegalStateException("Ayakaleaf 服务未在运行，请先启动服务再绑定。");
        }
        UserNamespace namespace = UserNamespaceManager.current();
        if (namespace == null) {
            throw new IllegalStateException("尚未登录本地账户，无法建立同步绑定。");
        }

        Path normalizedPath = Path.of(localPath).toAbsolutePath().normalize();
        String normalizedProjectId = projectId.toLowerCase(Locale.ROOT);
        String resolvedName = projectName == null || projectName.isBlank()
                ? normalizedProjectId : projectName;

        // One directory one project, one project one directory, and no
        // nesting between binding directories (watchers would overlap).
        synchronized (GATE) {
            for (SyncBinding existing : BINDINGS) {
                if (existing.projectId().equalsIgnoreCase(normalizedProjectId)) {
                    throw new IllegalStateException("项目已绑定到 " + existing.localPath() + "，请先解除原绑定。");
                }
                Path existingPath = Path.of(existing.localPath()).toAbsolutePath().normalize();
                if (existingPath.equals(normalizedPath)) {
                    throw new IllegalStateException("目录已绑定到项目「" + existing.projectName()
                            + "」，请先解除原绑定。");
                }
                if (existingPath.startsWith(normalizedPath) || normalizedPath.startsWith(existingPath)) {
                    throw new IllegalStateException("绑定目录与既有绑定目录嵌套，无法绑定（监听会互相干扰）。");
                }
            }
        }

        // The project must be reachable through the session channel.
        OverleafWebClient client;
        try {
            client = webClient(namespace);
            client.listProjectFiles(normalizedProjectId);
        } catch (OverleafWebException | OverleafAccountException failure) {
            throw new IllegalStateException("项目不存在或无法读取项目文件树，请确认项目标识。");
        }

        SyncBinding binding = new SyncBinding(
                UUID.randomUUID().toString(),
                normalizedPath.toString(),
                normalizedProjectId,
                resolvedName);
        BindingRuntime runtime;
        synchronized (GATE) {
            BINDINGS.add(binding);
            persistBindings();
            startRuntime(binding);
            runtime = RUNTIMES.get(binding.bindingId());
        }
        fireBindingsChanged();

        // First cycle: materialize the project content locally (a
        // non-empty directory collides per FR-017, keeping both sides).
        if (runtime != null) {
            runtime.cycleLock.lock();
            try {
                runCycle(runtime);
            } finally {
                runtime.cycleLock.unlock();
            }
        }
        return binding;
    }

    /// Removes a binding: stops its runtime and drops the persisted
    /// entry; local files and the manifest stay untouched.
    ///
    /// @param bindingId the binding id
    /// @throws IllegalStateException when the binding does not exist
    public static void unbind(String bindingId) {
        synchronized (GATE) {
            BindingRuntime runtime = RUNTIMES.remove(bindingId);
            if (runtime == null) {
                throw new IllegalStateException("同步绑定不存在或已解除。");
            }
            disposeRuntime(runtime);
            BINDINGS.removeIf(binding -> binding.bindingId().equals(bindingId));
            persistBindings();
        }
        fireBindingsChanged();
        LOG.info("[Ayakaleaf] 已解除本地同步绑定：" + bindingId);
    }

    /// Pauses or resumes a binding (persisted; a paused binding neither
    /// watches nor syncs, FR-015).
    ///
    /// @param bindingId the binding id
    /// @param paused whether to pause
    /// @throws IllegalStateException when the binding does not exist
    public static void setPaused(String bindingId, boolean paused) {
        synchronized (GATE) {
            SyncBinding binding = null;
            for (SyncBinding candidate : BINDINGS) {
                if (candidate.bindingId().equals(bindingId)) {
                    binding = candidate;
                    break;
                }
            }
            if (binding == null) {
                throw new IllegalStateException("同步绑定不存在或已解除。");
            }
            binding.setPaused(paused);
            persistBindings();
        }
        fireBindingsChanged();
        LOG.info("[Ayakaleaf] 本地同步" + (paused ? "已暂停" : "已恢复") + "（" + bindingId + "）");
    }

    /// Runs one full cycle of the binding immediately (the「立即同步」
    /// button); waits for a running cycle to finish first.
    ///
    /// @param bindingId the binding id
    /// @return the cycle statistics
    /// @throws IllegalStateException when the binding does not exist
    public static SyncCycleStats syncNow(String bindingId) {
        BindingRuntime runtime;
        synchronized (GATE) {
            runtime = RUNTIMES.get(bindingId);
        }
        if (runtime == null) {
            throw new IllegalStateException("同步绑定不存在或已解除。");
        }
        runtime.cycleLock.lock();
        try {
            return runCycle(runtime);
        } finally {
            runtime.cycleLock.unlock();
        }
    }

    // ---------------- Cycle scheduling ----------------

    /// Aggregates a burst of local events: re-arms the 1.5-second
    /// debounce so one quiet period triggers exactly one cycle
    /// (FR-016).
    private static void triggerDebouncedCycle(BindingRuntime runtime) {
        synchronized (runtime) {
            ScheduledFuture<?> existing = runtime.debounceFuture;
            if (existing != null) {
                existing.cancel(false);
            }
            runtime.debounceFuture = SCHEDULER.schedule(() -> scheduleCycle(runtime),
                    WATCHER_DEBOUNCE_MILLIS, TimeUnit.MILLISECONDS);
        }
    }

    /// Schedules one cycle off the scheduler thread, skipping it while
    /// a rate-limit backoff is active or a cycle is already running
    /// (the next poll picks the work back up).
    private static void scheduleCycle(BindingRuntime runtime) {
        if (System.currentTimeMillis() < runtime.backoffUntilMillis) {
            return;
        }
        CYCLES.execute(() -> {
            if (!runtime.cycleLock.tryLock()) {
                return;
            }
            try {
                SyncCycleStats stats = runCycle(runtime);
                if (stats.pulled() + stats.pushed() + stats.conflicts() + stats.errors() > 0) {
                    LOG.info("[Ayakaleaf] 本地同步完成（" + runtime.binding.projectName() + "）：拉取 "
                            + stats.pulled() + "，推送 " + stats.pushed() + "，冲突 " + stats.conflicts()
                            + "，失败 " + stats.errors());
                }
            } catch (Exception failure) {
                LOG.warning("[Ayakaleaf] 本地同步周期执行失败", failure);
                raiseError(runtime, "本地同步执行失败：" + failure.getMessage());
            } finally {
                runtime.cycleLock.unlock();
            }
        });
    }

    // ---------------- The sync cycle ----------------

    /// Runs one bidirectional sync cycle of the binding: download the
    /// project zip, three-way compare every file against the manifest,
    /// apply remote changes, collect and push local changes, then
    /// persist the manifest and the binding's last-sync time.
    private static SyncCycleStats runCycle(BindingRuntime runtime) {
        SyncBinding binding = runtime.binding;
        if (binding.isPaused()) {
            return SyncCycleStats.EMPTY;
        }
        // The service stack gates every remote flow: while it is down
        // the poll quietly skips (once per 30 s, no log or notice spam).
        if (AyakaleafStatus.current() != AyakaleafStatus.RUNNING) {
            return SyncCycleStats.EMPTY;
        }
        UserNamespace namespace = UserNamespaceManager.current();
        if (namespace == null) {
            return SyncCycleStats.EMPTY;
        }
        OverleafWebClient client;
        try {
            client = webClient(namespace);
        } catch (OverleafAccountException failure) {
            applyRateLimitBackoff(runtime, failure.getMessage());
            raiseError(runtime, "本地同步账户不可用：" + failure.getMessage());
            return new SyncCycleStats(0, 0, 0, 1, failure.getMessage());
        }

        Path localDir = Path.of(binding.localPath());
        byte[] zipBytes;
        try {
            zipBytes = client.downloadProjectZip(binding.projectId());
        } catch (OverleafWebException failure) {
            applyRateLimitBackoff(runtime, failure.getMessage());
            raiseError(runtime, "下载项目内容失败：" + failure.getMessage());
            return new SyncCycleStats(0, 0, 0, 1, failure.getMessage());
        }
        // The download went through: a fresh success resets the
        // progressive rate-limit backoff.
        runtime.backoffStreak = 0;

        SyncManifest manifest = SyncManifest.load(localDir, binding.projectId());
        int pulled = 0;
        int pushed = 0;
        int conflicts = 0;
        int errors = 0;
        int deferred = 0;
        Path tempDir = null;
        try {
            tempDir = Files.createTempDirectory("ayaka-sync-");
            Map<String, Path> remoteFiles = extractZip(zipBytes, tempDir);
            Map<String, Path> localFiles = scanLocalFiles(localDir);
            List<String> pushCandidates = new ArrayList<>();

            // 1) Three-way comparison: apply remote changes / collect push candidates.
            for (Map.Entry<String, Path> remoteEntry : remoteFiles.entrySet()) {
                String relPath = remoteEntry.getKey();
                Path remoteAbs = remoteEntry.getValue();
                Path localAbs = localDir.resolve(relPath);
                boolean hasLocal = Files.isRegularFile(localAbs);
                String localSha = hasLocal ? hashFile(localAbs, relPath) : null;
                String remoteSha = hashFile(remoteAbs, relPath);
                SyncManifest.Entry manifestEntry = manifest.find(relPath);

                if (manifestEntry == null) {
                    // First sight: a remote file new since the binding.
                    if (!hasLocal) {
                        copyFile(remoteAbs, localAbs);
                        manifest.upsert(relPath, remoteSha, Files.size(remoteAbs), kindOf(relPath));
                        pulled++;
                    } else if (remoteSha.equals(localSha)) {
                        manifest.upsert(relPath, localSha, Files.size(localAbs), kindOf(relPath));
                    } else {
                        // Binding-time collision: keep both versions (FR-017).
                        makeConflictCopy(localAbs);
                        copyFile(remoteAbs, localAbs);
                        manifest.upsert(relPath, remoteSha, Files.size(remoteAbs), kindOf(relPath));
                        conflicts++;
                        raiseConflict(runtime, "「" + binding.projectName() + "」绑定目录中已存在 "
                                + relPath + " 且与项目内容不同：已把本地原文件保存为冲突副本，项目版本覆盖同名文件。");
                    }
                    continue;
                }

                boolean localChanged = localSha != null && !localSha.equals(manifestEntry.sha256());
                boolean remoteChanged = !remoteSha.equals(manifestEntry.sha256());

                if (remoteChanged && (localSha == null || localChanged)) {
                    if (localSha == null) {
                        // Deleted locally, modified remotely: the remote
                        // version lands on disk (deletes never propagate, v1).
                        copyFile(remoteAbs, localAbs);
                        manifest.upsert(relPath, remoteSha, Files.size(remoteAbs), kindOf(relPath));
                        pulled++;
                    } else {
                        // Changed on both ends: conflict → keep both (FR-017).
                        makeConflictCopy(localAbs);
                        copyFile(remoteAbs, localAbs);
                        manifest.upsert(relPath, remoteSha, Files.size(remoteAbs), kindOf(relPath));
                        conflicts++;
                        raiseConflict(runtime, "「" + relPath + "」在本地与 Overleaf 两端都被修改："
                                + "本地修改已保存为冲突副本，远端版本覆盖当前文件，请对照两份内容手工合并。");
                    }
                } else if (remoteChanged) {
                    // Remote-only change: apply directly.
                    copyFile(remoteAbs, localAbs);
                    manifest.upsert(relPath, remoteSha, Files.size(remoteAbs), kindOf(relPath));
                    pulled++;
                } else if (localChanged) {
                    // Local-only change: push candidate.
                    pushCandidates.add(relPath);
                }
                // Neither end changed: nothing to do.
            }

            // 2) Local-only files (neither remote nor manifest): push candidates.
            for (String relPath : localFiles.keySet()) {
                if (manifest.has(relPath) || remoteFiles.containsKey(relPath)) {
                    continue;
                }
                pushCandidates.add(relPath);
            }

            // 3) Push.
            if (!pushCandidates.isEmpty()) {
                OverleafWebClient.ProjectTree tree = null;
                try {
                    tree = client.listProjectFiles(binding.projectId());
                } catch (OverleafWebException failure) {
                    raiseError(runtime, "读取项目文件树失败，本轮推送已跳过（拉取结果已生效）。");
                    errors++;
                }
                if (tree != null) {
                    for (String relPath : pushCandidates) {
                        Path localAbs = localDir.resolve(relPath);
                        try {
                            if (isDocFile(relPath)) {
                                if (tree.docs().containsKey(relPath)) {
                                    // Existing document: the editor's own save
                                    // channel (FR-018, collaborators see it live).
                                    DocPushOutcome outcome =
                                            pushDocThroughChannel(runtime, binding, relPath, localAbs);
                                    switch (outcome) {
                                        case APPLIED -> {
                                            pushed++;
                                            manifest.upsert(relPath, hashFile(localAbs, relPath),
                                                    Files.size(localAbs), "doc");
                                        }
                                        case QUEUED, DEFERRED -> deferred++;
                                        case FAILED -> errors++;
                                    }
                                } else {
                                    // New document: upload creates the entity.
                                    client.uploadProjectFile(binding.projectId(), relPath,
                                            readNormalizedUtf8(localAbs), false);
                                    pushed++;
                                    manifest.upsert(relPath, hashFile(localAbs, relPath),
                                            Files.size(localAbs), "doc");
                                }
                            } else {
                                if (tree.files().containsKey(relPath) || tree.docs().containsKey(relPath)) {
                                    // An existing binary cannot be replaced
                                    // through the upload endpoint; never
                                    // silently drop the change (FR-018).
                                    raiseInfo(runtime, "二进制文件「" + relPath
                                            + "」的本地修改不支持自动同步，请在工作台项目页上传替换该文件。");
                                    errors++;
                                    continue;
                                }
                                client.uploadProjectFile(binding.projectId(), relPath,
                                        Files.readAllBytes(localAbs), false);
                                pushed++;
                                manifest.upsert(relPath, hashFile(localAbs, relPath),
                                        Files.size(localAbs), "file");
                            }
                        } catch (OverleafWebException failure) {
                            LOG.warning("[Ayakaleaf] 推送 " + relPath + " 失败（" + binding.projectName()
                                    + "）", failure);
                            raiseError(runtime, "推送「" + relPath + "」失败：" + failure.getMessage());
                            errors++;
                        } catch (IOException failure) {
                            LOG.warning("[Ayakaleaf] 读取待推送文件失败：" + localAbs, failure);
                            raiseError(runtime, "读取「" + relPath + "」失败：" + failure.getMessage());
                            errors++;
                        }
                    }
                }
            }

            if (deferred > 0) {
                raiseInfo(runtime, "本地部分修改将在工作台打开该项目后自动推送（当前未显示该项目）。");
            }

            // 4) Persist the manifest and (on real activity) the last-sync
            //    time. The manifest is only written when its content
            //    changed — a no-op round must not rewrite it: the
            //    manifest write is precisely the source of the watcher
            //    self-excitation loop (see [WatchServiceWatcher.drain]).
            if (manifest.isDirty()) {
                manifest.setLastSyncAtUtc(System.currentTimeMillis());
                manifest.save(localDir);
            }
            if (pulled + pushed + conflicts > 0) {
                binding.setLastSyncAtUtc(System.currentTimeMillis());
                persistBindings();
            }
            String error = errors > 0 ? errors + " 个文件同步失败，详见日志" : null;
            return new SyncCycleStats(pulled, pushed, conflicts, errors, error);
        } catch (IOException failure) {
            raiseError(runtime, "本地同步执行失败：" + failure.getMessage());
            return new SyncCycleStats(pulled, pushed, conflicts, errors, failure.getMessage());
        } finally {
            if (tempDir != null) {
                deleteRecursively(tempDir);
            }
        }
    }

    /// Pushes one text document through the [DocumentChannel]: the
    /// write goes through the embedded editor's own save channel, so
    /// online collaborators observe it in real time (FR-018). While
    /// the workbench does not show the bound project the push defers
    /// (plan decision R3 — queued, completed after the workbench opens
    /// the project).
    private static DocPushOutcome pushDocThroughChannel(BindingRuntime runtime, SyncBinding binding,
                                                        String relPath, Path localAbs) {
        WebDocumentChannel channel = WebDocumentChannel.getDefault();
        if (channel == null) {
            raiseError(runtime, "文档写入通道不可用，无法推送「" + relPath + "」。");
            return DocPushOutcome.FAILED;
        }
        if (!channel.isPageShowing(binding.projectId())) {
            return DocPushOutcome.DEFERRED;
        }
        String content;
        try {
            content = Files.readString(localAbs, StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (MalformedInputException invalidUtf8) {
            raiseError(runtime, "「" + relPath + "」不是有效的 UTF-8 文本，无法通过文档通道推送。");
            return DocPushOutcome.FAILED;
        } catch (IOException failure) {
            raiseError(runtime, "读取「" + relPath + "」失败：" + failure.getMessage());
            return DocPushOutcome.FAILED;
        }
        synchronized (CHANNEL_LOCK) {
            // The page already shows the project, so this only rebinds
            // the channel; concurrent bindings never interleave their
            // writes through the shared channel.
            channel.open(binding.projectId());
            DocumentChannel.SetDocResult result = channel.setDoc(relPath, content);
            return switch (result) {
                case APPLIED -> DocPushOutcome.APPLIED;
                case QUEUED -> DocPushOutcome.QUEUED;
                case FAILED -> {
                    raiseError(runtime, "推送「" + relPath + "」失败：编辑器保存通道未接受该写入。");
                    yield DocPushOutcome.FAILED;
                }
            };
        }
    }

    // ---------------- Web client ----------------

    /// Returns the logged-in user's cached web client, creating it on
    /// first use; the cache drops on every namespace switch.
    private static OverleafWebClient webClient(UserNamespace namespace) throws OverleafAccountException {
        OverleafWebClient client = cachedWebClient;
        if (client != null) {
            return client;
        }
        synchronized (WEB_CLIENT_LOCK) {
            client = cachedWebClient;
            if (client == null) {
                client = OverleafWebClient.forLocalUser(namespace.userName());
                cachedWebClient = client;
            }
            return client;
        }
    }

    // ---------------- Bindings persistence ----------------

    /// Persists the current bindings into the user namespace
    /// (`sync/bindings.json`); logged out, there is nothing to persist.
    private static void persistBindings() {
        UserNamespace namespace = UserNamespaceManager.current();
        if (namespace == null) {
            return;
        }
        List<SyncBinding> snapshot;
        synchronized (GATE) {
            snapshot = List.copyOf(BINDINGS);
        }
        try {
            namespace.writeText(BINDINGS_FILE, GSON.toJson(snapshot));
        } catch (IOException failure) {
            LOG.warning("[Ayakaleaf][Sync] 同步绑定列表写入失败", failure);
        }
    }

    /// Loads the persisted bindings of the given namespace; missing or
    /// malformed files yield an empty list (logged, never thrown).
    private static List<SyncBinding> loadBindings(UserNamespace namespace) {
        try {
            Optional<String> json = namespace.readText(BINDINGS_FILE);
            if (json.isEmpty()) {
                return new ArrayList<>();
            }
            List<SyncBinding> parsed = GSON.fromJson(json.get(), new TypeToken<List<SyncBinding>>() {
            }.getType());
            List<SyncBinding> bindings = new ArrayList<>();
            if (parsed != null) {
                for (SyncBinding binding : parsed) {
                    if (binding == null || binding.bindingId().isEmpty()
                            || binding.localPath().isEmpty() || binding.projectId().isEmpty()) {
                        continue;
                    }
                    bindings.add(binding);
                }
            }
            return bindings;
        } catch (IOException | JsonParseException | IllegalStateException failure) {
            LOG.warning("[Ayakaleaf][Sync] 同步绑定列表读取失败，按空列表处理", failure);
            return new ArrayList<>();
        }
    }

    // ---------------- Directory watching ----------------

    /// A handle onto one binding's local tree watch; [close] stops the
    /// watch for good.
    private interface DirectoryWatcher extends AutoCloseable {

        /// Stops the watch.
        @Override
        void close();
    }

    /// Creates the local watcher for a binding: a `WatchService` tree
    /// registration when the platform provides one, falling back to a
    /// 5-second signature poll on filesystems without a reliable
    /// watcher (remote/legacy filesystems).
    private static DirectoryWatcher createWatcher(SyncBinding binding, Runnable onChange) {
        Path root = Path.of(binding.localPath());
        try {
            return new WatchServiceWatcher(root, binding.bindingId(), onChange);
        } catch (IOException | UnsupportedOperationException | DirectoryIteratorException unavailable) {
            LOG.warning("[Ayakaleaf][Sync] 本地监听不可用，已降级为轮询（" + binding.projectName()
                    + "）：" + unavailable.getMessage());
            return new PollingWatcher(root, onChange);
        }
    }

    /// The primary watcher: a recursive `WatchService` registration —
    /// every existing subdirectory registers for create/delete/modify
    /// events, newly created directories register on the fly, and an
    /// overflow re-registers the whole tree. Events on sync's own
    /// byproducts (the manifest and its temp file, conflict copies,
    /// compile products, system noise) never fire the cycle — the
    /// manifest write would otherwise re-trigger the watcher, forming
    /// the「write manifest → trigger → download zip → write manifest」
    /// self-excitation loop that exhausts the server's zip-download
    /// rate limit (HTTP 429) within seconds.
    private static final class WatchServiceWatcher implements DirectoryWatcher {

        /// The platform watch service feeding the event loop.
        private final WatchService watchService;

        /// The watched tree root.
        private final Path root;

        /// Maps each active watch key back to its watched directory.
        private final Map<WatchKey, Path> keys = new HashMap<>();

        /// The daemon thread draining the watch service.
        private final Thread thread;

        /// Set by [close] to stop the event loop.
        private volatile boolean closed;

        WatchServiceWatcher(Path root, String bindingId, Runnable onChange) throws IOException {
            this.root = root;
            this.watchService = FileSystems.getDefault().newWatchService();
            registerTree(root);
            this.thread = new Thread(() -> loop(onChange), "ayaka-sync-watch-" + bindingId);
            this.thread.setDaemon(true);
            this.thread.start();
        }

        /// Registers the directory and all of its subdirectories.
        private void registerTree(Path directory) throws IOException {
            register(directory);
            try (Stream<Path> stream = Files.walk(directory, 1)) {
                for (Path child : (Iterable<Path>) stream::iterator) {
                    if (Files.isDirectory(child) && !child.equals(directory)) {
                        register(child);
                    }
                }
            }
        }

        /// Registers one directory with the watch service.
        private void register(Path directory) throws IOException {
            WatchKey key = directory.register(watchService,
                    StandardWatchEventKinds.ENTRY_CREATE,
                    StandardWatchEventKinds.ENTRY_DELETE,
                    StandardWatchEventKinds.ENTRY_MODIFY);
            keys.put(key, directory);
        }

        /// The watch loop; exits when closed, when the service dies or
        /// when the root becomes unwatchable (the 30-second poll keeps
        /// pulling remote changes either way).
        private void loop(Runnable onChange) {
            while (!closed) {
                WatchKey key;
                try {
                    key = watchService.take();
                } catch (InterruptedException | ClosedWatchServiceException closedNow) {
                    return;
                }
                if (!drain(key, onChange)) {
                    return;
                }
            }
        }

        /// Consumes one event batch: registers newly created
        /// directories, re-registers the tree on overflow, fires the
        /// debounce trigger only when an event touched a synced file;
        /// returns whether the loop should continue.
        private boolean drain(WatchKey key, Runnable onChange) {
            Path directory = keys.get(key);
            if (directory == null) {
                key.cancel();
                return !closed;
            }
            boolean overflow = false;
            boolean relevant = false;
            for (WatchEvent<?> event : key.pollEvents()) {
                if (event.kind() == StandardWatchEventKinds.OVERFLOW) {
                    overflow = true;
                    continue;
                }
                if (!(event.context() instanceof Path context)) {
                    continue;
                }
                Path absolute = directory.resolve(context);
                if (event.kind() == StandardWatchEventKinds.ENTRY_CREATE) {
                    try {
                        if (Files.isDirectory(absolute)) {
                            registerTree(absolute);
                        }
                    } catch (IOException | DirectoryIteratorException unreadable) {
                        // A transient race (directory already gone) is fine;
                        // the poll cycle reconciles whatever was missed.
                    }
                }
                // Sync's own byproducts (manifest and temp file, conflict
                // copies, compile products, system noise) never trigger a
                // cycle; only a genuine synced-file event fires the debounce.
                if (!relevant && !isWatcherEventExcluded(root, absolute)) {
                    relevant = true;
                }
            }
            boolean valid = key.reset();
            if (overflow) {
                // The event buffer overflowed: re-register the whole tree
                // and let the full comparison reconcile the rest.
                for (WatchKey stale : keys.keySet()) {
                    stale.cancel();
                }
                keys.clear();
                try {
                    registerTree(root);
                } catch (IOException | DirectoryIteratorException dead) {
                    LOG.warning("[Ayakaleaf][Sync] 本地监听已停止（目录不可用）：" + dead.getMessage());
                    return false;
                }
                // An overflow lost unknown events: treat it as relevant so
                // the cycle reconciles whatever was missed.
                relevant = true;
            }
            if (!valid) {
                keys.remove(key);
            }
            if (relevant) {
                onChange.run();
            }
            return !closed && (!valid || !keys.isEmpty());
        }

        @Override
        public void close() {
            closed = true;
            try {
                watchService.close();
            } catch (IOException ignored) {
                // Closing is best-effort; the daemon thread exits anyway.
            }
        }
    }

    /// The fallback watcher: a 5-second directory signature poll
    /// (relative path + size + modification time per file); a changed
    /// signature fires the same debounce trigger as the primary
    /// watcher.
    private static final class PollingWatcher implements DirectoryWatcher {

        /// The handle of the periodic signature-poll task; cancelled by [close].
        private final ScheduledFuture<?> future;

        PollingWatcher(Path root, Runnable onChange) {
            // The first observation only records the baseline; only a
            // changed signature afterwards fires the debounce trigger.
            String[] lastSignature = {null};
            future = WATCH_POLLER.scheduleAtFixedRate(() -> {
                String signature = directorySignature(root);
                if (lastSignature[0] == null) {
                    lastSignature[0] = signature;
                    return;
                }
                if (!signature.equals(lastSignature[0])) {
                    lastSignature[0] = signature;
                    onChange.run();
                }
            }, WATCH_POLL_FALLBACK_MILLIS, WATCH_POLL_FALLBACK_MILLIS, TimeUnit.MILLISECONDS);
        }

        /// Computes the directory signature: one line per synced file
        /// (excluded files — the manifest above all — never appear, or
        /// each round's manifest write would change the signature and
        /// self-excite the fallback poll) with its relative path, size
        /// and modification time.
        private static String directorySignature(Path root) {
            StringBuilder builder = new StringBuilder();
            try (Stream<Path> stream = Files.walk(root)) {
                for (Path path : (Iterable<Path>) () -> stream.filter(Files::isRegularFile).iterator()) {
                    String relPath = normalizeRelativePath(
                            root.relativize(path).toString().replace('\\', '/'));
                    if (relPath == null || isExcludedLocalFile(relPath)) {
                        continue;
                    }
                    try {
                        builder.append(relPath).append(':')
                                .append(Files.size(path)).append(':')
                                .append(Files.getLastModifiedTime(path).toMillis()).append('\n');
                    } catch (IOException unreadable) {
                        // A file that vanished mid-scan just skips this round.
                    }
                }
            } catch (IOException | DirectoryIteratorException gone) {
                // The root is unavailable; the signature stays empty and
                // the next poll re-baselines when it returns.
            }
            return builder.toString();
        }

        @Override
        public void close() {
            future.cancel(false);
        }
    }

    // ---------------- File tools ----------------

    /// Extracts the project zip into the temp directory and returns the
    /// project-relative path → extracted file mapping; directory
    /// entries and illegal paths are skipped with a warning.
    private static Map<String, Path> extractZip(byte[] zipBytes, Path tempDir) throws IOException {
        Map<String, Path> files = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                String relPath = normalizeRelativePath(entry.getName());
                if (relPath == null) {
                    LOG.warning("[Ayakaleaf][Sync] 项目 zip 中存在非法路径条目，已跳过：" + entry.getName());
                    continue;
                }
                Path target = tempDir.resolve(relPath);
                Files.createDirectories(target.getParent());
                Files.copy(zip, target, StandardCopyOption.REPLACE_EXISTING);
                files.put(relPath, target);
            }
        } catch (ZipException broken) {
            throw new IOException("项目 zip 解压失败：" + broken.getMessage(), broken);
        }
        return files;
    }

    /// Scans the bound directory and returns the project-relative path
    /// → local file mapping, excluding manifest/conflict/compile/system
    /// files; an unavailable directory yields an empty map (pull-only
    /// round, the watcher already warned).
    private static Map<String, Path> scanLocalFiles(Path root) {
        Map<String, Path> files = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        try (Stream<Path> stream = Files.walk(root)) {
            for (Path path : (Iterable<Path>) () -> stream.filter(Files::isRegularFile).iterator()) {
                String relPath = normalizeRelativePath(
                        root.relativize(path).toString().replace('\\', '/'));
                if (relPath == null || isExcludedLocalFile(relPath)) {
                    continue;
                }
                files.put(relPath, path);
            }
        } catch (IOException | DirectoryIteratorException failure) {
            LOG.warning("[Ayakaleaf][Sync] 本地同步目录扫描失败（" + root + "）：" + failure.getMessage());
        }
        return files;
    }

    /// Returns whether a watcher event on the given path should be
    /// ignored: paths outside the watched root, paths that fail
    /// normalization and every excluded local file (the manifest and
    /// its temp file, conflict copies, compile products, system
    /// noise) never trigger a cycle. Without this filter the manifest
    /// write at the end of each round re-triggers the watcher, forming
    /// the self-excitation loop that exhausts the server's
    /// zip-download rate limit (HTTP 429).
    private static boolean isWatcherEventExcluded(Path root, Path absolute) {
        String relPath = normalizeRelativePath(
                root.relativize(absolute).toString().replace('\\', '/'));
        return relPath == null || isExcludedLocalFile(relPath);
    }

    /// Returns whether a local file is excluded from sync: the manifest
    /// itself, conflict copies, Office lock files, sync-teX artifacts,
    /// system noise and LaTeX compile products.
    private static boolean isExcludedLocalFile(String relPath) {
        String fileName = relPath.contains("/")
                ? relPath.substring(relPath.lastIndexOf('/') + 1) : relPath;
        // Prefix match also covers the atomic-replace temp file
        // (`.ayaka-sync.json*.tmp`) so it neither triggers the watcher
        // nor slips into the push candidates mid-save.
        if (fileName.toLowerCase(Locale.ROOT).startsWith(SyncManifest.FILE_NAME)) {
            return true;
        }
        if (CONFLICT_COPY_PATTERN.matcher(fileName).find()) {
            return true;
        }
        if ("Thumbs.db".equalsIgnoreCase(fileName) || "desktop.ini".equalsIgnoreCase(fileName)) {
            return true;
        }
        if (fileName.startsWith("~$")) {
            return true;
        }
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".synctex.gz") || lower.endsWith(".synctex(busy)")) {
            return true;
        }
        String extension = extensionOf(fileName);
        return EXCLUDED_EXTENSIONS.contains(extension);
    }

    /// Returns whether the path is a text document written through the
    /// editor save channel (the reference implementation's extension
    /// set; everything else counts as binary). Shared with the MCP tool
    /// registry, which applies the same text/binary split to agent
    /// writes and uploads.
    public static boolean isDocFile(String relPath) {
        return DOC_EXTENSIONS.contains(extensionOf(relPath));
    }

    /// Returns the lowercased extension (with dot) of a path, or an
    /// empty string when it has none.
    private static String extensionOf(String path) {
        int dot = path.lastIndexOf('.');
        return dot < 0 ? "" : path.substring(dot).toLowerCase(Locale.ROOT);
    }

    /// Returns the manifest kind of a path: `"doc"` for text documents,
    /// `"file"` for binaries.
    private static String kindOf(String relPath) {
        return isDocFile(relPath) ? "doc" : "file";
    }

    /// Computes the sync hash: text documents hash their LF-normalized
    /// UTF-8 content (a Windows CRLF save never registers as a change
    /// against the LF-stored remote document), invalid UTF-8 falls back
    /// to binary hashing; binaries hash their raw bytes.
    private static String hashFile(Path absPath, String relPath) throws IOException {
        if (isDocFile(relPath)) {
            try {
                String text = Files.readString(absPath, StandardCharsets.UTF_8).replace("\r\n", "\n");
                return sha256Hex(text.getBytes(StandardCharsets.UTF_8));
            } catch (MalformedInputException invalidUtf8) {
                // Not valid UTF-8: hash the raw bytes below.
            }
        }
        return sha256Hex(Files.readAllBytes(absPath));
    }

    /// Returns the SHA-256 hex digest of the bytes.
    private static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    /// Reads a file as LF-normalized UTF-8 bytes (for uploading new
    /// text documents).
    private static byte[] readNormalizedUtf8(Path path) throws IOException {
        return Files.readString(path, StandardCharsets.UTF_8)
                .replace("\r\n", "\n")
                .getBytes(StandardCharsets.UTF_8);
    }

    /// Copies a file, creating missing parent directories.
    private static void copyFile(Path source, Path target) throws IOException {
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
    }

    /// Creates the kept-both conflict copy
    /// `名称.conflict-YYYYMMDD-HHMMSS.扩展名` of the local file
    /// (appending `-2`, `-3`, … on name collisions); the original stays
    /// in place for the caller to overwrite (FR-017).
    private static void makeConflictCopy(Path localAbs) throws IOException {
        Path directory = localAbs.getParent();
        if (directory == null) {
            throw new IOException("无法定位冲突副本目录：" + localAbs);
        }
        String name = localAbs.getFileName().toString();
        String base = name;
        String extension = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            base = name.substring(0, dot);
            extension = name.substring(dot);
        }
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        Path candidate = directory.resolve(base + ".conflict-" + stamp + extension);
        for (int i = 2; Files.exists(candidate); i++) {
            candidate = directory.resolve(base + ".conflict-" + stamp + "-" + i + extension);
        }
        Files.copy(localAbs, candidate);
    }

    /// Normalizes a project-relative path: `/`-separated, trimmed
    /// segments; `null` for empty paths, `.`/`..` segments or segments
    /// with characters illegal in file names. Shared with the MCP tool
    /// registry, which validates agent-supplied paths with the same
    /// rules the sync engine applies to zip entries.
    public static @Nullable String normalizeRelativePath(String raw) {
        if (raw.isBlank()) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        for (String segment : raw.replace('\\', '/').split("/")) {
            String trimmed = segment.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (".".equals(trimmed) || "..".equals(trimmed)) {
                return null;
            }
            if (trimmed.chars().anyMatch(FolderSyncService::isInvalidFileNameChar)) {
                return null;
            }
            parts.add(trimmed);
        }
        return parts.isEmpty() ? null : String.join("/", parts);
    }

    /// Returns whether the code point is illegal in a file name
    /// (control characters and Windows-reserved characters).
    private static boolean isInvalidFileNameChar(int codePoint) {
        if (codePoint < 0x20) {
            return true;
        }
        return "\"<>|:*?".indexOf(codePoint) >= 0;
    }

    /// Deletes a directory tree recursively, best-effort.
    private static void deleteRecursively(Path directory) {
        try (Stream<Path> stream = Files.walk(directory)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // A locked temp file stays behind; the OS temp cleaner
                    // eventually removes it.
                }
            });
        } catch (IOException ignored) {
            // The temp directory is already gone or locked; nothing to do.
        }
    }

    // ---------------- Notices ----------------

    /// Registers a sync-notice listener (conflicts, errors, info).
    ///
    /// @param listener the listener, invoked on cycle threads
    public static void addNoticeListener(Consumer<SyncNotice> listener) {
        NOTICE_LISTENERS.add(listener);
    }

    /// Removes a previously registered notice listener.
    ///
    /// @param listener the listener
    public static void removeNoticeListener(Consumer<SyncNotice> listener) {
        NOTICE_LISTENERS.remove(listener);
    }

    /// Registers a bindings-changed listener (bind, unbind, pause
    /// toggle, last-sync update).
    ///
    /// @param listener the listener, invoked on cycle or UI threads
    public static void addBindingsChangedListener(Runnable listener) {
        BINDINGS_LISTENERS.add(listener);
    }

    /// Removes a previously registered bindings-changed listener.
    ///
    /// @param listener the listener
    public static void removeBindingsChangedListener(Runnable listener) {
        BINDINGS_LISTENERS.remove(listener);
    }

    /// Notifies the bindings listeners, isolating their failures.
    private static void fireBindingsChanged() {
        for (Runnable listener : BINDINGS_LISTENERS) {
            try {
                listener.run();
            } catch (RuntimeException failure) {
                LOG.warning("[Ayakaleaf][Sync] 绑定列表监听器执行失败", failure);
            }
        }
    }

    /// Fires a conflict notice; conflicts are never throttled (FR-017
    /// requires the explicit notice for every occurrence).
    private static void raiseConflict(BindingRuntime runtime, String message) {
        LOG.warning("[Ayakaleaf][Sync][Conflict] " + message);
        fireNotice(new SyncNotice(SyncNoticeKind.CONFLICT,
                runtime.binding.bindingId(), runtime.binding.projectName(), message));
    }

    /// Fires an error notice throttled to one identical message per 10
    /// minutes per binding (FR-019), so a 30-second poll never spams.
    private static void raiseError(BindingRuntime runtime, String message) {
        LOG.warning("[Ayakaleaf][Sync] " + runtime.binding.projectName() + "：" + message);
        long now = System.currentTimeMillis();
        synchronized (runtime) {
            if (now - runtime.lastErrorNoticeMillis < NOTICE_THROTTLE_MILLIS
                    && message.equals(runtime.lastErrorMessage)) {
                return;
            }
            runtime.lastErrorNoticeMillis = now;
            runtime.lastErrorMessage = message;
        }
        fireNotice(new SyncNotice(SyncNoticeKind.ERROR,
                runtime.binding.bindingId(), runtime.binding.projectName(), message));
    }

    /// Fires an info notice with the same 10-minute throttle as errors
    /// (info would otherwise repeat on every poll while its cause —
    /// e.g. an un-replaced binary — persists).
    private static void raiseInfo(BindingRuntime runtime, String message) {
        long now = System.currentTimeMillis();
        synchronized (runtime) {
            if (now - runtime.lastInfoNoticeMillis < NOTICE_THROTTLE_MILLIS
                    && message.equals(runtime.lastInfoMessage)) {
                return;
            }
            runtime.lastInfoNoticeMillis = now;
            runtime.lastInfoMessage = message;
        }
        LOG.info("[Ayakaleaf][Sync] " + runtime.binding.projectName() + "：" + message);
        fireNotice(new SyncNotice(SyncNoticeKind.INFO,
                runtime.binding.bindingId(), runtime.binding.projectName(), message));
    }

    /// Notifies the notice listeners, isolating their failures.
    private static void fireNotice(SyncNotice notice) {
        for (Consumer<SyncNotice> listener : NOTICE_LISTENERS) {
            try {
                listener.accept(notice);
            } catch (RuntimeException failure) {
                LOG.warning("[Ayakaleaf][Sync] 通知监听器执行失败", failure);
            }
        }
    }

    /// Applies the progressive rate-limit backoff when the failure
    /// message mentions HTTP 429: the first hit backs off 3 minutes,
    /// consecutive hits double it up to a 12-minute cap; returns the
    /// applied backoff (0 when the failure is not a rate limit).
    private static long applyRateLimitBackoff(BindingRuntime runtime, @Nullable String message) {
        if (!isRateLimited(message)) {
            return 0;
        }
        runtime.backoffStreak++;
        long backoffMillis = Math.min(
                RATE_LIMIT_BACKOFF_MILLIS << Math.min(runtime.backoffStreak - 1, 2),
                RATE_LIMIT_BACKOFF_CAP_MILLIS);
        runtime.backoffUntilMillis = System.currentTimeMillis() + backoffMillis;
        LOG.warning("[Ayakaleaf][Sync] " + runtime.binding.projectName()
                + "：服务端限流（HTTP 429），暂停同步 " + (backoffMillis / 60_000) + " 分钟后自动恢复");
        return backoffMillis;
    }

    /// Returns whether the message indicates a server rate limit.
    private static boolean isRateLimited(@Nullable String message) {
        return message != null && message.contains("429");
    }
}
