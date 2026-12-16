# Pro File Manager — Phase 5 Physical Device Test Plan

**Build under test:** Pro File Manager Build #100 debug APK  
**Repository:** `YanLinnAung98/file`  
**Branch:** `feature/pro-file-manager`  
**Latest PR-head commit:** `2c4fb42938dab6750f9d885c76175fff53342306`  
**GitHub Actions:** Run #100 / Run ID `49720867438`  
**Build result:** PASS — lint, unit-test task, debug APK build, artifact upload  
**Artifact:** `pro-file-manager-debug-apk` (Artifact ID `16964223906`)  
**Test status:** NOT RUN ON A PHYSICAL ANDROID DEVICE  
**Important:** A successful CI build proves compilation and packaging only. It does not prove that SAF USB/SD access, playback, long transfers, SHA-256, cancellation, recovery, or device-specific behavior works on hardware.

---

## 1. Test environment — fill in before execution

| Field | Actual value |
|---|---|
| Tester / date / time | NOT RECORDED |
| Phone manufacturer / model | NOT RECORDED |
| Android version / API level | NOT RECORDED |
| APK install source / version | Build #100 artifact — `pro-file-manager-debug-apk` |
| Build commit | `2c4fb42938da...` |
| Internal free storage before testing | NOT RECORDED |
| OTG adapter / card reader model | NOT RECORDED |
| USB drive make / capacity / filesystem | NOT RECORDED |
| SD card make / capacity / filesystem | NOT RECORDED |
| Sample file names / formats / exact byte sizes | NOT RECORDED |
| Battery saver / app battery setting | NOT RECORDED |
| Test destination folder | NOT RECORDED |

Use disposable test media and a spare USB/SD device. Keep a second copy of every source file. Never use the only copy of important footage. For a 5 GiB test, the phone must have more than the file size plus the app's 128 MiB safety reserve and additional operating headroom.

## 2. Result vocabulary and evidence rules

Use exactly one status per test:
- **PASS** — every stated acceptance criterion was observed.
- **FAIL** — a reproducible mismatch, crash, data loss, corruption, unsafe state, or misleading success occurred.
- **BLOCKED** — required device, adapter, media, permissions, free space, or test condition was unavailable.
- **NOT RUN** — not attempted yet.

Do not mark tests PASS based only on source-code inspection or CI. Record screenshots / screen recordings, exact file sizes, elapsed time, device and Android version, app messages, and logcat excerpts where possible. For failures, preserve the app history and temporary/final destination state before retrying or cleaning up.

## 3. Safe installation and first launch

| ID | Procedure | Expected result | Status |
|---|---|---|---|
| SETUP-01 | Download the Build #100 artifact, extract `app-debug.apk`, install it on the test phone. | APK installs without package or signature error. | NOT RUN |
| SETUP-02 | Launch the app, grant only permissions requested by Android during actual use. | App opens without crash; no login, account, or network setup is required. | NOT RUN |
| SETUP-03 | Force-stop and relaunch before selecting storage. | App starts cleanly and shows a usable empty/setup state. | NOT RUN |
| SETUP-04 | Deny a storage-tree selection, then retry and grant access. | App explains or handles the missing selection without crashing; picker can be opened again. | NOT RUN |

## 4. Phase 5 dual-pane UI and browsing

The intended layout is two storage panes: portrait uses tabs; landscape places the panes side by side. The source pane is USB/SD; the phone pane is internal storage.

