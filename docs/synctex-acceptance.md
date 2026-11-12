# 工作台编辑器联动精度人工验收清单（SyncTeX 精准高亮）

本文档是 US14「工作台编辑器联动与 SyncTeX 精准高亮」的人工验收清单。
联动脚本 `HMCL/src/main/resources/assets/ayaka/editor-synctex.js` 由
`WorkbenchWindow` 在每次页面加载（SCHEDULED / RUNNING / SUCCEEDED）时通过
`executeScript` 注入，幂等守卫为 `window.__ayakaTexSyncSelection`。

> 参考项目未包含 `test-assets/synctex-highlight/` 目录（清单编制时确认），
> 下述 `main.tex` 夹具与 10 组场景依据脚本四段机制（数学区间扫描与事件派发、
> `/sync/code` 响应几何消歧、MutationObserver 墨迹扫描扩框、synctex.gz
> 客户端解析收窄）重建，行为口径与参考实现 `editor-synctex.js` 一致。

## 前置条件

1. 服务栈处于 RUNNING 状态（ServicePage 状态卡为绿色运行中）；
2. 已通过工作台内或 AccountCenter 完成登录（会话 Cookie 已注入）；
3. 打开一个 LaTeX 项目并完成至少一次编译（PDF 面板可见）；
4. 在工作台内按 F12（或右键 → 检查）打开 DevTools，确认控制台执行
   `window.__ayakaTexSyncSelection` 返回 `true`（注入生效；JavaFX WebView
   无 DevTools 时，以联动行为本身作为注入生效判据，日志中应出现
   `editor linkage script injected`）。

调试命令（脚本内置，控制台可用）：

| 命令 | 用途 |
| --- | --- |
| `window.__ayakaSyncSelectionNow()` | 手动触发一次选区联动 |
| `window.__ayakaDisambiguate(rects)` | 单测几何消歧函数 |
| `window.__ayakaParseSynctex(text)` | 单测 synctex 解析 |
| `window.__ayakaNoteCompile(resp)` | 手动注入 compile 响应记录 |
| `window.__ayakaNarrow(rects, url)` | 单测行内收窄 |
| `window.__ayakaRescanHighlights()` | 对现有高亮框重跑墨迹扫描 |

## 验收夹具 main.tex

新建项目，将以下内容保存为 `main.tex` 后编译：

```latex
\documentclass[12pt]{article}
\usepackage{amsmath}
\usepackage{multicol}
\begin{document}

\section{行内公式}
正文中混排行内公式 $E = mc^2$ 以及相邻两个行内公式
$\alpha + \beta$ 与 $\gamma \times \delta$，用于验证收窄与相邻不吞并。
本段是普通文字段落，不含任何数学环境，用于验证纯文本选区不触发同步。

\section{Display 公式}
\begin{equation}
  \int_0^\infty e^{-x^2}\,dx = \frac{\sqrt{\pi}}{2}
\end{equation}

高分式纵向溢出测试：
\[
  \frac{\dfrac{a}{b}}{\dfrac{c}{d}} + \sqrt{\frac{x^2+y^2}{z^2+w^2}}
\]

\section{Align 多行环境}
\begin{align}
  f(x) &= (x+1)^2 = x^2 + 2x + 1 \\
       &= x^2 + 2x + 2 - 1
\end{align}

矩阵环境：
\[
  \begin{pmatrix} 1 & 2 \\ 3 & 4 \end{pmatrix}
  \begin{bmatrix} x \\ y \end{bmatrix}
\]

\section{多栏排版}
\begin{multicols}{2}
左栏行内公式 $p + q$ 出现在前，随后是较长的左栏正文用于把右侧内容
排入右栏，右栏行内公式为 $m - n$。两栏公式应在同页并排出现，
用于验证高亮不跨栏。
\end{multicols}

\section{边界情况}
verbatim 中的货币符号与伪公式不应被识别：
\begin{verbatim}
  $not math here$ and \$100
\end{verbatim}

\end{document}
```

## 四类共 10 组验收场景

### 类别 A：行内公式收窄

**场景 1：行内公式选中后高亮收窄**
- 操作：在编辑器选中 `$E = mc^2$` 的任意连续片段（如 `mc^2`）。
- 期望：PDF 高亮框水平范围收窄到公式墨迹本身，而不是整行行盒；
  高亮随公式滚动定位。对应机制：公式选区标记（TTL 2500ms、行号 ±1
  容忍）→ `/sync/code` 消歧后全为整行行盒 → 客户端解析
  `output.synctex.gz` 的 math 记录（sp→bp 换算）水平收窄。
