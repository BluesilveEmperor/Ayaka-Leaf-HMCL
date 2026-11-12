<!-- SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors -->
<!-- SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL -->

<div align="center">
    <img src="/HMCL/src/main/resources/assets/img/icon@8x.png" alt="AyakaLeafLauncher Logo" width="64"/>
</div>

<h1 align="center">AyakaLeafLauncher 绫叶 LaTeX 启动器</h1>

<div align="center">

**English** | 中文（本页）

</div>

---

*A desktop launcher that deploys a self-hosted, Overleaf-compatible LaTeX
workbench with one click — with SyncTeX-precise formula highlighting,
invite-code based remote collaboration, offline distribution and in-app
self-updates.*

## 简介

AyakaLeafLauncher 是一个开源、跨平台的桌面启动器：它在本机容器环境中一键部署
Overleaf 兼容的 LaTeX 在线工作台（Overleaf Server Pro + git-bridge + MongoDB
三容器服务栈），并通过内置的 JavaFX WebView 工作台窗口提供开箱即用的编辑体验。

核心能力：

- **一键部署**：自动发现本机可用的容器引擎（Windows 上的 WSL / Docker Desktop、
  Linux 上的 docker / podman、macOS 上的 docker CLI），拉取镜像并启动完整服务栈；
  部署进度实时可见。
- **公式级精准联动**：内置移植自参考实现的 `editor-synctex.js` 注入工作台页面，
  在编辑器选中行内公式、display 公式、align 多行环境或多栏文档片段时，PDF 侧
  高亮精确落在公式实际墨迹范围内，不误亮相邻行 / 栏；synctex.gz 缺失时自动回退
  官方高亮。人工验收清单见 [docs/synctex-acceptance.md](docs/synctex-acceptance.md)。
- **远程协作**：基于 EasyTier 的 P2P 组网。主持人一键生成邀请码（`A/` + 16 位
  校验位编码），协作者粘贴邀请码即可加入同一虚拟网络，通过端口转发直接访问主机
  工作台；支持隐藏 IP、自定义公共节点。
- **镜像管理**：查看本地镜像、离线导入 tar 包；配合 `runtime.7z` 离线分发包可在
  无外网环境完成部署（见下文）。
- **备份与恢复**：对项目数据卷进行备份 / 恢复，支持导出到本地任意位置。
- **本地账户**：本地用户管理（PBKDF2 密码哈希 + AES-GCM 加密存储会话凭据）。
- **多语言**：启动器界面内置 10 种语言；可为 Overleaf 实例启用多种界面语言并按
  语言分配独立端口。
- **自更新**：应用内检查更新，支持稳定（stable）与开发（dev）双通道，下载自动
  走公共加速代理并做 SHA-256 校验。

## 平台与前提条件

| 平台 | 容器引擎（按发现顺序） |
| --- | --- |
| Windows 10 1709+ / 11 | WSL（`wslc`，需 WSL 3.0+ 内置容器支持）；Docker Desktop（WSL2 后端） |
| Linux（x86-64 / arm64） | docker CLI；podman CLI |
| macOS 12+ | docker CLI（Docker Desktop / colima / OrbStack 均可） |

其他前提：

- 首次部署需要可访问 `ghcr.io` 的网络（或使用下述离线部署方式）；
- 协作功能需要可访问 GitHub / Gitee 之一以下载 EasyTier 核心（下载后离线可用，
  支持自定义公共节点）；
- 无需管理员权限：服务栈以 `no_tun` 模式组网，不创建虚拟网卡。

## 使用指南

1. 安装并启动上表中任一容器引擎；
2. 启动 AyakaLeafLauncher，在首页点击「部署」；
3. 部署完成后点击「打开工作台」，即可进入本地 Overleaf 界面；
4. 需要协作时进入「协作」页：主机端「开始协作」生成邀请码，协作者端粘贴邀请码
   「加入协作」；
5. 镜像、备份、账户与更新入口位于「镜像」「备份」与「设置」页。

### 离线部署（runtime.7z）

`runtime.7z`（约 4.2 GB）是打包好的服务栈镜像离线分发包，**按启动器版本分文件夹**
存放于分发网盘。使用方式：

