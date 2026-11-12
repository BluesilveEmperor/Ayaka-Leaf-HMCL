// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.crypto;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Unit tests of [SecretBox]: the AES-256-GCM round trip, the
/// self-describing JSON envelope, tamper and wrong-key rejection, and the
/// key-file creation of `loadOrCreate`.
@NotNullByDefault
public final class SecretBoxTest {

    /// Generates a fresh 32-byte key.
    private static byte[] randomKey() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return key;
    }

    @Test
    public void testEncryptDecryptRoundTrip() {
        SecretBox box = SecretBox.withKey(randomKey());
        String secret = "_overleaf-mongo-password-123!";
        assertEquals(secret, box.decrypt(box.encrypt(secret)));
    }

    @Test
    public void testEnvelopeIsSelfDescribingJson() {
        SecretBox box = SecretBox.withKey(randomKey());
        JsonObject envelope = JsonParser.parseString(box.encrypt("secret")).getAsJsonObject();
        assertEquals(1, envelope.get("v").getAsInt());
        byte[] iv = Base64.getDecoder().decode(envelope.get("iv").getAsString());
        assertEquals(12, iv.length);
        assertTrue(envelope.get("ct").getAsString().length() > 0);
    }

    @Test
    public void testNonceIsFreshPerEncryption() {
        SecretBox box = SecretBox.withKey(randomKey());
        assertNotEquals(box.encrypt("same plaintext"), box.encrypt("same plaintext"));
    }

    @Test
    public void testTamperedEnvelopeIsRejected() {
        SecretBox box = SecretBox.withKey(randomKey());
        JsonObject envelope = JsonParser.parseString(box.encrypt("secret")).getAsJsonObject();
        byte[] ciphertext = Base64.getDecoder().decode(envelope.get("ct").getAsString());
        ciphertext[0] ^= 0x01;
        envelope.addProperty("ct", Base64.getEncoder().encodeToString(ciphertext));
        assertThrows(IllegalStateException.class, () -> box.decrypt(envelope.toString()));
    }

    @Test
    public void testWrongKeyIsRejected() {
        SecretBox first = SecretBox.withKey(randomKey());
        SecretBox second = SecretBox.withKey(randomKey());
        assertThrows(IllegalStateException.class, () -> second.decrypt(first.encrypt("secret")));
    }

    @Test
    public void testInvalidKeyLengthIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> SecretBox.withKey(new byte[31]));
        assertThrows(IllegalArgumentException.class, () -> SecretBox.withKey(new byte[33]));
    }

    @Test
    public void testLoadOrCreateCreatesAndReloadsTheKeyFile(@TempDir Path directory) throws Exception {
        Path keyFile = directory.resolve("nested").resolve("ayakaleaf.key");
        SecretBox created = SecretBox.loadOrCreate(keyFile);
        assertTrue(Files.isRegularFile(keyFile));
        assertEquals(32, Files.readAllBytes(keyFile).length);

        SecretBox reloaded = assertDoesNotThrow(() -> SecretBox.loadOrCreate(keyFile));
        assertEquals("secret", reloaded.decrypt(created.encrypt("secret")));
    }
}
