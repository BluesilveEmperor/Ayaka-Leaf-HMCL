// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ui.ayaka;

import com.jfoenix.controls.JFXButton;
import com.jfoenix.controls.JFXTextField;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.bluesilveemperor.hmcl.ayaka.LocalAccounts;
import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccountException;
import org.bluesilveemperor.hmcl.ayakaleaf.container.NoEngineException;
import org.bluesilveemperor.hmcl.ayakaleaf.localuser.LocalUser;
import org.bluesilveemperor.hmcl.ayakaleaf.packages.PackageFileEntry;
import org.bluesilveemperor.hmcl.ayakaleaf.packages.TeXPackage;
import org.bluesilveemperor.hmcl.ayakaleaf.packages.TeXPackageService;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafException;
import org.bluesilveemperor.hmcl.ayakaleaf.service.CancelToken;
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

import java.util.ArrayList;
import java.util.List;

import static org.bluesilveemperor.hmcl.util.i18n.I18n.i18n;
import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The TeX package-management page (US2): graphical search of the
/// container's TeX Live packages (result cap with a refine-keyword hint),
/// per-package install/uninstall with progress (collection entries'
/// uninstall stays grayed and needs a confirmation otherwise), and the
/// three-step "put into project" wizard — select project, confirm the
/// file manifest, then the copy result (FR-005..FR-010).
///
/// Every engine/web operation runs on the I/O scheduler through
/// [TeXPackageService]; the page itself only orchestrates the FX state.
/// The wizard resolves same-name conflicts all-or-nothing: after the
/// user's explicit overwrite confirmation the conflicting files are
/// replaced, a cancelled confirmation leaves the project untouched.
@NotNullByDefault
public class PackagePage extends SpinnerPane implements DecoratorPage {

    /// The navigation-bar state supplied by this page.
    private final ReadOnlyObjectWrapper<State> state =
            new ReadOnlyObjectWrapper<>(State.fromTitle(i18n("ayaka.packages.title")));

    /// The page content column.
    private final VBox content;

    /// The main view: the search card and the package cards.
    private final VBox mainView;

    /// The put-into-project wizard view, swapped in while a wizard runs.
    private final VBox wizardView;

    /// The search box card: the keyword field, the search button and the
    /// status hint.
    private final ComponentList searchCard;

    /// The package keyword field.
    private JFXTextField searchField;

    /// The status hint of the main view (searching / failed / unavailable /
    /// refine-keyword notice / last operation outcome).
    private HintPane statusHint;

    /// The container of the per-package cards.
    private final VBox resultsBox;

    /// Every actionable button of the main view, disabled while an
    /// operation runs.
    private final List<JFXButton> actionButtons = new ArrayList<>();

    /// Whether a package operation or the wizard is in flight.
    private boolean busy;

    /// The package put into the project by the running wizard.
    private @Nullable TeXPackage wizardPackage;

    /// The current local user's web client of the running wizard.
    private @Nullable OverleafWebClient wizardClient;

    /// The wizard's chosen project id.
    private @Nullable String wizardProjectId;

    /// The manifest of the wizard's chosen package.
    private List<PackageFileEntry> wizardEntries = List.of();

    /// The wizard's step card, rebuilt per step.
    private @Nullable ComponentList wizardCard;

    /// The wizard's status hint.
    private HintPane wizardHint;

    /// The wizard's primary (start) button, re-enabled when an overwrite
    /// confirmation is declined.
    private @Nullable JFXButton wizardStartButton;

    /// Creates the page and starts listing the installed packages.
    public PackagePage() {
        content = new VBox();
        content.getStyleClass().add("spinner-pane-content");
        ScrollPane scrollPane = new ScrollPane(content);
        scrollPane.setFitToWidth(true);
        FXUtils.smoothScrolling(scrollPane);
        setContent(scrollPane);
        hideSpinner();

        resultsBox = new VBox();
        searchCard = buildSearchCard();
        mainView = new VBox(searchCard, resultsBox);
        wizardView = new VBox();
        content.getChildren().add(mainView);

        // Initial listing: the installed packages (empty keyword).
        runSearch();
    }

