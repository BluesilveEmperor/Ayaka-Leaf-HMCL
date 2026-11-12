// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ui.ayaka;

import com.jfoenix.controls.JFXButton;
import com.jfoenix.controls.JFXPasswordField;
import com.jfoenix.controls.JFXTextField;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import org.bluesilveemperor.hmcl.ayaka.LocalAccounts;
import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccountException;
import org.bluesilveemperor.hmcl.ayakaleaf.account.OverleafAccountService;
import org.bluesilveemperor.hmcl.ayakaleaf.localuser.LocalUser;
import org.bluesilveemperor.hmcl.ayakaleaf.localuser.LocalUserResult;
import org.bluesilveemperor.hmcl.ayakaleaf.localuser.LocalUserService;
import org.bluesilveemperor.hmcl.ayakaleaf.localuser.LocalUserSession;
import org.bluesilveemperor.hmcl.setting.StyleSheets;
import org.bluesilveemperor.hmcl.task.Schedulers;
import org.bluesilveemperor.hmcl.ui.FXUtils;
import org.bluesilveemperor.hmcl.ui.construct.HintPane;
import org.bluesilveemperor.hmcl.ui.construct.MessageDialogPane;
import org.jetbrains.annotations.NotNullByDefault;

import static org.bluesilveemperor.hmcl.util.i18n.I18n.i18n;
import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The startup login gate (US5): a forced, unclosable dialog shown after
/// the settings load and before the main window appears.
///
/// With no restored session the user must register the first local
/// account (which becomes the local and server administrator) or log
/// into an existing one; the window close request is consumed so the
/// gate cannot be skipped. The account service failing at runtime
/// releases the gate instead of locking the user out (plan: "用户服务
/// 异常时放行避免锁死").
///
/// The password derivation (PBKDF2, ~0.5s) runs on the I/O scheduler;
/// the gate only disables its controls while waiting.
@NotNullByDefault
public final class LoginGate {

    /// The gate mode.
    private enum Mode {
        REGISTER, LOGIN
    }

    /// The session to authenticate against.
    private final LocalUserSession session;

    /// The gate stage.
    private final Stage stage;

    /// The current gate mode.
    private Mode mode;

    /// The user name input.
    private final JFXTextField userNameField = new JFXTextField();

    /// The password input.
    private final JFXPasswordField passwordField = new JFXPasswordField();

    /// The password confirmation input, visible in register mode only.
    private final JFXPasswordField confirmField = new JFXPasswordField();

    /// The guidance hint line.
    private final HintPane hint = new HintPane(MessageDialogPane.MessageType.INFO);

    /// The inline error line, hidden until the first failure.
    private final HintPane errorHint = new HintPane(MessageDialogPane.MessageType.ERROR);

    /// The primary submit button.
    private final JFXButton submitButton = new JFXButton();

    /// The mode toggle button.
    private final JFXButton toggleButton = new JFXButton();

    /// Whether an authentication flow is running; re-entrant submissions
    /// are rejected while `true`.
    private boolean busy;

    private LoginGate(LocalUserSession session) {
        this.session = session;
        this.mode = LocalAccounts.userService().list().isEmpty() ? Mode.REGISTER : Mode.LOGIN;

        stage = new Stage();
        stage.setTitle(i18n("ayaka.gate.title"));
        stage.initModality(Modality.APPLICATION_MODAL);
        stage.setResizable(false);
        stage.setOnCloseRequest(event -> event.consume());

        VBox body = new VBox(10);
        body.setPadding(new Insets(8));

        userNameField.setPromptText(i18n("ayaka.gate.username"));
        userNameField.setLabelFloat(true);
        passwordField.setPromptText(i18n("ayaka.gate.password"));
        passwordField.setLabelFloat(true);
        confirmField.setPromptText(i18n("ayaka.gate.confirm_password"));
        confirmField.setLabelFloat(true);

        userNameField.setOnAction(event -> trySubmit());
        passwordField.setOnAction(event -> trySubmit());
        confirmField.setOnAction(event -> trySubmit());

        errorHint.setManaged(false);
        errorHint.setVisible(false);

        submitButton.getStyleClass().add("jfx-button-raised");
        submitButton.setOnAction(event -> trySubmit());
        submitButton.setMaxWidth(Double.MAX_VALUE);

        toggleButton.getStyleClass().add("jfx-button-border");
        toggleButton.setOnAction(event -> switchMode());
        toggleButton.setMaxWidth(Double.MAX_VALUE);

        HBox buttons = new HBox(8, submitButton, toggleButton);
        HBox.setHgrow(submitButton, Priority.ALWAYS);
        HBox.setHgrow(toggleButton, Priority.ALWAYS);

        body.getChildren().setAll(hint, errorHint, userNameField, passwordField, confirmField, buttons);
        refreshMode();

        Scene scene = new Scene(body, 380, 330);
        StyleSheets.init(scene);
        stage.setScene(scene);
    }

    /// Shows the gate when needed: skipped when the account system is
    /// unavailable or a session was restored, blocking otherwise until
    /// the user registered or logged in.
    public static void ensureAuthenticated() {
        if (!LocalAccounts.isInitialized()) {
            return;
        }
        LocalUserSession currentSession = LocalAccounts.session();
        currentSession.restore();
        if (currentSession.isAuthenticated()) {
            return;
        }
        new LoginGate(currentSession).stage.showAndWait();
    }

