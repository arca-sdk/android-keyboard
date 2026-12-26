package org.futo.inputmethod.engine.general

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
        schema: String = boshiamy, table: String = "測\ta", settings: String = "settings"
    ) = ChineseGeneratedSchemas(user, schema).apply {
        val dictionary = if(schema == zhuyin) "terra_pinyin" else schema
        addSchema("schema", dictionary, table.toByteArray())
        addCustomization(settings)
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
