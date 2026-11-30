package com.mangapill.app.data.repository

/** Settings → Source status: how one source has answered this session. Same reading as the web apps. */
data class SourceHealth(val ok: Int = 0, val failed: Int = 0, val lastMs: Long = 0) {
    enum class State(val label: String) { WORKING("Working"), SLOW("Slow"), FAILING("Not answering"), UNKNOWN("Not tried yet") }

    val state: State
        get() {
            val total = ok + failed
            return when {
                total == 0 -> State.UNKNOWN
                ok == 0 && failed >= 2 -> State.FAILING
                total >= 3 && ok.toDouble() / total < 0.3 -> State.FAILING
                ok > 0 && lastMs > 8000 -> State.SLOW
                ok > 0 -> State.WORKING
                else -> State.UNKNOWN
            }
        }

    fun record(success: Boolean, ms: Long): SourceHealth =
        if (success) copy(ok = ok + 1, lastMs = ms) else copy(failed = failed + 1)
}
