// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ui.ayaka;

import com.jfoenix.controls.JFXButton;
import com.jfoenix.controls.JFXCheckBox;
import com.jfoenix.controls.JFXTextField;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.bluesilveemperor.hmcl.ayakaleaf.collab.EasyTierManager;
import org.bluesilveemperor.hmcl.ayakaleaf.collab.InviteCode;
import org.bluesilveemperor.hmcl.ayakaleaf.service.CancelToken;
import org.bluesilveemperor.hmcl.setting.AyakaleafSettings;
import org.bluesilveemperor.hmcl.setting.SettingsManager;
import org.bluesilveemperor.hmcl.task.Schedulers;
import org.bluesilveemperor.hmcl.ui.FXUtils;
import org.bluesilveemperor.hmcl.ui.construct.ComponentList;
import org.bluesilveemperor.hmcl.ui.construct.HintPane;
import org.bluesilveemperor.hmcl.ui.construct.MessageDialogPane;
import org.bluesilveemperor.hmcl.ui.construct.SpinnerPane;
import org.bluesilveemperor.hmcl.ui.decorator.DecoratorPage;
import org.jetbrains.annotations.NotNullByDefault;

import static org.bluesilveemperor.hmcl.util.i18n.I18n.i18n;

/// The remote collaboration page (US13): the host card opens the local
/// service as an EasyTier virtual network and shows the generated invite
/// code, the guest card joins the host's network with a pasted code and
/// exposes the forwarded workbench entry, and the status card lists the
/// connected public nodes and network members.
///
/// The advanced card holds the hide-IP switch and the custom relay nodes,
/// both persisted through [AyakaleafSettings] and applied to the next
/// session start. All session operations run on the I/O scheduler; the
/// page refreshes itself from the manager's change callbacks marshalled
/// back onto the JavaFX application thread.
@NotNullByDefault
public class CollabPage extends SpinnerPane implements DecoratorPage {

    /// The navigation-bar state supplied by this page.
    private final ReadOnlyObjectWrapper<State> state =
            new ReadOnlyObjectWrapper<>(new State(i18n("ayaka.collab"), null, false, false, false));

    /// The page content column.
    private final VBox content;

    /// The host card's invite-code display.
    private Label hostCodeLabel;

    /// The button starting the host session.
    private JFXButton hostStartButton;

    /// The button stopping the running host session.
    private JFXButton hostStopButton;

    /// The guest card's invite-code input.
    private JFXTextField guestCodeField;

    /// The button joining the host session.
    private JFXButton guestJoinButton;

    /// The button stopping the joined guest session.
    private JFXButton guestStopButton;

    /// The button opening the forwarded host workbench in a browser.
    private JFXButton guestOpenButton;

    /// The list of workbench languages reachable through the guest forwards.
    private Label guestLanguagesLabel;

    /// The shared session status line.
    private HintPane statusHint;

    /// The connected public node count line.
    private Label nodesLabel;

    /// The rows of the other network members.
    private VBox memberRows;

    /// Creates the remote collaboration page.
    public CollabPage() {
        content = new VBox();
        content.getStyleClass().add("spinner-pane-content");
        ScrollPane scrollPane = new ScrollPane(content);
        scrollPane.setFitToWidth(true);
        FXUtils.smoothScrolling(scrollPane);
        setContent(scrollPane);

        content.getChildren().addAll(
                buildHostCard(),
                buildGuestCard(),
                buildAdvancedCard(),
                buildStatusCard());

        EasyTierManager.addChangeListener(() -> FXUtils.runInFX(this::refreshView));
        refreshView();
        hideSpinner();
    }

    @Override
    public ReadOnlyObjectProperty<State> stateProperty() {
        return state.getReadOnlyProperty();
    }

    // ------------------------------------------------------------------
    // Cards
    // ------------------------------------------------------------------

    /// Builds the host card: the session explanation, the generated invite
    /// code with its copy action, and the start/stop actions.
    private ComponentList buildHostCard() {
        Label title = new Label(i18n("ayaka.collab.host.title"));
        title.getStyleClass().add("bold-label");

        HintPane hint = new HintPane(MessageDialogPane.MessageType.WARNING);
        hint.setText(i18n("ayaka.collab.host.hint"));

        hostCodeLabel = new Label(i18n("ayaka.collab.host.code.none"));
        hostCodeLabel.getStyleClass().add("bold-label");

        JFXButton copyButton = new JFXButton(i18n("ayaka.collab.copy"));
        copyButton.getStyleClass().add("jfx-button-border");
        copyButton.setOnAction(event -> copyInviteCode());

        Label codeCaption = new Label(i18n("ayaka.collab.host.code"));
        HBox codeRow = new HBox(8, codeCaption, hostCodeLabel, copyButton);
        codeRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(hostCodeLabel, Priority.ALWAYS);

        hostStartButton = new JFXButton(i18n("ayaka.collab.host.start"));
        hostStartButton.getStyleClass().add("jfx-button-raised");
        hostStartButton.setOnAction(event -> startHost());

        hostStopButton = new JFXButton(i18n("ayaka.collab.stop"));
        hostStopButton.getStyleClass().add("jfx-button-border");
        hostStopButton.setOnAction(event -> stopSession());

        HBox actions = new HBox(8, hostStartButton, hostStopButton);
        actions.setAlignment(Pos.CENTER_LEFT);

        ComponentList card = new ComponentList();
        card.getContent().addAll(title, hint, codeRow, actions);
        return card;
    }

