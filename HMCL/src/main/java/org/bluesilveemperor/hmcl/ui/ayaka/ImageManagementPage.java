// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ui.ayaka;

import com.jfoenix.controls.JFXButton;
import com.jfoenix.controls.JFXTextField;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import org.bluesilveemperor.hmcl.Metadata;
import org.bluesilveemperor.hmcl.ayakaleaf.container.NoEngineException;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafException;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafService;
import org.bluesilveemperor.hmcl.ayakaleaf.service.ContainerConstants;
import org.bluesilveemperor.hmcl.ayakaleaf.service.ImageEntry;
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

import java.nio.file.Path;
import java.util.List;

import static org.bluesilveemperor.hmcl.util.i18n.I18n.i18n;
import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The container image management page (US11): lists the images present on
/// the container engine, imports `docker save` tar archives offline, deletes
/// images after confirmation, switches the Overleaf image version used by
/// the service stack, and points offline users at the versioned
/// `runtime.7z` distribution package.
///
/// Listing, import and deletion run on the I/O scheduler; the outcome of the
/// last import or deletion replaces the progress hint as a success or error
/// line. A failed listing switches the page into the spinner pane's failed
/// state, which retries when clicked.
@NotNullByDefault
public class ImageManagementPage extends SpinnerPane implements DecoratorPage {

    /// The navigation-bar state supplied by this page.
    private final ReadOnlyObjectWrapper<State> state =
            new ReadOnlyObjectWrapper<>(State.fromTitle(i18n("ayaka.images")));

    /// The page content column.
    private final VBox content;

    /// The image-list card, holding the progress and result hints.
    private final ComponentList listCard;

    /// The rows of the current image listing.
    private final VBox imageRows = new VBox(8);

    /// The step progress line of the running operation.
    private HintPane progressHint;

    /// The outcome line of the last finished operation (success or error).
    private HintPane resultHint;

    /// The image-list refresh button.
    private JFXButton refreshButton;

    /// The tar-archive import button.
    private JFXButton importButton;

    /// Whether a listing, import or deletion is in flight.
    private boolean busy;

    /// Creates the image management page and starts the first listing.
    public ImageManagementPage() {
        content = new VBox();
        content.getStyleClass().add("spinner-pane-content");
        ScrollPane scrollPane = new ScrollPane(content);
        scrollPane.setFitToWidth(true);
        FXUtils.smoothScrolling(scrollPane);
        setContent(scrollPane);
        setOnFailedAction(event -> refreshImages());

        listCard = buildListCard();
        content.getChildren().addAll(listCard, buildOverleafCard(), buildRuntimeCard());

        hideSpinner();
        refreshImages();
    }

    /// Builds the image-list card: explanation, progress and result lines,
    /// the per-image rows and the refresh / import actions.
    private ComponentList buildListCard() {
        Label title = new Label(i18n("ayaka.images.list.title"));
        title.getStyleClass().add("bold-label");

        HintPane hint = new HintPane(MessageDialogPane.MessageType.INFO);
        hint.setText(i18n("ayaka.images.list.hint"));

        progressHint = new HintPane(MessageDialogPane.MessageType.INFO);
        progressHint.setVisible(false);
        progressHint.setManaged(false);

        resultHint = new HintPane(MessageDialogPane.MessageType.SUCCESS);
        resultHint.setVisible(false);
        resultHint.setManaged(false);

        refreshButton = new JFXButton(i18n("ayaka.images.list.refresh"));
        refreshButton.getStyleClass().add("jfx-button-border");
        refreshButton.setOnAction(event -> refreshImages());

        importButton = new JFXButton(i18n("ayaka.images.import"));
        importButton.getStyleClass().add("jfx-button-raised");
        importButton.setOnAction(event -> chooseImportArchive());

        HBox actions = new HBox(8, importButton, refreshButton);
        actions.setAlignment(Pos.CENTER_LEFT);

        ComponentList card = new ComponentList();
        card.getContent().addAll(title, hint, progressHint, resultHint, imageRows, actions);
        return card;
    }

