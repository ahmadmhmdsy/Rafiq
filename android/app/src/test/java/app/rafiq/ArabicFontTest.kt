package app.rafiq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

/**
 * Reads the font files themselves. A font without Arabic letters still "works", because Android
 * quietly borrows them from whatever font the phone has.
 */
class ArabicFontTest {

    private val textFonts: List<ByteBuffer> = File("src/main/res/font")
        .listFiles { file -> file.extension == "ttf" && file.nameWithoutExtension != "jetbrains_mono" }
        .orEmpty()
        .sortedBy { it.name }
        .map { ByteBuffer.wrap(it.readBytes()) }

    @Test
    fun `every text font holds the Arabic letters, marks, digits and basic Latin`() {
        assertTrue("no text font found", textFonts.isNotEmpty())
        val needed = (0x0621..0x064A) + // letters
            (0x064B..0x0652) + // marks
            (0x0660..0x0669) + // Arabic digits
            listOf(0x060C, 0x061B, 0x061F) + // comma, semicolon, question mark
            (0x20..0x7E)
        for (font in textFonts) {
            val held = font.codePoints()
            assertEquals(
                "missing characters",
                emptyList<String>(),
                needed.filterNot { it in held }.map { "U+%04X".format(it) },
            )
        }
    }

    @Test
    fun `the text font comes in Regular, Medium, SemiBold and Bold`() {
        val weights = textFonts.map { it.getShort(it.table("OS/2") + 4).toInt() }.sorted()
        assertEquals(listOf(400, 500, 600, 700), weights)
    }

    private fun ByteBuffer.unsignedShort(at: Int): Int = getShort(at).toInt() and 0xFFFF

    private fun ByteBuffer.table(tag: String): Int {
        for (index in 0 until unsignedShort(4)) {
            val entry = 12 + index * 16
            val name = String(ByteArray(4) { get(entry + it) }, Charsets.US_ASCII)
            if (name == tag) return getInt(entry + 8)
        }
        error("no $tag table")
    }

    /** The characters that map to a real glyph, from the font's format 4 (basic plane) table. */
    private fun ByteBuffer.codePoints(): Set<Int> {
        val cmap = table("cmap")
        val sub = (0 until unsignedShort(cmap + 2))
            .map { cmap + getInt(cmap + 4 + it * 8 + 4) }
            .first { unsignedShort(it) == 4 }
        val segX2 = unsignedShort(sub + 6)
        val ends = sub + 14
        val starts = ends + segX2 + 2
        val deltas = starts + segX2
        val offsets = deltas + segX2
        val held = mutableSetOf<Int>()
        for (seg in 0 until segX2 step 2) {
            val start = unsignedShort(starts + seg)
            val rangeOffset = unsignedShort(offsets + seg)
            for (code in start..unsignedShort(ends + seg)) {
                if (code == 0xFFFF) continue
                val raw = if (rangeOffset == 0) {
                    code
                } else {
                    unsignedShort(offsets + seg + rangeOffset + (code - start) * 2)
                }
                val glyph = if (raw == 0 && rangeOffset != 0) 0 else (raw + getShort(deltas + seg)) and 0xFFFF
                if (glyph != 0) held.add(code)
            }
        }
        return held
    }
}