    /// Builds the search card: the keyword field, the search button and
    /// the status hint.
    private ComponentList buildSearchCard() {
        searchField = new JFXTextField();
        searchField.setPromptText(i18n("ayaka.packages.search_hint"));

        JFXButton searchButton = new JFXButton(i18n("search"));
        searchButton.getStyleClass().add("jfx-button-raised");
        actionButtons.add(searchButton);

        Runnable search = this::runSearch;
        searchField.setOnAction(event -> search.run());
        searchButton.setOnAction(event -> search.run());

        statusHint = new HintPane(MessageType.INFO);
        statusHint.setText(i18n("ayaka.packages.placeholder"));

        HBox searchRow = new HBox(8, searchField, searchButton);
        searchRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(searchField, Priority.ALWAYS);

        ComponentList card = new ComponentList();
        card.getContent().addAll(searchRow, statusHint);
        return card;
    }

    // ------------------------------------------------------------------
    // Search
    // ------------------------------------------------------------------

    /// Runs the package search on the I/O scheduler; an empty keyword
    /// lists the installed packages.
    private void runSearch() {
        if (busy) {
            return;
        }
        beginBusy();
        String keyword = searchField.getText();
        resultsBox.getChildren().clear();
        statusHint = replaceHint(searchCard, statusHint, MessageType.INFO, i18n("ayaka.packages.searching"));
        Schedulers.io().execute(() -> {
            try {
                List<TeXPackage> results = TeXPackageService.search(keyword, TeXPackageService.SEARCH_LIMIT);
                FXUtils.runInFX(() -> showResults(results));
            } catch (NoEngineException missing) {
                FXUtils.runInFX(() -> showMainStatus(MessageType.WARNING, i18n("ayaka.packages.unavailable")));
            } catch (AyakaleafException | RuntimeException failure) {
                LOG.warning("[AyakaLeaf] package search failed for '" + keyword.trim() + "'", failure);
                FXUtils.runInFX(() -> showMainStatus(MessageType.ERROR,
                        i18n("ayaka.packages.search_failed") + "\n" + failure.getMessage()));
            }
        });
    }

    /// Renders the search results and the matching status hint (empty
    /// result, refine-keyword notice when the cap was hit).
    private void showResults(List<TeXPackage> results) {
        endBusy();
        if (results.isEmpty()) {
            statusHint = replaceHint(searchCard, statusHint, MessageType.INFO,
                    i18n("ayaka.packages.search.empty"));
        } else if (results.size() >= TeXPackageService.SEARCH_LIMIT) {
            statusHint = replaceHint(searchCard, statusHint, MessageType.WARNING,
                    i18n("ayaka.packages.search_truncated", results.size()));
        } else {
            statusHint = replaceHint(searchCard, statusHint, MessageType.INFO,
                    i18n("ayaka.packages.placeholder"));
        }
        for (TeXPackage pkg : results) {
            resultsBox.getChildren().add(buildPackageCard(new PackageRow(pkg)));
        }
    }

    /// Ends a failed search and shows the localized status.
    private void showMainStatus(MessageType type, String text) {
        endBusy();
        statusHint = replaceHint(searchCard, statusHint, type, text);
    }

    /// Builds one package card: the name with its state badge, the
    /// description and the action buttons.
    private ComponentList buildPackageCard(PackageRow row) {
        TeXPackage pkg = row.pkg;

        Label name = new Label(pkg.name());
        name.getStyleClass().add("bold-label");

        Label badge = row.badge;

        HBox titleRow = new HBox(8, name, badge);
        titleRow.setAlignment(Pos.CENTER_LEFT);

        HBox actionsRow = new HBox(8, row.actionButton, row.putButton);
        actionsRow.setAlignment(Pos.CENTER_LEFT);

        VBox column = new VBox(6, titleRow);
        if (!pkg.shortDescription().isEmpty()) {
            Label description = new Label(pkg.shortDescription());
            description.setWrapText(true);
            column.getChildren().add(description);
        }
        column.getChildren().add(actionsRow);

        ComponentList card = new ComponentList();
        card.getContent().add(column);
        return card;
    }

