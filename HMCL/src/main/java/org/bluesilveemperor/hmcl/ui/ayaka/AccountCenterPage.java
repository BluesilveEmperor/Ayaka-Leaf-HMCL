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
import org.bluesilveemperor.hmcl.ayaka.LocalAccounts;
import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccount;
import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccountException;
import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccountService;
import org.bluesilveemperor.hmcl.ayakaleaf.localuser.LocalUser;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafService;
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

import java.util.List;

import static org.bluesilveemperor.hmcl.util.i18n.I18n.i18n;
import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The local-user account center (US5): the current user card with the
/// service-credential reset, the admin-panel quick entry and, for the
/// local administrator, the local user management list.
///
/// Server credentials are regenerated through
/// [OverleafAccountService#resetPassword] and re-stored in the encrypted
/// credential file; the clear password itself is never displayed or
/// logged. Deleting a local user also removes the bound server account
/// through the admin endpoints; a failed server cleanup keeps the local
/// deletion (the local user is gone either way) but surfaces a warning.
@NotNullByDefault
public class AccountCenterPage extends SpinnerPane implements DecoratorPage {

    /// The navigation-bar state supplied by this page.
    private final ReadOnlyObjectWrapper<State> state =
            new ReadOnlyObjectWrapper<>(new State(i18n("ayaka.account"), null, false, false, false));

    /// The page content column.
    private final VBox content;

    /// The warning card shown when the account system is unavailable.
    private final ComponentList unavailableCard;

    /// The current-user card with the credential reset action.
    private final ComponentList profileCard;

    /// The current-user status line.
    private final HintPane profileHint;

    /// The warning line shown while nobody is logged in.
    private final HintPane loginHint;

    /// The line explaining the credential reset action.
    private final HintPane resetHint;

    /// The button regenerating the server credential of the current user.
    private final JFXButton resetButton;

    /// The admin quick-entry card.
    private final ComponentList adminCard;

    /// The local user management card (administrator only).
    private final ComponentList usersCard;

    /// The user rows of the management list.
    private final VBox userList;

    /// Whether a credential reset is in flight, guarding the button.
    private boolean resetBusy;

    /// Creates the account center.
    public AccountCenterPage() {
        content = new VBox();
        content.getStyleClass().add("spinner-pane-content");
        ScrollPane scrollPane = new ScrollPane(content);
        scrollPane.setFitToWidth(true);
        FXUtils.smoothScrolling(scrollPane);
        setContent(scrollPane);

        HintPane unavailableHint = new HintPane(MessageDialogPane.MessageType.WARNING);
        unavailableHint.setText(i18n("ayaka.account.unavailable"));
        unavailableCard = new ComponentList();
        unavailableCard.getContent().add(unavailableHint);

        profileHint = new HintPane(MessageDialogPane.MessageType.INFO);
        loginHint = new HintPane(MessageDialogPane.MessageType.WARNING);
        loginHint.setText(i18n("ayaka.account.login_required"));
        loginHint.setVisible(false);
        loginHint.setManaged(false);
        resetHint = new HintPane(MessageDialogPane.MessageType.INFO);
        resetHint.setText(i18n("ayaka.account.reset_service_password.log"));
        resetButton = new JFXButton(i18n("ayaka.account.reset_service_password"));
        resetButton.getStyleClass().add("jfx-button-raised");
        resetButton.setOnAction(event -> resetServicePassword());
        profileCard = new ComponentList();
        profileCard.getContent().addAll(profileHint, loginHint, resetHint, resetButton);

        HintPane adminHint = new HintPane(MessageDialogPane.MessageType.INFO);
        adminHint.setText(i18n("ayaka.account.admin_panel.log"));
        JFXButton adminButton = new JFXButton(i18n("ayaka.account.admin_panel"));
        adminButton.getStyleClass().add("jfx-button-border");
        adminButton.setOnAction(event ->
                FXUtils.openLink(AyakaleafService.baseUrl() + "/admin"));
        adminCard = new ComponentList();
        adminCard.getContent().addAll(adminHint, adminButton);

        HintPane manageHint = new HintPane(MessageDialogPane.MessageType.INFO);
        manageHint.setText(i18n("ayaka.account.manage_users.log"));
        userList = new VBox();
        usersCard = new ComponentList();
        usersCard.getContent().addAll(manageHint, userList);

        content.getChildren().addAll(unavailableCard, profileCard, adminCard, usersCard);

        refreshCards();
        hideSpinner();
    }

