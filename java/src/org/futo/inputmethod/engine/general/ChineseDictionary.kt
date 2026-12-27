package org.futo.inputmethod.engine.general

import org.futo.inputmethod.latin.utils.ZipFileHelper
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Shared RIME data, independent of the user's learned words and generated schemas. */
internal object ChineseDictionary {
    const val Asset = "rime/zidian-v26.02.dict"
    private const val Marker = ".futo-source"

    // Only publish a completed extraction. A stopped process can leave a partial staging
    // directory, which the next attempt discards without treating it as an installed pack.
    fun install(shared: File, imported: File?, openAsset: () -> InputStream): Boolean {
        val file = imported?.takeIf { it.isFile }
        val source = if (file == null) Asset else "import:${file.name}:${file.length()}:${file.lastModified()}"
        val marker = File(shared, Marker)
        if (marker.isFile && marker.readText() == source && File(shared, "default.yaml").isFile) {
            return false
        }

        val staging = File(shared.parentFile, "shared.tmp")
        try {
            if (!staging.deleteRecursively()) throw IOException("Cannot clear RIME staging directory")
            (file?.inputStream() ?: openAsset()).use { ZipFileHelper.extract(it, staging) }
            if (!File(staging, "default.yaml").isFile) throw IOException("Missing RIME configuration")
            File(staging, Marker).writeText(source)
            if (!shared.deleteRecursively() || !staging.renameTo(shared)) {
                throw IOException("Cannot install RIME dictionary")
            }
        } finally {
            staging.deleteRecursively()
        }
        return true
    }
}
