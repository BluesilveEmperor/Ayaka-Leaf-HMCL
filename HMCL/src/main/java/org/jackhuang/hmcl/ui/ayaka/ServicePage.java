// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.ui.ayaka;

import com.jfoenix.controls.JFXButton;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.geometry.Pos;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import org.jackhuang.hmcl.ayakaleaf.container.NoEngineException;
import org.jackhuang.hmcl.ayakaleaf.service.AyakaleafException;
import org.jackhuang.hmcl.ayakaleaf.service.AyakaleafService;
import org.jackhuang.hmcl.ayakaleaf.service.CancelToken;
import org.jackhuang.hmcl.setting.SettingsManager;
import org.jackhuang.hmcl.task.Schedulers;
import org.jackhuang.hmcl.ui.FXUtils;
import org.jackhuang.hmcl.ui.construct.ComponentList;
import org.jackhuang.hmcl.ui.construct.HintPane;
import org.jackhuang.hmcl.ui.construct.MessageDialogPane;
import org.jackhuang.hmcl.ui.construct.SpinnerPane;
import org.jackhuang.hmcl.ui.decorator.DecoratorPage;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.CancellationException;

import static org.jackhuang.hmcl.util.i18n.I18n.i18n;
import static org.jackhuang.hmcl.util.logging.Logger.LOG;

/// The AyakaLeaf service dashboard, shown as the launcher home content.
///
/// Before the first deployment the page shows the deployment guide card:
/// a short explanation of what deploying does, the offline `runtime.7z`
/// download hint, a start button and a cancel button. While deploying, the
/// localized step progress reported by [AyakaleafService#deploy] is streamed
/// into the card; a missing container engine surfaces the platform
/// installation guidance instead of a blank failure.
///
/// Once deployed, the card is replaced by a placeholder that the full
/// service dashboard (status card, start/stop controls, container list and
/// log viewer) will take over in later user stories.
@NotNullByDefault
public class ServicePage extends SpinnerPane implements DecoratorPage {

    /// The navigation-bar state supplied by this page.
    private final ReadOnlyObjectWrapper<State> state =
            new ReadOnlyObjectWrapper<>(new State(i18n("ayaka.service"), null, false, false, false));

    /// The page content column.
    private final VBox content;

    /// The deployment guide card, visible while the service stack is not deployed.
    private final ComponentList deployCard;

    /// The placeholder card, visible once the service stack is deployed.
    private final ComponentList deployedCard;

    /// The step progress line, visible only while a deployment is running.
    private HintPane progressHint;

    /// The failure line, visible after a failed or cancelled deployment run.
    private HintPane errorHint;

    /// The button starting the deployment.
    private JFXButton deployButton;

    /// The button cancelling the running deployment.
    private JFXButton cancelButton;

    /// The cancellation token of the running deployment, `null` while idle.
    private @Nullable CancelToken runningDeploy;

    /// Creates the service dashboard.
    public ServicePage() {
        content = new VBox();
        content.getStyleClass().add("spinner-pane-content");
        ScrollPane scrollPane = new ScrollPane(content);
        scrollPane.setFitToWidth(true);
        FXUtils.smoothScrolling(scrollPane);
        setContent(scrollPane);

        deployCard = buildDeployCard();
        deployedCard = buildDeployedCard();
        content.getChildren().addAll(deployCard, deployedCard);

        refreshCards();
        // The deployed flag is flipped by the service on its worker thread;
        // marshal the card switch back onto the FX application thread.
        SettingsManager.ayakaleafSettings().deployedProperty().addListener((observable, oldValue, newValue) ->
                FXUtils.runInFX(this::refreshCards));

        hideSpinner();
    }