| ID | Procedure | Expected result | Status |
|---|---|---|---|
| UI-01 | Open the app in portrait orientation. | USB/SD and Phone Storage are reachable through two tabs; content is not clipped. | NOT RUN |
| UI-02 | Switch between the two portrait tabs several times. | Correct pane title and folder contents are shown; no crash or stale pane content. | NOT RUN |
| UI-03 | Rotate to landscape. | Source and phone panes appear side by side and remain usable. | NOT RUN |
| UI-04 | Rotate back to portrait while browsing nested folders. | Layout returns to tabs; current folder remains understandable and navigation still works. | NOT RUN |
| UI-05 | Toggle Grid and List modes in each pane. | Both modes render folders/files correctly; names and actions remain accessible. | NOT RUN |
| UI-06 | Browse at least three nested folder levels, then use Up/back navigation. | Correct parent folder is restored at each step. | NOT RUN |
| UI-07 | Browse empty folder, 500+ entries if available, long names, spaces, Burmese/Unicode names, and mixed-case extensions. | No crash; empty state is clear; filenames remain distinguishable and readable. | NOT RUN |
| UI-08 | Search for partial and mixed-case filenames, then clear search. | Search filters the current displayed folder; clearing restores its listing. Do not assume global recursive search. | NOT RUN |
| UI-09 | Change sort order if the UI exposes sorting controls. | Items follow the selected order with no missing/duplicate entries. If no sort control is present, record N/A rather than assuming it exists. | NOT RUN |
| UI-10 | Select several files, use Select All and None, and switch Grid/List. | Selection indicators and selected count remain accurate; no unintended file opens. | NOT RUN |
| UI-11 | Tap a file row/card. | It selects the item; it does not unexpectedly launch the phone's external file manager. | NOT RUN |
| UI-12 | Inspect status text and free-storage display. | Values/messages are readable and do not cover the file list or controls. | NOT RUN |

## 5. USB OTG and SD card access

| ID | Procedure | Expected result | Status |
|---|---|---|---|
| USB-01 | Connect USB flash drive through OTG. Use the source folder picker and grant access to the intended folder. | Android Storage Access Framework picker opens; selected source folder appears in the app. | NOT RUN |
| USB-02 | Browse folders and open files/folders on the USB drive. | Folder contents load; no unrelated storage permission is requested. | NOT RUN |
| USB-03 | Close/reopen the app with the USB still connected. | Persisted SAF permission is usable; no repeated picker prompt unless Android/provider revoked access. | NOT RUN |
| USB-04 | Eject/disconnect USB, then revisit its pane. Reconnect and retry. | Missing-media error is handled without crash; access recovers after reconnect where supported. | NOT RUN |
| SD-01 | Repeat USB-01 to USB-04 using an SD card/card reader. | SD source can be browsed under the same conditions. | NOT RUN |
| SD-02 | Test read-only media or a provider that does not permit delete. | Browsing/copy remains possible; a Cut operation must never claim source deletion if provider refuses it. | NOT RUN |
| MEDIA-01 | Test source media with FAT32 and exFAT if available; record the actual filesystem. | Supported files are readable. FAT32 cannot hold a single file larger than 4 GiB; use exFAT or another suitable filesystem for >4 GiB tests. | NOT RUN |

## 6. In-app video preview

Use the Play/preview action, not just tapping the file row. Preview is implemented with Android VideoView and device codecs; codec/container support varies by phone.

| ID | Procedure | Expected result | Status |
|---|---|---|---|
| PREV-01 | Preview a small, known-good H.264/AAC MP4 from USB. | Video plays inside the app; it does not switch to an external file manager/player. | NOT RUN |
| PREV-02 | Use play/pause, seek, resume, and close. | Controls respond; closing preview stops playback/audio. | NOT RUN |
| PREV-03 | Preview a MOV file known to be supported by the device. | Plays, or displays a clear playback error without crashing. | NOT RUN |
| PREV-04 | Preview an unsupported/corrupt video sample. | Failure is contained and recoverable; app remains usable. | NOT RUN |
| PREV-05 | Disconnect USB while preview is active. | Playback stops/fails gracefully; no crash or permanently blocked UI. | NOT RUN |
| PREV-06 | Open and close preview repeatedly, then preview a second file. | No overlapping audio, stale video, or obvious resource leak. | NOT RUN |
| PREV-07 | Preview a 1–5 GiB video and seek to later positions. | Record startup time, seek behavior, and codec result; do not infer large-file playback support from a small sample. | NOT RUN |

