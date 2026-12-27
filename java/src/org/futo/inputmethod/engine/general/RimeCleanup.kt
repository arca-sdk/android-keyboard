package org.futo.inputmethod.engine.general

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Native RIME is process-wide and shutdown waits for any dictionary build to finish.
 * The main thread orders cleanup across keyboard services, but never blocks on it.
 */
internal class RimeCleanup(
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
) {
    private var pending: Job? = null

    fun enqueue(action: suspend () -> Unit) {
        val previous = pending
        pending = scope.launch {
            previous?.join()
            action()
        }
    }

    // Each live configuration must reserve the same queue as a restore. Waiting
    // only at first startup would let a restore delete files under a running build.
    fun launch(engine: CoroutineScope, action: suspend CoroutineScope.() -> Unit) =
        engine.launch { prepare { action() } }

    // The job owns cancellation, but a stopped job must never let the next service
    // skip a preceding shutdown or race a native call that is still unwinding.
    suspend fun <T> prepare(action: suspend () -> T): T {
        val previous = pending
        val complete = CompletableDeferred<Unit>()
        pending = complete
        try {
            withContext(NonCancellable) { previous?.join() }
            currentCoroutineContext().ensureActive()
            return action()
        } finally {
            complete.complete(Unit)
        }
    }

    fun shutdown(engine: CoroutineScope, stop: () -> Unit) {
        val work = engine.coroutineContext.job
        work.cancel()
        enqueue {
            // Cancellation alone cannot interrupt a worker already inside native startup.
            work.join()
            stop()
        }
    }
}
