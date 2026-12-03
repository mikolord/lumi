// Add iPhone-only options to Lumi's existing profile rows, reusing its CSS.
(() => {
  const post = action => window.webkit.messageHandlers.nativeSettings.postMessage(action);
  function row(id, title, action) {
    const button = document.createElement('button');
    button.id = id;
    button.className = 'account-settings-row';
    button.type = 'button';
    const label = document.createElement('span'); label.textContent = title;
    const value = document.createElement('span'); value.className = 'account-value'; value.textContent = '›';
    button.append(label, value);
    button.addEventListener('click', event => { event.stopPropagation(); post(action); });
    return button;
  }
  function integrate() {
    const sheet = document.querySelector('.account-sheet');
    if (sheet?.querySelector('.account-summary')) {
      const settings = sheet.querySelector('[data-account-action="theme"]')?.parentElement;
      if (settings && !settings.querySelector('#lumiIOSBackup')) {
        settings.prepend(row('lumiIOSBackup', 'Автозагрузка с iPhone', 'backup'));
        settings.append(row('lumiIOSServer', 'Подключение к серверу', 'server'));
      }
    }
    const login = document.querySelector('.onboarding-card');
    if (login && !login.querySelector('#lumiIOSLoginServer')) {
      const button = row('lumiIOSLoginServer', 'Подключение к серверу', 'server');
      button.className = 'account-reset-order';
      login.append(button);
    }
  }
  function start() {
    new MutationObserver(integrate).observe(document.body, { childList: true, subtree: true });
    integrate();
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start, { once: true });
  else start();
})();
