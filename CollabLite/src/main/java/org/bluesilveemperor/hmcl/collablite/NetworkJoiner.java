// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.collablite;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The CollabLite network joiner (US11): hosts the embedded EasyTier v2.6.4
/// core, joins the invite code's virtual network, discovers the host through
/// the hostname protocol and establishes the local port forwards — the
/// guest-side counterpart of the main application's `EasyTierManager`,
/// contract by contract (FR-043).
///
/// The EasyTier binaries are **embedded in the CollabLite distribution
/// package** (one platform per package, placed by the packaging task) rather
/// than downloaded at runtime: [locateBinary] resolves them next to the
/// application and verifies each file against the pinned v2.6.4 SHA-256
/// digests — the very same pin table as the main application's — so a
/// truncated or tampered package is rejected before any process starts. The
/// discovery protocol needs no signalling server: the host's hostname encodes
/// its port structure as `ayaka-host-<mainPort>-<languageCount>`, this guest
/// is named `ayaka-guest-<8 hex chars>`, and the joiner scans the peer list
/// for the host, decodes the ports and establishes one local TCP port forward
/// per language port, so the browser reaches the host's workbench on
/// `http://localhost:<localPort>`.
///
/// A successfully established network survives a pairing failure untouched:
/// [join] early-returns while the forwards are up, so a retry re-enters the
/// flow at the failed stage (FR-043). The core process is destroyed on [stop]
/// and through a JVM shutdown hook, so no `easytier-core` outlives the client
/// under a normal shutdown.
///
/// Instances are driven from the single join worker thread; [stop] and the
/// accessors are safe from any thread.
@NotNullByDefault
public final class NetworkJoiner {

    /// The host hostname prefix, followed by `<mainPort>-<languageCount>`.
    public static final String HOST_PREFIX = "ayaka-host-";

    /// The guest hostname prefix, followed by 8 random hex characters.
    public static final String GUEST_PREFIX = "ayaka-guest-";

    /// The fixed EasyTier release embedded by the CollabLite packages.
    private static final String VERSION = "2.6.4";

    /// The community public nodes used for rendezvous and relay fallback;
    /// traffic prefers direct peer-to-peer connections. Identical to the
    /// main application's built-in node list.
    private static final List<String> BUILT_IN_NODES = List.of(
            "tcp://225284.xyz:11010",
            "tcp://easytier.weiai.org.cn:11010",
            "udp://et.basd1.de:11010",
            "wss://et.chinokou.cn",
            "https://et-public.lctn.top");

    /// The CLI query timeout in milliseconds.
    private static final long CLI_TIMEOUT_MILLIS = 10_000;

    /// How long the join waits for a public node connection, in seconds.
    private static final int NODE_CONNECT_TIMEOUT_SECONDS = 10;

    /// How long the join scans the peer list for the host, in seconds.
    private static final int HOST_FIND_TIMEOUT_SECONDS = 30;

    /// The cap of the retained recent process-output lines used to enrich
    /// failure messages.
    private static final int PROCESS_OUTPUT_TAIL_LINES = 200;

    /// The number of recent process-output lines embedded in an
    /// unexpected-exit failure message.
    private static final int FAILURE_TAIL_LINES = 15;

    /// The `<html lang="…">` pattern used to probe a forwarded port's
    /// language.
    private static final Pattern HTML_LANG_PATTERN =
            Pattern.compile("<html[^>]*\\blang\\s*=\\s*\"([a-zA-Z\\-]+)\"");

    /// One established local port forward: local `localPort` → host
    /// `remotePort`.
    ///
    /// @param localPort the local loopback port of the forward
    /// @param remotePort the host-side language port of the forward
    public record PortForward(int localPort, int remotePort) {
    }

    /// A workbench language available to the guest through its forwarded
    /// port.
    ///
    /// @param code the probed `<html lang>` code; the main forward reports `en`
    /// @param localPort the guest-local port serving this language
    public record GuestLanguage(String code, int localPort) {
    }

    /// A join failure carrying a user-ready Chinese reason; the message
    /// never contains a credential.
    public static final class JoinException extends Exception {

        /// Creates the failure.
        ///
        /// @param message the user-readable failure reason
        public JoinException(String message) {
            super(message);
        }

