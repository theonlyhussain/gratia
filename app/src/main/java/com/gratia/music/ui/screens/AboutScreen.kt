package com.gratia.music.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Feedback
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratia.music.BuildConfig
import com.gratia.music.data.SettingsDataStore
import com.gratia.music.player.PlayerViewModel
import com.gratia.music.ui.LocalBottomPadding
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.ui.theme.Inter
import com.gratia.music.ui.theme.SpaceGrotesk
import kotlinx.coroutines.launch

val GithubIcon: ImageVector
    get() = ImageVector.Builder(
        name = "Github",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(12f, 2f)
            curveTo(6.477f, 2f, 2f, 6.477f, 2f, 12f)
            curveTo(2f, 16.418f, 4.865f, 20.166f, 8.84f, 21.49f)
            curveTo(9.34f, 21.582f, 9.52f, 21.272f, 9.52f, 21.006f)
            curveTo(9.52f, 20.767f, 9.51f, 19.982f, 9.505f, 19.117f)
            curveTo(6.724f, 19.72f, 6.138f, 17.962f, 6.138f, 17.962f)
            curveTo(5.683f, 16.809f, 5.029f, 16.502f, 5.029f, 16.502f)
            curveTo(4.124f, 15.882f, 5.097f, 15.894f, 5.097f, 15.894f)
            curveTo(6.098f, 15.965f, 6.623f, 16.924f, 6.623f, 16.924f)
            curveTo(7.513f, 18.447f, 8.956f, 18.006f, 9.542f, 17.747f)
            curveTo(9.633f, 17.086f, 9.9f, 16.646f, 10.196f, 16.397f)
            curveTo(7.977f, 16.145f, 5.647f, 15.286f, 5.647f, 11.472f)
            curveTo(5.647f, 10.385f, 6.035f, 9.497f, 6.665f, 8.8f)
            curveTo(6.564f, 8.548f, 6.223f, 7.536f, 6.762f, 6.166f)
            curveTo(6.762f, 6.166f, 7.592f, 5.901f, 9.495f, 7.189f)
            curveTo(10.283f, 6.97f, 11.141f, 6.861f, 12f, 6.857f)
            curveTo(12.859f, 6.861f, 13.717f, 6.97f, 14.505f, 7.189f)
            curveTo(16.407f, 5.901f, 17.236f, 6.166f, 17.236f, 6.166f)
            curveTo(17.777f, 7.536f, 17.436f, 8.548f, 17.335f, 8.8f)
            curveTo(17.967f, 9.497f, 18.351f, 10.385f, 18.351f, 11.472f)
            curveTo(18.351f, 15.295f, 16.017f, 16.141f, 13.79f, 16.386f)
            curveTo(14.161f, 16.706f, 14.492f, 17.334f, 14.492f, 18.3f)
            curveTo(14.492f, 19.684f, 14.48f, 20.803f, 14.48f, 21.006f)
            curveTo(14.48f, 21.275f, 14.657f, 21.587f, 15.167f, 21.488f)
            curveTo(19.138f, 20.162f, 22f, 16.416f, 22f, 12f)
            curveTo(22f, 6.477f, 17.523f, 2f, 12f, 2f)
            close()
        }
    }.build()

