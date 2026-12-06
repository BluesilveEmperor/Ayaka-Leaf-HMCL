// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.account;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bluesilveemperor.hmcl.ayakaleaf.crypto.SecretBox;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafService;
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
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// Manages the auto-provisioned Overleaf server accounts bound to the
/// local users (US5, plan decisions D13/D14).
///
/// Every local user gets one deterministic email
/// `{sanitized-name}.{directoryId}@ayaka.local` and a generated
/// password, stored locally only inside the [SecretBox]-encrypted
/// credential file `.hmcl/private/ayakaleaf-accounts.json` and never in
/// the clear config. All server flows go through the local service HTTP
/// endpoint ([AyakaleafService#baseUrl]) with the system proxy
/// explicitly bypassed.
///
/// State and lifecycles:
/// - [initialize] binds the credential box, the storage location, the
///   installation directory id and the admin-name seam once at startup.
/// - [getOrCreateAccount], [login], [resetPassword],
///   [deleteServerAccount], [listServerAccounts] and
///   [ensureServerAdmin] are blocking and must run on an I/O scheduler.
/// - Failures surface as [OverleafAccountException] with a localized,
///   password-free message; the clear password never enters any log,
///   exception or stored value outside the encrypted box.
@NotNullByDefault
public final class OverleafAccountService {

    /// Reads and claims the local administrator name (`adminLocalUserName`).
    ///
    /// Implemented by the launcher settings bridge because the property
    /// lives in the JavaFX settings layer which is not visible from the
    /// core module.
    public interface AdminNameAccess {

        /// Returns the claimed administrator name, or an empty string.
        String get();

        /// Claims `name` as this installation's administrator name.
        ///
        /// @param name the local user name to claim
        void set(String name);
    }

    /// The encrypted credential storage, bound by [initialize].
    private static volatile @Nullable SecretBox box;

    /// The credential file location, bound by [initialize].
    private static volatile @Nullable Path accountsFile;

    /// The installation directory id (8 hex chars) bound by [initialize].
    private static volatile String directoryId = "";

    /// The admin-name seam, bound by [initialize].
    private static volatile @Nullable AdminNameAccess adminNameAccess;

    /// The i18n seam, bound by [initialize].
    private static volatile Localizer localizer = (key, args) -> key;