    /// Builds the Overleaf image version card: the effective image line, the
    /// override editor committing on action or focus loss, and the reset
    /// action falling back to the default pinned image.
    private ComponentList buildOverleafCard() {
        AyakaleafSettings settings = SettingsManager.ayakaleafSettings();

        Label title = new Label(i18n("ayaka.images.overleaf.title"));
        title.getStyleClass().add("bold-label");

        HintPane hint = new HintPane(MessageDialogPane.MessageType.INFO);
        hint.setText(i18n("ayaka.images.overleaf.hint"));

        Label currentLabel = new Label(i18n("ayaka.images.overleaf.current", effectiveOverleafImage(settings)));
        settings.overleafImageProperty().addListener((observable, oldValue, newValue) ->
                currentLabel.setText(i18n("ayaka.images.overleaf.current", effectiveOverleafImage(settings))));

        JFXTextField field = new JFXTextField(settings.getOverleafImage());
        Runnable commit = () -> {
            String value = field.getText().trim();
            if (!value.equals(settings.getOverleafImage().trim())) {
                settings.overleafImageProperty().set(value);
            }
        };
        field.setOnAction(event -> commit.run());
        field.focusedProperty().addListener((observable, wasFocused, focused) -> {
            if (!focused) {
                commit.run();
            }
        });

        JFXButton resetButton = new JFXButton(i18n("ayaka.images.overleaf.reset"));
        resetButton.getStyleClass().add("jfx-button-border");
        resetButton.setOnAction(event -> {
            field.clear();
            commit.run();
        });

        HBox editor = new HBox(8, field, resetButton);
        editor.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(field, Priority.ALWAYS);

        ComponentList card = new ComponentList();
        card.getContent().addAll(title, hint, currentLabel, editor);
        return card;
    }

    /// Builds the offline runtime package card pointing at the versioned
    /// `runtime.7z` archive on the distribution network disk.
    private ComponentList buildRuntimeCard() {
        Label title = new Label(i18n("ayaka.images.runtime.title"));
        title.getStyleClass().add("bold-label");

        HintPane hint = new HintPane(MessageDialogPane.MessageType.WARNING);
        hint.setText(i18n("ayaka.images.runtime.hint", Metadata.VERSION));

        ComponentList card = new ComponentList();
        card.getContent().addAll(title, hint);
        return card;
    }

    // ------------------------------------------------------------------
    // Image listing
    // ------------------------------------------------------------------

    /// Reloads the image listing on the I/O scheduler; engine or parsing
    /// failures switch the page into the failed state.
    private void refreshImages() {
        if (busy) {
            return;
        }
        busy = true;
        setFailedReason(null);
        showSpinner();
        Schedulers.io().execute(() -> {
            try {
                List<ImageEntry> images = AyakaleafService.listImages();
                FXUtils.runInFX(() -> {
                    busy = false;
                    rebuildImageRows(images);
                    hideSpinner();
                });
            } catch (NoEngineException failure) {
                LOG.warning("Failed to list the container images", failure);
                FXUtils.runInFX(() -> showListFailure(failure.getMessage()));
            } catch (RuntimeException unexpected) {
                LOG.error("Unexpected error while listing the container images", unexpected);
                FXUtils.runInFX(() -> showListFailure(String.valueOf(unexpected)));
            }
        });
    }

    /// Switches the listing back to idle and shows the failed state.
    private void showListFailure(String detail) {
        busy = false;
        setLoading(false);
        setFailedReason(i18n("ayaka.images.list.failed") + "\n" + detail);
    }

    /// Replaces the listing rows; an empty listing shows the localized
    /// empty-state hint instead.
    private void rebuildImageRows(List<ImageEntry> images) {
        imageRows.getChildren().clear();
        if (images.isEmpty()) {
            HintPane empty = new HintPane(MessageDialogPane.MessageType.INFO);
            empty.setText(i18n("ayaka.images.list.empty"));
            imageRows.getChildren().add(empty);
            return;
        }
        for (ImageEntry entry : images) {
            imageRows.getChildren().add(buildImageRow(entry));
        }
    }

    /// Builds a single image row: the `repository:tag` reference, the size
    /// and age details, and the delete action.
    private HBox buildImageRow(ImageEntry entry) {
        Label referenceLabel = new Label(entry.reference());
        referenceLabel.getStyleClass().add("bold-label");

        Label detailLabel = new Label(imageDetails(entry));
        detailLabel.getStyleClass().add("secondary-label");

        JFXButton deleteButton = new JFXButton(i18n("ayaka.images.delete"));
        deleteButton.getStyleClass().add("jfx-button-border");
        deleteButton.setOnAction(event -> confirmDelete(entry));

        HBox row = new HBox(8, referenceLabel, detailLabel, deleteButton);
        row.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(referenceLabel, Priority.ALWAYS);
        return row;
    }

    /// Joins the non-empty size and age details of an image entry.
    private static String imageDetails(ImageEntry entry) {
        StringBuilder details = new StringBuilder();
        if (!entry.size().isEmpty()) {
            details.append(entry.size());
        }
        if (!entry.createdSince().isEmpty()) {
            if (details.length() > 0) {
                details.append(" · ");
            }
            details.append(entry.createdSince());
        }
        return details.toString();
    }

    // ------------------------------------------------------------------
    // Tar import
    // ------------------------------------------------------------------

