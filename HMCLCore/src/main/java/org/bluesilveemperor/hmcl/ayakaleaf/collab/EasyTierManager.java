// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.collab;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafException;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaLanguages;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafService;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafStatus;
import org.bluesilveemperor.hmcl.ayakaleaf.service.CancelToken;
import org.bluesilveemperor.hmcl.ayakaleaf.service.Localizer;
import org.bluesilveemperor.hmcl.util.platform.Architecture;
import org.bluesilveemperor.hmcl.util.platform.ManagedProcess;
import org.bluesilveemperor.hmcl.util.platform.OperatingSystem;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The remote-collaboration session manager (US13, plan decision D13): a
/// host opens the local service to teammates and a guest joins through the
/// host's invite code, both backed by one EasyTier (Apache-2.0) virtual
/// network instance per session.
///
/// The discovery protocol needs no signalling server: the host's hostname
/// encodes its port structure as `ayaka-host-<mainPort>-<languageCount>`,
/// guests are named `ayaka-guest-<8 hex chars>`, and a guest scans the peer
/// list for the host, decodes the ports and establishes one local TCP port
/// forward per language port, so the guest's browser reaches the host's
/// workbench on `http://localhost:<localPort>`.
///
/// The EasyTier binaries are downloaded on first use from the official
/// release channels and verified per file against SHA-256 digests pinned
/// here (cross-checked against the reference project's pinned v2.6.4
/// values and the official GitHub release digests); any mismatch discards
/// the file and the next source is tried. The core process is hosted in a
/// [ManagedProcess] and destroyed on session stop and JVM exit, so no
/// `easytier-core` outlives the launcher under a normal shutdown.
///
/// All state is static because the launcher manages exactly one session;
/// the owner UI drives [startHost]/[join]/[stop] on a worker thread and
/// observes [addChangeListener] callbacks (fired on that worker thread).
@NotNullByDefault
public final class EasyTierManager {

    /// The host hostname prefix, followed by `<mainPort>-<languageCount>`.
    public static final String HOST_PREFIX = "ayaka-host-";

    /// The guest hostname prefix, followed by 8 random hex characters.
    public static final String GUEST_PREFIX = "ayaka-guest-";

    /// The fixed EasyTier release used by the collaboration feature.
    private static final String VERSION = "2.6.4";

    /// The community public nodes used for rendezvous and relay fallback;
    /// traffic prefers direct peer-to-peer connections.
    public static final List<String> BUILT_IN_NODES = List.of(
            "tcp://225284.xyz:11010",
            "tcp://easytier.weiai.org.cn:11010",
            "udp://et.basd1.de:11010",
            "wss://et.chinokou.cn",
            "https://et-public.lctn.top");

    /// The CLI query timeout in milliseconds.
    private static final long CLI_TIMEOUT_MILLIS = 10_000;

    /// How long a host/guest start waits for a public node connection, in seconds.
    private static final int NODE_CONNECT_TIMEOUT_SECONDS = 10;

    /// How long a guest scans the peer list for the host, in seconds.
    private static final int HOST_FIND_TIMEOUT_SECONDS = 30;

    /// The download client shared by the package installation.
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    /// The `<html lang="…">` pattern used to probe a forwarded port's language.
    private static final Pattern HTML_LANG_PATTERN =
            Pattern.compile("<html[^>]*\\blang\\s*=\\s*\"([a-zA-Z\\-]+)\"");

    /// The localized-text seam; bound by the launcher, returning raw keys until then.
    private static volatile Localizer text = (key, args) -> key;

    /// The component installation directory; bound by the launcher at startup.
    private static volatile @Nullable Path installDirectory;

    /// Whether the installed files passed verification during this process run.
    private static volatile boolean verified;

    /// The change listeners observing every session state transition.
    private static final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    /// The lock guarding the process lifetime and the begin/stop transitions.
    private static final Object LOCK = new Object();

    /// The running `easytier-core` process; `null` while no session is up.
    private static volatile @Nullable ManagedProcess process;

    /// The TOML configuration file of the running instance; cleaned up on stop.
    private static volatile @Nullable Path configPath;

    /// The local RPC port of the running instance, used by the CLI queries.
    private static volatile int rpcPort;

    /// The cancellation token of the running start/join operation.
    private static volatile @Nullable CancelToken operationToken;

    /// Source of randomness for guest hostnames.
    private static final SecureRandom RANDOM = new SecureRandom();

    // ------------------------------------------------------------------
    // Current session state
    // ------------------------------------------------------------------

    /// The collaboration role of this machine.
    public enum Role {
        /// Not participating in a collaboration network.
        NONE,
        /// The host: the local service is opened to the teammates.
        HOST,
        /// A guest: connected to the host's collaboration network.
        GUEST
    }

    /// The session stage.
    public enum Stage {
        /// No session, or none attempted yet.
        IDLE,
        /// A start or join operation is in progress.
        WORKING,
        /// The session is up; the network is connected.
        READY,
        /// The last operation failed; see the status text for the reason.
        FAILED
    }

    /// One established guest port forward: local `localPort` → host `remotePort`.
    ///
    /// @param localPort the local loopback port of the forward
    /// @param remotePort the host-side language port of the forward
    public record PortForward(int localPort, int remotePort) {
    }

    /// A workbench language available to the guest through its forwarded port.
    ///
    /// @param code the server-side language code
    /// @param name the language's display name
    /// @param localPort the guest-local port serving this language
    public record GuestLanguage(String code, String name, int localPort) {
    }

    /// A member of the collaboration network other than this machine.
    ///
    /// @param hostname the member's hostname carrying the discovery protocol
    /// @param ipv4 the member's virtual IPv4 address
    /// @param direct whether the connection is a direct peer-to-peer link
    /// @param latencyMillis the round-trip latency in milliseconds; `NaN` when unmeasured
    /// @param tunnel the transport protocol in use (`udp`, `tcp`, …)
    public record MemberInfo(String hostname, String ipv4, boolean direct, double latencyMillis, String tunnel) {
    }

