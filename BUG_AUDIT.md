# Pro File Manager — Full Source Bug Audit

**Repository:** `YanLinnAung98/file`  
**Branch:** `feature/pro-file-manager`  
**Audit date:** 2026-12-16  
**Scope:** Kotlin / Compose UI, SAF browsing, transfer queue, WorkManager worker, storage preflight, cancellation, recovery, preview lifecycle, Android manifest, build workflow.

## Executive status

This audit found multiple reliability and workflow defects in the Phase 5 source. Corrective changes have been committed to this branch. The latest Android CI build and all physical-device tests must pass before these changes can be called verified. A successful compile is not proof of USB/SD or large-file safety.

## Findings and corrective changes

| ID | Severity | Finding | Corrective change | Verification |
|---|---|---|---|---|
| AUD-01 | Critical | Duplicate/stale WorkManager requests could both claim a job while its state was Running, risking concurrent writes to the same temporary file. | Persist a worker owner ID; atomically claim queued jobs; require owner match for progress, finalization, interruption and terminal updates; reject stale retries. | CI pending; duplicate-worker device regression not run. |
| AUD-02 | High | Interrupted jobs could be dropped by the 100-record terminal-history retention rule even though they may need recovery. | Retain Interrupted and DestinationVerified records with active/recoverable jobs. | Source reviewed; recovery test not run. |
| AUD-03 | Critical | A process interruption after destination rename but around Cut source deletion could leave a verified destination while the queue still said Finalizing, causing a retry to misclassify the result. | Persist DestinationVerified before deleting the source; recover that state idempotently; when recovering Finalizing with an existing final file, compare source and destination size/SHA-256 before treating it as the job output. | CI pending; process-kill/finalization test not run. |
| AUD-04 | High | Nested Phone Storage destination URI handling could create a synthetic child tree URI that did not carry the originally granted SAF tree permission. | Persist the original granted tree URI and a relative nested-folder path; resolve each folder from the granted root in the worker. | CI pending; nested folder copy test not run. |
| AUD-05 | Medium | Selected storage roots were not persisted by the UI, so relaunching the app returned users to the folder picker despite persistable SAF grants. | Save source and phone root URIs and restore them on launch; disconnected source reports a reselect/reconnect message. | CI pending; relaunch/permission test not run. |
| AUD-06 | Medium | Rapid folder navigation could allow an older asynchronous scan to finish last and replace newer folder contents. | Add per-pane scan generation tokens; ignore stale results. | CI pending; rapid navigation test not run. |
| AUD-07 | Medium | Copy/Cut could appear enabled when the selection contained folders only, while the action filtered folders out and effectively queued nothing. | Derive file-only selection and disable Copy/Cut unless at least one file is selected; Select All selects files only. | CI pending; UI test not run. |
| AUD-08 | High | Batch preflight was missing from the Phase 5 paste path; individual workers could fail after some files had already entered the queue. | Calculate selected-file total plus 128 MiB reserve before enqueueing; retain worker-side per-file check; make arithmetic overflow-safe. | CI pending; low-storage test not run. |
| AUD-09 | Low | VideoView could outlive the preview dialog lifecycle. | Stop playback when AndroidView is released. | CI pending; repeated open/close test not run. |
| AUD-10 | Medium | Very large size-plus-reserve calculations could overflow a signed Long. | Use subtraction-based capacity comparison and saturating required-size display. | CI pending; boundary test not run. |


| AUD-11 | Medium | Cut recovery could report “source removed” if the SAF provider could not resolve the source URI or the drive was unavailable. | Only report source removal when the provider confirms the document exists and `delete()` returns true; otherwise report that removal could not be confirmed. | Source fix committed as `2cab57236f8d9938f7cd8e61869f70ccd2de193f`; latest CI and provider test pending. |

| AUD-12 | Critical | `saveUnlessCancelled` checked the current WorkManager owner but wrote a stale `workerId` from the job snapshot taken before `markRunning`. This could clear ownership during finalization, preventing the final Completed state from being committed and leaving Cut recovery stuck. | Preserve the current worker ID when writing every worker-owned state update. | Fix committed as `0e1f4f84dc26c03773e78fa2a41912137df77d79`; fresh CI and physical Cut/copy tests pending. |

| AUD-13 | Critical | The temporary file name was derived from the source filename and the worker deleted any existing file with that name before copying. A legitimate user file could be deleted if it matched the predictable temporary name. | Use a unique per-job temporary filename and refuse to proceed if that job's stale partial cannot be deleted. | Fix committed as `c2e39cfc2629e29e5cc7353de243e9e737463bef`; fresh CI and no-data-loss device test pending. |

| AUD-14 | Critical | Queue persistence used `SharedPreferences.commit()` but ignored its Boolean result. The worker could proceed to Cut source deletion even when the durable `DestinationVerified` marker had not been written successfully. | Queue writes now return persistence success; worker finalization checks every critical state write, and retries when durable state cannot be committed instead of deleting source or claiming completion. | Fix commits: `c0f093d9c4a50616603656e3d9b9ee62ddeba485`, `05f571dc74198483a02e6cab25c661597fde0099`, `4f1cf232749d6a0b7835597382cd0bb118c955ca`; fresh CI pending. |

## Remaining product limitations / risks

1. **Physical hardware validation is outstanding.** No USB OTG, SD card, Android OEM, codec, long transfer, low-storage, or reboot test can be honestly marked PASS from this environment.
2. **Interrupted copies restart from byte zero.** Byte-range resume is not implemented.
3. **Paste destination is Phone Storage.** Reverse Phone-to-USB transfer is not implemented.
4. **Folder copy/move is not implemented.** Current Copy/Cut operates on selected files.
5. **Search filters the current folder only.** It is not recursive/global search.
6. **Video playback depends on Android device codecs and provider seek support.** MOV is not universally supported.
7. **Finalization depends on the SAF provider's rename support.** A provider that cannot rename the temporary file will fail safely rather than overwrite an existing file.
8. **Free-space reporting is based on Android's data volume.** A provider may report capacity differently; worker-side checks are best-effort and cannot eliminate all ENOSPC races.
9. **The app does not yet expose a dedicated runtime notification-permission onboarding flow.** Android may restrict notification visibility when POST_NOTIFICATIONS is denied, although WorkManager foreground execution has separate system behavior.
10. **No automated unit/instrumentation test suite currently exercises the queue state machine or SAF provider behavior.**

## Release gate

Do not use this development APK as the only destination for irreplaceable media. Before release, require:

- Latest branch-head GitHub Actions build succeeds and APK artifact matches that exact commit.
- Install/launch/rotate/relaunch tests on the intended Android phone.
- USB OTG and SD browse tests, including persisted grants and reconnect.
- Nested destination folder copy.
- 1 GiB and 3 GiB transfers, plus a greater-than-4-GiB transfer on exFAT.
- Independent full SHA-256 and exact byte-size comparison.
- Copy and Cut behavior, including read-only source and source-delete failure.
- Existing-name conflict and no-overwrite verification.
- Active/queued cancellation, duplicate retry, process death, reboot, and DestinationVerified recovery.
- Low-storage, source disconnect, destination removal, and provider rename failure.
- Preview start/seek/close/reopen with supported and unsupported video samples.

See [DEVICE_TESTING.md](DEVICE_TESTING.md) for the execution checklist and evidence log. All hardware-dependent tests remain NOT RUN until performed on an actual device.
