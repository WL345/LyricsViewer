package com.example.lyricsviewer.media

import android.content.Context
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat

/**
 * This service does nothing with notifications itself. Its only job is to
 * exist and be declared in the manifest — having ANY enabled
 * NotificationListenerService is what grants this app the special access
 * MediaSessionManager.getActiveSessions() requires. That's the standard,
 * OAuth-free way to read another app's (Spotify's, YouTube Music's) media
 * session on Android.
 *
 * The user has to manually flip this on once, on their phone, at
 * Settings > Apps > Special app access > Notification access — it can't be
 * granted via a runtime permission dialog. See MainActivity.
 */
class MediaNotificationListener : NotificationListenerService()

/** True once the user has granted this app notification-listener access. */
fun hasNotificationAccess(context: Context): Boolean {
    return NotificationManagerCompat.getEnabledListenerPackages(context)
        .contains(context.packageName)
}