    // ------------------------------------------------------------------
    // Install / remove
    // ------------------------------------------------------------------

    /// Installs one package on the I/O scheduler with the staged progress
    /// in the status hint.
    private void installPackage(PackageRow row) {
        if (busy) {
            return;
        }
        beginBusy();
        String name = row.pkg.name();
        statusHint = replaceHint(searchCard, statusHint, MessageType.INFO,
                i18n("ayaka.packages.installing", name));
        Schedulers.io().execute(() -> {
            try {
                TeXPackageService.OperationResult result = TeXPackageService.install(List.of(name),
                        line -> FXUtils.runInFX(() -> statusHint.setText(line)));
                FXUtils.runInFX(() -> finishInstall(row, result));
            } catch (NoEngineException | RuntimeException failure) {
                LOG.warning("[AyakaLeaf] package install failed for '" + name + "'", failure);
                FXUtils.runInFX(() -> showMainStatus(MessageType.ERROR,
                        i18n("ayaka.packages.install.failed", name) + "\n" + failure.getMessage()));
            }
        });
    }

    /// Ends an install: the row flips to "installed" on success, the
    /// status hint carries the outcome.
    private void finishInstall(PackageRow row, TeXPackageService.OperationResult result) {
        endBusy();
        if (result.success()) {
            row.setInstalled(true);
            statusHint = replaceHint(searchCard, statusHint, MessageType.SUCCESS,
                    i18n("ayaka.packages.install.done", row.pkg.name()));
        } else {
            statusHint = replaceHint(searchCard, statusHint, MessageType.ERROR,
                    i18n("ayaka.packages.install.failed", row.pkg.name()) + "\n" + result.output());
        }
    }

    /// Confirms a removal (collections are refused outright), then runs
    /// it on the I/O scheduler.
    private void confirmRemove(PackageRow row) {
        if (row.pkg.isCollection()) {
            statusHint = replaceHint(searchCard, statusHint, MessageType.WARNING,
                    i18n("ayaka.packages.remove.collection", row.pkg.name(), row.pkg.category()));
            return;
        }
        Controllers.confirm(i18n("ayaka.packages.remove.confirm", row.pkg.name()),
                i18n("ayaka.packages.title"),
                () -> removePackage(row), null);
    }

    /// Removes one package on the I/O scheduler with the staged progress
    /// in the status hint.
    private void removePackage(PackageRow row) {
        if (busy) {
            return;
        }
        beginBusy();
        String name = row.pkg.name();
        statusHint = replaceHint(searchCard, statusHint, MessageType.INFO,
                i18n("ayaka.packages.removing", name));
        Schedulers.io().execute(() -> {
            try {
                TeXPackageService.OperationResult result = TeXPackageService.remove(name,
                        line -> FXUtils.runInFX(() -> statusHint.setText(line)));
                FXUtils.runInFX(() -> finishRemove(row, result));
            } catch (NoEngineException | AyakaleafException failure) {
                LOG.warning("[AyakaLeaf] package remove failed for '" + name + "'", failure);
                FXUtils.runInFX(() -> showMainStatus(MessageType.ERROR,
                        i18n("ayaka.packages.remove.failed", name) + "\n" + failure.getMessage()));
            }
        });
    }

