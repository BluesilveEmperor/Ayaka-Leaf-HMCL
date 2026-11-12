// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.localuser;

import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Unit tests of [PasswordHasher]: the PBKDF2-HMAC-SHA256 parameter floor
/// (600,000 iterations, 16-byte salt, 32-byte key) and the constant-time
/// verification against stored parameters.
@NotNullByDefault
public final class PasswordHasherTest {

    @Test
    public void testHashMeetsTheOwaspParameterFloor() {
        PasswordHasher.Hash hash = PasswordHasher.hash("correct horse battery staple");
        assertEquals(PasswordHasher.DEFAULT_ITERATIONS, hash.iterations());
        assertEquals(PasswordHasher.DEFAULT_KEY_SIZE, hash.keySize());
        assertEquals(PasswordHasher.SALT_SIZE, Base64.getDecoder().decode(hash.salt()).length);
        assertEquals(PasswordHasher.DEFAULT_KEY_SIZE, Base64.getDecoder().decode(hash.hash()).length);
    }

    @Test
    public void testHashesAreSaltedPerCall() {
        PasswordHasher.Hash first = PasswordHasher.hash("same password");
        PasswordHasher.Hash second = PasswordHasher.hash("same password");
        assertNotEquals(first.hash(), second.hash());
        assertNotEquals(first.salt(), second.salt());
    }

    @Test
    public void testVerifyAcceptsCorrectAndRejectsWrongPassword() {
        PasswordHasher.Hash hash = PasswordHasher.hash("s3cret-password");
        assertTrue(PasswordHasher.verify("s3cret-password",
                hash.hash(), hash.salt(), hash.iterations(), hash.keySize()));
        assertFalse(PasswordHasher.verify("wrong-password",
                hash.hash(), hash.salt(), hash.iterations(), hash.keySize()));
    }

    @Test
    public void testVerifyRejectsMalformedStoredValues() {
        assertFalse(PasswordHasher.verify("password", "", "salt", 0, 0));
        assertFalse(PasswordHasher.verify("password", "hash", "", 0, 0));
        assertFalse(PasswordHasher.verify("password", "!!!not-base64!!!", "salt", 0, 0));
    }
}
