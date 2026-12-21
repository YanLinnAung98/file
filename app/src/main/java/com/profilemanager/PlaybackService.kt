package com.profilemanager

import android.app.PendingIntent
import android.content.Intent
import android.content.Context
import android.media.AudioManager
import android.media.audiofx.Equalizer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

data class EqualizerSnapshot(val enabled: Boolean, val bandLevels: List<Int>, val bandFrequenciesHz: List<Int>, val minLevel: Int, val maxLevel: Int, val presets: List<String>, val currentPreset: Int = -1)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    private var audioEqualizer: Equalizer? = null
    private val sleepHandler = Handler(Looper.getMainLooper())
    // The deadline lives in the companion (below), so closing the player
    // screen does not cancel it: this service keeps checking and pauses
    // playback when it passes, even with no UI composed.
    private val sleepCheck = object : Runnable {
        override fun run() {
            val deadline = sleepDeadlineElapsedMs
            if (deadline > 0L && SystemClock.elapsedRealtime() >= deadline) {
                sleepDeadlineElapsedMs = 0L
                player?.pause()
            }
            sleepHandler.postDelayed(this, 500L)
        }
    }

    override fun onCreate() {
        super.onCreate()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        // Responsive startup with a larger ceiling to reduce stalls on slower storage.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 50_000, 1_000, 2_000)
            .build()

        // If a preferred hardware decoder fails to initialize, allow Media3 to try
        // another compatible decoder exposed by the device before giving up.
        val renderersFactory = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)

        val exoPlayer = ExoPlayer.Builder(this, renderersFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            // Notification / Bluetooth / headset seek steps match the
            // in-app ±10s buttons.
            .setSeekBackIncrementMs(10_000L)
            .setSeekForwardIncrementMs(10_000L)
            .build()

        player = exoPlayer
        activePlayer = exoPlayer
        sleepHandler.removeCallbacks(sleepCheck)
        sleepHandler.postDelayed(sleepCheck, 500L)
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val audioSessionId = audioManager.generateAudioSessionId()
        if (audioSessionId > 0) {
            runCatching {
                exoPlayer.setAudioSessionId(audioSessionId)
                audioEqualizer = Equalizer(0, audioSessionId).apply { enabled = false }
                activeEqualizer = audioEqualizer
                appContext = applicationContext
                restoreEqualizer()
            }
        }

        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
            ?: Intent(this, MainActivity::class.java)
        val sessionActivity = PendingIntent.getActivity(
            this,
            1001,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        mediaSession = MediaSession.Builder(this, exoPlayer)
            .setSessionActivity(sessionActivity)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    companion object {
        @Volatile private var activeEqualizer: Equalizer? = null
        @Volatile private var appContext: Context? = null
        @Volatile private var activePlayer: ExoPlayer? = null
        // Sleep-timer deadline (elapsedRealtime clock). Held here, not in
        // the player UI, so it survives the player screen closing; the
        // running service pauses playback when it passes.
        @Volatile private var sleepDeadlineElapsedMs: Long = 0L
        // Manual band edits must report/persist preset -1 even on devices
        // whose Equalizer keeps returning the last preset after a band
        // change (otherwise restore would re-apply that preset and wipe
        // the manual bands).
        @Volatile private var eqPresetOverride: Int? = null

        fun setSleepTimerMinutes(minutes: Int) {
            sleepDeadlineElapsedMs = if (minutes <= 0) 0L
                else SystemClock.elapsedRealtime() + minutes * 60_000L
        }

        fun clearSleepTimer() { sleepDeadlineElapsedMs = 0L }

        fun sleepRemainingMs(): Long {
            val deadline = sleepDeadlineElapsedMs
            if (deadline <= 0L) return 0L
            return (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        }

        // Equalizer settings survive process death / service restart.
        private fun persistEqualizer() {
            val context = appContext ?: return
            val effect = activeEqualizer ?: return
            runCatching {
                val bands = (0 until effect.numberOfBands.toInt())
                    .joinToString(",") { effect.getBandLevel(it.toShort()).toString() }
                context.getSharedPreferences("media_player_settings", Context.MODE_PRIVATE).edit()
                    .putBoolean("eq_enabled", effect.enabled)
                    .putInt("eq_preset", eqPresetOverride ?: effect.currentPreset.toInt())
                    .putString("eq_bands", bands)
                    .apply()
            }
        }

        private fun restoreEqualizer() {
            val context = appContext ?: return
            val effect = activeEqualizer ?: return
            runCatching {
                val prefs = context.getSharedPreferences("media_player_settings", Context.MODE_PRIVATE)
                val preset = prefs.getInt("eq_preset", -1)
                eqPresetOverride = if (preset in 0 until effect.numberOfPresets.toInt()) preset else -1
                if (preset in 0 until effect.numberOfPresets.toInt()) {
                    effect.usePreset(preset.toShort())
                } else {
                    val saved = prefs.getString("eq_bands", null)
                        ?.split(",")?.mapNotNull { it.toIntOrNull() }.orEmpty()
                    val range = effect.bandLevelRange
                    saved.forEachIndexed { index, level ->
                        if (index < effect.numberOfBands.toInt()) {
                            effect.setBandLevel(
                                index.toShort(),
                                level.coerceIn(range[0].toInt(), range[1].toInt()).toShort()
                            )
                        }
                    }
                }
                effect.enabled = prefs.getBoolean("eq_enabled", false)
            }
        }

        fun snapshotEqualizer(): EqualizerSnapshot? = runCatching {
            val effect = activeEqualizer ?: return null
            val range = effect.bandLevelRange
            val bands = (0 until effect.numberOfBands.toInt()).map { it.toShort() }
            EqualizerSnapshot(
                effect.enabled,
                bands.map { effect.getBandLevel(it).toInt() },
                bands.map { (effect.getCenterFreq(it) / 1000).toInt() },
                range[0].toInt(),
                range[1].toInt(),
                (0 until effect.numberOfPresets.toInt()).map { effect.getPresetName(it.toShort()) },
                eqPresetOverride ?: effect.currentPreset.toInt()
            )
        }.getOrNull()

        fun setEqualizerEnabled(enabled: Boolean) { runCatching { activeEqualizer?.enabled = enabled }; persistEqualizer() }
        fun setEqualizerBand(band: Int, level: Int, persist: Boolean = true) {
            runCatching {
                val effect = activeEqualizer ?: return
                if (band in 0 until effect.numberOfBands.toInt()) {
                    val range = effect.bandLevelRange
                    effect.setBandLevel(band.toShort(), level.coerceIn(range[0].toInt(), range[1].toInt()).toShort())
                    // A manual band change is no longer any preset.
                    eqPresetOverride = -1
                }
            }
            if (persist) persistEqualizer()
        }

        /** Persist current EQ state (call when a slider drag finishes). */
        fun persistEqualizerSettings() { persistEqualizer() }
        fun useEqualizerPreset(preset: Int) {
            runCatching {
                val effect = activeEqualizer ?: return
                if (preset in 0 until effect.numberOfPresets.toInt()) {
                    effect.usePreset(preset.toShort())
                    eqPresetOverride = preset
                }
            }
            persistEqualizer()
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val activePlayer = player
        if (activePlayer == null || !activePlayer.playWhenReady || activePlayer.mediaItemCount == 0) {
            stopSelf()
        }
        // Keep the foreground media session alive while audio is actively playing.
    }

    override fun onDestroy() {
        sleepHandler.removeCallbacks(sleepCheck)
        if (activePlayer === player) activePlayer = null
        // Release the session before its player so no controller can dispatch new commands.
        runCatching { audioEqualizer?.release() }
        audioEqualizer = null
        activeEqualizer = null
        mediaSession?.release()
        mediaSession = null
        player?.release()
        player = null
        super.onDestroy()
    }
}
