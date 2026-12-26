(()=>{
  // LumiNative belongs to the shared web interface and is replaced during boot.
  const bridge = window.LumiAndroidBridge;
  if (window.__lumiAndroidInstalled || !bridge) return;
  window.__lumiAndroidInstalled = true;
  const awaiting=new Map();let sequence=0,busy=false;
  const rpc=(op,data={})=>new Promise((resolve,reject)=>{const id=String(++sequence),timer=setTimeout(()=>{awaiting.delete(id);reject(Error('Приложение долго не отвечает'))},120000);awaiting.set(id,{resolve,reject,timer});try{bridge.postMessage(JSON.stringify({op,id,...data}))}catch(error){clearTimeout(timer);awaiting.delete(id);reject(error)}});
  bridge.onmessage=e=>{try{const data=JSON.parse(e.data),call=awaiting.get(data.id);if(call){clearTimeout(call.timer);awaiting.delete(data.id);data.error?call.reject(Error(data.error)):call.resolve(data)}}catch{}};
  async function transfer(file,mode){
    const {token}=await rpc('export-begin',{name:file.name||'photo.jpg',mime:file.type||'application/octet-stream',size:file.size});
    try{for(let offset=0;offset<file.size;offset+=49152){const bytes=new Uint8Array(await file.slice(offset,offset+49152).arrayBuffer());await rpc('export-chunk',{token,offset,bytes:btoa(String.fromCharCode.apply(null,bytes))});}
    await rpc('export-finish',{token,mode});return token;}catch(error){await rpc('export-abort',{token}).catch(()=>{});throw error;}
  }
  navigator.canShare=data=>!data.files||data.files.length>0&&data.files.length<=100;
  navigator.share=async data=>{
    if(busy)throw Error('Дождись завершения подготовки файлов');busy=true;
    try{if(data.files?.length){if(data.files.length>100)throw Error('Выбери до 100 файлов за один раз');const tokens=[];for(const file of data.files)tokens.push(await transfer(file,'share'));await rpc('export-share',{tokens});}else await rpc('share-text',{title:data.title||'',text:data.text||'',url:data.url||''});}
    finally{busy=false;}
  };
  window.__lumiSaveUrl=async(url,name)=>{
    if(busy)return;busy=true;
    try{const response=await fetch(url,{credentials:'same-origin',redirect:'error'});if(!response.ok)throw Error('Не удалось скачать файл');const blob=await response.blob();await transfer(new File([blob],name||'photo.jpg',{type:blob.type}),'save');}catch(error){alert(error.message)}finally{busy=false;}
  };
  document.addEventListener('click',event=>{
    const a=event.target.closest?.('a[download]');if(!a)return;
    const url=new URL(a.href,location.href);if(url.protocol!=='blob:'&&url.origin!==location.origin)return;
    event.preventDefault();window.__lumiSaveUrl(a.href,a.download);
  },true);
  // The server owns the library, albums, editor and feed. Only replace the upload action.
  const dockStyle = document.createElement('style');
  dockStyle.textContent = `
    @media (pointer:coarse) {
      html.lumi-ios .app { max-width:none }
      html.lumi-ios[data-theme="light"] .header {
        background:linear-gradient(180deg,rgba(255,255,255,.82),rgba(255,255,255,.58) 68%,transparent);
      }
    }
    @media (pointer:coarse) and (min-width:1201px) {
      #collectionGrid[data-layout=mosaic] {grid-auto-rows:calc((100vw - 4px)/3)}
    }
    @media (max-width:350px) {
      html.lumi-ios .header {padding-inline:12px}
      html.lumi-ios .lumi-profile-heading #date {font-size:12px}
    }
    #libraryUploadButton[data-android-sync] {
      touch-action:manipulation;user-select:none;-webkit-user-select:none;
      -webkit-touch-callout:none; -webkit-tap-highlight-color:transparent;
    }
    #libraryUploadButton[data-android-sync] .upload-tab-symbol {
      display:grid;place-items:center;position:relative;overflow:visible;
    }
    #libraryUploadButton[data-android-sync] .icon {
      width:26px;height:26px;stroke:currentColor;fill:none;stroke-width:2;
      stroke-linecap:round;stroke-linejoin:round;
    }
    #libraryUploadButton[data-android-sync] .android-ring {
      display:none;position:absolute;left:50%;top:50%;width:calc(var(--lumi-dock-side, 46px) - 4px);height:calc(var(--lumi-dock-side, 46px) - 4px);
      pointer-events:none;transform:translate(-50%, -50%) rotate(-90deg);fill:none;stroke-width:2.6;color:#168cff;
    }
    #libraryUploadButton[data-android-sync] .android-ring circle {
      fill:none;stroke:currentColor;stroke-width:2.6;stroke-linecap:round;
    }
    #libraryUploadButton .android-ring .android-arc {transition:stroke-dashoffset .22s ease-out}
    #libraryUploadButton[data-android-sync="running"] .android-ring,
    #libraryUploadButton[data-android-sync="paused"] .android-ring {display:block}
    #libraryUploadButton[data-android-sync="paused"] .android-ring,
    #libraryUploadButton[data-android-sync="paused"] .icon {color:#ffbf26}
    #libraryUploadButton[data-android-sync="running"] .icon {color:#168cff;animation:lumi-android-rotate 2.4s linear infinite}
    @keyframes lumi-android-rotate {to {transform:rotate(360deg)}}
    @media(prefers-reduced-motion:reduce) {
      #libraryUploadButton[data-android-sync] .icon {animation:none}
      #libraryUploadButton .android-ring .android-arc {transition:none}
    }
    @media(min-width:1000px) and (pointer:fine) {
      #libraryUploadButton[data-android-sync] .android-ring {width:38px;height:38px}
    }
  `;
  document.head.append(dockStyle);
  const arrows = '<path d="M20 10a8 8 0 0 0-14-4L3 9m0-5v5h5m-4 5a8 8 0 0 0 14 4l3-3m0 5v-5h-5"/>';
  const pause = '<path d="M8 5v14m8-14v14" style="stroke-width:3.6"/>';
  let button, queuePercent = -1, paused = false, press, ignoreClick = false;
  function paintSync(){
    const node = document.getElementById('libraryUploadButton');
    if (!node) return;
    const mode = paused ? 'paused' : queuePercent >= 0 ? 'running' : 'idle';
    if (node !== button || !node.querySelector('.android-ring')) {
      button = node;
      const symbol = button.querySelector('.upload-tab-symbol');
      if (!symbol) return;
      symbol.innerHTML = '<svg class="icon" viewBox="0 0 24 24" aria-hidden="true"></svg>';
      symbol.insertAdjacentHTML('beforeend', '<svg aria-hidden="true" class="android-ring" viewBox="0 0 48 48"><circle cx="24" cy="24" r="22" opacity=".21"/><circle class="android-arc" cx="24" cy="24" r="22" pathLength="100" stroke-dasharray="100" stroke-dashoffset="100"/></svg>');
      button.setAttribute('aria-description','Нажми для очереди. Удерживай для запуска или паузы.');
      const text = button.querySelector('small');
      if (text) text.textContent = 'Синхронизация';
      delete button.dataset.androidSync;
    }
    if (button.dataset.androidSync !== mode) {
      button.dataset.androidSync = mode;
      button.querySelector('.upload-tab-symbol .icon').innerHTML = paused ? pause : arrows;
    }
    button.querySelector('.android-arc').setAttribute('stroke-dashoffset',
      String(100 - (queuePercent < 0 ? 0 : Math.max(1,queuePercent))));
    const count = queuePercent < 0 ? '' : ' · '+queuePercent+'%';
    button.setAttribute('aria-label',(paused ? 'Синхронизация на паузе' : 'Синхронизация') + count);
  }
  window.__lumiAndroidSync = (value, stop) => {
    queuePercent = Number.isFinite(value) ? Math.min(100, Math.max(-1, value)) : -1;
    paused = !!stop;
    paintSync();
  };
  const syncTarget = event => event.target.closest?.('#libraryUploadButton[data-android-sync]');
  function endPress() {
    if (press) clearTimeout(press.timer);
    press = null;
  }
  window.addEventListener('pointerdown', event => {
    const target = syncTarget(event);
    if (!target || !event.isTrusted || !event.isPrimary || event.button !== 0) return;
    endPress();
    ignoreClick = false;
    const start = {id:event.pointerId, x:event.clientX, y:event.clientY};
    start.timer = setTimeout(() => {
      if (press !== start || !target.isConnected || document.hidden) return;
      ignoreClick = true;
      rpc('sync-toggle').catch(()=>{});
    }, 420);
    press = start;
  }, true);
  window.addEventListener('pointermove', event => {
    if (press && press.id === event.pointerId &&
        Math.hypot(event.clientX - press.x,event.clientY - press.y) > 10) {
      ignoreClick = true;
      endPress();
    }
  }, true);
  for (const type of ['pointerup','pointercancel']) window.addEventListener(type, event => {
    if (press?.id === event.pointerId) endPress();
  }, true);
  window.addEventListener('blur',endPress);
  window.addEventListener('contextmenu', event => {
    if (syncTarget(event)) { event.stopImmediatePropagation(); event.preventDefault(); }
  },true);
  window.addEventListener('click', event => {
    if (!syncTarget(event)) return;
    event.preventDefault();
    event.stopImmediatePropagation();
    if (!ignoreClick || event.detail === 0) rpc('queue').catch(()=>{});
    ignoreClick = false;
  },true);
  function patch(){
    paintSync();
    const ready = !!((window.PHOTO_ACCOUNT?.authenticated || window.PHOTO_ACCOUNT?.id) && window.PhotoManage);
    if (patch.ready !== ready) {
      patch.ready = ready;
      if (!ready) window.__lumiAndroidSync(-1, false);
      rpc(ready ? 'ready' : 'login').catch(()=>{});
    }
    if(window.PhotoManage&&!PhotoManage.__nativeUploads){const previous=PhotoManage.open;PhotoManage.open=function(type,...args){if(type==='upload'){rpc('queue').catch(()=>{});return;}return previous.call(this,type,...args)};PhotoManage.__nativeUploads=true;}
    const qr=document.querySelector('.manage-sheet[data-view="pair-scan"]');
    if(qr&&!qr.querySelector('[data-native-scan]')){
      const button=document.createElement('button');button.type='button';button.dataset.nativeScan='';button.textContent='Открыть камеру Android';button.onclick=()=>{qr.querySelector('#pairVideo')?.srcObject?.getTracks().forEach(t=>t.stop());rpc('scan-tv').catch(()=>{})};
      qr.querySelector('#pairStatus')?.after(button);
    }
    const sections=document.querySelector('.account-sheet .lumi-settings-sections');
    const storage=document.querySelector('.account-storage') || sections || document.querySelector('.account-summary');
    const existing = document.querySelector('[data-lumi-native-settings]');
    if (existing && sections && !sections.contains(existing)) {
      const group = existing.parentElement;
      sections.prepend(existing);
      if (group?.classList.contains('account-settings-group') && !group.childElementCount) group.remove();
    }
    if(storage && !existing){
      const group=document.createElement('div');group.className='account-settings-group';
      const button=document.createElement('button');button.type='button';button.className='account-settings-row';button.dataset.lumiNativeSettings='';
      button.innerHTML='<span>Приложение Android</span><span class="account-value">›</span>';
      button.onclick=event=>{event.stopPropagation();rpc('settings').catch(()=>{})};
      if (sections) sections.prepend(button); else {group.append(button);storage.after(group);}
    }
    const theme = document.documentElement.dataset.theme || document.body.dataset.theme;
    const light = theme === 'light' || (theme !== 'dark' &&
      getComputedStyle(document.body).backgroundColor === 'rgb(255, 255, 255)');
    if(patch.light!==light){patch.light=light;rpc('theme',{light}).catch(()=>{})}
    let secure=false;try{secure=typeof collectionName!=='undefined'&&['Скрытые','Недавно удалённые'].includes(collectionName);if(typeof current!=='undefined'&&document.querySelector('#viewer:not(.hidden)'))secure=secure||['hidden','trash','locked'].includes(window.PhotoVault?.state(current));}catch{}
    if(patch.secure!==secure){patch.secure=secure;rpc('secure',{value:secure}).catch(()=>{})}
  }
  let scheduled=false;new MutationObserver(()=>{if(scheduled)return;scheduled=true;requestAnimationFrame(()=>{scheduled=false;patch()})}).observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:['data-theme','class']});
  patch();setInterval(patch,3000);
})();
