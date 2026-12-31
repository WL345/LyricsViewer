package com.example.lyricsviewer.media

import android.os.Bundle
import android.util.Log
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.MediaMetadataCompat
import androidx.media.MediaBrowserServiceCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import com.example.lyricsviewer.lyrics.LrcLibClient
import com.example.lyricsviewer.lyrics.LyricsFetchState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class LyricsMediaBrowserService : MediaBrowserServiceCompat() {

    private val TAG = "LyricsMediaBrowserSvc"
    private lateinit var mediaSession: MediaSessionCompat
    private lateinit var mediaWatcher: MediaWatcher
    
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var lyricsFetchState: LyricsFetchState = LyricsFetchState.Idle
    private var currentTrackKey: String? = null
    private var lyricsJob: Job? = null
    private var tickerJob: Job? = null
    private var lastIdx = -1

    private val mediaListener = MediaWatcher.Listener { snapshot ->
        onPlaybackSnapshot(snapshot)
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "onCreate")

        mediaWatcher = MediaWatcher.getInstance(this)
        
        mediaSession = MediaSessionCompat(this, "LyricsMediaBrowserService")
        mediaSession.setCallback(object : MediaSessionCompat.Callback() {
            override fun onPlay() = forwardAction { it.transportControls.play() }
            override fun onPause() = forwardAction { it.transportControls.pause() }
            override fun onSkipToNext() = forwardAction { it.transportControls.skipToNext() }
            override fun onSkipToPrevious() = forwardAction { it.transportControls.skipToPrevious() }
            override fun onSeekTo(pos: Long) = forwardAction { it.transportControls.seekTo(pos) }
            
            override fun onCustomAction(action: String?, extras: Bundle?) {
                action?.let { act ->
                    forwardAction { it.transportControls.sendCustomAction(act, extras) }
                }
            }
            
            private fun forwardAction(action: (android.media.session.MediaController) -> Unit) {
                mediaWatcher.activeController?.let { action(it) }
            }
        })

        mediaSession.isActive = true
        setSessionToken(mediaSession.sessionToken)

        mediaWatcher.addListener(mediaListener)
        mediaWatcher.start()

        tickerJob = serviceScope.launch {
            while (true) {
                delay(1000)
                updateTick()
            }
        }
    }

    private fun updateTick() {
        val snapshot = mediaWatcher.latestSnapshot
        val pos = snapshot?.estimatedPositionMs() ?: 0L
        val state = lyricsFetchState
        if (state is LyricsFetchState.Synced) {
            var idx = -1
            for (i in state.lines.indices) {
                if (state.lines[i].timeMs <= pos) idx = i else break
            }
            if (idx != lastIdx) {
                lastIdx = idx
                notifyChildrenChanged("root")
                mediaWatcher.latestSnapshot?.let { updateMetadata(it) }
            }
        }
    }

    private fun onPlaybackSnapshot(snapshot: PlaybackSnapshot?) {
        val track = snapshot?.track
        val key = track?.let { "${it.title}|${it.artist}" }
        
        // 1. Mirror Playback State and Actions
        val stateBuilder = PlaybackStateCompat.Builder()
        
        if (snapshot != null) {
            val state = if (snapshot.isPlaying) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED
            stateBuilder.setState(state, snapshot.estimatedPositionMs(), 1.0f)
            
            // Mirror all actions from the original player (e.g. Spotify)
            stateBuilder.setActions(snapshot.actions)
            
            // Mirror custom actions (like shuffle, repeat, etc.)
            snapshot.customActions.forEach { customAction ->
                stateBuilder.addCustomAction(
                    PlaybackStateCompat.CustomAction.Builder(
                        customAction.action,
                        customAction.name,
                        customAction.icon
                    ).setExtras(customAction.extras).build()
                )
            }
        } else {
            stateBuilder.setState(PlaybackStateCompat.STATE_NONE, 0, 0f)
            stateBuilder.setActions(
                PlaybackStateCompat.ACTION_PLAY or 
                PlaybackStateCompat.ACTION_PAUSE or 
                PlaybackStateCompat.ACTION_SKIP_TO_NEXT or 
                PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
            )
        }
        mediaSession.setPlaybackState(stateBuilder.build())

        // 2. Fetch Lyrics if track changed
        if (key != currentTrackKey) {
            currentTrackKey = key
            lyricsJob?.cancel()
            if (track != null) {
                lyricsFetchState = LyricsFetchState.Loading
                fetchLyrics(track)
            } else {
                lyricsFetchState = LyricsFetchState.Idle
                updateMetadata(null)
            }
            notifyChildrenChanged("root")
        }
        
        // 3. Update Subtitle Lyric
        if (snapshot != null) {
            updateMetadata(snapshot)
        }
    }

    private fun fetchLyrics(track: TrackInfo) {
        val requestKey = currentTrackKey
        lyricsJob = serviceScope.launch {
            val result = LrcLibClient.fetchLyrics(track.title, track.artist, track.album, track.durationMs)
            if (requestKey == currentTrackKey) {
                lyricsFetchState = result
                notifyChildrenChanged("root")
                mediaWatcher.latestSnapshot?.let { updateMetadata(it) }
            }
        }
    }

    private fun updateMetadata(snapshot: PlaybackSnapshot?) {
        val track = snapshot?.track
        val metadataBuilder = MediaMetadataCompat.Builder()

        if (track != null) {
            metadataBuilder.putString(MediaMetadataCompat.METADATA_KEY_TITLE, track.title)
            metadataBuilder.putString(MediaMetadataCompat.METADATA_KEY_ARTIST, track.artist)
            metadataBuilder.putString(MediaMetadataCompat.METADATA_KEY_ALBUM, track.album)
            metadataBuilder.putLong(MediaMetadataCompat.METADATA_KEY_DURATION, track.durationMs)

            // MIRROR ALBUM ART: This is what triggers the "blurred background" in Android Auto dashboard/Now Playing
            track.albumArt?.let {
                metadataBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, it)
                metadataBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, it)
            }
            track.albumArtUri?.let {
                metadataBuilder.putString(MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI, it)
                metadataBuilder.putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON_URI, it)
            }

            // Put active lyric in subtitle - shows up in some car dashboard views
            val lyric = getActiveLyric(snapshot.estimatedPositionMs())
            if (lyric != null) {
                metadataBuilder.putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, lyric)
            }
        }

        mediaSession.setMetadata(metadataBuilder.build())
    }

    private fun getActiveLyric(pos: Long): String? {
        val state = lyricsFetchState
        if (state is LyricsFetchState.Synced) {
            var activeLine: String? = null
            for (line in state.lines) {
                if (line.timeMs <= pos) activeLine = line.text else break
            }
            return activeLine
        }
        if (state is LyricsFetchState.Plain) return state.text
        return null
    }

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot? {
        return BrowserRoot("root", null)
    }

    override fun onLoadChildren(parentId: String, result: Result<List<MediaBrowserCompat.MediaItem>>) {
        val items = mutableListOf<MediaBrowserCompat.MediaItem>()
        
        val snapshot = mediaWatcher.latestSnapshot
        val pos = snapshot?.estimatedPositionMs() ?: 0L
        val state = lyricsFetchState

        when (state) {
            is LyricsFetchState.Idle -> items.add(createItem("idle", "Nothing playing", ""))
            is LyricsFetchState.Loading -> items.add(createItem("loading", "Finding lyrics\u2026", ""))
            is LyricsFetchState.NotFound -> items.add(createItem("not_found", "No lyrics found", ""))
            is LyricsFetchState.Synced -> {
                var idx = -1
                for (i in state.lines.indices) {
                    if (state.lines[i].timeMs <= pos) idx = i else break
                }
                
                // Show 4 lines as browse items
                val window = (idx - 1)..(idx + 2)
                for (i in window) {
                    if (i == -1 && idx == -1) {
                        items.add(createItem("l_intro", "\u266A", "", true))
                    } else if (i in state.lines.indices) {
                        val active = (i == idx)
                        items.add(createItem("l_$i", state.lines[i].text, "", active))
                    }
                }
            }
            is LyricsFetchState.Plain -> items.add(createItem("plain", state.text, ""))
            else -> {}
        }

        result.sendResult(items)
    }

    private fun createItem(id: String, title: String, subtitle: String, active: Boolean = false): MediaBrowserCompat.MediaItem {
        val displayTitle = if (active) "▶ $title" else title
        return MediaBrowserCompat.MediaItem(
            MediaDescriptionCompat.Builder()
                .setMediaId(id)
                .setTitle(displayTitle)
                .setSubtitle(subtitle)
                .build(),
            MediaBrowserCompat.MediaItem.FLAG_PLAYABLE
        )
    }

    override fun onDestroy() {
        mediaWatcher.removeListener(mediaListener)
        mediaSession.release()
        lyricsJob?.cancel()
        tickerJob?.cancel()
        super.onDestroy()
    }
}
