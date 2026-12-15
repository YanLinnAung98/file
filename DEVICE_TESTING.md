# Pro File Manager — Phase 4 Device Test Plan & Results

**Build under test:** Phase 4 debug APK  
**Repository:** `YanLinnAung98/file`  
**Branch:** `feature/pro-file-manager`  
**Build commit:** `e4ca21d8acae5fd5b5c3c32129d484f4c33551ae`  
**Build:** GitHub Actions Run #33 / Run ID `49573871471`  
**Artifact:** `pro-file-manager-debug-apk`  
**Test status:** NOT RUN ON A PHYSICAL ANDROID DEVICE  
**Important:** CI build success is not evidence that USB/SD, playback, large-file I/O, cancellation, or recovery works on a real device. Fill in the result fields only after performing each test on hardware.

## 1. Test environment record

Complete this before testing:

| Field | Value |
|---|---|
| Tester / date / time | Pending |
| Phone manufacturer / model | Pending |
| Android version / API level | Pending |
| Available internal storage before test | Pending |
| USB OTG adapter / card reader model | Pending |
| USB drive make / capacity / filesystem | Pending |
| SD card make / capacity / filesystem | Pending |
| Source media formats | Pending (MP4 / MOV) |
| APK version / commit | Phase 4 / `e4ca21d8...` |
| Battery optimization setting | Pending |
| Test destination folder | Pending |

Use a spare USB drive or SD card and non-valuable test videos. Keep the originals untouched until every copied file has been independently verified. Do not use the only copy of important footage.

## 2. Result vocabulary

For every test record one of:
- **PASS** — all stated acceptance criteria met.
- **FAIL** — reproducible mismatch, crash, data loss, corruption, or unsafe state.
- **BLOCKED** — hardware, permission, or test prerequisite unavailable.
- **NOT RUN** — not yet attempted.

Attach evidence where possible: screenshot, screen recording, Android version, file sizes, elapsed time, app message, and relevant logcat excerpt. Do not mark an unperformed test as PASS.

## 3. USB / SD folder browsing

| ID | Test procedure | Expected result / acceptance criteria | Result |
|---|---|---|---|
| USB-01 | Connect a USB flash drive through OTG. Open the source-folder picker and select the intended folder. | Android SAF picker opens; selected folder is shown as source; app does not request unrelated access. | NOT RUN |
| USB-02 | Browse folders with nested directories (at least 3 levels). Enter a folder, then navigate back to its parent. | Correct folder contents shown; parent navigation works; no crash or accidental selection loss. | NOT RUN |
| USB-03 | Browse a folder containing MP4, MOV, JPG, TXT, and subfolders. | Only supported video files appear in the video list; folders remain navigable; unrelated files are not queued. | NOT RUN |
| USB-04 | Disconnect and reconnect the USB drive after granting folder access; reopen the app. | Valid persisted SAF access remains usable when Android/device supports it; unavailable media produces a clear recoverable error, not a crash. | NOT RUN |
| SD-01 | Repeat USB-01 to USB-04 with an SD card and card reader. | Same behavior as USB; SD source is readable. | NOT RUN |
| BROWSE-01 | Test empty folder, folder with many entries (500+ if available), long filenames, Burmese/Unicode names, and names with spaces. | No crash or truncation that makes files indistinguishable; empty state is clear; navigation remains responsive. | NOT RUN |
| BROWSE-02 | Change sort order: name ascending/descending, largest/smallest, newest/oldest. | Order matches the selected sort; no item disappears or becomes duplicated. | NOT RUN |
| BROWSE-03 | Search for a video in the current folder, including partial and mixed-case names. | Matching current-folder items appear; clearing search restores the folder listing. Note: Phase 4 search is current-folder only, not global recursive search. | NOT RUN |
| BROWSE-04 | Select files, visit another folder, then return. | Selection behavior is consistent and visible. Record any stale or unexpected cross-folder selection. | NOT RUN |

## 4. Video preview

| ID | Test procedure | Expected result / acceptance criteria | Result |
|---|---|---|---|
| PREV-01 | Preview a small MP4 from USB. | Video opens and plays; play/pause and seek controls respond. | NOT RUN |
| PREV-02 | Preview a MOV file known to be supported by the phone's Android media codecs. | Playback succeeds or a clear unsupported-format error is shown; app does not crash. | NOT RUN |
| PREV-03 | Pause, seek, resume, and close the preview dialog. | Controls work; closing preview stops playback/audio; opening another preview does not overlap audio. | NOT RUN |
| PREV-04 | Disconnect the source while preview is open. | Playback fails gracefully; no app crash or stuck UI. | NOT RUN |
| PREV-05 | Preview a large 1–5 GB video and seek to later portions. | Playback/seek behavior is recorded; no claim of support until tested with the actual codec/container and device. | NOT RUN |

## 5. Large-file transfer (1–5 GB)

