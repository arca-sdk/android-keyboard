package org.futo.inputmethod.engine.general

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.util.Log
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.datastore.preferences.core.stringPreferencesKey
import icu.astronot233.rime.DeployStage
import icu.astronot233.rime.Rime
import icu.astronot233.rime.RimeMessage
import icu.astronot233.rime.SyncStage
import icu.astronot233.rime.X11Keys.XK_BackSpace
import icu.astronot233.rime.X11Keys.XK_Linefeed
import icu.astronot233.rime.X11Keys.XK_Return
import icu.astronot233.rime.X11Keys.XK_Tab
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.futo.inputmethod.engine.ExpandableSuggestionBarConfiguration
import org.futo.inputmethod.engine.GlobalIMEMessage
import org.futo.inputmethod.engine.IMEHelper
import org.futo.inputmethod.engine.IMEInterface
import org.futo.inputmethod.engine.IMEMessage
import org.futo.inputmethod.event.Event
import org.futo.inputmethod.latin.R
import org.futo.inputmethod.latin.Subtypes.switchToNextLanguage
import org.futo.inputmethod.latin.SuggestedWords
import org.futo.inputmethod.latin.SuggestedWords.SuggestedWordInfo
import org.futo.inputmethod.latin.SuggestionBlacklist
import org.futo.inputmethod.latin.common.Constants
import org.futo.inputmethod.latin.common.InputPointers
import org.futo.inputmethod.latin.settings.Settings
import org.futo.inputmethod.latin.suggestions.SuggestionStripViewAccessor
import org.futo.inputmethod.latin.uix.FileKind
import org.futo.inputmethod.latin.uix.FloatingPreEdit
import org.futo.inputmethod.latin.uix.PreEditListener
import org.futo.inputmethod.latin.uix.SettingsKey
import org.futo.inputmethod.latin.uix.actions.throwIfDebug
import org.futo.inputmethod.latin.uix.getSetting
import org.futo.inputmethod.latin.uix.isDirectBootUnlocked
import org.futo.inputmethod.latin.uix.namePreferenceKeyFor
import org.futo.inputmethod.latin.uix.preferenceKeyFor
import org.futo.inputmethod.latin.uix.setSetting
import org.futo.inputmethod.latin.uix.settings.SettingsActivity
import org.futo.inputmethod.latin.uix.settings.CollapsibleSection
import org.futo.inputmethod.latin.uix.settings.DropDownPickerSettingItem
import org.futo.inputmethod.latin.uix.settings.SettingToggleRaw
import org.futo.inputmethod.latin.uix.settings.UserSetting
import org.futo.inputmethod.latin.uix.settings.UserSettingsMenu
import org.futo.inputmethod.latin.uix.settings.useDataStore
import org.futo.inputmethod.latin.utils.ZipFileHelper
import org.futo.inputmethod.latin.utils.toEnumOrNull
import org.futo.inputmethod.v2keyboard.KeyboardLayoutSetV2
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

object ChineseIMESettings {
    enum class ChineseSimplificationMode(val stringResource: Int) {
        // These must not be renamed, or the existing setting value for users will break
        ByLanguage(R.string.chinese_setting_simplification_simplify_by_language_country),
        Simplified(R.string.chinese_setting_simplification_force_simplified),
        Traditional(R.string.chinese_setting_simplification_force_traditional);
    }

    enum class PinyinScheme(
        val displayNameZH: String,
        val displayNameEN: String,
        val rimeId: String
    ) {
        // These must not be renamed, or the existing setting value for users will break
        FullPinyin("全拼", "Full Pinyin", "luna_pinyin"),
        Natural("自然碼雙拼", "Double Pinyin", "double_pinyin"),
        ABC("智能ABC雙拼", "Double Pinyin - ABC", "double_pinyin_abc"),
        FlyPY("小鶴雙拼", "Double Pinyin - flyPY", "double_pinyin_flypy"),
        MS("微軟雙拼", "Double Pinyin - MS", "double_pinyin_mspy"),
        PYJJ("拼音加加雙拼", "Double Pinyin - PYJJ", "double_pinyin_pyjj"),
        ST("四通雙拼", "Double Pinyin - ST", "double_pinyin_st");
    }

    internal fun initialPatch(pattern: String, substitution: String, twoWay: Boolean)
            = buildList {
        add("derive/^${pattern}/${substitution}/")
        if(twoWay) add("derive/^${substitution}/${pattern}/")
    }

    internal fun finalPatch(pattern: String, substitution: String, twoWay: Boolean)
            = buildList {
        add("derive/${pattern}$/${substitution}/")
        if(twoWay) add("derive/${substitution}$/${pattern}/")
    }

    enum class FuzzyPinyinModes(val schemePatch: List<String>, val displayName: String) {
        // These must not be renamed, or the existing setting value for users will break
        Z_ZH(initialPatch("z", "zh", true), "z = zh"),
        C_CH(initialPatch("c", "ch", true), "c = ch"),
        S_SH(initialPatch("s", "sh", true), "s = sh"),
        L_N(initialPatch("l", "n", true), "l = n"),
        F_H(initialPatch("f", "h", true), "f = h"),
        R_L(initialPatch("r", "l", false), "r = l"),
        K_G(initialPatch("k", "g", false), "k = g"),

        AN_ANG(finalPatch("an", "ang", true), "an = ang"),
        EN_ENG(finalPatch("en", "eng", true), "en = eng"),
        IN_ING(finalPatch("in", "ing", true), "in = ing"),
        IAN_IANG(finalPatch("ian", "iang", true), "ian = iang"),
        UAN_UANG(finalPatch("uan", "uang", true), "uan = uang");

        companion object {
            @JvmStatic
            fun fromCommaString(str: String) =
                str.split(',').mapNotNull { it.toEnumOrNull<FuzzyPinyinModes>() }.toSet()

            @JvmStatic
            fun toCommaString(value: Set<FuzzyPinyinModes>) =
                value.joinToString(",") { it.name }
        }
    }

    val SimplificationSetting = SettingsKey(
        stringPreferencesKey("ChineseIME_simplification"),
        ChineseSimplificationMode.ByLanguage.name
    )

