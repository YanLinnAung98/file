package com.profilemanager

import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.provider.DocumentsContract
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import androidx.core.app.NotificationCompat
import androidx.documentfile.provider.DocumentFile
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.Data
import java.security.MessageDigest
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// 4 MiB copy/verify buffer (was 1 MiB): fewer read/write/digest calls and
// fewer DocumentsProvider round-trips on USB sticks. Still small enough to
// be safe on low-RAM phones; only one copy runs at a time (semaphore below).
private const val COPY_BUFFER_BYTES = 4 * 1024 * 1024
// Progress persistence + cancellation polling are throttled to this interval.
// TransferQueue.get()/updateProgress() re-read and re-commit the whole job
// list as JSON in SharedPreferences, so doing either per chunk (the old
// behaviour) measurably slowed large copies, especially with many queued jobs.
private const val PROGRESS_REPORT_INTERVAL_MS = 500L

class DurableTransferWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    companion object {
        const val KEY_JOB_ID = "job_id"
        // Copy verify mode, chosen in SettingsScreen, read fresh per job so
        // changing it affects jobs that have not started copying yet.
        const val SETTINGS_PREFS = "file_manager_settings"
        const val KEY_COPY_VERIFY_MODE = "copy_verify_mode"
        const val COPY_MODE_VERIFIED = "verified"
        const val COPY_MODE_FAST = "fast"
        private const val CHANNEL = "durable_transfers"
        // Jobs are scheduled independently (so one failure cannot strand the
        // queue) but copies still run one at a time.
        private val copySemaphore = kotlinx.coroutines.sync.Semaphore(1)
    }

    override suspend fun doWork(): Result {
        copySemaphore.acquire()
        // Partial wake lock so a long USB copy keeps running with the screen
        // off. Always released in finally; the 6h timeout is only a safety
        // net so a wedged worker can never drain the battery forever.
        val wakeLock = runCatching {
            val power = applicationContext.getSystemService(PowerManager::class.java)
            power?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ProFileManager:copy")?.apply {
                setReferenceCounted(false)
                acquire(6L * 60L * 60L * 1000L)
            }
        }.getOrNull()
        try {
            val result = doWorkLocked()
            // If this job completed its batch, persist the completion report
            // and post its notification even if the app UI is gone.
            runCatching { CopyReports.maybeFinalize(applicationContext) }
            return result
        } finally {
            runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
            copySemaphore.release()
        }
    }

    /**
     * setForeground can be refused when Android will not let a background
     * worker start a foreground service (12+ restrictions, some OEM ROMs).
     * The copy must still proceed in-app rather than fail the job.
     */
    private suspend fun setForegroundSafe(info: ForegroundInfo) {
        runCatching { setForeground(info) }
    }

    /**
     * Poll the persisted control state. Pause/cancel from the notification
     * or File Console land here within ~0.5s during copy and verify.
     */
    private fun checkControlState(jobId: String) {
        when (TransferQueue.get(applicationContext, jobId)?.state) {
            "Cancelled" -> throw JobCancelledException()
            "Paused" -> throw JobPausedException()
        }
    }

    private suspend fun doWorkLocked(): Result = withContext(Dispatchers.IO) {
        val jobId = inputData.getString(KEY_JOB_ID) ?: return@withContext Result.failure()
        val job = TransferQueue.get(applicationContext, jobId) ?: return@withContext Result.failure()
        val recoveringFinalizing = job.state == "Finalizing"
        val recoveringVerifiedDestination = job.state == "DestinationVerified"
        try {
            if (!TransferQueue.markRunning(applicationContext, job, id.toString())) {
                val latest = TransferQueue.get(applicationContext, jobId)
                val canRetryClaim = latest?.state == "Queued" ||
                    (latest != null && latest.workerId == id.toString() &&
                        latest.state in setOf("Running", "Interrupted", "Finalizing", "DestinationVerified"))
                return@withContext if (canRetryClaim) Result.retry() else Result.success()
            }
            ensureChannel()
            setForegroundSafe(foregroundInfo(job, "Preparing ${job.fileName}", 0))

            val source = Uri.parse(job.sourceUri)
            val destinationUri = Uri.parse(job.destinationUri)
            if (isProtectedDocumentUri(source)) throw SecurityException("Android/data and Android/obb are restricted sources.")
            if (destinationUri.scheme != "file" && isProtectedDocumentUri(destinationUri)) throw SecurityException("Android/data and Android/obb are restricted destinations.")
            if (destinationUri.scheme == "file") {
                return@withContext copyToInternalStorage(job, source, File(destinationUri.path ?: throw IllegalStateException("Invalid internal destination")), recoveringFinalizing, recoveringVerifiedDestination)
            }
            var destination = DocumentFile.fromTreeUri(applicationContext, destinationUri)
                ?: throw IllegalStateException("Destination folder is no longer accessible")
            for (folderName in job.destinationPath) {
                if (folderName.isBlank() || folderName == "." || folderName == ".." ||
                    folderName.contains("/") || folderName.contains(92.toChar())) {
                    throw IllegalStateException("Unsafe destination folder name")
                }
                val existingFolder = destination.findFile(folderName)
                destination = when {
                    existingFolder == null -> destination.createDirectory(folderName)
                        ?: throw IllegalStateException("Cannot create destination subfolder: $folderName")
                    existingFolder.isDirectory -> existingFolder
                    else -> throw IllegalStateException("A file already exists where a destination folder is required: $folderName")
                }
                if (isProtectedDocumentUri(destination.uri)) throw SecurityException("Android/data and Android/obb are restricted destinations.")
            }
            when (TransferQueue.get(applicationContext, jobId)?.state) {
                "Cancelled" -> return@withContext Result.success()
                "Paused" -> {
                    CopyReports.postPausedNotification(applicationContext, job)
                    return@withContext Result.success()
                }
            }
            // Replace-backup recovery: a previous attempt may have parked
            // the old file under the backup name and died before/after
            // moving the new file in. If the final name is missing, the
            // backup is the only copy — restore its name. If the final
            // file verifies against the source, the backup is redundant
            // and is deleted. If neither holds, keep BOTH and refuse to
            // proceed rather than destroy the only good copy.
            val backupNameEarly = ".profilemanager-backup-${job.id}.part"
            destination.findFile(backupNameEarly)?.let { backup ->
                val finalNow = destination.findFile(job.fileName)
                when {
                    finalNow == null -> {
                        if (!backup.renameTo(job.fileName)) {
                            throw IllegalStateException("A previous replace was interrupted and the original file could not be restored from its backup name; nothing was deleted")
                        }
                    }
                    filesMatch(applicationContext, source, finalNow.uri, job.size) ->
                        runCatching { backup.delete() }
                    else -> throw IllegalStateException("A previous replace was interrupted; both the destination file and its backup were kept safe — check the destination folder")
                }
            }
            val existingFinal = destination.findFile(job.fileName)
            if (recoveringVerifiedDestination) {
                if (existingFinal == null || !filesMatchUris(applicationContext, source, existingFinal.uri, job.size)) throw IllegalStateException("Previously verified destination is missing or mismatched; source was kept safe")
                val removed = if (job.moveAfterCopy) {
                    deleteSourceIfConfirmed(applicationContext, source)
                } else false
                val message = if (!job.moveAfterCopy) "Copied and SHA-256 verified (recovered)" else if (removed) {
                    "Moved successfully; destination was verified before recovery and source is removed"
                } else "Destination was verified; source removal could not be confirmed (check the source drive)"
                if (!TransferQueue.saveUnlessCancelled(applicationContext, job.copy(state = "Completed", progress = 100, message = message), id.toString())) {
                    throw IllegalStateException("Could not persist recovered completion state")
                }
                return@withContext Result.success()
            }
            // Replace only when the user explicitly chose it for this job
            // and the clash is a file (never a folder). The old file stays
            // untouched until the verified .part is ready to finalize.
            val replaceExisting = existingFinal != null && !existingFinal.isDirectory &&
                job.conflictPolicy == "replace" && !recoveringVerifiedDestination
            if (existingFinal != null && !replaceExisting) {
                if (recoveringFinalizing && filesMatch(applicationContext, source, existingFinal.uri, job.size)) {
                    if (!TransferQueue.saveUnlessCancelled(applicationContext, job.copy(
                            state = "DestinationVerified", progress = 99,
                            message = "Recovered verified destination; finalizing"
                        ), id.toString())) throw IllegalStateException("Transfer state changed during recovery")
                    val removed = if (job.moveAfterCopy) {
                        deleteSourceIfConfirmed(applicationContext, source)
                    } else false
                    val message = if (!job.moveAfterCopy) "Copied and SHA-256 verified (recovered)" else if (removed) {
                        "Moved successfully; destination SHA-256 verified and source removed"
                    } else "Destination copied and SHA-256 verified; source removal could not be confirmed (check the source drive)"
                    if (!TransferQueue.saveUnlessCancelled(applicationContext, job.copy(state = "Completed", progress = 100, message = message), id.toString())) {
                        throw IllegalStateException("Could not persist recovered completion state")
                    }
                } else {
                    // Skip-existing ("copy new only"): never overwrite, and
                    // never read the source just to decide. Same-size is
                    // reported from the destination length alone.
                    val existingSize = runCatching { existingFinal.length() }.getOrDefault(-1L)
                    val skipMessage = when {
                        existingFinal.isDirectory ->
                            "Skipped — a folder with this name already exists (not overwritten)"
                        job.size > 0L && existingSize == job.size ->
                            "Skipped — already exists with the same size (copy new only; not overwritten)"
                        job.size > 0L && existingSize > 0L ->
                            "Skipped — a file with this name already exists with a different size (not overwritten)"
                        else ->
                            "Skipped — a file with this name already exists (not overwritten)"
                    }
                    if (!TransferQueue.saveUnlessCancelled(applicationContext, job.copy(state = "Skipped", progress = 100, message = skipMessage), id.toString())) {
                        throw IllegalStateException("Could not persist destination conflict state")
                    }
                }
                return@withContext Result.success()
            }

            // Free-space check on the DESTINATION volume. The old code
            // always measured internal storage, so copying a large file
            // TO a stick could fail with a bogus "not enough internal
            // storage". Unknown capacity (some SAF providers) skips the
            // guess; the write itself then fails safely via the .part file.
            val destinationVolumeKey = ExternalVolumes.volumeKeyOfUri(destinationUri)
            // Unknown destination volume: skip the free-space guess
            // entirely (never measure internal storage for a stick copy);
            // the .part write then fails safely if truly full.
            val available: Long? = when {
                destinationVolumeKey == null -> null
                destinationVolumeKey.equals("primary", true) ->
                    runCatching { StatFs(android.os.Environment.getDataDirectory().absolutePath).availableBytes }.getOrNull()
                else -> runCatching {
                    val mount = File("/storage/$destinationVolumeKey")
                    if (mount.isDirectory) StatFs(mount.absolutePath).availableBytes else null
                }.getOrNull()
            }
            // Reserve scales with file size so a small file is not refused
            // on a nearly-full stick it would easily fit on.
            val reserve = scaledReserveBytes(job.size)
            val requiredWithReserve = if (job.size > Long.MAX_VALUE - reserve) Long.MAX_VALUE else job.size + reserve
            if (available != null && job.size > 0L && job.size > available - reserve) {
                if (!TransferQueue.saveUnlessCancelled(applicationContext, job.copy(state = "Failed", message = "Not enough space on the destination drive. Need about ${formatBytes(requiredWithReserve)}; available ${formatBytes(available)}. Source file was not touched."), id.toString())) {
                    throw IllegalStateException("Could not persist insufficient-storage state")
                }
                return@withContext Result.success()
            }

            // Use a per-job temporary name; never delete a user file that merely shares the source filename.
            val tempName = ".profilemanager-${job.id}-${job.attempt}.part"
            val staleTemp = destination.findFile(tempName)
            if (staleTemp != null && !staleTemp.delete()) {
                throw IllegalStateException("Cannot remove this job's previous partial file")
            }
            val temp = destination.createFile("application/octet-stream", tempName)
                ?: throw IllegalStateException("Cannot create temporary destination file")
            val verifiedCopy = effectiveVerifiedCopy(job)
            // Digest is always taken while copying (single pass): fast mode
            // normally skips the read-back, but if the provider cannot
            // report the destination length, the digest lets us verify by
            // read-back instead of trusting an unknown size.
            val sourceDigest = MessageDigest.getInstance("SHA-256")
            var bytesCopied = 0L
            var fastFallbackVerified = false
            // Set the moment the temp file is renamed to the final name.
            // After that, temp points AT the finished file and must never
            // be deleted by an error/pause/cancel handler.
            var finalized = false
            val tracker = CopyProgressTracker(job.size)
            try {
                val input = openSourceStream(applicationContext, source)
                val rawOutput = applicationContext.contentResolver.openOutputStream(temp.uri, "w")
                    ?: throw IllegalStateException("Cannot write to destination")
                // Buffered output aggregates short SAF/provider writes into
                // 4 MiB writes; large writes bypass the buffer. Closing the
                // wrapper closes the provider stream; flush happens first.
                input.use { src ->
                    BufferedOutputStream(rawOutput, COPY_BUFFER_BYTES).use { dst ->
                        val buffer = ByteArray(COPY_BUFFER_BYTES)
                        while (true) {
                            if (isStopped) throw CancellationException("Worker stopped")
                            if (tracker.shouldPollCancelled()) checkControlState(jobId)
                            val count = src.read(buffer)
                            if (count < 0) break
                            dst.write(buffer, 0, count)
                            sourceDigest.update(buffer, 0, count)
                            bytesCopied += count
                            tracker.poll(bytesCopied)?.let { (percent, speedEta) ->
                                val label = "Copying ${job.fileName}: $percent%" +
                                    if (speedEta.isEmpty()) "" else " • $speedEta"
                                setProgress(Data.Builder().putInt("progress", percent)
                                    .putLong("bytes", bytesCopied)
                                    .putLong("speed_bps", tracker.speedBytesPerSecond)
                                    .putLong("eta_seconds", tracker.etaSeconds).build())
                                if (!TransferQueue.updateProgress(
                                        applicationContext, jobId, id.toString(), percent, label
                                    )) checkControlState(jobId).also { throw JobCancelledException() }
                                setForegroundSafe(foregroundInfo(job, label, percent))
                            }
                        }
                        dst.flush()
                    }
                }
                if (job.size > 0L && bytesCopied != job.size) throw IllegalStateException("File size changed during transfer")
                if (isStopped) throw CancellationException("Transfer cancelled")

                if (verifiedCopy) {
                    // Full read-back: destination is read a second time and
                    // its SHA-256 compared with the source digest taken
                    // during the copy. This is the slow-but-certain path.
                    val destinationDigest = MessageDigest.getInstance("SHA-256")
                    var verifiedBytes = 0L
                    val verifyTracker = CopyProgressTracker(bytesCopied)
                    val verify = applicationContext.contentResolver.openInputStream(temp.uri)
                        ?: throw IllegalStateException("Cannot read copied file for verification")
                    BufferedInputStream(verify, COPY_BUFFER_BYTES).use { stream ->
                        val buffer = ByteArray(COPY_BUFFER_BYTES)
                        while (true) {
                            if (isStopped) throw CancellationException("Worker stopped")
                            if (verifyTracker.shouldPollCancelled()) checkControlState(jobId)
                            val count = stream.read(buffer)
                            if (count < 0) break
                            destinationDigest.update(buffer, 0, count)
                            verifiedBytes += count
                            verifyTracker.poll(verifiedBytes)?.let { (verifyPercent, speedEta) ->
                                val label = "Verifying SHA-256 ${job.fileName}: $verifyPercent% read back" +
                                    if (speedEta.isEmpty()) "" else " • $speedEta"
                                if (!TransferQueue.updateProgress(
                                        applicationContext, jobId, id.toString(), 99, label
                                    )) checkControlState(jobId).also { throw JobCancelledException() }
                                setForegroundSafe(foregroundInfo(job, label, 99))
                            }
                        }
                    }
                    val expectedDigest = sourceDigest.digest()
                    if (verifiedBytes != bytesCopied ||
                        !MessageDigest.isEqual(expectedDigest, destinationDigest.digest())) {
                        throw IllegalStateException("SHA-256 verification failed")
                    }
                } else {
                    // Fast mode: destination length check. If the provider
                    // reports a length it must match exactly; if it cannot
                    // (0/unknown for a non-empty copy) we do NOT trust the
                    // stream count alone — read back and hash-verify.
                    if (job.size > 0L && bytesCopied != job.size) {
                        throw IllegalStateException("Fast copy size check failed")
                    }
                    val destinationLength = runCatching { temp.length() }.getOrDefault(-1L)
                    when {
                        destinationLength == bytesCopied -> Unit
                        destinationLength > 0L ->
                            throw IllegalStateException("Fast copy size check failed: destination length mismatch")
                        bytesCopied == 0L -> Unit
                        else -> {
                            val readBack = MessageDigest.getInstance("SHA-256")
                            var readBytes = 0L
                            val stream = applicationContext.contentResolver
                                .openInputStream(temp.uri)
                                ?: throw IllegalStateException("Cannot verify copied file: destination length unknown and read-back unavailable")
                            BufferedInputStream(stream, COPY_BUFFER_BYTES).use { input ->
                                val buffer = ByteArray(COPY_BUFFER_BYTES)
                                while (true) {
                                    if (isStopped) throw CancellationException("Worker stopped")
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    readBack.update(buffer, 0, count)
                                    readBytes += count
                                }
                            }
                            if (readBytes != bytesCopied ||
                                !MessageDigest.isEqual(sourceDigest.digest(), readBack.digest())) {
                                throw IllegalStateException("SHA-256 verification failed")
                            }
                            fastFallbackVerified = true
                        }
                    }
                }
                // Pause/cancel exactly at the finalize boundary must be
                // honoured as pause/cancel (with paused notification), not
                // silently converted into a cancel or a completed copy.
                checkControlState(jobId)
                if (!TransferQueue.markFinalizing(applicationContext, jobId, id.toString(),
                        if (verifiedCopy || fastFallbackVerified) "Verified; finalizing file" else "Size checked (fast copy); finalizing file")) {
                    val latest = TransferQueue.get(applicationContext, jobId)
                    when {
                        latest?.state == "Paused" -> throw JobPausedException()
                        latest?.state == "Cancelled" || latest?.workerId != id.toString() || latest?.state != "Running" ->
                            throw JobCancelledException()
                        else -> throw IllegalStateException("Could not persist finalizing state")
                    }
                }
                val appearedFinal = destination.findFile(job.fileName)
                if (appearedFinal != null && !replaceExisting) {
                    throw IllegalStateException("Destination name appeared during copy; refusing to overwrite")
                }
                if (appearedFinal != null && replaceExisting) {
                    // Verified .part is ready. Park the old file under a
                    // backup name, move the new file in, then delete the
                    // backup; any failure restores the old file's name.
                    val backupName = ".profilemanager-backup-${job.id}.part"
                    // A pre-existing backup was already reconciled above;
                    // if one reappeared, never delete it blindly.
                    if (destination.findFile(backupName) != null) {
                        throw IllegalStateException("A backup from an interrupted replace exists; both files were kept safe")
                    }
                    if (!appearedFinal.renameTo(backupName)) {
                        throw IllegalStateException("Could not set aside the existing file; it was left untouched")
                    }
                    if (!temp.renameTo(job.fileName)) {
                        // Restore the old file's name and verify before
                        // reporting; if restore fails the backup stays.
                        val restored = runCatching {
                            destination.findFile(backupName)?.renameTo(job.fileName) == true &&
                                destination.findFile(job.fileName) != null
                        }.getOrDefault(false)
                        throw IllegalStateException(
                            if (restored) "Storage provider cannot finalize the temporary file; existing file restored"
                            else "Storage provider cannot finalize the temporary file; existing file kept under its backup name in the destination folder")
                    }
                    finalized = true
                    // Delete the backup only once the new final file is
                    // confirmed present with the copied length (when the
                    // provider reports one); otherwise keep it.
                    val newFinal = destination.findFile(job.fileName)
                    val newLength = runCatching { newFinal?.length() ?: -1L }.getOrDefault(-1L)
                    if (newFinal != null && (newLength <= 0L || newLength == bytesCopied)) {
                        runCatching { destination.findFile(backupName)?.delete() }
                    }
                } else if (!temp.renameTo(job.fileName)) {
                    throw IllegalStateException("Storage provider cannot finalize the temporary file")
                } else {
                    finalized = true
                }
                if (!TransferQueue.saveUnlessCancelled(applicationContext, job.copy(
                        state = "DestinationVerified", progress = 99,
                        message = if (verifiedCopy || fastFallbackVerified) "Destination renamed and SHA-256 verified; finalizing"
                            else "Destination renamed (fast mode, destination size checked); finalizing"
                    ), id.toString())) throw IllegalStateException("Transfer state changed before finalization")
                var completionMessage = if (verifiedCopy || fastFallbackVerified) "Copied and SHA-256 verified"
                    else "Copied (fast mode, destination size checked)"
                if (job.moveAfterCopy) {
                    // DestinationVerified is persisted before deleting the source, making Cut recovery idempotent.
                    val removed = deleteSourceIfConfirmed(applicationContext, source)
                    completionMessage = if (removed) {
                        "Moved successfully; destination SHA-256 verified and source removed"
                    } else {
                        "Destination copied and SHA-256 verified; source could not be deleted"
                    }
                }
                if (!TransferQueue.saveUnlessCancelled(applicationContext, job.copy(
                    state = "Completed", progress = 100, message = completionMessage
                ), id.toString())) throw IllegalStateException("Could not persist completed transfer state")
                Result.success()
            } catch (paused: JobPausedException) {
                // Discard the partial; the Paused state is already persisted
                // and Resume restarts this file from byte zero. Source and
                // any existing destination file are untouched. If the file
                // was already renamed to its final name, temp IS the
                // finished file and must never be deleted here.
                if (!finalized) runCatching { temp.delete() }
                CopyReports.postPausedNotification(applicationContext, job)
                return@withContext Result.success()
            } catch (cancelled: JobCancelledException) {
                if (!finalized) runCatching { temp.delete() }
                // The UI already committed the Cancelled state; never overwrite a newer terminal state here.
                return@withContext Result.success()
            } catch (cancelled: CancellationException) {
                if (!finalized) runCatching { temp.delete() }
                TransferQueue.markInterruptedUnlessCancelled(
                    applicationContext, jobId, "Interrupted by Android; retry will restart this file from the beginning", id.toString()
                )
                throw cancelled
            } catch (error: Exception) {
                if (!finalized) runCatching { temp.delete() }
                throw error
            }
        } catch (cancelled: CancellationException) {
            TransferQueue.markInterruptedUnlessCancelled(
                applicationContext, jobId, "Interrupted by Android; retry will restart this file from the beginning", id.toString()
            )
            throw cancelled
        } catch (error: Exception) {
            // Pause/cancel are user control states, never failures: do not
            // overwrite them with a retry/failed state.
            when (TransferQueue.get(applicationContext, jobId)?.state) {
                "Paused" -> {
                    CopyReports.postPausedNotification(applicationContext, job)
                    return@withContext Result.success()
                }
                "Cancelled" -> return@withContext Result.success()
            }
            // Unplug mid-copy surfaces as assorted IO errors. Name it
            // clearly: partial data only ever lived in the hidden .part
            // file (deleted above where reachable), the destination never
            // shows a half file as complete, and the source is untouched.
            val rawMessage = error.message ?: "Transfer failed"
            val driveGone = error is java.io.IOException &&
                listOf("no such file", "not exist", "unavailable", "input/output", "broken pipe", "transport endpoint")
                    .any { rawMessage.contains(it, ignoreCase = true) }
            val message = if (driveGone) {
                "Drive disconnected during transfer. The incomplete copy was discarded and the source file was not touched. " +
                    "Reconnect the stick, then tap Retry in File Console. • " +
                    "Drive ပြတ်သွားပါသည်။ မပြီးသေးတဲ့ copy ကို ပယ်လိုက်ပြီး မူရင်း file ကို မထိပါ။ Stick ပြန်ထိုးပြီး Retry နှိပ်ပါ။"
            } else rawMessage
            if (runAttemptCount < 2 && !isNonRetryableError(error, message)) {
                val currentState = TransferQueue.get(applicationContext, jobId)?.state
                val retryState = when {
                    recoveringVerifiedDestination -> "DestinationVerified"
                    recoveringFinalizing -> "Finalizing"
                    currentState == "DestinationVerified" || currentState == "Finalizing" -> currentState
                    else -> "Queued"
                }
                val saved = TransferQueue.saveUnlessCancelled(
                    applicationContext,
                    job.copy(state = retryState ?: "Queued", message = "Temporary error; automatic retry scheduled: " + message, workerId = id.toString()),
                    id.toString()
                )
                if (saved) Result.retry() else {
                    val latest = TransferQueue.get(applicationContext, jobId)
                    if (latest == null || latest.state in setOf("Cancelled", "Completed", "Failed", "Skipped")) Result.success()
                    else Result.retry()
                }
            } else {
                val saved = TransferQueue.saveUnlessCancelled(
                    applicationContext,
                    job.copy(state = "Failed", message = message), id.toString()
                )
                if (saved) Result.success() else {
                    val latest = TransferQueue.get(applicationContext, jobId)
                    if (latest == null || latest.state in setOf("Cancelled", "Completed", "Failed", "Skipped")) Result.success()
                    else Result.retry()
                }
            }
        }
    }


    private suspend fun copyToInternalStorage(
        job: TransferJob, source: Uri, root: File,
        recoveringFinalizing: Boolean, recoveringVerifiedDestination: Boolean
    ): Result {
        val canonicalRoot = root.canonicalFile
        // Destination root must be phone shared storage or a removable
        // volume mount (/storage/<uuid>). Anything else is refused, and
        // every segment below is canonical-checked to stay inside it.
        val internalRoot = android.os.Environment.getExternalStorageDirectory().canonicalFile
        val removableRoot = canonicalRoot.parentFile?.name == "storage" &&
            canonicalRoot.name.isNotBlank() &&
            !canonicalRoot.name.equals("emulated", true) &&
            !canonicalRoot.name.equals("self", true)
        if (!canonicalRoot.isDirectory || (canonicalRoot != internalRoot && !removableRoot)) {
            throw IllegalStateException("Destination must be phone storage or a USB/SD drive root")
        }
        var destination = canonicalRoot
        for (segment in job.destinationPath) {
            if (segment.isBlank() || segment == "." || segment == ".." || segment.contains("/") || segment.contains(92.toChar())) {
                throw IllegalStateException("Invalid destination path segment")
            }
            val child = File(destination, segment).canonicalFile
            if (!child.toPath().startsWith(canonicalRoot.toPath()) || isProtectedAndroidPath(child)) {
                throw IllegalStateException("Android/data and Android/obb are restricted")
            }
            if (child.exists() && !child.isDirectory) {
                throw IllegalStateException("A file already exists where a destination folder is required: $segment")
            }
            if (!child.exists() && !child.mkdir()) {
                throw IllegalStateException("Cannot create destination subfolder: $segment")
            }
            destination = child
        }
        if (!destination.isDirectory || isProtectedAndroidPath(destination)) throw IllegalStateException("Destination folder is unavailable or restricted (drive may have been removed)")
        // Direct-root writability verified now, not assumed from listing:
        // a read-only mount must fail clearly before any bytes are copied.
        if (!destination.canWrite()) throw SecurityException("Destination folder is not writable (read-only drive or permission missing)")
        val finalFile = File(destination, job.fileName)
        if (finalFile.canonicalFile.parentFile != destination || job.fileName.isBlank() || job.fileName == "." ||
            job.fileName == ".." || job.fileName.contains("/") || job.fileName.contains(92.toChar())) {
            throw IllegalStateException("Unsafe destination filename")
        }

        if (recoveringVerifiedDestination) {
            if (!finalFile.isFile || !filesMatchUris(applicationContext, source, Uri.fromFile(finalFile), job.size)) {
                throw IllegalStateException("Previously verified destination is missing or no longer matches; source kept safe")
            }
            val removed = if (job.moveAfterCopy) deleteSourceUri(applicationContext, source) else false
            val msg = if (!job.moveAfterCopy) "Copied and SHA-256 verified (recovered)" else if (removed) "Moved successfully; verified destination recovered and source removed" else "Destination verified; source removal could not be confirmed"
            if (!TransferQueue.saveUnlessCancelled(applicationContext, job.copy(state="Completed", progress=100, message=msg), id.toString())) throw IllegalStateException("Could not persist recovered completion")
            return Result.success()
        }
        // Replace-backup recovery (same contract as the SAF path): final
        // missing -> restore backup name; final verifies -> delete backup;
        // otherwise keep both and refuse.
        val earlyBackup = File(destination, ".profilemanager-backup-${job.id}.part")
        if (earlyBackup.exists()) {
            when {
                !finalFile.exists() -> {
                    if (!earlyBackup.renameTo(finalFile) || !finalFile.exists()) {
                        throw IllegalStateException("A previous replace was interrupted and the original file could not be restored from its backup name; nothing was deleted")
                    }
                }
                finalFile.isFile && filesMatchUris(applicationContext, source, Uri.fromFile(finalFile), job.size) ->
                    runCatching { earlyBackup.delete() }
                else -> throw IllegalStateException("A previous replace was interrupted; both the destination file and its backup were kept safe — check the destination folder")
            }
        }
        val replaceExistingFile = finalFile.isFile && job.conflictPolicy == "replace" &&
            !recoveringVerifiedDestination
        if (finalFile.exists() && !replaceExistingFile) {
            if (recoveringFinalizing && finalFile.isFile && filesMatchUris(applicationContext, source, Uri.fromFile(finalFile), job.size)) {
                if (!TransferQueue.saveUnlessCancelled(applicationContext, job.copy(state="DestinationVerified", progress=99, message="Recovered verified destination; finalizing"), id.toString())) throw IllegalStateException("Could not persist recovered verification")
                val removed = if (job.moveAfterCopy) deleteSourceUri(applicationContext, source) else false
                val msg = if (!job.moveAfterCopy) "Copied and SHA-256 verified (recovered)" else if (removed) "Moved successfully; source removed after recovery" else "Destination verified; source removal could not be confirmed"
                if (!TransferQueue.saveUnlessCancelled(applicationContext, job.copy(state="Completed", progress=100, message=msg), id.toString())) throw IllegalStateException("Could not persist recovered completion")
                return Result.success()
            }
            val skipMessage = when {
                finalFile.isDirectory ->
                    "Skipped — a folder with this name already exists (not overwritten)"
                job.size > 0L && finalFile.length() == job.size ->
                    "Skipped — already exists with the same size (copy new only; not overwritten)"
                job.size > 0L && finalFile.length() > 0L ->
                    "Skipped — a file with this name already exists with a different size (not overwritten)"
                else ->
                    "Skipped — a file with this name already exists (not overwritten)"
            }
            if (!TransferQueue.saveUnlessCancelled(applicationContext, job.copy(state="Skipped", progress=100, message=skipMessage), id.toString())) throw IllegalStateException("Could not persist destination conflict")
            return Result.success()
        }

        val available = StatFs(destination.absolutePath).availableBytes
        val reserve = scaledReserveBytes(job.size)
        if (job.size > 0L && job.size > available - reserve) {
            if (!TransferQueue.saveUnlessCancelled(applicationContext, job.copy(state="Failed", message="Not enough space on the destination drive. Source file was not touched."), id.toString())) throw IllegalStateException("Could not persist insufficient-storage state")
            return Result.success()
        }

        val temp = File(destination, ".profilemanager-${job.id}-${job.attempt}.part")
        if (temp.exists() && (!temp.isFile || !temp.delete())) throw IllegalStateException("Cannot remove this job's stale partial file")
        val verifiedCopy = effectiveVerifiedCopy(job)
        val sourceDigest = MessageDigest.getInstance("SHA-256")
        var bytesCopied = 0L
        var finalized = false
        val tracker = CopyProgressTracker(job.size)
        try {
            openSourceStream(applicationContext, source).use { input ->
                val rawOutput = FileOutputStream(temp, false)
                BufferedOutputStream(rawOutput, COPY_BUFFER_BYTES).use { output ->
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        if (isStopped) throw CancellationException("Worker stopped")
                        if (tracker.shouldPollCancelled()) checkControlState(job.id)
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        sourceDigest.update(buffer, 0, n)
                        bytesCopied += n
                        tracker.poll(bytesCopied)?.let { (percent, speedEta) ->
                            val label = "Copying ${job.fileName}: $percent%" +
                                if (speedEta.isEmpty()) "" else " • $speedEta"
                            setProgress(Data.Builder().putInt("progress", percent)
                                .putLong("bytes", bytesCopied)
                                .putLong("speed_bps", tracker.speedBytesPerSecond)
                                .putLong("eta_seconds", tracker.etaSeconds).build())
                            if (!TransferQueue.updateProgress(applicationContext, job.id, id.toString(), percent, label)) checkControlState(job.id).also { throw JobCancelledException() }
                            setForegroundSafe(foregroundInfo(job, label, percent))
                        }
                    }
                    output.flush()
                    // Sync the raw fd after the buffered wrapper is flushed,
                    // before close, exactly as the unbuffered code did.
                    rawOutput.fd.sync()
                }
            }
            if (job.size > 0L && bytesCopied != job.size) throw IllegalStateException("File size changed during transfer")
            if (isStopped) throw CancellationException("Worker stopped")
            checkControlState(job.id)
            if (verifiedCopy) {
                val destinationDigest = MessageDigest.getInstance("SHA-256")
                var verifiedBytes = 0L
                val verifyTracker = CopyProgressTracker(bytesCopied)
                BufferedInputStream(FileInputStream(temp), COPY_BUFFER_BYTES).use { input ->
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        if (isStopped) throw CancellationException("Worker stopped")
                        if (verifyTracker.shouldPollCancelled()) checkControlState(job.id)
                        val n = input.read(buffer)
                        if (n < 0) break
                        destinationDigest.update(buffer, 0, n)
                        verifiedBytes += n
                        verifyTracker.poll(verifiedBytes)?.let { (verifyPercent, speedEta) ->
                            val label = "Verifying SHA-256 ${job.fileName}: $verifyPercent% read back" +
                                if (speedEta.isEmpty()) "" else " • $speedEta"
                            if (!TransferQueue.updateProgress(applicationContext, job.id, id.toString(), 99, label)) checkControlState(job.id).also { throw JobCancelledException() }
                            setForegroundSafe(foregroundInfo(job, label, 99))
                        }
                    }
                }
                val expectedDigest = sourceDigest.digest()
                if (verifiedBytes != bytesCopied ||
                    !MessageDigest.isEqual(expectedDigest, destinationDigest.digest())) throw IllegalStateException("SHA-256 verification failed")
            } else if (temp.length() != bytesCopied) {
                // Fast mode: local temp length is reliable, unlike SAF.
                throw IllegalStateException("Fast copy size check failed")
            }
            checkControlState(job.id)
            if (!TransferQueue.markFinalizing(applicationContext, job.id, id.toString(),
                    if (verifiedCopy) "Verified; finalizing file" else "Size checked (fast copy); finalizing file")) {
                val latest = TransferQueue.get(applicationContext, job.id)
                when {
                    latest?.state == "Paused" -> throw JobPausedException()
                    latest?.state == "Cancelled" || latest?.workerId != id.toString() ->
                        throw JobCancelledException()
                    else -> throw IllegalStateException("Could not persist internal transfer finalizing state")
                }
            }
            if (finalFile.exists() && !replaceExistingFile) throw IllegalStateException("Destination name appeared during copy; refusing to overwrite")
            if (finalFile.exists() && replaceExistingFile) {
                // Same backup dance as the SAF path: old file is parked,
                // verified .part moves in, backup is deleted; failure
                // restores the old file.
                val backup = File(destination, ".profilemanager-backup-${job.id}.part")
                if (backup.exists()) {
                    throw IllegalStateException("A backup from an interrupted replace exists; both files were kept safe")
                }
                Files.move(finalFile.toPath(), backup.toPath())
                try {
                    Files.move(temp.toPath(), finalFile.toPath())
                } catch (moveError: Exception) {
                    val restored = runCatching {
                        Files.move(backup.toPath(), finalFile.toPath()); finalFile.exists()
                    }.getOrDefault(false)
                    throw IllegalStateException(
                        if (restored) "Could not finalize replacement file; existing file restored"
                        else "Could not finalize replacement file; existing file kept under its backup name in the destination folder",
                        moveError)
                }
                finalized = true
                // Backup deleted only after the new final file is verified
                // present with the copied length.
                if (finalFile.isFile && finalFile.length() == bytesCopied) {
                    runCatching { backup.delete() }
                }
            } else {
                runCatching { Files.move(temp.toPath(), finalFile.toPath()) }.getOrElse { throw IllegalStateException("Could not finalize destination file without overwriting an existing name", it) }
                finalized = true
            }
            if (!TransferQueue.saveUnlessCancelled(applicationContext, job.copy(state="DestinationVerified", progress=99, message=if (verifiedCopy) "Destination renamed and SHA-256 verified; finalizing" else "Destination renamed (fast mode, size checked); finalizing"), id.toString())) throw IllegalStateException("Could not persist verified destination state")
            val removed = if (job.moveAfterCopy) deleteSourceUri(applicationContext, source) else false
            // moveAfterCopy always took the verified path above, so the
            // SHA-256 wording in the move messages is always accurate.
            val msg = if (!job.moveAfterCopy) {
                if (verifiedCopy) "Copied and SHA-256 verified" else "Copied (fast mode, size checked)"
            } else if (removed) "Moved successfully; destination SHA-256 verified and source removed" else "Destination copied and SHA-256 verified; source could not be deleted"
            if (!TransferQueue.saveUnlessCancelled(applicationContext, job.copy(state="Completed", progress=100, message=msg), id.toString())) throw IllegalStateException("Could not persist completed transfer state")
            return Result.success()
        } catch (paused: JobPausedException) {
            if (!finalized) runCatching { temp.delete() }
            CopyReports.postPausedNotification(applicationContext, job)
            return Result.success()
        } catch (cancelled: JobCancelledException) {
            if (!finalized) runCatching { temp.delete() }
            return Result.success()
        } catch (cancelled: CancellationException) {
            if (!finalized) runCatching { temp.delete() }
            TransferQueue.markInterruptedUnlessCancelled(applicationContext, job.id, "Interrupted by Android; retry restarts from byte zero", id.toString())
            throw cancelled
        } catch (error: Exception) {
            if (!finalized) runCatching { temp.delete() }
            throw error
        }
    }

    /**
     * True when this job must do the full SHA-256 read-back verification.
     * Fast mode (size check only) applies to plain copies only: a move/cut
     * ALWAYS verifies before the source is deleted, whatever the setting,
     * so the only copy of a file is never deleted on a size check alone.
     * Recovery of Finalizing/DestinationVerified jobs also always hashes
     * (see filesMatch/filesMatchUris call sites), regardless of mode.
     */
    private fun effectiveVerifiedCopy(job: TransferJob): Boolean {
        if (job.moveAfterCopy) return true
        // Unknown source size: a size check would be meaningless, so fast
        // mode falls back to full SHA-256 verification for this job.
        if (job.size <= 0L) return true
        val mode = applicationContext
            .getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_COPY_VERIFY_MODE, COPY_MODE_VERIFIED)
        return mode != COPY_MODE_FAST
    }

    private fun ensureChannel() {
        CopyReports.ensureChannels(applicationContext)
    }

    /**
     * Background-copy notification: batch position, current file, progress,
     * speed/ETA (inside [message]) and truly-working Pause / Cancel actions.
     * Tapping opens File Console.
     */
    private fun foregroundInfo(job: TransferJob, message: String, progress: Int): ForegroundInfo {
        val batchJobs = if (job.batchId.isBlank()) emptyList()
            else TransferQueue.all(applicationContext).filter { it.batchId == job.batchId }
        val doneInBatch = batchJobs.count { it.isTerminal }
        val title = if (batchJobs.size > 1) {
            "ကူးနေသည် ${doneInBatch + 1}/${batchJobs.size} • Copying"
        } else {
            "ကူးနေသည် • Copying"
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(CopyReports.openReportPendingIntent(applicationContext, job.batchId))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, progress, false)
            .addAction(
                android.R.drawable.ic_media_pause, "Pause • ခဏရပ်",
                CopyReports.actionPendingIntent(
                    applicationContext, TransferActionReceiver.ACTION_PAUSE, job.id
                )
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel, "Cancel • ရပ်ရန်",
                CopyReports.actionPendingIntent(
                    applicationContext, TransferActionReceiver.ACTION_CANCEL, job.id
                )
            )
            .build()
        // Per-job notification ID (full hash) so concurrent/paused jobs
        // never overwrite each other's foreground notification.
        val notificationId = 0x30000000 or (job.id.hashCode() and 0x0FFFFFFF)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else ForegroundInfo(notificationId, notification)
    }
}

