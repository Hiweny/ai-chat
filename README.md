# AI Chat（Hiweny/ai-chat）

一个「纯前端 + 可选 Android 壳」的 AI 对话应用：

- **网页端**：原生 HTML / CSS / JavaScript，零后端，直接部署到 GitHub Pages 即可用。
- **APK 端**：Android 应用（包名 `com.hiweny.aichat`），内置同一个前端（`assets/web`），并带一个「本机网页 API」——把 **DeepSeek 官网网页版** 包装成 OpenAI 兼容的本地 HTTP 接口（`http://127.0.0.1:8787/v1`），让 AI Chat 通过它使用 DeepSeek 官方网页模型、网页自带联网 / 深度思考、防撤回拦截等能力。

> 当前版本：`1.0.42`（versionCode 42）。最近的 APK 可在 Releases 下载：`AIChat-<versionName>.apk`（tag 规则 `apk-v*`）。

---

## 一、整体架构

```text
┌────────────────────────── Android APK（ShellActivity，底部三页）──────────────────────────┐
│                                                                                          │
│  ┌─ 消息页 ─────────────┐   ┌─ 控制面板（原生设置页）─┐   ┌─ 网页对话页 ─────────────────┐ │
│  │ WebView: assets/web  │   │ 端口 / Key / 思考 / 搜索 │   │ WebView: chat.deepseek.com   │ │
│  │ 即 AI Chat 前端       │   │ 无状态模式（全量开关）   │   │ （WebHost，全局唯一）         │ │
│  │ (index.html/css/js)  │   │ 上下文上限 / 公告 / 日志 │   │ 由 bridge.js 驱动            │ │
│  └──────┬───────────────┘   └───────────┬────────────┘   └──────────────┬───────────────┘ │
│         │ window.AIChatNative(JS 桥)     │ SharedPreferences            │ window.DSKB      │
│         ▼                                ▼                              ▼ (注入脚本)       │
│  ┌────────────────── ChatHost（Java @JavascriptInterface）────────────────────────────┐   │
│  │ saveImage / 通知 / 本地文件 / dsSwitchSession / dsSessionState / dsSyncBindMode …  │   │
│  └───────────────────────────────────┬──────────────────────────────────────────────┘   │
│                                      ▼                                                   │
│  ┌──────────── ApiService（前台 Service，本地 OpenAI 兼容 HTTP :8787）──────────────┐    │
│  │ /v1/chat/completions（SSE/JSON）、/v1/models、/health、/app/*（内置前端）        │    │
│  │  PromptBuilder（组装整段提示词） → DeepSeekController → bridge.js → 官网页面      │    │
│  │  OpenAiAdapter / ToolMarkup（工具标记、引用清理、SSE 输出）                       │    │
│  │  会话管理：ds_mode(full/incremental) / ds_session_id / 换新 / 用量 / 防撤回 meta  │    │
│  └──────────────────────────────────────────────────────────────────────────────────┘    │
└──────────────────────────────────────────────────────────────────────────────────────────┘
```

### 1. 网页端（`index.html` + `css/style.css` + `js/app.js`）

- 所有业务都在 `js/app.js` 一个 IIFE 内：设置与迁移、会话/消息、提示词组装、供应商、生图/识图/搜索、Waifu 模式、技能（Skill）模块、本机会话模式与智能回填、设置面板、导入导出。
- 数据存储：
  - **IndexedDB**：对话与图片（对话内容大，不受 localStorage 5MB 限制）。
  - **localStorage**：`aichat_meta_v3`（设置 `settings`、用户/AI 档案、`activeConvId`）。旧版 `aichat_v2` 仅用于一次性迁移。
- 无构建步骤，浏览器直接打开或用静态服务器即可。

### 2. Android 壳（`android/`）

