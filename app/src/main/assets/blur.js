// WaGo Pad — privacy blur injection for WhatsApp Web.
// Injected at page start (native overlay hides the page until blurReady ack)
// and re-injected on page finish. Idempotent.
// Settings JSON is substituted by the native side: __WAGO_SETTINGS__
(function () {
  'use strict';
  var SETTINGS = __WAGO_SETTINGS__;

  function applySettings(s) {
    var root = document.documentElement;
    if (!root) return;
    var map = {
      'wago-on': !!s.enabled,
      'wago-names': !!s.names,
      'wago-previews': !!s.previews,
      'wago-messages': !!s.messages,
      'wago-avatars': !!s.avatars,
      'wago-media': !!s.media,
      'wago-composer': !!s.composer,
      'wago-lite': !!s.lite
    };
    for (var k in map) root.classList.toggle(k, map[k]);
  }
  window.__wagoSet = function (s) {
    SETTINGS = s; applySettings(s);
    if (window.__wagoLiteTiming) window.__wagoLiteTiming();
  };

  // --- Notification shim (WebView has no Notification API) ---
  try {
    if (!window.Notification) {
      var Shim = function (title, opts) {
        try { WaGoBridge.notify(String(title || 'WhatsApp'), String((opts && opts.body) || '')); } catch (e) {}
        this.close = function () {};
      };
      Shim.permission = 'granted';
      Shim.requestPermission = function (cb) {
        if (cb) cb('granted');
        return Promise.resolve('granted');
      };
      window.Notification = Shim;
    }
  } catch (e) {}

  function install() {
    if (!document.documentElement || !document.head) return false;
    if (window.__wagoBlurInstalled) { applySettings(SETTINGS); return true; }
    window.__wagoBlurInstalled = true;

    var css = [
      ':root{--wago-blur:9px;--wago-blur-soft:6px}',
      // Names: chat list titles, conversation header title, info panel
      'html.wago-on.wago-names #pane-side [data-testid="cell-frame-title"],',
      'html.wago-on.wago-names #pane-side span[title],',
      'html.wago-on.wago-names #main header span[title],',
      'html.wago-on.wago-names [data-testid="conversation-info-header-chat-title"],',
      'html.wago-on.wago-names [data-testid="chatlist-header"] span[title]',
      '{filter:blur(var(--wago-blur-soft))!important}',
      // Previews: last message line in chat list
      'html.wago-on.wago-previews #pane-side [data-testid="cell-frame-secondary"],',
      'html.wago-on.wago-previews #pane-side [data-testid="last-msg-status"],',
      'html.wago-on.wago-previews #pane-side [data-testid="cell-frame-primary-detail"]',
      '{filter:blur(var(--wago-blur-soft))!important}',
      // Messages: bubble text, quoted text, captions, reactions row text
      'html.wago-on.wago-messages #main .copyable-text,',
      'html.wago-on.wago-messages #main [data-testid="quoted-message"],',
      'html.wago-on.wago-messages #main [data-testid="msg-meta"]',
      '{filter:blur(var(--wago-blur))!important}',
      // Avatars (tagged by observer) + default avatar glyphs
      'html.wago-on.wago-avatars img.wago-avatar,',
      'html.wago-on.wago-avatars [data-testid="default-user"],',
      'html.wago-on.wago-avatars [data-testid="default-group"]',
      '{filter:blur(var(--wago-blur))!important}',
      // Media / stickers / video thumbs (tagged + structural)
      'html.wago-on.wago-media img.wago-media,',
      'html.wago-on.wago-media #main video,',
      'html.wago-on.wago-media #main [data-testid="sticker"] img',
      '{filter:blur(14px)!important}',
      // Composer text (revealed on focus via .wago-reveal)
      'html.wago-on.wago-composer #main footer [contenteditable="true"],',
      'html.wago-on.wago-composer [data-testid="conversation-compose-box-input"]',
      '{filter:blur(var(--wago-blur))!important}',
      // Lite mode: kill page animation/transition/shadow/backdrop cost
      'html.wago-lite *,html.wago-lite *::before,html.wago-lite *::after',
      '{animation:none!important;transition:none!important;',
      'scroll-behavior:auto!important;box-shadow:none!important;',
      'text-shadow:none!important;backdrop-filter:none!important;',
      '-webkit-backdrop-filter:none!important}',
      // Reveal wins over everything
      '.wago-reveal,.wago-reveal *{filter:none!important}'
    ].join('\n');

    var style = document.createElement('style');
    style.id = 'wago-blur-style';
    style.textContent = css;
    document.head.appendChild(style);
    applySettings(SETTINGS);

    // --- Tag avatar / media images (structural, no obfuscated classes) ---
    function tagImages(root) {
      var imgs = (root && root.querySelectorAll) ? root.querySelectorAll('img') : [];
      for (var i = 0; i < imgs.length; i++) {
        var img = imgs[i];
        if (img.classList.contains('wago-avatar') || img.classList.contains('wago-media')) continue;
        var src = img.getAttribute('src') || '';
        var inMain = !!img.closest('#main');
        var inPane = !!img.closest('#pane-side');
        // No layout reads (img.width forces reflow): natural/attr size only.
        var w = img.naturalWidth || parseInt(img.getAttribute('width'), 10) || 0;
        var h = img.naturalHeight || parseInt(img.getAttribute('height'), 10) || 0;
        var small = w > 0 && w <= 64 && h <= 64;
        if (src.indexOf('pps.whatsapp') !== -1 || ((inPane || !inMain) && small && src.indexOf('blob:') !== 0)) {
          img.classList.add('wago-avatar');
        } else if (inMain && (src.indexOf('blob:') === 0 || w > 64)) {
          img.classList.add('wago-media');
        } else if (small) {
          img.classList.add('wago-avatar');
        }
      }
    }
    tagImages(document);
    var pendingRoots = [], tagTimer = null;
    function tagDelay() { return SETTINGS.lite ? 1000 : 400; }
    function flushTags() {
      tagTimer = null;
      if (document.hidden) { // paused while hidden; visibilitychange catches up
        if (pendingRoots.length) tagTimer = setTimeout(flushTags, 1000);
        return;
      }
      var roots = pendingRoots; pendingRoots = [];
      for (var i = 0; i < roots.length; i++) tagImages(roots[i]);
    }
    document.addEventListener('visibilitychange', function () {
      if (!document.hidden) { tagImages(document); flushTags(); }
    });
    var mo = new MutationObserver(function (muts) {
      for (var i = 0; i < muts.length; i++) {
        var added = muts[i].addedNodes;
        for (var j = 0; j < added.length; j++) {
          var n = added[j];
          if (n.nodeType === 1 && (n.tagName === 'IMG' ||
              (n.querySelector && n.querySelector('img')))) {
            pendingRoots.push(n);
          }
        }
      }
      if (pendingRoots.length && !tagTimer) {
        tagTimer = setTimeout(flushTags, tagDelay());
      }
    });
    if (document.body) mo.observe(document.body, { childList: true, subtree: true });

    // --- Press-and-hold to reveal (release re-blurs) ---
    var holdTimer = null, revealed = null, holdStart = 0, suppressClick = false;
    function blurredAncestor(el) {
      var n = el;
      for (var depth = 0; n && depth < 8; depth++) {
        if (n.nodeType === 1) {
          var f = window.getComputedStyle(n).filter;
          if (f && f.indexOf('blur') !== -1) return n;
        }
        n = n.parentElement;
      }
      return null;
    }
    function clearReveal() {
      if (revealed) { revealed.classList.remove('wago-reveal'); revealed = null; }
      if (holdTimer) { clearTimeout(holdTimer); holdTimer = null; }
    }
    document.addEventListener('pointerdown', function (ev) {
      var target = blurredAncestor(ev.target);
      if (!target) return;
      holdStart = Date.now();
      holdTimer = setTimeout(function () {
        revealed = target;
        target.classList.add('wago-reveal');
      }, 220);
    }, true);
    ['pointerup', 'pointercancel'].forEach(function (type) {
      document.addEventListener(type, function () {
        if (revealed && Date.now() - holdStart > 450) suppressClick = true;
        clearReveal();
      }, true);
    });
    document.addEventListener('click', function (ev) {
      if (suppressClick) { suppressClick = false; ev.preventDefault(); ev.stopPropagation(); }
    }, true);

    // --- Composer reveals while focused ---
    document.addEventListener('focusin', function (ev) {
      var box = ev.target.closest && ev.target.closest('#main footer');
      if (box) {
        var ed = box.querySelector('[contenteditable="true"]');
        if (ed) ed.classList.add('wago-reveal');
      }
    }, true);
    document.addEventListener('focusout', function (ev) {
      var ed = ev.target;
      if (ed && ed.classList) ed.classList.remove('wago-reveal');
    }, true);

    // --- Unread count from title -> native ---
    var lastUnread = -1;
    function checkTitle() {
      var m = /^\((\d+)\)/.exec(document.title || '');
      var n = m ? parseInt(m[1], 10) : 0;
      if (n !== lastUnread) {
        lastUnread = n;
        try { WaGoBridge.unread(n); } catch (e) {}
      }
    }
    var titleTimer = null;
    window.__wagoLiteTiming = function () {
      if (titleTimer) clearInterval(titleTimer);
      titleTimer = setInterval(checkTitle, SETTINGS.lite ? 5000 : 2000);
    };
    window.__wagoLiteTiming();
    checkTitle();

    try { WaGoBridge.blurReady(); } catch (e) {}
    return true;
  }

  if (!install()) {
    var tries = 0;
    var iv = setInterval(function () {
      tries++;
      if (install() || tries > 100) clearInterval(iv);
    }, 50);
  }
})();