## 7. Copy / Cut / Paste workflow

Phase 5 paste target is **Phone Storage**. Test USB/SD → internal phone storage. Do not assume reverse Phone → USB copy is implemented.

| ID | Procedure | Expected result | Status |
|---|---|---|---|
| CLIP-01 | Select one source file and tap Copy. | Clipboard message confirms one item copied; source remains unchanged. | NOT RUN |
| CLIP-02 | Select multiple files and tap Copy, then switch to Phone Storage and Paste. | Each selected file is queued to the chosen internal destination; no source is removed. | NOT RUN |
| CLIP-03 | Select one file and tap Cut, then Paste to Phone Storage. | Job is treated as move; source is deleted only after destination copy and SHA-256 verification succeed. | NOT RUN |
| CLIP-04 | Cut from read-only USB/SD or provider that refuses deletion. | Destination is still verified; source remains; history/message clearly says source could not be deleted. | NOT RUN |
| CLIP-05 | Paste into a folder containing a same-name file. | Existing destination is not overwritten; job reports a safe skipped/conflict outcome. | NOT RUN |
| CLIP-06 | Cancel a Cut job before successful verification. | Source remains untouched; partial destination is removed; no false move-success message. | NOT RUN |
| CLIP-07 | Select a folder and inspect available actions. | If folder copy/cut is not supported, UI must not silently claim it was queued. Record actual behavior. | NOT RUN |
| CLIP-08 | Copy a file with Burmese/Unicode, spaces, and a long filename. | Name and content are preserved, or a clear provider limitation is reported. | NOT RUN |

## 8. Large-file transfer: 1 GiB, 3 GiB, and 5 GiB

Prepare at least one MP4 and one MOV if possible. Prefer exFAT for files larger than 4 GiB. Record exact bytes rather than rounded “GB”.

| ID | Procedure | Expected result | Status |
|---|---|---|---|
| COPY-01 | Copy a ~1 GiB file from USB/SD to Phone Storage. | Completed; destination exact byte size matches source. | NOT RUN |
| COPY-02 | Copy a ~3 GiB file. | Completed; exact byte size matches; no truncation or crash. | NOT RUN |
| COPY-03 | Copy a ~5 GiB file from a filesystem that supports it. | Completed; exact byte size matches; no 4 GiB overflow/truncation. | NOT RUN |
| COPY-04 | Queue multiple files with combined size near available storage. | Batch preflight blocks insufficient capacity before starting; otherwise files process sequentially. | NOT RUN |
| COPY-05 | Background the app, lock screen, and monitor notification during a long transfer. | Foreground notification remains meaningful; transfer behavior is recorded for the device/OEM. | NOT RUN |
| COPY-06 | Compare source and destination names, sizes, and playable result after transfer. | Destination is intact and can be opened/previewed where codec supports it. | NOT RUN |

## 9. Independent SHA-256 verification

The worker computes SHA-256 from the source stream and reads the temporary destination back for comparison before finalizing. Independently verify the result outside the app.

**Before transfer and after transfer:**
- Windows PowerShell: `Get-FileHash .\\sample.mp4 -Algorithm SHA256`
- macOS/Linux: `shasum -a 256 sample.mp4`
- Compare the full 64-character hash and exact byte size.
- If possible, transfer the destination back to a computer before hashing; otherwise use a trusted on-device hashing utility and record its name/version.

| ID | Procedure | Expected result | Status |
|---|---|---|---|
| HASH-01 | Independently compare source and destination hash for the ~1 GiB file. | Exact SHA-256 and byte-size match. | NOT RUN |
| HASH-02 | Repeat for ~3 GiB and ~5 GiB files. | Exact match for each file. | NOT RUN |
| HASH-03 | Alter a disposable destination copy after transfer and hash it again. | External check shows a mismatch; this confirms the test method detects changed content. It does not imply the app continuously rechecks completed files. | NOT RUN |
| HASH-04 | Inspect app transfer detail/history. | Record whether it reports verification status; do not assume raw hash values are shown in the UI. | NOT RUN |