| 类 / 文件 | 职责 |
| --- | --- |
| `ShellActivity.java` | 主界面：底部三页（消息 / 控制面板 / 网页对话页）；`msgWeb` 加载内置前端（虚拟域名 `https://aichat.local/index.html`，由 `WebHost.shouldInterceptRequest` 从 assets 返回，不依赖本地 HTTP 服务）；网页对话页承载 DeepSeek 官网；内置控制面板 |
| `ChatHost.java` | 前端 `window.AIChatNative` 桥：图片保存（含 dataURL）、通知、本地文件/SAF 导出、剪贴板、`localApiState` / `apiConfig`、`dsSwitchSession` / `dsSessionState` / `dsSyncBindMode` / `dsSessionTokens` / `dsProbeUsage`、`webLock/webUnlock` 等 |
| `ApiService.java` | 前台 Service：本地 OpenAI 兼容 HTTP 服务（`HttpBridgeServer`，端口默认 8787，可局域网开放）；`handleChat` 处理 `ds_mode` 等协议、管理官网会话切换/新建、记录上下文用量、自动轮换（仅旧兼容路径）；`localApiState` 等状态 |
| `DeepSeekController.java` | 与网页对话页的 `bridge.js` 双向通信：`sendPrompt` / `sendPromptStream` / `newChat` / `attachFile` / `evalState` / `configure`（思考、联网开关） |
| `WebHost.java` | 全局唯一的 DeepSeek 官网 WebView（登录态持久化）；当前页面 sid / 是否就绪 / 导航等 |
| `PromptBuilder.java` | 把 OpenAI 请求体 `messages` 组装成给 DeepSeek 网页的整段提示词：`stateless=true` 走「完整上下文」（系统指令 + 摘要 + 全部历史），`stateless=false` 走「增量」（系统指令 + 上一条 assistant 之后的新增内容）；含工具块、联网说明、中段截断、图片附件上限等 |
| `OpenAiAdapter.java` / `ToolMarkup.java` / `ToolArgsFixer.java` / `LooseJson.java` / `JsonRepair.java` | 把 DeepSeek 输出转换成 OpenAI 响应（含 tool_calls 解析、标记残片剥离、参数按 Schema 归一化等） |
| `bridge.js`（`assets/bridge.js`） | 注入 DeepSeek 网页的驱动脚本：拦截 `/api/v0/chat/completion` 的 XHR，解析 SSE op 树（THINK/RESPONSE 分离）、**防撤回拦截**（`TEMPLATE_RESPONSE` / `CONTENT_FILTER` 时先缓存原始片段并标记 `recalled`）、自动填输入框/点发送/新建对话/附件、读取 `accumulated_token_usage` 等 |
| `HttpBridgeServer.java` / `Notifier.java` / `FloatingBallView.java` / `KeepAlive*.java` | HTTP 服务、通知与保活、悬浮球 |
| `shell` 原生控制面板 | 服务启停、端口、API Key、超时、思考/搜索策略、**无状态模式（全量模式）开关**、自动新开对话、上下文上限、单次输入上限、模型列表、日志、备份恢复等 |

### 3. 一次对话请求的完整数据流（本机 WebAPI）

1. 前端 `callChat()` 向 `http://127.0.0.1:8787/v1/chat/completions` POST（`stream: true`），请求体带：
   - `messages`：系统设定（`headBlocks`）+ 历史消息 + 本轮用户消息（OpenAI 格式）；总结请求只带摘要指令 + 待整理文本。
   - `ds_mode`：`full`（全量模式）或 `incremental`（增量模式）；总结/后台请求固定 `full`。
   - `ds_session_id`：仅增量模式且已有官网会话时带 sid；还没有时为 `""`（种子）。
   - `ds_no_search_prompt: true`（禁止原生再追加旧的联网说明，联网说明统一由前端提示词提供）。
   - `ds_summary_mode` / `ds_fresh_session`（总结请求）。
2. `ApiService.handleChat()` 解析模式：
   - **全量模式**：`PromptBuilder` 用 `stateless=true` 组完整上下文；发送前确保当前页面在一条**空白官网会话**（不是空白就先「开启新对话」）。
   - **增量模式 · 种子**（没有 sid）：同样组完整上下文，发送前确保空白官网会话；回复落定后把实际 sid 写入 `ds_meta.session_id`。
   - **增量模式 · 已落定**（有 sid）：`PromptBuilder` 用 `stateless=false` 只取「最后一条 assistant 之后」的新增内容（system 仍每轮带）；发送前确保页面就在这条官网会话（必要时 `resumeSession(sid)` 打开 `/a/chat/s/<sid>`）。
3. `DeepSeekController` 把提示词交给 `bridge.js`，后者驱动官网页面发消息，拦截 SSE → 流式返回思考/正文；**被防撤回时仍把拦截前的真实内容返回**，并置 `recalled=true`。
4. `ApiService` 在流末尾（或非流式响应顶层）追加 `ds_meta = {recalled, session_id, mode, error}`；非 200 错误体用 `bound_session_lost` / `context_length_exceeded` 等 code。
5. 前端 `callChat()` 解析 `ds_meta` 写入本轮 meta；助手消息落地时 `pushToTurnConv()` → `dsSettleTurn()` 做结算：确认送达 / 标记待补回（见「智能回填」）。增量模式首轮还会把 `session_id` 落为 `conv.dsBind.sid`。

---

## 二、会话模型（核心）

### 1. 两层分类，没有第三类

```
AIChat 会话
├── 本机 WebAPI 接口会话（providerId = 'local'）
│   ├── 全量模式 full        —— 控制面板「无状态模式」开
│   └── 增量模式 incremental —— 控制面板「无状态模式」关（默认）
└── 其它接口会话（免费接口 / 自定义 OpenAI 兼容接口）
```

