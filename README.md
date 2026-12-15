# Pro File Manager (Android)

Offline-first Android file manager for editors who copy large MP4/MOV footage from USB drives and SD-card readers to phone internal storage.

## Phase 1 + Phase 2 implementation

- Kotlin + Jetpack Compose Android app.
- Android Storage Access Framework folder selection for external source and internal destination.
- Recursive MP4/MOV discovery and multi-file selection.
- Foreground data-sync service for transfers with a persistent system notification.
- 1 MiB streaming buffer; writes to a temporary partial file before final rename.
- SHA-256 is calculated while reading the source and compared with a second read-back of the copied destination.
- Existing destination names are skipped rather than overwritten.
- Transfer status and progress are saved in app preferences for UI refresh.

## Open in Android Studio

1. Clone this repository and check out `feature/pro-file-manager`.
2. Open the repository root in Android Studio (JDK 17 / Android SDK 35).
3. Allow Gradle sync to finish.
4. Connect a physical Android device with USB host/OTG support.
5. Choose the USB / SD card folder as Source and a folder in internal shared storage as Destination.

## Safety and known limitations

This is still a development build and has **not yet been compiled or tested on physical Android devices in this environment**. Do not rely on it as the only copy of irreplaceable footage.

- Foreground service improves transfer continuity while the app is backgrounded, but it is not a durable job queue. A process kill, force-stop, reboot, or unplugged source can interrupt a transfer.
- Automatic resume / retry and cancellation are not implemented yet.
- The SAF provider's support for temporary-file rename varies; if rename fails, the temporary copy is deleted and the source remains untouched.
- SHA-256 read-back verification adds a second full read of every copied file and can take significant time for multi-gigabyte videos.
- Notification permission behavior, USB/SD reader compatibility, low-storage handling, and Android 10–15 behavior require real-device testing.
- Keep the source media connected until the app reports completion. Independently verify important footage and keep the original card until a second backup exists.

## Next milestones

Durable transfer queue and recovery, cancellation/retry, per-file history, free-space preflight, notification permission onboarding, and broad device testing.
