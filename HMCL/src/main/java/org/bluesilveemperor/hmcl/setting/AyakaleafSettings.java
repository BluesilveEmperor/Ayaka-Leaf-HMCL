// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.setting;

import com.google.gson.JsonParseException;
import com.google.gson.annotations.JsonAdapter;
import com.google.gson.annotations.SerializedName;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import org.bluesilveemperor.hmcl.ayakaleaf.crypto.SecretBox;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafConfig;
import org.bluesilveemperor.hmcl.util.gson.JsonSchema;
import org.bluesilveemperor.hmcl.util.gson.JsonSerializable;
import org.bluesilveemperor.hmcl.util.gson.JsonUtils;
import org.bluesilveemperor.hmcl.util.gson.ObservableSetting;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// Stores the AyakaLeaf LaTeX service settings for the current workspace.
///
/// Non-secret options are JavaFX properties serialized to `config/ayakaleaf-settings.json`
/// via the settings Gson (fx-gson). Secret values (API keys, client secrets, token cipher
/// passwords) are deliberately excluded from that file: they live in the transient
/// [secrets] map and are persisted, AES-256-GCM encrypted, to
/// `private/ayakaleaf-private.json` through [SecretBox] once bound via [attachSecrets].
///
/// The auto-generated secrets ([inviteTokenSecretKey], the three token cipher passwords)
/// are created on first access as base64 of 32 random bytes and persist immediately.
@NotNullByDefault
@JsonAdapter(AyakaleafSettings.Adapter.class)
@JsonSerializable
public final class AyakaleafSettings extends ObservableSetting implements JsonSchemaSetting, AyakaleafConfig {
    /// The JSON schema supported by this settings store.
    public static final JsonSchema CURRENT_SCHEMA =
            new JsonSchema("ayakaleaf-settings", new JsonSchema.Version(1, 0, 0));

    /// Source of randomness for auto-generated secrets.
    private static final SecureRandom RANDOM = new SecureRandom();

    /// Deserializes AyakaLeaf settings from JSON.
    ///
    /// @param json the JSON content to parse
    /// @return the parsed settings, or `null` when the JSON value is `null`
    public static @Nullable AyakaleafSettings fromJson(String json) throws JsonParseException {
        return JsonUtils.fromJson(LauncherSettings.SETTINGS_GSON, json, AyakaleafSettings.class);
    }

    /// Creates empty AyakaLeaf settings with default values.
    public AyakaleafSettings() {
        tracker.markDirty(schema);
        register();
    }

    /// Serializes these settings to JSON.
    ///
    /// @return the JSON representation of all non-secret properties
    public String toJson() {
        return LauncherSettings.SETTINGS_GSON.toJson(this);
    }

    // ------------------------------------------------------------------
    // Secret storage (transient, persisted via SecretBox)
    // ------------------------------------------------------------------

    /// The in-memory secret map; only present when the SecretBox is bound.
    private final transient Map<String, String> secrets = new LinkedHashMap<>();

    /// The codec used to persist [secrets]; `null` until [attachSecrets] is called.
    private transient @Nullable SecretBox secretBox;

    /// The encrypted secrets file location; `null` until [attachSecrets] is called.
    private transient @Nullable Path secretsLocation;

    /// Binds the secret codec and loads the encrypted secrets file.
    ///
    /// @param box the codec bound to `.hmcl/private/ayakaleaf.key`
    /// @param location the encrypted secrets file, `private/ayakaleaf-private.json`
    /// @throws IOException when the secrets file cannot be read
    public void attachSecrets(SecretBox box, Path location) throws IOException {
        this.secretBox = Objects.requireNonNull(box);
        this.secretsLocation = Objects.requireNonNull(location);
        secrets.putAll(box.load(location));
        ensureAutoSecret(inviteTokenSecretKey);
    }

    /// Reads a secret, or empty string when unset.
    private String secretOrEmpty(String key) {
        return secrets.getOrDefault(key, "");
    }

