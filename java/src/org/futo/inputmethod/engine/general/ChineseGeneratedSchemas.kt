package org.futo.inputmethod.engine.general

import java.io.File

/**
 * Collects the changes for one RIME schema. Reading the dictionaries can run on IO, but
 * applying changes stays on Main with history deletion, including across service restarts.
 */
internal class ChineseGeneratedSchemas(private val userDir: File, private val schema: String) {
    private val changes = mutableMapOf<File, ByteArray>()
    private var dictionaryId: String? = null

    // RIME rebuilds the files that depend on this one if its timestamp changes.
    private fun add(name: String, contents: ByteArray) {
        val file = File(userDir, name)
        if(!file.isFile || file.length() != contents.size.toLong() ||
            !file.readBytes().contentEquals(contents)) {
            changes[file] = contents
        }
    }

    fun addCustomization(contents: String) = add("$schema.custom.yaml", contents.toByteArray())

    fun addSchema(definition: String, dictionaryId: String, dictionary: ByteArray) {
        this.dictionaryId = dictionaryId
        add("$schema.schema.yaml", definition.toByteArray())
        add("$dictionaryId.dict.yaml", dictionary)

        // Only listed schemas get deployed. Include the one we're about to write.
        val list = buildString {
            appendLine("patch:")
            appendLine("    schema_list/+:")
            for(id in listOf(ChineseZhuyin.SchemaId, ChineseBoshiamy.SchemaId)) {
                if(id == schema || File(userDir, "$id.schema.yaml").isFile) {
                    appendLine("        - schema: $id")
                }
            }
        }
        add("default.custom.yaml", list.toByteArray())
    }

    fun writeChanges() {
        if(changes.isEmpty()) return
        if(!userDir.isDirectory) userDir.mkdirs()
        changes.forEach { (file, contents) -> file.writeBytes(contents) }
    }

    /**
     * After a service restart the inputs can be unchanged even if the previous build was
     * interrupted. RIME can report a successful selection for a missing schema and pass all
     * keys through, so check its compiled files before trying to reuse them.
     */
    fun hasCurrentBuild(): Boolean {
        if(changes.isNotEmpty()) return false
        // Only the schemas we generate have known dictionary and prism names.
        val dictionary = dictionaryId ?: return false
        val build = File(userDir, "build")
        fun current(output: String, vararg sources: String): Boolean {
            val file = File(build, output)
            val built = file.lastModified()
            return file.isFile && file.length() > 0L &&
                    sources.all { File(userDir, it).lastModified() in 1L..built }
        }

        // RIME can keep the spelling index (prism) when a replacement table uses the
        // same codes. Only the compiled table must be as new as the dictionary.
        return current("default.yaml", "default.custom.yaml") &&
                current("$schema.schema.yaml", "$schema.schema.yaml", "$schema.custom.yaml", "default.custom.yaml") &&
                current("$schema.prism.bin", "$schema.schema.yaml") &&
                current("$dictionary.table.bin", "$dictionary.dict.yaml")
    }
}