        /// Creates the failure with its cause.
        ///
        /// @param message the user-readable failure reason
        /// @param cause the underlying failure; never carries a credential
        public JoinException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /// The supported platforms and their pinned EasyTier v2.6.4 binary
    /// digests — identical to the main application's pin table, so both
    /// sides verify the very same files (FR-043).
    private enum Platform {
        /// Windows on x86-64.
        WINDOWS_X86_64("easytier-core.exe",
                "da7eb2d24b5416f3d3407636949e964a0750e3f9dc53a828cb6799a57ead445d",
                "easytier-cli.exe",
                "d8783e851e944b44a9b71b39fd02f227ec0a2a82b3165c55ead5dd32dcde53a1"),
        /// Windows on ARM64.
        WINDOWS_ARM64("easytier-core.exe",
                "da912e2befd4c59c81228c0dac7e19f0190aa4221475117108ad2f0045b3065d",
                "easytier-cli.exe",
                "295852b6d68ab5c675437f19f37e975e90d41814ec76eabc135d3eb367bfccd0"),
        /// Linux on x86-64.
        LINUX_X86_64("easytier-core",
                "35b854e0c5853c02733870488c977200f6aa06d09c08d5dc7f9f9e150e7be8d5",
                "easytier-cli",
                "8da66644ec50dcf618fccf76780991f52dfbe2939797abc0efe0ef4d4c4d3383"),
        /// Linux on AArch64.
        LINUX_AARCH64("easytier-core",
                "7bd504e87cad52edacb9ea84ece7397d0afb911101de623a3dfc4a4dbd9e6bb6",
                "easytier-cli",
                "11cd0c957e41057a49e2580ce6490d7bef8bde0a04602e5bd80a4b17cb30b984"),
        /// macOS on x86-64.
        MACOS_X86_64("easytier-core",
                "ddf95a012599e424a632105fc3dc87d15c0a2daaf30a20b71aa95c8f896f9a2f",
                "easytier-cli",
                "1e3353fab30614bfb0277b05c8ff5f478394448e678e5a868ac09af3ef9ccf8b"),
        /// macOS on AArch64.
        MACOS_AARCH64("easytier-core",
                "6478a522b8637e2bd2ad3adad66ed04a71b35f832bd9889bffaf1863262f6ddf",
                "easytier-cli",
                "c700c4fee1a7f35fcc1a048520d40cea477b6cf7bf6d75f423fe1642c1ebc75d");

        /// The core executable file name inside the package.
        final String coreFile;

        /// The core executable SHA-256 digest.
        final String coreDigest;

        /// The CLI executable file name inside the package.
        final String cliFile;

        /// The CLI executable SHA-256 digest.
        final String cliDigest;

        Platform(String coreFile, String coreDigest, String cliFile, String cliDigest) {
            this.coreFile = coreFile;
            this.coreDigest = coreDigest;
            this.cliFile = cliFile;
            this.cliDigest = cliDigest;
        }
    }

    /// One peer of the virtual network as reported by `easytier-cli peer`.
    private record Peer(String hostname, String ipv4) {
    }

    /// The join-flow state machine shared with the Swing layer.
    private final StateMachine machine;

    /// The lock guarding the process lifetime fields.
    private final Object lock = new Object();

    /// The running `easytier-core` process; `null` while no session is up.
    private @Nullable Process coreProcess;

    /// The TOML configuration file of the running instance; cleaned up on stop.
    private @Nullable Path configFile;

    /// The bounded tail of the core's recent output lines; guarded by [lock].
    private @Nullable Deque<String> processOutputTail;

    /// The local RPC port of the running instance, used by the CLI queries.
    private int rpcPort;

    /// The verified CLI executable of the running session.
    private @Nullable Path cliFile;

    /// The guest's established port forwards.
    private volatile @Unmodifiable List<PortForward> forwards = List.of();

    /// The workbench languages available through the forwards.
    private volatile @Unmodifiable List<GuestLanguage> languages = List.of();

    /// The HTTP client used to probe the forwarded ports.
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    /// Source of randomness for the guest hostname.
    private final SecureRandom random = new SecureRandom();

    /// Creates the joiner for the given state machine and installs the JVM
    /// shutdown hook that destroys a running core on exit.
    ///
    /// @param machine the join-flow state machine driven through
    ///        `WAIT_CORE → FIND_HOST → FORWARD → PROBE`
    public NetworkJoiner(StateMachine machine) {
        this.machine = machine;
        Runtime.getRuntime().addShutdownHook(new Thread(this::destroyOnExit,
                "CollabLite Network Shutdown"));
    }

    // ------------------------------------------------------------------
    // Public API
    // ------------------------------------------------------------------