    /// Ends a removal: the row flips to "not installed" on success, the
    /// status hint carries the outcome.
    private void finishRemove(PackageRow row, TeXPackageService.OperationResult result) {
        endBusy();
        if (result.success()) {
            row.setInstalled(false);
            statusHint = replaceHint(searchCard, statusHint, MessageType.SUCCESS,
                    i18n("ayaka.packages.remove.done", row.pkg.name()));
        } else {
            statusHint = replaceHint(searchCard, statusHint, MessageType.ERROR,
                    i18n("ayaka.packages.remove.failed", row.pkg.name()) + "\n" + result.output());
        }
    }

    // ------------------------------------------------------------------
    // Put into project wizard
    // ------------------------------------------------------------------

    /// Starts the put-into-project wizard: requires a logged-in local
    /// user, loads the project list on the I/O scheduler, then swaps the
    /// wizard view in.
    private void startPutWizard(PackageRow row) {
        if (busy) {
            return;
        }
        LocalUser currentUser = LocalAccounts.session().current();
        if (currentUser == null) {
            Controllers.dialog(i18n("ayaka.account.login_required"),
                    i18n("ayaka.packages.title"), MessageType.WARNING);
            return;
        }
        beginBusy();
        wizardPackage = row.pkg;
        String localUserName = currentUser.getUserName();
        showWizardStep(MessageType.INFO, i18n("ayaka.packages.put.loading_projects"));
        Schedulers.io().execute(() -> {
            try {
                OverleafWebClient client = OverleafWebClient.forLocalUser(localUserName);
                List<OverleafWebClient.ProjectSummary> projects = client.listProjects();
                FXUtils.runInFX(() -> showProjectSelection(client, projects));
            } catch (OverleafAccountException | OverleafWebException failure) {
                LOG.warning("[AyakaLeaf] failed to list projects for the package wizard", failure);
                FXUtils.runInFX(() -> wizardFailed(failure.getMessage()));
            }
        });
    }

    /// Wizard step 1: one clickable row per project; clicking a project
    /// continues with it.
    private void showProjectSelection(OverleafWebClient client,
                                      List<OverleafWebClient.ProjectSummary> projects) {
        wizardClient = client;
        wizardView.getChildren().clear();

        ComponentList card = new ComponentList();
        wizardHint = new HintPane(MessageType.INFO);
        wizardHint.setText(i18n("ayaka.packages.put.select_project"));
        card.getContent().add(wizardHint);

        for (OverleafWebClient.ProjectSummary project : projects) {
            Label name = new Label(project.name());
            name.getStyleClass().add("bold-label");

            Label updated = new Label(project.lastUpdated() == null ? "" : project.lastUpdated());
            updated.setOpacity(0.6);

            HBox row = new HBox(12, name, updated);
            row.setAlignment(Pos.CENTER_LEFT);
            HBox.setHgrow(updated, Priority.NEVER);
            row.setCursor(Cursor.HAND);
            row.setOnMouseClicked(event -> selectProject(project));
            card.getContent().add(row);
        }

        JFXButton cancelButton = new JFXButton(i18n("button.cancel"));
        cancelButton.setOnAction(event -> cancelWizard());
        HBox buttonsRow = new HBox(8, cancelButton);
        buttonsRow.setAlignment(Pos.CENTER_LEFT);
        card.getContent().add(buttonsRow);

        wizardView.getChildren().add(card);
    }

    /// Wizard step 1 → 2: loads the package's file manifest on the I/O
    /// scheduler for the chosen project.
    private void selectProject(OverleafWebClient.ProjectSummary project) {
        TeXPackage pkg = wizardPackage;
        if (pkg == null) {
            cancelWizard();
            return;
        }
        wizardProjectId = project.id();
        showWizardStep(MessageType.INFO, i18n("ayaka.packages.put.loading_manifest"));
        Schedulers.io().execute(() -> {
            try {
                List<PackageFileEntry> entries = TeXPackageService.listLoadableFiles(pkg.name());
                FXUtils.runInFX(() -> showManifest(entries));
            } catch (NoEngineException | AyakaleafException failure) {
                LOG.warning("[AyakaLeaf] failed to list the manifest of '" + pkg.name() + "'", failure);
                FXUtils.runInFX(() -> wizardFailed(failure.getMessage()));
            }
        });
    }

