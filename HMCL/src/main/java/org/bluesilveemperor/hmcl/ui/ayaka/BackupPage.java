// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ui.ayaka;

import com.jfoenix.controls.JFXButton;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import org.bluesilveemperor.hmcl.ayakaleaf.backup.BackupService;
import org.bluesilveemperor.hmcl.ayakaleaf.container.NoEngineException;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafException;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafService;
import org.bluesilveemperor.hmcl.ayakaleaf.service.CancelToken;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;

import static org.bluesilveemperor.hmcl.util.i18n.I18n.i18n;
import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The backup and restore page (US8): a full-backup card packaging every
/// data volume, the encrypted credentials, the launcher settings and the
/// local user database into one zip, and a per-volume card exporting or
/// importing single volumes through the helper container.
///
/// Restores require the service stack to be stopped (enforced again by the
/// service itself) and are guarded by a confirmation dialog because they
/// overwrite the current data. The localized step progress of the running
/// operation is streamed into the card; the outcome replaces it as a
/// success or error hint.
@NotNullByDefault
public class BackupPage extends SpinnerPane implements DecoratorPage {

    /// The navigation-bar state supplied by this page.
    private final ReadOnlyObjectWrapper<State> state =
            new ReadOnlyObjectWrapper<>(new State(i18n("ayaka.backup"), null, false, false, false));

    /// The page content column.
    private final VBox content;

    /// The full-backup card, holding the progress and result hints.
    private final ComponentList fullBackupCard;

    /// The step progress line of the running operation.
    private HintPane progressHint;

    /// The outcome line of the last finished operation (success or error).
    private HintPane resultHint;

    /// The row of volume operation buttons.
    private final VBox volumeRows = new VBox(8);

    /// Every action button of the page, disabled while an operation runs.
    private final List<JFXButton> actionButtons = new ArrayList<>();

    /// Whether a backup or restore operation is in flight.
    private boolean busy;

    /// Creates the backup and restore page.
    public BackupPage() {
        content = new VBox();
        content.getStyleClass().add("spinner-pane-content");
        ScrollPane scrollPane = new ScrollPane(content);
        scrollPane.setFitToWidth(true);
        FXUtils.smoothScrolling(scrollPane);
        setContent(scrollPane);

        fullBackupCard = buildFullBackupCard();
        content.getChildren().addAll(fullBackupCard, buildVolumesCard());

        hideSpinner();
    }

    /// Builds the full-backup card: explanation, progress and result lines,
    /// and the create / restore / open-folder actions.
    private ComponentList buildFullBackupCard() {
        Label title = new Label(i18n("ayaka.backup.full.title"));
        title.getStyleClass().add("bold-label");

        HintPane hint = new HintPane(MessageDialogPane.MessageType.INFO);
        hint.setText(i18n("ayaka.backup.full.hint"));

        progressHint = new HintPane(MessageDialogPane.MessageType.INFO);
        progressHint.setVisible(false);
        progressHint.setManaged(false);

        resultHint = new HintPane(MessageDialogPane.MessageType.SUCCESS);
        resultHint.setVisible(false);
        resultHint.setManaged(false);

        JFXButton createButton = new JFXButton(i18n("ayaka.backup.full.create"));
        createButton.getStyleClass().add("jfx-button-raised");
        createButton.setOnAction(event -> startFullBackup());

        JFXButton restoreButton = new JFXButton(i18n("ayaka.backup.full.restore"));
        restoreButton.getStyleClass().add("jfx-button-border");
        restoreButton.setOnAction(event -> chooseFullRestoreArchive());

        JFXButton openFolderButton = new JFXButton(i18n("ayaka.backup.open_folder"));
        openFolderButton.getStyleClass().add("jfx-button-border");
        openFolderButton.setOnAction(event -> openBackupDirectory());

        actionButtons.add(createButton);
        actionButtons.add(restoreButton);

        HBox actions = new HBox(8, createButton, restoreButton, openFolderButton);
        actions.setAlignment(Pos.CENTER_LEFT);

        ComponentList card = new ComponentList();
        card.getContent().addAll(title, hint, progressHint, resultHint, actions);
        return card;
    }

    /// Builds the per-volume card: one row per active data volume with its
    /// backup and restore actions.
    private ComponentList buildVolumesCard() {
        Label title = new Label(i18n("ayaka.backup.volumes.title"));
        title.getStyleClass().add("bold-label");

        HintPane hint = new HintPane(MessageDialogPane.MessageType.INFO);
        hint.setText(i18n("ayaka.backup.volumes.hint"));

        for (String volume : AyakaleafService.activeDataVolumes()) {
            volumeRows.getChildren().add(buildVolumeRow(volume));
        }

        ComponentList card = new ComponentList();
        card.getContent().addAll(title, hint, volumeRows);
        return card;
    }

