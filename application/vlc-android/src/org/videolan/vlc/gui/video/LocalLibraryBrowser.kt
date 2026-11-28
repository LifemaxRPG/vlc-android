package org.videolan.vlc.gui.video

import android.app.Dialog
import android.content.Context
import android.graphics.Color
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
    private val list = ListView(context).apply { dividerHeight = 1 }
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
        heading.addView(Button(context).apply { text = if (previous == null) "Close library" else "Back"; setOnClickListener { if (previous == null) dialog.dismiss() else previous() } })
        heading.addView(TextView(context).apply { text = title; textSize = 28f; setTextColor(Color.WHITE); setPadding(24,24,24,24) })
        list.adapter = ArrayAdapter(dialog.context, android.R.layout.simple_list_item_1, labels)
        list.setOnItemClickListener { _, _, position, _ -> select(position) }
        list.setOnItemLongClickListener { _, _, position, _ -> if (options != null) { options(position); true } else false }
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
