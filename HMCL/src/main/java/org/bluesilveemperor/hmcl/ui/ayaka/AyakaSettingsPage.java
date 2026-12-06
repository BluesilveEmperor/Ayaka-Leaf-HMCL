// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ui.ayaka;

import com.jfoenix.controls.JFXButton;
import com.jfoenix.controls.JFXCheckBox;
import com.jfoenix.controls.JFXPasswordField;
import com.jfoenix.controls.JFXRadioButton;
import com.jfoenix.controls.JFXTextArea;
import com.jfoenix.controls.JFXTextField;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.StringProperty;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;
import org.bluesilveemperor.hmcl.ayaka.McpClientConfig;
import org.bluesilveemperor.hmcl.ayaka.McpHost;
import org.bluesilveemperor.hmcl.ayakaleaf.localuser.UserNamespace;
import org.bluesilveemperor.hmcl.ayakaleaf.localuser.UserNamespaceManager;
import org.bluesilveemperor.hmcl.ayakaleaf.mcp.McpToolRegistry;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaLanguages;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafService;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafStatus;
import org.bluesilveemperor.hmcl.ayakaleaf.web.OverleafWebClient;
import org.bluesilveemperor.hmcl.setting.AyakaleafSettings;
import org.bluesilveemperor.hmcl.setting.SettingsManager;
import org.bluesilveemperor.hmcl.task.Schedulers;
import org.bluesilveemperor.hmcl.ui.Controllers;
import org.bluesilveemperor.hmcl.ui.FXUtils;
import org.bluesilveemperor.hmcl.ui.construct.ComponentList;
import org.bluesilveemperor.hmcl.ui.construct.HintPane;
import org.bluesilveemperor.hmcl.ui.construct.MessageDialogPane;
import org.bluesilveemperor.hmcl.ui.construct.SpinnerPane;
import org.bluesilveemperor.hmcl.ui.decorator.DecoratorPage;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.bluesilveemperor.hmcl.util.i18n.I18n.i18n;
import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The AyakaLeaf service settings page: the Pro feature switches, the
/// registration policy and the advanced environment passthrough.
///
/// Every feature is a grouped row set inside a [ComponentList] card: the
/// feature toggle first, then its credential fields. Secret values (API
/// keys, OAuth client secrets) render through masked password fields and
/// commit to the encrypted secret store only when their field loses focus,
/// avoiding a secrets-file rewrite per keystroke. Non-secret options bind
/// bidirectionally to their [AyakaleafSettings] properties, so the standard
/// settings auto-save wiring persists them.
///
/// None of the changes restart the service by themselves: a switch flip
/// changes the [org.bluesilveemperor.hmcl.ayakaleaf.service.FeatureEnvironment]
/// fingerprint, so the next service start drift-rebuilds the Overleaf
/// container from its persisted profile while the data volumes stay
/// untouched.
@NotNullByDefault
public class AyakaSettingsPage extends SpinnerPane implements DecoratorPage {

    /// The navigation-bar state supplied by this page.
    private final ReadOnlyObjectWrapper<State> state =
            new ReadOnlyObjectWrapper<>(State.fromTitle(i18n("ayaka.settings")));

    /// The page content column.
    private final VBox content;

    /// Creates the AyakaLeaf settings page.
    public AyakaSettingsPage() {
        content = new VBox();
        content.getStyleClass().add("spinner-pane-content");
        ScrollPane scrollPane = new ScrollPane(content);
        scrollPane.setFitToWidth(true);
        FXUtils.smoothScrolling(scrollPane);
        setContent(scrollPane);

        AyakaleafSettings settings = SettingsManager.ayakaleafSettings();

        HintPane driftHint = new HintPane(MessageDialogPane.MessageType.INFO);
        driftHint.setText(i18n("ayaka.settings.drift_hint"));

        content.getChildren().addAll(
                driftHint,
                buildGeneralCard(settings),
                buildPandocCard(),
                buildLanguagesCard(settings),
                buildRegistrationCard(settings),
                buildGitBridgeCard(settings),
                buildAiCard(settings),
                buildMcpCard(settings),
                buildTemplatesCard(settings),
                buildSyncCard(settings),
                buildBibliographyCard(settings),
                buildSecurityCard(settings),
                buildBrandingCard(settings),
                buildAdvancedEnvCard(settings));

        hideSpinner();
    }