- **接口跟随会话**：每个对话有自己的 `conv.providerId`（未指定时回落全局默认 `settings.chatProviderId`）。切换对话不会影响其它对话的接口。
- **不再存在「未绑定 / 已绑定」二元状态**，也没有「解绑」动作，页面右上角的🔗绑定按钮已移除。
- 所有本机会话都是「有状态」的：要么全量模式（每轮完整上下文、不依赖服务端记忆），要么增量模式（固定一条 DeepSeek 官网会话）。
- 预置会话「DeepSeek娘」与普通会话完全同构，只是预先填好了提示词/自画像/头像，**没有任何特殊的新开会话逻辑**。

### 2. 模式的读写与同步

| 位置 | 说明 |
| --- | --- |
| `conv.dsMode` | `'full'` / `'incremental'`。新建本机会话取 `settings.localModeDefault`（默认 `incremental`）。 |
| `conv.dsBind` | 增量模式专用：`{ sid, since, boundAt, prevSid? }`。`sid` 为空 = 待种子（下一条消息作为种子建立绑定）；非空 = 已固定在该官网会话。 |
| `settings.localModeDefault` | 新会话默认模式；用户拨动控制面板开关后更新。 |
| 控制面板「无状态模式」 | 前端每次切换对话/初始化时通过 `dsSyncBindMode(full)` 把**当前对话的模式**同步到原生开关；轮询 `localApiState().stateless` 发现用户拨动开关后，应用到当前本机会话并记为以后默认（`dsSyncPanelToggle`）。 |
| 旧版本兼容 | 旧「已绑定」对话迁移为增量模式（保留 `dsBind.sid`）；旧「未绑定」本机会话迁移为增量模式待种子（下一条消息把系统设定＋摘要＋全部历史作为种子带入新官网会话）。 |

### 3. 新的 DeepSeek 官网会话：什么时候新开、什么时候不新开

**核心原则：会话选择由「每次请求」决定，而不是由「切换对话」决定。**

- 切换 AIChat 会话（本机 → 本机、本机 → 其它接口 → 再切回、进入消息列表再返回）**一律不新开** DeepSeek 官网会话。
  - 切到增量会话且已有 sid：前端 `notifyLocalSessionSwitch()` 只调用 `dsSwitchSession(sid)` 把页面**恢复**到该会话（显示其上下文用量）。
  - 切到增量待种子会话 / 全量模式会话 / 其它接口会话：不动官网页面；下一条消息发送时 `ApiService` 自己保证会话正确。
- 全量模式和增量模式共用的新开条件：

| 触发条件 | 全量模式（full） | 增量模式（incremental） |
| --- | --- | --- |
| 每次实际发送消息（普通回合、总结分块、后台请求） | **每次都在一条新的空白官网会话里发**（当前会话不空白就先点「开启新对话」）；不依赖也不污染服务端上下文 | 不适用 |
| 该会话还没有 sid（首次使用增量模式 / 刚切换为增量 / 种子被清空） | 不适用 | **下一条消息做种子**：确保空白官网会话后发送「系统设定＋摘要＋全部历史」，回复正常落定后把 sid 写入 `conv.dsBind.sid` |
| 官网会话失效（官网被删 / 换了账号 / 无权限） | 下次发送本来就用新空白会话，无影响 | `BOUND_SESSION_LOST` 或轮询发现 `boundLost` → 必要时先总结 → 重置为待种子，下一条消息在新官网会话重建上下文 |
| 手动总结（顶栏压缩按钮 / Ctrl+Shift+S） | 总结本身在每个空白会话里分块跑；对话本身仍是全量，下轮照常全量发送 | 总结在临时空白会话里分块跑（不占原会话剩余上下文）→ 完成后自动重置为待种子 → 下轮在新官网会话带「系统设定＋摘要＋最近对话」 |
| 自动总结（增量官网会话用量 ≥ 70%，`autoCompact` 开） | 不适用（全量不按官网 token 计） | 自动总结 → 重置为待种子（无旧消息可压缩时直接重置，仍带完整历史） |
| 清空当前对话 | 清空历史；下轮仍是新空白会话 | 清空历史并重置为待种子（保留增量模式，换新官网会话） |
| 在控制面板切换模式（全量 ⇄ 增量） | 切到全量：之后每次发送都用空白会话 | 切回增量：直接进入待种子状态，下轮在新官网会话做种子 |
| 用户手动点击历史里某条消息的「删除」、编辑重发、重新生成 | 无影响（完整重发最新记录） | **不新开会话**；只记一条修订说明（`dsNotes`）随下轮增量一起发出，由模型以最新记录为准 |
| 增量官网会话用量 ≥ 98%，或官网报上下文超限 / 附件过多 | 不适用（超长由本机提示词上限与中段截断兜底） | **不自动新开**：返回 `context_length_exceeded`，提示先总结（总结后会自动换新会话） |

> 其它接口会话不涉及 DeepSeek 会话；从其它接口切回本机增量会话时，期间新增的消息会在下一轮通过「补回历史」并入（见下节）。

### 4. 提示词里的摘要何时附带

