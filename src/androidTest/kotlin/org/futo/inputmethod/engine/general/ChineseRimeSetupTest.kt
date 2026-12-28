package org.futo.inputmethod.engine.general

import android.content.ContextWrapper
import androidx.datastore.preferences.core.preferencesOf
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.futo.inputmethod.latin.SubtypesSetting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class ChineseRimeSetupTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val folder = TemporaryFolder(app.cacheDir)
    private val context = object : ContextWrapper(app) {
        override fun getExternalFilesDir(type: String?): File =
            if(type == null) folder.root else File(folder.root, type)
    }

    private val zhuyin = "zh:KeyboardLayoutSet=zh_zhuyin:"
    private val boshiamy = "zh:KeyboardLayoutSet=zh_boshiamy:"

    private fun hints(vararg enabled: String) =
        ChineseRimeSetup.layoutsToPreload(context, enabled.toSet()).map { it.hint }

    @Test
    fun singleChineseLayoutNeedsNoEnglishKeyboardOrImports() {
        assertEquals(listOf("zhuyin"), hints(zhuyin))
        assertEquals(listOf("boshiamy"), hints(boshiamy))
        assertEquals(listOf("boshiamy", "zhuyin"), hints(boshiamy, zhuyin))
    }

    @Test
    fun tableImportOnlyPreparesEnabledBoshiamy() {
        fun tableLayouts(vararg enabled: String) = ChineseRimeSetup.layoutsToPreload(
            context, enabled.toSet(), ChinesePreparation.Source.BoshiamyTable
        ).map { it.hint }

        assertTrue(tableLayouts(zhuyin).isEmpty())
        assertEquals(listOf("boshiamy"), tableLayouts(zhuyin, boshiamy))
    }

    @Test
    fun bundledResourcesPrepareBothLayoutsWithoutPersonalFiles() = runBlocking {
        val enabled = setOf(zhuyin, boshiamy)
        val setup = ChineseRimeSetup.forBackground(context, preferencesOf(SubtypesSetting.key to enabled))
        val batch = setup.prepareBatch(ChineseRimeSetup.layoutsToPreload(context, enabled))
        assertTrue(batch.deploy)
        assertEquals(setOf(ChineseBoshiamy.SchemaId, ChineseZhuyin.SchemaId), batch.files.keys.map { it.schema }.toSet())
        batch.files.values.forEach { it.beginDeployment() }
        assertTrue(File(ChineseIME.getShared(context), "default.yaml").isFile)
        val table = File(ChineseIME.getUser(context), "futo_boshiamy.dict.yaml")
        assertEquals(context.assets.open(ChineseBoshiamy.DictionaryAsset).bufferedReader().use { it.readText() }, table.readText())
    }

    @Test
    fun failedImportCannotReportTheBundledFallbackAsReady() {
        val pack = folder.newFile("unreadable.dict")
        val setup = ChineseRimeSetup.forBackground(context, preferencesOf(ChineseRimeSetup.dictionaryKey to pack.name))
        assertThrows(IOException::class.java) { runBlocking { setup.installDictionary(importing = true) } }
        assertTrue(runBlocking { setup.installDictionary() })
        assertTrue(File(ChineseIME.getShared(context), "default.yaml").isFile)
    }

    @Test
    fun restoredBuildIsReusableOnDiskButMustRefreshALiveSession() = runBlocking {
        File(folder.newFolder("rime", "boshiamy"), "futo_boshiamy.dict.yaml").writeText("試\ta")
        val prefs = preferencesOf(SubtypesSetting.key to setOf(boshiamy))
        val setup = ChineseRimeSetup.forBackground(context, prefs)
        val layouts = ChineseRimeSetup.layoutsToPreload(context, setOf(boshiamy))
        val first = setup.prepareBatch(layouts)
        first.files.values.single().beginDeployment()
        val build = File(ChineseIME.getUser(context), "build").apply { mkdirs() }
        val id = ChineseBoshiamy.SchemaId
        for(name in listOf("default.yaml", "$id.schema.yaml", "$id.prism.bin", "$id.table.bin")) {
            File(build, name).writeText("compiled")
        }
        assertTrue(first.select { _, _ -> true })
        assertFalse(setup.prepareBatch(layouts).deploy)
        assertTrue(setup.prepareBatch(layouts, reloadSession = true).deploy)
    }

    @Test
    fun skipsOtherLanguagesAndDeduplicatesLayoutsWithTheSameSchema() {
        val english = "en_US:KeyboardLayoutSet=qwerty:"
        val pinyin = "zh:KeyboardLayoutSet=zh_qwerty:"
        val ortho = "zh_TW:KeyboardLayoutSet=zh_zhuyin_ortholinear:"
        assertTrue(hints(english, pinyin).isEmpty())
        assertEquals(listOf("zhuyin"), hints(english, ortho, pinyin, zhuyin))
    }
}
