package org.futo.inputmethod.engine.general

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RimeCleanupTest {
    @Test(timeout = 5000)
    fun aReplacementServiceWaitsForStartupShutdownAndHistoryClear() = runBlocking {
        val cleanup = RimeCleanup(this)
        val engine = CoroutineScope(coroutineContext + SupervisorJob())
        val events = mutableListOf<String>()
        val allowStartupToFinish = CompletableDeferred<Unit>()
        engine.launch(start = CoroutineStart.UNDISPATCHED) {
            // Simulate a native startup that cannot be interrupted by cancellation.
            withContext(NonCancellable) {
                allowStartupToFinish.await()
                events.add("startup")
            }
        }

        cleanup.shutdown(engine) { events.add("shutdown") }
        cleanup.enqueue { events.add("clear") }
        val replacement = cleanup.launch(this) { events.add("restart") }
        yield()
        assertFalse(replacement.isCompleted)
        assertEquals(emptyList<String>(), events)

        allowStartupToFinish.complete(Unit)
        replacement.join()
        assertEquals(listOf("startup", "shutdown", "clear", "restart"), events)
    }

    @Test(timeout = 5000)
    fun closingAnotherServiceDoesNotSkipAnEarlierShutdown() = runBlocking {
        val cleanup = RimeCleanup(this)
        val allowCleanup = CompletableDeferred<Unit>()
        val events = mutableListOf<Int>()
        cleanup.enqueue {
            allowCleanup.await()
            events.add(1)
        }
        cleanup.shutdown(CoroutineScope(SupervisorJob())) { events.add(2) }
        yield()
        assertEquals(emptyList<Int>(), events)
        allowCleanup.complete(Unit)
        cleanup.prepare { assertEquals(listOf(1, 2), events) }
    }

    @Test(timeout = 5000)
    fun keyboardWaitsForBackgroundBuildAndShutdown() = runBlocking {
        val cleanup = RimeCleanup(this)
        val events = mutableListOf<String>()
        val finish = CompletableDeferred<Unit>()
        val background = launch(start = CoroutineStart.UNDISPATCHED) {
            cleanup.prepare {
                events.add("start")
                finish.await()
                events.add("shutdown")
            }
        }
        val keyboard = cleanup.launch(this) { events.add("keyboard") }
        yield()
        assertEquals(listOf("start"), events)
        finish.complete(Unit)
        keyboard.join()
        background.join()
        assertEquals(listOf("start", "shutdown", "keyboard"), events)
    }

    @Test(timeout = 5000)
    fun restoreRunsBetweenTheLiveBuildAndTheNextConfiguration() = runBlocking {
        val queue = RimeCleanup(this)
        val finish = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        queue.launch(this) {
            events.add("building")
            finish.await()
            events.add("built")
        }
        yield()
        val restore = launch(start = CoroutineStart.UNDISPATCHED) {
            queue.prepare { events.add("restore") }
        }
        val reopen = queue.launch(this) { events.add("reopen") }
        yield()
        assertFalse(restore.isCompleted)
        assertFalse(reopen.isCompleted)
        finish.complete(Unit)
        reopen.join()
        assertEquals(listOf("building", "built", "restore", "reopen"), events)
    }

    @Test(timeout = 5000)
    fun cancelledPreparationStillWaitsForPreviousShutdown() = runBlocking {
        val cleanup = RimeCleanup(this)
        val finish = CompletableDeferred<Unit>()
        cleanup.enqueue { finish.await() }
        val background = launch(start = CoroutineStart.UNDISPATCHED) {
            cleanup.prepare { error("Cancelled preparation ran") }
        }
        background.cancel()
        val keyboard = cleanup.launch(this) {}
        yield()
        assertFalse(keyboard.isCompleted)
        finish.complete(Unit)
        keyboard.join()
        background.join()
    }

    @Test(timeout = 5000)
    fun replacementJobWaitsForCancelledBuildToReleaseRime() = runBlocking {
        val cleanup = RimeCleanup(this)
        val finishShutdown = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val background = launch(start = CoroutineStart.UNDISPATCHED) {
            cleanup.prepare {
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        finishShutdown.await()
                        events.add("shutdown")
                    }
                }
            }
        }
        background.cancel()
        val replacement = launch { cleanup.prepare { events.add("replacement") } }
        yield()
        assertFalse(replacement.isCompleted)
        finishShutdown.complete(Unit)
        replacement.join()
        assertEquals(listOf("shutdown", "replacement"), events)
    }
}
