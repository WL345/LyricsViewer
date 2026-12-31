package com.example.lyricsviewer.lyrics

data class LyricLine(val timeMs: Long, val text: String)

/** Mirrors the states the web version's frontend handles — same edge cases, same fallback order. */
sealed class LyricsFetchState {
    object Idle : LyricsFetchState()
    object Loading : LyricsFetchState()
    object NotFound : LyricsFetchState()
    object Instrumental : LyricsFetchState()
    data class Plain(val text: String) : LyricsFetchState()
    data class Synced(val lines: List<LyricLine>) : LyricsFetchState()
}
