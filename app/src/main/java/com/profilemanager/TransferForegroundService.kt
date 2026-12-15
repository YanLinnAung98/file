package com.profilemanager

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.documentfile.provider.DocumentFile
import java.security.MessageDigest

class TransferForegroundService : Service() {
    companion object {
        const val ACTION_START = "com.profilemanager.action.START_TRANSFER"
        const val EXTRA_URIS = "source_uris"
        const val EXTRA_NAMES = "source_names"
        const val EXTRA_SIZES = "source_sizes"
        const val EXTRA_DESTINATION = "destination_uri"
        private const val CHANNEL_ID = "file_transfer"
        private const val NOTIFICATION_ID = 4102
        private const val PREFS = "transfer_state"

        fun start(
            context: Context,
            uris: ArrayList<String>,
            names: ArrayList<String>,
            sizes: LongArray,
            destination: String
        ) {
            val intent = Intent(context, TransferForegroundService::class.java).apply {
                action = ACTION_START
                putStringArrayListExtra(EXTRA_URIS, uris)
                putStringArrayListExtra(EXTRA_NAMES, names)
                putExtra(EXTRA_SIZES, sizes)
                putExtra(EXTRA_DESTINATION, destination)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (prefs.getBoolean("running", false)) {
            prefs.edit()
                .putBoolean("running", false)
                .putString("status", "Transfer interrupted. Check destination for partial files before retrying.")
                .apply()
        }
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != ACTION_START) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        createChannel()
        startForeground(NOTIFICATION_ID, notification("Preparing transfer", 0, true))
        Thread {
            val uris = intent.getStringArrayListExtra(EXTRA_URIS).orEmpty()
            val names = intent.getStringArrayListExtra(EXTRA_NAMES).orEmpty()
            val sizes = intent.getLongArrayExtra(EXTRA_SIZES) ?: longArrayOf()
            val destination = intent.getStringExtra(EXTRA_DESTINATION)
            val result = runTransfer(uris, names, sizes, destination)
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("status", result)
                .putBoolean("running", false)
                .apply()
            updateNotification(result, 100, false)
            stopForeground(STOP_FOREGROUND_DETACH)
            stopSelf(startId)
        }.start()
        return START_NOT_STICKY
    }

    private fun runTransfer(
        uris: List<String>,
        names: List<String>,
        sizes: LongArray,
        destination: String?
    ): String {
        if (uris.isEmpty() || destination.isNullOrBlank() || uris.size != names.size || uris.size != sizes.size) {
            return "Transfer error: invalid job data."
        }
        val root = DocumentFile.fromTreeUri(this, Uri.parse(destination))
            ?: return "Transfer error: destination folder is unavailable."
        val totalBytes = sizes.sum().coerceAtLeast(1L)
        var processedBytes = 0L
        var success = 0
        var skipped = 0
        val failures = mutableListOf<String>()

        for (index in uris.indices) {
            val name = names[index]
            val sourceUri = Uri.parse(uris[index])
            val expectedSize = sizes[index]
            var temp: DocumentFile? = null
            try {
                if (root.findFile(name) != null) {
                    skipped++
                    continue
                }
                val sourceDigest = MessageDigest.getInstance("SHA-256")
                val tempName = ".$name.profilemanager-part"
                root.findFile(tempName)?.delete()
                temp = root.createFile("application/octet-stream", tempName)
                    ?: throw IllegalStateException("Cannot create temporary file")
                var bytesWritten = 0L
                val input = contentResolver.openInputStream(sourceUri)
                    ?: throw IllegalStateException("Cannot read source")
                val output = contentResolver.openOutputStream(temp.uri, "w")
                    ?: throw IllegalStateException("Cannot write destination")
                input.use { src ->
                    output.use { dst ->
                        val buffer = ByteArray(1024 * 1024)
                        while (true) {
                            val count = src.read(buffer)
                            if (count < 0) break
                            dst.write(buffer, 0, count)
                            sourceDigest.update(buffer, 0, count)
                            bytesWritten += count
                            processedBytes += count
                            val percent = ((processedBytes * 100) / totalBytes).toInt().coerceIn(0, 99)
                            updateNotification("Copying $name", percent, true)
                            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                .putString("status", "Copying $name")
                                .putBoolean("running", true)
                                .putInt("progress", percent)
                                .apply()
                        }
                        dst.flush()
                    }
                }
                if (bytesWritten != expectedSize) {
                    throw IllegalStateException("Source size changed during copy")
                }

                val destinationDigest = MessageDigest.getInstance("SHA-256")
                val verifyInput = contentResolver.openInputStream(temp.uri)
                    ?: throw IllegalStateException("Cannot read copied file for verification")
                var verifiedBytes = 0L
                verifyInput.use { stream ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        destinationDigest.update(buffer, 0, count)
                        verifiedBytes += count
                    }
                }
                if (verifiedBytes != bytesWritten ||
                    !sourceDigest.digest().contentEquals(destinationDigest.digest())) {
                    throw IllegalStateException("SHA-256 verification failed")
                }
                if (!temp.renameTo(name)) {
                    throw IllegalStateException("Could not finalize verified file")
                }
                success++
            } catch (error: Exception) {
                temp?.delete()
                failures += "$name: ${error.message ?: "transfer failed"}"
            }
        }
        val summary = "Finished: $success copied, $skipped already existed, ${failures.size} failed."
        return if (failures.isEmpty()) summary else summary + " " + failures.take(3).joinToString("; ")
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "File transfers", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun notification(text: String, progress: Int, ongoing: Boolean): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Pro File Manager")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
            .setProgress(100, progress, false)
            .build()

    private fun updateNotification(text: String, progress: Int, ongoing: Boolean) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, notification(text, progress, ongoing))
    }
}