    /// Writes a secret and persists the secrets file synchronously.
    private void putSecret(String key, String value) {
        if (value == null || value.isBlank()) {
            secrets.remove(key);
        } else {
            secrets.put(key, value);
        }
        flushSecrets();
    }

    /// Generates a missing auto secret (base64 of 32 random bytes) and persists it.
    private void ensureAutoSecret(String key) {
        String current = secrets.get(key);
        if (current == null || current.isBlank()) {
            byte[] bytes = new byte[32];
            RANDOM.nextBytes(bytes);
            secrets.put(key, Base64.getEncoder().encodeToString(bytes));
            flushSecrets();
        }
    }

    /// Persists the secret map through the bound SecretBox, logging failures.
    private void flushSecrets() {
        SecretBox box = secretBox;
        Path location = secretsLocation;
        if (box == null || location == null) {
            return;
        }
        try {
            box.save(location, secrets);
        } catch (IOException e) {
            LOG.warning("Failed to save AyakaLeaf secrets to " + location, e);
        }
    }

    /// The secrets map key for the invite token secret.
    private static final String inviteTokenSecretKey = "inviteTokenSecret";

    /// Returns the invite token secret, generating and persisting one when absent.
    ///
    /// @return the base64-encoded 32-byte secret; never empty
    public String getInviteTokenSecret() {
        ensureAutoSecret(inviteTokenSecretKey);
        return secretOrEmpty(inviteTokenSecretKey);
    }

    // ------------------------------------------------------------------
    // AI
    // ------------------------------------------------------------------

    /// The secrets map key for the AI API key.
    private static final String aiApiKeySecretKey = "aiApiKey";

    /// Returns the AI API key, or empty string when unset.
    public String getAiApiKey() {
        return secretOrEmpty(aiApiKeySecretKey);
    }

    /// Sets the AI API key.
    ///
    /// @param value the API key; blank removes it
    public void setAiApiKey(String value) {
        putSecret(aiApiKeySecretKey, value);
    }

    // ------------------------------------------------------------------
    // Code sync (GitHub / GitLab / Gitea)
    // ------------------------------------------------------------------

    /// The secrets map keys for the code-sync providers.
    private static final String githubClientIdKey = "githubClientId";
    private static final String githubClientSecretKey = "githubClientSecret";
    private static final String githubTokenCipherPasswordKey = "githubTokenCipherPassword";
    private static final String gitlabClientIdKey = "gitlabClientId";
    private static final String gitlabClientSecretKey = "gitlabClientSecret";
    private static final String gitlabTokenCipherPasswordKey = "gitlabTokenCipherPassword";
    private static final String giteaClientIdKey = "giteaClientId";
    private static final String giteaClientSecretKey = "giteaClientSecret";
    private static final String giteaTokenCipherPasswordKey = "giteaTokenCipherPassword";

    /// Returns the GitHub OAuth client id, or empty string when unset.
    public String getGithubClientId() {
        return secretOrEmpty(githubClientIdKey);
    }

    /// Sets the GitHub OAuth client id.
    public void setGithubClientId(String value) {
        putSecret(githubClientIdKey, value);
    }

    /// Returns the GitHub OAuth client secret, or empty string when unset.
    public String getGithubClientSecret() {
        return secretOrEmpty(githubClientSecretKey);
    }

    /// Sets the GitHub OAuth client secret.
    public void setGithubClientSecret(String value) {
        putSecret(githubClientSecretKey, value);
    }

    /// Returns the GitHub token cipher password, generating one when absent.
    public String getGithubTokenCipherPassword() {
        ensureAutoSecret(githubTokenCipherPasswordKey);
        return secretOrEmpty(githubTokenCipherPasswordKey);
    }

    /// Returns the GitLab OAuth client id, or empty string when unset.
    public String getGitlabClientId() {
        return secretOrEmpty(gitlabClientIdKey);
    }

    /// Sets the GitLab OAuth client id.
    public void setGitlabClientId(String value) {
        putSecret(gitlabClientIdKey, value);
    }

    /// Returns the GitLab OAuth client secret, or empty string when unset.
    public String getGitlabClientSecret() {
        return secretOrEmpty(gitlabClientSecretKey);
    }

