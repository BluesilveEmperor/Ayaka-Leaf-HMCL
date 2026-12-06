// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ui.ayaka;

import com.jfoenix.controls.JFXButton;
import javafx.application.Platform;
import javafx.concurrent.Worker;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import javafx.stage.Stage;
import netscape.javascript.JSObject;
import org.bluesilveemperor.hmcl.Launcher;
import org.bluesilveemperor.hmcl.ayakaleaf.collab.CollabPairingService;
import org.bluesilveemperor.hmcl.ayakaleaf.collab.EasyTierManager;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaLanguages;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafService;
import org.bluesilveemperor.hmcl.ayakaleaf.service.AyakaleafStatus;
import org.bluesilveemperor.hmcl.ayakaleaf.sync.WebDocumentChannel;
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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.bluesilveemperor.hmcl.util.i18n.I18n.i18n;
import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The embedded AyakaLeaf workbench window: an independent stage hosting a
/// JavaFX `WebView` over the local Overleaf web UI.
///
/// The window also hosts the guest collaboration workbench (US7):
/// [openGuest] loads the host's **forwarded** address instead of the local
/// service and injects the paired collaboration session cookie, so the
/// guest opens an already-signed-in workbench with zero web forms
/// (FR-029).
///
/// The window is only opened while the service stack is `RUNNING`; a
/// not-running request surfaces a start-the-service guidance dialog instead
/// of a blank page. The session cookie (`overleaf.sid`) of the logged-in
/// local user, supplied through [setSessionCookieProvider], is injected
/// into the global [Launcher#COOKIE_MANAGER] before the first load so the
/// workbench opens without a manual login (plan decision D13).
///
/// The editor-linkage script injection follows the multi-script registry
/// (plan decision D15, generalized): the load worker's state listener
/// retries injection on `SCHEDULED`, `RUNNING` and `SUCCEEDED` through
/// [AyakaScriptRegistry], each script carries its own idempotency guard,
/// and injection failures are logged without blocking the workbench. The
/// bundled scripts — SyncTeX linkage (`/assets/ayaka/editor-synctex.js`,
/// US14), the document sync bridge (`/assets/ayaka/sync-bridge.js`, plan
/// decision R3), the import-failure localization / oversize guard
/// (`/assets/ayaka/import-errors-zh.js`, US3 / FR-012) and the
/// compile-error localization (`/assets/ayaka/compile-errors-zh.js`,
/// US5 / FR-020..FR-022) — are registered at class initialization;
/// further scripts register into the same registry.
///
/// This class also hosts the UI side of the document channel: the
/// [WorkbenchHost] adapts the workbench WebView to the core-side
/// [WebDocumentChannel] (initialized once at class initialization), and
/// the page-side bridge reports remote document changes back through the
/// `window.ayakaSyncHost` member ([SyncHostBridge]).
@NotNullByDefault
public final class WorkbenchWindow {

    /// The single workbench window instance, `null` while closed. Volatile:
    /// read by [WorkbenchHost] from non-FX threads.
    private static volatile @Nullable WorkbenchWindow instance;

    /// Supplies the current `overleaf.sid` session cookie of the logged-in
    /// local user, or `null` when no session exists yet. Wired by the
    /// account system (US5); until then the workbench falls back to a
    /// manual login inside the embedded browser.
    private static volatile @Nullable Supplier<String> sessionCookieProvider;

    /// The page-readiness callback installed by the document channel;
    /// invoked on the FX thread whenever a load finished on a project page.
    private static volatile @Nullable Consumer<String> pageReadyCallback;

    /// The registry id of the bundled editor-linkage script.
    public static final String EDITOR_SYNCTEX_SCRIPT_ID = "editor-synctex";

    /// The idempotency guard expression of the bundled editor-linkage
    /// script.
    private static final String EDITOR_SYNCTEX_GUARD = "window.__ayakaTexSyncSelection";

    /// The classpath location of the bundled editor-linkage script.
    private static final String EDITOR_SCRIPT_RESOURCE = "/assets/ayaka/editor-synctex.js";

    /// The registry id of the bundled document sync bridge script.
    public static final String SYNC_BRIDGE_SCRIPT_ID = "sync-bridge";

    /// The idempotency guard expression of the bundled document sync
    /// bridge script.
    private static final String SYNC_BRIDGE_GUARD = "window.__ayakaDocBridge";

    /// The classpath location of the bundled document sync bridge script.
    private static final String SYNC_BRIDGE_SCRIPT_RESOURCE = "/assets/ayaka/sync-bridge.js";

    /// The registry id of the bundled import-failure localization script
    /// (US3 / FR-012).
    public static final String IMPORT_ERRORS_SCRIPT_ID = "import-errors-zh";