    /// One peer of the virtual network as reported by `easytier-cli peer`.
    private record Peer(String hostname, String ipv4, String cost, double latMs, String tunnelProto) {

        /// Whether the peer entry describes this machine.
        private boolean isLocal() {
            return "Local".equals(cost);
        }

        /// Whether the peer is connected directly (not through a relay).
        private boolean isDirect() {
            return "p2p".equals(cost);
        }

        /// Whether the peer is a network member (public nodes are not).
        private boolean isMember() {
            return !ipv4.isEmpty();
        }
    }

    /// The current role.
    private static volatile Role role = Role.NONE;

    /// The current stage.
    private static volatile Stage stage = Stage.IDLE;

    /// The current status text (step progress or failure reason).
    private static volatile String statusText = "";

    /// The invite code of the session (host-generated or guest-supplied).
    private static volatile String inviteCode = "";

    /// The guest's established port forwards.
    private static volatile @Unmodifiable List<PortForward> forwards = List.of();

    /// The workbench languages available to the guest.
    private static volatile @Unmodifiable List<GuestLanguage> guestLanguages = List.of();

    /// The other network members (this machine excluded).
    private static volatile @Unmodifiable List<MemberInfo> members = List.of();

    /// The connected public node count; `-1` when unknown.
    private static volatile int connectedNodes = -1;

    static {
        // Kill the network instance when the JVM exits so no easytier-core
        // process outlives a normal launcher shutdown (the reference uses a
        // Windows Job Object, which pure Java cannot create; the shutdown
        // hook plus destroyForcibly covers every non-hard-kill exit path).
        Runtime.getRuntime().addShutdownHook(new Thread(EasyTierManager::destroyOnExit,
                "AyakaLeaf Collab Shutdown"));
    }

    private EasyTierManager() {
    }

    // ------------------------------------------------------------------
    // Initialization seam
    // ------------------------------------------------------------------

    /// Binds the component installation directory and the localized-text
    /// seam; called once by the launcher during startup.
    ///
    /// @param directory the writable directory holding the downloaded EasyTier files
    /// @param localizer the i18n formatter for user-visible status text
    public static void initialize(Path directory, Localizer localizer) {
        installDirectory = directory;
        text = localizer;
    }

    /// Registers a listener invoked after every session state change.
    ///
    /// @param listener the callback; invoked on the worker thread driving the change
    public static void addChangeListener(Runnable listener) {
        listeners.add(listener);
    }

    /// Removes a previously registered change listener.
    ///
    /// @param listener the callback to remove
    public static void removeChangeListener(Runnable listener) {
        listeners.remove(listener);
    }

    // ------------------------------------------------------------------
    // State accessors
    // ------------------------------------------------------------------

    /// Returns the current collaboration role.
    public static Role role() {
        return role;
    }

    /// Returns the current session stage.
    public static Stage stage() {
        return stage;
    }

    /// Returns the current status text: the running step or the failure reason.
    public static String statusText() {
        return statusText;
    }

    /// Returns the session's invite code, or an empty string outside a session.
    public static String inviteCode() {
        return inviteCode;
    }

    /// Returns the guest's established port forwards; empty for the host.
    public static List<PortForward> forwards() {
        return forwards;
    }

    /// Returns the workbench languages available to the guest; empty for the host.
    public static List<GuestLanguage> guestLanguages() {
        return guestLanguages;
    }

    /// Returns the other network members (this machine excluded).
    public static List<MemberInfo> members() {
        return members;
    }

    /// Returns the connected public node count; `-1` when unknown.
    public static int connectedNodes() {
        return connectedNodes;
    }

    /// Returns the guest's workbench entry URL, or `null` before the forwards exist.
    public static @Nullable String guestBaseUrl() {
        List<PortForward> current = forwards;
        return current.isEmpty() ? null : "http://localhost:" + current.get(0).localPort();
    }

    /// Returns the recent output lines of the network process for diagnostics.
    public static String recentProcessOutput() {
        ManagedProcess current = process;
        return current == null ? "" : String.join(System.lineSeparator(), current.getLines(null));
    }

    // ------------------------------------------------------------------
    // Session operations
    // ------------------------------------------------------------------

    /// Opens the local service as the collaboration host: checks the service
    /// stack, downloads the EasyTier components on first use, generates a
    /// fresh invite code and starts the virtual network announcing this
    /// machine's port structure. Blocks until the network is connected.
    ///
    /// @param progress receives the localized step descriptions
    /// @param cancelToken cooperative cancellation of the start run
    public static void startHost(Consumer<String> progress, CancelToken cancelToken) {
        if (!beginWorking(Role.HOST)) {
            return;
        }
        operationToken = cancelToken;
        try {
            step(progress, tr("ayaka.collab.step.check"));
            if (AyakaleafStatus.current() != AyakaleafStatus.RUNNING) {
                throw new AyakaleafException(tr("ayaka.collab.error.service_not_running"));
            }
            int mainPort = AyakaleafService.port();
            int portCount = AyakaleafService.enabledLanguages().size();

            ensureInstalled(progress, cancelToken);

            String code = InviteCode.create();
            inviteCode = code;

            step(progress, tr("ayaka.collab.step.start"));
            List<String> whitelist = new ArrayList<>();
            for (int i = 0; i < portCount; i++) {
                whitelist.add(String.valueOf(mainPort + i));
            }
            startCore(buildToml(HOST_PREFIX + mainPort + "-" + portCount,
                    InviteCode.toNetworkName(code), InviteCode.toNetworkSecret(code),
                    effectiveNodes(), whitelist, AyakaleafService.collabHideIp()));

            step(progress, tr("ayaka.collab.step.connect"));
            waitConnected(cancelToken);

            stage = Stage.READY;
            statusText = tr("ayaka.collab.ready_host");
            startMonitorLoop(cancelToken);
            fireChanged();
        } catch (CancellationException cancelled) {
            handleCancelled();
        } catch (Exception failure) {
            handleFailure(failure);
        } finally {
            operationToken = null;
        }
    }

