package com.mangapill.app.ui.screens.reader

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** How a page is sized in the paged modes. */
enum class PageFit(val label: String) {
    SCREEN("Whole page"),
    /** As wide as the screen; a tall page scrolls up and down. */
    WIDTH("Fit width"),
    /** As tall as the screen; a wide page scrolls sideways. */
    HEIGHT("Fit height")
}

/** When the paged modes show two pages side by side (with "Whole page" fit). */
enum class TwoPages(val label: String) {
    LANDSCAPE("In landscape"),
    ALWAYS("Always"),
    NEVER("Never")
}

/** The reader's comfort settings, kept on this device. */
class ReaderPrefs private constructor(context: Context) {
    private val sp = context.getSharedPreferences("mangapill_reader", Context.MODE_PRIVATE)

    private val _pageFit = MutableStateFlow(PageFit.entries.firstOrNull { it.name == sp.getString("page_fit", null) } ?: PageFit.SCREEN)
    val pageFit: StateFlow<PageFit> = _pageFit

    private val _twoPages = MutableStateFlow(TwoPages.entries.firstOrNull { it.name == sp.getString("two_pages", null) } ?: TwoPages.LANDSCAPE)
    val twoPages: StateFlow<TwoPages> = _twoPages

    private val _coverAlone = MutableStateFlow(sp.getBoolean("cover_alone", true))
    /** Two pages: the first page stands alone, so later pairs match the printed book. */
    val coverAlone: StateFlow<Boolean> = _coverAlone

    private val _volumeKeys = MutableStateFlow(sp.getBoolean("volume_keys", false))
    val volumeKeys: StateFlow<Boolean> = _volumeKeys

    private val _continuous = MutableStateFlow(sp.getBoolean("continuous", true))
    /** Webtoon mode carries straight on into the next chapter. */
    val continuous: StateFlow<Boolean> = _continuous

    private val _brightness = MutableStateFlow(sp.getFloat("brightness", SYSTEM_BRIGHTNESS))
    /** 0.01 to 1 while reading, or [SYSTEM_BRIGHTNESS] to leave the phone's own. */
    val brightness: StateFlow<Float> = _brightness

    fun setPageFit(fit: PageFit) {
        _pageFit.value = fit
        sp.edit().putString("page_fit", fit.name).apply()
    }

    fun setTwoPages(value: TwoPages) {
        _twoPages.value = value
        sp.edit().putString("two_pages", value.name).apply()
    }

    fun setCoverAlone(on: Boolean) {
        _coverAlone.value = on
        sp.edit().putBoolean("cover_alone", on).apply()
    }

    fun setVolumeKeys(on: Boolean) {
        _volumeKeys.value = on
        sp.edit().putBoolean("volume_keys", on).apply()
    }

    fun setContinuous(on: Boolean) {
        _continuous.value = on
        sp.edit().putBoolean("continuous", on).apply()
    }

    fun setBrightness(value: Float) {
        val next = if (value < 0f) SYSTEM_BRIGHTNESS else value.coerceIn(MIN_BRIGHTNESS, 1f)
        _brightness.value = next
        sp.edit().putFloat("brightness", next).apply()
    }

    companion object {
        const val SYSTEM_BRIGHTNESS = -1f
        const val MIN_BRIGHTNESS = 0.01f

        @Volatile private var instance: ReaderPrefs? = null
        private var owner: Context? = null

        /** One per application, so every screen sees a change at once. */
        @Synchronized
        fun get(context: Context): ReaderPrefs {
            val app = context.applicationContext
            instance?.takeIf { owner === app }?.let { return it }
            return ReaderPrefs(app).also { instance = it; owner = app }
        }
    }
}