## 10. Queue, cancellation, retry, and recovery

Interrupted transfers restart from byte zero; this build does not promise byte-level resume. Finalizing is the commit boundary after verification.

| ID | Procedure | Expected result | Status |
|---|---|---|---|
| QUEUE-01 | Queue at least three files. | Jobs execute sequentially; history identifies each file and state. | NOT RUN |
| QUEUE-02 | Cancel a queued job before it starts. | It becomes Cancelled and does not later copy unexpectedly. | NOT RUN |
| CANCEL-01 | Cancel during a large active copy. | Temporary partial file is removed; final file is not marked complete; source remains. | NOT RUN |
| CANCEL-02 | Cancel one item in a multi-file queue. | Only the selected item is cancelled; other jobs follow queue order and remain valid. | NOT RUN |
| CANCEL-03 | Tap Cancel repeatedly, then retry if offered. | No duplicate copy, corrupted final file, or state regression. | NOT RUN |
| CANCEL-04 | Try to cancel when status is Finalizing. | UI does not claim cancellation succeeded after the commit boundary. | NOT RUN |
| RETRY-01 | Disconnect source during transfer, allow failure/retry handling, reconnect, then retry. | Clear failure/recovery state; retry can complete and verify after source returns. | NOT RUN |
| REC-01 | Start a large transfer, force-stop the app during copying, then relaunch. | Queue is reconciled; interrupted job restarts safely from byte zero or reports a clear recoverable state; partial output is not marked Completed. | NOT RUN |
| REC-02 | Start a transfer and reboot during copying. | WorkManager/queue state recovers without false completion or source loss. | NOT RUN |
| REC-03 | Revoke/unmount source access before retry. | Clear permission/media error; no crash or false success. | NOT RUN |
| REC-04 | Queue several files, restart app, inspect queue and history. | Active work and terminal history remain consistent. | NOT RUN |
| REC-05 | Interrupt around finalization only if safely reproducible. | No partial final file is reported Completed; inspect destination and queue history. | NOT RUN |

## 11. Storage and filesystem edge cases

| ID | Procedure | Expected result | Status |
|---|---|---|---|
| SPACE-01 | Attempt a copy with available space below file size + 128 MiB reserve. | Preflight/worker blocks the job with a clear insufficient-storage message. | NOT RUN |
| SPACE-02 | Start with sufficient space, then consume storage during transfer using a separate test process. | Transfer fails safely; partial file is removed and not marked Completed. | NOT RUN |
| SPACE-03 | Free space after a storage failure and retry. | Retry succeeds once sufficient space is available. | NOT RUN |
| SPACE-04 | Select SD/USB as the destination if picker/UI allows it. | App rejects unsupported external destination; internal Phone Storage remains the intended destination. | NOT RUN |
| SPACE-05 | Test destination folder removal/unavailability during transfer. | Useful failure state; no false success or overwrite. | NOT RUN |
| SPACE-06 | Test duplicate filename conflict with an existing destination file. | Existing file remains byte-for-byte unchanged. | NOT RUN |
| SPACE-07 | Test a source file that changes size or becomes unreadable during transfer. | Worker does not mark it Completed; error/retry state is recorded. | NOT RUN |

## 12. Lifecycle, notifications, and usability