    @Override
    public ReadOnlyObjectProperty<State> stateProperty() {
        return state.getReadOnlyProperty();
    }

    // ------------------------------------------------------------------
    // General service settings
    // ------------------------------------------------------------------

    /// Builds the general card: the base port and the LAN access toggle.
    ///
    /// The port binds `en` (and the web UI as a whole) while every
    /// additional enabled language takes the next port; changing it drifts
    /// the container profile, so the next start rebuilds the container.
    private ComponentList buildGeneralCard(AyakaleafSettings settings) {
        Label title = new Label(i18n("ayaka.settings.general"));
        title.getStyleClass().add("bold-label");

        Label portLabel = new Label(i18n("ayaka.settings.general.port"));
        JFXTextField portField = new JFXTextField(String.valueOf(settings.getPort()));
        portField.textProperty().addListener((observable, oldValue, newValue) -> {
            String trimmed = newValue.trim();
            if (trimmed.isEmpty()) {
                return;
            }
            try {
                int port = Integer.parseInt(trimmed);
                if (port >= 1 && port <= 65535) {
                    settings.portProperty().set(port);
                }
            } catch (NumberFormatException ignored) {
                // keep the last valid port until the field parses again
            }
        });
        HBox portRow = new HBox(8, portLabel, portField);
        portRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(portField, Priority.ALWAYS);

        JFXCheckBox lanToggle = toggle("ayaka.settings.general.lan", settings.allowLanAccessProperty());
        HintPane lanHint = new HintPane(MessageDialogPane.MessageType.WARNING);
        lanHint.setText(i18n("ayaka.settings.general.lan.hint"));

        return card(title, portRow, lanToggle, lanHint);
    }

    // ------------------------------------------------------------------
    // Pandoc conversion status (US3 / FR-013)
    // ------------------------------------------------------------------

    /// Builds the Pandoc conversion card: the availability status probed
    /// after the service became ready, shown as「可用（版本）/ 不可用」.
    ///
    /// The probe cache resets with the launcher process while the running
    /// container keeps its image, so the page re-probes in the background
    /// when it opens on an already-running service that has not been
    /// probed yet, and refreshes the label on every lifecycle transition.
    private ComponentList buildPandocCard() {
        Label title = new Label(i18n("ayaka.settings.pandoc"));
        title.getStyleClass().add("bold-label");

        Label status = new Label();
        Runnable updateStatus = () -> {
            String version = AyakaleafService.getPandocVersion();
            status.setText(AyakaleafService.isPandocAvailable() && version != null
                    ? i18n("ayaka.settings.pandoc.available", version)
                    : i18n("ayaka.settings.pandoc.unavailable"));
        };
        updateStatus.run();

        if (AyakaleafStatus.current() == AyakaleafStatus.RUNNING && !AyakaleafService.isPandocProbed()) {
            Schedulers.io().execute(() -> {
                AyakaleafService.refreshPandocAvailability();
                FXUtils.runInFX(updateStatus);
            });
        }
        AyakaleafStatus.changedEvent().register(event -> FXUtils.runInFX(updateStatus));

        HintPane hint = new HintPane(MessageDialogPane.MessageType.INFO);
        hint.setText(i18n("ayaka.settings.pandoc.hint"));

        return card(title, status, hint);
    }

    // ------------------------------------------------------------------
    // Interface languages
    // ------------------------------------------------------------------

