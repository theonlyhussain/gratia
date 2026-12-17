package com.gratia.music.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratia.music.player.AudioRoute
import com.gratia.music.ui.components.VolumeSlider
import com.gratia.music.ui.glass.GlassPreset
import com.gratia.music.ui.glass.LiquidGlassOverlayContainerColor
import com.gratia.music.ui.glass.LiquidGlassPillButton
import com.gratia.music.ui.glass.LiquidGlassSurface
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.ui.theme.Inter
import com.gratia.music.ui.theme.SpaceGrotesk

/**
 * The audio output panel: the active device with its real system volume, the
 * pipeline line the player already earns honestly, and the other routes.
 *
 * The volume is [android.media.AudioManager.STREAM_MUSIC] — read, written and
 * observed, never a private 0..100 number that happens to look like one. The
 * pipeline line is composed from what the decoder reports; when the player has
 * nothing measured to show, the line is omitted rather than decorated.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaOutputBottomSheet(
    routes: List<AudioRoute>,
    onRouteSelected: (AudioRoute) -> Unit,
    onDismiss: () -> Unit,
    pipelineSummary: String? = null,
    upgraded: Boolean = false,
    showBluetoothPermissionPrompt: Boolean = false,
    onRequestBluetoothPermission: () -> Unit = {},
    onOpenSystemSwitcher: () -> Unit = {},
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = LiquidGlassOverlayContainerColor(GratiaTheme.colors.surface),
        dragHandle = { BottomSheetDefaults.DragHandle(color = GratiaTheme.colors.surfaceHover) },
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        MediaOutputSheetContent(
            routes = routes,
            onRouteSelected = onRouteSelected,
            onDismiss = onDismiss,
            pipelineSummary = pipelineSummary,
            upgraded = upgraded,
            showBluetoothPermissionPrompt = showBluetoothPermissionPrompt,
            onRequestBluetoothPermission = onRequestBluetoothPermission,
            onOpenSystemSwitcher = onOpenSystemSwitcher,
        )
    }
}

@Composable
internal fun MediaOutputSheetContent(
    routes: List<AudioRoute>,
    onRouteSelected: (AudioRoute) -> Unit,
    onDismiss: () -> Unit,
    pipelineSummary: String? = null,
    upgraded: Boolean = false,
    showBluetoothPermissionPrompt: Boolean = false,
    onRequestBluetoothPermission: () -> Unit = {},
    onOpenSystemSwitcher: () -> Unit = {},
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = GratiaTheme.spacing.large)
            .padding(bottom = 28.dp)
    ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Audio output",
                    fontFamily = SpaceGrotesk,
                    fontWeight = FontWeight.Bold,
                    fontSize = 22.sp,
                    color = GratiaTheme.colors.textPrimary,
                )
                LiquidGlassPillButton(
                    text = "Switch output",
                    onClick = {
                        onOpenSystemSwitcher()
                        onDismiss()
                    },
                    icon = Icons.AutoMirrored.Filled.OpenInNew,
                    shape = CircleShape,
                    preset = GlassPreset.HEADER_CONTROL,
                    normalBackgroundColor = GratiaTheme.colors.surfaceHover,
                    contentColor = GratiaTheme.colors.accent,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                )
            }

            val active = routes.firstOrNull { it.isSelected }

            // The device actually receiving audio, paired with live STREAM_MUSIC volume.
            if (active != null) {
                LiquidGlassSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    preset = GlassPreset.PANEL_CARD,
                    useBackdropCapture = false,
                    normalBackgroundColor = GratiaTheme.colors.surfaceHover,
                    normalBorderWidth = 1.dp,
                    normalBorderColor = GratiaTheme.colors.accent.copy(alpha = 0.65f),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val icon = routeIcon(active.type)
                        Surface(
                            shape = CircleShape,
                            color = GratiaTheme.colors.accent,
                            modifier = Modifier.size(38.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = active.name,
                                fontFamily = Inter,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp,
                                color = GratiaTheme.colors.textPrimary,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (active.type == AudioRoute.RouteType.CAST) {
                                    "Active Cast session"
                                } else {
                                    "Active system output"
                                },
                                fontFamily = Inter,
                                fontSize = 12.sp,
                                color = GratiaTheme.colors.textSecondary
                            )
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))
                VolumeSlider(
                    activeColor = GratiaTheme.colors.accent,
                    inactiveColor = GratiaTheme.colors.textSecondary
                )
            }

            // Measured decoder telemetry (never resolver claims).
            if (pipelineSummary != null) {
                Spacer(Modifier.height(6.dp))
                LiquidGlassSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    preset = GlassPreset.PANEL_CARD,
                    useBackdropCapture = false,
                    normalBackgroundColor = GratiaTheme.colors.surfaceHover,
                    normalBorderWidth = 0.75.dp,
                    normalBorderColor = GratiaTheme.colors.glassBorder,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = "Audio Pipeline",
                            fontFamily = Inter,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp,
                            color = GratiaTheme.colors.textSecondary
                        )
                        Text(
                            text = if (upgraded) "Quality upgraded · $pipelineSummary" else pipelineSummary,
                            fontFamily = Inter,
                            fontSize = 13.sp,
                            color = GratiaTheme.colors.textPrimary,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            if (showBluetoothPermissionPrompt) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(GratiaTheme.colors.surfaceHover)
                        .border(0.75.dp, GratiaTheme.colors.glassBorder, RoundedCornerShape(14.dp))
                        .clickable { onRequestBluetoothPermission() }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Default.Bluetooth,
                        contentDescription = null,
                        tint = GratiaTheme.colors.accent,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "Allow Nearby Devices access to display Bluetooth device names",
                        fontFamily = Inter,
                        fontSize = 12.sp,
                        color = GratiaTheme.colors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // Directly app-selectable routes: MediaRouter Cast targets (plus Phone stop-cast when casting).
            val otherRoutes = routes.filter { !it.isSelected }
            val castSelectableRoutes = buildList {
                addAll(otherRoutes.filter { it.type == AudioRoute.RouteType.CAST })
                if (active?.type == AudioRoute.RouteType.CAST) {
                    routes.firstOrNull { it.type == AudioRoute.RouteType.PHONE && !it.isSelected }?.let { add(it) }
                }
            }
            val systemHardwareRoutes = otherRoutes.filter { other ->
                other.type != AudioRoute.RouteType.CAST &&
                    !(active?.type == AudioRoute.RouteType.CAST && other.type == AudioRoute.RouteType.PHONE)
            }

            if (castSelectableRoutes.isEmpty() && systemHardwareRoutes.isEmpty()) {
                Text(
                    text = "System output is managed by Android. Tap Switch output above to change Bluetooth or speaker routing.",
                    fontFamily = Inter,
                    fontSize = 12.sp,
                    color = GratiaTheme.colors.textSecondary,
                )
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (castSelectableRoutes.isNotEmpty()) {
                        Text(
                            text = "CAST & SWITCH",
                            fontFamily = Inter,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.sp,
                            letterSpacing = 0.8.sp,
                            color = GratiaTheme.colors.textSecondary,
                        )
                        castSelectableRoutes.forEach { route ->
                            AudioRouteItem(
                                route = route,
                                isDirectlySelectable = true,
                                onClick = {
                                    onRouteSelected(route)
                                    onDismiss()
                                }
                            )
                        }
                    }

                    if (systemHardwareRoutes.isNotEmpty()) {
                        Text(
                            text = "CONNECTED HARDWARE (ANDROID SYSTEM)",
                            fontFamily = Inter,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.sp,
                            letterSpacing = 0.8.sp,
                            color = GratiaTheme.colors.textSecondary,
                            modifier = Modifier.padding(top = if (castSelectableRoutes.isNotEmpty()) 6.dp else 0.dp),
                        )
                        systemHardwareRoutes.forEach { route ->
                            AudioRouteItem(
                                route = route,
                                isDirectlySelectable = false,
                                onClick = {
                                    onOpenSystemSwitcher()
                                    onDismiss()
                                }
                            )
                        }
                    }
                }
            }
        }
}

private fun routeIcon(type: AudioRoute.RouteType) = when (type) {
    AudioRoute.RouteType.PHONE -> Icons.Default.Smartphone
    AudioRoute.RouteType.BLUETOOTH -> Icons.Default.Bluetooth
    AudioRoute.RouteType.WIRED -> Icons.Default.Headphones
    AudioRoute.RouteType.USB -> Icons.Default.Cable
    AudioRoute.RouteType.CAST -> Icons.Default.Cast
    AudioRoute.RouteType.UNKNOWN -> Icons.Default.Speaker
}

@Composable
private fun AudioRouteItem(
    route: AudioRoute,
    isDirectlySelectable: Boolean,
    onClick: () -> Unit
) {
    val isSelected = route.isSelected

    val subtitle = when (route.type) {
        AudioRoute.RouteType.PHONE -> if (isDirectlySelectable) "Return playback to this phone" else "System speaker · Tap to switch in Android"
        AudioRoute.RouteType.BLUETOOTH -> "Bluetooth · Switch in Android output panel"
        AudioRoute.RouteType.WIRED -> "Wired · Managed by Android"
        AudioRoute.RouteType.USB -> "USB Audio · Switch in Android output panel"
        AudioRoute.RouteType.CAST -> "Cast · Tap to cast"
        AudioRoute.RouteType.UNKNOWN -> ""
    }

    LiquidGlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        preset = GlassPreset.PANEL_CARD,
        useBackdropCapture = false,
        normalBackgroundColor = GratiaTheme.colors.surfaceHover,
        normalBorderWidth = if (isSelected) 1.dp else 0.75.dp,
        normalBorderColor = if (isSelected) GratiaTheme.colors.accent else GratiaTheme.colors.glassBorder,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("route_item_${route.id}")
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(if (isSelected) GratiaTheme.colors.accent else GratiaTheme.colors.background.copy(alpha = 0.55f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = routeIcon(route.type),
                    contentDescription = null,
                    tint = if (isSelected) Color.White else GratiaTheme.colors.textSecondary,
                    modifier = Modifier.size(19.dp)
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = route.name,
                    fontFamily = Inter,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    fontSize = 15.sp,
                    color = if (isSelected) GratiaTheme.colors.accent else GratiaTheme.colors.textPrimary
                )
                if (subtitle.isNotEmpty()) {
                    Text(
                        text = subtitle,
                        fontFamily = Inter,
                        fontSize = 12.sp,
                        color = GratiaTheme.colors.textSecondary,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }

            if (isSelected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Selected",
                    tint = GratiaTheme.colors.accent,
                    modifier = Modifier.size(20.dp)
                )
            } else if (!isDirectlySelectable) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = "Open Android output switcher",
                    tint = GratiaTheme.colors.textSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
