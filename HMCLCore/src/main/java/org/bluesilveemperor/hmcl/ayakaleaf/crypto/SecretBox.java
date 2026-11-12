// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.crypto;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bluesilveemperor.hmcl.util.platform.OperatingSystem;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// AES-256-GCM codec for secrets at rest, bound to a per-installation key file.
///
/// The 32-byte key lives in `.hmcl/private/ayakaleaf.key` (raw bytes) and is created with
/// restrictive permissions on first use: `rw-------` on POSIX systems, and on Windows the
/// inheritance is disabled and access is granted only to the current user, SYSTEM and the
/// Administrators group. Ciphertext files never contain the key; each encrypted value is a
/// self-describing JSON envelope `{"v":1,"iv":…,"ct":…}` with a fresh 12-byte random nonce
/// and a 128-bit authentication tag. Any tampering with the envelope or the key mismatch is
/// reported as [IllegalStateException] by [decrypt].
///
/// The OS keychain is deliberately out of scope for now (plan decision D3); this class is
/// the single seam through which a future keychain-backed key provider can be introduced.
@NotNullByDefault
public final class SecretBox {

    /// The current envelope format version.
    private static final int ENVELOPE_VERSION = 1;

    /// GCM nonce length in bytes (96 bits, the NIST-recommended size).
    private static final int IV_LENGTH_BYTES = 12;

    /// GCM authentication tag length in bits.
    private static final int TAG_LENGTH_BITS = 128;

    /// AES-256 key length in bytes.
    private static final int KEY_LENGTH_BYTES = 32;

    /// The AES-256-GCM transformation used for all secrets.
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKey key;

    /// Creates a box from raw key bytes.
    ///
    /// @param keyBytes exactly 32 bytes of key material
    /// @throws IllegalArgumentException when the key length is not 256 bits
    public static SecretBox withKey(byte[] keyBytes) {
        return new SecretBox(keyBytes);
    }

    /// Loads the key from `keyFile`, creating it with restrictive permissions when missing.
    ///
    /// @param keyFile the key file location, typically `.hmcl/private/ayakaleaf.key`
    /// @throws IOException when the key file cannot be read or created
    /// @throws IllegalStateException when the existing key file is malformed
    public static SecretBox loadOrCreate(Path keyFile) throws IOException {
        return new SecretBox(loadOrCreateKey(keyFile));
    }

    private SecretBox(byte[] keyBytes) {
        if (keyBytes.length != KEY_LENGTH_BYTES) {
            throw new IllegalArgumentException("AES-256 key must be 32 bytes, got " + keyBytes.length);
        }
        this.key = new SecretKeySpec(keyBytes, "AES");
    }

