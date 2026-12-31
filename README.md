# LyricsViewer

An Android Auto app for car karaoke. It detects the song playing on your phone, looks up its lyrics and highlights the current line on the car's screen. It appears in the car as "Lyric Sync".

## Features

- Detects the current song from other media apps on the phone, such as Spotify or YouTube Music
- Fetches lyrics from [LRCLIB](https://lrclib.net), a free public API that needs no key
- Shows time-synced lyrics: the previous line, the current line (marked with ▶) and the next four
- Shows the track title and artist at the top of the screen
- Says when a song is instrumental or has no lyrics. If only unsynced lyrics exist, it shows the first line
- Mirrors the player's controls and album art through its own media session
- Picks up notification access granted mid-session, with no restart

## How it works

The app is written in Kotlin with the Android for Cars App Library, AndroidX Media and coroutines.

1. Reading the player. Android only lets an app see other apps' media sessions if it has notification access. `MediaWatcher` uses that access to read the track details and playback position, preferring whichever session is playing.
2. Finding lyrics. `LrcLibClient` tries an exact match first, then looser searches, including one with featured artists stripped from the artist name. Search results with synced lyrics and a close song length are preferred.
3. Parsing. `LrcParser` turns LRC timestamps into a sorted list of timed lines.
4. Syncing. Between updates from the player, the app estimates the position from the last reported position and a monotonic clock. It checks twice a second and redraws only when something changes. A 1.5 second offset makes up for reporting lag.

The parser and lookup order were ported from an earlier web version of the project.

## Project layout

All under `app/src/main/java/com/example/lyricsviewer/`:

- `car/`: the Android Auto service, session and lyrics screen
- `media/`: reading and mirroring playback
- `lyrics/`: the API client, parser and data types
- `MainActivity.kt`: the phone screen for granting access

## Running it

1. Open the project in Android Studio and install it on your phone.
2. Open the app and grant notification access.
3. In Android Auto's developer settings, turn on "Unknown sources".
4. Connect to the car, play a song and open Lyric Sync.

## Limitations

This is a personal, sideloaded app that isn't published on the Play Store. It accepts connections from any car host, which would need to be restricted before distributing it.

## Status

The app works and I consider it finished for now. I don't plan to change it unless a future update outside my control, such as a change to Android Auto, breaks something.

Karaoke is for passengers. Drivers should keep their eyes on the road.
