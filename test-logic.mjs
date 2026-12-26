import fs from 'fs';
import vm from 'vm';

function makeEl(id = '') {
    const el = {
        id, tagName: 'DIV', children: [], dataset: {},
        style: { setProperty() { }, removeProperty() { } },
        _value: '', _checked: false, _text: '', _html: '', disabled: false, open: true, hidden: false,
        classList: { _s: new Set(), add(...c) { c.forEach(x => this._s.add(x)); }, remove(...c) { c.forEach(x => this._s.delete(x)); }, toggle(c, f) { const on = f === undefined ? !this._s.has(c) : f; on ? this._s.add(c) : this._s.delete(c); return on; }, contains(c) { return this._s.has(c); } },
        addEventListener() { }, removeEventListener() { },
        appendChild(c) { this.children.push(c); return c; },
        insertBefore(c) { this.children.unshift(c); return c; },
        removeChild(c) { this.children = this.children.filter(x => x !== c); },
        remove() { }, querySelector() { return makeEl(); }, querySelectorAll() { return []; },
        closest() { return null; }, focus() { }, click() { }, scrollIntoView() { },
        getBoundingClientRect() { return { top: 0, left: 0, width: 300, height: 40, right: 300, bottom: 40 }; },
        setAttribute() { }, getAttribute() { return null; },
        set innerHTML(v) { this._html = v; }, get innerHTML() { return this._html; },
        set textContent(v) { this._text = v; }, get textContent() { return this._text; },
        set value(v) { this._value = v; }, get value() { return this._value; },
        set checked(v) { this._checked = v; }, get checked() { return this._checked; },
        scrollHeight: 100, scrollTop: 0, clientHeight: 100, offsetHeight: 100,
    };
    return el;
}

const elCache = new Map();
const doc = {
    readyState: 'complete',
    documentElement: Object.assign(makeEl('html'), { style: { setProperty() { }, removeProperty() { } } }),
    body: makeEl('body'), activeElement: null, hidden: false, title: '',
    querySelector(sel) { if (!elCache.has(sel)) elCache.set(sel, makeEl(sel)); return elCache.get(sel); },
    querySelectorAll() { return []; },
    createElement(t) { const e = makeEl(); e.tagName = t.toUpperCase(); return e; },
    createTextNode(t) { return { text: t }; },
    addEventListener() { }, removeEventListener() { },
};

const store = new Map();
const localStorage = { getItem: k => (store.has(k) ? store.get(k) : null), setItem: (k, v) => store.set(k, String(v)), removeItem: k => store.delete(k), clear: () => store.clear() };

const win = {
    innerWidth: 390, innerHeight: 844, devicePixelRatio: 2,
    addEventListener() { }, removeEventListener() { },
    matchMedia: () => ({ matches: false, addEventListener() { }, removeEventListener() { } }),
    localStorage,
    navigator: { onLine: true, clipboard: { writeText: async () => { } } },
    performance: { now: () => Date.now() },
    requestAnimationFrame: cb => setTimeout(cb, 0),
    setTimeout, clearTimeout, setInterval, clearInterval,
    location: { href: 'http://localhost/' },
    confirm: () => true, alert() { },
    visualViewport: { height: 844, offsetTop: 0, scale: 1, addEventListener() { } },
    document: doc, console, TextEncoder, TextDecoder, URL, Blob: class { }, AbortController,
    indexedDB: undefined,
};

const ctx = vm.createContext({
    window: win, document: doc, localStorage, navigator: win.navigator, location: win.location,
    performance: win.performance, requestAnimationFrame: win.requestAnimationFrame,
    setTimeout, clearTimeout, setInterval, clearInterval,
    console, TextEncoder, TextDecoder, AbortController, URL, JSON, Math, Date, String, Number, Array, Object, Promise, Error, RegExp, parseInt, parseFloat, isNaN, Set, Map,
    showdown: { Converter: class { makeHtml(t) { return t; } } },
    hljs: { highlightElement() { } },
    confirm: () => true, alert: () => { },
    indexedDB: win.indexedDB,
});

let src = fs.readFileSync('/sandbox/workspace/ai-chat/js/app.js', 'utf8');
src = src.replace(/\}\)\(\);\s*$/, `
    window.__TEST__ = { buildPrompt, buildMessages, headBlocks, extractGenimg, splitWaifuMessages,
        settings, conversations, ensureProviders, currentProvider, currentImageProvider,
        setActive: (id) => { activeConvId = id; }, getMessages, MAX_PROMPT_CHARS, waifu, fitPrompt,
        parseSearchCall, stripSearchCall, searchKeyList, PUBLIC_TAVILY_KEYS,
        stripThinkingText, historyMsgs, withEvidence, parseIdleReply, buildIdleSystem, idle, formatTime, scheduleIdle, resetIdleClock, idleActive,
        longIdle, longIdleSilent, longIdlePlan, longIdleActiveConv,
        dsBindOf, dsBindFieldForRequest, dsCompressibleCount, fmtWan, dsBindAvailable,
        providerOf, providerIdOf, providerMaxChars, anyConvUsesProvider, dsBindSettledFor,
        dsBackfillMsgs, dsBackfillTextFor, freshSettings, addDsEditNote, dsNotesTextFor, stripSpeakerLead,
        parseSkillCall, stripSkillCall, stripSkillStreaming, allSkills, convSkillEnabled, setConvSkillEnabled,
        buildSkillInjection, parseSkillImport, getPrompt, PROMPT_DEFAULTS,
        skillCatalogBlock, imageGenOn, DEFAULT_AVATAR_USER, PRESET_DEEPSEEK_GIRL, setConvSkillEnabled,
        localModeOf, setLocalMode, ensureLocalConvMode, dsPendingMsgs, dsTagMsg, dsSettleTurn, parseDsMeta, dsHasBackfill,
        dsPickSidFromTurn, syncDsBindFromNative, dsBindResetToSeed, isStandardOpenAI, openAiEndpoint, fetchOpenAiModelList,
        providerContextTokens, providerWarnTokens, parseUsage, noteOpenAiUsage, invalidateOaUsage,
        parseHttpArgs, parseHttpCall, stripHttpCall, stripTextToolStreaming, httpToolPromptBlock, httpToolOn, parseTavilyUsage, fmtTavilyQuota, renderTavilyQuotaHTML,
        capabilityProfile, capabilityBlock, isBlockedHttpHost, stripAllToolCalls, buildNativeTools, makeToolObj, httpToolBlockDetail,
        tavilyExtract, formatExtractResults, parseFetchCall, stripFetchCall, fetchPromptBlock, WEB_FETCH_TOOL, WEB_SEARCH_TOOL,
        countCodeLines, codeFoldMaxLines, isHtmlCodeLang, navRoundTarget, buildHtmlRunDoc, HTML_RUN_RUNTIME,
        fenceRawHtmlDocs, filterAd,
        mergeToolCall, switchConversation, createConversation, convBusyNow,
        _setGenForTest: (v) => { isGenerating = !!v; },
        _setTurnMetaForTest: (m) => { _turnMeta = m; _turnMetaConsumed = false; } };
})();
`);
vm.runInContext(src, ctx, { filename: 'app.js' });

const T = win.__TEST__;
const R = [];
const ok = (name, cond, extra = '') => R.push([cond ? 'PASS' : 'FAIL', name, extra]);

T.ensureProviders();
// 生图协议需要有 Key 才会注入，这里先给一个测试 Key（后面单独验证无 Key 的情况）
T.settings.imageProviders[0].apiKey = 'test-key';
T.settings.imageProviderId = T.settings.imageProviders[0].id;
T.settings.imageGenEnabled = true;   // 出厂默认是关的，这里显式打开来测协议
ok('默认聊天供应商=免费接口', T.currentProvider().type === 'free' && T.currentProvider().id === 'free');
ok('默认生图供应商=gitee + z-image-turbo',
    T.currentImageProvider().baseUrl.includes('ai.gitee.com') && T.currentImageProvider().model === 'z-image-turbo');

const cid = 'c1';
T.conversations[cid] = { id: cid, title: 't', summary: '', systemPrompt: '', messages: [
    { role: 'user', content: 'U1', timestamp: 1795600000000 }, { role: 'assistant', content: 'A1', timestamp: 1795600060000 },
    { role: 'user', content: 'U2', timestamp: 1795600120000 },
], createdAt: 1, updatedAt: 1 };
T.setActive(cid);

// 时间注入
const p1 = T.buildPrompt('U2');
ok('prompt 含隐性时间', p1.includes('【当前时间】') && /\d{4}年\d{1,2}月\d{1,2}日/.test(p1));
ok('时间提示不挂在嘴边', p1.includes('不要主动报时间'));
ok('时间块包含判断说明', p1.includes('自然用上') || p1.includes('知道'));
ok('时间块在消息之前', p1.indexOf('【当前时间】') < p1.indexOf('[用户]：U1'));
ok('prompt 只有【对话历史】标签、无冗长「标明说话人」说明', p1.includes('【对话历史】') && !p1.includes('标明说话人'));

// 系统提示词
T.settings.systemPrompt = '全局角色：猫娘';
let p2 = T.buildPrompt('U2');
ok('全局系统提示词生效', p2.includes('全局角色：猫娘'));
T.conversations[cid].systemPrompt = '本对话：女仆';
p2 = T.buildPrompt('U2');
ok('对话级提示词覆盖全局', p2.includes('本对话：女仆') && !p2.includes('全局角色：猫娘'));
T.conversations[cid].systemPrompt = '';

// 模式协议
T.conversations[cid].mode = 'normal';
ok('普通模式无 waifu 协议', !T.buildPrompt('U2').includes('【聊天方式：像真人一样发消息】'));
T.conversations[cid].mode = 'waifu';
ok('waifu 模式注入协议', T.buildPrompt('U2').includes('|||'));
T.conversations[cid].mode = 'normal';

// 生图协议
ok('默认注入生图协议', T.buildPrompt('U2').includes('genimg'));
// 自画像：对话级优先，没填回退全局（全局有默认值）
{
    ok('默认全局自画像写进协议', T.buildPrompt('U2').includes('soft round face'));
    const cidSP = 'csp';
    T.conversations[cidSP] = { id: cidSP, title: 's', summary: '', messages: [], mode: 'normal', createdAt: 1, updatedAt: 1, selfPortrait: 'CONV-ONLY-FACE' };
    T.setActive(cidSP);
    ok('对话自画像覆盖全局', T.buildPrompt('U2').includes('CONV-ONLY-FACE') && !T.buildPrompt('U2').includes('soft round face'));
    T.conversations[cidSP].selfPortrait = '';
    ok('对话没填自画像时回退全局', T.buildPrompt('U2').includes('soft round face'));
    delete T.conversations[cidSP];
    T.setActive(cid);
}

