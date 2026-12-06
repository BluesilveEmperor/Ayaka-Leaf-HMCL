// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.collablite;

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
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The CollabLite pairing client (US11): registers and signs in the
/// collaboration account on the forwarded host address, aligned line by
/// line with the main application's `CollabPairingService` and
/// `CollabCredentials` (FR-043) — identical display-name sanitization,
/// collaboration email shape
/// (`{sanitized}.{4-hex guest id}@collab.ayaka.local`), 24-character
/// confusion-free password alphabet, CSRF warm-up semantics and
/// login-success detection through the `Set-Cookie: overleaf.sid=` header.
///
/// Unlike the main application, CollabLite keeps the credential in memory
/// only — the zero-dependency client has no encrypted store — and hands it
/// to the user through the copyable display, so the guest signs in inside
/// the system browser with the shown credentials. An account registered
/// during this run is retained after a failed login, so a retry signs in
/// instead of registering a duplicate; a pairing failure never rolls back
/// the port forwards established by [NetworkJoiner] (FR-043) and is
/// retryable through the same「加入协作」button.
///
/// No message or exception ever carries the clear password.
@NotNullByDefault
public final class PairingClient {

    /// The collaboration account email domain, identical to the main
    /// application's `CollabCredentials` domain.
    public static final String COLLAB_EMAIL_DOMAIN = "collab.ayaka.local";

    /// The upper bound of the sanitized display-name length.
    public static final int MAX_DISPLAY_NAME_LENGTH = 32;

    /// The collab-password alphabet: 58 characters without the visually
    /// confusable letters and digits (no `I O 0 1 l`), identical to the
    /// main application's alphabet.
    private static final String PASSWORD_ALPHABET =
            "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghjkmnpqrstuvwxyz23456789";

    /// The generated collab-password length.
    private static final int PASSWORD_LENGTH = 24;

