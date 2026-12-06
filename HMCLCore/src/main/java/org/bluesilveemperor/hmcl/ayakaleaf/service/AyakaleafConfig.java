// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.service;

import org.jetbrains.annotations.NotNullByDefault;

/// The configuration seam between [AyakaleafService] (HMCLCore) and the
/// launcher settings store (HMCL `setting.AyakaleafSettings`).
///
/// The service lives in HMCLCore and must not depend on the HMCL UI module,
/// so it reads its deployment-and-runtime configuration through this
/// interface. The JavaFX-property-backed settings class implements it with
/// plain value accessors, keeping the service free of property types while
/// still observing live values (a property change is visible on the next
/// service call, exactly like the reference implementation's global config).
///
/// Methods are added incrementally as user stories need them; the single
/// production implementor is `org.bluesilveemperor.hmcl.setting.AyakaleafSettings`.
@NotNullByDefault
public interface AyakaleafConfig {

    /// The registration mode allowing anyone to register.
    String REGISTRATION_OPEN = "OPEN";

    /// The registration mode restricting registration to specific email domains.
    String REGISTRATION_DOMAIN_LIST = "DOMAIN_LIST";

    /// The registration mode disabling public registration.
    String REGISTRATION_CLOSED = "CLOSED";

    /// Returns the base HTTP port of the Overleaf web UI.
    int getPort();

    /// Returns whether the service stack has completed its first deployment.
    boolean isDeployed();

    /// Records whether the service stack has completed its first deployment.
    ///
    /// @param deployed the new deployed flag; persisted by the settings store
    void setDeployed(boolean deployed);

    /// Returns the Overleaf image reference override, or an empty string to
    /// select the default pinned image.
    String getOverleafImage();

    /// Returns whether the Git-Bridge sidecar is part of the service stack.
    boolean isGitBridgeEnabled();

    /// Returns the comma-separated list of enabled UI languages.
    String getEnabledLanguages();

    /// Returns whether the service accepts connections from the local network.
    boolean isAllowLanAccess();

    /// Returns whether the remote-collaboration network hides this machine's
    /// real IP behind the public relay nodes.
    boolean isCollabHideIp();

    /// Returns the user's extra EasyTier peer nodes for the collaboration
    /// network, separated by commas, semicolons or whitespace.
    String getCollabCustomNodes();

    /// Returns the container profile fingerprint persisted for drift detection.
    String getContainerProfile();

    /// Records the container profile fingerprint for drift detection.
    ///
    /// @param profile the fingerprint string; persisted by the settings store
    void setContainerProfile(String profile);

    /// Returns the invite token secret, generating and persisting a random
    /// one when absent, so issued invite links survive container rebuilds.
    String getInviteTokenSecret();

    /// Returns whether the AI assistant feature is enabled.
    boolean isAiEnabled();

    /// Returns the AI provider base URL, or an empty string when unset.
    String getAiBaseUrl();

    /// Returns the AI API key, or an empty string when unset.
    String getAiApiKey();

    /// Returns the AI chat model identifier, or an empty string when unset.
    String getAiModel();

    /// Returns the AI image model identifier, or an empty string when unset.
    String getAiImageModel();

    /// Returns the AI PDF model identifier, or an empty string when unset.
    String getAiPdfModel();

    /// Returns the per-user AI token quota; `0` keeps the server default.
    int getAiTokenQuota();

    /// Returns whether the template gallery is enabled.
    boolean isTemplateGalleryEnabled();

    /// Returns the Overleaf user id owning the published templates.
    String getTemplatesUserId();

    /// Returns the comma-separated template gallery categories.
    String getTemplateCategories();

    /// Returns whether GitHub code sync is enabled.
    boolean isGithubSyncEnabled();

    /// Returns the GitHub sync URL override.
    String getGithubSyncUrl();

    /// Returns the GitHub OAuth client id.
    String getGithubClientId();

    /// Returns the GitHub OAuth client secret.
    String getGithubClientSecret();

    /// Returns the GitHub token cipher password, generating one when absent.
    String getGithubTokenCipherPassword();

    /// Returns whether GitLab code sync is enabled.
    boolean isGitlabSyncEnabled();

    /// Returns the GitLab sync URL override.
    String getGitlabSyncUrl();

    /// Returns the GitLab OAuth client id.
    String getGitlabClientId();

    /// Returns the GitLab OAuth client secret.
    String getGitlabClientSecret();

    /// Returns the GitLab token cipher password, generating one when absent.
    String getGitlabTokenCipherPassword();

    /// Returns whether Gitea code sync is enabled.
    boolean isGiteaSyncEnabled();

    /// Returns the Gitea sync URL override.
    String getGiteaSyncUrl();

    /// Returns the Gitea OAuth client id.
    String getGiteaClientId();

    /// Returns the Gitea OAuth client secret.
    String getGiteaClientSecret();

    /// Returns the Gitea token cipher password, generating one when absent.
    String getGiteaTokenCipherPassword();

    /// Returns whether Zotero bibliography integration is enabled.
    boolean isZoteroEnabled();

    /// Returns the Zotero client id.
    String getZoteroClientId();

    /// Returns the Zotero client secret.
    String getZoteroClientSecret();

    /// Returns whether Mendeley bibliography integration is enabled.
    boolean isMendeleyEnabled();

    /// Returns the Mendeley client id.
    String getMendeleyClientId();

    /// Returns the Mendeley client secret.
    String getMendeleyClientSecret();

    /// Returns whether reCAPTCHA registration protection is enabled.
    boolean isRecaptchaEnabled();

    /// Returns the reCAPTCHA site key.
    String getRecaptchaSiteKey();

    /// Returns the reCAPTCHA secret key.
    String getRecaptchaSecretKey();

    /// Returns whether the Have-I-Been-Pwned password check is enabled.
    boolean isHibpEnabled();

    /// Returns the branded application name.
    String getAppName();

    /// Returns the branded navigation bar title.
    String getNavTitle();

    /// Returns the branded header image URL (theme-neutral).
    String getHeaderImageUrl();

    /// Returns the branded header image URL for light theme.
    String getHeaderImageUrlLight();

    /// Returns the branded header image URL for dark theme.
    String getHeaderImageUrlDark();

    /// Returns the registration mode: `OPEN`, `DOMAIN_LIST` or `CLOSED`.
    String getRegistrationMode();

    /// Returns the email domain whitelist used when the registration mode is `DOMAIN_LIST`.
    String getRegistrationDomains();

    /// Returns the advanced environment variables, one `KEY=VALUE` per line.
    String getAdvancedEnv();

    /// Returns whether the local MCP (AI agent access) service is enabled.
    boolean isMcpEnabled();

    /// Returns the loopback port the local MCP service listens on.
    int getMcpPort();
}
