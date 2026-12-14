/* 拾光机 Rewind — application logic
   Desktop: localStorage + optional ?demo=1 preview data.
   Android: all data comes from TMBridge (native SQLite / system services). */
(function () {
  'use strict';

  var D = window.TM_DATA;
  var B = window.TMBridge || null;
  var KEY = 'rewind.ui.v3';
  var $ = function (s, r) { return (r || document).querySelector(s); };
  var $$ = function (s, r) { return Array.prototype.slice.call((r || document).querySelectorAll(s)); };
  var ic = function (n, cls) { return '<svg class="icon ' + (cls || '') + '"><use href="#i-' + n + '"/></svg>'; };
  function esc(s) {
    return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
  }
  function pad(n) { return n < 10 ? '0' + n : String(n); }
  /* 时间戳单位判定：10 位=秒、13 位=毫秒。旧代码用 1e13 当阈值，
     把 13 位毫秒（如 1.76e12）误当秒再 ×1000，年份被算成 58837 年。
     先按单位归一，再校验落在合理挂钟区间；uptimeMillis 脏数据兜底为当前时间。 */
  function safeTs(ts) {
    var now = Date.now(), n = Number(ts);
    if (!isFinite(n) || n <= 0) return now;
    if (n >= 946684800 && n < 10000000000) n *= 1000;   // 10 位秒级 → 毫秒
    if (n < 946684800000 || n > now + 366 * 86400000) return now; // uptimeMillis / 越界脏数据
    return n;
  }
  function fmtTime(ts) { var d = new Date(safeTs(ts)); return pad(d.getHours()) + ':' + pad(d.getMinutes()); }
  function fmtStamp(ts) {
    var d = new Date(safeTs(ts));
    return (d.getMonth() + 1) + '月' + d.getDate() + '日 ' + pad(d.getHours()) + ':' + pad(d.getMinutes());
  }
  function dayKey(ts) { var d = new Date(safeTs(ts)); return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate()); }
  /* 真实时间戳 → 完整日期 + 星期；跨年时日期自带年份，不再重复年份后缀 */
  function dayLabel(ts) {
    var d = new Date(safeTs(ts)), k = dayKey(ts), now = Date.now();
    var dow = ['周日','周一','周二','周三','周四','周五','周六'][d.getDay()];
    var date = (d.getFullYear() !== new Date(now).getFullYear() ? d.getFullYear() + '年' : '') +
      (d.getMonth() + 1) + '月' + d.getDate() + '日';
    var tag = k === dayKey(now) ? '<span class="today-tag">今天</span>'
      : k === dayKey(now - 86400000) ? '<span class="today-tag">昨天</span>' : '';
    return tag + esc(date) + ' <span class="dow">' + esc(dow) + '</span>';
  }
  function hl(text, q) {
    var s = esc(text);
    if (!q) return s;
    try {
      var re = new RegExp('(' + q.replace(/[.*+?^${}()|[\]\\]/g, '\\$&') + ')', 'ig');
      return s.replace(re, '<mark>$1</mark>');
    } catch (e) { return s; }
  }
  function uid(p) { return (p || 'x') + Date.now().toString(36) + Math.random().toString(36).slice(2, 6); }
  function find(arr, id) { for (var j = 0; j < arr.length; j++) if (arr[j].id === id) return arr[j]; return null; }
  /* 任务 / 文件夹不允许重名，重名自动加 (2)(3)… */
  function del(arr, id) { for (var j = 0; j < arr.length; j++) if (arr[j].id === id) { arr.splice(j, 1); return; } }

  /* ------------------------------------------------------------ state */
  var defaults = {};
  D.SETTING_GROUPS.forEach(function (g) {
    g.items.forEach(function (it) { if (it.def !== undefined) defaults[it.key] = it.def; });
  });

  var state = { settings: {}, appRules: {}, whitelist: [], managedApps: [], hiddenApps: [], snippetGroups: [], deletedGroups: [], deletedTags: [] };
  try {
    var cached = JSON.parse(localStorage.getItem(KEY) || '{}');
    state.settings = Object.assign({}, defaults, cached.settings || {});
    state.appRules = cached.appRules || {};
    state.whitelist = cached.whitelist || [];
    state.managedApps = cached.managedApps || [];
    state.hiddenApps = cached.hiddenApps || [];
    state.snippetGroups = cached.snippetGroups || [];
    /* 主页搜索范围开关 */
    state.searchScopes = cached.searchScopes || null;
    /* 功能区排序与折叠区 */
    state.navOrder = cached.navOrder || [];
    state.navFolded = cached.navFolded || [];
  } catch (e) { state.settings = Object.assign({}, defaults); }
  state.navOrder = state.navOrder || [];
  state.navFolded = state.navFolded || [];
  /* 独立备份口令已废弃，加密口令恒等于应用锁 PIN */
  delete state.settings.backupPassword;

  var db = { records: [], snippets: [], clips: [], notifications: [], apps: [], vault: [], bookmarks: [], status: {} };
  var ui = {
    view: 'timeline', q: '', searchOpen: false, multi: false, multiKind: null, selected: {}, detail: null,
    notifyRange: 'all', lastViewKey: 'rw_last_view',
    drawer: false, drawerOpenedAt: 0, swipeClosedAt: 0,
    snipView: 'list', snipGroup: 'all', notifyCat: 'all',
    clipView: 'list', clipGroup: 'all', clipGroupFor: null,
    tlApp: 'all', tlRange: 'all', tlDay: '', tlFold: {}, tlFoldLongPressed: false,
    flash: null, snipSort: false, groupMenu: null, toolMenu: null,
    replay: { id: null, idx: 0, playing: false, speed: 1, timer: null }, replayFull: false,
    lock: null, noteDraft: '', cleanupInfo: '', tagDel: null, detailClearT: 0,
    srcFilter: 'all', cleanupPick: {}, notifyApp: 'all', setPopFor: null,
    chipGlide: {}, navFoldOpen: false, navDrag: null,
    appAddOpen: false, appAddQuery: '', appAddSel: {}, appAddSystem: false, appAddApps: [],
    appMenuId: null, appsAvailCache: null, appsAvailAt: 0,
    insightDay: null, cardMore: {},
    sheetStack: [], confirmFn: null,
    blApps: null, blQuery: '',
    shizukuOpen: false,
    _lastView: null, v: 0
  };
;

  function save() {
    /* SyncClipboard 密码只交给原生加密保存：Web 的 localStorage 里不留明文，
       留空时也不下发这个键，避免把原生已存好的密码覆盖成空串。 */
    var safe = Object.assign({}, state);
    safe.settings = Object.assign({}, state.settings);
    var pass = safe.settings.scPass;
    if (pass) delete safe.settings.scPass;   // 浏览器缓存副本永远不带密码
    var native = Object.assign({}, safe);
    native.settings = Object.assign({}, safe.settings);
    if (pass) native.settings.scPass = pass; // 只有用户真的填了才下发
    try { localStorage.setItem(KEY, JSON.stringify(safe)); } catch (e) {}
    if (B) { try { B.state(JSON.stringify(native)); } catch (e) {} }
  }

  /* ------------------------------------------------------------ backend */
  function localAct(name, a) {
    var x;
    switch (name) {
      case 'record.star': x = find(db.records, a.id); if (x) x.starred = a.on; break;
      case 'record.tags': x = find(db.records, a.id); if (x) x.tags = a.tags || []; break;
      case 'record.note': x = find(db.records, a.id); if (x) x.note = a.note || ''; break;
      case 'record.delete': del(db.records, a.id); break;
      case 'record.deleteMany': (a.ids || []).forEach(function (id) { del(db.records, id); }); break;
      case 'record.clear': db.records = []; break;
      case 'record.toSnippets':
        (a.ids || []).forEach(function (id) {
          var r = find(db.records, id);
          if (r) db.snippets.unshift({ id: uid('s'), text: r.text, group: '收集', ts: Date.now(), order: 0 });
        });
        break;
      case 'snippet.add':
        db.snippets.unshift({ id: uid('s'), text: a.text, group: a.group || '', ts: Date.now(), order: 0 }); break;
      case 'snippet.update': x = find(db.snippets, a.id); if (x) { x.text = a.text; x.group = a.group || ''; } break;
      case 'snippet.delete': del(db.snippets, a.id); break;
      case 'snippet.deleteMany': (a.ids || []).forEach(function (id) { del(db.snippets, id); }); break;
      case 'snippet.moveMany':
        (a.ids || []).forEach(function (id) { var s = find(db.snippets, id); if (s) s.group = a.group || ''; }); break;
      case 'snippet.reorder':
        (a.ids || []).forEach(function (id, k) { var s = find(db.snippets, id); if (s) s.order = k; }); break;
      case 'snippet.removeGroup':
        db.snippets.forEach(function (v) { if (v.group === a.group) v.group = ''; }); break;
      case 'snippet.clear': db.snippets = []; break;
      case 'clip.copy': return { ok: true, msg: '设计预览：已复制' };
      case 'notify.delete': del(db.notifications, a.id); break;
      case 'notify.clear': db.notifications = []; break;
      case 'notify.deleteMany': (a.ids || []).forEach(function (id) { del(db.notifications, id); }); break;
      case 'notify.read': x = find(db.notifications, a.id); if (x) x.read = true; break;
      case 'notify.restore': return { ok: true, msg: '已恢复到通知栏（设计预览）' };
      case 'notify.open': return { ok: true, msg: '设计预览：Android 版会打开来源应用' };
      case 'notify.blacklist':
        db.status.notifyBlacklist = db.status.notifyBlacklist || [];
        if (db.status.notifyBlacklist.indexOf(a.pkg || a.app) < 0) db.status.notifyBlacklist.push(a.pkg || a.app);
        return { ok: true };
      case 'notify.unblacklist':
        db.status.notifyBlacklist = (db.status.notifyBlacklist || []).filter(function (v) { return v !== a.key; });
        return { ok: true };
      case 'data.clearAll': db.records = []; db.notifications = []; break;
      case 'cleanup.categories': return { ok: true, categories: [] };
      case 'cleanup.preview': return { count: 0, msg: '本机没有到期记录' };
      case 'cleanup.selected': return { count: 0 };
      case 'cleanup.run': return { count: 0 };
      case 'cache.clear': return { ok: true, msg: '缓存已清理（设计预览）' };
      case 'export': return { ok: false, msg: 'Android 版使用应用锁 PIN 加密导出' };
      case 'import': return { ok: false, msg: 'Android 版从系统文件选择器导入' };
      case 'import.text': return { ok: false, msg: 'Android 版从备份文件导入' };
      case 'apps.available': return { ok: true, apps: [] };
      case 'apps.add': return { ok: true };
      case 'apps.remove': return { ok: true };
      case 'app.view': return { ok: true };
      case 'lock.setPin':
        if (!/^\d{6,8}$/.test(a.pin || '')) return { ok: false, msg: 'PIN 必须是 6–8 位数字' };
        db.status.pin = true; return { ok: true };
      case 'lock.verify': return { ok: a.pin === '123456' || a.pin === '1234567' || a.pin === '12345678' };
      case 'lock.biometric': return { ok: false, msg: '当前环境不支持生物识别' };
      case 'lock.unlocked': return { ok: true };
      case 'auth.permissions': return { ok: true };
      case 'auth.accessibility': return { ok: true, msg: '设计预览：Android 版会跳转到无障碍设置' };
      case 'auth.open': return { ok: true, msg: '设计预览：Android 版会跳转到对应系统设置页' };
      case 'log.save': case 'log.share':
        return { ok: true, msg: '设计预览：日志导出在 Android 版可用' };
      case 'image.saveAsset': return { ok: false, msg: '设计预览已改为下载图片' };
      case 'open.url': return { ok: true, msg: '设计预览：Android 版会打开浏览器' };
      case 'status': return { ok: true };
      default: return { ok: true };
    }
    return { ok: true };
  }

  function act(name, a) {
    try {
      if (B) return JSON.parse(B.action(name, JSON.stringify(a || {})) || '{}') || {};
      return localAct(name, a || {});
    } catch (e) { return { ok: false, msg: String(e && e.message || e) }; }
  }
  function actResult(name, a, okMsg) {
    var r = act(name, a);
    if (r && r.ok === false) toast(r.msg || '操作未完成', 'warn');
    else if (okMsg) toast(okMsg);
    reload(); render();
    return r;
  }

  function loadDemo() {
    if (B) return;
    if (location.search.indexOf('demo=1') < 0) return;
    var d = D.demoData();
    db.records = d.records; db.snippets = d.snippets; db.notifications = d.notifications;
  }
  function reload() {
    if (B) {
      try {
        var p = JSON.parse(B.payload() || '{}');
        db.records = p.records || [];
        db.snippets = p.snippets || [];
        db.clips = p.clips || [];
        db.vault = p.vault || []; db.bookmarks = p.bookmarks || [];
        db.notifications = p.notifications || []; db.apps = p.apps || [];
        db.status = p.status || {};
        if (p.settings) {
          Object.keys(p.settings).forEach(function (k) {
            if (state.settings[k] === undefined || p.settings[k] !== undefined) state.settings[k] = p.settings[k];
          });
        }
      } catch (e) { toast('读取本机数据失败', 'err'); }
    } else {
      db.status = db.status || {};
      if (!db.status.lan) db.status.lan = {
        name: '本机', ip: '', port: 18735, code: '',
        send: false, receive: false, devices: [] };
    }
  }
  function copy(text) {
    if (!text) return;
    if (B) { act('clip.copy', { text: text }); toast('已复制到剪切板'); return; }
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(text).then(function () { toast('已复制'); }, fallback);
    } else fallback();
    function fallback() {
      var t = document.createElement('textarea');
      t.value = text; t.style.position = 'fixed'; t.style.opacity = '0';
      document.body.appendChild(t); t.select();
      try { document.execCommand('copy'); toast('已复制'); } catch (e) { toast('复制失败', 'warn'); }
      document.body.removeChild(t);
    }
  }
  function toast(msg, kind) {
    var box = $('#toasts'); if (!box) return;
    var el = document.createElement('div');
    el.className = 'toast ' + (kind || ''); el.textContent = msg;
    box.appendChild(el);
    setTimeout(function () { if (el.parentNode) el.parentNode.removeChild(el); }, 2400);
  }

  /* -------------------------------------------------------- appearance */
  function applyAppearance() {
    var s = state.settings;
    var theme = s.theme || 'light';
    if (theme === 'system') theme = window.matchMedia && matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light';
    var r = document.documentElement;
    r.setAttribute('data-theme', theme);
    r.setAttribute('data-palette', s.palette || 'olive');
    /* 强调色已移除 —— 每套配色风格自带主色，单独再调一次只会让风格失效。 */
    r.removeAttribute('data-accent');
    r.setAttribute('data-density', s.density || 'comfortable');
    r.setAttribute('data-reduce-motion', s.reduceMotion ? 'true' : 'false');
    r.style.setProperty('--fs-base', (s.fontSize || 14) + 'px');
    /* 「去除功能说明文本」—— 只隐藏说明性描述，标题 / 状态 / 标语不动。 */
    document.body.classList.toggle('no-desc', !!s.hideDesc);
  }

  /* ------------------------------------------------ 配色风格 ⇄ 桌面图标
     15 套配色各对应一枚图标（几何不变，只换底色）。key 与 AndroidManifest 的
     .LaunchXxx、res/drawable/ic_launcher_bg_<key>.xml 一一对应，改一处必须三处同步。 */
  var PALETTE_LOGO = {
    sand:      { no: '01', cols: ['#B45309', '#F59E0B'] },
    cocoa:     { no: '19', cols: ['#9C4A21', '#C9793F', '#E2A374'] },
    olive:     { no: '12', cols: ['#A06A18', '#DFAF56', '#F5DC96'], vert: true },
    sunset:    { no: '13', cols: ['#8B2E63', '#E85A0C', '#F59E0B'] },
    rose:      { no: '03', cols: ['#9F1239', '#FB3B58'] },
    plum:      { no: '20', cols: ['#7C3AED', '#DB2777', '#F9A8D4'] },
    mist:      { no: '06', cols: ['#FFF8EA', '#FDE7BF'], ink: '#B45309', tick: .5 },
    ink:       { no: '05', cols: ['#1A1512', '#4A3418'], ink: '#FFE9C2', tick: .55 },
    slate:     { no: '14', cols: ['#5E6878', '#8E9BAC'] },
    lavender:  { no: '16', cols: ['#6425C9', '#A855F7', '#38BDF8'] },
    lightspeed:{ no: '17', cols: ['#3730A3', '#6366F1', '#A5B4FC'] },
    aurora:    { no: '04', cols: ['#4338CA', '#22D3EE'] },
    ocean:     { no: '08', cols: ['#1D4ED8', '#38BDF8'] },
    sky:       { no: '15', cols: ['#1B6E8C', '#67E8F9', '#0F5A75'], radial: true },
    forest:    { no: '07', cols: ['#0F766E', '#34D399'] }
  };
  var _plgSeq = 0;
  function paletteLogoSVG(key, size) {
    var p = PALETTE_LOGO[key];
    if (!p) return '';
    var id = 'plg' + (++_plgSeq);
    var ink = p.ink || '#FFFFFF';
    var tick = p.tick || .42;
    var stops = '';
    for (var i = 0; i < p.cols.length; i++) {
      var off = p.cols.length === 3 ? (i === 0 ? 0 : (i === 1 ? .5 : 1)) : (i ? 1 : 0);
      stops += '<stop offset="' + off + '" stop-color="' + p.cols[i] + '"/>';
    }
    var def = p.radial
      ? '<radialGradient id="' + id + '" cx=".5" cy=".5" r=".72">' + stops + '</radialGradient>'
      : (p.vert
        ? '<linearGradient id="' + id + '" x1="0" y1="0" x2="0" y2="1">' + stops + '</linearGradient>'
        : '<linearGradient id="' + id + '" x1="0" y1="0" x2="1" y2="1">' + stops + '</linearGradient>');
    return '<span class="plogo" style="width:' + size + 'px;height:' + size + 'px">' +
      '<svg viewBox="18 18 72 72" width="' + size + '" height="' + size + '" aria-hidden="true">' +
      '<defs>' + def + '</defs>' +
      '<rect x="0" y="0" width="108" height="108" fill="url(#' + id + ')"/>' +
      '<g fill="none" stroke="' + ink + '" stroke-width="5.994" stroke-linecap="round">' +
      '<path d="M80.568,54A26.568,26.568 0 1 1 71.172,33.588"/>' +
      '<path d="M80.568,26.46V43.308H63.72" stroke-linejoin="round"/>' +
      '<path d="M54,33.264V40.392M54,67.608V74.736M33.264,54H40.392M67.608,54H74.736" stroke-opacity="' + tick + '"/>' +
      '</g><circle cx="54" cy="54" r="6.48" fill="' + ink + '"/></svg></span>';
  }

  /** 当前配色的中文名（从设置项里取，避免再维护一份名单）。 */

  function appMeta(id) {
    /* 原生提供的应用目录（含真实图标与本机名称）优先于静态预览表 */
    var all = (db.apps || []).concat(D.APPS);
    for (var i = 0; i < all.length; i++) if (all[i].id === id) return all[i];
    return { id: id, name: id || '本机', short: (id || '本').slice(0, 1).toUpperCase(), c1: '#9aa3b5', c2: '#6c7688' };
  }
  /* 原生层为每个来源应用提供真实图标（data:image/png;base64,…），桌面预览回退到字母色块 */
  function appIcon(id, cls) {
    var a = appMeta(id);
    if (a.icon) return '<span class="app-icon real ' + (cls || '') + '"><img src="' + esc(a.icon) + '" alt=""></span>';
    return '<span class="app-icon ' + (cls || '') + '" style="background:linear-gradient(140deg,' + esc(a.c1) + ',' + esc(a.c2) + ')">' + esc(a.short) + '</span>';
  }
  /* 通知由原生直接下发来源应用图标；桌面预览回退到应用目录 */
  function notificationIcon(n, cls) {
    if (n && n.icon) return '<span class="app-icon real ' + (cls || '') + '"><img src="' + esc(n.icon) + '" alt=""></span>';
    return appIcon((n && n.app) || 'notify', cls);
  }

  /* -------------------------------------------------------------- nav */
  /* 功能区有序项 = 按用户拖动后的 navOrder 排，未列入的按默认顺序补在后面。 */
  function funcOrderedItems() {
    var g = (D.NAV || []).filter(function (x) { return x.id === 'func'; })[0];
    if (!g) return [];
    var byId = {};
    g.items.forEach(function (it) { byId[it.id] = it; });
    var out = [], seen = {};
    (state.navOrder || []).forEach(function (id) {
      if (byId[id] && !seen[id]) { out.push(byId[id]); seen[id] = 1; }
    });
    g.items.forEach(function (it) { if (!seen[it.id]) { out.push(it); seen[it.id] = 1; } });
    return out;
  }
  /* 功能区长按拖动排序 —— 长按 360ms 后贴着手指走，松手才落位；
     落到折叠区（标题或展开的折叠体内）就折叠该项。落点用元素中点判定，
     拖动中用捕获阶段的 pointerup 吃掉 click，避免松手又触发导航跳转。 */
  function bindNavDrag() {
    var nav = document.getElementById('nav');
    if (!nav || nav._dragBound) return;
    nav._dragBound = true;
    var timer = 0, sx = 0, sy = 0, dragId = '', ghost = null, active = false, pid = -1;

    function cleanup() {
      if (timer) { clearTimeout(timer); timer = 0; }
      if (ghost && ghost.parentNode) ghost.parentNode.removeChild(ghost);
      if (pid >= 0) { try { nav.releasePointerCapture(pid); } catch (e) { } }
      ghost = null; active = false; dragId = ''; pid = -1;
      nav._dragActive = false;
      nav.classList.remove('nav-dragging');
    }
    function begin(x, y) {
      if (!dragId) return;
      active = true;
      nav._dragActive = true;
      nav.classList.add('nav-dragging');
      if (pid >= 0) { try { nav.setPointerCapture(pid); } catch (e) { } }
      ghost = document.createElement('div');
      ghost.className = 'nav-drag-ghost';
      var it = funcOrderedItems().filter(function (o) { return o.id === dragId; })[0];
      ghost.textContent = it ? it.label : dragId;
      document.body.appendChild(ghost);
      move(x, y);
    }
    function move(x, y) {
      if (!ghost) return;
      ghost.style.left = x + 'px'; ghost.style.top = y + 'px';
      var el = document.elementFromPoint(x, y);
      $$('#nav .nav-item[data-nav-id]').forEach(function (n) { n.classList.remove('drag-over'); });
      var fold = nav.querySelector('.nav-fold');
      if (el) {
        var item = el.closest ? el.closest('.nav-item[data-nav-id]') : null;
        if (item && item.getAttribute('data-nav-id') !== dragId) item.classList.add('drag-over');
        if (fold && el.closest && (el.closest('.nav-fold') || el.closest('.nav-fold-body')))
          fold.classList.add('drag-over');
      }
    }
    function drop(x, y) {
      var el = document.elementFromPoint(x, y);
      var foldHit = !!(el && el.closest && (el.closest('.nav-fold') || el.closest('.nav-fold-body')));
      if (foldHit) {
        state.navFolded = state.navFolded || [];
        if (state.navFolded.indexOf(dragId) < 0) state.navFolded.push(dragId);
        ui.navFoldOpen = true;
        save(); renderNav(); toast('已折叠到「折叠区」，点折叠区可展开');
        return;
      }
      /* 找到落点处的导航项，把 dragId 插到它前面。 */
      var target = null;
      if (el && el.closest) target = el.closest('.nav-item[data-nav-id]');
      var order = funcOrderedItems().map(function (o) { return o.id; }).filter(function (id) { return id !== dragId; });
      var idx = target ? order.indexOf(target.getAttribute('data-nav-id')) : -1;
      if (idx < 0) idx = order.length;
      order.splice(idx, 0, dragId);
      state.navOrder = order;
      /* 从折叠区拖回功能区 = 取消折叠。 */
      state.navFolded = (state.navFolded || []).filter(function (id) { return id !== dragId; });
      save(); renderNav();
    }
    nav.addEventListener('pointerdown', function (e) {
      var item = e.target && e.target.closest ? e.target.closest('.nav-item[data-nav-id]') : null;
      if (!item || (e.button !== undefined && e.button > 0)) return;
      dragId = item.getAttribute('data-nav-id');
      sx = e.clientX; sy = e.clientY; active = false; pid = e.pointerId;
      timer = setTimeout(function () { timer = 0; begin(sx, sy); }, 360);
    });
    /* 长按导航项时不弹系统菜单；拖动期间 touchmove 一律阻止滚动。 */
    nav.addEventListener('contextmenu', function (e) { e.preventDefault(); });
    document.addEventListener('touchmove', function (e) {
      if (nav._dragActive && e.cancelable) e.preventDefault();
    }, { passive: false });
    /* 监听文档而不是 #nav —— 手指拖出导航或拖到折叠区时仍然跟手。 */
    document.addEventListener('pointermove', function (e) {
      if (timer && (Math.abs(e.clientX - sx) > 9 || Math.abs(e.clientY - sy) > 9)) {
        if (timer) { clearTimeout(timer); timer = 0; }
      }
      if (active) {
        if (e.cancelable) e.preventDefault();
        move(e.clientX, e.clientY);
      }
    }, { passive: false });
    document.addEventListener('pointerup', function (e) {
      if (active) { drop(e.clientX, e.clientY); }
      cleanup();
    }, true);
    document.addEventListener('pointercancel', cleanup, true);
  }
  function navItemHTML(it, counts) {
    var n = counts[it.id];
    return '<button class="nav-item ' + (ui.view === it.id ? 'on' : '') + '" data-act="nav" data-id="' + it.id +
      '" data-nav-id="' + it.id + '" data-nav-label="' + esc(it.label) + '">' +
      ic(it.icon) + '<span>' + esc(it.label) + '</span>' +
      (n ? '<span class="nav-count">' + n + '</span>' : '') + '</button>';
  }
  function renderNav() {
    var counts = {
      timeline: db.records.length,
      snippets: db.snippets.length,
      notifications: db.notifications.length,
      clipboard: (db.clips || []).length
    };
    var folded = state.navFolded || [];
    var h = '';
    (D.NAV || []).forEach(function (g) {
      h += '<div class="nav-group">' + esc(g.group) + '</div>';
      if (g.id === 'func') {
        funcOrderedItems().forEach(function (it) {
          if (folded.indexOf(it.id) < 0) h += navItemHTML(it, counts);
        });
        /* 折叠区：默认折叠，点击展开；功能区项可长按拖到这里折叠。 */
        var foldedItems = folded.map(function (id) {
          return funcOrderedItems().filter(function (x) { return x.id === id; })[0];
        }).filter(Boolean);
        /* 折叠区有没有内容都用同一个样子，空态不再占一行说明文字。 */
        h += '<button class="nav-fold' + (ui.navFoldOpen ? ' open' : '') +
          '" data-act="nav-fold" title="' + (foldedItems.length ? '展开折叠区' : '把功能拖到这里折叠') + '">' +
          ic('chevron-down') + '<span>折叠区' + (foldedItems.length ? ' (' + foldedItems.length + ')' : '') + '</span></button>';
        if (ui.navFoldOpen) {
          h += '<div class="nav-fold-body">' +
            foldedItems.map(function (it) { return navItemHTML(it, counts); }).join('') + '</div>';
        }
      } else {
        g.items.forEach(function (it) { h += navItemHTML(it, counts); });
      }
    });
    $('#nav').innerHTML = h;
    /* 功能区长按拖动排序 / 拖入折叠区。 */
    try { bindNavDrag(); } catch (e) {}
    /* 侧栏底部版本号跟随原生 versionName（dev / release），不再写死 release。 */
    var verTxt = (db.status && db.status.version) ? String(db.status.version) : '1.0.0';
    $('#version').textContent = '拾光机 v' + verTxt + (B ? ' · by Deja-vu' : ' · 设计预览');
  }

  function renderTopbar() {
    var t = $('#tools'), v = ui.view, h = '';
    if (ui.multi) {
      var n = Object.keys(ui.selected).length;
      /* 所有多选模式第一项都是「全选」，使用全新的现代图标 */
      var allIds = currentMultiIds();
      var allPicked = allIds.length && allIds.every(function (x) { return !!ui.selected[x]; });
      var btns = [['bulk-select-all', allPicked ? 'check-only' : 'circle', '全选 / 取消全选', '']];
      if (ui.multiKind === 'clips') {
        btns.push(['bulk-clip-share', 'send', '合并分享', '']);
        btns.push(['bulk-clip-delete', 'trash', '删除', ' danger']);
      } else if (ui.multiKind === 'snippets') {
        btns.push(['bulk-snip-move', 'folder', '移动分组', '']);
        btns.push(['bulk-snip-delete', 'trash', '删除', ' danger']);
      } else if (ui.multiKind === 'notifications') {
        btns.push(['bulk-notify-delete', 'trash', '删除', ' danger']);
      } else {
        /* 拾光库已移除，时光轴多选始终提供收藏按钮。 */
        btns.push(['bulk-star', 'star', '收藏', '']);
        btns.push(['bulk-snippet', 'layers', '加入摘要集', '']);
        btns.push(['bulk-delete', 'trash', '删除', ' danger']);
      }
      btns.push(['multi-exit', 'x', '退出多选', '']);
      h += '<span class="tool-label">已选 ' + n + ' 项</span>' + btns.map(function (b) {
        return '<button class="icon-btn' + b[3] + '" data-act="' + b[0] + '" title="' + b[2] + '">' + ic(b[1]) + '</button>';
      }).join('');
      if (ui.toolMenu === 'snip-move') h += moveGroupMenu();
    } else {
      /* 首页不再提供一键清空时光轴，改为下拉刷新 */
      if (v === 'snippets') h += '<button class="icon-btn ' + (ui.snipSort ? 'on' : '') + '" data-act="snip-sort" title="拖动排序">' + ic('sort') + '</button>';
      if (v === 'timeline') {
        var on = state.settings.enabled !== false && (B ? db.status.service : true);
        h += '<button class="pill ' + (on ? 'live' : '') + '" data-act="capture">' + '<span class="dot"></span>' + (on ? '正在记录' : '未开启') + '</button>';
      }
      h += '<button class="icon-btn" data-act="theme" title="切换主题">' + ic(document.documentElement.getAttribute('data-theme') === 'dark' ? 'sun' : 'moon') + '</button>';
    }
    t.innerHTML = h;
    $('#q-clear').classList.toggle('on', !!ui.q);
  }
  /* 批量移动分组：锚定在顶栏的轻量菜单，不弹出占屏的选择列表 */
  function moveGroupMenu() {
    return '<div class="tool-pop" id="tool-pop"><span class="tool-pop-t">移动到分组</span>' +
      snippetGroups().filter(function (g) { return g !== 'all'; }).map(function (g) {
        return '<button class="group-chip" data-act="bulk-snip-group-pick" data-id="' + esc(g) + '">' + ic('folder') + esc(g) + '</button>';
      }).join('') +
      '<button class="group-chip" data-act="bulk-snip-group-pick" data-id="">不分组</button></div>';
  }

  /* ------------------------------------------------------------- views */
  function empty(title, text, icon, btn) {
    return '<div class="empty">' + ic(icon || 'archive') + '<strong>' + esc(title) + '</strong><p>' + esc(text) + '</p>' +
      (btn ? '<button class="btn primary" data-act="' + btn.act + '">' + ic(btn.icon || 'plus') + esc(btn.label) + '</button>' : '') + '</div>';
  }
  function pageHead(title, sub, extra) {
    return '<div class="page-head"><div><h1>' + esc(title) + '</h1>' +
      (sub ? '<p>' + esc(sub) + '</p>' : '') + '</div><div class="spacer"></div>' + (extra || '') + '</div>';
  }

  function recordCard(r) {
    var a = appMeta(r.app), sel = !!ui.selected[r.id];
    var tags = (r.tags || []).slice(0, 2).map(function (x) { return '<span class="chip">' + esc(x) + '</span>'; }).join('');
    return '<article class="record ' + (sel ? 'sel' : '') + (ui.flash === r.id ? ' flash' : '') + '" data-rec="' + esc(r.id) + '">' +
      '<span class="rec-check">' + ic(sel ? 'check-only' : 'circle') + '</span>' + appIcon(r.app) +
      '<div class="rec-body"><div class="rec-meta"><strong>' + esc(a.name) + '</strong><time>' + fmtTime(r.ts) + '</time>' +
      '<span class="frames">· ' + (r.versions || []).length + ' 帧</span>' + srcDot(r) +
      (r.starred ? '<span class="chip accent">' + ic('star') + '收藏</span>' : '') + '</div>' +
      '<div class="rec-text">' + esc(r.text) + '</div>' +
      '<div class="rec-foot"><div class="rec-tags">' + tags + (r.note ? '<span class="chip">' + ic('note') + '备注</span>' : '') + '</div>' +
      '<span class="spacer"></span><div class="rec-actions">' +
      '<button class="icon-btn sm ' + (r.starred ? 'on starred' : '') + '" data-act="rec-star" data-id="' + esc(r.id) + '" title="收藏">' + ic(r.starred ? 'star-fill' : 'star') + '</button>' +
      '<button class="icon-btn sm" data-act="rec-copy" data-id="' + esc(r.id) + '" title="复制">' + ic('copy') + '</button>' +
      '</div></div></div></article>';
  }
  /* 分组 / 标签配色：同名恒定同色，只在标签栏显示名称，卡片用色条标识。 */
  var TAG_PALETTE = ['#5b63e6', '#2aa876', '#e0952f', '#e0648f', '#4b8ee8',
                     '#9360d8', '#d6554f', '#0e9c91'];
  function tagColor(k) {
    var v = String(k || ''), h = 0;
    for (var i = 0; i < v.length; i++) h = (h * 31 + v.charCodeAt(i)) >>> 0;
    return TAG_PALETTE[h % TAG_PALETTE.length];
  }
  /* 日期分组：左侧圆点可点，点一下折叠当天；长按照所有日期一起折叠。
     折叠后只留一条日期横线，往下滚能很快找到目标日期，再点那天的圆点只展开当天。 */
  function grouped(list, render, rail) {
    var out = '', map = {}, keys = [];
    list.forEach(function (x) {
      var k = dayKey(x.ts);
      if (!map[k]) { map[k] = []; keys.push(k); }
      map[k].push(x);
    });
    var folds = ui.tlFold || {};
    keys.forEach(function (k, ki) {
      var items = map[k], closed = !!folds[k];
      /* dayLabel() 本身返回带 <span> 的 HTML（「今天」标签、星期），绝不能 esc */
      out += '<div class="tl-day-group' + (closed ? ' closed' : '') + (ki === 0 ? ' first' : '') +
        '" data-day="' + esc(k) + '">' +
        '<div class="day-label tl-day-fold" role="button" tabindex="0" ' +
        'data-act="tl-day-fold" data-id="' + esc(k) + '" aria-expanded="' + (closed ? 'false' : 'true') + '">' +
        dayLabel(items[0].ts) +
        '<span class="tl-fold-count">' + items.length + ' 条</span></div>' +
        '<div class="tl-day-body"' + (closed ? ' hidden' : '') + '>' +
        items.map(render).join('') + '</div></div>';
    });
    return '<div class="' + (rail ? 'tl-rail' : '') + '"><div class="record-list">' + out + '</div></div>';
  }

  /** 有记录的日期（从近到远）。 */
  function tlDayKeys() {
    var seen = {}, out = [];
    db.records.forEach(function (r) {
      var k = dayKey(r.ts);
      if (!seen[k]) { seen[k] = 1; out.push(k); }
    });
    out.sort(function (a, b) { return a < b ? 1 : (a > b ? -1 : 0); });   /* 近 → 远 */
    return out;
  }
  /* 日期横线左侧圆点：点 = 当天折叠 / 展开（展开时其余日期继续收起）；
     长按 = 在「全部折叠」和「全部展开」之间切换。 */
  function tlFoldAll() {
    var keys = $$('.tl-day-group').map(function (g) { return g.getAttribute('data-day'); })
      .filter(function (k) { return !!k; });
    var f = ui.tlFold || (ui.tlFold = {});
    /* 当前视图里全都是折叠态 → 这次长按展开全部；否则折叠全部。 */
    var allClosed = keys.length > 0 && keys.every(function (k) { return !!f[k]; });
    if (allClosed) {
      ui.tlFold = {};
      toast('已展开所有日期');
    } else {
      keys.forEach(function (k) { f[k] = true; });
      toast('已折叠所有日期 · 点日期圆点展开当天，长按再展开全部');
    }
    ui.tlFoldLongPressed = true;
    render();
    /* 只挡住长按那一次手势紧跟的 click；用 0ms 而不是几百毫秒，
       否则长按照完马上点某一天会被误吞。 */
    setTimeout(function () { ui.tlFoldLongPressed = false; }, 0);
  }
  function bindTlDayFold() {
    $$('.tl-day-fold').forEach(function (btn) {
      var t = 0, sx = 0, sy = 0;
      function clear() { if (t) { clearTimeout(t); t = 0; } }
      btn.addEventListener('pointerdown', function (e) {
        if (e.button !== undefined && e.button > 0) return;
        sx = e.clientX; sy = e.clientY;
        clear();
        t = setTimeout(function () { t = 0; tlFoldAll(); }, 420);
      });
      btn.addEventListener('pointermove', function (e) {
        if (t && (Math.abs(e.clientX - sx) > 8 || Math.abs(e.clientY - sy) > 8)) clear();
      });
      ['pointerup', 'pointercancel', 'pointerleave'].forEach(function (ev) {
        btn.addEventListener(ev, clear);
      });
    });
  }

  function timelineList() {
    var list = db.records.slice().sort(function (a, b) { return safeTs(b.ts) - safeTs(a.ts); });
    var now = Date.now();
    if (ui.tlRange === 'today') list = list.filter(function (r) { return dayKey(r.ts) === dayKey(now); });
    else if (ui.tlRange === '7d') list = list.filter(function (r) { return now - safeTs(r.ts) <= 7 * 86400000; });
    else if (ui.tlRange === '30d') list = list.filter(function (r) { return now - safeTs(r.ts) <= 30 * 86400000; });
    else if (ui.tlDay) list = list.filter(function (r) { return dayKey(r.ts) === ui.tlDay; });
    if (ui.tlApp !== 'all') list = list.filter(function (r) { return r.app === ui.tlApp; });
    return list;
  }
  function viewTimeline() {
    /* 选了某个来源后，应用栏只列出并统计该来源的记录，避免把别台设备的
       同名应用也算进来（两个设备装同一个 App 时最容易标错来源）。 */
    var all = srcFiltered(db.records), now = Date.now(), chars = 0, today = 0, days = {};
    all.forEach(function (r) {
      chars += (r.text || '').length;
      if (dayKey(r.ts) === dayKey(now)) today++;
      days[dayKey(r.ts)] = 1;
    });
    /* 时间范围变化时，应用栏只统计该时间范围内（且符合当前来源）的记录。 */
    var timeScoped = all.filter(function (r) {
      if (ui.tlRange === 'today') return dayKey(r.ts) === dayKey(now);
      if (ui.tlRange === '7d') return now - safeTs(r.ts) <= 7 * 86400000;
      if (ui.tlRange === '30d') return now - safeTs(r.ts) <= 30 * 86400000;
      if (ui.tlRange === 'all' && ui.tlDay) return dayKey(r.ts) === ui.tlDay;
      return true;
    });
    var appCounts = {}, appList = [];
    timeScoped.forEach(function (r) { appCounts[r.app] = (appCounts[r.app] || 0) + 1; });
    Object.keys(appCounts).forEach(function (id) {
      appList.push({ id: id, name: appMeta(id).name, n: appCounts[id] || 0 });
    });
    /* 应用筛选默认把条数最多的放在前面；点击后面的应用不再弹回「全部应用」，
       由 render() 保存并恢复这一行的横向滚动位置。 */
    appList.sort(function (a, b) { return b.n - a.n || a.name.localeCompare(b.name, 'zh'); });

    var h = '';
    /* 设置里显示已开启、但服务实例已被结束：多半是系统或清理软件误杀 */
    if (B && db.status.service === true && db.status.serviceAlive === false) {
      h += '<div class="keepalive-warn">' + ic('alert') +
        '<div><strong>采集服务未运行</strong><span>无障碍服务可能被系统或清理软件结束。建议重新开启，并开启自启动、电池优化白名单与最近任务锁定。</span></div>' +
        '<button class="btn" data-act="auth.open" data-id="accessibility">去开启</button></div>';
    }
    /* 横幅整体可点，右上角只留图标（去掉文字）；切配色不弹 toast */
    h += '<div class="tl-hero tl-shuffle" data-act="tl-palette" title="点击随机切换配色风格">' +
      '<button class="tl-palette-hint" data-act="tl-palette" title="换配色">' + ic('palette') + '</button>' +
      '<div class="kicker">TIMELINE</div><h1>时光轴</h1>' +
      '<p>你在每个应用里写下的文字，都留在这里 · 今天新增 ' + today + ' 条，共 ' + chars + ' 字</p>' +
      '<div class="tl-stats"><div><b>' + all.length + '</b><span>条记录</span></div>' +
      '<div><b>' + Object.keys(days).length + '</b><span>个活跃日</span></div>' +
      '<div><b>' + appList.length + '</b><span>个应用</span></div>' +
      '<div><b>' + all.filter(function (r) { return r.starred; }).length + '</b><span>条收藏</span></div></div></div>';

    var ranges = [['all', '不限时间'], ['today', '今天'], ['7d', '近 7 天'], ['30d', '近 30 天']];
    /* 第一行：应用筛选（真实图标 + 名称 + 记录数）；第二行：时间筛选 + 密度 */
    h += srcBar();
    h += '<div class="tl-filters">' +
      '<div class="tl-chip-row apps" data-keep-scroll="timeline-apps" data-glide="tlApp">' +
      '<button class="tl-chip ' + (ui.tlApp === 'all' ? 'on' : '') + '" data-act="tl-app-pick" data-id="all">' +
      ic('layers') + '<span>全部应用</span><b>' + timeScoped.length + '</b></button>' +
      appList.map(function (a) {
        return '<button class="tl-chip ' + (ui.tlApp === a.id ? 'on' : '') + '" data-act="tl-app-pick" data-id="' + esc(a.id) + '">' +
          appIcon(a.id, 'tiny') + '<span>' + esc(a.name) + '</span><b>' + (appCounts[a.id] || 0) + '</b></button>';
      }).join('') + '</div>' +
      '<div class="tl-chip-row ranges" data-keep-scroll="timeline-ranges" data-glide="tlRange">' + ranges.map(function (o) {
        return '<button class="tl-chip ' + (ui.tlRange === o[0] ? 'on' : '') + '" data-act="tl-range-pick" data-id="' + o[0] + '">' +
          esc(o[1]) + '</button>';
      }).join('') + '<span class="spacer"></span>' +
      '<div class="seg density-seg">' +
      '<button class="' + ((state.settings.density || 'comfortable') === 'comfortable' ? 'on' : '') + '" data-act="tl-density" data-id="comfortable">舒适</button>' +
      '<button class="' + (state.settings.density === 'compact' ? 'on' : '') + '" data-act="tl-density" data-id="compact">紧凑</button>' +
      '</div></div></div>';

    var list = srcFiltered(timelineList());
    if (!list.length) {
      h += empty(all.length ? '没有符合条件的记录' : '还没有记录', all.length
        ? '换个应用或时间范围试试。'
        : (B ? '开启无障碍服务后，你在各应用中输入的文字会逐帧保存在这里。可在「设置 → 权限与授权」中开启。'
             : '这是设计预览。打开 Android 版即可看到本机真实采集内容。'),
        'timeline', B && !all.length ? { act: 'auth.permissions', label: '开启授权', icon: 'shield' } : null);
    } else {
      h += grouped(list, recordCard, true);
      h += '<p style="font-size:10px;color:var(--muted);margin-top:14px">下拉刷新 · 长按记录进入多选 · 点击记录查看逐帧回放</p>';
    }
    return h;
  }
  /* 移除独立的「拾光库」页面 —— 收藏直接在时光轴上完成（记录卡右上角星标），
     收藏记录受保护、不参与自动清理与批量删除，除非先取消收藏。 */
  /* 二次验证直接用软件自己的验证界面（数字键盘 + PIN 圆点），
     不再弹一层 sheet；输错清空并停留在本锁定页。 */
  function snippetGroups() {
    var g = {}, out = [], gone = state.deletedGroups || [];
    (state.snippetGroups || []).forEach(function (x) { if (x && gone.indexOf(x) < 0) g[x] = 1; });
    db.snippets.forEach(function (s) { if (s.group && gone.indexOf(s.group) < 0) g[s.group] = 1; });
    out.push('all'); Object.keys(g).sort().forEach(function (k) { out.push(k); });
    return out;
  }
  /* 卡片内联分组菜单：不再弹出占满屏幕的选择列表 */
  function inlineGroupMenu(s) {
    return '<div class="snip-group-pop" data-pop="' + esc(s.id) + '">' +
      '<div class="snip-group-pop-t">' + ic('folder') + '选择分组</div>' +
      '<div class="snip-group-pop-list">' +
      '<button class="group-chip ' + (!s.group ? 'on' : '') + '" data-act="snip-group-inline-pick" data-id="' + esc(s.id) + '" data-group="">不分组</button>' +
      snippetGroups().filter(function (g) { return g !== 'all'; }).map(function (g) {
        return '<button class="group-chip ' + (s.group === g ? 'on' : '') + '" data-act="snip-group-inline-pick" data-id="' + esc(s.id) + '" data-group="' + esc(g) + '">' + esc(g) + '</button>';
      }).join('') +
      '<button class="group-chip add" data-act="snip-group-inline-add" data-id="' + esc(s.id) + '">' + ic('plus') + '</button>' +
      '</div><input class="text-input snip-group-new" data-new="' + esc(s.id) + '" placeholder="新分组名" style="display:none"></div>';
  }
  function viewSnippets() {
    var groups = snippetGroups();
    var extra = '<div class="seg"><button class="' + (ui.snipView === 'list' ? 'on' : '') + '" data-act="snip-view" data-id="list" title="列表">' + ic('list') + '</button>' +
      '<button class="' + (ui.snipView === 'grid' ? 'on' : '') + '" data-act="snip-view" data-id="grid" title="两栏网格">' + ic('grid-view') + '</button></div>';
    var h = pageHead('摘要集', ui.snipSort ? '排序模式 · 长按卡片拖动，再点顶部排序图标退出'
      : '这话，我记下了', extra);
    h += srcBar();
    h += '<div class="group-scroll">' + groups.map(function (g) {
      var label = g === 'all' ? '全部' : esc(g), delId = 'group:' + esc(g);
      var chip = '<button class="group-chip tag-colored ' + (ui.snipGroup === g ? 'on' : '') +
        '" style="--tag-color:' + esc(tagColor(g)) + '" data-act="snip-group" data-id="' + esc(g) + '"' +
        (g === 'all' ? '' : ' data-del="' + delId + '"') + '>' + label + '</button>';
      if (g === 'all') return chip;
      return '<span class="chip-wrap">' + chip +
        '<button class="chip-del" data-act="tag-delete" data-id="' + delId + '" title="删除分组" style="display:' +
        (ui.tagDel === delId ? 'inline-flex' : 'none') + '">' + ic('x') + '</button></span>';
    }).join('') + '<button class="group-chip add" data-act="snip-group-add" title="新建分组">' + ic('plus') + '</button></div>';
    var list = srcFiltered(db.snippets.filter(function (s) { return ui.snipGroup === 'all' || s.group === ui.snipGroup; }));
    /* 默认按添加时间倒序，新添加的排在最前；拖动排序模式下保留自定义顺序。 */
    if (!ui.snipSort) list.sort(function (a, b) { return safeTs(b.ts) - safeTs(a.ts); });
    else list.sort(function (a, b) { return (a.order || 0) - (b.order || 0); });
    if (!list.length) h += empty('还没有片段', '点右下角加号直接写内容，不需要起标题；分组栏末尾的 + 可新建分组。', 'layers');
    else {
      h += '<div class="' + (ui.snipView === 'grid' ? 'snip-grid' : 'snip-list') + '" id="snip-container">' + list.map(function (s) {
        var sel = !!ui.selected[s.id], ck = 'snip:' + s.id;
        return '<div class="snip tagged ' + (sel ? 'sel' : '') + (ui.snipSort ? ' sortable' : '') +
          (ui.cardMore[ck] ? ' open-actions' : '') + '" style="--tag-color:' + esc(tagColor(s.group || '')) +
          '" data-snip="' + esc(s.id) + '">' +
          '<span class="snip-check">' + ic(sel ? 'check-only' : 'circle') + '</span>' +
          '<div class="snip-text scroll-box" data-act="snip-text-edit" data-id="' + esc(s.id) + '">' + esc(s.text) + srcDot(s) + '</div>' +
          '<div class="snip-more-row"><span class="spacer"></span>' +
          '<button class="icon-btn sm card-more" data-act="card-more" data-id="' + esc(ck) +
          '" title="更多操作">' + ic('more') + '</button></div>' +
          '<div class="snip-actions card-actions">' +
          '<button class="ca-btn ca-group" data-act="snip-group-edit" data-id="' + esc(s.id) + '">' + ic('folder') + '<span>分组</span></button>' +
          '<button class="ca-btn ca-copy" data-act="snip-copy" data-id="' + esc(s.id) + '">' + ic('copy') + '<span>复制</span></button>' +
          '<button class="ca-btn ca-del" data-act="snip-del" data-id="' + esc(s.id) + '">' + ic('trash') + '<span>删除</span></button>' +
          '</div>' + (ui.groupMenu === s.id ? inlineGroupMenu(s) : '') + '</div>';
      }).join('') + '</div>';
    }
    h += '<button class="fab" data-act="snip-add" title="新建片段">' + ic('plus') + '</button>';
    return h;
  }
  /* 自定义字段里名字带「密码/口令/密钥」等的一律按主密码的显示开关掩码 */
  /* 兼容旧调用：平铺的文件夹路径清单 */
  /* 目录栏宽度（像素）存 ui.bmSideW；没设过就按屏幕宽给默认值 */
  /* 把一个路径的所有祖先标成展开，选中深处的文件夹时树不会「看不到自己」 */
  /* AI 是否可用改由「当前供应商」决定（设置页已无 aiBaseUrl/aiApiKey）
     原来只读 db.status.aiReady —— 那是启动时的快照，用户在设置里加完供应商
     后不重启就一直是旧值，于是「生成摘要」无论配没配都当成未配置。改为每次实时
     问原生 ai.providers；只有真正带 Key 的供应商才算可用。 */
  /* 文件夹菜单：左树长按、右侧文件夹行的「更多」都走这一个入口 */
  /* 文件夹搬家：目标不能是自己或自己的子孙，否则整棵树会自己钻进自己 */
  function viewClipboard() {
    /* R39：参照摘要集加「列表 / 网格」切换 */
    var extra = '<button class="icon-btn sm" data-act="clip-refresh" title="刷新并立即同步">' + ic('refresh') + '</button>' +
      '<div class="seg"><button class="' + (ui.clipView === 'grid' ? '' : 'on') +
      '" data-act="clip-view" data-id="list" title="列表">' + ic('list') + '</button>' +
      '<button class="' + (ui.clipView === 'grid' ? 'on' : '') +
      '" data-act="clip-view" data-id="grid" title="两栏网格">' + ic('grid-view') + '</button></div>';
    /* R42：去掉标题下的说明文字，视图切换自然落到同一排最右侧（与摘要集一致）。 */
    var h = pageHead('剪切板', '顾名思义，无需多言', extra);
    h += srcBar();
    /* R124：分组筛选。分组被删空时回落到「全部」，避免停留在空列表。 */
    var cgs = clipGroups();
    if (ui.clipGroup !== 'all' && cgs.indexOf(ui.clipGroup) < 0) ui.clipGroup = 'all';
    if (cgs.length > 1) {
      h += '<div class="group-scroll">' + cgs.map(function (g) {
        return '<button class="group-chip clip-grp' + (ui.clipGroup === g ? ' on' : '') +
          '" data-act="clip-group" data-id="' + esc(g) + '">' +
          (g === 'all' ? '全部' : esc(g)) + '</button>';
      }).join('') +
        '<button class="group-chip add" data-act="clip-group-add" title="新建分组">' + ic('plus') + '</button>' +
        '</div>';
    }
    var clist = visibleClips();
    if (!db.clips.length) h += empty('剪切板是空的', '复制任意文字后会自动出现在这里，也可以从其他应用切回拾光机。', 'clipboard');
    else if (!clist.length) h += empty('这个分组还没有内容', '点卡片右下角「更多」，再选「分组」把记录归到这里。', 'clipboard');
    else h += '<div class="' + (ui.clipView === 'grid' ? 'clip-grid' : 'data-list') + '">' + clist.map(function (c) {
      var sel = !!ui.selected[c.id], ck = 'clip:' + c.id;
      var color = tagColor((c.tags && c.tags[0]) || c.src || c.id);
      var kind = c.kind || 'text';
      /* R241：图片只给预览、文件只给名称 —— 内容本体不进软件，避免大图大文件把列表拖垮。 */
      var body;
      if (kind === 'image') {
        body = '<div class="clip-media" data-act="clip-open" data-id="' + esc(c.id) + '">' +
          (c.thumb ? '<img src="' + esc(c.thumb) + '" alt="">' : '<span class="clip-media-ph">' + ic('image') + '</span>') +
          '</div>';
      } else if (kind === 'file') {
        body = '<div class="clip-file" data-act="clip-open" data-id="' + esc(c.id) + '">' +
          '<span class="clip-file-ic">' + ic('file') + '</span>' +
          '<span class="clip-file-main"><strong>' + esc(c.name || c.text || '文件') + '</strong>' +
          '<small>' + esc(fmtSize(c.size)) + (c.path ? '' : ' · 未下载') + '</small></span></div>';
      } else {
        body = '<div class="data-text" data-act="clip-text-edit" data-id="' + esc(c.id) + '">' + esc(c.text) + '</div>';
      }
      /* R27：操作栏改成点「更多」从右侧滑出，不再常驻占去大半张卡片。 */
      return '<div class="data-card clip-card tagged ' + (sel ? 'sel' : '') +
        (ui.clipView === 'grid' ? ' clip-grid-card' : '') +
        (ui.cardMore[ck] ? ' open-actions' : '') + ' clip-kind-' + kind +
        '" style="--tag-color:' + esc(color) +
        '" data-clip="' + esc(c.id) + '">' +
        '<span class="data-check">' + ic(sel ? 'check-only' : 'circle') + '</span>' +
        '<div class="data-main">' + body + 
        '<div class="data-sub clip-foot">' + ic('clock') + fmtStamp(c.ts) + srcDot(c) +
        '<span class="spacer"></span>' +
        '<button class="icon-btn sm clip-fav' + (isFav(c.id) ? ' on' : '') +
        '" data-act="clip-fav" data-id="' + esc(c.id) +
        '" title="' + (isFav(c.id) ? '取消收藏' : '收藏') + '">' +
        ic(isFav(c.id) ? 'star-fill' : 'star') + '</button>' +
        '<button class="icon-btn sm card-more" data-act="card-more" data-id="' + esc(ck) +
        '" title="更多操作">' + ic('more') + '</button></div></div>' +
        /* R124：分组加回「更多」操作栏；编辑仍是点内容本体。 */
        '<div class="card-actions">' + (kind === 'text'
          ? '<button class="ca-btn ca-group" data-act="clip-group-open" data-id="' + esc(c.id) + '">' + ic('folder') + '<span>分组</span></button>' +
            '<button class="ca-btn ca-copy" data-act="clip-copy" data-id="' + esc(c.id) + '">' + ic('copy') + '<span>复制</span></button>'
          : '<button class="ca-btn ca-open" data-no-swipe="1" data-act="clip-open" data-id="' + esc(c.id) + '">' + ic('expand') + '<span>打开</span></button>' +
            /* sclip = SyncClipboard 对端：收到的给「下载」，本机复制的给「上传」。 */
            (String(c.src || '') === 'sclip'
              ? '<button class="ca-btn ca-down" data-no-swipe="1" data-act="clip-download" data-id="' + esc(c.id) + '">' + ic('download') + '<span>下载</span></button>'
              : '<button class="ca-btn ca-up" data-no-swipe="1" data-act="clip-upload" data-id="' + esc(c.id) + '">' + ic('upload') + '<span>上传</span></button>')) +
        '<button class="ca-btn ca-del" data-no-swipe="1" data-act="clip-del" data-id="' + esc(c.id) + '">' + ic('trash') + '<span>删除</span></button>' +
        '</div></div>';
    }).join('') + '</div>';
    /* R130：新增按钮 —— 用右下角 .fab 悬浮加号；
       自动采集没检测到时手动兜底录入一条。 */
    h += '<button class="fab" data-act="clip-add" title="新增剪切板内容">' + ic('plus') + '</button>';
    return h;
  }

  function clipEditSheet(ce) {
    if (!ce) return;
    /* R41：关闭按钮左边加全屏 —— 长文本在弹窗里写不开。 */
    openSheet('<div class="sheet-head"><strong>编辑剪切板内容</strong>' +
      '<span class="spacer" style="flex:1"></span>' +
      '<button class="icon-btn" data-act="sheet-full" title="全屏编辑">' + ic('expand') + '</button>' +
      '<button class="icon-btn" data-act="sheet-close">' + ic('x') + '</button></div>' +
      '<div class="sheet-scroll"><div class="field"><label>内容</label>' +
      '<textarea id="f-clip-edit" class="note-area" data-no-swipe>' + esc(ce.text || '') + '</textarea></div></div>' +
      '<div class="sheet-actions"><button class="btn" data-act="sheet-close">取消</button>' +
      '<button class="btn primary" data-act="clip-edit-save" data-id="' + esc(ce.id) + '">保存</button></div>');
  }

  function clipGroupSheet(c) {
    if (!c) return;
    var groups = clipGroups().filter(function (g) { return g !== 'all'; });
    openSheet('<div class="sheet-head"><strong>剪切板分组</strong>' +
      '<span class="spacer" style="flex:1"></span>' +
      '<button class="icon-btn" data-act="sheet-close">' + ic('x') + '</button></div>' +
      '<div class="sheet-scroll"><div class="group-scroll">' +
      '<button class="group-chip ' + (!c.group ? 'on' : '') + '" data-act="clip-group-pick" data-id="' +
      esc(c.id) + '" data-group="">不分组</button>' +
      groups.map(function (g) {
        return '<button class="group-chip ' + (c.group === g ? 'on' : '') +
          '" data-act="clip-group-pick" data-id="' + esc(c.id) + '" data-group="' + esc(g) + '">' + esc(g) + '</button>';
      }).join('') + '</div>' +
      '<div class="field"><label>新建分组</label>' +
      '<input id="f-clip-group" class="text-input" placeholder="例：地址 / 工作 / 常用" data-no-swipe></div></div>' +
      '<div class="sheet-actions"><button class="btn" data-act="sheet-close">取消</button>' +
      '<button class="btn primary" data-act="clip-group-save" data-id="' + esc(c.id) + '">确定</button></div>');
  }

  function isFav(id) {
    return !!(state.clipFav && state.clipFav[id]);
  }

  function clipGroups() {
    var g = {}, out = ['all'], gone = state.deletedClipGroups || [];
    (state.clipGroups || []).forEach(function (x) { if (x && gone.indexOf(x) < 0) g[x] = 1; });
    db.clips.forEach(function (c) { if (c.group && gone.indexOf(c.group) < 0) g[c.group] = 1; });
    Object.keys(g).sort().forEach(function (k) { out.push(k); });
    return out;
  }

  function visibleClips() {
    return srcFiltered(db.clips.slice()).filter(function (c) {
      return ui.clipGroup === 'all' || (c.group || '') === ui.clipGroup;
    }).sort(function (a, b) { return b.ts - a.ts; });
  }

  function fmtSize(n) {
    if (!n || n < 0) return '';
    if (n < 1024) return n + ' B';
    if (n < 1024 * 1024) return (n / 1024).toFixed(1) + ' KB';
    if (n < 1024 * 1024 * 1024) return (n / 1048576).toFixed(1) + ' MB';
    return (n / 1073741824).toFixed(2) + ' GB';
  }

  function viewNotifications() {
    var st = db.status || {};
    /* 黑名单入口已并入「应用管理」，这里不再放按钮 */
    var extra = (!B || st.notifyPermission !== false ? '' :
      '<button class="btn" data-act="auth.permissions">' + ic('shield') + '开启通知使用权</button>');
    var scopedAll = srcFiltered(db.notifications);
    var nowN = Date.now();
    var scoped = scopedAll.filter(function (x) {
      if (ui.notifyRange === 'today') return dayKey(x.ts) === dayKey(nowN);
      if (ui.notifyRange === '7d') return nowN - safeTs(x.ts) <= 7 * 86400000;
      if (ui.notifyRange === '30d') return nowN - safeTs(x.ts) <= 30 * 86400000;
      return true;
    });
    var h = pageHead('通知笺', '往日的通知，都存在这里', extra);
    h += srcBar();
    var nCounts = {}, nApps = [];
    scoped.forEach(function (x) {
      var a = x.app || x.pkg || 'other';
      nCounts[a] = (nCounts[a] || 0) + 1;
      if (nApps.indexOf(a) < 0) nApps.push(a);
    });
    nApps.sort(function (a, b) { return (nCounts[b] || 0) - (nCounts[a] || 0) ||
      appMeta(a).name.localeCompare(appMeta(b).name, 'zh'); });
    h += '<div class="tl-chip-row apps notify-apps" data-keep-scroll="notify-apps" data-glide="notifyApp">' +
      '<button class="tl-chip ' + (ui.notifyApp === 'all' ? 'on' : '') + '" data-act="notify-app-pick" data-id="all">' +
      ic('layers') + '<span>全部应用</span><b>' + scoped.length + '</b></button>' +
      nApps.map(function (a) {
        return '<button class="tl-chip ' + (ui.notifyApp === a ? 'on' : '') + '" data-act="notify-app-pick" data-id="' + esc(a) + '">' +
          appIcon(a, 'tiny') + '<span>' + esc(appMeta(a).name) + '</span><b>' + (nCounts[a] || 0) + '</b></button>';
      }).join('') + '</div>';
    h += '<div class="tl-chip-row ranges notify-ranges" data-keep-scroll="notify-ranges" data-glide="notifyRange">' + D.NOTIFY_RANGES.map(function (o) {
      return '<button class="tl-chip ' + (ui.notifyRange === o.id ? 'on' : '') +
        '" data-act="notify-range-pick" data-id="' + o.id + '">' + esc(o.label) + '</button>';
    }).join('') + '</div>';
    /* 移除验证码 / 社交通讯等类比筛选栏，只保留来源、应用、时间三栏。 */
    ui.notifyCat = 'all';
    var list = scoped.filter(function (x) {
      return ui.notifyApp === 'all' || (x.app || x.pkg || 'other') === ui.notifyApp;
    }).sort(function (a, b) { return b.ts - a.ts; });
    if (!list.length) h += empty('暂无通知记录', '开启「通知使用权」后，收到通知会自动分类保存在这里。', 'bell',
      B ? { act: 'auth.permissions', label: '开启授权', icon: 'shield' } : null);
    else h += '<div class="data-list">' + list.map(function (n) {
      var nsel = !!ui.selected[n.id];
      /* 不再给通知打分类标签，标题后只保留来源色点 */
      return '<div class="data-card ' + (nsel ? 'sel' : '') + '" data-no-swipe data-notify="' + esc(n.id) + '">' +
        '<span class="data-check">' + ic(nsel ? 'check-only' : 'circle') + '</span>' + notificationIcon(n) +
        '<div class="data-main"><div class="data-title">' + esc(n.title || n.app || '通知') +
        srcDot(n) + '</div>' +
        (n.text ? '<div class="data-text">' + esc(n.text) + '</div>' : '') +
        '<div class="data-sub">' + ic('clock') + fmtStamp(n.ts) + '</div></div>' +
        '<div class="data-actions"><button class="icon-btn sm" data-act="notify-copy" data-id="' + esc(n.id) + '" title="复制">' + ic('copy') + '</button>' +
        '<button class="icon-btn sm del" data-act="notify-del" data-id="' + esc(n.id) + '" title="删除">' + ic('trash') + '</button></div></div>';
    }).join('') + '</div>';
    return h;
  }
  function viewInsights() {
    var total = db.records.length, chars = 0, days = {};
    db.records.forEach(function (r) { chars += (r.text || '').length; days[dayKey(r.ts)] = (days[dayKey(r.ts)] || 0) + 1; });
    var byApp = {};
    db.records.forEach(function (r) { byApp[r.app] = (byApp[r.app] || 0) + 1; });
    var top = Object.keys(byApp).sort(function (a, b) { return byApp[b] - byApp[a]; }).slice(0, 6);
    var max = top.length ? byApp[top[0]] : 1;
    var h = pageHead('洞察', '基于真实记录统计，点击格子查看详情，数据保留本地');
    h += '<div class="stat-grid">' +
      '<div class="stat">' + ic('timeline') + '<b>' + total + '</b><span>时光轴记录</span></div>' +
      '<div class="stat">' + ic('edit') + '<b>' + chars + '</b><span>累计字符</span></div>' +
      '<div class="stat">' + ic('bell') + '<b>' + db.notifications.length + '</b><span>通知笺</span></div>' +
      '<div class="stat">' + ic('clipboard') + '<b>' + (db.clips || []).length + '</b><span>剪切板</span></div>' +
      '<div class="stat">' + ic('layers') + '<b>' + db.snippets.length + '</b><span>摘要集</span></div>' +
      '<div class="stat">' + ic('clock') + '<b>' + Object.keys(days).length + '</b><span>活跃天数</span></div></div>';
    h += '<div class="card" style="padding:18px;margin-top:18px;max-width:900px"><h3 class="section-title" style="margin-top:0">近 12 周活跃度</h3><div class="heat">';
    for (var w = 0; w < 12; w++) for (var d = 0; d < 7; d++) {
      var dt = new Date(Date.now() - ((11 - w) * 7 + (6 - d)) * 86400000);
      var key = dayKey(dt.getTime()), n = days[key] || 0;
      h += '<div class="heat-cell ' + (ui.insightDay === key ? 'sel' : '') +
        '" data-l="' + Math.min(4, n) + '" data-act="insight-day" data-id="' + key +
        '" title="' + key + ' · ' + n + ' 条 · 点击查看当日应用分布"></div>';
    }
    h += '</div>';
    if (ui.insightDay) {
      var dayApps = {};
      db.records.forEach(function (r) {
        if (dayKey(r.ts) === ui.insightDay) dayApps[r.app] = (dayApps[r.app] || 0) + 1;
      });
      var dk = Object.keys(dayApps).sort(function (a, b) { return dayApps[b] - dayApps[a]; });
      var dmax = dk.length ? dayApps[dk[0]] : 1;
      h += '<div class="insight-day"><div class="adb-sec-t">' + esc(ui.insightDay) +
        ' · 当日应用分布<span class="spacer"></span>' +
        '<button class="adb-hist-clear" data-act="insight-day-clear">取消选中</button></div>' +
        (dk.length ? dk.map(function (a) {
          return '<div class="bar-row"><span>' + esc(appMeta(a).name) + '</span>' +
            '<div class="bar-track"><div class="bar-fill" style="width:' +
            Math.round(dayApps[a] / dmax * 100) + '%"></div></div><b>' + dayApps[a] + '</b></div>';
        }).join('') : '<p class="field-hint">这一天没有记录</p>') + '</div>';
    }
    h += '</div></div>';
    if (top.length) {
      h += '<div class="card" style="padding:18px;margin-top:18px;max-width:900px"><h3 class="section-title" style="margin-top:0">应用分布</h3>';
      top.forEach(function (a) {
        h += '<div class="bar-row"><span>' + esc(appMeta(a).name) + '</span><div class="bar-track"><div class="bar-fill" style="width:' + Math.round(byApp[a] / max * 100) + '%"></div></div><b>' + byApp[a] + '</b></div>';
      });
      h += '</div>';
    }
    return h;
  }
  /* 应用列表不再只从时光轴记录推导。忽略规则、白名单与手动登记的应用
     都恒久留在列表里，删光某个应用的历史记录后仍可恢复忽略。 */
  function managedAppIds() {
    var ids = {};
    (db.apps || []).forEach(function (a) { ids[a.id] = 1; });
    db.records.forEach(function (r) { if (r.app) ids[r.app] = 1; });
    Object.keys(state.appRules || {}).forEach(function (k) { if (state.appRules[k] === 'ignore') ids[k] = 1; });
    (state.managedApps || []).forEach(function (k) { if (k) ids[k] = 1; });
    (state.whitelist || []).forEach(function (k) { if (k) ids[k] = 1; });
    /* 长按「移除管理界面」的条目 —— 只要记录还在它就一定会被上面的来源带回来，
       所以单独存一份隐藏名单挡住（重装后想让它回来，长按菜单里能恢复）。 */
    var hid = state.hiddenApps || [];
    return Object.keys(ids).filter(function (k) { return hid.indexOf(k) < 0; });
  }
  function viewApps() {
    var counts = {};
    db.records.forEach(function (r) { counts[r.app] = (counts[r.app] || 0) + 1; });
    var list = managedAppIds().map(function (id) { return { id: id, n: counts[id] || 0 }; });
    list.sort(function (a, b) { return b.n - a.n || String(a.id).localeCompare(String(b.id)); });
    var bl = db.status.notifyBlacklist || [];
    var h = pageHead('应用管理', '拉黑禁言一条龙',
      '<button class="btn" data-act="app-add-open">' + ic('plus') + '添加应用</button>');
    if (!list.length) h += empty('还没有管理的应用', '点右上角「添加应用」，从已安装应用中选择或手动输入包名。', 'grid');
    else h += '<div class="app-grid">' + list.map(function (a) {
      var ignored = state.appRules[a.id] === 'ignore', wl = state.whitelist.indexOf(a.id) >= 0;
      var managed = (state.managedApps || []).indexOf(a.id) >= 0;
      var blocked = bl.indexOf(a.id) >= 0;
      /* 卸载/重装后状态会变 —— 不是「没有图标」，而是这台手机当前没装 */
      var meta = appMeta(a.id);
      var gone = meta.installed === false;
      return '<div class="app-tile' + (gone ? ' gone' : '') + '" data-app="' + esc(a.id) + '">' + appIcon(a.id) +
        '<div><strong>' + esc(meta.name) + (gone ? '<span class="chip danger">未安装</span>' : '') + '</strong><span>' +
        a.n + ' 条记录' + (managed ? ' · 手动添加' : '') + (blocked ? ' · 通知已屏蔽' : '') +
        (gone ? ' · 装好并刷新后自动补图标' : '') + '</span></div>' +
        /* 通知黑名单开关前移到「采集白名单」之前，白名单改名 */
        '<button class="icon-btn sm bl-toggle ' + (blocked ? 'on danger' : '') + '" data-act="app-notify-block" data-id="' +
        esc(a.id) + '" title="' + (blocked ? '移出通知黑名单' : '加入通知黑名单') + '">' + ic(blocked ? 'bell-off' : 'bell') + '</button>' +
        '<button class="icon-btn sm ' + (wl ? 'on' : '') + '" data-act="app-whitelist" data-id="' + esc(a.id) + '" title="采集白名单">' + ic('shield-check') + '</button>' +
        '<button class="icon-btn sm ' + (ignored ? 'on' : '') + '" data-act="app-ignore" data-id="' + esc(a.id) + '" title="忽略">' + ic(ignored ? 'eye-slash' : 'eye') + '</button>' +
        (managed || gone ? '<button class="icon-btn sm" data-act="app-hide" data-id="' + esc(a.id) + '" title="从管理界面移除">' + ic('x') + '</button>' : '') +
        '</div>';
    }).join('') + '</div>';
    return h;
  }
  /* 长按应用卡片 → 管理菜单（已卸载的应用也能从这里彻底移出管理界面）。 */
  function appTileMenu(id) {
    var meta = appMeta(id);
    var n = db.records.filter(function (r) { return r.app === id; }).length;
    var blocked = (db.status.notifyBlacklist || []).indexOf(id) >= 0;
    ui.appMenuId = id;
    openSheet('<div class="sheet-head"><strong>' + esc(meta.name) + '</strong>' +
      '<button class="icon-btn" data-act="sheet-close">' + ic('x') + '</button></div>' +
      '<div class="ig-hint">' + esc(id) + (meta.installed === false ? ' · 这台手机当前没装' : '') +
      (n ? ' · ' + n + ' 条记录' : ' · 没有记录') + '</div>' +
      '<div class="action-list">' +
      '<button class="action-item" data-act="app-hide" data-id="' + esc(id) + '">' + ic('x') +
      '<span>从管理界面移除<small>记录保留，可在「添加应用」里恢复显示</small></span></button>' +
      (n ? '<button class="action-item danger" data-act="app-purge" data-id="' + esc(id) + '">' + ic('trash') +
        '<span>清除该应用的 ' + n + ' 条记录<small>不可恢复</small></span></button>' : '') +
      '<button class="action-item" data-act="app-notify-block" data-id="' + esc(id) + '">' + ic('ban') +
      '<span>' + (blocked ? '移出通知黑名单' : '加入通知黑名单') + '</span></button>' +
      '</div>' +
      '<div class="sheet-actions"><button class="btn" data-act="sheet-close">关闭</button></div>');
  }
  /* 添加应用弹窗：从已安装应用里搜索勾选，或直接输入包名 */
  function appAddRows() {
    var q = (ui.appAddQuery || '').toLowerCase();
    var list = (ui.appAddApps || []).filter(function (x) {
      if (!ui.appAddSystem && x.system) return false;
      return !q || (x.name || '').toLowerCase().indexOf(q) >= 0 || (x.pkg || '').toLowerCase().indexOf(q) >= 0;
    });
    if (!list.length) return '<p class="field-hint">没有匹配的应用，可在下方直接输入包名</p>';
    return list.map(function (x) {
      var on = !!ui.appAddSel[x.pkg];
      return '<button class="app-pick-row ' + (on ? 'on' : '') + '" data-act="app-add-toggle" data-id="' + esc(x.pkg) + '">' +
        (x.icon ? '<img src="' + esc(x.icon) + '" alt="">' : '<span class="app-ico">' + ic('grid') + '</span>') +
        '<span class="ap-meta"><strong>' + esc(x.name) + '</strong><small>' + esc(x.pkg) + '</small></span>' +
        '<span class="ap-check">' + (on ? ic('check') : '') + '</span></button>';
    }).join('');
  }
  /* 应用列表读取可能耗时（首次尤其）—— 先把选择界面弹出来并显示转圈，
     再异步读取填充，避免「点了没反应」的错觉。 */
  function appPickLoading(text) {
    return '<div class="app-pick-loading"><span class="app-pick-spin"></span>' +
      '<span>' + esc(text || '正在读取应用列表…') + '</span></div>';
  }
  var APPS_CACHE_MS = 60000;
  function availableApps(force) {
    var now = Date.now();
    if (!force && ui.appsAvailCache && (now - (ui.appsAvailAt || 0)) < APPS_CACHE_MS)
      return ui.appsAvailCache;
    try { ui.appsAvailCache = (act('apps.available', {}) || {}).apps || []; }
    catch (e) { ui.appsAvailCache = []; }
    ui.appsAvailAt = now;
    return ui.appsAvailCache;
  }
  function appAddSheet() {
    ui.appAddQuery = ''; ui.appAddSel = {}; ui.appAddSystem = false; ui.appAddApps = [];
    openSheet('<div class="sheet-head"><strong>添加应用到管理列表</strong>' +
      '<button class="icon-btn" data-act="sheet-close">' + ic('x') + '</button></div>' +
      '<div class="sheet-scroll"><input id="app-add-q" class="text-input app-pick-search" placeholder="搜索应用名称或包名">' +
      '<div class="app-pick-sys"><span>包含系统应用</span>' +
      '<button class="switch" type="button" data-act="app-add-system" aria-label="包含系统应用"></button></div>' +
      '<div id="app-add-list" class="pick-list">' + appPickLoading() + '</div>' +
      '<div class="app-add-manual"><input id="app-add-pkg" class="text-input" placeholder="或直接输入包名，如 com.example.app">' +
      '<button class="btn" data-act="app-add-manual">添加</button></div></div>' +
      '<div class="sheet-actions">' +
      ((state.hiddenApps || []).length
        ? '<button class="btn" data-act="app-unhide">恢复已隐藏 ' + state.hiddenApps.length + ' 个</button>' : '') +
      '<button class="btn" data-act="sheet-close">取消</button>' +
      '<button class="btn primary" data-act="app-add-confirm">' + ic('plus') + '加入管理</button></div>');
    setTimeout(function () {
      ui.appAddApps = availableApps();
      var box = document.getElementById('app-add-list');
      if (box) box.innerHTML = appAddRows();
      var q = document.getElementById('app-add-q');
      if (q) q.addEventListener('input', function () {
        ui.appAddQuery = q.value.trim();
        var b2 = document.getElementById('app-add-list');
        if (b2) b2.innerHTML = appAddRows();
      });
    }, 30);
  }

  function registerManagedApp(pkg, quiet) {
    var r = act('apps.add', { pkg: pkg }) || {};
    if (r.ok === false) { toast(r.msg || '添加失败', 'warn'); return; }
    var key = r.id || pkg;
    if (state.managedApps.indexOf(key) < 0) state.managedApps.push(key);
    save();
    /* 没装的应用没有图标可画，直接说清楚，别让用户对着一块空白找原因 */
    if (!quiet) {
      closeSheet(); reload(); render();
      toast(r.msg || ('已加入管理列表：' + key), r.installed === false ? 'warn' : '');
    } else if (r.installed === false) {
      toast('已加入，但这台手机当前没装 ' + key + '（图标与名称等装好后自动补上）', 'warn');
    }
  }

  /* ----------------  通用：来源标注 / 来源筛选 / 快速滑块 ---------------- */
  function srcDot(x) { return ''; }
  function srcBar() {
    var opts = [['all', '全部来源'], ['local', '本机']];
    return '<div class="src-row" data-keep-scroll="src" data-glide="src">' + opts.map(function (o) {
      return '<button class="src-chip ' + (ui.srcFilter === o[0] ? 'on' : '') +
        '" data-act="src-pick" data-id="' + esc(o[0]) + '">' + esc(o[1]) + '</button>';
    }).join('') + '</div>';
  }
  function srcFiltered(list) {
    if (!ui.srcFilter || ui.srcFilter === 'all') return list;
    if (ui.srcFilter === 'local') return list.filter(function (x) { return !x.src; });
    return list.filter(function (x) { return x.src === ui.srcFilter; });
  }

  function settingRow(it) {
    var v = state.settings[it.key] !== undefined ? state.settings[it.key] : it.def;
    /* 「清除缓存」要把真实缓存体积写进说明。这段原来放在 case 'info' 里，
       但 cacheClear 是 button 类型，永远走不到 —— 现在提前算好。 */
    if (it.key === 'cacheClear') {
      it = Object.assign({}, it);
      it.desc = '当前 ' + ((db.status && db.status.cacheSize) || '0 KB') +
        ' · 临时文件、缩略图与解码缓存';
    }
    var ctrl = '';
    switch (it.type) {
      case 'toggle':
        ctrl = '<button class="switch ' + (v ? 'on' : '') + '" data-act="setting-toggle" data-key="' + it.key + '" aria-label="切换"></button>'; break;
      case 'select': {
        var cur = String(v), curLabel = String(it.def);
        (it.options || []).forEach(function (o) { if (String(o[0]) === cur) curLabel = o[1]; });
        /* 配色风格带图标预览——选项就是一台小小的桌面 */
        var isPal = it.key === 'palette';
        ctrl = '<button class="set-select-btn' + (isPal ? ' with-logo' : '') + '" data-act="setting-select-open" data-key="' + it.key + '">' +
          (isPal ? paletteLogoSVG(cur, 20) : '') +
          '<span>' + esc(curLabel) + '</span>' + ic('chevron-down') + '</button>';
        if (ui.setPopFor === it.key) {
          ctrl += '<div class="dir-pop set-pop' + (isPal ? ' pal-pop' : '') + '" data-no-swipe><div class="dir-pop-t">' + esc(it.label || '') + '</div>' +
            (it.options || []).map(function (o) {
              return '<button class="' + (String(o[0]) === cur ? 'on' : '') + '" data-act="setting-select-pick" data-key="' +
                it.key + '" data-id="' + esc(o[0]) + '">' +
                (isPal ? paletteLogoSVG(o[0], 24) : '') +
                '<span>' + esc(o[1]) + '</span></button>';
            }).join('') + '</div>';
        }
        break;
      }
      case 'segmented':
        ctrl = '<div class="seg">' + (it.options || []).map(function (o) {
          return '<button class="' + (String(v) === String(o[0]) ? 'on' : '') + '" data-act="setting-seg" data-key="' + it.key + '" data-id="' + esc(o[0]) + '">' + esc(o[1]) + '</button>';
        }).join('') + '</div>'; break;
      case 'range':
        ctrl = '<div class="range-wrap"><input type="range" min="' + it.min + '" max="' + it.max + '" value="' + v + '" data-act="setting-range" data-key="' + it.key + '" data-unit="' + esc(it.unit || '') + '"><b>' + v + it.unit + '</b></div>'; break;
      case 'text': case 'password':
        ctrl = '<input class="text-input" type="' + (it.type === 'password' ? 'password' : 'text') + '" value="' + esc(v) + '" placeholder="' + esc(it.placeholder || '') + '" data-act="setting-text" data-key="' + it.key + '">'; break;
      case 'color':
        ctrl = (it.options || []).map(function (o) {
          return '<button class="color-dot ' + (v === o[0] ? 'on' : '') + '" style="background:' + o[1] + '" data-act="setting-color" data-key="' + it.key + '" data-id="' + o[0] + '" title="' + o[0] + '"></button>';
        }).join(''); break;
      case 'button':
        ctrl = '<button class="btn ' + (it.danger ? 'danger' : '') + '" data-act="setting-button" data-id="' + it.key + '" data-key="' + it.key + '">' +
          (it.iconBtn ? ic(it.iconBtn) : '') +
          esc(it.button || '打开') + '</button>';
        if (it.extraBtn) {
          ctrl = '<button class="btn ' + (it.extraBtn.danger ? 'danger' : '') +
            '" data-act="setting-button" data-id="' + it.extraBtn.act + '">' +
            esc(it.extraBtn.label) + '</button>' + ctrl;
        }
        break;
      case 'info':
        var badge = it.badge || '';
        if (it.key === 'serviceStatus') badge = db.status.service ? '已连接' : '未开启';
        if (it.key === 'notifyStatus') badge = (B && !db.status.notifyPermission) ? '未开启' : (B ? '已连接' : '预览');
        if (B && it.key === 'serviceStatus') badge = db.status.service ? '已连接' : '未开启';
        if (B && it.key === 'notifyStatus') badge = db.status.notifyPermission ? '已连接' : '未开启';
        if (it.key === 'postNotifStatus') badge = db.status.postNotif === false ? '未开启' : '已开启';
        if (it.key === 'pinBackupInfo') badge = db.status.pinBackupReady ? 'PIN 已设置' : '未设置 PIN';
        if (it.key === 'lanLocalInfo') badge = (db.status.lan && db.status.lan.code) || '未生成';
        var badgeCls = /已连接|已开启|已保护|正常|本机|已设置|已同步|已下载|已上传/.test(badge) ? 'ok'
          : /未开启|未设置|未启用|失败/.test(badge) ? 'warn' : '';
        ctrl = it.link
          ? '<button class="badge link ' + badgeCls + '" data-act="auth.open" data-id="' + esc(it.link) + '">' + esc(badge) + ' ›</button>'
          : '<span class="badge ' + badgeCls + '">' + esc(badge) + '</span>';
        break;
    }
    return '<div class="set-row" data-setting="' + it.key + '"><div class="set-label"><strong>' + esc(it.label || '') + '</strong>' +
      (it.desc ? '<span title="' + esc(it.desc) + '">' + esc(it.desc) + '</span>' : '') + '</div><div class="set-control">' + ctrl + '</div></div>';
  }
  /* 技术栈只显示项目名字，一行紧凑排列；不再带说明文本与两行结构。 */
  function techStackHTML() {
    return '<div class="card tech-card"><div class="tech-head">' +
      '<span class="tech-ico">' + ic('terminal') + '</span>' +
      '<div><strong>技术栈</strong></div></div>' +
      '<div class="tech-chips">' + D.TECH_STACK.map(function (x) {
        return '<span class="tech-chip">' + esc(x) + '</span>';
      }).join('') + '</div></div>';
  }
  /** 被停用的工具 kind 列表（存 state.settings.toolOff，原生按同一份数据过滤分区）。 */
  /** 工具结果卡的文字色 / 底色 —— 直接复用通知那套调色盘（色块点开就是色轮）。
      这两行的说明文字在窄屏会被右侧控件挤到遮挡，直接去掉，只留标题。 */
  function viewSettings() {
    var h = pageHead('设置', '所有更改即时生效并保存在本机' + (ui.cleanupInfo ? ' · ' + esc(ui.cleanupInfo) : ''));
    h += '<div class="settings">' + D.SETTING_GROUPS.map(function (g) {
      /* 这一组里有展开的下拉时，卡片要放开裁剪并抬高层级，
         否则 .set-group 的 overflow:hidden 会把下拉菜单齐边切掉。 */
      var open = (g.items || []).some(function (it) { return it.key === ui.setPopFor; });
      /* 分组头统一用线性图标（ic），不再单独塞一枚彩色圆形 logo —— 和其他分组不搭。 */
      var headIcon = ic(g.icon);
      return '<section class="set-group' + (open ? ' pop-open' : '') + '"><div class="set-head">' + headIcon + '<div><strong>' + esc(g.title) + '</strong><span>' + esc(g.desc) + '</span></div></div>' +
        g.items.map(settingRow).join('') + '</section>';
    }).join('') + '</div>';
    return h;
  }
  /* ---------------------------------------------------------- 合规内容 */
  /* 只列「真的打包了源码 / 二进制」的第三方项目。
     只做设计参考（ya-webadb、xterm.js、plain-app）与构建工具链（SDK、NDK、javac）
     不再占用许可证列表；名称后也不写用途括号。 */
  var LICENSES = [
    ['Android Open Source Project', 'https://source.android.com', 'Apache-2.0'],
    ['SQLite', 'https://www.sqlite.org', 'Public Domain'],
    ['Conscrypt', 'https://github.com/google/conscrypt', 'Apache-2.0'],
    ['Shizuku API', 'https://github.com/RikkaApps/Shizuku-API', 'Apache-2.0'],
    ['SyncClipboard', 'https://github.com/Jeric-X/SyncClipboard', 'MIT']
  ];
  function privacyPolicyHTML() {
    return '<div class="policy-body">' +
      '<p>本政策说明拾光机（Rewind，包名 app.rewind.tm）如何处理你在使用中产生的数据。本软件由个人开发者维护，不含广告、不含第三方统计或埋点 SDK，也不建立用户账号，所有功能默认在本机完成。</p>' +
      '<h4>一、我们收集什么</h4>' +
      '<p>在你主动开启相应功能后，软件会在本机保存：输入过的文字及其逐帧变化、通知标题与正文、你手动保存的常用片段、应用管理规则（白名单、忽略与通知黑名单）以及界面偏好设置。所有内容只写入本设备私有目录（SQLite 数据库与应用私有偏好），开发者无法访问，也不会自动上传。</p>' +
      '<h4>二、系统权限的用途</h4>' +
      '<p>「无障碍服务」用于读取文本框变化以生成输入记录、识别当前应用名称；「通知使用权」仅用于归档通知；「通知显示权限」仅用于把归档通知恢复到通知栏；「电池优化白名单」用于避免系统冻结后台采集服务。你可以在系统设置中随时关闭上述权限，关闭后对应功能立即停止，已保存的数据不会被自动上传或删除。</p>' +
      '<h4>三、网络与第三方</h4>' +
      '<p>默认不联网，也不集成第三方统计、广告或推送组件。只有你主动开启「设置 → SyncClipboard 同步」后，软件才会按你填写的地址与间隔访问你自己的服务器 /SyncClipboard.json（及同源 /file 附件接口）；账号密码在本机加密保存，以 Basic Auth 发送，服务端为 http:// 时内容走明文，请只在可信网络使用。数据不经过任何由开发者运营的服务器。备份只在你点击「立即导出」时写入本机文件系统，是否转移到别处由你自行决定。</p>' +
      '<h4>四、加密与凭据</h4>' +
      '<p>导出与自动备份使用 REWIND1 容器（PBKDF2-HMAC-SHA256 120,000 次派生 + AES-256-GCM），口令为你的 6–8 位应用锁 PIN。应用内 PIN 锁是本机界面实现，不依赖系统锁屏接口，也可叠加设备生物识别。PIN 只保存在本机，开发者无法找回，遗失后加密备份无法解密。</p>' +
      '<h4>五、保留与删除</h4>' +
      '<p>通知记录的保留时长与时光轴、通知笺的最大记录数由你在「设置 → 存储与清理」中分别决定；已收藏的记录不参与自动清理。「清除全部记录」会立即从本机删除对应内容，卸载应用即删除全部本机数据；如需先留存，请使用加密导出。</p>' +
      '<h4>六、儿童与变更</h4>' +
      '<p>本软件不面向 13 岁以下儿童，也不会主动收集可识别个人身份的信息。政策调整会在关于页更新，重大变更会在应用内提示。</p>' +
      '<h4>七、联系</h4>' +
      '<p>如有隐私相关疑问，可通过关于页「捐赠」二维码所附的开发者渠道反馈；导出「详细日志」可协助排查，日志仅含诊断事件，不含输入正文、通知内容与账号密码。</p>' +
      '</div>';
  }
  function openPrivacyPolicy() {
    openSheet('<div class="sheet-head"><strong>隐私政策</strong>' +
      '<button class="icon-btn" data-act="sheet-close">' + ic('x') + '</button></div>' +
      '<div class="sheet-scroll">' + privacyPolicyHTML() + '</div>' +
      '<div class="sheet-actions"><button class="btn primary" data-act="sheet-close">我已了解</button></div>');
  }
  /* 用户协议 —— 使用条款与免责声明，和隐私政策分开放，避免把「怎么用」写进「怎么处理数据」。 */
  function termsHTML() {
    return '<div class="policy-body">' +
      '<p>本协议是你与拾光机（Rewind，包名 app.rewind.tm）之间的使用约定。安装、打开或继续使用本软件，即表示你已阅读并同意以下条款；如不同意，请停止使用并卸载。</p>' +
      '<h4>一、软件性质</h4>' +
      '<p>本软件由个人开发者免费提供，按「现状」交付，不承诺任何形式的商业可用性、无缺陷或不间断运行。源码公开便于审阅与自行构建，但不代表提供运维、定制或数据恢复服务。</p>' +
      '<h4>二、你的责任</h4>' +
      '<p>你应在自己拥有或已获得明确授权的设备上使用本软件。不得利用本软件窥探他人隐私，不得用于任何违法用途。因误操作、越权使用或违反当地法律法规产生的后果，由你自行承担。</p>' +
      '<h4>三、数据与备份</h4>' +
      '<p>所有记录保存在本机，开发者无法访问、也无法替你找回。卸载应用、清除数据、忘记应用锁 PIN、加密备份口令遗失，都可能导致数据永久丢失。请自行定期导出加密备份并妥善保管口令。</p>' +
      '<h4>四、权限与系统行为</h4>' +
      '<p>无障碍服务、通知使用权、通知显示权限等能力只在你主动开启后生效，关闭后对应功能立即停止。部分系统（如 MIUI / HyperOS）会限制后台运行或自启动，本软件无法保证在所有机型上行为一致。</p>' +
      '<h4>五、免责声明</h4>' +
      '<p>在适用法律允许的最大范围内，开发者不对使用或无法使用本软件所造成的任何间接、附带、特殊或后果性损失负责，包括但不限于数据丢失、设备损坏与业务中断。若你所在地区不允许排除默示担保，则以当地法律为准。</p>' +
      '<h4>六、开源组件</h4>' +
      '<p>本软件包含若干第三方开源组件，其许可证见「开源许可证」。这些组件由各自作者按原许可证提供，与本协议不冲突；涉及组件的权利主张应向对应作者提出。</p>' +
      '<h4>七、协议变更与终止</h4>' +
      '<p>协议可能随版本更新调整，更新后会在关于页展示。你可以随时停止使用并卸载本软件来终止本协议；终止后第一至五条仍然有效。</p>' +
      '</div>';
  }
  function openTermsSheet() {
    openSheet('<div class="sheet-head"><strong>用户协议</strong>' +
      '<button class="icon-btn" data-act="sheet-close">' + ic('x') + '</button></div>' +
      '<div class="sheet-scroll">' + termsHTML() + '</div>' +
      '<div class="sheet-actions"><button class="btn primary" data-act="sheet-close">我已了解</button></div>');
  }
  /* 致谢：只说灵感与设计参考，并明确未使用对方代码。 */
  function thanksSheet() {
    var items = [
      ['Type Machine', '本项目为灵感来源。本应用的「时光轴」是它的开源重写实现，未使用其任何代码。'],
      ['QuickClipboard', '「剪切板」页的交互设计参考，未使用其任何代码。']
    ];
    openSheet('<div class="sheet-head"><strong>致谢</strong>' +
      '<button class="icon-btn" data-act="sheet-close">' + ic('x') + '</button></div>' +
      '<div class="ig-hint">' + esc('以下项目提供了灵感与设计参考；本应用为独立实现，未使用其任何代码。') + '</div>' +
      '<div class="sheet-scroll"><div class="ig-list">' +
      items.map(function (x) {
        return '<div class="ig-row"><div class="al-txt"><strong>' + esc(x[0]) + '</strong>' +
          '<small>' + esc(x[1]) + '</small></div></div>';
      }).join('') + '</div></div>' +
      '<div class="sheet-actions"><button class="btn" data-act="sheet-close">关闭</button></div>');
  }
  function openLicenseSheet() {
    openSheet('<div class="sheet-head"><strong>开源许可证</strong>' +
      '<button class="icon-btn" data-act="sheet-close">' + ic('x') + '</button></div>' +
      '<div class="sheet-scroll"><div class="license-list">' + LICENSES.map(function (x) {
        return '<div class="license-row"><div class="license-meta"><strong>' + esc(x[0]) + '</strong>' +
          '<a href="' + esc(x[1]) + '" target="_blank" rel="noopener">' + esc(x[1]) + '</a></div>' +
          '<span class="license-badge">' + esc(x[2]) + '</span></div>';
      }).join('') + '</div></div>' +
      '<div class="sheet-actions"><button class="btn primary" data-act="sheet-close">我已了解</button></div>');
  }
  /* 关于页液态背景：2 主 + 2 辅 + 1 中性，固定五色。
     主色取品牌青蓝与紫，辅助色取金橙与玫红，中性色收住边缘；
     色相跨度约 60–80° 一段，单层渐变不会出现旧版那种青/金/紫三块互叠的浊色。 */
  var ABOUT_LIQUID_COLORS = ['#1BA9BE', '#8B5CF6', '#D4890A', '#DB3A72', '#8E9BAB'];

  /* ── 关于页色相与滚动淡出 ──
     色相 H 只驱动标题与图标，24 秒一圈、每 60ms 写一次 --about-h；
     背景五色渐变的流动交给 CSS 的 background-position 动画，两者不再叠成一层。
     滚动淡出：--about-fade 从 1 线性降到 0（300px 走完），背景只占首屏，
     往下划时彩色随之消失，正文区恢复白底。深色主题完全停用，由 CSS 恢复原横幅。 */
  var ABOUT_HUE = { timer: 0, t0: 0, base: 262, period: 24000, scroll: 0 };
  /** 纯函数：已过毫秒 → 当前基准色相（0-360）。 */
  function aboutHueAt(ms) {
    var m = ms % ABOUT_HUE.period;
    if (m < 0) m += ABOUT_HUE.period;
    return (ABOUT_HUE.base + m / ABOUT_HUE.period * 360) % 360;
  }
  /** 纯函数：滚动距离 → 背景不透明度系数（0-1）。 */
  function aboutFadeAt(top) {
    var t = (top || 0) / 300;
    if (t < 0) t = 0;
    if (t > 1) t = 1;
    return 1 - t;
  }
  function stopAboutHue() {
    if (ABOUT_HUE.timer) { clearInterval(ABOUT_HUE.timer); ABOUT_HUE.timer = 0; }
    if (ABOUT_HUE.scroll) {
      var v = $('#view');
      if (v) v.removeEventListener('scroll', ABOUT_HUE.scroll);
      ABOUT_HUE.scroll = 0;
    }
  }
  function startAboutHue() {
    var host = document.querySelector('.about-liquid');
    if (!host) { stopAboutHue(); return; }
    var dark = document.documentElement.getAttribute('data-theme') === 'dark';
    var reduced = document.documentElement.getAttribute('data-reduce-motion') === 'true';
    stopAboutHue();
    /* 深色主题：不启动色相、不绑滚动，CSS 里已把渐变背景隐藏并恢复原横幅。 */
    if (dark) return;
    host.style.setProperty('--about-fade', '1');
    var v = $('#view');
    if (v) {
      ABOUT_HUE.scroll = function () {
        if (!host.isConnected || ui.view !== 'about') { stopAboutHue(); return; }
        host.style.setProperty('--about-fade', aboutFadeAt(v.scrollTop).toFixed(3));
      };
      v.addEventListener('scroll', ABOUT_HUE.scroll, { passive: true });
      ABOUT_HUE.scroll();
    }
    if (!ABOUT_HUE.t0) ABOUT_HUE.t0 = Date.now();
    if (reduced) {
      host.style.setProperty('--about-h', String(ABOUT_HUE.base));
      return;
    }
    function tick() {
      if (!host.isConnected || ui.view !== 'about') { stopAboutHue(); return; }
      host.style.setProperty('--about-h', aboutHueAt(Date.now() - ABOUT_HUE.t0).toFixed(1));
    }
    tick();
    ABOUT_HUE.timer = setInterval(tick, 60);
  }

  /* R276：GitHub Releases 更新检测 —— 点版本信息行触发，拉取最新 release 对比版本 */
  var UPDATE_API = 'https://api.github.com/repos/Snowix/Rewind/releases/latest';
  function verNums(v) {
    var m = String(v || '').match(/(\d+)\.(\d+)\.(\d+)/);
    return m ? [parseInt(m[1], 10), parseInt(m[2], 10), parseInt(m[3], 10)] : [0, 0, 0];
  }
  function verGreater(a, b) {
    var x = verNums(a), y = verNums(b);
    for (var i = 0; i < 3; i++) if (x[i] !== y[i]) return x[i] > y[i];
    return false;
  }
  function checkUpdate() {
    var cur = (db.status && db.status.version) ? String(db.status.version) : '1.1.0';
    openSheet('<div class="sheet-head"><strong>检测更新</strong>' +
      '<span class="spacer" style="flex:1"></span>' +
      '<button class="icon-btn" data-act="sheet-close">' + ic('x') + '</button></div>' +
      '<div class="sheet-scroll"><div class="update-check-box" id="update-box">' +
      '<div class="update-checking">' + ic('refresh') + '<span>正在检查 GitHub 更新…</span></div>' +
      '<p class="update-cur">当前版本：' + esc(cur.replace(/\s*(dev|debug)\s*$/i, '')) + '</p>' +
      '</div></div>');
    var box = document.getElementById('update-box');
    var timer = setTimeout(function () {
      if (box && box.querySelector('.update-checking'))
        box.innerHTML = '<p class="update-err">检查超时，请检查网络后重试。</p>';
    }, 15000);
    try {
      fetch(UPDATE_API, { headers: { 'Accept': 'application/vnd.github+json' } })
        .then(function (r) { if (!r.ok) throw new Error('HTTP ' + r.status); return r.json(); })
        .then(function (j) {
          clearTimeout(timer);
          if (!box) return;
          var tag = j.tag_name || '';
          var name = j.name || tag;
          var published = j.published_at ? String(j.published_at).slice(0, 10) : '';
          var notes = j.body || '（该版本未填写更新说明）';
          var htmlUrl = j.html_url || 'https://github.com/Snowix/Rewind/releases';
          var hasNew = verGreater(tag, cur);
          var apkUrl = '';
          (j.assets || []).forEach(function (a) {
            if (a && a.name && /\.apk$/i.test(a.name) && !apkUrl) apkUrl = a.browser_download_url || '';
          });
          box.innerHTML =
            '<div class="update-result ' + (hasNew ? 'has-new' : '') + '">' +
            '<div class="update-tag">' + (hasNew ? '发现新版本' : '已是最新版本') + '</div>' +
            '<h3>' + esc(name || tag || '最新版本') + '</h3>' +
            (published ? '<p class="update-date">发布于 ' + esc(published) + '</p>' : '') +
            '<div class="update-notes">' + esc(notes).replace(/\n/g, '<br>') + '</div>' +
            '<div class="update-btns">' +
            (hasNew && apkUrl ? '<button class="btn primary" data-act="open.url" data-url="' + esc(apkUrl) + '">' + ic('download') + '下载更新</button>' : '') +
            '<button class="btn" data-act="open.url" data-url="' + esc(htmlUrl) + '">' + ic('github') + '查看更新说明</button>' +
            '</div></div>';
        })
        .catch(function (e) {
          clearTimeout(timer);
          if (box) box.innerHTML = '<p class="update-err">检查失败：' + esc(e && e.message ? e.message : '网络不可用') +
            '<br><br><button class="btn" data-act="open.url" data-url="https://github.com/Snowix/Rewind/releases">打开 Releases 页面</button></p>';
        });
    } catch (e) {
      clearTimeout(timer);
      if (box) box.innerHTML = '<p class="update-err">检查失败：' + esc(e && e.message ? e.message : '未知错误') + '</p>';
    }
  }

  function viewAbout() {
    var ver = (db.status && db.status.version) ? String(db.status.version) : '1.0.0';
    var isDev = /dev|debug/i.test(ver);
    var verLine = 'v' + esc(ver.replace(/\s*(dev|debug)\s*$/i, '')) + (isDev ? ' · 开发版' : '');
    var liquid = 'linear-gradient(115deg,' + ABOUT_LIQUID_COLORS
      .map(function (hex) { return 'color-mix(in srgb, ' + hex + ' 48%, transparent)'; })
      .join(',') + ')';
    return '<div class="about about-liquid" style="--liquid-gradient:' + liquid +
      ';--about-h:' + ABOUT_HUE.base + ';--about-fade:1">' +
      '<div class="about-liquid-bg" aria-hidden="true"></div>' +
      '<div class="about-hero"><div class="brand-mark">' + ic('rewind') + '</div>' +
      '<div><h2>拾光机 · Rewind</h2><p>把过去的时光，还给未来的自己</p></div></div>' +
      '<div class="card about-card about-ver"><div class="about-ver-row check-update-row" data-act="check-update" title="点击检测 GitHub 上的新版本">' +
      '<strong>版本信息</strong><span class="ver-num">' + verLine + '</span><span class="spacer"></span>' +
      '<button class="icon-btn gh-btn" data-act="about-github" data-stop="1" title="GitHub · 项目开源地址" aria-label="GitHub 开源地址">' +
      ic('github') + '</button></div>' +
      (isDev ? '<p class="ver-hint">开发版用于验证新功能，行为可能与正式版不同；正式版由同一份源码以 release 模式构建。</p>' : '') +
      '</div>' +
      '<div class="card about-card"><h3>关于拾光机</h3>' +
      '<p>拾光机（Rewind）是一台装进口袋的时光机：它借无障碍服务在后台安静记下你敲过的字与收到的通知，' +
      '需要时按时间、按应用或按关键词就能翻回来，重新复制、再次使用，或者变成一段可引用的摘要。' +
      '默认全部数据只保存在本机、不需要账号；只有你主动开启 SyncClipboard 后才会访问自己填写的服务器。</p>' +
      '<div class="feat-grid">' +
      '<div class="feat">' + ic('timeline') + '<div><strong>时光轴</strong><span>逐帧输入记录，误删文档也不怕</span></div></div>' +
      '<div class="feat">' + ic('bell') + '<div><strong>通知笺</strong><span>按应用与时间归档，可一键恢复到通知栏</span></div></div>' +
      '<div class="feat">' + ic('clipboard') + '<div><strong>剪切板</strong><span>复制过的文字自动成记录，可选同步到自己的服务器</span></div></div>' +
      '<div class="feat">' + ic('layers') + '<div><strong>摘要集</strong><span>随手存下的文字，可分组、排序与多选</span></div></div>' +
      '<div class="feat">' + ic('grid') + '<div><strong>应用管理</strong><span>按应用查看记录、白名单与通知屏蔽</span></div></div>' +
      '<div class="feat">' + ic('chart') + '<div><strong>洞察</strong><span>基于真实记录的活跃度与应用分布</span></div></div>' +
      '<div class="feat">' + ic('shield') + '<div><strong>加密备份</strong><span>PIN 派生密钥，AES-256-GCM 保护导出文件</span></div></div>' +
      '</div></div>' +
      techStackHTML() +
      '<div class="card about-card"><h3>隐私及许可</h3>' +
      '<button class="about-link" data-act="about-policy"><span class="al-txt"><strong>隐私政策</strong>' +
      '<span>数据范围、权限用途、加密与删除方式 · 点击查看</span></span>' + ic('chevron-right') + '</button>' +
      '<button class="about-link" data-act="about-terms"><span class="al-txt"><strong>用户协议</strong>' +
      '<span>使用条款、责任边界与免责声明 · 点击查看</span></span>' + ic('chevron-right') + '</button>' +
      '<button class="about-link" data-act="about-license"><span class="al-txt"><strong>开源许可证</strong>' +
      '<span>' + LICENSES.length + ' 项 · 点击查看</span></span>' + ic('chevron-right') + '</button>' +
      '<button class="about-link" data-act="about-thanks"><span class="al-txt"><strong>致谢</strong>' +
      '<span>灵感来源与设计参考 · 点击查看</span></span>' + ic('chevron-right') + '</button>' +
      '</div>' +
      '<div class="card about-card donate-card"><h3>捐赠</h3>' +
      '<div class="qr-wrap"><img class="reward-qr" src="reward_qrcode.png" alt="赞赏码"></div>' +
      '<p class="donate-tip">长按保存二维码，从微信「扫一扫」的相册中识别，支持持续开发</p></div></div>';
  }

  /* Shizuku 授权面板：剪切板后台读取依赖它的 shell 身份。
     Android 10+ 普通应用在后台读剪贴板会被系统直接拒绝，只有 shell 不受限制。 */
  function shizukuSheet() {
    ui.shizukuOpen = true;
    var st = act('shizuku.status', {}) || {};
    var rows = [
      ['Shizuku 应用', st.installed ? '已安装' : '未安装'],
      ['服务状态', st.alive ? '正在运行' : '未运行'],
      ['本应用授权', st.granted ? '已授权' : '未授权'],
      ['执行身份', st.alive ? (Number(st.uid) === 0 ? 'root' : 'shell（UID 2000）') : '—']
    ];
    var acts = '';
    if (!st.installed) {
      acts = '<button class="btn primary" data-act="shizuku-request">' + ic('download') + '去下载</button>';
    } else if (st.granted) {
      acts = '<button class="btn" data-act="shizuku-open">' + ic('external') + '打开 Shizuku</button>';
    } else {
      acts = (!st.alive ? '<button class="btn" data-act="shizuku-open">' + ic('external') + '打开 Shizuku</button>' : '') +
        '<button class="btn primary" data-act="shizuku-request">' + ic('shield-check') + '请求授权</button>';
    }
    openSheet('<div class="sheet-head"><strong>Shizuku</strong>' +
      '<button class="icon-btn" data-act="sheet-close">' + ic('x') + '</button></div>' +
      '<div class="sheet-scroll">' +
      '<p class="ig-hint">授权后，剪切板改用 Shizuku 的 shell 身份在后台读取 —— ' +
      '系统对后台普通应用的限制不再生效，锁屏或停留在其他应用时复制也能记录。</p>' +
      '<div class="cleanup-list">' + rows.map(function (r) {
        return '<div class="cleanup-row"><span class="cr-txt"><strong>' + esc(r[0]) +
          '</strong><small>' + esc(r[1]) + '</small></span></div>';
      }).join('') + '</div>' +
      '<p class="ig-hint">' + esc(st.status || '正在读取状态…') + '</p>' +
      '<p class="ig-hint">没装 Shizuku 也能用：剪切板只在应用前台时读取；' +
      '后台复制会延迟到下次回到应用时补记。</p>' +
      '</div><div class="sheet-actions">' + acts + '</div>');
  }

  function cleanupSheet() {
    var r = act('cleanup.categories', {});
    var cats = (r && r.categories) || [];
    ui.cleanupPick = {};
    openSheet('<div class="sheet-head"><strong>手动清理</strong>' +
      '<button class="icon-btn" data-act="sheet-close">' + ic('x') + '</button></div>' +
      '<div class="sheet-scroll"><div class="cleanup-list">' + cats.map(function (c) {
        return '<div class="cleanup-row" data-act="cleanup-toggle" data-id="' + esc(c.key) + '">' +
          '<span class="cbox"></span><span class="cr-txt"><strong>' + esc(c.label) +
          '</strong><small>' + esc(c.desc) + '</small></span><b>' + esc(c.count) + '</b></div>';
      }).join('') + '</div></div>' +
      '<div class="sheet-actions"><button class="btn" data-act="cleanup-all">全选</button>' +
      '<button class="btn primary" data-act="cleanup-run">' + ic('trash') + '清理所选</button></div>');
  }

  function diffHTML(cur, prev) {
    if (B) { try { var h = B.diff(prev || '', cur || ''); if (h) return h; } catch (e) {} }
    var a = Array.from(prev || ''), b = Array.from(cur || ''), i = 0;
    while (i < a.length && i < b.length && a[i] === b[i]) i++;
    return esc(b.slice(0, i).join('')) + '<ins>' + esc(b.slice(i).join('')) + '</ins>';
  }
  function stopReplay() {
    if (ui.replay.timer) { clearInterval(ui.replay.timer); ui.replay.timer = null; }
    ui.replay.playing = false;
  }
  function renderDetail() {
    var box = $('#detail');
    /* 详情侧栏和左边导航用同一套「滑入滑出」。
       以前的顺序是「清空 innerHTML + 去掉 .open」同时做 —— 一旦 innerHTML 为空，
       `.drawer-right:empty{display:none}` 立刻生效，滑出动画根本没机会播；
       打开时又从 display:none 直接变成 flex，于是看起来是「啪一下出现」。
       现在：先只去掉 .open 让 transform 归位，等动画跑完再清空内容；
       打开时先填内容并强制一次重排，下一帧再加 .open。 */
    if (ui.detailClearT) { clearTimeout(ui.detailClearT); ui.detailClearT = 0; }
    if (!ui.detail) {
      box.classList.remove('open');
      var sc = $('#scrim'); if (sc) sc.classList.remove('on');
      ui.detailClearT = setTimeout(function () {
        if (!ui.detail) box.innerHTML = '';
        ui.detailClearT = 0;
      }, 340);
      return;
    }
    var r = find(db.records, ui.detail);
    if (!r) {
      ui.detail = null;
      box.classList.remove('open');
      ui.detailClearT = setTimeout(function () { if (!ui.detail) box.innerHTML = ''; }, 340);
      return;
    }
    var v = r.versions && r.versions.length ? r.versions : [r.text];
    if (ui.replay.id !== r.id) { ui.replay.id = r.id; ui.replay.idx = v.length - 1; stopReplay(); }
    var idx = Math.min(ui.replay.idx, v.length - 1), cur = v[idx] || '', prev = idx > 0 ? v[idx - 1] : '';
    var tags = (r.tags || []).map(function (t) {
      return '<span class="tag-item">' + esc(t) + '<button data-act="tag-del" data-id="' + esc(t) + '">' + ic('x') + '</button></span>';
    }).join('');
    box.innerHTML = '<div class="detail-head"><button class="icon-btn" data-act="detail-close">' + ic('x') + '</button><strong>记录详情</strong>' +
      '<button class="icon-btn ' + (r.starred ? 'on starred' : '') + '" data-act="detail-star" title="收藏">' + ic('star') + '</button></div>' +
      '<div class="detail-app">' + appIcon(r.app) + '<div><strong>' + esc(appMeta(r.app).name) + '</strong>' +
      '<div style="font-size:11px;color:var(--muted)">' + fmtStamp(r.ts) + ' · ' + (r.duration || 0) + ' 秒</div></div></div>' +
      /* 去掉与逐帧回放重复的最终文本框，把空间让给回放；回放支持 4× 与全屏。 */
      /* 全屏时自带一排顶栏（退出 / 标题 / 收藏 / 退出全屏），抽屉原顶栏隐藏，
         彻底避免「全屏后第一排被遮挡」。 */
      '<div class="replay' + (ui.replayFull ? ' full' : '') + '"><div class="replay-top">' +
      (ui.replayFull ? '<button class="icon-btn sm" data-act="replay-full" title="退出全屏">' + ic('shrink') + '</button>' : '') +
      '<h4 class="section-title">逐帧回放</h4>' +
      '<button class="icon-btn sm ' + (r.starred ? 'on starred' : '') + '" data-act="detail-star" title="' +
      (r.starred ? '取消收藏' : '收藏这条记录') + '">' + ic(r.starred ? 'star-fill' : 'star') + '</button>' +
      (ui.replayFull ? '' :
        '<button class="icon-btn sm" data-act="replay-full" title="全屏查看逐帧回放">' + ic('expand') + '</button>') +
      '</div><div class="replay-body">' +
      '<div class="replay-screen" id="replay-screen">' + diffHTML(cur, prev) + '</div>' +
      '<div class="replay-controls"><button class="icon-btn sm" data-act="replay-prev">' + ic('skip-back') + '</button>' +
      '<button class="icon-btn sm" data-act="replay-play">' + ic(ui.replay.playing ? 'pause' : 'play') + '</button>' +
      '<button class="icon-btn sm" data-act="replay-next">' + ic('skip-forward') + '</button>' +
      '<input type="range" min="0" max="' + (v.length - 1) + '" value="' + idx + '" data-act="replay-seek">' +
      '<span class="count">' + (idx + 1) + '/' + v.length + '</span></div>' +
      '<div class="replay-speed-row"><div class="seg">' + [0.5, 1, 2, 4].map(function (sp) {
        return '<button class="' + (ui.replay.speed === sp ? 'on' : '') + '" data-act="replay-speed" data-id="' + sp + '">' + sp + '×</button>';
      }).join('') + '</div></div></div></div>' +
      '<div class="detail-block"><h4>标签</h4><div class="tag-list">' + (tags || '<span style="font-size:11px;color:var(--muted)">暂无标签</span>') + '</div>' +
      '<div class="inline-form"><input class="text-input" id="tag-input" placeholder="输入自定义标签" data-enter="tag-add">' +
      '<button class="btn primary" data-act="tag-add">' + ic('plus') + '添加</button></div></div>' +
      '<div class="detail-block"><h4>备注</h4><textarea class="note-area" id="note-input" placeholder="写点当时的上下文…">' + esc(r.note || '') + '</textarea>' +
      '<div style="display:flex;justify-content:flex-end;margin-top:8px"><button class="btn primary" data-act="note-add">' + ic('check') + '添加备注</button></div></div>' +
      '<div class="detail-actions"><button class="btn" data-act="detail-copy">' + ic('copy') + '复制</button>' +
      '<button class="btn" data-act="detail-snip">' + ic('layers') + '摘要集</button>' +
      '<button class="btn danger" data-act="detail-del">' + ic('trash') + '删除</button></div>';
    /* 全屏回放时隐藏抽屉原顶栏，避免被固定层压住 */
    box.classList.toggle('detail-full', !!ui.replayFull);
    var scrim = $('#scrim');
    if (scrim) scrim.classList.add('on');
    if (!box.classList.contains('open')) {
      /* 先让「内容已就位、仍在屏幕外」这一帧提交（强制重排），
         再加 .open 触发 transition。不能等 requestAnimationFrame ——
         那样「点击 → 下一帧」之间会先看到一帧空位，观感仍是「突然出现」。 */
      void box.offsetWidth;
      box.classList.add('open');
    }
  }
  function updateReplayDOM() {
    var r = find(db.records, ui.detail);
    if (!r) return;
    var v = r.versions && r.versions.length ? r.versions : [r.text];
    var idx = Math.min(ui.replay.idx, v.length - 1);
    var s = $('#replay-screen'); if (s) s.innerHTML = diffHTML(v[idx] || '', idx > 0 ? v[idx - 1] : '');
    var rg = $('[data-act="replay-seek"]'); if (rg) rg.value = idx;
    var c = $('.replay-controls .count'); if (c) c.textContent = (idx + 1) + '/' + v.length;
  }
  function playReplay() {
    var r = find(db.records, ui.detail);
    if (!r) return;
    var v = r.versions && r.versions.length ? r.versions : [r.text];
    if (ui.replay.playing) { stopReplay(); renderDetail(); return; }
    if (ui.replay.idx >= v.length - 1) ui.replay.idx = 0;
    ui.replay.playing = true;
    ui.replay.timer = setInterval(function () {
      if (ui.replay.idx >= v.length - 1) { stopReplay(); renderDetail(); return; }
      ui.replay.idx++; updateReplayDOM();
    }, Math.max(120, 620 / ui.replay.speed));
    renderDetail();
  }

  /* ------------------------------------------------------ global search */
  /* 主页搜索框的「搜索范围」——可逐项开关，默认全开 */
  var SEARCH_SCOPES = [
    ['records', '时光轴', '正文、应用名与标签（含已收藏）'],
    ['snippets', '摘要集', '片段正文与分组'],
    ['notify', '通知笺', '通知标题与正文'],
    ['settings', '设置项', '设置页面里的每一行'],
    ['commands', '功能与命令', '侧边栏页面与快捷操作']
  ];
  function scopeOn(k) {
    var s = state.searchScopes;
    return !s || s[k] === undefined ? true : !!s[k];
  }
  function searchGroups(q) {
    var low = q.toLowerCase(), out = [];
    function match(s) { return String(s == null ? '' : s).toLowerCase().indexOf(low) >= 0; }
    var recs = !scopeOn('records') ? [] : db.records.filter(function (r) { return match(r.text) || match(appMeta(r.app).name) || (r.tags || []).some(match); }).slice(0, 6)
      .map(function (r) { return { icon: 'timeline', title: r.text, sub: appMeta(r.app).name + ' · ' + fmtStamp(r.ts), kind: '时光轴', run: 'record:' + r.id }; });
    if (recs.length) out.push({ label: '时光轴', items: recs });
    var snips = !scopeOn('snippets') ? [] : db.snippets.filter(function (s) { return match(s.text) || match(s.group); }).slice(0, 4)
      .map(function (s) { return { icon: 'layers', title: s.text, sub: s.group || '摘要集', kind: '片段', run: 'snippet:' + s.id }; });
    if (snips.length) out.push({ label: '摘要集', items: snips });
    var notes = !scopeOn('notify') ? [] : db.notifications.filter(function (n) { return match(n.title) || match(n.text); }).slice(0, 4)
      .map(function (n) { return { icon: 'bell', title: n.title || '通知', sub: n.text || fmtStamp(n.ts), kind: '通知', run: 'notify:' + n.id }; });
    if (notes.length) out.push({ label: '通知笺', items: notes });
    var sets = [];
    if (scopeOn('settings')) D.SETTING_GROUPS.forEach(function (g) {
      g.items.forEach(function (it) {
        if (it.label && (match(it.label) || match(it.desc) || match(g.title)))
          sets.push({ icon: 'settings', title: it.label, sub: g.title + ' · ' + (it.desc || ''), kind: '设置', run: 'setting:' + it.key });
      });
    });
    if (sets.length) out.push({ label: '设置项', items: sets.slice(0, 6) });
    var cmds = [];
    if (scopeOn('commands')) {
      D.NAV.forEach(function (g) { g.items.forEach(function (it) {
        if (match(it.label) || match('跳转到' + it.label)) cmds.push({ icon: it.icon, title: it.label, sub: '打开' + it.label, kind: '功能', run: 'nav:' + it.id });
      }); });
      [['立即导出加密备份', 'setting-button:exportNow', 'download'],
       ['开启权限与授权', 'auth.permissions', 'shield'],
       ['新增片段', 'snip-add', 'plus'],
       ['刷新时光轴', 'pull-refresh', 'refresh']].forEach(function (c) {
        if (match(c[0])) cmds.push({ icon: c[2], title: c[0], sub: '快捷操作', kind: '命令', run: 'cmd:' + c[1] });
      });
    }
    if (cmds.length) out.push({ label: '功能与命令', items: cmds.slice(0, 7) });
    return out;
  }

  function closeSearch() {
    ui.searchOpen = false;
    $('#search-panel').classList.remove('on');
    $('#search-scrim').classList.remove('on');
  }
  function renderSearchPanel() {
    var p = $('#search-panel'), sc = $('#search-scrim');
    if (!ui.q || !ui.searchOpen) { p.classList.remove('on'); sc.classList.remove('on'); return; }
    var groups = searchGroups(ui.q), n = 0;
    var h = '';
    groups.forEach(function (g) {
      h += '<div class="sr-group">' + esc(g.label) + '</div>';
      g.items.forEach(function (it) {
        n++;
        h += '<button class="sr-item" data-act="search-run" data-run="' + esc(it.run) + '">' + ic(it.icon) +
          '<div class="sr-main"><strong>' + hl(it.title, ui.q) + '</strong><span>' + hl(it.sub, ui.q) + '</span></div>' +
          '<span class="sr-kind">' + esc(it.kind) + '</span></button>';
      });
    });
    if (!n) h = '<div class="sr-empty">没有找到匹配的内容、设置或功能</div>';
    p.innerHTML = h; p.classList.add('on'); sc.classList.add('on');
  }
  /* 搜索范围设置弹窗 */
  function searchScopeSheet(silent) {
    var rows = SEARCH_SCOPES.map(function (s) {
      var on = scopeOn(s[0]);
      return '<div class="set-row"><div class="set-label"><strong>' + esc(s[1]) + '</strong><span>' + esc(s[2]) + '</span></div>' +
        '<button class="switch' + (on ? ' on' : '') + '" data-act="search-scope-toggle" data-id="' + s[0] +
        '" aria-label="' + esc(s[1]) + '"></button></div>';
    }).join('');
    openSheet('<div class="sheet-head"><strong>搜索范围</strong>' +
      '<span class="spacer"></span>' +
      '<button class="btn" data-act="search-scope-all" data-id="on">全开</button>' +
      '<button class="btn" data-act="search-scope-all" data-id="off">全关</button>' +
      '<button class="icon-btn" data-act="sheet-close">' + ic('x') + '</button></div>' +
      '<p class="field-hint">关掉的类别不会再出现在主页搜索的下拉结果里。</p>' +
      '<div class="set-group">' + rows + '</div>' +
      '<div class="sheet-actions"><button class="btn primary" data-act="sheet-close">完成</button></div>', silent);
  }
  function runSearch(run) {
    var i = run.indexOf(':'), kind = run.slice(0, i), val = run.slice(i + 1);
    closeSearch(); ui.q = ''; $('#q').value = ''; renderTopbar();
    function focus(sel) {
      setTimeout(function () {
        var el = $(sel); if (!el) return;
        el.scrollIntoView({ block: 'center', behavior: 'smooth' });
        el.classList.add('flash', 'highlight');
        setTimeout(function () { el.classList.remove('flash', 'highlight'); }, 1600);
      }, 60);
    }
    if (kind === 'nav') { go(val); return; }
    if (kind === 'setting') { go('settings'); focus('[data-setting="' + val + '"]'); return; }
    if (kind === 'record') { go('timeline'); ui.detail = val; ui.flash = val; render(); focus('[data-rec="' + val + '"]'); return; }
    if (kind === 'snippet') { go('snippets'); focus('[data-snip="' + val + '"]'); return; }
    if (kind === 'notify') { go('notifications'); notifyDetail(val); return; }
    if (kind === 'cmd') {
      if (val.indexOf('setting-button:') === 0) { settingButton(val.slice(15)); return; }
      handleAct(val, null, null); return;
    }
  }

  function openSheet(html, silent, keepScroll) {
    /* 任何弹窗切换都先收掉挂在 body 上的模型供应商下拉 —— 原来点
       「返回」走 aiProviderSheet(true) 只换 sheet 内容，body 上的浮层没人清，
       于是列表浮在空中、点不透也关不掉。 */
    try {
      /* 挂 body 上的浮层（模型供应商下拉、自绘下拉）在换内容后锚点就失效了 */
      var leftovers = $$('.ai-prov-pop, .aa-pop');
      for (var li = 0; li < leftovers.length; li++)
        if (leftovers[li].parentNode) leftovers[li].parentNode.removeChild(leftovers[li]);
    } catch (e) {}
    var l = $('#sheet-layer');
    var sheet = l.querySelector('.sheet');
    if (silent && sheet && l.classList.contains('on')) {
      var keep = 0;
      if (keepScroll) { try { keep = sheet.scrollTop || 0; } catch (e) {} }
      sheet.innerHTML = html;
      try { sheet.scrollTop = keep; } catch (e) {}
      try { syncScrcpyRect(); } catch (e) {}
      return;
    }
    /* 普通打开（不是从已有弹窗里再开一层）时清空回退栈，
       避免上一轮留下的旧内容被「返回」翻出来。 */
    if (!_sheetPushing) ui.sheetStack = [];
    l.innerHTML = '<div class="sheet-back" data-act="sheet-close"></div><div class="sheet">' + html + '</div>';
    l.classList.add('on');
    /* 弹窗打开时收起原生视频层，否则它会盖在弹窗上面（虚拟遥控器被遮挡） */
    try { syncScrcpyRect(); } catch (e) {}
  }
  function closeSheet() {
    $('#sheet-layer').classList.remove('on');
    $('#sheet-layer').innerHTML = '';
    ui.sheetStack = [];          /* 关掉顶层弹窗时整栈作废 */
    ui.shizukuOpen = false;
    try { syncScrcpyRect(); } catch (e) {}
  }
  /* 弹窗里再开一层（触发条件 / 调试日志 / 添加条件）用这个。
     返回键与点空白都只回退一层，回到任务编辑窗口，而不是直接退出编辑。 */
  var _sheetPushing = false;
  /* restore：回退时怎么把上一层画回来。传函数就从状态重建（输入框里的实时值
     不会随 innerHTML 保存，必须按状态重画）；不传才退回 HTML 快照。 */
  function pushSheet(html, restore) {
    var l = $('#sheet-layer');
    var sheet = l ? l.querySelector('.sheet') : null;
    if (sheet && l.classList.contains('on')) {
      ui.sheetStack = ui.sheetStack || [];
      if (ui.sheetStack.length < 4) {
        ui.sheetStack.push({ restore: restore || null, top: sheet.scrollTop || 0,
                             html: restore ? '' : sheet.innerHTML });
      }
      _sheetPushing = true;
      try { openSheet(html); } finally { _sheetPushing = false; }
      return true;
    }
    openSheet(html);
    return false;
  }
  function sheetBack() {
    var st = ui.sheetStack;
    if (!st || !st.length) return false;
    var l = $('#sheet-layer');
    var sheet = l ? l.querySelector('.sheet') : null;
    if (!sheet) return false;
    var prev = st.pop();
    if (prev.restore) {
      try { prev.restore(); } catch (e) { }
      return true;
    }
    sheet.innerHTML = prev.html;
    try { sheet.scrollTop = prev.top || 0; } catch (e) { }
    return true;
  }
  function confirmBox(title, text, onOk, okLabel) {
    var l = $('#dialog-layer');
    l.innerHTML = '<div class="dialog-back" data-act="dialog-cancel"></div><div class="dialog"><h3>' + esc(title) + '</h3><p>' + esc(text) + '</p>' +
      '<div class="sheet-actions"><button class="btn" data-act="dialog-cancel">取消</button>' +
      '<button class="btn ' + (okLabel === '删除' || okLabel === '清空' ? 'danger' : 'primary') + '" data-act="dialog-ok">' + esc(okLabel || '确定') + '</button></div></div>';
    l.classList.add('on');
    ui.confirmFn = onOk;
    try { syncScrcpyRect(); } catch (e) {}
  }
  function closeDialog() { $('#dialog-layer').classList.remove('on'); $('#dialog-layer').innerHTML = ''; ui.confirmFn = null;
    try { syncScrcpyRect(); } catch (e) {} }

  /* 对端发起访问请求时，直接在应用内弹出授权窗口；不使用通知栏提示。 */

  function snippetGroupChoices(cur) {
    return snippetGroups().filter(function (g) { return g !== 'all'; }).map(function (g) {
      return '<button type="button" class="group-chip sg-choice ' + (cur === g ? 'on' : '') +
        '" data-act="snip-sheet-group" data-id="' + esc(g) + '">' + esc(g) + '</button>';
    }).join('');
  }
  /* 新建片段的分组直接以分组菜单呈现，不再弹下拉或占屏选择列表 */
  function snippetSheet(s) {
    var cur = s ? (s.group || '') : '';
    openSheet('<div class="sheet-head"><strong>' + (s ? '编辑片段' : '新建片段') + '</strong>' +
      '<span class="spacer" style="flex:1"></span>' +
      '<button class="icon-btn" data-act="sheet-full" title="全屏编辑">' + ic('expand') + '</button>' +
      '<button class="icon-btn" data-act="sheet-close">' + ic('x') + '</button></div>' +
      '<div class="sheet-scroll">' +
      '<div class="field"><label>内容</label><textarea id="f-snip-text" class="note-area" data-no-swipe placeholder="直接输入片段内容…">' + esc(s ? s.text : '') + '</textarea></div>' +
      '<div class="field field-fixed"><label>分组（点选，或点 + 直接新建）</label>' +
      '<div class="snip-sheet-groups" id="f-snip-groups">' +
      '<button type="button" class="group-chip sg-choice ' + (!cur ? 'on' : '') + '" data-act="snip-sheet-group" data-id="">不分组</button>' +
      snippetGroupChoices(cur) +
      '<button type="button" class="group-chip add" data-act="snip-sheet-group-add" title="新建分组">' + ic('plus') + '</button>' +
      '</div><div class="snip-sheet-new" id="f-snip-group-row" style="display:none">' +
      '<input id="f-snip-group-new" class="text-input" placeholder="新分组名">' +
      '<button class="icon-btn sm" data-act="snip-sheet-group-save" title="添加">' + ic('check') + '</button></div></div>' +
      '</div>' +
      '<div class="sheet-actions"><button class="btn" data-act="sheet-close">取消</button>' +
      '<button class="btn primary" data-act="snip-save" data-id="' + esc(s ? s.id : '') + '">保存</button></div>');
  }
  function groupSheet(snipId) {
    openSheet('<div class="sheet-head"><strong>新建分组</strong><button class="icon-btn" data-act="sheet-close">' + ic('x') + '</button></div>' +
      '<div class="field"><label>分组名</label><input id="f-group-new" placeholder="例如：常用回复"></div>' +
      '<p class="field-hint">新建后出现在分组栏末尾，可直接用来筛选或归类片段。</p>' +
      '<div class="sheet-actions"><button class="btn" data-act="sheet-close">取消</button>' +
      '<button class="btn primary" data-act="snip-group-create" data-id="' + esc(snipId || '') + '">' + ic('plus') + '新建分组</button></div>');
  }
  /* 新增账号表单按参考图重做。
     字段名称本身是可编辑输入框（模板的「名称 / 账号 / 密码 / 备注」也能改，不写死），
     每行右侧两个图标：拖动排序 + 字段菜单（在下方插入新字段 / 填入随机密码 / 删除此字段）。
     字段名与字段内容共用同一套左边距与宽度，画布对齐；整张表单只有 sheet 一层容器。 */
  /* 老账号里存的旧字段名，显示时换成更明确的新名字（用户自己改过的名字不动） */
  /* 单层扁平表单：字段名与内容一一对应，字段名可改，右侧图标管排序与增删 */
  /* 应用图标选择列表支持搜索，且容器内不再产生无限横向滑动。 */
  /* 浏览器列表选择 —— 多选应用（按包名保存），默认排除系统应用 */
  function logSheet() {
    openSheet('<div class="sheet-head"><strong>导出详细日志</strong>' +
      '<button class="icon-btn" data-act="sheet-close">' + ic('x') + '</button></div>' +
      '<p class="field-hint">日志只记录本机诊断事件（服务连接、权限变化、采集与填充结果、错误信息），不包含输入正文、账号与密码。</p>' +
      '<div class="action-list">' +
      '<button class="action-item" data-act="log-save">' + ic('download') +
      '<div><strong>保存为文本文件</strong><span>选择保存位置，生成 .txt 日志文件</span></div></button>' +
      '<button class="action-item" data-act="log-share">' + ic('send') +
      '<div><strong>分享给开发者</strong><span>通过系统分享面板发送日志内容</span></div></button>' +
      '</div><div class="sheet-actions"><button class="btn" data-act="sheet-close">关闭</button></div>');
  }
  function notifyDetail(id) {
    var n = find(db.notifications, id); if (!n) return;
    /* 去掉「分类」（不再给通知打标签），补上包名；标题与正文各占一行、与
       来源应用/时间同一种「标签 + 内容」行，避免上下堆成两大块。 */
    var pkg = n.app || '';
    openSheet('<div class="sheet-head"><strong>通知详情</strong><button class="icon-btn" data-act="sheet-close">' + ic('x') + '</button></div>' +
      '<div class="detail-kv"><b>来源应用</b>' + notificationIcon(n, 'tiny') + '<span>' + esc(appMeta(n.app).name) + '</span></div>' +
      '<div class="detail-kv"><b>包名</b><span class="mono">' + esc(pkg || '—') + '</span></div>' +
      '<div class="detail-kv"><b>时间</b><span>' + esc(fmtStamp(n.ts)) + '</span></div>' +
      '<div class="detail-kv nv"><b>标题</b><span>' + esc(n.title || '—') + '</span></div>' +
      '<div class="detail-kv nv"><b>正文</b><span>' + esc(n.text || '—') + '</span></div>' +
      '<div class="sheet-actions"><button class="btn primary" data-act="notify-open" data-id="' + esc(n.id) + '">' + ic('external') + '打开通知</button>' +
      '<button class="btn" data-act="notify-restore" data-id="' + esc(n.id) + '">' + ic('restore') + '恢复到通知栏</button>' +
      '<button class="btn danger" data-act="notify-blacklist" data-id="' + esc(n.id) + '">' + ic('ban') + '加入黑名单</button></div>');
  }
  function notifyActions(id) {
    var n = find(db.notifications, id); if (!n) return;
    openSheet('<div class="sheet-head"><strong>' + esc(n.title || appMeta(n.app).name) + '</strong>' +
      '<button class="icon-btn" data-act="sheet-close">' + ic('x') + '</button></div>' +
      '<div class="action-list">' +
      '<button class="action-item" data-act="notify-restore" data-id="' + esc(id) + '">' + ic('restore') +
      '<div><strong>恢复到通知栏</strong><span>重新发出这条系统通知</span></div></button>' +
      '<button class="action-item danger" data-act="notify-blacklist" data-id="' + esc(id) + '">' + ic('ban') +
      '<div><strong>加入黑名单</strong><span>此后不再监听该应用的通知</span></div></button></div>');
  }
  function blacklistSheet() {
    var list = db.status.notifyBlacklist || [];
    openSheet('<div class="sheet-head"><strong>通知黑名单</strong><button class="icon-btn" data-act="sheet-close">' + ic('x') + '</button></div>' +
      (list.length ? list.map(function (k) {
        return '<div class="bl-row"><span>' + esc(appMeta(k).name === k ? k : appMeta(k).name) + '</span>' +
          '<span style="font-size:10px;color:var(--muted)">' + esc(k) + '</span><span class="spacer"></span>' +
          '<button class="icon-btn sm" data-act="notify-unblacklist" data-id="' + esc(k) + '" title="移出黑名单">' + ic('x') + '</button></div>';
      }).join('') : '<p class="field-hint">还没有黑名单应用，点击新增排除应用列表。</p>') +
      '<div class="sheet-actions">'
      + '<button class="btn" data-act="notify-blacklist-pick">' + ic('plus') + '从应用中选择</button>'
      + '<button class="btn primary" data-act="sheet-close">完成</button></div>');
  }
  /* 黑名单「从应用中选择」——之前这个按钮没有对应处理，点了没反应。 */
  function blacklistPickSheet() {
    ui.blApps = null;
    try { ui.blApps = (act('notify.apps') || {}).items || []; } catch (e) { ui.blApps = []; }
    var have = {};
    (db.status.notifyBlacklist || []).forEach(function (k) { have[k] = true; });
    var q = (ui.blQuery || '').trim().toLowerCase();
    var list = (ui.blApps || []).filter(function (x) {
      if (!q) return true;
      return String(x.name || '').toLowerCase().indexOf(q) >= 0
        || String(x.pkg || '').toLowerCase().indexOf(q) >= 0;
    });
    openSheet('<div class="sheet-head"><strong>选择要排除的应用</strong>' +
      '<button class="icon-btn" data-act="sheet-close">' + ic('x') + '</button></div>' +
      '<div class="sheet-scroll"><input id="bl-pick-q" class="text-input app-pick-search" placeholder="搜索应用名称或包名" value="' +
      esc(ui.blQuery || '') + '"><div id="bl-pick-list">' + blacklistPickRows(list, have) + '</div></div>' +
      '<div class="sheet-actions"><button class="btn" data-act="notify-blacklist-manage">返回</button>' +
      '<button class="btn primary" data-act="sheet-close">完成</button></div>');
    setTimeout(function () {
      var inp = document.getElementById('bl-pick-q');
      if (inp) inp.addEventListener('input', function () {
        ui.blQuery = inp.value.trim();
        var box = document.getElementById('bl-pick-list');
        if (box) box.innerHTML = blacklistPickRows((ui.blApps || []).filter(function (x) {
          var k = (ui.blQuery || '').toLowerCase();
          return !k || String(x.name || '').toLowerCase().indexOf(k) >= 0
            || String(x.pkg || '').toLowerCase().indexOf(k) >= 0;
        }), have);
      });
    }, 0);
  }
  function blacklistPickRows(list, have) {
    if (!list || !list.length) return '<p class="field-hint">没有匹配的应用。</p>';
    return list.map(function (x) {
      var on = !!have[x.pkg];
      return '<button class="bp-row' + (on ? ' on' : '') + '" data-act="notify-blacklist-add" data-id="' +
        esc(x.pkg) + '" data-name="' + esc(x.name || '') + '">' +
        (x.icon ? '<img class="bp-ico" src="' + x.icon + '" alt="">' : '<span class="bp-ico ph"></span>') +
        '<span class="bp-txt"><b>' + esc(x.name || x.pkg) + '</b><small>' + esc(x.pkg) + '</small></span>' +
        '<span class="sp-tick">' + ic(on ? 'check-square' : 'square') + '</span></button>';
    }).join('');
  }

  /* ------------------------------------------------------------ lock UI */
  /* ui.lock.mode —— unlock 解锁 / setup 设置新 PIN / auth 验证原 PIN。
     auth.next 决定验过之后干什么：'setup' 继续改 PIN，'clear' 直接清除。 */
  function renderLock() {
    var l = $('#lock-layer');
    if (!ui.lock) { l.classList.remove('on'); l.innerHTML = ''; return; }
    var m = ui.lock, now = new Date();
    var isSetup = m.mode === 'setup', isAuth = m.mode === 'auth';
    var dots = '';
    for (var i = 0; i < 8; i++) dots += '<span class="lock-dot ' +
      (i < m.pin.length ? 'on' : i >= 6 ? 'ghost' : '') + '"></span>';
    /* 生物识别只对「解锁」有意义，且必须真的设过 PIN */
    var canBio = m.mode === 'unlock' && state.settings.biometric && B && db.status && db.status.pin;
    var keys = [['1',''],['2',''],['3',''],['4',''],['5',''],['6',''],['7',''],['8',''],['9',''],
      ['bio','fingerprint'],['0',''],['del','backspace']];
    var min = isSetup ? 6 : 4; // 解锁放宽以兼容旧版短 PIN
    var hint = m.hint || (isSetup
      ? (m.step === 1 ? (m.old ? '设置新的 6–8 位数字 PIN' : '设置 6–8 位数字 PIN') : '再次输入以确认')
      : isAuth ? '请输入原 PIN 以继续' : '输入 PIN 解锁');
    l.innerHTML = '<div class="lock"><div class="lock-time">' + pad(now.getHours()) + ':' + pad(now.getMinutes()) + '</div>' +
      '<div class="lock-date">' + (now.getMonth() + 1) + '月' + now.getDate() + '日 · ' + ['星期日','星期一','星期二','星期三','星期四','星期五','星期六'][now.getDay()] + '</div>' +
      '<div class="lock-brand"><div class="brand-mark">' + ic('rewind') + '</div><span>拾光机</span></div>' +
      '<div class="lock-dots">' + dots + '</div><div class="lock-hint">' + esc(hint) + '</div>' +
      '<div class="keypad">' + keys.map(function (k) {
        if (k[0] === 'bio') return canBio
          ? '<button class="key" data-act="lock-bio" title="系统解锁">' + ic('fingerprint') + '</button>'
          : '<button class="key blank" disabled></button>';
        if (k[0] === 'del') return '<button class="key" data-act="lock-del" title="删除">' + ic('backspace') + '</button>';
        return '<button class="key" data-act="lock-key" data-id="' + k[0] + '">' + k[0] + '</button>';
      }).join('') + '</div>' +
      '<button class="lock-confirm ' + (m.pin.length >= min ? 'ready' : '') + '" data-act="lock-confirm">确定</button>' +
      '<div class="lock-bottom">' +
      (canBio ? '<button class="lock-alt" data-act="lock-bio">' + ic('fingerprint') + '使用手机屏幕解锁</button>' : '') +
      '<button class="lock-cancel" data-act="lock-cancel">' + (isSetup || isAuth ? '取消' : '退出应用') + '</button></div></div>';
    l.classList.add('on');
  }
  /* auth 通过后的分流：继续设置新 PIN / 执行清除 */
  function lockAuthPass(pin) {
    var m = ui.lock; if (!m) return;
    var next = m.next;
    if (next === 'clear') {
      var pc = act('vault.clearPin', { old: pin }) || {};
      if (pc.ok === false) { m.pin = ''; m.hint = pc.msg || '原 PIN 不正确'; renderLock(); return; }
      if (db.status) { db.status.pin = false; db.status.pinBackupReady = false; }
      state.settings.appLock = false; save();
      ui.lock = null; renderLock(); render();
      toast(pc.msg || '已清除应用锁 PIN');
      return;
    }
    ui.lock = { mode: 'setup', next: '', step: 1, pin: '', first: '', old: pin, hint: '' };
    renderLock();
  }
  function lockKey(k) {
    var m = ui.lock; if (!m) return;
    if (m.pin.length >= 8) return;
    m.pin += k; m.hint = '';
    /* 解锁与验证原 PIN 时每位输入都静默校验：一旦匹配立即通过，
       不再要求点「确定」。错误不提示、不清空，用户可继续输入更长的 PIN。 */
    if ((m.mode === 'unlock' || m.mode === 'auth') && m.pin.length >= 4) {
      var v = act('lock.verify', { pin: m.pin });
      if (v && v.ok) {
        if (m.mode === 'unlock') {
          act('lock.unlocked', {});
          ui.lock = null; renderLock(); reload(); render();
        } else {
          lockAuthPass(m.pin);
        }
        return;
      }
    }
    renderLock();
  }
  function lockSubmit() {
    var m = ui.lock; if (!m) return;
    if (m.mode === 'setup' && m.pin.length < 6) { m.hint = '至少需要 6 位数字'; renderLock(); return; }
    if (m.pin.length < 4) { m.hint = '请输入 PIN'; renderLock(); return; }
    if (m.mode === 'setup') {
      if (m.step === 1) { m.first = m.pin; m.pin = ''; m.step = 2; m.hint = ''; renderLock(); return; }
      if (m.first !== m.pin) {
        m.first = ''; m.pin = ''; m.step = 1; m.hint = '两次不一致，请重新设置'; renderLock(); return;
      }
      var r = act('lock.setPin', { pin: m.pin, old: m.old || '' });
      if (r && r.ok === false) { m.hint = r.msg || '设置失败'; m.pin = ''; renderLock(); return; }
      state.settings.appLock = true; save();
      ui.lock = null; renderLock(); reload(); render();
      toast('应用锁已启用，备份将使用此 PIN 加密');
    } else {
      var v = act('lock.verify', { pin: m.pin });
      if (v && v.ok) {
        if (m.mode === 'auth') { lockAuthPass(m.pin); return; }
        act('lock.unlocked', {});
        ui.lock = null; renderLock(); reload(); render();
      } else {
        m.pin = ''; m.hint = 'PIN 不正确，请重试'; renderLock();
      }
    }
  }
  function lockBio() {
    var r = act('lock.biometric', {});
    if (r && r.ok === false && r.msg) toast(r.msg, 'warn');
  }

  document.addEventListener('scroll', function (e) {
    var p = document.querySelector('.aa-pop.aa-pop-fixed');
    if (!p) return;
    try { p.parentNode.removeChild(p); } catch (x) { }
  }, true);

  function glideChips() {
    var root = $('#view');
    if (!root) return;
    ui.chipGlide = ui.chipGlide || {};
    var rows = root.querySelectorAll('[data-glide]');
    for (var i = 0; i < rows.length; i++) {
      (function (row) {
        var key = row.getAttribute('data-glide');
        var on = row.querySelector('.on');
        if (!on) return;
        var lid = 'glide-' + key;
        var lidEl = row.querySelector('.' + lid);
        if (!lidEl) {
          lidEl = document.createElement('span');
          lidEl.className = lid + ' chip-glide';
          row.insertBefore(lidEl, row.firstChild);
        }
        /* 选中的 chip 可能在横向滚动区之外（点了靠后的应用、或切筛选后
           滚动位置还停在别处）。这时先把它滚进可视区，再按内容坐标定位。 */
        if (row.clientWidth > 0) {
          var ow = on.offsetWidth, sx0 = row.scrollLeft || 0;
          if (on.offsetLeft - sx0 < 0 || on.offsetLeft - sx0 + ow > row.clientWidth) {
            var want = Math.max(0, on.offsetLeft - Math.round((row.clientWidth - ow) / 2));
            row.scrollLeft = want;
          }
        }
        /* 滑块是滚动容器里的绝对定位子元素，会跟着内容一起滚 ——
           位置必须用「内容坐标」offsetLeft，再减 scrollLeft 等于减了两次，
           滑块会被甩到左边（选中项在右边时表现为色块卡在中间、chip 变白底）。 */
        var targetX = on.offsetLeft,
            targetW = on.offsetWidth, targetH = on.offsetHeight;
        var prev = ui.chipGlide[key];
        /* render() 重建 innerHTML 后滑块是新元素，默认 transform 为 0。
           若不先把「起点」无动画提交一帧，CSS 的 spring 过渡会让它从最左侧
           飞到选中项 —— 选中的 chip 越靠右越像瞬移 / 闪一下；来源行通常选
           第一项（x≈0）看不出来，于是三行看起来像用了两套动效。
           现在无论有没有上次位置，都先钉住起点，再统一滑动到目标。 */
        var moved = prev && Math.abs(prev.x - targetX) > 0.5
                    && Math.abs(prev.x - targetX) < Math.max(360, row.clientWidth * 2);
        var startX = moved ? prev.x : targetX;
        var startW = moved && prev.w ? prev.w : targetW;
        lidEl.style.transition = 'none';
        lidEl.style.transform = 'translateX(' + startX + 'px)';
        lidEl.style.width = startW + 'px';
        lidEl.style.height = targetH + 'px';
        void lidEl.offsetWidth;          /* 提交起点：这一帧不带动画 */
        lidEl.style.transition = '';     /* 恢复 CSS 的 spring 过渡 */
        lidEl.style.transform = 'translateX(' + targetX + 'px)';
        lidEl.style.width = targetW + 'px';
        lidEl.style.height = targetH + 'px';
        ui.chipGlide[key] = { x: targetX, w: targetW };
      })(rows[i]);
    }
  }

  function render() {
    applyAppearance();
    renderNav(); renderTopbar();
    var v = $('#view'), h = '';
    switch (ui.view) {
      case 'timeline': h = viewTimeline(); break;
      case 'snippets': h = viewSnippets(); break;
      case 'clipboard': h = viewClipboard(); break;
      case 'notifications': h = viewNotifications(); break;
      case 'insights': h = viewInsights(); break;
      case 'apps': h = viewApps(); break;
      case 'settings': h = viewSettings(); break;
      case 'about': h = viewAbout(); break;
      default: h = viewTimeline();
    }
    var keepScroll = {};
    try {
      $$('#view [data-keep-scroll]').forEach(function (row) {
        keepScroll[row.getAttribute('data-keep-scroll')] = row.scrollLeft;
      });
    } catch (e) {}
    v.innerHTML = h;
    try {
      Object.keys(keepScroll).forEach(function (k) {
        var row = v.querySelector('[data-keep-scroll="' + k + '"]');
        if (row) row.scrollLeft = keepScroll[k];
      });
    } catch (e) {}
    /* 已展开的记录卡先把操作栏宽度钉成像素，内容位移与操作栏位移才完全等长。
       （摘要集的 --menu-w 是百分比，而 translateX 的百分比按元素自身宽度解析，
       两条不同宽度的元素各自解析就会错位。） */
    try {
      v.querySelectorAll('.open-actions').forEach(function (el) {
        var a = el.querySelector('.card-actions');
        if (a && a.offsetWidth > 0) el.style.setProperty('--menu-w', a.offsetWidth + 'px');
      });
    } catch (e) {}
    /* 新建按钮必须挂在滚动容器之外：.view 的 view-enter 动画带 transform，
       会让 position:fixed 相对 .view 定位，下拉时按钮随内容滚走。 */
    var host = $('#fab-host');
    if (!host) { host = document.createElement('div'); host.id = 'fab-host'; document.body.appendChild(host); }
    host.innerHTML = '';
    var vfabs = v.querySelectorAll('.fab');
    for (var fi = 0; fi < vfabs.length; fi++) host.appendChild(vfabs[fi]);
    v.classList.toggle('chat-view', ui.view === 'chat');
    /* 用户点名的「频繁操作」页面不要入场动画 —— 这些页面每次点开关 / 新建
       都会 render() 重建 innerHTML，若带 view-enter，新建的子元素会重放错落入场
       （opacity 0→1），表现为「闪一下 / 疯狂闪」。这些视图不挂 view-enter，
       既无视图淡入，也无列表项错落；其它页面仍保留  全局动画。 */
    var NO_ENTER = { apps:1, settings:1, insights:1 };
    if (ui._lastView !== ui.view) {
      v.classList.remove('view-enter'); void v.offsetWidth;
      if (!NO_ENTER[ui.view]) v.classList.add('view-enter');
      ui._lastView = ui.view;
    }
    document.body.classList.toggle('multi', ui.multi);
    document.body.classList.toggle('drawer-open', !!(ui.drawer || ui.detail));
    renderDetail();
    try { if (ui.view === 'timeline') bindTlDayFold(); } catch (e) {}
    ui.flash = null;
    syncSnipMenu();
  }
  /* 摘要集的操作菜单总宽 —— 列表 = 卡片宽度的 3/4，两栏网格 = 1/2。
     宽度依赖实际卡片宽度（列表与网格不同），所以在渲染后写回像素变量；
     这样 CSS 的百分比平移与手指拖动时的像素位移是同一个基准。 */
  function syncSnipMenu() {
    /*  只改了 CSS 的百分比，但这里会用像素覆盖写回 —— 于是宽度看起来
       一直没变。现在真正按「列表 3/8、网格 1/4」写（≈ 原来的一半）。 */
    if (ui.view === 'snippets') {
      var grid = ui.snipView === 'grid';
      var ratio = grid ? 0.25 : 0.375;
      var cards = $$('#view .snip');
      for (var i = 0; i < cards.length; i++) {
        var w = cards[i].clientWidth;
        if (w > 0) cards[i].style.setProperty('--menu-w', Math.round(w * ratio) + 'px');
      }
    }
    /* R68b：来源 / 时间 / 文件夹 标签行切换时平滑滑动高亮 */
    try { glideChips(); } catch (e) {}
  }
  function go(view) {
    try { if (view === 'about') { setTimeout(function(){ startAboutHue(); }, 60); } else { stopAboutHue(); } } catch (e) { }
    /* 拾光库已移除，旧的 go('starred') 一律落到时光轴，
       连 ui.view / app.view 回投也一起归一，避免原生再恢复出无效视图。 */
    if (view === 'starred') view = 'timeline';
    /* WebView 因后台回收重建时，从 localStorage 恢复到切走前的页面；
       同时写到原生 Prefs 作为兜底（file:// localStorage 在个别 ROM 会丢）。 */
    try { localStorage.setItem(ui.lastViewKey, view); } catch (e) {}
    try { act('app.view', { view: view }); } catch (e) {}
    if (ui.replay.playing) stopReplay();
    ui.view = view; ui.multi = false; ui.multiKind = null; ui.selected = {};
    ui.detail = null; ui.drawer = false;
    ui.snipSort = false; ui.groupMenu = null; ui.toolMenu = null;
    ui.cardMore = {};
    ui.setPopFor = null; ui.notifyApp = 'all'; ui.notifyRange = 'all';
    $('#drawer').classList.remove('open');
    $('#view').scrollTop = 0;
    render();
  }

  /* --------------------------------------------------------- setting actions */
  /* 画圈两种手势已移除（几乎用不上，还容易和拖球抢）；
     横上折 / 横下折也去掉了 —— 折线轨迹会和拖球互相误判。 */
  /* 手势时限档位 —— 从手指碰到球开始计时，超过就不当手势。 */

  function settingButton(key) {
    switch (key) {
      case 'appLock':
        /* 应用内 PIN 锁是纯 View 实现，不依赖系统 Keyguard。
           已设 PIN 时必须先验证原 PIN，否则任何人都能直接改成自己的 PIN。 */
        if (B && db.status && db.status.pin) {
          ui.lock = { mode: 'auth', next: 'setup', step: 1, pin: '', first: '', old: '', hint: '' };
          renderLock(); return;
        }
        ui.lock = { mode: 'setup', next: '', step: 1, pin: '', first: '', old: '', hint: '' };
        renderLock(); return;
      case 'clearAll':
        confirmBox('清除全部记录', '将删除时光轴与通知记录；已收藏的记录与摘要集保留（收藏需先取消才能删除）。此操作不可撤销。', function () {
          actResult('data.clearAll', {}, '已清除全部记录'); go('timeline');
        }, '删除'); return;
      case 'cleanupNow': cleanupSheet(); return;
      case 'cacheClear': {
        var cs = (db.status && db.status.cacheSize) || '0 KB';
        confirmBox('清除缓存', '当前缓存 ' + cs + '，清理的是临时文件与解码缓存；' +
          '时光轴、通知记录与设置都不会被删除。', function () {
          var cr = act('cache.clear', {}) || {};
          reload(); render();
          toast(cr.msg || '缓存已清理', cr.ok === false ? 'warn' : '');
        }, '清理'); return;
      }
      case 'shizukuAuth': shizukuSheet(); return;
      case 'exportNow': doExport(); return;
      /* SyncClipboard 的 HTTP 请求在原生后台线程跑，这里只给「已开始」反馈，
         真正的成功 / 失败由 TM_ANDROID.onAsync 回投 toast。 */
      case 'scTest': case 'scSyncNow': case 'scPullNow': case 'scPushNow': {
        var scArgs = {
          url: state.settings.scUrl || '', user: state.settings.scUser || '',
          pass: state.settings.scPass || ''
        };
        var scName = key === 'scTest' ? 'sc.test'
          : key === 'scSyncNow' ? 'sc.sync'
          : key === 'scPullNow' ? 'sc.pull' : 'sc.push';
        var scRes = act(scName, scArgs) || {};
        var scHint = key === 'scTest' ? '正在测试 SyncClipboard 连接…'
          : key === 'scSyncNow' ? '正在双向同步…'
          : key === 'scPullNow' ? '正在从服务器下载…' : '正在上传本机剪切板…';
        toast(scRes.ok === false ? (scRes.msg || '操作失败') : (scRes.msg || scHint),
          scRes.ok === false ? 'warn' : '');
        return;
      }
      case 'scPushFile': {
        var spk = act('sc.pick', {}) || {};
        toast(spk.ok === false ? (spk.msg || '打不开文件选择器') : (spk.msg || '请选择要上传的图片或文件'));
        return;
      }
      case 'importData':
        if (B) { act('import', {}); toast('选择备份后需要输入导出时的 PIN 码解密'); return; }
        $('#import-file').click(); return;
      case 'permissionStatus':
        act('auth.permissions', {}); return;
      case 'pinClear': {
        confirmBox('清除应用锁 PIN',
          '清除后进入应用不再需要 PIN。已用当前 PIN 加密的备份仍需要原 PIN 才能导入。接下来需要先输入原 PIN。',
          function () {
            if (B && db.status && db.status.pin) {
              ui.lock = { mode: 'auth', next: 'clear', step: 1, pin: '', first: '', old: '', hint: '' };
              renderLock(); return;
            }
            var pc = act('vault.clearPin', { old: '' }) || {};
            if (db.status) db.status.pin = false;
            toast(pc.msg || '已清除应用锁 PIN');
            render();
          }, '继续');
        return;
      }
      case 'exportLog': logSheet(); return;
      case 'batteryOptim': act('auth.open', { kind: 'battery' }); return;
      case 'autoStart': act('auth.open', { kind: 'autostart' }); return;
      case 'resetSettings':
        confirmBox('恢复默认设置', '仅重置设置项，不会删除任何记录。', function () {
          state.settings = Object.assign({}, defaults); save(); toast('已恢复默认设置'); render();
        }); return;
    }
  }

  function doExport() {
    /* 只有「设过 PIN 但缺可复原口令」这种旧版残留才强制重设；
       完全没设 PIN 时允许明文导出（同步同理），由用户自行权衡。 */
    if (B && db.status && db.status.pin && !db.status.pinBackupReady) {
      confirmBox('需要重新设置应用锁 PIN',
        '导出与自动备份使用你的应用锁 PIN 码加密；当前 PIN 是旧版本写入的，缺少可复原口令。现在设置 6–8 位 PIN？',
        function () {
          ui.lock = { mode: 'auth', next: 'setup', step: 1, pin: '', first: '', old: '', hint: '' };
          renderLock();
        }, '去设置');
      return;
    }
    var enc = B && db.status && !!db.status.pin;
    confirmBox('导出备份',
      enc
        ? '将使用你的应用锁 PIN 码加密本次备份。\n导入恢复时需要输入此 PIN 码才能解密。'
        : '当前未设置应用锁 PIN，本次备份将以明文导出（不加密）。\n建议先在「应用锁 PIN」中设置 PIN 以保护备份内容。',
      function () {
        var r = act('export', {});
        if (r && r.ok === false) toast(r.msg || '导出失败', 'warn');
        else if (r && r.msg) toast(r.msg);
      }, '导出');
  }
  function pullRefresh() {
    if (B) { try { B.action('status', '{}'); } catch (e) {} }
    reload(); render();
    toast('已刷新');
  }

  function handleAct(actName, el, id) {
    var r, s, n;
    switch (actName) {
      case 'nav':
        /* 只有「开栏那一下的幽灵点击」需要忽略 —— 真手指按下会带 pointerdown，
           那条路径已经在下面把 drawerOpenedAt 清掉了，所以正常点击不会再被吞。 */
        if (ui.drawerOpenedAt && Date.now() - ui.drawerOpenedAt < 500) {
          ui.drawerOpenedAt = 0; return;
        }
        ui.tagDel = null; go(id); return;
      /* 折叠区展开 / 收起（默认折叠） */
      case 'nav-fold':
        ui.navFoldOpen = !ui.navFoldOpen; renderNav(); return;
      case 'tl-palette': {
        var pg = null;
        (D.SETTING_GROUPS || []).forEach(function (grp) {
          (grp.items || []).forEach(function (it) { if (it.key === 'palette') pg = it; });
        });
        var opts = (pg && pg.options) ? pg.options.map(function (o) { return o[0]; }) : ['olive'];
        var cur = state.settings.palette || 'olive';
        var pool = opts.filter(function (x) { return x !== cur; });
        if (!pool.length) pool = opts;
        var pick = pool[Math.floor(Math.random() * pool.length)];
        state.settings.palette = pick;
        save();
        render();
        /* 按压弹起动画（render 后对新元素重播 class） */
        try {
          var hero = document.querySelector('.tl-hero');
          if (hero) { hero.classList.remove('tl-pressed'); void hero.offsetWidth; hero.classList.add('tl-pressed'); }
        } catch (e) {}
        return;
      }

      /* ---- 设置：现代下拉选择 ---- */
      case 'setting-select-open': {
        var sk = el.getAttribute('data-key');
        ui.setPopFor = ui.setPopFor === sk ? null : sk;
        render(); return;
      }
      case 'setting-select-pick': {
        var sck = el.getAttribute('data-key');
        state.settings[sck] = id;
        ui.setPopFor = null; save(); render();
        if (sck === 'palette') {
          var pl = state.settings.palette;
          var pn = '';
          (D.SETTING_GROUPS || []).forEach(function (g) {
            (g.items || []).forEach(function (x) {
              if (x.key === 'palette') (x.options || []).forEach(function (o) { if (o[0] === pl) pn = o[1]; });
            });
          });
          toast('配色已切换' + (state.settings.paletteIcon !== false
            ? ' · 桌面图标同步' + (pn ? '为「' + pn + '」' : '')
            : ' · 图标保持不动'));
        }
        return;
      }
      /* ---- 来源筛选 ---- */
      case 'src-pick':
        /* 换来源时同步复位应用筛选，避免旧应用在新来源下筛出空列表 */
        ui.srcFilter = id; ui.tlApp = 'all'; ui.notifyApp = 'all'; pruneSelection(); render(); return;
      /* ---- 手动清理分类 ---- */
      case 'cleanup-toggle': {
        ui.cleanupPick[id] = !ui.cleanupPick[id];
        if (el && el.classList) el.classList.toggle('on', !!ui.cleanupPick[id]);
        var cb = el && el.querySelector ? el.querySelector('.cbox') : null;
        if (cb) cb.innerHTML = ui.cleanupPick[id] ? ic('check') : '';
        return;
      }
      case 'cleanup-all': {
        var anyOff = Object.keys(ui.cleanupPick).filter(function (k) { return !ui.cleanupPick[k]; }).length;
        $$('.cleanup-row').forEach(function (row) {
          var k = row.getAttribute('data-id');
          ui.cleanupPick[k] = true;
          row.classList.add('on');
          var c = row.querySelector('.cbox'); if (c) c.innerHTML = ic('check');
        });
        return;
      }
      case 'cleanup-run': {
        var keys = Object.keys(ui.cleanupPick).filter(function (k) { return ui.cleanupPick[k]; });
        if (!keys.length) { toast('请先勾选要清理的类别', 'warn'); return; }
        confirmBox('清理所选', '将清理 ' + keys.length + ' 个类别的内容，此操作不可撤销。', function () {
          var cr2 = act('cleanup.selected', { keys: keys });
          toast((cr2 && cr2.msg) || ('已清理 ' + ((cr2 && cr2.count) || 0) + ' 条'));
          closeSheet(); reload(); render();
        }, '清理'); return;
      }
      case 'about-policy': openPrivacyPolicy(); return;
      case 'about-license': openLicenseSheet(); return;
      case 'about-thanks': thanksSheet(); return;
      case 'about-terms': openTermsSheet(); return;
      case 'check-update': checkUpdate(); return;
      case 'open.url': {
        var u = (el && el.getAttribute && el.getAttribute('data-url')) || '';
        if (!u) { toast('链接无效', 'warn'); return; }
        var rr = act('open.url', { url: u });
        if (rr && rr.ok === false) toast(rr.msg || '打不开链接', 'warn');
        return;
      }
      case 'about-github': {
        act('open.url', { url: 'https://github.com/Snowix/Rewind' });
        toast('正在打开项目开源地址'); return;
      }
      case 'theme':
        state.settings.theme = document.documentElement.getAttribute('data-theme') === 'dark' ? 'light' : 'dark';
        save(); render(); return;
      case 'capture':
        if (B && !db.status.service) { act('auth.accessibility', {}); toast('请在系统设置中开启「拾光机」'); }
        else { state.settings.enabled = !state.settings.enabled; save(); toast(state.settings.enabled ? '采集已开启' : '采集已暂停'); render(); }
        return;
      case 'pull-refresh': pullRefresh(); return;
      case 'tl-app-pick': ui.tlApp = id; pruneSelection(); render(); return;
      case 'card-more': {
        /* 点「更多」也走滑动 —— 只切 class，不整页重渲染，
           否则新节点一上来就是展开态，看不出推挤动画。 */
        var was = !!ui.cardMore[id];
        ui.cardMore = {};
        $$('.data-card.open-actions, .snip.open-actions').forEach(function (n) {
          n.classList.remove('open-actions');
          n.style.removeProperty('--slide');
          n.style.removeProperty('--x-menu');
        });
        if (!was) {
          ui.cardMore[id] = true;
          var host = el && el.closest ? el.closest('.data-card, .snip') : null;
          if (host) {
            /* 先把菜单宽度钉成像素，再展开 —— 百分比在这里各算各的会导致错位。 */
            try {
              var mi = host.querySelector('.card-actions');
              if (mi && mi.offsetWidth > 0) host.style.setProperty('--menu-w', mi.offsetWidth + 'px');
            } catch (e) {}
            host.classList.add('open-actions');
          }
        }
        return;
      }
      /* 点内容本身即编辑（多选态下仍然是切换选中）。 */
      case 'tl-range-pick': ui.tlRange = id; ui.tlDay = ''; ui.tlFold = {}; pruneSelection(); render(); return;
      /* 点日期行：折叠 / 展开当天；处于「全折叠」时只展开这一天，其余继续收起。 */
      case 'tl-day-fold': {
        if (ui.tlFoldLongPressed) { ui.tlFoldLongPressed = false; return; }
        var tf = ui.tlFold || (ui.tlFold = {});
        if (tf[id]) tlDayKeys().forEach(function (k) { tf[k] = k !== id; });
        else tf[id] = true;
        pruneSelection(); render();
        return;
      }
      case 'bulk-select-all': {
        var allIds = currentMultiIds();
        var allOn = allIds.length && allIds.every(function (x) { return !!ui.selected[x]; });
        ui.selected = {};
        if (!allOn) allIds.forEach(function (x) { ui.selected[x] = 1; });
        render(); return;
      }
      case 'clear-view':
        if (ui.view === 'timeline') { pullRefresh(); return; }
        var label = ui.view === 'snippets' ? '摘要集' : '通知记录';
        var action = ui.view === 'snippets' ? 'snippet.clear' : 'notify.clear';
        confirmBox('一键清空' + label, '将删除' + label + '中的全部内容（已收藏的记录与摘要集不受影响），此操作不可撤销。', function () {
          actResult(action, {}, label + '已清空');
        }, '清空'); return;
      case 'tl-density':
        state.settings.density = id; save(); render(); return;
      /* 剪切板多选：收藏的保留，只删没收藏的 */
      case 'bulk-clip-delete': {
        n = Object.keys(ui.selected);
        if (!n.length) { toast('请先选择内容', 'warn'); return; }
        var favN = n.filter(function (x) { return isFav(x); });
        var delN = n.filter(function (x) { return !isFav(x); });
        if (!delN.length) { toast('选中的内容都已收藏，先取消收藏再删除', 'warn'); return; }
        confirmBox('删除所选剪切板内容',
          '共 ' + delN.length + ' 条将被删除，不可撤销。' +
          (favN.length ? '已收藏的 ' + favN.length + ' 条会保留。' : ''), function () {
            act('clip.deleteMany', { ids: delN });
            ui.multi = false; ui.multiKind = null; ui.selected = {};
            toast('已删除 ' + delN.length + ' 条' + (favN.length ? '，保留收藏 ' + favN.length + ' 条' : ''));
            reload(); render();
          }, '删除'); return;
      }
      case 'bulk-clip-share': {
        n = Object.keys(ui.selected);
        if (!n.length) { toast('请先选择内容', 'warn'); return; }
        var ordered = db.clips.slice().sort(function (a, b) { return b.ts - a.ts; })
          .filter(function (c) { return !!ui.selected[c.id]; })
          .map(function (c) { return c.text || c.name || ''; })
          .filter(function (t) { return !!t; });
        if (!ordered.length) { toast('所选内容没有可分享的文字', 'warn'); return; }
        var sr = act('share.text', { text: ordered.join('\n\n') });
        if (sr && sr.ok === false) toast(sr.msg || '分享失败', 'warn');
        else toast(n.length > 1 ? '已合并 ' + n.length + ' 条内容分享' : '正在分享');
        return;
      }
      case 'multi-exit':
        ui.multi = false; ui.multiKind = null; ui.selected = {};
        ui.toolMenu = null; ui.groupMenu = null; render(); return;
      case 'bulk-star':
        n = Object.keys(ui.selected);
        n.forEach(function (x) { act('record.star', { id: x, on: true }); });
        toast('已收藏 ' + n.length + ' 条'); reload(); render(); return;
      case 'bulk-snippet':
        act('record.toSnippets', { ids: Object.keys(ui.selected) });
        toast('已加入摘要集'); ui.multi = false; ui.selected = {}; reload(); render(); return;
      case 'bulk-delete':
        n = Object.keys(ui.selected).filter(function (rid) { return !(find(db.records, rid) || {}).starred; });
        if (!n.length) { toast('所选记录都已收藏，需先取消收藏', 'warn'); return; }
        confirmBox('删除所选记录', '共 ' + n.length + ' 条记录将被删除（已收藏的会保留），不可撤销。', function () {
          act('record.deleteMany', { ids: n }); toast('已删除 ' + n.length + ' 条');
          ui.multi = false; ui.selected = {}; reload(); render();
        }, '删除'); return;

      /* 记录卡片右侧：收藏 / 复制 */
      case 'rec-star':
        r = find(db.records, id);
        if (r) { act('record.star', { id: id, on: !r.starred }); reload(); render(); toast(r.starred ? '已取消收藏' : '已收藏'); }
        return;
      case 'rec-copy':
        r = find(db.records, id); if (r) copy(r.text);
        render(); return;

      /* detail */
      case 'detail-close': ui.detail = null; ui.replayFull = false; stopReplay(); render(); return;
      case 'detail-star':
        r = find(db.records, ui.detail);
        if (r) {
          act('record.star', { id: r.id, on: !r.starred });
          reload(); renderDetail(); renderTopbar();
          toast(r.starred ? '已取消收藏' : '已收藏');
        }
        return;
      case 'detail-copy':
        r = find(db.records, ui.detail); if (r) copy(r.text); return;
      case 'detail-snip':
        actResult('snippet.add', { text: (find(db.records, ui.detail) || {}).text || '', group: '收集' }, '已存入摘要集'); return;
      case 'detail-del': {
        var dr = find(db.records, ui.detail);
        if (dr && dr.starred) { toast('这条记录已收藏，请先取消收藏再删除', 'warn'); return; }
        confirmBox('删除记录', '这条记录及其逐帧快照将一并删除。收藏的记录需先取消收藏才能删除。', function () {
          act('record.delete', { id: ui.detail }); ui.detail = null; reload(); render(); toast('已删除');
        }, '删除'); return;
      }
      case 'tag-add':
        s = ($('#tag-input') || {}).value; if (!s || !s.trim()) { toast('请先输入标签', 'warn'); return; }
        r = find(db.records, ui.detail);
        if (r) {
          var tags = (r.tags || []).slice(); if (tags.indexOf(s.trim()) < 0) tags.push(s.trim());
          act('record.tags', { id: r.id, tags: tags }); reload(); renderDetail(); toast('已添加标签');
        } return;
      case 'tag-del':
        r = find(db.records, ui.detail);
        if (r) { act('record.tags', { id: r.id, tags: (r.tags || []).filter(function (t) { return t !== id; }) }); reload(); renderDetail(); }
        return;
      case 'note-add':
        s = ($('#note-input') || {}).value || '';
        act('record.note', { id: ui.detail, note: s }); reload(); renderDetail(); toast('备注已保存'); return;
      case 'replay-play': playReplay(); return;
      case 'replay-prev': ui.replay.idx = Math.max(0, ui.replay.idx - 1); updateReplayDOM(); return;
      case 'replay-next':
        r = find(db.records, ui.detail);
        ui.replay.idx = Math.min((r && r.versions || ['']).length - 1, ui.replay.idx + 1); updateReplayDOM(); return;
      case 'replay-speed': ui.replay.speed = parseFloat(id); renderDetail(); return;
      /* 文字太多时可全屏查看逐帧回放，再点一次退出。 */
      case 'replay-full': ui.replayFull = !ui.replayFull; renderDetail(); return;

      /* 摘要集 */
      /* 分组筛选 —— 只切状态重渲染，不写库。 */
      case 'clip-text-edit': {
        if (ui.multi) {
          if (ui.selected[id]) delete ui.selected[id]; else ui.selected[id] = 1;
          render(); return;
        }
        var cte = find(db.clips, id);
        if (!cte) return;
        clipEditSheet(cte);
        return;
      }
      case 'clip-edit': case 'clip-text-edit-open': {
        var ce = find(db.clips, id);
        if (ce) clipEditSheet(ce);
        return;
      }
      case 'clip-edit-save': {
        var cv = (document.getElementById('f-clip-edit') || {}).value;
        if (cv === undefined) return;
        var cer = act('clip.edit', { id: id, text: cv }) || {};
        if (cer.ok === false) { toast(cer.msg || '保存失败', 'warn'); return; }
        closeSheet(); reload(); render(); toast('已保存修改'); return;
      }
      case 'clip-group': ui.clipGroup = id || 'all'; pruneSelection(); render(); return;
      case 'clip-group-open': clipGroupSheet(find(db.clips, id)); return;
      case 'clip-group-pick': {
        act('clip.group', { id: id, group: (el && el.getAttribute('data-group')) || '' });
        closeSheet(); reload(); render(); toast('已分组'); return;
      }
      case 'clip-group-save': {
        var ng = (($('#f-clip-group') || {}).value || '').trim();
        if (!ng) { toast('请输入分组名', 'warn'); return; }
        act('clip.group', { id: id, group: ng });
        closeSheet(); reload(); render(); toast('已分组到「' + ng + '」'); return;
      }
      case 'clip-read':
        r = act('clip.readCurrent', {}); if (r && r.ok === false) toast(r.msg || '未读到新内容', 'warn');
        else toast('已保存剪切板内容'); reload(); render(); return;
      case 'clip-add':
        openSheet('<div class="sheet-head"><strong>新增剪切板内容</strong><button class="icon-btn" data-act="sheet-close">' + ic('x') + '</button></div>' +
          '<div class="field"><label>内容</label><textarea id="f-clip-text" class="note-area" placeholder="粘贴或输入文字…"></textarea></div>' +
          '<div class="sheet-actions"><button class="btn" data-act="sheet-close">取消</button><button class="btn primary" data-act="clip-save">保存</button></div>'); return;
      case 'clip-save':
        s = ($('#f-clip-text') || {}).value || ''; if (!s.trim()) { toast('内容不能为空', 'warn'); return; }
        act('clip.add', { text: s }); closeSheet(); reload(); render(); toast('已保存'); return;
      case 'clip-copy':
        copy((find(db.clips, id) || {}).text || ''); render(); return;
      /* 图片 / 文件记录 —— 打开、上传、下载都交给原生，网页只发 id。 */
      /* 多选态下点图片 / 文件卡片本体是「勾选」，不再打开预览。 */
      case 'clip-open':
        if (ui.multi) { if (ui.selected[id]) delete ui.selected[id]; else ui.selected[id] = 1; render(); return; }
        actResult('clip.open', { id: id }, ''); return;
      case 'clip-upload':
        actResult('clip.upload', { id: id }, '已上传到 SyncClipboard'); return;
      case 'clip-download':
        actResult('clip.download', { id: id }, '已下载'); return;
      case 'clip-snip':
        s = find(db.clips, id);
        if (s) { act('clip.toSnippet', { id: id }); closeSheet(); reload(); render(); toast('已存入摘要集'); }
        return;
      case 'clip-fav': {
        state.clipFav = state.clipFav || {};
        state.clipFav[id] = !state.clipFav[id];
        if (!state.clipFav[id]) delete state.clipFav[id];
        render();
        toast(isFav(id) ? '已收藏，这条不会被删除' : '已取消收藏');
        return;
      }
      case 'clip-group-add': {
        openSheet('<div class="sheet-head"><strong>新建分组</strong>' +
          '<button class="icon-btn" data-act="sheet-close">' + ic('x') + '</button></div>' +
          '<label class="ai-fld"><span>分组名称</span>' +
          '<input id="f-clip-grp-new" class="text-input" placeholder="例：地址 / 工作 / 常用" data-no-swipe></label>' +
          '<div class="sheet-actions"><button class="btn" data-act="sheet-close">取消</button>' +
          '<button class="btn primary" data-act="clip-group-add-save">新建</button></div>');
        return;
      }
      case 'clip-group-add-save': {
        var gn = (($('#f-clip-grp-new') || {}).value || '').trim();
        if (!gn) { toast('分组名不能为空', 'warn'); return; }
        state.clipGroups = state.clipGroups || [];
        if (state.clipGroups.indexOf(gn) < 0) state.clipGroups.push(gn);
        if (state.deletedClipGroups) {
          var dg = state.deletedClipGroups.indexOf(gn);
          if (dg >= 0) state.deletedClipGroups.splice(dg, 1);
        }
        ui.clipGroup = gn;
        closeSheet();
        render();
        toast('已新建分组「' + gn + '」');
        return;
      }
      case 'clip-del': {
        if (isFav(id)) { toast('已收藏的内容不能直接删除，先取消收藏', 'warn'); return; }
        var cd = find(db.clips, id) || {};
        var cprev = String(cd.text || '').replace(/\s+/g, ' ').slice(0, 28);
        confirmBox('删除剪切板内容', '将删除「' + (cprev || '这条内容') + '」，不可撤销。', function () {
          act('clip.delete', { id: id }); reload(); render(); toast('已删除');
        }, '删除'); return;
      }

      /* snippets */
      case 'clip-refresh': {
        /* 「刷新」应先向系统读一次当前剪切板，再重读本地库：
           只 reload() 的话，用户在别处复制完进来点刷新，看起来就像「读不到」。 */
        var crr = act('clip.readCurrent', {}) || {};
        reload(); render();
        /* 开了 SyncClipboard 时，刷新顺带跑一轮双向同步；结果由 onAsync 回投。 */
        if (B && state.settings.scEnable) {
          act('sc.sync', {
            url: state.settings.scUrl || '', user: state.settings.scUser || '',
            pass: state.settings.scPass || ''
          });
        }
        toast(crr.ok === false ? (crr.msg || '没有读到新的剪切板内容') : (crr.msg || '已刷新剪切板'),
          crr.ok === false ? 'warn' : '');
        return;
      }
      case 'clip-view': ui.clipView = id; render(); return;
      /* 剪切板页「刷新」= 重读本机记录 + 已开启时的即时同步。 */

      case 'snip-view': ui.snipView = id; render(); return;
      case 'snip-group': ui.snipGroup = id; pruneSelection(); render(); return;
      case 'snip-add': snippetSheet(null); return;
      case 'snip-edit': snippetSheet(find(db.snippets, id)); return;
      case 'snip-text-edit':
        if (ui.multi) {
          if (ui.selected[id]) delete ui.selected[id]; else ui.selected[id] = 1;
          render(); return;
        }
        snippetSheet(find(db.snippets, id)); return;
      case 'snip-save':
        s = ($('#f-snip-text') || {}).value || '';
        var pickedChip = $('#f-snip-groups .sg-choice.on');
        var grp = pickedChip ? (pickedChip.getAttribute('data-id') || '') : '';
        if (!s.trim()) { toast('内容不能为空', 'warn'); return; }
        if (id) act('snippet.update', { id: id, text: s, group: grp });
        else act('snippet.add', { text: s, group: grp });
        closeSheet(); reload(); render(); toast('已保存'); return;
      case 'snip-sheet-group':
        $$('#f-snip-groups .sg-choice').forEach(function (b) { b.classList.remove('on'); });
        if (el) el.classList.add('on');
        return;
      case 'snip-sheet-group-add': {
        var grow = $('#f-snip-group-row');
        if (grow) { grow.style.display = 'flex'; var gi = $('#f-snip-group-new'); if (gi) gi.focus(); }
        return;
      }
      case 'snip-sheet-group-save': {
        var gname = (($('#f-snip-group-new') || {}).value || '').trim();
        if (!gname) { toast('请输入分组名', 'warn'); return; }
        state.snippetGroups = state.snippetGroups || [];
        if (state.snippetGroups.indexOf(gname) < 0) state.snippetGroups.push(gname);
        save();
        var picked2 = $('#f-snip-groups .sg-choice.on');
        var keep = picked2 ? (picked2.getAttribute('data-id') || '') : '';
        var gbox2 = $('#f-snip-groups');
        if (gbox2) gbox2.innerHTML =
          '<button type="button" class="group-chip sg-choice" data-act="snip-sheet-group" data-id="">不分组</button>' +
          snippetGroupChoices(gname) +
          '<button type="button" class="group-chip add" data-act="snip-sheet-group-add" title="新建分组">' + ic('plus') + '</button>';
        var grow2 = $('#f-snip-group-row'); if (grow2) grow2.style.display = 'none';
        var gnew2 = $('#f-snip-group-new'); if (gnew2) gnew2.value = '';
        toast('已新建分组「' + gname + '」'); return;
      }
      case 'snip-copy': copy((find(db.snippets, id) || {}).text || ''); render(); return;
      case 'snip-del':
        confirmBox('删除片段', '该片段将被永久删除。', function () { act('snippet.delete', { id: id }); reload(); render(); }, '删除'); return;
      case 'snip-group-edit':
        /* 从卡片内联展开分组菜单，不再弹出占屏的选择列表 */
        ui.groupMenu = ui.groupMenu === id ? null : id; render(); return;
      case 'snip-group-inline-pick':
        s = find(db.snippets, id);
        if (s) {
          var pickedGroup = el ? (el.getAttribute('data-group') || '') : '';
          act('snippet.update', { id: id, text: s.text, group: pickedGroup });
          ui.groupMenu = null; reload(); render();
          toast(pickedGroup ? '已归入「' + pickedGroup + '」' : '已移出分组');
        }
        return;
      case 'snip-group-inline-add': {
        var inp = $('.snip-group-new[data-new="' + id + '"]');
        if (!inp) return;
        if (!inp.style.display || inp.style.display === 'none') { inp.style.display = 'block'; inp.focus(); return; }
        var gn = (inp.value || '').trim();
        if (!gn) { toast('请输入分组名', 'warn'); return; }
        state.snippetGroups = state.snippetGroups || [];
        if (state.snippetGroups.indexOf(gn) < 0) state.snippetGroups.push(gn);
        save();
        var sn2 = find(db.snippets, id);
        if (sn2) act('snippet.update', { id: id, text: sn2.text, group: gn });
        ui.groupMenu = null; reload(); render(); toast('已新建分组「' + gn + '」并应用'); return;
      }
      case 'snip-group-pick':
        s = find(db.snippets, id);
        if (s) {
          var pickedGroup2 = el ? (el.getAttribute('data-group') || '') : '';
          act('snippet.update', { id: id, text: s.text, group: pickedGroup2 });
          closeSheet(); reload(); render();
        }
        return;
      case 'snip-group-add': groupSheet(id); return;
      case 'snip-group-create': {
        s = (($('#f-group-new') || {}).value || '').trim();
        if (!s) { toast('请输入分组名', 'warn'); return; }
        state.snippetGroups = state.snippetGroups || [];
        if (state.snippetGroups.indexOf(s) < 0) state.snippetGroups.push(s);
        save();
        if (id) { var sn = find(db.snippets, id); if (sn) act('snippet.update', { id: id, text: sn.text, group: s }); }
        closeSheet(); reload(); render();
        toast(id ? '已新建分组并应用到片段' : '已新建分组'); return;
      }
      case 'snip-drag': toast('长按片段卡片即可拖动排序'); return;
      case 'snip-sort':
        ui.snipSort = !ui.snipSort; ui.multi = false; ui.selected = {}; ui.groupMenu = null;
        render(); toast(ui.snipSort ? '排序模式：长按卡片拖动' : '已退出排序模式'); return;
      case 'bulk-snip-move':
        ui.toolMenu = ui.toolMenu === 'snip-move' ? null : 'snip-move';
        renderTopbar(); return;
      case 'bulk-snip-group-pick': {
        n = Object.keys(ui.selected);
        if (!n.length) { toast('请先选择片段', 'warn'); return; }
        var dest = el ? (el.getAttribute('data-id') || '') : '';
        act('snippet.moveMany', { ids: n, group: dest });
        ui.multi = false; ui.multiKind = null; ui.selected = {}; ui.toolMenu = null;
        reload(); render(); toast(dest ? '已移动到「' + dest + '」' : '已移出分组'); return;
      }
      case 'bulk-snip-delete':
        n = Object.keys(ui.selected);
        if (!n.length) { toast('请先选择片段', 'warn'); return; }
        confirmBox('删除所选片段', '共 ' + n.length + ' 条片段将被删除，不可撤销。', function () {
          act('snippet.deleteMany', { ids: n }); toast('已删除 ' + n.length + ' 条');
          ui.multi = false; ui.multiKind = null; ui.selected = {}; ui.toolMenu = null;
          reload(); render();
        }, '删除'); return;
      case 'bulk-notify-delete':
        n = Object.keys(ui.selected);
        if (!n.length) { toast('请先选择通知', 'warn'); return; }
        confirmBox('删除所选通知', '共 ' + n.length + ' 条通知记录将被删除，不可撤销。', function () {
          act('notify.deleteMany', { ids: n }); toast('已删除 ' + n.length + ' 条');
          ui.multi = false; ui.multiKind = null; ui.selected = {};
          reload(); render();
        }, '删除'); return;

      /* 通知笺 */
      case 'notify-cat': ui.notifyCat = id; pruneSelection(); render(); return;
      case 'notify-app-pick': ui.notifyApp = id; pruneSelection(); render(); return;
      case 'notify-range-pick': ui.notifyRange = id; pruneSelection(); render(); return;
      case 'notify-restore':
        r = act('notify.restore', { id: id });
        toast(r && r.ok === false ? (r.msg || '恢复失败') : (r && r.msg) || '已恢复到通知栏', r && r.ok === false ? 'warn' : '');
        closeSheet(); render(); return;
      case 'notify-blacklist':
        s = find(db.notifications, id);
        if (s) {
          r = act('notify.blacklist', { id: id, app: s.app, pkg: s.pkg || s.app });
          toast(r && r.ok === false ? (r.msg || '加入失败') : '已加入黑名单，此后不再监听该应用通知');
          closeSheet(); reload(); render();
        }
        return;
      case 'notify-unblacklist':
        act('notify.unblacklist', { key: id }); closeSheet(); reload(); render(); toast('已移出黑名单'); return;
      case 'notify-blacklist-manage': blacklistSheet(); return;
      case 'notify-blacklist-pick': blacklistPickSheet(); return;
      case 'notify-blacklist-add': {
        var br = act('notify.blacklist', { pkg: id, app: (el && el.getAttribute('data-name')) || id }) || {};
        toast(br.msg || '已加入黑名单');
        reload();
        ui.blApps = null;
        blacklistPickSheet();
        return;
      }
      case 'notify-copy': copy((find(db.notifications, id) || {}).text || ''); render(); return;
      /* 打开通知 = 拉起来源应用 */
      case 'notify-open': {
        var nr = act('notify.open', { id: id }) || {};
        toast(nr.msg || (nr.ok === false ? '打开失败' : '已打开应用'), nr.ok === false ? 'warn' : 'ok');
        if (nr.ok !== false) closeSheet();
        return;
      }
      case 'notify-del': {
        var nd = find(db.notifications, id) || {};
        var nprev = String(nd.title || nd.text || '这条通知').replace(/\s+/g, ' ').slice(0, 28);
        confirmBox('删除通知', '将删除「' + (nprev || '这条通知') + '」，不可撤销。', function () {
          act('notify.delete', { id: id }); reload(); render(); toast('已删除');
        }, '删除'); return;
      }

      /* apps */
      case 'app-add-open': appAddSheet(); return;
      case 'app-add-system': {
        ui.appAddSystem = !ui.appAddSystem;
        var sysSw = document.querySelector('[data-act="app-add-system"]');
        if (sysSw) sysSw.classList.toggle('on', ui.appAddSystem);
        var sysBox = document.getElementById('app-add-list');
        if (sysBox) sysBox.innerHTML = appAddRows();
        return;
      }
      case 'app-add-toggle': {
        if (ui.appAddSel[id]) delete ui.appAddSel[id]; else ui.appAddSel[id] = 1;
        var addBox = document.getElementById('app-add-list');
        if (addBox) addBox.innerHTML = appAddRows();
        return;
      }
      case 'app-add-manual': {
        var addPkgEl = document.getElementById('app-add-pkg');
        var addPkg = addPkgEl ? addPkgEl.value.trim() : '';
        if (!addPkg) { toast('请输入包名', 'warn'); return; }
        registerManagedApp(addPkg);
        return;
      }
      case 'app-add-confirm': {
        var picked = Object.keys(ui.appAddSel || {});
        if (!picked.length) { toast('请先选择应用', 'warn'); return; }
        picked.forEach(function (k) { registerManagedApp(k, true); });
        closeSheet(); render(); toast('已加入 ' + picked.length + ' 个应用'); return;
      }
      case 'app-remove':
      case 'app-hide': {
        state.managedApps = (state.managedApps || []).filter(function (k) { return k !== id; });
        state.whitelist = (state.whitelist || []).filter(function (k) { return k !== id; });
        delete state.appRules[id];
        state.hiddenApps = state.hiddenApps || [];
        if (state.hiddenApps.indexOf(id) < 0) state.hiddenApps.push(id);
        act('apps.remove', { id: id }); save();
        closeSheet(); render();
        toast('已从管理界面移除'); return;
      }
      case 'app-purge': {
        var purgeIds = db.records.filter(function (r) { return r.app === id; }).map(function (r) { return r.id; });
        if (!purgeIds.length) { toast('该应用没有记录'); return; }
        act('record.deleteMany', { ids: purgeIds });
        state.hiddenApps = state.hiddenApps || [];
        if (state.hiddenApps.indexOf(id) < 0) state.hiddenApps.push(id);
        state.managedApps = (state.managedApps || []).filter(function (k) { return k !== id; });
        save(); reload(); closeSheet(); render();
        toast('已清除 ' + purgeIds.length + ' 条记录'); return;
      }
      case 'app-unhide': {
        state.hiddenApps = [];
        save(); closeSheet(); render();
        toast('已恢复显示所有应用'); return;
      }
      case 'app-ignore':
        state.appRules[id] = state.appRules[id] === 'ignore' ? 'allow' : 'ignore'; save(); render();
        toast(state.appRules[id] === 'ignore' ? '已忽略该应用' : '已恢复采集'); return;
      case 'app-whitelist':
        n = state.whitelist.indexOf(id);
        if (n >= 0) state.whitelist.splice(n, 1); else state.whitelist.push(id);
        save(); render();
        toast(state.whitelist.indexOf(id) >= 0 ? '已加入采集白名单' : '已移出采集白名单'); return;
      /* 应用管理里的圈圈按钮 = 通知黑名单开关（原「通知笺」右侧黑名单入口并入此处） */
      case 'app-notify-block': {
        var blNow = (db.status.notifyBlacklist || []).indexOf(id) >= 0;
        var br1 = act(blNow ? 'notify.unblacklist' : 'notify.blacklist', { key: id, pkg: id }) || {};
        if (br1.ok === false) { toast(br1.msg || '操作失败', 'warn'); return; }
        reload(); render();
        toast(blNow ? '已移出通知黑名单，恢复监听' : '已加入通知黑名单，不再监听该应用通知');
        return;
      }

      /* 全局搜索 */
      case 'search-run': runSearch(el.getAttribute('data-run')); return;
      /* 主页搜索框的搜索范围设置 */
      case 'search-scope-open': searchScopeSheet(); return;
      case 'search-scope-toggle': {
        state.searchScopes = state.searchScopes || {};
        SEARCH_SCOPES.forEach(function (s) { if (state.searchScopes[s[0]] === undefined) state.searchScopes[s[0]] = true; });
        state.searchScopes[id] = !state.searchScopes[id];
        save();
        /* 原地切开关，不重建弹窗，避免每点一次就重播滑入动画 */
        var sw = el.closest && el.closest('[data-act="search-scope-toggle"]');
        if (sw) sw.classList.toggle('on', !!state.searchScopes[id]);
        renderSearchPanel();
        return;
      }
      case 'search-scope-all': {
        state.searchScopes = {};
        SEARCH_SCOPES.forEach(function (s) { state.searchScopes[s[0]] = id === 'on'; });
        save();
        searchScopeSheet(true);
        renderSearchPanel();
        return;
      }
      case 'sheet-close':
        /* 弹窗是叠在上一层弹窗上的，返回只退一层。 */
        if (sheetBack()) return;
        closeSheet(); return;
      case 'shizuku-request': {
        var sq = act('shizuku.request', {}) || {};
        toast(sq.msg || '已向 Shizuku 请求授权', sq.ok === false ? 'warn' : '');
        /* 授权对话框是异步的；这里先刷一次状态，点「允许」后由 shizukuResult 再刷。 */
        setTimeout(function () { if (ui.shizukuOpen) shizukuSheet(); }, 1500);
        return;
      }
      case 'shizuku-open': {
        var so = act('shizuku.open', {}) || {};
        toast(so.msg || '已打开 Shizuku', so.ok === false ? 'warn' : '');
        return;
      }
      case 'sheet-full': {
        /* 全屏编辑开关（摘要集编辑弹窗右上角）。 */
        var sh = document.querySelector('#sheet-layer .sheet');
        if (!sh) return;
        var fs = sh.classList.toggle('fs');
        el.innerHTML = ic(fs ? 'shrink' : 'expand');
        el.setAttribute('title', fs ? '退出全屏' : '全屏编辑');
        var ta = sh.querySelector('textarea');
        if (ta) setTimeout(function () { ta.focus(); }, 30);
        return;
      }
      case 'dialog-cancel': closeDialog(); return;
      case 'dialog-ok':
        var fn = ui.confirmFn; closeDialog(); if (fn) fn(); return;
      case 'lock-key': lockKey(id); return;
      case 'lock-del': if (ui.lock) { ui.lock.pin = ui.lock.pin.slice(0, -1); ui.lock.hint = ''; renderLock(); } return;
      case 'lock-confirm':
        if (ui.lock && ui.lock.pin.length >= (ui.lock.mode === 'setup' ? 6 : 4)) lockSubmit();
        else toast('请输入 6–8 位 PIN', 'warn');
        return;
      case 'lock-bio': lockBio(); return;
      case 'lock-cancel':
        if (ui.lock && ui.lock.mode !== 'unlock') { ui.lock = null; renderLock(); render(); }
        else if (B) { try { B.finish(); } catch (e) {} }
        return;
      case 'nav-tag-reset': ui.tagDel = null; return;
      case 'auth.open': {
        var ar = act('auth.open', { kind: id || 'appDetails' });
        if (ar && ar.msg) toast(ar.msg);
        return;
      }
      case 'log-save': case 'log-share': {
        var lr = act(actName === 'log-save' ? 'log.save' : 'log.share', {});
        if (lr && lr.msg) toast(lr.msg, lr.ok === false ? 'warn' : '');
        return;
      }
      case 'donate-save': {
        if (B) {
          var dr = act('image.saveAsset', { name: 'reward_qrcode.png' });
          toast((dr && dr.msg) || '已保存赞赏码到相册', dr && dr.ok === false ? 'warn' : '');
        } else {
          var dl = document.createElement('a');
          dl.href = 'reward_qrcode.png'; dl.download = '拾光机-赞赏码.png';
          document.body.appendChild(dl); dl.click(); document.body.removeChild(dl);
          toast('设计预览：已下载赞赏码');
        }
        return;
      }
      case 'tag-delete': {
        var raw = String(id || ''), sep = raw.indexOf(':');
        var kind = sep < 0 ? '' : raw.slice(0, sep), key = sep < 0 ? '' : raw.slice(sep + 1);
        if (!key || kind !== 'group') return;
        confirmBox('删除标签', '「' + key + '」将从标签栏移除，标签下的内容会保留。', function () {
          state.deletedGroups = (state.deletedGroups || []).concat([key]);
          state.snippetGroups = (state.snippetGroups || []).filter(function (x) { return x !== key; });
          db.snippets.forEach(function (x) { if (x.group === key) x.group = ''; });
          act('snippet.removeGroup', { group: key });
          if (ui.snipGroup === key) ui.snipGroup = 'all';
          save(); ui.tagDel = null;
          toast('已删除标签「' + key + '」，内容已保留');
          render();
        }, '删除');
        return;
      }
      case 'auth.permissions': case 'auth.accessibility': case 'auth.notifications':
        act(actName, {}); return;
      case 'open-a11y': act('auth.accessibility', {}); return;
      case 'setting-button': settingButton(id); return;
      case 'snip-clear':
        confirmBox('清空摘要集', '所有片段将被删除，不可撤销。', function () { actResult('snippet.clear', {}, '摘要集已清空'); }, '清空'); return;
    }
  }

  /* --------------------------------------------------------- event wiring */
  function bind() {
    /* 主点击委托：data-act 统一交给 handleAct；记录 / 通知本体直接打开对应详情。 */
    document.addEventListener('click', function (e) {
      var tgt = e.target;
      /* 搜索激活时，点击面板/搜索框之外一律先关闭面板，且不再触发下层记录 */
      if (ui.searchOpen && tgt && tgt.closest &&
          !tgt.closest('#search-panel') && !tgt.closest('#search-wrap')) {
        closeSearch(); renderTopbar(); return;
      }
      /* 设置下拉打开时，点其它地方先收起 */
      if (ui.setPopFor && tgt && tgt.closest &&
          !tgt.closest('.set-pop') && !tgt.closest('.set-select-btn')) {
        ui.setPopFor = null;
        /* 点左侧导航栏 / 打开抽屉时不能吞掉这次点击，否则「点导航只是把下拉收起」。 */
        var keepClick = !!(tgt.closest('#nav') || tgt.closest('#drawer') || tgt.closest('#scrim'));
        render();
        if (!keepClick) return;
      }
      var t = tgt && tgt.closest ? tgt.closest('[data-act]') : null;
      /* 刚把边栏拖走时，别再顺手点中手指抬起处那个按钮。 */
      if (t && e.isTrusted && Date.now() - (ui.swipeClosedAt || 0) < 300) { ui.swipeClosedAt = 0; return; }
      if (t) {
        var a = t.getAttribute('data-act');
        if (a !== 'setting-toggle' && a !== 'setting-seg' &&
            a !== 'setting-range' && a !== 'setting-text' && a !== 'setting-color' &&
            a !== 'tl-app' && a !== 'tl-range') {
          handleAct(a, t, t.getAttribute('data-id'));
          /* 触屏设备点击后主动移除焦点，避免图标残留按压态 */
          if (t.classList && t.classList.contains('icon-btn')) { try { t.blur(); } catch (err) {} }
          return;
        }
      }
      if (ui.multi) {
        var rec = tgt && tgt.closest ? tgt.closest('.record') : null;
        var cl = tgt && tgt.closest ? tgt.closest('[data-clip]') : null;
        var sn = tgt && tgt.closest ? tgt.closest('[data-snip]') : null;
        var nt = tgt && tgt.closest ? tgt.closest('[data-notify]') : null;
        var pickEl = rec || cl || sn || nt;
        var pickAttr = rec ? 'data-rec' : cl ? 'data-clip' : sn ? 'data-snip' : 'data-notify';
        if (pickEl) {
          var pid = pickEl.getAttribute(pickAttr);
          if (ui.selected[pid]) delete ui.selected[pid]; else ui.selected[pid] = 1;
          render(); return;
        }
      } else {
        var card = tgt && tgt.closest ? tgt.closest('.record') : null;
        if (card) { ui.detail = card.getAttribute('data-rec'); renderDetail(); return; }
        var ncard = tgt && tgt.closest ? tgt.closest('[data-notify]') : null;
        if (ncard) { notifyDetail(ncard.getAttribute('data-notify')); return; }
      }
      if (tgt.id === 'scrim') { closeDrawers(); return; }
      /* 抽屉/详情打开时，点击其外的任何空白（包括主内容区）都收起对应层，
         不再把落点误判成下层记录或导航项。 */
      if (ui.drawer || ui.detail) {
        var inLayer = tgt && tgt.closest && (tgt.closest('#drawer') || tgt.closest('#detail'));
        if (!inLayer && tgt.id !== 'menu-btn') { closeDrawers(); return; }
      }
      if (tgt.id === 'search-scrim') { closeSearch(); renderTopbar(); return; }
      if (tgt.id === 'q') { ui.searchOpen = true; return; }
    });

    /* 操作栏展开后，点卡片外任意位置自动收回；摘要集分组内联菜单同样处理。 */
    document.addEventListener('click', function (e) {
      var openMore = Object.keys(ui.cardMore || {}).filter(function (k) { return ui.cardMore[k]; });
      var hasGroup = !!ui.groupMenu;
      if (!openMore.length && !hasGroup) return;
      var tg = e.target;
      if (tg && tg.closest && (tg.closest('.card-more') || tg.closest('.snip-group-pop') ||
          tg.closest('[data-act^="snip-group-"]'))) return;
      ui.cardMore = {};
      ui.groupMenu = null;
      render();
    });

    /* 输入：设置文本 / 滑块、逐帧回放定位 */
    document.addEventListener('input', function (e) {
      var a = e.target.getAttribute && e.target.getAttribute('data-act');
      if (a === 'setting-text') {
        state.settings[e.target.getAttribute('data-key')] = e.target.value; save();
      } else if (a === 'setting-range') {
        var k = e.target.getAttribute('data-key');
        state.settings[k] = parseInt(e.target.value, 10);
        var b = e.target.parentNode.querySelector('b');
        var uattr = e.target.getAttribute('data-unit');
        var unit = uattr ? uattr : (k === 'minLength' ? '字' : 'px');
        if (b) b.textContent = e.target.value + unit;
        applyAppearance(); save();
      } else if (a === 'replay-seek') {
        ui.replay.idx = parseInt(e.target.value, 10); updateReplayDOM();
      }
    });

    document.addEventListener('change', function (e) {
      var a = e.target.getAttribute && e.target.getAttribute('data-act');
      if (a === 'tl-app') { ui.tlApp = e.target.value; pruneSelection(); render(); }
      else if (a === 'tl-range') { ui.tlRange = e.target.value; pruneSelection(); render(); }
      else if (e.target.id === 'import-file' && e.target.files && e.target.files[0]) {
        var fr = new FileReader();
        fr.onload = function () {
          var r = act('import.text', { text: String(fr.result || '') });
          toast((r && r.msg) || (r && r.ok ? '导入完成' : '导入失败'));
          reload(); render();
        };
        fr.readAsText(e.target.files[0]); e.target.value = '';
      }
    });

    /* 开关 / 分段 / 颜色：设置页即时落盘 */
    document.addEventListener('click', function (e) {
      var a = e.target.getAttribute && e.target.getAttribute('data-act');
      if (!a) return;
      if (a === 'setting-toggle') {
        var k = e.target.getAttribute('data-key');
        /* 没设 PIN 时生物识别没有可校验的凭据，直接拒绝开启。 */
        if (k === 'biometric' && !state.settings.biometric && !(db.status && db.status.pin)) {
          toast('请先在「应用锁 PIN」中设置 6–8 位 PIN，再开启生物识别', 'warn');
          render(); return;
        }
        state.settings[k] = !state.settings[k];
        if (k === 'biometric' && state.settings[k]) toast('已开启：解锁时可使用手机屏幕解锁方式');
        if (k === 'paletteIcon') {
          toast(state.settings[k]
            ? '已开启：换配色时同步替换桌面图标'
            : '已关闭：换配色不再动桌面图标，当前图标保持不变');
        }
        save(); render(); return;
      }
      if (a === 'setting-seg') {
        var sk = e.target.getAttribute('data-key');
        state.settings[sk] = e.target.getAttribute('data-id');
        save(); render(); return;
      }
      if (a === 'setting-color') { state.settings[e.target.getAttribute('data-key')] = e.target.getAttribute('data-id'); save(); render(); return; }
    }, true);

    var q = $('#q');
    q.addEventListener('input', function () { ui.q = q.value.trim(); ui.searchOpen = true; renderTopbar(); renderSearchPanel(); });
    document.addEventListener('keydown', function (e) {
      if (!e.target) return;
      if (e.target.id === 'f-snip-group-new' && e.key === 'Enter') {
        e.preventDefault(); handleAct('snip-sheet-group-save', e.target, null);
      } else if (e.target.className && String(e.target.className).indexOf('snip-group-new') >= 0 && e.key === 'Enter') {
        e.preventDefault(); handleAct('snip-group-inline-add', e.target, e.target.getAttribute('data-new'));
      }
    });
    q.addEventListener('keydown', function (e) {
      if (e.key === 'Enter') {
        var first = $('#search-panel .sr-item');
        if (first) { e.preventDefault(); runSearch(first.getAttribute('data-run')); }
      } else if (e.key === 'Escape') { closeSearch(); ui.q = ''; q.value = ''; renderTopbar(); }
    });
    $('#q-clear').addEventListener('click', function () {
      ui.q = ''; q.value = ''; closeSearch(); renderTopbar(); q.focus();
    });
    $('#menu-btn').addEventListener('click', function (e) {
      if (e) { e.preventDefault(); e.stopPropagation(); }
      if (ui.setPopFor) { ui.setPopFor = null; try { render(); } catch (err1) { } }
      if (ui.searchOpen) { closeSearch(); renderTopbar(); }
      /* 打开左侧栏前先收起记录详情，避免两层抽屉互相遮挡 */
      if (!ui.drawer && ui.detail) { ui.detail = null; renderDetail(); }
      ui.drawer = !ui.drawer;
      $('#drawer').classList.toggle('open', ui.drawer);
      $('#scrim').classList.toggle('on', ui.drawer || !!ui.detail);
      var nav = $('#nav');
      if (ui.drawer) {
        /* 抽屉滑入动画期间 nav 不可点，且滚回顶部：
           否则上次滚动位置会让菜单按钮的落点命中「应用管理」等条目。 */
        ui.drawerOpenedAt = Date.now();
        nav.classList.add('opening');
        try { nav.scrollTop = 0; } catch (err) {}
        setTimeout(function () { nav.classList.remove('opening'); }, 340);
      } else {
        ui.drawerOpenedAt = 0;
      }
    });

    /* 长按：记录 / 剪切板 / 通知 -> 多选，片段 -> 拖动排序或多选 */
    var press = null;
    function startPress(e) {
      if (ui.searchOpen) return;
      var rec = e.target.closest && e.target.closest('.record');
      var snip = e.target.closest && e.target.closest('.snip');
      var note = e.target.closest && e.target.closest('[data-notify]');
      var clip = e.target.closest && e.target.closest('[data-clip]');
      if (!rec && !snip && !note && !clip) return;
      var pt = e.touches ? e.touches[0] : e;
      press = { x: pt.clientX, y: pt.clientY, rec: rec, snip: snip, note: note, clip: clip, moved: false };
      press.timer = setTimeout(function () {
        if (!press || press.moved) return;
        if (press.rec && !ui.multi) {
          ui.multi = true; ui.multiKind = 'records'; ui.selected = {};
          ui.selected[press.rec.getAttribute('data-rec')] = 1;
          render(); toast('已进入多选模式');
        } else if (press.clip) {
          ui.multi = true; ui.multiKind = 'clips'; ui.selected = {};
          ui.selected[press.clip.getAttribute('data-clip')] = 1;
          render(); toast('已进入多选模式');
        } else if (press.snip) {
          if (ui.snipSort) startDragSort(press.snip);
          else {
            ui.multi = true; ui.multiKind = 'snippets'; ui.selected = {};
            ui.selected[press.snip.getAttribute('data-snip')] = 1;
            render(); toast('已进入多选模式');
          }
        } else if (press.note) {
          ui.multi = true; ui.multiKind = 'notifications'; ui.selected = {};
          ui.selected[press.note.getAttribute('data-notify')] = 1;
          render(); toast('已进入多选模式');
        }
        press = null;
      }, 420);
    }
    function movePress(e) {
      if (!press) return;
      var pt = e.touches ? e.touches[0] : e;
      if (Math.abs(pt.clientX - press.x) > 9 || Math.abs(pt.clientY - press.y) > 9) {
        press.moved = true; clearTimeout(press.timer); press = null;
      }
    }
    function endPress() { if (press) { clearTimeout(press.timer); press = null; } }
    var viewEl = $('#view');
    viewEl.addEventListener('touchstart', startPress, { passive: true });
    viewEl.addEventListener('touchmove', movePress, { passive: true });
    viewEl.addEventListener('touchend', endPress);
    viewEl.addEventListener('mousedown', startPress);
    viewEl.addEventListener('mousemove', movePress);
    viewEl.addEventListener('mouseup', endPress);
    viewEl.addEventListener('contextmenu', function (e) {
      if (e.target.closest('.record') || e.target.closest('.snip') || e.target.closest('[data-notify]') ||
          e.target.closest('[data-clip]') || e.target.closest('.reward-qr')) e.preventDefault();
    });

    /* 长按应用卡片 → 管理菜单。按钮区域不算，否则点圈圈也会被长按吃掉。 */
    var appPress = null;
    function appStart(e) {
      if (!e.target || !e.target.closest) return;
      var tile = e.target.closest('.app-tile');
      if (!tile || e.target.closest('.icon-btn')) return;
      var pt = e.touches ? e.touches[0] : e;
      var p = { x: pt.clientX, y: pt.clientY, id: tile.getAttribute('data-app'), moved: false, timer: null };
      appPress = p;
      p.timer = setTimeout(function () {
        if (appPress !== p || p.moved) return;
        appPress = null;
        if (p.id) appTileMenu(p.id);
      }, 420);
    }
    function appMove(e) {
      if (!appPress) return;
      var pt = e.touches ? e.touches[0] : e;
      if (Math.abs(pt.clientX - appPress.x) > 9 || Math.abs(pt.clientY - appPress.y) > 9) {
        appPress.moved = true; clearTimeout(appPress.timer); appPress = null;
      }
    }
    function appEnd() { if (appPress) { clearTimeout(appPress.timer); appPress = null; } }
    document.addEventListener('touchstart', appStart, { passive: true });
    document.addEventListener('touchmove', appMove, { passive: true });
    document.addEventListener('touchend', appEnd);
    document.addEventListener('mousedown', appStart);
    document.addEventListener('mousemove', appMove);
    document.addEventListener('mouseup', appEnd);

    /* 长按标签 chip → 出现删除图标；长按赞赏码 → 保存到相册。 */
    var delPress = null;
    function delStart(e) {
      if (ui.searchOpen || !e.target || !e.target.closest) return;
      var chip = e.target.closest('[data-del]');
      var qr = e.target.closest('.reward-qr');
      if (!chip && !qr) return;
      var pt = e.touches ? e.touches[0] : e;
      var p = { x: pt.clientX, y: pt.clientY, id: chip ? chip.getAttribute('data-del') : null,
                qr: !!qr, moved: false, timer: null };
      delPress = p;
      p.timer = setTimeout(function () {
        if (delPress !== p || p.moved) return;
        if (p.qr) handleAct('donate-save', null, null);
        else {
          ui.tagDel = p.id;
          $$('.chip-del').forEach(function (b) {
            b.style.display = b.getAttribute('data-id') === p.id ? 'inline-flex' : 'none';
          });
          toast('点 × 删除该标签，标签下的内容会保留');
        }
        delPress = null;
      }, 420);
    }
    function delMove(e) {
      if (!delPress) return;
      var pt = e.touches ? e.touches[0] : e;
      if (Math.abs(pt.clientX - delPress.x) > 9 || Math.abs(pt.clientY - delPress.y) > 9) {
        delPress.moved = true; clearTimeout(delPress.timer); delPress = null;
      }
    }
    function delEnd() { if (delPress) { clearTimeout(delPress.timer); delPress = null; } }
    document.addEventListener('touchstart', delStart, { passive: true });
    document.addEventListener('touchmove', delMove, { passive: true });
    document.addEventListener('touchend', delEnd);
    document.addEventListener('mousedown', delStart);
    document.addEventListener('mousemove', delMove);
    document.addEventListener('mouseup', delEnd);
    document.addEventListener('contextmenu', function (e) {
      if (e.target && e.target.closest && (e.target.closest('.reward-qr') || e.target.closest('[data-del]'))) e.preventDefault();
    });

    /* 下拉刷新：时光轴与通知笺、摘要集 */
    var ptr = { active: false, y0: 0, dy: 0 };
    function ptrStart(e) {
      if ((ui.view !== 'timeline' && ui.view !== 'notifications' && ui.view !== 'snippets') ||
          ui.searchOpen || ui.multi || ui.detail || viewEl.scrollTop > 2) return;
      if (!e.touches || e.touches.length !== 1) return;
      ptr.active = true; ptr.y0 = e.touches[0].clientY; ptr.dy = 0;
    }
    function ptrMove(e) {
      if (!ptr.active || !e.touches) return;
      var dy = e.touches[0].clientY - ptr.y0;
      var box = $('#ptr');
      if (dy <= 0) { ptr.dy = 0; box.classList.remove('on', 'ready'); box.style.transform = ''; return; }
      ptr.dy = dy;
      box.classList.add('on'); box.classList.toggle('ready', dy > 72);
      box.style.transform = 'translateY(' + Math.min(64, dy * 0.45) + 'px)';
      box.textContent = dy > 72 ? '松开刷新' : '下拉刷新';
    }
    function ptrEnd() {
      if (!ptr.active) return;
      var should = ptr.dy > 72, box = $('#ptr');
      ptr.active = false; ptr.dy = 0;
      box.classList.remove('on', 'ready'); box.style.transform = '';
      if (should) {
        box.classList.add('on', 'loading'); box.textContent = '正在刷新…';
        setTimeout(function () {
          pullRefresh();
          box.classList.remove('loading'); box.textContent = '已刷新';
          setTimeout(function () { box.classList.remove('on'); box.textContent = '下拉刷新'; }, 800);
        }, 360);
      }
    }
    viewEl.addEventListener('touchstart', ptrStart, { passive: true });
    viewEl.addEventListener('touchmove', ptrMove, { passive: true });
    viewEl.addEventListener('touchend', ptrEnd);

    /* 抽屉滑动收回 —— 左右两侧边栏都能推走 */
    var swipe = null;
    function swReset() {
      if (!swipe) return;
      swipe.el.style.transition = '';
      swipe.el.style.transform = '';
      swipe.el.style.opacity = '';
      swipe = null;
    }
    function swipeStart(e) {
      if (!e.target || !e.target.closest) return;
      if (e.touches && e.touches.length > 1) return;
      if (!e.touches && e.button !== 0) return;
      var d = e.target.closest('.drawer');
      if (!d) return;
      /* 逐帧回放滑块、设置滑块与横向滚动区域自己消费横向手势 */
      if (e.target.closest('input[type="range"],.replay,.replay-controls,.range-wrap,.seg,.group-scroll,[data-no-swipe]')) return;
      var pt = e.touches ? e.touches[0] : e;
      if (!pt) return;
      swipe = { el: d, left: d.classList.contains('drawer-left'),
        x: pt.clientX, y: pt.clientY, dx: 0, dy: 0, active: false, t: Date.now() };
    }
    function swipeMove(e) {
      if (!swipe) return;
      /* 导航拖动排序时，抽屉横向收回手势必须让位，否则整栏会被推走。 */
      var navNow = document.getElementById('nav');
      if (navNow && navNow._dragActive) {
        if (e.cancelable) e.preventDefault();
        swipe = null; return;
      }
      var pt = e.touches ? e.touches[0] : e;
      if (!pt) return;
      var dx = pt.clientX - swipe.x, dy = pt.clientY - swipe.y;
      if (!swipe.active) {
        /* 竖向为主就交还给列表滚动，别把抽屉拖走 */
        if (Math.abs(dy) > Math.abs(dx) * 1.2) { swipe = null; return; }
        var closing = swipe.left ? dx < -8 : dx > 8;
        if (!closing) return;
        swipe.active = true;
        swipe.el.style.transition = 'none';
      }
      swipe.dx = dx; swipe.dy = dy;
      var off = swipe.left ? Math.min(0, dx) : Math.max(0, dx);
      swipe.el.style.transform = 'translateX(' + off + 'px)';
      swipe.el.style.opacity = String(Math.max(0.55, 1 - Math.abs(off) / (swipe.el.offsetWidth || 280) * 0.45));
      if (e.cancelable) e.preventDefault();
    }
    function swipeEnd() {
      if (!swipe) return;
      var el = swipe.el, dx = swipe.dx || 0;
      var dt = Math.max(1, Date.now() - swipe.t), vel = Math.abs(dx) / dt;
      var need = Math.min(88, (el.offsetWidth || 280) * 0.3);
      var hit = swipe.active && (Math.abs(dx) > need || vel > 0.5);
      swReset();
      /* 只关闭被滑动的那一层：右滑移除记录详情不应同时移出左侧栏 */
      if (hit) {
        ui.swipeClosedAt = Date.now();
        if (el.classList.contains('drawer-left')) closeDrawerOnly(); else closeDetailOnly();
      }
    }
    document.addEventListener('touchstart', swipeStart, { passive: true });
    document.addEventListener('touchmove', swipeMove, { passive: false });
    document.addEventListener('touchend', swipeEnd);
    document.addEventListener('touchcancel', function () { swReset(); });
    document.addEventListener('mousedown', swipeStart);
    document.addEventListener('mousemove', swipeMove);
    document.addEventListener('mouseup', swipeEnd);

    /* 抽屉里的第一次点击老是被吞 —— 开栏那一下浏览器会把 click 落到刚滑进来的
       导航项上（幽灵点击）。这里只要看到「真的按下了手指」，就认定后续 click 是
       用户主动点的，把已打开的闸门放行。 */
    function releaseDrawerGhost(e) {
      if (!ui.drawerOpenedAt) return;
      if (e.target && e.target.closest && e.target.closest('#drawer')) ui.drawerOpenedAt = 0;
    }
    document.addEventListener('pointerdown', releaseDrawerGhost, true);
    document.addEventListener('touchstart', releaseDrawerGhost, { capture: true, passive: true });

    /* 从右往左滑记录卡片，菜单跟着手指实时把整条记录顶出去，
       松手后按位移决定吸附展开还是收回。与点「更多」等价，展开状态记在 ui.cardMore 里。 */
    (function () {
      var card = null, sx = 0, sy = 0, menuW = 190, base = 0, active = false, horiz = false;
      function pinMenuWidth(el) {
        var a = el.querySelector('.card-actions');
        if (!a) return menuWidthFallback(el);
        el.style.removeProperty('--menu-w');
        var w = a.offsetWidth;
        if (!w || w <= 0) return menuWidthFallback(el);
        el.style.setProperty('--menu-w', w + 'px');
        return w;
      }
      function menuWidthFallback(el) {
        var raw = (getComputedStyle(el).getPropertyValue('--menu-w') || '').trim();
        var n = parseFloat(raw);
        if (isNaN(n) || n <= 0) return 190;
        if (raw.indexOf('%') > 0) return Math.round(el.clientWidth * n / 100);
        return n;
      }
      function applySlide(px) {
        if (!card) return;
        card.style.setProperty('--slide', px + 'px');
        card.style.setProperty('--x-menu', px + 'px');
      }
      document.addEventListener('touchstart', function (e) {
        if (!e.touches) return;
        var c = e.target.closest && e.target.closest('.data-card, .snip');
        if (!c || (e.target.closest && e.target.closest(
            'input, textarea, .snip-group-pop, [data-no-swipe]'))) {
          card = null; return;
        }
        card = c; sx = e.touches[0].clientX; sy = e.touches[0].clientY;
        active = false; horiz = false;
        menuW = pinMenuWidth(c);
        base = c.classList.contains('open-actions') ? -menuW : 0;
      }, { passive: true });
      document.addEventListener('touchmove', function (e) {
        if (!card || !e.touches) return;
        var mx = e.touches[0].clientX - sx, my = e.touches[0].clientY - sy;
        if (!horiz) {
          if (Math.abs(my) > Math.abs(mx) * 1.2 && Math.abs(my) > 10) { card = null; return; }
          if (Math.abs(mx) < 10) return;
          horiz = true;
          active = true;
          card.classList.add('swiping');
        }
        applySlide(Math.max(-menuW, Math.min(0, base + mx)));
      }, { passive: true });
      document.addEventListener('touchend', function (e) {
        if (!card) return;
        var el = card, wasActive = active;
        var cur = parseFloat(el.style.getPropertyValue('--slide')) || 0;
        card = null;
        if (!wasActive) {
          el.style.removeProperty('--slide');
          el.style.removeProperty('--x-menu');
          return;
        }
        el.classList.remove('swiping');
        el.style.removeProperty('--slide');
        el.style.removeProperty('--x-menu');
        var btn = el.querySelector('.card-more');
        var id = btn && btn.getAttribute('data-id');
        var open = el.classList.contains('open-actions')
          ? cur < -menuW * 0.6 : cur < -menuW * 0.4;
        if (id) ui.cardMore[id] = open;
        el.classList.toggle('open-actions', open);
      });
      /* 点空白 / 点别的记录时关掉已展开的菜单 */
      document.addEventListener('touchstart', function (e) {
        if (e.target.closest && e.target.closest('.data-card.open-actions, .snip.open-actions')) return;
        var opened = document.querySelectorAll('.open-actions');
        if (!opened.length) return;
        for (var i = 0; i < opened.length; i++) {
          opened[i].classList.remove('open-actions');
          opened[i].style.removeProperty('--slide');
          opened[i].style.removeProperty('--x-menu');
          var b = opened[i].querySelector('.card-more');
          var bid = b && b.getAttribute('data-id');
          if (bid) ui.cardMore[bid] = false;
        }
      }, { passive: true });
    })();
  }
  function syncScrim() {
    $('#scrim').classList.toggle('on', !!(ui.drawer || ui.detail));
  }
  function closeDetailOnly() {
    ui.detail = null; stopReplay();
    var box = $('#detail');
    box.classList.remove('open'); box.innerHTML = '';
    syncScrim();
  }
  function closeDrawerOnly() {
    ui.drawer = false; ui.drawerOpenedAt = 0;
    $('#drawer').classList.remove('open');
    syncScrim();
  }
  function closeDrawers() {
    ui.drawer = false; ui.detail = null; ui.drawerOpenedAt = 0;
    $('#drawer').classList.remove('open');
    $('#detail').classList.remove('open');
    $('#scrim').classList.remove('on');
    stopReplay(); render();
  }
  function startDragSort(el) {
    if (ui.view !== 'snippets') return;
    var container = $('#snip-container'); if (!container) return;
    el.classList.add('dragging');
    var startY = 0;
    function move(ev) {
      var y = ev.clientY; if (y === undefined && ev.touches) y = ev.touches[0].clientY;
      if (!startY) startY = y;
      /* 拖动元素跟随手指浮起，其他卡片自然让位（挤压效果） */
      el.style.transform = 'translateY(' + (y - startY) + 'px) scale(1.02)';
      var target = null, best = 1e9;
      $$('.snip', container).forEach(function (n) {
        if (n === el) return;
        var rect = n.getBoundingClientRect(), c = rect.top + rect.height / 2;
        var d = Math.abs(c - y);
        if (d < best) { best = d; target = n; }
      });
      if (!target) return;
      $$('.snip', container).forEach(function (n) { n.classList.remove('drop-target'); });
      target.classList.add('drop-target');
      var r = target.getBoundingClientRect();
      if (y < r.top + r.height / 2) container.insertBefore(el, target);
      else container.insertBefore(el, target.nextSibling);
    }
    function up() {
      el.classList.remove('dragging');
      el.style.transform = '';
      $$('.snip', container).forEach(function (n) { n.classList.remove('drop-target'); });
      document.removeEventListener('pointermove', move);
      document.removeEventListener('pointerup', up);
      document.removeEventListener('touchmove', move);
      document.removeEventListener('touchend', up);
      var ids = $$('.snip', container).map(function (n) { return n.getAttribute('data-snip'); });
      act('snippet.reorder', { ids: ids });
      reload(); render();
    }
    document.addEventListener('pointermove', move);
    document.addEventListener('pointerup', up);
    document.addEventListener('touchmove', move, { passive: true });
    document.addEventListener('touchend', up);
  }

  /* 前台静默刷新：原生采集服务在后台直接写库，这里每 3 秒重读一次，
     数据签名变化才重绘并保留滚动位置；不再需要下拉刷新或打开侧栏才出现。 */
  function currentMultiIds() {
    if (ui.multiKind === 'clips') return visibleClips().map(function (c) { return c.id; });
    if (ui.multiKind === 'snippets') return srcFiltered(db.snippets)
      .filter(function (s) { return ui.snipGroup === 'all' || s.group === ui.snipGroup; })
      .map(function (s) { return s.id; });
    if (ui.multiKind === 'notifications') {
      /* 全选后的集合必须和屏幕上看到的完全一致 —— 应用、时间两栏筛选
         以前没算进来，全选后切应用再删除会连带删掉看不见的条目。 */
      var nowN = Date.now();
      return srcFiltered(db.notifications).filter(function (n) {
        if (ui.notifyCat !== 'all' && n.category !== ui.notifyCat) return false;
        if (ui.notifyApp !== 'all' && (n.app || n.pkg || 'other') !== ui.notifyApp) return false;
        if (ui.notifyRange === 'today') return dayKey(n.ts) === dayKey(nowN);
        if (ui.notifyRange === '7d') return nowN - safeTs(n.ts) <= 7 * 86400000;
        if (ui.notifyRange === '30d') return nowN - safeTs(n.ts) <= 30 * 86400000;
        return true;
      }).map(function (n) { return n.id; });
    }
    return srcFiltered(timelineList()).map(function (r) { return r.id; });
  }
  /** 多选态下切换筛选，把不在新筛选里的勾选丢掉 —— 否则「已选 N 项」
   *  里会混进屏幕上看不见的条目，批量删除 / 分享出来的范围与肉眼所见不一致。 */
  function pruneSelection() {
    if (!ui.multi) return;
    var keep = {};
    currentMultiIds().forEach(function (id) { if (ui.selected[id]) keep[id] = 1; });
    ui.selected = keep;
  }
  /* ------------------------------------------------------------- boot */
  /* 页面状态恢复 —— 只允许恢复受支持的主视图。 */
  try {
    var _lv = localStorage.getItem(ui.lastViewKey);
    var _safeViews = ['timeline', 'notifications', 'snippets', 'apps', 'settings', 'insights', 'about'];
    if (_lv === 'starred') _lv = 'timeline';
    if (_lv && _safeViews.indexOf(_lv) >= 0) ui.view = _lv;
  } catch (e) {}
  loadDemo();
  reload();
  bind();
  render();

  /* Public surface for the native bridge / smoke tests */
  window.TM_APP = {
    render: render, go: go, state: state, ui: ui, db: db, act: act, reload: reload, toast: toast,
    /* 原生层在 onPageFinished 调用，作为 localStorage 视图恢复的兜底。 */
    restoreView: function (v) {
      var allow = ['timeline', 'notifications', 'clipboard', 'snippets', 'apps', 'settings', 'insights', 'about'];
      if (v === 'starred') v = 'timeline';
      if (allow.indexOf(v) >= 0 && v !== ui.view) go(v);
    },
    focusSetting: function (key) {
      go('settings');
      setTimeout(function () {
        var row = document.querySelector('[data-setting="' + key + '"]');
        if (!row) return;
        if (row.scrollIntoView) try { row.scrollIntoView({ block: 'center' }); } catch (e) {}
        row.classList.add('focus-flash');
        setTimeout(function () { row.classList.remove('focus-flash'); }, 1600);
      }, 280);
    },
    refresh: function () { reload(); render(); },
    lock: function (mode) { ui.lock = { mode: mode || 'unlock', step: 1, pin: '', first: '', hint: '' }; renderLock(); },
    unlocked: function () {
      ui.lock = null; renderLock(); reload(); render();
      try {
        var lv = localStorage.getItem(ui.lastViewKey);
        if (lv && lv !== ui.view && window.TM_APP) window.TM_APP.restoreView(lv);
      } catch (e) {}
    },
    settingButton: settingButton, handleAct: handleAct, applyAppearance: applyAppearance,
    timelineList: timelineList, pullRefresh: pullRefresh, closeSearch: closeSearch,
    lockSubmit: lockSubmit, notifyDetail: notifyDetail, notifyActions: notifyActions,
    currentMultiIds: currentMultiIds, snippetGroups: snippetGroups, renderTopbar: renderTopbar,
    snippetSheet: snippetSheet, snippetGroupChoices: snippetGroupChoices,
    closeDetailOnly: closeDetailOnly, closeDrawerOnly: closeDrawerOnly, closeDrawers: closeDrawers,
    openPrivacyPolicy: openPrivacyPolicy, privacyPolicyHTML: privacyPolicyHTML,
    srcBar: srcBar, srcDot: srcDot, srcFiltered: srcFiltered,
    cleanupSheet: cleanupSheet, techStackHTML: techStackHTML, save: save,
    thanksSheet: thanksSheet, openLicenseSheet: openLicenseSheet,
    /* 原生在 Shizuku 授权对话框点完后回投 */
    shizukuResult: function (granted, status) {
      toast(granted ? '已获得 Shizuku 授权，剪切板改为后台可读' : (status || '未获得 Shizuku 授权'),
        granted ? '' : 'warn');
      reload();
      if (ui.shizukuOpen) shizukuSheet();
    }
  };
  window.TM_ANDROID = window.TM_ANDROID || {};
  /* SyncClipboard 等后台动作的完成回调（原生线程跑完 HTTP 后回投到这里）。 */
  window.TM_ANDROID.onAsync = function (name, success, msg) {
    toast(msg || (success ? '操作完成' : '操作失败'), success ? '' : 'warn');
  };
  /* 返回键逐层回退并回报是否已处理；原生只在返回 false 时才真正退出。 */
  window.TM_ANDROID.back = function () {
    if (ui.lock) return false;
    if ($('#sheet-layer').classList.contains('on')) {
      if (sheetBack()) return true;
      closeSheet(); return true;
    }
    if ($('#dialog-layer').classList.contains('on')) { closeDialog(); return true; }
    if (ui.searchOpen) { closeSearch(); return true; }
    if (ui.setPopFor) { ui.setPopFor = null; render(); return true; }
    if (ui.multi) { ui.multi = false; ui.multiKind = null; ui.selected = {}; ui.toolMenu = null; render(); return true; }
    if (ui.replayFull) { ui.replayFull = false; renderDetail(); return true; }
    if (ui.detail || ui.drawer) { ui.replayFull = false; closeDrawers(); return true; }
    if (ui.view && ui.view !== 'timeline') { go('timeline'); return true; }
    return false;
  };
})();
