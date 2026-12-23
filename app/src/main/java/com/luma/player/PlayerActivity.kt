package com.luma.player

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.provider.OpenableColumns
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.*
import android.widget.*
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlin.math.abs

class PlayerActivity : Activity() {
    companion object { var queue = listOf<Video>() }

    private lateinit var player: ExoPlayer
    private lateinit var view: PlayerView
    private lateinit var top: LinearLayout
    private lateinit var heading: TextView
    private lateinit var hud: TextView
    private lateinit var unlock: Button
    private var locked = false
    private var ratio = 0
    private val prefs by lazy { getSharedPreferences("pos", MODE_PRIVATE) }
    private val audio by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }
    private val sleep = Runnable { player.pause() }
    private var boosted = 0f
    private var videoWidth = 16
    private var videoHeight = 9
    private val hideHud = Runnable { hud.visibility = View.GONE }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val uri = intent.data ?: return finish()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.DEFAULT, true).setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(10000).setSeekForwardIncrementMs(10000).build()
        view = PlayerView(this).apply {
            player = this@PlayerActivity.player; setBackgroundColor(Color.BLACK); setShowSubtitleButton(true)
        }
        val root = FrameLayout(this).apply { addView(view) }

        top = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0x99000000.toInt()) }
        heading = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 16f; setSingleLine(); ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(16), dp(12), dp(16), 0)
        }
        top.addView(heading)
        val tools = LinearLayout(this)
        fun tool(label: String, action: () -> Unit) = tools.addView(Button(this).apply {
            text = label; isAllCaps = false; setTextColor(GOLD); background = round(0x661A1730, 20)
            setPadding(dp(12), 0, dp(12), 0); setOnClickListener { action() }
        }, LinearLayout.LayoutParams(-2, dp(40)).apply { setMargins(dp(4), dp(8), dp(4), dp(8)) })
        tool("Back") { finish() }
        tool("Ratio") {
            ratio = (ratio + 1) % 3
            view.resizeMode = intArrayOf(AspectRatioFrameLayout.RESIZE_MODE_FIT,
                AspectRatioFrameLayout.RESIZE_MODE_ZOOM, AspectRatioFrameLayout.RESIZE_MODE_FILL)[ratio]
            flash(arrayOf("Fit", "Zoom", "Stretch")[ratio])
        }
        tool("Add sub") {
            player.pause()
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                        .setType("*/*"), 2)
        }
        tool("Popup") { pip() }
        tool("Lock") { setLock(true) }
        tool("Rotate") {
            requestedOrientation = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        tool("Repeat") {
            val one = player.repeatMode != Player.REPEAT_MODE_ONE
            player.repeatMode = if (one) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            flash(if (one) "Repeat this video" else "Repeat off")
        }
        tool("Mute") {
            player.volume = if (player.volume > 0f) 0f else 1f
            flash(if (player.volume > 0f) "Sound on" else "Muted")
        }
        tool("Sleep") {
            val minutes = intArrayOf(0, 15, 30, 60)
            android.app.AlertDialog.Builder(this).setTitle("Sleep timer")
                .setItems(arrayOf("Off", "15 minutes", "30 minutes", "60 minutes")) { _, i ->
                    view.removeCallbacks(sleep)
                    if (i > 0) view.postDelayed(sleep, minutes[i] * 60000L)
                    flash(if (i > 0) "Stops in ${minutes[i]} minutes" else "Sleep timer off")
                }.show()
        }
        top.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tools) })
        root.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        hud = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 22f; background = round(0xCC15122B.toInt(), 16)
            setPadding(dp(24), dp(14), dp(24), dp(14)); visibility = View.GONE
        }
        root.addView(hud, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        unlock = Button(this).apply {
            text = "Unlock"; isAllCaps = false; visibility = View.GONE; setOnClickListener { setLock(false) }
        }
        root.addView(unlock, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.START))
        view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { top.visibility = it })
        gestures()
        setContentView(root)

        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                heading.text = item?.mediaMetadata?.title
                val saved = prefs.getLong(item?.mediaId ?: return, 0)
                if (saved > 0 && reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                    reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) player.seekTo(saved)
            }
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                if (old.mediaItemIndex == new.mediaItemIndex) return
                val id = old.mediaItem?.mediaId ?: return
                if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) prefs.edit().remove(id).apply()
                else prefs.edit().putLong(id, old.positionMs).apply()
            }
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoWidth = videoSize.width
                    videoHeight = videoSize.height
                    runCatching { setPictureInPictureParams(pictureInPictureParams()) }
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                Toast.makeText(this@PlayerActivity, "This video can't be played on this device", Toast.LENGTH_LONG).show()
            }
        })
        val index = intent.getIntExtra("index", -1)
        val items = if (queue.getOrNull(index)?.uri == uri) queue.map { item(it.uri, it.name) }
                    else listOf(item(uri, nameOf(uri)))
        val start = if (items.size > 1) index else 0
        heading.text = items[start].mediaMetadata.title
        player.setMediaItems(items, start, prefs.getLong(uri.toString(), 0))
        player.prepare()
        player.play()
    }

    private fun item(uri: Uri, name: String) = MediaItem.Builder().setUri(uri).setMediaId(uri.toString())
        .setMediaMetadata(MediaMetadata.Builder().setTitle(name).build()).build()

    private fun nameOf(uri: Uri): String = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Video"
    } catch (e: Exception) { "Video" }

    private fun gestures() {
        var mode = 0 // 1 seek, 2 brightness, 3 volume
        var startPos = 0L
        var startLevel = 0f
        var target = 0L
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean { mode = 0; return true }
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (locked) unlock.visibility = if (unlock.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                else if (view.isControllerFullyVisible) view.hideController() else view.showController()
                return true
            }
            override fun onLongPress(e: MotionEvent) {
                if (locked || !player.isPlaying) return
                boosted = player.playbackParameters.speed
                player.setPlaybackSpeed(2f)
                flash("2x speed")
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (locked) return true
                if (e.x < view.width / 2) { player.seekBack(); flash("-10 sec") }
                else { player.seekForward(); flash("+10 sec") }
                return true
            }
            override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean {
                if (locked || a == null) return true
                if (mode == 0) {
                    mode = if (abs(dx) > abs(dy)) 1 else if (a.x < view.width / 2) 2 else 3
                    startPos = player.currentPosition; target = startPos
                    startLevel = if (mode == 2) window.attributes.screenBrightness.let { if (it < 0) 0.5f else it }
                        else audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                }
                val level = (startLevel + (a.y - b.y) / view.height).coerceIn(0f, 1f)
                when (mode) {
                    1 -> if (player.duration > 0) {
                        target = (startPos + ((b.x - a.x) / view.width * 120000).toLong()).coerceIn(0, player.duration)
                        flash(DateUtils.formatElapsedTime(target / 1000))
                    }
                    2 -> {
                        window.attributes = window.attributes.apply { screenBrightness = level.coerceAtLeast(0.01f) }
                        flash("Brightness ${(level * 100).toInt()}%")
                    }
                    3 -> {
                        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (level * max).toInt(), 0)
                        flash("Volume ${(level * 100).toInt()}%")
                    }
                }
                return true
            }
        })
        view.setOnTouchListener { _, e ->
            detector.onTouchEvent(e)
            if (boosted > 0f && (e.action == MotionEvent.ACTION_UP || e.action == MotionEvent.ACTION_CANCEL)) {
                player.setPlaybackSpeed(boosted); boosted = 0f
            }
            if (e.action == MotionEvent.ACTION_UP && mode == 1) { player.seekTo(target); mode = 0 }
            true
        }
    }

    private fun flash(text: String) {
        hud.text = text; hud.visibility = View.VISIBLE
        hud.removeCallbacks(hideHud); hud.postDelayed(hideHud, 800)
    }

    private fun setLock(on: Boolean) {
        locked = on
        view.useController = !on
        unlock.visibility = View.GONE
        top.visibility = if (on) View.GONE else View.VISIBLE
        if (!on) view.showController() else flash("Locked. Tap to unlock")
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        val sub = data?.data ?: return
        runCatching {
            contentResolver.takePersistableUriPermission(sub, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val current = player.currentMediaItem ?: return
        val mime = when (nameOf(sub).substringAfterLast('.').lowercase()) {
            "srt" -> MimeTypes.APPLICATION_SUBRIP
            "vtt" -> MimeTypes.TEXT_VTT
            "ass", "ssa" -> MimeTypes.TEXT_SSA
            else -> return flash("Choose an SRT, VTT or ASS file")
        }
        val config = MediaItem.SubtitleConfiguration.Builder(sub).setMimeType(mime)
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
        val at = player.currentPosition
        player.replaceMediaItem(player.currentMediaItemIndex,
            current.buildUpon().setSubtitleConfigurations(listOf(config)).build())
        player.seekTo(at)
        player.play()
    }

    private fun pictureInPictureParams(): PictureInPictureParams {
        val ratio = (videoWidth.toFloat() / videoHeight.toFloat()).coerceIn(0.42f, 2.38f)
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational((ratio * 1000).toInt(), 1000))
        if (Build.VERSION.SDK_INT >= 31) builder.setAutoEnterEnabled(true)
        return builder.build()
    }

    private fun pip() {
        runCatching { enterPictureInPictureMode(pictureInPictureParams()) }
    }

    override fun onUserLeaveHint() {
        if (::player.isInitialized && player.isPlaying && !locked) pip()
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, config: Configuration) {
        super.onPictureInPictureModeChanged(inPip, config)
        if (::view.isInitialized) view.useController = !inPip && !locked
        if (inPip) { top.visibility = View.GONE; unlock.visibility = View.GONE; hud.visibility = View.GONE }
    }

    override fun onWindowFocusChanged(focus: Boolean) {
        super.onWindowFocusChanged(focus)
        @Suppress("DEPRECATION")
        if (focus) window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }

    override fun onStop() {
        if (::player.isInitialized) {
            player.currentMediaItem?.let { prefs.edit().putLong(it.mediaId,
                if (player.playbackState == Player.STATE_ENDED) 0 else player.currentPosition).apply() }
            player.pause()
        }
        super.onStop()
    }

    override fun onDestroy() { if (::player.isInitialized) { view.removeCallbacks(sleep); player.release() }; super.onDestroy() }
}
