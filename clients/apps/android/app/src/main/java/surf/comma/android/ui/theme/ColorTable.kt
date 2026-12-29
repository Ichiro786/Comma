package surf.comma.android.ui.theme

import android.content.res.loader.ResourcesProvider
import android.os.ParcelFileDescriptor
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The app's colours given again at run time, as a compiled resource table that a `ResourcesLoader` lays over the
 * app's own: every reader of a colour (code, XML drawables, themes) then gets the new one. The platform's own dynamic
 * colour does the same with overlays, for the system's colours only.
 *
 * [light] and [night] map colour resource ids of this app to colours. Each is written for the newest API level, which
 * makes it the better match than the app's own value for the same mode.
 */
internal object ColorTable {
    /** The table by way of a file in [directory], which is needed only until it is open. */
    fun provider(directory: File, light: Map<Int, Int>, night: Map<Int, Int>): ResourcesProvider {
        val file = File.createTempFile("colors", ".arsc", directory)
        try {
            file.writeBytes(bytes(light, night))
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { ResourcesProvider.loadFromTable(it, null) }
        } finally {
            file.delete()
        }
    }

    fun bytes(light: Map<Int, Int>, night: Map<Int, Int>): ByteArray {
        val ids = (light.keys + night.keys).sorted()
        val type = ids.first() ushr 16 and 0xFF
        val packageId = ids.first() ushr 24
        require(ids.all { it ushr 16 == ids.first() ushr 16 }) { "Not all colours of one package" }
        val count = (ids.last() and 0xFFFF) + 1
        // A type's name is found by its id, so the names before it have to be there.
        val types = strings((1..type).map { if (it == type) "color" else "t$it" })
        val keys = strings(ids.map { "c%x".format(it) })
        val spec = chunk(TYPE_SPEC, 16, count * 4) {
            put(type.toByte()).put(0).putShort(0).putInt(count)
            val changes = IntArray(count)
            ids.forEach { changes[it and 0xFFFF] = CHANGES_WITH_NIGHT }
            changes.forEach(::putInt)
        }
        val body = listOf(types, keys, spec, type(type, count, ids, light, NOT_SAID), type(type, count, ids, night, NIGHT_YES))
        val pack = chunk(PACKAGE, PACKAGE_HEADER, body.sumOf { it.size }) {
            putInt(packageId)
            position(position() + 256)
            putInt(PACKAGE_HEADER).putInt(type).putInt(PACKAGE_HEADER + types.size).putInt(ids.size).putInt(0)
            body.forEach(::put)
        }
        val values = strings(emptyList())
        return chunk(TABLE, 12, values.size + pack.size) { putInt(1).put(values).put(pack) }
    }

    private fun type(id: Int, count: Int, ids: List<Int>, colors: Map<Int, Int>, mode: Int): ByteArray {
        val held = ids.filter { it in colors }
        val header = 20 + CONFIG
        return chunk(TYPE, header, count * 4 + held.size * 16) {
            put(id.toByte()).put(0).putShort(0).putInt(count).putInt(header + count * 4)
            val config = position()
            putInt(CONFIG)
            put(config + 24, (NEWEST and 0xFF).toByte())
            put(config + 29, mode.toByte())
            position(config + CONFIG)
            val at = IntArray(count) { NONE }
            held.forEachIndexed { index, color -> at[color and 0xFFFF] = index * 16 }
            at.forEach(::putInt)
            held.forEach { color ->
                putShort(8).putShort(0).putInt(ids.indexOf(color))
                putShort(8).put(0).put(COLOR).putInt(colors.getValue(color))
            }
        }
    }

    /** A UTF-8 string pool: each string's length twice, its bytes and a zero. */
    private fun strings(all: List<String>): ByteArray {
        val offsets = IntArray(all.size)
        var length = 0
        all.forEachIndexed { index, text -> offsets[index] = length; length += text.length + 3 }
        val padded = (length + 3) / 4 * 4
        val start = 28 + all.size * 4
        return chunk(STRINGS, 28, all.size * 4 + padded) {
            putInt(all.size).putInt(0).putInt(UTF8).putInt(if (all.isEmpty()) 0 else start).putInt(0)
            offsets.forEach(::putInt)
            all.forEach { put(it.length.toByte()).put(it.length.toByte()).put(it.toByteArray(Charsets.US_ASCII)).put(0) }
        }
    }

    private fun chunk(type: Int, header: Int, body: Int, fill: ByteBuffer.() -> Unit): ByteArray =
        ByteBuffer.allocate(header + body).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(type.toShort()).putShort(header.toShort()).putInt(header + body)
            fill()
        }.array()

    private const val STRINGS = 0x0001
    private const val TABLE = 0x0002
    private const val PACKAGE = 0x0200
    private const val TYPE = 0x0201
    private const val TYPE_SPEC = 0x0202
    private const val PACKAGE_HEADER = 288
    private const val CONFIG = 64
    private const val UTF8 = 0x100
    private const val CHANGES_WITH_NIGHT = 0x0200
    private const val NOT_SAID = 0
    private const val NIGHT_YES = 0x20
    /** The lowest API level this app runs on, so the entry always applies. */
    private const val NEWEST = 35
    private const val NONE = -1
    private const val COLOR: Byte = 0x1C
}
