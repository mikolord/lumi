package club.netcraze.phototv

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory

class App : Application(), ImageLoaderFactory {

    internal val updates by lazy { AppUpdates(this) }
    internal val mobileThumbnails by lazy { MobileThumbnails(this) }

    lateinit var session: Session
        private set

    override fun onCreate() {
        super.onCreate()
        session = Session(this)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var started=0
            override fun onActivityStarted(a:android.app.Activity){started++}
            override fun onActivityStopped(a:android.app.Activity){started--;if(started==0&&!a.isChangingConfigurations){session.lockVault();session.gridImages.invalidate()}}
            override fun onActivityCreated(a:android.app.Activity,b:android.os.Bundle?){}
            override fun onActivityResumed(a:android.app.Activity) { updates.resume(a) }
            override fun onActivityPaused(a:android.app.Activity) { updates.pause(a) }
            override fun onActivitySaveInstanceState(a:android.app.Activity,b:android.os.Bundle){}
            override fun onActivityDestroyed(a:android.app.Activity){}
        })
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::session.isInitialized) session.gridFrames.clear()
    }

    // Coil использует тот же OkHttpClient с cookie-сессией, что и API/видеоплеер,
    // поэтому миниатюры и оригиналы загружаются с авторизацией.
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .okHttpClient { session.client }
            .memoryCachePolicy(coil.request.CachePolicy.DISABLED)
            .diskCachePolicy(coil.request.CachePolicy.DISABLED)
            .crossfade(120)
            .build()
}
