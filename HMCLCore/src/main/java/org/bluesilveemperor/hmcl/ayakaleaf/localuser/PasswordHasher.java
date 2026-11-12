// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.localuser;

import org.jetbrains.annotations.NotNullByDefault;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.spec.InvalidKeySpecException;
import java.util.Base64;

/// Derives and verifies local-user passwords with PBKDF2-HMAC-SHA256
/// (plan decision D2): 600,000 iterations, a per-user 16-byte random
/// salt and a 32-byte derived key — the OWASP-recommended floor for
/// this primitive.
///
/// Verification compares the derived key against the stored hash in
/// constant time to avoid timing side channels. All methods are
/// blocking and CPU-bound (~half a second per call at the default
/// iteration count); call them from an I/O scheduler, never on the
/// JavaFX application thread.
@NotNullByDefault
public final class PasswordHasher {

    /// The default PBKDF2 iteration count (OWASP floor for HMAC-SHA256).
    public static final int DEFAULT_ITERATIONS = 600_000;

    /// The default derived key length in bytes.
    public static final int DEFAULT_KEY_SIZE = 32;

    /// The random salt length in bytes.
    public static final int SALT_SIZE = 16;

    /// The PBKDF2 transformation identifier.
    private static final String ALGORITHM = "PBKDF2WithHmacSHA256";

    private static final SecureRandom RANDOM = new SecureRandom();

    private PasswordHasher() {
    }

    /// The result of hashing a password: the Base64 key, salt and the
    /// derivation parameters, ready to be stored on a [LocalUser].
    public record Hash(String hash, String salt, int iterations, int keySize) {
    }

    /// Derives the hash of the clear password with a fresh random salt.
    ///
    /// @param password the clear password, never stored or logged
    /// @return the derived hash and its parameters
    public static Hash hash(String password) {
        byte[] salt = new byte[SALT_SIZE];
        RANDOM.nextBytes(salt);
        byte[] key = deriveKey(password, salt, DEFAULT_ITERATIONS, DEFAULT_KEY_SIZE);
        return new Hash(Base64.getEncoder().encodeToString(key),
                Base64.getEncoder().encodeToString(salt),
                DEFAULT_ITERATIONS, DEFAULT_KEY_SIZE);
    }

    /// Verifies a clear password against the stored hash parameters in
    /// constant time.
    ///
    /// @param password the clear password to check
    /// @param hash the Base64 hash stored on the user
    /// @param salt the Base64 salt stored on the user
    /// @param iterations the stored iteration count, falls back to the default when non-positive
    /// @param keySize the stored key size in bytes, falls back to the hash length when non-positive
    /// @return whether the password matches
    public static boolean verify(String password, String hash, String salt, int iterations, int keySize) {
        if (hash.isEmpty() || salt.isEmpty()) {
            return false;
        }
        byte[] saltBytes;
        byte[] expected;
        try {
            saltBytes = Base64.getDecoder().decode(salt);
            expected = Base64.getDecoder().decode(hash);
        } catch (IllegalArgumentException malformed) {
            return false;
        }
        int effectiveIterations = iterations > 0 ? iterations : DEFAULT_ITERATIONS;
        int effectiveKeySize = keySize > 0 ? keySize : expected.length;
        byte[] actual = deriveKey(password, saltBytes, effectiveIterations, effectiveKeySize);
        return MessageDigest.isEqual(actual, expected);
    }

    /// Runs the PBKDF2 key derivation.
    private static byte[] deriveKey(String password, byte[] salt, int iterations, int keySize) {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, keySize * 8);
        try {
            return SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).getEncoded();
        } catch (NoSuchAlgorithmException | InvalidKeySpecException e) {
            throw new IllegalStateException("PBKDF2 password derivation is unavailable", e);
        } finally {
            spec.clearPassword();
        }
    }
}