    /// Sets the GitLab OAuth client secret.
    public void setGitlabClientSecret(String value) {
        putSecret(gitlabClientSecretKey, value);
    }

    /// Returns the GitLab token cipher password, generating one when absent.
    public String getGitlabTokenCipherPassword() {
        ensureAutoSecret(gitlabTokenCipherPasswordKey);
        return secretOrEmpty(gitlabTokenCipherPasswordKey);
    }

    /// Returns the Gitea OAuth client id, or empty string when unset.
    public String getGiteaClientId() {
        return secretOrEmpty(giteaClientIdKey);
    }

    /// Sets the Gitea OAuth client id.
    public void setGiteaClientId(String value) {
        putSecret(giteaClientIdKey, value);
    }

    /// Returns the Gitea OAuth client secret, or empty string when unset.
    public String getGiteaClientSecret() {
        return secretOrEmpty(giteaClientSecretKey);
    }

    /// Sets the Gitea OAuth client secret.
    public void setGiteaClientSecret(String value) {
        putSecret(giteaClientSecretKey, value);
    }

    /// Returns the Gitea token cipher password, generating one when absent.
    public String getGiteaTokenCipherPassword() {
        ensureAutoSecret(giteaTokenCipherPasswordKey);
        return secretOrEmpty(giteaTokenCipherPasswordKey);
    }

    // ------------------------------------------------------------------
    // Bibliography (Zotero / Mendeley)
    // ------------------------------------------------------------------

    /// The secrets map keys for the bibliography providers.
    private static final String zoteroClientIdKey = "zoteroClientId";
    private static final String zoteroClientSecretKey = "zoteroClientSecret";
    private static final String mendeleyClientIdKey = "mendeleyClientId";
    private static final String mendeleyClientSecretKey = "mendeleyClientSecret";

    /// Returns the Zotero client id, or empty string when unset.
    public String getZoteroClientId() {
        return secretOrEmpty(zoteroClientIdKey);
    }

    /// Sets the Zotero client id.
    public void setZoteroClientId(String value) {
        putSecret(zoteroClientIdKey, value);
    }

    /// Returns the Zotero client secret, or empty string when unset.
    public String getZoteroClientSecret() {
        return secretOrEmpty(zoteroClientSecretKey);
    }

    /// Sets the Zotero client secret.
    public void setZoteroClientSecret(String value) {
        putSecret(zoteroClientSecretKey, value);
    }

    /// Returns the Mendeley client id, or empty string when unset.
    public String getMendeleyClientId() {
        return secretOrEmpty(mendeleyClientIdKey);
    }

    /// Sets the Mendeley client id.
    public void setMendeleyClientId(String value) {
        putSecret(mendeleyClientIdKey, value);
    }

    /// Returns the Mendeley client secret, or empty string when unset.
    public String getMendeleyClientSecret() {
        return secretOrEmpty(mendeleyClientSecretKey);
    }

    /// Sets the Mendeley client secret.
    public void setMendeleyClientSecret(String value) {
        putSecret(mendeleyClientSecretKey, value);
    }

    // ------------------------------------------------------------------
    // Security
    // ------------------------------------------------------------------

    /// The secrets map key for the reCAPTCHA secret key.
    private static final String recaptchaSecretKeyKey = "recaptchaSecretKey";

    /// Returns the reCAPTCHA secret key, or empty string when unset.
    public String getRecaptchaSecretKey() {
        return secretOrEmpty(recaptchaSecretKeyKey);
    }

    /// Sets the reCAPTCHA secret key.
    public void setRecaptchaSecretKey(String value) {
        putSecret(recaptchaSecretKeyKey, value);
    }

    // ------------------------------------------------------------------
    // Serialized properties
    // ------------------------------------------------------------------

    /// The schema used by this settings file.
    @SerializedName(JsonSchema.PROPERTY_SCHEMA)
    private final ObjectProperty<JsonSchema> schema = new SimpleObjectProperty<>(CURRENT_SCHEMA);

