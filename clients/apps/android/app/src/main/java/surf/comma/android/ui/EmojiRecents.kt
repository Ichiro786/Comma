package surf.comma.android.ui

import android.content.Context
import android.icu.lang.UCharacter
import android.icu.lang.UProperty
import android.icu.text.BreakIterator

/** The emoji this phone's owner uses, the most used first, and the skin tone they chose last. Kept on this device only. */
object EmojiRecents {
    private const val PREFS = "emoji"
    private const val USED = "used"
    private const val TONE = "tone"
    private const val KEPT = 40

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** At most [limit], by how often each was used and then by how lately. */
    fun of(context: Context, limit: Int): List<String> = ranked(read(context)).take(limit)

    fun used(context: Context, emoji: String) =
        prefs(context).edit().putString(USED, write(counted(read(context), emoji))).apply()

    /** 0 for the plain yellow, 1 to 5 from the lightest tone to the darkest. */
    fun tone(context: Context): Int = prefs(context).getInt(TONE, 0).coerceIn(0, EmojiTones.COUNT)

    fun setTone(context: Context, tone: Int) = prefs(context).edit().putInt(TONE, tone).apply()

    private fun read(context: Context): List<Pair<String, Int>> = prefs(context).getString(USED, null).orEmpty().lines().mapNotNull { line ->
        val (emoji, count) = line.split('\t').takeIf { it.size == 2 } ?: return@mapNotNull null
        count.toIntOrNull()?.let { emoji to it }
    }

    private fun write(entries: List<Pair<String, Int>>) = entries.joinToString("\n") { "${it.first}\t${it.second}" }

    /** [entries], latest first, with [emoji] used once more. */
    internal fun counted(entries: List<Pair<String, Int>>, emoji: String): List<Pair<String, Int>> =
        (listOf(emoji to (entries.firstOrNull { it.first == emoji }?.second ?: 0) + 1) + entries.filter { it.first != emoji }).take(KEPT)

    // A stable sort: of two used as often, the later stays first.
    internal fun ranked(entries: List<Pair<String, Int>>): List<String> = entries.sortedByDescending { it.second }.map { it.first }
}

/** The skin tones of an emoji of a person or a hand. */
object EmojiTones {
    const val COUNT = 5
    private const val FIRST = 0x1F3FB
    private const val PICTURE_STYLE = 0xFE0F

    /** Whether [emoji] is one picture that takes a tone; a family of several people takes none. */
    fun has(emoji: String): Boolean =
        emoji.codePoints().toArray().count { UCharacter.hasBinaryProperty(it, UProperty.EMOJI_MODIFIER_BASE) } in 1..2

    /** [emoji] in [tone], or as it is when it takes none or [tone] is 0. */
    fun apply(emoji: String, tone: Int): String {
        if (tone !in 1..COUNT || !has(emoji)) return emoji
        val out = StringBuilder()
        var toned = false
        for (point in emoji.codePoints().toArray()) {
            // The tone takes the place of the mark that asks for a picture.
            if (toned && point == PICTURE_STYLE) { toned = false; continue }
            out.appendCodePoint(point)
            toned = UCharacter.hasBinaryProperty(point, UProperty.EMOJI_MODIFIER_BASE)
            if (toned) out.appendCodePoint(FIRST + tone - 1)
        }
        return out.toString()
    }

    /** [emoji] in every tone, the plain one first; [drawable] leaves out what the phone's font would show in pieces. */
    fun of(emoji: String, drawable: (String) -> Boolean): List<String> =
        if (!has(emoji)) emptyList()
        else (0..COUNT).map { apply(emoji, it) }.filter { it == emoji || (single(it) && drawable(it)) }.takeIf { it.size > 1 }.orEmpty()

    private fun single(text: String): Boolean = BreakIterator.getCharacterInstance().run { setText(text); first(); next() == text.length }
}
