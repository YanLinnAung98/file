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
    private const val KEY_BATCHES = "batches"

    /**
     * Batch sealing (defect: report finalizing a partial batch).
     * MainActivity enqueues a paste as a loop of single [enqueue] calls and
     * workers start immediately, so the first small file can finish before
     * the last file is even queued. Without MainActivity changes the queue
     * layer therefore registers every job against its batch *before*
     * scheduling it (expected count + last-added time, persisted), and a
     * batch is only "sealed" once no job has been added for
     * [BATCH_QUIET_MS]. Each enqueue (re)schedules a delayed
     * BatchFinalizeWorker (unique work, REPLACE = debounce) that seals the
     * batch after the quiet period and then finalizes its report, so the
     * report still appears in the background even if every job finished
     * long before sealing. [retry]/[retryFailed] know their total up front,
     * so they register a sealed batch with the exact expected count before
     * saving/scheduling any job. CopyReports.maybeFinalize requires
     * sealed && jobCount == expected && all terminal.
     * Batches with no registry entry predate this fix and are treated as
     * sealed with expected == current count (see [batchSealedExpected]).
     */
    const val BATCH_QUIET_MS = 15_000L

    data class BatchMeta(val expected: Int, val lastAddedAt: Long, val sealed: Boolean)

    @Synchronized
    fun batchMeta(context: Context, batchId: String): BatchMeta? {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_BATCHES, "{}") ?: "{}"
        return try {
            val item = JSONObject(raw).optJSONObject(batchId) ?: return null
            BatchMeta(item.optInt("expected"), item.optLong("lastAddedAt"),
                item.optBoolean("sealed", false))
        } catch (_: Exception) { null }
    }

    /** Expected job count if the batch is sealed, else null (not ready). */
    @Synchronized
    fun batchSealedExpected(context: Context, batchId: String, currentCount: Int): Int? {
        val meta = batchMeta(context, batchId) ?: return currentCount // legacy batch
        return if (meta.sealed) meta.expected else null
    }

    @Synchronized
    private fun saveBatchMeta(context: Context, batchId: String, meta: BatchMeta): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val root = try { JSONObject(prefs.getString(KEY_BATCHES, "{}") ?: "{}") }
            catch (_: Exception) { JSONObject() }
        // Prune stale entries so the registry cannot grow without bound.
        val cutoff = System.currentTimeMillis() - 30L * 24 * 3600 * 1000
        root.keys().asSequence().toList().forEach { key ->
            if ((root.optJSONObject(key)?.optLong("lastAddedAt") ?: 0L) < cutoff) root.remove(key)
        }
        root.put(batchId, JSONObject().put("expected", meta.expected)
            .put("lastAddedAt", meta.lastAddedAt).put("sealed", meta.sealed))
        return prefs.edit().putString(KEY_BATCHES, root.toString()).commit()
    }

    /** Register one more expected job in an unsealed batch (enqueue path). */
    @Synchronized
    fun registerBatchJob(context: Context, batchId: String) {
        if (batchId.isBlank()) return
        val meta = batchMeta(context, batchId)
        saveBatchMeta(context, batchId, BatchMeta(
            expected = (meta?.expected ?: 0) + 1,
            lastAddedAt = System.currentTimeMillis(), sealed = false))
        scheduleBatchFinalize(context, batchId)
    }

    /** Register a batch whose total is already known (retry paths). */
    @Synchronized
    fun registerSealedBatch(context: Context, batchId: String, expected: Int) {
        if (batchId.isBlank() || expected <= 0) return
        saveBatchMeta(context, batchId, BatchMeta(
            expected, System.currentTimeMillis(), sealed = true))
        scheduleBatchFinalize(context, batchId)
    }

    /**
     * Seal [batchId] if the quiet period has elapsed. Returns true when the
     * batch is sealed (caller may then finalize its report).
     */
    @Synchronized
    fun sealBatchIfQuiet(context: Context, batchId: String): Boolean {
        val meta = batchMeta(context, batchId) ?: return true // legacy
        if (meta.sealed) return true
        if (System.currentTimeMillis() - meta.lastAddedAt < BATCH_QUIET_MS) {
            scheduleBatchFinalize(context, batchId)
            return false
        }
        return saveBatchMeta(context, batchId, meta.copy(sealed = true))
    }

    private fun scheduleBatchFinalize(context: Context, batchId: String) {
        val request = OneTimeWorkRequestBuilder<BatchFinalizeWorker>()
            .setInputData(Data.Builder()
                .putString(BatchFinalizeWorker.KEY_BATCH_ID, batchId).build())
            .setInitialDelay(BATCH_QUIET_MS + 1_000L, java.util.concurrent.TimeUnit.MILLISECONDS)
            .build()
        // REPLACE = debounce: every new enqueue pushes sealing out.
        WorkManager.getInstance(context)
            .beginUniqueWork("batch-finalize-" + batchId, ExistingWorkPolicy.REPLACE, request)
            .enqueue()
    }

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
        // Retain ALL terminal jobs of batches that have no report yet
        // (a paste can exceed any fixed cap; trimming them silently lost
        // files from the completion report), plus the newest 500 other
        // history jobs.
        val reportedBatchIds = try {
            val raw = context.getSharedPreferences("copy_reports", Context.MODE_PRIVATE)
                .getString("reports", "[]") ?: "[]"
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull {
                array.optJSONObject(it)?.optString("batchId")?.takeIf { id -> id.isNotBlank() }
            }.toSet()
        } catch (_: Exception) { emptySet() }
        val terminalJobs = jobs.filter { it.state !in activeStates }
            .sortedByDescending { it.createdAt }
        val unreported = terminalJobs.filter {
            it.batchId.isNotBlank() && it.batchId !in reportedBatchIds
        }
        val recentHistory = (unreported + terminalJobs.take(500)).distinctBy { it.id }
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
        // Register the expected batch size BEFORE scheduling, so a fast
        // worker can never finalize a partial-batch report.
        registerBatchJob(context, job.batchId)
        if (!save(context, job)) {
            // Roll the expected count back so the batch can still seal
            // with the jobs that were actually queued.
            batchMeta(context, job.batchId)?.let { meta ->
                saveBatchMeta(context, job.batchId,
                    meta.copy(expected = (meta.expected - 1).coerceAtLeast(0)))
            }
            throw IllegalStateException("Could not save transfer job to local storage")
        }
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
            // Fresh createdAt: report elapsed/ordering must reflect this
            // attempt, not the original queue time.
            createdAt = System.currentTimeMillis(),
            batchId = UUID.randomUUID().toString(),
            batchLabel = current.batchLabel.ifBlank { "Retry" }
        )
        registerSealedBatch(context, retry.batchId, 1)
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
        // Count eligible jobs and seal the batch with that exact total
        // BEFORE saving/scheduling any of them, so the first retried file
        // finishing cannot finalize a partial report.
        val eligible = jobIds.distinct().mapNotNull { get(context, it) }
            .filter { it.state in setOf("Failed", "Interrupted", "Cancelled", "Skipped") }
        registerSealedBatch(context, newBatchId, eligible.size)
        var queued = 0
        for (current in eligible) {
            val retry = current.copy(
                state = "Queued", progress = 0, message = "Retry queued",
                attempt = current.attempt + 1, workerId = "", finishedAt = 0L,
                createdAt = System.currentTimeMillis(),
                batchId = newBatchId,
                batchLabel = batchLabel.ifBlank { current.batchLabel }
            )
            if (save(context, retry)) {
                schedule(context, retry)
                queued++
            }
        }
        // If some saves failed, seal with the count actually queued so
        // the report is not stranded by an expected/actual mismatch.
        if (queued in 1 until eligible.size) {
            registerSealedBatch(context, newBatchId, queued)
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
        val saved = save(context, current.copy(state = "Cancelled", message = "Cancelled by user", workerId = ""))
        if (saved) {
            // Also cancel the WorkManager unique work so a queued/paused
            // job's worker never starts (or stops promptly if running;
            // the persisted Cancelled state remains the source of truth
            // and the worker's own checks handle the commit boundary).
            runCatching {
                WorkManager.getInstance(context).cancelUniqueWork("transfer-" + job.id)
            }
        }
        return saved
    }
}
