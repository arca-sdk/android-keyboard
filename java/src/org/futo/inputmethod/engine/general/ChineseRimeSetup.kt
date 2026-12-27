package org.futo.inputmethod.engine.general

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.datastore.preferences.core.Preferences
import icu.astronot233.rime.Rime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.futo.inputmethod.engine.general.ChineseIME.Companion.getShared
import org.futo.inputmethod.engine.general.ChineseIME.Companion.getUser
import org.futo.inputmethod.latin.Subtypes
import org.futo.inputmethod.latin.SubtypesSetting
import org.futo.inputmethod.latin.common.Constants
import org.futo.inputmethod.latin.settings.Settings
import org.futo.inputmethod.latin.settings.SettingsValues
import org.futo.inputmethod.latin.uix.DataStoreHelper
import org.futo.inputmethod.latin.uix.FileKind
import org.futo.inputmethod.latin.uix.PreferenceUtils
import org.futo.inputmethod.latin.uix.SettingsKey
import org.futo.inputmethod.latin.uix.actions.throwIfDebug
import org.futo.inputmethod.latin.uix.preferenceKeyFor
import org.futo.inputmethod.latin.utils.toEnumOrNull
import org.futo.inputmethod.v2keyboard.LayoutManager
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.min

/** The job and keyboard must generate identical files for a prepared build to be reusable. */
internal class ChineseRimeSetup private constructor(
    private val context: Context,
    private val preferences: Preferences,
    private val learning: Boolean,
    private val correction: Boolean
) {
    companion object {
        val dictionaryKey = FileKind.Dictionary.preferenceKeyFor("zh")

        fun importedDictionary(context: Context, preferences: Preferences = DataStoreHelper.currentPreferences): File? {
            val path = preferences[dictionaryKey]?.takeIf { it.isNotEmpty() } ?: return null
            return File(context.getExternalFilesDir(null), path)
        }

        fun forInput(
            context: Context, settings: SettingsValues,
            preferences: Preferences = DataStoreHelper.currentPreferences
        ) = ChineseRimeSetup(
            context, preferences, settings.isPersonalizationEnabled,
            settings.mAutoCorrectionEnabledPerUserSettings || settings.isSuggestionsEnabledPerUserSettings
        )

        // A job can run in a new process with no IME, editor or initialized settings cache.
        // Assume an ordinary text field. The keyboard checks the actual field before use.
        fun forBackground(context: Context, preferences: Preferences): ChineseRimeSetup {
            val prefs = PreferenceUtils.getDefaultSharedPreferences(context)
            return ChineseRimeSetup(
                context, preferences,
                prefs.getBoolean(Settings.PREF_KEY_USE_PERSONALIZED_DICTS, true),
                Settings.readAutoCorrectEnabled(prefs, context.resources) || SettingsValues.readSuggestionsEnabled(prefs)
            )
        }

        private fun chineseLayouts(context: Context, enabled: Set<String>): List<Layout> {
            LayoutManager.init(context)
            return enabled.mapNotNull { entry ->
                if(!entry.startsWith("zh")) return@mapNotNull null
                val subtype = Subtypes.convertToSubtype(entry)
                val locale = Subtypes.getLocale(subtype)
                if(locale.language != "zh") return@mapNotNull null
                val name = subtype.getExtraValueOf(Constants.Subtype.ExtraValue.KEYBOARD_LAYOUT_SET)
                val hint = name?.let { LayoutManager.getLayoutOrNull(context, it)?.imeHint }
                Layout(locale, hint.orEmpty())
            }.distinctBy { it.hint }
        }

        fun layoutsToPreload(
            context: Context, enabled: Set<String>, source: ChinesePreparation.Source = ChinesePreparation.Source.Background
        ): List<Layout> {
            if(enabled.none { it.startsWith("zh") }) return emptyList()
            // Both resources have bundled defaults. Only a personal table change
            // can be limited to Boshiamy alone.
            return chineseLayouts(context, enabled).filter {
                it.generated && (source != ChinesePreparation.Source.BoshiamyTable || it.hint == "boshiamy")
            }
        }
    }

    private fun <T> setting(key: SettingsKey<T>) = preferences[key.key] ?: key.default

    suspend fun installDictionary(importing: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val shared = getShared(context)
        val imported = importedDictionary(context, preferences)
        val openBundle = { context.assets.open(ChineseDictionary.Asset) }
        if(importing) check(imported?.isFile == true) { "Missing imported Chinese dictionary" }
        try {
            ChineseDictionary.install(shared, imported, force = importing, openAsset = openBundle)
        } catch(e: IOException) {
            // A damaged override should never prevent typing. During an explicit
            // import, report the failure instead of claiming the override is ready.
            if(importing || imported == null) throw e
            Log.w("ChineseRimeSetup", "Could not load imported dictionary, using bundled data", e)
            ChineseDictionary.install(shared, null, openAsset = openBundle)
        }
    }

    fun start(
        deployment: Collection<ChineseGeneratedSchemas>, existing: Rime? = null
    ): Pair<Rime, Boolean> {
        val shared = getShared(context)
        val user = getUser(context)
        shared.mkdirs()
        user.mkdirs()

        // A process stop during a rebuild can leave an empty compiled table.
        // RIME aborts when mapping a zero-length file, but can rebuild a missing one.
        File(user, "build").listFiles()?.forEach { file ->
            if(file.extension == "bin" && file.isFile && file.length() == 0L) file.delete()
        }

        deployment.forEach { it.beginDeployment() }
        val session = existing ?: Rime(shared.path, user.path, context.packageName)
        // A cached startup can return false with a usable session. A requested
        // deployment must actually start before selection can certify a build.
        val accepted = session.startup(deployment.isNotEmpty())
        return session to (deployment.isEmpty() || accepted)
    }

    data class Layout(val locale: Locale, val hint: String) {
        val generated get() = hint == "zhuyin" || hint == "boshiamy"
    }

    private val onlyGeneratedLayouts by lazy {
        chineseLayouts(context, setting(SubtypesSetting)).all { it.generated }
    }

    data class Configuration(
        val schema: String,
        val learning: Boolean,
        val simplification: Boolean,
        val autocorrect: Boolean,
        val fuzzyMode: Set<ChineseIMESettings.FuzzyPinyinModes>,
        val boshiamyTableRevision: Long?
    )

    fun isSimplifiedChinese(locale: Locale, hint: String?): Boolean {
        if (locale.language != "zh") return false
        val setting = setting(ChineseIMESettings.SimplificationSetting).toEnumOrNull<ChineseIMESettings.ChineseSimplificationMode>()
        return when(setting) {
            ChineseIMESettings.ChineseSimplificationMode.Simplified -> true
            ChineseIMESettings.ChineseSimplificationMode.Traditional -> false
            else -> {
                locale.script.takeIf { it.isNotEmpty() }?.let {
                    return it.equals("Hans", ignoreCase = true)
                }

                return when (locale.country.uppercase()) {
                    "TW", "HK", "MO" -> false
                    // Zhuyin and Boshiamy are used in Taiwan, so default to traditional when
                    // unspecified
                    "" -> hint != "zhuyin" && hint != "boshiamy"
                    else -> true
                }
            }
        }
    }

    fun configuration(layout: Layout): Configuration {
        val simplified = isSimplifiedChinese(layout.locale, layout.hint)

        val schema = when(layout.hint) {
            "qwerty" -> {
                val scheme = setting(ChineseIMESettings.PinyinSchemeSetting)
                    .toEnumOrNull<ChineseIMESettings.PinyinScheme>() ?: ChineseIMESettings.PinyinScheme.FullPinyin
                if(simplified && scheme == ChineseIMESettings.PinyinScheme.FullPinyin) "luna_pinyin_simp"
                else scheme.rimeId
            }
            "stroke" -> "stroke"
            "zhuyin" -> ChineseZhuyin.SchemaId
            "boshiamy" -> ChineseBoshiamy.SchemaId
            else -> {
                throwIfDebug(IllegalStateException("Invalid layout hint '${layout.hint}'"))
                "luna_pinyin"
            }
        }

        val fuzzy = if(schema.startsWith("luna_pinyin")) {
            ChineseIMESettings.FuzzyPinyinModes.fromCommaString(
                setting(ChineseIMESettings.FuzzyPinyinSetting)
            )
        } else emptySet()

        // Compare the effective settings. Zhuyin doesn't use QWERTY correction and
        // Boshiamy always keeps the order of the code table.
        return Configuration(
            schema = schema,
            learning = schema != ChineseBoshiamy.SchemaId && learning,
            simplification = simplified,
            autocorrect = schema != ChineseZhuyin.SchemaId && correction,
            fuzzyMode = fuzzy,
            boshiamyTableRevision = if(schema == ChineseBoshiamy.SchemaId) ChineseBoshiamy.tableRevision.value else null
        )
    }

    fun prepareSchema(cfg: Configuration, pending: Set<String> = emptySet()): ChineseGeneratedSchemas {
        val schema = cfg.schema
        val isZhuyinSchema = schema == ChineseZhuyin.SchemaId
        val generated = isZhuyinSchema || schema == ChineseBoshiamy.SchemaId
        val files = ChineseGeneratedSchemas(getUser(context), schema, pending, generated && onlyGeneratedLayouts)
        when(schema) {
            ChineseZhuyin.SchemaId -> ChineseZhuyin.addSchemaFiles(context, files)
            ChineseBoshiamy.SchemaId -> ChineseBoshiamy.addSchemaFiles(context, files)
        }

        val content = buildString {
            appendLine("patch:")

            appendLine("    translator/enable_correction: ${cfg.autocorrect}")
            appendLine("    translator/enable_user_dict: ${cfg.learning}")

            appendLine("    switches/+:")
            appendLine("        - name: futo_zh_simp")
            appendLine("          reset: ${if(cfg.simplification) 1 else 0}")
            appendLine("          states: [ 漢字, 汉字 ]")
            if(isZhuyinSchema) {
                appendLine("        - name: futo_zh_tw")
                appendLine("          reset: ${if(cfg.simplification) 0 else 1}")
            }
            appendLine("    simplifier/option_name: futo_zh_simp")

            // Fuzzy pinyin only added to pinyin layouts
            if(schema.startsWith("luna_pinyin")) {
                appendLine("    speller/algebra/+:")
                cfg.fuzzyMode.forEach {
                    it.schemePatch.forEach {
                        appendLine("        - $it")
                    }
                }
            }
        }

        files.addCustomization(content)
        return files
    }

    class Batch(val files: Map<Configuration, ChineseGeneratedSchemas>, val deploy: Boolean) {
        suspend fun select(
            selectSchema: suspend (schema: String, cached: Boolean) -> Boolean
        ): Boolean = withContext(Dispatchers.IO) {
            for((config, prepared) in files) {
                if(!selectSchema(config.schema, !deploy)) return@withContext false
                if(deploy) prepared.recordDeployment()
            }
            // RIME can report success even when a missing schema passes every key through.
            !deploy || files.values.all { it.hasCurrentBuild() }
        }
    }

    suspend fun prepareBatch(
        layouts: List<Layout>, reloadSession: Boolean = false, importingDictionary: Boolean = false
    ): Batch {
        // Select the first enabled layout last so a first switch can reuse the session.
        val configs = layouts.asReversed().map(::configuration)
        val schemas = configs.mapTo(mutableSetOf()) { it.schema }
        val reload = installDictionary(importingDictionary)
        return withContext(Dispatchers.IO) {
            val files = configs.associateWith { prepareSchema(it, schemas) }
            Batch(files, reloadSession || reload || files.values.any { !it.hasCurrentBuild() })
        }
    }

    /** Called on IO while the keyboard is absent. Only the compiled files need to survive. */
    suspend fun deployOffline(batch: Batch) {
        val (rime, accepted) = start(batch.files.values)
        try {
            check(accepted) { "RIME refused the background deployment" }
            check(batch.select(rime::awaitSchema)) { "Could not verify compiled Chinese dictionaries" }
        } finally {
            rime.shutdown()
        }
    }
}

/**
 * Even a verified cache can briefly refuse selection during native startup maintenance.
 * Poll that session before requesting a second deployment. A real build can take much longer.
 */
internal suspend fun Rime.awaitSchema(schema: String, cached: Boolean = false): Boolean {
    val deadline = SystemClock.uptimeMillis() + if(cached) 500L else 180_000L
    var interval = 16L
    while(!selectSchema(schema)) {
        val remaining = deadline - SystemClock.uptimeMillis()
        if(remaining <= 0) return false
        delay(min(interval, remaining))
        interval = min(interval * 2, if(cached) 48L else 300L)
    }
    return true
}
