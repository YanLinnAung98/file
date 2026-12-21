package com.profilemanager

import android.content.Context
import android.net.Uri
import androidx.work.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class TransferJob(
    val id: String,
    val sourceUri: String,
    val destinationUri: String,
    val fileName: String,
    val size: Long,
    val state: String = "Queued",
    val progress: Int = 0,
    val message: String = "Waiting",
    val createdAt: Long = System.currentTimeMillis(),
    val attempt: Int = 0,
    val moveAfterCopy: Boolean = false,
    val workerId: String = "",
    val destinationPath: List<String> = emptyList(),
    /** "skip" (never overwrite, default) or "replace" (user explicitly chose). */
    val conflictPolicy: String = "skip",
    /** Jobs queued by one paste share a batch; the copy report is per batch. */
    val batchId: String = "",
    /** Human destination label for the report, e.g. "Phone Storage / Movies". */
    val batchLabel: String = "",
    /** When the job reached a terminal state (0 while still active). */
    val finishedAt: Long = 0L
) {
    val isTerminal: Boolean
        get() = state in setOf("Completed", "Failed", "Skipped", "Cancelled")
    val isActive: Boolean
        get() = state in setOf("Queued", "Running", "Paused", "Interrupted", "Finalizing", "DestinationVerified")
}

object TransferQueue {
    private const val PREFS = "durable_transfer_queue"
    private const val KEY_JOBS = "jobs"