    val PinyinSchemeSetting = SettingsKey(
        stringPreferencesKey("ChineseIME_pinyin_scheme"),
        PinyinScheme.FullPinyin.name
    )

    val FuzzyPinyinSetting = SettingsKey(
        stringPreferencesKey("ChineseIME_fuzzy_pinyin"),
        ""
    )

    val menu = UserSettingsMenu(
        title = R.string.chinese_settings_title,
        searchTags = R.string.chinese_setting_search_tags,
        navPath = "ime/zh", registerNavPath = true,
        settings = listOf(
            UserSetting(R.string.chinese_setting_simplification) {
                val resources = LocalResources.current
                val (setting, setSetting) = useDataStore(SimplificationSetting)
                DropDownPickerSettingItem<ChineseSimplificationMode>(
                    stringResource(R.string.chinese_setting_simplification),
                    ChineseSimplificationMode.entries,
                    setting.toEnumOrNull<ChineseSimplificationMode>() ?: ChineseSimplificationMode.ByLanguage,
                    { setSetting(it.name) },
                    { resources.getString(it.stringResource) }
                )
            },

            UserSetting(R.string.chinese_setting_pinyin_scheme) {
                val context = LocalContext.current
                val resources = LocalResources.current
                val (setting, setSetting) = useDataStore(PinyinSchemeSetting)

                val availableEntries = remember {
                    val sharedDir = ChineseIME.getShared(context)
                    val files = (sharedDir.listFiles() ?: emptyArray()).map { it.name.split('.').first() }.toSet()
                    PinyinScheme.entries.filter {
                        files.contains(it.rimeId) || it == PinyinScheme.FullPinyin
                    }
                }
                DropDownPickerSettingItem<PinyinScheme>(
                    stringResource(R.string.chinese_setting_pinyin_scheme),
                    availableEntries,
                    setting.toEnumOrNull<PinyinScheme>() ?: PinyinScheme.FullPinyin,
                    { setSetting(it.name) },
                    { when(resources.configuration.locale.language) {
                        "zh" -> it.displayNameZH
                        else -> it.displayNameEN
                    } }
                )
            },

            UserSetting(R.string.chinese_setting_fuzzy_pinyin) {
                val (setting, setSetting) = useDataStore(FuzzyPinyinSetting)
                val set = remember(setting) { FuzzyPinyinModes.fromCommaString(setting) }

                CollapsibleSection(stringResource(R.string.chinese_setting_fuzzy_pinyin)) {
                    FuzzyPinyinModes.entries.forEach { mode ->
                        SettingToggleRaw(mode.displayName, set.contains(mode), { enabled ->
                            val newSet = if (enabled) {
                                set + setOf(mode)
                            } else {
                                set - setOf(mode)
                            }

                            setSetting(FuzzyPinyinModes.toCommaString(newSet))
                        })
                    }
                }

            },

            UserSetting(R.string.chinese_setting_boshiamy_table) {
                ChineseBoshiamyTableSetting()
            },

        )
    )
}

class InputKeeper() {
    var text = ""
        private set

    fun clear() {
        text = ""
    }

    fun append(codepoint: Int) {
        text += Char(codepoint)
    }

    fun backspace() {
        if(text.isNotEmpty()) text = text.take(text.length - 1)
    }

    fun replace(with: String) {
        text = with
    }
}

/**
 * The dictionaries include rare CJK extension characters that the fonts often can't draw, which
 * would otherwise show up as boxes in the candidates
 */
private object GlyphCoverage {
    private val paint = Paint()
    private val cache = mutableMapOf<Int, Boolean>()

    /**
     * [typeface] is the font the candidates are drawn with, or null for the default one. The
     * system fonts it falls back to are checked too.
     */
    fun canRender(text: String, typeface: Typeface?): Boolean {
        if(paint.typeface != typeface) {
            paint.typeface = typeface
            cache.clear()
        }

        // Only ideographs are checked, as hasGlyph is also false for e.g. a lone variation selector
        return text.codePoints().allMatch { codePoint ->
            !isHanIdeograph(codePoint) || cache.getOrPut(codePoint) {
                paint.hasGlyph(String(Character.toChars(codePoint)))
            }
        }
    }

    // Character.isIdeographic only knows the extensions that existed when the Android version
    // was released, so the newest ones, which are the least likely to have a glyph, would pass
    private fun isHanIdeograph(codePoint: Int) = when(codePoint) {
        in 0x3400..0x4DBF,   // Extension A
        in 0x4E00..0x9FFF,   // Unified Ideographs
        in 0xF900..0xFAFF,   // Compatibility Ideographs
        in 0x20000..0x3FFFF  // Extension B onwards
            -> true
        else -> false
    }
}

class ChineseIME(val helper: IMEHelper) : IMEInterface, SuggestionStripViewAccessor, PreEditListener {

    private val rime: Rime
    private val connect get() = helper.getCurrentInputConnection()
    private val coroScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val expandableUiCfg = ExpandableSuggestionBarConfiguration(true, false)
    private val maxBufferLength = 0x100000
    private var layoutHint: String? = null
    private val rawInput = InputKeeper()
    private val rimeLoading = mutableStateOf(false)

    override fun getLoadingState(): MutableState<Boolean>? = rimeLoading

    private val isZhuyin get() = layoutHint == "zhuyin"
    private val isBoshiamy get() = layoutHint == "boshiamy"

    // Boshiamy has no candidates until the user imports a table
    private val isBoshiamyTableMissing get() =
        isBoshiamy && !ChineseBoshiamy.hasTable(helper.context)

    // Keys the preedit editor accepts besides letters
    private val editableKeys get() = if(isBoshiamy) ChineseBoshiamy.CodeKeys else ""

    private val currentTransformation get() = when(layoutHint) {
        "stroke" -> StrokeTransformation
        "zhuyin" -> ChineseZhuyin.Transformation
        else -> emptyMap()
    }

    private enum class EditingState(val active: Boolean) {
        NotEditing(false),
        Editing(true),
        Finishing(false)
    }
    private var editingState = EditingState.NotEditing

