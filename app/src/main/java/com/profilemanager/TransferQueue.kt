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
    val conflictPolicy: String = "skip"
)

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
                    conflictPolicy = item.optString("conflictPolicy", "skip")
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
        if (current.state in setOf("Cancelled", "Completed", "Failed", "Skipped", "DestinationVerified") || current.workerId != workerId) return false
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
        val jobs = all(context).filterNot { it.id == job.id }.toMutableList()
        jobs.add(job)
        val activeStates = setOf("Queued", "Running", "Finalizing", "Interrupted", "DestinationVerified")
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
            })
        }
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_JOBS, array.toString()).commit()
    }

    fun enqueue(context: Context, sourceUri: Uri, destinationUri: Uri, destinationPath: List<String>, fileName: String, size: Long, moveAfterCopy: Boolean = false, conflictPolicy: String = "skip") {
        val job = TransferJob(
            id = UUID.randomUUID().toString(),
            sourceUri = sourceUri.toString(),
            destinationUri = destinationUri.toString(),
            fileName = fileName,
            size = size,
            moveAfterCopy = moveAfterCopy,
            destinationPath = destinationPath,
            conflictPolicy = if (conflictPolicy == "replace") "replace" else "skip"
        )
        if (!save(context, job)) throw IllegalStateException("Could not save transfer job to local storage")
        schedule(context, job)
    }

    @Synchronized
    fun retry(context: Context, old: TransferJob) {
        val current = get(context, old.id) ?: return
        if (current.state !in setOf("Failed", "Interrupted", "Cancelled", "Skipped")) return
        val retry = current.copy(
            state = "Queued", progress = 0, message = "Retry queued",
            attempt = current.attempt + 1, workerId = ""
        )
        if (!save(context, retry)) return
        schedule(context, retry)
    }

    private fun schedule(context: Context, job: TransferJob) {
        val request = OneTimeWorkRequestBuilder<DurableTransferWorker>()
            .setInputData(Data.Builder().putString(DurableTransferWorker.KEY_JOB_ID, job.id).build())
            .addTag("pro_file_manager_transfer")
            .addTag("job-" + job.id)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 20, java.util.concurrent.TimeUnit.SECONDS)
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
        if (current.state != "Queued" && current.state != "Running") return false
        return save(context, current.copy(state = "Cancelled", message = "Cancelled by user", workerId = ""))
    }
}
