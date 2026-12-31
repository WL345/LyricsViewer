package com.example.lyricsviewer.car

import android.os.SystemClock
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.example.lyricsviewer.lyrics.LrcLibClient
import com.example.lyricsviewer.lyrics.LyricsFetchState
import com.example.lyricsviewer.media.MediaWatcher
import com.example.lyricsviewer.media.PlaybackSnapshot
import com.example.lyricsviewer.media.TrackInfo
import com.example.lyricsviewer.media.hasNotificationAccess
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class LyricsScreen(
    carContext: CarContext,
    private val mediaWatcher: MediaWatcher
) : Screen(carContext) {

    companion object {
        private const val TICK_INTERVAL_MS = 500L
        private const val MIN_INVALIDATE_INTERVAL_MS = 200L

        // Time offset (boost) to compensate for notification/media player broadcast lag.
        // Adjust this value between 500L (0.5s) and 1000L (1.0s) to fine-tune sync timing.
        private const val LYRICS_TIME_OFFSET_MS = 1500L
    }

    private var lyricsFetchState: LyricsFetchState = LyricsFetchState.Idle
    private var lastRenderedLineIndex = -1
    private var currentTrackKey: String? = null

    private var contentDirty = false
    private var lastInvalidateAtMs = 0L
    private var tickerJob: Job? = null

    // Notification access can only be granted from the phone (see MainActivity), while this
    // screen and its MediaWatcher stay alive on the car display the whole time. Track it here
    // so a grant made mid-session is picked up on the next tick instead of leaving the screen
    // stuck on "Permission Required" until the app is force-closed and reopened.
    private var lastKnownNotificationAccess = false

    private val mediaListener = MediaWatcher.Listener { snapshot -> onPlaybackSnapshot(snapshot) }

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                mediaWatcher.addListener(mediaListener)
                startTicker()
            }

            override fun onStop(owner: LifecycleOwner) {
                mediaWatcher.removeListener(mediaListener)
                stopTicker()
            }
        })
    }

    private fun startTicker() {
        if (tickerJob?.isActive == true) return
        tickerJob = lifecycleScope.launch {
            while (isActive) {
                evaluateActiveLine()
                delay(TICK_INTERVAL_MS)
            }
        }
    }

    private fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }

    private fun onPlaybackSnapshot(snapshot: PlaybackSnapshot?) {
        val track = snapshot?.track
        val key = track?.let { "${it.title}|${it.artist}|${it.durationMs}" }
        if (key == currentTrackKey) return

        currentTrackKey = key
        lastRenderedLineIndex = -1

        if (track == null) {
            lyricsFetchState = LyricsFetchState.Idle
        } else {
            lyricsFetchState = LyricsFetchState.Loading
            fetchLyrics(track)
        }
        contentDirty = true
    }

    private fun fetchLyrics(track: TrackInfo) {
        val requestKey = currentTrackKey
        lifecycleScope.launch {
            val result = LrcLibClient.fetchLyrics(track.title, track.artist, track.album, track.durationMs)
            if (requestKey == currentTrackKey) {
                lyricsFetchState = result
                contentDirty = true
            }
        }
    }

    private fun evaluateActiveLine() {
        val hasAccess = hasNotificationAccess(carContext.applicationContext)
        if (hasAccess != lastKnownNotificationAccess) {
            lastKnownNotificationAccess = hasAccess
            // MediaWatcher.start() no-ops if access still isn't granted, and is safe to call
            // again once it is — it only actually registers the session listener the first
            // time hasNotificationAccess() is true.
            if (hasAccess) mediaWatcher.start()
            contentDirty = true
        }

        val snapshot = mediaWatcher.latestSnapshot
        val state = lyricsFetchState

        if (snapshot != null && state is LyricsFetchState.Synced && state.lines.isNotEmpty()) {
            // Added LYRICS_TIME_OFFSET_MS boost to pull the active line selection forward in time
            val pos = snapshot.estimatedPositionMs() + LYRICS_TIME_OFFSET_MS
            var idx = -1
            for (i in state.lines.indices) {
                if (state.lines[i].timeMs <= pos) idx = i else break
            }
            if (idx != lastRenderedLineIndex) {
                lastRenderedLineIndex = idx
                contentDirty = true
            }
        }

        if (contentDirty) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastInvalidateAtMs >= MIN_INVALIDATE_INTERVAL_MS) {
                lastInvalidateAtMs = now
                contentDirty = false
                invalidate()
            }
        }
    }

    override fun onGetTemplate(): Template {
        val listBuilder = ItemList.Builder()

        if (!hasNotificationAccess(carContext.applicationContext)) {
            listBuilder.addItem(
                Row.Builder()
                    .setTitle("Permission Required")
                    .addText("Open Lyric Sync on your phone to grant notification access")
                    .build()
            )
            return buildTemplate(listBuilder)
        }

        when (val state = lyricsFetchState) {
            is LyricsFetchState.Idle ->
                listBuilder.addItem(Row.Builder().setTitle("Nothing playing").build())

            is LyricsFetchState.Loading ->
                listBuilder.addItem(Row.Builder().setTitle("Finding lyrics\u2026").build())

            is LyricsFetchState.NotFound ->
                listBuilder.addItem(Row.Builder().setTitle("No lyrics found for this track").build())

            is LyricsFetchState.Instrumental ->
                listBuilder.addItem(Row.Builder().setTitle("Instrumental track").build())

            is LyricsFetchState.Plain ->
                listBuilder.addItem(
                    Row.Builder()
                        .setTitle(state.text)
                        .build()
                )

            is LyricsFetchState.Synced -> {
                if (state.lines.isEmpty()) {
                    listBuilder.addItem(Row.Builder().setTitle("No lyrics found for this track").build())
                } else {
                    val idx = lastRenderedLineIndex.coerceAtMost(state.lines.lastIndex)

                    // 6-Line sliding window index range: [idx - 1, ..., idx, ..., idx + 4]
                    val windowIndices = (idx - 1)..(idx + 4)

                    for (i in windowIndices) {
                        if (i == -1 && idx == -1) {
                            listBuilder.addItem(createLyricRow("\u266A", isActive = true))
                        } else if (i in 0..state.lines.lastIndex) {
                            val isActive = (i == idx)
                            listBuilder.addItem(createLyricRow(state.lines[i].text, isActive))
                        }
                    }
                }
            }
        }

        return buildTemplate(listBuilder)
    }

    private fun createLyricRow(text: String, isActive: Boolean): Row {
        val safeText = if (text.isBlank()) "\u266A" else text
        val displayText = if (isActive) "▶ $safeText" else "  $safeText"

        val rowBuilder = Row.Builder().setTitle(displayText)

        if (isActive) {
            // Add extra space (subtitle) to the active row only.
            // This pushes the divider down and creates a clear break below the current lyric.
            rowBuilder.addText(" ")
        }

        return rowBuilder.build()
    }

    private fun buildTemplate(listBuilder: ItemList.Builder): Template {
        val snapshot = mediaWatcher.latestSnapshot
        val track = snapshot?.track
        
        // Match Spotify by showing the track info in the header
        val headerTitle = if (track != null) {
            "${track.title} • ${track.artist}"
        } else {
            carContext.getString(com.example.lyricsviewer.R.string.app_name)
        }

        return ListTemplate.Builder()
            .setSingleList(listBuilder.build())
            .setHeaderAction(Action.APP_ICON)
            .setTitle(headerTitle)
            .build()
    }
}