| ID | Procedure | Expected result | Status |
|---|---|---|---|
| LIFE-01 | Rotate during browsing, preview, and transfer. | No crash; queue state remains intact. | NOT RUN |
| LIFE-02 | Lock screen for 10+ minutes during transfer. | Transfer and notification behavior are stable within Android/OEM restrictions. | NOT RUN |
| LIFE-03 | Test Android notification permission behavior on Android 13+. | If notification permission is denied, transfer behavior and user feedback remain understandable; record whether notification is visible. | NOT RUN |
| LIFE-04 | Enable battery saver / OEM battery restriction and repeat a medium transfer. | Record whether OS throttles/stops work; app recovers safely if interrupted. | NOT RUN |
| LIFE-05 | Rapidly navigate tabs, switch Grid/List, search, and open/close preview. | UI remains responsive; no crash or stale selection. | NOT RUN |
| LIFE-06 | Test Burmese filenames and system font scaling/accessibility size. | Essential controls and filenames remain usable and not clipped beyond recognition. | NOT RUN |

## 13. Execution log template

Copy for every test performed:

```text
Test ID:
Date/time:
Tester:
Phone model:
Android version / API:
APK build / commit:
USB or SD model / filesystem:
Source URI type (USB / SD / internal):
Source filename:
Source size (exact bytes):
Destination path:
Free space before:
Steps performed:
Observed result:
Expected result:
Status (PASS / FAIL / BLOCKED / NOT RUN):
Elapsed time:
App queue state / message:
Source SHA-256:
Destination SHA-256:
Screenshot / screen recording:
Logcat / error:
Follow-up issue:
```

## 14. Defect severity

- **Critical:** data loss, source deleted before verified copy, corrupted output marked Completed, silent overwrite, or repeatable crash causing unsafe operation.
- **High:** 1–5 GiB truncation, SHA-256 mismatch, unsafe cancellation/recovery, queue corruption, or inability to browse supported USB/SD media.
- **Medium:** video preview lifecycle issue, wrong pane/navigation, inaccurate selection, misleading progress, or recoverable error with poor feedback.
- **Low:** cosmetic spacing, minor wording, or non-blocking performance issue.

## 15. Evidence-based status at checklist preparation

| Area | Status | Evidence |
|---|---|---|
| Current source / commit | VERIFIED | PR branch head is `2c4fb42938dab6750f9d885c76175fff53342306`; source fixes are committed. |
| Latest Android debug build | PENDING | Run #100 (`49713720070`) is validating the latest PR-head commit, including Android lint and unit-test tasks. |
| Latest APK artifact upload | PENDING | Use only the artifact uploaded by a successful run matching the current PR-head SHA. |
| Portrait tabs / landscape dual pane | NOT RUN | Requires physical device or emulator layout verification. |
| Grid/List interaction | NOT RUN | Requires UI interaction test. |
| Built-in video playback | NOT RUN | Requires actual device codecs and sample files. |
| USB/SD browse and permission persistence | NOT RUN | Requires OTG/card reader and physical media. |
| Copy/Cut/Paste | NOT RUN | Requires device SAF provider and real storage. |
| 1–5 GiB transfer and independent SHA-256 | NOT RUN | Requires suitable media, filesystem, storage headroom, and independent hash tool. |
| Cancellation / retry / recovery | NOT RUN | Requires actual WorkManager execution and process/device interruption. |
| Low-storage / filesystem edge cases | NOT RUN | Requires controlled device storage and test media. |

**Release gate:** Phase 5 is build-verified, not device-tested. Do not label it production-ready until all Critical and High tests pass on the intended Android phone and USB/SD hardware. At minimum, complete browsing, preview, a 1 GiB transfer, a >4 GiB transfer on exFAT, independent SHA-256, Cut safety, cancellation, and restart recovery before release.


---

## 16. Regression tests added after source audit

The following regressions are specifically required for the queue/browser hardening changes. These tests remain **NOT RUN** until exercised on a real device.

