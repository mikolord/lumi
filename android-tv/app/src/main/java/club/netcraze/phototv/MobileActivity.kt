package club.netcraze.phototv

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.*
import android.view.*
import android.webkit.*
import android.widget.*
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.util.concurrent.Executors

/** Mobile uses Lumi's full touch UI plus native Android I/O and durable background work. */
class MobileActivity : Activity() {
    private lateinit var root: android.widget.FrameLayout
    private lateinit var web: WebView
    private lateinit var loading: ProgressBar
    private lateinit var fallback: Button
    private lateinit var auth: MobileAccountStore
    private lateinit var thumbnails: MobileThumbnails
    private var gridScript: androidx.webkit.ScriptHandler? = null
    private lateinit var exports: MobileExport
    private val io=Executors.newSingleThreadExecutor()
    private val main=Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("lumi_mobile",MODE_PRIVATE) }
    private var origin=""
    private var pendingChooser:ValueCallback<Array<Uri>>?=null
    private var permissionRequest:PermissionRequest?=null
    private var fullscreen:View?=null
    private var fullscreenCallback:WebChromeClient.CustomViewCallback?=null
    private var queueSheet: MobileTransferSheet? = null
    private var lastFinished=-1
    private var syncBusy=false
    private var lastValidated=0L
    private var lastFingerprint=""
    private var pickerAuth=""
    private var chooserAuth=""
    private var chooserOrigin=""
    private var autoInclude=false
    private var autoAuth = ""
    private var observed=false
    private var clearWebHistory=false
    private var rendererDead=false
    private val observer=object:android.database.ContentObserver(main){override fun onChange(selfChange:Boolean){main.removeCallbacks(mediaChanged);main.postDelayed(mediaChanged,5000)}}
    private val mediaChanged=Runnable { if(prefs.getBoolean("auto",false))MobileUploads.enqueue(this) }
    private val poll=object:Runnable{override fun run(){if(isDestroyed)return;synchronizeAccount();refreshQueue();main.postDelayed(this,3000)}}
    override fun onCreate(state:Bundle?) {
        // WebView derives prefers-color-scheme from the Activity theme at creation.
        // Lumi's own explicit theme still takes precedence inside the page.
        if (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES) {
            setTheme(R.style.Theme_Lumi_Mobile_Dark)
        }
        super.onCreate(state)
        pickerAuth=state?.getString("picker_auth").orEmpty()
        auth=MobileAccountStore(this);thumbnails=(application as App).mobileThumbnails;exports=MobileExport(this)
        root=FrameLayout(this).apply{setBackgroundColor(Color.BLACK)}
        web=WebView(this);root.addView(web,FrameLayout.LayoutParams(-1,-1))
        loading=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal)
        root.addView(loading,FrameLayout.LayoutParams(-1,dp(3),Gravity.TOP))
        fallback=Button(this).apply{text="⋯";textSize=24f;setTextColor(Color.WHITE);background=android.graphics.drawable.GradientDrawable().apply{setColor(0xaa303036.toInt());cornerRadius=dp(24).toFloat()};contentDescription="Настройки Android-приложения";setOnClickListener{showAppSettings()}}
        root.addView(fallback,FrameLayout.LayoutParams(dp(48),dp(48),Gravity.TOP or Gravity.END).apply{topMargin=dp(10);marginEnd=dp(12)})
        setContentView(root)
        with(web.settings){javaScriptEnabled=true;domStorageEnabled=true;allowFileAccess=false;allowContentAccess=true
            @Suppress("DEPRECATION") setAllowFileAccessFromFileURLs(false)
            @Suppress("DEPRECATION") setAllowUniversalAccessFromFileURLs(false)
            mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW;mediaPlaybackRequiresUserGesture=true;setSupportMultipleWindows(false)
            builtInZoomControls=false;displayZoomControls=false;useWideViewPort=true;loadWithOverviewMode=true
            userAgentString=userAgentString+" LumiAndroid/"+BuildConfig.VERSION_NAME
        }
        CookieManager.getInstance().setAcceptCookie(true);CookieManager.getInstance().setAcceptThirdPartyCookies(web,false)
        web.webViewClient=object:WebViewClient(){
            override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest):Boolean {
                if(!request.isForMainFrame)return !MobilePolicy.sameOrigin(origin,request.url.toString())
                if(MobilePolicy.sameOrigin(origin,request.url.toString()))return false
                if(request.hasGesture()&&request.url.scheme in setOf("https","http","mailto"))try{startActivity(Intent(Intent.ACTION_VIEW,request.url))}catch(_:Exception){}
                return true
            }
            override fun onPageStarted(view:WebView,url:String,icon:android.graphics.Bitmap?){loading.visibility=View.VISIBLE;fallback.visibility=View.VISIBLE}
            override fun onPageFinished(view:WebView,url:String){
                loading.visibility=View.GONE
                if(!MobilePolicy.sameOrigin(origin,url))return
                if(WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)){
                    view.evaluateJavascript(assets.open("mobile-native.js").bufferedReader().use{it.readText()},null)
                }
                if(clearWebHistory){view.clearHistory();clearWebHistory=false}
                synchronizeAccount()
            }
            override fun onReceivedError(view:WebView,request:WebResourceRequest,error:WebResourceError){if(request.isForMainFrame&&MobilePolicy.sameOrigin(origin,request.url.toString())){loading.visibility=View.GONE;showServerForm(failed = true);onboarding?.showError("Не удалось подключиться. Проверь адрес и соединение с сервером.")}}
            override fun onReceivedSslError(view:WebView,handler:android.webkit.SslErrorHandler,error:android.net.http.SslError){handler.cancel();if(MobilePolicy.sameOrigin(origin,error.url.orEmpty()))showServerForm(failed = true);onboarding?.showError("Не удалось проверить сертификат HTTPS. Установи доверенный сертификат на сервере.")}
            override fun onRenderProcessGone(view:WebView,detail:RenderProcessGoneDetail):Boolean{rendererDead=true;root.removeView(view);view.destroy();main.post{if(!isDestroyed)recreate()};return true}
            override fun shouldInterceptRequest(view:WebView,request:WebResourceRequest):WebResourceResponse? {
                if(!MobilePolicy.sameOrigin(origin,request.url.toString()))return null
                if (request.method == "POST") {
                    when (request.url.path) {
                        "/api/account/logout" -> {
                            auth.clear()
                            thumbnails.signOut()
                            MobileUploads.periodic(this@MobileActivity, false)
                        }
                        "/api/assets/action", "/api/editor/save", "/api/editor/restore" -> {
                            thumbnails.invalidate()
                            main.postDelayed({
                                if (!isDestroyed) activeAccount()?.let { thumbnails.refreshIfNeeded(it) }
                            }, 1100)
                        }
                    }
                }
                return if (request.method == "GET" && !request.isForMainFrame &&
                    request.requestHeaders.keys.none { it.equals("Range", true) })
                    thumbnails.response(origin, request.url) else null
            }
        }
        web.webChromeClient=object:WebChromeClient(){
            override fun onProgressChanged(view:WebView,value:Int){loading.progress=value}
            override fun onShowFileChooser(view:WebView,callback:ValueCallback<Array<Uri>>,params:FileChooserParams):Boolean {
                pendingChooser?.onReceiveValue(null);pendingChooser=callback;chooserOrigin=origin;chooserAuth=MobilePolicy.fingerprint(origin,CookieManager.getInstance().getCookie(origin).orEmpty())
                val types=params.acceptTypes.filter{it.isNotBlank()}.toTypedArray()
                val intent=Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(if(types.size==1)types[0]else "*/*")
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE,params.mode==FileChooserParams.MODE_OPEN_MULTIPLE)
                if(types.size>1)intent.putExtra(Intent.EXTRA_MIME_TYPES,types)
                return try{startActivityForResult(intent,100);true}catch(_:Exception){pendingChooser=null;callback.onReceiveValue(null);true}
            }
            override fun onPermissionRequest(request:PermissionRequest){main.post{
                if(request.origin.toString().trimEnd('/')!=origin||PermissionRequest.RESOURCE_VIDEO_CAPTURE !in request.resources||!hasWindowFocus()){request.deny();return@post}
                permissionRequest?.deny();permissionRequest=request
                if(checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED){request.grant(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE));permissionRequest=null}
                else requestPermissions(arrayOf(Manifest.permission.CAMERA),103)
            }}
            override fun onPermissionRequestCanceled(request:PermissionRequest){if(permissionRequest===request)permissionRequest=null}
            override fun onShowCustomView(view:View,callback:CustomViewCallback){if(fullscreen!=null){callback.onCustomViewHidden();return};fullscreen=view;fullscreenCallback=callback;root.addView(view,FrameLayout.LayoutParams(-1,-1));fallback.visibility=View.GONE;window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)}
            override fun onHideCustomView(){closeFullscreen()}
        }
        web.setDownloadListener { url,_,disposition,mime,_ ->
            if(MobilePolicy.sameOrigin(origin,url)){
                val name=URLUtil.guessFileName(url,disposition,mime)
                web.evaluateJavascript("window.__lumiSaveUrl?.(${JSONObject.quote(url)},${JSONObject.quote(name)})",null)
            }
        }
        origin=prefs.getString("server","").orEmpty()
        if(origin.isEmpty())showServerForm()else CookieManager.getInstance().setCookie(origin,"photo_vault=; Path=/; Max-Age=0; HttpOnly"+(if(origin.startsWith("https://"))"; Secure"else "")){if(!isDestroyed)loadServer(origin)}
    }
    private fun dp(value:Int)=(value*resources.displayMetrics.density).toInt()
    private fun toast(text:String){Toast.makeText(this,text,Toast.LENGTH_LONG).show()}
    override fun onStart() {
        super.onStart()
        thumbnails.start()
        lastValidated = 0L
        lastFingerprint = ""
        prefs.registerOnSharedPreferenceChangeListener(progressListener)
        main.post(poll)
        registerMediaObserver()
    }
    override fun onStop(){
        thumbnails.stop()
        prefs.unregisterOnSharedPreferenceChangeListener(progressListener)
        main.removeCallbacks(queueChanged)
        progressScheduled = false
        onboarding?.stopDiscovery()
        main.removeCallbacks(poll);permissionRequest?.deny();permissionRequest=null
        if(observed){contentResolver.unregisterContentObserver(observer);observed=false}
        if(!rendererDead){web.evaluateJavascript("window.PhotoVault?.lock?.()",null);if(window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE!=0)web.visibility=View.INVISIBLE};if(origin.isNotEmpty())CookieManager.getInstance().setCookie(origin,"photo_vault=; Path=/; Max-Age=0; HttpOnly"+(if(origin.startsWith("https://"))"; Secure"else ""));CookieManager.getInstance().flush();super.onStop()
    }
    override fun onDestroy(){rangeDialog?.dismiss();settingsDialog?.dismiss();queueSheet?.dialog?.dismiss();main.removeCallbacksAndMessages(null);pendingChooser?.onReceiveValue(null);exports.close();if(!rendererDead)web.destroy();io.shutdownNow();super.onDestroy()}
    override fun onResume(){super.onResume();if(!rendererDead){web.onResume();if(web.visibility==View.INVISIBLE)web.evaluateJavascript("window.PhotoVault?.lock?.()",{if(!isDestroyed)web.visibility=View.VISIBLE})}}
    override fun onPause(){if(!rendererDead)web.onPause();super.onPause()}
    private fun registerMediaObserver(){if(!observed&&MobileUploads.hasMedia(this)){contentResolver.registerContentObserver(android.provider.MediaStore.Files.getContentUri("external"),true,observer);observed=true}}
    private fun loadServer(server:String){
        clearWebHistory=true;origin=server;prefs.edit().putString("server",server).apply()
        if(WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)){
            WebViewCompat.removeWebMessageListener(web,"LumiAndroidBridge")
            WebViewCompat.addWebMessageListener(web,"LumiAndroidBridge",setOf(server)){_,message,source,isMainFrame,reply ->
                if(!isMainFrame||source.toString().trimEnd('/')!=origin)return@addWebMessageListener
                try{
                    val payload=message.data?:return@addWebMessageListener;if(payload.length>100000)return@addWebMessageListener;val json=JSONObject(payload);val id=json.optString("id");val op=json.optString("op")
                    fun answer(value:JSONObject=JSONObject()){if(!isDestroyed)reply.postMessage(value.put("id",id).toString())}
                    when(op){
                        "ready" -> {
                            fallback.visibility = View.GONE
                            lastDockState = ""
                            synchronizeAccount()
                            refreshQueue()
                            answer()
                        }
                        "login" -> { fallback.visibility = View.VISIBLE; answer() }
                        "sync-toggle" -> { if (hasWindowFocus() && onboarding == null) toggleQueue(); answer() }
                        "settings"->{showAppSettings();answer()}
                        "queue"->{showQueue();answer()}
                        "scan-tv"->{
                            val intent=com.google.zxing.integration.android.IntentIntegrator(this@MobileActivity).setDesiredBarcodeFormats(listOf(com.google.zxing.integration.android.IntentIntegrator.QR_CODE)).setOrientationLocked(false).setBeepEnabled(false).setPrompt("Наведи камеру на QR-код телевизора").createScanIntent()
                            startActivityForResult(intent,106);answer()
                        }
                        "secure"->{if(json.optBoolean("value"))window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE);answer()}
                        "theme"->{val light=json.optBoolean("light");prefs.edit().putBoolean("light",light).apply();window.statusBarColor=if(light)Color.WHITE else Color.BLACK;window.navigationBarColor=window.statusBarColor;window.decorView.systemUiVisibility=if(light)View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or (if(Build.VERSION.SDK_INT>=26)View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0)else 0;answer()}
                        else->if(op.startsWith("export-")||op=="share-text")exports.handle(json){ result->main.post{answer(result)} }
                    }
                } catch (_: Exception) {
                    if (!isDestroyed) toast("Не удалось выполнить действие. Повтори попытку.")
                }
            }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            gridScript?.remove()
            gridScript = WebViewCompat.addDocumentStartJavaScript(web,
                assets.open("grid-thumbnails.js").bufferedReader().use { it.readText() }, setOf(server))
        }
        web.loadUrl(server+"/")
    }
    private var onboarding: MobileServerView? = null

    private fun hideServerForm() {
        onboarding?.let(root::removeView)
        onboarding = null
        web.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        if (!MobilePolicy.sameOrigin(origin, web.url.orEmpty()) || activeAccount() == null)
            fallback.visibility = View.VISIBLE
    }

    private fun showServerForm(failed: Boolean = false) {
        if (isDestroyed || rendererDead) return
        hideServerForm()
        rangeDialog?.dismiss()
        settingsDialog?.dismiss()
        queueSheet?.dialog?.dismiss()
        val ui = surface
        window.statusBarColor = ui.canvas
        window.navigationBarColor = ui.canvas
        window.decorView.systemUiVisibility = if (ui.light)
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0
        val canReturn = !failed && origin.isNotEmpty() && MobilePolicy.sameOrigin(origin, web.url.orEmpty()) &&
            loading.visibility != View.VISIBLE && web.progress == 100
        val form = MobileServerView(ui, origin, { next ->
            if (next != origin) {
                auth.clear()
                thumbnails.signOut()
                MobileUploads.periodic(this, false)
                web.clearHistory()
                lastFingerprint = ""
                lastFinished = -1
                lastDockState = ""
            }
            hideServerForm()
            loadServer(next)
        }, if (canReturn) ::hideServerForm else null)
        onboarding = form
        root.addView(form, FrameLayout.LayoutParams(-1, -1))
        web.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        fallback.visibility = View.GONE
    }

    override fun onConfigurationChanged(config: android.content.res.Configuration) {
        super.onConfigurationChanged(config)
        val width = minOf(dp(540), resources.displayMetrics.widthPixels)
        listOfNotNull(settingsDialog, rangeDialog, queueSheet?.dialog).forEach {
            it.window?.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun synchronizeAccount(force:Boolean=false){
        if(origin.isEmpty()||syncBusy)return
        val server=origin;val cookie=MobilePolicy.cookieHeader(CookieManager.getInstance().getCookie(server).orEmpty())
        val fingerprint=MobilePolicy.fingerprint(server,cookie)
        if (fingerprint.isEmpty()) {
            // CookieManager may still be restoring its stores at cold start. Drop all access
            // immediately, but only purge encrypted files on an explicit/confirmed sign-out.
            thumbnails.invalidate()
            if (auth.read() != null) {
                auth.clear()
                MobileUploads.periodic(this, false)
            }
            return
        }
        if(!force&&fingerprint==lastFingerprint&&SystemClock.elapsedRealtime()-lastValidated<60000)return
        lastFingerprint=fingerprint;lastValidated=SystemClock.elapsedRealtime()
        syncBusy=true
        io.execute{
            try{
                val state=MobileApi.get(MobileAccount(server,cookie,"",""),"/api/account/status")
                if(state.optBoolean("authenticated")){
                    val account=MobileAccount(server,cookie,state.getString("id"),state.optString("name"))
                    main.post{if(!isDestroyed&&origin==server&&MobilePolicy.fingerprint(server,CookieManager.getInstance().getCookie(server).orEmpty())==fingerprint){
                        val previous = auth.read()
                        if (previous?.queueKey != account.queueKey) {
                            prefs.edit().putBoolean("auto", false).apply()
                            MobileUploads.periodic(this, false)
                            if (previous != null) thumbnails.signOut()
                        }
                        auth.write(account)
                        // A process killed before onStop must keep its authenticated WebView session.
                        io.execute { CookieManager.getInstance().flush() }
                        MobileUploads.enqueue(this)
                        main.postDelayed({
                            if (!isDestroyed && auth.current(fingerprint)) thumbnails.refreshIfNeeded(account)
                        }, 750)
                    }}
                }else main.post{if(!isDestroyed&&origin==server&&auth.read()!=null&&MobilePolicy.fingerprint(server,CookieManager.getInstance().getCookie(server).orEmpty())==fingerprint){auth.clear();thumbnails.signOut();MobileUploads.periodic(this,false);queueSheet?.dialog?.dismiss();web.reload()}}
            }catch(_:Exception){}finally{main.post{syncBusy=false}}
        }
    }
    private val uiContext: Context
        get() = ContextThemeWrapper(this, if (light) R.style.Theme_Lumi_Mobile else R.style.Theme_Lumi_Mobile_Dark)
    private val light: Boolean
        get() = prefs.getBoolean("light", resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_NO)
    private val surface get() = MobileSurface(this, light)
    private var settingsDialog: android.app.Dialog? = null
    private var rangeDialog: android.app.Dialog? = null

    private fun showAppSettings() {
        if (settingsDialog?.isShowing == true || onboarding != null || isDestroyed) return
        val ui = surface
        with(ui) {
            val sheet = Sheet("Lumi для Android", "Версия ${BuildConfig.VERSION_NAME}")
            settingsDialog = sheet.dialog
            val top = group(sheet.body)
            row(top, R.drawable.ic_lumi_sync, "Синхронизация", "Очередь и автозагрузка") {
                sheet.dialog.dismiss()
                showQueue()
            }
            row(top, R.drawable.ic_lumi_globe, "Сменить сервер", origin) {
                sheet.dialog.dismiss()
                showServerForm()
            }
            val tools = group(sheet.body, 18)
            row(tools, R.drawable.ic_lumi_storage, "Очистить кэш миниатюр") {
                sheet.dialog.dismiss()
                io.execute {
                    thumbnails.purge()
                    main.post { if (!isDestroyed) toast("Кэш миниатюр очищен") }
                }
            }
            if ((application as App).updates.enabled) {
                row(tools, R.drawable.ic_lumi_sync, "Проверить обновления", "Lumi " + BuildConfig.VERSION_NAME) {
                    sheet.dialog.dismiss()
                    (application as App).updates.checkNow()
                }
            }
            sheet.dialog.setOnDismissListener { if (settingsDialog === sheet.dialog) settingsDialog = null }
            sheet.show()
        }
    }

    private fun activeAccount(): MobileAccount? = auth.read()?.takeIf {
        it.origin == origin && it.fingerprint == MobilePolicy.fingerprint(
            origin, CookieManager.getInstance().getCookie(origin).orEmpty()
        )
    }

    private fun chooseAutoRange(account: MobileAccount) {
        queueSheet?.dialog?.dismiss()
        with(surface) {
            val sheet = Sheet("Автозагрузка", "Какие фото и видео загружать на сервер?")
            rangeDialog = sheet.dialog
            sheet.dialog.setOnDismissListener { if (rangeDialog === sheet.dialog) rangeDialog = null }
            val options = group(sheet.body)
            fun select(include: Boolean) {
                sheet.dialog.dismiss()
                if (activeAccount()?.fingerprint == account.fingerprint) enableAuto(include)
            }
            row(options, R.drawable.ic_lumi_camera, "Только новые", "С момента включения") { select(false) }
            row(options, R.drawable.ic_lumi_photos, "Все доступные", "Включая уже снятые") { select(true) }
            sheet.body.addView(label("Разрешения на доступ к фото и видео можно изменить в настройках Android.", 13, secondary), params(top = 14))
            sheet.body.addView(button("Отмена") { sheet.dialog.dismiss() }, params(top = 14))
            sheet.show()
        }
    }

    private fun showQueue() {
        if (onboarding != null || isDestroyed) return
        val account = activeAccount()
        if (account == null) {
            val expected = MobilePolicy.fingerprint(origin, CookieManager.getInstance().getCookie(origin).orEmpty())
            if (expected.isEmpty()) { toast("Сначала войди в аккаунт Lumi"); return }
            synchronizeAccount(true)
            val wait = AlertDialog.Builder(uiContext).setMessage("Подключаем очередь к аккаунту…").setCancelable(true).show()
            var count = 0
            main.postDelayed(object : Runnable {
                override fun run() {
                    if (isDestroyed || !wait.isShowing) return
                    if (expected != MobilePolicy.fingerprint(origin, CookieManager.getInstance().getCookie(origin).orEmpty())) {
                        wait.dismiss()
                        toast("Аккаунт изменился")
                    } else if (activeAccount() != null) {
                        wait.dismiss()
                        showQueue()
                    } else if (++count >= 40) {
                        wait.dismiss()
                        toast("Не удалось подключить очередь. Повтори позже")
                    } else main.postDelayed(this, 250)
                }
            }, 250)
            return
        }
        queueSheet?.dialog?.dismiss()
        fun valid() = activeAccount()?.fingerprint == account.fingerprint
        fun editQueue(retry: Boolean = false, change: (MobileUploadStore) -> Unit) {
            if (!valid()) return
            io.execute {
                MobileUploadStore(this).use(change)
                main.post {
                    if (isDestroyed || !valid()) return@post
                    if (retry) MobileUploads.enqueue(this)
                    refreshQueue()
                }
            }
        }
        val sheet = MobileTransferSheet(
            surface, account, prefs.getBoolean("wifi", true), prefs.getBoolean("camera_only", true),
            prefs.getBoolean("auto", false),
            onPick = { if (valid()) pickUploads() },
            onToggle = { if (valid()) toggleQueue() },
            onAutomatic = { enabled ->
                if (valid()) {
                    if (enabled) chooseAutoRange(account) else {
                        prefs.edit().putBoolean("auto", false).apply()
                        MobileUploads.periodic(this, false)
                        refreshQueue()
                    }
                }
            },
            onCamera = { enabled ->
                if (valid()) {
                    prefs.edit().putBoolean("camera_only", enabled).apply()
                    if (prefs.getBoolean("auto", false)) MobileUploads.enqueue(this)
                }
            },
            onWifi = { enabled ->
                if (valid()) {
                    prefs.edit().putBoolean("wifi", enabled).apply()
                    MobileUploads.replaceConstraints(this)
                }
            },
            onRetry = { editQueue(true) { it.retry(account.queueKey) } },
            onClearErrors = { editQueue { it.clearErrors(account.queueKey) } },
            onClearHistory = { editQueue { it.clearFinished(account.queueKey) } }
        )
        queueSheet = sheet
        sheet.dialog.setOnDismissListener { if (queueSheet === sheet) queueSheet = null }
        sheet.show()
        refreshQueue()
    }

    private var lastToggleAt = -1000L
    private fun toggleQueue() {
        val account = activeAccount() ?: return showQueue()
        val now = SystemClock.elapsedRealtime()
        if (now - lastToggleAt < 400) return
        lastToggleAt = now
        root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val automatic = prefs.getBoolean("auto", false)
        val paused = prefs.getBoolean("paused", false)
        io.execute {
            val pending = MobileUploadStore(this).use { it.progress(account.queueKey, automatic, "").pending }
            main.post {
                if (isDestroyed || activeAccount()?.fingerprint != account.fingerprint) return@post
                val pause = !paused && pending > 0
                if (!paused && !pause && !automatic) {
                    showQueue()
                    return@post
                }
                prefs.edit().putBoolean("paused", pause).apply()
                if (!pause) MobileUploads.enqueue(this)
                refreshQueue()
            }
        }
    }

    private var refreshing = false
    private var refreshAgain = false
    private var displayedOwner: String? = null
    private var lastDockState = ""
    private var progressScheduled = false
    private val queueChanged = Runnable { progressScheduled = false; refreshQueue() }
    private val progressListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "active_owner" || key == "upload_percent" || key == "upload_id" || key == "paused") {
            if (!progressScheduled) {
                progressScheduled = true
                main.postDelayed(queueChanged, 180)
            }
        }
    }

    private fun refreshQueue() {
        if (isDestroyed || rendererDead || origin.isEmpty() || onboarding != null) return
        if (refreshing) { refreshAgain = true; return }
        val account = activeAccount() ?: run {
            queueSheet?.dialog?.dismiss()
            rangeDialog?.dismiss()
            if (displayedOwner != null) renderDock(-1, false)
            displayedOwner = null
            return
        }
        if (queueSheet?.owner?.let { it != account.queueKey } == true) queueSheet?.dialog?.dismiss()
        if (displayedOwner != account.queueKey) {
            lastFinished = -1
            displayedOwner = account.queueKey
        }
        val current = if (prefs.getString("active_owner", "") == account.queueKey)
            prefs.getString("upload_id", "").orEmpty() else ""
        val file = prefs.getString("upload_file", "").orEmpty()
        val phase = prefs.getString("upload_phase", "").orEmpty()
        val percent = prefs.getInt("upload_percent", 0)
        val showErrors = queueSheet != null
        refreshing = true
        io.execute {
            val result = runCatching {
                MobileUploadStore(this).use { db ->
                    val state = db.progress(account.queueKey, prefs.getBoolean("auto", false), current)
                    val errors = if (showErrors && state.errors > 0) db.list(account.queueKey, errorsOnly = true)
                        .take(4).joinToString("\n") { it.name + " · " + it.error } else ""
                    state to errors
                }
            }
            main.post {
                refreshing = false
                if (isDestroyed || rendererDead) return@post
                if (refreshAgain) {
                    refreshAgain = false
                    main.post(queueChanged)
                }
                if (activeAccount()?.fingerprint != account.fingerprint || onboarding != null) return@post
                val (state, errors) = result.getOrElse {
                    if (queueSheet != null) toast("Не удалось прочитать очередь")
                    return@post
                }
                val paused = prefs.getBoolean("paused", false)
                val value = state.percent(percent, phase == "Проверка повторов")
                if (lastFinished >= 0 && state.finished > lastFinished && MobilePolicy.sameOrigin(origin, web.url.orEmpty()))
                    web.evaluateJavascript("window.PhotoVault?.refresh?.()", null)
                lastFinished = state.finished
                renderDock(if (state.pending > 0) value else -1, paused)
                queueSheet?.render(state, value, paused, !paused && state.currentPending, file, phase, errors)
            }
        }
    }

    private fun renderDock(percent: Int, paused: Boolean) {
        if (!MobilePolicy.sameOrigin(origin, web.url.orEmpty())) return
        val state = "$percent,$paused"
        if (lastDockState == state) return
        lastDockState = state
        web.evaluateJavascript("window.__lumiAndroidSync?.($state)", null)
    }

    private fun pickUploads(){
        pickerAuth=activeAccount()?.fingerprint.orEmpty();if(pickerAuth.isEmpty()){toast("Войди в аккаунт");return}
        val intent=Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES,arrayOf("image/*","video/*"))
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        startActivityForResult(intent,101)
    }
    private fun enableAuto(include:Boolean){
        autoInclude=include
        autoAuth = activeAccount()?.fingerprint ?: return
        if(MobileUploads.hasMedia(this))finishEnableAuto()else requestPermissions(MobileUploads.mediaPermissions(),102)
    }
    private fun finishEnableAuto(){
        val account=activeAccount()?.takeIf { it.fingerprint == autoAuth } ?: return
        autoAuth = ""
        if(!MobileUploads.hasMedia(this)){toast("Нужен доступ к фотографиям и видео");return}
        prefs.edit().putBoolean("auto",true).putString("auto_owner",account.queueKey).putLong("auto_since",if(autoInclude)0 else System.currentTimeMillis()/1000).apply()
        requestNotifications();registerMediaObserver();MobileUploads.periodic(this,true);showQueue()
    }
    private fun requestNotifications(){if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),104)}
    @Deprecated("Android compatibility") override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==100){
            val same=chooserOrigin==origin&&chooserAuth==MobilePolicy.fingerprint(origin,CookieManager.getInstance().getCookie(origin).orEmpty())
            pendingChooser?.onReceiveValue(if(resultCode==RESULT_OK&&same)data?.let{uris(it).filter{uri->uri.scheme=="content"}.toTypedArray()}else null);pendingChooser=null
            if(resultCode==RESULT_OK&&!same)toast("Аккаунт изменился. Выбери файл повторно")
        }
        if(requestCode==101&&resultCode==RESULT_OK&&data!=null){
            val account=activeAccount()?:return;if(account.fingerprint!=pickerAuth){toast("Аккаунт изменился. Выбери файлы повторно");return};pickerAuth="";val selected=uris(data).distinct();requestNotifications()
            io.execute{var added=0;var failed=0;MobileUploadStore(this).use{db->for(uri in selected)try{
                contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if(db.add(this,uri,account.queueKey))added++
            }catch(error:Exception){failed++;db.failure(uri.toString(),account.queueKey,error.message?:"Файл недоступен. Выбери его повторно")}}
                main.post{if(!isDestroyed&&auth.current(account.fingerprint)){MobileUploads.enqueue(this);toast("Добавлено: $added"+if(failed>0)". Недоступно: $failed" else "");showQueue()}}
            }
        }
        if(requestCode==106&&resultCode==RESULT_OK){
            val code=data?.getStringExtra("SCAN_RESULT")?.takeIf{it.length<16000}
            if(code!=null&&MobilePolicy.sameOrigin(origin,web.url.orEmpty()))web.evaluateJavascript("""(()=>{const form=document.querySelector('#pairManual');if(!form)return;const input=form.querySelector('[name=qr]');input.value=${JSONObject.quote(code)};form.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true}));})()""",null)
        }
        exports.activityResult(requestCode,resultCode,data)
    }
    private fun uris(data:Intent):List<Uri> = data.clipData?.let { clip->(0 until clip.itemCount).map{clip.getItemAt(it).uri} }?:listOfNotNull(data.data)
    override fun onSaveInstanceState(state:Bundle){state.putString("picker_auth",pickerAuth);super.onSaveInstanceState(state)}
    override fun onRequestPermissionsResult(code:Int,permissions:Array<out String>,grants:IntArray){
        super.onRequestPermissionsResult(code,permissions,grants)
        if(code==102)finishEnableAuto()
        if(code==103){val request=permissionRequest;permissionRequest=null;if(request!=null){if(grants.firstOrNull()==PackageManager.PERMISSION_GRANTED&&hasWindowFocus())request.grant(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE))else request.deny()}}
    }
    internal val updateLightTheme get() = light

    internal fun canOfferUpdate(answer: (Boolean) -> Unit) {
        if (rendererDead || fullscreen != null || settingsDialog != null || queueSheet != null ||
            rangeDialog != null || currentFocus is EditText || pendingChooser != null ||
            window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
            answer(false)
            return
        }
        if (onboarding != null) { answer(true); return }
        // Never interrupt a viewer, an editor, text input or a web sheet.
        web.evaluateJavascript("""
            (() => {
              const input = document.activeElement;
              if (input?.matches('input,textarea,[contenteditable=true]')) return false;
              return ![...document.querySelectorAll('#viewer:not(.hidden),dialog[open],[role=dialog],[role=menu],.lumi-ai-studio[open]')]
                .some(el => el.getClientRects().length && getComputedStyle(el).visibility !== 'hidden');
            })()
        """.trimIndent()) { answer(it == "true") }
    }

    private fun closeFullscreen(){fullscreen?.let{root.removeView(it)};fullscreen=null;fullscreenCallback?.onCustomViewHidden();fullscreenCallback=null;window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)}
    @Deprecated("Android compatibility") override fun onBackPressed(){
        if (onboarding != null) {
            if (onboarding?.returnToLibrary() != true) finish()
            return
        }
        if(fullscreen!=null){closeFullscreen();return}
        web.evaluateJavascript("""(()=>{const modal=[...document.querySelectorAll('[role=dialog],[role=menu]')].some(el=>el.getClientRects().length>0);const viewer=document.querySelector('#viewer:not(.hidden)');if(modal||viewer){document.dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',bubbles:true}));return true;}if(typeof screen!=='undefined'&&screen==='collectionScreen'&&typeof closeAlbum==='function'){closeAlbum();return true;}return false;})()"""){value->if(value!="true"){if(web.canGoBack())web.goBack()else AlertDialog.Builder(uiContext).setMessage("Закрыть Lumi?").setPositiveButton("Закрыть"){_,_->finish()}.setNegativeButton("Остаться",null).show()}}
    }
}
