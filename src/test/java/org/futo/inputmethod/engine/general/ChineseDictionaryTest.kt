package org.futo.inputmethod.engine.general

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ChineseDictionaryTest {
    @get:Rule val folder = TemporaryFolder()
    private val shared get() = File(folder.root, "shared")
    private val bundle get() = File("java/assets", ChineseDictionary.Asset)

    @Test
    fun boshiamyPreservesEveryFcitxMappingAndCandidateOrder() {
        val dictionary = File("java/assets", ChineseBoshiamy.DictionaryAsset).readText()
        assertTrue(dictionary.contains("\nname: ${ChineseBoshiamy.SchemaId}\n"))
        assertTrue(dictionary.contains("\nsort: original\n"))
        val source = buildString {
            append("键码=,.'abcdefghijklmnopqrstuvwxyz[]\n码长=5\n[数据]\n")
            dictionary.substringAfter("# no comment\n").trimEnd().lineSequence().forEach {
                val (text, code) = it.split('\t')
                append("$code $text\n")
            }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(source.toByteArray())
        assertEquals(
            "5aa82bd652c4c14fc397e7f48b02e4554023ad0fef5368938acf84661ef3da18",
            digest.joinToString("") { "%02x".format(it) }
        )
    }

    @Test
    fun rejectMalformedReplacementBeforePublishingIt() {
        ChineseDictionary.validateImport(bundle)
        val imported = folder.newFile("broken.dict")
        ZipOutputStream(imported.outputStream()).use {
            it.putNextEntry(ZipEntry("default.yaml"))
            it.write("config_version: [unclosed\nschema_list: [".toByteArray())
        }
        assertThrows(IllegalArgumentException::class.java) { ChineseDictionary.validateImport(imported) }
    }

    @Test
    fun cleanInstallProvidesSharedDataForEveryLayoutAndRepairsMissingFiles() {
        assertTrue(ChineseDictionary.install(shared, null) { bundle.inputStream() })
        for (path in listOf(
            "default.yaml", "symbols.yaml", "essay.txt", "opencc/t2tw.json", "opencc/t2s.json",
            "luna_pinyin.dict.yaml", "stroke.dict.yaml", "double_pinyin.schema.yaml"
        )) {
            assertTrue(path, File(shared, path).length() > 0)
        }
        assertFalse(ChineseDictionary.install(shared, null) { error("Already installed") })

        assertTrue(File(shared, "default.yaml").delete())
        assertTrue(ChineseDictionary.install(shared, null) { bundle.inputStream() })
    }

    @Test
    fun userOverrideWinsAndRemovalRestoresBundleWithoutClearingUserData() {
        val user = folder.newFile("user-data")
        val imported = folder.newFile("dictionary_zh.dict")
        ZipOutputStream(imported.outputStream()).use {
            it.putNextEntry(ZipEntry("default.yaml"))
            it.write("custom".toByteArray())
        }
        val compiled = File(folder.newFolder("user", "build"), "default.yaml").apply { writeText("old") }
        assertTrue(ChineseDictionary.install(shared, imported) { error("Override expected") })
        assertFalse(compiled.exists())
        assertEquals("custom", File(shared, "default.yaml").readText())
        assertTrue(imported.delete())
        assertTrue(ChineseDictionary.install(shared, imported) { bundle.inputStream() })
        assertTrue(File(shared, "luna_pinyin.dict.yaml").isFile)
        assertTrue(user.isFile)
    }

    @Test
    fun interruptedExtractionDoesNotReplaceWorkingFilesOrMarkTheNewPackInstalled() {
        val imported = folder.newFile("incomplete.dict")
        assertTrue(ChineseDictionary.install(shared, null) { bundle.inputStream() })
        assertThrows(IOException::class.java) {
            ChineseDictionary.install(shared, imported) { error("Expected import") }
        }
        assertTrue(File(shared, "default.yaml").isFile)
        assertFalse(File(folder.root, "shared.tmp").exists())
        assertFalse(ChineseDictionary.install(shared, null) { error("Expected reuse") })
    }
}
