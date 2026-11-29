package org.videolan.vlc.gui.video

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.Gravity
import android.text.TextUtils
import android.text.TextWatcher
import android.text.Editable
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AlertDialog
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import java.util.Locale

internal class LocalLibraryBrowser(
    private val context: Context,
    videos: List<MediaWrapper>,
    private val play: (MediaWrapper, Boolean, Boolean) -> Unit
) {
    private data class Entry(val media: MediaWrapper, val episode: LocalEpisodeCatalog.Episode?)
    private val cameraName = Regex(
        """^(?:(?:VID|VIDEO|MOV|IMG|PXL|DSC|MVI)[_-]?(?:\d{4,}|\d{8}[_-]\d{6}).*|\d{8}[_-]\d{6}.*|(?:screen[ _-]?(?:record(?:ing|er)?|capture)|recorded[ _-]video)[ _-]*\d.*)$""",
        RegexOption.IGNORE_CASE
    )
    private val allEntries = videos.distinctBy { it.uri.toString() }.map { media ->
        val parts = media.uri.path.orEmpty().split('/').filter { it.isNotBlank() }
        val filename = parts.lastOrNull() ?: media.title
        Entry(media, LocalEpisodeCatalog.parse(filename,
            parts.getOrNull(parts.size - 2).orEmpty(), parts.getOrNull(parts.size - 3).orEmpty())
            ?: recoverEpisode(filename, media.length))
    }
    private fun recoverEpisode(filename: String, duration: Long): LocalEpisodeCatalog.Episode? {
        val match = Regex("""(?i)^(?:[a-z0-9]+[ ._-]+)?(king[ ._-]*of[ ._-]*the[ ._-]*hill)[ ._-]+(\d{3,4})(?:[ ._-]|$)""").find(filename)
        if (duration in 1..1_799_999L && match != null) {
            val digits = match.groupValues[2]
            val season = digits.dropLast(2).toInt()
            val episode = digits.takeLast(2).toInt()
            if (season in 1..99 && episode in 1..99)
                return LocalEpisodeCatalog.Episode("King of the Hill", season, episode, "Episode $episode")
        }
        return null
    }

    private fun canonicalShow(value: String): String {
        val cleaned = value.replace(Regex("""[._]+"""), " ").trim().replace(Regex("""\s+"""), " ")
        return when (cleaned.lowercase(Locale.ROOT).replace(" ", "")) {
            "kingofthehill" -> "King of the Hill"
            "futurama" -> "Futurama"
            else -> cleaned
        }
    }

    private data class MovieName(val title: String, val year: Int?, val quality: String?) {
        val label get() = if (year == null) title else "$title ($year)"
        val key get() = title.lowercase(Locale.ROOT) + "|" + year
    }
    private val videoExtension = Regex("""\.(mkv|mp4|avi|mov|webm|m4v|ts|wmv|mpg|mpeg)$""", RegexOption.IGNORE_CASE)
    private val releaseMarker = Regex("""(?i)(?:^|[\s._\-\[(])(2160p|1080p|720p|480p|4k|bluray|blu-ray|web[- .]?dl|webrip|hdtv|brrip|dvdrip|x26[45]|h26[45]|hevc|av1)(?=$|[\s._\-\])])""")
    private val yearSuffix = Regex("""(?:\s+|\s*\()((?:19|20)\d{2})\)?$""")
    private val qualityMarker = Regex("""(?i)(?<![a-z0-9])(2160p|1080p|720p|480p|4k)(?![a-z0-9])""")
    private val movieNames = mutableMapOf<String, MovieName>()
    private fun movieName(media: MediaWrapper): MovieName = movieNames.getOrPut(media.uri.toString()) {
        val raw = media.title.ifBlank { media.uri.path.orEmpty().substringAfterLast('/') }
        val stem = raw.replace(videoExtension, "")
        val marker = releaseMarker.find(stem)
        val cleaned = (marker?.let { stem.substring(0, it.range.first) } ?: stem)
            .replace(Regex("""[._]+"""), " ").trim(' ', '-', '[', ']', '(')
        val match = yearSuffix.find(cleaned)
        val year = match?.groupValues?.get(1)?.toIntOrNull()?.takeIf {
            it in 1900..(java.util.Calendar.getInstance().get(java.util.Calendar.YEAR) + 1)
        }
        val title = (if (year != null && match != null) cleaned.substring(0, match.range.first) else cleaned)
            .trim(' ', '-', '(', ')').replace(Regex("""\s+"""), " ").ifBlank { raw }
        MovieName(title, year, qualityMarker.find(stem)?.value?.uppercase(Locale.ROOT))
    }
    private fun movieLabel(media: MediaWrapper) = movieName(media).label
    private fun entryLabel(entry: Entry) = entry.episode?.let {
        "${it.show} · S${it.season} E${it.episode}"
    } ?: movieLabel(entry.media)
    // Only merge explicit title/year matches; yearless files remain independently visible.
    private fun movieGroups(): List<List<Entry>> = entries.filter { it.episode == null }
        .groupBy { entry ->
            val name = movieName(entry.media)
            if (name.year == null) "uri:" + entry.media.uri.toString() else "movie:" + name.key
        }.values.map { group ->
            group.sortedWith(compareByDescending<Entry> { unfinished(it.media) }
                .thenByDescending { it.media.length }.thenBy { it.media.uri.toString() })
        }.sortedBy { movieLabel(it.first().media).lowercase(Locale.ROOT) }
    private fun versions(group: List<Entry>, previous: () -> Unit) {
        if (group.size == 1) { movieDetails(group.first().media, previous); return }
        AlertDialog.Builder(dialog.context).setTitle(movieLabel(group.first().media))
            .setItems(group.map { entry ->
                val media = entry.media
                val quality = movieName(media).quality ?: "Local version"
                "$quality · ${media.uri.path.orEmpty().substringAfterLast('/').ifBlank { media.title }}"
            }.toTypedArray()) { _, index -> movieDetails(group[index].media, previous) }
            .setNegativeButton("Cancel", null).show()
    }
    private fun isEntertainment(entry: Entry): Boolean {
        val media = entry.media
        val filename = media.uri.path?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: media.title
        val stem = filename.substringBeforeLast('.', filename)
        if (cameraName.matches(stem)) return false
        return entry.episode != null || media.length >= 1_800_000L
    }
    // URI-based overrides survive rescans and never alter the underlying files.
    private val libraryPreferences = context.getSharedPreferences("super_video_library", Context.MODE_PRIVATE)
    private var included = libraryPreferences.getStringSet("included_uris", emptySet()).orEmpty().toSet()
    private var excluded = libraryPreferences.getStringSet("excluded_uris", emptySet()).orEmpty().toSet()
    private val savedUriCache = mutableMapOf<String, Set<String>>()
    private fun savedUris(key: String): Set<String> = savedUriCache.getOrPut(key) {
        libraryPreferences.getStringSet(key, emptySet()).orEmpty().toSet()
    }

    private fun toggleSaved(key: String, media: MediaWrapper): Boolean {
        val uri = media.uri.toString()
        val current = savedUris(key)
        val added = uri !in current
        val updated = if (added) current + uri else current - uri
        libraryPreferences.edit().putStringSet(key, updated).apply()
        savedUriCache[key] = updated
        return added
    }

    private fun savedCollection(key: String, previous: () -> Unit) {
        val saved = savedUris(key)
        val group = entries.filter { it.media.uri.toString() in saved }
            .sortedBy { it.media.title.lowercase(Locale.ROOT) }
        screen(if (key == "favorites") "Favorites" else "Watchlist", previous,
            group.map { entryLabel(it) },
            { index ->
                val entry = group[index]
                if (entry.episode == null) movieDetails(entry.media) { savedCollection(key, previous) }
                else playEpisodeQueue(entry)
            }, { index ->
                val entry = group[index]
                AlertDialog.Builder(context).setTitle(entry.media.title)
                    .setItems(arrayOf("Playback options", "Remove from collection")) { _, action ->
                        if (action == 0) actions(entry.media)
                        else {
                            if (entry.media.uri.toString() in savedUris(key)) toggleSaved(key, entry.media)
                            savedCollection(key, previous)
                        }
                    }.setNegativeButton("Cancel", null).show()
            }, posters = true, media = group.map { it.media })
    }

    private fun isIncluded(entry: Entry): Boolean {
        val key = entry.media.uri.toString()
        return when {
            key in excluded -> false
            key in included -> true
            else -> isEntertainment(entry)
        }
    }
    private fun effectiveEpisode(entry: Entry): LocalEpisodeCatalog.Episode? {
        val uri = entry.media.uri.toString()
        return when (libraryPreferences.getString("kind:" + uri, null)) {
            "movie" -> null
            "episode" -> {
                val show = libraryPreferences.getString("show:" + uri, null).orEmpty().trim()
                val season = libraryPreferences.getInt("season:" + uri, -1)
                val number = libraryPreferences.getInt("episode:" + uri, -1)
                if (show.isNotEmpty() && season in 0..999 && number in 1..999)
                    LocalEpisodeCatalog.Episode(show, season, number,
                        libraryPreferences.getString("title:" + uri, null).orEmpty().ifBlank { "Episode $number" })
                else entry.episode
            }
            else -> entry.episode
        }
    }
    private data class LibraryIndex(val entries: List<Entry>, val excluded: List<Entry>,
        val shows: Map<String, List<Entry>>)
    private var cachedIndex: LibraryIndex? = null
    private fun libraryIndex(): LibraryIndex {
        cachedIndex?.let { return it }
        val selected = ArrayList<Entry>()
        val rejected = ArrayList<Entry>()
        allEntries.forEach { entry ->
            if (isIncluded(entry)) selected.add(entry.copy(episode = effectiveEpisode(entry)?.let { it.copy(show = canonicalShow(it.show)) }))
            else rejected.add(entry)
        }
        return LibraryIndex(selected, rejected,
            selected.filter { it.episode != null }.groupBy { it.episode!!.show.lowercase(Locale.ROOT) })
            .also { cachedIndex = it }
    }
    private val entries get() = libraryIndex().entries
    private val excludedEntries get() = libraryIndex().excluded
    private val shows get() = libraryIndex().shows

    private fun saveSelection(changes: Map<String, Boolean>) {
        cachedIndex = null
        val nextIncluded = included.toMutableSet()
        val nextExcluded = excluded.toMutableSet()
        changes.forEach { (key, selected) ->
            if (selected) { nextIncluded.add(key); nextExcluded.remove(key) }
            else { nextExcluded.add(key); nextIncluded.remove(key) }
        }
        included = nextIncluded
        excluded = nextExcluded
        libraryPreferences.edit().putStringSet("included_uris", included)
            .putStringSet("excluded_uris", excluded).apply()
    }
    private val dialog = Dialog(context, android.R.style.Theme_Material_NoActionBar)
    private val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(12,13,18)) }
    private val rails = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val heading = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val list = GridView(dialog.context).apply { horizontalSpacing = dp(10); verticalSpacing = dp(8); stretchMode = GridView.STRETCH_COLUMN_WIDTH; setPadding(dp(12), 0, dp(12), dp(12)); clipToPadding = false }
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density + .5f).toInt()
    private fun surface(color: Int, radius: Int = 12) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun label(value: String, size: Float, color: Int = Color.WHITE) = TextView(dialog.context).apply {
        text = value; textSize = size; setTextColor(color); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
    }
    private val artworkLoader = java.util.concurrent.Executors.newSingleThreadExecutor()
    private data class ArtworkTarget(val image: java.lang.ref.WeakReference<ImageView>,
        val fallback: java.lang.ref.WeakReference<View>)
    // Accessed on the UI thread only; one decode per URI and artwork type.
    private val pendingArtwork = mutableMapOf<String, MutableList<ArtworkTarget>>()
    private val unavailableArtwork = android.util.LruCache<String, Boolean>(512)
    private val artworkHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private fun pill(textValue: String, selected: Boolean, action: () -> Unit): TextView =
        label(textValue, 14f, if (selected) Color.rgb(12,13,18) else Color.WHITE).apply {
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            background = surface(if (selected) Color.rgb(255,156,64) else Color.rgb(29,31,40), 24)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setOnClickListener { action() }
            minimumHeight = dp(48)
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = Button::class.java.name
                }
            }
            isFocusable = true
            isSelected = selected
        }

    private var back: (() -> Unit)? = null

    val isShowing: Boolean get() = dialog.isShowing

    fun dismiss() { dialog.dismiss() }

    fun show() {
        root.addView(heading)
        root.addView(rails)
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        root.setOnApplyWindowInsetsListener { view, insets ->
            view.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
            insets.consumeSystemWindowInsets()
        }
        dialog.setContentView(root)
        dialog.setOnDismissListener { artworkLoader.shutdownNow(); artworkHandler.removeCallbacksAndMessages(null); pendingArtwork.clear(); unavailableArtwork.evictAll(); artworkCache.evictAll() }
        dialog.setOnKeyListener { _, key, event ->
            if (key == android.view.KeyEvent.KEYCODE_BACK && event.action == android.view.KeyEvent.ACTION_UP && back != null) {
                back?.invoke(); true
            } else false
        }
        home()
        dialog.show()
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private val searchPositions = object : android.util.LruCache<String, Pair<String, Int>>(24) {}
    private var rememberScreen: (() -> Unit)? = null

    private fun screen(title: String, previous: (() -> Unit)?, labels: List<String>, select: (Int) -> Unit, options: ((Int) -> Unit)? = null, posters: Boolean = false, media: List<MediaWrapper> = emptyList()) {
        rememberScreen?.invoke()
        rememberScreen = null
        val screenKey = title + "|" + (media.firstOrNull()?.uri?.toString() ?: "") + "|" + labels.size
        val restored = searchPositions.get(screenKey)
        back = previous
        list.visibility = View.VISIBLE
        list.layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        rails.layoutParams = LinearLayout.LayoutParams(-1, -2)
        list.numColumns = if (posters) (context.resources.configuration.screenWidthDp / 155).coerceIn(2, 6) else 1
        heading.removeAllViews()
        rails.removeAllViews()
        val toolbar = LinearLayout(dialog.context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            addView(Button(dialog.context).apply {
                text = if (previous == null) "Classic VLC" else "Back"
                setOnClickListener { if (previous == null) dialog.dismiss() else previous() }
            })
            addView(label("  SUPER VIDEO", 14f, Color.rgb(255,156,64)))
        }
        heading.addView(toolbar)
        heading.addView(label(title, 30f).apply {
            setTypeface(null, Typeface.BOLD); setPadding(dp(20), dp(12), dp(20), dp(12))
        })
        val visible = labels.indices.toMutableList()
        val searchable = labels.mapIndexed { index, label ->
            (label + " " + media.getOrNull(index)?.title.orEmpty()).lowercase(Locale.ROOT)
        }
        var query = restored?.first.orEmpty()
        fun applyQuery() {
            val terms = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
            visible.clear()
            visible.addAll(searchable.indices.filter { index -> terms.all { searchable[index].contains(it) } })
        }
        applyQuery()
        val adapter = object : BaseAdapter() {
            override fun getCount() = visible.size
            override fun getItem(position: Int) = labels[visible[position]]
            override fun getItemId(position: Int) = visible[position].toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val holder = (convertView?.tag as? MediaCard)?.takeIf { it.posters == posters && it.hasOptions == (options != null) }
                    ?: MediaCard(posters, options != null)
                val itemIndex = visible[position]
                val item = media.getOrNull(itemIndex)
                holder.title.text = getItem(position)
                holder.optionsButton.contentDescription = "Options for " + holder.title.text
                holder.image.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                holder.bindBadge(if (item != null && options != null && posters) movieName(item).quality else null)
                holder.image.animate().cancel()
                holder.image.alpha = 1f
                holder.image.setImageDrawable(null)
                holder.image.tag = null
                holder.fallback.visibility = View.VISIBLE
                val hasProgress = item != null && options != null && unfinished(item)
                holder.progressBar.visibility = if (hasProgress) View.VISIBLE else View.GONE
                holder.progressBar.progress = if (item != null && hasProgress) progress(item) else 0
                holder.progressBar.contentDescription = "Playback progress ${holder.progressBar.progress / 10}%"
                val minutes = (item?.length ?: 0L) / 60_000
                holder.duration.visibility = if (item != null && options != null && item.length > 0) View.VISIBLE else View.GONE
                holder.duration.text = if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m"
                holder.optionsButton.setOnClickListener(if (options == null) null else View.OnClickListener { options.invoke(itemIndex) })
                loadArtwork(item, holder.image, holder.fallback, series = posters && options == null)
                return holder.outer
            }
        }
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ -> select(visible[position]) }
        list.setOnItemLongClickListener { _, _, position, _ -> if (options != null) { options(visible[position]); true } else false }
        val noMatches = label("No matching videos", 16f, Color.LTGRAY).apply {
            gravity = Gravity.CENTER; setPadding(dp(16), dp(20), dp(16), dp(20)); visibility = View.GONE
        }
        if (labels.isNotEmpty()) heading.addView(EditText(dialog.context).apply {
            hint = "Search library"; setSingleLine(true); textSize = 16f
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { view, action, _ ->
                if (action != android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) false else {
                    (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
                        ?.hideSoftInputFromWindow(view.windowToken, 0)
                    view.clearFocus()
                    true
                }
            }
            setTextColor(Color.WHITE); setHintTextColor(Color.LTGRAY)
            background = surface(Color.rgb(29,31,40), 24)
            setPadding(dp(20), dp(8), dp(20), dp(8))
            setText(query)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    query = s?.toString().orEmpty()
                    applyQuery()
                    adapter.notifyDataSetChanged()
                    noMatches.visibility = if (visible.isEmpty()) View.VISIBLE else View.GONE
                    if (visible.isNotEmpty()) list.setSelection(0)
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        })
        if (labels.isNotEmpty()) heading.addView(noMatches)
        noMatches.visibility = if (labels.isNotEmpty() && visible.isEmpty()) View.VISIBLE else View.GONE
        if (visible.isNotEmpty()) list.setSelection((restored?.second ?: 0).coerceIn(0, visible.lastIndex))
        rememberScreen = { searchPositions.put(screenKey, query to list.firstVisiblePosition.coerceAtLeast(0)) }
        if (labels.isEmpty()) heading.addView(label("No videos found in this section", 16f, Color.LTGRAY).apply { gravity = Gravity.CENTER; setPadding(dp(16), dp(24), dp(16), dp(24)) })
    }

    private inner class MediaCard(val posters: Boolean, val hasOptions: Boolean, private val railWidth: Int? = null, private val landscape: Boolean = false) {
        val outer = LinearLayout(dialog.context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(4), 0, dp(4)) }
        val image = ImageView(dialog.context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        val fallback = label("▶", 22f, Color.rgb(255,156,64)).apply { gravity = Gravity.CENTER; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        val badge = label("", 11f).apply {
            setTypeface(null, Typeface.BOLD); gravity = Gravity.CENTER
            background = surface(Color.argb(220, 12, 13, 18), 6)
            setPadding(dp(6), dp(3), dp(6), dp(3)); visibility = View.GONE
        }
        fun bindBadge(value: String?) {
            badge.text = value.orEmpty()
            badge.visibility = if (value.isNullOrBlank()) View.GONE else View.VISIBLE
        }
        val progressBar = ProgressBar(dialog.context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(Color.rgb(255,156,64))
        }
        val title = label("", 15f).apply { setTypeface(null, Typeface.BOLD); setPadding(dp(8), dp(8), dp(8), dp(8)) }
        val duration = label("", 12f, Color.LTGRAY).apply { setPadding(dp(8), 0, dp(8), dp(6)) }
        val optionsButton = label(if (posters) "More options  ⋯" else "⋮", if (posters) 13f else 24f).apply {
            gravity = Gravity.CENTER; contentDescription = "Playback options"
            isFocusable = true
            minimumHeight = dp(48)
        }
        init {
            val card = LinearLayout(dialog.context).apply {
                orientation = if (posters) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = surface(Color.rgb(22,24,32), 16)
                clipToOutline = true
                setPadding(dp(4), dp(4), dp(4), dp(4))
            }
            val art = FrameLayout(dialog.context).apply {
                background = surface(Color.rgb(49,49,62)); clipToOutline = true
                addView(image, FrameLayout.LayoutParams(-1, -1))
                addView(fallback, FrameLayout.LayoutParams(-1, -1))
                addView(progressBar, FrameLayout.LayoutParams(-1, dp(5), Gravity.BOTTOM))
                addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { topMargin = dp(6); marginEnd = dp(6) })
            }
            val artWidth = (railWidth?.minus(8) ?: ((context.resources.configuration.screenWidthDp - 24 - (list.numColumns - 1) * 10) / list.numColumns.coerceAtLeast(2) - 8)).coerceAtLeast(60)
            val artHeight = if (landscape) artWidth * 9 / 16 else artWidth * 3 / 2
            card.addView(art, if (posters) LinearLayout.LayoutParams(-1, dp(artHeight)) else LinearLayout.LayoutParams(dp(112), dp(68)))
            if (posters) title.minLines = 2
            val details = LinearLayout(dialog.context).apply { orientation = LinearLayout.VERTICAL; addView(title); addView(duration) }
            card.addView(details, if (posters) LinearLayout.LayoutParams(-1, -2) else LinearLayout.LayoutParams(0, -2, 1f))
            if (hasOptions) card.addView(optionsButton, if (posters) LinearLayout.LayoutParams(-1, dp(48)) else LinearLayout.LayoutParams(dp(48), dp(48)))
            outer.addView(card, LinearLayout.LayoutParams(-1, -2))
            outer.tag = this
        }
    }

    private val artworkCache = object : android.util.LruCache<String, android.graphics.Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap): Int = value.byteCount
    }

    // Conventional local media-server sidecars; never send library names to a remote service.
    private fun sidecars(item: MediaWrapper, series: Boolean): List<String> {
        if (item.uri.scheme != "file") return emptyList()
        val file = item.uri.path?.let { java.io.File(it) } ?: return emptyList()
        val parent = file.parentFile ?: return emptyList()
        val extensions = listOf("jpg", "jpeg", "png", "webp")
        val generic = listOf("poster", "folder", "cover")
        val named = listOf(file.nameWithoutExtension + "-poster", file.nameWithoutExtension)
        val candidates = if (series) {
            listOfNotNull(parent, parent.parentFile).flatMap { folder ->
                generic.flatMap { name -> extensions.map { java.io.File(folder, "$name.$it") } }
            }
        } else {
            val names = named + if (parent.name.equals(file.nameWithoutExtension, true)) generic else emptyList()
            names.flatMap { name -> extensions.map { java.io.File(parent, "$name.$it") } }
        }
        return candidates.filter { it.isFile && it.canRead() }.map { it.absolutePath }.distinct()
    }

    private fun decodeArtwork(file: String): android.graphics.Bitmap? = runCatching {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(file, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
        val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = 1 }
        while (maxOf(bounds.outWidth, bounds.outHeight) / opts.inSampleSize > 640)
            opts.inSampleSize *= 2
        android.graphics.BitmapFactory.decodeFile(file, opts)
    }.getOrNull()

    // Reject nearly black intro/fade frames using a tiny sampling grid.
    private fun usableFrame(bitmap: android.graphics.Bitmap): Boolean {
        if (bitmap.width < 8 || bitmap.height < 8) return false
        var bright = 0
        for (y in 1..8) for (x in 1..8) {
            val pixel = bitmap.getPixel(x * (bitmap.width - 1) / 9, y * (bitmap.height - 1) / 9)
            if (Color.red(pixel) + Color.green(pixel) + Color.blue(pixel) > 75) bright++
        }
        return bright >= 8
    }

    private fun extractArtwork(item: MediaWrapper): android.graphics.Bitmap? {
        if (item.uri.scheme !in listOf("file", "content")) return null
        val retriever = android.media.MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, item.uri)
            if (android.os.Build.VERSION.SDK_INT < 27) return null
            val duration = item.length.coerceIn(0L, Long.MAX_VALUE / 1000)
            var fallback: android.graphics.Bitmap? = null
            for (divisor in listOf(3L, 5L, 2L)) {
                if (Thread.currentThread().isInterrupted) { fallback?.recycle(); return null }
                val frame = runCatching {
                    retriever.getScaledFrameAtTime(duration / divisor * 1000,
                        android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 640, 360)
                }.getOrNull() ?: continue
                if (usableFrame(frame)) {
                    fallback?.recycle()
                    return frame
                }
                if (fallback == null) fallback = frame else frame.recycle()
            }
            return fallback
        } finally {
            runCatching { retriever.release() }
        }
    }

    // Persistent cache is disposable, private to the app, and never stores original media.
    private val artworkDirectory get() = java.io.File(context.cacheDir, "super-video-art-v1")
    private fun artworkDiskFile(item: MediaWrapper, key: String, sources: List<String>): java.io.File {
        val fingerprint = buildString {
            append(key).append('|').append(item.length)
            if (item.uri.scheme == "file") item.uri.path?.let {
                val file = java.io.File(it)
                append('|').append(file.length()).append('|').append(file.lastModified())
            }
            sources.forEach {
                val file = java.io.File(it)
                append('|').append(it).append('|').append(file.length()).append('|').append(file.lastModified())
            }
        }
        val hash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(fingerprint.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
        return java.io.File(artworkDirectory, "$hash.jpg")
    }

    private fun readDiskArtwork(file: java.io.File): android.graphics.Bitmap? {
        if (!file.isFile) return null
        val bitmap = decodeArtwork(file.absolutePath)
        if (bitmap == null) file.delete() else file.setLastModified(System.currentTimeMillis())
        return bitmap
    }

    private fun trimDiskArtwork() {
        val files = artworkDirectory.listFiles()?.filter { it.isFile && it.extension == "jpg" }
            ?.sortedBy { it.lastModified() } ?: return
        var bytes = files.sumOf { it.length() }
        var count = files.size
        for (file in files) {
            if (bytes <= 64L * 1024 * 1024 && count <= 1500) break
            val length = file.length()
            if (file.delete()) { bytes -= length; count-- }
        }
    }

    private fun writeDiskArtwork(file: java.io.File, bitmap: android.graphics.Bitmap) {
        runCatching {
            if (Thread.currentThread().isInterrupted) return@runCatching
            if (!artworkDirectory.isDirectory && !artworkDirectory.mkdirs()) return@runCatching
            val temp = java.io.File.createTempFile("art-", ".tmp", artworkDirectory)
            try {
                val written = temp.outputStream().buffered().use {
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, it)
                }
                if (written && !Thread.currentThread().isInterrupted && temp.renameTo(file)) trimDiskArtwork()
            } finally {
                temp.delete()
            }
        }
    }

    private fun onlineSeriesPoster(show: String): android.graphics.Bitmap? {
        val query = java.net.URLEncoder.encode(show, "UTF-8")
        fun bytes(url: String, limit: Int): ByteArray {
            val connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "SuperVideo/1.0")
            try {
                if (connection.responseCode != 200) throw java.io.IOException("HTTP " + connection.responseCode)
                return connection.inputStream.use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (output.size() + count > limit) throw java.io.IOException("Artwork response too large")
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
            } finally { connection.disconnect() }
        }
        val results = org.json.JSONArray(String(bytes("https://api.tvmaze.com/search/shows?q=$query", 512 * 1024), Charsets.UTF_8))
        val matches = (0 until results.length()).mapNotNull { results.optJSONObject(it)?.optJSONObject("show") }
            .filter { canonicalShow(it.optString("name")).equals(show, true) }
        // Revivals can share an exact title; prefer the original series with artwork.
        val selected = matches.filter { it.optJSONObject("image")?.optString("medium").orEmpty().isNotBlank() }
            .minByOrNull { it.optString("premiered").takeIf { date -> date.length == 10 } ?: "9999-99-99" } ?: return null
        val url = selected.optJSONObject("image")?.optString("medium") ?: return null
        val uri = android.net.Uri.parse(url)
        if (uri.scheme != "https" || uri.host != "static.tvmaze.com") return null
        val data = bytes(url, 2 * 1024 * 1024)
        return android.graphics.BitmapFactory.decodeByteArray(data, 0, data.size)
    }

    private val posterRetryAfter = mutableMapOf<String, Long>()

    private fun loadArtwork(item: MediaWrapper?, image: ImageView, fallback: View, series: Boolean = false) {
        if (item == null || artworkLoader.isShutdown) return
        val show = if (series) entries.firstOrNull { it.media.uri == item.uri }?.episode?.show else null
        val online = show != null && libraryPreferences.getBoolean("online_posters", false)
        val key = if (online && show != null) "poster-v2:" + show.lowercase(Locale.ROOT) else item.uri.toString() + if (series) "#series" else "#video"
        image.tag = key
        fun display(bitmap: android.graphics.Bitmap) {
            image.setImageBitmap(bitmap)
            fallback.visibility = View.GONE
        }
        artworkCache.get(key)?.let { display(it); return }
        if (!online && unavailableArtwork.get(key) == true) return
        val target = ArtworkTarget(java.lang.ref.WeakReference(image), java.lang.ref.WeakReference(fallback))
        pendingArtwork[key]?.let { targets ->
            targets.removeAll { it.image.get() == null }
            targets.add(target)
            return
        }
        pendingArtwork[key] = mutableListOf(target)
        artworkLoader.execute {
            if (Thread.currentThread().isInterrupted) return@execute
            var authentic = !online
            val bitmap = artworkCache.get(key) ?: runCatching {
                val artwork = item.artworkMrl?.takeIf { it.isNotBlank() }
                val local = artwork?.let {
                    val uri = android.net.Uri.parse(it)
                    when (uri.scheme) {
                        null -> it
                        "file" -> uri.path
                        else -> null
                    }
                }
                val explicit = sidecars(item, series)
                val sources = (explicit + listOfNotNull(local)).distinct()
                if (online && show != null) {
                    val posterFile = java.io.File(artworkDirectory, java.security.MessageDigest.getInstance("SHA-256")
                        .digest(key.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) } + ".jpg")
                    val poster = readDiskArtwork(posterFile) ?: explicit.asSequence().mapNotNull { decodeArtwork(it) }.firstOrNull()
                        ?: if (android.os.SystemClock.elapsedRealtime() >= (posterRetryAfter[key] ?: 0L)) {
                            runCatching { onlineSeriesPoster(show) }.getOrNull().also {
                                if (it == null) posterRetryAfter[key] = android.os.SystemClock.elapsedRealtime() + 60_000L
                                else posterRetryAfter.remove(key)
                            }
                        } else null
                    if (poster != null) {
                        authentic = true
                        writeDiskArtwork(posterFile, poster)
                        return@runCatching poster
                    }
                }
                val disk = runCatching { artworkDiskFile(item, item.uri.toString() + if (series) "#series" else "#video", sources) }.getOrNull()
                val stored = disk?.let { runCatching { readDiskArtwork(it) }.getOrNull() }
                stored ?: (sources.asSequence().mapNotNull { decodeArtwork(it) }.firstOrNull()
                    ?: extractArtwork(item))?.also { generated ->
                    if (disk != null) writeDiskArtwork(disk, generated)
                }
            }.getOrNull()
            if (!Thread.currentThread().isInterrupted) artworkHandler.post {
                val targets = pendingArtwork.remove(key).orEmpty()
                if (!dialog.isShowing || artworkLoader.isShutdown) return@post
                if (bitmap == null) {
                    if (!online) unavailableArtwork.put(key, true)
                } else {
                    if (authentic) artworkCache.put(key, bitmap)
                    targets.forEach { target ->
                        val view = target.image.get() ?: return@forEach
                        if (view.tag != key) return@forEach
                        view.setImageBitmap(bitmap)
                        target.fallback.get()?.visibility = View.GONE
                        view.alpha = 0f
                        view.animate().alpha(1f).setDuration(180).start()
                    }
                }
            }
        }
    }

    private fun hero(item: MediaWrapper, title: String, subtitle: String, onPlay: () -> Unit): View {
        return FrameLayout(dialog.context).apply {
            background = surface(Color.rgb(49,49,62))
            clipToOutline = true
            val image = ImageView(dialog.context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            addView(image, FrameLayout.LayoutParams(-1, -1))
            val fallback = label("▶", 32f, Color.LTGRAY).apply { gravity = Gravity.CENTER; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
            addView(fallback, FrameLayout.LayoutParams(-1, -1))
            loadArtwork(item, image, fallback)
            addView(View(dialog.context).apply {
                background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(Color.argb(20, 12, 13, 18), Color.argb(90, 12, 13, 18), Color.rgb(12,13,18)))
            }, FrameLayout.LayoutParams(-1, -1))
            addView(LinearLayout(dialog.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(8), dp(16), dp(12))
                addView(label(title, 24f).apply { setTypeface(null, Typeface.BOLD) })
                addView(label(subtitle, 13f, Color.LTGRAY))
                addView(pill(if (unfinished(item)) "▶  Resume" else "▶  Play", true, onPlay), LinearLayout.LayoutParams(dp(136), dp(44)).apply { topMargin = dp(8) })
            }, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }
    }

    // Manual viewing status is library-only; never rewrite VLC's native resume position.
    private fun viewingOverride(media: MediaWrapper): String? =
        libraryPreferences.getString("viewing:" + media.uri.toString(), null)

    private fun completed(media: MediaWrapper): Boolean = when (viewingOverride(media)) {
        "watched" -> true
        "unwatched" -> false
        else -> progress(media) >= 950
    }

    private fun unwatched(media: MediaWrapper): Boolean = when (viewingOverride(media)) {
        "watched" -> false
        "unwatched" -> true
        else -> media.time < 30_000L && !completed(media)
    }

    private fun editViewingStatus(media: MediaWrapper) {
        val key = "viewing:" + media.uri.toString()
        val values = listOf(null, "watched", "unwatched")
        val current = values.indexOf(viewingOverride(media)).coerceAtLeast(0)
        AlertDialog.Builder(dialog.context).setTitle("Viewing status")
            .setSingleChoiceItems(arrayOf("Automatic (playback progress)", "Mark as watched", "Mark as unwatched"), current) { picker, index ->
                val editor = libraryPreferences.edit()
                val value = values[index]
                if (value == null) editor.remove(key) else editor.putString(key, value)
                editor.apply()
                picker.dismiss()
                home()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun progress(media: MediaWrapper): Int {
        val duration = media.length
        if (duration <= 0L) return 0
        return ((media.time.coerceIn(0L, duration).toDouble() / duration) * 1000).toInt()
    }

    private fun unfinished(media: MediaWrapper): Boolean =
        viewingOverride(media) == null && media.time >= 30_000L && progress(media) in 1..949

    private fun visibleResume(media: MediaWrapper): Boolean =
        unfinished(media) && media.uri.toString() !in savedUris("hidden_resume")

    // Use VLC's native playlist so completion advances without a second player.
    private fun playEpisodeQueue(entry: Entry) {
        val episode = entry.episode
        if (episode == null) {
            dialog.dismiss()
            play(entry.media, false, false)
            return
        }
        val ordered = logicalEpisodes(shows[episode.show.lowercase(Locale.ROOT)].orEmpty()).map { versions ->
            versions.firstOrNull { it.media.uri == entry.media.uri }
                ?: versions.firstOrNull { unfinished(it.media) }
                ?: versions.maxByOrNull { it.media.length }!!
        }
        val index = ordered.indexOfFirst { it.media.uri == entry.media.uri }
        dialog.dismiss()
        if (index < 0 || index == ordered.lastIndex) {
            play(entry.media, false, false)
        } else {
            org.videolan.vlc.media.MediaUtils.openList(context, ordered.map { it.media }, index)
        }
    }

    private fun hiddenResumeTitles() {
        val group = entries.filter { it.media.uri.toString() in savedUris("hidden_resume") }
        screen("Hidden Continue Watching", ::home, group.map { entryLabel(it) }, { index ->
            val media = group[index].media
            AlertDialog.Builder(dialog.context).setTitle(entryLabel(group[index]))
                .setMessage("Restore this title to automatic Continue Watching eligibility?")
                .setPositiveButton("Restore") { _, _ ->
                    if (media.uri.toString() in savedUris("hidden_resume")) toggleSaved("hidden_resume", media)
                    hiddenResumeTitles()
                }.setNegativeButton("Cancel", null).show()
        }, media = group.map { it.media })
    }

    private fun continueWatching() {
        val group = entries.filter { visibleResume(it.media) }
            .sortedBy { it.media.title.lowercase(Locale.ROOT) }
        screen("Continue watching", ::home, group.map {
            val episode = it.episode
            if (episode == null) movieLabel(it.media) else "${episode.show} · S${episode.season} E${episode.episode} · ${episode.title}"
        }, { playEpisodeQueue(group[it]) },
            { actions(group[it].media) }, media = group.map { it.media })
    }

    // Global search includes every local version and episode, not just dashboard representatives.
    private fun searchLibrary() {
        val group = entries.sortedWith(compareBy<Entry> {
            (it.episode?.show ?: movieName(it.media).title).lowercase(Locale.ROOT)
        }.thenBy { it.episode?.season ?: -1 }.thenBy { it.episode?.episode ?: -1 }
            .thenBy { it.media.uri.toString() })
        screen("Search", ::home, group.map { entry ->
            val episode = entry.episode
            if (episode != null) "${entryLabel(entry)} · ${episode.title}"
            else listOfNotNull(movieLabel(entry.media), movieName(entry.media).quality).joinToString(" · ")
        }, { index ->
            val entry = group[index]
            if (entry.episode == null) movieDetails(entry.media, ::searchLibrary)
            else playEpisodeQueue(entry)
        }, { actions(group[it].media) }, posters = true, media = group.map { it.media })
        val search = (0 until heading.childCount).map { heading.getChildAt(it) }
            .filterIsInstance<EditText>().firstOrNull()
        search?.apply {
            hint = "Search movies, shows, episodes"
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, action, _ ->
                if (action == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                    (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
                        ?.hideSoftInputFromWindow(windowToken, 0)
                    clearFocus()
                    true
                } else false
            }
        }
    }

    private enum class MovieFilter(val caption: String) {
        ALL("All movies"), UNWATCHED("Unwatched"), IN_PROGRESS("In progress"), COMPLETED("Completed")
    }
    private enum class MovieSort(val caption: String) {
        TITLE("Title A–Z"), YEAR("Release year"), LENGTH("Runtime"), RECENT("Recently modified")
    }
    private var movieFilter = MovieFilter.ALL
    private var movieSort = MovieSort.TITLE
    private fun matchesFilter(group: List<Entry>, filter: MovieFilter): Boolean = when (filter) {
        MovieFilter.ALL -> true
        MovieFilter.UNWATCHED -> group.all { unwatched(it.media) }
        MovieFilter.IN_PROGRESS -> group.none { completed(it.media) } && group.any { unfinished(it.media) }
        MovieFilter.COMPLETED -> group.any { completed(it.media) }
    }
    private fun modified(media: MediaWrapper): Long =
        if (media.uri.scheme == "file") runCatching {
            media.uri.path?.let { java.io.File(it).lastModified() } ?: 0L
        }.getOrDefault(0L) else 0L

    private fun filteredMovies(filter: MovieFilter, sort: MovieSort): List<List<Entry>> {
        val groups = movieGroups().filter { matchesFilter(it, filter) }
        return when (sort) {
            MovieSort.TITLE -> groups
            MovieSort.YEAR -> groups.sortedByDescending { movieName(it.first().media).year ?: 0 }
            MovieSort.LENGTH -> groups.sortedByDescending { group -> group.maxOf { it.media.length } }
            MovieSort.RECENT -> groups.map { group -> group to group.maxOf { modified(it.media) } }
                .sortedByDescending { it.second }.map { it.first }
        }
    }

    private fun openMovieFilter(filter: MovieFilter) {
        movieFilter = filter
        other()
    }

    private fun home() {
        rememberScreen?.invoke()
        rememberScreen = null
        back = null
        heading.removeAllViews()
        rails.removeAllViews()
        list.adapter = null
        list.visibility = View.GONE
        rails.layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        val toolbar = LinearLayout(dialog.context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            addView(label("SUPER VIDEO", 22f, Color.rgb(255,156,64)).apply {
                setTypeface(null, Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(pill("Classic VLC", false) { dialog.dismiss() })
        }
        heading.addView(toolbar)
        // Keep library management reachable even when the dashboard contains many rails.
        heading.addView(LinearLayout(dialog.context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(pill("⌕  Search", false) { searchLibrary() }.apply {
                contentDescription = "Search movies and TV shows"
            }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) })
            addView(pill("＋ Add Media", true) { manageMedia(false) }.apply {
                contentDescription = "Add or manage local media"
                isSelected = false
            }, LinearLayout.LayoutParams(0, dp(48), 1f))
        }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), 0, dp(12), dp(8)) })
        heading.addView(pill(if (libraryPreferences.getBoolean("online_posters", false)) "Online TV posters: On" else "Online TV posters: Off", false) {
            AlertDialog.Builder(dialog.context).setTitle("TV artwork from TVmaze")
                .setMessage("Enable online artwork? Only recognized show names are sent to TVmaze. Local video files stay on your device. Artwork is cached for offline use.")
                .setPositiveButton("Enable") { _, _ -> libraryPreferences.edit().putBoolean("online_posters", true).apply(); home() }
                .setNegativeButton("Disable") { _, _ -> libraryPreferences.edit().putBoolean("online_posters", false).apply(); home() }
                .setNeutralButton("TVmaze credits") { _, _ -> runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://www.tvmaze.com/"))) } }.show()
        })
        val scroll = ScrollView(dialog.context).apply { isFillViewport = true }
        val dashboard = LinearLayout(dialog.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(12), dp(20))
        }
        scroll.addView(dashboard)
        rails.addView(scroll, LinearLayout.LayoutParams(-1, -1))
        val groupedMovies = movieGroups()
        val movies = groupedMovies.map { it.first() }
        val resumable = entries.filter { visibleResume(it.media) }
        val featured = resumable.firstOrNull() ?: movies.maxByOrNull { it.media.length }
        if (featured != null) dashboard.addView(hero(featured.media, featured.episode?.show ?: movieLabel(featured.media),
            if (unfinished(featured.media)) "Continue watching" else "Featured from your library") {
            playEpisodeQueue(featured)
        }, LinearLayout.LayoutParams(-1, dp(200)))
        dashboard.addView(LinearLayout(dialog.context).apply {
            setPadding(0, dp(12), 0, dp(8))
            addView(pill("Movies", false) { openMovieFilter(MovieFilter.ALL) }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(8) })
            addView(pill("TV shows", false) { allShows() }, LinearLayout.LayoutParams(0, dp(44), 1f))
        })
        dashboard.addView(LinearLayout(dialog.context).apply {
            addView(pill("Favorites", false) { savedCollection("favorites", ::home) }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(8) })
            addView(pill("Watchlist", false) { savedCollection("watchlist", ::home) }, LinearLayout.LayoutParams(0, dp(44), 1f))
        })
        fun rail(title: String, group: List<Entry>, more: () -> Unit, select: (Entry) -> Unit, series: Boolean = false, landscape: Boolean = false) {
            if (group.isEmpty()) return
            dashboard.addView(label("$title  ›", 20f).apply {
                setTypeface(null, Typeface.BOLD)
                setPadding(0, dp(18), 0, dp(8))
                setOnClickListener { more() }
            })
            dashboard.addView(HorizontalScrollView(dialog.context).apply {
                isHorizontalScrollBarEnabled = false
                addView(LinearLayout(dialog.context).apply {
                    group.take(12).forEach { entry ->
                        val width = if (landscape) 220 else 140
                        val holder = MediaCard(true, false, width, landscape)
                        holder.bindBadge(if (series) null else if (entry.episode != null) "S${entry.episode.season} E${entry.episode.episode}" else movieName(entry.media).quality)
                        holder.title.text = if (series) entry.episode?.show ?: entry.media.title else entryLabel(entry)
                        holder.duration.visibility = View.GONE
                        holder.progressBar.visibility = if (!series && unfinished(entry.media)) View.VISIBLE else View.GONE
                        holder.progressBar.progress = progress(entry.media)
                        loadArtwork(entry.media, holder.image, holder.fallback, series)
                        holder.outer.setOnClickListener { select(entry) }
                        holder.outer.setOnLongClickListener { actions(entry.media); true }
                        addView(holder.outer, LinearLayout.LayoutParams(dp(width), -2).apply { marginEnd = dp(8) })
                    }
                })
            })
        }
        rail("Continue watching", resumable, ::continueWatching, ::playEpisodeQueue, landscape = true)
        rail("Movies", movies, { openMovieFilter(MovieFilter.ALL) }, { entry -> versions(groupedMovies.first { it.first() == entry }, ::home) })
        val unwatched = groupedMovies.filter { matchesFilter(it, MovieFilter.UNWATCHED) }.map { it.first() }
        rail("Unwatched movies", unwatched, { openMovieFilter(MovieFilter.UNWATCHED) },
            { entry -> versions(groupedMovies.first { it.first() == entry }, ::home) })
        val upNext = shows.toSortedMap().values.filter { series -> logicalEpisodes(series).any { episodeCompleted(it) } }
            .mapNotNull { nextEpisode(it) }.filterNot { unfinished(it.media) }
        rail("Up next", upNext, ::allShows, ::playEpisodeQueue, landscape = true)
        rail("TV shows", shows.toSortedMap().values.map { it.first() }, ::allShows,
            { entry -> entry.episode?.let { seasons(it.show.lowercase(Locale.ROOT)) } }, true)
        for ((key, title) in listOf("favorites" to "Favorites", "watchlist" to "Watchlist")) {
            val saved = savedUris(key)
            rail(title, entries.filter { it.media.uri.toString() in saved }, { savedCollection(key, ::home) },
                { if (it.episode == null) movieDetails(it.media, ::home) else playEpisodeQueue(it) })
        }
        if (entries.isEmpty()) dashboard.addView(label("Your library is empty. Add local videos to get started.", 16f, Color.LTGRAY))
        if (savedUris("hidden_resume").isNotEmpty()) dashboard.addView(pill("Manage hidden Continue Watching titles", false) { hiddenResumeTitles() }, LinearLayout.LayoutParams(-1, dp(48)))
    }

    private fun allShows() {
        val keys = shows.keys.sorted()
        screen("TV shows", ::home, keys.map { key ->
            val group = shows.getValue(key)
            "${group.first().episode!!.show} · ${seriesProgress(group)}"
        }, { seasons(keys[it]) }, posters = true, media = keys.map { shows.getValue(it).first().media })
    }

    private fun navigation(videosSelected: Boolean) {
        heading.addView(LinearLayout(dialog.context).apply {
            setPadding(dp(16), dp(4), dp(16), dp(10))
            addView(pill("TV shows", !videosSelected) { if (videosSelected) allShows() },
                LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(8) })
            addView(pill("Movies & videos", videosSelected) { if (!videosSelected) other() },
                LinearLayout.LayoutParams(0, dp(44), 1f))
        }, 2)
        heading.addView(LinearLayout(dialog.context).apply {
            setPadding(dp(16), 0, dp(16), dp(6))
            val previous: () -> Unit = { if (videosSelected) other() else home() }
            addView(pill("♥ Favorites", false) { savedCollection("favorites", previous) },
                LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(8) })
            addView(pill("＋ Watchlist", false) { savedCollection("watchlist", previous) },
                LinearLayout.LayoutParams(0, dp(40), 1f))
        })
        heading.addView(pill("＋ Add / manage media", false) { manageMedia(videosSelected) })
    }

    private fun manageMedia(fromMovies: Boolean) {
        val group = allEntries.sortedBy { it.media.title.lowercase(Locale.ROOT) }
        val selected = BooleanArray(group.size) { isIncluded(group[it]) }
        val original = selected.copyOf()
        val panel = LinearLayout(dialog.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val search = EditText(dialog.context).apply {
            hint = "Search filenames or folders"
            setSingleLine(true)
        }
        panel.addView(search)
        val folderPaths = group.map { it.media.uri.path.orEmpty().substringBeforeLast('/', "") }
            .distinct().sortedWith(compareBy<String> { it.lowercase(Locale.ROOT) }.thenBy { it })
        val folderPicker = Spinner(dialog.context).apply {
            adapter = ArrayAdapter(dialog.context, android.R.layout.simple_spinner_dropdown_item,
                listOf("All folders") + folderPaths.map { it.ifBlank { "Unknown folder" } })
            contentDescription = "Filter media by folder"
        }
        panel.addView(folderPicker, LinearLayout.LayoutParams(-1, dp(48)))
        val count = TextView(dialog.context)
        panel.addView(count)
        val controls = LinearLayout(dialog.context)
        val selectAll = Button(dialog.context).apply { text = "Select visible" }
        val clearAll = Button(dialog.context).apply { text = "Clear visible" }
        controls.addView(selectAll, LinearLayout.LayoutParams(0, -2, 1f))
        controls.addView(clearAll, LinearLayout.LayoutParams(0, -2, 1f))
        panel.addView(controls)
        val picker = ListView(dialog.context)
        panel.addView(picker, LinearLayout.LayoutParams(-1, 0, 1f))
        val visible = group.indices.toMutableList()
        fun updateCount() { count.text = "${selected.count { it }} of ${group.size} selected · ${visible.size} shown" }
        val adapter = object : BaseAdapter() {
            override fun getCount() = visible.size
            override fun getItem(position: Int) = group[visible[position]]
            override fun getItemId(position: Int) = visible[position].toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val index = visible[position]
                val entry = group[index]
                return LinearLayout(dialog.context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8), dp(6), dp(8), dp(6))
                    val art = FrameLayout(dialog.context).apply {
                        background = surface(Color.rgb(49,49,62))
                        clipToOutline = true
                    }
                    val image = ImageView(dialog.context).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                    val fallback = label("▶", 20f, Color.LTGRAY).apply {
                        gravity = Gravity.CENTER
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                    art.addView(image, FrameLayout.LayoutParams(-1, -1))
                    art.addView(fallback, FrameLayout.LayoutParams(-1, -1))
                    addView(art, LinearLayout.LayoutParams(dp(88), dp(56)))
                    val check = CheckBox(dialog.context).apply {
                        text = entry.media.title + "\n" + entry.media.uri.path.orEmpty().substringBeforeLast('/')
                        setTextColor(Color.WHITE)
                        setPadding(dp(8), dp(8), dp(8), dp(8))
                        isChecked = selected[index]
                        setOnCheckedChangeListener { _, checked -> selected[index] = checked; updateCount() }
                    }
                    addView(check, LinearLayout.LayoutParams(0, -2, 1f))
                    art.setOnClickListener { check.isChecked = !check.isChecked }
                    image.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                        override fun onViewAttachedToWindow(v: View) {
                            v.removeOnAttachStateChangeListener(this)
                            loadArtwork(entry.media, image, fallback)
                        }
                        override fun onViewDetachedFromWindow(v: View) {}
                    })
                }
            }
        }
        picker.adapter = adapter
        selectAll.setOnClickListener { visible.forEach { selected[it] = true }; adapter.notifyDataSetChanged(); updateCount() }
        clearAll.setOnClickListener { visible.forEach { selected[it] = false }; adapter.notifyDataSetChanged(); updateCount() }
        fun filterMedia() {
            val query = search.text.toString().trim()
            val folder = folderPaths.getOrNull(folderPicker.selectedItemPosition - 1)
            visible.clear()
            visible.addAll(group.indices.filter {
                val media = group[it].media
                val path = media.uri.path.orEmpty()
                (folder == null || path.substringBeforeLast('/', "") == folder) &&
                    (media.title.contains(query, true) || path.contains(query, true))
            })
            adapter.notifyDataSetChanged()
            selectAll.isEnabled = visible.isNotEmpty()
            clearAll.isEnabled = visible.isNotEmpty()
            updateCount()
        }
        folderPicker.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) { filterMedia() }
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                filterMedia()
            }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { filterMedia() }
            override fun afterTextChanged(s: Editable?) {}
        })
        filterMedia()
        val pickerDialog = AlertDialog.Builder(dialog.context).setTitle("Manage library media")
            .setView(panel).setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val changes = group.indices.filter { selected[it] != original[it] }
                    .associate { group[it].media.uri.toString() to selected[it] }
                if (changes.isNotEmpty()) saveSelection(changes)
                if (fromMovies) other() else home()
            }.create()
        pickerDialog.show()
        pickerDialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    // Count logical episodes rather than duplicate encodes of the same episode.
    private fun logicalEpisodes(series: List<Entry>): List<List<Entry>> =
        series.filter { it.episode != null }.groupBy { it.episode!!.season to it.episode!!.episode }
            .values.sortedWith(compareBy<List<Entry>> { it.first().episode!!.season }
                .thenBy { it.first().episode!!.episode })

    private fun episodeCompleted(versions: List<Entry>): Boolean =
        versions.any { completed(it.media) }

    private fun nextEpisode(series: List<Entry>): Entry? {
        val episodes = logicalEpisodes(series)
        val pending = episodes.filterNot { episodeCompleted(it) }
        val versions = pending.firstOrNull { group -> group.any { unfinished(it.media) } }
            ?: pending.firstOrNull() ?: return null
        return versions.firstOrNull { unfinished(it.media) }
            ?: versions.maxByOrNull { it.media.length }
    }

    private fun seriesProgress(series: List<Entry>): String {
        val episodes = logicalEpisodes(series)
        return "${episodes.count { episodeCompleted(it) }} of ${episodes.size} watched"
    }

    private fun seasons(key: String) {
        val series = shows[key].orEmpty()
        val season = nextEpisode(series)?.episode?.season ?: series.map { it.episode!!.season }.minOrNull() ?: return
        episodes(key, season)
    }

    private fun episodes(key: String, season: Int) {
        val series = shows.getValue(key)
        val numbers = series.map { it.episode!!.season }.distinct().sorted()
        val group = series.filter { it.episode!!.season == season }.sortedBy { it.episode!!.episode }
        if (group.isEmpty()) return
        val show = group.first().episode!!.show
        screen(show, ::allShows,
            group.map { "E${it.episode!!.episode}. ${it.episode.title}" + if (completed(it.media)) " · Watched" else if (unfinished(it.media)) " · ${progress(it.media) / 10}% watched" else "" },
            { playEpisodeQueue(group[it]) },
            { actions(group[it].media) }, media = group.map { it.media })
        val summary = label("${numbers.size} seasons  •  ${seriesProgress(series)}", 14f, Color.LTGRAY).apply {
            setPadding(dp(20), 0, dp(20), dp(8))
        }
        heading.addView(summary, 2)
        val next = nextEpisode(series)
        val resume = next ?: group.first()
        val nextLabel = if (next == null) "Series complete · Rewatch" else if (unfinished(resume.media)) "Resume" else "Up next"
        if (context.resources.configuration.screenHeightDp >= 600) heading.addView(hero(resume.media, show,
            "$nextLabel · S${resume.episode!!.season} E${resume.episode!!.episode}") {
            playEpisodeQueue(resume)
        }, 3, LinearLayout.LayoutParams(-1, dp(156)).apply { setMargins(dp(12), 0, dp(12), dp(8)) })
        val selector = Spinner(dialog.context).apply {
            adapter = ArrayAdapter(dialog.context, android.R.layout.simple_spinner_dropdown_item,
                numbers.map { number -> "Season $number · " + seriesProgress(series.filter { it.episode!!.season == number }) })
            setSelection(numbers.indexOf(season))
            contentDescription = "Select season"
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) {}
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    val selected = numbers.getOrNull(position) ?: return
                    if (selected != season && this@apply.parent != null) episodes(key, selected)
                }
            }
        }
        heading.addView(selector, if (context.resources.configuration.screenHeightDp >= 600) 4 else 3, LinearLayout.LayoutParams(-1, dp(48)).apply {
            setMargins(dp(16), 0, dp(16), dp(8))
        })
    }

    private fun featuredMovie(group: List<Entry>) {
        if (context.resources.configuration.screenHeightDp < 720) return
        val featured = group.firstOrNull { unfinished(it.media) }
            ?: group.filter { it.media.length >= 40 * 60_000L }.maxByOrNull { it.media.length }
            ?: return
        rails.addView(hero(featured.media, movieLabel(featured.media),
            if (unfinished(featured.media)) "Continue watching" else "Featured from your library") {
            dialog.dismiss(); play(featured.media, false, false)
        }, LinearLayout.LayoutParams(-1, dp(180)).apply { setMargins(dp(12), dp(4), dp(12), dp(12)) })
    }

    private fun movieDetails(movie: MediaWrapper, previous: () -> Unit = ::other) {
        val folder = movie.uri.path.orEmpty().substringBeforeLast('/', "")
        val currentName = movieName(movie)
        val related = entries.asSequence().filter { it.episode == null && it.media.uri != movie.uri &&
            !(currentName.year != null && movieName(it.media).key == currentName.key) }
            .sortedWith(compareByDescending<Entry> {
                folder.isNotEmpty() && it.media.uri.path.orEmpty().substringBeforeLast('/', "") == folder
            }.thenBy { it.media.title.lowercase(Locale.ROOT) }).take(12).toList()
        screen(movieLabel(movie), previous, related.map { movieLabel(it.media) },
            { movieDetails(related[it].media, previous) }, { actions(related[it].media) },
            posters = true, media = related.map { it.media })
        // Details are not a search page; reserve the grid for related local titles.
        for (i in heading.childCount - 1 downTo 0) {
            val child = heading.getChildAt(i)
            if (child is EditText || (related.isEmpty() && i >= 2)) heading.removeViewAt(i)
        }
        val minutes = movie.length.coerceAtLeast(0L) / 60_000
        val duration = if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m"
        val subtitle = listOfNotNull(if (movie.length > 0) duration else null,
            if (unfinished(movie)) "${progress(movie) / 10}% watched" else null, "Local video").joinToString("  •  ")
        fun launch(fromStart: Boolean, audio: Boolean) {
            dialog.dismiss()
            play(movie, fromStart, audio)
        }
        val panel = LinearLayout(dialog.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(8))
            addView(hero(movie, movieLabel(movie), subtitle) { launch(false, false) },
                LinearLayout.LayoutParams(-1, dp(if (context.resources.configuration.screenHeightDp >= 700) 220 else 120)))
            if (unfinished(movie)) addView(ProgressBar(dialog.context, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progress = this@LocalLibraryBrowser.progress(movie)
                progressTintList = android.content.res.ColorStateList.valueOf(Color.rgb(255,156,64))
                contentDescription = "${progress / 10}% watched"
            }, LinearLayout.LayoutParams(-1, dp(8)))
            addView(LinearLayout(dialog.context).apply {
                addView(pill("Restart", false) { launch(true, false) }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(6) })
                addView(pill("Audio", false) { launch(false, true) }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(6) })
                addView(pill("More", false) { actions(movie) }, LinearLayout.LayoutParams(0, dp(44), 1f))
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            addView(LinearLayout(dialog.context).apply {
                val uri = movie.uri.toString()
                fun savedButton(key: String, on: String, off: String): TextView {
                    val button = pill(if (uri in savedUris(key)) on else off, uri in savedUris(key)) {}
                    button.setOnClickListener {
                        val selected = toggleSaved(key, movie)
                        button.text = if (selected) on else off
                        button.isSelected = selected
                        button.background = surface(if (selected) Color.rgb(255,156,64) else Color.rgb(29,31,40), 24)
                        button.setTextColor(if (selected) Color.rgb(12,13,18) else Color.WHITE)
                    }
                    return button
                }
                addView(savedButton("favorites", "♥ Favorited", "♡ Favorite"), LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(6) })
                addView(savedButton("watchlist", "✓ Watchlisted", "＋ Watchlist"), LinearLayout.LayoutParams(0, dp(40), 1f))
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            if (related.isNotEmpty()) addView(label("More from your library", 18f).apply {
                setTypeface(null, Typeface.BOLD); setPadding(0, dp(12), 0, dp(4))
            })
        }
        // One scrolling detail page avoids fixed controls consuming the entire viewport.
        list.adapter = null
        list.visibility = View.GONE
        rails.layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        val body = LinearLayout(dialog.context).apply { orientation = LinearLayout.VERTICAL }
        body.addView(panel)
        related.forEach { entry ->
            val holder = MediaCard(false, true)
            holder.title.text = movieLabel(entry.media)
            holder.duration.text = "${entry.media.length.coerceAtLeast(0L) / 60_000}m"
            holder.progressBar.visibility = if (unfinished(entry.media)) View.VISIBLE else View.GONE
            holder.progressBar.progress = progress(entry.media)
            holder.bindBadge(movieName(entry.media).quality)
            loadArtwork(entry.media, holder.image, holder.fallback)
            holder.outer.setOnClickListener { movieDetails(entry.media, previous) }
            holder.optionsButton.setOnClickListener { actions(entry.media) }
            body.addView(holder.outer, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), 0, dp(12), 0) })
        }
        rails.addView(ScrollView(dialog.context).apply { addView(body); isFillViewport = true }, LinearLayout.LayoutParams(-1, -1))
        rememberScreen = null
    }

    private fun other() {
        val groups = filteredMovies(movieFilter, movieSort)
        val group = groups.map { it.first() }
        screen("Movies & videos", ::home, groups.map { versions ->
            movieLabel(versions.first().media) + if (versions.size > 1) " · ${versions.size} versions" else ""
        }, { versions(groups[it], ::other) }, { index ->
            if (groups[index].size > 1) versions(groups[index], ::other) else actions(group[index].media)
        },
            posters = true, media = group.map { it.media })
        navigation(true)
        val controls = LinearLayout(dialog.context).apply {
            setPadding(dp(12), dp(4), dp(12), dp(4))
            addView(pill(movieFilter.caption + " ▾", movieFilter != MovieFilter.ALL) {
                val choices = MovieFilter.values()
                AlertDialog.Builder(dialog.context).setTitle("Filter movies")
                    .setSingleChoiceItems(choices.map { it.caption }.toTypedArray(), choices.indexOf(movieFilter)) { picker, index ->
                        picker.dismiss()
                        movieFilter = choices[index]
                        other()
                    }.setNegativeButton("Cancel", null).show()
            }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(8) })
            addView(pill(movieSort.caption + " ▾", movieSort != MovieSort.TITLE) {
                val choices = MovieSort.values()
                AlertDialog.Builder(dialog.context).setTitle("Sort movies")
                    .setSingleChoiceItems(choices.map { it.caption }.toTypedArray(), choices.indexOf(movieSort)) { picker, index ->
                        picker.dismiss()
                        movieSort = choices[index]
                        other()
                    }.setNegativeButton("Cancel", null).show()
            }, LinearLayout.LayoutParams(0, dp(44), 1f))
        }
        heading.addView(controls, 3)
        heading.addView(label("${groups.size} titles", 13f, Color.LTGRAY).apply {
            setPadding(dp(16), dp(4), dp(16), dp(4))
        }, 4)
        if (movieFilter == MovieFilter.ALL && movieSort == MovieSort.TITLE) featuredMovie(group)
        if (excludedEntries.isNotEmpty()) heading.addView(pill("Other local videos (${excludedEntries.size})", false) { excluded() })
    }

    private fun excluded() {
        val group = excludedEntries.sortedBy { it.media.title.lowercase(Locale.ROOT) }
        screen("Other local videos", ::other, group.map { it.media.title },
            { dialog.dismiss(); play(group[it].media, false, false) }, { actions(group[it].media) },
            media = group.map { it.media })
    }

    private fun classify(media: MediaWrapper) {
        val entry = allEntries.firstOrNull { it.media.uri == media.uri } ?: return
        val key = "kind:" + media.uri.toString()
        val choices = listOf("Automatic classification", "Movie", "Other local video", "TV episode (edit details)")
        AlertDialog.Builder(context).setTitle("Classify video")
            .setItems(choices.toTypedArray()) { _, index ->
                if (index == 3) {
                    editEpisode(entry)
                    return@setItems
                }
                val uri = media.uri.toString()
                val editor = libraryPreferences.edit()
                    .remove("show:" + uri).remove("season:" + uri)
                    .remove("episode:" + uri).remove("title:" + uri)
                if (index == 1) editor.putString(key, "movie") else editor.remove(key)
                editor.apply()
                cachedIndex = null
                if (index == 0) {
                    val uri = media.uri.toString()
                    included = included - uri
                    excluded = excluded - uri
                    libraryPreferences.edit().putStringSet("included_uris", included)
                        .putStringSet("excluded_uris", excluded).apply()
                } else saveSelection(mapOf(media.uri.toString() to (index != 2)))
                if (index == 2) excluded() else if (index == 1) other() else home()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun editEpisode(entry: Entry) {
        val current = effectiveEpisode(entry) ?: entry.episode
        val panel = LinearLayout(dialog.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        fun field(caption: String, value: String, numeric: Boolean = false): EditText {
            panel.addView(TextView(dialog.context).apply { text = caption })
            return EditText(dialog.context).apply {
                setSingleLine(true)
                if (numeric) inputType = android.text.InputType.TYPE_CLASS_NUMBER
                filters = arrayOf(android.text.InputFilter.LengthFilter(if (numeric) 3 else 200))
                setText(value)
                contentDescription = caption
                panel.addView(this)
            }
        }
        val show = field("Series name", current?.show.orEmpty())
        val season = field("Season (0 for specials)", current?.season?.toString() ?: "1", true)
        val number = field("Episode number", current?.episode?.toString().orEmpty(), true)
        val title = field("Episode title (optional)", current?.title.orEmpty())
        val scroll = ScrollView(dialog.context).apply { addView(panel) }
        val editorDialog = AlertDialog.Builder(dialog.context).setTitle("Edit TV episode")
            .setView(scroll).setNegativeButton("Cancel", null)
            .setPositiveButton("Save", null).create()
        editorDialog.setOnShowListener {
            editorDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = show.text.toString().trim()
                val seasonValue = season.text.toString().toIntOrNull()
                val episodeValue = number.text.toString().toIntOrNull()
                if (name.isEmpty()) { show.error = "Enter a series name"; return@setOnClickListener }
                if (seasonValue == null || seasonValue !in 0..999) {
                    season.error = "Enter 0–999"; return@setOnClickListener
                }
                if (episodeValue == null || episodeValue !in 1..999) {
                    number.error = "Enter 1–999"; return@setOnClickListener
                }
                val uri = entry.media.uri.toString()
                val nextIncluded = included + uri
                val nextExcluded = excluded - uri
                libraryPreferences.edit().putString("kind:" + uri, "episode")
                    .putString("show:" + uri, name).putInt("season:" + uri, seasonValue)
                    .putInt("episode:" + uri, episodeValue)
                    .putString("title:" + uri, title.text.toString().trim())
                    .putStringSet("included_uris", nextIncluded)
                    .putStringSet("excluded_uris", nextExcluded).apply()
                included = nextIncluded
                excluded = nextExcluded
                cachedIndex = null
                editorDialog.dismiss()
                episodes(name.lowercase(Locale.ROOT), seasonValue)
            }
        }
        editorDialog.show()
    }

    private fun actions(media: MediaWrapper) {
        val uri = media.uri.toString()
        AlertDialog.Builder(context).setTitle(media.title)
            .setItems(arrayOf("Play", "Play from start", "Play as audio", "Play from start as audio", "Classify video",
                if (uri in savedUris("favorites")) "Remove favorite" else "Add favorite",
                if (uri in savedUris("watchlist")) "Remove from watchlist" else "Add to watchlist",
                "Viewing status",
                if (uri in savedUris("hidden_resume")) "Show in Continue Watching" else "Hide from Continue Watching")) { _, index ->
                if (index == 7) { editViewingStatus(media); return@setItems }
                if (index == 8) {
                    toggleSaved("hidden_resume", media)
                    home()
                    return@setItems
                }
                if (index in 5..6) {
                    val added = toggleSaved(if (index == 5) "favorites" else "watchlist", media)
                    Toast.makeText(context, if (added) "Added to collection" else "Removed from collection", Toast.LENGTH_SHORT).show()
                    return@setItems
                }
                if (index == 4) {
                    classify(media)
                    return@setItems
                }
                dialog.dismiss()
                play(media, index == 1 || index == 3, index == 2 || index == 3)
            }.setNegativeButton("Cancel", null).show()
    }
}