    /// Builds a single volume row: the volume name on the left, the backup
    /// and restore actions on the right.
    private HBox buildVolumeRow(String volume) {
        Label nameLabel = new Label(volume);
        nameLabel.getStyleClass().add("bold-label");

        JFXButton backupButton = new JFXButton(i18n("ayaka.backup.volume.backup"));
        backupButton.getStyleClass().add("jfx-button-border");
        backupButton.setOnAction(event -> startVolumeBackup(volume));

        JFXButton restoreButton = new JFXButton(i18n("ayaka.backup.volume.restore"));
        restoreButton.getStyleClass().add("jfx-button-border");
        restoreButton.setOnAction(event -> chooseVolumeRestoreArchive(volume));

        actionButtons.add(backupButton);
        actionButtons.add(restoreButton);

        HBox row = new HBox(8, nameLabel, backupButton, restoreButton);
        row.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(nameLabel, Priority.ALWAYS);
        return row;
    }

    // ------------------------------------------------------------------
    // Full backup and restore
    // ------------------------------------------------------------------

    /// Starts a full backup on the I/O scheduler and streams its progress.
    private void startFullBackup() {
        if (busy) {
            return;
        }
        beginOperation(i18n("ayaka.backup.step.pack"));
        CancelToken cancelToken = new CancelToken();
        Schedulers.io().execute(() -> {
            try {
                Path zip = BackupService.createFullBackup(
                        message -> FXUtils.runInFX(() -> progressHint.setText(message)), cancelToken);
                FXUtils.runInFX(() -> finishOperation(i18n("ayaka.backup.done", zip), true));
            } catch (CancellationException cancelled) {
                LOG.info("AyakaLeaf full backup cancelled by user");
                FXUtils.runInFX(() -> finishOperation(i18n("ayaka.backup.cancelled"), false));
            } catch (NoEngineException | AyakaleafException failure) {
                LOG.warning("AyakaLeaf full backup failed", failure);
                FXUtils.runInFX(() -> finishOperation(
                        i18n("ayaka.backup.failed") + "\n\n" + failure.getMessage(), false));
            } catch (RuntimeException unexpected) {
                LOG.error("Unexpected error during AyakaLeaf full backup", unexpected);
                FXUtils.runInFX(() -> finishOperation(
                        i18n("ayaka.backup.failed") + "\n\n" + unexpected, false));
            }
        });
    }

    /// Opens the full-backup archive chooser, then asks for confirmation.
    private void chooseFullRestoreArchive() {
        if (busy) {
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle(i18n("ayaka.backup.full.restore"));
        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter(i18n("ayaka.backup.archive.zip"), "*.zip"));
        setInitialDirectory(chooser);
        @Nullable Path selected = Controllers.showOpenDialog(chooser);
        if (selected == null) {
            return;
        }
        Controllers.confirm(i18n("ayaka.backup.confirm.full_restore"), i18n("ayaka.backup.full.restore"),
                () -> startFullRestore(selected), null);
    }

    /// Starts a full restore on the I/O scheduler and streams its progress.
    private void startFullRestore(Path zipPath) {
        if (busy) {
            return;
        }
        beginOperation(i18n("ayaka.backup.step.extract"));
        CancelToken cancelToken = new CancelToken();
        Schedulers.io().execute(() -> {
            try {
                BackupService.restoreFullBackup(zipPath,
                        message -> FXUtils.runInFX(() -> progressHint.setText(message)), cancelToken);
                FXUtils.runInFX(() -> finishOperation(i18n("ayaka.backup.restored"), true));
            } catch (CancellationException cancelled) {
                LOG.info("AyakaLeaf full restore cancelled by user");
                FXUtils.runInFX(() -> finishOperation(i18n("ayaka.backup.cancelled"), false));
            } catch (NoEngineException | AyakaleafException failure) {
                LOG.warning("AyakaLeaf full restore failed", failure);
                FXUtils.runInFX(() -> finishOperation(
                        i18n("ayaka.backup.failed") + "\n\n" + failure.getMessage(), false));
            } catch (RuntimeException unexpected) {
                LOG.error("Unexpected error during AyakaLeaf full restore", unexpected);
                FXUtils.runInFX(() -> finishOperation(
                        i18n("ayaka.backup.failed") + "\n\n" + unexpected, false));
            }
        });
    }

    // ------------------------------------------------------------------
    // Per-volume backup and restore
    // ------------------------------------------------------------------

