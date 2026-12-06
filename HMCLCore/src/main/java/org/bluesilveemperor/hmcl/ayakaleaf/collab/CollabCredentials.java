// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.collab;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccount;
import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccountException;
import org.bluesilveemperor.hmcl.ayakaleaf.crypto.SecretBox;
import org.bluesilveemperor.hmcl.ayakaleaf.service.Localizer;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Locale;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The collaboration guest-account contract source, guest side (US7):
/// the per-installation guest identity, the display-name sanitization, the
/// collaboration email generation, the per-invite-code credential storage
/// and the host-side collaboration-account recognition.
///
/// This class is the single source of truth shared by the launcher and the
/// lightweight CollabLite client (US11): the sanitization rules, the email
/// shape, the password alphabet and the credential-file layout must stay
/// aligned with CollabLite's pairing client, which mirrors them line by
/// line; changing this class requires updating the lightweight side too.
///
/// Contract highlights:
/// - the collaboration email is
///   `{sanitized display name}.{4-hex guest id}@collab.ayaka.local`,
///   domain-separated from the host-local users' `ayaka.local` namespace;
/// - credentials are stored per 16-digit invite-code key, with both the
///   email and the password [SecretBox]-encrypted and written atomically
///   through a temporary file;
/// - rejoining with the same invite code reuses the stored credential and
///   never registers a second account (FR-032);
/// - the clear password exists only in memory: it never enters any log,
///   exception message or unencrypted file (FR-031).
@NotNullByDefault
public final class CollabCredentials {

    /// The collaboration account email domain, separated from the
    /// host-local users' `ayaka.local` namespace.
    public static final String COLLAB_EMAIL_DOMAIN = "collab.ayaka.local";

    /// The upper bound of the sanitized display-name length.
    public static final int MAX_DISPLAY_NAME_LENGTH = 32;

    /// The email suffix identifying a collaboration account.
    private static final String EMAIL_SUFFIX = "@" + COLLAB_EMAIL_DOMAIN;

    /// The collab-password alphabet: 58 characters without the visually
    /// confusable letters and digits (no `I O 0 1 l`), identical to the
    /// host-side account password alphabet.
    private static final String PASSWORD_ALPHABET =
            "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghjkmnpqrstuvwxyz23456789";

    /// The generated collab-password length.
    private static final int PASSWORD_LENGTH = 24;

    /// The guest-id length in lowercase hex digits.
    private static final int GUEST_ID_DIGITS = 4;

    /// Source of randomness for guest ids and passwords.
    private static final SecureRandom RANDOM = new SecureRandom();

    /// The encrypted-credential codec, bound by [initialize].
    private static volatile @Nullable SecretBox box;

    /// The guest-id file location, bound by [initialize].
    private static volatile @Nullable Path guestIdFile;

    /// The per-invite-code credential directory, bound by [initialize].
    private static volatile @Nullable Path credentialsDirectory;

    /// The i18n seam for user-visible storage errors.
    private static volatile Localizer text = (key, args) -> key;

    private CollabCredentials() {
    }

    /// Binds the runtime seams once at launcher startup.
    ///
    /// @param secretBox the box opened on `private/ayakaleaf.key`
    /// @param guestIdFilePath the guest-id file location
    /// @param credentialsDir the per-invite-code credential directory
    /// @param i18n the i18n formatting seam
    public static void initialize(SecretBox secretBox, Path guestIdFilePath,
                                  Path credentialsDir, Localizer i18n) {
        CollabCredentials.box = secretBox;
        CollabCredentials.guestIdFile = guestIdFilePath;
        CollabCredentials.credentialsDirectory = credentialsDir;
        CollabCredentials.text = i18n;
    }

    /// Reads or first generates this installation's guest identity (4
    /// lowercase hex digits): generated exactly once and persisted, it
    /// distinguishes guests sharing a display name while keeping this
    /// installation's identity stable across rejoins (FR-030).
    ///
    /// @return the 4-hex guest id
    /// @throws OverleafAccountException when the id file cannot be written
    public static synchronized String getOrCreateGuestId() throws OverleafAccountException {
        String existing = tryReadGuestId();
        if (existing != null) {
            return existing;
        }

        Path file = requireGuestIdFile();
        String guestId = randomHex(GUEST_ID_DIGITS);
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            atomicWrite(file, guestId);
        } catch (IOException | RuntimeException failure) {
            throw new OverleafAccountException(OverleafAccountException.Kind.CREDENTIAL_STORAGE_FAILED,
                    tr("ayaka.collab.pairing.error.guest_id", file, failure), null, null, failure);
        }