private fun isProtectedDocumentUri(uri: Uri): Boolean {
    if (uri.scheme == "file") {
        val path = runCatching { File(uri.path ?: return false).canonicalPath }.getOrDefault("")
        return InternalStoragePolicy.isProtectedPath(path)
    }
    if (uri.scheme != "content") return false
    val ids = buildList {
        runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()?.let(::add)
        runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()?.let(::add)
    }
    return ids.any(InternalStoragePolicy::isProtectedDocumentId)
}

private class JobCancelledException : Exception()

private class JobPausedException : Exception()

private fun isProtectedAndroidPath(file: File): Boolean = InternalStoragePolicy.isProtectedPath(file.canonicalPath)

private fun openSourceStream(context: Context, uri: Uri): InputStream {
    val raw = if (uri.scheme == "file") FileInputStream(File(uri.path ?: throw IllegalStateException("Invalid source path")))
        else context.contentResolver.openInputStream(uri) ?: throw IllegalStateException("Source file is unavailable")
    // Buffered wrapper aggregates short provider reads; closing it closes
    // the underlying SAF/file stream (callers always use `use {}`).
    return BufferedInputStream(raw, COPY_BUFFER_BYTES)
}

private fun deleteSourceUri(context: Context, uri: Uri): Boolean = runCatching {
    if (uri.scheme == "file") {
        val file = File(uri.path ?: return false)
        !isProtectedAndroidPath(file) && file.isFile && file.delete()
    } else {
        if (isProtectedDocumentUri(uri)) return false
        val document = DocumentFile.fromSingleUri(context, uri) ?: return false
        document.exists() && document.delete()
    }
}.getOrDefault(false)