    /// Joins the host's collaboration network with the given invite code:
    /// parses the code, verifies the embedded EasyTier binaries, starts the
    /// virtual network, finds the host through the discovery protocol,
    /// establishes one local port forward per language port and probes the
    /// forwarded ports' languages. Blocks until the guest workbench entry
    /// is reachable.
    ///
    /// A retry after a successful join returns immediately — the network and
    /// its forwards stay up across a pairing failure (FR-043) — while a
    /// retry of a half-finished join restarts the network from scratch.
    ///
    /// @param codeText the pasted text containing the invite code
    /// @throws JoinException on any failure; the message is a user-ready
    ///         Chinese reason and never carries a credential
    public void join(String codeText) throws JoinException {
        if (isAlive() && !forwards.isEmpty() && !languages.isEmpty()) {
            // The network is already up (a retry after a pairing failure);
            // keep the forwards and let the caller resume at PAIR.
            return;
        }
        stopCore();
        String code = InviteCodes.tryParse(codeText);
        if (code == null) {
            throw new JoinException("邀请码无效，请核对房主分享的邀请码（形如 A/XXXX-XXXX-XXXX-XXXX）。");
        }

        machine.transitionTo(StateMachine.State.WAIT_CORE, "正在准备组网组件……");
        Platform platform = detectPlatform();
        Path core = locateBinary(platform, true);
        cliFile = locateBinary(platform, false);

        machine.transitionTo(StateMachine.State.WAIT_CORE, "正在启动组网组件……");
        startCore(core, InviteCodes.toNetworkName(code), InviteCodes.toNetworkSecret(code));

        machine.transitionTo(StateMachine.State.WAIT_CORE, "正在连接协作网络……");
        waitConnected();

        machine.transitionTo(StateMachine.State.FIND_HOST, "正在寻找房主……");
        Peer host = findHostPeer();
        int mainPort;
        int portCount;
        try {
            String[] parts = host.hostname().substring(HOST_PREFIX.length()).split("-");
            mainPort = Integer.parseInt(parts[0]);
            portCount = Integer.parseInt(parts[1]);
        } catch (RuntimeException malformed) {
            throw new JoinException("房主信息异常（" + host.hostname() + "），请让房主重启协作后重试。");
        }
        if (mainPort <= 0 || mainPort > 65535 || portCount <= 0 || portCount > 18) {
            throw new JoinException("房主信息异常（" + host.hostname() + "），请让房主重启协作后重试。");
        }

        machine.transitionTo(StateMachine.State.FORWARD, "正在建立端口转发……");
        forwards = establishForwards(host.ipv4(), mainPort, portCount);

        machine.transitionTo(StateMachine.State.PROBE, "正在探测协作服务……");
        languages = probeLanguages();
    }

    /// Tears down the network process and the derived state. Safe to call at
    /// any time.
    public void stop() {
        stopCore();
    }

    /// Returns whether the network is up with established forwards.
    ///
    /// @return whether a guest session is usable
    public boolean isJoined() {
        return isAlive() && !forwards.isEmpty();
    }

    /// Returns the guest's established port forwards; empty before a
    /// successful join.
    ///
    /// @return the unmodifiable forward list
    public @Unmodifiable List<PortForward> forwards() {
        return forwards;
    }

    /// Returns the workbench languages available through the forwards; empty
    /// before a successful join.
    ///
    /// @return the unmodifiable language list
    public @Unmodifiable List<GuestLanguage> languages() {
        return languages;
    }

    /// Returns the guest's workbench entry URL, or `null` before the
    /// forwards exist.
    ///
    /// @return the entry URL of the main forwarded port
    public @Nullable String baseUrl() {
        List<PortForward> current = forwards;
        return current.isEmpty() ? null : "http://localhost:" + current.get(0).localPort();
    }

    // ------------------------------------------------------------------
    // Join flow steps
    // ------------------------------------------------------------------

    /// Waits until at least one public node is connected, failing when the
    /// timeout elapses or the process dies.
    private void waitConnected() throws JoinException {
        for (int i = 0; i < NODE_CONNECT_TIMEOUT_SECONDS; i++) {
            sleep(1_000);
            throwIfDead();
            if (countConnectedNodes() > 0) {
                return;
            }
        }
        throw new JoinException("连接公共节点超时，请检查本机网络（含 IPv4/IPv6 可用性与防火墙）后重试。");
    }

    /// Scans the peer list for the host entry, failing after the timeout or
    /// when the process dies.
    private Peer findHostPeer() throws JoinException {
        for (int i = 0; i < HOST_FIND_TIMEOUT_SECONDS; i++) {
            sleep(1_000);
            throwIfDead();
            for (Peer peer : queryPeers()) {
                if (!peer.ipv4().isEmpty() && peer.hostname().startsWith(HOST_PREFIX)) {
                    return peer;
                }
            }
        }
        throw new JoinException("未找到房主，请确认房主已开启协作且邀请码正确。");
    }

