package com.mangapill.app.data.update

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class UpdateDownloaderTest {
    private val app = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val downloader = UpdateDownloader(app)

    @After fun stop() = app.cancel()

    private suspend fun await(wanted: (UpdateDownload) -> Boolean) = withTimeout(5_000) { downloader.state.first(wanted) }

    @Test fun theDownloadCarriesOnAfterTheScreenThatAskedIsGone() = runBlocking {
        val finish = CompletableDeferred<Unit>()
        var started = 0
        val screen = launch {
            repeat(2) {
                downloader.start { progress ->
                    started++
                    progress(0.5f)
                    finish.await()
                    Result.success(Unit)
                }
            }
            awaitCancellation()
        }
        await { it == UpdateDownload.Running(0.5f) }
        screen.cancelAndJoin()
        finish.complete(Unit)
        await { it == UpdateDownload.Downloaded }
        assertEquals("asked twice, downloaded once", 1, started)
    }

    @Test fun aFailureIsKeptForTheNextVisit() = runBlocking {
        val error = IOException("no signal")
        downloader.start { Result.failure(error) }
        assertEquals(UpdateDownload.Failed(error), await { it is UpdateDownload.Failed })
    }

    @Test fun aCancelledDownloadIsNotAFailure() = runBlocking {
        val running = CompletableDeferred<Unit>()
        downloader.start {
            running.complete(Unit)
            awaitCancellation()
        }
        running.await()
        app.cancel()
        await { it == UpdateDownload.Idle }
        Unit
    }
}