    /// Joins the host's collaboration network with the given invite code:
    /// parses the code, downloads the EasyTier components on first use,
    /// starts the virtual network, finds the host through the discovery
    /// protocol and establishes one local port forward per language port.
    /// Blocks until the guest workbench entry is reachable.
    ///
    /// @param codeText the pasted text containing the invite code
    /// @param progress receives the localized step descriptions
    /// @param cancelToken cooperative cancellation of the join run
    public static void join(String codeText, Consumer<String> progress, CancelToken cancelToken) {
        if (!beginWorking(Role.GUEST)) {
            return;
        }
        operationToken = cancelToken;
        try {
            step(progress, tr("ayaka.collab.step.check"));
            String code = InviteCode.tryParse(codeText);
            if (code == null) {
                throw new AyakaleafException(tr("ayaka.collab.error.bad_code"));
            }
            inviteCode = code;

            ensureInstalled(progress, cancelToken);

            step(progress, tr("ayaka.collab.step.start"));
            startCore(buildToml(GUEST_PREFIX + randomHex(8),
                    InviteCode.toNetworkName(code), InviteCode.toNetworkSecret(code),
                    effectiveNodes(), List.of("0"), AyakaleafService.collabHideIp()));

            step(progress, tr("ayaka.collab.step.find_host"));
            Peer host = findHostPeer(cancelToken);
            int mainPort;
            int portCount;
            try {
                String[] parts = host.hostname().substring(HOST_PREFIX.length()).split("-");
                mainPort = Integer.parseInt(parts[0]);
                portCount = Integer.parseInt(parts[1]);
            } catch (RuntimeException malformed) {
                throw new AyakaleafException(tr("ayaka.collab.error.bad_host_ports", host.hostname()));
            }
            if (mainPort <= 0 || mainPort > 65535 || portCount <= 0 || portCount > 18) {
                throw new AyakaleafException(tr("ayaka.collab.error.bad_host_ports", host.hostname()));
            }

            step(progress, tr("ayaka.collab.step.forward"));
            forwards = establishForwards(host.ipv4(), mainPort, portCount, cancelToken);

            step(progress, tr("ayaka.collab.step.probe"));
            probeGuestLanguages();

            stage = Stage.READY;
            statusText = tr("ayaka.collab.ready_guest");
            startMonitorLoop(cancelToken);
            fireChanged();
        } catch (CancellationException cancelled) {
            handleCancelled();
        } catch (Exception failure) {
            handleFailure(failure);
        } finally {
            operationToken = null;
        }
    }

    /// Stops the session: cancels a running start/join operation, tears down
    /// the network process and resets the state. Safe to call at any time.
    public static void stop() {
        CancelToken token = operationToken;
        if (token != null) {
            token.cancel();
        }
        stopInternal();
        role = Role.NONE;
        stage = Stage.IDLE;
        inviteCode = "";
        statusText = "";
        fireChanged();
    }

    // ------------------------------------------------------------------
    // Session state machine
    // ------------------------------------------------------------------

    /// Claims the session for a new start/join run, rejecting the request
    /// while another run is in progress or a session is already up.
    private static synchronized boolean beginWorking(Role newRole) {
        if (stage == Stage.WORKING || stage == Stage.READY) {
            LOG.warning("[AyakaLeaf] collab operation rejected: stage " + stage);
            return false;
        }
        role = newRole;
        stage = Stage.WORKING;
        statusText = "";
        forwards = List.of();
        guestLanguages = List.of();
        members = List.of();
        connectedNodes = -1;
        fireChanged();
        return true;
    }

    /// Resets a cancelled start/join run to the idle state, keeping the
    /// reset idempotent when [stop] already tore the session down.
    private static void handleCancelled() {
        LOG.info("[AyakaLeaf] collab operation cancelled by user");
        if (stage == Stage.IDLE) {
            return;
        }
        stopInternal();
        role = Role.NONE;
        stage = Stage.IDLE;
        inviteCode = "";
        statusText = "";
        fireChanged();
    }

    /// Tears the session down after a failure and records the reason.
    private static void handleFailure(Exception failure) {
        LOG.warning("[AyakaLeaf] collab session failed", failure);
        stopInternal();
        stage = Stage.FAILED;
        statusText = failure instanceof AyakaleafException
                ? failure.getMessage()
                : tr("ayaka.collab.error.unexpected") + failure;
        fireChanged();
    }

