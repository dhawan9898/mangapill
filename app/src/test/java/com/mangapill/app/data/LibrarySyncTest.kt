package com.mangapill.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mangapill.app.data.local.AppDatabase
import com.mangapill.app.data.local.BookmarkEntity
import com.mangapill.app.data.local.MangaEntity
import com.mangapill.app.data.local.ReadingHistoryEntity
import com.mangapill.app.data.opds.OpdsServer
import com.mangapill.app.data.prefs.AppPrefs
import com.mangapill.app.data.sync.AccountChange
import com.mangapill.app.data.sync.CloudSync
import com.mangapill.app.data.sync.LibrarySync
import com.mangapill.app.data.sync.SealedStore
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The library as it is synced, on a real database: personal servers keep working and stay private. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class LibrarySyncTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
    private val prefs = AppPrefs(ctx)
    private val cloud = FakeCloud()
    private val root = "http://192.168.1.5:5000/api/opds/SECRETKEY1"
    private val series = "opds-t1:s:$root/series/3"
    private val chapter = "p:20:$root/image?chapterId=9&pageNumber={pageNumber}"

    @After fun close() { prefs.opdsServers.value.forEach { prefs.removeOpdsServer(it.id) }; db.close() }

    private fun sync() = LibrarySync.create(ctx, "https://p.test", "k".repeat(40), db, prefs, client = OkHttpClient.Builder().addInterceptor(cloud).build())

    private suspend fun addSeries(id: String = series, chapterId: String = chapter, at: Long = 5) {
        db.mangaDao().insertManga(MangaEntity(id, "Berserk", id.substringAfter(':'), "$root/cover?apiKey=SECRETKEY1", "", "ONGOING", 0f, "", id.substringBefore(':'), 0f))
        db.historyDao().upsertHistory(ReadingHistoryEntity(id, chapterId, 1f, 3, 0f, at))
        db.bookmarkDao().upsertBookmark(BookmarkEntity(id, "READING", at))
    }

    private fun assertNoKeyInTheCloud() = cloud.rows.values.forEach { assertFalse(it.data.toString(), "SECRETKEY1" in it.data.toString() || "192.168" in it.data.toString()) }

    @Test fun nothingAboutAPersonalServersAddressIsUploaded() = runBlocking {
        prefs.saveOpdsServer(OpdsServer("t1", "K", root))
        addSeries()
        // Another source's chapter that was borrowed from the personal server.
        db.historyDao().upsertHistory(ReadingHistoryEntity("mangadex:1", "m|opds-t1|$chapter", 2f, 1, 0f, 6))
        sync().signIn("me@b.c", "right")
        assertEquals(4, cloud.rows.size)
        assertNoKeyInTheCloud()
        assertEquals("the phone keeps the real ids", chapter, db.historyDao().getHistoryOnce(series)!!.chapterId)
    }

    @Test fun rowsUploadedByAnOlderVersionAreCleanedWithoutLosingAnything() = runBlocking {
        prefs.saveOpdsServer(OpdsServer("t1", "K", root))
        addSeries()
        val history = """[{"mangaId":"$series","chapterId":"$chapter","chapterNumber":1,"lastReadPage":3,"scrollPercentage":0,"lastReadAt":5}]"""
        val bookmarks = """[{"mangaId":"$series","status":"READING","addedAt":5}]"""
        cloud.put("me", "history", JSONArray(history)); cloud.put("me", "bookmarks", JSONArray(bookmarks))
        cloud.put("me", "titles", JSONObject().put(series, JSONObject().put("id", series).put("title", "Berserk").put("coverImage", "$root/cover")))
        val sp = ctx.getSharedPreferences("mangapill_cloud", Context.MODE_PRIVATE)
        sp.edit().putString("cloud_base", """{"user":"me","state":{"history":$history,"bookmarks":$bookmarks}}""")
            .putString("cloud_session", """{"access":"me","refresh":"r","expires":${System.currentTimeMillis() + 3_600_000},"user":"me","email":"me@b.c"}""").commit()
        val sync = sync()
        sync.syncNow()
        assertNull(sync.status.value.error)
        assertNoKeyInTheCloud()
        assertEquals(1, (cloud.data("me", "history") as JSONArray).length())
        assertEquals(chapter, db.historyDao().getHistoryOnce(series)!!.chapterId)
        assertEquals(listOf(series), db.bookmarkDao().getAllBookmarks().map { it.mangaId })
        // Once clean it stays quiet: the next sync has nothing to write.
        cloud.calls.clear(); sync.syncNow()
        assertEquals(listOf("GET /rest/v1/user_data"), cloud.calls)
    }

    @Test fun anotherDeviceGetsTheTitleButNotTheAddress() = runBlocking {
        cloud.put("me", "history", LibrarySync.upgrade("history", JSONArray("""[{"mangaId":"$series","chapterId":"$chapter","chapterNumber":1,"lastReadAt":5}]"""))!!)
        cloud.put("me", "titles", LibrarySync.upgrade("titles", JSONObject().put(series, JSONObject().put("id", series).put("title", "Berserk").put("sourceId", "opds-t1")))!!)
        val sync = sync()
        sync.signIn("me@b.c", "right")
        val row = db.historyDao().getAllHistory().single()
        assertFalse("SECRETKEY1" in row.mangaId + row.chapterId)
        assertEquals("Berserk", db.mangaDao().getMangaById(row.mangaId)!!.title)
        // This is the device with the server after all (it was updated last): the ids become real again.
        prefs.saveOpdsServer(OpdsServer("t1", "K", root))
        sync.syncNow()
        val restored = db.historyDao().getAllHistory().single()
        assertEquals(series, restored.mangaId)
        assertEquals(chapter, restored.chapterId)
        assertEquals("s:$root/series/3", db.mangaDao().getMangaById(series)!!.slug)
        assertNoKeyInTheCloud()
    }

    @Test fun switchingAccountsAndBackBringsTheServersHistoryBack() = runBlocking {
        prefs.saveOpdsServer(OpdsServer("t1", "K", root))
        addSeries()
        val sync = sync()
        sync.signIn("me@b.c", "right"); sync.signOut()
        sync.signIn("other@b.c", "right"); sync.resolveAccountChange(AccountChange.REPLACE)
        assertTrue(db.historyDao().getAllHistory().isEmpty() && db.bookmarkDao().getAllBookmarks().isEmpty())
        sync.signOut(); sync.signIn("me@b.c", "right")
        assertEquals(series to chapter, db.historyDao().getAllHistory().single().let { it.mangaId to it.chapterId })
    }

    @Test fun aSeriesMovedElsewhereLosesItsPlaceButNotItsTicks() = runBlocking {
        db.mangaDao().insertMangas(listOf("s:m", "t:m").map { MangaEntity(it, "Berserk", "m", "", "", "ONGOING", 0f, "", it.substringBefore(':'), 0f) })
        db.historyDao().upsertHistory(ReadingHistoryEntity("s:m", "c3", 3f, 1, 0f, 5))
        val moved = JSONObject().put("mangaId", "t:m").put("chapterId", "d3").put("chapterNumber", 3.0).put("lastReadAt", 9)
        LibrarySync.write(db, prefs, mapOf("history" to JSONArray().put(moved), "bookmarks" to JSONArray(), "titles" to JSONObject()))
        assertNull(db.historyDao().getHistoryOnce("s:m"))
        assertEquals("what came before the place stays read", 3f, db.historyDao().getReadMarkOnce("s:m")!!.readBelow)
        assertEquals(listOf("c3"), db.historyDao().getAllChapterProgress().filter { it.mangaId == "s:m" }.map { it.chapterId })
    }

    @Test fun aServerAddedAgainWithANewKeyKeepsItsId() {
        prefs.saveOpdsServer(OpdsServer("t1", "K", root))
        prefs.removeOpdsServer("t1")
        val again = prefs.reconnected(OpdsServer("zz", "Mine", "http://192.168.1.5:5000/api/opds/NEWKEY22"))
        assertEquals("t1" to root, again.id to again.idUrl)
        assertEquals("another server is a new one", "zz", prefs.reconnected(OpdsServer("zz", "X", "http://10.0.0.2/opds")).id)
        prefs.saveOpdsServer(again)
        assertEquals("in use: a second one is new", "zz", prefs.reconnected(OpdsServer("zz", "X", root)).id)
        assertEquals("survives a restart", root, AppPrefs(ctx).opdsServers.value.single().idUrl)
    }

    @Test fun signInTokensAreEncryptedAndOldOnesConverted() {
        val sp = ctx.getSharedPreferences("sealed", Context.MODE_PRIVATE)
        sp.edit().putString(CloudSync.SESSION, "token").putString("cloud_base", "{}").commit()
        val seal = { s: String -> "enc1:" + s.reversed() }
        val open = { s: String -> s.removePrefix("enc1:").reversed() }
        val store = SealedStore(sp, setOf(CloudSync.SESSION), seal, open)
        assertEquals("enc1:nekot", sp.getString(CloudSync.SESSION, null))
        assertEquals("token", store.get(CloudSync.SESSION))
        assertEquals("{}", store.get("cloud_base"))
        store.set(CloudSync.SESSION, null)
        assertNull(store.get(CloudSync.SESSION))
        // A phone without a working keystore keeps its sign-in.
        val broken = SealedStore(sp, setOf(CloudSync.SESSION), { "" }, open)
        broken.set(CloudSync.SESSION, "token2")
        assertEquals("token2", sp.getString(CloudSync.SESSION, null))
    }
}
