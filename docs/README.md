<!-- SPDX-FileCopyrightText: Copyright (C) 2026 The AyakaLeafLauncher Authors -->
<!-- SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL -->

# AyakaLeafLauncher 文档索引

本目录存放 AyakaLeafLauncher 的项目文档。项目定位、平台前提、部署 / 使用 /
构建指南与许可合规说明见[仓库根目录 README](../README.md)。

## 当前文档

| 文档 | 说明 |
| --- | --- |
| [pcl-parity-acceptance.md](pcl-parity-acceptance.md) | PCL 功能对齐人工验收清单：中文模板库、宏包管理、Pandoc 导入、双向同步、编辑体验增强、MCP、协作配对、账号管理、多用户、环境自检、CollabLite 共 11 项能力的逐场景验收步骤与通过标准 |
| [synctex-acceptance.md](synctex-acceptance.md) | 联动精度人工验收清单：行内公式收窄、display/align 完整框住、多栏不误亮、synctex.gz 缺失回退四类场景共 10 组实测用例（含 main.tex 夹具） |
| [Contributing.md](Contributing.md)（[简体](Contributing_zh_Hans.md) / [繁體](Contributing_zh_Hant.md)） | 构建与调试指南（沿用上游 HMCL 的构建体系与调试选项说明） |
| [Localization.md](Localization.md)（[简体](Localization_zh_Hans.md) / [繁體](Localization_zh_Hant.md)） | 本地化指南：`I18N*.properties` 的维护与新增语言流程 |

## 上游遗留文档

以下文档继承自上游 HMCL 仓库，描述的是其 Minecraft 启动器的发布节奏与平台支持，
**与 AyakaLeafLauncher 的功能无关**，仅作历史参考保留：

- 各语言版 HMCL README（`README_zh_Hans.md`、`README_zh_Hant.md`、`README_ja.md`、
  `README_es.md`、`README_ru.md`、`README_uk.md`、`README_lzh.md`、
  `README_en_Qabs.md`）
- `PLATFORM.md`（含各语言版本）
- `ReleaseSchedule.md`（含各语言版本）

## schemas 目录

`schemas/` 存放构建期使用的 JSON Schema 定义（沿用上游构建体系）。
