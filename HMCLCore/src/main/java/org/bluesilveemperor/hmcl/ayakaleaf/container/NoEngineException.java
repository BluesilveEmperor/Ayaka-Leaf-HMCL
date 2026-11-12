// SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.bluesilveemperor.hmcl.ayakaleaf.container;

import org.bluesilveemperor.hmcl.util.platform.OperatingSystem;
import org.jetbrains.annotations.NotNullByDefault;

/// Thrown when no usable container engine is present on the current platform.
///
/// The message carries platform-specific installation guidance so the UI can display
/// actionable instructions instead of a raw failure.
@NotNullByDefault
public class NoEngineException extends Exception {

    /// Creates the exception with the given guidance message.
    public NoEngineException(String message) {
        super(message);
    }

    /// Builds the default guidance message for the current operating system.
    public static String guidanceFor(OperatingSystem os) {
        return switch (os) {
            case LINUX -> "未找到可用的容器引擎。请安装 Docker（https://docs.docker.com/engine/install/）"
                    + " 或 Podman（https://podman.io/getting-started/installation），"
                    + "并确认当前用户具有引擎访问权限（docker 组或 rootless 配置）。";
            case MACOS -> "未找到可用的容器引擎。请安装并启动 Docker Desktop、colima 或 OrbStack 之一，"
                    + "并确认 `docker` 命令在终端可用。";
            case WINDOWS -> "未找到可用的容器引擎。请将 WSL 升级到 3.0 或更高版本（wsl --update，"
                    + "使用内置 wslc 容器工具），或安装 Docker Desktop for Windows。";
            default -> "当前平台没有可用的容器引擎支持。";
        };
    }
}