    /// Builds the interface languages card: the 18 built-in languages as
    /// a check flow, `en` fixed first on the main port, every enabled
    /// language taking the next port.
    private ComponentList buildLanguagesCard(AyakaleafSettings settings) {
        Label title = new Label(i18n("ayaka.settings.languages"));
        title.getStyleClass().add("bold-label");

        HintPane hint = new HintPane(MessageDialogPane.MessageType.INFO);
        hint.setText(i18n("ayaka.settings.languages.hint"));

        List<String> enabled = AyakaLanguages.parseEnabled(settings.getEnabledLanguages());
        FlowPane flow = new FlowPane(12, 8);
        for (AyakaLanguages.Language language : AyakaLanguages.SUPPORTED) {
            boolean isEnglish = AyakaLanguages.ENGLISH.equals(language.code());
            JFXCheckBox checkBox = new JFXCheckBox(AyakaLanguages.displayLabel(language.code()));
            checkBox.setUserData(language.code());
            checkBox.setSelected(isEnglish || enabled.contains(language.code()));
            checkBox.setDisable(isEnglish);
            checkBox.selectedProperty().addListener((observable, wasSelected, isSelected) ->
                    writeEnabledLanguages(settings, flow));
            flow.getChildren().add(checkBox);
        }
        return card(title, hint, flow);
    }

    /// Rebuilds the comma-separated enabled-languages preference from the
    /// check flow, preserving the catalog order with `en` first.
    private static void writeEnabledLanguages(AyakaleafSettings settings, FlowPane flow) {
        StringBuilder csv = new StringBuilder(AyakaLanguages.ENGLISH);
        for (Node node : flow.getChildren()) {
            JFXCheckBox checkBox = (JFXCheckBox) node;
            if (checkBox.isDisabled() || !checkBox.isSelected()) {
                continue;
            }
            String code = (String) checkBox.getUserData();
            if (!AyakaLanguages.ENGLISH.equals(code)) {
                csv.append(',').append(code);
            }
        }
        settings.enabledLanguagesProperty().set(csv.toString());
    }

    // ------------------------------------------------------------------
    // Registration policy
    // ------------------------------------------------------------------

    /// Builds the registration policy card: the three-state mode selector
    /// and the domain whitelist editor shown only in `DOMAIN_LIST` mode.
    private ComponentList buildRegistrationCard(AyakaleafSettings settings) {
        Label title = new Label(i18n("ayaka.settings.registration"));
        title.getStyleClass().add("bold-label");

        JFXRadioButton openRadio = new JFXRadioButton(i18n("ayaka.settings.registration.open"));
        JFXRadioButton domainRadio = new JFXRadioButton(i18n("ayaka.settings.registration.domain_list"));
        JFXRadioButton closedRadio = new JFXRadioButton(i18n("ayaka.settings.registration.closed"));

        JFXTextField domainsField = new JFXTextField(settings.getRegistrationDomains());
        domainsField.setPromptText(i18n("ayaka.settings.registration.domains"));
        domainsField.textProperty().bindBidirectional(settings.registrationDomainsProperty());
        domainsField.visibleProperty().bind(domainRadio.selectedProperty());
        domainsField.managedProperty().bind(domainRadio.selectedProperty());

        ToggleGroup group = new ToggleGroup();
        openRadio.setToggleGroup(group);
        domainRadio.setToggleGroup(group);
        closedRadio.setToggleGroup(group);

        String mode = settings.getRegistrationMode();
        if (AyakaleafSettings.REGISTRATION_OPEN.equals(mode)) {
            group.selectToggle(openRadio);
        } else if (AyakaleafSettings.REGISTRATION_DOMAIN_LIST.equals(mode)) {
            group.selectToggle(domainRadio);
        } else {
            group.selectToggle(closedRadio);
        }

        group.selectedToggleProperty().addListener((observable, oldValue, newValue) -> {
            if (newValue == openRadio) {
                settings.registrationModeProperty().set(AyakaleafSettings.REGISTRATION_OPEN);
            } else if (newValue == domainRadio) {
                settings.registrationModeProperty().set(AyakaleafSettings.REGISTRATION_DOMAIN_LIST);
            } else if (newValue == closedRadio) {
                settings.registrationModeProperty().set(AyakaleafSettings.REGISTRATION_CLOSED);
            }
        });

        HBox radios = new HBox(16, openRadio, domainRadio, closedRadio);
        radios.setAlignment(Pos.CENTER_LEFT);

        return card(title, radios, domainsField);
    }

