package com.profilemanager

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject

/** One failed/cancelled file inside a [CopyReport], with a friendly reason. */
data class CopyReportFailure(
    val jobId: String,
    val fileName: String,
    val reason: String
)

/**
 * Truthful completion report for one copy batch. Every number is counted
 * from the actual persisted job results at finalize time; nothing is
 * estimated. Reports are persisted so an app restart never loses them.
 */
data class CopyReport(
    val batchId: String,
    val destinationLabel: String,
    val startedAt: Long,
    val finishedAt: Long,
    val total: Int,
    val succeeded: Int,
    val failed: Int,
    val skipped: Int,
    val cancelled: Int,
    val totalBytes: Long,
    val copiedBytes: Long,
    val failures: List<CopyReportFailure>,
    val skippedNames: List<String>
) {
    val elapsedMs: Long get() = (finishedAt - startedAt).coerceAtLeast(0L)
    val allSucceeded: Boolean get() = total > 0 && succeeded == total
}

object CopyReports {
    private const val PREFS = "copy_reports"
    private const val KEY_REPORTS = "reports"
    private const val MAX_REPORTS = 20
    const val CHANNEL_REPORTS = "copy_reports"
    const val CHANNEL_TRANSFERS = "durable_transfers"
    const val NOTIFICATION_ID_PAUSED = 5102
    const val NOTIFICATION_ID_REPORT = 5103
    const val EXTRA_OPEN_TAB = "open_tab"
    const val EXTRA_REPORT_BATCH_ID = "report_batch_id"
    const val TAB_FILE_CONSOLE = 1