    /// Builds the guest card: the invite-code input, the join/stop actions
    /// and the forwarded workbench entry once the session is ready.
    private ComponentList buildGuestCard() {
        Label title = new Label(i18n("ayaka.collab.guest.title"));
        title.getStyleClass().add("bold-label");

        HintPane hint = new HintPane(MessageDialogPane.MessageType.INFO);
        hint.setText(i18n("ayaka.collab.guest.hint"));

        guestCodeField = new JFXTextField();
        guestCodeField.setPromptText(i18n("ayaka.collab.guest.code_prompt"));
        guestCodeField.textProperty().addListener((observable, oldValue, newValue) -> refreshView());

        guestJoinButton = new JFXButton(i18n("ayaka.collab.guest.join"));
        guestJoinButton.getStyleClass().add("jfx-button-raised");
        guestJoinButton.setOnAction(event -> joinSession());

        guestStopButton = new JFXButton(i18n("ayaka.collab.stop"));
        guestStopButton.getStyleClass().add("jfx-button-border");
        guestStopButton.setOnAction(event -> stopSession());

        HBox joinRow = new HBox(8, guestCodeField, guestJoinButton, guestStopButton);
        joinRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(guestCodeField, Priority.ALWAYS);

        guestOpenButton = new JFXButton(i18n("ayaka.collab.guest.open"));
        guestOpenButton.getStyleClass().add("jfx-button-border");
        guestOpenButton.setOnAction(event -> openGuestWorkbench());

        guestLanguagesLabel = new Label();
        guestLanguagesLabel.setWrapText(true);
        guestLanguagesLabel.setVisible(false);
        guestLanguagesLabel.setManaged(false);

        ComponentList card = new ComponentList();
        card.getContent().addAll(title, hint, joinRow, guestOpenButton, guestLanguagesLabel);
        return card;
    }

    /// Builds the advanced card: the hide-IP switch and the custom relay
    /// nodes, both persisted and applied to the next session start.
    private ComponentList buildAdvancedCard() {
        Label title = new Label(i18n("ayaka.collab.advanced.title"));
        title.getStyleClass().add("bold-label");

        AyakaleafSettings settings = SettingsManager.ayakaleafSettings();

        JFXCheckBox hideIpToggle = new JFXCheckBox(i18n("ayaka.collab.hide_ip"));
        hideIpToggle.selectedProperty().bindBidirectional(settings.collabHideIpProperty());
        HintPane hideIpHint = new HintPane(MessageDialogPane.MessageType.INFO);
        hideIpHint.setText(i18n("ayaka.collab.hide_ip.hint"));

        Label nodesCaption = new Label(i18n("ayaka.collab.custom_nodes"));
        JFXTextField nodesField = new JFXTextField(settings.collabCustomNodesProperty().get());
        nodesField.textProperty().bindBidirectional(settings.collabCustomNodesProperty());
        HintPane nodesHint = new HintPane(MessageDialogPane.MessageType.INFO);
        nodesHint.setText(i18n("ayaka.collab.custom_nodes.hint"));

        HBox nodesRow = new HBox(8, nodesCaption, nodesField);
        nodesRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(nodesField, Priority.ALWAYS);

        ComponentList card = new ComponentList();
        card.getContent().addAll(title, hideIpToggle, hideIpHint, nodesRow, nodesHint);
        return card;
    }

    /// Builds the status card: the session status line, the connected
    /// public node count and the other network members.
    private ComponentList buildStatusCard() {
        Label title = new Label(i18n("ayaka.collab.status.title"));
        title.getStyleClass().add("bold-label");

        statusHint = new HintPane(MessageDialogPane.MessageType.INFO);
        statusHint.setText(i18n("ayaka.collab.status.idle"));

        nodesLabel = new Label();

        Label membersCaption = new Label(i18n("ayaka.collab.status.members"));
        membersCaption.getStyleClass().add("bold-label");
        memberRows = new VBox(4);

        ComponentList card = new ComponentList();
        card.getContent().addAll(title, statusHint, nodesLabel, membersCaption, memberRows);
        return card;
    }

    // ------------------------------------------------------------------
    // Session actions
    // ------------------------------------------------------------------