    /// The guest-id length in lowercase hex digits.
    private static final int GUEST_ID_DIGITS = 4;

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
        public void connectFailed(URI uri, SocketAddress socketAddress, IOException failure) {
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

    /// Source of randomness for guest ids and passwords.
    private static final SecureRandom RANDOM = new SecureRandom();

    /// The account registered during this run, retained across a failed
    /// login so a retry signs in instead of registering a duplicate.
    private @Nullable Credential registered;

    /// The paired collaboration credential shown in the UI; the clear
    /// password exists in memory only.
    ///
    /// @param email the collaboration account email
    /// @param password the clear password; never logged or persisted
    public record Credential(String email, String password) {
    }

    /// A pairing failure carrying a user-ready Chinese reason; the message
    /// never contains the password.
    public static final class PairException extends Exception {

        /// Creates the failure.
        ///
        /// @param message the user-readable failure reason
        public PairException(String message) {
            super(message);
        }

        /// Creates the failure with its cause.
        ///
        /// @param message the user-readable failure reason
        /// @param cause the underlying failure; never carries the password
        public PairException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /// Pairs (or retries pairing) the collaboration account against the
    /// forwarded host address: an account already registered during this
    /// run signs in directly; otherwise the collaboration email derived
    /// from the display name is registered first and retained immediately,
    /// so even a failed login reuses the account on retry (no duplicates).
    ///
    /// @param baseUrl the host's forwarded base URL, e.g. `http://localhost:8080`
    /// @param displayName the raw guest display name; an empty value falls
    ///        back to `guest` through the sanitization
    /// @return the credential to show to the user
    /// @throws PairException on any failure; the message is a user-ready
    ///         Chinese reason and never carries the password
    public Credential pair(String baseUrl, String displayName) throws PairException {
        Credential account = registered;
        if (account == null) {
            account = new Credential(buildCollabEmail(displayName), generatePassword());
            register(baseUrl, account);
            // Retained immediately: even when the login below fails, a
            // retry signs in instead of registering a duplicate account.
            registered = account;
        }
        login(baseUrl, account);
        return account;
    }

    /// Returns the account registered during this run, or `null` before
    /// the first successful registration.
    ///
    /// @return the retained credential, or `null`
    public @Nullable Credential registeredCredential() {
        return registered;
    }

    /// Resets the in-memory credential; a new invite code invalidates the
    /// previous account association.
    public void reset() {
        registered = null;
    }

    // ------------------------------------------------------------------
    // Contract: sanitization, email, password
    // ------------------------------------------------------------------

    /// Converts a guest display name into a legal email local part
    /// (FR-030, aligned with the main application's `CollabCredentials`):
    /// trim → lowercase → keep only `[a-z0-9._-]`, replacing every other
    /// character with an underscore → fall back to `guest` when empty →
    /// truncate to [MAX_DISPLAY_NAME_LENGTH] characters.
    ///
    /// @param displayName the raw display name, possibly empty
    /// @return the sanitized local part, never empty
    public static String sanitizeDisplayName(String displayName) {
        String lower = displayName.trim().toLowerCase(Locale.ROOT);
        StringBuilder sanitized = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            boolean allowed = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '_' || c == '-';
            sanitized.append(allowed ? c : '_');
        }
        if (sanitized.length() == 0) {
            return "guest";
        }
        return sanitized.length() <= MAX_DISPLAY_NAME_LENGTH
                ? sanitized.toString()
                : sanitized.substring(0, MAX_DISPLAY_NAME_LENGTH);
    }

    /// Builds the collaboration account email:
    /// `{sanitized display name}.{4-hex guest id}@collab.ayaka.local`
    /// (FR-030). The guest id keeps distinct guests with the same display
    /// name from colliding while this machine's email stays stable across
    /// rejoins.
    private static String buildCollabEmail(String displayName) {
        return sanitizeDisplayName(displayName) + "." + getOrCreateGuestId()
                + "@" + COLLAB_EMAIL_DOMAIN;
    }

    /// Generates a random collaboration password: [PASSWORD_LENGTH]
    /// characters from the confusion-free alphabet, the same rule as the
    /// main application (FR-030).
    ///
    /// @return the clear password; never logged or persisted
    private static String generatePassword() {
        StringBuilder password = new StringBuilder(PASSWORD_LENGTH);
        for (int i = 0; i < PASSWORD_LENGTH; i++) {
            password.append(PASSWORD_ALPHABET.charAt(RANDOM.nextInt(PASSWORD_ALPHABET.length())));
        }
        return password.toString();
    }

    /// Reads or first generates this machine's guest identity (4 lowercase
    /// hex digits), persisted in `~/.collablite/guest-id` so the
    /// collaboration email stays stable across rejoins (FR-030); an
    /// unreadable or unwritable location falls back to a per-run identity.
    private static String getOrCreateGuestId() {
        Path file = guestIdFile();
        try {
            if (Files.isRegularFile(file)) {
                String existing = Files.readString(file, StandardCharsets.UTF_8).trim();
                if (isLowercaseHex(existing)) {
                    return existing;
                }
            }
            String guestId = randomHex(GUEST_ID_DIGITS);
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.writeString(file, guestId, StandardCharsets.UTF_8);
            return guestId;
        } catch (IOException | RuntimeException failure) {
            // A per-run identity keeps the flow usable; the email simply
            // changes on the next launch.
            return randomHex(GUEST_ID_DIGITS);
        }
    }

    /// Returns the guest-id file location under the user home directory.
    private static Path guestIdFile() {
        return Path.of(System.getProperty("user.home", "."), ".collablite", "guest-id");
    }

    /// Returns whether the value consists solely of lowercase hex digits.
    private static boolean isLowercaseHex(String value) {
        if (value.length() != GUEST_ID_DIGITS) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ((c < '0' || c > '9') && (c < 'a' || c > 'f')) {
                return false;
            }
        }
        return true;
    }

