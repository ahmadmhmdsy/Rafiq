package app.rafiq

import app.rafiq.ui.diff.DiffLineKind
import app.rafiq.ui.diff.UnifiedDiffParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedDiffParserTest {

    @Test
    fun `parses hunks and assigns old and new line numbers`() {
        val patch = """
            diff --git a/src/App.kt b/src/App.kt
            index 1234567..89abcdef 100644
            --- a/src/App.kt
            +++ b/src/App.kt
            @@ -10,4 +10,5 @@ fun greet() {
             val a = 1
            -val b = 2
            +val b = 3
            +val c = 4
             return
            @@ -30 +31 @@ fun tail() {
            -old()
            +new()
        """.trimIndent()

        val parsed = UnifiedDiffParser.parse(patch)
        assertFalse(parsed.isEmpty)
        assertFalse(parsed.isBinary)
        assertEquals(2, parsed.hunks.size)

        val h1 = parsed.hunks[0]
        assertEquals(10, h1.oldStart)
        assertEquals(4, h1.oldCount)
        assertEquals(10, h1.newStart)
        assertEquals(5, h1.newCount)
        assertEquals(5, h1.lines.size)

        // Line 0: context
        assertEquals(DiffLineKind.CONTEXT, h1.lines[0].kind)
        assertEquals(10, h1.lines[0].oldLineNumber)
        assertEquals(10, h1.lines[0].newLineNumber)
        assertEquals("val a = 1", h1.lines[0].content)

        // Line 1: deletion
        assertEquals(DiffLineKind.DELETION, h1.lines[1].kind)
        assertEquals(11, h1.lines[1].oldLineNumber)
        assertNull(h1.lines[1].newLineNumber)

        // Line 2 & 3: additions
        assertEquals(DiffLineKind.ADDITION, h1.lines[2].kind)
        assertNull(h1.lines[2].oldLineNumber)
        assertEquals(11, h1.lines[2].newLineNumber)

        assertEquals(DiffLineKind.ADDITION, h1.lines[3].kind)
        assertNull(h1.lines[3].oldLineNumber)
        assertEquals(12, h1.lines[3].newLineNumber)

        // Line 4: trailing context
        assertEquals(DiffLineKind.CONTEXT, h1.lines[4].kind)
        assertEquals(12, h1.lines[4].oldLineNumber)
        assertEquals(13, h1.lines[4].newLineNumber)

        // Second hunk shorthand @@ -30 +31 @@ (counts default to 1)
        val h2 = parsed.hunks[1]
        assertEquals(1, h2.oldCount)
        assertEquals(1, h2.newCount)
        assertEquals(30, h2.lines[0].oldLineNumber)
        assertEquals(31, h2.lines[1].newLineNumber)
        assertEquals(5, parsed.changedLineCount)
    }

    @Test
    fun `parses no newline at end of file without incrementing line counters`() {
        val patch = """
            @@ -1,2 +1,2 @@
             first
            -last
            \ No newline at end of file
            +last_updated
            \ No newline at end of file
        """.trimIndent()

        val parsed = UnifiedDiffParser.parse(patch)
        assertEquals(1, parsed.hunks.size)
        val lines = parsed.hunks[0].lines
        assertEquals(5, lines.size)

        assertEquals(1, lines[0].oldLineNumber)
        assertEquals(1, lines[0].newLineNumber)

        assertEquals(2, lines[1].oldLineNumber)
        assertNull(lines[1].newLineNumber)

        assertEquals(DiffLineKind.NO_NEWLINE, lines[2].kind)
        assertNull(lines[2].oldLineNumber)
        assertNull(lines[2].newLineNumber)
        assertEquals("\\ No newline at end of file", lines[2].content)

        assertEquals(DiffLineKind.ADDITION, lines[3].kind)
        assertNull(lines[3].oldLineNumber)
        assertEquals(2, lines[3].newLineNumber)

        assertEquals(DiffLineKind.NO_NEWLINE, lines[4].kind)
        assertNull(lines[4].oldLineNumber)
        assertNull(lines[4].newLineNumber)
    }

    @Test
    fun `parses pure rename and quoted rename with edits`() {
        val pureRenamePatch = """
            diff --git a/old/Name.kt b/new/Name.kt
            similarity index 100%
            rename from old/Name.kt
            rename to new/Name.kt
        """.trimIndent()

        val pureParsed = UnifiedDiffParser.parse(pureRenamePatch)
        assertEquals("old/Name.kt", pureParsed.renameFrom)
        assertEquals("new/Name.kt", pureParsed.renameTo)
        assertTrue(pureParsed.hunks.isEmpty())

        val quotedRenamePatch = """
            diff --git "a/dir/old file.kt" "b/dir/new file.kt"
            similarity index 88%
            rename from "dir/old file.kt"
            rename to "dir/new file.kt"
            --- "a/dir/old file.kt"
            +++ "b/dir/new file.kt"
            @@ -1,2 +1,2 @@
            -val x = 1
            +val x = 2
             val y = 3
        """.trimIndent()

        val quotedParsed = UnifiedDiffParser.parse(quotedRenamePatch)
        assertEquals("dir/old file.kt", quotedParsed.renameFrom)
        assertEquals("dir/new file.kt", quotedParsed.renameTo)
        assertEquals(1, quotedParsed.hunks.size)
        assertEquals(2, quotedParsed.changedLineCount)
    }

    @Test
    fun `parses empty files gracefully`() {
        val blank = UnifiedDiffParser.parse("")
        assertTrue(blank.isEmpty)
        assertFalse(blank.isBinary)
        assertTrue(blank.hunks.isEmpty())

        val newEmptyFile = UnifiedDiffParser.parse(
            """
            diff --git a/empty.txt b/empty.txt
            new file mode 100644
            index 0000000..e69de29
            """.trimIndent(),
        )
        assertTrue(newEmptyFile.isEmpty)
        assertFalse(newEmptyFile.isBinary)
        assertTrue(newEmptyFile.hunks.isEmpty())
    }

    @Test
    fun `parses binary file markers`() {
        val binaryFilesDiffer = UnifiedDiffParser.parse(
            """
            diff --git a/assets/logo.png b/assets/logo.png
            index 1111111..2222222 100644
            Binary files a/assets/logo.png and b/assets/logo.png differ
            """.trimIndent(),
        )
        assertTrue(binaryFilesDiffer.isBinary)
        assertFalse(binaryFilesDiffer.isEmpty)
        assertEquals(
            "Binary files a/assets/logo.png and b/assets/logo.png differ",
            binaryFilesDiffer.binaryNotice,
        )

        val gitBinaryPatch = UnifiedDiffParser.parse(
            """
            diff --git a/font.ttf b/font.ttf
            new file mode 100644
            GIT binary patch
            literal 4
            KcmZQzU|<0R002M$
            """.trimIndent(),
        )
        assertTrue(gitBinaryPatch.isBinary)
        assertEquals("GIT binary patch", gitBinaryPatch.binaryNotice)
    }

    @Test
    fun `normalizes crlf line endings and handles blank context lines mid hunk`() {
        val crlfPatch = "@@ -1,3 +1,3 @@\r\n line1\r\n\r\n-old\r\n+new\r\n"
        val parsed = UnifiedDiffParser.parse(crlfPatch)
        assertEquals(1, parsed.hunks.size)
        val lines = parsed.hunks[0].lines
        assertEquals(4, lines.size)
        assertEquals("line1", lines[0].content)
        assertEquals("", lines[1].content)
        assertEquals(2, lines[1].oldLineNumber)
        assertEquals(2, lines[1].newLineNumber)
        assertEquals("old", lines[2].content)
        assertEquals("new", lines[3].content)
    }
}
