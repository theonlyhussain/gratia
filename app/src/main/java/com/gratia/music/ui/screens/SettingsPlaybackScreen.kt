package com.gratia.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.gratia.music.data.SettingsDataStore
import com.gratia.music.ui.LocalBottomPadding
import com.gratia.music.ui.components.AppleLargeTitleHeader
import com.gratia.music.ui.components.GratiaText
import com.gratia.music.ui.glass.GlassPreset
import com.gratia.music.ui.glass.LiquidGlassOverlayContainerColor
import com.gratia.music.ui.glass.LiquidGlassSurface
import com.gratia.music.ui.theme.GratiaTheme
import kotlinx.coroutines.launch

@Composable
fun SettingsPlaybackScreen(
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settingsDataStore = remember { SettingsDataStore(context) }

    val crossfadeDurationMs by settingsDataStore.crossfadeDurationFlow.collectAsState(initial = 4000)

    val bottomInset = LocalBottomPadding.current
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(GratiaTheme.colors.background)
            .statusBarsPadding(),
        contentPadding = PaddingValues(bottom = bottomInset + GratiaTheme.spacing.heroLarge)
    ) {
        item(key = "playback_header") {
            AppleLargeTitleHeader(
                title = "Playback",
                onBack = onNavigateBack
            )
            Spacer(Modifier.height(8.dp))
        }

        item(key = "crossfade_section") {
            GratiaText(
                text = "CROSSFADE",
                style = GratiaTheme.typography.caption,
                color = GratiaTheme.colors.textSecondary,
                modifier = Modifier.padding(start = 32.dp, bottom = 8.dp)
            )

            LiquidGlassSurface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                shape = RoundedCornerShape(18.dp),
                preset = GlassPreset.PANEL_CARD,
                useBackdropCapture = false,
                normalBackgroundColor = GratiaTheme.colors.surface,
                normalBorderWidth = 0.75.dp,
                normalBorderColor = GratiaTheme.colors.glassBorder,
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        GratiaText(
                            text = "Crossfade Duration",
                            style = GratiaTheme.typography.body,
                            color = GratiaTheme.colors.textPrimary
                        )
                        GratiaText(
                            text = if (crossfadeDurationMs == 0) "Off" else "${crossfadeDurationMs / 1000}s",
                            style = GratiaTheme.typography.body,
                            color = GratiaTheme.colors.textSecondary
                        )
                    }

                    Spacer(Modifier.height(8.dp))

                    Slider(
                        value = crossfadeDurationMs.toFloat(),
                        onValueChange = { newValue ->
                            scope.launch {
                                settingsDataStore.setCrossfadeDuration(newValue.toInt())
                            }
                        },
                        valueRange = 0f..15000f,
                        steps = 14, // 15 seconds total, 1 second intervals (0, 1000, 2000, ..., 15000)
                        colors = SliderDefaults.colors(
                            thumbColor = GratiaTheme.colors.textPrimary,
                            activeTrackColor = GratiaTheme.colors.accent,
                            inactiveTrackColor = GratiaTheme.colors.surfaceHover
                        )
                    )

                    GratiaText(
                        text = "Smoothly transition between songs by fading out the current song and fading in the next one.",
                        style = GratiaTheme.typography.caption,
                        color = GratiaTheme.colors.textSecondary
                    )
                }
            }
        }

        // --- AUTOPLAY (the session default) ---
        item(key = "autoplay_section") {
            Spacer(Modifier.height(24.dp))

            GratiaText(
                text = "AUTOPLAY",
                style = GratiaTheme.typography.caption,
                color = GratiaTheme.colors.textSecondary,
                modifier = Modifier.padding(start = 32.dp, bottom = 8.dp)
            )

            val autoplayDefault by settingsDataStore.autoplayDefaultFlow.collectAsState(initial = true)

            LiquidGlassSurface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                shape = RoundedCornerShape(18.dp),
                preset = GlassPreset.PANEL_CARD,
                useBackdropCapture = false,
                normalBackgroundColor = GratiaTheme.colors.surface,
                normalBorderWidth = 0.75.dp,
                normalBorderColor = GratiaTheme.colors.glassBorder,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            scope.launch {
                                settingsDataStore.setAutoplayDefault(!autoplayDefault)
                            }
                        }
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        GratiaText(
                            text = "AutoPlay",
                            style = GratiaTheme.typography.body,
                            color = GratiaTheme.colors.textPrimary
                        )
                        Spacer(Modifier.height(2.dp))
                        GratiaText(
                            text = "Automatically play similar music after the queue, when playback starts from a remote source. The ∞ button in the player controls the current session; this is the default it starts from.",
                            style = GratiaTheme.typography.caption,
                            color = GratiaTheme.colors.textSecondary
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = autoplayDefault,
                        onCheckedChange = { enabled ->
                            scope.launch {
                                settingsDataStore.setAutoplayDefault(enabled)
                            }
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = GratiaTheme.colors.background,
                            checkedTrackColor = GratiaTheme.colors.accent,
                            uncheckedThumbColor = GratiaTheme.colors.textSecondary,
                            uncheckedTrackColor = GratiaTheme.colors.surfaceHover
                        )
                    )
                }
            }
        }

        // --- STREAMING QUALITY (the original per-network model) ---
        item(key = "streaming_quality_section") {
            Spacer(Modifier.height(24.dp))

            GratiaText(
                text = "STREAMING QUALITY",
                style = GratiaTheme.typography.caption,
                color = GratiaTheme.colors.textSecondary,
                modifier = Modifier.padding(start = 32.dp, bottom = 8.dp)
            )

            val wifiQuality by settingsDataStore.wifiQualityFlow.collectAsState(initial = "BEST")
            val mobileQuality by settingsDataStore.mobileQualityFlow.collectAsState(initial = "NORMAL")
            val isMetered = com.gratia.music.data.network.NetworkMonitor.isMetered()
            val activeTier = com.gratia.music.player.StreamingQualityPolicy.resolveForNetwork(
                isMetered = isMetered,
                wifiSetting = wifiQuality,
                mobileSetting = mobileQuality,
            )

            LiquidGlassSurface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                shape = RoundedCornerShape(18.dp),
                preset = GlassPreset.PANEL_CARD,
                useBackdropCapture = false,
                normalBackgroundColor = GratiaTheme.colors.surface,
                normalBorderWidth = 0.75.dp,
                normalBorderColor = GratiaTheme.colors.glassBorder,
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    QualitySettingRow(
                        label = "On Wi-Fi",
                        current = wifiQuality,
                        onSelect = { scope.launch { settingsDataStore.setWifiQuality(it) } }
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 12.dp),
                        color = GratiaTheme.colors.glassBorder,
                    )
                    QualitySettingRow(
                        label = "On Mobile Data",
                        current = mobileQuality,
                        onSelect = { scope.launch { settingsDataStore.setMobileQuality(it) } }
                    )
                    Spacer(Modifier.height(10.dp))
                    GratiaText(
                        text = if (isMetered) {
                            "Active network: Mobile / Metered (${activeTier.label}). Applied to remote streams; local and downloaded tracks always play from disk."
                        } else {
                            "Active network: Wi-Fi / Unmetered (${activeTier.label}). Applied to remote streams; local and downloaded tracks always play from disk."
                        },
                        style = GratiaTheme.typography.caption,
                        color = GratiaTheme.colors.textSecondary
                    )
                }
            }
        }

        // --- BETTER-RENDITION SOURCES ---
        item(key = "sources_section") {
            Spacer(Modifier.height(24.dp))

            GratiaText(
                text = "SOURCES",
                style = GratiaTheme.typography.caption,
                color = GratiaTheme.colors.textSecondary,
                modifier = Modifier.padding(start = 32.dp, bottom = 8.dp)
            )

            val jioSaavnEnabled by settingsDataStore.jioSaavnEnabledFlow.collectAsState(initial = false)

            LiquidGlassSurface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                shape = RoundedCornerShape(18.dp),
                preset = GlassPreset.PANEL_CARD,
                useBackdropCapture = false,
                normalBackgroundColor = GratiaTheme.colors.surface,
                normalBorderWidth = 0.75.dp,
                normalBorderColor = GratiaTheme.colors.glassBorder,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            scope.launch {
                                settingsDataStore.setJioSaavnEnabled(!jioSaavnEnabled)
                            }
                        }
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        GratiaText(
                            text = "JioSaavn better renditions",
                            style = GratiaTheme.typography.body,
                            color = GratiaTheme.colors.textPrimary
                        )
                        Spacer(Modifier.height(2.dp))
                        GratiaText(
                            text = "Look for a higher-bitrate AAC copy of the same recording while it plays. Never downgrades, never a sound \"enhancer\".",
                            style = GratiaTheme.typography.caption,
                            color = GratiaTheme.colors.textSecondary
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = jioSaavnEnabled,
                        onCheckedChange = { enabled ->
                            scope.launch {
                                settingsDataStore.setJioSaavnEnabled(enabled)
                            }
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = GratiaTheme.colors.background,
                            checkedTrackColor = GratiaTheme.colors.accent,
                            uncheckedThumbColor = GratiaTheme.colors.textSecondary,
                            uncheckedTrackColor = GratiaTheme.colors.surfaceHover
                        )
                    )
                }
            }
        }

    }
}

