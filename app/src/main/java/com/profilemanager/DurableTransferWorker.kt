package com.profilemanager

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.provider.DocumentsContract
import android.os.Build
import android.os.StatFs
import androidx.core.app.NotificationCompat
import androidx.documentfile.provider.DocumentFile
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.Data
import java.security.MessageDigest
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class DurableTransferWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    companion object {
        const val KEY_JOB_ID = "job_id"
        private const val CHANNEL = "durable_transfers"
        // Jobs are scheduled independently (so one failure cannot strand the
        // queue) but copies still run one at a time.
        private val copySemaphore = kotlinx.coroutines.sync.Semaphore(1)
    }

    override suspend fun doWork(): Result {
        copySemaphore.acquire()
        try {
            return doWorkLocked()
        } finally {
            copySemaphore.release()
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
            setForeground(foregroundInfo("Preparing ${job.fileName}", 0))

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
            if (TransferQueue.get(applicationContext, jobId)?.state == "Cancelled") {
                return@withContext Result.success()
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
            if (existingFinal != null) {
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
                    if (!TransferQueue.saveUnlessCancelled(applicationContext, job.copy(state = "Skipped", message = "A file with this name already exists"), id.toString())) {
                        throw IllegalStateException("Could not persist destination conflict state")
                    }
                }
                return@withContext Result.success()
            }

            val available = StatFs(android.os.Environment.getDataDirectory().absolutePath).availableBytes
            val reserve = 128L * 1024L * 1024L
            val requiredWithReserve = if (job.size > Long.MAX_VALUE - reserve) Long.MAX_VALUE else job.size + reserve
            if (job.size > 0L && (available <= reserve || job.size > available - reserve)) {
                if (!TransferQueue.saveUnlessCancelled(applicationContext, job.copy(state = "Failed", message = "Not enough internal storage. Need about ${formatBytes(requiredWithReserve)}; available ${formatBytes(available)}"), id.toString())) {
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
            val sourceDigest = MessageDigest.getInstance("SHA-256")
            var bytesCopied = 0L
            var lastReportedPercent = -1
            try {
                val input = openSourceStream(applicationContext, source)
                val output = applicationContext.contentResolver.openOutputStream(temp.uri, "w")
                    ?: throw IllegalStateException("Cannot write to destination")
                input.use { src ->
                    output.use { dst ->
                        val buffer = ByteArray(1024 * 1024)
                        while (true) {
                            if (isStopped) throw CancellationException("Worker stopped")
                            if (TransferQueue.get(applicationContext, jobId)?.state == "Cancelled") throw JobCancelledException()
                            val count = src.read(buffer)
                            if (count < 0) break
                            dst.write(buffer, 0, count)
                            sourceDigest.update(buffer, 0, count)
                            bytesCopied += count
                            val percent = if (job.size <= 0L) 0 else ((bytesCopied * 100) / job.size).toInt().coerceIn(0, 99)
                            if (percent != lastReportedPercent) {
                                lastReportedPercent = percent
                                setProgress(Data.Builder().putInt("progress", percent).putLong("bytes", bytesCopied).build())
                                if (!TransferQueue.updateProgress(
                                        applicationContext, jobId, id.toString(), percent, "Copying ${job.fileName}: $percent%"
                                    )) throw JobCancelledException()
                                setForeground(foregroundInfo("Copying ${job.fileName}", percent))
                            }
                        }
                        dst.flush()
                    }
                }
                if (job.size > 0L && bytesCopied != job.size) throw IllegalStateException("File size changed during transfer")
                if (isStopped) throw CancellationException("Transfer cancelled")

                val destinationDigest = MessageDigest.getInstance("SHA-256")
                var verifiedBytes = 0L
                val verify = applicationContext.contentResolver.openInputStream(temp.uri)
                    ?: throw IllegalStateException("Cannot read copied file for verification")
                verify.use { stream ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        if (isStopped) throw CancellationException("Worker stopped")
                        if (TransferQueue.get(applicationContext, jobId)?.state == "Cancelled") throw JobCancelledException()
                        val count = stream.read(buffer)
                        if (count < 0) break
                        destinationDigest.update(buffer, 0, count)
                        verifiedBytes += count
                    }
                }
                if (verifiedBytes != bytesCopied ||
                    !sourceDigest.digest().contentEquals(destinationDigest.digest())) {
                    throw IllegalStateException("SHA-256 verification failed")
                }
                if (TransferQueue.get(applicationContext, jobId)?.state == "Cancelled") throw JobCancelledException()
                if (!TransferQueue.markFinalizing(applicationContext, jobId, id.toString())) {
                    val latest = TransferQueue.get(applicationContext, jobId)
                    if (latest?.state == "Cancelled" || latest?.workerId != id.toString() || latest?.state != "Running") {
                        throw JobCancelledException()
                    }
                    throw IllegalStateException("Could not persist finalizing state")
                }
                if (destination.findFile(job.fileName) != null) {
                    throw IllegalStateException("Destination name appeared during copy; refusing to overwrite")
                }
                if (!temp.renameTo(job.fileName)) {
                    throw IllegalStateException("Storage provider cannot finalize the temporary file")
                }
                if (!TransferQueue.saveUnlessCancelled(applicationContext, job.copy(
                        state = "DestinationVerified", progress = 99,
                        message = "Destination renamed and SHA-256 verified; finalizing"
                    ), id.toString())) throw IllegalStateException("Transfer state changed before finalization")
                var completionMessage = "Copied and SHA-256 verified"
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
            } catch (cancelled: JobCancelledException) {
                temp.delete()
                // The UI already committed the Cancelled state; never overwrite a newer terminal state here.
                return@withContext Result.success()
            } catch (cancelled: CancellationException) {
                temp.delete()
                TransferQueue.markInterruptedUnlessCancelled(
                    applicationContext, jobId, "Interrupted by Android; retry will restart this file from the beginning", id.toString()
                )
                throw cancelled
            } catch (error: Exception) {
                temp.delete()
                throw error
            }
        } catch (cancelled: CancellationException) {
            TransferQueue.markInterruptedUnlessCancelled(
                applicationContext, jobId, "Interrupted by Android; retry will restart this file from the beginning", id.toString()
            )
            throw cancelled
        } catch (error: Exception) {
            val message = error.message ?: "Transfer failed"
            if (runAttemptCount < 2 && !message.contains("not enough internal storage", true)) {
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
        if (!canonicalRoot.isDirectory || canonicalRoot != android.os.Environment.getExternalStorageDirectory().canonicalFile) {
            throw IllegalStateException("Internal destination must be the shared-storage root")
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
        if (!destination.isDirectory || isProtectedAndroidPath(destination)) throw IllegalStateException("Internal destination folder is unavailable or restricted")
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
        if (finalFile.exists()) {
            if (recoveringFinalizing && finalFile.isFile && filesMatchUris(applicationContext, source, Uri.fromFile(finalFile), job.size)) {
                if (!TransferQueue.saveUnlessCancelled(applicationContext, job.copy(state="DestinationVerified", progress=99, message="Recovered verified destination; finalizing"), id.toString())) throw IllegalStateException("Could not persist recovered verification")
                val removed = if (job.moveAfterCopy) deleteSourceUri(applicationContext, source) else false
                val msg = if (!job.moveAfterCopy) "Copied and SHA-256 verified (recovered)" else if (removed) "Moved successfully; source removed after recovery" else "Destination verified; source removal could not be confirmed"
                if (!TransferQueue.saveUnlessCancelled(applicationContext, job.copy(state="Completed", progress=100, message=msg), id.toString())) throw IllegalStateException("Could not persist recovered completion")
                return Result.success()
            }
            if (!TransferQueue.saveUnlessCancelled(applicationContext, job.copy(state="Skipped", message="A file with this name already exists"), id.toString())) throw IllegalStateException("Could not persist destination conflict")
            return Result.success()
        }

        val available = StatFs(destination.absolutePath).availableBytes
        val reserve = 128L * 1024L * 1024L
        if (job.size > 0L && (available <= reserve || job.size > available - reserve)) {
            if (!TransferQueue.saveUnlessCancelled(applicationContext, job.copy(state="Failed", message="Not enough internal storage"), id.toString())) throw IllegalStateException("Could not persist insufficient-storage state")
            return Result.success()
        }

        val temp = File(destination, ".profilemanager-${job.id}-${job.attempt}.part")
        if (temp.exists() && (!temp.isFile || !temp.delete())) throw IllegalStateException("Cannot remove this job's stale partial file")
        val sourceDigest = MessageDigest.getInstance("SHA-256")
        var bytesCopied = 0L
        try {
            openSourceStream(applicationContext, source).use { input ->
                FileOutputStream(temp, false).use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    var lastPercent = -1
                    while (true) {
                        if (isStopped) throw CancellationException("Worker stopped")
                        if (TransferQueue.get(applicationContext, job.id)?.state == "Cancelled") throw JobCancelledException()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        sourceDigest.update(buffer, 0, n)
                        bytesCopied += n
                        val percent = if (job.size <= 0L) 0 else ((bytesCopied * 100) / job.size).toInt().coerceIn(0, 99)
                        if (percent != lastPercent) {
                            lastPercent = percent
                            setProgress(Data.Builder().putInt("progress", percent).putLong("bytes", bytesCopied).build())
                            if (!TransferQueue.updateProgress(applicationContext, job.id, id.toString(), percent, "Copying ${job.fileName}: $percent%")) throw JobCancelledException()
                            setForeground(foregroundInfo("Copying ${job.fileName}", percent))
                        }
                    }
                    output.flush()
                    output.fd.sync()
                }
            }
            if (job.size > 0L && bytesCopied != job.size) throw IllegalStateException("File size changed during transfer")
            if (isStopped) throw CancellationException("Worker stopped")
            if (TransferQueue.get(applicationContext, job.id)?.state == "Cancelled") throw JobCancelledException()
            val destinationDigest = MessageDigest.getInstance("SHA-256")
            var verifiedBytes = 0L
            FileInputStream(temp).use { input ->
                val buffer = ByteArray(1024 * 1024)
                while (true) {
                    if (isStopped) throw CancellationException("Worker stopped")
                    if (TransferQueue.get(applicationContext, job.id)?.state == "Cancelled") throw JobCancelledException()
                    val n = input.read(buffer)
                    if (n < 0) break
                    destinationDigest.update(buffer, 0, n)
                    verifiedBytes += n
                }
            }
            if (verifiedBytes != bytesCopied || !MessageDigest.isEqual(sourceDigest.digest(), destinationDigest.digest())) throw IllegalStateException("SHA-256 verification failed")
            if (!TransferQueue.markFinalizing(applicationContext, job.id, id.toString())) {
                val latest = TransferQueue.get(applicationContext, job.id)
                if (latest?.state == "Cancelled" || latest?.workerId != id.toString()) throw JobCancelledException()
                throw IllegalStateException("Could not persist internal transfer finalizing state")
            }
            if (finalFile.exists()) throw IllegalStateException("Destination name appeared during copy; refusing to overwrite")
            runCatching { Files.move(temp.toPath(), finalFile.toPath()) }.getOrElse { throw IllegalStateException("Could not finalize internal-storage file without overwriting an existing name", it) }
            if (!TransferQueue.saveUnlessCancelled(applicationContext, job.copy(state="DestinationVerified", progress=99, message="Destination renamed and SHA-256 verified; finalizing"), id.toString())) throw IllegalStateException("Could not persist verified destination state")
            val removed = if (job.moveAfterCopy) deleteSourceUri(applicationContext, source) else false
            val msg = if (!job.moveAfterCopy) "Copied and SHA-256 verified" else if (removed) "Moved successfully; destination SHA-256 verified and source removed" else "Destination copied and SHA-256 verified; source could not be deleted"
            if (!TransferQueue.saveUnlessCancelled(applicationContext, job.copy(state="Completed", progress=100, message=msg), id.toString())) throw IllegalStateException("Could not persist completed transfer state")
            return Result.success()
        } catch (cancelled: JobCancelledException) {
            temp.delete()
            return Result.success()
        } catch (cancelled: CancellationException) {
            temp.delete()
            TransferQueue.markInterruptedUnlessCancelled(applicationContext, job.id, "Interrupted by Android; retry restarts from byte zero", id.toString())
            throw cancelled
        } catch (error: Exception) {
            temp.delete()
            throw error
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = applicationContext.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "File transfers", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun foregroundInfo(message: String, progress: Int): ForegroundInfo {
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Pro File Manager")
            .setContentText(message)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, progress, false)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(5100, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else ForegroundInfo(5100, notification)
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

private fun isProtectedAndroidPath(file: File): Boolean = InternalStoragePolicy.isProtectedPath(file.canonicalPath)

private fun openSourceStream(context: Context, uri: Uri): InputStream =
    if (uri.scheme == "file") FileInputStream(File(uri.path ?: throw IllegalStateException("Invalid source path")))
    else context.contentResolver.openInputStream(uri) ?: throw IllegalStateException("Source file is unavailable")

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
            val buffer = ByteArray(1024 * 1024)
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
            val buffer = ByteArray(1024 * 1024)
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

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = -1
    do { value /= 1024.0; index++ } while (value >= 1024 && index < units.lastIndex)
    return String.format(java.util.Locale.US, "%.1f %s", value, units[index])
}