    /// Opens the tar archive chooser for the offline import. Both plain and
    /// gzipped archives are accepted because `docker load` decompresses
    /// transparently.
    private void chooseImportArchive() {
        if (busy) {
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle(i18n("ayaka.images.import"));
        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter(i18n("ayaka.images.archive.tar"), "*.tar", "*.tar.gz"));
        @Nullable Path selected = Controllers.showOpenDialog(chooser);
        if (selected == null) {
            return;
        }
        importArchive(selected);
    }

    /// Imports the selected tar archive on the I/O scheduler and reloads
    /// the listing afterwards.
    private void importArchive(Path tarPath) {
        if (busy) {
            return;
        }
        beginOperation(i18n("ayaka.images.import.progress", tarPath.getFileName()));
        Schedulers.io().execute(() -> {
            try {
                AyakaleafService.importImage(tarPath);
                LOG.info("Imported the image archive " + tarPath);
                FXUtils.runInFX(() -> {
                    finishOperation(i18n("ayaka.images.import.done", tarPath.getFileName()), true);
                    refreshImages();
                });
            } catch (NoEngineException | AyakaleafException failure) {
                LOG.warning("Failed to import the image archive " + tarPath, failure);
                FXUtils.runInFX(() -> finishOperation(
                        i18n("ayaka.images.import.failed") + "\n\n" + failure.getMessage(), false));
            } catch (RuntimeException unexpected) {
                LOG.error("Unexpected error while importing the image archive " + tarPath, unexpected);
                FXUtils.runInFX(() -> finishOperation(
                        i18n("ayaka.images.import.failed") + "\n\n" + unexpected, false));
            }
        });
    }

    // ------------------------------------------------------------------
    // Deletion
    // ------------------------------------------------------------------

    /// Asks for confirmation before deleting the image.
    private void confirmDelete(ImageEntry entry) {
        if (busy) {
            return;
        }
        Controllers.confirm(i18n("ayaka.images.delete.confirm", entry.reference()), i18n("ayaka.images.delete"),
                () -> deleteImage(entry), null);
    }

    /// Deletes the image on the I/O scheduler and reloads the listing
    /// afterwards.
    private void deleteImage(ImageEntry entry) {
        if (busy) {
            return;
        }
        beginOperation(i18n("ayaka.images.delete.progress", entry.reference()));
        Schedulers.io().execute(() -> {
            try {
                AyakaleafService.removeImage(entry);
                LOG.info("Deleted the image " + entry.reference());
                FXUtils.runInFX(() -> {
                    finishOperation(i18n("ayaka.images.delete.done", entry.reference()), true);
                    refreshImages();
                });
            } catch (NoEngineException | AyakaleafException failure) {
                LOG.warning("Failed to delete the image " + entry.reference(), failure);
                FXUtils.runInFX(() -> finishOperation(
                        i18n("ayaka.images.delete.failed") + "\n\n" + failure.getMessage(), false));
            } catch (RuntimeException unexpected) {
                LOG.error("Unexpected error while deleting the image " + entry.reference(), unexpected);
                FXUtils.runInFX(() -> finishOperation(
                        i18n("ayaka.images.delete.failed") + "\n\n" + unexpected, false));
            }
        });
    }

    // ------------------------------------------------------------------
    // Shared operation state
    // ------------------------------------------------------------------

    /// Switches the page into the running state: actions disabled, result
    /// hidden, progress visible with the first step text.
    private void beginOperation(String firstStep) {
        busy = true;
        importButton.setDisable(true);
        refreshButton.setDisable(true);
        imageRows.setDisable(true);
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
        importButton.setDisable(false);
        refreshButton.setDisable(false);
        imageRows.setDisable(false);
        progressHint.setVisible(false);
        progressHint.setManaged(false);

        MessageDialogPane.MessageType outcomeType = success
                ? MessageDialogPane.MessageType.SUCCESS
                : MessageDialogPane.MessageType.ERROR;
        HintPane outcome = new HintPane(outcomeType);
        outcome.setText(message);
        int index = listCard.getContent().indexOf(resultHint);
        listCard.getContent().set(index, outcome);
        resultHint = outcome;
    }

    /// Returns the Overleaf image reference in effect: the trimmed override
    /// when set, the default pinned image otherwise.
    private static String effectiveOverleafImage(AyakaleafSettings settings) {
        String override = settings.getOverleafImage().trim();
        return override.isEmpty() ? ContainerConstants.DEFAULT_OVERLEAF_IMAGE : override;
    }

    @Override
    public ReadOnlyObjectProperty<State> stateProperty() {
        return state.getReadOnlyProperty();
    }
}
