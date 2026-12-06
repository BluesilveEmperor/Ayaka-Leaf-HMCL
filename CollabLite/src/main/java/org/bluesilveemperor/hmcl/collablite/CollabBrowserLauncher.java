// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.collablite;

import org.jetbrains.annotations.NotNullByDefault;

import java.awt.Desktop;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;

/// Opens the collaboration workbench in the user's default system browser
/// (US11). CollabLite embeds no browser component — the zero-dependency,
/// ≤50 MB package budget forbids one (FR-042) — so after a successful
/// pairing the guest reaches the host's workbench through the system
/// browser, entering the shown credentials manually.
@NotNullByDefault
public final class CollabBrowserLauncher {

    /// Hides the constructor; the launcher is a static facade.
    private CollabBrowserLauncher() {
    }

    /// Opens `url` in the default system browser.
    ///
    /// @param url the workbench entry URL to open
    /// @throws IOException when the desktop has no browser support or
    ///         launching the browser fails; the message is a user-ready
    ///         Chinese reason and never carries a credential
    public static void open(String url) throws IOException {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop()
                .isSupported(Desktop.Action.BROWSE)) {
            try {
                Desktop.getDesktop().browse(new URI(url));
                return;
            } catch (URISyntaxException malformed) {
                throw new IOException("协作地址无效：" + url, malformed);
            } catch (IOException failure) {
                throw new IOException("打开系统浏览器失败：" + failure.getMessage(), failure);
            }
        }
        throw new IOException("当前系统不支持自动打开浏览器，请手动复制协作地址。");
    }
}
