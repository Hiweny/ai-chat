/* ============================================================
 * DeepSeek Web API · 注入桥接脚本
 * 运行于 chat.deepseek.com 页面上下文（WebView 注入）
 *
 * 设计原则：不直接调用底层 API、不自行创建会话，一切通过网页层完成：
 *   找输入框 ->（附件先注入 <input type=file>）-> 填入 prompt -> 点击发送按钮。
 *   消息回复通过钩住页面自身的 XHR SSE 流解析（含思考/正文分离与防撤回）。
 *
 * 对外（原生侧）入口 window.DSKB：
 *   send({reqId,prompt})          填入并发送
 *   attachFile({reqId,name,mime,b64})  注入附件（交给官网上传/解析）
 *   newChat({reqId})              新建对话
 *   configure(opts)               设置 thinking/search 策略
 *   setTheme(dark)                切换官网主题
 *   probe()/ping()/inputText()    状态探测
 *
 * 回传 window.DSB.onEvent(json)：{type:'boot'|'probe'|'delta'|'reply'|'attach'|'newChat'|'pageReply'|...}
 * ============================================================ */
(function () {
  if (window.__DSWB_LOADED) {
    try { window.DSB.onEvent(JSON.stringify({ type: 'boot', already: true, url: location.href })); } catch (e) {}
    return;
  }
  window.__DSWB_LOADED = true;

  var CONTENT_FILTER = 'CONTENT_FILTER';
  var RECALL_TIP = '⚠️ 此回复已被撤回，以下为本地缓存内容';
  var RECALL_NOT_FOUND = '⛔ 此回复已被撤回，本地缓存中未找到';

  // 原生侧可配置：thinking/search 策略（auto|on|off）
  var opts = { thinking: 'auto', search: 'auto' };

  // DOM 兜底下的等待关联：sessionId -> reqId（__next 为通配）
  var domWait = {};

  // 当前官网会话 id（来自 URL /a/chat/s/<id>）
  function currentSessionId() {
    try {
      var m = location.pathname.match(/\/a\/chat\/s\/([^\/?#]+)/);
      return m ? m[1] : '';
    } catch (e) { return ''; }
  }

  /* ================= 工具函数 ================= */
  function log(m) { try { console.log('[DSWB] ' + m); } catch (e) {} }
  function emit(obj) {
    obj.t = Date.now();
    try { window.DSB.onEvent(JSON.stringify(obj)); } catch (e) { log('emit fail: ' + e.message); }
  }

  /* ================= 防撤回：本地原始片段缓存 ================= */
  function rawKey(sid, mid) { return 'dswb_recall_' + (sid || '') + '_' + (mid || ''); }
  function saveRaw(sid, mid, frags) {
    try { if (mid && frags) localStorage.setItem(rawKey(sid, mid), JSON.stringify(frags)); } catch (e) {}
  }
  function loadRaw(sid, mid) {
    try {
      var s = localStorage.getItem(rawKey(sid, mid));
      if (s) return JSON.parse(s);
    } catch (e) {}
    return null;
  }

  /* ================= 附件上传网络监测 ================= */
  var uploads = { active: 0, lastOkAt: 0, lastFail: '', parsedAt: 0, failAt: 0 };
  function isFileUploadUrl(u) { return u && u.indexOf('/api/v0/file/upload_file') !== -1; }
  function isFileFetchUrl(u) { return u && u.indexOf('/api/v0/file/fetch_files') !== -1; }
  function isAnyFileUrl(u) { return u && u.indexOf('/api/v0/file/') !== -1; }

  function noteFileXhr(xhr, url) {
    var up = isFileUploadUrl(url), ff = isFileFetchUrl(url);
    if (!up && !ff) return;
    if (up) uploads.active++;
    xhr.addEventListener('load', function () {
      try {
        if (up) {
          uploads.active = Math.max(0, uploads.active - 1);
          if (xhr.status >= 200 && xhr.status < 300) uploads.lastOkAt = Date.now();
          else { uploads.failAt = Date.now(); uploads.lastFail = 'HTTP ' + xhr.status; }
        }
        if (ff && xhr.status >= 200 && xhr.status < 300) {
          var t = xhr.responseText || '';
          if (t.indexOf('SUCCESS') !== -1) uploads.parsedAt = Date.now();
        }
      } catch (e) {}
    });
    xhr.addEventListener('error', function () {
      if (up) { uploads.active = Math.max(0, uploads.active - 1); uploads.failAt = Date.now(); uploads.lastFail = 'network'; }
    });
  }

  if (window.fetch) {
    var _origFetch = window.fetch.bind(window);
    window.fetch = function (input, init) {
      var url = typeof input === 'string' ? input : ((input && input.url) || '');
      var up = isFileUploadUrl(url), ff = isFileFetchUrl(url), hist = isHistoryUrl(url);
      if (up) uploads.active++;
      var p = _origFetch(input, init);
      if (up || ff || hist) {
        p.then(function (resp) {
          if (hist && resp && resp.ok) {
            try { resp.clone().text().then(function (t) { tryHistoryUsage(t, url); }).catch(function () {}); } catch (e) {}
          }
          if (up) {
            uploads.active = Math.max(0, uploads.active - 1);
            if (resp.ok) uploads.lastOkAt = Date.now();
            else { uploads.failAt = Date.now(); uploads.lastFail = 'HTTP ' + resp.status; }
          }
          if (ff && resp.ok) {
            try {
              resp.clone().json().then(function (j) {
                if (JSON.stringify(j).indexOf('SUCCESS') !== -1) uploads.parsedAt = Date.now();
              }).catch(function () {});
            } catch (e) {}
          }
          return resp;
        }).catch(function (e) {
          if (up) { uploads.active = Math.max(0, uploads.active - 1); uploads.failAt = Date.now(); uploads.lastFail = '' + e; }
        });
      }
      return p;
    };
  }

  /* ================= SSE op 树状态机（思考/正文分离 + 防撤回） ================= */
  function _parseKey(key, container) {
    if (Array.isArray(container) && /^[-+]?\d+$/.test(key)) {
      var i = parseInt(key, 10);
      return i < 0 ? container.length + i : i;
    }
    return key;
  }
  function _setValueByPath(obj, path, value, isAppend) {
    var keys = path.split('/'), current = obj;
    for (var i = 0; i < keys.length - 1; i++) {
      var key = _parseKey(keys[i], current);
      if (!(key in current)) current[key] = typeof _parseKey(keys[i + 1], current) === 'number' ? [] : {};
      current = current[key];
    }
    var lastKey = _parseKey(keys[keys.length - 1], current);
    if (isAppend) {
      if (Array.isArray(current[lastKey])) current[lastKey] = current[lastKey].concat(value);
      else current[lastKey] = (current[lastKey] || '') + value;
    } else {
      current[lastKey] = value;
    }
    return obj;
  }

  function DSState() {
    this.fields = {};
    this.sessId = '';
    this.recalled = false;
    this.recalledContent = '';
    this.recalledRaw = null;
    this._updatePath = '';
    this._updateMode = 'SET';
    this.accTokens = 0;
  }
  DSState.prototype.preCheck = function (data) {
    // 在 setField 之前执行：此刻 fragments 仍是真实内容（防撤回关键时机）
    var path = data.p !== undefined ? data.p : this._updatePath;
    var mode = data.o !== undefined ? data.o : this._updateMode;
    if (mode === 'BATCH' && path === 'response' && Array.isArray(data.v)) {
      for (var i = 0; i < data.v.length; i++) {
        var v = data.v[i];
        if (v && v.p === 'fragments' && v.v && v.v.length > 0 && v.v[0] && v.v[0].type === 'TEMPLATE_RESPONSE') {
          var frags = this.rawFragments();
          this.recalledRaw = frags;
          this.recalledContent = extractByType(frags, 'RESPONSE');
          this.recalledThinking = extractByType(frags, 'THINK');
          this.recalled = true;
          try { saveRaw(this.sessId, this.messageId(), frags); } catch (e) {}
        }
        if (v && v.p === 'status' && v.v === CONTENT_FILTER) {
          this.recalled = true;
        }
      }
    }
  };
  DSState.prototype.update = function (data) {
    this.preCheck(data);
    try {
      var _u = findKeyNum(data, 'accumulated_token_usage', 4);
      if (_u > this.accTokens) this.accTokens = _u;
    } catch (e) {}
    if (data.p !== undefined) this._updatePath = data.p;
    if (data.o !== undefined) this._updateMode = data.o;
    var value = data.v;
    if (typeof value === 'object' && value !== null && this._updatePath === '') {
      for (var key in value) { if (value.hasOwnProperty(key)) this.fields[key] = value[key]; }
      return;
    }
    this.setField(this._updatePath, value, this._updateMode);
  };
  DSState.prototype.setField = function (path, value, mode) {
    if (mode === 'BATCH') {
      for (var i = 0; i < value.length; i++) {
        var v = value[i];
        this.setField(path + '/' + v.p, v.v, v.o || 'SET');
      }
    } else if (mode === 'SET') {
      _setValueByPath(this.fields, path, value, false);
    } else if (mode === 'APPEND') {
      _setValueByPath(this.fields, path, value, true);
    }
  };
  DSState.prototype.rawFragments = function () {
    try { return (this.fields.response && this.fields.response.fragments) || []; } catch (e) { return []; }
  };
  DSState.prototype.messageId = function () {
    try { return (this.fields.response && this.fields.response.message_id) || ''; } catch (e) { return ''; }
  };
  function extractByType(frags, type) {
    var list = frags || [];
    var out = '';
    for (var i = 0; i < list.length; i++) {
      var f = list[i];
      if (!f || !f.content) continue;
      // DeepSeek 官方片段类型：THINK（思考）/ RESPONSE（正文）
      if (type === 'THINK' && (f.type === 'THINK' || f.type === 'THINKING')) out += f.content;
      else if (type === 'RESPONSE' && f.type === 'RESPONSE') out += f.content;
    }
    return out;
  }
  DSState.prototype.thinking = function () {
    if (this.recalled && this.recalledThinking) return this.recalledThinking;
    return extractByType(this.rawFragments(), 'THINK');
  };
  DSState.prototype.content = function () {
    if (this.recalled && this.recalledContent) return this.recalledContent;
    return extractByType(this.rawFragments(), 'RESPONSE');
  };

  function feedSSE(state, rawText, lastLen) {
    if (!rawText || rawText.length <= lastLen) return lastLen;
    var newPart = rawText.substring(lastLen);
    // 流式读取时最后一行往往只读到一半，必须只消费到最后一个完整换行，
    // 否则半行 JSON 解析失败后被永久跳过 → 回复内容成段丢失（截断）
    var cut = newPart.lastIndexOf('\n');
    if (cut < 0) return lastLen;
    var usable = newPart.substring(0, cut + 1);
    var lines = usable.split('\n');
    for (var i = 0; i < lines.length; i++) {
      var line = lines[i];
      if (!line || line.indexOf('data:') !== 0) continue;
      var payload = line.replace(/^data:\s*/, '');
      if (!payload || payload === '[DONE]') continue;
      try {
        var data = JSON.parse(payload);
        if (data && data.v !== undefined) state.update(data);
      } catch (e) {
        // 单个畸形行跳过，不影响后续片段
      }
    }
    return lastLen + cut + 1;
  }

  /* ================= XHR 钩子：回复流 + 附件 + 请求改写 ================= */
  function isCompletionUrl(url) {
    return url.indexOf('/api/v0/chat/completion') !== -1 ||
           url.indexOf('/api/v0/chat/edit_message') !== -1 ||
           url.indexOf('/api/v0/chat/regenerate') !== -1 ||
           url.indexOf('/api/v0/chat/continue') !== -1 ||
           url.indexOf('/api/v0/chat/resume_stream') !== -1;
  }
  function isHistoryUrl(url) {
    return url.indexOf('/api/v0/chat_session/fetch_page') !== -1 ||
           url.indexOf('/api/v0/chat/history_messages') !== -1;
  }

  /* ---- 页面鉴权 token（仅在页面上下文内取用，不外传、不落盘） ---- */
  function authToken() {
    try {
      var names = [];
      for (var i = 0; i < localStorage.length; i++) {
        var k = localStorage.key(i) || '';
        if (/token/i.test(k)) names.push(k);
      }
      names.sort(function (a, b) { return (a.toLowerCase() === 'usertoken' ? -1 : 0) - (b.toLowerCase() === 'usertoken' ? -1 : 0); });
      for (var n = 0; n < names.length; n++) {
        var raw = localStorage.getItem(names[n]);
        if (!raw) continue;
        var t = raw;
        for (var d = 0; d < 5 && typeof t === 'string'; d++) {
          var ss = t.trim();
          if (!ss) break;
          if (ss.charAt(0) === '{' || ss.charAt(0) === '"') {
            try {
              var o = JSON.parse(ss);
              t = (o && typeof o === 'object') ? (o.value !== undefined ? o.value : (o.token !== undefined ? o.token : (o.access_token || ''))) : o;
            } catch (e) { break; }
          } else { t = ss; break; }
        }
        if (typeof t === 'string' && t.length > 16 && !/[{}\"\s]/.test(t)) return t;
      }
    } catch (e) {}
    return '';
  }

  /* ---- 会话探测：用页面自己的登录态查官方历史接口，拿到真实累计用量 + 判断会话是否还在 ---- */
  var _probeCache = {};
  function probeSession(sid) {
    try {
      if (!sid) return;
      var rec = _probeCache[sid] || (_probeCache[sid] = {});
      rec.at = Date.now(); rec.state = 'pending'; rec.tokens = 0; rec.code = null; rec.msg = '';
      var tk = authToken();
      var headers = {};
      if (tk) headers['Authorization'] = 'Bearer ' + tk;
      window.fetch('/api/v0/chat/history_messages?chat_session_id=' + encodeURIComponent(sid), {
        method: 'GET', credentials: 'include', headers: headers
      }).then(function (r) {
        return r.text().then(function (text) {
          var code = null, msg = '', tok = 0, hasMsgs = false, hasSession = false;
          try {
            var j = JSON.parse(text);
            if (j && typeof j.code !== 'undefined') code = j.code;
            msg = (j && j.msg) || '';
            // 有些返回把业务码放在 data.biz_code 里
            var bcode = j && j.data && j.data.biz_code;
            if (bcode !== undefined && bcode !== null && (code === null || code === 0)) code = bcode;
            if (!msg && j && j.data && j.data.msg) msg = j.data.msg;
            tok = findKeyNum(j, 'accumulated_token_usage', 6);
            var bd = j && j.data && j.data.biz_data;
            if (bd) {
              hasSession = !!bd.chat_session;
              hasMsgs = !!(Array.isArray(bd.chat_messages) && bd.chat_messages.length > 0);
            }
          } catch (e) {}
          rec.code = code; rec.msg = String(msg).slice(0, 80); rec.tokens = tok;
          // 判定「会话在当前登录账号下是否仍存在」：
          //  · 成功且确实返回了消息 → ok
          //  · 成功但 chat_messages 为空 / 无会话对象 → 说明这条会话在当前账号下不存在（例如手动换了账号）→ lost
          //  · 401/403/40003 → 未登录/登录失效 → unauth
          if (r.ok && code === 0 && hasMsgs) rec.state = 'ok';
          else if (r.status === 401 || r.status === 403 || code === 40003) rec.state = 'unauth';
          else if (r.status === 404) rec.state = 'lost';
          else if (r.ok && code === 0 && !hasMsgs) rec.state = 'lost';
          else if (r.ok && code !== null && code !== 0) rec.state = 'lost';
          else rec.state = 'error';
          if (rec.state === 'ok' && tok > 0) {
            try { emit({ type: 'usage', sessionId: sid, tokens: tok }); } catch (e) {}
          }
        });
      }).catch(function (e) { rec.state = 'error'; rec.msg = '' + e; });
    } catch (e) {}
  }

  /* ---- 官方用量（accumulated_token_usage）提取：历史接口 / SSE 流都可能带 ---- */
  function findKeyNum(obj, key, depth) {
    var best = 0;
    try {
      (function walk(o, d) {
        if (!o || typeof o !== 'object' || d > (depth || 6)) return;
        if (Array.isArray(o)) { for (var i = 0; i < o.length; i++) walk(o[i], d + 1); return; }
        for (var k in o) {
          if (!o.hasOwnProperty(k)) continue;
          var v = o[k];
          if (k === key) { var n = +v || 0; if (n > best) best = n; }
          else if (v && typeof v === 'object') walk(v, d + 1);
        }
      })(obj, 0);
    } catch (e) {}
    return best;
  }
  function sidFromUrl(u) {
    try { var m = String(u || '').match(/chat_session_id=([^&#]+)/); return m ? decodeURIComponent(m[1]) : ''; } catch (e) { return ''; }
  }
  /** 解析历史接口返回：取最大 accumulated_token_usage 上报给原生侧（不改动响应） */
  function tryHistoryUsage(text, urlHint) {
    try {
      if (!text || text.indexOf('accumulated_token_usage') < 0) return;
      var json = JSON.parse(text);
      var data = json && json.data && json.data.biz_data;
      var sid = (data && data.chat_session && data.chat_session.id) || sidFromUrl(urlHint) || currentSessionId();
      var maxTok = findKeyNum(json, 'accumulated_token_usage', 5);
      if (maxTok > 0) emit({ type: 'usage', sessionId: sid || '', tokens: maxTok });
    } catch (e) {}
  }

  var _origOpen = XMLHttpRequest.prototype.open;
  var _origSend = XMLHttpRequest.prototype.send;
  var _respTextDesc = Object.getOwnPropertyDescriptor(XMLHttpRequest.prototype, 'responseText');
  var _origRespTextGetter = _respTextDesc ? _respTextDesc.get : null;

  XMLHttpRequest.prototype.open = function (method, url) {
    this._dswb_url = (url || '') + '';
    return _origOpen.apply(this, arguments);
  };

  XMLHttpRequest.prototype.send = function (body) {
    var xhr = this;
    var url = xhr._dswb_url || '';
    if (isAnyFileUrl(url)) { try { noteFileXhr(xhr, url); } catch (e) {} }

    var effBody = body;
    if (isCompletionUrl(url) && typeof body === 'string') {
      try {
        var j = JSON.parse(body);
        // 思考：默认开（'auto' 也当开），只有显式 'off' 才关。
        j.thinking_enabled = (opts.thinking !== 'off');
        // 联网搜索：默认关 —— 网页自带的联网搜索会让模型把自己的搜索结果
        // 与外部工具结果混淆；只有显式 'on' 才开。
        j.search_enabled = (opts.search === 'on');
        effBody = JSON.stringify(j);
        log('inject body: thinking_enabled=' + j.thinking_enabled + ' search_enabled=' + j.search_enabled);
      } catch (e) {}
      try { hookPageCompletion(xhr, effBody); } catch (e) { log('hook fail: ' + e.message); }
    } else if (isHistoryUrl(url)) {
      try { hookHistory(xhr); } catch (e) {}
    }
    return _origSend.call(this, effBody);
  };

  function hookPageCompletion(xhr, body) {
    var sessId = '';
    try { if (body) sessId = JSON.parse(body).chat_session_id || ''; } catch (e) {}
    var state = new DSState();
    state.sessId = sessId;
    var lastLen = 0;
    var recallPatched = false, patchedText = null;
    var lastT = '', lastC = '';
    var finished = false;

    function currentReqId() { return (sessId && domWait[sessId]) || domWait.__next || null; }
    function releaseReqId(rid) {
      if (!rid) return;
      if (sessId && domWait[sessId] === rid) delete domWait[sessId];
      else if (domWait.__next === rid) delete domWait.__next;
    }
    function flushDelta() {
      if (finished) return;
      var rid = currentReqId();
      if (!rid) return;
      var th = state.thinking(), ct = state.content();
      if (th === lastT && ct === lastC) return;
      lastT = th; lastC = ct;
      emit({ type: 'delta', reqId: rid, thinking: th, content: ct, recalled: state.recalled });
    }

    if (_origRespTextGetter) {
      try {
        Object.defineProperty(xhr, 'responseText', {
          get: function () {
            var raw;
            try { raw = _origRespTextGetter.call(xhr); } catch (e) { return null; }
            if (!raw) return raw;
            lastLen = feedSSE(state, raw, lastLen);
            // 页面内可视防撤回：用缓存内容替换被撤回的 SSE 片段
            if (state.recalled && !recallPatched) {
              recallPatched = true;
              try {
                var m = raw.match(/data:\s*(\{[^\n]*"fragments"[^\n]*TEMPLATE_RESPONSE[^\n]*\})/);
                if (m) {
                  patchedText = raw.replace(m[1], JSON.stringify({
                    v: [{ v: [{ id: 1, type: 'TIP', style: 'WARNING', content: RECALL_TIP }], p: 'fragments', o: 'APPEND' }],
                    p: 'response', o: 'BATCH'
                  }));
                }
              } catch (e) {}
              if (!patchedText) patchedText = raw;
            }
            flushDelta();
            return (state.recalled && patchedText) ? patchedText : raw;
          },
          configurable: true,
          enumerable: true
        });
      } catch (e) {}
    }

    xhr.addEventListener('progress', function () { try { void xhr.responseText; } catch (e) {} });
    var poll = setInterval(function () {
      try { if (xhr.readyState >= 3) void xhr.responseText; } catch (e) {}
    }, 300);

    function finish(errMsg) {
      if (finished) return;
      finished = true;
      clearInterval(poll);
      var raw = '';
      try { raw = _origRespTextGetter.call(xhr) || ''; } catch (e) { raw = ''; }
      try { lastLen = feedSSE(state, raw, lastLen); } catch (e) {}
      // 收尾补解析：SSE 最后一行往往没有换行符，feedSSE 会跳过，导致结尾一段内容丢失
      if (raw.length > lastLen) {
        var lines2 = raw.substring(lastLen).split('\n');
        for (var q = 0; q < lines2.length; q++) {
          var ln2 = lines2[q];
          if (!ln2 || ln2.indexOf('data:') !== 0) continue;
          var payload2 = ln2.replace(/^data:\s*/, '');
          if (!payload2 || payload2 === '[DONE]') continue;
          try { var d2 = JSON.parse(payload2); if (d2 && d2.v !== undefined) state.update(d2); } catch (e3) {}
        }
      }
      var content = state.content(), thinking = state.thinking();
      var rid = currentReqId();
      var liveSid = sessId || currentSessionId();
      if (rid) {
        releaseReqId(rid);
        emit({
          type: 'reply', reqId: rid, ok: !!(content || thinking), via: 'dom',
          content: content, thinking: thinking, recalled: state.recalled,
          messageId: state.messageId(), sessionId: liveSid, accTokens: state.accTokens || 0,
          error: errMsg || ((content || thinking) ? '' : 'EMPTY')
        });
      } else {
        emit({ type: 'pageReply', sessionId: liveSid, content: content, thinking: thinking, recalled: state.recalled });
      }
    }

    // load 后等一小拍再收尾：给最后一条 SSE（WebView 偶发把结尾分片延后一拍）落到 responseText，
    // 避免收尾时少最后一两句、之后才补回来
    xhr.addEventListener('load', function () { setTimeout(function () { finish(''); }, 180); });
    xhr.addEventListener('error', function () { finish('NETWORK'); });
    xhr.addEventListener('abort', function () { finish('ABORT'); });
    xhr.addEventListener('timeout', function () { finish('TIMEOUT'); });
  }

  // 历史回放防撤回：status=CONTENT_FILTER 的消息用本地缓存替换
  function hookHistory(xhr) {
    if (!_origRespTextGetter) return;
    try {
      Object.defineProperty(xhr, 'responseText', {
        get: function () {
          var raw = _origRespTextGetter.call(xhr);
          if (!raw) return raw;
          try {
            var json = JSON.parse(raw);
            var data = json && json.data && json.data.biz_data;
            if (!data || !data.chat_messages) return raw;
            var sid = (data.chat_session && data.chat_session.id) || '';
            // 顺手把官方累计上下文用量（accumulated_token_usage 的最大值）报给原生侧
            try {
              var maxTok = findKeyNum(json, 'accumulated_token_usage', 5);
              if (maxTok > 0) emit({ type: 'usage', sessionId: sid || currentSessionId(), tokens: maxTok });
            } catch (e2) {}
            var modified = false;
            for (var i = 0; i < data.chat_messages.length; i++) {
              var msg = data.chat_messages[i];
              if (msg.status === CONTENT_FILTER) {
                var cached = loadRaw(sid, msg.message_id);
                msg.fragments = cached || [{ content: RECALL_NOT_FOUND, id: 2, type: 'TEMPLATE_RESPONSE' }];
                msg.status = 'FINISHED';
                modified = true;
              }
            }
            if (modified) return JSON.stringify(json);
          } catch (e) {}
          return raw;
        },
        configurable: true,
        enumerable: true
      });
    } catch (e) {}
  }

  /* ================= DOM：输入框 / 发送按钮 ================= */
  function findInput() {
    return document.querySelector('textarea#chat-input') ||
           document.querySelector('textarea[placeholder]') ||
           document.querySelector('textarea') ||
           document.querySelector('[contenteditable="true"]') ||
           document.querySelector('[role="textbox"]');
  }
  function nativeFill(el, text) {
    if (el.tagName === 'TEXTAREA' || el.tagName === 'INPUT') {
      var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      Object.getOwnPropertyDescriptor(proto, 'value').set.call(el, text);
      el.dispatchEvent(new Event('input', { bubbles: true }));
    } else {
      el.textContent = text;
      el.dispatchEvent(new InputEvent('input', { bubbles: true, data: text, inputType: 'insertText' }));
    }
  }
  function inputScopeButtons(inputEl) {
    var scope = inputEl;
    for (var i = 0; i < 10 && scope; i++) {
      scope = scope.parentElement;
      if (!scope || scope === document.body) break;
      var bs = scope.querySelectorAll('button, .ds-button, [role="button"]');
      if (bs.length >= 2) return Array.prototype.slice.call(bs);
    }
    return inputEl ? Array.prototype.slice.call(document.querySelectorAll('button, [role="button"]')) : [];
  }
  function isBtnDisabled(b) {
    var cls = (b.className || '') + '';
    return b.disabled === true || b.getAttribute('aria-disabled') === 'true' || cls.indexOf('disabled') !== -1;
  }
  function findSendButton(inputEl) {
    var btns = inputScopeButtons(inputEl);
    for (var i = 0; i < btns.length; i++) {
      var cls = (btns[i].className || '') + '';
      if (cls.indexOf('ds-button--primary') !== -1 && (cls.indexOf('filled') !== -1 || cls.indexOf('circle') !== -1)) return btns[i];
    }
    for (var j = 0; j < btns.length; j++) {
      var al = (btns[j].getAttribute('aria-label') || '').toLowerCase();
      if (al.indexOf('send') !== -1 || al.indexOf('发送') !== -1) return btns[j];
    }
    for (var k = 0; k < btns.length; k++) {
      var txt = (btns[k].textContent || '').trim();
      if (txt === '发送' || txt === 'Send') return btns[k];
    }
    return btns.length ? btns[btns.length - 1] : null;
  }

  /* ================= 附件：文件输入框注入 ================= */
  function b64ToBytes(b64) {
    var bin = atob(b64);
    var len = bin.length, u8 = new Uint8Array(len);
    for (var i = 0; i < len; i++) u8[i] = bin.charCodeAt(i);
    return u8;
  }
  function listFileInputs() { return Array.prototype.slice.call(document.querySelectorAll('input[type="file"]')); }
  function pickFileInput(mime) {
    var list = listFileInputs().filter(function (i) { return !i.disabled; });
    if (!list.length) return null;
    var isImg = (mime || '').indexOf('image/') === 0;
    for (var i = 0; i < list.length; i++) {
      var acc = (list[i].getAttribute('accept') || '').toLowerCase();
      if (!acc) continue;
      if (isImg && (acc.indexOf('image') !== -1 || acc.indexOf('.png') !== -1 || acc.indexOf('.jpg') !== -1)) return list[i];
      if (!isImg && acc.indexOf('image') === -1) return list[i];
    }
    var permissive = list.filter(function (i) {
      var a = (i.getAttribute('accept') || '').trim();
      return a === '' || a.indexOf('*/*') !== -1;
    });
    if (permissive.length) return permissive[permissive.length - 1];
    return list[list.length - 1];
  }
  function clickAttachToggle() {
    var input = findInput();
    var scope = input ? input.parentElement : document.body;
    var nodes = scope.querySelectorAll('button, [role="button"], div[class*="icon"], span[class*="icon"]');
    for (var i = 0; i < nodes.length; i++) {
      var n = nodes[i];
      var al = (n.getAttribute('aria-label') || '').toLowerCase();
      var cls = (n.className || '').toString().toLowerCase();
      if (/upload|attach|file|add|上传|附件|添加/.test(al) || (/upload|attach|attach-file|add/.test(cls) && !/send/.test(cls))) {
        try { n.click(); return true; } catch (e) {}
      }
    }
    return false;
  }
  function assignFiles(input, file) {
    var dt = new DataTransfer();
    dt.items.add(file);
    try { input.files = dt.files; } catch (e) {
      try { Object.defineProperty(input, 'files', { value: dt.files, configurable: true, writable: true }); }
      catch (e2) { return false; }
    }
    input.dispatchEvent(new Event('input', { bubbles: true }));
    input.dispatchEvent(new Event('change', { bubbles: true, cancelable: true }));
    return true;
  }
  function attachmentSettled(name) {
    var input = findInput();
    var scope = input;
    for (var i = 0; i < 6 && scope; i++) { scope = scope.parentElement; if (!scope) break; }
    if (!scope) scope = document.body;
    var base = (name || '').replace(/\.[^.]+$/, '').toLowerCase();
    var chip = false;
    if (base) {
      var txts = scope.querySelectorAll('*');
      for (var j = 0; j < txts.length; j++) {
        var own = txts[j].childNodes;
        for (var k = 0; k < own.length; k++) {
          if (own[k].nodeType === 3 && (own[k].textContent || '').toLowerCase().indexOf(base) !== -1) { chip = true; break; }
        }
        if (chip) break;
      }
    }
    var busy = scope.querySelector('[class*="loading" i],[class*="progress" i],[class*="spinner" i],[role="progressbar"]') ||
               /上传中|解析中|正在处理|uploading|processing/i.test(scope.textContent || '');
    return chip && !busy;
  }
  function awaitAttached(o, file, dispatchAt) {
    var deadline = Date.now() + 120000;
    var netGraceAt = 0;
    (function check() {
      var now = Date.now();
      var netOk = uploads.lastOkAt >= dispatchAt;
      var parsed = uploads.parsedAt >= dispatchAt;
      var failedAfter = uploads.failAt >= dispatchAt;
      var chip = attachmentSettled(file.name);
      if (netOk && netGraceAt === 0) netGraceAt = now;

      if ((netOk && (parsed || chip || (netGraceAt && now - netGraceAt > 4000))) ||
          (!netOk && chip && uploads.active === 0 && now - dispatchAt > 3000)) {
        emit({ type: 'attach', reqId: o.reqId, ok: true, name: file.name, via: netOk ? 'net' : 'dom' });
        return;
      }
      if (failedAfter && !netOk) {
        emit({ type: 'attach', reqId: o.reqId, ok: false, name: file.name, error: 'UPLOAD_FAIL:' + uploads.lastFail });
        return;
      }
      if (now > deadline) {
        if (netOk || chip) emit({ type: 'attach', reqId: o.reqId, ok: true, name: file.name, via: 'timeout-pass' });
        else emit({ type: 'attach', reqId: o.reqId, ok: false, name: file.name, error: 'ATTACH_TIMEOUT' });
        return;
      }
      setTimeout(check, 400);
    })();
  }
  function domAttachFile(o) {
    try {
      var bytes = b64ToBytes(o.b64 || '');
      if (!bytes.length) { emit({ type: 'attach', reqId: o.reqId, ok: false, name: o.name, error: 'EMPTY' }); return; }
      var file = new File([bytes], o.name || 'file', { type: o.mime || 'application/octet-stream' });
      var tries = 0;
      (function ensureAndAssign() {
        var input = pickFileInput(o.mime);
        if (!input) {
          if (tries++ < 6) { clickAttachToggle(); setTimeout(ensureAndAssign, 350); return; }
          emit({ type: 'attach', reqId: o.reqId, ok: false, name: file.name, error: 'NO_FILE_INPUT' });
          return;
        }
        var dispatchAt = Date.now();
        if (!assignFiles(input, file)) {
          emit({ type: 'attach', reqId: o.reqId, ok: false, name: file.name, error: 'ASSIGN_FAIL' });
          return;
        }
        awaitAttached(o, file, dispatchAt);
      })();
    } catch (e) {
      emit({ type: 'attach', reqId: o.reqId, ok: false, name: o.name, error: 'EX:' + e.message });
    }
  }

  /* ================= 主流程：填入 + 发送 ================= */
  function domSend(o) {
    try { applyToggles(); } catch (e) {}
    var input = findInput();
    if (!input) { emit({ type: 'reply', reqId: o.reqId, ok: false, via: 'dom', content: '', error: 'NO_INPUT', sessionId: '' }); return; }
    if (o.sessionId) domWait[o.sessionId] = o.reqId;
    domWait.__next = o.reqId;

    nativeFill(input, o.prompt);

    var startedAt = Date.now();
    function enterFallback() {
      try {
        input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true }));
      } catch (e) {}
    }
    function attempt() {
      var btn = findSendButton(input);
      if (btn) {
        if (!isBtnDisabled(btn)) {
          try { btn.click(); } catch (e) { log('click fail: ' + e.message); }
          return;
        }
        if (Date.now() - startedAt > 90000) { log('发送按钮持续不可用，改用 Enter'); enterFallback(); return; }
        setTimeout(attempt, 150);
      } else {
        enterFallback();
      }
    }
    setTimeout(attempt, 60);

    setTimeout(function () {
      var rid = (o.sessionId && domWait[o.sessionId]) || domWait.__next;
      if (rid === o.reqId) {
        if (o.sessionId && domWait[o.sessionId] === rid) delete domWait[o.sessionId];
        else if (domWait.__next === rid) delete domWait.__next;
        emit({ type: 'reply', reqId: o.reqId, ok: false, via: 'dom', content: '', error: 'DOM_TIMEOUT', sessionId: o.sessionId || '' });
      }
    }, 240000);
  }

  /* ============ 新建对话（v2）：只认明确文案 + 排除旧会话行 + 落地校验 ============
   * 旧版把文本恰为「新对话」的元素也当候选（score 3），而侧栏里的旧会话行在窄屏
   * 又不是 <a>、inSessionList() 判不出来 —— 只要有个会话标题叫「新对话」，
   * 点「新对话」就会直接跳到那条旧会话里。v2 的约定：
   *   1) 只认「开启新对话 / 新建对话 / 新建会话 / New chat」，绝不把「新对话」当按钮
   *   2) 落在会话行（href 含 /a/chat/s/、data-session、session-item 祖先）里的一律排除
   *   3) 点完必须校验「真的落到了不含 sessionId 的新对话页」，否则换下一个候选
   * ============================================================================ */
  function textOfEl(el) { return ((el && el.textContent) || '').replace(/\s+/g, ' ').trim(); }
  function sigOfEl(el) {
    try { return (((el.getAttribute && el.getAttribute('aria-label')) || '') + ' ' + ((el.getAttribute && el.getAttribute('title')) || '')).toLowerCase(); }
    catch (e) { return ''; }
  }
  function inScrollArea(el) {
    try {
      var p = el.parentElement;
      for (var i = 0; i < 10 && p && p !== document.body && p !== document.documentElement; i++, p = p.parentElement) {
        var cs = getComputedStyle(p);
        var oy = cs.overflowY || cs.overflow || '';
        if (oy === 'auto' || oy === 'scroll' || oy === 'overlay') return true;
      }
    } catch (e) {}
    return false;
  }
  function inSessionRow(el) {
    try {
      var p = el;
      for (var i = 0; i < 9 && p && p !== document.body; i++, p = p.parentElement) {
        var tag = (p.tagName || '').toUpperCase();
        var href = (p.getAttribute && p.getAttribute('href')) || '';
        if (href.indexOf('/a/chat/s/') >= 0) return true;
        var any = '';
        try {
          var attrs = p.attributes || [];
          for (var a = 0; a < attrs.length; a++) any += ' ' + attrs[a].name + '=' + attrs[a].value;
        } catch (e) {}
        if (/data-session|session-item|session_id|sessionId/i.test(any)) return true;
        if (tag === 'A' && href) return true;
      }
    } catch (e) {}
    return false;
  }
  var NEW_CHAT_TEXTS = ['开启新对话', '新建对话', '新建会话', 'new chat'];
  function newChatCandidatesV2() {
    var out = [];
    var cands = document.querySelectorAll('button, a, [role="button"], div, span');
    for (var i = 0; i < cands.length; i++) {
      var el = cands[i];
      if (el.children && el.children.length > 4) continue;
      var t = textOfEl(el);
      if (!t || t.length > 24) continue;
      var tl = t.toLowerCase();
      var sig = sigOfEl(el);
      var exact = NEW_CHAT_TEXTS.indexOf(t) >= 0 || NEW_CHAT_TEXTS.indexOf(tl) >= 0;
      var sigHit = sig.indexOf('new chat') >= 0 || sig.indexOf('开启新对话') >= 0 || sig.indexOf('新建对话') >= 0;
      if (!exact && !sigHit) continue;
      if (inSessionRow(el)) continue;          // 旧会话行永远不当按钮点
      var r = null;
      try { r = el.getBoundingClientRect(); } catch (e) {}
      var visible = !!(r && r.width > 0 && r.height > 0);
      var isBtn = el.tagName === 'BUTTON' || el.tagName === 'A' || (el.getAttribute && el.getAttribute('role') === 'button');
      var inScroll = inScrollArea(el);
      var leftish = visible && r.left < Math.max(window.innerWidth * 0.45, 260);
      var score = 10 + (exact ? 3 : 0) + (visible ? 6 : 0) + (isBtn ? 4 : 0) + (leftish ? 3 : 0)
        - (inScroll ? 8 : 0) + (visible && r.top < 140 ? 2 : 0);
      out.push({ el: el, score: score, text: t.slice(0, 16) });
    }
    // 外层包裹容器（里面还套着同文案候选）点了不生效：优先点最内层元素（内层点击会冒泡到按钮的 onClick）
    for (var a = 0; a < out.length; a++) {
      for (var b = 0; b < out.length; b++) {
        if (a === b) continue;
        try { if (out[a].el !== out[b].el && out[a].el.contains(out[b].el)) { out[a].score -= 4; out[a].outer = true; } } catch (e) {}
      }
    }
    out.sort(function (a, b) { return b.score - a.score; });
    return out;
  }
  function isBlankNewChat() {
    // 不在任何 /a/chat/s/<sid> 里 = 空白新对话页（点错到旧会话时 sid 非空，判失败）
    return !currentSessionId();
  }

  /* ================= 主题 ================= */
  function applyTheme(dark) {
    try {
      localStorage.setItem('__appKit_@deepseek/chat_themePreference',
        JSON.stringify({ value: dark ? 'dark' : 'light', __version: '0' }));
    } catch (e) {}
    try {
      var b = document.body;
      if (b) {
        b.classList.toggle('dark', !!dark);
        b.classList.toggle('light', !dark);
        b.setAttribute('data-theme', dark ? 'dark' : 'light');
      }
    } catch (e) {}
  }

  /* ================= 会话变化监听（供原生侧重置上下文计数） ================= */
  var _lastSid = currentSessionId();
  function watchSession() {
    var sid = currentSessionId();
    if (sid !== _lastSid) {
      _lastSid = sid;
      emit({ type: 'session', sessionId: sid });
    }
    setTimeout(watchSession, 1000);
  }

  /* ============ 官网「深度思考 / 智能搜索」按钮同步 ============ */
  // 页面用 .ds-toggle-button + aria-pressed 表示开关（实测 selector）。
  // 真正生效靠注入请求体里的 thinking_enabled / search_enabled；这里同步按钮
  // 是为了让界面显示与实际请求一致，并作为兜底。
  function matchToggle(texts) {
    try {
      var nodes = document.querySelectorAll('.ds-toggle-button, [class*="toggle-button"], [class*="toggle"], [role="switch"], button[aria-pressed]');
      for (var i = 0; i < nodes.length; i++) {
        var el = nodes[i];
        var t = (el.textContent || '').replace(/\s+/g, '');
        if (t.length > 16) continue;
        for (var k = 0; k < texts.length; k++) {
          if (t.indexOf(texts[k]) >= 0) return el;
        }
      }
    } catch (e) {}
    return null;
  }
  function toggleIsOn(el) {
    if (!el) return null;
    var a = el.getAttribute('aria-pressed');
    if (a === null) a = el.getAttribute('aria-checked');
    if (a !== null) return a === 'true';
    return /(^|\s)(active|selected|checked)(\s|$)/.test(el.className || '');
  }
  function syncToggle(texts, wantOn) {
    var el = matchToggle(texts);
    if (!el) return { found: false };
    var on = toggleIsOn(el);
    if (on !== wantOn) { try { el.click(); } catch (e) {} }
    return { found: true, before: on, want: wantOn };
  }
  function applyToggles() {
    // 思考：默认开；联网搜索：默认关（'智能搜索' 是现行文案，'联网搜索' 是旧文案）
    var th = syncToggle(['深度思考', '深度思考(R1)', '智能思考', '深度思考R1'], opts.thinking !== 'off');
    var se = syncToggle(['联网搜索', '智能搜索'], opts.search === 'on');
    return { thinking: th, search: se };
  }

  /* ================= 原生侧入口 ================= */
  window.DSKB = {
    ping: function () { return 'pong'; },

    configure: function (o) {
      o = o || {};
      if (o.thinking) opts.thinking = o.thinking;
      if (o.search) opts.search = o.search;
      var toggles = applyToggles();     // 同步官网「深度思考 / 智能搜索」按钮
      return JSON.stringify({ opts: opts, toggles: toggles });
    },

    setTheme: function (dark) { applyTheme(!!dark); return 'ok'; },

    probe: function () {
      var hasInput = !!findInput();
      var hasFileInput = listFileInputs().length > 0;
      // 只要不在登录页且输入框存在，即视为已登录（不依赖具体 cookie 名）
      var loggedIn = location.href.indexOf('sign_in') === -1 && location.href.indexOf('login') === -1 && hasInput;
      emit({
        type: 'probe', url: location.href, loggedIn: loggedIn,
        hasInput: hasInput, hasFileInput: hasFileInput, sessionId: currentSessionId(),
        ready: loggedIn && hasInput, title: document.title
      });
    },

    send: function (o) { domSend(o || {}); },
    attachFile: function (o) { domAttachFile(o || {}); },
    newChat: function (o) {
      o = o || {};
      var reqId = o.reqId || '';
      var beforePath = location.pathname;
      var beforeSid = currentSessionId();
      function finish(extra) {
        var res = {
          type: 'newChat', reqId: reqId, url: location.pathname, sessionId: currentSessionId(),
          ok: !!extra.ok, changed: !!extra.changed, alreadyNew: !!extra.alreadyNew
        };
        if (extra.via) res.via = extra.via;
        if (extra.tried) res.tried = extra.tried;
        if (extra.candidates) res.candidates = extra.candidates;
        emit(res);
      }
      // 已经在空白新对话页（没有 sid）：不用点，直接算成功（旧版这里会误判 changed=false 当失败重试）
      if (!beforeSid && beforePath === '/') { finish({ ok: true, changed: false, alreadyNew: true, via: 'noop' }); return; }
      var cands = newChatCandidatesV2();
      var tried = [];
      var idx = 0, maxTries = Math.min(cands.length, 4);
      function next() {
        if (idx >= maxTries) {
          log('clickNewChat 全部候选失败 tried=' + tried.join('|'));
          finish({ ok: false, changed: false, via: 'none', tried: tried, candidates: cands.slice(0, 4).map(function (c) { return c.text + ':' + c.score; }) });
          return;
        }
        var c = cands[idx++];
        tried.push(c.text + ':' + c.score);
        try { c.el.click(); } catch (e) { log('newChat click fail: ' + e.message); }
        var t0 = Date.now();
        (function check() {
          // 必须真的落到「无 sid 的新对话页」才算成功：点进标题叫「新对话」的旧会话会有 sid
          if (isBlankNewChat()) { finish({ ok: true, changed: true, via: 'click', tried: tried }); return; }
          if (Date.now() - t0 < 1500) { setTimeout(check, 120); return; }
          next();
        })();
      }
      next();
    },

    /** 页面状态快照（原生侧 evalRaw 同步取用） */
    state: function () {
      var input = findInput();
      var loggedIn = location.href.indexOf('sign_in') === -1 && location.href.indexOf('login') === -1 && !!input;
      return JSON.stringify({
        ready: loggedIn, sid: currentSessionId(), path: location.pathname, href: location.href,
        title: document.title, hasInput: !!input
      });
    },

    /** 新建对话诊断：候选列表（排查用） */
    newChatDiag: function () {
      return JSON.stringify(newChatCandidatesV2().slice(0, 8).map(function (c) {
        var d = null;
        try { var r = c.el.getBoundingClientRect(); d = { x: Math.round(r.left), y: Math.round(r.top), w: Math.round(r.width), h: Math.round(r.height) }; } catch (e) {}
        return { text: c.text, score: c.score, tag: c.el.tagName || '', cls: (typeof c.el.className === 'string' ? c.el.className : '').slice(0, 80), rect: d };
      }));
    },
    sessionId: function () { return currentSessionId(); },
    inputText: function () { var el = findInput(); return el ? (el.value || el.textContent || '') : ''; },
    /** 请求探测某条官网会话（异步，结果用 probeResult 取） */
    requestProbe: function (sid) { probeSession(String(sid || '')); return 'ok'; },
    /** 取探测结果：{state: pending|ok|unauth|lost|error, tokens, code, msg, at} */
    probeResult: function (sid) {
      try { return JSON.stringify(_probeCache[String(sid || '')] || {}); } catch (e) { return '{}'; }
    }
  };

  emit({ type: 'boot', url: location.href, loggedIn: location.href.indexOf('sign_in') === -1 });
  setTimeout(watchSession, 500);
  log('bridge loaded @ ' + location.href);
})();