- 失败特征：整行横向全亮 = 收窄未生效。

**场景 2：相邻行内公式不吞并**
- 操作：选中 `$\alpha + \beta$`。
- 期望：高亮只覆盖该公式，不延伸到相邻的 `$\gamma \times \delta$`。
  对应机制：收窄按 math 区间水平边界改写；墨迹扫描的垂直空隙容忍
  gapY（≈2.2px）小于行距、水平 gapX（≈5px）小于公式间距。

**场景 3：同一选区短时间不重复触发**
- 操作：按住选中同一公式不放，随后 1 秒内重复点击选中同一区域。
- 期望：网络面板中 `/sync/code` 请求不密集重复（同一选区 1200ms
  静默期内去重）；高亮行为稳定。

### 类别 B：display / align 完整框住（含首行救回）

**场景 4：display 公式完整框住（纵向溢出扩框）**
- 操作：选中高分式 `\[ ... \]` 整体（含 `\dfrac` 嵌套）。
- 期望：高亮框完整覆盖公式的上下墨迹（含分式纵向溢出部分），
  不裁掉分母/根号下沿。对应机制：MutationObserver 捕获黄色高亮
  div 后，canvas 墨迹扫描向上/向下扩张到墨迹边界（容忍少量空白行）。

**场景 5：align 多行环境逐行小框、无整栏宽噪音**
- 操作：选中 `align` 环境两行。
- 期望：每行得到内容级小高亮框；服务端混入的整栏宽行盒被判定为
  行级噪音丢弃（其纵向范围内装有更窄小盒），高亮不整栏宽。
  对应机制：`/sync/code` 响应消歧第 3 条（宽盒内含窄盒 → 丢宽盒）。

**场景 6：align 首行救回（height=0 退化矩形）**
- 操作：仅选中 `align` 环境首行（`f(x) &= (x+1)^2 ...`）。
- 期望：高亮可见（不因 height=0 而消失），且落在首行墨迹上；
  页面自动滚动到该位置。对应机制：整页只剩退化矩形时回退保留，
  墨迹扫描对零高度矩形从原位置上下搜索第一行墨迹作种子救回；
  画布未渲染时最多重试 5 次（间隔 350ms）。

### 类别 C：多栏不误亮

**场景 7：左栏行内公式不跨栏**
- 操作：在多栏节选中左栏的 `$p + q$`。
- 期望：高亮只出现在左栏公式处，右栏 `$m - n$` 不亮。对应机制：
  墨迹水平扩张容忍度（gapX≈5px + 搜索余量 28px）小于栏间距，
  栏沟空白天然阻断扩张；收窄使用 synctex 中该公式的精确水平区间。

**场景 8：跨栏行盒噪音不误杀/不误亮**
- 操作：选中右栏的 `$m - n$`。
- 期望：高亮落在右栏公式；消歧的横向重叠检查（行盒在 A 栏、
  碎片在 B 栏时不判为噪音）不产生跨栏的高亮框。

### 类别 D：synctex.gz 缺失回退

**场景 9：synctex.gz 不可用时回退官方行为**
- 操作：项目设置中关闭 synctex 产物（或删除编译输出中的
  `output.synctex.gz`）后重新编译，再选中行内公式 `$E = mc^2$`。
- 期望：不报错、高亮回退为官方整行行盒行为（收窄各前提失败时
  原样返回），滚动定位仍正常；控制台无未捕获异常。

**场景 10：页面导航/刷新后自动重注入**
- 操作：在工作台内点击项目列表跳转、刷新页面（工具栏重新载入），
  然后选中行内公式。
- 期望：脚本随每次加载自动重注入（导航后守卫重建），联动继续
  生效；纯文本段落选中仍不触发同步；工具栏"跳到 PDF"官方按钮
  行为与未注入时完全一致（回归保护）。

## 通过标准

- 10 组场景全部达到"期望"描述；
- 类别 A/B/C 的失败特征（整行亮、吞并相邻、跨栏、首行不可见）
  均不出现；
- 类别 D 两个回退场景无异常且官方行为无损。

任何一组不通过时，记录：场景编号、PDF 截屏、控制台日志、
`/sync/code` 响应 JSON（DevTools 网络面板）与 `output.synctex.gz`
产物，以便复现。
