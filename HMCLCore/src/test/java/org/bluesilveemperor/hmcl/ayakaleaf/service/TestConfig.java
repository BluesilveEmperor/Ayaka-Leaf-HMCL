// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.service;

import org.jetbrains.annotations.NotNullByDefault;

/// A mutable in-memory [AyakaleafConfig] for tests: every knob is a public
/// field with a production-like default, and the interface methods read
/// them directly, so tests mutate a field and observe the effect on the
/// next service call exactly like the JavaFX-property-backed production
/// settings do.
@NotNullByDefault
public final class TestConfig implements AyakaleafConfig {

    /// The base HTTP port.
    public int port = 8080;

    /// Whether the first deployment completed.
    public boolean deployed;

    /// The Overleaf image override.
    public String overleafImage = "";

    /// Whether the Git-Bridge sidecar is enabled.
    public boolean gitBridgeEnabled;

    /// The comma-separated enabled languages.
    public String enabledLanguages = "en,zh-CN";

    /// Whether LAN access is allowed.
    public boolean allowLanAccess;

    /// Whether the collaboration network hides this machine's IP.
    public boolean collabHideIp;

    /// The extra collaboration peer nodes.
    public String collabCustomNodes = "";

    /// The persisted container-profile fingerprint.
    public String containerProfile = "";

    /// The invite-token secret.
    public String inviteTokenSecret = "invite-secret";

    /// Whether the AI assistant is enabled.
    public boolean aiEnabled;

    /// The AI provider base URL.
    public String aiBaseUrl = "";

    /// The AI API key.
    public String aiApiKey = "";

    /// The AI chat model.
    public String aiModel = "";

    /// The AI image model.
    public String aiImageModel = "";

    /// The AI PDF model.
    public String aiPdfModel = "";

    /// The per-user AI token quota.
    public int aiTokenQuota;

    /// Whether the template gallery is enabled.
    public boolean templateGalleryEnabled;

    /// The Overleaf user id owning the templates.
    public String templatesUserId = "";

    /// The template gallery categories.
    public String templateCategories = "";

    /// Whether GitHub code sync is enabled.
    public boolean githubSyncEnabled;

    /// The GitHub sync URL override.
    public String githubSyncUrl = "";

    /// The GitHub OAuth client id.
    public String githubClientId = "";

    /// The GitHub OAuth client secret.
    public String githubClientSecret = "";

    /// The GitHub token cipher password.
    public String githubTokenCipherPassword = "github-cipher";

    /// Whether GitLab code sync is enabled.
    public boolean gitlabSyncEnabled;

    /// The GitLab sync URL override.
    public String gitlabSyncUrl = "";

    /// The GitLab OAuth client id.
    public String gitlabClientId = "";

    /// The GitLab OAuth client secret.
    public String gitlabClientSecret = "";

    /// The GitLab token cipher password.
    public String gitlabTokenCipherPassword = "gitlab-cipher";

    /// Whether Gitea code sync is enabled.
    public boolean giteaSyncEnabled;

    /// The Gitea sync URL override.
    public String giteaSyncUrl = "";

    /// The Gitea OAuth client id.
    public String giteaClientId = "";

    /// The Gitea OAuth client secret.
    public String giteaClientSecret = "";

    /// The Gitea token cipher password.
    public String giteaTokenCipherPassword = "gitea-cipher";

    /// Whether Zotero integration is enabled.
    public boolean zoteroEnabled;

    /// The Zotero client id.
    public String zoteroClientId = "";

    /// The Zotero client secret.
    public String zoteroClientSecret = "";

    /// Whether Mendeley integration is enabled.
    public boolean mendeleyEnabled;

    /// The Mendeley client id.
    public String mendeleyClientId = "";

    /// The Mendeley client secret.
    public String mendeleyClientSecret = "";

    /// Whether reCAPTCHA is enabled.
    public boolean recaptchaEnabled;

    /// The reCAPTCHA site key.
    public String recaptchaSiteKey = "";

    /// The reCAPTCHA secret key.
    public String recaptchaSecretKey = "";

    /// Whether the leaked-password check is enabled.
    public boolean hibpEnabled;

    /// The branded application name.
    public String appName = "";

    /// The branded navigation bar title.
    public String navTitle = "";

    /// The branded header image URL.
    public String headerImageUrl = "";

    /// The branded light header image URL.
    public String headerImageUrlLight = "";

    /// The branded dark header image URL.
    public String headerImageUrlDark = "";

    /// The registration mode.
    public String registrationMode = REGISTRATION_CLOSED;

    /// The registration email-domain whitelist.
    public String registrationDomains = "";

    /// The advanced environment variables block.
    public String advancedEnv = "";

    /// Whether the local MCP (AI agent access) service is enabled.
    public boolean mcpEnabled;

    /// The loopback port the local MCP service listens on.
    public int mcpPort = 8091;

    @Override
    public int getPort() {
        return port;
    }

    @Override
    public boolean isDeployed() {
        return deployed;
    }

