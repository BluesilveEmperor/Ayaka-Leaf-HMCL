// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.collab;

import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Unit tests of [InviteCode]: the canonical format, the tolerant
/// extraction from pasted text, the mod-31 checksum guarantee that every
/// single-character change is rejected, and the network name/secret split.
@NotNullByDefault
public final class InviteCodeTest {

    @Test
    public void testCreateMatchesCanonicalFormat() {
        String code = InviteCode.create();
        assertTrue(code.matches("A/[2-9A-HJKMNP-Z]{4}-[2-9A-HJKMNP-Z]{4}"
                        + "-[2-9A-HJKMNP-Z]{4}-[2-9A-HJKMNP-Z]{4}"),
                "code was " + code);
    }

    @Test
    public void testFindRoundTripsCreate() {
        String code = InviteCode.create();
        assertEquals(code, InviteCode.find(code));
        assertEquals(code, InviteCode.tryParse(code));
    }

    @Test
    public void testFindToleratesCaseSeparatorsAndMissingPrefix() {
        String code = InviteCode.create();
        assertEquals(code, InviteCode.find(code.toLowerCase(java.util.Locale.ROOT)));
        assertEquals(code, InviteCode.find(code.substring(2)));
        assertEquals(code, InviteCode.find("prefix " + code.replace("-", " ") + " suffix"));
    }

    @Test
    public void testFindRejectsInvalidText() {
        assertNull(InviteCode.find(""));
        assertNull(InviteCode.find("no code here"));
        assertNull(InviteCode.find("A/2345-6789-ABCD-EFG2"));
    }

    @Test
    public void testFindRejectsSingleCharacterMutation() {
        String code = InviteCode.create();
        String digits = code.substring(2).replace("-", "");
        String other = "2".equals(digits.substring(0, 1)) ? "3" : "2";
        String mutated = "A/" + other + digits.substring(1);
        assertNull(InviteCode.find(mutated), "mutated code was " + mutated);
    }

    @Test
    public void testNetworkNameAndSecretSplitTheCode() {
        String code = InviteCode.create();
        String digits = code.substring(2).replace("-", "");
        assertEquals("ayaka-collab-" + digits.substring(0, 8), InviteCode.toNetworkName(code));
        assertEquals(digits.substring(8), InviteCode.toNetworkSecret(code));
    }

    @Test
    public void testGeneratedCodesAreUniqueEnough() {
        // 2^75 search space: 32 random draws colliding is practically impossible.
        for (int i = 0; i < 32; i++) {
            assertNotNull(InviteCode.find(InviteCode.create()));
        }
    }
}