    /// Starts the host session on the I/O scheduler.
    private void startHost() {
        if (EasyTierManager.stage() == EasyTierManager.Stage.WORKING
                || EasyTierManager.stage() == EasyTierManager.Stage.READY) {
            return;
        }
        CancelToken cancelToken = new CancelToken();
        Schedulers.io().execute(() -> EasyTierManager.startHost(
                message -> FXUtils.runInFX(() -> statusHint.setText(message)), cancelToken));
    }

    /// Joins the host session with the entered invite code on the I/O scheduler.
    private void joinSession() {
        if (EasyTierManager.stage() == EasyTierManager.Stage.WORKING
                || EasyTierManager.stage() == EasyTierManager.Stage.READY) {
            return;
        }
        String code = guestCodeField.getText();
        if (InviteCode.find(code) == null) {
            statusHint.setText(i18n("ayaka.collab.error.bad_code"));
            return;
        }
        CancelToken cancelToken = new CancelToken();
        Schedulers.io().execute(() -> EasyTierManager.join(code,
                message -> FXUtils.runInFX(() -> statusHint.setText(message)), cancelToken));
    }

    /// Stops the running session on the I/O scheduler.
    private void stopSession() {
        Schedulers.io().execute(EasyTierManager::stop);
    }

    /// Copies the current invite code to the clipboard.
    private void copyInviteCode() {
        String code = EasyTierManager.inviteCode();
        if (!code.isEmpty()) {
            FXUtils.copyText(code);
        }
    }

    /// Opens the forwarded host workbench in the system browser.
    private void openGuestWorkbench() {
        String url = EasyTierManager.guestBaseUrl();
        if (url != null) {
            FXUtils.openLink(url);
        }
    }

    // ------------------------------------------------------------------
    // Refresh
    // ------------------------------------------------------------------

    /// Refreshes every card from the manager's current state; invoked on the
    /// JavaFX application thread through the change listener.
    private void refreshView() {
        EasyTierManager.Stage stage = EasyTierManager.stage();
        EasyTierManager.Role role = EasyTierManager.role();
        boolean busy = stage == EasyTierManager.Stage.WORKING;
        boolean active = busy || stage == EasyTierManager.Stage.READY;

        hostStartButton.setDisable(active);
        guestJoinButton.setDisable(active
                || InviteCode.find(guestCodeField.getText()) == null);
        hostStopButton.setDisable(!active || role != EasyTierManager.Role.HOST);
        guestStopButton.setDisable(!active || role != EasyTierManager.Role.GUEST);

        hostCodeLabel.setText(role == EasyTierManager.Role.HOST && !EasyTierManager.inviteCode().isEmpty()
                ? EasyTierManager.inviteCode()
                : i18n("ayaka.collab.host.code.none"));

        String status = EasyTierManager.statusText();
        statusHint.setText(status.isEmpty() ? i18n("ayaka.collab.status.idle") : status);

        int nodes = EasyTierManager.connectedNodes();
        nodesLabel.setText(nodes >= 0
                ? i18n("ayaka.collab.status.nodes", nodes)
                : i18n("ayaka.collab.status.nodes_unknown"));

        memberRows.getChildren().clear();
        for (EasyTierManager.MemberInfo member : EasyTierManager.members()) {
            memberRows.getChildren().add(new Label(formatMember(member)));
        }
        if (EasyTierManager.members().isEmpty()) {
            Label empty = new Label(i18n("ayaka.collab.status.empty"));
            empty.getStyleClass().add("secondary-label");
            memberRows.getChildren().add(empty);
        }

        boolean guestReady = role == EasyTierManager.Role.GUEST
                && stage == EasyTierManager.Stage.READY
                && EasyTierManager.guestBaseUrl() != null;
        guestOpenButton.setDisable(!guestReady);
        String languages = formatGuestLanguages();
        guestLanguagesLabel.setText(languages);
        guestLanguagesLabel.setVisible(guestReady && !languages.isEmpty());
        guestLanguagesLabel.setManaged(guestReady && !languages.isEmpty());
    }

    /// Formats one network member row.
    private static String formatMember(EasyTierManager.MemberInfo member) {
        String connection = i18n(member.direct()
                ? "ayaka.collab.status.member.direct"
                : "ayaka.collab.status.member.relay");
        String latency = Double.isNaN(member.latencyMillis())
                ? "—"
                : Math.round(member.latencyMillis()) + " ms";
        return member.hostname() + " · " + member.ipv4() + " · " + connection
                + " · " + latency + " · " + member.tunnel();
    }

    /// Formats the guest's reachable workbench languages, one per line.
    private static String formatGuestLanguages() {
        StringBuilder result = new StringBuilder();
        for (EasyTierManager.GuestLanguage language : EasyTierManager.guestLanguages()) {
            if (result.length() > 0) {
                result.append(System.lineSeparator());
            }
            result.append(language.name()).append(" (").append(language.code())
                    .append("): http://localhost:").append(language.localPort());
        }
        return result.toString();
    }
}
