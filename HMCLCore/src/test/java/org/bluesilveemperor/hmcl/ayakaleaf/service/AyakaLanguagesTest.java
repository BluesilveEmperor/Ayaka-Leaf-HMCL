// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.service;

import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Unit tests of [AyakaLanguages]: code normalization, the enabled-languages
/// parsing with `en` forced first, the nginx subdomain keys, the sequential
/// per-language port allocation and the Java-locale mapping.
@NotNullByDefault
public final class AyakaLanguagesTest {

    @Test
    public void testNormalizeMapsLegacyAndCaseInsensitive() {
        assertEquals("zh-CN", AyakaLanguages.normalize("zh"));
        assertEquals("zh-CN", AyakaLanguages.normalize("ZH"));
        assertEquals("zh-CN", AyakaLanguages.normalize(" zh-cn "));
        assertEquals("de", AyakaLanguages.normalize("DE"));
        assertEquals("en", AyakaLanguages.normalize("xx"));
        assertEquals("en", AyakaLanguages.normalize(""));
    }

    @Test
    public void testParseEnabledForcesEnglishFirstAndDeduplicates() {
        assertEquals(List.of("en", "zh-CN"), AyakaLanguages.parseEnabled("en,zh-CN"));
        assertEquals(List.of("en", "zh-CN"), AyakaLanguages.parseEnabled("zh-CN,en"));
        assertEquals(List.of("en", "zh-CN", "de"),
                AyakaLanguages.parseEnabled("zh,zh-CN,de,unknown"));
        assertEquals(List.of("en"), AyakaLanguages.parseEnabled(""));
    }

    @Test
    public void testSubdomainKeysMatchHistoricalMapping() {
        assertEquals("www", AyakaLanguages.subdomainKeyFor("en"));
        assertEquals("zh", AyakaLanguages.subdomainKeyFor("zh-CN"));
        assertEquals("de", AyakaLanguages.subdomainKeyFor("de"));
    }

    @Test
    public void testPortsAreAllocatedSequentiallyAfterEnglish() {
        List<String> enabled = List.of("en", "zh-CN", "de");
        assertEquals(8080, AyakaLanguages.portForLanguage(8080, enabled, "en"));
        assertEquals(8081, AyakaLanguages.portForLanguage(8080, enabled, "zh-CN"));
        assertEquals(8082, AyakaLanguages.portForLanguage(8080, enabled, "de"));
        // Unknown or disabled languages fall back to the base port.
        assertEquals(8080, AyakaLanguages.portForLanguage(8080, enabled, "fr"));
    }

    @Test
    public void testNativeNameAndSupport() {
        assertEquals("简体中文", AyakaLanguages.nativeNameOf("zh-CN"));
        assertEquals("English", AyakaLanguages.nativeNameOf("en"));
        assertEquals("xx", AyakaLanguages.nativeNameOf("xx"));
        assertTrue(AyakaLanguages.isSupported("de"));
        assertFalse(AyakaLanguages.isSupported("xx"));
        assertEquals("简体中文 (zh-cn)", AyakaLanguages.displayLabel("zh-CN"));
    }

    @Test
    public void testFromJavaLocaleFallsBackGracefully() {
        assertEquals("zh-CN", AyakaLanguages.fromJavaLocale(Locale.SIMPLIFIED_CHINESE));
        assertEquals("zh-CN", AyakaLanguages.fromJavaLocale(Locale.TRADITIONAL_CHINESE));
        assertEquals("de", AyakaLanguages.fromJavaLocale(Locale.GERMANY));
        assertEquals("ja", AyakaLanguages.fromJavaLocale(Locale.JAPAN));
        assertEquals("en", AyakaLanguages.fromJavaLocale(new Locale("xx", "YY")));
    }
}