    /// Returns the schema property.
    public ObjectProperty<JsonSchema> schemaProperty() {
        return schema;
    }

    /// Returns the schema used by this settings file.
    @Override
    public JsonSchema getSchema() {
        return schema.get();
    }

    /// Sets the schema used by this settings file.
    @Override
    public void setSchema(JsonSchema schema) {
        this.schema.set(Objects.requireNonNull(schema));
    }

    /// Whether this settings store may be saved back to `config/ayakaleaf-settings.json`.
    private transient boolean savable = true;

    /// Whether the next successful save should back up the current settings file first.
    private transient boolean backupOnNextSave;

    /// Returns whether this settings store may be saved back to `config/ayakaleaf-settings.json`.
    @Override
    public boolean isSavable() {
        return savable;
    }

    /// Sets whether this settings store may be saved back to `config/ayakaleaf-settings.json`.
    @Override
    public void setSavable(boolean savable) {
        this.savable = savable;
    }

    /// Returns whether the next successful save should back up the current settings file first.
    @Override
    public boolean isBackupOnNextSave() {
        return backupOnNextSave;
    }

    /// Sets whether the next successful save should back up the current settings file first.
    @Override
    public void setBackupOnNextSave(boolean backupOnNextSave) {
        this.backupOnNextSave = backupOnNextSave;
    }

    /// The base port for the Overleaf web UI; each enabled language occupies a consecutive port.
    @SerializedName("port")
    private final IntegerProperty port = new SimpleIntegerProperty(8080);

    /// Returns the base port property.
    public IntegerProperty portProperty() {
        return port;
    }

    /// Returns the base port of the Overleaf web UI.
    @Override
    public int getPort() {
        return port.get();
    }

    /// The deployed flag recorded after a successful first deployment.
    @SerializedName("deployed")
    private final BooleanProperty deployed = new SimpleBooleanProperty(false);

    /// Returns the deployed flag property.
    public BooleanProperty deployedProperty() {
        return deployed;
    }

    /// Returns whether the service stack has completed its first deployment.
    @Override
    public boolean isDeployed() {
        return deployed.get();
    }

    /// Records the deployed flag; the change is persisted by the auto-save wiring.
    @Override
    public void setDeployed(boolean deployed) {
        this.deployed.set(deployed);
    }

    /// The container profile fingerprint persisted at deploy time for drift detection.
    @SerializedName("containerProfile")
    private final StringProperty containerProfile = new SimpleStringProperty("");

    /// Returns the container profile fingerprint property.
    public StringProperty containerProfileProperty() {
        return containerProfile;
    }

    /// Returns the container profile fingerprint persisted for drift detection.
    @Override
    public String getContainerProfile() {
        return containerProfile.get();
    }

    /// Records the container profile fingerprint; persisted by the auto-save wiring.
    @Override
    public void setContainerProfile(String profile) {
        containerProfile.set(profile);
    }

    /// Whether the service accepts connections from the local network instead of loopback only.
    @SerializedName("allowLanAccess")
    private final BooleanProperty allowLanAccess = new SimpleBooleanProperty(false);

    /// Returns the LAN access enablement property.
    public BooleanProperty allowLanAccessProperty() {
        return allowLanAccess;
    }

    /// Returns whether the service accepts connections from the local network.
    @Override
    public boolean isAllowLanAccess() {
        return allowLanAccess.get();
    }

    /// Whether the remote-collaboration network hides this machine's real IP
    /// behind the public relay nodes.
    @SerializedName("collabHideIp")
    private final BooleanProperty collabHideIp = new SimpleBooleanProperty(false);

    /// Returns the collaboration hide-IP property.
    public BooleanProperty collabHideIpProperty() {
        return collabHideIp;
    }

    /// Returns whether the remote-collaboration network hides this machine's
    /// real IP behind the public relay nodes.
    @Override
    public boolean isCollabHideIp() {
        return collabHideIp.get();
    }