    /// Establishes one local TCP port forward per host language port,
    /// reusing the host's port numbers locally and falling back to a free
    /// port when the local one is occupied.
    private List<PortForward> establishForwards(String hostAddress, int mainPort, int portCount)
            throws JoinException {
        List<PortForward> result = new ArrayList<>();
        for (int i = 0; i < portCount; i++) {
            throwIfDead();
            int remotePort = mainPort + i;
            int localPort;
            try {
                localPort = isLocalPortFree(remotePort) ? remotePort : findFreePort();
            } catch (IOException noFreePort) {
                throw new JoinException("端口转发建立失败（本地端口 " + remotePort + "）。", noFreePort);
            }
            String bind = "127.0.0.1:" + localPort;
            String target = hostAddress + ":" + remotePort;
            boolean added = false;
            for (int attempt = 0; attempt < 3 && !added; attempt++) {
                added = runCli("port-forward", "add", "tcp", bind, target) != null;
                if (!added) {
                    sleep(500 + attempt * 1000L);
                }
            }
            if (!added) {
                throw new JoinException("端口转发建立失败（主机端口 " + remotePort + "）。");
            }
            result.add(new PortForward(localPort, remotePort));
        }
        return List.copyOf(result);
    }

    /// Probes every forwarded port's `/login` page for its interface
    /// language; the main port always reports English and probe failures
    /// are skipped so they never block the join flow.
    private List<GuestLanguage> probeLanguages() {
        List<PortForward> current = forwards;
        List<GuestLanguage> result = new ArrayList<>();
        for (int i = 0; i < current.size(); i++) {
            PortForward forward = current.get(i);
            if (i == 0) {
                result.add(new GuestLanguage("en", forward.localPort()));
                continue;
            }
            String code = probeLanguage(forward.localPort());
            if (code != null) {
                result.add(new GuestLanguage(code, forward.localPort()));
            }
        }
        return List.copyOf(result);
    }