    /// Starts a single-volume backup on the I/O scheduler.
    private void startVolumeBackup(String volume) {
        if (busy) {
            return;
        }
        beginOperation(i18n("ayaka.backup.step.volume", volume));
        CancelToken cancelToken = new CancelToken();
        Schedulers.io().execute(() -> {
            try {
                Path archive = BackupService.backupVolume(volume,
                        message -> FXUtils.runInFX(() -> progressHint.setText(message)), cancelToken);
                FXUtils.runInFX(() -> finishOperation(i18n("ayaka.backup.done", archive), true));
            } catch (CancellationException cancelled) {
                LOG.info("AyakaLeaf volume backup cancelled by user");
                FXUtils.runInFX(() -> finishOperation(i18n("ayaka.backup.cancelled"), false));
            } catch (NoEngineException | AyakaleafException failure) {
                LOG.warning("AyakaLeaf volume backup failed", failure);
                FXUtils.runInFX(() -> finishOperation(
                        i18n("ayaka.backup.failed") + "\n\n" + failure.getMessage(), false));
            } catch (RuntimeException unexpected) {
                LOG.error("Unexpected error during AyakaLeaf volume backup", unexpected);
                FXUtils.runInFX(() -> finishOperation(
                        i18n("ayaka.backup.failed") + "\n\n" + unexpected, false));
            }
        });
    }

    /// Opens the volume archive chooser, then asks for confirmation.
    private void chooseVolumeRestoreArchive(String volume) {
        if (busy) {
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle(i18n("ayaka.backup.volume.restore"));
        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter(i18n("ayaka.backup.archive.tar"), "*.tar.gz", "*.tgz"));
        setInitialDirectory(chooser);
        @Nullable Path selected = Controllers.showOpenDialog(chooser);
        if (selected == null) {
            return;
        }
        Controllers.confirm(i18n("ayaka.backup.confirm.volume_restore"), i18n("ayaka.backup.volume.restore"),
                () -> startVolumeRestore(volume, selected), null);
    }

    /// Starts a single-volume restore on the I/O scheduler.
    private void startVolumeRestore(String volume, Path archive) {
        if (busy) {
            return;
        }
        beginOperation(i18n("ayaka.backup.step.restore_volume", volume));
        CancelToken cancelToken = new CancelToken();
        Schedulers.io().execute(() -> {
            try {
                BackupService.restoreVolume(volume, archive,
                        message -> FXUtils.runInFX(() -> progressHint.setText(message)), cancelToken);
                FXUtils.runInFX(() -> finishOperation(i18n("ayaka.backup.restored"), true));
            } catch (CancellationException cancelled) {
                LOG.info("AyakaLeaf volume restore cancelled by user");
                FXUtils.runInFX(() -> finishOperation(i18n("ayaka.backup.cancelled"), false));
            } catch (NoEngineException | AyakaleafException failure) {
                LOG.warning("AyakaLeaf volume restore failed", failure);
                FXUtils.runInFX(() -> finishOperation(
                        i18n("ayaka.backup.failed") + "\n\n" + failure.getMessage(), false));
            } catch (RuntimeException unexpected) {
                LOG.error("Unexpected error during AyakaLeaf volume restore", unexpected);
                FXUtils.runInFX(() -> finishOperation(
                        i18n("ayaka.backup.failed") + "\n\n" + unexpected, false));
            }
        });
    }

    // ------------------------------------------------------------------
    // Shared operation state
    // ------------------------------------------------------------------

    /// Switches the page into the running state: buttons disabled, result
    /// hidden, progress visible with the first step text.
    private void beginOperation(String firstStep) {
        busy = true;
        for (JFXButton button : actionButtons) {
            button.setDisable(true);
        }
        resultHint.setVisible(false);
        resultHint.setManaged(false);
        progressHint.setText(firstStep);
        progressHint.setVisible(true);
        progressHint.setManaged(true);
    }

    /// Switches the page back to idle and shows the outcome as a success or
    /// error hint; the pane is rebuilt in place because its icon and style
    /// class are fixed at [HintPane] construction.
    private void finishOperation(String message, boolean success) {
        busy = false;
        for (JFXButton button : actionButtons) {
            button.setDisable(false);
        }
        progressHint.setVisible(false);
        progressHint.setManaged(false);

        MessageDialogPane.MessageType outcomeType = success
                ? MessageDialogPane.MessageType.SUCCESS
                : MessageDialogPane.MessageType.ERROR;
        HintPane outcome = new HintPane(outcomeType);
        outcome.setText(message);
        int index = fullBackupCard.getContent().indexOf(resultHint);
        fullBackupCard.getContent().set(index, outcome);
        resultHint = outcome;
    }

    /// Points the chooser at the backup directory when it already exists.
    private static void setInitialDirectory(FileChooser chooser) {
        Path directory = BackupService.backupDirectory();
        if (Files.isDirectory(directory)) {
            chooser.setInitialDirectory(directory.toFile());
        }
    }

    /// Opens the backup directory in the system file manager, creating it
    /// first so the action works before any backup was made.
    private void openBackupDirectory() {
        Path directory = BackupService.backupDirectory();
        try {
            Files.createDirectories(directory);
        } catch (IOException e) {
            LOG.warning("Failed to create the backup directory " + directory, e);
        }
        FXUtils.openFolder(directory);
    }

    @Override
    public ReadOnlyObjectProperty<State> stateProperty() {
        return state.getReadOnlyProperty();
    }
}
