package org.futo.inputmethod.engine.general

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ChineseGeneratedSchemasTest {
    @get:Rule val folder = TemporaryFolder()
    private val user get() = folder.root
    private val zhuyin = ChineseZhuyin.SchemaId
    private val boshiamy = ChineseBoshiamy.SchemaId

    private fun prepare(
        schema: String = boshiamy, table: String = "測\ta", settings: String = "settings",
        pending: Set<String> = emptySet(), onlyGenerated: Boolean = true
    ) = ChineseGeneratedSchemas(user, schema, pending, onlyGenerated).apply {
        val dictionary = if(schema == zhuyin) "terra_pinyin" else schema
        addSchema("schema", dictionary, table.toByteArray())
        addCustomization(settings)
    }

    @Test
    fun firstStartupCanPrepareBothSchemasBeforeWritingEither() {
        val pending = setOf(zhuyin, boshiamy)
        val files = pending.map { prepare(it, pending = pending) }
        assertTrue(user.listFiles()!!.isEmpty())
        files.forEach { it.beginDeployment() }

        val list = File(user, "default.custom.yaml")
        assertEquals(listOf(zhuyin, boshiamy), list.readLines()
            .filter { it.contains("- schema: ") }.map { it.substringAfter("- schema: ") })
        val build = folder.newFolder("build")
        for(name in listOf("default.yaml", "$zhuyin.schema.yaml", "$boshiamy.schema.yaml",
            "$zhuyin.prism.bin", "$boshiamy.prism.bin", "terra_pinyin.table.bin", "$boshiamy.table.bin")) {
            File(build, name).writeText("compiled")
        }
        // Stopping between the selections must not certify a layout RIME never selected.
        files.first().recordDeployment()
        assertTrue(prepare(zhuyin).hasCurrentBuild())
        assertFalse(prepare(boshiamy).hasCurrentBuild())
        files.last().recordDeployment()
        assertTrue(prepare(boshiamy).hasCurrentBuild())
    }

    private fun config(schema: String) = ChineseRimeSetup.Configuration(
        schema, learning = false, simplification = false, autocorrect = false,
        fuzzyMode = emptySet(), boshiamyTableRevision = null
    )

    @Test(timeout = 5000)
    fun importWaitsForEverySchemaAndVerifiesItsCompiledFiles() = runBlocking {
        val pending = setOf(zhuyin, boshiamy)
        val batch = ChineseRimeSetup.Batch(pending.associate { id ->
            config(id) to prepare(id, pending = pending).apply { beginDeployment() }
        }, deploy = true)
        val build = folder.newFolder("build")
        for(name in listOf("default.yaml", "$zhuyin.schema.yaml", "$boshiamy.schema.yaml",
            "$zhuyin.prism.bin", "terra_pinyin.table.bin", "$boshiamy.table.bin")) {
            File(build, name).writeText("compiled")
        }
        val selectingSecond = CompletableDeferred<Unit>()
        val finishSecond = CompletableDeferred<Unit>()
        val ready = async {
            batch.select { schema, cached ->
                assertFalse(cached)
                if(schema == boshiamy) {
                    selectingSecond.complete(Unit)
                    finishSecond.await()
                }
                true
            }
        }

        selectingSecond.await()
        assertFalse(ready.isCompleted)
        assertTrue(prepare(zhuyin).hasCurrentBuild())
        assertFalse(prepare(boshiamy).hasCurrentBuild())
        File(build, "$boshiamy.prism.bin").writeText("compiled")
        finishSecond.complete(Unit)
        assertTrue(ready.await())
        assertTrue(prepare(boshiamy).hasCurrentBuild())
    }

    @Test(timeout = 5000)
    fun importRejectsMissingOutputsEvenWhenNativeSelectionSucceeds() = runBlocking {
        val files = prepare().apply { beginDeployment() }
        val batch = ChineseRimeSetup.Batch(mapOf(config(boshiamy) to files), deploy = true)
        val build = folder.newFolder("build")
        for(name in listOf("default.yaml", "$boshiamy.schema.yaml", "$boshiamy.table.bin")) {
            File(build, name).writeText("compiled")
        }
        assertFalse(batch.select { _, _ -> true })
        assertFalse(prepare().hasCurrentBuild())
    }

    @Test(timeout = 5000)
    fun failedSelectionDoesNotMarkAnImportComplete() = runBlocking {
        val files = prepare().apply { beginDeployment() }
        val batch = ChineseRimeSetup.Batch(mapOf(config(boshiamy) to files), deploy = true)
        val build = folder.newFolder("build")
        for(name in listOf("default.yaml", "$boshiamy.schema.yaml", "$boshiamy.prism.bin", "$boshiamy.table.bin")) {
            File(build, name).writeText("compiled")
        }
        assertFalse(batch.select { _, _ -> false })
        assertFalse(prepare().hasCurrentBuild())
    }

    @Test
    fun singleLayoutPreloadDoesNotRegisterAnUnusedSchema() {
        prepare(zhuyin, pending = setOf(zhuyin)).beginDeployment()
        val list = File(user, "default.custom.yaml").readText()
        assertTrue(list.contains("schema: $zhuyin"))
        assertFalse(list.contains("schema: $boshiamy"))
        assertTrue(list.contains("schema_list:"))
    }

    @Test
    fun addingPinyinRestoresPackDefaultsAndKeepsGeneratedSchemas() {
        prepare(zhuyin).beginDeployment()
        prepare(boshiamy).beginDeployment()
        val patch = File(user, "default.custom.yaml")
        assertTrue(patch.readText().contains("schema_list:"))

        ChineseGeneratedSchemas(user, "luna_pinyin").apply {
            addCustomization("pinyin settings")
            beginDeployment()
        }
        val list = patch.readText()
        assertTrue(list.contains("schema_list/+:"))
        assertTrue(list.contains("schema: $zhuyin"))
        assertTrue(list.contains("schema: $boshiamy"))

        // Existing installations already include the pack and must keep their cache.
        assertTrue(patch.setLastModified(1_600_000_000_000L))
        prepare(zhuyin).beginDeployment()
        assertEquals(1_600_000_000_000L, patch.lastModified())
    }

    @Test
    fun mixedLayoutsRetainTheLanguagePacksSchemasOnFirstStart() {
        prepare(onlyGenerated = false).beginDeployment()
        val list = File(user, "default.custom.yaml").readText()
        assertTrue(list.contains("schema_list/+:"))
        assertTrue(list.contains("schema: $boshiamy"))
    }

    @Test
    fun stockLayoutsDoNotNeedACustomSchemaList() {
        ChineseGeneratedSchemas(user, "stroke").apply {
            addCustomization("stroke settings")
            beginDeployment()
        }
        assertFalse(File(user, "default.custom.yaml").exists())
    }

    @Test
    fun preparingFilesDoesNotWriteAndUnchangedInputsKeepTheirTimestamps() {
        val files = prepare()
        assertTrue(user.listFiles()!!.isEmpty())
        files.beginDeployment()
        val inputs = user.listFiles()!!.toList()
        assertEquals(4, inputs.size)
        inputs.forEach { assertTrue(it.setLastModified(1_600_000_000_000L)) }

        prepare().beginDeployment()
        inputs.forEach { assertEquals(1_600_000_000_000L, it.lastModified()) }
    }

    @Test
    fun registersBothSchemasAndRepairsAMissingList() {
        prepare().beginDeployment()
        prepare(zhuyin).beginDeployment()
        val list = File(user, "default.custom.yaml")
        val expected = list.readText()
        assertTrue(expected.contains("schema: $zhuyin"))
        assertTrue(expected.contains("schema: $boshiamy"))
        assertTrue(list.delete())
        prepare().beginDeployment()
        assertEquals(expected, list.readText())
    }

    @Test
    fun interruptedReplacementDoesNotPairANewTableWithTheOldSpellingIndex() {
        val build = folder.newFolder("build")
        val original = prepare()
        original.beginDeployment()
        for(name in listOf("default.yaml", "$boshiamy.schema.yaml", "$boshiamy.prism.bin", "$boshiamy.table.bin")) {
            File(build, name).writeText("compiled")
        }
        original.recordDeployment()
        assertTrue(prepare().hasCurrentBuild())

        val replacement = prepare(table = "試\tb")
        replacement.beginDeployment()
        File(build, "$boshiamy.table.bin").writeText("new table")
        // Simulate a stop before RIME writes the index for code b.
        assertFalse(prepare(table = "試\tb").hasCurrentBuild())
        original.recordDeployment() // An old completion record cannot validate the new inputs.
        assertFalse(prepare(table = "試\tb").hasCurrentBuild())
    }

    @Test
    fun replacingATableCanLeaveTheSpellingIndexUnchanged() {
        val build = folder.newFolder("build")
        prepare().beginDeployment()
        user.listFiles()!!.filter { it.isFile }.forEach {
            assertTrue(it.setLastModified(1_600_000_000_000L))
        }
        for(name in listOf("default.yaml", "$boshiamy.schema.yaml", "$boshiamy.prism.bin")) {
            val file = File(build, name)
            file.writeText("compiled")
            assertTrue(file.setLastModified(1_600_000_001_000L))
        }

        val replacement = prepare(table = "試\ta")
        replacement.beginDeployment()
        File(build, "$boshiamy.table.bin").writeText("new table")
        replacement.recordDeployment()
        assertTrue(prepare(table = "試\ta").hasCurrentBuild())

        // An interrupted forced rebuild has identical inputs.
        prepare(table = "試\ta").beginDeployment()
        assertFalse(prepare(table = "試\ta").hasCurrentBuild())
    }

    @Test
    fun onlyReusesCompleteCurrentBuildsAfterRestart() {
        val build = folder.newFolder("build")
        for((schema, dictionary) in listOf(zhuyin to "terra_pinyin", boshiamy to boshiamy)) {
            val files = prepare(schema)
            files.beginDeployment()
            val outputs = listOf("default.yaml", "$schema.schema.yaml",
                "$schema.prism.bin", "$dictionary.table.bin")
            assertFalse(prepare(schema).hasCurrentBuild())
            outputs.forEach { File(build, it).writeText("compiled") }
            assertFalse(prepare(schema).hasCurrentBuild())
            files.recordDeployment()
            assertTrue(prepare(schema).hasCurrentBuild())

            // Both replacements have the same length as the originals.
            assertFalse(prepare(schema, table = "試\ta").hasCurrentBuild())
            assertFalse(prepare(schema, settings = "modified").hasCurrentBuild())

            for(name in outputs) {
                val file = File(build, name)
                assertTrue(file.delete())
                assertFalse("missing $name", prepare(schema).hasCurrentBuild())
                assertTrue(file.createNewFile())
                assertFalse("empty $name", prepare(schema).hasCurrentBuild())
                file.writeText("compiled")
                assertTrue(file.setLastModified(1_600_000_000_000L))
                assertFalse("stale $name", prepare(schema).hasCurrentBuild())
                file.writeText("compiled")
                assertTrue(prepare(schema).hasCurrentBuild())
            }
        }

        // Registering Boshiamy also refreshes the compiled Zhuyin schema.
        File(build, "$zhuyin.schema.yaml").writeText("recompiled")
        assertTrue(prepare(zhuyin).hasCurrentBuild())
    }
}