/**
 * Playback diagnostics for the currently playing remote track — the "stats for
 * nerds" view that makes the source-selection system verifiable: which source
 * is serving the track, what the decoder reports, and what the resolver
 * promised. Developer aid only.
 */
@Composable
fun PlaybackDiagnosticsCard(
    source: com.gratia.music.provider.PlaybackSource?,
    audioFormat: com.gratia.music.player.AudioFormatInfo?,
    modifier: Modifier = Modifier,
) {
    if (source == null && audioFormat == null) return
    LiquidGlassSurface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        shape = RoundedCornerShape(18.dp),
        preset = GlassPreset.PANEL_CARD,
        useBackdropCapture = false,
        normalBackgroundColor = GratiaTheme.colors.surface,
        normalBorderWidth = 0.75.dp,
        normalBorderColor = GratiaTheme.colors.glassBorder,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            GratiaText(
                text = "PLAYBACK DIAGNOSTICS",
                style = GratiaTheme.typography.caption,
                color = GratiaTheme.colors.textSecondary
            )
            source?.let {
                DiagnosticsRow("Source", "YouTube Music")
                DiagnosticsRow("Promised format", it.format ?: "unknown")
                DiagnosticsRow("Promised bitrate", it.bitrate?.let { b -> "$b kbps" } ?: "unreported")
            }
            audioFormat?.let {
                DiagnosticsRow("Decoder mime", it.mimeType ?: "unknown")
                DiagnosticsRow("Sample rate", "${it.sampleRate} Hz")
                DiagnosticsRow("Bit depth", if (it.bitDepth > 0) "${it.bitDepth}-bit" else "unreported")
                DiagnosticsRow("Decoder bitrate", if (it.bitrate > 0) "${it.bitrate / 1000} kbps" else "unreported")
            }
        }
    }
}

