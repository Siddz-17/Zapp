package dev.zapp.android

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.VideoFrameDecoder

class ZappApp : Application(), ImageLoaderFactory {
    lateinit var core: ZappCore
        private set

    override fun onCreate() {
        super.onCreate()
        core = ZappCore(this)
        UpdateCheck.schedule(this)
        // Visible and reachable while Zapp is open; quiet when it isn't.
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = core.start()
            override fun onStop(owner: LifecycleOwner) = core.stop()
        })
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .components { add(VideoFrameDecoder.Factory()) }
        .crossfade(true)
        .build()
}