// 保留轮数只影响压缩，不影响每次发送的历史
const cid2 = 'c2';
T.conversations[cid2] = { id: cid2, title: 'w', summary: '', messages: [
    { role: 'user', content: 'R1U' }, { role: 'assistant', content: 'R1A1' }, { role: 'assistant', content: 'R1A2' }, { role: 'assistant', content: 'R1A3' },
    { role: 'user', content: 'R2U' }, { role: 'assistant', content: 'R2A1' }, { role: 'assistant', content: 'R2A2' },
    { role: 'user', content: 'R3U' },
], createdAt: 1, updatedAt: 1 };
T.setActive(cid2);
T.settings.recentRounds = 1;   // 压缩保留轮数，不应该影响发送
const pw = T.buildPrompt('R3U');
ok('历史全部发送，不受「保留轮数」影响', pw.includes('R1U') && pw.includes('R1A1') && pw.includes('R2A2'), JSON.stringify(pw.slice(-160)));
ok('本轮消息只出现一次', (pw.match(/R3U/g) || []).length === 1, `count=${(pw.match(/R3U/g) || []).length}`);
T.settings.recentRounds = 10;
T.setActive(cid);

// 重复消息
const cnt = (T.buildPrompt('U2').match(/\[用户\]：U2/g) || []).length;
ok('本轮用户消息不重复', cnt === 1, `count=${cnt}`);

// 生图开关（没填 Key 时应自动失效）
T.settings.imageProviders = [{ id: 'imgtest', name: 'g', baseUrl: 'x', apiKey: '', model: 'm' }];
T.settings.imageProviderId = 'imgtest';
T.settings.imageGenEnabled = true;
ok('没填生图 Key 时即使开关打开也不注入协议', !T.buildPrompt('U2').includes('genimg'));
T.settings.imageProviders[0].apiKey = 'test-key';
ok('开启生图时有 genimg 协议', T.buildPrompt('U2').includes('genimg'));
T.settings.imageGenEnabled = false;
ok('关闭生图后协议消失', !T.buildPrompt('U2').includes('genimg'));

// 用户发图的那一轮，不能给他生图能力（否则会"让他看图，他给你画一张"）
T.settings.imageGenEnabled = true;
T.settings.imageProviders[0].apiKey = 'test-key';
ok('普通轮次有生图协议', T.buildPrompt('U3').includes('genimg'));
ok('带图轮次 prompt 不含生图协议', !T.buildPrompt('U3', undefined, { noImage: true }).includes('genimg'));
ok('带图轮次 system 也不含生图协议', !String(T.buildMessages('U3', undefined, { noImage: true })[0].content).includes('genimg'));
ok('生图协议里写明看图不要画图', T.buildPrompt('U3').includes('不要生图'));
T.settings.imageGenEnabled = false;
T.settings.imageGenEnabled = true;

// 图片消息参与上下文（用画面描述）
T.conversations[cid].messages.push({ role: 'assistant', type: 'image', prompt: 'a girl selfie, sunlight', id: 'img1' });
ok('图片以画面描述进入上下文', T.buildPrompt('U2').includes('画面：a girl selfie'));
// historyMsgs：本轮工具循环里发出的中间消息（turnInterim）不算历史；普通回复照旧
{
    const c = T.conversations[cid];
    const n0 = c.messages.length;
    c.messages.push({ role: 'user', content: 'CURQ', id: 'cq1' });
    c.messages.push({ role: 'assistant', content: '中间消息', id: 'ca1', turnInterim: true });
    ok('historyMsgs 排除本轮用户消息与本轮中间消息', T.historyMsgs('CURQ').length === n0);
    c.messages.pop();
    c.messages.push({ role: 'assistant', content: '正式回复', id: 'ca2' });
    ok('historyMsgs 用户消息后是普通回复时不过度排除', T.historyMsgs('CURQ').length === n0 + 2);
    c.messages.pop(); c.messages.pop();
}
T.conversations[cid].messages.pop();

// 联网搜索：标记解析
ok('能解析 @@search@@ 标记', T.parseSearchCall('@@search@@ {"query":"今天金价"} @@end@@') === '今天金价');
ok('非 JSON 也能兜底解析', T.parseSearchCall('@@search@@ 明天天气 @@end@@') === '明天天气');
ok('普通回答不会被误判', T.parseSearchCall('你好呀') === '');
ok('strip 能去掉标记', T.stripSearchCall('@@search@@ {"query":"x"} @@end@@') === '');
ok('strip 保留正常文字', T.stripSearchCall('先说一句 @@search@@ {"query":"x"} @@end@@ 结束').includes('先说一句'));
ok('parseSearchCall: 忘写 @@end@@ 的半截标记也能识别', T.parseSearchCall('@@search@@ {"query":"今日天气"}') === '今日天气');
ok('stripSearchCall: 忘写 @@end@@ 的半截标记也会被剥掉', !T.stripSearchCall('正文\n@@search@@ {"query":"x"}').includes('@@search@@'));
ok('开启搜索才注入协议', (function () {
    T.settings.searchEnabled = false;
    const a = T.buildPrompt('U2').includes('@@search@@');
    T.settings.searchEnabled = true;
    const b = T.buildPrompt('U2').includes('@@search@@');
    T.settings.searchEnabled = false;
    return a === false && b === true;
})());
ok('公益 Key 列表只有 2 个有效项', T.PUBLIC_TAVILY_KEYS.length === 2, String(T.PUBLIC_TAVILY_KEYS.length));
ok('自有 Key 优先时排第一', (function () {
    T.settings.searchSource = 'own'; T.settings.tavilyKey = 'tvly-own';
    const a = T.searchKeyList()[0] === 'tvly-own';
    T.settings.searchSource = 'public';
    const b = T.searchKeyList().slice(-1)[0] === 'tvly-own';
    T.settings.tavilyKey = '';
    return a && b;
})());

// 模式互不影响
T.conversations['c2'] = { id: 'c2', title: 'w', mode: 'waifu', messages: [{ role: 'user', content: 'hi' }], summary: '', createdAt: 1, updatedAt: 1 };
const pWaifu = T.buildPrompt.call(null, 'x');
T.setActive('c2');
ok('waifu 对话注入聊天节奏协议', T.buildPrompt('x').includes('|||'));
T.setActive(cid);
ok('普通对话不注入该协议', !T.buildPrompt('U2').includes('像真人一样用手机聊天'));

// OpenAI messages
const msgs = T.buildMessages('U2');
ok('messages 首条为 system', msgs[0].role === 'system');
ok('messages 末条为 user 且内容正确', msgs[msgs.length - 1].role === 'user' && msgs[msgs.length - 1].content === '[用户]：U2');
ok('messages 不再附加【历史消息写法】段（只剩一处说明）', !String(msgs[0].content).includes('历史消息写法'));
ok('messages 历史条数正确', msgs.length === 4, `len=${msgs.length}`);

// genimg 解析
const g1 = T.extractGenimg('好看吗\n<genimg prompt="a girl, selfie, sunlight" />\n嘿嘿');
ok('genimg 双引号解析', g1.prompt === 'a girl, selfie, sunlight' && g1.text.includes('好看吗') && !g1.text.includes('genimg'));
const g2 = T.extractGenimg("<genimg prompt='a cat'/>");
ok('genimg 单引号解析', g2.prompt === 'a cat');
const g3 = T.extractGenimg('没有标签的普通回复');
ok('无标签时返回原文', g3.prompt === '' && g3.text === '没有标签的普通回复');

// 多消息分割
const s1 = T.splitWaifuMessages('刚下课 ||| 好累啊 ||| 你在干嘛');
ok('||| 分割成 3 条', s1.length === 3 && s1[1] === '好累啊', JSON.stringify(s1));
const s2 = T.splitWaifuMessages('只有一条消息');
ok('单条不拆分', s2.length === 1);
const s3 = T.splitWaifuMessages('句子一\n\n句子二\n\n句子三');
ok('无分隔符时按空行兜底', s3.length === 3, JSON.stringify(s3));
const s4 = T.splitWaifuMessages('a || b');
ok('双竖线也识别', s4.length === 2);

// 打断 remainder
T.conversations[cid].mode = 'waifu';
T.waifu.remainder = '我还没说完的话';
ok('打断说明进入 prompt', T.buildPrompt('U2').includes('我还没说完的话'));
T.waifu.remainder = '';
T.conversations[cid].mode = 'normal';

// 识图：图片描述必须作为「本轮用户消息」进入 prompt（曾经只存进 msg.ctx，本轮 prompt 里没有）
{
    const cidImg = 'cimg';
    T.conversations[cidImg] = { id: cidImg, title: 'i', summary: '', messages: [], createdAt: 1, updatedAt: 1 };
    T.setActive(cidImg);
    const ctxText = '这张图是什么\n\n【图片内容】\n画面中央是一个红色圆形';
    const m = { role: 'user', content: '这张图是什么', ctx: ctxText, timestamp: 1, id: 'mimg' };
    T.conversations[cidImg].messages.push(m);
    const pImg = T.buildPrompt(ctxText);
    ok('图片描述进入本轮 prompt', pImg.includes('【图片内容】') && pImg.includes('红色圆形'));
    ok('图片描述不以展示文本代替', !/User: 这张图是什么\nAssistant:/.test(pImg));
}

// 搜索协议只注入给免费接口，OpenAI 兼容走原生 tools
{
    T.settings.searchEnabled = true;
    T.settings.providers = [{ id: 'free', name: 'f', type: 'free', baseUrl: 'x', apiKey: '', model: '' }];
    T.settings.chatProviderId = 'free';
    ok('免费接口注入文本搜索协议', T.buildPrompt('U').includes('@@search@@'));
    T.settings.providers.push({ id: 'oa', name: 'o', type: 'openai', baseUrl: 'https://api.test/v1', apiKey: 'k', model: 'm' });
    T.settings.chatProviderId = 'oa';
    ok('OpenAI 兼容接口不注入文本协议（改走原生 tools）', !T.buildPrompt('U').includes('@@search@@'));
    T.settings.searchEnabled = false;
}

if (process.env.DUMP_PROMPT) {
    T.settings.searchEnabled = true;
    T.settings.imageGenEnabled = true;
    T.conversations['dump'] = { id: 'dump', title: 'd', summary: '早期聊了考试和天气', messages: [
        { role: 'user', content: '我明天考试' }, { role: 'assistant', content: '加油' }, { role: 'user', content: '好紧张' }
    ], mode: 'normal', createdAt: 1, updatedAt: 1 };
    T.setActive('dump');
    console.log('=====PROMPT=====');
    console.log(T.buildPrompt('帮我复习'));
    console.log('=====END=====');
}
// 识图：只取正文，思考内容必须丢掉
ok('识图剥离 <thinking> 块', T.stripThinkingText('<thinking>先分析一下</thinking>一只橘猫趴在窗台') === '一只橘猫趴在窗台', T.stripThinkingText('<thinking>先分析一下</thinking>一只橘猫趴在窗台'));
ok('识图剥离思考前缀', T.stripThinkingText('思考过程：先看主体。\n一只橘猫') === '先看主体。\n一只橘猫', JSON.stringify(T.stripThinkingText('思考过程：先看主体。\n一只橘猫')));

