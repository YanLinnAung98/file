package com.yan.videoplayer

import android.app.PictureInPictureParams
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {
    private lateinit var player: ExoPlayer
    private lateinit var view: PlayerView
    private lateinit var fit: Button
    private var videoWidth = 16
    private var videoHeight = 9
    private val prefs by lazy { getSharedPreferences("positions", MODE_PRIVATE) }
    private val key get() = intent.data.toString()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data ?: return finish()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        player = ExoPlayer.Builder(this)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
        view = PlayerView(this).also {
            it.player = player
            it.setShowSubtitleButton(true)
        }
        fit = Button(this).apply {
            text = "Fit / Zoom"
            setOnClickListener {
                view.resizeMode =
                    if (view.resizeMode == AspectRatioFrameLayout.RESIZE_MODE_FIT)
                        AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    else AspectRatioFrameLayout.RESIZE_MODE_FIT
            }
        }
        view.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                if (!isInPictureInPictureMode) fit.visibility = visibility
            }
        )
        setContentView(FrameLayout(this).apply {
            addView(view)
            addView(
                fit,
                FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END)
                    .apply { setMargins(0, 48, 48, 0) }
            )
        })
        hideSystemBars()

        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) prefs.edit().remove(key).apply()
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoWidth = videoSize.width
                    videoHeight = videoSize.height
                    updatePictureInPictureParams()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Toast.makeText(
                    this@PlayerActivity,
                    "ဒီ video ကို ဖွင့်မရပါ",
                    Toast.LENGTH_LONG
                ).show()
            }
        })
        player.setMediaItem(MediaItem.fromUri(uri), prefs.getLong(key, 0L))
        player.prepare()
        player.play()
    }

    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.apply {
                hide(WindowInsets.Type.systemBars())
                systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        }
    }

    private fun pictureInPictureParams(): PictureInPictureParams {
        // PiP aspect ratio must stay within roughly 1:2.39 .. 2.39:1.
        val ratio = (videoWidth.toFloat() / videoHeight.toFloat()).coerceIn(0.42f, 2.38f)
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational((ratio * 1000).toInt(), 1000))
        if (Build.VERSION.SDK_INT >= 31) builder.setAutoEnterEnabled(true)
        return builder.build()
    }

    private fun updatePictureInPictureParams() {
        runCatching { setPictureInPictureParams(pictureInPictureParams()) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (::player.isInitialized && player.isPlaying) {
            runCatching { enterPictureInPictureMode(pictureInPictureParams()) }
        }
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, config: Configuration) {
        super.onPictureInPictureModeChanged(inPip, config)
        if (::view.isInitialized) view.useController = !inPip
        if (::fit.isInitialized) fit.visibility = if (inPip) View.GONE else View.VISIBLE
    }

    private fun savePosition() {
        if (::player.isInitialized &&
            player.playbackState != Player.STATE_ENDED &&
            player.currentPosition > 0
        ) {
            prefs.edit().putLong(key, player.currentPosition).apply()
        }
    }

    override fun onPause() {
        savePosition()
        if (::player.isInitialized && !isInPictureInPictureMode) player.pause()
        super.onPause()
    }

    override fun onStop() {
        savePosition()
        if (::player.isInitialized) player.pause()
        super.onStop()
    }

    override fun onDestroy() {
        if (::view.isInitialized) view.player = null
        if (::player.isInitialized) player.release()
        super.onDestroy()
    }
}
