// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.service;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/// The feature environment variables injected into the Overleaf container
/// at start time (plan decision D12).
///
/// Every feature follows the gating rule "switch on <b>and</b> required
/// credentials non-blank"; a feature with missing credentials never injects
/// half of its variables. The registration policy, the Pro feature toggles
/// and the advanced `KEY=VALUE` lines all end up here. The stable
/// [fingerprint] over this collection drives the ContainerProfile drift
/// detection: changing any feature toggles the fingerprint, which rebuilds
/// the container with its data volumes untouched.
@NotNullByDefault
public final class FeatureEnvironment {

    /// A single environment variable assignment.
    ///
    /// @param key the variable name, never blank
    /// @param value the variable value; never `null`, may be empty
    public record EnvVar(String key, String value) {
    }

    /// The ordered variable list; duplicate keys (possible through the
    /// advanced environment block) are preserved in insertion order.
    private final List<EnvVar> vars;

    private FeatureEnvironment(List<EnvVar> vars) {
        this.vars = vars;
    }

    /// Builds the feature environment for the given configuration: the
    /// registration policy first, then every enabled Pro feature, then the
    /// advanced environment block verbatim.
    ///
    /// @param cfg the live configuration seam
    /// @return the environment collection in injection order
    public static FeatureEnvironment build(AyakaleafConfig cfg) {
        List<EnvVar> env = new ArrayList<>();
        env.addAll(buildRegistrationEnvironment(cfg));
        env.addAll(buildFeatureEnvironment(cfg));
        return new FeatureEnvironment(env);
    }

    /// Returns the registration policy variables:
    /// `OPEN` allows public registration, `DOMAIN_LIST` injects the domain
    /// whitelist (newlines and spaces stripped) when non-blank, and `CLOSED`
    /// injects nothing (the server default keeps registration closed).
    private static List<EnvVar> buildRegistrationEnvironment(AyakaleafConfig cfg) {
        List<EnvVar> env = new ArrayList<>();
        String mode = cfg.getRegistrationMode();
        if (AyakaleafConfig.REGISTRATION_OPEN.equals(mode)) {
            env.add(new EnvVar("OVERLEAF_ALLOW_PUBLIC_REGISTRATION", "true"));
        } else if (AyakaleafConfig.REGISTRATION_DOMAIN_LIST.equals(mode)) {
            String domains = cfg.getRegistrationDomains();
            if (!domains.isBlank()) {
                env.add(new EnvVar("OVERLEAF_ALLOW_PUBLIC_REGISTRATION",
                        domains.replace("\n", "").replace(" ", "")));
            }
        }
        return env;
    }

