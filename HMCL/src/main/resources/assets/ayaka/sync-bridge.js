/*
 * Ayakaleaf 文档同步桥（sync-bridge.js）
 * ---------------------------------------------------------------------------
 * DocumentChannel 的页面侧（方案 R3）：文本写入走「编辑器同通道」。
 *
 * 工作方式（全部复用官方链路，不新增服务端接口）：
 *   1. beginSetDoc(path, content) 立即返回一个令牌，写入在后台执行；
 *   2. 目标是当前打开文档时，直接把 CodeMirror 文档整体替换
 *      （view.dispatch 全量 changes），交给页面自带的实时保存链路
 *      上行 —— 与手动敲字完全同一条通道，在线协作者数秒内可见；
 *   3. 目标不是当前打开文档时，先在文件树中按路径逐级展开并点击
 *      目标文件（DOM 驱动，结构变化时优雅失败），等编辑器装载完成
 *      后再整体替换；
 *   4. pollSetDoc(token) 供 Java 侧轮询结果：null=进行中，
 *      {"status":"applied"}=已写入，{"status":"failed","message":...}=失败，
 *      "unknown-token"=令牌失效；
 *   5. listDocs() 读取页面文件树（best effort，DOM 结构变化时退化为
 *      当前打开文档），权威文件树以 mongo 查询为准；
 *   6. 远端变更回调：每 2 秒轮询当前文档内容指纹，内容变化且不是
 *      本桥自身写入（回声抑制窗口）时，调用
 *      window.ayakaSyncHost.onRemoteDocChanged(path) 通知 Java 侧。
 *
 * 页面内部接口（与 editor-synctex.js 同源实证）：
 *   - window.overleaf.unstable.store.get('editor.view') → CodeMirror 6 视图；
 *   - window.overleaf.unstable.store.get('editor.open_doc_name') → 当前文档名。
 *
 * 注入方式：经 AyakaScriptRegistry（T007）在每次页面加载时注入，
 *          幂等标记 window.__ayakaDocBridge。
 */

