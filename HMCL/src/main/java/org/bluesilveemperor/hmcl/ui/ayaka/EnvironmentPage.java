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
import org.bluesilveemperor.hmcl.ayakaleaf.envcheck.CheckItem;
import org.bluesilveemperor.hmcl.ayakaleaf.envcheck.EnvironmentCheckService;
import org.bluesilveemperor.hmcl.task.Schedulers;
import org.bluesilveemperor.hmcl.ui.Controllers;
import org.bluesilveemperor.hmcl.ui.FXUtils;
import org.bluesilveemperor.hmcl.ui.construct.ComponentList;
import org.bluesilveemperor.hmcl.ui.construct.HintPane;
import org.bluesilveemperor.hmcl.ui.construct.MessageDialogPane;
import org.bluesilveemperor.hmcl.ui.construct.SpinnerPane;
import org.bluesilveemperor.hmcl.ui.decorator.DecoratorPage;
import org.jetbrains.annotations.NotNullByDefault;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.bluesilveemperor.hmcl.util.i18n.I18n.i18n;

/// The environment self-check page (US10, FR-039–FR-041): probes every
/// platform container engine, marks missing items with their repair
/// guidance, runs the official fix command for automatically repairable
/// items, and offers a one-click re-check.
///
/// An all-green run persists the passed marker (FR-040), so the deploy and
/// start gates on the service page fast-pass afterwards. Items whose fix
/// awaits a system reboot are shown as "reboot required" instead of being
/// misreported as failures by an immediate re-check (FR-039). The check is
/// stateless and can be retried at any time.
@NotNullByDefault
public class EnvironmentPage extends SpinnerPane implements DecoratorPage {

    /// The navigation-bar state supplied by this page.
    ///
    /// `fromTitle` keeps the page backable like every other page, so the
    /// decorator title bar shows the back arrow (returning to the previous
    /// page) and the title aligns with it.
    private final ReadOnlyObjectWrapper<State> state =
            new ReadOnlyObjectWrapper<>(State.fromTitle(i18n("ayaka.envcheck.title")));

    /// The page content column.
    private final VBox content;

    /// The overall status line above the check list.
    private HintPane statusHint;

    /// The button re-running every check.
    private JFXButton recheckButton;

    /// The per-engine check rows.
    private final VBox itemList = new VBox();

    /// Whether a check or fix run is in flight, guarding the action buttons.
    private boolean busy;

    /// The engine ids whose official fix command ran but still await a
    /// system reboot before they can pass a re-check (FR-039). In-memory
    /// only: after the actual reboot, a fresh check clears the entry as
    /// soon as the engine probes available.
    private final Set<String> pendingRebootIds = new HashSet<>();

    /// Creates the environment self-check page and starts the first check.
    public EnvironmentPage() {
        content = new VBox();
        content.getStyleClass().add("spinner-pane-content");
        ScrollPane scrollPane = new ScrollPane(content);
        scrollPane.setFitToWidth(true);
        FXUtils.smoothScrolling(scrollPane);
        setContent(scrollPane);

        content.getChildren().add(buildCheckCard());

        // The first open starts a check right away, so both the first-launch
        // auto jump (FR-040) and every manual entry show live results.
        runCheck();
        hideSpinner();
    }

    /// Builds the check list card: intro, overall status, per-engine rows
    /// and the re-check action.
    private ComponentList buildCheckCard() {
        HintPane introHint = new HintPane(MessageDialogPane.MessageType.INFO);
        introHint.setText(i18n("ayaka.envcheck.placeholder"));

        statusHint = new HintPane(MessageDialogPane.MessageType.INFO);
        statusHint.setText(EnvironmentCheckService.lastCheckPassed()
                ? i18n("ayaka.envcheck.passed_before")
                : i18n("ayaka.envcheck.checking"));

        recheckButton = new JFXButton(i18n("ayaka.envcheck.recheck"));
        recheckButton.getStyleClass().add("jfx-button-raised");
        recheckButton.setOnAction(event -> runCheck());

        HBox actions = new HBox(8, recheckButton);
        actions.setAlignment(Pos.CENTER_LEFT);

        ComponentList card = new ComponentList();
        card.getContent().addAll(introHint, statusHint, itemList, actions);
        return card;
    }

