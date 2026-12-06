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
import org.bluesilveemperor.hmcl.ayaka.LocalAccounts;
import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccount;
import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccountException;
import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccountService;
import org.bluesilveemperor.hmcl.ayakaleaf.collab.CollabCredentials;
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

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.bluesilveemperor.hmcl.util.i18n.I18n.i18n;
import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The local-user account center (US5): the current user card with the
/// service-credential reset and the logout action, the password-verified
/// user switching (US9), the admin-panel quick entry and, for the local
/// administrator, the local user management list plus the searchable
/// server-account management (US7, FR-033–FR-035) — suspend/enable,
/// password reset and the administrator role toggle, each refreshing the
/// affected row in place.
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
            new ReadOnlyObjectWrapper<>(State.fromTitle(i18n("ayaka.account")));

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

    /// The button logging the current user out (US9, FR-037).
    private final JFXButton logoutButton;

    /// The user-switch card (US9, FR-037): the other enabled local users
    /// with the password-verified switch action.
    private final ComponentList switchUserCard;

    /// The rows of the user-switch card.
    private final VBox switchUserRows;

    /// The admin quick-entry card.
    private final ComponentList adminCard;

    /// The local user management card (administrator only).
    private final ComponentList usersCard;

    /// The user rows of the management list.
    private final VBox userList;

    /// The server-account card listing every Overleaf account of the
    /// site with the collaboration marking (US7, FR-035).
    private final ComponentList serverAccountsCard;

    /// The status line of the server-account list: loading, count or error.
    private final Label serverAccountsStatus;

    /// The button reloading the server-account list.
    private final JFXButton serverAccountsRefreshButton;

    /// The server-account rows.
    private final VBox serverAccountRows;

    /// The keyword field filtering the server-account list (FR-033):
    /// pressing Enter reloads the list with the typed query.
    private final JFXTextField serverAccountsSearchField;

    /// The loaded server accounts with the deleted rows filtered out
    /// (FR-033); the in-place row refresh of FR-034 mutates this list.
    private List<OverleafAccountService.ServerAccount> serverAccounts = new ArrayList<>();

    /// Whether a credential reset is in flight, guarding the button.
    private boolean resetBusy;

    /// Whether a server-account load is in flight, guarding the button.
    private boolean serverAccountsBusy;

    /// Whether the server-account list was loaded at least once.
    private boolean serverAccountsLoaded;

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
        logoutButton = new JFXButton(i18n("ayaka.account.logout"));
        logoutButton.getStyleClass().add("jfx-button-border");
        logoutButton.setOnAction(event -> logout());
        profileCard = new ComponentList();
        profileCard.getContent().addAll(profileHint, loginHint, resetHint, resetButton, logoutButton);

        HintPane switchHint = new HintPane(MessageDialogPane.MessageType.INFO);
        switchHint.setText(i18n("ayaka.account.switch_user.log"));
        switchUserRows = new VBox(4);
        switchUserCard = new ComponentList();
        switchUserCard.getContent().addAll(switchHint, switchUserRows);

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

        HintPane serverAccountsHint = new HintPane(MessageDialogPane.MessageType.INFO);
        serverAccountsHint.setText(i18n("ayaka.account.server_accounts.log"));
        serverAccountsSearchField = new JFXTextField();
        serverAccountsSearchField.setPromptText(i18n("ayaka.account.server_accounts.search_prompt"));
        serverAccountsSearchField.setOnAction(event -> loadServerAccounts());
        serverAccountsRefreshButton = new JFXButton(i18n("ayaka.account.server_accounts.refresh"));
        serverAccountsRefreshButton.getStyleClass().add("jfx-button-border");
        serverAccountsRefreshButton.setOnAction(event -> loadServerAccounts());
        HBox serverAccountsSearchRow = new HBox(8, serverAccountsSearchField, serverAccountsRefreshButton);
        serverAccountsSearchRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(serverAccountsSearchField, Priority.ALWAYS);
        serverAccountsStatus = new Label();
        serverAccountsStatus.getStyleClass().add("secondary-label");
        serverAccountsStatus.setWrapText(true);
        serverAccountRows = new VBox(4);
        serverAccountsCard = new ComponentList();
        serverAccountsCard.getContent().addAll(
                serverAccountsHint, serverAccountsSearchRow, serverAccountsStatus, serverAccountRows);

        content.getChildren().addAll(
                unavailableCard, profileCard, switchUserCard, adminCard, usersCard, serverAccountsCard);

        // A user transition (switch or logout — US9) invalidates the
        // previous user's server-account view; re-render on the FX thread.
        if (LocalAccounts.isInitialized()) {
            LocalAccounts.session().addUserSwitchListener((previous, next) -> FXUtils.runInFX(() -> {
                serverAccountsLoaded = false;
                serverAccountRows.getChildren().clear();
                refreshCards();
            }));
        }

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
        switchUserCard.setVisible(available);
        switchUserCard.setManaged(available);
        adminCard.setVisible(false);
        adminCard.setManaged(false);
        usersCard.setVisible(false);
        usersCard.setManaged(false);
        serverAccountsCard.setVisible(false);
        serverAccountsCard.setManaged(false);
        if (!available) {
            return;
        }
        refreshSwitchUserRows();

        LocalUser user = LocalAccounts.currentUser();
        boolean loggedIn = user != null;
        resetButton.setDisable(!loggedIn);
        logoutButton.setVisible(loggedIn);
        logoutButton.setManaged(loggedIn);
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
        serverAccountsCard.setVisible(admin);
        serverAccountsCard.setManaged(admin);
        if (admin) {
            refreshUserRows();
            if (!serverAccountsLoaded) {
                loadServerAccounts();
            }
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

    // ------------------------------------------------------------------
    // User switching (US9, FR-037)
    // ------------------------------------------------------------------

    /// Rebuilds the switch-user rows: every enabled local user except the
    /// currently logged-in one — a disabled user cannot log in (the data
    /// is preserved in the management list, not offered for switching).
    private void refreshSwitchUserRows() {
        switchUserRows.getChildren().clear();
        LocalUser current = LocalAccounts.currentUser();
        boolean any = false;
        for (LocalUser user : LocalAccounts.userService().list()) {
            if (user.getStatus() == LocalUser.Status.DISABLED) {
                continue;
            }
            if (current != null && current.getId().equals(user.getId())) {
                continue;
            }
            any = true;
            switchUserRows.getChildren().add(buildSwitchUserRow(user));
        }
        if (!any) {
            Label empty = new Label(i18n("ayaka.account.switch_user.empty"));
            empty.getStyleClass().add("secondary-label");
            switchUserRows.getChildren().add(empty);
        }
    }

    /// Builds one switch-user row: display name, user name and role on
    /// the left, the switch action on the right.
    private HBox buildSwitchUserRow(LocalUser user) {
        Label nameLabel = new Label(user.getDisplayName());
        nameLabel.getStyleClass().add("bold-label");

        Label metaLabel = new Label(user.getUserName() + " · " + roleText(user));
        metaLabel.getStyleClass().add("secondary-label");

        VBox labels = new VBox(2, nameLabel, metaLabel);
        HBox.setHgrow(labels, Priority.ALWAYS);

        JFXButton switchButton = new JFXButton(i18n("ayaka.account.switch_user.action"));
        switchButton.getStyleClass().add("jfx-button-border");
        switchButton.setOnAction(event -> LoginGate.switchUser(user));

        HBox row = new HBox(8, labels, switchButton);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    /// Logs the current user out (US9, FR-037): the session clears on the
    /// I/O scheduler and the user-switch listeners stop the per-user
    /// state (namespace, sync runtimes, workbench window); the account
    /// center falls back to the logged-out view.
    private void logout() {
        LocalUser user = LocalAccounts.currentUser();
        if (user == null) {
            return;
        }
        String userName = user.getUserName();
        Schedulers.io().execute(() -> {
            LocalAccounts.session().logout();
            LOG.info("[AyakaLeaf] local user '" + userName + "' logged out");
            FXUtils.runInFX(() -> {
                refreshCards();
                Controllers.dialog(i18n("ayaka.account.logout.success"),
                        i18n("ayaka.account"), MessageDialogPane.MessageType.SUCCESS);
            });
        });
    }

    // ------------------------------------------------------------------
    // Server accounts (US7, FR-035)
    // ------------------------------------------------------------------

    /// Loads the server account list matching the typed keyword
    /// (FR-033) on the I/O scheduler and rerenders the rows; the status
    /// line carries the loading state, the statistics or the structured
    /// failure reason.
    private void loadServerAccounts() {
        if (serverAccountsBusy) {
            return;
        }
        serverAccountsBusy = true;
        serverAccountsLoaded = true;
        serverAccountsRefreshButton.setDisable(true);
        serverAccountsStatus.setText(i18n("ayaka.account.server_accounts.loading"));
        String query = serverAccountsSearchField.getText();
        Schedulers.io().execute(() -> {
            try {
                List<OverleafAccountService.ServerAccount> accounts =
                        OverleafAccountService.listServerAccounts(query);
                FXUtils.runInFX(() -> {
                    serverAccountsBusy = false;
                    serverAccountsRefreshButton.setDisable(false);
                    renderServerAccounts(accounts);
                });
            } catch (OverleafAccountException failure) {
                LOG.warning("[AyakaLeaf] server account list failed", failure);
                FXUtils.runInFX(() -> {
                    serverAccountsBusy = false;
                    serverAccountsRefreshButton.setDisable(false);
                    serverAccountsStatus.setText(failure.getMessage());
                    serverAccountRows.getChildren().clear();
                });
            }
        });
    }

    /// Renders the loaded server accounts (FR-033): the deleted rows are
    /// filtered out and the status line carries the structured
    /// statistics — the total plus the suspended, never-logged-in and
    /// collaboration counts.
    private void renderServerAccounts(List<OverleafAccountService.ServerAccount> accounts) {
        List<OverleafAccountService.ServerAccount> visible = new ArrayList<>();
        int suspendedCount = 0;
        int inactiveCount = 0;
        int collabCount = 0;
        for (OverleafAccountService.ServerAccount account : accounts) {
            if (account.deleted()) {
                continue;
            }
            visible.add(account);
            if (account.suspended()) {
                suspendedCount++;
            }
            if (account.inactive()) {
                inactiveCount++;
            }
            if (CollabCredentials.isCollabAccount(account.email())) {
                collabCount++;
            }
        }
        serverAccounts = visible;
        serverAccountsStatus.setText(visible.isEmpty()
                ? i18n("ayaka.account.server_accounts.empty")
                : i18n("ayaka.account.server_accounts.stats", visible.size(),
                        suspendedCount, inactiveCount, collabCount));
        serverAccountRows.getChildren().clear();
        for (OverleafAccountService.ServerAccount account : visible) {
            serverAccountRows.getChildren().add(buildServerAccountRow(account));
        }
    }

    /// Builds one server-account row (FR-035): a collaboration account
    /// (`@collab.ayaka.local`, [CollabCredentials]) is titled with the
    /// decoded teammate display name; the title line carries the state
    /// tags (collaboration, administrator, suspended or never-logged-in)
    /// and the row ends with the management actions of FR-034.
    private HBox buildServerAccountRow(OverleafAccountService.ServerAccount account) {
        boolean collab = CollabCredentials.isCollabAccount(account.email());
        String decoded = collab ? CollabCredentials.tryDecodeDisplayName(account.email()) : null;

        Label nameLabel = new Label(decoded == null ? account.displayName() : decoded);
        nameLabel.getStyleClass().add("bold-label");

        HBox title = new HBox(8, nameLabel);
        title.setAlignment(Pos.CENTER_LEFT);
        if (collab) {
            title.getChildren().add(buildServerAccountTag(i18n("ayaka.account.server_accounts.collab")));
        }
        if (account.admin()) {
            title.getChildren().add(buildServerAccountTag(i18n("ayaka.account.server_accounts.tag_admin")));
        }
        // The suspended state dominates the never-logged-in hint, so only
        // one of the two state tags is shown, mirroring the reference UI.
        if (account.suspended()) {
            title.getChildren().add(buildServerAccountTag(i18n("ayaka.account.server_accounts.tag_suspended")));
        } else if (account.inactive()) {
            title.getChildren().add(buildServerAccountTag(
                    i18n("ayaka.account.server_accounts.tag_never_logged_in")));
        }

        // Collaboration accounts always show the full email so the host
        // can identify and manage the teammate identity; the sign-up
        // time follows whenever the server reports it.
        String meta = collab || !account.displayName().equals(account.email())
                ? account.email()
                : "";
        Instant signedUpAt = account.signedUpAt();
        if (signedUpAt != null) {
            String date = signedUpAt.atZone(ZoneId.systemDefault()).toLocalDate().toString();
            String registered = i18n("ayaka.account.server_accounts.registered_at", date);
            meta = meta.isEmpty() ? registered : meta + " · " + registered;
        }

        VBox labels = new VBox(2, title);
        if (!meta.isEmpty()) {
            Label metaLabel = new Label(meta);
            metaLabel.getStyleClass().add("secondary-label");
            labels.getChildren().add(metaLabel);
        }

        JFXButton suspendButton = new JFXButton(account.suspended()
                ? i18n("ayaka.account.server_accounts.action.enable")
                : i18n("ayaka.account.server_accounts.action.suspend"));
        suspendButton.getStyleClass().add("jfx-button-border");
        suspendButton.setOnAction(event -> toggleServerAccountSuspended(account));

        JFXButton resetPasswordButton = new JFXButton(
                i18n("ayaka.account.server_accounts.action.reset_password"));
        resetPasswordButton.getStyleClass().add("jfx-button-border");
        resetPasswordButton.setOnAction(event -> confirmResetServerAccountPassword(account));

        JFXButton adminButton = new JFXButton(account.admin()
                ? i18n("ayaka.account.server_accounts.action.unset_admin")
                : i18n("ayaka.account.server_accounts.action.set_admin"));
        adminButton.getStyleClass().add("jfx-button-border");
        adminButton.setOnAction(event -> toggleServerAccountAdmin(account));

        HBox row = new HBox(8, labels, suspendButton, resetPasswordButton, adminButton);
        row.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(labels, Priority.ALWAYS);
        return row;
    }

    /// Builds one small faded state tag shown after the account title.
    private static Label buildServerAccountTag(String text) {
        Label tag = new Label(text);
        tag.getStyleClass().add("secondary-label");
        return tag;
    }

    /// Replaces the row of `updated` in place, keeping the order and the
    /// scroll position of the list (FR-034): the full reload is reserved
    /// for the search field and the refresh button.
    private void replaceServerAccount(OverleafAccountService.ServerAccount updated) {
        for (int i = 0; i < serverAccounts.size(); i++) {
            if (serverAccounts.get(i).id().equals(updated.id())) {
                serverAccounts.set(i, updated);
                if (i < serverAccountRows.getChildren().size()) {
                    serverAccountRows.getChildren().set(i, buildServerAccountRow(updated));
                }
                return;
            }
        }
    }

    /// Returns a copy of `account` with the suspended flag replaced.
    private static OverleafAccountService.ServerAccount withSuspended(
            OverleafAccountService.ServerAccount account, boolean suspended) {
        return new OverleafAccountService.ServerAccount(account.id(), account.email(),
                account.displayName(), account.admin(), suspended,
                account.deleted(), account.inactive(), account.signedUpAt());
    }

    /// Returns a copy of `account` with the administrator flag replaced.
    private static OverleafAccountService.ServerAccount withAdmin(
            OverleafAccountService.ServerAccount account, boolean admin) {
        return new OverleafAccountService.ServerAccount(account.id(), account.email(),
                account.displayName(), admin, account.suspended(),
                account.deleted(), account.inactive(), account.signedUpAt());
    }

    /// Suspends or re-enables the server account (FR-034): suspending
    /// asks for a confirmation because it immediately blocks the login.
    private void toggleServerAccountSuspended(OverleafAccountService.ServerAccount account) {
        boolean suspend = !account.suspended();
        if (suspend) {
            Controllers.dialog(i18n("ayaka.account.server_accounts.suspend.confirm", account.email()),
                    i18n("ayaka.account"), MessageDialogPane.MessageType.WARNING,
                    () -> performSetSuspended(account, true));
        } else {
            performSetSuspended(account, false);
        }
    }

    /// Applies the suspended flag off the FX thread and refreshes the
    /// row in place on success.
    private void performSetSuspended(OverleafAccountService.ServerAccount account, boolean suspend) {
        executeServerAccountOperation(() -> {
            OverleafAccountService.setServerAccountSuspended(account.id(), suspend);
            return suspend
                    ? i18n("ayaka.account.server_accounts.suspended", account.email())
                    : i18n("ayaka.account.server_accounts.enabled", account.email());
        }, () -> replaceServerAccount(withSuspended(account, suspend)));
    }

    /// Asks for a confirmation, then resets the server password of the
    /// account to a fresh random one (FR-034); the clear password is
    /// shown exactly once in the status line and never logged.
    private void confirmResetServerAccountPassword(OverleafAccountService.ServerAccount account) {
        Controllers.dialog(i18n("ayaka.account.server_accounts.reset_password.confirm", account.email()),
                i18n("ayaka.account"), MessageDialogPane.MessageType.WARNING,
                () -> performResetPassword(account));
    }

    /// Generates the temporary password, applies it off the FX thread
    /// and reports it once in the status line.
    private void performResetPassword(OverleafAccountService.ServerAccount account) {
        executeServerAccountOperation(() -> {
            String password = OverleafAccountService.generateTemporaryPassword();
            OverleafAccountService.resetServerAccountPassword(account.id(), password);
            // The clear password only reaches the status line; it is
            // neither logged nor stored anywhere (FR-034).
            return i18n("ayaka.account.server_accounts.password_reset", account.email(), password);
        }, () -> { });
    }

    /// Grants or revokes the site-administrator role (FR-034): granting
    /// asks for a confirmation because it unlocks the admin backend.
    private void toggleServerAccountAdmin(OverleafAccountService.ServerAccount account) {
        boolean admin = !account.admin();
        if (admin) {
            Controllers.dialog(i18n("ayaka.account.server_accounts.set_admin.confirm", account.email()),
                    i18n("ayaka.account"), MessageDialogPane.MessageType.WARNING,
                    () -> performSetAdmin(account, true));
        } else {
            performSetAdmin(account, false);
        }
    }

    /// Applies the administrator flag off the FX thread and refreshes
    /// the row in place on success.
    private void performSetAdmin(OverleafAccountService.ServerAccount account, boolean admin) {
        executeServerAccountOperation(() -> {
            OverleafAccountService.setServerAccountAdmin(account.id(), admin);
            return admin
                    ? i18n("ayaka.account.server_accounts.admin_set", account.email())
                    : i18n("ayaka.account.server_accounts.admin_unset", account.email());
        }, () -> replaceServerAccount(withAdmin(account, admin)));
    }

    /// One management operation of the server-account list (FR-034),
    /// executed on the I/O scheduler.
    @FunctionalInterface
    private interface ServerAccountOperation {
        /// Runs the operation and returns the localized success status.
        ///
        /// @return the status text shown after success
        /// @throws OverleafAccountException on any failure
        String run() throws OverleafAccountException;
    }

    /// Runs `operation` on the I/O scheduler: on success the FX thread
    /// shows the returned status line and runs `onSuccess`; a failure
    /// lands in the status line and an error dialog.
    private void executeServerAccountOperation(ServerAccountOperation operation, Runnable onSuccess) {
        Schedulers.io().execute(() -> {
            try {
                String status = operation.run();
                FXUtils.runInFX(() -> {
                    serverAccountsStatus.setText(status);
                    onSuccess.run();
                });
            } catch (OverleafAccountException failure) {
                LOG.warning("[AyakaLeaf] server account operation failed", failure);
                FXUtils.runInFX(() -> {
                    serverAccountsStatus.setText(failure.getMessage());
                    Controllers.dialog(i18n("ayaka.account.operation_failed", failure.getMessage()),
                            i18n("ayaka.account"), MessageDialogPane.MessageType.ERROR);
                });
            }
        });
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
