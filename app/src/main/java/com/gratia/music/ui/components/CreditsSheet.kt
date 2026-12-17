package com.gratia.music.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratia.music.ui.glass.GlassPreset
import com.gratia.music.ui.glass.LiquidGlassSurface
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.ui.theme.Inter
import com.gratia.music.ui.theme.SpaceGrotesk

private val CANONICAL_ROLE_GROUP_ORDER = listOf(
    "Performers",
    "Composer",
    "Lyrics",
    "Songwriter",
    "Producer",
    "Arranger",
    "Recording Engineer",
    "Mixing Engineer",
    "Mastering Engineer",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreditsSheet(
    credits: List<CreditPerson>,
    sources: List<String> = emptyList(),
    onDismiss: () -> Unit
) {
    val groupedByRole = rememberGroupedCredits(credits)
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val listState = rememberLazyListState()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = com.gratia.music.ui.glass.LiquidGlassOverlayContainerColor(GratiaTheme.colors.background),
        dragHandle = { BottomSheetDefaults.DragHandle(color = GratiaTheme.colors.surfaceHover) },
        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
        ) {
            Text(
                text = "Track Credits",
                fontFamily = SpaceGrotesk,
                fontWeight = FontWeight.Bold,
                fontSize = 22.sp,
                color = GratiaTheme.colors.textPrimary,
                modifier = Modifier
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 10.dp)
            )

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("credits_sheet_list"),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(groupedByRole, key = { it.first }) { (roleGroup, people) ->
                    LiquidGlassSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        preset = GlassPreset.PANEL_CARD,
                        useBackdropCapture = false,
                        normalBackgroundColor = GratiaTheme.colors.surface,
                        normalBorderWidth = 0.75.dp,
                        normalBorderColor = GratiaTheme.colors.glassBorder,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = roleGroup,
                                fontFamily = Inter,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp,
                                color = GratiaTheme.colors.textSecondary,
                            )
                            people.forEach { person ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    ContributorPortrait(
                                        name = person.name,
                                        pictureUrl = person.pictureUrl,
                                        size = 32.dp,
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = person.name,
                                            fontFamily = Inter,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 14.sp,
                                            color = GratiaTheme.colors.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (person.roles.size > 1) {
                                            Text(
                                                text = person.roles.joinToString(" • "),
                                                fontFamily = Inter,
                                                fontSize = 11.sp,
                                                color = GratiaTheme.colors.textSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (sources.isNotEmpty()) {
                    item(key = "credits_source_attribution") {
                        val attribution = sources.joinToString(", ") { src ->
                            if (src.equals("Credits.fm", ignoreCase = true)) "Credits.fm (CC-BY-4.0)" else src
                        }
                        Text(
                            text = "Source: $attribution",
                            fontFamily = Inter,
                            fontSize = 12.sp,
                            color = GratiaTheme.colors.textSecondary.copy(alpha = 0.8f),
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun rememberGroupedCredits(credits: List<CreditPerson>): List<Pair<String, List<CreditPerson>>> {
    return remember(credits) {
        val grouped = LinkedHashMap<String, LinkedHashMap<String, CreditPerson>>()
        credits.forEach { person ->
            val cleanName = person.name.trim()
            if (cleanName.isBlank()) return@forEach
            val key = cleanName.lowercase()
            person.roles.forEach { role ->
                val cleanRole = role.trim()
                if (cleanRole.isNotBlank()) {
                    val bucket = grouped.getOrPut(cleanRole) { LinkedHashMap() }
                    val existing = bucket[key]
                    if (existing == null) {
                        bucket[key] = person.copy(name = cleanName)
                    } else {
                        val mergedRoles = (existing.roles + person.roles).map { it.trim() }.filter { it.isNotBlank() }.distinct()
                        bucket[key] = existing.copy(
                            roles = mergedRoles,
                            pictureUrl = existing.pictureUrl ?: person.pictureUrl,
                        )
                    }
                }
            }
        }
        grouped.entries
            .sortedWith(
                compareBy<Map.Entry<String, LinkedHashMap<String, CreditPerson>>> { entry ->
                    val idx = CANONICAL_ROLE_GROUP_ORDER.indexOf(entry.key)
                    if (idx >= 0) idx else Int.MAX_VALUE
                }.thenBy { it.key }
            )
            .map { it.key to it.value.values.toList() }
    }
}