private fun filesMatchUris(context: Context, source: Uri, destination: Uri, expectedSize: Long): Boolean {
    fun digest(uri: Uri): Pair<Long, ByteArray>? = runCatching {
        val hash = MessageDigest.getInstance("SHA-256")
        var count = 0L
        openSourceStream(context, uri).use { input ->
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                hash.update(buffer, 0, n)
                count += n
            }
        }
        count to hash.digest()
    }.getOrNull()
    val original = digest(source) ?: return false
    val copied = digest(destination) ?: return false
    return original.first == copied.first && (expectedSize <= 0L || original.first == expectedSize) &&
        MessageDigest.isEqual(original.second, copied.second)
}


private fun deleteSourceIfConfirmed(context: Context, source: Uri): Boolean {
    return deleteSourceUri(context, source)
}

private fun filesMatch(context: Context, source: Uri, destination: Uri, expectedSize: Long): Boolean {
    fun digest(uri: Uri): Pair<Long, ByteArray>? {
        val stream = runCatching { openSourceStream(context, uri) }.getOrNull() ?: return null
        val hash = MessageDigest.getInstance("SHA-256")
        var count = 0L
        stream.use { input ->
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                hash.update(buffer, 0, read)
                count += read
            }
        }
        return count to hash.digest()
    }
    return runCatching {
        val original = digest(source) ?: return false
        val copied = digest(destination) ?: return false
        original.first == copied.first &&
            (expectedSize <= 0L || original.first == expectedSize) &&
            MessageDigest.isEqual(original.second, copied.second)
    }.getOrDefault(false)
}