    // ------------------------------------------------------------------
    // Pro feature cards
    // ------------------------------------------------------------------

    /// Builds the Git-Bridge sidecar card.
    private ComponentList buildGitBridgeCard(AyakaleafSettings settings) {
        HintPane hint = new HintPane(MessageDialogPane.MessageType.INFO);
        hint.setText(i18n("ayaka.settings.git_bridge.hint"));
        return card(toggle("ayaka.settings.git_bridge", settings.enableGitBridgeProperty()), hint);
    }

    /// Builds the AI assistant card with its credential fields and quota.
    private ComponentList buildAiCard(AyakaleafSettings settings) {
        return card(
                toggle("ayaka.settings.ai", settings.enableAiProperty()),
                fieldRow("ayaka.settings.ai.base_url", settings.aiBaseUrlProperty()),
                accessRow("ayaka.settings.ai.api_key", settings::getAiApiKey, settings::setAiApiKey, true),
                fieldRow("ayaka.settings.ai.model", settings.aiModelProperty()),
                fieldRow("ayaka.settings.ai.image_model", settings.aiImageModelProperty()),
                fieldRow("ayaka.settings.ai.pdf_model", settings.aiPdfModelProperty()),
                quotaRow(settings));
    }

    /// Builds the template gallery card.
    private ComponentList buildTemplatesCard(AyakaleafSettings settings) {
        return card(
                toggle("ayaka.settings.templates", settings.enableTemplateGalleryProperty()),
                fieldRow("ayaka.settings.templates.user_id", settings.templatesUserIdProperty()),
                fieldRow("ayaka.settings.templates.categories", settings.templateCategoriesProperty()));
    }

    // ------------------------------------------------------------------
    // AI Agent access via MCP (US6 / FR-024)
    // ------------------------------------------------------------------