    /// Generates `digits` lowercase hex characters.
    private static String randomHex(int digits) {
        byte[] bytes = new byte[(digits + 1) / 2];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes).substring(0, digits);
    }

    // ------------------------------------------------------------------
    // HTTP flows
    // ------------------------------------------------------------------

    /// Registers `account` on the host; a 400/409/422 whose body signals
    /// an existing email maps to a conflict message guiding the user to
    /// the two resolution options — the lost-credential scenario gets an
    /// actionable message instead of a silent failure (FR-032 semantics).
    private void register(String baseUrl, Credential account) throws PairException {
        String csrf = fetchCsrfToken(baseUrl);
        HttpRequest request = formRequest(baseUrl, "/register")
                .header("Cookie", "ol-csrfToken=" + csrf)
                .POST(HttpRequest.BodyPublishers.ofString(urlEncode(Map.of(
                        "email", account.email(),
                        "password", account.password())), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = send(baseUrl, request);
        int status = response.statusCode();
        if (status == 200 || status == 302) {
            return;
        }
        String body = response.body();
        if (status == 400 || status == 409 || status == 422) {
            if (containsAlreadyRegistered(body)) {
                throw new PairException("协作账号 " + account.email()
                        + " 已在房主服务端存在，但本机没有它的登录凭据，无法自动登录。"
                        + "可任选其一：①联系房主在「账号中心」重置该账号密码；"
                        + "②修改显示名重新开户。若房主不再需要该账号，"
                        + "也可请其在「账号中心」删除后重试。");
            }
            throw new PairException("注册协作账号 " + account.email() + " 失败（HTTP "
                    + status + "）：" + truncateDetail(body) + "。");
        }
        throw new PairException("房主服务已响应但尚未就绪（HTTP " + status
                + "）：服务可能正在预热，请稍候几秒后重试。");
    }

    /// Signs `account` in, validating the shown credentials. Success is
    /// judged only on the current response: it must carry a
    /// `Set-Cookie: overleaf.sid=` header. Failures distinguish "suspended
    /// by the host" from other login rejections (FR-032 semantics).
    private void login(String baseUrl, Credential account) throws PairException {
        String csrf = fetchCsrfToken(baseUrl);
        HttpRequest request = formRequest(baseUrl, "/login")
                .header("Cookie", "ol-csrfToken=" + csrf)
                .POST(HttpRequest.BodyPublishers.ofString(urlEncode(Map.of(
                        "email", account.email(),
                        "password", account.password())), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = send(baseUrl, request);
        for (String cookie : response.headers().allValues("Set-Cookie")) {
            if (cookie.startsWith("overleaf.sid=")) {
                // The credentials are valid: the guest can sign in inside
                // the browser with the shown email and password.
                return;
            }
        }
        int status = response.statusCode();
        String body = response.body();
        if (containsSuspended(body)) {
            throw new PairException("协作账号 " + account.email() + " 登录失败（HTTP " + status
                    + "）：该账号已被房主停用。请联系房主在「账号中心」启用该账号后重试。");
        }
        throw new PairException("协作账号 " + account.email() + " 登录失败（HTTP " + status
                + "）：邮箱或密码不正确，或该账号已被删除。请联系房主在「账号中心」重置密码后重试。");
    }

    /// Fetches the host's login page and extracts the CSRF token, retrying
    /// the warm-up phase up to [CSRF_READY_RETRY_COUNT] times with a
    /// [CSRF_READY_RETRY_DELAY_MILLIS] delay before failing.
    private static String fetchCsrfToken(String baseUrl) throws PairException {
        String lastStatus = "no-csrf";
        for (int attempt = 1; attempt <= CSRF_READY_RETRY_COUNT; attempt++) {
            HttpRequest request = formRequest(baseUrl, "/login").GET().build();
            HttpResponse<String> response = send(baseUrl, request);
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
                sleep(CSRF_READY_RETRY_DELAY_MILLIS);
            }
        }
        throw new PairException("房主服务已响应但尚未就绪（" + lastStatus
                + "）：未能获取登录页的 CSRF 令牌。服务可能正在预热，请稍候几秒后重试。");
    }

    /// Builds a form-request builder against the forwarded base URL.
    private static HttpRequest.Builder formRequest(String baseUrl, String path) {
        return HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("User-Agent", "AyakaLeafCollabLite");
    }

    /// Sends the request, translating connect and read failures into an
    /// actionable unavailable message.
    private static HttpResponse<String> send(String baseUrl, HttpRequest request)
            throws PairException {
        try {
            return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException | InterruptedException failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new PairException("无法连接房主服务（" + baseUrl
                    + "）：协作转发可能已中断。请确认房主仍在线、网络正常后重试。", failure);
        }
    }

    /// Sleeps, converting an interrupt into a pairing failure.
    private static void sleep(long millis) throws PairException {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new PairException("配对操作已中断。", interrupted);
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
        return haystack.toLowerCase(Locale.ROOT).contains(needle);
    }

    /// Collapses whitespace and truncates a response-body excerpt for
    /// error messages (max [DETAIL_MAX_LENGTH] characters, no password).
    private static String truncateDetail(String detail) {
        if (detail.isBlank()) {
            return "服务端未返回详细原因";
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
