// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ui.ayaka;

import com.jfoenix.controls.JFXButton;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import org.bluesilveemperor.hmcl.ayaka.LocalAccounts;
import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccountException;
import org.bluesilveemperor.hmcl.ayakaleaf.localuser.LocalUser;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafStatus;
import org.bluesilveemperor.hmcl.ayakaleaf.sync.FolderSyncService;
import org.bluesilveemperor.hmcl.ayakaleaf.sync.SyncBinding;
import org.bluesilveemperor.hmcl.ayakaleaf.web.OverleafWebClient;
import org.bluesilveemperor.hmcl.ayakaleaf.web.OverleafWebException;
import org.bluesilveemperor.hmcl.task.Schedulers;
import org.bluesilveemperor.hmcl.ui.Controllers;
import org.bluesilveemperor.hmcl.ui.FXUtils;
import org.bluesilveemperor.hmcl.ui.construct.ComponentList;
import org.bluesilveemperor.hmcl.ui.construct.HintPane;
import org.bluesilveemperor.hmcl.ui.construct.MessageDialogPane.MessageType;
import org.bluesilveemperor.hmcl.ui.construct.SpinnerPane;
import org.bluesilveemperor.hmcl.ui.decorator.DecoratorPage;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

import static org.bluesilveemperor.hmcl.util.i18n.I18n.i18n;
import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The local-folder sync page (US4 / FR-015..FR-019): manage the
/// bidirectional bindings between local folders and Overleaf projects —
/// create a binding (choose a folder, choose a project), pause/resume,
/// unbind, run an immediate sync — and surface the service's sync
/// notices: conflicts and throttled errors as dialogs, routine info as
/// an in-page hint.
///
/// The heavy lifting (watching, polling, three-way comparison, channel
/// pushes) lives in [FolderSyncService]; this page only orchestrates
/// the FX state and runs every service call that can block on the I/O
/// scheduler.
@NotNullByDefault
public class FolderSyncPage extends SpinnerPane implements DecoratorPage {