    /// The idempotency guard expression of the bundled import-failure
    /// localization script.
    private static final String IMPORT_ERRORS_GUARD = "window.__ayakaImportErrorsZh";

    /// The classpath location of the bundled import-failure localization
    /// script.
    private static final String IMPORT_ERRORS_SCRIPT_RESOURCE = "/assets/ayaka/import-errors-zh.js";

    /// The registry id of the bundled compile-error localization script
    /// (US5 / FR-020..FR-022).
    public static final String COMPILE_ERRORS_SCRIPT_ID = "compile-errors-zh";

    /// The idempotency guard expression of the bundled compile-error
    /// localization script.
    private static final String COMPILE_ERRORS_GUARD = "window.__ayakaCompileErrorsZh";

    /// The classpath location of the bundled compile-error localization
    /// script.
    private static final String COMPILE_ERRORS_SCRIPT_RESOURCE = "/assets/ayaka/compile-errors-zh.js";

    /// Matches a project page URL of the local Overleaf web UI and captures
    /// the 24-hex project id.
    private static final Pattern PROJECT_URL_PATTERN = Pattern.compile("/project/([0-9a-fA-F]{24})");

    /// The budget for one synchronous script execution hop onto the FX
    /// thread before the document channel gives up.
    private static final long EXECUTE_SCRIPT_TIMEOUT_SECONDS = 30;

    static {
        registerBundledScript(EDITOR_SYNCTEX_SCRIPT_ID, EDITOR_SCRIPT_RESOURCE, EDITOR_SYNCTEX_GUARD);
        registerBundledScript(SYNC_BRIDGE_SCRIPT_ID, SYNC_BRIDGE_SCRIPT_RESOURCE, SYNC_BRIDGE_GUARD);
        registerBundledScript(IMPORT_ERRORS_SCRIPT_ID, IMPORT_ERRORS_SCRIPT_RESOURCE, IMPORT_ERRORS_GUARD);
        registerBundledScript(COMPILE_ERRORS_SCRIPT_ID, COMPILE_ERRORS_SCRIPT_RESOURCE, COMPILE_ERRORS_GUARD);
        WebDocumentChannel.initializeDefault(new WorkbenchHost());
    }

    /// The workbench stage.
    private final Stage stage;

    /// The embedded browser view over the Overleaf web UI.
    private final WebView webView;

    /// The 24-hex id of the project currently shown by the page, or `null`
    /// on any non-project page; maintained on the FX thread and read by
    /// [WorkbenchHost] from any thread.
    private volatile @Nullable String shownProjectId;

