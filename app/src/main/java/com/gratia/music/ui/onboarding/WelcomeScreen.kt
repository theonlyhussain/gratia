package com.gratia.music.ui.onboarding

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratia.music.data.SettingsDataStore
import com.gratia.music.data.ThemeOption
import com.gratia.music.ui.glass.GlassPreset
import com.gratia.music.ui.glass.LiquidGlassCapability
import com.gratia.music.ui.glass.LiquidGlassSurface
import com.gratia.music.ui.glass.LocalLiquidGlassBackdrop
import com.gratia.music.ui.glass.LocalLiquidGlassState
import com.gratia.music.ui.glass.liquidGlassChrome
import com.gratia.music.ui.glass.optionalLayerBackdrop
import com.gratia.music.ui.glass.rememberOptionalLayerBackdrop
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.ui.theme.Inter
import com.gratia.music.ui.theme.SpaceGrotesk
import com.kyant.backdrop.backdrops.rememberCanvasBackdrop
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Welcome screen — the first thing a new user sees.
 *
 * Shows the Gratia brand, a brief description, and a theme picker
 * so the user can immediately see their preferred look.
 * "Get Started" transitions to the permission screen.
 */
@Composable
fun WelcomeScreen(
    selectedTheme: ThemeOption,
    settingsDataStore: SettingsDataStore,
    onContinue: () -> Unit,
    showLiquidGlassOption: Boolean = LiquidGlassCapability.isSupportedOnDevice(),
) {
    // Staggered entrance animation
    var showTitle by remember { mutableStateOf(false) }
    var showSubtitle by remember { mutableStateOf(false) }
    var showButton by remember { mutableStateOf(false) }
    val liquidGlassEnabled by settingsDataStore.liquidGlassEnabledFlow.collectAsState(initial = false)
    val scope = rememberCoroutineScope()
    var isCompleting by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        delay(200)
        showTitle = true
        delay(300)
        showSubtitle = true
        delay(200)
        showButton = true
    }

    val glassState = LocalLiquidGlassState.current
    val screenBackdrop = rememberOptionalLayerBackdrop(enabled = glassState.isActive)
    val bgColor = GratiaTheme.colors.background

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(bgColor)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .testTag("onboarding_bg_layer")
                .optionalLayerBackdrop(screenBackdrop)
                .background(bgColor),
        )

        CompositionLocalProvider(LocalLiquidGlassBackdrop provides screenBackdrop) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .systemBarsPadding()
                .heightIn(min = maxHeight)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Spacer(Modifier.weight(1f))

            // --- Logo & Title ---
            AnimatedVisibility(
                visible = showTitle,
                enter = fadeIn(tween(600)) + slideInVertically(
                    initialOffsetY = { 40 },
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessLow
                    )
                )
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    androidx.compose.foundation.Image(
                        painter = androidx.compose.ui.res.painterResource(id = com.gratia.music.R.drawable.high_resolution_color_logo),
                        contentDescription = "Gratia Logo",
                        modifier = Modifier
                            .size(100.dp)
                            .clip(GratiaTheme.shapes.hero)
                    )
                    Spacer(Modifier.height(24.dp))
                    Text(
                        text = "Welcome to Gratia",
                        fontFamily = SpaceGrotesk,
                        fontWeight = FontWeight.Bold,
                        fontSize = 32.sp,
                        color = GratiaTheme.colors.textPrimary,
                        textAlign = TextAlign.Center,
                        letterSpacing = (-1).sp
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // --- Subtitle ---
            AnimatedVisibility(
                visible = showSubtitle,
                enter = fadeIn(tween(500)) + slideInVertically(
                    initialOffsetY = { 30 },
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessLow
                    )
                )
            ) {
                Text(
                    text = "Stream music instantly, explore artists,\nand save tracks for offline listening.",
                    fontFamily = Inter,
                    fontWeight = FontWeight.Normal,
                    fontSize = 16.sp,
                    color = GratiaTheme.colors.textSecondary,
                    textAlign = TextAlign.Center,
                    lineHeight = 24.sp,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }

            Spacer(Modifier.height(28.dp))

            // Compact Theme Picker so users choose their aesthetic upfront
            AnimatedVisibility(
                visible = showSubtitle,
                enter = fadeIn(tween(500))
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    val options = listOf(
                        Triple(ThemeOption.SYSTEM, "System", Icons.Default.Settings),
                        Triple(ThemeOption.LIGHT, "Light", Icons.Default.LightMode),
                        Triple(ThemeOption.DARK, "Dark", Icons.Default.DarkMode),
                    )
                    options.forEach { (option, label, icon) ->
                        val selected = selectedTheme == option
                        val optionShape = RoundedCornerShape(14.dp)
                        val optionColors = resolveWelcomeThemeOptionColors(selected, GratiaTheme.colors)
                        LiquidGlassSurface(
                            modifier = Modifier
                                .weight(1f)
                                .testTag("onboarding_theme_${option.name.lowercase()}")
                                .then(
                                    if (selected && glassState.isActive) {
                                        Modifier.border(1.5.dp, optionColors.borderColor, optionShape)
                                    } else {
                                        Modifier
                                    }
                                ),
                            shape = optionShape,
                            preset = GlassPreset.PANEL_CARD,
                            normalBackgroundColor = optionColors.containerColor,
                            normalBorderWidth = if (selected) 1.5.dp else 0.75.dp,
                            normalBorderColor = optionColors.borderColor,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        scope.launch { settingsDataStore.setThemeOption(option) }
                                    }
                                    .padding(vertical = 12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = label,
                                    tint = optionColors.iconTint,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = label,
                                    fontFamily = Inter,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = optionColors.labelColor,
                                )
                                Spacer(Modifier.height(4.dp))
                                Box(
                                    modifier = Modifier
                                        .size(4.dp)
                                        .clip(CircleShape)
                                        .background(optionColors.indicatorDot),
                                )
                            }
                        }
                    }
                }
            }

            if (showLiquidGlassOption) {
                Spacer(Modifier.height(16.dp))
                AnimatedVisibility(
                    visible = showSubtitle,
                    enter = fadeIn(tween(500))
                ) {
                    LiquidGlassOnboardingCard(
                        enabled = liquidGlassEnabled,
                        onSelectLiquidGlass = { choose ->
                            scope.launch { settingsDataStore.setLiquidGlassEnabled(choose) }
                        }
                    )
                }
            }

            Spacer(Modifier.weight(1f))
            Spacer(Modifier.height(16.dp))

            // --- Online-First Get Started Button ---
            AnimatedVisibility(
                visible = showButton,
                enter = fadeIn(tween(400)) + slideInVertically(
                    initialOffsetY = { 40 },
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessLow
                    )
                )
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Button(
                        enabled = !isCompleting,
                        onClick = {
                            if (isCompleting) return@Button
                            isCompleting = true
                            scope.launch {
                                settingsDataStore.setOnboardingCompleted(true)
                                onContinue()
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = GratiaTheme.colors.accent,
                            contentColor = GratiaTheme.colors.background
                        )
                    ) {
                        Text(
                            text = "Get Started",
                            fontFamily = Inter,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 16.sp
                        )
                    }

                    Spacer(Modifier.height(32.dp))
                }
            }
        }
        }
    }
}