    companion object {
        private const val TAG = "ChineseIME (rime)"

        // The editor forwards only the word and its index. RIME candidates start at zero.
        private const val BoshiamyTableNoticeIndex = SuggestedWordInfo.NOT_AN_INDEX

        @JvmStatic
        private val StrokeTransformation = mapOf(
            'h' to '⼀',
            's' to '⼁',
            'p' to '⼃',
            'n' to '⼂',
            'z' to '⼄',
        )

        @JvmStatic
        fun getRimeDir(context: Context) = context.getExternalFilesDir("rime")
                ?: throw IllegalStateException("Failed to access ExternalFilesDir!")

        @JvmStatic
        fun getShared(context: Context) = File(getRimeDir(context), "shared")

        @JvmStatic
        fun getUser(context: Context) = File(getRimeDir(context), "user")

        // Keep the request outside both the directory being deleted and keyboard backups.
        private fun pendingClear(context: Context) = File(context.noBackupFilesDir, "clear-rime-history")

        internal fun recordHistoryClear(context: Context): Boolean = try {
            pendingClear(context).createNewFile()
            true // An earlier request may already have created the file.
        } catch(e: IOException) {
            Log.e(TAG, "Could not record the pending history clear", e)
            false
        }

        private fun deleteHistory(context: Context, user: File): Boolean {
            if(!user.deleteRecursively()) {
                Log.e(TAG, "Could not finish clearing Chinese history")
                return false
            }
            val marker = pendingClear(context)
            return !marker.exists() || marker.delete()
        }

        internal fun retryHistoryClear(context: Context, runningIme: IMEInterface?) {
            if(!pendingClear(context).exists()) return
            if(runningIme != null) {
                runningIme.clearUserHistoryDictionaries()
            } else {
                // Before RIME starts we can finish the deletion without starting a deployment.
                val dir = context.getExternalFilesDir("rime") ?: return
                deleteHistory(context, File(dir, "user"))
            }
        }

        val PreviouslyExtractedDictionaryName = SettingsKey(
            stringPreferencesKey("ChineseDictionaryExtractedValue"),
            ""
        )
        var localPrevExtractedDictionaryName: String? = null

        fun resetSharedFromResources(context: Context, scope: CoroutineScope): Boolean {
            val namePref = FileKind.Dictionary.namePreferenceKeyFor("zh")
            val name = context.getSetting(namePref, "?")
            if((localPrevExtractedDictionaryName ?: context.getSetting(PreviouslyExtractedDictionaryName)) == name) {
                return false
            }

            try {
                val filePath = context.getSetting(FileKind.Dictionary.preferenceKeyFor("zh"), "")
                val file = File(context.applicationContext.getExternalFilesDir(null), filePath)
                val shared = getShared(context)
                shared.walkBottomUp()
                    .fold(true) { res, it -> (it == shared || it.delete() || !it.exists()) && res }

                // We are intentionally checking this only after deleting the shared directory
                // This is because if the user deletes the dictionary file, we want to apply
                // the deletion (TODO: It doesn't apply)
                if(filePath.isEmpty()) return true
                if(!file.exists()) return true

                ZipFileHelper.extract(file, shared)

                return true
            } finally {
                localPrevExtractedDictionaryName = name
                scope.launch(Dispatchers.IO) {
                    context.setSetting(PreviouslyExtractedDictionaryName.key, name)
                }
            }
        }
    }

    init {
        val shared = getShared(helper.context)
        val user = getUser(helper.context)

        if(!shared.exists() || !user.exists()) {
            shared.mkdirs()
            user.mkdirs()
        }

        // A process stop during the rebuild after a clear can leave an empty compiled table.
        // RIME aborts when mapping a zero-length file, but can rebuild a missing one.
        File(user, "build").listFiles()?.forEach { file ->
            if(file.extension == "bin" && file.isFile && file.length() == 0L) file.delete()
        }

        rime = Rime(shared.path, user.path, helper.context.packageName)
    }

    private fun handlePassByMessage(x11Code: Int, mask: Int) {
        when (x11Code) {
            XK_BackSpace -> sendDownUpKeyEvent(KeyEvent.KEYCODE_DEL, 0)
            XK_Tab       -> sendDownUpKeyEvent(KeyEvent.KEYCODE_TAB, 0)
            XK_Linefeed  -> sendDownUpKeyEvent(KeyEvent.KEYCODE_ENTER, 0)
            XK_Return    -> sendDownUpKeyEvent(KeyEvent.KEYCODE_ENTER, 0)
            else -> {
                if (rime.preeditFlow.value.isEmpty() || editingState.active) {
                    // e.g. a tone typed with nothing to apply it to, commit the symbol itself
                    val codePoint = if(isZhuyin) ChineseZhuyin.fromRimeKey(x11Code) else x11Code
                    connect?.commitText(String(Character.toChars(codePoint)), 1)
                } else {
                    coroScope.launch {
                        rime.commitComposition()
                        rime.processX11Code(x11Code, mask)
                    }
                }
            }
        }
    }

    private fun subscribeToRimeMessage() = rime.messageFlow.onEach { msg -> when (msg) {
        is RimeMessage.Deploy -> when (msg.value) {
            DeployStage.Unknown -> Log.e(TAG, "Deploy: Failed")
            DeployStage.Startup -> Log.i(TAG, "Deploy: Startup")
            DeployStage.Success -> {
                Log.i(TAG, "Deploy: Success")
                // The native build is still running. Querying the schema list here can cache
                // the old default.yaml before RIME has registered a newly added layout.

                // Deployment took longer than updateConfig waited, apply the configuration now
                if(selectSchemaTimedOut) {
                    selectSchemaTimedOut = false
                    updateConfig()
                }
            }
            else -> {}
        }
        is RimeMessage.Sync -> when (msg.value) {
            SyncStage.Unknown -> Log.e(TAG, "Sync: Failed")
//            SyncStage.Startup ->
//            SyncStage.Success ->
            else -> {}
        }
        is RimeMessage.Commit -> {
            connect?.commitText(msg.value, 1)
        }
        is RimeMessage.Passby -> {
            val (x11Code, mask) = msg.value
            handlePassByMessage(x11Code, mask)
        }
        is RimeMessage.Unknown -> {
            Log.e(TAG, "Unrecognized error occurred: ${msg.value}")
        }
    }}.launchIn(coroScope)

