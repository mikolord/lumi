const assert=require('node:assert/strict');
const fs=require('node:fs');
const {File}=require('node:buffer');
const {JSDOM}=require('jsdom');
(async()=>{
 const dom=new JSDOM('<html data-theme="dark"><body style="background:white"><div class="account-storage"></div><button id="libraryUploadButton"><span class="upload-tab-symbol"></span></button></body></html>',{url:'https://photos.example',runScripts:'outside-only',pretendToBeVisual:true});
 const w=dom.window,calls=[],forwarded=[];let rejectChunk=false;
 w.File=File;w.PhotoManage={open:(...args)=>forwarded.push(args)};
 w.LumiAndroidBridge={postMessage(raw){const message=JSON.parse(raw);calls.push(message);let reply={id:message.id};if(message.op==='export-begin')reply.token='fixture';if(message.op==='export-chunk'&&rejectChunk)reply.error='Full storage';queueMicrotask(()=>w.LumiAndroidBridge.onmessage?.({data:JSON.stringify(reply)}));}};
 try{
  w.eval(fs.readFileSync(require('node:path').join(__dirname,'../app/src/main/assets/mobile-native.js'),'utf8'));
  w.LumiNative = {syncProgress:()=>{}}; // the website loads its own bridge after Android injection
  assert.equal(w.document.querySelectorAll('[data-lumi-native-settings]').length,1);
  w.PhotoManage.open('devices');assert.deepEqual(forwarded,[['devices']]);w.PhotoManage.open('upload');
  assert(calls.some(x=>x.op==='queue'));assert.equal(forwarded.length,1);
  const dock=w.document.getElementById('libraryUploadButton');
  assert.equal(dock.dataset.androidSync,'idle');
  assert.equal(calls.find(c=>c.op==='theme').light,false);
  const previouslyOpened=calls.filter(c=>c.op==='queue').length;
  dock.querySelector('svg').dispatchEvent(new w.MouseEvent('click',{bubbles:true,cancelable:true}));
  assert.equal(calls.filter(c=>c.op==='queue').length,previouslyOpened+1);
  assert(!calls.some(c=>c.op==='sync-toggle'));
  w.__lumiAndroidSync(0,false);
  assert.equal(dock.dataset.androidSync,'running');
  w.__lumiAndroidSync(42,true);
  assert.equal(dock.dataset.androidSync,'paused');
  assert.match(dock.getAttribute('aria-label'), /на паузе · 42%/);
  assert.equal(dock.querySelector('.android-arc').getAttribute('stroke-dashoffset'),'58');
  w.__lumiAndroidSync(-1,false);
  assert.equal(dock.dataset.androidSync,'idle');
  assert.equal(dock.querySelectorAll('.android-ring').length,1);
  w.document.documentElement.dataset.theme='light';
  await new Promise(resolve=>w.requestAnimationFrame(()=>w.requestAnimationFrame(resolve)));
  assert.equal(calls.filter(c=>c.op==='theme').at(-1).light,true);
  const bytes=Buffer.alloc(120000,121);await w.navigator.share({files:[new File([bytes],'photo.jpg',{type:'image/jpeg'})]});
  const chunks=calls.filter(x=>x.op==='export-chunk');assert.deepEqual(chunks.map(x=>x.offset),[0,49152,98304]);assert.deepEqual(Buffer.concat(chunks.map(x=>Buffer.from(x.bytes,'base64'))),bytes);
  assert(calls.some(x=>x.op==='export-share'));
  rejectChunk=true;await assert.rejects(()=>w.navigator.share({files:[new File([bytes],'failure.jpg')]}),/Full storage/);
  assert(calls.some(x=>x.op==='export-abort'));
  assert.equal(w.navigator.canShare({files:[]}),false);
  console.log('Mobile bridge: dock, sync progress, theme, native upload routing, profile insertion, streamed sharing and error cleanup passed');
 }finally{dom.window.close()}
})().catch(e=>{console.error(e);process.exitCode=1});