    /// The user's extra EasyTier peer nodes for the collaboration network,
    /// separated by commas, semicolons or whitespace.
    @SerializedName("collabCustomNodes")
    private final StringProperty collabCustomNodes = new SimpleStringProperty("");

    /// Returns the custom collaboration nodes property.
    public StringProperty collabCustomNodesProperty() {
        return collabCustomNodes;
    }

    /// Returns the user's extra EasyTier peer nodes for the collaboration
    /// network, separated by commas, semicolons or whitespace.
    @Override
    public String getCollabCustomNodes() {
        return collabCustomNodes.get();
    }

    /// The local username promoted to server admin after deployment.
    @SerializedName("adminLocalUserName")
    private final StringProperty adminLocalUserName = new SimpleStringProperty("");

    /// Returns the admin local username property.
    public StringProperty adminLocalUserNameProperty() {
        return adminLocalUserName;
    }

    /// The Overleaf image reference override; empty selects the default
    /// server-pro image.
    @SerializedName("overleafImage")
    private final StringProperty overleafImage = new SimpleStringProperty("");

    /// Returns the Overleaf image override property.
    public StringProperty overleafImageProperty() {
        return overleafImage;
    }

    /// Returns the Overleaf image reference override, or an empty string to
    /// select the default pinned image.
    @Override
    public String getOverleafImage() {
        return overleafImage.get();
    }

    /// The comma-separated list of enabled UI languages; the first entry binds to the base port.
    @SerializedName("enabledLanguages")
    private final StringProperty enabledLanguages = new SimpleStringProperty("en,zh-CN");

    /// Returns the enabled languages property.
    public StringProperty enabledLanguagesProperty() {
        return enabledLanguages;
    }

    /// Returns the comma-separated list of enabled UI languages.
    @Override
    public String getEnabledLanguages() {
        return enabledLanguages.get();
    }

    /// The registration mode: `OPEN`, `DOMAIN_LIST` or `CLOSED`.
    @SerializedName("registrationMode")
    private final StringProperty registrationMode = new SimpleStringProperty(REGISTRATION_CLOSED);

    /// Returns the registration mode property.
    public StringProperty registrationModeProperty() {
        return registrationMode;
    }

    /// Returns the registration mode: `OPEN`, `DOMAIN_LIST` or `CLOSED`.
    @Override
    public String getRegistrationMode() {
        return registrationMode.get();
    }

    /// The comma-separated email domain whitelist used when the registration mode is `DOMAIN_LIST`.
    @SerializedName("registrationDomains")
    private final StringProperty registrationDomains = new SimpleStringProperty("");

    /// Returns the registration domains property.
    public StringProperty registrationDomainsProperty() {
        return registrationDomains;
    }

    /// Returns the email domain whitelist used when the registration mode is `DOMAIN_LIST`.
    @Override
    public String getRegistrationDomains() {
        return registrationDomains.get();
    }

    /// Whether the Git-Bridge container is deployed alongside Overleaf.
    @SerializedName("enableGitBridge")
    private final BooleanProperty enableGitBridge = new SimpleBooleanProperty(false);

    /// Returns the Git-Bridge enablement property.
    public BooleanProperty enableGitBridgeProperty() {
        return enableGitBridge;
    }

    /// Returns whether the Git-Bridge sidecar is part of the service stack.
    @Override
    public boolean isGitBridgeEnabled() {
        return enableGitBridge.get();
    }

    /// Whether the AI assistant feature is enabled.
    @SerializedName("enableAi")
    private final BooleanProperty enableAi = new SimpleBooleanProperty(false);

    /// Returns the AI enablement property.
    public BooleanProperty enableAiProperty() {
        return enableAi;
    }

    /// Returns whether the AI assistant feature is enabled.
    @Override
    public boolean isAiEnabled() {
        return enableAi.get();
    }

    /// The AI provider base URL.
    @SerializedName("aiBaseUrl")
    private final StringProperty aiBaseUrl = new SimpleStringProperty("");

    /// Returns the AI base URL property.
    public StringProperty aiBaseUrlProperty() {
        return aiBaseUrl;
    }

