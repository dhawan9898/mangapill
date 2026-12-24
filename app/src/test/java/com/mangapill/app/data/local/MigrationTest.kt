package com.mangapill.app.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mangapill.app.data.model.Chapter
import com.mangapill.app.data.model.ReadingHistory
import com.mangapill.app.data.prefs.AppPrefs
import com.mangapill.app.data.repository.MangaRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Opens a database as version 1 of the app left it: nobody may lose their history or list to an update. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class MigrationTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase

    @Before fun installVersion1() {
        val file = ctx.getDatabasePath(NAME).also { it.parentFile!!.mkdirs() }
        val schema = JSONObject(File("schemas/com.mangapill.app.data.local.AppDatabase/1.json").readText()).getJSONObject("database")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            val tables = schema.getJSONArray("entities")
            for (i in 0 until tables.length()) {
                val t = tables.getJSONObject(i)
                old.execSQL(t.getString("createSql").replace("\${TABLE_NAME}", t.getString("tableName")))
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) old.execSQL(setup.getString(i))
            for (id in listOf("mangapill:1", "mangadex:2", "mangapill:3")) {
                old.execSQL("INSERT INTO mangas VALUES (?, ?, '', 'cover', 'synopsis', 'ONGOING', 7.5, 'Action,Drama', ?, 60, 1)", arrayOf(id, "Title $id", id.substringBefore(':')))
            }
            old.execSQL("INSERT INTO reading_history VALUES ('mangapill:1', 'c57', 57, 12, 60, 2000)")
            old.execSQL("INSERT INTO reading_history VALUES ('mangadex:2', 'x9', 9.5, 20, 100, 1000)")
            old.execSQL("INSERT INTO bookmarks VALUES ('mangapill:3', 'READING', 500)")
            old.version = 1
        }
        // Room checks the migrated tables against the entities when it opens them.
        db = Room.databaseBuilder(ctx, AppDatabase::class.java, NAME).addMigrations(*AppDatabase.MIGRATIONS).allowMainThreadQueries().build()
    }

    @After fun close() = db.close()

    @Test fun historyListAndTitlesAreKept() = runBlocking {
        val history = db.historyDao().getHistoryRows().first()
        assertEquals(listOf("mangapill:1", "mangadex:2"), history.map { it.manga.id })
        assertEquals(ReadingHistoryEntity("mangapill:1", "c57", 57f, 12, 60f, 2000), db.historyDao().getHistoryOnce("mangapill:1"))
        assertEquals(listOf("mangapill:3"), db.bookmarkDao().getBookmarkedMangas().first().map { it.id })
        assertEquals("synopsis", db.mangaDao().getMangaById("mangapill:3")!!.synopsis)
    }

    @Test fun ticksAreKeptAndReadingGoesOn() = runBlocking {
        val repo = MangaRepository(db, AppPrefs(ctx))
        val chapters = (60 downTo 1).map { Chapter("c$it", "1", it.toFloat()) }
        val before = (1..56).map { "c$it" }.toSet()
        assertEquals(before, repo.seriesProgress("mangapill", "1").first().readIds(chapters))
        assertEquals(12, repo.startPageOf("mangapill", "1", "c57"))

        repo.saveReadingHistory("mangapill", ReadingHistory("1", "c57", 57f, 20, 100f))
        repo.saveReadingHistory("mangapill", ReadingHistory("1", "c60", 60f, 1, 5f))
        assertEquals(before + "c57", repo.seriesProgress("mangapill", "1").first().readIds(chapters))
    }

    @Test fun savedTitlesStayInTheirCategoryUnchanged() = runBlocking {
        assertEquals(BookmarkEntity("mangapill:3", "READING", 500, 0), db.bookmarkDao().getBookmarkOnce("mangapill:3"))
        assertEquals(emptyList<SeriesUpdateEntity>(), db.updatesDao().getAll())
    }

    @Test fun finishedPlaceIsMigratedAsFinished() = runBlocking {
        val p = db.historyDao().getChapterProgress("mangadex:2").first().single()
        assertEquals(true to 9.5f, p.finished to p.chapterNumber)
    }

    private companion object { const val NAME = "upgrade_test" }
}