    /// Fetches `/login` through the given forwarded port and extracts the
    /// `<html lang>` attribute, or `null` when the probe fails.
    private @Nullable String probeLanguage(int localPort) {
        try {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create("http://localhost:" + localPort + "/login"))
                    .timeout(Duration.ofSeconds(3))
                    .GET()
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            Matcher matcher = HTML_LANG_PATTERN.matcher(response.body());
            return matcher.find() ? matcher.group(1) : null;
        } catch (IOException | InterruptedException failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Core process lifecycle
    // ------------------------------------------------------------------

    /// Starts a new `easytier-core` instance with the guest TOML config and
    /// begins pumping its output into the diagnostic tail.
    private void startCore(Path core, String networkName, String networkSecret) throws JoinException {
        try {
            Path config = Files.createTempFile("collablite-easytier-", ".toml");
            Files.writeString(config, buildToml(networkName, networkSecret), StandardCharsets.UTF_8);
            rpcPort = findFreePort();
            ProcessBuilder builder = new ProcessBuilder(
                    core.toString(),
                    "-c", config.toString(),
                    "-r", "127.0.0.1:" + rpcPort,
                    "--multi-thread");
            builder.redirectErrorStream(true);
            Process process = builder.start();
            synchronized (lock) {
                coreProcess = process;
                configFile = config;
                processOutputTail = new ArrayDeque<>();
            }
            Thread reader = new Thread(() -> pumpOutput(process), "CollabLite Core Output");
            reader.setDaemon(true);
            reader.start();
        } catch (IOException failure) {
            throw new JoinException("组网组件启动失败：" + failure.getMessage(), failure);
        }
    }

    /// Reads the core's combined output into the bounded diagnostic tail
    /// until the process ends.
    private void pumpOutput(Process process) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                synchronized (lock) {
                    Deque<String> tail = processOutputTail;
                    if (tail != null) {
                        if (tail.size() >= PROCESS_OUTPUT_TAIL_LINES) {
                            tail.removeFirst();
                        }
                        tail.addLast(line);
                    }
                }
            }
        } catch (IOException ended) {
            // The process ended; the tail keeps its last lines for diagnostics.
        }
    }

    /// Returns whether the core process is running.
    private boolean isAlive() {
        synchronized (lock) {
            Process current = coreProcess;
            return current != null && current.isAlive();
        }
    }

    /// Fails with the unexpected-exit message when the core process is no
    /// longer running.
    private void throwIfDead() throws JoinException {
        if (!isAlive()) {
            throw new JoinException("组网组件已意外退出。" + tailText());
        }
    }

    /// Returns the recent core-output excerpt for failure messages, or an
    /// empty string when no output was captured.
    private String tailText() {
        List<String> recent;
        synchronized (lock) {
            Deque<String> tail = processOutputTail;
            if (tail == null || tail.isEmpty()) {
                return "";
            }
            recent = new ArrayList<>(tail);
        }
        int from = Math.max(0, recent.size() - FAILURE_TAIL_LINES);
        return "最近输出：" + String.join(" | ", recent.subList(from, recent.size()));
    }

    /// Tears down the core process, deletes its config and clears the
    /// derived state.
    private void stopCore() {
        synchronized (lock) {
            Process current = coreProcess;
            coreProcess = null;
            Path config = configFile;
            configFile = null;
            processOutputTail = null;
            if (current != null && current.isAlive()) {
                current.destroy();
                try {
                    if (!current.waitFor(3, TimeUnit.SECONDS)) {
                        current.destroyForcibly();
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    current.destroyForcibly();
                }
            }
            if (config != null) {
                try {
                    Files.deleteIfExists(config);
                } catch (IOException ignored) {
                    // A leftover temp config is overwritten by the OS temp cleaner.
                }
            }
        }
        forwards = List.of();
        languages = List.of();
    }

    /// Destroys the core process on JVM exit.
    private void destroyOnExit() {
        synchronized (lock) {
            Process current = coreProcess;
            if (current != null && current.isAlive()) {
                current.destroy();
                try {
                    if (!current.waitFor(3, TimeUnit.SECONDS)) {
                        current.destroyForcibly();
                    }
                } catch (InterruptedException interrupted) {
                    current.destroyForcibly();
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // CLI queries
    // ------------------------------------------------------------------

    /// Runs `easytier-cli` against the running instance's RPC port and
    /// returns its standard output, or `null` on timeout or failure.
    private @Nullable String runCli(String... arguments) {
        Path cli = cliFile;
        Process current;
        synchronized (lock) {
            current = coreProcess;
        }
        if (cli == null || current == null || !current.isAlive()) {
            return null;
        }
        List<String> command = new ArrayList<>();
        command.add(cli.toString());
        command.add("-p");
        command.add("127.0.0.1:" + rpcPort);
        command.addAll(List.of(arguments));
        try {
            ProcessBuilder builder = new ProcessBuilder(command)
                    .redirectError(ProcessBuilder.Redirect.DISCARD);
            Process cliProcess = builder.start();
            FutureTask<String> output = new FutureTask<>(
                    () -> new String(cliProcess.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            Thread reader = new Thread(output, "CollabLite CLI Reader");
            reader.setDaemon(true);
            reader.start();
            if (!cliProcess.waitFor(CLI_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) {
                cliProcess.destroyForcibly();
                return null;
            }
            if (cliProcess.exitValue() != 0) {
                return null;
            }
            return output.get(5, TimeUnit.SECONDS);
        } catch (IOException | InterruptedException | ExecutionException | TimeoutException failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return null;
        }
    }

    /// Returns the current network peers; an empty list when the query
    /// fails or the process is not ready.
    private List<Peer> queryPeers() {
        String json = runCli("-o", "json", "peer");
        if (json == null) {
            return List.of();
        }
        try {
            List<Peer> result = new ArrayList<>();
            for (Object element : asArray(MiniJson.parse(json.trim()))) {
                Map<String, Object> record = asObject(element);
                result.add(new Peer(stringOf(record, "hostname"), stringOf(record, "ipv4")));
            }
            return result;
        } catch (RuntimeException malformed) {
            return List.of();
        }
    }

    /// Returns the connected public node count, `-1` when unknown.
    private int countConnectedNodes() {
        String json = runCli("-o", "json", "connector");
        if (json == null) {
            return -1;
        }
        try {
            int count = 0;
            for (Object element : asArray(MiniJson.parse(json.trim()))) {
                // status 0 = connected
                if (intOf(asObject(element), "status") == 0) {
                    count++;
                }
            }
            return count;
        } catch (RuntimeException malformed) {
            return -1;
        }
    }

    /// Reads a JSON object member as a string, returning an empty string
    /// for absent or non-string members.
    private static String stringOf(Map<String, Object> object, String key) {
        Object value = object.get(key);
        return value instanceof String text ? text : "";
    }

    /// Reads a JSON object member as an integer, mapping a missing or
    /// non-numeric member to an impossible sentinel value.
    private static int intOf(Map<String, Object> object, String key) {
        Object value = object.get(key);
        return value instanceof Double number ? number.intValue() : Integer.MIN_VALUE;
    }

    /// Casts a parsed JSON value to an array, mapping anything else to an
    /// empty list.
    @SuppressWarnings("unchecked")
    private static List<Object> asArray(Object value) {
        return value instanceof List<?> list ? (List<Object>) list : List.of();
    }

    /// Casts a parsed JSON value to an object, mapping anything else to an
    /// empty map.
    @SuppressWarnings("unchecked")
    private static Map<String, Object> asObject(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    // ------------------------------------------------------------------
    // Embedded binary location and verification
    // ------------------------------------------------------------------

    /// Detects the platform of the current machine.
    private static Platform detectPlatform() throws JoinException {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        boolean x64 = "x86_64".equals(arch) || "amd64".equals(arch);
        boolean arm64 = "aarch64".equals(arch) || "arm64".equals(arch);
        if (os.contains("windows")) {
            if (x64) {
                return Platform.WINDOWS_X86_64;
            }
            if (arm64) {
                return Platform.WINDOWS_ARM64;
            }
        } else if (os.contains("linux")) {
            if (x64) {
                return Platform.LINUX_X86_64;
            }
            if (arm64) {
                return Platform.LINUX_AARCH64;
            }
        } else if (os.contains("mac")) {
            if (x64) {
                return Platform.MACOS_X86_64;
            }
            if (arm64) {
                return Platform.MACOS_AARCH64;
            }
        }
        throw new JoinException("当前操作系统或架构不受支持：" + os + " / " + arch);
    }

    /// Locates one embedded EasyTier binary in the candidate directories and
    /// verifies it against the pinned v2.6.4 digest, so a truncated or
    /// tampered package is rejected before any process starts.
    private Path locateBinary(Platform platform, boolean core) throws JoinException {
        String fileName = core ? platform.coreFile : platform.cliFile;
        String expectedDigest = core ? platform.coreDigest : platform.cliDigest;
        for (Path directory : candidateDirectories()) {
            Path file = directory.resolve(fileName);
            if (Files.isRegularFile(file) && matchesDigest(file, expectedDigest)) {
                return file;
            }
        }
        throw new JoinException("未找到组网组件 EasyTier v" + VERSION + " 的 " + fileName
                + "（或文件校验失败）。请使用完整的 CollabLite 官方分发包，解压后保持目录结构完整。");
    }

    /// Returns the directories searched for the embedded binaries: the
    /// `collablite.easytier.dir` override, the working directory, the jlink
    /// image root and its parent (the package root of a distribution zip),
    /// and the application jar's neighborhood for bare `java -jar` runs.
    private static List<Path> candidateDirectories() {
        List<Path> result = new ArrayList<>();
        String override = System.getProperty("collablite.easytier.dir");
        if (override != null && !override.isBlank()) {
            result.add(Path.of(override));
        }
        result.add(Path.of("").toAbsolutePath());
        String javaHome = System.getProperty("java.home");
        if (javaHome != null) {
            Path home = Path.of(javaHome);
            result.add(home);
            Path parent = home.getParent();
            if (parent != null) {
                result.add(parent);
            }
        }
        try {
            java.security.ProtectionDomain domain =
                    NetworkJoiner.class.getProtectionDomain();
            if (domain.getCodeSource() != null && domain.getCodeSource().getLocation() != null) {
                Path source = Path.of(domain.getCodeSource().getLocation().toURI());
                Path parent = source.getParent();
                if (parent != null) {
                    result.add(parent);
                    Path grandParent = parent.getParent();
                    if (grandParent != null) {
                        result.add(grandParent);
                    }
                }
            }
        } catch (URISyntaxException | RuntimeException inaccessible) {
            // Dev runs without a usable code-source location keep the
            // remaining candidates.
        }
        return result;
    }

    /// Returns whether the file's SHA-256 matches the expected digest.
    private static boolean matchesDigest(Path file, String expectedDigest) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (java.io.InputStream input = Files.newInputStream(file)) {
                byte[] buffer = new byte[81920];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest()).equalsIgnoreCase(expectedDigest);
        } catch (NoSuchAlgorithmException | IOException failure) {
            return false;
        }
    }

    // ------------------------------------------------------------------
    // Config and helpers
    // ------------------------------------------------------------------

    /// Builds the EasyTier TOML configuration of the guest instance,
    /// mirroring the main application's guest configuration flag by flag:
    /// no virtual network adapter or admin rights (`no_tun`), latency-first
    /// routing, the KCP/QUIC proxies with Zstandard compression, private
    /// relay mode and the built-in community nodes for rendezvous.
    private String buildToml(String networkName, String networkSecret) {
        StringBuilder toml = new StringBuilder();
        toml.append("hostname = ").append(quote(GUEST_PREFIX + randomHex(8))).append('\n');
        toml.append("dhcp = true\n");
        toml.append("listeners = [\"tcp://0.0.0.0:0\", \"udp://0.0.0.0:0\"]\n");
        toml.append("tcp_whitelist = [\"0\"]\n");
        toml.append("udp_whitelist = []\n\n");
        toml.append("[network_identity]\n");
        toml.append("network_name = ").append(quote(networkName)).append('\n');
        toml.append("network_secret = ").append(quote(networkSecret)).append("\n\n");
        for (String peer : BUILT_IN_NODES) {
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
        return toml.toString();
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

    /// Sleeps, converting an interrupt into a [JoinException].
    private static void sleep(long millis) throws JoinException {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new JoinException("加入操作已中断。", interrupted);
        }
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
        } catch (IOException occupied) {
            return false;
        }
    }

    /// Generates `digits` lowercase hex characters.
    private String randomHex(int digits) {
        byte[] bytes = new byte[(digits + 1) / 2];
        random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes).substring(0, digits);
    }

    // ------------------------------------------------------------------
    // Invite-code contract
    // ------------------------------------------------------------------

    /// The invite-code contract of the collaboration feature, aligned line
    /// by line with the main application's `InviteCode` (FR-043): `A/`
    /// prefix, 16 base31 digits (alphabet without `0`, `1`, `I`, `O`, `L`)
    /// plus a position-weighted mod-31 check digit; the first 8 digits
    /// derive the virtual network name and the last 8 the network secret.
    private static final class InviteCodes {

        /// The canonical invite-code prefix.
        private static final String PREFIX = "A/";

        /// The base31 alphabet without the easily-confused characters.
        private static final String ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";

        /// The number of payload digits (15 random + 1 check digit).
        private static final int DIGIT_COUNT = 16;

        /// The extraction pattern: an optional prefix, four groups of four
        /// alphabet characters with optional separators between them.
        private static final Pattern CODE_PATTERN = Pattern.compile(
                "(?:A/)?([2-9A-HJKMNP-Z]{4})[-\\s]*([2-9A-HJKMNP-Z]{4})[-\\s]*([2-9A-HJKMNP-Z]{4})[-\\s]*([2-9A-HJKMNP-Z]{4})",
                Pattern.CASE_INSENSITIVE);

        private InviteCodes() {
        }

        /// Extracts an invite code from arbitrary pasted text: matching is
        /// case-insensitive and tolerates a missing `A/` prefix and missing
        /// separators. A match whose checksum is invalid is rejected.
        ///
        /// @param text the pasted text; never `null`
        /// @return the canonical code, or `null` when no valid code is contained
        private static @Nullable String tryParse(String text) {
            if (text.isEmpty()) {
                return null;
            }
            Matcher matcher = CODE_PATTERN.matcher(text);
            if (!matcher.find()) {
                return null;
            }
            String digits = (matcher.group(1) + matcher.group(2) + matcher.group(3) + matcher.group(4))
                    .toUpperCase(Locale.ROOT);
            if (!isChecksumValid(digits)) {
                return null;
            }
            return PREFIX + digits.substring(0, 4) + "-" + digits.substring(4, 8)
                    + "-" + digits.substring(8, 12) + "-" + digits.substring(12, 16);
        }

        /// Returns the virtual network name of a code: the fixed
        /// `ayaka-collab-` prefix plus the code's first 8 digits.
        private static String toNetworkName(String code) {
            return "ayaka-collab-" + rawDigits(code).substring(0, 8);
        }

        /// Returns the virtual network secret of a code: its last 8 digits.
        private static String toNetworkSecret(String code) {
            return rawDigits(code).substring(8);
        }

        /// Validates a 16-digit string: every digit is in the alphabet and
        /// the position-weighted sum (digit index × (i + 1)) is divisible
        /// by 31, so any single-character change is detected.
        private static boolean isChecksumValid(String digits) {
            if (digits.length() != DIGIT_COUNT) {
                return false;
            }
            int sum = 0;
            for (int i = 0; i < DIGIT_COUNT; i++) {
                int index = ALPHABET.indexOf(digits.charAt(i));
                if (index < 0) {
                    return false;
                }
                sum += index * (i + 1);
            }
            return sum % 31 == 0;
        }

        /// Extracts the 16-digit payload of an already validated code:
        /// strips the `A/` prefix, upper-cases and drops every
        /// non-alphanumeric character.
        ///
        /// @throws IllegalArgumentException when the code is malformed
        private static String rawDigits(String code) {
            String text = code.trim();
            if (text.length() >= PREFIX.length()
                    && text.regionMatches(true, 0, PREFIX, 0, PREFIX.length())) {
                text = text.substring(PREFIX.length());
            }
            StringBuilder digits = new StringBuilder(DIGIT_COUNT);
            for (char c : text.toUpperCase(Locale.ROOT).toCharArray()) {
                if ((c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z')) {
                    digits.append(c);
                }
            }
            if (digits.length() != DIGIT_COUNT) {
                throw new IllegalArgumentException("Malformed invite code: " + code);
            }
            return digits.toString();
        }
    }

    // ------------------------------------------------------------------
    // Minimal JSON reader
    // ------------------------------------------------------------------

    /// A minimal recursive-descent JSON reader for the EasyTier CLI's
    /// `-o json` output (objects, arrays, strings, numbers, booleans and
    /// null); CollabLite ships no JSON library, so this covers exactly the
    /// CLI's output shape.
    private static final class MiniJson {

        /// The input text.
        private final String text;

        /// The read position.
        private int index;

        private MiniJson(String text) {
            this.text = text;
        }

        /// Parses one JSON document.
        ///
        /// @param text the CLI's JSON output
        /// @return a [Map], [List], [String], [Double], [Boolean] or `null`
        /// @throws IllegalArgumentException on malformed input
        static Object parse(String text) {
            MiniJson parser = new MiniJson(text);
            parser.skipWhitespace();
            Object value = parser.parseValue();
            parser.skipWhitespace();
            if (parser.index != parser.text.length()) {
                throw new IllegalArgumentException("Trailing JSON content at " + parser.index);
            }
            return value;
        }

        /// Parses one JSON value.
        private Object parseValue() {
            char c = peek();
            switch (c) {
                case '{':
                    return parseObject();
                case '[':
                    return parseArray();
                case '"':
                    return parseString();
                case 't':
                    expect("true");
                    return Boolean.TRUE;
                case 'f':
                    expect("false");
                    return Boolean.FALSE;
                case 'n':
                    expect("null");
                    return null;
                default:
                    return parseNumber();
            }
        }

        /// Parses a JSON object.
        private Map<String, Object> parseObject() {
            index++; // '{'
            Map<String, Object> result = new HashMap<>();
            skipWhitespace();
            if (peek() == '}') {
                index++;
                return result;
            }
            while (true) {
                skipWhitespace();
                String key = parseString();
                skipWhitespace();
                if (peek() != ':') {
                    throw new IllegalArgumentException("Expected ':' at " + index);
                }
                index++;
                skipWhitespace();
                result.put(key, parseValue());
                skipWhitespace();
                char next = peek();
                index++;
                if (next == '}') {
                    return result;
                }
                if (next != ',') {
                    throw new IllegalArgumentException("Expected ',' or '}' at " + (index - 1));
                }
            }
        }

        /// Parses a JSON array.
        private List<Object> parseArray() {
            index++; // '['
            List<Object> result = new ArrayList<>();
            skipWhitespace();
            if (peek() == ']') {
                index++;
                return result;
            }
            while (true) {
                skipWhitespace();
                result.add(parseValue());
                skipWhitespace();
                char next = peek();
                index++;
                if (next == ']') {
                    return result;
                }
                if (next != ',') {
                    throw new IllegalArgumentException("Expected ',' or ']' at " + (index - 1));
                }
            }
        }

        /// Parses a JSON string with escape sequences.
        private String parseString() {
            if (peek() != '"') {
                throw new IllegalArgumentException("Expected string at " + index);
            }
            index++;
            StringBuilder result = new StringBuilder();
            while (index < text.length()) {
                char c = text.charAt(index++);
                if (c == '"') {
                    return result.toString();
                }
                if (c == '\\') {
                    char escaped = text.charAt(index++);
                    switch (escaped) {
                        case '"':
                            result.append('"');
                            break;
                        case '\\':
                            result.append('\\');
                            break;
                        case '/':
                            result.append('/');
                            break;
                        case 'b':
                            result.append('\b');
                            break;
                        case 'f':
                            result.append('\f');
                            break;
                        case 'n':
                            result.append('\n');
                            break;
                        case 'r':
                            result.append('\r');
                            break;
                        case 't':
                            result.append('\t');
                            break;
                        case 'u':
                            result.append((char) Integer.parseInt(text.substring(index, index + 4), 16));
                            index += 4;
                            break;
                        default:
                            throw new IllegalArgumentException("Bad escape at " + index);
                    }
                } else {
                    result.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated string");
        }

        /// Parses a JSON number.
        private Double parseNumber() {
            int start = index;
            while (index < text.length() && "+-0123456789.eE".indexOf(text.charAt(index)) >= 0) {
                index++;
            }
            if (start == index) {
                throw new IllegalArgumentException("Bad value at " + start);
            }
            return Double.parseDouble(text.substring(start, index));
        }

        /// Consumes a literal.
        private void expect(String literal) {
            if (!text.startsWith(literal, index)) {
                throw new IllegalArgumentException("Bad literal at " + index);
            }
            index += literal.length();
        }

        /// Returns the next character.
        private char peek() {
            if (index >= text.length()) {
                throw new IllegalArgumentException("Unexpected end of JSON");
            }
            return text.charAt(index);
        }

        /// Skips whitespace.
        private void skipWhitespace() {
            while (index < text.length() && Character.isWhitespace(text.charAt(index))) {
                index++;
            }
        }
    }
}