    /// Returns the AI provider base URL, or an empty string when unset.
    @Override
    public String getAiBaseUrl() {
        return aiBaseUrl.get();
    }

    /// The AI chat model identifier.
    @SerializedName("aiModel")
    private final StringProperty aiModel = new SimpleStringProperty("");

    /// Returns the AI chat model property.
    public StringProperty aiModelProperty() {
        return aiModel;
    }

    /// Returns the AI chat model identifier, or an empty string when unset.
    @Override
    public String getAiModel() {
        return aiModel.get();
    }

    /// The AI image model identifier.
    @SerializedName("aiImageModel")
    private final StringProperty aiImageModel = new SimpleStringProperty("");

    /// Returns the AI image model property.
    public StringProperty aiImageModelProperty() {
        return aiImageModel;
    }

    /// Returns the AI image model identifier, or an empty string when unset.
    @Override
    public String getAiImageModel() {
        return aiImageModel.get();
    }

    /// The AI PDF model identifier.
    @SerializedName("aiPdfModel")
    private final StringProperty aiPdfModel = new SimpleStringProperty("");

    /// Returns the AI PDF model property.
    public StringProperty aiPdfModelProperty() {
        return aiPdfModel;
    }

    /// Returns the AI PDF model identifier, or an empty string when unset.
    @Override
    public String getAiPdfModel() {
        return aiPdfModel.get();
    }

    /// The per-user monthly AI token quota; `0` keeps the server default.
    @SerializedName("aiTokenQuota")
    private final IntegerProperty aiTokenQuota = new SimpleIntegerProperty(0);

    /// Returns the AI token quota property.
    public IntegerProperty aiTokenQuotaProperty() {
        return aiTokenQuota;
    }

    /// Returns the per-user AI token quota; `0` keeps the server default.
    @Override
    public int getAiTokenQuota() {
        return aiTokenQuota.get();
    }

    /// Whether the template gallery is enabled.
    @SerializedName("enableTemplateGallery")
    private final BooleanProperty enableTemplateGallery = new SimpleBooleanProperty(false);

    /// Returns the template gallery enablement property.
    public BooleanProperty enableTemplateGalleryProperty() {
        return enableTemplateGallery;
    }

    /// Returns whether the template gallery is enabled.
    @Override
    public boolean isTemplateGalleryEnabled() {
        return enableTemplateGallery.get();
    }

    /// The Overleaf user id owning the published templates.
    @SerializedName("templatesUserId")
    private final StringProperty templatesUserId = new SimpleStringProperty("");

    /// Returns the templates user id property.
    public StringProperty templatesUserIdProperty() {
        return templatesUserId;
    }

    /// Returns the Overleaf user id owning the published templates.
    @Override
    public String getTemplatesUserId() {
        return templatesUserId.get();
    }

    /// The comma-separated template gallery categories.
    @SerializedName("templateCategories")
    private final StringProperty templateCategories = new SimpleStringProperty("");

    /// Returns the template categories property.
    public StringProperty templateCategoriesProperty() {
        return templateCategories;
    }

    /// Returns the comma-separated template gallery categories.
    @Override
    public String getTemplateCategories() {
        return templateCategories.get();
    }

    /// Whether GitHub code sync is enabled.
    @SerializedName("enableGithubSync")
    private final BooleanProperty enableGithubSync = new SimpleBooleanProperty(false);

    /// Returns the GitHub sync enablement property.
    public BooleanProperty enableGithubSyncProperty() {
        return enableGithubSync;
    }

    /// Returns whether GitHub code sync is enabled.
    @Override
    public boolean isGithubSyncEnabled() {
        return enableGithubSync.get();
    }

    /// The GitHub Enterprise sync URL override.
    @SerializedName("githubSyncUrl")
    private final StringProperty githubSyncUrl = new SimpleStringProperty("");

    /// Returns the GitHub sync URL property.
    public StringProperty githubSyncUrlProperty() {
        return githubSyncUrl;
    }

    /// Returns the GitHub sync URL override.
    @Override
    public String getGithubSyncUrl() {
        return githubSyncUrl.get();
    }

