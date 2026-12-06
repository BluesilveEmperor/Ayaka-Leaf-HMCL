// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.web;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccountException;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/// The Overleaf site-administration API (US6 / FR-010): account
/// search, suspend/enable, password reset and site-admin promotion,
/// executed through the local administrator's web session.
///
/// Endpoints mirror the image's `modules/admin-tools` router, aligned
/// with the reference implementation:
///
/// - `POST /admin/users/search` — JSON `{"search": keyword}`,
///   response `{users: [...]}`;
/// - `POST /admin/user/:id/update` — JSON `{suspended}` /
///   `{password}` / `{isAdmin}`.
///
/// A 403 answer is reported as "no site-admin permission" instead of a
/// lost session. The mirror has no independent approval state
/// (`EMAIL_CONFIRMATION_DISABLED=true`, registration is effective
/// immediately), so approval actions are modelled as suspend/enable: a
/// suspended account cannot log in and its sessions die on the next
/// authentication, while re-enabling restores it.
///
/// All methods are blocking; call them on an I/O scheduler, never on
/// the JavaFX application thread.
@NotNullByDefault
public final class OverleafAdminApi {

    /// One managed server account, the fields of the
    /// `POST /admin/users/search` response.
    ///
    /// @param id the server user ObjectId
    /// @param email the login email
    /// @param displayName the display name, falling back to the email
    /// @param admin whether the account is a site administrator
    /// @param suspended whether the account is suspended (cannot log in, recoverable)
    /// @param deleted whether the account is soft-deleted (recoverable)
    /// @param inactive whether the account never logged in
    /// @param signUpAtMillis the sign-up time as epoch milliseconds, or `null`
    public record ManagedAccount(String id, String email, String displayName,
                                 boolean admin, boolean suspended, boolean deleted,
                                 boolean inactive, @Nullable Long signUpAtMillis) {

        /// Returns whether the entry needs the administrator's attention
        /// (suspended, deleted or never logged in); the UI highlights
        /// these rows.
        public boolean needsAttention() {
            return suspended || deleted || inactive;
        }
    }

    /// The minimum password length enforced by the server.
    private static final int MIN_PASSWORD_LENGTH = 8;

    /// The temporary-password alphabet: mixed case and digits without
    /// the easily confused `0`, `O`, `1`, `l`, `I`.
    private static final String PASSWORD_ALPHABET =
            "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";

    /// The randomness for temporary passwords.
    private static final SecureRandom RANDOM = new SecureRandom();

    /// The maximum length of an error-message detail excerpt.
    private static final int DETAIL_MAX_LENGTH = 200;

    /// The admin session's web client.
    private final OverleafWebClient client;

    /// Creates the admin API on top of the administrator's web client.
    ///
    /// @param client the web client bound to the admin credential
    public OverleafAdminApi(OverleafWebClient client) {
        this.client = client;
    }

    /// Creates the admin API for the given administrator local user,
    /// resolving (and creating when absent) their server credential.
    ///
    /// @param adminLocalUserName the administrator's local user name
    /// @return the admin API bound to the administrator's session
    /// @throws OverleafAccountException when the credential cannot be resolved
    public static OverleafAdminApi forAdminLocalUser(String adminLocalUserName)
            throws OverleafAccountException {
        return new OverleafAdminApi(OverleafWebClient.forLocalUser(adminLocalUserName));
    }

    /// Searches server accounts; an empty or blank query lists all
    /// accounts within the server-side page limit.
    ///
    /// @param query the free-text search keyword (email fragment), or empty for all
    /// @return the matched accounts, as returned by the server
    /// @throws OverleafWebException on transport, permission or parse failures
    public List<ManagedAccount> searchAccounts(String query) throws OverleafWebException {
        JsonObject payload = new JsonObject();
        payload.addProperty("search", query == null ? "" : query.trim());
        OverleafWebClient.JsonResponse response =
                client.postJson("/admin/users/search", payload.toString());
        requireAdminAllowed(response);
        if (response.status() != 200) {
            throw rejected("搜索账号被拒绝（HTTP " + response.status() + "）："
                    + truncateDetail(response.body()));
        }
        return parseAccounts(response.body());
    }

