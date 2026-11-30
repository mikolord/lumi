(() => {
  const app = document.querySelector('#app');
  const token = decodeURIComponent(location.pathname.split('/').filter(Boolean).pop() || '');
  const api = '/api/share/' + encodeURIComponent(token);
  const icons = {
    lock: '<path d="M7 11V8a5 5 0 0 1 10 0v3"/><rect x="5" y="11" width="14" height="10" rx="3"/>',
    link: '<path d="M10 14a4 4 0 0 0 5.7 0l3-3a4 4 0 0 0-5.7-5.7l-1 1"/><path d="M14 10a4 4 0 0 0-5.7 0l-3 3A4 4 0 0 0 11 18.700l1-1"/>',
    off: '<circle cx="12" cy="12" r="9"/><path d="m5.600 5.600 12.800 12.800"/>',
    download: '<path d="M12 4v11m0 0-4-4m4 4 4-4M5 20h14"/>',
    close: '<path d="m6 6 12 12M18 6 6 18"/>',
    back: '<path d="m15 5-7 7 7 7"/>',
    next: '<path d="m9 5 7 7-7 7"/>'
  };
  const svg = name => `<svg viewBox="0 0 24 24" aria-hidden="true">${icons[name]}</svg>`;
  const el = (tag, props = {}, ...children) => {
    const node = Object.assign(document.createElement(tag), props);
    node.append(...children.filter(Boolean));
    return node;
  };
  const media = (id, variant, extra = '') => `/media/share/${encodeURIComponent(token)}/${id}/${variant}${extra}`;
  const plural = (n, one, few, many) => { const m = n % 100, d = n % 10; return n + ' ' + (m > 10 && m < 15 ? many : d === 1 ? one : d > 1 && d < 5 ? few : many); };

  function card(icon, title, text, ...rest) {
    const badge = el('div', { className: 'share-badge' });
    badge.innerHTML = svg(icon);
    app.replaceChildren(el('div', { className: 'share-center' }, el('div', { className: 'share-card' }, badge, el('h1', { textContent: title }), el('p', { textContent: text }), ...rest)));
  }
  const failure = (status, message) => card('off', status === 410 ? 'Ссылка уже использована' : 'Ссылка недоступна', message || 'Ссылка недействительна или срок её действия истёк.');

  async function load() {
    let response, data;
    try { response = await fetch(api, { cache: 'no-store', credentials: 'same-origin' }); data = await response.json(); }
    catch { card('off', 'Нет соединения', 'Не получилось связаться с сервером. Обнови страницу позже.'); return; }
    if (!response.ok) { failure(response.status, data.error); return; }
    data.locked ? askPassword(data) : gallery(data);
  }

  function askPassword(info) {
    const input = el('input', { type: 'password', name: 'password', placeholder: 'Пароль', autocomplete: 'off', required: true, maxLength: 256 });
    const error = el('p', { className: 'share-error', role: 'alert' });
    const button = el('button', { className: 'share-primary', type: 'submit', textContent: 'Открыть' });
    const form = el('form', {}, input, error, button);
    form.onsubmit = async event => {
      event.preventDefault(); button.disabled = true; error.textContent = '';
      try {
        const response = await fetch(api + '/unlock', { method: 'POST', credentials: 'same-origin', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ password: input.value }) });
        const data = await response.json().catch(() => ({}));
        if (!response.ok) { if ([404, 410].includes(response.status)) { failure(response.status, data.error); return; } throw new Error(data.error || 'Не получилось открыть ссылку.'); }
        app.replaceChildren(el('div', { className: 'share-center' }, el('span', { className: 'share-spinner' })));
        load();
      } catch (e) { error.textContent = e.message; input.select(); button.disabled = false; }
    };
    card('lock', info.title || 'Защищено паролем', `${info.owner} поделился(ась) файлами. Введи пароль, чтобы открыть.`, form);
    input.focus();
  }

  const untilText = info => {
    if (info.mode === 'once') return 'Разовая ссылка: открыть её можно только на этом устройстве';
    if (info.mode === 'timed' && info.expires) return 'Доступно до ' + new Date(info.expires * 1000).toLocaleString('ru-RU', { day: 'numeric', month: 'long', hour: '2-digit', minute: '2-digit' });
    return '';
  };

  function gallery(info) {
    document.title = info.title + ' · lumi';
    const photos = info.items.filter(i => i.kind !== 'video').length, videos = info.items.length - photos;
    const parts = [photos && plural(photos, 'фото', 'фото', 'фото'), videos && plural(videos, 'видео', 'видео', 'видео')].filter(Boolean);
    const head = el('header', { className: 'share-head' }, el('div', {}, el('h1', { textContent: info.title }), el('small', { textContent: `${info.owner} · ${parts.join(' · ') || 'пусто'}` })));
    const grid = el('div', { className: 'share-grid' });
    info.items.forEach((item, position) => {
      const tile = el('button', { className: 'share-tile', type: 'button', ariaLabel: item.kind === 'video' ? 'Открыть видео' : 'Открыть фото' }, el('img', { src: media(item.id, 'thumbnail'), alt: '', loading: 'lazy', decoding: 'async' }), item.kind === 'video' ? el('span', { className: 'mark', textContent: '▶' }) : null);
      tile.onclick = () => openViewer(info, position);
      grid.append(tile);
    });
    const note = untilText(info);
    app.replaceChildren(head, note ? el('p', { className: 'share-note', textContent: note }) : '', info.items.length ? grid : el('p', { className: 'share-empty', textContent: 'В этой подборке пока нет файлов.' }));
  }

  let viewer;
  function openViewer(info, start) {
    let position = start;
    viewer?.remove();
    const stage = el('div', { className: 'share-stage' });
    const count = el('span');
    const close = el('button', { className: 'share-round', type: 'button', ariaLabel: 'Закрыть' }); close.innerHTML = svg('close');
    const save = el('a', { className: 'share-round', ariaLabel: 'Скачать', title: 'Скачать' }); save.innerHTML = svg('download');
    const prev = el('button', { className: 'share-round share-nav prev', type: 'button', ariaLabel: 'Назад' }); prev.innerHTML = svg('back');
    const next = el('button', { className: 'share-round share-nav next', type: 'button', ariaLabel: 'Вперёд' }); next.innerHTML = svg('next');
    viewer = el('div', { className: 'share-viewer', role: 'dialog', ariaModal: 'true' }, el('div', { className: 'share-viewer-top' }, close, count, info.download ? save : el('span', { style: 'width:46px' })), stage);
    stage.append(prev, next);
    const show = () => {
      const item = info.items[position];
      stage.querySelectorAll('img,video').forEach(n => n.remove());
      const node = item.kind === 'video'
        ? el('video', { src: media(item.id, 'original'), controls: true, autoplay: true, playsInline: true, poster: media(item.id, 'preview') })
        : el('img', { src: media(item.id, 'preview'), alt: '' });
      stage.prepend(node);
      count.textContent = `${position + 1} из ${info.items.length}`;
      save.href = media(item.id, 'original', '?download');
      prev.hidden = position === 0; next.hidden = position === info.items.length - 1;
    };
    const go = delta => { const n = position + delta; if (n >= 0 && n < info.items.length) { position = n; show(); } };
    const shut = () => { viewer.remove(); viewer = null; document.removeEventListener('keydown', keys); document.body.style.overflow = ''; };
    const keys = e => { if (e.key === 'Escape') shut(); else if (e.key === 'ArrowLeft') go(-1); else if (e.key === 'ArrowRight') go(1); };
    close.onclick = shut; prev.onclick = () => go(-1); next.onclick = () => go(1);
    let x0 = null;
    stage.addEventListener('touchstart', e => { x0 = e.touches.length === 1 ? e.touches[0].clientX : null; }, { passive: true });
    stage.addEventListener('touchend', e => { if (x0 === null) return; const dx = e.changedTouches[0].clientX - x0; x0 = null; if (Math.abs(dx) > 60) go(dx < 0 ? 1 : -1); }, { passive: true });
    document.addEventListener('keydown', keys); document.body.style.overflow = 'hidden';
    document.body.append(viewer); show();
  }

  load();
})();