    /// Applies the current mode to the visible controls.
    private void refreshMode() {
        boolean register = mode == Mode.REGISTER;
        stage.setTitle(register ? i18n("ayaka.gate.register_title") : i18n("ayaka.gate.title"));
        submitButton.setText(register
                ? i18n("ayaka.gate.submit_register")
                : i18n("ayaka.gate.submit_login"));
        toggleButton.setText(register
                ? i18n("ayaka.gate.switch_to_login")
                : i18n("ayaka.gate.switch_to_register"));
        confirmField.setManaged(register);
        confirmField.setVisible(register);
        if (!register) {
            confirmField.clear();
        }
        hint.setText(register
                ? i18n("ayaka.gate.hint_no_user")
                : i18n("ayaka.gate.hint_login"));
    }

    /// Switches between the register and login modes.
    private void switchMode() {
        if (busy) {
            return;
        }
        mode = mode == Mode.REGISTER ? Mode.LOGIN : Mode.REGISTER;
        refreshMode();
    }

    /// Validates the inputs and starts the asynchronous authentication.
    private void trySubmit() {
        if (busy) {
            return;
        }
        String userName = userNameField.getText().trim();
        String password = passwordField.getText();

        if (!LocalUserService.isValidUserName(userName)) {
            showError(i18n("ayaka.gate.error.invalid_username"));
            return;
        }
        if (!LocalUserService.isValidPassword(password)) {
            showError(i18n("ayaka.gate.error.invalid_password"));
            return;
        }
        if (mode == Mode.REGISTER && !password.equals(confirmField.getText())) {
            showError(i18n("ayaka.gate.error.password_mismatch"));
            return;
        }

        busy = true;
        setControlsDisabled(true);
        showError(null);
        hint.setText(i18n("ayaka.gate.busy"));

        Schedulers.io().execute(() -> authenticate(userName, password));
    }

    /// Runs the register/login flow on the I/O scheduler; any runtime
    /// failure of the user service releases the gate (fail-open).
    ///
    /// @param userName the trimmed user name
    /// @param password the clear password, never logged
    private void authenticate(String userName, String password) {
        try {
            LocalUserService.Outcome outcome;
            if (mode == Mode.REGISTER) {
                outcome = LocalAccounts.userService().register(userName, password, userName);
                if (outcome.result() == LocalUserResult.SUCCESS) {
                    // Establish the persisted session for the fresh account;
                    // a failed session stamp does not undo the registration.
                    outcome = session.login(userName, password).result() == LocalUserResult.SUCCESS
                            ? outcome
                            : new LocalUserService.Outcome(LocalUserResult.SUCCESS, outcome.user());
                }
            } else {
                outcome = session.login(userName, password);
            }
            final LocalUserService.Outcome result = outcome;
            FXUtils.runInFX(() -> onAuthenticated(result));
        } catch (RuntimeException serviceBroken) {
            LOG.warning("[AyakaLeaf] the local user service failed at the login gate", serviceBroken);
            FXUtils.runInFX(this::releaseGate);
        }
    }

    /// Handles the authentication outcome on the FX thread.
    private void onAuthenticated(LocalUserService.Outcome outcome) {
        if (outcome.result() == LocalUserResult.SUCCESS) {
            LocalUser user = outcome.user();
            LOG.info("[AyakaLeaf] local user '" + (user == null ? "" : user.getUserName()) + "' authenticated");
            stage.close();
            if (user != null) {
                provisionServerAccount(user);
            }
            return;
        }
        busy = false;
        setControlsDisabled(false);
        String message = switch (outcome.result()) {
            case INVALID_USERNAME -> i18n("ayaka.gate.error.invalid_username");
            case INVALID_PASSWORD -> i18n("ayaka.gate.error.invalid_password");
            case USERNAME_TAKEN -> i18n("ayaka.gate.error.username_taken");
            case USER_NOT_FOUND -> i18n("ayaka.gate.error.user_not_found");
            case USER_DISABLED -> i18n("ayaka.gate.error.user_disabled");
            case WRONG_PASSWORD -> i18n("ayaka.gate.error.wrong_password");
            default -> i18n("ayaka.gate.error.generic");
        };
        showError(message);
        refreshMode();
    }

    /// Releases the gate: the account service is broken, keeping the
    /// user locked out would be worse than continuing without a login.
    private void releaseGate() {
        busy = false;
        setControlsDisabled(false);
        stage.close();
    }

    /// Provisions the server account of the freshly authenticated user,
    /// best-effort on the I/O scheduler: creates the account when missing,
    /// refreshes the cached session cookie and, for the local
    /// administrator, claims the server-admin role (US5/T037). Failures
    /// are logged — the launcher stays usable and the account center
    /// offers the credential reset to retry.
    private void provisionServerAccount(LocalUser user) {
        String userName = user.getUserName();
        boolean admin = user.getRole() == LocalUser.Role.ADMIN;
        Schedulers.io().execute(() -> {
            try {
                OverleafAccountService.getOrCreateAccount(userName);
                OverleafAccountService.login(userName);
                if (admin) {
                    OverleafAccountService.ensureServerAdmin(userName);
                }
            } catch (OverleafAccountException failure) {
                LOG.warning("[AyakaLeaf] server account provisioning failed for '" + userName + "'", failure);
            }
        });
    }

    /// Shows `message` in the inline error line, or hides the line when
    /// `message` is `null`.
    private void showError(String message) {
        boolean visible = message != null;
        errorHint.setManaged(visible);
        errorHint.setVisible(visible);
        if (visible) {
            errorHint.setText(message);
        }
    }

    /// Enables or disables all input controls.
    private void setControlsDisabled(boolean disabled) {
        userNameField.setDisable(disabled);
        passwordField.setDisable(disabled);
        confirmField.setDisable(disabled);
        submitButton.setDisable(disabled);
        toggleButton.setDisable(disabled);
    }
}