1. 在网盘中找到与当前启动器版本**完全一致**的文件夹，下载其中的 `runtime.7z`；
2. 解压得到镜像 tar 包；
3. 在启动器「镜像」页导入这些 tar 包，随后按正常流程部署（拉取步骤会被本地镜像
   命中而跳过）。

### 更新通道

| 通道 | 来源 | 说明 |
| --- | --- | --- |
| `stable` | GitHub Releases 正式版 | 标记触发发布流水线构建，推荐日常使用 |
| `dev` | GitHub Releases 预发布 | `release.py --prerelease` 发布，尝鲜用途 |

在「设置 → 检查更新」中检查并安装更新；更新包下载优先经 `ghfast.top` /
`gh-proxy.com` 公共加速，附带 `.sha256` 校验文件时强制校验，更新在下次启动时生效。

## 构建

需要 JDK 17。

```bash
# 全量构建（含测试与 Checkstyle）
./gradlew build

# 仅构建可运行的启动器 jar（产物位于 HMCL/build/libs/）
./gradlew :HMCL:shadowJar
```

本地打包脚本在缺少 `runtime` 目录时仅提示、不阻塞构建。

### 离线自包含包（offline jar）

常规 jar 首次启动时需联网下载与平台匹配的 OpenJFX 依赖；离线包将对应平台的
OpenJFX 运行时（含原生库）直接内嵌进 jar，首次启动自解压到本地依赖缓存
（`.hmcl/dependencies/`，SHA-1 校验），全程无需外网。缓存损坏时同样从内嵌资源
修复，不回退网络。

```bash
# 构建全部 12 个平台的离线包（构建机需可访问 Maven Central）
./gradlew :HMCL:offlineJars

# 仅构建单个平台，如 windows-x86_64
./gradlew :HMCL:offlineJar-windows-x86_64
```

产物位于 `HMCL/build/libs/`，命名为 `HMCL-<version>-offline-<platform>.jar`
（附带 `.sha1` / `.sha256` / `.sha512` 校验文件）。各平台对应关系：

| `<platform>` | 目标系统 |
| --- | --- |
| `windows-x86_64` / `windows-x86` / `windows-arm64` | Windows x64 / x86 / ARM64 |
| `macos-x86_64` / `macos-arm64` | macOS Intel / Apple Silicon |
| `linux-x86_64` / `linux-arm64` / `linux-arm32` | Linux x64 / ARM64 / ARM32 |
| `linux-loongarch64` / `linux-loongarch64_ow` | Linux LoongArch64（glibc / OpenEuler） |
| `linux-riscv64` | Linux RISC-V 64 |
| `freebsd-x86_64` | FreeBSD x64 |

离线包内嵌的是对应平台的 OpenJFX 原生库，分发时请选择与目标系统架构一致的包；
常规构建（`build` / `shadowJar`）产物不包含内嵌依赖，行为与之前完全一致。

## 文档

- [docs/README.md](docs/README.md) — 文档索引
- [docs/synctex-acceptance.md](docs/synctex-acceptance.md) — 联动精度人工验收清单
- [docs/Contributing.md](docs/Contributing.md) — 贡献与调试指南
- [docs/Localization.md](docs/Localization.md) — 本地化指南

## 许可与合规

- 本启动器代码以 **GPL-3.0-or-later WITH AdditionRef-HMCL** 授权（继承自上游
  HMCL，详见仓库根目录 `LICENSE`）。
- 启动器**不分发** Overleaf 本体：Overleaf Pro / git-bridge / MongoDB 镜像由用户
  在运行时从 `ghcr.io` 拉取，或通过网盘的 `runtime.7z` 自行获取；Overleaf 及其
  相关组件遵循其各自的上游许可证（Overleaf 社区版为 AGPL-3.0），对应源码可在其
  上游仓库获取。
- 协作功能使用的 EasyTier 核心二进制（Apache-2.0）在首次使用时从官方 Release
  按固定 SHA-256 摘要校验下载，不随本仓库分发。
- 工作台内注入的 `editor-synctex.js` 移植自参考项目并保留其版权声明。

## 致谢

- [HMCL](https://github.com/HMCL-dev/HMCL) — 本项目的启动器基础框架上游。
- [Overleaf](https://github.com/overleaf/overleaf) — 工作台所部署的在线 LaTeX
  编辑器。
- [EasyTier](https://github.com/EasyTier/EasyTier) — 协作组网引擎。
