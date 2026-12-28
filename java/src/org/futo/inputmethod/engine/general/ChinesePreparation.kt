package org.futo.inputmethod.engine.general

import android.content.Context
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.futo.inputmethod.engine.GlobalIMEMessage
import org.futo.inputmethod.engine.IMEMessage
import org.futo.inputmethod.latin.R
import org.futo.inputmethod.latin.SubtypesSetting
import org.futo.inputmethod.latin.uix.dataStore
import org.futo.inputmethod.latin.uix.isDirectBootUnlocked

/** Imports wait for a usable build. Boot and update jobs may hand off to the keyboard. */
internal object ChinesePreparation {
    enum class Source { Background, Dictionary, BoshiamyTable, Restore }
    enum class Result {
        Ready, NotEnabled, Failed;

        fun showNotice(context: Context) {
            val message = when(this) {
                Ready -> R.string.chinese_input_ready
                Failed -> R.string.chinese_input_preparation_failed
                NotEnabled -> return
            }
            Toast.makeText(context, message, if(this == Ready) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()
        }
    }

    // Serialize publication and verification. A second import must not replace a
    // file while RIME is still building the first one or waiting for the keyboard.
    private val lock = Mutex()

    suspend fun preload(context: Context) {
        lock.withLock { prepare(context.applicationContext, Source.Background) }
    }

    suspend fun <T> install(
        context: Context, source: Source, save: suspend () -> T
    ): Pair<T, Result> = withContext(NonCancellable + Dispatchers.Main.immediate) {
        lock.withLock {
            val saved = if(source == Source.Restore) ChineseIME.restoreSettings(save)
                else withContext(Dispatchers.IO) { save() }
            saved to prepare(context.applicationContext, source)
        }
    }

    private suspend fun prepare(app: Context, source: Source): Result {
        if(!app.isDirectBootUnlocked) return Result.NotEnabled
        return try {
            // The keyboard synchronously reads the same store during onCreate. Its
            // first read must never need a suspended collector to resume on Main.
            val store = app.dataStore
            val (preferences, layouts) = withContext(Dispatchers.IO) {
                val prefs = store.data.first()
                prefs to ChineseRimeSetup.layoutsToPreload(app, prefs[SubtypesSetting.key].orEmpty(), source)
            }
            if(layouts.isNotEmpty()) {
                ChineseIME.prepareLayouts(app, preferences, layouts, source)
                Result.Ready
            } else {
                // Other Chinese layouts, such as Pinyin, use the language pack directly.
                if(source == Source.Dictionary) GlobalIMEMessage.tryEmit(IMEMessage.ReloadResources)
                Result.NotEnabled
            }
        } catch(e: Exception) {
            currentCoroutineContext().ensureActive()
            Log.w("ChinesePreparation", "Could not prepare Chinese input, will retry on use", e)
            Result.Failed
        }
    }
}