@Composable
fun AboutScreen(
    @Suppress("UNUSED_PARAMETER") playerViewModel: PlayerViewModel,
    onNavigateBack: () -> Unit,
    onNavigateToLicenses: () -> Unit,
    onNavigateToDiagnostics: () -> Unit = {}
) {
    AboutScreenContent(
        onNavigateBack = onNavigateBack,
        onNavigateToLicenses = onNavigateToLicenses,
        onNavigateToDiagnostics = onNavigateToDiagnostics,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AboutScreenContent(
    onNavigateBack: () -> Unit,
    onNavigateToLicenses: () -> Unit,
    onNavigateToDiagnostics: () -> Unit = {}
) {
    val context = LocalContext.current
    val scrollState = rememberScrollState()
    val packageInfo = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0) }
    val appVersion = remember(packageInfo) { packageInfo.versionName ?: "Unknown" }
    val buildNumber = remember(packageInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageInfo.longVersionCode.toString()
        } else {
            @Suppress("DEPRECATION")
            packageInfo.versionCode.toString()
        }
    }

    val settings = remember(context) { SettingsDataStore(context) }
    val developerMode by settings.developerModeFlow.collectAsState(initial = false)
    val scope = rememberCoroutineScope()
    val bottomInset = LocalBottomPadding.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(GratiaTheme.colors.background)
            .statusBarsPadding()
    ) {
        // Top bar matching Settings structure
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            IconButton(
                onClick = onNavigateBack,
                modifier = Modifier
                    .size(36.dp)
                    .border(0.5.dp, GratiaTheme.colors.glassBorder, CircleShape)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    modifier = Modifier.size(18.dp),
                    tint = GratiaTheme.colors.textPrimary
                )
            }
            Text(
                text = "About Gratia",
                fontFamily = SpaceGrotesk,
                fontWeight = FontWeight.Bold,
                fontSize = 20.sp,
                color = GratiaTheme.colors.textPrimary
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(scrollState)
                .padding(bottom = bottomInset + 32.dp)
        ) {
            // App identity header
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Gratia",
                    fontFamily = SpaceGrotesk,
                    fontWeight = FontWeight.Bold,
                    fontSize = 26.sp,
                    color = GratiaTheme.colors.textPrimary
                )

                Spacer(Modifier.height(4.dp))

                Text(
                    text = "Version $appVersion (Build $buildNumber)",
                    fontFamily = Inter,
                    fontSize = 13.sp,
                    color = GratiaTheme.colors.textSecondary,
                    modifier = Modifier.combinedClickable(
                        onClick = {},
                        onLongClick = {
                            if (BuildConfig.DEBUG) {
                                scope.launch {
                                    val next = !developerMode
                                    settings.setDeveloperMode(next)
                                    Toast.makeText(
                                        context,
                                        if (next) "Developer mode enabled" else "Developer mode disabled",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    )
                )

                Spacer(Modifier.height(4.dp))

                Text(
                    text = "Developed by Hussain Shaikh · GPL-3.0",
                    fontFamily = Inter,
                    fontSize = 12.sp,
                    color = GratiaTheme.colors.textSecondary.copy(alpha = 0.78f)
                )
            }

            // PROJECT & SOURCE CODE
            AboutSectionLabel("SOURCE & FEEDBACK")
            AboutGroupContainer {
                AboutListRow(
                    icon = Icons.Default.Code,
                    title = "GitHub Repository",
                    subtitle = "Source code and releases",
                    onClick = { openUrlSafely(context, "https://github.com/theonlyhussain/gratia") }
                )
                AboutGroupDivider()
                AboutListRow(
                    icon = Icons.Default.BugReport,
                    title = "Report a Bug",
                    subtitle = "Open an issue on GitHub",
                    onClick = { openUrlSafely(context, "https://github.com/theonlyhussain/gratia/issues/new?template=bug_report.md") }
                )
                AboutGroupDivider()
                AboutListRow(
                    icon = Icons.Default.Lightbulb,
                    title = "Request a Feature",
                    subtitle = "Suggest improvements on GitHub",
                    onClick = { openUrlSafely(context, "https://github.com/theonlyhussain/gratia/issues/new?template=feature_request.md") }
                )
                AboutGroupDivider()
                AboutListRow(
                    icon = Icons.Default.Feedback,
                    title = "View Issues",
                    subtitle = "Track open bugs and milestones",
                    onClick = { openUrlSafely(context, "https://github.com/theonlyhussain/gratia/issues") }
                )
            }

            Spacer(Modifier.height(24.dp))

            // DEVELOPER LINKS
            AboutSectionLabel("DEVELOPER")
            AboutGroupContainer {
                AboutListRow(
                    icon = GithubIcon,
                    title = "GitHub Profile",
                    subtitle = "github.com/theonlyhussain",
                    onClick = { openUrlSafely(context, "https://github.com/theonlyhussain") }
                )
                AboutGroupDivider()
                AboutListRow(
                    icon = Icons.Default.Language,
                    title = "Portfolio",
                    subtitle = "theonlyhussain.vercel.app",
                    onClick = { openUrlSafely(context, "https://theonlyhussain.vercel.app") }
                )
                AboutGroupDivider()
                AboutListRow(
                    icon = Icons.Default.Email,
                    title = "Contact Email",
                    subtitle = "hussainshaikh2509@gmail.com",
                    onClick = {
                        try {
                            val intent = Intent(Intent.ACTION_SENDTO).apply {
                                data = Uri.parse("mailto:hussainshaikh2509@gmail.com")
                            }
                            context.startActivity(intent)
                        } catch (_: Exception) {
                            Toast.makeText(context, "No email app found.", Toast.LENGTH_SHORT).show()
                        }
                    }
                )
            }

            Spacer(Modifier.height(24.dp))

            // LEGAL & LICENSES
            AboutSectionLabel("LICENSES")
            AboutGroupContainer {
                AboutListRow(
                    icon = Icons.Default.Description,
                    title = "Open-Source Licenses",
                    subtitle = "GNU GPL v3.0 and third-party components",
                    onClick = onNavigateToLicenses
                )
            }

            if (BuildConfig.DEBUG && developerMode) {
                Spacer(Modifier.height(24.dp))
                AboutSectionLabel("INTERNAL DIAGNOSTICS")
                AboutGroupContainer {
                    AboutListRow(
                        icon = Icons.Default.BugReport,
                        title = "Playback Diagnostics",
                        subtitle = "Active stream quality, codecs, cache and lyrics metadata",
                        onClick = onNavigateToDiagnostics
                    )
                }
            }
        }
    }
}

@Composable
private fun AboutSectionLabel(title: String) {
    Text(
        text = title,
        fontFamily = Inter,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        letterSpacing = 1.sp,
        color = GratiaTheme.colors.textSecondary,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
    )
}

@Composable
private fun AboutGroupContainer(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(GratiaTheme.colors.surface)
            .border(0.5.dp, GratiaTheme.colors.glassBorder.copy(alpha = 0.6f), RoundedCornerShape(14.dp)),
        content = content
    )
}

@Composable
private fun AboutListRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = GratiaTheme.colors.textSecondary,
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontFamily = Inter,
                fontWeight = FontWeight.Medium,
                fontSize = 15.sp,
                color = GratiaTheme.colors.textPrimary
            )
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    fontFamily = Inter,
                    fontSize = 12.sp,
                    color = GratiaTheme.colors.textSecondary
                )
            }
        }
        Icon(
            imageVector = Icons.Default.ChevronRight,
            contentDescription = null,
            tint = GratiaTheme.colors.textSecondary.copy(alpha = 0.5f),
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun AboutGroupDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 50.dp),
        thickness = 0.5.dp,
        color = GratiaTheme.colors.glassBorder.copy(alpha = 0.6f)
    )
}

private fun openUrlSafely(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (_: Exception) {
        Toast.makeText(context, "Cannot open link. No browser found.", Toast.LENGTH_SHORT).show()
    }
}