    /// Whether GitLab code sync is enabled.
    @SerializedName("enableGitlabSync")
    private final BooleanProperty enableGitlabSync = new SimpleBooleanProperty(false);

    /// Returns the GitLab sync enablement property.
    public BooleanProperty enableGitlabSyncProperty() {
        return enableGitlabSync;
    }

    /// Returns whether GitLab code sync is enabled.
    @Override
    public boolean isGitlabSyncEnabled() {
        return enableGitlabSync.get();
    }

    /// The GitLab sync URL override.
    @SerializedName("gitlabSyncUrl")
    private final StringProperty gitlabSyncUrl = new SimpleStringProperty("");

    /// Returns the GitLab sync URL property.
    public StringProperty gitlabSyncUrlProperty() {
        return gitlabSyncUrl;
    }

    /// Returns the GitLab sync URL override.
    @Override
    public String getGitlabSyncUrl() {
        return gitlabSyncUrl.get();
    }

    /// Whether Gitea code sync is enabled.
    @SerializedName("enableGiteaSync")
    private final BooleanProperty enableGiteaSync = new SimpleBooleanProperty(false);

    /// Returns the Gitea sync enablement property.
    public BooleanProperty enableGiteaSyncProperty() {
        return enableGiteaSync;
    }

    /// Returns whether Gitea code sync is enabled.
    @Override
    public boolean isGiteaSyncEnabled() {
        return enableGiteaSync.get();
    }

    /// The Gitea sync URL override.
    @SerializedName("giteaSyncUrl")
    private final StringProperty giteaSyncUrl = new SimpleStringProperty("");

    /// Returns the Gitea sync URL property.
    public StringProperty giteaSyncUrlProperty() {
        return giteaSyncUrl;
    }

    /// Returns the Gitea sync URL override.
    @Override
    public String getGiteaSyncUrl() {
        return giteaSyncUrl.get();
    }

    /// Whether Zotero bibliography integration is enabled.
    @SerializedName("enableZotero")
    private final BooleanProperty enableZotero = new SimpleBooleanProperty(false);

    /// Returns the Zotero enablement property.
    public BooleanProperty enableZoteroProperty() {
        return enableZotero;
    }

    /// Returns whether Zotero bibliography integration is enabled.
    @Override
    public boolean isZoteroEnabled() {
        return enableZotero.get();
    }

    /// Whether Mendeley bibliography integration is enabled.
    @SerializedName("enableMendeley")
    private final BooleanProperty enableMendeley = new SimpleBooleanProperty(false);

    /// Returns the Mendeley enablement property.
    public BooleanProperty enableMendeleyProperty() {
        return enableMendeley;
    }

    /// Returns whether Mendeley bibliography integration is enabled.
    @Override
    public boolean isMendeleyEnabled() {
        return enableMendeley.get();
    }

    /// Whether reCAPTCHA registration protection is enabled.
    @SerializedName("enableRecaptcha")
    private final BooleanProperty enableRecaptcha = new SimpleBooleanProperty(false);

    /// Returns the reCAPTCHA enablement property.
    public BooleanProperty enableRecaptchaProperty() {
        return enableRecaptcha;
    }

    /// Returns whether reCAPTCHA registration protection is enabled.
    @Override
    public boolean isRecaptchaEnabled() {
        return enableRecaptcha.get();
    }

    /// The reCAPTCHA site key.
    @SerializedName("recaptchaSiteKey")
    private final StringProperty recaptchaSiteKey = new SimpleStringProperty("");

    /// Returns the reCAPTCHA site key property.
    public StringProperty recaptchaSiteKeyProperty() {
        return recaptchaSiteKey;
    }

    /// Returns the reCAPTCHA site key.
    @Override
    public String getRecaptchaSiteKey() {
        return recaptchaSiteKey.get();
    }

    /// Whether the Have-I-Been-Pwned password check is enabled.
    @SerializedName("enableHibp")
    private final BooleanProperty enableHibp = new SimpleBooleanProperty(false);