/** Free-space reserve scaled to the file: min(128MB, max(8MB, size/10)). */
private fun scaledReserveBytes(fileSize: Long): Long {
    if (fileSize <= 0L) return 8L * 1024L * 1024L
    return minOf(128L * 1024L * 1024L, maxOf(8L * 1024L * 1024L, fileSize / 10L))
}

/**
 * Errors retrying cannot fix — fail immediately instead of burning the
 * automatic-retry budget and delaying the truthful report: permission /
 * restricted locations, unsafe names, hash mismatch, name conflicts and
 * insufficient space. Drive-disconnect IO errors stay retryable.
 */
private fun isNonRetryableError(error: Exception, message: String): Boolean {
    if (error is SecurityException) return true
    val markers = listOf(
        "not enough space", "restricted", "unsafe", "permission",
        "sha-256 verification failed", "already exists", "appeared during copy",
        "refusing to overwrite", "not writable", "invalid destination",
        "invalid internal destination", "must be phone storage",
        "kept safe", "backup name"
    )
    return markers.any { message.contains(it, ignoreCase = true) }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = -1
    do { value /= 1024.0; index++ } while (value >= 1024 && index < units.lastIndex)
    return String.format(java.util.Locale.US, "%.1f %s", value, units[index])
}

/**
 * Live speed / ETA for one copy (or one verify read-back) pass.
 *
 * poll() returns at most one report per PROGRESS_REPORT_INTERVAL_MS, so
 * progress persistence (a whole-queue SharedPreferences commit) and the
 * foreground notification update at most ~2x/second however fast the copy
 * is; small files that finish inside one interval report no intermediate
 * progress at all and go straight to Completed. Percent is still exactly
 * bytesDone/totalBytes, capped at 99 until the job completes.
 * Speed is an exponentially smoothed bytes/second over report intervals,
 * so one slow USB stall does not make the ETA jump wildly.
 */