    @Override
    public ReadOnlyObjectProperty<State> stateProperty() {
        return state.getReadOnlyProperty();
    }

    /// Switches the cards according to the account system state, the
    /// current user and the administrator role.
    private void refreshCards() {
        boolean available = LocalAccounts.isInitialized();
        unavailableCard.setVisible(!available);
        unavailableCard.setManaged(!available);
        profileCard.setVisible(available);
        profileCard.setManaged(available);
        adminCard.setVisible(false);
        adminCard.setManaged(false);
        usersCard.setVisible(false);
        usersCard.setManaged(false);
        if (!available) {
            return;
        }

        LocalUser user = LocalAccounts.currentUser();
        boolean loggedIn = user != null;
        resetButton.setDisable(!loggedIn);
        profileHint.setVisible(loggedIn);
        profileHint.setManaged(loggedIn);
        loginHint.setVisible(!loggedIn);
        loginHint.setManaged(!loggedIn);
        if (!loggedIn) {
            return;
        }
        profileHint.setText(i18n("ayaka.account.current_user", user.getUserName())
                + " (" + roleText(user) + ")");

        boolean admin = user.getRole() == LocalUser.Role.ADMIN;
        adminCard.setVisible(admin);
        adminCard.setManaged(admin);
        usersCard.setVisible(admin);
        usersCard.setManaged(admin);
        if (admin) {
            refreshUserRows();
        }
    }

    /// Rebuilds the local user rows from the store snapshot.
    private void refreshUserRows() {
        List<LocalUser> users = LocalAccounts.userService().list();
        userList.getChildren().clear();
        for (LocalUser user : users) {
            userList.getChildren().add(buildUserRow(user));
        }
    }

    /// Builds one managed-user row: name, role and status on the left,
    /// the disable/enable and delete actions on the right. The current
    /// user cannot disable or delete themselves.
    private HBox buildUserRow(LocalUser user) {
        Label nameLabel = new Label(user.getUserName());
        nameLabel.getStyleClass().add("bold-label");

        boolean disabled = user.getStatus() == LocalUser.Status.DISABLED;
        Label metaLabel = new Label(roleText(user) + " · "
                + (disabled ? i18n("ayaka.account.status_disabled") : i18n("ayaka.account.status_active")));
        metaLabel.getStyleClass().add("secondary-label");

        VBox labels = new VBox(2, nameLabel, metaLabel);
        HBox.setHgrow(labels, Priority.ALWAYS);

        LocalUser current = LocalAccounts.currentUser();
        boolean self = current != null && current.getId().equals(user.getId());

        HBox row = new HBox(8, labels);
        row.setAlignment(Pos.CENTER_LEFT);
        if (!self) {
            JFXButton toggleButton = new JFXButton(disabled
                    ? i18n("ayaka.account.action.enable")
                    : i18n("ayaka.account.action.disable"));
            toggleButton.getStyleClass().add("jfx-button-border");
            toggleButton.setOnAction(event -> toggleDisabled(user, !disabled));

            JFXButton deleteButton = new JFXButton(i18n("ayaka.account.action.delete"));
            deleteButton.getStyleClass().add("jfx-button-border");
            deleteButton.setOnAction(event -> confirmDelete(user));

            row.getChildren().addAll(toggleButton, deleteButton);
        }
        return row;
    }