    /// Builds the Pro feature variables with per-feature credential gating.
    private static List<EnvVar> buildFeatureEnvironment(AyakaleafConfig cfg) {
        List<EnvVar> env = new ArrayList<>();

        // Git-Bridge / MCP server.
        if (cfg.isGitBridgeEnabled()) {
            env.add(new EnvVar("GIT_BRIDGE_ENABLED", "true"));
            env.add(new EnvVar("GIT_BRIDGE_HOST", ContainerConstants.GIT_BRIDGE_CONTAINER));
            env.add(new EnvVar("GIT_BRIDGE_PORT", "8000"));
        }

        // AI chat / error assistant.
        if (cfg.isAiEnabled() && !cfg.getAiBaseUrl().isBlank()
                && !cfg.getAiApiKey().isBlank() && !cfg.getAiModel().isBlank()) {
            env.add(new EnvVar("AI_ENABLED", "true"));
            env.add(new EnvVar("AI_BASE_URL", cfg.getAiBaseUrl().trim()));
            env.add(new EnvVar("AI_API_KEY", cfg.getAiApiKey().trim()));
            env.add(new EnvVar("AI_MODEL", cfg.getAiModel().trim()));
            if (!cfg.getAiImageModel().isBlank()) {
                env.add(new EnvVar("AI_IMAGE_MODEL", cfg.getAiImageModel().trim()));
            }
            if (!cfg.getAiPdfModel().isBlank()) {
                env.add(new EnvVar("AI_PDF_MODEL", cfg.getAiPdfModel().trim()));
            }
            if (cfg.getAiTokenQuota() > 0) {
                env.add(new EnvVar("AI_TOKEN_QUOTA", String.valueOf(cfg.getAiTokenQuota())));
                env.add(new EnvVar("AI_TOKEN_QUOTA_PERIOD", "month"));
            }
        }

        // Template gallery.
        if (cfg.isTemplateGalleryEnabled()) {
            env.add(new EnvVar("OVERLEAF_TEMPLATE_GALLERY", "true"));
            if (!cfg.getTemplatesUserId().isBlank()) {
                env.add(new EnvVar("OVERLEAF_TEMPLATES_USER_ID", cfg.getTemplatesUserId().trim()));
            }
            if (!cfg.getTemplateCategories().isBlank()) {
                env.add(new EnvVar("OVERLEAF_TEMPLATE_CATEGORIES", cfg.getTemplateCategories().trim()));
            }
        }

        // Code sync (each provider additionally requires Git-Bridge).
        if (cfg.isGithubSyncEnabled() && cfg.isGitBridgeEnabled()
                && !cfg.getGithubClientId().isBlank() && !cfg.getGithubClientSecret().isBlank()) {
            env.add(new EnvVar("GITHUB_SYNC_ENABLED", "true"));
            env.add(new EnvVar("GITHUB_SYNC_URL", cfg.getGithubSyncUrl().trim()));
            env.add(new EnvVar("GITHUB_SYNC_CLIENT_ID", cfg.getGithubClientId().trim()));
            env.add(new EnvVar("GITHUB_SYNC_CLIENT_SECRET", cfg.getGithubClientSecret().trim()));
            env.add(new EnvVar("GITHUB_TOKEN_CIPHER_PASSWORD", cfg.getGithubTokenCipherPassword()));
        }
        if (cfg.isGitlabSyncEnabled() && cfg.isGitBridgeEnabled()
                && !cfg.getGitlabClientId().isBlank() && !cfg.getGitlabClientSecret().isBlank()) {
            env.add(new EnvVar("GITLAB_SYNC_ENABLED", "true"));
            env.add(new EnvVar("GITLAB_SYNC_URL", cfg.getGitlabSyncUrl().trim()));
            env.add(new EnvVar("GITLAB_SYNC_CLIENT_ID", cfg.getGitlabClientId().trim()));
            env.add(new EnvVar("GITLAB_SYNC_CLIENT_SECRET", cfg.getGitlabClientSecret().trim()));
            env.add(new EnvVar("GITLAB_TOKEN_CIPHER_PASSWORD", cfg.getGitlabTokenCipherPassword()));
        }
        if (cfg.isGiteaSyncEnabled() && cfg.isGitBridgeEnabled()
                && !cfg.getGiteaClientId().isBlank() && !cfg.getGiteaClientSecret().isBlank()) {
            env.add(new EnvVar("GITEA_SYNC_ENABLED", "true"));
            env.add(new EnvVar("GITEA_SYNC_URL", cfg.getGiteaSyncUrl().trim()));
            env.add(new EnvVar("GITEA_SYNC_CLIENT_ID", cfg.getGiteaClientId().trim()));
            env.add(new EnvVar("GITEA_SYNC_CLIENT_SECRET", cfg.getGiteaClientSecret().trim()));
            env.add(new EnvVar("GITEA_TOKEN_CIPHER_PASSWORD", cfg.getGiteaTokenCipherPassword()));
        }

        // Zotero / Mendeley linked file types.
        List<String> linkedTypes = new ArrayList<>();
        if (cfg.isZoteroEnabled() && !cfg.getZoteroClientId().isBlank() && !cfg.getZoteroClientSecret().isBlank()) {
            linkedTypes.add("zotero");
            env.add(new EnvVar("ZOTERO_CLIENT_ID", cfg.getZoteroClientId().trim()));
            env.add(new EnvVar("ZOTERO_CLIENT_SECRET", cfg.getZoteroClientSecret().trim()));
        }
        if (cfg.isMendeleyEnabled() && !cfg.getMendeleyClientId().isBlank() && !cfg.getMendeleyClientSecret().isBlank()) {
            linkedTypes.add("mendeley");
            env.add(new EnvVar("MENDELEY_CLIENT_ID", cfg.getMendeleyClientId().trim()));
            env.add(new EnvVar("MENDELEY_CLIENT_SECRET", cfg.getMendeleyClientSecret().trim()));
        }
        if (!linkedTypes.isEmpty()) {
            env.add(new EnvVar("ENABLED_LINKED_FILE_TYPES",
                    "project_file,project_output_file," + String.join(",", linkedTypes)));
        }

        // reCAPTCHA.
        if (cfg.isRecaptchaEnabled() && !cfg.getRecaptchaSiteKey().isBlank() && !cfg.getRecaptchaSecretKey().isBlank()) {
            env.add(new EnvVar("RECAPTCHA_SITE_KEY", cfg.getRecaptchaSiteKey().trim()));
            env.add(new EnvVar("RECAPTCHA_SECRET_KEY", cfg.getRecaptchaSecretKey().trim()));
        }

        // Leaked-password check.
        if (cfg.isHibpEnabled()) {
            env.add(new EnvVar("HAVE_I_BEEN_PWNED_ENABLED", "true"));
        }

        // Branding.
        if (!cfg.getAppName().isBlank()) {
            env.add(new EnvVar("OVERLEAF_APP_NAME", cfg.getAppName().trim()));
        }
        if (!cfg.getNavTitle().isBlank()) {
            env.add(new EnvVar("OVERLEAF_NAV_TITLE", cfg.getNavTitle().trim()));
        }
        if (!cfg.getHeaderImageUrl().isBlank()) {
            env.add(new EnvVar("OVERLEAF_HEADER_IMAGE_URL", cfg.getHeaderImageUrl().trim()));
        }
        if (!cfg.getHeaderImageUrlLight().isBlank()) {
            env.add(new EnvVar("OVERLEAF_HEADER_IMAGE_URL_LIGHT", cfg.getHeaderImageUrlLight().trim()));
        }
        if (!cfg.getHeaderImageUrlDark().isBlank()) {
            env.add(new EnvVar("OVERLEAF_HEADER_IMAGE_URL_DARK", cfg.getHeaderImageUrlDark().trim()));
        }

        // Advanced environment variables (one KEY=VALUE per line, verbatim).
        for (String raw : cfg.getAdvancedEnv().split("\n")) {
            String line = raw.trim();
            int eq = line.indexOf('=');
            if (line.isEmpty() || line.startsWith("#") || eq <= 0) {
                continue;
            }
            String key = line.substring(0, eq).trim();
            if (key.isEmpty()) {
                continue;
            }
            env.add(new EnvVar(key, line.substring(eq + 1).trim()));
        }
        return env;
    }

    /// Returns the variables in injection order.
    @SuppressWarnings("Unmodifiable")
    @Unmodifiable
    public List<EnvVar> vars() {
        return vars;
    }

    /// Returns the stable fingerprint of this environment: the variables
    /// sorted by key, joined as `key=value` lines, hashed with SHA-256 and
    /// shortened to its first 16 lowercase hex characters.
    public String fingerprint() {
        return computeFingerprint(vars);
    }

    /// Computes the stable fingerprint of a variable collection.
    ///
    /// @param vars the variables to fingerprint
    /// @return the first 16 lowercase hex characters of the SHA-256 digest
    public static String computeFingerprint(List<EnvVar> vars) {
        List<EnvVar> sorted = new ArrayList<>(vars);
        sorted.sort(Comparator.comparing(EnvVar::key));
        StringBuilder joined = new StringBuilder();
        for (EnvVar var : sorted) {
            if (joined.length() > 0) {
                joined.append('\n');
            }
            joined.append(var.key()).append('=').append(var.value());
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(joined.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 is mandated by the JVM specification; unreachable.
            throw new IllegalStateException("SHA-256 digest is not available", e);
        }
    }
}