    @Synchronized
    fun all(context: Context): List<TransferJob> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_JOBS, "[]") ?: "[]"
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                TransferJob(
                    id = item.optString("id"),
                    sourceUri = item.optString("sourceUri"),
                    destinationUri = item.optString("destinationUri"),
                    fileName = item.optString("fileName"),
                    size = item.optLong("size"),
                    state = item.optString("state", "Queued"),
                    progress = item.optInt("progress"),
                    message = item.optString("message"),
                    createdAt = item.optLong("createdAt"),
                    attempt = item.optInt("attempt"),
                    moveAfterCopy = item.optBoolean("moveAfterCopy", false),
                    workerId = item.optString("workerId", ""),
                    destinationPath = (item.optJSONArray("destinationPath")?.let { path ->
                        (0 until path.length()).mapNotNull { path.optString(it).takeIf { value -> value.isNotBlank() } }
                    } ?: emptyList()),
                    conflictPolicy = item.optString("conflictPolicy", "skip"),
                    batchId = item.optString("batchId", ""),
                    batchLabel = item.optString("batchLabel", ""),
                    finishedAt = item.optLong("finishedAt", 0L)
                )
            }.sortedByDescending { it.createdAt }
        } catch (_: Exception) { emptyList() }
    }

    @Synchronized
    fun get(context: Context, id: String): TransferJob? = all(context).firstOrNull { it.id == id }

    @Synchronized
    fun markRunning(context: Context, job: TransferJob, workerId: String): Boolean {
        val current = get(context, job.id) ?: return false
        val canClaim = current.state == "Queued" ||
            (current.state in setOf("Running", "Interrupted", "Finalizing", "DestinationVerified") &&
                (current.workerId == workerId || current.workerId.isBlank()))
        if (!canClaim) return false
        // Recovery states must survive re-claim: overwriting Finalizing /
        // DestinationVerified with Running would lose the commit boundary.
        val recovering = current.state in setOf("Finalizing", "DestinationVerified")
        return save(context, current.copy(
            state = if (recovering) current.state else "Running",
            progress = if (recovering) current.progress else 0,
            message = "Preparing or recovering file", workerId = workerId
        ))
    }

    @Synchronized
    fun updateProgress(context: Context, id: String, workerId: String, progress: Int, message: String): Boolean {
        val current = get(context, id) ?: return false
        if (current.state != "Running" || current.workerId != workerId) return false
        return save(context, current.copy(state = "Running", progress = progress, message = message))
    }

    @Synchronized
    fun markFinalizing(
        context: Context, id: String, workerId: String,
        message: String = "Verified; finalizing file"
    ): Boolean {
        val current = get(context, id) ?: return false
        if (current.state != "Running" || current.workerId != workerId) return false
        return save(context, current.copy(state = "Finalizing", progress = 99, message = message))
    }

    @Synchronized
    fun markInterruptedUnlessCancelled(context: Context, id: String, reason: String, workerId: String): Boolean {
        val current = get(context, id) ?: return false
        if (current.state in setOf("Cancelled", "Completed", "Failed", "Skipped", "Paused", "DestinationVerified") || current.workerId != workerId) return false
        return save(context, current.copy(
            state = "Interrupted",
            progress = 0,
            message = reason, workerId = workerId
        ))
    }

    @Synchronized
    fun saveUnlessCancelled(context: Context, job: TransferJob, workerId: String): Boolean {
        val current = get(context, job.id) ?: return false
        if (current.state in setOf("Cancelled", "Completed", "Failed", "Skipped") || current.workerId != workerId) return false
        // Never write the stale workerId captured before markRunning(); retain the
        // current owner so subsequent progress/finalization updates remain valid.
        return save(context, job.copy(workerId = workerId))
    }

    @Synchronized
    fun save(context: Context, job: TransferJob): Boolean {
        // Stamp the terminal moment exactly once so report elapsed times are
        // truthful; a job that becomes active again (retry/resume) clears it.
        val normalized = when {
            job.isTerminal && job.finishedAt == 0L -> job.copy(finishedAt = System.currentTimeMillis())
            !job.isTerminal && job.finishedAt != 0L -> job.copy(finishedAt = 0L)
            else -> job
        }
        val jobs = all(context).filterNot { it.id == normalized.id }.toMutableList()
        jobs.add(normalized)
        val activeStates = setOf("Queued", "Running", "Paused", "Finalizing", "Interrupted", "DestinationVerified")
        val activeJobs = jobs.filter { it.state in activeStates }
        val recentHistory = jobs.filter { it.state !in activeStates }
            .sortedByDescending { it.createdAt }
            .take(100)
        val retainedJobs = (activeJobs + recentHistory).distinctBy { it.id }
        val array = JSONArray()
        retainedJobs.sortedByDescending { it.createdAt }.forEach { item ->
            array.put(JSONObject().apply {
                put("id", item.id); put("sourceUri", item.sourceUri)
                put("destinationUri", item.destinationUri); put("fileName", item.fileName)
                put("size", item.size); put("state", item.state); put("progress", item.progress)
                put("message", item.message); put("createdAt", item.createdAt); put("attempt", item.attempt)
                put("moveAfterCopy", item.moveAfterCopy); put("workerId", item.workerId); put("destinationPath", JSONArray(item.destinationPath)); put("conflictPolicy", item.conflictPolicy)
                put("batchId", item.batchId); put("batchLabel", item.batchLabel); put("finishedAt", item.finishedAt)
            })
        }
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_JOBS, array.toString()).commit()
    }

    fun enqueue(
        context: Context, sourceUri: Uri, destinationUri: Uri, destinationPath: List<String>,
        fileName: String, size: Long, moveAfterCopy: Boolean = false, conflictPolicy: String = "skip",
        batchId: String = "", batchLabel: String = ""
    ) {
        val job = TransferJob(
            id = UUID.randomUUID().toString(),
            sourceUri = sourceUri.toString(),
            destinationUri = destinationUri.toString(),
            fileName = fileName,
            size = size,
            moveAfterCopy = moveAfterCopy,
            destinationPath = destinationPath,
            conflictPolicy = if (conflictPolicy == "replace") "replace" else "skip",
            // Every job belongs to a batch so a completion report is always
            // produced; one paste passes one shared batchId for all its files.
            batchId = batchId.ifBlank { UUID.randomUUID().toString() },
            batchLabel = batchLabel
        )
        if (!save(context, job)) throw IllegalStateException("Could not save transfer job to local storage")
        schedule(context, job)
    }

    @Synchronized
    fun retry(context: Context, old: TransferJob) {
        val current = get(context, old.id) ?: return
        if (current.state !in setOf("Failed", "Interrupted", "Cancelled", "Skipped")) return
        // A retry starts a fresh batch so it gets its own completion report
        // instead of silently rewriting the original batch's report.
        val retry = current.copy(
            state = "Queued", progress = 0, message = "Retry queued",
            attempt = current.attempt + 1, workerId = "", finishedAt = 0L,
            batchId = UUID.randomUUID().toString(),
            batchLabel = current.batchLabel.ifBlank { "Retry" }
        )
        if (!save(context, retry)) return
        schedule(context, retry)
    }

    /**
     * Re-queue only the given failed/cancelled jobs, together as one new
     * batch (the report's "Retry failed only"). Returns how many were queued.
     */
    @Synchronized
    fun retryFailed(context: Context, jobIds: List<String>, batchLabel: String): Int {
        val newBatchId = UUID.randomUUID().toString()
        var queued = 0
        for (id in jobIds.distinct()) {
            val current = get(context, id) ?: continue
            if (current.state !in setOf("Failed", "Interrupted", "Cancelled", "Skipped")) continue
            val retry = current.copy(
                state = "Queued", progress = 0, message = "Retry queued",
                attempt = current.attempt + 1, workerId = "", finishedAt = 0L,
                batchId = newBatchId,
                batchLabel = batchLabel.ifBlank { current.batchLabel }
            )
            if (save(context, retry)) {
                schedule(context, retry)
                queued++
            }
        }
        return queued
    }

    /**
     * Pause a queued/running job. A running worker notices within ~0.5s,
     * discards its hidden .part file and stops; the source is never touched.
     * Finalizing/DestinationVerified cannot pause (commit boundary).
     */
    @Synchronized
    fun pause(context: Context, job: TransferJob): Boolean {
        val current = get(context, job.id) ?: return false
        if (current.state != "Queued" && current.state != "Running") return false
        return save(context, current.copy(
            state = "Paused", progress = 0,
            message = "Paused • ခဏရပ်ထားသည် — Resume နှိပ်ရင် အစက ပြန်ကူးမည်"
        ))
    }

    @Synchronized
    fun resume(context: Context, job: TransferJob): Boolean {
        val current = get(context, job.id) ?: return false
        if (current.state != "Paused") return false
        val resumed = current.copy(
            state = "Queued", progress = 0, message = "Resumed; waiting to copy",
            attempt = current.attempt + 1, workerId = "", finishedAt = 0L
        )
        if (!save(context, resumed)) return false
        schedule(context, resumed)
        return true
    }

    private fun schedule(context: Context, job: TransferJob) {
        val request = OneTimeWorkRequestBuilder<DurableTransferWorker>()
            .setInputData(Data.Builder().putString(DurableTransferWorker.KEY_JOB_ID, job.id).build())
            .addTag("pro_file_manager_transfer")
            .addTag("job-" + job.id)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 20, java.util.concurrent.TimeUnit.SECONDS)
            // Expedited so the foreground-service copy starts promptly while
            // the app is in front (Android 12+ restricts FGS starts from the
            // background); if the expedited quota is exhausted WorkManager
            // falls back to a normal request instead of dropping the job.
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        // One unique work per job: a failed/cancelled job must never cancel
        // the jobs queued behind it (the old single APPEND chain did that).
        // Serialization happens inside the worker via a semaphore.
        WorkManager.getInstance(context)
            .beginUniqueWork("transfer-" + job.id, ExistingWorkPolicy.REPLACE, request)
            .enqueue()
    }

    @Synchronized
    fun cancel(context: Context, job: TransferJob): Boolean {
        val current = get(context, job.id) ?: return false
        // Finalizing is the commit boundary: once verification has passed and
        // the atomic rename begins, cancellation must not report a false cancel.
        if (current.state != "Queued" && current.state != "Running" && current.state != "Paused") return false
        return save(context, current.copy(state = "Cancelled", message = "Cancelled by user", workerId = ""))
    }
}
