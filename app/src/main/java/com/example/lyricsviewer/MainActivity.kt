package com.example.lyricsviewer

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.example.lyricsviewer.media.hasNotificationAccess

/**
 * This screen only exists on the phone — there's no equivalent car screen
 * for it. Its job is to get the one permission that can't be requested from
 * the car (notification-listener access has to be granted from a phone
 * Settings page), then get out of the way. The actual lyrics UI lives in
 * car/LyricsScreen.kt and only shows up on the car display.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        findViewById<Button>(R.id.grantAccessButton).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
    }

    override fun onResume() {
        super.onResume()
        statusText.text = if (hasNotificationAccess(this)) {
            "\u2713 Notification access granted. Play something and open Lyric Sync on your car screen."
        } else {
            "Notification access not granted yet. Tap below, then find \u201CLyric Sync\u201D in the list and enable it."
        }
    }
}
