/* 拾光机 Rewind 1.1.0 — 配置与静态数据（时光轴、通知笺、剪切板、摘要集、
   应用管理、洞察、关于七个功能及其必要设置项） */
(function (g) {
  'use strict';

  var APPS = [
    { id: 'wechat', name: '微信', short: '微', c1: '#3dd07f', c2: '#16a75c' },
    { id: 'notes',  name: '备忘录', short: '备', c1: '#f6c453', c2: '#e89720' },
    { id: 'chrome', name: 'Chrome', short: 'C', c1: '#6aa9f8', c2: '#3b78dd' },
    { id: 'notion', name: 'Notion', short: 'N', c1: '#9aa0ad', c2: '#4c5260' },
    { id: 'mail',   name: '邮件', short: 'M', c1: '#7c8cff', c2: '#5363d8' },
    { id: 'feishu', name: '飞书', short: '飞', c1: '#5bc8f5', c2: '#2b91d8' },
    { id: 'vscode', name: 'VS Code', short: 'V', c1: '#4fb4e8', c2: '#1f7db5' },
    { id: 'sms',    name: '短信', short: '信', c1: '#8ed36b', c2: '#4ea33c' },
    { id: 'x',      name: 'X', short: 'X', c1: '#8d97a8', c2: '#2b303b' },
    { id: 'search', name: '搜索', short: '搜', c1: '#f19a7d', c2: '#d76a4f' },
    { id: 'clip',   name: '剪切板', short: '剪', c1: '#8f9bf5', c2: '#5b5bd6' },
    { id: 'notify', name: '通知', short: '通', c1: '#f3a75c', c2: '#dd7a2c' }
  ];

  /* 导航：功能区四项（时光轴 / 通知笺 / 剪切板 / 摘要集）+ 高级四项（应用管理、洞察、设置、关于）。 */
  var NAV = [
    { group: '功能区', id: 'func', items: [
      { id: 'timeline',      label: '时光轴',   icon: 'timeline' },
      { id: 'notifications', label: '通知笺',   icon: 'bell' },
      { id: 'clipboard',     label: '剪切板',   icon: 'clipboard' },
      { id: 'snippets',      label: '摘要集',   icon: 'layers' }
    ]},
    { group: '高级', id: 'advanced', items: [
      { id: 'apps',     label: '应用管理', icon: 'grid' },
      { id: 'insights', label: '洞察',     icon: 'chart' },
      { id: 'settings', label: '设置',     icon: 'settings' },
      { id: 'about',    label: '关于',     icon: 'info' }
    ]}
  ];

  var NOTIFY_RANGES = [
    { id: 'all',   label: '不限时间' },
    { id: 'today', label: '今天' },
    { id: '7d',    label: '近 7 天' },
    { id: '30d',   label: '近 30 天' }
  ];

  var NOTIFY_CATS = [
    { id: 'all',    label: '全部',   icon: 'layers' },
    { id: 'otp',    label: '验证码', icon: 'key' },
    { id: 'social', label: '社交通讯', icon: 'bell' },
    { id: 'work',   label: '工作',   icon: 'grid' },
    { id: 'finance',label: '金融',   icon: 'database' },
    { id: 'system', label: '系统',   icon: 'settings' },
    { id: 'other',  label: '其他',   icon: 'more' }
  ];

  /* 设置分组只保留与六个功能直接相关的项：采集、隐私、存储、外观、备份、权限。 */
  var SETTING_GROUPS = [
    { id: 'capture', icon: 'zap', title: '采集', desc: '决定什么被记录',
      items: [
        { key: 'enabled', type: 'toggle', label: '输入记录', desc: '通过无障碍服务在本机捕获文本框变化', def: true },
        { key: 'pause', type: 'select', label: '暂停采集', desc: '到期自动恢复', def: 'never', options: [['never','不暂停'],['15m','15 分钟'],['1h','1 小时'],['tomorrow','直到明天']] },
        { key: 'scope', type: 'segmented', label: '采集范围', desc: '全部应用或仅白名单', def: 'all', options: [['all','全部应用'],['whitelist','仅白名单']] },
        { key: 'mergeWindow', type: 'text', label: '连续编辑合并', desc: '同一应用未切换时连续输入始终归为一条记录；这里只影响切换应用后的重新计时', def: '10', placeholder: '秒数，如 10' },
        { key: 'minLength', type: 'range', label: '最短记录字数', desc: '过滤误触与单字符', def: 2, min: 1, max: 20, unit: '字' },
        { key: 'dedupe', type: 'toggle', label: '忽略重复内容', desc: '与上一次完全相同的文本不再入库', def: true },
        { key: 'ignorePassword', type: 'toggle', label: '跳过密码与验证码', desc: '识别密码框与一次性验证码', def: true },
        { key: 'sensitiveWords', type: 'text', label: '自定义敏感词', desc: '逗号分隔，命中即整条丢弃', def: '', placeholder: '例如：口令, 卡号, 身份证' },
        { key: 'notificationCapture', type: 'toggle', label: '记录通知', desc: '保存通知标题与正文到「通知笺」', def: true },
        { key: 'clipboardRecord', type: 'toggle', label: '记录剪切板', desc: '复制的文字自动保存到「剪切板」', def: true },
        { key: 'shizukuAuth', type: 'button', label: 'Shizuku 后台读取剪切板', desc: 'Android 10+ 限制后台读剪切板；授权后用 shell 身份读取，锁屏或切到其他应用时复制也能记录', button: '授权' },
        { key: 'persistentNotification', type: 'toggle', label: '常驻通知栏', desc: '通知栏常驻快捷入口：暂停 / 恢复采集（需授予通知显示权限）', def: false }
      ]},
    { id: 'syncclipboard', icon: 'sync', title: 'SyncClipboard 同步', desc: '只在你主动开启后连接自己填写的服务器',
      items: [
        { key: 'scUrl', type: 'text', label: '服务器地址', desc: '默认 http://主机:5033，也可填完整 JSON 地址', def: '', placeholder: 'http://192.168.1.5:5033' },
        { key: 'scUser', type: 'text', label: '账号', desc: '', def: '', placeholder: '用户名' },
        { key: 'scPass', type: 'password', label: '密码', desc: '与备份口令一样加密保存在本机，不写入明文设置', def: '', placeholder: '服务器密码' },
        { key: 'scEnable', type: 'toggle', label: '启用 SyncClipboard 同步', desc: '开启后按下方间隔轮询，文字、图片、文件与分组都能同步', def: false },
        { key: 'scFiles', type: 'toggle', label: '自动保存同步文件', desc: '收到文件与非图片附件时自动落盘；图片由「自动下载图片」单独控制', def: true },
        { key: 'scInterval', type: 'select', label: '轮询间隔', desc: '定时拉取间隔；不轮询时仍可手动同步', def: '15', options: [['0','不轮询'],['5','5 秒'],['10','10 秒'],['15','15 秒'],['30','30 秒'],['60','1 分钟']] },
        { key: 'clipHistorySync', type: 'toggle', label: '历史记录同步', desc: '每条复制实时上传；关闭后只在手动同步时推最新一条', def: true },
        { key: 'scAutoPush', type: 'toggle', label: '本机复制后自动上传', desc: '新采集到的文字立即推送到服务器', def: true },
        { key: 'scAutoPull', type: 'toggle', label: '自动下载到本机', desc: '服务器内容变化时写入本机系统剪切板，并存入「剪切板」记录', def: true },
        { key: 'scAutoImage', type: 'toggle', label: '自动下载图片', desc: '远端图片自动落盘并显示预览；关闭时只记文件名', def: true },
        { key: 'scTest', type: 'button', label: '测试连接', desc: '读取一次服务器的 /SyncClipboard.json', button: '测试' },
        { key: 'scSyncNow', type: 'button', label: '立即同步', desc: '不等轮询，立刻跑一轮上传 + 下载', button: '同步' },
        { key: 'scPullNow', type: 'button', label: '立即下载', desc: '把服务器上的文字剪切板取到本机', button: '下载' },
        { key: 'scPushNow', type: 'button', label: '立即上传', desc: '把本机当前剪切板推送到服务器', button: '上传' },
        { key: 'scPushFile', type: 'button', label: '上传图片 / 文件', desc: '选 1 个按原类型上传；选多个会打包成 zip 作为「分组」上传', button: '选择' }
      ]},
    { id: 'privacy', icon: 'shield', title: '隐私与安全', desc: '数据始终在你手上',
      items: [
        { key: 'appLock', type: 'button', label: '应用锁 PIN', desc: '6–8 位数字，同时作为加密备份的口令', button: '设置', iconBtn: 'lock', extraBtn: { act: 'pinClear', label: '清除', danger: true } },
        { key: 'biometric', type: 'toggle', label: '生物识别解锁', desc: '使用手机屏幕解锁方式验证', def: false },
        { key: 'autoLock', type: 'select', label: '自动锁定', desc: '离开应用后多久重新上锁', def: '5', options: [['0','立即'],['1','1 分钟'],['5','5 分钟'],['15','15 分钟']] },
        { key: 'secureScreen', type: 'toggle', label: '禁止截屏与录屏', desc: '启用系统 FLAG_SECURE', def: true },
        { key: 'hideFromRecents', type: 'toggle', label: '在最近任务中隐藏', desc: '从系统最近任务列表移除本应用卡片', def: false }
      ]},
    { id: 'storage', icon: 'database', title: '存储与清理', desc: '按保留天数自动判定',
      items: [
        { key: 'retention', type: 'select', label: '通知记录保留时长', desc: '超过时长自动清理通知笺归档记录', def: '7', options: [['3','3 天'],['7','7 天'],['15','15 天'],['30','30 天'],['0','永久保留']] },
        { key: 'maxRecords', type: 'select', label: '时光轴最大记录数', desc: '时光轴超出后从旧到新淘汰', def: '1000', options: [['500','500 条'],['1000','1,000 条'],['3000','3,000 条'],['0','不限制']] },
        { key: 'maxRecordsNotifs', type: 'select', label: '通知笺最大记录数', desc: '通知笺超出后从旧到新淘汰', def: '500', options: [['300','300 条'],['500','500 条'],['1000','1,000 条'],['0','不限制']] },
        { key: 'maxRecordsClips', type: 'select', label: '剪切板最大记录数', desc: '剪切板超出后从旧到新淘汰', def: '500', options: [['300','300 条'],['500','500 条'],['1000','1,000 条'],['0','不限制']] },
        { key: 'cacheClear', type: 'button', label: '清除缓存', desc: '临时文件、缩略图与解码缓存', button: '清理', iconBtn: 'trash' },
        { key: 'cleanupNow', type: 'button', label: '手动清理', desc: '按类别勾选要清理的内容', button: '选择' },
        { key: 'clearAll', type: 'button', label: '清除全部记录', desc: '删掉时光轴与通知记录，不可撤销', button: '清除', danger: true }
      ]},
    { id: 'appearance', icon: 'palette', title: '外观', desc: '长时间翻阅也舒服',
      items: [
        { key: 'theme', type: 'segmented', label: '主题', desc: '', def: 'light', options: [['light','浅色'],['dark','深色'],['system','跟随系统']] },
        { key: 'palette', type: 'select', label: '配色风格', desc: '每套风格各有浅色与深色适配', def: 'olive', options: [['olive','沙漏 · 金砂'],['sand','暖砂 · 琥珀'],['cocoa','可可 · 棕褐'],['sunset','落日 · 橙红'],['rose','蔷薇 · 绯红'],['plum','午夜 · 虹彩'],['mist','奶霜 · 琥珀'],['ink','墨色 · 石墨'],['slate','石板 · 深灰蓝'],['lavender','薰衣草 · 紫罗兰'],['lightspeed','光速 · 拖尾'],['aurora','极光 · 青紫'],['ocean','海盐 · 天蓝'],['sky','虫洞 · 靛青'],['forest','青玉 · 流光']] },
        { key: 'paletteIcon', type: 'toggle', label: '同步替换应用图标', desc: '开启后换配色会同步替换桌面图标；关闭则图标保持不动', def: false },
        { key: 'density', type: 'segmented', label: '界面密度', desc: '影响卡片留白、行距与字号', def: 'comfortable', options: [['comfortable','舒适'],['compact','紧凑']] },
        { key: 'fontSize', type: 'range', label: '正文字号', desc: '', def: 14, min: 12, max: 18, unit: 'px' },
        { key: 'reduceMotion', type: 'toggle', label: '减少动效', desc: '', def: false },
        { key: 'hideDesc', type: 'toggle', label: '去除功能说明文本', desc: '开启后隐藏各设置项与功能页里的说明文字，只保留标题、状态与标语', def: false }
      ]},
    { id: 'backup', icon: 'cloud', title: '导出与备份', desc: '可设 PIN 加密，也可不加密',
      items: [
        { key: 'pinBackupInfo', type: 'info', label: '加密口令', desc: '设置了应用锁 PIN 就用它加密；未设置则明文导出，不加密', badge: 'PIN 加密' },
        { key: 'autoBackup', type: 'toggle', label: '自动备份', desc: '每日生成一份快照；已设 PIN 时 AES-256-GCM 加密，否则明文', def: false },
        { key: 'exportNow', type: 'button', label: '立即导出', desc: '生成 .rewind 备份；已设 PIN 则加密，未设置则明文', button: '导出' },
        { key: 'importData', type: 'button', label: '从备份导入', desc: '加密备份需输入导出时使用的 PIN 码；明文备份可直接导入', button: '选择文件' }
      ]},
    { id: 'advanced', icon: 'settings', title: '权限与日志', desc: '权限状态可点击直达系统设置',
      items: [
        { key: 'permissionStatus', type: 'button', label: '权限与授权', desc: '查看并开启所需系统权限', button: '查看' },
        { key: 'serviceStatus', type: 'info', label: '无障碍服务', desc: '输入记录依赖 · 点状态直达开启页', badge: '未开启', link: 'accessibility' },
        { key: 'notifyStatus', type: 'info', label: '通知使用权', desc: '通知记录依赖 · 点状态直达开启页', badge: '未开启', link: 'notifications' },
        { key: 'postNotifStatus', type: 'info', label: '通知显示权限', desc: '把归档通知恢复到通知栏', badge: '未开启', link: 'postNotifications' },
        { key: 'batteryOptim', type: 'button', label: '电池优化白名单', desc: '避免系统冻结后台采集服务', button: '设置' },
        { key: 'autoStart', type: 'button', label: '自启动与后台锁定', desc: '防止清理软件误杀采集服务', button: '查看' },
        { key: 'dataMinimization', type: 'toggle', label: '数据最小化', desc: '不遍历窗口节点树、不采集非文本内容', def: true },
        { key: 'verboseLog', type: 'toggle', label: '详细日志', desc: '仅记录本机诊断事件，不含正文与密码', def: false },
        { key: 'exportLog', type: 'button', label: '导出详细日志', desc: '保存为文本文件，或直接分享给开发者', button: '导出', iconBtn: 'download' },
        { key: 'resetSettings', type: 'button', label: '恢复默认设置', desc: '仅重置设置，不删除记录', button: '重置', danger: true }
      ]}
  ];

  /* 设置分组顺序：外观 → 采集 → SyncClipboard 同步 → 导出与备份 → 隐私 → 存储 → 权限。 */
  (function () {
    var ORDER = ['appearance', 'capture', 'syncclipboard', 'backup', 'privacy', 'storage', 'advanced'];
    SETTING_GROUPS.sort(function (a, b) {
      var ia = ORDER.indexOf(a.id), ib = ORDER.indexOf(b.id);
      if (ia < 0) ia = 99;
      if (ib < 0) ib = 99;
      return ia - ib;
    });
  })();

  /* 关于页技术栈：只列真正在用的技术名词。 */
  var TECH_STACK = [
    'WebView + JS Bridge', 'SQLite', 'JNI · C++17', 'AES-256-GCM', 'PBKDF2'
  ];

  function versionsOf(text, steps) {
    var a = Array.from(text), n = a.length;
    var k = steps || Math.min(8, Math.max(3, Math.round(n / 10)));
    var out = [];
    for (var i = 1; i <= k; i++) out.push(a.slice(0, Math.max(1, Math.round(n * i / k))).join(''));
    out[out.length - 1] = text;
    return out;
  }

  /* 桌面设计稿预览数据；Android 版与默认访问均不加载 */
  function demoData() {
    var now = Date.now(), raw = [
      ['wechat','好的，我明天上午十点前把修改稿发你，麻烦帮忙看一下第三部分的措辞。',6,true],
      ['feishu','收到，接口文档已经同步到共享空间了，鉴权那块按新方案改完我再 @ 你。',21,false],
      ['notes','周末采购清单：咖啡豆、燕麦奶、猫粮、洗衣液，再给绿植换个大一点的花盆。',48,false],
      ['chrome','android accessibility service text changed event best practices',92,false],
      ['mail','Hi team, attaching the revised timeline. Please review before Friday.',1420,false]
    ];
    return {
      records: raw.map(function (r, i) {
        return { id: 'demo' + i, app: r[0], ts: now - r[2] * 60000, text: r[1],
          versions: versionsOf(r[1]), duration: 20 + i * 9, tags: i === 0 ? ['工作'] : [],
          starred: r[3], note: '', source: 0 };
      }),
      snippets: [
        { id: 'sd1', text: '收到，我看完后今天内给你反馈，如有问题随时联系我。', group: '常用', ts: now - 86400000, order: 0 },
        { id: 'sd2', text: '会议纪要模板：议题 / 结论 / 待办 / 责任人 / 截止时间。', group: '工作', ts: now - 172800000, order: 1 },
        { id: 'sd3', text: '常用地址：高新园区 A 座 12 层。', group: '常用', ts: now - 259200000, order: 2 }
      ],
      notifications: [
        { id: 'n1', app: 'wechat', title: '张三', text: '明天上午的评审会改到 10:30，会议室还是 3 楼那间。',
          cat: 'social', ts: now - 12 * 60000, read: false },
        { id: 'n2', app: 'mail', title: 'GitHub', text: '你的验证码是 482913，10 分钟内有效。',
          cat: 'otp', ts: now - 46 * 60000, read: false },
        { id: 'n3', app: 'feishu', title: '项目群', text: '林工：接口联调环境已恢复，可以重新验证了。',
          cat: 'work', ts: now - 95 * 60000, read: true },
        { id: 'n4', app: 'alipay', title: '支付宝', text: '你有一笔 128.00 元的支出，余额变动提醒。',
          cat: 'finance', ts: now - 260 * 60000, read: true },
        { id: 'n5', app: 'notes', title: '日程提醒', text: '今天 15:00 与设计组对齐首页改版方案。',
          cat: 'system', ts: now - 420 * 60000, read: true }
      ],
      /* 演示用应用清单：仅用于桌面预览，「应用管理」页需要它才有卡片 */
      apps: [{ id: 'wechat', name: '微信' }, { id: 'feishu', name: '飞书' },
             { id: 'notes', name: '备忘录' }, { id: 'chrome', name: 'Chrome' },
             { id: 'mail', name: '邮件' }],
      settings: {}, status: {}
    };
  }

  g.TM_DATA = {
    APPS: APPS, NAV: NAV, NOTIFY_CATS: NOTIFY_CATS, NOTIFY_RANGES: NOTIFY_RANGES,
    SETTING_GROUPS: SETTING_GROUPS,
    TECH_STACK: TECH_STACK,
    versionsOf: versionsOf, demoData: demoData
  };
})(window);