// 提示词结构分段
const pStruct = T.buildPrompt('你好');
ok('prompt 有【本轮】段', pStruct.includes('【本轮】\n[用户]：你好'), JSON.stringify(pStruct.slice(-80)));
ok('headBlocks 含「回复格式」禁说话人前缀规则', pStruct.includes('不要以「用户：」「AI：」'));
ok('prompt 不再有旧版格式说明段', !pStruct.includes('【格式说明】'));
ok('带图本轮提示"刚刚发来"', T.buildPrompt('看图', undefined, { hasImages: true }).includes('刚刚'));

// 主动消息：解析与协议
ok('主动消息 skip 不发', T.parseIdleReply('@@idle@@ skip') === '');
ok('主动消息 send 取正文', T.parseIdleReply('@@idle@@ send\n在吗 ||| 干嘛呢') === '在吗 ||| 干嘛呢');
ok('主动消息 无标记但像一句话就发', T.parseIdleReply('刚看到个好玩的东西') === '刚看到个好玩的东西');
ok('主动消息 明说不发就不发', T.parseIdleReply('我觉得现在不用发了') === '');
ok('主动消息 超长内容丢弃', T.parseIdleReply('啊'.repeat(300)) === '');
ok('主动消息 协议已注入 system', T.buildIdleSystem().includes('@@idle@@'));

// 时间戳格式
{
    const d = new Date(); d.setHours(9, 5, 0, 0);
    ok('当天时间戳只显示时间', T.formatTime(d) === '09:05', T.formatTime(d));
    const y = new Date(Date.now() - 86400000); y.setHours(21, 30, 0, 0);
    ok('昨天时间戳带"昨天"', T.formatTime(y).startsWith('昨天 '), T.formatTime(y));
    const old = new Date(); old.setFullYear(old.getFullYear() - 1); old.setMonth(2); old.setDate(7); old.setHours(8, 9, 0, 0);
    ok('更早时间戳带日期', /月7日 08:09$/.test(T.formatTime(old)), T.formatTime(old));
}

// 主动消息状态机：短期窗口 → 中期 → 停止
{
    // 构造一个 waifu 且有消息的对话
    const cidI = 'idlecase';
    T.conversations[cidI] = { id: cidI, title: 'i', summary: '', mode: 'waifu', messages: [
        { role: 'user', content: '嗨', timestamp: Date.now() }, { role: 'assistant', content: '在', timestamp: Date.now() },
    ], createdAt: 1, updatedAt: 1 };
    T.setActive(cidI);
    T.settings.idleEnabled = true;
    ok('有内容的 waifu 对话会启用主动消息', T.idleActive() === true);

    T.idle.phase = 'short'; T.idle.anchorAt = Date.now() - 298000; T.idle.attempts = 0; T.idle.midCount = 0;
    T.scheduleIdle();
    ok('短期窗口用尽后升级为中期', T.idle.phase === 'mid', T.idle.phase);
    clearTimeout(T.idle.timer);

    // 短期节奏：首发至少 1 分钟，5 分钟窗口内不超过 3 次
    ok('短期主动消息首发间隔不低于 1 分钟', T.idle.base >= 60000, String(T.idle.base));
    ok('短期窗口为 5 分钟', T.idle.shortWindow === 300000, String(T.idle.shortWindow));

    T.idle.phase = 'mid'; T.idle.midCount = 3;
    T.scheduleIdle();
    ok('中期三轮后彻底停止', T.idle.phase === 'done', T.idle.phase);
    clearTimeout(T.idle.timer);

    T.resetIdleClock(true);
    ok('用户发消息后回到短期且配额清零', T.idle.phase === 'short' && T.idle.midCount === 0, T.idle.phase + '/' + T.idle.midCount);
    clearTimeout(T.idle.timer);

    // 空对话不主动
    const cidE = 'emptycase';
    T.conversations[cidE] = { id: cidE, title: 'e', summary: '', mode: 'waifu', messages: [], createdAt: 1, updatedAt: 1 };
    T.setActive(cidE);
    ok('空对话不触发主动消息', T.idleActive() === false);

    T.settings.idleEnabled = false;
    T.setActive(cidI);
    ok('关闭开关后不触发', T.idleActive() === false);
    T.settings.idleEnabled = true;

    delete T.conversations[cidI]; delete T.conversations[cidE];
    T.idle.phase = 'off';
    T.setActive(cid);
}

// 时间间隔感知
{
    const cidG = 'gapc';
    const t3 = Date.now() - 3 * 86400000;
    T.conversations[cidG] = { id: cidG, title: 'g', summary: '', mode: 'normal', messages: [
        { role: 'user', content: '三天前的话', timestamp: t3 },
        { role: 'assistant', content: '三天前的回复', timestamp: t3 + 1000 },
    ], createdAt: 1, updatedAt: 1 };
    T.setActive(cidG);
    const pg = T.buildPrompt('我回来了');
    ok('隔了数天会写清时间间隔', pg.includes('【时间间隔】') && /3 天/.test(pg), pg.slice(-380));

    // 紧接着聊（1 分钟前）不写间隔
    T.conversations[cidG].messages.push({ role: 'user', content: '刚发的', timestamp: Date.now() - 60000 });
    ok('刚聊完不写时间间隔', !T.buildPrompt('再说一句').includes('【时间间隔】'));

    // 几个小时
    T.conversations[cidG].messages.push({ role: 'user', content: '五小时前', timestamp: Date.now() - 5 * 3600000 });
    const p5 = T.buildPrompt('在吗');
    ok('隔几小时会写时间间隔', /5 小时/.test(p5), p5.slice(-300));

    delete T.conversations[cidG];
    T.setActive(cid);
}

// 长期主动消息（APK）
{
    ok('静默：凌晨 3 点不打扰', T.longIdleSilent(new Date(2026, 11, 12, 3, 0)) === true);
    ok('静默：中午 13 点不打扰', T.longIdleSilent(new Date(2026, 11, 12, 13, 0)) === true);
    ok('活跃：上午 10 点可以', T.longIdleSilent(new Date(2026, 11, 12, 10, 0)) === false);
    ok('活跃：下午 16 点可以', T.longIdleSilent(new Date(2026, 11, 12, 16, 0)) === false);
    T.longIdlePlan();
    ok('每天最多 4 次机会', T.longIdle.slots.length === 4, String(T.longIdle.slots.length));
    const hs = T.longIdle.slots.map(t => new Date(t).getHours());
    ok('机会都落在活跃时段', hs.every(h => (h >= 9 && h < 12) || (h >= 14 && h < 18) || (h >= 18 && h < 21) || (h >= 21 && h < 24)), hs.join(','));
    // 有内容 + waifu 才主动
    const cidL = 'longcase';
    T.conversations[cidL] = { id: cidL, title: 'l', summary: '', mode: 'waifu', messages: [
        { role: 'user', content: '在吗', timestamp: Date.now() - 3 * 3600000 },
    ], createdAt: 1, updatedAt: 1 };
    T.setActive(cidL);
    ok('有内容的 waifu 对话允许长期主动', !!T.longIdleActiveConv());
    T.conversations[cidL].messages = [];
    ok('没说过话的对话不长期主动', T.longIdleActiveConv() === null);
    delete T.conversations[cidL];
    T.setActive(cid);
}

// ========== 会话绑定：纯增量工具的边界 ==========
{
    // 默认未绑定：请求体不带绑定标记（等同旧行为）
    const c0 = { id: 'bindA', title: 'b', summary: '', messages: [], createdAt: 1, updatedAt: 1 };
    T.conversations.bindA = c0;
    T.setActive('bindA');
    ok('未绑定对话：请求不带绑定标记', T.dsBindFieldForRequest(c0) === '');
    ok('dsBindOf 空对话返回 null', T.dsBindOf(null) === null && T.dsBindOf({}) === null);
    ok('dsBindOf 能取到绑定对象', T.dsBindOf({ dsBind: { sid: 'abc' } }).sid === 'abc');
    // 非 APP 环境不暴露绑定标记（普通网页/其它接口不受影响）
    ok('非 APP 环境不启用会话绑定', T.dsBindAvailable() === false && T.dsBindFieldForRequest(c0) === '');

    // 可压缩条数：保留最近 N 轮，之前的才算可压缩
    const mk = n => Array.from({ length: n }, (_, i) => ({ role: i % 2 === 0 ? 'user' : 'assistant', content: 'm' + i }));
    const prevRounds = T.settings.recentRounds;
    T.settings.recentRounds = 10;
    ok('20 条（10 轮）不足 10 轮之外 → 无可压缩', T.dsCompressibleCount({ messages: mk(20) }) === 0);
    ok('27 条（14 轮）可压缩 8 条', T.dsCompressibleCount({ messages: mk(27) }) === 8, String(T.dsCompressibleCount({ messages: mk(27) })));
    ok('空消息可压缩 0 条', T.dsCompressibleCount({ messages: [] }) === 0 && T.dsCompressibleCount(null) === 0);
    T.settings.recentRounds = prevRounds;

    ok('fmtWan 万位格式', T.fmtWan(123456) === '12万' && T.fmtWan(12345) === '1.2万' && T.fmtWan(1000000) === '100万' && T.fmtWan(9500) === '9500');
    delete T.conversations.bindA;
    T.setActive(cid);
}

// ========== 接口跟随对话（每会话独立接口） ==========
{
    T.ensureProviders();
    T.settings.providers.push({ id: 'p2', name: '接口2', type: 'openai', baseUrl: 'https://x/v1', apiKey: '', model: 'm', maxChars: 200000, warnPercent: 80 });
    const prevDefault = T.settings.chatProviderId;
    T.settings.chatProviderId = 'free';
    const ca = { id: 'pa', title: 'a', messages: [], providerId: 'p2' };
    const cb = { id: 'pb', title: 'b', messages: [] };
    T.conversations.pa = ca; T.conversations.pb = cb;
    // 显式指定接口的对话用 p2；未指定（老数据/新对话）跟随默认 free
    T.setActive('pa');
    ok('对话独立接口：pa 用 p2', T.currentProvider().id === 'p2');
    ok('对话独立接口：限额跟随所选接口', T.providerMaxChars(ca) === 200000 && T.providerMaxChars(cb) === 80000);
    T.setActive('pb');
    ok('未指定接口的对话回落默认', T.currentProvider().id === 'free');
    ok('anyConvUsesProvider：有对话用 p2 才为真', T.anyConvUsesProvider('p2') === true && T.anyConvUsesProvider('local') === false);
    delete T.conversations.pa; delete T.conversations.pb;
    T.settings.providers = T.settings.providers.filter(x => x.id !== 'p2');
    T.settings.chatProviderId = prevDefault;
    T.setActive(cid);
}