private class CopyProgressTracker(private val totalBytes: Long) {
    private var lastReportNanos = System.nanoTime()
    private var lastReportBytes = 0L
    private var lastCancelPollNanos = 0L
    private var smoothedBytesPerSecond = 0.0

    var speedBytesPerSecond: Long = 0L
        private set
    var etaSeconds: Long = -1L
        private set

    /** True at most once per interval (and on the first call). */
    fun shouldPollCancelled(): Boolean {
        val now = System.nanoTime()
        if (lastCancelPollNanos != 0L &&
            (now - lastCancelPollNanos) / 1_000_000L < PROGRESS_REPORT_INTERVAL_MS) return false
        lastCancelPollNanos = now
        return true
    }

    /** (percent, "12.4 MB/s • ~2m 10s left") or null if throttled. */
    fun poll(bytesDone: Long): Pair<Int, String>? {
        val now = System.nanoTime()
        val elapsedMs = (now - lastReportNanos) / 1_000_000L
        if (elapsedMs < PROGRESS_REPORT_INTERVAL_MS) return null
        val deltaBytes = bytesDone - lastReportBytes
        if (deltaBytes > 0L && elapsedMs > 0L) {
            val instant = deltaBytes * 1000.0 / elapsedMs.toDouble()
            smoothedBytesPerSecond = if (smoothedBytesPerSecond <= 0.0) instant
                else smoothedBytesPerSecond * 0.65 + instant * 0.35
        }
        lastReportNanos = now
        lastReportBytes = bytesDone
        speedBytesPerSecond = smoothedBytesPerSecond.toLong()
        etaSeconds = if (totalBytes > bytesDone && smoothedBytesPerSecond > 0.0) {
            ((totalBytes - bytesDone) / smoothedBytesPerSecond).toLong()
        } else -1L
        val percent = if (totalBytes <= 0L) 0
            else ((bytesDone * 100L) / totalBytes).toInt().coerceIn(0, 99)
        return percent to formatSpeedEta(smoothedBytesPerSecond, totalBytes, bytesDone)
    }
}

private fun formatSpeedEta(bytesPerSecond: Double, totalBytes: Long, bytesDone: Long): String {
    if (bytesPerSecond <= 0.0) return ""
    val speed = if (bytesPerSecond < 1024.0 * 1024.0) {
        String.format(java.util.Locale.US, "%.0f KB/s", bytesPerSecond / 1024.0)
    } else {
        String.format(java.util.Locale.US, "%.1f MB/s", bytesPerSecond / (1024.0 * 1024.0))
    }
    if (totalBytes <= 0L || bytesDone >= totalBytes) return speed
    val eta = ((totalBytes - bytesDone) / bytesPerSecond).toLong()
    return speed + " • ~" + formatEta(eta) + " left"
}

private fun formatEta(totalSeconds: Long): String = when {
    totalSeconds < 60L -> "${totalSeconds}s"
    totalSeconds < 3600L -> "${totalSeconds / 60L}m ${totalSeconds % 60L}s"
    else -> "${totalSeconds / 3600L}h ${(totalSeconds % 3600L) / 60L}m"
}