Prepare known test files at approximately 1 GiB, 3 GiB, and 5 GiB. Record exact byte sizes, source hashes, destination hashes, phone free space, USB/SD filesystem, and elapsed time. Use at least one MP4 and one MOV if available.

| ID | Test procedure | Expected result / acceptance criteria | Result |
|---|---|---|---|
| COPY-01 | Copy one approximately 1 GiB video from USB to internal storage. | Job completes; destination exists; exact byte size matches source; independently calculated SHA-256 matches. | NOT RUN |
| COPY-02 | Copy one approximately 3 GiB video. | Same as COPY-01; no truncation, zero-byte output, or app crash. | NOT RUN |
| COPY-03 | Copy one approximately 5 GiB video. | Same as COPY-01; enough free space is available; no 32-bit size/overflow issue. | NOT RUN |
| COPY-04 | Select multiple videos whose combined size is large; start batch transfer. | Preflight rejects insufficient space before copying; otherwise queue processes files sequentially and each file verifies. | NOT RUN |
| COPY-05 | Copy a file when a destination file with the same name already exists. | Existing destination is not silently overwritten; conflict is reported safely. | NOT RUN |
| COPY-06 | Copy files with spaces, Unicode/Burmese characters, very long names, and uppercase extensions (e.g. .MP4/.MOV). | Names and file contents are preserved; supported extension matching behaves consistently. | NOT RUN |
| COPY-07 | Observe progress during a long transfer and background the app. | Progress/foreground notification remains meaningful; transfer continues according to Android OS policy. Record OEM battery restrictions. | NOT RUN |

## 6. SHA-256 integrity verification

The app implementation computes SHA-256 while reading the source and then reads the destination back for comparison. Validate independently rather than relying only on the app's Completed state.

1. On a computer, calculate the source file hash before transfer:
   - Windows PowerShell: `Get-FileHash .\\sample.mp4 -Algorithm SHA256`
   - macOS/Linux: `shasum -a 256 sample.mp4`
2. Transfer the file using the app.
3. Copy the destination file back to the computer or connect the phone to the computer and calculate its SHA-256.
4. Compare the full 64-character hexadecimal hashes and exact byte sizes.
5. Repeat for the 1 GiB, 3 GiB, and 5 GiB samples.

| ID | Test procedure | Expected result / acceptance criteria | Result |
|---|---|---|---|
| HASH-01 | Independently compare source and destination SHA-256 for 1 GiB file. | Exact hash and byte-size match. | NOT RUN |
| HASH-02 | Repeat for 3 GiB and 5 GiB files. | Exact hash and byte-size match for each file. | NOT RUN |
| HASH-03 | Use a deliberately damaged test copy as the source (not the original) or alter destination after completion, then re-check externally. | External hash mismatch is detected by the test process. Do not assume the app continuously revalidates completed files. | NOT RUN |
| HASH-04 | Record whether the app exposes checksum values or only reports verification status. | Document actual UI behavior; do not infer an on-screen hash if none is displayed. | NOT RUN |

## 7. Cancellation and queue safety

Cancel tests should use disposable test files. The worker treats Finalizing as the commit boundary: cancellation is expected to be available while Queued/Running, but not after Finalizing begins.

| ID | Test procedure | Expected result / acceptance criteria | Result |
|---|---|---|---|
| CANCEL-01 | Cancel a queued item before it starts. | Item becomes Cancelled; it does not later copy unexpectedly. | NOT RUN |
| CANCEL-02 | Cancel during an active large-file copy. | Partial temporary file is removed; final destination is not presented as a completed file; queue remains usable. | NOT RUN |
| CANCEL-03 | Cancel one item in a multi-file queue. | Only the selected item is cancelled; later queued items follow the documented queue behavior. | NOT RUN |
| CANCEL-04 | Attempt cancellation while status is Finalizing. | UI does not offer a misleading successful cancellation; final commit completes or reports a real error. | NOT RUN |
| CANCEL-05 | Rapidly tap Cancel repeatedly and immediately retry. | No duplicate worker, corrupted final file, or status regression (e.g. Cancelled changing back to Completed). | NOT RUN |

## 8. Recovery / interruption

Important implementation behavior: interrupted copies restart from byte zero; this build does not promise byte-for-byte resume.

| ID | Test procedure | Expected result / acceptance criteria | Result |
|---|---|---|---|
| REC-01 | Start a large transfer, force-stop the app during copying, then reopen it. | Active job is recovered/reconciled; interrupted work restarts safely from the beginning or reports a clear recoverable state; no partial file is marked Completed. | NOT RUN |
| REC-02 | Start a transfer, reboot the phone, then reopen the app. | WorkManager/queue state is reconciled; no false Completed status; retry/recovery behavior is clear. | NOT RUN |
| REC-03 | Disconnect USB/SD during transfer, wait for failure, reconnect, then Retry. | Error is recorded; Retry works after source is available; destination hash matches source. | NOT RUN |
| REC-04 | Remove source permission or unmount media before retry. | Clear permission/media error; no crash or false success. | NOT RUN |
| REC-05 | Interrupt during the Finalizing window if it can be safely reproduced. | No partial final file is reported as Completed; inspect destination and history carefully. | NOT RUN |
| REC-06 | Queue several files, kill/restart the app, then inspect history and queue order. | Active queue items are retained; completed/cancelled terminal history remains consistent. | NOT RUN |