@Composable
private fun DiagnosticsRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        GratiaText(
            text = label,
            style = GratiaTheme.typography.caption,
            color = GratiaTheme.colors.textSecondary
        )
        GratiaText(
            text = value,
            style = GratiaTheme.typography.caption,
            color = GratiaTheme.colors.textPrimary
        )
    }
}

/** One per-network quality selector, offering only genuinely selectable tiers. */
@Composable
private fun QualitySettingRow(
    label: String,
    current: String,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedTier = com.gratia.music.player.StreamingQualityTier.fromSetting(current)

    Box(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable { expanded = true }
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                GratiaText(
                    text = label,
                    style = GratiaTheme.typography.body,
                    color = GratiaTheme.colors.textPrimary
                )
                GratiaText(
                    text = selectedTier.label,
                    style = GratiaTheme.typography.caption,
                    color = GratiaTheme.colors.textSecondary
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = selectedTier.label,
                    style = GratiaTheme.typography.caption,
                    fontWeight = FontWeight.Medium,
                    color = GratiaTheme.colors.accent,
                )
                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = "Choose $label quality",
                    tint = GratiaTheme.colors.textSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = LiquidGlassOverlayContainerColor(GratiaTheme.colors.surface),
        ) {
            com.gratia.music.player.StreamingQualityTier.entries.forEach { tier ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(
                                text = tier.label,
                                style = GratiaTheme.typography.body,
                                fontWeight = if (tier.key == selectedTier.key) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (tier.key == selectedTier.key) GratiaTheme.colors.accent else GratiaTheme.colors.textPrimary,
                            )
                            Text(
                                text = tier.description,
                                style = GratiaTheme.typography.caption,
                                color = GratiaTheme.colors.textSecondary,
                            )
                        }
                    },
                    onClick = {
                        expanded = false
                        onSelect(tier.key)
                    }
                )
            }
        }
    }
}

