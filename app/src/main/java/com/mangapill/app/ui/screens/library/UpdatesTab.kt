package com.mangapill.app.ui.screens.library

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mangapill.app.MangapillApp
import com.mangapill.app.data.model.Manga
import com.mangapill.app.data.repository.MangaRepository
import com.mangapill.app.data.repository.SeriesUpdate
import com.mangapill.app.data.updates.UpdateCheck
import com.mangapill.app.data.updates.UpdateNotifications
import com.mangapill.app.ui.components.MangaCover
import com.mangapill.app.ui.components.PillButton
import com.mangapill.app.ui.components.glass.liquidGlass
import com.mangapill.app.ui.navigation.bottomContentPadding
import com.mangapill.app.ui.screens.details.formatChapterNumber
import com.mangapill.app.ui.theme.PurpleAccent
import com.mangapill.app.ui.theme.TextMuted
import com.mangapill.app.ui.theme.TextPrimary
import com.mangapill.app.ui.theme.TextSecondary
import kotlinx.coroutines.launch

/** New chapters of the series saved as Reading or Planned, with a button to look for them now. */
@Composable
internal fun UpdatesTab(repository: MangaRepository, updates: List<SeriesUpdate>, onMangaSelect: (Manga) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as MangapillApp
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var checkedAt by remember { mutableStateOf(repository.prefs.updatesCheckedAt) }
    var result by remember { mutableStateOf<UpdateCheck?>(null) }
    val askForNotifications = rememberNotificationRequest()

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = bottomContentPadding()),
        modifier = Modifier.fillMaxSize()
    ) {
        item(key = "check") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    checkStatus(checking, result, checkedAt),
                    color = TextSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f).padding(end = 10.dp)
                )
                PillButton("Check now", onClick = {
                    if (!checking) {
                        checking = true
                        scope.launch {
                            try {
                                val done = app.updates.check()
                                result = done
                                if (!done.offline) {
                                    checkedAt = System.currentTimeMillis()
                                    repository.prefs.updatesCheckedAt = checkedAt
                                }
                            } finally {
                                checking = false
                            }
                        }
                    }
                })
            }
        }
        if (askForNotifications != null && repository.prefs.notifyNewChapters.value) {
            item(key = "notifications") {
                Row(
                    Modifier.fillMaxWidth().liquidGlass(RoundedCornerShape(18.dp), 0.06f).padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Get a notification when a new chapter is out.", color = TextPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f).padding(end = 10.dp))
                    PillButton("Turn on", askForNotifications)
                }
            }
        }
        if (updates.isEmpty()) {
            item(key = "empty") {
                Column(Modifier.fillMaxWidth().padding(top = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("No new chapters", color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "Titles saved in My List as Reading or Planned are checked. New chapters show up here.",
                        color = TextSecondary, fontSize = 13.sp, lineHeight = 18.sp,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }
        }
        items(updates, key = { it.manga.key }) { update ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .liquidGlass(RoundedCornerShape(18.dp), 0.06f)
                    .clickable { onMangaSelect(update.manga) }
                    .padding(start = 10.dp, top = 10.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.width(56.dp).height(82.dp).clip(RoundedCornerShape(10.dp))) {
                    MangaCover(update.manga, Modifier.fillMaxSize())
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(update.manga.title, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${UpdateNotifications.countText(update.count)} · up to Ch. ${formatChapterNumber(update.latest)}",
                        color = PurpleAccent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold
                    )
                    Text(DateUtils.getRelativeTimeSpanString(update.foundAt).toString(), color = TextMuted, fontSize = 11.sp)
                }
                IconButton(onClick = { scope.launch { repository.dismissUpdate(update.manga) } }) {
                    Icon(Icons.Default.Close, contentDescription = "Dismiss ${update.manga.title}", tint = TextMuted, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

private fun checkStatus(checking: Boolean, result: UpdateCheck?, checkedAt: Long): String = when {
    checking -> "Checking…"
    result?.offline == true -> "No connection. Try again when you are online."
    result != null && result.failed > 0 -> "Checked ${result.checked} titles. ${result.failed} did not answer."
    checkedAt == 0L -> "Not checked yet"
    else -> "Last check: ${DateUtils.getRelativeTimeSpanString(checkedAt)}"
}