    private fun subscribeToRimePreedit() = rime.preeditFlow.onEach { ped ->
        val notEditing = editingState == EditingState.NotEditing
        if(ped.isEmpty() && notEditing) { rawInput.clear() }

        // Boshiamy's preedit is the code as typed. Typing past a full code commits it and starts
        // the next one in the same key, so the raw input wouldn't be cleared in between
        if(isBoshiamy && notEditing) rawInput.replace(ped.filter { it in ChineseBoshiamy.CodeKeys })

        helper.updateUiInputState(ped.isEmpty() && notEditing)
        helper.setPreedit(
            FloatingPreEdit.build(ped, this, currentTransformation, rawInput.text, editableKeys)
        )

        // Shown from here, as the candidates stay empty and so don't get updated
        if(isBoshiamyTableMissing) showBoshiamyTableNotice(ped.isNotEmpty())
    }.launchIn(coroScope)

    /** Tells where to import a table, in place of the candidates there would be with one */
    private fun showBoshiamyTableNotice(show: Boolean) {
        if(!show) {
            setNeutralSuggestionStrip()
            return
        }

        val notice = arrayListOf(SuggestedWordInfo(
            helper.context.getString(R.string.chinese_boshiamy_table_missing_notice),
            "",
            Int.MAX_VALUE,
            1,
            null,
            SuggestedWordInfo.NOT_AN_INDEX,
            SuggestedWordInfo.NOT_A_CONFIDENCE,
            BoshiamyTableNoticeIndex,
            null
        ))
        showSuggestionStrip(SuggestedWords(notice, notice, null, false, false, false, 0, 0, 0))
    }

    private fun openBoshiamyTableSettings() {
        SettingsActivity.openToNavDest(helper.context, ChineseIMESettings.menu.navPath)
    }

    // Editing replays a single code. A sixth key would commit into the editor itself,
    // triggering another replay of the same keys.
    override val maxEditLength: Int
        get() = if(isBoshiamy) ChineseBoshiamy.MaxCodeLength else Int.MAX_VALUE

    override fun onStartEdit() {
        boshiamyEdit = null
        editingState = EditingState.Editing
    }

    // This assumes that the only valid characters for input simulation are ASCII letters, and
    // Boshiamy's code keys. In particular, some characters like space will break the input by
    // ending composition (Maybe there are other valid symbols potentially?)
    private fun safeguardInputStringForSimulation(input: String): String {
        if(isBoshiamy) return input.lowercase().filter { it in ChineseBoshiamy.CodeKeys }
            .take(ChineseBoshiamy.MaxCodeLength)

        var string = input
        string = string.filter { it in 'a'..'z' || it in 'A'..'Z' }
        return string
    }

    private var updateEditJob: Job? = null
    override fun onUpdateEdit(string: String) {
        updateEditJob?.cancel()
        updateEditJob = coroScope.launch {
            ensureActive()
            rime.clearComposition()

            val converted = safeguardInputStringForSimulation(string)
            ensureActive()
            rime.simulateKeySequence(converted)
            rawInput.replace(converted)
        }
    }

    private var waitingToSelect: Pair<String, Int>? = null
    // Keep the confirmed code until the user changes or commits it. Another table can
    // arrive immediately after a successful replay, replacing the entire RIME session.
    private class BoshiamyEdit(val code: String, var replayed: Boolean = false)
    private var boshiamyEdit: BoshiamyEdit? = null

    override fun onFinishEdit(string: String, candidateWord: String?, candidateIndex: Int?) {
        if(!editingState.active) return
        updateEditJob?.cancel()

        if(isBoshiamy && candidateIndex == BoshiamyTableNoticeIndex) {
            editingState = EditingState.NotEditing
            waitingToSelect = null
            interruptInput()
            openBoshiamyTableSettings()
            return
        }

        if(isBoshiamy && prevConfiguration?.boshiamyTableRevision != ChineseBoshiamy.tableRevision.value) {
            // Restoring the app's input connection can start a deployment. Replay only after
            // it finishes, or the new session loses the edit and shows stale candidates.
            editingState = EditingState.NotEditing
            rimeLoading.value = true
            setNeutralSuggestionStrip()
            val code = if(candidateWord != null && candidateIndex != null && candidateIndex >= 0) {
                // The tapped word belongs to the old table. Its index may now mean another word.
                connect?.commitText(candidateWord, 1)
                ""
            } else {
                safeguardInputStringForSimulation(string)
            }
            boshiamyEdit = BoshiamyEdit(code)
            updateConfig()
            return
        }

        editingState = EditingState.Finishing

        coroScope.launch {
            rime.clearComposition()

            if(candidateWord != null && candidateIndex != null) {
                // TODO: This is kind of a buggy way of doing it
                waitingToSelect = candidateWord to candidateIndex
            }

            val converted = safeguardInputStringForSimulation(string)
            rime.simulateKeySequence(converted)
            rawInput.replace(converted)

            editingState = EditingState.NotEditing

            if(string.isEmpty()) {
                showSuggestionStrip(
                    SuggestedWords(
                        ArrayList(emptyList()),
                        ArrayList(emptyList()),
                        null,
                        false,
                        false,
                        false,
                        0,
                        0,
                        0
                    )
                )
            }
        }
    }

