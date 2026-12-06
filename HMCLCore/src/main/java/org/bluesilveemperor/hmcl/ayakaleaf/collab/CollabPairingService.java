// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.collab;

import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccount;
import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccountException;
import org.bluesilveemperor.hmcl.ayakaleaf.service.Localizer;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The guest-side collaboration account auto-pairing service (US7,
/// FR-029/FR-032): after the guest session reaches `READY`, the service
/// registers a collaboration account for the entered display name and
/// signs it in, so the guest opens an already-signed-in workbench with
/// zero web forms.
///
/// Pairing runs as an independent sub-state beside
/// [EasyTierManager]'s session stage: it starts only after the forwards
/// are up, and a pairing failure never touches the forwards — the guest
/// workbench stays reachable and pairing can be retried (plan decision
/// D4). Rejoining with the same invite code reuses the stored credential
/// through [CollabCredentials] and never registers a second account.
///
/// The HTTP flows mirror [org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccountService]
/// point by point but deliberately do not share its client: this service
/// talks to the **forwarded host address**
/// (`http://localhost:<mainForwardPort>`) rather than the local service,
/// sends no cookies across runs and detects login success only through
/// the `Set-Cookie: overleaf.sid=` header of the current response.
///
/// All state is static because the launcher manages exactly one guest
/// session; the owner UI drives [pair] on a worker thread and observes
/// [addChangeListener] callbacks (fired on that worker thread). The
/// failure category is retained in [pairingError] so the page can offer
/// conflict-specific options, and no message ever carries the password.
@NotNullByDefault
public final class CollabPairingService {

    /// The guest-side pairing sub-state, independent of the session stage.
    public enum PairingState {
        /// Not paired: no guest session, or pairing was reset.
        NOT_PAIRED,
        /// Pairing is running; see the status text for the current step.
        PAIRING,
        /// Pairing succeeded; the account and session id are available.
        PAIRED,
        /// Pairing failed; see the status text for the reason. The
        /// forwards stay usable and pairing can be retried.
        FAILED
    }

    /// The CSRF warm-up retry count: the host's web tier may still be
    /// booting right after the forwards come up.
    private static final int CSRF_READY_RETRY_COUNT = 5;

    /// The CSRF warm-up retry delay.
    private static final long CSRF_READY_RETRY_DELAY_MILLIS = 2_000;

    /// The per-request timeout: forwarded flows must fail fast.
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

    /// The connect timeout of the shared client.
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

    /// The cap of the response-detail excerpt embedded in error messages.
    private static final int DETAIL_MAX_LENGTH = 200;

    /// Extracts the CSRF token embedded in the host's login page.
    private static final Pattern CSRF_TOKEN_PATTERN =
            Pattern.compile("ol-csrfToken\" content=\"([^\"]+)\"");

    /// Collapses whitespace in response-detail excerpts.
    private static final Pattern WHITESPACE_PATTERN = Pattern.compile("\\s+");

    /// A [ProxySelector] that always answers `Proxy.NO_PROXY`: the pairing
    /// flows talk to a loopback forward and must not leak into a system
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

    /// The shared HTTP client: never follows redirects (login success is
    /// detected by the `Set-Cookie` header, not the landing page), no
    /// proxy, short connect timeout.
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(CONNECT_TIMEOUT)
            .proxy(NO_PROXY_SELECTOR)
            .build();

    /// The i18n seam, bound by [initialize].
    private static volatile Localizer text = (key, args) -> key;

    /// The change listeners observing every pairing state transition.
    private static final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    /// The current pairing state.
    private static volatile PairingState pairingState = PairingState.NOT_PAIRED;

    /// The pairing progress or failure reason; never contains a password.
    private static volatile String pairingStatusText = "";

    /// The failure category of the last failed pairing, or `null`.
    private static volatile @Nullable OverleafAccountException.Kind pairingError;

    /// The paired collaboration account; `null` outside a successful pairing.
    private static volatile @Nullable OverleafAccount guestAccount;

    /// The `overleaf.sid` of the paired account; `null` outside a
    /// successful pairing.
    private static volatile @Nullable String guestSessionId;

    /// Guards against concurrent pairing runs.
    private static final AtomicBoolean pairing = new AtomicBoolean();

    /// Bumped by every [reset] so a run whose session died mid-flight
    /// never commits its result over the reset state.
    private static volatile int generation;

    /// Whether the session-end auto-reset listener was registered.
    private static boolean sessionListenerRegistered;

    private CollabPairingService() {
    }

    /// Binds the i18n seam and registers the session-end auto-reset
    /// listener once at launcher startup: whenever the collaboration
    /// session stops, fails or leaves the guest role, the pairing state
    /// resets to `NOT_PAIRED`.
    ///
    /// @param i18n the i18n formatting seam
    public static synchronized void initialize(Localizer i18n) {
        text = i18n;
        if (!sessionListenerRegistered) {
            sessionListenerRegistered = true;
            EasyTierManager.addChangeListener(CollabPairingService::resetWhenSessionEnded);
        }
    }

    /// Registers a listener invoked after every pairing state change.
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

    /// Returns the current pairing state.
    public static PairingState state() {
        return pairingState;
    }

    /// Returns the pairing progress or failure reason; empty when idle.
    public static String statusText() {
        return pairingStatusText;
    }

    /// Returns the failure category of the last failed pairing, or `null`
    /// when the last pairing succeeded or never ran. The page uses it to
    /// offer conflict-specific handling options.
    public static @Nullable OverleafAccountException.Kind pairingError() {
        return pairingError;
    }

    /// Returns the paired collaboration account, or `null`; the clear
    /// password never leaves this value into logs or exceptions.
    public static @Nullable OverleafAccount guestAccount() {
        return guestAccount;
    }

    /// Returns the `overleaf.sid` of the paired account, or `null`.
    public static @Nullable String guestSessionId() {
        return guestSessionId;
    }

    /// Runs (or retries) the collaboration account pairing, blocking until
    /// it finishes; the caller drives it on an I/O scheduler.
    ///
    /// The flow mirrors the reference implementation: load the stored
    /// credential of the invite code — a hit signs it in directly, a miss
    /// registers `{collab email} + {random password}` and persists the
    /// credential immediately after a successful registration, so a later
    /// login failure still reuses the account on retry (no duplicates).
    /// Every failure lands in `FAILED` with a structured, password-free
    /// reason while the session stays `READY`.
    ///
    /// @param displayName the guest display name; sanitized by
    ///        [CollabCredentials], an empty value falls back to `guest`
    /// @return whether the pairing run started; `false` when another run
    ///         is in progress or the guest session is not ready
    public static boolean pair(String displayName) {
        if (!pairing.compareAndSet(false, true)) {
            return false;
        }
        try {
            String baseUrl = EasyTierManager.guestBaseUrl();
            String inviteCode = EasyTierManager.inviteCode();
            if (EasyTierManager.role() != EasyTierManager.Role.GUEST
                    || EasyTierManager.stage() != EasyTierManager.Stage.READY
                    || baseUrl == null || inviteCode.isEmpty()) {
                // The forwards are not up (a rare race right after join):
                // stay NOT_PAIRED and let the page show the unpaired state.
                return false;
            }

            int runGeneration = generation;
            PairingState finalState;
            String finalText;
            OverleafAccountException.@Nullable Kind finalError = null;
            OverleafAccount finalAccount = null;
            String finalSessionId = null;
            try {
                // 1) Reuse the stored credential of this invite code:
                //    rejoining never registers a second account (FR-032).
                OverleafAccount credential = CollabCredentials.tryLoadCredential(inviteCode);
                boolean register = credential == null;
                setState(PairingState.PAIRING, tr(register
                        ? "ayaka.collab.pairing.state.register"
                        : "ayaka.collab.pairing.state.login"));

                OverleafAccount account;
                if (register) {
                    // 2) No usable credential: register with the collab
                    //    email derived from the display name and a random
                    //    password (a corrupt credential file lands here too).
                    account = new OverleafAccount(
                            CollabCredentials.buildCollabEmail(displayName),
                            CollabCredentials.generateCollabPassword(), null);
                } else {
                    account = credential;
                }

                CollabAccountClient client = new CollabAccountClient(baseUrl);
                if (register) {
                    // 3) Register, then persist the credential immediately:
                    //    even when the login below fails, a retry signs in
                    //    instead of registering a duplicate account.
                    client.register(account);
                    CollabCredentials.saveCredential(inviteCode, account);
                }

                // 4) Sign in; failures distinguish "suspended by the host"
                //    from "password mismatch" (FR-032).
                String sessionId = client.login(account);

                finalState = PairingState.PAIRED;
                finalText = tr("ayaka.collab.pairing.paired");
                finalAccount = account;
                finalSessionId = sessionId;
                LOG.info("[AyakaLeaf] collaboration account paired: " + account.email());
            } catch (OverleafAccountException failure) {
                LOG.warning("[AyakaLeaf] collaboration account pairing failed (forwards stay usable)", failure);
                finalState = PairingState.FAILED;
                finalText = failure.getMessage();
                finalError = failure.getKind();
            } catch (RuntimeException unexpected) {
                LOG.warning("[AyakaLeaf] collaboration account pairing failed (forwards stay usable)", unexpected);
                finalState = PairingState.FAILED;
                finalText = tr("ayaka.collab.pairing.error.unexpected", String.valueOf(unexpected.getMessage()));
                finalError = OverleafAccountException.Kind.REGISTRATION_REJECTED;
            }

            if (runGeneration != generation) {
                // The session ended mid-pairing; the reset already restored
                // NOT_PAIRED, so a stale result is never committed.
                return false;
            }
            pairingState = finalState;
            pairingStatusText = finalText;
            pairingError = finalError;
            guestAccount = finalAccount;
            guestSessionId = finalSessionId;
            fireChanged();
            return true;
        } finally {
            pairing.set(false);
        }
    }

    /// Resets the pairing sub-state; safe to call at any time. Invoked
    /// automatically when the collaboration session ends.
    public static void reset() {
        generation++;
        pairingState = PairingState.NOT_PAIRED;
        pairingStatusText = "";
        pairingError = null;
        guestAccount = null;
        guestSessionId = null;
        fireChanged();
    }

    /// Resets the pairing state whenever the collaboration session is no
    /// longer a ready guest session; registered on [EasyTierManager] once
    /// by [initialize].
    private static void resetWhenSessionEnded() {
        if (EasyTierManager.role() != EasyTierManager.Role.GUEST
                || EasyTierManager.stage() != EasyTierManager.Stage.READY) {
            reset();
        }
    }

    /// Commits an intermediate pairing state and notifies the listeners.
    private static void setState(PairingState state, String status) {
        pairingState = state;
        pairingStatusText = status;
        pairingError = null;
        fireChanged();
    }

    /// Notifies every registered listener.
    private static void fireChanged() {
        for (Runnable listener : listeners) {
            listener.run();
        }
    }

    /// Formats an i18n key through the bound seam.
    private static String tr(String key, Object... args) {
        return text.format(key, args);
    }

    // ------------------------------------------------------------------
    // Hosted HTTP client
    // ------------------------------------------------------------------

    /// The HTTP client for the collaboration account flows against the
    /// host's forwarded address: register and login with the CSRF warm-up
    /// semantics of the reference implementation, reporting every failure
    /// as a structured [OverleafAccountException] whose message never
    /// carries the password.
    private static final class CollabAccountClient {

        /// The host's forwarded base URL, e.g. `http://localhost:8080`.
        private final String baseUrl;

        /// Creates the client for one pairing run.
        ///
        /// @param baseUrl the host's forwarded base URL
        CollabAccountClient(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        /// Registers `account` on the host; a 400/409/422 whose body
        /// signals an existing email maps to `ACCOUNT_CONFLICT` — the
        /// lost-credential reinstall scenario gets an actionable message
        /// instead of a silent failure (FR-032).
        ///
        /// @param account the collaboration account to register
        /// @throws OverleafAccountException on any failure; never carries the password
        private void register(OverleafAccount account) throws OverleafAccountException {
            String csrf = fetchCsrfToken();
            HttpRequest request = formRequest("/register")
                    .header("Cookie", "ol-csrfToken=" + csrf)
                    .POST(HttpRequest.BodyPublishers.ofString(urlEncode(Map.of(
                            "email", account.email(),
                            "password", account.password())), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = send(request);
            int status = response.statusCode();
            if (status == 200 || status == 302) {
                return;
            }
            String body = response.body();
            if (status == 400 || status == 409 || status == 422) {
                if (containsAlreadyRegistered(body)) {
                    throw new OverleafAccountException(OverleafAccountException.Kind.ACCOUNT_CONFLICT,
                            tr("ayaka.collab.pairing.error.conflict", account.email()),
                            account.email(), null, null);
                }
                throw new OverleafAccountException(OverleafAccountException.Kind.REGISTRATION_REJECTED,
                        tr("ayaka.collab.pairing.error.rejected",
                                account.email(), status, truncateDetail(body)),
                        account.email(), null, null);
            }
            throw new OverleafAccountException(OverleafAccountException.Kind.SERVICE_NOT_READY,
                    tr("ayaka.collab.pairing.error.not_ready", "HTTP " + status),
                    account.email(), null, null);
        }

        /// Signs `account` in and returns the fresh `overleaf.sid` value.
        ///
        /// Success is judged only on the current response: it must carry a
        /// `Set-Cookie: overleaf.sid=` header (never a cookie reused from
        /// an earlier run). Failures distinguish "suspended by the host"
        /// from "password mismatch" (FR-032).
        ///
        /// @param account the registered collaboration account
        /// @return the `overleaf.sid` value of this login response
        /// @throws OverleafAccountException on any failure; never carries the password
        private String login(OverleafAccount account) throws OverleafAccountException {
            String csrf = fetchCsrfToken();
            HttpRequest request = formRequest("/login")
                    .header("Cookie", "ol-csrfToken=" + csrf)
                    .POST(HttpRequest.BodyPublishers.ofString(urlEncode(Map.of(
                            "email", account.email(),
                            "password", account.password())), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = send(request);
            int status = response.statusCode();
            for (String cookie : response.headers().allValues("Set-Cookie")) {
                if (cookie.startsWith("overleaf.sid=")) {
                    return cookie.substring("overleaf.sid=".length()).split(";", 2)[0].trim();
                }
            }

            String body = response.body();
            if (containsSuspended(body)) {
                throw new OverleafAccountException(OverleafAccountException.Kind.CREDENTIAL_INVALID,
                        tr("ayaka.collab.pairing.error.suspended", account.email(), status),
                        account.email(), null, null);
            }
            throw new OverleafAccountException(OverleafAccountException.Kind.CREDENTIAL_INVALID,
                    tr("ayaka.collab.pairing.error.credential_invalid", account.email(), status),
                    account.email(), null, null);
        }

        /// Fetches the host's login page and extracts the CSRF token,
        /// retrying the warm-up phase up to [CSRF_READY_RETRY_COUNT] times
        /// with a [CSRF_READY_RETRY_DELAY_MILLIS] delay before failing
        /// with `SERVICE_NOT_READY`.
        ///
        /// @return the extracted `ol-csrfToken` value
        /// @throws OverleafAccountException when the page stays unusable
        private String fetchCsrfToken() throws OverleafAccountException {
            String lastStatus = "no-csrf";
            for (int attempt = 1; attempt <= CSRF_READY_RETRY_COUNT; attempt++) {
                HttpRequest request = formRequest("/login").GET().build();
                HttpResponse<String> response = send(request);
                if (response.statusCode() == 200) {
                    Matcher matcher = CSRF_TOKEN_PATTERN.matcher(response.body());
                    if (matcher.find()) {
                        return matcher.group(1);
                    }
                    lastStatus = "no-csrf";
                } else {
                    lastStatus = "HTTP " + response.statusCode();
                }
                if (attempt < CSRF_READY_RETRY_COUNT) {
                    LOG.warning("[AyakaLeaf] the host login page is not ready yet (attempt "
                            + attempt + "/" + CSRF_READY_RETRY_COUNT + "); retrying in "
                            + (CSRF_READY_RETRY_DELAY_MILLIS / 1000) + "s");
                    sleep(CSRF_READY_RETRY_DELAY_MILLIS);
                }
            }
            throw new OverleafAccountException(OverleafAccountException.Kind.SERVICE_NOT_READY,
                    tr("ayaka.collab.pairing.error.not_ready", lastStatus), null, null, null);
        }

        /// Builds a form-request builder against the forwarded base URL.
        private HttpRequest.Builder formRequest(String path) {
            return HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .header("User-Agent", "AyakaLeafLauncher");
        }

        /// Sends the request, translating connect and read failures into
        /// `SERVICE_UNAVAILABLE`.
        private HttpResponse<String> send(HttpRequest request) throws OverleafAccountException {
            try {
                return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            } catch (IOException | InterruptedException failure) {
                if (failure instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                throw new OverleafAccountException(OverleafAccountException.Kind.SERVICE_UNAVAILABLE,
                        tr("ayaka.collab.pairing.error.unavailable", baseUrl), null, null, failure);
            }
        }

        /// Sleeps, converting an interrupt into `SERVICE_UNAVAILABLE`.
        private void sleep(long millis) throws OverleafAccountException {
            try {
                Thread.sleep(millis);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new OverleafAccountException(OverleafAccountException.Kind.SERVICE_UNAVAILABLE,
                        tr("ayaka.collab.pairing.error.unavailable", baseUrl), null, null, failure);
            }
        }
    }

    // ------------------------------------------------------------------
    // Body classifiers and helpers
    // ------------------------------------------------------------------

    /// Returns whether a registration response body signals that the email
    /// already exists on the host.
    private static boolean containsAlreadyRegistered(String body) {
        return containsIgnoreCase(body, "already")
                || body.contains("已被使用")
                || body.contains("已被注册")
                || body.contains("已经存在");
    }

    /// Returns whether a login response body signals that the account was
    /// suspended by the host.
    private static boolean containsSuspended(String body) {
        return containsIgnoreCase(body, "suspend")
                || body.contains("停用")
                || body.contains("禁用");
    }

    /// Case-insensitive containment check.
    private static boolean containsIgnoreCase(String haystack, String needle) {
        return haystack.toLowerCase(java.util.Locale.ROOT).contains(needle);
    }

    /// Collapses whitespace and truncates a response-body excerpt for
    /// error messages (max [DETAIL_MAX_LENGTH] characters, no password).
    private static String truncateDetail(String detail) {
        if (detail.isBlank()) {
            return tr("ayaka.collab.pairing.error.no_detail");
        }
        String singleLine = WHITESPACE_PATTERN.matcher(detail).replaceAll(" ").trim();
        return singleLine.length() <= DETAIL_MAX_LENGTH
                ? singleLine
                : singleLine.substring(0, DETAIL_MAX_LENGTH);
    }

    /// Encodes a form body from the given fields.
    private static String urlEncode(Map<String, String> fields) {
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
}