    /// Runs every engine check on the I/O scheduler and rebuilds the rows;
    /// an all-green run persists the passed marker (FR-040).
    private void runCheck() {
        if (busy) {
            return;
        }
        busy = true;
        recheckButton.setDisable(true);
        statusHint.setText(i18n("ayaka.envcheck.checking"));

        Schedulers.io().execute(() -> {
            List<CheckItem> items = EnvironmentCheckService.checkAll();
            boolean allAvailable = EnvironmentCheckService.allAvailable(items);
            if (allAvailable) {
                EnvironmentCheckService.markPassed();
            } else {
                EnvironmentCheckService.clearPassedMarker();
            }
            FXUtils.runInFX(() -> {
                busy = false;
                recheckButton.setDisable(false);
                updateItemRows(items, allAvailable);
            });
        });
    }

    /// Replaces the check rows from a fresh run and updates the overall status.
    private void updateItemRows(List<CheckItem> items, boolean allAvailable) {
        itemList.getChildren().clear();
        for (CheckItem item : items) {
            // A reboot-pending item that now probes available made the reboot
            // take effect; drop the pending marker.
            if (item.available()) {
                pendingRebootIds.remove(item.id());
            }
            itemList.getChildren().add(buildItemRow(item));
        }
        statusHint.setText(items.isEmpty()
                ? i18n("ayaka.envcheck.no_candidate")
                : allAvailable ? i18n("ayaka.envcheck.pass") : i18n("ayaka.envcheck.fail"));
    }

    /// Builds one engine row: name and status chip on top, the version or
    /// failure reason below, the repair guidance for missing items, and the
    /// official fix button for automatically repairable items (FR-039).
    private HBox buildItemRow(CheckItem item) {
        boolean rebootPending = pendingRebootIds.contains(item.id()) && !item.available();

        Label nameLabel = new Label(item.name());
        nameLabel.getStyleClass().add("bold-label");

        Label statusLabel = new Label(rebootPending
                ? i18n("ayaka.envcheck.need_reboot")
                : item.available() ? i18n("ayaka.envcheck.pass") : i18n("ayaka.envcheck.fail"));
        statusLabel.getStyleClass().add("secondary-label");

        Label detailLabel = new Label(rebootPending ? i18n("ayaka.envcheck.reboot_pending") : item.detail());
        detailLabel.getStyleClass().add("secondary-label");
        detailLabel.setWrapText(true);

        VBox labels = new VBox(4, new HBox(8, nameLabel, statusLabel), detailLabel);
        if (!item.available() && !item.guidance().isEmpty()) {
            HintPane guidanceHint = new HintPane(MessageDialogPane.MessageType.WARNING);
            guidanceHint.setText(item.guidance());
            labels.getChildren().add(guidanceHint);
        }
        HBox.setHgrow(labels, Priority.ALWAYS);

        HBox row = new HBox(8, labels);
        row.setAlignment(Pos.CENTER_LEFT);

        String repairCommand = item.repairCommand();
        if (repairCommand != null) {
            boolean rebootAfterFix = item.repairKind() == CheckItem.RepairKind.RESTART_REQUIRED;
            JFXButton fixButton = new JFXButton(i18n(rebootAfterFix
                    ? "ayaka.envcheck.fix.reboot" : "ayaka.envcheck.fix.auto"));
            fixButton.getStyleClass().add("jfx-button-border");
            fixButton.setOnAction(event -> fixItem(item));
            row.getChildren().add(fixButton);
        }
        return row;
    }

    /// Runs the official fix command of an automatically repairable item
    /// after a confirmation (FR-039). A submitted fix is followed by a
    /// re-check; reboot-requiring items are flagged beforehand so the
    /// re-check shows "reboot required" instead of a fresh failure.
    private void fixItem(CheckItem item) {
        String command = item.repairCommand();
        if (busy || command == null) {
            return;
        }
        Controllers.confirm(i18n("ayaka.envcheck.fix.confirm", command), i18n("ayaka.envcheck.title"), () -> {
            busy = true;
            recheckButton.setDisable(true);
            statusHint.setText(i18n("ayaka.envcheck.checking"));

            Schedulers.io().execute(() -> {
                EnvironmentCheckService.RepairOutcome outcome = EnvironmentCheckService.repair(item);
                boolean submitted = outcome.submitted();
                boolean needsReboot = submitted
                        && item.repairKind() == CheckItem.RepairKind.RESTART_REQUIRED;
                String message = outcome.message();
                FXUtils.runInFX(() -> {
                    busy = false;
                    recheckButton.setDisable(false);
                    if (needsReboot) {
                        pendingRebootIds.add(item.id());
                    }
                    Controllers.dialog(message, i18n("ayaka.envcheck.title"),
                            submitted ? MessageDialogPane.MessageType.SUCCESS : MessageDialogPane.MessageType.WARNING);
                    runCheck();
                });
            });
        }, null);
    }

    @Override
    public ReadOnlyObjectProperty<State> stateProperty() {
        return state.getReadOnlyProperty();
    }
}
