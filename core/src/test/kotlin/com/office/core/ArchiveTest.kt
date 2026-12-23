package com.office.core

import com.office.core.archive.Archive
import com.office.core.archive.ZipPasswordException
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
        Archive.open(f).let { a ->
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

    @Test fun namesOfOldArchivesAreInTheLanguageOfTheReader() {
        for ((language, charset, name) in listOf(
            Triple("tr", "IBM857", "Çalışma/İğne Şubat ğüı.docx"),
            Triple("ru", "IBM866", "Отчёт/Смета.xlsx"),
            Triple("pl", "IBM852", "Żółta książka.pdf"),
            Triple("ja", "windows-31j", "書類/見積書.xlsx"),
            Triple("en", "IBM437", "Café.txt"),
        )) {
            val f = File.createTempFile("old", ".zip")
            ZipOutputStream(f.outputStream(), java.nio.charset.Charset.forName(charset)).use { z ->
                z.putNextEntry(ZipEntry(name)); z.write("x".toByteArray()); z.closeEntry()
            }
            Archive.open(f, language).let { a ->
                assertEquals(name, a.entries.single { !it.folder }.path)
                assertEquals("x", a.open(name).use { it.readBytes().decodeToString() })
            }
            f.delete()
        }
    }

    private fun fixture(name: String) = File(javaClass.getResource("/fixtures/zip/$name")!!.toURI())

    private fun Archive.text(path: String, password: String? = null) = open(path, password).use { it.readBytes().decodeToString() }

    private fun needsPassword(what: () -> Unit) = assertTrue(runCatching(what).exceptionOrNull() is ZipPasswordException)

    @Test fun filesWithAPasswordOpenWithIt() {
        val secret = "secret words, secret words, secret words"
        for ((name, password) in listOf("locked.zip" to "pass word", "stored.zip" to "pass word", "aes256.zip" to "şifre", "aes128.zip" to "şifre")) {
            val a = Archive.open(fixture(name))
            assertTrue(name, a.entries.filter { !it.folder }.all { it.locked })
            assertEquals(name, secret.length.toLong(), a.entries.single { it.name == "a.txt" }.size)
            needsPassword { a.text("a.txt") }
            needsPassword { a.text("a.txt", "wrong") }
            assertEquals(name, secret, a.text("a.txt", password))
        }
        assertEquals("hi", Archive.open(fixture("aes256.zip")).text("ü/b.txt", "şifre"))
        val mixed = Archive.open(fixture("mixed.zip"))
        assertEquals(listOf("a.txt" to true, "b.txt" to false), mixed.children("").map { it.name to it.locked })
        assertEquals("only one of them needs it", "hi", mixed.text("b.txt"))
        // One wrong password in 256 passes the short check at the start of the file; the content then shows it.
        for (i in 0 until 3000) needsPassword { mixed.text("a.txt", "p$i") }
        assertTrue(mixed.accepts("a.txt", "x1") && !mixed.accepts("a.txt", "x2"))
        assertEquals(secret, mixed.text("a.txt", "x1"))
    }

    @Test fun damagedFilesAreNotPassedOffAsGood() {
        val f = zip("a.txt" to "a".repeat(500) + "b".repeat(500), "b.txt" to "good")
        val bytes = f.readBytes()
        val name = "a.txt".toByteArray().let { n -> (0 until bytes.size - n.size).first { i -> n.indices.all { bytes[i + it] == n[it] } } }
        bytes[name + 5 + 4] = (bytes[name + 5 + 4] + 1).toByte()
        f.writeBytes(bytes)
        val a = Archive.open(f)
        assertTrue(runCatching { a.text("a.txt") }.exceptionOrNull() is java.io.IOException)
        assertEquals("good", a.text("b.txt"))
        f.delete()
    }

    @Test fun archivesBehindAProgramAreFound() {
        val f = zip("a.txt" to "hello")
        f.writeBytes(ByteArray(700) { 7 } + f.readBytes() + "comment".toByteArray())
        assertEquals("hello", Archive.open(f).text("a.txt"))
        f.delete()
    }

    @Test fun otherFilesAreNoArchives() {
        val f = File.createTempFile("none", ".zip")
        for (content in listOf("", "PK", "x".repeat(100_000))) {
            f.writeText(content)
            assertTrue(runCatching { Archive.open(f) }.exceptionOrNull() is java.io.IOException)
        }
        f.delete()
    }
}
