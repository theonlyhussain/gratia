package com.gratia.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.gratia.music.ui.glass.GlassPreset
import com.gratia.music.ui.glass.LiquidGlassPillButton
import com.gratia.music.ui.glass.LiquidGlassSurface
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.ui.theme.Inter
import com.gratia.music.ui.theme.SpaceGrotesk

data class CreditPerson(
    val name: String,
    val roles: List<String>,
    val pictureUrl: String? = null,
)

@Composable
internal fun ContributorPortrait(
    name: String,
    pictureUrl: String?,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
) {
    val cleanUrl = pictureUrl?.takeIf { it.isNotBlank() }
    val initial = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    var loadFailed by remember(cleanUrl) { mutableStateOf(false) }

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(GratiaTheme.colors.surfaceHover)
            .border(0.75.dp, GratiaTheme.colors.glassBorder, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initial,
            fontFamily = SpaceGrotesk,
            fontWeight = FontWeight.Bold,
            fontSize = (size.value * 0.4f).sp,
            color = GratiaTheme.colors.textSecondary,
        )
        if (cleanUrl != null && !loadFailed) {
            val context = LocalContext.current
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(cleanUrl)
                    .crossfade(false)
                    .build(),
                contentDescription = name,
                contentScale = ContentScale.Crop,
                onError = { loadFailed = true },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
fun CreditsCard(
    credits: List<CreditPerson>,
    onShowAllClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val validCredits = remember(credits) {
        credits.filter { it.name.isNotBlank() && it.roles.isNotEmpty() }
    }
    if (validCredits.isEmpty()) return

    LiquidGlassSurface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(32.dp),
        preset = GlassPreset.PANEL_CARD,
        normalBackgroundColor = GratiaTheme.colors.surface,
    ) {
        Column(
            modifier = Modifier.padding(24.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Credits",
                    fontFamily = SpaceGrotesk,
                    fontWeight = FontWeight.Bold,
                    fontSize = 20.sp,
                    color = GratiaTheme.colors.textPrimary,
                )
                if (validCredits.size > 5) {
                    LiquidGlassPillButton(
                        text = "Show all",
                        onClick = onShowAllClick,
                        shape = CircleShape,
                        preset = GlassPreset.HEADER_CONTROL,
                        normalBackgroundColor = GratiaTheme.colors.surfaceHover,
                        contentColor = GratiaTheme.colors.textPrimary,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
            }

            // Show top 5 verified credits initially
            val visibleCredits = remember(validCredits) { validCredits.take(5) }

            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                visibleCredits.forEach { person ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ContributorPortrait(
                            name = person.name,
                            pictureUrl = person.pictureUrl,
                            size = 40.dp,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = person.name,
                                fontFamily = Inter,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                color = GratiaTheme.colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = person.roles.joinToString(" • "),
                                fontFamily = Inter,
                                fontWeight = FontWeight.Normal,
                                fontSize = 13.sp,
                                color = GratiaTheme.colors.textSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