    /// Builds the deployment guide card.
    private ComponentList buildDeployCard() {
        HintPane guideHint = new HintPane(MessageDialogPane.MessageType.INFO);
        guideHint.setText(i18n("ayaka.deploy.guide"));

        HintPane runtimeHint = new HintPane(MessageDialogPane.MessageType.WARNING);
        runtimeHint.setText(i18n("ayaka.deploy.runtime_hint"));

        progressHint = new HintPane(MessageDialogPane.MessageType.INFO);
        progressHint.setVisible(false);
        progressHint.setManaged(false);

        errorHint = new HintPane(MessageDialogPane.MessageType.ERROR);
        errorHint.setVisible(false);
        errorHint.setManaged(false);

        deployButton = new JFXButton(i18n("ayaka.deploy.start"));
        deployButton.getStyleClass().add("jfx-button-raised");
        deployButton.setOnAction(event -> startDeploy());

        cancelButton = new JFXButton(i18n("button.cancel"));
        cancelButton.getStyleClass().add("jfx-button-border");
        cancelButton.setVisible(false);
        cancelButton.setManaged(false);
        cancelButton.setOnAction(event -> cancelDeploy());

        HBox actions = new HBox(8, deployButton, cancelButton);
        actions.setAlignment(Pos.CENTER_LEFT);

        ComponentList card = new ComponentList();
        card.getContent().addAll(guideHint, runtimeHint, progressHint, errorHint, actions);
        return card;
    }

    /// Builds the placeholder card shown after a successful deployment.
    private ComponentList buildDeployedCard() {
        HintPane deployedHint = new HintPane(MessageDialogPane.MessageType.SUCCESS);
        deployedHint.setText(i18n("ayaka.deploy.deployed"));

        ComponentList card = new ComponentList();
        card.getContent().add(deployedHint);
        return card;
    }

    /// Switches between the guide card and the deployed placeholder.
    private void refreshCards() {
        boolean deployed = SettingsManager.ayakaleafSettings().isDeployed();
        deployCard.setVisible(!deployed);
        deployCard.setManaged(!deployed);
        deployedCard.setVisible(deployed);
        deployedCard.setManaged(deployed);
    }

    /// Starts the deployment on the I/O scheduler and streams progress into the card.
    private void startDeploy() {
        if (runningDeploy != null) {
            return;
        }

        CancelToken cancelToken = new CancelToken();
        runningDeploy = cancelToken;
        deployButton.setDisable(true);
        cancelButton.setVisible(true);
        cancelButton.setManaged(true);
        errorHint.setVisible(false);
        errorHint.setManaged(false);
        progressHint.setVisible(true);
        progressHint.setManaged(true);
        progressHint.setText(i18n("ayaka.deploy.step.check_engine"));

        Schedulers.io().execute(() -> {
            try {
                AyakaleafService.deploy(message -> FXUtils.runInFX(() -> progressHint.setText(message)), cancelToken);
                // Success: the deployed listener switches the cards; reset the run state.
                FXUtils.runInFX(() -> finishDeploy(""));
            } catch (CancellationException cancelled) {
                LOG.info("AyakaLeaf deployment cancelled by user");
                FXUtils.runInFX(() -> finishDeploy(i18n("ayaka.deploy.cancelled")));
            } catch (NoEngineException | AyakaleafException failure) {
                LOG.warning("AyakaLeaf deployment failed", failure);
                FXUtils.runInFX(() -> finishDeploy(i18n("ayaka.deploy.failed") + "\n\n" + failure.getMessage()));
            } catch (RuntimeException unexpected) {
                LOG.error("Unexpected error during AyakaLeaf deployment", unexpected);
                FXUtils.runInFX(() -> finishDeploy(i18n("ayaka.deploy.failed") + "\n\n" + unexpected));
            }
        });
    }

    /// Requests cancellation of the running deployment.
    private void cancelDeploy() {
        CancelToken token = runningDeploy;
        if (token != null) {
            token.cancel();
        }
    }

    /// Restores the card after a finished (successful, failed or cancelled) run.
    ///
    /// @param statusText the localized outcome text; empty when the deployed
    ///        placeholder already reports success
    private void finishDeploy(String statusText) {
        runningDeploy = null;
        deployButton.setDisable(false);
        cancelButton.setVisible(false);
        cancelButton.setManaged(false);
        progressHint.setVisible(false);
        progressHint.setManaged(false);
        if (statusText.isEmpty()) {
            errorHint.setVisible(false);
            errorHint.setManaged(false);
        } else {
            errorHint.setText(statusText);
            errorHint.setVisible(true);
            errorHint.setManaged(true);
        }
    }

    @Override
    public ReadOnlyObjectProperty<State> stateProperty() {
        return state.getReadOnlyProperty();
    }
}
