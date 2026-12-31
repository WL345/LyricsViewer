package com.example.lyricsviewer.lyrics

/** Kotlin port of the same LRC parser used in the web app's backend (lyrics_client.py). */
object LrcParser {

    private val TIMESTAMP_REGEX = Regex("""\[(\d{2}):(\d{2})\.(\d{2,3})]""")

    fun parse(lrcText: String): List<LyricLine> {
        val lines = mutableListOf<LyricLine>()

        lrcText.lineSequence().forEach { rawLine ->
            val matches = TIMESTAMP_REGEX.findAll(rawLine).toList()
            if (matches.isEmpty()) return@forEach // metadata lines like [ar:...], [ti:...]

            val text = rawLine.replace(TIMESTAMP_REGEX, "").trim()
            if (text.isEmpty()) return@forEach

            for (match in matches) {
                val (minutes, seconds, fraction) = match.destructured
                val fracMs = fraction.padEnd(3, '0').take(3).toInt()
                val timeMs = (minutes.toInt() * 60 + seconds.toInt()) * 1000L + fracMs
                lines.add(LyricLine(timeMs, text))
            }
        }

        return lines.sortedBy { it.timeMs }
    }
}