    /// Returns the localized role text of the user.
    private static String roleText(LocalUser user) {
        return user.getRole() == LocalUser.Role.ADMIN
                ? i18n("ayaka.account.role_admin")
                : i18n("ayaka.account.role_user");
    }

    /// Regenerates the server credential of the current user and
    /// refreshes the cached session cookie, all off the FX thread: the
    /// server account is created when missing (late provisioning after
    /// a failed first attempt), the stored password is regenerated, and
    /// a fresh login caches the new session cookie for the workbench.
    private void resetServicePassword() {
        LocalUser user = LocalAccounts.currentUser();
        if (user == null || resetBusy) {
            return;
        }
        resetBusy = true;
        resetButton.setDisable(true);
        String userName = user.getUserName();
        Schedulers.io().execute(() -> {
            try {
                OverleafAccountService.getOrCreateAccount(userName);
                OverleafAccount account = OverleafAccountService.resetPassword(userName);
                // Re-login so the workbench keeps a fresh session cookie.
                OverleafAccountService.login(userName);
                LOG.info("[AyakaLeaf] server credential reset for local user '" + userName + "' ("
                        + account.email() + ")");
                FXUtils.runInFX(() -> {
                    resetBusy = false;
                    refreshCards();
                    Controllers.dialog(i18n("ayaka.account.reset.success"),
                            i18n("ayaka.account"), MessageDialogPane.MessageType.SUCCESS);
                });
            } catch (OverleafAccountException failure) {
                LOG.warning("[AyakaLeaf] server credential reset failed for '" + userName + "'", failure);
                FXUtils.runInFX(() -> {
                    resetBusy = false;
                    resetButton.setDisable(false);
                    Controllers.dialog(i18n("ayaka.account.operation_failed", failure.getMessage()),
                            i18n("ayaka.account"), MessageDialogPane.MessageType.ERROR);
                });
            }
        });
    }

    /// Enables or disables the given user off the FX thread.
    private void toggleDisabled(LocalUser user, boolean disable) {
        Schedulers.io().execute(() -> {
            LocalAccounts.userService().setDisabled(user.getId(), disable);
            LOG.info("[AyakaLeaf] local user '" + user.getUserName() + "' "
                    + (disable ? "disabled" : "enabled"));
            FXUtils.runInFX(this::refreshUserRows);
        });
    }

    /// Asks for confirmation, then deletes the local user and cleans up
    /// the bound server account off the FX thread.
    private void confirmDelete(LocalUser user) {
        Controllers.dialog(i18n("ayaka.account.delete.confirm", user.getUserName()),
                i18n("ayaka.account"), MessageDialogPane.MessageType.WARNING,
                () -> deleteUser(user));
    }

    /// Deletes the local user record, then removes the bound server
    /// account through the admin endpoints. A failed server cleanup
    /// keeps the completed local deletion but surfaces a warning.
    private void deleteUser(LocalUser user) {
        String userName = user.getUserName();
        Schedulers.io().execute(() -> {
            LocalAccounts.userService().delete(user.getId());
            @Nullable String serverWarning = null;
            try {
                OverleafAccountService.deleteServerAccount(userName);
            } catch (OverleafAccountException serverFailure) {
                LOG.warning("[AyakaLeaf] server account cleanup failed for '" + userName + "'", serverFailure);
                serverWarning = serverFailure.getMessage();
            }
            final String warning = serverWarning;
            FXUtils.runInFX(() -> {
                refreshCards();
                if (warning == null) {
                    Controllers.dialog(i18n("ayaka.account.delete.success", userName),
                            i18n("ayaka.account"), MessageDialogPane.MessageType.SUCCESS);
                } else {
                    Controllers.dialog(i18n("ayaka.account.delete.server_failed", userName, warning),
                            i18n("ayaka.account"), MessageDialogPane.MessageType.WARNING);
                }
            });
        });
    }
}