    /// Builds the MCP card: the service toggle, the loopback port, the
    /// running status, the Bearer-token management, the one-click
    /// client-configuration copies and the default-project selector
    /// persisted to the logged-in user's namespace.
    ///
    /// Every setting change reconciles the running server through
    /// [McpHost.applyConfig], so flipping the toggle or committing a new
    /// port restarts the loopback endpoint in place without a launcher
    /// restart; the token survives restarts, so already-configured agents
    /// keep working.
    private ComponentList buildMcpCard(AyakaleafSettings settings) {
        Label title = new Label(i18n("ayaka.settings.mcp"));
        title.getStyleClass().add("bold-label");

        HintPane hint = new HintPane(MessageDialogPane.MessageType.INFO);
        hint.setText(i18n("ayaka.settings.mcp.hint"));

        Label status = new Label();
        JFXButton copyTokenButton = new JFXButton(i18n("ayaka.settings.mcp.token.copy"));
        JFXButton resetTokenButton = new JFXButton(i18n("ayaka.settings.mcp.token.reset"));
        JFXButton devecoButton = new JFXButton(i18n("ayaka.settings.mcp.client.deveco"));
        JFXButton claudeButton = new JFXButton(i18n("ayaka.settings.mcp.client.claude"));
        JFXButton zcodeButton = new JFXButton(i18n("ayaka.settings.mcp.client.zcode"));
        JFXButton genericButton = new JFXButton(i18n("ayaka.settings.mcp.client.generic"));

        // The status label and every token-dependent button refresh
        // together after each config reconciliation.
        Runnable updateStatus = () -> {
            if (McpHost.isRunning()) {
                status.setText(i18n("ayaka.settings.mcp.status.running",
                        McpClientConfig.launcherEndpoint()));
            } else if (McpHost.lastError() != null) {
                status.setText(i18n("ayaka.settings.mcp.status.error", McpHost.lastError()));
            } else {
                status.setText(i18n("ayaka.settings.mcp.status.stopped"));
            }
            boolean hasToken = McpHost.token() != null;
            copyTokenButton.setDisable(!hasToken);
            devecoButton.setDisable(!hasToken);
            claudeButton.setDisable(!hasToken);
            zcodeButton.setDisable(!hasToken);
            genericButton.setDisable(!hasToken);
        };

        JFXCheckBox enableToggle = new JFXCheckBox(i18n("ayaka.settings.mcp.enable"));
        enableToggle.selectedProperty().bindBidirectional(settings.mcpEnabledProperty());
        enableToggle.selectedProperty().addListener((observable, wasSelected, isSelected) -> {
            McpHost.applyConfig();
            updateStatus.run();
        });

        Label portLabel = new Label(i18n("ayaka.settings.mcp.port"));
        JFXTextField portField = new JFXTextField(String.valueOf(settings.getMcpPort()));
        portField.setOnAction(event -> applyMcpPort(settings, portField, updateStatus));
        portField.focusedProperty().addListener((observable, wasFocused, focused) -> {
            if (!focused) {
                applyMcpPort(settings, portField, updateStatus);
            }
        });
        HBox portRow = new HBox(8, portLabel, portField);
        portRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(portField, Priority.ALWAYS);

        copyTokenButton.getStyleClass().add("jfx-button-border");
        copyTokenButton.setOnAction(event -> {
            String token = McpHost.token();
            if (token != null) {
                FXUtils.copyText(token);
            }
        });

        resetTokenButton.getStyleClass().add("jfx-button-border");
        resetTokenButton.setOnAction(event -> Controllers.confirm(
                i18n("ayaka.settings.mcp.token.reset.confirm"),
                i18n("ayaka.settings.mcp.token.reset"),
                MessageDialogPane.MessageType.WARNING,
                () -> {
                    McpHost.resetToken();
                    updateStatus.run();
                }, null));

        HBox tokenRow = new HBox(8, copyTokenButton, resetTokenButton);
        tokenRow.setAlignment(Pos.CENTER_LEFT);

        for (JFXButton button : List.of(devecoButton, claudeButton, zcodeButton, genericButton)) {
            button.getStyleClass().add("jfx-button-border");
        }
        devecoButton.setOnAction(event -> copyClientConfig(McpClientConfig::devecoJson));
        claudeButton.setOnAction(event -> copyClientConfig(McpClientConfig::claudeCommand));
        zcodeButton.setOnAction(event -> copyClientConfig(McpClientConfig::zcodeJson));
        genericButton.setOnAction(event -> copyClientConfig(McpClientConfig::genericJson));

        HBox configRow = new HBox(8, devecoButton, claudeButton, zcodeButton, genericButton);
        configRow.setAlignment(Pos.CENTER_LEFT);

        ComboBox<OverleafWebClient.ProjectSummary> projectBox = new ComboBox<>();
        projectBox.setConverter(new StringConverter<OverleafWebClient.ProjectSummary>() {
            @Override
            public String toString(@Nullable OverleafWebClient.ProjectSummary project) {
                return project == null ? "" : project.name();
            }

            @Override
            public @Nullable OverleafWebClient.ProjectSummary fromString(String string) {
                return null;
            }
        });
        projectBox.valueProperty().addListener((observable, previous, project) -> {
            if (project != null) {
                persistMcpDefaultProject(project);
            }
        });
        JFXButton refreshButton = new JFXButton(i18n("ayaka.settings.mcp.default_project.refresh"));
        refreshButton.getStyleClass().add("jfx-button-border");
        refreshButton.setOnAction(event -> loadMcpProjects(projectBox));

        HBox projectRow = new HBox(8, projectBox, refreshButton);
        projectRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(projectBox, Priority.ALWAYS);

        HintPane projectHint = new HintPane(MessageDialogPane.MessageType.INFO);
        projectHint.setText(i18n("ayaka.settings.mcp.default_project.hint"));

        updateStatus.run();
        loadMcpProjects(projectBox);

        return card(title, hint, enableToggle, portRow, status,
                tokenRow, configRow, projectRow, projectHint);
    }

