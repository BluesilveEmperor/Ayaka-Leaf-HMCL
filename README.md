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
workbench with one click — with a Chinese template library, TeX Live macro
package management, Pandoc document import, two-way folder sync, SyncTeX-
precise formula highlighting, invite-code based remote collaboration with
zero-form auto-pairing, an MCP endpoint for AI agents, and in-app
self-updates.*

## 简介

AyakaLeafLauncher 是一个开源、跨平台的桌面启动器：它在本机容器环境中一键部署
Overleaf 兼容的 LaTeX 在线工作台（Overleaf Server Pro + git-bridge + MongoDB
三容器服务栈），并通过内置的 JavaFX WebView 工作台窗口提供开箱即用的编辑体验。

核心能力：

- **一键部署**：自动发现本机可用的容器引擎（Windows 上的 WSL / Docker Desktop、
  Linux 上的 docker / podman、macOS 上的 docker CLI），拉取镜像并启动完整服务栈；
  部署进度实时可见。
- **首启环境自检**：首次启动（或部署前）逐项检测容器引擎可用性，缺失项标红并给出
  可视化修复引导（自动修复命令 / 手动指引）；上次全部通过后快速放行；环境未就绪时
  阻止部署并引导至「服务台 → 环境自检」。
- **中文模板库**：内置 5 个中文模板、覆盖中学试卷 / 高中答题卡 / 本科毕设 / 竞赛
  报告 / 国内期刊 4 类场景；「一键新建」以当前用户会话直接创建项目并在工作台中打开，
  失败中文提示、绝不覆盖既有项目。
- **宏包管理**：图形化搜索容器 TeX Live 宏包，支持安装 / 卸载（集合类置灰保护、
  卸载二次确认、中断可续装）；「放入项目」将宏包可加载文件平铺复制到项目根目录
  （排除 doc / README / 可执行文件 / .fmt，字体随包放入），放入后
  `\usepackage` 即可编译。
- **文档导入**：工作台新建项目时上传 .docx / .md，经容器内 Pandoc 转换为可编译的
  LaTeX 项目；>100MB 拦截提示拆分，设置页显示 Pandoc 可用性状态。
- **本地文件夹双向同步**：一个本地目录与一个项目建立双向绑定；本地修改防抖 1.5 秒
  准实时推送，远端修改 30 秒轮询拉取；双端冲突时远端版本落盘、本地修改另存
  `*.conflict-时间戳` 副本并显式通知，绝不静默覆盖。
- **编辑体验增强**：编译错误在日志后追加「【中文提示】」行（覆盖编码 / 缺宏包 /
  公式语法三类高频错误，官方跳转字段不动）；符号面板扩展为 10 个中文分类约 648
  个符号，点击写入编辑器光标处。
- **公式级精准联动**：内置移植自参考实现的 `editor-synctex.js` 注入工作台页面，
  在编辑器选中行内公式、display 公式、align 多行环境或多栏文档片段时，PDF 侧
  高亮精确落在公式实际墨迹范围内，不误亮相邻行 / 栏；synctex.gz 缺失时自动回退
  官方高亮。人工验收清单见 [docs/synctex-acceptance.md](docs/synctex-acceptance.md)。
- **远程协作与自动配对**：基于 EasyTier 的 P2P 组网。主持人一键生成邀请码（`A/` +
  16 位校验位编码），协作者粘贴邀请码即可加入同一虚拟网络，通过端口转发直接访问
  主机工作台；支持隐藏 IP、自定义公共节点。受邀方输入邀请码与显示名即自动注册并
  登录协作账号，全程零网页表单；同一邀请码重复加入复用既有账号。
- **CollabLite 轻量协作客户端**：面向「只需加入他人协作」队友的免安装轻量客户端
  （Windows / macOS / Linux，包体 ≤50MB、零运行时依赖），输入邀请码完成组网、
  发现、转发与自动配对后展示凭据并打开协作页面，随主程序 Release 以
  zip + SHA-256 分发。
- **MCP AI Agent 接入**：在本机回环地址提供 Streamable HTTP 的 MCP 服务（Bearer
  令牌鉴权），AI Agent 一次配置即可管理服务、浏览项目、读写文件与触发编译；可设
  「默认项目」省略项目参数；配置一键复制，接入 ≤4 步；不提供删除类工具。
- **镜像管理**：查看本地镜像、离线导入 tar 包；配合 `runtime.7z` 离线分发包可在
  无外网环境完成部署（见下文）。
