package com.luma.player

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Context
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
import android.util.Base64
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.io.File
import java.util.concurrent.Executors

data class Video(val id: Long, val uri: Uri, val name: String, val duration: Long,
                 val size: Long, val folder: String, val added: Long)
data class Folder(val name: String, val count: Int, val cover: Video)

val BG = Color.parseColor("#0D0B1A")
val CARD = Color.parseColor("#1A1730")
val NAV = Color.parseColor("#16122E")
val GOLD = Color.parseColor("#FFC66D")
val MUTED = Color.parseColor("#A7A2C6")

fun Activity.dp(v: Int) = (v * resources.displayMetrics.density).toInt()
fun Activity.round(color: Int, r: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(r).toFloat() }

/** Manrope, bundled in the app as base64 assets (offline, no download). */
object Manrope {
    private var regular: Typeface? = null
    private var bold: Typeface? = null

    fun regular(context: Context): Typeface =
        regular ?: load(context, "manrope-regular").also { regular = it }

    fun bold(context: Context): Typeface =
        bold ?: load(context, "manrope-extrabold").also { bold = it }

    private fun load(context: Context, name: String): Typeface = try {
        val dir = File(context.cacheDir, "fonts").apply { mkdirs() }
        val file = File(dir, "$name.ttf")
        if (!file.exists() || file.length() == 0L) {
            val text = context.assets.open("fonts/$name.ttf.b64").bufferedReader().readText()
            file.writeBytes(Base64.decode(text, Base64.DEFAULT))
        }
        Typeface.createFromFile(file)
    } catch (e: Exception) {
        Typeface.DEFAULT
    }
}

class Cell(val root: LinearLayout, val image: ImageView, val badge: TextView,
           val progress: ProgressBar, val name: TextView, val meta: TextView)

class RowCell(val root: LinearLayout, val image: ImageView, val badge: TextView,
              val progress: ProgressBar, val name: TextView, val meta: TextView)

class MainActivity : Activity() {
    private var all = listOf<Video>()
    private var shown = listOf<Any>()
    private var query = ""
    private var folder: String? = null
    private var sort = 0
    private var tab = 0
    private val navItems = mutableListOf<LinearLayout>()
    private val io = Executors.newFixedThreadPool(3)
    private val thumbs = LruCache<Long, Bitmap>(80)
    private lateinit var title: TextView
    private lateinit var menuButton: ImageButton
    private lateinit var searchBar: LinearLayout
    private lateinit var status: TextView
    private lateinit var grid: GridView
    private lateinit var continueSection: LinearLayout
    private lateinit var continueImage: ImageView
    private lateinit var continueBadge: TextView
    private lateinit var continueProgress: ProgressBar
    private lateinit var emptySection: LinearLayout
    private var continueVideo: Video? = null
    private var loaded = false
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

    private fun label(size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        textSize = size; setTextColor(color)
        typeface = if (bold) Manrope.bold(this@MainActivity) else Manrope.regular(this@MainActivity)
    }

    private fun goldButton(t: String, action: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; textSize = 15f; setTextColor(BG)
        typeface = Manrope.bold(this@MainActivity)
        background = round(GOLD, 28); minHeight = dp(52)
        setPadding(dp(28), 0, dp(28), 0); setOnClickListener { action() }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.statusBarColor = BG
        window.navigationBarColor = NAV
        if (canRead()) showMain() else {
            showPermission()
            requestPermissions(permissions, 1)
        }
    }

