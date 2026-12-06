// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ui.ayaka;

import com.jfoenix.controls.JFXButton;
import com.jfoenix.controls.JFXDialogLayout;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.bluesilveemperor.hmcl.ayakaleaf.container.NoEngineException;
import org.bluesilveemperor.hmcl.ayakaleaf.envcheck.CheckItem;
import org.bluesilveemperor.hmcl.ayakaleaf.envcheck.EnvironmentCheckService;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafException;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafService;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafStatus;
import org.bluesilveemperor.hmcl.ayakaleaf.service.CancelToken;
import org.bluesilveemperor.hmcl.ayakaleaf.service.ContainerInfo;
import org.bluesilveemperor.hmcl.setting.SettingsManager;
import org.bluesilveemperor.hmcl.task.Schedulers;
import org.bluesilveemperor.hmcl.ui.Controllers;
import org.bluesilveemperor.hmcl.ui.FXUtils;
import org.bluesilveemperor.hmcl.ui.construct.ComponentList;
import org.bluesilveemperor.hmcl.ui.construct.DialogCloseEvent;
import org.bluesilveemperor.hmcl.ui.construct.HintPane;
import org.bluesilveemperor.hmcl.ui.construct.MessageDialogPane;
import org.bluesilveemperor.hmcl.ui.construct.SpinnerPane;
import org.bluesilveemperor.hmcl.ui.decorator.DecoratorPage;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.CancellationException;

import static org.bluesilveemperor.hmcl.util.i18n.I18n.i18n;
import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The AyakaLeaf service dashboard, shown as the launcher home content.
///
/// Before the first deployment the page shows the deployment guide card:
/// a short explanation of what deploying does, the offline `runtime.7z`
/// download hint, a start button and a cancel button. While deploying, the
/// localized step progress reported by [AyakaleafService#deploy] is streamed
/// into the card; a missing container engine surfaces the platform
/// installation guidance instead of a blank failure.
///
/// Once deployed, the card is replaced by the service dashboard: the
/// six-state status banner driven by [AyakaleafStatus], start/stop controls
/// with streamed progress, a refreshable container list with per-container
/// log viewers. Status transitions fired on the service worker thread are
/// marshaled back onto the JavaFX application thread through the status
/// event.
@NotNullByDefault
public class ServicePage extends SpinnerPane implements DecoratorPage {

    /// The navigation-bar state supplied by this page.
    private final ReadOnlyObjectWrapper<State> state =
            new ReadOnlyObjectWrapper<>(new State(i18n("ayaka.service"), null, false, false, false));

    /// The page content column.
    private final VBox content;

    /// The deployment guide card, visible while the service stack is not deployed.
    private final ComponentList deployCard;

    /// The service dashboard card, visible once the service stack is deployed.
    private final ComponentList serviceCard;

    /// The step progress line of the deployment run, visible only while deploying.
    private HintPane progressHint;

    /// The failure line of the deployment run, visible after a failed or cancelled run.
    private HintPane errorHint;

    /// The button starting the deployment.
    private JFXButton deployButton;

    /// The button cancelling the running deployment.
    private JFXButton cancelButton;

    /// The cancellation token of the running deployment, `null` while idle.
    private @Nullable CancelToken runningDeploy;

    /// The six-state status banner of the service dashboard.
    private HintPane statusHint;

    /// The step progress line of a start/stop run.
    private HintPane serviceProgressHint;

    /// The failure line of a start/stop run.
    private HintPane serviceErrorHint;

    /// The button starting the service stack.
    private JFXButton startButton;

    /// The button stopping the service stack.
    private JFXButton stopButton;

    /// The button refreshing the container list.
    private JFXButton refreshButton;

    /// The button opening the embedded workbench window.
    private JFXButton workbenchButton;

    /// The button cancelling a running start; only visible while starting.
    private JFXButton serviceCancelButton;

    /// The container rows of the dashboard.
    private final VBox containerList;

    /// The hint shown while no service container is listed.
    private final HintPane emptyContainersHint;

    /// Whether a start or stop run is in flight, guarding the action buttons.
    private boolean serviceBusy;

    /// Whether an environment gate check is in flight, guarding the deploy
    /// and start buttons against duplicate gates.
    private boolean envGateBusy;

    /// The cancellation token of the running start, `null` while idle.
    private @Nullable CancelToken runningStart;