## 9. Storage and filesystem edge cases

| ID | Test procedure | Expected result / acceptance criteria | Result |
|---|---|---|---|
| SPACE-01 | Attempt a transfer when free space is less than selected file size plus the app's 128 MiB reserve. | Batch preflight blocks the transfer before copying and explains insufficient space. | NOT RUN |
| SPACE-02 | Start with adequate space, then consume phone storage during transfer using a separate test process. | Worker fails safely; partial file is not marked complete; app reports a useful error. | NOT RUN |
| SPACE-03 | Test a nearly full destination volume and then free space and retry. | Retry succeeds after space is available; no stale failure state. | NOT RUN |
| SPACE-04 | Choose an SD card as destination if the UI exposes that path. | App rejects it; destination must be internal primary shared storage. | NOT RUN |
| SPACE-05 | Test a USB/SD source formatted as exFAT, FAT32, and (if available) NTFS. | Read access is validated per device/Android support. FAT32 cannot store a single file larger than 4 GiB; record filesystem limitation rather than treating it as an app defect. | NOT RUN |
| SPACE-06 | Test a file larger than 4 GiB from a filesystem that supports it (e.g. exFAT). | Exact size and hash match; no 4 GiB truncation. | NOT RUN |
| SPACE-07 | Test destination filename collision and a destination folder that becomes unavailable. | No overwrite or false success; actionable error. | NOT RUN |

## 10. Crash, lifecycle, and usability checks

| ID | Test procedure | Expected result / acceptance criteria | Result |
|---|---|---|---|
| LIFE-01 | Rotate screen / change orientation during browsing, preview, and transfer. | No crash; queue state remains intact. | NOT RUN |
| LIFE-02 | Navigate away from preview and reopen it several times. | No overlapping playback/audio or obvious resource leak. | NOT RUN |
| LIFE-03 | Lock screen during a transfer and leave it for 10+ minutes. | Foreground notification and transfer behavior remain consistent with Android background limits. | NOT RUN |
| LIFE-04 | Deny or revoke a requested permission, then retry folder selection. | Clear explanation and recovery path; no crash. | NOT RUN |
| LIFE-05 | Test on the oldest and newest Android versions available to the project. | Record API level and behavior; verify SAF and foreground-service compatibility. | NOT RUN |

## 11. Per-test execution log

Copy this block for each executed test:

```text
Test ID:
Date/time:
Device / Android version:
USB or SD device / filesystem:
Source filename:
Source size (bytes):
Destination free space before:
Steps performed:
Observed result:
Expected result:
PASS / FAIL / BLOCKED:
Screenshot or recording:
Logcat / error message:
Source SHA-256:
Destination SHA-256:
Follow-up issue:
```

## 12. Defect severity guide

- **Critical:** data loss, source modified/deleted, corrupted output marked Completed, overwrite of existing user data, or repeatable app crash that prevents safe use.
- **High:** large-file truncation, checksum mismatch, unsafe cancellation/recovery, queue state corruption, or inability to access supported USB/SD media.
- **Medium:** preview lifecycle issue, wrong sorting/search results, stale selection, misleading progress, or recoverable errors without useful messages.
- **Low:** cosmetic alignment, minor wording, or non-blocking performance issue.

## 13. Current evidence-based status

| Area | Status | Evidence |
|---|---|---|
| Android debug build | PASS | GitHub Actions Run #33 succeeded for commit `e4ca21d8...`. |
| APK artifact upload | PASS | Artifact `pro-file-manager-debug-apk` was reported uploaded by Run #33. |
| USB/SD browsing on hardware | NOT RUN | No physical Android device/OTG/card-reader session is available to this test record. |
| Video preview on hardware | NOT RUN | Requires real device and sample media. |
| 1–5 GiB transfer | NOT RUN | Requires real device, suitable source filesystem, and sufficient internal storage. |
| Independent SHA-256 comparison | NOT RUN | Requires transferred output and independent hash calculation. |
| Cancellation / recovery | NOT RUN | Requires real WorkManager execution and process/device interruption. |
| Storage edge cases | NOT RUN | Requires controlled device storage and filesystem test setup. |

**Release gate:** Do not call Phase 4 device-tested or production-ready until all critical/high-risk tests pass on at least one real Android phone, and large-file/hash tests pass on the intended USB/SD hardware. Record failures before making fixes; rerun the affected tests after each fix.