    private fun subscribeToRimeCandidates() = rime.candidatesFlow.onEach { cdd ->
        waitingToSelect?.let { sel ->
            if(cdd.getOrNull(sel.second)?.text == sel.first) {
                if(rime.selectCandidate(sel.second)) {
                    waitingToSelect = null
                    return@onEach
                } else {
                    Log.e(TAG, "Error selecting candidate!")
                }
            }
        }

        // Filtered after indexing, as the index is what selects the candidate in RIME
        val typeface = helper.themeTypeface
        val suggestWordList = cdd.mapIndexedNotNull { index, candidate ->
            if(!GlyphCoverage.canRender(candidate.text, typeface)) return@mapIndexedNotNull null

            SuggestedWordInfo(
                candidate.text,
                "",
                Int.MAX_VALUE - index,
                1,
                null,
                SuggestedWordInfo.NOT_AN_INDEX,
                SuggestedWordInfo.NOT_A_CONFIDENCE,
                index,
                candidate.comment
            )
        }.let { ArrayList(it) }

        // Don't flicker an empty suggest bar when editing. If there were candidates and all got
        // filtered, the old ones must still go, as their indices now select other candidates
        if(editingState != EditingState.NotEditing && cdd.isEmpty()) {
            return@onEach
        }

        showSuggestionStrip(
            SuggestedWords(
                suggestWordList,
                suggestWordList,
                null,
                false,
                false,
                false,
                0,
                0,
                0
            )
        )
    }.launchIn(coroScope)

    override fun onCreate() {
        // Storage might have been unavailable when the service tried to finish a clear.
        userDataClearPending = helper.context.isDirectBootUnlocked && pendingClear(helper.context).exists()
        if (!rime.startup(false))
            Log.e(TAG, "Error occurred!")
        subscribeToRimeMessage()
        subscribeToRimePreedit()
        subscribeToRimeCandidates()

        ChineseBoshiamy.tableRevision.onEach {
            // Use the normal, serialized deployment path. Restarting RIME here can interrupt
            // an in-flight deployment, and other layouts don't need to reload this table.
            if(isBoshiamy) updateConfig()
        }.launchIn(coroScope)

        helper.lifecycleScope.launch {
            GlobalIMEMessage.collect { message ->
                when(message) {
                    IMEMessage.ReloadResources -> {
                        // Let the serialized update restart RIME once the new files are in place.
                        reloadPending = true
                        updateConfig()
                    }
                    else -> {}
                }
            }
        }

        blacklist.init()
    }
    override fun onDestroy() {
        helper.lifecycleScope.cancel()
        coroScope.cancel()
        rime.shutdown()
    }

    override fun onStartInput() {
        updateConfig()
    }

