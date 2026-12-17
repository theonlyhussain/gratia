package com.gratia.music.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AllInclusive
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratia.music.player.RepeatMode
import com.gratia.music.ui.glass.GlassPreset
import com.gratia.music.ui.glass.LocalLiquidGlassState
import com.gratia.music.ui.glass.liquidGlassChrome
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.ui.theme.Inter

/**
 * Unified, perfectly aligned queue control row containing Shuffle, Repeat, and AutoPlay.
 *
 * Guarantees:
 * - Identical height (40dp)
 * - Equal available width (weight 1f)
 * - Identical vertical alignment
 * - Centered icons
 * - Identical internal padding & corner radius (20dp)
 * - Consistent selected/unselected treatment using Gratia accent
 * - Quick, subtle animation
 */
@Composable
fun QueueControlRow(
    shuffleEnabled: Boolean,
    onToggleShuffle: () -> Unit,
    repeatMode: RepeatMode,
    onCycleRepeat: () -> Unit,
    autoplayEnabled: Boolean,
    onToggleAutoplay: () -> Unit,
    modifier: Modifier = Modifier,
    onInteraction: () -> Unit = {}
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        QueueControlPill(
            icon = Icons.Default.Shuffle,
            contentDescription = "Shuffle",
            isActive = shuffleEnabled,
            stateDesc = if (shuffleEnabled) "Shuffle on" else "Shuffle off",
            onClick = {
                onInteraction()
                onToggleShuffle()
            },
            modifier = Modifier.weight(1f)
        )

        QueueControlPill(
            icon = Icons.Default.Repeat,
            contentDescription = "Repeat",
            isActive = repeatMode != RepeatMode.OFF,
            stateDesc = when (repeatMode) {
                RepeatMode.OFF -> "Repeat off"
                RepeatMode.ALL -> "Repeat all"
                RepeatMode.ONE -> "Repeat one"
            },
            badgeText = if (repeatMode == RepeatMode.ONE) "1" else null,
            onClick = {
                onInteraction()
                onCycleRepeat()
            },
            modifier = Modifier.weight(1f)
        )

        QueueControlPill(
            icon = Icons.Default.AllInclusive,
            contentDescription = "AutoPlay",
            isActive = autoplayEnabled,
            stateDesc = if (autoplayEnabled) "AutoPlay on" else "AutoPlay off",
            iconSize = 22.dp, // optically balances the infinity symbol with repeat/shuffle
            onClick = {
                onInteraction()
                onToggleAutoplay()
            },
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun QueueControlPill(
    icon: ImageVector,
    contentDescription: String,
    isActive: Boolean,
    stateDesc: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    badgeText: String? = null,
    iconSize: androidx.compose.ui.unit.Dp = 20.dp
) {
    val hapticFeedback = LocalHapticFeedback.current
    val accentColor = GratiaTheme.colors.accent

    val scale by animateFloatAsState(
        targetValue = if (isActive) 1.04f else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 420f),
        label = "controlPillScale"
    )

    val bgColor by animateColorAsState(
        targetValue = if (isActive) accentColor.copy(alpha = 0.22f)
        else Color.White.copy(alpha = 0.08f),
        animationSpec = tween(200),
        label = "controlPillBg"
    )

    val contentColor by animateColorAsState(
        targetValue = if (isActive) accentColor else Color.White.copy(alpha = 0.55f),
        animationSpec = tween(200),
        label = "controlPillContent"
    )

    val borderColor by animateColorAsState(
        targetValue = if (isActive) accentColor.copy(alpha = 0.5f) else Color.Transparent,
        animationSpec = tween(200),
        label = "controlPillBorder"
    )

    val pillShape = RoundedCornerShape(20.dp)
    val glassState = LocalLiquidGlassState.current
    val surfaceModifier = if (glassState.isActive) {
        Modifier.liquidGlassChrome(
            shape = pillShape,
            preset = GlassPreset.PLAYER_CONTROL,
            tintColor = bgColor,
        )
    } else {
        Modifier
            .clip(pillShape)
            .background(bgColor)
    }

    Box(
        modifier = modifier
            .height(40.dp)
            .scale(scale)
            .then(surfaceModifier)
            .border(BorderStroke(1.dp, borderColor), pillShape)
            .bounceClick {
                hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                onClick()
            }
            .semantics { stateDescription = stateDesc },
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = contentColor,
                modifier = Modifier.size(iconSize)
            )

            if (badgeText != null) {
                AnimatedVisibility(
                    visible = true,
                    enter = fadeIn(tween(150)) + scaleIn(tween(150)),
                    exit = fadeOut(tween(100)) + scaleOut(tween(100))
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Spacer(Modifier.width(3.dp))
                        Text(
                            text = badgeText,
                            fontFamily = Inter,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            color = contentColor
                        )
                    }
                }
            }
        }
    }
}