    /// Commits the MCP port field: parses the value, writes it to the
    /// settings and reconciles the running server when the port changed.
    private static void applyMcpPort(AyakaleafSettings settings, JFXTextField portField, Runnable updateStatus) {
        try {
            int port = Integer.parseInt(portField.getText().trim());
            if (port >= 1 && port <= 65535) {
                if (port != settings.getMcpPort()) {
                    settings.mcpPortProperty().set(port);
                    McpHost.applyConfig();
                }
                updateStatus.run();
            }
        } catch (NumberFormatException ignored) {
            // keep the last valid port; the field re-parses on the next edit
        }
    }

    /// Copies a client-configuration text built from the current Bearer
    /// token to the clipboard.
    private static void copyClientConfig(Function<String, String> builder) {
        String token = McpHost.token();
        if (token != null) {
            FXUtils.copyText(builder.apply(token));
        }
    }

    /// Persists the selected default project to the logged-in user's
    /// namespace; the MCP tools read it back when an agent omits
    /// `project_id` (FR-026).
    private static void persistMcpDefaultProject(OverleafWebClient.ProjectSummary project) {
        UserNamespace namespace = UserNamespaceManager.current();
        if (namespace == null) {
            return;
        }
        try {
            namespace.writeText(McpToolRegistry.DEFAULT_PROJECT_FILE, project.id());
        } catch (IOException e) {
            LOG.warning("[AyakaLeaf] failed to persist the MCP default project", e);
        }
    }

    /// Loads the logged-in user's project list into the default-project
    /// selector on the I/O scheduler — the service must be running and a
    /// local account logged in — and pre-selects the persisted default.
    private static void loadMcpProjects(ComboBox<OverleafWebClient.ProjectSummary> projectBox) {
        Schedulers.io().execute(() -> {
            try {
                UserNamespace namespace = UserNamespaceManager.current();
                if (namespace == null || !AyakaleafService.probe()) {
                    FXUtils.runInFX(projectBox.getItems()::clear);
                    return;
                }
                OverleafWebClient client = OverleafWebClient.forLocalUser(namespace.userName());
                List<OverleafWebClient.ProjectSummary> projects = client.listProjects();
                String defaultId = namespace.readText(McpToolRegistry.DEFAULT_PROJECT_FILE)
                        .map(String::trim)
                        .orElse("");
                FXUtils.runInFX(() -> {
                    projectBox.getItems().setAll(projects);
                    if (!defaultId.isEmpty()) {
                        for (OverleafWebClient.ProjectSummary project : projects) {
                            if (project.id().equals(defaultId)) {
                                projectBox.getSelectionModel().select(project);
                                break;
                            }
                        }
                    }
                });
            } catch (Exception e) {
                LOG.warning("[AyakaLeaf] failed to load the MCP default project list", e);
            }
        });
    }

