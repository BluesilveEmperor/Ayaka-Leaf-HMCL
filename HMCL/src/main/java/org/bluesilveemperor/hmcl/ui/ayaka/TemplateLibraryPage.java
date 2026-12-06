// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ui.ayaka;

import com.jfoenix.controls.JFXButton;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.bluesilveemperor.hmcl.ayaka.LocalAccounts;
import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccountException;
import org.bluesilveemperor.hmcl.ayakaleaf.localuser.LocalUser;
import org.bluesilveemperor.hmcl.ayakaleaf.templates.TemplateException;
import org.bluesilveemperor.hmcl.ayakaleaf.templates.TemplateLibrary;
import org.bluesilveemperor.hmcl.ayakaleaf.templates.TemplateManifest;
import org.bluesilveemperor.hmcl.ayakaleaf.templates.TemplateUploadService;
import org.bluesilveemperor.hmcl.ayakaleaf.web.OverleafWebException;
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

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;

import static org.bluesilveemperor.hmcl.util.i18n.I18n.i18n;
import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The built-in Chinese template library page (US1): one card per
/// template with its preview image, description, engine and entry file,
/// and the one-click "create project" action.
///
/// One-click creation runs on the I/O scheduler through
/// [TemplateUploadService]: the template content is uploaded through the
/// current local user's server session as a **new** project (duplicate
/// names are sequenced, existing projects are never touched), then the
/// workbench opens on the created project. A failure keeps the page and
/// shows the localized reason (FR-004); the localized step progress of
/// the running creation streams into the status card.
@NotNullByDefault
public class TemplateLibraryPage extends SpinnerPane implements DecoratorPage {

    /// The navigation-bar state supplied by this page.
    private final ReadOnlyObjectWrapper<State> state =
            new ReadOnlyObjectWrapper<>(State.fromTitle(i18n("ayaka.templates")));

    /// The page content column.
    private final VBox content;

    /// The status card: the library summary, the running creation's step
    /// progress and the last outcome.
    private final ComponentList statusCard;

    /// The library summary line (placeholder, loaded count or load failure).
    private HintPane statusHint;

    /// The step progress line of the running creation.
    private HintPane progressHint;

    /// The outcome line of the last finished creation.
    private HintPane resultHint;

    /// Every create button of the loaded template cards, disabled while
    /// a creation runs.
    private final List<JFXButton> createButtons = new ArrayList<>();

    /// Whether a template creation is in flight.
    private boolean busy;

    /// Creates the template library page and starts loading the built-in
    /// templates in the background.
    public TemplateLibraryPage() {
        content = new VBox();
        content.getStyleClass().add("spinner-pane-content");
        ScrollPane scrollPane = new ScrollPane(content);
        scrollPane.setFitToWidth(true);
        FXUtils.smoothScrolling(scrollPane);
        setContent(scrollPane);
        hideSpinner();

        statusCard = buildStatusCard();
        content.getChildren().add(statusCard);

        loadLibrary();
    }

    /// Builds the status card holding the library summary, the creation
    /// progress and the outcome hint.
    private ComponentList buildStatusCard() {
        statusHint = new HintPane(MessageDialogPane.MessageType.INFO);
        statusHint.setText(i18n("ayaka.templates.placeholder"));

        progressHint = new HintPane(MessageDialogPane.MessageType.INFO);
        progressHint.setVisible(false);
        progressHint.setManaged(false);

        resultHint = new HintPane(MessageDialogPane.MessageType.SUCCESS);
        resultHint.setVisible(false);
        resultHint.setManaged(false);

        ComponentList card = new ComponentList();
        card.getContent().addAll(statusHint, progressHint, resultHint);
        return card;
    }

    // ------------------------------------------------------------------
    // Library loading
    // ------------------------------------------------------------------

    /// Loads the template manifests and preview images off the I/O
    /// scheduler, then populates the cards on the FX thread. A broken
    /// template resource only drops its own card.
    private void loadLibrary() {
        Schedulers.io().execute(() -> {
            List<TemplateEntry> entries = new ArrayList<>();
            for (TemplateManifest manifest : TemplateLibrary.list()) {
                byte @Nullable [] preview = null;
                try {
                    preview = TemplateLibrary.loadPreview(manifest);
                } catch (TemplateException missing) {
                    LOG.warning("[AyakaLeaf] template preview unavailable for '" + manifest.id() + "'",
                            missing);
                }
                entries.add(new TemplateEntry(manifest, preview));
            }
            FXUtils.runInFX(() -> populateCards(entries));
        });
    }

    /// Populates the loaded template cards and updates the summary line.
    private void populateCards(List<TemplateEntry> entries) {
        if (entries.isEmpty()) {
            statusHint = replaceHint(statusCard, statusHint,
                    MessageDialogPane.MessageType.WARNING, i18n("ayaka.templates.load_failed"));
        } else {
            statusHint.setText(i18n("ayaka.templates.loaded", entries.size()));
        }
        for (TemplateEntry entry : entries) {
            content.getChildren().add(buildTemplateCard(entry));
        }
    }