- 全量模式：每轮都带 `【历史摘要】`（`headBlocks`），因为每轮都从零发送完整上下文。
- 增量模式：种子轮（暂无 sid）带完整历史与摘要；**sid 落定后每轮仍带系统设定等头部块，但不再附摘要**（历史已由服务端上下文承载）。判定：`localIncrementalOn(conv) && dsBindSettled()`。

---

## 三、增量模式：绑定、种子、增量、自动总结

1. **种子（pending）**：`dsBind.sid === ''`。`ApiService` 看到 `ds_mode=incremental` 且 `ds_session_id=""` → `PromptBuilder(stateless=true)` 组完整上下文 → 确保空白官网会话 → 发送。响应 `ds_meta.session_id` 写回 `dsBind.sid`，并把到当前为止的全部消息确认进入该会话（见智能回填）。
2. **增量（bound）**：之后每轮 `ds_mode=incremental`、`ds_session_id=<sid>`；`PromptBuilder(stateless=false)` 只输出 system（系统设定＋本机联网＋技能目录＋工具协议等）与最后一条 assistant 之后的用户消息（可能含补回历史/修订说明）。官网会话自身的记忆提供历史。
3. **用量口径**：优先用官网 `accumulated_token_usage` 真值（`bridge.js` 解析并上报，`/api/v0/chat/history_messages` 也可校准）；按 sid 记住累计值（`session_tokens_map`）。上限取控制面板「上下文上限（tokens）」（默认 1,000,000）。展示在输入区上方与设置「对话行为」里。
4. **自动总结**：前端每 2 秒轮询（仅当前对话是增量模式时）`dsPollBind()`：检测 `boundLost`、刷新用量；≥ 70% 时（`DS_BIND_LIMIT_PCT`，与接口的提醒阈值无关）自动执行 `compactConversation()`，把「保留最近 N 轮」之外的消息压成摘要并重置为待种子；若没有可压缩旧消息或总结失败则直接 `dsBindResetToSeed`。
5. **会话失效**：`callChatRetry` 捕获 `bound_session_lost` 且尚未输出任何内容 → `handleBoundLost` → `dsReseedBoundConv`（过长时先总结）→ 重置待种子 → 自动重试本次请求。
6. **总结分块与锁页**：本机总结期间调用 `webLock/webUnlock`，分块请求各自走空白官网会话（增量：临时会话累计字符超 `SUMMARY_SESSION_CHARS` 换新；全量：每块都用新空白会话），不占用原增量会话的上下文。

---

## 四、智能回填（防撤回 / 未进入服务端上下文的历史补回）

> **核心理念：消息「发送成功」不等于「进入服务端上下文」。只有下一轮（或本轮）正常回复且没有被撤回，才能证明此前注入的内容已经被服务端吃下。** 全量模式每轮完整历史，不需要回填；只有增量模式需要。

### 1. 问题

增量模式依赖官网会话的服务端上下文。若某轮回复被 DeepSeek 官网防撤回（`bridge.js` 在 SSE 中看到 `TEMPLATE_RESPONSE` 替换或 `status=CONTENT_FILTER`，先缓存原始内容并置 `recalled=true`），这一轮（用户消息 + AI 回复）实际没有进入服务端上下文；下一轮只发新增量，于是这一轮对模型来说「消失了」。连续撤回就会造成历史大片空白。

### 2. 消息级标记（只用于增量模式）

| 字段 | 含义 |
| --- | --- |
| `msg.dsSid` | 该消息属于哪条官网会话（确认送达后写入当前 `conv.dsBind.sid`）。缺失或与当前 sid 不同 → 待补回（例如来自其它接口的消息）。 |
| `msg.dsPending` | 尚未被服务端确认（发出时先标上；被撤回 / 中止 / 失败时保持；被某轮正常回复确认后清除）。 |
| `msg.dsRecalled` | 该条 AI 回复被官网防撤回拦截（仅作记录）。 |
| `msg.dsError` | 该条是错误提示（不是真实对话内容，不参与补回）。 |
| `conv.dsNotes` | 编辑/重生成/删除消息产生的「修订说明」，随下一轮增量发送，确认后清空。 |

### 3. 状态机（`dsSettleTurn` + `dsPendingMsgs` / `dsBackfillTextFor`）

1. **发出**：本机增量会话里新增的用户消息 / 助手消息先标 `dsPending = true`（`dsTagMsg`）。
2. **正常回复（`ds_meta.recalled=false` 且非错误）**：
   - 若 `conv.dsBind.sid` 为空，先落定 `meta.session_id`；
   - 把到当前助手消息为止的**全部** user/assistant 消息标记 `dsSid = sid` 并清除 `dsPending`（包括本轮随用户消息注入的「补回历史」——本轮正常即证明这些内容已进入服务端上下文）；
   - 清空 `dsNotes`。**恢复正常增量投喂**。