    /// Formats the per-binding last-sync timestamps.
    private static final DateTimeFormatter TIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT);

    /// The navigation-bar state supplied by this page.
    private final ReadOnlyObjectWrapper<State> state =
            new ReadOnlyObjectWrapper<>(State.fromTitle(i18n("ayaka.sync.title")));

    /// The page content column.
    private final VBox content;

    /// The main view: the binding card and the bindings list card.
    private final VBox mainView;

    /// The bind wizard view, swapped in while a binding is created.
    private final VBox wizardView;

    /// The container of the per-binding rows.
    private final VBox bindingsBox;

    /// The main view's status hint (placeholder / last info notice).
    private HintPane statusHint;

    /// The bind button of the main view.
    private JFXButton bindButton;

    /// The directory chosen in the running bind wizard.
    private @Nullable Path pendingDirectory;

    /// Whether the bind wizard is in flight.
    private boolean busy;

    /// Creates the page and loads the current bindings.
    public FolderSyncPage() {
        content = new VBox();
        content.getStyleClass().add("spinner-pane-content");
        ScrollPane scrollPane = new ScrollPane(content);
        scrollPane.setFitToWidth(true);
        FXUtils.smoothScrolling(scrollPane);
        setContent(scrollPane);
        hideSpinner();

        bindingsBox = new VBox();
        mainView = new VBox(buildBindCard(), buildListCard());
        wizardView = new VBox();
        content.getChildren().add(mainView);

        refreshBindings();

        // The service fires both from cycle threads and from FX calls;
        // marshal every callback onto the FX thread.
        FolderSyncService.addBindingsChangedListener(this::onBindingsChanged);
        FolderSyncService.addNoticeListener(this::onSyncNotice);
    }

    @Override
    public ReadOnlyObjectProperty<State> stateProperty() {
        return state.getReadOnlyProperty();
    }

    // ------------------------------------------------------------------
    // Main view
    // ------------------------------------------------------------------

    /// Builds the binding card: the status hint and the bind button.
    private ComponentList buildBindCard() {
        ComponentList card = new ComponentList();

        statusHint = new HintPane(MessageType.INFO);
        statusHint.setText(i18n("ayaka.sync.placeholder"));
        card.getContent().add(statusHint);

        bindButton = new JFXButton(i18n("ayaka.sync.bind"));
        bindButton.getStyleClass().add("jfx-button-raised");
        bindButton.setOnAction(event -> startBind());
        card.getContent().add(bindButton);
        return card;
    }

    /// Builds the bindings list card: the section title and the
    /// per-binding rows.
    private ComponentList buildListCard() {
        ComponentList card = new ComponentList();

        Label title = new Label(i18n("ayaka.sync.list"));
        title.getStyleClass().add("bold-label");
        card.getContent().add(title);

        card.getContent().add(bindingsBox);
        return card;
    }

    /// Rebuilds the per-binding rows from the service's snapshot.
    private void refreshBindings() {
        bindingsBox.getChildren().clear();
        List<SyncBinding> bindings = FolderSyncService.bindings();
        if (bindings.isEmpty()) {
            Label empty = new Label(i18n("ayaka.sync.list.empty"));
            empty.setOpacity(0.6);
            bindingsBox.getChildren().add(empty);
            return;
        }
        for (SyncBinding binding : bindings) {
            bindingsBox.getChildren().add(buildBindingRow(binding));
        }
    }

    /// Builds one binding row: project name, local path, status line
    /// and the pause/resume, sync-now and unbind actions.
    private HBox buildBindingRow(SyncBinding binding) {
        Label name = new Label(binding.projectName());
        name.getStyleClass().add("bold-label");

        Label path = new Label(binding.localPath());
        path.setOpacity(0.6);

        Label status = new Label();
        updateStatusLabel(status, binding);

        VBox left = new VBox(4, name, path, status);
        HBox.setHgrow(left, Priority.ALWAYS);

        JFXButton pauseButton = new JFXButton(
                binding.isPaused() ? i18n("ayaka.sync.resume") : i18n("ayaka.sync.pause"));
        pauseButton.setOnAction(event -> togglePaused(binding));

        JFXButton syncButton = new JFXButton(i18n("ayaka.sync.sync_now"));
        syncButton.setOnAction(event -> runSyncNow(binding, syncButton, status));

        JFXButton unbindButton = new JFXButton(i18n("ayaka.sync.unbind"));
        unbindButton.setOnAction(event -> confirmUnbind(binding));

        HBox buttons = new HBox(8, pauseButton, syncButton, unbindButton);
        buttons.setAlignment(Pos.CENTER_RIGHT);

        HBox row = new HBox(12, left, buttons);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    /// Fills a status label from the binding's paused / last-sync state.
    private void updateStatusLabel(Label status, SyncBinding binding) {
        if (binding.isPaused()) {
            status.setText(i18n("ayaka.sync.paused"));
        } else if (binding.lastSyncAtUtc() <= 0) {
            status.setText(i18n("ayaka.sync.last_sync.never"));
        } else {
            LocalDateTime time = LocalDateTime.ofInstant(
                    Instant.ofEpochMilli(binding.lastSyncAtUtc()), ZoneId.systemDefault());
            status.setText(i18n("ayaka.sync.last_sync", TIME_FORMATTER.format(time)));
        }
    }

    // ------------------------------------------------------------------
    // Binding actions
    // ------------------------------------------------------------------

    /// Pauses or resumes a binding; the list refreshes through the
    /// service's bindings-changed callback.
    private void togglePaused(SyncBinding binding) {
        try {
            FolderSyncService.setPaused(binding.bindingId(), !binding.isPaused());
        } catch (IllegalStateException failure) {
            LOG.warning("[AyakaLeaf] failed to toggle the sync binding", failure);
            Controllers.dialog(failure.getMessage(), i18n("ayaka.sync.title"), MessageType.WARNING);
        }
    }

    /// Runs one immediate sync cycle of the binding on the I/O
    /// scheduler, showing the cycle's error summary when files failed.
    private void runSyncNow(SyncBinding binding, JFXButton syncButton, Label status) {
        syncButton.setDisable(true);
        status.setText(i18n("ayaka.sync.syncing"));
        String bindingId = binding.bindingId();
        Schedulers.io().execute(() -> {
            FolderSyncService.SyncCycleStats stats;
            try {
                stats = FolderSyncService.syncNow(bindingId);
            } catch (IllegalStateException failure) {
                LOG.warning("[AyakaLeaf] failed to sync the binding now", failure);
                FXUtils.runInFX(() -> Controllers.dialog(failure.getMessage(),
                        i18n("ayaka.sync.title"), MessageType.WARNING));
                return;
            }
            FXUtils.runInFX(() -> {
                refreshBindings();
                if (stats.error() != null) {
                    Controllers.dialog(stats.error(), i18n("ayaka.sync.error.title"), MessageType.WARNING);
                }
            });
        });
    }

    /// Asks for confirmation, then removes the binding on the I/O
    /// scheduler; local files and the manifest are kept.
    private void confirmUnbind(SyncBinding binding) {
        Controllers.confirm(i18n("ayaka.sync.unbind.confirm", binding.projectName()),
                i18n("ayaka.sync.title"), MessageType.WARNING, () -> {
                    String bindingId = binding.bindingId();
                    Schedulers.io().execute(() -> {
                        try {
                            FolderSyncService.unbind(bindingId);
                        } catch (IllegalStateException failure) {
                            LOG.warning("[AyakaLeaf] failed to unbind the sync binding", failure);
                            FXUtils.runInFX(() -> Controllers.dialog(failure.getMessage(),
                                    i18n("ayaka.sync.title"), MessageType.WARNING));
                        }
                    });
                }, null);
    }

    // ------------------------------------------------------------------
    // Bind wizard
    // ------------------------------------------------------------------

    /// Starts the bind wizard: requires a logged-in local user, chooses
    /// the local directory, pre-validates the service constraints with
    /// localized reasons, then loads the project list on the I/O
    /// scheduler.
    private void startBind() {
        if (busy) {
            return;
        }
        LocalUser currentUser = LocalAccounts.session().current();
        if (currentUser == null) {
            Controllers.dialog(i18n("ayaka.account.login_required"),
                    i18n("ayaka.sync.title"), MessageType.WARNING);
            return;
        }
        if (AyakaleafStatus.current() != AyakaleafStatus.RUNNING) {
            Controllers.dialog(i18n("ayaka.sync.error.service_down"),
                    i18n("ayaka.sync.bind.failed"), MessageType.WARNING);
            return;
        }

        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle(i18n("ayaka.sync.bind.dir"));
        Path directory = Controllers.showDialog(chooser);
        if (directory == null || !Files.isDirectory(directory)) {
            return;
        }

        // Pre-validate the 1:1 / no-nesting constraints with localized
        // reasons; the service re-validates authoritatively on bind.
        Path normalized = directory.toAbsolutePath().normalize();
        for (SyncBinding existing : FolderSyncService.bindings()) {
            Path existingPath = Path.of(existing.localPath()).toAbsolutePath().normalize();
            if (existingPath.equals(normalized)) {
                Controllers.dialog(i18n("ayaka.sync.error.dir_bound", existing.projectName()),
                        i18n("ayaka.sync.bind.failed"), MessageType.WARNING);
                return;
            }
            if (existingPath.startsWith(normalized) || normalized.startsWith(existingPath)) {
                Controllers.dialog(i18n("ayaka.sync.error.nested"),
                        i18n("ayaka.sync.bind.failed"), MessageType.WARNING);
                return;
            }
        }

        busy = true;
        bindButton.setDisable(true);
        pendingDirectory = normalized;
        showWizardStep(MessageType.INFO, i18n("ayaka.sync.bind.loading_projects"));

        String localUserName = currentUser.getUserName();
        Schedulers.io().execute(() -> {
            try {
                OverleafWebClient client = OverleafWebClient.forLocalUser(localUserName);
                List<OverleafWebClient.ProjectSummary> projects = client.listProjects();
                FXUtils.runInFX(() -> showProjectSelection(projects));
            } catch (OverleafAccountException | OverleafWebException failure) {
                LOG.warning("[AyakaLeaf] failed to list projects for the folder sync wizard", failure);
                FXUtils.runInFX(() -> wizardFailed(failure.getMessage()));
            }
        });
    }

    /// Wizard step 1: one clickable row per project plus a summary of
    /// the chosen directory; clicking a project binds it.
    private void showProjectSelection(List<OverleafWebClient.ProjectSummary> projects) {
        Path directory = pendingDirectory;
        if (directory == null) {
            cancelWizard();
            return;
        }

        wizardView.getChildren().clear();
        ComponentList card = new ComponentList();

        HintPane hint = new HintPane(MessageType.INFO);
        hint.setText(i18n("ayaka.sync.bind.hint"));
        card.getContent().add(hint);

        Label dirLabel = new Label(i18n("ayaka.sync.bind.dir") + ": " + directory);
        dirLabel.getStyleClass().add("bold-label");
        card.getContent().add(dirLabel);

        for (OverleafWebClient.ProjectSummary project : projects) {
            Label name = new Label(project.name());
            name.getStyleClass().add("bold-label");

            Label updated = new Label(project.lastUpdated() == null ? "" : project.lastUpdated());
            updated.setOpacity(0.6);

            HBox row = new HBox(12, name, updated);
            row.setAlignment(Pos.CENTER_LEFT);
            row.setCursor(Cursor.HAND);
            row.setOnMouseClicked(event -> bindProject(project));
            card.getContent().add(row);
        }

        JFXButton cancelButton = new JFXButton(i18n("button.cancel"));
        cancelButton.setOnAction(event -> cancelWizard());
        HBox buttonsRow = new HBox(8, cancelButton);
        buttonsRow.setAlignment(Pos.CENTER_LEFT);
        card.getContent().add(buttonsRow);

        wizardView.getChildren().add(card);
    }

    /// Wizard step 1 → done: binds the chosen project on the I/O
    /// scheduler; the service's first cycle pulls the project content
    /// into the directory (FR-017).
    private void bindProject(OverleafWebClient.ProjectSummary project) {
        if (FolderSyncService.findBindingByProject(project.id()) != null) {
            wizardFailed(i18n("ayaka.sync.error.project_bound"));
            return;
        }
        Path directory = pendingDirectory;
        if (directory == null) {
            cancelWizard();
            return;
        }

        showWizardStep(MessageType.INFO, i18n("ayaka.sync.bind.creating"));
        String dir = directory.toString();
        String projectId = project.id();
        String projectName = project.name();
        Schedulers.io().execute(() -> {
            try {
                FolderSyncService.bind(dir, projectId, projectName);
                FXUtils.runInFX(this::wizardSucceeded);
            } catch (IllegalStateException failure) {
                LOG.warning("[AyakaLeaf] failed to create the folder sync binding", failure);
                FXUtils.runInFX(() -> wizardFailed(failure.getMessage()));
            }
        });
    }

    /// Ends a successful wizard: back to the main view with the
    /// refreshed binding list.
    private void wizardSucceeded() {
        cancelWizard();
    }

    /// Ends a failed wizard: back to the main view and the localized
    /// failure reason.
    private void wizardFailed(@Nullable String reason) {
        cancelWizard();
        Controllers.dialog(i18n("ayaka.sync.bind.failed") + "\n" + (reason == null ? "" : reason),
                i18n("ayaka.sync.title"), MessageType.WARNING);
    }

    /// Exits the wizard and returns to the main view.
    private void cancelWizard() {
        pendingDirectory = null;
        wizardView.getChildren().clear();
        content.getChildren().setAll(mainView);
        busy = false;
        bindButton.setDisable(false);
        refreshBindings();
    }

    /// Rebuilds the wizard view with a fresh single-hint step card.
    private void showWizardStep(MessageType type, String text) {
        wizardView.getChildren().clear();
        ComponentList card = new ComponentList();
        HintPane hint = new HintPane(type);
        hint.setText(text);
        card.getContent().add(hint);
        wizardView.getChildren().add(card);
        content.getChildren().setAll(wizardView);
    }

    // ------------------------------------------------------------------
    // Service callbacks
    // ------------------------------------------------------------------

    /// Bindings-changed callback (any thread): refresh the list on FX.
    private void onBindingsChanged() {
        FXUtils.runInFX(this::refreshBindings);
    }

    /// Sync-notice callback (cycle thread): dispatch on FX — conflicts
    /// and throttled errors as dialogs, routine info as the status hint.
    private void onSyncNotice(FolderSyncService.SyncNotice notice) {
        FXUtils.runInFX(() -> {
            switch (notice.kind()) {
                case CONFLICT -> Controllers.dialog(notice.message(),
                        i18n("ayaka.sync.conflict.title"), MessageType.WARNING);
                case ERROR -> Controllers.dialog(notice.message(),
                        i18n("ayaka.sync.error.title"), MessageType.ERROR);
                case INFO -> statusHint.setText(notice.message());
            }
        });
    }
}