    /// Builds one template card: the preview image on the left, the
    /// title, description, meta line and the create action on the right.
    private ComponentList buildTemplateCard(TemplateEntry entry) {
        TemplateManifest manifest = entry.manifest();

        Label title = new Label(manifest.title());
        title.getStyleClass().add("bold-label");

        Label description = new Label(manifest.description());
        description.setWrapText(true);

        Label meta = new Label(manifest.engine() + " · " + manifest.entryFile()
                + " · v" + manifest.version());

        JFXButton createButton = new JFXButton(i18n("ayaka.templates.create"));
        createButton.getStyleClass().add("jfx-button-raised");
        createButton.setOnAction(event -> createFromTemplate(manifest));
        createButtons.add(createButton);

        VBox textColumn = new VBox(6, title, description, meta, createButton);
        HBox layout = new HBox(16);
        layout.setAlignment(Pos.TOP_LEFT);
        if (entry.preview() != null) {
            ImageView preview = new ImageView(new Image(new ByteArrayInputStream(entry.preview())));
            preview.setFitWidth(280);
            preview.setPreserveRatio(true);
            preview.setSmooth(true);
            layout.getChildren().add(preview);
        }
        layout.getChildren().add(textColumn);
        HBox.setHgrow(textColumn, Priority.ALWAYS);

        ComponentList card = new ComponentList();
        card.getContent().add(layout);
        return card;
    }

    // ------------------------------------------------------------------
    // One-click creation
    // ------------------------------------------------------------------

    /// Starts the one-click creation of a project from the template on
    /// the I/O scheduler; requires a logged-in local user.
    private void createFromTemplate(TemplateManifest manifest) {
        if (busy) {
            return;
        }
        LocalUser currentUser = LocalAccounts.session().current();
        if (currentUser == null) {
            Controllers.dialog(i18n("ayaka.account.login_required"),
                    i18n("ayaka.templates.title"), MessageDialogPane.MessageType.WARNING);
            return;
        }
        busy = true;
        for (JFXButton button : createButtons) {
            button.setDisable(true);
        }
        resultHint.setVisible(false);
        resultHint.setManaged(false);
        progressHint.setText(i18n("ayaka.templates.creating"));
        progressHint.setVisible(true);
        progressHint.setManaged(true);

        String localUserName = currentUser.getUserName();
        Schedulers.io().execute(() -> {
            try {
                TemplateUploadService.CreateResult result =
                        TemplateUploadService.createProjectFromTemplate(manifest, localUserName, null,
                                message -> FXUtils.runInFX(() -> progressHint.setText(message)));
                LOG.info("[AyakaLeaf] template '" + manifest.id() + "' created project " + result.projectId());
                FXUtils.runInFX(() -> finishCreation(result));
            } catch (TemplateException | OverleafAccountException | OverleafWebException failure) {
                LOG.warning("[AyakaLeaf] template creation failed for '" + manifest.id() + "'", failure);
                FXUtils.runInFX(() -> finishCreationWithError(failure.getMessage()));
            }
        });
    }

    /// Ends a successful creation: buttons re-enabled, progress hidden,
    /// success (and rename) hint shown, workbench opened on the project.
    private void finishCreation(TemplateUploadService.CreateResult result) {
        busy = false;
        for (JFXButton button : createButtons) {
            button.setDisable(false);
        }
        progressHint.setVisible(false);
        progressHint.setManaged(false);

        String message = i18n("ayaka.templates.created", result.projectName(), result.templateTitle());
        if (result.renamed()) {
            message = i18n("ayaka.templates.duplicated", result.requestedName(), result.projectName())
                    + "\n" + message;
        }
        resultHint = replaceHint(statusCard, resultHint, MessageDialogPane.MessageType.SUCCESS, message);
        resultHint.setVisible(true);
        resultHint.setManaged(true);

        // US1 AC1: the created project opens directly in the workbench.
        WorkbenchWindow.openProject(result.projectId());
    }

    /// Ends a failed creation: buttons re-enabled, progress hidden, the
    /// localized failure reason shown; the page stays usable (FR-004).
    private void finishCreationWithError(@Nullable String reason) {
        busy = false;
        for (JFXButton button : createButtons) {
            button.setDisable(false);
        }
        progressHint.setVisible(false);
        progressHint.setManaged(false);

        String message = i18n("ayaka.templates.failed") + "\n" + (reason == null ? "" : reason);
        resultHint = replaceHint(statusCard, resultHint, MessageDialogPane.MessageType.ERROR, message);
        resultHint.setVisible(true);
        resultHint.setManaged(true);
    }

    /// Replaces a hint in place because its icon and style class are
    /// fixed at [HintPane] construction.
    private HintPane replaceHint(ComponentList card, HintPane current,
                                 MessageDialogPane.MessageType type, String text) {
        HintPane replacement = new HintPane(type);
        replacement.setText(text);
        replacement.setVisible(current.isVisible());
        replacement.setManaged(current.isManaged());
        int index = card.getContent().indexOf(current);
        card.getContent().set(index, replacement);
        return replacement;
    }

    /// One loaded template with its preview image bytes (`null` when the
    /// preview resource is missing — the card renders without an image).
    private record TemplateEntry(TemplateManifest manifest, byte @Nullable [] preview) {
    }

    @Override
    public ReadOnlyObjectProperty<State> stateProperty() {
        return state.getReadOnlyProperty();
    }
}