3. **被撤回（`recalled=true`）**：
   - 当前助手消息标 `dsRecalled = true`、`dsPending = true`，并把它前面最近的一条用户消息也标 `dsPending = true`；
   - 提示一次 toast「本轮回复被官网撤回：内容已保留在本机，下一轮会自动把它补回官网上下文」；
   - 不更新 `dsNotes`；老的待补回消息保持待补回。
4. **中止 / 失败 / 错误（无 meta 或 `meta.error`）**：
   - 当前助手消息（若有）标 `dsPending`（错误提示额外标 `dsError`，不参与补回），前面的用户消息标 `dsPending`。
5. **下一轮发送前**：`dsPendingMsgs(conv)` 按时间顺序取出全部待补回消息（`dsPending` 或 `dsSid !== 当前 sid`，跳过图片与错误提示，并排除正在发送的最后一条用户消息），`dsBackfillTextFor()` 拼成：

   ```text
   【补回历史】以下消息是此前的对话轮次，服务端上下文里目前缺少它们（被官网撤回、请求中断或来自其它接口）。
   请把它们当作已经发生过的对话上下文，不要复述、不要确认、直接接着回答本轮：
   [用户]：……
   [AI]：……
   【补回历史结束】
   ```

   由 `callChat()` 并入本轮最后一条用户消息的内容前缀（与 `dsNotesTextFor()` 的修订说明一起；系统头部块不变）。`PromptBuilder(stateless=false)` 只发这条用户消息 → 待补回历史随本轮一起进入官网会话。
6. **连续撤回**：若本轮（带着补回历史的这一轮）**又被撤回**，本轮 user+assistant 也加入待补回；下一轮 `dsPendingMsgs` 仍从**最早一条**待补回消息开始整段补，依次累积，直到出现一次**非撤回**回复 → 才确认所有这些内容已进入服务端上下文并清空，恢复普通增量；之后再撤回同样处理。
7. **种子轮被撤回特例**：种子请求本身就带着更早的全部历史；只有本轮 user+assistant 被撤回。因此结算时把种子轮之前的消息确认为已进入新 sid，只把本轮 user+assistant 记为待补回，避免下一轮重复整段历史。
8. **其它接口穿插**：在别的接口继续对话产生的消息没有当前 `dsSid`，切回本机增量时自动进入待补回列表，和撤回消息一起按时间顺序补回。
9. **waifu 多气泡**：同一轮 `_turnMeta` 只结算一次（`_turnMetaConsumed`），同轮后续气泡沿用结论只打标。

### 4. 与 `deepseek-enhance` 防撤回机制的关系

`deepseek-enhance` 的 `modules/antiRecall.js` 在**页面内**缓存被撤回的原始片段，并在智能模式下把缓存轮次注入下一次请求，请求命中（`load` 200）即标 `backfilled`；历史接口加载后再以服务端文本对账 `serverHas`。

AI Chat 搬用了同样的思路（识别 `TEMPLATE_RESPONSE` / `CONTENT_FILTER` + 本地保留真实内容 + 下次请求注入），但把「已回填」的判定改得更严格：

- `deepseek-enhance`：**发出即算已回填**（`xhr.onload` 后标 `backfilled`）。
- AI Chat：**必须有一轮非撤回的正常回复**才确认补回成功（`dsSettleTurn` 正常分支统一清 `dsPending`）；若补回的那轮自己也被撤回，继续从第一条待补回起累积，不会把未生效的注入误判为成功。
- 另外 AI Chat 把「其它接口穿插的消息」「中止/失败轮」「错误提示」也纳入同一套 pending 判定，且只在本机增量模式启用（全量模式天然不丢历史）。

### 5. 界面提示

- 被撤回时弹出 toast（8 秒节流）说明「已保留在本机，下一轮自动补回」；回复正文仍是拦截下来的真实内容（与之前一致）。
- 输入区上方的上下文用量只统计官网会话的实际累计 token；待补回历史会在下一轮发送时重新计入服务端上下文。

---

## 五、总结 / 压缩（摘要）

- 触发：手动（顶栏压缩按钮 / Ctrl+Shift+S）、对话行为里的自动压缩（按字符阈值，仅非增量模式）、增量模式官网用量 ≥ 70% 自动总结。
- 规则：保留最近 `settings.recentRounds`（默认 10）轮原文，更早的消息整理成一份「历史记忆」摘要（置顶、可折叠，显示已压缩条数），并按摘要块继续维护（`【已有摘要】+【新增对话】→【更新后的摘要】`）。
- 本机接口的总结请求一律 `noBind`：不参与会话绑定、`ds_mode=full`、`ds_fresh_session=true`——每次都在空白官网会话里发，完全不碰原会话；增量模式总结完成后 `dsRebindAfterSummary` → `dsBindResetToSeed`，下一条消息在新官网会话用「系统设定＋摘要＋最近对话」做种子。
- 全量模式总结后无需特殊处理（下轮仍全量发送）。

---