| ID | Procedure | Expected result | Status |
|---|---|---|---|
| REG-01 | Select USB and Phone folders, close the app, then relaunch. | Previously granted roots are restored automatically; disconnected USB shows a recoverable message and can be reselected. | NOT RUN |
| REG-02 | Browse to a nested Phone Storage folder (at least 3 levels), queue a copy there, and inspect the exact destination. | Worker uses the original granted tree permission plus the nested relative path; file lands in the selected nested folder. | NOT RUN |
| REG-03 | Rapidly tap Retry twice on one failed job, or reproduce duplicate scheduling in a test build. | Exactly one worker owns the job; no two writers use the same temporary file. | NOT RUN |
| REG-04 | Interrupt a transfer during final rename / immediately after verified rename, then allow WorkManager recovery. | Existing final file is checked against the source when recovering Finalizing; a persisted DestinationVerified state safely completes Cut recovery without deleting source early. | NOT RUN |
| REG-05 | Select a batch larger than available free space (including 128 MiB reserve) and press Paste. | Entire batch is rejected before any job is queued; no partial batch is silently started. | NOT RUN |
| REG-06 | Select a folder only, without selecting any files. | Copy/Cut are disabled; no empty clipboard operation is reported as successful. | NOT RUN |
| REG-07 | Navigate quickly through several folders while list loading is delayed. | Only the latest folder scan result is displayed. | NOT RUN |
| REG-08 | Open video preview, then close the dialog repeatedly. | VideoView playback is stopped/released; no audio continues after close. | NOT RUN |


| REG-09 | Complete a normal Copy and a Cut operation; inspect queue state after each, then force a restart during the verified-finalization window if reproducible. | Worker ownership remains attached through DestinationVerified and Completed updates; normal jobs finish as Completed, and Cut never reports source removal unless deletion is confirmed. | NOT RUN |

| REG-10 | Interrupt Cut after destination verification, then disconnect the USB/SD before recovery. | App must not claim source removal unless the provider confirms deletion; it must say removal could not be confirmed and leave the destination verified. | NOT RUN |

| REG-11 | Before transfer, create a harmless file whose name matches the old predictable partial-file pattern, then copy a different file with the same source base name. | Existing user files must remain untouched; only the current job's unique partial may be cleaned up. | NOT RUN |

| REG-12 | If a test build can simulate a SharedPreferences commit failure during enqueue/finalization, trigger it; otherwise inspect logcat while device storage is critically low. | App must not start unpersisted jobs or delete Cut source unless DestinationVerified was durably saved; job retries or reports a clear recoverable error. | NOT RUN |

## 17. Source-audit notes

- Queue worker ownership is persisted per WorkManager request ID. State updates are accepted only from the current owner; duplicate/stale workers cannot update progress or overwrite terminal states.
- Interrupted jobs are retained alongside active queue entries rather than being counted among the 100 terminal-history records.
- A verified destination marker is persisted before deleting a Cut source. This gives recovery a durable commit point after destination verification.
- SAF folder selection is persisted and restored on relaunch. Nested destination folders are represented as a relative path under the original granted tree URI, avoiding a synthetic child-tree URI that may not carry the original grant.
- Batch preflight checks the selected file sizes plus the 128 MiB reserve before enqueueing. The worker still performs its own per-file check.
- Source-code inspection and CI do not replace physical-device testing. All tests above must be recorded with evidence.


## 18. Build #100 artifact and internal-storage-specific test additions

