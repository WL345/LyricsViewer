package com.example.lyricsviewer.car

import android.content.Intent
import android.os.IBinder
import android.util.Log
import androidx.car.app.CarAppService
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator
import androidx.car.app.SessionInfo

class LyricSyncCarAppService : CarAppService() {

    private val TAG = "LyricSyncCarAppService"

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "onCreate: CarAppService starting in process ${android.os.Process.myPid()}")
    }

/**
     * ALLOW_ALL_HOSTS_VALIDATOR accepts a connection from any host claiming to
     * speak the Car App protocol. That's an acceptable trade-off ONLY because
     * this app is sideloaded for personal use and never distributed — do not
     * ship this in a published app. A real app would restrict this to
     * Google's known-good hosts.
     */
    override fun createHostValidator(): HostValidator = HostValidator.ALLOW_ALL_HOSTS_VALIDATOR

    // Log host info when available (newer Car App API calls this overload)
    override fun onCreateSession(sessionInfo: SessionInfo): Session {
        Log.d(TAG, "onCreateSession sessionInfo=$sessionInfo")
        return LyricSyncSession()
    }

    // Fallback for older API levels
    override fun onCreateSession(): Session {
        Log.d(TAG, "onCreateSession: creating LyricSyncSession (no sessionInfo)")
        return LyricSyncSession()
    }
}

