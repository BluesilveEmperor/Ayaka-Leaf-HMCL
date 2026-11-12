// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.service;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/// The interface languages built into the Overleaf image and the helpers to
/// map the user's enabled-languages preference onto per-language host ports
/// and nginx subdomain keys.
///
/// The 18 languages mirror the reference project's `SupportedLanguages`
/// table (matching `services/web/locales` of the ayakaleaf-pro image). The
/// order is the settings-page display order; `en` is always first and binds
/// to the base port, every following enabled language takes the next port.
@NotNullByDefault
public final class AyakaLanguages {

    /// A built-in interface language.
    ///
    /// @param code the server-side language code (`lngCode`)
    /// @param nativeName the language's own name, shown in language pickers
    public record Language(String code, String nativeName) {
    }

    /// All interface languages built into the image, in display order.
    public static final List<Language> SUPPORTED = List.of(
            new Language("en", "English"),
            new Language("zh-CN", "简体中文"),
            new Language("cs", "Čeština"),
            new Language("da", "Dansk"),
            new Language("de", "Deutsch"),
            new Language("es", "Español"),
            new Language("fi", "Suomi"),
            new Language("fr", "Français"),
            new Language("it", "Italiano"),
            new Language("ja", "日本語"),
            new Language("ko", "한국어"),
            new Language("nl", "Nederlands"),
            new Language("no", "Norsk"),
            new Language("pl", "Polski"),
            new Language("pt", "Português"),
            new Language("ru", "Русский"),
            new Language("sv", "Svenska"),
            new Language("tr", "Türkçe"));

    /// The canonical code of the always-enabled primary language.
    public static final String ENGLISH = "en";

    private AyakaLanguages() {
    }

    /// Normalizes a language code: the legacy value `zh` maps to `zh-CN`,
    /// built-in codes match case-insensitively, unknown codes fall back to
    /// `en`.
    ///
    /// @param lang the raw language code; never `null`, may be blank
    /// @return the canonical built-in code
    public static String normalize(String lang) {
        if ("zh".equalsIgnoreCase(lang.trim())) {
            return "zh-CN";
        }
        for (Language language : SUPPORTED) {
            if (language.code().equalsIgnoreCase(lang.trim())) {
                return language.code();
            }
        }
        return ENGLISH;
    }

    /// Parses the comma-separated enabled-languages preference into an
    /// ordered code list: unknown codes and duplicates are dropped and `en`
    /// is forced to the first position, so the default `en,zh-CN` parses to
    /// exactly `[en, zh-CN]`.
    ///
    /// @param csv the raw preference value; never `null`
    /// @return the ordered list of enabled language codes, `en` first
    @Unmodifiable
    public static List<String> parseEnabled(String csv) {
        List<String> result = new ArrayList<>();
        for (String raw : csv.split(",")) {
            String code = normalize(raw.trim());
            if (code.equals(ENGLISH) || result.contains(code)) {
                continue;
            }
            result.add(code);
        }
        result.add(0, ENGLISH);
        return List.copyOf(result);
    }

    /// Returns the nginx subdomain key of a language: `en` maps to `www` and
    /// `zh-CN` to `zh` (both matching the historical configuration so
    /// unchanged settings never trigger a container rebuild); every other
    /// language uses its own code.
    public static String subdomainKeyFor(String code) {
        return switch (code) {
            case "en" -> "www";
            case "zh-CN" -> "zh";
            default -> code;
        };
    }

    /// Returns the local host port bound to a language: `en` (and any
    /// unknown or disabled language) takes the base port, every following
    /// enabled language takes the next port.
    public static int portForLanguage(int basePort, List<String> enabledLanguages, String lang) {
        int index = enabledLanguages.indexOf(normalize(lang));
        return basePort + Math.max(index, 0);
    }

    /// Returns the display name of a built-in language.
    ///
    /// @param code the canonical language code
    /// @return the language's own name, or the raw code for unknown values
    public static String nativeNameOf(String code) {
        for (Language language : SUPPORTED) {
            if (language.code().equals(code)) {
                return language.nativeName();
            }
        }
        return code;
    }

    /// Returns whether the code names a built-in language.
    public static boolean isSupported(String code) {
        for (Language language : SUPPORTED) {
            if (language.code().equals(code)) {
                return true;
            }
        }
        return false;
    }

    /// Formats the language's display label for pickers: the native name
    /// followed by the code, e.g. `简体中文 (zh-CN)`.
    public static String displayLabel(String code) {
        return nativeNameOf(code) + " (" + code.toLowerCase(Locale.ROOT) + ")";
    }

    /// Maps a Java locale onto the closest built-in server language:
    /// Chinese variants map to `zh-CN` (the only built-in Chinese), an
    /// exact `language-COUNTRY` code wins over the bare language, and
    /// unmatched locales fall back to English.
    ///
    /// @param locale the locale to map, e.g. the launcher's UI locale
    /// @return the canonical built-in code closest to the locale
    public static String fromJavaLocale(Locale locale) {
        String language = locale.getLanguage().toLowerCase(Locale.ROOT);
        if ("zh".equals(language)) {
            return "zh-CN";
        }
        String withCountry = language + "-" + locale.getCountry().toUpperCase(Locale.ROOT);
        if (isSupported(withCountry)) {
            return withCountry;
        }
        if (isSupported(language)) {
            return language;
        }
        return ENGLISH;
    }
}