- **备份与恢复**：对项目数据卷进行备份 / 恢复，支持导出到本地任意位置。
- **多用户与账号管理**：本地多用户注册 / 登录 / 切换（PBKDF2 密码哈希 + AES-GCM
  加密存储会话凭据；每用户独立数据目录、首个注册用户自动成为管理员、会话重启保持）；
  账号管理页列出站点全部服务端账号，支持搜索、状态统计、标签化标识与停用 / 重置
  密码 / 设管理员等操作，协作账号展示队友显示名与邮箱。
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

1. 安装并启动上表中任一容器引擎（首次启动会自动进入环境自检，按引导修复缺失项）；
2. 启动 AyakaLeafLauncher，在首页点击「部署」；
3. 部署完成后点击「打开工作台」，即可进入本地 Overleaf 界面；
4. 在「模板库」一键新建中文模板项目，或在新建项目时上传 .docx / .md 经 Pandoc
   导入；在「宏包管理」搜索、安装宏包或「放入项目」；
5. 需要协作时进入「协作」页：主机端「开始协作」生成邀请码，协作者端粘贴邀请码
   「加入协作」（自动配对，零网页表单）；只需加入的队友可使用 CollabLite 轻量
   客户端；
6. 镜像、备份、账户、同步绑定、MCP 配置与更新入口位于「镜像」「备份」与「设置」
   等页面。

### 离线部署（runtime.7z）

`runtime.7z`（约 4.2 GB）是打包好的服务栈镜像离线分发包，**按启动器版本分文件夹**
存放。**暂时的下载位置**：分发网盘启用前，请前往
[BluesilveEmperor/Ayaka-Leaf-PCL](https://github.com/BluesilveEmperor/Ayaka-Leaf-PCL)
仓库获取 `runtime.7z`。使用方式：

1. 在上述临时下载位置找到与当前启动器版本**完全一致**的文件夹，下载其中的
   `runtime.7z`；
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

### CollabLite 轻量协作客户端打包

CollabLite（`CollabLite/` 子项目）是面向受邀队友的免安装轻量客户端，构建时经
jlink 产出自带最小化运行时的分发包：

```bash
# 打包当前平台的 CollabLite 分发包（Windows 上产出 windows-x86_64）
./gradlew :CollabLite:packageCollabLite

# Release 流水线在三个平台（windows-x86_64 / macos-arm64 / linux-x86_64）矩阵上
# 各自打包，产物为 collablite-<version>-<platform>.zip（≤50MB）+ .sha256 校验文件
```

打包过程会按与主程序一致的固定 SHA-256 摘要从 Gitee / GitHub 下载 EasyTier v2.6.4
核心并校验；离线环境可在 `CollabLite/easytier/<platform>/` 预置二进制。jlink 仅能
为当前 JVM 平台产出运行时镜像，交叉打包需通过 `-PcollabLiteJdk.<platform>=<jdk home>`
指定目标平台的 JDK（含 `jmods`），否则对应平台任务跳过并说明原因。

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
- [docs/pcl-parity-acceptance.md](docs/pcl-parity-acceptance.md) — PCL 功能对齐
  （模板库 / 宏包 / 导入 / 同步 / MCP / 协作配对 / CollabLite 等 11 项能力）人工
  验收清单
- [docs/Contributing.md](docs/Contributing.md) — 贡献与调试指南
- [docs/Localization.md](docs/Localization.md) — 本地化指南

## 许可与合规

- 本启动器代码以 **GPL-3.0-or-later WITH AdditionRef-HMCL** 授权（继承自上游
  HMCL，详见仓库根目录 `LICENSE`）。
- 启动器**不分发** Overleaf 本体：Overleaf Pro / git-bridge / MongoDB 镜像由用户
  在运行时从 `ghcr.io` 拉取，或通过 `runtime.7z` 离线分发包自行获取（临时下载
  位置见上文「离线部署」）；Overleaf 及其相关组件遵循其各自的上游许可证
  （Overleaf 社区版为 AGPL-3.0），对应源码可在其上游仓库获取。
- 协作功能使用的 EasyTier 核心二进制（Apache-2.0）在首次使用时从官方 Release
  按固定 SHA-256 摘要校验下载，不随主程序启动器分发；CollabLite 分发包例外——
  打包时按同一固定 SHA-256 摘要下载并校验后随 zip 一起分发，以便受邀队友开箱即用。
- 工作台内注入的 `editor-synctex.js` 移植自参考项目并保留其版权声明。

## 致谢

- [HMCL](https://github.com/HMCL-dev/HMCL) — 本项目的启动器基础框架上游。
- [Overleaf](https://github.com/overleaf/overleaf) — 工作台所部署的在线 LaTeX
  编辑器。
- [EasyTier](https://github.com/EasyTier/EasyTier) — 协作组网引擎。
