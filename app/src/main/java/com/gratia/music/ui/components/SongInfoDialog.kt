package com.gratia.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratia.music.data.model.SongEntity
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.ui.theme.Inter
import com.gratia.music.ui.theme.SpaceGrotesk
import com.gratia.music.ui.player.formatTime

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongInfoDialog(
    song: SongEntity,
    durationMsOverride: Long? = null,
    onDismiss: () -> Unit
) {
    val effectiveDurationMs = if (song.durationMs > 0L) song.durationMs else (durationMsOverride ?: 0L)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                "Song Info",
                fontFamily = SpaceGrotesk,
                fontWeight = FontWeight.Bold,
                color = GratiaTheme.colors.textPrimary
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                InfoItem("Title", song.title)
                InfoItem("Artist", song.artist)
                InfoItem("Album", song.album?.takeIf { it.isNotBlank() } ?: "Single")
                if (effectiveDurationMs > 0L || !song.storagePath.isNullOrBlank()) {
                    HorizontalDivider(color = GratiaTheme.colors.glassBorder)
                }
                if (effectiveDurationMs > 0L) {
                    InfoItem("Duration", formatTime(effectiveDurationMs))
                }
                song.storagePath?.takeIf { it.isNotBlank() }?.let { path ->
                    InfoItem("File Path", path)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                colors = ButtonDefaults.textButtonColors(contentColor = GratiaTheme.colors.accent)
            ) {
                Text("Close", fontFamily = Inter, fontWeight = FontWeight.SemiBold)
            }
        },
        containerColor = com.gratia.music.ui.glass.LiquidGlassOverlayContainerColor(GratiaTheme.colors.surface),
        shape = RoundedCornerShape(16.dp)
    )
}

@Composable
private fun InfoItem(label: String, value: String) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            fontFamily = Inter,
            fontSize = 11.sp,
            color = GratiaTheme.colors.textSecondary,
            fontWeight = FontWeight.Medium
        )
        Text(
            text = value,
            fontFamily = Inter,
            fontSize = 14.sp,
            color = GratiaTheme.colors.textPrimary,
            modifier = Modifier.padding(top = 2.dp)
        )
    }
}
