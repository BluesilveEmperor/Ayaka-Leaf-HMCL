// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ui.ayaka;

import com.jfoenix.controls.JFXButton;
import javafx.concurrent.Worker;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import javafx.stage.Stage;
import org.bluesilveemperor.hmcl.Launcher;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaLanguages;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafService;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafStatus;
import org.bluesilveemperor.hmcl.setting.SettingsManager;
import org.bluesilveemperor.hmcl.task.Schedulers;
import org.bluesilveemperor.hmcl.ui.Controllers;
import org.bluesilveemperor.hmcl.ui.FXUtils;
import org.bluesilveemperor.hmcl.ui.construct.MessageDialogPane;
import org.bluesilveemperor.hmcl.util.i18n.I18n;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.bluesilveemperor.hmcl.util.i18n.I18n.i18n;
import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The embedded AyakaLeaf workbench window: an independent stage hosting a
/// JavaFX `WebView` over the local Overleaf web UI.
///
/// The window is only opened while the service stack is `RUNNING`; a
/// not-running request surfaces a start-the-service guidance dialog instead
/// of a blank page. The session cookie (`overleaf.sid`) of the logged-in
/// local user, supplied through [setSessionCookieProvider], is injected
/// into the global [Launcher#COOKIE_MANAGER] before the first load so the
/// workbench opens without a manual login (plan decision D13).
///
/// The editor-linkage script injection hook follows plan decision D15: the
/// load worker's state listener retries `executeScript` on `SCHEDULED`,
/// `RUNNING` and `SUCCEEDED`, the script carries the idempotency guard
/// `window.__ayakaTexSyncSelection`, and injection failures are logged
/// without blocking the workbench. The bundled SyncTeX linkage script
/// (`/assets/ayaka/editor-synctex.js`, US14) is loaded from the classpath
/// at class initialization; [setEditorScript] may override or disable it.
@NotNullByDefault
public final class WorkbenchWindow {

    /// The single workbench window instance, `null` while closed.
    private static @Nullable WorkbenchWindow instance;

    /// Supplies the current `overleaf.sid` session cookie of the logged-in
    /// local user, or `null` when no session exists yet. Wired by the
    /// account system (US5); until then the workbench falls back to a
    /// manual login inside the embedded browser.
    private static volatile @Nullable Supplier<String> sessionCookieProvider;

    /// The editor-linkage script source injected into every loaded page, or
    /// `null` until the SyncTeX linkage (US14) wires the resource script.
    private static volatile @Nullable String editorScript;

    /// The classpath location of the bundled editor-linkage script.
    private static final String EDITOR_SCRIPT_RESOURCE = "/assets/ayaka/editor-synctex.js";

    static {
        String script = readBundledEditorScript();
        if (script != null) {
            editorScript = script;
            LOG.info("[AyakaLeaf] editor linkage script loaded from " + EDITOR_SCRIPT_RESOURCE
                    + " (" + script.length() + " chars)");
        }
    }

    /// The workbench stage.
    private final Stage stage;

    /// The embedded browser view over the Overleaf web UI.
    private final WebView webView;

    /// Installs the session cookie supplier; see [sessionCookieProvider].
    ///
    /// @param provider supplies the `overleaf.sid` value, or `null` sessions
    public static void setSessionCookieProvider(@Nullable Supplier<String> provider) {
        sessionCookieProvider = provider;
    }

    /// Installs the editor-linkage script source; see [editorScript].
    ///
    /// @param script the full script text, or `null` to disable injection
    public static void setEditorScript(@Nullable String script) {
        editorScript = script;
    }

    /// Opens (or brings to front) the workbench window.
    ///
    /// A not-running service surfaces the start-the-service guidance dialog
    /// instead of a blank page; an already-open window is shown and raised.
    public static void open() {
        WorkbenchWindow current = instance;
        if (current != null) {
            current.stage.show();
            current.stage.toFront();
            return;
        }
        if (AyakaleafStatus.current() != AyakaleafStatus.RUNNING) {
            Controllers.dialog(i18n("ayaka.workbench.not_running"),
                    i18n("ayaka.workbench.title"), MessageDialogPane.MessageType.WARNING);
            return;
        }
        try {
            instance = new WorkbenchWindow();
        } catch (NoClassDefFoundError missingWebModule) {
            // Community JavaFX ports without a web module (e.g. windows-arm64)
            // cannot host the embedded browser; degrade to a notice instead
            // of crashing the application.
            LOG.warning("[AyakaLeaf] embedded workbench unavailable: " + missingWebModule);
            Controllers.dialog(i18n("ayaka.workbench.unsupported"),
                    i18n("ayaka.workbench.title"), MessageDialogPane.MessageType.WARNING);
            return;
        }
        instance.stage.show();
    }