    /// Wizard step 2: the file manifest — every entry with its kind
    /// (LaTeX file / font / excluded with reason) and the start/back
    /// actions.
    private void showManifest(List<PackageFileEntry> entries) {
        wizardEntries = entries;
        wizardView.getChildren().clear();

        ComponentList card = new ComponentList();
        wizardCard = card;

        int includedCount = 0;
        for (PackageFileEntry entry : entries) {
            if (entry.isIncluded()) {
                includedCount++;
            }
        }

        if (includedCount == 0) {
            wizardHint = new HintPane(MessageType.WARNING);
            wizardHint.setText(i18n("ayaka.packages.put.none"));
            card.getContent().add(wizardHint);
        } else {
            Label title = new Label(i18n("ayaka.packages.put.confirm_title"));
            title.getStyleClass().add("bold-label");
            card.getContent().add(title);

            wizardHint = new HintPane(MessageType.INFO);
            wizardHint.setText(i18n("ayaka.packages.put.confirm_hint", includedCount));
            card.getContent().add(wizardHint);

            for (PackageFileEntry entry : entries) {
                Label target = new Label(entry.relativeTarget());
                Label kind = new Label(kindText(entry));
                if (entry.kind() == PackageFileEntry.Kind.EXCLUDED) {
                    target.setOpacity(0.6);
                    kind.setOpacity(0.6);
                }
                HBox row = new HBox(12, target, kind);
                row.setAlignment(Pos.CENTER_LEFT);
                HBox.setHgrow(target, Priority.ALWAYS);
                card.getContent().add(row);
            }
        }

        JFXButton startButton = new JFXButton(i18n("ayaka.packages.put.start"));
        startButton.getStyleClass().add("jfx-button-raised");
        startButton.setDisable(includedCount == 0);
        startButton.setOnAction(event -> prepareCopy());
        wizardStartButton = startButton;

        JFXButton backButton = new JFXButton(i18n("ayaka.packages.put.back"));
        backButton.setOnAction(event -> backToProjectSelection());

        JFXButton cancelButton = new JFXButton(i18n("button.cancel"));
        cancelButton.setOnAction(event -> cancelWizard());

        HBox buttonsRow = new HBox(8, startButton, backButton, cancelButton);
        buttonsRow.setAlignment(Pos.CENTER_LEFT);
        card.getContent().add(buttonsRow);

        wizardView.getChildren().add(card);
    }

    /// Returns the localized kind label of one manifest entry.
    private static String kindText(PackageFileEntry entry) {
        return switch (entry.kind()) {
            case TEX -> i18n("ayaka.packages.put.kind.tex");
            case FONT -> i18n("ayaka.packages.put.kind.font");
            case EXCLUDED -> i18n("ayaka.packages.put.kind.excluded", entry.excludeReason());
        };
    }

    /// Wizard step 2 → 3: resolves the same-name conflicts of the chosen
    /// project on the I/O scheduler; conflicts ask for an explicit
    /// all-or-nothing overwrite confirmation (FR-009).
    private void prepareCopy() {
        OverleafWebClient client = wizardClient;
        String projectId = wizardProjectId;
        List<PackageFileEntry> entries = wizardEntries;
        if (client == null || projectId == null || entries.isEmpty()) {
            cancelWizard();
            return;
        }
        if (wizardStartButton != null) {
            wizardStartButton.setDisable(true);
        }
        wizardHint = replaceHint(wizardCard, wizardHint, MessageType.INFO,
                i18n("ayaka.packages.put.copying"));
        Schedulers.io().execute(() -> {
            try {
                List<String> conflicts = TeXPackageService.findConflictingFiles(client, projectId, entries);
                if (conflicts.isEmpty()) {
                    doCopy(false);
                } else {
                    FXUtils.runInFX(() -> askOverwrite(conflicts));
                }
            } catch (OverleafWebException failure) {
                LOG.warning("[AyakaLeaf] failed to resolve conflicts for the package copy", failure);
                FXUtils.runInFX(() -> wizardFailed(failure.getMessage()));
            }
        });
    }

