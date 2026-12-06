// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.mcp;

import org.bluesilveemperor.hmcl.ayakaleaf.crypto.SecretBox;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// Bearer-token authentication for the local MCP service (US6 / FR-024).
///
/// The token is 32 bytes of `SecureRandom` entropy, base64url-encoded
/// without padding, persisted as an AES-256-GCM envelope through
/// [SecretBox] so it never rests in clear text. Request validation is
/// constant-time ([MessageDigest.isEqual]) so remote timing cannot leak
/// the token byte-by-byte; requests that fail validation are rejected
/// before any JSON-RPC parsing happens.
@NotNullByDefault
public final class McpAuth {

    /// The random token length in bytes.
    private static final int TOKEN_LENGTH_BYTES = 32;

    /// The minimum accepted token length when loading a persisted token.
    private static final int MIN_TOKEN_LENGTH = 24;

    /// The token entropy source.
    private static final SecureRandom RANDOM = new SecureRandom();

    private McpAuth() {
    }

    /// Generates a fresh random Bearer token (base64url, no padding).
    ///
    /// @return the token string
    public static String generateToken() {
        byte[] bytes = new byte[TOKEN_LENGTH_BYTES];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /// Loads the persisted token, creating and persisting a fresh one
    /// when the file is missing, malformed, or fails to decrypt (for
    /// example after a key file reset).
    ///
    /// @param box the codec bound to the installation's AyakaLeaf key
    /// @param tokenFile the token envelope location, e.g.
    ///                  `private/ayakaleaf-mcp-token`
    /// @return the clear-text Bearer token
    /// @throws IOException when the token file cannot be read or written
    public static String loadOrCreateToken(SecretBox box, Path tokenFile) throws IOException {
        if (Files.exists(tokenFile)) {
            try {
                String token = box.decrypt(Files.readString(tokenFile, StandardCharsets.UTF_8).trim());
                if (token.length() >= MIN_TOKEN_LENGTH) {
                    return token;
                }
                LOG.warning("[AyakaLeaf] the persisted MCP token is too short; regenerating");
            } catch (RuntimeException e) {
                // A tampered envelope or a replaced key file both land here;
                // a fresh token keeps the service usable and locks out the
                // old one.
                LOG.warning("[AyakaLeaf] the persisted MCP token cannot be decrypted; regenerating", e);
            }
        }
        String token = generateToken();
        saveToken(box, tokenFile, token);
        return token;
    }

    /// Persists a token as an encrypted envelope, creating parent
    /// directories as needed.
    ///
    /// @param box the codec bound to the installation's AyakaLeaf key
    /// @param tokenFile the token envelope location
    /// @param token the clear-text Bearer token
    /// @throws IOException when the token file cannot be written
    public static void saveToken(SecretBox box, Path tokenFile, String token) throws IOException {
        Path parent = tokenFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(tokenFile, box.encrypt(token), StandardCharsets.UTF_8);
    }

    /// Validates a provided Bearer token against the expected one in
    /// constant time; a length mismatch short-circuits without leaking
    /// the expected length through the comparison loop.
    ///
    /// @param expected the persisted token
    /// @param provided the candidate read from the request
    /// @return whether the candidate matches the expected token
    public static boolean tokenMatches(String expected, @Nullable String provided) {
        if (provided == null || provided.isEmpty()) {
            return false;
        }
        byte[] expectedBytes = expected.getBytes(StandardCharsets.UTF_8);
        byte[] providedBytes = provided.getBytes(StandardCharsets.UTF_8);
        return expectedBytes.length == providedBytes.length
                && MessageDigest.isEqual(expectedBytes, providedBytes);
    }
}
