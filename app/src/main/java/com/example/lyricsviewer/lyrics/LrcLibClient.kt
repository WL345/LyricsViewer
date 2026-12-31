package com.example.lyricsviewer.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.abs

/**
 * Client for the free, public LRCLIB API (https://lrclib.net). No API key
 * needed. Same fallback chain as the web backend's lyrics_client.py:
 * exact signature match first, then a fuzzy search, then plain-text lyrics,
 * then an explicit "not found" — never fakes synchronization.
 */
object LrcLibClient {

    private const val BASE_URL = "https://lrclib.net/api"
    private const val USER_AGENT = "personal-lyrics-sync-auto/1.0 (personal use)"

    suspend fun fetchLyrics(
        title: String,
        artist: String,
        album: String?,
        durationMs: Long
    ): LyricsFetchState = withContext(Dispatchers.IO) {
        val durationSec = if (durationMs > 0) (durationMs / 1000).toInt() else null
        val primaryArtist = extractPrimaryArtist(artist)

        val record = tryGet(title, artist, album, durationSec)
            ?: trySearch(title, artist, durationSec)
            ?: (if (primaryArtist != artist) {
                tryGet(title, primaryArtist, album, durationSec)
                    ?: trySearch(title, primaryArtist, durationSec)
            } else null)
            ?: trySearchQuery("$title $primaryArtist", durationSec)
            ?: trySearchQuery(title, durationSec)
            ?: return@withContext LyricsFetchState.NotFound

        if (record.optBoolean("instrumental", false)) {
            return@withContext LyricsFetchState.Instrumental
        }

        val synced = record.optString("syncedLyrics", "")
        if (synced.isNotBlank()) {
            val lines = LrcParser.parse(synced)
            return@withContext if (lines.isNotEmpty()) {
                LyricsFetchState.Synced(lines)
            } else {
                LyricsFetchState.NotFound
            }
        }

        val plain = record.optString("plainLyrics", "")
        if (plain.isNotBlank()) {
            val firstLine = plain.lineSequence().firstOrNull { it.isNotBlank() } ?: plain
            return@withContext LyricsFetchState.Plain(firstLine)
        }

        LyricsFetchState.NotFound
    }

    private fun extractPrimaryArtist(artist: String): String {
        val cleaned = artist.replace(Regex("\\([^)]*\\)|\\[[^]]*]"), "").trim()
        val delimiters = listOf(",", " feat.", " featuring", " & ", " with ", " x ", " vs ")
        var primary = cleaned
        for (delim in delimiters) {
            val index = primary.indexOf(delim, ignoreCase = true)
            if (index != -1) {
                primary = primary.substring(0, index).trim()
            }
        }
        return if (primary.isNotBlank()) primary else artist
    }

    private fun tryGet(title: String, artist: String, album: String?, durationSec: Int?): JSONObject? {
        return try {
            val params = buildString {
                append("track_name=").append(URLEncoder.encode(title, "UTF-8"))
                append("&artist_name=").append(URLEncoder.encode(artist, "UTF-8"))
                if (!album.isNullOrBlank()) {
                    append("&album_name=").append(URLEncoder.encode(album, "UTF-8"))
                }
                if (durationSec != null) append("&duration=").append(durationSec)
            }
            httpGet("$BASE_URL/get?$params")?.let { JSONObject(it) }
        } catch (e: Exception) {
            null
        }
    }

    private fun trySearch(title: String, artist: String, durationSec: Int?): JSONObject? {
        return try {
            val params = buildString {
                append("track_name=").append(URLEncoder.encode(title, "UTF-8"))
                append("&artist_name=").append(URLEncoder.encode(artist, "UTF-8"))
            }
            val body = httpGet("$BASE_URL/search?$params") ?: return null
            val results = JSONArray(body)
            selectBestResult(results, durationSec)
        } catch (e: Exception) {
            null
        }
    }

    private fun trySearchQuery(query: String, durationSec: Int?): JSONObject? {
        return try {
            val params = "q=" + URLEncoder.encode(query, "UTF-8")
            val body = httpGet("$BASE_URL/search?$params") ?: return null
            val results = JSONArray(body)
            selectBestResult(results, durationSec)
        } catch (e: Exception) {
            null
        }
    }

    private fun selectBestResult(results: JSONArray, durationSec: Int?): JSONObject? {
        var best: JSONObject? = null
        var bestHasSynced = false
        var bestDiff = Int.MAX_VALUE

        var bestMatching: JSONObject? = null
        var bestMatchingHasSynced = false
        var bestMatchingDiff = Int.MAX_VALUE

        val durationToleranceSec = 5

        for (i in 0 until results.length()) {
            val item = results.getJSONObject(i)
            val hasSynced = item.optString("syncedLyrics", "").isNotBlank()
            val itemDuration = if (item.has("duration")) item.optInt("duration") else null
            val diff = if (durationSec != null && itemDuration != null) {
                abs(itemDuration - durationSec)
            } else {
                9999
            }

            val better = best == null ||
                (hasSynced && !bestHasSynced) ||
                (hasSynced == bestHasSynced && diff < bestDiff)
            if (better) {
                best = item
                bestHasSynced = hasSynced
                bestDiff = diff
            }

            if (durationSec != null && itemDuration != null && diff <= durationToleranceSec) {
                val betterMatching = bestMatching == null ||
                    (hasSynced && !bestMatchingHasSynced) ||
                    (hasSynced == bestMatchingHasSynced && diff < bestMatchingDiff)
                if (betterMatching) {
                    bmatching = item
                    bestMatchingHasSynced = hasSynced
                    bestMatchingDiff = diff
                }
            }
        }
        return bestMatching ?: best
    }

    private fun httpGet(urlString: String): String? {
        val connection = URL(urlString).openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.setRequestProperty("User-Agent", USER_AGENT)
        connection.connectTimeout = 8000
        connection.readTimeout = 8000
        return try {
            if (connection.responseCode == 200) {
                connection.inputStream.bufferedReader().use { it.readText() }
            } else {
                null
            }
        } finally {
            connection.disconnect()
        }
    }
}