    /// Asks the all-or-nothing overwrite question; declining keeps the
    /// manifest step and writes nothing.
    private void askOverwrite(List<String> conflicts) {
        Controllers.confirm(i18n("ayaka.packages.put.overwrite", conflicts.size()),
                i18n("ayaka.packages.title"),
                () -> Schedulers.io().execute(() -> doCopy(true)),
                () -> {
                    if (wizardStartButton != null) {
                        wizardStartButton.setDisable(false);
                    }
                });
    }

    /// Wizard step 3: copies the files into the project on the I/O
    /// scheduler through [TeXPackageService].
    private void doCopy(boolean overwriteConflicts) {
        TeXPackage pkg = wizardPackage;
        OverleafWebClient client = wizardClient;
        String projectId = wizardProjectId;
        if (pkg == null || client == null || projectId == null) {
            FXUtils.runInFX(this::cancelWizard);
            return;
        }
        try {
            int copied = TeXPackageService.putIntoProject(pkg.name(), projectId, client, wizardEntries,
                    overwriteConflicts, line -> FXUtils.runInFX(() -> wizardHint.setText(line)),
                    new CancelToken());
            LOG.info("[AyakaLeaf] package '" + pkg.name() + "' put " + copied
                    + " file(s) into project " + projectId);
            FXUtils.runInFX(() -> copyDone(copied));
        } catch (NoEngineException | AyakaleafException | OverleafWebException failure) {
            LOG.warning("[AyakaLeaf] package copy into project failed for '" + pkg.name() + "'", failure);
            FXUtils.runInFX(() -> wizardFailed(failure.getMessage()));
        }
    }

    /// Ends a successful copy: the result hint and a single back action.
    private void copyDone(int copied) {
        wizardHint = replaceHint(wizardCard, wizardHint, MessageType.SUCCESS,
                i18n("ayaka.packages.put.done", copied));
        if (wizardCard != null) {
            int lastIndex = wizardCard.getContent().size() - 1;
            HBox buttonsRow = new HBox(8);
            buttonsRow.setAlignment(Pos.CENTER_LEFT);
            JFXButton backButton = new JFXButton(i18n("ayaka.packages.put.back"));
            backButton.setOnAction(event -> cancelWizard());
            buttonsRow.getChildren().add(backButton);
            wizardCard.getContent().set(lastIndex, buttonsRow);
        }
    }

    /// Re-enters step 1 without refetching the project list.
    private void backToProjectSelection() {
        OverleafWebClient client = wizardClient;
        if (client == null) {
            cancelWizard();
            return;
        }
        String localUserName = LocalAccounts.session().current() != null
                ? LocalAccounts.session().current().getUserName() : "";
        showWizardStep(MessageType.INFO, i18n("ayaka.packages.put.loading_projects"));
        Schedulers.io().execute(() -> {
            try {
                List<OverleafWebClient.ProjectSummary> projects = client.listProjects();
                FXUtils.runInFX(() -> showProjectSelection(client, projects));
            } catch (OverleafWebException failure) {
                LOG.warning("[AyakaLeaf] failed to reload the project list", failure);
                FXUtils.runInFX(() -> wizardFailed(failure.getMessage()));
            }
        });
    }

    /// Ends a failed wizard step: the localized failure reason and a
    /// single back action; nothing was written on a declined overwrite.
    private void wizardFailed(@Nullable String reason) {
        if (wizardCard == null) {
            showWizardStep(MessageType.ERROR, i18n("ayaka.packages.put.failed")
                    + "\n" + (reason == null ? "" : reason));
            return;
        }
        wizardHint = replaceHint(wizardCard, wizardHint, MessageType.ERROR,
                i18n("ayaka.packages.put.failed") + "\n" + (reason == null ? "" : reason));
        if (wizardStartButton != null) {
            wizardStartButton.setDisable(false);
        }
    }

