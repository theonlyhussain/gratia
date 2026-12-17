package com.gratia.music.ui.screens

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.gratia.music.GratiaApp
import com.gratia.music.data.ProfileImageSlot
import com.gratia.music.data.ProfileImageStorage
import com.gratia.music.data.model.UserProfileEntity
import com.gratia.music.ui.components.AppleLargeTitleHeader
import com.gratia.music.ui.components.GratiaText
import com.gratia.music.ui.glass.GlassPreset
import com.gratia.music.ui.glass.LiquidGlassSurface
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.ui.theme.Inter
import com.gratia.music.ui.theme.SpaceGrotesk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun YouScreen(
    onNavigateBack: () -> Unit,
    onNavigateToStorage: () -> Unit,
    onNavigateToListeningHistory: () -> Unit,
    onNavigateToAppearance: () -> Unit,
    onNavigateToEqualizer: () -> Unit,
    onNavigateToUpdate: () -> Unit,
    onNavigateToLibrarySettings: () -> Unit,
    onNavigateToAbout: () -> Unit,
    onNavigateToPlayback: () -> Unit,
    onNavigateToLyrics: () -> Unit,
    onNavigateToDownloads: () -> Unit,
    onNavigateToLicenses: () -> Unit = onNavigateToAbout,
    onNavigateToStats: () -> Unit = onNavigateToListeningHistory,
    @Suppress("UNUSED_PARAMETER") onNavigateToSongs: () -> Unit = {},
    @Suppress("UNUSED_PARAMETER") onNavigateToAlbums: () -> Unit = {},
    @Suppress("UNUSED_PARAMETER") onNavigateToArtists: () -> Unit = {},
    @Suppress("UNUSED_PARAMETER") onNavigateToPlaylists: () -> Unit = {},
    profileDaoProvider: () -> com.gratia.music.data.dao.UserProfileDao = {
        GratiaApp.instance.database.userProfileDao()
    },
    updateManagerProvider: () -> com.gratia.music.updater.UpdateManager = {
        GratiaApp.instance.updateManager
    },
) {
    val context = LocalContext.current
    val hapticFeedback = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val profileDao = remember { profileDaoProvider() }

    // Settings state
    val settingsDataStore = remember { com.gratia.music.data.SettingsDataStore(context) }
    val updateManager = remember { updateManagerProvider() }
    val updateState by updateManager.state.collectAsState()

    // Profile state
    val profileFlow by profileDao.getProfile().collectAsState(initial = null)
    var displayName by remember { mutableStateOf("Music Lover") }
    var avatarPath by remember { mutableStateOf<String?>(null) }
    var bannerPath by remember { mutableStateOf<String?>(null) }
    var hasChanges by remember { mutableStateOf(false) }
    var isEditing by remember { mutableStateOf(false) }
    var saveSuccess by remember { mutableStateOf(false) }

    val versionName = remember(context) {
        try {
            val pInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            pInfo.versionName ?: "Unknown"
        } catch (_: Exception) {
            "Unknown"
        }
    }

    // Load profile data
    LaunchedEffect(profileFlow) {
        val profile = profileFlow
        if (profile != null && !hasChanges) {
            displayName = profile.displayName
            avatarPath = profile.avatarPath
            bannerPath = profile.bannerPath
        }
    }

    suspend fun persistProfileImages(nextAvatar: String?, nextBanner: String?) {
        withContext(Dispatchers.IO) {
            val existing = profileDao.getProfileOnce()
            val resolvedName = existing?.displayName?.takeIf { it.isNotBlank() }
                ?: displayName.trim().ifBlank { "Music Lover" }
            profileDao.upsertProfile(
                UserProfileEntity(
                    displayName = resolvedName,
                    avatarPath = nextAvatar,
                    bannerPath = nextBanner,
                    updatedAt = System.currentTimeMillis(),
                )
            )
        }
    }

    fun handlePickedImage(slot: ProfileImageSlot, uri: Uri?) {
        // Cancellation leaves any existing image untouched.
        if (uri == null) return
        scope.launch {
            val savedPath = ProfileImageStorage.persistImage(context, slot, uri)
            if (savedPath == null) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    Toast.makeText(
                        context.applicationContext,
                        "Couldn't load selected image",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                return@launch
            }
            when (slot) {
                ProfileImageSlot.AVATAR -> avatarPath = savedPath
                ProfileImageSlot.BANNER -> bannerPath = savedPath
            }
            val nextAvatar = if (slot == ProfileImageSlot.AVATAR) savedPath else avatarPath
            val nextBanner = if (slot == ProfileImageSlot.BANNER) savedPath else bannerPath
            persistProfileImages(nextAvatar, nextBanner)
        }
    }

    fun clearPickedImage(slot: ProfileImageSlot) {
        when (slot) {
            ProfileImageSlot.AVATAR -> avatarPath = null
            ProfileImageSlot.BANNER -> bannerPath = null
        }
        val nextAvatar = if (slot == ProfileImageSlot.AVATAR) null else avatarPath
        val nextBanner = if (slot == ProfileImageSlot.BANNER) null else bannerPath
        scope.launch {
            persistProfileImages(nextAvatar, nextBanner)
            ProfileImageStorage.clearSlotImages(context, slot)
        }
    }

    val avatarPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        handlePickedImage(ProfileImageSlot.AVATAR, uri)
    }

    val bannerPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        handlePickedImage(ProfileImageSlot.BANNER, uri)
    }

    val bottomInset = com.gratia.music.ui.LocalBottomPadding.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(GratiaTheme.colors.background)
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .padding(bottom = bottomInset + 36.dp),
    ) {
        AppleLargeTitleHeader(
            title = "You",
            onBack = onNavigateBack
        )

        val hasValidBanner = remember(bannerPath) { ProfileImageStorage.isReadableImageFile(bannerPath) }
        val hasValidAvatar = remember(avatarPath) { ProfileImageStorage.isReadableImageFile(avatarPath) }

        // Banner image
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .height(140.dp)
                .clip(RoundedCornerShape(16.dp))
                .testTag("profile_banner_picker")
                .clickable(enabled = isEditing) {
                    bannerPicker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                }
        ) {
            if (hasValidBanner && bannerPath != null) {
                AsyncImage(
                    model = remember(bannerPath) {
                        ImageRequest.Builder(context)
                            .data(File(bannerPath!!))
                            .crossfade(true)
                            .build()
                    },
                    contentDescription = "Banner",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(
                                    GratiaTheme.colors.textPrimary,
                                    GratiaTheme.colors.accent,
                                    GratiaTheme.colors.accent.copy(alpha = 0.8f)
                                )
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (isEditing) {
                        Icon(Icons.Default.CameraAlt, null, tint = GratiaTheme.colors.background.copy(alpha = 0.4f), modifier = Modifier.size(28.dp))
                    }
                }
            }
            com.gratia.music.ui.components.GratiaEditAffordance(
                isEditing = isEditing,
                onToggle = { isEditing = !isEditing },
                modifier = Modifier.align(Alignment.TopEnd)
            )
        }

        // Avatar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset(y = (-32).dp),
            contentAlignment = Alignment.Center
        ) {
            LiquidGlassSurface(
                modifier = Modifier
                    .size(80.dp)
                    .testTag("profile_avatar_picker")
                    .clickable(enabled = isEditing) {
                        avatarPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                shape = CircleShape,
                preset = GlassPreset.HEADER_CONTROL,
                useBackdropCapture = false,
                normalBackgroundColor = GratiaTheme.colors.surface.copy(alpha = 1f),
                normalBorderColor = GratiaTheme.colors.glassBorder.copy(alpha = 0.6f),
                normalBorderWidth = 0.75.dp,
                normalElevation = 4.dp,
            ) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (hasValidAvatar && avatarPath != null) {
                        AsyncImage(
                            model = remember(avatarPath) {
                                ImageRequest.Builder(context)
                                    .data(File(avatarPath!!))
                                    .crossfade(true)
                                    .build()
                            },
                            contentDescription = "Avatar",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().clip(CircleShape)
                        )
                    } else {
                        Text(
                            displayName.take(1).uppercase(),
                            fontFamily = SpaceGrotesk,
                            fontWeight = FontWeight.Bold,
                            fontSize = 32.sp,
                            color = GratiaTheme.colors.accent
                        )
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = isEditing && (hasValidAvatar || hasValidBanner),
            modifier = Modifier.offset(y = (-24).dp),
            enter = fadeIn() + expandVertically(animationSpec = spring(stiffness = 300f)),
            exit = fadeOut() + shrinkVertically(animationSpec = spring(stiffness = 300f))
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center
            ) {
                if (hasValidAvatar) {
                    TextButton(onClick = { clearPickedImage(ProfileImageSlot.AVATAR) }) {
                        Text("Remove Picture", fontFamily = Inter, fontSize = 12.sp, color = GratiaTheme.colors.error)
                    }
                }
                if (hasValidAvatar && hasValidBanner) {
                    Spacer(modifier = Modifier.width(16.dp))
                }
                if (hasValidBanner) {
                    TextButton(onClick = { clearPickedImage(ProfileImageSlot.BANNER) }) {
                        Text("Remove Cover", fontFamily = Inter, fontSize = 12.sp, color = GratiaTheme.colors.error)
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = !isEditing || (!hasValidAvatar && !hasValidBanner),
            modifier = Modifier.offset(y = (-24).dp),
            enter = expandVertically(animationSpec = spring(stiffness = 300f)),
            exit = shrinkVertically(animationSpec = spring(stiffness = 300f))
        ) {
             Spacer(Modifier.height(24.dp))
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .offset(y = (-16).dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Display Name", fontFamily = Inter, fontSize = 11.sp, color = GratiaTheme.colors.textSecondary)
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = displayName,
                onValueChange = {
                    displayName = it
                    hasChanges = true
                    saveSuccess = false
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                singleLine = true,
                textStyle = LocalTextStyle.current.copy(
                    textAlign = TextAlign.Center,
                    fontFamily = SpaceGrotesk,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = GratiaTheme.colors.accent.copy(alpha = 0.5f),
                    unfocusedBorderColor = GratiaTheme.colors.surfaceHover,
                    focusedContainerColor = GratiaTheme.colors.surface,
                    unfocusedContainerColor = GratiaTheme.colors.surface,
                    focusedTextColor = GratiaTheme.colors.textPrimary,
                    unfocusedTextColor = GratiaTheme.colors.textPrimary,
                    cursorColor = GratiaTheme.colors.accent,
                )
            )

            AnimatedVisibility(
                visible = hasChanges && displayName.isNotBlank(),
                enter = expandVertically(animationSpec = spring(stiffness = 400f)) + fadeIn(),
                exit = shrinkVertically(animationSpec = spring(stiffness = 400f)) + fadeOut()
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = {
                            scope.launch {
                                val profile = UserProfileEntity(
                                    displayName = displayName.trim().ifBlank { "Music Lover" },
                                    avatarPath = avatarPath,
                                    bannerPath = bannerPath,
                                    updatedAt = System.currentTimeMillis()
                                )
                                profileDao.upsertProfile(profile)
                                context.getSharedPreferences("gratia_profile", android.content.Context.MODE_PRIVATE)
                                    .edit()
                                    .putString("display_name", profile.displayName)
                                    .apply()
                                
                                hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                saveSuccess = true
                                delay(2000)
                                hasChanges = false
                                saveSuccess = false
                            }
                        },
                        shape = RoundedCornerShape(24.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (saveSuccess) GratiaTheme.colors.success else GratiaTheme.colors.accent,
                            contentColor = GratiaTheme.colors.background,
                            disabledContainerColor = GratiaTheme.colors.surfaceHover,
                            disabledContentColor = GratiaTheme.colors.textSecondary
                        ),
                        modifier = Modifier.fillMaxWidth(0.6f).height(44.dp)
                    ) {
                        AnimatedContent(
                            targetState = saveSuccess,
                            transitionSpec = {
                                (scaleIn(initialScale = 0.5f, animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f)) + fadeIn()) togetherWith 
                                (scaleOut(targetScale = 0.8f) + fadeOut())
                            },
                            label = "SaveButtonAnimation"
                        ) { isSuccess ->
                            if (isSuccess) {
                                Icon(Icons.Default.Check, contentDescription = "Saved", modifier = Modifier.size(20.dp))
                            } else {
                                Text("Save", fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // PLAYBACK
        SectionTitle("PLAYBACK")
        SectionCard {
            SettingsRow(
                icon = Icons.Default.Tune,
                title = "Playback & Streaming Quality",
                subtitle = "Crossfade, Wi-Fi / mobile quality and sources",
                onClick = onNavigateToPlayback
            )
            SettingsDivider()
            SettingsRow(
                icon = Icons.Default.GraphicEq,
                title = "Equalizer",
                subtitle = "Adjust frequency bands and audio output",
                onClick = onNavigateToEqualizer
            )
            SettingsDivider()
            SettingsRow(
                icon = Icons.Default.Subtitles,
                title = "Lyrics",
                subtitle = "Word animation, motion and focus blur",
                onClick = onNavigateToLyrics
            )
            SettingsDivider()
            SettingsRow(
                icon = Icons.Default.BarChart,
                title = "Listening Stats",
                subtitle = "Play counts, top tracks and time listened",
                onClick = onNavigateToStats
            )
            SettingsDivider()
            SettingsRow(
                icon = Icons.Default.History,
                title = "Listening History",
                subtitle = "Chronological timeline of played songs",
                onClick = onNavigateToListeningHistory
            )
        }
        Spacer(Modifier.height(24.dp))

        // LIBRARY & STORAGE
        SectionTitle("LIBRARY & STORAGE")
        SectionCard {
            SettingsRow(
                icon = Icons.Default.Storage,
                title = "Storage & Cache",
                subtitle = "Manage downloads, playback audio cache and artwork cache",
                onClick = onNavigateToStorage
            )
            SettingsDivider()
            SettingsRow(
                icon = Icons.Default.Download,
                title = "Downloaded Music",
                subtitle = "Tracks saved permanently for offline listening",
                onClick = onNavigateToDownloads
            )
            SettingsDivider()
            SettingsRow(
                icon = Icons.Default.FolderOpen,
                title = "Local Files & Scanning",
                subtitle = "Scan device storage for local audio files",
                onClick = onNavigateToLibrarySettings
            )
        }
        Spacer(Modifier.height(24.dp))

        // APP PREFERENCES
        SectionTitle("APP PREFERENCES")
        SectionCard {
            SettingsRow(
                icon = Icons.Default.Palette,
                title = "Appearance",
                subtitle = "Theme mode and OLED black background",
                onClick = onNavigateToAppearance
            )
        }
        Spacer(Modifier.height(24.dp))

        // UPDATES
        SectionTitle("UPDATES")
        SectionCard {
            SettingsRow(
                icon = Icons.Default.Update,
                title = "Check for Updates",
                subtitle = updateStatusSubtitle(updateState),
                onClick = onNavigateToUpdate,
                showDot = updateState is com.gratia.music.updater.UpdateState.UpdateAvailable ||
                    updateState is com.gratia.music.updater.UpdateState.ReadyToInstall
            )
        }
        Spacer(Modifier.height(24.dp))

        // ABOUT
        SectionTitle("ABOUT")
        SectionCard {
            SettingsRow(
                icon = Icons.Default.Info,
                title = "About Gratia",
                subtitle = "Version $versionName · Source code & contact",
                onClick = onNavigateToAbout
            )
            SettingsDivider()
            SettingsRow(
                icon = Icons.Default.Description,
                title = "Open-Source Licenses",
                subtitle = "GNU GPL v3.0 and resolved third-party libraries",
                onClick = onNavigateToLicenses
            )
        }

        Spacer(Modifier.height(48.dp))
    }
}

/**
 * One status line describing what a check for updates would find right now.
 * Deliberately the same vocabulary as the updater screen, so the row and the
 * screen it opens never disagree about what is happening.
 */
private fun updateStatusSubtitle(state: com.gratia.music.updater.UpdateState): String = when (state) {
    is com.gratia.music.updater.UpdateState.Checking -> "Checking for updates…"
    is com.gratia.music.updater.UpdateState.UpToDate -> "You're up to date"
    is com.gratia.music.updater.UpdateState.UpdateAvailable -> "Version ${state.version} is available"
    is com.gratia.music.updater.UpdateState.Downloading -> "Downloading update…"
    is com.gratia.music.updater.UpdateState.ReadyToInstall -> "Ready to install"
    is com.gratia.music.updater.UpdateState.Error -> "Couldn't check — tap to try again"
    is com.gratia.music.updater.UpdateState.Idle -> "Gratia checks only when you ask"
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        title,
        fontFamily = Inter,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        color = GratiaTheme.colors.textSecondary,
        letterSpacing = 1.sp,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
    )
}

@Composable
private fun SectionCard(content: @Composable ColumnScope.() -> Unit) {
    LiquidGlassSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        shape = RoundedCornerShape(16.dp),
        preset = GlassPreset.PANEL_CARD,
        useBackdropCapture = false,
        normalBackgroundColor = GratiaTheme.colors.surface.copy(alpha = 1f),
        normalBorderColor = GratiaTheme.colors.glassBorder.copy(alpha = 0.6f),
        normalBorderWidth = 0.5.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
private fun SettingsRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    onClick: () -> Unit,
    showDot: Boolean = false,
    showChevron: Boolean = true
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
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
            GratiaText(
                text = title,
                style = GratiaTheme.typography.body,
                color = GratiaTheme.colors.textPrimary
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                GratiaText(
                    text = subtitle,
                    style = GratiaTheme.typography.caption,
                    color = GratiaTheme.colors.textSecondary
                )
            }
        }

        if (showDot) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(GratiaTheme.colors.error)
            )
            Spacer(Modifier.width(8.dp))
        }

        if (showChevron) {
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = GratiaTheme.colors.textSecondary.copy(alpha = 0.5f),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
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
            GratiaText(
                text = title,
                style = GratiaTheme.typography.body,
                color = GratiaTheme.colors.textPrimary
            )
            Spacer(Modifier.height(2.dp))
            GratiaText(
                text = subtitle,
                style = GratiaTheme.typography.caption,
                color = GratiaTheme.colors.textSecondary
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = GratiaTheme.colors.background,
                checkedTrackColor = GratiaTheme.colors.accent,
                uncheckedThumbColor = GratiaTheme.colors.textSecondary,
                uncheckedTrackColor = GratiaTheme.colors.surfaceHover
            )
        )
    }
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 50.dp),
        thickness = 0.5.dp,
        color = GratiaTheme.colors.glassBorder.copy(alpha = 0.6f)
    )
}