        LOG.info("[AyakaLeaf] generated the collaboration guest instance id '." + guestId + "'");
        return guestId;
    }

    /// Converts a guest display name into a legal email local part
    /// (FR-030): trim → lowercase → keep only `[a-z0-9._-]`, replacing
    /// every other character (Chinese, spaces, `@`, …) with an underscore
    /// → fall back to `guest` when empty → truncate to
    /// [MAX_DISPLAY_NAME_LENGTH] characters.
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
    /// `{sanitized display name}.{4-hex guest id}@collab.ayaka.local`.
    /// The guest id keeps distinct guests with the same display name from
    /// colliding while this installation's email stays stable across
    /// rejoins.
    ///
    /// @param displayName the raw display name, possibly empty
    /// @return the collaboration email
    /// @throws OverleafAccountException when the guest id cannot be created
    public static String buildCollabEmail(String displayName) throws OverleafAccountException {
        return sanitizeDisplayName(displayName) + "." + getOrCreateGuestId()
                + "@" + COLLAB_EMAIL_DOMAIN;
    }

    /// Generates a random collaboration password: [PASSWORD_LENGTH]
    /// characters from the confusion-free alphabet, the same rule as the
    /// host-side local-user passwords (FR-030).
    ///
    /// @return the clear password; never logged or persisted unencrypted
    public static String generateCollabPassword() {
        StringBuilder password = new StringBuilder(PASSWORD_LENGTH);
        for (int i = 0; i < PASSWORD_LENGTH; i++) {
            password.append(PASSWORD_ALPHABET.charAt(RANDOM.nextInt(PASSWORD_ALPHABET.length())));
        }
        return password.toString();
    }

    /// Loads the stored credential of an invite code (rejoin reuse,
    /// FR-032). A missing file, broken JSON, an unreadable file or a
    /// failed decryption all yield `null`, so the caller registers a fresh
    /// account.
    ///
    /// @param inviteCode the invite code in any accepted form
    /// @return the stored credential, or `null` when none is usable
    public static @Nullable OverleafAccount tryLoadCredential(String inviteCode) {
        String key = normalizeInviteKey(inviteCode);
        if (key == null) {
            return null;
        }
        SecretBox secretBox = box;
        Path directory = credentialsDirectory;
        if (secretBox == null || directory == null) {
            return null;
        }
        Path file = directory.resolve(key + ".json");
        try {
            if (!Files.exists(file)) {
                return null;
            }
            JsonObject root = JsonParser
                    .parseString(Files.readString(file, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            String email = secretBox.decrypt(root.get("email").getAsString());
            String password = secretBox.decrypt(root.get("password").getAsString());
            if (email.isEmpty() || password.isEmpty()) {
                return null;
            }
            // The stored email is returned as-is, never recomputed, so an
            // existing collaboration identity survives rule changes.
            return new OverleafAccount(email, password, null);
        } catch (IOException | RuntimeException broken) {
            return null;
        }
    }

    /// Atomically persists the credential of an invite code (FR-031):
    /// both the email and the password are [SecretBox]-encrypted into one
    /// JSON file named after the 16-digit invite key, written through a
    /// temporary file and an atomic replace so no other process ever
    /// reads a half-written credential.
    ///
    /// @param inviteCode the invite code; its 16-digit key isolates the file
    /// @param account the collaboration account; the clear password exists
    ///                only in memory and never reaches the disk unencrypted
    /// @throws OverleafAccountException when the code is unusable or the
    ///         file cannot be written; never carries the password
    public static void saveCredential(String inviteCode, OverleafAccount account)
            throws OverleafAccountException {
        String key = normalizeInviteKey(inviteCode);
        if (key == null) {
            throw new OverleafAccountException(OverleafAccountException.Kind.CREDENTIAL_STORAGE_FAILED,
                    tr("ayaka.collab.pairing.error.bad_invite"), account.email(), null, null);
        }
        SecretBox secretBox = requireBox();
        Path directory = requireDirectory();
        Path target = directory.resolve(key + ".json");
        JsonObject root = new JsonObject();
        root.addProperty("email", secretBox.encrypt(account.email()));
        root.addProperty("password", secretBox.encrypt(account.password()));
        try {
            Files.createDirectories(directory);
            atomicWrite(target, root.toString());
        } catch (IOException | RuntimeException failure) {
            throw new OverleafAccountException(OverleafAccountException.Kind.CREDENTIAL_STORAGE_FAILED,
                    tr("ayaka.collab.pairing.error.storage", target, failure),
                    account.email(), null, failure);
        }
    }

    /// Returns whether the email belongs to a collaboration account,
    /// recognized by the `@collab.ayaka.local` domain suffix; reused by
    /// the host-side account center marking.
    ///
    /// @param email the account email
    /// @return whether the email is a collaboration account email
    public static boolean isCollabAccount(String email) {
        return email.length() >= EMAIL_SUFFIX.length()
                && email.regionMatches(true, email.length() - EMAIL_SUFFIX.length(),
                EMAIL_SUFFIX, 0, EMAIL_SUFFIX.length());
    }

    /// Decodes the guest display name from a collaboration email: strips
    /// the `@collab.ayaka.local` domain and the trailing `.{4-hex guest
    /// id}` suffix. Returns `null` for non-collaboration emails or empty
    /// results.
    ///
    /// @param email the account email
    /// @return the decoded display name, or `null`
    public static @Nullable String tryDecodeDisplayName(String email) {
        if (!isCollabAccount(email)) {
            return null;
        }
        String localPart = email.substring(0, email.length() - EMAIL_SUFFIX.length()).trim();
        // The guest id is exactly 4 lowercase hex digits at the tail.
        if (localPart.length() > GUEST_ID_DIGITS + 1
                && localPart.charAt(localPart.length() - (GUEST_ID_DIGITS + 1)) == '.') {
            String suffix = localPart.substring(localPart.length() - GUEST_ID_DIGITS);
            boolean hex = true;
            for (int i = 0; i < suffix.length() && hex; i++) {
                char c = suffix.charAt(i);
                if ((c < '0' || c > '9') && (c < 'a' || c > 'f')) {
                    hex = false;
                }
            }
            if (hex) {
                localPart = localPart.substring(0, localPart.length() - (GUEST_ID_DIGITS + 1));
            }
        }
        return localPart.isEmpty() ? null : localPart;
    }

    /// Normalizes an invite code into the credential storage key: 16
    /// alphanumeric characters with the `A/` prefix character and every
    /// separator stripped, upper-cased. Returns `null` when no 16-digit
    /// key can be derived.
    ///
    /// @param inviteCode the invite code in any accepted form
    /// @return the 16-character storage key, or `null`
    public static @Nullable String normalizeInviteKey(String inviteCode) {
        if (inviteCode.isEmpty()) {
            return null;
        }
        StringBuilder digits = new StringBuilder(20);
        for (char c : inviteCode.trim().toUpperCase(Locale.ROOT).toCharArray()) {
            if ((c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z')) {
                digits.append(c);
            }
        }
        String key = digits.toString();
        // Strip the `A/` prefix character when present (17 chars, leading 'A').
        if (key.length() == 17 && key.charAt(0) == 'A') {
            key = key.substring(1);
        }
        return key.length() == 16 ? key : null;
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    /// Reads and validates the guest-id file (4 lowercase hex digits);
    /// returns `null` when absent or invalid.
    private static @Nullable String tryReadGuestId() {
        Path file = guestIdFile;
        if (file == null || !Files.exists(file)) {
            return null;
        }
        try {
            String value = Files.readString(file, StandardCharsets.UTF_8).trim();
            if (value.length() != GUEST_ID_DIGITS) {
                return null;
            }
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if ((c < '0' || c > '9') && (c < 'a' || c > 'f')) {
                    return null;
                }
            }
            return value;
        } catch (IOException broken) {
            return null;
        }
    }

    /// Writes `content` to `target` atomically: the content first lands in
    /// a sibling temporary file, which then replaces the target through an
    /// atomic move (with a plain-replace fallback on file systems without
    /// atomic-move support).
    ///
    /// @param target the destination file
    /// @param content the file content
    /// @throws IOException when the write or the move fails
    private static void atomicWrite(Path target, String content) throws IOException {
        Path temp = target.resolveSibling(target.getFileName().toString() + ".tmp");
        Files.writeString(temp, content, StandardCharsets.UTF_8);
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException fallback) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /// Generates `digits` lowercase hex characters.
    private static String randomHex(int digits) {
        byte[] bytes = new byte[(digits + 1) / 2];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes).substring(0, digits);
    }

    /// Returns the bound box or fails with a storage error.
    private static SecretBox requireBox() throws OverleafAccountException {
        SecretBox secretBox = box;
        if (secretBox == null) {
            throw uninitialized();
        }
        return secretBox;
    }

    /// Returns the bound guest-id file or fails with a storage error.
    private static Path requireGuestIdFile() throws OverleafAccountException {
        Path file = guestIdFile;
        if (file == null) {
            throw uninitialized();
        }
        return file;
    }

    /// Returns the bound credential directory or fails with a storage error.
    private static Path requireDirectory() throws OverleafAccountException {
        Path directory = credentialsDirectory;
        if (directory == null) {
            throw uninitialized();
        }
        return directory;
    }

    /// Builds the exception for an uninitialized seam.
    private static OverleafAccountException uninitialized() {
        return new OverleafAccountException(OverleafAccountException.Kind.CREDENTIAL_STORAGE_FAILED,
                tr("ayaka.collab.pairing.error.storage", "collab-credentials", "not initialized"),
                null, null, null);
    }

    /// Formats an i18n key through the bound seam.
    private static String tr(String key, Object... args) {
        return text.format(key, args);
    }
}