## 六、本机 WebAPI 协议（请求体与响应）

### 请求体（在标准 OpenAI 字段之外）

| 字段 | 值 | 说明 |
| --- | --- | --- |
| `ds_mode` | `"full"` / `"incremental"` | AI Chat 统一模式；缺省时走旧兼容逻辑（见下） |
| `ds_session_id` | `""` / `"<sid>"` | 增量模式：空=种子，非空=已落定 |
| `ds_summary_mode` | `true` | 总结请求：放宽单次提示词上限（22 万字符），强制 full |
| `ds_fresh_session` | `true` | 先确保空白官网会话（总结/后台请求） |
| `ds_no_search_prompt` | `true` | 不再由原生追加旧 `WEB_SEARCH_NOTE`（前端提示词统一说明联网能力） |
| `ds_session_bind`（旧） | `""` / `"pending"` / `"<sid>"` | 兼容旧版前端；新前端不再发送 |

### 响应元信息

- 非流式：响应 JSON 顶层多一个 `ds_meta`。
- 流式：在结束 chunk（`finish_reason`）之后、`data: [DONE]` 之前多一个 SSE data：`{"ds_meta":{...}}`。OpenAI 客户端会忽略不认识的字段。
- `ds_meta = { recalled: bool, session_id: string, mode: "full"|"incremental"|"legacy", error: bool }`

### 旧客户端兼容（无 `ds_mode`）

- 带 `ds_session_bind`（`pending` 或 sid）→ 增量管理路径（旧版绑定语义）。
- 不带 → 沿用控制面板 `stateless` 开关决定 `PromptBuilder` 的完整/增量，并保留旧的上下文阈值自动轮换（`auto_newchat`）。

### 错误 code（HTTP 400）

- `bound_session_lost`（消息以 `BOUND_SESSION_LOST:` 开头）：增量绑定的官网会话已失效；前端会重建后自动重试。
- `context_length_exceeded`：增量会话上下文已满（≥98%）或官网报超限 / 附件过多；提示先总结。

---

## 七、技能（Skill）模块

- **可用范围**：仅「本机 WebAPI 接口 + 普通模式（非 Waifu/非主动消息）+ 本机内置联网开启」时启用（`skillModuleAvailable`）。设置面板「技能」tab 可全局/按对话启停（`conv.skills.enabled[id]`，默认全开）、添加/编辑/导入自定义技能。
- **两类技能**：`net` 联网型（借助 DeepSeek 内置联网完成任务）与 `prompt` 纯描述型；两类并存、**没有优先级**；内置联网是能力，技能是具体服务/流程（技能可以依赖内置联网，也可以完全不涉及），不存在「能直接答就不加载技能」。
- **按需加载协议**：
  1. 每轮提示词带【可用技能（按需加载）】目录（名称、类别、说明）与规则；模型只在确实适合本轮时输出一次 `@@skill@@ {"name":"<id>"} @@end@@`。
  2. 前端解析后在回复里插入一个工具调用窄条（默认收起，点击展开，和思考条同宽对齐；顺序为 思考1 → 工具条 → 思考2 → 正文），然后注入该技能的完整说明作为第二轮请求（`opts.skillLoaded=true`，隐藏目录、禁止再次调用 `@@skill@@`），**单轮最多加载 1 个技能**。
  3. 第二轮由 DeepSeek 内置联网一次走完技能流程，避免多轮循环触发风控限流。
- **预设技能（`BUILTIN_SKILLS`，按顺序）**：
  1. `skill_creator`（技能创建器，纯描述型，置顶）——要求模型创建新技能前**必须先加载本技能**，然后按协议输出 ```skill {...}``` JSON（含 `category`），用户可在设置里一键导入。
  2. `meme`（梗鲸表情包，联网型）——情景需要时用 `site:aigengtu.com` 找图，`![表情](直链)` 自然穿插；不得暴露「台词 / 大肥鱼说 / 表情包」等字段或说明过程。
  3. `anime_pic`（动漫美少女图片，联网型）——只用栗次元 `https://t.alcy.cc/json?<分类>=<数量>` 与 LoliAPI `https://www.loliapi.com/acg/<pc|pe|pp|>/ ?type=json`（以及 `/acg/?type=json`、`/bg/?type=json`）这些 JSON 接口取直链；不再描述直接图片地址入口。
  4. `calc`（精确计算，联网型）——用 `https://api.mathjs.org/v4/?expr=...` 算高精度/大数/函数。
  5. `pdf_read`（PDF / 论文精读，联网型）——按 `===== Page N [text layer] =====` 分页标记、`find`/`loc`/`num_lines` 定位。
  > v1.0.42 已移除实用性不足的 `recon_webapi`（网页 API 侦查）与 `github`（GitHub 项目速查）。
