# Pro File Manager (Android)

Offline-first Android file manager for safely copying large MP4/MOV camera footage from USB drives and SD-card readers to internal storage.

## Phase 1 starter

Includes Android Storage Access Framework folder selection, recursive MP4/MOV discovery, multi-file selection, streaming copy using a 1 MiB buffer, a temporary partial filename, copied-byte-count verification, and protection against overwriting existing destination filenames.

## Open in Android Studio

1. Clone this repository and switch to `feature/pro-file-manager`.
2. Open the repository root in Android Studio.
3. Allow Gradle sync to finish.
4. Connect an Android device with USB host/OTG support, attach a USB drive or SD-card reader, and grant folder access in the Android picker.

## Important: not production-ready yet

- No foreground transfer service or persistent transfer queue.
- No reliable resume after app/process/device interruption.
- No SHA-256 read-back verification yet (size check only).
- USB/SD-card compatibility and Android-version coverage require real-device testing.
- Keep the source card connected until each transfer reports completion; independently verify important footage.

## Next milestones

Durable foreground transfer engine, cancellation/retry, SHA-256 verification, detailed per-file transfer history, low-storage handling, and extensive USB/device testing.
