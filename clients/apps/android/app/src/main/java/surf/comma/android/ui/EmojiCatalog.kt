package surf.comma.android.ui

import android.content.Context
import android.graphics.Paint
import kotlinx.coroutines.withContext

/** One emoji of the picker: its name in the app's language and the words it is found by, in English and Chinese. */
class Emoji(val text: String, val chinese: String, val english: String, private val words: String) {
    fun matches(query: List<String>): Boolean = query.all { it in words }
}

/** The emoji this phone can draw, in the Unicode order, by group. Read once per process, off the main thread. */
class EmojiCatalog(val groups: List<List<Emoji>>) {
    private val byText by lazy { groups.flatten().associateBy { it.text } }

    /** The emoji written [text], for one kept from an earlier use; null when this phone has it no longer. */
    fun of(text: String): Emoji? = byText[text]

    /** Every emoji all the words of [query] describe. */
    fun search(query: String): List<Emoji> {
        val words = query.trim().lowercase().split(WHITESPACE).filter(String::isNotEmpty)
        return if (words.isEmpty()) emptyList() else groups.flatMap { group -> group.filter { it.matches(words) } }
    }

    companion object {
        private val WHITESPACE = Regex("\\s+")
        @Volatile private var loaded: EmojiCatalog? = null

        suspend fun load(context: Context): EmojiCatalog = loaded ?: withContext(Background.compute) {
            val paint = Paint()
            context.applicationContext.assets.open("emoji/emoji.tsv").bufferedReader().useLines { parse(it, paint::hasGlyph) }
                .also { loaded = it }
        }

        /** Lines of `emoji, Chinese name, English name, words`, tab separated, each group under a `#` line. */
        internal fun parse(lines: Sequence<String>, drawable: (String) -> Boolean): EmojiCatalog {
            val groups = ArrayList<ArrayList<Emoji>>()
            for (line in lines) {
                if (line.length <= 2 && line.startsWith("#")) { groups += ArrayList<Emoji>(); continue }
                val fields = line.split('\t')
                // One the phone's font is too old for would show as a box.
                if (fields.size == 4 && drawable(fields[0])) groups.last() += Emoji(fields[0], fields[1], fields[2], fields[3])
            }
            return EmojiCatalog(groups.filter { it.isNotEmpty() })
        }
    }
}
