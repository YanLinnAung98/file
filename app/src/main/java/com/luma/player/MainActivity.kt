package com.luma.player

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.util.concurrent.Executors

data class Video(val id: Long, val uri: Uri, val name: String, val duration: Long,
                 val size: Long, val folder: String, val added: Long)
data class Folder(val name: String, val count: Int, val cover: Video)

val BG = Color.parseColor("#0D0B1A")
val CARD = Color.parseColor("#1A1730")
val GOLD = Color.parseColor("#FFC66D")
val MUTED = Color.parseColor("#9A95B8")

fun Activity.dp(v: Int) = (v * resources.displayMetrics.density).toInt()
fun Activity.round(color: Int, r: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(r).toFloat() }

class Cell(val root: LinearLayout, val image: ImageView, val badge: TextView,
           val progress: ProgressBar, val name: TextView, val meta: TextView)

class MainActivity : Activity() {
    private var all = listOf<Video>()
    private var shown = listOf<Any>()
    private var query = ""
    private var folder: String? = null
    private var sort = 0
    private var tab = 0
    private val tabs = mutableListOf<Button>()
    private val io = Executors.newFixedThreadPool(3)
    private val thumbs = LruCache<Long, Bitmap>(80)
    private lateinit var status: TextView
    private val adapter = Cards()
    private val positions by lazy { getSharedPreferences("pos", MODE_PRIVATE) }
    private val favorites by lazy { getSharedPreferences("fav", MODE_PRIVATE) }
    private val permissions = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        )
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    private fun canRead() = permissions.any {
        checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    private fun label(size: Float, color: Int) = TextView(this).apply { textSize = size; setTextColor(color) }
    private fun button(t: String, action: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; textSize = 13f; setTextColor(GOLD); background = round(CARD, 22)
        setPadding(0, 0, 0, 0); setOnClickListener { action() }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.statusBarColor = BG
        window.navigationBarColor = BG
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(BG); setPadding(dp(14), dp(12), dp(14), dp(8))
        }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(label(32f, GOLD).apply { text = "Luma"; typeface = Typeface.SERIF }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(button("Sort") {
            AlertDialog.Builder(this).setTitle("Sort by")
                .setSingleChoiceItems(arrayOf("Newest", "Name", "Largest", "Longest"), sort) { d, i -> sort = i; refresh(); d.dismiss() }.show()
        }, LinearLayout.LayoutParams(dp(76), dp(40)))
        root.addView(head)
        root.addView(EditText(this).apply {
            hint = "Search videos"; setSingleLine(); setTextColor(Color.WHITE); setHintTextColor(MUTED)
            background = round(CARD, 24); setPadding(dp(18), dp(12), dp(18), dp(12))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { query = s.toString(); refresh() }
                override fun afterTextChanged(s: Editable?) {}
            })
        })
        status = label(13f, MUTED).apply {
            setPadding(dp(4), dp(10), 0, dp(10)); setOnClickListener { requestPermissions(permissions, 1) }
        }
        root.addView(status)
        root.addView(GridView(this).apply {
            numColumns = maxOf(2, resources.configuration.screenWidthDp / 180)
            horizontalSpacing = dp(10); verticalSpacing = dp(14)
            adapter = this@MainActivity.adapter
            setOnItemClickListener { _, _, i, _ -> open(shown[i]) }
            setOnItemLongClickListener { _, _, i, _ -> (shown[i] as? Video)?.let { menu(it) }; true }
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        val nav = LinearLayout(this)
        listOf("Videos", "Folders", "Continue", "Favorites").forEachIndexed { i, t ->
            val b = button(t) { tab = i; folder = null; refresh() }
            tabs.add(b)
            nav.addView(b, LinearLayout.LayoutParams(0, dp(48), 1f).apply { setMargins(dp(2), dp(8), dp(2), 0) })
        }
        root.addView(nav)
        setContentView(root)
        if (!canRead()) requestPermissions(permissions, 1)
    }

    private fun open(item: Any) {
        if (item is Folder) { folder = item.name; refresh(); return }
        val videos = shown.filterIsInstance<Video>()
        PlayerActivity.queue = videos
        startActivity(Intent(this, PlayerActivity::class.java)
            .setData((item as Video).uri).putExtra("index", videos.indexOf(item)))
    }

    private fun menu(v: Video) {
        val key = v.uri.toString()
        val fav = favorites.contains(key)
        val actions = arrayOf(if (fav) "Remove from favorites" else "Add to favorites", "Details", "Share", "Clear watch progress")
        AlertDialog.Builder(this).setTitle(v.name).setItems(actions) { _, i ->
            when (i) {
                0 -> if (fav) favorites.edit().remove(key).apply() else favorites.edit().putBoolean(key, true).apply()
                1 -> AlertDialog.Builder(this).setTitle(v.name).setMessage("Folder: ${v.folder}\nSize: " +
                    Formatter.formatFileSize(this, v.size) + "\nLength: " + DateUtils.formatElapsedTime(v.duration / 1000)).show()
                2 -> startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("video/*")
                    .putExtra(Intent.EXTRA_STREAM, v.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share video"))
                3 -> positions.edit().remove(key).apply()
            }
            refresh()
        }.show()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (folder != null) { folder = null; refresh() } else super.onBackPressed()
    }

    override fun onResume() { super.onResume(); load() }
    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) = load()
    override fun onDestroy() { io.shutdownNow(); super.onDestroy() }

    private fun load() {
        if (!canRead()) {
            status.text = "Tap here to allow access to your videos. If nothing happens, allow it in Settings."
            return
        }
        io.execute {
            val list = mutableListOf<Video>()
            val base = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            contentResolver.query(base, arrayOf("_id", "_display_name", "duration", "_size", "bucket_display_name", "date_added"),
                null, null, null)?.use { c ->
                while (c.moveToNext()) list.add(Video(c.getLong(0), ContentUris.withAppendedId(base, c.getLong(0)),
                    c.getString(1) ?: "Video", c.getLong(2), c.getLong(3), c.getString(4) ?: "Storage", c.getLong(5)))
            }
            runOnUiThread { all = list; refresh() }
        }
    }

    private fun refresh() {
        tabs.forEachIndexed { i, b ->
            b.background = round(if (i == tab) GOLD else CARD, 22); b.setTextColor(if (i == tab) BG else MUTED)
        }
        val match = all.filter { it.name.contains(query, true) }
        val sorted = when (sort) {
            1 -> match.sortedBy { it.name.lowercase() }
            2 -> match.sortedByDescending { it.size }
            3 -> match.sortedByDescending { it.duration }
            else -> match.sortedByDescending { it.added }
        }
        shown = when {
            tab == 1 && folder == null -> sorted.groupBy { it.folder }.map { Folder(it.key, it.value.size, it.value[0]) }.sortedBy { it.name }
            tab == 1 -> sorted.filter { it.folder == folder }
            tab == 2 -> sorted.filter { positions.getLong(it.uri.toString(), 0) > 0 }
            tab == 3 -> sorted.filter { favorites.contains(it.uri.toString()) }
            else -> sorted
        }
        status.text = when {
            shown.isEmpty() && tab == 2 -> "Videos you haven't finished will appear here"
            shown.isEmpty() && tab == 3 -> "Long-press a video to add it to favorites"
            shown.isEmpty() -> "No videos found"
            tab == 1 && folder == null -> "${shown.size} folders"
            else -> "${shown.size} videos" + (folder?.let { " in $it" } ?: "")
        }
        adapter.notifyDataSetChanged()
    }

    private fun newCell(): Cell {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val frame = FrameLayout(this).apply { background = round(CARD, 14); clipToOutline = true }
        val image = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val badge = label(11f, Color.WHITE).apply { background = round(0xCC000000.toInt(), 6); setPadding(dp(6), dp(2), dp(6), dp(2)) }
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000; progressTintList = android.content.res.ColorStateList.valueOf(GOLD)
        }
        frame.addView(image, FrameLayout.LayoutParams(-1, -1))
        frame.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(6), dp(10)) })
        frame.addView(progress, FrameLayout.LayoutParams(-1, dp(6), Gravity.BOTTOM))
        val name = label(14f, Color.WHITE).apply { setLines(2); ellipsize = TextUtils.TruncateAt.END; setPadding(dp(2), dp(6), 0, 0) }
        val meta = label(12f, MUTED).apply { setPadding(dp(2), 0, 0, 0) }
        root.addView(frame, LinearLayout.LayoutParams(-1, dp(104)))
        root.addView(name)
        root.addView(meta)
        return Cell(root, image, badge, progress, name, meta).also { root.tag = it }
    }

    inner class Cards : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(i: Int) = shown[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val cell = old?.tag as? Cell ?: newCell()
            val item = shown[i]
            val v = if (item is Folder) item.cover else item as Video
            val seen = if (item is Video) positions.getLong(v.uri.toString(), 0) else 0L
            cell.name.text = if (item is Folder) item.name else v.name
            cell.meta.text = if (item is Folder) "${item.count} videos" else Formatter.formatShortFileSize(this@MainActivity, v.size)
            cell.badge.text = if (item is Folder) "Folder" else DateUtils.formatElapsedTime(v.duration / 1000)
            cell.progress.visibility = if (seen > 0 && v.duration > 0) View.VISIBLE else View.GONE
            if (v.duration > 0) cell.progress.progress = (seen * 1000 / v.duration).toInt()
            cell.image.tag = v.id
            cell.image.setImageBitmap(thumbs.get(v.id))
            if (thumbs.get(v.id) == null) io.execute {
                val b = try {
                    if (Build.VERSION.SDK_INT >= 29) contentResolver.loadThumbnail(v.uri, Size(360, 216), null)
                    else MediaStore.Video.Thumbnails.getThumbnail(contentResolver, v.id, MediaStore.Video.Thumbnails.MINI_KIND, null)
                } catch (e: Exception) { null }
                if (b != null) { thumbs.put(v.id, b); runOnUiThread { if (cell.image.tag == v.id) cell.image.setImageBitmap(b) } }
            }
            return cell.root
        }
    }
}