    /// Suspends or re-enables the account (`suspended`): a suspended
    /// account immediately cannot log in and its existing sessions die
    /// on the next authentication; re-enabling restores it.
    ///
    /// @param userId the target account ObjectId
    /// @param suspended `true` to suspend, `false` to re-enable
    /// @throws OverleafWebException on transport, permission or validation failures
    public void setSuspended(String userId, boolean suspended) throws OverleafWebException {
        JsonObject payload = new JsonObject();
        payload.addProperty("suspended", suspended);
        postUpdate(userId, payload);
    }

    /// Resets the account password; the server requires at least
    /// [MIN_PASSWORD_LENGTH] characters and checks against a
    /// weak-password list.
    ///
    /// @param userId the target account ObjectId
    /// @param newPassword the new clear password, never stored or logged
    /// @throws OverleafWebException on transport, permission or validation failures
    public void resetPassword(String userId, String newPassword) throws OverleafWebException {
        requireUserId(userId);
        if (newPassword == null || newPassword.isBlank() || newPassword.length() < MIN_PASSWORD_LENGTH) {
            throw rejected("新密码至少 " + MIN_PASSWORD_LENGTH + " 位。");
        }
        JsonObject payload = new JsonObject();
        payload.addProperty("password", newPassword);
        postUpdate(userId, payload);
    }

    /// Grants or revokes site-administrator permission (`isAdmin`).
    ///
    /// @param userId the target account ObjectId
    /// @param admin `true` to promote, `false` to demote
    /// @throws OverleafWebException on transport, permission or validation failures
    public void setAdmin(String userId, boolean admin) throws OverleafWebException {
        JsonObject payload = new JsonObject();
        payload.addProperty("isAdmin", admin);
        postUpdate(userId, payload);
    }

    /// Generates a server-policy-compliant random password: 20 random
    /// characters from [PASSWORD_ALPHABET] plus a guaranteed digit and
    /// uppercase letter, so the server's weak-password check cannot
    /// reject the result.
    ///
    /// @return the temporary password for one-time display
    public static String generateTemporaryPassword() {
        StringBuilder password = new StringBuilder(22);
        for (int i = 0; i < 20; i++) {
            password.append(PASSWORD_ALPHABET.charAt(RANDOM.nextInt(PASSWORD_ALPHABET.length())));
        }
        password.append('7').append('K');
        return password.toString();
    }

    // ------------------------------------------------------------------
    // Update plumbing
    // ------------------------------------------------------------------

    /// Performs one `POST /admin/user/:id/update` call.
    private void postUpdate(String userId, JsonObject payload) throws OverleafWebException {
        requireUserId(userId);
        OverleafWebClient.JsonResponse response = client.postJson(
                "/admin/user/" + URLEncoder.encode(userId, StandardCharsets.UTF_8) + "/update",
                payload.toString());
        requireAdminAllowed(response);
        if (response.status() != 200) {
            throw rejected("管理请求被拒绝（HTTP " + response.status() + "）："
                    + truncateDetail(response.body()));
        }
    }

    /// Requires that the answer is not a permission rejection.
    private static void requireAdminAllowed(OverleafWebClient.JsonResponse response)
            throws OverleafWebException {
        if (response.status() == 403) {
            throw rejected("当前管理员账号没有站点管理权限（请确认本机管理员账号在站点内仍是管理员）。");
        }
    }

    /// Requires a non-blank target account id.
    private static void requireUserId(String userId) throws OverleafWebException {
        if (userId == null || userId.isBlank()) {
            throw rejected("缺少目标账号标识。");
        }
    }

    /// Creates an admin-operation rejection.
    private static OverleafWebException rejected(String message) {
        return new OverleafWebException(OverleafWebException.Kind.ADMIN_REJECTED, message, null);
    }

    // ------------------------------------------------------------------
    // Response parsing
    // ------------------------------------------------------------------

