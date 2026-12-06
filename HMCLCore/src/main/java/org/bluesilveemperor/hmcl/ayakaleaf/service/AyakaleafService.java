// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.service;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.bluesilveemperor.hmcl.ayakaleaf.container.ContainerEngine;
import org.bluesilveemperor.hmcl.ayakaleaf.container.EngineDiscovery;
import org.bluesilveemperor.hmcl.ayakaleaf.container.EngineResult;
import org.bluesilveemperor.hmcl.ayakaleaf.container.NoEngineException;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// Deploys and manages the AyakaLeaf LaTeX service stack on the local
/// container engine, following the docker-run style orchestration of the
/// reference implementation (plan decision D1).
///
/// All methods are <b>blocking</b> and must be called from an I/O scheduler
/// (see `Schedulers.io()`), never on the JavaFX application thread. Progress
/// and error texts are localized through the [Localizer] seam bound at
/// initialization; failures surface as [AyakaleafException] with
/// user-presentable messages, a missing engine as [NoEngineException]
/// carrying platform installation guidance, and user cancellation as
/// `java.util.concurrent.CancellationException`.
///
/// Lifecycle state is tracked in [AyakaleafStatus]; start and stop runs
/// broadcast their transitions there for the UI to subscribe to.
@NotNullByDefault
public final class AyakaleafService {

    private AyakaleafService() {
    }