- **自定义技能**：`settings.customSkills = [{ id, name, desc, content, cat, builtin:false }]`；`parseSkillImport` 解析 ```skill 代码块；`id` 以 `custom_` 前缀生成。

## 八、本机内置联网（提示词）

- 前端提示词工程里的 `localSearch`（可在「设置 → 人格 → 提示词工程」查看/修改）统一说明本机 DeepSeek 网页自带联网能力：`search`（`site:` / `inurl:` / `intitle:` / `"精确短语"` / `filetype:` / `after:`）、`open`、`find`（行号+上下文）、`loc`/`num_lines`、`view_source: true`（仅静态 HTML 有效，动态数据拿不到）、PDF 分页标记、直接读 JSON/API 等；并说明这不是穷举、可自行判断使用内部其它能力。
- 控制面板「搜索策略」默认 `on`（交给 DeepSeek 网页自带联网，服务端完成）；前端发送 `ds_no_search_prompt: true` 避免原生再追加旧版联网说明造成两套打架。
- 不可靠的语法（括号 OR、`before:`、`-排除词` 等）不写进提示词。

## 九、生图 / 识图 / 联网搜索

- **生图**：聊天模型输出 `<genimg prompt="..." />`，前端抽取英文 prompt 调 OpenAI 兼容 `/images/generations`（默认 Gitee AI `z-image-turbo`），图片存 IndexedDB 并可点开大图/下载（APK 端 `AIChatNative.saveImage` 支持 http(s) 与 `data:image/`；Android 10+ 写 MediaStore Downloads，旧版写外部目录并扫描）。生成任务有 `pendingGenImage` 持久化与幂等 job：切后台/切会话不丢占位，回前台自动续生并把结果写回原对话。生图开关 `imageGenOn()` = 设置开启且配置了生图 Key；开关状态不会被关闭设置面板时误覆盖。
- **识图**：输入框添加图片（压缩长边 1280 / JPEG 0.82），支持直传多模态模型（`providerCanSeeImages`）或先走识图接口（默认 OpenRouter `nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free`，max_tokens ≥1200）；结果存入用户消息 `ctx`。
- **联网搜索（其它接口 / 普通模式）**：Tavily（公共 Key 池 + 可填自有 Key，`@@search@@` 标记或原生 `web_search` 工具）；本机 WebAPI 模式由 DeepSeek 网页自带联网完成，不再走 Tavily。

## 十、预设会话与默认头像（APK）

- 会话列表首次自动创建预设会话 **DeepSeek娘**（`PRESET_DEEPSEEK_GIRL`，id `preset_deepseek_girl`，只创建一次 `_presetDeepseekGirlV1`）：
  - 模式普通模式、接口本机 WebAPI、**增量模式**（`dsMode:'incremental'`，`dsBind:{sid:'',since,boundAt:0}`）、技能全开；
  - 自带会话专属提示词、专属自画像（selfPortrait）、专属 AI 头像 `https://p1.ssl.qhimgs1.com/t027f1db079b6f2f4f1.jpg`；
  - 若本机 WebAPI 未就绪/未登录，切到该会话或启动后会 toast 提醒去控制面板登录（`maybeWarnPresetLogin`，15 秒节流）。
- 全局默认头像：用户头像默认 `https://p1.ssl.qhimgs1.com/t02c0932653623cc2bd.jpg`；AI 头像保持留空。
- 预设会话与普通会话使用完全相同的发送/切会话/绑定/回填逻辑，没有任何「一非绑定就每发一条新开会话」的特殊路径。

## 十一、设置面板（网页端 / APK 内置前端）

顶部 6 个分区 tab（`SETTINGS_TABS`）：

| Tab | 包含区块 |
| --- | --- |
| 服务 | 聊天服务（多套接口、当前对话接口）、生图服务、识图服务、联网搜索 |
| 人格 | 系统提示词、提示词工程（各内置提示词可改） |
| 技能 | 技能（Skill）：目录、按对话启停、自定义技能编辑/导入 |
| 对话 | 对话行为（默认模式、保留轮数、自动压缩、主动消息、回车发送、图标等）与上下文限额/进度 |
| 外观 | 外观（主题/气泡样式/思考显示/时间戳…）、头像、背景 |
| 数据 | 图片管理、导入导出/清空 |

本机会话相关的上下文进度/提示已按模式区分：增量模式显示官网 tokens 口径（锁定 70% 提醒），全量模式显示字符/字节口径并标注「全量模式」。

原生控制面板（APK 底部中间页）：服务启停、端口、API Key、超时、思考策略、搜索策略、**无状态模式（全量模式）开关**、自动新开对话（仅旧兼容路径）、上下文上限（tokens）、单次输入上限（字符）、模型列表、状态/上下文/日志、备份与恢复。外部 OpenAI 客户端也可直接调用 `http://127.0.0.1:8787/v1`（API Key 默认 `sk-deepseek`）。

## 十二、数据模型（对话与消息的持久化字段）

