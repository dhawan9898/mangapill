package com.mangapill.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast

/**
 * Links between the sibling apps: "Watch the anime" opens AniStream's search for the title
 * (anistream://search?q=...), and AniStream's "Read the manga" opens this app's search.
 */
object CrossApp {
    /** The search a mangapill://search?q= link asks for, or null. */
    fun searchFrom(intent: Intent?): String? {
        val uri = intent?.data ?: return null
        if (uri.scheme != "mangapill" || uri.host != "search") return null
        return uri.getQueryParameter("q")?.trim()?.takeIf { it.isNotEmpty() && it.length <= 120 }
    }

    /** Opens the Updates list in the library (the new-chapter notification). */
    const val UPDATES_LINK = "mangapill://updates"

    fun isUpdates(intent: Intent?): Boolean = intent?.data?.let { it.scheme == "mangapill" && it.host == "updates" } == true

    /** The reader route a mangapill://read?src=&manga=&chapter=&num= link asks for (the widget's rows). */
    fun readerFrom(intent: Intent?): String? {
        val uri = intent?.data ?: return null
        if (uri.scheme != "mangapill" || uri.host != "read") return null
        val src = uri.getQueryParameter("src")?.takeIf { it.isNotBlank() } ?: return null
        val manga = uri.getQueryParameter("manga")?.takeIf { it.isNotBlank() } ?: return null
        val chapter = uri.getQueryParameter("chapter")?.takeIf { it.isNotBlank() } ?: return null
        val num = uri.getQueryParameter("num")?.toFloatOrNull() ?: 0f
        return com.mangapill.app.ui.navigation.Routes.reader(src, manga, chapter, num)
    }

    fun watchAnime(context: Context, title: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("anistream://search?q=" + Uri.encode(title.take(120))))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, "Install AniStream to watch the anime", Toast.LENGTH_SHORT).show()
        }
    }
}
