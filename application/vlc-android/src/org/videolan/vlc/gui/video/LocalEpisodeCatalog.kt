package org.videolan.vlc.gui.video

import java.util.Locale

/** Local-only catalog. Unrecognized names remain available in Files. */
internal object LocalEpisodeCatalog {
    data class Episode(val show: String, val season: Int, val episode: Int, val title: String)
    private val standard = Regex("""(?i)^(.*?)\bs(\d{1,3})[ ._-]*e(\d{1,3})\b[ ._-]*(.*)$""")
    private val compact = Regex("""^(\d{3,5})[ ._-]+(.+)$""")
    private val seasonFolder = Regex("""(?i)^(?:season|series|s)[ ._-]*(\d{1,3})$""")
    private val numbered = Regex("""^(\d{1,3})[ ._-]+(.+)$""")
    private val extension = Regex("""(?i)\.(?:mkv|mp4|avi|mov|webm|m4v|ts|wmv|mpg|mpeg)$""")
    private fun clean(value: String) = value.replace('_', ' ').trim(' ', '.', '-')
    fun parse(filename: String, parent: String, grandparent: String): Episode? {
        val name = filename.replace(extension, "")
        val folderSeason = seasonFolder.matchEntire(parent)?.groupValues?.get(1)?.toIntOrNull()
        val folderShow = clean(if (folderSeason != null) grandparent else parent)
        standard.matchEntire(name)?.let {
            val show = clean(it.groupValues[1]).ifEmpty { folderShow }
            val season = it.groupValues[2].toInt()
            val episode = it.groupValues[3].toInt()
            if (show.isNotBlank() && episode > 0)
                return Episode(show, season, episode, clean(it.groupValues[4]).ifEmpty { "Episode $episode" })
        }
        if (folderShow.isBlank() || folderShow.lowercase(Locale.ROOT) in setOf("download", "downloads", "movies", "videos", "dcim")) return null
        if (folderSeason != null) numbered.matchEntire(name)?.let {
            val episode = it.groupValues[1].toInt()
            if (episode > 0) return Episode(folderShow, folderSeason, episode, clean(it.groupValues[2]))
        }
        compact.matchEntire(name)?.let {
            val digits = it.groupValues[1]
            val season = digits.dropLast(2).toInt()
            val episode = digits.takeLast(2).toInt()
            if (season in 1..99 && episode > 0 && (folderSeason == null || folderSeason == season))
                return Episode(folderShow, season, episode, clean(it.groupValues[2]))
        }
        return null
    }
}
