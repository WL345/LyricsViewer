package com.example.lyricsviewer.media

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.util.Log

/** Immutable snapshot of "what's playing" as of one point in time. */
data class TrackInfo(
    val title: String,
    val artist: String,
    val album: String?,
    val durationMs: Long,
    val albumArt: Bitmap? = null,
    val albumArtUri: String? = null
)

data class PlaybackSnapshot(
    val track: TrackInfo?,
    val isPlaying: Boolean,
    val actions: Long = 0,
    val customActions: List<PlaybackState.CustomAction> = emptyList(),
    private val positionAnchorMs: Long,
    private val anchorElapsedRealtimeMs: Long
) {
    /**
     * Estimated playback position right now, interpolated locally between
     * MediaController callbacks. Mirrors the web version's approach: anchor
     * to the last real PlaybackState update, then extrapolate using a
     * monotonic clock. Pausing/seeking/skipping don't need special-case
     * handling here — each fires a fresh onPlaybackStateChanged with a new
     * anchor, so this naturally stays correct without drifting.
     */
    fun estimatedPositionMs(): Long {
        return if (isPlaying) {
            positionAnchorMs + (SystemClock.elapsedRealtime() - anchorElapsedRealtimeMs)
        } else {
            positionAnchorMs
        }
    }
}

/**
 * Watches the phone's active media sessions and publishes a [PlaybackSnapshot]
 * whenever the playing track or playback state changes. Requires
 * notification-listener access (see [MediaNotificationListener]) — until
 * that's granted, this publishes null and does nothing else.
 */
class MediaWatcher private constructor(private val context: Context) {

    private val TAG = "MediaWatcher"

    companion object {
        @Volatile
        private var instance: MediaWatcher? = null

        fun getInstance(context: Context): MediaWatcher {
            return instance ?: synchronized(this) {
                instance ?: MediaWatcher(context.applicationContext).also { instance = it }
            }
        }
    }

    fun interface Listener {
        fun onSnapshot(snapshot: PlaybackSnapshot?)
    }

    @Volatile
    var latestSnapshot: PlaybackSnapshot? = null
        private set

    private val listeners = mutableSetOf<Listener>()

    private val sessionManager =
        context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
    private val listenerComponent = ComponentName(context, MediaNotificationListener::class.java)

    var activeController: MediaController? = null
        private set

    // Track whether start() successfully registered the sessions listener. This
    // prevents double-registration which can throw, and lets addListener start
    // the watcher on demand when a UI component wants updates.
    private var started = false

    private val controllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = refreshFromController()
        override fun onMetadataChanged(metadata: MediaMetadata?) = refreshFromController()
        override fun onSessionDestroyed() = selectActiveController()
    }

    private val sessionsChangedListener =
        MediaSessionManager.OnActiveSessionsChangedListener { selectActiveController() }

    fun start() {
        if (started) return

        if (!hasNotificationAccess(context)) {
            Log.d(TAG, "No notification access, can't start watcher")
            publish(null)
            return
        }
        try {
            sessionManager.addOnActiveSessionsChangedListener(sessionsChangedListener, listenerComponent)
            started = true
            Log.d(TAG, "Watcher started")
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException starting watcher", e)
            publish(null)
            return
        }
        selectActiveController()
    }

    fun stop() {
        if (!started) return
        try {
            sessionManager.removeOnActiveSessionsChangedListener(sessionsChangedListener)
        } catch (e: IllegalArgumentException) {
            // Listener was never successfully registered (e.g. access was never granted) — fine.
        }
        activeController?.unregisterCallback(controllerCallback)
        activeController = null
        started = false
        Log.d(TAG, "Watcher stopped")
    }

    fun addListener(listener: Listener) {
        // Ensure the watcher is running when someone subscribes. This avoids a
        // race where UI starts listening but the session-level lifecycle hasn't
        // driven start() yet.
        if (!started) start()

        listeners.add(listener)
        listener.onSnapshot(latestSnapshot)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    private fun selectActiveController() {
        val controllers = try {
            sessionManager.getActiveSessions(listenerComponent)
                .filter { it.packageName != context.packageName }
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException getting active sessions", e)
            publish(null)
            return
        }

        Log.d(TAG, "Found ${controllers.size} external active sessions: ${controllers.map { it.packageName }}")

        activeController?.unregisterCallback(controllerCallback)

        // Prefer a session that's actively playing; otherwise fall back to
        // whichever session has metadata loaded (e.g. paused).
        val chosen = controllers.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: controllers.firstOrNull { it.metadata != null }

        Log.d(TAG, "Selected controller: ${chosen?.packageName ?: "none"}")

        activeController = chosen
        chosen?.registerCallback(controllerCallback)
        refreshFromController()
    }

    private fun refreshFromController() {
        val controller = activeController
        val metadata = controller?.metadata
        val state = controller?.playbackState

        if (controller == null) {
            publish(null)
            return
        }
        if (metadata == null || state == null) {
            Log.d(TAG, "Metadata or state is null for ${controller.packageName}")
            publish(
            PlaybackSnapshot(
                track = null,
                isPlaying = false,
                actions = 0L,
                customActions = emptyList(),
                positionAnchorMs = 0L,
                anchorElapsedRealtimeMs = SystemClock.elapsedRealtime()
            )
        )
            return
        }

        val title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE)
        Log.d(TAG, "Refreshing: $title from ${controller.packageName} (state=${state.state})")

        val track = TrackInfo(
            title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "Unknown title",
            artist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "Unknown artist",
            album = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM),
            durationMs = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION),
            albumArt = metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_ART),
            albumArtUri = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
                ?: metadata.getString(MediaMetadata.METADATA_KEY_ART_URI)
        )

        publish(
            PlaybackSnapshot(
                track = track,
                isPlaying = state.state == PlaybackState.STATE_PLAYING,
                actions = state.actions,
                customActions = state.customActions,
                positionAnchorMs = state.position,
                anchorElapsedRealtimeMs = if (state.lastPositionUpdateTime > 0) {
                    state.lastPositionUpdateTime
                } else {
                    SystemClock.elapsedRealtime()
                }
            )
        )
    }

    private fun publish(snapshot: PlaybackSnapshot?) {
        latestSnapshot = snapshot
        listeners.forEach { it.onSnapshot(snapshot) }
    }
}
