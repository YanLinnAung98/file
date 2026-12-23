# Luma Player

Offline Android video player (Kotlin, Media3 ExoPlayer). Package: `com.luma.player`.
No INTERNET permission — videos stay on the device.

This app lives on branch `app/offline-video-player` of the `file` repository,
separate from the File Manager app on `feature/pro-file-manager`.
It replaces the earlier Offline Video Player v0.1 on this branch.

## Build
Push to branch `app/offline-video-player`, open the Actions tab, then download
the `video-player-apk` artifact (`app-debug.apk`).

## Included
- Video grid with thumbnails, duration badges and watch-progress bars
- Tabs: Videos / Folders / Continue / Favorites, plus search and sorting
- Long-press menu: favorite, details, share, clear watch progress
- Playback queue (next/previous), resume position per video
- Gestures: double-tap seek, swipe seek / brightness / volume, long-press 2x
- External subtitles (SRT / VTT / ASS), embedded subtitle and audio selection
- Fit / Zoom / Stretch, rotate, repeat, mute, sleep timer, screen lock
- Picture-in-Picture, and opening videos from other apps (VIEW intent)