    /// The shared probe HTTP client: any HTTP response counts as alive.
    private static final HttpClient PROBE_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(ContainerConstants.PROBE_REQUEST_TIMEOUT_MILLIS))
            .build();

    /// The live configuration seam, set once during launcher initialization.
    private static volatile AyakaleafConfig config;

    /// Whether the interface language switch passed its last self-check;
    /// reset at every start and re-verified once the readiness probe passes.
    private static volatile boolean languageSwitchAvailable;

    /// Whether a Pandoc probe ran against the current service process; the
    /// cache resets at every start and stop (US3 / FR-013).
    private static volatile boolean pandocProbed;

    /// Whether the Overleaf image bundles the Pandoc converter, from the
    /// last probe.
    private static volatile boolean pandocAvailable;

    /// The first `pandoc --version` line of the last probe (e.g.
    /// `pandoc 3.9`), or `null` before a successful probe.
    private static volatile @Nullable String pandocVersion;

    /// The text formatter, bound together with the configuration; falls back
    /// to returning the raw key so an uninitialized service stays observable.
    private static volatile Localizer localizer = (key, args) -> key;

    /// Binds the configuration and text formatter seams and restores the
    /// persisted lifecycle state. Called once by the settings manager during
    /// startup.
    ///
    /// @param cfg the live settings store backing all service operations
    /// @param text the localizer formatting progress and error messages
    public static void initialize(AyakaleafConfig cfg, Localizer text) {
        config = cfg;
        localizer = text;
        AyakaleafStatus.resetTo(cfg.isDeployed() ? AyakaleafStatus.STOPPED : AyakaleafStatus.NOT_DEPLOYED);
    }

    /// Formats an i18n key through the bound localizer.
    private static String tr(String key, Object... args) {
        return localizer.format(key, args);
    }

    /// Returns the bound configuration seam, or `null` before
    /// [initialize]; callers in HMCLCore (e.g. the MCP tool registry)
    /// use it to read read-only configuration views without depending
    /// on the settings module.
    public static @Nullable AyakaleafConfig config() {
        return config;
    }

    /// Returns the bound configuration.
    ///
    /// @throws IllegalStateException when the service has not been initialized
    private static AyakaleafConfig requireConfig() {
        AyakaleafConfig cfg = config;
        if (cfg == null) {
            throw new IllegalStateException("AyakaleafService has not been initialized");
        }
        return cfg;
    }

    /// Returns the current lifecycle status of the service stack.
    public static AyakaleafStatus status() {
        return AyakaleafStatus.current();
    }

    /// Returns the local base URL of the Overleaf web UI.
    public static String baseUrl() {
        return "http://localhost:" + requireConfig().getPort();
    }

    /// Returns the local workbench entry URL for the given interface
    /// language preference: the language's port when enabled, the base
    /// (English) port otherwise.
    ///
    /// @param lang the preferred language code; normalized before lookup
    /// @return the `http://localhost:{port}` URL of the language
    public static String baseUrlForLanguage(String lang) {
        AyakaleafConfig cfg = requireConfig();
        List<String> enabled = AyakaLanguages.parseEnabled(cfg.getEnabledLanguages());
        return "http://localhost:" + AyakaLanguages.portForLanguage(cfg.getPort(), enabled, lang);
    }

    /// Returns the base HTTP port of the Overleaf web UI; every enabled
    /// language occupies the following consecutive ports.
    public static int port() {
        return requireConfig().getPort();
    }

    /// Returns the ordered list of enabled interface language codes, `en`
    /// first.
    public static List<String> enabledLanguages() {
        return AyakaLanguages.parseEnabled(requireConfig().getEnabledLanguages());
    }

    /// Returns whether the collaboration network hides this machine's real
    /// IP (all traffic relays through the public nodes).
    public static boolean collabHideIp() {
        return requireConfig().isCollabHideIp();
    }

    /// Returns the user's extra EasyTier peer nodes, comma/semicolon/space
    /// separated; empty when unset.
    public static String collabCustomNodes() {
        return requireConfig().getCollabCustomNodes();
    }

    /// Returns whether the interface language switch passed its last
    /// self-check; the static result resets with the launcher process
    /// while the container keeps its patches, so UIs should re-confirm a
    /// still-running service through [refreshLanguageSwitchAvailability].
    public static boolean isLanguageSwitchAvailable() {
        return languageSwitchAvailable;
    }

    /// Re-runs the language-switch self-check with a short timeout so the
    /// UI can re-confirm a still-running service after a launcher restart.
    public static void refreshLanguageSwitchAvailability() {
        try {
            ContainerEngine engine = EngineDiscovery.findEngine();
            verifyLanguageSwitch(engine, message -> {
            }, 5_000);
        } catch (NoEngineException missingEngine) {
            languageSwitchAvailable = false;
        }
    }

    // ------------------------------------------------------------------
    // Pandoc conversion probe (US3 / FR-013)
    // ------------------------------------------------------------------

    /// Returns whether the last probe found Pandoc inside the Overleaf
    /// image, i.e. whether Word / Markdown document import can convert.
    public static boolean isPandocAvailable() {
        return pandocAvailable;
    }

    /// Returns the version line of the in-container Pandoc from the last
    /// probe (e.g. `pandoc 3.9`), or `null` when unavailable or not yet
    /// probed.
    public static @Nullable String getPandocVersion() {
        return pandocVersion;
    }

    /// Returns whether a Pandoc probe ran against the current service
    /// process; the settings page uses this to decide whether an
    /// already-running service still needs a background re-probe.
    public static boolean isPandocProbed() {
        return pandocProbed;
    }

    /// Re-probes the in-container Pandoc installation without a service
    /// run, for the settings page while an already-running service
    /// outlived the launcher process; a missing engine only resets the
    /// cache.
    public static void refreshPandocAvailability() {
        try {
            probePandoc(EngineDiscovery.findEngine());
        } catch (NoEngineException missingEngine) {
            pandocProbed = false;
            pandocAvailable = false;
            pandocVersion = null;
        }
    }

    /// Probes `pandoc --version` inside the Overleaf container (15-second
    /// budget) and caches the result for the settings page. A missing
    /// Pandoc only logs a warning: the service keeps starting and every
    /// non-conversion feature stays unaffected (FR-013).
    private static void probePandoc(ContainerEngine engine) {
        pandocProbed = true;
        EngineResult result = engine.exec(ContainerConstants.OVERLEAF_CONTAINER,
                List.of("pandoc", "--version"), 15_000);
        String stdout = result.stdout();
        if (!result.isSuccess() || stdout.isBlank()) {
            pandocAvailable = false;
            pandocVersion = null;
            LOG.warning("[AyakaLeaf] Pandoc unavailable: the Overleaf image does not bundle the converter"
                    + (result.isSuccess() ? "" : " (" + result.getErrorText().trim() + ")"));
            return;
        }
        String firstLine = stdout.split("\n", 2)[0].trim();
        if (firstLine.isEmpty()) {
            pandocAvailable = false;
            pandocVersion = null;
            LOG.warning("[AyakaLeaf] Pandoc unavailable: the version probe returned no output");
            return;
        }
        pandocAvailable = true;
        pandocVersion = firstLine;
        LOG.info("[AyakaLeaf] Pandoc available: " + firstLine);
    }

    /// Returns the Overleaf image reference in use: the configured override
    /// when non-blank, otherwise the default pinned image.
    public static String effectiveOverleafImage() {
        String override = requireConfig().getOverleafImage().trim();
        return override.isEmpty() ? ContainerConstants.DEFAULT_OVERLEAF_IMAGE : override;
    }

    /// Returns the images required by the current configuration, ordered
    /// small-to-large so quick failures surface before the big Overleaf pull.
    public static List<String> requiredImages() {
        AyakaleafConfig cfg = requireConfig();
        List<String> images = new ArrayList<>();
        images.add(ContainerConstants.MONGO_IMAGE);
        images.add(ContainerConstants.REDIS_IMAGE);
        if (cfg.isGitBridgeEnabled()) {
            images.add(ContainerConstants.DEFAULT_GIT_BRIDGE_IMAGE);
        }
        images.add(effectiveOverleafImage());
        return images;
    }

    /// Returns the data volumes required by the current configuration: the
    /// four base volumes plus the Git-Bridge volume when that sidecar is enabled.
    public static List<String> activeDataVolumes() {
        AyakaleafConfig cfg = requireConfig();
        List<String> volumes = new ArrayList<>(ContainerConstants.BASE_DATA_VOLUMES);
        if (cfg.isGitBridgeEnabled()) {
            volumes.add(ContainerConstants.VOLUME_GIT_BRIDGE_DATA);
        }
        return volumes;
    }

    // ------------------------------------------------------------------
    // Deployment
    // ------------------------------------------------------------------

    /// Deploys the embedded runtime: engine discovery, per-image online pull
    /// (already-present images, including tar-imported ones, are skipped),
    /// then idempotent creation of the data volumes and the service network.
    ///
    /// The deployed flag is persisted only after every step succeeded, so a
    /// cancelled or failed run leaves no half-deployed state behind (a rerun
    /// resumes at the first missing piece).
    ///
    /// @param progress receives localized step descriptions; called on the worker thread
    /// @param cancelToken cooperative cancellation shared with the UI
    /// @throws NoEngineException when no container engine is available; the message
    ///         carries platform installation guidance
    /// @throws AyakaleafException when an engine command fails
    public static void deploy(Consumer<String> progress, CancelToken cancelToken)
            throws NoEngineException, AyakaleafException {
        AyakaleafConfig cfg = requireConfig();

        progress.accept(tr("ayaka.deploy.step.check_engine"));
        ContainerEngine engine = EngineDiscovery.findEngine();

        progress.accept(tr("ayaka.deploy.step.check_images"));
        for (String image : requiredImages()) {
            cancelToken.throwIfCancelled();
            if (engine.imageExists(image)) {
                progress.accept(tr("ayaka.deploy.step.image_ready", image));
                continue;
            }
            progress.accept(tr("ayaka.deploy.step.pull_image", image));
            EngineResult result = engine.pull(image);
            if (!result.isSuccess()) {
                throw new AyakaleafException(tr("ayaka.deploy.error.pull_failed", image) + "\n" + result.getErrorText());
            }
        }

        ensureVolumes(engine, progress, cancelToken);
        ensureNetwork(engine, progress, cancelToken);

        cfg.setDeployed(true);
        AyakaleafStatus.transitionTo(AyakaleafStatus.STOPPED);
        progress.accept(tr("ayaka.deploy.step.done"));
    }

    /// Creates the configured data volumes, skipping existing ones.
    private static void ensureVolumes(ContainerEngine engine, Consumer<String> progress, CancelToken cancelToken)
            throws AyakaleafException {
        progress.accept(tr("ayaka.deploy.step.create_volumes"));
        for (String volume : activeDataVolumes()) {
            cancelToken.throwIfCancelled();
            if (engine.volumeExists(volume)) {
                continue;
            }
            EngineResult result = engine.createVolume(volume);
            if (!result.isSuccess() && !reportsAlreadyExists(result)) {
                throw new AyakaleafException(tr("ayaka.deploy.error.volume_failed", volume) + "\n" + result.getErrorText());
            }
        }
    }

    /// Creates the service network, treating an existing network as success.
    private static void ensureNetwork(ContainerEngine engine, Consumer<String> progress, CancelToken cancelToken)
            throws AyakaleafException {
        cancelToken.throwIfCancelled();
        if (engine.networkExists(ContainerConstants.NETWORK_NAME)) {
            return;
        }
        progress.accept(tr("ayaka.deploy.step.create_network"));
        EngineResult result = engine.createNetwork(ContainerConstants.NETWORK_NAME);
        if (!result.isSuccess() && !reportsAlreadyExists(result)) {
            throw new AyakaleafException(tr("ayaka.deploy.error.network_failed") + "\n" + result.getErrorText());
        }
    }

    /// Returns whether an engine failure output means the resource already
    /// exists (some engines report this instead of exiting successfully when
    /// a create races with an existing resource).
    private static boolean reportsAlreadyExists(EngineResult result) {
        String text = (result.stdout() + " " + result.stderr()).toLowerCase(Locale.ROOT);
        return text.contains("already_exists") || text.contains("already exists") || text.contains("already in use");
    }

    // ------------------------------------------------------------------
    // Start
    // ------------------------------------------------------------------

    /// Starts the service stack: idempotent resources, MongoDB (with replica
    /// set initialization), Redis, the Git-Bridge sidecar when enabled, the
    /// Overleaf container (rebuilt on configuration drift, data volumes
    /// preserved), the nginx language/branding patches, then the readiness
    /// probe loop (plan decision D12).
    ///
    /// Transitions the lifecycle status through [AyakaleafStatus]:
    /// `STARTING` while running, `RUNNING` once the probe passes, `ERROR`
    /// when any step fails or is cancelled.
    ///
    /// @param progress receives localized step descriptions; called on the worker thread
    /// @param cancelToken cooperative cancellation shared with the UI
    /// @throws NoEngineException when no container engine is available
    /// @throws AyakaleafException when an engine command fails or the probe times out
    public static void start(Consumer<String> progress, CancelToken cancelToken)
            throws NoEngineException, AyakaleafException {
        requireConfig();
        ContainerEngine engine = EngineDiscovery.findEngine();
        AyakaleafStatus.transitionTo(AyakaleafStatus.STARTING);
        try {
            doStart(engine, progress, cancelToken);
            AyakaleafStatus.transitionTo(AyakaleafStatus.RUNNING);
        } catch (AyakaleafException | RuntimeException e) {
            // CancellationException is a RuntimeException subclass and included here.
            AyakaleafStatus.transitionTo(AyakaleafStatus.ERROR);
            throw e;
        }
    }

    /// The start flow body, executed while the status is `STARTING`.
    private static void doStart(ContainerEngine engine, Consumer<String> progress, CancelToken cancelToken)
            throws AyakaleafException {
        AyakaleafConfig cfg = requireConfig();
        languageSwitchAvailable = false;
        pandocProbed = false;
        pandocAvailable = false;
        pandocVersion = null;

        progress.accept(tr("ayaka.start.step.ensure_resources"));
        ensureVolumes(engine, progress, cancelToken);
        ensureNetwork(engine, progress, cancelToken);

        // MongoDB with the replica set required for transactions.
        progress.accept(tr("ayaka.start.step.mongo"));
        startContainer(engine, ContainerConstants.MONGO_CONTAINER, List.of(
                "-d", "--name", ContainerConstants.MONGO_CONTAINER,
                "--network", ContainerConstants.NETWORK_NAME,
                "-v", ContainerConstants.VOLUME_MONGO_DATA + ":/data/db",
                "-e", "MONGO_INITDB_DATABASE=sharelatex",
                ContainerConstants.MONGO_IMAGE,
                "--replSet", "overleaf"), progress);
        initMongoReplicaSet(engine, progress, cancelToken);

        // Redis.
        progress.accept(tr("ayaka.start.step.redis"));
        startContainer(engine, ContainerConstants.REDIS_CONTAINER, List.of(
                "-d", "--name", ContainerConstants.REDIS_CONTAINER,
                "--network", ContainerConstants.NETWORK_NAME,
                "-v", ContainerConstants.VOLUME_REDIS_DATA + ":/data",
                ContainerConstants.REDIS_IMAGE), progress);

        // Expected network binding and site URL: with LAN access the stack
        // binds 0.0.0.0 and advertises the LAN IP so invite links and the
        // language switcher work for teammates; otherwise loopback only.
        String lanHost = cfg.isAllowLanAccess() ? resolveLanAddress() : "localhost";
        String bindHost = cfg.isAllowLanAccess() ? "0.0.0.0" : "127.0.0.1";
        String siteUrl = "http://" + lanHost + ":" + cfg.getPort();

        // Git-Bridge: rebuilt on every start (stateless container, data in
        // the git_bridge_data volume); leftover containers are cleaned up
        // when the feature is disabled.
        if (cfg.isGitBridgeEnabled()) {
            progress.accept(tr("ayaka.start.step.git_bridge"));
            engine.stop(ContainerConstants.GIT_BRIDGE_CONTAINER);
            engine.rm(ContainerConstants.GIT_BRIDGE_CONTAINER);
            EngineResult gitBridge = engine.run(List.of(
                    "-d", "--name", ContainerConstants.GIT_BRIDGE_CONTAINER,
                    "--network", ContainerConstants.NETWORK_NAME,
                    "-v", ContainerConstants.VOLUME_GIT_BRIDGE_DATA + ":/data/git-bridge",
                    "-e", "GIT_BRIDGE_PORT=8000",
                    "-e", "GIT_BRIDGE_API_BASE_URL=http://" + ContainerConstants.OVERLEAF_CONTAINER + ":3000/api/v0",
                    "-e", "GIT_BRIDGE_OAUTH2_SERVER=http://" + ContainerConstants.OVERLEAF_CONTAINER + ":3000",
                    "-e", "GIT_BRIDGE_POSTBACK_BASE_URL=http://" + ContainerConstants.GIT_BRIDGE_CONTAINER + ":8000",
                    "-e", "GIT_BRIDGE_ROOT_DIR=/data/git-bridge",
                    "-e", "GIT_BRIDGE_ALLOWED_CORS_ORIGINS=" + siteUrl,
                    ContainerConstants.DEFAULT_GIT_BRIDGE_IMAGE));
            if (!gitBridge.isSuccess()) {
                throw new AyakaleafException(tr("ayaka.start.error.git_bridge_failed") + "\n" + gitBridge.getErrorText());
            }
        } else if (engine.containerExists(ContainerConstants.GIT_BRIDGE_CONTAINER)) {
            engine.stop(ContainerConstants.GIT_BRIDGE_CONTAINER);
            engine.rm(ContainerConstants.GIT_BRIDGE_CONTAINER);
        }

        // The Overleaf container with ContainerProfile drift detection.
        startOverleaf(engine, cfg, bindHost, lanHost, siteUrl, progress, cancelToken);

        // nginx patches (language switch and branding); failures only warn.
        progress.accept(tr("ayaka.start.step.nginx"));
        ensureNginxPatches(engine, cfg, progress, cancelToken);

        // Symbol panel extension patch (10 categories); failures only warn.
        ensureSymbolPalettePatch(engine, progress, cancelToken);

        // Readiness probe.
        progress.accept(tr("ayaka.start.step.wait_ready"));
        waitForReady(cancelToken);

        // Post-start Pandoc probe (US3 / FR-013): the settings page
        // surfaces the Word/Markdown conversion availability; a miss only
        // warns and never blocks the running service.
        probePandoc(engine);

        // Post-start self-check of the language-switch capability: a miss
        // only warns, the service itself stays RUNNING.
        verifyLanguageSwitch(engine, progress, 30_000);
    }

    /// Runs the post-start self-check of the interface language switch:
    /// the nginx Host header must forward the full host (the `$http_host`
    /// patch, without which the web service cannot tell the language ports
    /// apart) and the language-link patch file must exist. Any miss only
    /// warns — the service itself stays `RUNNING`.
    private static void verifyLanguageSwitch(ContainerEngine engine, Consumer<String> progress, int timeoutMillis) {
        // `.` wildcards `$` so the pattern survives the exec chain.
        EngineResult hostPatch = engine.exec(ContainerConstants.OVERLEAF_CONTAINER, List.of(
                "sh", "-c", "grep -q 'proxy_set_header Host .http_host' /etc/nginx/sites-enabled/overleaf.conf"),
                timeoutMillis);
        if (!hostPatch.isSuccess()) {
            languageSwitchAvailable = false;
            LOG.warning("[AyakaLeaf] interface language switching unavailable: the nginx Host header patch is not in effect");
            progress.accept(tr("ayaka.start.warn.lang_switch_host"));
            return;
        }
        EngineResult langConf = engine.exec(ContainerConstants.OVERLEAF_CONTAINER, List.of(
                "sh", "-c", "test -f /etc/nginx/conf.d/ayaka-lang.conf"), timeoutMillis);
        if (!langConf.isSuccess()) {
            languageSwitchAvailable = false;
            LOG.warning("[AyakaLeaf] interface language switching unavailable: the language link patch is missing");
            progress.accept(tr("ayaka.start.warn.lang_switch_conf"));
            return;
        }
        languageSwitchAvailable = true;
        LOG.info("[AyakaLeaf] interface language switch self-check passed");
    }

    // ------------------------------------------------------------------
    // Symbol panel patch (US12)
    // ------------------------------------------------------------------

    /// The generated symbol panel patch script, bound from the launcher
    /// module resource at initialization; empty disables the patch.
    private static volatile String symbolPatchScript = "";

    /// Whether the last symbol panel patch run changed the bundle content;
    /// consumed once by the workbench window to refresh stale editor assets.
    private static volatile boolean symbolPatchChanged;

    /// Binds the generated symbol panel patch script read from the launcher
    /// resource (`assets/ayaka/symbol-patch.js`, produced by the reference
    /// project's `tools/ayakaleaf` generator).
    ///
    /// @param script the self-contained node patch script; empty leaves the
    ///               symbol panel in its native state
    public static void bindSymbolPatchScript(String script) {
        symbolPatchScript = script;
    }

    /// Takes and clears the one-shot "the symbol panel patch changed the
    /// bundle" marker, for the workbench window to refresh cached editor
    /// assets so the patched symbol panel becomes visible.
    public static boolean consumeSymbolPatchCacheRefresh() {
        boolean changed = symbolPatchChanged;
        symbolPatchChanged = false;
        return changed;
    }

    /// Ensures the in-container symbol panel patch is applied (idempotent,
    /// run on every start): the patch extends Overleaf's native symbol
    /// panel to LaTeX-Workshop's 10 Chinese-labelled categories (merging the
    /// native 5-category symbols). The script is gzip+base64 encoded and
    /// appended into the container in 20,000-character chunks through
    /// repeated exec calls — under the host command-line length limits —
    /// then decoded and executed with node. Failures retry twice and only
    /// warn afterwards: the service keeps starting and the panel falls back
    /// to its native state.
    private static void ensureSymbolPalettePatch(ContainerEngine engine, Consumer<String> progress, CancelToken cancelToken) {
        String script = symbolPatchScript;
        if (script == null || script.isEmpty()) {
            LOG.warning("[AyakaLeaf] symbol panel patch script missing; the symbol panel stays native");
            return;
        }

        byte[] raw = script.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(compressed)) {
            gzip.write(raw);
        } catch (IOException e) {
            LOG.warning("[AyakaLeaf] symbol panel patch compression failed; the symbol panel stays native", e);
            return;
        }
        String payload = Base64.getEncoder().encodeToString(compressed.toByteArray());
        final int chunkSize = 20_000;

        progress.accept(tr("ayaka.start.step.symbol_patch"));
        for (int attempt = 0; ; attempt++) {
            cancelToken.throwIfCancelled();
            boolean uploadFailed = false;
            for (int i = 0; i < payload.length(); i += chunkSize) {
                String chunk = payload.substring(i, Math.min(chunkSize, payload.length() - i));
                String redirect = i == 0 ? ">" : ">>";
                EngineResult upload = engine.exec(ContainerConstants.OVERLEAF_CONTAINER,
                        List.of("sh", "-c", "echo " + chunk + " " + redirect + " /tmp/ayaka-symbol-patch.b64"), 60_000);
                if (!upload.isSuccess()) {
                    uploadFailed = true;
                    break;
                }
            }
            if (uploadFailed) {
                if (attempt >= 2) {
                    LOG.warning("[AyakaLeaf] symbol panel patch upload failed; the symbol panel stays native");
                    progress.accept(tr("ayaka.start.warn.symbol_patch_upload"));
                    return;
                }
                sleep(2_000);
                continue;
            }

            EngineResult run = engine.exec(ContainerConstants.OVERLEAF_CONTAINER,
                    List.of("sh", "-c",
                            "base64 -d /tmp/ayaka-symbol-patch.b64 | gunzip > /tmp/ayaka-symbol-patch.js"
                                    + " && node /tmp/ayaka-symbol-patch.js"),
                    120_000);
            if (run.isSuccess()) {
                LOG.info("[AyakaLeaf] symbol panel patch applied: " + run.stdout().trim());
                tryMarkSymbolPatchChanged(run.stdout());
                return;
            }
            if (attempt >= 2) {
                // A failed patch never blocks the start: the symbol panel
                // falls back to its native categories.
                LOG.warning("[AyakaLeaf] symbol panel patch execution failed; the symbol panel stays native: "
                        + run.getErrorText());
                progress.accept(tr("ayaka.start.warn.symbol_patch_execute"));
                return;
            }
            sleep(2_000);
        }
    }

    /// Parses the patch script output and sets the one-shot marker when the
    /// bundle content changed, so the workbench refreshes its caches; a
    /// parse failure only skips the marker.
    private static void tryMarkSymbolPatchChanged(String stdout) {
        try {
            JsonElement root = JsonParser.parseString(stdout.trim());
            if (root.isJsonObject()) {
                JsonElement changed = root.getAsJsonObject().get("changed");
                if (changed != null && changed.isJsonPrimitive() && changed.getAsBoolean()) {
                    symbolPatchChanged = true;
                }
            }
        } catch (JsonParseException | IllegalStateException ignored) {
            // Unexpected output only skips the cache refresh marker.
        }
    }

    /// Runs the Overleaf container, rebuilding it first when the persisted
    /// ContainerProfile drifted from the currently expected configuration
    /// (port/binding changes, LAN toggle, invite secret, language mapping,
    /// Overleaf image switch or feature fingerprint changes). Data volumes
    /// are never touched.
    private static void startOverleaf(ContainerEngine engine, AyakaleafConfig cfg, String bindHost,
                                      String lanHost, String siteUrl, Consumer<String> progress, CancelToken cancelToken)
            throws AyakaleafException {
        progress.accept(tr("ayaka.start.step.overleaf"));
        String secret = cfg.getInviteTokenSecret();

        List<String> languages = AyakaLanguages.parseEnabled(cfg.getEnabledLanguages());
        List<Integer> languagePorts = new ArrayList<>();
        for (int i = 0; i < languages.size(); i++) {
            languagePorts.add(cfg.getPort() + i);
        }
        String langMapping = buildLangMapping(cfg.getPort(), languages, lanHost);

        // Feature environment (registration policy + Pro features) and its
        // fingerprint: any feature change changes the fingerprint, which
        // drifts the container signature and rebuilds the container.
        FeatureEnvironment featureEnv = FeatureEnvironment.build(cfg);

        StringBuilder portsJoined = new StringBuilder();
        for (int i = 0; i < languagePorts.size(); i++) {
            if (i > 0) {
                portsJoined.append(',');
            }
            portsJoined.append(languagePorts.get(i));
        }
        String image = effectiveOverleafImage();
        String profile = bindHost + ":" + portsJoined + "|" + siteUrl + "|" + secret + "|"
                + langMapping + "|" + image + "|" + featureEnv.fingerprint();

        if (!profile.equals(cfg.getContainerProfile()) && engine.containerExists(ContainerConstants.OVERLEAF_CONTAINER)) {
            progress.accept(tr("ayaka.start.step.recreate"));
            engine.stop(ContainerConstants.OVERLEAF_CONTAINER);
            EngineResult rm = engine.rm(ContainerConstants.OVERLEAF_CONTAINER);
            if (!rm.isSuccess()) {
                throw new AyakaleafException(tr("ayaka.start.error.recreate_failed") + "\n" + rm.getErrorText());
            }
        }
        cancelToken.throwIfCancelled();

        List<String> runArgs = new ArrayList<>();
        runArgs.add("-d");
        runArgs.add("--name");
        runArgs.add(ContainerConstants.OVERLEAF_CONTAINER);
        runArgs.add("--network");
        runArgs.add(ContainerConstants.NETWORK_NAME);
        for (int port : languagePorts) {
            runArgs.add("-p");
            runArgs.add(bindHost + ":" + port + ":80");
        }
        runArgs.add("-v");
        runArgs.add(ContainerConstants.VOLUME_OVERLEAF_DATA + ":/var/lib/overleaf/data");
        runArgs.add("-v");
        runArgs.add(ContainerConstants.VOLUME_OVERLEAF_LOGS + ":/var/log/overleaf");
        runArgs.add("-e");
        runArgs.add("OVERLEAF_INVITE_TOKEN_SECRET=" + secret);
        runArgs.add("-e");
        runArgs.add("OVERLEAF_MONGO_URL=mongodb://" + ContainerConstants.MONGO_CONTAINER + "/sharelatex");
        runArgs.add("-e");
        runArgs.add("OVERLEAF_REDIS_HOST=" + ContainerConstants.REDIS_CONTAINER);
        runArgs.add("-e");
        runArgs.add("REDIS_HOST=" + ContainerConstants.REDIS_CONTAINER);
        runArgs.add("-e");
        runArgs.add("OVERLEAF_REDIS_PORT=6379");
        // No SMTP is configured on a local instance: disable e-mail
        // confirmation so the banner asking to confirm the address is hidden.
        runArgs.add("-e");
        runArgs.add("EMAIL_CONFIRMATION_DISABLED=true");
        for (FeatureEnvironment.EnvVar var : featureEnv.vars()) {
            runArgs.add("-e");
            runArgs.add(var.key() + "=" + var.value().replace("\"", ""));
        }
        runArgs.add("-e");
        runArgs.add("OVERLEAF_SITE_URL=" + siteUrl);
        // The language mapping JSON contains quotes, so it travels through
        // an env file instead of the command line.
        runArgs.add("--env-file");
        runArgs.add(writeLanguageEnvFile(langMapping));
        runArgs.add(image);

        if (startContainer(engine, ContainerConstants.OVERLEAF_CONTAINER, runArgs, progress)) {
            cfg.setContainerProfile(profile);
        }
    }

    /// Starts a single container: skips it when already running, starts the
    /// existing stopped container, or creates a new one from the run arguments.
    ///
    /// @return whether a new container was created
    private static boolean startContainer(ContainerEngine engine, String name, List<String> runArgs,
                                          Consumer<String> progress) throws AyakaleafException {
        if (isContainerRunning(engine, name)) {
            return false;
        }
        if (engine.containerExists(name)) {
            EngineResult start = engine.start(name);
            if (!start.isSuccess()) {
                throw new AyakaleafException(tr("ayaka.start.error.container_failed", name) + "\n" + start.getErrorText());
            }
            return false;
        }
        EngineResult run = engine.run(runArgs);
        if (!run.isSuccess()) {
            throw new AyakaleafException(tr("ayaka.start.error.container_failed", name) + "\n" + run.getErrorText());
        }
        return true;
    }

    /// Brings the MongoDB replica set to PRIMARY state, initiating it when
    /// the stored database has not been initiated yet. Idempotent: an
    /// already-initialized replica set passes immediately.
    private static void initMongoReplicaSet(ContainerEngine engine, Consumer<String> progress, CancelToken cancelToken)
            throws AyakaleafException {
        progress.accept(tr("ayaka.start.step.mongo_replset"));
        String helloJs = "db.hello().isWritablePrimary";
        String initiateJs = "try { rs.status().ok } catch (e) { rs.initiate({_id:'overleaf',members:[{_id:0,host:'mongo:27017'}]}) }";

        for (int i = 0; i < 45; i++) {
            cancelToken.throwIfCancelled();
            EngineResult hello = engine.exec(ContainerConstants.MONGO_CONTAINER,
                    List.of("mongosh", "--quiet", "--eval", helloJs), 30_000);
            if (hello.isSuccess() && hello.stdout().contains("true")) {
                return;
            }
            if (i == 0) {
                engine.exec(ContainerConstants.MONGO_CONTAINER,
                        List.of("mongosh", "--quiet", "--eval", initiateJs), 60_000);
            }
            sleep(2_000);
        }
        throw new AyakaleafException(tr("ayaka.start.error.replset_failed"));
    }

    /// Ensures the two in-container nginx patches (idempotent, applied on
    /// every start):
    ///
    /// 1. Forward the complete `Host` header (`$host` drops the port, so the
    ///    web service could not tell the main (en) port from the +1 (zh-CN)
    ///    port when matching the interface language).
    /// 2. Write `/etc/nginx/conf.d/ayaka-lang.conf`: a `sub_filter` script
    ///    that keeps footer language links on the visiting host (otherwise
    ///    LAN users clicking the language switcher would cross hosts and
    ///    lose their session cookie), plus the branding replacements for the
    ///    upstream hard-coded titles.
    ///
    /// A failed patch never blocks the start: the language switch degrades
    /// but the service itself is unaffected.
    private static void ensureNginxPatches(ContainerEngine engine, AyakaleafConfig cfg,
                                           Consumer<String> progress, CancelToken cancelToken) {
        // 1. Host header patch.
        boolean hostPatched = false;
        for (int attempt = 0; attempt < 3 && !hostPatched; attempt++) {
            cancelToken.throwIfCancelled();
            if (attempt > 0) {
                sleep(2_000);
            }
            hostPatched = engine.exec(ContainerConstants.OVERLEAF_CONTAINER, List.of(
                    "sed", "-i", "s/Host $host;/Host $http_host;/g",
                    "/etc/nginx/sites-enabled/overleaf.conf"), 30_000).isSuccess();
        }
        if (!hostPatched) {
            LOG.warning("[AyakaLeaf] nginx Host header patch failed; language switching may be unavailable");
            progress.accept(tr("ayaka.start.warn.nginx_host"));
            return;
        }

        // 2. Language-link and branding patch, transported as base64 to
        //    avoid quoting issues through the exec chain.
        String conf = buildNginxLangConf(cfg);
        String encoded = Base64.getEncoder().encodeToString(conf.getBytes(StandardCharsets.UTF_8));
        EngineResult write = engine.exec(ContainerConstants.OVERLEAF_CONTAINER, List.of(
                "sh", "-c", "echo " + encoded + " | base64 -d > /etc/nginx/conf.d/ayaka-lang.conf"), 30_000);
        if (!write.isSuccess()) {
            LOG.warning("[AyakaLeaf] language-link patch write failed: " + write.getErrorText());
            progress.accept(tr("ayaka.start.warn.nginx_lang"));
            return;
        }

        // 3. Validate and reload. The patch file is never rolled back: its
        //    content is known-good and nginx may still be starting, so a
        //    failed reload is safely ignored (nginx reads the patched config
        //    when its processes come up).
        engine.exec(ContainerConstants.OVERLEAF_CONTAINER, List.of(
                "sh", "-c", "nginx -t && nginx -s reload || true"), 30_000);
    }

    /// Builds the `/etc/nginx/conf.d/ayaka-lang.conf` content.
    private static String buildNginxLangConf(AyakaleafConfig cfg) {
        List<String> languages = AyakaLanguages.parseEnabled(cfg.getEnabledLanguages());
        StringBuilder ports = new StringBuilder();
        for (int i = 0; i < languages.size(); i++) {
            if (i > 0) {
                ports.append("\",\"");
            }
            ports.append(cfg.getPort() + i);
        }
        String js = "(function(){var ayakaPorts=[\"" + ports + "\"];" +
                "function fix(a){try{var u=new URL(a.href);" +
                "if(u.hostname===location.hostname||ayakaPorts.indexOf(u.port)<0)return;" +
                "u.hostname=location.hostname;a.href=u.href}catch(e){}}" +
                "function run(){for(var l=document.links,i=0;i<l.length;i++)fix(l[i])}" +
                "var q=false;function s(){if(q)return;q=true;" +
                "requestAnimationFrame(function(){q=false;run()})}" +
                "new MutationObserver(s).observe(document.documentElement,{childList:true,subtree:true});s()})()";
        String brand = cfg.getAppName().isBlank() ? "AyakaLeaf" : cfg.getAppName().trim().replace("'", "");
        return "sub_filter '</head>' '<script>" + js + "</script></head>';\n" +
                "sub_filter 'Overleaf Community Edition' '" + brand + "';\n" +
                "sub_filter 'DIGITAL SCIENCE' '" + brand + "';\n" +
                "sub_filter 'Digital Science' '" + brand + "';\n" +
                "sub_filter_once off;\n";
    }

    /// Builds the `OVERLEAF_LANG_DOMAIN_MAPPING` JSON: every enabled
    /// language bound to its port on the given host. With LAN access the
    /// mapping additionally registers hidden `localhost` entries so the
    /// launcher's own workbench keeps resolving languages locally while
    /// teammates see the shareable LAN addresses.
    private static String buildLangMapping(int basePort, List<String> languages, String host) {
        StringBuilder entries = new StringBuilder();
        StringBuilder localEntries = new StringBuilder();
        for (int i = 0; i < languages.size(); i++) {
            String code = languages.get(i);
            int port = basePort + i;
            String key = AyakaLanguages.subdomainKeyFor(code);
            if (entries.length() > 0) {
                entries.append(',');
            }
            entries.append("\"").append(key).append("\":{\"lngCode\":\"").append(code)
                    .append("\",\"url\":\"http://").append(host).append(":").append(port).append("\"}");
            if (!"localhost".equals(host)) {
                if (localEntries.length() > 0) {
                    localEntries.append(',');
                }
                localEntries.append("\"").append(key).append("-local\":{\"lngCode\":\"").append(code)
                        .append("\",\"url\":\"http://localhost:").append(port).append("\",\"hide\":true}");
            }
        }
        if (localEntries.length() > 0) {
            entries.append(',').append(localEntries);
        }
        return "{" + entries + "}";
    }

    /// Writes the language mapping env file to the temporary directory.
    private static String writeLanguageEnvFile(String langMapping) throws AyakaleafException {
        try {
            Path file = Path.of(System.getProperty("java.io.tmpdir"), "ayakaleaf-overleaf-lang.env");
            Files.writeString(file, "OVERLEAF_LANG_DOMAIN_MAPPING=" + langMapping + "\n", StandardCharsets.UTF_8);
            return file.toString();
        } catch (IOException e) {
            throw new AyakaleafException(tr("ayaka.start.error.env_file_failed") + "\n" + e.getMessage());
        }
    }

    /// Polls the readiness probe until it answers or the total timeout
    /// elapses.
    private static void waitForReady(CancelToken cancelToken) throws AyakaleafException {
        long deadline = System.currentTimeMillis() + ContainerConstants.PROBE_TOTAL_TIMEOUT_MILLIS;
        while (System.currentTimeMillis() < deadline) {
            cancelToken.throwIfCancelled();
            if (probe()) {
                return;
            }
            sleep(ContainerConstants.PROBE_INTERVAL_MILLIS);
        }
        throw new AyakaleafException(tr("ayaka.start.error.probe_timeout",
                ContainerConstants.PROBE_TOTAL_TIMEOUT_MILLIS / 1000));
    }

    // ------------------------------------------------------------------
    // Stop and probe
    // ------------------------------------------------------------------

    /// Stops the service stack in reverse order (overleaf, git-bridge,
    /// redis, mongo). Containers are kept so a later start reuses them; the
    /// data volumes are never touched. Individual stop failures are logged
    /// and skipped, mirroring the reference implementation.
    ///
    /// Transitions the lifecycle status to `STOPPING`, then `STOPPED` on
    /// success or `ERROR` when the run fails.
    ///
    /// @param progress receives localized step descriptions; called on the worker thread
    /// @throws NoEngineException when no container engine is available
    /// @throws AyakaleafException when the stop run fails unexpectedly
    public static void stop(Consumer<String> progress) throws NoEngineException, AyakaleafException {
        requireConfig();
        ContainerEngine engine = EngineDiscovery.findEngine();
        AyakaleafStatus.transitionTo(AyakaleafStatus.STOPPING);
        languageSwitchAvailable = false;
        pandocProbed = false;
        pandocAvailable = false;
        pandocVersion = null;
        try {
            progress.accept(tr("ayaka.stop.step.stopping"));
            for (String name : List.of(ContainerConstants.OVERLEAF_CONTAINER, ContainerConstants.GIT_BRIDGE_CONTAINER,
                    ContainerConstants.REDIS_CONTAINER, ContainerConstants.MONGO_CONTAINER)) {
                if (!engine.containerExists(name)) {
                    continue;
                }
                EngineResult result = engine.stop(name);
                if (!result.isSuccess()) {
                    LOG.warning("[AyakaLeaf] stopping container " + name + " failed: " + result.getErrorText());
                }
            }
            AyakaleafStatus.transitionTo(AyakaleafStatus.STOPPED);
            progress.accept(tr("ayaka.stop.step.done"));
        } catch (RuntimeException e) {
            AyakaleafStatus.transitionTo(AyakaleafStatus.ERROR);
            throw e;
        }
    }

    /// Probes the web service once: any HTTP response counts as alive.
    public static boolean probe() {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl() + ContainerConstants.PROBE_PATH))
                    .timeout(Duration.ofMillis(ContainerConstants.PROBE_REQUEST_TIMEOUT_MILLIS))
                    .GET()
                    .build();
            PROBE_CLIENT.send(request, HttpResponse.BodyHandlers.discarding());
            return true;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    // ------------------------------------------------------------------
    // Queries for the service dashboard
    // ------------------------------------------------------------------

    /// Lists the service stack's containers (all states), filtered to the
    /// four known container names.
    ///
    /// @throws NoEngineException when no container engine is available
    @Unmodifiable
    public static List<ContainerInfo> listContainers() throws NoEngineException {
        ContainerEngine engine = EngineDiscovery.findEngine();
        String json = engine.psJson();
        List<ContainerInfo> containers = new ArrayList<>();
        if (json == null) {
            return containers;
        }
        List<String> serviceNames = List.of(ContainerConstants.MONGO_CONTAINER, ContainerConstants.REDIS_CONTAINER,
                ContainerConstants.OVERLEAF_CONTAINER, ContainerConstants.GIT_BRIDGE_CONTAINER);
        String trimmed = json.trim();
        if (trimmed.startsWith("[")) {
            // podman emits a single JSON array.
            collectContainers(trimmed, serviceNames, containers);
        } else {
            // docker emits one JSON object per line (NDJSON).
            for (String line : trimmed.split("\n")) {
                collectContainers(line.trim(), serviceNames, containers);
            }
        }
        return List.copyOf(containers);
    }

    /// Parses a container-listing JSON document (single object or array) and
    /// appends the matching service containers to the target list.
    private static void collectContainers(String json, List<String> serviceNames, List<ContainerInfo> target) {
        if (json.isEmpty() || json.charAt(0) != '{' && json.charAt(0) != '[') {
            return;
        }
        try {
            JsonElement root = JsonParser.parseString(json);
            if (root.isJsonArray()) {
                for (JsonElement element : root.getAsJsonArray()) {
                    if (element.isJsonObject()) {
                        collectContainer(element.getAsJsonObject(), serviceNames, target);
                    }
                }
            } else if (root.isJsonObject()) {
                collectContainer(root.getAsJsonObject(), serviceNames, target);
            }
        } catch (JsonParseException | IllegalStateException ignored) {
            // A malformed line is skipped; the rest of the listing stays usable.
        }
    }

    /// Extracts one container record from a listing object when it belongs
    /// to the service stack.
    private static void collectContainer(JsonObject object, List<String> serviceNames, List<ContainerInfo> target) {
        String name = stringMember(object, "Names");
        if (name == null) {
            JsonElement names = object.get("Names");
            if (names != null && names.isJsonArray() && names.getAsJsonArray().size() > 0) {
                JsonElement first = names.getAsJsonArray().get(0);
                name = first.isJsonPrimitive() ? first.getAsString() : null;
            }
        }
        if (name == null || !serviceNames.contains(name)) {
            return;
        }
        String image = stringMember(object, "Image");
        String status = stringMember(object, "Status");
        target.add(new ContainerInfo(name, image == null ? "" : image, status == null ? "" : status));
    }

    /// Returns a string member of the object, or `null` when absent.
    private static @Nullable String stringMember(JsonObject object, String member) {
        JsonElement element = object.get(member);
        return element != null && element.isJsonPrimitive() ? element.getAsString() : null;
    }

    // ------------------------------------------------------------------
    // Image management (US11)
    // ------------------------------------------------------------------

    /// Lists the images present on the container engine (any repository).
    ///
    /// @throws NoEngineException when no container engine is available
    @Unmodifiable
    public static List<ImageEntry> listImages() throws NoEngineException {
        ContainerEngine engine = EngineDiscovery.findEngine();
        String json = engine.imagesJson();
        List<ImageEntry> images = new ArrayList<>();
        if (json == null) {
            return List.copyOf(images);
        }
        String trimmed = json.trim();
        if (trimmed.startsWith("[")) {
            // podman emits a single JSON array.
            collectImages(trimmed, images);
        } else {
            // docker emits one JSON object per line (NDJSON).
            for (String line : trimmed.split("\n")) {
                collectImages(line.trim(), images);
            }
        }
        return List.copyOf(images);
    }

    /// Parses an image-listing JSON document (single object or array) and
    /// appends every record to the target list.
    private static void collectImages(String json, List<ImageEntry> target) {
        if (json.isEmpty() || json.charAt(0) != '{' && json.charAt(0) != '[') {
            return;
        }
        try {
            JsonElement root = JsonParser.parseString(json);
            if (root.isJsonArray()) {
                for (JsonElement element : root.getAsJsonArray()) {
                    if (element.isJsonObject()) {
                        collectImage(element.getAsJsonObject(), target);
                    }
                }
            } else if (root.isJsonObject()) {
                collectImage(root.getAsJsonObject(), target);
            }
        } catch (JsonParseException | IllegalStateException ignored) {
            // A malformed line is skipped; the rest of the listing stays usable.
        }
    }

    /// Extracts one image record from a listing object.
    private static void collectImage(JsonObject object, List<ImageEntry> target) {
        String repository = stringMember(object, "Repository");
        if (repository == null) {
            JsonElement repo = object.get("Repo");
            if (repo != null && repo.isJsonArray() && repo.getAsJsonArray().size() > 0) {
                JsonElement first = repo.getAsJsonArray().get(0);
                repository = first.isJsonPrimitive() ? first.getAsString() : null;
            }
        }
        if (repository == null || repository.isEmpty()) {
            repository = "<none>";
        }
        String tag = stringMember(object, "Tag");
        if (tag == null || tag.isEmpty()) {
            tag = "<none>";
        }
        String imageId = stringMember(object, "ID");
        if (imageId == null) {
            imageId = stringMember(object, "Id");
        }
        String size = memberAsSizeText(object, "Size");
        String createdSince = stringMember(object, "CreatedSince");
        target.add(new ImageEntry(repository, tag,
                imageId == null ? "" : imageId,
                size == null ? "" : size,
                createdSince == null ? "" : createdSince));
    }

    /// Returns the size member as display text, formatting plain byte counts
    /// with binary units; `null` when absent.
    private static @Nullable String memberAsSizeText(JsonObject object, String member) {
        JsonElement element = object.get(member);
        if (element == null || !element.isJsonPrimitive()) {
            return null;
        }
        if (element.getAsJsonPrimitive().isNumber()) {
            return humanSize(element.getAsLong());
        }
        return element.getAsString();
    }

    /// Formats a byte count with binary units, e.g. `812.4 MiB`.
    private static String humanSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double value = bytes;
        String[] units = {"KiB", "MiB", "GiB", "TiB"};
        int unit = -1;
        do {
            value /= 1024;
            unit++;
        } while (value >= 1024 && unit < units.length - 1);
        return String.format(Locale.ROOT, "%.1f %s", value, units[unit]);
    }

    /// Imports a `docker save` tarball into the engine's image store, so the
    /// contained images can be used without a registry round-trip.
    ///
    /// @param tarPath the tar archive produced by `docker save`
    /// @throws NoEngineException when no container engine is available
    /// @throws AyakaleafException when the engine rejects the archive
    public static void importImage(Path tarPath) throws NoEngineException, AyakaleafException {
        ContainerEngine engine = EngineDiscovery.findEngine();
        EngineResult result = engine.load(tarPath.toString());
        if (!result.isSuccess()) {
            throw new AyakaleafException(tr("ayaka.images.import.failed") + "\n" + result.getErrorText());
        }
    }

    /// Removes an image from the engine, deleting dangling images by id
    /// because their `<none>` reference is not addressable.
    ///
    /// @param entry the image listing entry to remove
    /// @throws NoEngineException when no container engine is available
    /// @throws AyakaleafException when the engine refuses to delete the image
    public static void removeImage(ImageEntry entry) throws NoEngineException, AyakaleafException {
        ContainerEngine engine = EngineDiscovery.findEngine();
        EngineResult result;
        if (entry.isDangling() && !entry.imageId().isEmpty()) {
            result = engine.execute(List.of("rmi", entry.imageId()), 120_000);
        } else {
            result = engine.removeImage(entry.repository(), entry.tag());
        }
        if (!result.isSuccess()) {
            throw new AyakaleafException(tr("ayaka.images.delete.failed") + "\n" + result.getErrorText());
        }
    }

    /// Returns the tail of a container log (stdout and stderr merged).
    ///
    /// @param container the container name
    /// @param tail the number of trailing lines to include
    /// @return the log text, or a localized failure notice when the engine
    ///         cannot be reached or the command fails
    public static String getLogs(String container, int tail) {
        ContainerEngine engine;
        try {
            engine = EngineDiscovery.findEngine();
        } catch (NoEngineException e) {
            return tr("ayaka.service.logs_unavailable") + "\n" + e.getMessage();
        }
        EngineResult result = engine.logs(container, tail);
        if (!result.isSuccess()) {
            return tr("ayaka.service.logs_unavailable") + "\n" + result.getErrorText();
        }
        return (result.stdout() + "\n" + result.stderr()).trim();
    }

    /// Returns whether a container exists and is running, parsed from the
    /// engine's `inspect` JSON.
    ///
    /// Exposed for the backup/restore preconditions, which refuse to touch
    /// data volumes while the stack could still be writing to them.
    public static boolean isContainerRunning(ContainerEngine engine, String name) {
        String json = engine.inspectContainer(name);
        if (json == null) {
            return false;
        }
        try {
            JsonElement root = JsonParser.parseString(json);
            JsonObject state = null;
            if (root.isJsonArray() && root.getAsJsonArray().size() > 0) {
                JsonElement first = root.getAsJsonArray().get(0);
                if (first.isJsonObject()) {
                    state = first.getAsJsonObject().getAsJsonObject("State");
                }
            } else if (root.isJsonObject()) {
                state = root.getAsJsonObject().getAsJsonObject("State");
            }
            if (state == null) {
                return false;
            }
            JsonElement running = state.get("Running");
            return running != null && running.isJsonPrimitive() && running.getAsBoolean();
        } catch (JsonParseException | IllegalStateException ignored) {
            return false;
        }
    }

    // ------------------------------------------------------------------
    // LAN access
    // ------------------------------------------------------------------

    /// Resolves this machine's LAN IPv4 address for the site URL, skipping
    /// down, loopback and tunnel interfaces, common virtual adapters
    /// (VMware/VirtualBox/Hyper-V/TAP), proxy TUN adapters (Mihomo/Clash/
    /// sing-box/WireGuard) and the `198.18.0.0/15` benchmark range those
    /// proxies use. Returns `localhost` when no usable address is found.
    public static String resolveLanAddress() {
        try {
            for (NetworkInterface nic : List.copyOf(java.util.Collections.list(NetworkInterface.getNetworkInterfaces()))) {
                if (!nic.isUp() || nic.isLoopback()) {
                    continue;
                }
                String name = nic.getName().toLowerCase(Locale.ROOT);
                if (name.contains("vethernet") || name.contains("vmware") ||
                        name.contains("virtualbox") || name.contains("loopback") ||
                        name.contains("tap-") || name.contains("tun") ||
                        name.contains("mihomo") || name.contains("clash") ||
                        name.contains("singbox") || name.contains("sing-box") ||
                        name.contains("wintun") || name.contains("wireguard")) {
                    continue;
                }
                for (java.util.Enumeration<java.net.InetAddress> addresses = nic.getInetAddresses();
                     addresses.hasMoreElements(); ) {
                    java.net.InetAddress address = addresses.nextElement();
                    if (!(address instanceof Inet4Address) || address.isLoopbackAddress()) {
                        continue;
                    }
                    String ip = address.getHostAddress();
                    if (ip.startsWith("169.254.") || ip.startsWith("198.18.") || ip.startsWith("198.19.")) {
                        continue;
                    }
                    return ip;
                }
            }
        } catch (SocketException ignored) {
            // Interface enumeration failed; fall back to localhost.
        }
        return "localhost";
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    /// Sleeps for the given milliseconds, converting an interrupt into the
    /// cooperative cancellation signal so shutdown stays responsive.
    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new java.util.concurrent.CancellationException("Interrupted while waiting");
        }
    }

    /// Matches the mongosh `updateOne` result reporting exactly one matched
    /// document; used by the admin elevation path (US5).
    private static final Pattern MATCHED_COUNT_ONE = Pattern.compile("matchedCount\\s*:\\s*1");

    /// Promotes the server account with the given email to Overleaf admin by
    /// running `mongosh` inside the mongo container (plan decision D14).
    /// Idempotent and best-effort: failures are logged, not thrown.
    ///
    /// @param email the account email generated by the account service
    /// @return whether the account was found and promoted
    public static boolean tryGrantServerAdmin(String email) {
        if (email.isBlank()) {
            return false;
        }
        ContainerEngine engine;
        try {
            engine = EngineDiscovery.findEngine();
        } catch (NoEngineException e) {
            LOG.warning("[AyakaLeaf] admin elevation skipped, no container engine: " + e.getMessage());
            return false;
        }
        String safeEmail = email.replace("\\", "\\\\").replace("'", "\\'");
        String js = "db.getSiblingDB('sharelatex').users"
                + ".updateOne({email:'" + safeEmail + "'},{$set:{isAdmin:true}})";
        EngineResult result = engine.exec(ContainerConstants.MONGO_CONTAINER,
                List.of("mongosh", "--quiet", "--eval", js), 30_000);
        if (!result.isSuccess()) {
            LOG.warning("[AyakaLeaf] admin elevation failed for " + email + ": " + result.getErrorText());
            return false;
        }
        if (!MATCHED_COUNT_ONE.matcher(result.stdout()).find()) {
            LOG.warning("[AyakaLeaf] admin elevation found no server account for " + email
                    + ": " + result.stdout().trim());
            return false;
        }
        return true;
    }
}