    /** First-launch design: folder icon, short text, one gold button. */
    private fun showPermission() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setBackgroundColor(BG); setPadding(dp(36), dp(24), dp(36), dp(24))
        }
        root.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_folder); setColorFilter(GOLD)
        }, LinearLayout.LayoutParams(dp(72), dp(72)))
        root.addView(label(22f, Color.WHITE, true).apply {
            text = "Find your videos"; gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, dp(10))
        })
        root.addView(label(15f, MUTED).apply {
            text = "Luma needs access to videos on this phone. It works fully offline."
            gravity = Gravity.CENTER; setLineSpacing(0f, 1.35f)
        })
        root.addView(goldButton("Allow access") { requestPermissions(permissions, 1) },
            LinearLayout.LayoutParams(-2, dp(56)).apply { topMargin = dp(28) })
        setContentView(root)
    }

    private fun showMain() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(BG)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(4))
        }

        // Header: "Luma" on Home, screen title on other tabs, menu opens Sort.
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        title = label(30f, GOLD, true).apply { text = "Luma" }
        head.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        menuButton = ImageButton(this).apply {
            setImageResource(R.drawable.ic_menu); setColorFilter(Color.WHITE)
            background = null; contentDescription = "Sort"
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity).setTitle("Sort by")
                    .setSingleChoiceItems(arrayOf("Newest", "Name", "Largest", "Longest"), sort) { d, i ->
                        sort = i; refresh(); d.dismiss()
                    }.show()
            }
        }
        head.addView(menuButton, LinearLayout.LayoutParams(dp(48), dp(48)))
        content.addView(head)

        // Search pill (Home only, as in the design).
        searchBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; background = round(CARD, 26)
            setPadding(dp(16), 0, dp(16), 0)
        }
        searchBar.addView(ImageView(this).apply { setImageResource(R.drawable.ic_search) },
            LinearLayout.LayoutParams(dp(22), dp(22)))
        searchBar.addView(EditText(this).apply {
            hint = "Search videos"; setSingleLine(); textSize = 15f
            setTextColor(Color.WHITE); setHintTextColor(MUTED)
            typeface = Manrope.regular(this@MainActivity)
            background = null; setPadding(dp(10), dp(14), 0, dp(14))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { query = s.toString(); refresh() }
                override fun afterTextChanged(s: Editable?) {}
            })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        content.addView(searchBar, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(14) })

        // Continue watching hero card (Home only, real video with saved position).
        continueSection = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        continueSection.addView(label(17f, Color.WHITE, true).apply {
            text = "Continue watching"; setPadding(0, dp(22), 0, dp(12))
        })
        val hero = FrameLayout(this).apply {
            background = round(CARD, 18); clipToOutline = true
            setOnClickListener { continueVideo?.let { open(it) } }
        }
        continueImage = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        continueBadge = badge()
        continueProgress = progressBar()
        hero.addView(continueImage, FrameLayout.LayoutParams(-1, -1))
        hero.addView(continueBadge, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END)
            .apply { setMargins(0, 0, dp(10), dp(14)) })
        hero.addView(continueProgress, FrameLayout.LayoutParams(-1, dp(5), Gravity.BOTTOM))
        continueSection.addView(hero, LinearLayout.LayoutParams(-1, dp(190)))
        continueSection.addView(label(17f, Color.WHITE, true).apply {
            text = "Recently added"; setPadding(0, dp(22), 0, dp(4))
        })
        content.addView(continueSection)

        status = label(13f, MUTED).apply { setPadding(dp(2), dp(10), 0, dp(6)) }
        content.addView(status)

        // Empty state (Favorites design; also used for other empty tabs).
        emptySection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(24), dp(40), dp(24), dp(24)); visibility = View.GONE
        }
        content.addView(emptySection)

        grid = GridView(this).apply {
            horizontalSpacing = dp(14); verticalSpacing = dp(18)
            adapter = this@MainActivity.adapter
            setOnItemClickListener { _, _, i, _ -> open(shown[i]) }
            setOnItemLongClickListener { _, _, i, _ -> (shown[i] as? Video)?.let { menu(it) }; true }
        }
        content.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))

        // Bottom navigation with icons, as in the design.
        val nav = LinearLayout(this).apply { setBackgroundColor(NAV); setPadding(dp(8), dp(6), dp(8), dp(10)) }
        val items = listOf(
            Triple("Videos", R.drawable.ic_home, 0),
            Triple("Folders", R.drawable.ic_folder, 1),
            Triple("Continue", R.drawable.ic_clock, 2),
            Triple("Favorites", R.drawable.ic_heart, 3)
        )
        navItems.clear()
        for ((name, icon, i) in items) {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                minimumHeight = dp(56); isClickable = true; isFocusable = true
                setOnClickListener { tab = i; folder = null; refresh() }
            }
            item.addView(ImageView(this).apply { setImageResource(icon) },
                LinearLayout.LayoutParams(dp(24), dp(24)))
            item.addView(label(11f, MUTED).apply { text = name; gravity = Gravity.CENTER; setPadding(0, dp(3), 0, 0) })
            navItems.add(item)
            nav.addView(item, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(nav)
        setContentView(root)
        load()
    }

    private fun badge() = label(11f, Color.WHITE, true).apply {
        background = round(0xCC000000.toInt(), 7); setPadding(dp(7), dp(3), dp(7), dp(3))
    }

    private fun progressBar() = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 1000; progressTintList = android.content.res.ColorStateList.valueOf(GOLD)
    }

    private fun open(item: Any) {
        if (item is Folder) { folder = item.name; refresh(); return }
        val videos = shown.filterIsInstance<Video>().ifEmpty { all }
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

    override fun onResume() { super.onResume(); if (::grid.isInitialized) load() }
    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        if (canRead()) showMain()
    }
    override fun onDestroy() { io.shutdownNow(); super.onDestroy() }

    private fun load() {
        if (!canRead()) return
        io.execute {
            val list = mutableListOf<Video>()
            val base = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            contentResolver.query(base, arrayOf("_id", "_display_name", "duration", "_size", "bucket_display_name", "date_added"),
                null, null, null)?.use { c ->
                while (c.moveToNext()) list.add(Video(c.getLong(0), ContentUris.withAppendedId(base, c.getLong(0)),
                    c.getString(1) ?: "Video", c.getLong(2), c.getLong(3), c.getString(4) ?: "Storage", c.getLong(5)))
            }
            runOnUiThread { all = list; loaded = true; refresh() }
        }
    }

    private fun refresh() {
        if (!::grid.isInitialized) return
        navItems.forEachIndexed { i, item ->
            val color = if (i == tab) GOLD else MUTED
            (item.getChildAt(0) as ImageView).setColorFilter(color)
            (item.getChildAt(1) as TextView).setTextColor(color)
        }
        title.text = when {
            tab == 0 -> "Luma"
            tab == 1 && folder != null -> folder
            tab == 1 -> "Folders"
            tab == 2 -> "Continue"
            else -> "Favorites"
        }
        title.setTextColor(if (tab == 0) GOLD else Color.WHITE)
        menuButton.visibility = if (tab == 0) View.VISIBLE else View.GONE
        searchBar.visibility = if (tab == 0) View.VISIBLE else View.GONE

        val match = if (tab == 0) all.filter { it.name.contains(query, true) } else all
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

        // Continue hero on Home: newest video with a saved position.
        continueVideo = if (tab == 0 && query.isEmpty())
            all.filter { positions.getLong(it.uri.toString(), 0) > 0 }.maxByOrNull { it.added } else null
        val hero = continueVideo
        continueSection.visibility = if (hero != null) View.VISIBLE else View.GONE
        if (hero != null) {
            continueBadge.text = DateUtils.formatElapsedTime(hero.duration / 1000)
            val seen = positions.getLong(hero.uri.toString(), 0)
            if (hero.duration > 0) continueProgress.progress = (seen * 1000 / hero.duration).toInt()
            loadThumb(hero, continueImage, Size(720, 400))
        }

        grid.numColumns = if (tab == 2) 1 else (resources.configuration.screenWidthDp / 180).coerceIn(2, 4)
        grid.horizontalSpacing = if (tab == 2) 0 else dp(14)
        grid.verticalSpacing = if (tab == 2) dp(14) else dp(18)

        // Empty states from the design.
        emptySection.removeAllViews()
        if (shown.isEmpty() && loaded) {
            emptySection.visibility = View.VISIBLE
            grid.visibility = View.GONE
            when (tab) {
                3 -> {
                    emptySection.addView(ImageView(this).apply {
                        setImageResource(R.drawable.ic_heart); setColorFilter(GOLD)
                    }, LinearLayout.LayoutParams(dp(64), dp(64)))
                    emptySection.addView(label(19f, Color.WHITE, true).apply {
                        text = "No favorites yet"; gravity = Gravity.CENTER; setPadding(0, dp(18), 0, dp(8))
                    })
                    emptySection.addView(label(14f, MUTED).apply {
                        text = "Long-press any video and choose Add to favorites."
                        gravity = Gravity.CENTER; setLineSpacing(0f, 1.35f)
                    })
                    emptySection.addView(goldButton("Browse videos") { tab = 0; refresh() },
                        LinearLayout.LayoutParams(-2, dp(54)).apply { topMargin = dp(24) })
                }
                2 -> emptySection.addView(label(15f, MUTED).apply {
                    text = "Videos you haven't finished will appear here"; gravity = Gravity.CENTER
                })
                else -> emptySection.addView(label(15f, MUTED).apply {
                    text = "No videos found"; gravity = Gravity.CENTER
                })
            }
        } else {
            emptySection.visibility = View.GONE
            grid.visibility = View.VISIBLE
        }

        status.text = when {
            tab == 1 && folder == null && shown.isNotEmpty() -> "${shown.size} folders"
            tab == 1 && folder != null -> "${shown.size} videos in $folder"
            else -> ""
        }
        status.visibility = if (status.text.isEmpty()) View.GONE else View.VISIBLE
        adapter.notifyDataSetChanged()
    }

    private fun loadThumb(v: Video, image: ImageView, size: Size) {
        image.tag = v.id
        image.setImageBitmap(thumbs.get(v.id))
        if (thumbs.get(v.id) == null) io.execute {
            val b = try {
                if (Build.VERSION.SDK_INT >= 29) contentResolver.loadThumbnail(v.uri, size, null)
                else MediaStore.Video.Thumbnails.getThumbnail(contentResolver, v.id, MediaStore.Video.Thumbnails.MINI_KIND, null)
            } catch (e: Exception) { null }
            if (b != null) { thumbs.put(v.id, b); runOnUiThread { if (image.tag == v.id) image.setImageBitmap(b) } }
        }
    }

    private fun newCell(): Cell {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val frame = FrameLayout(this).apply { background = round(CARD, 16); clipToOutline = true }
        val image = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val badge = badge()
        val progress = progressBar()
        frame.addView(image, FrameLayout.LayoutParams(-1, -1))
        frame.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(8), dp(12)) })
        frame.addView(progress, FrameLayout.LayoutParams(-1, dp(4), Gravity.BOTTOM))
        val name = label(14f, Color.WHITE, true).apply { setLines(2); ellipsize = TextUtils.TruncateAt.END; setPadding(dp(2), dp(8), 0, 0) }
        val meta = label(12f, MUTED).apply { setPadding(dp(2), dp(2), 0, 0) }
        root.addView(frame, LinearLayout.LayoutParams(-1, dp(104)))
        root.addView(name)
        root.addView(meta)
        return Cell(root, image, badge, progress, name, meta).also { root.tag = it }
    }

    private fun newRowCell(): RowCell {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = round(CARD, 18); setPadding(dp(12), dp(12), dp(16), dp(12))
            minimumHeight = dp(96)
        }
        val frame = FrameLayout(this).apply { background = round(BG, 14); clipToOutline = true }
        val image = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val badge = badge()
        val progress = progressBar()
        frame.addView(image, FrameLayout.LayoutParams(-1, -1))
        frame.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(6), dp(10)) })
        frame.addView(progress, FrameLayout.LayoutParams(-1, dp(4), Gravity.BOTTOM))
        root.addView(frame, LinearLayout.LayoutParams(dp(128), dp(72)))
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, 0, 0) }
        val name = label(15f, Color.WHITE, true).apply { setLines(2); ellipsize = TextUtils.TruncateAt.END }
        val meta = label(13f, MUTED).apply { setPadding(0, dp(4), 0, 0) }
        texts.addView(name); texts.addView(meta)
        root.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        return RowCell(root, image, badge, progress, name, meta).also { root.tag = it }
    }

    inner class Cards : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(i: Int) = shown[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val item = shown[i]
            val v = if (item is Folder) item.cover else item as Video
            val seen = if (item is Video) positions.getLong(v.uri.toString(), 0) else 0L
            if (tab == 2) {
                val cell = old?.tag as? RowCell ?: newRowCell()
                cell.name.text = v.name
                val leftMin = if (v.duration > seen) (v.duration - seen) / 60000 else 0
                cell.meta.text = if (leftMin > 0) "$leftMin min left" else "Almost finished"
                cell.badge.text = DateUtils.formatElapsedTime(v.duration / 1000)
                cell.progress.visibility = if (seen > 0 && v.duration > 0) View.VISIBLE else View.GONE
                if (v.duration > 0) cell.progress.progress = (seen * 1000 / v.duration).toInt()
                loadThumb(v, cell.image, Size(360, 216))
                return cell.root
            }
            val cell = old?.tag as? Cell ?: newCell()
            cell.name.text = if (item is Folder) item.name else v.name
            cell.meta.text = if (item is Folder) "${item.count} videos" else Formatter.formatShortFileSize(this@MainActivity, v.size)
            cell.badge.text = if (item is Folder) "Folder" else DateUtils.formatElapsedTime(v.duration / 1000)
            cell.progress.visibility = if (seen > 0 && v.duration > 0) View.VISIBLE else View.GONE
            if (v.duration > 0) cell.progress.progress = (seen * 1000 / v.duration).toInt()
            loadThumb(v, cell.image, Size(360, 216))
            return cell.root
        }
    }
}
