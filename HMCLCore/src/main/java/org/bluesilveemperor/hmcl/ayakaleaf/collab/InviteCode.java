// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.collab;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.security.SecureRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The remote-collaboration invite code: `A/XXXX-XXXX-XXXX-XXXX`, 16 base31
/// digits plus a position-weighted mod-31 check digit (plan decision D13).
///
/// The alphabet omits `0`, `1`, `I`, `O` and `L` to prevent misreadings; the
/// first 8 digits derive the virtual network name and the last 8 form the
/// network secret, so the code alone carries every credential needed to
/// join the collaboration network — treat it like a password and never
/// share it publicly. Any single-character change breaks the checksum and
/// is always detected by [#find].
@NotNullByDefault
public final class InviteCode {

    /// The canonical invite-code prefix.
    public static final String PREFIX = "A/";

    /// The base31 alphabet without the easily-confused characters.
    private static final String ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";

    /// The number of payload digits (15 random + 1 check digit).
    private static final int DIGIT_COUNT = 16;

    /// The extraction pattern: an optional prefix, four groups of four
    /// alphabet characters with optional separators between them.
    private static final Pattern CODE_PATTERN = Pattern.compile(
            "(?:A/)?([2-9A-HJKMNP-Z]{4})[-\\s]*([2-9A-HJKMNP-Z]{4})[-\\s]*([2-9A-HJKMNP-Z]{4})[-\\s]*([2-9A-HJKMNP-Z]{4})",
            Pattern.CASE_INSENSITIVE);

    /// Source of randomness for new codes.
    private static final SecureRandom RANDOM = new SecureRandom();

    private InviteCode() {
    }

    /// Generates a new invite code: 15 random base31 digits plus the check
    /// digit computed from their position-weighted sum.
    ///
    /// @return the canonical code, e.g. `A/2AB3-CD4E-F5GH-JK6M`
    public static String create() {
        char[] digits = new char[DIGIT_COUNT];
        for (int i = 0; i < DIGIT_COUNT - 1; i++) {
            digits[i] = ALPHABET.charAt(RANDOM.nextInt(31));
        }
        digits[DIGIT_COUNT - 1] = ALPHABET.charAt(computeCheckDigit(new String(digits, 0, DIGIT_COUNT - 1)));
        return PREFIX + format(new String(digits));
    }

    /// Extracts an invite code from arbitrary pasted text: matching is
    /// case-insensitive and tolerates a missing `A/` prefix and missing
    /// separators. A match whose checksum is invalid is rejected.
    ///
    /// @param text the pasted text; may be any string, never `null`
    /// @return the canonical code, or `null` when no valid code is contained
    public static @Nullable String find(String text) {
        if (text.isEmpty()) {
            return null;
        }
        Matcher matcher = CODE_PATTERN.matcher(text);
        if (!matcher.find()) {
            return null;
        }
        String digits = (matcher.group(1) + matcher.group(2) + matcher.group(3) + matcher.group(4))
                .toUpperCase(java.util.Locale.ROOT);
        if (!isChecksumValid(digits)) {
            return null;
        }
        return PREFIX + format(digits);
    }

    /// Strictly parses an invite code from the given text.
    ///
    /// @param text the pasted text; never `null`
    /// @return the canonical code, or `null` when the text holds no valid code
    public static @Nullable String tryParse(String text) {
        return find(text);
    }

    /// Returns the virtual network name of a code: the fixed
    /// `ayaka-collab-` prefix plus the code's first 8 digits, which every
    /// member of the network must share.
    public static String toNetworkName(String code) {
        String digits = rawDigits(code);
        return "ayaka-collab-" + digits.substring(0, 8);
    }

    /// Returns the virtual network secret of a code: its last 8 digits.
    public static String toNetworkSecret(String code) {
        return rawDigits(code).substring(8);
    }

    /// Validates a 16-digit string: every digit is in the alphabet and the
    /// position-weighted sum (digit index × (i + 1)) is divisible by 31, so
    /// any single-character change is detected.
    private static boolean isChecksumValid(String digits) {
        if (digits.length() != DIGIT_COUNT) {
            return false;
        }
        int sum = 0;
        for (int i = 0; i < DIGIT_COUNT; i++) {
            int index = ALPHABET.indexOf(digits.charAt(i));
            if (index < 0) {
                return false;
            }
            sum += index * (i + 1);
        }
        return sum % 31 == 0;
    }

    /// Computes the check digit's alphabet index for the first 15 digits:
    /// the last digit's weight is 16 and its modular inverse mod 31 is 2
    /// (16×2 = 32 ≡ 1), so the weighted sum of all 16 digits is divisible
    /// by 31 exactly when the check digit holds this value.
    private static int computeCheckDigit(String firstDigits) {
        int sum = 0;
        for (int i = 0; i < firstDigits.length(); i++) {
            sum += ALPHABET.indexOf(firstDigits.charAt(i)) * (i + 1);
        }
        return (31 - sum % 31) * 2 % 31;
    }

    /// Extracts the 16-digit payload of a code: strips the `A/` prefix,
    /// upper-cases and drops every non-alphanumeric character, then
    /// validates the digit count and checksum.
    ///
    /// @throws IllegalArgumentException when the code is malformed
    private static String rawDigits(String code) {
        String text = code.trim();
        if (text.length() >= PREFIX.length()
                && text.regionMatches(true, 0, PREFIX, 0, PREFIX.length())) {
            text = text.substring(PREFIX.length());
        }
        char[] digits = new char[DIGIT_COUNT];
        int count = 0;
        for (char c : text.toUpperCase(java.util.Locale.ROOT).toCharArray()) {
            if ((c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z')) {
                if (count >= DIGIT_COUNT) {
                    throw new IllegalArgumentException("Malformed invite code: " + code);
                }
                digits[count++] = c;
            }
        }
        if (count != DIGIT_COUNT) {
            throw new IllegalArgumentException("Malformed invite code: " + code);
        }
        String result = new String(digits);
        if (!isChecksumValid(result)) {
            throw new IllegalArgumentException("Invite code checksum failed: " + code);
        }
        return result;
    }

    /// Formats 16 digits as `XXXX-XXXX-XXXX-XXXX` (without the prefix).
    private static String format(String digits) {
        return digits.substring(0, 4) + "-" + digits.substring(4, 8)
                + "-" + digits.substring(8, 12) + "-" + digits.substring(12, 16);
    }
}
