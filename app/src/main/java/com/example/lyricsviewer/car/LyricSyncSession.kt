package com.example.lyricsviewer.car

import android.content.Intent
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.lyricsviewer.media.MediaWatcher

class LyricSyncSession : Session() {

    override fun onCreateScreen(intent: Intent): Screen {
        // Use singleton MediaWatcher to share state with the MediaBrowserService
        val mediaWatcher = MediaWatcher.getInstance(carContext.applicationContext)

        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = mediaWatcher.start()
            override fun onStop(owner: LifecycleOwner) = mediaWatcher.stop()
        })

        return LyricsScreen(carContext, mediaWatcher)
    }
}
