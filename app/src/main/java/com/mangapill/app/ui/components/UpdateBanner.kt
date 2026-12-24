package com.mangapill.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mangapill.app.ui.theme.PurpleAccent
import com.mangapill.app.ui.theme.TextPrimary
import com.mangapill.app.ui.theme.TextSecondary

/** A newer release was found: its own strip above Home, like the offline notice. */
@Composable
fun UpdateBanner(version: String, onUpdate: () -> Unit, onLater: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(PurpleAccent.copy(alpha = 0.18f)).statusBarsPadding().padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Version $version is available", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Text(
            "Later", color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.clickable(onClick = onLater).minimumInteractiveComponentSize().padding(horizontal = 8.dp)
        )
        Text(
            "Update", color = PurpleAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.clickable(onClick = onUpdate).minimumInteractiveComponentSize().padding(horizontal = 8.dp)
        )
    }
}
