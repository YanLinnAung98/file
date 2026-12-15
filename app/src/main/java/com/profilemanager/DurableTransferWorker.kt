package com.profilemanager

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.StatFs
import androidx.core.app.NotificationCompat
import androidx.documentfile.provider.DocumentFile
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.security.MessageDigest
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
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val jobId = inputData.getString(KEY_JOB_ID) ?: return@withContext Result.failure()
        val job = TransferQueue.get(applicationContext, jobId) ?: return@withContext Result.failure()
        try {
            if (!TransferQueue.markRunning(applicationContext, job)) return@withContext Result.success()
            ensureChannel()
            setForeground(foregroundInfo("Preparing ${job.fileName}", 0))

            val source = Uri.parse(job.sourceUri)
            val destination = DocumentFile.fromTreeUri(applicationContext, Uri.parse(job.destinationUri))
                ?: throw IllegalStateException("Destination folder is no longer accessible")
            if (TransferQueue.get(applicationContext, jobId)?.state == "Cancelled") {
                return@withContext Result.success()
            }
            if (destination.findFile(job.fileName) != null) {
                TransferQueue.save(applicationContext, job.copy(state = "Skipped", message = "A file with this name already exists"))
                return@withContext Result.success()
            }

            val available = StatFs(android.os.Environment.getDataDirectory().absolutePath).availableBytes
            val reserve = 128L * 1024L * 1024L
            if (available < job.size + reserve) {
                TransferQueue.save(applicationContext, job.copy(state = "Failed", message = "Not enough internal storage. Need about ${formatBytes(job.size + reserve)}; available ${formatBytes(available)}"))
                return@withContext Result.success()
            }

            val tempName = ".${job.fileName}.profilemanager-part"
            destination.findFile(tempName)?.delete()
            val temp = destination.createFile("application/octet-stream", tempName)
                ?: throw IllegalStateException("Cannot create temporary destination file")
            val sourceDigest = MessageDigest.getInstance("SHA-256")
            var bytesCopied = 0L
            var lastReportedPercent = -1
            try {
                val input = applicationContext.contentResolver.openInputStream(source)
                    ?: throw IllegalStateException("Source media is unavailable. Reconnect the USB / SD card.")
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
                                setProgress(workDataOf("progress" to percent, "bytes" to bytesCopied))
                                if (!TransferQueue.updateProgress(
                                        applicationContext, jobId, percent, "Copying ${job.fileName}: $percent%"
                                    )) throw JobCancelledException()
                                setForeground(foregroundInfo("Copying ${job.fileName}", percent))
                            }
                        }
                        dst.flush()
                    }
                }
                if (bytesCopied != job.size) throw IllegalStateException("File size changed during transfer")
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
                if (!TransferQueue.markFinalizing(applicationContext, jobId)) throw JobCancelledException()
                if (destination.findFile(job.fileName) != null) {
                    throw IllegalStateException("Destination name appeared during copy; refusing to overwrite")
                }
                if (!temp.renameTo(job.fileName)) {
                    throw IllegalStateException("Storage provider cannot finalize the temporary file")
                }
                TransferQueue.save(applicationContext, job.copy(
                    state = "Completed", progress = 100, message = "Copied and SHA-256 verified"
                ))
                Result.success()
            } catch (cancelled: JobCancelledException) {
                temp.delete()
                TransferQueue.save(applicationContext, job.copy(state = "Cancelled", message = "Cancelled by user"))
                return@withContext Result.success()
            } catch (cancelled: CancellationException) {
                temp.delete()
                throw cancelled
            } catch (error: Exception) {
                temp.delete()
                throw error
            }
        } catch (cancelled: CancellationException) {
            TransferQueue.save(applicationContext, job.copy(state = "Cancelled", message = "Transfer cancelled"))
            throw cancelled
        } catch (error: Exception) {
            if (TransferQueue.get(applicationContext, jobId)?.state == "Cancelled") {
                TransferQueue.save(applicationContext, job.copy(state = "Cancelled", message = "Cancelled by user"))
                return@withContext Result.success()
            }
            val message = error.message ?: "Transfer failed"
            if (runAttemptCount < 2 && !message.contains("not enough internal storage", true)) {
                TransferQueue.save(applicationContext, job.copy(state = "Queued", message = "Temporary error; automatic retry scheduled: " + message))
                Result.retry()
            } else {
                TransferQueue.save(applicationContext, job.copy(state = "Failed", message = message))
                Result.success()
            }
        }
    }

    override fun onStopped() {
        super.onStopped()
        val id = inputData.getString(KEY_JOB_ID) ?: return
        val job = TransferQueue.get(applicationContext, id) ?: return
        if (job.state == "Running") {
            TransferQueue.save(applicationContext, job.copy(state = "Interrupted", message = "Worker stopped. Retry is available."))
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

private class JobCancelledException : Exception()

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = -1
    do { value /= 1024.0; index++ } while (value >= 1024 && index < units.lastIndex)
    return String.format(java.util.Locale.US, "%.1f %s", value, units[index])
}
