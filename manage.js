(() => {
  if(!window.PHOTO_ACCOUNT?.id)return;
  const api=(path,body)=>window.PhotoAccount.api(path,body);
  const esc=value=>String(value??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
  const gb=1024**3;
  const bytes=value=>{const unit=value>=gb?'ГБ':value>=1024**2?'МБ':'КБ',divisor=value>=gb?gb:value>=1024**2?1024**2:1024;return `${(value/divisor).toLocaleString('ru-RU',{maximumFractionDigits:1})} ${unit}`;};
  let albums=window.PHOTO_INITIAL_STATE.albums||[],focus,previousInert,busy=false,importTimer;
  const modal=document.createElement('div');modal.className='manage-modal hidden';
  modal.innerHTML='<div class="manage-shade"></div><section class="manage-sheet" role="dialog" aria-modal="true" tabindex="-1"></section>';
  document.body.append(modal);const sheet=modal.querySelector('section');
  let pageRevision=0, cameraStream=null, scanFrame=0;
  function stopCamera(){cancelAnimationFrame(scanFrame);cameraStream?.getTracks().forEach(t=>t.stop());cameraStream=null;}
  function uploadSelection(on){const button=document.querySelector('#libraryUploadButton');button.setAttribute('aria-expanded',String(on));if(typeof syncTabs==='function')requestAnimationFrame(syncTabs);}
  async function close(force=false){if(busy&&force!==true)return;stopCamera();const revision=++pageRevision;clearTimeout(importTimer);await window.PhotoSheetMotion.hide(sheet,modal.querySelector('.manage-shade'));if(revision!==pageRevision)return;sheet.dataset.view='';modal.classList.add('hidden');sheet.replaceChildren();uploadSelection(false);document.querySelector('.app').inert=previousInert||false;if(focus?.isConnected)focus.focus({preventScroll:true});window.PhotoSheetMotion.release(sheet);if(lastUploadState)renderUpload(lastUploadState);}
  function page(title,content){
    stopCamera();pageRevision++;clearTimeout(importTimer);sheet.dataset.view='';uploadSelection(false);
    const opening=modal.classList.contains('hidden'),samePage=!opening&&sheet.querySelector('h2')?.textContent===title;
    if(opening){focus=document.activeElement;previousInert=document.querySelector('.app').inert;window.PhotoSheetMotion.hold(sheet);}
    document.querySelector('.app').inert=true;modal.classList.remove('hidden');
    sheet.innerHTML=`<div class="sheet-grabber" aria-hidden="true"></div><header><h2>${esc(title)}</h2><button type="button" class="manage-close" aria-label="Закрыть">×</button></header>${content}<p class="manage-pending hidden" role="status"><span class="manage-spinner" aria-hidden="true"></span><span></span></p><p class="manage-message" role="alert"></p>`;
    sheet.scrollTop=0;sheet.querySelector('.manage-close').onclick=close;sheet.focus({preventScroll:true});if(!samePage)window.PhotoSheetMotion.show(sheet,modal.querySelector('.manage-shade'),!opening);
  }
  function error(message){const target=sheet.querySelector('[role=alert]');if(target)target.textContent=message;}
  async function attempt(callback,message='Сохраняем…'){
    if(busy)return;busy=true;sheet.setAttribute('aria-busy','true');
    const pending=sheet.querySelector('.manage-pending'),controls=[...sheet.querySelectorAll('button,input,select')].filter(el=>!el.disabled);
    pending.lastElementChild.textContent=message;pending.classList.remove('hidden');error('');controls.forEach(el=>el.disabled=true);
    try{await callback();}catch(e){error(e.message);}finally{busy=false;sheet.removeAttribute('aria-busy');pending.classList.add('hidden');controls.forEach(el=>el.disabled=false);}
  }
  modal.querySelector('.manage-shade').onclick=close;
  document.addEventListener('keydown',e=>{if(modal.classList.contains('hidden'))return;if(e.key==='Escape'){e.preventDefault();e.stopImmediatePropagation();close();}if(e.key==='Tab'){const fields=[...sheet.querySelectorAll('button:not(:disabled),input,select')];if(e.shiftKey&&(document.activeElement===fields[0]||document.activeElement===sheet)){e.preventDefault();fields.at(-1)?.focus();}else if(!e.shiftKey&&document.activeElement===fields.at(-1)){e.preventDefault();fields[0]?.focus();}}},true);
  window.PhotoSheetGestures.attach(sheet,{dismiss:close,backdrop:modal.querySelector('.manage-shade')});
  function renderCards(){
    document.querySelectorAll('#albums [data-server-album],#albums .album-create').forEach(node=>node.remove());
    for(const album of albums){
      const button=document.createElement('button');button.className='album';button.dataset.serverAlbum=album.id;
      button.innerHTML=`${album.indices.length?`<span class="album-thumbnail"><img src="${window.PhotoVault.preview(album.indices.includes(album.cover)?album.cover:album.indices[0])}" alt=""></span>`:'<div class="album-placeholder" aria-hidden="true">▧</div>'}<span>${esc(album.name)}</span><small>${album.shared?'Общий · ':''}${album.indices.length}</small>`;
      button.onclick=()=>openCollection('album:'+album.id,button);document.querySelector('#albums').append(button);
    }
    const create=document.createElement('button');create.className='album album-create';create.innerHTML='<div class="album-placeholder" aria-hidden="true">＋</div><span>Новый альбом</span>';create.onclick=()=>newAlbumPage();document.querySelector('#albums').append(create);
  }
  function updateAlbums(next){document.querySelectorAll('#albums [data-server-album] img').forEach(img=>{const album=next.find(a=>a.id===img.closest('[data-server-album]').dataset.serverAlbum);if(!album?.indices.length)return;const url=window.PhotoVault.preview(album.indices.includes(album.cover)?album.cover:album.indices[0]);if(img.getAttribute('src')!==url)img.src=url;});if(JSON.stringify(albums)===JSON.stringify(next))return;albums=next;renderCards();}
  function albumItems(name){const album=albums.find(a=>'album:'+a.id===name);return album?album.indices.filter(i=>['public','shared'].includes(window.PhotoVault.state(i))):null;}
  function albumTitle(name){return albums.find(a=>'album:'+a.id===name)?.name;}
  const uploadIcon='<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M7 17H6a4 4 0 0 1-.6-8A6.5 6.5 0 0 1 18 8a4.5 4.5 0 0 1 0 9h-1M12 21V11m-3 3 3-3 3 3"/></svg>';
  const uploadMini=document.createElement('button');uploadMini.className='upload-mini glass hidden';uploadMini.innerHTML=`${uploadIcon}<span><strong></strong><progress max="100" value="0"></progress></span>`;uploadMini.onclick=()=>open('upload');document.body.append(uploadMini);
  let lastUploadState=null;
  function renderUpload(state){
    lastUploadState=state;const visible=!modal.classList.contains('hidden')&&sheet.dataset.view==='uploads';
    uploadMini.classList.toggle('hidden',visible||!(state.pending||state.saving||state.failed));
    uploadMini.querySelector('strong').textContent=state.saving?'Подготовка очереди…':state.paused?'Загрузка приостановлена':`Загрузка · ${state.done} из ${state.total}`;uploadMini.querySelector('progress').value=state.progress;
    if(!visible)return;
    const hint=sheet.querySelector('.manage-queue-hint');if(hint)hint.textContent=state.saving?'Сохраняем выбранные файлы на устройстве. Дождись окончания подготовки очереди перед сворачиванием приложения.':state.persistent?'На iPhone при сворачивании PWA iOS может приостановить передачу. Очередь сохранится на этом устройстве и продолжится при возвращении.':'Можно пользоваться приложением во время загрузки. В этом браузере очередь не сохраняется после закрытия PWA.';
    const status=sheet.querySelector('#uploadStatus'),detail=sheet.querySelector('#uploadDetail'),activity=sheet.querySelector('#uploadActivity');
    activity.classList.toggle('hidden',!state.total&&!state.saving);
    status.textContent=state.saving?`Сохраняем в очередь: осталось ${state.saving}`:state.paused?'Приостановлено':state.pending?`Обработано ${state.done} из ${state.total}`:state.failed?`Загружено ${state.done-(state.skipped||0)} · уже есть ${state.skipped||0} · ошибок ${state.failed}`:`Загружено ${state.done-(state.skipped||0)} · уже есть ${state.skipped||0}`;
    sheet.querySelector('#uploadProgress').value=state.progress;
    detail.textContent=state.notice||[state.phase,state.current].filter(Boolean).join(' · ')||'Можно закрыть этот экран и пользоваться приложением.';
    sheet.querySelector('#pauseUpload').classList.toggle('hidden',!state.pending||state.paused);
    sheet.querySelector('#resumeUpload').classList.toggle('hidden',!(state.paused||state.failed||(!state.running&&state.pending&&!state.saving)));
    sheet.querySelector('#clearUploads').classList.toggle('hidden',!state.done);
    sheet.querySelector('#cancelUpload').classList.toggle('hidden',!state.pending&&!state.failed);
    const rows=state.jobs.slice(-40).map(job=>`<div class="upload-file-row"><span class="upload-file-mark ${job.state}">${job.state==='done'?'✓':job.state==='error'?'!':job.state==='uploading'?'↑':'·'}</span><span><strong>${esc(job.name)}</strong><small>${esc(job.error||(job.duplicate?'Уже загружено':({done:'Загружено',pending:'В очереди',uploading:'Загружается',error:'Ошибка'}[job.state])))}</small></span></div>`).join('');
    if(sheet.querySelector('#uploadFileList').innerHTML!==rows)sheet.querySelector('#uploadFileList').innerHTML=rows;
  }
  window.PhotoUploadQueue?.subscribe(renderUpload);
  function upload(){
    page('Загрузка',`<div class="manage-intro"><div class="manage-hero-icon">${uploadIcon}</div><h3>Все снимки — в одном месте</h3><p>Добавь фото и видео в свою медиатеку. Очередь продолжит работать, пока ты пользуешься приложением.</p></div><label class="manage-file-picker">Выбрать фотографии и видео<input id="uploadFiles" type="file" accept="image/*,video/*" multiple></label><p id="pickerStatus" class="manage-footnote" role="status" aria-live="polite">Можно повторно выбрать фотографии: одинаковые файлы пропускаются автоматически. iPhone сначала подготовит выбор; затем нажми «Добавить в очередь».</p><div id="uploadStaged" class="manage-upload-staged hidden"><strong></strong><small></small></div><button type="button" id="startUpload" class="hidden manage-primary">Добавить в очередь</button><div id="uploadActivity" class="manage-upload-card hidden"><div class="upload-card-top"><span class="upload-card-icon">${uploadIcon}</span><strong id="uploadStatus" role="status" aria-live="polite"></strong></div><progress id="uploadProgress" max="100" value="0" aria-label="Общий прогресс загрузки"></progress><p id="uploadDetail"></p><div class="upload-actions"><button id="pauseUpload" type="button">Пауза</button><button id="resumeUpload" type="button" class="hidden">Продолжить</button><button id="clearUploads" type="button" class="hidden">Убрать завершённые</button><button id="cancelUpload" type="button" class="manage-danger">Очистить очередь</button></div></div><p class="manage-footnote manage-queue-hint">На iPhone при сворачивании PWA iOS может приостановить передачу. Очередь сохранится на этом устройстве и продолжится при возвращении${window.PhotoUploadQueue?.snapshot().persistent?'':', если браузер разрешит локальное хранение'}.</p><div id="uploadFileList" class="manage-group upload-files"></div>`);
    sheet.dataset.view='uploads';const input=sheet.querySelector('#uploadFiles'),staged=sheet.querySelector('#uploadStaged'),start=sheet.querySelector('#startUpload');let files=[];
    uploadSelection(true);const pickerStatus=sheet.querySelector('#pickerStatus');
    for(const picker of [input]){picker.onclick=()=>{pickerStatus.textContent='Выбор открыт. После подтверждения iPhone подготовит оригиналы и вернёт тебя сюда.';};picker.oncancel=()=>{pickerStatus.textContent='Выбор отменён. Можно выбрать фотографии снова.';};picker.onchange=()=>{files=Array.from(picker.files||[]);picker.blur();pickerStatus.textContent=files.length?'Файлы готовы. Нажми «Добавить в очередь» — появится прогресс загрузки.':'Файлы не выбраны.';staged.classList.toggle('hidden',!files.length);start.classList.toggle('hidden',!files.length);staged.querySelector('strong').textContent=`Выбрано файлов: ${files.length}`;staged.querySelector('small').textContent=bytes(files.reduce((sum,file)=>sum+file.size,0));start.textContent=`Добавить в очередь (${files.length})`;};}
    start.onclick=async()=>{if(busy||!files.length)return;busy=true;start.disabled=true;input.disabled=true;start.innerHTML='<span class="manage-spinner"></span> Сохраняем очередь…';await new Promise(resolve=>requestAnimationFrame(()=>setTimeout(resolve,0)));try{await window.PhotoUploadQueue.enqueue(files);files=[];input.value='';staged.classList.add('hidden');start.classList.add('hidden');error('');}catch(e){error(e.message);}finally{busy=false;start.disabled=false;input.disabled=false;start.textContent=`Добавить в очередь (${files.length})`;}};
    sheet.querySelector('#pauseUpload').onclick=()=>window.PhotoUploadQueue.pause();sheet.querySelector('#resumeUpload').onclick=()=>window.PhotoUploadQueue.resume();sheet.querySelector('#clearUploads').onclick=()=>window.PhotoUploadQueue.clearFinished();sheet.querySelector('#cancelUpload').onclick=()=>window.PhotoUploadQueue.discard();
    renderUpload(window.PhotoUploadQueue.snapshot());window.PhotoUploadQueue.ready.then(()=>{if(sheet.dataset.view==='uploads')renderUpload(window.PhotoUploadQueue.snapshot());});
  }
  const initials=name=>String(name).trim().split(/\s+/).slice(0,2).map(part=>part[0]).join('').toUpperCase();
  const storageBar=user=>`<div class="manage-storage-bar"><i style="width:${user.quota?Math.min(100,user.used/user.quota*100):0}%"></i></div><div class="manage-storage-caption"><span>${bytes(user.used)} занято</span><span>${user.quota?`из ${bytes(user.quota)}`:'Без лимита'}</span></div>`;
  async function users(){
    page('Пользователи','<div class="manage-loading"><span class="manage-spinner"></span>Загружаем пользователей…</div>');sheet.dataset.view='users';
    const revision=pageRevision,data=await api('/api/admin/users');if(revision!==pageRevision)return;
    page('Пользователи',`<p class="manage-section-caption">ДОСТУП К МЕДИАТЕКЕ</p><div class="manage-group manage-users">${data.users.map(user=>`<button type="button" class="manage-person" data-edit-user="${user.id}"><span class="manage-person-avatar ${user.disabled?'is-disabled':''}">${esc(initials(user.name))}</span><span class="manage-person-body"><span class="manage-person-heading"><strong>${esc(user.name)}</strong>${user.role==='admin'?'<em>Владелец</em>':user.disabled?'<em class="is-disabled">Заблокирован</em>':''}</span><small>${esc(user.login)}</small>${storageBar(user)}</span><span class="manage-row-chevron">›</span></button>`).join('')}</div><button id="newUserButton" type="button" class="manage-add-row"><span>＋</span> Добавить пользователя</button><p class="manage-footnote">У каждого пользователя своя медиатека, альбомы и лимит хранилища. Общий доступ к альбомам настраивается отдельно.</p>`);sheet.dataset.view='users';
    sheet.querySelector('#newUserButton').onclick=newUser;sheet.querySelectorAll('[data-edit-user]').forEach(button=>button.onclick=()=>editUser(data.users.find(user=>user.id===button.dataset.editUser)));
  }
  function newUser(){
    page('Новый пользователь',`<div class="manage-intro"><div class="manage-hero-icon manage-person-symbol">＋</div><p>Создай личный аккаунт и выбери, сколько места ему доступно.</p></div><form id="createUser"><div class="manage-form-group"><label>Имя<input name="name" required maxlength="80" autocomplete="off" placeholder="Как обращаться"></label><label>Логин<input name="login" required minlength="3" maxlength="80" autocomplete="off" autocapitalize="none" placeholder="Для входа в аккаунт"></label><label>Начальный пароль<input name="password" type="password" required minlength="10" maxlength="256" autocomplete="new-password" placeholder="Не менее 10 символов"></label></div><p class="manage-section-caption">ХРАНИЛИЩЕ</p><div class="manage-form-group"><label>Лимит, ГБ<input name="gigabytes" type="number" min="0" step="0.1" value="10" required inputmode="decimal"></label></div><p class="manage-footnote">0 — без ограничения. Пользователь сможет сменить начальный пароль в настройках.</p><button type="submit">Создать аккаунт</button></form><button type="button" class="manage-back-users">Назад к пользователям</button>`);sheet.dataset.view='user-edit';
    sheet.querySelector('.manage-back-users').onclick=()=>attempt(users);sheet.querySelector('form').onsubmit=e=>{e.preventDefault();const body=Object.fromEntries(new FormData(e.target));body.quota=Math.round(Number(body.gigabytes)*gb);attempt(async()=>{await api('/api/admin/users/create',body);await users();toast('Аккаунт создан');},'Создаём аккаунт… Пожалуйста, подожди.');};
  }
  function editUser(user){
    page('Аккаунт',`<div class="manage-profile-hero"><span class="manage-person-avatar">${esc(initials(user.name))}</span><h3>${esc(user.name)}</h3><p>${esc(user.login)} · ${user.role==='admin'?'Владелец сервера':'Личная медиатека'}</p></div><div class="manage-storage-card"><strong>Хранилище</strong>${storageBar(user)}</div><form><div class="manage-form-group"><label>Лимит, ГБ<input name="gigabytes" type="number" min="0" step="0.01" value="${user.quota/gb}" required inputmode="decimal"></label></div>${user.role==='admin'?'':'<label class="manage-switch-row"><span>Заблокировать вход</span><input class="account-switch" role="switch" name="disabled" type="checkbox" '+(user.disabled?'checked':'')+'></label>'}<p class="manage-section-caption">СМЕНА ПАРОЛЯ</p><div class="manage-form-group"><label>Новый пароль<input name="password" type="password" minlength="10" maxlength="256" autocomplete="new-password" placeholder="Оставь пустым, чтобы сохранить"></label></div><p class="manage-footnote">Смена пароля и блокировка завершают действующие сеансы пользователя.</p><button type="submit">Сохранить</button></form><button type="button" id="backUsers">Назад к пользователям</button>${user.role==='admin'?'':'<button type="button" id="deleteUser" class="manage-danger manage-delete-user">Удалить пользователя</button>'}`);sheet.dataset.view='user-edit';
    sheet.querySelector('#backUsers').onclick=()=>attempt(users);sheet.querySelector('#deleteUser')?.addEventListener('click',()=>deleteUser(user));
    sheet.querySelector('form').onsubmit=e=>{e.preventDefault();const body=Object.fromEntries(new FormData(e.target));body.id=user.id;body.quota=Math.round(Number(body.gigabytes)*gb);body.disabled=body.disabled==='on';attempt(async()=>{await api('/api/admin/users/update',body);if(user.id===window.PHOTO_ACCOUNT.id&&body.password){location.reload();}else{await users();toast('Сохранено');}});};
  }
  async function deleteUser(user,own=false){
    let people=[];
    if(own&&user.role==='admin'){
      try{people=(await api('/api/admin/users')).users.filter(person=>person.id!==user.id&&!person.disabled);}catch(e){toast(e.message);return;}
    }
    const needsSuccessor=own&&user.role==='admin'&&!people.some(person=>person.role==='admin');
    page(own?'Удалить свой аккаунт?':'Удалить пользователя?',`<p class="manage-footnote">Аккаунт «${esc(user.name)}» будет удалён. Вход на всех устройствах и общий доступ к его альбомам прекратятся.</p><form id="deleteUserForm"><p class="manage-section-caption">ЛИЧНЫЕ ФАЙЛЫ</p><div class="manage-form-group manage-delete-options"><label><input type="radio" name="files" value="keep" checked> Сохранить файлы на сервере</label><label><input type="radio" name="files" value="delete"> Удалить файлы и личную папку</label></div><p class="manage-footnote" id="deleteFilesHint">Файлы останутся на NAS без доступа через удалённый аккаунт. Новый аккаунт с тем же логином получит пустую медиатеку.</p>${needsSuccessor?`<p class="manage-section-caption">НОВЫЙ АДМИНИСТРАТОР</p><div class="manage-form-group"><label>Передать управление<select name="successor" required><option value="">Выбери пользователя</option>${people.map(person=>`<option value="${esc(person.id)}">${esc(person.name)} · ${esc(person.login)}</option>`).join('')}</select></label></div><p class="manage-footnote">Новый администратор сохранит свою медиатеку. Сервер должен оставаться под управлением действующего аккаунта.</p>`:''}<div class="manage-form-group"><label>Введи логин: ${esc(user.login)}<input name="confirmLogin" required autocomplete="off" autocapitalize="none" spellcheck="false"></label>${own?'<label>Текущий пароль<input name="password" type="password" required autocomplete="current-password"></label>':''}</div><button type="submit" class="manage-danger">Удалить аккаунт</button></form><button id="cancelDeleteUser" type="button">Отмена</button>`);sheet.dataset.view='delete-account';
    sheet.querySelectorAll('[name=files]').forEach(input=>input.onchange=()=>{sheet.querySelector('#deleteFilesHint').textContent=input.value==='delete'?'Фото, видео, скрытые, корзина и обработанные версии будут удалены без возможности восстановления. Исходные папки импорта и резервные копии NAS не удаляются.':'Файлы останутся на NAS без доступа через удалённый аккаунт. Новый аккаунт с тем же логином получит пустую медиатеку.';});
    sheet.querySelector('#cancelDeleteUser').onclick=()=>own?close():editUser(user);
    sheet.querySelector('form').onsubmit=e=>{e.preventDefault();const body=Object.fromEntries(new FormData(e.target));body.id=user.id;if(body.confirmLogin!==user.login){error('Логин не совпадает.');return;}attempt(async()=>{await api(own?'/api/account/delete':'/api/admin/users/delete',body);if(own){location.reload();return;}await users();toast('Аккаунт удалён');},'Удаляем аккаунт…');};
  }
  function albumPage(){
    page('Мои альбомы',`<form id="newAlbum"><label>Название альбома<input name="name" required maxlength="80"></label><button type="submit">Создать альбом</button></form><div class="manage-albums">${albums.filter(a=>!a.shared).map(a=>`<article><strong>${esc(a.name)}</strong><small>${a.indices.length} объектов</small><button data-content-album="${a.id}">Содержимое</button><button data-share-album="${a.id}">Настроить доступ</button><button data-link-album="${a.id}">Поделиться ссылкой</button><button data-remove-album="${a.id}" class="manage-danger">Удалить альбом</button></article>`).join('')}</div><p>Удаление альбома сохраняет фотографии в медиатеке. Общие альбомы доступны получателям только для просмотра.</p>`);
    sheet.querySelector('form').onsubmit=e=>{e.preventDefault();const name=new FormData(e.target).get('name');attempt(async()=>{window.PhotoVault.apply(await api('/api/albums/action',{action:'create',name}));albumPage();});};
    sheet.querySelectorAll('[data-content-album]').forEach(button=>button.onclick=()=>contents(button.dataset.contentAlbum));
    sheet.querySelectorAll('[data-link-album]').forEach(button=>button.onclick=()=>linkCreate({kind:'album',album:button.dataset.linkAlbum,name:albums.find(a=>a.id===button.dataset.linkAlbum)?.name||''}));
    sheet.querySelectorAll('[data-share-album]').forEach(button=>button.onclick=()=>attempt(()=>sharing(button.dataset.shareAlbum)));
    sheet.querySelectorAll('[data-remove-album]').forEach(button=>button.onclick=()=>{const id=button.dataset.removeAlbum;page('Удалить альбом?','<p>Фотографии останутся в медиатеке. Общий доступ к этому альбому прекратится.</p><button id="confirmAlbumDelete" class="manage-danger">Удалить альбом</button>');sheet.querySelector('#confirmAlbumDelete').onclick=()=>attempt(async()=>{window.PhotoVault.apply(await api('/api/albums/action',{action:'delete',id}));albumPage();});});
  }
  function contents(id){
    const album=albums.find(a=>a.id===id);
    page(album.name,`<p>Выбери фотографии, которые нужно убрать из альбома. В медиатеке они останутся.</p><form><div class="manage-content-grid">${album.indices.map(i=>`<label><img src="${window.PhotoVault.preview(i)}" alt=""><input type="checkbox" name="index" value="${i}"></label>`).join('')}</div><button type="submit">Убрать выбранные из альбома</button></form>`);
    sheet.querySelector('form').onsubmit=e=>{e.preventDefault();const indices=new FormData(e.target).getAll('index').map(Number);attempt(async()=>{window.PhotoVault.apply(await api('/api/albums/action',{action:'remove',id,indices}));contents(id);});};
  }
  async function immich(){
    page('Импорт из Immich','<div class="manage-loading"><span class="manage-spinner"></span>Подключаем импорт…</div>');
    let retryIds=null;const revision=pageRevision,initial=await api('/api/import/immich');if(revision!==pageRevision)return;
    page('Импорт из Immich',`<div class="manage-intro"><div class="manage-hero-icon">${uploadIcon}</div><h3>Перенеси свою медиатеку</h3><p>NAS скопирует оригиналы, избранное и твои альбомы. Можно закрыть приложение — перенос продолжится на сервере.</p></div><div class="manage-upload-card"><strong id="immichState"></strong><p id="immichDetail" role="status" aria-live="polite"></p><button type="button" id="retryImmichIssues" class="hidden">Повторить неудачные файлы</button><progress id="immichProgress" class="hidden" max="1" value="0" aria-label="Прогресс импорта"></progress><div id="immichIssues"></div><button type="button" id="stopImmich" class="manage-danger hidden">Остановить импорт</button></div><form id="immichForm"><div class="manage-form-group"><label>Адрес Immich<input type="url" name="url" required autocomplete="off" placeholder="https://photos.example.com" value="${esc(initial.url||'')}"></label><label>API-ключ<input type="password" name="key" required minlength="8" autocomplete="off" spellcheck="false" placeholder="Ключ своего аккаунта Immich"></label></div><label class="manage-switch-row"><span>Перенести альбомы</span><input class="account-switch" role="switch" type="checkbox" name="albums" checked></label><button type="submit">Начать или повторить импорт</button></form><p class="manage-footnote">Создай API-ключ в настройках Immich с правами asset.read, asset.download, album.read и user.read. Ключ используется только на время переноса и не сохраняется. Скрытые, архивные, удалённые и чужие файлы не переносятся. Оригиналы в Immich остаются на месте.</p><p class="manage-footnote">Если импорт прервётся, введи ключ ещё раз с тем же адресом: уже перенесённые снимки и альбомы не будут созданы повторно.</p>`);sheet.dataset.view='immich';
    const update=state=>{if(sheet.dataset.view!=='immich')return;const active=['running','stopping'].includes(state.state);sheet.querySelector('#immichState').textContent=({running:state.stage||'Импортируем…',stopping:'Останавливаем…',complete:state.failed?'Завершено с ошибками':state.skipped?'Завершено с пропусками':'Импорт завершён',failed:'Импорт приостановлен',interrupted:'Можно продолжить импорт',cancelled:'Импорт остановлен'}[state.state])||'Готово к переносу';const details=[state.current,Number.isInteger(state.total)?`Обработано ${state.processed||0} из ${state.total} · осталось ${Math.max(0,state.total-(state.processed||0))}`:'',`Добавлено ${state.added||0} · уже есть ${state.reused||0} · альбомов ${state.albums||0}${state.skipped?' · пропущено '+state.skipped:''}${state.failed?' · ошибок '+state.failed:''}`].filter(Boolean);sheet.querySelector('#immichDetail').textContent=state.error||details.join('\n');const retry=sheet.querySelector('#retryImmichIssues');const retryable=(state.issues||[]).filter(item=>item.retryable&&item.id);retry.classList.toggle('hidden',active||!retryable.length);retry.onclick=()=>{retryIds=retryable.map(item=>item.id);const key=sheet.querySelector('#immichForm [name=key]');key.focus();sheet.querySelector('#immichDetail').textContent=`Введи ключ Immich, чтобы повторить файлов: ${retryIds.length}`;};const progress=sheet.querySelector('#immichProgress');progress.classList.toggle('hidden',!Number.isInteger(state.total)||!active);progress.max=Math.max(1,state.total||0);progress.value=state.processed||0;sheet.querySelector('#immichIssues').innerHTML=(state.issues||[]).length?`<details class="immich-issues"><summary>Посмотреть пропущенные и ошибки (${(state.skipped||0)+(state.failed||0)})</summary>${state.issues.map(issue=>`<div><strong>${esc(issue.name)}</strong><small>${esc(issue.reason)}</small></div>`).join('')}${(state.issues||[]).length<(state.skipped||0)+(state.failed||0)?'<p>Показаны первые 200 записей.</p>':''}<p>Чтобы повторить, введи ключ и снова запусти импорт: уже перенесённые файлы не будут дублироваться.</p></details>`:((state.skipped||0)||(state.failed||0))&&!active?'<p class="manage-footnote">Для прошлого запуска подробности не сохранились. Повтори импорт, чтобы увидеть причины.</p>':'';sheet.querySelector('#immichForm').classList.toggle('hidden',active);sheet.querySelector('#stopImmich').classList.toggle('hidden',!active);sheet.querySelector('#stopImmich').disabled=state.state==='stopping';if(active)importTimer=setTimeout(poll,2500);};
    const poll=async()=>{if(sheet.dataset.view!=='immich')return;try{const state=await api('/api/import/immich');update(state);if(!['running','stopping'].includes(state.state))await window.PhotoVault.refresh();}catch(e){if(sheet.dataset.view==='immich')error(e.message);}};
    sheet.querySelector('#immichForm').onsubmit=e=>{e.preventDefault();const body=Object.fromEntries(new FormData(e.target));body.albums=!!body.albums;if(retryIds)body.retryIds=retryIds;e.target.elements.key.value='';retryIds=null;attempt(async()=>update(await api('/api/import/immich/start',body)),'Запускаем импорт…');};
    sheet.querySelector('#stopImmich').onclick=()=>attempt(async()=>{clearTimeout(importTimer);update(await api('/api/import/immich/stop',{}));},'Останавливаем импорт…');update(initial);
  }
  function removeProtection(passkeyOnly=false){
    page(passkeyOnly?'Удалить ключ доступа?':'Отключить защиту?',`<p class="manage-footnote">${passkeyOnly?'Face ID будет отключён. Код-пароль останется.':'«Скрытые» и «Удалены недавно» будут открываться без кода-пароля и Face ID.'}</p><form><div class="manage-form-group"><label>Пароль аккаунта<input name="password" type="password" autocomplete="current-password" required></label></div><button class="manage-danger" type="submit">${passkeyOnly?'Удалить ключ':'Отключить защиту'}</button></form>`);
    sheet.querySelector('form').onsubmit=e=>{e.preventDefault();const body=Object.fromEntries(new FormData(e.target));attempt(async()=>{window.PhotoVault.apply(await api(passkeyOnly?'/api/vault/passkey/remove':'/api/vault/disable',body));busy=false;await close();toast(passkeyOnly?'Ключ доступа удалён':'Защита альбомов отключена');});};
  }
  function password(){
    page('Сменить пароль','<p class="manage-footnote">Используй надёжный пароль от 10 символов.</p><form><div class="manage-form-group"><label>Текущий пароль<input name="oldPassword" type="password" autocomplete="current-password" required></label><label>Новый пароль<input name="password" type="password" autocomplete="new-password" minlength="10" maxlength="256" required></label><label>Повтори новый пароль<input name="confirm" type="password" autocomplete="new-password" minlength="10" maxlength="256" required></label></div><button type="submit">Сохранить пароль</button></form><p>Сеансы на других устройствах будут завершены.</p>');
    sheet.querySelector('form').onsubmit=e=>{e.preventDefault();const body=Object.fromEntries(new FormData(e.target));if(body.password!==body.confirm){error('Пароли не совпадают.');return;}attempt(async()=>{await api('/api/account/password',body);location.reload();});};
  }
  async function sharing(id){
    const data=await api('/api/albums/people'),album=albums.find(a=>a.id===id);
    const grant=uid=>data.grants.find(g=>g.album_id===id&&g.user_id===uid);
    const member=user=>{const g=grant(user.id);return `<div class="manage-member"><span class="manage-member-name">${esc(user.name)} · ${esc(user.login)}</span><select name="role:${user.id}" aria-label="Права: ${esc(user.name)}">${Object.entries(roleNames).map(([r,t])=>`<option value="${r}" ${(g?.role||'viewer')===r?'selected':''}>${t}</option>`).join('')}</select><input class="account-switch" role="switch" type="checkbox" name="user" value="${user.id}" aria-label="Доступ: ${esc(user.name)}" ${g?'checked':''}></div>`;};
    page('Доступ к альбому',`<p>${esc(album.name)}. Участники видят только фотографии этого альбома. Скрытые и удалённые файлы не передаются.</p><form>${data.users.map(member).join('')||'<p>Других пользователей пока нет.</p>'}<p class="manage-footnote"><b>Зритель</b> — смотрит и скачивает. <b>Участник</b> — ещё добавляет свои фото и видео (они займут твоё место) и убирает только свои. <b>Редактор</b> — ещё убирает любые файлы, меняет название и обложку альбома.</p><button type="submit">Сохранить доступ</button></form>`);
    sheet.querySelector('form').onsubmit=e=>{e.preventDefault();const f=new FormData(e.target),members=f.getAll('user').map(user=>({user,role:f.get('role:'+user)||'viewer'}));attempt(async()=>{await api('/api/albums/share',{id,members});busy=false;await close();toast('Доступ обновлён');});};
  }
  // ---- album actions (long-press menu) -----------------------------------------
  function albumMenu(id){
    const a=albums.find(x=>x.id===id);if(!a)return null;
    return {name:a.name,count:a.indices.length,shared:!!a.shared,role:a.role||'owner',ownerName:a.ownerName||''};
  }
  function newAlbumPage(){
    page('Новый альбом','<form><div class="manage-form-group"><label>Название<input name="name" required maxlength="80" placeholder="Например, Отпуск" autocomplete="off"></label></div><button type="submit">Создать альбом</button></form>');
    const form=sheet.querySelector('form');form.elements.name.focus();
    form.onsubmit=e=>{e.preventDefault();const name=new FormData(form).get('name');attempt(async()=>{window.PhotoVault.apply(await api('/api/albums/action',{action:'create',name}));busy=false;await close();toast('Альбом создан');});};
  }
  function removeAlbumPage(id){
    const a=albums.find(x=>x.id===id&&!x.shared);if(!a)return;
    page('Удалить альбом?',`<p class="manage-footnote">Альбом «${esc(a.name)}» будет удалён. Фотографии останутся в медиатеке. Доступ для пользователей и ссылки на этот альбом перестанут работать.</p><button id="confirmAlbumDelete" class="manage-danger">Удалить альбом</button>`);
    sheet.querySelector('#confirmAlbumDelete').onclick=()=>attempt(async()=>{window.PhotoVault.apply(await api('/api/albums/action',{action:'delete',id}));busy=false;await close();toast('Альбом удалён');});
  }
  function albumAction(id,action){
    const a=albums.find(x=>x.id===id);if(!a)return;
    if(action==='album-link')linkCreate({kind:'album',album:a.id,name:a.name});
    else if(action==='album-access')sharing(id).catch(e=>toast(e.message,true));
    else if(action==='album-delete')removeAlbumPage(id);
    else if(action.startsWith('shared-'))sharedAction('album:'+id,action.slice(7));
  }
  // ---- shared album roles -------------------------------------------------
  const roleNames={viewer:'Зритель',contributor:'Участник',editor:'Редактор'};
  const sharedAlbum=name=>albums.find(a=>a.shared&&'album:'+a.id===name);
  const sharedOf=index=>albums.find(a=>a.shared&&a.indices.includes(index));
  const sharedCall=async(album,body)=>{await api('/api/albums/shared',{owner:album.owner,album:album.albumId,...body});await window.PhotoVault.refresh();};
  function sharedRows(name){
    const a=sharedAlbum(name);if(!a)return [];const rows=[];
    if(a.role!=='viewer')rows.push(['shared-add','Добавить фото и видео']);
    if(a.role==='editor')rows.push(['shared-rename','Переименовать альбом']);
    rows.push(['shared-leave','Покинуть альбом']);return rows;
  }
  function sharedRights(indices){
    const owners=[...new Set(indices.map(i=>sharedOf(i)).filter(Boolean))];if(owners.length!==1)return {role:'viewer',remove:false};
    const a=owners[0];return {role:a.role,remove:a.role==='editor'||(a.role==='contributor'&&indices.every(i=>a.mineIndices?.includes(i)))};
  }
  function removeShared(indices){
    const a=indices.map(sharedOf).find(Boolean);if(!a)return;
    if(!confirm('Убрать выбранные файлы из общего альбома? В библиотеке владельца они останутся.'))return;
    page('Убираем…','<div class="manage-loading"><span class="manage-spinner"></span>Обновляем альбом…</div>');
    sharedCall(a,{action:'remove',indices}).then(()=>{busy=false;close();toast('Убрано из альбома');}).catch(e=>{busy=false;toast(e.message,true);close();});
  }
  function sharedAction(name,action){
    const a=sharedAlbum(name);if(!a)return;
    if(action==='add'){
      page('Добавить в «'+a.name+'»',`<p class="manage-footnote">Файлы сохранятся в медиатеке владельца (${esc(a.ownerName)}) и займут его место. Убрать из альбома можно только свои файлы${a.role==='editor'?', а редактор убирает любые':''}.</p><form><label class="manage-file-picker">Выбрать фото и видео<input name="file" type="file" accept="image/*,video/*" multiple required></label><button type="submit">Загрузить</button></form>`);
      sheet.querySelector('form').onsubmit=e=>{e.preventDefault();const files=[...e.target.elements.file.files];if(!files.length)return;
        attempt(async()=>{let done=0;const failed=[],label=sheet.querySelector('.manage-pending span:last-child');
          for(const file of files){label.textContent='Загружаем '+(done+1)+' из '+files.length+'…';
            try{const headers=await window.PhotoAccount.headers();const r=await fetch('/api/assets/upload',{method:'POST',credentials:'same-origin',headers:{...headers,'Content-Type':'application/octet-stream','X-File-Name':encodeURIComponent(file.name||'file'),'X-Share-Album':a.owner+':'+a.albumId},body:file});const d=await r.json().catch(()=>({}));if(!r.ok)throw new Error(d.error||'Не удалось загрузить '+file.name);}catch(err){failed.push(err.message);}
            done++;}
          await window.PhotoVault.refresh();
          if(failed.length){error(failed.length+' из '+files.length+' не загружено: '+failed[0]);return;}
          busy=false;await close();toast('Добавлено файлов: '+files.length);},'Загружаем…');};
    }else if(action==='rename'){
      page('Переименовать альбом',`<form><div class="manage-form-group"><label>Название<input name="name" required maxlength="80" value="${esc(a.name)}"></label></div><button type="submit">Сохранить</button></form>`);
      sheet.querySelector('form').onsubmit=e=>{e.preventDefault();const value=new FormData(e.target).get('name');attempt(async()=>{await sharedCall(a,{action:'rename',name:value});busy=false;await close();toast('Название обновлено');});};
    }else if(action==='leave'){
      if(!confirm('Покинуть альбом «'+a.name+'»? Доступ можно вернуть только по приглашению владельца.'))return;
      page('Выходим…','<div class="manage-loading"><span class="manage-spinner"></span>Секунду…</div>');
      sharedCall(a,{action:'leave'}).then(()=>{busy=false;close();toast('Вы покинули альбом');}).catch(e=>{busy=false;toast(e.message,true);close();});
    }
  }
  // ---- public links -------------------------------------------------------
  const linkModes={forever:'Бессрочная',timed:'На время',once:'Разовая'};
  const linkStates={active:'Действует',expired:'Истекла',used:'Использована',revoked:'Отозвана'};
  const ttlOptions=[[3600,'1 час'],[86400,'1 день'],[7*86400,'7 дней'],[30*86400,'30 дней'],[365*86400,'1 год']];
  const linkWhen=value=>new Date(value*1000).toLocaleString('ru-RU',{day:'numeric',month:'short',hour:'2-digit',minute:'2-digit'});
  const linkUrl=link=>location.origin+link.url;
  async function copyLink(text){
    try{await navigator.clipboard.writeText(text);}catch{const area=document.createElement('textarea');area.value=text;area.style.cssText='position:fixed;opacity:0';document.body.append(area);area.select();let ok=false;try{ok=document.execCommand('copy');}catch{}area.remove();if(!ok)throw new Error('Не получилось скопировать. Выдели ссылку и скопируй вручную.');}
    toast('Ссылка скопирована');
  }
  function linkSummary(link){
    const parts=[linkModes[link.mode]];
    if(link.mode==='timed'&&link.expires)parts[0]=(link.state==='expired'?'Истекла ':'До ')+linkWhen(link.expires);
    if(link.password)parts.push('пароль');if(link.download)parts.push('скачивание');
    return parts.join(' · ');
  }
  async function linksPage(){
    page('Ссылки для доступа','<div class="manage-loading"><span class="manage-spinner"></span>Загружаем ссылки…</div>');
    const revision=pageRevision,data=await api('/api/links');if(revision!==pageRevision)return;
    const rows=data.links.map(link=>`<button type="button" class="manage-person" data-link="${esc(link.id)}"><span class="manage-person-body"><span class="manage-person-heading"><strong>${esc(link.title)}</strong><em class="${link.state==='active'?'':'is-disabled'}">${linkStates[link.state]}</em></span><small>${esc(linkSummary(link))} · открытий: ${link.views}</small></span><span aria-hidden="true">›</span></button>`).join('');
    page('Ссылки для доступа',`<p class="manage-footnote">Любой, у кого есть ссылка, сможет посмотреть выбранные фото, видео или альбом без входа в аккаунт. Ссылку можно отозвать в любой момент.</p>${rows?`<div class="manage-group manage-users">${rows}</div>`:'<p class="manage-footnote">Ссылок пока нет. Открой фото, видео или альбом и выбери «Поделиться ссылкой».</p>'}`);
    sheet.querySelectorAll('[data-link]').forEach(button=>button.onclick=()=>attempt(async()=>linkDetail(data.links.find(l=>l.id===button.dataset.link),linksPage)));
  }
  function linkCreate(target){
    const n=target.indices?.length||0,word=n%10===1&&n%100!==11?'файл':n%10>1&&n%10<5&&(n%100<10||n%100>20)?'файла':'файлов';
    const title=target.kind==='album'?`Ссылка на альбом «${target.name}»`:n===1?'Ссылка на файл':`Ссылка на ${n} ${word}`;
    page(title,`<form id="linkForm"><p class="manage-section-caption">СРОК ДЕЙСТВИЯ</p><div class="manage-form-group manage-delete-options"><label><input type="radio" name="mode" value="forever" checked> Бессрочная</label><label><input type="radio" name="mode" value="timed"> На время<select name="ttl" aria-label="Срок">${ttlOptions.map(([s,t],i)=>`<option value="${s}" ${i===2?'selected':''}>${t}</option>`).join('')}</select></label><label><input type="radio" name="mode" value="once"> Разовая — откроется только на первом устройстве</label></div><p class="manage-section-caption">ЗАЩИТА</p><div class="manage-form-group"><label>Пароль (необязательно)<input name="password" type="password" autocomplete="new-password" minlength="4" maxlength="256" placeholder="Без пароля"></label></div><div class="manage-switch-stack"><label class="manage-switch-row"><span>Разрешить скачивать оригиналы</span><input class="account-switch" role="switch" type="checkbox" name="download"></label></div><p class="manage-footnote">Ссылка откроется по тому же адресу, по которому ты зашёл(ла) сейчас. Чтобы её могли открыть из интернета, открой Lumi по внешнему HTTPS-адресу. Скрытые и удалённые файлы по ссылке не передаются.</p><button type="submit">Создать ссылку</button></form>`);
    const form=sheet.querySelector('#linkForm'),select=form.elements.ttl;select.style.cssText='width:auto;margin-left:auto;padding:6px 8px';
    select.onfocus=()=>{form.elements.mode.value='timed';};
    form.onsubmit=e=>{e.preventDefault();const f=new FormData(form),body={kind:target.kind,mode:f.get('mode'),password:f.get('password')||'',download:f.get('download')==='on'};
      if(target.kind==='album')body.album=target.album;else body.indices=target.indices;if(body.mode==='timed')body.ttl=Number(f.get('ttl'));
      attempt(async()=>{const {link}=await api('/api/links/create',body);await linkDetail(link,close);},'Создаём ссылку…');};
  }
  async function linkDetail(link,back){
    const url=linkUrl(link),active=link.state==='active';
    page(link.title,`<p class="manage-section-caption">ССЫЛКА</p><div class="manage-form-group"><label>${esc(linkStates[link.state])} · ${esc(linkSummary(link))}<input id="linkUrl" readonly value="${esc(url)}" aria-label="Адрес ссылки"></label></div><div class="manage-group manage-delete-options">${active?'<button type="button" id="linkCopy" style="width:100%;border-radius:0;background:transparent">Скопировать ссылку</button>':''}${active&&navigator.share?'<button type="button" id="linkShare" style="width:100%;border-radius:0;background:transparent">Отправить…</button>':''}</div><p class="manage-footnote">Открытий: ${link.views}${link.last?' · последнее '+esc(linkWhen(link.last)):''}.${link.mode==='once'&&link.state==='used'?' Разовая ссылка уже открыта на одном устройстве.':''}</p>${active?`<p class="manage-section-caption">НАСТРОЙКИ</p><form id="linkEdit"><div class="manage-form-group"><label>${link.password?'Новый пароль (оставь пустым, чтобы не менять)':'Пароль'}<input name="password" type="password" autocomplete="new-password" minlength="4" maxlength="256" placeholder="${link.password?'••••••':'Без пароля'}"></label></div><div class="manage-switch-stack"><label class="manage-switch-row"><span>Разрешить скачивать оригиналы</span><input class="account-switch" role="switch" type="checkbox" name="download" ${link.download?'checked':''}></label>${link.password?'<label class="manage-switch-row"><span>Убрать пароль</span><input class="account-switch" role="switch" type="checkbox" name="removePassword"></label>':''}</div>${link.mode!=='once'?`<p class="manage-section-caption">ПРОДЛИТЬ</p><div class="manage-form-group"><label>Новый срок от сейчас<select name="ttl" style="padding:10px;border-radius:12px;background:#8881;color:inherit;border:1px solid #8884;font-size:16px"><option value="">Не менять</option>${ttlOptions.map(([s,t])=>`<option value="${s}">${t}</option>`).join('')}</select></label></div>`:''}<button type="submit">Сохранить</button></form>`:''}<div style="height:12px"></div>${active?'<button type="button" id="linkRevoke" class="manage-danger">Отозвать ссылку</button>':'<button type="button" id="linkDelete" class="manage-danger">Удалить из списка</button>'}<button type="button" id="linkBack" style="margin-top:10px;width:100%">Все ссылки</button>`);
    const input=sheet.querySelector('#linkUrl');input.onfocus=()=>input.select();
    sheet.querySelector('#linkCopy')?.addEventListener('click',()=>copyLink(url).catch(e=>error(e.message)));
    sheet.querySelector('#linkShare')?.addEventListener('click',()=>navigator.share({title:link.title,url}).catch(()=>{}));
    sheet.querySelector('#linkBack').onclick=()=>attempt(async()=>linksPage());
    const edit=sheet.querySelector('#linkEdit');
    if(edit)edit.onsubmit=e=>{e.preventDefault();const f=new FormData(edit),body={id:link.id,download:f.get('download')==='on'};
      if(f.get('removePassword')==='on')body.password='';else if(f.get('password'))body.password=f.get('password');
      if(f.get('ttl'))body.ttl=Number(f.get('ttl'));
      attempt(async()=>{const {link:updated}=await api('/api/links/update',body);toast('Настройки ссылки сохранены');await linkDetail(updated,back);});};
    sheet.querySelector('#linkRevoke')?.addEventListener('click',()=>{if(!confirm('Отозвать ссылку? По ней больше нельзя будет открыть файлы.'))return;attempt(async()=>{await api('/api/links/update',{id:link.id,revoke:true});toast('Ссылка отозвана');await linksPage();});});
    sheet.querySelector('#linkDelete')?.addEventListener('click',()=>attempt(async()=>{await api('/api/links/delete',{id:link.id});await linksPage();}));
  }
  function pickAlbum(indices){
    page('Добавить в альбом',albums.filter(a=>!a.shared).map(a=>`<button class="manage-album-choice" data-pick="${a.id}">${esc(a.name)}</button>`).join('')+'<button id="pickCreate">Создать альбом</button>');
    sheet.querySelectorAll('[data-pick]').forEach(button=>button.onclick=()=>attempt(async()=>{window.PhotoVault.apply(await api('/api/albums/action',{action:'add',id:button.dataset.pick,indices}));busy=false;close();toast('Добавлено в альбом');}));
    sheet.querySelector('#pickCreate').onclick=()=>{page('Новый альбом','<form><label>Название<input name="name" required maxlength="80"></label><button type="submit">Создать и добавить фотографии</button></form>');sheet.querySelector('form').onsubmit=e=>{e.preventDefault();const name=new FormData(e.target).get('name');attempt(async()=>{const data=await api('/api/albums/action',{action:'create',name});const created=data.albums.find(a=>a.name===name.trim()&&!a.shared);window.PhotoVault.apply(await api('/api/albums/action',{action:'add',id:created.id,indices}));busy=false;close();toast('Добавлено в альбом');});};};
  }
  async function devices(){
    const data=await api('/api/account/sessions');
    const date=value=>value?new Date(value*1000).toLocaleString('ru-RU',{day:'numeric',month:'short',hour:'2-digit',minute:'2-digit'}):'Дата неизвестна';
    page('Устройства',`<p class="manage-footnote">Здесь показаны входы в твой аккаунт. Тип устройства определяется при входе.</p><div class="manage-group">${data.sessions.map(item=>`<div class="device-row"><span><strong>${esc(item.device)}${item.current?' · Это устройство':''}</strong><small>${item.seen?'Последняя активность: '+esc(date(item.seen)):'Активность неизвестна'}</small></span>${item.current?'':`<button type="button" data-revoke="${esc(item.id)}">Выйти</button>`}</div>`).join('')}</div><div class="device-actions"><button type="button" id="pairCamera">Войти на устройстве по QR</button><button type="button" class="manage-danger" id="revokeOthers">Выйти на остальных устройствах</button></div>`);sheet.dataset.view='devices';
    sheet.querySelectorAll('[data-revoke]').forEach(button=>button.onclick=()=>{if(!confirm('Завершить вход на этом устройстве?'))return;attempt(async()=>{await api('/api/account/sessions/revoke',{id:button.dataset.revoke});await devices();});});
    sheet.querySelector('#revokeOthers').onclick=()=>{if(!confirm('Выйти на всех остальных устройствах?'))return;attempt(async()=>{await api('/api/account/sessions/revoke',{others:true});await devices();});};
    sheet.querySelector('#pairCamera').onclick=scanPair;
  }
  async function scanPair(){
    page('Вход по QR',`<p class="manage-footnote">Открой QR-код на телевизоре и наведи на него камеру. Затем сравни код на обоих экранах.</p><video id="pairVideo" autoplay playsinline muted></video><p id="pairStatus" role="status">Запускаем камеру…</p><form id="pairManual"><label>Или вставь содержимое QR-кода<input name="qr" autocomplete="off" placeholder="mira-photos://pair?…" required></label><button type="submit">Продолжить</button></form><div class="device-actions"><button type="button" id="pairRetry">Запустить камеру снова</button><button type="button" id="pairBack">Назад к устройствам</button></div>`);sheet.dataset.view='pair-scan';const scanRevision=pageRevision;sheet.querySelector('#pairBack').onclick=devices;sheet.querySelector('#pairRetry').onclick=scanPair;
    const process=async raw=>{try{const text=typeof raw==='string'?raw.trim():'';if(!text)throw Error('QR-код пустой. Запусти вход по QR на телевизоре и попробуй ещё раз.');let u;try{u=new URL(text);}catch{throw Error('Не удалось прочитать код входа. Запусти вход по QR на телевизоре.');}if(u.protocol!=='mira-photos:'||u.hostname!=='pair')throw Error('Это не код входа. Нажми «Войти по QR» на телевизоре и наведи камеру на новый код.');let server;try{server=new URL(u.searchParams.get('server'));}catch{throw Error('В QR-коде неверный адрес сервера. Обнови код на телевизоре.');}if(!['http:','https:'].includes(server.protocol)||server.username||server.password||server.pathname!=='/'||server.search||server.hash)throw Error('В QR-коде неверный адрес сервера. Обнови код на телевизоре.');if(!u.searchParams.get('id')||!u.searchParams.get('secret'))throw Error('Неполный код входа. Обнови QR на телевизоре.');const payload={id:u.searchParams.get('id'),secret:u.searchParams.get('secret')};let info;try{info=await api('/api/tv/pair/inspect',payload);}catch(error){if(error.status===404)throw Error('Код не найден на этом сервере или уже истёк. Запусти вход на телевизоре заново.');throw error;}stopCamera();page('Подтверди вход',`<p class="manage-footnote">Устройство: <strong>${esc(info.device)}</strong></p><p class="pair-confirm-code">${esc(info.code)}</p><p class="manage-footnote">Сравни этот код с кодом на экране устройства. Подтверждай вход, только если они совпадают.</p><div class="device-actions"><button id="pairApprove" type="button">Коды совпадают — разрешить вход</button><button id="pairCancel" type="button">Отмена</button></div>`);sheet.querySelector('#pairCancel').onclick=devices;sheet.querySelector('#pairApprove').onclick=()=>attempt(async()=>{await api('/api/tv/pair/approve',{...payload,code:info.code});await devices();toast('Вход на устройстве разрешён');});}catch(e){const status=sheet.querySelector('#pairStatus');if(status)status.textContent=e.message||'Не удалось прочитать QR-код.';}};
    sheet.querySelector('#pairManual').onsubmit=e=>{e.preventDefault();process(new FormData(e.target).get('qr'));};
    try{
      if(!navigator.mediaDevices?.getUserMedia)throw Error('Камера недоступна. Вставь содержимое QR-кода вручную.');
      if(!window.jsQR)await new Promise((resolve,reject)=>{const script=document.createElement('script');script.src='jsQR.js?v=98';script.onload=resolve;script.onerror=reject;document.body.append(script);});
      if(sheet.dataset.view!=='pair-scan'||pageRevision!==scanRevision)return;
      const stream=await navigator.mediaDevices.getUserMedia({video:{facingMode:{ideal:'environment'}},audio:false});if(sheet.dataset.view!=='pair-scan'||pageRevision!==scanRevision){stream.getTracks().forEach(t=>t.stop());return;}cameraStream=stream;const video=sheet.querySelector('#pairVideo');video.srcObject=stream;await video.play();sheet.querySelector('#pairStatus').textContent='Наведите камеру на QR-код';const canvas=document.createElement('canvas'),ctx=canvas.getContext('2d',{willReadFrequently:true});
      const tick=()=>{if(!cameraStream||sheet.dataset.view!=='pair-scan')return;if(video.videoWidth){canvas.width=video.videoWidth;canvas.height=video.videoHeight;ctx.drawImage(video,0,0);const pixels=ctx.getImageData(0,0,canvas.width,canvas.height),found=window.jsQR(pixels.data,canvas.width,canvas.height);if(found?.data?.trim()){stopCamera();process(found.data);return;}}scanFrame=requestAnimationFrame(tick);};scanFrame=requestAnimationFrame(tick);
    }catch(e){if(sheet.dataset.view==='pair-scan')sheet.querySelector('#pairStatus').textContent='Не удалось открыть камеру. Разреши доступ или вставь содержимое QR-кода.';}
  }
  document.addEventListener('visibilitychange',()=>{if(document.hidden)stopCamera();});
  async function open(which){try{if(which==='devices'){await devices();return;}if(which==='metrics'||which==='updates'){window.PhotoSystem.open(which);return;}if(which==='users')await users();else if(which==='upload')upload();else if(which==='password')password();else if(which==='protection-disable')removeProtection();else if(which==='passkey-remove')removeProtection(true);else if(which==='delete-account')await deleteUser(window.PHOTO_ACCOUNT,true);else if(which==='immich')await immich();else if(which==='links')await linksPage();else albumPage();}catch(e){toast(e.message);}}
  function viewerRights(index){const shared=window.PhotoVault.state(index)==='shared';for(const id of ['favorite','trash','edit'])document.querySelector('#'+id).disabled=shared;}
  function uploadAlbumCover(name){
    const album=albums.find(a=>'album:'+a.id===name&&!a.shared);if(!album&&name!=='Избранное')return;
    page('Обложка альбома',`<p class="manage-footnote">Выбери фотографию на телефоне. Она добавится в медиатеку${album?' и в этот альбом':''} и станет его обложкой.</p><form id="albumCoverUpload"><label class="manage-file-picker">Выбрать фото<input name="file" type="file" accept="image/*" required></label><button type="submit">Загрузить и установить</button></form>`);
    sheet.querySelector('form').onsubmit=e=>{e.preventDefault();const file=e.target.elements.file.files[0];if(!file)return;attempt(async()=>{const headers=await window.PhotoAccount.headers();const result=await fetch('/api/assets/upload',{method:'POST',headers:{...headers,'Content-Type':'application/octet-stream','X-File-Name':encodeURIComponent(file.name||'cover.jpg')},body:file,credentials:'same-origin'});const data=await result.json();if(!result.ok)throw Error(data.error||'Не удалось загрузить фото.');if(album)await api('/api/albums/action',{action:'add',id:album.id,indices:[data.id]});else await api('/api/assets/favorite',{indices:[data.id],value:true});await api('/api/albums/action',album?{action:'cover',id:album.id,index:data.id}:{action:'system-cover',name:'Избранное',index:data.id});await window.PhotoVault.refresh();await close(true);if(screen==='collectionScreen'&&collectionName===name)openCollection(name);toast('Обложка обновлена');},'Загружаем фото…');};
  }
  function coverAlbum(index){if(screen==='collectionScreen'&&collectionName==='Избранное'&&getCollectionItems(collectionName).includes(index)&&window.PhotoVault.state(index)==='public')return {system:true,name:collectionName};return screen==='collectionScreen'?albums.find(album=>'album:'+album.id===collectionName&&!album.shared&&album.indices.includes(index)&&window.PhotoVault.state(index)==='public'):null;}
  async function setCover(index){const album=coverAlbum(index);if(!album)throw new Error('Обложку можно выбрать внутри своего альбома.');window.PhotoVault.apply(await api('/api/albums/action',album.system?{action:'system-cover',name:album.name,index}:{action:'cover',id:album.id,index}));toast('Обложка альбома обновлена');}
  window.PhotoManage={albumMenu,albumAction,newAlbumPage,sharedRows,sharedRights,removeShared,sharedAction,shareLink:indices=>linkCreate({kind:'assets',indices:[...new Set(indices)]}),albumLink:id=>{const a=albums.find(x=>x.id===id&&!x.shared);if(a)linkCreate({kind:'album',album:a.id,name:a.name});},uploadAlbumCover,canUploadAlbumCover:name=>name==='Избранное'||albums.some(a=>'album:'+a.id===name&&!a.shared),coverIndex:name=>albums.find(a=>'album:'+a.id===name)?.cover,open,pickAlbum,updateAlbums,albumItems,albumTitle,viewerRights,canSetCover:index=>!!coverAlbum(index),setCover};
  const addHome=document.createElement('button');addHome.id='libraryUploadHome';addHome.className='library-add-home';addHome.textContent='Добавить фото и видео';addHome.onclick=()=>open('upload');document.querySelector('#library').append(addHome);
  const empty=()=>addHome.classList.toggle('hidden',getVisibleLibraryItems().length>0);
  document.querySelector('#libraryUploadButton').onclick=()=>open('upload');
  document.addEventListener('vault-state-change',empty);empty();
  renderCards();
})();
