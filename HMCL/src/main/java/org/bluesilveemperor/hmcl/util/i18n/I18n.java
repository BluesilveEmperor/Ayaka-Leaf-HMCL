// SPDX-FileCopyrightText: Copyright (C) 2020 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.util.i18n;

import org.bluesilveemperor.hmcl.task.DownloadException;
import org.bluesilveemperor.hmcl.util.StringUtils;
import org.bluesilveemperor.hmcl.util.i18n.translator.Translator;
import org.bluesilveemperor.hmcl.util.io.ResponseCodeException;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.PropertyKey;

import javax.net.ssl.SSLHandshakeException;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.file.AccessDeniedException;
import java.time.temporal.TemporalAccessor;
import java.util.*;
import java.util.concurrent.CancellationException;

/// Entry point for localization: locale management, message lookup, and error translation.
public final class I18n {

    private I18n() {
    }

    private static volatile SupportedLocale locale = SupportedLocale.DEFAULT;

    /// Sets the active supported locale.
    public static void setLocale(SupportedLocale locale) {
        I18n.locale = locale;
    }

    /// Returns the active supported locale.
    public static SupportedLocale getLocale() {
        return locale;
    }

    /// Returns whether the active locale is rendered upside down (Qaabs script).
    public static boolean isUpsideDown() {
        return LocaleUtils.getScript(locale.getDisplayLocale()).equals("Qabs");
    }

    /// Returns whether the active locale is a Chinese variant.
    public static boolean isUseChinese() {
        return LocaleUtils.isChinese(locale.getDisplayLocale());
    }

    /// Returns the resource bundle of the active locale.
    public static ResourceBundle getResourceBundle() {
        return locale.getResourceBundle();
    }

    /// Returns the translator of the active locale.
    public static Translator getTranslator() {
        return locale.getTranslator();
    }

    /// Looks up a localized message with format arguments.
    public static String i18n(@PropertyKey(resourceBundle = "assets.lang.I18N") String key, Object... formatArgs) {
        return locale.i18n(key, formatArgs);
    }

    /// Looks up a localized message without arguments.
    public static String i18n(@PropertyKey(resourceBundle = "assets.lang.I18N") String key) {
        return locale.i18n(key);
    }

    /// Formats a date-time using the active locale's formatter.
    public static String formatDateTime(TemporalAccessor time) {
        return getTranslator().formatDateTime(time);
    }

    /// Formats a byte-per-second speed using the active locale's formatter.
    public static String formatSpeed(long bytes) {
        return getTranslator().formatSpeed(bytes);
    }

    /// Find the builtin localized resource with given name and suffix.
    ///
    /// For example, if the current locale is `zh-CN`, when calling `getBuiltinResource("assets.lang.foo", "json")`,
    /// this method will look for the following built-in resources in order:
    ///
    ///  - `assets/lang/foo_zh_Hans_CN.json`
    ///  - `assets/lang/foo_zh_Hans.json`
    ///  - `assets/lang/foo_zh_CN.json`
    ///  - `assets/lang/foo_zh.json`
    ///  - `assets/lang/foo.json`
    ///
    /// This method will return the first found resource;
    /// if none of the above resources exist, it returns `null`.
    public static @Nullable URL getBuiltinResource(String name, String suffix) {
        var control = DefaultResourceBundleControl.INSTANCE;
        var classLoader = I18n.class.getClassLoader();
        for (Locale locale : locale.getCandidateLocales()) {
            String resourceName = control.toResourceName(control.toBundleName(name, locale), suffix);
            URL input = classLoader.getResource(resourceName);
            if (input != null)
                return input;
        }
        return null;
    }

    /// @see [#getBuiltinResource(String, String) ]
    public static @Nullable InputStream getBuiltinResourceAsStream(String name, String suffix) {
        URL resource = getBuiltinResource(name, suffix);
        try {
            return resource != null ? resource.openStream() : null;
        } catch (IOException e) {
            return null;
        }
    }

    /// Translates a download or cancellation failure into a localized message,
    /// falling back to the full stack trace for unknown exceptions.
    public static String localizeErrorMessage(Throwable exception) {
        if (exception instanceof DownloadException de) {
            String url = de.getUrl();
            if (exception.getCause() instanceof SocketTimeoutException) {
                return i18n("install.failed.downloading.timeout", url);
            } else if (exception.getCause() instanceof ResponseCodeException responseCodeException) {
                if (hasKey("download.code." + responseCodeException.getResponseCode())) {
                    return i18n("download.code." + responseCodeException.getResponseCode(), url);
                } else {
                    return i18n("install.failed.downloading.detail", url) + "\n" + StringUtils.getStackTrace(exception.getCause());
                }
            } else if (exception.getCause() instanceof FileNotFoundException) {
                return i18n("download.code.404", url);
            } else if (exception.getCause() instanceof AccessDeniedException) {
                return i18n("install.failed.downloading.detail", url) + "\n" + i18n("exception.access_denied", ((AccessDeniedException) exception.getCause()).getFile());
            } else if (exception.getCause() instanceof SSLHandshakeException && !(exception.getCause().getMessage() != null && exception.getCause().getMessage().contains("Remote host terminated"))) {
                if (exception.getCause().getMessage() != null && (exception.getCause().getMessage().contains("No name matching") || exception.getCause().getMessage().contains("No subject alternative DNS name matching"))) {
                    return i18n("install.failed.downloading.detail", url) + "\n" + i18n("exception.dns.pollution");
                }
                return i18n("install.failed.downloading.detail", url) + "\n" + i18n("exception.ssl_handshake");
            } else {
                return i18n("install.failed.downloading.detail", url) + "\n" + StringUtils.getStackTrace(exception.getCause());
            }
        } else if (exception instanceof CancellationException) {
            return i18n("message.cancelled");
        }
        return StringUtils.getStackTrace(exception);
    }

    /// Returns whether the active resource bundle contains the given key.
    public static boolean hasKey(String key) {
        return getResourceBundle().containsKey(key);
    }
}
