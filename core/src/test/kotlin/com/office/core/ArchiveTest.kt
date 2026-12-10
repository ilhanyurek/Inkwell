package com.office.core

import com.office.core.archive.Archive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ArchiveTest {

    private fun zip(vararg entries: Pair<String, String>): File {
        val f = File.createTempFile("archive", ".zip")
        ZipOutputStream(f.outputStream()).use { z ->
            for ((name, text) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(text.toByteArray())
                z.closeEntry()
            }
        }
        return f
    }

    @Test fun browsesFoldersAndReadsFiles() {
        val f = zip(
            "Reports/2026/q3.docx" to "docx",
            "Reports/summary.pdf" to "pdf",
            "readme.txt" to "hello",
            "Şirket/bütçe.xlsx" to "xlsx",
            "__MACOSX/._readme.txt" to "junk",
            "../evil.txt" to "escape",
        )
        Archive.open(f).use { a ->
            assertEquals(listOf("Reports", "Şirket", "evil.txt", "readme.txt"), a.children("").map { it.name })
            assertTrue(a.children("").first().folder)
            assertEquals(listOf("2026", "summary.pdf"), a.children("Reports").map { it.name })
            assertEquals(listOf("Reports/2026/q3.docx"), a.children("Reports/2026").map { it.path })
            assertEquals("hello", a.open("readme.txt").use { it.readBytes().decodeToString() })
            assertEquals(5L, a.children("").single { it.name == "readme.txt" }.size)
            assertEquals("bütçe.xlsx", a.children("Şirket").single().name)
        }
        f.delete()
    }
}