    /// Parses the `users` array of the search response; field names
    /// tolerate camelCase and snake_case like the reference
    /// implementation.
    private static List<ManagedAccount> parseAccounts(String body) throws OverleafWebException {
        List<ManagedAccount> accounts = new ArrayList<>();
        try {
            JsonElement rootElement = JsonParser.parseString(body.isBlank() ? "{}" : body);
            if (!rootElement.isJsonObject()) {
                return accounts;
            }
            JsonElement users = rootElement.getAsJsonObject().get("users");
            if (users == null || !users.isJsonArray()) {
                return accounts;
            }
            for (JsonElement entry : users.getAsJsonArray()) {
                if (!entry.isJsonObject()) {
                    continue;
                }
                JsonObject user = entry.getAsJsonObject();
                String id = stringMember(user, "id");
                String email = stringMember(user, "email");
                if (id.isEmpty() || email.isEmpty()) {
                    continue;
                }
                String first = firstString(user, "first_name", "firstName");
                String last = firstString(user, "last_name", "lastName");
                String displayName = (first + " " + last).trim();
                accounts.add(new ManagedAccount(id, email, displayName.isEmpty() ? email : displayName,
                        booleanMember(user, "isAdmin"), booleanMember(user, "suspended"),
                        booleanMember(user, "deleted"), booleanMember(user, "inactive"),
                        dateMember(user, "signUpDate", "signUpDate_")));
            }
            return accounts;
        } catch (JsonParseException | IllegalStateException broken) {
            throw new OverleafWebException(OverleafWebException.Kind.SERVICE_NOT_READY,
                    "搜索账号响应解析失败：服务端返回内容无法识别。", broken);
        }
    }

    /// Reads a string member of a JSON object, defaulting to empty.
    private static String stringMember(JsonObject object, String name) {
        JsonElement value = object.get(name);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }

    /// Reads the first present string member among `names`, defaulting
    /// to empty.
    private static String firstString(JsonObject object, String... names) {
        for (String name : names) {
            JsonElement value = object.get(name);
            if (value != null && value.isJsonPrimitive()) {
                return value.getAsString();
            }
        }
        return "";
    }

    /// Reads a boolean member of a JSON object, defaulting to `false`.
    private static boolean booleanMember(JsonObject object, String name) {
        JsonElement value = object.get(name);
        return value != null && value.isJsonPrimitive() && value.getAsBoolean();
    }

    /// Reads a sign-up date member among `names`: the server may answer
    /// an ISO-8601 string or an epoch-milliseconds number.
    private static @Nullable Long dateMember(JsonObject object, String... names) {
        for (String name : names) {
            JsonElement value = object.get(name);
            if (value == null || !value.isJsonPrimitive()) {
                continue;
            }
            JsonPrimitive primitive = value.getAsJsonPrimitive();
            if (primitive.isNumber()) {
                long millis = primitive.getAsLong();
                return millis > 0 ? millis : null;
            }
            if (primitive.isString()) {
                String raw = primitive.getAsString();
                try {
                    return Instant.parse(raw).toEpochMilli();
                } catch (DateTimeParseException ignored) {
                    // Fall through to the more lenient parsers below.
                }
                try {
                    return OffsetDateTime.parse(raw).toInstant().toEpochMilli();
                } catch (DateTimeParseException ignored) {
                    // Fall through to the naive-local parser below.
                }
                try {
                    return LocalDateTime.parse(raw).toInstant(ZoneOffset.UTC).toEpochMilli();
                } catch (DateTimeParseException ignored) {
                    // Unparseable dates degrade to `null`.
                }
            }
        }
        return null;
    }

    /// Truncates a response body for an error message: collapsed to a
    /// single line, at most [DETAIL_MAX_LENGTH] characters.
    private static String truncateDetail(String body) {
        String detail = body.replace("\r", " ").replace("\n", " ").trim();
        if (detail.length() > DETAIL_MAX_LENGTH) {
            detail = detail.substring(0, DETAIL_MAX_LENGTH) + "…";
        }
        return detail.isEmpty() ? "无详细说明" : detail;
    }
}
