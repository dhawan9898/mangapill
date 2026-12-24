package com.mangapill.app.data.update

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class AppUpdateCheckTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private var clock = 1_000_000_000L
    private var asked = 0
    private var reachable = true
    private val release = UpdateInfo("1.0.50", "Notes", "https://github.com/x/y.apk", 5L, "2026-12-24")

    private fun check(installed: String = "1.0.42") = AppUpdateCheck(ctx, installed, { clock }) {
        asked++
        if (!reachable) throw IOException("offline")
        release
    }

    @Test fun asksOnceADayAndKeepsWhatItFound() = runBlocking {
        val first = check()
        first.checkIfDue()
        first.checkIfDue()
        assertEquals(1, asked)
        assertEquals(release, first.available.value)
        // After a restart the notice is there without asking again.
        assertEquals(release, check().available.value)
        clock += 25 * 3_600_000L
        check().checkIfDue()
        assertEquals(2, asked)
    }

    @Test fun forgetsAReleaseOnceItIsInstalled() = runBlocking {
        check().checkIfDue()
        assertNull(check(installed = "1.0.50").available.value)
    }

    @Test fun aFailureIsTriedAgainAfterAnHourNotAtOnce() = runBlocking {
        reachable = false
        val c = check()
        c.checkIfDue()
        c.checkIfDue()
        assertEquals(1, asked)
        reachable = true
        clock += 2 * 3_600_000L
        c.checkIfDue()
        assertEquals(release, c.available.value)
    }

    @Test fun switchedOffItNeverAsks() = runBlocking {
        val c = check()
        c.setAutomatic(false)
        c.checkIfDue()
        assertEquals(0, asked)
    }

    @Test fun laterIsRememberedForThatVersion() {
        check().dismiss("1.0.50")
        assertEquals("1.0.50", check().dismissed.value)
    }
}