    @Synchronized
    fun all(context: Context): List<CopyReport> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_REPORTS, "[]") ?: "[]"
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val failures = item.optJSONArray("failures")?.let { failureArray ->
                    (0 until failureArray.length()).mapNotNull { failureIndex ->
                        val failure = failureArray.optJSONObject(failureIndex)
                            ?: return@mapNotNull null
                        CopyReportFailure(
                            jobId = failure.optString("jobId"),
                            fileName = failure.optString("fileName"),
                            reason = failure.optString("reason")
                        )
                    }
                } ?: emptyList()
                val skippedNames = item.optJSONArray("skippedNames")?.let { skippedArray ->
                    (0 until skippedArray.length()).mapNotNull {
                        skippedArray.optString(it).takeIf { name -> name.isNotBlank() }
                    }
                } ?: emptyList()
                CopyReport(
                    batchId = item.optString("batchId"),
                    destinationLabel = item.optString("destinationLabel"),
                    startedAt = item.optLong("startedAt"),
                    finishedAt = item.optLong("finishedAt"),
                    total = item.optInt("total"),
                    succeeded = item.optInt("succeeded"),
                    failed = item.optInt("failed"),
                    skipped = item.optInt("skipped"),
                    cancelled = item.optInt("cancelled"),
                    totalBytes = item.optLong("totalBytes"),
                    copiedBytes = item.optLong("copiedBytes"),
                    failures = failures,
                    skippedNames = skippedNames
                )
            }.filter { it.batchId.isNotBlank() }
                .sortedByDescending { it.finishedAt }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun latest(context: Context): CopyReport? = all(context).firstOrNull()

    fun byBatchId(context: Context, batchId: String): CopyReport? =
        all(context).firstOrNull { it.batchId == batchId }

    /**
     * Finalize every batch whose jobs are all in a terminal state and which
     * has no report yet. Called after worker transitions, cancel, pause and
     * on app start, so a batch finished while the app was killed still gets
     * its report (and completion notification) on next launch.
     * Returns the newly created reports.
     */
    @Synchronized
    fun maybeFinalize(context: Context, notify: Boolean = true): List<CopyReport> {
        val jobs = TransferQueue.all(context)
        val existing = all(context)
        val reportedBatchIds = existing.map { it.batchId }.toSet()
        val newReports = mutableListOf<CopyReport>()
        jobs.filter { it.batchId.isNotBlank() }
            .groupBy { it.batchId }
            .forEach { (batchId, batchJobs) ->
                if (batchId in reportedBatchIds) return@forEach
                if (batchJobs.any { !it.isTerminal }) return@forEach
                // Never finalize a partial batch: the batch must be sealed
                // (no jobs added for the quiet period, or a known total
                // from the retry paths) and every expected job present.
                val expected = TransferQueue.batchSealedExpected(
                    context, batchId, batchJobs.size) ?: return@forEach
                if (batchJobs.size != expected) return@forEach
                val report = CopyReport(
                    batchId = batchId,
                    destinationLabel = batchJobs.firstOrNull { it.batchLabel.isNotBlank() }
                        ?.batchLabel ?: "Copy",
                    startedAt = batchJobs.minOf { it.createdAt },
                    finishedAt = batchJobs.maxOf { if (it.finishedAt > 0L) it.finishedAt else it.createdAt },
                    total = batchJobs.size,
                    succeeded = batchJobs.count { it.state == "Completed" },
                    failed = batchJobs.count { it.state == "Failed" },
                    skipped = batchJobs.count { it.state == "Skipped" },
                    cancelled = batchJobs.count { it.state == "Cancelled" },
                    totalBytes = batchJobs.sumOf { it.size.coerceAtLeast(0L) },
                    copiedBytes = batchJobs.filter { it.state == "Completed" }
                        .sumOf { it.size.coerceAtLeast(0L) },
                    failures = batchJobs
                        .filter { it.state == "Failed" || it.state == "Cancelled" }
                        .sortedBy { it.fileName.lowercase() }
                        .map { CopyReportFailure(it.id, it.fileName, friendlyReason(it)) },
                    skippedNames = batchJobs.filter { it.state == "Skipped" }
                        .sortedBy { it.fileName.lowercase() }
                        .map { it.fileName }
                )
                newReports.add(report)
            }
        if (newReports.isEmpty()) return emptyList()
        val retained = (newReports + existing)
            .distinctBy { it.batchId }
            .sortedByDescending { it.finishedAt }
            .take(MAX_REPORTS)
        val array = JSONArray()
        retained.forEach { report ->
            array.put(JSONObject().apply {
                put("batchId", report.batchId)
                put("destinationLabel", report.destinationLabel)
                put("startedAt", report.startedAt)
                put("finishedAt", report.finishedAt)
                put("total", report.total)
                put("succeeded", report.succeeded)
                put("failed", report.failed)
                put("skipped", report.skipped)
                put("cancelled", report.cancelled)
                put("totalBytes", report.totalBytes)
                put("copiedBytes", report.copiedBytes)
                put("failures", JSONArray().apply {
                    report.failures.forEach { failure ->
                        put(JSONObject().apply {
                            put("jobId", failure.jobId)
                            put("fileName", failure.fileName)
                            put("reason", failure.reason)
                        })
                    }
                })
                put("skippedNames", JSONArray(report.skippedNames))
            })
        }
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_REPORTS, array.toString()).commit()
        if (!saved) return emptyList()
        if (notify) newReports.forEach { postCompletionNotification(context, it) }
        return newReports
    }

    /** Friendly Burmese+English reason; never raw paths or error codes. */
    fun friendlyReason(job: TransferJob): String {
        val message = job.message
        return when {
            job.state == "Cancelled" ->
                "ရပ်လိုက်သည် • Cancelled"
            message.contains("not enough space", ignoreCase = true) ->
                "နေရာမလုံလောက်ပါ • Not enough space on the destination"
            message.contains("disconnected", ignoreCase = true) ||
                message.contains("Drive ပြတ်") ->
                "Stick/drive ပြတ်သွားသည် • Drive disconnected — reconnect and retry"
            message.contains("SHA-256 verification failed", ignoreCase = true) ->
                "စစ်ဆေးမှု မအောင်ပါ (file ပျက်ယွင်းနိုင်သည်) • Verification failed — source kept safe"
            message.contains("no longer accessible", ignoreCase = true) ||
                message.contains("unavailable", ignoreCase = true) ||
                message.contains("permission", ignoreCase = true) ->
                "Folder ကို ဖွင့်၍မရပါ • Destination unavailable — check the drive/permission"
            message.contains("restricted", ignoreCase = true) ->
                "ကန့်သတ်ထားသော နေရာဖြစ်သည် • Restricted location (Android/data or obb)"
            message.contains("already exists", ignoreCase = true) ->
                "နာမည်တူ file ရှိနေသည် • A file with this name already exists"
            else ->
                "ကူးယူ၍ မရပါ • Could not copy — tap Retry to try again"
        }
    }

    fun notificationsAllowed(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return false
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_TRANSFERS, "File transfers",
                NotificationManager.IMPORTANCE_LOW
            )
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_REPORTS, "Copy reports",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = "Copy completion reports • ကူးယူပြီးစီးမှု အစီရင်ခံစာ" }
        )
    }

    /** Tap target: opens File Console showing this batch's report. */
    // Full-hash notification IDs: truncated hashes made different
    // jobs/batches overwrite each other's notifications.
    fun reportNotificationId(batchId: String): Int =
        0x20000000 or (batchId.hashCode() and 0x0FFFFFFF)
    fun pausedNotificationId(jobId: String): Int =
        0x10000000 or (jobId.hashCode() and 0x0FFFFFFF)

    fun openReportPendingIntent(context: Context, batchId: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_TAB, TAB_FILE_CONSOLE)
            if (batchId.isNotBlank()) putExtra(EXTRA_REPORT_BATCH_ID, batchId)
        }
        return PendingIntent.getActivity(
            context, batchId.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun actionPendingIntent(context: Context, action: String, jobId: String): PendingIntent {
        val intent = Intent(context, TransferActionReceiver::class.java).apply {
            this.action = action
            putExtra(TransferActionReceiver.EXTRA_JOB_ID, jobId)
        }
        return PendingIntent.getBroadcast(
            context, (action + jobId).hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    @SuppressLint("MissingPermission") // checked in notificationsAllowed()
    private fun postCompletionNotification(context: Context, report: CopyReport) {
        if (!notificationsAllowed(context)) return
        ensureChannels(context)
        val title = if (report.allSucceeded && report.skipped == 0) {
            "Copy ပြီးပါပြီ ✓ • Copy finished"
        } else {
            "Copy ပြီးပါပြီ — စစ်ကြည့်ပါ • Copy finished, please check"
        }
        val text = buildString {
            append("အောင် ${report.succeeded}/${report.total}")
            if (report.failed > 0) append(" • ကျန် ${report.failed}")
            if (report.skipped > 0) append(" • ကျော် ${report.skipped}")
            if (report.cancelled > 0) append(" • ရပ် ${report.cancelled}")
            append(" • ${report.destinationLabel}")
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_REPORTS)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                text + "\nနှိပ်ပြီး အစီရင်ခံစာ ကြည့်ပါ • Tap to see the report" +
                    if (report.failures.isNotEmpty()) {
                        "\nကျန်တဲ့ file တွေကိုပဲ Retry လုပ်လို့ရသည် • Retry failed only is available"
                    } else ""
            ))
            .setContentIntent(openReportPendingIntent(context, report.batchId))
            .setAutoCancel(true)
            .build()
        runCatching {
            NotificationManagerCompat.from(context)
                .notify(reportNotificationId(report.batchId), notification)
        }
    }

    /** Shown when a copy is paused, with working Resume / Cancel actions. */
    @SuppressLint("MissingPermission") // checked in notificationsAllowed()
    fun postPausedNotification(context: Context, job: TransferJob) {
        if (!notificationsAllowed(context)) return
        ensureChannels(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_TRANSFERS)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Copy ခဏရပ်ထားသည် • Copy paused")
            .setContentText(job.fileName)
            .setContentIntent(openReportPendingIntent(context, job.batchId))
            .setOngoing(true)
            .addAction(
                android.R.drawable.ic_media_play, "Resume • ဆက်ကူးရန်",
                actionPendingIntent(context, TransferActionReceiver.ACTION_RESUME, job.id)
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel, "Cancel • ရပ်ရန်",
                actionPendingIntent(context, TransferActionReceiver.ACTION_CANCEL, job.id)
            )
            .build()
        runCatching {
            NotificationManagerCompat.from(context)
                .notify(pausedNotificationId(job.id), notification)
        }
    }

    fun cancelPausedNotification(context: Context, jobId: String) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(pausedNotificationId(jobId))
        }
    }

    /** Legacy no-arg form (MainActivity): clear every paused notification. */
    fun cancelPausedNotification(context: Context) {
        runCatching {
            val manager = NotificationManagerCompat.from(context)
            manager.cancel(NOTIFICATION_ID_PAUSED)
            TransferQueue.all(context).forEach { manager.cancel(pausedNotificationId(it.id)) }
        }
    }
}