    /// Encrypts the plaintext into a self-describing JSON envelope.
    ///
    /// @param plaintext the secret in clear text
    /// @return the JSON envelope `{"v":1,"iv":…,"ct":…}`; never `null`
    public String encrypt(String plaintext) {
        byte[] iv = new byte[IV_LENGTH_BYTES];
        RANDOM.nextBytes(iv);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));

            JsonObject envelope = new JsonObject();
            envelope.addProperty("v", ENVELOPE_VERSION);
            envelope.addProperty("iv", Base64.getEncoder().encodeToString(iv));
            envelope.addProperty("ct", Base64.getEncoder().encodeToString(ciphertext));
            return envelope.toString();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("机密加密失败", e);
        }
    }

    /// Decrypts a JSON envelope produced by [encrypt].
    ///
    /// @param envelope the JSON envelope string
    /// @return the clear-text secret
    /// @throws IllegalStateException when the envelope is malformed, was tampered with,
    ///         or was encrypted with a different key
    public String decrypt(String envelope) {
        try {
            JsonObject object = JsonParser.parseString(envelope).getAsJsonObject();
            if (object.get("v").getAsInt() != ENVELOPE_VERSION) {
                throw new IllegalStateException("不支持的机密格式版本: " + object.get("v").getAsInt());
            }
            byte[] iv = Base64.getDecoder().decode(object.get("iv").getAsString());
            byte[] ciphertext = Base64.getDecoder().decode(object.get("ct").getAsString());
            if (iv.length != IV_LENGTH_BYTES) {
                throw new IllegalStateException("机密文件 IV 长度非法");
            }

            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (IllegalStateException e) {
            throw e;
        } catch (GeneralSecurityException | RuntimeException e) {
            // AEADBadTagException (tamper / wrong key) and parse errors all land here.
            throw new IllegalStateException("机密解密失败：数据可能被篡改，或与当前密钥不匹配", e);
        }
    }

    /// Loads a JSON file mapping secret names to envelopes and decrypts every entry.
    ///
    /// @param file the secret file, e.g. `.hmcl/private/ayakaleaf-private.json`
    /// @return the decrypted name-to-secret mapping; empty when the file does not exist
    /// @throws IOException when the file cannot be read
    /// @throws IllegalStateException when any entry fails to decrypt
    public Map<String, String> load(Path file) throws IOException {
        Map<String, String> result = new LinkedHashMap<>();
        if (!Files.exists(file)) {
            return result;
        }
        JsonObject object = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
        for (Map.Entry<String, com.google.gson.JsonElement> entry : object.entrySet()) {
            result.put(entry.getKey(), decrypt(entry.getValue().getAsString()));
        }
        return result;
    }

    /// Encrypts every entry and writes the JSON mapping to `file`, restricting its permissions.
    ///
    /// @param file the secret file location
    /// @param secrets the clear-text name-to-secret mapping
    /// @throws IOException when the file cannot be written
    public void save(Path file, Map<String, String> secrets) throws IOException {
        JsonObject object = new JsonObject();
        for (Map.Entry<String, String> entry : secrets.entrySet()) {
            object.addProperty(entry.getKey(), encrypt(entry.getValue()));
        }
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(file, object.toString(), StandardCharsets.UTF_8);
        restrictPermissions(file);
    }

    /// Reads the key file, creating it (with restrictive permissions) when absent.
    private static byte[] loadOrCreateKey(Path keyFile) throws IOException {
        if (Files.exists(keyFile)) {
            byte[] keyBytes = Files.readAllBytes(keyFile);
            if (keyBytes.length != KEY_LENGTH_BYTES) {
                throw new IllegalStateException("密钥文件损坏（长度应为 32 字节，实际 " + keyBytes.length + "）: " + keyFile);
            }
            return keyBytes;
        }

        Path parent = keyFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        byte[] keyBytes = new byte[KEY_LENGTH_BYTES];
        RANDOM.nextBytes(keyBytes);
        Files.write(keyFile, keyBytes);
        restrictPermissions(keyFile);
        return keyBytes;
    }

    /// Tightens the file permissions best-effort: `rw-------` on POSIX, ACL lockdown on Windows.
    ///
    /// Failures are logged as warnings rather than thrown — a leaked-but-functional secret
    /// file is preferable to a broken install, and the caller-visible contract stays stable
    /// across platforms.
    private static void restrictPermissions(Path file) {
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            try {
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
                return;
            } catch (IOException e) {
                LOG.warning("Failed to apply POSIX permissions to " + file, e);
            }
        } else if (OperatingSystem.CURRENT_OS == OperatingSystem.WINDOWS) {
            // Disable inheritance and grant access only to the current user, SYSTEM
            // (*S-1-5-18) and Administrators (*S-1-5-32-544); SIDs avoid localized
            // group names on non-English Windows.
            String user = System.getenv("USERNAME");
            if (user == null || user.isBlank()) {
                LOG.warning("Cannot tighten ACL for " + file + ": USERNAME is not set");
                return;
            }
            try {
                new ProcessBuilder(List.of(
                        "icacls", file.toString(),
                        "/inheritance:r",
                        "/grant:r", user + ":F",
                        "/grant:r", "*S-1-5-18:F",
                        "/grant:r", "*S-1-5-32-544:F"))
                        .redirectErrorStream(true)
                        .start()
                        .waitFor();
            } catch (IOException | InterruptedException e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                LOG.warning("Failed to tighten ACL for " + file, e);
            }
        }
    }

    /// Returns the raw key bytes, or `null` when unavailable.
    ///
    /// @return the encoded key material; never `null`
    public byte @Nullable [] getKeyBytes() {
        return key.getEncoded();
    }
}