@Composable
private fun LiquidGlassOnboardingCard(
    enabled: Boolean,
    onSelectLiquidGlass: (Boolean) -> Unit,
) {
    val accent = GratiaTheme.colors.accent
    val secondary = Color(0xFF64D2FF)
    val previewBackdrop = rememberCanvasBackdrop {
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(
                    accent.copy(alpha = 0.55f),
                    secondary.copy(alpha = 0.45f),
                    accent.copy(alpha = 0.30f),
                )
            )
        )
        drawCircle(
            color = accent.copy(alpha = 0.75f),
            radius = size.minDimension * 0.48f,
            center = Offset(size.width * 0.25f, size.height * 0.45f),
        )
        drawCircle(
            color = secondary.copy(alpha = 0.65f),
            radius = size.minDimension * 0.44f,
            center = Offset(size.width * 0.78f, size.height * 0.55f),
        )
    }

    LiquidGlassSurface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("onboarding_liquid_glass_section"),
        shape = RoundedCornerShape(18.dp),
        preset = GlassPreset.PANEL_CARD,
        normalBackgroundColor = GratiaTheme.colors.surface,
        normalBorderWidth = 0.75.dp,
        normalBorderColor = GratiaTheme.colors.glassBorder,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp)
        ) {
        // Compact live visual preview (shows translucent glass when chosen vs solid card)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(
                    Brush.linearGradient(
                        listOf(
                            accent.copy(alpha = 0.40f),
                            secondary.copy(alpha = 0.32f),
                        )
                    )
                ),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .padding(horizontal = 14.dp)
                    .then(
                        if (enabled) {
                            Modifier.liquidGlassChrome(
                                shape = CircleShape,
                                preset = GlassPreset.MINI_PLAYER,
                                backdropOverride = previewBackdrop,
                            )
                        } else {
                            Modifier
                                .clip(CircleShape)
                                .background(GratiaTheme.colors.background.copy(alpha = 0.92f))
                                .border(0.75.dp, GratiaTheme.colors.glassBorder, CircleShape)
                        }
                    )
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.MusicNote,
                    contentDescription = null,
                    tint = GratiaTheme.colors.accent,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = if (enabled) "Liquid Glass Preview" else "Classic Appearance",
                    fontFamily = Inter,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp,
                    color = GratiaTheme.colors.textPrimary,
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Default.AutoAwesome,
                contentDescription = null,
                tint = GratiaTheme.colors.accent,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = "Liquid Glass",
                fontFamily = SpaceGrotesk,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                color = GratiaTheme.colors.textPrimary,
            )
            Text(
                text = "Optional",
                fontFamily = Inter,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = GratiaTheme.colors.textSecondary,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(GratiaTheme.colors.surfaceHover)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }

        Spacer(Modifier.height(4.dp))

        Text(
            text = "A softer, translucent interface with depth, blur and subtle light refraction.",
            fontFamily = Inter,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = GratiaTheme.colors.textSecondary,
        )

        Spacer(Modifier.height(10.dp))

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Button(
                onClick = { onSelectLiquidGlass(true) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(38.dp)
                    .testTag("onboarding_enable_liquid_glass"),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (enabled) GratiaTheme.colors.accent else GratiaTheme.colors.surfaceHover,
                    contentColor = if (enabled) GratiaTheme.colors.background else GratiaTheme.colors.textPrimary,
                ),
            ) {
                Text(
                    text = "Enable Liquid Glass",
                    fontFamily = Inter,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
            OutlinedButton(
                onClick = { onSelectLiquidGlass(false) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(38.dp)
                    .testTag("onboarding_keep_appearance"),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                border = androidx.compose.foundation.BorderStroke(
                    width = if (!enabled) 1.25.dp else 0.75.dp,
                    color = if (!enabled) GratiaTheme.colors.accent else GratiaTheme.colors.glassBorder,
                ),
            ) {
                Text(
                    text = "Keep the current appearance",
                    fontFamily = Inter,
                    fontSize = 12.sp,
                    fontWeight = if (!enabled) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (!enabled) GratiaTheme.colors.accent else GratiaTheme.colors.textSecondary,
                    maxLines = 1,
                )
            }
        }
        }
    }
}

internal data class WelcomeThemeOptionColors(
    val containerColor: Color,
    val borderColor: Color,
    val iconTint: Color,
    val labelColor: Color,
    val indicatorDot: Color,
)

internal fun resolveWelcomeThemeOptionColors(
    selected: Boolean,
    colors: com.gratia.music.ui.theme.GratiaColors,
): WelcomeThemeOptionColors = WelcomeThemeOptionColors(
    containerColor = if (selected) colors.surfaceHover else colors.surface,
    borderColor = if (selected) colors.accent else colors.glassBorder,
    iconTint = if (selected) colors.accent else colors.textSecondary,
    labelColor = colors.textPrimary,
    indicatorDot = if (selected) colors.accent else Color.Transparent,
)