    /// Tears down the process and the derived session state.
    private static void stopInternal() {
        synchronized (LOCK) {
            ManagedProcess current = process;
            process = null;
            if (current != null && current.isRunning()) {
                current.stop();
                try {
                    if (!current.getProcess().waitFor(3, TimeUnit.SECONDS)) {
                        current.getProcess().destroyForcibly();
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    current.getProcess().destroyForcibly();
                }
            }
            Path config = configPath;
            configPath = null;
            if (config != null) {
                try {
                    Files.deleteIfExists(config);
                } catch (IOException e) {
                    LOG.warning("[AyakaLeaf] failed to delete the collab config " + config, e);
                }
            }
        }
        members = List.of();
        connectedNodes = -1;
        forwards = List.of();
        guestLanguages = List.of();
    }

    /// Destroys the network process on JVM exit.
    private static void destroyOnExit() {
        ManagedProcess current = process;
        if (current != null && current.isRunning()) {
            current.getProcess().destroy();
            try {
                if (!current.getProcess().waitFor(3, TimeUnit.SECONDS)) {
                    current.getProcess().destroyForcibly();
                }
            } catch (InterruptedException e) {
                current.getProcess().destroyForcibly();
            }
        }
    }

    /// Publishes the step text to the progress consumer and the status field.
    private static void step(Consumer<String> progress, String text) {
        statusText = text;
        progress.accept(text);
        fireChanged();
    }

    /// Notifies every registered listener.
    private static void fireChanged() {
        for (Runnable listener : listeners) {
            listener.run();
        }
    }

    /// Formats a localized status text through the bound seam.
    private static String tr(String key, Object... args) {
        return text.format(key, args);
    }

    /// Sleeps, converting an interrupt into a cooperative cancellation.
    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Operation interrupted");
        }
    }

    // ------------------------------------------------------------------
    // Network process lifecycle
    // ------------------------------------------------------------------

    /// Starts a new `easytier-core` instance with the given TOML config.
    private static void startCore(String config) throws IOException {
        Path directory = requireInstallDirectory();
        Path runtimeDirectory = directory.resolve("runtime");
        Files.createDirectories(runtimeDirectory);
        cleanupStaleConfigs(runtimeDirectory);

        Path configTarget = runtimeDirectory.resolve(UUID.randomUUID() + ".toml");
        Files.writeString(configTarget, config, StandardCharsets.UTF_8);

        rpcPort = findFreePort();
        ProcessBuilder builder = new ProcessBuilder(
                corePath().toString(),
                "-c", configTarget.toString(),
                "-r", "127.0.0.1:" + rpcPort,
                "--multi-thread");
        builder.directory(directory.toFile());
        LOG.info("[AyakaLeaf] starting collab network instance (rpc " + rpcPort + ")");
        ManagedProcess managed = new ManagedProcess(builder);
        managed.pumpInputStream(managed::addLine);
        managed.pumpErrorStream(managed::addLine);

        synchronized (LOCK) {
            process = managed;
            configPath = configTarget;
        }
    }

    /// Fails when the network process is no longer running.
    private static void throwIfInstanceDead() throws AyakaleafException {
        ManagedProcess current = process;
        if (current == null || !current.isRunning()) {
            throw new AyakaleafException(tr("ayaka.collab.error.instance_dead"));
        }
    }

    /// Waits until at least one public node is connected, failing when the
    /// timeout elapses or the process dies.
    private static void waitConnected(CancelToken cancelToken) throws AyakaleafException {
        boolean connected = false;
        for (int i = 0; i < NODE_CONNECT_TIMEOUT_SECONDS; i++) {
            cancelToken.throwIfCancelled();
            sleep(1_000);
            throwIfInstanceDead();
            int nodes = countConnectedNodes();
            if (nodes > 0) {
                connectedNodes = nodes;
                connected = true;
                break;
            }
        }
        if (!connected) {
            throw new AyakaleafException(tr("ayaka.collab.error.no_nodes"));
        }
    }

    /// Scans the peer list for the host entry, failing after the timeout.
    private static Peer findHostPeer(CancelToken cancelToken) throws AyakaleafException {
        for (int i = 0; i < HOST_FIND_TIMEOUT_SECONDS; i++) {
            cancelToken.throwIfCancelled();
            sleep(1_000);
            throwIfInstanceDead();
            for (Peer peer : queryPeers()) {
                if (peer.isMember() && peer.hostname().startsWith(HOST_PREFIX)) {
                    return peer;
                }
            }
        }
        throw new AyakaleafException(tr("ayaka.collab.error.host_not_found"));
    }

    /// Establishes one local TCP port forward per host language port,
    /// reusing the host's port numbers locally and falling back to a free
    /// port when the local one is occupied.
    private static List<PortForward> establishForwards(String hostAddress, int mainPort,
                                                        int portCount, CancelToken cancelToken)
            throws AyakaleafException, IOException {
        List<PortForward> result = new ArrayList<>();
        for (int i = 0; i < portCount; i++) {
            cancelToken.throwIfCancelled();
            throwIfInstanceDead();
            int remotePort = mainPort + i;
            int localPort = isLocalPortFree(remotePort) ? remotePort : findFreePort();
            String bind = "127.0.0.1:" + localPort;
            String target = hostAddress + ":" + remotePort;
            boolean added = false;
            for (int attempt = 0; attempt < 3 && !added; attempt++) {
                if (runCli("port-forward", "add", "tcp", bind, target) != null) {
                    added = true;
                } else {
                    sleep(500 + attempt * 1000L);
                }
            }
            if (!added) {
                throw new AyakaleafException(tr("ayaka.collab.error.port_forward", remotePort));
            }
            result.add(new PortForward(localPort, remotePort));
        }
        return List.copyOf(result);
    }

    /// Starts the 2-second status monitor loop of a ready session.
    private static void startMonitorLoop(CancelToken cancelToken) {
        Thread monitor = new Thread(() -> monitorLoop(cancelToken), "AyakaLeaf Collab Monitor");
        monitor.setDaemon(true);
        monitor.start();
    }

    /// Polls the connected-node count and the member list until the session
    /// leaves the ready stage or the operation token is cancelled.
    private static void monitorLoop(CancelToken cancelToken) {
        while (stage == Stage.READY) {
            try {
                sleep(2_000);
                cancelToken.throwIfCancelled();
                ManagedProcess current = process;
                if (current == null) {
                    return;
                }
                if (!current.isRunning()) {
                    instanceDied();
                    return;
                }
                connectedNodes = countConnectedNodes();
                List<MemberInfo> discovered = new ArrayList<>();
                for (Peer peer : queryPeers()) {
                    if (peer.isMember() && !peer.isLocal()) {
                        discovered.add(new MemberInfo(peer.hostname(), peer.ipv4(),
                                peer.isDirect(), peer.latMs(), peer.tunnelProto()));
                    }
                }
                members = List.copyOf(discovered);
                fireChanged();
            } catch (CancellationException cancelled) {
                return;
            }
        }
    }

    /// Handles an unexpected network-process exit during a ready session.
    private static void instanceDied() {
        LOG.warning("[AyakaLeaf] collab network instance exited unexpectedly."
                + " Recent output:" + System.lineSeparator() + recentProcessOutput());
        stopInternal();
        stage = Stage.FAILED;
        statusText = tr("ayaka.collab.error.instance_dead");
        fireChanged();
    }

    // ------------------------------------------------------------------
    // CLI queries
    // ------------------------------------------------------------------

    /// Runs `easytier-cli` against the running instance's RPC port and
    /// returns its standard output, or `null` on timeout or failure.
    private static @Nullable String runCli(String... arguments) {
        ManagedProcess current = process;
        if (current == null || !current.isRunning()) {
            return null;
        }
        List<String> command = new ArrayList<>();
        command.add(cliPath().toString());
        command.add("-p");
        command.add("127.0.0.1:" + rpcPort);
        command.addAll(List.of(arguments));
        try {
            ProcessBuilder builder = new ProcessBuilder(command)
                    .directory(requireInstallDirectory().toFile())
                    .redirectError(ProcessBuilder.Redirect.DISCARD);
            Process cli = builder.start();
            FutureTask<String> output = new FutureTask<>(
                    () -> new String(cli.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            Thread reader = new Thread(output, "AyakaLeaf Collab CLI Reader");
            reader.setDaemon(true);
            reader.start();
            if (!cli.waitFor(CLI_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) {
                cli.destroyForcibly();
                return null;
            }
            if (cli.exitValue() != 0) {
                LOG.info("[AyakaLeaf] collab CLI command failed (exit " + cli.exitValue()
                        + "): " + String.join(" ", arguments));
                return null;
            }
            return output.get(5, TimeUnit.SECONDS);
        } catch (IOException | InterruptedException | ExecutionException | TimeoutException e) {
            LOG.warning("[AyakaLeaf] collab CLI invocation failed: " + String.join(" ", arguments), e);
            return null;
        }
    }

    /// Returns the current network members, including this machine; an empty
    /// list when the query fails or the process is not ready.
    private static List<Peer> queryPeers() {
        String json = runCli("-o", "json", "peer");
        if (json == null) {
            return List.of();
        }
        try {
            JsonArray array = JsonParser.parseString(json.trim()).getAsJsonArray();
            List<Peer> result = new ArrayList<>();
            for (JsonElement element : array) {
                if (element.isJsonObject()) {
                    result.add(parsePeer(element.getAsJsonObject()));
                }
            }
            return result;
        } catch (JsonParseException | IllegalStateException e) {
            LOG.warning("[AyakaLeaf] failed to parse the collab peer output", e);
            return List.of();
        }
    }

    /// Parses one `easytier-cli peer` JSON record.
    private static Peer parsePeer(JsonObject object) {
        return new Peer(stringOf(object, "hostname"), stringOf(object, "ipv4"),
                stringOf(object, "cost"), doubleOf(object, "lat_ms"),
                stringOf(object, "tunnel_proto"));
    }

    /// Returns the connected public node count, `-1` when unknown.
    private static int countConnectedNodes() {
        String json = runCli("-o", "json", "connector");
        if (json == null) {
            return -1;
        }
        try {
            JsonArray array = JsonParser.parseString(json.trim()).getAsJsonArray();
            int count = 0;
            for (JsonElement element : array) {
                if (!element.isJsonObject()) {
                    continue;
                }
                JsonElement status = element.getAsJsonObject().get("status");
                // status 0 = connected
                if (status != null && status.isJsonPrimitive() && intOf(status) == 0) {
                    count++;
                }
            }
            return count;
        } catch (JsonParseException | IllegalStateException e) {
            return -1;
        }
    }

    /// Reads a JSON primitive as an integer, mapping a parse failure to an
    /// impossible sentinel value.
    private static int intOf(JsonElement element) {
        try {
            return element.getAsInt();
        } catch (NumberFormatException | IllegalStateException e) {
            return Integer.MIN_VALUE;
        }
    }

    // ------------------------------------------------------------------
    // Guest language probing
    // ------------------------------------------------------------------

    /// Probes every forwarded port's `/login` page for its interface
    /// language; the main port is always English and probe failures are
    /// skipped so they never block the join flow.
    private static void probeGuestLanguages() {
        List<PortForward> current = forwards;
        if (current.isEmpty()) {
            return;
        }
        List<GuestLanguage> result = new ArrayList<>();
        for (int i = 0; i < current.size(); i++) {
            PortForward forward = current.get(i);
            if (i == 0) {
                result.add(new GuestLanguage(AyakaLanguages.ENGLISH,
                        AyakaLanguages.nativeNameOf(AyakaLanguages.ENGLISH), forward.localPort()));
                continue;
            }
            String code = probeLanguage(forward.localPort());
            if (code != null) {
                String normalized = AyakaLanguages.normalize(code);
                result.add(new GuestLanguage(normalized,
                        AyakaLanguages.nativeNameOf(normalized), forward.localPort()));
            }
        }
        guestLanguages = List.copyOf(result);
    }

    /// Fetches `/login` through the given forwarded port and extracts the
    /// `<html lang>` attribute, or `null` when the probe fails.
    private static @Nullable String probeLanguage(int localPort) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + localPort + "/login"))
                    .timeout(Duration.ofSeconds(3))
                    .GET()
                    .build();
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            Matcher matcher = HTML_LANG_PATTERN.matcher(response.body());
            if (matcher.find()) {
                return matcher.group(1);
            }
            return null;
        } catch (IOException | InterruptedException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Component download and verification
    // ------------------------------------------------------------------

    /// The supported component platforms and their pinned SHA-256 digests.
    ///
    /// The per-file digests come from the official EasyTier v2.6.4 release
    /// archives (the Windows values cross-checked against the reference
    /// project's pinned table); the archive digests are the official
    /// GitHub release asset digests.
    private enum Platform {
        /// Windows on x86-64.
        WINDOWS_X86_64("easytier-windows-x86_64-v" + VERSION + ".zip",
                "27af91e270e554709b048bd32327fefd2dfce5062ae1e8701af7550c6f525f84",
                "easytier-core.exe", "da7eb2d24b5416f3d3407636949e964a0750e3f9dc53a828cb6799a57ead445d",
                "easytier-cli.exe", "d8783e851e944b44a9b71b39fd02f227ec0a2a82b3165c55ead5dd32dcde53a1"),
        /// Windows on ARM64.
        WINDOWS_ARM64("easytier-windows-arm64-v" + VERSION + ".zip",
                "37023f8a3451c9234b17ee2089a03dc344ce90d803b5b359cb6c46682b0549b4",
                "easytier-core.exe", "da912e2befd4c59c81228c0dac7e19f0190aa4221475117108ad2f0045b3065d",
                "easytier-cli.exe", "295852b6d68ab5c675437f19f37e975e90d41814ec76eabc135d3eb367bfccd0"),
        /// Linux on x86-64.
        LINUX_X86_64("easytier-linux-x86_64-v" + VERSION + ".zip",
                "61b659eaedba658fa66fe47d17e1426cdd77e5d02fa15fed447bb4357c09dfd6",
                "easytier-core", "35b854e0c5853c02733870488c977200f6aa06d09c08d5dc7f9f9e150e7be8d5",
                "easytier-cli", "8da66644ec50dcf618fccf76780991f52dfbe2939797abc0efe0ef4d4c4d3383"),
        /// Linux on AArch64.
        LINUX_AARCH64("easytier-linux-aarch64-v" + VERSION + ".zip",
                "f533ec25a7ea714e09f645615012200278058525795cc3bb690ff011aec1a70f",
                "easytier-core", "7bd504e87cad52edacb9ea84ece7397d0afb911101de623a3dfc4a4dbd9e6bb6",
                "easytier-cli", "11cd0c957e41057a49e2580ce6490d7bef8bde0a04602e5bd80a4b17cb30b984"),
        /// macOS on x86-64.
        MACOS_X86_64("easytier-macos-x86_64-v" + VERSION + ".zip",
                "89fc28a6e6995259d76ce3f11775220e8a21c760e94df91a6a9db30a69b6982e",
                "easytier-core", "ddf95a012599e424a632105fc3dc87d15c0a2daaf30a20b71aa95c8f896f9a2f",
                "easytier-cli", "1e3353fab30614bfb0277b05c8ff5f478394448e678e5a868ac09af3ef9ccf8b"),
        /// macOS on AArch64.
        MACOS_AARCH64("easytier-macos-aarch64-v" + VERSION + ".zip",
                "4be1882d1aa36d31c1d6ba0596f2cf8a097e371f8da124212324b2e0f8df7e4b",
                "easytier-core", "6478a522b8637e2bd2ad3adad66ed04a71b35f832bd9889bffaf1863262f6ddf",
                "easytier-cli", "c700c4fee1a7f35fcc1a048520d40cea477b6cf7bf6d75f423fe1642c1ebc75d");

        /// The official release archive name.
        final String archiveName;

        /// The official archive SHA-256 digest.
        final String archiveDigest;

        /// The core executable file name inside the archive.
        final String coreFile;

        /// The core executable SHA-256 digest.
        final String coreDigest;

        /// The CLI executable file name inside the archive.
        final String cliFile;

        /// The CLI executable SHA-256 digest.
        final String cliDigest;

        Platform(String archiveName, String archiveDigest,
                 String coreFile, String coreDigest, String cliFile, String cliDigest) {
            this.archiveName = archiveName;
            this.archiveDigest = archiveDigest;
            this.coreFile = coreFile;
            this.coreDigest = coreDigest;
            this.cliFile = cliFile;
            this.cliDigest = cliDigest;
        }
    }

    /// Detects the component platform of the current machine.
    ///
    /// @return the matching platform
    /// @throws IOException on an unsupported operating system or architecture
    private static Platform detectPlatform() throws IOException {
        OperatingSystem os = OperatingSystem.CURRENT_OS;
        Architecture arch = Architecture.SYSTEM_ARCH;
        if (arch != Architecture.X86_64 && arch != Architecture.ARM64) {
            throw new IOException("Unsupported architecture for collaboration: " + arch);
        }
        boolean arm64 = arch == Architecture.ARM64;
        if (os == OperatingSystem.WINDOWS) {
            return arm64 ? Platform.WINDOWS_ARM64 : Platform.WINDOWS_X86_64;
        }
        if (os == OperatingSystem.LINUX) {
            return arm64 ? Platform.LINUX_AARCH64 : Platform.LINUX_X86_64;
        }
        if (os == OperatingSystem.MACOS) {
            return arm64 ? Platform.MACOS_AARCH64 : Platform.MACOS_X86_64;
        }
        throw new IOException("Unsupported operating system for collaboration: " + os);
    }

    /// Returns the installation directory bound at startup.
    private static Path requireInstallDirectory() {
        Path directory = installDirectory;
        if (directory == null) {
            throw new IllegalStateException("EasyTierManager is not initialized");
        }
        return directory;
    }

    /// Returns the installed core executable path.
    private static Path corePath() {
        try {
            return requireInstallDirectory().resolve(detectPlatform().coreFile);
        } catch (IOException unsupported) {
            // detectPlatform validated the platform during installation;
            // an unsupported platform never reaches this point with files.
            return requireInstallDirectory().resolve("easytier-core");
        }
    }

    /// Returns the installed CLI executable path.
    private static Path cliPath() {
        try {
            return requireInstallDirectory().resolve(detectPlatform().cliFile);
        } catch (IOException unsupported) {
            return requireInstallDirectory().resolve("easytier-cli");
        }
    }

    /// Returns whether the components are installed and verified.
    private static boolean isInstalled() {
        if (verified) {
            return true;
        }
        try {
            Platform platform = detectPlatform();
            boolean present = Files.isRegularFile(requireInstallDirectory().resolve(platform.coreFile))
                    && Files.isRegularFile(requireInstallDirectory().resolve(platform.cliFile));
            verified = present
                    && matchesDigest(requireInstallDirectory().resolve(platform.coreFile), platform.coreDigest)
                    && matchesDigest(requireInstallDirectory().resolve(platform.cliFile), platform.cliDigest);
        } catch (IOException e) {
            verified = false;
        }
        return verified;
    }

    /// Downloads and verifies the components when they are not installed,
    /// trying every official source in order and failing when all of them
    /// are unreachable.
    private static void ensureInstalled(Consumer<String> progress, CancelToken cancelToken)
            throws AyakaleafException {
        if (isInstalled()) {
            return;
        }
        try {
            Platform platform = detectPlatform();
            Path directory = requireInstallDirectory();
            Files.createDirectories(directory);
            IOException last = null;
            for (String url : sourceUrls(platform)) {
                cancelToken.throwIfCancelled();
                try {
                    LOG.info("[AyakaLeaf] downloading collab components from " + url);
                    download(platform, url, directory, progress, cancelToken);
                    verified = true;
                    LOG.info("[AyakaLeaf] collab components installed and verified");
                    return;
                } catch (IOException | RuntimeException failure) {
                    last = last == null ? new IOException(failure) : last;
                    LOG.warning("[AyakaLeaf] collab component source failed: " + url, failure);
                }
            }
            throw new AyakaleafException(tr("ayaka.collab.error.download"), last);
        } catch (IOException unsupported) {
            throw new AyakaleafException(tr("ayaka.collab.error.unsupported_platform"));
        }
    }

    /// Returns the candidate download sources: the official Gitee and
    /// GitHub releases plus the GitHub mirrors used in restricted networks.
    private static List<String> sourceUrls(Platform platform) {
        String github = "https://github.com/EasyTier/EasyTier/releases/download/v" + VERSION
                + "/" + platform.archiveName;
        return List.of(
                "https://gitee.com/easytier/EasyTier/releases/download/v" + VERSION + "/" + platform.archiveName,
                github,
                "https://ghfast.top/" + github,
                "https://gh-proxy.com/" + github);
    }

    /// Downloads the platform archive, verifies its digest, extracts the two
    /// executables and verifies each of them.
    private static void download(Platform platform, String url, Path directory,
                                 Consumer<String> progress, CancelToken cancelToken)
            throws IOException {
        Path archive = directory.resolve("easytier-download.zip.tmp");
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofMinutes(10))
                    .header("User-Agent", "AyakaLeafLauncher")
                    .GET()
                    .build();
            HttpResponse<InputStream> response;
            try {
                response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new CancellationException("Operation interrupted");
            }
            if (response.statusCode() != 200) {
                throw new IOException("HTTP " + response.statusCode() + " from " + url);
            }
            long total = response.headers().firstValueAsLong("Content-Length").orElse(0);
            long received = 0;
            int lastPercent = -1;
            try (InputStream body = response.body()) {
                try (var output = Files.newOutputStream(archive)) {
                    byte[] buffer = new byte[81920];
                    int read;
                    while ((read = body.read(buffer)) >= 0) {
                        cancelToken.throwIfCancelled();
                        output.write(buffer, 0, read);
                        received += read;
                        if (total > 0) {
                            int percent = (int) (received * 100 / total);
                            if (percent != lastPercent && percent % 5 == 0) {
                                lastPercent = percent;
                                progress.accept(tr("ayaka.collab.step.download", percent));
                            }
                        }
                    }
                }
            }
            if (!matchesDigest(archive, platform.archiveDigest)) {
                throw new IOException("archive digest mismatch for " + platform.archiveName);
            }
            extract(platform, archive, directory);
        } finally {
            try {
                Files.deleteIfExists(archive);
            } catch (IOException e) {
                LOG.warning("[AyakaLeaf] failed to delete the collab download archive", e);
            }
        }
    }

    /// Extracts the core and CLI executables from the verified archive and
    /// verifies each file's digest before moving it into place.
    private static void extract(Platform platform, Path archive, Path directory) throws IOException {
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            commitExtracted(zip, platform.coreFile, platform.coreDigest, directory);
            commitExtracted(zip, platform.cliFile, platform.cliDigest, directory);
        }
    }

    /// Extracts one archive entry, verifies its digest and moves it into
    /// place, marking it executable on non-Windows systems.
    private static void commitExtracted(ZipFile zip, String file, String digest, Path directory)
            throws IOException {
        ZipEntry entry = findEntry(zip, file);
        if (entry == null) {
            throw new IOException("archive does not contain " + file);
        }
        Path temp = directory.resolve(file + ".tmp");
        try (InputStream input = zip.getInputStream(entry)) {
            Files.copy(input, temp, StandardCopyOption.REPLACE_EXISTING);
        }
        if (!matchesDigest(temp, digest)) {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
                // the mismatched temporary file is overwritten on retry
            }
            throw new IOException("digest mismatch for " + file);
        }
        if (OperatingSystem.CURRENT_OS != OperatingSystem.WINDOWS) {
            temp.toFile().setExecutable(true, false);
        }
        Files.move(temp, directory.resolve(file), StandardCopyOption.REPLACE_EXISTING);
    }

    /// Finds an archive entry by its simple file name.
    private static @Nullable ZipEntry findEntry(ZipFile zip, String file) {
        String normalized = "/" + file;
        return zip.stream()
                .filter(entry -> entry.getName().replace('\\', '/').endsWith(normalized)
                        || entry.getName().replace('\\', '/').equals(file))
                .findFirst()
                .orElse(null);
    }

    /// Returns whether the file's SHA-256 matches the expected digest.
    private static boolean matchesDigest(Path file, String expectedDigest) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = Files.newInputStream(file)) {
                byte[] buffer = new byte[81920];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest()).equalsIgnoreCase(expectedDigest);
        } catch (NoSuchAlgorithmException | IOException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------
    // Config, nodes and helpers
    // ------------------------------------------------------------------

    /// Builds the EasyTier TOML configuration of one network instance,
    /// mirroring the reference flags: no virtual network adapter or admin
    /// rights (`no_tun`), latency-first routing, the KCP/QUIC proxies with
    /// Zstandard compression, private relay mode, and — with the hide-IP
    /// option — no listeners and every direct-connection mechanism disabled
    /// so all traffic relays through the public nodes.
    private static String buildToml(String hostname, String networkName, String networkSecret,
                                    List<String> peers, List<String> tcpWhitelist, boolean hideIp) {
        StringBuilder toml = new StringBuilder();
        toml.append("hostname = ").append(quote(hostname)).append('\n');
        toml.append("dhcp = true\n");
        toml.append(hideIp
                ? "listeners = []\n"
                : "listeners = [\"tcp://0.0.0.0:0\", \"udp://0.0.0.0:0\"]\n");
        toml.append("tcp_whitelist = ").append(array(tcpWhitelist)).append('\n');
        toml.append("udp_whitelist = []\n\n");
        toml.append("[network_identity]\n");
        toml.append("network_name = ").append(quote(networkName)).append('\n');
        toml.append("network_secret = ").append(quote(networkSecret)).append("\n\n");
        for (String peer : peers) {
            toml.append("[[peer]]\n");
            toml.append("uri = ").append(quote(peer)).append("\n\n");
        }
        toml.append("[flags]\n");
        toml.append("no_tun = true\n");
        toml.append("latency_first = true\n");
        toml.append("enable_kcp_proxy = true\n");
        toml.append("enable_quic_proxy = true\n");
        toml.append("data_compress_algo = 2\n");
        toml.append("private_mode = true\n");
        toml.append("p2p_only = false\n");
        if (hideIp) {
            toml.append("disable_p2p = true\n");
            toml.append("disable_udp_hole_punching = true\n");
            toml.append("disable_tcp_hole_punching = true\n");
            toml.append("disable_sym_hole_punching = true\n");
            toml.append("disable_upnp = true\n");
        }
        return toml.toString();
    }

    /// Returns the effective node list: the built-in community nodes plus
    /// the user's custom nodes.
    private static List<String> effectiveNodes() {
        List<String> result = new ArrayList<>(BUILT_IN_NODES);
        for (String raw : AyakaleafService.collabCustomNodes().split("[,;\\s]+")) {
            String uri = raw.trim();
            if (uri.contains("://")) {
                result.add(uri);
            }
        }
        return result;
    }

    /// Quotes a TOML string value, escaping quotes, backslashes and control
    /// characters.
    private static String quote(String value) {
        StringBuilder quoted = new StringBuilder("\"");
        for (char c : value.toCharArray()) {
            if (c == '"' || c == '\\') {
                quoted.append('\\').append(c);
            } else if (c < 0x20) {
                quoted.append("\\u").append(String.format("%04X", (int) c));
            } else {
                quoted.append(c);
            }
        }
        return quoted.append('"').toString();
    }

    /// Formats a TOML array of quoted strings.
    private static String array(List<String> values) {
        StringBuilder result = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                result.append(", ");
            }
            result.append(quote(values.get(i)));
        }
        return result.append(']').toString();
    }

    /// Reads a JSON object member as a string, accepting numbers and
    /// returning an empty string for absent or non-primitive members.
    private static String stringOf(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || !element.isJsonPrimitive()) {
            return "";
        }
        return element.getAsJsonPrimitive().isString()
                ? element.getAsString()
                : element.toString();
    }

    /// Reads a JSON object member as a double, returning `NaN` for absent,
    /// null or unparsable members.
    private static double doubleOf(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || element.isJsonNull()) {
            return Double.NaN;
        }
        if (element.isJsonPrimitive()) {
            try {
                return element.getAsDouble();
            } catch (NumberFormatException ignored) {
                return Double.NaN;
            }
        }
        return Double.NaN;
    }

    /// Returns a free local loopback TCP port.
    private static int findFreePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    /// Returns whether the local loopback TCP port is unused.
    private static boolean isLocalPortFree(int port) {
        try (ServerSocket socket = new ServerSocket(port, 1, InetAddress.getLoopbackAddress())) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /// Generates `digits` lowercase hex characters.
    private static String randomHex(int digits) {
        byte[] bytes = new byte[(digits + 1) / 2];
        RANDOM.nextBytes(bytes);
        String hex = HexFormat.of().formatHex(bytes);
        return hex.substring(0, digits);
    }

    /// Deletes stale TOML configs left behind by an unclean exit.
    private static void cleanupStaleConfigs(Path runtimeDirectory) {
        try (var files = Files.list(runtimeDirectory)) {
            for (Path file : files.filter(path -> path.getFileName().toString().endsWith(".toml")).toList()) {
                Files.deleteIfExists(file);
            }
        } catch (IOException e) {
            LOG.warning("[AyakaLeaf] failed to clean the collab runtime directory", e);
        }
    }
}
