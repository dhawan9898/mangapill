package com.mangapill.app.data.repository

import com.mangapill.app.data.RemoteSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SourceHealthTest {
    @Test
    fun statesFollowRecentAnswers() {
        assertEquals(SourceHealth.State.UNKNOWN, SourceHealth().state)
        assertEquals(SourceHealth.State.FAILING, SourceHealth().record(false, 0).record(false, 0).state)
        assertEquals(SourceHealth.State.WORKING, SourceHealth().record(true, 900).record(false, 0).state)
        assertEquals(SourceHealth.State.SLOW, SourceHealth().record(true, 12_000).state)
    }

    @Test
    fun remoteKillSwitchKeepsValidIdsOnly() {
        assertEquals(setOf("mangadex", "asura_scans"), RemoteSources.parse("""{"disabledSources":["mangadex","asura_scans","bad id!",""]}"""))
        assertEquals(emptySet<String>(), RemoteSources.parse("""{}"""))
        assertNull(RemoteSources.parse("not json"))
    }
}
