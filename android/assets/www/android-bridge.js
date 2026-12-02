/* 拾光机 Rewind — thin Android adapter.
   Loaded between data.js and app.js; the desktop prototype never sees this file.
   app.js talks to TMBridge directly (payload / action / state / diff). */
(function () {
  'use strict';
  if (!window.TMBridge) return;

  var B = window.TMBridge;
  var A = function () { return window.TM_APP; };

  window.TM_ANDROID = {
    refresh: function () { if (A()) A().refresh(); },
    lock: function (mode) { if (A()) A().lock(mode || 'unlock'); },
    unlocked: function () { if (A()) A().unlocked(); },
    toast: function (m) { try { B.toast(m); } catch (e) { } },
    onAsync: function (name, ok, msg) {
      if (A() && A().toast) A().toast(msg, ok ? '' : 'warn');
      else if (window.TM_APP) try { B.toast(msg); } catch (e) { }
      if (A()) A().refresh();
    },
    pinCancelled: function () {
      if (!A()) return;
      A().state.settings.appLock = false;
      A().save(); A().render();
    }
  };
})();