    /// Builds the code-sync card covering GitHub, GitLab and Gitea; every
    /// provider additionally requires the Git-Bridge sidecar.
    private ComponentList buildSyncCard(AyakaleafSettings settings) {
        HintPane hint = new HintPane(MessageDialogPane.MessageType.WARNING);
        hint.setText(i18n("ayaka.settings.sync.requires_git_bridge"));
        return card(
                hint,
                providerGroup("ayaka.settings.sync.github", settings.enableGithubSyncProperty(),
                        settings.githubSyncUrlProperty(),
                        settings::getGithubClientId, settings::setGithubClientId,
                        settings::getGithubClientSecret, settings::setGithubClientSecret),
                providerGroup("ayaka.settings.sync.gitlab", settings.enableGitlabSyncProperty(),
                        settings.gitlabSyncUrlProperty(),
                        settings::getGitlabClientId, settings::setGitlabClientId,
                        settings::getGitlabClientSecret, settings::setGitlabClientSecret),
                providerGroup("ayaka.settings.sync.gitea", settings.enableGiteaSyncProperty(),
                        settings.giteaSyncUrlProperty(),
                        settings::getGiteaClientId, settings::setGiteaClientId,
                        settings::getGiteaClientSecret, settings::setGiteaClientSecret));
    }

    /// Builds the bibliography integration card covering Zotero and Mendeley.
    private ComponentList buildBibliographyCard(AyakaleafSettings settings) {
        JFXCheckBox zoteroToggle = toggle("ayaka.settings.zotero", settings.enableZoteroProperty());
        JFXCheckBox mendeleyToggle = toggle("ayaka.settings.mendeley", settings.enableMendeleyProperty());
        return card(
                new VBox(8, zoteroToggle,
                        accessRow("ayaka.settings.client_id", settings::getZoteroClientId, settings::setZoteroClientId, false),
                        accessRow("ayaka.settings.client_secret", settings::getZoteroClientSecret, settings::setZoteroClientSecret, true)),
                new VBox(8, mendeleyToggle,
                        accessRow("ayaka.settings.client_id", settings::getMendeleyClientId, settings::setMendeleyClientId, false),
                        accessRow("ayaka.settings.client_secret", settings::getMendeleyClientSecret, settings::setMendeleyClientSecret, true)));
    }

    /// Builds the registration-protection card covering reCAPTCHA and the
    /// leaked-password check.
    private ComponentList buildSecurityCard(AyakaleafSettings settings) {
        return card(
                new VBox(8,
                        toggle("ayaka.settings.recaptcha", settings.enableRecaptchaProperty()),
                        fieldRow("ayaka.settings.recaptcha.site_key", settings.recaptchaSiteKeyProperty()),
                        accessRow("ayaka.settings.recaptcha.secret_key", settings::getRecaptchaSecretKey, settings::setRecaptchaSecretKey, true)),
                toggle("ayaka.settings.hibp", settings.enableHibpProperty()));
    }

    /// Builds the branding card covering the application name, the
    /// navigation title and the header images.
    private ComponentList buildBrandingCard(AyakaleafSettings settings) {
        Label title = new Label(i18n("ayaka.settings.branding"));
        title.getStyleClass().add("bold-label");
        return card(
                title,
                fieldRow("ayaka.settings.branding.app_name", settings.appNameProperty()),
                fieldRow("ayaka.settings.branding.nav_title", settings.navTitleProperty()),
                fieldRow("ayaka.settings.branding.header_image_url", settings.headerImageUrlProperty()),
                fieldRow("ayaka.settings.branding.header_image_url_light", settings.headerImageUrlLightProperty()),
                fieldRow("ayaka.settings.branding.header_image_url_dark", settings.headerImageUrlDarkProperty()));
    }

    // ------------------------------------------------------------------
    // Advanced environment passthrough
    // ------------------------------------------------------------------

    /// Builds the advanced environment card: a multi-line editor whose
    /// lines travel verbatim (one `KEY=VALUE` per line) into the container.
    private ComponentList buildAdvancedEnvCard(AyakaleafSettings settings) {
        Label title = new Label(i18n("ayaka.settings.advanced_env"));
        title.getStyleClass().add("bold-label");

        HintPane hint = new HintPane(MessageDialogPane.MessageType.INFO);
        hint.setText(i18n("ayaka.settings.advanced_env.hint"));

        JFXTextArea area = new JFXTextArea(settings.getAdvancedEnv());
        area.setPrefRowCount(6);
        area.textProperty().bindBidirectional(settings.advancedEnvProperty());

        return card(title, hint, area);
    }