    /// Returns the HIBP enablement property.
    public BooleanProperty enableHibpProperty() {
        return enableHibp;
    }

    /// Returns whether the Have-I-Been-Pwned password check is enabled.
    @Override
    public boolean isHibpEnabled() {
        return enableHibp.get();
    }

    /// The branded application name.
    @SerializedName("appName")
    private final StringProperty appName = new SimpleStringProperty("");

    /// Returns the application name property.
    public StringProperty appNameProperty() {
        return appName;
    }

    /// Returns the branded application name.
    @Override
    public String getAppName() {
        return appName.get();
    }

    /// The branded navigation bar title.
    @SerializedName("navTitle")
    private final StringProperty navTitle = new SimpleStringProperty("");

    /// Returns the navigation title property.
    public StringProperty navTitleProperty() {
        return navTitle;
    }

    /// Returns the branded navigation bar title.
    @Override
    public String getNavTitle() {
        return navTitle.get();
    }

    /// The branded header image URL (theme-neutral).
    @SerializedName("headerImageUrl")
    private final StringProperty headerImageUrl = new SimpleStringProperty("");

    /// Returns the header image URL property.
    public StringProperty headerImageUrlProperty() {
        return headerImageUrl;
    }

    /// Returns the branded header image URL (theme-neutral).
    @Override
    public String getHeaderImageUrl() {
        return headerImageUrl.get();
    }

    /// The branded header image URL for light theme.
    @SerializedName("headerImageUrlLight")
    private final StringProperty headerImageUrlLight = new SimpleStringProperty("");

    /// Returns the light-theme header image URL property.
    public StringProperty headerImageUrlLightProperty() {
        return headerImageUrlLight;
    }

    /// Returns the branded header image URL for light theme.
    @Override
    public String getHeaderImageUrlLight() {
        return headerImageUrlLight.get();
    }

    /// The branded header image URL for dark theme.
    @SerializedName("headerImageUrlDark")
    private final StringProperty headerImageUrlDark = new SimpleStringProperty("");

    /// Returns the dark-theme header image URL property.
    public StringProperty headerImageUrlDarkProperty() {
        return headerImageUrlDark;
    }

    /// Returns the branded header image URL for dark theme.
    @Override
    public String getHeaderImageUrlDark() {
        return headerImageUrlDark.get();
    }

    /// Advanced environment variables, one `KEY=VALUE` per line, merged at container start.
    @SerializedName("advancedEnv")
    private final StringProperty advancedEnv = new SimpleStringProperty("");

    /// Returns the advanced environment variables property.
    public StringProperty advancedEnvProperty() {
        return advancedEnv;
    }

    /// Returns the advanced environment variables, one `KEY=VALUE` per line.
    @Override
    public String getAdvancedEnv() {
        return advancedEnv.get();
    }

    /// Whether the local MCP service for AI agents is enabled (US6 / FR-024).
    @SerializedName("mcpEnabled")
    private final BooleanProperty mcpEnabled = new SimpleBooleanProperty(false);

    /// Returns the MCP enablement property.
    public BooleanProperty mcpEnabledProperty() {
        return mcpEnabled;
    }

    /// Returns whether the local MCP service is enabled.
    @Override
    public boolean isMcpEnabled() {
        return mcpEnabled.get();
    }

    /// The loopback port of the local MCP service (default 8091).
    @SerializedName("mcpPort")
    private final IntegerProperty mcpPort = new SimpleIntegerProperty(8091);

    /// Returns the MCP port property.
    public IntegerProperty mcpPortProperty() {
        return mcpPort;
    }

    /// Returns the loopback port of the local MCP service.
    @Override
    public int getMcpPort() {
        return mcpPort.get();
    }

    /// Gson adapter for observable AyakaLeaf settings.
    static final class Adapter extends ObservableSetting.Adapter<AyakaleafSettings> {
        /// Creates an empty settings instance during deserialization.
        @Override
        protected AyakaleafSettings createInstance() {
            return new AyakaleafSettings();
        }
    }
}