    /// Creates the service dashboard.
    public ServicePage() {
        content = new VBox();
        content.getStyleClass().add("spinner-pane-content");
        ScrollPane scrollPane = new ScrollPane(content);
        scrollPane.setFitToWidth(true);
        FXUtils.smoothScrolling(scrollPane);
        setContent(scrollPane);

        deployCard = buildDeployCard();
        serviceCard = buildServiceCard();
        containerList = new VBox();
        emptyContainersHint = new HintPane(MessageDialogPane.MessageType.INFO);
        emptyContainersHint.setText(i18n("ayaka.service.no_containers"));
        emptyContainersHint.setVisible(false);
        emptyContainersHint.setManaged(false);
        serviceCard.getContent().addAll(containerList, emptyContainersHint);
        content.getChildren().addAll(deployCard, serviceCard);

        refreshCards();
        // The deployed flag is flipped by the service on its worker thread;
        // marshal the card switch back onto the FX application thread.
        SettingsManager.ayakaleafSettings().deployedProperty().addListener((observable, oldValue, newValue) ->
                FXUtils.runInFX(this::refreshCards));
        // Status transitions fire on the service worker thread; refresh the
        // banner and the container list on the FX application thread.
        AyakaleafStatus.changedEvent().register(event ->
                FXUtils.runInFX(() -> {
                    refreshStatusCard();
                    refreshContainers();
                }));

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

    /// Builds the service dashboard card shown after a successful deployment.
    private ComponentList buildServiceCard() {
        statusHint = new HintPane(MessageDialogPane.MessageType.INFO);
        statusHint.setText(i18n("ayaka.status.stopped"));

        serviceProgressHint = new HintPane(MessageDialogPane.MessageType.INFO);
        serviceProgressHint.setVisible(false);
        serviceProgressHint.setManaged(false);

        serviceErrorHint = new HintPane(MessageDialogPane.MessageType.ERROR);
        serviceErrorHint.setVisible(false);
        serviceErrorHint.setManaged(false);

        startButton = new JFXButton(i18n("ayaka.service.start"));
        startButton.getStyleClass().add("jfx-button-raised");
        startButton.setOnAction(event -> startService());

        stopButton = new JFXButton(i18n("ayaka.service.stop"));
        stopButton.getStyleClass().add("jfx-button-border");
        stopButton.setOnAction(event -> stopService());

        serviceCancelButton = new JFXButton(i18n("button.cancel"));
        serviceCancelButton.getStyleClass().add("jfx-button-border");
        serviceCancelButton.setVisible(false);
        serviceCancelButton.setManaged(false);
        serviceCancelButton.setOnAction(event -> cancelStart());

        refreshButton = new JFXButton(i18n("ayaka.service.refresh"));
        refreshButton.getStyleClass().add("jfx-button-border");
        refreshButton.setOnAction(event -> refreshContainers());

        workbenchButton = new JFXButton(i18n("ayaka.workbench.open"));
        workbenchButton.getStyleClass().add("jfx-button-raised");
        workbenchButton.setOnAction(event -> WorkbenchWindow.open());

        HBox actions = new HBox(8, startButton, stopButton, serviceCancelButton, refreshButton, workbenchButton);
        actions.setAlignment(Pos.CENTER_LEFT);

        ComponentList card = new ComponentList();
        card.getContent().addAll(statusHint, serviceProgressHint, serviceErrorHint, actions);
        return card;
    }

    /// Switches between the guide card and the service dashboard.
    private void refreshCards() {
        boolean deployed = SettingsManager.ayakaleafSettings().isDeployed();
        deployCard.setVisible(!deployed);
        deployCard.setManaged(!deployed);
        serviceCard.setVisible(deployed);
        serviceCard.setManaged(deployed);
        if (deployed) {
            refreshStatusCard();
            refreshContainers();
        }
    }

    // ------------------------------------------------------------------
    // Deployment
    // ------------------------------------------------------------------

    /// Starts the deployment after the environment gate (FR-041) let it pass.
    private void startDeploy() {
        if (runningDeploy != null) {
            return;
        }
        runEnvGate(this::beginDeploy, errorHint);
    }

    /// Runs the deployment on the I/O scheduler and streams progress into the card.
    private void beginDeploy() {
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
    ///        dashboard already reports success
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

    /// Runs the environment gate before a deploy or start (FR-041): the
    /// persisted passed marker fast-passes without re-probing (FR-040);
    /// otherwise every engine check runs on the I/O scheduler and the
    /// operation proceeds only when at least one engine is available. A
    /// not-ready environment blocks the operation, surfaces the failure in
    /// the given hint line and guides the user to the self-check page.
    ///
    /// @param onReady the operation to run once the environment is ready
    /// @param failureHint the hint line receiving the not-ready message
    private void runEnvGate(Runnable onReady, HintPane failureHint) {
        if (envGateBusy) {
            return;
        }
        if (EnvironmentCheckService.lastCheckPassed()) {
            onReady.run();
            return;
        }
        envGateBusy = true;
        Schedulers.io().execute(() -> {
            List<CheckItem> items = EnvironmentCheckService.checkAll();
            boolean ready = EnvironmentCheckService.allAvailable(items);
            if (ready) {
                EnvironmentCheckService.markPassed();
            }
            FXUtils.runInFX(() -> {
                envGateBusy = false;
                if (ready) {
                    onReady.run();
                    return;
                }
                failureHint.setText(i18n("ayaka.envcheck.blocked"));
                failureHint.setVisible(true);
                failureHint.setManaged(true);
                Controllers.dialog(i18n("ayaka.envcheck.not_ready"), i18n("ayaka.envcheck.title"),
                        MessageDialogPane.MessageType.WARNING,
                        () -> Controllers.navigate(Controllers.getEnvironmentPage()));
            });
        });
    }

    // ------------------------------------------------------------------
    // Service dashboard
    // ------------------------------------------------------------------

    /// Maps a lifecycle status to its banner message type.
    private static MessageDialogPane.MessageType messageTypeOf(AyakaleafStatus status) {
        return switch (status) {
            case RUNNING -> MessageDialogPane.MessageType.SUCCESS;
            case STARTING, STOPPING -> MessageDialogPane.MessageType.INFO;
            case ERROR -> MessageDialogPane.MessageType.ERROR;
            case NOT_DEPLOYED, STOPPED -> MessageDialogPane.MessageType.WARNING;
        };
    }

    /// Maps a lifecycle status to its localized banner text.
    private static String statusTextOf(AyakaleafStatus status) {
        return switch (status) {
            case NOT_DEPLOYED -> i18n("ayaka.status.not_deployed");
            case STOPPED -> i18n("ayaka.status.stopped");
            case STARTING -> i18n("ayaka.status.starting");
            case RUNNING -> i18n("ayaka.status.running");
            case STOPPING -> i18n("ayaka.status.stopping");
            case ERROR -> i18n("ayaka.status.error");
        };
    }

    /// Refreshes the status banner and the start/stop button states from the
    /// current lifecycle status.
    ///
    /// The banner's icon and style class are fixed at [HintPane]
    /// construction, so the pane is rebuilt in place on every refresh.
    private void refreshStatusCard() {
        AyakaleafStatus status = AyakaleafStatus.current();
        HintPane banner = new HintPane(messageTypeOf(status));
        banner.setText(statusTextOf(status));
        int bannerIndex = serviceCard.getContent().indexOf(statusHint);
        serviceCard.getContent().set(bannerIndex, banner);
        statusHint = banner;

        boolean transientRun = status.isTransient() || serviceBusy;
        startButton.setDisable(transientRun || status == AyakaleafStatus.RUNNING);
        stopButton.setDisable(transientRun || status == AyakaleafStatus.NOT_DEPLOYED || status == AyakaleafStatus.STOPPED);

        boolean showCancel = status == AyakaleafStatus.STARTING && serviceBusy;
        serviceCancelButton.setVisible(showCancel);
        serviceCancelButton.setManaged(showCancel);
    }

    /// Starts the service stack after the environment gate (FR-041) let it pass.
    private void startService() {
        if (serviceBusy) {
            return;
        }
        runEnvGate(this::beginStartService, serviceErrorHint);
    }

    /// Runs the service-stack start on the I/O scheduler and streams
    /// progress into the dashboard.
    private void beginStartService() {
        CancelToken cancelToken = new CancelToken();
        runningStart = cancelToken;
        serviceBusy = true;
        serviceErrorHint.setVisible(false);
        serviceErrorHint.setManaged(false);
        serviceProgressHint.setVisible(true);
        serviceProgressHint.setManaged(true);
        serviceProgressHint.setText(i18n("ayaka.start.step.ensure_resources"));
        refreshStatusCard();

        Schedulers.io().execute(() -> {
            try {
                AyakaleafService.start(message -> FXUtils.runInFX(() -> serviceProgressHint.setText(message)), cancelToken);
                FXUtils.runInFX(() -> finishService(""));
            } catch (CancellationException cancelled) {
                LOG.info("AyakaLeaf start cancelled by user");
                FXUtils.runInFX(() -> finishService(i18n("ayaka.service.cancelled")));
            } catch (NoEngineException | AyakaleafException failure) {
                LOG.warning("AyakaLeaf start failed", failure);
                FXUtils.runInFX(() -> finishService(i18n("ayaka.service.start_failed") + "\n\n" + failure.getMessage()));
            } catch (RuntimeException unexpected) {
                LOG.error("Unexpected error during AyakaLeaf start", unexpected);
                FXUtils.runInFX(() -> finishService(i18n("ayaka.service.start_failed") + "\n\n" + unexpected));
            }
        });
    }

    /// Requests cancellation of the running start.
    private void cancelStart() {
        CancelToken token = runningStart;
        if (token != null) {
            token.cancel();
        }
    }

    /// Stops the service stack on the I/O scheduler and streams progress
    /// into the dashboard.
    private void stopService() {
        if (serviceBusy) {
            return;
        }

        serviceBusy = true;
        serviceErrorHint.setVisible(false);
        serviceErrorHint.setManaged(false);
        serviceProgressHint.setVisible(true);
        serviceProgressHint.setManaged(true);
        serviceProgressHint.setText(i18n("ayaka.stop.step.stopping"));
        refreshStatusCard();

        Schedulers.io().execute(() -> {
            try {
                AyakaleafService.stop(message -> FXUtils.runInFX(() -> serviceProgressHint.setText(message)));
                FXUtils.runInFX(() -> finishService(""));
            } catch (NoEngineException | AyakaleafException failure) {
                LOG.warning("AyakaLeaf stop failed", failure);
                FXUtils.runInFX(() -> finishService(i18n("ayaka.service.stop_failed") + "\n\n" + failure.getMessage()));
            } catch (RuntimeException unexpected) {
                LOG.error("Unexpected error during AyakaLeaf stop", unexpected);
                FXUtils.runInFX(() -> finishService(i18n("ayaka.service.stop_failed") + "\n\n" + unexpected));
            }
        });
    }

    /// Restores the dashboard after a finished (successful, failed or
    /// cancelled) start/stop run.
    ///
    /// @param statusText the localized outcome text; empty when the status
    ///        banner already reports the outcome
    private void finishService(String statusText) {
        serviceBusy = false;
        runningStart = null;
        serviceProgressHint.setVisible(false);
        serviceProgressHint.setManaged(false);
        if (statusText.isEmpty()) {
            serviceErrorHint.setVisible(false);
            serviceErrorHint.setManaged(false);
        } else {
            serviceErrorHint.setText(statusText);
            serviceErrorHint.setVisible(true);
            serviceErrorHint.setManaged(true);
        }
        refreshStatusCard();
        refreshContainers();
    }

    /// Reloads the container list on the I/O scheduler and rebuilds the rows.
    private void refreshContainers() {
        Schedulers.io().execute(() -> {
            List<ContainerInfo> containers;
            try {
                containers = AyakaleafService.listContainers();
            } catch (NoEngineException missingEngine) {
                LOG.warning("AyakaLeaf container listing failed: " + missingEngine.getMessage());
                containers = List.of();
            }
            List<ContainerInfo> result = containers;
            FXUtils.runInFX(() -> updateContainerRows(result));
        });
    }

    /// Replaces the container rows from a fresh listing.
    private void updateContainerRows(List<ContainerInfo> containers) {
        containerList.getChildren().clear();
        boolean empty = containers.isEmpty();
        emptyContainersHint.setVisible(empty);
        emptyContainersHint.setManaged(empty);
        for (ContainerInfo container : containers) {
            containerList.getChildren().add(buildContainerRow(container));
        }
    }

    /// Builds a single container row: name, image and engine status on the
    /// left, the log viewer button on the right.
    private HBox buildContainerRow(ContainerInfo container) {
        Label nameLabel = new Label(container.name());
        nameLabel.getStyleClass().add("bold-label");

        Label imageLabel = new Label(container.image());
        imageLabel.getStyleClass().add("secondary-label");

        Label statusLabel = new Label(container.status());
        statusLabel.getStyleClass().add("secondary-label");

        VBox labels = new VBox(2, nameLabel, new HBox(8, imageLabel, statusLabel));
        HBox.setHgrow(labels, Priority.ALWAYS);

        JFXButton logsButton = new JFXButton(i18n("ayaka.service.logs"));
        logsButton.getStyleClass().add("jfx-button-border");
        logsButton.setOnAction(event -> showLogs(container.name()));

        HBox row = new HBox(8, labels, logsButton);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    /// Fetches the container log on the I/O scheduler and shows it in a
    /// scrollable dialog.
    private void showLogs(String container) {
        refreshButton.setDisable(true);
        Schedulers.io().execute(() -> {
            String logs = AyakaleafService.getLogs(container, 300);
            FXUtils.runInFX(() -> {
                refreshButton.setDisable(false);

                TextArea textArea = new TextArea(logs);
                textArea.setEditable(false);
                textArea.setWrapText(true);
                textArea.setPrefHeight(400);

                JFXDialogLayout layout = new JFXDialogLayout();
                layout.setHeading(new Label(i18n("ayaka.service.logs_title", container)));
                layout.setBody(textArea);
                JFXButton okButton = new JFXButton(i18n("button.ok"));
                okButton.getStyleClass().add("dialog-accept");
                okButton.setOnAction(event -> layout.fireEvent(new DialogCloseEvent()));
                layout.setActions(okButton);
                FXUtils.onEscPressed(layout, () -> layout.fireEvent(new DialogCloseEvent()));
                Controllers.dialog(layout);
            });
        });
    }

    @Override
    public ReadOnlyObjectProperty<State> stateProperty() {
        return state.getReadOnlyProperty();
    }
}
