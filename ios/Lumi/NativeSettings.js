// Native-only integration. The server/PWA layout and the existing + button stay intact.
(() => {
  const post = action => window.webkit.messageHandlers.nativeSettings.postMessage(action);
  let manifest = [], signature = '', sources = new Map(), cacheState = null, pendingManifest = null, finishManifest = null;
  function row(id, title, action) {
    const button = document.createElement('button'); button.id = id;
    button.className = 'account-settings-row'; button.type = 'button';
    const label = document.createElement('span'); label.textContent = title;
    const value = document.createElement('span'); value.className = 'account-value'; value.textContent = '›';
    button.append(label, value);
    button.addEventListener('click', event => { event.stopPropagation(); post(action); });
    return button;
  }
  function cacheCaption() {
    const label = document.getElementById('lumiIOSThumbnailStatus');
    if (!label || !cacheState) return;
    const { done, total } = cacheState;
    const text = done >= total ? `Миниатюры сохранены на iPhone · ${total}` : `Миниатюры на iPhone · ${done} из ${total}`;
    if (label.textContent !== text) label.textContent = text;
  }
  function integrate() {
    const sheet = document.querySelector('.account-sheet');
    if (sheet?.querySelector('.account-summary')) {
      const settings = sheet.querySelector('[data-account-action="theme"]')?.parentElement;
      if (settings && !settings.querySelector('#lumiIOSServer')) settings.append(row('lumiIOSServer', 'Подключение к серверу', 'server'));
    }
    const upload = document.querySelector('.manage-sheet[data-view="uploads"]');
    if (upload && !upload.querySelector('#lumiIOSBackup')) {
      const group = document.createElement('div'); group.className = 'manage-group';
      const button = row('lumiIOSBackup', 'Автозагрузка с iPhone', 'backup');
      button.className = 'manage-person';
      button.firstElementChild.className = 'manage-person-body';
      button.lastElementChild.className = 'manage-row-chevron';
      group.append(button);
      const caption = document.createElement('p'); caption.id = 'lumiIOSThumbnailStatus'; caption.className = 'manage-footnote';
      upload.querySelector('.manage-intro')?.after(group, caption);
      const hint = upload.querySelector('.manage-queue-hint');
      if (hint) hint.textContent = 'Автозагрузка с iPhone продолжает передачу в фоне. Ручная очередь сохранится и продолжится при возвращении в Lumi.';
      cacheCaption();
    }
    const login = document.querySelector('.onboarding-card');
    if (login && !login.querySelector('#lumiIOSLoginServer')) {
      const button = row('lumiIOSLoginServer', 'Подключение к серверу', 'server');
      button.className = 'account-reset-order'; login.append(button);
    }
  }
  function sendManifest(data) {
    if (!Array.isArray(data?.items)) return;
    manifest = data.items.flatMap((item, index) => item.state === 'public' ? [{index, identity: String(item.key || item.id || index), revision: String(item.revision || '')}] : []);
    const next = JSON.stringify(manifest);
    if (next !== signature) {
      finishManifest?.(); sources.clear(); signature = next;
      pendingManifest = new Promise(resolve => {
        const timer = setTimeout(resolve, 4000);
        finishManifest = () => { clearTimeout(timer); resolve(); };
      });
      window.webkit.messageHandlers.thumbnailManifest.postMessage(manifest);
    }
    return pendingManifest;
  }
  const fetchOriginal = window.fetch;
  window.fetch = async function(...args) {
    const response = await fetchOriginal.apply(this, args);
    try {
      const url = new URL(args[0]?.url || args[0], location.href);
      if (url.origin === location.origin && url.pathname.startsWith('/api/') && response.ok && response.headers.get('Content-Type')?.includes('application/json')) {
        await sendManifest(await response.clone().json());
      }
    } catch {}
    return response;
  };
  // Boot waits for the account-scoped mapping before constructing lazy grid images.
  // Return the local URL at image creation time, before WebKit starts an HTTP request.
  let vault;
  Object.defineProperty(window, 'PhotoVault', {
    configurable: true,
    get() { return vault; },
    set(value) {
      vault = value;
      const thumbnail = value?.thumbnail;
      if (typeof thumbnail === 'function') value.thumbnail = function(index) {
        const original = thumbnail.call(this, index), entry = sources.get(Number(index));
        if (!entry || value.state(index) !== 'public') return original;
        const url = new URL(original, location.href);
        return url.origin === location.origin && String(url.searchParams.get('v') || '') === entry.revision ? entry.url : original;
      };
    }
  });
  function rewriteImages() {
    for (const img of document.querySelectorAll('.grid .tile img, .album img, .album-thumbnail img')) {
      const current = img.getAttribute('src') || '';
      if (current.startsWith('lumi-thumbnail:') && !img.dataset.lumiOriginal) {
        const entry = [...sources.values()].find(entry => entry.url === current);
        if (entry) img.dataset.lumiOriginal = `/media/${entry.index}/thumbnail` + (entry.revision ? '?v=' + encodeURIComponent(entry.revision) : '');
      }
      const original = current.startsWith('lumi-thumbnail:') ? img.dataset.lumiOriginal : current;
      if (!original) continue;
      let url; try { url = new URL(original, location.href); } catch { continue; }
      if (url.origin !== location.origin) continue;
      const match = url.pathname.match(/^\/media\/(\d+)\/(thumbnail|preview)$/);
      if (!match) continue;
      const entry = sources.get(Number(match[1]));
      if (!entry || String(url.searchParams.get('v') || '') !== entry.revision) {
        if (current.startsWith('lumi-thumbnail:')) img.src = original;
        continue;
      }
      if (img.dataset.lumiCacheFailed === entry.url) continue;
      img.dataset.lumiOriginal = original;
      if (!img.dataset.lumiCacheListener) {
        img.dataset.lumiCacheListener = '1';
        img.addEventListener('error', () => {
          if ((img.getAttribute('src') || '').startsWith('lumi-thumbnail:')) {
            img.dataset.lumiCacheFailed = img.getAttribute('src'); img.src = img.dataset.lumiOriginal;
          }
        });
      }
      if (current !== entry.url) img.src = entry.url;
    }
  }
  window.LumiNative = {
    requestManifest() { if (manifest.length) window.webkit.messageHandlers.thumbnailManifest.postMessage(manifest); },
    setThumbnails(entries) { sources = new Map(entries.map(entry => [entry.index, entry])); finishManifest?.(); rewriteImages(); },
    thumbnailProgress(done, total) { cacheState = {done, total}; cacheCaption(); }
  };
  function start() {
    document.documentElement.classList.add('lumi-ios');
    const style = document.createElement('style'); style.id = 'lumiIOSFullscreen';
    style.textContent = `html.lumi-ios,html.lumi-ios body{background:#161719}html.lumi-ios .header{height:calc(92px + env(safe-area-inset-top,0px));margin-bottom:calc(-92px - env(safe-area-inset-top,0px));padding-top:calc(10px + env(safe-area-inset-top,0px))}html.lumi-ios .viewer::before{content:"";position:absolute;top:0;left:0;right:0;height:calc(env(safe-area-inset-top,0px) + 18px);z-index:1;pointer-events:none;background:linear-gradient(rgba(0,0,0,.52),transparent)}`;
    document.head.append(style);
    new MutationObserver(() => { integrate(); rewriteImages(); }).observe(document.body, {childList:true, subtree:true, attributes:true, attributeFilter:['src','data-view']});
    integrate(); if (window.PHOTO_INITIAL_STATE) sendManifest(window.PHOTO_INITIAL_STATE);
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start, {once:true}); else start();
})();
