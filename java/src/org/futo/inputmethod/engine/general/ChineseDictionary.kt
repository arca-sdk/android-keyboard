package org.futo.inputmethod.engine.general

import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlMap
import org.futo.inputmethod.latin.utils.ZipFileHelper
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipFile

/** Shared RIME data, independent of the user's learned words and generated schemas. */
internal object ChineseDictionary {
    const val Asset = "rime/zidian-v26.02.dict"
    private const val Marker = ".futo-source"

    // RIME can keep using the old compiled default after a YAML parse error.
    // Detect a malformed replacement before overwriting the user's working pack.
    fun validateImport(archive: File) = ZipFile(archive).use { zip ->
        val entry = checkNotNull(zip.getEntry("default.yaml"))
        val config = zip.getInputStream(entry).bufferedReader().use { it.readText() }
        require(Yaml.default.parseToYamlNode(config) is YamlMap) { "Invalid RIME configuration" }
    }

    // Only publish a completed extraction. A stopped process can leave a partial staging
    // directory, which the next attempt discards without treating it as an installed pack.
    fun install(shared: File, imported: File?, force: Boolean = false, openAsset: () -> InputStream): Boolean {
        val file = imported?.takeIf { it.isFile }
        val source = if (file == null) Asset else "import:${file.name}:${file.length()}:${file.lastModified()}"
        val marker = File(shared, Marker)
        if (!force && marker.isFile && marker.readText() == source && File(shared, "default.yaml").isFile) {
            return false
        }

        val staging = File(shared.parentFile, "shared.tmp")
        try {
            if (!staging.deleteRecursively()) throw IOException("Cannot clear RIME staging directory")
            (file?.inputStream() ?: openAsset()).use { ZipFileHelper.extract(it, staging) }
            if (!File(staging, "default.yaml").isFile) throw IOException("Missing RIME configuration")
            File(staging, Marker).writeText(source)
            // RIME can still select the old compiled default after a failed build.
            // Invalidate it before publishing the new pack, even if the app stops here.
            val compiled = File(shared.parentFile, "user/build/default.yaml")
            if (compiled.exists() && !compiled.delete()) throw IOException("Cannot invalidate old RIME configuration")
            if (!shared.deleteRecursively() || !staging.renameTo(shared)) {
                throw IOException("Cannot install RIME dictionary")
            }
        } finally {
            staging.deleteRecursively()
        }
        return true
    }
}