(() => {
  'use strict'

  if (window.__ayakaDocBridge) return

  const REMOTE_POLL_MS = 2000        // 远端变更指纹轮询间隔
  const REMOTE_SUPPRESS_MS = 4000    // 本桥写入后的回声抑制窗口
  const TREE_OPEN_TIMEOUT_MS = 8000  // 文件树打开目标文件的等待上限
  const TREE_OPEN_STEP_MS = 300      // 等待编辑器装载的轮询步长
  const TOKEN_LIMIT = 32             // 已完成令牌结果的保留上限

  const BINARY_EXT = /\.(png|jpe?g|gif|bmp|webp|svgz?|pdf|zip|gz|bz2|xz|7z|rar|t?gz|tar|tiff?|ico|mp[34]|wav|ogg|flac|mov|avi|mkv|docx?|xlsx?|pptx?|eps|ps)$/i

  const state = {
    tokenSeq: 0,
    results: new Map(),        // token -> {status, message} | null（进行中）
    suppressRemoteUntil: 0,    // 本桥写入的回声抑制截止时间
    lastSnapshot: null         // {name, hash} 上一次指纹
  }

  /* ------------------------------------------------------------------ *
   * 页面内部访问
   * ------------------------------------------------------------------ */

  function getStore() {
    try {
      return window.overleaf?.unstable?.store ?? null
    } catch {
      return null
    }
  }

  function getEditorView() {
    const store = getStore()
    if (!store || typeof store.get !== 'function') return null
    try {
      const view = store.get('editor.view')
      return view?.state?.doc ? view : null
    } catch {
      return null
    }
  }

  function getOpenDocName() {
    const store = getStore()
    if (!store || typeof store.get !== 'function') return ''
    try {
      return store.get('editor.open_doc_name') || ''
    } catch {
      return ''
    }
  }

  function normPath(p) {
    return String(p == null ? '' : p).replace(/\\/g, '/').replace(/\/+/g, '/')
      .replace(/^\.\//, '').replace(/^\/+/, '').replace(/\/+$/, '')
  }

  // 编辑器打开的是文件实体名（可能不含目录前缀），按后缀匹配路径
  function matchesOpenDoc(openName, path) {
    const a = normPath(openName)
    const b = normPath(path)
    if (!a || !b) return false
    if (a === b) return true
    return a.endsWith('/' + b) || b.endsWith('/' + a) || b.endsWith('/' + a.split('/').pop())
  }

  function hashText(text) {
    // djb2：足够区分内容变更即可，不做加密
    let h = 5381
    for (let i = 0; i < text.length; i++) {
      h = ((h << 5) + h + text.charCodeAt(i)) | 0
    }
    return text.length + ':' + h
  }

  function sleep(ms) {
    return new Promise(resolve => window.setTimeout(resolve, ms))
  }

  /* ------------------------------------------------------------------ *
   * 文件树（DOM 驱动，best effort）
   * ------------------------------------------------------------------ */

  function treeItemName(item) {
    const label = item.getAttribute('aria-label')
    if (label && label.trim()) return label.trim()
    return (item.textContent || '').trim()
  }

  function isFolderItem(item) {
    return item.getAttribute('aria-expanded') !== null || !!item.querySelector('[role="group"]')
  }

  function findTreeItem(fileName) {
    for (const item of document.querySelectorAll('[role="treeitem"]')) {
      if (isFolderItem(item)) continue
      const name = treeItemName(item)
      if (!name) continue
      if (name === fileName || name.endsWith('/' + fileName)) return item
    }
    return null
  }

  function findFolderItem(folderName) {
    for (const item of document.querySelectorAll('[role="treeitem"]')) {
      if (!isFolderItem(item)) continue
      const name = treeItemName(item)
      if (!name) continue
      if (name === folderName || name.endsWith('/' + folderName)) return item
    }
    return null
  }

  function clickTreeItem(item) {
    const clickable = item.querySelector('[tabindex], a, button') || item
    clickable.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, view: window }))
  }

  // 逐级展开目录并点击目标文件；任何一步失败都返回 false 交由上层报错
  async function openInTree(path) {
    const segments = normPath(path).split('/').filter(Boolean)
    if (segments.length === 0) return false
    const fileName = segments.pop()
    // 先展开各级目录（可能已展开，重复点击有折叠风险，仅点 aria-expanded="false" 的）
    for (const folder of segments) {
      let node = findFolderItem(folder)
      if (!node) return false
      if (node.getAttribute('aria-expanded') === 'false') {
        clickTreeItem(node)
        await sleep(TREE_OPEN_STEP_MS)
        node = findFolderItem(folder)
        if (!node) return false
      }
    }
    const target = findTreeItem(fileName)
    if (!target) return false
    clickTreeItem(target)
    return true
  }

  // 由 DOM 组装相对路径：沿 [role="group"] 祖先链回溯各级文件夹名
  function pathOfTreeItem(item, fileName) {
    const parts = [fileName]
    let group = item.closest ? item.closest('[role="group"]') : null
    let guard = 0
    while (group && guard++ < 12) {
      const owner = group.parentElement
      if (!owner) break
      const folderName = treeItemName(owner)
      if (folderName) parts.unshift(folderName)
      group = owner.closest ? owner.closest('[role="group"]') : null
    }
    return parts.join('/')
  }

  /* ------------------------------------------------------------------ *
   * 写入（编辑器同通道）
   * ------------------------------------------------------------------ */

  function applyToOpenDoc(view, content) {
    const length = view.state.doc.length
    view.dispatch({ changes: { from: 0, to: length, insert: content } })
  }

  function finish(token, status, message) {
    state.results.set(token, { status, message: message || '' })
    // 上限淘汰最旧结果，防止令牌表无限增长
    while (state.results.size > TOKEN_LIMIT) {
      const oldest = state.results.keys().next().value
      state.results.delete(oldest)
    }
  }

  async function runSetDoc(token, path, content) {
    const normalized = normPath(path)
    try {
      const view = getEditorView()
      const openName = getOpenDocName()
      if (view && openName && matchesOpenDoc(openName, normalized)) {
        applyToOpenDoc(view, content)
        state.suppressRemoteUntil = Date.now() + REMOTE_SUPPRESS_MS
        finish(token, 'applied', '')
        return
      }
      // 目标不是当前文档：先在文件树中打开它再整体替换
      const opened = await openInTree(normalized)
      if (!opened) {
        finish(token, 'failed', '编辑器未打开目标文件，且文件树中未找到：' + normalized)
        return
      }
      const deadline = Date.now() + TREE_OPEN_TIMEOUT_MS
      while (Date.now() < deadline) {
        await sleep(TREE_OPEN_STEP_MS)
        const nextView = getEditorView()
        const nextName = getOpenDocName()
        if (nextView && nextName && matchesOpenDoc(nextName, normalized)) {
          applyToOpenDoc(nextView, content)
          state.suppressRemoteUntil = Date.now() + REMOTE_SUPPRESS_MS
          finish(token, 'applied', '')
          return
        }
      }
      finish(token, 'failed', '目标文件在文件树中打开超时：' + normalized)
    } catch (err) {
      finish(token, 'failed', String((err && err.message) || err))
    }
  }

  /* ------------------------------------------------------------------ *
   * 远端变更监听
   * ------------------------------------------------------------------ */

  function notifyRemoteChanged(path) {
    try {
      if (window.ayakaSyncHost && typeof window.ayakaSyncHost.onRemoteDocChanged === 'function') {
        window.ayakaSyncHost.onRemoteDocChanged(path)
      }
    } catch {
      // 回调失败不影响页面
    }
  }

  function remoteChangeTick() {
    const view = getEditorView()
    const name = getOpenDocName()
    if (!view || !name) {
      state.lastSnapshot = null
      return
    }
    const snapshot = { name, hash: hashText(view.state.doc.toString()) }
    const last = state.lastSnapshot
    state.lastSnapshot = snapshot
    if (!last) return
    if (last.name !== snapshot.name) return                  // 切换了文档
    if (last.hash === snapshot.hash) return                  // 内容未变
    if (Date.now() < state.suppressRemoteUntil) return       // 本桥自身写入的回声
    notifyRemoteChanged(name)
  }

  window.setInterval(() => {
    try {
      remoteChangeTick()
    } catch {
      // 监听器绝不能把页面搞挂
    }
  }, REMOTE_POLL_MS)

  /* ------------------------------------------------------------------ *
   * 对 Java 暴露的桥接口
   * ------------------------------------------------------------------ */

  window.__ayakaDocBridge = {
    getOpenDocName() {
      return getOpenDocName()
    },

    beginSetDoc(path, content) {
      const token = 't' + (++state.tokenSeq)
      state.results.set(token, null)
      runSetDoc(token, String(path == null ? '' : path), String(content == null ? '' : content))
      return token
    },

    pollSetDoc(token) {
      const entry = state.results.get(String(token == null ? '' : token))
      if (entry === undefined) return 'unknown-token'
      if (entry === null) return null // 进行中
      return JSON.stringify(entry)
    },

    listDocs() {
      const out = []
      const seen = new Set()
      try {
        for (const item of document.querySelectorAll('[role="treeitem"]')) {
          if (isFolderItem(item)) continue
          const name = treeItemName(item)
          if (!name) continue
          const path = pathOfTreeItem(item, name)
          if (seen.has(path)) continue
          seen.add(path)
          out.push({ path, binary: BINARY_EXT.test(name) })
        }
      } catch {
        // DOM 结构变化时退化为当前打开文档
      }
      if (out.length === 0) {
        const open = getOpenDocName()
        if (open) out.push({ path: normPath(open), binary: false })
      }
      return JSON.stringify(out)
    }
  }
})()
