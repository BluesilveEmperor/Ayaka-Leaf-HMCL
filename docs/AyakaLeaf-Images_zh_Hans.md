# AyakaLeaf 运行时镜像要求（Pandoc 文档导入）

本文说明 Ayaka-Leaf-HMCL 对 Overleaf 运行时镜像的 Pandoc 3.x 构建层要求、
启动器的探测与降级行为，以及自定义镜像的构建对齐指引。
对应需求：US3 / FR-011–FR-014（`spec/pcl-parity/spec.md`）。

## 为什么镜像需要内置 Pandoc 3.x

Overleaf 的 .docx / .md 文档导入由 CLSI 的 ConversionManager 调用 `pandoc` 完成。
本项目的服务栈内没有 docker socket（WSLC 下不支持同级容器），CLSI 的
`DOCKER_RUNNER` 不可用，转换命令走 `LocalCommandRunner` —— 直接在 Overleaf
容器内执行 `pandoc`。镜像里缺少这个可执行文件时，Word / Markdown 导入一律失败
（服务端日志报 "pandoc conversion failed"）。

版本要求（与参考实现 PCL 的 `tools/runtime/pandoc` 构建层一致）：

- ConversionManager 实际调用形如
  `pandoc --extract-media=. --from docx+citations --citeproc ...`；
- `--citeproc` 需要 pandoc ≥ 2.11，`docx+citations` 输入格式需要 3.x；
- Ubuntu 22.04 仓库内的 pandoc 只有 2.9（遇到未知选项直接失败），不可用；
- 官方 `quay.io/sharelatex/pandoc` 镜像匿名拉取被拒，也不采用。

结论：**镜像必须内置 pandoc 3.x 静态可执行文件**（推荐 3.9 或更新的
GitHub Releases 静态包），仅安装发行版仓库版本是不够的。

## 启动器的探测与降级行为

- 服务就绪（readiness probe 通过）后，启动器在 Overleaf 容器内执行一次
  `pandoc --version`（15 秒预算），缓存「可用 / 版本行」结果；
- 「设置」页的「文档转换（Pandoc）」卡片显示「Pandoc 可用（版本行）」或
  「Pandoc 不可用」；启动器重启后若服务仍在运行，打开设置页会自动重新探测；
- **探测失败或镜像未内置 Pandoc 不会阻断服务启动**，也不影响除
  Word / Markdown 导入外的任何功能（编译、模板、宏包、同步等照常可用）；
- 工作台侧的 `import-errors-zh.js` 注入脚本（FR-012）始终生效：
  转换类导入超过 100MB 直接拦截并提示拆分；30–100MB 提示「转换较慢」；
  上传带 5 分钟兜底超时；导入失败按状态码归类为中文原因（网络 / 超限 /
  格式不支持 / 转换超时 / 缺 Pandoc / 服务内部错误）。

## 自定义镜像的构建对齐指引

对齐参考实现 PCL 的 `tools/runtime/pandoc/Dockerfile`：在 Overleaf 基础镜像
之上叠加一层 Pandoc 静态包安装层。要点：

1. 从 GitHub Releases 下载 pandoc 3.x 静态包（容器网络到不了 GitHub 时在
   宿主机下载后作为构建上下文传入；国内网络可加镜像前缀）；
2. 解包后将 `bin/pandoc` 安装到 `/usr/local/bin/pandoc`（amd64 / arm64 通配）；
3. 构建末尾自检：`pandoc --version` 至少输出 3.x 版本行，且
   `pandoc --list-extensions=docx` 包含 `citations`。

示例 Dockerfile（`PANDOC_VERSION` 按需覆盖）：

```dockerfile
ARG OVERLEAF_BASE_TAG=sharelatex/sharelatex:server-pro
FROM ${OVERLEAF_BASE_TAG}

ARG PANDOC_VERSION=3.9

# 静态包预先放入构建上下文（vendor/ 已 gitignore），通配符兼容 amd64/arm64
COPY vendor/pandoc-${PANDOC_VERSION}-linux-*.tar.gz /tmp/pandoc.tgz

RUN set -eux; \
    tar -xzf /tmp/pandoc.tgz -C /tmp; \
    install -m 0755 "/tmp/pandoc-${PANDOC_VERSION}/bin/pandoc" /usr/local/bin/pandoc; \
    rm -rf /tmp/pandoc.tgz "/tmp/pandoc-${PANDOC_VERSION}"; \
    pandoc --version | head -2; \
    pandoc --list-extensions=docx | grep -q citations
```

构建后在启动器「镜像」页的 Overleaf 镜像覆盖框中填入自定义镜像引用
（留空使用内置默认镜像），再启动服务；设置页的 Pandoc 状态行应变为
「可用（pandoc 3.x …）」。

## 相关任务与代码位置

| 内容 | 位置 |
| --- | --- |
| 启动后探测 / 缓存 / 设置页状态 | `HMCLCore/.../ayakaleaf/service/AyakaleafService.java`、`HMCL/.../ui/ayaka/AyakaSettingsPage.java` |
| 导入失败汉化 / 超大拦截 / 超时兜底 | `HMCL/src/main/resources/assets/ayaka/import-errors-zh.js`（经 `WorkbenchWindow` 脚本注册表注入） |
| Web 会话层内的独立探测入口 | `HMCLCore/.../ayakaleaf/web/OverleafWebClient.java#probePandoc` |
| 参考实现构建层 | PCL 仓库 `tools/runtime/pandoc/Dockerfile` |
