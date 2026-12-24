package com.mangapill.app.data.updates

import com.mangapill.app.data.local.AppDatabase
import com.mangapill.app.data.local.SeriesUpdateEntity
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.Manga
import com.mangapill.app.data.repository.MangaRepository
import com.mangapill.app.data.scraper.LocalScraper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/** What one check did: series with chapters that were not there before, and series that did not answer. */
data class UpdateCheck(val found: Int = 0, val checked: Int = 0, val failed: Int = 0, val offline: Boolean = false)

/** Asks the sources of the followed series (saved as Reading or Planned) for chapters that came out. */
class SeriesUpdates(
    private val db: AppDatabase,
    private val repository: MangaRepository,
    private val chapters: suspend (Manga) -> List<Chapter> = { repository.getChapterList(it.sourceId, it.id, force = true) }
) {
    /** The background check and "Check now" must not count the same chapters twice. */
    private val lock = Mutex()

    suspend fun check(now: () -> Long = System::currentTimeMillis): UpdateCheck = lock.withLock {
        if (!repository.isOnline()) return UpdateCheck(offline = true)
        val known = db.updatesDao().getAll().associateBy { it.mangaId }
        val followed = repository.library().first()
            // Imported files get no new chapters from anywhere.
            .filter { it.status.followed && it.manga.sourceId != LocalScraper.ID }
            .map { it.manga }
            // Longest unchecked first: a check that Android cuts short carries on next time.
            .sortedBy { known[it.key]?.checkedAt ?: 0L }
        // Unsaved, completed, dropped, or now shown as the copy from another source: forgotten, so
        // following again starts from what is out then.
        (known.keys - followed.map { it.key }.toSet()).chunked(500).forEach { db.updatesDao().remove(it) }
        val permits = Semaphore(PARALLEL)
        coroutineScope {
            followed.map { manga -> async { permits.withPermit { checkOne(manga, known[manga.key], now) } } }.awaitAll()
        }.let { results ->
            UpdateCheck(
                found = results.count { it != null && it > 0 },
                checked = results.count { it != null },
                failed = results.count { it == null }
            )
        }
    }

    /** How many chapters are new, or null when the source did not answer. Saved at once. */
    // However one source fails (network, parsing), the others are still checked; it counts as failed.
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private suspend fun checkOne(manga: Manga, before: SeriesUpdateEntity?, now: () -> Long): Int? {
        val numbers = try {
            withTimeoutOrNull(TIMEOUT_MS) { chapters(manga) }?.map { it.chapterNumber }?.filter { it.isFinite() && it > 0f }?.distinct()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (numbers.isNullOrEmpty()) return null
        val latest = numbers.max()
        val read = maxOf(
            db.historyDao().getHistoryOnce(manga.key)?.chapterNumber ?: 0f,
            db.historyDao().getChapterProgress(manga.key).first().maxOfOrNull { it.chapterNumber } ?: 0f
        )
        // The first sighting only records what is out; after that, what is above it is new.
        val added = if (before == null) 0 else numbers.count { it > before.latest && it > read }
        val waiting = if (before == null || read >= before.latest) 0 else before.newCount
        db.updatesDao().upsert(
            SeriesUpdateEntity(
                mangaId = manga.key,
                // Never lower: a source that drops a chapter for a while must not announce it again.
                latest = maxOf(latest, before?.latest ?: 0f),
                newCount = waiting + added,
                foundAt = if (added > 0) now() else before?.foundAt ?: 0L,
                checkedAt = now()
            )
        )
        return added
    }

    private companion object {
        const val PARALLEL = 4
        const val TIMEOUT_MS = 45_000L
    }
}