    private fun isSimplifiedChinese(locale: Locale): Boolean {
        if (locale.language != "zh") return false
        val setting = helper.context.getSetting(ChineseIMESettings.SimplificationSetting).toEnumOrNull<ChineseIMESettings.ChineseSimplificationMode>()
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
                    "" -> !isZhuyin && !isBoshiamy
                    else -> true
                }
            }
        }
    }



    private data class Configuration(
        val schema: String,
        val learning: Boolean,
        val simplification: Boolean,
        val autocorrect: Boolean,
        val fuzzyMode: Set<ChineseIMESettings.FuzzyPinyinModes>,
        val boshiamyTableRevision: Long?
    )
    private var prevConfiguration: Configuration? = null
    // Deployment builds every listed schema. Selecting another one doesn't undo that work.
    private val deployedConfigurations = mutableMapOf<String, Configuration>()
    private var reloadPending = false

    private fun prepareSchema(cfg: Configuration): ChineseGeneratedSchemas {
        val files = ChineseGeneratedSchemas(getUser(helper.context), cfg.schema)
        val schema = cfg.schema
        val isZhuyinSchema = schema == ChineseZhuyin.SchemaId
        when(schema) {
            ChineseZhuyin.SchemaId -> ChineseZhuyin.addSchemaFiles(helper.context, files)
            ChineseBoshiamy.SchemaId -> ChineseBoshiamy.addSchemaFiles(helper.context, files)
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

    private suspend fun needsDeployment(config: Configuration, reload: Boolean): Boolean {
        val deployed = deployedConfigurations[config.schema]
        // The usual switch doesn't need to read either dictionary or write any files.
        if(deployed == config) return false

        val changes = withContext(Dispatchers.IO) {
            val files = prepareSchema(config)
            // Only consult the build on disk the first time we use a schema in this service.
            if(!reload && deployed == null && files.hasCurrentBuild()) null else files
        } ?: return false

        changes.writeChanges()
        return true
    }

    private suspend fun selectSchema(config: Configuration, clearHistory: Boolean, reload: Boolean): Boolean {
        val schema = config.schema
        if(clearHistory) {
            clearUserData(config)
        } else {
            if(!needsDeployment(config, reload) && rime.selectSchema(schema)) return true

            rimeLoading.value = true
            deployedConfigurations.remove(schema)
            rime.deploy()
        }

        // Startup and deployment return before RIME accepts input. Retry quickly for a
        // short deployment, then back off while a first dictionary build is running.
        val deadline = SystemClock.uptimeMillis() + 180_000L
        var interval = 16L
        while(!rime.selectSchema(schema)) {
            if(SystemClock.uptimeMillis() >= deadline) return false
            delay(interval)
            interval = min(interval * 2, 300L)
        }
        return true
    }

    // Configuration requests and key events are serialized on Main. Hold keys from the
    // moment an update is requested, even for a direct switch that needs no spinner.
    private var configuring = false
    private var configUpdatePending = false
    private var selectSchemaTimedOut = false

    // The user directory also holds the generated schemas. Clear it as part of an update,
    // even if another update is already deploying when the request arrives.
    private var userDataClearPending = false

    // Only keypresses are held, as they all go through RIME and can be replayed in order.
    private val keysWhileLoading = mutableListOf<Event>()

    private suspend fun replayBoshiamyEdit(config: Configuration) {
        val edit = boshiamyEdit ?: return
        if(edit.replayed) return

        // An import can publish a revision on IO before its collector runs on Main.
        // Recheck after each RIME call, which can also suspend across a layout or field change.
        fun ready(): Boolean {
            if(configUpdatePending || boshiamyEdit !== edit || !isBoshiamy) return false
            if(config.boshiamyTableRevision != ChineseBoshiamy.tableRevision.value) {
                configUpdatePending = true
                return false
            }
            return config == prevConfiguration
        }

        if(!ready()) return
        rime.clearComposition()
        if(!ready()) return
        val replayed = edit.code.isEmpty() || rime.simulateKeySequence(edit.code)
        if(ready() && replayed) {
            edit.replayed = true
        }
    }

    private fun updateConfig(previousTimeout: Configuration? = null) {
        if(configuring) {
            configUpdatePending = true
            return
        }
        configuring = true
        coroScope.launch {
            // onStartInput and onLayoutUpdated can both request this update in the same turn.
            configUpdatePending = false
            var timedOut: Configuration? = null
            try {
                // Checked within try, so that a loading state from a previous update still ends
                val clearHistory = userDataClearPending
                if(editingState.active && !clearHistory) return@launch

                if(clearHistory) {
                    // Hold new keys and finish any input already sent to RIME before shutdown.
                    // A Boshiamy space, for example, can take several calls under keyLock.
                    rimeLoading.value = true
                    keyLock.withLock { rime.clearComposition() }

                    // When typing in another language, clear now and configure on the next start.
                    if(!helper.isImeActive(this@ChineseIME) || layoutHint == null) {
                        clearUserData(null)
                        return@launch
                    }
                }

                val settings = Settings.getInstance().current
                val locale = settings.mLocale
                if(locale.language != "zh") return@launch

                val simplified = isSimplifiedChinese(locale)

                val pinyinScheme = helper.context.getSetting(ChineseIMESettings.PinyinSchemeSetting)
                    .toEnumOrNull<ChineseIMESettings.PinyinScheme>()
                    ?: ChineseIMESettings.PinyinScheme.FullPinyin
                val schema = when (layoutHint) {
                    "qwerty" -> {
                        when {
                            pinyinScheme == ChineseIMESettings.PinyinScheme.FullPinyin -> when {
                                simplified -> "luna_pinyin_simp"
                                else -> "luna_pinyin"
                            }

                            else -> pinyinScheme.rimeId
                        }
                    }

                    "stroke" -> {
                        "stroke"
                    }

                    "zhuyin" -> {
                        ChineseZhuyin.SchemaId
                    }

                    "boshiamy" -> {
                        ChineseBoshiamy.SchemaId
                    }

                    null -> {
                        return@launch
                    }

                    else -> {
                        throwIfDebug(IllegalStateException("Invalid layout hint '${layoutHint}'"))
                        "luna_pinyin"
                    }
                }

                val fuzzy = if(schema.startsWith("luna_pinyin")) {
                    ChineseIMESettings.FuzzyPinyinModes.fromCommaString(
                        helper.context.getSetting(ChineseIMESettings.FuzzyPinyinSetting)
                    )
                } else emptySet()

                // Compare the effective settings. Zhuyin doesn't use QWERTY correction and
                // Boshiamy always keeps the order of the imported table.
                val config = Configuration(
                    schema = schema,
                    learning = !isBoshiamy && settings.isPersonalizationEnabled,
                    simplification = simplified,
                    autocorrect = !isZhuyin && (settings.mAutoCorrectionEnabledPerUserSettings
                            || settings.isSuggestionsEnabledPerUserSettings),
                    fuzzyMode = fuzzy,
                    boshiamyTableRevision = if(isBoshiamy) ChineseBoshiamy.tableRevision.value else null
                )
                val reload = resetSharedFromResources(helper.context, helper.lifecycleScope) || reloadPending
                // Closing the editor and restoring the input connection can request the same
                // update twice. A history clear still needs to run after a timed-out deployment.
                if(!clearHistory && config == previousTimeout && selectSchemaTimedOut) return@launch
                if (clearHistory || reload || config != prevConfiguration) {
                    boshiamyEdit?.replayed = false
                    selectSchemaTimedOut = false
                    reloadPending = false
                    if(reload) deployedConfigurations.clear()
                    prevConfiguration = null

                    val result = selectSchema(config, clearHistory, reload)
                    if(!result) {
                        Log.e(TAG, "Failed to select schema 3 minutes after deployment!")
                        selectSchemaTimedOut = true
                        timedOut = config
                        reloadPending = true
                    }

                    rime.setOption("simplification", simplified)
                    rime.setOption("traditional", !simplified)

                    // Only remember the configuration once applied, so that a failure is retried
                    if(result) {
                        deployedConfigurations[schema] = config
                        prevConfiguration = config
                    }
                }

                replayBoshiamyEdit(config)
            } finally {
                configuring = false
                if(configUpdatePending) {
                    // Keep loading, as the held keys belong to the pending configuration
                    updateConfig(timedOut)
                } else {
                    // A tapped candidate was already committed. Keep only actual edits for retry.
                    if(boshiamyEdit?.code == "") boshiamyEdit = null
                    rimeLoading.value = false

                    val keys = keysWhileLoading.toList()
                    keysWhileLoading.clear()
                    keys.forEach { onEvent(it) }
                }
            }
        }
    }

    override fun onLayoutUpdated(layout: KeyboardLayoutSetV2) {
        layoutHint = layout.mainLayout.imeHint
        if(!isBoshiamy) boshiamyEdit = null
        if(helper.isImeActive(this)) updateConfig()
    }

    override fun onFinishInput() {
        boshiamyEdit = null
        keysWhileLoading.clear()
        if(editingState.active) return
        coroScope.launch {
            waitingToSelect = null
            rawInput.clear()
            rime.clearComposition()
        }
    }

    override fun onFinishSlidingInput() {
    }

    private fun interruptInput(text: CharSequence? = null) {
        coroScope.launch {
            rawInput.clear()
            rime.clearComposition()
        }
        connect?.finishComposingText()
        if (text != null) {
            connect?.commitText(text, 1)
        }
    }

    private fun sendDownUpKeyEvent(keyCode: Int, metaState: Int = 0) {
        // NOTE: Modified based on InputLogic
        val eventTime = SystemClock.uptimeMillis()
        connect?.sendKeyEvent(
            KeyEvent(
                eventTime, eventTime,
                KeyEvent.ACTION_DOWN, keyCode, 0, metaState, KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE
            )
        )
        connect?.sendKeyEvent(
            KeyEvent(
                eventTime, eventTime,
                KeyEvent.ACTION_UP, keyCode, 0, metaState, KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE
            )
        )
    }
    /**
     * Space types the first character of the code. RIME would type the letters of a code that has
     * none, which is left to be corrected instead, as on desktop
     */
    // Keys reach RIME in the order they were typed, including a Boshiamy space, which takes
    // several calls
    private val keyLock = Mutex()

    private suspend fun processBoshiamySpace() {
        val code = rime.getPreedit().filter { it in ChineseBoshiamy.CodeKeys }
        if(code.isNotEmpty() && rime.getCandidates().isEmpty()) {
            // The raw input was cleared for the space, and may have keys typed since
            rawInput.replace(code + rawInput.text)
            return
        }

        rime.processX11Code(' '.code)
    }

    private fun triggerIfIsAction(keyCode: Int): Boolean {
        if (Constants.CODE_ACTION_0 <= keyCode && keyCode <= Constants.CODE_ACTION_MAX) {
            val actionId: Int = keyCode - Constants.CODE_ACTION_0
            helper.triggerAction(actionId, false)
            return true
        }
        if (Constants.CODE_ALT_ACTION_0 <= keyCode && keyCode <= Constants.CODE_ALT_ACTION_MAX) {
            val actionId: Int = keyCode - Constants.CODE_ALT_ACTION_0
            helper.triggerAction(actionId, true)
            return true
        }
        return false
    }
    override fun onEvent(event: Event) {
        helper.requestCursorUpdate()

        val isKeypress = event.eventType == Event.EVENT_TYPE_INPUT_KEYPRESS
                || event.eventType == Event.EVENT_TYPE_INPUT_KEYPRESS_RESUMED
        if(configuring) {
            if(isKeypress) {
                if(!triggerIfIsAction(event.mKeyCode)) keysWhileLoading.add(event)
                return
            }

            // Other input (e.g. an emoji or a cursor key) acts immediately rather than through
            // RIME, so it can't be ordered after held keys. Only handle it if none are held
            if(keysWhileLoading.isNotEmpty()) return
        }

        // An emoji or cursor key can still reach here during loading. Resolve the saved
        // edit before any input that will be handled now, including keys released on timeout.
        if(isKeypress || event.eventType == Event.EVENT_TYPE_SOFTWARE_GENERATED_STRING
            || event.eventType == Event.EVENT_TYPE_DOWN_UP_KEYEVENT) {
            boshiamyEdit?.let { edit ->
                boshiamyEdit = null
                if(!edit.replayed && edit.code.isNotEmpty()) connect?.commitText(edit.code, 1)
            }
        }

        when (event.eventType) {
            Event.EVENT_TYPE_INPUT_KEYPRESS,
            Event.EVENT_TYPE_INPUT_KEYPRESS_RESUMED -> {
                if (triggerIfIsAction(event.mKeyCode))
                    return
                val codePoint = if(isZhuyin) ChineseZhuyin.toRimeKey(event.mCodePoint) else event.mCodePoint
                val x11Code = when (event.mKeyCode) {
                    Constants.CODE_DELETE -> '\b'.code
                    Event.NOT_A_KEY_CODE -> codePoint
                    else -> return
                }.let { when (it) {
                    '\b'.code -> XK_BackSpace
                    '\t'.code -> XK_Tab
                    '\n'.code -> XK_Return // Use return instead of linefeed here.
                    '\r'.code -> XK_Return
                    else -> it
                } }

                // In Zhuyin, space after a symbol types the first tone. While editing the preedit,
                // the symbol is in the editor rather than the raw input
                val spaceTone = if(isZhuyin && x11Code == ' '.code) {
                    val previousKey = when {
                        editingState.active -> connect?.getTextBeforeCursor(1, 0)?.lastOrNull()
                            ?.let { ChineseZhuyin.toRimeKey(it.code) }
                        else -> rawInput.text.lastOrNull()?.code
                    }
                    ChineseZhuyin.firstToneForSpace(previousKey)
                } else null

                if(!editingState.active) {
                    // Only update outside editing state. We cannot update inside editing state,
                    // because the cursor position is unknown and we assume it's always at the end
                    if(x11Code == XK_BackSpace) {
                        rawInput.backspace()
                    } else if(spaceTone != null) {
                        // RIME takes the space as the first tone too, rather than ending the
                        // composition
                        rawInput.append(spaceTone)
                    } else if(x11Code == XK_Return || x11Code == ' '.code) {
                        rawInput.clear()
                    } else if(event.mKeyCode == Event.NOT_A_KEY_CODE && Character.isBmpCodePoint(codePoint)) {
                        rawInput.append(codePoint)
                    }

                    if(isBoshiamy && x11Code == ' '.code) {
                        coroScope.launch { keyLock.withLock { processBoshiamySpace() } }
                    } else {
                        coroScope.launch { keyLock.withLock { rime.processX11Code(x11Code) } }
                    }
                } else {
                    // Spaces are dropped when the edited preedit is replayed, so type the tone
                    handlePassByMessage(spaceTone ?: x11Code, 0)
                }
            }

            Event.EVENT_TYPE_SUGGESTION_PICKED -> {
                val suggestion = event.mSuggestedWordInfo ?: return
                boshiamyEdit = null
                if (suggestion.isKindOf(SuggestedWordInfo.KIND_UNDO)) {
                    connect?.commitText(suggestion.word, 1)
                } else if (isBoshiamy && suggestion.mCandidateIndex == BoshiamyTableNoticeIndex) {
                    openBoshiamyTableSettings()
                } else {
                    coroScope.launch {
                        if(!rime.selectCandidate(suggestion.mCandidateIndex)) {
                            Log.e(TAG, "Couldn't select candidate")
                        }
                    }
                }
            }

            Event.EVENT_TYPE_SOFTWARE_GENERATED_STRING -> {
                interruptInput(event.mText)
            }

            Event.EVENT_TYPE_DOWN_UP_KEYEVENT -> {
                interruptInput()
                if (event.mX == KeyEvent.META_CTRL_ON) when (event.mKeyCode) {
                    KeyEvent.KEYCODE_F1 -> {

                    }
                    KeyEvent.KEYCODE_F2 -> {
                        Log.d(TAG, "Redeploying...")
                        reloadPending = true
                        updateConfig()
                        return
                    }
                }
                sendDownUpKeyEvent(event.mKeyCode, event.mX)
            }

            else -> {}
        }
    }

    private var anchorOutOfDate = true
    private var anchorLeftCount = 0
    private var anchorRightCount = 0
    private val currentAnchorCursor: Pair<Int, Int> get() {
        if (anchorOutOfDate) {
            anchorLeftCount = (connect?.getTextBeforeCursor(maxBufferLength, 0) ?: "").length
            anchorRightCount = (connect?.getTextAfterCursor(maxBufferLength, 0) ?: "").length
            currentMovingCursor = anchorLeftCount
            anchorOutOfDate = false
        }
        return Pair(anchorLeftCount, anchorRightCount)
    }
    private var currentMovingCursor: Int = 0
    override fun onMovePointer(steps: Int, stepOverWords: Boolean, select: Boolean?) {
        var meta = 0
        if (stepOverWords) meta = meta or KeyEvent.META_CTRL_ON
        if (select == true) meta = meta or KeyEvent.META_SHIFT_ON
        if(steps < 0) {
            for(i in 0 until -steps) {
                sendDownUpKeyEvent(KeyEvent.KEYCODE_DPAD_LEFT, meta)
            }
        } else {
            for(i in 0 until steps) {
                sendDownUpKeyEvent(KeyEvent.KEYCODE_DPAD_RIGHT, meta)
            }
        }
    }
    override fun onUpWithPointerActive() {
        // TODO("Unsupported yet")
    }
    override fun onMoveDeletePointer(steps: Int) {
        setNeutralSuggestionStrip()
        val (lBound, rBound) = currentAnchorCursor
        currentMovingCursor = when {
            steps < 0 -> max(0, currentMovingCursor - 1)
            steps > 0 -> min(lBound + rBound, currentMovingCursor + 1)
            else -> currentMovingCursor
        }
        connect?.setSelection(lBound, currentMovingCursor)
    }
    override fun onUpWithDeletePointerActive() {
        anchorOutOfDate = true
        val selection: CharSequence? = connect?.getSelectedText(0)
        if (selection == null) {
            onUpWithPointerActive()
            return
        }
        boshiamyEdit = null
        coroScope.launch {
            val preedit = rime.getPreedit()
            var reserved: String
            when {
                preedit.endsWith(selection) -> {
                    reserved = preedit.removeSuffix(selection).filterNot { it.isWhitespace() }
                    connect?.commitText(reserved, 1)
                }
                selection.endsWith(preedit) -> {
                    reserved = selection.removeSuffix(preedit) as String
                    sendDownUpKeyEvent(KeyEvent.KEYCODE_DEL, 0)
                }
                else -> {
                    sendDownUpKeyEvent(KeyEvent.KEYCODE_DEL, 0)
                    Log.w(TAG, "Wrong preedit text fetched?")
                    return@launch
                }
            }
            rawInput.clear()
            rime.clearComposition()
            val info = arrayListOf(SuggestedWordInfo(
                reserved,
                "",
                Int.MAX_VALUE,
                SuggestedWordInfo.KIND_UNDO,
                null,
                0,
                0
            ))
            showSuggestionStrip(SuggestedWords(
                info,
                null,
                null,
                false,
                false,
                false,
                0,
                0
            ))
        }
    }

    override fun onSwipeLanguage(direction: Int) {
        switchToNextLanguage(helper.context, direction)
    }

    private var prevSuggest: SuggestedWords? = null
    private val blacklist = SuggestionBlacklist(Settings.getInstance(), helper.context, helper.lifecycleScope)
    override fun setNeutralSuggestionStrip() {
        prevSuggest = null
        helper.setNeutralSuggestionStrip(expandableUiCfg)
    }
    override fun showSuggestionStrip(suggestedWords: SuggestedWords?) {
        val words = suggestedWords?.let { blacklist.filterBlacklistedSuggestions(it) }
        prevSuggest = words
        helper.showSuggestionStrip(words, expandableUiCfg)
    }

    override fun requestSuggestionRefresh() {
        showSuggestionStrip(null)
    }

    override fun isGestureHandlingAvailable() : Boolean = false
    override fun onCustomRequest(requestCode: Int): Boolean = false
    override fun onMovingCursorLockEvent(canMoveCursor: Boolean) {}

    override fun clearUserHistoryDictionaries() {
        Log.d(TAG, "Clearing Chinese dictionary...")

        userDataClearPending = true
        updateConfig()
    }

    private fun clearUserData(config: Configuration?) {
        prevConfiguration = null
        deployedConfigurations.clear()
        rime.shutdown()
        try {
            val user = getUser(helper.context)
            userDataClearPending = !deleteHistory(helper.context, user)
            user.mkdirs()

            // Even startup(false) can start building an empty directory immediately. RIME
            // must see the schema list, dictionary and settings on its first read.
            if(config != null) prepareSchema(config).writeChanges()
        } finally {
            // startup(true) starts the same full build as deploy(), without a second restart.
            rime.startup(config != null)
        }
    }

    override fun onStartBatchInput() {}
    override fun onUpdateBatchInput(batchPointers: InputPointers?) {}
    override fun onEndBatchInput(batchPointers: InputPointers?) {}
    override fun onCancelBatchInput() {}

// Non-behavior methods {{
// NOTE: These methods are scheduled to have no behavior
    override fun onCancelInput() {}
    override fun onDeviceUnlocked() {}
    override fun onOrientationChanged() {}
    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, composingSpanStart: Int, composingSpanEnd: Int) {}
// Non-behavior methods }}

    val debugInfo: String
        get() = "configuration=${prevConfiguration}\nlayoutHint=${layoutHint}\nlocale=${Settings.getInstance().current.mLocale}\nisSimplified=${isSimplifiedChinese(Settings.getInstance().current.mLocale)}\nrawInput=${rawInput.text}"
}