    /// Rebuilds the wizard view with a fresh single-hint step card.
    private void showWizardStep(MessageType type, String text) {
        wizardView.getChildren().clear();
        wizardCard = new ComponentList();
        wizardHint = new HintPane(type);
        wizardHint.setText(text);
        wizardCard.getContent().add(wizardHint);
        wizardView.getChildren().add(wizardCard);
        if (!content.getChildren().contains(wizardView)) {
            content.getChildren().setAll(wizardView);
        }
    }

    /// Exits the wizard and returns to the main view.
    private void cancelWizard() {
        wizardPackage = null;
        wizardClient = null;
        wizardProjectId = null;
        wizardEntries = List.of();
        wizardCard = null;
        wizardStartButton = null;
        wizardView.getChildren().clear();
        content.getChildren().setAll(mainView);
        endBusy();
    }

    // ------------------------------------------------------------------
    // Shared helpers
    // ------------------------------------------------------------------

    /// Disables every main-view action while an operation runs.
    private void beginBusy() {
        busy = true;
        searchField.setDisable(true);
        for (JFXButton button : actionButtons) {
            button.setDisable(true);
        }
    }

    /// Re-enables every main-view action.
    private void endBusy() {
        busy = false;
        searchField.setDisable(false);
        for (JFXButton button : actionButtons) {
            button.setDisable(false);
        }
    }

    /// Replaces a hint in place because its icon and style class are
    /// fixed at [HintPane] construction.
    private HintPane replaceHint(@Nullable ComponentList card, HintPane current,
                                 MessageType type, String text) {
        HintPane replacement = new HintPane(type);
        replacement.setText(text);
        if (card != null) {
            int index = card.getContent().indexOf(current);
            replacement.setVisible(current.isVisible());
            replacement.setManaged(current.isManaged());
            card.getContent().set(index, replacement);
        }
        return replacement;
    }

    /// One package row of the results: the immutable package data plus
    /// the live installed state mirrored into the badge and the action
    /// button.
    private final class PackageRow {

        /// The immutable package data.
        final TeXPackage pkg;

        /// The state badge label (collection / installed / not installed).
        final Label badge = new Label();

        /// The install/remove action button.
        final JFXButton actionButton = new JFXButton();

        /// The put-into-project action button.
        final JFXButton putButton = new JFXButton();

        /// The live installed state.
        boolean installed;

        /// Creates the row and wires its actions.
        PackageRow(TeXPackage pkg) {
            this.pkg = pkg;
            this.installed = pkg.installed();
            putButton.setText(i18n("ayaka.packages.put_into_project"));
            putButton.setOnAction(event -> startPutWizard(this));
            actionButtons.add(actionButton);
            actionButtons.add(putButton);
            refresh();
        }

        /// Refreshes the badge and the action button from the live state.
        void refresh() {
            if (installed) {
                badge.setText(i18n("ayaka.packages.installed"));
                actionButton.setText(i18n("ayaka.packages.remove"));
                actionButton.setDisable(pkg.isCollection());
                actionButton.setOnAction(event -> confirmRemove(this));
            } else {
                badge.setText(i18n("ayaka.packages.not_installed"));
                actionButton.setText(i18n("ayaka.packages.install"));
                actionButton.setDisable(false);
                actionButton.setOnAction(event -> installPackage(this));
            }
            if (pkg.isCollection()) {
                badge.setText(i18n("ayaka.packages.collection"));
            }
        }

        /// Updates the live installed state after an operation.
        void setInstalled(boolean value) {
            installed = value;
            refresh();
        }
    }

    @Override
    public ReadOnlyObjectProperty<State> stateProperty() {
        return state.getReadOnlyProperty();
    }
}
