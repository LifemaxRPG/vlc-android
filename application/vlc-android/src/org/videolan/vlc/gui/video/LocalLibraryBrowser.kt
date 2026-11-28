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
    private val entries = videos.map { media ->
        val parts = media.uri.path.orEmpty().split('/').filter { it.isNotBlank() }
        Entry(media, LocalEpisodeCatalog.parse(parts.lastOrNull() ?: media.title,
            parts.getOrNull(parts.size - 2).orEmpty(), parts.getOrNull(parts.size - 3).orEmpty()))
    }
    private val shows = entries.filter { it.episode != null }.groupBy { it.episode!!.show.lowercase(Locale.ROOT) }
    private val dialog = Dialog(context, android.R.style.Theme_Material_NoActionBar)
    private val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(18,18,22)) }
    private val heading = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val list = ListView(dialog.context).apply { divider = null; dividerHeight = 0; setPadding(dp(12), 0, dp(12), dp(12)); clipToPadding = false }
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density + .5f).toInt()
    private fun surface(color: Int, radius: Int = 12) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun label(value: String, size: Float, color: Int = Color.WHITE) = TextView(dialog.context).apply {
        text = value; textSize = size; setTextColor(color); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
    }
    private var back: (() -> Unit)? = null

    fun show() {
        root.addView(heading)
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        dialog.setContentView(root)
        dialog.setOnKeyListener { _, key, event ->
            if (key == android.view.KeyEvent.KEYCODE_BACK && event.action == android.view.KeyEvent.ACTION_UP && back != null) {
                back?.invoke(); true
            } else false
        }
        home()
        dialog.show()
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun screen(title: String, previous: (() -> Unit)?, labels: List<String>, select: (Int) -> Unit, options: ((Int) -> Unit)? = null) {
        back = previous
        heading.removeAllViews()
        val toolbar = LinearLayout(dialog.context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            addView(Button(dialog.context).apply {
                text = if (previous == null) "Close" else "Back"
                setOnClickListener { if (previous == null) dialog.dismiss() else previous() }
            })
            addView(label("  VLC LIBRARY", 14f, Color.rgb(255,156,64)))
        }
        heading.addView(toolbar)
        heading.addView(label(title, 30f).apply {
            setTypeface(null, Typeface.BOLD); setPadding(dp(20), dp(12), dp(20), dp(12))
        })
        val visible = labels.indices.toMutableList()
        val adapter = object : BaseAdapter() {
            override fun getCount() = visible.size
            override fun getItem(position: Int) = labels[visible[position]]
            override fun getItemId(position: Int) = visible[position].toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val outer = LinearLayout(dialog.context).apply { setPadding(0, dp(4), 0, dp(4)) }
                val card = LinearLayout(dialog.context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    background = surface(Color.rgb(35,35,43))
                    setPadding(dp(14), dp(14), dp(14), dp(14))
                }
                val symbol = if (options != null) "▶" else "›"
                card.addView(label(symbol, 24f, Color.rgb(255,156,64)).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(dp(48), dp(52)))
                card.addView(label(getItem(position), 17f).apply { setTypeface(null, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
                if (options != null) card.addView(label("⋮", 24f).apply {
                    gravity = Gravity.CENTER
                    contentDescription = "Playback options"
                    setOnClickListener { options.invoke(visible[position]) }
                }, LinearLayout.LayoutParams(dp(40), dp(48)))
                outer.addView(card, LinearLayout.LayoutParams(-1, -2))
                return outer
            }
        }
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ -> select(visible[position]) }
        list.setOnItemLongClickListener { _, _, position, _ -> if (options != null) { options(visible[position]); true } else false }
        if (labels.size > 5) heading.addView(EditText(dialog.context).apply {
            hint = "Search this page"; setSingleLine(true); textSize = 16f
            setPadding(dp(20), dp(8), dp(20), dp(8))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    visible.clear()
                    visible.addAll(labels.indices.filter { labels[it].contains(s?.toString().orEmpty(), ignoreCase = true) })
                    adapter.notifyDataSetChanged()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        })
        if (labels.isEmpty()) heading.addView(label("No videos found", 16f, Color.LTGRAY))
    }

    private fun home() {
        val keys = shows.keys.sorted()
        screen("Your library", null, keys.map { key ->
            val group = shows.getValue(key)
            "${group.first().episode!!.show}  ·  ${group.map { it.episode!!.season }.distinct().size} seasons"
        } + "Other videos", { position ->
            if (position == keys.size) other() else seasons(keys[position])
        })
    }

    private fun seasons(key: String) {
        val group = shows.getValue(key)
        val seasons = group.groupBy { it.episode!!.season }.toSortedMap()
        val numbers = seasons.keys.toList()
        screen(group.first().episode!!.show, ::home, numbers.map { "Season $it  ·  ${seasons.getValue(it).size} episodes" }, { position ->
            episodes(key, numbers[position])
        })
    }

    private fun episodes(key: String, season: Int) {
        val group = shows.getValue(key).filter { it.episode!!.season == season }.sortedBy { it.episode!!.episode }
        screen("${group.first().episode!!.show} — Season $season", { seasons(key) },
            group.map { "${it.episode!!.episode}. ${it.episode.title}" },
            { actions(group[it].media) }, { actions(group[it].media) })
    }

    private fun other() {
        val group = entries.filter { it.episode == null }.sortedBy { it.media.title.lowercase(Locale.ROOT) }
        screen("Other videos", ::home, group.map { it.media.title }, { actions(group[it].media) }, { actions(group[it].media) })
    }

    private fun actions(media: MediaWrapper) {
        AlertDialog.Builder(context).setTitle(media.title)
            .setItems(arrayOf("Play", "Play from start", "Play as audio", "Play from start as audio")) { _, index ->
                dialog.dismiss()
                play(media, index == 1 || index == 3, index == 2 || index == 3)
            }.setNegativeButton("Cancel", null).show()
    }
}
