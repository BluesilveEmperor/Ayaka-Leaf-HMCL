// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ui.ayaka;

import javafx.scene.web.WebEngine;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// The multi-script injection registry of the embedded workbench
/// (plan decision: the former single `editorScript` slot becomes a
/// registry so SyncTeX linkage, compile-error localization, import
/// hints and the document sync bridge can be injected side by side).
///
/// Semantics:
///
/// - scripts are registered with a stable [AyakaScript#id] and injected
///   in registration order (LinkedHashMap);
/// - each script can be enabled/disabled independently — a disabled
///   script stays registered but is skipped on every injection;
/// - re-registering an existing id replaces its source (re-binding) and
///   re-enables it;
/// - every injection is idempotent: the per-script guard expression is
///   evaluated first and a `true` result skips the script;
/// - one script failing never blocks the others: failures are logged
///   and the remaining scripts still inject.
///
/// The registry is a process-wide singleton ([getDefault]) because the
/// workbench window is transient while script registrations (bound
/// resources, sync bridge) outlive individual windows.
///
/// [injectAll] must be called on the JavaFX application thread.
@NotNullByDefault
public final class AyakaScriptRegistry {

    /// The process-wide registry instance.
    private static final AyakaScriptRegistry DEFAULT = new AyakaScriptRegistry();

    /// Returns the process-wide registry instance.
    public static AyakaScriptRegistry getDefault() {
        return DEFAULT;
    }

    /// The registered scripts in registration order; guarded by `this`.
    private final Map<String, AyakaScript> scripts = new LinkedHashMap<>();

    /// The ids temporarily disabled; guarded by `this`.
    private final Set<String> disabled = new HashSet<>();

    private AyakaScriptRegistry() {
    }

    /// Registers (or re-binds) a script and enables it.
    ///
    /// @param script the script definition
    public synchronized void register(AyakaScript script) {
        scripts.put(script.id(), script);
        disabled.remove(script.id());
    }

    /// Registers (or re-binds) a script from its parts and enables it.
    ///
    /// @param id the stable script identifier
    /// @param source the full JavaScript source
    /// @param guardExpression the idempotency guard expression
    public void register(String id, String source, String guardExpression) {
        register(new AyakaScript(id, source, guardExpression));
    }

    /// Removes a script from the registry; unknown ids are ignored.
    ///
    /// @param id the script identifier
    public synchronized void unregister(String id) {
        scripts.remove(id);
        disabled.remove(id);
    }

    /// Enables or disables a registered script without unregistering it.
    ///
    /// An already-active script is not retroactively removed from the
    /// page; disabling takes effect from the next navigation.
    ///
    /// @param id the script identifier
    /// @param enabled whether the script participates in injections
    public synchronized void setEnabled(String id, boolean enabled) {
        if (enabled) {
            disabled.remove(id);
        } else if (scripts.containsKey(id)) {
            disabled.add(id);
        }
    }

    /// Returns whether a script with the given id is registered.
    ///
    /// @param id the script identifier
    public synchronized boolean isRegistered(String id) {
        return scripts.containsKey(id);
    }

    /// Returns whether a registered script participates in injections
    /// (registered and enabled; unknown ids answer `false`).
    ///
    /// @param id the script identifier
    public synchronized boolean isEnabled(String id) {
        return scripts.containsKey(id) && !disabled.contains(id);
    }

    /// Returns the registered script ids in registration order.
    @Unmodifiable
    public synchronized List<String> registeredIds() {
        return List.copyOf(scripts.keySet());
    }

    /// Injects every enabled script into the engine, in registration
    /// order, skipping scripts whose guard already reports them active.
    ///
    /// A script whose guard evaluation throws (page not ready yet) is
    /// deferred to the next load-state transition, matching the former
    /// single-slot behavior; a failing script body is logged and the
    /// remaining scripts still inject.
    ///
    /// @param engine the workbench web engine; must be called on the FX thread
    public void injectAll(WebEngine engine) {
        List<AyakaScript> snapshot;
        synchronized (this) {
            if (scripts.isEmpty()) {
                return;
            }
            snapshot = new ArrayList<>(scripts.size());
            for (AyakaScript script : scripts.values()) {
                if (!disabled.contains(script.id())) {
                    snapshot.add(script);
                }
            }
        }
        for (AyakaScript script : snapshot) {
            injectOne(engine, script);
        }
    }

    /// Attempts one script injection with its idempotency guard.
    private void injectOne(WebEngine engine, AyakaScript script) {
        try {
            Object guard = engine.executeScript(script.guardExpression());
            if (Boolean.TRUE.equals(guard)) {
                return;
            }
            engine.executeScript(script.source());
            Object applied = engine.executeScript(script.guardExpression());
            if (Boolean.TRUE.equals(applied)) {
                LOG.info("[AyakaLeaf] workbench script injected: " + script.id());
            } else {
                LOG.warning("[AyakaLeaf] workbench script " + script.id()
                        + " executed but the guard is not set yet");
            }
        } catch (RuntimeException notReady) {
            // The document may not accept script execution yet; the next
            // load-state transition retries.
            LOG.warning("[AyakaLeaf] workbench script " + script.id() + " injection deferred: "
                    + notReady.getMessage());
        }
    }
}
