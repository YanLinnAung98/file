# Pro File Manager (Android)

Offline-first Android file manager for editors who copy large MP4/MOV footage from USB drives and SD-card readers to phone internal storage.

## Phase 1–3 implementation

- Kotlin + Jetpack Compose Android app.
- Android Storage Access Framework folder selection for external source and primary internal shared-storage destination (non-primary SD-card destinations are rejected).
- Recursive MP4/MOV discovery and multi-file selection.
- Per-file durable queue persisted locally; WorkManager stores scheduled work in its own database and re-schedules eligible work after process/device restart.
- Sequential queue processing so large video copies do not compete for internal storage at the same time.
- Foreground data-sync notification and live progress updates.
- 1 MiB streaming buffer; writes to a temporary partial file before final rename.
- SHA-256 is calculated while reading the source and compared with a second read-back of the copied destination.
- Existing destination filenames are skipped rather than overwritten.
- Cancel marks one file as cancelled and removes its partial copy without cancelling later queue items.
- Retry is available for failed, interrupted, or cancelled jobs; transient errors also receive up to two automatic retries.
- Free-space preflight checks the selected batch against internal data-volume availability and keeps a 128 MiB reserve; each worker re-checks before copying.
- Transfer history stores filename, size, state, progress, message, timestamp, and retry count (last 100 records).

## Open in Android Studio

1. Clone this repository and check out `feature/pro-file-manager`.
2. Open the repository root in Android Studio (JDK 17 / Android SDK 35).
3. Allow Gradle sync to finish.
4. Connect a physical Android device with USB host/OTG support.
5. Choose the USB / SD card folder as Source and a folder in internal shared storage as Destination.

## Build verification

A GitHub Actions workflow at `.github/workflows/android-build.yml` runs `gradle :app:assembleDebug` with JDK 17, Gradle 8.9, and Android SDK 35 on pushes and pull requests. Check the Actions tab for the actual build result; a workflow file being present does not mean a build has already passed.

## Safety and known limitations

This is a development build and must pass CI and real-device tests before being trusted with irreplaceable footage.

- WorkManager provides durable scheduling, but Android force-stop behavior, OEM battery restrictions, reboot recovery, and external-media availability must be tested on target phones. If the USB/SD source is disconnected, the job can fail; reconnect it and use Retry.
- A process interruption may leave a hidden temporary file; the next attempt removes the matching temporary file before starting again.
- The free-space estimate uses Android's internal data volume. SAF providers may report storage differently, so the check is conservative guidance, not a guarantee against ENOSPC.
- The SAF provider's support for temporary-file rename varies. If rename fails, the app reports failure and does not overwrite an existing destination file.
- SHA-256 read-back verification adds a second full read of every copied file and can take significant time for multi-gigabyte videos.
- Android 14/15 foreground-service rules, notification permission behavior, USB/SD reader compatibility, low-storage handling, and different OEM battery policies require physical-device testing.
- Keep the source media connected until the app reports completion. Independently verify important footage and keep the original card until a second backup exists.

## Phase 3 test checklist

- Queue several large files and confirm they run sequentially.
- Background the app and confirm the foreground notification and progress continue.
- Reopen the app and confirm queue/history state is restored.
- Reboot during a test copy, reconnect the source, and verify the job resumes or is clearly marked for retry.
- Cancel a running job and confirm its partial file is removed while later queue items continue.
- Cancel a queued job and confirm later jobs still run.
- Fill internal storage close to the reserve threshold and confirm the app refuses a batch that will not fit.
- Simulate source removal and confirm a useful failure is recorded and Retry works after reconnecting.
- Verify SHA-256 completion and compare the resulting video with the source.

## Next milestones

CI build fixes, permission onboarding, durable recovery tests on physical devices, better per-file diagnostic details, and production hardening.


### Phase 3 concurrency hardening
- Queue workers now claim only jobs currently in the Queued state; progress updates and finalization require the expected prior state.
- Cancel is an atomic state transition and is accepted only while Queued or Running. Finalizing is the commit boundary, so the UI no longer reports cancellation after verification has entered the final rename step.
- Worker retry/failure updates use an atomic guard so a late error cannot overwrite a user cancellation.
- CI has passed for the earlier Phase 3 revision and the latest concurrency hardening is being rebuilt. Physical USB/SD and large-file device tests remain required.


### Recovery and queue-retention follow-up
- On WorkManager re-entry after an Android process interruption, jobs left in Running, Interrupted, or Finalizing can be reclaimed by the worker. The file restarts from byte zero; partial temporary output is removed before copying again.
- Android/WorkManager cancellation is recorded as Interrupted unless the user already explicitly cancelled the job. This keeps system interruption distinct from user intent.
- Active queue records are retained even when the history grows; the app keeps the newest 100 terminal history records in addition to all active jobs, preventing old queued work from losing its persisted job record.