    /// Installs the session cookie supplier; see [sessionCookieProvider].
    ///
    /// @param provider supplies the `overleaf.sid` value, or `null` sessions
    public static void setSessionCookieProvider(@Nullable Supplier<String> provider) {
        sessionCookieProvider = provider;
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
        // The workbench opens on the port of the launcher's UI language
        // when that language is enabled on the server, the English base
        // port otherwise (plan decision D13 / US7).
        String languageUrl = AyakaleafService.baseUrlForLanguage(
                AyakaLanguages.fromJavaLocale(I18n.getLocale().getLocale()));
        try {
            instance = new WorkbenchWindow(languageUrl, null, true);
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

    /// Closes the open workbench window, if any (US9): used on local-user
    /// transitions so the embedded browser never keeps the previous
    /// user's session. Must be called on the FX thread.
    public static void closeIfOpen() {
        WorkbenchWindow current = instance;
        if (current != null) {
            current.stage.close();
        }
    }

    /// Opens (or brings to front) the guest collaboration workbench window
    /// (US7): the same embedded browser over the host's **forwarded**
    /// address instead of the local service. When the collaboration
    /// account pairing succeeded, the guest session cookie is injected up
    /// front so the workbench opens already signed in (FR-029); an
    /// unpaired guest still gets the workbench and can log in manually
    /// inside it.
    ///
    /// A missing guest base URL (no ready guest session) is ignored; the
    /// collab page keeps its entry disabled in that state.
    public static void openGuest() {
        WorkbenchWindow current = instance;
        if (current != null) {
            current.stage.show();
            current.stage.toFront();
            return;
        }
        String guestUrl = EasyTierManager.guestBaseUrl();
        if (guestUrl == null) {
            return;
        }
        boolean paired = CollabPairingService.state() == CollabPairingService.PairingState.PAIRED;
        String sessionCookie = paired ? CollabPairingService.guestSessionId() : null;
        try {
            instance = new WorkbenchWindow(guestUrl, sessionCookie, false);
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

    /// Opens (or brings to front) the workbench window on the given
    /// project page; an already-open window showing the project just
    /// comes to front. A not-running service surfaces the usual
    /// start-the-service guidance dialog.
    ///
    /// @param projectId the 24-hex Overleaf project id
    public static void openProject(String projectId) {
        FXUtils.runInFX(() -> {
            open();
            WorkbenchWindow current = instance;
            if (current == null) {
                return;
            }
            if (!projectId.equals(current.shownProjectId)) {
                current.webView.getEngine().load(
                        AyakaleafService.baseUrl() + "/project/" + projectId);
            }
        });
    }

    /// Creates the workbench window over `startUrl`. The local-service
    /// variant (`localService`) adds the admin-panel entry and the symbol
    /// patch re-load; the guest variant (US7) only browses the forwarded
    /// host address. An explicit session cookie (the guest collaboration
    /// session) wins over the wired provider.
    ///
    /// @param startUrl the URL loaded by the embedded browser
    /// @param explicitSessionCookie the session cookie to inject up front,
    ///        or `null` to fall back to the wired session-cookie provider
    /// @param localService whether the window browses the local service
    private WorkbenchWindow(String startUrl, @Nullable String explicitSessionCookie, boolean localService) {
        webView = new WebView();
        WebEngine engine = webView.getEngine();
        engine.setJavaScriptEnabled(true);

        stage = new Stage();
        stage.setTitle(workbenchTitle());

        // The static switch result resets with the launcher process while
        // the container keeps its patches: re-confirm once in the background.
        if (localService && !AyakaleafService.isLanguageSwitchAvailable()) {
            Schedulers.io().execute(AyakaleafService::refreshLanguageSwitchAvailability);
        }

        JFXButton externalButton = new JFXButton(i18n("ayaka.workbench.open_external"));
        externalButton.getStyleClass().add("jfx-button-border");
        externalButton.setOnAction(event -> FXUtils.openLink(startUrl));

        JFXButton closeButton = new JFXButton(i18n("ayaka.workbench.close"));
        closeButton.getStyleClass().add("jfx-button-border");
        closeButton.setOnAction(event -> stage.close());

        HBox toolBar;
        if (localService) {
            JFXButton adminButton = new JFXButton(i18n("ayaka.workbench.admin_panel"));
            adminButton.getStyleClass().add("jfx-button-border");
            adminButton.setOnAction(event -> engine.load(AyakaleafService.baseUrl() + "/admin"));
            toolBar = new HBox(8, externalButton, adminButton, closeButton);
        } else {
            toolBar = new HBox(8, externalButton, closeButton);
        }
        toolBar.setAlignment(Pos.CENTER_LEFT);
        toolBar.getStyleClass().add("workbench-toolbar");

        BorderPane root = new BorderPane();
        root.setTop(toolBar);
        root.setCenter(webView);

        stage.setScene(new Scene(root, 1280, 800));
        stage.setOnHidden(event -> instance = null);

        installPageLoadHook();
        injectSessionCookie(explicitSessionCookie);
        engine.load(startUrl);

        // The symbol panel patch (US12) may have changed the ide bundle
        // since the last window: consume its one-shot marker and re-load
        // once so a previously cached pre-patch bundle is never shown.
        if (localService && AyakaleafService.consumeSymbolPatchCacheRefresh()) {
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

    /// Reads a bundled script resource (UTF-8) and registers it in the
    /// script registry. A missing or unreadable resource only logs a
    /// warning and leaves the injection disabled — the workbench itself
    /// stays unaffected.
    ///
    /// @param scriptId the stable script identifier
    /// @param resource the classpath location of the script
    /// @param guardExpression the idempotency guard expression
    private static void registerBundledScript(String scriptId, String resource, String guardExpression) {
        String script;
        try (InputStream input = WorkbenchWindow.class.getResourceAsStream(resource)) {
            if (input == null) {
                LOG.warning("[AyakaLeaf] workbench script resource not found: " + resource);
                return;
            }
            script = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOG.warning("[AyakaLeaf] failed to read the workbench script resource " + resource, e);
            return;
        }
        AyakaScriptRegistry.getDefault().register(scriptId, script, guardExpression);
        LOG.info("[AyakaLeaf] workbench script '" + scriptId + "' loaded from " + resource
                + " (" + script.length() + " chars)");
    }

    /// Puts the session cookie into the global cookie manager so the
    /// embedded browser's first request is already authenticated. An
    /// explicit cookie (the paired guest collaboration session, US7) wins;
    /// without one, the wired provider supplies the current local-user
    /// session. A missing session is skipped: the user can still log in
    /// inside the workbench.
    private void injectSessionCookie(@Nullable String explicitCookie) {
        String sessionCookie = explicitCookie;
        if (sessionCookie == null || sessionCookie.isBlank()) {
            Supplier<String> provider = sessionCookieProvider;
            sessionCookie = provider == null ? null : provider.get();
        }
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

    /// Wires the page lifecycle: every load-state transition tries to
    /// execute the registered scripts (each guarded idempotent), tracks the
    /// shown project, and — once a load succeeded — installs the Java-side
    /// callback member for the sync bridge and reports page readiness to
    /// the document channel.
    private void installPageLoadHook() {
        webView.getEngine().getLoadWorker().stateProperty().addListener((observable, oldValue, newState) -> {
            if (newState == Worker.State.SCHEDULED || newState == Worker.State.RUNNING
                    || newState == Worker.State.SUCCEEDED) {
                AyakaScriptRegistry.getDefault().injectAll(webView.getEngine());
            }
            updateShownProject();
            if (newState == Worker.State.SUCCEEDED) {
                installSyncHostMember();
                notifyPageReady();
            }
        });
    }

    /// Recomputes [shownProjectId] from the engine's current location.
    private void updateShownProject() {
        String location = webView.getEngine().getLocation();
        Matcher matcher = PROJECT_URL_PATTERN.matcher(location == null ? "" : location);
        shownProjectId = matcher.find() ? matcher.group(1) : null;
    }

    /// Exposes the [SyncHostBridge] to the page as
    /// `window.ayakaSyncHost`, replacing any previous member; must run on
    /// the FX thread after a successful load so the window object exists.
    private void installSyncHostMember() {
        try {
            Object window = webView.getEngine().executeScript("window");
            if (window instanceof JSObject jsWindow) {
                jsWindow.setMember("ayakaSyncHost", new SyncHostBridge());
            }
        } catch (RuntimeException notReady) {
            LOG.warning("[AyakaLeaf] sync host member installation deferred: " + notReady.getMessage());
        }
    }

    /// Reports the finished project-page load to the document channel's
    /// page-ready callback (if installed); must run on the FX thread.
    private void notifyPageReady() {
        Consumer<String> callback = pageReadyCallback;
        String projectId = shownProjectId;
        if (callback != null && projectId != null) {
            callback.accept(projectId);
        }
    }

    /// The Java-side callback object exposed to the sync-bridge script as
    /// `window.ayakaSyncHost`: the page polls the editor content and calls
    /// [onRemoteDocChanged] (on the FX thread) whenever a remote change —
    /// a collaborator or the web editor itself — is observed.
    public static final class SyncHostBridge {

        /// Handles the page-side remote-change notification; called by
        /// the WebView from the FX thread.
        ///
        /// @param path the name/path of the changed document as seen by
        ///             the editor page
        public void onRemoteDocChanged(String path) {
            WebDocumentChannel channel = WebDocumentChannel.getDefault();
            if (channel != null && path != null && !path.isBlank()) {
                channel.onRemoteDocChanged(path);
            }
        }
    }

    /// The UI-side [WebDocumentChannel.Host]: adapts the transient
    /// workbench window to the core-side document channel. Every method
    /// may be called from any thread; WebView access hops onto the FX
    /// thread.
    private static final class WorkbenchHost implements WebDocumentChannel.Host {

        @Override
        public boolean isWorkbenchOpen() {
            return instance != null;
        }

        @Override
        public boolean isProjectShown(String projectId) {
            WorkbenchWindow current = instance;
            return current != null && projectId.equals(current.shownProjectId);
        }

        @Override
        public void openWorkbench(String projectId) {
            WorkbenchWindow.openProject(projectId);
        }

        @Override
        public @Nullable String executeScript(String script) {
            WorkbenchWindow current = instance;
            if (current == null) {
                return null;
            }
            FutureTask<@Nullable String> task = new FutureTask<>(
                    () -> executeScriptOnFx(current, script));
            if (Platform.isFxApplicationThread()) {
                // Called from the FX thread itself: run inline, a queued
                // hop would deadlock on the shared event thread.
                task.run();
            } else {
                FXUtils.runInFX(task);
            }
            try {
                return task.get(EXECUTE_SCRIPT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return null;
            } catch (ExecutionException | TimeoutException failure) {
                LOG.warning("[AyakaLeaf] document channel script execution failed", failure);
                return null;
            }
        }

        /// Evaluates the script in the workbench page; must run on the FX
        /// thread.
        private static @Nullable String executeScriptOnFx(WorkbenchWindow workbench, String script) {
            try {
                Object result = workbench.webView.getEngine().executeScript(script);
                return result == null ? null : String.valueOf(result);
            } catch (RuntimeException failure) {
                LOG.warning("[AyakaLeaf] document channel script failed: " + failure);
                return null;
            }
        }

        @Override
        public void setPageReadyCallback(@Nullable Consumer<String> callback) {
            pageReadyCallback = callback;
        }
    }
}