    private WorkbenchWindow() {
        webView = new WebView();
        WebEngine engine = webView.getEngine();
        engine.setJavaScriptEnabled(true);

        stage = new Stage();
        stage.setTitle(workbenchTitle());

        // The workbench opens on the port of the launcher's UI language
        // when that language is enabled on the server, the English base
        // port otherwise (plan decision D13 / US7).
        String languageUrl = AyakaleafService.baseUrlForLanguage(
                AyakaLanguages.fromJavaLocale(I18n.getLocale().getLocale()));
        // The static switch result resets with the launcher process while
        // the container keeps its patches: re-confirm once in the background.
        if (!AyakaleafService.isLanguageSwitchAvailable()) {
            Schedulers.io().execute(AyakaleafService::refreshLanguageSwitchAvailability);
        }

        JFXButton externalButton = new JFXButton(i18n("ayaka.workbench.open_external"));
        externalButton.getStyleClass().add("jfx-button-border");
        externalButton.setOnAction(event -> FXUtils.openLink(languageUrl));

        JFXButton adminButton = new JFXButton(i18n("ayaka.workbench.admin_panel"));
        adminButton.getStyleClass().add("jfx-button-border");
        adminButton.setOnAction(event -> engine.load(AyakaleafService.baseUrl() + "/admin"));

        JFXButton closeButton = new JFXButton(i18n("ayaka.workbench.close"));
        closeButton.getStyleClass().add("jfx-button-border");
        closeButton.setOnAction(event -> stage.close());

        HBox toolBar = new HBox(8, externalButton, adminButton, closeButton);
        toolBar.setAlignment(Pos.CENTER_LEFT);
        toolBar.getStyleClass().add("workbench-toolbar");

        BorderPane root = new BorderPane();
        root.setTop(toolBar);
        root.setCenter(webView);

        stage.setScene(new Scene(root, 1280, 800));
        stage.setOnHidden(event -> instance = null);

        installScriptInjectionHook();
        injectSessionCookie();
        engine.load(languageUrl);

        // The symbol panel patch (US12) may have changed the ide bundle
        // since the last window: consume its one-shot marker and re-load
        // once so a previously cached pre-patch bundle is never shown.
        if (AyakaleafService.consumeSymbolPatchCacheRefresh()) {
            LOG.info("[AyakaLeaf] symbol panel patch changed the bundle; reloading the workbench");
            FXUtils.runInFX(engine::reload);
        }
    }

    /// Returns the workbench window title: the branded application name,
    /// falling back to the product name when branding is unset.
    private static String workbenchTitle() {
        String appName = SettingsManager.ayakaleafSettings().getAppName().trim();
        return (appName.isEmpty() ? "AyakaLeaf" : appName) + " - " + i18n("ayaka.workbench.title");
    }

    /// Reads the bundled editor-linkage script resource (UTF-8). Returns
    /// `null` — leaving injection disabled, the workbench unaffected — when
    /// the resource is missing or unreadable.
    private static @Nullable String readBundledEditorScript() {
        try (InputStream input = WorkbenchWindow.class.getResourceAsStream(EDITOR_SCRIPT_RESOURCE)) {
            if (input == null) {
                LOG.warning("[AyakaLeaf] editor linkage script resource not found: " + EDITOR_SCRIPT_RESOURCE);
                return null;
            }
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOG.warning("[AyakaLeaf] failed to read the editor linkage script resource", e);
            return null;
        }
    }

    /// Puts the current session cookie into the global cookie manager so
    /// the embedded browser's first request is already authenticated. A
    /// missing session (no provider wired or no login yet) is skipped: the
    /// user can still log in inside the workbench.
    private void injectSessionCookie() {
        Supplier<String> provider = sessionCookieProvider;
        String sessionCookie = provider == null ? null : provider.get();
        if (sessionCookie == null || sessionCookie.isBlank()) {
            LOG.info("[AyakaLeaf] no session cookie available; the workbench will require a manual login");
            return;
        }
        try {
            Launcher.COOKIE_MANAGER.put(URI.create("http://localhost"),
                    Map.of("Set-Cookie", List.of("overleaf.sid=" + sessionCookie + "; Path=/")));
            LOG.info("[AyakaLeaf] session cookie injected into the workbench browser");
        } catch (IOException e) {
            LOG.warning("[AyakaLeaf] session cookie injection failed; the workbench will require a manual login", e);
        }
    }

    /// Wires the D15 injection mechanism: every load-state transition tries
    /// to execute the editor script; the script's own idempotency guard
    /// prevents double activation, and navigation naturally re-triggers the
    /// listener.
    private void installScriptInjectionHook() {
        webView.getEngine().getLoadWorker().stateProperty().addListener((observable, oldValue, newState) -> {
            if (newState == Worker.State.SCHEDULED || newState == Worker.State.RUNNING
                    || newState == Worker.State.SUCCEEDED) {
                injectEditorScript();
            }
        });
    }

    /// Attempts one editor-script injection: skips while no script is wired,
    /// skips when the idempotency guard reports the script already active,
    /// and logs (without throwing) when the engine rejects the execution.
    private void injectEditorScript() {
        String script = editorScript;
        if (script == null) {
            return;
        }
        WebEngine engine = webView.getEngine();
        try {
            Object guard = engine.executeScript("window.__ayakaTexSyncSelection");
            if (Boolean.TRUE.equals(guard)) {
                return;
            }
            engine.executeScript(script);
            Object applied = engine.executeScript("window.__ayakaTexSyncSelection");
            if (Boolean.TRUE.equals(applied)) {
                LOG.info("[AyakaLeaf] editor linkage script injected");
            } else {
                LOG.warning("[AyakaLeaf] editor linkage script executed but the guard is not set yet");
            }
        } catch (RuntimeException e) {
            // The document may not be ready for script execution yet; the
            // next load-state transition retries.
            LOG.warning("[AyakaLeaf] editor linkage script injection deferred: " + e.getMessage());
        }
    }
}
