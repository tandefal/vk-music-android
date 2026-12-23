package local.vkprototype.modules

import java.util.Locale

/** The words of a track by line; lines of synced lyrics carry the time they start at. */
internal data class Lyrics(val lines: List<Line>) {
    data class Line(val text: String, val startMs: Long? = null)

    val synced: Boolean get() = lines.any { it.startMs != null }

    /** The line sung at [positionMs]: the last one that has started, or -1 before the first and without times. */
    fun lineAt(positionMs: Long): Int = lines.indexOfLast { it.startMs != null && it.startMs <= positionMs }

    /** The line to read after line [index]: the next one with words, as a pause in the singing has none. After the last words it is the line below. */
    fun nextAfter(index: Int): Int =
        (index + 1..lines.lastIndex).firstOrNull { lines[it].text.any(Char::isLetterOrDigit) } ?: (index + 1)

    /** The form [storedLyrics] reads: LRC with times, the bare lines without. */
    fun toText(): String = lines.joinToString("\n") { line ->
        line.startMs?.let { String.format(Locale.ROOT, "[%02d:%02d.%03d]", it / 60_000, it / 1_000 % 60, it % 1_000) }.orEmpty() + line.text
    }
}

internal fun storedLyrics(text: String): Lyrics? = lrcLyrics(text) ?: plainLyrics(text)

/** Plain words as they come, without the blank lines around them; null when nothing is left. */
internal fun plainLyrics(text: String): Lyrics? =
    text.trim().takeIf(String::isNotEmpty)?.let { words -> Lyrics(words.lines().map { Lyrics.Line(it.trim()) }) }

private val lrcTime = Regex("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?]")

/** Lyrics in the LRC format: "[mm:ss.xx]words", a line sung more than once has several times. */
internal fun lrcLyrics(text: String): Lyrics? {
    val lines = text.lines().flatMap { line ->
        var rest = line.trim()
        val times = mutableListOf<Long>()
        while (true) {
            val time = lrcTime.matchAt(rest, 0) ?: break
            val (minutes, seconds, part) = time.destructured
            times += minutes.toLong() * 60_000 + seconds.toLong() * 1_000 + part.padEnd(3, '0').toLong()
            rest = rest.substring(time.value.length)
        }
        times.map { Lyrics.Line(rest.trim(), it) }
    }.sortedBy { it.startMs }
    return if (lines.any { it.text.isNotEmpty() }) Lyrics(lines) else null
}