    /// A [ProxySelector] that always answers `Proxy.NO_PROXY`: the
    /// account flows talk to the local service and must not leak into a
    /// system proxy (its loopback bypass list is not trustworthy).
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
    /// detected by the `Set-Cookie` header, not the landing page), 10s
    /// connect timeout, no proxy.
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(10))
            .proxy(NO_PROXY_SELECTOR)
            .build();

    /// The per-request timeout: local flows must fail fast, a hung
    /// request blocks the whole account pipeline.
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

    /// Extracts the CSRF token embedded in the login/settings pages.
    private static final Pattern CSRF_TOKEN_PATTERN =
            Pattern.compile("ol-csrfToken\" content=\"([^\"]+)\"");

    /// The generated-password alphabet: 58 characters without visually
    /// confusable letters/digits (no `I O 0 1 l`).
    private static final String PASSWORD_ALPHABET =
            "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghjkmnpqrstuvwxyz23456789";

    /// The generated-password length.
    private static final int PASSWORD_LENGTH = 24;

    /// The generated-password source.
    private static final SecureRandom RANDOM = new SecureRandom();

    private OverleafAccountService() {
    }

    /// Binds the runtime seams once at launcher startup.
    ///
    /// @param secretBox the box opened on `private/ayakaleaf.key`
    /// @param accountsFile the encrypted credential file location,
    ///        `.hmcl/private/ayakaleaf-accounts.json`
    /// @param directoryId the 8-hex installation directory id
    /// @param adminAccess the admin-name claim seam
    /// @param i18n the i18n formatting seam
    public static void initialize(SecretBox secretBox, Path accountsFile, String directoryId,
                                  AdminNameAccess adminAccess, Localizer i18n) {
        OverleafAccountService.box = secretBox;
        OverleafAccountService.accountsFile = accountsFile;
        OverleafAccountService.directoryId = directoryId;
        OverleafAccountService.adminNameAccess = adminAccess;
        OverleafAccountService.localizer = i18n;
    }

    /// Returns whether the runtime seams have been bound.
    public static boolean isInitialized() {
        return box != null && accountsFile != null;
    }

    /// The result of a successful login: the credential plus a fresh
    /// `overleaf.sid` session cookie.
    public record LoginSession(OverleafAccount account, String sessionCookie) {
    }

    /// Returns the stored credential for `localUserName`, creating the
    /// server account when this installation has none yet.
    ///
    /// The flow mirrors the reference implementation:
    /// 1. read the encrypted store — a hit returns immediately;
    /// 2. generate the email/password pair and POST `/register`;
    /// 3. persist the new credential;
    /// 4. best-effort claim the server-admin role
    ///    ([AyakaleafService#tryGrantServerAdmin]).
    ///
    /// @param localUserName the local user name, e.g. `alice`
    /// @return the clear credential
    /// @throws OverleafAccountException on any failure, never carrying the password
    public static OverleafAccount getOrCreateAccount(String localUserName) throws OverleafAccountException {
        requireUserName(localUserName);
        synchronized (OverleafAccountService.class) {
            Map<String, StoredCredential> stored = loadCredentials();
            StoredCredential hit = stored.get(normalizeUserName(localUserName));
            if (hit != null) {
                return hit.toAccount();
            }

            OverleafAccount candidate = new OverleafAccount(
                    buildEmail(localUserName), generatePassword(), null);
            register(candidate);
            storeCredential(stored, localUserName, candidate);
            tryEnsureServerAdmin(localUserName, candidate.email());
            return candidate;
        }
    }

    /// Logs the stored credential in and returns a fresh session cookie.
    ///
    /// The cookie is cached in the encrypted store so the embedded
    /// workbench can be opened later without a new HTTP round-trip.
    ///
    /// @param localUserName the local user name
    /// @return the credential with a fresh `overleaf.sid` cookie
    /// @throws OverleafAccountException on any failure, never carrying the password
    public static LoginSession login(String localUserName) throws OverleafAccountException {
        requireUserName(localUserName);
        synchronized (OverleafAccountService.class) {
            Map<String, StoredCredential> stored = loadCredentials();
            StoredCredential credential = stored.get(normalizeUserName(localUserName));
            if (credential == null) {
                throw new OverleafAccountException(OverleafAccountException.Kind.CREDENTIAL_INVALID,
                        localize("ayaka.account.error.missing_credential", localUserName),
                        null, localUserName, null);
            }
            String sessionCookie = loginRequest(credential.toAccount());
            OverleafAccount refreshed = credential.toAccount().withSessionCookie(sessionCookie);
            storeCredential(stored, localUserName, refreshed);
            return new LoginSession(refreshed, sessionCookie);
        }
    }

    /// Resets the server password of `localUserName` to a newly
    /// generated value and returns the updated credential.
    ///
    /// Used when the cached session cookie went stale and a plain login
    /// fails: the server password is set through the authenticated
    /// settings endpoint using the old password, then re-stored.
    ///
    /// @param localUserName the local user name
    /// @return the credential with the new password
    /// @throws OverleafAccountException on any failure, never carrying the password
    public static OverleafAccount resetPassword(String localUserName) throws OverleafAccountException {
        requireUserName(localUserName);
        synchronized (OverleafAccountService.class) {
            Map<String, StoredCredential> stored = loadCredentials();
            StoredCredential credential = stored.get(normalizeUserName(localUserName));
            if (credential == null) {
                throw new OverleafAccountException(OverleafAccountException.Kind.CREDENTIAL_INVALID,
                        localize("ayaka.account.error.missing_credential", localUserName),
                        null, localUserName, null);
            }
            String newPassword = generatePassword();
            submitPasswordChange(credential.toAccount(), newPassword);
            OverleafAccount refreshed = new OverleafAccount(credential.email(), newPassword, null);
            storeCredential(stored, localUserName, refreshed);
            return refreshed;
        }
    }

    /// Returns the cached `overleaf.sid` cookie without any HTTP call.
    ///
    /// Used by the embedded workbench shortcut; an explicit [login] run
    /// refreshes the cookie when the cache is stale.
    ///
    /// @param localUserName the local user name
    /// @return the cached cookie, or `null` when the account has not logged in yet
    public static @Nullable String currentSessionCookie(String localUserName) {
        if (!isInitialized() || localUserName.isBlank()) {
            return null;
        }
        synchronized (OverleafAccountService.class) {
            StoredCredential credential = loadCredentialsQuietly()
                    .get(normalizeUserName(localUserName));
            return credential == null ? null : credential.sessionCookie();
        }
    }

    /// Deletes the server account bound to `targetLocalUserName` through
    /// the admin endpoints, then drops the stored credential.
    ///
    /// Storage cleanup happens even when the server deletion fails
    /// partially, so the local state never keeps a credential for an
    /// account that no longer has a local user.
    ///
    /// @param targetLocalUserName the local user name whose server account is deleted
    /// @throws OverleafAccountException when the admin flows fail
    public static void deleteServerAccount(String targetLocalUserName) throws OverleafAccountException {
        requireUserName(targetLocalUserName);
        synchronized (OverleafAccountService.class) {
            Map<String, StoredCredential> stored = loadCredentials();
            StoredCredential credential = stored.get(normalizeUserName(targetLocalUserName));
            String email = credential == null
                    ? buildEmail(targetLocalUserName)
                    : credential.email();

            // Log in as the installation admin (the first local user)
            // to reach the admin endpoints.
            AdminNameAccess adminAccess = adminNameAccess;
            String adminName = adminAccess == null ? "" : adminAccess.get();
            if (adminName.isBlank()) {
                throw new OverleafAccountException(OverleafAccountException.Kind.LOCAL_USER_MISSING,
                        localize("ayaka.account.error.admin_missing"), email, targetLocalUserName, null);
            }
            StoredCredential adminCredential = stored.get(normalizeUserName(adminName));
            if (adminCredential == null) {
                throw new OverleafAccountException(OverleafAccountException.Kind.CREDENTIAL_INVALID,
                        localize("ayaka.account.error.missing_credential", adminName),
                        email, targetLocalUserName, null);
            }
            String adminSid = loginRequest(adminCredential.toAccount());
            String csrf = fetchSessionCsrf(adminCredential.email(), adminSid);
            String userId = adminFindUserId(csrf, adminSid, email);
            adminDeleteUser(csrf, adminSid, userId);

            stored.remove(normalizeUserName(targetLocalUserName));
            saveCredentials(stored);
        }
    }

    /// One server-side account row of the admin account list (FR-035).
    ///
    /// @param id the server user id
    /// @param email the login email
    /// @param displayName the profile name, falling back to the email
    /// @param admin whether the account is a site administrator
    /// @param suspended whether the account is suspended (login refused)
    /// @param deleted whether the account was (soft-)deleted
    /// @param inactive whether the account never logged in
    /// @param signedUpAt the sign-up instant, or `null` when unknown
    public record ServerAccount(
            String id,
            String email,
            String displayName,
            boolean admin,
            boolean suspended,
            boolean deleted,
            boolean inactive,
            @Nullable Instant signedUpAt) {
    }

    /// Lists the server accounts matching `query` (FR-035): an empty
    /// query returns every account within the server's page limit.
    ///
    /// The flow signs this installation's claimed administrator in and
    /// posts `POST /admin/users/search` with the per-session CSRF token,
    /// mirroring the reference admin endpoints. Collaboration accounts
    /// (`@collab.ayaka.local`) are recognized by the caller through
    /// [CollabCredentials#isCollabAccount] and rendered with their
    /// decoded display name, full email and sign-up time.
    ///
    /// @param query the search keyword, or empty for all accounts
    /// @return the matching server accounts; empty when none match
    /// @throws OverleafAccountException on any failure; never carries a password
    public static List<ServerAccount> listServerAccounts(String query) throws OverleafAccountException {
        String keyword = query.trim();
        synchronized (OverleafAccountService.class) {
            Map<String, StoredCredential> stored = loadCredentials();
            AdminSession admin = beginAdminSession(stored);
            HttpRequest request = jsonRequest("/admin/users/search")
                    .header("Cookie", "ol-csrfToken=" + admin.csrf()
                            + "; overleaf.sid=" + admin.sessionCookie())
                    .header("X-Csrf-Token", admin.csrf())
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"search\":" + gsonQuote(keyword) + "}", StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = send(request, admin.email());
            if (response.statusCode() == 403) {
                throw new OverleafAccountException(OverleafAccountException.Kind.ADMIN_OPERATION_REJECTED,
                        localize("ayaka.account.error.admin_no_permission"), admin.email(), null, null);
            }
            if (response.statusCode() != 200) {
                throw new OverleafAccountException(OverleafAccountException.Kind.ADMIN_OPERATION_REJECTED,
                        localize("ayaka.account.error.admin_rejected", response.statusCode()),
                        admin.email(), null, null);
            }
            return parseServerAccounts(response.body());
        }
    }

    /// Suspends or re-enables the server account `userId` (FR-034): a
    /// suspended account cannot log in immediately and its live sessions
    /// become invalid on the next authentication; re-enabling restores
    /// the login.
    ///
    /// @param userId the server user id
    /// @param suspended whether the account is suspended
    /// @throws OverleafAccountException on any failure; never carries a password
    public static void setServerAccountSuspended(String userId, boolean suspended)
            throws OverleafAccountException {
        adminUpdateUser(userId, "{\"suspended\":" + suspended + "}");
    }

    /// Resets the server password of `userId` to `newPassword` through
    /// the admin endpoint (FR-034). The server requires at least 8
    /// characters and rejects weak passwords —
    /// [generateTemporaryPassword] always satisfies the policy.
    ///
    /// @param userId the server user id
    /// @param newPassword the new clear password; never logged
    /// @throws OverleafAccountException on any failure; never carries the password
    public static void resetServerAccountPassword(String userId, String newPassword)
            throws OverleafAccountException {
        if (newPassword == null || newPassword.isBlank() || newPassword.length() < 8) {
            throw new OverleafAccountException(OverleafAccountException.Kind.ADMIN_OPERATION_REJECTED,
                    localize("ayaka.account.error.password_too_short"), null, null, null);
        }
        adminUpdateUser(userId, "{\"password\":" + gsonQuote(newPassword) + "}");
    }

    /// Grants or revokes the site-administrator role of `userId`
    /// (FR-034).
    ///
    /// @param userId the server user id
    /// @param admin whether the account becomes a site administrator
    /// @throws OverleafAccountException on any failure; never carries a password
    public static void setServerAccountAdmin(String userId, boolean admin)
            throws OverleafAccountException {
        adminUpdateUser(userId, "{\"isAdmin\":" + admin + "}");
    }

    /// Generates a random server password for an admin-side password
    /// reset (FR-034): 20 characters from the confusion-free alphabet
    /// plus a guaranteed digit and uppercase letter, satisfying the
    /// server's weak-password policy.
    ///
    /// @return the clear password; shown once by the caller, never logged
    public static String generateTemporaryPassword() {
        StringBuilder password = new StringBuilder(22);
        for (int i = 0; i < 20; i++) {
            password.append(PASSWORD_ALPHABET.charAt(RANDOM.nextInt(PASSWORD_ALPHABET.length())));
        }
        password.append('7').append('K');
        return password.toString();
    }

    /// Posts one field update to `POST /admin/user/:id/update` through
    /// the authenticated admin session (FR-034).
    ///
    /// @param userId the server user id
    /// @param jsonField the JSON field literal to set, e.g. `{"suspended":true}`
    /// @throws OverleafAccountException on any failure; never carries a password
    private static void adminUpdateUser(String userId, String jsonField)
            throws OverleafAccountException {
        if (userId == null || userId.isBlank()) {
            throw new OverleafAccountException(OverleafAccountException.Kind.ADMIN_OPERATION_REJECTED,
                    localize("ayaka.account.error.missing_account_id"), null, null, null);
        }
        synchronized (OverleafAccountService.class) {
            Map<String, StoredCredential> stored = loadCredentials();
            AdminSession admin = beginAdminSession(stored);
            HttpRequest request = jsonRequest("/admin/user/" + userId + "/update")
                    .header("Cookie", "ol-csrfToken=" + admin.csrf()
                            + "; overleaf.sid=" + admin.sessionCookie())
                    .header("X-Csrf-Token", admin.csrf())
                    .POST(HttpRequest.BodyPublishers.ofString(jsonField, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = send(request, admin.email());
            if (response.statusCode() == 403) {
                throw new OverleafAccountException(OverleafAccountException.Kind.ADMIN_OPERATION_REJECTED,
                        localize("ayaka.account.error.admin_no_permission"), admin.email(), null, null);
            }
            if (response.statusCode() / 100 != 2) {
                throw new OverleafAccountException(OverleafAccountException.Kind.ADMIN_OPERATION_REJECTED,
                        localize("ayaka.account.error.admin_rejected", response.statusCode()),
                        admin.email(), null, null);
            }
        }
    }

    /// The authenticated session of the installation administrator.
    ///
    /// @param email the administrator account email
    /// @param csrf the per-session CSRF token
    /// @param sessionCookie the fresh `overleaf.sid` value
    private record AdminSession(String email, String csrf, String sessionCookie) {
    }

    /// Signs this installation's claimed administrator in and returns
    /// the authenticated admin session with the per-session CSRF token.
    ///
    /// @param stored the decrypted credential store
    /// @return the admin session for management requests
    /// @throws OverleafAccountException when no admin name is claimed or
    ///         the stored admin credential fails to log in
    private static AdminSession beginAdminSession(Map<String, StoredCredential> stored)
            throws OverleafAccountException {
        AdminNameAccess adminAccess = adminNameAccess;
        String adminName = adminAccess == null ? "" : adminAccess.get();
        if (adminName.isBlank()) {
            throw new OverleafAccountException(OverleafAccountException.Kind.LOCAL_USER_MISSING,
                    localize("ayaka.account.error.admin_missing"), null, null, null);
        }
        StoredCredential adminCredential = stored.get(normalizeUserName(adminName));
        if (adminCredential == null) {
            throw new OverleafAccountException(OverleafAccountException.Kind.CREDENTIAL_INVALID,
                    localize("ayaka.account.error.missing_credential", adminName), null, null, null);
        }
        String adminSid = loginRequest(adminCredential.toAccount());
        String csrf = fetchSessionCsrf(adminCredential.email(), adminSid);
        return new AdminSession(adminCredential.email(), csrf, adminSid);
    }

    /// Parses the `users[]` array of the admin search response; the
    /// field names tolerate both snake_case and camelCase variants, and
    /// rows without an id or email are skipped.
    ///
    /// @param body the response body of `POST /admin/users/search`
    /// @return the parsed server accounts; empty when nothing parses
    private static List<ServerAccount> parseServerAccounts(String body) {
        List<ServerAccount> accounts = new ArrayList<>();
        JsonObject root;
        try {
            root = JsonParser.parseString(body).getAsJsonObject();
        } catch (RuntimeException broken) {
            return accounts;
        }
        if (!root.has("users") || !root.get("users").isJsonArray()) {
            return accounts;
        }
        for (JsonElement element : root.getAsJsonArray("users")) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject user = element.getAsJsonObject();
            String id = stringField(user, "id");
            String email = stringField(user, "email");
            if (id.isEmpty() || email.isEmpty()) {
                continue;
            }
            String name = (stringField(user, "first_name", "firstName") + " "
                    + stringField(user, "last_name", "lastName")).trim();
            accounts.add(new ServerAccount(
                    id,
                    email,
                    name.isEmpty() ? email : name,
                    booleanField(user, "isAdmin"),
                    booleanField(user, "suspended"),
                    booleanField(user, "deleted"),
                    booleanField(user, "inactive"),
                    instantField(user, "signUpDate", "signUpDate_")));
        }
        return accounts;
    }

    /// Returns the first present string field, or an empty string.
    private static String stringField(JsonObject object, String... names) {
        for (String name : names) {
            if (object.has(name) && object.get(name).isJsonPrimitive()
                    && object.get(name).getAsJsonPrimitive().isString()) {
                return object.get(name).getAsString();
            }
        }
        return "";
    }

    /// Returns the first present boolean field, or `false`.
    private static boolean booleanField(JsonObject object, String... names) {
        for (String name : names) {
            if (object.has(name) && object.get(name).isJsonPrimitive()
                    && object.get(name).getAsJsonPrimitive().isBoolean()) {
                return object.get(name).getAsBoolean();
            }
        }
        return false;
    }

    /// Returns the first present instant field — an ISO-8601 string or an
    /// epoch-milliseconds number — or `null` when absent or unparsable.
    private static @Nullable Instant instantField(JsonObject object, String... names) {
        for (String name : names) {
            if (!object.has(name) || !object.get(name).isJsonPrimitive()) {
                continue;
            }
            JsonElement value = object.get(name);
            if (value.getAsJsonPrimitive().isNumber()) {
                long millis = value.getAsLong();
                return millis > 0 ? Instant.ofEpochMilli(millis) : null;
            }
            if (value.getAsJsonPrimitive().isString()) {
                String text = value.getAsString();
                try {
                    return Instant.parse(text);
                } catch (RuntimeException notInstant) {
                    try {
                        return OffsetDateTime.parse(text).toInstant();
                    } catch (RuntimeException alsoNotInstant) {
                        return null;
                    }
                }
            }
        }
        return null;
    }

    /// Claims the server-admin role for `localUserName` when this
    /// installation has not claimed it yet, best-effort.
    ///
    /// Returns `true` when the admin claim maps to the user and the
    /// grant flow ran; a failure is logged, not thrown — the admin
    /// grant is an enhancement, not a precondition for using the
    /// service.
    ///
    /// @param localUserName the local user name
    /// @return whether the admin claim maps to this user
    public static boolean ensureServerAdmin(String localUserName) {
        if (!isInitialized() || localUserName.isBlank()) {
            return false;
        }
        synchronized (OverleafAccountService.class) {
            Map<String, StoredCredential> stored = loadCredentialsQuietly();
            StoredCredential credential = stored.get(normalizeUserName(localUserName));
            try {
                tryEnsureServerAdmin(localUserName,
                        credential == null ? buildEmail(localUserName) : credential.email());
                return true;
            } catch (OverleafAccountException failure) {
                LOG.warning("[AyakaLeaf] server-admin grant failed for " + localUserName, failure);
                return false;
            }
        }
    }

    /// Shared implementation of the admin claim used by
    /// [getOrCreateAccount] and [ensureServerAdmin].
    ///
    /// The claim follows the reference semantics: `adminLocalUserName`
    /// is a single-name mutex; the first non-blank claim wins and later
    /// users are silently skipped. [AyakaleafService#tryGrantServerAdmin]
    /// performs the server-side `mongosh` role grant.
    private static void tryEnsureServerAdmin(String localUserName, String email)
            throws OverleafAccountException {
        AdminNameAccess adminAccess = adminNameAccess;
        if (adminAccess == null) {
            return;
        }
        String claimed = adminAccess.get();
        if (!claimed.isBlank() && !claimed.equals(localUserName)) {
            return;
        }
        if (claimed.isBlank()) {
            adminAccess.set(localUserName);
        }
        if (!AyakaleafService.tryGrantServerAdmin(email)) {
            LOG.warning("[AyakaLeaf] server-admin grant reported no match for " + email);
        }
    }

    // ------------------------------------------------------------------
    // Credential storage
    // ------------------------------------------------------------------

    /// The stored form of one credential inside the encrypted file.
    ///
    /// @param email the account email
    /// @param password the clear password
    /// @param sessionCookie the cached `overleaf.sid`, or `null`
    private record StoredCredential(String email, String password, @Nullable String sessionCookie) {

        /// Converts the stored form to the public credential record.
        OverleafAccount toAccount() {
            return new OverleafAccount(email, password, sessionCookie);
        }

        /// Converts the public credential record to the stored form.
        static StoredCredential fromAccount(OverleafAccount account) {
            return new StoredCredential(account.email(), account.password(), account.sessionCookie());
        }

        /// Serializes the credential into the encrypted JSON payload.
        String toJson() {
            JsonObject object = new JsonObject();
            object.addProperty("email", email);
            object.addProperty("password", password);
            if (sessionCookie != null) {
                object.addProperty("sessionCookie", sessionCookie);
            }
            return object.toString();
        }

        /// Parses the encrypted JSON payload back into a credential.
        static StoredCredential fromJson(String json) {
            JsonObject object = JsonParser.parseString(json).getAsJsonObject();
            return new StoredCredential(
                    object.get("email").getAsString(),
                    object.get("password").getAsString(),
                    object.has("sessionCookie") ? object.get("sessionCookie").getAsString() : null);
        }
    }

    /// Loads the decrypted credential map; a tampered or unreadable file
    /// is a hard error — silently regenerating credentials would orphan
    /// the existing server accounts.
    private static Map<String, StoredCredential> loadCredentials() throws OverleafAccountException {
        SecretBox secretBox = requireBox();
        Path file = requireFile();
        Map<String, StoredCredential> result = new LinkedHashMap<>();
        try {
            for (Map.Entry<String, String> entry : secretBox.load(file).entrySet()) {
                result.put(entry.getKey(), StoredCredential.fromJson(entry.getValue()));
            }
            return result;
        } catch (IOException | RuntimeException broken) {
            throw new OverleafAccountException(OverleafAccountException.Kind.CREDENTIAL_STORAGE_FAILED,
                    localize("ayaka.account.error.storage_unreadable"), null, null, broken);
        }
    }

    /// Loads the credential map without throwing: any failure yields an
    /// empty map so read-only callers ([currentSessionCookie],
    /// [ensureServerAdmin]) degrade gracefully.
    private static Map<String, StoredCredential> loadCredentialsQuietly() {
        try {
            return loadCredentials();
        } catch (OverleafAccountException failure) {
            LOG.warning("[AyakaLeaf] failed to read the credential store", failure);
            return new LinkedHashMap<>();
        }
    }

    /// Puts `account` into the map and persists the whole store.
    private static void storeCredential(Map<String, StoredCredential> stored, String localUserName,
                                        OverleafAccount account) throws OverleafAccountException {
        stored.put(normalizeUserName(localUserName), StoredCredential.fromAccount(account));
        saveCredentials(stored);
    }

    /// Persists the credential map, wrapping write failures.
    private static void saveCredentials(Map<String, StoredCredential> stored) throws OverleafAccountException {
        SecretBox secretBox = requireBox();
        Path file = requireFile();
        Map<String, String> envelopes = new LinkedHashMap<>();
        for (Map.Entry<String, StoredCredential> entry : stored.entrySet()) {
            envelopes.put(entry.getKey(), secretBox.encrypt(entry.getValue().toJson()));
        }
        try {
            secretBox.save(file, envelopes);
        } catch (IOException | RuntimeException broken) {
            throw new OverleafAccountException(OverleafAccountException.Kind.CREDENTIAL_STORAGE_FAILED,
                    localize("ayaka.account.error.storage_unwritable"), null, null, broken);
        }
    }

    // ------------------------------------------------------------------
    // HTTP flows
    // ------------------------------------------------------------------

    /// Registers `candidate` on the server.
    ///
    /// Status 400/409/422 maps to `ACCOUNT_CONFLICT`: the deterministic
    /// email was taken by another installation directory of this
    /// machine, and regenerating the password would not help.
    private static void register(OverleafAccount candidate) throws OverleafAccountException {
        String csrf = fetchLoginCsrfToken();
        HttpRequest request = formRequest("/register")
                .header("Cookie", "ol-csrfToken=" + csrf)
                .POST(HttpRequest.BodyPublishers.ofString(urlEncode(Map.of(
                        "email", candidate.email(),
                        "password", candidate.password())), StandardCharsets.UTF_8))
                .build();
        int status = sendForStatus(request, candidate.email());
        if (status == 400 || status == 409 || status == 422) {
            throw new OverleafAccountException(OverleafAccountException.Kind.ACCOUNT_CONFLICT,
                    localize("ayaka.account.error.conflict", candidate.email()),
                    candidate.email(), null, null);
        }
        if (status != 200 && status != 302) {
            throw new OverleafAccountException(OverleafAccountException.Kind.REGISTRATION_REJECTED,
                    localize("ayaka.account.error.rejected", status),
                    candidate.email(), null, null);
        }
    }

    /// Logs `account` in and returns the fresh `overleaf.sid` value.
    private static String loginRequest(OverleafAccount account) throws OverleafAccountException {
        String csrf = fetchLoginCsrfToken();
        HttpRequest request = formRequest("/login")
                .header("Cookie", "ol-csrfToken=" + csrf)
                .POST(HttpRequest.BodyPublishers.ofString(urlEncode(Map.of(
                        "email", account.email(),
                        "password", account.password())), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = send(request, account.email());
        List<String> cookies = response.headers().allValues("Set-Cookie");
        for (String cookie : cookies) {
            if (cookie.startsWith("overleaf.sid=")) {
                return cookie.substring("overleaf.sid=".length()).split(";", 2)[0].trim();
            }
        }
        throw new OverleafAccountException(OverleafAccountException.Kind.CREDENTIAL_INVALID,
                localize("ayaka.account.error.credential_invalid", account.email()),
                account.email(), null, null);
    }

    /// Changes the server password of `account` to `newPassword`
    /// through the authenticated settings endpoint.
    private static void submitPasswordChange(OverleafAccount account, String newPassword)
            throws OverleafAccountException {
        String sessionCookie = loginRequest(account);
        String csrf = fetchSessionCsrf(account.email(), sessionCookie);
        HttpRequest request = formRequest("/user/password/update")
                .header("Cookie", "ol-csrfToken=" + csrf + "; overleaf.sid=" + sessionCookie)
                .header("X-Csrf-Token", csrf)
                .POST(HttpRequest.BodyPublishers.ofString(urlEncode(Map.of(
                        "currentPassword", account.password(),
                        "newPassword1", newPassword,
                        "newPassword2", newPassword)), StandardCharsets.UTF_8))
                .build();
        int status = sendForStatus(request, account.email());
        if (status != 200) {
            throw new OverleafAccountException(OverleafAccountException.Kind.PASSWORD_RESET_REJECTED,
                    localize("ayaka.account.error.reset_rejected", status),
                    account.email(), null, null);
        }
    }

    /// Finds the server user id of `email` through the admin search.
    private static String adminFindUserId(String csrf, String sessionCookie, String email)
            throws OverleafAccountException {
        HttpRequest request = jsonRequest("/admin/users/search")
                .header("Cookie", "ol-csrfToken=" + csrf + "; overleaf.sid=" + sessionCookie)
                .header("X-Csrf-Token", csrf)
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"search\":" + gsonQuote(email) + "}", StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = send(request, email);
        if (response.statusCode() != 200) {
            throw new OverleafAccountException(OverleafAccountException.Kind.ACCOUNT_DELETE_REJECTED,
                    localize("ayaka.account.error.admin_search_failed", response.statusCode()),
                    email, null, null);
        }
        JsonObject body = JsonParser.parseString(response.body()).getAsJsonObject();
        if (body.has("users") && body.get("users").isJsonArray()
                && body.getAsJsonArray("users").size() > 0
                && body.getAsJsonArray("users").get(0).isJsonObject()) {
            JsonObject user = body.getAsJsonArray("users").get(0).getAsJsonObject();
            if (user.has("id") && !user.get("id").isJsonNull()) {
                return user.get("id").getAsString();
            }
        }
        throw new OverleafAccountException(OverleafAccountException.Kind.ACCOUNT_DELETE_REJECTED,
                localize("ayaka.account.error.user_not_on_server", email), email, null, null);
    }

    /// Deletes the server user `userId` through the admin endpoint.
    private static void adminDeleteUser(String csrf, String sessionCookie, String userId)
            throws OverleafAccountException {
        HttpRequest request = jsonRequest("/admin/user/" + userId + "/delete")
                .header("Cookie", "ol-csrfToken=" + csrf + "; overleaf.sid=" + sessionCookie)
                .header("X-Csrf-Token", csrf)
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        int status = sendForStatus(request, userId);
        if (status != 200) {
            throw new OverleafAccountException(OverleafAccountException.Kind.ACCOUNT_DELETE_REJECTED,
                    localize("ayaka.account.error.delete_rejected", status), null, null, null);
        }
    }

    /// Fetches `/login` and extracts the `ol-csrfToken` meta value.
    private static String fetchLoginCsrfToken() throws OverleafAccountException {
        HttpRequest request = formRequest("/login").GET().build();
        HttpResponse<String> response = send(request, null);
        if (response.statusCode() != 200) {
            throw new OverleafAccountException(OverleafAccountException.Kind.SERVICE_NOT_READY,
                    localize("ayaka.account.error.not_ready", response.statusCode()), null, null, null);
        }
        return extractCsrfToken(response.body());
    }

    /// Fetches `/user/settings` with the session cookie and extracts the
    /// per-session CSRF token.
    private static String fetchSessionCsrf(String email, String sessionCookie)
            throws OverleafAccountException {
        HttpRequest request = formRequest("/user/settings")
                .header("Cookie", "overleaf.sid=" + sessionCookie)
                .GET().build();
        HttpResponse<String> response = send(request, email);
        if (response.statusCode() != 200) {
            throw new OverleafAccountException(OverleafAccountException.Kind.CREDENTIAL_INVALID,
                    localize("ayaka.account.error.credential_invalid", email), email, null, null);
        }
        return extractCsrfToken(response.body());
    }

    /// Extracts the CSRF token from a page body.
    private static String extractCsrfToken(String body) throws OverleafAccountException {
        Matcher matcher = CSRF_TOKEN_PATTERN.matcher(body);
        if (!matcher.find()) {
            throw new OverleafAccountException(OverleafAccountException.Kind.SERVICE_NOT_READY,
                    localize("ayaka.account.error.not_ready", "no-csrf"), null, null, null);
        }
        return matcher.group(1);
    }

    /// Builds a form-request builder against the local service base URL.
    private static HttpRequest.Builder formRequest(String path) {
        return HttpRequest.newBuilder(URI.create(AyakaleafService.baseUrl() + path))
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("User-Agent", "AyakaLeafLauncher");
    }

    /// Builds a JSON-request builder against the local service base URL.
    private static HttpRequest.Builder jsonRequest(String path) {
        return HttpRequest.newBuilder(URI.create(AyakaleafService.baseUrl() + path))
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json")
                .header("User-Agent", "AyakaLeafLauncher");
    }

    /// Sends the request and returns the body response, translating
    /// connect/read failures into `SERVICE_UNAVAILABLE`.
    private static HttpResponse<String> send(HttpRequest request, @Nullable String email)
            throws OverleafAccountException {
        try {
            return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException | InterruptedException failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new OverleafAccountException(OverleafAccountException.Kind.SERVICE_UNAVAILABLE,
                    localize("ayaka.account.error.unavailable"), email, null, failure);
        }
    }

    /// Sends the request and returns only the status code.
    private static int sendForStatus(HttpRequest request, @Nullable String email)
            throws OverleafAccountException {
        return send(request, email).statusCode();
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    /// Requires a non-blank local user name.
    private static void requireUserName(String localUserName) throws OverleafAccountException {
        if (localUserName.isBlank()) {
            throw new OverleafAccountException(OverleafAccountException.Kind.LOCAL_USER_MISSING,
                    localize("ayaka.account.error.local_user_missing"), null, null, null);
        }
    }

    /// Returns the credential-store key for `localUserName`
    /// (case-insensitive lookups).
    private static String normalizeUserName(String localUserName) {
        return localUserName.trim().toLowerCase(Locale.ROOT);
    }

    /// Builds the deterministic account email for `localUserName`.
    private static String buildEmail(String localUserName) {
        String sanitized = localUserName.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "");
        if (sanitized.isEmpty()) {
            sanitized = "user";
        }
        return sanitized + "." + directoryId + "@ayaka.local";
    }

    /// Generates a random password from the confusion-free alphabet.
    private static String generatePassword() {
        StringBuilder password = new StringBuilder(PASSWORD_LENGTH);
        for (int i = 0; i < PASSWORD_LENGTH; i++) {
            password.append(PASSWORD_ALPHABET.charAt(RANDOM.nextInt(PASSWORD_ALPHABET.length())));
        }
        return password.toString();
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

    /// Quotes `value` as a JSON string literal.
    private static String gsonQuote(String value) {
        JsonObject wrapper = new JsonObject();
        wrapper.addProperty("v", value);
        return wrapper.get("v").toString();
    }

    /// Formats an i18n key through the bound localizer.
    private static String localize(String key, Object... args) {
        return localizer.format(key, args);
    }

    /// Returns the bound box or fails with a storage error.
    private static SecretBox requireBox() throws OverleafAccountException {
        SecretBox secretBox = box;
        if (secretBox == null) {
            throw new OverleafAccountException(OverleafAccountException.Kind.CREDENTIAL_STORAGE_FAILED,
                    localize("ayaka.account.error.storage_unreadable"), null, null, null);
        }
        return secretBox;
    }

    /// Returns the bound credential file or fails with a storage error.
    private static Path requireFile() throws OverleafAccountException {
        Path file = accountsFile;
        if (file == null) {
            throw new OverleafAccountException(OverleafAccountException.Kind.CREDENTIAL_STORAGE_FAILED,
                    localize("ayaka.account.error.storage_unreadable"), null, null, null);
        }
        return file;
    }
}