/**
 * Notification actions for background copy: Pause / Resume / Cancel act on
 * the persisted queue, so they truly work with the screen off. Not exported;
 * only this app's own PendingIntents can reach it.
 */
class TransferActionReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_PAUSE = "com.profilemanager.action.PAUSE_TRANSFER"
        const val ACTION_RESUME = "com.profilemanager.action.RESUME_TRANSFER"
        const val ACTION_CANCEL = "com.profilemanager.action.CANCEL_TRANSFER"
        const val EXTRA_JOB_ID = "job_id"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val jobId = intent?.getStringExtra(EXTRA_JOB_ID) ?: return
        val job = TransferQueue.get(context, jobId) ?: return
        when (intent.action) {
            ACTION_PAUSE -> {
                if (TransferQueue.pause(context, job)) {
                    CopyReports.postPausedNotification(
                        context, job.copy(state = "Paused")
                    )
                }
            }
            ACTION_RESUME -> {
                if (TransferQueue.resume(context, job)) {
                    CopyReports.cancelPausedNotification(context, jobId)
                }
            }
            ACTION_CANCEL -> {
                if (TransferQueue.cancel(context, job)) {
                    CopyReports.cancelPausedNotification(context, jobId)
                    CopyReports.maybeFinalize(context)
                }
            }
        }
    }
}

/**
 * Delayed batch sealer scheduled (debounced) by every enqueue. Seals the
 * batch once no job has been added for the quiet period, then finalizes
 * its report — this is what guarantees a report for a batch whose jobs all
 * finished before the paste loop had queued the last file.
 */
class BatchFinalizeWorker(
    appContext: Context, params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    companion object { const val KEY_BATCH_ID = "batch_id" }

    override suspend fun doWork(): Result {
        val batchId = inputData.getString(KEY_BATCH_ID) ?: return Result.success()
        if (TransferQueue.sealBatchIfQuiet(applicationContext, batchId)) {
            runCatching { CopyReports.maybeFinalize(applicationContext) }
        }
        // If not quiet yet, sealBatchIfQuiet already rescheduled us.
        return Result.success()
    }
}
