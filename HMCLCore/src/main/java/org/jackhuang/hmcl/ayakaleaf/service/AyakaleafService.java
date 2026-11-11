// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.ayakaleaf.service;

import org.jackhuang.hmcl.ayakaleaf.container.ContainerEngine;
import org.jackhuang.hmcl.ayakaleaf.container.EngineDiscovery;
import org.jackhuang.hmcl.ayakaleaf.container.EngineResult;
import org.jackhuang.hmcl.ayakaleaf.container.NoEngineException;
import org.jetbrains.annotations.NotNullByDefault;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/// Deploys and manages the AyakaLeaf LaTeX service stack on the local
/// container engine, following the docker-run style orchestration of the
/// reference implementation (plan decision D1).
///
/// All methods are <b>blocking</b> and must be called from an I/O scheduler
/// (see `Schedulers.io()`), never on the JavaFX application thread. Progress
/// and error texts are localized through the [Localizer] seam bound at
/// initialization; failures surface as [AyakaleafException] with
/// user-presentable messages, a missing engine as [NoEngineException]
/// carrying platform installation guidance, and user cancellation as
/// `java.util.concurrent.CancellationException`.
@NotNullByDefault
public final class AyakaleafService {

    private AyakaleafService() {
    }

    /// The live configuration seam, set once during launcher initialization.
    private static volatile AyakaleafConfig config;

    /// The text formatter, bound together with the configuration; falls back
    /// to returning the raw key so an uninitialized service stays observable.
    private static volatile Localizer localizer = (key, args) -> key;

    /// Binds the configuration and text formatter seams. Called once by the
    /// settings manager during startup.
    ///
    /// @param cfg the live settings store backing all service operations
    /// @param text the localizer formatting progress and error messages
    public static void initialize(AyakaleafConfig cfg, Localizer text) {
        config = cfg;
        localizer = text;
    }

    /// Formats an i18n key through the bound localizer.
    private static String tr(String key, Object... args) {
        return localizer.format(key, args);
    }

    /// Returns the bound configuration.
    ///
    /// @throws IllegalStateException when the service has not been initialized
    private static AyakaleafConfig requireConfig() {
        AyakaleafConfig cfg = config;
        if (cfg == null) {
            throw new IllegalStateException("AyakaleafService has not been initialized");
        }
        return cfg;
    }

    /// Returns the Overleaf image reference in use: the configured override
    /// when non-blank, otherwise the default pinned image.
    public static String effectiveOverleafImage() {
        String override = requireConfig().getOverleafImage().trim();
        return override.isEmpty() ? ContainerConstants.DEFAULT_OVERLEAF_IMAGE : override;
    }

    /// Returns the images required by the current configuration, ordered
    /// small-to-large so quick failures surface before the big Overleaf pull.
    public static List<String> requiredImages() {
        AyakaleafConfig cfg = requireConfig();
        List<String> images = new ArrayList<>();
        images.add(ContainerConstants.MONGO_IMAGE);
        images.add(ContainerConstants.REDIS_IMAGE);
        if (cfg.isGitBridgeEnabled()) {
            images.add(ContainerConstants.DEFAULT_GIT_BRIDGE_IMAGE);
        }
        images.add(effectiveOverleafImage());
        return images;
    }

    /// Returns the data volumes required by the current configuration: the
    /// four base volumes plus the Git-Bridge volume when that sidecar is enabled.
    public static List<String> activeDataVolumes() {
        AyakaleafConfig cfg = requireConfig();
        List<String> volumes = new ArrayList<>(ContainerConstants.BASE_DATA_VOLUMES);
        if (cfg.isGitBridgeEnabled()) {
            volumes.add(ContainerConstants.VOLUME_GIT_BRIDGE_DATA);
        }
        return volumes;
    }

    /// Deploys the embedded runtime: engine discovery, per-image online pull
    /// (already-present images, including tar-imported ones, are skipped),
    /// then idempotent creation of the data volumes and the service network.
    ///
    /// The deployed flag is persisted only after every step succeeded, so a
    /// cancelled or failed run leaves no half-deployed state behind (a rerun
    /// resumes at the first missing piece).
    ///
    /// @param progress receives localized step descriptions; called on the worker thread
    /// @param cancelToken cooperative cancellation shared with the UI
    /// @throws NoEngineException when no container engine is available; the message
    ///         carries platform installation guidance
    /// @throws AyakaleafException when an engine command fails
    public static void deploy(Consumer<String> progress, CancelToken cancelToken)
            throws NoEngineException, AyakaleafException {
        AyakaleafConfig cfg = requireConfig();

        progress.accept(tr("ayaka.deploy.step.check_engine"));
        ContainerEngine engine = EngineDiscovery.findEngine();

        progress.accept(tr("ayaka.deploy.step.check_images"));
        for (String image : requiredImages()) {
            cancelToken.throwIfCancelled();
            if (engine.imageExists(image)) {
                progress.accept(tr("ayaka.deploy.step.image_ready", image));
                continue;
            }
            progress.accept(tr("ayaka.deploy.step.pull_image", image));
            EngineResult result = engine.pull(image);
            if (!result.isSuccess()) {
                throw new AyakaleafException(tr("ayaka.deploy.error.pull_failed", image) + "\n" + result.getErrorText());
            }
        }

        ensureVolumes(engine, progress, cancelToken);
        ensureNetwork(engine, progress, cancelToken);

        cfg.setDeployed(true);
        progress.accept(tr("ayaka.deploy.step.done"));
    }

    /// Creates the configured data volumes, skipping existing ones.
    private static void ensureVolumes(ContainerEngine engine, Consumer<String> progress, CancelToken cancelToken)
            throws AyakaleafException {
        progress.accept(tr("ayaka.deploy.step.create_volumes"));
        for (String volume : activeDataVolumes()) {
            cancelToken.throwIfCancelled();
            if (engine.volumeExists(volume)) {
                continue;
            }
            EngineResult result = engine.createVolume(volume);
            if (!result.isSuccess() && !reportsAlreadyExists(result)) {
                throw new AyakaleafException(tr("ayaka.deploy.error.volume_failed", volume) + "\n" + result.getErrorText());
            }
        }
    }

    /// Creates the service network, treating an existing network as success.
    private static void ensureNetwork(ContainerEngine engine, Consumer<String> progress, CancelToken cancelToken)
            throws AyakaleafException {
        cancelToken.throwIfCancelled();
        if (engine.networkExists(ContainerConstants.NETWORK_NAME)) {
            return;
        }
        progress.accept(tr("ayaka.deploy.step.create_network"));
        EngineResult result = engine.createNetwork(ContainerConstants.NETWORK_NAME);
        if (!result.isSuccess() && !reportsAlreadyExists(result)) {
            throw new AyakaleafException(tr("ayaka.deploy.error.network_failed") + "\n" + result.getErrorText());
        }
    }

    /// Returns whether an engine failure output means the resource already
    /// exists (some engines report this instead of exiting successfully when
    /// a create races with an existing resource).
    private static boolean reportsAlreadyExists(EngineResult result) {
        String text = (result.stdout() + " " + result.stderr()).toLowerCase(Locale.ROOT);
        return text.contains("already_exists") || text.contains("already exists") || text.contains("already in use");
    }
}
