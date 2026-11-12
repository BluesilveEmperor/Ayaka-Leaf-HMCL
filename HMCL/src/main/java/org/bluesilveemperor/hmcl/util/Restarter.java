// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.util;

import org.bluesilveemperor.hmcl.upgrade.UpdateHandler;
import org.bluesilveemperor.hmcl.util.io.JarUtils;

import java.io.IOException;
import java.nio.file.Path;

import static org.bluesilveemperor.hmcl.util.logging.Logger.LOG;

/// @author Glavo
public final class Restarter {

    /// Restart the current application.
    public static void restartSelf() throws IOException {
        LOG.info("Restarting HMCL");

        Path thisJar = JarUtils.thisJarPath();
        if (thisJar == null) {
            throw new IOException("Failed to find current HMCL location");
        }

        UpdateHandler.startJava(thisJar);
    }

    private Restarter() {
    }
}