```text
Conversation {
  id, title, titleLocked, mode: 'normal'|'waifu',
  providerId, systemPrompt?, aiAvatar?, selfPortrait?, skills?: { enabled: { [id]: bool } },
  messages[], summary, compressedCount, dsNotes?, pendingGenImage?,
  // 本机会话专用
  dsMode: 'full'|'incremental',
  dsBind?: { sid, since, boundAt, prevSid? },   // 仅 incremental
  unread?, createdAt, updatedAt, preset?
}

Message {
  role, content, timestamp, id, reasoning?, reasoningMs?, tools?, sequence?,
  images?/ctx?/visionFailed?（用户图）, type:'image'/imageId/prompt（生图结果）,
  // 仅本机增量模式
  dsSid?, dsPending?, dsRecalled?, dsError?
}
```

- 导出/导入：JSON 包含 `settings`、`userProfile`、`aiProfile`、`conversations`、`images`（APK 还带 `apk` 原生控制面板设置）。网页端导入时会去掉 `dsMode/dsBind/dsNotes/dsSid/dsPending/dsRecalled` 等仅 APK 本机接口有意义的字段；APK 端保留。
- 旧版本迁移入口：`loadAll()` 读取会话时统一补 `dsMode`（本机：旧绑定→增量保留 sid；旧未绑定→增量待种子）、`dsBind`；`init()` 里的 `_defaultsV3/V5/V6/V7/V8` 与 `_presetDeepseekGirlV1`、`_apkDefaults`。

## 十三、目录结构与文件职责

```text
ai-chat/
├── index.html                    前端页面（设置面板分区、提示词、技能 UI 等）
├── css/style.css                 前端样式（思考条/技能条统一窄条、设置面板等）
├── js/app.js                     全部前端逻辑（单个 IIFE）
├── vendor/                       showdown / highlight.js / katex / mermaid 等本地库
├── test-logic.mjs                纯逻辑单测（node test-logic.mjs，当前 157 项）
├── test-e2e.mjs / test-api.mjs   端到端 / 接口格式测试
├── .github/workflows/android.yml APK 构建（push main 构建；tag apk-v* 发布 Release，资产 AIChat-<versionName>.apk）
├── .github/workflows/ui-test.yml Playwright UI 测试（CI）
├── .github/ui-test.mjs           UI 测试脚本
├── README.md
└── android/
    ├── app/build.gradle          applicationId com.hiweny.aichat，minSdk 24 / targetSdk 34，versionCode/versionName
    └── app/src/main/
        ├── AndroidManifest.xml
        ├── assets/
        │   ├── bridge.js         DeepSeek 网页注入脚本（SSE 解析、防撤回、发送/新建对话/附件）
        │   └── web/              CI 每次从根目录复制的前端（index.html/css/js/vendor）
        └── java/com/hiweny/dswebapi/  见「Android 壳」表格
```

## 十四、测试与构建

- 前端：`node --check js/app.js`、`node test-logic.mjs`（覆盖提示词、协议、技能、模式、送达确认与智能回填状态机等）。
- Android：`javac -encoding UTF-8 -cp <android.jar> android/app/src/main/java/com/hiweny/dswebapi/*.java` 可快速做编译自检。
- 发布：改 `android/app/build.gradle` 的 `versionCode`/`versionName` → 提交 → 打 tag `apk-v1.0.x` 推送 → GitHub Actions 构建并用 Secrets 里的 keystore 签名（`AICHAT_KEYSTORE_BASE64 / AICHAT_KEYSTORE_PASSWORD / AICHAT_KEY_ALIAS / AICHAT_KEY_PASSWORD`），发布 `AIChat-1.0.x.apk`。

## 十五、已知限制与排错

- **网页端没有本机 WebAPI**：技能模块、全量/增量模式、智能回填只存在于 APK 端本机接口；网页端所有会话都是「其它接口会话」。
- **全量模式每轮都会新建一条官网会话**：这是为了绝对不依赖/不污染服务端上下文；在官网侧会留下很多一次性会话。增量模式则是省会话、长对话推荐方式（默认）。
- **防撤回依赖 `bridge.js` 的识别**：如果官网后续改了撤回事件的协议结构（不再是 `TEMPLATE_RESPONSE` / `CONTENT_FILTER`），拦截与回填可能失效，需要更新 `bridge.js` 并检查 `recalled` 是否上报。
- **增量模式 98% / 官网报超限不会自动新开**：会返回错误提示，需先点总结（70% 时已会自动总结）。
- **官网风控**：高频自动化可能触发人机验证、限流或强制登出；请在控制面板/网页对话页手动完成验证，不要在同一账号上并发轰炸。
- **上下文上限参数**：`maxPromptChars`（单次输入字符，默认 22 万在增量/全量/总结路径放宽）与 `context_tokens`（官网累计 token 上限）是两个不同阀门；长上下文由 `PromptBuilder` 中段截断（保留系统指令/摘要/最近对话）。

## License

MIT
