# Offline Video Player

Android 10+ offline video player (Kotlin, Compose, Media3 ExoPlayer).
Package: `com.yan.videoplayer`. No INTERNET permission — videos stay on the device.

This app lives on branch `app/offline-video-player` of the `file` repository,
separate from the File Manager app on `feature/pro-file-manager`.

## Build
Push to branch `app/offline-video-player`, open the Actions tab, then download
the `video-player-apk` artifact (`app-debug.apk`).

## Included
- Video library from MediaStore with thumbnails, duration, size and folder name
- Search by name or folder
- Playback with 10s seek back/forward, speed and embedded subtitle/audio
  selection from the player controls
- Resume position per video
- Fit / Zoom toggle (no aspect distortion)
- Picture-in-Picture with the video aspect ratio

## Next (not included yet)
Gestures (brightness/volume/double-tap seek), folders view, external
subtitles, playlists, background audio, FFmpeg audio decoders.