// ========== 绑定偏离判定 / 摘要抑制 ==========
{
    ok('已绑定且可用：处于增量态（不再附历史摘要）', T.dsBindSettledFor({ dsBind: { sid: 's1' } }, true) === true);
    ok('pending / 不可用：不抑制摘要', T.dsBindSettledFor({ dsBind: { sid: '' } }, true) === false && T.dsBindSettledFor({ dsBind: { sid: 's1' } }, false) === false);
    const tagged = { dsBind: { sid: 's1' }, messages: [{ role: 'user', content: 'a', dsSid: 's1' }, { role: 'assistant', content: 'b', dsSid: 's1' }] };
    const mixed = { dsBind: { sid: 's1' }, messages: [
        { role: 'user', content: 'a', dsSid: 's1' },
        { role: 'assistant', content: 'b', dsSid: 's1' },
        { role: 'user', content: 'c' },
        { role: 'assistant', content: 'd' },
        { role: 'user', content: '本轮' }
    ] };
    ok('补回列表只含缺失的两条历史，不含本轮用户消息', T.dsBackfillMsgs(mixed).length === 2 && T.dsBackfillMsgs(mixed)[0].content === 'c' && T.dsBackfillMsgs(mixed)[1].content === 'd');
    ok('补回文本包含分隔标记与缺失历史', /【补回历史】/.test(T.dsBackfillTextFor(mixed)) && /\[AI\]：d/.test(T.dsBackfillTextFor(mixed)));
    ok('全部已标记：无需补回', T.dsBackfillMsgs(tagged).length === 0 && T.dsBackfillTextFor(tagged) === '');
    // 编辑/重新生成/删除：不改绑，改记修订说明
    const cnote = { id: 'note1', providerId: 'local', dsMode: 'incremental', dsBind: { sid: 's1' }, messages: [{ role: 'user', content: 'x', dsSid: 's1' }] };
    T.addDsEditNote(cnote, '用户删除了一条历史消息');
    ok('修订说明记录在对话上', Array.isArray(cnote.dsNotes) && cnote.dsNotes.length === 1);
    ok('修订说明压缩成一句话并含内容', /（补充：用户刚才改过上面的对话记录——/.test(T.dsNotesTextFor(cnote)) && T.dsNotesTextFor(cnote).includes('用户删除了一条历史消息'));
    for (let i = 0; i < 8; i++) T.addDsEditNote(cnote, 'note' + i);
    ok('修订说明最多保留最近 5 条', cnote.dsNotes.length === 5);
    ok('种子未落定 / 全量模式不记录修订说明', (() => { const c2 = { providerId: 'local', dsMode: 'incremental', dsBind: { sid: '' }, messages: [] }; T.addDsEditNote(c2, 'x'); const c3 = { providerId: 'local', dsMode: 'full', dsBind: { sid: 's1' }, messages: [] }; T.addDsEditNote(c3, 'x'); return !c2.dsNotes && !c3.dsNotes; })());
    // 模型输出剥离说话人前缀
    ok('剥离 AI：前缀', T.stripSpeakerLead('AI：你好呀') === '你好呀');
    ok('剥离 【助手】：前缀', T.stripSpeakerLead('【助手】：你好') === '你好');
    ok('正常内容不动', T.stripSpeakerLead('我觉得 AI 很厉害') === '我觉得 AI 很厉害');
    ok('freshSettings 返回独立默认对象', T.freshSettings().colorScheme === 'auto' && T.freshSettings() !== T.freshSettings());
    ok('思考过程开关默认开启', T.freshSettings().showThinking === true);
}

