// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.ayakaleaf.service;

import org.jetbrains.annotations.NotNullByDefault;

/// The configuration seam between [AyakaleafService] (HMCLCore) and the
/// launcher settings store (HMCL `setting.AyakaleafSettings`).
///
/// The service lives in HMCLCore and must not depend on the HMCL UI module,
/// so it reads its deployment-and-runtime configuration through this
/// interface. The JavaFX-property-backed settings class implements it with
/// plain value accessors, keeping the service free of property types while
/// still observing live values (a property change is visible on the next
/// service call, exactly like the reference implementation's global config).
///
/// Methods are added incrementally as user stories need them; the single
/// production implementor is `org.jackhuang.hmcl.setting.AyakaleafSettings`.
@NotNullByDefault
public interface AyakaleafConfig {

    /// Returns the base HTTP port of the Overleaf web UI.
    int getPort();

    /// Returns whether the service stack has completed its first deployment.
    boolean isDeployed();

    /// Records whether the service stack has completed its first deployment.
    ///
    /// @param deployed the new deployed flag; persisted by the settings store
    void setDeployed(boolean deployed);

    /// Returns the Overleaf image reference override, or an empty string to
    /// select the default pinned image.
    String getOverleafImage();

    /// Returns whether the Git-Bridge sidecar is part of the service stack.
    boolean isGitBridgeEnabled();

    /// Returns the comma-separated list of enabled UI languages.
    String getEnabledLanguages();

    /// Returns whether the service accepts connections from the local network.
    boolean isAllowLanAccess();

    /// Returns the container profile fingerprint persisted for drift detection.
    String getContainerProfile();

    /// Records the container profile fingerprint for drift detection.
    ///
    /// @param profile the fingerprint string; persisted by the settings store
    void setContainerProfile(String profile);
}
