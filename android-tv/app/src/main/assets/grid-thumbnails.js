// Route only public grid tiles around the PWA's small 192 px thumbnail cache.
// A missing Android response still resolves to a valid same-origin preview.
(() => {
  if (window !== window.top || window.__lumiGridInstalled || !window.LumiAndroidBridge) return;
  const previous = Object.getOwnPropertyDescriptor(window, 'PhotoVault');
  if (previous && (!previous.configurable || previous.get || previous.set)) return;
  const wrap = vault => {
    if (!vault || typeof vault.thumbnail !== 'function') return vault;
    const original = vault.thumbnail;
    vault.thumbnail = function (...args) {
      const url = original.apply(this, args);
      if (typeof url !== 'string') return url;
      const match = url.match(/^\/media\/(\d+)\/thumbnail(\?[^#]*)?$/);
      if (!match) return url;
      return '/media/' + match[1] + '/preview' + (match[2] ? match[2] + '&' : '?') + 'lumi-android-grid=1';
    };
    return vault;
  };
  let vault = wrap(window.PhotoVault);
  Object.defineProperty(window, 'PhotoVault', {
    configurable: true, enumerable: true, get: () => vault, set: value => { vault = wrap(value); }
  });
  window.__lumiGridInstalled = true;
})();