**Build #100 evidence (CI only):**
- Run: https://github.com/YanLinnAung98/file/actions/runs/49720867438
- Run ID: `49720867438`; commit: `2c4fb42938dab6750f9d885c76175fff53342306`
- CI job `assemble`: lint/unit-test task, debug APK build, and artifact upload all completed successfully.
- Artifact: `pro-file-manager-debug-apk`, ID `16964223906`, ZIP size 16,409,071 bytes.
- Extracted APK: `app-debug.apk`, size 16,877,850 bytes.
- APK SHA-256 (computed from the downloaded artifact's extracted APK):
  `94fe578d889e5db91364cd154ab238a795f0957317546f09c1b00d9f60ad8e5d`
- Artifact download: https://github.com/YanLinnAung98/file/actions/runs/49720867438/artifacts/16964223906

**Important implementation observation:** The current browser Delete action calls the delete operation immediately; source audit did not find a confirmation dialog. The Delete-confirmation gap has since been addressed in source: Delete now opens a separate confirmation dialog that names the target, distinguishes file/folder, warns that folder contents are included, and requires an explicit destructive confirmation. This is source-level implementation evidence only; device interaction remains **NOT RUN**. Use disposable test data. Rename interaction should also be checked for invalid names, empty names, duplicate names, and cancellation.

### Internal Storage root and protected paths

| ID | Procedure | Expected result | Status |
|---|---|---|---|
| INT-ROOT-01 | Fresh install; choose Internal Root / Grant All Files; grant Android's All files access in Settings; return to app. | App opens the shared internal-storage root and lists accessible folders. | NOT RUN |
| INT-ROOT-02 | Force-stop/relaunch after granting access. | Root remains accessible without selecting a SAF folder again. | NOT RUN |
| INT-ROOT-03 | Deny All files access, then use the available SAF phone-folder selection. | App handles denial gracefully and uses only the selected SAF tree. | NOT RUN |
| INT-ROOT-04 | Revoke All files access in Settings while app is stopped, then relaunch. | No crash; app falls back to an allowed selection flow and does not assume permission remains. | NOT RUN |
| INT-ROOT-05 | Browse Downloads, DCIM, Pictures, Movies, Music, Documents and other visible shared folders. | Accessible public folders can be listed and navigated. | NOT RUN |
| INT-PROTECT-01 | Attempt to browse into `Android/data` and `Android/obb` through every available navigation route. | Access is blocked with a clear explanation; no child contents are exposed. | NOT RUN |
| INT-PROTECT-02 | Attempt Rename, Delete, Copy/Cut destination, and transfer into protected paths. | Protected paths are rejected for every mutating action. | NOT RUN |
| INT-PROTECT-03 | Try path traversal / crafted relative path outside shared storage using a test build or instrumentation. | Canonical-path validation rejects the escape. | NOT RUN |

### Rename and Delete safety

| ID | Procedure | Expected result | Status |
|---|---|---|---|
| FILE-RENAME-01 | Rename a disposable file to a new valid name. | Name changes; file bytes and size remain unchanged. | NOT RUN |
| FILE-RENAME-02 | Rename a disposable folder containing nested files. | Folder and contents remain accessible under the new name. | NOT RUN |
| FILE-RENAME-03 | Try empty, whitespace-only, separator-containing, reserved/invalid, and duplicate names. | Invalid input is rejected; existing items are not overwritten. | NOT RUN |
| FILE-RENAME-04 | Cancel rename after opening the dialog. | Original name remains unchanged. | NOT RUN |
| FILE-DELETE-01 | Tap Delete on a disposable file. | A confirmation dialog must show the item name and require explicit confirmation before deletion. | NOT RUN — implementation gap: current source audit indicates Delete is immediate |
| FILE-DELETE-02 | Tap Delete on a disposable folder with nested contents. | Confirmation clearly identifies folder deletion and consequences; cancel preserves all contents. | NOT RUN — implementation gap |
| FILE-DELETE-03 | Confirm deletion of a disposable file/folder. | Only the confirmed target is deleted; app reports failure if provider refuses. | NOT RUN |
| FILE-DELETE-04 | Attempt deletion inside `Android/data` or `Android/obb`. | Operation is blocked. | NOT RUN |

### Build #100 execution record — current evidence

| Area | Status | Evidence / limitation |
|---|---|---|
| CI lint task | PASS | Build #100 assemble job step completed successfully. |
| CI unit-test task | PASS | Gradle unit-test task completed successfully; this is not proof of device behavior. |
| Debug APK build | PASS | Artifact contains `app-debug.apk` (16,877,850 bytes). |
| Artifact upload | PASS | Artifact ID `16964223906`; not expired at verification time. |
| APK SHA-256 | VERIFIED | Computed from extracted APK: `94fe578d889e5db91364cd154ab238a795f0957317546f09c1b00d9f60ad8e5d`. |
| Install / first launch | NOT RUN | No Android device or emulator session evidence available. |
| Internal root / All files access | NOT RUN | Requires Android Settings permission flow on a device/emulator. |
| Rename / Delete interaction | NOT RUN | UI interaction not executed; Delete confirmation is a known source-audit gap. |
| USB OTG / SD | NOT RUN | Requires physical removable media and adapter. |
| Video preview | NOT RUN | Requires device codec playback. |
| 1 GiB / 3 GiB / 5 GiB transfers | NOT RUN | Requires real storage, sufficient free space, and suitable filesystem. |
| Independent transfer SHA-256 | NOT RUN | APK hash above is not a transfer-integrity test. |
| Cut safety / cancellation / retry / restart recovery | NOT RUN | Requires real WorkManager execution and controlled interruptions. |
| Low-storage / filesystem edge cases | NOT RUN | Requires controlled device conditions. |

**Do not interpret this document's test procedures as completed tests.** All device rows remain NOT RUN until the execution log contains actual device identity, exact actions, observations, and supporting evidence. Build #100 is CI/build verified only.


---

## 19. Delete / Rename / protected-path hardening follow-up (Build #101+)

Source changes committed to `feature/pro-file-manager`:
- Delete now opens a separate confirmation dialog showing the selected name and whether it is a file or folder. Folder deletion explicitly warns that contents are included. The user must choose **Delete permanently**; **Keep item**, outside-tap, and Back dismiss without deleting.
- Rename now validates empty/whitespace names, dot segments, path separators, NUL/control characters, names longer than 255 characters, unchanged names, and case-insensitive duplicate sibling names. Provider rename failure is reported.
- `Android/data` and `Android/obb` checks now recognize SAF `content://` document/tree IDs as well as canonical `file://` paths. The policy covers primary shared storage and removable-storage volume IDs.
- Protected source and destination checks are enforced in the transfer worker as well as the browser UI; Cut source deletion refuses protected SAF documents.
- All-files permission settings use the app-specific Settings page when available and fall back to the general All files access Settings page. If permission is denied, the Files screen offers SAF selection of an accessible primary Phone folder rather than trapping the user in the permission screen.

**Latest source commit at checklist update:** `15bc09d3e6f1a0e81226e7882ba88643fa48300a`.

| Check | Status | Evidence / limitation |
|---|---|---|
| Delete confirmation source implementation | SOURCE REVIEWED | Separate file/folder confirmation and non-destructive cancel/dismiss paths are present in MainActivity. UI behavior not exercised. |
| Rename validation policy | UNIT TEST ADDED | Pure Kotlin policy tests cover blank, whitespace, traversal/separators, duplicate names, unchanged name, and valid rename. Await CI result. |
| SAF Android/data and Android/obb policy | UNIT TEST ADDED | Document-ID and primary/removable-volume path tests added. Await CI result. |
| Transfer worker protected SAF source/destination guard | SOURCE REVIEWED | Worker rejects protected source/destination document IDs and refuses protected Cut source deletion. Device/provider behavior NOT RUN. |
| Internal Root permission Settings flow | SOURCE REVIEWED | App-specific/general Settings fallback and SAF folder selection after denial are wired. Actual Settings grant/deny/revoke cycle NOT RUN. |
| Install / launch / Delete / Rename UI tests | NOT RUN | Requires Android device or emulator. |
| USB OTG / SD / video / 1–5 GiB transfer / independent SHA-256 | NOT RUN | Requires physical device and media. |
| Cut / cancellation / retry / restart recovery / storage edge cases | NOT RUN | Requires controlled Android device testing. |

**Evidence rule:** CI success can establish compilation and unit-test results only. It cannot convert any physical-device row above from NOT RUN to PASS.