    @Override
    public void setDeployed(boolean deployed) {
        this.deployed = deployed;
    }

    @Override
    public String getOverleafImage() {
        return overleafImage;
    }

    @Override
    public boolean isGitBridgeEnabled() {
        return gitBridgeEnabled;
    }

    @Override
    public String getEnabledLanguages() {
        return enabledLanguages;
    }

    @Override
    public boolean isAllowLanAccess() {
        return allowLanAccess;
    }

    @Override
    public boolean isCollabHideIp() {
        return collabHideIp;
    }

    @Override
    public String getCollabCustomNodes() {
        return collabCustomNodes;
    }

    @Override
    public String getContainerProfile() {
        return containerProfile;
    }

    @Override
    public void setContainerProfile(String containerProfile) {
        this.containerProfile = containerProfile;
    }

    @Override
    public String getInviteTokenSecret() {
        return inviteTokenSecret;
    }

    @Override
    public boolean isAiEnabled() {
        return aiEnabled;
    }

    @Override
    public String getAiBaseUrl() {
        return aiBaseUrl;
    }

    @Override
    public String getAiApiKey() {
        return aiApiKey;
    }

    @Override
    public String getAiModel() {
        return aiModel;
    }

    @Override
    public String getAiImageModel() {
        return aiImageModel;
    }

    @Override
    public String getAiPdfModel() {
        return aiPdfModel;
    }

    @Override
    public int getAiTokenQuota() {
        return aiTokenQuota;
    }

    @Override
    public boolean isTemplateGalleryEnabled() {
        return templateGalleryEnabled;
    }

    @Override
    public String getTemplatesUserId() {
        return templatesUserId;
    }

    @Override
    public String getTemplateCategories() {
        return templateCategories;
    }

    @Override
    public boolean isGithubSyncEnabled() {
        return githubSyncEnabled;
    }

    @Override
    public String getGithubSyncUrl() {
        return githubSyncUrl;
    }

    @Override
    public String getGithubClientId() {
        return githubClientId;
    }

    @Override
    public String getGithubClientSecret() {
        return githubClientSecret;
    }

    @Override
    public String getGithubTokenCipherPassword() {
        return githubTokenCipherPassword;
    }

    @Override
    public boolean isGitlabSyncEnabled() {
        return gitlabSyncEnabled;
    }

    @Override
    public String getGitlabSyncUrl() {
        return gitlabSyncUrl;
    }

    @Override
    public String getGitlabClientId() {
        return gitlabClientId;
    }

    @Override
    public String getGitlabClientSecret() {
        return gitlabClientSecret;
    }

    @Override
    public String getGitlabTokenCipherPassword() {
        return gitlabTokenCipherPassword;
    }

    @Override
    public boolean isGiteaSyncEnabled() {
        return giteaSyncEnabled;
    }

    @Override
    public String getGiteaSyncUrl() {
        return giteaSyncUrl;
    }

    @Override
    public String getGiteaClientId() {
        return giteaClientId;
    }

    @Override
    public String getGiteaClientSecret() {
        return giteaClientSecret;
    }

    @Override
    public String getGiteaTokenCipherPassword() {
        return giteaTokenCipherPassword;
    }

    @Override
    public boolean isZoteroEnabled() {
        return zoteroEnabled;
    }

    @Override
    public String getZoteroClientId() {
        return zoteroClientId;
    }

    @Override
    public String getZoteroClientSecret() {
        return zoteroClientSecret;
    }

    @Override
    public boolean isMendeleyEnabled() {
        return mendeleyEnabled;
    }

    @Override
    public String getMendeleyClientId() {
        return mendeleyClientId;
    }

    @Override
    public String getMendeleyClientSecret() {
        return mendeleyClientSecret;
    }

    @Override
    public boolean isRecaptchaEnabled() {
        return recaptchaEnabled;
    }

    @Override
    public String getRecaptchaSiteKey() {
        return recaptchaSiteKey;
    }

    @Override
    public String getRecaptchaSecretKey() {
        return recaptchaSecretKey;
    }

    @Override
    public boolean isHibpEnabled() {
        return hibpEnabled;
    }

    @Override
    public String getAppName() {
        return appName;
    }

    @Override
    public String getNavTitle() {
        return navTitle;
    }

    @Override
    public String getHeaderImageUrl() {
        return headerImageUrl;
    }

    @Override
    public String getHeaderImageUrlLight() {
        return headerImageUrlLight;
    }

    @Override
    public String getHeaderImageUrlDark() {
        return headerImageUrlDark;
    }

    @Override
    public String getRegistrationMode() {
        return registrationMode;
    }

    @Override
    public String getRegistrationDomains() {
        return registrationDomains;
    }

    @Override
    public String getAdvancedEnv() {
        return advancedEnv;
    }

    @Override
    public boolean isMcpEnabled() {
        return mcpEnabled;
    }

    @Override
    public int getMcpPort() {
        return mcpPort;
    }
}