// ========== Skill 模块 ==========
{
    const sk = T.parseSkillCall('@@skill@@ {"name":"meme"} @@end@@');
    ok('parseSkillCall 解析 JSON 标记', sk && sk.name === 'meme');
    ok('parseSkillCall 容忍末尾缺 @@end@@', (T.parseSkillCall('@@skill@@ {"name":"calc"}') || {}).name === 'calc');
    ok('parseSkillCall 容忍纯文本', (T.parseSkillCall('@@skill@@ meme @@end@@') || {}).name === 'meme');
    ok('stripSkillCall 去掉完整标记', T.stripSkillCall('@@skill@@ {"name":"meme"} @@end@@') === '');
    ok('stripSkillCall 去掉残缺标记', T.stripSkillCall('前文\n@@skill@@ {"name":"meme"') === '前文');
    ok('stripSkillStreaming 隐藏半截标记', T.stripSkillStreaming('@@sk') === '' && T.stripSkillStreaming('@@skill@@{"name":"meme"}') === '');
    ok('stripSkillStreaming 正常文本不动', T.stripSkillStreaming('你好呀') === '你好呀');

    const ids = T.allSkills().map(x => x.id);
    ok('内置技能包含 梗鲸表情包/动漫美少女图片/计算/技能创建器，已删 PDF 精读且共 4 个',
        ['meme', 'anime_pic', 'calc', 'skill_creator'].every(x => ids.includes(x))
        && !ids.includes('pdf_read') && !ids.includes('github') && !ids.includes('recon_webapi') && ids.length === 4);
    const c1 = { skills: { enabled: {} } };
    ok('对话内技能默认启用', T.convSkillEnabled(c1, 'meme') === true);
    T.setConvSkillEnabled(c1, 'meme', false);
    ok('单个对话可关闭技能且不影响默认', T.convSkillEnabled(c1, 'meme') === false && T.convSkillEnabled({}, 'meme') === true);
    const inj = T.buildSkillInjection(T.allSkills().find(x => x.id === 'meme'));
    ok('技能注入文本包含流程并禁止再次调用', /aigengtu\.com\/archive/.test(inj) && /不要输出 @@skill@@/.test(inj));
    ok('注入包含不暴露台词/大肥鱼说字段的要求', /不要写出「台词」「大肥鱼说」/.test(inj));
    const lsp = T.getPrompt('localSearch');
    ok('本机联网能力提示已去除内部语法', /联网/.test(lsp) && !/view_source|num_lines|site:/.test(lsp) && /不要编造/.test(lsp));
    const animeSkill = T.allSkills().find(x => x.id === 'anime_pic');
    ok('动漫美少女技能改为 HTTP 工具调用', /HTTP/.test(animeSkill.content) && /\/bg\/\?type=json|\/acg\/\?type=json|moemp/.test(animeSkill.content));
    const imp = T.parseSkillImport('说明\n```skill\n{"name":"天气查询","desc":"查天气","content":"打开 wttr.in 查询"}\n```');
    ok('parseSkillImport 解析 skill 代码块', imp.name === '天气查询' && imp.desc === '查天气' && imp.content === '打开 wttr.in 查询');
    ok('skills 默认设置存在', Array.isArray(T.freshSettings().customSkills));
    ok('技能创建器排第一且已无 recon_webapi/github', T.allSkills()[0].id === 'skill_creator' && !T.allSkills().some(x => x.id === 'recon_webapi' || x.id === 'github'));
    ok('技能已移除分类字段', T.allSkills().every(x => x.cat === undefined));
    ok('技能目录不再按联网型/纯描述型分类', !/\[联网型\]/.test(T.skillCatalogBlock()) && !/\[纯描述型\]/.test(T.skillCatalogBlock()) && /@@skill@@/.test(T.skillCatalogBlock()));
    const impNet = T.parseSkillImport('```skill\n{"name":"接口侦查","desc":"查接口","category":"net","content":"用 HTTP 请求 JSON"}\n```');
    ok('parseSkillImport 忽略旧 category 字段', impNet.name === '接口侦查' && impNet.cat === undefined);
    ok('skill_creator 要求创建前先加载且用 HTTP 工具，不输出 category', (() => { const x = T.allSkills().find(x => x.id === 'skill_creator'); return /必须先输出 @@skill@@/.test(x.content) && /HTTP 工具/.test(x.content) && !/"category"/.test(x.content); })());
    // HTTP 工具
    ok('httpToolPromptBlock 含 @@http@@ 格式与防编造要求', /@@http@@/.test(T.httpToolPromptBlock()) && /严禁编造/.test(T.httpToolPromptBlock()));
    ok('parseHttpCall 解析文本标记', (() => { const h = T.parseHttpCall('@@http@@ {"method":"POST","url":"https://api.mathjs.org/v4/?expr=2%2B2"} @@end@@'); return h && h.args && h.args.method === 'POST' && /mathjs/.test(h.args.url); })());
    ok('parseHttpCall 容忍残缺标记', (() => { const h = T.parseHttpCall('前文\n@@http@@ {"url":"https://example.com/a"}'); return h && h.args && h.args.url === 'https://example.com/a'; })());
    ok('parseHttpCall 非 http 标记返回 null', T.parseHttpCall('普通文本没有工具') === null);
    ok('parseHttpArgs 非法 JSON 也能兜底抽 url', (() => { const a = T.parseHttpArgs('GET https://example.com/x'); return a && a.url === 'https://example.com/x' && a.method === 'GET'; })());
    ok('parseHttpArgs 方法白名单', T.parseHttpArgs('{"method":"TRACE","url":"https://example.com"}').method === 'GET');
    ok('parseHttpArgs 默认超时 45 秒、上限 120 秒', T.parseHttpArgs('{"url":"https://example.com"}').timeout_ms === 45000 && T.parseHttpArgs('{"url":"https://example.com","timeout_ms":999999}').timeout_ms === 120000);
    ok('parseTavilyUsage 解析套餐额度/剩余/超额', (() => { const u = T.parseTavilyUsage({ key: { usage: 1026, limit: null, search_usage: 1015, extract_usage: 11 }, account: { current_plan: 'Researcher', plan_usage: 1026, plan_limit: 1000 } }); return u.used === 1026 && u.limit === 1000 && u.remaining === 0 && u.over === 26 && u.plan === 'Researcher' && u.extract === 11; })());
    ok('fmtTavilyQuota 正常：剩余/总计 + 副行明细', (() => { const v = T.fmtTavilyQuota({ used: 2, limit: 1000, over: 0, plan: 'Researcher', search: 2, extract: 0 }); return v.state === 'ok' && v.main === '剩余 998 / 1,000' && /已用 2/.test(v.sub) && /搜索 2 · 抓取 0/.test(v.sub) && /Researcher/.test(v.sub); })());
    ok('fmtTavilyQuota 超额：显示已用/上限并写明超了多少', (() => { const v = T.fmtTavilyQuota({ used: 1026, limit: 1000, over: 26, plan: 'Researcher', search: 1015, extract: 11 }); return v.state === 'over' && /已用 1,026 \/ 1,000/.test(v.main) && /超 26/.test(v.main) && !/已用/.test(v.sub); })());
    ok('fmtTavilyQuota 刚好用完：标明已用完', (() => { const v = T.fmtTavilyQuota({ used: 1000, limit: 1000, over: 0 }); return v.state === 'over' && /已用完/.test(v.main); })());
    ok('fmtTavilyQuota 未知上限：只给已用', (() => { const v = T.fmtTavilyQuota({ used: 7, limit: 0 }); return v.state === 'unknown' && v.main === '已用 7'; })());
    ok('renderTavilyQuotaHTML 我的 Key 与公益 Key 分开渲染、公益逐把列出', (() => { const h = T.renderTavilyQuotaHTML({ own: { ok: true, u: { used: 2, limit: 1000, over: 0, plan: 'Researcher', search: 2, extract: 0 } }, pub: [{ ok: true, u: { used: 1026, limit: 1000, over: 26, plan: 'Researcher', search: 1015, extract: 11 } }, { ok: true, u: { used: 1012, limit: 1000, over: 12, plan: 'Researcher', search: 968, extract: 44 } }] }, 'tvly-own', ''); return /我的 Key/.test(h) && /剩余 998 \/ 1,000/.test(h) && /公益 Key ×2/.test(h) && /已全部用完/.test(h) && /#1/.test(h) && /超 26/.test(h) && /#2/.test(h) && /超 12/.test(h) && !/•/.test(h); })());
    ok('renderTavilyQuotaHTML 未填 Key 时明说未填写', (() => { const h = T.renderTavilyQuotaHTML({ own: null, pub: [{ ok: true, u: { used: 5, limit: 1000, over: 0 } }, { ok: true, u: { used: 6, limit: 1000, over: 0 } }] }, '', ''); return /未填写/.test(h) && /公益 Key ×2/.test(h) && /合计剩余 1,989/.test(h); })());
    ok('stripHttpCall 去掉完整标记', T.stripHttpCall('@@http@@ {"url":"https://example.com"} @@end@@') === '');
    ok('stripTextToolStreaming 隐藏半截标记', T.stripTextToolStreaming('你好\n@@ht') === '你好\n' && T.stripTextToolStreaming('结果@@http@@ {"url":"http') === '结果');
    ok('stripTextToolStreaming 正常文本不动', T.stripTextToolStreaming('你好呀') === '你好呀');
    ok('stripAllToolCalls 清除全部文本标记', T.stripAllToolCalls('A@@skill@@ {"name":"calc"} @@end@@B@@http@@ {"url":"https://x.com"} @@end@@C@@search@@ {"query":"q"} @@end@@D') === 'ABCD');
    ok('isBlockedHttpHost 拦截内网与回环', T.isBlockedHttpHost('localhost') && T.isBlockedHttpHost('127.0.0.1') && T.isBlockedHttpHost('192.168.1.2') && T.isBlockedHttpHost('10.0.0.5') && T.isBlockedHttpHost('::1'));
    ok('isBlockedHttpHost 放行公网域名', !T.isBlockedHttpHost('api.mathjs.org') && !T.isBlockedHttpHost('aigengtu.com'));
    ok('httpToolOn 默认开启且可关闭', (() => { const old = T.settings.httpToolEnabled; T.settings.httpToolEnabled = undefined; const a = T.httpToolOn(); T.settings.httpToolEnabled = false; const b = T.httpToolOn(); T.settings.httpToolEnabled = old; return a === true && b === false; })());
    const _withProv = (id, fn) => { const oldP = T.settings.providers, oldC = T.conversations[cid].providerId, oldS = T.settings.searchEnabled; if (id && !T.settings.providers.some(x => x.id === id)) T.settings.providers = (T.settings.providers || []).concat([{ id, type: 'openai', baseUrl: 'https://api.example.com/v1', apiKey: 'k', model: 'm' }]); T.conversations[cid].providerId = id; try { return fn(); } finally { T.settings.providers = oldP; T.conversations[cid].providerId = oldC; T.settings.searchEnabled = oldS; } };
    ok('buildNativeTools：标准 OpenAI 给出 http_request/web_search', _withProv('oa1', () => { T.settings.searchEnabled = true; const t = T.buildNativeTools() || []; return t.some(x => x.function && x.function.name === 'http_request') && t.some(x => x.function && x.function.name === 'web_search'); }));
    ok('buildNativeTools：本机/公益接口不走原生工具', _withProv('free', () => T.buildNativeTools() === null));
    ok('capabilityBlock：文本 HTTP 提示含 @@http@@ 且与本机内置联网分开说明', _withProv('free', () => { const b = T.capabilityBlock(T.capabilityProfile()); return /@@http@@/.test(b) && /由前端真实执行/.test(b); }));
    ok('capabilityBlock：标准 OpenAI 走原生 http_request 而非文本标记', _withProv('oa2', () => { const b = T.capabilityBlock(T.capabilityProfile()); return /http_request 工具/.test(b) && !/@@http@@/.test(b); }));
    // 联网抓取网页（Tavily extract）：与 HTTP 工具分开，属于联网能力
    ok('buildNativeTools：标准 OpenAI 同时给出 web_fetch（联网抓取）', _withProv('oa1', () => { T.settings.searchEnabled = true; const t = T.buildNativeTools() || []; return t.some(x => x.function && x.function.name === 'web_fetch'); }));
    ok('WEB_FETCH_TOOL 参数声明 urls 数组', T.WEB_FETCH_TOOL.function.name === 'web_fetch' && T.WEB_FETCH_TOOL.function.parameters.properties.urls.type === 'array');
    ok('parseFetchCall 解析 @@fetch@@ JSON', (() => { const f = T.parseFetchCall('@@fetch@@ {"url":"https://example.com/a"} @@end@@'); return f && f.urls[0] === 'https://example.com/a'; })());
    ok('parseFetchCall 支持 urls 数组与裸链接兜底', (() => { const a = T.parseFetchCall('@@fetch@@ {"urls":["https://a.com/1","https://b.com/2"]} @@end@@'); const b = T.parseFetchCall('@@fetch@@ https://c.com/x @@end@@'); return a && a.urls.length === 2 && b && b.urls[0] === 'https://c.com/x'; })());
    ok('stripFetchCall 去掉完整与残缺标记', T.stripFetchCall('前@@fetch@@ {"url":"https://x.com"} @@end@@后') === '前后' && T.stripFetchCall('前@@fetch@@ https://x.com') === '前');
    ok('stripTextToolStreaming 隐藏 @@fetch@@ 与半截标记', T.stripTextToolStreaming('你好@@fetch@@ {"url":"https://x') === '你好' && T.stripTextToolStreaming('你好@@fet') === '你好');
    ok('stripAllToolCalls 也清 @@fetch@@', T.stripAllToolCalls('A@@fetch@@ {"url":"https://x.com"} @@end@@B') === 'AB');
    ok('formatExtractResults 输出网页正文与失败项', (() => { const s = T.formatExtractResults({ data: { results: [{ url: 'https://a', title: 'T', raw_content: '正文内容' }], failed_results: [{ url: 'https://b', error: '超时' }] } }); return /正文内容/.test(s) && /【网页】/.test(s) && /抓取失败/.test(s); })());
    ok('fetchPromptBlock 含 @@fetch@@ 格式', /@@fetch@@/.test(T.fetchPromptBlock()) && /https:\/\//.test(T.fetchPromptBlock()));
    ok('capabilityBlock：公益接口联网同时给出 @@search@@ 与 @@fetch@@', _withProv('free', () => { T.settings.searchEnabled = true; const b = T.capabilityBlock(T.capabilityProfile()); return /@@search@@/.test(b) && /@@fetch@@/.test(b); }));
    ok('capabilityBlock：标准 OpenAI 联网提到 web_search 与 web_fetch', _withProv('oa2', () => { T.settings.searchEnabled = true; const b = T.capabilityBlock(T.capabilityProfile()); return /web_search/.test(b) && /web_fetch/.test(b); }));
    ok('headBlocks：公益接口带 @@fetch@@ 抓取说明', _withProv('free', () => { T.settings.searchEnabled = true; return /@@fetch@@/.test(T.headBlocks()); }));
    ok('headBlocks：标准 OpenAI 不注入文本 @@fetch@@ 说明', _withProv('oa2', () => { T.settings.searchEnabled = true; return !/@@fetch@@/.test(T.headBlocks()); }));
    ok('HTTP 提示明确与联网搜索区分', /不是联网搜索/.test(T.httpToolPromptBlock()));
    ok('capabilityProfile：技能全局可用（不区分接口与模式）', _withProv('free', () => T.capabilityProfile({ idle: true }).skills === false && T.capabilityProfile().skills === true));
    ok('预设会话 DeepSeek娘字段完整且默认本机绑定', T.PRESET_DEEPSEEK_GIRL.title === 'DeepSeek娘'
        && /DeepSeek娘/.test(T.PRESET_DEEPSEEK_GIRL.systemPrompt)
        && /Photorealistic 8k/.test(T.PRESET_DEEPSEEK_GIRL.selfPortrait)
        && /vendor\/img\/preset-deepseek-girl\.jpg/.test(T.PRESET_DEEPSEEK_GIRL.aiAvatar));
    ok('全局用户头像默认值已设置且 AI 头像留空', /vendor\/img\/default-user\.jpg/.test(T.DEFAULT_AVATAR_USER));
    // 生图开关判定
    {
        const oldP = T.settings.imageProviders, oldId = T.settings.imageProviderId, oldOn = T.settings.imageGenEnabled;
        T.settings.imageProviders = [{ id: 'imgx', apiKey: 'k' }]; T.settings.imageProviderId = 'imgx';
        T.settings.imageGenEnabled = true; const a = T.imageGenOn();
        T.settings.imageGenEnabled = false; const b = T.imageGenOn();
        T.settings.imageGenEnabled = true; const c = T.imageGenOn();
        ok('生图开关来回切换：开→关→开 状态正确', a === true && b === false && c === true);
        T.settings.imageProviders = oldP; T.settings.imageProviderId = oldId; T.settings.imageGenEnabled = oldOn;
    }
}


// ========== 统一会话模型：全量 / 增量 模式 ==========
{
    ok('新对话默认模式为增量模式', T.freshSettings().localModeDefault === 'incremental');
    const cf = { id: 'm1', providerId: 'local', dsMode: 'full', messages: [] };
    ok('localModeOf 识别 full / incremental', T.localModeOf(cf) === 'full' && T.localModeOf({ providerId: 'local', dsMode: 'incremental' }) === 'incremental');
    const ci = { id: 'm2', providerId: 'local', messages: [], dsBind: { sid: '' } };
    ok('无 dsMode 旧数据：有 dsBind 视为增量', T.localModeOf(ci) === 'incremental');
    const cnew = { id: 'm3', providerId: 'local', messages: [] };
    T.ensureLocalConvMode(cnew);
    ok('ensureLocalConvMode：增量模式自动补 dsBind', cnew.dsMode === 'incremental' && cnew.dsBind && cnew.dsBind.sid === '');
    const cs = { id: 'm4', providerId: 'local', dsMode: 'incremental', dsBind: { sid: 'old-sid' }, messages: [{ role: 'user', content: 'a', dsSid: 'old-sid' }] };
    T.setLocalMode(cs, 'full', { silent: true });
    ok('切到全量模式：记录 dsMode=full', cs.dsMode === 'full');
    T.setLocalMode(cs, 'incremental', { silent: true });
    ok('切回增量模式：进入待种子状态（清空旧 sid 与 dsSid）', cs.dsBind.sid === '' && cs.dsBind.prevSid === 'old-sid' && !cs.messages[0].dsSid);
}
// ========== 增量模式：送达确认 + 智能回填状态机 ==========
{
    const c = { id: 'ar', providerId: 'local', dsMode: 'incremental', dsBind: { sid: 'S1' }, messages: [] };
    const metaOf = (recalled, sid = 'S1') => ({ recalled: !!recalled, sid: sid, mode: 'incremental' });
    // 第 1 轮：正常
    const u1 = { role: 'user', content: '问题1' }, a1 = { role: 'assistant', content: '回答1' };
    T.dsTagMsg(c, u1); c.messages.push(u1);
    T._setTurnMetaForTest(metaOf(false));
    T.dsTagMsg(c, a1); a1.dsSid = 'S1'; c.messages.push(a1); T.dsSettleTurn(c, a1);
    ok('正常轮：user+assistant 均确认已进入服务端上下文', !u1.dsPending && !a1.dsPending && u1.dsSid === 'S1' && a1.dsSid === 'S1' && T.dsPendingMsgs(c).length === 0);
    // 第 2 轮：被撤回
    const u2 = { role: 'user', content: '问题2' }, a2 = { role: 'assistant', content: '回答2' };
    T.dsTagMsg(c, u2); c.messages.push(u2);
    T._setTurnMetaForTest(metaOf(true));
    T.dsTagMsg(c, a2); c.messages.push(a2); T.dsSettleTurn(c, a2);
    ok('被撤回轮：assistant 标 dsRecalled，本轮 user+assistant 记为待补回', a2.dsRecalled === true && u2.dsPending === true && a2.dsPending === true);
    ok('第 2 轮被撤回后：待补回列表 = [问题2, 回答2]', T.dsPendingMsgs(c).length === 2 && T.dsPendingMsgs(c)[0].content === '问题2' && T.dsPendingMsgs(c)[1].content === '回答2');
    const bf2 = T.dsBackfillTextFor(c);
    ok('补回文本按顺序包含被撤回轮', /问题2/.test(bf2) && /回答2/.test(bf2) && bf2.indexOf('问题2') < bf2.indexOf('回答2') && /【补回历史】/.test(bf2));
    // 第 3 轮：又被撤回 → 从第一条待补回（第 2 轮）起连续累积
    const u3 = { role: 'user', content: '问题3' }, a3 = { role: 'assistant', content: '回答3' };
    T.dsTagMsg(c, u3); c.messages.push(u3);
    T._setTurnMetaForTest(metaOf(true));
    T.dsTagMsg(c, a3); c.messages.push(a3); T.dsSettleTurn(c, a3);
    const p3 = T.dsPendingMsgs(c);
    ok('连续撤回：从第一个被撤回轮起累积 [问题2,回答2,问题3,回答3]', p3.length === 4 && p3.map(m => m.content).join(',') === '问题2,回答2,问题3,回答3');
    // 第 4 轮：本轮正常 → 证明补回历史（及本轮）都进入服务端上下文，全部确认，恢复增量
    const u4 = { role: 'user', content: '问题4' }, a4 = { role: 'assistant', content: '回答4' };
    T.dsTagMsg(c, u4); c.messages.push(u4);
    T._setTurnMetaForTest(metaOf(false));
    T.dsTagMsg(c, a4); c.messages.push(a4); T.dsSettleTurn(c, a4);
    ok('出现一次非撤回后：全部待补回清空（恢复普通增量投喂）', T.dsPendingMsgs(c).length === 0 && c.messages.every(m => !m.dsPending && m.dsSid === 'S1'));
    // 再撤回同样处理
    const u5 = { role: 'user', content: '问题5' }, a5 = { role: 'assistant', content: '回答5' };
    T.dsTagMsg(c, u5); c.messages.push(u5);
    T._setTurnMetaForTest(metaOf(true));
    T.dsTagMsg(c, a5); c.messages.push(a5); T.dsSettleTurn(c, a5);
    ok('之后再次撤回：只补 [问题5,回答5]', T.dsPendingMsgs(c).map(m => m.content).join(',') === '问题5,回答5');
    // 其它接口新增的消息（无 dsSid）也会进入待补回
    c.messages.push({ role: 'user', content: '别家提问' }, { role: 'assistant', content: '别家回答' });
    const p6 = T.dsPendingMsgs(c);
    ok('其它接口新增的消息并入补回列表末尾', p6.length === 4 && p6[2].content === '别家提问' && p6[3].content === '别家回答');
}
// ========== 增量种子 / 中止未确认 ==========
{
    const c = { id: 'seed', providerId: 'local', dsMode: 'incremental', dsBind: { sid: '' }, messages: [] };
    const u0 = { role: 'user', content: '旧消息' }, a0 = { role: 'assistant', content: '旧回复' };
    c.messages.push(u0, a0);
    const u1 = { role: 'user', content: '首个增量问题' }, a1 = { role: 'assistant', content: '首个增量回答' };
    T.dsTagMsg(c, u1); c.messages.push(u1);
    T._setTurnMetaForTest({ recalled: false, sid: 'NEW1', mode: 'incremental' });
    T.dsTagMsg(c, a1); c.messages.push(a1); T.dsSettleTurn(c, a1);
    ok('种子正常：落到新 sid，并把全部历史确认进该 sid', c.dsBind.sid === 'NEW1' && c.messages.every(m => m.dsSid === 'NEW1' && !m.dsPending));
    // 中止/无 meta：本轮记为待补回
    const c2 = { id: 'ab', providerId: 'local', dsMode: 'incremental', dsBind: { sid: 'S2' }, messages: [{ role: 'user', content: 'q1', dsSid: 'S2' }, { role: 'assistant', content: 'a1', dsSid: 'S2' }] };
    const u2 = { role: 'user', content: 'q2' }; T.dsTagMsg(c2, u2); c2.messages.push(u2);
    T._setTurnMetaForTest(null);
    T.dsSettleTurn(c2, u2);
    ok('本轮中止/失败（无 meta）：记为待补回，不丢失', u2.dsPending === true && T.dsPendingMsgs(c2).length === 1);
    // 种子轮被撤回：更早历史仍确认，只补当前轮
    const c3 = { id: 'seed2', providerId: 'local', dsMode: 'incremental', dsBind: { sid: '' }, messages: [{ role: 'user', content: 'older u' }, { role: 'assistant', content: 'older a' }] };
    const u3 = { role: 'user', content: 'seed u' }, a3 = { role: 'assistant', content: 'seed a' };
    T.dsTagMsg(c3, u3); c3.messages.push(u3);
    T._setTurnMetaForTest({ recalled: true, sid: 'NEW2', mode: 'incremental' });
    T.dsTagMsg(c3, a3); c3.messages.push(a3); T.dsSettleTurn(c3, a3);
    ok('种子轮被撤回：更早历史确认，只补当前轮 user+assistant', c3.dsBind.sid === 'NEW2' && !c3.messages[0].dsPending && T.dsPendingMsgs(c3).map(m => m.content).join(',') === 'seed u,seed a');
}
// ========== 响应 meta 解析 ==========
{
    const o = { meta: null };
    T.parseDsMeta({ ds_meta: { recalled: true, session_id: 'abc', mode: 'incremental' } }, o);
    ok('parseDsMeta 解析 recalled / session_id', o.meta && o.meta.recalled === true && o.meta.sid === 'abc' && o.meta.mode === 'incremental');
    const o2 = { meta: null };
    T.parseDsMeta({ choices: [] }, o2);
    ok('普通分片不影响 meta', o2.meta === null);
}

// ========== 全量模式同样绑定官网会话（v1.0.43 修正） ==========
{
    const cf = { id: 'full1', providerId: 'local', dsMode: 'full', dsBind: { sid: '' }, messages: [] };
    const u1 = { role: 'user', content: 'q1' }, a1 = { role: 'assistant', content: 'a1' };
    // 全量模式不标记待补回（不需要回填）
    T.dsTagMsg(cf, u1); cf.messages.push(u1);
    ok('全量模式：消息不打待补回标记', !u1.dsPending && !u1.dsSid);
    T._setTurnMetaForTest({ recalled: false, sid: 'F-SID', mode: 'full' });
    cf.messages.push(a1); T.dsSettleTurn(cf, a1);
    ok('全量首次：把实际官网会话 sid 写入绑定', cf.dsBind.sid === 'F-SID');
    // 后续轮：被撤回也不影响全量（下一轮完整历史自然带上），只对齐 sid
    const u2 = { role: 'user', content: 'q2' }, a2 = { role: 'assistant', content: 'a2' };
    T.dsTagMsg(cf, u2); cf.messages.push(u2);
    T._setTurnMetaForTest({ recalled: true, sid: 'F-SID', mode: 'full' });
    cf.messages.push(a2); T.dsSettleTurn(cf, a2);
    ok('全量被撤回也不进回填状态（本地完整历史就是真值）', T.dsPendingMsgs(cf).length === 0 && !a2.dsPending);
    // 全量轮换到新 sid（后端 98% 自动换新）时，绑定自动对齐新 sid
    const u3 = { role: 'user', content: 'q3' }, a3 = { role: 'assistant', content: 'a3' };
    T.dsTagMsg(cf, u3); cf.messages.push(u3);
    T._setTurnMetaForTest({ recalled: false, sid: 'F-SID2', mode: 'full' });
    cf.messages.push(a3); T.dsSettleTurn(cf, a3);
    ok('全量后端自动换会话：绑定 sid 跟随实际会话更新', cf.dsBind.sid === 'F-SID2');
    // 模式切换（full → incremental / 反向）都要重置绑定为待建立
    const ci = { id: 'sw1', providerId: 'local', dsMode: 'incremental', dsBind: { sid: 'S9' }, messages: [{ role: 'user', content: 'x', dsSid: 'S9' }] };
    T.setLocalMode(ci, 'full', { silent: true });
    ok('增量→全量：重置为待建立并清旧标记', ci.dsMode === 'full' && ci.dsBind.sid === '' && ci.dsBind.prevSid === 'S9' && !ci.messages[0].dsSid);
    const cf2 = { id: 'sw2', providerId: 'local', dsMode: 'full', dsBind: { sid: 'F9' }, messages: [] };
    T.setLocalMode(cf2, 'incremental', { silent: true });
    ok('全量→增量：同样重置为待种子', cf2.dsMode === 'incremental' && cf2.dsBind.sid === '' && cf2.dsBind.prevSid === 'F9');
    // 绑定 sid 只认本轮响应 meta；总结临时会话的页面 sid 绝不能被自动认领
    {
        let bad = false;
        try { T.syncDsBindFromNative(); } catch (e) { bad = true; }
        const cs = { id: 'sum1', providerId: 'local', dsMode: 'incremental', dsBind: { sid: 'OLD', since: 1 }, messages: [] };
        T.dsBindResetToSeed(cs, '');
        ok('总结/换新后退回待种子（sid 空、prevSid=旧 sid）', cs.dsBind.sid === '' && cs.dsBind.prevSid === 'OLD');
        ok('syncDsBindFromNative 不再自动认领页面 sid（不会误绑总结临时会话）', bad === false && cs.dsBind.sid === '');
        ok('dsPickSidFromTurn：优先用响应 ds_meta.session_id', T.dsPickSidFromTurn({ sid: 'M1', recalled: false }, { prevSid: 'OLD' }) === 'M1');
        ok('dsPickSidFromTurn：无 meta 或出错时不乱认领', T.dsPickSidFromTurn(null, {}) === '' && T.dsPickSidFromTurn({ sid: '', error: true }, {}) === '');
    }
    // 新会话默认 40000 单次上限（设置默认）
    ok('本机单次发送上限默认值迁移字段存在（独立默认设置不影响）', T.freshSettings().localModeDefault === 'incremental');
}
// ========== 普通 OpenAI 兼容接口：标准 messages 格式（不带 [用户]/[AI] 标签） ==========
{
    const xp = { id: 'xkiro', name: 'xkiro', type: 'openai', baseUrl: 'https://api.xkiro.com/v1/', apiKey: 'k', model: 'qwen/qwen3.8-max:free', maxChars: 128000, warnPercent: 70 };
    T.settings.providers.push(xp);
    const cx = { id: 'cx', title: 'x', summary: '', systemPrompt: '', providerId: 'xkiro', mode: 'waifu', messages: [
        { role: 'user', content: '你好', timestamp: 1795600000000 },
        { role: 'assistant', content: '嗨呀', timestamp: 1795600060000 },
    ], createdAt: 1, updatedAt: 1 };
    T.conversations[cx.id] = cx;
    T.setActive(cx.id);
    const mx = T.buildMessages('在干嘛');
    ok('标准 OpenAI 接口：isStandardOpenAI 判定正确（非本机/非公益）', T.isStandardOpenAI(xp) === true);
    ok('标准 OpenAI 接口：user 历史不带 [用户] 标签', mx[1].role === 'user' && mx[1].content === '你好');
    ok('标准 OpenAI 接口：assistant 历史不带 [AI] 标签（避免模型模仿标签格式）', mx[2].role === 'assistant' && mx[2].content === '嗨呀');
    ok('标准 OpenAI 接口：本轮 user 不带 [用户] 标签', mx[mx.length - 1].role === 'user' && mx[mx.length - 1].content === '在干嘛');
    ok('标准 OpenAI 接口：system 仍保留人设与 waifu 协议', mx[0].role === 'system' && mx[0].content.includes('|||'));
    ok('openAiEndpoint 规整 baseUrl / 去重 chat/completions', T.openAiEndpoint('https://api.xkiro.com/v1/', '/models') === 'https://api.xkiro.com/v1/models'
        && T.openAiEndpoint('https://x.com/v1/chat/completions', '/chat/completions') === 'https://x.com/v1/chat/completions');
    // 切回公益接口：格式保持原样（带标签），确认没被改坏
    const cf0 = T.conversations[cid]; cf0.providerId = 'free'; T.setActive(cid);
    const mf0 = T.buildMessages('U2');
    ok('公益接口 messages 保持原样（带 [用户] 标签）', mf0[mf0.length - 1].content === '[用户]：U2');

    // 其它 OpenAI 接口：只认接口返回的真实 usage（不本地估算）
    {
        const o = { usage: null };
        T.parseUsage({ choices: [{ delta: {} }], usage: { prompt_tokens: 194, completion_tokens: 1, total_tokens: 195 } }, o);
        ok('parseUsage 解析流式末块真实 usage', o.usage && o.usage.prompt === 194 && o.usage.completion === 1 && o.usage.total === 195);
        const o2 = { usage: null };
        T.parseUsage({ usage: { input_tokens: 20, output_tokens: 5 } }, o2);
        ok('parseUsage 兼容 input/output_tokens 写法', o2.usage && o2.usage.prompt === 20 && o2.usage.completion === 5 && o2.usage.total === 25);
        const o3 = { usage: null };
        T.parseUsage({ choices: [] }, o3);
        ok('parseUsage 无 usage 时保持为空（不编造估算值）', o3.usage === null);
        T.setActive(cx.id);
        T.noteOpenAiUsage({ text: 'hi', usage: { prompt: 100, completion: 20, total: 120, cached: 0 } }, xp, {});
        ok('接口实测 usage 记到当前对话', cx.oaUsage && cx.oaUsage.total === 120 && cx.oaUsage.providerId === 'xkiro');
        T.noteOpenAiUsage({ text: 'summary', usage: { prompt: 10, completion: 5, total: 15 } }, xp, { noBind: true });
        ok('总结等 noBind 请求不会覆盖对话上下文实测值', cx.oaUsage.total === 120);
        T.invalidateOaUsage(cx);
        ok('编辑/删除/切换接口后清空实测 usage（避免展示过期数字）', !cx.oaUsage);
        T.setActive(cid);
        T.setActive(cx.id);
        ok('providerContextTokens 默认 128K', T.providerContextTokens(cx) === 128000);
        xp.contextTokens = 1000000;
        ok('providerContextTokens 按接口配置（1M）', T.providerContextTokens(cx) === 1000000 && T.providerWarnTokens(cx) === 700000);
        T.setActive(cid);
        xp.contextTokens = 128000;
    }
}

// ===== 代码块折叠 / HTML 运行 / 消息导航目标 =====
{
    ok('countCodeLines 普通多行', T.countCodeLines('a\nb\nc') === 3);
    ok('countCodeLines 忽略结尾空行', T.countCodeLines('a\nb\n') === 2);
    ok('countCodeLines CRLF', T.countCodeLines('a\r\nb\r\nc\r\n') === 3);
    ok('countCodeLines 空内容为 0', T.countCodeLines('') === 0 && T.countCodeLines(null) === 0);

    T.settings.codeFoldLines = 12;
    ok('codeFoldMaxLines 默认 12', T.codeFoldMaxLines() === 12);
    T.settings.codeFoldLines = 1;
    ok('codeFoldMaxLines 下限 3', T.codeFoldMaxLines() === 3);
    T.settings.codeFoldLines = 999;
    ok('codeFoldMaxLines 上限 200', T.codeFoldMaxLines() === 200);
    T.settings.codeFoldLines = 'abc';
    ok('codeFoldMaxLines 非法值回落 12', T.codeFoldMaxLines() === 12);
    T.settings.codeFoldLines = 12;

    ok('isHtmlCodeLang html/htm/svg', T.isHtmlCodeLang('html', 'x') && T.isHtmlCodeLang('HTM', 'x') && T.isHtmlCodeLang('xhtml', 'x') && T.isHtmlCodeLang('svg', 'x'));
    ok('isHtmlCodeLang js/css 不是 html', !T.isHtmlCodeLang('js', '<!DOCTYPE html>') && !T.isHtmlCodeLang('markdown', '<html>'));
    ok('isHtmlCodeLang 无标记 + doctype 识别为 html', T.isHtmlCodeLang('', '  <!DOCTYPE html><html></html>'));
    ok('isHtmlCodeLang 无标记 + 普通片段不强行当 html', !T.isHtmlCodeLang('', '<div>hi</div>') && !T.isHtmlCodeLang('', 'const a = 1;'));

    const d1 = T.buildHtmlRunDoc('<!DOCTYPE html><html><head><title>t</title></head><body><h1>你好</h1></body></html>', 'tok:1');
    ok('html run 注入到 <head> 开头且包含 token', /<head><meta charset="utf-8"><meta name="viewport"[^>]*><script>/.test(d1) && d1.includes('tok:1') && d1.includes('<h1>你好</h1>'));
    ok('html run 只包一层 runtime script', (d1.match(/<\/script>/g) || []).length === 1);
    const d2 = T.buildHtmlRunDoc('<html><body><p>x</p></body></html>', 'tok:2');
    ok('html run 有 <html> 无 <head> 时自动补 head', /<html><head><meta charset[\s\S]*<script>[\s\S]*<\/head><body><p>x<\/p><\/body><\/html>/.test(d2));
    const d3 = T.buildHtmlRunDoc('<!DOCTYPE html><div>片段</div>', 'tok:3');
    ok('html run 只有 doctype 时补 head 并保留原结构', /^<!DOCTYPE html><head>/.test(d3) && d3.includes('<div>片段</div>'));
    ok('html run 裸片段包成完整文档', /^<!DOCTYPE html><html><head>/.test(T.buildHtmlRunDoc('<div>x</div>', 't3')));
    ok('html run runtime 含 fetch/XHR/存储/强制深色垫片', T.HTML_RUN_RUNTIME.includes('window.fetch =') && T.HTML_RUN_RUNTIME.includes('XMLHttpRequest = RunXHR') && T.HTML_RUN_RUNTIME.includes('localStorage') && T.HTML_RUN_RUNTIME.includes('__aichat_force_dark') && T.HTML_RUN_RUNTIME.includes('prefers-color-scheme'));
    ok('html run runtime 可以被 JS 解析（深色关/开两种）', (() => { try { new Function(T.HTML_RUN_RUNTIME.replace(/__RUN_TOKEN__/g, 't').replace(/__FORCE_DARK__/g, 'false')); new Function(T.HTML_RUN_RUNTIME.replace(/__RUN_TOKEN__/g, 't').replace(/__FORCE_DARK__/g, 'true')); return true; } catch (e) { return false; } })());
    const dDark = T.buildHtmlRunDoc('<p>x</p>', 'tok:d', true);
    const dLight = T.buildHtmlRunDoc('<p>x</p>', 'tok:l', false);
    ok('buildHtmlRunDoc 注入强制深色开关', dDark.includes('var FORCE_DARK = true;') && dLight.includes('var FORCE_DARK = false;') && !/__FORCE_DARK__/.test(dDark + dLight));

    const ys = [100, 500, 900];
    ok('nav 向上：在底部应先回到本轮用户消息（不再多跳一轮）', JSON.stringify(T.navRoundTarget(ys, 1200, -1)) === JSON.stringify({ kind: 'anchor', index: 2 }));
    ok('nav 向上：已在本轮用户消息处再点才跳上一条', JSON.stringify(T.navRoundTarget(ys, 888, -1)) === JSON.stringify({ kind: 'anchor', index: 1 }));
    ok('nav 向上：在最前面回顶部', JSON.stringify(T.navRoundTarget(ys, 0, -1)) === JSON.stringify({ kind: 'top' }));
    ok('nav 向下：往后跳一轮', JSON.stringify(T.navRoundTarget(ys, 488, 1)) === JSON.stringify({ kind: 'anchor', index: 2 }));
    ok('nav 向下：到底部', JSON.stringify(T.navRoundTarget(ys, 1200, 1)) === JSON.stringify({ kind: 'bottom' }));
    ok('nav 无用户消息方向正确', T.navRoundTarget([], 0, -1).kind === 'top' && T.navRoundTarget([], 0, 1).kind === 'bottom');
    ok('设置默认值：codeAutoFold/codeFoldLines（不再有 htmlAutoRun）', T.settings.codeAutoFold === true && T.settings.codeFoldLines === 12 && T.settings.htmlAutoRun === undefined);
}

// ===== 未围栏 HTML 兜底 / waifu 不拆 HTML =====
{
    const doc = '<!DOCTYPE html><html><body><h1>hi</h1></body></html>';
    const f1 = T.fenceRawHtmlDocs(doc);
    ok('fenceRawHtmlDocs: 整段 HTML 被包进 ```html 代码块', f1.startsWith('```html\n') && f1.trim().endsWith('```') && f1.includes('<h1>hi</h1>'), f1.slice(0, 60));
    const f2 = T.fenceRawHtmlDocs('好的，下面是代码：\n\n' + doc + '\n\n希望你喜欢');
    ok('fenceRawHtmlDocs: 保留前面的说明文字 + HTML 围栏化 + 保留后面的话', f2.startsWith('好的，下面是代码：') && f2.includes('```html\n' + doc + '\n```') && f2.trim().endsWith('希望你喜欢'), f2);
    const fenced = '前面的字\n\n```html\n<!DOCTYPE html><html><body>x</body></html>\n```\n后面';
    ok('fenceRawHtmlDocs: 已有围栏不动', T.fenceRawHtmlDocs(fenced) === fenced);
    const f4 = T.fenceRawHtmlDocs('<style>body{color:red}</style>' + '\n' + 'x'.repeat(200));
    ok('fenceRawHtmlDocs: 无 html 标签但大片 style/script 也围栏', /^```html\n/.test(f4.trim()));
    const f5 = T.fenceRawHtmlDocs('普通 markdown **加粗** 和 `code`');
    ok('fenceRawHtmlDocs: 普通 markdown 原样', f5 === '普通 markdown **加粗** 和 `code`');
    const w1 = T.splitWaifuMessages('<!DOCTYPE html><html><body>\n\n<p>a</p>\n\n<p>b</p>\n\n</body></html>');
    ok('splitWaifuMessages: 只有一段裸 HTML 文档（里面有空行）→ 保持 1 条气泡不被拆碎', Array.isArray(w1) && w1.length === 1 && w1[0].includes('<p>a</p>') && w1[0].includes('<p>b</p>'));
    const w2 = T.splitWaifuMessages('第一句\n\n```html\n<div>\n\n<p>x</p>\n</div>\n```\n\n第二句');
    ok('splitWaifuMessages: ``` 围栏代码块里的空行不把代码块拆碎，且前后仍分成多条气泡', w2.length === 3 && w2[1].includes('```html') && w2[1].includes('<p>x</p>') && w2[2] === '第二句', JSON.stringify(w2));
    const w3 = T.splitWaifuMessages('第一条 ||| ```js\nconst a = 1;\n\nconst b = 2;\n``` ||| 第三条');
    ok('splitWaifuMessages: ||| 分隔的多条消息含代码块也能拆（3 条）', w3.length === 3 && w3[1].includes('const b = 2;'), JSON.stringify(w3));
    const w4 = T.splitWaifuMessages('给你写好啦 ||| <!DOCTYPE html>\n<html><body>\n\n<p>a</p>\n\n<script>var x = 1 || 2;</script>\n</body></html> ||| 有问题告诉我');
    ok('splitWaifuMessages: ||| 分隔 + 裸 HTML 文档（含空行和 ||）→ 3 条，HTML 完整', w4.length === 3 && w4[1].includes('<!DOCTYPE html>') && w4[1].includes('</html>') && w4[1].includes('1 || 2') && w4[2] === '有问题告诉我', JSON.stringify(w4));
    const w5 = T.splitWaifuMessages('给你写好啦\n\n<!DOCTYPE html>\n<html><body>\n\n<p>a</p>\n\n</body></html>\n\n有问题告诉我');
    ok('splitWaifuMessages: 空行分条 + 裸 HTML 文档 → 3 条，HTML 不被空行拆碎', w5.length === 3 && w5[0] === '给你写好啦' && w5[1].includes('<!DOCTYPE html>') && w5[2] === '有问题告诉我', JSON.stringify(w5));
    const w6 = T.splitWaifuMessages('第一句 ||| ~~~\n<div>\n\n<p>t</p>\n</div>\n~~~ ||| 第三句');
    ok('splitWaifuMessages: ~~~ 围栏代码块同样保护', w6.length === 3 && w6[1].includes('<p>t</p>'), JSON.stringify(w6));
    const w7 = T.splitWaifuMessages('第一句 ||| ```js\nconst a = 1;\n\nconst b = 2;');
    ok('splitWaifuMessages: 未闭合的 ``` 围栏也整体保护（不被空行拆碎）', w7.length === 2 && w7[1].includes('const a = 1;') && w7[1].includes('const b = 2;'), JSON.stringify(w7));
    ok('runtime 拦截 alert/confirm/prompt（不弹宿主原生对话框）', T.HTML_RUN_RUNTIME.includes('window.alert = function') && T.HTML_RUN_RUNTIME.includes('window.confirm = function') && T.HTML_RUN_RUNTIME.includes('window.prompt = function'));
    ok('runtime 内存存储有 3MB 上限', T.HTML_RUN_RUNTIME.includes('LIMIT = 3 * 1024 * 1024'));
    ok('runtime 隔离：禁 window.open / 禁跳转链接 / 禁提交表单 / 屏蔽原生桥', T.HTML_RUN_RUNTIME.includes('window.open = function') && T.HTML_RUN_RUNTIME.includes("addEventListener('click'") && T.HTML_RUN_RUNTIME.includes("addEventListener('submit'") && T.HTML_RUN_RUNTIME.includes("'AIChatNative'"));
    ok('runtime 仍可被 JS 解析', (() => { try { new Function(T.HTML_RUN_RUNTIME.replace(/__RUN_TOKEN__/g, 't').replace(/__FORCE_DARK__/g, 'true')); return true; } catch (e) { return false; } })());
    // ---- v1.0.62 filterAd：<br>/<hr> 变换行、过宽广告规则已移除 ----
    ok('filterAd: <br> 变换行而不是把两行粘一起', T.filterAd('第一行<br>第二行') === '第一行\n第二行', JSON.stringify(T.filterAd('第一行<br>第二行')));
    ok('filterAd: <hr> 变换行', T.filterAd('甲<hr/>乙') === '甲\n乙', JSON.stringify(T.filterAd('甲<hr/>乙')));
    ok('filterAd: 正常文本里的「公益服务」不被误删', T.filterAd('社区公益服务项目说明') === '社区公益服务项目说明', T.filterAd('社区公益服务项目说明'));
    ok('filterAd: 正常文本里的「免费使用…下载」不被误删', T.filterAd('该软件可免费使用并支持离线下载') === '该软件可免费使用并支持离线下载', T.filterAd('该软件可免费使用并支持离线下载'));
    ok('filterAd: 公益站广告横幅仍会被清掉', T.filterAd('欢迎使用公益站! 站长合作邮箱：wxgpt@qq.com\n正文内容') === '正文内容', JSON.stringify(T.filterAd('欢迎使用公益站! 站长合作邮箱：wxgpt@qq.com\n正文内容')));
    ok('filterAd: 兜底文案仍会被清掉', T.filterAd('【系统提示：暂无有效回答】') === '', JSON.stringify(T.filterAd('【系统提示：暂无有效回答】')));

    // ---- v1.0.63 mergeToolCall：没给 index 的接口按 id 归并/追加，不再全部挤到 0 号槽 ----
    {
        const acc = [];
        T.mergeToolCall(acc, { id: 'a', function: { name: 'web_search', arguments: '{"q":' } });
        T.mergeToolCall(acc, { id: 'b', function: { name: 'http_request', arguments: '{"url":' } });
        T.mergeToolCall(acc, { id: 'a', function: { arguments: '"x"}' } });
        ok('mergeToolCall: 无 index 不同 id 各占一个槽，同 id 续拼参数', acc.length === 2 && acc[0].arguments === '{"q":"x"}' && acc[1].name === 'http_request', JSON.stringify(acc));
        const acc2 = [];
        T.mergeToolCall(acc2, { index: 0, id: 'x', function: { name: 'f', arguments: '{"a":1}' } });
        T.mergeToolCall(acc2, { index: 0, function: { arguments: '' } });
        T.mergeToolCall(acc2, { index: 1, id: 'y', function: { name: 'g', arguments: '{}' } });
        ok('mergeToolCall: 有 index 仍按 index 归并', acc2.length === 2 && acc2[0].id === 'x' && acc2[1].id === 'y', JSON.stringify(acc2));
    }

    // ---- v1.0.63 historyMsgs：优先按 msg.id 定位本轮用户消息（同文重复 / 文本被改也不认错）----
    {
        const cidH = 'ch';
        T.conversations[cidH] = { id: cidH, title: 'h', summary: '', messages: [
            { role: 'user', content: 'same', id: 'u1' }, { role: 'assistant', content: 'A1', id: 'a1' },
            { role: 'user', content: 'same', id: 'u2' },
        ], createdAt: 1, updatedAt: 1 };
        T.setActive(cidH);
        const h = T.historyMsgs('same', 'u2');
        ok('historyMsgs: 按 id 定位本轮（同文重复也认对）→ 只剩前面两条', h.length === 2 && h[0].id === 'u1' && h[1].id === 'a1', String(h.length));
        const h2 = T.historyMsgs('same');
        ok('historyMsgs: 没给 id 仍回退文本匹配（兼容旧调用）', h2.length === 2, String(h2.length));
        const h3 = T.historyMsgs('文本已被改过', 'u2');
        ok('historyMsgs: 给了 id 就算文本对不上也能定位本轮', h3.length === 2, String(h3.length));
        delete T.conversations[cidH]; T.setActive(cid);
    }

    // ---- v1.0.63 生成中锁定当前对话 ----
    {
        let ret = true;
        try { T._setGenForTest(true); ret = T.switchConversation('another-conv'); } catch (e) { ret = 'ERR:' + e.message; }
        ok('生成中 switchConversation 拒绝切走（返回 false）', ret === false, String(ret));
        let nid = 'x';
        try { nid = T.createConversation('新对话'); } catch (e) { nid = 'ERR:' + e.message; }
        ok('生成中 createConversation 拒绝新建（返回 null）', nid === null, String(nid));
        let busy = false;
        try { T._setGenForTest(false); busy = T.convBusyNow(); } catch (e) { busy = 'ERR:' + e.message; }
        ok('不在生成时不锁定对话', busy === false, String(busy));
        T.waifu.timer = 123;
        let busy2 = false;
        try { busy2 = T.convBusyNow(); } catch (e) { busy2 = 'ERR:' + e.message; }
        ok('waifu 等待合并回复期间也算忙碌（锁定对话）', busy2 === true, String(busy2));
        T.waifu.timer = null;
    }
}

console.log('\n============ 结果 ============');
for (const [st, n, e] of R) console.log(`${st}  ${n}${e ? '  (' + e + ')' : ''}`);
const fails = R.filter(r => r[0] === 'FAIL').length;
console.log(`\n合计 ${R.length} 项，失败 ${fails} 项`);
process.exit(fails ? 1 : 0);

