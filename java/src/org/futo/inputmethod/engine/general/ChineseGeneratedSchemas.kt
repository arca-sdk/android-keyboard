package org.futo.inputmethod.engine.general

import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Collects the changes for one RIME schema. A background startup can prepare several
 * before writing any of them, so the shared list must also include the pending schemas.
 */
internal class ChineseGeneratedSchemas(
    private val userDir: File,
    private val schema: String,
    private val pendingSchemas: Set<String> = emptySet(),
    private val onlyGeneratedLayouts: Boolean = false
) {
    private val changes = mutableMapOf<File, ByteArray>()
    private var dictionaryId: String? = null
    private val completed = File(userDir, "build/$schema.futo-deployed")
    private val inputs = MessageDigest.getInstance("SHA-256")
    private val fingerprint by lazy { inputs.digest() }

    private fun add(name: String, contents: ByteArray) {
        // The shared list is checked separately. Adding a second layout can change
        // that list without changing this schema's table or spelling index.
        if(name != "default.custom.yaml") {
            inputs.update(name.toByteArray())
            inputs.update(contents)
        }
        // RIME rebuilds the files that depend on this one if its timestamp changes.
        val file = File(userDir, name)
        if(!file.isFile || file.length() != contents.size.toLong() ||
            !file.readBytes().contentEquals(contents)) {
            changes[file] = contents
        }
    }

    fun addSchema(definition: String, dictionaryId: String, dictionary: ByteArray) {
        this.dictionaryId = dictionaryId
        add("$schema.schema.yaml", definition.toByteArray())
        add("$dictionaryId.dict.yaml", dictionary)
    }

    fun addCustomization(contents: String) {
        add("$schema.custom.yaml", contents.toByteArray())

        // A first deployment otherwise compiles the pack's Pinyin and Stroke tables
        // even if the user only types with Zhuyin or Boshiamy. Preserve older lists
        // that already included the pack, and restore it when another layout is used.
        val patch = File(userDir, "default.custom.yaml")
        if(dictionaryId == null && !patch.isFile) return
        val generated = listOf(ChineseZhuyin.SchemaId, ChineseBoshiamy.SchemaId).filter { id ->
            id == schema || id in pendingSchemas || File(userDir, "$id.schema.yaml").isFile
        }
        if(generated.isEmpty()) return
        val includePack = dictionaryId == null || !onlyGeneratedLayouts ||
                (patch.isFile && patch.readText().contains("schema_list/+:"))
        val list = buildString {
            appendLine("patch:")
            appendLine(if(includePack) "    schema_list/+:" else "    schema_list:")
            for(id in generated) appendLine("        - schema: $id")
        }
        add("default.custom.yaml", list.toByteArray())
    }

    fun beginDeployment() {
        // RIME writes the table before the prism. A stop between them must invalidate
        // the pair, even on a forced deployment with unchanged inputs.
        if(completed.isFile && !completed.delete()) completed.writeBytes(byteArrayOf())
        if(changes.isEmpty()) return
        if(!userDir.isDirectory) userDir.mkdirs()
        changes.forEach { (file, contents) -> file.writeBytes(contents) }
        changes.clear() // Release the dictionary while RIME builds.
    }

    fun recordDeployment() {
        if(dictionaryId == null) return
        try {
            completed.writeBytes(fingerprint)
        } catch(_: IOException) {
            // A missing or incomplete record just requires deployment on the next start.
        }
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
        try {
            if(completed.length() != fingerprint.size.toLong() ||
                !completed.readBytes().contentEquals(fingerprint)) return false
        } catch(_: IOException) {
            return false
        }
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