    // ------------------------------------------------------------------
    // Row factories
    // ------------------------------------------------------------------

    /// Wraps the nodes into a settings card.
    private static ComponentList card(Node... nodes) {
        ComponentList list = new ComponentList();
        list.getContent().addAll(nodes);
        return list;
    }

    /// Builds a feature toggle bound bidirectionally to its property.
    private static JFXCheckBox toggle(String titleKey, BooleanProperty property) {
        JFXCheckBox checkBox = new JFXCheckBox(i18n(titleKey));
        checkBox.selectedProperty().bindBidirectional(property);
        return checkBox;
    }

    /// Builds a labeled single-line text row bound bidirectionally to a
    /// persisted string property.
    private static HBox fieldRow(String titleKey, StringProperty property) {
        Label label = new Label(i18n(titleKey));
        JFXTextField field = new JFXTextField(property.get());
        field.textProperty().bindBidirectional(property);
        return labeledRow(label, field);
    }

    /// Builds a labeled row for a secret-store-backed value: the field is
    /// masked when requested and commits through the getter/setter pair
    /// only when it loses focus with a changed value, so the encrypted
    /// secrets file is rewritten once per edit instead of per keystroke.
    private static HBox accessRow(String titleKey, Supplier<String> getter, Consumer<String> setter, boolean masked) {
        Label label = new Label(i18n(titleKey));
        TextField field = masked ? new JFXPasswordField() : new JFXTextField();
        field.setText(getter.get());
        Runnable commit = () -> {
            String value = field.getText().trim();
            if (!Objects.equals(getter.get(), value)) {
                setter.accept(value);
            }
        };
        field.setOnAction(event -> commit.run());
        field.focusedProperty().addListener((observable, wasFocused, focused) -> {
            if (!focused) {
                commit.run();
            }
        });
        return labeledRow(label, field);
    }

    /// Builds the AI token quota row: an unsigned integer field writing
    /// `0` (server default) when emptied and keeping the last valid value
    /// while the field holds an unparsable number.
    private static HBox quotaRow(AyakaleafSettings settings) {
        Label label = new Label(i18n("ayaka.settings.ai.token_quota"));
        JFXTextField field = new JFXTextField(String.valueOf(settings.getAiTokenQuota()));
        field.textProperty().addListener((observable, oldValue, newValue) -> {
            String trimmed = newValue.trim();
            if (trimmed.isEmpty()) {
                settings.aiTokenQuotaProperty().set(0);
                return;
            }
            try {
                int quota = Integer.parseInt(trimmed);
                if (quota >= 0) {
                    settings.aiTokenQuotaProperty().set(quota);
                }
            } catch (NumberFormatException ignored) {
                // keep the last valid quota until the field parses again
            }
        });
        return labeledRow(label, field);
    }

    /// Assembles a label and its editor control into a full-width row.
    private static HBox labeledRow(Label label, TextInputControl field) {
        HBox row = new HBox(8, label, field);
        row.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(field, Priority.ALWAYS);
        return row;
    }

    /// Builds a code-sync provider group: the provider toggle, the optional
    /// sync URL override, the OAuth client id and the masked client secret.
    private static VBox providerGroup(String titleKey, BooleanProperty enabled, StringProperty url,
                                      Supplier<String> idGetter, Consumer<String> idSetter,
                                      Supplier<String> secretGetter, Consumer<String> secretSetter) {
        return new VBox(8,
                toggle(titleKey, enabled),
                fieldRow("ayaka.settings.sync.url", url),
                accessRow("ayaka.settings.sync.client_id", idGetter, idSetter, false),
                accessRow("ayaka.settings.sync.client_secret", secretGetter, secretSetter, true));
    }
}
